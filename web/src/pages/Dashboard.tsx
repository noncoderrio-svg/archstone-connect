import { AlarmClock, ArrowRight, CalendarCheck, ChartColumn, Clock, Flame, Handshake, IndianRupee, ListChecks, MessageCircle, Phone, PhoneCall, Plus, Sparkles, Trophy, Users, Wallet, Zap } from 'lucide-react';
import { Fragment, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { DISPOSITIONS, ROLE_LABELS, isLeadRole, isManager } from '../../../shared/domain.ts';
import { AreaChart, BarList, Donut, Funnel } from '../components/Charts.tsx';
import { NightSkyline } from '../components/NightSkyline.tsx';
import { DatePill, FilterBar, FilterPill, dateBounds, useFilters } from '../components/Filters.tsx';
import { Page, useCanOpen } from '../components/Layout.tsx';
import { openAssistant } from '../components/Assistant.tsx';
import { EraseBooking, EraseButton } from '../components/Erase.tsx';
import {
  Avatar, Badge, Button, Card, CardHeader, CountUp, Empty, ErrorNote, IconChip, Input, LinkButton, Menu, Modal, Progress, Ring, Skeleton, Spinner, Stat,
  StatusDot, SuccessTick, Tabs, TempBadge, cx, toneClass, useCardLink, useDeferredDone, useRowAction, type Accent,
} from '../components/ui.tsx';
import { AddLeadModal } from './Leads.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { ago, delta, dueLabel, lakhs, localToUtc, pct, timeOnly, timeUntil, visitLate, visitToConfirm } from '../lib/format.ts';

const STATS: Record<string, (s: any) => { label: string; value: any; hint?: string; alert?: boolean }[]> = {
  telecaller: (s) => [
    { label: 'Awaiting first call', value: s.awaitingResponse, alert: s.awaitingResponse > 0 },
    { label: 'Calls today', value: s.callsToday },
    { label: 'Unread WhatsApp', value: s.unread },
    { label: 'Overdue follow-ups', value: s.overdueTasks, alert: s.overdueTasks > 0 },
  ],
  closing_manager: (s) => [
    { label: 'My leads', value: s.totalLeads },
    { label: 'Hot leads', value: s.hot },
    { label: 'Booked this month', value: s.bookedThisMonth },
    { label: 'Overdue follow-ups', value: s.overdueTasks, alert: s.overdueTasks > 0 },
  ],
  site_head: (s) => [
    { label: 'Project leads', value: s.totalLeads },
    { label: 'Booked this month', value: s.bookedThisMonth },
    { label: 'Revenue this month', value: lakhs(s.revenueLakhs) },
    { label: 'Approvals waiting', value: s.pendingApprovals, alert: s.pendingApprovals > 0 },
  ],
  payment_followup: (s) => [
    { label: 'Buyers', value: s.totalLeads },
    { label: 'Booked this month', value: s.bookedThisMonth },
  ],
  default: (s) => [
    { label: 'New leads today', value: s.newToday, hint: `${s.totalLeads} in total` },
    { label: 'Awaiting first response', value: s.awaitingResponse, alert: s.awaitingResponse > 0 },
    { label: 'Booked this month', value: s.bookedThisMonth, hint: `${lakhs(s.revenueLakhs)} revenue` },
    { label: 'Approvals waiting', value: s.pendingApprovals, alert: s.pendingApprovals > 0 },
  ],
};

// ---------- Layout: twelve columns, cards keep their order ----------
type Span = 4 | 6 | 8 | 12;
const SPAN: Record<number, string> = { 4: 'lg:col-span-4', 6: 'lg:col-span-6', 8: 'lg:col-span-8', 12: 'lg:col-span-12' };

/** Widens the last card of each row so no row is left with a gap. Cards never change order. */
function fitSpans(base: Span[]): number[] {
  const out: number[] = [...base];
  let row = 0;
  for (let i = 0; i < out.length; i++) {
    if (row + out[i] > 12) { out[i - 1] += 12 - row; row = 0; }
    row = (row + out[i]) % 12;
  }
  if (row > 0) out[out.length - 1] += 12 - row;
  return out;
}

/** The icon and colour of each headline number, so every tile reads at a glance. */
const KPI_LOOK: Record<string, { icon: ReactNode; tone: Accent }> = {
  'Awaiting first call': { icon: <Phone size={16} />, tone: 'warn' },
  'Awaiting first response': { icon: <Phone size={16} />, tone: 'warn' },
  'Calls today': { icon: <PhoneCall size={16} />, tone: 'info' },
  'Unread WhatsApp': { icon: <MessageCircle size={16} />, tone: 'ok' },
  'Overdue follow-ups': { icon: <AlarmClock size={16} />, tone: 'danger' },
  'My leads': { icon: <Users size={16} />, tone: 'brand' },
  'Project leads': { icon: <Users size={16} />, tone: 'brand' },
  Buyers: { icon: <Users size={16} />, tone: 'brand' },
  'New leads today': { icon: <Users size={16} />, tone: 'brand' },
  'Hot leads': { icon: <Flame size={16} />, tone: 'gold' },
  'Booked this month': { icon: <CalendarCheck size={16} />, tone: 'ok' },
  'Revenue this month': { icon: <IndianRupee size={16} />, tone: 'gold' },
  'Approvals waiting': { icon: <ListChecks size={16} />, tone: 'violet' },
  'Overdue payments': { icon: <Wallet size={16} />, tone: 'danger' },
  'Due in 7 days': { icon: <Clock size={16} />, tone: 'warn' },
};
/** A small picture for each "needs you now" tile. */
const ATTENTION_ICON: Record<string, ReactNode> = {
  'Overdue follow-ups': <AlarmClock size={16} />, 'Due today': <ListChecks size={16} />, 'Awaiting first call': <Phone size={16} />,
  'Awaiting first response': <Phone size={16} />, 'Unread WhatsApp': <MessageCircle size={16} />, 'Unassigned leads': <Users size={16} />,
  'Visits to confirm today': <CalendarCheck size={16} />, 'Visits running late': <Clock size={16} />, 'Approvals waiting': <ListChecks size={16} />,
  'Ad approvals': <Sparkles size={16} />, 'Team missed follow-ups': <AlarmClock size={16} />,
};
const CHANNEL_TONES: Accent[] = ['brand', 'info', 'violet', 'gold', 'ok', 'warn'];
const RANK_TONES: Accent[] = ['gold', 'muted', 'warn'];

const goalValue = (g: any, v: number) => (g.unit === 'lakhs' ? lakhs(v) : v);
const ROW_BASE = 'flex min-w-0 items-center gap-3 rounded-xl px-2 py-2';
const ROW_LINK = 'tile-row hover:bg-surface-2';
const ROW = `${ROW_BASE} ${ROW_LINK}`;
const CELL = 'num tile-row inline-flex min-h-9 min-w-9 items-center justify-end rounded-lg px-1.5 hover:bg-surface-2 hover:text-brand-ink max-sm:min-h-10';

/** A list row that opens `to` when tapped anywhere. Buttons and links inside it keep their own action. Plain when `to` is empty. */
function RowLink({ to, label, className, children }: { to?: string; label: string; className?: string; children: ReactNode }) {
  const link = useCardLink({ to, label, disabled: !to });
  return <li {...link} className={cx(link.className, className)}>{children}</li>;
}

/** A link when there is somewhere to go, plain text when this person cannot open that page. */
function Go({ to, className, linkClass, children, label }: { to?: string; className?: string; linkClass?: string; children: ReactNode; label?: string }) {
  return to ? <Link to={to} aria-label={label} className={cx(className, linkClass)}>{children}</Link> : <span className={className}>{children}</span>;
}

/** The animated night city behind the greeting: windows light up, the crane swings, the sun glows. */
const Skyline = () => <NightSkyline className="banner-skyline" />;

/** The greeting banner: the date, the day's key numbers, the month's score and the quick actions this person can take. */
function Hero({ greeting, name, role, numbers, score, scoreTo, waiting, onAddLead }: {
  greeting: string; name: string; role: string; numbers: { label: string; value: number; to?: string }[];
  score: number | null; scoreTo?: string; waiting: number; onAddLead?: () => void;
}) {
  const { can, on } = useAuth();
  const canOpen = useCanOpen();
  const date = new Date().toLocaleDateString('en-IN', { timeZone: 'Asia/Kolkata', weekday: 'long', day: 'numeric', month: 'long' });
  const action = 'btn inline-flex h-10 items-center gap-1.5 rounded-xl bg-white/15 px-3.5 text-sm font-medium whitespace-nowrap text-white ring-1 ring-white/25 hover:bg-white/25 max-sm:h-11';
  const main = 'btn inline-flex h-10 items-center gap-1.5 rounded-xl bg-white px-3.5 text-sm font-semibold whitespace-nowrap text-slate-900 shadow-[0_8px_20px_-10px_rgb(0_0_0/0.6)] hover:bg-white/90 max-sm:h-11';
  const works = isLeadRole(role);
  return (
    <section className="banner mb-4 rounded-3xl px-5 py-5 shadow-[0_18px_40px_-22px_rgb(0_0_0/0.6)] sm:px-7 sm:py-6">
      <Skyline />
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0">
          <p className="text-[13px] font-medium text-white/80">
            {canOpen('/calendar') ? <Link to="/calendar" className="rounded underline-offset-2 hover:text-white hover:underline" title="Open the calendar">{date}</Link> : date} · {ROLE_LABELS[role as keyof typeof ROLE_LABELS]}
          </p>
          <h1 className="page-title mt-0.5 text-[28px] leading-tight font-bold text-white sm:text-[34px]">{greeting}, {name}</h1>
        </div>
        {score != null && (
          <Go to={scoreTo} label={`Target met this month: ${score}%. Open performance.`} className="flex shrink-0 flex-col items-center gap-1 rounded-2xl p-1 text-white" linkClass="tile-row hover:bg-white/10">
            <Ring value={score} size={72} label="Target met this month" />
            <span className="text-[11px] font-medium text-white/80">Target met</span>
          </Go>
        )}
      </div>
      {!!numbers.length && (
        <ul className="-mx-2 mt-3 flex flex-wrap gap-x-3 gap-y-1">
          {numbers.map((n) => (
            <li key={n.label}>
              <Go to={n.to} className="block rounded-xl px-2 py-1" linkClass="tile-row hover:bg-white/12">
                <span className="block text-[12px] text-white/75">{n.label}</span>
                <span className="num block text-2xl font-semibold text-white"><CountUp value={n.value} /></span>
              </Go>
            </li>
          ))}
        </ul>
      )}
      <div className="mt-4 flex flex-wrap gap-2 lg:max-w-[64%]">
        {works && canOpen('/dial') && <Link to="/dial?start=1" className={main}><Phone size={15} />Start calling{waiting > 0 ? ` · ${waiting} waiting` : ''}</Link>}
        {onAddLead && <button type="button" className={action} onClick={onAddLead}><Plus size={15} />Add lead</button>}
        {works && <Link to="/followups" className={action}><AlarmClock size={15} />Follow-ups</Link>}
        {canOpen('/payments') && <Link to="/payments" className={action}><Wallet size={15} />Payment follow-up</Link>}
        {canOpen('/partners') && <Link to="/partners" className={action}><Handshake size={15} />Partners</Link>}
        {on('ai') && can('ai.use') && <button type="button" className={action} onClick={() => openAssistant('Give me a plan for today based on my priorities.')}><Sparkles size={15} />Plan my day</button>}
      </div>
    </section>
  );
}

/** This month's goals for the person's own role, and how much of the target is met. */
function Targets({ p, to, className }: { p: any; to?: string; className?: string }) {
  return (
    <Card tone="gold" className={className}>
      <CardHeader tone="gold" title="This month" icon={<Trophy size={16} />} more={to ? { to, label: 'Performance' } : undefined} />
      <div className="flex items-start gap-4 px-4">
        {p.score != null && (
          <Go to={to} label={`Target met ${p.score}%. Open performance.`} className="flex shrink-0 flex-col items-center gap-1 rounded-2xl p-1 text-ink" linkClass="tile-row hover:bg-surface-2">
            <Ring value={p.score} size={76} tone={p.score >= 100 ? 'ok' : p.score >= 60 ? 'brand' : 'danger'} label="Target met" />
            <span className="text-[11px] font-medium text-muted">Target met</span>
          </Go>
        )}
        <div className="min-w-0 flex-1 space-y-1">
          {p.goals.map((g: any) => (
            <Go key={g.key} to={to} className="block rounded-xl px-2 py-1.5 text-[13px]" linkClass="tile-row hover:bg-surface-2">
              <span className="flex justify-between gap-2"><span className="truncate">{g.label}</span><span className="num shrink-0 font-medium text-ink">{goalValue(g, g.actual)}{g.target ? ` / ${goalValue(g, g.target)}` : ''}</span></span>
              {g.target > 0 && <span className="mt-1.5 block"><Progress value={g.progress} size="sm" tone={g.progress >= 100 ? 'ok' : 'brand'} label={`${g.label}: ${Math.round(g.progress)}% of target`} /></span>}
            </Go>
          ))}
        </div>
      </div>
      <p className="flex flex-wrap items-center gap-x-2 gap-y-1 px-4 py-3 text-xs text-muted">
        {p.streak > 0 && <Badge tone="amber"><Flame size={12} />{p.streak} day streak</Badge>}
        <span>{p.score == null ? 'No target set for this month yet. ' : ''}{p.calls ? `${p.connect_rate}% connect rate · ${p.talk_minutes} min talk time` : ''}</span>
      </p>
    </Card>
  );
}

function tomorrowMorning() {
  const ist = new Date(Date.now() + 5.5 * 3600000);
  const utc = Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), ist.getUTCDate() + 1, 10) - 5.5 * 3600000;
  return new Date(utc).toISOString().slice(0, 19).replace('T', ' ');
}
const localInput = (d: Date) => new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16);

/** The person's own open follow-ups. Done can be undone for a few seconds; Snooze moves the time. */
function MyFollowUps({ tasks, reload, className }: { tasks: any[]; reload: () => unknown; className?: string }) {
  const done = useDeferredDone<number>({ send: (id) => api.post(`/tasks/${id}/complete`), doneText: 'Follow-up done', onSettled: () => reload() });
  const { busyId, run } = useRowAction<number>();
  const [custom, setCustom] = useState<any>(null);
  const [when, setWhen] = useState('');
  const snooze = async (id: number, body: object) => { if (await run(id, () => api.post(`/tasks/${id}/snooze`, body), 'Follow-up moved')) void reload(); };
  const shown = tasks.filter((t) => !done.gone.has(t.id));
  const whenOk = Boolean(when) && new Date(when).getTime() > Date.now();
  return (
    <Card tone="brand" className={className}>
      <CardHeader title="My follow-ups" icon={<ListChecks size={16} />} count={shown.length || undefined} more={{ to: '/followups', label: 'View all' }} />
      {!shown.length && <Empty title="Nothing due" art="done">You have no open follow-ups.</Empty>}
      <ul className="divide-y divide-line">
        {shown.map((t) => {
          const due = dueLabel(t.due_at);
          return (
            <RowLink key={t.id} to={`/leads/${t.lead_id}`} label={`Open follow-up with ${t.lead_name}`} className={cx('flex flex-wrap items-center gap-x-1.5 gap-y-1 px-2 py-1.5', done.leaving.has(t.id) && 'row-out')}>
              <Link to={`/leads/${t.lead_id}`} className={cx(ROW, 'flex-1')}>
                <Clock size={16} className={cx('shrink-0', due.tone === 'danger' ? 'text-danger' : due.tone === 'warn' ? 'text-warn' : 'text-muted')} />
                <span className="min-w-0 flex-1">
                  <span className="line-clamp-2 font-medium text-ink">{t.type}: {t.lead_name}</span>
                  <span className={cx('block text-[13px]', due.tone === 'danger' ? 'font-medium text-danger-ink' : due.tone === 'warn' ? 'font-medium text-warn-ink' : 'text-muted')}>{due.text}</span>
                </span>
              </Link>
              <span className="flex shrink-0 items-center gap-1 pr-2 max-sm:pl-2">
                <Link to={`/inbox/${t.lead_id}`} aria-label={`WhatsApp chat with ${t.lead_name}`} title="Open WhatsApp chat" className="tile-row grid size-10 place-items-center rounded-xl text-wa hover:bg-wa-soft"><MessageCircle size={17} /></Link>
                <Menu label={`Snooze the follow-up for ${t.lead_name}`} icon={<AlarmClock size={17} />} items={[
                  { label: '30 minutes', onClick: () => void snooze(t.id, { minutes: 30 }) },
                  { label: '1 hour', onClick: () => void snooze(t.id, { minutes: 60 }) },
                  { label: '3 hours', onClick: () => void snooze(t.id, { minutes: 180 }) },
                  { label: 'Tomorrow 10 am', onClick: () => void snooze(t.id, { due_at: tomorrowMorning() }) },
                  { label: 'Choose date and time', onClick: () => { setWhen(''); setCustom(t); } },
                ]} />
                <Button size="sm" busy={busyId === t.id} onClick={() => done.start([t.id])}>Done</Button>
              </span>
            </RowLink>
          );
        })}
      </ul>
      {custom && (
        <Modal title={`Move follow-up: ${custom.lead_name}`} onClose={() => setCustom(null)}
          footer={<><Button onClick={() => setCustom(null)}>Cancel</Button><Button variant="primary" disabled={!whenOk} onClick={async () => { await snooze(custom.id, { due_at: localToUtc(when) }); setCustom(null); }}>Move</Button></>}>
          <label className="block text-[13px] font-medium text-body">New date and time
            <Input type="datetime-local" className="mt-1" min={localInput(new Date())} value={when} onChange={(e) => setWhen(e.target.value)} />
          </label>
          {Boolean(when) && !whenOk && <p className="mt-1 text-xs text-danger-ink">Pick a time that is still to come.</p>}
        </Modal>
      )}
    </Card>
  );
}

/** Admin only: the newest bookings, with erase for mistakes. */
function LatestBookings({ rows, onChange, canBook, className }: { rows: any[]; onChange: () => void; canBook: boolean; className?: string }) {
  const [erasing, setErasing] = useState<number | null>(null);
  return (
    <Card tone="ok" className={className}>
      <CardHeader tone="ok" title="Latest bookings" icon={<IndianRupee size={16} />} more={canBook ? { to: '/bookings', label: 'All bookings' } : undefined} />
      {!rows.length ? <Empty title="No bookings yet" art="money" /> : (
        <ul className="divide-y divide-line">
          {rows.map((b) => (
            <RowLink key={b.id} to={`/leads/${b.lead_id}`} label={`Open booking of ${b.lead_name}`} className="flex flex-wrap items-center gap-2 px-2 py-1 pr-6 text-sm">
              <Link to={`/leads/${b.lead_id}`} className={cx(ROW, 'flex-1')}>
                <span className="min-w-0 flex-1"><span className="block truncate font-medium text-ink">{b.lead_name}</span>
                  <span className="block truncate text-xs text-muted">{b.project_name} · {b.tower}-{b.unit_number} · {ago(b.created_at)}</span></span>
              </Link>
              <span className="flex shrink-0 items-center gap-2 pr-2 max-sm:pl-2">
                <Go to={canBook ? `/bookings?open=${b.id}` : undefined} label={`Open the booking of ${b.lead_name}`} className="num font-medium text-ink" linkClass={CELL}>{lakhs(b.amount_lakhs)}</Go>
                {b.status !== 'active' && <Badge tone="red">Cancelled</Badge>}
                <EraseButton onClick={() => setErasing(b.id)} />
              </span>
            </RowLink>
          ))}
        </ul>
      )}
      {erasing && <EraseBooking bookingId={erasing} onClose={() => setErasing(null)} onDone={() => { setErasing(null); onChange(); }} />}
    </Card>
  );
}

/** Admins and Site Heads: this month's best telecallers. Leads they own and leads they passed on both count. */
function TopTelecallers({ rows, canPerf, className }: { rows: any[]; canPerf: boolean; className?: string }) {
  return (
    <Card tone="gold" className={className}>
      <CardHeader tone="gold" title="Top telecallers" icon={<Trophy size={16} />} hint="This month, by bookings, then site visits, qualified leads and calls" />
      {!rows.length ? <Empty title="No telecaller results yet this month" art="people" /> : (
        <ol className="divide-y divide-line">
          {rows.map((t, i) => (
            <RowLink key={t.id} to={canPerf ? `/performance?owner=${t.id}` : undefined} label={`Open performance of ${t.name}`} className="flex items-center gap-2 px-2 py-1 pr-6 text-sm">
              <Go to={canPerf ? `/performance?owner=${t.id}` : undefined} className={cx(ROW_BASE, 'flex-1')} linkClass={ROW_LINK}>
                <span className={cx('grid size-7 shrink-0 place-items-center rounded-full bg-[var(--t-soft)] text-xs font-bold text-[var(--t-ink)] ring-1 ring-[color-mix(in_srgb,var(--t)_35%,transparent)]', toneClass(i < 3 ? RANK_TONES[i] : 'brand'))}>{i + 1}</span>
                <span className="min-w-0 flex-1 truncate font-medium text-ink">{t.name}</span>
              </Go>
              <span className="num flex shrink-0 gap-3 pr-2 text-xs text-muted">
                <span><b className="text-ink">{t.bookings}</b> booked</span><span><b className="text-ink">{t.visits}</b> visits</span>
                <span className="max-sm:hidden"><b className="text-ink">{t.qualified}</b> qualified</span><span className="max-sm:hidden"><b className="text-ink">{t.calls}</b> calls</span>
              </span>
            </RowLink>
          ))}
        </ol>
      )}
    </Card>
  );
}

const CHANNEL_GROUPS: Record<string, string[]> = {
  Portals: ['99acres', 'MagicBricks', 'Housing.com'],
  'Manual and referrals': ['Manual', 'Walk-in', 'Referral', 'Channel Partner'],
};

/** Where leads come from: the channel tiles, or one bar per source. */
function LeadSources({ channels, sources, leadsTo, className }: { channels: any[]; sources: any[]; leadsTo: (query: string) => string; className?: string }) {
  const tabs = [...(channels.length ? [{ value: 'channels' as const, label: 'Channels' }] : []), ...(sources.length ? [{ value: 'sources' as const, label: 'Sources' }] : [])];
  const [picked, setPicked] = useState<'channels' | 'sources'>('channels');
  const tab = tabs.some((t) => t.value === picked) ? picked : tabs[0]?.value ?? 'sources';
  const sourceLink = (source: string) => leadsTo(`source=${encodeURIComponent(source)}`);
  return (
    <Card tone="violet" className={className}>
      <CardHeader tone="violet" title="Where leads come from" icon={<Users size={16} />} hint="Tap a source to see its leads" />
      {tabs.length > 1 && <div className="mb-3 px-4"><Tabs label="Lead source view" value={tab} onChange={setPicked} tabs={tabs} /></div>}
      {tab === 'channels' && (
        <div className="grid grid-cols-2 gap-2.5 px-4 pb-4 sm:grid-cols-3">
          {channels.map((c: any, ci: number) => {
            const members = CHANNEL_GROUPS[c.label];
            const source = c.label === 'Sheets' ? 'Sheet Upload' : c.label;
            return (
              <div key={c.label} className={cx('relative overflow-hidden rounded-2xl border border-t-2 border-line border-t-[var(--t)] bg-[linear-gradient(180deg,var(--t-soft),transparent_70%)] px-3.5 py-3', toneClass(CHANNEL_TONES[ci % CHANNEL_TONES.length]))}>
                {members ? (
                  <>
                    <p className="truncate text-[13px] text-muted">{c.label}</p>
                    <p className="num text-xl font-semibold text-ink">{c.value}</p>
                    <div className="mt-1 flex items-center justify-between gap-2">
                      <span className="text-xs text-muted">{c.today} today</span>
                      <Menu label={`Sources in ${c.label}`} align="left" items={members.map((m) => ({ label: m, to: sourceLink(m) }))}><span className="text-[13px]">Open</span></Menu>
                    </div>
                  </>
                ) : (
                  <>
                    <Link to={sourceLink(source)} className="tile-row block rounded-lg after:absolute after:inset-0 after:rounded-2xl hover:text-brand-ink">
                      <span className="flex items-center justify-between gap-2"><span className="truncate text-[13px] text-muted">{c.label}</span><ArrowRight size={13} className="tile-go text-muted" aria-hidden="true" /></span>
                      <span className="num block text-xl font-semibold text-ink">{c.value}</span>
                    </Link>
                    <Link to={leadsTo(`source=${encodeURIComponent(source)}&date=today`)} className="relative z-[1] mt-1 inline-flex min-h-8 items-center rounded-lg text-xs text-muted underline-offset-2 hover:text-brand-ink hover:underline max-sm:min-h-10">{c.today} today</Link>
                  </>
                )}
              </div>
            );
          })}
        </div>
      )}
      {tab === 'sources' && <BarList rows={sources} share href={(r) => sourceLink(r.label)} />}
    </Card>
  );
}

export default function Dashboard() {
  const { user, can, on } = useAuth();
  const canOpen = useCanOpen();
  const [adding, setAdding] = useState(false);
  const { f, set, clear, activeCount } = useFilters(['date', 'from', 'to', 'project', 'owner'] as const);
  const manager = isManager(user!.role);
  const query = new URLSearchParams();
  const bounds = dateBounds(f.date, f.from, f.to);
  if (bounds.from) query.set('created_from', bounds.from);
  if (bounds.to) query.set('created_to', bounds.to);
  if (f.project) query.set('project', f.project);
  if (f.owner) query.set('owner', f.owner);
  const { data, error, loading, reload } = useApi(`/dashboard?${query}`, ['leads', 'visits', 'inbox', 'approvals']);
  const { data: brief } = useApi('/brief', ['leads', 'visits', 'inbox']);
  const { data: projects } = useApi(manager ? '/projects' : null);
  const { data: directory } = useApi(manager ? '/directory' : null);
  const showTeamPerformance = isManager(user!.role) && on('performance');
  const { data: performance, loading: perfLoading } = useApi(showTeamPerformance ? `/performance?${query}` : null, ['leads']);
  const { data: summary } = useApi('/followups/summary', ['leads', 'notifications']);
  const { data: bookings } = useApi(canOpen('/bookings') ? '/bookings' : null, ['bookings']);
  const { data: payments } = useApi(user!.role === 'payment_followup' && canOpen('/payments') ? '/payments/dashboard' : null, ['bookings']);
  const { data: marketing } = useApi(canOpen('/marketing') ? '/marketing/team' : null, ['marketing']);
  if (loading && !data) return <Spinner />;
  if (error || !data) return <Page><ErrorNote onRetry={() => void reload()}>{error || 'The dashboard could not load.'}</ErrorNote></Page>;

  const role = user!.role;
  const hour = Number(new Date().toLocaleString('en-US', { timeZone: 'Asia/Kolkata', hour: 'numeric', hour12: false }));
  const greeting = hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening';
  const firstName = user!.name.split(' ')[0];
  const worker = !manager && isLeadRole(role);
  const s = data.stats;
  const trend: { leads: number[]; calls: number[]; visits: number[]; bookings: number[] } | undefined = data.trend;

  // ---------- Where each number leads ----------
  /** The link, or nothing when this person's menu does not have that page. */
  const open = (path: string) => (canOpen(path) ? path : undefined);
  /** Carries the dashboard's own project, person and date filters into the list that opens. */
  // `date: false` for a page whose date means something other than when the lead was created.
  const scoped = (path: string, { date = true } = {}) => {
    const [base, qs = ''] = path.split('?');
    const p = new URLSearchParams(qs);
    if (f.project && !p.has('project')) p.set('project', f.project);
    if (f.owner && !p.has('owner')) p.set('owner', f.owner);
    if (date && f.date && !p.has('date')) { p.set('date', f.date); if (f.from) p.set('from', f.from); if (f.to) p.set('to', f.to); }
    const out = p.toString();
    return out ? `${base}?${out}` : base;
  };
  // Only leads nobody has answered yet, the same as the count.
  const waitingTo = scoped('/leads?stage=Not%20Contacted&waiting=1');
  // Bookings matches a project by its name. The count is bookings made this month, as this list shows.
  const projectName = f.project ? projects?.projects.find((p: any) => String(p.id) === f.project)?.name : undefined;
  const bookingsMonth = `/bookings?date=this_month&status=active${projectName ? `&project=${encodeURIComponent(projectName)}` : ''}`;
  const perfMine = open(manager && isLeadRole(role) ? `/performance?owner=${user!.id}` : '/performance');
  const payProject = payments?.project_id ? `&project=${payments.project_id}` : '';
  const DEST: Record<string, string | undefined> = {
    'Overdue follow-ups': open(scoped('/followups', { date: false })),
    'Due today': open('/followups?view=today'),
    'Awaiting first call': waitingTo,
    'Awaiting first response': waitingTo,
    'Unread WhatsApp': scoped('/inbox?view=unread', { date: false }),
    'Unassigned leads': scoped('/leads?owner=none'),
    'Visits to confirm today': open('/visits?view=list&date=today&attention=confirm'),
    'Visits running late': open('/visits?view=list&date=today&attention=late'),
    'Site visits today': open('/visits?view=list&date=today'),
    'Approvals waiting': open('/approvals?status=pending'),
    'Ad approvals': open('/marketing?tab=approvals'),
    'Team missed follow-ups': open(scoped('/performance?sort=missed')),
    'New leads today': scoped('/leads?date=today'),
    'My leads': scoped('/leads'),
    'Project leads': scoped('/leads'),
    Buyers: open('/payments') ?? open('/bookings'),
    'Hot leads': scoped('/leads?temperature=Hot&sort=score'),
    'Calls today': manager ? open('/performance?date=today&sort=calls') : open('/dial'),
    'Booked this month': open(bookingsMonth) ?? '/leads?stage=Booked',
    'Revenue this month': open(`${bookingsMonth}&sort=value`),
    'Overdue payments': open(`/payments?state=Overdue${payProject}`),
    'Due in 7 days': open(`/payments?state=Due%20in%207%20days${payProject}`),
  };

  // ---------- The four main numbers for this role ----------
  type Kpi = { label: string; value: any; hint?: string; alert?: boolean; spark?: number[]; delta?: { value: number; label: string } };
  // A tile for a part switched off in Settings → Features is left out.
  const kpis: Kpi[] = (STATS[role] ?? STATS.default)(s).filter((k) => k.label !== 'Approvals waiting' || on('approvals'));
  if (role === 'payment_followup' && payments) {
    const project = payments.projects?.length > 1 ? payments.projects.find((p: any) => p.id === payments.project_id)?.name : undefined;
    kpis.push(
      { label: 'Overdue payments', value: lakhs(payments.summary.overdue_lakhs), alert: payments.summary.overdue_lakhs > 0, hint: project },
      { label: 'Due in 7 days', value: lakhs(payments.summary.due_week_lakhs), hint: project },
    );
  }
  if (trend) {
    const withTrend = (label: string, points: number[], compare: boolean) => {
      const k = kpis.find((x) => x.label === label);
      if (!k || !points?.length) return;
      k.spark = points;
      const change = compare ? delta(points[points.length - 1], points[points.length - 2]) : null;
      if (change != null) k.delta = { value: change, label: 'vs yesterday' };
    };
    withTrend('New leads today', trend.leads, true);
    withTrend('Calls today', trend.calls, true);
    withTrend('Booked this month', trend.bookings, false);
  }
  const kpiLabels = new Set(kpis.map((k) => k.label));

  // The day's key numbers for the banner. Payment Follow-up has no calls or visits, so sees their buyers instead.
  const dayNumbers = (role === 'payment_followup'
    ? [{ label: 'Buyers', value: s.totalLeads }, { label: 'Booked this month', value: s.bookedThisMonth }]
    : [
        { label: 'New leads today', value: s.newToday },
        { label: 'Calls today', value: s.callsToday },
        { label: 'Site visits today', value: data.visitsToday.length },
        { label: 'Overdue follow-ups', value: s.overdueTasks },
      ]).filter((n) => !kpiLabels.has(n.label) && (n.label !== 'Site visits today' || on('visits'))).map((n) => ({ ...n, to: DEST[n.label] }));

  // ---------- Needs you now ----------
  const visits: any[] = data.visitsToday;
  type Tone = 'danger' | 'warn' | 'brand';
  const attention = ([
    ['Overdue follow-ups', s.overdueTasks, true, 'Past their time. Clear these first.', 'danger'],
    ['Due today', summary?.today ?? 0, true, 'Still to do before the day ends.', 'warn'],
    [role === 'telecaller' ? 'Awaiting first call' : 'Awaiting first response', s.awaitingResponse, role !== 'payment_followup', 'New leads nobody has called yet.', 'brand'],
    ['Unread WhatsApp', s.unread, true, 'Customers waiting for a reply.', 'brand'],
    ['Unassigned leads', s.unassigned, can('lead.reassign'), 'No owner yet. Assign them.', 'warn'],
    ['Visits to confirm today', visits.filter((v) => visitToConfirm(v.status, v.scheduled_at)).length, on('visits'), 'The customer has not confirmed yet.', 'warn'],
    ['Visits running late', visits.filter((v) => visitLate(v.status, v.scheduled_at)).length, on('visits'), 'The customer has not arrived.', 'danger'],
    ['Approvals waiting', s.pendingApprovals, can('approval.review') && on('approvals'), on('discounts') ? 'Bookings and discounts waiting for your decision.' : 'Bookings waiting for your decision.', 'warn'],
    ['Ad approvals', marketing?.pending ?? 0, canOpen('/marketing'), 'Ads waiting for your go-ahead.', 'warn'],
    ['Team missed follow-ups', performance?.totals.missed ?? 0, manager, 'Missed by your team in this period.', 'danger'],
  ] as [string, number, boolean, string, Tone][])
    .filter(([label, count, shown]) => shown && count > 0 && !kpiLabels.has(label))
    .slice(0, 6);

  // ---------- Money, from the active bookings ----------
  const activeBookings: any[] = bookings?.bookings.filter((b: any) => b.status === 'active') ?? [];
  const sum = (key: string) => Math.round(activeBookings.reduce((t, b) => t + (Number(b[key]) || 0), 0) * 100) / 100;
  const collectedPct = pct(sum('collected_lakhs'), sum('amount_lakhs'));
  const withOverdue = activeBookings.filter((b) => b.overdue > 0).length;

  // India days, the same days the server counts by. (UTC dates put every bar one day early between midnight and 5:30 AM.)
  const istNow = new Date(Date.now() + 330 * 60000);
  const days = Array.from({ length: 14 }, (_, i) =>
    new Date(Date.UTC(istNow.getUTCFullYear(), istNow.getUTCMonth(), istNow.getUTCDate() - (13 - i))).toLocaleDateString('en-IN', { timeZone: 'UTC', day: 'numeric', month: 'short' }));
  const missedAgents = performance ? [...performance.agents].filter((a: any) => a.missed > 0).sort((a: any, b: any) => b.missed - a.missed).slice(0, 3) : [];
  const queueTitle = role === 'telecaller' ? 'Call queue' : 'Priority leads';
  const canPerf = canOpen('/performance');
  const reportsTo = open('/reports');

  const cards: { key: string; span: Span; show: boolean; render: (cls: string) => ReactNode }[] = [
    { key: 'tasks', span: worker ? 8 : 4, show: true, render: (cls) => <MyFollowUps tasks={data.myTasks} reload={reload} className={cls} /> },
    { key: 'month', span: 4, show: !!brief?.progress?.goals?.length, render: (cls) => <Targets p={brief.progress} to={perfMine} className={cls} /> },
    {
      key: 'queue', span: 8, show: worker || data.queue.length > 0, render: (cls) => (
        <Card tone="brand" className={cls}>
          <CardHeader title={queueTitle} icon={<Phone size={16} />} hint="New leads first, then highest score"
            action={canOpen('/dial') ? <LinkButton to="/dial?start=1" size="sm" variant="primary"><Phone size={14} />Start calling</LinkButton> : undefined}
            more={{ to: `/leads?owner=${user!.id}`, label: 'All leads' }} />
          {!data.queue.length && <Empty title="Your queue is clear" art="done" />}
          <ul className="divide-y divide-line">
            {data.queue.map((l: any) => (
              <li key={l.id} className="px-2 py-1">
                <Link to={`/leads/${l.id}`} className={ROW}>
                  <span className="min-w-0 flex-1">
                    <span className="block truncate font-medium text-ink">{l.name}</span>
                    <span className="block truncate text-[13px] text-muted">{l.project_name ?? 'No project'} · {l.source} · {ago(l.created_at)}</span>
                  </span>
                  <TempBadge value={l.temperature} score={l.score} />
                  <ArrowRight size={15} className="tile-go hidden text-muted sm:block" aria-hidden="true" />
                </Link>
              </li>
            ))}
          </ul>
        </Card>
      ),
    },
    {
      key: 'funnel', span: 8, show: !worker, render: (cls) => (
        <Card tone="info" className={cls}>
          <CardHeader tone="info" title="Sales funnel" icon={<ChartColumn size={16} />} hint="Leads currently in each stage. Tap a stage to open it." />
          <Funnel rows={data.funnel} conversion href={(r) => scoped(`/leads?stage=${encodeURIComponent(r.stage)}`)} />
        </Card>
      ),
    },
    {
      key: 'visits', span: 4, show: on('visits'), render: (cls) => (
        <Card tone="violet" className={cls}>
          <CardHeader tone="violet" title="Today's site visits" icon={<CalendarCheck size={16} />} count={visits.length || undefined} more={{ to: '/visits?view=list&date=today', label: 'View all' }} />
          {!visits.length && <Empty title="No visits today" art="calendar" />}
          <ul className="divide-y divide-line">
            {visits.map((v) => {
              const late = visitLate(v.status, v.scheduled_at);
              const until = timeUntil(v.scheduled_at);
              return (
                <RowLink key={v.id} to={`/leads/${v.lead_id}`} label={`Open visit of ${v.lead_name}`} className="flex items-center gap-2 px-2 py-1">
                  <Link to={`/leads/${v.lead_id}`} className={cx(ROW, 'flex-1')}>
                    <span className="min-w-0 flex-1">
                      <span className="block truncate font-medium text-ink">{v.lead_name}</span>
                      <span className="block truncate text-[13px] text-muted">{timeOnly(v.scheduled_at)} · {v.project_name}</span>
                      {['Scheduled', 'Confirmed'].includes(v.status) && <span className={cx('block text-xs font-medium', late ? 'text-danger-ink' : until.tone === 'warn' ? 'text-warn-ink' : 'text-muted')}>{late ? `Running late · ${until.text}` : until.text}</span>}
                    </span>
                  </Link>
                  <Link to={`/visits?view=list&date=today&q=${encodeURIComponent(v.lead_name)}`} aria-label={`${v.status}. Open this visit in Site Visits.`} className="tile-row mr-2 inline-flex min-h-9 shrink-0 items-center rounded-full max-sm:min-h-10">
                    <Badge tone={late ? 'red' : ['Scheduled', 'Confirmed'].includes(v.status) ? 'brand' : 'green'}>{v.status}</Badge>
                  </Link>
                </RowLink>
              );
            })}
          </ul>
        </Card>
      ),
    },
    {
      key: 'trend', span: 8, show: !!trend, render: (cls) => (
        <Card tone="info" className={cls}>
          <CardHeader tone="info" title="Last 14 days" icon={<ChartColumn size={16} />} hint="New leads and calls, day by day" more={reportsTo ? { to: reportsTo, label: 'Reports' } : undefined} />
          <AreaChart label="New leads and calls over the last 14 days" labels={days}
            series={[{ label: 'New leads', points: trend!.leads, tone: 1 }, { label: 'Calls', points: trend!.calls, tone: 'muted' }]} />
        </Card>
      ),
    },
    {
      key: 'money', span: 4, show: canOpen('/bookings') && !!bookings?.bookings.length, render: (cls) => (
        <Card tone="ok" className={cls}>
          <CardHeader tone="ok" title="Money" icon={<IndianRupee size={16} />} hint="From active bookings" more={{ to: '/bookings', label: 'All bookings' }} />
          <div className="space-y-1 px-2 pb-3">
            <Link to="/bookings?status=active" className={cx(ROW, 'justify-between')}>
              <span className="text-[13px] text-body">Active bookings</span>
              <span className="flex items-center gap-2"><span className="num text-xl font-semibold text-ink"><CountUp value={activeBookings.length} /></span><ArrowRight size={14} className="tile-go text-muted" aria-hidden="true" /></span>
            </Link>
            {on('payments') && <Link to="/bookings?status=active&sort=balance" className="tile-row block rounded-xl px-2 py-2 hover:bg-surface-2">
              <span className="mb-1.5 flex items-baseline justify-between gap-2 text-[13px]"><span className="text-body">Collected so far</span><span className="num font-semibold text-ink">{collectedPct}%</span></span>
              <Progress value={collectedPct} tone="ok" label={`Collected ${collectedPct}% of the booked amount`} />
              <span className="num mt-1 block text-xs text-muted">{lakhs(sum('collected_lakhs'))} of {lakhs(sum('amount_lakhs'))}</span>
            </Link>}
            {on('payments') && <Link to="/bookings?payment=overdue" className={cx(ROW, 'justify-between')}>
              <span className="flex items-center gap-2 text-[13px] text-body"><StatusDot tone={withOverdue ? 'danger' : 'ok'} />With overdue payments</span>
              <span className="flex items-center gap-2"><span className={cx('num text-xl font-semibold', withOverdue ? 'text-danger' : 'text-ink')}><CountUp value={withOverdue} /></span><ArrowRight size={14} className="tile-go text-muted" aria-hidden="true" /></span>
            </Link>}
          </div>
        </Card>
      ),
    },
    {
      key: 'sources', span: 8, show: (!worker && data.channels.length > 0) || data.bySource.length > 0,
      render: (cls) => <LeadSources channels={worker ? [] : data.channels} sources={data.bySource} leadsTo={(q) => scoped(`/leads?${q}`)} className={cls} />,
    },
    {
      key: 'outcomes', span: 4, show: data.callOutcomes.length > 0, render: (cls) => (
        <Card tone="warn" className={cls}>
          <CardHeader tone="warn" title="Call outcomes" icon={<PhoneCall size={16} />} hint="Leads by the result of their last call" />
          <BarList rows={data.callOutcomes} tone={3} href={(r: any) => ((DISPOSITIONS as readonly string[]).includes(r.label) ? scoped(`/leads?disposition=${encodeURIComponent(r.label)}`) : undefined)} />
        </Card>
      ),
    },
    {
      key: 'calls', span: 4, show: canOpen('/calls'), render: (cls) => (
        <Card to="/calls" tone="info" className={cx(cls, 'px-4 py-4')}>
          <span className="flex items-center justify-between gap-2">
            <IconChip icon={<PhoneCall size={19} />} tone="info" solid />
            <ArrowRight size={16} className="tile-go text-muted" aria-hidden="true" />
          </span>
          <span className="mt-3 block text-[15px] font-semibold text-ink">Calls and recordings</span>
          <span className="mt-0.5 block text-[13px] text-muted">See every call, listen to recordings and clear the review list.</span>
        </Card>
      ),
    },
    {
      key: 'team', span: 8, show: showTeamPerformance && (!!performance || perfLoading), render: (cls) => (
        <Card tone="info" className={cls}>
          <CardHeader tone="info" title="Team follow-ups" icon={<Users size={16} />} hint={`${f.date ? 'For the selected period' : 'Last 30 days'}${performance ? ` · ${performance.totals.due} due` : ''}`}
            more={canPerf ? { to: scoped('/performance'), label: 'Full performance' } : undefined} />
          {!performance ? <div className="px-4 pb-4"><Skeleton kind="chart" /></div> : (
            <>
              <div className="px-4 pb-3">
                <Donut label="Team follow-ups: on time, done late and missed" size={128}
                  center={<span><span className="num block text-2xl leading-none font-semibold text-ink">{performance.totals.on_time_rate == null ? '—' : `${performance.totals.on_time_rate}%`}</span><span className="text-[11px] text-muted">on time</span></span>}
                  segments={[
                    { label: 'On time', value: performance.totals.on_time, tone: 'ok', to: canPerf ? scoped('/performance?sort=on_time') : undefined },
                    { label: 'Done late', value: performance.totals.late, tone: 'warn', to: canPerf ? scoped('/performance') : undefined },
                    { label: 'Missed', value: performance.totals.missed, tone: 'danger', to: canPerf ? scoped('/performance?sort=missed') : undefined },
                  ]} />
              </div>
              {!!missedAgents.length && (
                <ul className="divide-y divide-line border-t border-line">
                  {missedAgents.map((a: any) => (
                    <li key={a.id} className="px-2 py-1">
                      <Go to={open(`/followups?owner=${a.id}`)} className={cx(ROW_BASE, 'text-sm')} linkClass={ROW_LINK}>
                        <Avatar name={a.name} size="sm" /><span className="min-w-0 flex-1 truncate text-ink">{a.name}</span><Badge tone="red">{a.missed} missed</Badge>
                      </Go>
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
        </Card>
      ),
    },
    {
      key: 'board', span: 8, show: data.leaderboard.length > 0, render: (cls) => (
        <Card tone="gold" className={cls}>
          <CardHeader tone="gold" title="Team leaderboard" icon={<Trophy size={16} />} hint="This month's results. Tap a number to open the list." />
          <div className="grid grid-cols-4 gap-x-2 border-b border-line px-4 pb-2 text-right text-[13px] font-medium text-muted max-sm:hidden sm:grid-cols-[minmax(0,1fr)_repeat(4,4.75rem)]" aria-hidden="true">
            <span className="text-left">Name</span><span>Leads</span><span>Calls today</span><span>Visits</span><span>Booked</span>
          </div>
          <ul className="divide-y divide-line pb-1">
            {data.leaderboard.map((u: any) => {
              const cells: [string, number, string | undefined][] = [
                ['Leads', u.leads, `/leads?owner=${u.id}`],
                ['Calls today', u.calls_today, canPerf ? `/performance?owner=${u.id}&date=today` : undefined],
                // Visits done and bookings made this month: the person's Performance page for this month shows the same two numbers.
                ['Visits', u.visits_month, canPerf ? `/performance?owner=${u.id}&date=this_month` : open(`/visits?view=list&host=${encodeURIComponent(u.name)}&date=this_month`)],
                ['Booked', u.booked_month, canPerf ? `/performance?owner=${u.id}&date=this_month` : `/leads?owner=${u.id}&stage=Booked`],
              ];
              return (
                <RowLink key={u.id} to={canPerf ? `/performance?owner=${u.id}` : undefined} label={`Open performance of ${u.name}`} className="grid grid-cols-4 items-center gap-x-2 gap-y-1 px-2 py-1.5 text-sm sm:grid-cols-[minmax(0,1fr)_repeat(4,4.75rem)] sm:pr-6">
                  <Go to={canPerf ? `/performance?owner=${u.id}` : undefined} className={cx(ROW_BASE, 'col-span-4 sm:col-span-1')} linkClass={ROW_LINK}>
                    <Avatar name={u.name} size="sm" />
                    <span className="min-w-0"><span className="block truncate font-medium text-ink">{u.name}</span><span className="block truncate text-xs text-muted">{ROLE_LABELS[u.role as keyof typeof ROLE_LABELS]}</span></span>
                  </Go>
                  {cells.map(([label, value, to]) => (
                    <span key={label} className="flex flex-col items-center sm:items-end">
                      <Go to={to} label={`${u.name}: ${value} ${label.toLowerCase()}`} className={cx('num', label === 'Booked' && 'font-semibold text-ink')} linkClass={CELL}>{value}</Go>
                      <span className="text-[11px] text-muted sm:hidden">{label}</span>
                    </span>
                  ))}
                </RowLink>
              );
            })}
          </ul>
        </Card>
      ),
    },
    { key: 'tele', span: 6, show: !!data.top_telecallers, render: (cls) => <TopTelecallers rows={data.top_telecallers} canPerf={canPerf} className={cls} /> },
    { key: 'latest', span: 6, show: !!data.latest_bookings, render: (cls) => <LatestBookings rows={data.latest_bookings} onChange={() => void reload()} canBook={canOpen('/bookings')} className={cls} /> },
  ];
  const visible = cards.filter((c) => c.show);
  const spans = fitSpans(visible.map((c) => c.span));

  return (
    <Page>
      <Hero greeting={greeting} name={firstName} role={role} numbers={dayNumbers} score={brief?.progress?.score ?? null} scoreTo={perfMine}
        waiting={s.awaitingResponse} onAddLead={can('lead.create') ? () => setAdding(true) : undefined} />
      {manager && (
        <FilterBar activeCount={activeCount} onClear={clear}>
          <DatePill label="Leads created" preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => set({ date, from, to })} />
          <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(project) => set({ project })} />
          <FilterPill label="Assigned to" value={f.owner} options={directory?.users.filter((u: any) => isLeadRole(u.role)).map((u: any) => ({ value: String(u.id), label: u.name })) ?? []} onChange={(owner) => set({ owner })} />
        </FilterBar>
      )}

      <Card tone="warn" className="mb-4">
        <CardHeader tone="warn" title="Needs you now" icon={<Zap size={16} />} hint={attention.length ? 'Tap a number to open its list' : undefined}
          action={can('ai.use') ? <Button size="sm" onClick={() => openAssistant('Give me a plan for today based on my priorities.')}><Sparkles size={14} />Ask AI</Button> : undefined} />
        {attention.length ? (
          <div className="grid grid-cols-2 gap-2.5 px-4 pb-4 sm:grid-cols-3 lg:grid-cols-[repeat(auto-fit,minmax(9.25rem,1fr))]">
            {attention.map(([label, count, , reason, tone]) => (
              <Go key={label} to={DEST[label]} className={cx('block rounded-2xl border border-[color-mix(in_srgb,var(--t)_22%,var(--line))] bg-[linear-gradient(160deg,var(--t-soft),transparent_75%)] px-3.5 py-3', toneClass(tone))} linkClass="tile">
                <span className="flex items-center justify-between gap-2"><IconChip icon={ATTENTION_ICON[label] ?? <Zap size={16} />} tone={tone} size="sm" />{DEST[label] && <ArrowRight size={14} className="tile-go text-muted" aria-hidden="true" />}</span>
                <span className={cx('num mt-2 block text-[28px] leading-tight font-bold', tone === 'danger' ? 'text-danger' : 'text-ink')}><CountUp value={count} /></span>
                <span className="block text-[13px] font-medium text-ink">{label}</span>
                <span className="mt-0.5 block text-xs text-muted">{reason}</span>
              </Go>
            ))}
          </div>
        ) : (
          <div className="flex items-center gap-3 px-4 pb-4"><SuccessTick size={36} /><p className="font-medium text-ink">You are all caught up</p></div>
        )}
        <div className="border-t border-line px-2 pt-2.5 pb-2">
          <h3 className="px-2 pb-1 text-[13px] font-semibold text-muted">Suggested next steps</h3>
          {!brief ? <div className="px-2 pb-2"><Skeleton kind="list" rows={2} /></div> : (
            <ul>
              {brief.items.map((text: string, i: number) => {
                const link = brief.links?.[i];
                const to = typeof link === 'string' && link.startsWith('/') && canOpen(link) ? link : undefined;
                return (
                  <li key={text}>
                    <Go to={to} className={cx(ROW_BASE, 'text-sm')} linkClass={ROW_LINK}>
                      <span className="mt-0.5 size-1.5 shrink-0 rounded-full bg-brand" aria-hidden="true" />
                      <span className="min-w-0 flex-1 text-body">{text}</span>
                      {to && <ArrowRight size={14} className="tile-go text-muted" aria-hidden="true" />}
                    </Go>
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      </Card>

      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        {kpis.map((k) => <Stat key={k.label} label={k.label} value={k.value} hint={k.hint} tone={k.alert ? 'alert' : KPI_LOOK[k.label]?.tone} icon={KPI_LOOK[k.label]?.icon} to={DEST[k.label]} spark={k.spark} delta={k.delta} />)}
      </div>

      <div className="mt-4 grid gap-4 lg:grid-cols-12">
        {visible.map((c, i) => <Fragment key={c.key}>{c.render(SPAN[spans[i]])}</Fragment>)}
      </div>
      {adding && <AddLeadModal onClose={() => { setAdding(false); void reload(); }} />}
    </Page>
  );
}
