import { randomInt } from 'node:crypto';
import { Router } from 'express';
import { z } from 'zod';
import type { Role } from '../../shared/domain.ts';
import { HttpError, assertCan, permissionsFor, requirePermission, userById, type SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, tx } from '../db.ts';
import { audit, broadcast, notify, notifyUrgent } from '../services/core.ts';
import { addVisitToCalendar, isConnected, removeVisitFromCalendar } from '../services/google.ts';
import { managerChain } from '../services/hierarchy.ts';
import { changeStage, logActivity, rescore } from '../services/leads.ts';
import {
  anyShared, bookPart, bookingPerson, canSeeWork, holderFor, isShared, leadView, memberOf, otherEnd, partFor, partLead, personOf, personSql, shownApproval, tagWork, takesWork, tellAdmins, untagWork, viewLead, visitHostSql, visitWordsSql,
  workLead, workOwnerOf, workSql,
  type Member,
} from '../services/sharedLeads.ts';
import { partnerOfBooking } from '../services/partnerClaims.ts';
import { seesLeadSql } from '../services/phoneCalls.ts';
import { formatIst, sendAutomation } from '../services/whatsapp.ts';
import { assertFeature, featureOn } from '../services/workplace.ts';
import { MANUAL_STATUSES, canPrice, importSheet, lockedReason, makeFromPlan, priceFromRate, splitLocked } from '../services/inventory.ts';

export const sales = Router();

// ---------- Shared leads: whose part a change goes to ----------
/** Optional in every write: whose part of a shared lead. Not used on a lead with one owner. */
const person = { person_id: z.number().int().nullish() };
const isOpen = (part: Member | null) => !part || takesWork(part);
/** A part that was closed takes no new work. The words are the ones used on any lead marked do not contact. */
function assertOpen(part: Member | null) {
  if (!isOpen(part)) throw new HttpError(422, 'This contact is marked do not contact.');
}
/**
 * The lead as the person of this part has it, or as it was found. Someone who handed the lead over may still plan visits on it, as on
 * any other lead, so for them it is not stopped here (partLead stops every part that is not active, which is right for jobs).
 */
function leadOf(lead: any, part: Member | null) {
  if (!part) return lead;
  const own = partLead(lead.id, part.user_id);
  const stopped = !takesWork(part) || Boolean(get('SELECT 1 AS x FROM leads WHERE id = ? AND do_not_contact = 1', lead.id));
  return own && { ...own, do_not_contact: stopped ? 1 : 0 };
}
const forPart = (part: Member | null) => (part ? { for: part.user_id } : {});

/** A visit moves the stage on, but never moves a booked customer back. */
function moveForVisit(lead: any, stage: string, actorId: number, personId: number | null) {
  if (personId == null) { if (lead.stage !== 'Booked') changeStage(lead, stage, actorId); return; }
  const part = memberOf(lead.id, personId);
  // Someone who is no longer on the lead has no stage to change. changeStage itself keeps a booked part booked.
  if (part && part.status !== 'removed') changeStage(lead, stage, actorId, '', { for: personId });
}

const managesProject = (user: SessionUser, projectId: number) =>
  user.role === 'admin' || (user.role === 'site_head' && user.project_ids.includes(projectId));

// ---------- Projects ----------
const projectBody = z.object({
  name: z.string().trim().min(2).max(100),
  location: z.string().max(120).default(''),
  configuration: z.string().max(120).default(''),
  type: z.string().max(60).default('Residential'),
  price_from_lakhs: z.number().positive().nullish(),
  rera_number: z.string().trim().max(40).default(''),
  brochure_url: z.union([z.url(), z.literal('')]).default(''),
  status: z.enum(['ongoing', 'upcoming', 'completed']).default('ongoing'),
  verify_note: z.string().max(240).default(''),
  gst_percent: z.number().min(0).max(100).nullish(),
  stamp_duty_percent: z.number().min(0).max(100).nullish(),
  registration_lakhs: z.number().min(0).nullish(),
  other_charges_lakhs: z.number().min(0).nullish(),
  call_script: z.string().max(4000).default(''),
  objections: z.string().max(4000).default(''),
});

const saveRates = (projectId: number, b: z.infer<typeof projectBody>) =>
  run(
    'UPDATE projects SET gst_percent = ?, stamp_duty_percent = ?, registration_lakhs = ?, other_charges_lakhs = ?, call_script = ?, objections = ? WHERE id = ?',
    b.gst_percent ?? null, b.stamp_duty_percent ?? null, b.registration_lakhs ?? null, b.other_charges_lakhs ?? null, b.call_script, b.objections, projectId,
  );

sales.get('/projects', (_req, res) => {
  res.json({
    projects: all(
      `SELECT p.*,
        (SELECT COUNT(*) FROM units u WHERE u.project_id = p.id) AS total_units,
        (SELECT COUNT(*) FROM units u WHERE u.project_id = p.id AND u.status = 'Available') AS available_units,
        (SELECT COUNT(*) FROM units u WHERE u.project_id = p.id AND u.status = 'Hold') AS held_units,
        (SELECT COUNT(*) FROM units u WHERE u.project_id = p.id AND u.status IN ('Booked','Sold')) AS sold_units
       FROM projects p ORDER BY p.status, p.name`,
    ),
  });
});

sales.post('/projects', requirePermission('settings.manage'), (req, res) => {
  const b = projectBody.parse(req.body);
  const r = run(
    `INSERT INTO projects(name, location, configuration, type, price_from_lakhs, rera_number, brochure_url, status, verify_note)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    b.name, b.location, b.configuration, b.type, b.price_from_lakhs ?? null, b.rera_number, b.brochure_url, b.status, b.verify_note,
  );
  saveRates(r.id, b);
  audit(req, 'project.create', 'project', r.id, b.name);
  res.status(201).json({ id: r.id });
});

sales.put('/projects/:id', (req, res) => {
  const projectId = Number(req.params.id);
  if (!managesProject(req.user, projectId)) throw new HttpError(403, 'You cannot edit this project.');
  const b = projectBody.parse(req.body);
  run(
    `UPDATE projects SET name = ?, location = ?, configuration = ?, type = ?, price_from_lakhs = ?, rera_number = ?, brochure_url = ?, status = ?, verify_note = ? WHERE id = ?`,
    b.name, b.location, b.configuration, b.type, b.price_from_lakhs ?? null, b.rera_number, b.brochure_url, b.status, b.verify_note, projectId,
  );
  saveRates(projectId, b);
  audit(req, 'project.update', 'project', projectId, b.name);
  res.json({ ok: true });
});

// ---------- Inventory ----------
sales.get('/projects/:id/units', (req, res) => {
  // On a shared lead a colleague's hold or booking says nothing about the customer. If only those customers were left out, an empty name
  // would mean exactly that, so once any lead is shared every customer this person cannot open is left out the same way.
  const own = `(${workSql(req.user, 'units', 'u')}${req.user.role !== 'admin' && anyShared() ? ` AND ${seesLeadSql(req.user, 'u.lead_id')}` : ''})`;
  res.json({
    units: all(
      `SELECT u.id, u.tower, u.floor, u.number, u.configuration, u.carpet_sqft, u.saleable_sqft, u.facing, u.note, u.price_lakhs, u.rate_psf, u.status, u.hold_until,
        u.held_by, CASE WHEN ${own} THEN u.lead_id END AS lead_id, h.name AS held_by_name, CASE WHEN ${own} THEN l.name END AS lead_name,
        EXISTS (SELECT 1 FROM bookings b WHERE b.unit_id = u.id AND b.status = 'active') AS has_booking,
        (SELECT b.id FROM bookings b WHERE b.unit_id = u.id ORDER BY b.id DESC LIMIT 1) AS booking_id,
        EXISTS (SELECT 1 FROM approvals a WHERE a.unit_id = u.id AND a.type = 'booking' AND a.status = 'pending') AS pending_booking
       FROM units u LEFT JOIN users h ON h.id = u.held_by LEFT JOIN leads l ON l.id = u.lead_id
       WHERE u.project_id = ? ORDER BY u.tower, u.floor DESC, u.number`,
      Number(req.params.id),
    ),
  });
});

const inventoryProject = (req: { user: SessionUser; params: Record<string, unknown> }) => {
  const projectId = Number(String(req.params.id));
  if (!managesProject(req.user, projectId)) throw new HttpError(403, 'You cannot edit this project.');
  if (!get('SELECT 1 AS x FROM projects WHERE id = ?', projectId)) throw new HttpError(404, 'Project not found.');
  return projectId;
};
const area = z.number().positive().max(100000).nullish();
const priceL = z.number().positive().max(100000).nullish();
const rate = z.number().positive().max(1000000).nullish();
const ONLY_ADMIN_PRICES = 'Only an admin can set prices or the basic rate.';
const needPricing = (user: SessionUser) => { if (!canPrice(user)) throw new HttpError(403, ONLY_ADMIN_PRICES); };

/** Floor plan: the flats on a typical floor (01 2 BHK, 02 2 BHK, 03 3 BHK...), made for every floor of a tower. */
sales.post('/projects/:id/units/layout', requirePermission('inventory.manage'), (req, res) => {
  const projectId = inventoryProject(req);
  const b = z.object({
    tower: z.string().trim().min(1).max(10),
    from_floor: z.number().int().min(0).max(150), to_floor: z.number().int().min(0).max(150),
    skip_floors: z.array(z.number().int().min(0).max(150)).max(150).default([]),
    positions: z.array(z.object({
      pos: z.string().trim().regex(/^\d{1,3}$/, 'Use flat positions like 01, 02.'), configuration: z.string().trim().min(1).max(40),
      carpet_sqft: area, saleable_sqft: area, price_lakhs: priceL, rate_psf: rate, facing: z.string().trim().max(30).default(''),
    })).min(1).max(40),
  }).refine((x) => x.to_floor >= x.from_floor, { message: 'The last floor must be at or above the first.' }).parse(req.body);
  if (b.positions.some((p) => p.price_lakhs != null || p.rate_psf != null)) needPricing(req.user);
  const created = makeFromPlan(projectId, b);
  audit(req, 'inventory.layout', 'project', projectId, `Tower ${b.tower}, floors ${b.from_floor}-${b.to_floor}, ${b.positions.length} per floor: ${created} flats`);
  broadcast('inventory');
  res.status(201).json({ created });
});

/** Edit one flat by hand. Status here is Available / Sold / Not for sale; holds and bookings have their own flow. */
sales.patch('/units/:unitId', requirePermission('inventory.manage'), (req, res) => {
  const unit = get<any>('SELECT * FROM units WHERE id = ?', Number(req.params.unitId));
  if (!unit) throw new HttpError(404, 'Flat not found.');
  inventoryProject({ user: req.user, params: { id: String(unit.project_id) } });
  const b = z.object({
    number: z.string().trim().min(1).max(12).optional(), configuration: z.string().trim().max(40).optional(),
    carpet_sqft: area, saleable_sqft: area, price_lakhs: priceL, rate_psf: rate, facing: z.string().trim().max(30).optional(),
    note: z.string().trim().max(300).optional(), status: z.enum(MANUAL_STATUSES).optional(),
  }).parse(req.body);
  const same = (a: unknown, b: unknown) => String(a ?? '') === String(b ?? '');
  const pricing = canPrice(req.user);
  if (!pricing && (b.price_lakhs !== undefined && !same(b.price_lakhs, unit.price_lakhs) || b.rate_psf !== undefined && !same(b.rate_psf, unit.rate_psf))) {
    throw new HttpError(403, ONLY_ADMIN_PRICES);
  }
  const locked = lockedReason(unit.id);
  if (locked && (b.status !== undefined && b.status !== unit.status || b.number !== undefined && b.number !== unit.number)) {
    throw new HttpError(409, `This flat is ${locked}. Change its status from the hold or booking instead.`);
  }
  const next = {
    number: b.number ?? unit.number, configuration: b.configuration ?? unit.configuration,
    carpet_sqft: b.carpet_sqft === undefined ? unit.carpet_sqft : b.carpet_sqft, saleable_sqft: b.saleable_sqft === undefined ? unit.saleable_sqft : b.saleable_sqft,
    price_lakhs: b.price_lakhs === undefined ? unit.price_lakhs : b.price_lakhs, rate_psf: b.rate_psf === undefined ? unit.rate_psf : b.rate_psf,
    facing: b.facing ?? unit.facing, note: b.note ?? unit.note, status: b.status ?? unit.status,
  };
  // With a basic rate, the price is rate × area (saleable, else carpet). Only an admin's edit moves the price.
  // The price moves only when this edit changes the rate, the price or the area. A non-admin's area change on a flat
  // with a rate keeps the price and clears the rate, so the two never disagree.
  const changed = (k: 'price_lakhs' | 'rate_psf' | 'saleable_sqft' | 'carpet_sqft') => b[k] !== undefined && !same(b[k], unit[k]);
  const areaChanged = changed('saleable_sqft') || changed('carpet_sqft');
  if (pricing) {
    // A typed price alone that the rate does not give: the price is set by hand, so the rate is cleared.
    if (b.rate_psf === undefined && changed('price_lakhs') && priceFromRate(next.rate_psf, next.saleable_sqft, next.carpet_sqft) !== b.price_lakhs) next.rate_psf = null;
    if (changed('rate_psf') || changed('price_lakhs') || areaChanged) next.price_lakhs = priceFromRate(next.rate_psf, next.saleable_sqft, next.carpet_sqft) ?? next.price_lakhs;
  } else if (areaChanged && unit.rate_psf != null) next.rate_psf = null;
  if (next.number !== unit.number && get('SELECT 1 AS x FROM units WHERE project_id = ? AND tower = ? AND number = ? AND id != ?', unit.project_id, unit.tower, next.number, unit.id)) {
    throw new HttpError(409, `Flat ${next.number} already exists in Tower ${unit.tower}.`);
  }
  run('UPDATE units SET number = ?, configuration = ?, carpet_sqft = ?, saleable_sqft = ?, price_lakhs = ?, rate_psf = ?, facing = ?, note = ?, status = ? WHERE id = ?',
    next.number, next.configuration, next.carpet_sqft, next.saleable_sqft, next.price_lakhs, next.rate_psf, next.facing, next.note, next.status, unit.id);
  const changes = Object.entries(next).filter(([k, v]) => String(v ?? '') !== String(unit[k] ?? '')).map(([k, v]) => `${k}: ${unit[k] ?? '—'} → ${v ?? '—'}`);
  audit(req, 'inventory.edit', 'unit', unit.id, `${unit.tower}-${unit.number}: ${changes.join('; ') || 'no change'}`.slice(0, 500));
  broadcast('inventory');
  res.json({ ok: true });
});

/** Change many flats at once: type, areas, status, a set price, or a price change per sq ft or by percent. */
sales.post('/projects/:id/units/bulk', requirePermission('inventory.manage'), (req, res) => {
  const projectId = inventoryProject(req);
  const b = z.object({
    ids: z.array(z.number().int()).min(1).max(5000),
    set: z.object({ configuration: z.string().trim().min(1).max(40).optional(), carpet_sqft: area, saleable_sqft: area, price_lakhs: priceL, rate_psf: rate, facing: z.string().trim().max(30).optional(), status: z.enum(MANUAL_STATUSES).optional() }).default({}),
    price_change: z.object({ mode: z.enum(['per_sqft', 'percent']), value: z.number().min(-100000).max(100000) }).nullish(),
    preview: z.boolean().default(false),
  }).parse(req.body);
  const pricing = canPrice(req.user);
  if (b.set.price_lakhs != null || b.set.rate_psf != null || b.price_change) needPricing(req.user);
  const { free, kept, found } = splitLocked(projectId, b.ids);
  const units = free.length ? all<any>(`SELECT * FROM units WHERE id IN (${free.map(() => '?').join(',')})`, ...free) : [];
  const round2 = (x: number) => Math.round(x * 100) / 100;
  /** The new basic rate and price of a flat. A flat with a rate keeps price = rate × area; a set price clears the rate. */
  const pricesOf = (u: any) => {
    const saleable = b.set.saleable_sqft === undefined ? u.saleable_sqft : b.set.saleable_sqft;
    const carpet = b.set.carpet_sqft === undefined ? u.carpet_sqft : b.set.carpet_sqft;
    const fromRate = (r: number | null) => ({ rate: r, price: priceFromRate(r, saleable, carpet) ?? u.price_lakhs });
    if (b.set.rate_psf != null) return fromRate(b.set.rate_psf);
    if (b.set.price_lakhs != null) return { rate: null, price: b.set.price_lakhs };
    const pc = b.price_change;
    if (u.rate_psf != null) {
      if (!pc) {
        // Only a new area moves a rated flat's price (an admin's change); anyone else's area change clears the rate.
        const areaChanged = String(saleable ?? '') !== String(u.saleable_sqft ?? '') || String(carpet ?? '') !== String(u.carpet_sqft ?? '');
        if (!areaChanged) return { rate: u.rate_psf, price: u.price_lakhs };
        return pricing ? fromRate(u.rate_psf) : { rate: null, price: u.price_lakhs };
      }
      return fromRate(Math.max(1, round2(pc.mode === 'percent' ? u.rate_psf * (1 + pc.value / 100) : u.rate_psf + pc.value)));
    }
    if (!pc || u.price_lakhs == null) return { rate: null, price: u.price_lakhs };
    if (pc.mode === 'percent') return { rate: null, price: round2(u.price_lakhs * (1 + pc.value / 100)) };
    const sqft = saleable || carpet;
    return { rate: null, price: sqft ? round2(u.price_lakhs + (sqft * pc.value) / 100000) : u.price_lakhs };
  };
  const plan = units.map((u) => { const p = pricesOf(u); return { id: u.id, flat: `${u.tower}-${u.number}`, old_price: u.price_lakhs, new_price: p.price, old_rate: u.rate_psf, new_rate: p.rate }; });
  const noArea = (b.price_change?.mode === 'per_sqft' || b.set.rate_psf != null)
    ? units.filter((u) => (u.price_lakhs != null || b.set.rate_psf != null) && !((b.set.saleable_sqft ?? u.saleable_sqft) || (b.set.carpet_sqft ?? u.carpet_sqft))).length : 0;
  if (!b.preview) {
    tx(() => {
      for (const u of units) {
        const p = pricesOf(u);
        run('UPDATE units SET configuration = ?, carpet_sqft = ?, saleable_sqft = ?, facing = ?, status = ?, price_lakhs = ?, rate_psf = ? WHERE id = ?',
          b.set.configuration ?? u.configuration, b.set.carpet_sqft === undefined ? u.carpet_sqft : b.set.carpet_sqft,
          b.set.saleable_sqft === undefined ? u.saleable_sqft : b.set.saleable_sqft, b.set.facing ?? u.facing, b.set.status ?? u.status, p.price, p.rate, u.id);
      }
    });
    const repriced = plan.filter((p) => String(p.new_price ?? '') !== String(p.old_price ?? '')).length;
    audit(req, 'inventory.bulk', 'project', projectId, `${units.length} flats, ${repriced} new prices: ${JSON.stringify({ ...b.set, price_change: b.price_change ?? undefined })}`.slice(0, 500));
    broadcast('inventory');
  }
  res.json({ changed: units.length, kept, not_found: b.ids.length - found, no_area: noArea, plan: plan.slice(0, 200) });
});

/** Upload an inventory sheet. With preview, nothing is saved: it says what would be added, changed and left alone. */
sales.post('/projects/:id/units/import', requirePermission('inventory.manage'), (req, res) => {
  const projectId = inventoryProject(req);
  const cell = z.string().max(200).optional();
  const b = z.object({
    tower: z.string().trim().min(1).max(10),
    rows: z.array(z.object({ flat: z.string().max(20), type: cell, carpet: cell, saleable: cell, status: cell, price: cell, rate: cell, floor: cell, facing: cell })).min(1).max(5000),
    preview: z.boolean().default(true),
  }).parse(req.body);
  const result = importSheet(projectId, b.tower, b.rows, !b.preview, canPrice(req.user));
  if (!b.preview) {
    audit(req, 'inventory.import', 'project', projectId, `Tower ${b.tower}: ${result.create} added, ${result.update} changed, ${result.kept.length} kept, ${result.problems.length} problems`);
    broadcast('inventory');
  }
  res.json(result);
});

sales.post('/projects/:id/units', requirePermission('inventory.manage'), (req, res) => {
  const projectId = Number(req.params.id);
  if (!managesProject(req.user, projectId)) throw new HttpError(403, 'You cannot edit this project.');
  const b = z.object({
    tower: z.string().trim().min(1).max(10),
    floors: z.number().int().min(1).max(100),
    per_floor: z.number().int().min(1).max(30),
    configuration: z.string().max(40),
    carpet_sqft: z.number().positive().nullish(),
    price_lakhs: z.number().positive().nullish(),
  }).parse(req.body);
  if (b.price_lakhs != null) needPricing(req.user);
  let created = 0;
  tx(() => {
    for (let floor = 1; floor <= b.floors; floor++) {
      for (let n = 1; n <= b.per_floor; n++) {
        const number = `${floor}${String(n).padStart(2, '0')}`;
        created += run(
          `INSERT OR IGNORE INTO units(project_id, tower, floor, number, configuration, carpet_sqft, price_lakhs) VALUES(?, ?, ?, ?, ?, ?, ?)`,
          projectId, b.tower, floor, number, b.configuration, b.carpet_sqft ?? null, b.price_lakhs ?? null,
        ).changes;
      }
    }
  });
  audit(req, 'inventory.add', 'project', projectId, `${created} units`);
  broadcast('inventory');
  res.status(201).json({ created });
});

sales.post('/units/:id/hold', (req, res) => {
  assertCan(req.user, 'unit.hold');
  const unitId = Number(req.params.id);
  const { lead_id, person_id } = z.object({ lead_id: z.number().int(), ...person }).parse(req.body);
  const lead = workLead(req.user, lead_id);
  // An admin may hold a flat for a shared lead without choosing a person.
  const part = req.user.role === 'admin' && person_id == null ? null : partFor(req.user, lead, person_id);
  assertOpen(part);
  const hours = getSetting('hold_hours', 24);
  const { changes } = run(
    `UPDATE units SET status = 'Hold', held_by = ?, hold_until = ?, lead_id = ? WHERE id = ? AND status = 'Available'`,
    req.user.id, minutesFromNow(hours * 60), lead.id, unitId,
  );
  if (!changes) throw new HttpError(409, 'This unit is no longer available.');
  holdFor(unitId, lead.id, part, req.user.id);
  logActivity(lead.id, 'inventory', `Unit held for ${hours} hours`, '', req.user.id, forPart(part));
  broadcast('inventory');
  res.json({ ok: true });
});

sales.post('/units/:id/release', (req, res) => {
  const unit = get<any>('SELECT * FROM units WHERE id = ?', Number(req.params.id));
  if (!unit) throw new HttpError(404, 'Unit not found.');
  if (unit.held_by !== req.user.id && !req.user.permissions.includes('inventory.manage')) throw new HttpError(403, 'Only the person who held it can release it.');
  if (unit.status !== 'Hold') throw new HttpError(409, 'This unit is not on hold.');
  run(`UPDATE units SET status = 'Available', held_by = NULL, hold_until = NULL, lead_id = NULL WHERE id = ?`, unit.id);
  broadcast('inventory');
  res.json({ ok: true });
});

/** On a shared lead: whose hold this is when someone else holds the flat for them, so they can book it and nobody else sees it. */
function holdFor(unitId: number, leadId: number, part: Member | null, holderId: number) {
  untagWork('unit', unitId);
  if (part && part.user_id !== holderId) tagWork('unit', unitId, part.user_id, leadId);
}

// ---------- Approvals and bookings ----------
const reviewersFor = (projectId: number | null) =>
  all<any>(
    `SELECT DISTINCT u.id FROM users u LEFT JOIN user_projects up ON up.user_id = u.id
     WHERE u.status = 'active' AND (u.role IN ('admin','sourcing_manager') OR (u.role = 'site_head' AND up.project_id = ?))`,
    projectId,
  );

sales.post('/approvals', (req, res) => {
  const b = z.object({
    type: z.enum(['booking', 'discount']),
    lead_id: z.number().int(),
    unit_id: z.number().int(),
    amount_lakhs: z.number().positive(),
    discount_percent: z.number().min(0).max(50).default(0),
    note: z.string().max(500).default(''),
    ...person,
  }).parse(req.body);
  // Discount approvals switched off: no new discount can be asked for. Discounts already approved stay as they are.
  if (b.type === 'discount' || b.discount_percent > 0) assertFeature('discounts');
  if (b.type === 'booking') assertCan(req.user, 'unit.book');
  const lead = workLead(req.user, b.lead_id);
  const part = partFor(req.user, lead, b.person_id);
  assertOpen(part);
  const unit = bookableUnit(req.user, b.unit_id, lead.id);
  const id = requestApproval(req.user, b.type, lead, unit, b.amount_lakhs, b.discount_percent, b.note, part);
  res.status(201).json({ id });
});

/** A flat that can still be booked for this customer. One a colleague holds for the same shared lead reads as held for another lead. */
function bookableUnit(user: SessionUser, unitId: number, leadId: number) {
  const unit = get<any>('SELECT * FROM units WHERE id = ?', unitId);
  if (!unit) throw new HttpError(404, 'Unit not found.');
  if (['Booked', 'Sold'].includes(unit.status)) throw new HttpError(409, 'This unit is already booked.');
  if (unit.status === 'Hold' && (unit.lead_id !== leadId || !canSeeWork(user, 'units', unit.id))) throw new HttpError(409, 'This unit is on hold for another lead.');
  return unit;
}

function requestApproval(user: SessionUser, type: 'booking' | 'discount', lead: any, unit: any, amount: number, discount: number, note: string, part: Member | null) {
  if (type === 'booking' && get(`SELECT 1 AS x FROM approvals WHERE unit_id = ? AND type = 'booking' AND status = 'pending'`, unit.id)) {
    throw new HttpError(409, 'This flat already has a booking request waiting for approval.');
  }
  const r = run(
    `INSERT INTO approvals(type, lead_id, unit_id, amount_lakhs, discount_percent, note, requested_by) VALUES(?, ?, ?, ?, ?, ?, ?)`,
    type, lead.id, unit.id, amount, discount, note, user.id,
  );
  if (part) tagWork('approval', r.id, part.user_id, lead.id);
  logActivity(lead.id, 'approval', `${type === 'booking' ? 'Booking' : 'Discount'} approval requested`, note, user.id, forPart(part));
  // On a shared lead only someone who may see this person's work is told: the alert itself would give them away.
  const maySee = (id: number) => { const u = part && userById(id); return !part || Boolean(u && canSeeWork(u, 'approvals', r.id)); };
  // The nearest manager who may approve gets it. Anyone else stays as the backup when there is none.
  const nearest = managerChain(user.id).find((id) => {
    const person = get<{ role: Role }>('SELECT role FROM users WHERE id = ?', id)!;
    return permissionsFor(id, person.role).includes('approval.review') && maySee(id);
  });
  for (const u of nearest ? [{ id: nearest }] : reviewersFor(unit.project_id).filter((x) => maySee(x.id))) notifyUrgent(u.id, 'Approval needed', `${lead.name} · ${type}`, '/approvals');
  broadcast('approvals');
  return r.id;
}

/**
 * Marks the flat booked, moves the customer to Booked and records the booking and any partner commission.
 * `personId`: on a shared lead, who the booking counts for. Their part is booked and everyone else's closes.
 */
function createBooking(lead: any, unitId: number, amount: number, discount: number, approvalId: number | null, actorId: number, forId: number | null = null) {
  // Asked for someone who has handed the lead over since, or by them: it is booked for whoever has the lead, as on any other lead.
  const personId = forId != null ? bookingPerson(lead.id, forId) : null;
  if (personId != null) assertOwnHold(lead.id, unitId, personId, actorId);
  const { changes } = run(
    `UPDATE units SET status = 'Booked', lead_id = ?, held_by = NULL, hold_until = NULL
     WHERE id = ? AND (status = 'Available' OR (status = 'Hold' AND lead_id = ?))`,
    lead.id, unitId, lead.id,
  );
  if (!changes) throw new HttpError(409, 'This unit has already been booked.');
  if (personId == null) {
    run(`UPDATE leads SET stage = 'Booked', updated_at = ? WHERE id = ?`, nowIso(), lead.id);
    logActivity(lead.id, 'stage', `Stage: ${lead.stage} → Booked`, `₹${amount} Lakhs`, actorId);
    rescore(lead.id);
  }
  const booking = run(
    'INSERT INTO bookings(lead_id, unit_id, approval_id, amount_lakhs, discount_percent) VALUES(?, ?, ?, ?, ?)',
    lead.id, unitId, approvalId, amount, discount,
  );
  if (personId != null) {
    const before = memberOf(lead.id, personId)?.stage ?? 'Not Contacted';
    bookPart(lead.id, booking.id, personId, actorId);
    logActivity(lead.id, 'stage', `Stage: ${before} → Booked`, `₹${amount} Lakhs`, actorId, { for: personId });
    rescore(lead.id, { userId: personId });
  }
  const partnerId = partnerOfBooking(lead.id, personId);
  const partner = partnerId ? get<any>('SELECT id, commission_percent FROM partners WHERE id = ?', partnerId) : null;
  if (partner?.commission_percent) {
    run(
      'INSERT INTO commissions(partner_id, booking_id, percent, amount_lakhs) VALUES(?, ?, ?, ?)',
      partner.id, booking.id, partner.commission_percent, Math.round(amount * partner.commission_percent * 1000) / 100000,
    );
  }
  return booking.id;
}

/**
 * On a shared lead a flat that one person holds cannot be booked for another: a hold that turns into a booking would tell its holder that
 * a colleague sold to the same customer. A reviewer reads what they read about any flat that is gone; an admin reads what to do.
 * A hold of the pre-sales who handed the lead over, or of whoever has it now, is a hold for this very deal.
 */
function assertOwnHold(leadId: number, unitId: number, personId: number, actorId: number) {
  const hold = get<{ who: number | null; name: string | null; role: string | null }>(
    `SELECT x.who, h.name, h.role FROM (SELECT ${personOf('units', 'u')} AS who FROM units u WHERE u.id = ? AND u.status = 'Hold') x LEFT JOIN users h ON h.id = x.who`, unitId,
  );
  if (!hold?.who || hold.who === personId || hold.role === 'admin' || otherEnd(leadId, personId)?.user_id === hold.who) return;
  throw new HttpError(409, userById(actorId)?.role === 'admin' ? `${hold.name} holds this flat for the customer. Book it for them, or release that hold first.` : 'This unit has already been booked.');
}

/** "Book flat" from the flat's own window. An admin's booking is final at once; anyone else's goes for approval. */
sales.post('/units/:id/book', (req, res) => {
  assertCan(req.user, 'unit.book');
  const b = z.object({
    lead_id: z.number().int(),
    amount_lakhs: z.number().positive(),
    discount_percent: z.number().min(0).max(50).default(0),
    note: z.string().max(500).default(''),
    ...person,
  }).parse(req.body);
  if (b.discount_percent > 0) assertFeature('discounts');
  const lead = workLead(req.user, b.lead_id);
  // An admin's own booking counts for the person chosen, else for the main person.
  const part = partFor(req.user, lead, b.person_id ?? (req.user.role === 'admin' ? lead.owner_id : null));
  if (req.user.role !== 'admin') assertOpen(part);
  const unit = bookableUnit(req.user, Number(req.params.id), lead.id);
  if (req.user.role !== 'admin') {
    // Anyone but an admin books through an approval, so this needs the Approvals switch too.
    assertFeature('approvals');
    const id = requestApproval(req.user, 'booking', lead, unit, b.amount_lakhs, b.discount_percent, b.note, part);
    return res.status(202).json({ status: 'pending', approval_id: id });
  }
  const bookingId = tx(() => createBooking(lead, unit.id, b.amount_lakhs, b.discount_percent, null, req.user.id, part?.user_id));
  audit(req, 'booking.direct', 'booking', bookingId, `unit ${unit.id}, ${b.amount_lakhs}L`);
  broadcast('inventory');
  broadcast('leads');
  broadcast('bookings');
  res.status(201).json({ status: 'booked', booking_id: bookingId });
});

/**
 * Sets or changes the customer on a held or booked flat.
 * A held flat: the person holding it, or an inventory manager. A booked flat: the booking right.
 * A flat with a booking record keeps its buyer; that booking must be cancelled or erased first.
 */
sales.post('/units/:id/customer', (req, res) => {
  const unit = get<any>('SELECT * FROM units WHERE id = ?', Number(req.params.id));
  if (!unit) throw new HttpError(404, 'Unit not found.');
  const { lead_id, person_id } = z.object({ lead_id: z.number().int(), ...person }).parse(req.body);
  if (unit.status === 'Hold') {
    if (unit.held_by !== req.user.id && !req.user.permissions.includes('inventory.manage')) {
      throw new HttpError(403, 'Only the person holding this flat or an inventory manager can change its customer.');
    }
    if (get(`SELECT 1 AS x FROM approvals WHERE unit_id = ? AND type = 'booking' AND status = 'pending'`, unit.id)) {
      throw new HttpError(409, 'This flat has a booking request waiting. Approve or reject it first.');
    }
  } else if (['Booked', 'Sold'].includes(unit.status)) {
    assertCan(req.user, 'unit.book');
    if (get(`SELECT 1 AS x FROM bookings WHERE unit_id = ? AND status = 'active'`, unit.id)) {
      throw new HttpError(409, 'This flat has a booking record, so it keeps its buyer.');
    }
  } else {
    throw new HttpError(409, 'Only a held or booked flat has a customer to change.');
  }
  const lead = workLead(req.user, lead_id);
  const part = req.user.role === 'admin' && person_id == null ? null : partFor(req.user, lead, person_id);
  // The customer a colleague held it for, on a shared lead, is not named to someone who cannot see that hold.
  const known = canSeeWork(req.user, 'units', unit.id);
  // Held for the same customer by a colleague they cannot see: it is moved to them as from any other customer. An ok that changed nothing would tell.
  if (lead.id === unit.lead_id && known) return res.json({ ok: true });
  const before = unit.lead_id ? get<any>('SELECT id, name FROM leads WHERE id = ?', unit.lead_id) : null;
  const whose = before && isShared(before.id) ? get<{ id: number | null }>(`SELECT ${personOf('units', 'u')} AS id FROM units u WHERE u.id = ?`, unit.id)?.id ?? null : null;
  tx(() => {
    run('UPDATE units SET lead_id = ? WHERE id = ?', lead.id, unit.id);
    const label = `Flat ${unit.tower}-${unit.number}`;
    logActivity(lead.id, 'inventory', `${label} set to this customer`, before && known ? `Previously ${before.name}` : '', req.user.id, forPart(part));
    // On a shared lead the line belongs to the person the flat was held for. The one moving it must not learn that it was held for this customer.
    if (before) logActivity(before.id, 'inventory', `${label} moved to another customer`, before.id === lead.id ? '' : lead.name, req.user.id, whose != null ? { for: whose } : {});
    if (unit.status === 'Hold') holdFor(unit.id, lead.id, part, unit.held_by);
  });
  audit(req, 'unit.customer', 'unit', unit.id, `${before?.id ?? 'none'} → ${lead.id}`);
  broadcast('inventory');
  res.json({ ok: true });
});

/**
 * Which approvals the Approvals list shows this person, as SQL to add after the lead scope. Reviewers see every
 * request; anyone else sees their own. Counts elsewhere use this too, so a count matches the list it opens.
 */
export function approvalsShownSql(user: SessionUser) {
  const mine = user.permissions.includes('approval.review') ? '' : 'AND a.requested_by = ?';
  // Discount approvals switched off: discount requests are hidden here, not deleted.
  const types = featureOn('discounts') ? '' : `AND a.type != 'discount'`;
  return { sql: `${mine} ${types}`, params: mine ? [user.id] : [] };
}

sales.get('/approvals', (req, res) => {
  const scope = leadView(req.user);
  const shown = approvalsShownSql(req.user);
  res.json({
    approvals: all<any>(
      `SELECT a.*, l.name AS lead_name, u.number AS unit_number, u.tower, p.name AS project_name, ${personSql(req.user, 'r', 'a.lead_id')} AS requested_by_name
       FROM approvals a JOIN ${scope.from} l ON l.id = a.lead_id LEFT JOIN units u ON u.id = a.unit_id
       LEFT JOIN projects p ON p.id = u.project_id JOIN users r ON r.id = a.requested_by
       WHERE ${scope.sql} AND ${workSql(req.user, 'approvals', 'a')} ${shown.sql} ORDER BY a.status = 'pending' DESC, a.id DESC LIMIT 100`,
      ...scope.params, ...shown.params,
    ).map((a) => shownApproval(req.user, a)),
  });
});

sales.post('/approvals/:id/review', requirePermission('approval.review'), (req, res) => {
  const { approve, note } = z.object({ approve: z.boolean(), note: z.string().max(300).optional() }).parse(req.body);
  const a = get<any>('SELECT * FROM approvals WHERE id = ?', Number(req.params.id));
  if (!a || !canSeeWork(req.user, 'approvals', a.id)) throw new HttpError(404, 'Approval not found.');
  if (a.type === 'discount') assertFeature('discounts');
  if (a.status !== 'pending') throw new HttpError(409, 'This request has already been reviewed.');
  const lead = viewLead(req.user, a.lead_id);
  // On a shared lead: who asked, or who it was asked for when the one asking does not work the lead.
  const personId: number | null = isShared(a.lead_id) ? workOwnerOf('approval', a.id) ?? a.requested_by : null;
  if (a.requested_by === req.user.id && req.user.role !== 'admin') throw new HttpError(403, 'You cannot approve your own request.');
  const limit = getSetting('discount_limit_percent', 2);
  if (approve && req.user.role !== 'admin' && a.discount_percent > limit) {
    throw new HttpError(403, `Discounts above ${limit}% need admin approval.`);
  }
  tx(() => {
    if (approve && a.type === 'booking') createBooking(lead, a.unit_id, a.amount_lakhs, a.discount_percent, a.id, req.user.id, personId);
    run(
      `UPDATE approvals SET status = ?, reviewed_by = ?, reviewed_at = ?, note = CASE WHEN ? != '' THEN ? ELSE note END WHERE id = ?`,
      approve ? 'approved' : 'rejected', req.user.id, nowIso(), note ?? '', note ?? '', a.id,
    );
    logActivity(a.lead_id, 'approval', `${a.type === 'booking' ? 'Booking' : 'Discount'} ${approve ? 'approved' : 'rejected'}`, note ?? '', req.user.id, personId != null ? { for: personId } : {});
  });
  audit(req, `approval.${approve ? 'approve' : 'reject'}`, 'approval', a.id, `${a.type} ${a.amount_lakhs}L ${a.discount_percent}%`);
  notify(a.requested_by, `${a.type === 'booking' ? 'Booking' : 'Discount'} ${approve ? 'approved' : 'rejected'}`, lead.name, `/leads/${lead.id}`);
  broadcast('approvals');
  broadcast('inventory');
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- Site visits ----------
sales.get('/visits', (req, res) => {
  const scope = leadView(req.user);
  const words = visitWordsSql(req.user, 'v');
  res.json({
    visits: all(
      `SELECT v.id, v.lead_id, v.project_id, v.scheduled_at, v.status, v.pickup, CASE WHEN ${words} THEN v.rating END AS rating, CASE WHEN ${words} THEN v.feedback ELSE '' END AS feedback, v.checked_in_at, v.latitude, v.longitude,
        v.confirmed_at, v.reschedules, CASE WHEN ${words} THEN v.next_step ELSE '' END AS next_step, v.closed_at, v.created_at, ${personSql(req.user, 'c', 'v.lead_id')} AS booked_by, l.stage AS lead_stage, l.source AS lead_source,
        (SELECT COUNT(*) FROM site_visits x WHERE x.lead_id = v.lead_id AND x.id < v.id AND x.status IN ('Checked In','Completed') AND ${workSql(req.user, 'site_visits', 'x')}) AS previous_visits,
        l.name AS lead_name, p.name AS project_name, ${visitHostSql(req.user, 'h', 'v')} AS host_name
       FROM site_visits v JOIN ${scope.from} l ON l.id = v.lead_id JOIN projects p ON p.id = v.project_id
       LEFT JOIN users h ON h.id = v.host_id LEFT JOIN users c ON c.id = v.created_by WHERE ${scope.sql} AND ${workSql(req.user, 'site_visits', 'v')} ORDER BY v.scheduled_at DESC LIMIT 2000`,
      ...scope.params,
    ),
  });
});

sales.post('/visits', async (req, res) => {
  const b = z.object({
    lead_id: z.number().int(),
    project_id: z.number().int(),
    scheduled_at: z.string().min(10),
    pickup: z.boolean().default(false),
    ...person,
  }).parse(req.body);
  const found = workLead(req.user, b.lead_id);
  // On a shared lead the visit, its follow-up and its message are the part's person's, whoever books it.
  const part = partFor(req.user, found, b.person_id);
  assertOpen(part);
  const lead = leadOf(found, part);
  // For someone who handed the lead over this is their own answer (see leadOf), not the one a closed part gives to jobs.
  if (lead.do_not_contact) throw new HttpError(422, 'This contact is marked do not contact.');
  const otp = String(randomInt(100000, 1000000));
  // Booked on a lead that was handed over: the visit is for who has it now, as on any other lead. It reads as a visit handed over
  // with the lead: the person it was booked for keeps seeing it, and the credit for booking it.
  const holder = part ? holderFor(lead.id, part.user_id) : undefined;
  const host: number | null = holder?.user_id ?? lead.owner_id;
  const visitId = tx(() => {
    const r = run(
      `INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, pickup, created_by) VALUES(?, ?, ?, ?, ?, ?, ?)`,
      lead.id, b.project_id, host, b.scheduled_at, otp, b.pickup ? 1 : 0, req.user.id,
    );
    if (part) tagWork('visit', r.id, holder?.user_id ?? part.user_id, lead.id);
    if (part && holder) tagWork('visit_from', r.id, part.user_id, lead.id);
    logActivity(lead.id, 'visit', 'Site visit scheduled', formatIst(b.scheduled_at), req.user.id, forPart(part));
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', lead.id, host ?? req.user.id, 'Site Visit', b.scheduled_at);
    moveForVisit(lead, 'Site Visit Scheduled', req.user.id, part?.user_id ?? null);
    // Handed to someone who had a part of their own all along: nobody who works the lead expects this customer, and only the admins can say who does.
    if (part && !holder && part.closed_reason === 'handed_over') {
      tellAdmins(lead.id, 'Site visit needs a person', `${lead.name}: ${req.user.name} booked a site visit on a part that was handed over. Choose who takes it.`);
    }
    return r.id;
  });
  const fresh = part ? leadOf(lead, part) : get<any>('SELECT * FROM leads WHERE id = ?', lead.id)!;
  const confirmed = await sendAutomation('visit_confirm', fresh, { visit_time: formatIst(b.scheduled_at), otp }).catch(() => false);
  const calendarUser = [host, req.user.id].find((u) => u && isConnected(u));
  let calendar = false;
  if (calendarUser) {
    const project = get<any>('SELECT name, location FROM projects WHERE id = ?', b.project_id);
    // A calendar failure must not undo a visit that has already been booked.
    calendar = await addVisitToCalendar(calendarUser, { summary: `Site visit: ${lead.name}`, location: `${project?.name}, ${project?.location}`, startUtc: b.scheduled_at })
      .then((eventId) => { run('UPDATE site_visits SET google_event_id = ? WHERE id = ?', eventId, visitId); return true; })
      .catch(() => false);
  }
  broadcast('visits');
  res.status(201).json({ id: visitId, whatsapp_sent: confirmed, calendar_added: calendar });
});

const visitFor = (user: SessionUser, visitId: number) => {
  const v = get<any>('SELECT * FROM site_visits WHERE id = ?', visitId);
  if (!v) throw new HttpError(404, 'Visit not found.');
  // Someone who cannot open the lead reads what any other lead answers. A colleague's visit on a lead they can open is not there for them.
  if (!canSeeWork(user, 'site_visits', visitId)) { viewLead(user, v.lead_id); throw new HttpError(404, 'Visit not found.'); }
  workLead(user, v.lead_id);
  // On a shared lead: whose visit it is. Their part, their stage, their follow-ups.
  const personId: number | null = isShared(v.lead_id)
    ? get<{ id: number | null }>(`SELECT ${personOf('site_visits', 'x')} AS id FROM site_visits x WHERE x.id = ?`, visitId)?.id ?? null : null;
  const forPerson = personId != null ? { for: personId } : {};
  /** The lead as this visit's person has it. */
  const lead = () => (personId != null ? leadOf({ id: v.lead_id }, memberOf(v.lead_id, personId) ?? null) : undefined) ?? get<any>('SELECT * FROM leads WHERE id = ?', v.lead_id)!;
  // On a lead that was handed over the score of both ends follows the visit: see rescore.
  const score = () => rescore(v.lead_id, personId != null ? { userId: personId } : {});
  // Someone who handed the visit over with the lead can still act on it. They read their own line too, as when the visit is still theirs.
  const mine = personId != null && personId !== user.id && Boolean(get(`SELECT 1 AS x FROM lead_work_owner WHERE kind = 'visit_from' AND ref_id = ? AND user_id = ?`, visitId, user.id));
  const log = (type: string, title: string, body: string) => {
    const line = logActivity(v.lead_id, type, title, body, user.id, forPerson);
    if (mine) tagWork('activity_seen', line, user.id, v.lead_id);
  };
  return { v, personId, forPerson, lead, score, log };
};

sales.post('/visits/:id/checkin', requirePermission('visit.checkin'), (req, res) => {
  const { v, score, log } = visitFor(req.user, Number(req.params.id));
  const b = z.object({
    otp: z.string().optional(),
    override_reason: z.string().trim().max(200).optional(),
    latitude: z.number().min(-90).max(90).optional(),
    longitude: z.number().min(-180).max(180).optional(),
  }).parse(req.body);
  if (!['Scheduled', 'Confirmed'].includes(v.status)) throw new HttpError(409, 'This visit is not awaiting check-in.');
  if (b.override_reason) {
    if (!['admin', 'site_head'].includes(req.user.role)) throw new HttpError(403, 'Only a site head can check in without an OTP.');
    audit(req, 'visit.override_checkin', 'visit', v.id, b.override_reason);
  } else if (b.otp !== v.otp) {
    throw new HttpError(400, 'That OTP is not correct.');
  }
  run(
    `UPDATE site_visits SET status = 'Checked In', checked_in_at = ?, latitude = ?, longitude = ? WHERE id = ?`,
    nowIso(), b.latitude ?? null, b.longitude ?? null, v.id,
  );
  log('visit', 'Customer checked in at site', b.override_reason ?? '');
  score();
  broadcast('visits');
  res.json({ ok: true });
});

const validTime = (value?: string) => Boolean(value) && !Number.isNaN(Date.parse(`${value!.replace(' ', 'T').slice(0, 19)}Z`));

/** The customer said yes to the visit (usually the day before). */
sales.post('/visits/:id/confirm', (req, res) => {
  const { v, log } = visitFor(req.user, Number(req.params.id));
  if (v.status !== 'Scheduled') throw new HttpError(409, 'Only a scheduled visit can be confirmed.');
  run(`UPDATE site_visits SET status = 'Confirmed', confirmed_at = ? WHERE id = ?`, nowIso(), v.id);
  log('visit', 'Customer confirmed the site visit', formatIst(v.scheduled_at));
  broadcast('visits');
  res.json({ ok: true });
});

/** A new date and time. The same code stays valid, and the customer is sent the new time. */
sales.post('/visits/:id/reschedule', async (req, res) => {
  const { v, personId, lead: leadNow, log } = visitFor(req.user, Number(req.params.id));
  const b = z.object({ scheduled_at: z.string().min(16).max(19), reason: z.string().trim().max(200).default('') }).parse(req.body);
  if (!['Scheduled', 'Confirmed', 'No Show'].includes(v.status)) throw new HttpError(409, 'This visit can no longer be rescheduled. Book a new visit instead.');
  if (!validTime(b.scheduled_at)) throw new HttpError(400, 'That date and time is not valid.');
  if (Date.parse(`${b.scheduled_at.replace(' ', 'T').slice(0, 19)}Z`) < Date.now() - 5 * 60000) throw new HttpError(400, 'Choose a time in the future.');
  tx(() => {
    run(`UPDATE site_visits SET scheduled_at = ?, status = 'Scheduled', confirmed_at = NULL, reminder_sent = 0, reschedules = reschedules + 1 WHERE id = ?`, b.scheduled_at, v.id);
    // The matching open "Site Visit" follow-up moves too, so reminders follow the new time. On a shared lead it is the follow-up of
    // whose visit it is, of the other end of their hand-off chain, or of whoever the visit came from: it stayed with who booked it.
    const owners = personId == null ? null : [personId, otherEnd(v.lead_id, personId)?.user_id,
      ...all<{ user_id: number }>(`SELECT user_id FROM lead_work_owner WHERE kind = 'visit_from' AND ref_id = ?`, v.id).map((w) => w.user_id)].filter((id): id is number => id != null);
    run(`UPDATE tasks SET due_at = ?, reminded = 0, overdue_alerts = 0 WHERE lead_id = ? AND type = 'Site Visit' AND completed_at IS NULL AND due_at = ?${owners ? ` AND owner_id IN (${owners.map(() => '?').join(',')})` : ''}`,
      b.scheduled_at, v.lead_id, v.scheduled_at, ...(owners ?? []));
    log('visit', 'Site visit rescheduled', `${formatIst(v.scheduled_at)} → ${formatIst(b.scheduled_at)}${b.reason ? `. ${b.reason}` : ''}`);
  });
  const lead = leadNow();
  const sent = await sendAutomation('visit_confirm', lead, { visit_time: formatIst(b.scheduled_at), otp: v.otp }).catch(() => false);
  broadcast('visits');
  res.json({ ok: true, whatsapp_sent: sent });
});

sales.post('/visits/:id/complete', (req, res) => {
  const { v, personId, forPerson, lead: leadNow, score, log } = visitFor(req.user, Number(req.params.id));
  const b = z.object({
    status: z.enum(['Completed', 'No Show', 'Cancelled']),
    rating: z.number().int().min(1).max(5).optional(),
    feedback: z.string().max(1000).default(''),
    // What happens next, so no visited customer is left without a plan.
    next_step: z.enum(['', 'follow_up', 'revisit', 'negotiation']).default(''),
    next_at: z.string().min(16).max(19).optional(),
    next_type: z.string().trim().min(2).max(30).default('Call back'),
  }).parse(req.body);
  if (['Completed', 'No Show', 'Cancelled'].includes(v.status)) throw new HttpError(409, 'This visit is already closed.');
  if (b.status === 'Completed' && v.status !== 'Checked In') throw new HttpError(409, 'Check the customer in first.');
  if ((b.next_step === 'follow_up' || b.next_step === 'revisit') && !validTime(b.next_at)) throw new HttpError(400, 'Choose the date and time for the next step.');
  if ((b.next_step === 'follow_up' || b.next_step === 'revisit') && personId != null) assertOpen(memberOf(v.lead_id, personId) ?? null);
  run('UPDATE site_visits SET status = ?, rating = ?, feedback = ?, next_step = ?, closed_at = ? WHERE id = ?', b.status, b.rating ?? null, b.feedback, b.next_step, nowIso(), v.id);
  log('visit', `Site visit ${b.status.toLowerCase()}`, b.feedback);
  const owner = personId ?? get<any>('SELECT owner_id FROM leads WHERE id = ?', v.lead_id)?.owner_id ?? null;
  if (b.next_step === 'follow_up') {
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, ?, ?, ?)', v.lead_id, owner ?? req.user.id, b.next_type, b.next_at!, 'After site visit');
    logActivity(v.lead_id, 'task', `Follow-up set: ${b.next_type}`, formatIst(b.next_at!), req.user.id, forPerson);
  }
  if (b.next_step === 'revisit') {
    const otp = String(randomInt(100000, 1000000));
    const again = run(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, pickup, created_by) VALUES(?, ?, ?, ?, ?, ?, ?)`, v.lead_id, v.project_id, owner, b.next_at!, otp, v.pickup, req.user.id);
    if (personId != null) tagWork('visit', again.id, personId, v.lead_id);
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', v.lead_id, owner ?? req.user.id, 'Site Visit', b.next_at!);
    logActivity(v.lead_id, 'visit', 'Revisit scheduled', formatIst(b.next_at!), req.user.id, forPerson);
  }
  if (b.status === 'Cancelled' && v.google_event_id) {
    const calendarOwner = [owner, req.user.id].find((u) => u && isConnected(u));
    if (calendarOwner) void removeVisitFromCalendar(calendarOwner, v.google_event_id).catch(() => undefined);
  }
  if (b.status === 'Completed') {
    const lead = leadNow();
    moveForVisit(lead, b.next_step === 'negotiation' ? 'Working Deal' : 'Site Visit Done', req.user.id, personId);
    void sendAutomation('post_visit', lead).catch(() => false);
  }
  score();
  broadcast('visits');
  res.json({ ok: true });
});
