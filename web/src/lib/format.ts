// The server stores UTC as "YYYY-MM-DD HH:MM:SS". Staff always see India time.
const toDate = (s: string) => new Date(s.includes('T') ? s : `${s.replace(' ', 'T')}Z`);
const TZ = 'Asia/Kolkata';

export const dateTime = (s?: string | null) =>
  s ? toDate(s).toLocaleString('en-IN', { timeZone: TZ, day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' }) : '—';

export const timeOnly = (s?: string | null) =>
  s ? toDate(s).toLocaleTimeString('en-IN', { timeZone: TZ, hour: 'numeric', minute: '2-digit' }) : '—';

export function timeAgo(s?: string | null) {
  if (!s) return '—';
  const mins = Math.round((Date.now() - toDate(s).getTime()) / 60000);
  if (mins < 1) return 'now';
  if (mins < 60) return `${mins}m`;
  const hours = Math.round(mins / 60);
  if (hours < 24) return `${hours}h`;
  return `${Math.round(hours / 24)}d`;
}

export const ago = (s?: string | null) => { const t = timeAgo(s); return t === 'now' ? 'just now' : `${t} ago`; };

export const isOverdue = (s?: string | null) => Boolean(s && toDate(s).getTime() < Date.now());

// ---------- Friendly dates and "how late" labels ----------
const IST_MS = 5.5 * 3600000;
const istDay = (ms: number) => new Date(ms + IST_MS).toISOString().slice(0, 10);
type TimeTone = 'danger' | 'warn' | 'muted';

/** "12 Dec 2026". A date with no time is printed as that calendar day, with no time-zone shift. */
export function prettyDate(s?: string | null) {
  if (!s) return '';
  const day = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
  const opts = { day: 'numeric', month: 'short', year: 'numeric' } as const;
  if (day) return new Date(Date.UTC(Number(day[1]), Number(day[2]) - 1, Number(day[3]))).toLocaleDateString('en-IN', { ...opts, timeZone: 'UTC' });
  return toDate(s).toLocaleDateString('en-IN', { ...opts, timeZone: TZ });
}

/** "Today 4:30 pm", "Tomorrow 10:00 am" or "12 Dec, 10:00 am", by the India calendar. */
function dayAndTime(s: string, at: number, now: number) {
  const day = istDay(at);
  if (day === istDay(now)) return `Today ${timeOnly(s)}`;
  if (day === istDay(now + 86400000)) return `Tomorrow ${timeOnly(s)}`;
  return `${toDate(s).toLocaleDateString('en-IN', { timeZone: TZ, day: 'numeric', month: 'short' })}, ${timeOnly(s)}`;
}

/** True when the time falls on today's date in India. */
export const isToday = (s?: string | null) => Boolean(s) && istDay(toDate(s!).getTime()) === istDay(Date.now());

/** How late a follow-up is, or when it is due. */
export function dueLabel(dueAt?: string | null): { text: string; tone: TimeTone } {
  if (!dueAt) return { text: '—', tone: 'muted' };
  const at = toDate(dueAt).getTime();
  const now = Date.now();
  if (at < now) {
    const mins = Math.max(1, Math.round((now - at) / 60000));
    const text = mins < 60 ? `${mins} min late` : mins < 1440 ? `${Math.floor(mins / 60)}h late` : `${Math.floor(mins / 1440)}d late`;
    return { text, tone: 'danger' };
  }
  const mins = Math.ceil((at - now) / 60000);
  if (mins <= 60) return { text: `due in ${Math.max(1, mins)} min`, tone: 'warn' };
  return { text: dayAndTime(dueAt, at, now), tone: 'muted' };
}

/** When an event such as a site visit happens, counted from now. */
export function timeUntil(when?: string | null): { text: string; tone: TimeTone } {
  if (!when) return { text: '—', tone: 'muted' };
  const at = toDate(when).getTime();
  const now = Date.now();
  const mins = Math.round(Math.abs(at - now) / 60000);
  const sameDay = istDay(at) === istDay(now);
  if (at >= now) {
    if (mins <= 60) return { text: `in ${Math.max(1, mins)} min`, tone: 'warn' };
    return { text: sameDay ? `in ${Math.floor(mins / 60)}h` : dayAndTime(when, at, now), tone: 'muted' };
  }
  if (mins < 60) return { text: `${Math.max(1, mins)} min ago`, tone: 'muted' };
  if (sameDay || mins < 1440) return { text: `${Math.floor(mins / 60)}h ago`, tone: 'muted' };
  return { text: `${toDate(when).toLocaleDateString('en-IN', { timeZone: TZ, day: 'numeric', month: 'short' })}, ${timeOnly(when)}`, tone: 'muted' };
}

/** A visit whose time passed more than 30 minutes ago without the customer arriving. */
export const visitLate = (status: string, scheduledAt: string) =>
  ['Scheduled', 'Confirmed'].includes(status) && toDate(scheduledAt).getTime() < Date.now() - 30 * 60000;

/** A visit in the next 48 hours that the customer has not confirmed yet. */
export const visitToConfirm = (status: string, scheduledAt: string) =>
  status === 'Scheduled' && toDate(scheduledAt).getTime() - Date.now() < 48 * 3600000 && !visitLate(status, scheduledAt);

/** Change from an earlier number as a signed, rounded percent. Null when there is nothing to compare with. */
export const delta = (now: number, prev: number): number | null => (prev ? Math.round(((now - prev) / prev) * 100) : null);

/** A part of a whole as a rounded percent. 0 when the whole is 0. */
export const pct = (part: number, whole: number) => (whole ? Math.round((part / whole) * 100) : 0);

/** Converts a browser datetime-local value to the server's UTC format. */
export const localToUtc = (value: string) => new Date(value).toISOString().slice(0, 19).replace('T', ' ');

export const lakhs = (v?: number | null) => {
  if (v === null || v === undefined) return '—';
  if (v === 0) return '₹0';
  return v >= 100 ? `₹${(v / 100).toFixed(2).replace(/\.?0+$/, '')} Cr` : `₹${v} L`;
};

/** Full rupee figure from a lakhs value, for receipts and cost sheets. */
export const fullRupees = (l: number) => '₹' + Math.round(l * 100000).toLocaleString('en-IN');

export const inr = (v?: number | null) => (v === null || v === undefined ? '—' : `₹${Math.round(v).toLocaleString('en-IN')}`);

export const initials = (name: string) =>
  name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]?.toUpperCase()).join('');

export const stripPhone = (phone: string) => phone.replace(/\D/g, '');

/** A link that opens Google Calendar with the event filled in. Needs no Google set-up. */
export function googleCalendarLink(title: string, location: string, startUtc: string) {
  const start = toDate(startUtc);
  const end = new Date(start.getTime() + 3600000);
  const stamp = (d: Date) => d.toISOString().replace(/[-:]|\.\d{3}/g, '');
  const params = new URLSearchParams({ action: 'TEMPLATE', text: title, location, dates: `${stamp(start)}/${stamp(end)}` });
  return `https://calendar.google.com/calendar/render?${params}`;
}

/** Downloads a contact card, which any phone can import. */
export function downloadVcard(lead: { name: string; phone: string; email?: string }) {
  const lines = ['BEGIN:VCARD', 'VERSION:3.0', `FN:${lead.name}`, `TEL;TYPE=CELL:${lead.phone}`, ...(lead.email ? [`EMAIL:${lead.email}`] : []), 'ORG:Archstone lead', 'END:VCARD'];
  const url = URL.createObjectURL(new Blob([lines.join('\r\n')], { type: 'text/vcard' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = `${lead.name.replace(/[^\w ]+/g, '')}.vcf`;
  link.click();
  URL.revokeObjectURL(url);
}

/** "+919000010000" becomes "+91 90000 10000". Masked numbers are left alone. */
export const prettyPhone = (phone: string) => phone.replace(/^\+91(\d{5})(\d{5})$/, '+91 $1 $2');

/** Small CSV reader that handles quoted cells, for the import screen. */
export function parseCsv(text: string): Record<string, string>[] {
  const rows: string[][] = [];
  let cell = '';
  let row: string[] = [];
  let quoted = false;
  const input = text.replace(/^﻿/, '');
  for (let i = 0; i < input.length; i++) {
    const c = input[i];
    if (quoted) {
      if (c === '"' && input[i + 1] === '"') { cell += '"'; i++; }
      else if (c === '"') quoted = false;
      else cell += c;
    } else if (c === '"') quoted = true;
    else if (c === ',') { row.push(cell); cell = ''; }
    else if (c === '\n') { row.push(cell.replace(/\r$/, '')); rows.push(row); row = []; cell = ''; }
    else cell += c;
  }
  if (cell || row.length) { row.push(cell.replace(/\r$/, '')); rows.push(row); }
  const [header, ...body] = rows;
  if (!header) return [];
  const keys = header.map((h) => h.trim().toLowerCase().replace(/\s+/g, '_'));
  return body
    .filter((r) => r.some((c) => c.trim()))
    .map((r) => Object.fromEntries(keys.map((k, i) => [k, (r[i] ?? '').trim()])));
}
