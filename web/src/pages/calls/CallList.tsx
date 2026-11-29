// The Calls tab: every synced call, with all the filters. Overview cards open this list already filtered.
import { ArrowDown, ArrowUp, Ban, ChevronsUpDown, Download, Link2, PhoneForwarded, Trash2, Undo2, Unlink } from 'lucide-react';
import { useMemo, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { ActionBar, Badge, Button, Card, Chip, Empty, Menu, Modal, cx, useAction, useCardLink } from '../../components/ui.tsx';
import { api, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { dateTime } from '../../lib/format.ts';
import { RowCheck, filterOf, useCallDelete, usePicked } from './Delete.tsx';
import { DismissModal, LinkModal, type CallTarget } from './Dialogs.tsx';
import {
  AiBadge, CallFilterBar, CallIcon, ListLoading, LoadError, MatchBadge, Pager, PlayButton, RecordingBadge, SetupSteps, apiQuery, callLabel, callLength, contactWords,
  dateChoice, dateWords, numberText, playFromCall, usePlayer, useReloadOnChange, type CallParams, type CallRow, type Lookups,
} from './shared.tsx';

const MATCH_WORDS: Record<string, string> = {
  crm_call: 'Started from the Call button in the CRM', exact: "The number is the lead's main number", merged_number: 'The number belonged to a lead that was merged into this one',
  alternate: 'The number is saved on the lead as another number', late: 'Matched later, when the lead was added', manual: 'Linked by a person',
};
const AUDIT_WORDS: Record<string, string> = {
  'call.link': 'Linked to a lead', 'call.unlink': 'Taken off the lead', 'call.dismiss': 'Set aside', 'call.restore': 'Brought back', 'call.note': 'Note or tags changed',
};
const DISMISS_WORDS: Record<string, string> = { personal: 'Personal call', vendor: 'Vendor or supplier', wrong_number: 'Wrong number', other: 'Other' };

const targetOf = (c: CallRow): CallTarget => ({
  phone_call_id: c.phone_call_id, number: c.number, number_masked: c.number_masked, current_lead: c.lead ? { id: c.lead.id, name: c.lead.name } : null,
  has_recording: Boolean(c.recording) || c.recording_status === 'parked',
});

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return <div><dt className="text-[13px] text-muted">{label}</dt><dd className="text-ink">{children}</dd></div>;
}

function CallDetail({ id, onClose }: { id: number; onClose: () => void }) {
  const { can } = useAuth();
  const { changed } = usePlayer();
  const { data, error, loading, reload } = useApi<{ call: CallRow; audit: { action: string; actor: string; detail: string; created_at: string }[] }>(`/phone-calls/${id}`);
  const { busy, run } = useAction();
  const [dialog, setDialog] = useState<'' | 'link' | 'dismiss' | 'unlink'>('');
  const manage = can('recording.manage');
  const c = data?.call;
  const after = () => { setDialog(''); void reload(); changed(c ? { phone_call_id: c.phone_call_id, number: c.number } : undefined); };
  const unlink = async () => {
    const ok = await run(() => api.post(`/phone-calls/${id}/unlink`), 'Call taken off the lead. It is back in the review list.');
    if (ok) after();
  };
  const restore = async () => {
    const ok = await run(() => api.post(`/phone-calls/${id}/restore`), 'Call brought back.');
    if (ok) after();
  };

  if (dialog === 'link' && c) return <LinkModal call={targetOf(c)} onClose={() => setDialog('')} onDone={after} />;
  if (dialog === 'dismiss' && c) return <DismissModal call={targetOf(c)} onClose={() => setDialog('')} onDone={after} />;
  return (
    <Modal title="Call details" onClose={onClose} wide>
      {loading ? <ListLoading rows={3} /> : error || !c ? <LoadError error={error} onRetry={() => void reload()} /> : (
        <div className="space-y-4 text-sm">
          <div className="flex flex-wrap items-center gap-2">
            <CallIcon type={c.type} status={c.status} size={18} />
            <span className="font-medium text-ink">{callLabel(c.type, c.status)}</span>
            <MatchBadge call={c} />
            <RecordingBadge status={c.recording_status} />
            {c.ai && <AiBadge status={c.ai.status} />}
          </div>
          <dl className="grid gap-x-4 gap-y-2 sm:grid-cols-2">
            <Fact label="Number">{numberText(c.number)}{c.number_masked && <span className="text-muted"> (hidden for your role)</span>}</Fact>
            <Fact label="When">{dateTime(c.started_at)}</Fact>
            <Fact label="Length">{c.status === 'answered' ? callLength(c.duration_seconds) : c.status === 'unknown' ? 'Not known yet. The phone has sent the recording but not its call list.' : 'Not answered'}</Fact>
            <Fact label="Employee">{c.employee.name}</Fact>
            <Fact label="Phone">{c.device?.name ?? 'Not known'}{c.sim_id && <span className="text-muted" title="A short code that tells the SIM cards in this phone apart. It is not the SIM's number."> · SIM code {c.sim_id}</span>}</Fact>
            <Fact label="Lead">
              {c.lead ? <Link className="font-medium text-brand-ink hover:underline" to={`/leads/${c.lead.id}`}>{c.lead.name}</Link>
                : c.lead_hidden ? 'On a lead you cannot see' : c.contact_kind ? contactWords(c.contact_kind, c.contact_label) : 'Not linked to a lead'}
              {c.lead?.project_name && <span className="text-muted"> · {c.lead.project_name}</span>}
            </Fact>
            {c.match_status === 'matched' && MATCH_WORDS[c.match_method] && <Fact label="How it was matched">{MATCH_WORDS[c.match_method]}</Fact>}
            {c.dismissed && <Fact label="Set aside as">{DISMISS_WORDS[c.dismiss_reason] ?? 'Not a customer call'}</Fact>}
          </dl>
          {c.note && <div><p className="text-[13px] text-muted">Note</p><p className="whitespace-pre-wrap text-ink">{c.note}</p></div>}
          {!!c.tags.length && <div className="flex flex-wrap gap-1.5">{c.tags.map((t) => <Badge key={t}>{t}</Badge>)}</div>}
          {c.ai?.summary && <div><p className="text-[13px] text-muted">AI summary</p><p className="text-ink">{c.ai.summary}</p></div>}

          {manage && !c.lead_hidden && (
            dialog === 'unlink' ? (
              <div className="rounded-lg bg-surface-2 p-3">
                <p className="text-body">Take this call off {c.lead?.name ?? 'its lead'}? Its recording goes back to the review list, and any AI summary of it is removed.</p>
                <div className="mt-2 flex gap-2">
                  <Button size="sm" onClick={() => setDialog('')}>Cancel</Button>
                  <Button size="sm" variant="danger" busy={busy} onClick={() => void unlink()}>Take off the lead</Button>
                </div>
              </div>
            ) : (
              <div className="flex flex-wrap gap-2">
                {c.dismissed
                  ? <Button size="sm" busy={busy} onClick={() => void restore()}><Undo2 size={14} />Bring back</Button>
                  : <Button size="sm" onClick={() => setDialog('link')}><Link2 size={14} />{c.match_status === 'matched' ? 'Move to another lead' : 'Link to a lead'}</Button>}
                {c.match_status === 'matched' && <Button size="sm" onClick={() => setDialog('unlink')}><Unlink size={14} />Take off the lead</Button>}
                {c.match_status !== 'matched' && !c.dismissed && <Button size="sm" variant="ghost" onClick={() => setDialog('dismiss')}><Ban size={14} />Not a customer</Button>}
              </div>
            )
          )}

          {!!data.audit.length && (
            <div>
              <p className="text-[13px] font-medium text-body">What was done with this call</p>
              <ul className="mt-1 divide-y divide-line">
                {data.audit.map((a, i) => (
                  <li key={i} className="flex items-baseline justify-between gap-3 py-1.5">
                    <span className="min-w-0"><span className="font-medium text-ink">{a.actor}</span> <span className="text-body">· {AUDIT_WORDS[a.action] ?? a.action}</span></span>
                    <span className="shrink-0 text-[13px] text-muted">{dateTime(a.created_at)}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      )}
    </Modal>
  );
}

/** Tapping a call opens its lead, or the call details when it is not on a lead (or the lead is hidden). */
function useCallOpen(c: CallRow, onDetails: (id: number) => void) {
  const who = c.lead?.name ?? numberText(c.number);
  return useCardLink(c.lead
    ? { to: `/leads/${c.lead.id}`, label: `Open lead ${c.lead.name}, call at ${dateTime(c.started_at)}` }
    : { onOpen: () => onDetails(c.phone_call_id), label: `Open details of the call with ${who}` });
}

type SortKey = 'who' | 'when' | 'length' | 'employee';

/** A column title that reorders the calls on this page. */
function SortHead({ label, k, sort, onSort }: { label: string; k: SortKey; sort: { k: SortKey; dir: 1 | -1 } | null; onSort: (k: SortKey) => void }) {
  const on = sort?.k === k;
  return (
    <th className="px-2 py-2 font-medium" aria-sort={on ? (sort.dir === 1 ? 'ascending' : 'descending') : 'none'}>
      <button type="button" onClick={() => onSort(k)} title="Sorts the calls on this page" className={cx('-ml-1 inline-flex min-h-8 items-center gap-1 rounded-md px-1 uppercase hover:text-ink', on && 'text-ink')}>
        {label}
        {on ? (sort.dir === 1 ? <ArrowUp size={12} /> : <ArrowDown size={12} />) : <ChevronsUpDown size={12} className="opacity-50" />}
      </button>
    </th>
  );
}

/** A table row. A row cannot be a link (it would break the table), so it keeps the tap and the pointer, and the name and Details button stay the keyboard way in. */
function CallTr({ c, onDetails, children }: { c: CallRow; onDetails: (id: number) => void; children: ReactNode }) {
  const { role: _r, tabIndex: _t, 'aria-label': _a, className: _c, onKeyDown: _k, ...tap } = useCallOpen(c, onDetails);
  return <tr {...tap} className={cx('cursor-pointer align-middle hover:bg-surface-2/60', c.dismissed && 'opacity-70')}>{children}</tr>;
}

function CallLi({ c, onDetails, children }: { c: CallRow; onDetails: (id: number) => void; children: ReactNode }) {
  const link = useCallOpen(c, onDetails);
  return <li {...link} className={cx(link.className, 'flex flex-wrap items-center gap-x-3 gap-y-2 px-4 py-2.5 pr-8 text-sm', c.dismissed && 'opacity-70')}>{children}</li>;
}

export function CallsTab({ p, lookups }: { p: CallParams; lookups: Lookups }) {
  const { can } = useAuth();
  const showDismissed = p.get('dismissed') === '1';
  const toCallBack = p.get('to_call_back') === '1';
  const query = apiQuery(p, {
    todayDefault: true, keys: ['employee', 'team', 'project', 'source', 'type', 'status', 'recording', 'match', 'device', 'to_call_back', 'min_duration', 'q'],
    extra: { dismissed: showDismissed ? '1' : '' }, paged: true,
  });
  const { data, error, loading, reload } = useApi<{ rows: CallRow[]; total: number }>(`/phone-calls?${query}`, ['leads']);
  useReloadOnChange(reload);
  const [open, setOpen] = useState<number | null>(null);
  const [linking, setLinking] = useState<CallTarget | null>(null);
  const { changed, stop } = usePlayer();
  const manage = can('recording.manage');
  const listen = can('recording.listen');
  const canDelete = can('calls.delete');
  const del = useCallDelete(() => { stop(); changed(); });
  const { picked, toggle, setAll, clear } = usePicked(data);
  const filtered = ['employee', 'team', 'project', 'source', 'type', 'status', 'recording', 'match', 'device', 'to_call_back', 'min_duration', 'q'].some((k) => p.get(k));
  const when = dateWords(dateChoice(p, true));

  const [sort, setSort] = useState<{ k: SortKey; dir: 1 | -1 } | null>(null);
  const sortBy = (k: SortKey) => setSort((s) => (s?.k === k ? (s.dir === 1 ? { k, dir: -1 } : null) : { k, dir: 1 }));
  const rows = useMemo(() => {
    const list = data?.rows ?? [];
    if (!sort) return list;
    const val = (c: CallRow): string | number => sort.k === 'who' ? (c.lead?.name ?? c.number ?? '').toLowerCase()
      : sort.k === 'when' ? c.started_at : sort.k === 'length' ? (c.duration_seconds ?? 0) : c.employee.name.toLowerCase();
    return [...list].sort((x, y) => (val(x) < val(y) ? -1 : val(x) > val(y) ? 1 : 0) * sort.dir);
  }, [data, sort]);
  const badges = (c: CallRow) => (
    <>
      <MatchBadge call={c} />
      {c.needs_callback && <Badge tone="red">To call back</Badge>}
      {c.recording_status !== 'none' && <RecordingBadge status={c.recording_status} />}
      {c.recording?.flagged && <Badge tone="red">Flagged</Badge>}
    </>
  );
  const actions = (c: CallRow) => (
    <>
      <PlayButton item={playFromCall(c)} canListen={listen} />
      {manage && !c.lead && !c.lead_hidden && !c.dismissed && c.match_status !== 'matched' && (
        <Button size="sm" onClick={() => setLinking(targetOf(c))}><Link2 size={14} />Link</Button>
      )}
      <Button size="sm" variant="ghost" onClick={() => setOpen(c.phone_call_id)}>Details</Button>
      {canDelete && (
        <Menu label="More actions for this call" items={[
          { label: 'Delete this call…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.calls([c.phone_call_id], c.lead?.name ?? '') },
          ...(c.recording ? [{ label: 'Delete only the recording…', icon: <Trash2 size={16} />, danger: true, onClick: () => void del.recordings([c.recording!.ref], c.lead?.name ?? '') }] : []),
        ]} />
      )}
    </>
  );

  return (
    <>
      <CallFilterBar p={p} lookups={lookups} todayDefault show={['employee', 'team', 'project', 'source', 'type', 'status', 'recording', 'match', 'min_duration']}
        shown={data?.total} noun={data?.total === 1 ? 'call' : 'calls'} searchPlaceholder="Number, lead or employee">
        <Chip pressed={toCallBack} icon={<PhoneForwarded size={13} />} onClick={() => p.set({ to_call_back: toCallBack ? '' : '1' })}>
          To call back
        </Chip>
        <Chip pressed={showDismissed} onClick={() => p.set({ dismissed: showDismissed ? '' : '1' })}>
          {showDismissed ? 'Showing set-aside calls too' : 'Show set-aside calls'}
        </Chip>
        <a href={`/api/call-monitor/export.xlsx?${query}`} className="inline-flex h-9 items-center gap-1.5 rounded-xl border border-line bg-surface px-3 text-[13px] font-medium text-ink hover:bg-surface-2">
          <Download size={14} />Export Excel
        </a>
      </CallFilterBar>
      <Card>
        {canDelete && data && data.rows.length > 0 && (
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-line px-4 py-2 text-[13px] text-muted">
            <label className="flex items-center gap-2"><RowCheck label="Select all calls on this page" checked={picked.size === data.rows.length} onChange={(on) => setAll(data.rows.map((r) => String(r.phone_call_id)), on)} />Select all on this page</label>
            {filtered && <button type="button" className="font-medium text-red-700 hover:underline dark:text-red-400" onClick={() => void del.callsByFilter(filterOf(query))}>Delete all {data.total} matching calls…</button>}
          </div>
        )}
        {loading && !data ? <ListLoading /> : error || !data ? <LoadError error={error} onRetry={() => void reload()} /> : !data.rows.length ? (
          filtered
            ? <Empty art="search" title={`No calls ${when} match these filters`}><Button size="sm" className="mt-2" onClick={() => p.reset('calls', { date: p.get('date'), from: p.get('from'), to: p.get('to'), dismissed: p.get('dismissed') })}>Clear the filters</Button></Empty>
            : (
              <Empty art="phone" title={`No calls were synced ${when}`}>
                Calls appear here after a company phone syncs.
                <SetupSteps steps={[
                  <>Open the <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.go('phones')}>Phones tab</button> and check each phone is signed in and online.</>,
                  'If only calls started from the CRM Call button should be listed, nothing else is needed. To list every call on company phones, an admin changes this in Settings, Calls and AI.',
                  'Pick a longer date range above to see older calls.',
                ]} />
              </Empty>
            )
        ) : (
          <>
            {/* Desktop: a proper table. Sorting only reorders the calls on this page. */}
            <div className="scroll-thin hidden overflow-x-auto md:block">
              <table className="w-full text-sm">
                <thead>
                  <tr className="text-left">
                    {canDelete && <th className="w-10 px-4 py-2"><span className="sr-only">Select</span></th>}
                    <SortHead label="Call" k="who" sort={sort} onSort={sortBy} />
                    <SortHead label="When" k="when" sort={sort} onSort={sortBy} />
                    <SortHead label="Length" k="length" sort={sort} onSort={sortBy} />
                    <SortHead label="Employee" k="employee" sort={sort} onSort={sortBy} />
                    <th className="px-2 py-2 font-medium">Status</th>
                    <th className="px-4 py-2 text-right font-medium"><span className="sr-only">Actions</span></th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((c) => (
                    <CallTr key={c.key} c={c} onDetails={setOpen}>
                      {canDelete && <td className="px-4 py-2"><RowCheck label={`Select the call at ${dateTime(c.started_at)}`} checked={picked.has(String(c.phone_call_id))} onChange={(on) => toggle(String(c.phone_call_id), on)} /></td>}
                      <td className="px-2 py-2">
                        <div className="max-w-[20rem] min-w-40">
                        <p className="flex items-center gap-1.5 font-medium text-ink">
                          <CallIcon type={c.type} status={c.status} />
                          {c.lead
                            ? <Link className="truncate hover:underline" to={`/leads/${c.lead.id}`}>{c.lead.name}</Link>
                            : <span className="truncate">{c.lead_hidden ? 'A lead you cannot see' : numberText(c.number)}</span>}
                        </p>
                        <p className="truncate text-[13px] text-muted">
                          {[callLabel(c.type, c.status), c.lead && c.number ? numberText(c.number) : '', c.device?.name].filter(Boolean).join(' · ')}
                        </p>
                        {!c.lead && c.contact_kind && c.contact_kind !== 'hidden' && <p className="truncate text-[13px] text-body">{contactWords(c.contact_kind, c.contact_label)}</p>}
                        {c.ai?.summary && <p className="line-clamp-1 text-[13px] text-body">{c.ai.summary}</p>}
                        </div>
                      </td>
                      <td className="px-2 py-2 whitespace-nowrap text-body">{dateTime(c.started_at)}</td>
                      <td className="px-2 py-2 whitespace-nowrap text-body">{c.status === 'answered' ? callLength(c.duration_seconds) : <span className="text-muted">None</span>}</td>
                      <td className="px-2 py-2 whitespace-nowrap text-body">{c.employee.name}</td>
                      <td className="px-2 py-2"><div className="flex flex-wrap items-center gap-1.5">{badges(c)}</div></td>
                      <td className="px-4 py-2"><div className="flex items-center justify-end gap-1.5">{actions(c)}</div></td>
                    </CallTr>
                  ))}
                </tbody>
              </table>
            </div>
            {/* Phones: the card list. */}
            <ul className="divide-y divide-line md:hidden">
              {rows.map((c) => (
                <CallLi key={c.key} c={c} onDetails={setOpen}>
                  {canDelete && <RowCheck label={`Select the call at ${dateTime(c.started_at)}`} checked={picked.has(String(c.phone_call_id))} onChange={(on) => toggle(String(c.phone_call_id), on)} />}
                  <div className="min-w-0 flex-1 basis-64">
                    <p className="flex items-center gap-1.5 font-medium text-ink">
                      <CallIcon type={c.type} status={c.status} />
                      {c.lead
                        ? <Link className="truncate hover:underline" to={`/leads/${c.lead.id}`}>{c.lead.name}</Link>
                        : <span className="truncate">{c.lead_hidden ? 'A lead you cannot see' : numberText(c.number)}</span>}
                      {c.lead && c.number && <span className="truncate font-normal text-muted">{numberText(c.number)}</span>}
                    </p>
                    <p className="truncate text-[13px] text-muted">
                      {[callLabel(c.type, c.status), c.status === 'answered' ? callLength(c.duration_seconds) : '', dateTime(c.started_at), c.employee.name, c.device?.name].filter(Boolean).join(' · ')}
                    </p>
                    {!c.lead && c.contact_kind && c.contact_kind !== 'hidden' && <p className="truncate text-[13px] text-body">{contactWords(c.contact_kind, c.contact_label)}</p>}
                    {c.ai?.summary && <p className="line-clamp-1 text-[13px] text-body">{c.ai.summary}</p>}
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5">{badges(c)}</div>
                  <div className="flex items-center gap-1.5">{actions(c)}</div>
                </CallLi>
              ))}
            </ul>
          </>
        )}
        {data && <Pager p={p} total={data.total} />}
      </Card>
      {canDelete && picked.size > 0 && (
        <ActionBar count={picked.size} onClear={clear}>
          <Button variant="danger" onClick={() => void del.calls([...picked].map(Number))}><Trash2 size={15} />Delete</Button>
        </ActionBar>
      )}
      {linking && <LinkModal call={linking} onClose={() => setLinking(null)} onDone={() => { changed(linking); setLinking(null); }} />}
      {open !== null && <CallDetail id={open} onClose={() => setOpen(null)} />}
    </>
  );
}
