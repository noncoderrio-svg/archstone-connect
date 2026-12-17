import { AlarmClock, CalendarCheck, Check, CheckCheck, Clock, MessageCircle, Phone, Sun, Sunrise, Sunset } from 'lucide-react';
import { useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { DatePill, FUTURE_PRESETS, FilterBar, FilterPill, SearchBox, dateBounds, toOptions, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import {
  ActionBar, Badge, Button, Card, Empty, ErrorNote, IconChip, Menu, Modal, PageHeader, Spinner, Stat, TempBadge, TextField, cx, useAction, useCardLink, useDeferredDone,
} from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { placeCall } from '../lib/calling.ts';
import { useCallCheck } from '../components/LeadFlags.tsx';
import { dateTime, dueLabel, localToUtc } from '../lib/format.ts';
import { isLeadRole, isManager } from '../../../shared/domain.ts';

/** Tomorrow at 10:00 India time, as a stored UTC value. */
function tomorrowMorning() {
  const ist = new Date(Date.now() + 5.5 * 3600000);
  const utc = Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), ist.getUTCDate() + 1, 10) - 5.5 * 3600000;
  return new Date(utc).toISOString().slice(0, 19).replace('T', ' ');
}

/** "2026-11-16T14:30" for a datetime-local box, in the phone's own time. */
const localInput = (d: Date) => new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16);

/** Which part of the day a stored time falls in, by the India clock. */
function dayPart(dueAt: string): 'morning' | 'afternoon' | 'evening' {
  const ms = new Date(/[zZ]|[+-]\d\d:?\d\d$/.test(dueAt) ? dueAt : `${dueAt.replace(' ', 'T')}Z`).getTime();
  const hour = new Date(ms + 5.5 * 3600000).getUTCHours();
  return hour < 12 ? 'morning' : hour < 17 ? 'afternoon' : 'evening';
}
const PARTS = [
  { key: 'morning', label: 'Morning', hint: 'Before 12 pm', icon: <Sunrise size={14} /> },
  { key: 'afternoon', label: 'Afternoon', hint: '12 to 5 pm', icon: <Sun size={14} /> },
  { key: 'evening', label: 'Evening', hint: 'After 5 pm', icon: <Sunset size={14} /> },
] as const;

const DUE_BADGE = { danger: 'red', warn: 'amber', muted: 'neutral' } as const;
const DUE_TONE = { danger: 'danger', warn: 'warn', muted: 'info' } as const;

/** One follow-up. Tap anywhere on it to open the lead; Call, WhatsApp, Snooze, Done and the tick box keep their own jobs. */
function FollowUpRow({ task, leaving, children }: { task: any; leaving: boolean; children: ReactNode }) {
  const link = useCardLink({ to: `/leads/${task.lead_id}`, label: `Open follow-up for ${task.lead_name}` });
  return <li {...link} className={cx(link.className, 'flex flex-wrap items-center gap-x-3 gap-y-2 px-4 py-3 pr-8 hover:bg-brand-soft/40', leaving && 'row-out')}>{children}</li>;
}

export default function FollowUps() {
  const { user } = useAuth();
  const { f, set, clear, activeCount } = useFilters(['view', 'q', 'owner', 'project', 'type', 'date', 'from', 'to'] as const, { defaults: { view: 'overdue' } });
  const [custom, setCustom] = useState<any>(null);
  const [when, setWhen] = useState('');
  const [picked, setPicked] = useState<number[]>([]);
  const { busy, run } = useAction();
  const { busy: checking, callLead } = useCallCheck();
  // Which row's Call button is checking or placing its call, so only that one spins.
  const [callingId, setCallingId] = useState<number | null>(null);
  const manager = isManager(user!.role);

  const query = new URLSearchParams({ view: f.view });
  for (const k of ['q', 'owner', 'project', 'type'] as const) if (f[k]) query.set(k, f[k]);
  const bounds = dateBounds(f.date, f.from, f.to);
  if (bounds.from) query.set('due_from', bounds.from);
  if (bounds.to) query.set('due_to', bounds.to);

  const { data, error, loading, reload } = useApi(`/followups?${query}`, ['leads', 'notifications']);
  const { data: projects } = useApi('/projects');
  const { data: directory } = useApi(manager ? '/directory' : null);

  // "Done" leaves the list at once and can be undone for a few seconds before it is saved.
  const done = useDeferredDone<number>({ send: (id) => api.post(`/tasks/${id}/complete`), doneText: 'Follow-up completed', onSettled: () => reload() });
  const snooze = async (id: number, body: object) => { if (await run(() => api.post(`/tasks/${id}/snooze`, body), 'Follow-up moved')) void reload(); };

  const tasks: any[] = (data?.tasks ?? []).filter((t: any) => !done.gone.has(t.id));
  const open = f.view !== 'done';
  const chosen = picked.filter((id) => tasks.some((t) => t.id === id));
  const toggle = (id: number) => setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : [...p, id]));
  const markDone = (ids: number[]) => { done.start(ids); setPicked([]); };
  const moveTomorrow = async (ids: number[]) => {
    const ok = await run(() => Promise.all(ids.map((id) => api.post(`/tasks/${id}/snooze`, { due_at: tomorrowMorning() }))), `${ids.length} ${ids.length === 1 ? 'follow-up' : 'follow-ups'} moved to tomorrow`);
    if (ok) { setPicked([]); void reload(); }
  };

  const pastTime = Boolean(when) && new Date(when).getTime() < Date.now() - 60000;
  const showStatus = (value: string, label: string, tone: 'danger' | 'warn' | 'info' | 'ok', value_?: ReactNode, hint?: string) => (
    <Stat label={label} tone={tone} value={value_ ?? '—'} hint={hint} active={f.view === value} onClick={() => { setPicked([]); set({ view: value }); }}
      icon={value === 'overdue' ? <AlarmClock size={16} /> : value === 'today' ? <Clock size={16} /> : value === 'upcoming' ? <CalendarCheck size={16} /> : <CheckCheck size={16} />} />
  );

  const row = (t: any): ReactNode => {
    const due = dueLabel(t.due_at);
    return (
      <FollowUpRow key={t.id} task={t} leaving={done.leaving.has(t.id)}>
        {open && (
          <label className="-m-2.5 flex size-10 shrink-0 cursor-pointer items-center justify-center">
            <input type="checkbox" aria-label={`Select ${t.lead_name}`} className="size-5 accent-[var(--brand)] max-sm:size-6" checked={chosen.includes(t.id)} onChange={() => toggle(t.id)} />
          </label>
        )}
        <IconChip size="sm" tone={open ? DUE_TONE[due.tone] : 'ok'} icon={open ? <Clock size={16} /> : <Check size={16} />} className="max-sm:hidden" />
        <div className="min-w-48 flex-1">
          <p className="flex flex-wrap items-center gap-1.5">
            <Link to={`/leads/${t.lead_id}`} className="font-semibold text-ink hover:text-brand-ink hover:underline">{t.lead_name}</Link>
            <TempBadge value={t.temperature} score={t.score} />
            {open ? <Badge tone={DUE_BADGE[due.tone]}>{due.text}</Badge> : <Badge tone="green">Completed</Badge>}
          </p>
          <p className="truncate text-[13px] text-muted">{t.type} · {dateTime(t.completed_at ?? t.due_at)}{t.project_name ? ` · ${t.project_name}` : ''}{manager && t.owner_name ? ` · ${t.owner_name}` : ''}</p>
          {t.notes && <p className="text-[13px]">{t.notes}</p>}
        </div>
        {open && (
          <span className="flex flex-wrap items-center gap-1.5">
            {!t.masked && <Button size="sm" variant="primary" busy={checking && callingId === t.id} onClick={() => { setCallingId(t.id); void callLead(t.lead_id, () => placeCall(t.lead_id, t.phone)).finally(() => setCallingId(null)); }}><Phone size={14} />Call</Button>}
            <Link to={`/inbox/${t.lead_id}`}><Button size="sm" variant="whatsapp"><MessageCircle size={14} />WhatsApp</Button></Link>
            <Menu label={`Move follow-up for ${t.lead_name}`} icon={<AlarmClock size={14} />} items={[
              { label: '30 minutes', onClick: () => snooze(t.id, { minutes: 30 }) },
              { label: '1 hour', onClick: () => snooze(t.id, { minutes: 60 }) },
              { label: '3 hours', onClick: () => snooze(t.id, { minutes: 180 }) },
              { label: 'Tomorrow 10 am', onClick: () => snooze(t.id, { due_at: tomorrowMorning() }) },
              { label: 'Choose date and time', onClick: () => { setWhen(''); setCustom(t); } },
            ]}>Snooze</Menu>
            <Button size="sm" onClick={() => markDone([t.id])}><Check size={14} />Done</Button>
          </span>
        )}
      </FollowUpRow>
    );
  };

  const clearAll = !activeCount && f.view === 'overdue';
  return (
    <Page>
      <PageHeader band icon={<AlarmClock size={22} />} tone="warn" title="Follow-ups" subtitle={manager ? 'Every reminder across your team, in one list' : 'Your calls and meetings, most urgent first'} />
      <div role="group" aria-label="Follow-up status" className="mb-3 grid grid-cols-2 gap-3 lg:grid-cols-4">
        {showStatus('overdue', 'Overdue', 'danger', data?.counts.overdue, 'Call these first')}
        {showStatus('today', 'Due today', 'warn', data?.counts.today)}
        {showStatus('upcoming', 'Upcoming', 'info', data?.counts.upcoming)}
        {showStatus('done', 'Completed', 'ok', 'View', 'Finished follow-ups')}
      </div>
      <FilterBar search={<SearchBox placeholder="Search customer or phone" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={() => clear({ keep: ['view'] })} shown={data?.tasks.length} noun="follow-ups">
        <DatePill label="Due" preset={f.date} from={f.from} to={f.to} extra={FUTURE_PRESETS} onChange={(date, from, to) => set({ date, from, to })} />
        <FilterPill label="Action" value={f.type} options={toOptions(data?.types ?? [])} onChange={(type) => set({ type })} />
        <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(project) => set({ project })} />
        {manager && <FilterPill label="Assigned to" value={f.owner} options={directory?.users.filter((u: any) => isLeadRole(u.role)).map((u: any) => ({ value: String(u.id), label: u.name })) ?? []} onChange={(owner) => set({ owner })} />}
      </FilterBar>
      {error && <ErrorNote>{error}</ErrorNote>}
      {loading && !data && <Spinner />}
      {data && (
        <Card tone={f.view === 'overdue' ? 'danger' : f.view === 'today' ? 'warn' : f.view === 'done' ? 'ok' : 'info'}>
          {!tasks.length && (
            <Empty art={clearAll ? 'done' : 'files'} title={clearAll ? 'Nothing overdue' : 'No follow-ups here'}>{clearAll ? 'You are up to date.' : 'Try another tab or clear a filter.'}</Empty>
          )}
          {f.view === 'today' ? PARTS.map((part) => {
            const rows = tasks.filter((t) => dayPart(t.due_at) === part.key);
            if (!rows.length) return null;
            return (
              <section key={part.key} aria-label={part.label}>
                <h2 className="flex items-center gap-1.5 border-b border-line bg-surface-2 px-4 py-1.5 text-xs font-semibold tracking-wide text-muted uppercase">{part.icon}{part.label}<span className="font-normal normal-case">{part.hint}</span><span className="num ml-auto">{rows.length}</span></h2>
                <ul className="divide-y divide-line">{rows.map(row)}</ul>
              </section>
            );
          }) : <ul className="divide-y divide-line">{tasks.map(row)}</ul>}
        </Card>
      )}
      {!!chosen.length && open && (
        <ActionBar count={chosen.length} onClear={() => setPicked([])}>
          <Button size="sm" variant="primary" onClick={() => markDone(chosen)}><Check size={14} />Done</Button>
          <Button size="sm" busy={busy} onClick={() => moveTomorrow(chosen)}><AlarmClock size={14} />Tomorrow 10 am</Button>
        </ActionBar>
      )}
      {custom && (
        <Modal title={`Move follow-up for ${custom.lead_name}`} onClose={() => setCustom(null)}>
          <div className="space-y-3">
            <TextField label="New date and time" type="datetime-local" min={localInput(new Date())} value={when} onChange={(e) => setWhen(e.target.value)} />
            {pastTime && <p className="text-[13px] text-danger-ink">That time has already passed. Pick a time ahead.</p>}
            <div className="flex justify-end gap-2">
              <Button onClick={() => setCustom(null)}>Cancel</Button>
              <Button variant="primary" busy={busy} disabled={!when || pastTime} onClick={async () => { await snooze(custom.id, { due_at: localToUtc(when) }); setCustom(null); }}>Move</Button>
            </div>
          </div>
        </Modal>
      )}
    </Page>
  );
}
