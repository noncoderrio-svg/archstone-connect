import { randomInt } from 'node:crypto';
import { Router } from 'express';
import { z } from 'zod';
import type { Role } from '../../shared/domain.ts';
import { HttpError, assertCan, permissionsFor, requirePermission, type SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, tx } from '../db.ts';
import { audit, broadcast, leadScope, notify, notifyUrgent, visibleLead, workableLead } from '../services/core.ts';
import { addVisitToCalendar, isConnected, removeVisitFromCalendar } from '../services/google.ts';
import { managerChain } from '../services/hierarchy.ts';
import { changeStage, logActivity, rescore } from '../services/leads.ts';
import { formatIst, sendAutomation } from '../services/whatsapp.ts';
import { assertFeature, featureOn } from '../services/workplace.ts';
import { MANUAL_STATUSES, canPrice, importSheet, lockedReason, makeFromPlan, priceFromRate, splitLocked } from '../services/inventory.ts';

export const sales = Router();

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
  res.json({
    units: all(
      `SELECT u.id, u.tower, u.floor, u.number, u.configuration, u.carpet_sqft, u.saleable_sqft, u.facing, u.note, u.price_lakhs, u.rate_psf, u.status, u.hold_until,
        u.held_by, u.lead_id, h.name AS held_by_name, l.name AS lead_name,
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
  const { lead_id } = z.object({ lead_id: z.number().int() }).parse(req.body);
  const lead = workableLead(req.user, lead_id);
  const hours = getSetting('hold_hours', 24);
  const { changes } = run(
    `UPDATE units SET status = 'Hold', held_by = ?, hold_until = ?, lead_id = ? WHERE id = ? AND status = 'Available'`,
    req.user.id, minutesFromNow(hours * 60), lead.id, unitId,
  );
  if (!changes) throw new HttpError(409, 'This unit is no longer available.');
  logActivity(lead.id, 'inventory', `Unit held for ${hours} hours`, '', req.user.id);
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
  }).parse(req.body);
  // Discount approvals switched off: no new discount can be asked for. Discounts already approved stay as they are.
  if (b.type === 'discount' || b.discount_percent > 0) assertFeature('discounts');
  if (b.type === 'booking') assertCan(req.user, 'unit.book');
  const lead = workableLead(req.user, b.lead_id);
  const unit = bookableUnit(b.unit_id, lead.id);
  const id = requestApproval(req.user, b.type, lead, unit, b.amount_lakhs, b.discount_percent, b.note);
  res.status(201).json({ id });
});

/** A flat that can still be booked for this customer. */
function bookableUnit(unitId: number, leadId: number) {
  const unit = get<any>('SELECT * FROM units WHERE id = ?', unitId);
  if (!unit) throw new HttpError(404, 'Unit not found.');
  if (['Booked', 'Sold'].includes(unit.status)) throw new HttpError(409, 'This unit is already booked.');
  if (unit.status === 'Hold' && unit.lead_id !== leadId) throw new HttpError(409, 'This unit is on hold for another lead.');
  return unit;
}

function requestApproval(user: SessionUser, type: 'booking' | 'discount', lead: any, unit: any, amount: number, discount: number, note: string) {
  if (type === 'booking' && get(`SELECT 1 AS x FROM approvals WHERE unit_id = ? AND type = 'booking' AND status = 'pending'`, unit.id)) {
    throw new HttpError(409, 'This flat already has a booking request waiting for approval.');
  }
  const r = run(
    `INSERT INTO approvals(type, lead_id, unit_id, amount_lakhs, discount_percent, note, requested_by) VALUES(?, ?, ?, ?, ?, ?, ?)`,
    type, lead.id, unit.id, amount, discount, note, user.id,
  );
  logActivity(lead.id, 'approval', `${type === 'booking' ? 'Booking' : 'Discount'} approval requested`, note, user.id);
  // The nearest manager who may approve gets it. Anyone else stays as the backup when there is none.
  const nearest = managerChain(user.id).find((id) => {
    const person = get<{ role: Role }>('SELECT role FROM users WHERE id = ?', id)!;
    return permissionsFor(id, person.role).includes('approval.review');
  });
  for (const u of nearest ? [{ id: nearest }] : reviewersFor(unit.project_id)) notifyUrgent(u.id, 'Approval needed', `${lead.name} · ${type}`, '/approvals');
  broadcast('approvals');
  return r.id;
}

/** Marks the flat booked, moves the customer to Booked and records the booking and any partner commission. */
function createBooking(lead: any, unitId: number, amount: number, discount: number, approvalId: number | null, actorId: number) {
  const { changes } = run(
    `UPDATE units SET status = 'Booked', lead_id = ?, held_by = NULL, hold_until = NULL
     WHERE id = ? AND (status = 'Available' OR (status = 'Hold' AND lead_id = ?))`,
    lead.id, unitId, lead.id,
  );
  if (!changes) throw new HttpError(409, 'This unit has already been booked.');
  run(`UPDATE leads SET stage = 'Booked', updated_at = ? WHERE id = ?`, nowIso(), lead.id);
  logActivity(lead.id, 'stage', `Stage: ${lead.stage} → Booked`, `₹${amount} Lakhs`, actorId);
  rescore(lead.id);
  const booking = run(
    'INSERT INTO bookings(lead_id, unit_id, approval_id, amount_lakhs, discount_percent) VALUES(?, ?, ?, ?, ?)',
    lead.id, unitId, approvalId, amount, discount,
  );
  const partner = lead.partner_id ? get<any>('SELECT id, commission_percent FROM partners WHERE id = ?', lead.partner_id) : null;
  if (partner?.commission_percent) {
    run(
      'INSERT INTO commissions(partner_id, booking_id, percent, amount_lakhs) VALUES(?, ?, ?, ?)',
      partner.id, booking.id, partner.commission_percent, Math.round(amount * partner.commission_percent * 1000) / 100000,
    );
  }
  return booking.id;
}

/** "Book flat" from the flat's own window. An admin's booking is final at once; anyone else's goes for approval. */
sales.post('/units/:id/book', (req, res) => {
  assertCan(req.user, 'unit.book');
  const b = z.object({
    lead_id: z.number().int(),
    amount_lakhs: z.number().positive(),
    discount_percent: z.number().min(0).max(50).default(0),
    note: z.string().max(500).default(''),
  }).parse(req.body);
  if (b.discount_percent > 0) assertFeature('discounts');
  const lead = workableLead(req.user, b.lead_id);
  const unit = bookableUnit(Number(req.params.id), lead.id);
  if (req.user.role !== 'admin') {
    // Anyone but an admin books through an approval, so this needs the Approvals switch too.
    assertFeature('approvals');
    const id = requestApproval(req.user, 'booking', lead, unit, b.amount_lakhs, b.discount_percent, b.note);
    return res.status(202).json({ status: 'pending', approval_id: id });
  }
  const bookingId = tx(() => createBooking(lead, unit.id, b.amount_lakhs, b.discount_percent, null, req.user.id));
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
  const { lead_id } = z.object({ lead_id: z.number().int() }).parse(req.body);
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
  const lead = workableLead(req.user, lead_id);
  if (lead.id === unit.lead_id) return res.json({ ok: true });
  const before = unit.lead_id ? get<any>('SELECT id, name FROM leads WHERE id = ?', unit.lead_id) : null;
  tx(() => {
    run('UPDATE units SET lead_id = ? WHERE id = ?', lead.id, unit.id);
    const label = `Flat ${unit.tower}-${unit.number}`;
    logActivity(lead.id, 'inventory', `${label} set to this customer`, before ? `Previously ${before.name}` : '', req.user.id);
    if (before) logActivity(before.id, 'inventory', `${label} moved to another customer`, lead.name, req.user.id);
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
  const scope = leadScope(req.user);
  const shown = approvalsShownSql(req.user);
  res.json({
    approvals: all(
      `SELECT a.*, l.name AS lead_name, u.number AS unit_number, u.tower, p.name AS project_name, r.name AS requested_by_name
       FROM approvals a JOIN leads l ON l.id = a.lead_id LEFT JOIN units u ON u.id = a.unit_id
       LEFT JOIN projects p ON p.id = u.project_id JOIN users r ON r.id = a.requested_by
       WHERE ${scope.sql} ${shown.sql} ORDER BY a.status = 'pending' DESC, a.id DESC LIMIT 100`,
      ...scope.params, ...shown.params,
    ),
  });
});

sales.post('/approvals/:id/review', requirePermission('approval.review'), (req, res) => {
  const { approve, note } = z.object({ approve: z.boolean(), note: z.string().max(300).optional() }).parse(req.body);
  const a = get<any>('SELECT * FROM approvals WHERE id = ?', Number(req.params.id));
  if (!a) throw new HttpError(404, 'Approval not found.');
  if (a.type === 'discount') assertFeature('discounts');
  if (a.status !== 'pending') throw new HttpError(409, 'This request has already been reviewed.');
  const lead = visibleLead(req.user, a.lead_id);
  if (a.requested_by === req.user.id && req.user.role !== 'admin') throw new HttpError(403, 'You cannot approve your own request.');
  const limit = getSetting('discount_limit_percent', 2);
  if (approve && req.user.role !== 'admin' && a.discount_percent > limit) {
    throw new HttpError(403, `Discounts above ${limit}% need admin approval.`);
  }
  tx(() => {
    if (approve && a.type === 'booking') createBooking(lead, a.unit_id, a.amount_lakhs, a.discount_percent, a.id, req.user.id);
    run(
      `UPDATE approvals SET status = ?, reviewed_by = ?, reviewed_at = ?, note = CASE WHEN ? != '' THEN ? ELSE note END WHERE id = ?`,
      approve ? 'approved' : 'rejected', req.user.id, nowIso(), note ?? '', note ?? '', a.id,
    );
    logActivity(a.lead_id, 'approval', `${a.type === 'booking' ? 'Booking' : 'Discount'} ${approve ? 'approved' : 'rejected'}`, note ?? '', req.user.id);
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
  const scope = leadScope(req.user);
  res.json({
    visits: all(
      `SELECT v.id, v.lead_id, v.project_id, v.scheduled_at, v.status, v.pickup, v.rating, v.feedback, v.checked_in_at, v.latitude, v.longitude,
        v.confirmed_at, v.reschedules, v.next_step, v.closed_at, v.created_at, c.name AS booked_by, l.stage AS lead_stage, l.source AS lead_source,
        (SELECT COUNT(*) FROM site_visits x WHERE x.lead_id = v.lead_id AND x.id < v.id AND x.status IN ('Checked In','Completed')) AS previous_visits,
        l.name AS lead_name, p.name AS project_name, h.name AS host_name
       FROM site_visits v JOIN leads l ON l.id = v.lead_id JOIN projects p ON p.id = v.project_id
       LEFT JOIN users h ON h.id = v.host_id LEFT JOIN users c ON c.id = v.created_by WHERE ${scope.sql} ORDER BY v.scheduled_at DESC LIMIT 2000`,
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
  }).parse(req.body);
  const lead = workableLead(req.user, b.lead_id);
  if (lead.do_not_contact) throw new HttpError(422, 'This contact is marked do not contact.');
  const otp = String(randomInt(100000, 1000000));
  const visitId = tx(() => {
    const r = run(
      `INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, pickup, created_by) VALUES(?, ?, ?, ?, ?, ?, ?)`,
      lead.id, b.project_id, lead.owner_id, b.scheduled_at, otp, b.pickup ? 1 : 0, req.user.id,
    );
    logActivity(lead.id, 'visit', 'Site visit scheduled', formatIst(b.scheduled_at), req.user.id);
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', lead.id, lead.owner_id ?? req.user.id, 'Site Visit', b.scheduled_at);
    changeStage(lead, 'Site Visit Scheduled', req.user.id);
    return r.id;
  });
  const fresh = get<any>('SELECT * FROM leads WHERE id = ?', lead.id)!;
  const confirmed = await sendAutomation('visit_confirm', fresh, { visit_time: formatIst(b.scheduled_at), otp }).catch(() => false);
  const calendarUser = [lead.owner_id, req.user.id].find((u) => u && isConnected(u));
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
  workableLead(user, v.lead_id);
  return v;
};

sales.post('/visits/:id/checkin', requirePermission('visit.checkin'), (req, res) => {
  const v = visitFor(req.user, Number(req.params.id));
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
  logActivity(v.lead_id, 'visit', 'Customer checked in at site', b.override_reason ?? '', req.user.id);
  rescore(v.lead_id);
  broadcast('visits');
  res.json({ ok: true });
});

const validTime = (value?: string) => Boolean(value) && !Number.isNaN(Date.parse(`${value!.replace(' ', 'T').slice(0, 19)}Z`));

/** The customer said yes to the visit (usually the day before). */
sales.post('/visits/:id/confirm', (req, res) => {
  const v = visitFor(req.user, Number(req.params.id));
  if (v.status !== 'Scheduled') throw new HttpError(409, 'Only a scheduled visit can be confirmed.');
  run(`UPDATE site_visits SET status = 'Confirmed', confirmed_at = ? WHERE id = ?`, nowIso(), v.id);
  logActivity(v.lead_id, 'visit', 'Customer confirmed the site visit', formatIst(v.scheduled_at), req.user.id);
  broadcast('visits');
  res.json({ ok: true });
});

/** A new date and time. The same code stays valid, and the customer is sent the new time. */
sales.post('/visits/:id/reschedule', async (req, res) => {
  const v = visitFor(req.user, Number(req.params.id));
  const b = z.object({ scheduled_at: z.string().min(16).max(19), reason: z.string().trim().max(200).default('') }).parse(req.body);
  if (!['Scheduled', 'Confirmed', 'No Show'].includes(v.status)) throw new HttpError(409, 'This visit can no longer be rescheduled. Book a new visit instead.');
  if (!validTime(b.scheduled_at)) throw new HttpError(400, 'That date and time is not valid.');
  if (Date.parse(`${b.scheduled_at.replace(' ', 'T').slice(0, 19)}Z`) < Date.now() - 5 * 60000) throw new HttpError(400, 'Choose a time in the future.');
  tx(() => {
    run(`UPDATE site_visits SET scheduled_at = ?, status = 'Scheduled', confirmed_at = NULL, reminder_sent = 0, reschedules = reschedules + 1 WHERE id = ?`, b.scheduled_at, v.id);
    // The matching open "Site Visit" follow-up moves too, so reminders follow the new time.
    run(`UPDATE tasks SET due_at = ?, reminded = 0, overdue_alerts = 0 WHERE lead_id = ? AND type = 'Site Visit' AND completed_at IS NULL AND due_at = ?`, b.scheduled_at, v.lead_id, v.scheduled_at);
    logActivity(v.lead_id, 'visit', 'Site visit rescheduled', `${formatIst(v.scheduled_at)} → ${formatIst(b.scheduled_at)}${b.reason ? `. ${b.reason}` : ''}`, req.user.id);
  });
  const lead = get<any>('SELECT * FROM leads WHERE id = ?', v.lead_id)!;
  const sent = await sendAutomation('visit_confirm', lead, { visit_time: formatIst(b.scheduled_at), otp: v.otp }).catch(() => false);
  broadcast('visits');
  res.json({ ok: true, whatsapp_sent: sent });
});

sales.post('/visits/:id/complete', (req, res) => {
  const v = visitFor(req.user, Number(req.params.id));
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
  run('UPDATE site_visits SET status = ?, rating = ?, feedback = ?, next_step = ?, closed_at = ? WHERE id = ?', b.status, b.rating ?? null, b.feedback, b.next_step, nowIso(), v.id);
  logActivity(v.lead_id, 'visit', `Site visit ${b.status.toLowerCase()}`, b.feedback, req.user.id);
  const owner = get<any>('SELECT owner_id FROM leads WHERE id = ?', v.lead_id)?.owner_id ?? null;
  if (b.next_step === 'follow_up') {
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, ?, ?, ?)', v.lead_id, owner ?? req.user.id, b.next_type, b.next_at!, 'After site visit');
    logActivity(v.lead_id, 'task', `Follow-up set: ${b.next_type}`, formatIst(b.next_at!), req.user.id);
  }
  if (b.next_step === 'revisit') {
    const otp = String(randomInt(100000, 1000000));
    run(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, pickup, created_by) VALUES(?, ?, ?, ?, ?, ?, ?)`, v.lead_id, v.project_id, owner, b.next_at!, otp, v.pickup, req.user.id);
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', v.lead_id, owner ?? req.user.id, 'Site Visit', b.next_at!);
    logActivity(v.lead_id, 'visit', 'Revisit scheduled', formatIst(b.next_at!), req.user.id);
  }
  if (b.status === 'Cancelled' && v.google_event_id) {
    const lead = get<any>('SELECT owner_id FROM leads WHERE id = ?', v.lead_id);
    const owner = [lead?.owner_id, req.user.id].find((u) => u && isConnected(u));
    if (owner) void removeVisitFromCalendar(owner, v.google_event_id).catch(() => undefined);
  }
  if (b.status === 'Completed') {
    const lead = get<any>('SELECT * FROM leads WHERE id = ?', v.lead_id)!;
    changeStage(lead, b.next_step === 'negotiation' ? 'Working Deal' : 'Site Visit Done', req.user.id);
    void sendAutomation('post_visit', lead).catch(() => false);
  }
  rescore(v.lead_id);
  broadcast('visits');
  res.json({ ok: true });
});
