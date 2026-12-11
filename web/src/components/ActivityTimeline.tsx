import {
  Bot, CalendarCheck, CheckCircle2, ClipboardList, FileText, IndianRupee, MessageCircle, Mic, Phone, PhoneCall, Search, ShieldAlert, Sparkles, StickyNote,
  ArrowRightLeft, Clock3,
} from 'lucide-react';
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { Button, Chip, Empty, Input, cx } from './ui.tsx';
import { dateTime, dueLabel, timeOnly, timeUntil } from '../lib/format.ts';
import { LABEL_COLORS } from './Labels.tsx';

/** One entry of a lead's history, as the server sends it. */
export type TimelineEntry = { id: number; type: string; title: string; body?: string; created_at: string; actor?: string | null };

const TZ = 'Asia/Kolkata';
const toDate = (s: string) => new Date(s.includes('T') ? s : `${s.replace(' ', 'T')}Z`);
/** The India calendar day, as YYYY-MM-DD. */
const istDay = (ms: number) => new Date(ms).toLocaleDateString('en-CA', { timeZone: TZ });

function dayHeading(s: string) {
  const at = toDate(s).getTime();
  const day = istDay(at);
  if (day === istDay(Date.now())) return 'Today';
  if (day === istDay(Date.now() - 86400000)) return 'Yesterday';
  const sameYear = day.slice(0, 4) === istDay(Date.now()).slice(0, 4);
  return new Date(at).toLocaleDateString('en-IN', { timeZone: TZ, day: 'numeric', month: 'short', ...(sameYear ? {} : { year: 'numeric' }) });
}

/** Icon and colour for each kind of event. Colours come from the theme tokens, so every theme and dark mode work. */
const KINDS: Record<string, { icon: ReactNode; tone: string }> = {
  call: { icon: <Phone size={15} />, tone: 'bg-brand-soft text-brand-ink' },
  phone_call: { icon: <PhoneCall size={15} />, tone: 'bg-brand-soft text-brand-ink' },
  recording: { icon: <Mic size={15} />, tone: 'bg-brand-soft text-brand-ink' },
  ai_call: { icon: <Sparkles size={15} />, tone: 'bg-brand-soft text-brand-ink' },
  whatsapp: { icon: <MessageCircle size={15} />, tone: 'bg-wa-soft text-wa' },
  bot: { icon: <Bot size={15} />, tone: 'bg-wa-soft text-wa' },
  automation: { icon: <Bot size={15} />, tone: 'bg-wa-soft text-wa' },
  note: { icon: <StickyNote size={15} />, tone: 'bg-warn-soft text-warn-ink' },
  manager_note: { icon: <StickyNote size={15} />, tone: 'bg-warn-soft text-warn-ink' },
  visit: { icon: <CalendarCheck size={15} />, tone: 'bg-ok-soft text-ok-ink' },
  task: { icon: <ClipboardList size={15} />, tone: 'bg-surface-2 text-ink' },
  stage: { icon: <ArrowRightLeft size={15} />, tone: 'bg-surface-2 text-ink' },
  assign: { icon: <ArrowRightLeft size={15} />, tone: 'bg-surface-2 text-ink' },
  payment: { icon: <IndianRupee size={15} />, tone: 'bg-ok-soft text-ok-ink' },
  document: { icon: <FileText size={15} />, tone: 'bg-surface-2 text-ink' },
  approval: { icon: <CheckCircle2 size={15} />, tone: 'bg-surface-2 text-ink' },
  compliance: { icon: <ShieldAlert size={15} />, tone: 'bg-danger-soft text-danger-ink' },
};

/** Groups for the filter chips. "Changes" takes every other type: stage, assignment, documents, payments and so on. */
const GROUPS: { value: string; label: string; types: string[] }[] = [
  { value: 'call', label: 'Calls', types: ['call', 'phone_call', 'recording', 'ai_call'] },
  { value: 'whatsapp', label: 'Messages', types: ['whatsapp', 'bot', 'automation'] },
  { value: 'note', label: 'Notes', types: ['note', 'manager_note'] },
  { value: 'visit', label: 'Visits', types: ['visit'] },
  { value: 'task', label: 'Follow-ups', types: ['task'] },
  { value: 'change', label: 'Changes', types: [] },
];
const groupOf = (type: string) => GROUPS.find((g) => g.types.includes(type))?.value ?? 'change';
/** Events that count as talking to the customer, for the "no contact" marker. */
const CONTACT = new Set(['call', 'phone_call', 'whatsapp', 'visit']);
const GAP_DAYS = 7;

/** Turns stored titles into plain sentences where the wording is certain. Anything else is shown as written. */
function sentence(e: TimelineEntry, chip = false): { text: string; byline: boolean } {
  const who = e.actor ?? null;
  // With the coloured "by name" chip, the chip is the only place the name appears.
  if (chip) {
    const logged = /^Call: (.+)$/.exec(e.title);
    if (logged) return { text: `Logged a call: ${logged[1]}`, byline: false };
    if (e.title === 'Note added') return { text: 'Added a note', byline: false };
    return { text: e.title, byline: false };
  }
  const stage = /^Stage: (.+?) → (.+)$/.exec(e.title);
  if (stage) return { text: `${who ?? 'Someone'} moved this lead from ${stage[1]} to ${stage[2]}`, byline: false };
  const stageOnly = /^Stage: (.+)$/.exec(e.title);
  if (stageOnly) return { text: `${who ?? 'Someone'} moved this lead to ${stageOnly[1]}`, byline: false };
  const call = /^Call: (.+)$/.exec(e.title);
  if (call) return { text: `${who ?? 'Someone'} logged a call: ${call[1]}`, byline: false };
  if (e.title === 'Note added') return { text: `${who ?? 'Someone'} added a note`, byline: false };
  return { text: e.title, byline: Boolean(who) };
}

/**
 * A comment someone wrote: a typed note, a manager note, or a call with words in it. Automatic notes
 * ("Labels updated", "Called despite warning" and so on) are not comments, the same rule the server uses.
 */
const isComment = (e: TimelineEntry) => Boolean(e.actor) && Boolean((e.body ?? '').trim())
  && (e.type === 'call' || e.type === 'manager_note' || (e.type === 'note' && e.title === 'Note added'));
/** Colours for the "by name" chips, given out in order, so the first five writers always differ. */
const WRITER_COLORS = ['teal', 'violet', 'amber', 'green', 'slate'];

const dayGap = (a: string, b: string) => Math.floor((toDate(a).getTime() - toDate(b).getTime()) / 86400000);

function Entry({ e, fresh, index, writerColor }: { e: TimelineEntry; fresh: boolean; index: number; writerColor: string | null }) {
  const [open, setOpen] = useState(false);
  const kind = KINDS[e.type] ?? { icon: <FileText size={15} />, tone: 'bg-surface-2 text-ink' };
  const chip = Boolean(writerColor);
  const s = sentence(e, chip);
  const body = e.body ?? '';
  const long = body.length > 140 || body.split('\n').length > 3;
  return (
    <li className={cx('flex gap-3 px-4 py-2.5', fresh ? 'pop' : 'page-in')} style={fresh ? undefined : { animationDelay: `${Math.min(index, 8) * 30}ms` }}>
      <span className={cx('mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-full', kind.tone)} aria-hidden="true">{kind.icon}</span>
      <div className="min-w-0 flex-1">
        <p className="flex flex-wrap justify-between gap-x-3 text-sm">
          <span className="font-medium text-ink">
            {s.text}
            {chip && <span className={cx('ml-1.5 inline-block rounded-full px-1.5 py-px align-middle text-[11px] font-semibold whitespace-nowrap', LABEL_COLORS[writerColor!])}>by {e.actor}</span>}
          </span>
          <time className="text-xs text-muted" dateTime={e.created_at} title={dateTime(e.created_at)}>{timeOnly(e.created_at)}</time>
        </p>
        {body && <p className={cx('text-sm break-words whitespace-pre-line', long && !open && 'line-clamp-3')}>{body}</p>}
        {long && (
          <button type="button" className="-my-1 inline-flex min-h-10 items-center text-xs font-medium text-brand-ink hover:underline" aria-expanded={open} onClick={() => setOpen(!open)}>
            {open ? 'Show less' : 'Show more'}
          </button>
        )}
        {s.byline && <p className="text-xs text-muted">by {e.actor}</p>}
      </div>
    </li>
  );
}

/** The pinned card: the next follow-up or site visit that is still open. */
function NextStep({ tasks, visits, readOnly, canCall, onCall, onDone, leadId }: {
  tasks: any[]; visits: any[]; readOnly: boolean; canCall: boolean; onCall: () => void; onDone: (taskId: number) => void; leadId: number;
}) {
  const open = tasks.filter((t) => !t.completed_at).sort((a, b) => toDate(a.due_at).getTime() - toDate(b.due_at).getTime())[0];
  const visit = visits
    .filter((v) => ['Scheduled', 'Confirmed'].includes(v.status))
    .sort((a, b) => toDate(a.scheduled_at).getTime() - toDate(b.scheduled_at).getTime())[0];
  if (!open && !visit) return null;
  // Whichever comes first is the one to do next.
  const useVisit = visit && (!open || toDate(visit.scheduled_at).getTime() < toDate(open.due_at).getTime());
  const when = useVisit ? timeUntil(visit.scheduled_at) : dueLabel(open.due_at);
  const toneClass = when.tone === 'danger' ? 'text-danger-ink' : when.tone === 'warn' ? 'text-warn-ink' : 'text-muted';
  return (
    <div className="mx-4 mb-3 rounded-xl border border-brand/30 bg-brand-soft/50 px-3.5 py-3" aria-label="Next step">
      <p className="flex items-center gap-1.5 text-xs font-semibold tracking-wide text-brand-ink uppercase"><Clock3 size={13} />Next step</p>
      <p className="mt-0.5 text-sm font-medium text-ink">
        {useVisit ? `Site visit${visit.project_name ? ` at ${visit.project_name}` : ''}${visit.status === 'Confirmed' ? ' (confirmed)' : ''}` : open.type}
        <span className={cx('ml-2 text-[13px] font-normal', toneClass)}>{when.text}</span>
      </p>
      {!useVisit && open.notes && <p className="text-[13px] text-muted">{open.notes}</p>}
      {!readOnly && (
        <div className="mt-2 flex flex-wrap gap-2">
          {canCall && <Button size="sm" onClick={onCall}><Phone size={15} />Call</Button>}
          <Link to={`/inbox/${leadId}`}><Button size="sm" variant="whatsapp"><MessageCircle size={15} />WhatsApp</Button></Link>
          {!useVisit && <Button size="sm" onClick={() => onDone(open.id)}><CheckCircle2 size={15} />Mark done</Button>}
        </div>
      )}
    </div>
  );
}

/**
 * One timeline for a lead: next step, filter chips, search, entries grouped by day.
 * The note boxes stay in the page above it, so adding a note is still one tap.
 */
export function ActivityTimeline({ timeline, tasks, visits, leadId, readOnly, canCall, onCall, onDone }: {
  timeline: TimelineEntry[]; tasks: any[]; visits: any[]; leadId: number; readOnly: boolean; canCall: boolean; onCall: () => void; onDone: (taskId: number) => void;
}) {
  const [kind, setKind] = useState('');
  const [q, setQ] = useState('');

  // Entries that arrive after the first load ease in with a pop. The first load rises in order.
  const seen = useRef<Set<number> | null>(null);
  const [fresh, setFresh] = useState<Set<number>>(new Set());
  useEffect(() => {
    const ids = new Set(timeline.map((t) => t.id));
    if (seen.current) {
      const added = timeline.filter((t) => !seen.current!.has(t.id)).map((t) => t.id);
      if (added.length) setFresh(new Set(added));
    }
    seen.current = ids;
  }, [timeline]);

  const needle = q.trim().toLowerCase();
  const shown = useMemo(() => timeline.filter((a) => (
    (!kind || groupOf(a.type) === kind)
    && (!needle || `${a.title} ${a.body ?? ''} ${a.actor ?? ''}`.toLowerCase().includes(needle))
  )), [timeline, kind, needle]);

  const filtering = Boolean(kind || needle);
  // When two or more people commented in the last 7 days, each comment gets a coloured "by name" tag.
  const weekAgo = Date.now() - 7 * 86400000;
  const weekWriters = [...new Set(timeline.filter((t) => isComment(t) && toDate(t.created_at).getTime() >= weekAgo).map((t) => t.actor!))];
  const markWriter = weekWriters.length >= 2;
  // Colours by order of appearance: this week's writers first, then anyone who commented earlier.
  const writerIndex = new Map<string, number>();
  for (const name of [...weekWriters, ...timeline.filter(isComment).map((t) => t.actor!)]) if (!writerIndex.has(name)) writerIndex.set(name, writerIndex.size);
  const colorOf = (e: TimelineEntry) => (markWriter && isComment(e) ? WRITER_COLORS[writerIndex.get(e.actor!)! % WRITER_COLORS.length] : null);
  // Rows are in newest-first order. A day heading is added whenever the day changes, and a gap marker when two contacts are far apart.
  const rows: ReactNode[] = [];
  let lastDay = '';
  let lastContact: string | null = null; // The newer contact seen so far while walking down the list.
  const latestContact = timeline.find((t) => CONTACT.has(t.type));
  const sinceLatest = latestContact ? dayGap(new Date().toISOString(), latestContact.created_at) : null;
  if (!filtering && sinceLatest !== null && sinceLatest >= GAP_DAYS) {
    rows.push(<li key="gap-now" className="px-4 py-2"><GapNote days={sinceLatest} text="No contact for" tail="since the last call, message or visit" /></li>);
  }
  shown.forEach((e, i) => {
    const day = istDay(toDate(e.created_at).getTime());
    if (day !== lastDay) {
      lastDay = day;
      rows.push(<li key={`d-${day}`} className="sticky top-0 z-[1] border-y border-line bg-surface-2 px-4 py-1 text-xs font-semibold text-muted first:border-t-0">{dayHeading(e.created_at)}</li>);
    }
    if (!filtering && CONTACT.has(e.type)) {
      if (lastContact) {
        const gap = dayGap(lastContact, e.created_at);
        if (gap >= GAP_DAYS) rows.push(<li key={`gap-${e.id}`} className="px-4 py-2"><GapNote days={gap} text="No contact for" tail="before this" /></li>);
      }
      lastContact = e.created_at;
    }
    rows.push(<Entry key={e.id} e={e} fresh={fresh.has(e.id)} index={i} writerColor={colorOf(e)} />);
  });

  return (
    <>
      <NextStep tasks={tasks} visits={visits} readOnly={readOnly} canCall={canCall} onCall={onCall} onDone={onDone} leadId={leadId} />
      <div className="border-t border-line px-4 pt-3">
        <div className="relative">
          <Search size={15} className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-muted" aria-hidden="true" />
          <Input aria-label="Search this history" placeholder="Search this history" className="pl-9" value={q} onChange={(e) => setQ(e.target.value)} />
        </div>
        <div className="snap-row mt-2 flex gap-1.5 overflow-x-auto pb-2" role="group" aria-label="Show activity">
          <Chip pressed={kind === ''} count={timeline.length} onClick={() => setKind('')}>All</Chip>
          {GROUPS.map((g) => ({ g, n: timeline.filter((a) => groupOf(a.type) === g.value).length })).filter((x) => x.n).map(({ g, n }) => (
            <Chip key={g.value} pressed={kind === g.value} count={n} onClick={() => setKind(kind === g.value ? '' : g.value)}>{g.label}</Chip>
          ))}
        </div>
      </div>
      {shown.length === 0 ? (
        <div className="border-t border-line">
          <Empty title={filtering ? 'Nothing matches' : 'No activity yet'} art={filtering ? 'search' : 'inbox'}>
            {filtering ? 'Try another word or choose All.' : 'Calls, messages, notes and visits will show up here.'}
          </Empty>
        </div>
      ) : (
        <ol className="border-t border-line">{rows}</ol>
      )}
    </>
  );
}

function GapNote({ days, text, tail }: { days: number; text: string; tail: string }) {
  return (
    <p className="flex items-center gap-2 text-xs text-muted">
      <span className="h-px flex-1 bg-line" aria-hidden="true" />
      <span>{text} {days} {days === 1 ? 'day' : 'days'} {tail}</span>
      <span className="h-px flex-1 bg-line" aria-hidden="true" />
    </p>
  );
}
