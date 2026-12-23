import { BarChart3, CalendarCheck, Download, FileSpreadsheet, FileText, Filter, IndianRupee, Percent, Sparkles, Users } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { ROLE_LABELS, SOURCES, isLeadRole } from '../../../shared/domain.ts';
import { BarList, Funnel, minutesText, lakhs } from '../components/Charts.tsx';
import { DatePill, FilterBar, FilterPill, dateBounds, toOptions, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { Button, Card, CardHeader, Chip, Empty, ErrorNote, Input, Menu, Modal, PageHeader, SelectField, Skeleton, Stat, Tabs, TextField, cx, useAction } from '../components/ui.tsx';
import { ManagementView } from '../components/ManagementView.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { inr } from '../lib/format.ts';

function SpendModal({ onClose }: { onClose: () => void }) {
  const [f, setF] = useState({ source: 'Meta Ads', campaign: '', spend_date: new Date(Date.now() + 330 * 60000).toISOString().slice(0, 10) /* today in India */, amount_inr: '' });
  const { busy, run } = useAction();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (await run(() => api.post('/ad-spend', { ...f, amount_inr: Number(f.amount_inr) }), 'Spend recorded')) onClose();
  };
  return (
    <Modal title="Record ad spend" onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <SelectField label="Source" value={f.source} onChange={(e) => setF({ ...f, source: e.target.value })}>{SOURCES.map((s) => <option key={s}>{s}</option>)}</SelectField>
        <TextField label="Campaign (optional)" value={f.campaign} onChange={(e) => setF({ ...f, campaign: e.target.value })} />
        <TextField label="Date" type="date" required value={f.spend_date} onChange={(e) => setF({ ...f, spend_date: e.target.value })} />
        <TextField label="Amount (₹)" type="number" min="1" required value={f.amount_inr} onChange={(e) => setF({ ...f, amount_inr: e.target.value })} />
        <div className="flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button type="submit" variant="primary" busy={busy}>Save</Button></div>
      </form>
    </Modal>
  );
}

const HEAD = 'border-b border-line text-left text-[13px] text-muted';
/** A table cell with a number. Zeros step back, so the ones that matter are easy to find. */
const Num = ({ v, text, strong, last }: { v: number | null | undefined; text?: string; strong?: boolean; last?: boolean }) => (
  <td className={cx('py-2.5 text-right tabular-nums', last ? 'px-4' : 'px-3', v ? (strong ? 'font-bold text-ink' : 'font-medium text-ink') : 'text-muted')}>{text ?? v ?? '–'}</td>
);
const NAME_LINK = 'inline-flex min-h-7 items-center font-medium text-ink underline-offset-2 hover:underline';

export default function Reports() {
  const { can } = useAuth();
  const [spending, setSpending] = useState(false);
  const [question, setQuestion] = useState('');
  const [answer, setAnswer] = useState('');
  const ai = useAction();
  const { aiEnabled, can: allowed } = useAuth();
  const { f, set, clear, activeCount } = useFilters(['date', 'from', 'to', 'project', 'owner', 'source', 'tab'] as const, { defaults: { date: 'last_30' } });
  const management = f.tab === 'management';
  const { data: projects } = useApi('/projects');
  const { data: directory } = useApi('/directory');
  const query = new URLSearchParams();
  const bounds = dateBounds(f.date, f.from, f.to);
  const spanDays = bounds.from ? Math.max(1, Math.ceil((new Date(bounds.to ?? Date.now()).getTime() - new Date(bounds.from).getTime()) / 86400000)) : 365;
  query.set('days', String(spanDays));
  if (bounds.from) query.set('created_from', bounds.from);
  if (bounds.to) query.set('created_to', bounds.to);
  for (const k of ['project', 'owner', 'source'] as const) if (f[k]) query.set(k, f[k]);
  const { data, error, loading, reload } = useApi(management ? null : `/reports?${query}`, ['leads']);
  const tabs = <div className="mb-3"><Tabs label="Report view" value={management ? 'management' : 'overview'} onChange={(t) => set({ tab: t === 'management' ? 'management' : '' })}
    tabs={[{ value: 'overview', label: 'Overview' }, { value: 'management', label: 'Management' }]} /></div>;
  if (management) {
    // India dates for the chosen period. "All time" has no dates, so the view uses its default: the last 30 days.
    const istDate = (iso?: string) => (iso ? new Date(Date.parse(iso) + 330 * 60000).toISOString().slice(0, 10) : undefined);
    return (
      <Page>
        <PageHeader band icon={<BarChart3 size={22} />} title="Reports" subtitle="Who is responding, who is converting, and where leads are lost" />
        {tabs}
        <FilterBar activeCount={(f.date && f.date !== 'last_30' ? 1 : 0) + (f.project ? 1 : 0)} onClear={() => clear({ keep: ['tab'] })}>
          <DatePill label="Period" preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
          <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(project) => set({ project })} />
        </FilterBar>
        <ManagementView from={istDate(bounds.from)} to={istDate(bounds.to)} project={f.project} />
      </Page>
    );
  }
  if (loading && !data) {
    return (
      <Page>
        <PageHeader band icon={<BarChart3 size={22} />} title="Reports" subtitle="See what brings bookings, and where leads drop off" />
        {tabs}
        <Skeleton kind="tiles" rows={4} className="mb-4" />
        <div className="grid gap-4 lg:grid-cols-3">
          <Card className="p-4 lg:col-span-2"><Skeleton kind="line" className="mb-4" /><Skeleton kind="chart" /></Card>
          <Card className="p-4"><Skeleton kind="line" className="mb-4" /><Skeleton kind="list" rows={4} /></Card>
        </div>
      </Page>
    );
  }
  if (error || !data) return <Page><ErrorNote>{error}</ErrorNote></Page>;
  const topSource: number = Math.max(0, ...data.sources.map((x: any) => x.leads || 0));
  const totalLeads: number = data.sources.reduce((n: number, s: any) => n + (s.leads || 0), 0);
  const totalBooked: number = data.sources.reduce((n: number, s: any) => n + (s.booked || 0), 0);
  const totalSpend: number = data.sources.reduce((n: number, s: any) => n + (s.spend || 0), 0);
  return (
    <Page>
      <PageHeader band icon={<BarChart3 size={22} />} title="Reports" subtitle="See what brings bookings, and where leads drop off" actions={<>
        {can('campaign.create') && data.canSeeSpend && <Button onClick={() => setSpending(true)}><IndianRupee size={15} />Record ad spend</Button>}
        <Menu label="Export this report" icon={<Download size={15} />} items={[
          { label: 'Excel file', icon: <FileSpreadsheet size={16} />, href: `/api/reports/export?format=xlsx&${query}` },
          { label: 'PDF file', icon: <FileText size={16} />, href: `/api/reports/export?format=pdf&${query}` },
        ]}>Export</Menu>
      </>} />
      {tabs}
      <FilterBar activeCount={activeCount - (f.tab ? 1 : 0)} onClear={clear}>
        <DatePill label="Period" preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
        <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(project) => set({ project })} />
        <FilterPill label="Assigned to" value={f.owner} options={directory?.users.filter((u: any) => isLeadRole(u.role)).map((u: any) => ({ value: String(u.id), label: u.name })) ?? []} onChange={(owner) => set({ owner })} />
        <FilterPill label="Source" value={f.source} options={toOptions(SOURCES)} onChange={(source) => set({ source })} />
      </FilterBar>
      <div className="mb-4 grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Stat label="Leads" value={totalLeads} tone="muted" icon={<Users size={16} />} hint="Created in this period" />
        <Stat label="Booked" value={totalBooked} tone="muted" icon={<CalendarCheck size={16} />} />
        <Stat label="Conversion" value={totalLeads ? `${Math.round((totalBooked / totalLeads) * 1000) / 10}%` : '–'} tone="muted" icon={<Percent size={16} />} hint="Booked out of leads" />
        {data.canSeeSpend && <Stat label="Ad spend" value={totalSpend ? inr(totalSpend) : '–'} tone="muted" icon={<IndianRupee size={16} />} />}
      </div>
      {aiEnabled && allowed('ai.use') && (
        <Card className="mb-4 p-4">
          <form className="flex gap-2" onSubmit={async (e) => { e.preventDefault(); const r = await ai.run(() => api.post('/ai/ask', { question, days: spanDays })); if (r) setAnswer(r.answer); }}>
            <Input aria-label="Ask about these reports" placeholder="Ask a question, e.g. Which source gave the most bookings?" value={question} onChange={(e) => setQuestion(e.target.value)} />
            <Button type="submit" variant="primary" busy={ai.busy} disabled={question.trim().length < 5}><Sparkles size={15} />Ask</Button>
          </form>
          {!answer && <div className="mt-2 flex flex-wrap gap-1.5">
            {['Which source gave the most bookings?', 'Where do most leads drop off?', 'Which project has the most hot leads?'].map((q) => <Chip key={q} icon={<Sparkles size={12} />} onClick={() => setQuestion(q)}>{q}</Chip>)}
          </div>}
          {answer && <p className="mt-3 text-sm whitespace-pre-line">{answer}</p>}
        </Card>
      )}
      {data.collections.scheduled > 0 && (
        <div className="mb-4 grid grid-cols-1 gap-3 sm:grid-cols-3">
          <Stat label="Scheduled payments" value={lakhs(data.collections.scheduled)} tone="muted" />
          <Stat label="Collected" value={lakhs(data.collections.collected)} tone="muted" />
          <Stat label="Overdue" value={lakhs(data.collections.overdue)} tone={data.collections.overdue ? 'alert' : 'muted'} />
        </div>
      )}
      <div className="grid gap-4 lg:grid-cols-3">
        <Card className="lg:col-span-2"><CardHeader tone="muted" icon={<Filter size={16} />} title="Sales funnel" hint="Leads now in each stage" /><Funnel rows={data.funnel} conversion /></Card>
        <Card className="self-start"><CardHeader title="Why leads were lost" hint="Most common reason first" />{data.lost.length ? <BarList rows={data.lost} share /> : <p className="px-4 pb-4 text-[13px] text-muted">No lost leads in this period.</p>}</Card>

        <Card className="lg:col-span-3">
          <CardHeader title="Performance by source" hint="Leads created in this period" />
          {!data.sources.length ? <Empty art="chart" title="No leads in this period">Try a longer period or clear the filters.</Empty> : (
            <div className="overflow-x-auto pb-1">
              <table className="w-full min-w-[36rem] text-sm">
                <thead><tr className={HEAD}>
                  <th className="px-4 py-2 font-medium">Source</th>
                  {['Leads', 'Qualified', 'Visited', 'Booked'].map((h) => <th key={h} className="px-3 py-2 text-right font-medium">{h}</th>)}
                  {data.canSeeSpend && <><th className="px-3 py-2 text-right font-medium">Spend</th><th className="px-4 py-2 text-right font-medium">Cost per lead</th></>}
                </tr></thead>
                <tbody className="divide-y divide-line">
                  {data.sources.map((s: any) => (
                    <tr key={s.source}>
                      <td className="px-4 py-2">
                        <Link className={NAME_LINK} to={`/leads?source=${encodeURIComponent(s.source)}`}>{s.source}</Link>
                        <span className="bar-track block h-1 max-w-56 rounded-full bg-surface-2" aria-hidden="true"><span className="bar-in brand-grad block h-full rounded-full" style={{ width: `${topSource ? (s.leads / topSource) * 100 : 0}%` }} /></span>
                      </td>
                      <Num v={s.leads} strong /><Num v={s.qualified} /><Num v={s.visits} /><Num v={s.booked} strong />
                      {data.canSeeSpend && <><Num v={s.spend} text={s.spend ? inr(s.spend) : '–'} /><Num v={s.cpl} text={s.cpl == null ? '–' : inr(s.cpl)} last /></>}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </Card>

        {!!data.projects.length && (
          <Card className="lg:col-span-3">
            <CardHeader title="Project comparison" hint="Leads created in this period" />
            <div className="overflow-x-auto pb-1">
              <table className="w-full min-w-[32rem] text-sm">
                <thead><tr className={HEAD}><th className="px-4 py-2 font-medium">Project</th>{['Leads', 'Hot', 'Booked', 'Revenue'].map((h) => <th key={h} className="px-3 py-2 text-right font-medium">{h}</th>)}</tr></thead>
                <tbody className="divide-y divide-line">{data.projects.map((p: any) => (
                  <tr key={p.project}><td className="px-4 py-2 font-medium text-ink">{p.project}</td><Num v={p.leads} strong /><Num v={p.hot} /><Num v={p.booked} /><Num v={p.revenue_lakhs} text={p.revenue_lakhs == null ? '–' : lakhs(p.revenue_lakhs)} strong /></tr>
                ))}</tbody>
              </table>
            </div>
          </Card>
        )}

        {!!data.team.length && (
          <Card className="lg:col-span-3">
            <CardHeader title="Team performance" hint="Calls, response time and results" />
            <div className="overflow-x-auto pb-1">
              <table className="w-full min-w-[40rem] text-sm">
                <thead><tr className={HEAD}>
                  <th className="px-4 py-2 font-medium">Name</th>
                  {['Leads', 'Calls', 'Connected', 'First response', 'Visits', 'Booked'].map((h) => <th key={h} className="px-3 py-2 text-right font-medium">{h}</th>)}
                </tr></thead>
                <tbody className="divide-y divide-line">
                  {data.team.map((u: any) => (
                    <tr key={u.id}>
                      <td className="px-4 py-2"><Link className={NAME_LINK} to={`/performance?owner=${u.id}`}>{u.name}</Link><span className="ml-2 text-xs text-muted max-sm:ml-0 max-sm:block">{ROLE_LABELS[u.role as keyof typeof ROLE_LABELS]}</span></td>
                      <Num v={u.leads} />
                      <Num v={u.calls} strong />
                      <Num v={u.connected} text={u.calls ? `${Math.round((u.connected / u.calls) * 100)}%` : '–'} />
                      <Num v={u.avg_response_minutes} text={minutesText(u.avg_response_minutes)} />
                      <Num v={u.visits} />
                      <Num v={u.booked} strong />
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>
        )}
      </div>
      {spending && <SpendModal onClose={() => { setSpending(false); void reload(); }} />}
    </Page>
  );
}
