import { CalendarCheck, Clock, IndianRupee, PhoneCall, Users } from 'lucide-react';
import { Link } from 'react-router-dom';
import { ROLE_LABELS } from '../../../shared/domain.ts';
import { useApi } from '../lib/api.ts';
import { lakhs } from './Charts.tsx';
import { Card, CardHeader, Delta, ErrorNote, Skeleton, Stat, cx } from './ui.tsx';

/** Change against the period before, as a percentage of the earlier number (or points, for percentages). */
const change = (now: number | null | undefined, before: number | null | undefined, points = false) => {
  if (now == null || before == null) return null;
  if (points) return now - before;
  if (!before) return null;
  return Math.round(((now - before) / before) * 100);
};
const pct = (v: number | null) => (v == null ? '–' : `${v}%`);
const day = (d: string) => new Date(`${d}T00:00:00`).toLocaleDateString('en-IN', { day: 'numeric', month: 'short' });

function Cell({ now, before, points, format = (v: number | null) => (v == null ? '–' : String(v)), goodWhen = 'up' }: {
  now: number | null; before?: number | null; points?: boolean; format?: (v: number | null) => string; goodWhen?: 'up' | 'down';
}) {
  const c = change(now, before, points);
  return (
    <td className="px-3 py-2 text-right tabular-nums">
      <span className={now || (points && now != null) ? 'font-semibold text-ink' : 'text-muted'}>{format(now)}</span>
      {c != null && c !== 0 && <span className="ml-1.5 inline-block align-middle"><Delta value={c} goodWhen={goodWhen} unit={points ? ' pts' : '%'} /></span>}
    </td>
  );
}

/** Which row of the period before matches this one. */
const twin = (rows: any[] | undefined, key: string, value: unknown): any => rows?.find((r) => r[key] === value);

function Table({ title, hint, head, children, empty }: { title: string; hint: string; head: string[]; children: React.ReactNode; empty: boolean }) {
  return (
    <Card className="lg:col-span-3">
      <CardHeader title={title} hint={hint} />
      {empty ? <p className="px-4 pb-5 text-[13px] text-muted">Nothing in this period. Try a longer period or another project.</p> : (
        <div className="overflow-x-auto pb-1">
          <table className="w-full min-w-[44rem] text-sm">
            <thead><tr className="border-b border-line text-left text-[13px] text-muted">
              {head.map((h, i) => <th key={h} className={cx('py-2 font-medium', i ? 'px-3 text-right' : 'px-4')}>{h}</th>)}
            </tr></thead>
            <tbody className="divide-y divide-line">{children}</tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

/**
 * The management view: totals with the change from the period before, then source, campaign, calling list and employee tables.
 * "Came in" columns follow the leads that arrived in the period; "done" columns count work done in the period.
 */
export function ManagementView({ from, to, project }: { from?: string; to?: string; project?: string }) {
  const q = new URLSearchParams();
  if (from) q.set('from', from);
  if (to) q.set('to', to);
  if (project) q.set('project', project);
  const { data, error } = useApi(`/reports/management?${q}`, ['leads', 'visits']);
  if (error) return <ErrorNote>{error}</ErrorNote>;
  if (!data) {
    return (
      <div className="space-y-4">
        <Skeleton kind="tiles" rows={4} />
        <Card className="p-4"><Skeleton kind="line" className="mb-4" /><Skeleton kind="list" rows={6} /></Card>
      </div>
    );
  }
  const c = data.current;
  const p = data.previous;
  const vs = p ? `vs ${day(data.previous_period.first)}–${day(data.previous_period.last)}` : undefined;
  const d = (now: number | null, before: number | null | undefined, points = false, goodWhen: 'up' | 'down' = 'up') => {
    const v = change(now, before, points);
    return v == null ? undefined : { value: v, label: vs, goodWhen, unit: points ? ' pts' : '%' };
  };
  const rule = `${data.sla_rule.minutes} min, office hours ${data.sla_rule.hours.start}:00–${data.sla_rule.hours.end}:00`;

  return (
    <div className="space-y-4">
      <p className="text-[13px] text-muted">
        {day(data.period.first)} to {day(data.period.last)} ({data.period.days} day{data.period.days === 1 ? '' : 's'}), compared with the {data.period.days} days before.
        If the period runs to today, today is still in progress.
      </p>
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Stat label="New enquiries" value={c.totals.new_leads} tone="muted" icon={<Users size={16} />} delta={d(c.totals.new_leads, p?.totals.new_leads)} hint="Came in" />
        <Stat label="Customers reached" value={c.totals.unique_contacts} tone="muted" icon={<PhoneCall size={16} />} delta={d(c.totals.unique_contacts, p?.totals.unique_contacts)}
          hint={`From ${c.totals.attempts} calls. Repeat calls count once.`} />
        <Stat label="First call on time" value={pct(c.totals.sla_percent)} tone={c.totals.sla_percent != null && c.totals.sla_percent < 70 ? 'alert' : 'muted'} icon={<Clock size={16} />}
          delta={d(c.totals.sla_percent, p?.totals.sla_percent, true)} hint={`${c.totals.sla.missed} never called. Limit ${data.sla_rule.minutes} min.`} />
        {c.totals.bookings != null
          ? <Stat label="Bookings" value={c.totals.bookings} tone="muted" icon={<IndianRupee size={16} />} delta={d(c.totals.bookings, p?.totals.bookings)} hint={c.totals.booking_lakhs ? `${lakhs(c.totals.booking_lakhs)} · done` : 'Done'} />
          : <Stat label="Spoke to" value={c.totals.unique_connected} tone="muted" icon={<CalendarCheck size={16} />} delta={d(c.totals.unique_connected, p?.totals.unique_connected)} />}
      </div>

      <div className="grid gap-4 lg:grid-cols-3">
        <Table title="By employee" hint="Done in this period. Calls from the CRM and the company phones, each real call counted once."
          head={['Name', 'Calls', 'Customers reached', 'Spoke to', 'Talk (min)', 'First call on time', ...(c.totals.visits != null ? ['Visits held'] : []), ...(c.totals.bookings != null ? ['Bookings'] : [])]}
          empty={!c.employees.length}>
          {c.employees.map((e: any) => {
            const b = twin(p?.employees, 'id', e.id);
            return (
              <tr key={e.id}>
                <td className="px-4 py-2"><Link className="inline-flex min-h-7 items-center font-medium text-ink underline-offset-2 hover:underline" to={`/performance?owner=${e.id}`}>{e.name}</Link><span className="ml-2 text-xs text-muted max-sm:ml-0 max-sm:block">{ROLE_LABELS[e.role as keyof typeof ROLE_LABELS]}</span></td>
                <Cell now={e.attempts} before={b?.attempts} />
                <Cell now={e.unique_contacts} before={b?.unique_contacts} />
                <Cell now={e.unique_connected} before={b?.unique_connected} />
                <Cell now={e.talk_minutes} before={b?.talk_minutes} />
                <Cell now={e.sla_percent} before={b?.sla_percent} points format={pct} />
                {e.visits != null && <Cell now={e.visits} before={b?.visits} />}
                {e.bookings != null && <Cell now={e.bookings} before={b?.bookings} />}
              </tr>
            );
          })}
        </Table>

        <Table title="By source" hint="Leads that came in during this period, and what has happened to them since. Only Leads and First call on time are compared: newer leads have had less time to visit or book."
          head={['Source', 'Leads', 'Called', 'First call on time', 'Hot', ...(c.totals.visits != null ? ['Visited'] : []), ...(c.totals.bookings != null ? ['Booked'] : [])]}
          empty={!c.by_source.length}>
          {c.by_source.map((s: any) => {
            const b = twin(p?.by_source, 'key', s.key);
            return (
              <tr key={s.key}>
                <td className="px-4 py-2 font-medium text-ink"><Link className="inline-flex min-h-7 items-center underline-offset-2 hover:underline" to={`/leads?source=${encodeURIComponent(s.source)}`}>{s.source}</Link></td>
                <Cell now={s.leads} before={b?.leads} />
                <Cell now={s.contacted} />
                <Cell now={s.sla_percent} before={b?.sla_percent} points format={pct} />
                <Cell now={s.hot} />
                {s.visited != null && <Cell now={s.visited} />}
                {s.booked != null && <Cell now={s.booked} />}
              </tr>
            );
          })}
        </Table>

        <Table title="By ad campaign" hint="Meta and Google leads that came in during this period, by campaign name. Compared like the sources."
          head={['Campaign', 'Leads', 'Called', 'First call on time', 'Hot', ...(c.totals.visits != null ? ['Visited'] : []), ...(c.totals.bookings != null ? ['Booked'] : [])]}
          empty={!c.by_campaign.length}>
          {c.by_campaign.map((s: any) => {
            const b = twin(p?.by_campaign, 'key', s.key);
            return (
              <tr key={s.key}>
                <td className="px-4 py-2"><span className="font-medium text-ink">{s.campaign}</span><span className="ml-2 text-xs text-muted max-sm:ml-0 max-sm:block">{s.source}</span></td>
                <Cell now={s.leads} before={b?.leads} />
                <Cell now={s.contacted} />
                <Cell now={s.sla_percent} before={b?.sla_percent} points format={pct} />
                <Cell now={s.hot} />
                {s.visited != null && <Cell now={s.visited} />}
                {s.booked != null && <Cell now={s.booked} />}
              </tr>
            );
          })}
        </Table>

        <Table title="Calling lists (CP and database)" hint="Numbers handed out and customers reached in this period. Interested is where they stand now."
          head={['List', 'Handed out', 'Customers reached', 'Interested']} empty={!c.lists.length}>
          {c.lists.map((l: any) => {
            const b = twin(p?.lists, 'id', l.id);
            return (
              <tr key={l.id}>
                <td className="px-4 py-2"><span className="font-medium text-ink">{l.name}</span><span className="ml-2 text-xs text-muted max-sm:ml-0 max-sm:block">{l.kind === 'CP' ? 'CP list' : l.kind}</span></td>
                <Cell now={l.handed_out} before={b?.handed_out} />
                <Cell now={l.unique_contacts} before={b?.unique_contacts} />
                <td className="px-3 py-2 text-right font-medium tabular-nums text-ink">{l.interested}</td>
              </tr>
            );
          })}
        </Table>
      </div>
      <p className="text-xs text-muted">
        First call on time: fresh website, Meta, Google and WhatsApp enquiries called or answered within {rule}. Enquiries still inside their time are not counted yet.
        Changes in percentages are shown in points (pts).
      </p>
    </div>
  );
}
