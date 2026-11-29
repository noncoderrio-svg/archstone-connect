// The Overview tab: the cards from the owner's brief (each one opens the matching list), calls by hour,
// what needs attention, the employee table and storage. All numbers come from the server for the chosen dates.
import { Clock, CloudOff, CloudUpload, Download, Hourglass, Link2Off, Mic, Phone, PhoneForwarded, PhoneIncoming, PhoneMissed, PhoneOutgoing, UserX, WifiOff } from 'lucide-react';
import { useRef, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { ROLE_LABELS, type Role } from '../../../../shared/domain.ts';
import { BarList, StackBar } from '../../components/Charts.tsx';
import { Badge, Button, Card, CardHeader, Empty, Notice, Stat, StatusDot, cx, type Accent } from '../../components/ui.tsx';
import { useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { ago } from '../../lib/format.ts';
import {
  CallFilterBar, ListLoading, LoadError, SetupSteps, apiQuery, callLength, dateChoice, dateWords, fileSize, useReloadOnChange, type CallParams, type Lookups,
} from './shared.tsx';

interface OverviewData {
  scope: 'crm_only' | 'all';
  cards: Record<'total' | 'incoming' | 'outgoing' | 'missed' | 'rejected' | 'answered' | 'not_answered' | 'talk_seconds' | 'recordings_captured' | 'recordings_uploaded'
    | 'uploads_pending' | 'uploads_failed' | 'unmatched' | 'ambiguous' | 'employees_no_calls' | 'devices_offline' | 'devices_total' | 'flagged', number>;
  to_call_back?: number;
  unmatched_listed?: number;
  ai_temperatures?: Record<string, number>;
  conversions?: { leads_called: number; leads_visited: number; leads_booked: number };
  daily_targets?: { calls: number; talk_minutes: number };
  employees_no_calls: { id: number; name: string }[];
  devices_offline: { id: number; name: string; user_name: string; last_seen_at: string | null }[];
  by_hour: { hour: number; incoming: number; outgoing: number; missed: number }[];
  storage: { recordings: number; bytes: number; parked: number; parked_bytes: number; limit_mb: number; disk_free_bytes: number; retention_days: number };
}
interface EmployeeRow {
  user_id: number; name: string; role: string; team: string;
  device: { id: number; name: string; model: string; online: boolean; last_seen_at: string | null; battery_percent: number | null; compat_status: string; call_state?: string } | null;
  total: number; incoming: number; outgoing: number; missed: number; rejected: number; connected: number; to_call_back?: number; talk_seconds: number; avg_seconds: number;
  recordings: number; recording_upload_rate: number | null; unmatched: number; follow_ups_done: number; last_call_at: string | null; last_activity_at: string | null;
  daily_call_target?: number; daily_talk_minutes_target?: number; call_state?: string;
}

const FILTER_KEYS = ['employee', 'team', 'project', 'source', 'type', 'status', 'recording', 'match', 'device'] as const;

/** One overview card. It opens the list that makes up its number. */
function Tile({ label, value, hint, alert, tone, icon, onClick }: { label: string; value: number | string; hint?: string; alert?: boolean; tone?: Accent; icon?: ReactNode; onClick: () => void }) {
  return <Stat label={label} value={value} hint={hint} tone={alert ? 'alert' : tone} icon={icon} onClick={onClick} />;
}

const hourWords = (h: number) => {
  const text = (n: number) => `${n % 12 || 12} ${n % 24 < 12 ? 'am' : 'pm'}`;
  return `${text(h)} to ${text(h + 1)}`;
};

function EmployeeTable({ p, query }: { p: CallParams; query: string }) {
  const { data, error, loading, reload } = useApi<{ rows: EmployeeRow[] }>(`/call-monitor/employees?${query}`, ['leads']);
  useReloadOnChange(reload);
  const idle = p.get('idle') === '1';
  const rows = (data?.rows ?? []).filter((r) => !idle || r.total === 0);
  const head = 'px-2 py-2 text-right font-medium';
  const cell = 'px-2 py-2 text-right tabular-nums';
  return (
    <Card>
      <CardHeader title="Employees" hint="People who hold a company phone, or made calls in these dates"
        action={idle ? <Button size="sm" onClick={() => p.set({ idle: '' })}>Show everyone</Button> : undefined} />
      {loading && !data ? <ListLoading rows={3} /> : error || !data ? <LoadError error={error} onRetry={() => void reload()} /> : !rows.length ? (
        idle
          ? <Empty title="Everyone with a company phone made calls in these dates" />
          : (
            <Empty title="No company phones are signed in yet">
              An employee shows here once they sign in to the Call Sync app on their company phone.
              <SetupSteps steps={[
                <>An admin uploads the Call Sync app in the <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.go('phones')}>Phones tab</button>.</>,
                'Each employee installs it on the company phone and signs in with their CRM email and password.',
                'The app guides them through the permissions and a test call.',
              ]} />
            </Empty>
          )
      ) : (
        <div className="scroll-thin max-h-[34rem] overflow-auto">
          <table className="w-full min-w-[68rem] text-sm">
            <thead>
              <tr className="sticky top-0 z-10 border-b border-line bg-surface-2 text-left text-[13px] text-muted">
                <th className="px-4 py-2 font-medium">Employee</th>
                <th className="px-2 py-2 font-medium">Phone & Live status</th>
                {['Total', 'Incoming', 'Outgoing', 'Missed', 'To call back', 'Connected', 'Talk time', 'Average', 'Recorded', 'Follow-ups done'].map((h) => <th key={h} className={head}>{h}</th>)}
                <th className="px-4 py-2 text-right font-medium">Last activity</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.user_id} className="border-b border-line last:border-0">
                  <td className="px-4 py-2">
                    <button type="button" className="text-left font-medium text-ink hover:underline" title="See this person's calls" onClick={() => p.go('calls', { employee: String(r.user_id) })}>{r.name}</button>
                    <span className="block text-xs text-muted">{[ROLE_LABELS[r.role as Role] ?? r.role, r.team].filter(Boolean).join(' · ')}</span>
                  </td>
                  <td className="px-2 py-2">
                    {r.device ? (
                      <>
                        <span className="flex flex-wrap items-center gap-1.5 text-ink">
                          <StatusDot tone={r.device.online ? 'ok' : 'danger'} />
                          <span className="max-w-40 truncate">{r.device.name}</span>
                          {r.call_state === 'offhook' && <Badge tone="green">On call</Badge>}
                          {r.call_state === 'ringing' && <Badge tone="amber">Ringing</Badge>}
                        </span>
                        <span className="block text-xs text-muted">
                          {r.device.online ? (r.call_state === 'offhook' ? 'On call now' : r.call_state === 'ringing' ? 'Ringing now' : 'Online · Available') : `Offline${r.device.last_seen_at ? `, seen ${ago(r.device.last_seen_at)}` : ''}`}
                          {r.device.battery_percent != null && ` · ${r.device.battery_percent}% battery`}
                        </span>
                      </>
                    ) : <span className="text-muted">No phone signed in</span>}
                  </td>
                  <td className={cx(cell, 'font-medium text-ink')}>
                    {r.total}
                    {r.daily_call_target ? <span className="block text-xs font-normal text-muted">of {r.daily_call_target} target</span> : null}
                  </td>
                  <td className={cell}>{r.incoming}</td>
                  <td className={cell}>{r.outgoing}</td>
                  <td className={cell}>{r.missed + r.rejected ? <span title={`${r.missed} missed, ${r.rejected} rejected`}>{r.missed + r.rejected}</span> : 0}</td>
                  <td className={cell}>
                    {(r.to_call_back ?? 0) > 0 ? (
                      <button type="button" className="font-medium text-red-700 hover:underline dark:text-red-400" onClick={() => p.go('calls', { employee: String(r.user_id), to_call_back: '1' })}>
                        {r.to_call_back}
                      </button>
                    ) : 0}
                  </td>
                  <td className={cell}>{r.connected}</td>
                  <td className={cell}>
                    {r.talk_seconds ? callLength(r.talk_seconds) : '—'}
                    {r.daily_talk_minutes_target ? <span className="block text-xs text-muted">of {r.daily_talk_minutes_target}m</span> : null}
                  </td>
                  <td className={cell}>{r.avg_seconds ? callLength(r.avg_seconds) : '—'}</td>
                  <td className={cell} title="Answered calls that have a recording in the CRM">{r.recording_upload_rate == null ? '—' : `${r.recording_upload_rate}%`}<span className="block text-xs text-muted">{r.recordings} {r.recordings === 1 ? 'file' : 'files'}</span></td>
                  <td className={cell}>{r.follow_ups_done}</td>
                  <td className="px-4 py-2 text-right text-[13px] whitespace-nowrap text-muted">
                    {r.last_activity_at ? ago(r.last_activity_at) : '—'}
                    {r.last_call_at && <span className="block text-xs">last call {ago(r.last_call_at)}</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

export function OverviewTab({ p, lookups }: { p: CallParams; lookups: Lookups }) {
  const { can } = useAuth();
  const query = apiQuery(p, { todayDefault: true, keys: FILTER_KEYS });
  const { data, error, loading, reload } = useApi<OverviewData>(`/call-monitor/overview?${query}`, ['leads']);
  useReloadOnChange(reload);
  const table = useRef<HTMLDivElement>(null);
  const choice = dateChoice(p, true);
  const when = dateWords(choice);
  // The tabs that show all dates by default must be told the dates these numbers are for.
  const dates = { date: choice, from: p.get('from'), to: p.get('to') };
  const carried = Object.fromEntries(['type', 'status', 'recording', 'match', 'device'].map((k) => [k, p.get(k)]));
  const toCalls = (patch: Record<string, string> = {}) => p.go('calls', { ...carried, ...patch });
  const manage = can('recording.manage');
  // The same address p.go('calls', ...) would make, so the chart parts can be real links.
  const callsUrl = (patch: Record<string, string>) => {
    const q = new URLSearchParams({ tab: 'calls' });
    for (const k of ['date', 'from', 'to', 'employee', 'team', 'project', 'source']) { const v = p.get(k); if (v) q.set(k, v); }
    for (const [k, v] of Object.entries({ ...carried, ...patch })) { if (v) q.set(k, v); else q.delete(k); }
    return `?${q.toString()}`;
  };

  const bar = (
    <CallFilterBar p={p} lookups={lookups} todayDefault show={['employee', 'team', 'project', 'source', 'type', 'status', 'recording']}>
      <a href={`/api/call-monitor/export.xlsx?${query}`} className="inline-flex h-9 items-center gap-1.5 rounded-xl border border-line bg-surface px-3 text-[13px] font-medium text-ink hover:bg-surface-2">
        <Download size={14} />Export Excel
      </a>
    </CallFilterBar>
  );
  if (loading && !data) return <>{bar}<Card><ListLoading /></Card></>;
  if (error || !data) return <>{bar}<Card><LoadError error={error} onRetry={() => void reload()} /></Card></>;

  const c = data.cards;
  const hours = data.by_hour.filter((h) => h.incoming + h.outgoing + h.missed > 0);
  // With an employee or team picked, "no phones" only describes that choice, not the whole company.
  const notStarted = c.devices_total === 0 && c.total === 0 && !p.get('employee') && !p.get('team') && !p.get('device');
  const st = data.storage;

  return (
    <>
      {bar}
      {data.scope === 'crm_only' && (
        <div className="mb-3">
          <Notice>
            Only calls started from the CRM are synced. To sync every call on company phones, change it in{' '}
            {can('settings.manage') ? <Link className="font-medium underline" to="/settings">Settings, Calls and AI</Link> : 'Settings, Calls and AI (ask an admin)'}.
          </Notice>
        </div>
      )}
      {notStarted && (
        <Card className="mb-3">
          <Empty art="phone" title={manage ? 'No company phone is connected yet' : 'No company phone on your team is connected yet'}>
            The numbers below fill in once phones start syncing.
            <SetupSteps steps={[
              manage
                ? <>Open the <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.go('phones')}>Phones tab</button> and upload the Call Sync app file.</>
                : <>An admin uploads the Call Sync app file in the <button type="button" className="font-medium text-brand-ink hover:underline" onClick={() => p.go('phones')}>Phones tab</button>.</>,
              'Install the app on each company phone and sign in with that employee\'s CRM account. One phone belongs to one employee.',
              'Follow the app\'s setup steps and make the test call. The Phones tab shows the result for that phone model.',
            ]} />
          </Empty>
        </Card>
      )}

      <div className="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-4">
        <Tile tone="brand" icon={<Phone size={18} />} label={`Total calls ${when}`} value={c.total} hint={`${c.answered} answered`} onClick={() => toCalls()} />
        <Tile tone="ok" icon={<PhoneIncoming size={18} />} label="Incoming" value={c.incoming} onClick={() => toCalls({ type: 'incoming' })} />
        <Tile tone="info" icon={<PhoneOutgoing size={18} />} label="Outgoing" value={c.outgoing} hint={c.not_answered ? `${c.not_answered} not answered` : undefined} onClick={() => toCalls({ type: 'outgoing' })} />
        <Tile tone="danger" icon={<PhoneMissed size={18} />} label="Missed" value={c.missed} alert={c.missed > 0} hint={c.rejected ? `plus ${c.rejected} rejected` : undefined} onClick={() => toCalls({ type: 'missed' })} />
        <Tile tone="danger" icon={<PhoneForwarded size={18} />} label="To call back" value={data.to_call_back ?? 0} alert={(data.to_call_back ?? 0) > 0} hint="missed, not returned yet" onClick={() => toCalls({ to_call_back: '1' })} />
        <Tile tone="violet" icon={<Clock size={18} />} label="Total talk time" value={c.talk_seconds ? callLength(c.talk_seconds) : '0m'} hint="answered calls" onClick={() => toCalls({ status: 'answered' })} />
        <Tile tone="gold" icon={<Mic size={18} />} label="Recordings captured" value={c.recordings_captured}
          hint={c.recordings_captured > c.recordings_uploaded ? `${c.recordings_captured - c.recordings_uploaded} still on the phone` : 'calls with a recording'}
          onClick={() => toCalls({ recording: 'captured' })} />
        <Tile tone="ok" icon={<CloudUpload size={18} />} label="Recordings uploaded" value={c.recordings_uploaded} hint="safely in the CRM" onClick={() => toCalls({ recording: 'with' })} />
        <Tile tone="warn" icon={<Hourglass size={18} />} label="Uploads waiting" value={c.uploads_pending} hint="on the phones right now" onClick={() => p.go('phones', { health: 'waiting' })} />
        <Tile tone="danger" icon={<CloudOff size={18} />} label="Uploads failed" value={c.uploads_failed} alert={c.uploads_failed > 0} hint="on the phones right now" onClick={() => p.go('phones', { health: 'failed' })} />
        {/* Managers open the review queue, which holds both kinds. Everyone else opens the call list, which can show
            one kind at a time, so their number counts just the calls that list shows (like Missed, "plus N rejected"). */}
        {manage ? (
          <Tile tone="warn" icon={<Link2Off size={18} />} label="Unmatched calls" value={c.unmatched + c.ambiguous} alert={c.unmatched + c.ambiguous > 0}
            hint={c.ambiguous ? `${c.ambiguous} match more than one lead` : 'no lead found for the number'}
            onClick={() => p.go('queue', dates)} />
        ) : (
          <Tile tone="warn" icon={<Link2Off size={18} />} label="Unmatched calls" value={data.unmatched_listed ?? 0} alert={(data.unmatched_listed ?? 0) > 0}
            hint={c.ambiguous ? `plus ${c.ambiguous} matching more than one lead` : 'no lead found for the number'}
            onClick={() => toCalls({ match: 'unmatched' })} />
        )}
        <Tile tone="muted" icon={<UserX size={18} />} label="Employees with no calls" value={c.employees_no_calls} alert={c.employees_no_calls > 0} hint="hold a phone, made no call"
          onClick={() => { p.set({ idle: '1' }); table.current?.scrollIntoView({ behavior: 'smooth', block: 'start' }); }} />
        <Tile tone="danger" icon={<WifiOff size={18} />} label="Phones offline" value={c.devices_offline} alert={c.devices_offline > 0} hint={`of ${c.devices_total} signed in`} onClick={() => p.go('phones', { health: 'offline' })} />
      </div>

      {c.total > 0 && (
        <div className="mt-3 grid gap-3 lg:grid-cols-2">
          <Card>
            <CardHeader title={`Call mix ${when}`} hint="Tap a colour to open those calls" />
            <div className="px-4 pb-4">
              <StackBar label={`Calls ${when}: ${c.incoming} incoming, ${c.outgoing} outgoing, ${c.missed} missed, ${c.rejected} rejected`} parts={[
                { label: 'Incoming', value: c.incoming, tone: 'ok', to: callsUrl({ type: 'incoming' }) },
                { label: 'Outgoing', value: c.outgoing, tone: 'brand', to: callsUrl({ type: 'outgoing' }) },
                { label: 'Missed', value: c.missed, tone: 'danger', to: callsUrl({ type: 'missed' }) },
                { label: 'Rejected', value: c.rejected, tone: 'warn', to: callsUrl({ type: 'rejected' }) },
              ]} />
            </div>
          </Card>
          <Card>
            <CardHeader title="Call conversions & AI lead temperature" hint="Outcomes and AI qualification distribution for calls in this period" />
            <dl className="grid grid-cols-2 gap-x-4 gap-y-2 px-4 pb-4 text-sm sm:grid-cols-3">
              <div><dt className="text-xs text-muted">Connected rate</dt><dd className="font-medium text-ink">{c.total ? `${Math.round((c.answered / c.total) * 100)}%` : '0%'}</dd></div>
              <div><dt className="text-xs text-muted">Recording success</dt><dd className="font-medium text-ink">{c.answered ? `${Math.round((c.recordings_uploaded / c.answered) * 100)}%` : '0%'}</dd></div>
              <div><dt className="text-xs text-muted">Leads called</dt><dd className="font-medium text-ink">{data.conversions?.leads_called ?? 0}</dd></div>
              <div><dt className="text-xs text-muted">Site visits / Booked</dt><dd className="font-medium text-ink">{data.conversions?.leads_visited ?? 0} visits · {data.conversions?.leads_booked ?? 0} booked</dd></div>
              <div className="sm:col-span-2">
                <dt className="text-xs text-muted">AI lead temperatures</dt>
                <dd className="mt-0.5 flex flex-wrap gap-1.5">
                  <Badge tone="red">Hot: {data.ai_temperatures?.hot ?? 0}</Badge>
                  <Badge tone="amber">Warm: {(data.ai_temperatures?.warm ?? 0) + (data.ai_temperatures?.follow_up_required ?? 0)}</Badge>
                  <Badge>Cold: {(data.ai_temperatures?.cold ?? 0) + (data.ai_temperatures?.not_interested ?? 0)}</Badge>
                </dd>
              </div>
            </dl>
          </Card>
        </div>
      )}

      <div className="mt-3 grid gap-3 lg:grid-cols-2">
        <Card>
          <CardHeader title="Calls by hour" hint="India time" />
          {hours.length
            ? <BarList rows={hours.map((h) => ({ label: `${hourWords(h.hour)} · ${h.incoming} in, ${h.outgoing} out, ${h.missed} missed`, value: h.incoming + h.outgoing + h.missed }))} />
            : <Empty title={`No calls ${when}`} />}
        </Card>
        <Card>
          <CardHeader title="Needs attention" />
          {!data.devices_offline.length && !data.employees_no_calls.length && !c.flagged && !c.uploads_failed
            ? <Empty title="Nothing needs attention right now" />
            : (
              <ul className="divide-y divide-line text-sm">
                {data.devices_offline.map((d) => (
                  <li key={`d${d.id}`} className="flex items-center justify-between gap-3 px-4 py-2.5">
                    <span className="min-w-0"><span className="font-medium text-ink">{d.user_name}</span><span className="block truncate text-[13px] text-muted">{d.name} · {d.last_seen_at ? `last seen ${ago(d.last_seen_at)}` : 'never seen'}</span></span>
                    <Badge tone="red">Phone offline</Badge>
                  </li>
                ))}
                {data.employees_no_calls.map((e) => (
                  <li key={`e${e.id}`} className="flex items-center justify-between gap-3 px-4 py-2.5">
                    <span className="font-medium text-ink">{e.name}</span>
                    <Badge tone="amber">No calls {when}</Badge>
                  </li>
                ))}
                {c.uploads_failed > 0 && (
                  <li className="flex items-center justify-between gap-3 px-4 py-2.5">
                    <span className="text-body">{c.uploads_failed} {c.uploads_failed === 1 ? 'recording' : 'recordings'} failed to upload</span>
                    <Button size="sm" onClick={() => p.go('phones', { health: 'failed' })}>See the phones</Button>
                  </li>
                )}
                {c.flagged > 0 && (
                  <li className="flex items-center justify-between gap-3 px-4 py-2.5">
                    <span className="text-body">{c.flagged} flagged {c.flagged === 1 ? 'recording' : 'recordings'} to review</span>
                    <Button size="sm" onClick={() => p.go('recordings', { flagged: '1', date: 'all' })}>Review</Button>
                  </li>
                )}
              </ul>
            )}
        </Card>
      </div>

      <div ref={table} className="mt-3 scroll-mt-4">
        <EmployeeTable p={p} query={query} />
      </div>

      <Card className="mt-3">
        <CardHeader title="Recording storage" hint="Recordings are kept encrypted on the CRM server. There are no public links." />
        <dl className="grid gap-x-6 gap-y-3 px-4 pb-4 text-sm sm:grid-cols-2 lg:grid-cols-4">
          <div><dt className="text-[13px] text-muted">On leads</dt><dd className="font-medium text-ink">{st.recordings.toLocaleString('en-IN')} {st.recordings === 1 ? 'recording' : 'recordings'} · {fileSize(st.bytes)}</dd></div>
          <div><dt className="text-[13px] text-muted">Waiting for a lead</dt><dd className="font-medium text-ink">{st.parked.toLocaleString('en-IN')} {st.parked === 1 ? 'recording' : 'recordings'} · {fileSize(st.parked_bytes)}</dd></div>
          <div>
            <dt className="text-[13px] text-muted">Space</dt>
            <dd className="font-medium text-ink">
              {st.limit_mb ? `Limit ${st.limit_mb.toLocaleString('en-IN')} MB` : 'No limit set'}
              {st.disk_free_bytes > 0 && <span className="font-normal text-muted"> · {fileSize(st.disk_free_bytes)} free on the server</span>}
            </dd>
          </div>
          <div><dt className="text-[13px] text-muted">Kept for</dt><dd className="font-medium text-ink">{st.retention_days ? `${st.retention_days} days, then deleted` : 'Until someone deletes them'}</dd></div>
        </dl>
      </Card>
    </>
  );
}
