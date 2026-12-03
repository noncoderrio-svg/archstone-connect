import { BrainCircuit, CircleDollarSign, KeyRound, ListChecks, Mic, PencilLine, ScrollText, ShieldCheck, Volume2, Wrench } from 'lucide-react';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { ROLE_LABELS, type Role } from '../../../shared/domain.ts';
import { LANG_NAMES, VOICE_LANGS, type VoiceLang } from '../../../shared/voiceText.ts';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, CardHeader, Chip, ErrorNote, Field, Input, Notice, PageHeader, Segmented, Spinner, Switch, Textarea, cx, useAction, useConfirm, usePromptText, useRowAction, useToast } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { speak, unlockSpeech, voicesFor } from '../lib/voice.ts';

type Provider = 'auto' | 'claude' | 'gemini';
type Effort = 'low' | 'medium' | 'high';
interface Price { input: number; output: number; cache_read: number; cache_write: number; audio_input?: number }
interface VoiceSettings {
  enabled: boolean; assistant_name: string; welcome_message: string; personality: string; stt_engine: 'gemini' | 'browser';
  languages: VoiceLang[]; default_language: VoiceLang; mode: 'push' | 'continuous'; speak_replies: boolean; rate: number; voice_hint: string;
  speak_names: boolean; silence_seconds: number; max_clip_seconds: number; continuous_idle_seconds: number;
}
interface VoiceState { settings: VoiceSettings; gemini_ready: boolean }
interface Settings {
  provider: Provider; fallback: boolean; claude_model: string; fast_model: string; effort: Effort; instructions: string;
  max_tool_calls: number; max_output_tokens: number; daily_budget_usd: number; monthly_budget_usd: number; user_daily_budget_usd: number;
  retention_days: number; prices: Record<string, Price>; tools: Record<string, { enabled: boolean; roles: Role[] }>;
  // Changes by the AI (Release C). Off until an admin turns them on.
  writes_enabled: boolean; action_expiry_minutes: number; approval_expiry_hours: number; max_writes_per_user_day: number;
  high_risk_records: number; voice_confirm: boolean;
}
interface Tool { name: string; label: string; description: string; kind: string; permission: string | null; feature: string | null; fixed_roles: Role[] | null }
interface State {
  settings: Settings; keys: { claude: boolean; gemini: boolean }; models: { claude: string; gemini: string }; which_ai: Provider;
  order: ('claude' | 'gemini')[]; budget: { today: number; month: number; user_today: number }; roles: Role[]; tools: Tool[];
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
    const voices = await voicesFor(lang);
    const h = hint.trim().toLowerCase();
    const hinted = h ? voices.find((x) => x.name.toLowerCase().includes(h)) : undefined;
    const used = hinted ?? voices[0];
    if (!used) { setResult(`No ${LANG_NAMES[lang]} voice on this device`); return; }
    setResult(`Voice used: ${used.name} (${used.lang})${h && !hinted ? `. No voice on this device matches “${hint.trim()}”.` : ''}`);
    speak(SAMPLES[lang], { lang, rate, voiceHint: hint.trim() || undefined, onError: (e) => setResult(e.message) });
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
          Voice needs a secure (https) connection and a microphone. It is not offered inside the Archstone Android app until the app gets microphone permission (decision D1). There is no wake word: the microphone only starts when someone taps it.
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
            <Segmented<'gemini' | 'browser'> label="Speech to text" value={v.stt_engine} onChange={(x) => put('stt_engine', x)} options={[
              { value: 'gemini', label: 'Gemini on the server' }, { value: 'browser', label: 'Browser speech' },
            ]} />
            <p className="text-xs text-muted">
              {v.stt_engine === 'gemini'
                ? 'Needs a Gemini key. Works on every phone and browser; each clip costs a little (see Usage).'
                : 'Free, but only in Chrome and Edge, and the audio is handled by Google through the browser.'}
            </p>
            {v.stt_engine === 'gemini' && !geminiReady && <Notice>No Gemini key yet. Until one is added, devices that have browser speech use it instead; others get no voice.</Notice>}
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
          <NumberField label="End-of-speech silence (seconds)" hint="0.8 to 5" step={0.1} min={0.8} max={5} value={v.silence_seconds} onChange={(n) => put('silence_seconds', n)} />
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
      <CardHeader icon={<CircleDollarSign size={16} />} title="Usage, last 30 days" hint="Costs are estimates from the prices below, in US dollars." />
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
              {data.by_purpose.map((p: any) => <li key={p.purpose ?? 'x'} className="flex justify-between py-1.5"><span>{PURPOSES[p.purpose] ?? p.purpose ?? 'Other'}</span><span className="num">{p.calls} calls · {usd(p.cost_usd)}</span></li>)}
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
  const { user } = useAuth();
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
          <Field label="Fast model for short look-ups" hint="Optional, e.g. claude-haiku-5-5. Longer or 'why / plan / compare' questions still use the main model.">
            {(id) => <Input id={id} value={s.fast_model} placeholder="off" onChange={(e) => set('fast_model', e.target.value.trim())} />}
          </Field>
          <div className="space-y-1">
            <p className="text-[13px] font-bold text-ink">Thinking effort (Claude)</p>
            <Segmented<Effort> label="Thinking effort" value={s.effort} onChange={(v) => set('effort', v)} options={[
              { value: 'low', label: 'Low' }, { value: 'medium', label: 'Medium' }, { value: 'high', label: 'High' },
            ]} />
            <p className="text-xs text-muted">Higher is slower and costs more.</p>
          </div>
          <div className="flex flex-wrap gap-4">
            <NumberField label="Look-ups per question" value={s.max_tool_calls} min={1} onChange={(n) => set('max_tool_calls', n)} />
            <NumberField label="Longest answer (tokens)" value={s.max_output_tokens} min={512} step={256} onChange={(n) => set('max_output_tokens', n)} />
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
          </div>
          <p className="text-[13px] text-muted">Spent today {usd(data.budget.today)} · this month {usd(data.budget.month)}</p>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader icon={<ScrollText size={16} />} title="Company instructions" hint="Added to every conversation. Example: 'Always suggest a site visit for Hot leads. Our office closes at 7 pm.'" />
        <div className="space-y-3 px-4 pb-4">
          <Textarea aria-label="Company instructions" rows={5} maxLength={4000} value={s.instructions} onChange={(e) => set('instructions', e.target.value)} className="w-full" />
          <NumberField label="Keep chats for (days)" value={s.retention_days} min={1} onChange={(n) => set('retention_days', n)} />
        </div>
      </Card>

      <ChangesCard s={s} set={set} />

      <ToolList title="What the AI may look up" icon={<Wrench size={16} />}
        hint="These tools only read. Each one also follows the person's own CRM permissions and lead visibility; switching a role on here never gives more access than the CRM does."
        tools={data.tools.filter((t) => t.kind !== 'write')} roles={data.roles} toolSwitch={toolSwitch} setTool={setTool} />
      <ToolList title="What the AI may change (each needs the employee's Yes)" icon={<PencilLine size={16} />}
        hint="Off until switched on here, and only while changes by the AI are on above. The AI only prepares a card; nothing changes until the employee presses Yes, and the CRM checks their permissions, team and lead visibility again at that moment."
        tools={data.tools.filter((t) => t.kind === 'write')} roles={data.roles} toolSwitch={toolSwitch} setTool={setTool} write />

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
                  <p className="font-bold text-ink">{t.label} {write ? <Badge tone="amber">changes data · needs Yes</Badge> : <Badge>read only</Badge>}</p>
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
