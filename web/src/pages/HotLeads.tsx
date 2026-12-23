import { Flame, History, TriangleAlert, UserRound } from 'lucide-react';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { isLeadRole, isManager } from '../../../shared/domain.ts';
import { FigureStrip } from '../components/FigureStrip.tsx';
import { Page } from '../components/Layout.tsx';
import { Card, Empty, ErrorNote, PageHeader, Select, Skeleton, cx } from '../components/ui.tsx';
import { useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { ago, dateTime, isOverdue } from '../lib/format.ts';

/** Columns that need someone to act now are marked, so they stand out. */
const URGENT = new Set(['Not called', 'At risk']);
const CLOSED = new Set(['Converted', 'Lost']);

/** One hot lead. The reason it is in its column is the first thing to read after the name. */
function HotCard({ l, urgent, closed }: { l: any; urgent: boolean; closed: boolean }) {
  const late = !closed && isOverdue(l.next_due);
  return (
    <Link to={`/leads/${l.id}`} className="tile group block rounded-xl bg-surface p-3.5 shadow-[var(--shadow-card)]">
      <span className="flex items-start justify-between gap-2">
        <span className="min-w-0 truncate font-semibold text-ink">{l.name}</span>
        <span role="img" aria-label={`Heat ${l.score}`} className={cx('num flex shrink-0 items-center gap-1 text-lg leading-none font-bold', closed ? 'text-muted' : 'text-danger')}>
          <Flame size={15} aria-hidden="true" className={closed ? '' : 'flame-flicker'} /><span aria-hidden="true">{l.score}</span>
        </span>
      </span>
      <span className={cx('mt-1 block text-[13px]', urgent ? 'font-semibold text-danger-ink' : 'text-body')}>{l.why}</span>
      <span className="mt-2 block truncate text-xs text-muted">{[l.owner_name ?? 'No owner', l.project_name].filter(Boolean).join(' · ')}</span>
      <span className={cx('num block truncate text-xs', late ? 'font-medium text-danger-ink' : 'text-muted')}>
        {l.next_due ? `Follow-up ${late ? 'was due ' : ''}${dateTime(l.next_due)}` : l.last_activity_at ? `Last activity ${ago(l.last_activity_at)}` : `Came in ${ago(l.created_at)}`}
      </span>
      {l.set_by_person && <span className="mt-0.5 flex items-center gap-1 text-xs text-muted"><UserRound size={12} aria-hidden="true" />Set hot by a person</span>}
      {l.kept_from_earlier && <span className="mt-0.5 flex items-center gap-1 text-xs text-muted"><History size={12} aria-hidden="true" />Kept from the earlier scoring</span>}
    </Link>
  );
}

/**
 * Hot lead board: every hot lead you can see, in one column each (new, not called, awaiting follow-up, visits,
 * negotiation, at risk), plus hot leads booked or lost in the last 30 days. Each card says why it is in its column.
 * On a phone the columns stack, and the ones that need someone now come first.
 */
export default function HotLeads() {
  const { user } = useAuth();
  const [owner, setOwner] = useState('');
  const [project, setProject] = useState('');
  const { data, error, reload } = useApi(`/hot-board?owner=${owner}&project=${project}`, ['leads', 'visits']);
  const { data: people } = useApi(isManager(user!.role) ? '/directory' : null);
  const { data: projects } = useApi('/projects');
  const callers = (people?.users ?? []).filter((u: any) => isLeadRole(u.role) && (!people?.team_ids || people.team_ids.includes(u.id)));
  const columns: any[] = data?.columns ?? [];
  const count = (test: (key: string) => boolean) => columns.filter((c) => test(c.key)).reduce((n, c) => n + c.leads.length, 0);
  const empty = columns.filter((c) => !c.leads.length).map((c) => c.key);

  return (
    <Page className="max-w-none">
      <PageHeader band icon={<Flame size={22} />} title="Hot leads" subtitle="Every hot lead, by what it needs next" />
      {data && (
        <FigureStrip label="Hot leads in short" className="mb-3" figures={[
          { key: 'now', label: 'Act now', value: count((k) => URGENT.has(k)), tone: 'danger', icon: <TriangleAlert size={14} />, hint: 'Not called or at risk' },
          { key: 'moving', label: 'Moving', value: count((k) => !URGENT.has(k) && !CLOSED.has(k)), hint: 'New, follow-up, visit or negotiation' },
          { key: 'won', label: 'Converted', value: count((k) => k === 'Converted'), tone: 'ok', hint: 'In the last 30 days' },
          { key: 'lost', label: 'Lost', value: count((k) => k === 'Lost'), hint: 'In the last 30 days' },
        ]} />
      )}
      <div className="mb-4 flex flex-wrap items-center gap-2">
        {isManager(user!.role) && (
          <Select aria-label="Owner" value={owner} onChange={(e) => setOwner(e.target.value)} className="w-auto max-w-[calc(50%-0.25rem)] max-sm:h-11">
            <option value="">Everyone</option>
            {callers.map((u: any) => <option key={u.id} value={u.id}>{u.name}</option>)}
          </Select>
        )}
        <Select aria-label="Project" value={project} onChange={(e) => setProject(e.target.value)} className="w-auto max-w-[calc(50%-0.25rem)] max-sm:h-11">
          <option value="">All projects</option>
          {projects?.projects.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
        </Select>
        {data && <span className="num text-[13px] text-muted" aria-live="polite">{data.total} lead{data.total === 1 ? '' : 's'}{data.capped ? ' (the 600 highest scores)' : ''}</span>}
      </div>
      {error && <ErrorNote onRetry={reload}>{error}</ErrorNote>}
      {!data ? !error && <Skeleton kind="tiles" rows={4} /> : !data.total ? (
        <Card><Empty title="No hot leads right now" art="chart">Leads turn hot as they share a budget, take calls, reply and book visits. You can also set a lead hot yourself from its page.</Empty></Card>
      ) : (
        <>
          <div className="scroll-thin flex gap-3 max-sm:flex-col sm:-mx-1 sm:overflow-x-auto sm:px-1 sm:pb-3">
            {columns.map((c) => {
              const urgent = URGENT.has(c.key) && c.leads.length > 0;
              return (
                <section key={c.key} aria-label={c.key}
                  className={cx('flex flex-col rounded-2xl', c.leads.length ? 'bg-surface-2/70 sm:w-64 sm:shrink-0' : 'bg-surface-2/35 max-sm:hidden sm:w-32 sm:shrink-0', urgent && 'max-sm:-order-1')}>
                  <h2 className="flex items-center gap-2 px-3.5 pt-3 pb-2.5 text-sm font-semibold text-ink">
                    {urgent && <TriangleAlert size={15} className="shrink-0 text-danger" aria-hidden="true" />}
                    <span className={cx('min-w-0 flex-1', !c.leads.length && 'font-medium text-muted')}>{c.key}</span>
                    <span className={cx('num text-lg leading-none font-bold', urgent ? 'text-danger' : c.leads.length ? 'text-ink' : 'text-muted')}>{c.leads.length}</span>
                  </h2>
                  {!c.leads.length ? <p className="px-3.5 pb-3 text-xs text-muted">None</p> : (
                    <ul className="scroll-thin space-y-2 px-2 pb-2 sm:max-h-[62vh] sm:overflow-y-auto">
                      {c.leads.map((l: any) => <li key={l.id}><HotCard l={l} urgent={URGENT.has(c.key)} closed={CLOSED.has(c.key)} /></li>)}
                    </ul>
                  )}
                </section>
              );
            })}
          </div>
          {!!empty.length && <p className="mt-3 text-[13px] text-muted sm:hidden">Nobody in: {empty.join(', ')}.</p>}
        </>
      )}
    </Page>
  );
}
