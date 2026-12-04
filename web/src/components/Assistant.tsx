import { ArrowUp, AudioLines, Check, Copy, History, Languages, LoaderCircle, Mic, MicOff, RotateCcw, Search, ShieldCheck, Sparkles, Square, TriangleAlert, Volume2, VolumeX, X, Zap } from 'lucide-react';
import { useEffect, useId, useMemo, useReducer, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { useLocation } from 'react-router-dom';
import { LANG_NAMES, cardSpoken, confirmPrompt, confirmWord, speakable, type VoiceLang } from '../../../shared/voiceText.ts';
import { ApiError, JOB_ACTIVE, api, type AiCardView, type JobView, type MyCommand } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { appVoiceOk, inAndroidApp } from '../lib/device.ts';
import { VoiceError, listenBrowser, recordClip, setAssistantBusy, speak, stopSpeaking, unlockSpeech, voiceSupport, type Listening } from '../lib/voice.ts';
import { RichText, plainText } from './RichText.tsx';
import { Badge, IconButton, Progress, Skyline, cx } from './ui.tsx';

interface Used { name: string; label: string; ok: boolean }
/** A change the AI prepared, exactly as the server built it. Nothing on it comes from the browser or the model's own words. */
type CardView = AiCardView;
/** `job`: a custom command running on the server; the chat checks it until it ends. */
interface Line { role: 'user' | 'assistant'; text: string; failed?: boolean; note?: boolean; tools?: Used[]; action?: CardView; action_id?: number; job?: JobView }
type Decision = 'confirm' | 'cancel';
interface DecideExtra { via?: 'tap' | 'voice'; reason?: string; typed_count?: number }
interface Decided { action: CardView | null; error: string }
interface Past { id: number; title: string; updated_at: string }

type Engine = 'gemini' | 'browser';
type Mode = 'push' | 'continuous';
type Phase = 'idle' | 'listening' | 'processing' | 'speaking' | 'failed';
interface VoiceConfig {
  enabled: boolean; assistant_name: string; welcome_message: string; personality: string; stt_engine: Engine;
  languages: VoiceLang[]; default_language: VoiceLang; mode: Mode; speak_replies: boolean; rate: number; voice_hint: string;
  speak_names: boolean; silence_seconds: number; max_clip_seconds: number; continuous_idle_seconds: number; gemini_ready: boolean;
}
/** Choices kept on this device only. `null` means "use the admin's default". */
interface Prefs { mode: Mode | null; muted: boolean | null; lang: VoiceLang | null; engine: Engine | null }

const SUGGESTIONS = ['What should I do first today?', 'Show my hot leads with overdue follow-ups', 'How many site visits are booked this week?', 'How do I answer "the price is too high"?'];
const NOT_CAUGHT: Record<VoiceLang, string> = { en: "I didn't catch that.", hi: 'मैं ठीक से सुन नहीं पाया।', mr: 'मला नीट ऐकू आलं नाही.' };

const stored = (key: string) => { try { return localStorage.getItem(key); } catch { return null; } };
const keep = (key: string, value: string) => { try { localStorage.setItem(key, value); } catch { /* Private mode: the choice lasts this visit. */ } };
const readPrefs = (): Prefs => {
  const mode = stored('ai-voice-mode');
  const muted = stored('ai-voice-muted');
  const lang = stored('ai-voice-lang');
  return {
    mode: mode === 'push' || mode === 'continuous' ? mode : null,
    muted: muted === '1' ? true : muted === '0' ? false : null,
    lang: lang === 'en' || lang === 'hi' || lang === 'mr' ? lang : null,
    engine: null,
  };
};
/** A Stop (ours) ends the request; it is not an error to show. */
const isCancel = (e: unknown) => e instanceof ApiError && e.status === 0 && e.message === 'Cancelled.';
/** True when a transcript has real words: not empty, not only noise tags like "[inaudible]" or "(music)", not only dots. */
const heardWords = (t: string) => /[\p{L}\p{N}]/u.test(t.replace(/\[[^\]]*\]|\([^)]*\)/g, ' '));
/** The server's words when a chat is older than the company's chat time limit (Release E). */
const CHAT_TIME_LIMIT = 'This chat has reached its time limit. Start a new chat.';
const timedOut = (e: unknown) => e instanceof ApiError && e.status === 409 && e.message === CHAT_TIME_LIMIT;
const plainError = (e: unknown) => (e instanceof TypeError ? 'Could not reach the server. Check your connection and try again.' : (e as Error)?.message || 'Something went wrong. Please try again.');

// ---------- Cards: changes the AI prepared, waiting for the employee's Yes ----------
/** The server's fixed answer for a turn that made a card; a past chat puts each card back under it. */
const PREPARED = "I've prepared this.";
/** Cards that still take an answer. */
const OPEN_CARD = new Set(['pending', 'awaiting_approval']);
type Tone = 'neutral' | 'brand' | 'green' | 'amber' | 'red' | 'info';
/** How each state looks, and what it says when the server gave no outcome text. */
const CARD_STATE: Record<string, { label: string; tone: Tone; text: string }> = {
  pending: { label: 'Waiting for your answer', tone: 'brand', text: '' },
  awaiting_approval: { label: 'Waiting for admin approval', tone: 'amber', text: 'Sent to an admin. Nothing changes until an admin approves it.' },
  running: { label: 'Working', tone: 'info', text: 'Doing it now…' },
  done: { label: 'Done', tone: 'green', text: 'Done.' },
  failed: { label: 'Failed', tone: 'red', text: 'The CRM could not do this. Nothing was changed.' },
  cancelled: { label: 'Cancelled', tone: 'neutral', text: 'Cancelled. Nothing was changed.' },
  expired: { label: 'Expired', tone: 'neutral', text: 'This card has expired. Nothing was changed. Ask again.' },
  stale: { label: 'Out of date', tone: 'amber', text: 'The records changed after this card was made. Nothing was changed. Ask again if you still want this.' },
  superseded: { label: 'Replaced', tone: 'neutral', text: 'A newer card replaced this one. Nothing was changed.' },
  rejected: { label: 'Not approved', tone: 'red', text: 'An admin did not approve this. Nothing was changed.' },
};
const cardState = (status: string) => CARD_STATE[status] ?? { label: status, tone: 'neutral' as Tone, text: '' };
/** What the card says happened: the server's outcome, else the plain meaning of its state. */
const cardResult = (a: CardView) => a.outcome || cardState(a.status).text;
const NOUNS: Record<string, [string, string]> = {
  assign_leads: ['lead', 'leads'], distribute_unassigned: ['lead', 'leads'], update_lead_stage: ['lead', 'leads'], update_lead_temperature: ['lead', 'leads'],
  create_followup: ['lead', 'leads'], distribute_call_list_batch: ['number to call', 'numbers to call'], message_staff: ['person', 'people'],
  send_report: ['person', 'people'],
};
const countWords = (a: CardView) => {
  const [one, many] = NOUNS[a.tool] ?? ['record', 'records'];
  return `${a.count} ${a.count === 1 ? one : many}`;
};
/** Server times are UTC 'YYYY-MM-DD HH:MM:SS'; anything else is left to the browser. */
const utcMs = (t: string) => Date.parse(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}(:\d{2})?$/.test(t) ? `${t.replace(' ', 'T')}Z` : t);
/** Local clock time of a server UTC time, for screen readers and lists. */
const expiresAt = (t: string) => {
  const ms = utcMs(t);
  return Number.isFinite(ms) ? new Date(ms).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : t;
};
const timeLeft = (ms: number) => {
  if (ms <= 0) return 'Expires now';
  const s = Math.ceil(ms / 1000);
  if (s < 90) return `Expires in ${s} s`;
  const m = Math.round(s / 60);
  if (m < 90) return `Expires in ${m} min`;
  return `Expires in ${Math.round(m / 60)} h`;
};
/**
 * A past chat: each card goes back under the answer that proposed it. Answers saved with the card's id get exactly that
 * card (under the newest answer when the same card was offered twice); older answers without an id fall back to the
 * order of the server's fixed "I've prepared this." line. The outcome line the server added after a decision is not
 * repeated, because the card already shows it.
 */
function withCards(lines: Line[], actions: CardView[]): Line[] {
  const cards = [...actions].sort((a, b) => a.id - b.id);
  const byId = new Map(cards.map((a) => [a.id, a]));
  const outcomes = new Set(cards.map((a) => a.outcome).filter(Boolean));
  const lastLineFor = new Map<number, number>();
  lines.forEach((l, i) => { if (l.role === 'assistant' && l.action_id !== undefined && byId.has(l.action_id)) lastLineFor.set(l.action_id, i); });
  const used = new Set(lastLineFor.keys());
  const rest = cards.filter((a) => !used.has(a.id));
  const out: Line[] = [];
  let k = 0;
  lines.forEach((line, i) => {
    const { action_id: actionId, ...l } = line;
    if (l.role === 'assistant' && outcomes.has(l.text)) return;
    if (actionId !== undefined && byId.has(actionId)) {
      out.push(lastLineFor.get(actionId) === i ? { ...l, action: byId.get(actionId) } : l);
    } else if (actionId === undefined && l.role === 'assistant' && k < rest.length && l.text.startsWith(PREPARED)) out.push({ ...l, action: rest[k++] });
    else out.push(l);
  });
  for (; k < rest.length; k++) out.push({ role: 'assistant', text: '', action: rest[k] });
  return out;
}
/** Said when a card has to be answered by tap: high risk, a reason or a typed count is needed, or voice answers are off. */
const ON_SCREEN: Record<VoiceLang, string> = {
  en: 'Please check and confirm this one on screen.',
  hi: 'कृपया इसे स्क्रीन पर देखकर पुष्टि करें।',
  mr: 'कृपया हे स्क्रीनवर पाहून खात्री करा.',
};
const SAY_YES_NO: Record<VoiceLang, string> = {
  en: 'Please say yes or no, or tap the card.',
  hi: 'कृपया हाँ या नहीं बोलें, या कार्ड पर टैप करें।',
  mr: 'कृपया हो किंवा नाही म्हणा, किंवा कार्डवर टॅप करा.',
};
const TAP_CARD: Record<VoiceLang, string> = {
  en: 'Tap Yes or No on the card.',
  hi: 'कार्ड पर Yes या No टैप करें।',
  mr: 'कार्डवर Yes किंवा No टॅप करा.',
};

/** A clock that ticks once a second while `on`, for the expiry countdown. */
function useNow(on: boolean) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!on) return;
    setNow(Date.now());
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, [on]);
  return now;
}

/**
 * The card for one prepared change. Yes is never focused for the person and is a plain button: Enter in the message box
 * cannot reach it. The card shows only what the server sent, and every answer goes back to the server for the real result.
 */
function ActionCard({ card, onDecide, onRefresh }: {
  card: CardView;
  onDecide: (card: CardView, kind: Decision, extra?: DecideExtra) => Promise<Decided>;
  onRefresh: (card: CardView) => Promise<CardView | null>;
}) {
  const uid = useId();
  const [reason, setReason] = useState('');
  const [typed, setTyped] = useState('');
  const [busy, setBusy] = useState<Decision | 'check' | null>(null);
  const [error, setError] = useState('');
  const open = OPEN_CARD.has(card.status);
  const pending = card.status === 'pending';
  const high = card.risk === 'high';
  const now = useNow(open);
  const left = utcMs(card.expires_at) - now;
  const timedOut = open && Number.isFinite(left) && left <= 0;
  // When the clock says it has run out, ask the server once: it decides (this device's clock may be off).
  const asked = useRef('');
  useEffect(() => {
    if (!timedOut || asked.current === card.expires_at) return;
    asked.current = card.expires_at;
    void onRefresh(card);
  }, [timedOut, card, onRefresh]);

  const go = async (kind: Decision) => {
    if (busy) return;
    const extra: DecideExtra = { via: 'tap' };
    if (kind === 'confirm' && pending) {
      if (card.needs_reason) {
        if (reason.trim().length < 5) { setError('Type a reason of at least 5 characters.'); return; }
        extra.reason = reason.trim();
      }
      if (high) {
        if (!/^\d+$/.test(typed.trim())) { setError('Type the number of records to confirm.'); return; }
        extra.typed_count = Number(typed.trim());
      }
    }
    setBusy(kind);
    setError('');
    const r = await onDecide(card, kind, extra);
    setBusy(null);
    setError(r.error);
  };
  const check = async () => {
    setBusy('check');
    const r = await onRefresh(card);
    setBusy(null);
    setError(r ? '' : 'Could not reach the server to check this card. Try again in a moment.');
  };

  const state = cardState(card.status);
  const shown = card.records.slice(0, 10);
  const more = Math.max(0, card.records.length - shown.length);
  const border = state.tone === 'green' ? 'border-ok/40' : state.tone === 'red' ? 'border-danger/40' : state.tone === 'amber' ? 'border-warn/40' : open ? 'border-brand/40' : 'border-line';
  return (
    <div role="group" aria-label={`Change prepared by the assistant: ${card.label || card.summary}`} className={cx('ai-card mt-2 rounded-2xl border bg-surface p-3 shadow-sm', border)}>
      <div className="flex flex-wrap items-center justify-between gap-x-2 gap-y-1">
        <p className="flex items-center gap-1.5 text-[12.5px] font-bold text-muted"><ShieldCheck size={14} aria-hidden />{card.label || 'Change'}</p>
        <Badge tone={state.tone}>{state.label}</Badge>
      </div>
      <p className="mt-1.5 text-[15px] font-semibold break-words text-ink">{card.summary}</p>
      {card.question && <p className="mt-1 text-[12.5px] break-words text-muted">You asked: “{card.question}”</p>}

      <p className="num mt-2.5 text-[12.5px] font-bold text-ink">{countWords(card)}</p>
      {!!shown.length && (
        <ul className="mt-1 divide-y divide-line/70 rounded-xl border border-line/70 px-2.5 text-[13px]">
          {shown.map((r, i) => (
            <li key={`${r.lead_id ?? ''}-${r.user_id ?? ''}-${i}`} className="py-1.5 break-words">
              <span className="font-medium text-ink">{r.name}</span>
              {r.lead_id ? <span className="num text-muted"> #{r.lead_id}</span> : null}
              {(r.from || r.to) && <span className="text-body"> · {r.from || '—'} → {r.to || '—'}</span>}
              {r.note && <span className="block text-[12.5px] text-muted">{r.note}</span>}
            </li>
          ))}
        </ul>
      )}
      {more > 0 && <p className="num mt-1 text-[12.5px] text-muted">and {more} more</p>}

      {!!card.warnings?.length && open && (
        <ul className="mt-2 space-y-1">
          {card.warnings.map((w) => <li key={w} className="flex items-start gap-1.5 text-[12.5px] text-warn-ink"><TriangleAlert size={13} className="mt-0.5 shrink-0" aria-hidden />{w}</li>)}
        </ul>
      )}

      {open && Number.isFinite(left) && (
        // The ticking countdown is kept out of the chat's live region (it would be read out every second); screen
        // readers get the fixed expiry time instead.
        <p className="num mt-2 text-[12px] text-muted" aria-live="off">
          <span aria-hidden>{timedOut ? 'Expires now' : timeLeft(left)}</span>
          <span className="sr-only">{timedOut ? 'Expired' : `Expires at ${expiresAt(card.expires_at)}`}</span>
        </p>
      )}
      {card.status === 'awaiting_approval' && <p className="mt-1.5 text-[13px] text-body">{cardResult(card)}</p>}

      {pending && card.needs_reason && (
        <div className="mt-2.5">
          <label htmlFor={`${uid}-reason`} className="text-[12.5px] font-bold text-ink">Why move protected leads? (your own words, at least 5 characters)</label>
          <textarea id={`${uid}-reason`} rows={2} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)}
            className="mt-1 w-full resize-none rounded-xl border border-line bg-surface px-3 py-2 text-[14px] text-ink focus:border-brand/60 focus:outline-none" />
        </div>
      )}
      {pending && high && (
        <div className="mt-2.5">
          <label htmlFor={`${uid}-count`} className="text-[12.5px] font-bold text-ink">This is a large change. Type the number ({card.count}) to confirm</label>
          <input id={`${uid}-count`} type="text" inputMode="numeric" autoComplete="off" maxLength={4} value={typed} onChange={(e) => setTyped(e.target.value.replace(/\D/g, ''))}
            className="num mt-1 h-10 w-28 rounded-xl border border-line bg-surface px-3 text-[14px] text-ink focus:border-brand/60 focus:outline-none" />
        </div>
      )}
      {pending && card.needs_approval && <p className="mt-2 text-[12.5px] text-body">An admin must approve this before anything changes. Yes sends it to them.</p>}

      {open && (
        <div className="mt-3 grid grid-cols-2 gap-2">
          {pending && (
            <button type="button" onClick={() => void go('confirm')} disabled={!!busy}
              className="press inline-flex min-h-11 items-center justify-center gap-1.5 rounded-xl bg-brand px-3 text-[14px] font-semibold text-white hover:bg-brand-strong disabled:opacity-50 dark:text-slate-950">
              {busy === 'confirm' && <LoaderCircle size={15} className="animate-spin" aria-hidden />}{card.needs_approval ? 'Send for admin approval' : 'Yes, do it'}
            </button>
          )}
          <button type="button" onClick={() => void go('cancel')} disabled={!!busy}
            className={cx('press inline-flex min-h-11 items-center justify-center gap-1.5 rounded-xl border border-line bg-surface px-3 text-[14px] font-semibold text-ink hover:bg-surface-2 disabled:opacity-50', !pending && 'col-span-2')}>
            {busy === 'cancel' && <LoaderCircle size={15} className="animate-spin" aria-hidden />}No, cancel
          </button>
        </div>
      )}
      {card.status === 'running' && (
        <p className="mt-2 flex items-center gap-1.5 text-[13px] text-body" role="status"><LoaderCircle size={14} className="animate-spin" aria-hidden />{cardResult(card)}</p>
      )}
      {!open && card.status !== 'running' && (
        <p className={cx('mt-2 text-[13.5px] break-words', state.tone === 'green' ? 'text-ok-ink' : state.tone === 'red' ? 'text-danger-ink' : 'text-body')}>{cardResult(card)}</p>
      )}
      {error && (open || card.status === 'running') && (
        <div className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] text-danger-ink" role="alert">
          <span className="break-words">{error}</span>
          <button type="button" onClick={() => void check()} disabled={!!busy} className="rounded-md px-1 text-[12.5px] font-semibold text-brand-ink underline disabled:opacity-50">
            {busy === 'check' ? 'Checking…' : 'Check again'}
          </button>
        </div>
      )}
    </div>
  );
}

// ---------- Custom commands: a run of several steps on the server ----------
const JOB_STATE: Record<string, { label: string; tone: Tone }> = {
  queued: { label: 'Starting', tone: 'info' },
  running: { label: 'Working', tone: 'info' },
  awaiting_confirm: { label: 'Waiting for your answer', tone: 'brand' },
  done: { label: 'Done', tone: 'green' },
  failed: { label: 'Failed', tone: 'red' },
  cancelled: { label: 'Stopped', tone: 'neutral' },
};
const jobState = (status: string) => JOB_STATE[status] ?? { label: status, tone: 'neutral' as Tone };
const STEP_MARK: Record<string, string> = { done: 'Done', failed: 'Failed', skipped: 'Skipped', running: 'Working' };
/** What a finished run says: the server's own words, else the plain meaning of its state. */
const jobResult = (j: JobView) => {
  if (j.status === 'done') return j.final_text || 'Done.';
  if (j.status === 'failed') return j.error || 'This command could not finish.';
  if (j.status === 'cancelled') return j.error || 'Stopped. Nothing more was done.';
  return '';
};

/**
 * A custom command running in the chat: which step it is on, a Stop button, the change card when it needs a Yes (the same
 * card and answers as any other change), and the final answer. Everything shown comes from the server.
 */
function JobBlock({ job, onStop, onDecide, onRefresh, onCheck }: {
  job: JobView;
  onStop: (job: JobView) => Promise<string>;
  onDecide: (card: CardView, kind: Decision, extra?: DecideExtra) => Promise<Decided>;
  onRefresh: (card: CardView) => Promise<CardView | null>;
  onCheck: (job: JobView) => Promise<JobView | null>;
}) {
  const [busy, setBusy] = useState<'stop' | 'check' | null>(null);
  const [error, setError] = useState('');
  const active = JOB_ACTIVE.has(job.status);
  const state = jobState(job.status);
  const total = Math.max(job.step_total, job.steps?.length ?? 0, 1);
  const doneSteps = job.status === 'done' ? total : Math.min(total, Math.max(0, job.step_index));
  const stop = async () => {
    if (busy) return;
    setBusy('stop');
    setError(await onStop(job));
    setBusy(null);
  };
  const check = async () => {
    setBusy('check');
    const r = await onCheck(job);
    setBusy(null);
    setError(r ? '' : 'Could not reach the server to check this command. Try again in a moment.');
  };
  const result = jobResult(job);
  const border = state.tone === 'green' ? 'border-ok/40' : state.tone === 'red' ? 'border-danger/40' : active ? 'border-brand/40' : 'border-line';
  return (
    <div role="group" aria-label={`Command: ${job.title}`} className={cx('ai-job mt-2 rounded-2xl border bg-surface p-3 shadow-sm', border)}>
      <div className="flex flex-wrap items-center justify-between gap-x-2 gap-y-1">
        <p className="flex min-w-0 items-center gap-1.5 text-[12.5px] font-bold text-muted"><Zap size={14} aria-hidden /><span className="truncate">{job.title || 'Command'}</span></p>
        <Badge tone={state.tone}>{state.label}</Badge>
      </div>
      {active && (
        <div className="mt-2">
          <p className="flex items-center gap-1.5 text-[13px] text-body" role="status" aria-live="polite">
            {job.status !== 'awaiting_confirm' && <LoaderCircle size={14} className="shrink-0 animate-spin" aria-hidden />}
            <span className="break-words">{job.status === 'awaiting_confirm' ? 'Waiting for your answer on the card below.' : job.progress || 'Starting…'}</span>
          </p>
          <div className="mt-1.5"><Progress value={doneSteps} max={total} size="sm" label={`Steps done: ${doneSteps} of ${total}`} /></div>
        </div>
      )}
      {!!job.steps?.length && (
        <details className="ai-job-steps mt-2">
          <summary className="cursor-pointer text-[12.5px] font-semibold text-muted">Steps ({job.steps.length})</summary>
          <ol className="mt-1 space-y-1 text-[12.5px]">
            {job.steps.map((st) => (
              <li key={st.idx} className="break-words">
                <span className="font-medium text-ink">{st.idx + 1}. {st.label || (st.kind === 'ai' ? 'AI step' : 'Look-up')}</span>
                <span className="text-muted"> · {STEP_MARK[st.status] ?? st.status}{st.summary && st.summary !== (STEP_MARK[st.status] ?? st.status) ? `: ${st.summary}` : ''}</span>
                {st.error && <span className="block text-danger-ink">{st.error}</span>}
              </li>
            ))}
          </ol>
        </details>
      )}
      {job.action && <ActionCard card={job.action} onDecide={onDecide} onRefresh={onRefresh} />}
      {/* The card already shows the CRM's outcome: the same words are not repeated under it. */}
      {!active && result && result.trim() !== (job.action?.outcome ?? '').trim() && (
        job.status === 'done'
          ? <RichText text={result} className="mt-2 text-[15px] leading-relaxed text-ink" />
          : <p className={cx('mt-2 text-[13.5px] break-words', job.status === 'failed' ? 'text-danger-ink' : 'text-body')}>{result}</p>
      )}
      {!active && job.status === 'done' && !!job.final_text && <div className="-ml-2 mt-1"><CopyButton text={job.final_text} /></div>}
      {active && (
        <div className="mt-2.5 flex flex-wrap items-center gap-2">
          <button type="button" onClick={() => void stop()} disabled={!!busy}
            className="press inline-flex min-h-11 items-center justify-center gap-1.5 rounded-xl border border-line bg-surface px-3.5 text-[14px] font-semibold text-ink hover:bg-surface-2 disabled:opacity-50">
            {busy === 'stop' ? <LoaderCircle size={15} className="animate-spin" aria-hidden /> : <Square size={12} fill="currentColor" aria-hidden />}Stop
          </button>
        </div>
      )}
      {error && (
        <div className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] text-danger-ink" role="alert">
          <span className="break-words">{error}</span>
          <button type="button" onClick={() => void check()} disabled={!!busy} className="rounded-md px-1 text-[12.5px] font-semibold text-brand-ink underline disabled:opacity-50">
            {busy === 'check' ? 'Checking…' : 'Check again'}
          </button>
        </div>
      )}
    </div>
  );
}

/**
 * Opens the assistant from anywhere: with a question ready (a string), or straight into listening ({ voice: true }).
 * Call the voice form inside a tap, so the device allows speech.
 */
export const openAssistant = (prompt?: string | { voice: true }) => window.dispatchEvent(new CustomEvent('assistant-open', { detail: prompt }));

function CopyButton({ text }: { text: string }) {
  const [done, setDone] = useState(false);
  const copy = async () => {
    try { await navigator.clipboard.writeText(plainText(text)); setDone(true); setTimeout(() => setDone(false), 1500); } catch { /* the browser refused; nothing to do */ }
  };
  return (
    <button type="button" onClick={() => void copy()} aria-label={done ? 'Copied' : 'Copy answer'} title={done ? 'Copied' : 'Copy'}
      className="inline-flex h-8 items-center gap-1 rounded-lg px-2 text-xs text-muted hover:bg-surface-2 hover:text-ink">
      {done ? <Check size={14} /> : <Copy size={14} />}{done ? 'Copied' : 'Copy'}
    </button>
  );
}

export function Assistant() {
  const { can, aiEnabled, user } = useAuth();
  const location = useLocation();
  const [open, setOpen] = useState(false);
  const [lines, setLines] = useState<Line[]>([]);
  const [text, setText] = useState('');
  const [busy, setBusy] = useState(false);
  // The conversation lives on the server; the browser only keeps its number.
  const [conversationId, setConversationId] = useState<number | null>(null);
  const [past, setPast] = useState<Past[] | null>(null);
  // Custom commands this person may run, offered as buttons.
  const [commands, setCommands] = useState<MyCommand[]>([]);
  // Bumped whenever the chat on screen changes, so a late answer never lands in another chat.
  const chat = useRef(0);
  const end = useRef<HTMLDivElement>(null);
  const box = useRef<HTMLTextAreaElement>(null);
  const leadId = Number(location.pathname.match(/^\/(?:leads|inbox)\/(\d+)/)?.[1]) || null;

  // Voice turns run across several awaits, so they read the latest values from refs, not from a stale render.
  const conv = useRef<number | null>(null);
  const lead = useRef(leadId);
  lead.current = leadId;
  const linesNow = useRef(lines);
  linesNow.current = lines;
  const asking = useRef(false);
  const request = useRef<AbortController | null>(null); // The question or clip in flight; Stop aborts it.

  const support = useMemo(() => voiceSupport(), []);
  const cfg = useRef<VoiceConfig | null>(null);
  const prefs = useRef<Prefs | null>(null);
  if (!prefs.current) prefs.current = readPrefs();
  const [, rerender] = useReducer((n: number) => n + 1, 0);
  const [session, setSession] = useState(false);
  const [phase, setPhase] = useState<Phase>('idle');
  const phaseNow = useRef(phase);
  phaseNow.current = phase;
  // While the microphone is open (or the spoken question is being worked on), spoken alerts stay quiet.
  useEffect(() => {
    setAssistantBusy(phase === 'listening' || phase === 'processing');
    return () => setAssistantBusy(false);
  }, [phase]);
  const [status, setStatus] = useState('');
  const [notice, setNotice] = useState('');
  const inSession = useRef(false);
  const sid = useRef(0); // Bumped when a voice session starts or ends; work from an older session stops quietly.
  const listening = useRef<Listening<unknown> | null>(null);
  const speechGen = useRef(0);
  const stopSpeech = useRef<(() => void) | null>(null);
  const idleSince = useRef(0);
  const noVoiceShown = useRef(false);
  const forVoice = useRef(false);
  const orb = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLElement>(null);
  const micBtn = useRef<HTMLButtonElement>(null);
  const startRef = useRef<() => void>(() => undefined);
  // The card a spoken yes or no would answer: bound to that card's id and key, never "the latest card".
  const awaiting = useRef<{ id: number; key: string; tries: number } | null>(null);
  // A command started by voice: its final answer is read out if the voice session is still on. Card ids already read out are kept.
  const voiceJob = useRef<{ id: number; s: number; spoken: Set<number> } | null>(null);

  const setConv = (id: number | null) => { conv.current = id; setConversationId(id); };

  const usable = (c: VoiceConfig, e: Engine) => (e === 'gemini' ? c.gemini_ready && support.recorder : support.browserStt);
  /** The voice choices in force now: this device's choices over the admin's defaults. */
  const voiceNow = () => {
    const c = cfg.current;
    const p = prefs.current!;
    // In the Android app the mic opens only on a tap (push to talk), never again on its own.
    const inApp = inAndroidApp();
    const mode: Mode = inApp ? 'push' : p.mode ?? c?.mode ?? 'push';
    const muted = p.muted ?? (c ? !c.speak_replies : false);
    const lang: VoiceLang = c ? (p.lang && c.languages.includes(p.lang) ? p.lang : c.default_language) : 'en';
    let engine: Engine | null = null;
    if (c) {
      const first = p.engine ?? c.stt_engine;
      const other: Engine = first === 'gemini' ? 'browser' : 'gemini';
      engine = usable(c, first) ? first : usable(c, other) ? other : null;
      // The app's WebView has no browser speech recognition: the server always turns speech into text there.
      if (inApp) engine = usable(c, 'gemini') ? 'gemini' : null;
    }
    return { c, mode, muted, lang, engine, inApp, on: Boolean(c?.enabled && engine && appVoiceOk() && aiEnabled) };
  };
  const setPref = (patch: Partial<Prefs>) => {
    Object.assign(prefs.current!, patch);
    if (patch.mode) keep('ai-voice-mode', patch.mode);
    if (patch.muted !== undefined && patch.muted !== null) keep('ai-voice-muted', patch.muted ? '1' : '0');
    if (patch.lang) keep('ai-voice-lang', patch.lang);
    rerender();
  };
  const loadVoice = async () => {
    try { cfg.current = await api.get<VoiceConfig>('/ai/voice/config'); } catch { /* Keep what we had; voice stays hidden if nothing loaded. */ }
    rerender();
    return cfg.current;
  };
  const setLevel = (level: number) => orb.current?.style.setProperty('--lvl', level.toFixed(3));

  const endVoice = () => {
    sid.current++;
    speechGen.current++;
    inSession.current = false;
    awaiting.current = null; // Stop, Esc, a hidden tab or a closed panel never answers a card.
    voiceJob.current = null; // A running command carries on and stays on screen; it is just not read out.
    listening.current?.cancel();
    listening.current = null;
    stopSpeech.current?.();
    stopSpeech.current = null;
    stopSpeaking();
    request.current?.abort();
    setSession(false);
    setPhase('idle');
    setStatus('');
  };
  const endRef = useRef(endVoice);
  endRef.current = endVoice;
  const closePanel = () => { if (inSession.current) endVoice(); setOpen(false); };
  const closeRef = useRef(closePanel);
  closeRef.current = closePanel;

  useEffect(() => {
    const onOpen = (e: Event) => {
      const detail = (e as CustomEvent).detail;
      if (detail && typeof detail === 'object' && detail.voice) { startRef.current(); return; }
      setOpen(true);
      if (typeof detail === 'string' && detail) setText(detail);
    };
    window.addEventListener('assistant-open', onOpen);
    return () => window.removeEventListener('assistant-open', onOpen);
  }, []);
  // Voice settings decide whether the mic buttons show; refreshed each time the panel opens.
  useEffect(() => {
    if (!can('ai.use') || !appVoiceOk() || !(support.recorder || support.browserStt)) return;
    void loadVoice();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);
  // The custom commands on offer, refreshed each time the panel opens.
  useEffect(() => {
    if (!open || !can('ai.use')) return;
    let gone = false;
    api.get<{ commands: MyCommand[] }>('/ai/commands/mine')
      .then((r) => { if (!gone) setCommands(Array.isArray(r?.commands) ? r.commands : []); })
      .catch(() => { if (!gone) setCommands([]); });
    return () => { gone = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);
  // Braces matter: newer browsers return a Promise from scrollIntoView, and React treats a returned value as a clean-up.
  useEffect(() => { end.current?.scrollIntoView({ block: 'end' }); }, [lines, busy]);
  // The message box grows with the text, up to a few lines, like chat apps.
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${Math.min(el.scrollHeight, 140)}px`;
  }, [text, open, session]);
  useEffect(() => {
    // Opening for voice does not focus the box, so a phone keyboard does not cover the orb.
    if (open && !forVoice.current) box.current?.focus({ preventScroll: true });
    forVoice.current = false;
  }, [open]);
  // Keyboard focus follows the voice session: the orb when it starts; the composer when it ends (the mic on touch screens, so no keyboard pops up).
  const hadSession = useRef(false);
  useEffect(() => {
    if (session) orb.current?.focus({ preventScroll: true });
    else if (hadSession.current && open) {
      const mic = micBtn.current;
      if (mic && !mic.disabled && !window.matchMedia('(pointer: fine)').matches) mic.focus({ preventScroll: true });
      else box.current?.focus({ preventScroll: true });
    }
    hadSession.current = session;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session]);
  // Esc stops voice if it is on, otherwise closes the panel. Only when pressed inside the panel, so an Esc meant for a dialog or menu leaves it alone.
  useEffect(() => {
    if (!open) return;
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return;
      const t = e.target as Node;
      // Focus on the page itself (a click on plain text) counts as here, unless a dialog is open.
      if (!panel.current?.contains(t) && !(t === document.body && !document.querySelector('[aria-modal="true"]'))) return;
      if (inSession.current) endRef.current(); else closeRef.current();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open]);
  // No listening in the background: leaving the tab or the page ends voice.
  useEffect(() => {
    const onHide = () => { if (document.hidden && inSession.current) endRef.current(); };
    document.addEventListener('visibilitychange', onHide);
    return () => { document.removeEventListener('visibilitychange', onHide); if (inSession.current) endRef.current(); };
  }, []);
  // Cards waiting for an admin, or still being done, are checked now and then while the panel is open, so the real result shows up.
  const refreshRef = useRef<(card: CardView) => Promise<CardView | null>>(async () => null);
  useEffect(() => {
    if (!open) return;
    const t = setInterval(() => {
      if (document.hidden) return;
      for (const l of linesNow.current) if (l.action && (l.action.status === 'awaiting_approval' || l.action.status === 'running')) void refreshRef.current(l.action);
    }, 30000);
    return () => clearInterval(t);
  }, [open]);
  // A running command is checked every 1.5 s while the panel is open (not while the tab is hidden), until it ends.
  const jobRef = useRef<(job: JobView) => Promise<JobView | null>>(async () => null);
  const checking = useRef(new Set<number>());
  useEffect(() => {
    if (!open) return;
    const t = setInterval(() => {
      if (document.hidden) return;
      for (const l of linesNow.current) {
        const j = l.job;
        if (!j || !JOB_ACTIVE.has(j.status) || checking.current.has(j.id)) continue;
        checking.current.add(j.id);
        void jobRef.current(j).finally(() => checking.current.delete(j.id));
      }
    }, 1500);
    return () => clearInterval(t);
  }, [open]);

  if (!can('ai.use')) return null;

  const ask = async (question: string, voice?: { lang: VoiceLang }): Promise<{ text: string; failed: boolean; action?: CardView; job?: JobView } | null> => {
    const q = question.trim();
    if (!q || asking.current) return null;
    setLines((l) => [...l, { role: 'user', text: q }]);
    if (!voice) setText('');
    setPast(null);
    asking.current = true;
    setBusy(true);
    const mine = chat.current;
    const ctl = new AbortController();
    request.current = ctl;
    const id = conv.current;
    const leadNow = lead.current;
    try {
      const r = await api.post('/ai/converse', {
        message: q, ...(leadNow ? { lead_id: leadNow } : {}), ...(id ? { conversation_id: id } : {}), ...(voice ? { voice: true, lang: voice.lang } : {}),
      }, ctl.signal);
      if (mine !== chat.current) return null;
      setConv(r.conversation_id);
      const action: CardView | undefined = r.action ?? undefined;
      // The words matched a custom command: the server started it, and the chat follows it.
      const job: JobView | undefined = r.job ?? undefined;
      // The same open card offered again moves under this answer, so one card is never drawn twice.
      setLines((l) => [
        ...l.map((x) => (action && x.action?.id === action.id ? (({ action: _old, ...rest }) => rest)(x) : x)),
        { role: 'assistant', text: r.text, tools: r.tools, ...(action ? { action } : {}), ...(job ? { job } : {}) },
      ]);
      return { text: r.text, failed: false, action, job };
    } catch (err) {
      if (mine !== chat.current) return null;
      if (isCancel(err)) {
        setLines((l) => [...l, { role: 'assistant', text: 'Stopped. This question was not answered.', note: true }]);
        return null;
      }
      // The chat was cleared on the server (kept for a set number of days): the next question starts a new one.
      const gone = err instanceof ApiError && err.status === 404 && id !== null && !leadNow;
      if (gone || timedOut(err)) setConv(null); // A chat past its time limit: the next question starts a new chat.
      const message = gone ? 'That earlier chat is no longer kept. Ask again and I will start a new chat.' : plainError(err);
      setLines((l) => [...l, { role: 'assistant', text: message, failed: true }]);
      return { text: message, failed: true };
    } finally {
      if (request.current === ctl) request.current = null;
      if (mine === chat.current) { asking.current = false; setBusy(false); }
    }
  };
  const stopAsk = () => request.current?.abort();
  /** Runs a custom command from its button, in this chat. The server checks everything again before each step. */
  const runCommand = async (cmd: MyCommand) => {
    if (asking.current) return;
    setLines((l) => [...l, { role: 'user', text: cmd.name }]);
    setPast(null);
    asking.current = true;
    setBusy(true);
    const mine = chat.current;
    const id = conv.current;
    try {
      const r = await api.post<{ job: JobView }>('/ai/jobs', { command_id: cmd.id, ...(id ? { conversation_id: id } : {}) });
      if (mine !== chat.current) return;
      if (r.job?.conversation_id) setConv(r.job.conversation_id);
      setLines((l) => [...l, { role: 'assistant', text: '', job: r.job }]);
    } catch (err) {
      if (mine !== chat.current) return;
      const gone = err instanceof ApiError && err.status === 404 && id !== null;
      if (gone || timedOut(err)) setConv(null);
      const message = gone ? 'That earlier chat is no longer kept. Tap the command again to start it in a new chat.' : plainError(err);
      setLines((l) => [...l, { role: 'assistant', text: message, failed: true }]);
    } finally {
      if (mine === chat.current) { asking.current = false; setBusy(false); }
    }
  };
  const leaveChat = () => {
    chat.current++;
    request.current?.abort();
    if (inSession.current) endVoice();
    asking.current = false;
    setBusy(false);
  };
  const newChat = () => { leaveChat(); setLines([]); setConv(null); setPast(null); };
  const showPast = async () => {
    if (past) { setPast(null); return; }
    try { setPast((await api.get('/ai/conversations')).conversations); } catch { setPast([]); }
  };
  const openPast = async (id: number) => {
    leaveChat();
    const mine = chat.current;
    try {
      const c = await api.get(`/ai/conversations/${id}`);
      if (mine !== chat.current) return;
      setLines(withCards(c.lines.map((l: { role: 'user' | 'assistant'; text: string; action_id?: number }) => ({
        role: l.role, text: l.text, ...(typeof l.action_id === 'number' ? { action_id: l.action_id } : {}),
      })), Array.isArray(c.actions) ? c.actions : []));
      setConv(c.id);
    } catch (err) {
      setLines([{ role: 'assistant', text: (err as Error).message, failed: true }]);
    }
    setPast(null);
  };
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    // Enter sends; Shift+Enter starts a new line. Phones keep Enter for new lines and use the send button.
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && window.matchMedia('(pointer: fine)').matches) {
      e.preventDefault();
      void ask(text);
    }
  };

  // ---------- Cards ----------
  /** Puts the server's latest view of a card on screen. A view without a key keeps the one we were given. */
  const putAction = (a: CardView) => setLines((ls) => {
    let changed = false;
    const next = ls.map((l) => {
      // A card a command prepared lives inside that command's block.
      if (l.job?.action && l.job.action.id === a.id) {
        const action = { ...a, key: a.key || l.job.action.key };
        if (JSON.stringify(action) === JSON.stringify(l.job.action)) return l;
        changed = true;
        return { ...l, job: { ...l.job, action } };
      }
      if (!l.action || l.action.id !== a.id) return l;
      const action = { ...a, key: a.key || l.action.key };
      if (JSON.stringify(action) === JSON.stringify(l.action)) return l;
      changed = true;
      return { ...l, action };
    });
    // Unchanged: keep the same list, so a routine check does not scroll the chat.
    return changed ? next : ls;
  });
  const refreshAction = async (card: CardView): Promise<CardView | null> => {
    try {
      const r = await api.get<{ action: CardView }>(`/ai/actions/${card.id}`);
      if (r?.action) { putAction(r.action); return r.action; }
    } catch { /* Unreachable or gone; the caller says so. */ }
    return null;
  };
  refreshRef.current = refreshAction;

  // ---------- Custom commands ----------
  /** Puts the server's latest view of a command run on screen. A card view without a key keeps the one we were given. */
  const putJob = (j: JobView) => setLines((ls) => {
    let changed = false;
    const next = ls.map((l) => {
      if (!l.job || l.job.id !== j.id) return l;
      const old = l.job.action;
      const job: JobView = j.action && old && old.id === j.action.id ? { ...j, action: { ...j.action, key: j.action.key || old.key } } : j;
      if (JSON.stringify(job) === JSON.stringify(l.job)) return l;
      changed = true;
      return { ...l, job };
    });
    return changed ? next : ls;
  });
  const refreshJob = async (job: JobView): Promise<JobView | null> => {
    try {
      const r = await api.get<{ job: JobView }>(`/ai/jobs/${job.id}`);
      if (r?.job) { putJob(r.job); followJob(r.job); return r.job; }
    } catch { /* Unreachable or gone; the caller says so. */ }
    return null;
  };
  jobRef.current = refreshJob;
  /** Asks the server to stop a run. Returns the problem to show, or '' when the server answered. */
  const stopJob = async (job: JobView): Promise<string> => {
    try {
      const r = await api.post<{ job: JobView }>(`/ai/jobs/${job.id}/cancel`, {});
      if (r?.job) { putJob(r.job); followJob(r.job); }
      return '';
    } catch (e) {
      const now = await refreshJob(job);
      return now && !JOB_ACTIVE.has(now.status) ? '' : plainError(e);
    }
  };
  /** Finds a card on screen by id: a plain answer's card or a command's card. */
  const cardOnScreen = (id: number) => {
    for (const l of linesNow.current) {
      if (l.action?.id === id) return l.action;
      if (l.job?.action?.id === id) return l.job.action;
    }
    return undefined;
  };
  /**
   * Answers a card on the server. Only the server's reply changes what the card shows: after a lost connection, a Stop or a
   * refusal the card is fetched again, so it never shows "done" unless the CRM said so.
   */
  const decide = async (card: CardView, kind: Decision, extra: DecideExtra = {}): Promise<Decided> => {
    const body = kind === 'confirm'
      ? { key: card.key, via: extra.via ?? 'tap', ...(extra.reason ? { reason: extra.reason } : {}), ...(extra.typed_count !== undefined ? { typed_count: extra.typed_count } : {}) }
      : { key: card.key };
    try {
      const r = await api.post<{ action: CardView; replayed?: boolean }>(`/ai/actions/${card.id}/${kind}`, body);
      if (r?.action) putAction(r.action);
      return { action: r?.action ?? null, error: '' };
    } catch (e) {
      const message = plainError(e);
      // A plain input problem (reason, typed number, voice not allowed): the card has not changed.
      if (e instanceof ApiError && e.status === 400) return { action: null, error: message };
      const now = await refreshAction(card);
      if (!now) {
        const lost = e instanceof TypeError || (e instanceof ApiError && e.status === 0);
        return { action: null, error: lost && kind === 'confirm' ? 'We could not confirm the result. Check again before trying again.' : message };
      }
      return { action: now, error: OPEN_CARD.has(now.status) || now.status === 'running' ? message : '' };
    }
  };
  /** A tap on a card takes over from a spoken answer that was being waited for. */
  const tapDecide = (card: CardView, kind: Decision, extra?: DecideExtra) => {
    if (awaiting.current?.id === card.id) {
      awaiting.current = null;
      if (inSession.current) {
        speechGen.current++;
        stopSpeech.current?.();
        stopSpeech.current = null;
        stopSpeaking();
        listening.current?.cancel();
        listening.current = null;
        setLevel(0);
        setPhase('idle');
        setStatus('');
      }
    }
    return decide(card, kind, { ...extra, via: 'tap' });
  };

  // ---------- Voice ----------
  const alive = (s: number) => s === sid.current;
  const fail = (s: number, message: string) => {
    if (!alive(s)) return;
    setPhase('failed');
    setStatus(message);
  };
  /** Reads words aloud unless muted, then carries on. The mic is off while speaking, so the device does not hear itself. */
  const sayThen = (s: number, words: string, after: () => void) => {
    const v = voiceNow();
    if (v.muted || !words.trim()) { after(); return; }
    const g = ++speechGen.current;
    setPhase('speaking');
    stopSpeech.current = speak(words, {
      lang: v.lang, rate: v.c?.rate ?? 1, voiceHint: v.c?.voice_hint || undefined,
      onError: (e) => {
        // Only a missing voice (or no speech on this device at all) gets the "no voice" notice, once a session; any other failure is said as it is.
        const noVoice = e instanceof VoiceError && e.code === 'no-voice';
        if (!noVoice) setNotice('The answer could not be read aloud; it is shown as text.');
        else if (!noVoiceShown.current) {
          noVoiceShown.current = true;
          setNotice(`No ${LANG_NAMES[v.lang]} voice on this device; answers are shown as text.`);
        }
      },
      onEnd: () => {
        if (g !== speechGen.current || !alive(s)) return;
        stopSpeech.current = null;
        after();
      },
    });
  };
  const afterReply = (s: number) => {
    if (!alive(s)) return;
    if (voiceNow().mode === 'continuous') { idleSince.current = Date.now(); void listenTurn(s); } else setPhase('idle');
  };
  const quietEnd = () => { endVoice(); setNotice('Voice ended because nobody spoke for a while.'); };
  const notCaught = (s: number) => {
    const v = voiceNow();
    setStatus(NOT_CAUGHT[v.lang]);
    setLevel(0);
    sayThen(s, NOT_CAUGHT[v.lang], () => {
      if (!alive(s)) return;
      if (v.mode !== 'continuous') { setPhase('idle'); return; }
      if (Date.now() - idleSince.current >= (v.c?.continuous_idle_seconds ?? 60) * 1000) quietEnd();
      else void listenTurn(s);
    });
  };

  /** Stops waiting for a spoken yes or no; the card stays on screen for a tap. */
  const confirmStop = (s: number) => {
    awaiting.current = null;
    if (!alive(s)) return;
    setLevel(0);
    setPhase('idle');
    setStatus(TAP_CARD[voiceNow().lang]);
  };
  /**
   * After a card's prompt is read out: on the web the mic opens for the yes or no; in the Android app it opens only on a
   * tap (the card keeps waiting, so the next mic tap answers it), as the app's mic rule says.
   */
  const listenForCard = (s: number, target: { id: number }) => {
    if (!alive(s) || awaiting.current !== target) return;
    if (voiceNow().inApp) {
      setLevel(0);
      setPhase('idle');
      setStatus(TAP_CARD[voiceNow().lang]);
      return;
    }
    void listenTurn(s, true);
  };
  /**
   * The answer to a card, by voice. Only a whole-utterance yes or no counts (confirmWord); anything else asks once more,
   * then leaves the card for a tap. The request goes to the card that was read out, with its own key.
   */
  const answerCard = async (s: number, words: string) => {
    const target = awaiting.current;
    if (!target || !alive(s)) return;
    const v = voiceNow();
    if (!words.trim()) { confirmStop(s); return; }
    const card = cardOnScreen(target.id);
    if (!card || card.status !== 'pending') {
      awaiting.current = null;
      setPhase('idle');
      setStatus(card ? cardResult(card) : '');
      return;
    }
    const word = heardWords(words) ? confirmWord(words, v.lang) : null;
    if (word !== 'yes' && word !== 'no') {
      target.tries++;
      if (target.tries >= 2) { confirmStop(s); return; }
      setStatus(SAY_YES_NO[v.lang]);
      sayThen(s, SAY_YES_NO[v.lang], () => listenForCard(s, target));
      return;
    }
    awaiting.current = null;
    setPhase('processing');
    setStatus(word === 'yes' ? 'Doing it…' : 'Cancelling…');
    const r = await decide({ ...card, key: target.key }, word === 'yes' ? 'confirm' : 'cancel', { via: 'voice' });
    if (!alive(s)) return;
    // A command's change that went through: the command carries on, and its final answer is read out when it ends.
    const vj = voiceJob.current;
    const ofJob = vj && linesNow.current.some((l) => l.job?.id === vj.id && l.job.action?.id === card.id);
    if (ofJob && r.action && (r.action.status === 'done' || r.action.status === 'running')) {
      setPhase('processing');
      setStatus('Working on it…');
      return;
    }
    if (ofJob) voiceJob.current = null;
    // Only what the server reported is said: its outcome, or why the card could not be answered.
    const said = r.action && !OPEN_CARD.has(r.action.status) && r.action.status !== 'running' ? cardResult(r.action) : r.error || (r.action ? cardResult(r.action) : '') || TAP_CARD[v.lang];
    const spoken = speakable(said, { lang: v.lang, names: voiceNow().c?.speak_names ?? false });
    setStatus(spoken || said);
    sayThen(s, spoken, () => afterReply(s));
  };

  /** Reads out a card and, when a spoken answer is allowed, listens once for the yes or no. Otherwise it asks for a tap. */
  const sayCard = (s: number, card: CardView) => {
    const v = voiceNow();
    // The card is read out, not the answer text; the mic opens for the yes or no only after the voice has finished.
    const said = cardSpoken(card.summary, v.lang, v.c?.speak_names ?? false);
    if (card.voice_ok) {
      const target = { id: card.id, key: card.key, tries: 0 };
      awaiting.current = target;
      const words = `${said} ${confirmPrompt(v.lang)}`.trim();
      setStatus(words);
      sayThen(s, words, () => listenForCard(s, target));
    } else {
      const words = `${said} ${ON_SCREEN[v.lang]}`.trim();
      setStatus(words);
      sayThen(s, words, () => { if (alive(s)) setPhase('idle'); });
    }
  };
  /**
   * Follows a command started by voice: shows its progress, reads out its card the same way as any card, and reads out its
   * final answer (or why it stopped) when it ends. Only the server's words are said.
   */
  const followJob = (j: JobView) => {
    const vj = voiceJob.current;
    if (!vj || vj.id !== j.id) return;
    if (!alive(vj.s) || !inSession.current) { voiceJob.current = null; return; }
    if (awaiting.current) return; // A spoken yes or no is being waited for.
    if (!JOB_ACTIVE.has(j.status)) {
      voiceJob.current = null;
      const said = jobResult(j);
      const spoken = speakable(said, { lang: voiceNow().lang, names: voiceNow().c?.speak_names ?? false });
      setStatus(spoken || 'The answer is on screen.');
      sayThen(vj.s, spoken, () => afterReply(vj.s));
      return;
    }
    const card = j.action;
    if (j.status === 'awaiting_confirm') {
      if (card && card.status === 'pending' && !vj.spoken.has(card.id)) { vj.spoken.add(card.id); sayCard(vj.s, card); }
      return;
    }
    if (phaseNow.current === 'processing' || phaseNow.current === 'idle') {
      setPhase('processing');
      setStatus(j.progress || 'Working on it…');
    }
  };

  /** One turn: listen, turn speech into words, ask, show and read the answer. With `forCard`, the words answer the card being waited on instead. */
  const listenTurn = async (s: number, forCard = false): Promise<void> => {
    if (!alive(s)) return;
    const v = voiceNow();
    const c = v.c;
    if (!c || !v.on || !v.engine) { awaiting.current = null; fail(s, 'Voice is not available right now.'); return; }
    // A yes or no is listened for once, the same in both modes: no waiting through a quiet spell for it.
    const continuous = v.mode === 'continuous' && !forCard;
    // A tap on the card while listening took over; this turn ends quietly.
    const tapped = () => forCard && !awaiting.current;
    const idleLeft = Math.max(2, c.continuous_idle_seconds - (Date.now() - idleSince.current) / 1000);
    setPhase('listening');
    setStatus('Listening…');
    setLevel(0);
    let words: string | null = null;
    try {
      if (v.engine === 'gemini') {
        const rec = recordClip({ maxSeconds: c.max_clip_seconds, silenceSeconds: c.silence_seconds, noSpeechSeconds: continuous ? idleLeft : 8, onLevel: setLevel });
        listening.current = rec;
        const clip = await rec.done;
        if (listening.current === rec) listening.current = null;
        if (!alive(s) || tapped()) return;
        setLevel(0);
        if (!clip) { if (forCard) confirmStop(s); else if (continuous) quietEnd(); else notCaught(s); return; }
        setPhase('processing');
        setStatus('Working out what you said…');
        const ctl = new AbortController();
        request.current = ctl;
        try {
          words = (await api.sendAudio<{ text: string }>(`/ai/voice/transcribe?lang=${v.lang}`, clip, ctl.signal)).text;
        } finally {
          if (request.current === ctl) request.current = null;
        }
      } else {
        // A card's Yes counts only from final words with a clean end: never a half-heard word or an error.
        const rec = listenBrowser({ lang: v.lang, finalOnly: forCard, onInterim: (t) => { if (alive(s)) setStatus(t); } });
        listening.current = rec;
        words = await rec.done;
        if (listening.current === rec) listening.current = null;
        if (!alive(s) || tapped()) return;
        // The browser gives up after a few quiet seconds; in continuous mode keep waiting until the idle time is used up.
        if (!words?.trim() && continuous) {
          if (Date.now() - idleSince.current < c.continuous_idle_seconds * 1000) { void listenTurn(s); return; }
          quietEnd();
          return;
        }
      }
    } catch (e) {
      if (!alive(s) || isCancel(e) || tapped()) return;
      setLevel(0);
      const message = plainError(e);
      // Speech to text failed (or its budget is used up): never an answer to the card. It stays for a tap.
      if (forCard) { awaiting.current = null; fail(s, `${message} ${TAP_CARD[v.lang]}`); return; }
      // A problem with the speech service (not the mic, the clip or a limit): the next turn tries the other way, if this device has it.
      const other: Engine = v.engine === 'gemini' ? 'browser' : 'gemini';
      const micProblem = e instanceof VoiceError && (e.code === 'denied' || e.code === 'no-mic');
      const ownLimit = e instanceof ApiError && [400, 403, 413, 422, 429].includes(e.status);
      if (!micProblem && !ownLimit && usable(c, other)) {
        setPref({ engine: other });
        fail(s, `${message} Tap the orb to try again with ${other === 'browser' ? 'browser speech' : 'speech to text on the server'}.`);
      } else fail(s, message);
      return;
    }
    if (!alive(s) || tapped()) return;
    const question = (words ?? '').trim();
    // A yes or no never goes to the AI as a question.
    if (forCard) { idleSince.current = Date.now(); void answerCard(s, question); return; }
    // An unclear or empty transcript (or only noise tags) is never sent as a question.
    if (!heardWords(question)) { notCaught(s); return; }
    idleSince.current = Date.now();
    setPhase('processing');
    setStatus('Thinking…');
    const reply = await ask(question, { lang: v.lang });
    if (!alive(s) || !reply) return;
    if (reply.failed) { fail(s, reply.text); return; }
    if (reply.job) {
      // A custom command started: it runs on the server; its progress shows, and its answer is read out when it ends.
      voiceJob.current = { id: reply.job.id, s, spoken: new Set() };
      setPhase('processing');
      setStatus(reply.job.progress || 'Working on it…');
      followJob(reply.job);
      return;
    }
    const card = reply.action;
    if (card && card.status === 'pending') { sayCard(s, card); return; }
    const spoken = speakable(reply.text, { lang: v.lang, names: c.speak_names });
    setStatus(spoken || 'The answer is on screen.');
    sayThen(s, spoken, () => afterReply(s));
  };

  /** Starts a voice session. Called from a tap: speech is unlocked before anything is awaited. */
  const startVoice = async () => {
    unlockSpeech();
    if (inSession.current) return;
    // Already open: the [open] effect will not run, so do not leave the flag set for the next open.
    forVoice.current = !open;
    setOpen(true);
    // A switch to the other engine after a failure lasts only for that session; a new one starts with the admin's choice.
    if (prefs.current!.engine) setPref({ engine: null });
    setPast(null);
    setNotice('');
    noVoiceShown.current = false;
    const c = cfg.current ?? await loadVoice();
    const v = voiceNow();
    if (!c || !v.on) {
      setNotice(!appVoiceOk() || !(support.recorder || support.browserStt) ? (support.reason ?? 'Voice is not available on this device.')
        : !c ? 'Voice could not be loaded. Please try again.'
        : !c.enabled ? 'Voice is switched off. An admin can turn it on in the AI Command Center.'
        : 'Voice is not available on this device.');
      return;
    }
    if (asking.current) { setNotice('Wait for the answer, or stop it, before speaking.'); return; }
    const s = ++sid.current;
    inSession.current = true;
    setSession(true);
    idleSince.current = Date.now();
    if (c.welcome_message && !linesNow.current.length) {
      setLines([{ role: 'assistant', text: c.welcome_message }]);
      setPhase('speaking');
      setStatus(c.welcome_message);
      sayThen(s, speakable(c.welcome_message, { lang: v.lang, names: c.speak_names }), () => { idleSince.current = Date.now(); void listenTurn(s); });
      return;
    }
    void listenTurn(s);
  };
  startRef.current = () => void startVoice();

  const orbTap = () => {
    const s = sid.current;
    if (phase === 'listening') { listening.current?.stop(); return; }
    if (phase === 'processing') return;
    if (phase === 'speaking') {
      speechGen.current++;
      stopSpeech.current?.();
      stopSpeech.current = null;
      if (voiceNow().mode !== 'continuous') { setPhase('idle'); return; }
    } else unlockSpeech();
    setNotice('');
    idleSince.current = Date.now();
    // While a card waits for a spoken yes or no, the next words answer that card.
    void listenTurn(s, !!awaiting.current);
  };
  const toggleMute = () => {
    const next = !voiceNow().muted;
    setPref({ muted: next });
    // Muting mid-answer stops the voice; the session carries on as if it had finished.
    if (next) stopSpeech.current?.();
  };
  const v = voiceNow();
  const c = cfg.current;
  const voiceOn = v.on;
  const nextLang = c && c.languages.length > 1 ? c.languages[(c.languages.indexOf(v.lang) + 1) % c.languages.length] : null;
  const orbLabel = phase === 'listening' ? 'Finish speaking' : phase === 'speaking' ? 'Stop reading the answer' : phase === 'processing' ? 'Working' : 'Start speaking';
  const firstName = user?.name?.split(' ')[0] ?? '';
  const phoneMic = voiceOn && !/^\/inbox\/\d+/.test(location.pathname);

  return (
    <>
      {!open && (
        <>
          <button aria-label="Open AI assistant" onClick={() => setOpen(true)}
            className="press brand-grad fixed right-4 bottom-5 z-30 hidden size-12 items-center justify-center rounded-full text-white shadow-lg hover:-translate-y-0.5 lg:flex dark:text-slate-950">
            <Sparkles size={21} />
          </button>
          {voiceOn && (
            <button aria-label="Ask the assistant by voice" title="Ask by voice" onClick={() => void startVoice()}
              className="assistant-mic press fixed right-[4.75rem] bottom-5 z-30 hidden size-12 items-center justify-center rounded-full border border-line bg-surface text-brand-ink shadow-lg hover:-translate-y-0.5 lg:flex">
              <Mic size={20} />
            </button>
          )}
          {phoneMic && (
            <button aria-label="Ask the assistant by voice" onClick={() => void startVoice()}
              className="assistant-mic assistant-mic-phone press brand-grad fixed right-4 bottom-[calc(var(--tabbar-h)+0.75rem)] z-30 flex size-12 items-center justify-center rounded-full text-white shadow-lg lg:hidden dark:text-slate-950">
              <Mic size={21} />
            </button>
          )}
        </>
      )}
      {open && (
        <aside ref={panel} aria-label="AI assistant" className="fade-in fixed inset-x-0 bottom-0 z-50 flex h-[90dvh] flex-col overflow-hidden rounded-t-3xl border border-line bg-surface shadow-2xl sm:right-4 sm:bottom-4 sm:left-auto sm:h-[78dvh] sm:w-[440px] sm:rounded-3xl">
          <header className="relative flex items-center gap-2.5 overflow-hidden px-4 py-3" style={{ background: 'linear-gradient(135deg, var(--nav-from), var(--nav-to))', color: 'var(--nav-ink)' }}>
            <Skyline variant="light" className="pointer-events-none absolute inset-x-0 bottom-0 h-10 w-full opacity-30" />
            <span className="brand-grad relative flex size-9 items-center justify-center rounded-xl text-white shadow-md dark:text-slate-950"><Sparkles size={17} /></span>
            <div className="relative min-w-0 flex-1">
              <p className="truncate text-[15px] font-bold">{c?.assistant_name || 'Archstone Assistant'}</p>
              <p className="truncate text-xs" style={{ color: 'var(--nav-muted)' }}>{leadId ? 'Knows this lead · changes need your Yes' : 'Looks things up · changes need your Yes'}</p>
            </div>
            <IconButton label="Past chats" onClick={() => void showPast()} className="relative !text-[color:var(--nav-ink)]"><History size={17} /></IconButton>
            {lines.length > 0 && <IconButton label="New chat" onClick={newChat} className="relative !text-[color:var(--nav-ink)]"><RotateCcw size={17} /></IconButton>}
            <IconButton label="Close assistant" onClick={closePanel} className="relative !text-[color:var(--nav-ink)]"><X size={19} /></IconButton>
          </header>

          <div className="scroll-thin flex-1 overflow-y-auto px-4 py-4" aria-live="polite">
            {!aiEnabled && <p className="mb-3 rounded-xl bg-amber-50 px-3 py-2 text-[13px] text-amber-900 dark:bg-amber-950/40 dark:text-amber-200">AI is off until your admin adds a Claude or Gemini key in Settings, Integrations.</p>}

            {past && (
              <div className="mb-4 rounded-2xl border border-line p-2">
                <p className="px-2 pb-1 text-xs font-bold text-muted">Past chats</p>
                {!past.length && <p className="px-2 py-1 text-[13px] text-muted">No past chats yet.</p>}
                {past.map((p) => (
                  <button key={p.id} type="button" onClick={() => void openPast(p.id)} className="block w-full truncate rounded-xl px-2 py-2 text-left text-[13px] text-body hover:bg-surface-2">{p.title || 'Chat'}</button>
                ))}
              </div>
            )}

            {!lines.length && !past && aiEnabled && !session && (
              <div className="flex h-full flex-col justify-end pb-2">
                <p className="text-2xl font-bold text-grad">{firstName ? `Hi ${firstName},` : 'Hi,'}</p>
                <p className="mb-4 text-muted">how can I help{leadId ? ' with this lead' : ''}?</p>
                {!!commands.length && (
                  <div className="ai-cmd-list mb-3">
                    <p className="mb-1.5 text-xs font-bold text-muted">Your commands</p>
                    <div className="flex flex-wrap gap-1.5">
                      {commands.map((cmd) => (
                        <button key={cmd.id} type="button" onClick={() => void runCommand(cmd)} aria-label={cmd.name} title={cmd.description || undefined} aria-description={cmd.description || undefined}
                          className="ai-cmd press inline-flex min-h-11 items-center gap-1.5 rounded-2xl border border-brand/30 bg-brand-soft px-3.5 py-2 text-left text-[13px] font-semibold text-brand-ink hover:-translate-y-px hover:shadow-sm">
                          <Zap size={14} className="shrink-0" aria-hidden />{cmd.name}
                        </button>
                      ))}
                    </div>
                  </div>
                )}
                <div className="space-y-2">
                  {SUGGESTIONS.map((s) => (
                    <button key={s} onClick={() => void ask(s)} className="press flex min-h-11 w-full items-center gap-2 rounded-2xl border border-line bg-surface px-3.5 py-2.5 text-left text-[13px] text-body hover:-translate-y-px hover:border-brand/40 hover:bg-brand-soft hover:shadow-sm"><Sparkles size={14} className="shrink-0 text-brand" />{s}</button>
                  ))}
                </div>
              </div>
            )}

            <div className="space-y-5">
              {lines.map((l, i) => l.role === 'user' ? (
                <div key={i} className="flex justify-end">
                  <p className="max-w-[85%] rounded-3xl rounded-br-lg bg-surface-2 px-4 py-2.5 text-[15px] break-words whitespace-pre-line text-ink">{l.text}</p>
                </div>
              ) : l.note ? (
                <p key={i} className="text-center text-[12.5px] text-muted">{l.text}</p>
              ) : (
                <div key={i} className="flex gap-2.5">
                  <span className={cx('mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-full', l.failed ? 'bg-red-50 text-red-700 dark:bg-red-950/50 dark:text-red-300' : 'bg-brand-soft text-brand-ink')}><Sparkles size={14} /></span>
                  <div className="min-w-0 flex-1">
                    {!!l.text && <RichText text={l.text} className={cx('text-[15px] leading-relaxed', l.failed ? 'text-red-700 dark:text-red-300' : 'text-ink')} />}
                    {!!l.tools?.length && (
                      <p className="mt-1.5 flex flex-wrap items-center gap-1 text-[11.5px] text-muted">
                        <Search size={12} aria-hidden />Looked up: {[...new Set(l.tools.map((t) => t.label))].join(', ')}
                      </p>
                    )}
                    {l.action && <ActionCard card={l.action} onDecide={tapDecide} onRefresh={refreshAction} />}
                    {l.job && <JobBlock job={l.job} onStop={stopJob} onDecide={tapDecide} onRefresh={refreshAction} onCheck={refreshJob} />}
                    {!l.failed && !!l.text && <div className="-ml-2 mt-1"><CopyButton text={l.text} /></div>}
                  </div>
                </div>
              ))}
              {busy && (
                <div className="flex items-center gap-2.5" role="status" aria-label="Thinking">
                  <span className="flex size-7 items-center justify-center rounded-full bg-brand-soft text-brand-ink"><Sparkles size={14} /></span>
                  <span className="dots text-muted" aria-hidden="true"><span /><span /><span /></span>
                </div>
              )}
            </div>
            <div ref={end} />
          </div>

          {notice && (
            <div className="mx-3 mb-1 flex items-start gap-2 rounded-xl bg-amber-50 px-3 py-2 text-[12.5px] text-amber-900 dark:bg-amber-950/40 dark:text-amber-200" role="status">
              <p className="flex-1">{notice}</p>
              <button type="button" aria-label="Dismiss" onClick={() => setNotice('')} className="-m-1 rounded-md p-1 hover:bg-amber-100 dark:hover:bg-amber-900/40"><X size={14} /></button>
            </div>
          )}

          {session ? (
            <div className="border-t border-line/60 px-3 pt-3 pb-3" aria-label="Voice">
              <div className="flex flex-col items-center gap-2">
                <button ref={orb} type="button" onClick={orbTap} aria-label={orbLabel} title={orbLabel} aria-disabled={phase === 'processing' || undefined} data-state={phase} className="voice-orb">
                  <span className="voice-orb-ring" aria-hidden="true" />
                  <span className="voice-orb-core" aria-hidden="true">
                    {phase === 'speaking' ? <Volume2 size={26} /> : phase === 'processing' ? <AudioLines size={26} /> : phase === 'failed' ? <MicOff size={26} /> : <Mic size={26} />}
                  </span>
                </button>
                <p role="status" aria-live="polite" className={cx('line-clamp-3 min-h-[1.5rem] max-w-full px-2 text-center text-[14px] break-words', phase === 'failed' ? 'text-red-700 dark:text-red-300' : 'text-body')}>
                  {status || (phase === 'idle' ? 'Tap the mic to speak.' : '')}
                </p>
              </div>
              <div className="mt-2 flex flex-wrap items-center justify-center gap-1.5">
                {phase === 'listening' && (
                  <button type="button" onClick={() => listening.current?.stop()} className="press inline-flex h-9 items-center gap-1.5 rounded-full bg-brand px-3.5 text-[13px] font-semibold text-white dark:text-slate-950">
                    <ArrowUp size={15} />Send
                  </button>
                )}
                <button type="button" onClick={endVoice} className="press inline-flex h-9 items-center gap-1.5 rounded-full border border-line bg-surface px-3.5 text-[13px] font-semibold text-ink hover:bg-surface-2">
                  <Square size={12} fill="currentColor" />Stop
                </button>
                <IconButton label={v.muted ? 'Read answers aloud' : 'Mute answers'} onClick={toggleMute} className="size-9 rounded-full">
                  {v.muted ? <VolumeX size={17} /> : <Volume2 size={17} />}
                </IconButton>
                {!v.inApp && (
                  <button type="button" aria-label={`Mode: ${v.mode === 'push' ? 'push to talk' : 'continuous'}. Tap to change.`} onClick={() => setPref({ mode: v.mode === 'push' ? 'continuous' : 'push' })}
                    className="inline-flex h-9 items-center gap-1.5 rounded-full px-3 text-[12.5px] text-body hover:bg-surface-2">
                    <AudioLines size={15} />{v.mode === 'push' ? 'Push to talk' : 'Continuous'}
                  </button>
                )}
                {nextLang && (
                  <button type="button" aria-label={`Language: ${LANG_NAMES[v.lang]}. Tap for ${LANG_NAMES[nextLang]}.`} onClick={() => setPref({ lang: nextLang })}
                    className="inline-flex h-9 items-center gap-1.5 rounded-full border border-line px-3 text-[12.5px] text-body hover:bg-surface-2">
                    <Languages size={15} />{LANG_NAMES[v.lang]}
                  </button>
                )}
              </div>
              {v.inApp && (
                <p className="mt-2 px-2 text-center text-[11.5px] text-body">
                  The microphone is used only while you use the mic button. Your words are turned into text through the company server (Google's speech service); the recording is not kept.
                </p>
              )}
            </div>
          ) : (
            <form onSubmit={(e: FormEvent) => { e.preventDefault(); void ask(text); }} className="px-3 pt-1 pb-3">
              {!!commands.length && lines.length > 0 && (
                <div className="ai-cmd-row scroll-thin -mx-1 mb-1.5 flex gap-1.5 overflow-x-auto px-1 pb-0.5" role="group" aria-label="Your commands">
                  {commands.map((cmd) => (
                    <button key={cmd.id} type="button" onClick={() => void runCommand(cmd)} disabled={busy} aria-label={cmd.name} title={cmd.description || undefined} aria-description={cmd.description || undefined}
                      className="ai-cmd press inline-flex h-9 shrink-0 items-center gap-1 rounded-full border border-brand/30 bg-brand-soft px-3 text-[12.5px] font-semibold whitespace-nowrap text-brand-ink disabled:opacity-40">
                      <Zap size={13} aria-hidden />{cmd.name}
                    </button>
                  ))}
                </div>
              )}
              <div className="flex items-end gap-2 rounded-3xl border border-line bg-surface px-3 py-2 shadow-sm focus-within:border-brand/60">
                <textarea ref={box} rows={1} aria-label="Ask the assistant" placeholder="Ask anything" value={text} maxLength={4000}
                  onChange={(e) => setText(e.target.value)} onKeyDown={onKey}
                  className="max-h-36 min-h-[28px] flex-1 resize-none bg-transparent py-1 text-[15px] text-ink placeholder:text-muted focus:outline-none focus-visible:outline-none" />
                {voiceOn && (
                  <button ref={micBtn} type="button" aria-label="Speak your question" title="Speak" onClick={() => void startVoice()} disabled={busy}
                    className="flex size-9 shrink-0 items-center justify-center rounded-full text-brand-ink hover:bg-brand-soft disabled:opacity-30">
                    <Mic size={18} />
                  </button>
                )}
                {busy ? (
                  <button key="stop" type="button" aria-label="Stop" title="Stop" onClick={stopAsk}
                    className="flex size-9 shrink-0 items-center justify-center rounded-full bg-ink text-surface hover:opacity-90">
                    <Square size={13} fill="currentColor" />
                  </button>
                ) : (
                  <button key="send" type="submit" aria-label="Send" disabled={!text.trim()}
                    className="flex size-9 shrink-0 items-center justify-center rounded-full bg-brand text-white transition-opacity hover:bg-brand-strong disabled:opacity-30 dark:text-slate-950">
                    <ArrowUp size={18} />
                  </button>
                )}
              </div>
              <p className="mt-1.5 text-center text-[11px] text-muted">AI can make mistakes. Nothing in the CRM changes until you press Yes on a card.</p>
            </form>
          )}
        </aside>
      )}
    </>
  );
}
