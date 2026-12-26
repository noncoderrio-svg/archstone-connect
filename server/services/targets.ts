// Monthly targets measured on each role's own work, the capped "target met" score, and the telecaller ranking.
import { GOALS, ROLE_GOALS, targetMet, type GoalKey, type Role } from '../../shared/domain.ts';
import { all, get } from '../db.ts';
import { teamOf } from './hierarchy.ts';
import { partnerOfPeopleSql } from './partnerClaims.ts';
import { BOOKING_PERSON_SQL, anyShared, chainLinkSql, ints, personOf, sharedSql, visitBookerSql } from './sharedLeads.ts';

export const currentMonth = () => new Date(Date.now() + 5.5 * 3600000).toISOString().slice(0, 7);
/** Midnight on the 1st of a month in India, written as the matching stored UTC time (the evening before, 18:30). */
export const monthStart = (month: string) => {
  const [y, m] = month.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, 1) - 330 * 60000).toISOString().slice(0, 19).replace('T', ' ');
};
const n = (sql: string, ...p: (string | number)[]) => Number(get<{ n: number }>(sql, ...p)?.n ?? 0);
const inList = (ids: number[]) => (ids.length ? ids.join(',') : 'NULL');

/** Visits that happened: checked in or completed. */
const DONE_VISIT = `v.status IN ('Checked In','Completed')`;
/**
 * Credit for a telecaller, as SQL with no parameters: a lead they own directly, or one they qualified and passed on. On a shared
 * lead only the person who did it (`person`) counts: who booked the visit, whose booking it is, or whose stage changed.
 */
export function creditSql(userId: number, person: string) {
  const id = ints([userId]);
  const own = `(l.owner_id = ${id} OR l.presales_id = ${id})`;
  return anyShared() ? `(CASE WHEN ${sharedSql('l.id')} THEN ${person} = ${id} ELSE ${own} END)` : own;
}
/**
 * A stage line (`a`, leads `l`). On a shared lead also a line that reached them with a lead that moved to them, or that is on the
 * other end of their hand-off chain ('activity_seen'), while they still have the lead: any other lead credits its owner and its
 * pre-sales for every such line on it, and nobody who no longer has it.
 */
export const stageCredit = (userId: number) => {
  const id = ints([userId]);
  const theirs = `(${personOf('activities', 'a')} = ${id} OR EXISTS (SELECT 1 FROM lead_work_owner so WHERE so.kind = 'activity_seen' AND so.ref_id = a.id AND so.user_id = ${id}))
    AND EXISTS (SELECT 1 FROM lead_members sp WHERE sp.lead_id = l.id AND sp.user_id = ${id} AND sp.status != 'removed')`;
  return anyShared() ? `(CASE WHEN ${sharedSql('l.id')} THEN ${theirs} ELSE (l.owner_id = ${id} OR l.presales_id = ${id}) END)` : creditSql(userId, 'a.actor_id');
};
/**
 * A telecaller's credit for a visit (`v`, leads `l`). On a shared lead: they booked it, or it is theirs now and whoever booked it was
 * no telecaller (their manager, while holding the lead before giving it back): any other lead credits its owner for that visit too.
 * Or it was booked on the lead they handed over, for whoever has it now: any other lead credits its pre-sales for that visit.
 */
export const visitCredit = (userId: number) => {
  const id = ints([userId]);
  const booker = visitBookerSql('v');
  const handedOn = `EXISTS (SELECT 1 FROM lead_members cg JOIN lead_members cq ON ${chainLinkSql('cg', 'cq')}
    WHERE cg.lead_id = v.lead_id AND cg.user_id = ${id} AND cq.user_id = ${personOf('site_visits', 'v')} AND v.created_at >= cg.closed_at)`;
  const theirs = `(${booker} = ${id} OR (${personOf('site_visits', 'v')} = ${id} AND (SELECT bu.role FROM users bu WHERE bu.id = ${booker}) != 'telecaller') OR ${handedOn})`;
  return anyShared() ? `(CASE WHEN ${sharedSql('l.id')} THEN ${theirs} ELSE (l.owner_id = ${id} OR l.presales_id = ${id}) END)` : creditSql(userId, booker);
};
export const bookingCredit = (userId: number) => creditSql(userId, BOOKING_PERSON_SQL);

/** Who a visit (`v`) counts for: its host, and on a shared lead the person who booked it. */
export const visitPersonSql = () => (anyShared() ? `CASE WHEN ${sharedSql('v.lead_id')} THEN ${visitBookerSql('v')} ELSE v.host_id END` : 'v.host_id');
/**
 * What a partner brought in counts for the partner's manager. On a shared lead only when they or their own people did it, the same as on
 * the partner pages: a number that moves there for someone else's work would tell of it. Needs leads `l`.
 */
const partnerCredit = (userId: number, person: string) => (anyShared() ? `AND (NOT ${sharedSql('l.id')} OR ${person} IN (${ints([userId, ...teamOf(userId)])}))` : '');
/**
 * Visits (`v`) this person hosted or booked. On a shared lead only the ones that are theirs, and the ones they booked themself for
 * someone else's part (a manager on a lead of their team): the credit any other lead gives them. Nobody gets credit for a visit a
 * colleague booked.
 */
export const ownVisitSql = (userId: number) => {
  const id = ints([userId]);
  const own = `(v.host_id = ${id} OR v.created_by = ${id})`;
  return anyShared() ? `(CASE WHEN ${sharedSql('v.lead_id')} THEN (${visitBookerSql('v')} = ${id} OR v.created_by = ${id}) ELSE ${own} END)` : own;
};
/** The project of a lead (`l`) as `person` has it: their own on a shared lead. */
export const projectOfSql = (person: string) => (anyShared()
  ? `CASE WHEN ${sharedSql('l.id')} THEN (SELECT mp.project_id FROM lead_members mp WHERE mp.lead_id = l.id AND mp.user_id = ${person}) ELSE l.project_id END` : 'l.project_id');

/** What a person did this month, for each goal their role is measured on. */
export function goalActuals(user: { id: number; role: string; project_ids: number[] }, month = currentMonth()): Partial<Record<GoalKey, number>> {
  const start = monthStart(month);
  const id = user.id;
  const projects = inList(user.project_ids);
  const out: Partial<Record<GoalKey, number>> = {};
  for (const key of ROLE_GOALS[user.role as Role] ?? []) {
    out[key] = actual(key);
  }
  return out;

  function actual(key: GoalKey): number {
    switch (key) {
      case 'calls':
        return n(`SELECT COUNT(*) n FROM activities WHERE actor_id = ? AND type = 'call' AND created_at >= ?`, id, start);
      case 'qualified':
        return n(
          `SELECT COUNT(DISTINCT a.lead_id) n FROM activities a JOIN leads l ON l.id = a.lead_id
           WHERE a.type = 'stage' AND a.title LIKE '%→ Qualified' AND a.created_at >= ? AND ${stageCredit(id)}`,
          start,
        );
      case 'visits':
        if (user.role === 'site_head') return n(`SELECT COUNT(*) n FROM site_visits v WHERE ${DONE_VISIT} AND v.scheduled_at >= ? AND v.project_id IN (${projects})`, start);
        if (user.role === 'telecaller') {
          return n(`SELECT COUNT(*) n FROM site_visits v JOIN leads l ON l.id = v.lead_id WHERE ${DONE_VISIT} AND v.scheduled_at >= ? AND ${visitCredit(id)}`, start);
        }
        return n(`SELECT COUNT(*) n FROM site_visits v WHERE ${ownVisitSql(id)} AND ${DONE_VISIT} AND v.scheduled_at >= ?`, start);
      case 'bookings':
        if (user.role === 'site_head') {
          return n(`SELECT COUNT(*) n FROM bookings b JOIN units u ON u.id = b.unit_id WHERE b.status = 'active' AND b.created_at >= ? AND u.project_id IN (${projects})`, start);
        }
        return n(`SELECT COUNT(*) n FROM bookings b JOIN leads l ON l.id = b.lead_id WHERE b.status = 'active' AND b.created_at >= ? AND ${bookingCredit(id)}`, start);
      case 'partner_contacts':
        return n(`SELECT COUNT(*) n FROM partner_contacts WHERE user_id = ? AND created_at >= ?`, id, start);
      case 'partner_visits':
        return n(
          `SELECT COUNT(*) n FROM site_visits v JOIN leads l ON l.id = v.lead_id JOIN partners x ON x.id = ${partnerOfPeopleSql([id, ...teamOf(id)])}
           WHERE x.manager_id = ? AND ${DONE_VISIT} AND v.scheduled_at >= ? ${partnerCredit(id, visitBookerSql('v'))}`,
          id, start,
        );
      case 'partner_bookings':
        return n(
          `SELECT COUNT(*) n FROM bookings b JOIN leads l ON l.id = b.lead_id JOIN partners x ON x.id = ${partnerOfPeopleSql([id, ...teamOf(id)])}
           WHERE x.manager_id = ? AND b.status = 'active' AND b.created_at >= ? ${partnerCredit(id, BOOKING_PERSON_SQL)}`,
          id, start,
        );
      case 'payment_followups':
        return n(`SELECT COUNT(*) n FROM payment_followups WHERE user_id = ? AND created_at >= ?`, id, start);
      case 'collected_lakhs':
        return Math.round(Number(get<{ v: number }>(
          `SELECT COALESCE(SUM(p.amount_lakhs), 0) v FROM payments p JOIN bookings b ON b.id = p.booking_id JOIN units u ON u.id = b.unit_id
           WHERE p.paid_at >= ? AND u.project_id IN (${projects})`,
          start,
        )!.v) * 100) / 100;
    }
  }
}

/** The goals set for a month. Targets saved before goals existed only had calls, visits and bookings. */
export function targetFor(userId: number, month = currentMonth()): Partial<Record<GoalKey, number>> {
  const row = get<any>('SELECT calls, visits, bookings, goals FROM targets WHERE user_id = ? AND month = ?', userId, month);
  if (!row) return {};
  const goals = JSON.parse(row.goals || '{}');
  if (Object.keys(goals).length) return goals;
  return { calls: row.calls, visits: row.visits, bookings: row.bookings };
}

/** Each goal with its target, what was done and progress; and the overall score. No target set means no score. */
export function roleTargets(user: { id: number; role: string; project_ids: number[] }, month = currentMonth()) {
  const target = targetFor(user.id, month);
  const done = goalActuals(user, month);
  const goals = (ROLE_GOALS[user.role as Role] ?? []).map((key) => {
    const t = Number(target[key] ?? 0);
    const a = Number(done[key] ?? 0);
    return { key, label: GOALS[key].label, unit: ('unit' in GOALS[key] ? GOALS[key].unit : '') as string, target: t, actual: a, progress: t > 0 ? Math.min(100, Math.round((a / t) * 100)) : null };
  });
  return { month, goals, score: targetMet(goals) };
}

export const projectIdsOf = (userId: number) => all<{ project_id: number }>('SELECT project_id FROM user_projects WHERE user_id = ?', userId).map((r) => r.project_id);

/**
 * Telecallers this month, ranked by bookings, then site visits, then qualified leads, then calls.
 * A telecaller gets credit for leads they own and for leads they passed on.
 * With projects, only leads on those projects count. On a shared lead that is the person's own project.
 */
export function topTelecallers(projectIds: number[] | null, limit = 5) {
  const start = monthStart(currentMonth());
  const onProjects = (userId: number) => (projectIds ? `AND ${projectOfSql(String(ints([userId])))} IN (${inList(projectIds)})` : '');
  const people = all<{ id: number; name: string }>(`SELECT id, name FROM users WHERE role = 'telecaller' AND status = 'active'`);
  return people.map((p) => ({
    ...p,
    bookings: n(`SELECT COUNT(*) n FROM bookings b JOIN leads l ON l.id = b.lead_id WHERE b.status = 'active' AND b.created_at >= ? AND ${bookingCredit(p.id)} ${onProjects(p.id)}`, start),
    visits: n(`SELECT COUNT(*) n FROM site_visits v JOIN leads l ON l.id = v.lead_id WHERE ${DONE_VISIT} AND v.scheduled_at >= ? AND ${visitCredit(p.id)} ${onProjects(p.id)}`, start),
    qualified: n(
      `SELECT COUNT(DISTINCT a.lead_id) n FROM activities a JOIN leads l ON l.id = a.lead_id
       WHERE a.type = 'stage' AND a.title LIKE '%→ Qualified' AND a.created_at >= ? AND ${stageCredit(p.id)} ${onProjects(p.id)}`,
      start,
    ),
    calls: n(`SELECT COUNT(*) n FROM activities a JOIN leads l ON l.id = a.lead_id WHERE a.actor_id = ? AND a.type = 'call' AND a.created_at >= ? ${onProjects(p.id)}`, p.id, start),
  }))
    .filter((p) => p.bookings || p.visits || p.qualified || p.calls)
    .sort((a, b) => b.bookings - a.bookings || b.visits - a.visits || b.qualified - a.qualified || b.calls - a.calls || a.name.localeCompare(b.name))
    .slice(0, limit);
}
