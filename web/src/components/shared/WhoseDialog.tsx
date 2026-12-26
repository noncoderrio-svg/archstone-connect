import { ChevronRight, ShieldCheck } from 'lucide-react';
import { Avatar, Badge, Modal, cx } from '../ui.tsx';
import type { PartChoice, Who } from './types.ts';

/** "Whose part?" One tap on a person answers it. */
export default function WhoseDialog({ title, people, first, none, allowClosed, onDone }: {
  title: string; people: PartChoice[]; first?: number | null; none?: string; allowClosed?: boolean; onDone: (who: Who | null) => void;
}) {
  const open = (p: PartChoice) => allowClosed || p.status === 'active';
  const rows = [...people].sort((a, b) => Number(b.user_id === first) - Number(a.user_id === first) || Number(open(b)) - Number(open(a)));
  const row = 'flex min-h-14 w-full items-center gap-3 rounded-2xl px-3 py-2 text-left';
  return (
    <Modal title={title} onClose={() => onDone(null)}>
      <p className="mb-2 text-sm text-muted">{people.some(open) ? 'Only this person\'s work changes.' : 'Every part of this lead is closed. Open one again first.'}</p>
      <ul className="-mx-3 space-y-0.5">
        {rows.map((p) => (
          <li key={p.user_id}>
            <button type="button" disabled={!open(p)} onClick={() => onDone({ person_id: p.user_id, part: p })} className={cx(row, open(p) ? 'hover:bg-surface-2' : 'opacity-60')}>
              <Avatar name={p.name} />
              <span className="min-w-0 flex-1">
                <span className="block truncate text-[15px] font-semibold text-ink">{p.name}</span>
                <span className="block truncate text-[13px] text-muted">{[p.stage, p.project?.name].filter(Boolean).join(' · ')}</span>
              </span>
              {p.status === 'active' ? <ChevronRight size={18} className="shrink-0 text-muted" aria-hidden="true" /> : <Badge>Closed</Badge>}
            </button>
          </li>
        ))}
        {none && (
          <li>
            <button type="button" onClick={() => onDone({})} className={cx(row, 'hover:bg-surface-2')}>
              <span className="grid size-9 shrink-0 place-items-center rounded-full bg-surface-2 text-muted"><ShieldCheck size={17} aria-hidden="true" /></span>
              <span className="min-w-0 flex-1 text-[15px] font-semibold text-ink">{none}</span>
              <ChevronRight size={18} className="shrink-0 text-muted" aria-hidden="true" />
            </button>
          </li>
        )}
      </ul>
    </Modal>
  );
}
