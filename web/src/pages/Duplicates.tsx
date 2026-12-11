/**
 * Duplicates: leads that may be the same customer, grouped by the same rule as the "Possible duplicate" tag.
 * Everyone sees the groups among their own leads; people who can delete leads can merge them or mark "Not duplicates".
 */
import { AtSign, CopyPlus, EyeOff, Phone, Repeat, Type, UserRound, Users } from 'lucide-react';
import { useEffect } from 'react';
import { Link } from 'react-router-dom';
import { STAGES, SOURCES, isLeadRole } from '../../../shared/domain.ts';
import { FilterBar, FilterPill, SearchBox, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, Chip, Empty, ErrorNote, PageHeader, Skeleton, cx, useAction, useConfirm } from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { ago, prettyPhone } from '../lib/format.ts';

const KEYS = ['reason', 'project', 'owner', 'source', 'added', 'stage', 'q', 'sort', 'lead', 'page'] as const;

const REASONS = [
  { value: '', label: 'All', icon: <CopyPlus size={14} /> },
  { value: 'email', label: 'Same email', icon: <AtSign size={14} /> },
  { value: 'name', label: 'Same full name', icon: <UserRound size={14} /> },
  { value: 'similar', label: 'Similar name', icon: <Type size={14} /> },
  { value: 'phone', label: 'Same number history', icon: <Phone size={14} /> },
  { value: 'repeat', label: 'Enquired again', icon: <Repeat size={14} /> },
  { value: 'callers', label: 'Called by several people', icon: <Users size={14} /> },
];
const REASON_TONE: Record<string, 'violet' | 'info' | 'amber' | 'brand'> = { email: 'info', name: 'violet', similar: 'violet', phone: 'amber' };
const REASON_HINT: Record<string, string> = {
  email: 'These leads have the same email.',
  name: 'These leads have the same full name.',
  similar: 'These names are nearly the same (titles like Mr or Dr left out, Md and Mohammed treated as one).',
  phone: 'A number of one lead was merged before, or is the same number written another way.',
};

interface DupLead {
  id: number; name: string; phone: string; email: string; stage: string; source: string; created_at: string; last_activity_at: string;
  project_name: string | null; owner_name: string | null; enquiries: number; callers: number; people: string[];
  /** Leads in this group already marked "Not duplicates" with this one. */
  not_duplicate_of: number[];
}
interface DupGroup { key: string; kind: string; kinds: string[]; reason: string; reasons: string[]; callers: number; leads: DupLead[] }

export default function Duplicates() {
  const { f, set, clear, activeCount } = useFilters(KEYS);
  const query = new URLSearchParams(Object.entries(f).filter(([, v]) => v)).toString();
  const { data, error, reload } = useApi(`/leads-duplicates${query ? `?${query}` : ''}`, ['leads']);
  const { data: projects } = useApi('/projects');
  const { data: directory } = useApi('/directory');
  const { busy, run } = useAction();
  const confirm = useConfirm();
  // Any change of filter starts again from the first page.
  const setFilter = (k: (typeof KEYS)[number], v: string) => set({ [k]: v, page: '' });
  const page = Number(f.page) || 1;
  // A page past the end (after merging the last groups, or an old link) goes back to the last page that has groups.
  const lastPage = data ? Math.max(1, Math.ceil(data.total_groups / data.pageSize)) : 0;
  useEffect(() => {
    if (lastPage && page > lastPage) set({ page: lastPage > 1 ? String(lastPage) : '' });
  }, [lastPage, page]); // eslint-disable-line react-hooks/exhaustive-deps
  const shownPage = Math.min(page, lastPage || page);
  // Page and "this lead first" are not filters: they never hide a group.
  const filterCount = activeCount - (f.page ? 1 : 0) - (f.lead ? 1 : 0);

  const inTeam = (u: any) => !directory?.team_ids || directory.team_ids.includes(u.id);
  const owners = [{ value: 'none', label: 'Unassigned' }, ...(directory?.users ?? []).filter((u: any) => isLeadRole(u.role) && inTeam(u)).map((u: any) => ({ value: String(u.id), label: u.name }))];
  const sources = [...new Set([...(data?.sources ?? []), ...SOURCES])].map((s) => ({ value: s, label: s }));

  const merge = async (group: DupGroup, keep: DupLead) => {
    // Leads someone already marked "Not duplicates" with this one stay apart.
    const apart = group.leads.filter((l) => keep.not_duplicate_of.includes(l.id));
    const others = group.leads.filter((l) => l.id !== keep.id && !keep.not_duplicate_of.includes(l.id));
    if (!others.length) return;
    const ok = await confirm({
      title: `Keep ${keep.name} and merge ${others.length === 1 ? others[0].name : `${others.length} other leads`} into it?`,
      body: (
        <div className="space-y-2 text-sm">
          {apart.length > 0 && (
            <p className="font-medium text-ink">{apart.map((o) => o.name).join(', ')} {apart.length === 1 ? 'was' : 'were'} marked as a different customer before, so {apart.length === 1 ? 'it is' : 'they are'} not merged.</p>
          )}
          <p>Calls, notes, follow-ups, site visits, WhatsApp messages and labels from {others.map((o) => o.name).join(', ')} move to {keep.name}. The other {others.length === 1 ? 'number stays' : 'numbers stay'} on record, so a new enquiry from {others.length === 1 ? 'it' : 'them'} still reaches {keep.name}.</p>
          <p>WhatsApp consent stays with each number. This cannot be undone.</p>
        </div>
      ),
      confirmLabel: 'Merge',
      danger: true,
    });
    if (!ok) return;
    // The server merges two leads at a time, so a bigger group is merged one lead after another.
    const done = await run(async () => {
      for (const other of others) await api.post('/leads/merge', { keep_id: keep.id, merge_id: other.id });
      return true;
    }, 'Leads merged');
    if (done) void reload();
  };

  const dismiss = async (group: DupGroup) => {
    const ok = await confirm({
      title: 'Not the same customer?',
      body: <p className="text-sm">This group is hidden for everyone. It comes back only if another matching lead arrives.</p>,
      confirmLabel: 'Not duplicates',
    });
    if (ok && await run(() => api.post('/leads-duplicates/dismiss', { ids: group.leads.map((l) => l.id) }), 'Hidden. Marked as not duplicates')) void reload();
  };

  return (
    <Page>
      <PageHeader
        band
        icon={<CopyPlus size={22} />}
        tone="violet"
        title="Duplicates"
        back={{ to: '/leads', label: 'Leads' }}
        subtitle="Leads that may be the same customer. Check them before calling, and merge the ones that are."
      />

      {data && (
        <p className="mb-3 text-sm text-muted" aria-live="polite">
          <span className="num font-semibold text-ink">{data.total_groups}</span> {data.total_groups === 1 ? 'group' : 'groups'}
          {' · '}<span className="num font-semibold text-ink">{data.total_leads}</span> {data.total_leads === 1 ? 'lead' : 'leads'}
          {' · '}<span className="num font-semibold text-ink">{data.several_callers}</span> called by several people
        </p>
      )}

      <div className="scroll-thin -mx-1 mb-3 flex gap-2 overflow-x-auto px-1 pb-1" role="group" aria-label="Why they match">
        {REASONS.map((r) => <Chip key={r.value || 'all'} pressed={f.reason === r.value} onClick={() => setFilter('reason', r.value)} icon={r.icon}>{r.label}</Chip>)}
      </div>

      <FilterBar
        search={<SearchBox label="Search duplicates" placeholder="Name, email or last 4 digits" value={f.q} onChange={(v) => setFilter('q', v)} />}
        activeCount={activeCount - (f.reason ? 1 : 0) - (f.page ? 1 : 0) - (f.lead ? 1 : 0)}
        onClear={() => clear({ keep: ['reason'] })}
        shown={data?.total_groups} noun={data?.total_groups === 1 ? 'group' : 'groups'}
      >
        <FilterPill label="Project" value={f.project} options={(projects?.projects ?? []).map((p: any) => ({ value: String(p.id), label: p.name }))} onChange={(v) => setFilter('project', v)} />
        <FilterPill label="Owner" value={f.owner} options={owners} onChange={(v) => setFilter('owner', v)} />
        <FilterPill label="Source" value={f.source} options={sources} onChange={(v) => setFilter('source', v)} />
        <FilterPill label="Added" value={f.added} all="Any time" options={[{ value: '7', label: 'Last 7 days' }, { value: '30', label: 'Last 30 days' }]} onChange={(v) => setFilter('added', v)} />
        <FilterPill label="Stage" value={f.stage} options={STAGES.map((s) => ({ value: s, label: s }))} onChange={(v) => setFilter('stage', v)} />
        <FilterPill label="Sort" value={f.sort} all="Newest group" clearable={false}
          options={[{ value: 'biggest', label: 'Biggest group' }, { value: 'callers', label: 'Most callers' }]} onChange={(v) => setFilter('sort', v)} />
      </FilterBar>

      {error && <ErrorNote onRetry={reload}>{error}</ErrorNote>}
      {!data && !error && <Skeleton kind="card" rows={3} />}
      {data && !data.groups.length && !(data.total_groups > 0) && (
        <Empty title={filterCount ? 'No duplicates match these filters' : 'No duplicates found'}>
          {filterCount ? 'Try clearing a filter.' : 'Leads with the same email, name or number will show here.'}
        </Empty>
      )}

      <div className="space-y-3">
        {data?.groups.map((g: DupGroup) => (
          <Card key={g.key} className="p-3">
            <div className="mb-2 flex flex-wrap items-center gap-2">
              {(g.kinds ?? [g.kind]).map((k, i) => <Badge key={k} tone={REASON_TONE[k] ?? 'brand'}>{g.reasons?.[i] ?? g.reason}</Badge>)}
              <span className="text-[13px] text-muted">{g.leads.length} leads{g.callers ? ` · ${g.callers} ${g.callers === 1 ? 'person' : 'people'} worked them this week` : ''}</span>
              {data.can_merge && (
                <Button size="sm" className="ml-auto" busy={busy} onClick={() => dismiss(g)}><EyeOff size={14} />Not duplicates</Button>
              )}
            </div>
            {(g.kinds ?? [g.kind]).filter((k) => REASON_HINT[k]).map((k) => <p key={k} className="mb-2 text-[13px] text-muted">{REASON_HINT[k]}</p>)}
            <ul className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
              {g.leads.map((l) => (
                <li key={l.id} className={cx('flex flex-col gap-1 rounded-lg border border-line p-2.5 text-sm', Number(f.lead) === l.id && 'ring-2 ring-[var(--brand)]')}>
                  <Link to={`/leads/${l.id}`} className="font-medium text-brand-ink hover:underline">{l.name}</Link>
                  <span className="num text-[13px] text-body">{prettyPhone(l.phone)}</span>
                  {l.email && <span className="truncate text-[13px] text-body" title={l.email}>{l.email}</span>}
                  <span className="text-[13px] text-muted">{l.project_name ?? 'No project'} · {l.owner_name ?? 'Unassigned'}</span>
                  <span className="text-[13px] text-muted">{l.stage} · added {ago(l.created_at)}{l.last_activity_at ? ` · last worked ${ago(l.last_activity_at)}` : ''}</span>
                  {l.not_duplicate_of.length > 0 && (
                    <span className="text-[13px] text-muted">
                      Marked not duplicates with {g.leads.filter((o) => l.not_duplicate_of.includes(o.id)).map((o) => o.name).join(', ')}
                    </span>
                  )}
                  <span className="flex flex-wrap gap-1">
                    {l.enquiries > 1 && <Badge tone="amber">Enquired {l.enquiries}×</Badge>}
                    {l.callers > 0 && (
                      <span title={l.people.join(', ')}><Badge tone={l.callers >= 2 ? 'red' : 'neutral'}>{l.callers >= 2 ? `Called by ${l.callers} people` : `${l.people[0]} worked it`}</Badge></span>
                    )}
                  </span>
                  {data.can_merge && l.not_duplicate_of.length < g.leads.length - 1 && (
                    <Button size="sm" className="mt-1 self-start" busy={busy} onClick={() => merge(g, l)}>Keep this one</Button>
                  )}
                </li>
              ))}
            </ul>
          </Card>
        ))}
      </div>

      {data && data.total_groups > data.pageSize && (
        <div className="mt-3 flex items-center justify-between gap-2 text-sm text-muted">
          <span>Page {shownPage} of {lastPage}</span>
          <span className="flex gap-2">
            <Button size="sm" disabled={shownPage <= 1} onClick={() => set({ page: shownPage > 2 ? String(shownPage - 1) : '' })}>Previous</Button>
            <Button size="sm" disabled={shownPage >= lastPage} onClick={() => set({ page: String(shownPage + 1) })}>Next</Button>
          </span>
        </div>
      )}
    </Page>
  );
}
