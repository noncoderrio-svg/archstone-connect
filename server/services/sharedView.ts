/**
 * Shared leads, the reading side: who may see whose work, one person's own view of a lead, and the silent call limits.
 * Import everything from services/sharedLeads.ts, which passes this file on. See docs/SHARED-LEADS-SPEC.md, sections 3 to 5 and 12.
 *
 * Two filters, always both: the lead comes from `leadView` or `viewLead`, and every child row also passes `workSql`.
 * A caller must never be able to tell that a colleague works the same customer. isManager() is not a privacy test.
 *
 * Do not use sm, vm, wo, wr, wl, wn, wu, wk, lt, ap, wb, pm, bm, cb, cg or cq as table aliases around these fragments.
 * This file imports only small modules, so its SQL constants are ready whichever file loads first.
 */
import { DEFAULT_SCOPE, SHARED_DEFAULTS, SOURCES, isViewOnly, type Role } from '../../shared/domain.ts';
import { HttpError, type SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow } from '../db.ts';
import { rawLeadScope } from './core.ts';
import { managerChain, teamOf } from './hierarchy.ts';

export type Viewer = Pick<SessionUser, 'id' | 'role' | 'data_scope' | 'project_ids'>;

// ---------- Rules ----------
export interface SharedRules { enabled: boolean; max_people: number; gap_minutes: number; daily_limit: number }

export function sharedRules(): SharedRules {
  const saved = getSetting<Partial<SharedRules>>('shared_leads', {});
  const whole = (value: unknown, low: number, high: number, fallback: number) =>
    (Number.isInteger(value) ? Math.min(high, Math.max(low, value as number)) : fallback);
  return {
    enabled: saved.enabled === true,
    max_people: whole(saved.max_people, 2, 20, SHARED_DEFAULTS.max_people),
    gap_minutes: whole(saved.gap_minutes, 0, 1440, SHARED_DEFAULTS.gap_minutes),
    daily_limit: whole(saved.daily_limit, 0, 20, SHARED_DEFAULTS.daily_limit),
  };
}

/** Called after the admin check, never before it: the words would tell a caller that the feature exists. */
export function assertSharingOn() {
  if (!sharedRules().enabled) throw new HttpError(404, 'This feature is switched off by the administrator.');
}

// ---------- Is it shared, and who is on it ----------
export type PartStatus = 'active' | 'closed' | 'removed';
/** 'deleted': the person deleted the lead on their own side, so their part is removed. */
export type ClosedReason = 'do_not_contact' | 'wrong_number' | 'booked' | 'stopped' | 'handed_over' | 'admin' | 'deleted';

/**
 * Reasons a person gave themselves. On any other lead the same step leaves the lead as it was for them (follow-ups still listed,
 * a handed-over lead still open to them as pre-sales), so their own closed part has to read that way too.
 */
const OWN_REASONS = `('do_not_contact','wrong_number','handed_over')`;
/**
 * May new work go on this part? Someone who handed their lead over can still note, call and plan, as on any other lead, until the
 * customer books with a colleague or everyone is stopped. The same rule as do_not_contact in the view below.
 */
export const takesWork = (m: Pick<Member, 'id' | 'lead_id' | 'status' | 'closed_reason' | 'do_not_contact'>) => !m.do_not_contact && (m.status === 'active'
  || (m.status === 'closed' && m.closed_reason === 'handed_over'
    && !get(`SELECT 1 AS x FROM leads l JOIN lead_members m ON m.lead_id = l.id AND m.id = ? WHERE l.id = ? AND (l.do_not_contact = 1 OR ${SOLD_ELSEWHERE_SQL})`, m.id, m.lead_id)));
/**
 * The customer booked with a colleague. For a part `m` that was handed over (leads `l`): a booking of their own, or of whoever has the
 * lead they handed over, is the same deal going on, and stops nothing for them on any other lead.
 */
const SOLD_ELSEWHERE_SQL = `EXISTS (SELECT 1 FROM bookings bm WHERE bm.lead_id = l.id AND bm.status = 'active'
  AND COALESCE((SELECT wo.user_id FROM lead_work_owner wo WHERE wo.kind = 'booking' AND wo.ref_id = bm.id LIMIT 1), -1)
    NOT IN (m.user_id, COALESCE((SELECT wo.user_id FROM lead_work_owner wo WHERE wo.kind = 'handed_to' AND wo.ref_id = m.id LIMIT 1), m.user_id)))`;

/** One person's part of a lead: a row of lead_members. */
export interface Member {
  id: number; lead_id: number; user_id: number; project_id: number | null;
  status: PartStatus; closed_reason: ClosedReason | ''; closed_at: string | null; closed_by: number | null;
  added_via: 'owner' | 'admin' | 'rule' | 'handoff' | 'handover' | 'merge'; added_by: number | null; added_at: string;
  stage: string; lost_reason: string; do_not_contact: number; labels: string; notes: string; last_disposition: string;
  first_response_at: string | null; last_activity_at: string; updated_at: string;
  email: string; configuration: string; budget_lakhs: number | null; preferred_location: string; timeline: string; profile: string;
  kyc_pan_enc: string; kyc_aadhaar_last4: string; kyc_aadhaar_hash: string;
  score: number; temperature: string; score_reason: string; score_factors: string | null;
  temperature_set_by: number | null; temperature_set_at: string | null; temperature_note: string; hot_at: string | null;
  sla_warned: number; sla_alerted: number; sla_escalated: number; inactive_alerted: number;
}

/** Is any lead shared at all? While none is, every query stays exactly as it was. */
export const anyShared = () => Boolean(get('SELECT 1 AS x FROM lead_members LIMIT 1'));
export const isShared = (leadId: number) => Boolean(get('SELECT 1 AS x FROM lead_members WHERE lead_id = ? LIMIT 1', leadId));
export const sharedSql = (leadExpr: string) => `EXISTS (SELECT 1 FROM lead_members sm WHERE sm.lead_id = ${leadExpr})`;

/** This person's row, whatever its status. */
export const memberOf = (leadId: number, userId: number | null | undefined) =>
  (userId == null ? undefined : get<Member>('SELECT * FROM lead_members WHERE lead_id = ? AND user_id = ?', leadId, userId));

const CLOSED_STAGES = `('Lost','Unqualified')`;
const MEMBER_FILTER = {
  all: '',
  on_lead: ` AND status != 'removed'`,
  active: ` AND status = 'active'`,
  open: ` AND status = 'active' AND stage NOT IN ${CLOSED_STAGES}`,
};
export const membersOf = (leadId: number, only: keyof typeof MEMBER_FILTER = 'all') =>
  all<Member>(`SELECT * FROM lead_members WHERE lead_id = ?${MEMBER_FILTER[only]} ORDER BY id`, leadId);

// ---------- Whose work may this viewer see ----------
/** Ids written straight into SQL, so no parameters move. Anything that is not a whole number is refused. */
export function ints(values: readonly number[]) {
  if (values.some((v) => !Number.isInteger(v))) throw new Error('Only whole-number ids may go into SQL.');
  return values.length ? values.join(',') : 'NULL';
}

/** 'all' for an admin. Otherwise the people, and (site heads) the projects, whose work is visible. */
export type WorkPeople = 'all' | { users: number[]; projects: number[] };

/** Which leads this person sees today: the admin's choice for them, else the default of their role. */
const scopeOf = (v: Viewer): string => v.data_scope || (DEFAULT_SCOPE[v.role as Role] ?? 'own');

export function workPeople(v: Viewer): WorkPeople {
  if (v.role === 'admin') return 'all';
  const narrow = v.data_scope === 'own' || v.data_scope === 'bookings' || v.role === 'payment_followup';
  const users = narrow ? [v.id] : [v.id, ...teamOf(v.id)];
  // Only a site head sees work by project. "All leads" or "Assigned projects" given to anyone else does not open shared work.
  const projects = v.role === 'site_head' && (!v.data_scope || v.data_scope === 'projects') ? v.project_ids : [];
  return { users, projects };
}

/** True when the viewer may read this part: its person is one of theirs, or (a site head) its project is. */
export function seesPart(viewer: Viewer, m: Pick<Member, 'user_id' | 'project_id'>) {
  const p = workPeople(viewer);
  return p === 'all' || p.users.includes(m.user_id) || (m.project_id != null && p.projects.includes(m.project_id));
}

/** True when this person's work on a shared lead is visible to the viewer as a person (not only through a project). */
export function seesPerson(viewer: Viewer, userId: number) {
  const p = workPeople(viewer);
  return p === 'all' || p.users.includes(userId);
}

/** SQL condition, no parameters: true on a lead that is not shared, or when `person` is someone the viewer may see. */
export function workOn(viewer: Viewer, lead: string, person: string): string {
  const p = workPeople(viewer);
  if (p === 'all') return '1 = 1';
  const byProject = p.projects.length
    ? ` OR EXISTS (SELECT 1 FROM lead_members vm WHERE vm.lead_id = ${lead} AND vm.user_id = ${person} AND vm.project_id IN (${ints(p.projects)}))` : '';
  return `(NOT ${sharedSql(lead)} OR ${person} IN (${ints(p.users)})${byProject})`;
}

export type WorkTable = 'activities' | 'tasks' | 'site_visits' | 'calls' | 'phone_calls' | 'call_recordings' | 'call_ai'
  | 'documents' | 'approvals' | 'bookings' | 'units' | 'lead_phones' | 'score_events' | 'lead_suggestions' | 'wa_messages';

/** The start of the timeline line of a lead that a routing rule gave out (ingestLead). The rule's name names nobody. */
export const RULE_LINE = 'Assigned by mapping: ';

/** The person set in lead_work_owner for this row. It replaces the row's own person column, it does not add to it. */
const adminSql = (person: string) => `(SELECT wu.role FROM users wu WHERE wu.id = ${person}) = 'admin'`;
const ownerRow = (kind: string, ref: string) => `(SELECT wo.user_id FROM lead_work_owner wo WHERE wo.kind = '${kind}' AND wo.ref_id = ${ref} LIMIT 1)`;

/**
 * A hand-off chain: part `g` was handed over and still reads the lead as its pre-sales, part `h` has the lead now and got it through
 * that hand-over (from `g`, or from whoever had it in between). The two read as the pre-sales and the owner of a lead with one owner.
 * Someone `g` handed the lead to who had a part of their own all along is not in a chain: those two parts stay apart. The times alone
 * cannot say so when both happened in one second, so movePart writes it down ('handed_apart', on the part of `g`, naming that person).
 */
export const chainLinkSql = (g: string, h: string) => `${h}.lead_id = ${g}.lead_id AND ${g}.closed_reason = 'handed_over' AND ${h}.status != 'removed'
  AND ${h}.user_id = ${ownerRow('handed_to', `${g}.id`)} AND ${h}.added_at >= ${g}.closed_at
  AND EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'part_from' AND wo.ref_id = ${h}.id)
  AND NOT EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'handed_apart' AND wo.ref_id = ${g}.id AND wo.user_id = ${h}.user_id)`;
/**
 * The hand-off chain this person's part is in, or nothing. `giver` handed the lead over and still reads it as its pre-sales; `holder`
 * has it now. From the hand-over until the lead goes back the two are ONE part going on, as the pre-sales and the owner of a lead with
 * one owner are. Whatever is on one end is on the other end too: the stage (Booked as well), the customer's requirements, PAN and Aadhaar numbers, tags, last
 * result, score and temperature (setPart, rescore), follow-ups, visits, requests, files, flats on hold and the booking (workSql), and
 * every timeline line made since the hand-over (logActivity). Notes typed on the lead, and what was there before the hand-over and did
 * not come with it (section 8.4), stay with who wrote them.
 */
export function chainOf(leadId: number, userId: number | null | undefined): { giver?: Member; holder?: Member } {
  if (userId == null) return {};
  const link = get<{ giver: number; holder: number }>(
    `SELECT cg.user_id AS giver, cq.user_id AS holder FROM lead_members cg JOIN lead_members cq ON ${chainLinkSql('cg', 'cq')}
     WHERE cg.lead_id = ? AND ? IN (cg.user_id, cq.user_id) ORDER BY cg.closed_at DESC, cg.id DESC LIMIT 1`, leadId, userId,
  );
  return link ? { giver: memberOf(leadId, link.giver), holder: memberOf(leadId, link.holder) } : {};
}
/** Who has the lead this person handed over, when the two are one chain. */
export const holderFor = (leadId: number, giverUserId: number): Member | undefined => {
  const { giver, holder } = chainOf(leadId, giverUserId);
  return giver?.user_id === giverUserId ? holder : undefined;
};
/** The other end of the hand-off chain this person's part is in: who has the lead they handed over, or who handed it to them. */
export const otherEnd = (leadId: number, userId: number | null | undefined): Member | undefined => {
  const { giver, holder } = chainOf(leadId, userId);
  return giver?.user_id === userId ? holder : holder?.user_id === userId ? giver : undefined;
};
/** What a part and the other end of its chain always have in common: written to one, it is written to both (setPart). */
export const CHAIN_COLUMNS = ['stage', 'lost_reason', 'project_id', 'labels', 'last_disposition', 'email', 'configuration', 'budget_lakhs', 'preferred_location', 'timeline',
  'kyc_pan_enc', 'kyc_aadhaar_last4', 'kyc_aadhaar_hash'] as const;
/**
 * The row of `person`, made at `madeAt`, is on the same chain as one of `users`: who has the lead reads what the pre-sales has on it
 * (follow-ups, visits, requests, files), and the pre-sales reads what was added since the hand-over, as both do on any other lead.
 */
const chainSql = (users: string, lead: string, person: string, madeAt: string) => `EXISTS (SELECT 1 FROM lead_members cg JOIN lead_members cq ON ${chainLinkSql('cg', 'cq')}
  WHERE cg.lead_id = ${lead} AND ((cq.user_id IN (${users}) AND cg.user_id = ${person}) OR (cg.user_id IN (${users}) AND cq.user_id = ${person} AND ${madeAt} >= cg.closed_at)))`;
/**
 * Tables whose rows both ends of a hand-off chain read. Timeline lines are shown to the other end one by one: see logActivity and returnWork.
 * A flat has no time of its own: one on hold or booked for either end is the lead's (a hold lasts a day, and a booking is made once).
 */
const CHAIN_TABLES: readonly WorkTable[] = ['tasks', 'site_visits', 'approvals', 'documents', 'bookings', 'units'];

/** Whose work a row is, as SQL. For wa_messages and lead_phones the rule is more than one person: see workSql. */
export function personOf(table: Exclude<WorkTable, 'wa_messages' | 'lead_phones'>, a: string): string {
  const booking = (b: string) => `COALESCE(${ownerRow('booking', `${b}.id`)}, (SELECT ap.requested_by FROM approvals ap WHERE ap.id = ${b}.approval_id))`;
  switch (table) {
    case 'activities': return `COALESCE(${ownerRow('activity', `${a}.id`)}, ${a}.actor_id)`;
    case 'tasks': return `${a}.owner_id`;
    case 'site_visits': return `COALESCE(${ownerRow('visit', `${a}.id`)}, ${a}.created_by, ${a}.host_id)`;
    case 'calls': case 'phone_calls': case 'call_recordings': return `${a}.user_id`;
    case 'call_ai': return `(SELECT wr.user_id FROM call_recordings wr WHERE wr.id = ${a}.recording_id)`;
    // A file the office had added before the lead was shared stays with the owner who could already read it.
    case 'documents': return `COALESCE(${ownerRow('document', `${a}.id`)}, ${a}.uploaded_by)`;
    case 'approvals': return `COALESCE(${ownerRow('approval', `${a}.id`)}, ${a}.requested_by)`;
    case 'bookings': return booking(a);
    // The person a flat was held for by someone else, else who holds it. A booked flat has no holder any more, so its booking says whose it is.
    case 'units': return `COALESCE((SELECT wo.user_id FROM lead_work_owner wo WHERE wo.kind = 'unit' AND wo.ref_id = ${a}.id AND wo.lead_id = ${a}.lead_id AND ${a}.status = 'Hold' LIMIT 1),
      ${a}.held_by, (SELECT ${booking('wb')} FROM bookings wb WHERE wb.unit_id = ${a}.id AND wb.status = 'active' ORDER BY wb.id DESC LIMIT 1))`;
    case 'score_events': return `COALESCE(${ownerRow('score_event', `${a}.id`)}, ${a}.actor_id)`;
    case 'lead_suggestions': return ownerRow('suggestion', `${a}.id`);
  }
}

/**
 * workOn for a whole table under an alias: workSql(user, 'tasks', 't'). Always in brackets, always safe to AND.
 * A row with nobody behind it is for admins only, except how the customer came in. That, and a flat the office holds for the
 * customer without naming a person, is the same for everyone on the lead.
 */
export function workSql(viewer: Viewer, table: WorkTable, alias: string): string {
  const p = workPeople(viewer);
  if (p === 'all') return '(1 = 1)';
  const lead = `${alias}.lead_id`;
  const U = ints(p.users);
  if (table === 'wa_messages') {
    // The chat belongs to the main person. Messages about someone else's visit, on someone else's number, or from the time someone
    // else was the main person stay out of it.
    return `(NOT ${sharedSql(lead)} OR ((SELECT wl.owner_id FROM leads wl WHERE wl.id = ${lead}) IN (${U})
      AND ${notElsewhere(alias, U)}
      AND NOT EXISTS (SELECT 1 FROM wa_numbers wn WHERE wn.id = ${alias}.number_id AND wn.user_id IS NOT NULL AND wn.user_id NOT IN (${U}))))`;
  }
  if (table === 'lead_phones') {
    return `(NOT ${sharedSql(lead)} OR ${alias}.created_by IS NULL OR ${alias}.created_by IN (${U})
      OR EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'lead_phone' AND wo.ref_id = ${alias}.id AND wo.user_id IN (${U})))`;
  }
  const person = personOf(table, alias);
  let more = '';
  // 'activity_seen': the lines about what came with a part that was handed over (its stage, its open visits and follow-ups).
  // 'activity_kept': what these people could read of someone before that person got a part of their own.
  // 'Assigned by mapping: <rule>' is how the lead was given out, and every lead from a rule has it: the same for everyone on the lead.
  if (table === 'activities') more = ` OR ((${alias}.type IN ('created','enquiry') OR (${alias}.type = 'assign' AND ${alias}.title LIKE '${RULE_LINE}%')) AND (${person} IS NULL OR ${adminSql(person)}))
    OR EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind IN ('activity_seen','activity_kept') AND wo.ref_id = ${alias}.id AND wo.user_id IN (${U}))${fromManagerSql(viewer, U, alias, person)}`;
  if (table === 'units') more = ` OR (${alias}.status = 'Hold' AND ${adminSql(person)})`;
  // A request is on the page of whoever's deal it is about (the owner at the first share, the person a lead went back to). Whoever
  // asked keeps reading their own request, as on any other lead.
  if (table === 'approvals') more = ` OR ${alias}.requested_by IN (${U})`;
  // A visit handed over with the lead: the person who handed it over still sees it, as on any other lead. What the receiver wrote about it stays out: see visitWordsSql.
  if (table === 'site_visits') more = ` OR ${handedVisitSql(alias, U)}`;
  if (CHAIN_TABLES.includes(table)) more += ` OR ${chainSql(U, lead, person, table === 'units' ? 'cg.closed_at' : `${alias}.created_at`)}`;
  // Payment Follow-up works by project, not by person: the bookings of their own projects, as on any other lead.
  if (scopeOf(viewer) === 'bookings' && (table === 'bookings' || table === 'units')) {
    more += table === 'bookings'
      ? ` OR (SELECT pm.project_id FROM units pm WHERE pm.id = ${alias}.unit_id) IN (${ints(viewer.project_ids)})`
      : ` OR (${alias}.status = 'Booked' AND ${alias}.project_id IN (${ints(viewer.project_ids)}))`;
  }
  // And the lines of such a booking while it runs: its payments, its approval and the stage, on the lead of whoever has it now or was
  // credited for it. Nothing else of that person, and nothing of anyone else on the lead.
  if (scopeOf(viewer) === 'bookings' && table === 'activities') {
    more += ` OR (${alias}.type IN ('payment','approval','stage') AND EXISTS (SELECT 1 FROM bookings bm JOIN units pm ON pm.id = bm.unit_id
      WHERE bm.lead_id = ${lead} AND bm.status = 'active' AND pm.project_id IN (${ints(viewer.project_ids)})
        AND ${person} IN (${personOf('bookings', 'bm')}, ${ownerRow('booking_credit', 'bm.id')})))`;
  }
  return `(${workOn(viewer, lead, person)}${more})`;
}

/**
 * What a manager above the viewer wrote on the lead without saying whose part it is for (a note, a call, an enquiry typed in again).
 * On any other lead their people read it. Here it reaches the viewer when that manager has, and had, no part of their own, and
 * everyone of the manager's people on this lead is someone the viewer may see. So it can only be about work the viewer reads already.
 */
function fromManagerSql(viewer: Viewer, U: string, a: string, person: string) {
  const on = `SELECT 1 FROM lead_members vm WHERE vm.lead_id = ${a}.lead_id`;
  return managerChain(viewer.id).map((manager) => {
    const M = ints([manager]);
    const team = ints(teamOf(manager));
    return ` OR (${a}.actor_id = ${M} AND ${person} = ${M} AND NOT EXISTS (${on} AND vm.user_id = ${M})
      AND EXISTS (${on} AND vm.status != 'removed' AND vm.user_id IN (${team}) AND vm.user_id IN (${U}))
      AND NOT EXISTS (${on} AND vm.user_id IN (${team}) AND vm.user_id NOT IN (${U})))`;
  }).join('');
}

/** WhatsApp message `a` belongs to nobody but these people: it is not on someone else's visit or number, nor from someone else's time as main person. */
const notElsewhere = (a: string, users: string) =>
  `NOT EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind IN ('message','chat') AND wo.ref_id = ${a}.id AND wo.user_id NOT IN (${users}))`;

/** This visit came from one of these people, with the whole lead. Someone who still works the lead, or left it, has no more to do with a visit that was given away. */
const handedVisitSql = (a: string, users: string) => `EXISTS (SELECT 1 FROM lead_work_owner wo JOIN lead_members vm ON vm.lead_id = ${a}.lead_id AND vm.user_id = wo.user_id
  WHERE wo.kind = 'visit_from' AND wo.ref_id = ${a}.id AND wo.user_id IN (${users}) AND vm.closed_reason = 'handed_over')`;

/** True when the viewer may read what was written about visit `a` (rating, feedback, next step), not only that it is there. */
export const visitWordsSql = (viewer: Viewer, a: string) => {
  const p = workPeople(viewer);
  const own = workOn(viewer, `${a}.lead_id`, personOf('site_visits', a));
  // Whoever handed the lead over reads what the holder wrote about a visit since then, as the pre-sales of any other lead does.
  return p === 'all' ? `(${own})` : `(${own} OR EXISTS (SELECT 1 FROM lead_members cg JOIN lead_members cq ON ${chainLinkSql('cg', 'cq')}
    WHERE cg.lead_id = ${a}.lead_id AND cg.user_id IN (${ints(p.users)}) AND cq.user_id = ${personOf('site_visits', a)} AND COALESCE(${a}.closed_at, ${a}.created_at) >= cg.closed_at))`;
};

/** Who booked a visit, for credit: the first person it was handed over from, else whose visit it is. For visits of shared leads. */
export const visitBookerSql = (a: string) => `COALESCE((SELECT wo.user_id FROM lead_work_owner wo WHERE wo.kind = 'visit_from' AND wo.ref_id = ${a}.id
  ORDER BY wo.user_id = ${a}.created_by DESC LIMIT 1), ${personOf('site_visits', a)})`;

/** One row. False when it does not exist, or is on a shared lead and not theirs to see: answer both the same way. */
export const canSeeWork = (viewer: Viewer, table: WorkTable, id: number) =>
  Boolean(get(`SELECT 1 AS x FROM ${table} x WHERE x.id = ? AND ${workSql(viewer, table, 'x')}`, id));

/** People who may be named to this person on any lead: the admins and their own managers. Neither is a colleague calling the customer. */
export const mayName = (userId: number, other: number) =>
  get<{ role: string }>('SELECT role FROM users WHERE id = ?', other)?.role === 'admin' || managerChain(userId).includes(other);

/**
 * SQL for a person's name: the name when visible, 'Office' otherwise, NULL when there is nobody. The admins and the viewer's own
 * managers keep their names, as on any other lead: a word that appears only on shared leads would mark them. So does whoever handed
 * the lead to the viewer or gave it to them: they are not working it now, and any other lead names them too.
 * So does anyone who has, and had, no part of their own on the lead (a site head who checked the customer in, a reviewer, the manager
 * of whoever handed it over): the row is one the viewer may read, so that person acted on the viewer's side, and is no colleague
 * calling the customer. 'Office' is only ever someone who has or had a part.
 * Someone the viewer read by name on this lead before that person got a part keeps the name ('activity_kept'): the only lines of theirs
 * the viewer can read are those old ones, and a name turning into 'Office' would say that the person works the customer now.
 */
export function personSql(viewer: Viewer, userAlias: string, leadExpr: string) {
  const people = workPeople(viewer);
  if (people === 'all') return `${userAlias}.name`;
  const u = `${userAlias}.id`;
  return `CASE WHEN ${u} IS NULL THEN NULL WHEN ${userAlias}.role = 'admin' OR ${u} IN (${ints(managerChain(viewer.id))})
      OR ${workOn(viewer, leadExpr, u)}
      OR NOT EXISTS (SELECT 1 FROM lead_members vm WHERE vm.lead_id = ${leadExpr} AND vm.user_id = ${u})
      OR ${knownSql(ints(people.users), leadExpr, u)}
      THEN ${userAlias}.name ELSE 'Office' END`;
}
/**
 * Person `u` handed the lead to one of `users` or gave it to them, has the lead one of them handed over, or they read `u` by name on it
 * before `u` got a part. Also anyone whose line was shown to them with a lead that moved ('activity_seen': whoever had it in between,
 * however many people that was), and anyone who got the lead after one of them handed it over, while it is away: any other lead names
 * them, and 'Office' there would mark the lead as shared.
 */
const knownSql = (users: string, leadExpr: string, u: string) => `(EXISTS (SELECT 1 FROM lead_members vm WHERE vm.lead_id = ${leadExpr} AND vm.user_id IN (${users})
        AND ((vm.added_by = ${u} AND vm.added_via IN ('handoff','handover','admin'))
          OR EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind IN ('part_from','presales','handed_to') AND wo.ref_id = vm.id AND wo.user_id = ${u})))
      OR EXISTS (SELECT 1 FROM lead_work_owner wo JOIN activities wk ON wk.id = wo.ref_id
        WHERE wo.kind IN ('activity_kept','activity_seen') AND wo.lead_id = ${leadExpr} AND wo.user_id IN (${users}) AND wk.actor_id = ${u})
      OR EXISTS (SELECT 1 FROM lead_members cg JOIN lead_members cq ON cq.lead_id = cg.lead_id AND cq.added_at >= cg.closed_at
        WHERE cg.lead_id = ${leadExpr} AND cg.user_id IN (${users}) AND cg.closed_reason = 'handed_over' AND cq.user_id = ${u}
          AND EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'part_from' AND wo.ref_id = cq.id)))`;

/**
 * An approval as this person may read it: an id would name the colleague who asked, or the manager of the colleague whose booking
 * closed this one. Every answer with an approval in it goes through here.
 */
export function shownApproval<T extends { lead_id: number; requested_by: number | null; reviewed_by: number | null }>(viewer: Viewer, a: T): T {
  if (viewer.role === 'admin' || !isShared(a.lead_id)) return a;
  // Someone with no part of their own (a site head, a reviewer) is named, as on any other lead. Not on a request the office closed
  // because a colleague booked: whoever approved that booking stays unnamed.
  const closedByBooking = (a as { note?: string }).note === CLOSED_NOTE;
  const known = (id: number | null, outsider: boolean) => (id != null && (seesPerson(viewer, id) || mayName(viewer.id, id) || (outsider && !memberOf(a.lead_id, id))) ? id : null);
  // Whoever asked is also named when their lines on this lead are: they gave the lead to the viewer, or were read by name before they got a part.
  const people = workPeople(viewer) as Exclude<WorkPeople, 'all'>;
  const asked = a.requested_by != null && Boolean(get(`SELECT 1 AS x WHERE ${knownSql(ints(people.users), ints([a.lead_id]), ints([a.requested_by]))}`));
  return { ...a, requested_by: asked ? a.requested_by : known(a.requested_by, true), reviewed_by: known(a.reviewed_by, !closedByBooking) };
}

/** The note on a request that was turned down because the lead closed for this person. See turnDownOthers. */
export const CLOSED_NOTE = 'This lead is closed.';

/** personSql for the host `h` of visit `v`. A person who handed the visit over reads their own name there, whoever has it now. */
export const visitHostSql = (viewer: Viewer, h: string, v: string) => {
  const people = workPeople(viewer);
  const name = personSql(viewer, h, `${v}.lead_id`);
  if (people === 'all' || !anyShared()) return name;
  return `CASE WHEN ${h}.id IN (${ints(people.users)}) THEN ${h}.name ELSE COALESCE((SELECT wu.name FROM lead_work_owner wo JOIN users wu ON wu.id = wo.user_id
    WHERE wo.kind = 'visit_from' AND wo.ref_id = ${v}.id AND wo.user_id IN (${ints(people.users)}) LIMIT 1), ${name}) END`;
};

// ---------- One person's own view of a lead ----------
/** Every column of `leads`, sorted by where a person's view takes it from. A column in none of these lists is NULL in the view. */
export const PART_COLUMNS = ['stage', 'lost_reason', 'project_id', 'temperature', 'temperature_set_by', 'temperature_set_at', 'temperature_note',
  'score', 'score_reason', 'score_factors', 'hot_at', 'labels', 'notes', 'last_disposition', 'first_response_at', 'last_activity_at', 'updated_at',
  'email', 'configuration', 'budget_lakhs', 'preferred_location', 'timeline', 'profile', 'kyc_pan_enc', 'kyc_aadhaar_last4', 'kyc_aadhaar_hash',
  'sla_warned', 'sla_alerted', 'sla_escalated', 'inactive_alerted'] as const;
/** Where a WhatsApp yes can come from without a member of staff typing it: the customer's own channels, by their fixed names. */
const CONSENT_CHANNELS = ['', 'Website enquiry form', 'Customer messaged first on WhatsApp', ...SOURCES].map((s) => `'${s.replace(/'/g, "''")}'`).join(',');
/** One of the consent columns as the person of part `m` may read it. See lead_consent_before in db.ts. */
function consentSql(column: string) {
  return `CASE WHEN EXISTS (SELECT 1 FROM lead_consent_before cb WHERE cb.lead_id = l.id)
      AND NOT EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.kind = 'consent' AND wo.ref_id = l.id AND wo.user_id = m.user_id)
    THEN (SELECT cb.${column} FROM lead_consent_before cb WHERE cb.lead_id = l.id) ELSE l.${column} END`;
}
/** Worked out for the person, with the SQL (parts `m`, leads `l`). */
export const WORKED_COLUMNS: Record<string, string> = {
  // After a hand-off the lead reads as on any other lead: the receiver has it, and the person who passed it on is the pre-sales, for both.
  owner_id: `CASE WHEN m.closed_reason = 'handed_over' THEN COALESCE(${ownerRow('handed_to', 'm.id')}, m.user_id) ELSE m.user_id END`,
  presales_id: `CASE WHEN m.closed_reason = 'handed_over' OR (SELECT wu.role FROM users wu WHERE wu.id = m.user_id) = 'telecaller' THEN m.user_id
    ELSE ${ownerRow('presales', 'm.id')} END`,
  do_not_contact: `CASE WHEN l.do_not_contact = 1 OR m.do_not_contact = 1 OR (m.status != 'active' AND (m.closed_reason != 'handed_over' OR ${SOLD_ELSEWHERE_SQL})) THEN 1 ELSE 0 END`,
  // A yes typed in by a colleague is not shown, and does not count for this person: they read what the lead said before it.
  ...Object.fromEntries(['wa_opt_in', 'wa_opt_in_at', 'wa_opted_out_at'].map((c) => [c, consentSql(c)])),
  // Anything else was typed by someone, who may be a colleague.
  wa_opt_in_source: `CASE WHEN ${consentSql('wa_opt_in_source')} IN (${CONSENT_CHANNELS}) THEN ${consentSql('wa_opt_in_source')} ELSE 'Confirmed' END`,
};
/** The same for jobs: always the person themself, and any part that is not active is stopped. */
const JOB_COLUMNS: Record<string, string> = {
  ...WORKED_COLUMNS, owner_id: 'm.user_id', do_not_contact: `CASE WHEN l.do_not_contact = 1 OR m.do_not_contact = 1 OR m.status != 'active' THEN 1 ELSE 0 END`,
};
/** A part the person closed themself still works like a lead of their own on their screens. */
const SEEN_STATUS = `CASE WHEN m.status = 'closed' AND m.closed_reason IN ${OWN_REASONS} THEN 'active' ELSE m.status END`;
/** Only for the main person, who owns the WhatsApp chat. Everyone else gets this value instead. */
export const CHAT_COLUMNS: Record<string, string> = {
  unread_count: '0', last_message_at: 'NULL', last_inbound_at: 'NULL', wa_number_id: 'NULL', sentiment: `''`, intent: `''`, language: `''`,
  bot_state: `''`, bot_tries: '0', drip_count: '0',
};
/** Facts about the customer, the same for everyone on the lead. */
export const SAME_COLUMNS = ['id', 'name', 'phone', 'source', 'utm_source', 'utm_campaign', 'adset', 'ad', 'form_name',
  'created_at', 'deleted_at', 'merged_into', 'call_list_id', 'enquired_at', 'partner_id'] as const;

let leadColumns: string[] = [];
const leadTypes = new Map<string, string>();
function columnsOfLeads() {
  if (leadColumns.length) return leadColumns;
  const rows = all<{ name: string; type: string }>('PRAGMA table_info(leads)');
  for (const c of rows) leadTypes.set(c.name, /INT/i.test(c.type) ? 'INTEGER' : /REAL|FLOA|DOUB/i.test(c.type) ? 'REAL' : /CHAR|CLOB|TEXT/i.test(c.type) ? 'TEXT' : '');
  return (leadColumns = rows.map((c) => c.name));
}
/**
 * A worked-out value under the type its column has in `leads`. Without it a CASE has no type, and a text parameter (an id from the
 * address of a page) would match the number on a lead with one owner but never on a shared one.
 */
const typed = (c: string, sql: string) => (leadTypes.get(c) ? `CAST(${sql} AS ${leadTypes.get(c)})` : sql);

/**
 * A chat column for `users`, who include the main person now. When messages are hidden from them because someone else was the main
 * person then ('chat' rows, see endChat), the times come from what they can read, and the rest starts empty until the chat goes on.
 */
function chatColumn(c: string, users: string) {
  const mine = `FROM wa_messages wb WHERE wb.lead_id = l.id AND ${notElsewhere('wb', users)}`;
  const nothingHidden = `NOT EXISTS (SELECT 1 FROM lead_work_owner wo WHERE wo.lead_id = l.id AND wo.kind = 'chat' AND wo.user_id NOT IN (${users}))`;
  const wentOn = `EXISTS (SELECT 1 ${mine} AND wb.id > (SELECT MAX(wo.ref_id) FROM lead_work_owner wo WHERE wo.lead_id = l.id AND wo.kind = 'chat_end'))`;
  const own = c === 'last_message_at' ? `(SELECT MAX(wb.created_at) ${mine})` : c === 'last_inbound_at' ? `(SELECT MAX(wb.created_at) ${mine} AND wb.direction = 'in')` : CHAT_COLUMNS[c];
  // An earlier customer message has its own time; every other column is right again as soon as the chat goes on.
  return `CASE WHEN ${nothingHidden}${c === 'last_inbound_at' ? '' : ` OR ${wentOn}`} THEN l.${c} ELSE ${own} END`;
}

/** The lead as the person of part `m` has it. `users`: whose chat it may show, as SQL. Only the main person has one. */
function partColumns(users: string, worked: Record<string, string>) {
  const chat = `l.owner_id IN (${users})`;
  return columnsOfLeads().map((c) => {
    if ((PART_COLUMNS as readonly string[]).includes(c)) return `m.${c} AS ${c}`;
    if ((SAME_COLUMNS as readonly string[]).includes(c)) return `l.${c} AS ${c}`;
    if (worked[c]) return `${typed(c, worked[c])} AS ${c}`;
    // The count of unread messages starts again with each main person (see endChat), so it is always theirs.
    if (CHAT_COLUMNS[c]) return `${typed(c, `CASE WHEN ${chat} THEN ${c === 'unread_count' ? `l.${c}` : chatColumn(c, users)} ELSE ${CHAT_COLUMNS[c]} END`)} AS ${c}`;
    return `NULL AS ${c}`;
  }).join(', ');
}

/** SQL on lead_members `a`: the parts this viewer may open. */
function visibleParts(v: Viewer, people: Exclude<WorkPeople, 'all'>, a: string) {
  if (scopeOf(v) === 'bookings') {
    const booked = v.project_ids.length
      ? ` OR (${a}.stage = 'Booked' AND EXISTS (SELECT 1 FROM bookings bm JOIN units pm ON pm.id = bm.unit_id WHERE bm.lead_id = ${a}.lead_id AND pm.project_id IN (${ints(v.project_ids)})))` : '';
    return `(${a}.user_id = ${ints([v.id])}${booked})`;
  }
  const byProject = people.projects.length ? ` OR ${a}.project_id IN (${ints(people.projects)})` : '';
  return `(${a}.user_id IN (${ints(people.users)})${byProject})`;
}

/**
 * Use instead of leadScope(): `FROM ${v.from} l ... WHERE ${v.sql}`. The person's scope is already inside `from`, params is always [].
 * On a shared lead each column holds the viewer's own value under its usual name; a manager without a part of their own
 * gets the part of someone under them that moved last. Also carries shared, part_id, part_status and given_at.
 */
export function leadView(viewer: Viewer): { from: string; sql: 'l.deleted_at IS NULL'; params: number[] } {
  const sql = 'l.deleted_at IS NULL' as const;
  const people = workPeople(viewer);
  if (people === 'all') {
    return { from: `(SELECT l0.*, ${sharedSql('l0.id')} AS shared, NULL AS part_id, NULL AS part_status, l0.created_at AS given_at FROM leads l0)`, sql, params: [] };
  }
  const scope = rawLeadScope(viewer as SessionUser);
  const values = [...scope.params];
  const scoped = scope.sql.replace(/\?/g, () => ints([values.shift()!]));
  const some = anyShared();
  const own = `SELECT ${columnsOfLeads().map((c) => `l.${c}`).join(', ')}, 0 AS shared, NULL AS part_id, NULL AS part_status, l.created_at AS given_at
    FROM leads l WHERE ${scoped}${some ? ` AND NOT ${sharedSql('l.id')}` : ''}`;
  if (!some) return { from: `(${own})`, sql, params: [] };
  const onlySelf = people.users.length === 1 && !people.projects.length && scopeOf(viewer) !== 'bookings';
  const best = onlySelf ? '' : ` AND m.id = (SELECT vm.id FROM lead_members vm WHERE vm.lead_id = m.lead_id AND vm.status != 'removed' AND ${visibleParts(viewer, people, 'vm')}
      ORDER BY vm.user_id = ${ints([viewer.id])} DESC, vm.status = 'active' DESC, vm.last_activity_at DESC, vm.id LIMIT 1)`;
  return {
    from: `(${own} UNION ALL SELECT ${partColumns(ints(people.users), WORKED_COLUMNS)}, 1 AS shared, m.id AS part_id, CAST(${SEEN_STATUS} AS TEXT) AS part_status, m.added_at AS given_at
      FROM lead_members m JOIN leads l ON l.id = m.lead_id
      WHERE l.deleted_at IS NULL AND m.status != 'removed' AND ${visibleParts(viewer, people, 'm')}${best})`,
    sql, params: [],
  };
}

/** One lead with the viewer's own values. 404 when they may not see it, so ids cannot be probed. */
export function viewLead(viewer: SessionUser, leadId: number): any {
  const v = leadView(viewer);
  const lead = get<any>(`SELECT l.* FROM ${v.from} l WHERE l.id = ? AND ${v.sql}`, leadId);
  if (!lead) throw new HttpError(404, 'Lead not found.');
  return lead;
}

/** viewLead, for working the lead: some roles may look but not work. */
export function workLead(viewer: SessionUser, leadId: number): any {
  const lead = viewLead(viewer, leadId);
  if (isViewOnly(viewer.role)) throw new HttpError(403, 'Your role can view this customer but not work the lead.');
  return lead;
}

/**
 * For jobs, never for a request: the lead as one person has it (same fields as viewLead). A single-owner lead comes back as
 * stored. A closed or removed part comes back with do_not_contact = 1, so a job that forgets to check stops there.
 */
export function partLead(leadId: number, userId: number): any | undefined {
  if (!isShared(leadId)) return get<any>('SELECT * FROM leads WHERE id = ?', leadId);
  return get<any>(
    `SELECT ${partColumns('m.user_id', JOB_COLUMNS)}, 1 AS shared, m.id AS part_id, m.status AS part_status, m.added_at AS given_at
     FROM lead_members m JOIN leads l ON l.id = m.lead_id WHERE m.lead_id = ? AND m.user_id = ?`, leadId, userId,
  );
}

// ---------- Counting per person ----------
/**
 * One row per lead and person, shared or not, used as `FROM ${LEAD_PEOPLE_SQL} lp`: lead_id, user_id, project_id, stage, temperature,
 * given_at, first_response_at, last_activity_at, source, call_list_id, status.
 */
export const LEAD_PEOPLE_SQL = `(SELECT l.id AS lead_id, l.owner_id AS user_id, l.project_id, l.stage, l.temperature, l.created_at AS given_at, l.first_response_at,
    l.last_activity_at, l.source, l.call_list_id, 'active' AS status
  FROM leads l WHERE l.deleted_at IS NULL AND l.owner_id IS NOT NULL AND NOT ${sharedSql('l.id')}
  UNION ALL SELECT m.lead_id, m.user_id, m.project_id, m.stage, m.temperature, m.added_at, m.first_response_at,
    m.last_activity_at, l.source, l.call_list_id, m.status
  FROM lead_members m JOIN leads l ON l.id = m.lead_id WHERE l.deleted_at IS NULL AND m.status != 'removed')`;

/**
 * Who a booking counts for (sales credit). Needs bookings `b` and leads `l` (raw). On a shared lead that is whoever was credited when
 * it was approved: a booked lead that moves on inside its chain takes the booking row along ('booking', see carryWork and returnWork),
 * and the credit stays behind in a row of its own ('booking_credit').
 */
export const BOOKING_PERSON_SQL = `CAST(CASE WHEN ${sharedSql('b.lead_id')} THEN COALESCE(${ownerRow('booking_credit', 'b.id')}, ${ownerRow('booking', 'b.id')}) ELSE l.owner_id END AS INTEGER)`;
/** Who has the booked lead now: the buyer's contact, and who hears about its payments. Needs bookings `b` and leads `l` (raw). */
export const BOOKING_HOLDER_SQL = `CAST(CASE WHEN ${sharedSql('b.lead_id')} THEN COALESCE((SELECT hh.user_id FROM lead_members hg JOIN lead_members hh ON ${chainLinkSql('hg', 'hh')}
  WHERE hg.lead_id = b.lead_id AND hg.user_id = ${ownerRow('booking', 'b.id')} LIMIT 1), ${ownerRow('booking', 'b.id')}) ELSE l.owner_id END AS INTEGER)`;

/**
 * Leaves out follow-ups of a closed or removed part. For jobs, counts per person and admins. Needs a tasks alias.
 * A follow-up stays with who set it when the lead is handed over, as on any other lead, so those are still due: once, for that person.
 */
export const liveTaskSql = (alias: string) =>
  `NOT EXISTS (SELECT 1 FROM lead_members lt WHERE lt.lead_id = ${alias}.lead_id AND lt.user_id = ${alias}.owner_id AND lt.status != 'active'
    AND NOT (lt.status = 'closed' AND lt.closed_reason = 'handed_over' AND lt.do_not_contact = 0))`;

/**
 * The follow-ups a person's own screens list. Marking a lead do not contact, or handing it over, leaves its follow-ups in the lists
 * on any other lead, so it does here too. Only a part the office closed loses them. Always together with workSql.
 */
export const listedTaskSql = (viewer: Pick<Viewer, 'role'>, alias: string) => (viewer.role === 'admin' ? liveTaskSql(alias) : keptTaskSql(alias));
export const keptTaskSql = (alias: string) => (
  `NOT EXISTS (SELECT 1 FROM lead_members lt WHERE lt.lead_id = ${alias}.lead_id AND lt.user_id = ${alias}.owner_id AND lt.status != 'active' AND lt.closed_reason NOT IN ${OWN_REASONS})`);

// ---------- Silent limits: only ever the order of the calling queue, never a refusal or a word on screen ----------
/** A call started from the app and still waiting for its result counts as going on for this long. */
const OPEN_CALL_MINUTES = 15;
const DAY_MS = 86_400_000;
const IST_MS = 330 * 60_000;
const stamp = (ms: number) => new Date(ms).toISOString().slice(0, 19).replace('T', ' ');
const msOf = (at: string) => Date.parse(`${at.replace(' ', 'T').slice(0, 19)}Z`);
/** When today began in India, in milliseconds. */
const indiaDayStart = () => Math.floor((Date.now() + IST_MS) / DAY_MS) * DAY_MS - IST_MS;

/** Calls on a lead since a time: company-phone calls that went out or were answered, plus CRM calls no phone reported. */
const callCountSql = (lead: string, since: string) => `((SELECT COUNT(*) FROM phone_calls hp WHERE hp.lead_id = ${lead} AND hp.deleted_at IS NULL
    AND (hp.type = 'outgoing' OR hp.answered = 1) AND datetime(hp.started_at) >= '${since}')
  + (SELECT COUNT(*) FROM calls hc WHERE hc.lead_id = ${lead} AND hc.created_at >= '${since}' AND NOT EXISTS (SELECT 1 FROM phone_calls hp WHERE hp.call_id = hc.id)))`;

/** Every call on a lead, from the three places calls are kept: user_id, at. */
const callTimes = (leadId: number) => all<{ user_id: number; at: string }>(
  `SELECT user_id, created_at AS at FROM calls WHERE lead_id = ?
   UNION ALL SELECT user_id, datetime(started_at) FROM phone_calls WHERE lead_id = ? AND deleted_at IS NULL AND (type = 'outgoing' OR answered = 1)
   UNION ALL SELECT actor_id, created_at FROM activities WHERE lead_id = ? AND type = 'call' AND hidden_at IS NULL AND actor_id IS NOT NULL
   ORDER BY at DESC`, leadId, leadId, leadId,
);
const callsToday = (leadId: number) => get<{ n: number }>(`SELECT ${callCountSql(String(ints([leadId])), stamp(indiaDayStart()))} AS n`)!.n;

/** When this person may be offered or reminded about the customer again, or null when now is fine. Server use only, never an answer to a caller. */
export function heldUntil(leadId: number, userId: number): string | null {
  if (!isShared(leadId)) return null;
  const rules = sharedRules();
  const until: number[] = [];
  const ongoing = get<{ at: string | null }>(
    'SELECT MAX(created_at) AS at FROM calls WHERE lead_id = ? AND user_id != ? AND pending = 1 AND created_at >= ?', leadId, userId, minutesFromNow(-OPEN_CALL_MINUTES),
  )?.at;
  if (ongoing) until.push(msOf(ongoing) + OPEN_CALL_MINUTES * 60_000);
  const last = rules.gap_minutes ? callTimes(leadId).find((c) => c.user_id !== userId) : undefined;
  if (last) until.push(msOf(last.at) + rules.gap_minutes * 60_000);
  if (rules.daily_limit && callsToday(leadId) >= rules.daily_limit) until.push(indiaDayStart() + DAY_MS);
  const latest = Math.max(0, ...until.filter(Number.isFinite));
  return latest > Date.now() ? stamp(latest) : null;
}

export interface ClockCall { user_id: number | null; at: string; kind: 'call' | 'phone' | 'line'; listed: number; pending: number }
/**
 * heldUntil for many parts in one pass of a job: the calls of all these shared leads are read in one go and the rules once, so a pass
 * over hundreds of parts does not ask the database about each of them. Gives the same answers as heldUntil. `calls`: every call on a
 * lead, from the three places calls are kept; `listed` marks the ones the daily limit counts.
 */
export function callClocks(leadIds: readonly number[]) {
  const rules = sharedRules();
  const ids = JSON.stringify([...new Set(leadIds)]);
  const these = '(SELECT value FROM json_each(?))';
  const byLead = new Map<number, ClockCall[]>();
  if (leadIds.length) {
    for (const { lead_id, ...c } of all<ClockCall & { lead_id: number }>(
      `SELECT c.lead_id, c.user_id, c.created_at AS at, 'call' AS kind, NOT EXISTS (SELECT 1 FROM phone_calls p WHERE p.call_id = c.id) AS listed, c.pending FROM calls c WHERE c.lead_id IN ${these}
       UNION ALL SELECT lead_id, user_id, datetime(started_at), 'phone', 1, 0 FROM phone_calls WHERE lead_id IN ${these} AND deleted_at IS NULL AND (type = 'outgoing' OR answered = 1)
       UNION ALL SELECT lead_id, actor_id, created_at, 'line', 0, 0 FROM activities WHERE lead_id IN ${these} AND type = 'call' AND hidden_at IS NULL AND actor_id IS NOT NULL`, ids, ids, ids,
    )) (byLead.get(lead_id) ?? byLead.set(lead_id, []).get(lead_id)!).push(c);
  }
  const calls = (leadId: number) => byLead.get(leadId) ?? [];
  const held = (leadId: number, userId: number): string | null => {
    const rows = calls(leadId);
    if (!rows.length) return null;
    const until: number[] = [];
    const openSince = minutesFromNow(-OPEN_CALL_MINUTES);
    const others = rows.filter((c) => c.user_id !== userId);
    const ongoing = others.filter((c) => c.kind === 'call' && c.pending === 1 && c.at >= openSince).map((c) => c.at).sort().at(-1);
    if (ongoing) until.push(msOf(ongoing) + OPEN_CALL_MINUTES * 60_000);
    const last = rules.gap_minutes ? others.map((c) => c.at).sort().at(-1) : undefined;
    if (last) until.push(msOf(last) + rules.gap_minutes * 60_000);
    const today = stamp(indiaDayStart());
    if (rules.daily_limit && rows.filter((c) => c.listed && c.kind !== 'line' && c.at >= today).length >= rules.daily_limit) until.push(indiaDayStart() + DAY_MS);
    const latest = Math.max(0, ...until.filter(Number.isFinite));
    return latest > Date.now() ? stamp(latest) : null;
  };
  return { rules, calls, heldUntil: held };
}

/** 1 when the lead should wait at the end of this person's queue. Needs a leadView `l`. No parameters. */
export function heldSql(userId: number): string {
  const rules = sharedRules();
  const U = ints([userId]);
  const since = minutesFromNow(-rules.gap_minutes);
  const why = [`EXISTS (SELECT 1 FROM calls hc WHERE hc.lead_id = l.id AND hc.user_id != ${U} AND hc.pending = 1 AND hc.created_at >= '${minutesFromNow(-OPEN_CALL_MINUTES)}')`];
  if (rules.gap_minutes) {
    why.push(`EXISTS (SELECT 1 FROM calls hc WHERE hc.lead_id = l.id AND hc.user_id != ${U} AND hc.created_at > '${since}')`,
      `EXISTS (SELECT 1 FROM phone_calls hp WHERE hp.lead_id = l.id AND hp.user_id != ${U} AND hp.deleted_at IS NULL AND (hp.type = 'outgoing' OR hp.answered = 1) AND datetime(hp.started_at) > '${since}')`,
      `EXISTS (SELECT 1 FROM activities ha WHERE ha.lead_id = l.id AND ha.type = 'call' AND ha.hidden_at IS NULL AND ha.actor_id IS NOT NULL AND ha.actor_id != ${U} AND ha.created_at > '${since}')`);
  }
  if (rules.daily_limit) why.push(`${callCountSql('l.id', stamp(indiaDayStart()))} >= ${rules.daily_limit}`);
  return `(CASE WHEN l.shared = 1 AND (${why.join(' OR ')}) THEN 1 ELSE 0 END)`;
}

export interface SharedSafety { gap_minutes: number; daily_limit: number; calls_today: number; last_call_at: string | null; last_caller: string | null; next_free_at: string | null }

/** The limits as they stand on one lead. For the admin's page only. */
export function safetyOf(leadId: number): SharedSafety {
  const rules = sharedRules();
  const today = callsToday(leadId);
  const last = callTimes(leadId)[0];
  const free = Math.max(last && rules.gap_minutes ? msOf(last.at) + rules.gap_minutes * 60_000 : 0, rules.daily_limit && today >= rules.daily_limit ? indiaDayStart() + DAY_MS : 0);
  return {
    gap_minutes: rules.gap_minutes, daily_limit: rules.daily_limit, calls_today: today,
    last_call_at: last?.at ?? null, last_caller: last ? get<{ name: string }>('SELECT name FROM users WHERE id = ?', last.user_id)?.name ?? null : null,
    next_free_at: free > Date.now() ? stamp(free) : null,
  };
}
