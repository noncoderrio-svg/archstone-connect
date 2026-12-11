// The AI executive's API: ask a question, read past conversations, confirm or cancel change cards, and the admin's
// AI Command Center (with approvals of high-risk changes).
import express, { Router } from 'express';
import { z, ZodError } from 'zod';
import { ROLES } from '../../shared/domain.ts';
import { VOICE_LANGS, type VoiceLang } from '../../shared/voiceText.ts';
import { HttpError, assertCan, requirePermission } from '../auth.ts';
import { config } from '../config.ts';
import { all, get } from '../db.ts';
import { aiChoice } from '../services/aiChoice.ts';
import { audit, broadcast } from '../services/core.ts';
import { actionCounts, approveAction, cancelAction, confirmAction, getAction, listApprovals, ownAction, rejectAction } from '../services/aiExec/actions.ts';
import {
  assertBudget, budgetState, conversationView, converse, providerOrder, pruneAiHistory, recordUsage, SYSTEM_PROMPT, withConversationLock, type ConverseHooks,
} from '../services/aiExec/orchestrator.ts';
import { execSettings, execSettingsSchema, saveExecSettings, saveVoiceSettings, voiceSettings, voiceSettingsSchema } from '../services/aiExec/settings.ts';
import { TOOLS } from '../services/aiExec/tools.ts';
import { ANALYSIS_TOOLS } from '../services/analysis/index.ts';
import {
  commandAdminView, commandRow, commandsFor, commandTools, createCommand, deleteCommand, disableCommand, enableCommand, matchCommand, publishCommand,
  saveCommandDraft,
} from '../services/aiExec/commands.ts';
import { aiJobsTick, allJobs, cancelJob, getJob, kickForAction, lastTest, myJobs, startJob } from '../services/aiExec/jobs.ts';
import { transcribeVoice, voiceClipType } from '../services/aiExec/voice.ts';
import { acquireSlot, activeCounts, clearSlots } from '../services/aiExec/concurrency.ts';
import { hideDetails } from '../services/aiExec/scrub.ts';

export const aiExec = Router();

// A person may ask at most this many questions a minute; each question can cost money.
const PER_MINUTE = 12;
const recent = new Map<number, number[]>();
function assertRate(userId: number) {
  const now = Date.now();
  const list = (recent.get(userId) ?? []).filter((t) => now - t < 60_000);
  if (list.length >= PER_MINUTE) throw new HttpError(429, 'Too many questions in a minute. Please wait a moment.');
  list.push(now);
  recent.set(userId, list);
}

// Speech to text has its own counter: a spoken question costs one clip and then one question.
const STT_PER_MINUTE = 20;
const recentStt = new Map<number, number[]>();
function assertSttRate(userId: number) {
  const now = Date.now();
  const list = (recentStt.get(userId) ?? []).filter((t) => now - t < 60_000);
  if (list.length >= STT_PER_MINUTE) throw new HttpError(429, 'Too many voice clips in a minute. Please wait a moment.');
  list.push(now);
  recentStt.set(userId, list);
}

// One clip at a time per person: clips sent together would all pass the budget check before any is costed.
const sttBusy = new Set<number>();
/** A generous size for a clip of this many seconds (64 kB a second, far above what a browser records). */
const maxClipBytes = (seconds: number) => 64 * 1024 * seconds + 64 * 1024;

// Confirming change cards has its own counter: a confirm costs no AI call, but each one can change data.
const CONFIRM_PER_MINUTE = 20;
const recentConfirm = new Map<number, number[]>();
function assertConfirmRate(userId: number) {
  const now = Date.now();
  const list = (recentConfirm.get(userId) ?? []).filter((t) => now - t < 60_000);
  if (list.length >= CONFIRM_PER_MINUTE) throw new HttpError(429, 'Too many confirmations in a minute. Please wait a moment.');
  list.push(now);
  recentConfirm.set(userId, list);
}

// Starting a command run (Release D) has its own counter: one run can make several AI calls.
const JOBS_PER_MINUTE = 6;
const recentJobs = new Map<number, number[]>();
function assertJobRate(userId: number) {
  const now = Date.now();
  const list = (recentJobs.get(userId) ?? []).filter((t) => now - t < 60_000);
  if (list.length >= JOBS_PER_MINUTE) throw new HttpError(429, 'Too many commands in a minute. Please wait a moment.');
  list.push(now);
  recentJobs.set(userId, list);
}

/** For tests: forget who asked what in the last minute. */
export const clearAiRateLimits = () => { recent.clear(); recentStt.clear(); sttBusy.clear(); recentConfirm.clear(); recentJobs.clear(); clearSlots(); };

/** Aborts when the browser goes away (Stop, a closed tab) before the answer was sent. */
function cancelOnClose(res: express.Response) {
  const ctrl = new AbortController();
  res.on('close', () => { if (!res.writableFinished) ctrl.abort(); });
  return ctrl.signal;
}

let lastPrune = 0;

/** Release E: the audit line of a spoken question ends with "; voice <lang>" (never the words). */
const voiceTag = (b: { voice?: boolean; lang?: VoiceLang }) => (b.voice ? `; voice ${b.lang ?? voiceSettings().default_language}` : '');

const converseBody = z.object({
  conversation_id: z.number().int().positive().optional(),
  message: z.string().trim().min(1).max(4000),
  lead_id: z.number().int().positive().optional(),
  voice: z.boolean().optional(),
  lang: z.enum(VOICE_LANGS).optional(),
});
type ConverseBody = z.infer<typeof converseBody>;

/** The checks both question routes make before anything else (permission, body, rate). Errors here are plain JSON. */
function startQuestion(req: express.Request): ConverseBody {
  assertCan(req.user, 'ai.use');
  const body = converseBody.parse(req.body);
  assertRate(req.user.id);
  if (Date.now() - lastPrune > 3600_000) { lastPrune = Date.now(); pruneAiHistory(); }
  return body;
}

/** Answers one question (or starts a custom command), audits it, and returns the JSON the person gets. */
async function answerQuestion(req: express.Request, body: ConverseBody, signal: AbortSignal, hooks: ConverseHooks = {}) {
  // Release D: a message that is a custom command's phrase starts that command as a job (plain matching, no AI call).
  const match = matchCommand(req.user, body.message);
  if (match) {
    assertJobRate(req.user.id);
    const job = startJob(req.user, { commandId: match.id, message: body.message, extra: match.extra, conversationId: body.conversation_id, via: body.voice ? 'voice' : 'text' });
    audit(req, 'ai.converse', 'ai_conversation', job.conversation_id ?? '', `command #${match.id}; job #${job.id}${voiceTag(body)}`);
    return { conversation_id: job.conversation_id, text: '', tools: [], provider: 'crm', model: '', cost_usd: 0, job };
  }
  const out = await converse(req.user, body, signal, hooks);
  // The question itself is not copied into the audit log: it can hold customer details.
  audit(req, 'ai.converse', 'ai_conversation', out.conversation_id, `${out.provider} ${out.model}; tools: ${out.tools.map((t) => t.name).join(', ') || 'none'}${voiceTag(body)}`);
  return out;
}

aiExec.post('/ai/converse', async (req, res) => {
  const body = startQuestion(req);
  res.json(await answerQuestion(req, body, cancelOnClose(res)));
});

/**
 * Release G: the same question, answered as server-sent events: `step` ({label}) as each look-up starts, then exactly one
 * `done` (the same JSON as /ai/converse) or `error` ({status, error}). Same checks, locks, limits, audit and Stop.
 * Only the asker's own answer goes out here (no alerts).
 */
aiExec.post('/ai/converse/stream', async (req, res) => {
  const body = startQuestion(req);
  const signal = cancelOnClose(res);
  res.status(200);
  res.setHeader('Content-Type', 'text/event-stream; charset=utf-8');
  res.setHeader('Cache-Control', 'no-cache, no-transform');
  res.setHeader('X-Accel-Buffering', 'no');
  res.flushHeaders();
  const send = (event: string, data: unknown) => {
    if (res.writableEnded || res.destroyed) return;
    res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
  };
  // A comment line now and then keeps proxies from closing a quiet connection.
  const ping = setInterval(() => { if (!res.writableEnded && !res.destroyed) res.write(': ping\n\n'); }, 15_000);
  try {
    const out = await answerQuestion(req, body, signal, { onStep: (label) => send('step', { label }) });
    send('done', out);
  } catch (e) {
    const status = e instanceof HttpError ? e.status : e instanceof ZodError ? 400 : 500;
    const error = e instanceof HttpError ? e.message : e instanceof ZodError ? (e.issues[0]?.message ?? 'Invalid input.') : 'Something went wrong. Please try again.';
    if (!(e instanceof HttpError) && !(e instanceof ZodError)) console.error('[ai-exec] stream failed', e);
    send('error', { status, error });
  } finally {
    clearInterval(ping);
    if (!res.writableEnded) res.end();
  }
});

aiExec.get('/ai/conversations', (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json({
    conversations: all('SELECT id, title, lead_id, created_at, updated_at FROM ai_conversations WHERE user_id = ? ORDER BY updated_at DESC, id DESC LIMIT 30', req.user.id),
  });
});

aiExec.get('/ai/conversations/:id', (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json(conversationView(req.user, Number(req.params.id)));
});

// ---------- Change cards (Release C) ----------
// Only the person who asked can see, confirm or cancel their card, and only with the card's own key. Someone else's card
// looks missing. The AI has no way to call these: they need the employee's signed-in browser.
const actionId = (v: unknown) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n <= 0) throw new HttpError(404, 'Change not found.');
  return n;
};
const keyBody = z.object({ key: z.string().min(1).max(200) });

aiExec.get('/ai/actions/:id', (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json(getAction(req.user, actionId(req.params.id)));
});

aiExec.post('/ai/actions/:id/confirm', async (req, res) => {
  assertCan(req.user, 'ai.use');
  const body = keyBody.extend({
    via: z.enum(['tap', 'voice']).default('tap'),
    reason: z.string().max(300).optional(),
    typed_count: z.number().int().min(0).max(100000).optional(),
  }).parse(req.body);
  const id = actionId(req.params.id);
  const row = ownAction(req.user, id, body.key);
  assertConfirmRate(req.user.id);
  // Not cancelled when the browser goes away: once claimed, the change finishes and is recorded; the card is read back.
  const out = await withConversationLock(row.conversation_id, () => confirmAction(req.user, id, body, req.ip));
  if (row.job_id) kickForAction(id);
  res.json(out);
});

aiExec.post('/ai/actions/:id/cancel', async (req, res) => {
  assertCan(req.user, 'ai.use');
  const body = keyBody.extend({ via: z.enum(['tap', 'voice']).default('tap') }).parse(req.body);
  const id = actionId(req.params.id);
  const row = ownAction(req.user, id, body.key);
  const out = await withConversationLock(row.conversation_id, () => cancelAction(req.user, id, body.key, body.via));
  if (row.job_id) kickForAction(id);
  res.json(out);
});

/** Approving AI changes is for admins who manage settings. */
function requireApprover(req: express.Request, _res: express.Response, next: express.NextFunction) {
  assertCan(req.user, 'settings.manage');
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can approve changes by the AI.');
  next();
}

aiExec.get('/ai/approvals', requireApprover, (req, res) => {
  res.json({ approvals: listApprovals(req.user) });
});

aiExec.post('/ai/approvals/:id/approve', requireApprover, async (req, res) => {
  z.object({ note: z.string().max(300).optional() }).parse(req.body ?? {});
  const id = actionId(req.params.id);
  const conversation = get<{ conversation_id: number | null }>('SELECT conversation_id FROM ai_pending_actions WHERE id = ?', id);
  const out = await withConversationLock(conversation?.conversation_id, () => approveAction(req.user, id, req.ip));
  kickForAction(id);
  res.json(out);
});

aiExec.post('/ai/approvals/:id/reject', requireApprover, async (req, res) => {
  const body = z.object({ note: z.string().max(300).optional() }).parse(req.body ?? {});
  const id = actionId(req.params.id);
  const conversation = get<{ conversation_id: number | null }>('SELECT conversation_id FROM ai_pending_actions WHERE id = ?', id);
  const out = await withConversationLock(conversation?.conversation_id, () => rejectAction(req.user, id, body.note, req.ip));
  kickForAction(id);
  res.json(out);
});

// ---------- Voice (Release B) ----------
const geminiReady = () => Boolean(config.gemini.key);

aiExec.get('/ai/voice/config', (req, res) => {
  assertCan(req.user, 'ai.use');
  // Nothing secret is kept in the voice settings. Release G: whether the AI may prepare changes (for the panel's header).
  // App 1.5: wake_word says whether people may switch on "Hey CRM" on their own device.
  const v = voiceSettings();
  res.json({ ...v, wake_word: v.wake_word, gemini_ready: geminiReady(), writes_enabled: execSettings().writes_enabled });
});

aiExec.get('/ai/voice/settings', requirePermission('settings.manage'), (_req, res) => {
  res.json({ settings: voiceSettings(), gemini_ready: geminiReady() });
});

aiExec.put('/ai/voice/settings', requirePermission('settings.manage'), (req, res) => {
  const saved = saveVoiceSettings(voiceSettingsSchema.parse(req.body));
  audit(req, 'ai.voice_settings', 'settings', 'ai_voice', `voice ${saved.enabled ? 'on' : 'off'}, engine ${saved.stt_engine}, languages ${saved.languages.join('/')}, default ${saved.default_language}, mode ${saved.mode}, speak ${saved.speak_replies}, wake word ${saved.wake_word ? 'allowed' : 'off'}`);
  // Open screens fetch the voice settings again, so a "Hey CRM" listener stops at once when it is switched off.
  broadcast('ai_voice');
  res.json({ settings: saved, gemini_ready: geminiReady() });
});

aiExec.post(
  '/ai/voice/transcribe',
  // Permission first, so nobody without it can even upload a clip.
  (req, _res, next) => { assertCan(req.user, 'ai.use'); next(); },
  express.raw({ type: () => true, limit: '3mb' }),
  async (req, res) => {
    const v = voiceSettings();
    if (!v.enabled) throw new HttpError(403, 'Voice is switched off. An admin can turn it on in the AI Command Center.');
    const asked = req.query.lang === undefined ? v.default_language : String(req.query.lang);
    if (!(VOICE_LANGS as readonly string[]).includes(asked) || !v.languages.includes(asked as VoiceLang)) {
      throw new HttpError(400, 'That language is not switched on for voice.');
    }
    const lang = asked as VoiceLang;
    if (sttBusy.has(req.user.id)) throw new HttpError(429, 'Still working on your last recording.');
    assertSttRate(req.user.id);
    assertBudget(execSettings(), req.user.id);
    if (!config.gemini.key) throw new HttpError(503, 'Speech to text needs a Gemini key. An admin can add one in Settings → Integrations.');
    const mime = voiceClipType(req.body);
    if ((req.body as Buffer).length > maxClipBytes(v.max_clip_seconds)) {
      throw new HttpError(413, `That recording is too long. Please keep a question under ${v.max_clip_seconds} seconds.`);
    }
    // Release E: AI requests running at once (per person and company). Taken last, so nothing above can leak it.
    const release = acquireSlot(req.user.id, 'stt', execSettings());
    sttBusy.add(req.user.id);
    try {
      const t = await transcribeVoice(req.body as Buffer, mime, lang, cancelOnClose(res), v.max_clip_seconds);
      const cost = recordUsage(req.user.id, null, { provider: 'gemini', model: t.model, usage: t.usage }, true, 'voice_stt');
      // The words are the person's own; they are not logged anywhere.
      res.json({ text: t.text, language: t.language, cost_usd: Math.round(cost * 10000) / 10000 });
    } catch (e) {
      // An answer Google charged for but that could not be used is still counted.
      const spent = e as { usage?: import('../services/aiExec/providers.ts').Usage; model?: string };
      if (spent?.usage && spent.model) recordUsage(req.user.id, null, { provider: 'gemini', model: spent.model, usage: spent.usage }, false, 'voice_stt');
      throw e;
    } finally {
      sttBusy.delete(req.user.id);
      release();
    }
  },
);

// ---------- AI Command Center (admins) ----------
/**
 * Every tool an admin can switch off or limit to roles: the assistant's own tools, then the shared analysis tools the
 * Claude connector also offers (read-only). A name used twice keeps the first, as the connector does.
 */
const switchableTools = () => {
  const seen = new Set<string>();
  return [...TOOLS, ...ANALYSIS_TOOLS].filter((t) => (seen.has(t.name) ? false : (seen.add(t.name), true)));
};

function centerState(userId: number) {
  const s = execSettings();
  return {
    settings: s,
    keys: { claude: Boolean(config.anthropic.key), gemini: Boolean(config.gemini.key) },
    models: { claude: s.claude_model || config.anthropic.model, gemini: config.gemini.model },
    which_ai: aiChoice(),
    order: providerOrder(s),
    budget: budgetState(s, userId),
    /** Release E: AI requests (questions, voice clips) running right now, company-wide. */
    running: activeCounts().total,
    roles: ROLES,
    system_prompt: SYSTEM_PROMPT,
    tools: switchableTools().map((t) => ({ name: t.name, label: t.label, description: t.description, kind: t.kind, permission: t.permission ?? null, feature: t.feature ?? null, fixed_roles: t.roles ?? null, connector_only: !TOOLS.some((x) => x.name === t.name) })),
  };
}

aiExec.get('/ai/exec/settings', requirePermission('settings.manage'), (req, res) => res.json(centerState(req.user.id)));

/** Release E: the names of the settings that differ (never their values: instructions and prices stay out of the log). */
export function changedKeys(before: Record<string, unknown>, after: Record<string, unknown>) {
  return Object.keys(execSettingsSchema.shape).filter((k) => JSON.stringify(before[k] ?? null) !== JSON.stringify(after[k] ?? null));
}

aiExec.put('/ai/exec/settings', requirePermission('settings.manage'), (req, res) => {
  const before = execSettings();
  const next = execSettingsSchema.parse(req.body);
  // Switches for tools that do not exist are dropped: the AI cannot be given new tools from here.
  next.tools = Object.fromEntries(Object.entries(next.tools).filter(([name]) => switchableTools().some((t) => t.name === name)));
  saveExecSettings(next);
  const changed = changedKeys(before, execSettings());
  const writesOn = TOOLS.filter((t) => t.kind === 'write' && next.tools[t.name]?.enabled).map((t) => t.name);
  audit(req, 'ai.settings', 'settings', 'ai_exec', `provider ${next.provider}, fallback ${next.fallback}, effort ${next.effort}, limits ${next.daily_budget_usd}/${next.monthly_budget_usd}/${next.user_daily_budget_usd} USD; changes ${next.writes_enabled ? 'on' : 'off'}${writesOn.length ? ` (${writesOn.join(', ')})` : ''}; changed: ${changed.join(', ') || 'nothing'}`);
  res.json(centerState(req.user.id));
});

aiExec.get('/ai/exec/usage', requirePermission('settings.manage'), (req, res) => {
  const days = Math.min(90, Math.max(1, Number(req.query.days) || 30));
  const since = `-${days} days`;
  res.json({
    days,
    totals: get(`SELECT COUNT(*) calls, COALESCE(SUM(cost_usd),0) cost_usd, COALESCE(SUM(input_tokens),0) input_tokens, COALESCE(SUM(output_tokens),0) output_tokens,
      COALESCE(SUM(cache_read_tokens),0) cache_read_tokens, COUNT(DISTINCT conversation_id) conversations FROM ai_usage WHERE created_at >= datetime('now', ?)`, since),
    by_day: all(`SELECT date(created_at, '+330 minutes') day, COUNT(*) calls, ROUND(SUM(cost_usd), 4) cost_usd FROM ai_usage WHERE created_at >= datetime('now', ?) GROUP BY day ORDER BY day`, since),
    by_user: all(`SELECT u.id, u.name, u.role, COUNT(*) calls, ROUND(SUM(a.cost_usd), 4) cost_usd FROM ai_usage a LEFT JOIN users u ON u.id = a.user_id
      WHERE a.created_at >= datetime('now', ?) GROUP BY a.user_id ORDER BY cost_usd DESC LIMIT 30`, since),
    by_purpose: all(`SELECT purpose, COUNT(*) calls, ROUND(SUM(cost_usd), 4) cost_usd FROM ai_usage WHERE created_at >= datetime('now', ?) GROUP BY purpose ORDER BY cost_usd DESC`, since),
    by_model: all(`SELECT provider, model, COUNT(*) calls, ROUND(SUM(cost_usd), 4) cost_usd FROM ai_usage WHERE created_at >= datetime('now', ?) GROUP BY provider, model ORDER BY cost_usd DESC`, since),
    tools: all(`SELECT tool, COUNT(*) calls, SUM(status = 'ok') ok, SUM(status = 'denied') denied, SUM(status IN ('error','invalid','failed')) failed,
      SUM(status = 'proposed') proposed, SUM(status = 'done') done, ROUND(AVG(duration_ms)) avg_ms
      FROM ai_tool_calls WHERE created_at >= datetime('now', ?) GROUP BY tool ORDER BY calls DESC`, since),
    /** Change cards made in the period, by what became of them. `proposed` counts every card. */
    actions: actionCounts(since),
    recent_tool_calls: all(`SELECT c.id, c.created_at, c.tool, c.args, c.status, c.error, c.duration_ms, u.name AS user_name FROM ai_tool_calls c LEFT JOIN users u ON u.id = c.user_id
      ORDER BY c.id DESC LIMIT 40`)
      // Older rows kept read-tool args as typed (phone numbers included), so they are scrubbed again on the way out.
      .map((c: any) => ({ ...c, args: hideDetails(c.args ?? ''), error: hideDetails(c.error ?? '') })),
  });
});

// ---------- Custom commands and jobs (Release D) ----------
const numId = (v: unknown, what: string) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n <= 0) throw new HttpError(404, `${what} not found.`);
  return n;
};

aiExec.get('/ai/commands/mine', (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json({ commands: commandsFor(req.user) });
});

aiExec.post('/ai/jobs', (req, res) => {
  assertCan(req.user, 'ai.use');
  const body = z.object({
    command_id: z.number().int().positive(),
    message: z.string().trim().max(500).optional(),
    conversation_id: z.number().int().positive().optional(),
  }).parse(req.body);
  assertJobRate(req.user.id);
  const job = startJob(req.user, { commandId: body.command_id, message: body.message, conversationId: body.conversation_id });
  res.json({ job });
});

// Before /ai/jobs/:id, so "all" is not read as an id.
aiExec.get('/ai/jobs/all', requirePermission('settings.manage'), (req, res) => {
  const limit = Math.min(200, Math.max(1, Number(req.query.limit) || 50));
  res.json({ jobs: allJobs(req.user, limit) });
});

aiExec.get('/ai/jobs', (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json({ jobs: myJobs(req.user) });
});

aiExec.get('/ai/jobs/:id', (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json({ job: getJob(req.user, numId(req.params.id, 'Run')) });
});

aiExec.post('/ai/jobs/:id/cancel', async (req, res) => {
  assertCan(req.user, 'ai.use');
  res.json({ job: await cancelJob(req.user, numId(req.params.id, 'Run')) });
});

// Admins: write, test, publish and switch off commands. Every save is checked (tools exist, look-ups only read, phrases free).
const defBody = z.object({ def: z.unknown() });
const adminCommand = (req: express.Request, row: any) => {
  const test = lastTest(row.id, req.user);
  return { ...commandAdminView(row), ...(test ? { last_test: test } : {}) };
};

aiExec.get('/ai/commands', requirePermission('settings.manage'), (req, res) => {
  const rows = all<any>('SELECT * FROM ai_commands ORDER BY name, id');
  res.json({ commands: rows.map((r) => adminCommand(req, r)), tools: commandTools() });
});

aiExec.post('/ai/commands', requirePermission('settings.manage'), (req, res) => {
  const row = createCommand(req.user, defBody.parse(req.body ?? {}).def);
  audit(req, 'ai.command.create', 'ai_command', row.id, `command #${row.id}`);
  res.json({ command: adminCommand(req, row) });
});

aiExec.put('/ai/commands/:id', requirePermission('settings.manage'), (req, res) => {
  const id = numId(req.params.id, 'Command');
  const row = saveCommandDraft(req.user, id, defBody.parse(req.body ?? {}).def);
  audit(req, 'ai.command.save', 'ai_command', row.id, `command #${row.id} v${row.version}`);
  res.json({ command: adminCommand(req, row) });
});

aiExec.post('/ai/commands/:id/test', requirePermission('settings.manage'), (req, res) => {
  const id = numId(req.params.id, 'Command');
  const body = z.object({ message: z.string().trim().max(500).optional() }).parse(req.body ?? {});
  if (!commandRow(id)) throw new HttpError(404, 'Command not found.');
  assertJobRate(req.user.id);
  const job = startJob(req.user, { commandId: id, message: body.message, dryRun: true });
  audit(req, 'ai.command.test', 'ai_command', id, `command #${id}; job #${job.id}`);
  res.json({ job });
});

aiExec.post('/ai/commands/:id/publish', requirePermission('settings.manage'), (req, res) => {
  const row = publishCommand(req.user, numId(req.params.id, 'Command'));
  audit(req, 'ai.command.publish', 'ai_command', row.id, `command #${row.id} v${row.published_version}`);
  res.json({ command: adminCommand(req, row) });
});

aiExec.post('/ai/commands/:id/disable', requirePermission('settings.manage'), (req, res) => {
  const row = disableCommand(req.user, numId(req.params.id, 'Command'));
  audit(req, 'ai.command.disable', 'ai_command', row.id, `command #${row.id}`);
  void aiJobsTick();
  res.json({ command: adminCommand(req, row) });
});

aiExec.post('/ai/commands/:id/enable', requirePermission('settings.manage'), (req, res) => {
  const row = enableCommand(req.user, numId(req.params.id, 'Command'));
  audit(req, 'ai.command.enable', 'ai_command', row.id, `command #${row.id}`);
  res.json({ command: adminCommand(req, row) });
});

aiExec.delete('/ai/commands/:id', requirePermission('settings.manage'), (req, res) => {
  const id = numId(req.params.id, 'Command');
  deleteCommand(id);
  audit(req, 'ai.command.delete', 'ai_command', id, `command #${id}`);
  res.json({ ok: true });
});
