// AI Command Center settings: which AI, which model, limits, budgets, prices and tool switches.
// Keys are not here: they stay encrypted in Settings → Connections (connections.ts) and never reach a browser.
import { z } from 'zod';
import { ROLES } from '../../../shared/domain.ts';
import { VOICE_LANGS, type VoiceLang } from '../../../shared/voiceText.ts';
import { getSetting, setSetting } from '../../db.ts';

export const EFFORTS = ['low', 'medium', 'high'] as const;

const price = z.object({
  input: z.number().min(0).max(1000),
  output: z.number().min(0).max(1000),
  cache_read: z.number().min(0).max(1000),
  cache_write: z.number().min(0).max(1000),
  /** Spoken audio sent in (speech to text). Not set: charged at the input price. */
  audio_input: z.number().min(0).max(1000).optional(),
});
export type Price = z.infer<typeof price>;

export const execSettingsSchema = z.object({
  /** The main AI. 'auto' follows the existing "Which AI" switch in Settings → Calls and AI. */
  provider: z.enum(['auto', 'claude', 'gemini']),
  /** Try the other AI when the main one is down or refuses the key. */
  fallback: z.boolean(),
  claude_model: z.string().regex(/^[\w.-]*$/).max(60),
  /** Release G: a faster Claude model that answers every question except "why / plan / compare" ones. Empty: always the main model. */
  fast_model: z.string().regex(/^[\w.-]*$/).max(60),
  effort: z.enum(EFFORTS),
  instructions: z.string().max(4000),
  max_tool_calls: z.number().int().min(1).max(20),
  max_output_tokens: z.number().int().min(512).max(16000),
  /** Spending limits in US dollars. 0 means no limit. */
  daily_budget_usd: z.number().min(0).max(100000),
  monthly_budget_usd: z.number().min(0).max(1000000),
  user_daily_budget_usd: z.number().min(0).max(100000),
  /** How long conversations are kept, in days. */
  retention_days: z.number().int().min(1).max(3650),
  prices: z.record(z.string().regex(/^[\w.-]+$/).max(60), price),
  /** Per tool: switched off, and the roles allowed to use it (empty: every role that has the CRM permission). */
  tools: z.record(z.string().regex(/^[a-z_]+$/).max(60), z.object({ enabled: z.boolean(), roles: z.array(z.enum(ROLES)) })),
  // ---------- Changes by the AI (Release C) ----------
  /** Master switch: off, the AI proposes no change at all, whatever the tool switches say. */
  writes_enabled: z.boolean(),
  /** How long a change card waits for the employee's Yes. */
  action_expiry_minutes: z.number().int().min(2).max(60),
  /** How long a change sent for admin approval waits. */
  approval_expiry_hours: z.number().int().min(1).max(72),
  /** Changes one person may make through the AI in an India day. 0 means no limit. */
  max_writes_per_user_day: z.number().int().min(0).max(500),
  /** Above this many records a change is high risk: the count must be typed, and a non-admin needs an admin's approval. */
  high_risk_records: z.number().int().min(1).max(500),
  /** A spoken yes may confirm a normal change (never a high-risk one or one that needs a reason). */
  voice_confirm: z.boolean(),
  // ---------- Custom commands and jobs (Release D) ----------
  /** Off: no custom command runs or matches; chat works as before. Optional on save, so an older screen can still save. */
  commands_enabled: z.boolean().default(true),
  /** Command runs one person may start in an India day. 0 means no limit. */
  jobs_per_user_day: z.number().int().min(0).max(500).default(30),
  // ---------- Limits and audit (Release E). All optional on save, so an older screen can still save. ----------
  /** One person's AI spend in an India month, in US dollars. 0 means no limit. */
  user_monthly_budget_usd: z.number().min(0).max(10000).default(0),
  /** Minutes a chat may stay open after its first question. 0 means no limit. */
  max_conversation_minutes: z.number().int().min(0).max(1440).default(0),
  /** Most steps a custom command may have (never more than 40). */
  max_workflow_steps: z.number().int().min(1).max(40).default(10),
  /** AI requests (questions, voice clips) one person may have running at once. */
  max_concurrent_per_user: z.number().int().min(1).max(10).default(2),
  /** AI requests running at once for the whole company. 0 means no limit. */
  max_concurrent_total: z.number().int().min(0).max(200).default(0),
  /** Days tool-call and cost logs are kept (never less than 62). 0 means keep for ever. */
  audit_retention_days: z.number().int().min(0).max(3650).default(0),
});
export type ExecSettings = z.infer<typeof execSettingsSchema>;

/** Starting prices in US dollars per million tokens. Estimates: an admin can correct them in the Command Center. */
export const DEFAULT_PRICES: Record<string, Price> = {
  'claude-opus-5-5': { input: 4, output: 20, cache_read: 0.4, cache_write: 5 },
  'claude-sonnet-5-5': { input: 2, output: 10, cache_read: 0.2, cache_write: 2.5 },
  'claude-haiku-5-5': { input: 0.1, output: 0.5, cache_read: 0.01, cache_write: 0.125 },
  'gemini-3.8-flash': { input: 0.3, output: 2.5, cache_read: 0.03, cache_write: 0, audio_input: 1.0 },
};

export const DEFAULT_EXEC: ExecSettings = {
  provider: 'auto',
  fallback: true,
  claude_model: '',
  // Release G: fast by default. Saved Command Center values still win (execSettings), so a live system changes only there.
  fast_model: 'claude-sonnet-5-5',
  effort: 'low',
  instructions: '',
  max_tool_calls: 5,
  max_output_tokens: 4096,
  daily_budget_usd: 0,
  monthly_budget_usd: 0,
  user_daily_budget_usd: 0,
  retention_days: 180,
  prices: DEFAULT_PRICES,
  tools: {},
  writes_enabled: false,
  action_expiry_minutes: 10,
  approval_expiry_hours: 24,
  max_writes_per_user_day: 40,
  high_risk_records: 25,
  voice_confirm: true,
  commands_enabled: true,
  jobs_per_user_day: 30,
  user_monthly_budget_usd: 0,
  max_conversation_minutes: 0,
  max_workflow_steps: 10,
  max_concurrent_per_user: 2,
  max_concurrent_total: 0,
  audit_retention_days: 0,
};

const toolSwitch = z.object({ enabled: z.boolean(), roles: z.array(z.string()) });

/**
 * Read field by field, so one bad value never wipes the rest. Tool switches are read closed: a switch that cannot be
 * read keeps the tool off, and roles no longer known are dropped (an empty list would mean "every role").
 */
export function execSettings(): ExecSettings {
  const saved = getSetting<Record<string, unknown>>('ai_exec', {}) ?? {};
  const shape = execSettingsSchema.shape;
  const out: Record<string, unknown> = { ...DEFAULT_EXEC };
  for (const key of Object.keys(shape) as (keyof ExecSettings)[]) {
    if (key === 'prices' || key === 'tools' || saved[key] === undefined) continue;
    const r = shape[key].safeParse(saved[key]);
    if (r.success) out[key] = r.data;
  }
  const prices: Record<string, Price> = { ...DEFAULT_PRICES };
  for (const [model, p] of Object.entries((saved.prices as Record<string, unknown>) ?? {})) {
    const r = price.safeParse(p);
    // Over the default for the same model, so a field saved before it existed (audio_input) keeps its default.
    if (r.success && /^[\w.-]+$/.test(model)) prices[model] = { ...DEFAULT_PRICES[model], ...r.data };
  }
  out.prices = prices;
  const tools: ExecSettings['tools'] = {};
  for (const [name, sw] of Object.entries((saved.tools as Record<string, unknown>) ?? {})) {
    if (!/^[a-z_]+$/.test(name)) continue;
    const r = toolSwitch.safeParse(sw);
    if (!r.success) { tools[name] = { enabled: false, roles: [] }; continue; }
    const roles = r.data.roles.filter((x): x is (typeof ROLES)[number] => (ROLES as readonly string[]).includes(x));
    // Every listed role is gone: keep it closed rather than open it to everyone.
    tools[name] = { enabled: r.data.enabled && !(r.data.roles.length && !roles.length), roles };
  }
  out.tools = tools;
  return out as ExecSettings;
}

export function saveExecSettings(next: ExecSettings) {
  setSetting('ai_exec', execSettingsSchema.parse(next));
}

export const priceOf = (model: string, prices: Record<string, Price>) =>
  prices[model] ?? Object.entries(prices).sort((a, b) => b[0].length - a[0].length).find(([k]) => model.startsWith(k))?.[1];

/**
 * Estimated cost of one AI call, in US dollars. A model with no price is costed at the dearest price in the table,
 * so it still counts towards budgets. `audioInput` tokens are not part of `input`: they are charged at the audio price.
 */
export function costOf(model: string, u: { input: number; output: number; cacheRead: number; cacheWrite: number; audioInput?: number }, prices = execSettings().prices) {
  const own = priceOf(model, prices);
  const all = Object.values(prices);
  const p: Price = own ?? (all.length ? {
    input: Math.max(...all.map((x) => x.input)), output: Math.max(...all.map((x) => x.output)),
    cache_read: Math.max(...all.map((x) => x.cache_read)), cache_write: Math.max(...all.map((x) => x.cache_write)),
    audio_input: Math.max(...all.map((x) => x.audio_input ?? x.input)),
  } : { input: 0, output: 0, cache_read: 0, cache_write: 0 });
  const audio = (u.audioInput ?? 0) * (p.audio_input ?? p.input);
  return (u.input * p.input + u.output * p.output + u.cacheRead * p.cache_read + u.cacheWrite * p.cache_write + audio) / 1_000_000;
}

// ---------- Voice (Release B) ----------
const voiceLangs = z.array(z.enum(VOICE_LANGS)).min(1).max(VOICE_LANGS.length)
  .refine((l) => new Set(l).size === l.length, 'Each language can be listed once.');

export const voiceSettingsSchema = z.object({
  enabled: z.boolean(),
  assistant_name: z.string().trim().min(1).max(40),
  welcome_message: z.string().trim().max(200),
  /** Speaking style added to spoken questions. */
  personality: z.string().trim().max(500),
  /** Release G: 'auto' = browser speech for English and Hindi where the browser has it, Gemini otherwise (shared/voiceCapture.ts). */
  stt_engine: z.enum(['auto', 'gemini', 'browser']),
  languages: voiceLangs,
  default_language: z.enum(VOICE_LANGS),
  mode: z.enum(['push', 'continuous']),
  speak_replies: z.boolean(),
  rate: z.number().min(0.7).max(1.3),
  voice_hint: z.string().trim().max(60).regex(/^[\w .()-]*$/u, 'Use letters, numbers, spaces, dots, brackets or dashes in the voice name.'),
  speak_names: z.boolean(),
  silence_seconds: z.number().min(0.8).max(5),
  max_clip_seconds: z.number().int().min(5).max(60),
  continuous_idle_seconds: z.number().int().min(10).max(300),
  /** App 1.5: may people switch on the "Hey CRM" wake word on their own device (foreground only, off by default per device). */
  wake_word: z.boolean().default(true),
});
export type VoiceSettings = z.infer<typeof voiceSettingsSchema>;

export const DEFAULT_VOICE: VoiceSettings = {
  enabled: true,
  assistant_name: 'Archstone Assistant',
  welcome_message: '',
  personality: '',
  stt_engine: 'auto',
  languages: ['en', 'hi', 'mr'],
  default_language: 'en',
  mode: 'push',
  speak_replies: true,
  rate: 1,
  voice_hint: '',
  speak_names: true,
  // Release G: the device never uses less than 2.0 s (shared/voiceCapture.ts effectiveSilenceSeconds).
  silence_seconds: 2.5,
  max_clip_seconds: 30,
  continuous_idle_seconds: 60,
  wake_word: true,
};

/** The default language must be one of the allowed ones; otherwise the first allowed language is used. */
function withDefaultLanguage(s: VoiceSettings): VoiceSettings {
  return s.languages.includes(s.default_language) ? s : { ...s, default_language: s.languages[0] as VoiceLang };
}

/** Read field by field, like execSettings: a damaged value falls back to its own default and the rest is kept. */
export function voiceSettings(): VoiceSettings {
  const saved = getSetting<Record<string, unknown>>('ai_voice', {}) ?? {};
  const out: Record<string, unknown> = { ...DEFAULT_VOICE };
  if (saved && typeof saved === 'object' && !Array.isArray(saved)) {
    const shape = voiceSettingsSchema.shape;
    for (const key of Object.keys(shape) as (keyof VoiceSettings)[]) {
      if (saved[key] === undefined) continue;
      const r = shape[key].safeParse(saved[key]);
      if (r.success) out[key] = r.data;
    }
  }
  return withDefaultLanguage(out as VoiceSettings);
}

export function saveVoiceSettings(next: VoiceSettings): VoiceSettings {
  const clean = withDefaultLanguage(voiceSettingsSchema.parse(next));
  setSetting('ai_voice', clean);
  return clean;
}
