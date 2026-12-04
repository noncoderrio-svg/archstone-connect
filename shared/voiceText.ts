// Text helpers for the voice assistant, shared by the browser and the tests.
// speakable() turns an AI answer (markdown, lead ids, hidden-detail markers, ₹ L) into plain words a device
// voice can read; sentenceChunks() splits it into pieces short enough for browser voices.
// Pure functions: no DOM, no network.
import { NOT_LEAD_WORDS, lastWord } from './leadRefs.ts';

export const VOICE_LANGS = ['en', 'hi', 'mr'] as const;
export type VoiceLang = (typeof VOICE_LANGS)[number];
export const LANG_TAGS: Record<VoiceLang, string> = { en: 'en-IN', hi: 'hi-IN', mr: 'mr-IN' };
export const LANG_NAMES: Record<VoiceLang, string> = { en: 'English', hi: 'हिन्दी', mr: 'मराठी' };

/** Said after the spoken part when a list, table or later paragraphs were left out. */
export const DETAILS_ON_SCREEN: Record<VoiceLang, string> = {
  en: 'The details are on screen.',
  hi: 'बाकी जानकारी स्क्रीन पर है।',
  mr: 'बाकी माहिती स्क्रीनवर आहे.',
};

const WORDS: Record<VoiceLang, { lead: string; lakh: string; crore: string; rupees: string; to: string; and: string; months: string[] }> = {
  en: {
    lead: 'lead', lakh: 'lakh', crore: 'crore', rupees: 'rupees', to: 'to', and: 'and',
    months: ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'],
  },
  hi: {
    lead: 'लीड', lakh: 'लाख', crore: 'करोड़', rupees: 'रुपये', to: 'से', and: 'और',
    months: ['जनवरी', 'फ़रवरी', 'मार्च', 'अप्रैल', 'मई', 'जून', 'जुलाई', 'अगस्त', 'सितंबर', 'अक्टूबर', 'नवंबर', 'दिसंबर'],
  },
  mr: {
    lead: 'लीड', lakh: 'लाख', crore: 'कोटी', rupees: 'रुपये', to: 'ते', and: 'आणि',
    months: ['जानेवारी', 'फेब्रुवारी', 'मार्च', 'एप्रिल', 'मे', 'जून', 'जुलै', 'ऑगस्ट', 'सप्टेंबर', 'ऑक्टोबर', 'नोव्हेंबर', 'डिसेंबर'],
  },
};

// Release G: the whole short answer is read (it is 1 to 4 sentences), up to the first list.
const DEFAULT_MAX_CHARS = 700;
const DEFAULT_CHUNK = 180;

// Line kinds.
const FENCE = /^\s*(```|~~~)/;
const LIST_ITEM = /^\s*(?:[-*+•●▪◦‣–]|\d{1,3}[.)])\s+/;
const TABLE_SEP = /^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?\s*$/;
const TABLE_ROW = new RegExp(`^\\s*\\|.*\\|\\s*$|${TABLE_SEP.source}`);
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/;
const HEADING = /^\s*#{1,6}\s+/;
const QUOTE = /^\s*>\s?/;

// A sentence ends with . ? ! or the Devanagari danda, followed by a space or the end.
// A full stop after a short title or abbreviation (Dr., Mr., e.g., No. 5) is not a sentence end.
const SENTENCE_END = /(?:(?<!\b(?:Dr|Mr|Mrs|Ms|Mt|Sr|Jr|St|Shri|Smt|vs|e\.g|i\.e|approx|Rs)|\bNo(?=\.\s*\d))\.|[?!।॥])(?=["'”’)]*(\s|$))/g;

// Devanagari letters and marks (not the danda, not digits) — enough for a name word.
const DEVA_WORD = '[\\u0900-\\u0963\\u0971-\\u097F]+';
const LATIN_NAME_WORD = "[A-Z][\\p{L}\\p{M}'’.-]*";
// "(#12)", "(#12, #13)", "(lead #12)" or "[#12]" after a name.
const IDS = '[(\\[]\\s*(?:[Ll]ead\\s*)?#\\s*(\\d{1,9})\\s*((?:,\\s*#\\s*\\d{1,9}\\s*)*)[)\\]]';
const NAME_BEFORE_ID = new RegExp(
  `(?:(?:${LATIN_NAME_WORD})(?:\\s+${LATIN_NAME_WORD}){0,5}|${DEVA_WORD}(?:\\s+${DEVA_WORD}){0,2})\\s*${IDS}`,
  'gu',
);
// Capitalised words that start a sentence rather than a name ("Call Rahul (#12)"): kept when the name is replaced.
const NOT_NAME = new Set(['call', 'meet', 'ask', 'tell', 'send', 'visit', 'remind', 'contact', 'check', 'message', 'whatsapp',
  'email', 'lead', 'leads', 'customer', 'client', 'buyer', 'and', 'or', 'with', 'for', 'to', 'the', 'today', 'next', 'also',
  'then', 'both', 'from', 'by', 'about', 'after', 'before', 'follow', 'up', 'please', 'only', 'new', 'hot', 'warm', 'cold',
  // Common Hindi and Marathi words that come before a name: today, tomorrow, of, with, meeting, call, and...
  'आज', 'कल', 'परसों', 'अभी', 'की', 'का', 'के', 'को', 'ने', 'से', 'में', 'पर', 'और', 'या', 'साथ', 'लिए', 'बाद', 'पहले',
  'मीटिंग', 'लीड', 'ग्राहक', 'कॉल', 'फ़ोन', 'फोन', 'विज़िट', 'नया', 'नई', 'नवीन', 'अगला', 'अगली', 'हॉट',
  'उद्या', 'आणि', 'किंवा', 'सोबत', 'यांना', 'यांची', 'यांचा', 'यांचे', 'ला', 'चा', 'ची', 'चे', 'भेट', 'भेटी', 'पुढील']);
const ID_IN_BRACKETS = /\s*[(\[]\s*(?:lead\s*)?#\s*\d{1,9}\s*(?:,\s*#\s*\d{1,9}\s*)*[)\]]/gi;
// A bare "#12" reads as "lead 12", unless "lead" is already said just before it.
const BARE_ID = /(?<![\p{L}\p{N}&])(?<!(?:\blead|लीड)\s?)#\s?(\d{1,9})(?!\p{N})/giu;

// Dates kept whole while long numbers are removed (same idea as the server's scrubber).
// Not when the "date" is part of a longer digit run such as a phone written in pairs (98-76-54-32-10).
const DATE_TOKEN = /(?<!\d[/.-])\b(?:\d{4}-\d{2}-\d{2}(?:[ T]\d{2}:\d{2}(?::\d{2})?)?|\d{1,2}[/.-]\d{1,2}[/.-]\d{2,4}(?:,?\s\d{1,2}[:.]\d{2})?)\b(?![/.-]\d)/g;
// Ten or more digits in any script, with spaces, dashes, dots, slashes or brackets between them.
const LONG_NUMBER = /\+?\(?(?<!\p{Nd})\p{Nd}(?:[\s\-./()]{0,2}\p{Nd}){9,}(?!\p{Nd})/gu;
const ISO_DATE = /\b(\d{4})-(\d{2})-(\d{2})\b/g;

const NUM = '\\d[\\d,]*(?:\\.\\d+)?';
const NUM_RANGE = `${NUM}(?:\\s?(?:–|—|-|to)\\s?${NUM})?`;
const LAKH = new RegExp(`(?:₹|Rs\\.?|INR)?\\s?(${NUM_RANGE})\\s?(?:L\\b|lakhs?\\b|lacs?\\b|लाख)`, 'giu');
// "Cr." keeps its full stop as a sentence end, unless the sentence goes on in lower case ("1.2 Cr. booked").
const CRORE = new RegExp(`(?:₹|Rs\\.?|INR)?\\s?(${NUM_RANGE})\\s?(?:Cr\\b(\\.(?=\\s+(\\p{L})))?|crores?\\b|करोड़|कोटी)`, 'giu');
const RUPEE_AMOUNT = new RegExp(`(?:₹|\\bRs\\.?|\\bINR)\\s?(${NUM_RANGE})(?![\\d,])`, 'gu');

/** One line of text, cleaned for speaking (no block structure left). */
function cleanInline(line: string, lang: VoiceLang, names: boolean): string {
  const w = WORDS[lang];
  let s = line;
  // Images and links: keep the words, drop the address.
  s = s.replace(/!\[([^\]]*)\]\([^)]*\)/g, '');
  s = s.replace(/\[([^\]]+)\]\((?:[^)\s]+)(?:\s+"[^"]*")?\)/g, '$1');
  s = s.replace(/<(?:https?:\/\/|mailto:)[^>]*>/gi, '');
  s = s.replace(/\b(?:https?:\/\/|www\.)[^\s<>()]+/gi, '');
  // Hidden-detail markers: [number hidden], [email hidden], [ID hidden], any [... hidden].
  s = s.replace(/\[[^\]\n]{0,40}\bhidden\s*\]/gi, '');
  // Inline code and emphasis marks.
  s = s.replace(/`+([^`]*)`+/g, '$1').replace(/`/g, '');
  s = s.replace(/\*\*|__|~~/g, '');
  s = s.replace(/(^|[\s(])[*_]([^*_\n]+)[*_](?=[\s).,!?:;।]|$)/g, '$1$2');
  s = s.replace(/\*/g, '');
  // Lead ids.
  if (names) s = s.replace(ID_IN_BRACKETS, '');
  else {
    s = s.replace(NAME_BEFORE_ID, (m: string, id: string, more: string) => {
      const words = m.slice(0, m.search(/[([]/)).trim().split(/\s+/);
      const keep: string[] = [];
      while (words.length > 1 && NOT_NAME.has(words[0].toLowerCase().replace(/[.'’-]/g, ''))) keep.push(words.shift()!);
      if (words.length === 1 && NOT_NAME.has(words[0].toLowerCase())) keep.push(words.shift()!);
      const ids = [id, ...(more.match(/\d+/g) ?? [])].join(` ${w.and} `);
      // "Lead Rahul (#12)" reads "Lead 12", not "Lead lead 12".
      const saidLead = /^(?:leads?|लीड)$/i.test(keep[keep.length - 1] ?? '');
      return `${keep.length ? `${keep.join(' ')} ` : ''}${saidLead ? '' : `${w.lead} `}${ids}`;
    }).replace(ID_IN_BRACKETS, '');
  }
  // "Flat #304" or "Booking #45" is not a lead: only the number is said.
  s = s.replace(BARE_ID, (_m, id: string, at: number, all: string) => (NOT_LEAD_WORDS.has(lastWord(all.slice(0, at))) ? id : `${w.lead} ${id}`));
  // Long numbers (phone, Aadhaar, account numbers) are never spoken; dates are kept.
  const kept: string[] = [];
  s = s.replace(DATE_TOKEN, (d) => `\u0000${kept.push(d) - 1}\u0000`);
  s = s.replace(LONG_NUMBER, '');
  s = s.replace(/\p{Nd}{10,}/gu, '');
  s = s.replace(/\u0000(\d+)\u0000/g, (_m, i: string) => kept[Number(i)] ?? '');
  // Dates and times.
  s = s.replace(ISO_DATE, (m, y: string, mo: string, d: string) => {
    const month = w.months[Number(mo) - 1];
    return month && Number(d) >= 1 && Number(d) <= 31 ? `${Number(d)} ${month} ${y}` : m;
  });
  s = s.replace(/\s?\bIST\b/g, '');
  // Money.
  const range = (r: string) => r.replace(/\s?(?:–|—|-|to)\s?(?=\d)/, ` ${w.to} `);
  s = s.replace(CRORE, (_m, n: string, dot?: string, next = '') => {
    // Hindi ends sentences with a danda, so "Cr. का" goes on; in Marathi "Cr. पुढे" is a new sentence.
    const goesOn = next !== next.toUpperCase() || (lang === 'hi' && /[ऀ-ॿ]/.test(next));
    return ` ${range(n)} ${w.crore}${dot && !goesOn ? '.' : ''}`;
  });
  s = s.replace(LAKH, (_m, n: string) => ` ${range(n)} ${w.lakh}`);
  s = s.replace(RUPEE_AMOUNT, (_m, n: string) => `${range(n)} ${w.rupees}`);
  s = s.replace(/₹/g, ` ${w.rupees} `);
  s = s.replace(/(\d)\s?–\s?(\d)/g, `$1 ${w.to} $2`);
  // Symbols a voice would read out.
  s = s.replace(/\s&\s/g, ` ${w.and} `);
  s = s.replace(/\p{Extended_Pictographic}|\uFE0F|\u200D/gu, '');
  s = s.replace(/[#|<>{}[\]^~=\\@→←⇒•●▪◦‣]/g, ' ');
  s = s.replace(/\(\s*\)/g, ' ');
  // Tidy spaces and punctuation.
  s = s.replace(/\s+/g, ' ').replace(/\s+([.,;:!?।)])/g, '$1').replace(/\(\s+/g, '(');
  s = s.replace(/([,;:])(?=[.?!।])/g, '').replace(/([.?!।])[.,;:]+/g, '$1');
  s = s.replace(/^[\s,.;:–—-]+/, '');
  return s.trim();
}

/** Ends a heading or list item with a full stop so the voice pauses. */
function endSentence(text: string, lang: VoiceLang): string {
  if (!text) return text;
  if (/[.?!।॥]["'”’)]*$/.test(text)) return text;
  const stripped = text.replace(/[,;:–—-]+$/, '');
  return `${stripped}${lang === 'en' || lang === 'mr' ? '.' : '।'}`;
}

/** The longest start of `text` that fits in max characters and ends at a sentence end, or '' if none. */
function cutAtSentence(text: string, max: number): string {
  if (text.length <= max) return text;
  let best = -1;
  for (const m of text.matchAll(SENTENCE_END)) {
    let end = m.index + m[0].length;
    while (end < text.length && /["'”’)]/.test(text[end])) end++;
    if (end > max) break;
    best = end;
  }
  return best > 0 ? text.slice(0, best).trim() : '';
}

/** The part of an answer to read aloud: plain words, no markdown, ids, hidden-markers or symbols. */
export function speakable(text: string, opts: { lang: VoiceLang; names: boolean; maxChars?: number }): string {
  const lang: VoiceLang = (VOICE_LANGS as readonly string[]).includes(opts.lang) ? opts.lang : 'en';
  const max = Math.max(40, Math.floor(opts.maxChars ?? DEFAULT_MAX_CHARS));
  const lines = String(text ?? '').replace(/\r\n?/g, '\n').split('\n');

  // Opening prose: every paragraph before the first list, table or code block.
  const prose: string[] = [];
  const proseText: string[] = []; // prose lines that are not headings
  const firstList: string[] = [];
  let leftOut = false;
  let inFence = false;
  let stage: 'prose' | 'list' | 'rest' = 'prose';
  let paragraph: string[] = [];
  const flush = () => {
    if (paragraph.length) prose.push(paragraph.join(' '));
    paragraph = [];
  };

  for (const raw of lines) {
    if (FENCE.test(raw)) { inFence = !inFence; leftOut = true; if (stage === 'prose') { flush(); stage = 'rest'; } continue; }
    if (inFence) continue;
    if (!raw.trim()) { if (stage === 'prose') flush(); else if (stage === 'list' && firstList.length) stage = 'rest'; continue; }
    if (RULE.test(raw)) continue;
    const isTable = TABLE_ROW.test(raw);
    const isList = !isTable && LIST_ITEM.test(raw);
    if (stage === 'prose') {
      if (isTable) {
        // A table without outer pipes: its header line is already in the paragraph.
        if (TABLE_SEP.test(raw) && paragraph.length && paragraph[paragraph.length - 1].includes('|')) {
          proseText.splice(proseText.lastIndexOf(paragraph.pop()!), 1);
        }
        flush(); stage = 'rest'; leftOut = true; continue;
      }
      if (isList) {
        flush();
        // Only a heading (or nothing speakable) so far: read the heading and the list items.
        if (proseText.some((p) => cleanInline(p, lang, opts.names))) { stage = 'rest'; leftOut = true; continue; }
        stage = 'list';
      } else {
        const heading = HEADING.test(raw);
        const line = raw.replace(HEADING, '').replace(QUOTE, '');
        if (heading) { flush(); paragraph.push(endSentence(cleanInline(line, lang, opts.names), lang)); flush(); }
        else { paragraph.push(line); proseText.push(line); }
        continue;
      }
    }
    if (stage === 'list') {
      // The answer starts with a list and has no opening sentence: read the list items instead.
      if (isList) {
        const item = endSentence(cleanInline(raw.replace(LIST_ITEM, ''), lang, opts.names), lang);
        if (item) firstList.push(item);
      } else if (isTable || HEADING.test(raw)) { stage = 'rest'; leftOut = true; }
      else if (firstList.length) {
        // A wrapped continuation of the item above.
        const more = cleanInline(raw, lang, opts.names);
        if (more) firstList[firstList.length - 1] = endSentence(`${firstList[firstList.length - 1].replace(/[.।]$/, '')} ${more}`, lang);
      }
      continue;
    }
    // stage 'rest': something speakable remains unread.
    leftOut = true;
  }
  flush();

  const parts = [...prose, ...firstList].map((p) => cleanInline(p, lang, opts.names)).filter(Boolean);
  let body = parts.map((p) => endSentence(p, lang)).join(' ').replace(/\s+/g, ' ').trim();
  if (body.length > max) {
    const cut = cutAtSentence(body, max);
    if (cut) body = cut;
    else {
      // One very long sentence: stop at the last word that fits.
      const slice = body.slice(0, max);
      const space = slice.lastIndexOf(' ');
      body = endSentence((space > max / 2 ? slice.slice(0, space) : slice).trim(), lang);
    }
    leftOut = true;
  }
  if (!body && !leftOut) return '';
  if (!leftOut) return body;
  return body ? `${body} ${DETAILS_ON_SCREEN[lang]}` : DETAILS_ON_SCREEN[lang];
}

/** Splits speech into pieces short enough for browser voices (Chrome cuts off long utterances). */
export function sentenceChunks(text: string, max: number = DEFAULT_CHUNK): string[] {
  const limit = Math.max(20, Math.floor(Number.isFinite(max) ? max : DEFAULT_CHUNK));
  const clean = String(text ?? '').replace(/\s+/g, ' ').trim();
  if (!clean) return [];
  const sentences: string[] = [];
  let start = 0;
  for (const m of clean.matchAll(SENTENCE_END)) {
    const end = m.index + m[0].length;
    sentences.push(clean.slice(start, end).trim());
    start = end;
  }
  if (start < clean.length) sentences.push(clean.slice(start).trim());

  // Pieces that are still too long: split at commas, then at spaces, then anywhere.
  const pieces: string[] = [];
  const split = (s: string) => {
    if (s.length <= limit) { pieces.push(s); return; }
    const comma = Math.max(...[',', ';', ':', '،'].map((c) => s.lastIndexOf(`${c} `, limit - 1)));
    if (comma >= limit / 3) { pieces.push(s.slice(0, comma + 1).trim()); split(s.slice(comma + 1).trim()); return; }
    const space = s.lastIndexOf(' ', limit);
    const at = space >= limit / 3 ? space : limit;
    pieces.push(s.slice(0, at).trim());
    split(s.slice(at).trim());
  };
  sentences.filter(Boolean).forEach(split);

  const chunks: string[] = [];
  let current = '';
  for (const piece of pieces) {
    if (!piece) continue;
    if (!current) current = piece;
    else if (current.length + 1 + piece.length <= limit) current = `${current} ${piece}`;
    else { chunks.push(current); current = piece; }
  }
  if (current) chunks.push(current);
  return chunks;
}

// ---------- Spoken yes or no for a change card (Release C) ----------
// Only a whole, plain answer counts. "ok", "theek hai", "hmm", Marathi "हा" ("this"), and anything with extra words or with
// both a yes and a no ("कर दो ना") give null, so the assistant asks again or leaves the card to be tapped.
const YES_NO: Record<VoiceLang, { yes: string[]; no: string[] }> = {
  en: {
    yes: ['yes', 'yes please', 'yes confirm', 'confirm', 'confirm it', 'go ahead', 'yes go ahead', 'do it', 'yes do it'],
    no: ['no', 'no thanks', 'cancel', 'cancel it', 'dont', 'do not', 'stop'],
  },
  hi: {
    yes: ['हाँ', 'हां', 'हाँ जी', 'हां जी', 'जी हाँ', 'जी हां', 'हाँ कर दो', 'हां कर दो', 'कर दो', 'haan', 'haan ji', 'kar do'],
    no: ['नहीं', 'ना', 'मत करो', 'रहने दो', 'कैंसल', 'रद्द करो', 'nahi', 'mat karo'],
  },
  mr: {
    yes: ['हो', 'होय', 'हो करा', 'करा', 'ho', 'hoy'],
    no: ['नाही', 'नको', 'नको करू', 'रद्द करा', 'nahi', 'nako'],
  },
};

/** Lower case, one form of each letter, no punctuation (danda too), no "[inaudible]"-type notes, single spaces. */
function plainAnswer(text: string): string {
  return String(text ?? '').normalize('NFC').toLowerCase()
    .replace(/\[[^\]]*\]|\([^)]*\)/g, ' ')
    .replace(/['’‘`´]/g, '')
    .replace(/[.,!?;:।॥"“”«»…–—_\/-]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

/** 'yes', 'no', or null when the whole answer is not plainly one of them. English is understood in every language. */
export function confirmWord(text: string, lang: VoiceLang): 'yes' | 'no' | null {
  const said = plainAnswer(text);
  if (!said) return null;
  const lists = lang === 'en' || !Object.hasOwn(YES_NO, lang) ? [YES_NO.en] : [YES_NO[lang], YES_NO.en];
  const yes = lists.some((l) => l.yes.some((w) => w.normalize('NFC') === said));
  const no = lists.some((l) => l.no.some((w) => w.normalize('NFC') === said));
  return yes === no ? null : yes ? 'yes' : 'no';
}

const CONFIRM_PROMPT: Record<VoiceLang, string> = {
  en: 'Say yes to go ahead, or no to cancel.',
  hi: 'आगे बढ़ने के लिए हाँ कहें, या रद्द करने के लिए नहीं कहें।',
  mr: 'पुढे जाण्यासाठी हो म्हणा, किंवा रद्द करण्यासाठी नाही म्हणा.',
};

/** What the assistant says after reading a change card aloud. */
export function confirmPrompt(lang: VoiceLang): string {
  return CONFIRM_PROMPT[lang] ?? CONFIRM_PROMPT.en;
}

/** A change card's summary as it is read aloud: no ids, hidden markers or long numbers (see speakable). */
export function cardSpoken(summary: string, lang: VoiceLang, names: boolean): string {
  return speakable(summary, { lang, names });
}
