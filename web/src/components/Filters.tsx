import { CalendarDays, Check, ChevronDown, RotateCcw, Search, SlidersHorizontal, X } from 'lucide-react';
import { useEffect, useId, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type ReactNode } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Button, cx } from './ui.tsx';

// ---------- Dates ----------
export const DATE_PRESETS: [string, string][] = [
  ['today', 'Today'], ['yesterday', 'Yesterday'], ['last_7', 'Last 7 days'], ['last_30', 'Last 30 days'],
  ['last_90', 'Last 90 days'], ['this_month', 'This month'], ['last_month', 'Last month'],
];
export const FUTURE_PRESETS: [string, string][] = [['tomorrow', 'Tomorrow'], ['next_7', 'Next 7 days']];

const IST = 5.5 * 3600000;
const DAY = 86400000;

/** The office works on Indian days, so "today" must not shift with a phone's time zone. */
function istToday() {
  const now = new Date(Date.now() + IST);
  return { y: now.getUTCFullYear(), m: now.getUTCMonth(), d: now.getUTCDate() };
}
const istStart = (y: number, m: number, d: number) => Date.UTC(y, m, d) - IST;

export function dateBounds(preset: string, from = '', to = ''): { from?: string; to?: string } {
  if (!preset) return {};
  const { y, m, d } = istToday();
  const today = istStart(y, m, d);
  const range = (start: number, end: number) => ({ from: new Date(start).toISOString(), to: new Date(end - 1).toISOString() });
  switch (preset) {
    case 'today': return range(today, today + DAY);
    case 'yesterday': return range(today - DAY, today);
    case 'tomorrow': return range(today + DAY, today + 2 * DAY);
    case 'next_7': return range(today, today + 7 * DAY);
    case 'last_7': return range(today - 6 * DAY, today + DAY);
    case 'last_30': return range(today - 29 * DAY, today + DAY);
    case 'last_90': return range(today - 89 * DAY, today + DAY);
    case 'this_month': return range(istStart(y, m, 1), istStart(y, m + 1, 1));
    case 'last_month': return range(istStart(y, m - 1, 1), istStart(y, m, 1));
    case 'custom': {
      const parse = (v: string) => { const [a, b, c] = v.split('-').map(Number); return istStart(a, b - 1, c); };
      return {
        ...(from ? { from: new Date(parse(from)).toISOString() } : {}),
        ...(to ? { to: new Date(parse(to) + DAY - 1).toISOString() } : {}),
      };
    }
    default: return {};
  }
}

const toTime = (value: string) => new Date(/[zZ]|[+-]\d\d:?\d\d$/.test(value) ? value : `${value.replace(' ', 'T')}Z`).getTime();

// ---------- State ----------
/** Filters live in the address, so Back, refresh and shared links keep them. */
export function useFilters<K extends string>(keys: readonly K[], options: { prefix?: string; defaults?: Partial<Record<K, string>> } = {}) {
  const [params, setParams] = useSearchParams();
  const { prefix = '', defaults = {} as Partial<Record<K, string>> } = options;
  const f = Object.fromEntries(keys.map((k) => [k, params.get(prefix + k) ?? defaults[k] ?? ''])) as Record<K, string>;

  const set = (patch: Partial<Record<K, string>>) => setParams((current) => {
    const next = new URLSearchParams(current);
    for (const [k, v] of Object.entries(patch) as [K, string][]) {
      if (v && v !== defaults[k]) next.set(prefix + k, v);
      else next.delete(prefix + k);
    }
    return next;
  }, { replace: true });

  // `opts.keep` leaves those keys in the address. Anything else passed in (such as a click event) means no options.
  const clear = (opts?: { keep?: K[] } | unknown) => setParams((current) => {
    const kept = opts && typeof opts === 'object' && Array.isArray((opts as { keep?: K[] }).keep) ? (opts as { keep: K[] }).keep : [];
    const next = new URLSearchParams(current);
    for (const k of keys) if (k !== 'sort' && !kept.includes(k)) next.delete(prefix + k);
    return next;
  }, { replace: true });

  const ignored = new Set(['from', 'to', 'sort']);
  const activeCount = keys.filter((k) => !ignored.has(k) && f[k] && f[k] !== defaults[k]).length;
  return { f, set, clear, activeCount };
}

export interface FilterSpec<T> {
  search?: (row: T) => unknown[];
  match?: Record<string, (row: T) => unknown>;
  date?: (row: T) => string | null | undefined;
  test?: (row: T) => boolean;
  sort?: Record<string, (a: T, b: T) => number>;
}

/** For lists the browser already holds in full. Long lists are filtered by the server instead. */
export function filterRows<T>(rows: T[] | undefined, f: Record<string, string>, spec: FilterSpec<T>): T[] {
  let out = rows ?? [];
  const words = (f.q ?? '').trim().toLowerCase();
  if (words && spec.search) out = out.filter((r) => spec.search!(r).join(' ').toLowerCase().includes(words));
  for (const [key, read] of Object.entries(spec.match ?? {})) {
    if (f[key]) out = out.filter((r) => String(read(r) ?? '') === f[key]);
  }
  if (f.date && spec.date) {
    const { from, to } = dateBounds(f.date, f.from, f.to);
    const start = from ? toTime(from) : -Infinity;
    const end = to ? toTime(to) : Infinity;
    out = out.filter((r) => {
      const value = spec.date!(r);
      if (!value) return false;
      const time = toTime(value);
      return time >= start && time <= end;
    });
  }
  if (spec.test) out = out.filter(spec.test);
  const sorter = f.sort ? spec.sort?.[f.sort] : undefined;
  return sorter ? [...out].sort(sorter) : out;
}

export const optionsFrom = <T,>(rows: T[] | undefined, read: (row: T) => unknown): Option[] =>
  [...new Set((rows ?? []).map(read).filter(Boolean).map(String))].sort().map((value) => ({ value, label: value }));

export const toOptions = (values: readonly string[]): Option[] => values.map((value) => ({ value, label: value }));

// ---------- Pieces ----------
export interface Option { value: string; label: string; count?: number }

function useDropdown() {
  const [open, setOpen] = useState(false);
  const [alignRight, setAlignRight] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const outside = (e: MouseEvent) => { if (!box.current?.contains(e.target as Node)) setOpen(false); };
    const escape = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', outside);
    document.addEventListener('keydown', escape);
    return () => { document.removeEventListener('mousedown', outside); document.removeEventListener('keydown', escape); };
  }, [open]);
  const toggle = () => {
    // A menu opened near the right edge would run off a phone screen.
    setAlignRight((box.current?.getBoundingClientRect().left ?? 0) + 256 > window.innerWidth);
    setOpen((v) => !v);
  };
  // Arrow keys walk through the choices; Enter and Space pick the one in focus (they are real buttons and boxes).
  const keys = (e: ReactKeyboardEvent) => {
    if (!open || (e.key !== 'ArrowDown' && e.key !== 'ArrowUp')) return;
    if ((e.target as HTMLElement).matches('input[type="date"], input[type="range"]')) return;
    const items = Array.from(box.current?.querySelectorAll<HTMLElement>('[role="option"], label input[type="checkbox"]') ?? []);
    if (!items.length) return;
    e.preventDefault();
    const at = items.indexOf(document.activeElement as HTMLElement);
    const next = e.key === 'ArrowDown' ? (at + 1) % items.length : (at <= 0 ? items.length - 1 : at - 1);
    items[next].focus();
  };
  return { open, setOpen, toggle, box, alignRight, keys };
}

/** Behind a phone sheet: a tap outside closes it. Not shown on wide screens, where the list floats. */
function Scrim({ onClose }: { onClose: () => void }) {
  return <div aria-hidden="true" onMouseDown={onClose} className="fade-in fixed inset-0 z-40 bg-black/40 sm:hidden" />;
}

/** The title and close button at the top of a phone sheet. */
function SheetHead({ label, onClose }: { label: string; onClose: () => void }) {
  return (
    <div className="mb-1 flex items-center justify-between px-2 sm:hidden">
      <span className="text-sm font-semibold text-ink">{label}</span>
      <button type="button" aria-label={`Close ${label}`} onClick={onClose} className="grid size-11 place-items-center rounded-xl text-muted hover:bg-surface-2 hover:text-ink"><X size={18} /></button>
    </div>
  );
}

function PillButton({ label, value, active, open, onClick, onClear, icon, quiet }: { label: string; value?: string; active: boolean; open: boolean; onClick: () => void; onClear?: () => void; icon?: ReactNode; quiet?: boolean }) {
  // A filter that is not in use shows only its name, so the ones in use stand out. Screen readers still hear "Project: All".
  const showValue = value && !quiet;
  return (
    <span className={cx('filter-pill inline-flex h-9 items-center rounded-full border text-[13px] transition-colors duration-150 max-sm:h-11', active ? 'border-brand/30 bg-brand-soft text-brand-ink' : 'border-line bg-surface text-body hover:border-brand/40 hover:bg-surface-2', open && !active && 'border-brand/50 bg-surface-2')}>
      <button type="button" aria-haspopup="listbox" aria-expanded={open} aria-label={value ? `${label}: ${value}` : label} onClick={onClick} className={cx('flex h-full items-center gap-1.5 rounded-full pl-3 whitespace-nowrap', active && onClear ? 'pr-1' : 'pr-2.5')}>
        {icon}
        <span className={active || !showValue ? undefined : 'text-muted'}>{label}{showValue ? ':' : ''}</span>
        {showValue && <span className="max-w-36 truncate font-semibold">{value}</span>}
        {!(active && onClear) && <ChevronDown size={14} className={cx('text-muted transition-transform duration-150 motion-reduce:transition-none', open && 'rotate-180')} />}
      </button>
      {active && onClear && (
        <button type="button" aria-label={`Clear ${label}`} onClick={onClear} className="mr-1 flex size-7 items-center justify-center rounded-full hover:bg-black/8 max-sm:size-10 dark:hover:bg-white/10"><X size={14} /></button>
      )}
    </span>
  );
}

// On a phone, menus rise from the bottom like a sheet, within reach of the thumb and never cut off.
const PANEL = 'fade-in absolute top-full z-30 mt-1.5 w-60 max-w-[calc(100vw-2rem)] rounded-2xl border border-line bg-surface p-1.5 shadow-[var(--shadow-pop)] max-sm:fixed max-sm:inset-x-3 max-sm:top-auto max-sm:bottom-[calc(var(--tabbar-h)+0.75rem)] max-sm:z-50 max-sm:mt-0 max-sm:w-auto max-sm:max-w-none max-sm:rounded-2xl max-sm:p-2 max-sm:shadow-2xl';

/** One choice from a list. */
export function FilterPill({ label, value, options, onChange, all = 'All', clearable = true }: { label: string; value: string; options: Option[]; onChange: (value: string) => void; all?: string; clearable?: boolean }) {
  const d = useDropdown();
  const [find, setFind] = useState('');
  const chosen = options.find((o) => o.value === value);
  const shown = options.filter((o) => o.label.toLowerCase().includes(find.toLowerCase()));
  const pick = (v: string) => { onChange(v); d.setOpen(false); setFind(''); };
  return (
    <div ref={d.box} onKeyDown={d.keys} className="relative">
      <PillButton label={label} value={chosen?.label ?? (clearable ? value || all : undefined)} active={clearable && Boolean(value)} quiet={clearable && !value && all === 'All'} open={d.open} onClick={d.toggle} onClear={clearable ? () => onChange('') : undefined} />
      {d.open && <Scrim onClose={() => d.setOpen(false)} />}
      {d.open && (
        <div role="listbox" aria-label={label} className={cx(PANEL, d.alignRight ? 'right-0' : 'left-0')}>
          <SheetHead label={label} onClose={() => d.setOpen(false)} />
          {options.length > 8 && <input autoFocus aria-label={`Find ${label}`} placeholder="Find…" value={find} onChange={(e) => setFind(e.target.value)} className="mb-1 h-9 w-full rounded-xl border border-line bg-surface px-2.5 text-[13px] max-sm:h-11 text-ink focus:border-brand focus:outline-none" />}
          <div className="scroll-thin max-h-64 overflow-y-auto">
            {clearable && <Choice selected={!value} onClick={() => pick('')}>{all}</Choice>}
            {shown.map((o) => <Choice key={o.value} selected={o.value === value} count={o.count} onClick={() => pick(o.value)}>{o.label}</Choice>)}
            {!shown.length && <p className="px-2 py-2 text-[13px] text-muted">Nothing found</p>}
          </div>
        </div>
      )}
    </div>
  );
}

function Choice({ selected, count, onClick, children }: { selected: boolean; count?: number; onClick: () => void; children: ReactNode }) {
  return (
    <button type="button" role="option" aria-selected={selected} onClick={onClick} className={cx('flex min-h-9 w-full items-center gap-2 rounded-xl px-2.5 py-1 text-left text-[13px] max-sm:min-h-11 max-sm:text-sm', selected ? 'bg-brand-soft font-medium text-brand-ink' : 'text-body hover:bg-surface-2')}>
      <span className="min-w-0 flex-1 truncate">{children}</span>
      {count != null && <span className="text-xs text-muted tabular-nums">{count}</span>}
      {selected && <Check size={14} />}
    </button>
  );
}

/** Several choices at once, applied together. */
export function MultiPill({ label, value, options, onChange, all = 'All' }: { label: string; value: string; options: Option[]; onChange: (value: string) => void; all?: string }) {
  const d = useDropdown();
  const applied = value ? value.split(',') : [];
  const [draft, setDraft] = useState(applied);
  useEffect(() => { if (d.open) setDraft(applied); }, [d.open]);
  const flip = (v: string) => setDraft((x) => (x.includes(v) ? x.filter((i) => i !== v) : [...x, v]));
  const text = applied.length === 1 ? options.find((o) => o.value === applied[0])?.label : applied.length ? `${applied.length} selected` : all;
  return (
    <div ref={d.box} onKeyDown={d.keys} className="relative">
      <PillButton label={label} value={text} active={applied.length > 0} quiet={!applied.length && all === 'All'} open={d.open} onClick={d.toggle} onClear={() => onChange('')} />
      {d.open && <Scrim onClose={() => d.setOpen(false)} />}
      {d.open && (
        <div aria-label={label} className={cx(PANEL, d.alignRight ? 'right-0' : 'left-0')}>
          <SheetHead label={label} onClose={() => d.setOpen(false)} />
          {options.map((o) => (
            <label key={o.value} className="flex min-h-9 cursor-pointer items-center gap-2 rounded-xl px-2.5 text-[13px] text-body hover:bg-surface-2 max-sm:min-h-11 max-sm:text-sm">
              <input type="checkbox" className="accent-[var(--brand)]" checked={draft.includes(o.value)} onChange={() => flip(o.value)} />{o.label}
            </label>
          ))}
          <div className="mt-1 flex justify-between border-t border-line px-1 pt-1.5">
            <Button size="sm" variant="ghost" onClick={() => setDraft([])}>Clear</Button>
            <Button size="sm" variant="primary" onClick={() => { onChange(draft.join(',')); d.setOpen(false); }}>Apply</Button>
          </div>
        </div>
      )}
    </div>
  );
}

/** Date presets plus a custom range. */
export function DatePill({ label = 'Date', preset, from, to, onChange, extra = [] }: { label?: string; preset: string; from: string; to: string; onChange: (preset: string, from: string, to: string) => void; extra?: [string, string][] }) {
  const d = useDropdown();
  const [range, setRange] = useState({ from, to });
  useEffect(() => { if (d.open) setRange({ from, to }); }, [d.open]);
  const presets = [...extra, ...DATE_PRESETS];
  const short = (v: string) => (v ? new Date(`${v}T00:00:00`).toLocaleDateString('en-IN', { day: 'numeric', month: 'short' }) : '…');
  const value = preset === 'custom' ? `${short(from)} to ${short(to)}` : presets.find(([k]) => k === preset)?.[1] ?? 'All time';
  const pick = (k: string) => { onChange(k, '', ''); d.setOpen(false); };
  return (
    <div ref={d.box} onKeyDown={d.keys} className="relative">
      <PillButton label={label} value={value} active={Boolean(preset)} open={d.open} onClick={d.toggle} onClear={() => onChange('', '', '')} icon={<CalendarDays size={14} />} />
      {d.open && <Scrim onClose={() => d.setOpen(false)} />}
      {d.open && (
        <div role="listbox" aria-label={label} className={cx(PANEL, d.alignRight ? 'right-0' : 'left-0')}>
          <SheetHead label={label} onClose={() => d.setOpen(false)} />
          <Choice selected={!preset} onClick={() => pick('')}>All time</Choice>
          {presets.map(([k, text]) => <Choice key={k} selected={preset === k} onClick={() => pick(k)}>{text}</Choice>)}
          <div className="mt-1 space-y-1.5 border-t border-line px-1 pt-2">
            <p className="text-xs font-medium text-muted">Custom range</p>
            <div className="grid grid-cols-2 gap-1.5">
              <input type="date" aria-label="From date" value={range.from} max={range.to || undefined} onChange={(e) => setRange({ ...range, from: e.target.value })} className="h-9 min-w-0 rounded-lg border border-line bg-surface px-1 text-xs text-ink max-sm:h-11" />
              <input type="date" aria-label="To date" value={range.to} min={range.from || undefined} onChange={(e) => setRange({ ...range, to: e.target.value })} className="h-9 min-w-0 rounded-lg border border-line bg-surface px-1 text-xs text-ink max-sm:h-11" />
            </div>
            <Button size="sm" variant="primary" className="w-full" disabled={!range.from && !range.to} onClick={() => { onChange('custom', range.from, range.to); d.setOpen(false); }}>Apply range</Button>
          </div>
        </div>
      )}
    </div>
  );
}

/** A slider for an upper limit, such as maximum budget. */
export function RangePill({ label, value, min, max, step, format, onChange }: { label: string; value: string; min: number; max: number; step: number; format: (v: number) => string; onChange: (value: string) => void }) {
  const d = useDropdown();
  const [draft, setDraft] = useState(Number(value) || max);
  useEffect(() => { if (d.open) setDraft(Number(value) || max); }, [d.open]);
  return (
    <div ref={d.box} onKeyDown={d.keys} className="relative">
      <PillButton label={label} value={value ? format(Number(value)) : 'Any'} active={Boolean(value)} quiet={!value} open={d.open} onClick={d.toggle} onClear={() => onChange('')} />
      {d.open && <Scrim onClose={() => d.setOpen(false)} />}
      {d.open && (
        <div className={cx(PANEL, 'p-3', d.alignRight ? 'right-0' : 'left-0')}>
          <SheetHead label={label} onClose={() => d.setOpen(false)} />
          <p className="text-center text-sm font-semibold text-ink tabular-nums">Up to {format(draft)}</p>
          <input type="range" aria-label={label} min={min} max={max} step={step} value={draft} onChange={(e) => setDraft(Number(e.target.value))} className="mt-2 w-full accent-[var(--accent)]" />
          <div className="flex justify-between text-xs text-muted tabular-nums"><span>{format(min)}</span><span>{format(max)}</span></div>
          <Button size="sm" variant="primary" className="mt-2 w-full" onClick={() => { onChange(draft >= max ? '' : String(draft)); d.setOpen(false); }}>Apply</Button>
        </div>
      )}
    </div>
  );
}

export function SearchBox({ value, onChange, placeholder = 'Search', label }: { value: string; onChange: (value: string) => void; placeholder?: string; label?: string }) {
  const [text, setText] = useState(value);
  useEffect(() => setText(value), [value]);
  useEffect(() => {
    if (text === value) return;
    const t = setTimeout(() => onChange(text), 250);
    return () => clearTimeout(t);
  }, [text]);
  return (
    <div className="relative min-w-0 flex-1 max-sm:basis-40 sm:min-w-44 sm:max-w-64">
      <Search size={15} className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-muted" aria-hidden="true" />
      <input aria-label={label ?? placeholder} placeholder={placeholder} value={text} onChange={(e) => setText(e.target.value)} className={cx('h-9 w-full rounded-full border border-line bg-surface pl-9 text-[13px] text-ellipsis text-ink transition-[border-color,box-shadow] duration-150 placeholder:text-muted focus:border-brand focus:ring-2 focus:ring-brand/15 focus:outline-none max-sm:h-11', text ? 'pr-9 max-sm:pr-11' : 'pr-3')} />
      {text && <button type="button" aria-label="Clear search" onClick={() => { setText(''); onChange(''); }} className="absolute top-1/2 right-1 flex size-7 -translate-y-1/2 items-center justify-center rounded-full text-muted hover:text-ink max-sm:size-10"><X size={14} /></button>}
    </div>
  );
}

/** A filter that is in use, shown as a chip below the bar. `inline` means its pill is already visible on a wide screen, so the chip shows on phones only. */
export interface ActiveFilter { key: string; label: string; value?: string; onClear: () => void; inline?: boolean }

/** A small named group of filters, for the "More filters" panel of a FilterBar. */
export function FilterGroup({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div role="group" aria-label={label} className="min-w-0">
      <p className="mb-1.5 text-xs font-medium text-muted">{label}</p>
      <div className="flex flex-wrap gap-2">{children}</div>
    </div>
  );
}

/**
 * Holds the filters for a list, with the result count and a reset.
 *   children   the everyday filters: always in view on a wide screen, behind "Filters" on a phone.
 *   quick      one-tap toggles that stay in view everywhere (a sideways row on phones).
 *   more       every other filter, one tap away in a panel. Put them in FilterGroup blocks.
 *   moreCount  how many filters inside `more` are in use.
 *   active     chips for the filters in use, each with its own clear button.
 *   end        controls at the right end of the chips row, such as "Save view".
 */
export function FilterBar({ search, children, activeCount = 0, onClear, shown, total, noun, trailing, quick, more, moreCount = 0, active, end }: {
  search?: ReactNode; children?: ReactNode; activeCount?: number; onClear?: () => void; shown?: number; total?: number; noun?: string; trailing?: ReactNode;
  quick?: ReactNode; more?: ReactNode; moreCount?: number; active?: ActiveFilter[]; end?: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const panel = useId();
  const chips = active ?? [];
  const wideChips = chips.some((c) => !c.inline);
  const count = shown != null && <span className="text-[13px] whitespace-nowrap text-muted tabular-nums" aria-live="polite">{total != null && total !== shown ? `${shown} of ${total}` : shown}{noun ? ` ${noun}` : ''}</span>;
  const reset = activeCount > 0 && onClear && (
    <button type="button" onClick={onClear} className="press flex h-9 items-center gap-1 rounded-full px-2.5 text-[13px] font-medium text-brand-ink hover:bg-brand-soft max-sm:h-11"><RotateCcw size={13} />{active ? 'Clear all' : 'Reset'}</button>
  );
  const toggle = (n: number, className: string) => (
    <button type="button" aria-expanded={open} aria-controls={panel} onClick={() => setOpen((v) => !v)}
      className={cx('press h-9 shrink-0 items-center gap-1.5 rounded-full border px-3 text-[13px] transition-colors duration-150 max-sm:h-11', open ? 'border-brand/50 bg-surface-2 text-ink' : n ? 'border-brand/30 bg-brand-soft font-medium text-brand-ink' : 'border-line bg-surface text-body hover:border-brand/40 hover:bg-surface-2', className)}>
      <SlidersHorizontal size={14} />{more ? <><span className="sm:hidden">Filters</span><span className="max-sm:hidden">More filters</span></> : 'Filters'}
      {n > 0 && <span className="grid h-5 min-w-5 place-items-center rounded-full bg-brand-ink px-1 text-[11px] font-semibold text-surface tabular-nums">{n}</span>}
    </button>
  );
  return (
    <div className="filter-bar relative z-20 mb-3">
      <div className="flex flex-wrap items-center gap-2">
        {search}
        {/* On a phone the pills stay folded away, so the list is still visible. */}
        {(children || more) && toggle(active ? chips.length : activeCount, 'flex sm:hidden')}
        {quick && <div role="group" aria-label="Quick filters" className="contents max-sm:order-last max-sm:-mx-4 max-sm:flex max-sm:basis-[calc(100%+2rem)] max-sm:gap-2 max-sm:overflow-x-auto max-sm:px-4 max-sm:[scrollbar-width:none]">{quick}</div>}
        {children && <div className={cx('contents', !open && 'max-sm:hidden')}>{children}</div>}
        {more && toggle(moreCount, 'hidden sm:flex')}
        {!active && (
          <span className="ml-auto flex items-center gap-2 empty:hidden">{count}{reset}{trailing}</span>
        )}
        {active && trailing}
      </div>
      {more && open && (
        <div id={panel} className="page-in mt-2 rounded-2xl border border-line bg-surface p-4 max-sm:p-3.5">
          <div className="grid gap-x-6 gap-y-4 sm:grid-cols-2 xl:grid-cols-3">{more}</div>
          <div className="mt-2 flex items-center justify-end gap-2">
            {reset}
            <Button size="sm" onClick={() => setOpen(false)}>{shown != null ? `Show ${shown} ${noun ?? 'results'}` : 'Done'}</Button>
          </div>
        </div>
      )}
      {active && (chips.length > 0 || end) && (
        <div className={cx('page-in mt-2 flex items-center gap-1.5 max-sm:-mx-4 max-sm:overflow-x-auto max-sm:px-4 max-sm:[scrollbar-width:none] max-sm:*:shrink-0 sm:flex-wrap', !wideChips && !end && 'sm:hidden')}>
          {chips.map((c) => (
            <span key={c.key} className={cx('inline-flex h-8 items-center rounded-full bg-brand-soft pl-3 text-[13px] text-brand-ink max-sm:h-11', c.inline && 'sm:hidden')}>
              <span className="max-w-56 truncate">{c.label}{c.value && <>: <b className="font-semibold">{c.value}</b></>}</span>
              <button type="button" aria-label={`Clear ${c.label}`} onClick={c.onClear} className="grid size-8 place-items-center rounded-full hover:bg-black/8 max-sm:size-11 dark:hover:bg-white/10"><X size={13} /></button>
            </span>
          ))}
          {reset}
          {end}
        </div>
      )}
    </div>
  );
}

/** Stage or status tabs with counts. `className` replaces the space below the row. */
export function CountTabs({ tabs, value, onChange, label, className = 'mb-3' }: { tabs: Option[]; value: string; onChange: (value: string) => void; label: string; className?: string }) {
  const anyOn = tabs.some((t) => t.value === value);
  // One tab is in the Tab order; the arrow keys, Home and End move between the others.
  const keys = (e: ReactKeyboardEvent<HTMLDivElement>) => {
    if (!['ArrowRight', 'ArrowLeft', 'Home', 'End'].includes(e.key)) return;
    const all = Array.from(e.currentTarget.querySelectorAll<HTMLElement>('[role="tab"]'));
    if (!all.length) return;
    const at = all.indexOf(document.activeElement as HTMLElement);
    const next = e.key === 'Home' ? 0 : e.key === 'End' ? all.length - 1 : e.key === 'ArrowRight' ? (at + 1) % all.length : (at <= 0 ? all.length - 1 : at - 1);
    e.preventDefault();
    all[next].focus();
  };
  return (
    <div role="tablist" aria-label={label} onKeyDown={keys} className={cx('flex gap-1 overflow-x-auto p-0.5 pr-6 [mask-image:linear-gradient(90deg,#000_calc(100%-1.75rem),transparent)] [scrollbar-width:none]', className)}>
      {tabs.map((t, i) => {
        const on = t.value === value;
        return (
          <button key={t.value} type="button" role="tab" aria-selected={on} tabIndex={on || (!anyOn && i === 0) ? 0 : -1} onClick={() => onChange(t.value)}
            className={cx('press flex h-9 shrink-0 items-center gap-1.5 rounded-full px-3 text-[13px] whitespace-nowrap transition-colors duration-150 max-sm:h-11', on ? 'bg-brand-soft font-semibold text-brand-ink ring-1 ring-brand/30' : 'text-body hover:bg-surface-2 hover:text-ink')}>
            {t.label}
            {t.count != null && <span className={cx('text-xs tabular-nums', on ? 'font-semibold' : 'text-muted')}>{t.count}</span>}
          </button>
        );
      })}
    </div>
  );
}
