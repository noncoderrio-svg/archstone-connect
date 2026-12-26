import { useMemo, useState } from 'react';
import { ROLE_LABELS } from '../../../../shared/domain.ts';
import { useApi } from '../../lib/api.ts';
import { SearchBox } from '../Filters.tsx';
import { Avatar, Select, SelectField, cx } from '../ui.tsx';
import type { PersonOption } from './types.ts';

/** A ticked person and the project they work. No project means the server picks: their own project, or the lead's. */
export interface Pick { user_id: number; project_id: number | null }

/** Tick people, each with their own project. Used to share leads and for routing rules. */
export function PersonPicker({ people, picks, onChange, max, autoLabel, startWithDefault }: {
  people: PersonOption[]; picks: Pick[]; onChange: (next: Pick[]) => void;
  /** How many may be ticked. Left out: no limit. */
  max?: number;
  /** What "no project chosen" means here. */
  autoLabel: string;
  /** One lead: tick a person with their usual project already chosen. */
  startWithDefault?: boolean;
}) {
  const { data } = useApi<{ projects: { id: number; name: string }[] }>('/projects');
  const [q, setQ] = useState('');
  // Ticking must not move a row, so the order is set once: people on duty first, then by name.
  const sorted = useMemo(() => [...people].sort((a, b) => Number(b.on_duty) - Number(a.on_duty) || a.name.localeCompare(b.name)), [people]);
  const words = q.trim().toLowerCase();
  const rows = sorted.filter((p) => !words || p.name.toLowerCase().includes(words) || p.projects.some((x) => x.name.toLowerCase().includes(words)));
  const full = max != null && picks.length >= max;
  const flip = (p: PersonOption) => onChange(picks.some((x) => x.user_id === p.id)
    ? picks.filter((x) => x.user_id !== p.id)
    : [...picks, { user_id: p.id, project_id: startWithDefault ? p.default_project_id : null }]);
  return (
    <div>
      {people.length > 7 && <div className="mb-2 [&>div]:max-w-none"><SearchBox label="Search people" placeholder="Search a name or project" value={q} onChange={setQ} /></div>}
      {!rows.length && <p className="py-4 text-center text-sm text-muted">{people.length ? 'Nobody matches.' : 'There is nobody else to add.'}</p>}
      <ul className="divide-y divide-line rounded-2xl border border-line">
        {rows.map((p) => {
          const pick = picks.find((x) => x.user_id === p.id);
          const off = !pick && full;
          const theirs = new Set(p.projects.map((x) => x.id));
          const others = (data?.projects ?? []).filter((x) => !theirs.has(x.id));
          return (
            <li key={p.id} className={cx('flex flex-wrap items-center gap-x-3 px-3', pick && 'bg-surface-2 first:rounded-t-2xl last:rounded-b-2xl')}>
              <label className={cx('flex min-h-14 min-w-0 flex-1 basis-56 items-center gap-3 py-2', off ? 'cursor-not-allowed opacity-50' : 'cursor-pointer')}>
                <input type="checkbox" className="size-[18px] shrink-0 accent-[var(--brand)]" checked={Boolean(pick)} disabled={off} onChange={() => flip(p)} />
                <Avatar name={p.name} />
                <span className="min-w-0">
                  <span className="block truncate text-[15px] font-semibold text-ink">{p.name}</span>
                  <span className="block truncate text-[13px] text-muted">{ROLE_LABELS[p.role as keyof typeof ROLE_LABELS] ?? p.role} · {p.on_duty ? 'On duty' : 'Off duty'} · {p.open_leads} open</span>
                </span>
              </label>
              {pick && (
                <Select aria-label={`Project for ${p.name}`} className="w-52 max-sm:mb-2.5 max-sm:w-full" value={pick.project_id ?? ''}
                  onChange={(e) => onChange(picks.map((x) => (x.user_id === p.id ? { ...x, project_id: e.target.value ? Number(e.target.value) : null } : x)))}>
                  <option value="">{autoLabel}</option>
                  {!!p.projects.length && <optgroup label="Their projects">{p.projects.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}</optgroup>}
                  {!!others.length && <optgroup label="Other projects">{others.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}</optgroup>}
                </Select>
              )}
            </li>
          );
        })}
      </ul>
    </div>
  );
}

/** Who answers the customer's WhatsApp. */
export function MainPicker({ people, picks, value, onChange, auto }: { people: PersonOption[]; picks: Pick[]; value: number | null; onChange: (id: number | null) => void; auto: string }) {
  return (
    <SelectField label="Main person" hint="Answers this customer on WhatsApp." value={value ?? ''} onChange={(e) => onChange(e.target.value ? Number(e.target.value) : null)}>
      <option value="">{auto}</option>
      {picks.map((p) => <option key={p.user_id} value={p.user_id}>{people.find((x) => x.id === p.user_id)?.name}</option>)}
    </SelectField>
  );
}
