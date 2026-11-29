// The sticky audio player for the Calls and Recordings section. It plays through the signed-in,
// permission-checked link only: there is no public address, and every listen is logged by the server.
import { Download, Flag, History, Link2, Pause, Play, RotateCcw, RotateCw, Sparkles, Trash2, X } from 'lucide-react';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { CallAiPanel } from '../../components/CallPlayer.tsx';
import { Badge, Button, Empty, ErrorNote, IconButton, Modal, StatusDot, TextareaField, cx, useAction } from '../../components/ui.tsx';
import { api, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { dateTime } from '../../lib/format.ts';
import { useCallDelete } from './Delete.tsx';
import { ListLoading, LoadError, clock, usePlayer, type PlayItem } from './shared.tsx';

const SPEEDS = [0.75, 1, 1.25, 1.5, 2];

// ---------- Small dialogs ----------
function FlagModal({ item, onClose, onDone }: { item: PlayItem; onClose: () => void; onDone: (reason: string) => void }) {
  const [reason, setReason] = useState('');
  const { busy, run } = useAction();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const ok = await run(() => api.post(`/call-recordings/${item.id}/flag`, { reason: reason.trim() }), 'Recording flagged. The manager is told.');
    if (ok) onDone(reason.trim());
  };
  return (
    <Modal title="Flag this recording" onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <TextareaField label="Why should a manager review this call?" required minLength={3} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} />
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="primary" busy={busy} disabled={reason.trim().length < 3}>Flag recording</Button>
        </div>
      </form>
    </Modal>
  );
}

const ACCESS_WORDS: Record<string, string> = {
  'recording.play': 'Listened', 'recording.download': 'Downloaded', 'recording.flag': 'Flagged', 'recording.unflag': 'Removed the flag', 'recording.delete': 'Deleted',
  'recording.transcript_read': 'Read the transcript', 'call_ai.analyse': 'Sent it to AI for a summary', 'call_ai.transcribe': 'Sent it to AI for a transcript',
};
function AccessModal({ item, onClose }: { item: PlayItem; onClose: () => void }) {
  const { data, error, loading, reload } = useApi<{ rows: { action: string; actor: string; ip: string; created_at: string }[] }>(`/call-recordings/${item.id}/access`);
  return (
    <Modal title="Who opened this recording" onClose={onClose}>
      {loading ? <ListLoading rows={3} /> : error || !data ? <LoadError error={error} onRetry={() => void reload()} /> : !data.rows.length
        ? <Empty title="Nobody has opened it yet" />
        : (
          <ul className="divide-y divide-line text-sm">
            {data.rows.map((r, i) => (
              <li key={i} className="flex items-baseline justify-between gap-3 py-2">
                <span><span className="font-medium text-ink">{r.actor}</span> <span className="text-body">· {ACCESS_WORDS[r.action] ?? r.action}</span></span>
                <span className="shrink-0 text-[13px] text-muted">{dateTime(r.created_at)}</span>
              </li>
            ))}
          </ul>
        )}
    </Modal>
  );
}

// ---------- The player ----------
/** `onLink` opens the "link to a lead" dialog for a recording that has no lead yet. */
export function StickyPlayer({ item, onClose, onLink }: { item: PlayItem; onClose: () => void; onLink: (item: PlayItem) => void }) {
  const { can } = useAuth();
  const { changed } = usePlayer();
  const audio = useRef<HTMLAudioElement>(null);
  const [playing, setPlaying] = useState(false);
  const [time, setTime] = useState(0);
  const [length, setLength] = useState(item.duration_seconds ?? 0);
  const [speed, setSpeed] = useState(1);
  const [failed, setFailed] = useState(false);
  const [panel, setPanel] = useState(false);
  const [dialog, setDialog] = useState<'' | 'flag' | 'delete' | 'access'>('');
  const [flag, setFlag] = useState({ on: item.flagged, reason: item.flag_reason });
  const { busy, run } = useAction();
  const manage = can('recording.manage');
  const canDelete = can('calls.delete');
  const del = useCallDelete(() => { changed(); onClose(); });

  const seek = (seconds: number) => {
    const a = audio.current;
    if (!a) return;
    const next = Math.max(0, length ? Math.min(seconds, length) : seconds);
    a.currentTime = next;
    setTime(next);
  };
  const toggle = () => {
    const a = audio.current;
    if (!a) return;
    if (a.paused) void a.play().catch(() => setPlaying(false)); else a.pause();
  };
  const nextSpeed = () => {
    const next = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length];
    setSpeed(next);
    if (audio.current) audio.current.playbackRate = next;
  };
  const unflag = async () => {
    const ok = await run(() => api.del(`/call-recordings/${item.id}/flag`), 'Flag removed.');
    if (ok) { setFlag({ on: false, reason: '' }); changed(); }
  };
  const remove = async () => {
    const ok = await run(() => api.del(item.parked ? `/call-recordings/parked/${item.id}` : `/call-recordings/${item.id}`), 'Recording deleted.');
    if (ok) { changed(); onClose(); }
  };
  // Space plays or pauses, the arrow keys skip 10 seconds. Only when nothing else on the page has the keyboard.
  const keys = useRef({ toggle, seek, time });
  keys.current = { toggle, seek, time };
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented || e.metaKey || e.ctrlKey || e.altKey) return;
      const t = e.target as HTMLElement | null;
      if (t && t !== document.body) return;
      const k = keys.current;
      if (e.key === ' ') { e.preventDefault(); k.toggle(); }
      else if (e.key === 'ArrowLeft') { e.preventDefault(); k.seek(k.time - 10); }
      else if (e.key === 'ArrowRight') { e.preventDefault(); k.seek(k.time + 10); }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);
  const maxPos = Math.max(1, Math.floor(length));
  const frac = length ? Math.min(1, time / length) : 0;
  const action = 'inline-flex h-9 items-center gap-1.5 rounded-lg px-2.5 text-[13px] font-medium whitespace-nowrap text-body hover:bg-surface-2 max-sm:h-10';

  return (
    <div className="action-bar mt-4" style={{ bottom: 'var(--tabbar-h)' }} role="region" aria-label="Recording player">
      <div className="rounded-2xl border border-line bg-surface p-3 shadow-[var(--shadow-pop)] sm:p-4">
        {panel && !item.parked && item.lead && (
          <div className="scroll-thin mb-3 max-h-[45vh] overflow-y-auto border-b border-line pb-3">
            <CallAiPanel recordingId={item.id} leadId={item.lead.id} canListen={can('recording.listen')} onChanged={() => changed()}
              onSeek={(s) => { seek(s); if (audio.current?.paused) toggle(); }} />
          </div>
        )}
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <p className="truncate font-medium text-ink">
              {item.lead ? <Link className="hover:underline" to={`/leads/${item.lead.id}`}>{item.title}</Link> : item.title}
              {flag.on && <span className="ml-2 align-middle"><Badge tone="red"><Flag size={11} />Flagged</Badge></span>}
            </p>
            <p className="flex items-center gap-1.5 truncate text-[13px] text-muted">
              <StatusDot tone={failed ? 'danger' : playing ? 'ok' : 'muted'} label={failed ? 'Cannot play' : playing ? 'Playing' : 'Paused'} />
              <span className="truncate">{item.subtitle}{flag.on && flag.reason ? ` · Flag: ${flag.reason}` : ''}</span></p>
          </div>
          <IconButton label="Close the player" className="-mt-1 -mr-1 shrink-0" onClick={onClose}><X size={18} /></IconButton>
        </div>

        <audio
          ref={audio} src={item.play_url} preload="metadata" autoPlay
          onLoadedMetadata={(e) => { const d = e.currentTarget.duration; if (Number.isFinite(d) && d > 0) setLength(d); e.currentTarget.playbackRate = speed; }}
          onTimeUpdate={(e) => setTime(e.currentTarget.currentTime)}
          onPlay={() => setPlaying(true)} onPause={() => setPlaying(false)} onEnded={() => setPlaying(false)}
          onError={() => { setFailed(true); setPlaying(false); }}
        />
        {failed ? (
          <div className="mt-2"><ErrorNote>This recording could not be played here. The file may be missing from the server, this browser may not support its format, or you may not be allowed to listen to it.{can('recording.download') ? ' You can try downloading it instead.' : ''}</ErrorNote></div>
        ) : (
          <div className="mt-2 flex flex-wrap items-center gap-1.5 sm:flex-nowrap sm:gap-2">
            <IconButton label="Back 10 seconds (left arrow key)" onClick={() => seek(time - 10)}><RotateCcw size={18} /></IconButton>
            <button type="button" onClick={toggle} aria-label={playing ? 'Pause' : 'Play'} title={playing ? 'Pause' : 'Play'}
              className="pop inline-flex size-12 shrink-0 items-center justify-center rounded-full bg-brand text-white shadow-md hover:bg-brand-strong dark:text-slate-950 max-sm:size-11">
              {playing ? <Pause size={20} /> : <Play size={20} className="translate-x-px" />}
            </button>
            <IconButton label="Forward 10 seconds (right arrow key)" onClick={() => seek(time + 10)}><RotateCw size={18} /></IconButton>
            <span className="w-10 shrink-0 text-right text-[13px] text-body tabular-nums max-sm:hidden">{clock(time)}</span>
            <div className="relative h-10 min-w-0 flex-1 max-sm:order-last max-sm:h-9 max-sm:basis-full">
              <input type="range" aria-label="Position in the recording" min={0} max={maxPos} step={1} value={Math.min(Math.floor(time), maxPos)}
                disabled={!length} onChange={(e) => seek(Number(e.target.value))} className="peer absolute inset-0 z-10 m-0 h-full w-full cursor-pointer opacity-0 disabled:cursor-default" />
              <div className="pointer-events-none absolute inset-x-0 top-1/2 h-1.5 -translate-y-1/2 overflow-hidden rounded-full bg-surface-2">
                <div className="h-full w-full origin-left bg-brand will-change-transform" style={{ transform: `scaleX(${frac})` }} />
              </div>
              <span aria-hidden="true" className="pointer-events-none absolute top-1/2 size-3.5 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-brand bg-surface shadow peer-focus-visible:ring-2 peer-focus-visible:ring-brand/40"
                style={{ left: `${frac * 100}%`, opacity: length ? 1 : 0 }} />
            </div>
            <span className="shrink-0 text-[13px] text-muted tabular-nums max-sm:flex-1 max-sm:text-center"><span className="sm:hidden">{clock(time)} / </span>{length ? clock(length) : '--:--'}</span>
            <button type="button" onClick={nextSpeed} aria-label={`Playback speed ${speed} times. Tap to change.`} title="Playback speed"
              className="h-10 w-12 shrink-0 rounded-lg border border-line text-[13px] font-medium text-ink tabular-nums hover:bg-surface-2">{speed}×</button>
          </div>
        )}

        <div className="scroll-thin -mx-1 mt-1 flex items-center gap-0.5 overflow-x-auto">
          {item.parked ? (
            <>
              {manage && item.phone_call_id && <button type="button" className={action} onClick={() => onLink(item)}><Link2 size={15} />Link to a lead</button>}
              <span className="px-2 text-[13px] whitespace-nowrap text-muted">Transcript and AI summary work once this is linked to a lead.</span>
            </>
          ) : (
            <>
              {item.lead && (
                <button type="button" aria-expanded={panel} className={cx(action, panel && 'bg-brand-soft text-brand-ink')} onClick={() => setPanel(!panel)}>
                  <Sparkles size={15} />{panel ? 'Hide AI summary and transcript' : 'AI summary and transcript'}
                </button>
              )}
              {flag.on
                ? manage && <button type="button" className={action} disabled={busy} onClick={() => void unflag()}><Flag size={15} />Remove flag</button>
                : <button type="button" className={action} onClick={() => setDialog('flag')}><Flag size={15} />Flag</button>}
              {manage && <button type="button" className={action} onClick={() => setDialog('access')}><History size={15} />Who listened</button>}
            </>
          )}
          {can('recording.download') && <a className={action} href={`${item.play_url}?download=1`}><Download size={15} />Download</a>}
          {(canDelete || manage) && (
            <button type="button" className={cx(action, 'text-red-700 dark:text-red-400')}
              onClick={() => (canDelete ? void del.recordings([item.ref], item.title) : setDialog('delete'))}><Trash2 size={15} />Delete</button>
          )}
          {canDelete && !item.parked && item.lead && <button type="button" className={cx(action, 'text-red-700 dark:text-red-400')} onClick={() => void del.ai(item.id)}><Trash2 size={15} />Delete AI results</button>}
        </div>
      </div>

      {dialog === 'flag' && <FlagModal item={item} onClose={() => setDialog('')} onDone={(reason) => { setFlag({ on: true, reason }); setDialog(''); changed(); }} />}
      {dialog === 'access' && <AccessModal item={item} onClose={() => setDialog('')} />}
      {dialog === 'delete' && (
        <Modal title="Delete this recording?" onClose={() => setDialog('')}>
          <p className="text-sm text-body">The recording of <span className="font-medium text-ink">{item.title}</span> will be moved to the Trash for 30 days, with its transcript and AI summary. An admin can bring it back from there. The copy on the phone is not touched.</p>
          <div className="mt-4 flex justify-end gap-2">
            <Button onClick={() => setDialog('')}>Keep it</Button>
            <Button variant="danger" busy={busy} onClick={() => void remove()}><Trash2 size={15} />Delete recording</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}
