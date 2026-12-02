// Lead score with reasons: every point has a reason, a source and a time, the weights are set by an admin,
// and the temperature is decided by the rules or by a person. AI only ever suggests; a person confirms.
import { all, get, getSetting, nowIso, run, setSetting, tx } from '../db.ts';
import { notify } from './core.ts';

export type Temperature = 'Hot' | 'Warm' | 'Cold';

/** What earns points. Each has a label, where the fact comes from, and a default weight an admin can change. */
export const FACTORS = {
  budget: { label: 'Budget shared', source: 'Lead details', weight: 15 },
  configuration: { label: 'Configuration known', source: 'Lead details', weight: 10 },
  project: { label: 'Project chosen', source: 'Lead details', weight: 10 },
  timeline: { label: 'Buying within 3 months', source: 'Lead details', weight: 15 },
  trusted_source: { label: 'Referral, walk-in or channel partner', source: 'Lead source', weight: 10 },
  spoke: { label: 'Spoke on a call', source: 'Calls', weight: 10 },
  replies: { label: 'Replied on WhatsApp (per reply)', source: 'WhatsApp', weight: 5 },
  visit_booked: { label: 'Site visit booked', source: 'Site visits', weight: 10 },
  visited: { label: 'Visited the site', source: 'Site visits', weight: 25 },
  negotiation: { label: 'In negotiation', source: 'Stage', weight: 15 },
} as const;
export type FactorKey = keyof typeof FACTORS;

export interface ScoringRules { weights: Record<FactorKey, number>; replies_max: number; hot: number; warm: number; low_stage_cap: number }

export const DEFAULT_RULES: ScoringRules = {
  weights: Object.fromEntries(Object.entries(FACTORS).map(([k, f]) => [k, f.weight])) as Record<FactorKey, number>,
  replies_max: 15,
  hot: 75,
  warm: 45,
  low_stage_cap: 20,
};

export function scoringRules(): ScoringRules {
  const saved = getSetting<Partial<ScoringRules>>('score_rules', {});
  return { ...DEFAULT_RULES, ...saved, weights: { ...DEFAULT_RULES.weights, ...(saved.weights ?? {}) } };
}

/** Stages where a lead cannot be warm, whatever else is true. Unqualified is a stage of its own, not a temperature. */
const LOW_STAGES = ['Unqualified', 'Lost', 'Did Not Respond'];

export const temperatureFor = (score: number, r = scoringRules()): Temperature => (score >= r.hot ? 'Hot' : score >= r.warm ? 'Warm' : 'Cold');

/** The points this lead earns now, by factor. A low stage adds a negative "cap" entry, so the total is explained too. */
export function factorsFor(leadId: number, r = scoringRules()) {
  const l = get<any>('SELECT * FROM leads WHERE id = ?', leadId);
  if (!l) return null;
  const c = get<any>(
    `SELECT
      (SELECT COUNT(*) FROM site_visits WHERE lead_id = ? AND status IN ('Checked In','Completed')) AS visits,
      (SELECT COUNT(*) FROM site_visits WHERE lead_id = ? AND status IN ('Scheduled','Confirmed')) AS booked,
      (SELECT COUNT(*) FROM wa_messages WHERE lead_id = ? AND direction = 'in') AS replies,
      (SELECT COUNT(*) FROM activities WHERE lead_id = ? AND type = 'call' AND title LIKE '%Connected%') AS connects`,
    leadId, leadId, leadId, leadId,
  )!;
  const f: Record<string, number> = {};
  const w = r.weights;
  if (l.budget_lakhs) f.budget = w.budget;
  if (l.configuration) f.configuration = w.configuration;
  if (l.project_id) f.project = w.project;
  if (['Immediately', 'Within 3 months'].includes(l.timeline)) f.timeline = w.timeline;
  if (['Referral', 'Walk-in', 'Channel Partner'].includes(l.source)) f.trusted_source = w.trusted_source;
  if (c.connects) f.spoke = w.spoke;
  if (c.replies) f.replies = Math.min(r.replies_max, c.replies * w.replies);
  if (c.visits) f.visited = w.visited;
  else if (c.booked) f.visit_booked = w.visit_booked;
  if (l.stage === 'Working Deal') f.negotiation = w.negotiation;
  for (const k of Object.keys(f)) if (!f[k]) delete f[k]; // a weight set to 0 is simply not counted
  let total = Object.values(f).reduce((s, n) => s + n, 0);
  if (LOW_STAGES.includes(l.stage) && total > r.low_stage_cap) { f.stage_cap = r.low_stage_cap - total; total = r.low_stage_cap; }
  if (total > 100) { f.max_cap = 100 - total; total = 100; }
  return { lead: l, factors: f, score: Math.max(0, total) };
}

const labelOf = (key: string, lead?: any) =>
  key === 'stage_cap' ? `Stage "${lead?.stage ?? ''}" limits the score` : key === 'max_cap' ? 'Score tops out at 100' : FACTORS[key as FactorKey]?.label ?? key;
const sourceOf = (key: string) => (key === 'stage_cap' ? 'Stage' : key === 'max_cap' ? 'Scoring' : FACTORS[key as FactorKey]?.source ?? 'Scoring');

/**
 * Works the score out again and records what changed: one event per factor that came, went or moved, with its points.
 * The temperature follows the score unless a person has set it. A lead that turns Hot is told to its owner,
 * except in bulk passes (`quiet`).
 */
export function rescore(leadId: number, opts: { quiet?: boolean; source?: string; reason?: string; actorId?: number | null } = {}) {
  const r = scoringRules();
  const out = factorsFor(leadId, r);
  if (!out) return;
  const { lead: l, factors, score } = out;
  const before: Record<string, number> = l.score_factors ? JSON.parse(l.score_factors) : {};
  // Belt and braces for the switch to the new lines: a lead Hot under the earlier scoring is kept Hot, never quietly dropped.
  if (l.temperature_set_by == null && l.score_factors == null && l.temperature === 'Hot' && !LOW_STAGES.includes(l.stage) && getSetting('score_model', 0) < 2) {
    run(`UPDATE leads SET temperature_set_by = ?, temperature_set_at = ?, temperature_note = 'Kept Hot from the earlier scoring', hot_at = COALESCE(hot_at, updated_at, created_at) WHERE id = ?`,
      KEPT_FROM_EARLIER, nowIso(), leadId);
    l.temperature_set_by = KEPT_FROM_EARLIER;
  }
  // A temperature set by a person (or kept from the earlier scoring) holds, until the lead is lost, unqualified or
  // stops responding: then it is released, so a dead lead never stays Hot and protected.
  const released = l.temperature_set_by != null && LOW_STAGES.includes(l.stage);
  const manual = l.temperature_set_by != null && !released;
  const temperature = manual ? (l.temperature as Temperature) : temperatureFor(score, r);
  const turnedHot = temperature === 'Hot' && l.temperature !== 'Hot';
  const reasons = Object.entries(factors).filter(([, n]) => n > 0).map(([k]) => labelOf(k, l).toLowerCase());

  tx(() => {
    const at = nowIso();
    const add = (points: number, reason: string, source: string) =>
      run('INSERT INTO score_events(lead_id, points, reason, source, score_after, temperature_after, actor_id, created_at) VALUES(?, ?, ?, ?, ?, ?, ?, ?)',
        leadId, points, reason, source, score, temperature, opts.actorId ?? null, at);
    if (l.score_factors == null) {
      // First time under these rules: one line with the whole working-out, instead of a burst of "new" points.
      const working = `Score worked out: ${Object.entries(factors).map(([k, n]) => `${labelOf(k, l)} ${n > 0 ? '+' : ''}${n}`).join(', ') || 'nothing known yet'}`;
      const moved = temperature !== l.temperature ? ` (was ${l.temperature}, now ${temperature})` : '';
      add(score - (l.score ?? 0), `${opts.reason ? `${opts.reason}. ` : ''}${working}${moved}`, opts.source ?? 'Scoring');
    } else {
      let anyMoved = false;
      for (const key of new Set([...Object.keys(before), ...Object.keys(factors)])) {
        const diff = (factors[key] ?? 0) - (before[key] ?? 0);
        if (!diff) continue;
        anyMoved = true;
        const reason = opts.reason ?? (factors[key] == null ? `${labelOf(key, l)}: no longer true` : before[key] == null ? labelOf(key, l) : `${labelOf(key, l)} (now ${factors[key]})`);
        add(diff, reason, opts.source ?? sourceOf(key));
      }
      if (temperature !== l.temperature && !manual && !anyMoved && !released) {
        add(0, opts.reason ?? `Now ${temperature}: the Hot and Warm lines changed`, opts.source ?? 'Scoring');
      }
    }
    if (released) add(0, `Stage "${l.stage}": the temperature set earlier is released and follows the score again`, 'Stage');
    run(`UPDATE leads SET score = ?, temperature = ?, score_reason = ?, score_factors = ?,
           hot_at = CASE WHEN ? THEN ? WHEN ? = 'Hot' AND hot_at IS NULL THEN ? ELSE hot_at END,
           temperature_set_by = CASE WHEN ? THEN NULL ELSE temperature_set_by END,
           temperature_set_at = CASE WHEN ? THEN NULL ELSE temperature_set_at END,
           temperature_note = CASE WHEN ? THEN '' ELSE temperature_note END
         WHERE id = ?`,
      score, temperature, reasons.join(', '), JSON.stringify(factors), turnedHot ? 1 : 0, at, temperature, at,
      released ? 1 : 0, released ? 1 : 0, released ? 1 : 0, leadId);
  });
  if (turnedHot && !opts.quiet && l.owner_id && l.stage !== 'Booked') {
    notify(l.owner_id, 'Lead turned hot', `${l.name}: ${reasons.slice(0, 3).join(', ') || 'score ' + score}. Call now.`, `/leads/${leadId}`);
  }
}

let rescoring: Promise<number> | null = null;
let again: { reason: string; actorId: number | null } | null = null;

/**
 * Every lead again, quietly, in small batches that give way to other requests in between, so the CRM never freezes.
 * Never two at once: a change that arrives mid-run is done straight after.
 */
export function rescoreAll(reason: string, actorId: number | null = null): Promise<number> {
  if (rescoring) { again = { reason, actorId }; return rescoring; }
  rescoring = (async () => {
    let n = 0;
    let next: { reason: string; actorId: number | null } | null = { reason, actorId };
    try {
      while (next) {
        const job = next;
        again = null;
        const ids = all<{ id: number }>('SELECT id FROM leads WHERE deleted_at IS NULL ORDER BY id').map((x) => x.id);
        for (let i = 0; i < ids.length; i += 200) {
          tx(() => { for (const id of ids.slice(i, i + 200)) rescore(id, { quiet: true, source: 'Scoring rules', reason: job.reason, actorId: job.actorId }); });
          await new Promise((done) => setImmediate(done));
        }
        n = ids.length;
        next = again;
      }
      return n;
    } finally {
      rescoring = null;
    }
  })();
  return rescoring;
}

/** System marker for a Hot kept from the earlier scoring: no person, but it holds until someone hands it back. */
export const KEPT_FROM_EARLIER = 0;

/**
 * At start-up, before anything else can rescore a lead: leads that are Hot today stay Hot, marked "kept from the
 * earlier scoring", so nobody loses a hot lead or its protection when the Hot line moves to 75. Once only.
 */
export function keepExistingHotOnce() {
  if (getSetting('score_kept_v2', false)) return 0;
  const kept = run(
    `UPDATE leads SET temperature_set_by = ?, temperature_set_at = ?, temperature_note = 'Kept Hot from the earlier scoring',
       hot_at = COALESCE(hot_at, updated_at, created_at)
     WHERE temperature = 'Hot' AND temperature_set_by IS NULL AND deleted_at IS NULL AND stage NOT IN ('Unqualified','Lost','Did Not Respond')`,
    KEPT_FROM_EARLIER, nowIso(),
  ).changes as number;
  setSetting('score_kept_v2', true);
  return kept;
}

/** Then, in the background: every lead worked out once on the new lines, and admins told how many Hot leads were kept. */
let upgrading = false;
export async function upgradeScoringOnce() {
  if (upgrading || getSetting('score_model', 0) >= 2) return 0;
  upgrading = true;
  try {
    keepExistingHotOnce();
    const kept = get<{ n: number }>(`SELECT COUNT(*) n FROM leads WHERE temperature_set_by = ? AND deleted_at IS NULL`, KEPT_FROM_EARLIER)!.n;
    const r = scoringRules();
    const n = await rescoreAll(`Scoring updated: Hot is ${r.hot}+, Warm ${r.warm}-${r.hot - 1}`);
    setSetting('score_model', 2);
    if (kept) {
      for (const a of all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`)) {
        notify(a.id, 'Lead scoring updated', `${kept} hot lead${kept > 1 ? 's were' : ' was'} kept Hot from the earlier scoring. Open one and choose "Follow the score again" to use the new ${r.hot}+ line.`, '/hot', { push: false });
      }
    }
    return n;
  } finally {
    upgrading = false;
  }
}

/** A person sets the temperature (or hands it back to the rules with null). Recorded with who, when and why. */
export function setTemperature(leadId: number, temperature: Temperature | null, actor: { id: number; name: string }, note = '') {
  const l = get<any>('SELECT id, score, temperature FROM leads WHERE id = ?', leadId)!;
  if (temperature) {
    run('UPDATE leads SET temperature_set_by = ?, temperature_set_at = ?, temperature_note = ? WHERE id = ?', actor.id, nowIso(), note, leadId);
    if (temperature !== l.temperature) run('UPDATE leads SET temperature = ?, hot_at = CASE WHEN ? THEN ? ELSE hot_at END WHERE id = ?', temperature, temperature === 'Hot' ? 1 : 0, nowIso(), leadId);
    else if (temperature === 'Hot') run('UPDATE leads SET hot_at = COALESCE(hot_at, ?) WHERE id = ?', nowIso(), leadId);
    run('INSERT INTO score_events(lead_id, points, reason, source, score_after, temperature_after, actor_id) VALUES(?, 0, ?, ?, ?, ?, ?)',
      leadId, `Set to ${temperature} by ${actor.name}${note ? `: ${note}` : ''}`, 'Person', l.score, temperature, actor.id);
  } else {
    run('UPDATE leads SET temperature_set_by = NULL, temperature_set_at = NULL, temperature_note = ? WHERE id = ?', '', leadId);
    run('INSERT INTO score_events(lead_id, points, reason, source, score_after, temperature_after, actor_id) VALUES(?, 0, ?, ?, ?, ?, ?)',
      leadId, `Temperature handed back to the score by ${actor.name}`, 'Person', l.score, l.temperature, actor.id);
    rescore(leadId, { quiet: true });
  }
}

/** AI found something about a lead's temperature. It waits as a suggestion until a person confirms or dismisses it. */
export function suggestTemperature(leadId: number, value: Temperature, reason: string, source: string) {
  const current = get<any>('SELECT temperature FROM leads WHERE id = ?', leadId);
  if (!current || current.temperature === value) return false;
  run(`UPDATE lead_suggestions SET status = 'replaced', decided_at = ? WHERE lead_id = ? AND kind = 'temperature' AND status = 'pending'`, nowIso(), leadId);
  run(`INSERT INTO lead_suggestions(lead_id, kind, value, reason, source) VALUES(?, 'temperature', ?, ?, ?)`, leadId, value, reason.slice(0, 300), source);
  return true;
}

// ---------- Hot lead board ----------
export const BOARD_COLUMNS = ['New', 'Not called', 'Awaiting follow-up', 'Visits', 'Negotiation', 'At risk', 'Converted', 'Lost'] as const;

/** Where a hot lead sits on the board, and why. One column each, so nothing is counted twice. */
export function boardColumn(l: { stage: string; first_response_at: string | null; last_activity_at: string | null; hot_at: string | null; next_due: string | null; overdue: number }, now = Date.now()) {
  const age = (t: string | null) => (t ? (now - Date.parse(`${t.replace(' ', 'T')}Z`)) / 86400000 : Infinity);
  if (l.stage === 'Booked') return { column: 'Converted', why: 'Booked' };
  if (l.stage === 'Lost') return { column: 'Lost', why: 'Marked lost' };
  if (l.stage === 'Working Deal') return { column: 'Negotiation', why: 'In negotiation' };
  if (l.stage === 'Site Visit Scheduled' || l.stage === 'Site Visit Done') return { column: 'Visits', why: l.stage };
  if (!l.first_response_at) return { column: 'Not called', why: 'Nobody has called yet' };
  if (l.overdue) return { column: 'At risk', why: 'Follow-up overdue' };
  if (age(l.last_activity_at) >= 3) return { column: 'At risk', why: `Nothing done for ${Math.floor(age(l.last_activity_at))} days` };
  if (l.next_due) return { column: 'Awaiting follow-up', why: 'Follow-up planned' };
  if (age(l.hot_at) <= 2) return { column: 'New', why: 'Turned hot recently' };
  return { column: 'At risk', why: 'No follow-up planned' };
}
