import { Activity, Camera, ChevronRight, Download, Eye, Headphones, KeyRound, LogIn, LogOut, MonitorSmartphone, Moon, ShieldAlert, ShieldCheck, Smartphone, Trash2 } from 'lucide-react';
import { useEffect, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, CardHeader, Empty, Input, PageHeader, Segmented, Spinner, Switch, cx, useAction } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';

type DotTone = 'danger' | 'warn' | 'ok' | 'brand' | 'muted';
const SEVERITY: Record<string, { label: string; tone: 'red' | 'amber' | 'neutral'; dot: DotTone }> = {
  high: { label: 'High', tone: 'red', dot: 'danger' },
  medium: { label: 'Medium', tone: 'amber', dot: 'warn' },
  low: { label: 'Low', tone: 'neutral', dot: 'muted' },
};

const RULE_ICONS: Record<string, ReactNode> = {
  failed_logins: <KeyRound size={15} />, new_device: <MonitorSmartphone size={15} />, odd_hours: <Moon size={15} />,
  mass_view: <Eye size={15} />, bulk_export: <Download size={15} />, recordings: <Headphones size={15} />,
  mass_change: <Trash2 size={15} />, phone_tamper: <Smartphone size={15} />, screen_capture: <Camera size={15} />,
};

const DOT: Record<DotTone, string> = {
  danger: 'bg-danger-soft text-danger-ink', warn: 'bg-warn-soft text-warn-ink', ok: 'bg-ok-soft text-ok-ink',
  brand: 'bg-brand-soft text-brand-ink', muted: 'bg-surface-2 text-muted',
};

interface TimelineItem { key: string | number; icon: ReactNode; tone: DotTone; title: ReactNode; text?: ReactNode; meta: string; link?: string; side?: ReactNode; faded?: boolean }

/** A vertical timeline: a round icon per entry, joined by a thin line, a bold title and a small "when · who" line. */
function Timeline({ items }: { items: TimelineItem[] }) {
  return (
    <div className="flex flex-col">
      {items.map((x, i) => {
        const inner = (
          <>
            {i < items.length - 1 && <span aria-hidden className="absolute bottom-0 left-[13px] top-7 w-0.5 bg-line" />}
            <span className={cx('z-[1] grid size-7 shrink-0 place-items-center rounded-full', DOT[x.tone])}>{x.icon}</span>
            <div className="min-w-0 flex-1 pt-0.5">
              <div className={cx('font-bold text-ink', x.link && 'group-hover:text-brand-ink')}>{x.title}</div>
              {x.text && <div className="text-[13px] text-body">{x.text}</div>}
              <div className="text-[12.5px] text-muted">{x.meta}</div>
            </div>
            {x.side && <div className="shrink-0 self-center">{x.side}</div>}
          </>
        );
        const cls = cx('group relative flex gap-3.5 pb-[18px] last:pb-0', x.faded && 'opacity-65');
        return x.link
          ? <Link key={x.key} to={x.link} className={cx(cls, 'rounded-lg text-inherit no-underline')}>{inner}</Link>
          : <div key={x.key} className={cls}>{inner}</div>;
      })}
    </div>
  );
}

const SIGNIN_ICON: Record<string, { icon: ReactNode; tone: DotTone }> = {
  success: { icon: <LogIn size={15} />, tone: 'ok' },
  open: { icon: <MonitorSmartphone size={15} />, tone: 'brand' },
  failed: { icon: <KeyRound size={15} />, tone: 'danger' },
  signout: { icon: <LogOut size={15} />, tone: 'muted' },
};

/** The latest sign-ins, CRM opens, failures and sign-outs, in the same timeline. The full list is in Settings, Security. */
function RecentSignIns() {
  const { data } = useApi('/security/logins', ['security']);
  const rows = (data?.rows ?? []).slice(0, 15);
  return (
    <Card>
      <CardHeader icon={<Activity size={16} />} title="Recent sign-in activity" hint="Who opened the CRM, signed in or out, and failed attempts."
        action={<Link to="/settings?tab=Security" className="inline-flex items-center gap-1 text-[13px] font-medium text-brand-ink">Full log <ChevronRight size={14} /></Link>} />
      <div className="px-4 pb-4">
        {!data ? <Spinner /> : !rows.length ? <Empty title="Nothing recorded yet" art="files" /> : (
          <Timeline items={rows.map((r: any) => ({
            key: r.id,
            icon: SIGNIN_ICON[r.kind]?.icon ?? <Activity size={15} />,
            tone: SIGNIN_ICON[r.kind]?.tone ?? 'muted',
            title: `${r.name || (r.typed_email ? r.typed_email : 'Unknown')}: ${r.result}`,
            text: [r.where, r.device].filter(Boolean).join(' · '),
            meta: [ago(r.at), r.ip].filter(Boolean).join(' · '),
          }))} />
        )}
      </div>
    </Card>
  );
}

/** "5 minutes ago", for the alert cards. */
function ago(stored: string) {
  const ms = Date.now() - Date.parse(`${stored.replace(' ', 'T')}Z`);
  const m = Math.round(ms / 60000);
  if (m < 1) return 'just now';
  if (m < 60) return `${m} min ago`;
  const h = Math.round(m / 60);
  return h < 24 ? `${h} h ago` : `${Math.round(h / 24)} d ago`;
}

/**
 * Security alerts: every unusual-activity flag in one place, newest and most serious first.
 * Admins only. Each alert says who, what and when, links to the details, and can be marked reviewed.
 */
export default function SecurityAlerts() {
  const { user } = useAuth();
  const [status, setStatus] = useState<'open' | 'reviewed' | 'all'>('open');
  const { data, reload } = useApi(user?.role === 'admin' ? `/security/flags?status=${status}` : null, ['security']);
  const { busy, run } = useAction();
  if (user?.role !== 'admin') return <Page><Card className="p-4 text-sm text-muted">Only an admin can see security alerts.</Card></Page>;

  const review = async (id: number) => { if (await run(() => api.post(`/security/flags/${id}/review`, {}), 'Marked reviewed')) void reload(); };
  const reviewAll = async () => { if (await run(() => api.post('/security/flags/review-all', {}), 'All alerts marked reviewed')) void reload(); };
  const c = data?.counts;

  return (
    <Page>
      <PageHeader band icon={<ShieldAlert size={22} />} title="Security alerts"
        subtitle="Unusual activity across the CRM and the company phones. Each alert is also sent to every admin as a notification." />
      <div className="space-y-3">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[
            ['Open', c?.open, c?.open ? 'text-ink' : 'text-ok-ink'],
            ['High', c?.high, c?.high ? 'text-danger-ink' : 'text-muted'],
            ['Medium', c?.medium, c?.medium ? 'text-warn-ink' : 'text-muted'],
            ['Today', c?.today, 'text-ink'],
          ].map(([label, n, cls]) => (
            <Card key={label as string} className="p-4">
              <p className="text-[13px] text-muted">{label}</p>
              <p className={cx('num mt-1 text-2xl font-semibold', cls as string)}>{n ?? '—'}</p>
            </Card>
          ))}
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2">
          <Segmented label="Show alerts" value={status} onChange={(v) => setStatus(v as typeof status)}
            options={[{ value: 'open', label: 'Open' }, { value: 'reviewed', label: 'Reviewed' }, { value: 'all', label: 'All' }]} />
          {status !== 'reviewed' && !!c?.open && <Button busy={busy} onClick={reviewAll}>Mark all reviewed</Button>}
        </div>

        <div className="grid gap-3 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
          <Card>
            <CardHeader icon={<ShieldAlert size={16} />} title={status === 'open' ? 'Open alerts' : status === 'reviewed' ? 'Reviewed alerts' : 'All alerts'}
              hint="Most serious and newest first. Tap an alert to see the details." count={data?.rows.length} />
            <div className="px-4 pb-4">
              {!data ? <Spinner /> : !data.rows.length ? (
                <Empty title={status === 'open' ? 'No open alerts' : 'Nothing here yet'} art="files">
                  {status === 'open' ? 'All clear. New alerts appear here and as a notification.' : 'Reviewed alerts are kept here.'}
                </Empty>
              ) : (
                <Timeline items={data.rows.map((f: any) => {
                  const s = SEVERITY[f.severity] ?? SEVERITY.low;
                  return {
                    key: f.id,
                    icon: RULE_ICONS[f.rule] ?? <ShieldAlert size={15} />,
                    tone: f.reviewed_at ? 'muted' as const : s.dot,
                    link: f.link && f.link !== '/security' ? f.link : undefined,
                    faded: Boolean(f.reviewed_at),
                    title: <>{f.title}{f.count > 1 && <span className="ml-1.5 align-middle"><Badge tone="neutral">{f.count} times</Badge></span>}</>,
                    text: f.detail,
                    meta: [ago(f.last_at), f.user_name || 'Unknown person', s.label, f.reviewed_at && `reviewed by ${f.reviewed_by_name || 'an admin'}`].filter(Boolean).join(' · '),
                    side: !f.reviewed_at && <Button size="sm" variant="primary" busy={busy} onClick={(e) => { e.preventDefault(); void review(f.id); }}>Mark reviewed</Button>,
                  };
                })} />
              )}
            </div>
          </Card>
          <RecentSignIns />
        </div>

        <Rules />
      </div>
    </Page>
  );
}

const LIMIT_TEXT: Record<string, (r: any) => string> = {
  failed_logins: (r) => `${r.limit} wrong passwords within ${r.minutes} minutes`,
  odd_hours: (r) => `between ${r.start}:00 and ${r.end}:00 India time`,
  mass_view: (r) => `${r.limit} leads opened within ${r.minutes} minutes`,
  bulk_export: (r) => `${r.limit} exports or backups within ${r.minutes} minutes`,
  recordings: (r) => `${r.limit} recordings played or downloaded within ${r.minutes} minutes`,
  mass_change: (r) => `${r.limit} leads or calls changed or deleted within ${r.minutes} minutes`,
  new_device: () => 'a sign-in from a phone or browser not used before',
  phone_tamper: () => 'a company phone signed out or a sync permission removed',
  screen_capture: () => 'a screenshot or screen recording in the Android apps',
};

/** What counts as unusual. Each rule can be switched off, and its limits changed so normal work does not trigger it. */
function Rules() {
  const { data } = useApi('/security/rules');
  const [rules, setRules] = useState<any>(null);
  const [open, setOpen] = useState(false);
  const { busy, run } = useAction();
  useEffect(() => { if (data) setRules(data.rules); }, [data]);
  if (!data || !rules) return null;
  const set = (key: string, patch: Record<string, unknown>) => setRules({ ...rules, [key]: { ...rules[key], ...patch } });
  const num = (key: string, field: string, min: number, max: number) => (
    <Input type="number" min={min} max={max} className="w-20" aria-label={`${data.labels[key].title}: ${field}`} value={rules[key][field]}
      onChange={(e) => set(key, { [field]: Math.max(min, Math.min(max, Number(e.target.value) || min)) })} />
  );
  return (
    <Card className="max-w-4xl">
      <CardHeader icon={<ShieldCheck size={16} />} title="What counts as unusual" hint="Switch rules on or off and change their limits. Alerts never block anyone; they only flag."
        action={<Button size="sm" onClick={() => setOpen((o) => !o)}>{open ? 'Hide' : 'Change rules'}</Button>} />
      <ul className="divide-y divide-line px-4 pb-3">
        {Object.keys(data.labels).map((key) => (
          <li key={key} className="flex flex-wrap items-center justify-between gap-3 py-2.5">
            <div className="min-w-0">
              <p className="text-sm font-medium text-ink">{data.labels[key].title} <Badge tone={SEVERITY[data.labels[key].severity].tone}>{SEVERITY[data.labels[key].severity].label}</Badge></p>
              <p className="text-[13px] text-muted">Flags {LIMIT_TEXT[key]?.(rules[key])}.</p>
              {open && 'limit' in rules[key] && (
                <div className="mt-1.5 flex items-center gap-2 text-[13px] text-muted">Limit {num(key, 'limit', 1, 5000)} within {num(key, 'minutes', 1, 1440)} minutes</div>
              )}
              {open && key === 'odd_hours' && (
                <div className="mt-1.5 flex items-center gap-2 text-[13px] text-muted">From {num(key, 'start', 0, 23)}:00 to {num(key, 'end', 0, 23)}:00</div>
              )}
            </div>
            <Switch label={data.labels[key].title} checked={rules[key].on} onChange={(on) => set(key, { on })} disabled={!open} />
          </li>
        ))}
      </ul>
      {open && (
        <div className="flex gap-2 px-4 pb-4">
          <Button variant="primary" busy={busy} onClick={async () => { if (await run(() => api.put('/security/rules', rules), 'Rules saved')) setOpen(false); }}>Save rules</Button>
          <Button onClick={() => { setRules(data.rules); setOpen(false); }}>Cancel</Button>
          <Button onClick={() => setRules(data.defaults)}>Back to defaults</Button>
        </div>
      )}
    </Card>
  );
}
