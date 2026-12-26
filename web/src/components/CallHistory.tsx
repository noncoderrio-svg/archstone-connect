import {
  CalendarClock, Flag, Mic, MicOff, Phone, PhoneIncoming, PhoneMissed, PhoneOff, PhoneOutgoing, Plus, SlidersHorizontal, Sparkles, Tag, Trash2, UploadCloud, X,
} from 'lucide-react';
import { useRef, useState, type ReactNode } from 'react';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { useCallDelete } from '../pages/calls/Delete.tsx';
import { dateTime, isOverdue, prettyPhone, timeOnly } from '../lib/format.ts';
import { CallAiPanel, CallPlayer, callLength, callStatusLabel, qualificationLabel, qualificationTone } from './CallPlayer.tsx';
import { CountTabs, SearchBox } from './Filters.tsx';
import { Badge, Button, Card, CardHeader, Empty, ErrorNote, IconButton, Input, Menu, Modal, Select, Skeleton, Textarea, cx, useAction, useToast } from './ui.tsx';

export interface CallItem {
  key: string;
  phone_call_id: number | null;
  call_id: number | null;
  source: 'phone' | 'office_line' | 'crm';
  direction: 'incoming' | 'outgoing' | 'unknown';
  type: string;
  status: 'answered' | 'missed' | 'rejected' | 'not_answered' | 'dialling' | 'unknown';
  started_at: string;
  duration_seconds: number;
  duration_exact: boolean;
  employee: { id: number; name: string };
  device: { id: number; name: string } | null;
  number: string;
  number_masked: boolean;
  sim_id: string;
  match_method: string;
  simulated: boolean;
  recording_status: 'none' | 'pending' | 'uploaded' | 'deleted' | 'office_line' | string;
  recording: { id: number; play_url: string; duration_seconds: number | null; size: number; mime: string; simulated: boolean; flagged: boolean; flag_reason: string; can_play?: boolean } | null;
  ai: { status: string; summary: string; qualification: string; interest_level: string; objections: string[]; has_transcript: boolean; open_suggestions: number; simulated: boolean; error: string } | null;
  note: string;
  tags: string[];
  editable: boolean;
}
export interface Can { listen: boolean; download: boolean; manage: boolean; edit: boolean }
export interface LeadCalls {
  rows: CallItem[];
  total: number;
  page: number;
  page_size: number;
  next_follow_up: { id: number; type: string; due_at: string } | null;
  counts: { total: number; incoming: number; outgoing: number; missed: number; answered: number; recorded: number; talk_seconds: number };
  other_numbers: { id: number; phone: string; label: string; source: string }[];
  can: Can;
}

/** The server says it for each recording. A server that does not say it yet gives one answer for all of them. */
export const mayPlay = (c: CallItem, can: Can) => c.recording?.can_play ?? can.listen;

const PAGE_SIZE = 100;
const SOURCES: Record<string, string> = { phone: 'Company phone', office_line: 'Office line', crm: 'CRM Call button (the phone has not reported this call)' };
const MATCHED_BY: Record<string, string> = {
  crm_call: 'Started from the CRM Call button', exact: 'The number is this lead\'s number', merged_number: 'The number belonged to a lead merged into this one',
  alternate: 'The number is one of this lead\'s other numbers', late: 'Matched later, when the number was added', manual: 'Linked by a person',
};
/** [recording status, upload status] in plain words. */
const RECORDING: Record<string, [string, string]> = {
  none: ['No recording', 'Nothing to upload'],
  pending: ['Recorded on the phone', 'Waiting for the phone to upload it'],
  uploaded: ['Recorded', 'Uploaded to the CRM'],
  deleted: ['Recording deleted', 'Removed from the CRM'],
  office_line: ['Recorded on the office line', 'Kept by the office line service'],
};
const AI_WORKING = ['queued', 'transcribing', 'analysing'];

const TZ = 'Asia/Kolkata';
const asDate = (s: string) => new Date(s.includes('T') ? s : `${s.replace(' ', 'T')}Z`);
const dayKey = (d: Date) => d.toLocaleDateString('en-CA', { timeZone: TZ });
function dayLabel(s: string) {
  const d = asDate(s);
  const key = dayKey(d);
  if (key === dayKey(new Date())) return 'Today';
  if (key === dayKey(new Date(Date.now() - 86400000))) return 'Yesterday';
  return d.toLocaleDateString('en-IN', { timeZone: TZ, weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
}
const megabytes = (bytes: number) => (bytes >= 1048576 ? `${(bytes / 1048576).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`);

export function CallIcon({ c, size = 15 }: { c: CallItem; size?: number }) {
  if (c.status === 'missed') return <PhoneMissed size={size} />;
  if (c.status === 'rejected') return <PhoneOff size={size} />;
  if (c.direction === 'incoming') return <PhoneIncoming size={size} />;
  if (c.direction === 'outgoing') return <PhoneOutgoing size={size} />;
  return <Phone size={size} />;
}
export const iconTone = (c: CallItem) => (c.status === 'missed' || c.status === 'rejected'
  ? 'bg-danger-soft text-danger-ink'
  : c.status === 'answered' ? 'bg-ok-soft text-ok-ink' : 'bg-surface-2 text-muted');

export function RecordingBadge({ c }: { c: CallItem }) {
  if (c.recording_status === 'uploaded' || c.recording_status === 'office_line') return <Badge tone="green"><Mic size={12} />Recorded</Badge>;
  if (c.recording_status === 'pending') return <Badge tone="amber"><UploadCloud size={12} />Waiting for upload</Badge>;
  if (c.recording_status === 'deleted') return <Badge><MicOff size={12} />Recording deleted</Badge>;
  if (c.status === 'dialling') return null;
  return <Badge><MicOff size={12} />No recording</Badge>;
}

export function AiBadge({ ai }: { ai: CallItem['ai'] }) {
  if (!ai) return null;
  if (AI_WORKING.includes(ai.status)) return <Badge tone="brand"><Sparkles size={12} />{ai.status === 'transcribing' ? 'Transcribing' : ai.status === 'analysing' ? 'AI analysing' : 'In AI queue'}</Badge>;
  if (ai.status === 'failed') return <Badge tone="red"><Sparkles size={12} />AI failed</Badge>;
  if (ai.status !== 'done') return null;
  const label = qualificationLabel(ai.qualification);
  if (label) return <Badge tone={qualificationTone(ai.qualification)}><Sparkles size={12} />AI: {label}</Badge>;
  return <Badge><Sparkles size={12} />{ai.summary ? 'AI summary' : 'Transcript'}</Badge>;
}

const Row = ({ label, children }: { label: string; children: ReactNode }) => (
  <div className="flex gap-3 py-1.5 text-sm"><dt className="w-32 shrink-0 text-muted">{label}</dt><dd className="min-w-0 flex-1 break-words text-ink">{children}</dd></div>
);

/** The note and tags the team keeps on one call. */
function NoteEditor({ c, onSaved }: { c: CallItem; onSaved: () => void }) {
  const [note, setNote] = useState(c.note);
  const [tags, setTags] = useState<string[]>(c.tags);
  const [draft, setDraft] = useState('');
  const { busy, run } = useAction();
  const dirty = note.trim() !== c.note || tags.join('|') !== c.tags.join('|') || Boolean(draft.trim());
  const withDraft = () => [...new Set([...tags, ...draft.split(',').map((t) => t.trim().slice(0, 30)).filter(Boolean)])].slice(0, 8);
  const addDraft = () => { setTags(withDraft()); setDraft(''); };
  const save = async () => {
    const next = withDraft();
    if (await run(() => api.patch(`/phone-calls/${c.phone_call_id}`, { note: note.trim(), tags: next }), 'Call notes saved')) { setTags(next); setDraft(''); onSaved(); }
  };
  return (
    <div>
      <h3 className="text-[15px] font-semibold">Notes and tags</h3>
      <Textarea aria-label="Call notes" className="mt-1.5" rows={3} maxLength={1000} placeholder="What was said, and what to do next" value={note} onChange={(e) => setNote(e.target.value)} />
      <div className="mt-2 flex flex-wrap items-center gap-1.5">
        {tags.map((t) => (
          <span key={t} className="inline-flex items-center gap-1 rounded-full border border-line bg-surface-2 py-0.5 pr-1 pl-2 text-xs font-medium text-body">
            <Tag size={11} />{t}
            <button type="button" aria-label={`Remove tag ${t}`} className="flex size-5 items-center justify-center rounded-full hover:bg-surface" onClick={() => setTags(tags.filter((x) => x !== t))}><X size={11} /></button>
          </span>
        ))}
        {tags.length < 8 && (
          <Input aria-label="Add a tag" className="h-8 w-40 text-[13px]" maxLength={30} placeholder="Add a tag" value={draft} onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ',') { e.preventDefault(); addDraft(); } }} onBlur={addDraft} />
        )}
      </div>
      <p className="mt-1 text-xs text-muted">Up to 8 tags. Press Enter after each one.</p>
      <Button size="sm" variant="primary" className="mt-2" busy={busy} disabled={!dirty} onClick={save}>Save notes</Button>
    </div>
  );
}

/** Lets a person who listened mark a recording for a manager to check. */
function FlagBox({ c, can, onChanged }: { c: CallItem; can: Can; onChanged: () => void }) {
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState('');
  const { busy, run } = useAction();
  const rec = c.recording!;
  const flag = async () => {
    if (await run(() => api.post(`/call-recordings/${rec.id}/flag`, { reason: reason.trim() }), 'Recording flagged. Managers have been told.')) { setOpen(false); setReason(''); onChanged(); }
  };
  const unflag = async () => { if (await run(() => api.del(`/call-recordings/${rec.id}/flag`), 'Flag removed')) onChanged(); };
  if (rec.flagged) {
    return (
      <div className="flex flex-wrap items-center gap-2 rounded-xl bg-danger-soft px-3 py-2 text-sm text-danger-ink">
        <Flag size={15} className="shrink-0" />
        <span className="min-w-0 flex-1 break-words">Flagged for review{rec.flag_reason ? `: ${rec.flag_reason}` : ''}</span>
        {can.manage && <Button size="sm" busy={busy} onClick={unflag}>Remove flag</Button>}
      </div>
    );
  }
  if (!can.listen || !can.edit) return null;
  return open ? (
    <div className="rounded-xl border border-line p-3">
      <p className="text-sm font-medium text-ink">Why should a manager check this recording?</p>
      <Textarea aria-label="Reason for flagging" className="mt-1.5" rows={2} maxLength={300} placeholder="For example: the customer complained about a promise made earlier" value={reason} onChange={(e) => setReason(e.target.value)} />
      <div className="mt-2 flex gap-2">
        <Button size="sm" variant="primary" busy={busy} disabled={reason.trim().length < 3} onClick={flag}><Flag size={14} />Flag recording</Button>
        <Button size="sm" onClick={() => setOpen(false)}>Cancel</Button>
      </div>
    </div>
  ) : <Button size="sm" variant="ghost" onClick={() => setOpen(true)}><Flag size={14} />Flag for review</Button>;
}

/** Everything about one call: the facts, the player, the AI panel, notes and tags. */
export function CallDetail({ c, leadId, can, onChanged }: { c: CallItem; leadId: number; can: Can; onChanged: () => void }) {
  const { can: allowed } = useAuth();
  const del = useCallDelete(onChanged);
  const [seek, setSeek] = useState<number | null>(null);
  const taps = useRef(0);
  // Each tap gets a slightly different value, so tapping the same transcript line twice still jumps.
  const seekTo = (seconds: number) => setSeek(seconds + (taps.current++ % 100) * 0.0001);
  const [recording, upload] = RECORDING[c.recording_status] ?? RECORDING.none;
  const rec = c.recording;
  const play = mayPlay(c, can);
  const length = callLength(c.duration_seconds);
  return (
    <div className="space-y-4">
      <div className="flex items-start gap-3">
        <span className={cx('flex size-10 shrink-0 items-center justify-center rounded-full', iconTone(c))}><CallIcon c={c} size={18} /></span>
        <div className="min-w-0">
          <p className="text-base font-semibold text-ink">{callStatusLabel(c.type, c.status)}{length ? ` · ${length}` : ''}</p>
          <p className="text-sm text-muted">{dayLabel(c.started_at)}, {timeOnly(c.started_at)} · {c.employee.name}</p>
        </div>
      </div>

      <dl className="divide-y divide-line rounded-xl border border-line px-3">
        <Row label="Direction">{c.direction === 'incoming' ? 'Incoming (the customer called)' : c.direction === 'outgoing' ? 'Outgoing (we called)' : 'Not known yet. The phone has sent the recording but not its call list.'}</Row>
        <Row label="Status">{callStatusLabel(c.type, c.status)}</Row>
        <Row label="Date and time">{asDate(c.started_at).toLocaleString('en-IN', { timeZone: TZ, day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit' })}</Row>
        <Row label="Duration">{length ? `${length}${c.duration_exact ? '' : ' (estimate)'}` : c.status === 'answered' ? 'Not known' : 'Not connected'}</Row>
        <Row label="Employee">{c.employee.name}</Row>
        <Row label="Number">{c.number ? <span className="tabular-nums">{prettyPhone(c.number)}</span> : 'Hidden or not known'}{c.number_masked ? ' (hidden for your role)' : ''}</Row>
        <Row label="Made on">{SOURCES[c.source] ?? c.source}{c.device ? `: ${c.device.name}` : ''}{c.sim_id ? <span title="A short code that tells the SIM cards in this phone apart. It is not the SIM's number."> · SIM code {c.sim_id}</span> : null}</Row>
        {c.source === 'phone' && MATCHED_BY[c.match_method] && <Row label="Filed here because">{MATCHED_BY[c.match_method]}</Row>}
        <Row label="Recording">{recording}{rec ? ` · ${megabytes(rec.size)}${callLength(rec.duration_seconds) ? ` · ${callLength(rec.duration_seconds)}` : ''}` : ''}</Row>
        <Row label="Upload">{upload}</Row>
        {(c.simulated || rec?.simulated) && <Row label="Note">This is simulated demo data, not a real call.</Row>}
      </dl>

      <div>
        <h3 className="mb-1.5 text-[15px] font-semibold">Recording</h3>
        {rec ? (play
          ? <CallPlayer src={rec.play_url} canDownload={can.download} durationSeconds={rec.duration_seconds ?? c.duration_seconds} seekTo={seek} />
          : <p className="text-sm text-muted">This call has a recording. Ask an admin for permission to listen to recordings.</p>)
          : c.recording_status === 'office_line' && c.call_id ? <audio controls preload="none" src={`/api/calls/${c.call_id}/recording`} className="h-10 w-full" />
          : c.recording_status === 'pending' ? <p className="text-sm text-muted">Waiting for upload. The phone has a recording of this call and sends it by itself when it is online and allowed to upload.</p>
          : c.recording_status === 'deleted' ? <p className="text-sm text-muted">The recording was deleted from the CRM, by a person or by the "keep recordings for" rule in Settings.</p>
          : c.status === 'dialling' ? <p className="text-sm text-muted">No recording yet. This call was started from the CRM and the phone has not reported it.</p>
          : c.status === 'answered' ? <p className="text-sm text-muted">No recording. The phone did not send one for this call. Its dialer may not have recorded it, or the app cannot read the file.</p>
          : <p className="text-sm text-muted">No recording. The call was not connected, so there was nothing to record.</p>}
        {rec && <div className="mt-2"><FlagBox c={c} can={can} onChanged={onChanged} /></div>}
      </div>

      <div className="border-t border-line pt-4">
        {rec ? <CallAiPanel recordingId={rec.id} leadId={leadId} canListen={play} onChanged={onChanged} onSeek={play ? seekTo : undefined} />
          : (
            <>
              <h3 className="flex items-center gap-1.5 text-[15px] font-semibold"><Sparkles size={16} className="text-brand-ink" />AI call analysis</h3>
              <p className="mt-1 text-sm text-muted">{c.recording_status === 'office_line'
                ? 'AI analysis is not available for office line recordings in this version.'
                : c.recording_status === 'pending' ? 'The AI can transcribe and summarise this call once its recording is uploaded.'
                : 'The AI needs a recording to work from, and this call has none.'}</p>
            </>
          )}
      </div>

      {allowed('calls.delete') && c.phone_call_id && (
        <div className="flex justify-end border-t border-line pt-3">
          <Menu label="Delete options" items={[
            { label: 'Delete this call…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.calls([c.phone_call_id!]) },
            ...(rec ? [{ label: 'Delete only the recording…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.recordings([`r${rec.id}`]) }] : []),
          ]}>Delete…</Menu>
        </div>
      )}

      <div className="border-t border-line pt-4">
        {c.editable && can.edit && c.phone_call_id
          ? <NoteEditor c={c} onSaved={onChanged} />
          : (
            <>
              <h3 className="text-[15px] font-semibold">Notes and tags</h3>
              {c.note || c.tags.length ? (
                <>
                  {c.note && <p className="mt-1 text-sm break-words whitespace-pre-line">{c.note}</p>}
                  {!!c.tags.length && <p className="mt-1.5 flex flex-wrap gap-1.5">{c.tags.map((t) => <Badge key={t}><Tag size={11} />{t}</Badge>)}</p>}
                </>
              ) : <p className="mt-1 text-sm text-muted">{c.phone_call_id ? 'No notes on this call.' : 'Notes can be added to a call once the company phone has reported it. Use Log call on the lead for the call result.'}</p>}
            </>
          )}
      </div>
    </div>
  );
}

/** Other phone numbers this customer calls from. Calls from them are filed on this lead too. */
function OtherNumbers({ leadId, numbers, canEdit, onChanged }: { leadId: number; numbers: LeadCalls['other_numbers']; canEdit: boolean; onChanged: () => void }) {
  const [adding, setAdding] = useState(false);
  const [f, setF] = useState({ phone: '', label: '' });
  const { busy, run } = useAction();
  const toast = useToast();
  const add = async () => {
    const r = await run(() => api.post<{ id: number; matched_calls: number }>(`/leads/${leadId}/phones`, { phone: f.phone.trim(), label: f.label.trim() }));
    if (!r) return;
    toast(r.matched_calls ? `Number added. ${r.matched_calls} earlier ${r.matched_calls === 1 ? 'call was' : 'calls were'} filed on this lead.` : 'Number added');
    setF({ phone: '', label: '' });
    setAdding(false);
    onChanged();
  };
  const remove = async (n: LeadCalls['other_numbers'][number]) => {
    if (!confirm(`Remove ${n.phone} from this lead? Calls already filed here stay here.`)) return;
    if (await run(() => api.del(`/leads/${leadId}/phones/${n.id}`), 'Number removed')) onChanged();
  };
  if (!numbers.length && !canEdit) return null;
  return (
    <div className="border-t border-line px-4 py-3">
      <div className="flex items-center justify-between gap-2">
        <h3 className="text-[13px] font-semibold text-ink">Other numbers{numbers.length ? ` (${numbers.length})` : ''}</h3>
        {canEdit && !adding && <Button size="sm" variant="ghost" onClick={() => setAdding(true)}><Plus size={14} />Add number</Button>}
      </div>
      {!numbers.length && !adding && <p className="text-xs text-muted">If this customer also calls from another number, add it so those calls are filed here too.</p>}
      {!!numbers.length && (
        <ul className="mt-1 space-y-0.5">
          {numbers.map((n) => (
            <li key={n.id} className="flex items-center justify-between gap-2 text-sm">
              <span className="min-w-0 truncate"><span className="tabular-nums text-ink">{prettyPhone(n.phone)}</span>{n.label ? <span className="text-muted"> · {n.label}</span> : null}{n.source === 'call_link' ? <span className="text-muted"> · added when a call was linked</span> : null}</span>
              {canEdit && <IconButton label={`Remove ${n.phone}`} className="size-8 max-sm:size-11" disabled={busy} onClick={() => remove(n)}><Trash2 size={14} /></IconButton>}
            </li>
          ))}
        </ul>
      )}
      {adding && (
        <div className="mt-2 space-y-2">
          <Input aria-label="Other phone number" inputMode="tel" maxLength={30} placeholder="Phone number" value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} />
          <Input aria-label="Whose number" maxLength={40} placeholder="Whose number? For example: wife, office" value={f.label} onChange={(e) => setF({ ...f, label: e.target.value })} />
          <p className="text-xs text-muted">Earlier calls from this number that were waiting are filed on this lead.</p>
          <div className="flex gap-2">
            <Button size="sm" variant="primary" busy={busy} disabled={f.phone.replace(/\D/g, '').length < 7} onClick={add}>Add</Button>
            <Button size="sm" onClick={() => setAdding(false)}>Cancel</Button>
          </div>
        </div>
      )}
    </div>
  );
}

/**
 * Every call with this lead in one timeline: calls the company phones reported (incoming, outgoing, missed),
 * calls started from the CRM Call button, and office line calls. Each has its recording, AI summary and notes.
 */
export function CallHistory({ leadId, numbersHidden }: { leadId: number; numbersHidden?: boolean }) {
  const [direction, setDirection] = useState('');
  const [status, setStatus] = useState('');
  const [recording, setRecording] = useState('');
  const [q, setQ] = useState('');
  const [page, setPage] = useState(1);
  const [showFilters, setShowFilters] = useState(false);
  const [openKey, setOpenKey] = useState<string | null>(null);
  const lastOpened = useRef<CallItem | undefined>(undefined);

  const query = new URLSearchParams({ page: String(page), page_size: String(PAGE_SIZE) });
  if (direction) query.set('direction', direction);
  if (status) query.set('status', status);
  if (recording) query.set('recording', recording);
  const { data, error, loading, reload } = useApi<LeadCalls>(`/leads/${leadId}/calls?${query}`, ['leads']);

  // A new filter starts again from the newest calls. The page is set in the same step, so the list is asked for once.
  const pick = (set: (value: string) => void) => (value: string) => { set(value); setPage(1); };

  if (!data) {
    return (
      <Card>
        <CardHeader icon={<Phone size={16} />} tone="muted" title="Call history" hint="Calls and recordings from the company phones" />
        {error ? <div className="px-4 pb-4"><ErrorNote>{error}</ErrorNote></div> : <div className="px-4 pb-4"><Skeleton kind="list" rows={3} /></div>}
      </Card>
    );
  }

  const { counts, can } = data;
  const words = q.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const digits = q.replace(/\D/g, '');
  const rows = !words.length ? data.rows : data.rows.filter((c) => {
    const text = [callStatusLabel(c.type, c.status), c.employee.name, c.device?.name, c.number, c.note, c.tags.join(' '), c.ai?.summary, qualificationLabel(c.ai?.qualification), dateTime(c.started_at), dayLabel(c.started_at)]
      .filter(Boolean).join(' ').toLowerCase();
    return words.every((w) => text.includes(w)) || (digits.length >= 3 && c.number.replace(/\D/g, '').includes(digits));
  });
  const activeFilters = [status, recording, q.trim()].filter(Boolean).length;
  const anyFilter = Boolean(direction) || activeFilters > 0;
  const clear = () => { setDirection(''); setStatus(''); setRecording(''); setQ(''); setPage(1); };
  // The open call stays open even if a refresh moves it out of the filtered list.
  const found = openKey ? data.rows.find((c) => c.key === openKey) : undefined;
  if (found) lastOpened.current = found;
  const opened = openKey && lastOpened.current?.key === openKey ? lastOpened.current : undefined;
  const pages = Math.max(1, Math.ceil(data.total / data.page_size));
  const talk = callLength(counts.talk_seconds);
  const summary = counts.total
    ? [`${counts.total} ${counts.total === 1 ? 'call' : 'calls'}`, `${counts.answered} answered`, counts.missed ? `${counts.missed} missed` : '', `${counts.recorded} recorded`, talk ? `${talk} talk time` : ''].filter(Boolean).join(' · ')
    : 'Calls and recordings from the company phones';
  const follow = data.next_follow_up;

  let lastDay = '';
  return (
    <Card>
      <CardHeader icon={<Phone size={16} />} tone="muted" title="Call history" hint={summary} action={counts.total ? (
        <IconButton label={showFilters ? 'Hide filters' : 'Filter and search calls'} aria-expanded={showFilters} className={cx('relative size-9 shrink-0 max-sm:size-11', (showFilters || activeFilters > 0) && 'bg-surface-2 text-ink')} onClick={() => setShowFilters(!showFilters)}>
          <SlidersHorizontal size={16} />
          {activeFilters > 0 && <span className="absolute -top-0.5 -right-0.5 flex size-4 items-center justify-center rounded-full bg-brand-ink text-[10px] font-semibold text-surface">{activeFilters}</span>}
        </IconButton>
      ) : undefined} />

      {!!counts.total && (
        <p className={cx('flex items-center gap-1.5 px-4 pb-2.5 text-[13px]', follow && isOverdue(follow.due_at) ? 'text-danger-ink' : 'text-muted')}>
          <CalendarClock size={14} className="shrink-0" />
          {follow ? <span>Next follow-up: <b className="font-medium">{follow.type}</b>, {dateTime(follow.due_at)}{isOverdue(follow.due_at) ? ' (overdue)' : ''}</span> : <span>No follow-up is set for this lead.</span>}
        </p>
      )}

      {!!counts.total && (
        <div className="px-4">
          <CountTabs label="Show calls" value={direction} onChange={pick(setDirection)} tabs={[
            { value: '', label: 'All', count: counts.total },
            { value: 'incoming', label: 'Incoming', count: counts.incoming },
            { value: 'outgoing', label: 'Outgoing', count: counts.outgoing },
          ]} />
          {showFilters && (
            <div className="mb-3 space-y-2">
              <div className="flex [&>div]:max-w-none"><SearchBox placeholder="Search name, number, notes, tags" label="Search calls" value={q} onChange={setQ} /></div>
              <div className="grid grid-cols-2 gap-2">
                <Select aria-label="Call status" className="h-9 text-[13px]" value={status} onChange={(e) => pick(setStatus)(e.target.value)}>
                  <option value="">Any status</option>
                  <option value="answered">Answered</option>
                  <option value="missed">Missed</option>
                  <option value="rejected">Rejected</option>
                  <option value="not_answered">Not answered</option>
                </Select>
                <Select aria-label="Recording" className="h-9 text-[13px]" value={recording} onChange={(e) => pick(setRecording)(e.target.value)}>
                  <option value="">Any recording</option>
                  <option value="with">With recording</option>
                  <option value="without">No recording</option>
                </Select>
              </div>
              {pages > 1 && !!q.trim() && <p className="text-xs text-muted">Search looks through the {data.rows.length} calls shown on this page.</p>}
            </div>
          )}
        </div>
      )}

      {error && <div className="px-4 pb-3"><ErrorNote>The call list could not be refreshed, so it may be out of date. {error}</ErrorNote></div>}

      {!counts.total ? (
        <Empty art="phone" title="No calls yet">Calls with this lead on a company phone appear here by themselves. If the phone records calls, the recording is added after the call.</Empty>
      ) : !rows.length ? (
        <div className="border-t border-line px-4 py-6 text-center">
          <p className="text-sm text-muted">No calls match {q.trim() ? 'this search' : 'these filters'}.</p>
          {anyFilter && <Button size="sm" className="mt-2" onClick={clear}>Clear filters</Button>}
        </div>
      ) : (
        <ol className={cx('border-t border-line transition-opacity', loading && 'opacity-60')} aria-busy={loading}>
          {rows.map((c) => {
            const day = dayLabel(c.started_at);
            const header = day !== lastDay;
            lastDay = day;
            const length = callLength(c.duration_seconds);
            return (
              <li key={c.key}>
                {header && <p className="bg-surface-2 px-4 py-1 text-xs font-medium text-muted">{day}</p>}
                <button type="button" onClick={() => setOpenKey(c.key)} aria-label={`Open call details: ${callStatusLabel(c.type, c.status)}, ${dateTime(c.started_at)}`}
                  className="flex w-full gap-3 border-b border-line px-4 py-2.5 text-left hover:bg-surface-2">
                  <span className={cx('mt-0.5 flex size-8 shrink-0 items-center justify-center rounded-full', iconTone(c))}><CallIcon c={c} /></span>
                  <span className="min-w-0 flex-1">
                    <span className="flex flex-wrap items-center justify-between gap-x-2 gap-y-0.5">
                      <span className="text-sm font-medium text-ink">
                        {callStatusLabel(c.type, c.status)}
                        {length ? <span className="font-normal text-muted"> · {length}{c.duration_exact ? '' : ' (estimate)'}</span> : null}
                      </span>
                      <span className="text-xs text-muted tabular-nums">{timeOnly(c.started_at)}</span>
                    </span>
                    <span className="block truncate text-xs text-muted">
                      {c.employee.name}{c.number ? <> · <span className="tabular-nums">{prettyPhone(c.number)}</span></> : null}{c.source === 'office_line' ? ' · office line' : ''}{c.simulated || c.recording?.simulated ? ' · simulated' : ''}
                    </span>
                    <span className="mt-1 flex flex-wrap gap-1">
                      <RecordingBadge c={c} />
                      <AiBadge ai={c.ai} />
                      {!!c.ai?.open_suggestions && <Badge tone="brand">{c.ai.open_suggestions} to approve</Badge>}
                      {c.recording?.flagged && <Badge tone="red"><Flag size={12} />Flagged</Badge>}
                      {c.tags.map((t) => <Badge key={t}><Tag size={11} />{t}</Badge>)}
                    </span>
                    {c.ai?.status === 'done' && c.ai.summary && <span className="mt-1 line-clamp-2 block text-[13px] break-words text-body">{c.ai.summary}</span>}
                    {c.note && <span className="mt-1 line-clamp-2 block text-[13px] break-words text-muted">Note: {c.note}</span>}
                  </span>
                </button>
              </li>
            );
          })}
        </ol>
      )}

      {pages > 1 && (
        <div className="flex items-center justify-between gap-2 px-4 py-2 text-[13px] text-muted">
          <Button size="sm" disabled={page <= 1} onClick={() => setPage(page - 1)}>Newer</Button>
          <span>Page {data.page} of {pages}</span>
          <Button size="sm" disabled={page >= pages} onClick={() => setPage(page + 1)}>Older</Button>
        </div>
      )}

      <OtherNumbers leadId={leadId} numbers={data.other_numbers} canEdit={can.edit && !numbersHidden} onChanged={reload} />

      {opened && (
        <Modal title="Call details" wide onClose={() => setOpenKey(null)}>
          <CallDetail key={opened.key} c={opened} leadId={leadId} can={can} onChanged={reload} />
        </Modal>
      )}
    </Card>
  );
}
