// Voice capture rules for the assistant (Release G), shared by the browser and the tests.
// Pure functions: no DOM, no timers, no network. The browser feeds them numbers (sound levels, times, settings).

import type { VoiceLang } from './voiceText.ts';

// ---------- End of speech ----------

/** The device never waits less than this after speech before it ends a question (a saved 1.5 s becomes 2.0 s). */
export const MIN_SILENCE_SECONDS = 2.0;
export const DEFAULT_SILENCE_SECONDS = 2.5;
const MAX_SILENCE_SECONDS = 5;

/** The saved silence setting as it is used: at least 2.0 s, at most 5 s; missing or unreadable gives 2.5 s. */
export function effectiveSilenceSeconds(saved: number | null | undefined): number {
  const n = Number(saved);
  if (saved === null || saved === undefined || !Number.isFinite(n) || n <= 0) return DEFAULT_SILENCE_SECONDS;
  return Math.min(MAX_SILENCE_SECONDS, Math.max(MIN_SILENCE_SECONDS, n));
}

export interface SpeechGateOptions {
  /** The saved setting; the gate applies effectiveSilenceSeconds itself. */
  silenceSeconds: number;
  /** No speech at all by then: 'no_speech'. Default 8 s. */
  noSpeechSeconds?: number;
  /** The room level is measured from the first frames for this long. Default 350 ms. */
  calibrateMs?: number;
  /** This much loud sound before speech counts as heard. Default 250 ms. */
  speechMs?: number;
  /** Never end sooner than this after the first speech. Default 1200 ms. */
  minSpeechMs?: number;
}

export type SpeechGateEvent = 'calibrating' | 'waiting' | 'speech_start' | 'speaking' | 'pause' | 'end' | 'no_speech';

export interface SpeechGate {
  /** One frame: its level (root mean square, 0 to 1, as an AnalyserNode gives) and the time in ms. */
  push(rms: number, nowMs: number): SpeechGateEvent;
  readonly heard: boolean;
  readonly done: boolean;
  readonly noise: number;
  readonly threshold: number;
}

/** Speech must be at least this loud, whatever the room. */
const MIN_THRESHOLD = 0.015;
/** A room level never counts as lower than this (a dead-silent first frame would make every breath speech). */
const MIN_NOISE = 0.002;
/** Speech is this many times the room level. */
const SPEECH_RATIO = 3;
/** A short dip inside a word (up to this long) does not reset the count of loud sound. */
const DIP_MS = 150;
/** A frame quieter than this is no sound at all (a meter that has not started yet gives zeros): never the room level. */
const SILENT_FRAME = 1e-4;
/** One frame never counts for more than this (a tab that was in the background sends a long gap). */
const MAX_FRAME_MS = 100;

/**
 * Decides when a spoken question starts and ends, from sound levels.
 * - The room level comes from the first frames (the quietest of them, in case the person starts at once).
 * - After that it moves down quickly but up only very slowly, and never while someone speaks, and never above
 *   twice the measured level, so it cannot climb up to speech level during a long question.
 * - Speech counts as heard after about 250 ms of loud sound (short dips inside words are allowed).
 * - The question ends only after the silence setting (at least 2.0 s) of quiet AFTER speech, and never sooner than
 *   1.2 s after the first speech. A pause of 0.8 s between words never ends it.
 */
export function createSpeechGate(o: SpeechGateOptions): SpeechGate {
  const silenceMs = effectiveSilenceSeconds(o.silenceSeconds) * 1000;
  const noSpeechMs = Math.max(1, o.noSpeechSeconds ?? 8) * 1000;
  const calibrateMs = Math.max(0, o.calibrateMs ?? 350);
  const speechMs = Math.max(1, o.speechMs ?? 250);
  const minSpeechMs = Math.max(0, o.minSpeechMs ?? 1200);

  let startedAt: number | null = null;
  let lastAt = 0;
  let noise = 0;
  let calibrated = 0; // the level measured at the start; the ceiling for later adaptation is twice this
  let measured = false;
  let loudMs = 0;
  let dipMs = 0;
  let runStartedAt = 0;
  let heard = false;
  let firstSpeechAt = 0;
  let quietSince = 0;
  let done: SpeechGateEvent | null = null;

  const threshold = () => Math.max(MIN_THRESHOLD, noise * SPEECH_RATIO);

  return {
    get heard() { return heard; },
    get done() { return done !== null; },
    get noise() { return noise; },
    get threshold() { return threshold(); },
    push(rawRms: number, nowMs: number): SpeechGateEvent {
      if (done) return done;
      const rms = Number.isFinite(rawRms) && rawRms > 0 ? rawRms : 0;
      if (startedAt === null) { startedAt = nowMs; lastAt = nowMs; }
      const dt = Math.min(MAX_FRAME_MS, Math.max(0, nowMs - lastAt));
      lastAt = nowMs;
      const elapsed = nowMs - startedAt;

      if (elapsed < calibrateMs || !measured) {
        // The quietest frame with real sound is the room. Zero frames before the audio flows are skipped, or a noisy
        // room would count as dead quiet and its noise as speech that never ends.
        if (rms >= SILENT_FRAME) {
          noise = Math.max(MIN_NOISE, measured ? Math.min(noise, rms) : rms);
          calibrated = noise;
          measured = true;
        }
        if (elapsed < calibrateMs) return 'calibrating';
        if (!measured) { noise = MIN_NOISE; calibrated = MIN_NOISE; }
      }

      const loud = rms > threshold();
      if (loud) {
        if (loudMs === 0) runStartedAt = nowMs - dt;
        loudMs += dt;
        dipMs = 0;
        quietSince = 0;
      } else {
        dipMs += dt;
        if (dipMs > DIP_MS) loudMs = 0;
        // Room level: down quickly, up very slowly and never above twice the measured level. Not while speech goes on.
        if (rms < noise) noise = Math.max(MIN_NOISE, noise + (rms - noise) * 0.2);
        else if (dipMs > DIP_MS) noise = Math.min(Math.max(calibrated * 2, MIN_NOISE), noise + (rms - noise) * 0.002);
        if (heard && !quietSince) quietSince = nowMs;
      }

      if (!heard) {
        if (loudMs >= speechMs) {
          heard = true;
          firstSpeechAt = runStartedAt;
          return 'speech_start';
        }
        if (elapsed >= noSpeechMs) { done = 'no_speech'; return done; }
        return 'waiting';
      }
      if (loud) return 'speaking';
      if (quietSince && nowMs - quietSince >= silenceMs && nowMs - firstSpeechAt >= minSpeechMs) { done = 'end'; return done; }
      return 'pause';
    },
  };
}

// ---------- Fragments ----------

/** Said when what was heard is too short to be a question. */
export const DIDNT_CATCH: Record<VoiceLang, string> = {
  en: "Sorry, I didn't catch that. Please say it again.",
  hi: 'माफ़ कीजिए, मैं समझ नहीं पाया। कृपया फिर से बोलिए।',
  mr: 'माफ करा, मला नीट ऐकू आले नाही. कृपया पुन्हा सांगा.',
};

/**
 * A transcript that must not be sent as a question: empty, or one word with fewer than 4 letters ("A", "is", "हाँ").
 * Not for a spoken yes or no on a change card: confirmWord() handles those.
 */
export function isFragment(text: string | null | undefined): boolean {
  const words = String(text ?? '').normalize('NFC').split(/\s+/).map((w) => w.replace(/[^\p{L}\p{M}\p{N}]/gu, '')).filter(Boolean);
  if (!words.length) return true;
  if (words.length > 1) return false;
  // Devanagari vowel signs and the virama are marks, not letters: "लीड्स" has 3 base letters but is a whole word.
  const w = words[0];
  return (w.match(/[\u0900-\u097F]/u) ? w.match(/[\p{L}\p{M}]/gu) ?? [] : w.match(/\p{L}/gu) ?? []).length < 4;
}

// ---------- Which engine turns speech into words ----------

export type SttSetting = 'auto' | 'gemini' | 'browser';
export type SttEngine = 'browser' | 'gemini';

/**
 * The engine for this question, or null when none can be used on this device.
 * - auto: the browser's own recognition (live words, no upload) on the web for English and Hindi; Gemini for Marathi,
 *   in the Android app, in browsers without recognition, or after the browser's recognition failed.
 * - gemini: Gemini; the browser only when Gemini cannot be used (no key or no recorder), as before.
 * - browser: the browser; Gemini when the browser cannot.
 * Gemini is usable only with a key on the server and a recorder on the device. The app never uses browser recognition.
 */
export function chooseSttEngine(o: {
  setting: SttSetting; lang: VoiceLang; inApp: boolean; browserStt: boolean; recorder: boolean; geminiReady: boolean; browserFailed?: boolean;
}): SttEngine | null {
  const gemini = o.geminiReady && o.recorder;
  const browser = o.browserStt && !o.inApp && !o.browserFailed;
  if (o.inApp) return gemini ? 'gemini' : null;
  if (o.setting === 'gemini') return gemini ? 'gemini' : browser ? 'browser' : null;
  if (o.setting === 'browser') return browser ? 'browser' : gemini ? 'gemini' : null;
  // auto
  if (browser && (o.lang === 'en' || o.lang === 'hi')) return 'browser';
  return gemini ? 'gemini' : browser ? 'browser' : null;
}
