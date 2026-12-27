/**
 * Shared leads: one customer, several callers, each with their own part of the lead (a row of lead_members).
 * This is the only file that writes to lead_members. Reading rules (own view, whose work, silent limits) are in
 * sharedView.ts and passed on from here, so everything can be imported from this file.
 *
 * Nothing here checks the caller's role; the routes do. Nothing here may tell a caller about a colleague:
 * whatever names people goes to `tellAdmins` or to a timeline row with no owner row, which only admins can read.
 */
import {
  BOOKING_PERSON_SQL, CHAIN_COLUMNS, CLOSED_NOTE, PART_COLUMNS, holderFor, otherEnd, heldUntil, ints, isShared, listedTaskSql, memberOf, membersOf, personOf, personSql, safetyOf, sharedRules, workOn, workPeople, workSql,
  type ClosedReason, type Member,
} from './sharedView.ts';
import { SHARED_LEAD_ROLES, SHARED_STAGE_ORDER } from '../../shared/domain.ts';
import { HttpError, userById, type SessionUser } from '../auth.ts';
import { all, get, nowIso, run, tx } from '../db.ts';
import { alertUser } from './alerts.ts';
import { audit, broadcast, notify, type Actor } from './core.ts';
import { logActivity } from './leads.ts';
import { keepNumbers } from './phoneCalls.ts';
import { rescore } from './scoring.ts';
import { formatIst } from './whatsapp.ts';
import { dutyStateOf, featureOn } from './workplace.ts';

export * from './sharedView.ts';

const auditBy = (actor: Actor) => ({ user: actor.user, ip: actor.ip });
const nameOf = (userId: number | null | undefined) => (userId == null ? '' : get<{ name: string }>('SELECT name FROM users WHERE id = ?', userId)?.name ?? 'Removed');
const rawLead = (leadId: number) => get<any>('SELECT * FROM leads WHERE id = ?', leadId);
const activeBooking = (leadId: number) => Boolean(get(`SELECT 1 AS x FROM bookings WHERE lead_id = ? AND status = 'active'`, leadId));
const parseList = (text: string): string[] => { try { const v = JSON.parse(text); return Array.isArray(v) ? v : []; } catch { return []; } };

// ---------- Whose work a row is ----------
/**
 * Kinds where several people may have a row: another number of the customer, a visit that was handed over (each person it came from),
 * a timeline line shown to who took the lead over ('activity_seen'), a line someone could read before its writer got a part of their own
 * and still reads under that name ('activity_kept'), and who typed in a WhatsApp yes.
 */
const SEVERAL = ['lead_phone', 'visit_from', 'activity_seen', 'activity_kept', 'consent', 'chat_end'];
/**
 * Says whose work a row is when its own person column does not. One person for each row, except the kinds above.
 * About a part (its id): 'handed_to' says who the lead was handed to, 'part_from' who it came from, 'presales' who reads as its pre-sales,
 * 'handed_apart' that the person it was handed to had a part of their own, so the two are no chain (chainLinkSql).
 * About a booking: 'booking' is whose it is now, 'booking_credit' who it counts for once it has moved on (BOOKING_PERSON_SQL).
 */
export function tagWork(kind: string, refId: number, userId: number, leadId: number) {
  if (!SEVERAL.includes(kind)) run('DELETE FROM lead_work_owner WHERE kind = ? AND ref_id = ? AND user_id != ?', kind, refId, userId);
  run('INSERT OR IGNORE INTO lead_work_owner(kind, ref_id, user_id, lead_id) VALUES(?, ?, ?, ?)', kind, refId, userId, leadId);
}
/** Forgets who a row belonged to. Call it when the row itself is deleted: SQLite can give the same id to a new row. */
export function untagWork(kind: string, refId: number, userId?: number) {
  run(`DELETE FROM lead_work_owner WHERE kind = ? AND ref_id = ?${userId == null ? '' : ' AND user_id = ?'}`, kind, refId, ...(userId == null ? [] : [userId]));
  const beside = userId == null ? { visit: ['visit_from'], activity: ['activity_seen', 'activity_kept'], message: ['chat'], booking: ['booking_credit'] }[kind] : undefined;
  for (const other of beside ?? []) run('DELETE FROM lead_work_owner WHERE kind = ? AND ref_id = ?', other, refId);
}
/** Forgets what was said about a part itself, before its id can be used again. */
const untagPart = (partId: number) => { for (const kind of ['handed_to', 'handed_apart', 'part_from', 'presales']) untagWork(kind, partId); };
export const workOwnerOf = (kind: string, refId: number): number | null =>
  get<{ user_id: number }>('SELECT user_id FROM lead_work_owner WHERE kind = ? AND ref_id = ? LIMIT 1', kind, refId)?.user_id ?? null;

// ---------- Writing to a part ----------
export type PartFields = Partial<Omit<Member, 'id' | 'lead_id' | 'user_id'>>;
const WRITABLE = new Set<string>([...PART_COLUMNS, 'status', 'closed_reason', 'closed_at', 'closed_by', 'added_via', 'added_by', 'added_at', 'do_not_contact']);

/**
 * Writes to one part and leaves the summary alone, for changes made of several steps.
 * A part in a hand-off chain is one part going on with the other end (see chainOf): its stage, the customer's requirements, tags and
 * last result are written to both, so the pre-sales and whoever has the lead always read the same, as on a lead with one owner.
 */
function setPart(leadId: number, userId: number, fields: PartFields) {
  const values = { updated_at: nowIso(), ...fields } as Record<string, string | number | null>;
  const keys = Object.keys(values).filter((k) => values[k] !== undefined);
  const wrong = keys.find((k) => !WRITABLE.has(k));
  if (wrong) throw new Error(`Not a field of a part: ${wrong}`);
  run(`UPDATE lead_members SET ${keys.map((k) => `${k} = ?`).join(', ')} WHERE lead_id = ? AND user_id = ?`, ...keys.map((k) => values[k]), leadId, userId);
  const both = keys.filter((k) => (CHAIN_COLUMNS as readonly string[]).includes(k));
  const other = both.length ? otherEnd(leadId, userId) : undefined;
  if (other) run(`UPDATE lead_members SET ${[...both, 'updated_at'].map((k) => `${k} = ?`).join(', ')} WHERE id = ?`, ...[...both, 'updated_at'].map((k) => values[k]), other.id);
}

/** Writes to one part, sets its updated_at, then works the summary out again. Never write to lead_members anywhere else. */
export function updatePart(leadId: number, userId: number, fields: PartFields) {
  tx(() => { setPart(leadId, userId, fields); syncSharedLead(leadId); });
}

/** Someone worked the lead: last activity now, on one part or on every active part. */
export function touchPart(leadId: number, who: number | 'everyone') {
  const people = who === 'everyone' ? membersOf(leadId, 'active').map((m) => m.user_id) : [who];
  tx(() => {
    for (const userId of people) setPart(leadId, userId, { last_activity_at: nowIso(), inactive_alerted: 0 });
    syncSharedLead(leadId);
  });
}

/** Works out one part's score, or every active part's, then the summary. */
export function scorePart(leadId: number, userId?: number, opts: { quiet?: boolean; actorId?: number | null } = {}) {
  const withPerson: Parameters<typeof rescore>[1] & { userId?: number } = userId == null ? opts : { ...opts, userId };
  rescore(leadId, withPerson);
  syncSharedLead(leadId);
}

/**
 * Whose part a change goes to. Null on a lead that is not shared.
 * `personId` is what the screen asked for: an admin must choose; anyone else has it ignored without a word when it is not theirs to see.
 * Someone with no part of their own (a site head, a manager) must choose too when they can see several people at work: guessing would
 * put a visit or a stop on the wrong person. `toRead`: nothing is changed, so the part their view shows will do.
 */
export function partFor(actor: SessionUser, lead: any, personId?: number | null, toRead = false): Member | null {
  if (!isShared(lead.id)) return null;
  const onLead = (userId: number | null | undefined) => { const m = memberOf(lead.id, userId); return m && m.status !== 'removed' ? m : undefined; };
  if (actor.role === 'admin') {
    if (personId == null) throw new HttpError(400, 'This lead is shared. Choose whose part to change.');
    const chosen = onLead(personId);
    if (!chosen) throw new HttpError(400, 'That person is not on this lead.');
    return chosen;
  }
  const people = workPeople(actor);
  const alone = people !== 'all' && people.users.length === 1 && !people.projects.length;
  const chosen = alone ? undefined : onLead(personId);
  if (chosen && partVisible(actor, chosen)) return chosen;
  const own = onLead(actor.id);
  if (own) return own;
  const seen = membersOf(lead.id, 'on_lead').filter((m) => partVisible(actor, m));
  const picked = seen.find((m) => m.id === lead.part_id);
  const working = seen.filter((m) => m.status === 'active');
  if (picked && (toRead || (working.length || seen.length) === 1)) return picked;
  if (picked) throw new HttpError(400, 'Choose whose part to change.');
  throw new HttpError(404, 'Lead not found.');
}

/**
 * For a note or a call with no person named, by someone who has no part of their own: the one part they read, or null. On any other
 * lead what a manager or a site head writes is on the owner's lead: the owner reads it, and a call moves the lead on. With several
 * people in sight nobody is guessed, and for an admin never: their line stays the office's own.
 */
export function onlyPartSeen(actor: SessionUser, lead: any): Member | null {
  if (actor.role === 'admin' || !isShared(lead.id)) return null;
  const own = memberOf(lead.id, actor.id);
  if (own && own.status !== 'removed') return null;
  try { return partFor(actor, lead, null); } catch (e) { if (e instanceof HttpError) return null; throw e; }
}

const partVisible = (viewer: SessionUser, m: Member) => {
  const p = workPeople(viewer);
  return p === 'all' || p.users.includes(m.user_id) || (m.project_id != null && p.projects.includes(m.project_id));
};

// ---------- The summary on the lead ----------
const rank = (stage: string) => {
  const at = (SHARED_STAGE_ORDER as readonly string[]).indexOf(stage);
  if (at >= 0) return at;
  // A part left on Booked with no booking behind it counts as the deal it was.
  return stage === 'Booked' ? SHARED_STAGE_ORDER.length : SHARED_STAGE_ORDER.indexOf('Contacted');
};
const ended = (m: Member) => m.stage === 'Lost' || m.stage === 'Unqualified';
const HEAT: Record<string, number> = { Hot: 2, Warm: 1, Cold: 0 };

/** Works out the lead row of a shared lead again from its parts, for the admin's lists and reports. Does nothing on other leads. */
export function syncSharedLead(leadId: number) {
  const parts = membersOf(leadId, 'on_lead');
  const lead = parts.length ? rawLead(leadId) : undefined;
  if (!lead) return;
  const open = parts.filter((m) => m.status === 'active' && !ended(m));
  const furthest = (list: Member[]) => list.reduce((best, m) => (rank(m.stage) > rank(best.stage) ? m : best)).stage;
  const going = open.length ? open : parts.filter((m) => !ended(m));
  let stage = going.length ? furthest(going) : parts.every((m) => m.stage === 'Lost') ? 'Lost' : 'Unqualified';
  if (activeBooking(leadId)) stage = 'Booked';
  else if (stage === 'Booked') stage = 'Working Deal';

  const newestFirst = [...parts].sort((a, b) => b.last_activity_at.localeCompare(a.last_activity_at) || b.id - a.id);
  const main = parts.find((m) => m.user_id === lead.owner_id);
  const lost = stage === 'Lost' ? main?.lost_reason || newestFirst.find((m) => m.lost_reason)?.lost_reason || '' : '';
  const heat = [...(open.length ? open : parts)].sort((a, b) => (HEAT[b.temperature] ?? 0) - (HEAT[a.temperature] ?? 0) || b.score - a.score || a.id - b.id)[0];
  const answered = parts.map((m) => m.first_response_at).filter((t): t is string => Boolean(t)).sort()[0] ?? null;
  const latest = [lead.last_activity_at, ...parts.map((m) => m.last_activity_at)].sort().at(-1);
  run(
    `UPDATE leads SET stage = ?, lost_reason = ?, temperature = ?, temperature_set_by = ?, temperature_set_at = ?, temperature_note = ?, hot_at = ?,
       score = ?, score_reason = ?, score_factors = ?, last_disposition = ?, labels = ?, first_response_at = ?, last_activity_at = ?,
       sla_warned = 1, sla_alerted = 1, sla_escalated = 1, inactive_alerted = 1, updated_at = ? WHERE id = ?`,
    stage, lost, heat.temperature, heat.temperature_set_by, heat.temperature_set_at, heat.temperature_note, heat.hot_at,
    heat.score, heat.score_reason, heat.score_factors, newestFirst.find((m) => m.last_disposition)?.last_disposition ?? '',
    JSON.stringify([...new Set(parts.flatMap((m) => parseList(m.labels)))]), answered, latest, nowIso(), leadId,
  );
}

// ---------- Telling people ----------
/** Bell and phone alert to every active admin. The only place where a colleague may be named. */
export function tellAdmins(leadId: number, title: string, body: string) {
  for (const a of all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`)) alertUser(a.id, 'team', title, body, `/leads/${leadId}?people=1`);
}
const tellClosed = (lead: any, userId: number) => notify(userId, 'Lead closed', `${lead.name}: this lead is closed.`, `/leads/${lead.id}`, { push: false });

// ---------- Making parts ----------
export interface PersonInput { user_id: number; project_id?: number | null }

/** The project a person pitches when the admin did not choose one. */
export function defaultProject(userId: number, leadProjectId: number | null | undefined): number | null {
  const own = all<{ project_id: number }>('SELECT project_id FROM user_projects WHERE user_id = ? ORDER BY project_id', userId).map((p) => p.project_id);
  if (leadProjectId && own.includes(leadProjectId)) return leadProjectId;
  return own[0] ?? leadProjectId ?? null;
}

function insertPart(leadId: number, userId: number, fields: PartFields) {
  const values = fields as Record<string, string | number | null>;
  const keys = Object.keys(values).filter((k) => values[k] !== undefined);
  run(`INSERT INTO lead_members(lead_id, user_id, ${keys.join(', ')}) VALUES(?, ?, ${keys.map(() => '?').join(', ')})`, leadId, userId, ...keys.map((k) => values[k]));
  untagPart(memberOf(leadId, userId)!.id); // An id can be used again after its row was deleted.
}

/** A person starts now, on a new part or on their old one: their first-call and idle clocks too. */
const freshStart = (): PartFields => ({
  status: 'active', closed_reason: '', closed_at: null, closed_by: null, do_not_contact: 0, added_at: nowIso(), last_activity_at: nowIso(),
  sla_warned: 0, sla_alerted: 0, sla_escalated: 0, inactive_alerted: 0,
});

/**
 * The lines every lead begins with, for a new person: how it came in, and who it was given to. The first is there already for
 * everyone when the customer or an admin made the lead. When a colleague typed it in, this person gets the line without a name
 * or the colleague's words (admins do not see the copy: see NOT_A_COPY_SQL). Returns the "Assigned to" line, or 0.
 */
function firstRows(leadId: number, userId: number, body: string, byId: number | null) {
  const made = get<{ title: string; created_at: string; hidden: number }>(
    `SELECT a.title, a.created_at, a.actor_id IS NOT NULL AND a.actor_id != ? AND (SELECT role FROM users WHERE id = a.actor_id) != 'admin' AS hidden
     FROM activities a WHERE a.lead_id = ? AND a.type = 'created' AND ${NOT_A_COPY_SQL} ORDER BY a.id LIMIT 1`, userId, leadId,
  );
  if (made?.hidden && !get(`SELECT 1 AS x FROM lead_work_owner w JOIN activities a ON a.id = w.ref_id WHERE w.kind = 'activity' AND w.lead_id = ? AND w.user_id = ? AND a.type = 'created'`, leadId, userId)) {
    const copy = logActivity(leadId, 'created', made.title, '', null, { for: userId });
    run('UPDATE activities SET created_at = ? WHERE id = ?', made.created_at, copy);
  }
  return byId != null ? logActivity(leadId, 'assign', `Assigned to ${nameOf(userId)}`, body, byId, { for: userId }) : 0;
}
/** Leaves out the copies of the "Lead created" line that firstRows makes, for an admin's timeline. Needs activities `a`. */
export const NOT_A_COPY_SQL = `NOT (a.type = 'created' AND EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'activity' AND wo.ref_id = a.id))`;

/** Facts about the customer that a new person starts with. Nothing a colleague did or wrote: PAN and Aadhaar numbers only go along with the lead itself (movePart). */
const customerFacts = (from: any): PartFields => ({
  email: from.email, configuration: from.configuration, budget_lakhs: from.budget_lakhs, preferred_location: from.preferred_location, timeline: from.timeline,
});

/** The customer's own words, only while nobody on the staff has worked the lead or could have rewritten them. */
function enquiryText(lead: any) {
  if (!lead.notes || lead.first_response_at) return '';
  const rows = all<{ type: string; body: string; role: string | null; actor_id: number | null }>(
    'SELECT a.type, a.body, a.actor_id, u.role FROM activities a LEFT JOIN users u ON u.id = a.actor_id WHERE a.lead_id = ?', lead.id,
  );
  const worked = rows.some((r) => r.actor_id != null && r.role !== 'admin');
  return !worked && rows.some((r) => ['created', 'enquiry'].includes(r.type) && r.body === lead.notes) ? lead.notes as string : '';
}

/**
 * The current owner's part, made from the lead row as it stands. Visits they are about to take stay theirs.
 * `others`: everyone else who has a part on the lead from now on. What they wrote stays their own.
 */
function insertOwnerPart(lead: any, via: 'owner' | 'merge', stays: boolean, byId: number | null, others: number[]) {
  const insiders = ints([...new Set([...others, lead.owner_id as number])]);
  const values = Object.fromEntries(PART_COLUMNS.map((c) => [c, lead[c]])) as PartFields;
  const stopped = stays && lead.do_not_contact === 1;
  insertPart(lead.id, lead.owner_id, {
    ...values, added_via: via, added_by: byId, added_at: lead.created_at, do_not_contact: stopped ? 1 : 0,
    status: !stays ? 'removed' : stopped ? 'closed' : 'active',
    closed_reason: !stays ? 'admin' : stopped ? 'do_not_contact' : '',
    closed_at: !stays || stopped ? nowIso() : null, closed_by: !stays || stopped ? byId : null,
  });
  for (const v of all<{ id: number }>(`SELECT x.id FROM site_visits x LEFT JOIN users u ON u.id = x.created_by
      WHERE x.lead_id = ? AND x.host_id = ? AND (x.${OPEN_VISIT} OR x.created_by IS NULL OR u.role = 'admin')`, lead.id, lead.owner_id)) {
    tagWork('visit', v.id, lead.owner_id, lead.id);
  }
  // A past visit that a person with no part booked on their lead (their manager, whoever had the lead before): the owner could read it
  // already. The credit for booking it stays where it was. Visits still ahead are settled in keepOpenWork.
  for (const v of all<{ id: number; created_by: number }>(`SELECT x.id, x.created_by FROM site_visits x JOIN users u ON u.id = x.created_by
      WHERE x.lead_id = ? AND NOT x.${OPEN_VISIT} AND u.role != 'admin' AND x.created_by NOT IN (${insiders})
        AND NOT EXISTS (SELECT 1 FROM lead_work_owner w WHERE w.kind = 'visit' AND w.ref_id = x.id)`, lead.id)) {
    tagWork('visit_from', v.id, v.created_by, lead.id);
    tagWork('visit', v.id, lead.owner_id, lead.id);
  }
  // What the owner could read of the office stays readable to them: it was about their lead. So does what their own managers wrote, and
  // anyone else who gets no part: the owner read it yesterday, and it must not vanish because a colleague was added.
  // How the customer came in is everyone's when the customer or an admin made the lead.
  const outsider = (by: string) => `(x.${by} IS NULL OR u.role = 'admin' OR x.${by} NOT IN (${insiders}))`;
  // A request for approval made by anyone else (their manager asking for a discount, or someone who gets a part now) is about the owner's
  // deal, and stays on their page. Whoever asked still reads their own request: see workSql.
  for (const [kind, table, by, extra, who] of [['activity', 'activities', 'actor_id', `AND x.type NOT IN ('created','enquiry')`, outsider('actor_id')], ['score_event', 'score_events', 'actor_id', '', outsider('actor_id')],
    ['document', 'documents', 'uploaded_by', '', outsider('uploaded_by')], ['approval', 'approvals', 'requested_by', '', '1 = 1']] as const) {
    run(`INSERT OR IGNORE INTO lead_work_owner(kind, ref_id, user_id, lead_id) SELECT ?, x.id, ?, x.lead_id FROM ${table} x LEFT JOIN users u ON u.id = x.${by}
         WHERE x.lead_id = ? AND ${who} ${extra} AND NOT EXISTS (SELECT 1 FROM lead_work_owner w WHERE w.kind = ? AND w.ref_id = x.id)`,
      kind, lead.owner_id, lead.id, kind);
  }
  // "Lead created" or "Enquired again" typed in by such a person: shown to the owner, and still that person's line for the admins.
  run(`INSERT OR IGNORE INTO lead_work_owner(kind, ref_id, user_id, lead_id) SELECT 'activity_seen', x.id, ?, x.lead_id FROM activities x JOIN users u ON u.id = x.actor_id
       WHERE x.lead_id = ? AND x.type IN ('created','enquiry') AND u.role != 'admin' AND x.actor_id NOT IN (${insiders})`, lead.owner_id, lead.id);
  // What the others who get a part now wrote before it: the owner read that too, and keeps reading it under their names. It stays
  // those people's own line. Only what they write from now on is out of the owner's sight.
  run(`INSERT OR IGNORE INTO lead_work_owner(kind, ref_id, user_id, lead_id) SELECT 'activity_kept', x.id, ?, x.lead_id FROM activities x JOIN users u ON u.id = x.actor_id
       WHERE x.lead_id = ? AND u.role != 'admin' AND x.actor_id != ? AND x.actor_id IN (${insiders})`, lead.owner_id, lead.id, lead.owner_id);
  // The customer's other numbers are facts, not somebody's work, and the owner has them already.
  keepNumbers(lead.id, lead.owner_id);
  if (lead.presales_id && lead.presales_id !== lead.owner_id) tagWork('presales', memberOf(lead.id, lead.owner_id)!.id, lead.presales_id, lead.id);
  if (!stays) releaseCalls(lead.id, lead.owner_id);
}

const OPEN_VISIT = `status IN ('Scheduled','Confirmed','Checked In')`;
/** A person's visits still ahead or going on. */
const openVisits = (leadId: number, userId: number) => all<{ id: number }>(
  `SELECT x.id FROM site_visits x WHERE x.lead_id = ? AND x.${OPEN_VISIT} AND ${personOf('site_visits', 'x')} = ?`, leadId, userId,
).map((v) => v.id);

/** Gives a visit to someone else. Whoever had it keeps seeing it, and the credit for booking it. */
function handVisit(leadId: number, visitId: number, fromUserId: number | null, toUserId: number) {
  if (fromUserId != null && fromUserId !== toUserId) tagWork('visit_from', visitId, fromUserId, leadId);
  untagWork('visit_from', visitId, toUserId);
  run('UPDATE site_visits SET host_id = ? WHERE id = ?', toUserId, visitId);
  tagWork('visit', visitId, toUserId, leadId);
}

/**
 * The first share: a visit or follow-up that is still open must not end up with someone who is not working the lead, or nobody would
 * expect the customer. The owner who stays keeps every visit they could see; otherwise the main person gets what has nobody.
 */
function keepOpenWork(leadId: number, keeper: number, wasOwner: boolean) {
  const working = new Set(membersOf(leadId, 'active').map((m) => m.user_id));
  for (const v of all<{ id: number; who: number | null }>(`SELECT x.id, ${personOf('site_visits', 'x')} AS who FROM site_visits x WHERE x.lead_id = ? AND x.${OPEN_VISIT}`, leadId)) {
    if (v.who !== keeper && (wasOwner || v.who == null || !working.has(v.who))) handVisit(leadId, v.id, v.who, keeper);
  }
  for (const t of all<{ id: number; owner_id: number | null }>('SELECT id, owner_id FROM tasks WHERE lead_id = ? AND completed_at IS NULL', leadId)) {
    if (t.owner_id == null || !working.has(t.owner_id)) run('UPDATE tasks SET owner_id = ? WHERE id = ?', keeper, t.id);
  }
}

/** Someone stopped working the lead with a visit ahead. Only an admin may give it to a colleague, so they are told. */
function warnVisits(leadId: number, userId: number, why: string) {
  const n = openVisits(leadId, userId).length;
  if (n) tellAdmins(leadId, 'Site visit needs a person', `${rawLead(leadId).name}: ${nameOf(userId)} ${why} with ${n === 1 ? 'a site visit' : `${n} site visits`} ahead. Choose who takes ${n === 1 ? 'it' : 'them'}.`);
}

/** An admin gives someone's open visits and follow-ups to another person who is working the lead. */
export function giveOpenWork(actor: Actor, leadId: number, fromUserId: number, toUserId: number) {
  if (memberOf(leadId, toUserId)?.status !== 'active' || fromUserId === toUserId) throw new HttpError(409, 'Choose someone who is working this lead now.');
  tx(() => {
    const visits = openVisits(leadId, fromUserId);
    for (const id of visits) handVisit(leadId, id, fromUserId, toUserId);
    const tasks = run('UPDATE tasks SET owner_id = ? WHERE lead_id = ? AND owner_id = ? AND completed_at IS NULL', toUserId, leadId, fromUserId).changes;
    if (!visits.length && !tasks) throw new HttpError(409, 'They have no open visits or follow-ups on this lead.');
    adminRow(leadId, `Gave ${nameOf(fromUserId)}'s open work to ${nameOf(toUserId)}`, `${visits.length} site visits, ${tasks} follow-ups`, actor.user.id);
  });
  audit(auditBy(actor), 'lead.people_work', 'lead', leadId, `user ${fromUserId} to ${toUserId}`);
  broadcast('leads');
  broadcast('visits');
}

/** A call still waiting for its result would hold the calling page on a lead this person can no longer open. */
const releaseCalls = (leadId: number, userId: number) => run('UPDATE calls SET pending = 0 WHERE lead_id = ? AND user_id = ? AND pending = 1', leadId, userId);

/** Puts someone on a lead: a new part, or their old one opened again with their old work. True when they were not on it before. */
function putOnLead(lead: any, person: PersonInput, via: Member['added_via'], byId: number | null, notes: string) {
  const before = memberOf(lead.id, person.user_id);
  if (before && before.status !== 'removed') return false;
  if (before) {
    setPart(lead.id, person.user_id, {
      ...freshStart(), added_via: via, added_by: byId,
      ...(person.project_id !== undefined ? { project_id: person.project_id } : {}),
    });
    // A part of their own from now on, whoever they once got the lead from.
    untagWork('part_from', before.id);
  } else {
    const project = person.project_id !== undefined ? person.project_id : defaultProject(person.user_id, lead.project_id);
    keepLines(lead.id, person.user_id);
    insertPart(lead.id, person.user_id, { ...customerFacts(lead), project_id: project, notes, added_via: via, added_by: byId });
  }
  firstRows(lead.id, person.user_id, 'Reassigned', via === 'admin' ? byId : null);
  return true;
}

// ---------- The main person and the chat ----------
/**
 * Another main person. The WhatsApp chat goes with it, but not what was written while someone else had it: see endChat.
 * `keepChat`: the lead itself was passed on by that person, so the chat comes along, as on any other lead.
 */
function setMain(leadId: number, userId: number, keepChat = false) {
  const before = rawLead(leadId).owner_id as number | null;
  if (before === userId) return;
  run('UPDATE leads SET owner_id = ?, updated_at = ? WHERE id = ?', userId, nowIso(), leadId);
  if (!keepChat) endChat(leadId, before, userId);
}

/**
 * Keeps the chat so far from the next main person, from the first message that could tell them who worked the customer: written by a
 * colleague, on a colleague's number, a template (it carries the sender's name and project), or naming someone on the lead. What the
 * customer or the office wrote before that stays readable. The admins always read all of it.
 * A name is matched by each of its words. Names written in other letters (Hindi, Marathi) cannot be matched at all, so once the
 * person who had the chat has called or noted anything on the lead, the next person's chat starts after the change.
 * `leadId` is where the messages are, `tagLead` the lead they will be on (a merge moves them).
 */
function endChat(leadId: number, before: number | null, now: number, tagLead = leadId) {
  const rows = all<{ id: number; body: string; direction: string; template_id: number | null; actor_id: number | null; role: string | null; whose: number | null; number_user: number | null }>(
    `SELECT m.id, m.body, m.direction, m.template_id, m.actor_id, u.role, n.user_id AS number_user,
       (SELECT o.user_id FROM lead_work_owner o WHERE o.kind = 'message' AND o.ref_id = m.id) AS whose
     FROM wa_messages m LEFT JOIN users u ON u.id = m.actor_id LEFT JOIN wa_numbers n ON n.id = m.number_id
     WHERE m.lead_id = ? AND NOT EXISTS (SELECT 1 FROM lead_work_owner o WHERE o.kind = 'chat' AND o.ref_id = m.id) ORDER BY m.id`, leadId,
  ).filter((m) => m.whose == null || m.whose === before);
  const colleagues = [...new Set([before, ...membersOf(leadId).map((m) => m.user_id), ...membersOf(tagLead).map((m) => m.user_id)])].filter((id): id is number => id != null && id !== now);
  const names = [...new Set(colleagues.flatMap((id) => nameOf(id).trim().split(/[\s.,]+/)).filter((n) => [...n].length >= 2))].map((n) => n.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  const named = names.length ? new RegExp(`(?<!\\p{L})(${names.join('|')})(?!\\p{L})`, 'iu') : null;
  const worked = before != null && before !== now && Boolean(get(
    `SELECT 1 AS x WHERE EXISTS (SELECT 1 FROM activities a WHERE a.lead_id IN (?, ?) AND a.actor_id = ? AND a.type IN ('call','note') AND a.hidden_at IS NULL)
       OR EXISTS (SELECT 1 FROM calls c WHERE c.lead_id IN (?, ?) AND c.user_id = ?)
       OR EXISTS (SELECT 1 FROM phone_calls p WHERE p.lead_id IN (?, ?) AND p.user_id = ? AND p.deleted_at IS NULL)
       OR EXISTS (SELECT 1 FROM site_visits v WHERE v.lead_id IN (?, ?) AND ? IN (v.created_by, v.host_id))
       OR EXISTS (SELECT 1 FROM activities a WHERE a.lead_id IN (?, ?) AND a.actor_id = ? AND a.type IN ('stage','task','visit') AND a.hidden_at IS NULL)`,
    leadId, tagLead, before, leadId, tagLead, before, leadId, tagLead, before, leadId, tagLead, before, leadId, tagLead, before,
  ));
  const from = worked ? (rows.length ? 0 : -1) : rows.findIndex((m) => (m.whose != null && m.whose !== now) || (m.number_user != null && m.number_user !== now)
    || (m.actor_id != null && m.actor_id !== now && m.role !== 'admin') || (m.direction === 'out' && m.actor_id == null && m.template_id != null) || Boolean(named?.test(m.body)));
  const holder = before ?? rows.find((m) => m.actor_id != null && m.actor_id !== now)?.actor_id;
  if (from < 0 || holder == null) return;
  for (const m of rows.slice(from)) tagWork('chat', m.id, holder, tagLead);
  tagWork('chat_end', rows.at(-1)!.id, holder, tagLead);
  const lead = rawLead(leadId);
  if (!lead.unread_count) return;
  // The new main person cannot see that the customer is waiting for an answer, so the office must.
  run('UPDATE leads SET unread_count = 0 WHERE id = ?', leadId);
  tellAdmins(tagLead, 'WhatsApp waits for an answer', `${lead.name}: the customer wrote before ${nameOf(now)} became the main person, who cannot see those messages. Please answer.`);
}

let turn = 0;
/** Many people can be given leads in one second, so a counter keeps the turns in order. */
const givenLead = (userId: number) => run('UPDATE users SET last_assigned_at = ? WHERE id = ?', `${nowIso()}.${String((turn = (turn + 1) % 1000)).padStart(3, '0')}`, userId);

function tellNewLead(lead: any, userId: number, viaRule = false) {
  alertUser(userId, 'new_lead', 'New lead assigned', `${lead.name} · ${lead.source}`, `/leads/${lead.id}`,
    viaRule ? { template: 'staff_new_lead', vars: { lead: lead.name, source: lead.source } } : undefined);
}

// ---------- Sharing ----------
export interface ShareInput { lead_ids: number[]; to: 'selected' | 'on_duty'; people?: PersonInput[]; main_user_id?: number | null }
export interface ShareResult { shared: number[]; people: number[]; skipped: { lead_id: number; name: string; reason: string }[] }

const activeUser = (userId: number) => get<{ id: number; name: string; role: string }>(`SELECT id, name, role FROM users WHERE id = ? AND status = 'active'`, userId);
const mayShare = (role: string) => (SHARED_LEAD_ROLES as readonly string[]).includes(role);
const tooMany = (max: number) => `At most ${max} people can work one lead.`;

/** Telecallers working now (every active telecaller when duty is not used), the longest wait first. */
export function peopleOnDuty(): number[] {
  const callers = all<{ id: number }>(`SELECT id FROM users WHERE role = 'telecaller' AND status = 'active' ORDER BY COALESCE(last_assigned_at, ''), id`).map((u) => u.id);
  return featureOn('duty') ? callers.filter((id) => dutyStateOf(id) === 'on') : callers;
}

/** Checks a list of people and returns it once each. `alsoAllowed`: people who may be on the lead whatever their role is. */
function checkPeople(people: PersonInput[], alsoAllowed: number[] = []): PersonInput[] {
  const once = [...new Map(people.map((p) => [p.user_id, p])).values()];
  for (const p of once) {
    const user = activeUser(p.user_id);
    if (!user) throw new HttpError(400, 'That user is not active.');
    if (!mayShare(user.role) && !alsoAllowed.includes(user.id)) throw new HttpError(400, `${user.name} is not a telecaller or closing manager.`);
    if (p.project_id != null && !get('SELECT 1 AS x FROM projects WHERE id = ?', p.project_id)) throw new HttpError(400, 'That project was not found.');
  }
  return once;
}

/** Why this lead cannot be given to more people, or ''. */
function shareRefusal(lead: any): string {
  if (!lead || lead.deleted_at || lead.merged_into) return 'This lead was not found.';
  if (activeBooking(lead.id) || lead.stage === 'Booked') return 'This lead is booked.';
  if (lead.do_not_contact) return isShared(lead.id) ? 'This lead is stopped.' : 'This lead is marked do not contact.';
  return '';
}

const people = (n: number) => `${n} ${n === 1 ? 'person' : 'people'}`;
/** A row only admins can read: it has no owner row, and its actor is an admin or nobody (a manager would read their own row). */
const adminRow = (leadId: number, title: string, body: string, actorId: number | null) =>
  logActivity(leadId, 'assign', title, body, actorId != null && get<{ role: string }>('SELECT role FROM users WHERE id = ?', actorId)?.role === 'admin' ? actorId : null);

/** The first share of a lead, inside a transaction. Returns who is new on it. */
function firstShare(lead: any, chosen: PersonInput[], main: number | null | undefined, via: 'admin' | 'rule', byId: number | null, notes: string) {
  const ids = chosen.map((p) => p.user_id);
  if (lead.owner_id) {
    const stays = ids.includes(lead.owner_id);
    insertOwnerPart(lead, 'owner', stays, byId, ids);
    const own = chosen.find((p) => p.user_id === lead.owner_id);
    if (own?.project_id !== undefined) setPart(lead.id, lead.owner_id, { project_id: own.project_id });
  }
  const added = chosen.filter((p) => putOnLead(lead, p, via, byId, notes)).map((p) => p.user_id);
  const owner = main && ids.includes(main) ? main : lead.owner_id && ids.includes(lead.owner_id) ? lead.owner_id : ids[0];
  setMain(lead.id, owner);
  const stayed = lead.owner_id && ids.includes(lead.owner_id) ? lead.owner_id as number : null;
  keepOpenWork(lead.id, stayed ?? owner, stayed != null);
  syncSharedLead(lead.id);
  for (const userId of added) { givenLead(userId); scorePart(lead.id, userId, { quiet: true }); }
  adminRow(lead.id, `Shared with ${people(ids.length)}`, ids.map(nameOf).join(', '), byId);
  return added;
}

/** Gives one or many leads to several people (POST /leads/share). One transaction for each lead, so one bad lead does not undo the rest. */
export function shareLeads(actor: Actor, input: ShareInput): ShareResult {
  const { max_people: max } = sharedRules();
  const leadIds = [...new Set(input.lead_ids)];
  let chosen: PersonInput[];
  if (input.to === 'on_duty') {
    chosen = peopleOnDuty().slice(0, max).map((user_id) => ({ user_id }));
    if (!chosen.length) throw new HttpError(409, 'No caller is on duty now.');
  } else {
    // The owner of a lead may stay on it whatever their role is; everyone else must be a telecaller or closing manager.
    const owners = leadIds.map((id) => rawLead(id)?.owner_id).filter((id): id is number => Boolean(id));
    chosen = checkPeople(input.people ?? [], owners);
    if (!chosen.length) throw new HttpError(400, 'Choose at least one person.');
    if (chosen.length > max) throw new HttpError(409, tooMany(max));
  }
  const main = input.main_user_id ?? null;
  if (main != null && !chosen.some((p) => p.user_id === main)) throw new HttpError(400, 'The main person must be one of the people chosen.');

  const out: ShareResult = { shared: [], people: chosen.map((p) => p.user_id), skipped: [] };
  const counts = new Map<number, number>();
  for (const leadId of leadIds) {
    const lead = rawLead(leadId);
    const skip = (reason: string) => out.skipped.push({ lead_id: leadId, name: lead?.name ?? '', reason });
    const refusal = shareRefusal(lead);
    if (refusal) { skip(refusal); continue; }
    const mine = chosen.filter((p) => p.user_id === lead.owner_id || mayShare(activeUser(p.user_id)?.role ?? ''));
    if (!isShared(leadId) && mine.length < 2) { skip('Choose at least two people, or use Assign for one.'); continue; }
    try {
      const added = tx(() => {
        if (!isShared(leadId)) return firstShare(lead, mine, main, 'admin', actor.user.id, enquiryText(lead));
        return joinLead(actor, lead, mine, main);
      });
      out.shared.push(leadId);
      audit(auditBy(actor), 'lead.share', 'lead', leadId, `people ${out.people.join(',')}${main ? `; main ${main}` : ''}`);
      for (const userId of added) {
        counts.set(userId, (counts.get(userId) ?? 0) + 1);
        if (leadIds.length === 1) tellNewLead(lead, userId);
      }
    } catch (e) {
      if (!(e instanceof HttpError)) throw e;
      skip(e.message);
    }
  }
  if (leadIds.length > 1) {
    for (const [userId, n] of counts) alertUser(userId, 'new_lead', `${n} ${n === 1 ? 'lead' : 'leads'} assigned to you`, `Assigned by ${actor.user.name}`, '/leads');
  }
  broadcast('leads');
  return out;
}

/** Adds the missing people to a lead that is already shared, inside a transaction. Returns who is new on it. */
function joinLead(actor: Actor, lead: any, chosen: PersonInput[], main: number | null) {
  const missing = chosen.filter((p) => { const m = memberOf(lead.id, p.user_id); return !m || m.status === 'removed'; });
  const { max_people: max } = sharedRules();
  if (missing.length && membersOf(lead.id, 'active').length + missing.length > max) throw new HttpError(409, tooMany(max));
  for (const p of missing) putOnLead(lead, p, 'admin', actor.user.id, '');
  const added = missing.map((p) => p.user_id);
  if (main) makeMain(lead.id, main);
  syncSharedLead(lead.id);
  for (const userId of added) { givenLead(userId); scorePart(lead.id, userId, { quiet: true }); }
  if (added.length) adminRow(lead.id, `Added ${people(added.length)}`, added.map(nameOf).join(', '), actor.user.id);
  return added;
}

/** Adds people to a lead. On a lead with one owner this is its first share, and the owner stays on it. */
export function addPeople(actor: Actor, leadId: number, list: PersonInput[], opts: { quiet?: boolean } = {}): Member[] {
  const lead = rawLead(leadId);
  const refusal = shareRefusal(lead);
  if (refusal === 'This lead is stopped.') throw new HttpError(409, 'This lead is stopped. Undo Stop everyone first.');
  if (refusal) throw new HttpError(refusal === 'This lead was not found.' ? 404 : 409, refusal === 'This lead was not found.' ? 'Lead not found.' : refusal);
  const chosen = checkPeople(list, lead.owner_id ? [lead.owner_id] : []);
  if (!chosen.length) throw new HttpError(400, 'Choose at least one person.');
  const added = tx(() => {
    if (isShared(leadId)) return joinLead(actor, lead, chosen, null);
    const owner = lead.owner_id && !chosen.some((p) => p.user_id === lead.owner_id) && activeUser(lead.owner_id) ? [{ user_id: lead.owner_id as number }] : [];
    const everyone = [...owner, ...chosen];
    if (everyone.length < 2) throw new HttpError(409, 'Choose at least two people, or use Assign for one.');
    if (everyone.length > sharedRules().max_people) throw new HttpError(409, tooMany(sharedRules().max_people));
    return firstShare(lead, everyone, null, 'admin', actor.user.id, enquiryText(lead));
  });
  audit(auditBy(actor), 'lead.people_add', 'lead', leadId, `people ${chosen.map((p) => p.user_id).join(',')}`);
  if (!opts.quiet) for (const userId of added) tellNewLead(lead, userId);
  broadcast('leads');
  return chosen.map((p) => memberOf(leadId, p.user_id)!);
}

function makeMain(leadId: number, userId: number) {
  const m = memberOf(leadId, userId);
  if (!m || m.status !== 'active') throw new HttpError(409, 'Choose someone who is working this lead now.');
  setMain(leadId, userId);
}

export interface PersonChange { project_id?: number | null; main?: boolean; status?: 'active' | 'closed' }

/** An admin changes one person's project, makes them the main person, or closes or opens their part. */
export function changePerson(actor: Actor, leadId: number, userId: number, change: PersonChange): Member {
  const m = memberOf(leadId, userId);
  if (!m || m.status === 'removed') throw new HttpError(404, 'That person is not on this lead.');
  if (change.project_id != null && !get('SELECT 1 AS x FROM projects WHERE id = ?', change.project_id)) throw new HttpError(400, 'That project was not found.');
  tx(() => {
    const name = nameOf(userId);
    if (change.status === 'closed' && m.status === 'active') {
      closePart(leadId, userId, 'admin', actor.user.id);
      adminRow(leadId, `Closed ${name}'s part`, '', actor.user.id);
    }
    if (change.status === 'active' && m.status === 'closed') {
      const lead = rawLead(leadId);
      if (lead.do_not_contact) throw new HttpError(409, 'This lead is stopped. Undo Stop everyone first.');
      if (activeBooking(leadId)) throw new HttpError(409, 'This lead is booked.');
      reopenPart(leadId, userId, actor.user.id);
      adminRow(leadId, `Opened ${name}'s part again`, '', actor.user.id);
    }
    if (change.project_id !== undefined && change.project_id !== m.project_id) {
      updatePart(leadId, userId, { project_id: change.project_id });
      scorePart(leadId, userId, { actorId: actor.user.id });
      adminRow(leadId, `Changed ${name}'s project`, change.project_id ? get<{ name: string }>('SELECT name FROM projects WHERE id = ?', change.project_id)!.name : 'No project', actor.user.id);
    }
    if (change.main && rawLead(leadId).owner_id !== userId) {
      makeMain(leadId, userId);
      syncSharedLead(leadId);
      adminRow(leadId, `Made ${name} the main person`, '', actor.user.id);
    }
  });
  audit(auditBy(actor), 'lead.people_change', 'lead', leadId, `user ${userId}: ${JSON.stringify(change)}`);
  broadcast('leads');
  broadcast('inbox');
  return memberOf(leadId, userId)!;
}

/** Takes someone off a lead. Their work stays for the admin. They are not told, as on a reassignment. */
export function removePerson(actor: Actor, leadId: number, userId: number, newMain?: number | null) {
  const m = memberOf(leadId, userId);
  if (!m || m.status === 'removed') throw new HttpError(404, 'That person is not on this lead.');
  tx(() => {
    const others = membersOf(leadId, 'active').filter((x) => x.user_id !== userId);
    if (!others.length) throw new HttpError(409, 'Keep at least one person on this lead.');
    setPart(leadId, userId, { status: 'removed', closed_reason: 'admin', closed_at: nowIso(), closed_by: actor.user.id });
    releaseCalls(leadId, userId);
    if (newMain != null) makeMain(leadId, newMain);
    else if (rawLead(leadId).owner_id === userId) makeMain(leadId, oldest(others)!.user_id);
    syncSharedLead(leadId);
    adminRow(leadId, `Removed ${nameOf(userId)} from this lead`, '', actor.user.id);
    warnVisits(leadId, userId, 'was taken off this lead');
  });
  audit(auditBy(actor), 'lead.people_remove', 'lead', leadId, `user ${userId}`);
  broadcast('leads');
}
const oldest = (list: Member[]): Member | undefined => [...list].sort((a, b) => a.added_at.localeCompare(b.added_at) || a.id - b.id)[0];

/**
 * A person who may delete leads deletes one they share: it goes from their own side, as any deleted lead does, and nobody else is
 * touched. The admins are told, because only they can delete the customer.
 */
export function deleteOwnSide(actor: Actor, leadId: number, userId: number) {
  const lead = rawLead(leadId);
  tx(() => {
    setPart(leadId, userId, { status: 'removed', closed_reason: 'deleted', closed_at: nowIso(), closed_by: actor.user.id });
    releaseCalls(leadId, userId);
    const left = membersOf(leadId, 'active');
    if (lead.owner_id === userId && left.length) setMain(leadId, oldest(left)!.user_id);
    syncSharedLead(leadId);
    const whose = actor.user.id === userId ? 'their part of this lead' : `${nameOf(userId)}'s part of this lead`;
    tellAdmins(leadId, 'Lead deleted by a caller', `${lead.name}: ${actor.user.name} deleted ${whose}. ${left.length ? 'Nobody else was stopped.' : 'Nobody is working it now.'}`);
    warnVisits(leadId, userId, 'left this lead');
  });
  audit(auditBy(actor), 'lead.delete', 'lead', leadId, `own side of user ${userId}`);
  broadcast('leads');
}

/**
 * Puts back what deleteOwnSide took away. Someone who deleted nothing here gets the same answer and changes nothing.
 * `typedIn`: they typed the number in again, which brings back any deleted lead, whoever deleted their side of it.
 */
export function restoreOwnSide(actor: { user: { id: number; name: string } }, leadId: number, typedIn = false) {
  const mine = membersOf(leadId).filter((m) => m.status === 'removed' && m.closed_reason === 'deleted' && (typedIn ? m.user_id : m.closed_by) === actor.user.id);
  const stopped = rawLead(leadId).do_not_contact ? 'stopped' as const : activeBooking(leadId) ? 'booked' as const : null;
  tx(() => {
    for (const m of mine) {
      setPart(leadId, m.user_id, stopped ? { status: 'closed', closed_reason: stopped } : { status: 'active', closed_reason: '', closed_at: null, closed_by: null });
      tellAdmins(leadId, 'Deleted lead put back', `${rawLead(leadId).name}: ${actor.user.name} put back the part they had deleted.`);
    }
    if (mine.length) syncSharedLead(leadId);
  });
}

/**
 * Moves one person's part to someone else (hand-off, a manager's reassign, absence). When the receiver is on the lead already,
 * nothing is copied and nobody but the admins hears of it: any alert would give a colleague away.
 * Only a part that is being worked can move. Otherwise a customer who booked, or asked not to be called, would get a new caller,
 * and one part could be handed on again and again. The number of people working the lead never goes up here.
 * Whoever passes the lead on keeps reading it only as its pre-sales, as on any other lead: the telecaller it came from, or whoever
 * handed it off when it had no pre-sales yet. Anyone in between is off the lead, and the pre-sales reads the new holder (see chainOf).
 * Returns true when the receiver is new on the lead. That is not for the person asking to know.
 */
export function movePart(actor: Actor, leadId: number, fromUserId: number, toUserId: number, via: 'admin' | 'handoff' | 'handover', note = '', opts: { quiet?: boolean } = {}): boolean {
  if (fromUserId === toUserId) return false;
  const from = memberOf(leadId, fromUserId);
  if (!from || from.status === 'removed') throw new HttpError(404, 'Lead not found.');
  const to = activeUser(toUserId);
  if (!to) throw new HttpError(400, 'That user is not active.');
  const before = memberOf(leadId, toUserId);
  // The lead goes back to whoever handed it to this person, or had it taken from them: their old part opens again, as on any other lead.
  const returns = Boolean(before && before.status === 'closed' && before.closed_reason === 'handed_over' && workOwnerOf('handed_to', before.id) === fromUserId);
  // Handed to someone who had a part of their own: what is on that part was never this person's, so they get their own details back.
  const apart = returns && workOwnerOf('handed_apart', before!.id) === fromUserId;
  // Marked do not contact by the holder: it still goes back, with the mark, as on any other lead. Nobody new gets such a customer.
  const carried = returns && from.status === 'closed' && (from.closed_reason === 'do_not_contact' || from.closed_reason === 'wrong_number');
  if (from.closed_reason === 'handed_over') throw new HttpError(403, 'This lead is not assigned to you.');
  if (!carried && (from.closed_reason === 'do_not_contact' || from.closed_reason === 'wrong_number')) throw new HttpError(422, 'This contact is marked do not contact.');
  if (!carried && from.status !== 'active') throw new HttpError(403, 'This lead is closed. Ask an admin.');
  const lead = rawLead(leadId);
  const actorId = actor.user.id;
  const now = nowIso();
  // A hand-off, or a manager taking the lead for someone who is not a telecaller: on any other lead its pre-sales keeps reading it. That
  // is this person when they are a telecaller, or handed it off themselves before; a hand-off also makes them the pre-sales when the
  // lead had none. Given to another telecaller, that one is the pre-sales and the first no longer has the lead.
  const presalesBefore = get<{ role: string }>('SELECT role FROM users WHERE id = ?', fromUserId)?.role === 'telecaller' ? fromUserId : workOwnerOf('presales', from.id);
  const keeps = !returns && to.role !== 'telecaller' && (presalesBefore === fromUserId ? via !== 'handover' : via === 'handoff' && presalesBefore == null);
  const already = Boolean(before && before.status !== 'removed') && !returns;
  tx(() => {
    // The person who hands over reads the same line in both cases. So does the receiver: one line, not one for each of them.
    const line = keeps || already ? logActivity(leadId, 'assign', `Assigned to ${to.name}`, note, actorId, keeps ? { for: fromUserId } : {}) : 0;
    const visits = openVisits(leadId, fromUserId);
    let given = line;
    if (!already) {
      const fields: PartFields = {
        ...customerFacts(apart ? before! : from), project_id: from.project_id, stage: from.stage, lost_reason: from.lost_reason, labels: apart ? before!.labels : from.labels,
        // The PAN and Aadhaar numbers are the lead's: they go with it, and come back with what the holder added. An empty one never
        // replaces a number: a part handed over before the numbers went along has none.
        ...kycNumbers(apart ? null : from, returns ? before! : null),
        temperature: from.temperature, temperature_set_by: from.temperature_set_by, temperature_set_at: from.temperature_set_at, hot_at: from.hot_at,
      };
      // What the others on the lead could read of this person stays readable to them, under the same name.
      if (!before) keepLines(leadId, toUserId);
      if (returns) {
        // Their own mark, made while someone else had the lead, or the holder's.
        const marked = carried ? from : before!.do_not_contact ? before! : null;
        setPart(leadId, toUserId, {
          ...fields, status: marked ? 'closed' : 'active', closed_reason: carried ? from.closed_reason : marked ? 'do_not_contact' : '', closed_at: marked ? marked.closed_at : null,
          closed_by: marked ? marked.closed_by : null, do_not_contact: marked ? 1 : 0, last_activity_at: now,
        });
        untagWork('handed_to', before!.id);
      } else if (before) setPart(leadId, toUserId, { ...fields, added_via: via, added_by: actorId, ...freshStart(), added_at: now });
      else insertPart(leadId, toUserId, { ...fields, added_via: via, added_by: actorId, added_at: now });
      given = firstRows(leadId, toUserId, note, keeps ? null : actorId) || line;
      if (keeps) tagWork('activity_seen', line, toUserId, leadId);
      // Someone who hands the lead over keeps their follow-ups, as on any other lead, and the receiver reads them on the lead (workSql:
      // the two are one chain). Nothing is copied, so each follow-up is there once, whoever finishes or moves it.
      if (returns) returnWork(leadId, from, before!);
      else if (!keeps) carryWork(leadId, fromUserId, toUserId);
      const received = memberOf(leadId, toUserId)!;
      tagWork('part_from', received.id, fromUserId, leadId);
      // Who reads as the pre-sales: the telecaller it came from, else whoever that was for them. As on any other lead.
      const presales = get<{ role: string }>('SELECT role FROM users WHERE id = ?', fromUserId)?.role === 'telecaller' ? fromUserId
        : workOwnerOf('presales', from.id) ?? (via === 'handoff' ? fromUserId : null);
      if (presales != null) tagWork('presales', received.id, presales, leadId); else untagWork('presales', received.id);
      showLines(leadId, fromUserId, toUserId, visits);
      if (!returns) for (const visitId of visits) handVisit(leadId, visitId, fromUserId, toUserId);
    } else if (visits.length) {
      tellAdmins(leadId, 'Site visit needs a person', `${lead.name}: ${nameOf(fromUserId)} handed over to ${to.name}, who was already on this lead. Choose who takes the visit.`);
    }
    setPart(leadId, fromUserId, {
      status: keeps ? 'closed' : 'removed', closed_reason: keeps ? 'handed_over' : 'admin', closed_at: now, closed_by: actorId,
    });
    if (keeps) tagWork('handed_to', from.id, toUserId, leadId);
    // Handed to someone with a part of their own: the two stay apart, whatever the clock says (two hand-overs in one second).
    if (keeps && already) tagWork('handed_apart', from.id, toUserId, leadId); else untagWork('handed_apart', from.id);
    releaseCalls(leadId, fromUserId);
    // Whoever handed the lead to this person before, or had it taken from them: on any other lead a new telecaller is the pre-sales
    // from now on and the first one no longer has the lead; with anyone else as the owner they stay its pre-sales and read the new owner.
    if (!already) {
      // Not someone who handed their lead to this person while they had a part of their own: nothing of that part moved, so nothing changes for them.
      for (const first of membersOf(leadId, 'on_lead').filter((m) => m.user_id !== toUserId && m.user_id !== fromUserId && m.closed_reason === 'handed_over' && workOwnerOf('handed_to', m.id) === fromUserId
        && workOwnerOf('handed_apart', m.id) !== fromUserId)) {
        if (to.role === 'telecaller') {
          setPart(leadId, first.user_id, { status: 'removed', closed_reason: 'admin', closed_at: now, closed_by: actorId });
          untagWork('handed_to', first.id);
          releaseCalls(leadId, first.user_id);
          // What they had on the lead was there for whoever had it, and still is for the new telecaller.
          carryWork(leadId, first.user_id, toUserId);
        } else {
          tagWork('handed_to', first.id, toUserId, leadId);
          // Who it went to is a line on their lead too, as on any other lead.
          if (given) tagWork('activity_seen', given, first.user_id, leadId);
        }
      }
    }
    // The receiver may have closed their own part before. Then nobody took the lead over, and only an admin can put that right.
    const working = membersOf(leadId, 'active');
    // Given back with a do-not-contact mark, the holder's or their own: the lead is theirs again all the same, as on any other lead.
    const taken = working.some((m) => m.user_id === toUserId) || carried || (returns && Boolean(before!.do_not_contact));
    if (lead.owner_id === fromUserId) setMain(leadId, taken ? toUserId : oldest(working)?.user_id ?? toUserId, taken && !already);
    if (!taken) {
      tellAdmins(leadId, working.length ? 'Hand-over was not taken' : 'Nobody is working this lead',
        `${lead.name}: ${nameOf(fromUserId)} handed over to ${to.name}, whose part is closed. Open that part again or add someone.`);
    }
    syncSharedLead(leadId);
    if (!already) {
      scorePart(leadId, toUserId, { quiet: true });
      if (!opts.quiet) alertUser(toUserId, 'new_lead', 'Lead assigned to you', lead.name, `/leads/${leadId}`);
    }
    audit(auditBy(actor), 'lead.people_move', 'lead', leadId, `user ${fromUserId} to ${toUserId}, ${via}${already ? ', was already on it' : ''}`);
  });
  broadcast('leads');
  return !already;
}

/**
 * A part moves on and its person is off the lead. What they had on it goes along, as on any other lead: their follow-ups, requests for
 * approval, files and past visits are the receiver's now (visits still ahead are handed over one by one, see handVisit). They stay the
 * one who asked, and who booked. Their notes, calls and results stay their own.
 * A booking goes along too, a cancelled one as well: its payments, handover and cancellation are on the lead of whoever has it.
 */
function carryWork(leadId: number, fromUserId: number, toUserId: number) {
  for (const b of all<{ id: number }>(`SELECT x.id FROM bookings x WHERE x.lead_id = ? AND ${personOf('bookings', 'x')} = ?`, leadId, fromUserId)) carryBooking(leadId, b.id, toUserId);
  for (const [kind, table] of [['approval', 'approvals'], ['document', 'documents']] as const) {
    for (const x of all<{ id: number }>(`SELECT x.id FROM ${table} x WHERE x.lead_id = ? AND ${personOf(table, 'x')} = ?`, leadId, fromUserId)) tagWork(kind, x.id, toUserId, leadId);
  }
  for (const v of all<{ id: number }>(`SELECT x.id FROM site_visits x WHERE x.lead_id = ? AND NOT x.${OPEN_VISIT} AND ${personOf('site_visits', 'x')} = ?`, leadId, fromUserId)) {
    tagWork('visit_from', v.id, fromUserId, leadId);
    tagWork('visit', v.id, toUserId, leadId);
  }
  run('UPDATE tasks SET owner_id = ? WHERE lead_id = ? AND owner_id = ?', toUserId, leadId, fromUserId);
  carryHolds(leadId, fromUserId, toUserId);
}

/** The numbers of the first, and what it lacks from the second. */
function kycNumbers(first: Member | null, second: Member | null) {
  const aadhaar = first?.kyc_aadhaar_last4 ? first : second;
  return { kyc_pan_enc: first?.kyc_pan_enc || second?.kyc_pan_enc || '', kyc_aadhaar_last4: aadhaar?.kyc_aadhaar_last4 ?? '', kyc_aadhaar_hash: aadhaar?.kyc_aadhaar_hash ?? '' };
}

/** The booking is on the lead of whoever has it now. The sale still counts for the person it counted for when it was approved. */
function carryBooking(leadId: number, bookingId: number, toUserId: number) {
  const credited = workOwnerOf('booking_credit', bookingId) ?? workOwnerOf('booking', bookingId);
  if (credited != null) tagWork('booking_credit', bookingId, credited, leadId);
  tagWork('booking', bookingId, toUserId, leadId);
}

/** A flat held for the customer by, or for, someone who no longer has the lead is held for whoever has it now. The hold itself stays as it is. */
function carryHolds(leadId: number, fromUserId: number, toUserId: number) {
  for (const u of all<{ id: number }>(`SELECT x.id FROM units x WHERE x.lead_id = ? AND x.status = 'Hold' AND ${personOf('units', 'x')} = ?`, leadId, fromUserId)) tagWork('unit', u.id, toUserId, leadId);
}

/**
 * A part goes back to who had it before (`to`, their old part as it was). What was done on the lead since they handed it over comes
 * along, as on any other lead, by everyone who had it in between: the last holder, whoever that one got it from, and so on back to the
 * returning person. They read those people's lines under their names, and the requests for approval, files, visits and follow-ups are
 * theirs now. Nothing from before a holder had the lead: that may be a part of the holder's own.
 */
function returnWork(leadId: number, from: Member, to: Member) {
  const at = to.closed_at ?? from.added_at;
  const holders: Member[] = [];
  for (let h: Member | undefined = from; h && h.user_id !== to.user_id && !holders.some((x) => x.id === h!.id); h = memberOf(leadId, workOwnerOf('part_from', h.id))) {
    holders.push(h);
    // A part they had before the hand-over did not come through it, so nobody further back belongs to this chain.
    if (h.added_at < at) break;
  }
  const theirs = (table: 'activities' | 'approvals' | 'documents' | 'site_visits' | 'bookings') => `x.lead_id = ? AND ${personOf(table, 'x')} = ?`;
  const cameFrom = `EXISTS (SELECT 1 FROM lead_work_owner w WHERE w.kind = 'visit_from' AND w.ref_id = x.id AND w.user_id = ?)`;
  const chain = ints([to.user_id, ...holders.map((h) => h.user_id)]);
  for (const holder of holders) {
    // A part the holder had all along is counted from after the moment of the hand-over, never from the same second.
    const since = `${holder.added_at < at ? '>' : '>='} ?`;
    run(`INSERT OR IGNORE INTO lead_work_owner(kind, ref_id, user_id, lead_id) SELECT 'activity_seen', x.id, ?, x.lead_id FROM activities x
         WHERE ${theirs('activities')} AND x.created_at ${since}`, to.user_id, leadId, holder.user_id, at);
    for (const [kind, table] of [['approval', 'approvals'], ['document', 'documents']] as const) {
      for (const x of all<{ id: number }>(`SELECT x.id FROM ${table} x WHERE ${theirs(table)} AND x.created_at ${since}`, leadId, holder.user_id, at)) tagWork(kind, x.id, to.user_id, leadId);
    }
    // Visits: one that came from the returning person is theirs again as if it had never left, so it counts as booked by them. One a
    // holder booked is on their lead now, and that holder stays the one who booked it (see visitCredit for a telecaller's target).
    for (const v of all<{ id: number; open: number; came: number }>(`SELECT x.id, x.${OPEN_VISIT} AS open, ${cameFrom} AS came FROM site_visits x
         WHERE ${theirs('site_visits')} AND (${cameFrom} OR x.created_at ${since})`, to.user_id, leadId, holder.user_id, to.user_id, at)) {
      if (v.came) run(`DELETE FROM lead_work_owner WHERE kind = 'visit_from' AND ref_id = ? AND user_id IN (${chain})`, v.id); else tagWork('visit_from', v.id, holder.user_id, leadId);
      if (v.open) run('UPDATE site_visits SET host_id = ? WHERE id = ?', to.user_id, v.id);
      tagWork('visit', v.id, to.user_id, leadId);
    }
    // A booking made while the lead was away comes back with it: the returning person reads it, its payments and its cancellation.
    for (const b of all<{ id: number }>(`SELECT x.id FROM bookings x WHERE ${theirs('bookings')} AND x.created_at ${since}`, leadId, holder.user_id, at)) carryBooking(leadId, b.id, to.user_id);
    // Follow-ups set while the lead was away are the returning person's now. Their own never left them.
    run(`UPDATE tasks SET owner_id = ? WHERE lead_id = ? AND owner_id = ? AND created_at ${since}`, to.user_id, leadId, holder.user_id, at);
    // A flat a holder has on hold for the customer is held for the returning person now: they, and whoever approves, can book it.
    carryHolds(leadId, holder.user_id, to.user_id);
  }
}

/**
 * Someone who wrote on the lead before gets a part of their own now. Whatever the people on the lead could read of them stays readable
 * to those people, with the name it had: a line that vanished, or turned into 'Office', would tell them that this person works the
 * customer too. Only what is written from now on is the new person's own. Call it before the part is made.
 */
function keepLines(leadId: number, userId: number) {
  for (const m of membersOf(leadId, 'on_lead')) {
    const reader = m.user_id === userId ? null : userById(m.user_id);
    if (!reader || reader.role === 'admin') continue;
    run(`INSERT OR IGNORE INTO lead_work_owner(kind, ref_id, user_id, lead_id) SELECT 'activity_kept', a.id, ?, a.lead_id FROM activities a
         WHERE a.lead_id = ? AND a.actor_id = ? AND ${workSql({ ...reader, data_scope: 'own' }, 'activities', 'a')}`, m.user_id, leadId, userId);
  }
}

/**
 * The receiver of a part reads the lines about what they got: its stage, its open visits and its open follow-ups. A visit with no line
 * that it was planned would mark the lead as shared. Notes, calls and results stay the other person's own.
 */
function showLines(leadId: number, fromUserId: number, toUserId: number, visits: number[]) {
  const times = visits.map((id) => formatIst(get<{ scheduled_at: string }>('SELECT scheduled_at FROM site_visits WHERE id = ?', id)!.scheduled_at));
  const tasks = all<{ type: string; notes: string; due_at: string }>('SELECT type, notes, due_at FROM tasks WHERE lead_id = ? AND owner_id IN (?, ?) AND completed_at IS NULL', leadId, fromUserId, toUserId);
  const lines = all<{ id: number; type: string; title: string; body: string }>(
    `SELECT a.id, a.type, a.title, a.body FROM activities a WHERE a.lead_id = ? AND a.hidden_at IS NULL AND a.type IN ('stage','visit','task')
       AND (${personOf('activities', 'a')} = ? OR EXISTS (SELECT 1 FROM lead_work_owner s WHERE s.kind = 'activity_seen' AND s.ref_id = a.id AND s.user_id = ?))`, leadId, fromUserId, fromUserId,
  );
  const planned = (l: { type: string; title: string; body: string }) => (l.type === 'visit'
    // Only the line itself: a reason typed for a new time, or the feedback of an earlier visit, is somebody's own words.
    ? /^(Site visit scheduled|Revisit scheduled|Customer confirmed the site visit|Site visit rescheduled)$/.test(l.title) && times.some((t) => l.body === t || l.body.endsWith(`→ ${t}`))
    : tasks.some((t) => l.title.startsWith(`Follow-up set: ${t.type}`) && [t.notes, formatIst(t.due_at)].includes(l.body)));
  for (const l of lines) if (l.type === 'stage' || planned(l)) tagWork('activity_seen', l.id, toUserId, leadId);
  // A flat on hold for the customer is read by the receiver (workSql), so the line that it was held is too: the newest one for each.
  const holds = get<{ n: number }>(`SELECT COUNT(*) AS n FROM units x WHERE x.lead_id = ? AND x.status = 'Hold' AND ${personOf('units', 'x')} = ?`, leadId, fromUserId)!.n;
  for (const l of all<{ id: number }>(`SELECT a.id FROM activities a WHERE a.lead_id = ? AND a.hidden_at IS NULL AND a.type = 'inventory' AND a.title LIKE 'Unit held for %'
      AND ${personOf('activities', 'a')} = ? ORDER BY a.id DESC LIMIT ?`, leadId, fromUserId, holds)) tagWork('activity_seen', l.id, toUserId, leadId);
}

/**
 * Someone who handed their lead over, and may reassign leads, gives it to a third person. On any other lead that simply works. Here the
 * part goes on when it came from them; when the receiver had a part of their own all along, only the admins can say who takes it.
 */
export function passOnAgain(actor: Actor, leadId: number, userId: number, toUserId: number, opts: { quiet?: boolean } = {}): boolean {
  const from = memberOf(leadId, userId)!;
  const to = activeUser(toUserId);
  if (!to) throw new HttpError(400, 'That user is not active.');
  const holder = memberOf(leadId, workOwnerOf('handed_to', from.id));
  // Theirs to move when it reached the holder through their hand-over, however many people had it in between. A holder who marked the
  // customer do not contact can only give the lead back, with the mark: movePart refuses anyone else in the words of any other lead.
  const theirs = holder != null && holderFor(leadId, userId)?.user_id === holder.user_id;
  return tx(() => {
    if (theirs) {
      // To themself: the lead comes back and their own part opens again.
      const added = movePart(actor, leadId, holder.user_id, toUserId, 'admin', 'Reassigned', opts);
      // Given to another telecaller, that one is the pre-sales now and this person no longer has the lead: nothing left to point at.
      if (toUserId !== userId && memberOf(leadId, userId)?.status === 'closed') tagWork('handed_to', from.id, toUserId, leadId);
      return added;
    }
    if (toUserId === userId) setPart(leadId, userId, { status: 'active', closed_reason: '', closed_at: null, closed_by: null });
    else { tagWork('handed_to', from.id, toUserId, leadId); tagWork('handed_apart', from.id, toUserId, leadId); }
    logActivity(leadId, 'assign', `Assigned to ${to.name}`, 'Reassigned', actor.user.id, { for: userId });
    syncSharedLead(leadId);
    const lead = rawLead(leadId);
    tellAdmins(leadId, 'Shared lead needs a person', toUserId === userId ? `${lead.name}: ${nameOf(userId)} took back the lead they had handed to ${nameOf(holder?.user_id)}. Choose who works it.`
      : `${lead.name}: ${nameOf(userId)} wants ${to.name} to take it over from ${nameOf(holder?.user_id)}, who has a part of their own. Nothing was moved.`);
    return false;
  });
}

// ---------- Closing and opening a part ----------
/**
 * Closes one person's part. Nobody else on the lead is stopped or told. The person keeps the lead with "Do not contact" showing.
 * Their own two reasons (do not contact, wrong number) are reported to the admins; an office closing is told to the person.
 */
export function closePart(leadId: number, userId: number, reason: ClosedReason, byUserId: number | null) {
  const m = memberOf(leadId, userId);
  const own = reason === 'do_not_contact' || reason === 'wrong_number';
  // Someone who handed the lead over can still open it, so their mark is kept, on a part that stays handed over.
  const passedOn = own && m?.status === 'closed' && m.closed_reason === 'handed_over' && !m.do_not_contact;
  if (!m || (m.status !== 'active' && !passedOn)) return;
  const lead = rawLead(leadId);
  tx(() => {
    setPart(leadId, userId, passedOn ? { do_not_contact: 1 }
      : { status: 'closed', closed_reason: reason, closed_at: nowIso(), closed_by: byUserId, ...(own ? { do_not_contact: 1 } : {}) });
    syncSharedLead(leadId);
    const by = byUserId == null ? undefined : get<{ role: string }>('SELECT role FROM users WHERE id = ?', byUserId)?.role;
    if (own && by !== 'admin') {
      const who = byUserId != null && byUserId !== userId ? `${nameOf(byUserId)}, for ${nameOf(userId)},` : nameOf(userId);
      const main = lead.owner_id === userId ? ' Choose a new main person.' : '';
      if (reason === 'do_not_contact') tellAdmins(leadId, 'Do not contact marked', `${lead.name}: ${who} marked ${byUserId == null || byUserId === userId ? 'their' : 'that'} part do not contact. Nobody else was stopped.${main}`);
      else tellAdmins(leadId, 'Wrong number marked', `${lead.name}: ${who} says the number is wrong. Nobody else was stopped.${main}`);
    }
    if (reason === 'booked' || reason === 'admin' || reason === 'stopped') tellClosed(lead, userId);
    if (reason !== 'stopped' && !passedOn) warnVisits(leadId, userId, 'stopped working this lead');
  });
}

/** Opens a closed part again, with everything it had. */
export function reopenPart(leadId: number, userId: number, byUserId: number) {
  const m = memberOf(leadId, userId);
  if (!m || m.status !== 'closed') return;
  tx(() => {
    setPart(leadId, userId, { status: 'active', closed_reason: '', closed_at: null, closed_by: null, do_not_contact: 0 });
    syncSharedLead(leadId);
    if (get<{ role: string }>('SELECT role FROM users WHERE id = ?', byUserId)?.role !== 'admin') {
      tellAdmins(leadId, 'Do not contact removed', `${rawLead(leadId).name}: ${nameOf(byUserId)} opened ${byUserId === userId ? 'their' : `${nameOf(userId)}'s`} part again.`);
    }
  });
}

/**
 * A person removes a do-not-contact mark, or their manager does it for them. Only a mark of their own kind can be removed:
 * never an admin's stop, a booking or a hand-off.
 */
export function removeOwnMark(leadId: number, userId: number, byUserId: number) {
  const m = memberOf(leadId, userId);
  if (m?.closed_reason === 'handed_over' && m.do_not_contact && !rawLead(leadId).do_not_contact) {
    updatePart(leadId, userId, { do_not_contact: 0 });
    return;
  }
  const theirs = m?.status === 'closed' && (m.closed_reason === 'do_not_contact' || m.closed_reason === 'wrong_number');
  if (!theirs || rawLead(leadId).do_not_contact || activeBooking(leadId)) throw new HttpError(403, 'This lead is closed. Ask an admin.');
  reopenPart(leadId, userId, byUserId);
}

/** The customer-wide stop. Undo opens the parts this stop closed, and no others. Only an admin's route may call it. */
export function stopEveryone(actor: Actor, leadId: number, on: boolean, reason = '') {
  const lead = rawLead(leadId);
  if (!lead || lead.deleted_at) throw new HttpError(404, 'Lead not found.');
  if (Boolean(lead.do_not_contact) === on) return;
  tx(() => {
    run('UPDATE leads SET do_not_contact = ?, updated_at = ? WHERE id = ?', on ? 1 : 0, nowIso(), leadId);
    const booked = activeBooking(leadId);
    if (on) for (const m of membersOf(leadId, 'active')) closePart(leadId, m.user_id, 'stopped', actor.user.id);
    else {
      for (const m of membersOf(leadId, 'on_lead').filter((x) => x.status === 'closed' && x.closed_reason === 'stopped')) {
        // Booked in the meantime: only the booked person's part opens, the others are closed by the booking now.
        if (booked && m.stage !== 'Booked') setPart(leadId, m.user_id, { closed_reason: 'booked' });
        else reopenPart(leadId, m.user_id, actor.user.id);
      }
    }
    syncSharedLead(leadId);
    logActivity(leadId, 'compliance', isShared(leadId) ? (on ? 'Everyone stopped' : 'Stop for everyone removed') : on ? 'Marked do not contact' : 'Do not contact removed', reason, actor.user.id);
  });
  audit(auditBy(actor), 'lead.stop', 'lead', leadId, `${on ? 'on' : 'off'}${reason ? `: ${reason}` : ''}`);
  broadcast('leads');
}

// ---------- Bookings ----------
/** Requests still waiting from people whose part a booking closed are turned down, in words that name nothing. */
function turnDownOthers(lead: any, approvalId: number, sold: number[], byUserId: number | null) {
  // The pre-sales of the lead that was sold is on the same deal: their requests stay, as on any other lead.
  const same = [...sold, ...sold.map((who) => otherEnd(lead.id, who)?.user_id)];
  const waiting = all<{ id: number; requested_by: number; who: number }>(
    `SELECT a.id, a.requested_by, ${personOf('approvals', 'a')} AS who FROM approvals a WHERE a.lead_id = ? AND a.status = 'pending' AND a.id != ?`, lead.id, approvalId,
  ).filter((a) => !same.includes(a.who));
  for (const a of waiting) {
    run(`UPDATE approvals SET status = 'rejected', reviewed_by = ?, reviewed_at = ?, note = ? WHERE id = ?`, byUserId, nowIso(), CLOSED_NOTE, a.id);
    notify(a.requested_by, 'Booking request closed', `${lead.name}: this lead is closed.`, `/leads/${lead.id}`);
  }
}

/**
 * After an approved or direct booking: call it inside the booking's transaction, once the bookings row is there.
 * The credited person's part is Booked and they become the main person; every other active part closes.
 * A booking for someone who handed the lead over is booked for whoever has it now, as on any other lead (see bookingPerson). The part
 * of the pre-sales reads Booked with it (setPart) and stays as it is: the same deal going on, not a colleague's.
 */
export function bookPart(leadId: number, bookingId: number, forUserId: number, byUserId: number) {
  if (!isShared(leadId)) return;
  const lead = rawLead(leadId);
  const creditUserId = bookingPerson(leadId, forUserId);
  tx(() => {
    tagWork('booking', bookingId, creditUserId, leadId);
    const open: PartFields = { status: 'active', closed_reason: '', closed_at: null, closed_by: null, do_not_contact: 0, stage: 'Booked', lost_reason: '' };
    if (memberOf(leadId, creditUserId)) setPart(leadId, creditUserId, open);
    else keepLines(leadId, creditUserId);
    if (!memberOf(leadId, creditUserId)) insertPart(leadId, creditUserId, { ...customerFacts(lead), project_id: defaultProject(creditUserId, lead.project_id), added_via: 'admin', added_by: byUserId, ...open });
    setMain(leadId, creditUserId);
    for (const m of membersOf(leadId, 'active')) if (m.user_id !== creditUserId) closePart(leadId, m.user_id, 'booked', byUserId);
    const approval = get<{ approval_id: number | null }>('SELECT approval_id FROM bookings WHERE id = ?', bookingId)?.approval_id ?? 0;
    turnDownOthers(lead, approval, [creditUserId], byUserId);
    syncSharedLead(leadId);
    tellAdmins(leadId, 'Shared lead booked', `${lead.name}: booked by ${nameOf(creditUserId)}. The other parts are closed.`);
  });
}

/** Who a booking asked for this person counts for: whoever has the lead now when they handed it over, as on a lead with one owner. */
export const bookingPerson = (leadId: number, userId: number) => holderFor(leadId, userId)?.user_id ?? userId;

/** After a booking is cancelled or erased: call it once the bookings row says so. The other parts stay closed until an admin opens them. */
export function unbookPart(leadId: number, bookingId: number, byUserId: number, stage: string) {
  if (!isShared(leadId)) return;
  tx(() => {
    // Whoever has the booked lead now (the booking moved on with it), else whoever still reads Booked.
    const on = membersOf(leadId, 'on_lead');
    const whose = workOwnerOf('booking', bookingId);
    const person = on.some((m) => m.user_id === whose) ? whose : on.find((m) => m.stage === 'Booked')?.user_id;
    if (person != null && memberOf(leadId, person)) {
      setPart(leadId, person, { stage });
      syncSharedLead(leadId);
      scorePart(leadId, person, { actorId: byUserId });
    } else syncSharedLead(leadId);
    tellAdmins(leadId, 'Shared lead booking cancelled', `${rawLead(leadId).name}: you can open the other parts again.`);
  });
}

// ---------- New leads by rule ----------
export interface SharePlan { people: PersonInput[]; mainUserId: number; via: 'rule' }

/** Shares a new lead by a routing rule, inside the transaction that made it. `notes`: the customer's own enquiry text. */
export function shareNewLead(leadId: number, plan: SharePlan, actorId: number | null, opts: { quiet?: boolean; notes?: string } = {}) {
  const lead = rawLead(leadId);
  tx(() => {
    // The lead was made with the main person as its owner, but nobody has worked it: everyone starts fresh and alike.
    const notes = opts.notes ?? enquiryText(lead);
    const ids = plan.people.map((p) => p.user_id);
    for (const p of plan.people) putOnLead(lead, p, 'rule', actorId, notes);
    setMain(leadId, plan.mainUserId);
    syncSharedLead(leadId);
    for (const userId of ids) { givenLead(userId); scorePart(leadId, userId, { quiet: true }); }
    adminRow(leadId, `Shared with ${people(ids.length)}`, ids.map(nameOf).join(', '), actorId);
    if (!opts.quiet) for (const userId of ids) tellNewLead(lead, userId, true);
  });
}

// ---------- Merge, erase, projects ----------
/** Joins the people of two leads, inside the merge's transaction and before its general "move every row" step. Does nothing when neither is shared. */
export function mergeSharedLeads(keepId: number, mergeId: number) {
  if (!isShared(keepId) && !isShared(mergeId)) return;
  const mainBefore = [keepId, mergeId].map((id) => ({ id, main: rawLead(id).owner_id as number | null }));
  for (const id of [keepId, mergeId]) {
    const lead = rawLead(id);
    if (isShared(id)) continue;
    // Whose sale it was is worked out from the one owner, which is gone after this: written down first.
    for (const b of all<{ id: number; who: number | null }>(`SELECT b.id, ${BOOKING_PERSON_SQL} AS who FROM bookings b JOIN leads l ON l.id = b.lead_id WHERE b.lead_id = ?`, id)) {
      if (b.who != null) tagWork('booking', b.id, b.who, id);
    }
    if (lead.owner_id) insertOwnerPart(lead, 'merge', true, null, [keepId, mergeId].flatMap((x) => [rawLead(x).owner_id as number | null, ...membersOf(x).map((m) => m.user_id)]).filter((x): x is number => x != null));
  }
  for (const other of membersOf(mergeId)) {
    const mine = memberOf(keepId, other.user_id);
    if (!mine) continue;
    const early = (a: string | null, b: string | null) => (a && b ? (a < b ? a : b) : a ?? b);
    const further = rank(other.stage) > rank(mine.stage) && !ended(other) ? other : mine;
    const status = [mine, other].find((m) => m.status === 'active') ?? [mine, other].find((m) => m.status === 'closed') ?? mine;
    setPart(keepId, other.user_id, {
      status: status.status, closed_reason: status.closed_reason, closed_at: status.closed_at, closed_by: status.closed_by, do_not_contact: status.do_not_contact,
      stage: ended(mine) && !ended(other) ? other.stage : further.stage, lost_reason: ended(mine) && !ended(other) ? other.lost_reason : further.lost_reason,
      added_at: early(mine.added_at, other.added_at)!, first_response_at: early(mine.first_response_at, other.first_response_at),
      last_activity_at: mine.last_activity_at > other.last_activity_at ? mine.last_activity_at : other.last_activity_at,
      labels: JSON.stringify([...new Set([...parseList(mine.labels), ...parseList(other.labels)])]),
      notes: [mine.notes, other.notes].filter(Boolean).join('\n'),
      email: mine.email || other.email, configuration: mine.configuration || other.configuration, budget_lakhs: mine.budget_lakhs ?? other.budget_lakhs,
      preferred_location: mine.preferred_location || other.preferred_location, timeline: mine.timeline || other.timeline, project_id: mine.project_id ?? other.project_id,
    });
    run('DELETE FROM lead_members WHERE id = ?', other.id);
    untagPart(other.id);
  }
  // The general step would move the rest too; doing it here means the summary can be worked out straight away.
  run('UPDATE OR IGNORE lead_members SET lead_id = ? WHERE lead_id = ?', keepId, mergeId);
  run('DELETE FROM lead_members WHERE lead_id = ?', mergeId);
  for (const table of ['bookings', 'approvals', 'site_visits']) run(`UPDATE ${table} SET lead_id = ? WHERE lead_id = ?`, keepId, mergeId);
  run('UPDATE lead_work_owner SET lead_id = ? WHERE lead_id = ?', keepId, mergeId);
  // A customer who booked is called by nobody else: the same as when the booking is made on a shared lead.
  const sold = [...new Set(all<{ who: number | null }>(`SELECT ${personOf('bookings', 'b')} AS who FROM bookings b WHERE b.lead_id = ? AND b.status = 'active' ORDER BY b.id DESC`, keepId).map((b) => b.who))]
    .filter((who): who is number => who != null);
  if (sold.length) {
    const open: PartFields = { status: 'active', closed_reason: '', closed_at: null, closed_by: null, do_not_contact: 0, stage: 'Booked', lost_reason: '' };
    for (const who of sold) {
      if (memberOf(keepId, who)) setPart(keepId, who, open);
      else insertPart(keepId, who, { ...customerFacts(rawLead(keepId)), project_id: defaultProject(who, rawLead(keepId).project_id), added_via: 'merge', ...open });
    }
    run('UPDATE leads SET owner_id = ? WHERE id = ?', sold[0], keepId);
    for (const m of membersOf(keepId, 'active')) if (!sold.includes(m.user_id)) closePart(keepId, m.user_id, 'booked', null);
    turnDownOthers(rawLead(keepId), 0, sold, null);
  }
  const keep = rawLead(keepId);
  const main = memberOf(keepId, keep.owner_id);
  if (!main || main.status === 'removed') {
    const next = memberOf(keepId, rawLead(mergeId).owner_id);
    const owner = next?.status === 'active' ? next : oldest(membersOf(keepId, 'active')) ?? membersOf(keepId, 'on_lead')[0];
    if (owner) run('UPDATE leads SET owner_id = ? WHERE id = ?', owner.user_id, keepId);
  }
  // Each chat stays with whoever had it: the messages of the two leads are about to be on one.
  const mainNow = rawLead(keepId).owner_id as number | null;
  if (mainNow != null) for (const { id, main: was } of mainBefore) if (was !== mainNow) endChat(id, was, mainNow, keepId);
  settleConsent(keepId);
  settleConsent(mergeId);
  // An admin's stop on either lead was about the customer, so it holds on the lead that is kept.
  if (rawLead(mergeId).do_not_contact && !keep.do_not_contact) run('UPDATE leads SET do_not_contact = 1 WHERE id = ?', keepId);
  if (rawLead(keepId).do_not_contact) {
    for (const m of membersOf(keepId, 'active')) setPart(keepId, m.user_id, { status: 'closed', closed_reason: 'stopped', closed_at: nowIso(), closed_by: null });
  }
}

/** A personal-data erasure: removes what each person wrote about the customer and closes their part. Told to nobody. */
export function eraseSharedLead(leadId: number) {
  for (const m of membersOf(leadId)) {
    setPart(leadId, m.user_id, {
      email: '', notes: '', labels: '[]', profile: '{}', configuration: '', budget_lakhs: null, preferred_location: '', timeline: '', temperature_note: '',
      kyc_pan_enc: '', kyc_aadhaar_last4: '', kyc_aadhaar_hash: '',
      ...(m.status === 'active' ? { status: 'closed' as const, closed_reason: 'admin' as const, closed_at: nowIso() } : {}),
    });
  }
  settleConsent(leadId);
  syncSharedLead(leadId);
}

// ---------- A WhatsApp yes ----------
/** The customer or the office said something about WhatsApp: from now on everyone reads what the lead says. */
export function settleConsent(leadId: number) {
  run('DELETE FROM lead_consent_before WHERE lead_id = ?', leadId);
  untagWork('consent', leadId);
}

/**
 * A member of staff typed in that the customer said yes. It counts for them and on the admins' side. The others keep reading what the
 * lead said before, because a yes, or an opt-out that is gone, with nothing to explain it would be somebody else's work.
 * True when the lead itself must be changed.
 */
export function typedConsent(leadId: number, userId: number): boolean {
  const lead = rawLead(leadId);
  const waiting = Boolean(get('SELECT 1 AS x FROM lead_consent_before WHERE lead_id = ?', leadId));
  if (!waiting && lead.wa_opt_in && !lead.wa_opted_out_at) return false; // Everyone reads a yes already.
  if (!waiting) {
    untagWork('consent', leadId);
    run('INSERT INTO lead_consent_before(lead_id, wa_opt_in, wa_opt_in_source, wa_opt_in_at, wa_opted_out_at) VALUES(?, ?, ?, ?, ?)',
      leadId, lead.wa_opt_in, lead.wa_opt_in_source, lead.wa_opt_in_at, lead.wa_opted_out_at);
  }
  tagWork('consent', leadId, userId, leadId);
  return !waiting;
}

/** A project is about to be deleted: takes it off every part and every sharing rule. */
export function forgetProject(projectId: number) {
  run('UPDATE lead_members SET project_id = NULL WHERE project_id = ?', projectId);
  run('UPDATE lead_route_people SET project_id = NULL WHERE project_id = ?', projectId);
}

// ---------- The admin's people page ----------
export interface PersonCard {
  user_id: number; name: string; role: string; main?: boolean; status: string; closed_reason: string; closed_at: string | null; added_at: string; added_via?: string;
  project: { id: number; name: string } | null; stage: string; lost_reason: string; temperature: string; score: number; labels: string[];
  last_result: string; first_response_minutes: number | null;
  calls: number; connected: number; talk_seconds: number; last_call_at: string | null; recordings: number;
  visits: number; next_visit_at: string | null; next_follow_up: { id: number; type: string; due_at: string } | null; held_until?: string | null;
  /** What this person wrote down about the customer. For admins, and for a manager on the cards of their own people. */
  details?: PersonDetails;
}
export interface PersonDetails {
  notes: string; email: string; configuration: string; budget_lakhs: number | null; preferred_location: string; timeline: string; profile: Record<string, unknown>;
}
const parseObject = (text: unknown): Record<string, unknown> => {
  try { const v = typeof text === 'string' ? JSON.parse(text) : text; return v && typeof v === 'object' && !Array.isArray(v) ? v as Record<string, unknown> : {}; } catch { return {}; }
};

/** Calls of each person on a lead, by the rule of GET /leads/:id/calls: company-phone calls, plus CRM calls no phone reported, each once. */
function callTotals(leadId: number) {
  const rows = all<{ user_id: number; calls: number; connected: number; talk_seconds: number; last_at: string }>(
    `SELECT user_id, COUNT(*) AS calls, SUM(answered) AS connected, SUM(CASE WHEN answered THEN seconds ELSE 0 END) AS talk_seconds, MAX(at) AS last_at FROM (
       SELECT p.user_id, p.answered = 1 AS answered, p.duration_seconds AS seconds, datetime(p.started_at) AS at FROM phone_calls p
       WHERE p.lead_id = ? AND p.dismissed_at IS NULL AND p.deleted_at IS NULL
       UNION ALL SELECT c.user_id, c.status = 'completed', COALESCE(c.duration_seconds, 0), c.created_at FROM calls c
       WHERE c.lead_id = ? AND NOT EXISTS (SELECT 1 FROM phone_calls pc WHERE pc.call_id = c.id)
     ) GROUP BY user_id`, leadId, leadId,
  );
  return new Map(rows.map((r) => [r.user_id, r]));
}

const minutesBetween = (from: string, to: string | null) =>
  (to ? Math.max(0, Math.round((Date.parse(`${to.replace(' ', 'T')}Z`) - Date.parse(`${from.replace(' ', 'T')}Z`)) / 60000)) : null);

/** The one card of a lead with one owner: the owner, or, for the manager of the pre-sales who handed it to someone else's team, the pre-sales. */
function onlyPart(viewer: SessionUser, lead: any): Member[] {
  const card = (userId: number, more: Partial<Member>) => ({ ...lead, user_id: userId, status: 'active', closed_reason: '', closed_at: null, added_at: lead.created_at, added_via: 'owner', ...more }) as Member;
  if (viewer.role === 'admin') return lead.owner_id ? [card(lead.owner_id, {})] : [];
  const mark: Partial<Member> = lead.do_not_contact ? { status: 'closed', closed_reason: 'do_not_contact' } : {};
  return [...(lead.owner_id ? [card(lead.owner_id, mark)] : []), ...(lead.presales_id && lead.presales_id !== lead.owner_id ? [card(lead.presales_id, { status: 'closed', closed_reason: 'handed_over' })] : [])]
    .filter((m) => partVisible(viewer, m)).slice(0, 1);
}

/**
 * One card for each person the viewer may see. A lead with one owner gives one card, made from the lead itself.
 * For a manager the cards say nothing that could show others are on it: no main mark, no way they were added, no booking elsewhere.
 */
export function peopleCards(viewer: SessionUser, leadId: number): PersonCard[] {
  const lead = rawLead(leadId);
  if (!lead) return [];
  const admin = viewer.role === 'admin';
  const shared = isShared(leadId);
  const parts: Member[] = shared ? membersOf(leadId, 'on_lead').filter((m) => partVisible(viewer, m)) : onlyPart(viewer, lead);
  const calls = callTotals(leadId);
  const people = workPeople(viewer);
  return parts.map((m) => {
    const user = get<{ name: string; role: string }>('SELECT name, role FROM users WHERE id = ?', m.user_id);
    const c = calls.get(m.user_id);
    const project = m.project_id ? get<{ id: number; name: string }>('SELECT id, name FROM projects WHERE id = ?', m.project_id) ?? null : null;
    const visits = get<{ n: number; next: string | null }>(
      `SELECT COUNT(*) AS n, MIN(CASE WHEN x.status IN ('Scheduled','Confirmed') AND x.scheduled_at >= ? THEN x.scheduled_at END) AS next
       FROM site_visits x WHERE x.lead_id = ? AND x.status != 'Cancelled' AND ${shared ? personOf('site_visits', 'x') : 'x.host_id'} = ?`, nowIso(), leadId, m.user_id,
    )!;
    // A part the person closed themself keeps its follow-ups for them and their manager, as a lead with one owner does.
    const task = get<any>(`SELECT t.id, t.type, t.due_at FROM tasks t WHERE t.lead_id = ? AND t.owner_id = ? AND t.completed_at IS NULL AND ${listedTaskSql(viewer, 't')} ORDER BY t.due_at LIMIT 1`, leadId, m.user_id);
    const ownReason = ['do_not_contact', 'wrong_number', 'handed_over', ''].includes(m.closed_reason);
    // A manager reads what the card of a lead with one owner says: no time of closing, and a wrong number is a do not contact.
    const shownReason = admin ? m.closed_reason : !ownReason ? 'admin' : m.closed_reason === 'wrong_number' ? 'do_not_contact' : m.closed_reason;
    const own = admin || (people !== 'all' && people.users.includes(m.user_id));
    return {
      user_id: m.user_id, name: user?.name ?? 'Removed', role: user?.role ?? '',
      ...(admin ? { main: lead.owner_id === m.user_id, added_via: m.added_via, held_until: shared ? heldUntil(leadId, m.user_id) : null } : {}),
      status: m.status, closed_reason: shownReason, closed_at: admin || !ownReason ? m.closed_at : null, added_at: m.added_at,
      project, stage: m.stage, lost_reason: m.lost_reason, temperature: m.temperature, score: m.score, labels: parseList(m.labels), last_result: m.last_disposition,
      first_response_minutes: minutesBetween(m.added_at, m.first_response_at),
      calls: c?.calls ?? 0, connected: c?.connected ?? 0, talk_seconds: c?.talk_seconds ?? 0, last_call_at: c?.last_at ?? null,
      recordings: get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE lead_id = ? AND user_id = ? AND deleted_at IS NULL', leadId, m.user_id)!.n,
      visits: visits.n, next_visit_at: visits.next, next_follow_up: task ? { id: task.id, type: task.type, due_at: task.due_at } : null,
      ...(own ? { details: {
        notes: m.notes ?? '', email: m.email ?? '', configuration: m.configuration ?? '', budget_lakhs: m.budget_lakhs ?? null,
        preferred_location: m.preferred_location ?? '', timeline: m.timeline ?? '', profile: parseObject(m.profile),
      } } : {}),
    };
  });
}

export interface EarlierPerson { user_id: number; name: string; calls: number; talk_seconds: number; last_at: string | null }

/** People who worked the lead before and are not on it now. For a manager only their own people, on a lead with one owner too. */
export function earlierPeople(viewer: SessionUser, leadId: number): EarlierPerson[] {
  const lead = rawLead(leadId);
  const sees = workPeople(viewer);
  const now = new Set(isShared(leadId) ? membersOf(leadId, 'on_lead').map((m) => m.user_id) : [lead?.owner_id]);
  const calls = callTotals(leadId);
  const rows = all<{ user_id: number; last_at: string; name: string; role: string }>(
    `SELECT x.user_id, MAX(x.at) AS last_at, u.name, u.role FROM (
       SELECT actor_id AS user_id, created_at AS at FROM activities WHERE lead_id = ? AND actor_id IS NOT NULL AND hidden_at IS NULL
       UNION ALL SELECT user_id, created_at FROM calls WHERE lead_id = ?
       UNION ALL SELECT user_id, datetime(started_at) FROM phone_calls WHERE lead_id = ? AND deleted_at IS NULL
       UNION ALL SELECT user_id, last_activity_at FROM lead_members WHERE lead_id = ? AND status = 'removed'
     ) x JOIN users u ON u.id = x.user_id WHERE ${workOn(viewer, String(Number(leadId)), 'x.user_id')} GROUP BY x.user_id ORDER BY last_at DESC`, leadId, leadId, leadId, leadId,
  );
  return rows.filter((r) => !now.has(r.user_id) && (r.role !== 'admin' || calls.has(r.user_id)) && (sees === 'all' || isShared(leadId) || sees.users.includes(r.user_id)))
    .map((r) => ({ user_id: r.user_id, name: r.name, calls: calls.get(r.user_id)?.calls ?? 0, talk_seconds: calls.get(r.user_id)?.talk_seconds ?? 0, last_at: r.last_at }));
}

/**
 * May this person open the people page? Admins always; anyone else only when work that is not their own is visible to them. That goes for
 * a lead with one owner too: were it only for shared leads, a page with one card would tell a manager that someone else is on it.
 */
export function mayOpenPeople(viewer: SessionUser, leadId: number) {
  if (viewer.role === 'admin') return true;
  const lead = rawLead(leadId);
  if (!lead) return false;
  const parts = isShared(leadId) ? membersOf(leadId, 'on_lead') : onlyPart(viewer, lead);
  return parts.some((m) => m.user_id !== viewer.id && partVisible(viewer, m));
}

/** The body of GET /leads/:id/people. */
export function peoplePage(viewer: SessionUser, leadId: number) {
  const lead = rawLead(leadId);
  if (!lead || lead.deleted_at) throw new HttpError(404, 'Lead not found.');
  const cards = peopleCards(viewer, leadId);
  const base = { people: cards, earlier: earlierPeople(viewer, leadId) };
  if (viewer.role !== 'admin') {
    const best = cards.reduce((a, b) => (rank(b.stage) > rank(a.stage) ? b : a));
    return { lead: { id: lead.id, name: lead.name, stage: best.stage, stopped: cards.every((c) => c.status !== 'active') }, can_edit: false, ...base };
  }
  const rules = sharedRules();
  return {
    lead: { id: lead.id, name: lead.name, stage: lead.stage, stopped: Boolean(lead.do_not_contact), main_user_id: lead.owner_id },
    shared: isShared(leadId), can_edit: true, sharing_on: rules.enabled, max_people: rules.max_people, safety: safetyOf(leadId), ...base,
  };
}

/** The one timeline of GET /leads/:id/work: newest first, everyone the viewer may see, or one person. Calls and recordings come from GET /leads/:id/calls. */
export function workRows(viewer: SessionUser, leadId: number, q: { person?: number; before?: number; limit?: number } = {}) {
  const limit = Math.min(200, Math.max(1, Math.trunc(q.limit ?? 100)));
  const person = personOf('activities', 'a');
  const chosen = q.person ? membersOf(leadId).find((m) => m.user_id === q.person) : undefined;
  // A person who is not theirs to see is ignored without a word.
  const people = workPeople(viewer);
  const only = q.person && (people === 'all' || (chosen && partVisible(viewer, chosen)) || (!isShared(leadId) && people.users.includes(q.person))) ? q.person : 0;
  // On a lead with one owner a line is "for" whoever wrote it. Someone who sees one part only must read the same here; with two parts
  // in sight they know already, and need to tell them apart.
  const whose = people !== 'all' && membersOf(leadId, 'on_lead').filter((m) => partVisible(viewer, m)).length < 2 ? 'a.actor_id' : person;
  const rows = all<any>(
    `SELECT a.id, a.type, a.title, a.body, a.created_at, a.actor_id, ${personSql(viewer, 'u', 'a.lead_id')} AS actor, f.id AS for_user_id, ${personSql(viewer, 'f', 'a.lead_id')} AS "for"
     FROM activities a LEFT JOIN users u ON u.id = a.actor_id LEFT JOIN users f ON f.id = ${whose}
     WHERE a.lead_id = ? AND a.hidden_at IS NULL AND a.type NOT IN ('phone_call','recording') AND ${workSql(viewer, 'activities', 'a')}
       ${viewer.role === 'admin' ? `AND ${NOT_A_COPY_SQL}` : ''}
       ${only ? `AND ${whose} = ?` : ''} ${q.before ? 'AND a.id < ?' : ''} ORDER BY a.id DESC LIMIT ?`,
    leadId, ...(only ? [only] : []), ...(q.before ? [q.before] : []), limit + 1,
  );
  const page = rows.slice(0, limit);
  if (viewer.role !== 'admin') {
    // An id would name the colleague that 'Office' hides.
    for (const r of page) {
      if (r.actor === 'Office') r.actor_id = null;
      if (r.for === 'Office') r.for_user_id = null;
    }
  }
  return { rows: page, more: rows.length > limit };
}

/** Who an admin can choose from, with their projects and how busy they are. */
export function peopleOptions(leadId?: number | null) {
  const lead = leadId ? rawLead(leadId) : undefined;
  const onLead = new Set(leadId ? membersOf(leadId, 'on_lead').map((m) => m.user_id) : []);
  const duty = new Set(peopleOnDuty());
  const dutyUsed = featureOn('duty');
  const load = new Map(all<{ user_id: number; n: number }>(
    `SELECT user_id, COUNT(*) AS n FROM (
       SELECT owner_id AS user_id, stage, id AS lead_id FROM leads l WHERE l.deleted_at IS NULL AND l.owner_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM lead_members sm WHERE sm.lead_id = l.id)
       UNION ALL SELECT m.user_id, m.stage, m.lead_id FROM lead_members m JOIN leads l ON l.id = m.lead_id WHERE m.status = 'active' AND l.deleted_at IS NULL
     ) WHERE stage NOT IN ('Booked','Lost','Unqualified') GROUP BY user_id`,
  ).map((r) => [r.user_id, r.n]));
  const roles = SHARED_LEAD_ROLES.map((r) => `'${r}'`).join(',');
  return {
    max_people: sharedRules().max_people, on_duty_count: duty.size,
    people: all<{ id: number; name: string; role: string }>(
      `SELECT id, name, role FROM users WHERE status = 'active' AND (role IN (${roles}) OR id = ?) ORDER BY name`, lead?.owner_id ?? 0,
    ).map((u) => ({
      ...u, on_duty: u.role === 'telecaller' ? duty.has(u.id) : !dutyUsed || dutyStateOf(u.id) === 'on', open_leads: load.get(u.id) ?? 0,
      projects: all('SELECT p.id, p.name FROM user_projects up JOIN projects p ON p.id = up.project_id WHERE up.user_id = ? ORDER BY p.id', u.id),
      default_project_id: defaultProject(u.id, lead?.project_id ?? null), on_lead: onLead.has(u.id),
    })),
  };
}

/** For the admin's lead list: the people on each shared lead of a page, in one query. */
export function peopleOn(leadIds: number[]): Map<number, { id: number; name: string; stage: string; status: string }[]> {
  const out = new Map<number, { id: number; name: string; stage: string; status: string }[]>();
  if (!leadIds.length) return out;
  for (const r of all<{ lead_id: number; id: number; name: string; stage: string; status: string }>(
    `SELECT m.lead_id, m.user_id AS id, u.name, m.stage, m.status FROM lead_members m JOIN users u ON u.id = m.user_id
     WHERE m.status != 'removed' AND m.lead_id IN (SELECT value FROM json_each(?)) ORDER BY m.id`, JSON.stringify(leadIds),
  )) {
    const { lead_id, ...person } = r;
    out.set(lead_id, [...(out.get(lead_id) ?? []), person]);
  }
  return out;
}

/** Can an admin share this lead now? For the button on the lead page. */
export const canShare = (lead: any) => sharedRules().enabled && !shareRefusal(lead);
