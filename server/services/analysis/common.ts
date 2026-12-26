// Shared pieces for the analysis tools (index.ts): checked arguments, India-day periods, the lead scope, capped lists and
// one per-lead query that the campaign, funnel and speed tools all read from. Fixed SQL only; nothing from the model is
// ever put into SQL text, only bound as a parameter.
import { z } from 'zod';
import { BOOKING_ROLES } from '../../../shared/domain.ts';
import { HttpError, type SessionUser } from '../../auth.ts';
import { all } from '../../db.ts';
import { maskPhone } from '../core.ts';
import { enquiriesSql } from '../filters.ts';
import { periodOf, previousOf, type Period } from '../management.ts';
import { anyShared, leadView, personOf, visitBookerSql, workOn, workSql, type WorkTable } from '../sharedLeads.ts';
import { featureOn } from '../workplace.ts';

export type { Period };
export { periodOf, previousOf };

/** Longest period any analysis tool reads. */
export const MAX_DAYS = 366;
/** Most rows in any list a tool returns. */
export const CAP = 50;

export const id = z.coerce.number().int().positive();
export const dayArg = z.string().regex(/^\d{4}-\d{2}-\d{2}$/, 'use YYYY-MM-DD')
  .refine((d) => !Number.isNaN(Date.parse(`${d}T00:00:00Z`)) && new Date(`${d}T00:00:00Z`).toISOString().startsWith(d), 'is not a real date');
export const fromArg = dayArg.optional().describe('First India date, YYYY-MM-DD (default: 30 days ago)');
export const toArg = dayArg.optional().describe('Last India date, YYYY-MM-DD, inclusive (default: today)');
export const sourceArg = z.string().trim().min(1).max(40).optional().describe('Exact lead source, e.g. "Meta Ads"');
export const projectArg = id.optional().describe('Only leads for this project id (see list_projects)');

/** Sources that cost money per lead. */
export const PAID_SOURCES = ['Meta Ads', 'Google Ads', '99acres', 'MagicBricks', 'Housing.com'] as const;
/** Stages a lead has left the funnel in. */
export const CLOSED_STAGES = ['Booked', 'Lost', 'Unqualified'] as const;
/** The same "qualified" as the Reports page. */
export const NOT_QUALIFIED = ['Not Contacted', 'Contacted', 'Unqualified', 'Did Not Respond'] as const;

const IST_MS = 330 * 60000;
export const istToday = () => new Date(Date.now() + IST_MS).toISOString().slice(0, 10);

/** India dates to a stored-time period. Same rule as the Management page; longer than MAX_DAYS is refused. */
export function periodFor(a: { from?: string; to?: string }, fallbackDays = 30): Period {
  if (a.from && a.to && a.from > a.to) throw new HttpError(400, '"from" must be on or before "to".');
  const today = istToday();
  const last = a.to && a.to < today ? a.to : today;
  const from = a.from ?? new Date(Date.parse(`${last}T00:00:00Z`) - (fallbackDays - 1) * 86400000).toISOString().slice(0, 10);
  const p = periodOf(from, last);
  if (p.days > MAX_DAYS) throw new HttpError(400, `Choose at most ${MAX_DAYS} days.`);
  return p;
}
export const periodOut = (p: Period) => ({ from: p.first, to: p.last, days: p.days });

/** A list cut to `max` rows, saying how many there were and whether some were left out. */
export function capped<T>(rows: T[], max = CAP) {
  return { count: rows.length, rows: rows.slice(0, max), ...(rows.length > max ? { truncated: true as const } : {}) };
}

export const pct = (part: number, whole: number) => (whole ? Math.round((part / whole) * 1000) / 10 : null);
export const round = (n: number, places = 2) => Math.round(n * 10 ** places) / 10 ** places;
export const msOf = (stored: string) => Date.parse(`${stored.replace(' ', 'T').replace(/Z$/, '')}Z`);
export const minutesBetween = (from: string, to: string) => Math.max(0, Math.round((msOf(to) - msOf(from)) / 60000));
/** Phone numbers never leave the CRM whole through these tools: always the masked form the screens show. */
export const safePhone = (phone: string) => maskPhone(String(phone ?? ''));

/** Child rows whose person has a rule in sharedView.ts. */
type PersonTable = Exclude<WorkTable, 'wa_messages' | 'lead_phones'>;
/**
 * The leads a tool reads, as `FROM ${scope.from} l WHERE ${scope.sql}`, with the person's own values on shared leads.
 * `sees` goes on every child row (calls, visits, bookings, follow-ups, timeline) next to it: one without the other would leak.
 */
export interface Scope { from: string; sql: string; params: (string | number)[]; viewer: SessionUser; sees: (table: PersonTable, alias: string) => string }
/** The CRM lead scope, and with selfOnly just the person's own leads (owner or pre-sales). */
export function scopeOf(user: SessionUser, selfOnly = false): Scope {
  const v = leadView(user);
  if (!selfOnly) return { from: v.from, sql: v.sql, params: [...v.params], viewer: user, sees: (table, alias) => workSql(user, table, alias) };
  // On a shared lead that is only what they did themselves, also for someone who may see more.
  const alone = { ...user, role: 'telecaller' as const, data_scope: 'own' as const };
  return {
    from: v.from, sql: `${v.sql} AND (l.owner_id = ? OR l.presales_id = ?)`, params: [...v.params, user.id, user.id], viewer: user,
    sees: (table, alias) => workSql(alone, table, alias),
  };
}

/** Columns the tools read of a lead (leadFacts and the enquiries rule). */
const SAME = ['id', 'name', 'phone', 'source', 'utm_source', 'utm_campaign', 'adset', 'ad', 'form_name', 'created_at', 'deleted_at', 'merged_into', 'call_list_id', 'enquired_at'];
const OWN = ['project_id', 'stage', 'lost_reason', 'last_disposition', 'temperature', 'configuration', 'first_response_at', 'last_activity_at'];
/**
 * For numbers per person: one row per lead and person, so a shared lead counts once for each person on it, with their own
 * stage, project and work. Only people whose work the viewer may see. `l.owner_id` is the person.
 */
export function perPerson(scope: Scope): Scope {
  if (!anyShared()) return scope;
  const mine = [...SAME, ...OWN, 'owner_id', 'presales_id', 'given_at'].map((c) => `q.${c}`).join(', ');
  return {
    ...scope,
    from: `(SELECT ${mine}, 0 AS shared FROM ${scope.from} q WHERE q.shared = 0
      UNION ALL SELECT ${SAME.map((c) => `r.${c}`).join(', ')}, ${OWN.map((c) => `jm.${c}`).join(', ')}, jm.user_id, NULL, jm.added_at, 1
      FROM lead_members jm JOIN leads r ON r.id = jm.lead_id WHERE jm.status != 'removed' AND ${workOn(scope.viewer, 'jm.lead_id', 'jm.user_id')})`,
    sees: (table, alias) => `(l.shared = 0 OR ${personOf(table, alias)} = l.owner_id)`,
  };
}

/** Who a row counts for: on a shared lead the person whose work it is, on any other lead the rule given. Needs leads `l` from a scope. */
export const creditTo = (table: PersonTable, alias: string, otherwise: string) => `CASE WHEN l.shared = 1 THEN ${table === 'site_visits' ? visitBookerSql(alias) : personOf(table, alias)} ELSE ${otherwise} END`;

/** The lead's project as this person has it, as a condition with one parameter. Needs leads `l` from a scope. */
export const onProject = (person: string) => `CASE WHEN l.shared = 1 THEN COALESCE((SELECT jp.project_id FROM lead_members jp
  WHERE jp.lead_id = l.id AND jp.user_id = ${person}), l.project_id) ELSE l.project_id END = ?`;
/** Team-wide figures need the reports permission and the Reports part switched on, like the Management page. */
export const teamWide = (user: SessionUser) => user.permissions.includes('reports.view') && featureOn('reports');
/** Booking amounts are shown only to the roles that can open bookings in the CRM (counts are for everyone). */
export const seesBookingValue = (user: SessionUser) => (BOOKING_ROLES as readonly string[]).includes(user.role);
export const BOOKING_VALUE_NOTE = 'Booking values are left out (null): bookings are not shown to your role in the CRM. Booking counts are included.';

/**
 * The first call to a lead: a CRM call, a company-phone call made (or an incoming call answered), or a logged call.
 * NULL when there is none. Same calls as the Management page counts. Only calls at or after the enquiry count: a call
 * matched to the lead later, or made before it came in, is not a response to it. On a shared lead: the calls the viewer may see,
 * from when the person was given it.
 */
export const firstCallSql = (sees: Scope['sees']) => `NULLIF(MIN(
  COALESCE((SELECT MIN(c.created_at) FROM calls c WHERE c.lead_id = l.id AND c.simulated = 0 AND c.created_at >= l.given_at AND ${sees('calls', 'c')}), '9999'),
  COALESCE((SELECT MIN(pc.started_at) FROM phone_calls pc WHERE pc.lead_id = l.id AND pc.deleted_at IS NULL AND pc.dismissed_at IS NULL
    AND (pc.type = 'outgoing' OR (pc.type = 'incoming' AND pc.answered = 1)) AND pc.started_at >= l.given_at AND ${sees('phone_calls', 'pc')}), '9999'),
  COALESCE((SELECT MIN(a.created_at) FROM activities a WHERE a.lead_id = l.id AND a.type = 'call' AND a.hidden_at IS NULL
    AND a.created_at >= l.given_at AND ${sees('activities', 'a')}), '9999')), '9999')`;

export interface LeadFact {
  id: number; name: string; phone: string; source: string; utm_source: string; utm_campaign: string; adset: string; ad: string; form_name: string;
  project_id: number | null; project: string | null; owner_id: number | null; owner: string | null; stage: string; lost_reason: string;
  last_disposition: string; temperature: string; configuration: string; created_at: string;
  /** When the person was given the lead. The same as created_at except for someone added to a shared lead later. */
  given_at: string; first_response_at: string | null;
  first_call_at: string | null; visited: number; visit_planned: number; bookings: number; booking_lakhs: number;
}

export interface FactFilter { source?: string; project_id?: number; campaign?: string; sources?: readonly string[] }

/** Every real enquiry this person may see that came in during the period, with what happened to it since. */
export function leadFacts(scope: Scope, p: { from: string; to: string }, f: FactFilter = {}): LeadFact[] {
  const where: string[] = [];
  const params: (string | number)[] = [];
  if (f.source) { where.push('l.source = ?'); params.push(f.source); }
  if (f.sources?.length) { where.push('l.source IN (SELECT value FROM json_each(?))'); params.push(JSON.stringify(f.sources)); }
  if (f.project_id) { where.push('l.project_id = ?'); params.push(f.project_id); }
  if (f.campaign) {
    where.push('(instr(lower(l.utm_campaign), ?) > 0 OR instr(lower(l.adset), ?) > 0 OR instr(lower(l.ad), ?) > 0)');
    const t = f.campaign.toLowerCase();
    params.push(t, t, t);
  }
  return all<LeadFact>(
    `SELECT l.id, l.name, l.phone, l.source, l.utm_source, l.utm_campaign, l.adset, l.ad, l.form_name, l.project_id, p.name AS project,
       l.owner_id, u.name AS owner, l.stage, l.lost_reason, l.last_disposition, l.temperature, l.configuration, l.created_at, l.given_at, l.first_response_at,
       ${firstCallSql(scope.sees)} AS first_call_at,
       EXISTS (SELECT 1 FROM site_visits v WHERE v.lead_id = l.id AND v.status IN ('Checked In','Completed') AND ${scope.sees('site_visits', 'v')}) AS visited,
       EXISTS (SELECT 1 FROM site_visits v WHERE v.lead_id = l.id AND v.status != 'Cancelled' AND ${scope.sees('site_visits', 'v')}) AS visit_planned,
       (SELECT COUNT(*) FROM bookings b WHERE b.lead_id = l.id AND b.status = 'active' AND ${scope.sees('bookings', 'b')}) AS bookings,
       (SELECT COALESCE(SUM(b.amount_lakhs), 0) FROM bookings b WHERE b.lead_id = l.id AND b.status = 'active' AND ${scope.sees('bookings', 'b')}) AS booking_lakhs
     FROM ${scope.from} l LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users u ON u.id = l.owner_id
     WHERE ${scope.sql} AND l.merged_into IS NULL AND ${enquiriesSql(scope.viewer)} AND l.given_at >= ? AND l.given_at < ?${where.map((w) => ` AND ${w}`).join('')}
     ORDER BY l.given_at DESC`,
    ...scope.params, p.from, p.to, ...params,
  );
}

export const isQualified = (l: LeadFact) => !(NOT_QUALIFIED as readonly string[]).includes(l.stage);
export const isContacted = (l: LeadFact) => Boolean(l.first_response_at || l.first_call_at);

/** Totals for a set of leads: the numbers every campaign / source row shows. */
export function outcomeOf(leads: LeadFact[]) {
  const visitsOn = featureOn('visits');
  const bookingsOn = featureOn('bookings');
  const speeds = leads.filter((l) => l.first_call_at).map((l) => minutesBetween(l.given_at, l.first_call_at!));
  const bookings = leads.reduce((s, l) => s + l.bookings, 0);
  return {
    leads: leads.length,
    contacted: leads.filter(isContacted).length,
    qualified: leads.filter(isQualified).length,
    hot: leads.filter((l) => l.temperature === 'Hot').length,
    site_visits_planned: visitsOn ? leads.filter((l) => l.visit_planned).length : null,
    site_visits_done: visitsOn ? leads.filter((l) => l.visited).length : null,
    bookings: bookingsOn ? bookings : null,
    booking_value_lakhs: bookingsOn ? round(leads.reduce((s, l) => s + (l.booking_lakhs || 0), 0)) : null,
    lost: leads.filter((l) => l.stage === 'Lost').length,
    never_called: leads.filter((l) => !l.first_call_at).length,
    avg_minutes_to_first_call: speeds.length ? Math.round(speeds.reduce((s, n) => s + n, 0) / speeds.length) : null,
  };
}

/** Groups leads by a key, biggest first. */
export function groupBy<K>(leads: LeadFact[], keyOf: (l: LeadFact) => K, keyString: (k: K) => string = (k) => JSON.stringify(k)) {
  const map = new Map<string, { key: K; leads: LeadFact[] }>();
  for (const l of leads) {
    const k = keyOf(l);
    const s = keyString(k);
    const g = map.get(s) ?? { key: k, leads: [] };
    g.leads.push(l);
    map.set(s, g);
  }
  return [...map.values()].sort((a, b) => b.leads.length - a.leads.length);
}
