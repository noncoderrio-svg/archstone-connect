// "Hey CRM" wake word (app 1.5). Listens for the phrase only while the CRM is open on screen, and only after the
// person switched "Hey CRM" on for this device. In a browser it uses the browser's own speech recognition; in the
// Android app it uses the phone's speech recogniser through the app. Nothing here records audio or calls our
// server, so nothing reaches the AI (and nothing costs money) until the phrase is heard.
import { matchWake } from '../../../shared/wakeWord.ts';
import { LANG_TAGS, type VoiceLang } from '../../../shared/voiceText.ts';

export type WakeState = 'listening' | 'paused' | 'off' | 'blocked' | 'unsupported';
export interface WakeOptions {
  lang: VoiceLang; onWake: (rest: string) => void; onState: (s: WakeState) => void;
  /** True only right after the person's tap on the switch: only then may the app show Android's mic prompt. */
  ask?: boolean;
}
/** stop() ends listening for good; its promise settles once the microphone is free (at most about 1 s). */
export interface WakeHandle { stop(): Promise<void> }

// Browser speech recognition is not in TypeScript's DOM types everywhere; only what we use.
interface WakeResultList { length: number; [i: number]: { isFinal: boolean; length: number; [j: number]: { transcript: string } } }
interface WakeRecognition {
  lang: string; interimResults: boolean; continuous: boolean; maxAlternatives: number;
  onresult: ((e: { resultIndex: number; results: WakeResultList }) => void) | null;
  onerror: ((e: { error: string }) => void) | null;
  onend: (() => void) | null;
  start(): void; stop(): void; abort(): void;
}
type WakeRecognitionCtor = new () => WakeRecognition;

/** The same phrase is never acted on twice within this time. */
const DEBOUNCE_MS = 3000;
/** Longest wait for the recogniser to let go of the microphone after a stop. */
const STOP_WAIT_MS = 1000;
/** Waits after errors in a row, before listening again. */
const BACKOFF_MS = [1000, 2000, 5000, 10000];
/** "Hey CRM" with no question yet: wait this long for more words before acting, so a question said in one breath is kept. */
const SETTLE_MS = 1200;
const wordCount = (s: string) => s.split(/\s+/).filter(Boolean).length;

/**
 * Decides when a heard phrase counts. A question of 2+ words after it acts at once; "Hey CRM" alone waits until no
 * new words come for SETTLE_MS (or the recogniser says it is done), so words said right after it are not lost.
 */
function wakeDecider(act: (rest: string) => void) {
  let timer: ReturnType<typeof setTimeout> | null = null;
  let rest = '';
  const cancel = () => { if (timer) clearTimeout(timer); timer = null; };
  const fire = () => { cancel(); act(rest); };
  return {
    cancel,
    /** Acts now if something is waiting (the recogniser ended, so no more words will come). */
    flush: () => { if (timer) fire(); },
    /** What was heard so far; done = the recogniser finished this turn. */
    heard: (text: string, done: boolean) => {
      const m = matchWake(text);
      if (!m.heard) { cancel(); return; }
      rest = m.rest;
      if (done || wordCount(rest) >= 2) { fire(); return; }
      cancel();
      timer = setTimeout(fire, SETTLE_MS);
    },
  };
}

const hasWindow = () => typeof window !== 'undefined';
const hidden = () => typeof document !== 'undefined' && document.hidden === true;
const recognitionCtor = (): WakeRecognitionCtor | null => {
  if (!hasWindow()) return null;
  const w = window as unknown as { SpeechRecognition?: WakeRecognitionCtor; webkitSpeechRecognition?: WakeRecognitionCtor };
  return w.SpeechRecognition ?? w.webkitSpeechRecognition ?? null;
};
/** The Android app 1.5+ listens for the wake word itself. */
const appWakeBridge = () => {
  const app = hasWindow() ? window.ArchstoneApp : undefined;
  return app && typeof app.wakeStart === 'function' && typeof app.wakeStop === 'function' ? app : null;
};

/** Can "Hey CRM" work on this device? Used to show or hide the switch. */
export function wakeSupported(): boolean {
  if (!hasWindow()) return false;
  if (window.ArchstoneApp) {
    const app = appWakeBridge();
    if (!app) return false; // App 1.4 and older.
    try { return typeof app.wakeAvailable === 'function' ? app.wakeAvailable() === true : true; } catch { return false; }
  }
  return Boolean(recognitionCtor()) && window.isSecureContext === true;
}

/** The admin's voice settings allow "Hey CRM": voice on and the wake word not switched off. Anything else stops it. */
export function wakeAllowedByConfig(c: { enabled?: boolean; wake_word?: boolean } | null | undefined): boolean {
  return Boolean(c?.enabled && c.wake_word !== false);
}

const noop: WakeHandle = { stop: () => Promise.resolve() };

export function startWake(o: WakeOptions): WakeHandle {
  if (!hasWindow()) { o.onState('unsupported'); return noop; }
  if (window.ArchstoneApp) {
    const app = appWakeBridge();
    if (!app) { o.onState('unsupported'); return noop; }
    return appWake(o, app);
  }
  const Ctor = recognitionCtor();
  if (!Ctor) { o.onState('unsupported'); return noop; }
  return browserWake(o, Ctor);
}

// ---------- In a browser ----------
function browserWake(o: WakeOptions, Ctor: WakeRecognitionCtor): WakeHandle {
  let wanted = true;
  let rec: WakeRecognition | null = null;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let errors = 0;
  let lastError = '';
  let lastWake = 0;
  let stopping: Promise<void> | null = null;
  let endWaiters: (() => void)[] = [];
  const clearTimer = () => { if (timer) clearTimeout(timer); timer = null; };
  const ended = () => { const w = endWaiters; endWaiters = []; w.forEach((f) => f()); };

  const schedule = (ms: number) => {
    clearTimer();
    if (!wanted || hidden()) return;
    timer = setTimeout(() => { timer = null; begin(); }, ms);
  };

  const decide = wakeDecider((rest) => {
    if (!wanted) return;
    const now = Date.now();
    if (now - lastWake < DEBOUNCE_MS) return;
    lastWake = now;
    // Stop for good: the assistant takes the mic now, and starts a new wake listener when it is done.
    wanted = false;
    clearTimer();
    try { rec?.abort(); } catch { /* Already stopped. */ }
    o.onWake(rest);
  });

  const begin = () => {
    if (!wanted || rec || hidden()) return;
    let r: WakeRecognition;
    try {
      r = new Ctor();
      r.lang = LANG_TAGS[o.lang] ?? 'en-IN';
      r.continuous = true;
      r.interimResults = true;
      r.maxAlternatives = 1;
    } catch {
      wanted = false;
      o.onState('unsupported');
      return;
    }
    rec = r;
    lastError = '';
    r.onresult = (e) => {
      if (rec !== r) return;
      errors = 0;
      // Interim and final words both count. In continuous mode a final piece does not mean the person stopped talking,
      // so "Hey CRM" alone still waits a moment for the question.
      let all = '';
      for (let i = 0; i < e.results.length; i += 1) all += ` ${e.results[i]?.[0]?.transcript ?? ''}`;
      decide.heard(all.trim(), false);
    };
    r.onerror = (e) => {
      if (rec !== r) return;
      lastError = e?.error ?? 'error';
      if (lastError === 'not-allowed' || lastError === 'service-not-allowed') {
        wanted = false;
        o.onState('blocked');
      }
    };
    r.onend = () => {
      // An older recogniser (stopped when the page was hidden) ending late changes nothing.
      if (rec !== r) return;
      rec = null;
      ended();
      // The recogniser is done: "Hey CRM" heard just before counts now.
      decide.flush();
      if (!wanted) return;
      if (hidden()) { o.onState('paused'); return; }
      // Chrome ends listening about once a minute or after a quiet spell: start again. After errors, wait longer each time.
      if (!lastError) { schedule(300); return; }
      if (lastError === 'no-speech') { schedule(BACKOFF_MS[0]); return; }
      const wait = BACKOFF_MS[Math.min(errors, BACKOFF_MS.length - 1)];
      errors += 1;
      schedule(wait);
    };
    try {
      r.start();
      o.onState('listening');
    } catch {
      rec = null;
      errors += 1;
      schedule(BACKOFF_MS[Math.min(errors, BACKOFF_MS.length - 1)]);
    }
  };

  const onVisibility = () => {
    if (!wanted) return;
    if (hidden()) {
      // Never in the background: the recogniser stops while the CRM is not on screen.
      clearTimer();
      decide.cancel();
      const r = rec;
      rec = null;
      try { r?.abort(); } catch { /* Already stopped. */ }
      o.onState('paused');
    } else {
      errors = 0;
      schedule(0);
    }
  };
  document.addEventListener('visibilitychange', onVisibility);

  if (hidden()) o.onState('paused');
  else begin();

  return {
    stop: () => {
      if (stopping) return stopping;
      wanted = false;
      clearTimer();
      decide.cancel();
      document.removeEventListener('visibilitychange', onVisibility);
      const r = rec;
      stopping = new Promise<void>((resolve) => {
        if (!r) { resolve(); return; }
        const t = setTimeout(() => { rec = null; resolve(); }, STOP_WAIT_MS);
        endWaiters.push(() => { clearTimeout(t); resolve(); });
        try { r.abort(); } catch { rec = null; ended(); }
      }).then(() => { o.onState('off'); });
      return stopping;
    },
  };
}

// ---------- In the Android app 1.5+ ----------
type AppBridge = NonNullable<ReturnType<typeof appWakeBridge>>;
/** The app calls window.archstoneWake for one listener at a time; a newer start takes over. */
let appOwner = 0;

function appWake(o: WakeOptions, app: AppBridge): WakeHandle {
  const me = ++appOwner;
  let wanted = true;
  let lastWake = 0;
  let stopping: Promise<void> | null = null;
  let stopWaiters: (() => void)[] = [];
  const tag = LANG_TAGS[o.lang] ?? 'en-IN';
  const call = (f: () => void) => { try { f(); } catch { /* The app could not do it; the state says so. */ } };
  let ask = o.ask === true;
  const start = () => {
    if (!wanted || hidden()) return;
    // Only the first start after the tap may ask for the mic; later starts (back on screen) never prompt.
    const asking = ask;
    ask = false;
    call(() => app.wakeStart!(tag, asking));
  };
  const decide = wakeDecider((rest) => {
    if (!wanted) return;
    const now = Date.now();
    if (now - lastWake < DEBOUNCE_MS) return;
    lastWake = now;
    wanted = false;
    call(() => app.wakeStop!());
    o.onWake(rest);
  });

  window.archstoneWake = (event: string, text: string) => {
    if (me !== appOwner) return;
    switch (event) {
      case 'listening':
        if (wanted) o.onState('listening');
        break;
      case 'partial':
      case 'final':
        // 'final' ends the phone's listening turn, so "Hey CRM" alone counts at once then.
        if (wanted) decide.heard(String(text ?? ''), event === 'final');
        break;
      case 'denied':
        wanted = false;
        decide.cancel();
        o.onState('blocked');
        break;
      case 'unsupported':
        // The phone cannot listen in this language.
        wanted = false;
        decide.cancel();
        o.onState('unsupported');
        break;
      case 'stopped': {
        decide.cancel();
        const w = stopWaiters;
        stopWaiters = [];
        w.forEach((f) => f());
        // The app stops listening when it leaves the screen; it starts again when the page is visible.
        if (wanted) o.onState('paused');
        break;
      }
      default:
        // 'error': the app tries again by itself.
        break;
    }
  };

  const onVisibility = () => {
    if (!wanted) return;
    if (hidden()) { decide.cancel(); call(() => app.wakeStop!()); o.onState('paused'); } else start();
  };
  document.addEventListener('visibilitychange', onVisibility);

  if (hidden()) o.onState('paused');
  else start();

  return {
    stop: () => {
      if (stopping) return stopping;
      wanted = false;
      decide.cancel();
      document.removeEventListener('visibilitychange', onVisibility);
      stopping = new Promise<void>((resolve) => {
        // Always wait for the app's 'stopped' (it lets go of the mic first), at most 1 s: the app may have started
        // listening again by itself (back from a system dialog).
        const t = setTimeout(resolve, STOP_WAIT_MS);
        stopWaiters.push(() => { clearTimeout(t); resolve(); });
        call(() => app.wakeStop!());
      }).then(() => {
        if (me === appOwner) window.archstoneWake = undefined;
        o.onState('off');
      });
      return stopping;
    },
  };
}
