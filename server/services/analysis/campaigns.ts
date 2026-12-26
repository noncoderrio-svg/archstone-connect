// Marketing analysis tools: results by campaign, cost per result where spend is stored, the stage funnel, lost reasons and
// this period against the one before. Spend is shown to admins only, the same rule as the Reports page.
import { z } from 'zod';
import { STAGES } from '../../../shared/domain.ts';
import type { SessionUser } from '../../auth.ts';
import { all } from '../../db.ts';
import { TOUCHES } from '../management.ts';
import { anyShared, workOn } from '../sharedLeads.ts';
import { featureOn } from '../workplace.ts';
import type { ReadTool } from '../aiExec/toolBase.ts';
import {
  CAP, PAID_SOURCES, capped, creditTo, fromArg, groupBy, leadFacts, onProject, outcomeOf, pct, perPerson, periodFor, periodOut, previousOf, projectArg, round, scopeOf,
  sourceArg, toArg, type LeadFact, type Period,
} from './common.ts';

const canSeeSpend = (user: SessionUser) => user.role === 'admin';
const SPEND_HIDDEN = 'Ad spend is shown to admins only (the same rule as the Reports page), so no cost figures are included.';
const campaignText = z.string().trim().min(1).max(80).optional().describe('Part of a campaign, ad set or ad name');

/** Meta campaign ids the CRM has stored, by campaign name (lower case): from synced insights and published plans. */
function metaCampaignIds() {
  const out = new Map<string, string>();
  for (const r of all<{ name: string; id: string }>(
    `SELECT campaign AS name, campaign_id AS id FROM mkt_insights WHERE simulated = 0 AND campaign_id != '' GROUP BY campaign_id
     UNION ALL SELECT name, meta_campaign_id FROM mkt_plans WHERE simulated = 0 AND meta_campaign_id != ''`,
  )) if (r.name && !out.has(r.name.toLowerCase())) out.set(r.name.toLowerCase(), r.id);
  return out;
}

// ---------- Spend the CRM knows ----------
type SpendFrom = 'ad_spend' | 'meta_insights' | 'mixed';
interface Spend { amount: number; from: SpendFrom }
interface SpendBook {
  source: (source: string) => Spend | null;
  campaign: (source: string, campaign: string) => Spend | null;
  /** Every source with spend stored in the period, whether or not any lead came from it. */
  sources: () => string[];
  /** All stored spend in the period: the sum of source() over sources(). */
  total: () => number;
  notes: string[];
}
const fromOf = (used: Set<'ad_spend' | 'meta_insights'>): SpendFrom => (used.size > 1 ? 'mixed' : used.has('meta_insights') ? 'meta_insights' : 'ad_spend');

/**
 * Spend typed in on the Reports page (ad_spend, by India day) and synced Meta insights, by one rule at every level:
 * per campaign, Meta Ads uses synced insights where there are any and typed spend otherwise (other sources: typed);
 * a source's spend is the sum of its campaigns plus typed spend with no campaign name. For Meta Ads, typed spend with no
 * campaign name is left out while insights exist for the period, since it would count the same money twice.
 */
export function spendBook(p: Period, projectId = 0): SpendBook {
  const manual = all<{ source: string; campaign: string; amount: number }>(
    'SELECT source, campaign, SUM(amount_inr) AS amount FROM ad_spend WHERE spend_date >= ? AND spend_date <= ? AND (? = 0 OR project_id = ?) GROUP BY source, campaign',
    p.first, p.last, projectId, projectId,
  );
  // Meta insights are per campaign, not per project, so they are not used for one project.
  const meta = projectId ? [] : all<{ campaign: string; amount: number }>(
    'SELECT campaign, SUM(spend) AS amount FROM mkt_insights WHERE day >= ? AND day <= ? AND simulated = 0 GROUP BY campaign_id',
    p.first, p.last,
  );
  const metaTotal = meta.reduce((s, r) => s + (r.amount || 0), 0);
  const notes: string[] = [];
  if (projectId) notes.push('Meta insights are stored per campaign, not per project, so only spend typed in for this project is used.');

  const key = (c: string) => (c ?? '').trim().toLowerCase();
  const bySource = new Map<string, { total: Spend | null; campaigns: Map<string, Spend> }>();
  const names = new Set([...manual.map((r) => r.source), ...(metaTotal > 0 ? ['Meta Ads'] : [])]);
  for (const source of names) {
    const per = new Map<string, { typed: number; meta: number }>();
    let unnamedTyped = 0;
    let unnamedMeta = 0;
    for (const r of manual.filter((x) => x.source === source)) {
      if (!key(r.campaign)) { unnamedTyped += r.amount || 0; continue; }
      const c = per.get(key(r.campaign)) ?? { typed: 0, meta: 0 };
      c.typed += r.amount || 0;
      per.set(key(r.campaign), c);
    }
    if (source === 'Meta Ads') {
      for (const r of meta) {
        if (!key(r.campaign)) { unnamedMeta += r.amount || 0; continue; }
        const c = per.get(key(r.campaign)) ?? { typed: 0, meta: 0 };
        c.meta += r.amount || 0;
        per.set(key(r.campaign), c);
      }
      if (metaTotal > 0 && unnamedTyped > 0) {
        notes.push('Meta Ads spend typed in without a campaign name is left out because synced Meta insights cover this period.');
        unnamedTyped = 0;
      }
    }
    const used = new Set<'ad_spend' | 'meta_insights'>();
    const campaigns = new Map<string, Spend>();
    let sum = 0;
    for (const [name, c] of per) {
      const chosen: Spend | null = c.meta > 0 ? { amount: round(c.meta), from: 'meta_insights' } : c.typed > 0 ? { amount: round(c.typed), from: 'ad_spend' } : null;
      if (!chosen) continue;
      campaigns.set(name, chosen);
      used.add(chosen.from as 'ad_spend' | 'meta_insights');
      sum += chosen.amount;
    }
    if (unnamedMeta > 0) { used.add('meta_insights'); sum += unnamedMeta; }
    if (unnamedTyped > 0) { used.add('ad_spend'); sum += unnamedTyped; }
    bySource.set(source, { total: sum > 0 ? { amount: round(sum), from: fromOf(used) } : null, campaigns });
  }
  const sources = () => [...bySource.entries()].filter(([, v]) => v.total).map(([k]) => k);
  return {
    notes,
    source: (source) => bySource.get(source)?.total ?? null,
    campaign: (source, campaign) => (key(campaign) ? bySource.get(source)?.campaigns.get(key(campaign)) ?? null : null),
    sources,
    total: () => round(sources().reduce((s, src) => s + (bySource.get(src)?.total?.amount ?? 0), 0)),
  };
}

const costPer = (amount: number | null, n: number | null) => (amount != null && n ? Math.round(amount / n) : null);
function costs(amount: number | null, o: ReturnType<typeof outcomeOf>) {
  return {
    cost_per_lead_inr: costPer(amount, o.leads), cost_per_qualified_inr: costPer(amount, o.qualified),
    cost_per_site_visit_inr: costPer(amount, o.site_visits_done), cost_per_booking_inr: costPer(amount, o.bookings),
  };
}
const missingSpendNote = (source: string) => `No spend stored for ${source} in this period: use the ${
  source === 'Meta Ads' ? 'Meta Ads' : source === 'Google Ads' ? 'Google Ads' : source} connector or account figures for cost.`;

// ---------- Tools ----------
const LEVELS = ['campaign', 'adset', 'ad'] as const;
const campaignKey = (l: LeadFact, level: (typeof LEVELS)[number]) => ({
  source: l.source, utm_source: l.utm_source || null, campaign: l.utm_campaign || null,
  ...(level !== 'campaign' ? { adset: l.adset || null } : {}),
  ...(level === 'ad' ? { ad: l.ad || null, form: l.form_name || null } : {}),
});

const campaignResults: ReadTool = {
  name: 'campaign_results',
  label: 'Campaign results',
  kind: 'read',
  permission: 'reports.view',
  feature: 'reports',
  description: 'CRM results of the leads that came in during an India date period (default last 30 days), grouped by source and the exact '
    + 'campaign / ad set / ad names stored on the leads (choose `level`): leads, contacted, qualified, site visits, bookings and value, '
    + 'average minutes to first call. Includes stored Meta campaign ids where known, to match with the Meta Ads connector by name or id.',
  args: z.object({
    from: fromArg, to: toArg, source: sourceArg, project_id: projectArg, campaign: campaignText,
    level: z.enum(LEVELS).default('campaign').describe('campaign, adset or ad (ad also shows the lead form)'),
  }),
  run: (user, a) => {
    const p = periodFor(a);
    const leads = leadFacts(scopeOf(user), p, { source: a.source, project_id: a.project_id, campaign: a.campaign });
    const ids = metaCampaignIds();
    const rows = groupBy(leads, (l) => campaignKey(l, a.level)).map((g) => ({
      ...g.key,
      meta_campaign_id: g.key.campaign ? ids.get(g.key.campaign.toLowerCase()) ?? null : null,
      ...outcomeOf(g.leads),
    }));
    return {
      period: periodOut(p),
      level: a.level,
      totals: outcomeOf(leads),
      by_source: groupBy(leads, (l) => l.source).map((g) => ({ source: g.key, ...outcomeOf(g.leads) })),
      groups: capped(rows),
      notes: ['"qualified" uses the Reports page rule (past Contacted, not Unqualified or Did Not Respond).',
        'Names are exactly as stored on the leads; leads with no campaign name show campaign null.'],
    };
  },
};

const campaignCost: ReadTool = {
  name: 'campaign_cost',
  label: 'Campaign cost',
  kind: 'read',
  permission: 'reports.view',
  feature: 'reports',
  description: 'Cost per lead, per qualified lead, per site visit and per booking, by source and by campaign, for an India date period '
    + '(default last 30 days), using only the ad spend the CRM has stored (typed-in spend, and synced Meta insights). Says plainly where '
    + 'spend is missing so the Meta Ads or Google Ads connector figures can be used instead. Spend is visible to admins only.',
  args: z.object({ from: fromArg, to: toArg, source: sourceArg, project_id: projectArg }),
  run: (user, a) => {
    const p = periodFor(a);
    const leads = leadFacts(scopeOf(user), p, { source: a.source, project_id: a.project_id });
    const see = canSeeSpend(user);
    const book = spendBook(p, a.project_id ?? 0);
    const ids = metaCampaignIds();
    const notes: string[] = see ? [...book.notes] : [SPEND_HIDDEN];
    // Every source with leads, plus (for admins) every source with spend stored but no leads: money that brought nothing.
    const groups = groupBy(leads, (l) => l.source).map((g) => ({ key: g.key, leads: g.leads }));
    if (see) {
      for (const src of book.sources()) {
        if ((!a.source || a.source === src) && !groups.some((g) => g.key === src)) groups.push({ key: src, leads: [] });
      }
    }
    const bySource = groups.map((g) => {
      const o = outcomeOf(g.leads);
      const s = see ? book.source(g.key) : null;
      if (see && !s && (PAID_SOURCES as readonly string[]).includes(g.key)) notes.push(missingSpendNote(g.key));
      return { source: g.key, ...o, ...(see ? { spend_inr: s?.amount ?? null, spend_from: s?.from ?? null, ...costs(s?.amount ?? null, o) } : {}) };
    });
    const byCampaign = groupBy(leads.filter((l) => l.utm_campaign), (l) => ({ source: l.source, campaign: l.utm_campaign })).map((g) => {
      const o = outcomeOf(g.leads);
      const s = see ? book.campaign(g.key.source, g.key.campaign) : null;
      return {
        ...g.key, meta_campaign_id: ids.get(g.key.campaign.toLowerCase()) ?? null, ...o,
        ...(see ? { spend_inr: s?.amount ?? null, spend_from: s?.from ?? null, ...costs(s?.amount ?? null, o) } : {}),
      };
    });
    const totals = outcomeOf(leads);
    const totalSpend = see ? bySource.reduce((sum, r: any) => sum + (r.spend_inr ?? 0), 0) : null;
    if (see && byCampaign.some((c: any) => c.spend_inr == null)) notes.push('Some campaigns have no spend stored by campaign name; their cost fields are null.');
    return {
      period: periodOut(p),
      spend_visible: see,
      totals: { ...totals, ...(see ? { spend_inr: round(totalSpend ?? 0), ...costs(totalSpend || null, totals) } : {}) },
      by_source: bySource,
      by_campaign: capped(byCampaign),
      notes,
    };
  },
};

const FUNNEL_STEPS = ['leads', 'contacted', 'qualified', 'site_visit_scheduled', 'site_visit_done', 'booked'] as const;
const stageIndex = (stage: string) => ['Not Contacted', 'Contacted', 'Qualified', 'Site Visit Scheduled', 'Site Visit Done', 'Working Deal', 'Booked'].indexOf(stage);
function funnelOf(leads: LeadFact[]) {
  const reached = {
    leads: leads.length,
    contacted: leads.filter((l) => l.first_response_at || l.first_call_at || stageIndex(l.stage) >= 1).length,
    qualified: leads.filter((l) => stageIndex(l.stage) >= 2 || l.visit_planned || l.bookings).length,
    site_visit_scheduled: leads.filter((l) => stageIndex(l.stage) >= 3 || l.visit_planned || l.bookings).length,
    site_visit_done: leads.filter((l) => stageIndex(l.stage) >= 4 || l.visited || l.bookings).length,
    booked: leads.filter((l) => l.stage === 'Booked' || l.bookings).length,
  };
  return {
    reached,
    percent_of_leads: Object.fromEntries(FUNNEL_STEPS.slice(1).map((k) => [k, pct(reached[k], reached.leads)])),
    step_conversion_percent: Object.fromEntries(FUNNEL_STEPS.slice(1).map((k, i) => [k, pct(reached[k], reached[FUNNEL_STEPS[i]])])),
    dropped: { lost: leads.filter((l) => l.stage === 'Lost').length, unqualified: leads.filter((l) => l.stage === 'Unqualified').length,
      did_not_respond: leads.filter((l) => l.stage === 'Did Not Respond').length },
  };
}

const funnel: ReadTool = {
  name: 'funnel',
  label: 'Sales funnel',
  kind: 'read',
  permission: 'reports.view',
  feature: 'reports',
  description: 'The stage funnel of leads that came in during an India date period (default last 30 days): how many reached contacted, '
    + 'qualified, site visit scheduled, site visit done and booked, % of leads and step-to-step conversion, plus lost / unqualified, '
    + 'overall and split by source, project, owner or campaign.',
  args: z.object({
    from: fromArg, to: toArg, by: z.enum(['source', 'project', 'owner', 'campaign']).default('source'), source: sourceArg, project_id: projectArg,
  }),
  run: (user, a) => {
    const p = periodFor(a);
    const scope = scopeOf(user);
    const leads = leadFacts(scope, p, { source: a.source, project_id: a.project_id });
    // Per person a shared lead counts for everyone on it, each with their own stage.
    const each = a.by === 'owner' && anyShared() ? leadFacts(perPerson(scope), p, { source: a.source, project_id: a.project_id }) : leads;
    const keyOf = (l: LeadFact) => (a.by === 'source' ? l.source : a.by === 'project' ? l.project ?? '(no project)'
      : a.by === 'owner' ? l.owner ?? '(no owner)' : l.utm_campaign || '(no campaign name)');
    return {
      period: periodOut(p),
      by: a.by,
      overall: funnelOf(leads),
      current_stage: Object.fromEntries(STAGES.map((s) => [s, leads.filter((l) => l.stage === s).length]).filter(([, n]) => n)),
      groups: capped(groupBy(each, keyOf).map((g) => ({ [a.by]: g.key, ...funnelOf(g.leads) }))),
      notes: ['A lead counts as reaching a step if its stage is there or past it, or it has a site visit or booking that shows it did.'],
    };
  },
};

const lostReasons: ReadTool = {
  name: 'lost_reasons',
  label: 'Lost reasons',
  kind: 'read',
  permission: 'reports.view',
  feature: 'reports',
  description: 'Why leads were lost in an India date period (default last 30 days): leads moved to Lost or Unqualified in the period, counted '
    + 'by lost reason and by source; and the last call result (disposition) of leads worked in the period, by source.',
  args: z.object({ from: fromArg, to: toArg, source: sourceArg, project_id: projectArg }),
  run: (user, a) => {
    const p = periodFor(a);
    const scope = scopeOf(user);
    const extra = `${a.source ? ' AND l.source = ?' : ''}${a.project_id ? ' AND l.project_id = ?' : ''}`;
    const extraParams = [...(a.source ? [a.source] : []), ...(a.project_id ? [a.project_id] : [])];
    const lost = all<{ source: string; stage: string; reason: string }>(
      `SELECT l.source, l.stage, CASE WHEN l.stage = 'Lost' THEN COALESCE(NULLIF(l.lost_reason, ''), '(no reason given)') ELSE '(unqualified)' END AS reason
       FROM ${scope.from} l WHERE ${scope.sql}${extra} AND l.merged_into IS NULL AND l.stage IN ('Lost','Unqualified')
         AND EXISTS (SELECT 1 FROM activities a WHERE a.lead_id = l.id AND a.type = 'stage' AND (a.title LIKE '%→ Lost%' OR a.title LIKE '%→ Unqualified%')
           AND ${scope.sees('activities', 'a')} AND a.created_at >= ? AND a.created_at < ?)`,
      ...scope.params, ...extraParams, p.from, p.to,
    );
    const dispositions = all<{ source: string; disposition: string; n: number }>(
      `SELECT l.source, l.last_disposition AS disposition, COUNT(*) n FROM ${scope.from} l WHERE ${scope.sql}${extra} AND l.merged_into IS NULL
       AND l.last_disposition != '' AND l.last_activity_at >= ? AND l.last_activity_at < ? GROUP BY l.source, l.last_disposition`,
      ...scope.params, ...extraParams, p.from, p.to,
    );
    const count = <T>(rows: T[], key: (r: T) => string, n: (r: T) => number = () => 1) => {
      const m = new Map<string, number>();
      for (const r of rows) m.set(key(r), (m.get(key(r)) ?? 0) + n(r));
      return [...m.entries()].sort((x, y) => y[1] - x[1]);
    };
    const bySource = count(lost, (r) => r.source).slice(0, CAP).map(([source, total]) => ({
      source, total, reasons: Object.fromEntries(count(lost.filter((r) => r.source === source), (r) => r.reason)),
    }));
    return {
      period: periodOut(p),
      totals: { lost: lost.filter((r) => r.stage === 'Lost').length, unqualified: lost.filter((r) => r.stage === 'Unqualified').length },
      by_reason: count(lost, (r) => r.reason).map(([reason, leads]) => ({ reason, leads })),
      by_source: bySource,
      last_call_results: count(dispositions, (r) => r.disposition, (r) => r.n).slice(0, CAP).map(([disposition, leads]) => ({
        disposition, leads, by_source: Object.fromEntries(dispositions.filter((r) => r.disposition === disposition).map((r) => [r.source, r.n])),
      })),
    };
  },
};

// ---------- This period against the one before ----------
type Keyed = Map<string, number>;
interface Numbers {
  totals: { leads: number; contacted: number; qualified: number; site_visits_done: number | null; bookings: number | null; booking_value_lakhs: number | null; calls_made: number; spend_inr: number | null };
  by: Record<'source' | 'campaign' | 'owner', Record<'leads' | 'site_visits_done' | 'bookings', Keyed>>;
}
function numbersFor(user: SessionUser, p: Period, projectId: number): Numbers {
  const scope = scopeOf(user);
  const onIt = (person: string) => (projectId ? ` AND ${onProject(person)}` : '');
  const params = [...scope.params, ...(projectId ? [projectId] : [])];
  const leads = leadFacts(scope, p, { project_id: projectId || undefined });
  const each = anyShared() ? leadFacts(perPerson(scope), p, { project_id: projectId || undefined }) : leads;
  const bump = (m: Keyed, k: string, n = 1) => m.set(k, (m.get(k) ?? 0) + n);
  const empty = () => ({ leads: new Map(), site_visits_done: new Map(), bookings: new Map() }) as Record<'leads' | 'site_visits_done' | 'bookings', Keyed>;
  const by = { source: empty(), campaign: empty(), owner: empty() };
  const keys = (r: { source: string; campaign: string; owner: string | null }) => ({ source: r.source, campaign: r.campaign || '(no campaign name)', owner: r.owner ?? '(no owner)' });
  for (const l of leads) { const k = keys({ source: l.source, campaign: l.utm_campaign, owner: null }); bump(by.source.leads, k.source); bump(by.campaign.leads, k.campaign); }
  for (const l of each) bump(by.owner.leads, l.owner ?? '(no owner)');
  const visitsOn = featureOn('visits');
  const bookingsOn = featureOn('bookings');
  const visits = visitsOn ? all<{ source: string; campaign: string; owner: string | null }>(
    `SELECT l.source, l.utm_campaign AS campaign, u.name AS owner FROM site_visits v JOIN ${scope.from} l ON l.id = v.lead_id LEFT JOIN users u ON u.id = ${creditTo('site_visits', 'v', 'l.owner_id')}
     WHERE ${scope.sql}${onIt(creditTo('site_visits', 'v', 'l.owner_id'))} AND ${scope.sees('site_visits', 'v')} AND v.status IN ('Checked In','Completed') AND v.scheduled_at >= ? AND v.scheduled_at < ?`, ...params, p.from, p.to,
  ) : [];
  for (const v of visits) { const k = keys(v); bump(by.source.site_visits_done, k.source); bump(by.campaign.site_visits_done, k.campaign); bump(by.owner.site_visits_done, k.owner); }
  const bookings = bookingsOn ? all<{ source: string; campaign: string; owner: string | null; lakhs: number }>(
    `SELECT l.source, l.utm_campaign AS campaign, u.name AS owner, b.amount_lakhs AS lakhs FROM bookings b JOIN ${scope.from} l ON l.id = b.lead_id LEFT JOIN users u ON u.id = ${creditTo('bookings', 'b', 'l.owner_id')}
     WHERE ${scope.sql}${onIt(creditTo('bookings', 'b', 'l.owner_id'))} AND ${scope.sees('bookings', 'b')} AND b.status = 'active' AND b.created_at >= ? AND b.created_at < ?`, ...params, p.from, p.to,
  ) : [];
  for (const b of bookings) { const k = keys(b); bump(by.source.bookings, k.source); bump(by.campaign.bookings, k.campaign); bump(by.owner.bookings, k.owner); }
  const calls = all<{ n: number }>(`WITH t AS (${TOUCHES}) SELECT COUNT(*) n FROM t JOIN ${scope.from} l ON l.id = t.lead_id
    WHERE ${scope.sql}${onIt('t.user_id')} AND ${workOn(user, 't.lead_id', 't.user_id')}`, p.from, p.to, p.from, p.to, ...params)[0]?.n ?? 0;
  let spend: number | null = null;
  if (canSeeSpend(user)) {
    const book = spendBook(p, projectId);
    // Same spend as campaign_cost: every source with spend stored, whether or not it brought leads.
    spend = book.total();
  }
  const o = outcomeOf(leads);
  return {
    totals: {
      leads: o.leads, contacted: o.contacted, qualified: o.qualified,
      site_visits_done: visitsOn ? visits.length : null, bookings: bookingsOn ? bookings.length : null,
      booking_value_lakhs: bookingsOn ? round(bookings.reduce((s, b) => s + (b.lakhs || 0), 0)) : null,
      calls_made: calls, spend_inr: spend,
    },
    by,
  };
}

const periodCompare: ReadTool = {
  name: 'period_compare',
  label: 'Compare with the period before',
  kind: 'read',
  permission: 'reports.view',
  feature: 'reports',
  description: 'An India date period (default last 30 days) against the same number of days just before it: leads, contacted, qualified, site '
    + 'visits done, bookings and value, calls made and stored ad spend (admins only), with the change, and the biggest changes by source, '
    + 'campaign and person.',
  args: z.object({ from: fromArg, to: toArg, project_id: projectArg }),
  run: (user, a) => {
    const p = periodFor(a);
    const before = previousOf(p);
    const now = numbersFor(user, p, a.project_id ?? 0);
    const then = numbersFor(user, before, a.project_id ?? 0);
    const change = (x: number | null, y: number | null) => (x == null || y == null ? null : { now: x, before: y, change: round(x - y), change_percent: y ? round(((x - y) / y) * 100, 1) : null });
    const totals = Object.fromEntries(Object.keys(now.totals).map((k) => [k, change((now.totals as any)[k], (then.totals as any)[k])]));
    const moves: { by: string; name: string; metric: string; now: number; before: number; change: number; change_percent: number | null }[] = [];
    for (const dim of ['source', 'campaign', 'owner'] as const) {
      for (const metric of ['leads', 'site_visits_done', 'bookings'] as const) {
        const x = now.by[dim][metric];
        const y = then.by[dim][metric];
        for (const name of new Set([...x.keys(), ...y.keys()])) {
          const n = x.get(name) ?? 0;
          const b = y.get(name) ?? 0;
          if (n !== b) moves.push({ by: dim, name, metric, now: n, before: b, change: n - b, change_percent: b ? round(((n - b) / b) * 100, 1) : null });
        }
      }
    }
    moves.sort((m1, m2) => Math.abs(m2.change) - Math.abs(m1.change) || m2.now - m1.now);
    return {
      period: periodOut(p),
      previous_period: periodOut(before),
      totals,
      biggest_changes: capped(moves, 15),
      notes: [
        'Leads, contacted and qualified follow the leads that came in during each period; visits, bookings and calls count what happened in it.',
        ...(canSeeSpend(user) ? [] : [SPEND_HIDDEN]),
      ],
    };
  },
};

export const CAMPAIGN_TOOLS: ReadTool[] = [campaignResults, campaignCost, funnel, lostReasons, periodCompare];
