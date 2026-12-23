import { ArrowRight, CalendarCheck, CircleCheck, Clock, Download, Gauge, TriangleAlert } from 'lucide-react';
import type { MouseEvent } from 'react';
import { Link } from 'react-router-dom';
import { ROLE_LABELS, LEAD_ROLES, isLeadRole } from '../../../shared/domain.ts';
import { DatePill, FilterBar, FilterPill, dateBounds, filterRows, toOptions, useFilters } from '../components/Filters.tsx';
import { minutesText } from '../components/Charts.tsx';
import { Page } from '../components/Layout.tsx';
import { Avatar, Badge, Button, Card, CardHeader, Empty, ErrorNote, LinkButton, PageHeader, Progress, Ring, Skeleton, Stat, cx } from '../components/ui.tsx';
import { useApi } from '../lib/api.ts';

const SORTS = [
  { value: 'score', label: 'Activity score' }, { value: 'on_time', label: 'On-time rate' }, { value: 'missed', label: 'Most missed' },
  { value: 'calls', label: 'Most calls' }, { value: 'visits', label: 'Most site visits' }, { value: 'booked', label: 'Most bookings' },
];

const orNone = (value: number | null, suffix = '') => (value == null ? '–' : `${value}${suffix}`);
const scoreAccent = (s: number | null) => (s == null ? 'muted' : s >= 75 ? 'ok' : s >= 50 ? 'warn' : 'danger') as 'muted' | 'ok' | 'warn' | 'danger';
const scoreTone = (s: number | null) => (s == null ? 'neutral' : s >= 75 ? 'green' : s >= 50 ? 'amber' : 'red');

function csvFile(agents: any[]) {
  const head = ['Name', 'Role', 'Follow-ups set', 'Due', 'On time', 'Late', 'Missed', 'Moved', 'On-time %', 'Calls', 'Connected', 'Site visits', 'Bookings', 'Response minutes', 'Score'];
  const rows = agents.map((a) => [a.name, ROLE_LABELS[a.role as keyof typeof ROLE_LABELS], a.set, a.due, a.on_time, a.late, a.missed, a.moved, a.on_time_rate ?? '', a.calls, a.connected, a.visits, a.booked, a.response_minutes ?? '', a.score ?? '']);
  // A leading apostrophe stops a spreadsheet running a name as a formula.
  const cell = (v: unknown) => { const s = String(v); return `"${(/^[=+\-@]/.test(s) ? `'${s}` : s).replace(/"/g, '""')}"`; };
  return `data:text/csv;charset=utf-8,${encodeURIComponent([head, ...rows].map((r) => r.map(cell).join(',')).join('\n'))}`;
}

/** A number in a table. Zeros step back, so the ones that matter are easy to find. */
const N = ({ v }: { v: number }) => <span className={v ? 'font-medium text-ink' : 'text-muted'}>{v}</span>;

function PersonCard({ a }: { a: any }) {
  const stats: [string, string | number, string?][] = [
    ['On-time follow-ups', orNone(a.on_time_rate, '%'), `${a.on_time} of ${a.on_time + a.late + a.missed} finished or missed`],
    ['Missed', a.missed, a.pending ? `${a.pending} still to come` : undefined],
    ['Done late', a.late, a.avg_delay_minutes != null ? `On average ${minutesText(a.avg_delay_minutes)} late` : undefined],
    ['Moved by snooze', a.moved],
    ['Calls', a.calls, a.connect_rate != null ? `${a.connect_rate}% connected` : undefined],
    ['First response', minutesText(a.response_minutes)],
    ['Site visits', a.visits],
    ['Bookings', a.booked, `${a.new_leads} new leads`],
  ];
  return (
    <>
      <Card className="mb-3 flex flex-wrap items-center gap-x-5 gap-y-3 p-5">
        <Ring value={a.score ?? 0} size={88} tone={scoreAccent(a.score)} label="Score"><span className="text-[26px] font-bold text-ink">{orNone(a.score)}</span></Ring>
        <div className="min-w-48 flex-1">
          <h2 className="text-xl font-bold">{a.name}</h2>
          <p className="text-[13px] text-muted">{ROLE_LABELS[a.role as keyof typeof ROLE_LABELS]}{a.team ? ` · ${a.team}` : ''}</p>
          <p className="mt-1.5"><Badge tone={scoreTone(a.score)}>{a.score == null ? 'No score yet' : `Score ${a.score}, ${a.score >= 75 ? 'doing well' : a.score >= 50 ? 'can improve' : 'needs attention'}`}</Badge></p>
        </div>
        <LinkButton to={`/followups?owner=${a.id}`} variant="primary" className="max-sm:w-full">Open follow-ups<ArrowRight size={14} /></LinkButton>
      </Card>
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        {stats.map(([label, value, hint]) => <Stat key={label} label={label} value={value} hint={hint} tone={label === 'Missed' && a.missed ? 'alert' : 'muted'} />)}
      </div>
    </>
  );
}

/** Tapping a table row opens that person's card; links and buttons inside keep their own action. A text selection does not open it. */
const INNER = 'a, button, input, select, textarea, label, [data-no-open]';

export default function Performance() {
  const { f, set, clear, activeCount } = useFilters(['date', 'from', 'to', 'owner', 'project', 'role', 'team', 'sort'] as const, { defaults: { date: 'last_30', sort: 'score' } });
  const query = new URLSearchParams();
  const bounds = dateBounds(f.date, f.from, f.to);
  if (bounds.from) query.set('created_from', bounds.from);
  if (bounds.to) query.set('created_to', bounds.to);
  for (const k of ['owner', 'project', 'role', 'team'] as const) if (f[k]) query.set(k, f[k]);
  const { data, error, loading } = useApi(`/performance?${query}`, ['leads']);
  const { data: projects } = useApi('/projects');
  const { data: directory } = useApi('/directory');
  if (error) return <Page><ErrorNote>{error}</ErrorNote></Page>;
  if (loading && !data) {
    return (
      <Page>
        <PageHeader band icon={<Gauge size={22} />} title="Performance" subtitle="Follow-ups, calls, visits and bookings, measured the same way for everyone" />
        <Skeleton kind="tiles" rows={4} className="mb-3" />
        <Card className="p-4"><Skeleton kind="line" className="mb-4" /><Skeleton kind="list" rows={6} /></Card>
      </Page>
    );
  }
  if (!data) return null;

  const desc = (key: string) => (a: any, b: any) => (b[key] ?? -1) - (a[key] ?? -1);
  const agents = filterRows<any>(data.agents, { sort: f.sort }, {
    sort: { score: desc('score'), on_time: desc('on_time_rate'), missed: desc('missed'), calls: desc('calls'), visits: desc('visits'), booked: desc('booked') },
  });
  const team = data.team_view;
  const single = !team || Boolean(f.owner);
  const openRow = (e: MouseEvent<HTMLElement>, id: number) => {
    if ((e.target as Element).closest(INNER) || window.getSelection()?.toString().trim()) return;
    set({ owner: String(id) });
  };
  const people = directory?.users.filter((u: any) => isLeadRole(u.role)).map((u: any) => ({ value: String(u.id), label: u.name })) ?? [];

  return (
    <Page>
      <PageHeader band icon={<Gauge size={22} />} title={team ? 'Agent Performance' : 'My Performance'} subtitle="Follow-ups, calls, visits and bookings, measured the same way for everyone"
        actions={team && <a href={csvFile(agents)} download="archstone-performance.csv"><Button><Download size={16} />CSV</Button></a>} />
      <FilterBar activeCount={activeCount} onClear={clear}>
        <DatePill label="Period" preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
        {team && <FilterPill label="Agent" value={f.owner} options={people} onChange={(owner) => set({ owner })} all="Everyone" />}
        <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(project) => set({ project })} />
        {team && <FilterPill label="Role" value={f.role} options={LEAD_ROLES.map((r) => ({ value: r, label: ROLE_LABELS[r] }))} onChange={(role) => set({ role })} />}
        {team && !!data.teams.length && <FilterPill label="Team" value={f.team} options={toOptions(data.teams)} onChange={(t) => set({ team: t })} />}
        {team && !f.owner && <FilterPill label="Sort" value={f.sort} options={SORTS} onChange={(sort) => set({ sort })} clearable={false} />}
      </FilterBar>

      {single && agents[0] && <PersonCard a={agents[0]} />}
      {!agents.length && <Card><Empty art="people" title="Nobody matches these filters">Change the period or clear the filters.</Empty></Card>}

      {!single && !!agents.length && (
        <>
          <div className="mb-3 grid grid-cols-2 gap-3 lg:grid-cols-4">
            <Stat label="Follow-ups due" value={data.totals.due} tone="muted" icon={<CalendarCheck size={16} />} hint={data.totals.pending ? `${data.totals.pending} still to come` : undefined} />
            <Stat label="Done on time" value={orNone(data.totals.on_time_rate, '%')} tone="muted" icon={<CircleCheck size={16} />} hint={`${data.totals.on_time} follow-ups`} />
            <Stat label="Done late" value={data.totals.late} tone="muted" icon={<Clock size={16} />} />
            <Stat label="Missed" value={data.totals.missed} tone={data.totals.missed ? 'alert' : 'muted'} icon={<TriangleAlert size={16} />} />
          </div>
          <Card>
            <CardHeader tone="muted" icon={<Gauge size={16} />} title="Every agent" hint="Choose a name to see their own card" />
            <ul className="divide-y divide-line md:hidden">
              {agents.map((a: any) => (
                <li key={a.id}>
                  <button type="button" onClick={() => set({ owner: String(a.id) })} className="press flex min-h-14 w-full items-center gap-2.5 px-4 py-2.5 text-left">
                    <Avatar name={a.name} size="sm" />
                    <span className="min-w-0 flex-1"><span className="block truncate font-medium text-ink">{a.name}</span><span className="block text-xs text-muted">{orNone(a.on_time_rate, '%')} on time · {a.missed} missed · {a.calls} calls{a.target_score != null ? ` · target ${a.target_score}%` : ''}</span></span>
                    <Badge tone={scoreTone(a.score)}>{orNone(a.score)}</Badge>
                  </button>
                </li>
              ))}
            </ul>
            <div className="hidden overflow-x-auto md:block">
              <table className="w-full min-w-[52rem] text-sm">
                <thead><tr className="border-b border-line text-left text-[13px] text-muted">
                  <th className="px-4 py-2 font-medium">Agent</th>
                  {['Set', 'Due', 'On time', 'Late', 'Missed', 'Moved', 'Calls', 'Connect', 'Response', 'Visits', 'Booked'].map((h) => <th key={h} className="px-2 py-2 text-right font-medium">{h}</th>)}
                  <th className="px-2 py-2 text-right font-medium">Target met</th>
                  <th className="px-4 py-2 text-right font-medium">Score</th>
                </tr></thead>
                <tbody className="divide-y divide-line">
                  {agents.map((a: any) => (
                    <tr key={a.id} className="cursor-pointer hover:bg-surface-2" onClick={(e) => openRow(e, a.id)}>
                      <td className="px-4 py-2"><span className="flex items-center gap-2.5"><Avatar name={a.name} size="sm" /><span><button type="button" className="min-h-6 text-left font-medium text-ink hover:underline" onClick={() => set({ owner: String(a.id) })}>{a.name}</button><span className="block text-xs text-muted">{ROLE_LABELS[a.role as keyof typeof ROLE_LABELS]}</span></span></span></td>
                      <td className="px-2 text-right"><N v={a.set} /></td>
                      <td className="px-2 text-right"><N v={a.due} /></td>
                      <td className="px-2 text-right">
                        <span className={cx('num block', a.on_time_rate == null ? 'text-muted' : 'font-medium text-ink')}>{orNone(a.on_time_rate, '%')}</span>
                        {a.on_time_rate != null && <span className="mt-1 ml-auto block w-14"><Progress value={a.on_time_rate} size="sm" tone={scoreAccent(a.on_time_rate)} label={`${a.name}: ${a.on_time_rate}% on time`} /></span>}
                      </td>
                      <td className="px-2 text-right"><N v={a.late} /></td>
                      <td className="px-2 text-right tabular-nums">{a.missed ? <Link className="inline-flex min-h-8 min-w-8 items-center justify-end font-bold text-danger underline-offset-2 hover:underline" aria-label={`${a.missed} missed. Open late follow-ups of ${a.name}.`} to={`/followups?view=overdue&owner=${a.id}`}>{a.missed}</Link> : <N v={0} />}</td>
                      <td className="px-2 text-right"><N v={a.moved} /></td>
                      <td className="px-2 text-right"><N v={a.calls} /></td>
                      <td className="px-2 text-right tabular-nums">{orNone(a.connect_rate, '%')}</td>
                      <td className="px-2 text-right whitespace-nowrap tabular-nums">{minutesText(a.response_minutes)}</td>
                      <td className="px-2 text-right tabular-nums">{a.visits ? <Link className="font-medium text-ink underline-offset-2 hover:underline" to={`/visits?view=list&host=${encodeURIComponent(a.name)}`}>{a.visits}</Link> : <N v={0} />}</td>
                      <td className="px-2 text-right"><N v={a.booked} /></td>
                      <td className="px-2 text-right tabular-nums">{orNone(a.target_score, '%')}</td>
                      <td className="px-4 text-right"><Badge tone={scoreTone(a.score)}>{orNone(a.score)}</Badge></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>
        </>
      )}
      <p className="mt-3 text-[13px] text-muted">On time means done within {data.grace_minutes} minutes of the due time. The score is 50% on-time follow-ups, 25% call connect rate and 25% first response speed. Bookings are shown separately, because they also depend on the leads someone was given.</p>
    </Page>
  );
}
