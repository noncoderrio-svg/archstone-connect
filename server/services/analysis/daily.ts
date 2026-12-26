// Day-to-day analysis tools: the daily update, the telecaller scorecard, speed to lead and paid leads nobody has called.
import { z } from 'zod';
import type { SessionUser } from '../../auth.ts';
import { all, nowIso } from '../../db.ts';
import { anyShared, listedTaskSql, workOn } from '../sharedLeads.ts';
import { TOUCHES } from '../management.ts';
import { visibleAgents } from '../performance.ts';
import { featureOn } from '../workplace.ts';
import type { ReadTool } from '../aiExec/toolBase.ts';
import {
  CAP, CLOSED_STAGES, PAID_SOURCES, capped, creditTo, fromArg, groupBy, leadFacts, minutesBetween, msOf, onProject, outcomeOf, pct, perPerson as eachPerson, periodFor, periodOut,
  projectArg, round, safePhone, scopeOf, seesBookingValue, sourceArg, teamWide, toArg, BOOKING_VALUE_NOTE, type LeadFact, type Period, type Scope,
} from './common.ts';

interface Touch { user_id: number; lead_id: number; connected: number; secs: number }

/** Calls made and incoming calls answered in the period, on leads in scope (Management page rules: each real call once). */
function touchesIn(scope: Scope, p: Period, byUser?: number, projectId?: number): Touch[] {
  return all<Touch>(
    `WITH t AS (${TOUCHES}) SELECT t.user_id, t.lead_id, t.connected, t.secs FROM t JOIN ${scope.from} l ON l.id = t.lead_id
     WHERE ${scope.sql} AND ${workOn(scope.viewer, 't.lead_id', 't.user_id')}${byUser ? ' AND t.user_id = ?' : ''}${projectId ? ` AND ${onProject('t.user_id')}` : ''}`,
    p.from, p.to, p.from, p.to, ...scope.params, ...(byUser ? [byUser] : []), ...(projectId ? [projectId] : []),
  );
}
const callTotals = (rows: Touch[]) => ({
  calls_made: rows.length,
  connected_calls: rows.filter((t) => t.connected).length,
  talk_minutes: Math.round(rows.reduce((s, t) => s + (t.connected ? t.secs : 0), 0) / 60),
  unique_leads_called: new Set(rows.map((t) => t.lead_id)).size,
});

/** Open follow-ups past their time, per owner, on leads in scope. */
function overdueByOwner(scope: Scope, onlyOwner?: number, projectId?: number) {
  return new Map(all<{ owner_id: number; n: number }>(
    `SELECT t.owner_id, COUNT(*) n FROM tasks t JOIN ${scope.from} l ON l.id = t.lead_id
     WHERE ${scope.sql} AND ${scope.sees('tasks', 't')} AND ${listedTaskSql(scope.viewer, 't')} AND t.completed_at IS NULL AND t.due_at < ?${onlyOwner ? ' AND t.owner_id = ?' : ''}${
      projectId ? ` AND ${onProject('t.owner_id')}` : ''} GROUP BY t.owner_id`,
    ...scope.params, nowIso(), ...(onlyOwner ? [onlyOwner] : []), ...(projectId ? [projectId] : []),
  ).map((r) => [r.owner_id, r.n]));
}

const leadLine = (l: LeadFact, now = Date.now()) => ({
  lead_id: l.id, name: l.name, phone: safePhone(l.phone), source: l.source, campaign: l.utm_campaign || null, project: l.project,
  owner: l.owner ?? '(no owner)', stage: l.stage, created_at: l.created_at,
  minutes_waiting: Math.max(0, Math.round((now - msOf(l.given_at)) / 60000)),
});

const crmDailyUpdate: ReadTool = {
  name: 'crm_daily_update',
  label: 'CRM daily update',
  kind: 'read',
  description: 'The CRM update for one India day or a period (default: today): new leads by source, calls made, connected calls, talk time, '
    + 'site visits scheduled and done, bookings and their value, overdue follow-ups, leads not called within 1 hour, and a per-person summary. '
    + 'People with the reports permission see their team; everyone else sees only their own work. Phone numbers are masked.',
  args: z.object({ from: fromArg.describe('First India date, YYYY-MM-DD (default: today)'), to: toArg }),
  run: (user: SessionUser, a) => {
    const p = periodFor(a, 1);
    const team = teamWide(user);
    const scope = scopeOf(user, !team);
    const visible = scopeOf(user);
    const leads = leadFacts(scope, p);
    // A shared lead is one lead in the totals and counts for each person on it in the per-person rows.
    const leadsEach = team && anyShared() ? leadFacts(eachPerson(scope), p) : leads;
    const touches = touchesIn(visible, p, team ? undefined : user.id);
    const now = Date.now();
    const visitsOn = featureOn('visits');
    const bookingsOn = featureOn('bookings');
    // Rupee values only for the roles that see bookings in the CRM; counts are on the Performance page for everyone.
    const valueOn = bookingsOn && seesBookingValue(user);
    // Visits on leads in view; for one person also the visits they host or booked on someone else's lead.
    const visitWho = team ? '' : ' AND (l.owner_id = ? OR l.presales_id = ? OR v.host_id = ? OR v.created_by = ?)';
    const visitWhoParams = team ? [] : [user.id, user.id, user.id, user.id];
    const visits = visitsOn ? all<{ host_id: number | null; scheduled_in: number; due_in: number; done_in: number }>(
      `SELECT ${creditTo('site_visits', 'v', 'v.host_id')} AS host_id,
         SUM(v.created_at >= ? AND v.created_at < ?) AS scheduled_in,
         SUM(v.scheduled_at >= ? AND v.scheduled_at < ? AND v.status != 'Cancelled') AS due_in,
         SUM(v.scheduled_at >= ? AND v.scheduled_at < ? AND v.status IN ('Checked In','Completed')) AS done_in
       FROM site_visits v JOIN ${visible.from} l ON l.id = v.lead_id WHERE ${visible.sql} AND ${scope.sees('site_visits', 'v')}${visitWho}
         AND ((v.created_at >= ? AND v.created_at < ?) OR (v.scheduled_at >= ? AND v.scheduled_at < ?)) GROUP BY 1`,
      p.from, p.to, p.from, p.to, p.from, p.to, ...visible.params, ...visitWhoParams, p.from, p.to, p.from, p.to,
    ) : [];
    const bookings = bookingsOn ? all<{ owner_id: number | null; n: number; lakhs: number }>(
      `SELECT ${creditTo('bookings', 'b', 'l.owner_id')} AS owner_id, COUNT(*) n, COALESCE(SUM(b.amount_lakhs), 0) lakhs FROM bookings b JOIN ${scope.from} l ON l.id = b.lead_id
       WHERE ${scope.sql} AND ${scope.sees('bookings', 'b')} AND b.status = 'active' AND b.created_at >= ? AND b.created_at < ? GROUP BY 1`,
      ...scope.params, p.from, p.to,
    ) : [];
    const overdue = overdueByOwner(visible, team ? undefined : user.id);

    // Not called within an hour: leads more than an hour old whose first call came later, or has not come yet.
    const hourOld = leads.filter((l) => now - msOf(l.given_at) > 3600000);
    const late = hourOld.filter((l) => l.first_call_at && minutesBetween(l.given_at, l.first_call_at) > 60);
    const never = hourOld.filter((l) => !l.first_call_at && !(CLOSED_STAGES as readonly string[]).includes(l.stage));

    const sum = (rows: { [k: string]: any }[], k: string) => rows.reduce((s, r) => s + Number(r[k] ?? 0), 0);
    const totals = {
      new_leads: leads.length,
      ...callTotals(touches),
      site_visits_scheduled: visitsOn ? sum(visits, 'scheduled_in') : null,
      site_visits_due: visitsOn ? sum(visits, 'due_in') : null,
      site_visits_done: visitsOn ? sum(visits, 'done_in') : null,
      bookings: bookingsOn ? sum(bookings, 'n') : null,
      booking_value_lakhs: valueOn ? round(sum(bookings, 'lakhs')) : null,
      overdue_follow_ups: [...overdue.values()].reduce((s, n) => s + n, 0),
      not_called_within_1_hour: late.length + never.length,
      called_late: late.length,
      still_not_called: never.length,
    };

    // Team view: per person, leads they own, visits they host, bookings on leads they own. Own view: the one row is
    // the totals above (leads as owner or pre-sales, visits hosted, booked or on their leads), so the two always agree.
    const perPerson = team ? (visibleAgents(user, {}) as { id: number; name: string; role: string }[]).map((u) => {
      const mine = touches.filter((t) => t.user_id === u.id);
      const v = visits.find((x) => x.host_id === u.id);
      const b = bookings.find((x) => x.owner_id === u.id);
      return {
        user_id: u.id, name: u.name, role: u.role,
        new_leads: leadsEach.filter((l) => l.owner_id === u.id).length,
        ...callTotals(mine),
        site_visits_done: visitsOn ? Number(v?.done_in ?? 0) : null,
        bookings: bookingsOn ? b?.n ?? 0 : null,
        booking_value_lakhs: valueOn ? round(b?.lakhs ?? 0) : null,
        overdue_follow_ups: overdue.get(u.id) ?? 0,
      };
    }).sort((x, y) => y.calls_made - x.calls_made || y.new_leads - x.new_leads || x.name.localeCompare(y.name)) : [{
      user_id: user.id, name: user.name, role: user.role,
      new_leads: totals.new_leads,
      ...callTotals(touches),
      site_visits_done: totals.site_visits_done,
      bookings: totals.bookings,
      booking_value_lakhs: totals.booking_value_lakhs,
      overdue_follow_ups: totals.overdue_follow_ups,
    }];

    const notes = ['Calls count CRM calls and company-phone calls once each; connected = answered with talk time.', 'Phone numbers are masked.'];
    if (team) notes.push('Per person: new leads they own, visits they host and bookings on leads they own.');
    if (bookingsOn && !valueOn) notes.push(BOOKING_VALUE_NOTE);
    return {
      period: periodOut(p),
      scope: team ? 'team' : 'self',
      totals,
      new_leads_by_source: groupBy(leads, (l) => l.source).map((g) => ({ source: g.key, leads: g.leads.length })),
      still_not_called: capped(never.map((l) => leadLine(l, now))),
      per_person: capped(perPerson),
      notes,
    };
  },
};

const telecallerScorecard: ReadTool = {
  name: 'telecaller_scorecard',
  label: 'Telecaller scorecard',
  kind: 'read',
  feature: 'performance',
  description: 'Per person, for an India date period (default: last 30 days): leads owned now, calls made, connect rate, talk time, average '
    + 'minutes from a lead arriving to its first call, follow-ups overdue now, site visits done, bookings and leads marked lost. '
    + 'Same people as the Performance page: managers see their team, everyone else only themselves.',
  args: z.object({ from: fromArg, to: toArg, project_id: projectArg }),
  run: (user, a) => {
    const p = periodFor(a);
    const valueOn = seesBookingValue(user);
    const visible = scopeOf(user);
    // On a shared lead each person has their own project, so the project of whoever did the work counts.
    const onIt = (person: string) => (a.project_id ? ` AND ${onProject(person)}` : '');
    const params = [...visible.params, ...(a.project_id ? [a.project_id] : [])];
    const each = eachPerson(visible);
    const people = visibleAgents(user, {}) as { id: number; name: string; role: string; team: string }[];
    const ids = JSON.stringify(people.map((x) => x.id));
    const touches = touchesIn(visible, p, undefined, a.project_id);
    const leads = leadFacts(each, p, { project_id: a.project_id });
    const owned = new Map(all<{ owner_id: number; n: number; open: number }>(
      `SELECT l.owner_id, COUNT(*) n, SUM(l.stage NOT IN ('Booked','Lost','Unqualified')) open FROM ${each.from} l
       WHERE ${each.sql}${a.project_id ? ' AND l.project_id = ?' : ''} AND l.merged_into IS NULL AND l.owner_id IN (SELECT value FROM json_each(?)) GROUP BY l.owner_id`, ...params, ids,
    ).map((r) => [r.owner_id, r]));
    const overdue = overdueByOwner(visible, undefined, a.project_id);
    const visits = featureOn('visits') ? new Map(all<{ host_id: number; n: number }>(
      `SELECT ${creditTo('site_visits', 'v', 'v.host_id')} AS host_id, COUNT(*) n FROM site_visits v JOIN ${visible.from} l ON l.id = v.lead_id
       WHERE ${visible.sql}${onIt(creditTo('site_visits', 'v', 'v.host_id'))} AND ${visible.sees('site_visits', 'v')}
       AND v.status IN ('Checked In','Completed') AND v.scheduled_at >= ? AND v.scheduled_at < ? GROUP BY 1`, ...params, p.from, p.to,
    ).map((r) => [r.host_id, r.n])) : null;
    const bookings = featureOn('bookings') ? new Map(all<{ owner_id: number; n: number; lakhs: number }>(
      `SELECT ${creditTo('bookings', 'b', 'l.owner_id')} AS owner_id, COUNT(*) n, COALESCE(SUM(b.amount_lakhs), 0) lakhs FROM bookings b JOIN ${visible.from} l ON l.id = b.lead_id
       WHERE ${visible.sql}${onIt(creditTo('bookings', 'b', 'l.owner_id'))} AND ${visible.sees('bookings', 'b')}
       AND b.status = 'active' AND b.created_at >= ? AND b.created_at < ? GROUP BY 1`, ...params, p.from, p.to,
    ).map((r) => [r.owner_id, r])) : null;
    // Leads marked Lost in the period, by who marked them.
    const lost = new Map(all<{ actor_id: number; n: number }>(
      `SELECT ${creditTo('activities', 'a', 'a.actor_id')} AS actor_id, COUNT(DISTINCT a.lead_id) n FROM activities a JOIN ${visible.from} l ON l.id = a.lead_id
       WHERE ${visible.sql}${onIt(creditTo('activities', 'a', 'a.actor_id'))} AND ${visible.sees('activities', 'a')} AND a.type = 'stage' AND a.title LIKE '%→ Lost%' AND a.created_at >= ? AND a.created_at < ? GROUP BY 1`, ...params, p.from, p.to,
    ).map((r) => [r.actor_id, r.n]));

    const rows = people.map((u) => {
      const t = touches.filter((x) => x.user_id === u.id);
      const calls = t.length;
      const connected = t.filter((x) => x.connected).length;
      const own = leads.filter((l) => l.owner_id === u.id && l.first_call_at);
      const speed = own.length ? Math.round(own.reduce((s, l) => s + minutesBetween(l.given_at, l.first_call_at!), 0) / own.length) : null;
      return {
        user_id: u.id, name: u.name, role: u.role, team: u.team || null,
        leads_owned: owned.get(u.id)?.n ?? 0, open_leads_owned: owned.get(u.id)?.open ?? 0,
        new_leads: leads.filter((l) => l.owner_id === u.id).length,
        calls_made: calls, connected_calls: connected, connect_rate_percent: pct(connected, calls),
        talk_minutes: Math.round(t.reduce((s, x) => s + (x.connected ? x.secs : 0), 0) / 60),
        avg_minutes_to_first_call: speed,
        follow_ups_overdue: overdue.get(u.id) ?? 0,
        site_visits_done: visits ? visits.get(u.id) ?? 0 : null,
        bookings: bookings ? bookings.get(u.id)?.n ?? 0 : null,
        booking_value_lakhs: bookings && valueOn ? round(bookings.get(u.id)?.lakhs ?? 0) : null,
        leads_lost: lost.get(u.id) ?? 0,
      };
    }).sort((x, y) => y.calls_made - x.calls_made || x.name.localeCompare(y.name));
    const total = (k: keyof (typeof rows)[number]) => rows.reduce((s, r) => s + (Number(r[k]) || 0), 0);
    return {
      period: periodOut(p),
      team_view: people.length > 1 || people[0]?.id !== user.id,
      totals: {
        people: rows.length, calls_made: total('calls_made'), connected_calls: total('connected_calls'),
        connect_rate_percent: pct(total('connected_calls'), total('calls_made')), talk_minutes: total('talk_minutes'),
        follow_ups_overdue: total('follow_ups_overdue'), site_visits_done: visits ? total('site_visits_done') : null,
        bookings: bookings ? total('bookings') : null, leads_lost: total('leads_lost'),
      },
      people: capped(rows),
      ...(bookings && !valueOn ? { notes: [BOOKING_VALUE_NOTE] } : {}),
    };
  },
};

const BUCKETS = [
  { label: 'within 5 minutes', max: 5 }, { label: '5 to 15 minutes', max: 15 }, { label: '15 to 60 minutes', max: 60 },
  { label: '1 to 4 hours', max: 240 }, { label: '4 to 24 hours', max: 1440 }, { label: 'over 24 hours', max: Infinity },
] as const;

const speedToLead: ReadTool = {
  name: 'speed_to_lead',
  label: 'Speed to lead',
  kind: 'read',
  description: 'How fast new leads (India date period, default last 30 days) got their first call: counts by time band, median and average '
    + 'minutes, by source, and the open leads still waiting more than `waiting_minutes` with no call at all (newest first, phone masked).',
  args: z.object({
    from: fromArg, to: toArg, source: sourceArg, project_id: projectArg,
    waiting_minutes: z.coerce.number().int().min(1).max(10080).default(30).describe('List leads uncalled for longer than this'),
  }),
  run: (user, a) => {
    const p = periodFor(a);
    const leads = leadFacts(scopeOf(user), p, { source: a.source, project_id: a.project_id });
    const now = Date.now();
    const called = leads.filter((l) => l.first_call_at).map((l) => minutesBetween(l.given_at, l.first_call_at!)).sort((x, y) => x - y);
    const bands = BUCKETS.map((b, i) => ({ band: b.label, leads: called.filter((m) => m <= b.max && (i === 0 || m > BUCKETS[i - 1].max)).length }));
    const median = called.length ? (called.length % 2 ? called[(called.length - 1) / 2] : Math.round((called[called.length / 2 - 1] + called[called.length / 2]) / 2)) : null;
    const waiting = leads.filter((l) => !l.first_call_at && !(CLOSED_STAGES as readonly string[]).includes(l.stage)
      && now - msOf(l.given_at) > a.waiting_minutes * 60000);
    return {
      period: periodOut(p),
      totals: {
        leads: leads.length, called: called.length, never_called: leads.length - called.length,
        median_minutes_to_first_call: median,
        avg_minutes_to_first_call: called.length ? Math.round(called.reduce((s, n) => s + n, 0) / called.length) : null,
        called_within_5_minutes_percent: pct(called.filter((m) => m <= 5).length, leads.length),
        waiting_now: waiting.length,
      },
      bands: [...bands, { band: 'not called yet', leads: leads.length - called.length }],
      by_source: groupBy(leads, (l) => l.source).slice(0, CAP).map((g) => {
        const o = outcomeOf(g.leads);
        return { source: g.key, leads: o.leads, never_called: o.never_called, avg_minutes_to_first_call: o.avg_minutes_to_first_call };
      }),
      waiting_minutes: a.waiting_minutes,
      waiting: capped(waiting.map((l) => leadLine(l, now))),
    };
  },
};

const paidLeadsNotCalled: ReadTool = {
  name: 'paid_leads_not_called',
  label: 'Paid leads not called',
  kind: 'read',
  description: `Open leads from paid sources (${PAID_SOURCES.join(', ')}) that came in during the period (default: last 7 days), are older than `
    + '`hours`, and have had no call and no work by anyone (note, message, stage change, visit, follow-up). Count by source and owner, '
    + 'and the list, oldest first, phone masked.',
  args: z.object({
    hours: z.coerce.number().int().min(1).max(720).default(2).describe('Only leads that came in more than this many hours ago'),
    from: fromArg.describe('First India date, YYYY-MM-DD (default: 7 days ago)'), to: toArg,
    source: z.enum(PAID_SOURCES).optional(), project_id: projectArg,
  }),
  run: (user, a) => {
    const p = periodFor(a, 7);
    const scope = scopeOf(user);
    const cutoff = Date.now() - a.hours * 3600000;
    const facts = leadFacts(scope, p, { sources: a.source ? [a.source] : PAID_SOURCES, project_id: a.project_id })
      .filter((l) => !l.first_call_at && msOf(l.given_at) < cutoff && !(CLOSED_STAGES as readonly string[]).includes(l.stage));
    const worked = new Set(facts.length ? all<{ lead_id: number }>(
      `SELECT DISTINCT a.lead_id FROM activities a WHERE a.lead_id IN (SELECT value FROM json_each(?)) AND a.actor_id IS NOT NULL
       AND ${scope.sees('activities', 'a')} AND a.hidden_at IS NULL AND a.type IN ('call','note','whatsapp','stage','visit','task','phone_call')`,
      JSON.stringify(facts.map((l) => l.id)),
    ).map((r) => r.lead_id) : []);
    const waiting = facts.filter((l) => !worked.has(l.id)).sort((x, y) => x.given_at.localeCompare(y.given_at));
    const now = Date.now();
    return {
      period: periodOut(p),
      hours: a.hours,
      totals: { not_called: waiting.length, no_owner: waiting.filter((l) => !l.owner_id).length },
      by_source: groupBy(waiting, (l) => l.source).map((g) => ({ source: g.key, leads: g.leads.length })),
      by_owner: groupBy(waiting, (l) => l.owner ?? '(no owner)').slice(0, CAP).map((g) => ({ owner: g.key, leads: g.leads.length })),
      leads: capped(waiting.map((l) => ({ ...leadLine(l, now), hours_waiting: Math.floor((now - msOf(l.given_at)) / 3600000), adset: l.adset || null, ad: l.ad || null }))),
    };
  },
};

export const DAILY_TOOLS: ReadTool[] = [crmDailyUpdate, telecallerScorecard, speedToLead, paidLeadsNotCalled];
