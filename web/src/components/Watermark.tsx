import { useEffect, useState } from 'react';
import { useAuth } from '../lib/auth.tsx';

/** "30 Nov 2026, 14:05" in India time, whatever the computer's own zone. */
function stamp(ms: number) {
  return new Intl.DateTimeFormat('en-IN', { timeZone: 'Asia/Kolkata', day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false }).format(ms);
}

const escape = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

/**
 * A faint line with the signed-in person's name, phone and the time, repeated across every page.
 * A browser cannot stop screenshots, but any screenshot that leaks now shows who took it and when.
 * It never catches taps or clicks. An admin switches it in Settings, Security.
 */
export function Watermark() {
  const { user, screen } = useAuth();
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 60_000);
    return () => clearInterval(t);
  }, []);
  if (!user || !screen?.watermark) return null;
  const text = escape([user.name, user.phone, stamp(now)].filter(Boolean).join(' · '));
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="420" height="220"><text x="0" y="120" transform="rotate(-24 210 110)" font-family="system-ui,sans-serif" font-size="15" fill="rgba(128,128,128,0.16)">${text}</text></svg>`;
  return (
    <div
      aria-hidden="true"
      data-watermark
      className="pointer-events-none fixed inset-0 z-[9999] select-none print:block"
      style={{ backgroundImage: `url("data:image/svg+xml;utf8,${encodeURIComponent(svg)}")`, backgroundRepeat: 'repeat' }}
    />
  );
}
