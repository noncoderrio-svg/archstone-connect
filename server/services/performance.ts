import { LEAD_ROLES, isManager } from '../../shared/domain.ts';
import type { SessionUser } from '../auth.ts';
import { projectIdsOf, projectOfSql, roleTargets, visitPersonSql } from './targets.ts';
import { all, nowIso } from '../db.ts';
import { teamOf } from './hierarchy.ts';
import { BOOKING_PERSON_SQL, LEAD_PEOPLE_SQL, keptTaskSql } from './sharedLeads.ts';
import { istDayStart } from './phoneCalls.ts';

/** A follow-up finished within this many minutes of its time still counts as on time. */
const GRACE_MINUTES = 30;

const percent = (part: number, whole: number) => (whole ? Math.round((part / whole) * 100) : null);

/** Under 15 minutes is excellent. An hour is fair. Anything slower scores low. */
const responsePoints = (minutes: number | null) => (minutes == null ? null : minutes <= 15 ? 100 : minutes <= 60 ? 60 : 20);

/** Half follow-up discipline, a quarter call connects, a quarter response speed. Missing parts are left out. */
export function activityScore(onTime: number | null, connect: number | null, response: number | null) {
  // Response speed alone is not enough to judge someone with no follow-ups or calls.
  if (onTime == null && connect == null) return null;
  const parts = [[onTime, 50], [connect, 25], [response, 25]].filter(([value]) => value != null) as [number, number][];
  const weight = parts.reduce((sum, [, w]) => sum + w, 0);
  return weight ? Math.round(parts.reduce((sum, [value, w]) => sum + value * w, 0) / weight) : null;
}


/** Who this person may compare. Sales staff and telecallers see only themselves. */
export function visibleAgents(user: SessionUser, q: Record<string, string>) {
  const where = [`u.status = 'active'`, `u.role IN (${LEAD_ROLES.map((r) => `'${r}'`).join(',')})`];
  const params: (string | number)[] = [];
  if (!isManager(user.role)) {
    where.push('u.id = ?');
    params.push(user.id);
  } else {
    const reports = user.role === 'admin' ? [] : teamOf(user.id);
    if (reports.length || user.role === 'sourcing_manager' || user.role === 'closing_manager') {
      const people = [user.id, ...reports];
      where.push(`u.id IN (${people.map(() => '?').join(',')})`);
      params.push(...people);
    } else if (user.role === 'site_head') {
      where.push('u.id IN (SELECT a.user_id FROM user_projects a JOIN user_projects b ON a.project_id = b.project_id WHERE b.user_id = ?)');
      params.push(user.id);
    }
    if (q.owner) { where.push('u.id = ?'); params.push(q.owner); }
    if (q.role) { where.push('u.role = ?'); params.push(q.role); }
    if (q.team) { where.push('u.team = ?'); params.push(q.team); }
  }
  return all<any>(`SELECT u.id, u.name, u.role, u.team FROM users u WHERE ${where.join(' AND ')} ORDER BY u.name`, ...params);
}

export function agentPerformance(user: SessionUser, q: Record<string, string>) {
  // With no dates given, the last 30 India days ending tonight: the same as the Performance page's "Last 30 days".
  const istMoment = (offsetDays: number) => Date.parse(`${istDayStart(offsetDays).replace(' ', 'T')}Z`);
  const from = q.created_from || new Date(istMoment(-29)).toISOString();
  const to = q.created_to || new Date(istMoment(1) - 1).toISOString();
  const project = Number(q.project) || 0;
  /** Leads not deleted, on the chosen project. On a shared lead that is the project of the person counted. */
  const leadFilter = (person: string) => `l.deleted_at IS NULL AND (? = 0 OR ${project ? projectOfSql(person) : 'l.project_id'} = ?)`;
  const inRange = (column: string) => `datetime(${column}) >= datetime(?) AND datetime(${column}) <= datetime(?)`;
  const byId = <T extends { id: number }>(rows: T[]) => new Map(rows.map((r) => [r.id, r]));
  const onTimeTest = `datetime(t.completed_at) <= datetime(t.due_at, '+${GRACE_MINUTES} minutes')`;
  const due = inRange('t.due_at');

  const tasks = byId(all<any>(
    `SELECT t.owner_id AS id,
       SUM(${inRange('t.created_at')}) AS set_count,
       SUM(${due}) AS due,
       SUM(${due} AND t.completed_at IS NOT NULL AND ${onTimeTest}) AS on_time,
       SUM(${due} AND t.completed_at IS NOT NULL AND NOT ${onTimeTest}) AS late,
       SUM(${due} AND t.completed_at IS NULL AND datetime(t.due_at) < datetime(?)) AS missed,
       SUM(${due} AND t.completed_at IS NULL AND datetime(t.due_at) >= datetime(?)) AS pending,
       SUM(CASE WHEN ${due} THEN t.snoozes ELSE 0 END) AS moved,
       AVG(CASE WHEN ${due} AND t.completed_at IS NOT NULL AND NOT ${onTimeTest} THEN (julianday(t.completed_at) - julianday(t.due_at)) * 1440 END) AS avg_delay
     FROM tasks t JOIN leads l ON l.id = t.lead_id WHERE ${leadFilter('t.owner_id')} AND (t.completed_at IS NOT NULL OR ${keptTaskSql('t')}) GROUP BY t.owner_id`,
    from, to, from, to, from, to, from, to, from, to, nowIso(), from, to, nowIso(), from, to, from, to, project, project,
  ));
  const calls = byId(all<any>(
    `SELECT a.actor_id AS id, COUNT(*) AS calls, SUM(a.title LIKE '%Connected%') AS connected
     FROM activities a JOIN leads l ON l.id = a.lead_id WHERE a.type = 'call' AND ${inRange('a.created_at')} AND ${leadFilter('a.actor_id')} GROUP BY a.actor_id`,
    from, to, project, project,
  ));
  const visits = byId(all<any>(
    `SELECT ${visitPersonSql()} AS id, COUNT(*) AS visits FROM site_visits v JOIN leads l ON l.id = v.lead_id
     WHERE v.status IN ('Checked In','Completed') AND ${inRange('v.scheduled_at')} AND ${leadFilter(visitPersonSql())} GROUP BY 1`,
    from, to, project, project,
  ));
  const leads = byId(all<any>(
    `SELECT lp.user_id AS id, SUM(${inRange('lp.given_at')}) AS new_leads,
       AVG(CASE WHEN lp.first_response_at IS NOT NULL AND ${inRange('lp.given_at')} THEN (julianday(lp.first_response_at) - julianday(lp.given_at)) * 1440 END) AS response
     FROM ${LEAD_PEOPLE_SQL} lp WHERE (? = 0 OR lp.project_id = ?) GROUP BY lp.user_id`,
    from, to, from, to, project, project,
  ));
  // Bookings made in the period on the person's leads. (A lead's updated_at moves with every call or note,
  // so "stage Booked and updated in the period" counted old bookings again.)
  const booked = byId(all<any>(
    `SELECT ${BOOKING_PERSON_SQL} AS id, COUNT(*) AS booked FROM bookings b JOIN leads l ON l.id = b.lead_id
     WHERE b.status = 'active' AND ${inRange('b.created_at')} AND ${leadFilter(BOOKING_PERSON_SQL)} GROUP BY 1`,
    from, to, project, project,
  ));
  const messages = byId(all<any>(
    `SELECT m.actor_id AS id, COUNT(*) AS messages FROM wa_messages m JOIN leads l ON l.id = m.lead_id
     WHERE m.direction = 'out' AND ${inRange('m.created_at')} AND ${leadFilter('m.actor_id')} GROUP BY m.actor_id`,
    from, to, project, project,
  ));

  const agents = visibleAgents(user, q).map((u) => {
    const t = tasks.get(u.id) ?? {};
    const c = calls.get(u.id) ?? {};
    const l = leads.get(u.id) ?? {};
    const closed = (t.on_time ?? 0) + (t.late ?? 0) + (t.missed ?? 0);
    const onTimeRate = percent(t.on_time ?? 0, closed);
    const connectRate = percent(c.connected ?? 0, c.calls ?? 0);
    const response = l.response == null ? null : Math.round(l.response);
    return {
      ...u,
      set: t.set_count ?? 0, due: t.due ?? 0, on_time: t.on_time ?? 0, late: t.late ?? 0, missed: t.missed ?? 0, pending: t.pending ?? 0, moved: t.moved ?? 0,
      on_time_rate: onTimeRate, avg_delay_minutes: t.avg_delay == null ? null : Math.round(t.avg_delay),
      calls: c.calls ?? 0, connected: c.connected ?? 0, connect_rate: connectRate,
      visits: visits.get(u.id)?.visits ?? 0, messages: messages.get(u.id)?.messages ?? 0,
      new_leads: l.new_leads ?? 0, booked: booked.get(u.id)?.booked ?? 0, response_minutes: response,
      score: activityScore(onTimeRate, connectRate, responsePoints(response)),
      // This month's target met, by the person's own role goals.
      target_score: roleTargets({ id: u.id, role: u.role, project_ids: projectIdsOf(u.id) }).score,
    };
  });

  const sum = (key: 'due' | 'on_time' | 'late' | 'missed' | 'pending') => agents.reduce((total, a) => total + a[key], 0);
  const totals = { due: sum('due'), on_time: sum('on_time'), late: sum('late'), missed: sum('missed'), pending: sum('pending') };
  return {
    agents,
    totals: { ...totals, on_time_rate: percent(totals.on_time, totals.on_time + totals.late + totals.missed) },
    team_view: isManager(user.role),
    grace_minutes: GRACE_MINUTES,
    teams: all<{ team: string }>(`SELECT DISTINCT team FROM users WHERE team != '' ORDER BY team`).map((r) => r.team),
  };
}
