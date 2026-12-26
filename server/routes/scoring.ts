// Lead score with reasons, temperature set by a person, AI suggestions to confirm, scoring weights, and the hot lead board.
import { Router } from 'express';
import { z } from 'zod';
import { HttpError } from '../auth.ts';
import { all, get, nowIso, run, setSetting } from '../db.ts';
import { audit, broadcast, presentLead } from '../services/core.ts';
import { clauseSql, leadFilters } from '../services/filters.ts';
import {
  canSeeWork, isShared, leadView, listedTaskSql, partFor, partLead, personOf, personSql, viewLead, workLead, workOwnerOf, workSql,
} from '../services/sharedLeads.ts';
import { BOARD_COLUMNS, DEFAULT_RULES, FACTORS, KEPT_FROM_EARLIER, boardColumn, factorsFor, rescoreAll, scoringRules, setTemperature, type Temperature } from '../services/scoring.ts';
import { asHolder, assertMayDecideTemperature, setLeadTemperature } from '../services/leadWrites.ts';
import { nameFor } from '../services/phoneCalls.ts';

export const scoring = Router();
const id = (v: string) => Number(v);

/** Why a lead has its score: the points now, the history of changes, who set the temperature, and AI suggestions waiting. */
scoring.get('/leads/:id/score', (req, res) => {
  const found = viewLead(req.user, id(req.params.id));
  const r = scoringRules();
  // On a shared lead: one person's own score. An admin who does not choose a person gets the summary on the lead.
  const asked = Number(req.query.person) || null;
  const part = isShared(found.id) && (req.user.role !== 'admin' || asked) ? partFor(req.user, found, asked, true) : null;
  const lead = part ? partLead(found.id, part.user_id) : found;
  const now = part ? factorsFor(lead.id, r, part.user_id)!
    : isShared(lead.id) ? { factors: JSON.parse(lead.score_factors || '{}') as Record<string, number> } : factorsFor(lead.id, r)!;
  const ofPart = (table: 'score_events' | 'lead_suggestions', a: string) => `${workSql(req.user, table, a)}${part ? ` AND ${personOf(table, a)} = ${part.user_id}` : ''}`;
  const label = (k: string) => (k === 'stage_cap' ? `Stage "${lead.stage}" limits the score` : k === 'max_cap' ? 'Score tops out at 100' : FACTORS[k as keyof typeof FACTORS]?.label ?? k);
  res.json({
    score: lead.score, temperature: lead.temperature,
    lines: { hot: r.hot, warm: r.warm },
    factors: Object.entries(now.factors).map(([key, points]) => ({ key, label: label(key), points })),
    set_by: lead.temperature_set_by != null ? {
      name: lead.temperature_set_by === KEPT_FROM_EARLIER ? 'Earlier scoring' : nameFor(req.user, lead.id, lead.temperature_set_by) || 'Someone',
      at: lead.temperature_set_at, note: lead.temperature_note,
    } : null,
    can_decide: (() => { try { mayDecide(req.user, asHolder(req.user, found, lead)); return true; } catch { return false; } })(),
    events: all(
      `SELECT e.id, e.points, e.reason, e.source, e.score_after, e.temperature_after, e.created_at, ${personSql(req.user, 'u', 'e.lead_id')} AS actor
       FROM score_events e LEFT JOIN users u ON u.id = e.actor_id WHERE e.lead_id = ? AND ${ofPart('score_events', 'e')} ORDER BY e.id DESC LIMIT 50`, lead.id,
    ),
    suggestions: all(`SELECT s.id, s.kind, s.value, s.reason, s.source, s.created_at FROM lead_suggestions s WHERE s.lead_id = ? AND s.status = 'pending' AND ${ofPart('lead_suggestions', 's')} ORDER BY s.id DESC`, lead.id),
  });
});

/** Who may decide a lead's temperature: its owner, or a manager (the rule lives in services/leadWrites.ts). */
const mayDecide = assertMayDecideTemperature;

/** A person sets the temperature, or hands it back to the score (temperature null). */
scoring.post('/leads/:id/temperature', (req, res) => {
  setLeadTemperature({ user: req.user, ip: req.ip }, id(req.params.id), req.body);
  res.json({ ok: true });
});

/** Confirm or dismiss an AI suggestion. Only a confirmation changes the lead. */
scoring.post('/suggestions/:id/:decision', (req, res) => {
  const decision = z.enum(['accept', 'dismiss']).parse(req.params.decision);
  const s = get<any>(`SELECT * FROM lead_suggestions WHERE id = ? AND status = 'pending'`, id(req.params.id));
  if (!s || !canSeeWork(req.user, 'lead_suggestions', s.id)) throw new HttpError(404, 'This suggestion was already handled.');
  const found = workLead(req.user, s.lead_id);
  const part = partFor(req.user, found, workOwnerOf('suggestion', s.id) ?? (Number(req.body?.person_id) || null));
  const lead = part ? partLead(found.id, part.user_id) : found;
  mayDecide(req.user, asHolder(req.user, found, lead));
  run('UPDATE lead_suggestions SET status = ?, decided_by = ?, decided_at = ? WHERE id = ?', decision === 'accept' ? 'accepted' : 'dismissed', req.user.id, nowIso(), s.id);
  if (decision === 'accept' && s.kind === 'temperature') {
    setTemperature(lead.id, s.value as Temperature, { id: req.user.id, name: req.user.name }, `confirmed ${s.source} suggestion`, part?.user_id);
  }
  audit(req, `lead.suggestion_${decision}`, 'lead', lead.id, `${s.kind}: ${s.value} (${s.source})`);
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- Scoring weights (admin) ----------
const adminOnly = (role: string) => { if (role !== 'admin') throw new HttpError(403, 'Only an admin can change scoring.'); };

scoring.get('/scoring', (req, res) => {
  adminOnly(req.user.role);
  res.json({ rules: scoringRules(), defaults: DEFAULT_RULES, factors: Object.entries(FACTORS).map(([key, f]) => ({ key, label: f.label, source: f.source })) });
});

scoring.put('/scoring', (req, res) => {
  adminOnly(req.user.role);
  const weight = z.number().int().min(0).max(100);
  const b = z.object({
    weights: z.object(Object.fromEntries(Object.keys(FACTORS).map((k) => [k, weight])) as Record<keyof typeof FACTORS, typeof weight>),
    replies_max: z.number().int().min(0).max(100),
    hot: z.number().int().min(2).max(100),
    warm: z.number().int().min(1).max(99),
    low_stage_cap: z.number().int().min(0).max(100),
  }).refine((x) => x.warm < x.hot, { message: 'Warm must start below Hot.' }).parse(req.body);
  setSetting('score_rules', b);
  audit(req, 'scoring.rules', 'settings', 'score_rules', JSON.stringify(b).slice(0, 500));
  // Worked out again in the background, in small batches, so nobody's screen freezes. Pages refresh when it is done.
  void rescoreAll(`Scoring rules changed by ${req.user.name}`, req.user.id).then(() => broadcast('leads')).catch((e) => console.error('Rescore failed:', e.message));
  res.json({ ok: true, rescoring: get<{ n: number }>('SELECT COUNT(*) n FROM leads WHERE deleted_at IS NULL')!.n });
});

// ---------- Hot lead board ----------
/** Every hot lead the person may see, in one column each, plus hot leads booked or lost in the last 30 days. */
scoring.get('/hot-board', (req, res) => {
  const scope = leadView(req.user);
  const filter = leadFilters({ owner: String(Number(req.query.owner) || ''), project: String(Number(req.query.project) || '') }, { viewer: req.user });
  const tasks = `${workSql(req.user, 'tasks', 't')} AND ${listedTaskSql(req.user, 't')}`;
  const rows = all<any>(
    `SELECT l.*, u.name AS owner_name, p.name AS project_name,
       (SELECT MIN(t.due_at) FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL AND ${tasks}) AS next_due,
       (SELECT COUNT(*) FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL AND t.due_at < ? AND ${tasks}) AS overdue
     FROM ${scope.from} l LEFT JOIN users u ON u.id = l.owner_id LEFT JOIN projects p ON p.id = l.project_id
     WHERE ${scope.sql} AND l.deleted_at IS NULL
       AND ((l.temperature = 'Hot' AND l.stage NOT IN ('Booked','Lost','Unqualified'))
         OR (l.hot_at IS NOT NULL AND l.stage IN ('Booked','Lost') AND l.updated_at > datetime('now', '-30 days')))
       AND (COALESCE(l.part_status, 'active') = 'active' OR l.stage IN ('Booked','Lost'))${clauseSql(filter)}
     ORDER BY l.score DESC, l.updated_at DESC LIMIT 600`,
    nowIso(), ...scope.params, ...filter.params,
  );
  const columns = Object.fromEntries(BOARD_COLUMNS.map((c) => [c, [] as any[]]));
  for (const l of rows) {
    const { column, why } = boardColumn(l);
    columns[column].push({
      ...presentLead(req.user, l), owner_name: l.owner_name, project_name: l.project_name, next_due: l.next_due, why,
      set_by_person: l.temperature_set_by != null && l.temperature_set_by !== KEPT_FROM_EARLIER,
      kept_from_earlier: l.temperature_set_by === KEPT_FROM_EARLIER,
    });
  }
  res.json({ columns: BOARD_COLUMNS.map((c) => ({ key: c, leads: columns[c] })), total: rows.length, capped: rows.length >= 600 });
});
