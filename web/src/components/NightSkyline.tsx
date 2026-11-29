// The animated city behind the dashboard greeting, in the spirit of the Archstone HRMS sign-in page:
// dark buildings whose windows light up one by one in warm orange, a crane whose arm swings slowly,
// a glowing low sun and, in dark mode, a few twinkling stars. Only transform and opacity move,
// and everything holds still for people who ask for less motion (see .sky-* in styles.css).

type Tower = { x: number; w: number; h: number };
const BASE = 150;
const TOWERS: Tower[] = [
  { x: 6, w: 34, h: 58 }, { x: 44, w: 26, h: 86 }, { x: 74, w: 40, h: 70 }, { x: 118, w: 30, h: 104 },
  { x: 152, w: 44, h: 78 }, { x: 200, w: 28, h: 120 }, { x: 232, w: 38, h: 92 }, { x: 274, w: 30, h: 66 },
  { x: 308, w: 46, h: 98 }, { x: 358, w: 34, h: 74 }, { x: 396, w: 40, h: 110 }, { x: 440, w: 30, h: 62 },
];

/** A fixed pattern of windows, so the picture is the same on every visit. */
function windows() {
  const out: { x: number; y: number; d: number; on: boolean }[] = [];
  let n = 0;
  for (const t of TOWERS) {
    const cols = Math.max(2, Math.floor((t.w - 8) / 8));
    const rows = Math.floor((t.h - 12) / 11);
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        n++;
        const seed = (n * 37 + r * 11 + c * 7) % 10;
        out.push({ x: t.x + 5 + c * 8, y: BASE - t.h + 8 + r * 11, d: (n * 0.137) % 4.2, on: seed < 5 });
      }
    }
  }
  return out;
}
const WINDOWS = windows();
const STARS = [[30, 18], [96, 10], [150, 28], [262, 14], [330, 24], [420, 12], [470, 30], [210, 6]];

export function NightSkyline({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 480 150" className={className} preserveAspectRatio="xMaxYMax meet" aria-hidden="true" focusable="false">
      <defs>
        <radialGradient id="sky-sun" cx="50%" cy="50%" r="50%">
          <stop offset="0%" stopColor="#ffd08a" />
          <stop offset="55%" stopColor="#ff8a3d" />
          <stop offset="100%" stopColor="#ff8a3d" stopOpacity="0" />
        </radialGradient>
        <linearGradient id="sky-tower" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor="#1d2029" stopOpacity="0.55" />
          <stop offset="100%" stopColor="#0d0f14" stopOpacity="0.78" />
        </linearGradient>
      </defs>

      {/* Stars, shown in dark mode only. */}
      <g className="sky-stars">
        {STARS.map(([x, y], i) => <circle key={i} cx={x} cy={y} r="1.1" fill="#fff" className="sky-star" style={{ animationDelay: `${i * 0.7}s` }} />)}
      </g>

      {/* The low sun with its slow glow. */}
      <circle cx="372" cy="70" r="42" fill="url(#sky-sun)" className="sky-glow" />
      <circle cx="372" cy="70" r="17" fill="#ff9a4d" opacity="0.9" />

      {/* The crane: mast, then an arm that swings around the top of the mast. */}
      <g stroke="#ffb27a" strokeOpacity="0.55" strokeWidth="1.4" strokeLinecap="round" fill="none">
        <path d="M216 30V-2M210 30h12" />
        <g className="sky-crane">
          <path d="M216 2H168M216 2h22M216 2l-40 6M216 2l18 6" />
          <path d="M176 2v16" strokeDasharray="2 2" />
          <rect x="171" y="18" width="10" height="7" rx="1" fill="#ff8a3d" fillOpacity="0.85" stroke="none" />
        </g>
      </g>

      {/* Buildings. */}
      {TOWERS.map((t, i) => (
        <rect key={i} x={t.x} y={BASE - t.h} width={t.w} height={t.h} rx="1.5" fill="url(#sky-tower)" />
      ))}

      {/* Windows: the lit ones come on one by one, then a few flicker now and then. */}
      {WINDOWS.map((w, i) => (
        <rect key={i} x={w.x} y={w.y} width="4.5" height="5.5" rx="0.8"
          fill={w.on ? '#ffb15c' : '#ffffff'} className={w.on ? 'sky-win' : undefined}
          opacity={w.on ? undefined : 0.07} style={w.on ? { animationDelay: `${w.d}s` } : undefined} />
      ))}
    </svg>
  );
}
