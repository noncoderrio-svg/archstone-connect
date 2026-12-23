import type { CSSProperties, ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { CountUp, cx } from './ui.tsx';

export interface Figure {
  key: string;
  label: string;
  value: number | string;
  /** One short line under the label, hidden on phones. */
  hint?: string;
  /** Only for meaning: danger = late or needs someone now, ok = finished well. Zero is always quiet. */
  tone?: 'danger' | 'ok';
  icon?: ReactNode;
  /** Makes the figure a filter button. `active` marks the chosen one. */
  onClick?: () => void;
  active?: boolean;
  to?: string;
}

/**
 * One calm row of large figures with small labels, instead of a row of separate tiles.
 * Figures with `onClick` work as filters. On phones, `phoneCols` figures share a row (default: all of them).
 */
export function FigureStrip({ label, figures, phoneCols, className }: { label: string; figures: Figure[]; phoneCols?: 2 | 3; className?: string }) {
  const cols = phoneCols === 2 ? 'max-sm:grid-cols-2' : phoneCols === 3 ? 'max-sm:grid-cols-3' : 'max-sm:grid-cols-[repeat(var(--n),minmax(0,1fr))]';
  return (
    <div role="group" aria-label={label} style={{ '--n': figures.length } as CSSProperties}
      className={cx('card grid gap-1 rounded-2xl border border-line/80 bg-surface p-1.5 sm:grid-cols-[repeat(var(--n),minmax(0,1fr))]', cols, className)}>
      {figures.map((f) => {
        const quiet = f.value === 0 || f.value === '—';
        const body = (
          <>
            <span className={cx('num block text-[30px] leading-none font-bold tracking-[-0.03em] max-sm:text-[25px]', quiet ? 'text-muted' : f.tone === 'danger' ? 'text-danger' : f.tone === 'ok' ? 'text-ok-ink' : 'text-ink')}>
              {typeof f.value === 'number' ? <CountUp value={f.value} duration={320} /> : f.value}
            </span>
            <span className={cx('mt-1.5 flex min-w-0 items-center gap-1 text-[13px] leading-tight max-sm:text-xs', f.active ? 'font-semibold text-ink' : 'text-muted')}>
              {f.icon && <span className={cx('shrink-0 max-sm:hidden', !quiet && f.tone === 'danger' && 'text-danger')} aria-hidden="true">{f.icon}</span>}
              <span className="min-w-0">{f.label}</span>
            </span>
            {f.hint && <span className="mt-0.5 block text-xs text-muted max-sm:hidden">{f.hint}</span>}
            {f.active && <span aria-hidden="true" className="brand-grad absolute inset-x-4 bottom-0 h-[3px] rounded-full max-sm:inset-x-2.5" />}
          </>
        );
        const cls = cx('relative flex min-w-0 flex-col items-start rounded-[0.9rem] px-3.5 pt-3 pb-3 text-left max-sm:px-2.5', f.active && 'bg-surface-2', (f.onClick || f.to) && 'press min-h-11 hover:bg-surface-2');
        if (f.to) return <Link key={f.key} to={f.to} className={cls}>{body}</Link>;
        if (f.onClick) return <button key={f.key} type="button" aria-pressed={Boolean(f.active)} onClick={f.onClick} className={cls}>{body}</button>;
        return <div key={f.key} className={cls}>{body}</div>;
      })}
    </div>
  );
}
