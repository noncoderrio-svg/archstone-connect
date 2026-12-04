// The browser side of voice: microphone recording, browser speech recognition and device voices.
// Nothing here listens on its own: every function is started by a tap, and every path stops the
// microphone, timers and audio context when it ends.
import { LANG_NAMES, LANG_TAGS, sentenceChunks, type VoiceLang } from '../../../shared/voiceText.ts';
import { appVoiceOk, inAndroidApp } from './device.ts';

export interface VoiceSupport { mic: boolean; recorder: boolean; browserStt: boolean; tts: boolean; reason: string | null }

export class VoiceError extends Error {
  constructor(public code: 'denied' | 'no-mic' | 'no-voice' | 'unsupported' | 'network' | 'no-speech' | 'aborted', message: string) {
    super(message);
    this.name = 'VoiceError';
  }
}

export interface Listening<T> { stop(): void; cancel(): void; done: Promise<T>; }

// Browser speech recognition is not in TypeScript's DOM types everywhere; only what we use.
interface RecognitionResultList { length: number; [i: number]: { isFinal: boolean; length: number; [j: number]: { transcript: string } } }
interface Recognition {
  lang: string; interimResults: boolean; continuous: boolean; maxAlternatives: number;
  onresult: ((e: { resultIndex: number; results: RecognitionResultList }) => void) | null;
  onerror: ((e: { error: string }) => void) | null;
  onend: (() => void) | null;
  start(): void; stop(): void; abort(): void;
}
type RecognitionCtor = new () => Recognition;

const hasWindow = () => typeof window !== 'undefined';
const recognitionCtor = (): RecognitionCtor | null => {
  if (!hasWindow()) return null;
  const w = window as unknown as { SpeechRecognition?: RecognitionCtor; webkitSpeechRecognition?: RecognitionCtor };
  return w.SpeechRecognition ?? w.webkitSpeechRecognition ?? null;
};
const synth = (): SpeechSynthesis | null => (hasWindow() && 'speechSynthesis' in window ? window.speechSynthesis : null);

const RECORDER_TYPES = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4', 'audio/ogg;codecs=opus'];
function recorderType(): string | null {
  if (typeof MediaRecorder === 'undefined') return null;
  if (typeof MediaRecorder.isTypeSupported !== 'function') return '';
  return RECORDER_TYPES.find((t) => MediaRecorder.isTypeSupported(t)) ?? null;
}

export function voiceSupport(): VoiceSupport {
  if (!hasWindow()) return { mic: false, recorder: false, browserStt: false, tts: false, reason: 'Voice is not available here.' };
  const app = inAndroidApp();
  // The Android app 1.4+ may use the mic (server speech to text only); older apps may not.
  const appOk = appVoiceOk();
  const secure = window.isSecureContext === true;
  const media = Boolean(navigator.mediaDevices && typeof navigator.mediaDevices.getUserMedia === 'function');
  const mic = secure && media && appOk;
  const recorder = mic && recorderType() !== null;
  // Browsers refuse speech recognition on plain http, so it only counts on a secure page.
  // The app's WebView has no browser speech recognition, so in the app the server always turns speech into text.
  const browserStt = Boolean(recognitionCtor()) && !app && secure;
  const tts = Boolean(synth()) && typeof SpeechSynthesisUtterance !== 'undefined';
  let reason: string | null = null;
  if (!mic) {
    if (!appOk) reason = 'Update the Archstone Connect app to use voice.';
    else if (!secure) reason = 'Voice needs a secure (https) connection.';
    else reason = 'This browser cannot use the microphone.';
  }
  return { mic, recorder, browserStt, tts, reason };
}

// ---------- Speaking ----------

/** Call inside a tap: primes speech for iOS/Safari, which only allows speech that a tap started. */
export function unlockSpeech(): void {
  const s = synth();
  if (!s || typeof SpeechSynthesisUtterance === 'undefined') return;
  try {
    const u = new SpeechSynthesisUtterance(' ');
    u.volume = 0;
    s.speak(u);
    if (s.paused) s.resume();
  } catch { /* Nothing to unlock. */ }
}

/**
 * Device voices for a language, in groups: the language's own voices (exact tag first, then the same
 * language), then fallback voices (Marathi falls back to Hindi). A later group is used only when the
 * earlier ones are empty.
 */
function voiceGroups(all: SpeechSynthesisVoice[], lang: VoiceLang): SpeechSynthesisVoice[][] {
  const norm = (t: string) => t.replace('_', '-').toLowerCase();
  const tag = LANG_TAGS[lang].toLowerCase();
  const exact = all.filter((v) => norm(v.lang) === tag);
  const prefix = all.filter((v) => norm(v.lang).split('-')[0] === lang && !exact.includes(v));
  const groups = [[...exact, ...prefix]];
  if (lang === 'mr') {
    groups.push([...all.filter((v) => norm(v.lang) === 'hi-in'), ...all.filter((v) => norm(v.lang).split('-')[0] === 'hi' && norm(v.lang) !== 'hi-in')]);
  }
  return groups;
}

function deviceVoices(): Promise<SpeechSynthesisVoice[]> {
  const s = synth();
  if (!s) return Promise.resolve([]);
  const now = s.getVoices();
  if (now.length) return Promise.resolve(now);
  // Chrome loads voices a moment after the page; wait for them, but not for long.
  return new Promise((resolve) => {
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      s.removeEventListener('voiceschanged', finish);
      resolve(s.getVoices());
    };
    const timer = setTimeout(finish, 1500);
    s.addEventListener('voiceschanged', finish);
  });
}

export function voicesFor(lang: VoiceLang): Promise<SpeechSynthesisVoice[]> {
  return deviceVoices().then((all) => voiceGroups(all, lang).reduce<SpeechSynthesisVoice[]>((out, g) => [...out, ...g], []));
}

/** The first group that has a voice wins; the hint only chooses inside that group, so a hinted Hindi voice never beats a real Marathi one. */
function pickVoice(groups: SpeechSynthesisVoice[][], hint?: string): SpeechSynthesisVoice | null {
  const voices = groups.find((g) => g.length);
  if (!voices) return null;
  const h = (hint ?? '').trim().toLowerCase();
  if (h) {
    const hinted = voices.find((v) => v.name.toLowerCase().includes(h));
    if (hinted) return hinted;
  }
  return voices[0];
}

let currentStop: (() => void) | null = null;

export function speak(
  text: string,
  o: { lang: VoiceLang; rate: number; voiceHint?: string; onStart?: () => void; onEnd?: () => void; onError?: (e: VoiceError | Error) => void },
): () => void {
  stopSpeaking();
  const s = synth();
  let finished = false;
  let started = false;
  const end = () => {
    if (finished) return;
    finished = true;
    if (currentStop === stop) currentStop = null;
    o.onEnd?.();
  };
  const fail = (e: VoiceError | Error) => {
    if (finished) return;
    o.onError?.(e);
    end();
  };
  const stop = () => {
    if (finished) return;
    // Cancel before onEnd runs, so speech that onEnd starts is not cancelled too.
    // The error events cancel() causes arrive later and are ignored, because end() marks this speech finished.
    try { s?.cancel(); } catch { /* Already quiet. */ }
    end();
  };
  currentStop = stop;

  if (!s || typeof SpeechSynthesisUtterance === 'undefined') {
    queueMicrotask(() => fail(new VoiceError('no-voice', 'This device cannot read answers aloud.')));
    return stop;
  }
  const chunks = sentenceChunks(text);
  if (!chunks.length) {
    queueMicrotask(end);
    return stop;
  }
  const rate = Number.isFinite(o.rate) ? Math.min(2, Math.max(0.5, o.rate)) : 1;

  void deviceVoices().then((all) => {
    if (finished) return;
    const voice = pickVoice(voiceGroups(all, o.lang), o.voiceHint);
    if (!voice) {
      fail(new VoiceError('no-voice', `This device has no ${LANG_NAMES[o.lang]} voice.`));
      return;
    }
    let index = 0;
    const next = () => {
      if (finished) return;
      if (index >= chunks.length) { end(); return; }
      const u = new SpeechSynthesisUtterance(chunks[index++]);
      u.voice = voice;
      u.lang = voice.lang || LANG_TAGS[o.lang];
      u.rate = rate;
      u.onstart = () => { if (!started && !finished) { started = true; o.onStart?.(); } };
      u.onend = () => next();
      u.onerror = (e) => {
        const err = (e as SpeechSynthesisErrorEvent).error;
        if (finished) return;
        if (err === 'interrupted' || err === 'canceled') { end(); return; }
        fail(new VoiceError(err === 'not-allowed' ? 'denied' : 'unsupported', 'The answer could not be read aloud.'));
      };
      s.speak(u);
    };
    try {
      s.cancel();
      next(); // Short chunks keep each utterance under the length at which Chrome cuts speech off.
    } catch (e) {
      fail(e instanceof Error ? e : new Error('The answer could not be read aloud.'));
    }
  });
  return stop;
}

/** True while something started by speak() is still being read aloud. */
export function isSpeaking(): boolean {
  return currentStop !== null;
}

// The assistant marks itself busy while the microphone is open, so spoken alerts never talk over it.
let assistantIsBusy = false;
export function setAssistantBusy(busy: boolean): void { assistantIsBusy = busy; }
export function assistantBusy(): boolean { return assistantIsBusy; }

export function stopSpeaking(): void {
  const stop = currentStop;
  currentStop = null;
  if (stop) stop();
  else try { synth()?.cancel(); } catch { /* Already quiet. */ }
}

// ---------- Listening ----------

const APP_MIC_BLOCKED = "Microphone is blocked for the Archstone app. Allow it in your phone's Settings → Apps → Archstone Connect → Permissions.";

function micError(e: unknown): VoiceError {
  const name = (e as { name?: string })?.name ?? '';
  if (name === 'NotAllowedError' || name === 'SecurityError' || name === 'PermissionDeniedError') {
    return new VoiceError('denied', inAndroidApp() ? APP_MIC_BLOCKED : "Microphone is blocked. Allow it in the browser's site settings, then try again.");
  }
  if (name === 'NotFoundError' || name === 'DevicesNotFoundError' || name === 'OverconstrainedError') {
    return new VoiceError('no-mic', 'No microphone was found on this device.');
  }
  if (name === 'NotReadableError' || name === 'TrackStartError' || name === 'AbortError') {
    return new VoiceError('no-mic', 'The microphone is busy or not working. Close other apps using it and try again.');
  }
  return new VoiceError('unsupported', 'The microphone could not be started.');
}

export function recordClip(o: {
  maxSeconds: number; silenceSeconds: number; noSpeechSeconds?: number;
  onLevel?: (level: number) => void; onSpeech?: () => void;
}): Listening<Blob | null> {
  let resolveDone!: (v: Blob | null) => void;
  let rejectDone!: (e: unknown) => void;
  const done = new Promise<Blob | null>((res, rej) => { resolveDone = res; rejectDone = rej; });

  let settled = false;
  let wanted: 'blob' | 'null' | null = null; // What stop()/cancel() asked for before the mic was ready.
  let stream: MediaStream | null = null;
  let recorder: MediaRecorder | null = null;
  let audio: AudioContext | null = null;
  let frame = 0;
  let maxTimer: ReturnType<typeof setTimeout> | null = null;
  const parts: Blob[] = [];
  let finishAs: 'blob' | 'null' = 'blob';
  let stopRequested = false; // recorder.stop() was called; onstop will bring the last part.

  const cleanup = () => {
    if (frame) cancelAnimationFrame(frame);
    frame = 0;
    if (maxTimer) clearTimeout(maxTimer);
    maxTimer = null;
    stream?.getTracks().forEach((t) => t.stop());
    if (audio && audio.state !== 'closed') void audio.close().catch(() => undefined);
    audio = null;
  };
  const settle = (value: Blob | null, error?: unknown) => {
    if (settled) return;
    settled = true;
    cleanup();
    if (error) rejectDone(error);
    else resolveDone(value);
  };
  const finish = (as: 'blob' | 'null') => {
    if (settled) return;
    if (!recorder) { wanted = as; return; }
    if (stopRequested) {
      // The last part is still on its way; let onstop settle with it. A cancel needs no data, so it ends now.
      if (as === 'null') settle(null);
      return;
    }
    finishAs = as;
    if (recorder.state !== 'inactive') {
      try { recorder.stop(); stopRequested = true; return; } catch { /* Fall through. */ }
    }
    settle(as === 'blob' && parts.length ? new Blob(parts, { type: recorder.mimeType || parts[0]?.type || '' }) : null);
  };

  const start = async () => {
    if (!hasWindow() || !navigator.mediaDevices?.getUserMedia || !appVoiceOk()) {
      throw new VoiceError('unsupported', voiceSupport().reason ?? 'This browser cannot use the microphone.');
    }
    const type = recorderType();
    if (type === null) throw new VoiceError('unsupported', 'This browser cannot record audio.');
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
    } catch (e) {
      throw micError(e);
    }
    if (settled) { stream.getTracks().forEach((t) => t.stop()); return; }
    if (wanted === 'null') { settle(null); return; }

    recorder = type ? new MediaRecorder(stream, { mimeType: type }) : new MediaRecorder(stream);
    recorder.ondataavailable = (e) => { if (e.data && e.data.size > 0) parts.push(e.data); };
    recorder.onstop = () => {
      const blob = parts.length ? new Blob(parts, { type: recorder?.mimeType || parts[0]?.type || type || '' }) : null;
      settle(finishAs === 'blob' ? blob : null);
    };
    recorder.onerror = () => settle(null, new VoiceError('no-mic', 'The recording stopped unexpectedly. Please try again.'));
    recorder.start(250);
    if (wanted) { finish(wanted); return; }

    maxTimer = setTimeout(() => finish('blob'), Math.max(1, o.maxSeconds) * 1000);

    // Level meter and end-of-speech detection.
    const Ctx = (window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext);
    if (!Ctx) return; // No meter: the clip ends on Send, Stop or the time limit.
    try {
      audio = new Ctx();
      if (audio.state === 'suspended') void audio.resume().catch(() => undefined);
      const source = audio.createMediaStreamSource(stream);
      const analyser = audio.createAnalyser();
      analyser.fftSize = 1024;
      source.connect(analyser);
      const data = new Float32Array(analyser.fftSize);
      const startedAt = performance.now();
      const noSpeechMs = Math.max(1, o.noSpeechSeconds ?? 8) * 1000;
      const silenceMs = Math.max(0.3, o.silenceSeconds) * 1000;
      let heard = false;
      let loudFrames = 0;
      let quietSince = 0;
      let lastLevelAt = 0;
      // Background level of the room. The first moments are used to measure it (quietest frame, in
      // case the person starts at once); after that it falls quickly and rises slowly, so a noisy room
      // is not taken for speech and a pause still counts as quiet.
      const calibrateMs = 400;
      let noise = 0;
      let measured = false;
      const tick = (now: number) => {
        frame = 0;
        if (settled || !audio || stopRequested) return; // Stopping: onstop ends the clip.
        analyser.getFloatTimeDomainData(data);
        let sum = 0;
        for (let i = 0; i < data.length; i++) sum += data[i] * data[i];
        const rms = Math.sqrt(sum / data.length);
        const level = Math.min(1, rms * 6);
        if (now - lastLevelAt >= 50) { lastLevelAt = now; o.onLevel?.(level); }
        if (now - startedAt < calibrateMs) {
          noise = measured ? Math.min(noise, rms) : rms;
          measured = true;
        } else {
          const threshold = Math.max(0.02, noise * 2.5);
          if (rms > threshold) {
            loudFrames++;
            quietSince = 0;
            noise += (rms - noise) * 0.0005; // Very slow, so a room that gets louder is learnt but speech is not.
            if (!heard && loudFrames >= 4) { heard = true; o.onSpeech?.(); }
          } else {
            loudFrames = 0;
            noise += (rms - noise) * (rms < noise ? 0.3 : 0.05);
            if (heard && !quietSince) quietSince = now;
          }
        }
        if (heard && quietSince && now - quietSince >= silenceMs) { finish('blob'); return; }
        if (!heard && now - startedAt >= noSpeechMs) { finish('null'); return; }
        frame = requestAnimationFrame(tick);
      };
      frame = requestAnimationFrame(tick);
    } catch {
      // The meter is a nicety; recording continues without it.
    }
  };

  start().catch((e) => {
    if (recorder && recorder.state !== 'inactive') { try { recorder.stop(); } catch { /* Ignore. */ } }
    settle(null, e instanceof VoiceError ? e : new VoiceError('unsupported', 'The microphone could not be started.'));
  });

  return {
    stop: () => finish('blob'),
    cancel: () => { if (!recorder) { wanted = 'null'; settle(null); } else finish('null'); },
    done,
  };
}

/**
 * `finalOnly` (answering a change card): only words the browser marked final, from a clean end, count. Half-heard
 * interim words, or anything left when recognition ends with an error, give null, so they can never be a Yes.
 */
export function listenBrowser(o: { lang: VoiceLang; onInterim?: (text: string) => void; finalOnly?: boolean }): Listening<string | null> {
  let resolveDone!: (v: string | null) => void;
  let rejectDone!: (e: unknown) => void;
  const done = new Promise<string | null>((res, rej) => { resolveDone = res; rejectDone = rej; });
  let settled = false;
  let cancelled = false;
  let finalText = '';
  let interimText = '';
  let recognition: Recognition | null = null;

  const settle = (value: string | null, error?: unknown) => {
    if (settled) return;
    settled = true;
    if (recognition) { recognition.onresult = null; recognition.onerror = null; recognition.onend = null; }
    if (error) rejectDone(error);
    else resolveDone(value);
  };
  const result = () => {
    const text = (o.finalOnly ? finalText : finalText || interimText).replace(/\s+/g, ' ').trim();
    return text ? text : null;
  };

  const Ctor = recognitionCtor();
  if (!Ctor || inAndroidApp()) {
    queueMicrotask(() => settle(null, new VoiceError('unsupported', 'This browser has no speech recognition. Use Chrome or Edge.')));
    return { stop() {}, cancel() {}, done };
  }
  try {
    recognition = new Ctor();
    recognition.lang = LANG_TAGS[o.lang];
    recognition.interimResults = true;
    recognition.continuous = false;
    recognition.maxAlternatives = 1;
    recognition.onresult = (e) => {
      let interim = '';
      let final = '';
      for (let i = 0; i < e.results.length; i++) {
        const r = e.results[i];
        const t = r[0]?.transcript ?? '';
        if (r.isFinal) final += t; else interim += t;
      }
      finalText = final.trim();
      interimText = interim.trim();
      const live = `${finalText} ${interimText}`.trim();
      if (live) o.onInterim?.(live);
    };
    recognition.onerror = (e) => {
      switch (e.error) {
        case 'not-allowed':
          settle(null, new VoiceError('denied', "Microphone is blocked. Allow it in the browser's site settings, then try again."));
          break;
        case 'service-not-allowed':
          // The browser's speech service is off or missing (e.g. Safari with Dictation off); the mic is fine.
          settle(null, new VoiceError('unsupported', 'Browser speech is not allowed here. Try speech on the server or type your question.'));
          break;
        case 'audio-capture':
          settle(null, new VoiceError('no-mic', 'No microphone was found on this device.'));
          break;
        case 'network':
          settle(null, new VoiceError('network', 'Browser speech recognition needs an internet connection. Please try again.'));
          break;
        case 'language-not-supported':
          settle(null, new VoiceError('unsupported', `This browser cannot recognise ${LANG_NAMES[o.lang]} speech.`));
          break;
        case 'no-speech':
        case 'aborted':
        default:
          settle(cancelled || o.finalOnly ? null : result());
      }
    };
    recognition.onend = () => settle(cancelled ? null : result());
    recognition.start();
  } catch {
    queueMicrotask(() => settle(null, new VoiceError('unsupported', 'Speech recognition could not be started.')));
  }

  return {
    stop: () => { if (!settled) { try { recognition?.stop(); } catch { settle(result()); } } },
    cancel: () => {
      if (settled) return;
      cancelled = true;
      try { recognition?.abort(); } catch { /* Already stopped. */ }
      settle(null);
    },
    done,
  };
}
