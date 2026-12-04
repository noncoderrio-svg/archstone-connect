// Release D: running a custom command as a job, step by step, in the background (scheduler tick, plus a kick when a job
// starts or its card is decided). Before EVERY step everything is checked again as the person is now: still active and
// allowed to use the AI, the command still live and unchanged, the time limit, the budget, the Stop button. Look-up steps
// run as that person through runTool; AI steps use the same model loop as chat, limited to the command's tools. A change
// never runs here: it becomes a Release C card, and the job waits for the employee's Yes (or an admin's approval).
import { ROLE_LABELS, type Role } from '../../../shared/domain.ts';
import { HttpError, userById, type SessionUser } from '../../auth.ts';
import { config } from '../../config.ts';
import { all, get, minutesFromNow, nowIso, run, tx } from '../../db.ts';
import { audit, broadcast, notify } from '../core.ts';
import { featureOn } from '../workplace.ts';
import {
  appendOutcome, cancelAction, cardView, expireDue, newProvenance, proposeChange, saveProposal,
  type CardView, type PendingProposal, type Provenance,
} from './actions.ts';
import { parseStoredDef, resolveTemplates, stepCap, type AiStep, type CommandDef, type LookupStep, type Step } from './commands.ts';
import {
  assertBudget, assertChatAge, baseSystem, closeLoop, conversationBusy, istNow, mainClaudeModel, modelLoop, providerOrder, runTool, withConversationLock,
} from './orchestrator.ts';
import type { ToolResult, Turn } from './providers.ts';
import { hideDetails, msOf } from './scrub.ts';
import { execSettings, type ExecSettings } from './settings.ts';
import { TOOLS, toolAllowed, toolByName, toolSpec } from './tools.ts';

// ---------- Fixed wording ----------
const STOPPED = 'Stopped. Nothing more was done.';
const NO_AI = 'You can no longer use the AI.';
const CHANGED = 'This command was changed or switched off by an admin.';
const COMMANDS_OFF = 'Custom commands are switched off.';
const TOO_LONG = 'This took too long and was stopped.';
const NOT_STARTED = 'Could not start in time.';
const BROKEN = 'The command stopped because of a problem. Nothing more was done.';
const NOT_IN_COMMAND = 'This tool is not part of this command.';
const OVER_STEPS = 'This command has more steps than the current limit. An admin must shorten it.';

const ACTIVE = ['queued', 'running', 'awaiting_confirm'] as const;
/** Work done in one pass of the runner before it lets the rest of the scheduler go on. */
const PASS_MS = 60_000;
const STALE_HEARTBEAT_MINUTES = 3;
const QUEUED_MAX_MINUTES = 30;
/** Shorter runs are seen in the open assistant; longer ones also leave a notification. */
const NOTIFY_AFTER_MS = 30_000;
/** Results of earlier steps handed to an AI step, in characters. */
const MAX_DATA = 40_000;
const MAX_SEEN = 2000;

const OUTPUT_RULE: Record<CommandDef['output'], string> = {
  short: '2-4 short sentences',
  bullets: 'short bullet points',
  report: 'a short report with headings and numbers',
  spoken: '2-3 plain sentences to be read aloud, no lists, no ids',
};

// ---------- Types and small helpers ----------
interface JobState {
  seen: { leads: number[]; people: number[] };
  changes: number;
  tool_calls: number;
  /** Time spent waiting for a Yes or an approval: not counted against the time limit. */
  waited_ms: number;
  await_since?: string | null;
}

export interface JobStepView {
  idx: number;
  kind: Step['kind'];
  label: string;
  /** running | done | failed | skipped, or waiting for a step not reached yet. */
  status: string;
  summary: string;
  error: string;
  /** Test runs: the change that WOULD have been proposed. */
  preview?: unknown;
  /** Test runs seen by an admin: what the step handed to later steps. */
  result?: string;
}

export interface JobView {
  id: number;
  title: string;
  command_id: number | null;
  status: string;
  step_index: number;
  step_total: number;
  progress: string;
  steps: JobStepView[];
  final_text: string;
  error: string;
  /** Admins only. */
  cost_usd?: number;
  dry_run: boolean;
  conversation_id: number | null;
  created_at: string;
  started_at: string | null;
  finished_at: string | null;
  /** The change card of this run, when there is one. */
  action?: CardView;
  /** Admin list only. */
  user_name?: string;
}

class JobStop extends Error {
  constructor(public status: 'cancelled' | 'failed', public text: string) { super(text); }
}

const parse = <T>(text: string | null | undefined, fallback: T): T => { try { return text ? JSON.parse(text) as T : fallback; } catch { return fallback; } };
const jobRow = (id: number) => get<any>('SELECT * FROM ai_jobs WHERE id = ?', id);
const stateOf = (job: any): JobState => {
  const s = parse<Partial<JobState>>(job.state, {});
  return {
    seen: { leads: Array.isArray(s.seen?.leads) ? s.seen!.leads : [], people: Array.isArray(s.seen?.people) ? s.seen!.people : [] },
    changes: Number(s.changes) || 0, tool_calls: Number(s.tool_calls) || 0, waited_ms: Number(s.waited_ms) || 0, await_since: s.await_since ?? null,
  };
};
const IST_DAY = `datetime(date('now', '+330 minutes'), '-330 minutes')`;
/** As ai.ts does for data blocks: a result can never close the block early. */
const dataSafe = (text: string) => text.replace(/<\/data/gi, (tag) => `<\\${tag.slice(1)}`);
const elapsedMs = (job: any, state: JobState) => Date.now() - (msOf(job.started_at) || Date.now()) - state.waited_ms;

function stepLabel(step: Step, last: boolean) {
  if (step.label) return step.label;
  if (step.kind === 'lookup') return toolByName(step.tool)?.label ?? step.tool;
  return last ? 'Writing the answer' : 'Working it out';
}

function provOf(job: any, state: JobState): Provenance {
  const prov = newProvenance(job.message);
  for (const id of state.seen.leads) prov.seenLeads.add(id);
  for (const id of state.seen.people) prov.seenPeople.add(id);
  return prov;
}

function keepSeen(state: JobState, prov: Provenance) {
  state.seen = { leads: [...prov.seenLeads].slice(-MAX_SEEN), people: [...prov.seenPeople].slice(-MAX_SEEN) };
}

/** A short line for a look-up: how many it found, or Done. */
function countSummary(content: string) {
  const data = parse<any>(content, null);
  if (data && typeof data === 'object') {
    if (typeof data.total === 'number') return `${data.total} found`;
    const list = Object.values(data).find((v) => Array.isArray(v)) as unknown[] | undefined;
    if (list) return `${list.length} found`;
  }
  return 'Done';
}

function kick() {
  setImmediate(() => { void aiJobsTick(); });
}

// ---------- View ----------
export function jobView(job: any, viewer: SessionUser, s: ExecSettings = execSettings()): JobView {
  const admin = viewer.permissions.includes('settings.manage');
  const def = parseStoredDef(job.def);
  const rows = all<any>('SELECT idx, kind, label, status, summary, result, preview, error FROM ai_job_steps WHERE job_id = ? ORDER BY idx', job.id);
  const steps: JobStepView[] = rows.map((r) => ({
    idx: r.idx, kind: r.kind, label: r.label, status: r.status, summary: r.summary, error: r.error,
    ...(job.dry_run && r.preview ? { preview: parse(r.preview, null) } : {}),
    ...(job.dry_run && admin ? { result: r.result } : {}),
  }));
  // Steps not reached yet, so the screen can show the whole plan.
  (def?.steps ?? []).forEach((step, idx) => {
    if (!steps.some((x) => x.idx === idx)) steps.push({ idx, kind: step.kind, label: stepLabel(step, idx === def!.steps.length - 1), status: 'waiting', summary: '', error: '' });
  });
  steps.sort((a, b) => a.idx - b.idx);
  let action: CardView | undefined;
  if (job.pending_action_id) {
    expireDue();
    const card = get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', job.pending_action_id);
    if (card) action = cardView(card, viewer.id, s);
  }
  return {
    id: job.id, title: job.title, command_id: job.command_id ?? null, status: job.status, step_index: job.step_index, step_total: job.step_total,
    progress: job.progress, steps, final_text: job.final_text, error: job.error,
    ...(admin ? { cost_usd: Math.round(Number(job.cost_usd) * 10000) / 10000 } : {}),
    dry_run: Boolean(job.dry_run), conversation_id: job.conversation_id ?? null,
    created_at: job.created_at, started_at: job.started_at ?? null, finished_at: job.finished_at ?? null,
    ...(action ? { action } : {}),
  };
}

/** One of this person's own runs; anyone else's looks missing. */
export function ownJob(user: SessionUser, jobId: number) {
  const job = Number.isInteger(jobId) ? jobRow(jobId) : undefined;
  if (!job || job.user_id !== user.id) throw new HttpError(404, 'This run was not found.');
  return job;
}

export const getJob = (user: SessionUser, jobId: number) => jobView(ownJob(user, jobId), user);

export function myJobs(user: SessionUser) {
  const s = execSettings();
  return all<any>('SELECT * FROM ai_jobs WHERE user_id = ? ORDER BY id DESC LIMIT 20', user.id).map((j) => jobView(j, user, s));
}

/** Recent runs of everyone, for the Command Center. */
export function allJobs(viewer: SessionUser, limit = 50) {
  const s = execSettings();
  return all<any>('SELECT j.*, u.name AS user_name FROM ai_jobs j LEFT JOIN users u ON u.id = j.user_id ORDER BY j.id DESC LIMIT ?', Math.min(200, Math.max(1, limit)))
    .map((j) => ({ ...jobView(j, viewer, s), user_name: j.user_name ?? '' }));
}

/** The newest test run of a command, for the Command Center. */
export function lastTest(commandId: number, viewer: SessionUser) {
  const job = get<any>('SELECT * FROM ai_jobs WHERE command_id = ? AND dry_run = 1 ORDER BY id DESC LIMIT 1', commandId);
  return job ? jobView(job, viewer) : undefined;
}

// ---------- Start ----------
export interface StartJobInput {
  commandId: number;
  /** The employee's words (a chip sends none). */
  message?: string;
  /** Words after the phrase; they are part of `message` too. */
  extra?: string;
  conversationId?: number;
  /** An admin's test run of the current draft: no card, no chat. */
  dryRun?: boolean;
  /** Release E: started by a spoken or a typed message (recorded on the chat's message). */
  via?: 'voice' | 'text';
}

export function startJob(user: SessionUser, input: StartJobInput): JobView {
  const s = execSettings();
  if (!s.commands_enabled) throw new HttpError(403, COMMANDS_OFF);
  if (!user.permissions.includes('ai.use')) throw new HttpError(403, NO_AI);
  const row = Number.isInteger(input.commandId) ? get<any>('SELECT * FROM ai_commands WHERE id = ?', input.commandId) : undefined;
  if (!row) throw new HttpError(404, 'Command not found.');
  let def: CommandDef | null;
  let version: number;
  if (input.dryRun) {
    if (!user.permissions.includes('settings.manage')) throw new HttpError(403, 'Only an admin can test commands.');
    def = parseStoredDef(row.draft);
    version = row.version;
  } else {
    def = row.status === 'published' ? parseStoredDef(row.published) : null;
    version = row.published_version;
    // Not live, or not for this role: it looks missing.
    if (!def || (def.roles.length && !def.roles.includes(user.role))) throw new HttpError(404, 'This command is not available.');
  }
  if (!def) throw new HttpError(400, 'This command could not be read. Open it and save it again.');
  if (def.steps.length > stepCap()) throw new HttpError(409, OVER_STEPS);
  if (get(`SELECT 1 AS x FROM ai_jobs WHERE user_id = ? AND status IN ('queued','running','awaiting_confirm')`, user.id)) {
    throw new HttpError(409, 'A command is already running. Stop it or wait for it to finish.');
  }
  if (s.jobs_per_user_day) {
    const n = get<{ n: number }>(`SELECT COUNT(*) n FROM ai_jobs WHERE user_id = ? AND created_at >= ${IST_DAY}`, user.id)!.n;
    if (n >= s.jobs_per_user_day) throw new HttpError(429, "You have reached today's limit of command runs.");
  }
  assertBudget(s, user.id);
  let conversationId: number | null = null;
  if (!input.dryRun && input.conversationId) {
    const c = get<{ user_id: number; created_at: string }>('SELECT user_id, created_at FROM ai_conversations WHERE id = ?', input.conversationId);
    if (!c || c.user_id !== user.id) throw new HttpError(404, 'Conversation not found.');
    assertChatAge(s, c.created_at);
    if (conversationBusy(input.conversationId)) throw new HttpError(409, 'Wait for the answer to finish.');
    conversationId = input.conversationId;
  }
  const words = String(input.message ?? '').trim() || def.triggers[0] || def.name;
  const message = hideDetails(words).slice(0, 500);
  const commandDef = def;
  const jobId = tx(() => {
    if (!input.dryRun) {
      conversationId ??= run('INSERT INTO ai_conversations(user_id, title) VALUES(?, ?)', user.id, commandDef.name.slice(0, 80)).id;
      // Stored as chat stores a question: the AI's version (details hidden) and the person's own words.
      const turn: Turn = { role: 'user', text: `[${istNow()} IST. Employee: ${user.name}, ${ROLE_LABELS[user.role as Role] ?? user.role}.] Command "${commandDef.name}": ${message}` };
      run('INSERT INTO ai_messages(conversation_id, role, content, provider) VALUES(?, ?, ?, ?)', conversationId, 'user', JSON.stringify({ turn, display: words.slice(0, 4000), ...(input.via ? { via: input.via } : {}) }), '');
      run("UPDATE ai_conversations SET updated_at = datetime('now') WHERE id = ?", conversationId);
    }
    const id = run(
      `INSERT INTO ai_jobs(user_id, command_id, command_version, conversation_id, title, def, message, dry_run, status, step_total, progress, state)
       VALUES(?,?,?,?,?,?,?,?,'queued',?,?,?)`,
      user.id, row.id, version, conversationId, commandDef.name, JSON.stringify(commandDef), message, input.dryRun ? 1 : 0, commandDef.steps.length,
      'Waiting to start', JSON.stringify({ seen: { leads: [], people: [] }, changes: 0, tool_calls: 0, waited_ms: 0 } satisfies JobState),
    ).id;
    audit({ user }, 'ai.job.start', 'ai_job', id, `job #${id}; command #${row.id} v${version}${input.dryRun ? '; test run' : ''}`);
    broadcast('ai_jobs', [user.id]);
    return id;
  });
  kick();
  return jobView(jobRow(jobId), user, s);
}

// ---------- Stop ----------
/** The Stop button. A step already under way finishes first; nothing after it runs. An open card is cancelled. */
export async function cancelJob(user: SessionUser, jobId: number): Promise<JobView> {
  const job = ownJob(user, jobId);
  if (!(ACTIVE as readonly string[]).includes(job.status)) return jobView(job, user);
  run(`UPDATE ai_jobs SET cancel_requested = 1, updated_at = ? WHERE id = ? AND status IN ('queued','running','awaiting_confirm')`, nowIso(), job.id);
  audit({ user }, 'ai.job.cancel', 'ai_job', job.id, `job #${job.id}`);
  if (job.status === 'queued' || job.status === 'awaiting_confirm') {
    await withConversationLock(job.conversation_id, () => {
      const fresh = jobRow(job.id);
      if (!fresh) return;
      if (fresh.status === 'queued') { endJob(job.id, 'cancelled', STOPPED, ['queued']); return; }
      if (fresh.status !== 'awaiting_confirm') return;
      const card = fresh.pending_action_id ? get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', fresh.pending_action_id) : undefined;
      if (card && card.status !== 'pending' && card.status !== 'awaiting_approval') {
        // The card is under way or already decided: the runner ends the job with the CRM's own outcome (Stop is noted).
        return;
      }
      if (card) cancelAction(user, card.id, card.confirm_key, 'tap');
      endJob(job.id, 'cancelled', STOPPED, ['awaiting_confirm']);
    });
  }
  kick();
  return jobView(jobRow(job.id), user);
}

// ---------- Ending a job ----------
/** The one way a job ends: only from the statuses given, with its audit line, a notification for long runs, and the screens told. */
function endJob(jobId: number, status: 'done' | 'failed' | 'cancelled', text: string, from: readonly string[], inside?: (job: any) => void): boolean {
  return tx(() => {
    const job = jobRow(jobId);
    if (!job || !from.includes(job.status)) return false;
    const now = nowIso();
    const progress = status === 'done' ? 'Finished' : status === 'cancelled' ? 'Stopped' : 'Could not finish';
    const r = run(`UPDATE ai_jobs SET status = ?, final_text = ?, error = ?, progress = ?, finished_at = ?, updated_at = ? WHERE id = ? AND status IN (${from.map(() => '?').join(',')})`,
      status, status === 'done' ? text : '', status === 'done' ? '' : text, progress, now, now, job.id, ...from);
    if (r.changes !== 1) return false;
    inside?.(job);
    // A step still marked as working is closed with the job: Stopped, or failed with the reason.
    if (status === 'cancelled') {
      run(`UPDATE ai_job_steps SET status = 'skipped', summary = 'Stopped', finished_at = ? WHERE job_id = ? AND status = 'running'`, now, job.id);
    } else if (status === 'failed') {
      run(`UPDATE ai_job_steps SET status = 'failed', error = ?, finished_at = ? WHERE job_id = ? AND status = 'running'`, text.slice(0, 500), now, job.id);
    }
    audit({ user: { id: job.user_id } }, `ai.job.${status}`, 'ai_job', job.id, `job #${job.id}; command #${job.command_id ?? 'deleted'}${job.dry_run ? '; test run' : ''}`);
    // A test that ran through without a problem marks that draft version as tested (never an older one over a newer one).
    if (status === 'done' && job.dry_run && job.command_id) {
      run('UPDATE ai_commands SET tested_version = ? WHERE id = ? AND (tested_version IS NULL OR tested_version < ?)', job.command_version, job.command_id, job.command_version);
    }
    const ran = Date.now() - (msOf(job.started_at ?? job.created_at) || Date.now());
    if (ran > NOTIFY_AFTER_MS && !(status === 'cancelled' && job.cancel_requested)) {
      // Titles reach lock screens: the command's name only, never customer details.
      const word = status === 'done' ? 'finished' : status === 'cancelled' ? 'stopped' : 'failed';
      notify(job.user_id, `${job.title} ${word}`.slice(0, 120), status === 'done' ? 'Open the AI assistant to see the answer.' : 'Open the AI assistant to see what happened.', job.dry_run ? '/ai-center#commands' : '/', { kind: 'ai_job' });
    }
    broadcast('ai_jobs', [job.user_id]);
    return true;
  });
}

/** Ends the job as failed, marking the step it was on. */
function failJob(job: any, text: string, stepIdx?: number) {
  endJob(job.id, 'failed', text.slice(0, 500), ACTIVE, () => {
    if (stepIdx !== undefined) {
      run(`UPDATE ai_job_steps SET status = 'failed', error = ?, finished_at = ? WHERE job_id = ? AND idx = ? AND status = 'running'`, text.slice(0, 500), nowIso(), job.id, stepIdx);
    }
  });
}

// ---------- Checks before every step ----------
interface StepCtx { user: SessionUser; s: ExecSettings; def: CommandDef; state: JobState }

/** Everything checked again as the person is now. Null: the job was ended here. */
function checkStep(job: any): StepCtx | null {
  if (job.cancel_requested) { endJob(job.id, 'cancelled', STOPPED, ['running']); return null; }
  const user = userById(job.user_id);
  if (!user || !user.permissions.includes('ai.use') || !featureOn('ai')) { failJob(job, NO_AI); return null; }
  const s = execSettings();
  if (!s.commands_enabled) { failJob(job, COMMANDS_OFF); return null; }
  const def = parseStoredDef(job.def);
  if (!def) { failJob(job, BROKEN); return null; }
  if (def.steps.length > stepCap()) { failJob(job, OVER_STEPS); return null; }
  if (job.dry_run) {
    if (!user.permissions.includes('settings.manage')) { failJob(job, NO_AI); return null; }
  } else {
    const cmd = job.command_id ? get<any>('SELECT status, published_version FROM ai_commands WHERE id = ?', job.command_id) : undefined;
    if (!cmd || cmd.status !== 'published' || cmd.published_version !== job.command_version) { failJob(job, CHANGED); return null; }
    if (def.roles.length && !def.roles.includes(user.role)) { failJob(job, 'This command is not for your role.'); return null; }
  }
  const state = stateOf(job);
  if (elapsedMs(job, state) > def.max_minutes * 60000) { failJob(job, TOO_LONG); return null; }
  try {
    assertBudget(s, user.id);
  } catch (e) {
    failJob(job, e instanceof HttpError ? e.message : BROKEN);
    return null;
  }
  return { user, s, def, state };
}

function beginStep(job: any, def: CommandDef, idx: number) {
  const step = def.steps[idx];
  const label = stepLabel(step, idx === def.steps.length - 1);
  const now = nowIso();
  tx(() => {
    run(`UPDATE ai_jobs SET progress = ?, heartbeat_at = ?, updated_at = ? WHERE id = ? AND status = 'running'`, `Step ${idx + 1} of ${def.steps.length}: ${label}`, now, now, job.id);
    run(`INSERT INTO ai_job_steps(job_id, idx, kind, label, status, started_at) VALUES(?, ?, ?, ?, 'running', ?)
      ON CONFLICT(job_id, idx) DO UPDATE SET kind = excluded.kind, label = excluded.label, status = 'running', summary = '', result = '', preview = NULL, error = '', started_at = excluded.started_at, finished_at = NULL`,
    job.id, idx, step.kind, label, now);
    broadcast('ai_jobs', [job.user_id]);
  });
}

/** A step's result and the move to the next step, in one transaction. Throws (rolling back) if the job moved meanwhile. */
function completeStep(job: any, idx: number, state: JobState, step: { status: string; summary: string; result: string; preview?: unknown }, cost: number) {
  const now = nowIso();
  run(`UPDATE ai_job_steps SET status = ?, summary = ?, result = ?, preview = ?, finished_at = ? WHERE job_id = ? AND idx = ?`,
    step.status, step.summary.slice(0, 500), step.result, step.preview === undefined ? null : JSON.stringify(step.preview), now, job.id, idx);
  const r = run(`UPDATE ai_jobs SET step_index = ?, state = ?, cost_usd = cost_usd + ?, heartbeat_at = ?, updated_at = ? WHERE id = ? AND status = 'running' AND step_index = ?`,
    idx + 1, JSON.stringify(state), cost, now, now, job.id, idx);
  if (r.changes !== 1) throw new JobStop('cancelled', STOPPED);
  broadcast('ai_jobs', [job.user_id]);
}

// ---------- Look-up step ----------
function runLookup(job: any, ctx: StepCtx, step: LookupStep, idx: number) {
  const { user, s, state } = ctx;
  const n = idx + 1;
  const tool = toolByName(step.tool);
  if (!tool || tool.kind !== 'read') { failJob(job, `Step ${n}: this look-up is not available.`, idx); return; }
  let args: unknown;
  try {
    args = resolveTemplates(step.args ?? {}, user.id);
  } catch (e) {
    failJob(job, `Step ${n}: ${e instanceof HttpError ? e.message : 'the look-up settings are not valid.'}`, idx);
    return;
  }
  const refusal = toolAllowed(user, tool, s);
  if (!refusal && !tool.args.safeParse(args).success) { failJob(job, `Step ${n}: the look-up settings are not valid. An admin can fix the command.`, idx); return; }
  const prov = provOf(job, state);
  try {
    tx(() => {
      // Logged in ai_tool_calls like any look-up (a refusal is logged as denied).
      const r = runTool(user, { id: `job${job.id}-${idx}`, name: tool.name, args: args as Record<string, unknown> }, s, job.conversation_id ?? null, prov);
      state.tool_calls++;
      keepSeen(state, prov);
      // A look-up this person may not use is skipped, not fatal: the answer is written from what they may see.
      const out = refusal ? { status: 'skipped', summary: `Skipped: ${refusal}`, result: '' }
        : !r.ok ? { status: 'skipped', summary: `Skipped: ${r.content}`, result: '' }
          : { status: 'done', summary: countSummary(r.content), result: r.content };
      completeStep(job, idx, state, out, 0);
    });
  } catch (e) {
    if (!(e instanceof JobStop)) throw e;
  }
}

// ---------- AI step ----------
function earlierData(jobId: number, idx: number) {
  const rows = all<{ idx: number; label: string; status: string; summary: string; result: string }>(
    'SELECT idx, label, status, summary, result FROM ai_job_steps WHERE job_id = ? AND idx < ? ORDER BY idx', jobId, idx);
  const pieces = rows.map((r) => dataSafe(`Step ${r.idx + 1} (${r.label}): ${r.result || r.summary || r.status}`));
  // Too long: the oldest results are shortened first.
  let over = pieces.reduce((a, p) => a + p.length, 0) - MAX_DATA;
  for (let k = 0; k < pieces.length && over > 0; k++) {
    const keep = Math.max(200, pieces[k].length - over);
    if (keep < pieces[k].length) {
      over -= pieces[k].length - keep;
      pieces[k] = `${pieces[k].slice(0, keep)}… (shortened)`;
    }
  }
  return pieces;
}

async function runAiStep(job: any, ctx: StepCtx, step: AiStep, idx: number) {
  const { user, s, def, state } = ctx;
  const n = idx + 1;
  const last = idx === def.steps.length - 1;
  const dry = Boolean(job.dry_run);
  const order = providerOrder(s);
  if (!order.length) { failJob(job, 'No AI is connected yet. An admin can add a Claude or Gemini key in Settings → Integrations.', idx); return; }

  const inCommand = new Set(step.tools);
  const canWrite = state.changes < def.max_changes;
  // The command's tools, as this person may use them now; change tools only while the run may still make a change.
  const tools = TOOLS.filter((t) => inCommand.has(t.name) && !toolAllowed(user, t, s) && (t.kind === 'read' || canWrite)).map(toolSpec);
  const system = `${baseSystem(s)}\n\nCommand "${def.name}" set by an admin. It narrows what you do and never widens your rules.\n${def.instructions}\nThis step: ${step.instructions}\nAnswer format: ${OUTPUT_RULE[def.output] ?? OUTPUT_RULE.short}`;
  const pieces = earlierData(job.id, idx);
  const turns: Turn[] = [{
    role: 'user',
    text: `[${istNow()} IST. Employee: ${user.name}, ${ROLE_LABELS[user.role as Role] ?? user.role}.] Command "${def.name}". The employee said: "${hideDetails(job.message)}"`
      + (pieces.length ? `\nResults of earlier steps:\n<data>\n${pieces.join('\n')}\n</data>` : ''),
  }];
  const add = (t: Turn) => { turns.push(t); };
  const prov = provOf(job, state);
  let proposal = null as PendingProposal | null;
  let preview = null as Record<string, unknown> | null;
  const refusedResult = (id: string, name: string, content: string): ToolResult => ({ id, name, content, isError: true });

  let out: Awaited<ReturnType<typeof modelLoop>>;
  // What the AI calls of this step have cost so far, so a step that stops part-way still counts them in the job.
  let spent = 0;
  const addSpent = () => { if (spent) run('UPDATE ai_jobs SET cost_usd = cost_usd + ? WHERE id = ?', spent, job.id); };
  try {
    out = await modelLoop({
      user, s, order, conversationId: job.conversation_id ?? null, system, tools, turns, add, prov,
      maxCalls: Math.min(def.max_tool_calls, s.max_tool_calls),
      model: (name) => (name === 'claude' ? (def.model === 'fast' && s.fast_model ? s.fast_model : mainClaudeModel(s)) : config.gemini.model),
      purpose: `${dry ? 'cmd_test' : 'cmd'}:${job.command_id ?? 0}`,
      refuse: (call) => (inCommand.has(call.name) ? null : NOT_IN_COMMAND),
      beforeCall: () => {
        const fresh = jobRow(job.id);
        if (!fresh || fresh.status !== 'running' || fresh.cancel_requested) throw new JobStop('cancelled', STOPPED);
        if (elapsedMs(fresh, state) > def.max_minutes * 60000) throw new JobStop('failed', TOO_LONG);
        run('UPDATE ai_jobs SET heartbeat_at = ? WHERE id = ?', nowIso(), job.id);
      },
      write: (tool, call) => {
        if (proposal || preview) return { result: refusedResult(call.id, call.name, 'Only one change can be proposed at a time.'), used: false, ok: false };
        if (!canWrite) return { result: refusedResult(call.id, call.name, 'This command may not make more changes in this run.'), used: true, ok: false };
        const w = proposeChange(user, tool, call, s, job.conversation_id ?? null, prov);
        if (w.proposal) {
          if (dry) {
            // A test run never makes a card: the admin sees what WOULD have been asked.
            const p = w.proposal.prepared;
            preview = {
              tool: tool.name, label: tool.label, summary: p.summary, count: p.count, records: p.records.slice(0, 10), warnings: p.warnings,
              risk: p.highRisk ? 'high' : 'normal', needs_reason: p.needsReason,
            };
            w.result.content = JSON.stringify({ status: 'test_run_not_proposed', summary: p.summary, count: p.count, note: 'Test run: no card was made and nothing changed.' });
          } else {
            proposal = w.proposal;
          }
        }
        return { result: w.result, used: true, ok: w.ok };
      },
      stopAfter: () => proposal !== null,
      onCost: (c) => { spent += c; },
    });
  } catch (e) {
    addSpent();
    if (e instanceof JobStop) {
      if (e.status === 'cancelled') endJob(job.id, 'cancelled', e.text, ['running']);
      else failJob(job, e.text, idx);
      return;
    }
    if (!(e instanceof HttpError)) console.error('[ai-jobs] AI step failed', job.id, e);
    failJob(job, `Step ${n}: ${e instanceof HttpError ? e.message : 'The AI had a problem answering.'}`, idx);
    return;
  }
  state.tool_calls += out.callsMade;
  keepSeen(state, prov);
  const text = closeLoop(turns, add, out.reply, false);

  if (proposal) {
    const found = proposal;
    if (!job.conversation_id) {
      run('UPDATE ai_jobs SET cost_usd = cost_usd + ? WHERE id = ?', out.cost, job.id);
      failJob(job, `Step ${n}: the chat for this command was deleted.`, idx);
      return;
    }
    try {
      tx(() => {
        const fresh = jobRow(job.id);
        if (!fresh || fresh.status !== 'running' || fresh.cancel_requested) throw new JobStop('cancelled', STOPPED);
        // The card, its step and the wait are saved together: never a card without a waiting job, or the other way round.
        const card = saveProposal(user, job.conversation_id, found, job.message, s, { jobId: job.id, forceApproval: def.approval === 'admin' });
        state.await_since = nowIso();
        const now = nowIso();
        run(`UPDATE ai_job_steps SET summary = ? WHERE job_id = ? AND idx = ?`, `Prepared a change: ${card.summary}`.slice(0, 500), job.id, idx);
        const r = run(`UPDATE ai_jobs SET status = 'awaiting_confirm', pending_action_id = ?, state = ?, cost_usd = cost_usd + ?, progress = ?, heartbeat_at = ?, updated_at = ? WHERE id = ? AND status = 'running'`,
          card.id, JSON.stringify(state), out.cost, `Step ${n} of ${def.steps.length}: waiting for your Yes`, now, now, job.id);
        if (r.changes !== 1) throw new JobStop('cancelled', STOPPED);
        broadcast('ai_jobs', [job.user_id]);
      });
    } catch (e) {
      if (!(e instanceof JobStop)) throw e;
      run('UPDATE ai_jobs SET cost_usd = cost_usd + ? WHERE id = ?', out.cost, job.id);
    }
    return;
  }

  if (preview) state.changes++;
  try {
    tx(() => {
      completeStep(job, idx, state, { status: 'done', summary: text, result: text, ...(preview ? { preview } : {}) }, out.cost);
      if (!last) return;
      // The last step's words are the answer; in a real run they go into the command's chat too.
      endJob(job.id, 'done', text, ['running'], (j) => { if (!j.dry_run) appendOutcome(j.conversation_id, text); });
    });
  } catch (e) {
    if (!(e instanceof JobStop)) throw e;
    run('UPDATE ai_jobs SET cost_usd = cost_usd + ? WHERE id = ?', out.cost, job.id);
  }
}

// ---------- Waiting for a card ----------
/** Jobs waiting for a card: move on once the card is decided. Called by every pass of the runner. */
export function resumeAwaiting() {
  expireDue();
  let moved = 0;
  for (const job of all<any>(`SELECT * FROM ai_jobs WHERE status = 'awaiting_confirm' ORDER BY id`)) {
    const card = job.pending_action_id ? get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', job.pending_action_id) : undefined;
    if (!card) { failJob(job, 'The change card is gone. Nothing more was done.'); moved++; continue; }
    const def = parseStoredDef(job.def);
    const idx = job.step_index;
    if (card.status === 'running') continue;
    if (card.status === 'pending' || card.status === 'awaiting_approval') {
      if (!job.cancel_requested) continue;
      const user = userById(job.user_id);
      if (user) cancelAction(user, card.id, card.confirm_key, 'tap');
      else run(`UPDATE ai_pending_actions SET status = 'cancelled', outcome = 'Cancelled. Nothing was changed.', decided_at = ? WHERE id = ? AND status IN ('pending','awaiting_approval')`, nowIso(), card.id);
      if (endJob(job.id, 'cancelled', STOPPED, ['awaiting_confirm'])) moved++;
      continue;
    }
    const outcome = String(card.outcome || '').slice(0, 500);
    if (card.status === 'done') {
      const state = stateOf(job);
      state.changes++;
      state.waited_ms += Math.max(0, Date.now() - (msOf(state.await_since) || Date.now()));
      state.await_since = null;
      const last = !def || idx >= def.steps.length - 1;
      tx(() => {
        const now = nowIso();
        run(`UPDATE ai_job_steps SET status = 'done', summary = ?, result = ?, finished_at = ? WHERE job_id = ? AND idx = ?`, outcome, outcome, now, job.id, idx);
        if (last || job.cancel_requested) {
          // The change is counted even when the run ends here.
          run(`UPDATE ai_jobs SET state = ? WHERE id = ? AND status = 'awaiting_confirm'`, JSON.stringify(state), job.id);
          // The change itself is the answer: the CRM's own words (already in the chat, from the card).
          if (job.cancel_requested && !last) endJob(job.id, 'cancelled', `Stopped after the change. ${outcome}`.slice(0, 500), ['awaiting_confirm']);
          else endJob(job.id, 'done', outcome, ['awaiting_confirm']);
          return;
        }
        const r = run(`UPDATE ai_jobs SET status = 'queued', step_index = ?, state = ?, progress = ?, heartbeat_at = NULL, updated_at = ? WHERE id = ? AND status = 'awaiting_confirm'`,
          idx + 1, JSON.stringify(state), 'Waiting to go on', now, job.id);
        if (r.changes === 1) broadcast('ai_jobs', [job.user_id]);
      });
      moved++;
      continue;
    }
    if (card.status === 'failed') { failJob(job, outcome || 'The change could not be made.', idx); moved++; continue; }
    // cancelled, expired, stale, superseded, rejected
    endJob(job.id, 'cancelled', `The change was not made: ${outcome || card.status}`.slice(0, 500), ['awaiting_confirm'], () => {
      run(`UPDATE ai_job_steps SET status = 'skipped', summary = ?, finished_at = ? WHERE job_id = ? AND idx = ?`, `Not made: ${outcome || card.status}`.slice(0, 500), nowIso(), job.id, idx);
    });
    moved++;
  }
  return moved;
}

// ---------- Sweep ----------
/**
 * Runs that stopped mid-way (a restart) go back in the queue: every step is safe to repeat, because a look-up only reads
 * and a card is saved in the same transaction as the move to waiting. Runs that never started in time fail. Finished
 * runs older than the retention period are deleted.
 */
export function sweepAiJobs() {
  const now = nowIso();
  const requeued = run(`UPDATE ai_jobs SET status = 'queued', updated_at = ? WHERE status = 'running' AND (heartbeat_at IS NULL OR heartbeat_at <= ?)`,
    now, minutesFromNow(-STALE_HEARTBEAT_MINUTES)).changes;
  let expired = 0;
  for (const j of all<{ id: number }>(`SELECT id FROM ai_jobs WHERE status = 'queued' AND updated_at <= ?`, minutesFromNow(-QUEUED_MAX_MINUTES))) {
    if (endJob(j.id, 'failed', NOT_STARTED, ['queued'])) expired++;
  }
  const deleted = run(`DELETE FROM ai_jobs WHERE status IN ('done','failed','cancelled') AND finished_at < datetime('now', ?)`, `-${execSettings().retention_days} days`).changes;
  return { requeued, expired, deleted };
}

// ---------- The runner ----------
async function runJob(jobId: number, deadline: number) {
  for (;;) {
    const job = jobRow(jobId);
    if (!job || job.status !== 'running') return;
    const ctx = checkStep(job);
    if (!ctx) return;
    const idx = job.step_index;
    if (idx >= ctx.def.steps.length) { endJob(job.id, 'done', job.final_text || 'Done.', ['running']); return; }
    if (Date.now() >= deadline) {
      // This pass has worked long enough: the job waits in the queue and goes on at the next pass.
      run(`UPDATE ai_jobs SET status = 'queued', updated_at = ? WHERE id = ? AND status = 'running'`, nowIso(), job.id);
      return;
    }
    const step = ctx.def.steps[idx];
    beginStep(job, ctx.def, idx);
    if (step.kind === 'lookup') runLookup(job, ctx, step, idx);
    else await runAiStep(job, ctx, step, idx);
  }
}

async function pass() {
  try { sweepAiJobs(); } catch (e) { console.error('[ai-jobs] sweep failed', e); }
  try { resumeAwaiting(); } catch (e) { console.error('[ai-jobs] resume failed', e); }
  const deadline = Date.now() + PASS_MS;
  const tried = new Set<number>();
  while (Date.now() < deadline) {
    const next = get<{ id: number }>(`SELECT id FROM ai_jobs WHERE status = 'queued' ORDER BY id LIMIT 1`);
    if (!next || tried.has(next.id)) break;
    tried.add(next.id);
    const now = nowIso();
    if (run(`UPDATE ai_jobs SET status = 'running', started_at = COALESCE(started_at, ?), heartbeat_at = ?, updated_at = ? WHERE id = ? AND status = 'queued'`, now, now, now, next.id).changes !== 1) continue;
    try {
      await runJob(next.id, deadline);
    } catch (e) {
      console.error('[ai-jobs] job failed', next.id, e);
      const job = jobRow(next.id);
      if (job) failJob(job, BROKEN, job.step_index);
    }
  }
}

let current: Promise<void> | null = null;
let again = false;

async function passes() {
  try {
    let rounds = 0;
    do {
      again = false;
      await pass();
    } while (again && ++rounds < 5);
  } catch (e) {
    console.error('[ai-jobs] runner failed', e);
  }
}

/**
 * One pass of the job runner (scheduler tick, and a kick when a job starts or a card is decided). Never throws, never
 * runs twice at once: a call while a pass is running asks for one more pass and returns the running one, so
 * `await aiJobsTick()` waits until the queue has been worked through.
 */
export function aiJobsTick(): Promise<void> {
  if (current) { again = true; return current; }
  const p = passes();
  current = p;
  void p.then(() => {
    if (current === p) current = null;
    if (again) { again = false; void aiJobsTick(); }
  });
  return p;
}

/** For the confirm, cancel, approve and reject routes: a decided card may let a job go on. */
export function kickForAction(actionId: number) {
  const row = get<{ job_id: number | null }>('SELECT job_id FROM ai_pending_actions WHERE id = ?', actionId);
  if (row?.job_id) void aiJobsTick();
}
