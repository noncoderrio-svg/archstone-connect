import { AlarmClock, ArrowRight, CalendarCheck, Check, CheckCheck, CircleCheck, Clock, MessageCircle, Phone, Sun, Sunrise, Sunset } from 'lucide-react';
import { useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { DatePill, FUTURE_PRESETS, FilterBar, FilterPill, SearchBox, dateBounds, toOptions, useFilters } from '../components/Filters.tsx';
import { FigureStrip } from '../components/FigureStrip.tsx';
import { Page } from '../components/Layout.tsx';
import {
  ActionBar, Badge, Button, Card, Empty, ErrorNote, LinkButton, Menu, Modal, PageHeader, Skeleton, TempBadge, TextField, cx, useAction, useCardLink, useDeferredDone,
} from '../components/ui.tsx';
import { api, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { placeCall } from '../lib/calling.ts';
import { useCallCheck } from '../components/LeadFlags.tsx';
import { dateTime, dueLabel, isOverdue, localToUtc, timeOnly } from '../lib/format.ts';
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

type Bucket = 'overdue' | 'today' | 'upcoming' | 'done';
/** The part of a row people scan first: how late it is, the time today, or the day it falls on. */
function whenParts(t: any, bucket: Bucket): { big: string; half?: string; small: string; cls: string } {
  if (bucket === 'overdue') return { big: dueLabel(t.due_at).text.replace(' late', '').replace(' min', 'm'), small: 'late', cls: 'text-danger' };
  if (bucket === 'today') {
    const due = dueLabel(t.due_at);
    if (due.tone === 'danger') return { big: due.text.replace(' late', '').replace(' min', 'm'), small: 'late', cls: 'text-danger' };
    const [clock, half = ''] = timeOnly(t.due_at).split(/\s+/);
    return { big: clock, half, small: due.tone === 'warn' ? due.text.replace('due ', '') : '', cls: 'text-ink' };
  }
  const [day, time = ''] = dateTime(bucket === 'done' ? t.completed_at ?? t.due_at : t.due_at).split(', ');
  return { big: day, small: time, cls: bucket === 'done' ? 'text-muted' : 'text-ink' };
}

/** One follow-up. Tap anywhere on it to open the lead; Call, WhatsApp, Snooze, Done and the tick box keep their own jobs. */
function FollowUpRow({ task, leaving, first, children }: { task: any; leaving: boolean; first: boolean; children: ReactNode }) {
  const link = useCardLink({ to: `/leads/${task.lead_id}`, label: `Open follow-up for ${task.lead_name}` });
  return <li {...link} className={cx(link.className, 'flex flex-wrap items-center gap-x-3 gap-y-2.5 px-4 sm:pr-8', first ? 'rounded-t-2xl bg-surface-2 py-4.5 last:rounded-b-2xl' : 'py-3 hover:bg-surface-2/70', leaving && 'row-out')}>{children}</li>;
}

/** The heading of one part of the page: Late, Today, Later or Completed. */
function PartHeading({ id, title, count, hint, tone, icon, action }: { id: string; title: string; count: number; hint: string; tone?: 'danger'; icon: ReactNode; action?: ReactNode }) {
  const late = tone === 'danger' && count > 0;
  return (
    <div className="mb-2 flex items-center gap-2.5 px-1">
      <span aria-hidden="true" className={late ? 'text-danger' : 'text-muted'}>{icon}</span>
      <h2 id={id} className={cx('text-lg font-bold tracking-[-0.01em]', late && 'text-danger')}>{title} <span className="num font-semibold">{count}</span></h2>
      <p className="min-w-0 flex-1 truncate text-[13px] text-muted">{hint}</p>
      {action}
    </div>
  );
}

/** "Later" stays short on the full page; the rest is one tap away. */
const LATER_PREVIEW = 8;

export default function FollowUps() {
  const { user } = useAuth();
  // The page opens with everything still open: late first, then today, then later. A figure on top narrows it to one part.
  const { f, set, clear, activeCount } = useFilters(['view', 'q', 'owner', 'project', 'type', 'date', 'from', 'to'] as const, { defaults: { view: 'open' } });
  const [custom, setCustom] = useState<any>(null);
  const [when, setWhen] = useState('');
  const [picked, setPicked] = useState<number[]>([]);
  const { busy, run } = useAction();
  const { busy: checking, callLead } = useCallCheck();
  // Which row's Call button is checking or placing its call, so only that one spins.
  const [callingId, setCallingId] = useState<number | null>(null);
  const manager = isManager(user!.role);

  const view: 'open' | Bucket = ['overdue', 'today', 'upcoming', 'done'].includes(f.view) ? f.view as Bucket : 'open';
  const query = new URLSearchParams();
  for (const k of ['q', 'owner', 'project', 'type'] as const) if (f[k]) query.set(k, f[k]);
  const bounds = dateBounds(f.date, f.from, f.to);
  if (bounds.from) query.set('due_from', bounds.from);
  if (bounds.to) query.set('due_to', bounds.to);

  const wants = (b: Bucket) => view === b || (view === 'open' && b !== 'done');
  const pathFor = (b: Bucket) => (wants(b) ? `/followups?view=${b}&${query}` : null);
  const topics = ['leads', 'notifications'];
  const parts = {
    overdue: useApi(pathFor('overdue'), topics),
    today: useApi(pathFor('today'), topics),
    upcoming: useApi(pathFor('upcoming'), topics),
    done: useApi(pathFor('done'), topics),
  };
  const shownParts = (['overdue', 'today', 'upcoming', 'done'] as const).filter(wants);
  const ready = shownParts.every((b) => parts[b].data || parts[b].error);
  const error = shownParts.map((b) => parts[b].error).find(Boolean);
  const info = shownParts.map((b) => parts[b].data).find(Boolean);
  const counts = info?.counts;
  const reload = () => Promise.all(shownParts.map((b) => parts[b].reload()));
  const { data: projects } = useApi('/projects');
  const { data: directory } = useApi(manager ? '/directory' : null);

  // "Done" leaves the list at once and can be undone for a few seconds before it is saved. The row stays hidden until the fresh list is in.
  const done = useDeferredDone<number>({ send: (id) => api.post(`/tasks/${id}/complete`), doneText: 'Follow-up completed', onSettled: () => reload() });
  const snooze = async (id: number, body: object) => { if (await run(() => api.post(`/tasks/${id}/snooze`, body), 'Follow-up moved')) void reload(); };

  const tasksOf = (b: Bucket): any[] => (wants(b) ? parts[b].data?.tasks ?? [] : []).filter((t: any) => !done.gone.has(t.id));
  const open = view !== 'done';
  const all = shownParts.flatMap(tasksOf);
  const chosen = picked.filter((id) => all.some((t) => t.id === id));
  const toggle = (id: number) => setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : [...p, id]));
  const markDone = (ids: number[]) => { done.start(ids); setPicked([]); };
  const moveTomorrow = async (ids: number[]) => {
    const ok = await run(() => Promise.all(ids.map((id) => api.post(`/tasks/${id}/snooze`, { due_at: tomorrowMorning() }))), `${ids.length} ${ids.length === 1 ? 'follow-up' : 'follow-ups'} moved to tomorrow`);
    if (ok) { setPicked([]); void reload(); }
  };
  const go = (value: 'open' | Bucket) => { setPicked([]); set({ view: value }); };

  const pastTime = Boolean(when) && new Date(when).getTime() < Date.now() - 60000;
  // The one follow-up to do next: the first late one, or the first one today. It carries the page's only filled Call button.
  const next = open && view !== 'upcoming' ? tasksOf('overdue')[0] ?? tasksOf('today').find((t) => isOverdue(t.due_at)) ?? tasksOf('today')[0] : undefined;

  const row = (t: any, bucket: Bucket): ReactNode => {
    const at = whenParts(t, bucket);
    const first = t === next;
    return (
      <FollowUpRow key={t.id} task={t} leaving={done.leaving.has(t.id)} first={first}>
        {open && (
          <label className="-m-2.5 flex size-11 shrink-0 cursor-pointer items-center justify-center">
            <input type="checkbox" aria-label={`Select ${t.lead_name}`} className="size-5 accent-[var(--brand)]" checked={chosen.includes(t.id)} onChange={() => toggle(t.id)} />
          </label>
        )}
        <div className={cx('shrink-0 leading-none', first ? 'w-[5.75rem] max-sm:w-[4.25rem]' : 'w-[5.75rem] max-sm:w-[4.25rem]')}>
          <span className={cx('num block font-bold tracking-[-0.02em] whitespace-nowrap', at.cls, first ? 'text-[26px]' : 'text-lg')}>{at.big}{at.half && <span className="text-xs font-semibold tracking-normal text-muted"> {at.half}</span>}</span>
          {at.small && <span className="mt-1 block text-xs whitespace-nowrap text-muted">{at.small}</span>}
        </div>
        <div className="min-w-0 flex-1 basis-40">
          {first && <p className="mb-0.5 text-xs font-semibold text-brand-ink">Do this next</p>}
          <p className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
            <Link to={`/leads/${t.lead_id}`} className={cx('min-w-0 truncate font-semibold text-ink hover:text-brand-ink hover:underline', first && 'text-xl font-bold')}>{t.lead_name}</Link>
            <TempBadge value={t.temperature} score={t.score} />
            {!open && <Badge tone="green">Completed</Badge>}
          </p>
          <p className="text-[13px] text-muted sm:truncate"><span className="font-medium text-body">{t.type}</span>{bucket === 'overdue' ? ` · was due ${dateTime(t.due_at)}` : ''}{t.project_name ? ` · ${t.project_name}` : ''}{manager && t.owner_name ? ` · ${t.owner_name}` : ''}</p>
          {t.notes && <p className="line-clamp-2 text-[13px]">{t.notes}</p>}
        </div>
        {open && (
          <span className="flex items-center gap-1.5 max-sm:w-full">
            {!t.masked && <Button variant={first ? 'primary' : 'secondary'} className={cx('max-sm:flex-1', first && 'sm:h-11 sm:px-6')} busy={checking && callingId === t.id} onClick={() => { setCallingId(t.id); void callLead(t.lead_id, () => placeCall(t.lead_id, t.phone)).finally(() => setCallingId(null)); }}><Phone size={15} />Call</Button>}
            <LinkButton to={`/inbox/${t.lead_id}`} variant="ghost" className="min-w-10 px-2.5! max-sm:min-w-11"><MessageCircle size={18} className="text-wa dark:text-ok" /><span className="max-2xl:sr-only">WhatsApp<span className="sr-only"> {t.lead_name}</span></span></LinkButton>
            <Menu label={`Move follow-up for ${t.lead_name}`} icon={<AlarmClock size={18} />} items={[
              { label: '30 minutes', onClick: () => snooze(t.id, { minutes: 30 }) },
              { label: '1 hour', onClick: () => snooze(t.id, { minutes: 60 }) },
              { label: '3 hours', onClick: () => snooze(t.id, { minutes: 180 }) },
              { label: 'Tomorrow 10 am', onClick: () => snooze(t.id, { due_at: tomorrowMorning() }) },
              { label: 'Choose date and time', onClick: () => { setWhen(''); setCustom(t); } },
            ]} />
            <Button variant="ghost" onClick={() => markDone([t.id])}><Check size={16} />Done</Button>
          </span>
        )}
      </FollowUpRow>
    );
  };

  const quietLine = (text: string) => <p className="flex items-center gap-2 rounded-2xl bg-surface-2/60 px-4 py-3 text-[13px] text-muted"><CircleCheck size={16} className="text-ok" aria-hidden="true" />{text}</p>;
  const filterCount = activeCount - (f.view !== 'open' ? 1 : 0); // The chosen part of the page is not a filter.
  const filtered = filterCount > 0;
  // A follow-up whose time passed while the page was open moves up to Late at once.
  const turned = view === 'open' ? tasksOf('today').filter((t) => isOverdue(t.due_at)) : [];
  const late = [...tasksOf('overdue'), ...turned];
  const today = tasksOf('today').filter((t) => !turned.includes(t));
  const later = tasksOf('upcoming');
  const finished = tasksOf('done');
  const laterShown = view === 'open' ? later.slice(0, LATER_PREVIEW) : later;
  const openTotal = counts ? counts.overdue + counts.today + counts.upcoming : undefined;

  return (
    <Page>
      <PageHeader band icon={<AlarmClock size={22} />} title="Follow-ups" subtitle={manager ? 'Every reminder across your team, late ones first' : 'Your calls and meetings, late ones first'} />
      <FigureStrip label="Follow-up status" className="mb-3" figures={[
        { key: 'open', label: 'Open', value: openTotal ?? '—', active: view === 'open', onClick: () => go('open'), hint: 'Late, today and later' },
        { key: 'overdue', label: 'Late', value: counts ? counts.overdue + turned.length : '—', tone: 'danger', icon: <AlarmClock size={14} />, active: view === 'overdue', onClick: () => go('overdue'), hint: 'Call these first' },
        { key: 'today', label: 'Today', value: counts ? counts.today - turned.length : '—', icon: <Clock size={14} />, active: view === 'today', onClick: () => go('today'), hint: 'Still to come' },
        { key: 'upcoming', label: 'Later', value: counts?.upcoming ?? '—', icon: <CalendarCheck size={14} />, active: view === 'upcoming', onClick: () => go('upcoming'), hint: 'From tomorrow' },
        { key: 'done', label: 'Done', value: '✓', active: view === 'done', onClick: () => go('done'), hint: 'Finished follow-ups' },
      ]} />
      <FilterBar search={<SearchBox placeholder="Search customer or phone" value={f.q} onChange={(q) => set({ q })} />} activeCount={filterCount} onClear={() => clear({ keep: ['view'] })} shown={ready ? all.length : undefined} noun={all.length === 1 ? 'follow-up' : 'follow-ups'}>
        <DatePill label="Due" preset={f.date} from={f.from} to={f.to} extra={FUTURE_PRESETS} onChange={(date, from, to) => set({ date, from, to })} />
        <FilterPill label="Action" value={f.type} options={toOptions(info?.types ?? [])} onChange={(type) => set({ type })} />
        <FilterPill label="Project" value={f.project} options={projects?.projects.map((p: any) => ({ value: String(p.id), label: p.name })) ?? []} onChange={(project) => set({ project })} />
        {manager && <FilterPill label="Assigned to" value={f.owner} options={directory?.users.filter((u: any) => isLeadRole(u.role)).map((u: any) => ({ value: String(u.id), label: u.name })) ?? []} onChange={(owner) => set({ owner })} />}
      </FilterBar>
      {error && <ErrorNote onRetry={() => void reload()}>{error}</ErrorNote>}
      {!ready && !error && <Skeleton kind="list" rows={6} />}
      {ready && !error && !all.length && (
        <Card>
          <Empty art={filtered ? 'files' : 'done'} title={filtered ? 'No follow-ups match' : view === 'done' ? 'Nothing completed yet' : view === 'overdue' ? 'Nothing late' : 'You are up to date'}>
            {filtered ? 'Try clearing a filter.' : view === 'done' ? 'Follow-ups you finish appear here.' : 'New follow-ups appear here as you plan them.'}
          </Empty>
        </Card>
      )}
      {ready && !!all.length && (
        <div className="space-y-6">
          {wants('overdue') && (
            <section aria-labelledby="fu-late">
              <PartHeading id="fu-late" title="Late" count={late.length} hint="Hottest leads first" tone="danger" icon={<AlarmClock size={18} />} />
              {late.length ? <Card><ul className="divide-y divide-line/70">{late.map((t) => row(t, 'overdue'))}</ul></Card> : quietLine('Nothing late.')}
            </section>
          )}
          {wants('today') && (
            <section aria-labelledby="fu-today">
              <PartHeading id="fu-today" title="Today" count={today.length} hint="In the order they are due" icon={<Clock size={18} />} />
              {today.length ? (
                <Card>
                  {PARTS.map((part) => {
                    const rows = today.filter((t) => dayPart(t.due_at) === part.key);
                    if (!rows.length) return null;
                    return (
                      <div key={part.key} role="group" aria-label={part.label} className="border-line/70 not-first:border-t">
                        {!rows.includes(next) && <h3 className="flex items-center gap-1.5 px-4 pt-3 pb-0.5 text-xs font-semibold text-muted">{part.icon}{part.label}<span className="font-normal">{part.hint}</span></h3>}
                        <ul className="divide-y divide-line/70">{rows.map((t) => row(t, 'today'))}</ul>
                      </div>
                    );
                  })}
                </Card>
              ) : quietLine('Nothing else due today.')}
            </section>
          )}
          {wants('upcoming') && (
            <section aria-labelledby="fu-later">
              <PartHeading id="fu-later" title="Later" count={later.length} hint="From tomorrow" icon={<CalendarCheck size={18} />} />
              {later.length ? <Card><ul className="divide-y divide-line/70">{laterShown.map((t) => row(t, 'upcoming'))}</ul></Card> : quietLine('Nothing planned after today.')}
              {laterShown.length < later.length && <Button variant="ghost" className="mt-2 w-full" onClick={() => go('upcoming')}>Show all {later.length} later follow-ups<ArrowRight size={15} /></Button>}
            </section>
          )}
          {wants('done') && (
            <section aria-labelledby="fu-done">
              <PartHeading id="fu-done" title="Completed" count={finished.length} hint="Latest first" icon={<CheckCheck size={18} />} />
              <Card><ul className="divide-y divide-line/70">{finished.map((t) => row(t, 'done'))}</ul></Card>
            </section>
          )}
        </div>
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
