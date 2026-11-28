// The Recordings tab: every recording this person may see, with search, filters and pages.
// Tapping Play opens it in the sticky player at the bottom of the section.
import { Flag, Link2 } from 'lucide-react';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { CountTabs, FilterPill } from '../../components/Filters.tsx';
import { Badge, Button, Card, Empty, Notice, cx } from '../../components/ui.tsx';
import { useApi } from '../../lib/api.ts';
import { dateTime } from '../../lib/format.ts';
import { LinkModal, type CallTarget } from './Dialogs.tsx';
import {
  AiBadge, CallFilterBar, ListLoading, LoadError, Pager, PlayButton, SetupSteps, apiQuery, callLabel, callLength, dateFiltered, fileSize, numberText, playFromRecording,
  usePlayer, useReloadOnChange, type CallParams, type Lookups, type RecordingRow,
} from './shared.tsx';

interface RecordingData { rows: RecordingRow[]; total: number; can: { listen: boolean; download: boolean; manage: boolean } }

const AI_OPTIONS = [{ value: 'done', label: 'Summary ready' }, { value: 'none', label: 'Not analysed' }, { value: 'failed', label: 'Failed' }];
const FILTER_KEYS = ['employee', 'team', 'project', 'source', 'type', 'status', 'match', 'device', 'q'] as const;
// The file kind in the words people know, not the technical name the phone sent.
const FORMATS: Record<string, string> = {
  'audio/mpeg': 'MP3', 'audio/mp3': 'MP3', 'audio/mp4': 'M4A', 'audio/x-m4a': 'M4A', 'audio/m4a': 'M4A', 'audio/aac': 'AAC', 'audio/wav': 'WAV', 'audio/x-wav': 'WAV',
  'audio/amr': 'AMR', 'audio/amr-wb': 'AMR', 'audio/3gpp': '3GP', 'audio/ogg': 'OGG', 'audio/opus': 'OPUS', 'audio/webm': 'WEBM',
};
const formatOf = (mime: string) => FORMATS[mime.toLowerCase()] ?? mime.replace(/^audio\/(x-)?/i, '').toUpperCase();
export function RecordingsTab({ p, lookups }: { p: CallParams; lookups: Lookups }) {
  const { changed } = usePlayer();
  const state = p.get('state') || 'filed';
  const flagged = p.get('flagged') === '1';
  const query = apiQuery(p, { todayDefault: false, keys: FILTER_KEYS, extra: { state, flagged: flagged ? '1' : '', ai: p.get('ai'), lead: p.get('lead') }, paged: true });
  const { data, error, loading, reload } = useApi<RecordingData>(`/call-recordings?${query}`, ['leads']);
  useReloadOnChange(reload);
  const [linking, setLinking] = useState<CallTarget | null>(null);
  const filtered = flagged || Boolean(p.get('ai')) || Boolean(p.get('lead')) || dateFiltered(p, false) || FILTER_KEYS.some((k) => p.get(k));
  const can = data?.can;

  return (
    <>
      {can && !can.listen && <div className="mb-3"><Notice>You can see the list of recordings, but not listen to them. An admin can allow listening for your role in the Access tab.</Notice></div>}
      {can?.manage && (
        <CountTabs label="Where the recording is" value={state} onChange={(v) => p.set({ state: v === 'filed' ? '' : v })} tabs={[
          { value: 'filed', label: 'On leads' }, { value: 'parked', label: 'Not linked to a lead yet' }, { value: 'all', label: 'All' },
        ]} />
      )}
      <CallFilterBar p={p} lookups={lookups} todayDefault={false} show={['employee', 'team', 'project', 'source', 'type', 'status']}
        shown={data?.total} noun={data?.total === 1 ? 'recording' : 'recordings'} searchPlaceholder="Number, lead, employee or file name">
        <FilterPill label="AI" value={p.get('ai')} options={AI_OPTIONS} onChange={(v) => p.set({ ai: v })} />
        <button type="button" aria-pressed={flagged} onClick={() => p.set({ flagged: flagged ? '' : '1' })}
          className={cx('flex h-9 items-center gap-1.5 rounded-lg border px-2.5 text-[13px] whitespace-nowrap', flagged ? 'border-accent bg-accent-soft font-medium text-accent-ink' : 'border-line text-body hover:bg-surface-2')}>
          <Flag size={13} />Flagged only
        </button>
      </CallFilterBar>
      {p.get('lead') && (
        <p className="mb-3 text-sm text-body">Showing recordings of one lead only. <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.set({ lead: '' })}>Show all leads</button></p>
      )}
      <Card>
        {loading && !data ? <ListLoading /> : error || !data ? <LoadError error={error} onRetry={() => void reload()} /> : !data.rows.length ? (
          filtered
            ? <Empty title="No recordings match these filters"><Button size="sm" className="mt-2" onClick={() => p.reset('recordings', { state: p.get('state') })}>Clear the filters</Button></Empty>
            : state === 'parked'
              ? <Empty title="No recordings are waiting for a lead">Recordings of calls with unknown numbers wait here until someone links the call to a lead.</Empty>
              : (
                <Empty title="No recordings yet">
                  A recording appears here when a company phone records a call and the Call Sync app uploads it.
                  <SetupSteps steps={[
                    <>Install the Call Sync app on each company phone and sign in. The app file is in the <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.go('phones')}>Phones tab</button>.</>,
                    "Switch on automatic call recording in the phone's own Phone app. The Call Sync app never records by itself.",
                    'Run the test call in the app. The Phones tab then shows whether that phone model can share its recordings.',
                  ]} />
                </Empty>
              )
        ) : (
          <ul className="divide-y divide-line">
            {data.rows.map((r) => (
              <li key={r.ref} className="flex flex-wrap items-center gap-x-3 gap-y-2 px-4 py-2.5 text-sm">
                <div className="min-w-0 flex-1 basis-64">
                  <p className="flex items-center gap-2 font-medium text-ink">
                    {r.lead
                      ? <Link className="truncate hover:underline" to={`/leads/${r.lead.id}`}>{r.lead.name}</Link>
                      : <span className="truncate">{r.number ? numberText(r.number) : 'No number'}</span>}
                    {r.lead && r.number && <span className="truncate font-normal text-muted">{numberText(r.number)}</span>}
                  </p>
                  <p className="truncate text-[13px] text-muted">
                    {[r.type ? callLabel(r.type, 'answered') : '', dateTime(r.recorded_at ?? r.created_at), r.employee?.name, r.device?.name].filter(Boolean).join(' · ')}
                  </p>
                  <p className="truncate text-[13px] text-muted">
                    {[r.duration_seconds ? callLength(r.duration_seconds) : 'Length not known', fileSize(r.size), formatOf(r.mime ?? ''), r.source === 'phone' ? '' : r.source].filter(Boolean).join(' · ')}
                  </p>
                  {r.flagged && <p className="text-[13px] text-red-700 dark:text-red-400">Flagged{r.flagged_by_name ? ` by ${r.flagged_by_name}` : ''}{r.flag_reason ? `: ${r.flag_reason}` : ''}</p>}
                  {r.ai?.summary && <p className="line-clamp-2 text-[13px] text-body">{r.ai.summary}</p>}
                </div>
                <div className="flex flex-wrap items-center gap-1.5">
                  {r.parked && <Badge tone="amber">Not linked yet</Badge>}
                  {r.flagged && <Badge tone="red"><Flag size={11} />Flagged</Badge>}
                  {r.ai && <AiBadge status={r.ai.status} />}
                  {r.simulated && <Badge>Sample file</Badge>}
                </div>
                <div className="flex items-center gap-1.5">
                  <PlayButton item={playFromRecording(r)} canListen={data.can.listen && (!r.parked || data.can.manage)} />
                  {r.parked && data.can.manage && r.phone_call_id && (
                    <Button size="sm" onClick={() => setLinking({ phone_call_id: r.phone_call_id!, number: r.number, number_masked: r.number_masked, has_recording: true })}><Link2 size={14} />Link to a lead</Button>
                  )}
                </div>
              </li>
            ))}
          </ul>
        )}
        {data && <Pager p={p} total={data.total} />}
      </Card>
      {linking && <LinkModal call={linking} onClose={() => setLinking(null)} onDone={() => { changed(linking); setLinking(null); }} />}
    </>
  );
}
