import { CalendarClock, Flame, ListChecks, PhoneCall, Sparkles, Zap } from 'lucide-react';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, Empty, ErrorNote, PageHeader, Spinner, Tabs, TempBadge, cx } from '../components/ui.tsx';
import { useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { dateTime } from '../lib/format.ts';

/** "5 minutes ago" for a stored UTC time. */
function ago(stored?: string | null) {
  if (!stored) return '';
  const m = Math.round((Date.now() - Date.parse(`${stored.replace(' ', 'T')}Z`)) / 60000);
  if (m < 1) return 'just now';
  if (m < 60) return `${m} min ago`;
  const h = Math.round(m / 60);
  return h < 24 ? `${h} h ago` : `${Math.round(h / 24)} d ago`;
}

/**
 * My work queue: the person's own leads sorted into tabs (fresh, follow-ups, hot, campaign...), today's numbers,
 * and one button that opens the most important lead next. Fresh enquiries always come first.
 */
export default function WorkQueue() {
  const [tab, setTab] = useState('fresh');
  const { data, error, reload } = useApi(`/queue?tab=${tab}`, ['leads', 'visits']);
  const { on } = useAuth();
  const navigate = useNavigate();
  const t = data?.today;
  const rows = data?.tab === tab ? data.rows : null; // never show the last tab's leads under a new tab

  return (
    <Page>
      <PageHeader band icon={<ListChecks size={22} />} title="My work queue"
        subtitle="Your leads in order of what matters. Fresh enquiries always come first, even while you call a campaign list."
        actions={on('dialer') && <Button variant="primary" className="h-11" onClick={() => navigate('/dial?start=1')}><Zap size={16} />Next best lead</Button>} />
      <div className="space-y-3">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[
            { label: 'Calls today', value: t ? (t.target ? `${t.calls} / ${t.target}` : t.calls) : '—', icon: <PhoneCall size={16} />, warn: false },
            { label: 'Fresh leads waiting', value: t?.fresh ?? '—', icon: <Sparkles size={16} />, warn: Boolean(t?.fresh) },
            { label: 'Follow-ups due', value: t?.followups_due ?? '—', icon: <CalendarClock size={16} />, warn: Boolean(t?.overdue) },
            { label: 'Hot leads', value: t?.hot ?? '—', icon: <Flame size={16} />, warn: false },
          ].map((s) => (
            <Card key={s.label} className="p-4">
              <p className="flex items-center gap-1.5 text-[13px] text-muted">{s.icon}{s.label}</p>
              <p className={cx('num mt-1 text-2xl font-semibold', s.warn ? 'text-danger-ink' : 'text-ink')}>{s.value}</p>
              {s.label === 'Follow-ups due' && Boolean(t?.overdue) && <p className="text-[12px] text-danger-ink">{t.overdue} overdue</p>}
            </Card>
          ))}
        </div>

        <Tabs label="Work queue tab" value={tab} onChange={setTab}
          tabs={(data?.tabs ?? []).map((x: any) => ({ value: x.key, label: x.label, count: x.count, alert: x.key === 'fresh' && x.count > 0 }))} />

        <Card>
          {error && !rows ? <div className="p-4"><ErrorNote onRetry={reload}>Your work queue could not be loaded. {error}</ErrorNote></div>
          : !rows ? <div className="p-6"><Spinner /></div> : !rows.length ? (
            <div className="p-6"><Empty title="Nothing here" art="files">{tab === 'fresh' ? 'No fresh enquiries are waiting for you.' : 'This tab is clear.'}</Empty></div>
          ) : (
            <ul className="divide-y divide-line">{rows.map((l: any) => (
              <li key={l.id}>
                <Link to={`/leads/${l.id}`} className="flex items-center justify-between gap-3 px-4 py-3 hover:bg-surface-2">
                  <div className="min-w-0">
                    <p className="truncate font-semibold text-ink">{l.name}</p>
                    <p className="truncate text-[13px] text-muted">
                      {[l.source, l.project_name, l.stage].filter(Boolean).join(' · ')}
                      {l.next_task_at && <> · follow-up {dateTime(l.next_task_at)}</>}
                    </p>
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    {tab === 'fresh' && <Badge tone="red">{ago(l.created_at)}</Badge>}
                    <TempBadge value={l.temperature} score={l.score} />
                  </div>
                </Link>
              </li>
            ))}</ul>
          )}
        </Card>
      </div>
    </Page>
  );
}
