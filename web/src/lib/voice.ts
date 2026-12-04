// The browser side of voice: microphone recording, browser speech recognition and device voices.
// Nothing here listens on its own: every function is started by a tap, and every path stops the
// microphone, timers and audio context when it ends.
import { LANG_NAMES, LANG_TAGS, sentenceChunks, type VoiceLang } from '../../../shared/voiceText.ts';
import { appVoiceOk, inAndroidApp } from './device.ts';
import { createSpeechGate } from '../../../shared/voiceCapture.ts';

export interface VoiceSupport { mic: boolean; recorder: boolean; browserStt: boolean; tts: boolean; reason: string | null }

export class VoiceError extends Error {
  constructor(public code: 'denied' | 'no-mic' | 'no-voice' | 'no-start' | 'unsupported' | 'network' | 'no-speech' | 'aborted', message: string) {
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
  onaudiostart?: (() => void) | null;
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
/** The Android app 1.5+ reads answers with the phone's own text-to-speech. */
export const appTts = () => {
  const app = hasWindow() ? window.ArchstoneApp : undefined;
  return app && typeof app.ttsSpeak === 'function' && typeof app.ttsStop === 'function' ? app : null;
};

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
  const tts = Boolean(appTts()) || (Boolean(synth()) && typeof SpeechSynthesisUtterance !== 'undefined');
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

/** Set after the first wait: a device that listed no voices then will not list them a moment later either. */
let waitedForVoices = false;
/** A device that lists no voices and did not start reading once: later answers are not held up waiting for it again. */
let silentDevice = false;

function deviceVoices(): Promise<SpeechSynthesisVoice[]> {
  const s = synth();
  if (!s) return Promise.resolve([]);
  const now = s.getVoices();
  if (now.length || waitedForVoices) return Promise.resolve(now);
  // Chrome loads voices a moment after the page; wait for them once, but not for long.
  return new Promise((resolve) => {
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      waitedForVoices = true;
      if (s.getVoices().length) silentDevice = false;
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
// Told when reading aloud starts or ends (spoken alerts too), so the "Hey CRM" listener can pause meanwhile.
const speakingListeners = new Set<(on: boolean) => void>();
let wasSpeaking = false;
const setCurrentStop = (stop: (() => void) | null) => {
  currentStop = stop;
  const on = stop !== null;
  if (on === wasSpeaking) return;
  wasSpeaking = on;
  for (const f of speakingListeners) { try { f(on); } catch { /* One listener failing changes nothing. */ } }
};
/** Calls f(true) when speech starts and f(false) when it ends. Returns the unsubscribe. */
export function onSpeakingChange(f: (on: boolean) => void): () => void {
  speakingListeners.add(f);
  return () => { speakingListeners.delete(f); };
}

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
    if (currentStop === stop) setCurrentStop(null);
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
    haltApp?.();
    end();
  };
  let haltApp: (() => void) | null = null;
  setCurrentStop(stop);

  const app = appTts();
  if (app) {
    haltApp = speakInApp(app, text, o, { end, fail, started: () => { if (!started && !finished) { started = true; o.onStart?.(); } } });
    return stop;
  }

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
    // Many phones (and Chrome before its voices load) list no voices at all, yet speak fine with their default voice
    // when the language is set. English is tried that way too on a device that lists voices but none marked English.
    // Hindi or Marathi on a device that lists voices without them is refused, so English voices never mumble Devanagari.
    if (!voice && all.length && o.lang !== 'en') {
      fail(new VoiceError('no-voice', `This device has no ${LANG_NAMES[o.lang]} voice.`));
      return;
    }
    if (!all.length && silentDevice) {
      fail(new VoiceError('no-start', 'This device did not read the last answer aloud.'));
      return;
    }
    // Some devices accept speech and then never play it: no start within a few seconds means it is not coming.
    const watchdog = setTimeout(() => {
      if (started || finished) return;
      try { s.cancel(); } catch { /* Already quiet. */ }
      if (!all.length) silentDevice = true;
      fail(new VoiceError('no-start', 'This device did not start reading the answer aloud.'));
    }, SPEECH_START_MS);
    const clearWatchdog = () => clearTimeout(watchdog);
    let index = 0;
    const next = () => {
      if (finished) { clearWatchdog(); return; }
      if (index >= chunks.length) { clearWatchdog(); end(); return; }
      const u = new SpeechSynthesisUtterance(chunks[index++]);
      if (voice) u.voice = voice;
      u.lang = voice?.lang || LANG_TAGS[o.lang];
      u.rate = rate;
      u.onstart = () => { clearWatchdog(); silentDevice = false; if (!started && !finished) { started = true; o.onStart?.(); } };
      u.onend = () => { started = true; next(); };
      u.onerror = (e) => {
        clearWatchdog();
        const err = (e as SpeechSynthesisErrorEvent).error;
        if (finished) return;
        if (err === 'interrupted' || err === 'canceled') { end(); return; }
        if (err === 'language-unavailable' || err === 'voice-unavailable') { fail(new VoiceError('no-voice', `This device has no ${LANG_NAMES[o.lang]} voice.`)); return; }
        fail(new VoiceError(err === 'not-allowed' ? 'denied' : 'unsupported', 'The answer could not be read aloud.'));
      };
      s.speak(u);
    };
    try {
      s.cancel();
      next(); // Short chunks keep each utterance under the length at which Chrome cuts speech off.
    } catch (e) {
      clearWatchdog();
      fail(e instanceof Error ? e : new Error('The answer could not be read aloud.'));
    }
  });
  return stop;
}

/** How long a device may take to start reading before it is treated as not reading at all. */
const SPEECH_START_MS = 8000;
let appTtsSeq = 0;

/**
 * The Android app 1.5+: the phone's own text-to-speech reads the answer (the app's WebView has no working voice).
 * The app reports back through window.archstoneTts with the id of this answer; an older id is ignored.
 */
function speakInApp(
  app: NonNullable<ReturnType<typeof appTts>>,
  text: string,
  o: { lang: VoiceLang; rate: number },
  h: { end: () => void; fail: (e: VoiceError | Error) => void; started: () => void },
): () => void {
  const said = sentenceChunks(text).join(' ').trim();
  if (!said) { queueMicrotask(h.end); return () => undefined; }
  const id = `a${++appTtsSeq}`;
  let done = false;
  const finish = (fn: () => void) => { if (done) return; done = true; clearTimeout(watchdog); fn(); };
  window.archstoneTts = (gotId: string, event: string) => {
    if (gotId !== id || done) return;
    if (event === 'start') { clearTimeout(watchdog); h.started(); return; }
    if (event === 'end') { finish(h.end); return; }
    if (event === 'no-voice') { finish(() => h.fail(new VoiceError('no-voice', `This phone has no ${LANG_NAMES[o.lang]} voice. Add one in the phone's Settings → Text-to-speech.`))); return; }
    finish(() => h.fail(new VoiceError('unsupported', 'The answer could not be read aloud.')));
  };
  // The phone's speech engine may take a while to wake up the first time; allow a little longer than the browser.
  const watchdog = setTimeout(() => {
    try { app.ttsStop?.(); } catch { /* Already quiet. */ }
    finish(() => h.fail(new VoiceError('no-start', "This phone did not read the answer aloud. Check the phone's Settings → Text-to-speech.")));
  }, SPEECH_START_MS + 4000);
  const rate = Number.isFinite(o.rate) ? Math.min(2, Math.max(0.5, o.rate)) : 1;
  try {
    app.ttsSpeak?.(id, said, LANG_TAGS[o.lang], rate);
  } catch {
    finish(() => h.fail(new VoiceError('unsupported', 'The answer could not be read aloud.')));
  }
  // Stop (from speak's stopper): silence the phone; the answer then ends through speak's own end().
  return () => {
    if (done) return;
    done = true;
    clearTimeout(watchdog);
    try { app.ttsStop?.(); } catch { /* Already quiet. */ }
  };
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
  setCurrentStop(null);
  if (stop) stop();
  else {
    try { synth()?.cancel(); } catch { /* Already quiet. */ }
    try { appTts()?.ttsStop?.(); } catch { /* Already quiet. */ }
  }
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

// ---------- One microphone stream for a voice session ----------
// Release G: opening the mic takes from a few hundred ms to over a second. Inside one voice session the stream stays
// open between questions, so the 2nd question starts at once. It is closed when the session ends (releaseMic), and in
// any case after a minute unused, so the browser's mic indicator never stays on for long.
let warm: MediaStream | null = null;
let micGen = 0; // Bumped by releaseMic: a mic that finishes opening after a release is never kept.
let warmTimer: ReturnType<typeof setTimeout> | null = null;
const WARM_IDLE_MS = 60_000;
const live = (s: MediaStream | null) => Boolean(s && s.getAudioTracks().some((t) => t.readyState === 'live'));
const stopTracks = (s: MediaStream | null) => { try { s?.getTracks().forEach((t) => t.stop()); } catch { /* Already stopped. */ } };
const MIC_OPTIONS: MediaStreamConstraints = { audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } };

async function openMic(keep: boolean): Promise<MediaStream> {
  if (warmTimer) { clearTimeout(warmTimer); warmTimer = null; }
  if (keep && live(warm)) return warm!;
  if (warm && !live(warm)) { stopTracks(warm); warm = null; }
  const gen = micGen;
  const stream = await navigator.mediaDevices.getUserMedia(MIC_OPTIONS);
  // Stop, a closed panel or a hidden tab while the mic was opening: the caller gets a stream it alone must stop.
  if (keep && gen === micGen) { if (warm && warm !== stream) stopTracks(warm); warm = stream; }
  return stream;
}
/** Gives the microphone back (the browser's mic indicator goes off). Safe to call at any time. */
export function releaseMic(): void {
  micGen++;
  if (warmTimer) { clearTimeout(warmTimer); warmTimer = null; }
  stopTracks(warm);
  warm = null;
}
/** Phone and tablet browsers: a live mic puts the device in call mode (quiet or earpiece speech), so it is not kept. */
export function phoneBrowser(): boolean {
  if (typeof navigator === 'undefined') return false;
  const ua = navigator.userAgent ?? '';
  return /Android|iPhone|iPad|iPod|Mobile/i.test(ua) || (/Macintosh/.test(ua) && (navigator.maxTouchPoints ?? 0) > 1);
}
const releaseMicLater = () => {
  if (warmTimer) clearTimeout(warmTimer);
  warmTimer = setTimeout(releaseMic, WARM_IDLE_MS);
};

/** A short soft tone: "speak now". Played only after the mic is really recording. */
export function beep(): void {
  if (!hasWindow()) return;
  const Ctx = (window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext);
  if (!Ctx) return;
  try {
    const ctx = new Ctx();
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'sine';
    osc.frequency.value = 880;
    const t = ctx.currentTime;
    gain.gain.setValueAtTime(0.0001, t);
    gain.gain.exponentialRampToValueAtTime(0.06, t + 0.02);
    gain.gain.exponentialRampToValueAtTime(0.0001, t + 0.14);
    osc.connect(gain).connect(ctx.destination);
    osc.start(t);
    osc.stop(t + 0.16);
    osc.onended = () => { void ctx.close().catch(() => undefined); };
  } catch { /* No sound is fine. */ }
}

/**
 * Records one spoken question. `onReady` runs once the recorder has really started: only then may the screen say
 * "speak now" (Release G: words said before that were lost). `keepStream` keeps the mic open for the next question.
 */
export function recordClip(o: {
  maxSeconds: number; silenceSeconds: number; noSpeechSeconds?: number;
  onLevel?: (level: number) => void; onSpeech?: () => void; onReady?: () => void; keepStream?: boolean;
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
  let cancelled = false;

  /** `keep`: the clip ended normally, so a session's mic may stay warm. A cancel or an error always gives it back. */
  const cleanup = (keep: boolean) => {
    if (frame) cancelAnimationFrame(frame);
    frame = 0;
    if (maxTimer) clearTimeout(maxTimer);
    maxTimer = null;
    if (stream && stream === warm) { if (keep && o.keepStream) releaseMicLater(); else releaseMic(); }
    else stopTracks(stream);
    if (audio && audio.state !== 'closed') void audio.close().catch(() => undefined);
    audio = null;
  };
  const settle = (value: Blob | null, error?: unknown) => {
    if (settled) return;
    settled = true;
    cleanup(!error && !cancelled);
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
      stream = await openMic(Boolean(o.keepStream));
    } catch (e) {
      throw micError(e);
    }
    // Ended (Stop, close, hidden tab) while the mic was opening: the mic goes off now, never kept warm.
    if (settled) { if (stream === warm) releaseMic(); else stopTracks(stream); return; }
    if (wanted === 'null') { cancelled = true; settle(null); return; }

    recorder = type ? new MediaRecorder(stream, { mimeType: type }) : new MediaRecorder(stream);
    recorder.ondataavailable = (e) => { if (e.data && e.data.size > 0) parts.push(e.data); };
    recorder.onstop = () => {
      const blob = parts.length ? new Blob(parts, { type: recorder?.mimeType || parts[0]?.type || type || '' }) : null;
      settle(finishAs === 'blob' ? blob : null);
    };
    recorder.onerror = () => settle(null, new VoiceError('no-mic', 'The recording stopped unexpectedly. Please try again.'));
    let ready = false;
    const markReady = () => { if (!ready && !settled) { ready = true; o.onReady?.(); } };
    recorder.onstart = markReady;
    recorder.start(250);
    if (wanted) { finish(wanted); return; }
    // A browser that fires no start event: the mic is already live (getUserMedia resolved), so a short wait is enough.
    setTimeout(markReady, 600);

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
      // Release G: the room level is measured once at the start and can no longer creep up into speech; speech must
      // last about 250 ms to count; the clip ends only after the full silence (at least 2 s) that follows speech.
      const gate = createSpeechGate({ silenceSeconds: o.silenceSeconds, noSpeechSeconds: o.noSpeechSeconds ?? 8 });
      let lastLevelAt = 0;
      const tick = (now: number) => {
        frame = 0;
        if (settled || !audio || stopRequested) return; // Stopping: onstop ends the clip.
        analyser.getFloatTimeDomainData(data);
        let sum = 0;
        for (let i = 0; i < data.length; i++) sum += data[i] * data[i];
        const rms = Math.sqrt(sum / data.length);
        const level = Math.min(1, rms * 6);
        if (now - lastLevelAt >= 50) { lastLevelAt = now; o.onLevel?.(level); }
        const ev = gate.push(rms, now);
        if (ev === 'speech_start') o.onSpeech?.();
        if (ev === 'end') { finish('blob'); return; }
        if (ev === 'no_speech') { finish('null'); return; }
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
    cancel: () => { cancelled = true; if (!recorder) { wanted = 'null'; settle(null); } else finish('null'); },
    done,
  };
}

/**
 * `finalOnly` (answering a change card): only words the browser marked final, from a clean end, count. Half-heard
 * interim words, or anything left when recognition ends with an error, give null, so they can never be a Yes.
 */
export function listenBrowser(o: {
  lang: VoiceLang; onInterim?: (text: string) => void; finalOnly?: boolean;
  /** Runs when the browser really starts hearing; only then may the screen say "speak now". */
  onStart?: () => void;
  /** Questions only (not a card's yes or no): keep listening through short pauses and end after this much quiet. */
  silenceSeconds?: number; noSpeechSeconds?: number;
}): Listening<string | null> {
  let resolveDone!: (v: string | null) => void;
  let rejectDone!: (e: unknown) => void;
  const done = new Promise<string | null>((res, rej) => { resolveDone = res; rejectDone = rej; });
  let settled = false;
  let cancelled = false;
  let finalText = '';
  let interimText = '';
  let recognition: Recognition | null = null;
  let quietTimer: ReturnType<typeof setTimeout> | null = null;
  const clearQuiet = () => { if (quietTimer) clearTimeout(quietTimer); quietTimer = null; };

  const settle = (value: string | null, error?: unknown) => {
    if (settled) return;
    settled = true;
    clearQuiet();
    if (recognition) { recognition.onresult = null; recognition.onerror = null; recognition.onend = null; recognition.onaudiostart = null; }
    if (error) rejectDone(error);
    else resolveDone(value);
  };
  const result = () => {
    // A question keeps the unfinished tail too ("show my" + "follow-ups today"); a card's yes or no never does.
    const text = (o.finalOnly ? finalText : `${finalText} ${interimText}`).replace(/\s+/g, ' ').trim();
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
    // Release G: a question may have pauses. Desktop browsers keep listening (continuous) and we end after the saved
    // silence; Android Chrome repeats words in continuous mode, so there the browser ends the utterance itself.
    const android = /Android/i.test(typeof navigator !== 'undefined' ? navigator.userAgent ?? '' : '');
    const ownEnd = !o.finalOnly && !android && o.silenceSeconds !== undefined;
    recognition.continuous = ownEnd;
    recognition.maxAlternatives = 1;
    const quietMs = Math.max(2, o.silenceSeconds ?? 2) * 1000;
    const waitQuiet = (ms: number) => {
      if (!ownEnd) return;
      clearQuiet();
      quietTimer = setTimeout(() => { try { recognition?.stop(); } catch { settle(result()); } }, ms);
    };
    let started = false;
    const begin = () => {
      if (started || settled) return;
      started = true;
      o.onStart?.();
      waitQuiet(Math.max(3, o.noSpeechSeconds ?? 8) * 1000);
    };
    recognition.onaudiostart = begin;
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
      const heardNow = `${finalText} ${interimText}`.trim();
      if (heardNow) { begin(); o.onInterim?.(heardNow); waitQuiet(quietMs); }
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
    // A browser without the audiostart event: say "speak now" a moment after the start instead.
    setTimeout(begin, 1200);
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
