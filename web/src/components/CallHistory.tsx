import { Download, Mic, MicOff, PhoneOutgoing } from 'lucide-react';
import { useRef, useState } from 'react';
import { useAuth } from '../lib/auth.tsx';
import { dateTime } from '../lib/format.ts';
import { Badge, Card, CardHeader, Empty } from './ui.tsx';

const length = (s?: number | null) => (s ? `${Math.floor(s / 60)}m ${s % 60}s` : '');
const SPEEDS = [1, 1.25, 1.5, 2];

/** Plays a recording through the signed-in, permission-checked link. There is no public address. */
function Player({ id, canDownload }: { id: number; canDownload: boolean }) {
  const audio = useRef<HTMLAudioElement>(null);
  const [speed, setSpeed] = useState(1);
  return (
    <div className="mt-1.5 flex items-center gap-2">
      <audio ref={audio} controls preload="none" src={`/api/call-recordings/${id}/play`} className="h-9 min-w-0 flex-1" controlsList={canDownload ? undefined : 'nodownload'} />
      <button type="button" className="rounded-lg border border-line px-2 py-1 text-xs font-medium tabular-nums" aria-label="Playback speed"
        onClick={() => { const next = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length]; setSpeed(next); if (audio.current) audio.current.playbackRate = next; }}>
        {speed}×
      </button>
      {canDownload && <a href={`/api/call-recordings/${id}/play?download=1`} className="text-muted hover:text-ink" aria-label="Download recording"><Download size={16} /></a>}
    </div>
  );
}

/** Every call made from this lead's Call button, with its recording when the phone sent one. */
export function CallHistory({ calls }: { calls: any[] }) {
  const { can } = useAuth();
  return (
    <Card>
      <CardHeader title="Call history" hint="Recordings from the company phones are filed here automatically" />
      {!calls.length ? <Empty title="No calls yet">Tap Call on this lead. If the phone records calls, the recording appears here after the call.</Empty> : (
        <ul className="divide-y divide-line">
          {calls.map((c: any) => (
            <li key={c.id} className="px-4 py-2.5 text-sm">
              <span className="flex items-center justify-between gap-2">
                <span className="flex items-center gap-1.5 font-medium text-ink">
                  <PhoneOutgoing size={14} className="text-muted" />
                  <span className="capitalize">{c.status === 'dialling' ? 'Calling' : c.status === 'no-answer' ? 'Not answered' : c.status}</span>
                  {c.duration_seconds ? <span className="font-normal text-muted">· {length(c.duration_seconds)}{c.exact ? '' : ' (estimate)'}</span> : null}
                </span>
                {c.recording_id
                  ? <Badge tone="green"><Mic size={12} />Recorded</Badge>
                  : c.status === 'dialling' ? null : <Badge><MicOff size={12} />No recording</Badge>}
              </span>
              <span className="text-xs text-muted">{dateTime(c.created_at)} · {c.caller}{c.simulated || c.recording_simulated ? ' · simulated' : ''}</span>
              {c.recording_id
                ? can('recording.listen')
                  ? <Player id={c.recording_id} canDownload={can('recording.download')} />
                  : <p className="mt-1 text-xs text-muted">Ask an admin for permission to listen to recordings.</p>
                : !!c.has_recording && <audio controls preload="none" src={`/api/calls/${c.id}/recording`} className="mt-1.5 h-9 w-full" />}
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}
