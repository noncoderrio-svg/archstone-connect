import { ArrowRight } from 'lucide-react';
import { useId, useLayoutEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { Empty, Reveal, cx } from './ui.tsx';

export { Sparkline } from './ui.tsx';

type ChartTone = 1 | 2 | 3 | 4;
type MarkTone = 'ok' | 'warn' | 'danger' | 'brand' | 'muted';
const MARK: Record<MarkTone, string> = { ok: 'var(--ok)', warn: 'var(--warn)', danger: 'var(--danger)', brand: 'var(--brand)', muted: 'var(--muted)' };
const chartVar = (t: ChartTone | 'muted' = 1) => (t === 'muted' ? 'var(--muted)' : `var(--chart-${t})`);
const vars = (o: Record<string, string | number>) => o as CSSProperties;
/** A bar fill that brightens towards its end, in one hue. */
const barFill = (c: string) => `linear-gradient(90deg, color-mix(in srgb, ${c} 50%, var(--surface)), ${c})`;
const ROW_LINK = 'tile-row group/row -mx-2 block rounded-xl px-2 py-1.5 hover:bg-surface-2 focus-visible:bg-surface-2';
const Go = () => <ArrowRight size={13} className="tile-go text-muted group-hover/row:translate-x-0.5 group-hover/row:opacity-100" aria-hidden="true" />;

/** Horizontal bars in one hue: labels and values stay in text colours, the mark carries size. A row with a link opens that list. */
export function BarList<R extends { label: string; value: number }>({ rows, format = (v) => String(v), emptyTitle = 'No data yet', href, share, tone = 1 }: {
  rows: R[];
  format?: (v: number) => string;
  emptyTitle?: string;
  href?: (row: R) => string | undefined;
  share?: boolean;
  tone?: ChartTone;
}) {
  const max = Math.max(...rows.map((r) => r.value), 0);
  if (!max) return <Empty title={emptyTitle} />;
  const total = rows.reduce((t, r) => t + r.value, 0);
  return (
    <Reveal>
      <ul className="space-y-1 px-4 pb-4">
        {rows.map((r, i) => {
          const to = href?.(r);
          const body = (
            <>
              <span className="mb-1 flex items-baseline justify-between gap-3 text-[13px]">
                <span className="truncate text-body">{r.label}</span>
                <span className="flex shrink-0 items-center gap-1.5">
                  {share && <span className="num text-xs text-muted">{Math.round((r.value / total) * 100)}%</span>}
                  <span className="num font-medium text-ink">{format(r.value)}</span>
                  {to && <Go />}
                </span>
              </span>
              <span className="bar-track block h-2.5 rounded-full bg-surface-2 shadow-[inset_0_1px_2px_rgb(0_0_0/7%)]">
                <span className="bar-in block h-full rounded-full shadow-[0_2px_6px_-2px_var(--bar-c)]" style={vars({ width: `${Math.max(1.5, (r.value / max) * 100)}%`, background: barFill(chartVar(tone)), '--bar-c': chartVar(tone), '--i': i })} />
              </span>
            </>
          );
          return (
            <li key={r.label} title={`${r.label}: ${format(r.value)}`}>
              {to ? <Link to={to} className={ROW_LINK}>{body}</Link> : <div className="py-1.5">{body}</div>}
            </li>
          );
        })}
      </ul>
    </Reveal>
  );
}

/** Pipeline funnel: bar length per stage, and with `conversion` the share kept from the stage before. */
export function Funnel({ rows, href, conversion }: {
  rows: { stage: string; count: number }[];
  href?: (row: { stage: string; count: number }) => string | undefined;
  conversion?: boolean;
}) {
  const peak = Math.max(...rows.map((r) => r.count), 0);
  if (!peak) return <Empty title="No leads in the pipeline yet" />;
  const grid = cx('grid items-center gap-2 text-[13px]', conversion ? 'grid-cols-[minmax(0,8.5rem)_1fr_2.25rem_2.75rem] max-sm:grid-cols-[minmax(0,6.5rem)_1fr_2rem_2.5rem]' : 'grid-cols-[minmax(0,9.5rem)_1fr_2.25rem]');
  return (
    <Reveal>
      <ul className="space-y-0.5 px-4 pb-4">
        {rows.map((r, i) => {
          const to = href?.(r);
          const prev = i > 0 ? rows[i - 1].count : 0;
          const kept = i > 0 && prev > 0 ? `${Math.round((r.count / prev) * 100)}%` : '';
          const body = (
            <span className={grid}>
              <span className="truncate text-body">{r.stage}</span>
              <span className="bar-track block h-5 rounded-md bg-surface-2">
                <span className="bar-in block h-full rounded-md" style={vars({ width: r.count ? `${Math.max(2, (r.count / peak) * 100)}%` : 0, background: 'linear-gradient(90deg, var(--brand), var(--brand-2))', opacity: 1 - i * 0.07, '--i': i })} />
              </span>
              <span className="num text-right font-medium text-ink">{r.count}</span>
              {conversion && <span className="num text-right text-xs text-muted" title={kept ? `${kept} of the stage before` : undefined}>{kept}</span>}
            </span>
          );
          return (
            <li key={r.stage} title={`${r.stage}: ${r.count}`}>
              {to ? <Link to={to} className={ROW_LINK}>{body}</Link> : <div className="py-1.5">{body}</div>}
            </li>
          );
        })}
      </ul>
      {conversion && <p className="px-4 pb-3 text-xs text-muted">The small percent shows how many leads moved on from the stage before.</p>}
    </Reveal>
  );
}

/** A line chart over days. The first series is filled; a "muted" series is a dashed line. Always shows a text legend. */
export function AreaChart({ series, labels, height = 160, label }: {
  series: { label: string; points: number[]; tone?: ChartTone | 'muted' }[];
  labels?: string[];
  height?: number;
  label: string;
}) {
  const box = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(600);
  const fillId = `area-${useId().replace(/:/g, '')}`;
  useLayoutEffect(() => {
    const measure = () => { const w = box.current?.clientWidth; if (w) setWidth(w); };
    measure();
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, []);
  const n = Math.max(...series.map((s) => s.points.length), 0);
  if (n < 2) return <Empty title="Not enough days to draw yet" />;
  const max = Math.max(1, ...series.flatMap((s) => s.points));
  const pad = 6;
  const x = (i: number) => pad + (i / (n - 1)) * (width - pad * 2);
  const y = (v: number) => pad + (1 - v / max) * (height - pad * 2);
  const line = (pts: number[]) => pts.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)} ${y(p).toFixed(1)}`).join(' ');
  const ends = labels?.length ? [labels[0], labels[Math.floor((labels.length - 1) / 2)], labels[labels.length - 1]] : null;
  return (
    <Reveal className="px-4 pb-4">
      <ul className="mb-2 flex flex-wrap gap-x-5 gap-y-1 text-[13px]">
        {series.map((s) => (
          <li key={s.label} className="flex items-center gap-2">
            <svg width="18" height="8" aria-hidden="true"><line x1="1" y1="4" x2="17" y2="4" stroke={chartVar(s.tone)} strokeWidth="2.5" strokeLinecap="round" strokeDasharray={s.tone === 'muted' ? '4 4' : undefined} /></svg>
            <span className="text-body">{s.label}</span>
            <span className="num font-medium text-ink">{s.points.reduce((t, p) => t + p, 0).toLocaleString('en-IN')}</span>
          </li>
        ))}
      </ul>
      <div ref={box}>
        <svg width="100%" height={height} viewBox={`0 0 ${width} ${height}`} role="img" aria-label={label} className="block overflow-visible">
          <defs>
            <linearGradient id={fillId} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0" style={{ stopColor: chartVar(series[0]?.tone), stopOpacity: 0.3 }} />
              <stop offset="1" style={{ stopColor: chartVar(series[0]?.tone), stopOpacity: 0 }} />
            </linearGradient>
          </defs>
          {[0, 0.5, 1].map((f) => <line key={f} x1={pad} x2={width - pad} y1={y(max * f)} y2={y(max * f)} stroke="var(--line)" strokeWidth="1" strokeDasharray={f ? '3 5' : undefined} />)}
          {series.map((s, i) => {
            const d = line(s.points);
            if (s.tone === 'muted') return <path key={s.label} className="fade-late" d={d} fill="none" stroke="var(--muted)" strokeWidth="1.75" strokeDasharray="5 5" strokeLinecap="round" strokeLinejoin="round" />;
            return (
              <g key={s.label}>
                {i === 0 && <path className="fade-late" d={`${d} L${x(s.points.length - 1).toFixed(1)} ${y(0)} L${x(0).toFixed(1)} ${y(0)} Z`} fill={`url(#${fillId})`} />}
                <path className="draw" d={d} pathLength={1} fill="none" stroke={chartVar(s.tone)} strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" />
                {i === 0 && <circle className="fade-late" cx={x(s.points.length - 1)} cy={y(s.points[s.points.length - 1])} r="8" fill={chartVar(s.tone)} fillOpacity="0.16" />}
                {i === 0 && <circle className="fade-late" cx={x(s.points.length - 1)} cy={y(s.points[s.points.length - 1])} r="4" fill={chartVar(s.tone)} stroke="var(--surface)" strokeWidth="2" />}
              </g>
            );
          })}
        </svg>
      </div>
      {ends && <div className="mt-1 flex justify-between text-xs text-muted" aria-hidden="true">{ends.map((e, i) => <span key={i}>{e}</span>)}</div>}
      <p className="mt-1 text-xs text-muted">The highest day on this chart is <span className="num font-medium text-body">{max.toLocaleString('en-IN')}</span>.</p>
    </Reveal>
  );
}

interface Part { label: string; value: number; tone: MarkTone; to?: string }

function Legend({ parts, total }: { parts: Part[]; total: number }) {
  return (
    <ul className="min-w-0 flex-1 space-y-0.5">
      {parts.map((p) => {
        const body = (
          <>
            <span className="size-2.5 shrink-0 rounded-[4px] shadow-[0_0_0_3px_color-mix(in_srgb,currentColor_16%,transparent)]" style={{ background: MARK[p.tone], color: MARK[p.tone] }} aria-hidden="true" />
            <span className="min-w-0 flex-1 truncate text-body">{p.label}</span>
            {total > 0 && <span className="num text-xs text-muted">{Math.round((p.value / total) * 100)}%</span>}
            <span className="num font-medium text-ink">{p.value.toLocaleString('en-IN')}</span>
            {p.to && <Go />}
          </>
        );
        return (
          <li key={p.label} className="text-[13px]">
            {p.to
              ? <Link to={p.to} className={cx(ROW_LINK, 'flex min-h-9 items-center gap-2 max-sm:min-h-10')}>{body}</Link>
              : <span className="flex min-h-9 items-center gap-2">{body}</span>}
          </li>
        );
      })}
    </ul>
  );
}

/** A ring split into parts, with the legend always beside it. Parts and legend rows with `to` are links. */
export function Donut({ segments, size = 120, center, label }: { segments: Part[]; size?: number; center?: ReactNode; label: string }) {
  const total = segments.reduce((t, s) => t + Math.max(0, s.value), 0);
  const w = Math.max(10, Math.round(size / 9));
  const r = (size - w) / 2;
  const c = size / 2;
  let from = 0;
  return (
    <Reveal className="flex flex-wrap items-center gap-x-5 gap-y-3">
      <span className="relative inline-grid shrink-0 place-items-center" style={{ width: size, height: size }}>
        <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} role="img" aria-label={label}>
          <circle cx={c} cy={c} r={r} fill="none" stroke="var(--surface-2)" strokeWidth={w} />
          {total > 0 && segments.filter((s) => s.value > 0).map((s) => {
            const share = s.value / total;
            const arc = (
              <circle className="ring-arc" cx={c} cy={c} r={r} fill="none" stroke={MARK[s.tone]} strokeWidth={w} pathLength={1}
                transform={`rotate(${from * 360 - 90} ${c} ${c})`} style={vars({ '--v': Math.max(0.004, share - (segments.length > 1 ? 0.008 : 0)) })}>
                <title>{`${s.label}: ${s.value}`}</title>
              </circle>
            );
            from += share;
            return s.to ? <Link key={s.label} to={s.to} tabIndex={-1} aria-label={`${s.label}: ${s.value}`}>{arc}</Link> : <g key={s.label}>{arc}</g>;
          })}
        </svg>
        {center != null && <span className="pointer-events-none absolute inset-0 grid place-items-center text-center">{center}</span>}
      </span>
      <Legend parts={segments} total={total} />
    </Reveal>
  );
}

/** One bar split into parts. The legend, with the label and the number, shows unless `legend` is false. */
export function StackBar({ parts, legend = true, label }: { parts: Part[]; legend?: boolean; label: string }) {
  const total = parts.reduce((t, p) => t + Math.max(0, p.value), 0);
  return (
    <Reveal>
      <div className="bar-track h-3 rounded-full bg-surface-2" role="img" aria-label={label}>
        {total > 0 && (
          <div className="bar-in flex h-full gap-px">
            {parts.filter((p) => p.value > 0).map((p) => {
              const style = { flexGrow: p.value, flexBasis: 0, background: MARK[p.tone] };
              return p.to
                ? <Link key={p.label} to={p.to} tabIndex={-1} title={`${p.label}: ${p.value}`} aria-label={`${p.label}: ${p.value}`} style={style} className="block h-full min-w-1 first:rounded-l-full last:rounded-r-full hover:opacity-80" />
                : <span key={p.label} title={`${p.label}: ${p.value}`} style={style} className="block h-full min-w-1 first:rounded-l-full last:rounded-r-full" />;
            })}
          </div>
        )}
      </div>
      {legend && <div className="mt-2 flex"><Legend parts={parts} total={total} /></div>}
    </Reveal>
  );
}
