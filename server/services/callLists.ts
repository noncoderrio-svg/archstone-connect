// Campaign lists (CP and database calling): every uploaded row is kept with what happened to it,
// numbers are handed out in rolling top-ups, and work moves off people who are switched off or idle.
import { all, get, getSetting, minutesFromNow, nowIso, run, tx } from '../db.ts';
import { LEAD_ROLES } from '../../shared/domain.ts';
import { HttpError, assertCan, type SessionUser } from '../auth.ts';
import { audit, broadcast, notify, normalizePhone, type Actor } from './core.ts';
import { alertUser } from './alerts.ts';
import { teamOf } from './hierarchy.ts';
import { ingestLead, logActivity } from './leads.ts';
import { NOT_PROTECTED_SQL } from './protection.ts';
import { isShared, leadView, sharedSql, workOn, workSql } from './sharedLeads.ts';
import { assertFeature } from './workplace.ts';

/** A number nobody has called yet: no call logged on the lead, and no call placed. */
export const UNCALLED = `NOT EXISTS (SELECT 1 FROM activities a WHERE a.lead_id = l.id AND a.type IN ('call','phone_call')) AND NOT EXISTS (SELECT 1 FROM calls c WHERE c.lead_id = l.id)`; // phone_call: calls on the company phone, from Call Sync
/** Untouched: still "Not Contacted" and never called. Only these count towards someone's open share. */
export const UNTOUCHED = `l.stage = 'Not Contacted' AND ${UNCALLED}`;

export const LIST_KINDS = ['CP', 'Database', 'Event', 'Other'] as const;

export type ListRow = Record<string, string>;
export type ListInfo = { id: number; name: string; project_id: number | null; consent_source: string };

const ROLES = LEAD_ROLES.map((r) => `'${r}'`).join(',');

/** Sorts an uploaded file into rows to call, repeats, numbers already in the CRM, and invalid numbers. Nothing is lost: each row is kept. */
export function recordRows(list: ListInfo, rows: ListRow[], actorId: number) {
  const seen = new Set<string>();
  const report = { waiting: 0, repeated_in_file: 0, already_in_crm: 0, invalid: 0 };
  tx(() => {
    rows.forEach((row, i) => {
      const raw = JSON.stringify(row);
      const name = (row.name ?? '').trim().slice(0, 120);
      const given = (row.phone ?? row.mobile ?? '').trim();
      const keep = (status: string, phone: string, reason = '', leadId: number | null = null) =>
        run('INSERT INTO call_list_rows(list_id, row_no, name, phone, raw, status, reason, lead_id) VALUES(?, ?, ?, ?, ?, ?, ?, ?)', list.id, i + 2, name, phone, raw, status, reason, leadId);
      let phone: string;
      try {
        phone = normalizePhone(given);
      } catch {
        report.invalid++;
        return keep('invalid', given, given ? 'Not a valid phone number' : 'No phone number');
      }
      if (seen.has(phone)) { report.repeated_in_file++; return keep('repeat', phone, 'Repeated in the file'); }
      seen.add(phone);
      const existing = existingLead(phone);
      if (existing) {
        report.already_in_crm++;
        noteEnquiry(existing, list, actorId);
        return keep('existing', phone, 'Already in the CRM; owner kept, enquiry added', existing);
      }
      report.waiting++;
      keep('waiting', phone);
    });
  });
  return report;
}

/** The lead a number belongs to, following merges. */
function existingLead(phone: string): number | null {
  const match = get<{ id: number; merged_into: number | null }>('SELECT id, merged_into FROM leads WHERE phone = ?', phone);
  return match ? match.merged_into ?? match.id : null;
}

/** A known contact turned up in a list: record it as a new enquiry on their lead. The owner never changes. */
function noteEnquiry(leadId: number, list: ListInfo, actorId: number | null) {
  const add = (by: number | null, opts: { for?: 'everyone' } = {}) =>
    logActivity(leadId, 'enquiry', `Appeared in calling list: ${list.name}`, 'Owner kept. Shown here so the person handling this lead knows.', by, opts);
  if (!isShared(leadId)) return add(actorId);
  // On a shared lead: a list from the office is a fact for everyone on it. One a member of staff uploaded, or shared out, is their own
  // work, in their own words, like a number typed in by hand: nobody else reads the line or sees the lead move.
  const uploader = get<{ id: number; role: string }>('SELECT u.id, u.role FROM call_lists c JOIN users u ON u.id = c.created_by WHERE c.id = ?', list.id);
  if (!uploader || uploader.role === 'admin') return add(null, { for: 'everyone' });
  return add(uploader.id);
}

/** UNCALLED as this viewer may know it: on a shared lead only the calls they can see count. Needs a leadView `l`. */
export const uncalledSql = (viewer: SessionUser) => `(CASE WHEN l.shared = 1 THEN NOT EXISTS (SELECT 1 FROM activities a WHERE a.lead_id = l.id AND a.type IN ('call','phone_call') AND ${workSql(viewer, 'activities', 'a')})
  AND NOT EXISTS (SELECT 1 FROM calls c WHERE c.lead_id = l.id AND ${workSql(viewer, 'calls', 'c')}) ELSE ${UNCALLED} END)`;

/**
 * Which numbers of a list a re-split may move, on a leadView `l`. An admin has chosen the people of a shared lead, so for an admin it
 * stays where it is. For a manager their own person's part moves like any other number: one that stays behind would say that someone
 * else works it.
 */
export const movableSql = (viewer: SessionUser) => (viewer.role === 'admin' ? `(l.shared = 0 AND ${UNCALLED})`
  : `(${uncalledSql(viewer)} AND (l.shared = 0 OR EXISTS (SELECT 1 FROM lead_members pm WHERE pm.id = l.part_id AND pm.status = 'active' AND pm.user_id = l.owner_id)))`);
/** NOT_PROTECTED_SQL as this viewer may know it. Needs a leadView `l`. */
export const notProtectedSql = (viewer: SessionUser) => NOT_PROTECTED_SQL.replace('pt.completed_at IS NULL', `pt.completed_at IS NULL AND ${workSql(viewer, 'tasks', 'pt')}`);

/**
 * Hands up to `n` waiting rows of a list to one person, oldest first. Each row is claimed in the same step it is used,
 * so a number can never go to two people. A number that reached the CRM since the upload is recorded as an enquiry instead.
 */
export function giveRows(list: ListInfo, userId: number, n: number, actorId: number | null) {
  if (n <= 0) return 0;
  return tx(() => handOut(list, userId, all<WaitingRow>(
    `SELECT id, phone, name, raw FROM call_list_rows WHERE list_id = ? AND status = 'waiting' ORDER BY id LIMIT ?`, list.id, n,
  ), actorId));
}

/**
 * Hands exactly these rows of a list to one person, when they are still waiting. Rows taken meanwhile (a rolling top-up,
 * someone else) are left alone. Otherwise the same as giveRows. Returns how many were given.
 */
export function giveRowIds(listId: number, userId: number, rowIds: number[], actorId: number | null) {
  const list = loadList(listId) as ListInfo | undefined;
  if (!list || !rowIds.length) return 0;
  return tx(() => handOut(list, userId, all<WaitingRow>(
    `SELECT id, phone, name, raw FROM call_list_rows WHERE list_id = ? AND status = 'waiting' AND id IN (${rowIds.map(() => '?').join(',')}) ORDER BY id`,
    list.id, ...rowIds,
  ), actorId));
}

type WaitingRow = { id: number; phone: string; name: string; raw: string };

/** The shared step of giveRows and giveRowIds; runs inside their transaction. */
function handOut(list: ListInfo, userId: number, rows: WaitingRow[], actorId: number | null) {
  let given = 0;
  for (const r of rows) {
    const existing = existingLead(r.phone);
    if (existing) {
      noteEnquiry(existing, list, actorId);
      run(`UPDATE call_list_rows SET status = 'existing', reason = 'Reached the CRM after the upload; owner kept, enquiry added', lead_id = ? WHERE id = ?`, existing, r.id);
      continue;
    }
    const row = JSON.parse(r.raw) as ListRow;
    const budget = Number(row.budget_lakhs);
    const lead = ingestLead({
      name: r.name || 'Cold list contact',
      phone: r.phone,
      email: row.email,
      source: 'Sheet Upload',
      project_id: list.project_id,
      configuration: row.configuration,
      budget_lakhs: budget > 0 ? budget : null,
      preferred_location: row.preferred_location,
      notes: row.notes,
      owner_id: userId,
      wa_opt_in: Boolean(list.consent_source),
      wa_opt_in_source: list.consent_source || undefined,
    }, actorId, { quiet: true });
    run('UPDATE leads SET call_list_id = ?, presales_id = ? WHERE id = ?', list.id, userId, lead.id);
    run(`UPDATE call_list_rows SET status = 'assigned', lead_id = ?, assigned_to = ?, assigned_at = ? WHERE id = ?`, lead.id, userId, nowIso(), r.id);
    given++;
  }
  return given;
}

/** SQL on leads `l`: not shared. A shared lead has several people, so it never takes part in top-ups, idle moves or a re-split. */
const ONE_OWNER = () => `NOT ${sharedSql('l.id')}`;

/** What one person holds of a list, as this viewer may count it: their single-owner numbers, and their part of shared ones. */
export function heldNumbers(viewer: SessionUser, listId: number, userId: number) {
  const own = get<{ total: number; untouched: number }>(
    `SELECT COUNT(*) AS total, COALESCE(SUM(${UNTOUCHED}), 0) AS untouched FROM leads l WHERE l.call_list_id = ? AND l.owner_id = ? AND l.deleted_at IS NULL AND ${ONE_OWNER()}`, listId, userId,
  )!;
  const parts = get<{ total: number; untouched: number }>(
    `SELECT COUNT(*) AS total, COALESCE(SUM(m.stage = 'Not Contacted'
         AND NOT EXISTS (SELECT 1 FROM activities a WHERE a.lead_id = m.lead_id AND a.actor_id = m.user_id AND a.type IN ('call','phone_call'))
         AND NOT EXISTS (SELECT 1 FROM calls c WHERE c.lead_id = m.lead_id AND c.user_id = m.user_id)), 0) AS untouched
     FROM lead_members m JOIN leads l ON l.id = m.lead_id
     WHERE m.user_id = ? AND m.status = 'active' AND l.call_list_id = ? AND l.deleted_at IS NULL AND ${workOn(viewer, 'm.lead_id', 'm.user_id')}`, userId, listId,
  )!;
  return { total: own.total + parts.total, untouched: own.untouched + parts.untouched };
}

/** How many of this list's numbers a person holds that are still untouched. */
export const untouchedFor = (listId: number, userId: number) =>
  get<{ n: number }>(`SELECT COUNT(*) n FROM leads l WHERE l.call_list_id = ? AND l.owner_id = ? AND l.deleted_at IS NULL AND ${UNTOUCHED} AND ${ONE_OWNER()}`, listId, userId)!.n;

const loadList = (id: number) => get<any>('SELECT * FROM call_lists WHERE id = ?', id);

/** Members who can take numbers now: on the list, switched on there, an active account in a lead role. */
function workingMembers(listId: number) {
  return all<{ user_id: number }>(
    `SELECT m.user_id FROM call_list_members m JOIN users u ON u.id = m.user_id
     WHERE m.list_id = ? AND m.active = 1 AND u.status = 'active' AND u.role IN (${ROLES}) ORDER BY m.user_id`, listId,
  ).map((m) => m.user_id);
}

/** Tops up everyone on a rolling list whose untouched numbers fell below the line. Each person is told once per top-up. */
export function refillList(listId: number, onlyUser?: number) {
  const list = loadList(listId);
  if (!list || !list.rolling || list.paused) return 0;
  let total = 0;
  for (const userId of workingMembers(list.id)) {
    if (onlyUser && userId !== onlyUser) continue;
    if (!get(`SELECT 1 AS x FROM call_list_rows WHERE list_id = ? AND status = 'waiting' LIMIT 1`, list.id)) break;
    // Someone idle gets nothing new (it would only be moved off them again); asking for their next lead tops them up.
    if (!onlyUser && isIdle(list, userId)) continue;
    if (untouchedFor(list.id, userId) >= Math.max(1, list.refill_below)) continue;
    const n = giveRows(list, userId, list.refill_size, null);
    if (n) {
      total += n;
      notify(userId, 'More numbers for you', `${list.name}: ${n} new number${n > 1 ? 's' : ''} added to your calling`, '/dial', { push: false });
    }
  }
  return total;
}

/** Tops up every rolling list one person is on. Called when they ask for their next lead, so they never run dry. */
export function refillForUser(userId: number) {
  const lists = all<{ list_id: number }>(
    `SELECT m.list_id FROM call_list_members m JOIN call_lists c ON c.id = m.list_id
     WHERE m.user_id = ? AND m.active = 1 AND c.rolling = 1 AND c.paused = 0
       AND EXISTS (SELECT 1 FROM call_list_rows r WHERE r.list_id = c.id AND r.status = 'waiting')`, userId,
  );
  for (const l of lists) refillList(l.list_id, userId);
}

/** When this person last did anything in the CRM: opened it, logged a call or note, placed a call, or was given list numbers. */
export function lastSeen(userId: number): string | null {
  return get<{ t: string | null }>(
    `SELECT MAX(t) AS t FROM (
       SELECT MAX(created_at) AS t FROM audit_log WHERE actor_id = ?
       UNION ALL SELECT MAX(created_at) FROM activities WHERE actor_id = ?
       UNION ALL SELECT MAX(created_at) FROM calls WHERE user_id = ?
       UNION ALL SELECT MAX(assigned_at) FROM call_list_rows WHERE assigned_to = ?)`, userId, userId, userId, userId, // asking for numbers counts as being here
  )!.t;
}

/** Minutes of office time so far today (India time), or -1 outside office hours. */
function officeMinutesToday() {
  const h = getSetting<{ start: number; end: number }>('sla_hours', { start: 9, end: 21 });
  const ist = new Date(Date.now() + 330 * 60000);
  const minute = ist.getUTCHours() * 60 + ist.getUTCMinutes();
  return minute >= h.start * 60 && minute < h.end * 60 ? minute - h.start * 60 : -1;
}

/** Idle on this list: it sets an idle limit, the office has been open that long today, and the person did nothing in that time. */
function isIdle(list: { idle_hours: number }, userId: number) {
  if (!(list.idle_hours > 0 && officeMinutesToday() >= list.idle_hours * 60)) return false;
  const seen = lastSeen(userId);
  return !seen || seen < minutesFromNow(-list.idle_hours * 60);
}

/**
 * Safe redistribution: untouched numbers held by someone who was taken off the list, switched off, or (when the list sets it)
 * idle for that many office hours, go to the working members with the fewest untouched numbers. Called numbers, and protected
 * leads, never move. The idle clock counts office time only, so nobody loses their numbers overnight.
 */
export function redistributeIdle(listId: number) {
  const list = loadList(listId);
  if (!list) return 0;
  const working = workingMembers(list.id);
  if (!working.length) return 0;
  const holders = all<{ owner_id: number }>(
    `SELECT DISTINCT l.owner_id FROM leads l WHERE l.call_list_id = ? AND l.owner_id IS NOT NULL AND l.deleted_at IS NULL AND ${UNTOUCHED} AND ${ONE_OWNER()}`, list.id,
  ).map((r) => r.owner_id);
  const out = holders.filter((id) => {
    if (!working.includes(id)) return Boolean(get('SELECT 1 AS x FROM call_list_members WHERE list_id = ? AND user_id = ?', list.id, id)) || !activeUser(id);
    return isIdle(list, id);
  });
  const receivers = working.filter((id) => !out.includes(id));
  if (!out.length || !receivers.length) return 0;

  const load = new Map(receivers.map((id) => [id, untouchedFor(list.id, id)]));
  const names = new Map(all<{ id: number; name: string }>(`SELECT id, name FROM users`).map((u) => [u.id, u.name]));
  const gained = new Map<number, number>();
  let moved = 0;
  tx(() => {
    for (const from of out) {
      const leads = all<{ id: number }>(
        `SELECT l.id FROM leads l WHERE l.call_list_id = ? AND l.owner_id = ? AND l.deleted_at IS NULL AND ${UNTOUCHED} AND ${NOT_PROTECTED_SQL} AND ${ONE_OWNER()} ORDER BY l.id`, list.id, from,
      );
      for (const lead of leads) {
        const to = [...load.entries()].sort((a, b) => a[1] - b[1] || a[0] - b[0])[0][0];
        load.set(to, load.get(to)! + 1);
        run('UPDATE leads SET owner_id = ?, presales_id = ?, updated_at = ? WHERE id = ?', to, to, nowIso(), lead.id);
        run(`UPDATE call_list_rows SET assigned_to = ?, assigned_at = ? WHERE lead_id = ? AND list_id = ?`, to, nowIso(), lead.id, list.id);
        logActivity(lead.id, 'assign', `Assigned to ${names.get(to) ?? 'a colleague'}`, `Calling list ${list.name}: moved from ${names.get(from) ?? 'someone'}, who is not working this list now`, null);
        gained.set(to, (gained.get(to) ?? 0) + 1);
        moved++;
      }
    }
    if (moved) run(`INSERT INTO audit_log(actor_id, action, entity, entity_id, detail) VALUES(NULL, 'calllist.redistribute', 'call_list', ?, ?)`,
      String(list.id), `${moved} untouched numbers moved from ${out.map((id) => names.get(id) ?? id).join(', ')}`);
  });
  for (const [id, n] of gained) notify(id, 'Numbers moved to you', `${list.name}: ${n} number${n > 1 ? 's' : ''} from a colleague who is not working this list now`, '/dial', { push: false });
  return moved;
}

const activeUser = (id: number) => Boolean(get(`SELECT 1 AS x FROM users WHERE id = ? AND status = 'active'`, id));

let lastPass = '';
/** Once a minute: move work off people who are not working, then top up rolling lists. */
export function callListTick(force = false) {
  const now = nowIso().slice(0, 16);
  if (!force && now === lastPass) return;
  lastPass = now;
  const lists = all<{ id: number }>(`SELECT DISTINCT list_id AS id FROM call_list_members`);
  for (const l of lists) {
    redistributeIdle(l.id);
    refillList(l.id);
  }
}

/** One line per row that was not added, for the rejected-rows download. */
export function rejectedCsv(listId: number) {
  const rows = all<{ row_no: number; name: string; phone: string; status: string; reason: string; raw: string }>(
    `SELECT row_no, name, phone, status, reason, raw FROM call_list_rows WHERE list_id = ? AND status IN ('invalid','repeat','existing') ORDER BY row_no`, listId,
  );
  const cell = (v: string) => (/[",\n\r]/.test(v) || /^[=+\-@]/.test(v) ? `"${(/^[=+\-@]/.test(v) ? `'${v}` : v).replace(/"/g, '""')}"` : v);
  const label: Record<string, string> = { invalid: 'Invalid number', repeat: 'Repeated in file', existing: 'Already in CRM' };
  const lines = ['Row,Name,Phone,Result,Reason'];
  for (const r of rows) {
    const given = (JSON.parse(r.raw) as ListRow).phone ?? r.phone;
    lines.push([String(r.row_no), r.name, given || r.phone, label[r.status] ?? r.status, r.reason].map(cell).join(','));
  }
  return lines.join('\r\n');
}

// ---------- Sharing rules, used by the calling-list screens and the AI assistant alike ----------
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

const activeCallers = (ids: number[]) =>
  ids.filter((id) => get(`SELECT 1 AS x FROM users WHERE id = ? AND status = 'active' AND role IN (${ROLES})`, id));

/** Who a manager may move leads to, by the same rule as reassigning leads: their own team when they lead one. */
export function assignablePeople(user: SessionUser, ids: number[]) {
  const active = activeCallers(ids);
  if (user.role === 'admin' || user.role === 'site_head') return active;
  const team = teamOf(user.id);
  const limited = team.length || user.role === 'sourcing_manager' || user.role === 'closing_manager';
  return limited ? active.filter((id) => id === user.id || team.includes(id)) : active;
}

/** A list this person can see: at least one of its leads is in their view. 404 otherwise, so ids cannot be probed. */
export function visibleList(user: SessionUser, id: number) {
  const list = get<any>('SELECT * FROM call_lists WHERE id = ?', id);
  const v = leadView(user);
  if (!list || !get(`SELECT 1 AS x FROM ${v.from} l WHERE l.call_list_id = ? AND ${v.sql} LIMIT 1`, id)) throw new HttpError(404, 'List not found.');
  return list;
}

// ---------- A batch of waiting numbers, given out on request (the AI assistant's call-list batch) ----------
export const MAX_BATCH = 500;

export interface ListBatchPlan {
  list: { id: number; name: string; paused: boolean };
  /** Exactly the waiting rows that will be given, and to whom. */
  rows: { rowId: number; toUserId: number }[];
  perPerson: Record<number, number>;
  /** All numbers waiting on the list now, before this batch. */
  waitingTotal: number;
}

const aiNote = (actor: Actor) => (actor.via === 'ai' && actor.actionId ? `; AI action #${actor.actionId}` : '');

/**
 * Plans giving up to `count` waiting numbers of a list, shared equally between `people`, oldest rows first. Every check, no writes.
 * Same rules as the screens: the reassign permission, the dialer switched on, a list the speaker made or can see, and only people
 * they may assign leads to (their own team when they lead one).
 */
export function planListBatch(actor: Actor, input: { listId: number; people: number[]; count: number }): ListBatchPlan {
  const { user } = actor;
  assertCan(user, 'lead.reassign');
  assertFeature('dialer');
  const list = get<any>('SELECT * FROM call_lists WHERE id = ?', input.listId);
  if (!list) throw new HttpError(404, 'List not found.');
  if (list.created_by !== user.id) visibleList(user, list.id);
  const asked = [...new Set(input.people)];
  if (!asked.length) throw new HttpError(400, 'Choose who gets the numbers.');
  const people = [...new Set(assignablePeople(user, asked))];
  if (people.length !== asked.length) throw new HttpError(400, 'Choose active people you may assign leads to.');
  const count = Number(input.count);
  if (!Number.isInteger(count) || count < 1 || count > MAX_BATCH) throw new HttpError(400, `Choose between 1 and ${MAX_BATCH} numbers.`);

  const waitingTotal = get<{ n: number }>(`SELECT COUNT(*) n FROM call_list_rows WHERE list_id = ? AND status = 'waiting'`, list.id)!.n;
  const waiting = all<{ id: number }>(`SELECT id FROM call_list_rows WHERE list_id = ? AND status = 'waiting' ORDER BY id LIMIT ?`, list.id, count);
  const next = splitter(people);
  const rows = waiting.map((r) => ({ rowId: r.id, toUserId: next() }));
  const perPerson: Record<number, number> = {};
  for (const r of rows) perPerson[r.toUserId] = (perPerson[r.toUserId] ?? 0) + 1;
  return { list: { id: list.id, name: list.name, paused: Boolean(list.paused) }, rows, perPerson, waitingTotal };
}

/**
 * Gives exactly the planned rows, in one transaction. A row taken meanwhile (or whose number reached the CRM since the upload)
 * is skipped, never replaced. Each person is told once, after the commit.
 */
export function applyListBatch(actor: Actor, plan: ListBatchPlan) {
  const byPerson = new Map<number, number[]>();
  for (const r of plan.rows) byPerson.set(r.toUserId, [...(byPerson.get(r.toUserId) ?? []), r.rowId]);
  const given: Record<number, number> = {};
  const total = tx(() => {
    let sum = 0;
    for (const [userId, rowIds] of byPerson) sum += given[userId] = giveRowIds(plan.list.id, userId, rowIds, actor.user.id);
    audit({ user: actor.user, ip: actor.ip }, 'calllist.ai_batch', 'call_list', plan.list.id,
      `${Object.entries(given).map(([id, n]) => `${n} to ${id}`).join(', ')}; ${plan.rows.length - sum} skipped${aiNote(actor)}`);
    return sum;
  });
  for (const [userId, n] of Object.entries(given)) {
    if (n > 0) alertUser(Number(userId), 'new_lead', `${n} new number${n > 1 ? 's' : ''} to call`, `${plan.list.name}: added to your calling`, '/dial');
  }
  if (total) broadcast('leads');
  return { given, skipped: plan.rows.length - total };
}
