// Management view: performance by source, campaign, calling list and employee, with unique contacts, first-call
// SLA compliance, and the same numbers for the period before. Every number says what it counts:
// "came in" numbers follow the leads that arrived in the period; "done" numbers count work done in the period.
import type { SessionUser } from '../auth.ts';
import { all, getSetting } from '../db.ts';
import { visibleAgents } from './performance.ts';
import { storedTime } from './phoneCalls.ts';
import { BOOKING_PERSON_SQL, anyShared, leadView, workOn, workSql } from './sharedLeads.ts';
import { visitPersonSql } from './targets.ts';
import { featureOn } from './workplace.ts';

const IST_MS = 330 * 60000;
const DAY = 86400000;
const FRESH = `('Website','Meta Ads','Google Ads','WhatsApp')`;

export interface Period { from: string; to: string; days: number; first: string; last: string }

/** India dates (inclusive) to stored UTC bounds [from, to). Defaults to the last 30 India days, today included. */
export function periodOf(fromDay?: string, toDay?: string): Period {
  const today = new Date(Date.now() + IST_MS).toISOString().slice(0, 10);
  const valid = (d?: string) => (d && /^\d{4}-\d{2}-\d{2}$/.test(d) && !Number.isNaN(Date.parse(d)) ? d : null);
  // A period never runs past today: "This month" on the 2nd is the 1st and 2nd, compared with the 2 days before.
  const asked = valid(toDay) ?? today;
  const last = asked > today ? today : asked;
  const first = valid(fromDay) ?? new Date(Date.parse(last) - 29 * DAY).toISOString().slice(0, 10);
  if (first > today) return periodOf(today, today);
  const start = Date.parse(`${first}T00:00:00Z`) - IST_MS;
  const end = Date.parse(`${last}T00:00:00Z`) - IST_MS + DAY;
  if (end <= start) return periodOf(last, last);
  return { from: storedTime(start), to: storedTime(end), days: Math.round((end - start) / DAY), first, last };
}

/** The same number of days immediately before. */
export function previousOf(p: Period): Period {
  const start = Date.parse(`${p.first}T00:00:00Z`) - p.days * DAY;
  const first = new Date(start).toISOString().slice(0, 10);
  const last = new Date(Date.parse(`${p.first}T00:00:00Z`) - DAY).toISOString().slice(0, 10);
  return periodOf(first, last);
}

/**
 * When a fresh enquiry had to be called by: its arrival plus the SLA minutes, with the clock starting at opening time
 * for anything that came in before opening or after closing (India time), the same rule as the alerts.
 */
export function slaDeadline(createdAt: string, minutes: number, hours: { start: number; end: number }) {
  const t = Date.parse(`${createdAt.replace(' ', 'T')}Z`);
  const ist = new Date(t + IST_MS);
  const hour = ist.getUTCHours();
  const midnight = Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), ist.getUTCDate()) - IST_MS;
  const start = hour < hours.start ? midnight + hours.start * 3600000
    : hour >= hours.end ? midnight + DAY + hours.start * 3600000
    : t;
  return start + minutes * 60000;
}

type Sla = { within: number; late: number; missed: number; open: number };
const emptySla = (): Sla => ({ within: 0, late: 0, missed: 0, open: 0 });
/** Met / (met + late + missed). Leads still inside their time are left out. */
export const slaPercent = (s: Sla) => { const judged = s.within + s.late + s.missed; return judged ? Math.round((s.within / judged) * 100) : null; };

/**
 * Calls to leads in [from, to): calls made, and incoming calls answered (a missed call reached nobody). Call Sync phone
 * calls, plus CRM calls with no phone-call copy, so one real call is counted once. Takes four parameters: from, to, from, to.
 */
export const TOUCHES = `
  SELECT pc.user_id, pc.lead_id, pc.started_at AS at, pc.type AS kind, pc.answered AS connected, COALESCE(pc.duration_seconds, 0) AS secs
  FROM phone_calls pc
  WHERE pc.started_at >= ? AND pc.started_at < ? AND pc.deleted_at IS NULL AND pc.dismissed_at IS NULL AND pc.lead_id IS NOT NULL
    AND (pc.type = 'outgoing' OR (pc.type = 'incoming' AND pc.answered = 1))
  UNION ALL
  SELECT c.user_id, c.lead_id, c.created_at, 'outgoing',
    CASE WHEN c.status = 'completed' AND COALESCE(c.duration_seconds, 0) > 0 AND (c.provider_id NOT LIKE 'phone-%' OR c.synced_duration = 1) THEN 1 ELSE 0 END,
    COALESCE(c.duration_seconds, 0)
  FROM calls c
  WHERE c.created_at >= ? AND c.created_at < ? AND c.simulated = 0 AND NOT EXISTS (SELECT 1 FROM phone_calls pc WHERE pc.call_id = c.id)`;

function compute(user: SessionUser, p: Period, project: number) {
  const scope = leadView(user);
  const lf = `${scope.sql} AND l.merged_into IS NULL AND (? = 0 OR l.project_id = ?)`;
  const lp = [...scope.params, project, project];
  const minutes = getSetting<number>('sla_minutes', 15);
  const hours = getSetting<{ start: number; end: number }>('sla_hours', { start: 9, end: 21 });
  const now = Date.now();
  const visitsOn = featureOn('visits');
  const bookingsOn = featureOn('bookings');

  // ---- Leads that came in (calling-list numbers are counted under Calling lists, not as enquiries) ----
  const leads = all<any>(
    `SELECT l.id, l.owner_id, l.source, COALESCE(NULLIF(l.utm_campaign, ''), '') AS campaign, l.created_at, l.first_response_at, l.temperature,
       l.source IN ${FRESH} AS fresh,
       EXISTS (SELECT 1 FROM site_visits v WHERE v.lead_id = l.id AND v.status IN ('Checked In','Completed') AND ${workSql(user, 'site_visits', 'v')}) AS visited,
       EXISTS (SELECT 1 FROM bookings b WHERE b.lead_id = l.id AND b.status = 'active' AND ${workSql(user, 'bookings', 'b')}) AS booked, l.shared
     FROM ${scope.from} l WHERE ${lf} AND l.deleted_at IS NULL AND l.call_list_id IS NULL AND l.created_at >= ? AND l.created_at < ?`,
    ...lp, p.from, p.to,
  );
  const slaOf = (l: any): keyof Sla | null => {
    if (!l.fresh) return null;
    const due = slaDeadline(l.created_at, minutes, hours);
    if (l.first_response_at) return Date.parse(`${l.first_response_at.replace(' ', 'T')}Z`) <= due ? 'within' : 'late';
    return due < now ? 'missed' : 'open';
  };
  type Group = { key: string; source: string; campaign: string; leads: number; contacted: number; visited: number; booked: number; hot: number; sla: Sla };
  const bump = (map: Map<string, Group>, key: string, source: string, campaign: string, l: any) => {
    const g = map.get(key) ?? { key, source, campaign, leads: 0, contacted: 0, visited: 0, booked: 0, hot: 0, sla: emptySla() };
    g.leads++;
    if (l.first_response_at) g.contacted++;
    if (l.visited) g.visited++;
    if (l.booked) g.booked++;
    if (l.temperature === 'Hot') g.hot++;
    const s = slaOf(l);
    if (s) g.sla[s]++;
    map.set(key, g);
  };
  const bySource = new Map<string, Group>();
  const byCampaign = new Map<string, Group>();
  const slaByOwner = new Map<number, Sla>();
  const slaAll = emptySla();
  for (const l of leads) {
    bump(bySource, l.source, l.source, '', l);
    if (l.campaign || ['Meta Ads', 'Google Ads'].includes(l.source)) bump(byCampaign, `${l.source}|${l.campaign}`, l.source, l.campaign || '(no campaign name)', l);
    const s = slaOf(l);
    if (s) {
      slaAll[s]++;
      if (l.owner_id && !l.shared) { const o = slaByOwner.get(l.owner_id) ?? emptySla(); o[s]++; slaByOwner.set(l.owner_id, o); }
    }
  }
  // On a shared lead each person has their own clock, from when they were given it. Only people whose work the viewer may see.
  if (anyShared()) {
    const parts = all<any>(
      `SELECT m.user_id AS owner_id, m.added_at AS created_at, m.first_response_at, l.source IN ${FRESH} AS fresh
       FROM lead_members m JOIN leads l ON l.id = m.lead_id
       WHERE l.deleted_at IS NULL AND m.status != 'removed' AND l.call_list_id IS NULL AND ${workOn(user, 'm.lead_id', 'm.user_id')}
         AND (? = 0 OR m.project_id = ?) AND m.added_at >= ? AND m.added_at < ?`, project, project, p.from, p.to,
    );
    for (const m of parts) {
      const s = slaOf(m);
      if (s) { const o = slaByOwner.get(m.owner_id) ?? emptySla(); o[s]++; slaByOwner.set(m.owner_id, o); }
    }
  }
  const present = (g: Group) => ({ ...g, sla_percent: slaPercent(g.sla), booked: bookingsOn ? g.booked : null, visited: visitsOn ? g.visited : null });

  // ---- Calls done in the period, by who made or took them ----
  const touches = `WITH t AS (${TOUCHES}) SELECT t.* FROM t JOIN ${scope.from} l ON l.id = t.lead_id WHERE ${lf} AND ${workOn(user, 't.lead_id', 't.user_id')}`;
  const tp = [p.from, p.to, p.from, p.to, ...lp];
  const totalsTouch = all<any>(
    `SELECT COUNT(*) AS attempts, COUNT(DISTINCT lead_id) AS unique_contacts, COUNT(DISTINCT CASE WHEN connected = 1 THEN lead_id END) AS unique_connected,
       SUM(CASE WHEN connected = 1 THEN secs ELSE 0 END) AS talk_seconds FROM (${touches})`, ...tp,
  )[0];
  const agents = visibleAgents(user, {});
  const perUser = new Map(all<any>(
    `SELECT user_id, COUNT(*) AS attempts, COUNT(DISTINCT lead_id) AS unique_contacts, COUNT(DISTINCT CASE WHEN connected = 1 THEN lead_id END) AS unique_connected,
       SUM(CASE WHEN connected = 1 THEN secs ELSE 0 END) AS talk_seconds FROM (${touches}) GROUP BY user_id`, ...tp,
  ).map((r) => [r.user_id, r]));
  const visits = visitsOn ? new Map(all<any>(
    `SELECT ${visitPersonSql()} AS id, COUNT(*) AS n FROM site_visits v JOIN ${scope.from} l ON l.id = v.lead_id
     WHERE ${lf} AND ${workSql(user, 'site_visits', 'v')} AND v.status IN ('Checked In','Completed') AND v.scheduled_at >= ? AND v.scheduled_at < ? GROUP BY 1`, ...lp, p.from, p.to,
  ).map((r) => [r.id, r.n])) : null;
  const bookingRows = bookingsOn ? all<any>(
    `SELECT ${BOOKING_PERSON_SQL} AS id, COUNT(*) AS n, SUM(COALESCE(b.amount_lakhs, 0)) AS lakhs FROM bookings b JOIN ${scope.from} l ON l.id = b.lead_id
     WHERE ${lf} AND ${workSql(user, 'bookings', 'b')} AND b.status = 'active' AND b.created_at >= ? AND b.created_at < ? GROUP BY 1`, ...lp, p.from, p.to,
  ) : [];
  const bookings = new Map(bookingRows.map((r) => [r.id, r]));

  const employees = agents.map((a: any) => {
    const t = perUser.get(a.id) ?? {};
    const sla = slaByOwner.get(a.id) ?? emptySla();
    return {
      id: a.id, name: a.name, role: a.role, team: a.team,
      attempts: t.attempts ?? 0, unique_contacts: t.unique_contacts ?? 0, unique_connected: t.unique_connected ?? 0,
      talk_minutes: Math.round((t.talk_seconds ?? 0) / 60),
      sla, sla_percent: slaPercent(sla),
      visits: visits ? visits.get(a.id) ?? 0 : null,
      bookings: bookingsOn ? bookings.get(a.id)?.n ?? 0 : null,
      booking_lakhs: bookingsOn ? Math.round((bookings.get(a.id)?.lakhs ?? 0) * 100) / 100 : null,
    };
  });

  // ---- Calling lists: numbers handed out and customers reached in the period ----
  // One pass each: numbers handed out per list, and customers reached per list. Only lists with activity are shown.
  const handed = new Map(all<any>(
    `SELECT r.list_id, COUNT(*) AS n FROM call_list_rows r JOIN ${scope.from} l ON l.id = r.lead_id
     WHERE r.assigned_at >= ? AND r.assigned_at < ? AND ${lf} GROUP BY r.list_id`, p.from, p.to, ...lp,
  ).map((r) => [r.list_id, r.n]));
  const reached = new Map(all<any>(
    `WITH t AS MATERIALIZED (SELECT DISTINCT x.lead_id FROM (${touches}) x)
     SELECT r.list_id, COUNT(DISTINCT r.lead_id) AS n FROM call_list_rows r JOIN t ON t.lead_id = r.lead_id GROUP BY r.list_id`, ...tp,
  ).map((r) => [r.list_id, r.n]));
  const active = [...new Set([...handed.keys(), ...reached.keys()])];
  const lists = !active.length ? [] : all<any>(
    `SELECT cl.id, cl.name, cl.kind,
       (SELECT COUNT(*) FROM call_list_rows r JOIN ${scope.from} l ON l.id = r.lead_id WHERE r.list_id = cl.id AND ${lf}
         AND l.stage IN ('Qualified','Site Visit Scheduled','Site Visit Done','Working Deal','Booked')) AS interested
     FROM call_lists cl WHERE cl.id IN (${active.map(() => '?').join(',')}) ORDER BY cl.id DESC`,
    ...lp, ...active,
  ).map((x) => ({ ...x, handed_out: handed.get(x.id) ?? 0, unique_contacts: reached.get(x.id) ?? 0 }));

  const totalBookings = bookingRows.reduce((s, r) => s + r.n, 0);
  return {
    totals: {
      new_leads: leads.length,
      fresh_leads: leads.filter((l) => l.fresh).length,
      unique_contacts: totalsTouch?.unique_contacts ?? 0,
      unique_connected: totalsTouch?.unique_connected ?? 0,
      attempts: totalsTouch?.attempts ?? 0,
      talk_minutes: Math.round((totalsTouch?.talk_seconds ?? 0) / 60),
      sla: slaAll, sla_percent: slaPercent(slaAll),
      visits: visits ? [...visits.values()].reduce((s, n) => s + n, 0) : null,
      bookings: bookingsOn ? totalBookings : null,
      booking_lakhs: bookingsOn ? Math.round(bookingRows.reduce((s, r) => s + (r.lakhs ?? 0), 0) * 100) / 100 : null,
    },
    by_source: [...bySource.values()].sort((a, b) => b.leads - a.leads).map(present),
    by_campaign: [...byCampaign.values()].sort((a, b) => b.leads - a.leads).slice(0, 50).map(present),
    lists,
    employees,
  };
}

/** The management view for a period, and (unless switched off) the same numbers for the period before. */
export function managementView(user: SessionUser, q: Record<string, string>) {
  const period = periodOf(q.from, q.to);
  const project = Number(q.project) || 0;
  const previous = previousOf(period);
  return {
    period: { first: period.first, last: period.last, days: period.days },
    previous_period: { first: previous.first, last: previous.last, days: previous.days },
    sla_rule: { minutes: getSetting<number>('sla_minutes', 15), hours: getSetting('sla_hours', { start: 9, end: 21 }) },
    current: compute(user, period, project),
    previous: q.compare === '0' ? null : compute(user, previous, project),
  };
}
