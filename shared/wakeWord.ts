// "Hey CRM" wake word: finds the phrase in what a speech recogniser heard.
// Recognisers spell it many ways ("hey c r m", "hey see are em", "a crm", Devanagari), so this checks
// word by word. "crm" alone never counts: a greeting word must come right before it.
// Pure: no DOM, no network. Used by web/src/lib/wake.ts and the tests.

export const WAKE_PHRASE_LABEL = 'Hey CRM';

/** Greeting words that may come right before "crm" anywhere in what was heard. */
const GREETINGS = new Set(['hey', 'hay', 'hei', 'hi', 'hii', 'ok', 'okay', 'okey', 'हे', 'हाय', 'ओके', 'ओकै']);
/**
 * Recognisers often hear "hey" as "a". It only counts at the very start and with nothing after it, so "create a crm
 * report" and "a crm update went out" never wake it (someone calling the assistant pauses after the phrase).
 */
const START_ONLY_GREETINGS = new Set(['a', 'ae', 'eh']);

const C = new Set(['c', 'see', 'sea', 'si', 'cee', 'सी']);
const R = new Set(['r', 'are', 'ar', 'aar', 'आर']);
const M = new Set(['m', 'em', 'am', 'एम']);
const CR = new Set(['cr']);
const RM = new Set(['rm']);
const WHOLE = new Set(['crm', 'सीआरएम', 'सीआरम']);

/** How many words, from position i, spell "crm"; 0 when they do not. */
function crmAt(words: string[], i: number): number {
  const w = (k: number) => words[i + k] ?? '';
  if (WHOLE.has(w(0))) return 1;
  if (CR.has(w(0)) && M.has(w(1))) return 2;
  if (C.has(w(0)) && RM.has(w(1))) return 2;
  if (C.has(w(0)) && R.has(w(1)) && M.has(w(2))) return 3;
  return 0;
}

/**
 * Was the wake phrase heard? `rest` is what was said after it in the same transcript
 * ("hey crm how many leads today" gives "how many leads today"), without punctuation.
 */
export function matchWake(text: string): { heard: boolean; rest: string } {
  const said = String(text ?? '');
  // Letters, marks (Devanagari vowel signs) and digits make words; everything else splits them.
  const found = [...said.matchAll(/[\p{L}\p{M}\p{N}]+/gu)];
  const words = found.map((m) => m[0].toLowerCase());
  for (let i = 0; i < words.length; i += 1) {
    const startOnly = !GREETINGS.has(words[i]);
    const greet = !startOnly || (i === 0 && START_ONLY_GREETINGS.has(words[i]));
    if (!greet) continue;
    const n = crmAt(words, i + 1);
    if (!n) continue;
    const last = found[i + n];
    const after = said.slice((last.index ?? 0) + last[0].length);
    // Keep the words as said ("5.5 lakh" stays), only trim punctuation at the ends.
    const rest = after.replace(/^[^\p{L}\p{M}\p{N}₹]+/u, '').replace(/[^\p{L}\p{M}\p{N}]+$/u, '').trim();
    if (startOnly && rest) continue;
    return { heard: true, rest };
  }
  return { heard: false, rest: '' };
}
