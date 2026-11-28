// Review queue: calls whose number matched no lead, or more than one. A person decides each one.
import { Ban, Link2, Trash2, UserPlus } from 'lucide-react';
import { useState } from 'react';
import { CountTabs } from '../../components/Filters.tsx';
import { Button, Card, CardHeader, Empty, Menu, useAction } from '../../components/ui.tsx';
import { api, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { ago, dateTime, prettyPhone } from '../../lib/format.ts';
import { useCallDelete } from './Delete.tsx';
import { CreateLeadModal, DismissModal, LinkModal, type CallTarget } from './Dialogs.tsx';
import {
  CallFilterBar, CallIcon, ListLoading, LoadError, MatchBadge, Pager, PlayButton, RecordingBadge, apiQuery, callLabel, callLength, contactWords, dateFiltered, numberText,
  playFromCall, usePlayer, useReloadOnChange, type CallParams, type Lookups, type QueueRow,
} from './shared.tsx';

interface QueueData { rows: QueueRow[]; total: number; counts: { unmatched: number; ambiguous: number; with_recording: number } }

const targetOf = (c: QueueRow): CallTarget => ({
  phone_call_id: c.phone_call_id, number: c.number, number_masked: c.number_masked, candidates: c.candidates,
  same_number_calls: c.same_number_calls, has_recording: Boolean(c.recording) || c.recording_status === 'parked',
});

function IgnoreList({ onChanged }: { onChanged: () => void }) {
  const { data, error, loading, reload } = useApi<{ numbers: { key: string; phone: string; note: string; created_by_name: string; created_at: string }[] }>('/call-ignored-numbers');
  const { busy, run } = useAction();
  const remove = async (key: string) => {
    const ok = await run(() => api.del(`/call-ignored-numbers/${encodeURIComponent(key)}`), 'Number taken off the ignore list. Its waiting calls are back in the review list.');
    if (ok) { void reload(); onChanged(); }
  };
  return (
    <Card className="mb-3">
      <CardHeader title="Ignored numbers" hint="Calls with these numbers stay out of the review list, and their recordings are never uploaded" />
      {loading ? <ListLoading rows={2} /> : error || !data ? <LoadError error={error} onRetry={() => void reload()} /> : !data.numbers.length
        ? <Empty title="No ignored numbers">To ignore a number, choose "Not a customer" on one of its calls and tick "Ignore this number".</Empty>
        : (
          <ul className="divide-y divide-line">
            {data.numbers.map((n) => (
              <li key={n.key} className="flex flex-wrap items-center justify-between gap-2 px-4 py-2.5 text-sm">
                <span className="min-w-0">
                  <span className="font-medium text-ink">{prettyPhone(n.phone)}</span>
                  <span className="block text-[13px] text-muted">{[n.note, n.created_by_name && `added by ${n.created_by_name}`, ago(n.created_at)].filter(Boolean).join(' · ')}</span>
                </span>
                <Button size="sm" disabled={busy} onClick={() => void remove(n.key)}>Stop ignoring</Button>
              </li>
            ))}
          </ul>
        )}
    </Card>
  );
}

export function QueueTab({ p, lookups }: { p: CallParams; lookups: Lookups }) {
  const { can } = useAuth();
  const { changed, stop } = usePlayer();
  const canDelete = can('calls.delete');
  const del = useCallDelete(() => { stop(); changed(); });
  const kind = p.get('kind') || 'unknown';
  const query = apiQuery(p, { todayDefault: false, keys: ['employee', 'team', 'type', 'status', 'recording', 'match', 'device', 'q'], extra: { kind }, paged: true });
  const { data, error, loading, reload } = useApi<QueueData>(`/phone-calls/queue?${query}`, ['leads']);
  const [dialog, setDialog] = useState<{ kind: 'link' | 'create' | 'dismiss'; call: CallTarget } | null>(null);
  useReloadOnChange(reload);
  const done = () => { changed(dialog?.call); setDialog(null); };
  const listen = can('recording.listen');
  const filtered = dateFiltered(p, false) || ['employee', 'team', 'type', 'status', 'recording', 'match', 'device', 'q'].some((k) => p.get(k));

  return (
    <>
      <p className="mb-3 text-sm text-muted">
        These calls could not be put on a lead automatically. Link each one to the right lead, create a lead from it, or set it aside. Nothing here creates a lead by itself.
      </p>
      <CountTabs label="Kind of caller" value={kind} onChange={(v) => p.set({ kind: v === 'unknown' ? '' : v })} tabs={[
        { value: 'unknown', label: 'Needs review', count: data && kind === 'unknown' ? data.counts.unmatched + data.counts.ambiguous : undefined },
        { value: 'partner', label: 'Channel partners' }, { value: 'staff', label: 'Staff' }, { value: 'ignored', label: 'Ignored numbers' },
        { value: 'hidden', label: 'Hidden numbers' }, { value: 'all', label: 'All' },
      ]} />
      <CallFilterBar p={p} lookups={lookups} todayDefault={false} show={['employee', 'team', 'type', 'status', 'recording', 'match']}
        shown={data?.total} noun={data?.total === 1 ? 'call' : 'calls'} searchPlaceholder="Number or employee" unplacedOnly />
      {kind === 'ignored' && <IgnoreList onChanged={() => void reload()} />}
      {canDelete && !!data?.total && (
        <p className="mb-3 text-right text-[13px]">
          <button type="button" className="font-medium text-red-700 hover:underline dark:text-red-400" onClick={() => void del.oldQueueCalls(kind)}>Delete all older than 30 days…</button>
        </p>
      )}
      <Card>
        {data && kind === 'unknown' && data.total > 0 && (
          <p className="border-b border-line px-4 py-2 text-[13px] text-muted">
            {data.counts.unmatched} with no lead found · {data.counts.ambiguous} matching more than one lead · {data.counts.with_recording} with a recording waiting
          </p>
        )}
        {loading && !data ? <ListLoading /> : error || !data ? <LoadError error={error} onRetry={() => void reload()} /> : !data.rows.length ? (
          filtered
            ? <Empty title="No calls match these filters"><Button size="sm" className="mt-2" onClick={() => p.reset('queue', { kind: p.get('kind') })}>Clear the filters</Button></Empty>
            : kind === 'unknown'
              ? <Empty title="Nothing is waiting for review">Every synced call is on a lead or has been set aside. New calls from unknown numbers appear here after the phone syncs.</Empty>
              : <Empty title="No calls of this kind are waiting" />
        ) : (
          <ul className="divide-y divide-line">
            {data.rows.map((c) => (
              <li key={c.key} className="px-4 py-3 text-sm hover:bg-surface-2/40">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0">
                    <p className="flex items-center gap-1.5 font-medium text-ink">
                      <CallIcon type={c.type} status={c.status} />
                      <span>{numberText(c.number)}</span>
                    </p>
                    <p className="text-[13px] text-muted">
                      {[callLabel(c.type, c.status), c.duration_seconds ? callLength(c.duration_seconds) : '', dateTime(c.started_at), c.employee.name, c.device?.name].filter(Boolean).join(' · ')}
                    </p>
                    {c.contact_kind && c.contact_kind !== 'hidden' && <p className="text-[13px] text-body">{contactWords(c.contact_kind, c.contact_label)}</p>}
                    {c.same_number_calls > 0 && <p className="text-[13px] text-body">{c.same_number_calls} more waiting {c.same_number_calls === 1 ? 'call' : 'calls'} with this number</p>}
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5">
                    <MatchBadge call={c} />
                    <RecordingBadge status={c.recording_status} />
                  </div>
                </div>
                {!!c.candidates.length && (
                  <div className="mt-2 rounded-lg bg-surface-2 px-3 py-2">
                    <p className="text-[13px] font-medium text-body">This number is on more than one lead. Which one was it?</p>
                    <ul className="mt-1 space-y-1">
                      {c.candidates.map((l) => (
                        <li key={l.id} className="flex flex-wrap items-center justify-between gap-2">
                          <span className="min-w-0 text-sm"><span className="font-medium text-ink">{l.name}</span><span className="text-muted"> · {[l.stage, l.project_name, l.owner_name && `with ${l.owner_name}`].filter(Boolean).join(' · ')}</span></span>
                          <Button size="sm" onClick={() => setDialog({ kind: 'link', call: { ...targetOf(c), candidates: [l] } })}><Link2 size={14} />This lead</Button>
                        </li>
                      ))}
                    </ul>
                  </div>
                )}
                {c.match_status === 'ambiguous' && !c.candidates.length && (
                  <p className="mt-2 text-[13px] text-muted">This number is on more than one lead, but they are leads you cannot see. Ask an admin to link this call.</p>
                )}
                <div className="mt-2 flex flex-wrap items-center gap-2">
                  <PlayButton item={playFromCall(c)} canListen={listen} />
                  {c.recording && !listen && <span className="text-[13px] text-muted">Ask an admin for permission to listen.</span>}
                  <Button size="sm" onClick={() => setDialog({ kind: 'link', call: targetOf(c) })}><Link2 size={14} />Link to a lead</Button>
                  {can('lead.create') && !!c.number && !c.candidates.length && c.match_status !== 'ambiguous' && <Button size="sm" onClick={() => setDialog({ kind: 'create', call: targetOf(c) })}><UserPlus size={14} />Create lead</Button>}
                  <Button size="sm" variant="ghost" onClick={() => setDialog({ kind: 'dismiss', call: targetOf(c) })}><Ban size={14} />Not a customer</Button>
                  {canDelete && (
                    <Menu label="More actions for this call" items={[
                      { label: 'Delete this call…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.calls([c.phone_call_id]) },
                      ...(c.recording ? [{ label: 'Delete only the recording…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.recordings([c.recording!.ref]) }] : []),
                    ]} />
                  )}
                </div>
              </li>
            ))}
          </ul>
        )}
        {data && <Pager p={p} total={data.total} />}
      </Card>
      {dialog?.kind === 'link' && <LinkModal call={dialog.call} onClose={() => setDialog(null)} onDone={done} />}
      {dialog?.kind === 'create' && <CreateLeadModal call={dialog.call} onClose={() => setDialog(null)} onDone={done} />}
      {dialog?.kind === 'dismiss' && <DismissModal call={dialog.call} onClose={() => setDialog(null)} onDone={done} />}
    </>
  );
}
