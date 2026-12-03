// The AI executive's API: ask a question, read past conversations, and the admin's AI Command Center.
import express, { Router } from 'express';
import { z } from 'zod';
import { ROLES } from '../../shared/domain.ts';
import { VOICE_LANGS, type VoiceLang } from '../../shared/voiceText.ts';
import { HttpError, assertCan, requirePermission } from '../auth.ts';
import { config } from '../config.ts';
import { all, get } from '../db.ts';
import { aiChoice } from '../services/aiChoice.ts';
import { audit } from '../services/core.ts';
import { assertBudget, budgetState, conversationView, converse, providerOrder, pruneAiHistory, recordUsage, SYSTEM_PROMPT } from '../services/aiExec/orchestrator.ts';
import { execSettings, execSettingsSchema, saveExecSettings, saveVoiceSettings, voiceSettings, voiceSettingsSchema } from '../services/aiExec/settings.ts';
import { TOOLS } from '../services/aiExec/tools.ts';
import { transcribeVoice, voiceClipType } from '../services/aiExec/voice.ts';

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

/** For tests: forget who asked what in the last minute. */
export const clearAiRateLimits = () => { recent.clear(); recentStt.clear(); sttBusy.clear(); };

/** Aborts when the browser goes away (Stop, a closed tab) before the answer was sent. */
function cancelOnClose(res: express.Response) {
  const ctrl = new AbortController();
  res.on('close', () => { if (!res.writableFinished) ctrl.abort(); });
  return ctrl.signal;
}

let lastPrune = 0;

aiExec.post('/ai/converse', async (req, res) => {
  assertCan(req.user, 'ai.use');
  const body = z.object({
    conversation_id: z.number().int().positive().optional(),
    message: z.string().trim().min(1).max(4000),
    lead_id: z.number().int().positive().optional(),
    voice: z.boolean().optional(),
    lang: z.enum(VOICE_LANGS).optional(),
  }).parse(req.body);
  assertRate(req.user.id);
  if (Date.now() - lastPrune > 3600_000) { lastPrune = Date.now(); pruneAiHistory(); }
  const out = await converse(req.user, body, cancelOnClose(res));
  // The question itself is not copied into the audit log: it can hold customer details.
  audit(req, 'ai.converse', 'ai_conversation', out.conversation_id, `${out.provider} ${out.model}; tools: ${out.tools.map((t) => t.name).join(', ') || 'none'}`);
  res.json(out);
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

// ---------- Voice (Release B) ----------
const geminiReady = () => Boolean(config.gemini.key);

aiExec.get('/ai/voice/config', (req, res) => {
  assertCan(req.user, 'ai.use');
  // Nothing secret is kept in the voice settings.
  res.json({ ...voiceSettings(), gemini_ready: geminiReady() });
});

aiExec.get('/ai/voice/settings', requirePermission('settings.manage'), (_req, res) => {
  res.json({ settings: voiceSettings(), gemini_ready: geminiReady() });
});

aiExec.put('/ai/voice/settings', requirePermission('settings.manage'), (req, res) => {
  const saved = saveVoiceSettings(voiceSettingsSchema.parse(req.body));
  audit(req, 'ai.voice_settings', 'settings', 'ai_voice', `voice ${saved.enabled ? 'on' : 'off'}, engine ${saved.stt_engine}, languages ${saved.languages.join('/')}, default ${saved.default_language}, mode ${saved.mode}, speak ${saved.speak_replies}`);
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
    }
  },
);

// ---------- AI Command Center (admins) ----------
function centerState(userId: number) {
  const s = execSettings();
  return {
    settings: s,
    keys: { claude: Boolean(config.anthropic.key), gemini: Boolean(config.gemini.key) },
    models: { claude: s.claude_model || config.anthropic.model, gemini: config.gemini.model },
    which_ai: aiChoice(),
    order: providerOrder(s),
    budget: budgetState(s, userId),
    roles: ROLES,
    system_prompt: SYSTEM_PROMPT,
    tools: TOOLS.map((t) => ({ name: t.name, label: t.label, description: t.description, kind: t.kind, permission: t.permission ?? null, feature: t.feature ?? null, fixed_roles: t.roles ?? null })),
  };
}

aiExec.get('/ai/exec/settings', requirePermission('settings.manage'), (req, res) => res.json(centerState(req.user.id)));

aiExec.put('/ai/exec/settings', requirePermission('settings.manage'), (req, res) => {
  const next = execSettingsSchema.parse(req.body);
  // Switches for tools that do not exist are dropped: the AI cannot be given new tools from here.
  next.tools = Object.fromEntries(Object.entries(next.tools).filter(([name]) => TOOLS.some((t) => t.name === name)));
  saveExecSettings(next);
  audit(req, 'ai.settings', 'settings', 'ai_exec', `provider ${next.provider}, fallback ${next.fallback}, effort ${next.effort}, limits ${next.daily_budget_usd}/${next.monthly_budget_usd}/${next.user_daily_budget_usd} USD`);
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
    tools: all(`SELECT tool, COUNT(*) calls, SUM(status = 'ok') ok, SUM(status = 'denied') denied, SUM(status IN ('error','invalid')) failed, ROUND(AVG(duration_ms)) avg_ms
      FROM ai_tool_calls WHERE created_at >= datetime('now', ?) GROUP BY tool ORDER BY calls DESC`, since),
    recent_tool_calls: all(`SELECT c.id, c.created_at, c.tool, c.args, c.status, c.error, c.duration_ms, u.name AS user_name FROM ai_tool_calls c LEFT JOIN users u ON u.id = c.user_id
      ORDER BY c.id DESC LIMIT 40`),
  });
});
