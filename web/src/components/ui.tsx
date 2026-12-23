/*
 * Archstone Connect shared UI. Every screen builds from these, so a change here shows everywhere.
 *
 * Premium layer (2026-12), all props optional and backward compatible:
 *   Accent                      tone names: 'brand' | 'ok' | 'info' | 'violet' | 'gold' | 'warn' | 'danger' | 'muted'
 *   IconChip({ icon, tone, size, solid })   coloured square holding an icon.  <IconChip icon={<Users size={18} />} tone="info" />
 *   SectionIcon                 the same as IconChip, named for section headers.
 *   Skyline({ variant, className })         decorative city skyline with lit windows and a crane ('brand' on light cards, 'light' on dark or brand surfaces).
 *   PageHeader({ ..., icon, tone, band })   band = main screens: bigger icon and title, and the skyline when there are no actions beside it.
 *   Card({ ..., tone })         sets --t, --t-soft, --t-ink for its children. The card itself stays calm.
 *   CardHeader({ ..., tone })   tone of the icon.
 *   Stat({ ..., tone, variant: 'hero' })     big number, small quiet label. Only ok, warn, danger and 'alert' colour the icon; hero = brand tile.
 *   Menu({ ..., size, variant })  with children ("More") it looks like a quiet button with a small arrow. MenuItem takes hint and section.
 *   Badge({ tone: + 'info' | 'violet', dot })  soft pill; coloured tones show a dot unless they hold an icon or dot={false}.
 *   StatusDot / Ring / Progress accept every Accent tone.
 *   Empty({ art: + 'building' | 'keys' | 'phone' | 'chat' | 'files' })  friendly real-estate drawings.
 *   ToastTick                   the success tick used by toasts (also fine inline after a save).
 *   toneClass(tone)             the CSS class that sets --t, --t-soft, --t-ink for your own markup.
 * CSS classes (styles.css): brand-grad (gradient fill), text-grad (gradient text), tone-<accent>, icon-chip, card-accent,
 *   pattern-arch (line pattern for dark surfaces), press (tap squeeze), dot-halo, stat-hero, nav-active.
 */
import { ArrowDownRight, ArrowRight, ArrowUpRight, Check, ChevronDown, ChevronLeft, Ellipsis, Eye, EyeOff, Flame, LoaderCircle, RotateCw, Snowflake, Sun, TriangleAlert, X } from 'lucide-react';
import {
  Children, Fragment, createContext, isValidElement, useContext, useEffect, useId, useLayoutEffect, useMemo, useRef, useState, useCallback,
  type ButtonHTMLAttributes, type CSSProperties, type HTMLAttributes, type InputHTMLAttributes, type KeyboardEvent as ReactKeyboardEvent, type MouseEventHandler,
  type ReactNode, type RefObject, type SelectHTMLAttributes, type TextareaHTMLAttributes,
} from 'react';
import { createPortal } from 'react-dom';
import { Link, useHref, useNavigate, useSearchParams } from 'react-router-dom';
import { initials } from '../lib/format.ts';
import { prefersReducedMotion } from '../lib/theme.ts';

const cx = (...c: (string | false | null | undefined)[]) => c.filter(Boolean).join(' ');
export { cx };

/** Accent tones for icons, chips, stats and charts. Every one works in all six colour themes and in dark mode. */
export type Accent = 'brand' | 'ok' | 'info' | 'violet' | 'gold' | 'warn' | 'danger' | 'muted';
type Tone = Accent;
const TONE_VAR: Record<Accent, string> = {
  brand: 'var(--brand)', ok: 'var(--ok)', warn: 'var(--warn)', danger: 'var(--danger)', muted: 'var(--muted)',
  info: 'var(--accent)', violet: 'var(--violet)', gold: 'var(--gold)',
};
/** The class that sets --t, --t-soft and --t-ink for a tone, for your own markup. */
export const toneClass = (tone: Accent = 'brand') => `tone-${tone}`;
const vars = (o: Record<string, string | number>) => o as CSSProperties;

// ---------- Buttons ----------
type Variant = 'primary' | 'secondary' | 'ghost' | 'danger' | 'whatsapp';
const VARIANTS: Record<Variant, string> = {
  primary: 'btn-primary bg-brand text-white hover:bg-brand-strong dark:text-slate-950',
  secondary: 'btn-secondary border border-line bg-surface-2 text-ink hover:bg-surface-3',
  ghost: 'text-body hover:bg-surface-2',
  danger: 'bg-danger-solid text-white hover:bg-[color-mix(in_srgb,var(--danger-solid)_86%,#000)]',
  whatsapp: 'bg-[var(--wa-solid)] text-white hover:bg-[color-mix(in_srgb,var(--wa-solid)_86%,#000)]',
};
const buttonClass = (variant: Variant, size: 'sm' | 'md', className?: string) => cx(
  'btn inline-flex items-center justify-center gap-1.5 rounded-[22px] font-medium whitespace-nowrap disabled:opacity-50',
  size === 'sm' ? 'h-9 px-3 text-[13px] max-sm:h-11 max-sm:px-3.5 pointer-coarse:h-11' : 'h-10 px-4 text-sm max-sm:h-11 pointer-coarse:h-11',
  VARIANTS[variant],
  className,
);

interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: Variant;
  size?: 'sm' | 'md';
  busy?: boolean;
}

/** The Archstone wordmark. "auto" follows light and dark mode, "light" is for dark backgrounds, "print" always prints dark. */
export function Logo({ variant = 'auto', className }: { variant?: 'auto' | 'light' | 'print'; className?: string }) {
  if (variant === 'light') return <img src="/logo-light.svg" alt="Archstone" className={cx('h-auto', className)} />;
  if (variant === 'print') return <img src="/logo.svg" alt="Archstone" className={cx('h-auto', className)} />;
  return (
    <>
      <img src="/logo.svg" alt="Archstone" className={cx('h-auto dark:hidden', className)} />
      <img src="/logo-light.svg" alt="" aria-hidden="true" className={cx('hidden h-auto dark:block', className)} />
    </>
  );
}

export function Button({ variant = 'secondary', size = 'md', busy, className, children, disabled, ...rest }: ButtonProps) {
  return (
    <button type="button" disabled={disabled || busy} aria-busy={busy || undefined} className={buttonClass(variant, size, className)} {...rest}>
      {busy && <LoaderCircle size={15} className="animate-spin" />}
      {children}
    </button>
  );
}

/** A link that looks like a button. Pass exactly one of `to` (inside the app) or `href` (a file or another site). */
export function LinkButton({ to, href, variant = 'secondary', size = 'md', className, children, target, rel, download, onClick }: {
  to?: string; href?: string; variant?: Variant; size?: 'sm' | 'md'; className?: string; children: ReactNode;
  target?: string; rel?: string; download?: boolean | string; onClick?: MouseEventHandler<HTMLAnchorElement>;
}) {
  const cls = buttonClass(variant, size, className);
  if (to !== undefined) return <Link to={to} className={cls} onClick={onClick}>{children}</Link>;
  return <a href={href} className={cls} target={target} rel={rel ?? (target === '_blank' ? 'noreferrer' : undefined)} download={download} onClick={onClick}>{children}</a>;
}

export function IconButton({ label, className, children, ...rest }: ButtonHTMLAttributes<HTMLButtonElement> & { label: string }) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      className={cx('press inline-flex size-10 items-center justify-center rounded-xl text-body hover:bg-surface-2 disabled:opacity-50 max-sm:size-11 pointer-coarse:size-11', className)}
      {...rest}
    >
      {children}
    </button>
  );
}

// ---------- Layout pieces ----------
const CARD = 'card rounded-2xl border bg-surface';

/** `tone` sets the tone colours for what is inside. The card itself stays one calm surface. */
export function Card({ className, children, id, to, tone }: { className?: string; children: ReactNode; id?: string; to?: string; tone?: Accent }) {
  const toned = tone && cx('card-accent', toneClass(tone));
  if (to !== undefined) return <Link id={id} to={to} className={cx(CARD, 'tile block', toned, className)}>{children}</Link>;
  return <section id={id} className={cx(CARD, toned, className)}>{children}</section>;
}

// ---------- Whole-card links ----------
// Tap anywhere on a card to open it. Clicks that land on an inner control (button, link, box, menu) or end a text selection are ignored.
const INNER_CONTROL = 'a, button, input, select, textarea, label, summary, [role="button"], [role="menuitem"], [role="checkbox"], [role="switch"], [role="tab"], [data-no-open]';

export interface CardLinkOptions {
  /** Where to go. With a URL, Ctrl, Cmd, Shift and middle click open a new tab. */
  to?: string;
  /** Used when there is no URL (opens a viewer, a panel, and so on). */
  onOpen?: () => void;
  /** Read out by screen readers, for example "Open lead Rahul Mehta". */
  label: string;
  /** Plain card: no link behaviour at all (for people who may not open it). */
  disabled?: boolean;
}

/**
 * Props that make a whole card or row open something. Spread them on the container and merge the class:
 *   const link = useCardLink({ to: `/leads/${id}`, label: `Open lead ${name}` });
 *   <div {...link} className={cx(link.className, 'p-4')}>...</div>
 * Mark any extra inner control with data-no-open. Returns {} when disabled or when there is nothing to open.
 */
export function useCardLink({ to, onOpen, label, disabled }: CardLinkOptions): HTMLAttributes<HTMLElement> {
  const navigate = useNavigate();
  const href = useHref(to ?? '.');
  if (disabled || (to === undefined && !onOpen)) return {};
  const go = (newTab: boolean) => {
    if (to === undefined) onOpen?.();
    else if (newTab) window.open(href, '_blank', 'noopener');
    else navigate(to);
  };
  const fromInner = (e: { target: EventTarget; currentTarget: HTMLElement }) => {
    // Menus, dialogs and sheets open in a portal outside the card, but React still passes their clicks up
    // to the card. A click that did not happen inside the card itself never opens it.
    if (!e.currentTarget.contains(e.target as Node)) return true;
    const hit = (e.target as Element).closest?.(INNER_CONTROL);
    return !!hit && hit !== e.currentTarget && e.currentTarget.contains(hit);
  };
  return {
    role: 'link',
    tabIndex: 0,
    'aria-label': label,
    className: 'card-link',
    onClick: (e) => {
      if (e.defaultPrevented || e.button !== 0 || fromInner(e)) return;
      const sel = window.getSelection();
      if (sel && !sel.isCollapsed && sel.toString().trim() && sel.anchorNode && e.currentTarget.contains(sel.anchorNode)) return; // The tap ended a text selection.
      go(to !== undefined && (e.ctrlKey || e.metaKey || e.shiftKey));
    },
    onMouseDown: (e) => { if (e.button === 1 && to !== undefined && !fromInner(e)) e.preventDefault(); }, // No auto-scroll circle on middle click.
    onAuxClick: (e) => { if (e.button === 1 && to !== undefined && !e.defaultPrevented && !fromInner(e)) { e.preventDefault(); go(true); } },
    onKeyDown: (e) => {
      if (e.target !== e.currentTarget || e.defaultPrevented) return; // Keys typed in an inner control stay with it.
      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); go(to !== undefined && (e.ctrlKey || e.metaKey)); }
    },
  };
}

/** The same thing as a wrapper: <CardLink to={`/leads/${id}`} label={`Open lead ${name}`} className="p-4">...</CardLink>. `as` picks the tag. */
export function CardLink({ as: Tag = 'div', className, children, id, ...opts }: CardLinkOptions & { as?: 'div' | 'li' | 'article' | 'section'; className?: string; children: ReactNode; id?: string }) {
  const link = useCardLink(opts);
  return <Tag id={id} {...link} className={cx(CARD, link.className, className)}>{children}</Tag>;
}

const CHIP_SIZE = { xs: 'size-7 rounded-lg', sm: 'size-8 rounded-[0.7rem]', md: 'size-10 rounded-xl', lg: 'size-12 rounded-2xl' } as const;

/** A coloured square that holds an icon. `solid` fills it with the tone, for the one icon that should stand out. */
export function IconChip({ icon, tone = 'brand', size = 'md', solid, className }: {
  icon: ReactNode; tone?: Accent; size?: keyof typeof CHIP_SIZE; solid?: boolean; className?: string;
}) {
  return <span aria-hidden="true" className={cx('icon-chip', solid && 'icon-chip-solid', toneClass(tone), CHIP_SIZE[size], className)}>{icon}</span>;
}
/** The same chip, named for the icon beside a section or page title. */
export const SectionIcon = IconChip;

// Buildings of the skyline: x, width, height (from the ground at y = 100), with a spire on the tall one.
const TOWERS: [number, number, number][] = [[4, 26, 40], [32, 22, 64], [56, 32, 52], [92, 24, 86], [118, 30, 50], [152, 20, 62], [174, 22, 44], [198, 38, 34]];
const WINDOWS = TOWERS.flatMap(([x, w, h], b) => {
  const out: [number, number, boolean][] = [];
  const cols = Math.max(1, Math.floor((w - 6) / 7));
  const rows = Math.max(1, Math.floor((h - 12) / 9));
  for (let r = 0; r < rows; r++) for (let c = 0; c < cols; c++) out.push([x + 4 + c * 7, 100 - h + 7 + r * 9, (r * 5 + c * 3 + b * 2) % 7 < 2]);
  return out;
});
const ROOFLINE = `M0 100${TOWERS.map(([x, w, h]) => `H${x}V${100 - h}H${x + w}V100`).join('')}H240`;

/**
 * A city skyline with lit windows, a crane and a low sun. Purely decorative and hidden from screen readers.
 * `brand` suits light cards (buildings in a brand tint); `light` suits dark menus, banners and the hero stat.
 * The roofline and the crane draw themselves once; nothing loops. Give it its own space: never put it behind text or buttons.
 */
export function Skyline({ variant = 'brand', className, sun = true }: { variant?: 'brand' | 'light'; className?: string; sun?: boolean }) {
  const light = variant === 'light';
  const body = light ? 'rgb(255 255 255 / 9%)' : 'color-mix(in srgb, var(--brand) 12%, transparent)';
  const back = light ? 'rgb(255 255 255 / 5%)' : 'color-mix(in srgb, var(--brand) 6%, transparent)';
  const edge = light ? 'rgb(255 255 255 / 30%)' : 'color-mix(in srgb, var(--brand) 38%, transparent)';
  const lit = light ? '#ffc46b' : 'var(--gold)';
  return (
    <svg viewBox="0 0 240 100" fill="none" aria-hidden="true" className={className} preserveAspectRatio="xMaxYMax meet">
      {sun && <circle cx="206" cy="30" r="15" fill={lit} opacity={light ? 0.4 : 0.28} />}
      {sun && <circle cx="206" cy="30" r="24" fill={lit} opacity={light ? 0.1 : 0.08} />}
      <path d="M14 100V70h18v-8h20v38M120 100V60h16v-6h18v46M180 100V66h26v34" fill={back} />
      <path className="fade-late" d={ROOFLINE} fill={body} />
      <path d="M104 14V5" stroke={edge} strokeWidth="1.5" strokeLinecap="round" />
      <g className="fade-late">
        {WINDOWS.map(([x, y, on], i) => <rect key={i} x={x} y={y} width="3" height="4" rx="0.6" fill={on ? lit : (light ? '#fff' : 'var(--brand)')} opacity={on ? (light ? 0.75 : 0.9) : 0.12} />)}
      </g>
      <path className="draw" d={ROOFLINE} pathLength={1} stroke={edge} strokeWidth="1" strokeLinejoin="round" />
      <path className="draw" d="M140 50V10M116 13h78M140 10l-20 3M140 10l50 3M180 13v14M176 27h8v5h-8z" pathLength={1} stroke={edge} strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" style={vars({ '--i': 3 })} />
    </svg>
  );
}

const MORE_LINK = 'group/more inline-flex min-h-8 shrink-0 items-center gap-1 rounded-lg px-1.5 text-[13px] font-medium text-brand-ink hover:bg-brand-soft max-sm:min-h-11';

export function CardHeader({ title, hint, action, icon, count, more, tone = 'brand' }: {
  title: string; hint?: string; action?: ReactNode; icon?: ReactNode; count?: number; more?: { to: string; label: string }; tone?: Accent;
}) {
  return (
    <div className="flex items-center justify-between gap-3 px-4 pt-4 pb-2.5">
      <div className="flex min-w-0 items-center gap-2.5">
        {icon && <IconChip icon={icon} tone={tone} size="sm" />}
        <div className="min-w-0">
          <h2 className="flex items-center gap-2 text-base font-semibold tracking-[-0.01em]">
            <span className="truncate">{title}</span>
            {count != null && <span className="num rounded-full bg-surface-2 px-1.5 py-px text-[11px] font-semibold text-body">{count}</span>}
          </h2>
          {hint && <p className="text-[13px] text-muted">{hint}</p>}
        </div>
      </div>
      {(action || more) && (
        <div className="flex shrink-0 items-center gap-1.5">
          {action}
          {more && <Link to={more.to} className={MORE_LINK}>{more.label}<ArrowRight size={14} className="tile-go group-hover/more:translate-x-0.5 group-hover/more:opacity-100" /></Link>}
        </div>
      )}
    </div>
  );
}

/** A plain heading between groups of cards. */
export function SectionHeader({ title, hint, action }: { title: string; hint?: string; action?: ReactNode }) {
  return (
    <div className="mt-6 mb-2 flex items-end justify-between gap-3 first:mt-0">
      <div className="min-w-0">
        <h2 className="text-base font-semibold tracking-[-0.01em]">{title}</h2>
        {hint && <p className="text-[13px] text-muted">{hint}</p>}
      </div>
      {action}
    </div>
  );
}

/**
 * The title of a page. `icon` puts a chip beside the title. `band` is for the main screens: a bigger icon and title,
 * and, when there are no actions, the skyline in the free space on the right. The art is never behind a button or text.
 */
export function PageHeader({ title, subtitle, actions, back, meta, icon, tone = 'brand', band }: {
  title: string; subtitle?: string; actions?: ReactNode; back?: { to: string; label: string }; meta?: ReactNode;
  icon?: ReactNode; tone?: Accent; band?: boolean;
}) {
  return (
    <header className={cx('mb-5 flex flex-wrap items-end justify-between gap-x-6 gap-y-3 max-sm:mb-3', band && 'page-band')}>
      <div className="min-w-0 max-w-full">
        {back && <Link to={back.to} className="-ml-1 mb-1 inline-flex min-h-8 items-center gap-0.5 rounded-lg pr-2 text-[13px] font-medium text-muted hover:text-ink max-sm:min-h-11 pointer-coarse:min-h-11"><ChevronLeft size={16} />{back.label}</Link>}
        <div className="flex min-w-0 items-center gap-3.5 max-sm:gap-3">
          {icon && <IconChip icon={icon} tone={tone} size={band ? 'lg' : 'md'} className="max-sm:size-10 max-sm:rounded-xl" />}
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1">
              <h1 className={cx('page-title leading-tight font-bold max-sm:text-[22px]', band ? 'text-[28px]' : 'text-[26px]')}>{title}</h1>
              {meta && <span className="flex flex-wrap items-center gap-1.5">{meta}</span>}
            </div>
            {subtitle && <p className="mt-0.5 text-sm text-muted">{subtitle}</p>}
          </div>
        </div>
      </div>
      {band && !actions && <Skyline className="page-band-art" />}
      {actions && <div className="scroll-thin flex flex-wrap items-center gap-2 max-sm:-mx-4 max-sm:w-[calc(100%+2rem)] max-sm:flex-nowrap max-sm:overflow-x-auto max-sm:px-4 max-sm:py-1">{actions}</div>}
    </header>
  );
}

// ---------- Seeing and revealing ----------
/** True once the element is on screen. Answers true at once when the browser cannot watch, or the person asked for less motion. */
export function useInView(ref: RefObject<Element | null>, once = true): boolean {
  const [seen, setSeen] = useState(() => typeof IntersectionObserver === 'undefined' || prefersReducedMotion());
  useEffect(() => {
    const el = ref.current;
    if (!el || typeof IntersectionObserver === 'undefined' || prefersReducedMotion()) { setSeen(true); return; }
    const io = new IntersectionObserver((entries) => {
      const on = entries.some((e) => e.isIntersecting);
      if (on) { setSeen(true); if (once) io.disconnect(); } else if (!once) setSeen(false);
    }, { rootMargin: '0px 0px -8% 0px' });
    io.observe(el);
    return () => io.disconnect();
  }, [ref, once]);
  return seen;
}

/** Charts inside wait for their animation until they are on screen. */
export function Reveal({ children, className }: { children: ReactNode; className?: string }) {
  const ref = useRef<HTMLDivElement>(null);
  const seen = useInView(ref);
  return <div ref={ref} className={cx('reveal', seen && 'in-view', className)}>{children}</div>;
}

/** A number that counts up the first time it is seen, and moves from the old number to the new one when it changes. */
export function CountUp({ value, duration = 320, format }: { value: number; duration?: number; format?: (n: number) => string }) {
  const ref = useRef<HTMLSpanElement>(null);
  const [shown, setShown] = useState(() => (prefersReducedMotion() ? value : 0));
  const at = useRef(shown);
  const started = useRef(false);
  useEffect(() => {
    const still = () => { at.current = value; setShown(value); };
    if (prefersReducedMotion() || !ref.current || typeof IntersectionObserver === 'undefined') { still(); return; }
    let frame = 0;
    const run = () => {
      started.current = true;
      const from = at.current;
      if (from === value) { still(); return; }
      const whole = Number.isInteger(value) && Number.isInteger(from);
      const start = performance.now();
      const tick = (now: number) => {
        const t = Math.min(1, (now - start) / duration);
        const raw = from + (value - from) * (1 - (1 - t) ** 3);
        const next = t >= 1 ? value : whole ? Math.round(raw) : Math.round(raw * 100) / 100;
        at.current = next;
        setShown(next);
        if (t < 1) frame = requestAnimationFrame(tick);
      };
      frame = requestAnimationFrame(tick);
    };
    if (started.current) { run(); return () => cancelAnimationFrame(frame); }
    const io = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting)) { io.disconnect(); run(); }
    });
    io.observe(ref.current);
    return () => { io.disconnect(); cancelAnimationFrame(frame); };
  }, [value, duration]);
  const text = (n: number) => (format ? format(n) : n.toLocaleString('en-IN'));
  return <span ref={ref} aria-label={format ? format(value) : String(value)}>{text(shown)}</span>;
}

// ---------- Small data marks ----------
/** A small coloured dot, with an optional word beside it. */
export function StatusDot({ tone, label }: { tone: Tone; label?: string }) {
  return (
    <span className="inline-flex items-center gap-1.5 text-[13px] text-body">
      <span className="size-2 shrink-0 rounded-full" style={{ background: TONE_VAR[tone], color: TONE_VAR[tone] }} aria-hidden="true" />
      {label}
    </span>
  );
}

/** Change against an earlier number, as a signed percent. Green when the move is good. */
export function Delta({ value, goodWhen = 'up', label, unit = '%' }: { value: number; goodWhen?: 'up' | 'down'; label?: string; unit?: string }) {
  const flat = value === 0;
  const good = goodWhen === 'up' ? value > 0 : value < 0;
  return (
    <span className="delta num inline-flex items-center gap-1.5 text-xs">
      <span className={cx('delta-pill inline-flex items-center gap-0.5 rounded-full px-1.5 py-px font-semibold', flat ? 'bg-surface-2 text-muted' : good ? 'bg-ok-soft text-ok-ink' : 'bg-danger-soft text-danger-ink')}>
        {!flat && (value > 0 ? <ArrowUpRight size={13} aria-hidden="true" /> : <ArrowDownRight size={13} aria-hidden="true" />)}
        <span>{value > 0 ? '+' : ''}{value}{unit}</span>
      </span>
      {label && <span className="delta-label text-muted">{label}</span>}
    </span>
  );
}

/** A meter. The fill slides inside its own track, so nothing is resized. */
export function Progress({ value, max = 100, tone = 'brand', size = 'md', label }: {
  value: number; max?: number; tone?: Accent; size?: 'sm' | 'md'; label: string;
}) {
  const v = max > 0 ? Math.max(0, Math.min(100, (value / max) * 100)) : 0;
  const fill = tone === 'brand' ? 'linear-gradient(90deg, var(--brand-2), var(--brand))' : TONE_VAR[tone];
  return (
    <div role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={max} aria-valuenow={Math.max(0, Math.min(max, value))}
      className={cx('bar-track rounded-full bg-surface-3', size === 'sm' ? 'h-1.5' : 'h-2')}>
      <div className="grow-x meter-fill h-full rounded-full" style={vars({ background: fill, '--v': v })} />
    </div>
  );
}

/** A round meter from 0 to 100. Shows the percent in the middle unless children are given. */
export function Ring({ value, size = 56, stroke, tone = 'brand', label, children }: {
  value: number; size?: number; stroke?: number; tone?: Tone; label: string; children?: ReactNode;
}) {
  const v = Math.max(0, Math.min(100, Math.round(value)));
  const w = stroke ?? Math.max(4, Math.round(size / 10));
  const r = (size - w) / 2;
  const grad = `ring-${useId().replace(/:/g, '')}`;
  return (
    <span className="relative inline-grid shrink-0 place-items-center" style={{ width: size, height: size }} role="img" aria-label={`${label}: ${v}%`}>
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} className="-rotate-90" aria-hidden="true">
        <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="currentColor" strokeOpacity={0.14} strokeWidth={w} />
        <defs>
          <linearGradient id={grad} x1="0" y1="0" x2="1" y2="1">
            <stop offset="0" style={{ stopColor: tone === 'brand' ? 'var(--brand-2)' : `color-mix(in srgb, ${TONE_VAR[tone]} 60%, #fff)` }} />
            <stop offset="1" style={{ stopColor: TONE_VAR[tone] }} />
          </linearGradient>
        </defs>
        {v > 0 && <circle className="ring-arc" cx={size / 2} cy={size / 2} r={r} fill="none" stroke={`url(#${grad})`} strokeWidth={w} strokeLinecap="round" pathLength={1} style={vars({ '--v': v / 100 })} />}
      </svg>
      <span className="num absolute inset-0 grid place-items-center leading-none font-semibold" style={{ fontSize: Math.max(11, Math.round(size / 4.2)) }} aria-hidden="true">{children ?? `${v}%`}</span>
    </span>
  );
}

/** A tiny trend line that draws itself once. */
export function Sparkline({ points, width = 96, height = 28, tone = 'brand', label, color }: {
  points: number[]; width?: number; height?: number; tone?: 'brand' | 'ok' | 'danger' | 'muted'; label: string; color?: string;
}) {
  const ink = color ?? TONE_VAR[tone];
  const grad = `spark-${useId().replace(/:/g, '')}`;
  if (points.length < 2) return null;
  const min = Math.min(...points);
  const span = Math.max(...points) - min || 1;
  const pad = 2;
  const x = (i: number) => pad + (i / (points.length - 1)) * (width - pad * 2);
  const y = (p: number) => pad + (1 - (p - min) / span) * (height - pad * 2);
  const d = points.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)} ${y(p).toFixed(1)}`).join(' ');
  return (
    <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`} role="img" aria-label={label} className="spark shrink-0 overflow-visible">
      <defs>
        <linearGradient id={grad} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" style={{ stopColor: ink, stopOpacity: 0.24 }} />
          <stop offset="1" style={{ stopColor: ink, stopOpacity: 0 }} />
        </linearGradient>
      </defs>
      <path className="fade-late spark-fill" d={`${d} L${x(points.length - 1).toFixed(1)} ${height} L${x(0).toFixed(1)} ${height} Z`} fill={`url(#${grad})`} />
      <path className="draw" d={d} pathLength={1} fill="none" stroke={ink} strokeWidth={1.75} strokeLinecap="round" strokeLinejoin="round" />
      <circle cx={x(points.length - 1)} cy={y(points[points.length - 1])} r={2.25} fill={ink} />
    </svg>
  );
}

const AVATAR_TONES = ['bg-brand-soft text-brand-ink', 'bg-ok-soft text-ok-ink', 'bg-accent-soft text-accent-ink', 'bg-violet-soft text-violet-ink', 'bg-gold-soft text-gold-ink'];
/** A person's initials in a soft circle. The colour is always the same for the same name. */
export function Avatar({ name, size = 'md' }: { name: string; size?: 'sm' | 'md' | 'lg' }) {
  let hash = 0;
  for (const ch of name) hash = (hash * 31 + ch.charCodeAt(0)) % 997;
  return (
    <span aria-hidden="true" className={cx('inline-grid shrink-0 place-items-center rounded-full font-semibold', AVATAR_TONES[hash % AVATAR_TONES.length],
      size === 'sm' ? 'size-7 text-[11px]' : size === 'lg' ? 'size-11 text-[15px]' : 'size-9 text-[13px]')}>
      {initials(name) || '?'}
    </span>
  );
}

/** A green tick that draws itself once. */
export function SuccessTick({ size = 40 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 40 40" fill="none" aria-hidden="true" className="shrink-0">
      <circle cx="20" cy="20" r="19" fill="var(--ok-soft)" />
      <circle className="draw" cx="20" cy="20" r="17" pathLength={1} stroke="var(--ok)" strokeWidth="2" strokeLinecap="round" transform="rotate(-90 20 20)" />
      <path className="draw" d="M12.5 20.5l5 5 10-11" pathLength={1} stroke="var(--ok)" strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" style={vars({ '--i': 3 })} />
    </svg>
  );
}

/** A small filled tick with one soft ring that spreads once. Used on success toasts; fine beside any "Saved". */
export function ToastTick({ size = 22 }: { size?: number }) {
  return (
    <span className="relative inline-grid shrink-0 place-items-center" style={{ width: size, height: size }} aria-hidden="true">
      <span className="toast-burst" />
      <svg width={size} height={size} viewBox="0 0 24 24" fill="none">
        <circle cx="12" cy="12" r="11" fill="var(--ok)" />
        <path className="draw" d="M7.2 12.4l3.2 3.2 6.4-7" pathLength={1} stroke="#fff" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" style={vars({ '--i': 1 })} />
      </svg>
    </span>
  );
}

export const Kbd = ({ children }: { children: ReactNode }) => (
  <kbd className="inline-flex h-5 min-w-5 items-center justify-center rounded-md border border-line bg-surface-2 px-1.5 font-sans text-[11px] font-medium text-muted">{children}</kbd>
);

// ---------- Stat ----------
/**
 * A number tile: a small quiet label and a large number. Colour is kept for meaning: 'alert' and 'danger' for late or wrong,
 * 'warn' for soon, 'ok' for good. Other tones stay neutral. `variant="hero"` is the brand tile for the one number that matters most.
 */
export function Stat({ label, value, hint, tone, to, onClick, active, icon, delta, spark, variant }: {
  label: string; value: ReactNode; hint?: string; tone?: 'alert' | Accent; to?: string; onClick?: () => void; active?: boolean; icon?: ReactNode;
  delta?: { value: number; label?: string; goodWhen?: 'up' | 'down'; unit?: string }; spark?: number[]; variant?: 'hero';
}) {
  const opens = to !== undefined || !!onClick;
  const alert = tone === 'alert';
  const hero = variant === 'hero';
  const toned = tone && !alert ? cx('stat-toned', toneClass(tone)) : '';
  const cls = cx(CARD, 'stat', hero ? 'stat-hero px-5 py-4.5' : 'px-4 py-4', 'flex flex-col items-stretch', alert && 'stat-alert', toned, opens && 'tile w-full text-left', active && 'tile-active');
  const plain = typeof value === 'number' || typeof value === 'string';
  const body = (
    <>
      <span className="flex items-start justify-between gap-2">
        <span className={cx('stat-label flex min-w-0 items-center gap-1 text-muted', hero ? 'text-sm font-medium' : 'text-[13px] font-medium')}>
          <span className="min-w-0">{label}</span>
          {icon && opens && to !== undefined && <ArrowRight size={14} className="tile-go shrink-0" aria-hidden="true" />}
        </span>
        {icon
          ? <span aria-hidden="true" className={cx('stat-chip -mt-0.5 -mr-0.5 inline-grid shrink-0 place-items-center', CHIP_SIZE[hero ? 'md' : 'sm'])}>{icon}</span>
          : opens && to !== undefined && <ArrowRight size={15} className="tile-go mt-0.5 text-muted" aria-hidden="true" />}
      </span>
      <span className="mt-1 flex items-end justify-between gap-2">
        <span className={cx('num block min-w-0 leading-[1.1] font-bold tracking-[-0.03em]', hero ? 'text-[40px] max-sm:text-[34px]' : typeof value === 'string' && value.length > 9 ? 'text-[22px]' : 'text-[32px] max-sm:text-[28px]', plain && 'stat-value', alert ? 'text-danger' : 'text-ink')}>
          {typeof value === 'number' ? <CountUp value={value} /> : value}
        </span>
        {spark && spark.length > 1 && <Sparkline points={spark} label={`${label}, last ${spark.length} days`} tone={alert ? 'danger' : 'brand'} color={alert || hero ? undefined : 'var(--muted)'} width={hero ? 96 : 72} height={hero ? 32 : 26} />}
      </span>
      {(hint || delta) && (
        <span className="stat-sub mt-1 flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] text-muted">
          {delta && <Delta value={delta.value} label={delta.label} goodWhen={delta.goodWhen} unit={delta.unit} />}
          {hint && <span>{hint}</span>}
        </span>
      )}
    </>
  );
  if (to !== undefined) return <Link to={to} className={cls}>{body}</Link>;
  if (onClick) return <button type="button" onClick={onClick} aria-pressed={active} className={cls}>{body}</button>;
  return <section className={cls}>{body}</section>;
}

// ---------- Loading ----------
const bars = (n: number, cls: string, step = 120) => Array.from({ length: n }, (_, i) => <div key={i} className={cx('skeleton', cls)} style={{ animationDelay: `${i * step}ms` }} />);

/** Placeholder bars in the shape of a page, shown while it loads. It carries the page padding, so return it alone. */
export function Spinner({ shape = 'page' }: { shape?: 'page' | 'list' | 'board' | 'detail' }) {
  return (
    <div className="page-skeleton mx-auto w-full max-w-[88rem] space-y-3 px-4 py-5 lg:px-6" role="status" aria-label="Loading">
      <div className="flex items-center gap-3.5 pb-2"><div className="skeleton size-12" /><div className="space-y-2"><div className="skeleton h-6 w-44" /><div className="skeleton h-3.5 w-28" /></div></div>
      {shape === 'page' && <><div className="grid grid-cols-2 gap-3 lg:grid-cols-4">{bars(4, 'h-28')}</div>{bars(3, 'h-14', 150)}</>}
      {shape === 'list' && <><div className="skeleton h-11 w-full max-w-xl" />{bars(8, 'h-12', 70)}</>}
      {shape === 'board' && <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">{bars(4, 'h-72')}</div>}
      {shape === 'detail' && <><div className="flex gap-2">{bars(3, 'h-10 w-28')}</div><div className="grid gap-3 lg:grid-cols-3"><div className="skeleton h-80 lg:col-span-2" /><div className="skeleton h-80" /></div></>}
    </div>
  );
}

/** Placeholder for one card or section inside a page that is already on screen. */
export function Skeleton({ kind, rows = 4, className }: { kind: 'line' | 'tiles' | 'list' | 'card' | 'chart'; rows?: number; className?: string }) {
  if (kind === 'line') return <div className={cx('skeleton h-4 w-40', className)} role="status" aria-label="Loading" />;
  return (
    <div className={cx(kind === 'tiles' ? 'grid grid-cols-2 gap-3 lg:grid-cols-4' : 'space-y-2', className)} role="status" aria-label="Loading">
      {kind === 'tiles' && bars(rows, 'h-28')}
      {kind === 'list' && bars(rows, 'h-11', 80)}
      {kind === 'card' && <div className="skeleton h-32" />}
      {kind === 'chart' && <div className="skeleton h-44" />}
    </div>
  );
}

/** A small spinner with a word, for modals and small cards. */
export function InlineLoader({ label = 'Loading' }: { label?: string }) {
  return (
    <div className="flex items-center justify-center gap-2 px-4 py-6 text-sm text-muted" role="status">
      <LoaderCircle size={16} className="animate-spin" aria-hidden="true" />{label}
    </div>
  );
}

// ---------- Empty and notes ----------
type Art = 'done' | 'search' | 'inbox' | 'calendar' | 'chart' | 'people' | 'money' | 'building' | 'keys' | 'phone' | 'chat' | 'files';
const LINE = 'var(--brand)';
const SOFT = 'var(--brand-soft)';
const SURF = 'var(--surface)';
const EDGE = 'color-mix(in srgb, var(--brand) 22%, var(--line))';
const D = (i: number) => vars({ '--i': i });
const draw = { className: 'draw', pathLength: 1, fill: 'none', strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const };
const Win = ({ x, y, on }: { x: number; y: number; on?: boolean }) => <rect x={x} y={y} width="5" height="6" rx="1" fill={on ? 'var(--gold)' : SOFT} opacity={on ? 0.9 : 1} />;

// Small line drawings, one per kind of empty list. Shapes fade in; at most three lines draw themselves once.
const SCENES: Record<Exclude<Art, 'done'>, () => ReactNode> = {
  building: () => (
    <>
      <circle className="fade-late" cx="90" cy="24" r="7" fill="var(--gold)" opacity="0.55" />
      <g className="fade-late">
        <rect x="38" y="20" width="32" height="64" rx="2" fill={SURF} stroke={EDGE} />
        <rect x="70" y="44" width="22" height="40" rx="2" fill={SOFT} />
        {[28, 40, 52, 64].flatMap((y, r) => [44, 53, 62].map((x, c) => <Win key={`${x}-${y}`} x={x - 1} y={y} on={(r + c) % 3 === 0} />))}
        <rect x="76" y="52" width="4" height="5" rx="1" fill="var(--gold)" opacity="0.8" />
        <rect x="83" y="62" width="4" height="5" rx="1" fill={SURF} />
        <rect x="49" y="74" width="10" height="10" rx="1.5" fill={LINE} opacity="0.85" />
      </g>
      <path {...draw} d="M38 84V20h32v24h22v40" stroke={LINE} strokeWidth="2" />
      <path {...draw} d="M20 84h80" stroke={LINE} strokeWidth="2" style={D(2)} />
    </>
  ),
  keys: () => (
    <>
      <g className="fade-late">
        <circle cx="66" cy="52" r="11" fill="var(--gold-soft)" stroke="var(--gold)" strokeWidth="2" />
        <circle cx="66" cy="52" r="3.5" fill={SURF} />
        <rect x="30" y="48" width="18" height="24" rx="4" fill={SOFT} transform="rotate(-18 39 60)" />
        <circle cx="37" cy="53" r="2.5" fill={SURF} transform="rotate(-18 39 60)" />
      </g>
      <path {...draw} d="M48 26a11 11 0 1 1 0 22a11 11 0 0 1 0-22" stroke={LINE} strokeWidth="2.2" />
      <path {...draw} d="M54 45l6 4" stroke={LINE} strokeWidth="2.2" style={D(1)} />
      <path {...draw} d="M74 60l16 16M84 70l4-4M88 74l4-4" stroke="var(--gold)" strokeWidth="2.6" style={D(2)} />
    </>
  ),
  phone: () => (
    <>
      <g className="fade-late">
        <rect x="42" y="14" width="34" height="64" rx="8" fill={SURF} stroke={EDGE} strokeWidth="1.5" />
        <rect x="46" y="22" width="26" height="44" rx="3" fill={SOFT} />
        <circle cx="59" cy="72" r="2.2" fill={EDGE} />
        <circle cx="59" cy="44" r="9" fill="var(--ok)" />
        <path d="M55.5 41.5c.8 3 2.8 5.2 6 6.2l1.6-1.6-2-1.6-1 .8c-1-.5-1.9-1.4-2.4-2.4l.8-1-1.6-2z" fill="#fff" />
      </g>
      <path {...draw} d="M82 34a12 12 0 0 1 0 18" stroke={LINE} strokeWidth="2.2" />
      <path {...draw} d="M88 28a20 20 0 0 1 0 30" stroke={LINE} strokeWidth="2.2" style={D(2)} />
    </>
  ),
  chat: () => (
    <>
      <g className="fade-late">
        <path d="M24 26h50a8 8 0 0 1 8 8v20a8 8 0 0 1-8 8H42l-10 9v-9h-8a8 8 0 0 1-8-8V34a8 8 0 0 1 8-8z" fill="var(--wa-soft)" />
        <path d="M58 50h34a7 7 0 0 1 7 7v14a7 7 0 0 1-7 7h-4v7l-8-7H58a7 7 0 0 1-7-7V57a7 7 0 0 1 7-7z" fill={SURF} stroke={EDGE} strokeWidth="1.5" />
        <circle cx="68" cy="64" r="2.2" fill={LINE} />
        <circle cx="75" cy="64" r="2.2" fill={LINE} opacity="0.7" />
        <circle cx="82" cy="64" r="2.2" fill={LINE} opacity="0.4" />
      </g>
      <path {...draw} d="M28 38h36M28 46h24" stroke="var(--wa)" strokeWidth="2.4" />
    </>
  ),
  files: () => (
    <>
      <g className="fade-late">
        <rect x="44" y="18" width="38" height="46" rx="4" fill={SURF} stroke={EDGE} strokeWidth="1.5" transform="rotate(8 63 41)" />
        <path d="M26 34h20l6 6h34a4 4 0 0 1 4 4v32a4 4 0 0 1-4 4H26a4 4 0 0 1-4-4V38a4 4 0 0 1 4-4z" fill="var(--gold-soft)" stroke="var(--gold)" strokeWidth="1.5" />
      </g>
      <path {...draw} d="M52 26h20M52 33h14" stroke={LINE} strokeWidth="2" transform="rotate(8 63 41)" />
      <path {...draw} d="M34 60h40" stroke="var(--gold)" strokeWidth="2.2" style={D(2)} />
    </>
  ),
  search: () => (
    <>
      <g className="fade-late">
        <rect x="28" y="34" width="20" height="44" rx="2" fill={SOFT} />
        <rect x="50" y="22" width="18" height="56" rx="2" fill={SOFT} opacity="0.7" />
        <circle cx="64" cy="44" r="15" fill={SURF} opacity="0.85" />
      </g>
      <path {...draw} d="M64 29a15 15 0 1 1 0 30a15 15 0 0 1 0-30" stroke={LINE} strokeWidth="2.6" />
      <path {...draw} d="M20 78h52" stroke={EDGE} strokeWidth="2" style={D(1)} />
      <path {...draw} d="M75 55l13 13" stroke={LINE} strokeWidth="4" style={D(2)} />
    </>
  ),
  inbox: () => (
    <>
      <g className="fade-late">
        <rect x="42" y="16" width="36" height="26" rx="3" fill={SURF} stroke={EDGE} strokeWidth="1.5" />
        <path d="M44 18l16 12 16-12" stroke={EDGE} strokeWidth="1.5" fill="none" />
        <path d="M26 52l8-16h52l8 16v22a4 4 0 0 1-4 4H30a4 4 0 0 1-4-4z" fill={SOFT} />
      </g>
      <path {...draw} d="M26 52l8-16h52l8 16v22a4 4 0 0 1-4 4H30a4 4 0 0 1-4-4z" stroke={LINE} strokeWidth="2" />
      <path {...draw} d="M26 52h20a14 14 0 0 0 28 0h20" stroke={LINE} strokeWidth="2.4" style={D(2)} />
    </>
  ),
  calendar: () => (
    <>
      <g className="fade-late">
        <rect x="28" y="20" width="64" height="58" rx="8" fill={SURF} stroke={EDGE} strokeWidth="1.5" />
        <path d="M28 28a8 8 0 0 1 8-8h48a8 8 0 0 1 8 8v8H28z" fill={LINE} />
        <rect x="42" y="14" width="4" height="12" rx="2" fill="var(--ink)" opacity="0.55" />
        <rect x="74" y="14" width="4" height="12" rx="2" fill="var(--ink)" opacity="0.55" />
        {[44, 56].flatMap((y) => [38, 50, 62, 74].map((x) => <rect key={`${x}-${y}`} x={x} y={y} width="7" height="6" rx="1.5" fill={x === 74 && y === 56 ? 'var(--gold)' : SOFT} />))}
      </g>
      <path {...draw} d="M48 70l6 5 12-12" stroke="var(--ok)" strokeWidth="3" />
    </>
  ),
  chart: () => (
    <>
      <g className="fade-late">
        <rect x="30" y="54" width="12" height="26" rx="3" fill="var(--accent)" opacity="0.75" />
        <rect x="48" y="40" width="12" height="40" rx="3" fill={LINE} opacity="0.85" />
        <rect x="66" y="48" width="12" height="32" rx="3" fill="var(--ok)" opacity="0.75" />
        <rect x="84" y="28" width="12" height="52" rx="3" fill="var(--violet)" opacity="0.7" />
      </g>
      <path {...draw} d="M24 80h78" stroke={EDGE} strokeWidth="2" />
      <path {...draw} d="M30 46l18-14 18 8 26-20" stroke="var(--gold)" strokeWidth="2.6" style={D(2)} />
    </>
  ),
  people: () => (
    <>
      <g className="fade-late">
        <circle cx="76" cy="36" r="10" fill="var(--accent-soft)" />
        <path d="M60 76c0-10 7-17 16-17s16 7 16 17z" fill="var(--accent-soft)" />
        <circle cx="50" cy="38" r="12" fill={SOFT} />
        <path d="M30 80c0-12 9-20 20-20s20 8 20 20z" fill={SOFT} />
      </g>
      <path {...draw} d="M50 26a12 12 0 1 1 0 24a12 12 0 0 1 0-24" stroke={LINE} strokeWidth="2.2" />
      <path {...draw} d="M30 80c0-12 9-20 20-20s20 8 20 20" stroke={LINE} strokeWidth="2.2" style={D(2)} />
    </>
  ),
  money: () => (
    <>
      <g className="fade-late">
        <rect x="24" y="30" width="62" height="36" rx="5" fill="var(--ok-soft)" stroke="var(--ok)" strokeWidth="1.5" />
        <circle cx="55" cy="48" r="10" fill={SURF} />
        <text x="55" y="53" textAnchor="middle" fontSize="14" fontWeight="700" fill="var(--ok-ink)">{'₹'}</text>
        <circle cx="84" cy="70" r="10" fill="var(--gold)" opacity="0.9" />
        <circle cx="84" cy="70" r="6" fill="none" stroke="#fff" strokeOpacity="0.6" />
      </g>
      <path {...draw} d="M30 36h8M72 60h8" stroke="var(--ok)" strokeWidth="2.4" />
      <path {...draw} d="M20 80h56" stroke={EDGE} strokeWidth="2" style={D(2)} />
    </>
  ),
};

function EmptyArt({ art }: { art: Art }) {
  const id = `empty-${useId().replace(/:/g, '')}`;
  return (
    <span className="empty-art relative inline-block">
      <svg width="120" height="96" viewBox="0 0 120 96" fill="none" aria-hidden="true">
        <defs>
          <radialGradient id={id} cx="0.5" cy="0.45" r="0.5">
            <stop offset="0" style={{ stopColor: 'var(--brand)', stopOpacity: 0.16 }} />
            <stop offset="1" style={{ stopColor: 'var(--brand)', stopOpacity: 0 }} />
          </radialGradient>
        </defs>
        <circle cx="60" cy="48" r="46" fill={`url(#${id})`} />
        <ellipse cx="60" cy="86" rx="36" ry="4" fill="var(--ink)" opacity="0.06" />
        {art === 'done'
          ? (
            <g className="fade-late">
              <path d="M28 26l2 5 5 2-5 2-2 5-2-5-5-2 5-2z" fill="var(--gold)" />
              <path d="M92 20l1.5 3.5 3.5 1.5-3.5 1.5-1.5 3.5-1.5-3.5-3.5-1.5 3.5-1.5z" fill="var(--brand)" opacity="0.7" />
              <circle cx="96" cy="64" r="3" fill="var(--ok)" opacity="0.6" />
              <circle cx="22" cy="62" r="2" fill="var(--brand)" opacity="0.5" />
            </g>
          )
          : SCENES[art]()}
      </svg>
      {art === 'done' && <span className="absolute inset-0 grid place-items-center pb-2"><SuccessTick size={52} /></span>}
    </span>
  );
}

export function Empty({ title, children, art, action }: {
  title: string; children?: ReactNode; art?: Art; action?: { label: string; to?: string; onClick?: () => void };
}) {
  return (
    <div className="px-4 py-10 text-center">
      {art && <div className="mb-2 flex justify-center"><EmptyArt art={art} /></div>}
      <p className="text-[15px] font-semibold text-ink">{title}</p>
      {children && <div className="mx-auto mt-1 max-w-md text-muted">{children}</div>}
      {action && (
        <div className="mt-4">
          {action.to !== undefined
            ? <LinkButton to={action.to} variant="primary" onClick={action.onClick}>{action.label}</LinkButton>
            : <Button variant="primary" onClick={action.onClick}>{action.label}</Button>}
        </div>
      )}
    </div>
  );
}

export function ErrorNote({ children, onRetry }: { children: ReactNode; onRetry?: () => void }) {
  return (
    <div role="alert" className="flex items-start gap-2 rounded-xl bg-danger-soft px-3 py-2 text-sm text-danger-ink">
      <TriangleAlert size={16} className="mt-0.5 shrink-0" />
      <span className="min-w-0 flex-1">{children}</span>
      {onRetry && <button type="button" onClick={onRetry} className="-my-1 inline-flex min-h-8 shrink-0 items-center gap-1 rounded-lg px-2 font-semibold underline-offset-2 hover:underline max-sm:min-h-11"><RotateCw size={14} />Try again</button>}
    </div>
  );
}

export function Notice({ children }: { children: ReactNode }) {
  return (
    <div className="flex gap-2 rounded-xl bg-warn-soft px-3 py-2 text-sm text-warn-ink">
      <TriangleAlert size={16} className="mt-0.5 shrink-0" />
      <span>{children}</span>
    </div>
  );
}

const BADGES = {
  neutral: 'bg-surface-3 text-body',
  brand: 'bg-brand-soft text-brand-ink',
  green: 'bg-ok-soft text-ok-ink',
  amber: 'bg-warn-soft text-warn-ink',
  red: 'bg-danger-soft text-danger-ink',
  info: 'bg-accent-soft text-accent-ink',
  violet: 'bg-violet-soft text-violet-ink',
};
const BADGE_DOT: Record<keyof typeof BADGES, string> = { neutral: 'bg-muted', brand: 'bg-brand', green: 'bg-ok', amber: 'bg-warn', red: 'bg-danger', info: 'bg-accent', violet: 'bg-violet' };
/** A soft status pill. Coloured tones show a small dot, unless the badge already holds an icon or `dot` is false. */
export const Badge = ({ tone = 'neutral', children, dot }: { tone?: keyof typeof BADGES; children: ReactNode; dot?: boolean }) => {
  const showDot = dot ?? (tone !== 'neutral' && !Children.toArray(children).some(isValidElement));
  return (
    <span className={cx('inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-xs leading-[1.125rem] font-medium whitespace-nowrap', BADGES[tone])}>
      {showDot && <span className={cx('size-1.5 shrink-0 rounded-full', BADGE_DOT[tone])} aria-hidden="true" />}
      {children}
    </span>
  );
};

/** Lead temperature as an icon: a flickering flame with the heat score for Hot, a sun for Warm, a snowflake for Cold. The word stays for screen readers. */
export const TempBadge = ({ value, score }: { value: string; score?: number | null }) => {
  if (value === 'Hot') {
    const heat = score != null && Number.isFinite(Number(score)) ? Math.round(Number(score)) : null;
    return (
      <Badge tone="red">
        <span role="img" aria-label={heat != null ? `Hot lead, heat ${heat}` : 'Hot lead'} className="inline-flex items-center gap-1">
          <Flame size={13} className="flame-flicker" aria-hidden="true" />
          {heat != null && <span className="num" aria-hidden="true">{heat}</span>}
        </span>
      </Badge>
    );
  }
  const Icon = value === 'Warm' ? Sun : value === 'Cold' ? Snowflake : null;
  return (
    <Badge tone={value === 'Warm' ? 'amber' : 'neutral'}>
      {Icon && <Icon size={13} aria-hidden="true" />}
      {value}
    </Badge>
  );
};

// ---------- Forms ----------
const FIELD = 'field rounded-xl border px-3 text-sm text-ink placeholder:text-muted focus:border-brand focus:ring-3 focus:ring-brand/25 focus:outline-none';
const fieldWidth = (className?: string) => (/(^|\s)w-/.test(className ?? '') ? '' : 'w-full');

export function Field({ label, hint, children }: { label: string; hint?: string; children: (id: string) => ReactNode }) {
  const id = useId();
  return (
    <div>
      <label htmlFor={id} className="mb-1.5 block text-[13px] font-medium text-body">{label}</label>
      {children(id)}
      {hint && <p className="mt-1 text-xs text-muted">{hint}</p>}
    </div>
  );
}

export const Input = ({ className, ...p }: InputHTMLAttributes<HTMLInputElement>) => <input className={cx(FIELD, fieldWidth(className), 'h-10 max-sm:h-11 pointer-coarse:h-11', className)} {...p} />;
export const Select = ({ className, children, ...p }: SelectHTMLAttributes<HTMLSelectElement>) => (
  <select className={cx(FIELD.replace('px-3', 'pl-3'), fieldWidth(className), 'h-10 max-sm:h-11 pointer-coarse:h-11', className)} {...p}>{children}</select>
);
export const Textarea = ({ className, ...p }: TextareaHTMLAttributes<HTMLTextAreaElement>) => <textarea className={cx(FIELD, fieldWidth(className), 'py-2', className)} rows={3} {...p} />;

function PasswordInput({ className, ...p }: InputHTMLAttributes<HTMLInputElement>) {
  const [shown, setShown] = useState(false);
  const label = shown ? 'Hide password' : 'Show password';
  return (
    <div className="relative">
      <Input {...p} type={shown ? 'text' : 'password'} className={cx('pr-12', className)} />
      <button type="button" aria-label={label} title={label} aria-pressed={shown} onClick={() => setShown((v) => !v)}
        className="absolute inset-y-0 right-0 flex w-11 items-center justify-center rounded-r-xl text-muted hover:text-ink">
        {shown ? <EyeOff size={17} /> : <Eye size={17} />}
      </button>
    </div>
  );
}

// API tokens use autoComplete="off" and stay hidden: they are pasted once and never need reading back.
export const TextField = ({ label, hint, ...p }: InputHTMLAttributes<HTMLInputElement> & { label: string; hint?: string }) => (
  <Field label={label} hint={hint}>{(id) => (p.type === 'password' && p.autoComplete !== 'off' ? <PasswordInput id={id} {...p} /> : <Input id={id} {...p} />)}</Field>
);
export const SelectField = ({ label, hint, children, ...p }: SelectHTMLAttributes<HTMLSelectElement> & { label: string; hint?: string }) => (
  <Field label={label} hint={hint}>{(id) => <Select id={id} {...p}>{children}</Select>}</Field>
);
export const TextareaField = ({ label, hint, ...p }: TextareaHTMLAttributes<HTMLTextAreaElement> & { label: string; hint?: string }) => (
  <Field label={label} hint={hint}>{(id) => <Textarea id={id} {...p} />}</Field>
);

/** An on / off switch. */
export function Switch({ checked, onChange, label, disabled, busy }: { checked: boolean; onChange: (next: boolean) => void; label: string; disabled?: boolean; busy?: boolean }) {
  return (
    <button type="button" role="switch" aria-checked={checked} aria-label={label} title={label} disabled={disabled || busy} onClick={() => onChange(!checked)}
      className="inline-flex h-11 w-12 shrink-0 items-center justify-center rounded-xl disabled:opacity-50">
      <span className={cx('relative block h-6 w-11 rounded-full transition-colors', checked ? 'brand-grad' : 'bg-[var(--field-line)]')}>
        <span className={cx('seg-thumb absolute top-0.5 left-0.5 grid size-5 place-items-center rounded-full bg-white shadow-sm', checked && 'translate-x-5')}>
          {busy && <LoaderCircle size={12} className="animate-spin text-slate-500" />}
        </span>
      </span>
    </button>
  );
}

// ---------- Choosers ----------
const arrowMove = (e: ReactKeyboardEvent<HTMLElement>, selector: string) => {
  const dir = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0;
  if (!dir && e.key !== 'Home' && e.key !== 'End') return null;
  const list = [...e.currentTarget.querySelectorAll<HTMLElement>(selector)].filter((el) => !(el as HTMLButtonElement).disabled);
  if (!list.length) return null;
  e.preventDefault();
  const at = list.indexOf(document.activeElement as HTMLElement);
  const next = e.key === 'Home' ? 0 : e.key === 'End' ? list.length - 1 : (at + dir + list.length) % list.length;
  list[next].focus();
  return list[next];
};

/** A small switcher with a sliding pill, for two to four choices. */
export function Segmented<T extends string>({ label, value, onChange, options }: {
  label: string; value: T; onChange: (v: T) => void; options: { value: T; label: string; count?: number; icon?: ReactNode }[];
}) {
  const index = Math.max(0, options.findIndex((o) => o.value === value));
  return (
    <div role="radiogroup" aria-label={label} className="seg" onKeyDown={(e) => arrowMove(e, '[role="radio"]')?.click()}>
      <span aria-hidden="true" className="seg-thumb absolute inset-y-[3px] left-[3px] rounded-[0.65rem] bg-[var(--thumb)] shadow-[0_1px_2px_rgb(0_0_0/14%)]"
        style={{ width: `calc((100% - 6px) / ${options.length || 1})`, transform: `translateX(${index * 100}%)` }} />
      {options.map((o) => (
        <button key={o.value} type="button" role="radio" aria-checked={o.value === value} tabIndex={o.value === value ? 0 : -1} onClick={() => onChange(o.value)}
          className={cx('relative z-[1] inline-flex h-9 min-w-0 items-center justify-center gap-1.5 rounded-[0.65rem] px-3 text-[13px] whitespace-nowrap max-sm:h-11 pointer-coarse:h-11', o.value === value ? 'font-semibold text-ink' : 'text-muted hover:text-ink')}>
          {o.icon}<span className="truncate">{o.label}</span>
          {o.count != null && <span className="num text-[11px] font-medium text-muted">{o.count}</span>}
        </button>
      ))}
    </div>
  );
}

/** Tabs with one line that slides under the chosen tab. */
export function Tabs<T extends string>({ label, value, onChange, tabs }: {
  label: string; value: T; onChange: (v: T) => void; tabs: { value: T; label: string; count?: number; alert?: boolean }[];
}) {
  const list = useRef<HTMLDivElement>(null);
  const [ink, setInk] = useState<{ x: number; w: number } | null>(null);
  const shape = tabs.map((t) => `${t.value}:${t.label}:${t.count ?? ''}`).join('|');
  useLayoutEffect(() => {
    const measure = () => {
      const el = list.current?.querySelector<HTMLElement>('[aria-selected="true"]');
      setInk(el ? { x: el.offsetLeft, w: el.offsetWidth } : null);
    };
    measure();
    window.addEventListener('resize', measure);
    void document.fonts?.ready.then(measure).catch(() => undefined);
    return () => window.removeEventListener('resize', measure);
  }, [value, shape]);
  return (
    <div className="scroll-thin overflow-x-auto">
      <div ref={list} role="tablist" aria-label={label} className="relative flex min-w-max gap-1 border-b border-line" onKeyDown={(e) => arrowMove(e, '[role="tab"]')?.click()}>
        {tabs.map((t) => (
          <button key={t.value} type="button" role="tab" aria-selected={t.value === value} tabIndex={t.value === value ? 0 : -1} onClick={() => onChange(t.value)}
            className={cx('inline-flex h-11 items-center gap-1.5 rounded-t-lg px-3 text-sm whitespace-nowrap', t.value === value ? 'font-semibold text-ink' : 'text-muted hover:text-ink')}>
            {t.label}
            {t.count != null && <span className={cx('num rounded-full px-1.5 py-px text-[11px] font-semibold', t.alert ? 'bg-danger-soft text-danger-ink' : 'bg-surface-2 text-body')}>{t.count}</span>}
            {t.alert && t.count == null && <span className="size-2 rounded-full bg-danger" aria-label="Needs attention" />}
          </button>
        ))}
        <span aria-hidden="true" className="tab-ink pointer-events-none absolute bottom-[-1px] left-0 h-[3px] w-[100px] origin-left bg-brand"
          style={{ transform: `translateX(${ink?.x ?? 0}px) scaleX(${(ink?.w ?? 0) / 100})`, opacity: ink ? 1 : 0 }} />
      </div>
    </div>
  );
}

/** Keeps the chosen tab in the address, so a link can open a page on the right tab. Call it above any early return. */
export function useTabParam<T extends string>(valid: readonly T[], fallback: T, key = 'tab'): [T, (t: T, also?: Record<string, string | null>) => void] {
  const [params, setParams] = useSearchParams();
  const raw = params.get(key) as T | null;
  const value = raw && valid.includes(raw) ? raw : fallback;
  const validKey = valid.join('|');
  const set = useCallback((t: T, also?: Record<string, string | null>) => {
    if (!validKey.split('|').includes(t)) return;
    setParams((current) => {
      const next = new URLSearchParams(current);
      if (t === fallback) next.delete(key); else next.set(key, t);
      for (const [k, v] of Object.entries(also ?? {})) { if (v === null) next.delete(k); else next.set(k, v); }
      return next;
    }, { replace: true });
  }, [setParams, validKey, fallback, key]);
  return [value, set];
}

/** A small pill: a link, a toggle, or a plain label. With `onRemove` it gets its own small close button beside it. */
export function Chip({ children, to, onClick, pressed, count, icon, onRemove }: {
  children: ReactNode; to?: string; onClick?: () => void; pressed?: boolean; count?: number; icon?: ReactNode; onRemove?: () => void;
}) {
  const inner = <>{icon}{children}{count != null && <span className="num text-[11px] font-semibold">{count}</span>}</>;
  const cls = cx('chip', pressed && 'chip-on');
  const main = to !== undefined
    ? <Link to={to} className={onRemove ? 'inline-flex items-center gap-1.5 self-stretch' : cls} aria-current={pressed ? 'true' : undefined}>{inner}</Link>
    : onClick
      ? <button type="button" onClick={onClick} aria-pressed={pressed} className={onRemove ? 'inline-flex items-center gap-1.5 self-stretch' : cls}>{inner}</button>
      : onRemove ? <span className="inline-flex items-center gap-1.5">{inner}</span> : <span className={cls}>{inner}</span>;
  if (!onRemove) return main;
  return (
    <span className={cx(cls, 'pr-1')}>
      {main}
      <button type="button" onClick={onRemove} aria-label="Remove" title="Remove" className="-my-1 grid size-7 place-items-center rounded-full hover:bg-black/8 max-sm:size-9 dark:hover:bg-white/10"><X size={13} /></button>
    </span>
  );
}

/** Steps in a row. Finished steps show a tick; the current one is filled. */
export function Stepper({ steps, current, onPick, disabled }: { steps: string[]; current: number; onPick?: (i: number) => void; disabled?: (i: number) => boolean }) {
  return (
    <ol className="snap-row items-stretch gap-0!" aria-label="Steps">
      {steps.map((s, i) => {
        const done = i < current;
        const now = i === current;
        const off = !onPick || !!disabled?.(i);
        const mark = (
          <>
            <span className={cx('grid size-6 shrink-0 place-items-center rounded-full text-[11px] font-semibold', now ? 'brand-grad text-white dark:text-slate-950' : done ? 'bg-ok-soft text-ok-ink' : 'bg-surface-2 text-muted')}>
              {done ? <Check size={13} /> : i + 1}
            </span>
            <span className={cx('text-[13px] whitespace-nowrap', now ? 'font-semibold text-ink' : done ? 'text-body' : 'text-muted')}>{s}</span>
          </>
        );
        return (
          <li key={s} className="flex items-center" aria-current={now ? 'step' : undefined}>
            {i > 0 && <span className={cx('mx-1 h-px w-5 shrink-0', done || now ? 'bg-ok' : 'bg-line')} aria-hidden="true" />}
            {onPick
              ? <button type="button" disabled={off} onClick={() => onPick(i)} className="inline-flex min-h-10 items-center gap-1.5 rounded-xl px-1.5 hover:bg-surface-2 disabled:hover:bg-transparent">{mark}</button>
              : <span className="inline-flex min-h-10 items-center gap-1.5 px-1.5">{mark}</span>}
          </li>
        );
      })}
    </ol>
  );
}

/** A bar that stays at the bottom of the page while rows are picked. */
export function ActionBar({ count, onClear, children }: { count?: number; onClear?: () => void; children: ReactNode }) {
  return (
    <div className="action-bar pt-2 pb-2">
      <div className="frost flex flex-wrap items-center gap-2 rounded-2xl border border-line px-3 py-2 shadow-[var(--shadow-pop)]">
        {count != null && <span className="num text-sm font-semibold text-ink">{count} selected</span>}
        {onClear && <button type="button" onClick={onClear} className="inline-flex min-h-8 items-center rounded-lg px-1.5 text-[13px] text-muted hover:text-ink max-sm:min-h-11">Clear</button>}
        <span className="flex-1" />
        <div className="flex flex-wrap items-center gap-2">{children}</div>
      </div>
    </div>
  );
}

// ---------- Dialogs ----------
// One stack for every overlay. Only the top one answers Esc and keeps Tab inside itself.
const dialogStack: symbol[] = [];
const FOCUSABLE = 'a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled), [tabindex]:not([tabindex="-1"])';

export function useDialog(onClose: () => void) {
  const ref = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  close.current = onClose;
  useEffect(() => {
    const id = Symbol('dialog');
    dialogStack.push(id);
    const before = document.activeElement as HTMLElement | null;
    const node = ref.current;
    // Focus the window itself, never its first box: that would pop the phone keyboard.
    if (node && !node.contains(document.activeElement)) node.focus({ preventScroll: true });
    const onKey = (e: KeyboardEvent) => {
      if (dialogStack[dialogStack.length - 1] !== id || !node) return;
      if (e.key === 'Escape') { close.current(); return; }
      if (e.key !== 'Tab') return;
      const items = [...node.querySelectorAll<HTMLElement>(FOCUSABLE)].filter((el) => el.offsetParent !== null);
      const active = document.activeElement as HTMLElement | null;
      const inside = !!active && node.contains(active);
      if (!inside && active && active !== document.body) return; // Focus is in something else on top, leave it alone.
      if (!items.length) { e.preventDefault(); return; }
      const first = items[0];
      const last = items[items.length - 1];
      if (e.shiftKey && (active === first || active === node || !inside)) { e.preventDefault(); last.focus(); }
      else if (!e.shiftKey && (active === last || !inside)) { e.preventDefault(); first.focus(); }
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
      const at = dialogStack.indexOf(id);
      if (at >= 0) dialogStack.splice(at, 1);
      // Give focus back to where it was, but never to a text box: on a phone that would open the keyboard.
      if (before && before !== document.body && before.isConnected && !/^(INPUT|TEXTAREA|SELECT)$/.test(before.tagName)) before.focus({ preventScroll: true });
    };
  }, []);
  return ref;
}

export function Modal({ title, onClose, children, wide, footer }: { title: string; onClose: () => void; children: ReactNode; wide?: boolean; footer?: ReactNode }) {
  const ref = useDialog(onClose);
  return createPortal(
    <div className="dialog-backdrop fixed inset-0 z-50 flex items-end justify-center bg-black/60 sm:items-center sm:p-4" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div ref={ref} tabIndex={-1} role="dialog" aria-modal="true" aria-label={title}
        className={cx('dialog scroll-thin max-h-[92dvh] w-full overflow-y-auto rounded-t-3xl bg-surface pb-[env(safe-area-inset-bottom)] shadow-2xl ring-1 ring-line/60 outline-none sm:rounded-3xl sm:pb-0', wide ? 'sm:max-w-2xl' : 'sm:max-w-md')}>
        <div className="sticky top-0 z-10 bg-surface">
          <span className="mx-auto mt-2 block h-1 w-9 rounded-full bg-line sm:hidden" aria-hidden="true" />
          <div className="flex items-center justify-between gap-3 px-5 pt-4 pb-2 max-sm:pt-2">
            <h2 className="min-w-0 text-lg leading-snug font-bold tracking-[-0.01em]">{title}</h2>
            <IconButton label="Close" onClick={onClose} className="-mr-2"><X size={18} /></IconButton>
          </div>
        </div>
        <div className="px-5 pt-2 pb-5">{children}</div>
        {footer && <div className="sticky bottom-0 z-10 flex flex-wrap items-center justify-end gap-2 border-t border-line bg-surface px-5 py-3">{footer}</div>}
      </div>
    </div>,
    document.body,
  );
}

/** `hint` is a small second line. `section` starts a group: give the same word to each item of the group and its name shows once above it. */
interface MenuItem { label: string; icon?: ReactNode; to?: string; href?: string; onClick?: () => void; danger?: boolean; disabled?: boolean; hint?: string; section?: string }

function MenuList({ label, items, anchor, align, onClose }: { label: string; items: MenuItem[]; anchor: HTMLElement; align: 'left' | 'right'; onClose: () => void }) {
  const phone = useMemo(() => window.matchMedia('(max-width: 639px)').matches, []);
  const ref = useDialog(onClose);
  const [place, setPlace] = useState<CSSProperties>({ top: 0, left: 0, visibility: 'hidden' });
  useLayoutEffect(() => {
    const el = ref.current;
    if (phone || !el) return;
    const r = anchor.getBoundingClientRect();
    const h = el.offsetHeight;
    const w = el.offsetWidth;
    const up = r.bottom + 6 + h > window.innerHeight - 8 && r.top - 6 - h > 8;
    const left = Math.max(8, Math.min(window.innerWidth - w - 8, align === 'right' ? r.right - w : r.left));
    setPlace(vars({ top: up ? r.top - 6 - h : r.bottom + 6, left, '--pop-origin': `${up ? 'bottom' : 'top'} ${align}` }));
  }, [phone, anchor, align, ref]);
  useEffect(() => {
    if (phone) return;
    const main = document.querySelector('main');
    main?.addEventListener('scroll', onClose, { passive: true });
    window.addEventListener('resize', onClose);
    return () => { main?.removeEventListener('scroll', onClose); window.removeEventListener('resize', onClose); };
  }, [phone, onClose]);
  const row = (danger?: boolean) => cx('flex min-h-10 w-full items-center gap-2.5 rounded-xl px-3 text-left text-sm hover:bg-surface-2 disabled:opacity-50 max-sm:min-h-12 max-sm:text-[15px]', danger ? 'text-danger-ink' : 'text-ink');
  const one = (it: MenuItem) => {
    const inner = <>{it.icon && <span className={cx('shrink-0', !it.danger && 'text-muted')} aria-hidden="true">{it.icon}</span>}<span className="min-w-0 flex-1 py-1">{it.label}{it.hint && <span className="block text-xs text-muted">{it.hint}</span>}</span></>;
    const pick = () => { onClose(); it.onClick?.(); };
    if (it.to !== undefined && !it.disabled) return <Link role="menuitem" to={it.to} onClick={pick} className={row(it.danger)}>{inner}</Link>;
    if (it.href !== undefined && !it.disabled) return <a role="menuitem" href={it.href} target={/^https?:/.test(it.href) ? '_blank' : undefined} rel="noreferrer" onClick={pick} className={row(it.danger)}>{inner}</a>;
    return <button type="button" role="menuitem" disabled={it.disabled} onClick={pick} className={row(it.danger)}>{inner}</button>;
  };
  const list = items.map((it, i) => (
    <Fragment key={it.label}>
      {it.section !== items[i - 1]?.section && i > 0 && <span className="mx-3 my-1 block h-px bg-line" aria-hidden="true" />}
      {it.section && it.section !== items[i - 1]?.section && <span className="block px-3 pt-1.5 pb-0.5 text-xs font-medium text-muted">{it.section}</span>}
      {one(it)}
    </Fragment>
  ));
  const keys = (e: ReactKeyboardEvent<HTMLElement>) => { if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') arrowMove(e, '[role="menuitem"]'); };
  return createPortal(
    phone ? (
      <div className="dialog-backdrop fixed inset-0 z-[55] flex items-end bg-black/60" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
        <div ref={ref} tabIndex={-1} role="menu" aria-label={label} onKeyDown={keys} className="dialog scroll-thin max-h-[85dvh] w-full overflow-y-auto rounded-t-3xl bg-surface px-2 pt-2 pb-[calc(env(safe-area-inset-bottom)+0.5rem)] shadow-2xl outline-none">
          <span className="mx-auto mb-1 block h-1 w-9 rounded-full bg-line" aria-hidden="true" />
          <p className="px-3 py-1.5 text-[13px] font-medium text-muted">{label}</p>
          {list}
        </div>
      </div>
    ) : (
      <>
        <div className="fixed inset-0 z-[55]" onMouseDown={onClose} />
        <div ref={ref} tabIndex={-1} role="menu" aria-label={label} onKeyDown={keys} style={place} className="pop scroll-thin fixed z-[56] max-h-[70dvh] min-w-52 overflow-y-auto rounded-2xl border border-line bg-surface p-1.5 shadow-[var(--shadow-pop)] outline-none">{list}</div>
      </>
    ),
    document.body,
  );
}

/** A button that opens a short list of actions: a small floating list on desktop, a bottom sheet on phones. */
export function Menu({ label, icon, children, align = 'right', items, size = 'md', variant = 'secondary', className }: {
  label: string; icon?: ReactNode; children?: ReactNode; align?: 'left' | 'right'; items: MenuItem[]; size?: 'sm' | 'md'; variant?: 'secondary' | 'ghost'; className?: string;
}) {
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const close = useCallback(() => setOpen(false), []);
  if (!items.length) return null;
  return (
    <>
      <button ref={trigger} type="button" aria-haspopup="menu" aria-expanded={open} aria-label={children ? undefined : label} title={children ? undefined : label} onClick={() => setOpen((o) => !o)}
        className={children ? buttonClass(variant, size, cx('shrink-0', className)) : cx('press inline-flex size-10 shrink-0 items-center justify-center rounded-xl text-body hover:bg-surface-2 max-sm:size-11 pointer-coarse:size-11', className)}>
        {icon ?? (!children && <Ellipsis size={18} />)}{children}{children && <ChevronDown size={15} className="-mr-0.5 opacity-70" aria-hidden="true" />}
      </button>
      {open && trigger.current && <MenuList label={label} items={items} anchor={trigger.current} align={align} onClose={close} />}
    </>
  );
}

/** The same list of actions, opened from a right-click or a long press instead of a button. It sits beside `anchor`. */
export function ContextMenu({ label, items, anchor, onClose }: { label: string; items: MenuItem[]; anchor: HTMLElement; onClose: () => void }) {
  return <MenuList label={label} items={items} anchor={anchor} align="left" onClose={onClose} />;
}

// ---------- Toasts, confirm and prompt ----------
type ToastOpts = boolean | { bad?: boolean; action?: { label: string; onClick: () => void }; duration?: number };
type Toast = { id: number; text: string; bad?: boolean; action?: { label: string; onClick: () => void } };
type ConfirmOpts = { title: string; body?: ReactNode; confirmLabel?: string; danger?: boolean };
type PromptOpts = { title: string; label: string; initial?: string; confirmLabel?: string; required?: boolean; multiline?: boolean; maxLength?: number };
type Ask = { kind: 'confirm'; o: ConfirmOpts; done: (v: boolean) => void } | { kind: 'prompt'; o: PromptOpts; done: (v: string | null) => void };

const ToastCtx = createContext<(text: string, opts?: ToastOpts) => void>(() => undefined);
const HostCtx = createContext<{ show: (text: string, opts?: ToastOpts) => number; dismiss: (id: number) => void; ask: (a: Ask) => void } | null>(null);
export const useToast = () => useContext(ToastCtx);

function PromptBody({ o, onDone }: { o: PromptOpts; onDone: (v: string | null) => void }) {
  const [text, setText] = useState(o.initial ?? '');
  const ok = !o.required || !!text.trim();
  const save = () => { if (ok) onDone(text.trim()); };
  return (
    <Modal title={o.title} onClose={() => onDone(null)} footer={<><Button onClick={() => onDone(null)}>Cancel</Button><Button variant="primary" disabled={!ok} onClick={save}>{o.confirmLabel ?? 'Save'}</Button></>}>
      <form onSubmit={(e) => { e.preventDefault(); save(); }}>
        {o.multiline
          ? <TextareaField label={o.label} value={text} maxLength={o.maxLength} autoFocus onChange={(e) => setText(e.target.value)} />
          : <TextField label={o.label} value={text} maxLength={o.maxLength} autoFocus onChange={(e) => setText(e.target.value)} />}
      </form>
    </Modal>
  );
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const [asks, setAsks] = useState<Ask[]>([]);
  const dismiss = useCallback((id: number) => setToasts((t) => t.filter((x) => x.id !== id)), []);
  const show = useCallback((text: string, opts?: ToastOpts) => {
    const o = typeof opts === 'object' && opts ? opts : { bad: !!opts };
    const id = Date.now() + Math.random();
    setToasts((t) => [...t.slice(-3), { id, text, bad: o.bad, action: o.action }]);
    setTimeout(() => dismiss(id), o.duration ?? (o.action ? 4000 : o.bad ? 6000 : 3000));
    return id;
  }, [dismiss]);
  const push = useCallback((text: string, opts?: ToastOpts) => { show(text, opts); }, [show]);
  const host = useMemo(() => ({ show, dismiss, ask: (a: Ask) => setAsks((q) => [...q, a]) }), [show, dismiss]);
  const ask = asks[0];
  const answer = (v: boolean | string | null) => { setAsks((q) => q.slice(1)); (ask.done as (x: boolean | string | null) => void)(v); };
  return (
    <ToastCtx.Provider value={push}>
      <HostCtx.Provider value={host}>
        {children}
        {ask?.kind === 'confirm' && (
          <Modal title={ask.o.title} onClose={() => answer(false)}
            footer={<><Button onClick={() => answer(false)}>Cancel</Button><Button variant={ask.o.danger ? 'danger' : 'primary'} autoFocus onClick={() => answer(true)}>{ask.o.confirmLabel ?? 'Yes'}</Button></>}>
            {ask.o.body ? <div className="text-sm text-body">{ask.o.body}</div> : <p className="text-sm text-muted">Please confirm.</p>}
          </Modal>
        )}
        {ask?.kind === 'prompt' && <PromptBody key={ask.o.title + ask.o.label} o={ask.o} onDone={answer} />}
        <div className="toast-stack pointer-events-none fixed inset-x-3 z-[60] flex flex-col items-center gap-2" aria-live="polite">
          {toasts.map((t) => (
            <div key={t.id} style={vars({ '--pop-origin': 'bottom center' })}
              className={cx('pop pointer-events-auto flex max-w-md items-center gap-3 rounded-2xl py-2 pr-2 pl-3 text-sm text-white shadow-[var(--shadow-pop)]', t.bad ? 'bg-danger-solid' : 'bg-slate-900/95 ring-1 ring-white/10 backdrop-blur-sm')}>
              {t.bad ? <TriangleAlert size={17} className="ml-0.5 shrink-0" aria-hidden="true" /> : <ToastTick />}
              <span className="py-0.5 pr-2">{t.text}</span>
              {t.action && <button type="button" onClick={() => { dismiss(t.id); t.action!.onClick(); }} className="min-h-8 shrink-0 rounded-lg bg-white/15 px-3 text-[13px] font-semibold hover:bg-white/25 max-sm:min-h-10">{t.action.label}</button>}
            </div>
          ))}
        </div>
      </HostCtx.Provider>
    </ToastCtx.Provider>
  );
}

/** Asks "are you sure?" in a window of our own. Outside the app shell it falls back to the browser's own box. */
export function useConfirm() {
  const host = useContext(HostCtx);
  return useCallback((o: ConfirmOpts) => new Promise<boolean>((resolve) => {
    if (!host) { resolve(window.confirm(o.title)); return; }
    host.ask({ kind: 'confirm', o, done: resolve });
  }), [host]);
}

/** Asks for one line (or a few lines) of text. Resolves to null when the person cancels. */
export function usePromptText() {
  const host = useContext(HostCtx);
  return useCallback((o: PromptOpts) => new Promise<string | null>((resolve) => {
    if (!host) { resolve(window.prompt(o.label, o.initial ?? '')); return; }
    host.ask({ kind: 'prompt', o, done: resolve });
  }), [host]);
}

/** Runs an action with a busy flag, showing any failure as a toast. */
export function useAction() {
  const toast = useToast();
  const [busy, setBusy] = useState(false);
  const run = useCallback(
    async <T,>(fn: () => Promise<T>, success?: string): Promise<T | undefined> => {
      setBusy(true);
      try {
        const out = await fn();
        if (success) toast(success);
        return out;
      } catch (e) {
        toast((e as Error).message, true);
        return undefined;
      } finally {
        setBusy(false);
      }
    },
    [toast],
  );
  return { busy, run };
}

/** Like useAction, but remembers which row is busy, so only that row's button spins. */
export function useRowAction<K = number>() {
  const toast = useToast();
  const [busyId, setBusyId] = useState<K | null>(null);
  const run = useCallback(
    async <T,>(id: K, fn: () => Promise<T>, success?: string): Promise<T | undefined> => {
      setBusyId(id);
      try {
        const out = await fn();
        if (success) toast(success);
        return out;
      } catch (e) {
        toast((e as Error).message, true);
        return undefined;
      } finally {
        setBusyId(null);
      }
    },
    [toast],
  );
  return { busyId, run };
}

/**
 * "Done" with Undo. The row leaves at once, and the save is sent only when the Undo time is over.
 * Put `.row-out` on rows in `leaving` and stop rendering rows in `gone`.
 */
export function useDeferredDone<K = number>(o: { send: (id: K) => Promise<unknown>; doneText: string; onSettled?: () => unknown; delay?: number }) {
  const host = useContext(HostCtx);
  const toast = useToast();
  const [leaving, setLeaving] = useState<ReadonlySet<K>>(() => new Set());
  const [gone, setGone] = useState<ReadonlySet<K>>(() => new Set());
  const opts = useRef(o);
  opts.current = o;
  const alive = useRef(true);
  type Batch = { ids: K[]; timer: number; moved: number; toast: number | null };
  const pending = useRef<Batch[]>([]);
  const drop = useCallback((ids: K[]) => {
    if (!alive.current) return;
    const without = (s: ReadonlySet<K>) => { const next = new Set(s); for (const id of ids) next.delete(id); return next; };
    setLeaving(without);
    setGone(without);
  }, []);
  const flush = useCallback(async (b: Batch) => {
    if (!pending.current.includes(b)) return;
    pending.current = pending.current.filter((x) => x !== b);
    clearTimeout(b.timer);
    if (b.toast != null) host?.dismiss(b.toast);
    let failed = '';
    await Promise.all(b.ids.map((id) => opts.current.send(id).catch((e: Error) => { failed = e.message || 'Could not save. Please try again.'; })));
    if (failed) toast(failed, true);
    try { await Promise.resolve(opts.current.onSettled?.()); } catch { /* The page shows its own load error. */ }
    drop(b.ids);
  }, [host, toast, drop]);
  const start = useCallback((ids: K[]) => {
    if (!ids.length) return;
    const delay = opts.current.delay ?? 4000;
    const add = (s: ReadonlySet<K>) => new Set([...s, ...ids]);
    setLeaving(add);
    const b: Batch = { ids, timer: 0, moved: 0, toast: null };
    b.moved = window.setTimeout(() => { if (alive.current && pending.current.includes(b)) setGone(add); }, 200);
    b.timer = window.setTimeout(() => void flush(b), delay);
    pending.current.push(b);
    const undo = () => {
      if (!pending.current.includes(b)) return;
      pending.current = pending.current.filter((x) => x !== b);
      clearTimeout(b.timer);
      clearTimeout(b.moved);
      drop(ids);
    };
    const toastOpts = { duration: delay, action: { label: 'Undo', onClick: undo } };
    if (host) b.toast = host.show(opts.current.doneText, toastOpts); else toast(opts.current.doneText, toastOpts);
  }, [host, toast, flush, drop]);
  useEffect(() => {
    alive.current = true;
    const flushAll = () => { for (const b of [...pending.current]) void flush(b); };
    const onHide = () => { if (document.visibilityState === 'hidden') flushAll(); };
    document.addEventListener('visibilitychange', onHide);
    window.addEventListener('pagehide', flushAll);
    return () => {
      alive.current = false;
      document.removeEventListener('visibilitychange', onHide);
      window.removeEventListener('pagehide', flushAll);
      flushAll();
    };
  }, [flush]);
  return { start, leaving, gone };
}
