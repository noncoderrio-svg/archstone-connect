// Calling mode: one lead at a time, with the result saved before the next lead opens.
import { randomUUID } from 'node:crypto';
import { Router } from 'express';
import { z } from 'zod';
import { HttpError, requirePermission } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, tx } from '../db.ts';
import { LEAD_ROLES } from '../../shared/domain.ts';
import { audit, broadcast, leadScope, normalizePhone, notify, presentLead, workableLead } from '../services/core.ts';
import { teamOf } from '../services/hierarchy.ts';
import { ingestLead, logActivity, markResponded } from '../services/leads.ts';
import { istDayStart } from '../services/phoneCalls.ts';
import { NOT_PROTECTED_SQL } from '../services/protection.ts';
import { LIST_KINDS, UNCALLED, UNTOUCHED, giveRows, lastSeen, recordRows, redistributeIdle, refillForUser, refillList, rejectedCsv } from '../services/callLists.ts';

export const dialer = Router();

const openCall = (userId: number) =>
  get<any>('SELECT c.id, c.lead_id, l.name FROM calls c JOIN leads l ON l.id = c.lead_id WHERE c.user_id = ? AND c.pending = 1 ORDER BY c.id DESC LIMIT 1', userId);

const enforced = () => getSetting('enforce_call_updates', true);

/** A call that leaves through the phone's own dialer is held open until its result is saved. */
dialer.post('/dialer/start/:leadId', (req, res) => {
  const lead = workableLead(req.user, Number(req.params.leadId));
  if (lead.do_not_contact) throw new HttpError(422, 'This contact is marked do not contact.');
  const open = openCall(req.user.id);
  if (open && open.lead_id !== lead.id && enforced()) {
    throw new HttpError(409, `Save the result of your call with ${open.name} first.`);
  }
  if (!open || open.lead_id !== lead.id) {
    run(`INSERT INTO calls(lead_id, user_id, provider_id, status, pending) VALUES(?, ?, ?, 'dialling', 1)`, lead.id, req.user.id, `phone-${randomUUID()}`);
  }
  res.status(201).json({ ok: true });
});

dialer.get('/dialer/next', (req, res) => {
  refillForUser(req.user.id); // rolling lists: top up first, so nobody runs dry mid-session
  const open = openCall(req.user.id);
  const pendingId = open && enforced() ? open.lead_id : null;
  const list = Number(req.query.list) || null;
  const scope = leadScope(req.user);
  const skip = Number(req.query.skip) || 0;
  // Calling a campaign list never hides a fresh enquiry: those still come first, whichever list is open.
  const callable = `${scope.sql} AND l.owner_id = ? AND l.do_not_contact = 0
    AND l.stage IN ('Not Contacted','Contacted','Qualified','Did Not Respond','Future Prospect')
    AND NOT EXISTS (SELECT 1 FROM activities a WHERE a.lead_id = l.id AND a.type = 'call' AND a.created_at > ?)
    ${list ? `AND (l.call_list_id = ? OR (${FRESH_SQL}))` : ''} ${skip ? 'AND l.id != ?' : ''}`;
  const params = [...scope.params, req.user.id, minutesFromNow(-240), ...(list ? [list, minutesFromNow(-FRESH_DAYS * 1440)] : []), ...(skip ? [skip] : [])];
  const remaining = get<{ n: number }>(`SELECT COUNT(*) n FROM leads l WHERE ${callable}`, ...params)!.n;
  const row = pendingId
    ? get<any>('SELECT l.* FROM leads l WHERE l.id = ?', pendingId)
    : get<any>(
        `SELECT l.*, ${PRIORITY_SQL} AS priority FROM leads l WHERE ${callable}
         ORDER BY priority, CASE WHEN priority = 0 THEN l.created_at END, l.score DESC, l.created_at DESC LIMIT 1`, // fresh enquiries: the longest waiting first
        minutesFromNow(-FRESH_DAYS * 1440), nowIso(), ...params,
      );
  if (!row) return res.json({ lead: null, remaining: 0, calls_today: callsToday(req.user.id) });
  const why = pendingId ? 'Result not saved yet' : WHY[row.priority as number] ?? 'Your lead';
  const project = row.project_id ? get<any>('SELECT name, location, call_script, objections FROM projects WHERE id = ?', row.project_id) : null;
  const last = get<any>(`SELECT title, body, created_at FROM activities WHERE lead_id = ? AND type IN ('call','note') ORDER BY id DESC LIMIT 1`, row.id);
  res.json({ lead: presentLead(req.user, row), project, last, pending: Boolean(pendingId), remaining, calls_today: callsToday(req.user.id), why });
});

// ---------- Next Best Lead: the order leads are offered in ----------
/** How many days an uncalled ad, website or WhatsApp enquiry counts as fresh. */
const FRESH_DAYS = 3;
/** A fresh digital enquiry nobody has answered yet. Takes one parameter: the oldest creation time that still counts. */
const FRESH_SQL = `l.first_response_at IS NULL AND l.call_list_id IS NULL
  AND l.source IN ('Website','Meta Ads','Google Ads','WhatsApp') AND l.created_at > ?`;
/** 0 fresh enquiry, 1 follow-up due now, 2 hot lead, 3 campaign record, 4 anything else. Takes two parameters. */
const PRIORITY_SQL = `CASE
  WHEN ${FRESH_SQL} THEN 0
  WHEN EXISTS (SELECT 1 FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL AND t.due_at <= ?) THEN 1
  WHEN l.temperature = 'Hot' THEN 2
  WHEN l.call_list_id IS NOT NULL THEN 3
  ELSE 4 END`;
const WHY: Record<number, string> = { 0: 'Fresh enquiry', 1: 'Follow-up due', 2: 'Hot lead', 3: 'Campaign list', 4: 'Your lead' };

// ---------- My work queue: the same leads, sorted into tabs ----------
const QUEUE_ACTIVE = `l.stage NOT IN ('Booked','Lost','Unqualified')`;
const QUEUE_TABS: Record<string, { label: string; sql: string; order: string }> = {
  // Only fresh leads the dialer will actually offer, so the count always goes down as they are called; longest waiting first.
  fresh: { label: 'Fresh leads', sql: `${FRESH_SQL} AND l.do_not_contact = 0 AND l.stage IN ('Not Contacted','Contacted','Qualified','Did Not Respond','Future Prospect')`, order: 'l.created_at' },
  followups: {
    label: "Today's follow-ups",
    sql: `EXISTS (SELECT 1 FROM tasks t WHERE t.lead_id = l.id AND t.owner_id = l.owner_id AND t.completed_at IS NULL AND date(t.due_at, '+330 minutes') <= date('now', '+330 minutes'))`,
    order: '(SELECT MIN(t.due_at) FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL)',
  },
  hot: { label: 'Hot leads', sql: `l.temperature = 'Hot' AND ${QUEUE_ACTIVE}`, order: 'l.score DESC' },
  campaign: { label: 'Campaign calling', sql: `l.call_list_id IS NOT NULL AND l.stage = 'Not Contacted' AND l.do_not_contact = 0`, order: 'l.id' },
  warm: { label: 'Warm leads', sql: `l.temperature = 'Warm' AND ${QUEUE_ACTIVE}`, order: 'l.score DESC' },
  recycled: { label: 'Recycled', sql: `l.stage IN ('Did Not Respond','Future Prospect')`, order: 'l.updated_at' },
  visits: {
    label: 'Site visits',
    sql: `EXISTS (SELECT 1 FROM site_visits v WHERE v.lead_id = l.id AND v.status IN ('Scheduled','Confirmed') AND date(v.scheduled_at, '+330 minutes') >= date('now', '+330 minutes'))`,
    order: '(SELECT MIN(v.scheduled_at) FROM site_visits v WHERE v.lead_id = l.id AND v.status IN (\'Scheduled\',\'Confirmed\'))',
  },
  converted: { label: 'My converted', sql: `l.stage = 'Booked'`, order: 'l.updated_at DESC' },
};

/** The signed-in person's own leads, split into work tabs, with today's numbers. */
dialer.get('/queue', (req, res) => {
  const scope = leadScope(req.user);
  const mine = `${scope.sql} AND l.owner_id = ?`;
  const fresh = minutesFromNow(-FRESH_DAYS * 1440);
  const argsFor = (key: string) => (key === 'fresh' ? [fresh] : []);
  const counts = Object.fromEntries(Object.entries(QUEUE_TABS).map(([key, t]) => [
    key, get<{ n: number }>(`SELECT COUNT(*) n FROM leads l WHERE ${mine} AND ${t.sql}`, ...scope.params, req.user.id, ...argsFor(key))!.n,
  ]));
  const tab = QUEUE_TABS[String(req.query.tab)] ? String(req.query.tab) : 'fresh';
  const rows = all<any>(
    `SELECT l.*, p.name AS project_name,
       (SELECT MIN(t.due_at) FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL) AS next_task_at
     FROM leads l LEFT JOIN projects p ON p.id = l.project_id
     WHERE ${mine} AND ${QUEUE_TABS[tab].sql} ORDER BY ${QUEUE_TABS[tab].order} LIMIT 100`,
    ...scope.params, req.user.id, ...argsFor(tab),
  ).map((l) => ({ ...presentLead(req.user, l), project_name: l.project_name, next_task_at: l.next_task_at }));
  const overdue = get<{ n: number }>(
    `SELECT COUNT(*) n FROM tasks t JOIN leads l ON l.id = t.lead_id WHERE t.owner_id = ? AND t.completed_at IS NULL AND t.due_at < ? AND l.deleted_at IS NULL`,
    req.user.id, nowIso(),
  )!.n;
  res.json({
    tabs: Object.entries(QUEUE_TABS).map(([key, t]) => ({ key, label: t.label, count: counts[key] })),
    tab, rows,
    today: { calls: callsToday(req.user.id), target: getSetting<number>('daily_call_target', 0), followups_due: counts.followups, overdue, hot: counts.hot, fresh: counts.fresh },
  });
});

const callsToday = (userId: number) =>
  get<{ n: number }>(`SELECT COUNT(*) n FROM activities WHERE actor_id = ? AND type = 'call' AND created_at >= ?`, userId, istDayStart())!.n;

/** One-click SMS or email: the phone sends it, and this records that it happened. */
dialer.post('/leads/:id/touch', (req, res) => {
  const lead = workableLead(req.user, Number(req.params.id));
  const { channel } = z.object({ channel: z.enum(['sms', 'email']) }).parse(req.body);
  if (lead.do_not_contact) throw new HttpError(422, 'This contact is marked do not contact.');
  logActivity(lead.id, 'note', channel === 'sms' ? 'SMS opened from the app' : 'Email opened from the app', '', req.user.id);
  markResponded(lead.id);
  res.json({ ok: true });
});

// ---------- Cold-calling lists ----------
dialer.get('/dialer/lists', (req, res) => {
  const scope = leadScope(req.user);
  res.json({
    lists: all(
      `SELECT c.id, c.name, c.created_at, c.kind, c.rolling, c.paused, p.name AS project_name,
        (SELECT COUNT(*) FROM call_list_rows r WHERE r.list_id = c.id AND r.status = 'waiting') AS waiting,
        COUNT(l.id) AS total,
        SUM(l.stage = 'Not Contacted') AS untouched,
        SUM(l.stage IN ('Qualified','Site Visit Scheduled','Site Visit Done','Working Deal','Booked')) AS interested
       FROM call_lists c LEFT JOIN projects p ON p.id = c.project_id
       JOIN leads l ON l.call_list_id = c.id AND ${scope.sql}
       GROUP BY c.id ORDER BY c.id DESC LIMIT 50`,
      ...scope.params,
    ),
  });
});

/**
 * Hands out numbers in turn. People with a count get numbers until their count is reached;
 * anything beyond the counts, or everything when no counts are given, is shared equally.
 */
export function splitter(people: number[], counts: Record<string, number> = {}) {
  const left = new Map(people.map((id) => [id, Math.max(0, Math.floor(counts[id] ?? 0))]));
  let counted = 0;
  let equal = 0;
  return () => {
    const withCount = people.filter((id) => left.get(id)! > 0);
    if (withCount.length) {
      const id = withCount[counted++ % withCount.length];
      left.set(id, left.get(id)! - 1);
      return id;
    }
    return people[equal++ % people.length];
  };
}

const activeCallers = (ids: number[]) => {
  const roles = LEAD_ROLES.map((r) => `'${r}'`).join(',');
  return ids.filter((id) => get(`SELECT 1 AS x FROM users WHERE id = ? AND status = 'active' AND role IN (${roles})`, id));
};

/** Who a manager may move leads to, by the same rule as reassigning leads: their own team when they lead one. */
function assignablePeople(user: import('../auth.ts').SessionUser, ids: number[]) {
  const active = activeCallers(ids);
  if (user.role === 'admin' || user.role === 'site_head') return active;
  const team = teamOf(user.id);
  const limited = team.length || user.role === 'sourcing_manager' || user.role === 'closing_manager';
  return limited ? active.filter((id) => id === user.id || team.includes(id)) : active;
}

/** Shares every waiting number of a list out now: by the counts given, then equally. Returns how many each person got. */
function shareAll(list: { id: number; name: string; project_id: number | null; consent_source: string }, people: number[], counts: Record<string, number> = {}, actorId: number | null = null) {
  const waiting = get<{ n: number }>(`SELECT COUNT(*) n FROM call_list_rows WHERE list_id = ? AND status = 'waiting'`, list.id)!.n;
  const next = splitter(people, counts);
  const share = new Map<number, number>();
  for (let i = 0; i < waiting; i++) { const id = next(); share.set(id, (share.get(id) ?? 0) + 1); }
  const got: Record<string, number> = {};
  tx(() => { for (const [id, n] of share) got[id] = giveRows(list, id, n, actorId); });
  return got;
}

const rollingSchema = z.object({
  batch_size: z.number().int().min(1).max(1000),
  refill_below: z.number().int().min(1).max(1000),
  refill_size: z.number().int().min(1).max(1000),
});

/**
 * Cleans an uploaded file (the columns are already matched on screen), keeps every row with what happened to it, then shares the
 * numbers out. Rolling: each person starts with a batch and is topped up as they work through it. All at once: shared by the
 * counts typed in, and equally after that. Numbers already in the CRM keep their owner and get an enquiry note.
 * Each person is told once about their share, not once per number.
 */
dialer.post('/dialer/lists', requirePermission('lead.import'), (req, res) => {
  const b = z.object({
    name: z.string().trim().min(2).max(80),
    kind: z.enum(LIST_KINDS).default('Database'),
    project_id: z.number().int().nullish(),
    agent_ids: z.array(z.number().int()).min(1, 'Choose at least one person.').max(100),
    rows: z.array(z.record(z.string(), z.string())).min(1).max(20000),
    consent_source: z.string().trim().max(120).optional(),
    counts: z.record(z.string(), z.number().int().min(0).max(20000)).optional(),
    rolling: rollingSchema.nullish(),
    idle_hours: z.number().int().min(0).max(72).default(0),
  }).parse(req.body);
  const agents = [...new Set(assignablePeople(req.user, b.agent_ids))];
  if (!agents.length) throw new HttpError(400, 'Choose at least one active person who works leads.');

  const r = b.rolling;
  // One transaction for the whole upload: it is fast, and a failure leaves no half-shared list behind.
  const { list, sorted, per_agent } = tx(() => {
    const created = run(
      `INSERT INTO call_lists(name, project_id, created_by, kind, rolling, batch_size, refill_below, refill_size, idle_hours, consent_source)
       VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      b.name, b.project_id ?? null, req.user.id, b.kind, r ? 1 : 0, r?.batch_size ?? 50, r?.refill_below ?? 10, r?.refill_size ?? 25, b.idle_hours, b.consent_source ?? '',
    );
    const list = { id: created.id as number, name: b.name, project_id: b.project_id ?? null, consent_source: b.consent_source ?? '' };
    for (const id of agents) run('INSERT INTO call_list_members(list_id, user_id) VALUES(?, ?)', list.id, id);
    const sorted = recordRows(list, b.rows, req.user.id);
    const per_agent: Record<string, number> = r
      ? Object.fromEntries(agents.map((id) => [id, giveRows(list, id, r.batch_size, req.user.id)]))
      : shareAll(list, agents, b.counts, req.user.id); // all at once: by the counts typed in, then equally
    return { list, sorted, per_agent };
  });
  const added = Object.values(per_agent).reduce((s, n) => s + n, 0);
  const waiting = get<{ n: number }>(`SELECT COUNT(*) n FROM call_list_rows WHERE list_id = ? AND status = 'waiting'`, list.id)!.n;
  const existing = get<{ n: number }>(`SELECT COUNT(*) n FROM call_list_rows WHERE list_id = ? AND status = 'existing'`, list.id)!.n;
  for (const id of agents) notify(id, 'New calling list', `${b.name}: ${per_agent[id] ?? 0} contacts${r ? ', more as you work through them' : ''}`, '/dial');
  audit(req, 'calllist.create', 'call_list', list.id,
    `${b.kind}: ${added} given out, ${waiting} waiting, ${existing} already in CRM, ${sorted.invalid} invalid, ${sorted.repeated_in_file} repeated${r ? ` (rolling ${r.batch_size}/${r.refill_below}/${r.refill_size})` : ''}`);
  broadcast('leads');
  res.status(201).json({
    id: list.id, added, waiting, repeated_in_file: sorted.repeated_in_file, already_in_crm: existing, invalid: sorted.invalid, per_agent,
    rejected: sorted.invalid + sorted.repeated_in_file + existing, rolling: Boolean(r),
  });
});

/** The rows that were not added (invalid, repeated, already in the CRM), with the reason, as a file to download and fix. */
dialer.get('/dialer/lists/:id/rejected.csv', requirePermission('lead.import'), (req, res) => {
  const list = get<any>('SELECT id, name, created_by FROM call_lists WHERE id = ?', Number(req.params.id));
  if (!list) throw new HttpError(404, 'List not found.');
  // The uploader and admins always; anyone else only for a list they can see (a list whose rows were all rejected has no leads).
  if (list.created_by !== req.user.id && req.user.role !== 'admin' && req.user.role !== 'site_head') visibleList(req.user, list.id);
  audit(req, 'calllist.rejected_export', 'call_list', list.id, '');
  res.setHeader('Content-Type', 'text/csv; charset=utf-8');
  res.setHeader('Content-Disposition', `attachment; filename="rejected-${list.id}.csv"`);
  res.send(`﻿${rejectedCsv(list.id)}`);
});

/** A list's sharing settings, its rows by result, and each member's numbers: untouched, worked, total. */
dialer.get('/dialer/lists/:id/setup', requirePermission('lead.reassign'), (req, res) => {
  const list = visibleList(req.user, Number(req.params.id));
  const rows = Object.fromEntries(all<{ status: string; n: number }>(
    'SELECT status, COUNT(*) n FROM call_list_rows WHERE list_id = ? GROUP BY status', list.id,
  ).map((r) => [r.status, r.n]));
  const members = all<any>(
    `SELECT u.id, u.name, u.status AS account, m.active,
       (SELECT COUNT(*) FROM leads l WHERE l.call_list_id = m.list_id AND l.owner_id = u.id AND l.deleted_at IS NULL) AS total,
       (SELECT COUNT(*) FROM leads l WHERE l.call_list_id = m.list_id AND l.owner_id = u.id AND l.deleted_at IS NULL AND ${UNTOUCHED}) AS untouched
     FROM call_list_members m JOIN users u ON u.id = m.user_id WHERE m.list_id = ? ORDER BY u.name`, list.id,
  ).map((m) => ({ ...m, active: Boolean(m.active), worked: m.total - m.untouched, last_seen: lastSeen(m.id) }));
  res.json({
    list: { id: list.id, name: list.name, kind: list.kind, rolling: Boolean(list.rolling), paused: Boolean(list.paused),
      batch_size: list.batch_size, refill_below: list.refill_below, refill_size: list.refill_size, idle_hours: list.idle_hours },
    rows, members,
  });
});

/** Changes how a list is shared: rolling top-ups, pause, idle hours, and who is on it. Takes effect straight away. */
dialer.patch('/dialer/lists/:id', requirePermission('lead.reassign'), (req, res) => {
  const list = visibleList(req.user, Number(req.params.id));
  const b = z.object({
    rolling: rollingSchema.nullish(),
    paused: z.boolean().optional(),
    idle_hours: z.number().int().min(0).max(72).optional(),
    members: z.array(z.object({ user_id: z.number().int(), active: z.boolean() })).max(100).optional(),
  }).parse(req.body);
  // A manager who leads a team changes only themselves and their team; admins and site heads anyone.
  const team = teamOf(req.user.id);
  const limited = req.user.role !== 'admin' && req.user.role !== 'site_head'
    && (team.length > 0 || req.user.role === 'sourcing_manager' || req.user.role === 'closing_manager');
  // List-wide settings move or hold everyone's numbers, so on a list shared with other teams only an admin changes them.
  if (limited && (b.rolling !== undefined || b.paused !== undefined || b.idle_hours !== undefined)
    && all<{ user_id: number }>('SELECT user_id FROM call_list_members WHERE list_id = ?', list.id).some((m) => m.user_id !== req.user.id && !team.includes(m.user_id))) {
    throw new HttpError(403, 'This list is shared with other teams. Ask an admin to change its settings.');
  }
  // Rolling switched off on a list that still has numbers waiting: they are shared out at once, so someone must be on it.
  const rollingAfter = b.rolling === undefined ? Boolean(list.rolling) : Boolean(b.rolling);
  const pausedNow = b.paused ?? Boolean(list.paused);
  // Shared out now when the list stops rolling, or a non-rolling list is un-paused, and it is not paused.
  const shareNow = !rollingAfter && !pausedNow && ((Boolean(list.rolling) && b.rolling === null) || (Boolean(list.paused) && b.paused === false));
  if (shareNow && get(`SELECT 1 AS x FROM call_list_rows WHERE list_id = ? AND status = 'waiting' LIMIT 1`, list.id)
    && !get(`SELECT 1 AS x FROM call_list_members m JOIN users u ON u.id = m.user_id WHERE m.list_id = ? AND m.active = 1 AND u.status = 'active'`, list.id)) {
    throw new HttpError(400, 'Nobody is on this list, so its waiting numbers could not go out. Pause the list instead, or add someone first.');
  }
  if (b.members) {
    if (limited && b.members.some((m) => m.user_id !== req.user.id && !team.includes(m.user_id))) throw new HttpError(403, 'Change only yourself and people in your team.');
    // Taking someone off: only people already on this list, so nobody's other numbers can be pulled in.
    if (b.members.some((m) => !m.active && !get('SELECT 1 AS x FROM call_list_members WHERE list_id = ? AND user_id = ?', list.id, m.user_id))) {
      throw new HttpError(400, 'That person is not on this list.');
    }
    const adding = b.members.filter((m) => m.active).map((m) => m.user_id);
    const allowed = new Set(assignablePeople(req.user, adding));
    if (adding.some((id) => !allowed.has(id))) throw new HttpError(400, 'Add only active people you may assign leads to.');
  }
  let sharedOut = 0;
  tx(() => {
    if (b.rolling !== undefined) {
      if (b.rolling) run('UPDATE call_lists SET rolling = 1, batch_size = ?, refill_below = ?, refill_size = ? WHERE id = ?', b.rolling.batch_size, b.rolling.refill_below, b.rolling.refill_size, list.id);
      else run('UPDATE call_lists SET rolling = 0 WHERE id = ?', list.id);
    }
    if (b.paused !== undefined) run('UPDATE call_lists SET paused = ? WHERE id = ?', b.paused ? 1 : 0, list.id);
    if (b.idle_hours !== undefined) run('UPDATE call_lists SET idle_hours = ? WHERE id = ?', b.idle_hours, list.id);
    if (b.members) {
      for (const m of b.members) {
        run(`INSERT INTO call_list_members(list_id, user_id, active) VALUES(?, ?, ?) ON CONFLICT(list_id, user_id) DO UPDATE SET active = excluded.active`, list.id, m.user_id, m.active ? 1 : 0);
      }
    }
  });
  audit(req, 'calllist.settings', 'call_list', list.id, JSON.stringify(b).slice(0, 500));
  const moved = redistributeIdle(list.id);
  const topped = refillList(list.id);
  // Rolling switched off: numbers still waiting would never go out, so they are shared out now among the people on the list.
  if (shareNow) {
    const people = all<{ user_id: number }>(
      `SELECT m.user_id FROM call_list_members m JOIN users u ON u.id = m.user_id WHERE m.list_id = ? AND m.active = 1 AND u.status = 'active' ORDER BY m.user_id`, list.id,
    ).map((m) => m.user_id);
    if (people.length) {
      const got = shareAll({ id: list.id, name: list.name, project_id: list.project_id, consent_source: list.consent_source ?? '' }, people, {}, req.user.id);
      for (const [id, n] of Object.entries(got)) {
        if (!n) continue;
        sharedOut += n;
        notify(Number(id), 'More numbers for you', `${list.name}: ${n} number${n > 1 ? 's' : ''} added to your calling`, '/dial', { push: false });
      }
    }
  }
  broadcast('leads');
  res.json({ ok: true, moved, topped, shared_out: sharedOut });
});

// ---------- Re-splitting a list ----------
function visibleList(user: import('../auth.ts').SessionUser, id: number) {
  const list = get<any>('SELECT * FROM call_lists WHERE id = ?', id);
  const scope = leadScope(user);
  if (!list || !get(`SELECT 1 AS x FROM leads l WHERE l.call_list_id = ? AND ${scope.sql} LIMIT 1`, id, ...scope.params)) throw new HttpError(404, 'List not found.');
  return list;
}

/** Who holds this list's numbers, and how many each has not called yet. */
dialer.get('/dialer/lists/:id/people', requirePermission('lead.reassign'), (req, res) => {
  const list = visibleList(req.user, Number(req.params.id));
  const scope = leadScope(req.user);
  res.json({
    people: all(
      `SELECT u.id, u.name, u.role, COUNT(*) AS total, SUM(${UNCALLED}) AS uncalled
       FROM leads l JOIN users u ON u.id = l.owner_id
       WHERE l.call_list_id = ? AND ${scope.sql} GROUP BY u.id ORDER BY u.name`,
      list.id, ...scope.params,
    ),
  });
});

/**
 * Moves numbers nobody has called yet from some people to others, in one step, equally or by count.
 * Numbers already called stay with whoever called them. Each person is told once.
 */
dialer.post('/dialer/lists/:id/resplit', requirePermission('lead.reassign'), (req, res) => {
  const list = visibleList(req.user, Number(req.params.id));
  const b = z.object({
    from_ids: z.array(z.number().int()).min(1, 'Choose whose numbers to move.').max(100),
    to_ids: z.array(z.number().int()).min(1, 'Choose who gets them.').max(100),
    mode: z.enum(['equal', 'count']).default('equal'),
    counts: z.record(z.string(), z.number().int().min(0).max(10000)).optional(),
  }).parse(req.body);
  const targets = [...new Set(assignablePeople(req.user, b.to_ids))];
  if (!targets.length || targets.length !== new Set(b.to_ids).size) throw new HttpError(400, 'Choose active people you may assign leads to.');
  const scope = leadScope(req.user);
  const marks = b.from_ids.map(() => '?').join(',');
  const movable = all<{ id: number; owner_id: number }>(
    `SELECT l.id, l.owner_id FROM leads l WHERE l.call_list_id = ? AND l.owner_id IN (${marks}) AND ${UNCALLED} AND ${NOT_PROTECTED_SQL} AND ${scope.sql} ORDER BY l.id`,
    list.id, ...b.from_ids, ...scope.params,
  );
  if (b.mode === 'count' && !Object.values(b.counts ?? {}).some((n) => n > 0)) throw new HttpError(400, 'Type how many numbers each person gets.');

  // By count: each person gets up to their number and the rest stay where they are. Equally: everything is shared.
  const quota = new Map(targets.map((id) => [id, b.mode === 'count' ? Math.max(0, b.counts?.[id] ?? 0) : Infinity]));
  let turn = 0;
  const gained = new Map<number, number>();
  const lost = new Map<number, number>();
  const names = new Map(all<{ id: number; name: string }>(`SELECT id, name FROM users WHERE id IN (${targets.map(() => '?').join(',')})`, ...targets).map((u) => [u.id, u.name]));
  tx(() => {
    for (const lead of movable) {
      const open = targets.filter((id) => quota.get(id)! > 0 && id !== lead.owner_id);
      if (!open.length) continue;
      const to = open[turn++ % open.length];
      quota.set(to, quota.get(to)! - 1);
      run('UPDATE leads SET owner_id = ?, presales_id = ?, updated_at = ? WHERE id = ?', to, to, nowIso(), lead.id);
      run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'assign', ?, 'Calling list re-split', ?)`, lead.id, `Assigned to ${names.get(to)}`, req.user.id);
      gained.set(to, (gained.get(to) ?? 0) + 1);
      lost.set(lead.owner_id, (lost.get(lead.owner_id) ?? 0) + 1);
    }
  });
  const moved = [...gained.values()].reduce((s, n) => s + n, 0);
  for (const [id, n] of gained) notify(id, 'Calling list re-split', `${list.name}: ${n} more number${n > 1 ? 's' : ''} for you`, '/dial');
  for (const [id, n] of lost) if (!gained.has(id)) notify(id, 'Calling list re-split', `${list.name}: ${n} number${n > 1 ? 's' : ''} moved to colleagues`, '/dial', { push: false });
  audit(req, 'calllist.resplit', 'call_list', list.id, `${moved} moved from ${b.from_ids.join(',')} to ${targets.join(',')} (${b.mode})`);
  broadcast('leads');
  res.json({ moved, left: movable.length - moved, per_person: Object.fromEntries(gained) });
});
