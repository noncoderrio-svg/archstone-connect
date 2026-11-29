// Pieces shared by the tabs of the Calls and Recordings section: the address-bar state,
// the filter bar, small formatters and the list furniture (loading, error, pages).
import { AlertTriangle, Check, ChevronLeft, ChevronRight, CircleDashed, Clock, Loader2, PhoneIncoming, PhoneMissed, PhoneOff, PhoneOutgoing, Phone, Play, RefreshCw, Sparkles } from 'lucide-react';
import { createContext, useCallback, useContext, useEffect, useRef, type ReactNode } from 'react';
import { useSearchParams } from 'react-router-dom';
import { SOURCES } from '../../../../shared/domain.ts';
import { DatePill, FilterBar, FilterPill, SearchBox, toOptions, type Option } from '../../components/Filters.tsx';
import { Badge, Button, ErrorNote, Skeleton, Switch, cx } from '../../components/ui.tsx';
import { dateTime, prettyPhone } from '../../lib/format.ts';

// ---------- Shapes the server sends (docs/CALL-MODULE-PLAN.md section 5.3) ----------
export interface RecordingRef { ref: string; id: number; parked: boolean; play_url: string; flagged: boolean }
export interface CallRow {
  key: string; phone_call_id: number; call_id: number | null;
  type: string; direction: string; status: string;
  started_at: string; duration_seconds: number;
  employee: { id: number; name: string }; device: { id: number; name: string } | null;
  number: string; number_masked: boolean; sim_id: string; match_method: string; recording_status: string;
  note: string; tags: string[];
  match_status: 'matched' | 'ambiguous' | 'unmatched'; contact_kind: string; contact_label: string;
  lead: { id: number; name: string; project_name: string; source: string } | null; lead_hidden?: boolean;
  recording: RecordingRef | null;
  ai: { status: string; summary: string; qualification: string } | null;
  dismissed: boolean; dismiss_reason: string;
  needs_callback?: boolean;
  callback_task_id?: number | null;
}
export interface Candidate { id: number; name: string; phone: string; stage: string; owner_name: string; project_name: string; why: string }
export interface QueueRow extends CallRow { candidates: Candidate[]; same_number_calls: number }
export interface RecordingRow {
  ref: string; id: number; parked: boolean; play_url: string;
  lead: { id: number; name: string } | null; employee: { id: number; name: string } | null; device: { id: number; name: string } | null;
  number: string; number_masked: boolean; recorded_at: string | null; created_at: string;
  duration_seconds: number | null; size: number; mime: string; source: string; original_filename: string;
  phone_call_id: number | null; type: string | null; match_status: string;
  flagged: boolean; flag_reason: string; flagged_by_name: string; flagged_at: string | null;
  ai: { status: string; summary: string; qualification: string } | null; simulated: boolean;
}

/** What the sticky player needs to know about the recording it is playing. */
export interface PlayItem {
  ref: string; id: number; parked: boolean; play_url: string;
  title: string; subtitle: string;
  lead: { id: number; name: string } | null;
  phone_call_id: number | null; number: string;
  duration_seconds: number | null;
  flagged: boolean; flag_reason: string;
}

/**
 * The one player for the whole section, so a recording keeps playing while the person changes tab.
 * `changed` makes every open list load again. Pass the call when it was linked, unlinked or set aside,
 * so a player still holding that call's old recording address is closed.
 */
export interface ChangedCall { phone_call_id: number; number?: string }
export const PlayerCtx = createContext<{ current: PlayItem | null; play: (item: PlayItem) => void; stamp: number; changed: (call?: ChangedCall) => void; stop: () => void }>({
  current: null, play: () => undefined, stamp: 0, changed: () => undefined, stop: () => undefined,
});
export const usePlayer = () => useContext(PlayerCtx);

export interface Lookups { employees: Option[]; teams: Option[]; projects: Option[] }

// ---------- Address-bar state ----------
export type TabKey = 'overview' | 'calls' | 'recordings' | 'queue' | 'phones' | 'access' | 'trash';
/** Filters that mean the same thing on every tab, so they stay when the person changes tab. */
export const SHARED_KEYS = ['date', 'from', 'to', 'employee', 'team', 'project', 'source'] as const;

export interface CallParams {
  get: (key: string) => string;
  /** Changes values in the address. Any change goes back to page 1 unless it sets the page itself. */
  set: (patch: Record<string, string>, options?: { push?: boolean }) => void;
  /** Opens another tab, keeping only the shared filters plus what is passed in. */
  go: (tab: TabKey, patch?: Record<string, string>) => void;
  /** Takes every filter off a tab, the shared ones too. Only what is passed in is kept. */
  reset: (tab: TabKey, keep?: Record<string, string>) => void;
}

export function useCallParams(): CallParams {
  const [params, setParams] = useSearchParams();
  const get = useCallback((key: string) => params.get(key) ?? '', [params]);
  const set = useCallback((patch: Record<string, string>, options: { push?: boolean } = {}) => {
    setParams((current) => {
      const next = new URLSearchParams(current);
      if (!('page' in patch)) next.delete('page');
      for (const [k, v] of Object.entries(patch)) {
        if (v) next.set(k, v); else next.delete(k);
      }
      return next;
    }, { replace: !options.push });
  }, [setParams]);
  const go = useCallback((tab: TabKey, patch: Record<string, string> = {}) => {
    setParams((current) => {
      const next = new URLSearchParams();
      next.set('tab', tab);
      for (const k of SHARED_KEYS) { const v = current.get(k); if (v) next.set(k, v); }
      for (const [k, v] of Object.entries(patch)) {
        if (v) next.set(k, v); else next.delete(k);
      }
      return next;
    });
  }, [setParams]);
  const reset = useCallback((tab: TabKey, keep: Record<string, string> = {}) => {
    const next = new URLSearchParams({ tab });
    for (const [k, v] of Object.entries(keep)) if (v) next.set(k, v);
    setParams(next, { replace: true });
  }, [setParams]);
  return { get, set, go, reset };
}

// ---------- Dates ----------
// The office works on Indian days. The server reads a plain day (YYYY-MM-DD) as that whole day in India.
const IST = 330 * 60000;
const dayText = (d: Date) => d.toISOString().slice(0, 10);

export function dayRange(preset: string, from: string, to: string): { from: string; to: string } {
  const now = new Date(Date.now() + IST);
  const y = now.getUTCFullYear();
  const m = now.getUTCMonth();
  const d = now.getUTCDate();
  const day = (offset: number) => dayText(new Date(Date.UTC(y, m, d + offset)));
  switch (preset) {
    case 'today': return { from: day(0), to: day(0) };
    case 'yesterday': return { from: day(-1), to: day(-1) };
    case 'last_7': return { from: day(-6), to: day(0) };
    case 'last_30': return { from: day(-29), to: day(0) };
    case 'last_90': return { from: day(-89), to: day(0) };
    case 'this_month': return { from: dayText(new Date(Date.UTC(y, m, 1))), to: day(0) };
    case 'last_month': return { from: dayText(new Date(Date.UTC(y, m - 1, 1))), to: dayText(new Date(Date.UTC(y, m, 0))) };
    case 'custom': return { from, to };
    default: return { from: '', to: '' };
  }
}

/** The date choice in force: what the address says, or the tab's own starting point. */
export const dateChoice = (p: CallParams, todayDefault: boolean) => p.get('date') || (todayDefault ? 'today' : 'all');
/** True when the person picked dates other than the ones the tab starts with. */
export const dateFiltered = (p: CallParams, todayDefault: boolean) => dateChoice(p, todayDefault) !== (todayDefault ? 'today' : 'all');

const DATE_WORDS: Record<string, string> = {
  today: 'today', yesterday: 'yesterday', last_7: 'in the last 7 days', last_30: 'in the last 30 days', last_90: 'in the last 90 days',
  this_month: 'this month', last_month: 'last month', custom: 'in the chosen dates', all: 'in all time',
};
export const dateWords = (choice: string) => DATE_WORDS[choice] ?? '';

/**
 * The query for a list endpoint. `todayDefault` is for the endpoints that show today when no dates are sent
 * (overview, employees, call list): there "all time" has to be asked for with an early start date.
 */
export function apiQuery(p: CallParams, options: { todayDefault: boolean; keys: readonly string[]; extra?: Record<string, string>; paged?: boolean }) {
  const q = new URLSearchParams();
  const choice = dateChoice(p, options.todayDefault);
  const range = dayRange(choice, p.get('from'), p.get('to'));
  const from = range.from || (options.todayDefault && (choice === 'all' || choice === 'custom') ? '2000-01-01' : '');
  if (from) q.set('from', from);
  if (range.to) q.set('to', range.to);
  for (const k of options.keys) { const v = p.get(k); if (v) q.set(k, v); }
  for (const [k, v] of Object.entries(options.extra ?? {})) if (v) q.set(k, v);
  if (options.paged) {
    q.set('page', p.get('page') || '1');
    q.set('page_size', String(PAGE_SIZE));
  }
  return q.toString();
}
export const PAGE_SIZE = 25;

// ---------- Filter bar ----------
export type FilterName = 'employee' | 'team' | 'project' | 'source' | 'type' | 'status' | 'recording' | 'match' | 'min_duration';
const TYPE_OPTIONS: Option[] = [
  { value: 'incoming', label: 'Incoming' }, { value: 'outgoing', label: 'Outgoing' }, { value: 'missed', label: 'Missed' }, { value: 'rejected', label: 'Rejected' },
];
const STATUS_OPTIONS: Option[] = [{ value: 'answered', label: 'Answered' }, { value: 'not_answered', label: 'Not answered' }];
const RECORDING_OPTIONS: Option[] = [
  { value: 'with', label: 'Has a recording' }, { value: 'captured', label: 'Recorded (incl. still on the phone)' }, { value: 'without', label: 'No recording' }, { value: 'parked', label: 'Recording not linked yet' }, { value: 'flagged', label: 'Flagged' },
];
const MATCH_OPTIONS: Option[] = [
  { value: 'matched', label: 'On a lead' }, { value: 'unmatched', label: 'No lead found' }, { value: 'ambiguous', label: 'More than one lead' },
];
const DURATION_OPTIONS: Option[] = [
  { value: '30', label: '30 seconds+' }, { value: '60', label: '1 minute+' }, { value: '180', label: '3 minutes+' }, { value: '300', label: '5 minutes+' }, { value: '600', label: '10 minutes+' },
];

export function CallFilterBar({ p, lookups, show, todayDefault, shown, noun, searchPlaceholder, unplacedOnly, children }: {
  p: CallParams; lookups: Lookups; show: FilterName[]; todayDefault: boolean; shown?: number; noun?: string; searchPlaceholder?: string;
  /** The review queue never holds a call that is on a lead, so it does not offer that choice. */
  unplacedOnly?: boolean; children?: ReactNode;
}) {
  const choice = dateChoice(p, todayDefault);
  const keys = [...show, ...(searchPlaceholder ? ['q'] : [])];
  const activeCount = keys.filter((k) => p.get(k)).length;
  const clear = () => p.set({ ...Object.fromEntries(keys.map((k) => [k, ''])), date: '', from: '', to: '' });
  const pill = (name: FilterName, label: string, options: Option[]) => show.includes(name) && (options.length > 0 || p.get(name)) && (
    <FilterPill label={label} value={p.get(name)} options={options} onChange={(v) => p.set({ [name]: v })} />
  );
  return (
    <FilterBar
      search={searchPlaceholder ? <SearchBox label="Search" placeholder={searchPlaceholder} value={p.get('q')} onChange={(v) => p.set({ q: v })} /> : undefined}
      activeCount={activeCount + (dateFiltered(p, todayDefault) ? 1 : 0)} onClear={clear} shown={shown} noun={noun}
    >
      {/* "All time" has to be written in the address only on the tabs that start with today. */}
      <DatePill preset={choice === 'all' ? '' : choice} from={p.get('from')} to={p.get('to')}
        onChange={(preset, from, to) => p.set({ date: preset || (todayDefault ? 'all' : ''), from, to })} />
      {pill('employee', 'Employee', lookups.employees)}
      {pill('team', 'Team', lookups.teams)}
      {pill('project', 'Project', lookups.projects)}
      {pill('source', 'Lead source', toOptions(SOURCES))}
      {pill('type', 'Call type', TYPE_OPTIONS)}
      {pill('status', 'Call status', STATUS_OPTIONS)}
      {pill('recording', 'Recording', RECORDING_OPTIONS)}
      {pill('match', 'Lead match', unplacedOnly ? MATCH_OPTIONS.filter((o) => o.value !== 'matched') : MATCH_OPTIONS)}
      {pill('min_duration', 'Duration', DURATION_OPTIONS)}
      {children}
    </FilterBar>
  );
}

// ---------- Words and numbers ----------
/** "45s", "3m 12s", "1h 05m". */
export function callLength(seconds?: number | null) {
  const s = Math.max(0, Math.round(seconds ?? 0));
  if (s < 60) return `${s}s`;
  if (s < 3600) return `${Math.floor(s / 60)}m ${s % 60}s`;
  return `${Math.floor(s / 3600)}h ${String(Math.floor((s % 3600) / 60)).padStart(2, '0')}m`;
}

/** "4:07" for the player clock. */
export function clock(seconds: number) {
  const s = Math.max(0, Math.floor(seconds));
  const m = Math.floor(s / 60);
  return m >= 60 ? `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}` : `${m}:${String(s % 60).padStart(2, '0')}`;
}

export function fileSize(bytes?: number | null) {
  const b = bytes ?? 0;
  if (b < 1024) return `${b} B`;
  if (b < 1024 * 1024) return `${(b / 1024).toFixed(0)} KB`;
  if (b < 1024 ** 3) return `${(b / 1024 / 1024).toFixed(1)} MB`;
  return `${(b / 1024 ** 3).toFixed(2)} GB`;
}

export function callLabel(type: string, status: string) {
  if (type === 'missed') return 'Missed';
  if (type === 'rejected') return 'Rejected';
  if (type === 'incoming') return 'Incoming';
  if (type === 'outgoing') return status === 'answered' ? 'Outgoing' : 'Outgoing, not answered';
  return 'Call';
}

export function CallIcon({ type, status, size = 16 }: { type: string; status: string; size?: number }) {
  if (type === 'missed') return <PhoneMissed size={size} className="shrink-0 text-red-700 dark:text-red-400" />;
  if (type === 'rejected') return <PhoneOff size={size} className="shrink-0 text-red-700 dark:text-red-400" />;
  if (type === 'incoming') return <PhoneIncoming size={size} className="shrink-0 text-emerald-700 dark:text-emerald-400" />;
  if (type === 'outgoing') return <PhoneOutgoing size={size} className={cx('shrink-0', status === 'answered' ? 'text-brand-ink' : 'text-muted')} />;
  return <Phone size={size} className="shrink-0 text-muted" />;
}

export const numberText = (number: string) => (number ? prettyPhone(number) : 'Hidden number');

const CONTACT_WORDS: Record<string, string> = { partner: 'Channel partner', staff: 'Staff member', ignored: 'On the ignore list', hidden: 'Hidden number' };
export const contactWords = (kind: string, label: string) => (kind ? `${CONTACT_WORDS[kind] ?? kind}${label ? `: ${label}` : ''}` : '');

export function MatchBadge({ call }: { call: Pick<CallRow, 'match_status' | 'dismissed' | 'contact_kind'> }) {
  if (call.dismissed) return <Badge>Set aside</Badge>;
  if (call.match_status === 'matched') return <Badge tone="green">On a lead</Badge>;
  if (call.match_status === 'ambiguous') return <Badge tone="amber">More than one lead</Badge>;
  return call.contact_kind ? <Badge>Not a lead</Badge> : <Badge tone="amber">No lead found</Badge>;
}

const RECORDING_ICON: Record<string, ReactNode> = {
  uploaded: <Check size={11} />, pending: <Clock size={11} />, parked: <AlertTriangle size={11} />,
};
const RECORDING_WORDS: Record<string, [string, 'neutral' | 'green' | 'amber' | 'red']> = {
  none: ['No recording', 'neutral'], pending: ['Recording still on the phone', 'amber'], uploaded: ['Recorded', 'green'],
  parked: ['Recording not linked yet', 'amber'], deleted: ['Recording deleted', 'neutral'],
};
export function RecordingBadge({ status }: { status: string }) {
  const [text, tone] = RECORDING_WORDS[status] ?? [status, 'neutral'];
  return <Badge tone={tone}>{RECORDING_ICON[status]}{text}</Badge>;
}

const AI_ICON: Record<string, ReactNode> = {
  queued: <CircleDashed size={11} />, transcribing: <Loader2 size={11} className="animate-spin" />, analysing: <Loader2 size={11} className="animate-spin" />,
  done: <Sparkles size={11} />, failed: <AlertTriangle size={11} />,
};
const AI_WORDS: Record<string, [string, 'neutral' | 'green' | 'amber' | 'red' | 'brand']> = {
  queued: ['AI waiting', 'neutral'], transcribing: ['AI listening', 'brand'], analysing: ['AI reading', 'brand'],
  done: ['AI summary ready', 'green'], failed: ['AI failed', 'red'], skipped: ['AI skipped', 'neutral'],
};
export function AiBadge({ status }: { status?: string | null }) {
  if (!status) return null;
  const [text, tone] = AI_WORDS[status] ?? [status, 'neutral'];
  return <Badge tone={tone}>{AI_ICON[status]}{text}</Badge>;
}

// ---------- List furniture ----------
export const ListLoading = ({ rows = 5 }: { rows?: number }) => <div className="p-4"><Skeleton kind="list" rows={rows} /></div>;

export function LoadError({ error, onRetry }: { error: string; onRetry: () => void }) {
  return <div className="p-4"><ErrorNote onRetry={onRetry}>{error || 'Something went wrong. Please try again.'}</ErrorNote></div>;
}

export function Pager({ p, total }: { p: CallParams; total: number }) {
  const page = Math.max(1, Number(p.get('page')) || 1);
  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));
  if (pages <= 1) return null;
  return (
    <nav className="flex items-center justify-between gap-3 border-t border-line px-4 py-2.5" aria-label="Pages">
      <Button size="sm" disabled={page <= 1} onClick={() => p.set({ page: String(page - 1) })}><ChevronLeft size={15} />Previous</Button>
      <span className="text-[13px] text-muted tabular-nums">Page {page} of {pages}</span>
      <Button size="sm" disabled={page >= pages} onClick={() => p.set({ page: String(page + 1) })}>Next<ChevronRight size={15} /></Button>
    </nav>
  );
}

/** An on/off switch in the same style as Settings. */
export function Toggle({ checked, onChange, label, disabled }: { checked: boolean; onChange: (next: boolean) => void; label: string; disabled?: boolean }) {
  return <Switch checked={checked} onChange={onChange} label={label} disabled={disabled} />;
}

/** Numbered steps shown where there is nothing to list yet. */
export function SetupSteps({ steps }: { steps: ReactNode[] }) {
  return (
    <ol className="mx-auto mt-4 max-w-md space-y-2 text-left text-sm text-body">
      {steps.map((st, i) => (
        <li key={i} className="flex gap-3 rounded-xl bg-surface-2 px-3 py-2.5">
          <span className="num grid size-6 shrink-0 place-items-center rounded-full bg-brand-soft text-xs font-semibold text-brand-ink" aria-hidden="true">{i + 1}</span>
          <span className="min-w-0">{st}</span>
        </li>
      ))}
    </ol>
  );
}

// ---------- Handing a recording to the player ----------
export function playFromCall(c: CallRow): PlayItem | null {
  if (!c.recording) return null;
  return {
    ref: c.recording.ref, id: c.recording.id, parked: c.recording.parked, play_url: c.recording.play_url,
    title: c.lead?.name ?? numberText(c.number),
    subtitle: `${callLabel(c.type, c.status)} · ${c.employee.name} · ${dateTime(c.started_at)}`,
    lead: c.lead ? { id: c.lead.id, name: c.lead.name } : null,
    phone_call_id: c.phone_call_id, number: c.number,
    duration_seconds: c.duration_seconds || null, flagged: c.recording.flagged, flag_reason: '',
  };
}

export function playFromRecording(r: RecordingRow): PlayItem {
  return {
    ref: r.ref, id: r.id, parked: r.parked, play_url: r.play_url,
    title: r.lead?.name ?? (r.number ? numberText(r.number) : 'Recording not linked to a lead'),
    subtitle: [r.type ? callLabel(r.type, 'answered') : '', r.employee?.name ?? '', dateTime(r.recorded_at ?? r.created_at)].filter(Boolean).join(' · '),
    lead: r.lead, phone_call_id: r.phone_call_id, number: r.number,
    duration_seconds: r.duration_seconds, flagged: r.flagged, flag_reason: r.flag_reason,
  };
}

/** Play button for one row. Shows nothing when this person may not listen. */
export function PlayButton({ item, canListen }: { item: PlayItem | null; canListen: boolean }) {
  const { current, play } = usePlayer();
  if (!item || !canListen) return null;
  const on = current?.ref === item.ref;
  return (
    <Button size="sm" variant={on ? 'primary' : 'secondary'} aria-pressed={on} onClick={() => play(item)}>
      <Play size={14} />{on ? 'In the player' : 'Play'}
    </Button>
  );
}

/** Loads the list again whenever something in the section changed (a link, a flag, a delete). */
export function useReloadOnChange(reload: () => unknown) {
  const { stamp } = usePlayer();
  const latest = useRef(reload);
  latest.current = reload;
  const seen = useRef(stamp);
  useEffect(() => {
    if (seen.current === stamp) return;
    seen.current = stamp;
    void latest.current();
  }, [stamp]);
}
