import { api } from './api.ts';

/** The Android app adds these to the page. They do not exist in a normal browser. */
declare global {
  interface Window {
    ArchstoneApp?: {
      pushToken: () => string; takeLink: () => string; configureFirebase?: (json: string) => void; setScreenProtection?: (on: boolean) => void;
      // App 1.3 and later: call sync is built in.
      callSyncStatus?: () => string; openCallSync?: (code: string, server: string) => void;
      // App 1.4 and later: the AI assistant may use the phone's microphone, only while the mic button is used.
      micVoice?: () => boolean;
      // App 1.5 and later: answers are read aloud by the phone's own text-to-speech (the app's WebView has none that works).
      ttsSpeak?: (id: string, text: string, lang: string, rate: number) => void; ttsStop?: () => void;
      // App 1.5 and later: the opt-in "Hey CRM" wake word, heard by the phone's speech recogniser while the CRM is on screen.
      wakeAvailable?: () => boolean; wakeStart?: (lang: string, ask: boolean) => void; wakeStop?: () => void;
    };
    /** Called by the Android app 1.5+ as its text-to-speech starts, ends or fails ('start' | 'end' | 'error' | 'no-voice'). */
    archstoneTts?: (id: string, event: string) => void;
    /** Called by the Android app 1.5+ while it listens for "Hey CRM" ('listening' | 'partial' | 'final' | 'error' | 'denied' | 'unsupported' | 'stopped'). */
    archstoneWake?: (event: string, text: string) => void;
    archstoneOpen?: (link: string) => void;
    /** Called by the Android app when Android reports a screenshot or a screen recording of it. */
    archstoneCapture?: (kind: string) => void;
  }
}

export const inAndroidApp = () => Boolean(window.ArchstoneApp);

/**
 * Voice may use the microphone here: a normal browser, or the Android app 1.4 and later (which says so with micVoice).
 * Older apps have no microphone permission, so their users are asked to update instead.
 */
export function appVoiceOk(w: { ArchstoneApp?: Window['ArchstoneApp'] } | undefined = typeof window === 'undefined' ? undefined : window): boolean {
  const app = w?.ArchstoneApp;
  if (!app) return true;
  try {
    return typeof app.micVoice === 'function' && app.micVoice() === true;
  } catch {
    return false;
  }
}

/** Lets the Android app report screenshots and screen recordings, with the screen they happened on. */
export function listenForCaptures() {
  window.archstoneCapture = (kind: string) => {
    if (kind !== 'screenshot' && kind !== 'recording') return;
    void api.post('/security/screen-capture', { kind, screen: location.pathname.slice(0, 200) }).catch(() => undefined);
  };
}

/** Only paths inside this system may be opened from a notification. */
export const safeLink = (link: string) => (/^\/(?!\/)/.test(link) ? link : '');

export const takeNotificationLink = () => safeLink(window.ArchstoneApp?.takeLink() ?? '');

/** Firebase can take a while to issue a token on first launch, or on a slow network. */
async function waitForToken() {
  for (let i = 0; i < 60; i += 1) {
    const token = window.ArchstoneApp?.pushToken();
    if (token) return token;
    await new Promise((r) => setTimeout(r, 1000));
  }
  return '';
}

/** Hands the app the Firebase settings an admin uploaded, so the project can change without an app update. */
async function configureFirebase() {
  if (!window.ArchstoneApp?.configureFirebase) return; // Older app builds use the settings built into them.
  const { config } = await api.get('/account/app-firebase').catch(() => ({ config: null }));
  window.ArchstoneApp.configureFirebase(config ? JSON.stringify(config) : '');
}

/** Returns 'ok', or why this phone could not be registered. */
export async function registerDevice() {
  if (!inAndroidApp()) return 'not-app';
  await configureFirebase();
  const token = await waitForToken();
  if (!token) return 'no-token';
  return api.post('/account/device', { token }).then(() => 'ok', () => 'failed');
}

/** Also registers on return to the app, in case the first try had no signal. */
export function keepDeviceRegistered() {
  void registerDevice();
  const onShow = () => { if (document.visibilityState === 'visible') void registerDevice(); };
  document.addEventListener('visibilitychange', onShow);
  return () => document.removeEventListener('visibilitychange', onShow);
}

export async function unregisterDevice() {
  const token = window.ArchstoneApp?.pushToken();
  if (token) await api.post('/account/device/remove', { token }).catch(() => undefined);
}
