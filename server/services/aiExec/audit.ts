// Release E: the AI audit center (admins only, read-only). Everything here reads tables that already exist; nothing is
// added to the database. Every free text shown or exported (chat words, titles, job messages, card questions, errors,
// arguments) goes through hideDetails() on the way out, so phone numbers, emails and ID numbers never appear.
// All SQL uses bound parameters; dates are India days turned into stored UTC times with the '+330 minutes' idiom.
import { z } from 'zod';
import { HttpError } from '../../auth.ts';
import { all, get, run } from '../../db.ts';
import { audit } from '../core.ts';
import { pruneAiHistory } from './orchestrator.ts';
import { hideDetails } from './scrub.ts';
import { execSettings, type ExecSettings } from './settings.ts';
import { toolByName } from './tools.ts';

// ---------- Filters ----------
const day = z.string().regex(/^\d{4}-\d{2}-\d{2}$/, 'Use a date like 2026-12-31.');
const optInt = (min: number, max: number) => z.preprocess((v) => (v === '' || v === undefined ? undefined : Number(v)), z.number().int().min(min).max(max).optional());

export const filterSchema = z.object({
  from: day.optional(),
  to: day.optional(),
  user_id: optInt(1, Number.MAX_SAFE_INTEGER),
  q: z.string().trim().max(100).optional(),
  limit: optInt(1, 200),
  offset: optInt(0, 100000),
  channel: z.enum(['voice', 'text']).optional(),
  tool: z.string().trim().max(60).regex(/^[a-z_]*$/, 'Choose a tool from the list.').optional(),
  status: z.string().trim().max(30).regex(/^[a-z_]*$/, 'Choose a status from the list.').optional(),
  conversation_id: optInt(1, Number.MAX_SAFE_INTEGER),
  kind: z.enum(['job', 'action', 'tool', 'usage']).optional(),
});
export type AuditFilters = z.infer<typeof filterSchema>;

/** Query string to filters. Empty strings count as "not set". */
export function parseFilters(query: Record<string, unknown>): AuditFilters {
  const clean: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(query)) {
    const one = Array.isArray(v) ? v[0] : v;
    if (typeof one === 'string' && one.trim() !== '') clean[k] = one;
  }
  return filterSchema.parse(clean);
}

/** `%` and `_` typed by the admin are matched as themselves. */
export const likeOf = (q: string) => `%${q.replace(/[\\%_]/g, (c) => `\\${c}`)}%`;

interface Where { sql: string[]; params: (string | number)[] }
/** The common date, person and search filters for one table alias and its time / person / search columns. */
function common(f: AuditFilters, o: { at: string; user?: string; search?: string[] }): Where {
  const w: Where = { sql: [], params: [] };
  if (f.from) { w.sql.push(`${o.at} >= datetime(?, '-330 minutes')`); w.params.push(f.from); }
  if (f.to) { w.sql.push(`${o.at} < datetime(?, '+1 day', '-330 minutes')`); w.params.push(f.to); }
  if (f.user_id && o.user) { w.sql.push(`${o.user} = ?`); w.params.push(f.user_id); }
  if (f.q && o.search?.length) {
    w.sql.push(`(${o.search.map((c) => `${c} LIKE ? ESCAPE '\\'`).join(' OR ')})`);
    for (let i = 0; i < o.search.length; i++) w.params.push(likeOf(f.q));
  }
  return w;
}
const whereSql = (w: Where) => (w.sql.length ? `WHERE ${w.sql.join(' AND ')}` : '');
const page = (f: AuditFilters) => ({ limit: f.limit ?? 50, offset: f.offset ?? 0 });
/** Exports read up to this many rows. */
export const EXPORT_CAP = 20000;

const scrub = (v: unknown) => (typeof v === 'string' ? hideDetails(v) : v ?? '');
/** Chat titles are stored as the first 80 characters of the question, so a phone number can be cut in half at the end.
 * hideDetails() cannot see a half number, so on a full-length title a trailing run of 4 or more digits is hidden too. */
const TITLE_CUT = 80;
const TRAILING_NUMBER = /\+?\(?\p{Nd}(?:[\s\-./()]{0,2}\p{Nd})*[\s\-./()+]*$/u;
export const scrubTitle = (v: unknown) => {
  if (typeof v !== 'string') return v ?? '';
  const h = hideDetails(v);
  if (v.length < TITLE_CUT) return h;
  return h.replace(TRAILING_NUMBER, (m) => ((m.match(/\p{Nd}/gu)?.length ?? 0) >= 4 ? '[number hidden]' : m));
};
const parse = <T>(text: string | null | undefined, fallback: T): T => { try { return text ? JSON.parse(text) as T : fallback; } catch { return fallback; } };
/** 'read' or 'change' from the tool registry (a tool no longer known counts as a read). */
const kindOf = (tool: string) => (toolByName(tool)?.kind === 'write' ? 'change' : 'read');
// A message's channel, read from its stored JSON; damaged JSON counts as typed.
const VIA = (alias: string) => `CASE WHEN json_valid(${alias}.content) THEN json_extract(${alias}.content, '$.via') END`;

// ---------- 1. Chats ----------
export function listConversations(f: AuditFilters, cap?: number) {
  const w = common(f, { at: 'c.created_at', user: 'c.user_id', search: ['c.title', 'u.name'] });
  const voiceExists = `EXISTS (SELECT 1 FROM ai_messages m WHERE m.conversation_id = c.id AND m.role = 'user' AND ${VIA('m')} = 'voice')`;
  if (f.channel === 'voice') w.sql.push(voiceExists);
  if (f.channel === 'text') w.sql.push(`NOT ${voiceExists}`);
  const from = `FROM ai_conversations c LEFT JOIN users u ON u.id = c.user_id ${whereSql(w)}`;
  const total = get<{ n: number }>(`SELECT COUNT(*) n ${from}`, ...w.params)!.n;
  const { limit, offset } = cap ? { limit: cap, offset: 0 } : page(f);
  const rows = all<any>(`SELECT c.id, c.user_id, u.name AS user_name, c.title, c.created_at, c.updated_at,
      (SELECT COUNT(*) FROM ai_messages m WHERE m.conversation_id = c.id AND m.role = 'user') AS questions,
      (SELECT COUNT(*) FROM ai_messages m WHERE m.conversation_id = c.id AND m.role = 'user' AND ${VIA('m')} = 'voice') AS voice_questions,
      (SELECT COUNT(*) FROM ai_tool_calls t WHERE t.conversation_id = c.id) AS tool_calls,
      (SELECT ROUND(COALESCE(SUM(a.cost_usd), 0), 6) FROM ai_usage a WHERE a.conversation_id = c.id) AS cost_usd,
      (SELECT GROUP_CONCAT(DISTINCT a.provider) FROM ai_usage a WHERE a.conversation_id = c.id) AS providers
    ${from} ORDER BY c.updated_at DESC, c.id DESC LIMIT ? OFFSET ?`, ...w.params, limit, offset)
    .map((r) => ({ ...r, title: scrubTitle(r.title), providers: r.providers ?? '' }));
  return { rows, total };
}

// ---------- 2. One chat ----------
export function conversationDetail(id: number) {
  const c = get<any>(`SELECT c.id, c.user_id, u.name AS user_name, u.role AS user_role, c.title, c.lead_id, c.created_at, c.updated_at
    FROM ai_conversations c LEFT JOIN users u ON u.id = c.user_id WHERE c.id = ?`, id);
  if (!c) throw new HttpError(404, 'Chat not found.');
  const messages = all<{ role: string; content: string; created_at: string }>(
    "SELECT role, content, created_at FROM ai_messages WHERE conversation_id = ? AND role IN ('user','assistant') ORDER BY id", id,
  ).flatMap((m) => {
    const stored = parse<{ display?: unknown; via?: unknown; lang?: unknown }>(m.content, {});
    if (typeof stored.display !== 'string') return [];
    const via = m.role === 'user' ? (stored.via === 'voice' ? 'voice' : 'text') : null;
    return [{ role: m.role, via, lang: via === 'voice' && typeof stored.lang === 'string' ? stored.lang : null, text: hideDetails(stored.display), created_at: m.created_at }];
  });
  const tool_calls = all<any>(`SELECT id, created_at, tool, args, status, error, result_rows, duration_ms FROM ai_tool_calls WHERE conversation_id = ? ORDER BY id`, id)
    .map((t) => ({ ...t, kind: kindOf(t.tool), args: scrub(t.args), error: scrub(t.error) }));
  const usage = all<any>(`SELECT id, created_at, purpose, provider, model, input_tokens, output_tokens, cache_read_tokens, cache_write_tokens, cost_usd, ok
    FROM ai_usage WHERE conversation_id = ? ORDER BY id`, id);
  const actions = all<any>(`SELECT id, tool, status, risk, record_count, decided_via, outcome, error, created_at FROM ai_pending_actions WHERE conversation_id = ? ORDER BY id`, id)
    .map((a) => ({ ...a, outcome: scrub(a.outcome), error: scrub(a.error) }));
  return {
    conversation: { ...c, title: scrubTitle(c.title), cost_usd: Math.round(usage.reduce((n, u) => n + (Number(u.cost_usd) || 0), 0) * 1e6) / 1e6 },
    messages, tool_calls, usage, actions,
  };
}

// ---------- 3. Tool calls ----------
export function listToolCalls(f: AuditFilters, cap?: number) {
  const w = common(f, { at: 't.created_at', user: 't.user_id', search: ['t.tool', 't.args', 't.error', 'u.name'] });
  if (f.tool) { w.sql.push('t.tool = ?'); w.params.push(f.tool); }
  if (f.status) { w.sql.push('t.status = ?'); w.params.push(f.status); }
  if (f.conversation_id) { w.sql.push('t.conversation_id = ?'); w.params.push(f.conversation_id); }
  const from = `FROM ai_tool_calls t LEFT JOIN users u ON u.id = t.user_id ${whereSql(w)}`;
  const total = get<{ n: number }>(`SELECT COUNT(*) n ${from}`, ...w.params)!.n;
  const { limit, offset } = cap ? { limit: cap, offset: 0 } : page(f);
  const rows = all<any>(`SELECT t.id, t.created_at, t.user_id, u.name AS user_name, t.tool, t.args, t.status, t.error, t.result_rows, t.duration_ms, t.conversation_id
    ${from} ORDER BY t.id DESC LIMIT ? OFFSET ?`, ...w.params, limit, offset)
    .map((t) => ({ ...t, kind: kindOf(t.tool), args: scrub(t.args), error: scrub(t.error) }));
  return { rows, total };
}

// ---------- 4. Admin changes ----------
export const CHANGE_ACTIONS = ['ai.settings', 'ai.voice_settings', 'settings.ai_provider', 'settings.alerts'] as const;
export function listChanges(f: AuditFilters, cap?: number) {
  const w = common(f, { at: 'a.created_at', user: 'a.actor_id', search: ['a.action', 'a.detail', 'u.name'] });
  w.sql.push(`(a.action IN (${CHANGE_ACTIONS.map(() => '?').join(',')}) OR a.action LIKE 'ai.command.%' OR a.action LIKE 'ai.audit.%')`);
  w.params.push(...CHANGE_ACTIONS);
  const from = `FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id ${whereSql(w)}`;
  const total = get<{ n: number }>(`SELECT COUNT(*) n ${from}`, ...w.params)!.n;
  const { limit, offset } = cap ? { limit: cap, offset: 0 } : page(f);
  const rows = all<any>(`SELECT a.id, a.created_at, a.actor_id, u.name AS actor_name, a.action, a.detail, a.ip ${from} ORDER BY a.id DESC LIMIT ? OFFSET ?`, ...w.params, limit, offset)
    .map((r) => ({ ...r, actor_name: r.actor_name ?? 'System', detail: scrub(r.detail) }));
  return { rows, total };
}

// ---------- 5. Failures ----------
const SOURCE_CAP = 2000;
export interface FailureRow { kind: 'job' | 'action' | 'tool' | 'usage'; id: number; created_at: string; user_id: number | null; user_name: string; what: string; error: string }

export function listFailures(f: AuditFilters, cap?: number) {
  const want = (k: FailureRow['kind']) => !f.kind || f.kind === k;
  const out: FailureRow[] = [];
  if (want('job')) {
    const w = common(f, { at: 'j.created_at', user: 'j.user_id', search: ['j.title', 'j.error', 'u.name'] });
    w.sql.push(`j.status = 'failed'`);
    for (const r of all<any>(`SELECT j.id, j.created_at, j.user_id, u.name AS user_name, j.title, j.error,
        (SELECT s.label FROM ai_job_steps s WHERE s.job_id = j.id AND s.status = 'failed' ORDER BY s.idx LIMIT 1) AS step
      FROM ai_jobs j LEFT JOIN users u ON u.id = j.user_id ${whereSql(w)} ORDER BY j.id DESC LIMIT ${SOURCE_CAP}`, ...w.params)) {
      out.push({ kind: 'job', id: r.id, created_at: r.created_at, user_id: r.user_id, user_name: r.user_name ?? '', what: hideDetails(`Command "${r.title}"${r.step ? `, step "${r.step}"` : ''}`), error: hideDetails(r.error ?? '') });
    }
  }
  if (want('action')) {
    const w = common(f, { at: 'p.created_at', user: 'p.user_id', search: ['p.tool', 'p.error', 'p.outcome', 'u.name'] });
    w.sql.push(`p.status IN ('failed','stale','expired','rejected')`);
    for (const r of all<any>(`SELECT p.id, p.created_at, p.user_id, u.name AS user_name, p.tool, p.status, p.error, p.outcome
      FROM ai_pending_actions p LEFT JOIN users u ON u.id = p.user_id ${whereSql(w)} ORDER BY p.id DESC LIMIT ${SOURCE_CAP}`, ...w.params)) {
      out.push({ kind: 'action', id: r.id, created_at: r.created_at, user_id: r.user_id, user_name: r.user_name ?? '', what: `${r.tool} (${r.status})`, error: hideDetails(r.error || r.outcome || '') });
    }
  }
  if (want('tool')) {
    const w = common(f, { at: 't.created_at', user: 't.user_id', search: ['t.tool', 't.error', 'u.name'] });
    w.sql.push(`t.status IN ('error','invalid','denied','failed')`);
    for (const r of all<any>(`SELECT t.id, t.created_at, t.user_id, u.name AS user_name, t.tool, t.status, t.error
      FROM ai_tool_calls t LEFT JOIN users u ON u.id = t.user_id ${whereSql(w)} ORDER BY t.id DESC LIMIT ${SOURCE_CAP}`, ...w.params)) {
      out.push({ kind: 'tool', id: r.id, created_at: r.created_at, user_id: r.user_id, user_name: r.user_name ?? '', what: `${r.tool} (${r.status})`, error: hideDetails(r.error ?? '') });
    }
  }
  if (want('usage')) {
    const w = common(f, { at: 'a.created_at', user: 'a.user_id', search: ['a.purpose', 'a.provider', 'a.model', 'u.name'] });
    w.sql.push('a.ok = 0');
    for (const r of all<any>(`SELECT a.id, a.created_at, a.user_id, u.name AS user_name, a.purpose, a.provider, a.model
      FROM ai_usage a LEFT JOIN users u ON u.id = a.user_id ${whereSql(w)} ORDER BY a.id DESC LIMIT ${SOURCE_CAP}`, ...w.params)) {
      out.push({ kind: 'usage', id: r.id, created_at: r.created_at, user_id: r.user_id, user_name: r.user_name ?? '', what: `${r.purpose} (${r.provider} ${r.model})`, error: 'The AI call was charged but its answer could not be used.' });
    }
  }
  out.sort((a, b) => (a.created_at < b.created_at ? 1 : a.created_at > b.created_at ? -1 : b.id - a.id));
  const { limit, offset } = cap ? { limit: cap, offset: 0 } : page(f);
  return { rows: out.slice(offset, offset + limit), total: out.length };
}

// ---------- 6. Approvals ----------
export function listApprovalsAudit(f: AuditFilters, cap?: number) {
  const w = common(f, { at: 'p.created_at', user: 'p.user_id', search: ['p.tool', 'p.summary', 'u.name'] });
  // Cards that needed or got an admin's decision: high risk, sent for approval, approved or turned down.
  w.sql.push(`(p.risk = 'high' OR p.force_approval = 1 OR p.approved_by IS NOT NULL OR p.status IN ('awaiting_approval','rejected'))`);
  if (f.status) { w.sql.push('p.status = ?'); w.params.push(f.status); }
  const from = `FROM ai_pending_actions p LEFT JOIN users u ON u.id = p.user_id LEFT JOIN users d ON d.id = p.decided_by LEFT JOIN users ap ON ap.id = p.approved_by ${whereSql(w)}`;
  const total = get<{ n: number }>(`SELECT COUNT(*) n ${from}`, ...w.params)!.n;
  const { limit, offset } = cap ? { limit: cap, offset: 0 } : page(f);
  const rows = all<any>(`SELECT p.id, p.created_at, p.tool, p.summary, p.risk, p.record_count, p.user_id, u.name AS requester_name,
      p.decided_by, d.name AS decided_by_name, p.decided_via, p.decided_at, p.approved_by, ap.name AS approved_by_name, p.approved_at,
      p.reason, p.outcome, p.status, p.expires_at, p.conversation_id, p.job_id
    ${from} ORDER BY p.id DESC LIMIT ? OFFSET ?`, ...w.params, limit, offset)
    .map((r) => ({ ...r, summary: scrub(r.summary), reason: scrub(r.reason), outcome: scrub(r.outcome) }));
  return { rows, total };
}

// ---------- 7. Cost ----------
export function costReport(daysIn: unknown) {
  const days = Math.min(366, Math.max(1, Math.floor(Number(daysIn)) || 30));
  const since = `-${days} days`;
  const STT = `a.purpose = 'voice_stt'`;
  const sums = `COUNT(*) AS calls, ROUND(COALESCE(SUM(a.cost_usd), 0), 6) AS cost_usd,
    ROUND(COALESCE(SUM(CASE WHEN ${STT} THEN a.cost_usd END), 0), 6) AS stt_cost_usd,
    ROUND(COALESCE(SUM(CASE WHEN ${STT} THEN 0 ELSE a.cost_usd END), 0), 6) AS llm_cost_usd`;
  const window = `FROM ai_usage a LEFT JOIN users u ON u.id = a.user_id WHERE a.created_at >= datetime('now', ?)`;
  const by_user_day = all(`SELECT date(a.created_at, '+330 minutes') AS day, a.user_id, u.name AS user_name, ${sums} ${window} GROUP BY day, a.user_id ORDER BY day DESC, cost_usd DESC`, since);
  const by_month = all(`SELECT strftime('%Y-%m', a.created_at, '+330 minutes') AS month, ${sums} ${window} GROUP BY month ORDER BY month DESC`, since);
  const by_user_month = all(`SELECT strftime('%Y-%m', a.created_at, '+330 minutes') AS month, a.user_id, u.name AS user_name, ${sums} ${window} GROUP BY month, a.user_id ORDER BY month DESC, cost_usd DESC`, since);
  const split = (stt: boolean) => get<any>(`SELECT COUNT(*) AS calls, ROUND(COALESCE(SUM(a.cost_usd), 0), 6) AS cost_usd,
    COALESCE(SUM(a.input_tokens), 0) AS input_tokens, COALESCE(SUM(a.output_tokens), 0) AS output_tokens
    FROM ai_usage a WHERE a.created_at >= datetime('now', ?) AND ${stt ? STT : `NOT (${STT})`}`, since);
  return {
    days, by_user_day, by_month, by_user_month,
    split: { stt: split(true), llm: split(false), tts: { calls: 0, cost_usd: 0, note: 'Read aloud on the device, free' } },
  };
}

// ---------- 8. Retention ----------
export const AUDIT_TABLES = ['ai_conversations', 'ai_messages', 'ai_tool_calls', 'ai_usage', 'ai_pending_actions', 'ai_jobs'] as const;
export function retentionView(s: ExecSettings = execSettings()) {
  return {
    settings: { retention_days: s.retention_days, audit_retention_days: s.audit_retention_days },
    // Table names come from the fixed list above, never from the request.
    tables: AUDIT_TABLES.map((name) => ({ name, ...get<{ rows: number; oldest: string | null }>(`SELECT COUNT(*) AS rows, MIN(created_at) AS oldest FROM ${name}`)! })),
  };
}

/** The tool-call and cost logs are never pruned below this many days (budgets read the current India month). */
export const AUDIT_MIN_DAYS = 62;

/**
 * The scheduler's AI clean-up: old chats (retention_days, as before but no longer waiting for someone to ask a question)
 * and, when audit_retention_days is set, tool-call and cost logs older than max(audit_retention_days, 62) days.
 * Never touches audit_log. Writes one ai.audit.purge line when something was deleted.
 */
export function pruneAiAudit(s: ExecSettings = execSettings()) {
  const chats = pruneAiHistory(s);
  let toolCalls = 0;
  let usage = 0;
  if (s.audit_retention_days > 0) {
    const keep = `-${Math.max(s.audit_retention_days, AUDIT_MIN_DAYS)} days`;
    toolCalls = run(`DELETE FROM ai_tool_calls WHERE created_at < datetime('now', ?)`, keep).changes;
    usage = run(`DELETE FROM ai_usage WHERE created_at < datetime('now', ?)`, keep).changes;
  }
  if (chats || toolCalls || usage) audit(null, 'ai.audit.purge', 'ai_audit', '', `chats ${chats}, tool calls ${toolCalls}, cost rows ${usage}`);
  return { chats, tool_calls: toolCalls, usage };
}

let lastPrune = 0;
/** From the scheduler tick (every few seconds): runs pruneAiAudit at most once an hour. */
export function pruneAiAuditHourly(now = Date.now()) {
  if (now - lastPrune < 3600_000) return null;
  lastPrune = now;
  return pruneAiAudit();
}

// ---------- 9. Export ----------
export const EXPORT_VIEWS = ['conversations', 'tool_calls', 'changes', 'failures', 'approvals', 'cost'] as const;
export type ExportView = (typeof EXPORT_VIEWS)[number];

/** Columns and rows of one view, as exported (already scrubbed). */
export function exportRows(view: ExportView, f: AuditFilters, days: unknown): { columns: string[]; rows: Record<string, unknown>[] } {
  switch (view) {
    case 'conversations':
      return { columns: ['id', 'created_at', 'updated_at', 'user_id', 'user_name', 'title', 'questions', 'voice_questions', 'tool_calls', 'cost_usd', 'providers'], rows: listConversations(f, EXPORT_CAP).rows };
    case 'tool_calls':
      return { columns: ['id', 'created_at', 'user_id', 'user_name', 'tool', 'kind', 'args', 'status', 'error', 'result_rows', 'duration_ms', 'conversation_id'], rows: listToolCalls(f, EXPORT_CAP).rows };
    case 'changes':
      return { columns: ['id', 'created_at', 'actor_name', 'action', 'detail', 'ip'], rows: listChanges(f, EXPORT_CAP).rows };
    case 'failures':
      return { columns: ['kind', 'id', 'created_at', 'user_name', 'what', 'error'], rows: listFailures(f, EXPORT_CAP).rows as unknown as Record<string, unknown>[] };
    case 'approvals':
      return {
        columns: ['id', 'created_at', 'tool', 'summary', 'risk', 'record_count', 'requester_name', 'decided_by_name', 'decided_via', 'decided_at', 'approved_by_name', 'approved_at', 'reason', 'outcome', 'status', 'expires_at'],
        rows: listApprovalsAudit(f, EXPORT_CAP).rows,
      };
    case 'cost':
      return { columns: ['day', 'user_id', 'user_name', 'calls', 'cost_usd', 'stt_cost_usd', 'llm_cost_usd'], rows: (costReport(days).by_user_day as Record<string, unknown>[]).slice(0, EXPORT_CAP) };
  }
}
