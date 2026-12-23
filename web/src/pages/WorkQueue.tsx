import { ArrowRight, CalendarClock, Flame, ListChecks, Sparkles, Zap } from 'lucide-react';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { FigureStrip } from '../components/FigureStrip.tsx';
import { Page } from '../components/Layout.tsx';
import { Button, Card, CountUp, Empty, ErrorNote, PageHeader, Progress, Skeleton, Tabs, TempBadge, cx } from '../components/ui.tsx';
import { useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { ago, dateTime, isOverdue } from '../lib/format.ts';

/** What the next lead will be, in the same order the dialer offers them: fresh, then follow-ups, then hot, then the rest. */
function nextUp(t: any): { title: string; why: string } {
  if (t.fresh) return { title: `${t.fresh} fresh ${t.fresh === 1 ? 'enquiry is' : 'enquiries are'} waiting`, why: 'Nobody has called them yet. The one waiting longest comes first.' };
  if (t.overdue) return { title: `${t.overdue} ${t.overdue === 1 ? 'follow-up is' : 'follow-ups are'} late`, why: 'Clear the late ones before anything else.' };
  if (t.hot) return { title: `${t.hot} hot ${t.hot === 1 ? 'lead' : 'leads'} to work`, why: 'No fresh enquiries and nothing late. Hot leads come next.' };
  return { title: 'Nothing urgent right now', why: 'Carry on with the rest of your leads.' };
}

/**
 * My work queue: one button that opens the most important lead next, today's numbers, and the person's own leads
 * sorted into tabs (fresh, follow-ups, hot, campaign...). Fresh enquiries always come first.
 */
export default function WorkQueue() {
  const [tab, setTab] = useState('fresh');
  const { data, error, reload } = useApi(`/queue?tab=${tab}`, ['leads', 'visits']);
  const { on } = useAuth();
  const navigate = useNavigate();
  const t = data?.today;
  const rows = data?.tab === tab ? data.rows : null; // never show the last tab's leads under a new tab
  const up = t && nextUp(t);

  return (
    <Page>
      <PageHeader band icon={<ListChecks size={22} />} title="My work queue" subtitle="Your leads in order of what matters" />
      <div className="space-y-3">
        {!t && !error && !on('dialer') && <Skeleton kind="card" />}
        {/* Calling does not need today's numbers, so the button is here while they load and if they fail. */}
        {!t && on('dialer') && (
          <Card className="p-5 sm:p-6">
            <p className="text-[13px] font-semibold text-brand-ink">Do this next</p>
            <h2 className="mt-1 text-[26px] leading-tight font-bold tracking-[-0.02em] text-balance max-sm:text-[22px]">Call your next best lead</h2>
            <p className="mt-1 text-muted" role="status">{error ? 'Today\'s numbers did not load, but you can still call.' : 'Getting today\'s numbers.'}</p>
            <Button variant="primary" className="mt-4 h-12! px-7! text-base! max-sm:w-full" onClick={() => navigate('/dial?start=1')}><Zap size={18} />Next best lead</Button>
          </Card>
        )}
        {t && (
          <Card className="grid gap-x-8 gap-y-5 p-5 sm:p-6 md:grid-cols-[minmax(0,1fr)_17rem] md:items-center">
            <div>
              <p className="text-[13px] font-semibold text-brand-ink">Do this next</p>
              <h2 className="mt-1 text-[26px] leading-tight font-bold tracking-[-0.02em] text-balance max-sm:text-[22px]">{up!.title}</h2>
              <p className="mt-1 text-muted">{up!.why}</p>
              {on('dialer') && <Button variant="primary" className="mt-4 h-12! px-7! text-base! max-sm:w-full" onClick={() => navigate('/dial?start=1')}><Zap size={18} />Next best lead</Button>}
            </div>
            <div className="rounded-2xl bg-surface-2 px-5 py-4 max-sm:flex max-sm:flex-wrap max-sm:items-center max-sm:gap-x-3 max-sm:px-4 max-sm:py-3">
              <p className="num flex items-baseline gap-1.5 leading-none"><span className="text-[40px] font-bold max-sm:text-[28px] tracking-[-0.03em] text-ink"><CountUp value={t.calls} duration={320} /></span>{Boolean(t.target) && <span className="text-lg font-semibold text-muted">/ {t.target}</span>}</p>
              <p className="mt-1.5 text-[13px] text-muted max-sm:mt-0">Calls today{t.target ? (t.calls >= t.target ? '. Target reached.' : `. ${t.target - t.calls} to go.`) : ''}</p>
              {Boolean(t.target) && <div className="mt-3 max-sm:mt-2 max-sm:w-full"><Progress value={Math.min(t.calls, t.target)} max={t.target} tone={t.calls >= t.target ? 'ok' : 'brand'} size="sm" label="Calls made against today's target" /></div>}
            </div>
          </Card>
        )}
        {t && (
          <FigureStrip label="What is waiting" figures={[
            { key: 'fresh', label: 'Fresh leads', value: t.fresh, tone: 'danger', icon: <Sparkles size={14} />, active: tab === 'fresh', onClick: () => setTab('fresh') },
            { key: 'followups', label: t.overdue ? `Follow-ups due, ${t.overdue} late` : 'Follow-ups due', value: t.followups_due, tone: t.overdue ? 'danger' : undefined, icon: <CalendarClock size={14} />, active: tab === 'followups', onClick: () => setTab('followups') },
            { key: 'hot', label: 'Hot leads', value: t.hot, icon: <Flame size={14} />, active: tab === 'hot', onClick: () => setTab('hot') },
          ]} />
        )}

        <Tabs label="Work queue tab" value={tab} onChange={setTab}
          tabs={(data?.tabs ?? []).map((x: any) => ({ value: x.key, label: x.label, count: x.count, alert: x.key === 'fresh' && x.count > 0 }))} />

        {error && !rows ? <ErrorNote onRetry={reload}>Your work queue could not be loaded. {error}</ErrorNote>
        : !rows ? <Skeleton kind="list" rows={5} /> : (
          <Card>
            {!rows.length ? <Empty title="Nothing here" art={tab === 'fresh' ? 'done' : 'files'}>{tab === 'fresh' ? 'No fresh enquiries are waiting for you.' : 'This tab is clear.'}</Empty> : (
              <ul className="divide-y divide-line/70">{rows.map((l: any, i: number) => (
                <li key={l.id}>
                  <Link to={`/leads/${l.id}`} className="tile-row group flex min-h-14 items-center gap-3 px-4 py-2.5 hover:bg-surface-2">
                    <span className={cx('num w-6 shrink-0 text-center text-sm font-bold', i === 0 ? 'text-brand-ink' : 'text-muted')} aria-hidden="true">{i + 1}</span>
                    <span className="min-w-0 flex-1">
                      <span className="flex min-w-0 items-center gap-2"><span className="truncate font-semibold text-ink">{l.name}</span><TempBadge value={l.temperature} score={l.score} /></span>
                      <span className="block truncate text-[13px] text-muted">{[l.source, l.project_name, l.stage].filter(Boolean).join(' · ')}</span>
                    </span>
                    <span className="shrink-0 text-right leading-tight">
                      {tab === 'fresh'
                        ? <><span className="num block text-sm font-semibold text-danger">{ago(l.created_at)}</span><span className="text-xs text-muted">came in</span></>
                        : l.next_task_at && <><span className={cx('num block text-sm font-semibold', isOverdue(l.next_task_at) ? 'text-danger' : 'text-ink')}>{dateTime(l.next_task_at)}</span><span className="text-xs text-muted">{isOverdue(l.next_task_at) ? 'follow-up late' : 'follow-up'}</span></>}
                    </span>
                    <ArrowRight size={16} className="tile-go shrink-0 text-muted max-sm:hidden" aria-hidden="true" />
                  </Link>
                </li>
              ))}</ul>
            )}
          </Card>
        )}
      </div>
    </Page>
  );
}
