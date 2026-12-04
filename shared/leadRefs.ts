// Lead references in AI answers (Release G): "Rahul Sharma (#123)" becomes a link to the lead's page.
// Pure functions, shared by the browser and the tests.

export type LeadRefPart = { kind: 'text'; text: string } | { kind: 'lead'; text: string; id: number; name: string | null };

/** The link for a lead id. */
export const leadHref = (id: number) => `/leads/${id}`;

const LATIN_WORD = "[A-Z][\\p{L}\\p{M}'’.-]*";
const DEVA_WORD = '[\\u0900-\\u0963\\u0971-\\u097F]+';
const NAME = `(?:${LATIN_WORD}(?:[ \\t]+${LATIN_WORD}){0,4}|${DEVA_WORD}(?:[ \\t]+${DEVA_WORD}){0,2})`;
// "Name (#12)", "Name (lead #12)", "Name [#12]", "(#12, #13)", or "lead #12". A bare "#12" is not a lead: the model
// also writes "Action #12", "Booking #45" or "Flat #304", which are other things.
const REF = new RegExp(
  `(?:(${NAME})[ \\t]*)?([(\\[])[ \\t]*(?:[Ll]ead[ \\t]*)?#[ \\t]*(\\d{1,9})((?:[ \\t]*,[ \\t]*#[ \\t]*\\d{1,9})*)[ \\t]*([)\\]])|(?<=(?<![\\p{L}\\p{N}])(?:[Ll]ead|लीड)[ \\t]*)#(\\d{1,9})(?![\\p{L}\\p{N}])`,
  'gu',
);
/** Words for things that are not leads: an id right after one of them ("Booking (#45)", "flat #304") is never a lead link. */
export const NOT_LEAD_WORDS = new Set(['action', 'actions', 'booking', 'bookings', 'task', 'tasks', 'visit', 'visits', 'flat', 'flats',
  'unit', 'units', 'tower', 'towers', 'payment', 'payments', 'receipt', 'receipts', 'project', 'projects', 'plot', 'plots', 'room',
  'staff', 'invoice', 'order', 'card', 'command', 'job', 'step', 'no', 'number', 'item', 'ticket', 'block', 'wing', 'floor', 'site']);
/** The last word of a text, lower case, without the spaces or brackets after it. */
export const lastWord = (t: string) => (t.match(/([\p{L}\p{M}]+)[^\p{L}\p{M}\p{N}]*$/u)?.[1] ?? '').toLowerCase();
// Words that start a sentence or an instruction rather than a name ("Call Rahul (#12)"): left out of the link.
const NOT_NAME = new Set(['call', 'meet', 'ask', 'tell', 'send', 'visit', 'remind', 'contact', 'check', 'message', 'whatsapp', 'email',
  'lead', 'leads', 'customer', 'client', 'buyer', 'and', 'or', 'with', 'for', 'to', 'the', 'today', 'next', 'also', 'then', 'both',
  'from', 'by', 'about', 'after', 'before', 'follow', 'up', 'please', 'only', 'new', 'hot', 'warm', 'cold', 'top', 'first', 'is', 'are',
  'आज', 'कल', 'और', 'या', 'की', 'का', 'के', 'को', 'लीड', 'आणि', 'किंवा']);

const validId = (s: string) => {
  const n = Number(s);
  return Number.isInteger(n) && n >= 1 && n <= 999_999_999 ? n : null;
};

/**
 * Splits text into plain parts and lead references. Joining every part's text gives back the input exactly.
 * "Rahul Sharma (#123)" is one lead part (name "Rahul Sharma"); a leading verb such as "Call" stays in the text before it.
 * "(#12, #13)" gives one lead part per id. "lead #88" gives a lead part "#88" with no name; a bare "#88" stays text.
 */
export function splitLeadRefs(input: string): LeadRefPart[] {
  const text = String(input ?? '');
  const parts: LeadRefPart[] = [];
  const pushText = (t: string) => {
    if (!t) return;
    const last = parts[parts.length - 1];
    if (last && last.kind === 'text') last.text += t;
    else parts.push({ kind: 'text', text: t });
  };
  let at = 0;
  for (const m of text.matchAll(REF)) {
    const start = m.index;
    const whole = m[0];
    if (m[6] !== undefined) {
      const id = validId(m[6]);
      pushText(text.slice(at, start));
      if (id) parts.push({ kind: 'lead', text: whole, id, name: null });
      else pushText(whole);
      at = start + whole.length;
      continue;
    }
    // "Booking (#45)", "booking (#45)", "Skyline Tower (#3)": an id of something else, kept as text.
    if (NOT_LEAD_WORDS.has(lastWord(text.slice(0, start) + (m[1] ?? '')))) {
      pushText(text.slice(at, start + whole.length));
      at = start + whole.length;
      continue;
    }
    let nameText = m[1] ?? '';
    // Leading words that are not part of the name go back into the plain text.
    let lead = '';
    if (nameText) {
      const words = nameText.split(/([ \t]+)/);
      while (words.length > 2 && NOT_NAME.has(words[0].toLowerCase().replace(/[.'’-]/g, ''))) lead += words.shift()! + words.shift()!;
      if (words.length === 1 && NOT_NAME.has(words[0].toLowerCase())) { lead += words.shift()!; }
      nameText = words.join('');
    }
    const refStart = start + lead.length;
    pushText(text.slice(at, refStart));
    const ids = [m[3], ...((m[4] ?? '').match(/\d{1,9}/g) ?? [])].map(validId);
    const rest = whole.slice(lead.length);
    if (ids.some((x) => x === null)) { pushText(rest); at = start + whole.length; continue; }
    if (ids.length === 1) {
      parts.push({ kind: 'lead', text: rest, id: ids[0]!, name: nameText ? nameText.trim() : null });
    } else {
      // Several ids: the name (if any) and the bracket stay as text, each "#id" becomes a link.
      const open = rest.indexOf(m[2]);
      pushText(rest.slice(0, open + 1));
      const inner = rest.slice(open + 1);
      let cursor = 0;
      for (const idMatch of inner.matchAll(/#[ \t]*(\d{1,9})/g)) {
        pushText(inner.slice(cursor, idMatch.index));
        parts.push({ kind: 'lead', text: idMatch[0], id: validId(idMatch[1])!, name: null });
        cursor = idMatch.index + idMatch[0].length;
      }
      pushText(inner.slice(cursor));
    }
    at = start + whole.length;
  }
  pushText(text.slice(at));
  return parts;
}
