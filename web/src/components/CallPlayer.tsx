import { CalendarPlus, Check, Download, MessageCircle, Pause, Play, RotateCcw, RotateCw, ScrollText, Sparkles, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { CALL_OBJECTIONS, CALL_QUALIFICATIONS, CALL_TASK_TYPES, isViewOnly } from '../../../shared/domain.ts';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { dateTime, localToUtc } from '../lib/format.ts';
import { useCallDelete } from '../pages/calls/Delete.tsx';
import { Badge, Button, ErrorNote, Input, Notice, Select, Textarea, cx, useToast } from './ui.tsx';

// ---------- Small shared helpers (also used by the admin Calls page) ----------

/** "3m 12s". Empty when the length is not known or is zero. */
export function callLength(seconds?: number | null): string {
  const s = Math.round(Number(seconds) || 0);
  if (s <= 0) return '';
  if (s < 60) return `${s}s`;
  if (s < 3600) return `${Math.floor(s / 60)}m ${s % 60}s`;
  return `${Math.floor(s / 3600)}h ${Math.floor((s % 3600) / 60)}m`;
}

/** "Incoming, answered", "Missed", "Outgoing, not answered"... in plain words. */
export function callStatusLabel(type: string, status: string): string {
  if (status === 'dialling') return 'Calling';
  if (status === 'missed' || type === 'missed') return 'Missed';
  if (status === 'rejected' || type === 'rejected') return 'Rejected';
  const way = type === 'incoming' ? 'Incoming' : type === 'outgoing' ? 'Outgoing' : '';
  if (status === 'answered') return way ? `${way}, answered` : 'Answered';
  if (status === 'not_answered') return way ? `${way}, not answered` : 'Not answered';
  return way ? `${way} call` : 'Call';
}

const clock = (seconds: number) => {
  const s = Math.max(0, Math.floor(seconds));
  const m = Math.floor(s / 60);
  return m >= 60 ? `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}` : `${m}:${String(s % 60).padStart(2, '0')}`;
};

const SPEEDS = [0.75, 1, 1.25, 1.5, 2];

// ---------- Player ----------

/**
 * Plays one recording through the signed-in, permission-checked link. There is no public address.
 * Nothing is fetched until the person presses play, so the access log only shows real listens.
 */
export function CallPlayer({ src, canDownload, durationSeconds, compact, seekTo, onTime }: {
  src: string;
  canDownload: boolean;
  durationSeconds?: number | null;
  compact?: boolean;
  seekTo?: number | null;
  onTime?: (seconds: number) => void;
}) {
  const audio = useRef<HTMLAudioElement>(null);
  const [playing, setPlaying] = useState(false);
  const [waiting, setWaiting] = useState(false);
  const [time, setTime] = useState(0);
  const [length, setLength] = useState(0);
  const [speed, setSpeed] = useState(1);
  const [error, setError] = useState('');

  // A different recording starts from the beginning.
  useEffect(() => { setPlaying(false); setWaiting(false); setTime(0); setLength(0); setError(''); }, [src]);

  const total = length || Math.max(0, Number(durationSeconds) || 0);
  const failed = () => {
    setPlaying(false);
    setWaiting(false);
    setError(canDownload
      ? 'This recording could not be played here. This browser may not support its format. You can download it instead.'
      : 'This recording could not be played here. This browser may not support its format, or the file is no longer on the server.');
  };
  // Pressing pause, or jumping, while the file is still loading stops the start. That is not a fault, so no message.
  const start = (a: HTMLAudioElement) => { setError(''); a.play().catch((e: unknown) => { if ((e as { name?: string } | null)?.name !== 'AbortError') failed(); }); };
  const jump = (to: number, thenPlay = false) => {
    const a = audio.current;
    if (!a) return;
    const t = Math.max(0, total ? Math.min(to, total) : to);
    try { a.currentTime = t; } catch { /* Not loaded yet: the browser starts from here once it is. */ }
    setTime(t);
    if (thenPlay && a.paused) start(a);
  };
  const toggle = () => {
    const a = audio.current;
    if (!a) return;
    if (a.paused) start(a); else a.pause();
  };
  const nextSpeed = () => {
    const next = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length];
    setSpeed(next);
    if (audio.current) { audio.current.defaultPlaybackRate = next; audio.current.playbackRate = next; }
  };

  // A tap on a transcript line jumps here and plays.
  useEffect(() => {
    if (seekTo === null || seekTo === undefined) return;
    jump(seekTo, true);
  }, [seekTo]); // eslint-disable-line react-hooks/exhaustive-deps

  const download = `${src}${src.includes('?') ? '&' : '?'}download=1`;
  const small = 'inline-flex size-8 shrink-0 items-center justify-center rounded-lg text-body hover:bg-surface max-sm:size-10';
  // On a phone the timeline needs the room, so the 10-second buttons are left out there.
  const skip = `${small} max-sm:hidden`;
  return (
    <div className={cx('rounded-xl border border-line bg-surface-2', compact ? 'px-2 py-1.5' : 'px-3 py-2.5')}>
      <audio
        ref={audio} preload="none" src={src}
        onPlay={() => setPlaying(true)} onPause={() => setPlaying(false)} onEnded={() => setPlaying(false)}
        onWaiting={() => setWaiting(true)} onPlaying={() => { setWaiting(false); setError(''); }} onCanPlay={() => setWaiting(false)}
        onTimeUpdate={(e) => { const t = e.currentTarget.currentTime; setTime(t); onTime?.(t); }}
        onDurationChange={(e) => { const d = e.currentTarget.duration; if (Number.isFinite(d) && d > 0) setLength(d); }}
        onLoadedMetadata={(e) => { e.currentTarget.playbackRate = speed; }}
        onError={failed}
      />
      <div className="flex items-center gap-2">
        <button type="button" onClick={toggle} aria-label={playing ? 'Pause' : 'Play recording'} title={playing ? 'Pause' : 'Play'}
          className={cx('inline-flex shrink-0 items-center justify-center rounded-full bg-brand text-white shadow-sm hover:bg-brand-strong dark:text-slate-950', compact ? 'size-8 max-sm:size-10' : 'size-10 max-sm:size-11')}>
          {playing ? <Pause size={compact ? 15 : 18} /> : <Play size={compact ? 15 : 18} className="translate-x-px" />}
        </button>
        {!compact && (
          <button type="button" className={skip} aria-label="Back 10 seconds" title="Back 10 seconds" onClick={() => jump(time - 10)}><RotateCcw size={16} /></button>
        )}
        <div className="min-w-0 flex-1">
          <div className="relative h-5 w-full">
            <input type="range" aria-label="Position in the recording" min={0} max={total || 1} step={1} value={Math.min(time, total || 1)} disabled={!total}
              onChange={(e) => jump(Number(e.target.value))} className="peer absolute inset-0 z-10 m-0 block h-full w-full cursor-pointer opacity-0 disabled:cursor-default" />
            <div className="pointer-events-none absolute inset-x-0 top-1/2 h-1.5 -translate-y-1/2 overflow-hidden rounded-full bg-line">
              <div className="h-full w-full origin-left bg-brand will-change-transform" style={{ transform: `scaleX(${total ? Math.min(1, time / total) : 0})` }} />
            </div>
            <span aria-hidden="true" className="pointer-events-none absolute top-1/2 size-3 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-brand bg-surface peer-focus-visible:ring-2 peer-focus-visible:ring-brand/40"
              style={{ left: `${total ? Math.min(1, time / total) * 100 : 0}%`, opacity: total ? 1 : 0 }} />
          </div>
          <div className="flex justify-between text-[11px] leading-none text-muted tabular-nums">
            <span>{clock(time)}{waiting && playing ? ' · loading' : ''}</span>
            <span>{total ? clock(total) : 'Length not known'}</span>
          </div>
        </div>
        {!compact && (
          <button type="button" className={skip} aria-label="Forward 10 seconds" title="Forward 10 seconds" onClick={() => jump(time + 10)}><RotateCw size={16} /></button>
        )}
        <button type="button" onClick={nextSpeed} aria-label={`Playback speed ${speed} times. Tap to change.`} title="Playback speed"
          className="h-8 shrink-0 rounded-lg border border-line bg-surface px-2 text-xs font-medium text-ink tabular-nums max-sm:h-10">{speed}×</button>
        {canDownload && <a href={download} className={small} aria-label="Download recording" title="Download recording"><Download size={16} /></a>}
      </div>
      {error && <p role="alert" className="mt-1.5 text-xs text-red-700 dark:text-red-400">{error}</p>}
    </div>
  );
}

// ---------- AI panel ----------

interface AiStatus {
  ready: boolean;
  transcription?: { available: boolean; provider: string | null; model: string; reason?: string };
  analysis?: { available: boolean; provider: string | null; model: string };
  mode: 'off' | 'manual' | 'auto';
  simulated: boolean;
  usage_today?: { audio_minutes: number; calls: number; limit_minutes: number };
  queue?: { queued: number; running: number; failed: number };
  message: string;
}
interface Suggestion {
  id: number;
  kind: 'task' | 'whatsapp';
  status: 'suggested' | 'approved' | 'dismissed';
  payload: { type?: string; due_at?: string | null; notes?: string; language?: string; body?: string };
  result_id: number | null;
  decided_by_name: string | null;
  decided_at: string | null;
}
interface Transcript { language: string; segments: { start_seconds: number; speaker: string; text: string }[]; english: string }
interface Analysis {
  summary: string;
  requirement: string; project_discussed: string; budget: string; location_preference: string; unit_type: string; purchase_timeline: string;
  interest_level: string; qualification: string; qualification_reason: string;
  objections: { type: string; detail: string; quote: string }[];
  next_steps: string[];
  follow_up: {
    callback_at: string; callback_text: string; whatsapp_requested: boolean; site_visit_requested: boolean; site_visit_when: string;
    documents_to_send: string[]; payment_questions: string[]; next_action: string;
  };
  tags: string[];
  call_quality?: { customer_spoke: boolean; too_short_or_unclear: boolean };
}
interface RealEstateIntel {
  property_type: string;
  transaction_type: string;
  budget: string;
  budget_lakhs: number | null;
  preferred_location: string;
  configuration: string;
  carpet_area: string;
  possession_timeline: string;
  buying_timeline: string;
  loan_required: string;
  site_visit_interest: string;
  customer_questions: string[];
  customer_sentiment: string;
  lead_temperature: 'Hot' | 'Warm' | 'Cold';
  conversion_probability: number;
  agent_performance: {
    score: number;
    talk_ratio_agent_percent: number;
    greeting_and_rapport: string;
    objection_handling: string;
    next_step_clarity: string;
    coaching_note: string;
  };
  recommended_next_action: string;
  follow_up_date: string;
}
interface CallAi {
  recording_id: number;
  status: 'queued' | 'transcribing' | 'analysing' | 'done' | 'failed' | 'skipped';
  step: 'full' | 'transcript_only';
  error: string;
  /** Set while a waiting job is due to be tried again after a temporary fault. `error` then says why. */
  next_attempt_at?: string | null;
  simulated: boolean;
  requested_by_name: string | null;
  completed_at: string | null;
  edited_by_name?: string | null;
  edited_at?: string | null;
  original_summary?: string;
  providers?: { transcribe?: { provider: string; model: string }; analyse?: { provider: string; model: string } };
  has_transcript: boolean;
  transcript: Transcript | null;
  analysis: Analysis | null;
  real_estate?: RealEstateIntel | null;
  suggestions: Suggestion[];
}

const WORKING = ['queued', 'transcribing', 'analysing'];
const WORKING_TEXT: Record<string, string> = {
  queued: 'Waiting in the AI queue. This page updates by itself.',
  transcribing: 'Transcribing: the AI is listening to the call and writing it down.',
  analysing: 'The transcript is ready. The AI is now reading it to write the summary.',
};
const LANGUAGE_NAMES: Record<string, string> = { en: 'English', hi: 'Hindi', mr: 'Marathi', mixed: 'Mixed languages', other: 'Another language' };
const SPEAKERS: Record<string, string> = { agent: 'Agent', customer: 'Customer' };
const PROVIDER_NAMES: Record<string, string> = { claude: 'Claude', gemini: 'Gemini' };
const INTEREST: Record<string, string> = { high: 'High interest', medium: 'Medium interest', low: 'Low interest', none: 'No interest' };
const QUALIFICATION_TONE: Record<string, 'red' | 'amber' | 'neutral' | 'brand'> = { hot: 'red', warm: 'amber', cold: 'neutral', not_interested: 'neutral', follow_up_required: 'brand' };

/** The label for an AI qualification key, such as "Warm". Empty when there is none. */
export const qualificationLabel = (key?: string | null) => CALL_QUALIFICATIONS.find(([k]) => k === key)?.[1] ?? '';
export const qualificationTone = (key?: string | null) => QUALIFICATION_TONE[key ?? ''] ?? 'neutral';
/** The label for an objection key, such as "Price too high". */
export const objectionLabel = (key: string) => CALL_OBJECTIONS.find(([k]) => k === key)?.[1] ?? key.replace(/_/g, ' ');

/** A UTC time from the server, as the value a date-and-time box expects in this device's own time. */
function utcToLocalInput(utc?: string | null) {
  if (!utc) return '';
  const d = new Date(utc.includes('T') ? utc : `${utc.replace(' ', 'T')}Z`);
  if (Number.isNaN(d.getTime())) return '';
  const two = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}T${two(d.getHours())}:${two(d.getMinutes())}`;
}

const Fact = ({ label, value }: { label: string; value?: string }) => (value ? (
  <div className="flex gap-3 py-1 text-sm"><dt className="w-28 shrink-0 text-muted">{label}</dt><dd className="min-w-0 flex-1 break-words text-ink">{value}</dd></div>
) : null);

const Bullets = ({ title, items }: { title: string; items?: string[] }) => (items?.filter(Boolean).length ? (
  <div>
    <h4 className="text-[13px] font-semibold text-ink">{title}</h4>
    <ul className="mt-0.5 list-disc space-y-0.5 pl-5 text-sm">{items.filter(Boolean).map((t, i) => <li key={i} className="break-words">{t}</li>)}</ul>
  </div>
) : null);

/** A follow-up the AI suggests. Nothing is created until a person presses Create follow-up. */
function TaskSuggestion({ s, canAct, onDone }: { s: Suggestion; canAct: boolean; onDone: (message: string) => void }) {
  const [type, setType] = useState(s.payload.type || 'Call back');
  const [due, setDue] = useState(utcToLocalInput(s.payload.due_at));
  const [notes, setNotes] = useState(s.payload.notes ?? '');
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const types = [...new Set([...CALL_TASK_TYPES, type])];
  const act = async (what: 'approve' | 'dismiss') => {
    setBusy(what);
    setError('');
    try {
      if (what === 'approve') await api.post(`/call-ai/suggestions/${s.id}/approve`, { type, due_at: localToUtc(due), notes: notes.trim() });
      else await api.post(`/call-ai/suggestions/${s.id}/dismiss`, {});
      onDone(what === 'approve' ? 'Follow-up created' : 'Suggestion dismissed');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy('');
    }
  };
  return (
    <li className="rounded-xl border border-line p-3">
      <p className="flex items-center gap-1.5 text-[13px] font-semibold text-ink"><CalendarPlus size={15} className="text-muted" />Suggested follow-up</p>
      <div className="mt-2 grid gap-2 sm:grid-cols-2">
        <Select aria-label="Follow-up type" value={type} disabled={!canAct} onChange={(e) => setType(e.target.value)}>{types.map((t) => <option key={t}>{t}</option>)}</Select>
        <Input aria-label="Due date and time" type="datetime-local" value={due} disabled={!canAct} onChange={(e) => setDue(e.target.value)} />
      </div>
      <Textarea aria-label="Follow-up notes" className="mt-2" rows={2} maxLength={500} placeholder="Notes" value={notes} disabled={!canAct} onChange={(e) => setNotes(e.target.value)} />
      {!due && canAct && <p className="mt-1 text-xs text-muted">The call did not give a clear time. Choose a date and time to create this follow-up.</p>}
      {error && <p role="alert" className="mt-1 text-xs text-red-700 dark:text-red-400">{error}</p>}
      {canAct
        ? <div className="mt-2 flex flex-wrap gap-2">
            <Button size="sm" variant="primary" busy={busy === 'approve'} disabled={!due || type.trim().length < 2 || !!busy} onClick={() => act('approve')}><Check size={14} />Create follow-up</Button>
            <Button size="sm" variant="ghost" busy={busy === 'dismiss'} disabled={!!busy} onClick={() => act('dismiss')}><X size={14} />Dismiss</Button>
          </div>
        : <p className="mt-2 text-xs text-muted">You can view this lead but not change it.</p>}
    </li>
  );
}

/** A WhatsApp message the AI drafted. It is only sent after a person reads it and confirms. */
function WhatsAppSuggestion({ s, leadId, canAct, onDone }: { s: Suggestion; leadId: number; canAct: boolean; onDone: (message: string) => void }) {
  const { can } = useAuth();
  const [body, setBody] = useState(s.payload.body ?? '');
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const maySend = can('whatsapp.send');
  const act = async (what: 'approve' | 'dismiss') => {
    setBusy(what);
    setError('');
    try {
      // Without a live WhatsApp number (demo mode) the CRM only keeps a sample message. The screen says so.
      let sample = false;
      if (what === 'approve') sample = Boolean((await api.post<{ simulated?: boolean }>(`/call-ai/suggestions/${s.id}/approve`, { body: body.trim() })).simulated);
      else await api.post(`/call-ai/suggestions/${s.id}/dismiss`, {});
      onDone(what !== 'approve' ? 'Suggestion dismissed' : sample ? 'Saved as a sample only. WhatsApp is not connected, so nothing was sent.' : 'Sent on WhatsApp');
    } catch (e) {
      setError((e as Error).message);
      setConfirming(false);
    } finally {
      setBusy('');
    }
  };
  return (
    <li className="rounded-xl border border-line p-3">
      <p className="flex flex-wrap items-center gap-1.5 text-[13px] font-semibold text-ink">
        <MessageCircle size={15} className="text-muted" />Suggested WhatsApp message{s.payload.language ? <span className="font-normal text-muted">· {s.payload.language}</span> : null}
      </p>
      <p className="mt-0.5 text-xs text-muted">Written by AI from the call. Read it and change it if needed. Nothing is sent until you confirm.</p>
      <Textarea aria-label="WhatsApp message" className="mt-2" rows={4} maxLength={4096} value={body} disabled={!canAct || !maySend || confirming} onChange={(e) => setBody(e.target.value)} />
      {error && (
        <div className="mt-2 space-y-1">
          <ErrorNote>{error}</ErrorNote>
          <p className="text-xs text-muted">The message was not sent. <Link className="text-brand-ink underline" to={`/inbox/${leadId}`}>Open the WhatsApp chat</Link> to see what can be sent to this customer.</p>
        </div>
      )}
      {!canAct ? <p className="mt-2 text-xs text-muted">You can view this lead but not change it.</p>
        : !maySend ? <p className="mt-2 text-xs text-muted">You do not have permission to send WhatsApp messages. Ask an admin, or dismiss this suggestion.</p>
        : confirming ? (
          <div className="mt-2 rounded-lg bg-surface-2 px-3 py-2">
            <p className="text-sm text-ink">Send this message to the customer on WhatsApp now?</p>
            <div className="mt-2 flex flex-wrap gap-2">
              <Button size="sm" variant="whatsapp" busy={busy === 'approve'} disabled={!!busy} onClick={() => act('approve')}><MessageCircle size={14} />Yes, send now</Button>
              <Button size="sm" disabled={!!busy} onClick={() => setConfirming(false)}>Go back</Button>
            </div>
          </div>
        ) : null}
      {canAct && !confirming && (
        <div className="mt-2 flex flex-wrap gap-2">
          {maySend && <Button size="sm" variant="primary" disabled={!body.trim() || !!busy} onClick={() => { setError(''); setConfirming(true); }}><Check size={14} />Approve and send</Button>}
          <Button size="sm" variant="ghost" busy={busy === 'dismiss'} disabled={!!busy} onClick={() => act('dismiss')}><X size={14} />Dismiss</Button>
        </div>
      )}
    </li>
  );
}

/**
 * Everything the AI has for one recording: where the job stands, the Analyse button, the summary, the suggested
 * qualification, objections, the transcript, and suggested follow-ups and WhatsApp drafts that a person approves.
 * The AI only suggests. It never changes the lead and never sends anything by itself.
 */
export function CallAiPanel({ recordingId, leadId, canListen, onChanged, onSeek }: {
  recordingId: number;
  leadId: number;
  canListen: boolean;
  onChanged?: () => void;
  onSeek?: (seconds: number) => void;
}) {
  const { can, user } = useAuth();
  const toast = useToast();
  const { data, error, loading, reload } = useApi<{ job: CallAi | null; status: AiStatus }>(`/call-ai/recordings/${recordingId}`, ['leads']);
  const [busy, setBusy] = useState('');
  const del = useCallDelete(() => { void reload(); onChanged?.(); });
  const [problem, setProblem] = useState('');
  const [showTranscript, setShowTranscript] = useState(false);
  const [english, setEnglish] = useState(false);
  const [editing, setEditing] = useState(false);
  const [editDraft, setEditDraft] = useState({ summary: '', budget: '', location_preference: '', unit_type: '', purchase_timeline: '' });
  const job = data?.job ?? null;
  const status = data?.status;
  const working = Boolean(job && WORKING.includes(job.status));

  // While a job is running, look again every few seconds. Nothing is polled otherwise.
  useEffect(() => {
    if (!working) return;
    const timer = setInterval(() => void reload(), 6000);
    return () => clearInterval(timer);
  }, [working, reload]);

  // Tell the page when a job finishes, so its list shows the new summary.
  const last = useRef<string | undefined>(undefined);
  useEffect(() => {
    const now = job?.status;
    if (last.current && WORKING.includes(last.current) && now && !WORKING.includes(now)) onChanged?.();
    last.current = now;
  }, [job?.status]); // eslint-disable-line react-hooks/exhaustive-deps

  if (loading && !data) return <p className="text-sm text-muted">Checking AI for this call…</p>;
  if (error && !data) return <ErrorNote>The AI details for this call could not be loaded. {error}</ErrorNote>;
  if (!status) return null;

  const mayRun = can('ai.use') && canListen;
  const start = async (kind: 'analyse' | 'transcribe', force: boolean) => {
    setBusy(kind);
    setProblem('');
    try {
      await api.post(`/call-ai/recordings/${recordingId}/${kind}`, { force });
      await reload();
      onChanged?.();
    } catch (e) {
      setProblem((e as Error).message);
    } finally {
      setBusy('');
    }
  };
  const again = () => { if (confirm('Analyse this call again? It uses AI minutes again and replaces the current summary.')) void start('analyse', true); };
  const handled = async (message: string) => { toast(message); await reload(); onChanged?.(); };
  const canManageSummary = can('recording.manage') || can('calls.monitor');
  const saveEditedSummary = async () => {
    setBusy('edit');
    setProblem('');
    try {
      await api.patch(`/call-ai/recordings/${recordingId}`, editDraft);
      setEditing(false);
      toast('AI summary updated');
      await reload();
      onChanged?.();
    } catch (e) {
      setProblem((e as Error).message);
    } finally {
      setBusy('');
    }
  };
  const applyToLead = async () => {
    setBusy('apply');
    setProblem('');
    try {
      const res = await api.post<{ updated_fields: string[] }>(`/call-ai/recordings/${recordingId}/apply-to-lead`, { only_empty: false });
      toast(res.updated_fields?.length ? `Lead updated: ${res.updated_fields.join(', ')}` : 'Lead already matches these details');
      onChanged?.();
    } catch (e) {
      setProblem((e as Error).message);
    } finally {
      setBusy('');
    }
  };

  const a = job?.status === 'done' ? job.analysis : null;
  const re = job?.status === 'done' ? job.real_estate : null;
  const transcript = job?.transcript ?? null;
  const open = (job?.suggestions ?? []).filter((s) => s.status === 'suggested');
  const decided = (job?.suggestions ?? []).filter((s) => s.status !== 'suggested');
  const canAct = user ? !isViewOnly(user.role) : false;
  // The server's "ready" already means: a key is set (or this is demo mode) and analysis is not switched off.
  const canStart = status.ready;
  const limitReached = Boolean(status.usage_today && status.usage_today.limit_minutes > 0 && status.usage_today.audio_minutes >= status.usage_today.limit_minutes);
  const startButtons = (label: string, force: boolean) => (mayRun ? (
    <div className="flex flex-wrap gap-2">
      <Button size="sm" variant="primary" busy={busy === 'analyse'} disabled={!!busy} onClick={() => start('analyse', force)}><Sparkles size={14} />{label}</Button>
      <Button size="sm" variant="ghost" busy={busy === 'transcribe'} disabled={!!busy} onClick={() => start('transcribe', force)}><ScrollText size={14} />Transcript only</Button>
    </div>
  ) : <p className="text-[13px] text-muted">To analyse a call you need permission to use AI and to listen to recordings. Ask an admin.</p>);

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="flex items-center gap-1.5 text-[15px] font-semibold"><Sparkles size={16} className="text-brand-ink" />AI call analysis</h3>
        {(job?.simulated || status.simulated) && <Badge tone="amber">Sample result, demo mode</Badge>}
        {job?.status === 'done' && <Badge tone="green">{job.step === 'transcript_only' ? 'Transcript ready' : 'Analysed'}</Badge>}
        {working && <Badge tone="brand">{job!.status === 'queued' ? 'In queue' : job!.status === 'transcribing' ? 'Transcribing' : 'Analysing'}</Badge>}
        {job?.status === 'failed' && <Badge tone="red">Failed</Badge>}
        {job?.status === 'skipped' && <Badge>Skipped</Badge>}
      </div>

      {/* Honest states: not set up, switched off, nothing run yet. */}
      {!status.ready && <Notice>{status.message || 'AI is not set up.'}{can('settings.manage') ? <> <Link className="underline" to="/settings">Open Settings</Link></> : ' Ask an admin.'}</Notice>}
      {status.ready && limitReached && <Notice>{status.message}</Notice>}

      {working && (job!.status === 'queued' && job!.next_attempt_at
        ? <p className="text-sm text-body" role="status">The AI service had a problem{job!.error ? `: ${job!.error}` : '.'} It will be tried again by itself around {dateTime(job!.next_attempt_at)}. This page updates by itself.</p>
        : <p className="text-sm text-body" role="status">{WORKING_TEXT[job!.status]}</p>)}

      {!job && canStart && (
        <div className="space-y-2">
          <p className="text-sm text-muted">{status.mode === 'auto'
            ? 'This call has not been analysed. New recordings are analysed automatically; you can also start this one now.'
            : 'This call has not been analysed. The recording is sent to the AI service only when someone starts it here.'}</p>
          {startButtons('Analyse this call', false)}
        </div>
      )}

      {job?.status === 'failed' && (
        <div className="space-y-2">
          <ErrorNote>The AI could not finish this call. {job.error}</ErrorNote>
          {canStart && startButtons('Try again', true)}
        </div>
      )}
      {job?.status === 'skipped' && (
        <div className="space-y-2">
          <p className="text-sm text-muted">This call was not analysed automatically. {job.error}</p>
          {canStart && startButtons('Analyse this call', true)}
        </div>
      )}
      {job?.status === 'done' && job.step === 'transcript_only' && !job.analysis && (
        <div className="space-y-2">
          <p className="text-sm text-muted">Only the transcript was made. There is no summary yet.{canStart && mayRun ? ' You can also ask for the summary and suggestions.' : ''}</p>
          {canStart && mayRun && <Button size="sm" variant="primary" busy={busy === 'analyse'} disabled={!!busy} onClick={() => start('analyse', true)}><Sparkles size={14} />Analyse this call</Button>}
        </div>
      )}
      {problem && <ErrorNote>{problem}</ErrorNote>}

      {a && (
        <div className="space-y-3">
          {a.call_quality?.too_short_or_unclear && <Notice>The call was short or unclear, so this summary may be incomplete.</Notice>}
          <div>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-1.5">
                <h4 className="text-[13px] font-semibold text-ink">Summary</h4>
                {job?.edited_by_name ? (
                  <Badge tone="brand">Edited by {job.edited_by_name}</Badge>
                ) : (
                  <Badge>AI-generated</Badge>
                )}
              </div>
              {canManageSummary && canAct && !editing && (
                <Button size="sm" variant="ghost" onClick={() => {
                  setEditDraft({
                    summary: a.summary || '',
                    budget: a.budget || '',
                    location_preference: a.location_preference || '',
                    unit_type: a.unit_type || '',
                    purchase_timeline: a.purchase_timeline || '',
                  });
                  setEditing(true);
                }}>Edit summary</Button>
              )}
            </div>
            {editing ? (
              <div className="mt-2 space-y-2 rounded-xl border border-line bg-surface-2 p-3">
                <Textarea aria-label="Edit AI summary" rows={3} maxLength={600} value={editDraft.summary} onChange={(e) => setEditDraft({ ...editDraft, summary: e.target.value })} />
                <div className="grid gap-2 sm:grid-cols-2">
                  <Input aria-label="Budget" placeholder="Budget (e.g. 85 Lakhs)" value={editDraft.budget} onChange={(e) => setEditDraft({ ...editDraft, budget: e.target.value })} />
                  <Input aria-label="Preferred location" placeholder="Location" value={editDraft.location_preference} onChange={(e) => setEditDraft({ ...editDraft, location_preference: e.target.value })} />
                  <Input aria-label="Unit type / configuration" placeholder="Configuration (e.g. 2 BHK)" value={editDraft.unit_type} onChange={(e) => setEditDraft({ ...editDraft, unit_type: e.target.value })} />
                  <Input aria-label="Buying timeline" placeholder="Buying timeline" value={editDraft.purchase_timeline} onChange={(e) => setEditDraft({ ...editDraft, purchase_timeline: e.target.value })} />
                </div>
                <div className="flex justify-end gap-2">
                  <Button size="sm" onClick={() => setEditing(false)}>Cancel</Button>
                  <Button size="sm" variant="primary" busy={busy === 'edit'} disabled={editDraft.summary.trim().length < 3} onClick={() => void saveEditedSummary()}>Save summary</Button>
                </div>
              </div>
            ) : (
              <p className="mt-0.5 text-sm break-words whitespace-pre-line">{a.summary || 'The AI did not write a summary for this call.'}</p>
            )}
          </div>

          {(a.qualification || a.interest_level || re) && (
            <div className="rounded-xl bg-surface-2 px-3 py-2.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="flex flex-wrap items-center gap-1.5 text-sm">
                  <span className="text-muted">AI suggests:</span>
                  {qualificationLabel(a.qualification) && <Badge tone={qualificationTone(a.qualification)}>{qualificationLabel(a.qualification)}</Badge>}
                  {INTEREST[a.interest_level] && <Badge>{INTEREST[a.interest_level]}</Badge>}
                  {re?.customer_sentiment && <Badge tone={re.customer_sentiment === 'Positive' ? 'green' : re.customer_sentiment === 'Negative' ? 'red' : re.customer_sentiment === 'Concerned' ? 'amber' : 'neutral'}>Sentiment: {re.customer_sentiment}</Badge>}
                  {re?.conversion_probability != null && <Badge tone="brand">Conversion: {re.conversion_probability}%</Badge>}
                </p>
                {canAct && (a.budget || a.location_preference || a.unit_type || a.purchase_timeline || re?.lead_temperature) && (
                  <Button size="sm" variant="ghost" busy={busy === 'apply'} onClick={() => void applyToLead()}><Check size={14} />Update lead fields</Button>
                )}
              </div>
              {a.qualification_reason && <p className="mt-1 text-sm break-words">{a.qualification_reason}</p>}
              <p className="mt-1 text-xs text-muted">AI-generated intelligence. Review before updating verified CRM lead fields.</p>
            </div>
          )}

          <dl className="divide-y divide-line">
            <Fact label="Requirement" value={a.requirement} />
            {re?.property_type && <Fact label="Property type" value={[re.property_type, re.transaction_type && `(${re.transaction_type})`].filter(Boolean).join(' ')} />}
            <Fact label="Project" value={a.project_discussed} />
            <Fact label="Budget" value={a.budget} />
            <Fact label="Location" value={a.location_preference} />
            <Fact label="Configuration" value={a.unit_type} />
            {re?.carpet_area && <Fact label="Carpet area" value={re.carpet_area} />}
            {re?.possession_timeline && <Fact label="Possession" value={re.possession_timeline} />}
            <Fact label="Buying timeline" value={a.purchase_timeline} />
            {re?.loan_required && <Fact label="Loan requirement" value={re.loan_required} />}
            {re?.site_visit_interest && <Fact label="Site visit" value={re.site_visit_interest} />}
          </dl>

          {!!re?.customer_questions?.length && (
            <Bullets title="Questions asked by customer" items={re.customer_questions} />
          )}

          {re?.agent_performance && (
            <div className="rounded-xl border border-line p-3 text-sm">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h4 className="text-[13px] font-semibold text-ink">Agent performance insights</h4>
                <Badge tone={re.agent_performance.score >= 80 ? 'green' : re.agent_performance.score >= 60 ? 'amber' : 'red'}>
                  Score: {re.agent_performance.score}/100 · Talk ratio: {re.agent_performance.talk_ratio_agent_percent}% agent
                </Badge>
              </div>
              <p className="mt-1 text-[13px] text-body">
                {[re.agent_performance.greeting_and_rapport, re.agent_performance.objection_handling, re.agent_performance.next_step_clarity].filter(Boolean).join(' · ')}
              </p>
              {re.agent_performance.coaching_note && <p className="mt-1 text-xs text-muted">Coaching tip: {re.agent_performance.coaching_note}</p>}
            </div>
          )}

          {!!a.objections?.length && (
            <div>
              <h4 className="text-[13px] font-semibold text-ink">Objections</h4>
              <ul className="mt-1 space-y-1.5">
                {a.objections.map((o, i) => (
                  <li key={i} className="text-sm">
                    <Badge tone="amber">{objectionLabel(o.type)}</Badge>
                    {o.detail && <span className="ml-1.5 break-words">{o.detail}</span>}
                    {o.quote && <span className="mt-0.5 block border-l-2 border-line pl-2 text-[13px] break-words text-muted">"{o.quote}"</span>}
                  </li>
                ))}
              </ul>
            </div>
          )}

          <Bullets title="Next actions" items={[
            ...(a.next_steps ?? []),
            a.follow_up?.next_action && !(a.next_steps ?? []).includes(a.follow_up.next_action) ? a.follow_up.next_action : '',
          ]} />
          {a.follow_up && (a.follow_up.callback_text || a.follow_up.callback_at || a.follow_up.site_visit_requested || a.follow_up.whatsapp_requested) && (
            <div>
              <h4 className="text-[13px] font-semibold text-ink">What the customer asked for</h4>
              <ul className="mt-0.5 list-disc space-y-0.5 pl-5 text-sm">
                {(a.follow_up.callback_text || a.follow_up.callback_at) && <li className="break-words">Call back: {a.follow_up.callback_text || a.follow_up.callback_at.replace('T', ' at ')}</li>}
                {a.follow_up.site_visit_requested && <li className="break-words">Site visit{a.follow_up.site_visit_when ? `: ${a.follow_up.site_visit_when}` : ''}</li>}
                {a.follow_up.whatsapp_requested && <li>Details on WhatsApp</li>}
              </ul>
            </div>
          )}
          <Bullets title="Documents to send" items={a.follow_up?.documents_to_send} />
          <Bullets title="Payment or booking questions" items={a.follow_up?.payment_questions} />
          {!!a.tags?.length && <p className="flex flex-wrap gap-1.5">{a.tags.map((t) => <Badge key={t}>{t}</Badge>)}</p>}
        </div>
      )}

      {/* Suggestions wait here until a person approves or dismisses each one. */}
      {!!open.length && (
        <div>
          <h4 className="text-[13px] font-semibold text-ink">Suggested by AI, waiting for you</h4>
          <ul className="mt-1.5 space-y-2">
            {open.map((s) => (s.kind === 'task'
              ? <TaskSuggestion key={s.id} s={s} canAct={canAct} onDone={handled} />
              : <WhatsAppSuggestion key={s.id} s={s} leadId={leadId} canAct={canAct} onDone={handled} />))}
          </ul>
        </div>
      )}
      {!!decided.length && (
        <ul className="space-y-0.5 text-xs text-muted">
          {decided.map((s) => (
            <li key={s.id}>
              {s.kind === 'task' ? `Follow-up "${s.payload.type ?? ''}"` : 'WhatsApp message'}
              {s.status === 'approved' ? (s.kind === 'task' ? ' created' : ' sent') : ' dismissed'}
              {s.decided_by_name ? ` by ${s.decided_by_name}` : ''}{s.decided_at ? `, ${dateTime(s.decided_at)}` : ''}
            </li>
          ))}
        </ul>
      )}

      {/* Transcript: only for people who may listen to the recording. */}
      {job?.has_transcript && (
        <div>
          {!canListen || !transcript ? <p className="text-[13px] text-muted">A transcript exists. Ask an admin for permission to listen to recordings to read it.</p> : (
            <>
              <div className="flex flex-wrap items-center gap-2">
                <Button size="sm" aria-expanded={showTranscript} onClick={() => setShowTranscript(!showTranscript)}><ScrollText size={14} />{showTranscript ? 'Hide transcript' : 'Show transcript'}</Button>
                {showTranscript && !!transcript.english && <Button size="sm" variant="ghost" aria-pressed={english} onClick={() => setEnglish(!english)}>{english ? 'Show as spoken' : 'Show in English'}</Button>}
                {showTranscript && <span className="text-xs text-muted">Spoken in: {LANGUAGE_NAMES[transcript.language] ?? transcript.language}</span>}
              </div>
              {showTranscript && (english
                ? <p className="scroll-thin mt-2 max-h-80 overflow-y-auto rounded-xl border border-line p-3 text-sm break-words whitespace-pre-line">{transcript.english}</p>
                : (
                  <ol className="scroll-thin mt-2 max-h-80 space-y-1.5 overflow-y-auto rounded-xl border border-line p-3">
                    {!transcript.segments?.length && <li className="text-sm text-muted">The transcript is empty. Nobody may have spoken on this recording.</li>}
                    {transcript.segments?.map((seg, i) => (
                      <li key={i} className="flex gap-2 text-sm">
                        {onSeek
                          ? <button type="button" className="h-fit shrink-0 rounded-md px-1 text-xs text-brand-ink tabular-nums hover:bg-surface-2" title="Play from here" aria-label={`Play from ${clock(seg.start_seconds)}`} onClick={() => onSeek(seg.start_seconds)}>{clock(seg.start_seconds)}</button>
                          : <span className="shrink-0 px-1 text-xs text-muted tabular-nums">{clock(seg.start_seconds)}</span>}
                        <p className="min-w-0 flex-1 break-words"><b className={cx('font-medium', seg.speaker === 'agent' ? 'text-brand-ink' : 'text-ink')}>{SPEAKERS[seg.speaker] ?? 'Speaker'}:</b> {seg.text}</p>
                      </li>
                    ))}
                  </ol>
                ))}
            </>
          )}
        </div>
      )}

      {job?.status === 'done' && (
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-muted">
          <span>
            {job.simulated ? 'Sample result, not from a real AI service' : `Made by AI${PROVIDER_NAMES[job.providers?.analyse?.provider || job.providers?.transcribe?.provider || ''] ? ` (${PROVIDER_NAMES[job.providers?.analyse?.provider || job.providers?.transcribe?.provider || '']})` : ''}`}
            {job.completed_at ? `, ${dateTime(job.completed_at)}` : ''}{job.requested_by_name ? `, started by ${job.requested_by_name}` : ''}. AI can make mistakes: check against the recording.
          </span>
          {canStart && mayRun && job.analysis && <button type="button" className="underline hover:text-ink" disabled={!!busy} onClick={again}>Analyse again</button>}
          {can('calls.delete') && <button type="button" className="text-red-700 underline hover:text-red-800 dark:text-red-400" disabled={!!busy} onClick={() => void del.ai(recordingId)}>Delete AI results</button>}
        </div>
      )}
    </div>
  );
}
