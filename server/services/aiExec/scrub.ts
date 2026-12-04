// Everything a tool returns passes through here before the AI sees it.
// 1. Contact and identity details are hidden, even inside free text (notes, messages, activity lines).
// 2. Stored times are UTC; the AI talks India time, so full timestamps are turned into "YYYY-MM-DD HH:MM IST".

/** Keys that never go to the AI at all. */
const DROP_KEY = /^(phone|phones|alt_phone|mobile|whatsapp(_number)?|email|emails|kyc_.*|pan|pan_.*|aadhaar.*|password.*|token.*|secret.*)$/i;
const TIMESTAMP = /^(\d{4}-\d{2}-\d{2})[ T](\d{2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?Z?$/;
const DATE_ONLY = /^\d{4}-\d{2}-\d{2}$/;
// Letters include combining marks, so addresses in Indian scripts ("x@ड.भारत") are caught too.
const EMAIL = /[\p{L}\p{M}\p{N}._%+-]+@[\p{L}\p{M}\p{N}-]+(?:\.[\p{L}\p{M}\p{N}-]+)*\.[\p{L}\p{M}]{2,}/giu;
// Ten or more digits (any script: Latin, Devanagari, full-width), with +, brackets, spaces, dashes, dots or slashes
// between them, even glued to letters ("ph9876543210"): phone, Aadhaar and account numbers.
const LONG_NUMBER = /(?<!\p{Nd})\+?\(?\p{Nd}(?:[\s\-./()]{0,2}\p{Nd}){9,15}(?!\p{Nd})/gu;
// PAN: 5 letters, 4 digits, 1 letter; the 4th letter is the holder type (P person, C company, ...), which keeps
// words such as "Tower1234B" out. Any case, with or without spaces or dashes.
const PAN = /(?<![\p{L}\p{N}])[A-Z]{3}[ABCFGHJLPT][A-Z][\s-]?\d{4}[\s-]?[A-Z](?![\p{L}\p{N}])/giu;
// Dates and times typed into notes are kept as written; they are protected while numbers are hidden.
const DATE_TOKEN = /\b(?:\d{4}-\d{2}-\d{2}(?:[ T]\d{2}:\d{2}(?::\d{2})?)?|\d{1,2}[/.-]\d{1,2}[/.-]\d{2,4}(?:,?\s\d{1,2}[:.]\d{2})?)\b/g;

/** A stored UTC time as India time, or null when the text is not a full timestamp. */
export function toIst(value: string): string | null {
  const m = TIMESTAMP.exec(value);
  if (!m) return null;
  const ms = Date.parse(`${m[1]}T${m[2]}:${m[3]}:${m[4] ?? '00'}Z`);
  if (Number.isNaN(ms)) return null;
  return `${new Date(ms + 330 * 60000).toISOString().slice(0, 16).replace('T', ' ')} IST`;
}

/** A stored UTC time ("YYYY-MM-DD HH:MM:SS", no zone) in milliseconds; NaN when empty or unreadable. */
export const msOf = (stored: string | null | undefined) => (stored ? Date.parse(`${stored.replace(' ', 'T')}Z`) : Number.NaN);

export function hideDetails(text: string): string {
  const kept: string[] = [];
  const marked = text.replace(DATE_TOKEN, (d) => `\u0000${kept.push(d) - 1}\u0000`);
  return marked.replace(EMAIL, '[email hidden]').replace(PAN, '[ID hidden]').replace(LONG_NUMBER, '[number hidden]')
    .replace(/\u0000(\d+)\u0000/g, (_m, i) => kept[Number(i)] ?? '');
}

/** A copy of a tool result that is safe to hand to the AI. Empty fields of objects are dropped. */
export function forAi(value: unknown, depth = 0): unknown {
  if (depth > 12) return null;
  if (typeof value === 'string') {
    const ist = toIst(value);
    if (ist) return ist;
    return DATE_ONLY.test(value) ? value : hideDetails(value);
  }
  if (Array.isArray(value)) return value.map((v) => forAi(v, depth + 1));
  if (value && typeof value === 'object') {
    const out: Record<string, unknown> = {};
    // Release G: empty fields (null, missing, blank text) are left out, so the AI reads less.
    for (const [k, v] of Object.entries(value)) if (!DROP_KEY.test(k) && v !== null && v !== undefined && v !== '') out[k] = forAi(v, depth + 1);
    return out;
  }
  return value;
}

/** Free-text arguments (a message, a note, a reason): admins read this log, so only their length is kept. */
const FREE_TEXT_ARGS = new Set(['text', 'notes', 'note', 'reason']);
/**
 * Arguments as logged in ai_tool_calls (read and change tools alike): free text dropped, every other string scrubbed
 * BEFORE it is shortened (so a phone number cut in half is still hidden).
 */
export const storedArgs = (args: unknown) =>
  JSON.stringify(args ?? {}, (k, v) => {
    if (typeof v === 'number' || typeof v === 'bigint') {
      // A phone or Aadhaar sent as a JSON number is hidden too; ordinary numbers (ids, limits) are kept as numbers.
      const h = hideDetails(String(v));
      return h === String(v) ? v : h;
    }
    if (typeof v !== 'string') return v;
    if (FREE_TEXT_ARGS.has(k)) return `[${v.length} chars]`;
    const h = hideDetails(v);
    return h.length > 80 ? `${h.slice(0, 80)}…` : h;
  }).slice(0, 2000);
