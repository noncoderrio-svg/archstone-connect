import { ArrowRight } from 'lucide-react';
import { useId, useLayoutEffect, useRef, useState, type CSSProperties, type PointerEvent, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { lakhs as formatLakhs } from '../lib/format.ts';
import { Empty, Reveal, cx } from './ui.tsx';

export { Sparkline } from './ui.tsx';

type ChartTone = 1 | 2 | 3 | 4;
type MarkTone = 'ok' | 'warn' | 'danger' | 'brand' | 'muted';
const MARK: Record<MarkTone, string> = { ok: 'var(--ok)', warn: 'var(--warn)', danger: 'var(--danger)', brand: 'var(--brand)', muted: 'var(--muted)' };
const chartVar = (t: ChartTone | 'muted' = 1) => (t === 'muted' ? 'var(--muted)' : `var(--chart-${t})`);
/** Added-up lakhs can come out as 24.200000000000003, so they are rounded to two decimals before they are shown. */
export const lakhs = (v?: number | null) => (v == null ? '–' : formatLakhs(Math.round(v * 100) / 100));

/** 528 becomes "8h 48m", so nobody has to divide by sixty. */
export const minutesText = (m: number | null | undefined) => {
  if (m == null) return '–';
  const t = Math.round(m);
  if (t < 60) return `${t} min`;
  if (t < 1440) return `${Math.floor(t / 60)}h${t % 60 ? ` ${t % 60}m` : ''}`;
  return `${Math.floor(t / 1440)}d${Math.floor((t % 1440) / 60) ? ` ${Math.floor((t % 1440) / 60)}h` : ''}`;
};
const vars = (o: Record<string, string | number>) => o as CSSProperties;
/** A bar fill that brightens a little towards its end, in one hue. */
const barFill = (c: string) => `linear-gradient(90deg, color-mix(in srgb, ${c} 72%, var(--surface)), ${c})`;
const ROW_LINK = 'tile-row group/row -mx-2 block rounded-xl px-2 py-1.5 max-sm:py-2.5 hover:bg-surface-2 focus-visible:bg-surface-2';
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
                  <span className="num text-sm font-semibold text-ink">{format(r.value)}</span>
                  {to && <Go />}
                </span>
              </span>
              <span className="bar-track block h-2 rounded-full bg-surface-2">
                <span className="bar-in block h-full rounded-full" style={vars({ width: `${Math.max(1.5, (r.value / max) * 100)}%`, background: barFill(chartVar(tone)), '--i': i })} />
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

/** Pipeline funnel: bar length per stage, and with `conversion` each stage's share of the leads shown. A stage holds the leads that are in it now, so the share is not a conversion rate from the stage before. */
export function Funnel({ rows, href, conversion }: {
  rows: { stage: string; count: number }[];
  href?: (row: { stage: string; count: number }) => string | undefined;
  conversion?: boolean;
}) {
  const peak = Math.max(...rows.map((r) => r.count), 0);
  const total = rows.reduce((t, r) => t + r.count, 0);
  if (!peak) return <Empty title="No leads in the pipeline yet" />;
  const grid = cx('grid items-center gap-2 text-[13px]', conversion ? 'grid-cols-[minmax(0,8.5rem)_1fr_2.25rem_2.75rem] max-sm:grid-cols-[minmax(0,6.5rem)_1fr_2rem_2.5rem]' : 'grid-cols-[minmax(0,9.5rem)_1fr_2.25rem]');
  return (
    <Reveal>
      <ul className="space-y-0.5 px-4 pb-4">
        {rows.map((r, i) => {
          const to = href?.(r);
          const share = `${Math.round((r.count / total) * 100)}%`;
          const prev = i > 0 ? rows[i - 1].count : 0;
          const versus = prev > 0 ? `, and ${Math.round((r.count / prev) * 100)}% of the number in ${rows[i - 1].stage}` : '';
          const body = (
            <span className={grid}>
              <span className="truncate text-body">{r.stage}</span>
              <span className="bar-track block h-6 rounded-lg bg-surface-2">
                <span className="bar-in block h-full rounded-lg" style={vars({ width: r.count ? `${Math.max(2, (r.count / peak) * 100)}%` : 0, background: barFill(r.stage === 'Booked' ? 'var(--ok)' : 'var(--brand)'), '--i': i })} />
              </span>
              <span className={cx('num text-right text-[15px] font-bold', r.count ? 'text-ink' : 'text-muted')}>{r.count}</span>
              {conversion && <span className="num text-right text-xs text-muted" title={`${share} of these leads${versus}`}>{share}</span>}
            </span>
          );
          return (
            <li key={r.stage} title={`${r.stage}: ${r.count}`}>
              {to ? <Link to={to} className={ROW_LINK}>{body}</Link> : <div className="py-1.5">{body}</div>}
            </li>
          );
        })}
      </ul>
      {conversion && <p className="px-4 pb-3 text-xs text-muted">The small percent is each stage's share of these leads.</p>}
    </Reveal>
  );
}

/** A line chart over days. The first series is filled; a "muted" series is a dashed line. The legend shows the totals, and the numbers of one day while a finger or the pointer is on it. */
export function AreaChart({ series, labels, height = 160, label }: {
  series: { label: string; points: number[]; tone?: ChartTone | 'muted' }[];
  labels?: string[];
  height?: number;
  label: string;
}) {
  const box = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(600);
  const [day, setDay] = useState<number | null>(null);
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
  const pick = (e: PointerEvent<SVGSVGElement>) => {
    const r = e.currentTarget.getBoundingClientRect();
    setDay(Math.max(0, Math.min(n - 1, Math.round(((e.clientX - r.left - pad) / (r.width - pad * 2)) * (n - 1)))));
  };
  const main = series[0];
  const best = main.points.indexOf(Math.max(...main.points));
  const ends = labels?.length ? [labels[0], labels[Math.floor((labels.length - 1) / 2)], labels[labels.length - 1]] : null;
  return (
    <Reveal className="px-4 pb-4">
      <ul className="mb-2 flex flex-wrap items-baseline gap-x-5 gap-y-1 text-[13px]">
        {series.map((s) => (
          <li key={s.label} className="flex items-baseline gap-2">
            <svg width="18" height="8" className="self-center" aria-hidden="true"><line x1="1" y1="4" x2="17" y2="4" stroke={chartVar(s.tone)} strokeWidth="2.5" strokeLinecap="round" strokeDasharray={s.tone === 'muted' ? '4 4' : undefined} /></svg>
            <span className="num text-xl font-bold text-ink">{(day == null ? s.points.reduce((t, p) => t + p, 0) : s.points[day] ?? 0).toLocaleString('en-IN')}</span>
            <span className="text-muted">{s.label}</span>
          </li>
        ))}
        <li className="ml-auto text-xs text-muted">{day == null ? 'Total' : labels?.[day] ?? `Day ${day + 1}`}</li>
      </ul>
      <div ref={box}>
        <svg width="100%" height={height} viewBox={`0 0 ${width} ${height}`} role="img" aria-label={label} className="block touch-pan-y overflow-visible" onPointerMove={pick} onPointerDown={pick} onPointerLeave={() => setDay(null)}>
          <defs>
            <linearGradient id={fillId} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0" style={{ stopColor: chartVar(series[0]?.tone), stopOpacity: 0.3 }} />
              <stop offset="1" style={{ stopColor: chartVar(series[0]?.tone), stopOpacity: 0 }} />
            </linearGradient>
          </defs>
          {[0, 0.5, 1].map((f) => <line key={f} x1={pad} x2={width - pad} y1={y(max * f)} y2={y(max * f)} stroke="var(--line)" strokeWidth="1" strokeDasharray={f ? '3 5' : undefined} />)}
          {day != null && <line x1={x(day)} x2={x(day)} y1={pad} y2={height - pad} stroke="var(--muted)" strokeWidth="1" />}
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
          {day != null && series.map((s) => <circle key={s.label} cx={x(day)} cy={y(s.points[day] ?? 0)} r="4.5" fill={chartVar(s.tone)} stroke="var(--surface)" strokeWidth="2" />)}
        </svg>
      </div>
      {ends && <div className="mt-1 flex justify-between text-xs text-muted" aria-hidden="true">{ends.map((e, i) => <span key={i}>{e}</span>)}</div>}
      {main.points[best] > 0 && <p className="mt-1.5 text-xs text-muted">Best day for {main.label.toLowerCase()}: <span className="num font-semibold text-body">{main.points[best].toLocaleString('en-IN')}</span>{labels?.[best] ? ` on ${labels[best]}` : ''}.</p>}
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
            <span className="size-2.5 shrink-0 rounded-[4px]" style={{ background: MARK[p.tone] }} aria-hidden="true" />
            <span className="min-w-0 flex-1 truncate text-body">{p.label}</span>
            {total > 0 && <span className="num text-xs text-muted">{Math.round((p.value / total) * 100)}%</span>}
            <span className="num min-w-6 text-right text-sm font-semibold text-ink">{p.value.toLocaleString('en-IN')}</span>
            {p.to && <Go />}
          </>
        );
        return (
          <li key={p.label} className="text-[13px]">
            {p.to
              ? <Link to={p.to} className={cx(ROW_LINK, 'flex min-h-9 items-center gap-2 max-sm:min-h-11')}>{body}</Link>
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
