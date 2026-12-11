import { ArrowDown, ArrowUp, BrainCircuit, CircleDollarSign, FlaskConical, KeyRound, ListChecks, Mic, PencilLine, Plus, Power, Rocket, ScrollText, ShieldCheck, Square, Trash2, Volume2, Wrench, Zap } from 'lucide-react';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { ROLE_LABELS, type Role } from '../../../shared/domain.ts';
import { LANG_NAMES, VOICE_LANGS, type VoiceLang } from '../../../shared/voiceText.ts';
import { Page } from '../components/Layout.tsx';
import { RichText } from '../components/RichText.tsx';
import { Badge, Button, Card, CardHeader, Chip, ErrorNote, Field, IconButton, Input, Modal, Notice, PageHeader, Progress, Segmented, Select, Spinner, Switch, Textarea, cx, useAction, useConfirm, usePromptText, useRowAction, useToast } from '../components/ui.tsx';
import { JOB_ACTIVE, api, useApi, type CommandDef, type CommandRow, type CommandStep, type JobView } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { aiStep, fromEdit, lookup, type EditDef, type EditStep } from '../lib/commandEdit.ts';
import { appTts, speak, unlockSpeech, voicesFor } from '../lib/voice.ts';
import { inAndroidApp } from '../lib/device.ts';

type Provider = 'auto' | 'claude' | 'gemini';
type Effort = 'low' | 'medium' | 'high';
interface Price { input: number; output: number; cache_read: number; cache_write: number; audio_input?: number }
interface VoiceSettings {
  enabled: boolean; assistant_name: string; welcome_message: string; personality: string; stt_engine: 'auto' | 'gemini' | 'browser';
  languages: VoiceLang[]; default_language: VoiceLang; mode: 'push' | 'continuous'; speak_replies: boolean; rate: number; voice_hint: string;
  speak_names: boolean; silence_seconds: number; max_clip_seconds: number; continuous_idle_seconds: number;
  /** App 1.5: may people switch on "Hey CRM" on their own device. Missing on an older server (then allowed). */
  wake_word?: boolean;
}
interface VoiceState { settings: VoiceSettings; gemini_ready: boolean }
interface Settings {
  provider: Provider; fallback: boolean; claude_model: string; fast_model: string; effort: Effort; instructions: string;
  max_tool_calls: number; max_output_tokens: number; daily_budget_usd: number; monthly_budget_usd: number; user_daily_budget_usd: number;
  retention_days: number; prices: Record<string, Price>; tools: Record<string, { enabled: boolean; roles: Role[] }>;
  // Changes by the AI (Release C). Off until an admin turns them on.
  writes_enabled: boolean; action_expiry_minutes: number; approval_expiry_hours: number; max_writes_per_user_day: number;
  high_risk_records: number; voice_confirm: boolean;
  // Custom commands (Release D).
  commands_enabled: boolean; jobs_per_user_day: number;
  // Limits and audit (Release E). Optional: an older server does not send them.
  user_monthly_budget_usd?: number; max_conversation_minutes?: number; max_workflow_steps?: number;
  max_concurrent_per_user?: number; max_concurrent_total?: number; audit_retention_days?: number;
}
interface Tool { name: string; label: string; description: string; kind: string; permission: string | null; feature: string | null; fixed_roles: Role[] | null; connector_only?: boolean }
interface State {
  settings: Settings; keys: { claude: boolean; gemini: boolean }; models: { claude: string; gemini: string }; which_ai: Provider;
  order: ('claude' | 'gemini')[]; budget: { today: number; month: number; user_today: number; user_month?: number }; roles: Role[]; tools: Tool[];
  /** AI requests running right now for the whole company (Release E). */
  running?: number;
}

const AI = { claude: 'Claude', gemini: 'Gemini' } as const;
const dearest = (prices: Record<string, Price>): Price => {
  const all = Object.values(prices);
  const top = (k: 'input' | 'output' | 'cache_read' | 'cache_write') => (all.length ? Math.max(...all.map((p) => p[k])) : 0);
  const audio = all.length ? Math.max(...all.map((p) => p.audio_input ?? p.input)) : 0;
  return { input: top('input'), output: top('output'), cache_read: top('cache_read'), cache_write: top('cache_write'), audio_input: audio };
};
const usd = (n: number) => `$${(n ?? 0).toFixed(n >= 1 ? 2 : 4)}`;
const PURPOSES: Record<string, string> = { converse: 'Answers', voice_stt: 'Speech to text' };
/** A usage purpose in plain words; custom command runs are 'cmd:<id>' and their tests 'cmd_test:<id>'. */
const purposeLabel = (p?: string | null) => {
  if (!p) return 'Other';
  const m = /^(cmd|cmd_test):(\d+)$/.exec(p);
  if (m) return m[1] === 'cmd' ? `Custom command #${m[2]}` : `Custom command #${m[2]}, tests`;
  return PURPOSES[p] ?? p;
};
const ACTION_COUNTS: [string, string][] = [['proposed', 'Proposed'], ['done', 'Done'], ['failed', 'Failed'], ['cancelled', 'Cancelled']];
const SAMPLES: Record<VoiceLang, string> = {
  en: 'Hello. This is how the assistant will sound on this device.',
  hi: 'नमस्ते। इस डिवाइस पर असिस्टेंट की आवाज़ ऐसी होगी।',
  mr: 'नमस्कार. या डिव्हाइसवर असिस्टंटचा आवाज असा असेल.',
};

/** A plain-words reason the voice settings cannot be saved, or '' when they are fine. */
function voiceProblem(v: VoiceSettings): string {
  if (!v.assistant_name.trim()) return 'Give the assistant a name.';
  if (!v.languages.length) return 'Keep at least one voice language.';
  if (!/^[\w .()-]*$/u.test(v.voice_hint.trim())) return 'Use letters, numbers, spaces, dots, brackets or dashes in the voice name.';
  if (!(v.rate >= 0.7 && v.rate <= 1.3)) return 'Speaking speed must be between 0.7 and 1.3.';
  if (!(v.silence_seconds >= 0.8 && v.silence_seconds <= 5)) return 'End-of-speech silence must be between 0.8 and 5 seconds.';
  if (!Number.isInteger(v.max_clip_seconds) || v.max_clip_seconds < 5 || v.max_clip_seconds > 60) return 'Longest clip must be a whole number from 5 to 60 seconds.';
  if (!Number.isInteger(v.continuous_idle_seconds) || v.continuous_idle_seconds < 10 || v.continuous_idle_seconds > 300) return 'Continuous mode timeout must be a whole number from 10 to 300 seconds.';
  return '';
}

/** Speaks a sample on this device with the chosen speed and voice name, and says which device voice was used. */
function TestVoice({ lang, rate, hint }: { lang: VoiceLang; rate: number; hint: string }) {
  const [result, setResult] = useState('');
  const test = async () => {
    unlockSpeech(); // Inside the tap, so phones allow the speech.
    const onError = (e: Error) => setResult(e.message);
    if (inAndroidApp()) {
      if (!appTts()) { setResult('Update the Archstone Connect app to 1.5 or later to hear answers read aloud.'); return; }
      setResult("Read by the phone's own voice (Settings → Text-to-speech).");
      speak(SAMPLES[lang], { lang, rate, onError });
      return;
    }
    const voices = await voicesFor(lang);
    const h = hint.trim().toLowerCase();
    const hinted = h ? voices.find((x) => x.name.toLowerCase().includes(h)) : undefined;
    const used = hinted ?? voices[0];
    // A device that lists no voices still speaks with its default voice; speak() says so if it cannot.
    setResult(used ? `Voice used: ${used.name} (${used.lang})${h && !hinted ? `. No voice on this device matches “${hint.trim()}”.` : ''}` : 'This device does not list its voices; its default voice is used.');
    speak(SAMPLES[lang], { lang, rate, voiceHint: hint.trim() || undefined, onError });
  };
  return (
    <div className="flex flex-wrap items-center gap-2">
      <Button size="sm" onClick={() => void test()}><Volume2 size={14} />Test {LANG_NAMES[lang]}</Button>
      {result && <span className="text-xs text-muted">{result}</span>}
    </div>
  );
}

function VoiceCard({ v, set, geminiReady }: { v: VoiceSettings; set: (next: VoiceSettings) => void; geminiReady: boolean }) {
  const put = <K extends keyof VoiceSettings>(k: K, value: VoiceSettings[K]) => set({ ...v, [k]: value });
  const toggleLang = (l: VoiceLang) => {
    if (v.languages.includes(l)) {
      if (v.languages.length === 1) return; // At least one language stays on.
      const languages = v.languages.filter((x) => x !== l);
      set({ ...v, languages, default_language: languages.includes(v.default_language) ? v.default_language : languages[0] });
    } else {
      set({ ...v, languages: VOICE_LANGS.filter((x) => x === l || v.languages.includes(x)) });
    }
  };
  return (
    <Card className="mb-4">
      <CardHeader icon={<Mic size={16} />} title="Voice" hint="People can speak a question and hear the answer. Saved with the page's Save button." />
      <div className="space-y-4 px-4 pb-4">
        <div className="flex items-center gap-1">
          <Switch label="Voice on" checked={v.enabled} onChange={(x) => put('enabled', x)} />
          <span className="text-[13px] text-body">Voice is {v.enabled ? 'on' : 'off'} for everyone who can use the assistant</span>
        </div>
        <p className="rounded-xl bg-surface-2 px-3 py-2 text-xs text-muted">
          Voice needs a secure (https) connection and a microphone. It also works in the Archstone Android app 1.4 and later: the phone's microphone is used only while the mic button is used, and the server turns speech into text. Older versions of the app must be updated. There is no wake word: the microphone only starts when someone taps it.
        </p>
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Assistant name" hint="Shown at the top of the assistant.">
            {(id) => <Input id={id} value={v.assistant_name} maxLength={40} onChange={(e) => put('assistant_name', e.target.value)} />}
          </Field>
          <Field label="Welcome message" hint="Optional. Shown and spoken once when someone starts voice in an empty chat.">
            {(id) => <Input id={id} value={v.welcome_message} maxLength={200} onChange={(e) => put('welcome_message', e.target.value)} />}
          </Field>
          <Field label="Speaking style" hint="Optional. Added to spoken questions, e.g. 'Warm and brief. Call people sir or madam.'">
            {(id) => <Textarea id={id} rows={2} value={v.personality} maxLength={500} onChange={(e) => put('personality', e.target.value)} className="w-full" />}
          </Field>
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Speech to text</p>
            <Segmented<'auto' | 'gemini' | 'browser'> label="Speech to text" value={v.stt_engine} onChange={(x) => put('stt_engine', x)} options={[
              { value: 'auto', label: 'Auto (recommended)' }, { value: 'gemini', label: 'Gemini on the server' }, { value: 'browser', label: 'Browser speech' },
            ]} />
            <p className="text-xs text-muted">
              {v.stt_engine === 'auto'
                ? 'Browser speech for English and Hindi where the browser has it (fast, words show live); Gemini for Marathi, the Android app and other browsers.'
                : v.stt_engine === 'gemini'
                  ? 'Needs a Gemini key. Works on every phone and browser; each clip costs a little (see Usage).'
                  : 'Free, but only in Chrome and Edge, and the audio is handled by Google through the browser.'}
            </p>
            {v.stt_engine !== 'browser' && !geminiReady && <Notice>No Gemini key yet. Until one is added, devices that have browser speech use it instead; others get no voice.</Notice>}
          </div>
        </div>

        <div className="grid gap-4 sm:grid-cols-2">
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Languages</p>
            <div className="flex flex-wrap gap-1.5">
              {VOICE_LANGS.map((l) => <Chip key={l} pressed={v.languages.includes(l)} onClick={() => toggleLang(l)}>{LANG_NAMES[l]}</Chip>)}
            </div>
            {v.languages.length > 1 && (
              <div className="pt-1">
                <p className="mb-1 text-xs text-muted">Default language (each person can switch on their device)</p>
                <Segmented<VoiceLang> label="Default language" value={v.default_language} onChange={(x) => put('default_language', x)}
                  options={v.languages.map((l) => ({ value: l, label: LANG_NAMES[l] }))} />
              </div>
            )}
          </div>
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Default mode</p>
            <Segmented<'push' | 'continuous'> label="Default mode" value={v.mode} onChange={(x) => put('mode', x)} options={[
              { value: 'push', label: 'Push to talk' }, { value: 'continuous', label: 'Continuous' },
            ]} />
            <p className="text-xs text-muted">Push to talk: one question per tap. Continuous: listens again after each answer, until Stop or a quiet spell.</p>
          </div>
        </div>

        <div className="space-y-2">
          <div className="flex items-center gap-1">
            <Switch label="Read answers aloud" checked={v.speak_replies} onChange={(x) => put('speak_replies', x)} />
            <span className="text-[13px] text-body">Read answers aloud (each person can mute on their device)</span>
          </div>
          <div className="flex items-center gap-1">
            <Switch label="Say customer names aloud" checked={v.speak_names} onChange={(x) => put('speak_names', x)} />
            <span className="text-[13px] text-body">Say customer names aloud (off: "lead 123" is said instead)</span>
          </div>
          <div className="flex items-center gap-1">
            <Switch label="Allow “Hey CRM” wake word" checked={v.wake_word !== false} onChange={(x) => put('wake_word', x)} />
            <span className="text-[13px] text-body">Allow “Hey CRM” wake word (each person still switches it on for their own device)</span>
          </div>
        </div>

        <div className="grid gap-4 sm:grid-cols-2">
          <Field label={`Speaking speed: ${v.rate.toFixed(2)}×`} hint="1 is normal.">
            {(id) => <input id={id} type="range" min={0.7} max={1.3} step={0.05} value={v.rate} onChange={(e) => put('rate', Number(e.target.value))} className="w-full max-w-xs accent-[var(--brand)]" />}
          </Field>
          <Field label="Preferred voice name" hint="Optional. Part of a device voice name, e.g. 'Google' or 'Female'. Devices without it use their first voice for the language.">
            {(id) => <Input id={id} value={v.voice_hint} maxLength={60} onChange={(e) => put('voice_hint', e.target.value)} />}
          </Field>
        </div>
        <div className="space-y-2">
          <p className="text-[13px] font-bold text-ink">Test on this device</p>
          {v.languages.map((l) => <TestVoice key={l} lang={l} rate={v.rate} hint={v.voice_hint} />)}
        </div>

        <div className="flex flex-wrap gap-4">
          <NumberField label="End-of-speech silence (seconds)" hint="Recommended 2.5. Devices never use less than 2.0." step={0.1} min={0.8} max={5} value={v.silence_seconds} onChange={(n) => put('silence_seconds', n)} />
          <NumberField label="Longest clip (seconds)" hint="5 to 60" min={5} max={60} value={v.max_clip_seconds} onChange={(n) => put('max_clip_seconds', n)} />
          <NumberField label="Continuous mode ends after (seconds of quiet)" hint="10 to 300" min={10} max={300} value={v.continuous_idle_seconds} onChange={(n) => put('continuous_idle_seconds', n)} />
        </div>
      </div>
    </Card>
  );
}

function NumberField({ label, hint, value, onChange, step = 1, min = 0, max }: { label: string; hint?: string; value: number; onChange: (n: number) => void; step?: number; min?: number; max?: number }) {
  return (
    <Field label={label} hint={hint}>
      {(id) => <Input id={id} type="number" inputMode="decimal" min={min} max={max} step={step} value={Number.isFinite(value) ? value : 0} onChange={(e) => onChange(Number(e.target.value))} className="w-40" />}
    </Field>
  );
}

function Usage() {
  const { data, error } = useApi<any>('/ai/exec/usage?days=30', ['ai']);
  if (error) return <ErrorNote>{error}</ErrorNote>;
  if (!data) return <Spinner shape="list" />;
  const t = data.totals ?? {};
  // Changes by the AI: how many cards were made and what became of them.
  const acts = data.actions ?? {};
  const actCount = (k: string) => Number(acts[k] ?? 0);
  return (
    <Card className="mb-4">
      <CardHeader icon={<CircleDollarSign size={16} />} title="Usage, last 30 days" hint="Costs are estimates from the prices below, in US dollars."
        action={<Link to="/ai-audit" className="text-[13px] font-medium text-brand-ink underline">Open AI Audit</Link>} />
      <div className="space-y-4 px-4 pb-4">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[['AI calls', t.calls ?? 0], ['Chats', t.conversations ?? 0], ['Estimated cost', usd(t.cost_usd ?? 0)], ['Tokens read from cache', (t.cache_read_tokens ?? 0).toLocaleString('en-IN')]].map(([k, v]) => (
            <div key={String(k)} className="rounded-xl border border-line px-3 py-2"><p className="text-xs text-muted">{k}</p><p className="num text-lg font-bold text-ink">{v}</p></div>
          ))}
        </div>
        {ACTION_COUNTS.some(([k]) => actCount(k) > 0) && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">Changes by the AI</p>
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              {ACTION_COUNTS.map(([k, label]) => (
                <div key={k} className="rounded-xl border border-line px-3 py-2"><p className="text-xs text-muted">{label}</p><p className="num text-lg font-bold text-ink">{actCount(k)}</p></div>
              ))}
            </div>
          </div>
        )}
        {!!data.by_purpose?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">By use</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.by_purpose.map((p: any) => <li key={p.purpose ?? 'x'} className="flex justify-between py-1.5"><span>{purposeLabel(p.purpose)}</span><span className="num">{p.calls} calls · {usd(p.cost_usd)}</span></li>)}
            </ul>
          </div>
        )}
        {!!data.by_user?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">By person</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.by_user.map((u: any) => <li key={u.id ?? 'x'} className="flex justify-between py-1.5"><span>{u.name ?? 'Unknown'} <span className="text-muted">· {ROLE_LABELS[u.role as Role] ?? u.role}</span></span><span className="num">{u.calls} calls · {usd(u.cost_usd)}</span></li>)}
            </ul>
          </div>
        )}
        {!!data.by_model?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">By model</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.by_model.map((m: any) => <li key={`${m.provider}-${m.model}`} className="flex justify-between py-1.5"><span>{m.model}</span><span className="num">{m.calls} calls · {usd(m.cost_usd)}</span></li>)}
            </ul>
          </div>
        )}
        {!!data.tools?.length && (
          <div>
            <p className="mb-1 text-[13px] font-bold text-ink">Tools used</p>
            <ul className="divide-y divide-line text-[13px]">
              {data.tools.map((x: any) => <li key={x.tool} className="flex justify-between py-1.5"><span>{x.tool}</span><span className="num">{x.calls} · {x.proposed ? `${x.proposed} proposed · ` : ''}{x.done ? `${x.done} done · ` : ''}{x.denied ? `${x.denied} refused · ` : ''}{x.failed ? `${x.failed} failed · ` : ''}{x.avg_ms} ms</span></li>)}
            </ul>
          </div>
        )}
        {!!data.recent_tool_calls?.length && (
          <details>
            <summary className="cursor-pointer text-[13px] font-bold text-ink">Latest tool calls</summary>
            <ul className="mt-2 divide-y divide-line text-[12.5px]">
              {data.recent_tool_calls.map((c: any) => (
                <li key={c.id} className="py-1.5">
                  <span className="text-muted">{c.created_at} · {c.user_name}</span> · <span className="font-medium text-ink">{c.tool}</span>{' '}
                  <Badge tone={c.status === 'ok' || c.status === 'done' ? 'green' : c.status === 'proposed' ? 'info' : c.status === 'denied' ? 'amber' : 'red'}>{c.status}</Badge>
                  <code className="ml-1 break-all text-muted">{c.args}</code>{c.error && <span className="text-red-700 dark:text-red-300"> {c.error}</span>}
                </li>
              ))}
            </ul>
          </details>
        )}
        {!t.calls && <p className="text-[13px] text-muted">No AI questions yet.</p>}
      </div>
    </Card>
  );
}

export default function AiCenter() {
  const { data, error, reload } = useApi<State>('/ai/exec/settings');
  const [s, setS] = useState<Settings | null>(null);
  const { busy, run } = useAction();
  const toast = useToast();
  const voice = useApi<VoiceState>('/ai/voice/settings');
  const { user, can } = useAuth();
  const [vs, setVs] = useState<VoiceSettings | null>(null);
  const [vsSaved, setVsSaved] = useState('');
  useEffect(() => { if (data) setS(data.settings); }, [data]);
  useEffect(() => { if (voice.data) { setVs(voice.data.settings); setVsSaved(JSON.stringify(voice.data.settings)); } }, [voice.data]);
  if (error) return <Page><ErrorNote onRetry={reload}>{error}</ErrorNote></Page>;
  if (!data || !s) return <Page><Spinner /></Page>;

  const set = <K extends keyof Settings>(k: K, v: Settings[K]) => setS({ ...s, [k]: v });
  // A tool with no saved switch: look-ups on, changes off (the server reads them the same way).
  const toolSwitch = (t: Tool) => s.tools[t.name] ?? { enabled: t.kind !== 'write', roles: [] };
  const setTool = (name: string, next: { enabled: boolean; roles: Role[] }) => set('tools', { ...s.tools, [name]: next });
  const save = async () => {
    const voiceChanged = vs !== null && JSON.stringify(vs) !== vsSaved;
    const problem = voiceChanged ? voiceProblem(vs) : '';
    if (problem) { toast(problem, true); return; }
    const out = await run(async () => {
      const exec = await api.put<State>('/ai/exec/settings', s);
      setS(exec.settings);
      // Voice settings have their own record; sent only when changed.
      let saved: VoiceState | null = null;
      if (voiceChanged) {
        try {
          saved = await api.put<VoiceState>('/ai/voice/settings', { ...vs, voice_hint: vs.voice_hint.trim() });
        } catch (e) {
          // The AI settings above are already live; say so, so nobody wonders what was kept.
          throw new Error(`AI settings saved. Voice settings were not saved: ${(e as Error).message}`);
        }
      }
      return { exec, saved };
    }, 'AI settings saved');
    if (out?.saved) { setVs(out.saved.settings); setVsSaved(JSON.stringify(out.saved.settings)); }
    void reload();
  };
  const noKey = !data.keys.claude && !data.keys.gemini;
  const isAdmin = user?.role === 'admin';

  return (
    <Page>
      <PageHeader title="AI Command Center" subtitle="How the AI assistant thinks, what it may look up or change, and what it may spend." icon={<BrainCircuit size={20} />} tone="violet"
        actions={<Button variant="primary" busy={busy} onClick={() => void save()}>Save changes</Button>} />

      <Card className="mb-4">
        <CardHeader icon={<KeyRound size={16} />} title="AI connections" hint="Keys are stored encrypted on the server and never shown to anyone, including admins." />
        <div className="space-y-2 px-4 pb-4 text-[13px]">
          <p>Claude: {data.keys.claude ? <Badge tone="green">connected</Badge> : <Badge>no key</Badge>} <span className="text-muted">model {data.models.claude}</span></p>
          <p>Gemini: {data.keys.gemini ? <Badge tone="green">connected</Badge> : <Badge>no key</Badge>} <span className="text-muted">model {data.models.gemini}</span></p>
          <p className="text-muted">Order for questions now: {data.order.length ? data.order.map((o) => AI[o]).join(', then ') : 'none'}.</p>
          {noKey && <Notice>No AI key yet, so the assistant is off.</Notice>}
          <Link to="/settings?tab=Integrations" className="font-medium text-brand-ink underline">Add or change keys in Settings → Integrations</Link>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<BrainCircuit size={16} />} title="The brain" />
        <div className="grid gap-4 px-4 pb-4 sm:grid-cols-2">
          <div className="space-y-2 sm:col-span-2">
            <p className="text-[13px] font-bold text-ink">Main AI</p>
            <Segmented<Provider> label="Main AI" value={s.provider} onChange={(v) => set('provider', v)} options={[
              { value: 'auto', label: 'Same as Settings' }, { value: 'claude', label: 'Claude' }, { value: 'gemini', label: 'Gemini' },
            ]} />
            <div className="flex items-center gap-1">
              <Switch label="If the main AI is down, try the other one" checked={s.fallback} onChange={(v) => set('fallback', v)} />
              <span className="text-[13px] text-body">If the main AI is down, try the other one</span>
            </div>
          </div>
          <Field label="Claude model" hint={`Empty: ${data.models.claude}`}>
            {(id) => <Input id={id} value={s.claude_model} placeholder={data.models.claude} onChange={(e) => set('claude_model', e.target.value.trim())} />}
          </Field>
          <Field label="Fast model" hint="Recommended: claude-sonnet-5-5 for speed. It answers every question except 'why / plan / compare' ones, which use the main model. Empty: always the main model.">
            {(id) => <Input id={id} value={s.fast_model} placeholder="off" onChange={(e) => set('fast_model', e.target.value.trim())} />}
          </Field>
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Thinking effort (Claude)</p>
            <Segmented<Effort> label="Thinking effort" value={s.effort} onChange={(v) => set('effort', v)} options={[
              { value: 'low', label: 'Low' }, { value: 'medium', label: 'Medium' }, { value: 'high', label: 'High' },
            ]} />
            <p className="text-xs text-muted">Higher is slower and costs more. Recommended: Low.</p>
          </div>
          <div className="flex flex-wrap gap-4">
            <NumberField label="Look-ups per question" value={s.max_tool_calls} min={1} onChange={(n) => set('max_tool_calls', n)} />
            <NumberField label="Longest answer (tokens)" value={s.max_output_tokens} min={512} step={256} onChange={(n) => set('max_output_tokens', n)} />
          </div>
          <div className="space-y-2 sm:col-span-2">
            <div className="flex items-center gap-1">
              <Switch label="Custom commands on" checked={s.commands_enabled ?? true} onChange={(v) => set('commands_enabled', v)} />
              <span className="text-[13px] text-body">Custom commands are {(s.commands_enabled ?? true) ? 'on' : 'off for everyone'}</span>
            </div>
            <NumberField label="Command runs per person per day" hint="0 means no limit; up to 500" min={0} max={500} value={s.jobs_per_user_day ?? 30} onChange={(n) => set('jobs_per_user_day', n)} />
          </div>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<CircleDollarSign size={16} />} title="Budgets" hint="In US dollars. 0 means no limit. When a limit is reached the assistant stops answering until the next day or month (India time)." />
        <div className="space-y-3 px-4 pb-4">
          <div className="flex flex-wrap gap-4">
            <NumberField label="Per day, whole company" step={0.5} value={s.daily_budget_usd} onChange={(n) => set('daily_budget_usd', n)} />
            <NumberField label="Per month, whole company" step={1} value={s.monthly_budget_usd} onChange={(n) => set('monthly_budget_usd', n)} />
            <NumberField label="Per person per day" step={0.1} value={s.user_daily_budget_usd} onChange={(n) => set('user_daily_budget_usd', n)} />
            <NumberField label="Per person per month" hint="0 means no limit" step={1} max={10000} value={s.user_monthly_budget_usd ?? 0} onChange={(n) => set('user_monthly_budget_usd', n)} />
          </div>
          <p className="text-[13px] text-muted">
            Spent today {usd(data.budget.today)} · this month {usd(data.budget.month)}
            {' '}· you today {usd(data.budget.user_today)}{data.budget.user_month != null ? ` · you this month ${usd(data.budget.user_month)}` : ''}
          </p>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<ScrollText size={16} />} title="Company instructions" hint="Added to every conversation. Example: 'Always suggest a site visit for Hot leads. Our office closes at 7 pm.'" />
        <div className="space-y-3 px-4 pb-4">
          <Textarea aria-label="Company instructions" rows={5} maxLength={4000} value={s.instructions} onChange={(e) => set('instructions', e.target.value)} className="w-full" />
          <NumberField label="Keep chats for (days)" value={s.retention_days} min={1} onChange={(n) => set('retention_days', n)} />
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<ShieldCheck size={16} />} title="Limits" hint="These keep AI use and cost under control. The server checks them on every request." />
        <div className="space-y-3 px-4 pb-4">
          <div className="flex flex-wrap gap-4">
            <NumberField label="Chat time limit (minutes)" hint="From a chat's first question, idle time included. 0 means no limit." min={0} max={1440}
              value={s.max_conversation_minutes ?? 0} onChange={(n) => set('max_conversation_minutes', n)} />
            <NumberField label="Most steps in a command" hint="1 to 40. Longer commands stop until an admin shortens them." min={1} max={40}
              value={s.max_workflow_steps ?? 10} onChange={(n) => set('max_workflow_steps', n)} />
            <NumberField label="AI requests at once, per person" hint="1 to 10. Questions and voice clips." min={1} max={10}
              value={s.max_concurrent_per_user ?? 2} onChange={(n) => set('max_concurrent_per_user', n)} />
            <NumberField label="AI requests at once, whole company" hint="0 means no limit; up to 200." min={0} max={200}
              value={s.max_concurrent_total ?? 0} onChange={(n) => set('max_concurrent_total', n)} />
            <NumberField label="Keep tool and cost logs for (days)" hint="0 means keep for ever. Never less than 62 days." min={0} max={3650}
              value={s.audit_retention_days ?? 0} onChange={(n) => set('audit_retention_days', n)} />
          </div>
          {typeof data.running === 'number' && <p className="text-[13px] text-muted">Running now: <span className="num font-medium text-ink">{data.running}</span> AI {data.running === 1 ? 'request' : 'requests'}.</p>}
        </div>
      </Card>

      <ChangesCard s={s} set={set} />

      <ToolList title="What the AI may look up" icon={<Wrench size={16} />}
        hint="These tools only read. Each one also follows the person's own CRM permissions and lead visibility; switching a role on here never gives more access than the CRM does."
        tools={data.tools.filter((t) => t.kind !== 'write')} roles={data.roles} toolSwitch={toolSwitch} setTool={setTool} />
      <ToolList title="What the AI may change (each needs the employee's Yes)" icon={<PencilLine size={16} />}
        hint="Off until switched on here, and only while changes by the AI are on above. The AI only prepares a card; nothing changes until the employee presses Yes, and the CRM checks their permissions, team and lead visibility again at that moment."
        tools={data.tools.filter((t) => t.kind === 'write')} roles={data.roles} toolSwitch={toolSwitch} setTool={setTool} write />

      {can('settings.manage') && <CommandsCard pageTools={data.tools.filter((t) => !t.connector_only)} roles={data.roles} maxSteps={Math.min(40, Math.max(1, data.settings.max_workflow_steps ?? 10))} />}

      {isAdmin && <Approvals />}

      {voice.error ? <div className="mb-4"><ErrorNote onRetry={voice.reload}>{voice.error}</ErrorNote></div>
        : vs ? <VoiceCard v={vs} set={setVs} geminiReady={voice.data?.gemini_ready ?? false} /> : <div className="mb-4"><Spinner shape="list" /></div>}

      <Card className="mb-4">
        <CardHeader icon={<ListChecks size={16} />} title="Prices" hint="US dollars per million tokens, used for the cost estimates and budgets. Check your provider's price page and correct them here. An empty Audio in uses the default audio price for known models, else the Input price." />
        <div className="overflow-x-auto px-4 pb-4">
          <table className="w-full text-[13px]">
            <thead><tr className="text-left text-muted"><th className="py-1 pr-2">Model</th><th>Input</th><th>Output</th><th>Cache read</th><th>Cache write</th><th title="Price for spoken audio sent to the model. Empty: the default audio price for known models, otherwise the Input price.">Audio in</th></tr></thead>
            <tbody>
              {Object.entries(s.prices).map(([model, p]) => (
                <tr key={model}>
                  <td className="py-1 pr-2 font-medium text-ink">{model}</td>
                  {(['input', 'output', 'cache_read', 'cache_write'] as const).map((k) => (
                    <td key={k} className="pr-2">
                      <Input aria-label={`${model} ${k}`} type="number" min={0} step={0.01} value={p[k]} className={cx('w-24')}
                        onChange={(e) => set('prices', { ...s.prices, [model]: { ...p, [k]: Number(e.target.value) } })} />
                    </td>
                  ))}
                  <td className="pr-2">
                    <Input aria-label={`${model} audio input`} type="number" min={0} step={0.01} value={p.audio_input ?? ''} placeholder="default" className="w-24"
                      onChange={(e) => {
                        const { audio_input: _drop, ...rest } = p;
                        set('prices', { ...s.prices, [model]: e.target.value === '' ? rest : { ...p, audio_input: Number(e.target.value) } });
                      }} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {/* A new model starts at the dearest prices in the table, so it is never free by mistake; correct them after adding. */}
          <AddModel onAdd={(m) => set('prices', { ...s.prices, [m]: dearest(s.prices) })} />
        </div>
      </Card>

      <Usage />
      <div className="flex justify-end"><Button variant="primary" busy={busy} onClick={() => void save()}>Save changes</Button></div>
    </Page>
  );
}

function AddModel({ onAdd }: { onAdd: (model: string) => void }) {
  const [name, setName] = useState('');
  const ok = /^[\w.-]{2,60}$/.test(name);
  return (
    <div className="mt-2 flex items-center gap-2">
      <Input aria-label="Model name" placeholder="Add a model, e.g. claude-sonnet-5-5" value={name} onChange={(e) => setName(e.target.value.trim())} className="w-72" />
      <Button disabled={!ok} onClick={() => { onAdd(name); setName(''); }}>Add</Button>
    </div>
  );
}

/** One list of tools with their on/off switch and roles. Write tools say so, and default to off. */
function ToolList({ title, hint, icon, tools, roles, toolSwitch, setTool, write }: {
  title: string; hint: string; icon: ReactNode; tools: Tool[]; roles: Role[]; write?: boolean;
  toolSwitch: (t: Tool) => { enabled: boolean; roles: Role[] }; setTool: (name: string, next: { enabled: boolean; roles: Role[] }) => void;
}) {
  if (!tools.length) return null;
  return (
    <Card className="mb-4">
      <CardHeader icon={icon} title={title} hint={hint} />
      <ul className="divide-y divide-line px-4 pb-2">
        {tools.map((t) => {
          const sw = toolSwitch(t);
          return (
            <li key={t.name} className="py-3">
              <div className="flex items-start justify-between gap-3">
                <div className="min-w-0">
                  <p className="font-bold text-ink">{t.label} {write ? <Badge tone="amber">changes data · needs Yes</Badge> : <Badge>read only</Badge>}{t.connector_only && <> <Badge>Claude connector</Badge></>}</p>
                  <p className="text-[13px] text-muted">{t.description}</p>
                  {(t.permission || t.feature || t.fixed_roles) && (
                    <p className="mt-0.5 text-xs text-muted">
                      {t.permission && <>Needs the “{t.permission}” permission. </>}{t.feature && <>Part: {t.feature}. </>}{t.fixed_roles && <>Only {t.fixed_roles.map((r) => ROLE_LABELS[r]).join(', ')}.</>}
                    </p>
                  )}
                </div>
                <Switch label={`Allow ${t.label}`} checked={sw.enabled} onChange={(v) => setTool(t.name, { ...sw, enabled: v })} />
              </div>
              {sw.enabled && (
                <div className="mt-2 flex flex-wrap items-center gap-1.5">
                  <span className="text-xs text-muted">Roles:</span>
                  <Chip pressed={!sw.roles.length} onClick={() => setTool(t.name, { ...sw, roles: [] })}>Everyone allowed by the CRM</Chip>
                  {roles.map((r) => (
                    <Chip key={r} pressed={sw.roles.includes(r)} onClick={() => setTool(t.name, { ...sw, roles: sw.roles.includes(r) ? sw.roles.filter((x) => x !== r) : [...sw.roles, r] })}>{ROLE_LABELS[r]}</Chip>
                  ))}
                </div>
              )}
            </li>
          );
        })}
      </ul>
    </Card>
  );
}

/** The master switch and limits for changes by the AI. Saved with the page's Save button. */
function ChangesCard({ s, set }: { s: Settings; set: <K extends keyof Settings>(k: K, v: Settings[K]) => void }) {
  const on = Boolean(s.writes_enabled);
  return (
    <Card className="mb-4">
      <CardHeader icon={<ShieldCheck size={16} />} title="Changes by the AI" hint="The AI can prepare a change (a follow-up, a stage, reassigning leads, a message to staff). It shows the employee a card, and only their Yes on the card makes the change. Saved with the page's Save button." />
      <div className="space-y-4 px-4 pb-4">
        <div className="flex items-center gap-1">
          <Switch label="Let the AI prepare changes" checked={on} onChange={(x) => set('writes_enabled', x)} />
          <span className="text-[13px] text-body">Changes by the AI are {on ? 'on' : 'off'}{on ? '' : ': the AI can only look things up'}</span>
        </div>
        <p className="rounded-xl bg-surface-2 px-3 py-2 text-xs text-muted">
          The AI never gets more than the employee: every change is checked again against their permissions, team and lead visibility when they press Yes. It cannot delete anything, take payments, change permissions or touch HR. Large changes need the number typed on the card, and an admin's approval when the employee is not an admin.
        </p>
        <div className="flex flex-wrap gap-4">
          <NumberField label="A card expires after (minutes)" hint="2 to 60" min={2} max={60} value={s.action_expiry_minutes} onChange={(n) => set('action_expiry_minutes', n)} />
          <NumberField label="Admin approval waits for (hours)" hint="1 to 72" min={1} max={72} value={s.approval_expiry_hours} onChange={(n) => set('approval_expiry_hours', n)} />
          <NumberField label="Changes per person per day" hint="0 means no limit; up to 500" min={0} max={500} value={s.max_writes_per_user_day} onChange={(n) => set('max_writes_per_user_day', n)} />
          <NumberField label="Large change from (records)" hint="More than this needs the typed number; 1 to 500" min={1} max={500} value={s.high_risk_records} onChange={(n) => set('high_risk_records', n)} />
        </div>
        <div className="flex items-center gap-1">
          <Switch label="Allow a spoken yes" checked={Boolean(s.voice_confirm)} onChange={(x) => set('voice_confirm', x)} />
          <span className="text-[13px] text-body">Allow a spoken “yes” for small changes (large changes and changes that need a reason are always confirmed on screen)</span>
        </div>
      </div>
    </Card>
  );
}

interface ApprovalRecord { lead_id?: number; user_id?: number; name: string; from?: string; to?: string; note?: string }
interface Approval {
  id: number; tool: string; label: string; summary: string; question: string; records: ApprovalRecord[]; count: number; expires_at: string;
  warnings?: string[]; requester_name?: string; user_name?: string; requester?: { id?: number; name?: string } | null;
}
/** Server times are UTC 'YYYY-MM-DD HH:MM:SS': shown in this browser's own time. */
const localTime = (t: string) => {
  const ms = Date.parse(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}(:\d{2})?$/.test(t) ? `${t.replace(' ', 'T')}Z` : t);
  return Number.isFinite(ms) ? new Date(ms).toLocaleString([], { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }) : t;
};
const whoAsked = (a: Approval) => a.requester_name || a.requester?.name || a.user_name || 'Someone';

/** Large changes that non-admins asked the AI for, waiting for an admin's Yes. Approving runs the change as the person who asked. */
function Approvals() {
  const { data, error, reload } = useApi<any>('/ai/approvals', ['ai']);
  const { busyId, run } = useRowAction<string>();
  const confirm = useConfirm();
  const promptText = usePromptText();
  const toast = useToast();
  const location = useLocation();
  const box = useRef<HTMLDivElement>(null);
  const list: Approval[] = Array.isArray(data) ? data : data?.approvals ?? data?.actions ?? [];
  // A link to /ai-center#approvals (the admin's alert) lands here once the list has loaded.
  useEffect(() => {
    if (location.hash === '#approvals' && data) box.current?.scrollIntoView({ block: 'start' });
  }, [location.hash, data]);

  const approve = async (a: Approval) => {
    const ok = await confirm({
      title: 'Approve this change?',
      body: <><p className="font-medium text-ink">{a.summary}</p><p className="mt-1 text-[13px] text-muted">It runs now, as {whoAsked(a)}, after the CRM checks their permissions again. {a.count} {a.count === 1 ? 'record' : 'records'}.</p></>,
      confirmLabel: 'Approve and run',
    });
    if (!ok) return;
    const r = await run(`a${a.id}`, () => api.post<{ action?: { outcome?: string; status?: string } }>(`/ai/approvals/${a.id}/approve`, {}));
    if (r) toast(r.action?.outcome || 'Approved.', r.action?.status === 'failed' || r.action?.status === 'stale');
    void reload();
  };
  const reject = async (a: Approval) => {
    const note = await promptText({ title: 'Do not approve this change?', label: 'Note for the person who asked (optional)', confirmLabel: 'Do not approve', multiline: true, maxLength: 300 });
    if (note === null) return;
    await run(`r${a.id}`, () => api.post(`/ai/approvals/${a.id}/reject`, note ? { note } : {}), 'Not approved. Nothing was changed.');
    // Reload whatever happened: a card another admin already handled (or that expired) must leave the list.
    void reload();
  };

  return (
    <div id="approvals" ref={box} className="scroll-mt-20">
      <Card className="mb-4">
        <CardHeader icon={<ShieldCheck size={16} />} title="Approvals" count={list.length || undefined}
          hint="Large changes that people asked the AI for. Nothing has changed yet. Approving runs the change as the person who asked, with their permissions." />
        <div className="px-4 pb-4">
          {error ? <ErrorNote onRetry={reload}>{error}</ErrorNote>
            : !data ? <Spinner shape="list" />
            : !list.length ? <p className="text-[13px] text-muted">Nothing is waiting for approval.</p>
            : (
              <ul className="space-y-3">
                {list.map((a) => {
                  const shown = (a.records ?? []).slice(0, 10);
                  const more = Math.max(0, (a.records?.length ?? 0) - shown.length);
                  return (
                    <li key={a.id} className="rounded-2xl border border-line p-3">
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div className="min-w-0">
                          <p className="text-xs text-muted">{a.label || a.tool} · asked by <span className="font-medium text-ink">{whoAsked(a)}</span> · expires {localTime(a.expires_at)}</p>
                          <p className="mt-0.5 font-bold break-words text-ink">{a.summary}</p>
                          {a.question && <p className="text-[12.5px] break-words text-muted">They asked: “{a.question}”</p>}
                        </div>
                        <Badge tone="amber">{a.count} {a.count === 1 ? 'record' : 'records'}</Badge>
                      </div>
                      {!!shown.length && (
                        <ul className="mt-2 divide-y divide-line/70 rounded-xl border border-line/70 px-2.5 text-[13px]">
                          {shown.map((r, i) => (
                            <li key={i} className="py-1.5 break-words">
                              <span className="font-medium text-ink">{r.name}</span>{r.lead_id ? <span className="num text-muted"> #{r.lead_id}</span> : null}
                              {(r.from || r.to) && <span className="text-body"> · {r.from || '—'} → {r.to || '—'}</span>}
                              {r.note && <span className="block text-[12.5px] text-muted">{r.note}</span>}
                            </li>
                          ))}
                        </ul>
                      )}
                      {more > 0 && <p className="num mt-1 text-[12.5px] text-muted">and {more} more</p>}
                      {!!a.warnings?.length && <ul className="mt-1.5 list-disc pl-5 text-[12.5px] text-warn-ink">{a.warnings.map((w) => <li key={w}>{w}</li>)}</ul>}
                      <div className="mt-3 flex flex-wrap gap-2">
                        <Button variant="primary" size="sm" busy={busyId === `a${a.id}`} disabled={busyId !== null} onClick={() => void approve(a)}>Approve</Button>
                        <Button size="sm" busy={busyId === `r${a.id}`} disabled={busyId !== null} onClick={() => void reject(a)}>Reject</Button>
                      </div>
                    </li>
                  );
                })}
              </ul>
            )}
        </div>
      </Card>
    </div>
  );
}

// ---------- Custom commands (Release D) ----------
type Output = CommandDef['output'];
const BLANK = (): EditDef => ({
  name: '', triggers: [], description: '', instructions: '', roles: [], steps: [aiStep('')], output: 'short', approval: 'employee', model: 'main',
  max_tool_calls: 5, max_changes: 0, max_minutes: 5,
});
/** Starting points. Nothing is saved until the admin presses Save. */
const EXAMPLES: { title: string; about: string; make: () => EditDef }[] = [
  {
    title: 'Morning sales summary',
    about: "Yesterday's and today's leads, hot leads, overdue follow-ups, today's visits and recent bookings.",
    make: () => ({
      ...BLANK(), name: 'Morning sales summary', triggers: ['good morning crm'], model: 'fast', output: 'bullets',
      description: "Yesterday's and today's leads, hot leads, overdue follow-ups, today's visits and recent bookings.",
      steps: [
        lookup('search_leads', { created_from: '{{yesterday}}', created_to: '{{yesterday}}', limit: 1 }, "Yesterday's leads"),
        lookup('search_leads', { created_from: '{{today}}', created_to: '{{today}}', limit: 1 }, "Today's new leads"),
        lookup('get_hot_leads', { limit: 10 }, 'Hot leads'),
        lookup('get_followups', { view: 'overdue', limit: 10 }, 'Overdue follow-ups'),
        lookup('get_site_visits', { from: '{{today}}', to: '{{today}}' }, "Today's site visits"),
        lookup('get_bookings', { from: '{{yesterday}}', to: '{{today}}', limit: 10 }, 'Recent bookings'),
        aiStep('Summarise the numbers and list the 3 most urgent actions.', [], 'Summary'),
      ],
    }),
  },
  {
    title: 'CP recovery',
    about: 'Picks a CP call list and shares a fair batch with the telecallers. An admin approves it.',
    make: () => ({
      ...BLANK(), name: 'CP recovery', triggers: ['start cp recovery'], approval: 'admin', max_changes: 1,
      description: 'Picks a CP call list and shares a fair batch with the telecallers. An admin approves it.',
      steps: [
        lookup('list_call_lists', {}, 'Call lists'),
        lookup('list_staff', { role: 'telecaller' }, 'Telecallers'),
        aiStep('Pick the CP list with the most waiting numbers and prepare a fair batch for the available telecallers. Ask which list if it is unclear.',
          ['list_call_lists', 'list_staff', 'distribute_call_list_batch'], 'Prepare the batch'),
      ],
    }),
  },
  {
    title: 'Report to my manager',
    about: "Prepares today's report for your manager. You say Yes before it is sent.",
    make: () => ({
      ...BLANK(), name: 'Report to my manager', triggers: ["send today's report to my manager"], max_changes: 1,
      description: "Prepares today's report for your manager. You say Yes before it is sent.",
      steps: [
        lookup('report_summary', { days: 1 }, "Today's numbers"),
        aiStep('Prepare to send the daily report to my manager.', ['send_report'], 'Send the report'),
      ],
    }),
  },
];
const OUTPUTS: { value: Output; label: string }[] = [
  { value: 'short', label: 'Short answer' }, { value: 'bullets', label: 'Bullet points' }, { value: 'report', label: 'Short report' }, { value: 'spoken', label: 'Read aloud' },
];
const DATE_WORDS = 'Write it as {"name": "value"}. Date words: {{today}}, {{yesterday}}, {{tomorrow}}, {{days_ago:7}}, {{week_start}}, {{month_start}}. {{me}} is the person running the command.';

const parseDef = (d: CommandDef | string | null | undefined): CommandDef | null => {
  if (!d) return null;
  if (typeof d !== 'string') return d;
  try { return JSON.parse(d) as CommandDef; } catch { return null; }
};
const toEdit = (d: CommandDef): EditDef => ({
  ...BLANK(), ...d,
  triggers: [...(d.triggers ?? [])], roles: [...(d.roles ?? [])],
  steps: (d.steps ?? []).map((st) => (st.kind === 'lookup' ? lookup(st.tool, st.args ?? {}, st.label ?? '') : aiStep(st.instructions ?? '', st.tools ?? [], st.label ?? ''))),
});
type PillTone = 'neutral' | 'green' | 'amber' | 'red' | 'info';
const JOB_TONE: Record<string, { label: string; tone: PillTone }> = {
  queued: { label: 'Starting', tone: 'info' }, running: { label: 'Running', tone: 'info' }, awaiting_confirm: { label: 'Waiting for a Yes', tone: 'amber' },
  done: { label: 'Done', tone: 'green' }, failed: { label: 'Failed', tone: 'red' }, cancelled: { label: 'Stopped', tone: 'neutral' },
};
const jobTone = (status: string) => JOB_TONE[status] ?? { label: status, tone: 'neutral' as PillTone };
const STEP_TONE: Record<string, { label: string; tone: PillTone }> = {
  running: { label: 'Working', tone: 'info' }, done: { label: 'Done', tone: 'green' }, failed: { label: 'Failed', tone: 'red' }, skipped: { label: 'Skipped', tone: 'amber' },
};

/** What the list says about a command: live, off, a draft, or changed since it went live. */
function commandPill(c: CommandRow): { label: string; tone: PillTone } {
  if (c.status === 'disabled') return { label: 'Off', tone: 'neutral' };
  if (c.status === 'published') {
    if (c.published_version === c.version) return { label: 'Live', tone: 'green' };
    return c.tested_version === c.version ? { label: 'Live · new version tested', tone: 'info' } : { label: 'Changed, test again', tone: 'amber' };
  }
  return c.tested_version === c.version ? { label: 'Draft · tested', tone: 'info' } : { label: 'Draft', tone: 'neutral' };
}
const passedTest = (c: CommandRow) => c.tested_version != null && c.tested_version === c.version;
const isLive = (c: CommandRow) => c.status === 'published' && c.published_version === c.version;

/** Admin-made commands: a phrase the employee says or taps runs a fixed set of look-ups and AI steps. */
function CommandsCard({ pageTools, roles, maxSteps }: { pageTools: Tool[]; roles: Role[]; maxSteps: number }) {
  const { data, error, reload } = useApi<{ commands: CommandRow[]; tools?: Tool[] }>('/ai/commands', ['ai']);
  const { busyId, run } = useRowAction<string>();
  const confirm = useConfirm();
  const location = useLocation();
  const box = useRef<HTMLDivElement>(null);
  const [editing, setEditing] = useState<{ id: number | null; def: EditDef } | null>(null);
  const [testing, setTesting] = useState<CommandRow | null>(null);
  const [picking, setPicking] = useState(false);
  const list = data?.commands ?? [];
  const tools = data?.tools?.length ? data.tools : pageTools;
  // A link to /ai-center#commands (a finished run's alert) lands here once the list has loaded.
  useEffect(() => {
    if (location.hash === '#commands' && data) box.current?.scrollIntoView({ block: 'start' });
  }, [location.hash, data]);

  const publish = async (c: CommandRow) => {
    const ok = await confirm({ title: `Make "${c.name}" live?`, body: 'Everyone it is meant for can use it right away, by saying its phrase or tapping it in the assistant.', confirmLabel: 'Make it live' });
    if (!ok) return;
    await run(`p${c.id}`, () => api.post(`/ai/commands/${c.id}/publish`, {}), 'The command is live.');
    void reload();
  };
  const toggle = async (c: CommandRow) => {
    const off = c.status !== 'disabled';
    await run(`o${c.id}`, () => api.post(`/ai/commands/${c.id}/${off ? 'disable' : 'enable'}`, {}), off ? 'Switched off. Runs in progress stop at their next step.' : 'Switched on.');
    void reload();
  };
  const remove = async (c: CommandRow) => {
    const ok = await confirm({ title: `Delete "${c.name}"?`, body: 'It was never live, so nobody has used it. This cannot be undone.', confirmLabel: 'Delete', danger: true });
    if (!ok) return;
    await run(`d${c.id}`, () => api.del(`/ai/commands/${c.id}`), 'Deleted.');
    void reload();
  };
  const edit = (c: CommandRow) => {
    const d = parseDef(c.draft) ?? parseDef(c.published);
    setEditing({ id: c.id, def: d ? toEdit(d) : { ...BLANK(), name: c.name } });
  };

  return (
    <div id="commands" ref={box} className="scroll-mt-20">
      <Card className="mb-4">
        <CardHeader icon={<Zap size={16} />} title="Custom commands" count={list.length || undefined}
          hint="A phrase like 'good morning CRM' runs a set of look-ups and AI steps for the person who says it. Each step uses only that person's own permissions, and changes still need their Yes on a card. Test a command before it goes live."
          action={<Button size="sm" variant="primary" onClick={() => setPicking(true)}><Plus size={14} />New command</Button>} />
        <div className="space-y-3 px-4 pb-4">
          {error ? <ErrorNote onRetry={reload}>{error}</ErrorNote>
            : !data ? <Spinner shape="list" />
            : !list.length ? <p className="text-[13px] text-muted">No commands yet. Press New command to start from an example.</p>
            : (
              <ul className="space-y-3">
                {list.map((c) => {
                  const d = parseDef(c.draft);
                  const pill = commandPill(c);
                  const t = c.last_test;
                  const neverLive = c.published_version == null && !c.published;
                  return (
                    <li key={c.id} className="ai-cmd-item rounded-2xl border border-line p-3">
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div className="min-w-0">
                          <p className="font-bold break-words text-ink">{c.name}</p>
                          {!!d?.triggers?.length && <p className="text-[12.5px] break-words text-muted">Phrases: {d.triggers.map((x) => `“${x}”`).join(', ')}</p>}
                          {d?.description && <p className="text-[12.5px] break-words text-body">{d.description}</p>}
                        </div>
                        <Badge tone={pill.tone}>{pill.label}</Badge>
                      </div>
                      <p className="mt-1 text-xs break-words text-muted">
                        {t ? <>Last test: <span className="font-medium text-ink">{jobTone(t.status).label}</span>{t.error ? ` (${t.error})` : ''} · {localTime(t.finished_at || t.created_at)}.</> : 'Not tested yet.'}
                        {t && !passedTest(c) ? ' This version has not passed a test yet.' : ''}
                      </p>
                      {c.over_limit && <p className="mt-1 text-xs text-warn-ink">This command has more steps than the limit of {maxSteps}. It will not run until you shorten it.</p>}
                      <div className="mt-2.5 flex flex-wrap gap-2">
                        <Button size="sm" onClick={() => edit(c)}><PencilLine size={14} />Edit</Button>
                        <Button size="sm" onClick={() => setTesting(c)}><FlaskConical size={14} />Test</Button>
                        <Button size="sm" variant="primary" busy={busyId === `p${c.id}`} disabled={busyId !== null || !passedTest(c) || isLive(c)}
                          title={!passedTest(c) ? 'Test this version first.' : isLive(c) ? 'This version is already live.' : undefined} onClick={() => void publish(c)}>
                          <Rocket size={14} />Publish
                        </Button>
                        <Button size="sm" busy={busyId === `o${c.id}`} disabled={busyId !== null} onClick={() => void toggle(c)}>
                          <Power size={14} />{c.status === 'disabled' ? 'Switch on' : 'Switch off'}
                        </Button>
                        {neverLive && <Button size="sm" variant="danger" busy={busyId === `d${c.id}`} disabled={busyId !== null} onClick={() => void remove(c)}><Trash2 size={14} />Delete</Button>}
                      </div>
                    </li>
                  );
                })}
              </ul>
            )}
          <RecentRuns />
        </div>
      </Card>

      {picking && (
        <Modal title="New command" onClose={() => setPicking(false)}>
          <p className="mb-3 text-[13px] text-muted">Start from an example and change it, or start empty. Nothing is saved until you press Save.</p>
          <div className="space-y-2">
            {EXAMPLES.map((x) => (
              <button key={x.title} type="button" onClick={() => { setPicking(false); setEditing({ id: null, def: x.make() }); }}
                className="press flex min-h-11 w-full flex-col items-start rounded-2xl border border-line px-3.5 py-2.5 text-left hover:border-brand/40 hover:bg-brand-soft">
                <span className="text-[14px] font-semibold text-ink">{x.title}</span>
                <span className="text-[12.5px] text-muted">{x.about}</span>
              </button>
            ))}
            <button type="button" onClick={() => { setPicking(false); setEditing({ id: null, def: BLANK() }); }}
              className="press flex min-h-11 w-full items-center rounded-2xl border border-dashed border-line px-3.5 py-2.5 text-left text-[14px] font-semibold text-ink hover:bg-surface-2">
              Start empty
            </button>
          </div>
        </Modal>
      )}
      {editing && (
        <CommandEditor id={editing.id} initial={editing.def} tools={tools} roles={roles} maxSteps={maxSteps} onClose={() => setEditing(null)}
          onSaved={(row, thenTest) => { setEditing(null); void reload(); if (thenTest && row) setTesting(row); }} />
      )}
      {testing && <TestPanel command={testing} onClose={() => setTesting(null)} onFinished={() => void reload()} />}
    </div>
  );
}

/** The editor for one command. The server checks everything again on Save and says what is wrong. */
function CommandEditor({ id, initial, tools, roles, maxSteps, onClose, onSaved }: {
  id: number | null; initial: EditDef; tools: Tool[]; roles: Role[]; maxSteps: number; onClose: () => void; onSaved: (row: CommandRow | null, thenTest: boolean) => void;
}) {
  const [d, setD] = useState<EditDef>(initial);
  const [phrase, setPhrase] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState<'save' | 'test' | null>(null);
  const put = <K extends keyof EditDef>(k: K, v: EditDef[K]) => setD((x) => ({ ...x, [k]: v }));
  const setStep = (key: number, next: EditStep) => setD((x) => ({ ...x, steps: x.steps.map((st) => (st.key === key ? next : st)) }));
  const move = (i: number, by: number) => setD((x) => {
    const j = i + by;
    if (j < 0 || j >= x.steps.length) return x;
    const steps = [...x.steps];
    [steps[i], steps[j]] = [steps[j], steps[i]];
    return { ...x, steps };
  });
  const readTools = tools.filter((t) => t.kind !== 'write');
  const known = (name: string) => tools.some((t) => t.name === name);
  const addPhrase = () => {
    const p = phrase.trim().replace(/\s+/g, ' ');
    if (p.length < 3 || d.triggers.length >= 5) return;
    if (!d.triggers.some((x) => x.toLowerCase() === p.toLowerCase())) put('triggers', [...d.triggers, p]);
    setPhrase('');
  };
  const aiCount = d.steps.filter((st) => st.kind === 'ai').length;
  const last = d.steps[d.steps.length - 1];

  const save = async (thenTest: boolean) => {
    const def = fromEdit(d, new Set(tools.filter((t) => t.kind === 'write').map((t) => t.name)));
    if (typeof def === 'string') { setError(def); return; }
    setBusy(thenTest ? 'test' : 'save');
    setError('');
    try {
      const r = id ? await api.put<any>(`/ai/commands/${id}`, { def }) : await api.post<any>('/ai/commands', { def });
      const row: CommandRow | null = r?.command ?? (r && typeof r.id === 'number' ? r : null);
      const fallback: CommandRow | null = id ? { id, name: def.name, status: 'draft', version: 0, published_version: null, tested_version: null, draft: def, published: null, updated_at: '' } : null;
      onSaved(row ?? fallback, thenTest);
    } catch (e) {
      setError((e as Error).message || 'Could not save. Please try again.');
    } finally {
      setBusy(null);
    }
  };

  return (
    <Modal title={id ? `Edit "${initial.name || 'command'}"` : 'New command'} onClose={onClose} wide
      footer={<>
        {error && <p className="mr-auto basis-full text-[13px] break-words text-danger-ink sm:basis-auto" role="alert">{error}</p>}
        <Button onClick={onClose}>Cancel</Button>
        <Button busy={busy === 'test'} disabled={busy !== null} onClick={() => void save(true)}>Save and test</Button>
        <Button variant="primary" busy={busy === 'save'} disabled={busy !== null} onClick={() => void save(false)}>Save</Button>
      </>}>
      <div className="ai-cmd-editor space-y-5">
        {id && <p className="rounded-xl bg-surface-2 px-3 py-2 text-xs text-muted">Saving makes a new version. If this command is live, people keep getting the live version until you test and publish the new one.</p>}
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Name" hint="2 to 60 letters. Shown on the button in the assistant.">
            {(fid) => <Input id={fid} value={d.name} maxLength={60} onChange={(e) => put('name', e.target.value)} />}
          </Field>
          <Field label="What it does" hint="Optional, up to 200 letters. Employees see it on the button.">
            {(fid) => <Input id={fid} value={d.description} maxLength={200} onChange={(e) => put('description', e.target.value)} />}
          </Field>
        </div>

        <div>
          <p className="text-[13px] font-bold text-ink">Phrases that start it</p>
          <p className="mb-1.5 text-xs text-muted">1 to 5 phrases. It runs when someone says or types exactly this, or this followed by more words.</p>
          <div className="mb-2 flex flex-wrap gap-1.5">
            {d.triggers.map((p) => <Chip key={p} onRemove={() => put('triggers', d.triggers.filter((x) => x !== p))}>{p}</Chip>)}
            {!d.triggers.length && <span className="text-[13px] text-muted">No phrase yet.</span>}
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Input aria-label="New phrase" placeholder="e.g. good morning crm" value={phrase} maxLength={80} className="w-72"
              onChange={(e) => setPhrase(e.target.value)} onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); addPhrase(); } }} />
            <Button disabled={phrase.trim().length < 3 || d.triggers.length >= 5} onClick={addPhrase}>Add phrase</Button>
          </div>
        </div>

        <Field label="General instructions" hint="Optional, up to 2000 letters. Given to every AI step. They can only narrow what the AI does, never give it more.">
          {(fid) => <Textarea id={fid} rows={3} maxLength={2000} value={d.instructions} onChange={(e) => put('instructions', e.target.value)} className="w-full" />}
        </Field>

        <fieldset>
          <legend className="text-[13px] font-bold text-ink">Who can use it</legend>
          <p className="mb-1.5 text-xs text-muted">Tick none for everyone who can use the assistant.</p>
          <div className="flex flex-wrap gap-x-4 gap-y-1.5">
            {roles.map((r) => (
              <label key={r} className="inline-flex min-h-9 items-center gap-2 text-[13px] text-body">
                <input type="checkbox" className="size-4 accent-[var(--brand)]" checked={d.roles.includes(r)}
                  onChange={(e) => put('roles', e.target.checked ? [...d.roles, r] : d.roles.filter((x) => x !== r))} />
                {ROLE_LABELS[r]}
              </label>
            ))}
          </div>
        </fieldset>

        <div className="grid gap-4 sm:grid-cols-2">
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">AI model</p>
            <Segmented<CommandDef['model']> label="AI model" value={d.model} onChange={(v) => put('model', v)} options={[{ value: 'main', label: 'Main' }, { value: 'fast', label: 'Fast and cheaper' }]} />
            <p className="text-xs text-muted">Fast uses the fast model set in The brain. Without one, the main model is used.</p>
          </div>
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Changes need</p>
            <Segmented<CommandDef['approval']> label="Changes need" value={d.approval} onChange={(v) => put('approval', v)} options={[{ value: 'employee', label: "Employee's Yes" }, { value: 'admin', label: 'Admin must approve' }]} />
            <p className="text-xs text-muted">Admin must approve: the employee's Yes sends the change to an admin first.</p>
          </div>
        </div>
        <div className="space-y-1">
          <p className="text-[13px] font-bold text-ink">Answer format</p>
          <Segmented<Output> label="Answer format" value={d.output} onChange={(v) => put('output', v)} options={OUTPUTS} />
        </div>
        <div className="flex flex-wrap gap-4">
          <NumberField label="Look-ups per AI step" hint="1 to 20" min={1} max={20} value={d.max_tool_calls} onChange={(n) => put('max_tool_calls', n)} />
          <NumberField label="Changes per run" hint="0 to 3. 0: it only looks things up." min={0} max={3} value={d.max_changes} onChange={(n) => put('max_changes', n)} />
          <NumberField label="Longest run (minutes)" hint="1 to 30" min={1} max={30} value={d.max_minutes} onChange={(n) => put('max_minutes', n)} />
        </div>

        <div>
          <p className="text-[13px] font-bold text-ink">Steps</p>
          <p className="mb-2 text-xs text-muted">Up to {maxSteps} steps, at most 4 of them AI steps. Look-ups run without the AI. The last step must be an AI step: it writes the answer.</p>
          <ol className="space-y-3">
            {d.steps.map((st, i) => (
              <li key={st.key} className="ai-cmd-step rounded-2xl border border-line p-3">
                <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                  <p className="text-[13px] font-bold text-ink">Step {i + 1}: {st.kind === 'lookup' ? 'Look up' : 'AI step'}</p>
                  <div className="flex items-center gap-1">
                    <IconButton label={`Move step ${i + 1} up`} disabled={i === 0} onClick={() => move(i, -1)}><ArrowUp size={15} /></IconButton>
                    <IconButton label={`Move step ${i + 1} down`} disabled={i === d.steps.length - 1} onClick={() => move(i, 1)}><ArrowDown size={15} /></IconButton>
                    <IconButton label={`Remove step ${i + 1}`} disabled={d.steps.length === 1} onClick={() => put('steps', d.steps.filter((x) => x.key !== st.key))}><Trash2 size={15} /></IconButton>
                  </div>
                </div>
                <div className="space-y-3">
                  <Field label="Label" hint="Optional. Shown while it runs, e.g. 'Hot leads'.">
                    {(fid) => <Input id={fid} value={st.label} maxLength={60} onChange={(e) => setStep(st.key, { ...st, label: e.target.value })} />}
                  </Field>
                  {st.kind === 'lookup' ? (
                    <>
                      <Field label="What to look up">
                        {(fid) => (
                          <Select id={fid} value={st.tool} onChange={(e) => setStep(st.key, { ...st, tool: e.target.value })}>
                            {!readTools.some((t) => t.name === st.tool) && <option value={st.tool}>{st.tool ? `${st.tool} (not available)` : 'Choose…'}</option>}
                            {readTools.map((t) => <option key={t.name} value={t.name}>{t.label}</option>)}
                          </Select>
                        )}
                      </Field>
                      <Field label="Details" hint={DATE_WORDS}>
                        {(fid) => <Textarea id={fid} rows={2} spellCheck={false} value={st.argsText} onChange={(e) => setStep(st.key, { ...st, argsText: e.target.value })} className="w-full font-mono text-[12.5px]" />}
                      </Field>
                    </>
                  ) : (
                    <>
                      <Field label="What the AI does in this step" hint="Up to 2000 letters.">
                        {(fid) => <Textarea id={fid} rows={3} maxLength={2000} value={st.instructions} onChange={(e) => setStep(st.key, { ...st, instructions: e.target.value })} className="w-full" />}
                      </Field>
                      <fieldset>
                        <legend className="text-[13px] font-medium text-body">Tools the AI may use in this step</legend>
                        <p className="mb-1 text-xs text-muted">Tick none to use only the results of earlier steps.{d.max_changes === 0 ? ' Tools that change data need "Changes per run" above 0.' : ''}</p>
                        <div className="grid gap-x-4 gap-y-1 sm:grid-cols-2">
                          {tools.map((t) => {
                            const write = t.kind === 'write';
                            const off = write && d.max_changes === 0;
                            return (
                              <label key={t.name} className={cx('inline-flex min-h-9 items-center gap-2 text-[13px]', off ? 'text-muted' : 'text-body')}>
                                <input type="checkbox" className="size-4 shrink-0 accent-[var(--brand)]" disabled={off} checked={st.tools.includes(t.name) && !off}
                                  onChange={(e) => setStep(st.key, { ...st, tools: e.target.checked ? [...st.tools, t.name] : st.tools.filter((x) => x !== t.name) })} />
                                <span>{t.label}{write && <> <Badge tone="amber">needs the employee's Yes</Badge></>}</span>
                              </label>
                            );
                          })}
                        </div>
                        {st.tools.some((n) => !known(n)) && <p className="mt-1 text-xs text-warn-ink">Not available: {st.tools.filter((n) => !known(n)).join(', ')}. Untick or remove them before saving.</p>}
                      </fieldset>
                    </>
                  )}
                </div>
              </li>
            ))}
          </ol>
          <div className="mt-2 flex flex-wrap gap-2">
            <Button size="sm" disabled={d.steps.length >= maxSteps} onClick={() => put('steps', [...d.steps, lookup(readTools[0]?.name ?? '', {})])}><Plus size={14} />Add a look-up step</Button>
            <Button size="sm" disabled={d.steps.length >= maxSteps || aiCount >= 4} onClick={() => put('steps', [...d.steps, aiStep('')])}><Plus size={14} />Add an AI step</Button>
          </div>
          {last && last.kind !== 'ai' && <p className="mt-2 text-xs text-warn-ink">The last step must be an AI step.</p>}
        </div>
      </div>
    </Modal>
  );
}

/** A test run of the saved version, as the admin. Nothing is changed: a change it would make is only shown. */
function TestPanel({ command, onClose, onFinished }: { command: CommandRow; onClose: () => void; onFinished: () => void }) {
  const [message, setMessage] = useState('');
  const [job, setJob] = useState<JobView | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState<'run' | 'stop' | null>(null);
  const finished = useRef(onFinished);
  finished.current = onFinished;
  const active = job ? JOB_ACTIVE.has(job.status) : false;
  const jobId = job?.id;
  // Checked every 1.5 s until the run ends; stops when the panel closes.
  useEffect(() => {
    if (!jobId || !active) return;
    let gone = false;
    let inFlight = false;
    const t = setInterval(async () => {
      if (document.hidden || inFlight) return;
      inFlight = true;
      try {
        const r = await api.get<{ job: JobView }>(`/ai/jobs/${jobId}`);
        if (gone || !r?.job) return;
        setJob(r.job);
        setError('');
        if (!JOB_ACTIVE.has(r.job.status)) finished.current();
      } catch (e) {
        if (!gone) setError((e as Error).message);
      } finally {
        inFlight = false;
      }
    }, 1500);
    return () => { gone = true; clearInterval(t); };
  }, [jobId, active]);

  const start = async () => {
    setBusy('run');
    setError('');
    try {
      const r = await api.post<{ job: JobView }>(`/ai/commands/${command.id}/test`, message.trim() ? { message: message.trim() } : {});
      setJob(r.job);
      if (r.job && !JOB_ACTIVE.has(r.job.status)) finished.current();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(null);
    }
  };
  const stop = async () => {
    if (!job) return;
    setBusy('stop');
    try {
      const r = await api.post<{ job: JobView }>(`/ai/jobs/${job.id}/cancel`, {});
      if (r?.job) { setJob(r.job); if (!JOB_ACTIVE.has(r.job.status)) finished.current(); }
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(null);
    }
  };
  const total = job ? Math.max(job.step_total, job.steps?.length ?? 0, 1) : 1;
  const doneSteps = job ? (job.status === 'done' ? total : Math.min(total, Math.max(0, job.step_index))) : 0;
  const state = job ? jobTone(job.status) : null;

  return (
    <Modal title={`Test "${command.name}"`} onClose={onClose} wide
      footer={<>
        <Button onClick={onClose}>Close</Button>
        {active
          ? <Button variant="danger" busy={busy === 'stop'} disabled={busy !== null} onClick={() => void stop()}><Square size={12} fill="currentColor" />Stop</Button>
          : <Button variant="primary" busy={busy === 'run'} disabled={busy !== null} onClick={() => void start()}><FlaskConical size={14} />{job ? 'Run the test again' : 'Run test'}</Button>}
      </>}>
      <div className="ai-job space-y-4">
        <p className="rounded-xl bg-surface-2 px-3 py-2 text-xs text-muted">The test runs the saved version, as you. It looks things up for real but changes nothing: a change it would ask for is only shown here. When the test finishes without an error, you can publish this version.</p>
        <Field label="What the employee says (optional)" hint="Extra words after the phrase, e.g. a project or list name.">
          {(fid) => <Textarea id={fid} rows={2} maxLength={500} value={message} disabled={active} onChange={(e) => setMessage(e.target.value)} className="w-full" />}
        </Field>
        {error && <ErrorNote>{error}</ErrorNote>}
        {job && state && (
          <div className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="text-[13px] text-body" role="status" aria-live="polite">{active ? (job.progress || 'Starting…') : state.label}</p>
              <Badge tone={state.tone}>{state.label}</Badge>
            </div>
            {active && <Progress value={doneSteps} max={total} size="sm" label={`Steps done: ${doneSteps} of ${total}`} />}
            {!!job.steps?.length && (
              <ol className="space-y-2">
                {job.steps.map((st) => {
                  const tone = STEP_TONE[st.status] ?? { label: st.status, tone: 'neutral' as PillTone };
                  return (
                    <li key={st.idx} className="ai-job-step rounded-xl border border-line px-3 py-2 text-[13px]">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-medium text-ink">{st.idx + 1}. {st.label || (st.kind === 'ai' ? 'AI step' : 'Look-up')}</span>
                        <Badge tone={tone.tone}>{tone.label}</Badge>
                      </div>
                      {st.summary && <p className="mt-0.5 break-words text-body">{st.summary}</p>}
                      {st.error && <p className="mt-0.5 break-words text-danger-ink">{st.error}</p>}
                      {st.preview && (
                        <div className="mt-1.5 rounded-lg bg-brand-soft px-2.5 py-2 text-[12.5px]">
                          <p className="font-semibold break-words text-ink">Would ask for a Yes: {st.preview.summary}</p>
                          <p className="text-muted">{st.preview.count} {st.preview.count === 1 ? 'record' : 'records'}{st.preview.risk === 'high' ? ' · large change' : ''}{st.preview.needs_reason ? ' · needs a reason' : ''}</p>
                          {!!st.preview.records?.length && (
                            <ul className="mt-1 list-disc pl-5">
                              {st.preview.records.slice(0, 10).map((r, i) => (
                                <li key={i} className="break-words">{r.name}{r.lead_id ? ` #${r.lead_id}` : ''}{r.from || r.to ? ` · ${r.from || '—'} → ${r.to || '—'}` : ''}{r.note ? ` · ${r.note}` : ''}</li>
                              ))}
                            </ul>
                          )}
                          {!!st.preview.warnings?.length && <ul className="mt-1 list-disc pl-5 text-warn-ink">{st.preview.warnings.map((w) => <li key={w}>{w}</li>)}</ul>}
                        </div>
                      )}
                    </li>
                  );
                })}
              </ol>
            )}
            {job.status === 'done' && job.final_text && (
              <div className="rounded-xl border border-ok/40 px-3 py-2">
                <p className="mb-1 text-xs font-bold text-muted">Final answer</p>
                <RichText text={job.final_text} className="text-[14px] leading-relaxed text-ink" />
              </div>
            )}
            {(job.status === 'failed' || job.status === 'cancelled') && <p className="text-[13px] break-words text-danger-ink">{job.error || state.label}</p>}
            {job.cost_usd != null && <p className="num text-xs text-muted">Estimated cost {usd(job.cost_usd)}</p>}
          </div>
        )}
      </div>
    </Modal>
  );
}

/** The latest command runs of everyone, newest first. */
function RecentRuns() {
  const { data, error, reload } = useApi<any>('/ai/jobs/all?limit=50', ['ai']);
  const list: JobView[] = Array.isArray(data) ? data : data?.jobs ?? [];
  return (
    <details className="ai-cmd-runs">
      <summary className="cursor-pointer text-[13px] font-bold text-ink">Recent runs{list.length ? ` (${list.length})` : ''}</summary>
      <div className="mt-2">
        {error ? <ErrorNote onRetry={reload}>{error}</ErrorNote>
          : !data ? <Spinner shape="list" />
          : !list.length ? <p className="text-[13px] text-muted">No runs yet.</p>
          : (
            <ul className="divide-y divide-line text-[13px]">
              {list.map((j) => {
                const st = jobTone(j.status);
                return (
                  <li key={j.id} className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 py-1.5">
                    <span className="min-w-0 break-words">
                      <span className="text-muted">{localTime(j.created_at)} · {j.user_name || 'Someone'} · </span>
                      <span className="font-medium text-ink">{j.title || 'Command'}</span>
                      {Boolean(j.dry_run) && <> <Badge>test</Badge></>}
                    </span>
                    <span className="flex items-center gap-2">
                      <Badge tone={st.tone}>{st.label}</Badge>
                      {j.cost_usd != null && <span className="num text-muted">{usd(j.cost_usd)}</span>}
                    </span>
                  </li>
                );
              })}
            </ul>
          )}
      </div>
    </details>
  );
}
