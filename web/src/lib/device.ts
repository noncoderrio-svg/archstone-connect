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
      // App 1.6 and later: sign-in and sign-out for the phone's own alerts, phone permissions, call recordings set-up and updates.
      appVersion?: () => string; signedIn?: (json: string) => void; signedOut?: () => void;
      permissionsStatus?: () => string; openPermissions?: () => void; fixPermission?: (id: string) => void;
      openRecordings?: () => void; openRecordingCheck?: () => void; inCall?: () => boolean;
      checkUpdate?: () => void; openUpdate?: () => void; saveFile?: (dataUrl: string, name: string, mime: string) => void;
      setAlertSettings?: (json: string) => boolean;
      // App 1.6 and later: the phone itself rings new-lead and follow-up alerts (signed in, push and alert channels on).
      ringsAlerts?: () => boolean;
    };
    /** Called by the Android app 1.6+ when the microphone cannot be used ('error', 'in-call'). */
    archstoneMic?: (event: string, detail: string) => void;
    /** Called by the Android app 1.6+ with the result of checkUpdate(): {installed, latest, newer, notes} or {installed, error}. */
    archstoneUpdate?: (json: string) => void;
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

/** One line of the app's phone permissions (Android app 1.6+). */
export interface PhonePermission { id: string; title: string; why: string; granted: boolean; optional: boolean }

/** The phone's permissions as the Android app 1.6+ reports them; null outside the app or on older apps. */
export function phonePermissions(): { signed_in?: boolean; all_ok?: boolean; items: PhonePermission[] } | null {
  const app = window.ArchstoneApp;
  if (!app?.permissionsStatus) return null;
  try {
    const parsed = JSON.parse(app.permissionsStatus());
    return { ...parsed, items: Array.isArray(parsed?.items) ? parsed.items : [] };
  } catch {
    return null;
  }
}

/** Tells the Android app 1.6+ who signed in, so its own alerts, reminders and permission screens follow. No-op elsewhere. */
export function tellAppSignedIn(info: unknown) {
  try { window.ArchstoneApp?.signedIn?.(JSON.stringify(info)); } catch { /* older app or a normal browser */ }
}

/** Alert kinds the Android app 1.6+ rings itself (alarm sound, ring screen) when it says it rings alerts. */
const APP_RINGS_KINDS = ['new_lead', 'followup', 'overdue'];

/**
 * True when the Android app 1.6+ rings this alert kind itself, so the page plays no sound of its own for it (one alert,
 * one sound). False in a browser, in older apps, and when the phone cannot ring (notifications off, no push).
 */
export function appRingsAlert(kind: string): boolean {
  if (!APP_RINGS_KINDS.includes(kind)) return false;
  try { return window.ArchstoneApp?.ringsAlerts?.() === true; } catch { return false; }
}

/** Tells the Android app 1.6+ the person signed out: nothing of theirs may ring for the next person on a shared phone. */
export function tellAppSignedOut() {
  try { window.ArchstoneApp?.signedOut?.(); } catch { /* older app or a normal browser */ }
}
