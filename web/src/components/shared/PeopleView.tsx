import { AlarmClock, ArrowRightLeft, CalendarCheck, ChevronDown, CircleStop, Crown, DoorClosed, DoorOpen, Ellipsis, FolderPen, History, Mic, Tag, UserMinus, UserPlus, Users } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { BOARD_STAGES, PART_CLOSED_LABELS, ROLE_LABELS } from '../../../../shared/domain.ts';
import { api, useApi } from '../../lib/api.ts';
import { useAuth } from '../../lib/auth.tsx';
import { ago, dateTime, dueLabel, initials, timeOnly, timeUntil } from '../../lib/format.ts';
import { prefersReducedMotion } from '../../lib/theme.ts';
import { GROUPS, KINDS, dayHeading, groupOf, istDay, toDate } from '../ActivityTimeline.tsx';
import { AiBadge, CallDetail, CallIcon, RecordingBadge, iconTone, mayPlay, type CallItem, type LeadCalls } from '../CallHistory.tsx';
import { CallPlayer, callLength, callStatusLabel } from '../CallPlayer.tsx';
import { LABEL_COLORS, LabelChip, LabelModal, useLabels } from '../Labels.tsx';
import {
  Badge, Button, Card, CardHeader, Chip, Empty, ErrorNote, Menu, Modal, Notice, SelectField, Skeleton, TempBadge, TextareaField, cx, useAction, useConfirm,
} from '../ui.tsx';
import { notedRows } from './noted.ts';
import ShareDialog from './ShareDialog.tsx';
import type { PeoplePage, PersonCard } from './types.ts';

const people = (n: number) => `${n} ${n === 1 ? 'person' : 'people'}`;
/** One colour for each person, the same on every row of the timeline. */
const COLORS = ['teal', 'violet', 'amber', 'green', 'slate', 'red'];

function closedText(p: PersonCard, admin: boolean) {
  if (p.status === 'active') return '';
  // A manager is not told that a booking or a stop came from somewhere else.
  return admin || p.closed_reason !== 'admin' ? PART_CLOSED_LABELS[p.closed_reason] ?? 'Closed' : 'Closed';
}

function Figure({ label, value }: { label: string; value: string | number }) {
  return (
    <div className="min-w-0">
      <dd className={cx('num text-[22px] leading-tight font-bold tracking-[-0.02em] whitespace-nowrap max-sm:text-xl', value === 0 || value === '0m' ? 'text-muted' : 'text-ink')}>{value}</dd>
      <dt className="text-xs text-muted">{label}</dt>
    </div>
  );
}

const minutes = (seconds: number) => (seconds < 60 ? `${seconds ? 1 : 0}m` : seconds < 3600 ? `${Math.round(seconds / 60)}m` : `${Math.floor(seconds / 3600)}h ${Math.floor((seconds % 3600) / 60)}m`);

/** What they wrote down about the customer, closed until it is wanted. Nothing at all when they noted nothing. */
function Noted({ p }: { p: PersonCard }) {
  const rows = notedRows(p.details);
  if (!rows.length) return null;
  return (
    <details className="group pointer-events-auto mt-2.5 border-t border-line pt-1">
      <summary className="flex min-h-8 cursor-pointer list-none items-center justify-between gap-2 rounded-lg text-[13px] font-medium text-brand-ink max-sm:min-h-11 [&::-webkit-details-marker]:hidden">
        What they noted<ChevronDown size={16} aria-hidden="true" className="shrink-0 transition-transform group-open:rotate-180" />
      </summary>
      <dl className="space-y-1.5 pt-1 text-[13px]">
        {rows.map((r) => (
          <div key={r.label} className="flex gap-3">
            <dt className="w-24 shrink-0 text-muted">{r.label}</dt>
            <dd className="min-w-0 flex-1 break-words whitespace-pre-line text-ink">{r.value}</dd>
          </div>
        ))}
      </dl>
    </details>
  );
}

interface Actions { onProject: () => void; onLabels: () => void; onMain: () => void; onClose: () => void; onOpen: () => void; onRemove: () => void; onWork?: () => void }

/** One person's work in figures. Tapping it shows only their work below. */
function PersonTile({ p, color, admin, picked, shared, only, actions, catalog, onPick }: {
  p: PersonCard; color: string; admin: boolean; picked: boolean; shared: boolean;
  /** The only person still working the lead, who cannot be removed. */
  only: boolean;
  actions: Actions | null; catalog: { name: string; color: string }[]; onPick: () => void;
}) {
  const closed = closedText(p, admin);
  const next = [
    p.next_visit_at ? { at: p.next_visit_at, icon: <CalendarCheck size={14} />, text: 'Site visit', when: timeUntil(p.next_visit_at) } : null,
    p.next_follow_up ? { at: p.next_follow_up.due_at, icon: <AlarmClock size={14} />, text: p.next_follow_up.type, when: dueLabel(p.next_follow_up.due_at) } : null,
  ].filter((x) => x != null).sort((a, b) => toDate(a.at).getTime() - toDate(b.at).getTime())[0];
  return (
    <li className={cx('card relative rounded-3xl border bg-surface px-4 pt-4 pb-3.5', picked ? 'border-brand ring-1 ring-brand' : 'border-line hover:border-brand/50')}>
      <button type="button" aria-pressed={picked} aria-label={`${picked ? 'Showing' : 'Show'} only ${p.name}'s work`} onClick={onPick} className="absolute inset-0 rounded-3xl" />
      <div className="pointer-events-none relative">
        <div className={cx('flex items-center gap-3', actions && 'pr-9')}>
          <span aria-hidden="true" className={cx('grid size-11 shrink-0 place-items-center rounded-full text-[15px] font-semibold', LABEL_COLORS[color])}>{initials(p.name) || '?'}</span>
          <div className="min-w-0">
            <p className="flex items-center gap-1.5"><span className="truncate text-[17px] font-bold text-ink">{p.name}</span>{p.main && shared && <span title="Main person: answers this customer on WhatsApp"><Badge tone="brand">Main</Badge></span>}</p>
            <p className="truncate text-[13px] text-muted">{p.project?.name ?? 'No project yet'}</p>
          </div>
        </div>
        <div className="mt-3 flex min-h-6 flex-wrap items-center gap-x-2 gap-y-1">
          <span className="text-[15px] font-semibold text-ink">{p.stage}</span>
          <TempBadge value={p.temperature} score={p.score} />
          {closed && <Badge tone="red">{closed}</Badge>}
        </div>
        <dl className="mt-3 grid grid-cols-4 gap-2">
          <Figure label="Calls" value={p.calls} />
          <Figure label="Talk" value={minutes(p.talk_seconds)} />
          <Figure label="Recorded" value={p.recordings} />
          <Figure label="Visits" value={p.visits} />
        </dl>
        <div className="mt-3 space-y-1 border-t border-line pt-2.5 text-[13px]">
          <p className="truncate text-muted">{[p.last_call_at ? `Last call ${ago(p.last_call_at)}` : p.last_result ? '' : 'Not called yet', p.last_result && !p.last_call_at ? `Last result: ${p.last_result}` : p.last_result].filter(Boolean).join(' · ')}{p.lost_reason && p.stage === 'Lost' ? ` · ${p.lost_reason}` : ''}</p>
          {next
            ? <p className={cx('flex items-center gap-1.5', next.when.tone === 'danger' ? 'text-danger-ink' : next.when.tone === 'warn' ? 'text-warn-ink' : 'text-body')}><span aria-hidden="true" className="shrink-0">{next.icon}</span><span className="truncate"><b className="font-semibold">{next.text}</b> {next.when.text}</span></p>
            : <p className="text-muted">Nothing planned</p>}
          {!!p.labels.length && <p className="flex flex-wrap gap-1 pt-0.5">{p.labels.map((l) => <LabelChip key={l} name={l} catalog={catalog} />)}</p>}
        </div>
        <Noted p={p} />
      </div>
      {actions && (
        <div className="absolute top-3 right-2.5">
          <Menu label={`Options for ${p.name}`} size="sm" variant="ghost" icon={<Ellipsis size={18} />} items={[
            { label: 'Change project', icon: <FolderPen size={16} />, onClick: actions.onProject },
            { label: 'Change labels', icon: <Tag size={16} />, onClick: actions.onLabels },
            ...(!p.main && p.status === 'active' ? [{ label: 'Make main person', hint: 'Answers the customer on WhatsApp', icon: <Crown size={16} />, onClick: actions.onMain }] : []),
            ...(p.status === 'active' && actions.onWork ? [{ label: 'Give open work', hint: 'Visits and follow-ups of someone else', icon: <ArrowRightLeft size={16} />, onClick: actions.onWork }] : []),
            p.status === 'active'
              ? { label: 'Close this part', hint: 'They stop, the others go on', icon: <DoorClosed size={16} />, onClick: actions.onClose }
              : { label: 'Open again', icon: <DoorOpen size={16} />, onClick: actions.onOpen },
            { label: 'Remove from this lead', hint: only ? 'Keep at least one person' : 'Their work stays here for you', icon: <UserMinus size={16} />, danger: true, disabled: only, onClick: actions.onRemove },
          ]} />
        </div>
      )}
    </li>
  );
}

function ProjectDialog({ leadId, p, onClose, onDone }: { leadId: number; p: PersonCard; onClose: () => void; onDone: () => void }) {
  const { data } = useApi<{ projects: { id: number; name: string }[] }>('/projects');
  const [project, setProject] = useState(p.project?.id ?? 0);
  const { busy, run } = useAction();
  const save = async () => { if (await run(() => api.patch(`/leads/${leadId}/people/${p.user_id}`, { project_id: project }), 'Project changed')) onDone(); };
  return (
    <Modal title={`Project for ${p.name}`} onClose={onClose}>
      <SelectField label="Project" hint="Used for their script, cost sheet and next visits. Work already done keeps its project." value={project || ''} onChange={(e) => setProject(Number(e.target.value))}>
        {!project && <option value="">Choose a project</option>}
        {data?.projects.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
      </SelectField>
      <div className="mt-4 flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} disabled={!project || project === p.project?.id} onClick={save}>Save</Button></div>
    </Modal>
  );
}

/** How far a person has come. Lost and Unqualified are not on the board, so they come last. */
const stageRank = (stage: string) => (BOARD_STAGES as readonly string[]).indexOf(stage);

function RemoveDialog({ leadId, p, others, onClose, onDone }: { leadId: number; p: PersonCard; others: PersonCard[]; onClose: () => void; onDone: () => void }) {
  const [main, setMain] = useState([...others].sort((a, b) => stageRank(b.stage) - stageRank(a.stage))[0]?.user_id ?? 0);
  const { busy, run } = useAction();
  const save = async () => { if (await run(() => api.del(`/leads/${leadId}/people/${p.user_id}${p.main && main ? `?main=${main}` : ''}`), `${p.name} removed`)) onDone(); };
  return (
    <Modal title={`Remove ${p.name}?`} onClose={onClose}>
      <p className="text-sm text-body">They lose this lead now. Their calls, notes and recordings stay here for you.</p>
      {p.main && others.length > 0 && (
        <div className="mt-3">
          <SelectField label="New main person" hint="Answers this customer on WhatsApp." value={main} onChange={(e) => setMain(Number(e.target.value))}>
            {others.map((o) => <option key={o.user_id} value={o.user_id}>{o.name}</option>)}
          </SelectField>
        </div>
      )}
      <div className="mt-4 flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="danger" busy={busy} onClick={save}>Remove</Button></div>
    </Modal>
  );
}

/** The visits and follow-ups of someone who left, or whose part is closed, go to a person who is working the lead. */
function WorkDialog({ leadId, p, others, onClose, onDone }: { leadId: number; p: PersonCard; others: { id: number; name: string }[]; onClose: () => void; onDone: () => void }) {
  const [from, setFrom] = useState(others[0]?.id ?? 0);
  const { busy, run } = useAction();
  const save = async () => { if (await run(() => api.patch(`/leads/${leadId}/people/${p.user_id}`, { work_from: from }), `${p.name} has the open work now`)) onDone(); };
  return (
    <Modal title={`Give open work to ${p.name}`} onClose={onClose}>
      <SelectField label="Whose work" hint="Their open site visits and follow-ups on this lead move, and leave their own list. Neither person sees a name." value={from} onChange={(e) => setFrom(Number(e.target.value))}>
        {others.map((o) => <option key={o.id} value={o.id}>{o.name}</option>)}
      </SelectField>
      <div className="mt-4 flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="primary" busy={busy} disabled={!from} onClick={save}>Give work</Button></div>
    </Modal>
  );
}

function StopDialog({ leadId, name, onClose, onDone }: { leadId: number; name: string; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState('');
  const { busy, run } = useAction();
  const save = async () => { if (await run(() => api.post(`/leads/${leadId}/stop`, { on: true, reason: reason.trim() }), 'Everyone is stopped')) onDone(); };
  return (
    <Modal title="Stop everyone?" onClose={onClose}>
      <p className="text-sm text-body">Nobody can call or message {name} any more. Each person sees only "Do not contact". Only an admin can undo this.</p>
      <div className="mt-3"><TextareaField label="Reason (only admins see it)" rows={2} maxLength={300} placeholder="e.g. The customer asked us to stop" value={reason} onChange={(e) => setReason(e.target.value)} /></div>
      <div className="mt-4 flex justify-end gap-2"><Button onClick={onClose}>Cancel</Button><Button variant="danger" busy={busy} onClick={save}><CircleStop size={16} />Stop everyone</Button></div>
    </Modal>
  );
}

// ---------- The one timeline ----------
interface WorkRow { id: number; type: string; title: string; body: string; created_at: string; actor_id: number | null; actor: string | null; for_user_id: number | null; for: string | null }
type Item = { key: string; at: number; when: string; work?: WorkRow; call?: CallItem };
const PAGE = 100;
const FILTERS = [{ value: 'recorded', label: 'Recordings' }, ...GROUPS.map((g) => (g.value === 'call' ? { ...g, label: 'Calls and results' } : g))];

function wording(title: string) {
  const call = /^Call: (.+)$/.exec(title);
  if (call) return `Call result: ${call[1]}`;
  const stage = /^Stage: (.+)$/.exec(title);
  if (stage) return `Moved to ${stage[1].split(' → ').pop()}`;
  const template = /^WhatsApp template sent: (.+)$/.exec(title);
  if (template) return `WhatsApp sent: ${template[1].replaceAll('_', ' ')}`;
  return title === 'Note added' ? 'Note' : title;
}

/**
 * Everything that happened, newest first: notes, results, stages and visits from one list, calls with their recordings from the other.
 * Both come in pages, so rows older than the shorter list are held back until that list has been read further. Nothing is out of order.
 */
function WorkTimeline({ leadId, person, colorOf, onChanged }: { leadId: number; person: number | null; colorOf: (id: number | null) => string; onChanged: () => void }) {
  const { on } = useAuth();
  const withCalls = on('calls');
  const who = person ? `&person=${person}` : '';
  const work = useApi<{ rows: WorkRow[]; more: boolean }>(`/leads/${leadId}/work?limit=${PAGE}${who}`, ['leads', 'visits', 'approvals']);
  const calls = useApi<LeadCalls>(withCalls ? `/leads/${leadId}/calls?page=1&page_size=${PAGE}${who}` : null, ['leads']);
  const [rows, setRows] = useState<Map<number, WorkRow>>(new Map());
  const [rung, setRung] = useState<Map<string, CallItem>>(new Map());
  const [moreWork, setMoreWork] = useState<boolean | null>(null);
  const [callPages, setCallPages] = useState(1);
  const [kind, setKind] = useState('');
  const [openKey, setOpenKey] = useState<string | null>(null);
  const { busy, run } = useAction();
  const callTotal = useRef(0);
  const readOlder = useRef(false);

  useEffect(() => {
    if (!work.data) return;
    setRows((cur) => new Map([...(readOlder.current ? cur : []), ...work.data!.rows.map((r) => [r.id, r] as const)]));
    if (!readOlder.current) setMoreWork(work.data.more);
  }, [work.data]);
  useEffect(() => {
    if (!calls.data) return;
    callTotal.current = calls.data.total;
    // A call deleted since is taken off the first page, not kept from before.
    setRung((cur) => new Map([...(callPages > 1 ? cur : []), ...calls.data!.rows.map((c) => [c.key, c] as const)]));
  }, [calls.data]); // eslint-disable-line react-hooks/exhaustive-deps

  if ((!work.data && !work.error) || (withCalls && !calls.data && !calls.error)) return <div className="px-4 pb-4"><Skeleton kind="list" rows={5} /></div>;
  const callsLeft = callPages * PAGE < callTotal.current;
  const workItems: Item[] = [...rows.values()].map((r) => ({ key: `w${r.id}`, at: toDate(r.created_at).getTime(), when: r.created_at, work: r }));
  // Checked here too: one person's page never shows another person's call.
  const callItems: Item[] = [...rung.values()].map((c) => ({ key: c.key, at: toDate(c.started_at).getTime(), when: c.started_at, call: c }));
  const oldest = (list: Item[]) => list.reduce((m, x) => Math.min(m, x.at), Infinity);
  const workFloor = moreWork ? oldest(workItems) : -Infinity;
  const callFloor = callsLeft ? oldest(callItems) : -Infinity;
  const floor = Math.max(workFloor, callFloor);
  const all = [...workItems, ...callItems.filter((x) => !person || x.call!.employee.id === person)].filter((x) => x.at >= floor).sort((a, b) => b.at - a.at || (a.key < b.key ? 1 : -1));
  const recorded = (x: Item) => Boolean(x.call && (x.call.recording || x.call.recording_status === 'office_line'));
  const inKind = (x: Item, k: string) => (k === 'recorded' ? recorded(x) : x.call ? k === 'call' : groupOf(x.work!.type) === k);
  const shown = kind ? all.filter((x) => inKind(x, kind)) : all;
  const opened = openKey ? rung.get(openKey) : undefined;
  const can = calls.data?.can;
  const refresh = () => { void calls.reload(); onChanged(); };

  const older = () => run(async () => {
    if (moreWork && workFloor >= callFloor) {
      const r = await api.get<{ rows: WorkRow[]; more: boolean }>(`/leads/${leadId}/work?limit=${PAGE}${who}&before=${Math.min(...rows.keys())}`);
      setRows((cur) => new Map([...cur, ...r.rows.map((x) => [x.id, x] as const)]));
      readOlder.current = true;
      setMoreWork(r.more);
    }
    if (callsLeft && callFloor >= workFloor) {
      const r = await api.get<LeadCalls>(`/leads/${leadId}/calls?page=${callPages + 1}&page_size=${PAGE}${who}`);
      setRung((cur) => new Map([...cur, ...r.rows.map((c) => [c.key, c] as const)]));
      setCallPages((n) => n + 1);
    }
  });

  let day = '';
  return (
    <>
      <div className="border-t border-line px-4 py-2.5">
        <div className="snap-row gap-1.5! max-sm:-mx-4 max-sm:scroll-px-4 max-sm:px-4" role="group" aria-label="Show">
          <Chip pressed={!kind} onClick={() => setKind('')}>All</Chip>
          {FILTERS.map((g) => ({ g, n: all.filter((x) => inKind(x, g.value)).length })).filter((x) => x.n || kind === x.g.value).map(({ g, n }) => (
            <Chip key={g.value} pressed={kind === g.value} count={n} icon={g.value === 'recorded' ? <Mic size={13} /> : undefined} onClick={() => setKind(kind === g.value ? '' : g.value)}>{g.label}</Chip>
          ))}
        </div>
      </div>
      {(work.error || calls.error) && <div className="px-4 pb-3"><ErrorNote onRetry={() => { void work.reload(); void calls.reload(); }}>{work.error ? 'The history could not be loaded.' : 'Calls could not be loaded.'}</ErrorNote></div>}
      {!shown.length ? <div className="border-t border-line"><Empty title={kind ? 'Nothing here' : 'No work yet'} art="inbox">{kind ? 'Choose All to see the rest.' : 'Calls, notes and visits show here as they happen.'}</Empty></div> : (
        <ol className="border-t border-line">
          {shown.map((x) => {
            const today = istDay(x.at);
            const head = today !== day;
            day = today;
            const w = x.work;
            const c = x.call;
            const id = c ? c.employee.id : w!.for_user_id ?? w!.actor_id;
            const name = c ? c.employee.name : w!.for ?? w!.actor;
            // Something done on a person's part by somebody else, such as the office.
            const by = w && w.for && w.actor && w.actor !== w.for ? w.actor : '';
            const look = c ? { icon: <CallIcon c={c} />, tone: iconTone(c) } : KINDS[w!.type] ?? KINDS.document;
            const length = c ? callLength(c.duration_seconds) : '';
            // Calls, notes and visits stand out. Changes the CRM wrote down by itself stay quiet.
            const quiet = w ? ['change', 'task'].includes(groupOf(w.type)) && w.type !== 'compliance' : false;
            return (
              <li key={x.key}>
                {head && <p className="bg-surface-2 px-4 py-1.5 text-xs font-semibold text-muted">{dayHeading(x.when)}</p>}
                <div className={cx('flex gap-3 border-b border-line px-4', quiet ? 'py-2' : 'py-3')}>
                  <span className={cx('mt-0.5 flex size-8 shrink-0 items-center justify-center rounded-full', look.tone)} aria-hidden="true">{look.icon}</span>
                  <div className="min-w-0 flex-1">
                    <div className="flex items-start justify-between gap-3">
                      <p className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-0.5 text-sm">
                        {name && !person && <span className={cx('rounded-full px-2 py-px text-xs font-semibold whitespace-nowrap', LABEL_COLORS[colorOf(id)])}>{name}</span>}
                        <span className={quiet ? 'text-body' : 'font-semibold text-ink'}>{c ? callStatusLabel(c.type, c.status) : wording(w!.title)}</span>
                        {length && <span className="num font-semibold text-ink">{length}</span>}
                      </p>
                      <time className="shrink-0 pt-px text-xs text-muted tabular-nums" title={dateTime(x.when)}>{timeOnly(x.when)}</time>
                    </div>
                    {w?.body && <Body text={w.body} />}
                    {by && <p className="mt-0.5 text-xs text-muted">Done by {by}</p>}
                    {c?.ai?.status === 'done' && c.ai.summary && <Body text={c.ai.summary} />}
                    {c?.note && <Body text={`Note: ${c.note}`} />}
                    {c && can && (
                      <div className="mt-2 flex flex-wrap items-center gap-2">
                        {c.recording && mayPlay(c, can) ? <div className="min-w-56 flex-1 sm:max-w-md"><CallPlayer compact src={c.recording.play_url} canDownload={false} durationSeconds={c.recording.duration_seconds ?? c.duration_seconds} /></div>
                          : c.status === 'answered' || c.recording_status !== 'none' ? <RecordingBadge c={c} /> : null}
                        <AiBadge ai={c.ai} />
                        <button type="button" onClick={() => setOpenKey(c.key)} className="inline-flex min-h-8 items-center rounded-lg px-1 text-[13px] font-medium text-brand-ink hover:underline max-sm:min-h-11">Details</button>
                      </div>
                    )}
                  </div>
                </div>
              </li>
            );
          })}
        </ol>
      )}
      {(moreWork || callsLeft) && <div className="p-3 text-center"><Button busy={busy} onClick={older}>Show older</Button></div>}
      {opened && can && <Modal title="Call details" wide onClose={() => setOpenKey(null)}><CallDetail key={opened.key} c={opened} leadId={leadId} can={can} onChanged={refresh} /></Modal>}
    </>
  );
}

function Body({ text }: { text: string }) {
  const [open, setOpen] = useState(false);
  const long = text.length > 180 || text.split('\n').length > 3;
  return (
    <>
      <p className={cx('mt-0.5 text-sm break-words whitespace-pre-line text-body', long && !open && 'line-clamp-3')}>{text}</p>
      {long && <button type="button" className="inline-flex min-h-8 items-center text-xs font-medium text-brand-ink hover:underline max-sm:min-h-11" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? 'Show less' : 'Show more'}</button>}
    </>
  );
}

/**
 * The people on one lead: what each did, in figures, and one timeline of everyone's work or one person's.
 * An admin can change who works it. A manager reads the work of their own people, and nothing here says that others exist.
 */
export default function PeopleView({ leadId, team, canShare, onShare, onChanged }: { leadId: number; team: PeoplePage; canShare?: boolean; onShare: () => void; onChanged: () => void }) {
  const { user } = useAuth();
  const admin = user!.role === 'admin';
  const catalog = useLabels();
  const confirm = useConfirm();
  const { busy, run } = useAction();
  const [params, setParams] = useSearchParams();
  const [dialog, setDialog] = useState<{ kind: 'project' | 'labels' | 'remove' | 'work'; p: PersonCard } | 'stop' | 'add' | null>(null);
  const shared = admin ? Boolean(team.shared) : true;
  const edit = team.can_edit && shared;
  const list = [...team.people].sort((a, b) => Number(b.status === 'active') - Number(a.status === 'active') || Number(Boolean(b.main)) - Number(Boolean(a.main)) || a.name.localeCompare(b.name));
  const known = [...list.map((p) => ({ id: p.user_id, name: p.name })), ...team.earlier.map((p) => ({ id: p.user_id, name: p.name }))];
  const person = known.find((p) => p.id === Number(params.get('person')))?.id ?? null;
  const pick = (id: number | null) => setParams((cur) => { const n = new URLSearchParams(cur); if (id) n.set('person', String(id)); else n.delete('person'); return n; }, { replace: true });
  // Colours follow the user id, so they stay the same when someone is closed or removed.
  const order = [...team.people, ...team.earlier].map((p) => p.user_id).sort((a, b) => a - b);
  const colorOf = (id: number | null) => { const i = id == null ? -1 : order.indexOf(id); return i < 0 ? 'slate' : COLORS[i % COLORS.length]; };
  const active = list.filter((p) => p.status === 'active');
  const history = useRef<HTMLDivElement>(null);
  // On a phone the history is below the cards, so a tapped card brings it into view.
  const pickCard = (id: number) => {
    pick(person === id ? null : id);
    if (person !== id && window.matchMedia('(max-width: 767px)').matches) requestAnimationFrame(() => history.current?.scrollIntoView({ block: 'start', behavior: prefersReducedMotion() ? 'auto' : 'smooth' }));
  };
  const done = () => { setDialog(null); onChanged(); };
  const patch = async (p: PersonCard, body: object, text: string) => { if (await run(() => api.patch(`/leads/${leadId}/people/${p.user_id}`, body), text)) onChanged(); };
  const close = async (p: PersonCard) => {
    if (await confirm({ title: `Close ${p.name}'s part? They see "Do not contact" on this lead. The others go on.`, confirmLabel: 'Close part', danger: true })) await patch(p, { status: 'closed' }, 'Part closed');
  };
  // People who no longer work the lead come first: their visits are the ones that need someone.
  const workFrom = (p: PersonCard) => [...known.filter((x) => !active.some((a) => a.user_id === x.id)), ...active.map((a) => ({ id: a.user_id, name: a.name }))].filter((x) => x.id !== p.user_id);
  const actionsFor = (p: PersonCard): Actions => ({
    onWork: workFrom(p).length ? () => setDialog({ kind: 'work', p }) : undefined,
    onProject: () => setDialog({ kind: 'project', p }), onLabels: () => setDialog({ kind: 'labels', p }), onRemove: () => setDialog({ kind: 'remove', p }),
    onMain: () => void patch(p, { main: true }, `${p.name} is the main person`), onClose: () => void close(p), onOpen: () => void patch(p, { status: 'active' }, 'Part opened again'),
  });
  const undoStop = async () => {
    if (await confirm({ title: 'Undo Stop everyone? The people who were stopped can work this lead again.', confirmLabel: 'Undo stop' }) && await run(() => api.post(`/leads/${leadId}/stop`, { on: false }), 'The lead is open again')) onChanged();
  };
  const s = team.safety;
  const room = (team.max_people ?? 0) - active.length;
  const totals = [...team.people, ...team.earlier].reduce((t, p) => ({ calls: t.calls + p.calls, talk: t.talk + p.talk_seconds }), { calls: 0, talk: 0 });
  const free = s?.next_free_at && toDate(s.next_free_at).getTime() > Date.now() ? s.next_free_at : null;
  const safety = !s || !shared ? '' : [
    s.daily_limit ? `${s.calls_today} of ${s.daily_limit} calls used today` : `${s.calls_today} ${s.calls_today === 1 ? 'call' : 'calls'} today`,
    team.lead.stopped ? '' : free ? `queue offers it again ${istDay(toDate(free).getTime()) === istDay(Date.now()) ? 'at' : 'tomorrow at'} ${timeOnly(free)}` : 'free to call now',
  ].filter(Boolean).join(', ');

  return (
    <div className="space-y-4">
      {team.lead.stopped && admin && <Notice>Everyone is stopped. Nobody can call or message this customer.</Notice>}
      <section aria-label="People on this lead">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
          <div className="min-w-0">
            <h2 className="text-xl font-bold tracking-[-0.01em] text-ink">{admin ? `${people(list.length)} on this lead` : 'Your team on this lead'}</h2>
            <p className="text-[13px] text-muted">{[admin && list.length > 1 ? `${totals.calls} calls, ${minutes(totals.talk)} talk time` : '', safety].filter(Boolean).join(' · ')}</p>
          </div>
          {admin && (
            <div className="flex flex-wrap gap-2">
              {!shared && canShare && <Button onClick={onShare}><UserPlus size={16} />Share with more people</Button>}
              {edit && team.sharing_on && !team.lead.stopped && team.lead.stage !== 'Booked' && <Button disabled={room < 1} title={room < 1 ? `At most ${team.max_people} people can work one lead` : undefined} onClick={() => setDialog('add')}><UserPlus size={16} />Add people</Button>}
              {edit && (team.lead.stopped
                ? <Button busy={busy} onClick={undoStop}>Undo stop</Button>
                : <Button className="text-danger-ink!" onClick={() => setDialog('stop')}><CircleStop size={16} />Stop everyone</Button>)}
            </div>
          )}
        </div>
        {!list.length && <Card><Empty title="Nobody has this lead" art="people">Assign it to one person, or share it with several.</Empty></Card>}
        <ul className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
          {list.map((p) => (
            <PersonTile key={p.user_id} p={p} color={colorOf(p.user_id)} admin={admin} picked={person === p.user_id} shared={shared}
              only={p.status === 'active' && active.length === 1} actions={edit ? actionsFor(p) : null} catalog={catalog} onPick={() => pickCard(p.user_id)} />
          ))}
        </ul>
      </section>

      <div ref={history} className="scroll-mt-20"><Card>
        <CardHeader tone="muted" icon={<History size={16} />} title="What happened" hint="Calls, recordings, notes, visits and changes, newest first" />
        {known.length > 1 && (
          <div className="px-4 pb-3">
            <div className="snap-row gap-1.5! max-sm:-mx-4 max-sm:scroll-px-4 max-sm:px-4" role="group" aria-label="Whose work to show">
              <Chip pressed={person == null} icon={<Users size={14} />} onClick={() => pick(null)}>Everyone</Chip>
              {known.map((p) => (
                <Chip key={p.id} pressed={person === p.id} onClick={() => pick(p.id)}>{p.name}{team.earlier.some((e) => e.user_id === p.id) ? ' (earlier)' : ''}</Chip>
              ))}
            </div>
          </div>
        )}
        <WorkTimeline key={person ?? 'all'} leadId={leadId} person={person} colorOf={colorOf} onChanged={onChanged} />
      </Card></div>

      {dialog === 'stop' && <StopDialog leadId={leadId} name={team.lead.name} onClose={() => setDialog(null)} onDone={done} />}
      {dialog === 'add' && <ShareDialog add leadIds={[leadId]} room={room} onClose={() => setDialog(null)} onDone={done} />}
      {dialog && typeof dialog === 'object' && dialog.kind === 'project' && <ProjectDialog leadId={leadId} p={dialog.p} onClose={() => setDialog(null)} onDone={done} />}
      {dialog && typeof dialog === 'object' && dialog.kind === 'remove' && <RemoveDialog leadId={leadId} p={dialog.p} others={active.filter((o) => o.user_id !== dialog.p.user_id)} onClose={() => setDialog(null)} onDone={done} />}
      {dialog && typeof dialog === 'object' && dialog.kind === 'work' && <WorkDialog leadId={leadId} p={dialog.p} others={workFrom(dialog.p)} onClose={() => setDialog(null)} onDone={done} />}
      {dialog && typeof dialog === 'object' && dialog.kind === 'labels' && <LabelModal title={`Labels for ${dialog.p.name}`} leadId={leadId} labels={dialog.p.labels} who={{ person_id: dialog.p.user_id }} onClose={() => setDialog(null)} onSaved={done} />}
    </div>
  );
}
