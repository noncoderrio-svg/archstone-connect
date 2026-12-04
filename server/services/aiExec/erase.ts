// Release F: when a lead is erased (POST /api/leads/:id/erase), the AI assistant's records about that person go too.
// Same rule as the lead erase and scrubOrphanCards: the person's words and details are removed, the numbers stay
// (ids, tool, status, counts, cost). Never touches ai_usage, audit_log or ai_commands. Runs inside the erase's
// transaction, so everything rolls back with it. Rows are found by ids in stored JSON (exact numbers, never "#12" text,
// so lead 12 never matches lead 120), and chat words by the old full name or phone number.
import { afterCommit, all, nowIso, run } from '../../db.ts';
import { CANCELLED, EXPIRED } from './actions.ts';
import { aiJobsTick, kickForAction } from './jobs.ts';

export const ERASED_TITLE = 'Erased';
export const ERASED_CANCEL = 'Cancelled because the lead was erased. Nothing was changed.';
/** Fixed outcome texts that hold no customer details and may stay on a scrubbed card. */
const FIXED_OUTCOMES = new Set([CANCELLED, EXPIRED, ERASED_CANCEL]);
const AI_CHANGE_TITLES = ['Your AI change was approved and done', 'Your AI change was not done', 'Your AI change was turned down'];
const CHUNK = 500;

export interface EraseAiCounts { chats: number; cards: number; runs: number; lookups: number }

const parse = <T>(text: string | null | undefined, fallback: T): T => { try { return text ? JSON.parse(text) as T : fallback; } catch { return fallback; } };
const chunks = <T>(list: T[]) => { const out: T[][] = []; for (let i = 0; i < list.length; i += CHUNK) out.push(list.slice(i, i + CHUNK)); return out; };
const marks = (list: unknown[]) => list.map(() => '?').join(',');
const escapeLike = (text: string) => text.replace(/[\\%_]/g, (c) => `\\${c}`);
const escapeRegex = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
/** The whole name, not part of a longer word ("Amit Shah" never matches "Amit Shahani"). */
const nameRegex = (name: string) => new RegExp(`(?<![\\p{L}\\p{N}])${escapeRegex(name)}(?![\\p{L}\\p{N}])`, 'iu');
const isId = (v: unknown, id: number) => (typeof v === 'number' || typeof v === 'string') && String(v).trim() !== '' && Number(v) === id;

/** Rows of `table` whose id is in `ids`, in chunks. */
function rowsByIds<T>(sql: (marks: string) => string, ids: number[]): T[] {
  const out: T[] = [];
  for (const part of chunks(ids)) out.push(...all<T>(sql(marks(part)), ...part));
  return out;
}

/**
 * A stored args text names the lead: `lead_id` equals it or `lead_ids` holds it. For args cut short (not valid JSON),
 * the same two keys are read from the text; plain "#12" style text is never matched.
 */
export function argsNameLead(text: string, id: number) {
  const json = parse<any>(text, undefined);
  if (json && typeof json === 'object') {
    if (isId(json.lead_id, id)) return true;
    return Array.isArray(json.lead_ids) && json.lead_ids.some((v: unknown) => isId(v, id));
  }
  if (new RegExp(`"lead_id"\\s*:\\s*"?${id}(?!\\d)`).test(text)) return true;
  const list = /"lead_ids"\s*:\s*\[([^\]]*)/.exec(text);
  return !!list && list[1].split(',').some((v) => isId(v.replace(/"/g, ''), id));
}

/** The words to look for in chats: the full name (5+ characters) and the last 10 digits of the phone (10+ digits). */
function nameAndPhone(old: { name: string; phone: string }) {
  let name = String(old.name ?? '').trim();
  // An already erased lead (restored and erased again) has no real name left to look for.
  if (name.length < 5 || name.toLowerCase() === 'erased contact') name = '';
  // A lead named like an employee would match that employee's own chats ("Employee: X" is in every question).
  if (name) {
    const lower = name.toLowerCase();
    if (all<{ name: string }>('SELECT name FROM users').some((u) => String(u.name ?? '').toLowerCase().includes(lower))) name = '';
  }
  const digits = String(old.phone ?? '').replace(/\D/g, '');
  const phone = digits.length >= 10 ? digits.slice(-10) : '';
  return { name, phone };
}

/** Chats whose stored messages hold the name (any case) or the phone digits (not part of a longer number). */
function chatsWithWords(name: string, phone: string) {
  const ids = new Set<number>();
  if (name) {
    const exact = nameRegex(name);
    for (const m of all<{ conversation_id: number; content: string }>(`SELECT conversation_id, content FROM ai_messages WHERE content LIKE ? ESCAPE '\\'`, `%${escapeLike(name)}%`)) {
      if (exact.test(m.content)) ids.add(m.conversation_id);
    }
  }
  if (phone) {
    const exact = new RegExp(`(?<!\\d)${phone}(?!\\d)|(?<!\\d)91${phone}(?!\\d)`);
    for (const m of all<{ conversation_id: number; content: string }>(`SELECT conversation_id, content FROM ai_messages WHERE content LIKE ?`, `%${phone}%`)) {
      if (exact.test(m.content)) ids.add(m.conversation_id);
    }
  }
  return ids;
}

/**
 * Removes the AI assistant's records about one lead. Call inside the lead erase's transaction, BEFORE the lead's name
 * and phone are overwritten, with the old name and phone. Returns how many rows were changed; a second call changes nothing.
 */
export function eraseLeadAi(leadId: number, old: { name: string; phone: string }): EraseAiCounts {
  const id = Number(leadId);
  const { name, phone } = nameAndPhone(old);

  // ---------- Find ----------
  const convs = new Set<number>(all<{ id: number }>('SELECT id FROM ai_conversations WHERE lead_id = ?', id).map((r) => r.id));
  for (const c of chatsWithWords(name, phone)) convs.add(c);

  const callIds = new Set<number>();
  const callRows = all<{ id: number; conversation_id: number | null; args: string }>(
    `SELECT id, conversation_id, args FROM ai_tool_calls WHERE args LIKE '%lead_id%'${name ? ` OR args LIKE ? ESCAPE '\\'` : ''}`,
    ...(name ? [`%${escapeLike(name)}%`] : []));
  for (const r of callRows) {
    if (argsNameLead(r.args, id) || (name && nameRegex(name).test(r.args))) {
      callIds.add(r.id);
      if (r.conversation_id) convs.add(r.conversation_id);
    }
  }

  // A card being done right now ('running') is left alone: its finish writes the outcome into the chat afterwards.
  // A later erase, or scrubOrphanCards, picks it up once it has finished.
  const cardRows = all<any>(`SELECT * FROM ai_pending_actions WHERE status != 'running' AND (
    (CASE WHEN json_valid(records) AND json_type(records) = 'array' THEN EXISTS (SELECT 1 FROM json_each(records) j WHERE j.type = 'object' AND json_extract(j.value, '$.lead_id') = ?) ELSE 0 END)
    OR (CASE WHEN json_valid(args) AND json_type(args) = 'object' THEN (json_extract(args, '$.lead_id') = ? OR (json_type(args, '$.lead_ids') = 'array' AND EXISTS (SELECT 1 FROM json_each(args, '$.lead_ids') k WHERE k.value = ?))) ELSE 0 END))
    ORDER BY id`, id, id, id);

  const jobIds = new Set<number>();
  for (const j of all<{ id: number; conversation_id: number | null }>(`SELECT id, conversation_id FROM ai_jobs WHERE
    CASE WHEN json_valid(state) AND json_type(state, '$.seen.leads') = 'array' THEN EXISTS (SELECT 1 FROM json_each(state, '$.seen.leads') s WHERE s.value = ?) ELSE 0 END`, id)) {
    jobIds.add(j.id);
    if (j.conversation_id) convs.add(j.conversation_id);
  }

  const counts: EraseAiCounts = { chats: 0, cards: 0, runs: 0, lookups: 0 };

  // ---------- Change cards ----------
  const now = nowIso();
  const cancelled: number[] = [];
  const changedCards: any[] = [];
  for (const card of cardRows) {
    const open = card.status === 'pending' || card.status === 'awaiting_approval';
    const status = open ? 'cancelled' : card.status;
    const outcome = open ? ERASED_CANCEL : FIXED_OUTCOMES.has(card.outcome) ? card.outcome : '';
    const records = parse<any[]>(card.records, []);
    const kept = Array.isArray(records)
      ? records.map((r) => (r && typeof r === 'object' && isId(r.lead_id, id) ? { lead_id: r.lead_id, ...(r.user_id ? { user_id: r.user_id } : {}), name: '' } : r))
      : [];
    const next = { status, question: '', summary: card.tool, args: '{}', reason: '', result: '{}', outcome, error: '', records: JSON.stringify(kept) };
    const same = (Object.keys(next) as (keyof typeof next)[]).every((k) => card[k] === next[k]);
    if (same) continue;
    // The person's own copy of an AI change notice says what happened to this card: it goes with the card's words.
    if (card.outcome && !FIXED_OUTCOMES.has(card.outcome)) {
      run(`DELETE FROM notifications WHERE user_id = ? AND link = '' AND body = ? AND title IN (${marks(AI_CHANGE_TITLES)})`, card.user_id, card.outcome, ...AI_CHANGE_TITLES);
    }
    run(`UPDATE ai_pending_actions SET status = ?, question = ?, summary = ?, args = ?, reason = ?, result = ?, outcome = ?, error = ?, records = ?,
      decided_at = CASE WHEN ? THEN COALESCE(decided_at, ?) ELSE decided_at END WHERE id = ?`,
    next.status, next.question, next.summary, next.args, next.reason, next.result, next.outcome, next.error, next.records, open ? 1 : 0, now, card.id);
    if (open) cancelled.push(card.id);
    changedCards.push(card);
    counts.cards++;
  }

  // A card's chat is cleared only when the card itself changed now, so a second erase leaves later messages alone.
  for (const c of changedCards) if (c.conversation_id) convs.add(c.conversation_id);

  // ---------- Chats: the words go, the row stays (usage and tool-call links hold) ----------
  const changedConvs: number[] = [];
  for (const part of chunks([...convs])) {
    const changed = new Set<number>(all<{ conversation_id: number }>(`SELECT DISTINCT conversation_id FROM ai_messages WHERE conversation_id IN (${marks(part)})`, ...part).map((r) => r.conversation_id));
    run(`DELETE FROM ai_messages WHERE conversation_id IN (${marks(part)})`, ...part);
    for (const r of all<{ id: number }>(`SELECT id FROM ai_conversations WHERE id IN (${marks(part)}) AND (title != ? OR lead_id IS NOT NULL)`, ...part, ERASED_TITLE)) changed.add(r.id);
    run(`UPDATE ai_conversations SET title = ?, lead_id = NULL WHERE id IN (${marks(part)}) AND (title != ? OR lead_id IS NOT NULL)`, ERASED_TITLE, ...part, ERASED_TITLE);
    changedConvs.push(...changed);
  }
  counts.chats = changedConvs.length;

  // Runs and look-ups tied to a chat or card cleared just now hold the same words (the question, the answer, search
  // words). Only those cleared now, so a second erase finds nothing more to do.
  for (const r of rowsByIds<{ id: number }>((m) => `SELECT id FROM ai_jobs WHERE conversation_id IN (${m})`, changedConvs)) jobIds.add(r.id);
  for (const r of rowsByIds<{ id: number }>((m) => `SELECT id FROM ai_jobs WHERE pending_action_id IN (${m})`, changedCards.map((c) => c.id))) jobIds.add(r.id);
  for (const c of changedCards) if (c.job_id) jobIds.add(c.job_id);
  for (const r of rowsByIds<{ id: number }>((m) => `SELECT id FROM ai_tool_calls WHERE conversation_id IN (${m})`, changedConvs)) callIds.add(r.id);

  // ---------- Look-ups: tool, status, counts and duration stay ----------
  for (const part of chunks([...callIds])) {
    counts.lookups += run(`UPDATE ai_tool_calls SET args = '{}', error = '' WHERE id IN (${marks(part)}) AND (args != '{}' OR error != '')`, ...part).changes;
  }

  // ---------- Runs: status, cost and counters stay ----------
  let kickRunner = false;
  for (const job of rowsByIds<any>((m) => `SELECT id, status, cancel_requested, message, final_text, error, state FROM ai_jobs WHERE id IN (${m}) ORDER BY id`, [...jobIds])) {
    // A run still in progress is stopped the same way as the Stop button. A running one is not cleared now: the runner
    // holds its request and state in memory and would write them back. A later erase clears it once it has ended.
    let stopped = false;
    if (job.status === 'queued' || job.status === 'running') {
      stopped = run(`UPDATE ai_jobs SET cancel_requested = 1, updated_at = ? WHERE id = ? AND status IN ('queued','running') AND cancel_requested = 0`, now, job.id).changes > 0;
      if (stopped) kickRunner = true;
      if (job.status === 'running') { if (stopped) counts.runs++; continue; }
    }
    let state = job.state as string;
    const parsed = parse<any>(job.state, undefined);
    if (parsed && typeof parsed === 'object' && parsed.seen && Array.isArray(parsed.seen.leads) && parsed.seen.leads.some((v: unknown) => isId(v, id))) {
      parsed.seen.leads = parsed.seen.leads.filter((v: unknown) => !isId(v, id));
      state = JSON.stringify(parsed);
    }
    let changed = stopped;
    if (run(`UPDATE ai_jobs SET message = '', final_text = '', error = '', state = ? WHERE id = ? AND (message != '' OR final_text != '' OR error != '' OR state != ?)`,
      state, job.id, state).changes > 0) changed = true;
    if (run(`UPDATE ai_job_steps SET summary = '', result = '{}', preview = '', error = '' WHERE job_id = ? AND (summary != '' OR result != '{}' OR COALESCE(preview, '') != '' OR error != '')`, job.id).changes) changed = true;
    if (changed) counts.runs++;
  }

  // ---------- Notifications from the AI that point at this lead ----------
  run(`DELETE FROM notifications WHERE link = ? AND (kind = 'ai_job' OR (kind = 'team' AND title LIKE 'Message from %') OR title IN (${marks(AI_CHANGE_TITLES)}))`,
    `/leads/${id}`, ...AI_CHANGE_TITLES);

  // A run waiting on a cancelled card ends the same way as when the employee cancels it: the job runner moves it on.
  if (cancelled.length) afterCommit(() => { for (const c of cancelled) kickForAction(c); });
  // A queued or running run told to stop is ended by the job runner at its next step (the Stop button's path).
  if (kickRunner) afterCommit(() => { void aiJobsTick(); });
  return counts;
}

/** The audit detail line: numbers only. */
export const eraseAiDetail = (n: EraseAiCounts) => `AI: ${n.chats} chats cleared, ${n.cards} cards, ${n.runs} runs, ${n.lookups} look-ups`;
