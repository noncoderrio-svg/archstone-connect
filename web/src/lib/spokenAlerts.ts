// Spoken alerts: reads a short fixed sentence aloud when a new alert arrives while the CRM is open.
// The words come only from the shared dictionary; a notification's title or body is never spoken.
// Nothing speaks unless the server said this person may hear spoken alerts right now (spoken.on).
import { PRIORITY, SPOKEN_PHRASES, summaryPhrase, type SpokenKey } from '../../../shared/spokenAlerts.ts';
import { VOICE_LANGS, type VoiceLang } from '../../../shared/voiceText.ts';
import { inAndroidApp } from './device.ts';
import { assistantBusy, isSpeaking, speak, voiceSupport } from './voice.ts';

export type SpokenPriority = 'high' | 'normal' | 'low';

/** What GET /notifications says about spoken alerts for this person. */
export interface SpokenState { on: boolean; min_priority?: SpokenPriority }

/** The parts of a notification row this file reads. Rows never carry spoken words, only a key. */
export interface SpokenRow { id: number; spoken_key?: SpokenKey | null; priority?: SpokenPriority | null }

const DEVICE_KEY = 'archstone-spoken-alerts';

/** The "This device" switch. On unless switched off here. */
export const spokenOnDevice = (): boolean => {
  try { return localStorage.getItem(DEVICE_KEY) !== '0'; } catch { return true; }
};
export const setSpokenOnDevice = (on: boolean): void => {
  try { localStorage.setItem(DEVICE_KEY, on ? '1' : '0'); } catch { /* Private mode: nothing to keep. */ }
};

/** The person's assistant language on this device, else English. */
export function spokenLang(): VoiceLang {
  let saved: string | null = null;
  try { saved = localStorage.getItem('ai-voice-lang'); } catch { /* Use English. */ }
  return (VOICE_LANGS as readonly string[]).includes(saved ?? '') ? (saved as VoiceLang) : 'en';
}

const RANK: Record<SpokenPriority, number> = { high: 3, normal: 2, low: 1 };
const rankOf = (r: SpokenRow): number => RANK[(r.priority ?? PRIORITY[r.spoken_key as SpokenKey]) as SpokenPriority] ?? 0;

// At most one utterance every 10 seconds and three a minute.
const MIN_GAP_MS = 10_000;
const PER_MINUTE = 3;
let spokenAt: number[] = [];

/** Called with the alerts that just arrived live. Speaks at most one short sentence, or stays silent. */
export function speakAlerts(rows: SpokenRow[], spoken: SpokenState | null | undefined): void {
  try {
    if (!spoken?.on || !rows.length) return;
    if (!spokenOnDevice()) return;
    if (inAndroidApp()) return;
    if (typeof document === 'undefined' || document.visibilityState !== 'visible') return;
    if (!voiceSupport().tts) return;
    if (isSpeaking() || assistantBusy()) return;
    const qualifying = rows.filter((r) => r.spoken_key && SPOKEN_PHRASES[r.spoken_key]);
    if (!qualifying.length) return;
    const now = Date.now();
    spokenAt = spokenAt.filter((t) => now - t < 60_000);
    if (spokenAt.length >= PER_MINUTE) return;
    if (spokenAt.length && now - spokenAt[spokenAt.length - 1] < MIN_GAP_MS) return;
    const best = [...qualifying].sort((a, b) => rankOf(b) - rankOf(a) || b.id - a.id)[0];
    const lang = spokenLang();
    let words = SPOKEN_PHRASES[best.spoken_key as SpokenKey][lang];
    if (qualifying.length > 1) words = `${words} ${summaryPhrase(qualifying.length - 1, lang)}`;
    spokenAt.push(now);
    speak(words, { lang, rate: 1, onError: () => undefined });
  } catch { /* Spoken alerts are a bonus: the bell and the sound still work. */ }
}

/** The Account page "Test" button: speaks the new-lead sentence straight from the tap. */
export function testSpokenAlert(lang: VoiceLang = spokenLang(), onError?: (e: Error) => void): void {
  speak(SPOKEN_PHRASES.new_lead[lang], { lang, rate: 1, onError: (e) => onError?.(e) });
}
