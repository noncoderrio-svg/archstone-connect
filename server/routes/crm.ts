import { Router, type Request } from 'express';
import { z } from 'zod';
import { BUYER_FIELDS, CLOSING_ROLES, DEFAULT_LABELS, DISPOSITIONS, SOURCES, isManager, isViewOnly } from '../../shared/domain.ts';
import { HttpError, assertCan, requirePermission, type SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, setSetting, tx } from '../db.ts';
import { audit, broadcast, maskPhone, normalizePhone, phoneMasked, presentLead } from '../services/core.ts';
import { campaignOnlySql, clauseSql, leadFilters, leadSort } from '../services/filters.ts';
import { buyersFor, homesFor } from '../services/matching.ts';
import { assignLead, changeStage, ingestLead, logActivity, markResponded, rescore } from '../services/leads.ts';
import { draftReply, summarize } from '../services/ai.ts';
import { sendAutomation } from '../services/whatsapp.ts';
import { eraseDocuments } from './postsales.ts';
import { eraseLeadCalls } from '../services/phoneCalls.ts';
import { eraseAiDetail, eraseLeadAi } from '../services/aiExec/erase.ts';
import { featureOn } from '../services/workplace.ts';
import { inboxNumberSql } from './messaging.ts';
import { approvalsShownSql } from './sales.ts';
import { noteLeadOpen, openFlagCount } from '../services/watch.ts';
import { partnerSeen } from '../services/partnerClaims.ts';
import { protectionOf } from '../services/protection.ts';
import { allowedAssignees, assignLeads, autoDistribute, changeLeadStage, createFollowUp } from '../services/leadWrites.ts';
import { CALL_ANYWAY_TITLE, DISMISS_MAX_IDS, callWarning, duplicateGroupCount, duplicateLeads, duplicatesChanged, flagFilter, leadFlags } from '../services/leadFlags.ts';
import { dismissDuplicates, duplicatesPage } from '../services/duplicates.ts';
import { leavePresence, livePeople, touchPresence, type LivePerson } from '../services/leadPresence.ts';
import {
  NOT_A_COPY_SQL, addPeople, anyShared, assertSharingOn, canSeeWork, canShare, changePerson, closePart, deleteOwnSide, eraseSharedLead, giveOpenWork, isShared,
  holderFor, leadView, listedTaskSql, mayOpenPeople, memberOf, membersOf, mergeSharedLeads, movePart, onlyPartSeen, otherEnd, partFor, partLead, peopleOn, peopleOptions, peoplePage, personSql,
  removeOwnMark, removePerson, restoreOwnSide, scorePart, shareLeads, sharedRules, shownApproval, stopEveryone, syncSharedLead, takesWork, tellAdmins, updatePart, viewLead, visitWordsSql,
  workLead, workPeople, workRows, workSql,
  type Member, type PartFields,
} from '../services/sharedLeads.ts';

export const crm = Router();

const id = (v: unknown) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n <= 0) throw new HttpError(400, 'Invalid id.');
  return n;
};

const leadFields = z.object({
  name: z.string().trim().min(2, 'Please enter a name.').max(100),
  phone: z.string().min(8).max(20),
  email: z.union([z.email(), z.literal('')]).optional(),
  source: z.enum(SOURCES).default('Manual'),
  project_id: z.number().int().nullish(),
  configuration: z.string().max(60).optional(),
  budget_lakhs: z.number().positive().max(100000).nullish(),
  preferred_location: z.string().max(100).optional(),
  timeline: z.string().max(40).optional(),
  notes: z.string().max(2000).optional(),
  wa_opt_in: z.boolean().optional(),
  wa_opt_in_source: z.string().max(120).optional(),
});

/** Whose part of a shared lead to change. Left out, or not theirs to see: their own (an admin must choose). */
const personId = z.object({ person_id: z.number().int().nullish() });
const personIn = (body: unknown) => personId.parse(body ?? {}).person_id ?? null;
/** The timeline option for a write on someone's part. */
const forPart = (part: Member | null) => (part ? { for: part.user_id } : {});

// ---------- What a tag or a dot may say about colleagues ----------
// On a shared lead nobody but an admin may learn that a colleague works it, so these keep only people the viewer may see.
type Flag = { where: string[]; params: (string | number)[] };

/** The tag filters of the list. `shared` is for admins only; for everyone else it is ignored like any unknown flag. */
function tagFilter(flag: unknown, user: SessionUser): Flag {
  if (flag === 'shared') return { where: user.role === 'admin' ? ['l.shared = 1'] : [], params: [] };
  const base = flagFilter(flag, user);
  const people = workPeople(user);
  if (people === 'all' || !base.where.length || !anyShared()) return base;
  if (flag === 'repeat') {
    return { where: [...base.where, `(l.shared = 0 OR EXISTS (SELECT 1 FROM activities a WHERE a.lead_id = l.id AND a.type = 'enquiry' AND a.title LIKE 'Enquired again%' AND ${workSql(user, 'activities', 'a')}))`], params: base.params };
  }
  // 'callers' counts, on a shared lead, only the people whose call or comment the viewer reads: see peopleSql in leadFlags.ts.
  return base;
}

/** The leads of a page that are shared, for the two filters below. Empty for an admin, who sees everyone. */
function hiddenOn(ids: number[], user: SessionUser): Set<number> {
  if (user.role === 'admin' || !ids.length || !anyShared()) return new Set();
  return new Set(all<{ lead_id: number }>('SELECT DISTINCT lead_id FROM lead_members WHERE lead_id IN (SELECT value FROM json_each(?))', JSON.stringify(ids)).map((r) => r.lead_id));
}
const sees = (user: SessionUser, userId: number) => { const p = workPeople(user); return p === 'all' || p.users.includes(userId); };

function flagsFor(ids: number[], user: SessionUser) {
  const flags = leadFlags(ids, user);
  for (const leadId of hiddenOn(ids, user)) {
    const f = flags.get(leadId);
    if (!f) continue;
    f.enquiries = 1 + get<{ n: number }>(
      `SELECT COUNT(*) n FROM activities a WHERE a.lead_id = ? AND a.type = 'enquiry' AND a.title LIKE 'Enquired again%' AND ${workSql(user, 'activities', 'a')}`, leadId,
    )!.n;
  }
  return flags;
}

function liveFor(ids: number[], user: SessionUser): Map<number, { name: string; mode: string }[]> {
  const hidden = hiddenOn(ids, user);
  const everyone: (leadIds: number[], viewerId: number, viewer?: SessionUser) => Map<number, LivePerson[]> = livePeople;
  const out = new Map<number, { name: string; mode: string }[]>();
  for (const [leadId, list] of everyone(ids, user.id, user)) {
    const shown = hidden.has(leadId) ? list.filter((p) => sees(user, p.user_id)) : list;
    if (shown.length) out.set(leadId, shown.map((p) => ({ name: p.name, mode: p.mode })));
  }
  return out;
}

// ---------- List ----------
crm.get('/leads', (req, res) => {
  const v = leadView(req.user);
  const q = req.query as Record<string, string | undefined>;
  const viewer = req.user;
  // Tag filters (repeat enquiry, possible duplicate, several callers, shared) narrow the list and every count beside it.
  const flag = tagFilter(q.flag, req.user);
  const withFlag = (c: ReturnType<typeof leadFilters>) => ({ where: [...c.where, ...flag.where], params: [...c.params, ...flag.params] });
  const filter = withFlag(leadFilters(q, { viewer }));
  const whereSql = v.sql + clauseSql(filter);
  const params = filter.params;
  const pageSize = q.board === '1' ? 300 : 40;
  const page = Math.max(1, Number(q.page) || 1);
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM ${v.from} l WHERE ${whereSql}`, ...params)!.n;
  // Stage counts ignore the chosen stage, so the other tabs still show their numbers.
  const others = withFlag(leadFilters(q, { skipStage: true, viewer }));
  const stageCounts = all<{ stage: string; n: number }>(
    `SELECT l.stage, COUNT(*) n FROM ${v.from} l WHERE ${v.sql}${clauseSql(others)} GROUP BY l.stage`,
    ...others.params,
  );
  const rows = all<any>(
    `SELECT l.id, l.name, l.phone, l.email, l.source, l.stage, l.configuration, l.budget_lakhs, l.temperature, l.score, l.labels,
       l.created_at, l.last_activity_at, l.unread_count, l.do_not_contact, l.wa_opted_out_at, l.wa_opt_in,
       l.utm_campaign, l.adset, l.ad, l.last_disposition, l.shared,
       (SELECT a.body FROM activities a WHERE a.lead_id = l.id AND a.body != '' AND a.hidden_at IS NULL AND a.type != 'manager_note' AND a.title != '${CALL_ANYWAY_TITLE}' AND ${workSql(viewer, 'activities', 'a')} ORDER BY a.id DESC LIMIT 1) AS last_comment,
       (SELECT ${personSql(viewer, 'u2', 'a.lead_id')} FROM activities a JOIN users u2 ON u2.id = a.actor_id WHERE a.lead_id = l.id AND a.hidden_at IS NULL AND a.type != 'manager_note' AND ${workSql(viewer, 'activities', 'a')} ORDER BY a.id DESC LIMIT 1) AS last_actor,
       p.name AS project_name, u.name AS owner_name, cl.name AS call_list_name, cl.kind AS call_list_kind,
       (SELECT MIN(t.due_at) FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL AND ${workSql(viewer, 'tasks', 't')} AND ${listedTaskSql(viewer, 't')}) AS next_task_at
     FROM ${v.from} l LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users u ON u.id = l.owner_id LEFT JOIN call_lists cl ON cl.id = l.call_list_id
     WHERE ${whereSql} ORDER BY ${leadSort(q)} LIMIT ? OFFSET ?`,
    ...params, pageSize, (page - 1) * pageSize,
  );
  // Result tabs count everything except the result itself, so each tab keeps its number.
  const otherResults = withFlag(leadFilters({ ...q, disposition: undefined }, { viewer }));
  const resultCounts = all<{ result: string; n: number }>(
    `SELECT l.last_disposition AS result, COUNT(*) n FROM ${v.from} l WHERE ${v.sql}${clauseSql(otherResults)} AND l.last_disposition != '' GROUP BY l.last_disposition`,
    ...otherResults.params,
  );
  // Counted among the same kind of leads as the page (and list), so the Unassigned chip matches what it opens.
  const sameKind = leadFilters({ kind: q.kind, list: q.list }, { viewer });
  const unassigned = get<{ n: number }>(
    `SELECT COUNT(*) n FROM ${v.from} l WHERE ${v.sql}${clauseSql(sameKind)} AND l.owner_id IS NULL`, ...sameKind.params,
  )!.n;
  // On the Leads page: how many calling-list numbers are kept on the Campaign leads page instead.
  const campaignHidden = q.kind === 'enquiries' && featureOn('dialer')
    ? get<{ n: number }>(`SELECT COUNT(*) n FROM ${v.from} l WHERE ${v.sql} AND ${campaignOnlySql(viewer)}`)!.n
    : null;
  // For managers: how many of these leads two or more people called or commented on this week.
  const team = tagFilter('callers', req.user);
  const severalCallers = req.user.permissions.includes('lead.reassign')
    ? get<{ n: number }>(`SELECT COUNT(*) n FROM ${v.from} l WHERE ${v.sql}${clauseSql(sameKind)}${clauseSql(team)}`, ...sameKind.params, ...team.params)!.n
    : null;
  const flags = flagsFor(rows.map((r) => r.id), req.user);
  const live = liveFor(rows.map((r) => r.id), req.user);
  const shared = req.user.role === 'admin' ? peopleOn(rows.filter((r) => r.shared).map((r) => r.id)) : null;
  res.json({
    campaign_hidden: campaignHidden,
    several_callers: severalCallers,
    // For the "Duplicates (N)" button on the Leads page (at most a minute old).
    duplicate_groups: q.kind === 'campaign' ? null : duplicateGroupCount(req.user),
    leads: rows.map((r) => ({ ...presentLead(req.user, r), flags: flags.get(r.id), live: live.get(r.id) ?? [], ...(shared?.has(r.id) ? { people: shared.get(r.id) } : {}) })),
    total, page, pageSize,
    stage_counts: Object.fromEntries(stageCounts.map((s) => [s.stage, s.n])),
    result_counts: Object.fromEntries(resultCounts.map((r) => [r.result, r.n])),
    unassigned,
    actions: taskTypes(viewer),
  });
});

/** The kinds of follow-up to filter by. The words are typed by people, so on shared leads only the viewer's own count. */
const taskTypes = (user: SessionUser) => all<{ type: string }>(
  `SELECT DISTINCT t.type FROM tasks t ${anyShared() ? `WHERE ${workSql(user, 'tasks', 't')}` : ''} ORDER BY t.type`,
).map((t) => t.type);

const csvCell = (v: unknown) => {
  let s = String(v ?? '');
  if (/^[=+\-@]/.test(s)) s = `'${s}`; // Stops spreadsheets running a cell as a formula.
  return `"${s.replace(/"/g, '""')}"`;
};

/** Each list narrows to what fits the one before: campaign, then ad set, then ad. */
crm.get('/leads-campaigns', (req, res) => {
  const v = leadView(req.user);
  const { campaign, adset } = req.query as Record<string, string | undefined>;
  const values = (column: string, extra: string, ...params: string[]) => all<{ v: string }>(
    `SELECT DISTINCT ${column} AS v FROM ${v.from} l WHERE ${v.sql} AND ${column} != '' ${extra} ORDER BY v LIMIT 300`,
    ...params,
  ).map((r) => r.v);
  const inCampaign = campaign ? 'AND l.utm_campaign = ?' : '';
  const inAdset = adset ? 'AND l.adset = ?' : '';
  const scoped = campaign ? [campaign] : [];
  res.json({
    campaigns: values('l.utm_campaign', ''),
    adsets: values('l.adset', inCampaign, ...scoped),
    ads: values('l.ad', `${inCampaign} ${inAdset}`, ...scoped, ...(adset ? [adset] : [])),
  });
});

/** Who is working which of these leads right now, for the list's live dots. Only leads this person can see. */
crm.get('/leads-live', (req, res) => {
  const ids = String(req.query.ids ?? '').split(',').map(Number).filter((n) => Number.isInteger(n) && n > 0).slice(0, 300);
  const v = leadView(req.user);
  const visible = ids.length
    ? all<{ id: number }>(`SELECT l.id FROM ${v.from} l WHERE l.id IN (SELECT value FROM json_each(?)) AND ${v.sql}`, JSON.stringify(ids)).map((r) => r.id)
    : [];
  res.json({ live: Object.fromEntries(liveFor(visible, req.user)) });
});

crm.get('/leads/export', requirePermission('lead.export'), (req, res) => {
  const v = leadView(req.user);
  const base = leadFilters(req.query, { viewer: req.user });
  const flag = tagFilter(req.query.flag, req.user);
  const filter = { where: [...base.where, ...flag.where], params: [...base.params, ...flag.params] };
  const rows = all<any>(
    `SELECT l.name, l.phone, l.email, l.source, l.stage, p.name AS project, l.configuration, l.budget_lakhs, u.name AS assigned_to, l.created_at
     FROM ${v.from} l LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users u ON u.id = l.owner_id
     WHERE ${v.sql}${clauseSql(filter)} ORDER BY ${leadSort(req.query)}`,
    ...filter.params,
  ).map((r) => presentLead(req.user, r) as any);
  audit(req, 'lead.export', 'lead', '', `${rows.length} rows`);
  const header = ['name', 'phone', 'email', 'source', 'stage', 'project', 'configuration', 'budget_lakhs', 'assigned_to', 'created_at'];
  const csv = [header.join(','), ...rows.map((r) => header.map((h) => csvCell(r[h])).join(','))].join('\n');
  res.setHeader('Content-Type', 'text/csv; charset=utf-8');
  res.setHeader('Content-Disposition', 'attachment; filename="archstone-leads.csv"');
  res.send(`ï»¿${csv}`);
});

// ---------- Create and import ----------
crm.post('/leads', async (req, res) => {
  assertCan(req.user, 'lead.create');
  const input = leadFields.parse(req.body);
  const assignSelf = ['closing_manager', 'telecaller'].includes(req.user.role);
  const result = ingestLead(
    {
      ...input,
      owner_id: assignSelf ? req.user.id : undefined,
      wa_opt_in_source: input.wa_opt_in ? input.wa_opt_in_source || `Confirmed by ${req.user.name}` : undefined,
    },
    req.user.id,
  );
  if (assignSelf && result.created && req.user.role === 'telecaller') {
    run('UPDATE leads SET presales_id = ? WHERE id = ?', req.user.id, result.id);
  }
  if (result.created) {
    const lead = get<any>('SELECT * FROM leads WHERE id = ?', result.id)!;
    await sendAutomation('welcome', lead);
  }
  res.status(result.created ? 201 : 200).json(result);
});

crm.post('/leads/import', requirePermission('lead.import'), (req, res) => {
  const body = z
    .object({
      rows: z.array(z.record(z.string(), z.string())).min(1).max(10000),
      source: z.enum(SOURCES).default('Sheet Upload'),
      consent_source: z.string().max(120).optional(),
    })
    .parse(req.body);
  const summary = { created: 0, duplicates: 0, failed: [] as { row: number; reason: string }[] };
  body.rows.forEach((row, i) => {
    try {
      const budget = Number(row.budget_lakhs);
      const project = row.project ? get<any>('SELECT id FROM projects WHERE name = ? COLLATE NOCASE', row.project) : undefined;
      if (!row.name || !row.phone) throw new Error('Name and phone are required.');
      const r = ingestLead({
        name: row.name,
        phone: row.phone,
        email: row.email,
        source: body.source,
        project_id: project?.id,
        configuration: row.configuration,
        budget_lakhs: budget > 0 ? budget : null,
        notes: row.notes,
        wa_opt_in: Boolean(body.consent_source),
        wa_opt_in_source: body.consent_source,
      }, req.user.id);
      if (r.created) summary.created++;
      else summary.duplicates++;
    } catch (e) {
      summary.failed.push({ row: i + 2, reason: (e as Error).message });
    }
  });
  audit(req, 'lead.import', 'lead', '', `${summary.created} created, ${summary.duplicates} duplicates, ${summary.failed.length} failed`);
  res.json({ ...summary, failed: summary.failed.slice(0, 50) });
});

// ---------- Lead 360 ----------
crm.get('/leads/:id', (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  const admin = req.user.role === 'admin';
  const work = (table: Parameters<typeof workSql>[1], alias: string) => workSql(req.user, table, alias);
  const person = (alias: string, leadExpr: string) => personSql(req.user, alias, leadExpr);
  noteLeadOpen(req.user.id); // many leads opened quickly is flagged to admins
  // Who opened which customer, at most once per person per lead every 30 minutes.
  if (featureOn('kyc') && !get(`SELECT 1 AS x FROM audit_log WHERE action = 'lead.view' AND actor_id = ? AND entity_id = ? AND created_at > ?`, req.user.id, String(lead.id), minutesFromNow(-30))) {
    audit(req, 'lead.view', 'lead', lead.id);
  }
  const project = lead.project_id ? get('SELECT * FROM projects WHERE id = ?', lead.project_id) : null;
  const flags = flagsFor([lead.id], req.user).get(lead.id)!;
  const partnerId = partnerSeen(req.user, lead.id);
  res.json({
    flags,
    duplicates: duplicateLeads(flags.duplicate_ids, req.user),
    live: liveFor([lead.id], req.user).get(lead.id) ?? [],
    ...(admin ? { can_share: canShare(lead) } : {}),
    lead: presentLead(req.user, {
      ...lead,
      owner_name: get<any>('SELECT name FROM users WHERE id = ?', lead.owner_id)?.name ?? null,
      presales_name: get<any>('SELECT name FROM users WHERE id = ?', lead.presales_id)?.name ?? null,
      partner_id: partnerId,
      partner_name: partnerId ? get<any>('SELECT name FROM partners WHERE id = ?', partnerId)?.name ?? null : null,
    }),
    project,
    calls: all(
      `SELECT c.id, c.status, c.duration_seconds, c.simulated, c.created_at, c.recording_url != '' AS has_recording, ${person('u', 'c.lead_id')} AS caller,
         (c.provider_id NOT LIKE 'phone-%' OR c.synced_duration = 1) AS exact,
         (SELECT r.id FROM call_recordings r WHERE r.call_id = c.id AND r.deleted_at IS NULL ORDER BY r.id LIMIT 1) AS recording_id,
         (SELECT r.simulated FROM call_recordings r WHERE r.call_id = c.id AND r.deleted_at IS NULL ORDER BY r.id LIMIT 1) AS recording_simulated
       FROM calls c JOIN users u ON u.id = c.user_id WHERE c.lead_id = ? AND ${work('calls', 'c')} ORDER BY c.id DESC LIMIT 20`,
      lead.id,
    ),
    // A part switched off in Settings → Features is left out here. Its data stays.
    // Why this lead keeps its owner (hot, follow-up, visit, negotiation, booked), or null.
    protection: protectionOf(lead),
    documents: isViewOnly(req.user.role) || !featureOn('kyc_docs') ? [] : all(
      `SELECT d.id, d.type, d.filename, d.size, d.status, d.drive_file_id != '' AS in_drive, d.created_at, ${person('u', 'd.lead_id')} AS uploaded_by_name
       FROM documents d LEFT JOIN users u ON u.id = d.uploaded_by WHERE d.lead_id = ? AND ${work('documents', 'd')} ORDER BY d.id DESC`,
      lead.id,
    ),
    booking: featureOn('bookings') ? get(`SELECT b.id, b.status FROM bookings b WHERE b.lead_id = ? AND b.status = 'active' AND ${work('bookings', 'b')} ORDER BY b.id DESC LIMIT 1`, lead.id) ?? null : null,
    timeline: all(
      `SELECT a.id, a.type, a.title, a.body, a.created_at, ${person('u', 'a.lead_id')} AS actor FROM activities a LEFT JOIN users u ON u.id = a.actor_id
       WHERE a.lead_id = ? AND a.hidden_at IS NULL AND ${work('activities', 'a')} ${admin ? `AND ${NOT_A_COPY_SQL}` : ''} AND (a.type != 'manager_note' OR ?) ORDER BY a.id DESC LIMIT 200`,
      lead.id, isManager(req.user.role) ? 1 : 0,
    ),
    tasks: all(
      // Open follow-ups of a part the office closed are kept, but not shown.
      `SELECT t.*, ${person('u', 't.lead_id')} AS owner_name FROM tasks t JOIN users u ON u.id = t.owner_id
       WHERE t.lead_id = ? AND ${work('tasks', 't')} AND (t.completed_at IS NOT NULL OR ${listedTaskSql(req.user, 't')}) ORDER BY t.completed_at IS NOT NULL, t.due_at`,
      lead.id,
    ),
    visits: !featureOn('visits') ? [] : all(
      `SELECT v.id, v.scheduled_at, v.status, CASE WHEN ${visitWordsSql(req.user, 'v')} THEN v.rating END AS rating, CASE WHEN ${visitWordsSql(req.user, 'v')} THEN v.feedback ELSE '' END AS feedback, v.pickup, p.name AS project_name FROM site_visits v
       JOIN projects p ON p.id = v.project_id WHERE v.lead_id = ? AND ${work('site_visits', 'v')} ORDER BY v.scheduled_at DESC`,
      lead.id,
    ),
    approvals: !featureOn('approvals') ? [] : all<any>(`SELECT a.* FROM approvals a WHERE a.lead_id = ? AND ${work('approvals', 'a')} ${featureOn('discounts') ? '' : `AND a.type != 'discount'`} ORDER BY a.id DESC`, lead.id)
      .map((a) => shownApproval(req.user, a)),
  });
});

crm.patch('/leads/:id', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const input = leadFields.partial().omit({ wa_opt_in: true, wa_opt_in_source: true, source: true }).extend({
    labels: z.array(z.string().trim().min(1).max(30)).max(12).optional(),
    do_not_contact: z.boolean().optional(),
    profile: z.partialRecord(z.enum(BUYER_FIELDS.map((f) => f.key) as [string, ...string[]]), z.string().trim().max(200)).optional(),
  }).parse(req.body);
  const phone = input.phone ? normalizePhone(input.phone) : lead.phone;
  if (phone !== lead.phone && get('SELECT 1 AS x FROM leads WHERE phone = ? AND id != ?', phone, lead.id)) {
    throw new HttpError(409, 'Another lead already has this phone number.');
  }
  if (input.phone && phoneMasked(req.user)) throw new HttpError(403, 'Phone numbers are hidden for your role.');
  if (isShared(lead.id)) {
    editSharedLead(req, lead, { ...input, ...(input.phone ? { phone } : {}) }, personIn(req.body));
    return res.json({ ok: true });
  }
  run(
    `UPDATE leads SET name = ?, phone = ?, email = ?, project_id = ?, configuration = ?, budget_lakhs = ?, preferred_location = ?,
       timeline = ?, notes = ?, labels = ?, do_not_contact = ?, updated_at = ? WHERE id = ?`,
    input.name ?? lead.name, phone, input.email ?? lead.email,
    input.project_id === undefined ? lead.project_id : input.project_id,
    input.configuration ?? lead.configuration,
    input.budget_lakhs === undefined ? lead.budget_lakhs : input.budget_lakhs,
    input.preferred_location ?? lead.preferred_location, input.timeline ?? lead.timeline, input.notes ?? lead.notes,
    input.labels ? JSON.stringify(input.labels) : lead.labels,
    input.do_not_contact === undefined ? lead.do_not_contact : input.do_not_contact ? 1 : 0,
    nowIso(), lead.id,
  );
  if (input.profile) run('UPDATE leads SET profile = ? WHERE id = ?', JSON.stringify({ ...JSON.parse(lead.profile), ...input.profile }), lead.id);
  if (input.do_not_contact !== undefined && Boolean(lead.do_not_contact) !== input.do_not_contact) {
    logActivity(lead.id, 'compliance', input.do_not_contact ? 'Marked do not contact' : 'Do not contact removed', '', req.user.id);
    audit(req, 'lead.do_not_contact', 'lead', lead.id, String(input.do_not_contact));
  }
  rescore(lead.id);
  broadcast('leads');
  res.json({ ok: true });
});

/** What an edit of a shared lead carries. */
interface SharedEdit {
  name?: string; phone?: string; email?: string; project_id?: number | null; configuration?: string; budget_lakhs?: number | null; preferred_location?: string;
  timeline?: string; notes?: string; labels?: string[]; do_not_contact?: boolean; profile?: Record<string, string | undefined>;
}

/**
 * Edits to a shared lead. The name and number are the customer's, the same for everyone. Everything else belongs to one person's
 * part. An admin's correction of the customer's details goes to every part; their own tags, notes and profile need a person.
 */
function editSharedLead(req: Request, lead: any, input: SharedEdit, person: number | null) {
  const admin = req.user.role === 'admin';
  // A form sends every field, so a value that is still the same is not a change. Written to every part, the main person's values
  // would replace what each of the others found out. The app trims what it sends.
  const base = admin && person != null ? partLead(lead.id, person) ?? lead : lead;
  const same = (a: unknown, b: unknown) => String(a ?? '').trim() === String(b ?? '').trim();
  const needs: PartFields = {};
  for (const key of ['email', 'configuration', 'budget_lakhs', 'preferred_location', 'timeline'] as const) {
    if (input[key] !== undefined && !same(input[key], base[key])) Object.assign(needs, { [key]: input[key] });
  }
  const project = input.project_id !== undefined && input.project_id !== base.project_id ? input.project_id : undefined;
  const written: PartFields = {};
  if (input.notes !== undefined && input.notes !== base.notes) written.notes = input.notes;
  if (input.labels && JSON.stringify(input.labels) !== base.labels) written.labels = JSON.stringify(input.labels);
  const known = JSON.parse(base.profile);
  // An empty answer to a question that has none yet is not a change either.
  const answers = Object.fromEntries(Object.entries(input.profile ?? {}).filter(([key, value]) => value || known[key]));
  const profile = input.profile ? JSON.stringify({ ...known, ...answers }) : base.profile;
  if (profile !== base.profile) written.profile = profile;

  tx(() => {
    const part = !admin || person != null || Object.keys(written).length ? partFor(req.user, lead, person) : null;
    if (input.name !== undefined || input.phone !== undefined) run('UPDATE leads SET name = ?, phone = ? WHERE id = ?', input.name ?? lead.name, input.phone ?? lead.phone, lead.id);
    // The pre-sales of a lead the main person holds edits that very lead: see chainOf.
    const mainId = get<any>('SELECT owner_id FROM leads WHERE id = ?', lead.id)?.owner_id;
    const main = part != null && (part.user_id === mainId || otherEnd(lead.id, part.user_id)?.user_id === mainId);
    const toLead: PartFields = admin || main ? { ...needs } : {};
    if (part?.user_id === mainId && written.notes !== undefined) toLead.notes = written.notes;
    if (part?.user_id === mainId && written.profile !== undefined) toLead.profile = written.profile;
    if (admin) {
      if (Object.keys(needs).length) for (const m of membersOf(lead.id, 'on_lead')) updatePart(lead.id, m.user_id, needs);
      if (project !== undefined) (part ? written : toLead).project_id = project;
    } else {
      Object.assign(written, needs, project !== undefined ? { project_id: project } : {});
    }
    // The lead row keeps the main person's version, for the admin's list.
    const keys = Object.keys(toLead) as (keyof PartFields)[];
    if (keys.length) run(`UPDATE leads SET ${keys.map((k) => `${k} = ?`).join(', ')} WHERE id = ?`, ...keys.map((k) => toLead[k] as string | number | null), lead.id);
    if (part && (!admin || Object.keys(written).length)) updatePart(lead.id, part.user_id, written);
    if (input.do_not_contact !== undefined) markShared(req, lead, part, input.do_not_contact);
    if (part) scorePart(lead.id, part.user_id);
    else if (Object.keys(needs).length) scorePart(lead.id);
    else syncSharedLead(lead.id);
  });
  broadcast('leads');
}

/** Do not contact on a shared lead: one person's part, or, for an admin who names nobody, everyone. */
function markShared(req: Request, lead: any, part: Member | null, on: boolean) {
  if (!part) return stopEveryone({ user: req.user, ip: req.ip }, lead.id, on);
  if (req.user.role === 'admin') {
    if (on !== (part.status === 'closed')) changePerson({ user: req.user, ip: req.ip }, lead.id, part.user_id, { status: on ? 'closed' : 'active' });
    return;
  }
  if (on === !takesWork(part)) return;
  if (on) closePart(lead.id, part.user_id, 'do_not_contact', req.user.id);
  else removeOwnMark(lead.id, part.user_id, req.user.id);
  logActivity(lead.id, 'compliance', on ? 'Marked do not contact' : 'Do not contact removed', '', req.user.id, forPart(part));
  audit(req, 'lead.do_not_contact', 'lead', lead.id, String(on));
}

/** A note for managers only. Agents, their AI summaries and the lead list never see it. */
crm.post('/leads/:id/manager-note', (req, res) => {
  if (!isManager(req.user.role)) throw new HttpError(403, 'Only managers can add this note.');
  const lead = viewLead(req.user, id(req.params.id));
  const { body } = z.object({ body: z.string().trim().min(1).max(1000) }).parse(req.body);
  run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'manager_note', 'Manager note', ?, ?)`, lead.id, body, req.user.id);
  broadcast('leads');
  res.status(201).json({ ok: true });
});

/** Before a call: who else called in the last 30 minutes or is on a call now, and whose lead it is. Warns only; never blocks. */
crm.get('/leads/:id/recent-callers', (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  res.json(callWarning(lead, req.user, { dialer: req.query.dialer === '1' }));
});

/**
 * The person chose "Call anyway" and the call was placed: a note on the lead says who had called before, so managers can see it.
 * The screens send this only after the call started. Written directly so the lead does not look freshly worked because of it,
 * and it never counts as a comment or as the lead's last comment.
 */
crm.post('/leads/:id/call-anyway', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const { dialer } = z.object({ dialer: z.boolean().optional() }).parse(req.body ?? {});
  const { warning } = callWarning(lead, req.user, { dialer });
  run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', ?, ?, ?)`,
    lead.id, CALL_ANYWAY_TITLE, warning ?? 'No warning was showing any more.', req.user.id);
  broadcast('leads');
  res.status(201).json({ ok: true });
});

/** A heartbeat from an open lead page: viewing, on a call, or leaving. Kept in memory only, never saved. */
crm.post('/leads/:id/presence', (req, res) => {
  const { mode } = z.object({ mode: z.enum(['viewing', 'calling', 'leave']) }).parse(req.body);
  // Being on a call is working the lead: a role that may only view leads cannot say it is calling.
  const lead = mode === 'calling' ? workLead(req.user, id(req.params.id)) : viewLead(req.user, id(req.params.id));
  if (mode === 'leave') leavePresence(lead.id, req.user.id);
  else touchPresence(lead.id, req.user, mode);
  res.json({ live: liveFor([lead.id], req.user).get(lead.id) ?? [] });
});

crm.post('/leads/:id/stage', (req, res) => {
  changeLeadStage({ user: req.user, ip: req.ip }, id(req.params.id), req.body);
  res.json({ ok: true });
});

crm.post('/leads/:id/call', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const shared = isShared(lead.id);
  // A call that began before this person's part was closed can still have its result saved.
  const finishing = shared && Boolean(get('SELECT 1 AS x FROM calls WHERE lead_id = ? AND user_id = ? AND pending = 1', lead.id, req.user.id));
  if (lead.do_not_contact && !finishing) throw new HttpError(422, 'This contact is marked do not contact.');
  const body = z.object({
    disposition: z.enum(DISPOSITIONS),
    notes: z.string().max(1000).optional(),
    duration_seconds: z.number().int().min(0).max(7200).optional(),
  }).parse(req.body);
  tx(() => {
    // On a shared lead the result goes to the caller's own part. Someone who has none and reads one person's part (their manager, a
    // site head) called for that person, as on any other lead. An admin, or a manager with several people on it, changes nobody's.
    const own = shared ? memberOf(lead.id, req.user.id) : undefined;
    const mine = own && own.status !== 'removed' ? own : undefined;
    const part = mine ?? (shared ? onlyPartSeen(req.user, lead) ?? undefined : undefined);
    logActivity(lead.id, 'call', `Call: ${body.disposition}`, body.notes ?? '', req.user.id, part && !mine ? { for: part.user_id } : {});
    if (!shared) run('UPDATE leads SET last_disposition = ? WHERE id = ?', body.disposition, lead.id);
    else if (part) updatePart(lead.id, part.user_id, { last_disposition: body.disposition });
    markResponded(lead.id, part ? part.user_id : req.user.id);
    // Saving the result releases the agent to the next lead.
    run(
      `UPDATE calls SET pending = 0,
         status = CASE WHEN provider_id LIKE 'phone-%' THEN 'completed' ELSE status END,
         duration_seconds = CASE WHEN provider_id LIKE 'phone-%' AND synced_duration = 0 THEN ? ELSE duration_seconds END
       WHERE lead_id = ? AND user_id = ? AND pending = 1`,
      body.duration_seconds ?? null, lead.id, req.user.id,
    );
    if (shared) {
      if (part && takesWork(part)) moveOwnPart(lead, part, body.disposition, req.user.id);
      if (part) scorePart(lead.id, part.user_id);
      return;
    }
    // "Interested" on a calling-list number makes it a real lead (Qualified), so it moves onto the Leads page and stays.
    if (body.disposition === 'Qualified' || (body.disposition === 'Interested' && lead.call_list_id != null)) {
      if (['Not Contacted', 'Contacted'].includes(lead.stage)) changeStage(lead, 'Qualified', req.user.id);
    } else if (lead.stage === 'Not Contacted') {
      changeStage(lead, body.disposition === 'Wrong Number' ? 'Unqualified' : 'Contacted', req.user.id);
    }
    if (body.disposition === 'Wrong Number') run('UPDATE leads SET do_not_contact = 1 WHERE id = ?', lead.id);
    rescore(lead.id);
  });
  broadcast('leads');
  res.json({ ok: true });
});

/** What a call result does to the caller's own part of a shared lead: the same steps as on any lead, for them alone. */
function moveOwnPart(lead: any, part: Member, disposition: string, byUserId: number) {
  const mine = { for: part.user_id };
  if (disposition === 'Qualified' || (disposition === 'Interested' && lead.call_list_id != null)) {
    if (['Not Contacted', 'Contacted'].includes(part.stage)) changeStage(lead, 'Qualified', byUserId, '', mine);
  } else if (part.stage === 'Not Contacted') {
    changeStage(lead, disposition === 'Wrong Number' ? 'Unqualified' : 'Contacted', byUserId, '', mine);
  }
  if (disposition === 'Wrong Number') closePart(lead.id, part.user_id, 'wrong_number', byUserId);
}

crm.post('/leads/:id/note', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const { body } = z.object({ body: z.string().trim().min(1).max(2000) }).parse(req.body);
  // A note is the writer's own, unless they name the person it is for. Someone with no part who reads one person's part (their
  // manager, a site head) wrote it on that person's lead, as on any other lead.
  const person = personIn(req.body);
  const part = person != null ? partFor(req.user, lead, person) : onlyPartSeen(req.user, lead);
  logActivity(lead.id, 'note', 'Note added', body, req.user.id, forPart(part));
  broadcast('leads');
  res.json({ ok: true });
});

crm.post('/leads/:id/handoff', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const body = z.object({ sales_id: z.number().int(), notes: z.string().trim().min(5, 'Add a short note for the closing manager.').max(1000) }).parse(req.body);
  const target = get<any>(`SELECT id, role FROM users WHERE id = ? AND status = 'active'`, body.sales_id);
  if (!target || !(CLOSING_ROLES as readonly string[]).includes(target.role)) throw new HttpError(400, 'Choose an active closing manager.');
  if (req.user.role === 'telecaller' && lead.owner_id !== req.user.id) throw new HttpError(403, 'This lead is not assigned to you.');
  if (req.user.role !== 'telecaller' && !isManager(req.user.role)) throw new HttpError(403, 'You cannot hand off leads.');
  const part = partFor(req.user, lead, personIn(req.body));
  if (part) {
    // Only this person's part moves. The answer is the same whether or not the receiver was on the lead already.
    tx(() => {
      // A manager hands off a lead their own person handed over before: it is whoever has it now who passes it on, as on any other lead.
      const holder = holderFor(lead.id, part.user_id);
      movePart({ user: req.user, ip: req.ip }, lead.id, holder?.user_id ?? part.user_id, target.id, 'handoff', body.notes);
      // Then the stage, so the two lines come in the order they have on any other lead. It is the stage of the lead that moved: for
      // whoever still reads it (changeStage sets both ends of a hand-off chain), else for the receiver.
      const stays = memberOf(lead.id, part.user_id)?.status !== 'removed';
      if (['Not Contacted', 'Contacted'].includes(part.stage)) changeStage(lead, 'Qualified', req.user.id, '', { for: stays ? part.user_id : target.id });
    });
    return res.json({ ok: true });
  }
  tx(() => {
    run('UPDATE leads SET presales_id = COALESCE(presales_id, ?) WHERE id = ?', lead.owner_id, lead.id);
    assignLead(lead.id, target.id, req.user.id, body.notes);
    if (['Not Contacted', 'Contacted'].includes(lead.stage)) changeStage(lead, 'Qualified', req.user.id);
  });
  res.json({ ok: true });
});

crm.post('/leads/assign', requirePermission('lead.reassign'), (req, res) => {
  const body = z.object({
    lead_ids: z.array(z.number().int()).min(1).max(500), owner_id: z.number().int(),
    /** Needed when a lead being moved is protected (hot, follow-up, visit, negotiation, booked). */
    override_reason: z.string().trim().max(300).optional(),
  }).parse(req.body);
  // Rules (team limit, scope, protection and its reason) live in services/leadWrites.ts, shared with the AI assistant.
  const { overridden } = assignLeads({ user: req.user, ip: req.ip }, { leadIds: body.lead_ids, ownerId: body.owner_id, overrideReason: body.override_reason });
  res.json({ ok: true, overridden });
});

/** Shares unassigned leads out by the same routing rule used for new leads. */
crm.post('/leads/auto-distribute', requirePermission('lead.reassign'), (req, res) => {
  const { assigned, waiting } = autoDistribute({ user: req.user, ip: req.ip });
  res.json({ assigned, waiting });
});

/**
 * Several people's work hangs on a shared lead, so only an admin erases or merges one. Anyone else reads the answer a lead gives when
 * it has just gone, never words that only a shared lead has. The admins hear what was asked for, so the customer's wish is not lost.
 */
function adminOnShared(user: SessionUser, leadIds: number[], title: string, what: string) {
  const shared = user.role === 'admin' ? [] : leadIds.filter(isShared);
  if (!shared.length) return;
  for (const leadId of shared) tellAdmins(leadId, title, `${get<any>('SELECT name FROM leads WHERE id = ?', leadId)!.name}: ${user.name} tried to ${what}. Only an admin can do that on a shared lead.`);
  throw new HttpError(404, 'Lead not found.');
}

crm.delete('/leads/:id', requirePermission('lead.delete'), (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  if (req.user.role !== 'admin' && isShared(lead.id)) {
    // It goes from this person's side only. The customer and everyone else's work stay.
    deleteOwnSide(actorOf(req), lead.id, partFor(req.user, lead)!.user_id);
    return res.json({ ok: true });
  }
  run('UPDATE leads SET deleted_at = ? WHERE id = ?', nowIso(), lead.id);
  audit(req, 'lead.delete', 'lead', lead.id, lead.name);
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- Shared leads ----------
// Rules: docs/SHARED-LEADS-SPEC.md, section 9. Whoever may not use a route gets the app's plain 404, before anything else is
// looked at: never "forbidden" and never "switched off", because that would tell a caller the feature exists.
const hiddenRoute = () => new HttpError(404, 'Not found.');
const adminsOnly = (req: Request) => { if (req.user.role !== 'admin') throw hiddenRoute(); };
const actorOf = (req: Request) => ({ user: req.user, ip: req.ip });
const personInput = z.object({ user_id: z.number().int().positive(), project_id: z.number().int().positive().nullish() });
const chosen = (list: z.infer<typeof personInput>[]) => list.map((p) => ({ user_id: p.user_id, ...(p.project_id ? { project_id: p.project_id } : {}) }));

crm.get('/shared-leads/settings', (req, res) => {
  adminsOnly(req);
  res.json({ settings: sharedRules() });
});

crm.put('/shared-leads/settings', (req, res) => {
  adminsOnly(req);
  const settings = z.object({
    enabled: z.boolean(), max_people: z.number().int().min(2).max(20), gap_minutes: z.number().int().min(0).max(1440), daily_limit: z.number().int().min(0).max(20),
  }).parse(req.body);
  setSetting('shared_leads', settings);
  audit(req, 'settings.shared_leads', 'settings', '', JSON.stringify(settings));
  res.json({ ok: true, settings: sharedRules() });
});

crm.get('/shared-leads/people-options', (req, res) => {
  adminsOnly(req);
  res.json(peopleOptions(req.query.lead_id ? id(req.query.lead_id) : null));
});

crm.post('/leads/share', (req, res) => {
  adminsOnly(req);
  assertSharingOn();
  const b = z.object({
    lead_ids: z.array(z.number().int().positive()).min(1).max(200), to: z.enum(['selected', 'on_duty']),
    people: z.array(personInput).max(50).optional(), main_user_id: z.number().int().nullish(),
  }).parse(req.body);
  res.json({ ok: true, ...shareLeads(actorOf(req), { ...b, people: chosen(b.people ?? []) }) });
});

/** The people on a lead: an admin sees everyone, a manager their own people. Nobody else learns that the page exists. */
function openPeople(req: Request) {
  if (req.user.role === 'admin') return id(req.params.id);
  const leadId = Number(req.params.id);
  if (!Number.isInteger(leadId) || leadId <= 0 || !mayOpenPeople(req.user, leadId)) throw hiddenRoute();
  try { viewLead(req.user, leadId); } catch { throw hiddenRoute(); }
  return leadId;
}

crm.get('/leads/:id/people', (req, res) => {
  res.json(peoplePage(req.user, openPeople(req)));
});

crm.post('/leads/:id/people', (req, res) => {
  adminsOnly(req);
  assertSharingOn();
  const { people } = z.object({ people: z.array(personInput).min(1).max(20) }).parse(req.body);
  addPeople(actorOf(req), id(req.params.id), chosen(people));
  res.json(peoplePage(req.user, id(req.params.id)));
});

crm.patch('/leads/:id/people/:userId', (req, res) => {
  adminsOnly(req);
  const { work_from: workFrom, ...change } = z.object({
    project_id: z.number().int().positive().nullish(), main: z.literal(true).optional(), status: z.enum(['active', 'closed']).optional(),
    /** Gives this person the open visits and follow-ups of someone else on the lead, or who was on it. */
    work_from: z.number().int().positive().optional(),
  }).parse(req.body);
  if (workFrom) giveOpenWork(actorOf(req), id(req.params.id), workFrom, id(req.params.userId));
  if (Object.keys(change).length || !workFrom) changePerson(actorOf(req), id(req.params.id), id(req.params.userId), change);
  res.json(peoplePage(req.user, id(req.params.id)));
});

crm.delete('/leads/:id/people/:userId', (req, res) => {
  adminsOnly(req);
  removePerson(actorOf(req), id(req.params.id), id(req.params.userId), req.query.main ? id(req.query.main) : null);
  res.json(peoplePage(req.user, id(req.params.id)));
});

/** Stop everyone: the customer-wide do not contact. Only an admin sets it or undoes it. */
crm.post('/leads/:id/stop', (req, res) => {
  adminsOnly(req);
  const { on, reason } = z.object({ on: z.boolean(), reason: z.string().trim().max(300).default('') }).parse(req.body);
  stopEveryone(actorOf(req), id(req.params.id), on, reason);
  res.json(peoplePage(req.user, id(req.params.id)));
});

crm.get('/leads/:id/work', (req, res) => {
  const leadId = openPeople(req);
  viewLead(req.user, leadId);
  const n = (v: unknown) => (Number.isInteger(Number(v)) && Number(v) > 0 ? Number(v) : undefined);
  res.json(workRows(req.user, leadId, { person: n(req.query.person), before: n(req.query.before), limit: n(req.query.limit) }));
});

// ---------- Matching homes ----------
crm.get('/leads/:id/matches', (req, res) => res.json(homesFor(viewLead(req.user, id(req.params.id)))));

crm.get('/projects/:id/buyers', (req, res) => res.json({ buyers: buyersFor(id(req.params.id), leadView(req.user)) }));

// ---------- Duplicates ----------
// Anyone may see the duplicates among the leads they can see; merging and "Not duplicates" need lead.delete.
// Filters: reason, project, owner, source, added (7 or 30 days), stage, q, sort, page, and lead (that lead's groups first).
crm.get('/leads-duplicates', (req, res) => {
  res.json({ ...duplicatesPage(req.user, req.query as Record<string, unknown>), can_merge: req.user.permissions.includes('lead.delete') });
});

/** "Not duplicates": hides the group for everyone. Kept in the settings store, never as new tables or columns. */
crm.post('/leads-duplicates/dismiss', requirePermission('lead.delete'), (req, res) => {
  // A group can be any size: it is stored as one answer, not as every pair inside it.
  const { ids } = z.object({ ids: z.array(z.number().int().positive()).min(2).max(DISMISS_MAX_IDS) }).parse(req.body);
  for (const leadId of new Set(ids)) viewLead(req.user, leadId);
  const entry = dismissDuplicates(ids);
  audit(req, 'lead.duplicates_dismissed', 'lead', entry, `Not duplicates: ${new Set(ids).size} leads`);
  broadcast('leads');
  res.json({ ok: true });
});

crm.post('/leads/merge', requirePermission('lead.delete'), (req, res) => {
  const { keep_id: keepId, merge_id: mergeId } = z.object({ keep_id: z.number().int(), merge_id: z.number().int() }).parse(req.body);
  if (keepId === mergeId) throw new HttpError(400, 'Choose two different leads.');
  const keep = viewLead(req.user, keepId);
  const other = viewLead(req.user, mergeId);
  adminOnShared(req.user, [keepId, mergeId], 'Merge asked for', 'merge it with another lead');
  tx(() => {
    // The people on both leads are joined first, so the same person never ends up with two parts.
    mergeSharedLeads(keepId, mergeId);
    // The kept lead keeps its own partner, so what was set on the other one goes.
    run('DELETE FROM lead_partner_claims WHERE lead_id = ?', mergeId);
    // Every table that points at a lead moves across, including ones added later.
    const tables = all<{ name: string }>(`SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'workflow_runs'`)
      .filter((t) => all<{ name: string }>(`SELECT name FROM pragma_table_info(?)`, t.name).some((c) => c.name === 'lead_id'));
    for (const t of tables) run(`UPDATE OR IGNORE "${t.name}" SET lead_id = ? WHERE lead_id = ?`, keepId, mergeId);

    const labels = [...new Set([...JSON.parse(keep.labels), ...JSON.parse(other.labels)])];
    // Counted now, not before: on a shared lead the count starts again when the chat gets a new main person.
    const unread = get<{ unread_count: number }>('SELECT unread_count FROM leads WHERE id = ?', mergeId)!.unread_count;
    run(
      `UPDATE leads SET email = ?, configuration = ?, budget_lakhs = ?, preferred_location = ?, timeline = ?, project_id = ?, labels = ?,
         notes = ?, unread_count = unread_count + ?, updated_at = ? WHERE id = ?`,
      keep.email || other.email, keep.configuration || other.configuration, keep.budget_lakhs ?? other.budget_lakhs,
      keep.preferred_location || other.preferred_location, keep.timeline || other.timeline, keep.project_id ?? other.project_id,
      JSON.stringify(labels), [keep.notes, other.notes].filter(Boolean).join('\n'), unread, nowIso(), keepId,
    );
    // WhatsApp consent belongs to a phone number, so it is deliberately not copied across.
    run('UPDATE leads SET merged_into = ?, deleted_at = ?, unread_count = 0 WHERE id = ?', keepId, nowIso(), mergeId);
    logActivity(keepId, 'merge', `Merged with ${other.name}`, `Other number: ${phoneMasked(req.user) ? maskPhone(other.phone) : other.phone}`, req.user.id);
    if (isShared(keepId)) scorePart(keepId);
    else rescore(keepId);
  });
  audit(req, 'lead.merge', 'lead', String(keepId), `merged ${mergeId}`);
  duplicatesChanged();
  broadcast('leads');
  res.json({ ok: true });
});

crm.post('/leads/:id/restore', requirePermission('lead.delete'), (req, res) => {
  if (get('SELECT 1 AS x FROM leads WHERE id = ? AND merged_into IS NOT NULL', id(req.params.id))) throw new HttpError(400, 'This lead was merged into another lead.');
  if (req.user.role !== 'admin' && isShared(id(req.params.id))) {
    // The same answer as for any lead, whether or not they had one to put back.
    restoreOwnSide(actorOf(req), id(req.params.id));
    return res.json({ ok: true });
  }
  run('UPDATE leads SET deleted_at = NULL WHERE id = ?', id(req.params.id));
  audit(req, 'lead.restore', 'lead', String(req.params.id));
  broadcast('leads');
  res.json({ ok: true });
});

/** Personal-data erasure request: removes identity and message content, keeps anonymous counts. */
crm.post('/leads/:id/erase', requirePermission('lead.delete'), (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  adminOnShared(req.user, [lead.id], 'Erase asked for', 'erase this customer');
  const ai = tx(() => {
    // The AI assistant's records are found by the old name and phone, so they go first.
    const counts = eraseLeadAi(lead.id, { name: lead.name, phone: lead.phone });
    run(
      `UPDATE leads SET name = 'Erased contact', phone = ?, email = '', notes = '', labels = '[]', do_not_contact = 1, wa_opt_in = 0, deleted_at = ? WHERE id = ?`,
      `erased-${lead.id}`, nowIso(), lead.id,
    );
    run(`UPDATE wa_messages SET body = '[erased]' WHERE lead_id = ?`, lead.id);
    run(`UPDATE activities SET body = '' WHERE lead_id = ?`, lead.id);
    eraseDocuments(lead.id);
    eraseLeadCalls(lead.id);
    eraseSharedLead(lead.id);
    return counts;
  });
  audit(req, 'lead.erase', 'lead', lead.id, eraseAiDetail(ai));
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- Tasks ----------
crm.post('/leads/:id/tasks', (req, res) => {
  createFollowUp({ user: req.user, ip: req.ip }, id(req.params.id), req.body);
  res.status(201).json({ ok: true });
});

// ---------- Follow-ups ----------
const followUpScope = (req: Request) => {
  const v = leadView(req.user);
  const mine = !isManager(req.user.role);
  return { from: v.from, sql: `${v.sql} AND ${workSql(req.user, 'tasks', 't')} AND ${listedTaskSql(req.user, 't')}${mine ? ' AND t.owner_id = ?' : ''}`, params: mine ? [req.user.id] : [] };
};

const OPEN_DUE: Record<string, string> = {
  overdue: 't.completed_at IS NULL AND t.due_at < ?',
  today: `t.completed_at IS NULL AND t.due_at >= ? AND date(t.due_at, '+330 minutes') = date('now', '+330 minutes')`,
  upcoming: `t.completed_at IS NULL AND t.due_at >= ? AND date(t.due_at, '+330 minutes') > date('now', '+330 minutes')`,
};

function followUpCounts(req: Request) {
  const scope = followUpScope(req);
  const count = (view: string) => get<{ n: number }>(
    `SELECT COUNT(*) n FROM tasks t JOIN ${scope.from} l ON l.id = t.lead_id WHERE ${scope.sql} AND ${OPEN_DUE[view]}`, ...scope.params, nowIso(),
  )!.n;
  return { overdue: count('overdue'), today: count('today'), upcoming: count('upcoming') };
}

// The three follow-up counts, plus the counts the menu shows as badges. All of them stay inside what this person may see.
crm.get('/followups/summary', (req, res) => {
  const v = leadView(req.user);
  const n = (sql: string, ...p: (string | number)[]) => get<{ n: number }>(sql, ...p)!.n;
  // Counted the way the screens they open list them: the inbox's own-number limit, and only the approvals
  // this person is shown (their own requests unless they review, and no discounts while Discounts is off).
  const shown = approvalsShownSql(req.user);
  res.json({
    ...followUpCounts(req),
    unread: n(`SELECT COUNT(*) n FROM ${v.from} l WHERE ${v.sql} AND l.last_message_at IS NOT NULL AND l.unread_count > 0 ${inboxNumberSql(req.user)}`),
    // Open security alerts, for the menu badge. Admins only.
    security_flags: req.user.role === 'admin' ? openFlagCount() : 0,
    approvals: !featureOn('approvals') ? 0
      : n(`SELECT COUNT(*) n FROM approvals a JOIN ${v.from} l ON l.id = a.lead_id WHERE ${v.sql} AND ${workSql(req.user, 'approvals', 'a')} ${shown.sql} AND a.status = 'pending'`, ...shown.params),
    visits_today: n(
      `SELECT COUNT(*) n FROM site_visits v JOIN ${v.from} l ON l.id = v.lead_id WHERE ${v.sql} AND ${workSql(req.user, 'site_visits', 'v')} AND v.status IN ('Scheduled','Confirmed') AND date(v.scheduled_at, '+330 minutes') = date('now', '+330 minutes')`,
    ),
  });
});

crm.get('/followups', (req, res) => {
  const q = req.query as Record<string, string | undefined>;
  const scope = followUpScope(req);
  const view = q.view ?? 'overdue';
  const where = [scope.sql];
  const params: (string | number)[] = [...scope.params];
  if (view === 'done') where.push('t.completed_at IS NOT NULL');
  else {
    where.push(OPEN_DUE[view] ?? OPEN_DUE.overdue);
    params.push(nowIso());
  }
  if (q.q) { where.push('(l.name LIKE ? OR l.phone LIKE ?)'); params.push(`%${q.q}%`, `%${q.q}%`); }
  if (q.owner) { where.push('t.owner_id = ?'); params.push(Number(q.owner)); }
  if (q.project) { where.push('l.project_id = ?'); params.push(Number(q.project)); }
  if (q.type) { where.push('t.type = ?'); params.push(q.type); }
  if (q.due_from) { where.push('datetime(t.due_at) >= datetime(?)'); params.push(q.due_from); }
  if (q.due_to) { where.push('datetime(t.due_at) <= datetime(?)'); params.push(q.due_to); }
  const order = view === 'done' ? 't.completed_at DESC' : view === 'overdue' ? 'l.score DESC, t.due_at ASC' : 't.due_at ASC';
  const masked = phoneMasked(req.user);
  const rows = all<any>(
    `SELECT t.id, t.lead_id, t.type, t.due_at, t.notes, t.completed_at, l.name AS lead_name, l.phone, l.temperature, p.name AS project_name, u.name AS owner_name
     FROM tasks t JOIN ${scope.from} l ON l.id = t.lead_id LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users u ON u.id = t.owner_id
     WHERE ${where.join(' AND ')} ORDER BY ${order} LIMIT 200`,
    ...params,
  );
  res.json({
    tasks: rows.map((r) => ({ ...r, masked, phone: masked ? maskPhone(r.phone) : r.phone })),
    counts: followUpCounts(req),
    types: taskTypes(req.user),
  });
});

crm.post('/tasks/:id/snooze', (req, res) => {
  const body = z.object({ minutes: z.number().int().min(5).max(43200).optional(), due_at: z.string().regex(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/).optional() }).parse(req.body);
  const task = get<any>('SELECT * FROM tasks WHERE id = ? AND completed_at IS NULL', id(req.params.id));
  if (!task || !canSeeWork(req.user, 'tasks', task.id)) throw new HttpError(404, 'Follow-up not found.');
  workLead(req.user, task.lead_id);
  const due = body.due_at ?? (body.minutes ? minutesFromNow(body.minutes) : '');
  if (!due) throw new HttpError(400, 'Choose a new time.');
  if (due <= nowIso()) throw new HttpError(400, 'Choose a time in the future.');
  // A new time starts the reminders again from the beginning.
  run('UPDATE tasks SET due_at = ?, reminded = 0, overdue_alerts = 0, last_overdue_at = NULL, escalated = 0, snoozes = snoozes + 1 WHERE id = ?', due, task.id);
  logActivity(task.lead_id, 'task', `Follow-up moved: ${task.type}`, '', req.user.id, { for: task.owner_id });
  broadcast('leads');
  res.json({ ok: true, due_at: due });
});

crm.post('/tasks/:id/complete', (req, res) => {
  const task = get<any>('SELECT * FROM tasks WHERE id = ?', id(req.params.id));
  if (!task || !canSeeWork(req.user, 'tasks', task.id)) throw new HttpError(404, 'Task not found.');
  workLead(req.user, task.lead_id);
  run('UPDATE tasks SET completed_at = ? WHERE id = ?', nowIso(), task.id);
  logActivity(task.lead_id, 'task', `Completed: ${task.type}`, '', req.user.id, { for: task.owner_id });
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- AI ----------
crm.post('/leads/:id/ai/draft', requirePermission('ai.use'), async (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const { language } = z.object({ language: z.enum(['English', 'Hindi', 'Marathi']) }).parse(req.body);
  // The viewer decides which messages and timeline rows may go into the prompt.
  const draft: (l: any, language: string, viewer?: SessionUser) => Promise<string> = draftReply;
  res.json({ text: await draft(lead, language, req.user) });
});

crm.post('/leads/:id/ai/summary', requirePermission('ai.use'), async (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  const sum: (l: any, viewer?: SessionUser) => Promise<string> = summarize;
  res.json({ text: await sum(lead, req.user) });
});

// ---------- Permission helper for the UI ----------
crm.get('/directory', (req, res) => {
  const users = all<any>(`SELECT id, name, role FROM users WHERE status = 'active' ORDER BY name`);
  res.json({
    users,
    team_ids: allowedAssignees(req.user),
    canReassign: req.user.permissions.includes('lead.reassign'),
    customStages: getSetting<string[]>('custom_stages', []),
    labels: getSetting('lead_labels', DEFAULT_LABELS),
  });
});

crm.post('/leads/:id/labels', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  const { labels } = z.object({ labels: z.array(z.string().trim().min(1).max(30)).max(12) }).parse(req.body);
  const part = partFor(req.user, lead, personIn(req.body));
  if (part) updatePart(lead.id, part.user_id, { labels: JSON.stringify(labels) });
  else run('UPDATE leads SET labels = ? WHERE id = ?', JSON.stringify(labels), lead.id);
  logActivity(lead.id, 'note', 'Labels updated', labels.join(', '), req.user.id, forPart(part));
  broadcast('leads');
  broadcast('inbox');
  res.json({ ok: true });
});

crm.put('/labels', requirePermission('settings.manage'), (req, res) => {
  const { labels } = z.object({
    labels: z.array(z.object({
      name: z.string().trim().min(1).max(30),
      color: z.enum(['teal', 'green', 'amber', 'red', 'violet', 'slate']),
    })).max(30),
  }).parse(req.body);
  setSetting('lead_labels', labels);
  audit(req, 'labels.update', 'settings', '', `${labels.length} labels`);
  res.json({ ok: true });
});

