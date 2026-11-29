// The Recordings tab: every recording this person may see, with search, filters and pages.
// Tapping Play opens it in the sticky player at the bottom of the section.
import { Flag, Link2, Trash2 } from 'lucide-react';
import { useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { CountTabs, FilterPill } from '../../components/Filters.tsx';
import { ActionBar, Badge, Button, Card, Chip, Empty, Menu, Notice, cx, useCardLink } from '../../components/ui.tsx';
import { useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { dateTime } from '../../lib/format.ts';
import { RowCheck, filterOf, useCallDelete, usePicked } from './Delete.tsx';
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
/** Tapping a recording starts it in the player, for people who may listen. Others get a plain row. */
function RecordingLi({ r, canListen, children }: { r: RecordingRow; canListen: boolean; children: ReactNode }) {
  const { play } = usePlayer();
  const link = useCardLink({ onOpen: () => play(playFromRecording(r)), label: `Play the recording from ${dateTime(r.recorded_at ?? r.created_at)}`, disabled: !canListen });
  return <li {...link} className={cx(link.className, 'flex flex-wrap items-center gap-x-3 gap-y-2 px-4 py-2.5 pr-8 text-sm', !canListen && 'hover:bg-surface-2/60')}>{children}</li>;
}

export function RecordingsTab({ p, lookups }: { p: CallParams; lookups: Lookups }) {
  const { changed, stop } = usePlayer();
  const { can: allowed } = useAuth();
  const canDelete = allowed('calls.delete');
  const state = p.get('state') || 'filed';
  const flagged = p.get('flagged') === '1';
  const query = apiQuery(p, { todayDefault: false, keys: FILTER_KEYS, extra: { state, flagged: flagged ? '1' : '', ai: p.get('ai'), lead: p.get('lead') }, paged: true });
  const { data, error, loading, reload } = useApi<RecordingData>(`/call-recordings?${query}`, ['leads']);
  useReloadOnChange(reload);
  const [linking, setLinking] = useState<CallTarget | null>(null);
  const filtered = flagged || Boolean(p.get('ai')) || Boolean(p.get('lead')) || dateFiltered(p, false) || FILTER_KEYS.some((k) => p.get(k));
  const can = data?.can;
  const del = useCallDelete(() => { stop(); changed(); });
  const { picked, toggle, setAll, clear } = usePicked(data);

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
        <Chip pressed={flagged} icon={<Flag size={13} />} onClick={() => p.set({ flagged: flagged ? '' : '1' })}>Flagged only</Chip>
      </CallFilterBar>
      {p.get('lead') && (
        <p className="mb-3 text-sm text-body">Showing recordings of one lead only. <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.set({ lead: '' })}>Show all leads</button></p>
      )}
      <Card>
        {canDelete && data && data.rows.length > 0 && (
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-line px-4 py-2 text-[13px] text-muted">
            <label className="flex items-center gap-2"><RowCheck label="Select all recordings on this page" checked={picked.size === data.rows.length} onChange={(on) => setAll(data.rows.map((r) => r.ref), on)} />Select all on this page</label>
            {filtered && <button type="button" className="font-medium text-red-700 hover:underline dark:text-red-400" onClick={() => void del.recordingsByFilter(filterOf(query))}>Delete all {data.total} matching recordings…</button>}
          </div>
        )}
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
              <RecordingLi key={r.ref} r={r} canListen={data.can.listen && (!r.parked || data.can.manage)}>
                {canDelete && <RowCheck label={`Select the recording from ${dateTime(r.recorded_at ?? r.created_at)}`} checked={picked.has(r.ref)} onChange={(on) => toggle(r.ref, on)} />}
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
                  {canDelete && (
                    <Menu label="More actions for this recording" items={[
                      { label: 'Delete this recording…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.recordings([r.ref], r.lead?.name ?? '') },
                      ...(r.phone_call_id ? [{ label: 'Delete the whole call…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.calls([r.phone_call_id!], r.lead?.name ?? '') }] : []),
                      ...(r.ai && !r.parked ? [{ label: 'Delete only the AI results…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.ai(r.id) }] : []),
                    ]} />
                  )}
                </div>
              </RecordingLi>
            ))}
          </ul>
        )}
        {data && <Pager p={p} total={data.total} />}
      </Card>
      {canDelete && picked.size > 0 && (
        <ActionBar count={picked.size} onClear={clear}>
          <Button variant="danger" onClick={() => void del.recordings([...picked])}><Trash2 size={15} />Delete</Button>
        </ActionBar>
      )}
      {linking && <LinkModal call={linking} onClose={() => setLinking(null)} onDone={() => { changed(linking); setLinking(null); }} />}
    </>
  );
}
