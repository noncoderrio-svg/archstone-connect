import { Flame } from 'lucide-react';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { isLeadRole, isManager } from '../../../shared/domain.ts';
import { Page } from '../components/Layout.tsx';
import { Badge, Card, Empty, ErrorNote, PageHeader, Select, Spinner, cx } from '../components/ui.tsx';
import { useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { ago, dateTime } from '../lib/format.ts';

/** Columns that need someone to act now are marked, so they stand out. */
const URGENT = new Set(['Not called', 'At risk']);
const TONE: Record<string, string> = {
  New: 'border-t-brand', 'Not called': 'border-t-danger-solid', 'Awaiting follow-up': 'border-t-info-solid', Visits: 'border-t-violet-500',
  Negotiation: 'border-t-gold-solid', 'At risk': 'border-t-danger-solid', Converted: 'border-t-ok-solid', Lost: 'border-t-line',
};

/**
 * Hot lead board: every hot lead you can see, in one column each (new, not called, awaiting follow-up, visits,
 * negotiation, at risk), plus hot leads booked or lost in the last 30 days. Each card says why it is in its column.
 */
export default function HotLeads() {
  const { user } = useAuth();
  const [owner, setOwner] = useState('');
  const [project, setProject] = useState('');
  const { data, error } = useApi(`/hot-board?owner=${owner}&project=${project}`, ['leads', 'visits']);
  const { data: people } = useApi(isManager(user!.role) ? '/directory' : null);
  const { data: projects } = useApi('/projects');
  const callers = (people?.users ?? []).filter((u: any) => isLeadRole(u.role) && (!people?.team_ids || people.team_ids.includes(u.id)));

  return (
    <Page className="max-w-none">
      <PageHeader band icon={<Flame size={22} />} title="Hot leads"
        subtitle="Every hot lead, by what it needs next. Not called and At risk need someone now." />
      <div className="mb-3 flex flex-wrap gap-2">
        {isManager(user!.role) && (
          <Select aria-label="Owner" value={owner} onChange={(e) => setOwner(e.target.value)} className="w-auto">
            <option value="">Everyone</option>
            {callers.map((u: any) => <option key={u.id} value={u.id}>{u.name}</option>)}
          </Select>
        )}
        <Select aria-label="Project" value={project} onChange={(e) => setProject(e.target.value)} className="w-auto">
          <option value="">All projects</option>
          {projects?.projects.map((p: any) => <option key={p.id} value={p.id}>{p.name}</option>)}
        </Select>
        {data && <span className="self-center text-[13px] text-muted">{data.total} lead{data.total === 1 ? '' : 's'}{data.capped ? ' (the 600 highest scores)' : ''}</span>}
      </div>
      {error && <ErrorNote>{error}</ErrorNote>}
      {!data ? <Spinner /> : !data.total ? (
        <Card><Empty title="No hot leads right now" art="chart">Leads turn hot as they share a budget, take calls, reply and book visits. You can also set a lead hot yourself from its page.</Empty></Card>
      ) : (
        <div className="scroll-thin -mx-1 flex gap-3 overflow-x-auto px-1 pb-3">
          {data.columns.map((c: any) => (
            <section key={c.key} aria-label={c.key} className={cx('flex w-72 shrink-0 flex-col rounded-2xl border border-line border-t-4 bg-surface-2/60', TONE[c.key])}>
              <h2 className="flex items-center justify-between px-3 py-2 text-sm font-semibold text-ink">
                {c.key}
                <Badge tone={URGENT.has(c.key) && c.leads.length ? 'red' : 'neutral'}>{c.leads.length}</Badge>
              </h2>
              <ul className="scroll-thin max-h-[65vh] space-y-2 overflow-y-auto px-2 pb-2">
                {!c.leads.length && <li className="px-1 py-3 text-center text-xs text-muted">None</li>}
                {c.leads.map((l: any) => (
                  <li key={l.id}>
                    <Link to={`/leads/${l.id}`} className="block rounded-xl border border-line bg-surface p-3 shadow-sm hover:border-brand/50">
                      <div className="flex items-start justify-between gap-2">
                        <p className="min-w-0 truncate font-semibold text-ink">{l.name}</p>
                        <span className="num shrink-0 text-sm font-semibold text-brand-ink">{l.score}</span>
                      </div>
                      <p className={cx('mt-0.5 text-[13px]', URGENT.has(c.key) ? 'font-medium text-danger-ink' : 'text-muted')}>{l.why}</p>
                      <p className="mt-1 truncate text-xs text-muted">
                        {[l.owner_name ?? 'No owner', l.project_name].filter(Boolean).join(' · ')}
                      </p>
                      <p className="truncate text-xs text-muted">
                        {l.next_due ? `Follow-up ${dateTime(l.next_due)}` : l.last_activity_at ? `Last activity ${ago(l.last_activity_at)}` : `Came in ${ago(l.created_at)}`}
                      </p>
                      {l.set_by_person && <p className="mt-1"><Badge tone="amber">Set hot by a person</Badge></p>}{l.kept_from_earlier && <p className="mt-1"><Badge tone="neutral">Kept from the earlier scoring</Badge></p>}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
          ))}
        </div>
      )}
    </Page>
  );
}
