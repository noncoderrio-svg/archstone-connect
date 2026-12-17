import { AlarmClock, Columns3, CopyCheck, CopyPlus, Download, Flame, Hourglass, ListOrdered, MessageCircle, Plus, Repeat, Rows3, Shuffle, Sparkles, Upload, UserCheck, UserX, Users } from 'lucide-react';
import { useEffect, useMemo, useRef, useState, type DragEvent, type FormEvent, type ReactNode } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { CountTabs, DatePill, FilterBar, FilterPill, MultiPill, RangePill, SearchBox, dateBounds, toOptions, useFilters } from '../components/Filters.tsx';
import { BOARD_STAGES, DISPOSITIONS, SOURCES, STAGES, isLeadRole } from '../../../shared/domain.ts';
import { Page } from '../components/Layout.tsx';
import { assignLeads } from '../lib/assign.ts';
import {
  ActionBar, Avatar, Badge, Button, Card, Chip, Empty, ErrorNote, Menu, Modal, PageHeader, Segmented, Select, SelectField, Skeleton, Spinner, TempBadge, TextField, TextareaField, cx, useAction, useCardLink, usePromptText,
} from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { LabelChip, useLabels } from '../components/Labels.tsx';
import { FlagChips, LiveDot, type LivePerson } from '../components/LeadFlags.tsx';
import { useAuth } from '../lib/auth.tsx';
import { ago, dueLabel, lakhs, parseCsv, prettyPhone } from '../lib/format.ts';

export function AddLeadModal({ onClose }: { onClose: () => void }) {
  const nav = useNavigate();
  const { data: p } = useApi('/projects');
  const { busy, run } = useAction();
  const [f, setF] = useState({ name: '', phone: '', email: '', source: 'Manual', project_id: '', configuration: '', budget_lakhs: '', timeline: '', notes: '', wa_opt_in: false });
  const set = (k: string, v: unknown) => setF((s) => ({ ...s, [k]: v }));
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const r = await run(() => api.post('/leads', {
      ...f,
      project_id: f.project_id ? Number(f.project_id) : null,
      budget_lakhs: f.budget_lakhs ? Number(f.budget_lakhs) : null,
    }));
    if (r) nav(`/leads/${r.id}`);
  };
  return (
    <Modal title="Add lead" onClose={onClose}>
      <form onSubmit={submit} className="space-y-3">
        <TextField label="Full name" required value={f.name} onChange={(e) => set('name', e.target.value)} />
        <TextField label="Phone" type="tel" required placeholder="98XXXXXXXX" value={f.phone} onChange={(e) => set('phone', e.target.value)} />
        <div className="grid grid-cols-2 gap-3">
          <SelectField label="Source" value={f.source} onChange={(e) => set('source', e.target.value)}>
            {SOURCES.map((s) => <option key={s}>{s}</option>)}
          </SelectField>
          <SelectField label="Project" value={f.project_id} onChange={(e) => set('project_id', e.target.value)}>
            <option value="">Not decided</option>
            {p?.projects.map((x: any) => <option key={x.id} value={x.id}>{x.name}</option>)}
          </SelectField>
          <TextField label="Configuration" placeholder="e.g. 2 BHK" value={f.configuration} onChange={(e) => set('configuration', e.target.value)} />
          <TextField label="Budget (₹ Lakhs)" type="number" min="1" value={f.budget_lakhs} onChange={(e) => set('budget_lakhs', e.target.value)} />
        </div>
        <SelectField label="Buying timeline" value={f.timeline} onChange={(e) => set('timeline', e.target.value)}>
          <option value="">Unknown</option>
          {['Immediately', 'Within 3 months', 'Within 6 months', 'Exploring'].map((t) => <option key={t}>{t}</option>)}
        </SelectField>
        <TextareaField label="Notes" value={f.notes} onChange={(e) => set('notes', e.target.value)} />
        <label className="flex items-start gap-2 text-sm">
          <input type="checkbox" className="mt-1 accent-[var(--brand)]" checked={f.wa_opt_in} onChange={(e) => set('wa_opt_in', e.target.checked)} />
          <span>Customer agreed to receive WhatsApp updates</span>
        </label>
        <div className="flex justify-end gap-2 pt-1">
          <Button onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="primary" busy={busy}>Add lead</Button>
        </div>
      </form>
    </Modal>
  );
}

function ImportModal({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const [rows, setRows] = useState<Record<string, string>[]>([]);
  const [consent, setConsent] = useState('');
  const [fileError, setFileError] = useState('');
  const [result, setResult] = useState<any>(null);
  const { busy, run } = useAction();

  const read = async (file?: File) => {
    if (!file) return;
    setFileError('');
    let parsed: Record<string, string>[];
    try {
      parsed = /\.xlsx$/i.test(file.name) ? (await api.upload('/leads/parse-xlsx', file)).rows : parseCsv(await file.text());
    } catch (e) {
      return setFileError((e as Error).message);
    }
    if (!parsed.length || !('name' in parsed[0]) || !('phone' in parsed[0])) {
      setRows([]);
      return setFileError('The file needs "name" and "phone" columns.');
    }
    setRows(parsed);
  };
  const submit = async () => {
    const r = await run(() => api.post('/leads/import', { rows, consent_source: consent || undefined }));
    if (r) { setResult(r); onDone(); }
  };
  return (
    <Modal title="Import leads" onClose={onClose}>
      {result ? (
        <div className="space-y-2">
          <p className="text-ink"><b>{result.created}</b> added, <b>{result.duplicates}</b> already existed, <b>{result.failed.length}</b> failed.</p>
          {result.failed.slice(0, 5).map((f: any) => <p key={f.row} className="text-sm text-muted">Row {f.row}: {f.reason}</p>)}
          <div className="flex justify-end"><Button variant="primary" onClick={onClose}>Done</Button></div>
        </div>
      ) : (
        <div className="space-y-3">
          <p className="text-sm text-muted">
            Upload an Excel or CSV file with these columns: name, phone, email, project, configuration, budget_lakhs, notes. Up to 10,000 rows.{' '}
            <a className="font-medium text-brand-ink underline" download="archstone-leads-template.csv" href={`data:text/csv;charset=utf-8,${encodeURIComponent('name,phone,email,project,configuration,budget_lakhs,notes\n')}`}>Download template</a>
          </p>
          {fileError && <ErrorNote>{fileError}</ErrorNote>}
          <input type="file" accept=".csv,.xlsx" aria-label="Excel or CSV file" className="block w-full text-sm" onChange={(e) => read(e.target.files?.[0])} />
          {!!rows.length && <p className="text-sm text-ink">{rows.length} rows ready.</p>}
          <TextField label="WhatsApp consent source (optional)" hint="Fill this in only if these people agreed to WhatsApp messages. Leave blank otherwise." placeholder="e.g. Expo sign-up form, Jan 2026" value={consent} onChange={(e) => setConsent(e.target.value)} />
          <div className="flex justify-end gap-2">
            <Button onClick={onClose}>Cancel</Button>
            <Button variant="primary" busy={busy} disabled={!rows.length} onClick={submit}>Import {rows.length || ''} leads</Button>
          </div>
        </div>
      )}
    </Modal>
  );
}

/** A table row that opens its lead when tapped anywhere. It keeps table semantics, so only the click and middle-click parts of the card link are used (the name link stays the keyboard and screen reader way in). */
function LeadRow({ lead, children }: { lead: any; children: ReactNode }) {
  const link = useCardLink({ to: `/leads/${lead.id}`, label: `Open lead ${lead.name}` });
  return <tr onClick={link.onClick} onMouseDown={link.onMouseDown} onAuxClick={link.onAuxClick} className="cursor-pointer hover:bg-surface-2">{children}</tr>;
}

/** One possible duplicate. Tap the row to open the lead; the button keeps its own job. */
function Board({ leads, onMoved }: { leads: any[]; onMoved: () => void }) {
  const { run } = useAction();
  const [over, setOver] = useState('');
  const drop = async (e: DragEvent, stage: string) => {
    e.preventDefault();
    setOver('');
    const id = e.dataTransfer.getData('text/plain');
    if (id) {
      await run(() => api.post(`/leads/${id}/stage`, { stage }));
      onMoved();
    }
  };
  return (
    <div className="scroll-thin flex gap-3 overflow-x-auto pb-3">
      {BOARD_STAGES.map((stage) => {
        const cards = leads.filter((l) => l.stage === stage);
        return (
          <div
            key={stage}
            onDragOver={(e) => { e.preventDefault(); setOver(stage); }}
            onDragLeave={() => setOver('')}
            onDrop={(e) => drop(e, stage)}
            className={cx('flex w-64 shrink-0 flex-col rounded-xl border bg-surface-2 p-2 transition-colors', over === stage ? 'border-brand bg-brand-soft' : 'border-line')}
          >
            <div className="flex items-center justify-between px-1.5 py-1 text-[13px] font-semibold text-ink">
              <span>{stage}</span><span className="rounded-full bg-surface px-2 text-xs text-muted tabular-nums">{cards.length}</span>
            </div>
            <div className="mt-1 min-h-16 space-y-2">
              {cards.map((l) => (
                <Link key={l.id} to={`/leads/${l.id}`} draggable onDragStart={(e) => e.dataTransfer.setData('text/plain', String(l.id))}
                  className="press block rounded-lg border border-line bg-surface px-3 py-2 shadow-[0_1px_2px_rgb(0_0_0/6%)] hover:border-brand hover:shadow-[var(--shadow-raise)]">
                  <span className="flex items-center justify-between gap-2"><span className="truncate font-medium text-ink">{l.name}</span><TempBadge value={l.temperature} score={l.score} /></span>
                  <span className="mt-0.5 block truncate text-[13px] text-muted">{l.project_name ?? 'No project'} · {lakhs(l.budget_lakhs)}</span>
                  <span className="block truncate text-xs text-muted">{l.owner_name ?? 'Unassigned'}</span>
                </Link>
              ))}
            </div>
          </div>
        );
      })}
    </div>
  );
}

const FILTER_KEYS = ['q', 'stage', 'source', 'temperature', 'project', 'owner', 'label', 'date', 'from', 'to', 'task', 'action', 'budget', 'budget_max', 'configuration', 'overdue', 'sort', 'campaign', 'adset', 'ad', 'disposition', 'unread', 'waiting', 'list', 'flag'] as const;

const TASK_STATES = [{ value: 'overdue', label: 'Overdue' }, { value: 'today', label: 'Due today' }, { value: 'upcoming', label: 'Upcoming' }, { value: 'none', label: 'No follow-up' }];
const BUDGETS = [{ value: 'lt100', label: 'Under ₹1 Cr' }, { value: '100-200', label: '₹1 to 2 Cr' }, { value: '200-500', label: '₹2 to 5 Cr' }, { value: 'gt500', label: 'Above ₹5 Cr' }];
const SORTS = [
  { value: '', label: 'Latest activity' }, { value: 'newest', label: 'Newest first' }, { value: 'oldest', label: 'Oldest first' }, { value: 'score', label: 'Highest score' },
  { value: 'budget_high', label: 'Budget: high to low' }, { value: 'budget_low', label: 'Budget: low to high' }, { value: 'name', label: 'Name A to Z' },
];

/** A soft colour for each stage, so a long list can be scanned quickly. */
function stageTone(stage: string): 'neutral' | 'brand' | 'green' | 'amber' | 'red' | 'info' | 'violet' {
  switch (stage) {
    case 'Not Contacted': return 'neutral';
    case 'Contacted': return 'info';
    case 'Qualified': return 'violet';
    case 'Site Visit Scheduled': case 'Site Visit Done': return 'amber';
    case 'Working Deal': return 'brand';
    case 'Booked': return 'green';
    default: return 'neutral';
  }
}

/** When the next open follow-up is due, in the same wording as the follow-ups page. */
function NextFollowUp({ at }: { at: string }) {
  const due = dueLabel(at);
  return <Badge tone={due.tone === 'danger' ? 'red' : due.tone === 'warn' ? 'amber' : 'neutral'}><AlarmClock size={11} />{due.text}</Badge>;
}

/** Real enquiries: Meta, Google, website, WhatsApp, walk-ins, referrals. CP and database numbers are on Campaign leads. */
export default function Leads() {
  return <LeadsPage key="enquiries" mode="enquiries" />;
}

/** Numbers from calling lists (CP lists and old databases), by list. Interested ones also show on the Leads page. */
export function CampaignLeads() {
  return <LeadsPage key="campaign" mode="campaign" />;
}

function LeadsPage({ mode }: { mode: 'enquiries' | 'campaign' }) {
  const campaign = mode === 'campaign';
  const { can, user, on } = useAuth();
  const [params, setParams] = useSearchParams();
  // These three live in the address but are never sent to the server or to an export, so they stay out of the filters.
  const view: 'table' | 'board' = params.get('view') === 'board' ? 'board' : params.get('view') === 'table' ? 'table' : localStorage.getItem('leadsView') === 'board' ? 'board' : 'table';
  const page = Math.max(1, Math.floor(Number(params.get('page'))) || 1);
  const setView = (next: 'table' | 'board') => {
    localStorage.setItem('leadsView', next);
    setParams((cur) => { const n = new URLSearchParams(cur); if (next === 'board') n.set('view', 'board'); else n.delete('view'); return n; }, { replace: true });
  };
  const setPage = (next: number) => setParams((cur) => { const n = new URLSearchParams(cur); if (next > 1) n.set('page', String(next)); else n.delete('page'); return n; }, { replace: true });
  const { f, set: setF, clear, activeCount } = useFilters(FILTER_KEYS);
  const catalog = useLabels();
  const askName = usePromptText();
  const [modal, setModal] = useState<'add' | 'import' | null>(() => (params.get('new') === '1' && can('lead.create') ? 'add' : null));
  const navigate = useNavigate();
  const [selected, setSelected] = useState<number[]>([]);
  const [assignee, setAssignee] = useState('');
  const { busy, run } = useAction();

  // ?new=1 opens the Add lead window once, then the key is removed from the address.
  // Old "Find duplicates" links (?duplicates=1&lead=N) open the Duplicates page instead.
  useEffect(() => {
    if (params.get('duplicates') === '1') {
      const lead = Number(params.get('lead')) || 0;
      navigate(`/leads/duplicates${lead ? `?lead=${lead}` : ''}`, { replace: true });
      return;
    }
    if (!params.has('new') && !params.has('duplicates')) return;
    setParams((cur) => { const n = new URLSearchParams(cur); n.delete('new'); n.delete('duplicates'); n.delete('lead'); return n; }, { replace: true });
  }, []);

  // A changed filter starts again from page 1. A shared link keeps its page on the first render.
  const filterKey = JSON.stringify(f);
  const firstRender = useRef(true);
  useEffect(() => {
    if (firstRender.current) { firstRender.current = false; return; }
    setPage(1);
  }, [filterKey]);

  // The same filters drive the list and the exports, so a file matches the screen.
  const filterQuery = useMemo(() => {
    const { date, from, to, ...rest } = f;
    const p = new URLSearchParams(Object.entries(rest).filter(([, v]) => v));
    const bounds = dateBounds(date, from, to);
    if (bounds.from) p.set('created_from', bounds.from);
    if (bounds.to) p.set('created_to', bounds.to);
    // Which leads: calling-list numbers here, or real enquiries. A search on the Leads page finds every lead.
    p.set('kind', campaign ? 'campaign' : f.q ? 'all' : 'enquiries');
    if (!campaign) p.delete('list');
    return p.toString();
  }, [filterKey, campaign]);

  const query = useMemo(() => {
    const p = new URLSearchParams(filterQuery);
    p.set('page', String(page));
    if (view === 'board') { p.set('board', '1'); p.delete('stage'); }
    return p.toString();
  }, [filterQuery, page, view]);

  const { data, loading, error, reload } = useApi(`/leads?${query}`, ['leads']);
  // Who is working which row right now. Re-read on its own when someone opens, leaves or calls a lead.
  const rowIds = (data?.leads ?? []).map((l: any) => l.id).join(',');
  const { data: liveNow } = useApi<{ live: Record<string, LivePerson[]> }>(rowIds ? `/leads-live?ids=${rowIds}` : null, ['presence']);
  const liveOf = (l: any): LivePerson[] => liveNow?.live[l.id] ?? (liveNow ? [] : l.live ?? []);
  const { data: projects } = useApi('/projects');
  const { data: directory } = useApi('/directory');
  const setFilter = (k: (typeof FILTER_KEYS)[number], v: string) => setF({ [k]: v });
  const canAdd = can('lead.create');
  const { data: saved, reload: reloadSaved } = useApi('/saved-filters');
  const { data: ads } = useApi(`/leads-campaigns?${new URLSearchParams(Object.entries({ campaign: f.campaign, adset: f.adset }).filter(([, v]) => v))}`);
  const { data: callLists } = useApi(campaign ? '/dialer/lists' : null);
  const assignToMe = async () => {
    const ok = await run(() => assignLeads({ lead_ids: selected, owner_id: user!.id }, askName), `${selected.length} leads assigned to you`);
    if (ok) { setSelected([]); void reload(); }
  };
  const active = Object.entries(f).filter(([k, v]) => v && k !== 'sort');
  const applySaved = (id: string) => {
    const item = saved?.filters.find((x: any) => String(x.id) === id);
    if (!item) return;
    const p = new URLSearchParams(item.query);
    setF(Object.fromEntries(FILTER_KEYS.map((k) => [k, p.get(k) ?? ''])));
  };
  const counts: Record<string, number> = data?.stage_counts ?? {};
  const allCount = Object.values(counts).reduce((s, n) => s + n, 0);
  const stageTabs = [{ value: '', label: 'All', count: allCount }, ...STAGES.filter((s) => counts[s] || f.stage === s).map((s) => ({ value: s, label: s, count: counts[s] ?? 0 }))];
  const results: Record<string, number> = data?.result_counts ?? {};
  const resultTabs = DISPOSITIONS.filter((d) => results[d] || f.disposition === d).map((d) => ({ value: d, label: d, count: results[d] ?? 0 }));
  const inTeam = (u: any) => !directory?.team_ids || directory.team_ids.includes(u.id);
  const people = directory?.users.filter((u: any) => isLeadRole(u.role) && inTeam(u)).map((u: any) => ({ value: String(u.id), label: u.name })) ?? [];
  const distribute = async () => {
    const r = await run(() => api.post('/leads/auto-distribute'));
    if (r) { alert(r.waiting ? `${r.assigned} assigned. ${r.waiting} are still waiting because no telecaller is available.` : `${r.assigned} leads assigned.`); void reload(); }
  };
  const bhk = ['1 BHK', '2 BHK', '3 BHK', '4 BHK'];
  const saveCurrent = async () => {
    const name = await askName({ title: 'Save this view', label: 'Name this view', confirmLabel: 'Save view', required: true, maxLength: 60 });
    if (name) { await run(() => api.post('/saved-filters', { name, query: new URLSearchParams(active).toString() }), 'View saved'); void reloadSaved(); }
  };
  const allOnPage = data?.leads.map((l: any) => l.id) ?? [];
  const mine = String(user!.id);
  const firstRun = Boolean(data) && data.total === 0 && !active.length;
  const quick = [
    ...(isLeadRole(user!.role) ? [{ key: 'mine', label: 'My leads', icon: <UserCheck size={14} />, on: f.owner === mine, toggle: () => setFilter('owner', f.owner === mine ? '' : mine) }] : []),
    { key: 'hot', label: 'Hot', icon: <Flame size={14} />, on: f.temperature === 'Hot', toggle: () => setFilter('temperature', f.temperature === 'Hot' ? '' : 'Hot') },
    { key: 'overdue', label: 'Overdue follow-up', icon: <AlarmClock size={14} />, on: f.overdue === '1', toggle: () => setFilter('overdue', f.overdue === '1' ? '' : '1') },
    { key: 'new', label: 'New today', icon: <Sparkles size={14} />, on: f.date === 'today', toggle: () => setF(f.date === 'today' ? { date: '', from: '', to: '' } : { date: 'today', from: '', to: '' }) },
    { key: 'none', label: 'Unassigned', icon: <UserX size={14} />, on: f.owner === 'none', count: data?.unassigned, toggle: () => setFilter('owner', f.owner === 'none' ? '' : 'none') },
    { key: 'unread', label: 'Unread', icon: <MessageCircle size={14} />, on: f.unread === '1', toggle: () => setFilter('unread', f.unread === '1' ? '' : '1') },
    { key: 'waiting', label: 'Waiting', icon: <Hourglass size={14} />, on: f.waiting === '1', toggle: () => setFilter('waiting', f.waiting === '1' ? '' : '1') },
    // Warning tags: the customer enquired again, may be a duplicate, or several staff worked the lead this week.
    { key: 'repeat', label: 'Enquired again', icon: <Repeat size={14} />, on: f.flag === 'repeat', toggle: () => setFilter('flag', f.flag === 'repeat' ? '' : 'repeat') },
    { key: 'duplicate', label: 'Possible duplicates', icon: <CopyPlus size={14} />, on: f.flag === 'duplicate', toggle: () => setFilter('flag', f.flag === 'duplicate' ? '' : 'duplicate') },
    { key: 'callers', label: 'Several callers', icon: <Users size={14} />, on: f.flag === 'callers', toggle: () => setFilter('flag', f.flag === 'callers' ? '' : 'callers') },
  ];
  const moreItems = [
    ...(can('lead.export') ? [{ label: 'Download Excel', icon: <Download size={16} />, href: `/api/leads/export.xlsx?${filterQuery}` }, { label: 'Download CSV', icon: <Download size={16} />, href: `/api/leads/export?${filterQuery}` }] : []),
    { label: 'Duplicates', icon: <CopyCheck size={16} />, onClick: () => navigate('/leads/duplicates') },
  ];

  const assign = async () => {
    const ok = await run(() => assignLeads({ lead_ids: selected, owner_id: Number(assignee) }, askName), `${selected.length} leads reassigned`);
    if (ok) { setSelected([]); setAssignee(''); void reload(); }
  };

  return (
    <Page>
      <PageHeader
        band
        icon={campaign ? <ListOrdered size={22} /> : <Users size={22} />}
        title={campaign ? 'Campaign leads' : 'Leads'}
        subtitle={data
          ? campaign
            ? `${data.total} ${data.total === 1 ? 'number' : 'numbers'} from CP lists and old databases. Interested ones also show on the Leads page.`
            : `${data.total} ${data.total === 1 ? 'enquiry' : 'enquiries'}`
          : undefined}
        actions={campaign ? <>
          <Menu label="More lead actions" items={moreItems}>More</Menu>
          {can('lead.import') && <Link to="/dial"><Button><Upload size={16} />New calling list</Button></Link>}
        </> : <>
          {can('lead.reassign') && f.owner === 'none' && !!data?.total && <Button busy={busy} onClick={distribute}><Shuffle size={16} />Auto distribute</Button>}
          {data?.duplicate_groups != null && (
            <Link to="/leads/duplicates"><Button><CopyPlus size={16} />Duplicates{data.duplicate_groups ? ` (${data.duplicate_groups})` : ''}</Button></Link>
          )}
          <Menu label="More lead actions" items={moreItems}>More</Menu>
          {can('lead.import') && <Button onClick={() => setModal('import')}><Upload size={16} />Import</Button>}
          {canAdd && <Button variant="primary" onClick={() => setModal('add')}><Plus size={16} />Add lead</Button>}
        </>}
      />
      {!campaign && !!data?.campaign_hidden && on('dialer') && (
        <p className="-mt-1 mb-3 text-[13px] text-muted">
          {data.campaign_hidden} number{data.campaign_hidden === 1 ? '' : 's'} from CP lists and old databases {data.campaign_hidden === 1 ? 'is' : 'are'} on the{' '}
          <Link to="/campaign-leads" className="font-medium text-brand-ink hover:underline">Campaign leads</Link> page. They show here once they are interested, book a visit or turn Hot.
        </p>
      )}

      {can('lead.reassign') && !!data?.several_callers && f.flag !== 'callers' && (
        <button type="button" onClick={() => setFilter('flag', 'callers')}
          className="mb-2 inline-flex items-center gap-1.5 rounded-full bg-red-100 px-3 py-1 text-[13px] font-medium text-red-900 hover:underline dark:bg-red-950/60 dark:text-red-200">
          <Users size={14} />{data.several_callers} {data.several_callers === 1 ? 'lead' : 'leads'} called by several people this week
        </button>
      )}

      {!firstRun && (
        <div className="scroll-thin -mx-1 mb-3 flex gap-2 overflow-x-auto px-1 pb-1" role="group" aria-label="Quick filters">
          {quick.map((c) => <Chip key={c.key} pressed={c.on} onClick={c.toggle} icon={c.icon} count={c.count || undefined}>{c.label}</Chip>)}
        </div>
      )}

      {view === 'table' && data && <CountTabs label="Stage" tabs={stageTabs} value={f.stage} onChange={(v) => setFilter('stage', v)} />}
      {view === 'table' && !!resultTabs.length && <CountTabs label="Call result" tabs={[{ value: '', label: 'All call results' }, ...resultTabs]} value={f.disposition} onChange={(v) => setFilter('disposition', v)} />}

      <FilterBar
        search={<SearchBox label="Search leads" placeholder="Name, phone, email or lead ID" value={f.q} onChange={(v) => setFilter('q', v)} />}
        activeCount={activeCount} onClear={clear} shown={data?.total} noun={data?.total === 1 ? 'lead' : 'leads'}
      >
        {campaign && <FilterPill label="List" value={f.list} options={(callLists?.lists ?? []).map((x: any) => ({ value: String(x.id), label: `${x.name}${x.kind && x.kind !== 'Database' ? ` (${x.kind === 'CP' ? 'CP list' : x.kind})` : ''}` }))} onChange={(v) => setFilter('list', v)} />}
        <DatePill label="Created" preset={f.date} from={f.from} to={f.to} onChange={(date, from, to) => setF({ date, from, to })} />
        <MultiPill label="Task status" value={f.task} options={TASK_STATES} onChange={(v) => setFilter('task', v)} />
        <FilterPill label="Action" value={f.action} options={toOptions(data?.actions ?? [])} onChange={(v) => setFilter('action', v)} />
        <FilterPill label="Call result" value={f.disposition} options={toOptions(DISPOSITIONS)} onChange={(v) => setFilter('disposition', v)} />
        <FilterPill label="Source" value={f.source} options={toOptions(SOURCES)} onChange={(v) => setFilter('source', v)} />
        <FilterPill label="Campaign" value={f.campaign} options={toOptions(ads?.campaigns ?? [])} onChange={(campaign) => setF({ campaign, adset: '', ad: '' })} />
        <FilterPill label="Ad set" value={f.adset} options={toOptions(ads?.adsets ?? [])} onChange={(adset) => setF({ adset, ad: '' })} />
        <FilterPill label="Ad" value={f.ad} options={toOptions(ads?.ads ?? [])} onChange={(ad) => setF({ ad })} />
        <FilterPill label="Score" value={f.temperature} options={toOptions(['Hot', 'Warm', 'Cold'])} onChange={(v) => setFilter('temperature', v)} />
        <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(v) => setFilter('project', v)} />
        <FilterPill label="Assigned to" value={f.owner} options={[{ value: 'none', label: 'Unassigned', count: data?.unassigned }, ...people]} onChange={(v) => setFilter('owner', v)} />
        <FilterPill label="Label" value={f.label} options={catalog.map((l) => ({ value: l.name, label: l.name }))} onChange={(v) => setFilter('label', v)} />
        <FilterPill label="Budget" value={f.budget} options={BUDGETS} onChange={(v) => setFilter('budget', v)} />
        <RangePill label="Max budget" value={f.budget_max} min={20} max={1000} step={10} format={lakhs} onChange={(v) => setFilter('budget_max', v)} />
        <FilterPill label="Home type" value={f.configuration} options={toOptions(bhk)} onChange={(v) => setFilter('configuration', v)} />
        <FilterPill label="Sort" value={f.sort} options={SORTS} onChange={(v) => setFilter('sort', v)} clearable={false} />
        {!!saved?.filters.length && <FilterPill label="Saved view" value="" options={saved.filters.map((x: any) => ({ value: String(x.id), label: x.name }))} onChange={applySaved} all="Choose" clearable={false} />}
        {!!active.length && <Button size="sm" onClick={saveCurrent}>Save view</Button>}
      </FilterBar>

      <div className="mb-3 flex justify-end max-sm:hidden">
        <Segmented label="View" value={view} onChange={setView} options={[
          { value: 'table', label: 'Table', icon: <Rows3 size={15} /> },
          { value: 'board', label: 'Board', icon: <Columns3 size={15} /> },
        ]} />
      </div>

      {error && <ErrorNote>{error}</ErrorNote>}
      {loading && !data && <Skeleton kind="list" rows={6} />}

      {!!selected.length && (
        <ActionBar count={selected.length} onClear={() => setSelected([])}>
          <Select aria-label="Assign to" className="w-52" value={assignee} onChange={(e) => setAssignee(e.target.value)}>
            <option value="">Assign to…</option>
            {directory?.users.filter((u: any) => isLeadRole(u.role) && inTeam(u)).map((u: any) => <option key={u.id} value={u.id}>{u.name}</option>)}
          </Select>
          <Button variant="primary" size="sm" busy={busy} disabled={!assignee} onClick={assign}>Assign</Button>
          <Button size="sm" busy={busy} onClick={assignToMe}>Assign to me</Button>
        </ActionBar>
      )}

      {data && view === 'board' && <Board leads={data.leads} onMoved={reload} />}

      {data && view === 'table' && (
        <Card>
          {!data.leads.length ? (firstRun ? (
            <Empty art="building" title="No leads yet">
              Add your first lead{can('lead.import') ? ' or bring in a whole file of them' : ''}.
              <div className="mt-4 flex flex-wrap justify-center gap-2">
                {canAdd && <Button variant="primary" onClick={() => setModal('add')}><Plus size={16} />Add lead</Button>}
                {can('lead.import') && <Button onClick={() => setModal('import')}><Upload size={16} />Import</Button>}
              </div>
            </Empty>
          ) : <Empty art="search" title="No leads match">Try clearing a filter.</Empty>) : (
            <>
              {/* Phones get a card list; a wide table does not fit. */}
              <ul className="divide-y divide-line md:hidden">
                {data.leads.map((l: any) => (
                  <li key={l.id}>
                    <Link to={`/leads/${l.id}`} className="tile-row flex items-start gap-3 px-4 py-3">
                      <Avatar name={l.name} />
                      <span className="min-w-0 flex-1">
                        <span className="flex items-center justify-between gap-2"><span className="truncate font-semibold text-ink">{l.name}</span><TempBadge value={l.temperature} score={l.score} /></span>
                        <span className="block truncate text-[13px] text-muted tabular-nums">{prettyPhone(l.phone)}</span>
                        <span className="mt-0.5 flex flex-wrap items-center gap-1.5">
                          <Badge tone={stageTone(l.stage)}>{l.stage}</Badge>
                          {l.next_task_at && <NextFollowUp at={l.next_task_at} />}
                          {l.labels.map((x: string) => <LabelChip key={x} name={x} catalog={catalog} />)}
                          <FlagChips flags={l.flags} />
                        </span>
                        <LiveDot live={liveOf(l)} />
                        <span className="block truncate text-[13px] text-muted">{l.last_disposition ? `${l.last_disposition} · ` : ''}{l.project_name ?? 'No project'} · {ago(l.last_activity_at)}</span>
                        {l.email && !l.phone_masked && <span className="block truncate text-[13px] text-muted">{l.email}</span>}
                        {l.utm_campaign && <span className="block truncate text-xs text-muted">{l.utm_campaign}</span>}
                        {l.call_list_name && <span className="block truncate text-xs text-muted">From campaign: {l.call_list_name}</span>}
                      </span>
                    </Link>
                  </li>
                ))}
              </ul>
              <div className="hidden overflow-x-auto md:block">
                <table className="w-full text-sm">
                  <thead>
                    <tr className="border-b border-line text-left text-[13px] text-muted">
                      {can('lead.reassign') && (
                        <th className="w-10 pl-4">
                          <input type="checkbox" aria-label="Select all on page" className="accent-[var(--brand)]"
                            checked={allOnPage.length > 0 && allOnPage.every((id: number) => selected.includes(id))}
                            onChange={(e) => setSelected(e.target.checked ? allOnPage : [])} />
                        </th>
                      )}
                      {['Lead', 'Stage', 'Next follow-up', 'Project', 'Budget', 'Source', 'Assigned to', 'Last activity'].map((h) => <th key={h} className="px-3 py-2.5 font-medium">{h}</th>)}
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-line">
                    {data.leads.map((l: any) => (
                      <LeadRow key={l.id} lead={l}>
                        {can('lead.reassign') && (
                          <td className="pl-4" data-no-open>
                            <input type="checkbox" aria-label={`Select ${l.name}`} className="accent-[var(--brand)]" checked={selected.includes(l.id)}
                              onChange={(e) => setSelected((s) => (e.target.checked ? [...s, l.id] : s.filter((x) => x !== l.id)))} />
                          </td>
                        )}
                        <td className="px-3 py-2">
                          <span className="flex items-start gap-2.5">
                            <Avatar name={l.name} size="sm" />
                            <span className="min-w-0">
                              <Link to={`/leads/${l.id}`} className="font-semibold text-ink hover:text-brand-ink hover:underline">{l.name}</Link>
                              <span className="block text-[13px] text-muted tabular-nums">{prettyPhone(l.phone)}</span>
                          {l.email && !l.phone_masked && <span className="block max-w-56 truncate text-[13px] text-muted" title={l.email}>{l.email}</span>}
                          {(!!l.labels.length || l.flags?.enquiries > 1 || !!l.flags?.duplicate_ids.length || l.flags?.callers.length > 1) && (
                            <span className="flex flex-wrap gap-1">{l.labels.map((x: string) => <LabelChip key={x} name={x} catalog={catalog} />)}<FlagChips flags={l.flags} /></span>
                          )}
                          <LiveDot live={liveOf(l)} />
                          {l.last_comment && <span className="block max-w-56 truncate text-xs text-muted" title={l.last_comment}>{l.last_comment}</span>}
                            </span>
                          </span>
                        </td>
                        <td className="px-3 py-2"><span className="flex items-center gap-1.5 whitespace-nowrap"><Badge tone={stageTone(l.stage)}>{l.stage}</Badge><TempBadge value={l.temperature} score={l.score} /></span></td>
                        <td className="px-3 py-2 whitespace-nowrap">{l.next_task_at ? <NextFollowUp at={l.next_task_at} /> : <span className="text-muted">—</span>}</td>
                        <td className="px-3 py-2">{l.project_name ?? '—'}<span className="block text-[13px] text-muted">{l.configuration}</span></td>
                        <td className="px-3 py-2 whitespace-nowrap tabular-nums">{lakhs(l.budget_lakhs)}</td>
                        <td className="px-3 py-2">
                          <span className="block whitespace-nowrap">{l.source}</span>
                          {l.call_list_name && <span className="block max-w-44 truncate text-xs text-muted" title={`From calling list: ${l.call_list_name}`}>From campaign: {l.call_list_name}</span>}
                          {l.utm_campaign && <button type="button" className="block max-w-44 truncate text-left text-xs text-muted hover:underline" title={[l.utm_campaign, l.adset, l.ad].filter(Boolean).join(' › ')} onClick={() => setF({ campaign: l.utm_campaign, adset: '', ad: '' })}>{l.utm_campaign}</button>}
                        </td>
                        <td className="px-3 py-2 whitespace-nowrap">{l.owner_name ?? <Badge tone="amber">Unassigned</Badge>}</td>
                        <td className="px-3 py-2 whitespace-nowrap text-muted">
                          <span className="inline-flex items-center gap-1.5">
                            <span>{ago(l.last_activity_at)}{l.last_actor && <span className="block text-xs">by {l.last_actor}</span>}</span>
                            {!!l.unread_count && <Link to={`/inbox/${l.id}`} aria-label={`${l.unread_count} unread WhatsApp`}><Badge tone="green"><MessageCircle size={12} />{l.unread_count}</Badge></Link>}
                          </span>
                        </td>
                      </LeadRow>
                    ))}
                  </tbody>
                </table>
              </div>
              {data.total > data.pageSize && (
                <div className="flex items-center justify-between border-t border-line px-4 py-2.5 text-sm text-muted">
                  <span>Page {page} of {Math.ceil(data.total / data.pageSize)}</span>
                  <span className="flex gap-2">
                    <Button size="sm" disabled={page <= 1} onClick={() => setPage(page - 1)}>Previous</Button>
                    <Button size="sm" disabled={page * data.pageSize >= data.total} onClick={() => setPage(page + 1)}>Next</Button>
                  </span>
                </div>
              )}
            </>
          )}
        </Card>
      )}

      {modal === 'add' && <AddLeadModal onClose={() => setModal(null)} />}
      {modal === 'import' && <ImportModal onClose={() => setModal(null)} onDone={reload} />}
    </Page>
  );
}
