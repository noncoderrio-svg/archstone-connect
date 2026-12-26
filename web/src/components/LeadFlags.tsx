/**
 * Warning tags on a lead (repeat enquiry, possible duplicate, several people working it), who is working it right now,
 * and the check before a call. Everything here is worked out by the server from what is already stored.
 */
import { CopyPlus, PhoneCall, Repeat, Users } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { api, useApi } from '../lib/api.ts';
import { ago, prettyPhone } from '../lib/format.ts';
import { LABEL_COLORS } from './Labels.tsx';
import { Modal, cx, useConfirm, useToast } from './ui.tsx';

export interface TeamPerson { id: number; name: string; last_at: string; is_owner: boolean; role: '' | 'owner' | 'pre-sales'; called_at: string | null; commented_at: string | null }
export interface LeadFlagsData { enquiries: number; duplicate_ids: number[]; callers: TeamPerson[] }
export interface LivePerson { name: string; mode: 'viewing' | 'calling' }

/** The words and colour of the "people working this lead" tag, or null when only one person (or nobody) worked it. */
export function teamTag(f?: LeadFlagsData | null) {
  if (!f || f.callers.length < 2) return null;
  const allCalled = f.callers.every((p) => p.called_at);
  return {
    text: allCalled ? `Called by ${f.callers.length} people` : `${f.callers.length} people working this lead`,
    color: f.callers.some((p) => !p.is_owner) ? 'red' : 'slate',
  };
}

function Tag({ color, icon, children, onClick, title }: { color: string; icon: ReactNode; children: ReactNode; onClick?: () => void; title?: string }) {
  const cls = cx('inline-flex items-center gap-1 rounded-full px-1.5 py-px text-[11px] font-medium whitespace-nowrap', LABEL_COLORS[color]);
  if (!onClick) return <span className={cls} title={title}>{icon}{children}</span>;
  return (
    <button type="button" data-no-open className={cx(cls, 'relative cursor-pointer underline-offset-2 after:absolute after:-inset-x-1 after:-inset-y-3 hover:underline')} title={title}
      onClick={(e) => { e.preventDefault(); e.stopPropagation(); onClick(); }}>{icon}{children}</button>
  );
}

/** The small tags beside a lead's labels. Tapping them is optional; the detail page opens who and when. */
export function FlagChips({ flags, onTeam, onDuplicate }: { flags?: LeadFlagsData | null; onTeam?: () => void; onDuplicate?: () => void }) {
  if (!flags) return null;
  const team = teamTag(flags);
  return (
    <>
      {flags.enquiries > 1 && <Tag color="amber" icon={<Repeat size={11} />} title="The customer enquired more than once">Enquired {flags.enquiries}×</Tag>}
      {flags.duplicate_ids.length > 0 && <Tag color="violet" icon={<CopyPlus size={11} />} onClick={onDuplicate} title="Another lead has the same email, a matching name or the same number history">Possible duplicate</Tag>}
      {team && <Tag color={team.color} icon={<Users size={11} />} onClick={onTeam} title="Different staff called or commented in the last 7 days">{team.text}</Tag>}
    </>
  );
}

/** A dot with a still halo: red for on a call, amber for has it open. */
function LiveMark({ calling }: { calling: boolean }) {
  return <span className={cx('dot-halo mx-0.5 inline-flex size-2 shrink-0 rounded-full bg-current', calling ? 'text-danger' : 'text-warn')} aria-hidden="true" />;
}

/** A dot and name on a list row someone else is working right now. */
export function LiveDot({ live }: { live?: LivePerson[] }) {
  if (!live?.length) return null;
  const first = live[0];
  const calling = first.mode === 'calling';
  return (
    <span className={cx('inline-flex items-center gap-1 text-[11px] font-medium', calling ? 'text-danger-ink' : 'text-warn-ink')}
      title={live.map((p) => `${p.name} ${p.mode === 'calling' ? 'is on a call' : 'has it open'}`).join(', ')}>
      <LiveMark calling={calling} />
      {first.name}{calling ? ' on a call' : ' has it open'}{live.length > 1 ? ` +${live.length - 1}` : ''}
    </span>
  );
}

/** The banner on a lead page while someone else has it open or is on a call with it. */
export function LiveBanner({ live, together }: { live?: LivePerson[]; /** Several people are meant to work it: those who only look share one line. */ together?: boolean }) {
  if (!live?.length) return null;
  const looking = together ? live.filter((p) => p.mode !== 'calling').map((p) => p.name) : [];
  const rows = looking.length > 1
    ? [...live.filter((p) => p.mode === 'calling').map((p) => ({ name: p.name, calling: true, many: false })), { name: `${looking.slice(0, -1).join(', ')} and ${looking[looking.length - 1]}`, calling: false, many: true }]
    : live.map((p) => ({ name: p.name, calling: p.mode === 'calling', many: false }));
  return (
    <div className="mb-3 space-y-1.5" role="status">
      {rows.map((p) => (
        <p key={p.name} className={cx('flex items-center gap-2 rounded-2xl px-3.5 py-2.5 text-sm font-medium',
          p.calling ? 'bg-danger-soft text-danger-ink' : 'bg-warn-soft text-warn-ink')}>
          <LiveMark calling={p.calling} />
          <span>{p.calling ? `${p.name} is on a call with this lead now` : `${p.name} ${p.many ? 'have' : 'has'} this lead open`}</span>
        </p>
      ))}
    </div>
  );
}

const who = (p: { name: string; role: string }) => (p.role ? `${p.name} (${p.role})` : p.name);

/** Who called or commented in the last 7 days, and when. */
export function TeamModal({ flags, onClose }: { flags: LeadFlagsData; onClose: () => void }) {
  return (
    <Modal title="Who worked this lead this week" onClose={onClose}>
      <p className="text-sm text-muted">Everyone who called or wrote a comment in the last 7 days.</p>
      <ul className="mt-2 divide-y divide-line">
        {flags.callers.map((p) => (
          <li key={p.id} className="flex items-start justify-between gap-3 py-2 text-sm">
            <span className="font-medium text-ink">{who(p)}</span>
            <span className="text-right text-[13px] text-muted">
              {p.called_at && <span className="block">Called · {ago(p.called_at)}</span>}
              {p.commented_at && <span className="block">Commented · {ago(p.commented_at)}</span>}
            </span>
          </li>
        ))}
      </ul>
    </Modal>
  );
}

/** The other leads that may be the same person. Numbers stay hidden for roles that hide them. */
export function DuplicateModal({ leadId, leads, canMerge, onClose }: { leadId: number; leads: any[]; canMerge: boolean; onClose: () => void }) {
  return (
    <Modal title="Possible duplicate" onClose={onClose}>
      <p className="text-sm text-muted">These leads have the same email, the same or a very similar full name, or the same number history. They may be the same customer.</p>
      <ul className="mt-2 divide-y divide-line">
        {leads.map((l) => (
          <li key={l.id} className="py-2 text-sm">
            <Link to={`/leads/${l.id}`} onClick={onClose} className="font-medium text-brand-ink hover:underline">{l.name}</Link>
            <span className="block text-[13px] text-muted">{prettyPhone(l.phone)} · {l.stage} · {l.owner_name ?? 'Unassigned'}</span>
          </li>
        ))}
      </ul>
      <p className="mt-3 text-sm"><Link to={`/leads/duplicates?lead=${leadId}`} onClick={onClose} className="font-medium text-brand-ink hover:underline">{canMerge ? 'Open Duplicates to merge them' : 'Open Duplicates'}</Link></p>
    </Modal>
  );
}

/**
 * Before a call: if someone else called this lead in the last 30 minutes, is on a call with it now, or the lead
 * belongs to someone else, ask "Call anyway?". Only warns. The "Called despite warning" note for managers is left
 * only once the call has really started, so a call that fails (another call's result not saved, do not contact)
 * leaves no note. A second tap while the check is still running is ignored, and `busy` is true for the whole time.
 *
 * `callLead(leadId, place)` runs the check, then `place()` (which starts the call and throws if it cannot).
 * Resolves to true when the call was placed.
 */
export function useCallCheck() {
  const confirm = useConfirm();
  const toast = useToast();
  const [busy, setBusy] = useState(false);
  const inFlight = useRef(false);
  const callLead = useCallback(async (leadId: number, place: () => Promise<unknown>, options: { dialer?: boolean } = {}) => {
    if (inFlight.current) return false;
    inFlight.current = true;
    setBusy(true);
    try {
      let warning: string | null = null;
      try {
        warning = (await api.get<{ warning: string | null }>(`/leads/${leadId}/recent-callers${options.dialer ? '?dialer=1' : ''}`)).warning;
      } catch {
        warning = null; // A failed check never stops a call.
      }
      if (warning) {
        const ok = await confirm({
          title: 'Call anyway?',
          body: <p className="text-[15px] font-medium text-ink"><PhoneCall size={15} className="mr-1.5 inline text-danger-ink" />{warning}</p>,
          confirmLabel: 'Call anyway',
          danger: true,
        });
        if (!ok) return false;
      }
      try {
        await place();
      } catch (e) {
        toast((e as Error).message, true);
        return false;
      }
      if (warning) void api.post(`/leads/${leadId}/call-anyway`, { dialer: Boolean(options.dialer) }).catch(() => undefined);
      return true;
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }, [confirm, toast]);
  return { busy, callLead };
}

/**
 * Tells the server this person has the lead open (or is on a call with it) every 20 seconds while the page is in view,
 * and that they left when the page closes or goes to the background. A call in progress keeps going while hidden.
 */
export function usePresence(leadId: number, calling: boolean): LivePerson[] | null {
  // Who else is here: re-read whenever the server says someone arrived, left or started a call.
  const { data } = useApi<{ live: Record<string, LivePerson[]> }>(`/leads-live?ids=${leadId}`, ['presence']);
  const mode = useRef(calling ? 'calling' : 'viewing');
  mode.current = calling ? 'calling' : 'viewing';

  const beat = useCallback(async () => {
    try { await api.post(`/leads/${leadId}/presence`, { mode: mode.current }); } catch { /* Not important enough to show an error. */ }
  }, [leadId]);

  useEffect(() => { void beat(); }, [beat, calling]);

  useEffect(() => {
    const leave = () => {
      void fetch(`/api/leads/${leadId}/presence`, { method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ mode: 'leave' }) }).catch(() => undefined);
    };
    const timer = setInterval(() => { if (document.visibilityState === 'visible' || mode.current === 'calling') void beat(); }, 20_000);
    const onVisible = () => {
      if (document.visibilityState === 'visible') void beat();
      else if (mode.current !== 'calling') leave();
    };
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('pagehide', leave);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('pagehide', leave);
      leave();
    };
  }, [leadId, beat]);

  return data ? data.live[leadId] ?? [] : null;
}
