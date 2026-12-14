// App 1.5: the "Hey CRM" wake word. Checks the phrase matcher, the web listener with a fake recogniser and a fake
// app bridge, and the Android and server files (read only: no build, no phone).
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, mock, test } from 'node:test';
import { matchWake, WAKE_PHRASE_LABEL } from '../shared/wakeWord.ts';

const root = join(import.meta.dirname, '..');
const read = (p: string) => readFileSync(join(root, p), 'utf8');

// ---------- The phrase ----------
test('matchWake hears the many ways a recogniser spells "Hey CRM"', () => {
  assert.equal(WAKE_PHRASE_LABEL, 'Hey CRM');
  const yes = [
    'hey crm', 'Hey CRM', 'HEY CRM!', 'hey c r m', 'hey c.r.m.', 'hey see are em', 'hey sea are am', 'hey cr m',
    'hi crm', 'ok crm', 'okay crm', 'a crm', 'hey, crm', 'well hey crm',
    'हे सीआरएम', 'हाय सीआरएम', 'ओके सीआरएम', 'हे सी आर एम',
  ];
  for (const s of yes) assert.equal(matchWake(s).heard, true, s);
});

test('matchWake ignores "crm" in a normal sentence', () => {
  const no = [
    '', 'crm', 'open the crm report', 'hey there', 'hey', 'the crm is slow', 'create a crm report', 'सीआरएम', 'hey see',
    'hey cream', 'okay then crm', 'a crm update went out', 'A CRM lead came in', 'eh crm report',
  ];
  for (const s of no) assert.deepEqual(matchWake(s), { heard: false, rest: '' }, s);
});

test('matchWake keeps what was said after the phrase', () => {
  assert.equal(matchWake('hey crm how many leads today').rest, 'how many leads today');
  assert.equal(matchWake('Hey CRM, show hot leads?').rest, 'show hot leads');
  assert.equal(matchWake('hey c r m. follow-ups due today!').rest, 'follow-ups due today');
  assert.equal(matchWake('hey crm').rest, '');
  assert.equal(matchWake('hey crm leads over ₹5.5 lakh').rest, 'leads over ₹5.5 lakh');
  assert.deepEqual(matchWake('a crm.'), { heard: true, rest: '' }, '"a crm" alone still wakes');
  assert.equal(matchWake('हे सीआरएम आज कितने लीड्स').rest, 'आज कितने लीड्स');
});

// ---------- The web listener, with a fake window ----------
type Fake = {
  lang: string; interimResults: boolean; continuous: boolean; maxAlternatives: number;
  onresult: any; onerror: any; onend: any; started: number; aborted: number; stopped: number;
  start(): void; stop(): void; abort(): void;
};
let made: Fake[] = [];
class FakeRecognition implements Fake {
  lang = ''; interimResults = false; continuous = false; maxAlternatives = 0;
  onresult: any = null; onerror: any = null; onend: any = null;
  started = 0; aborted = 0; stopped = 0;
  constructor() { made.push(this); }
  start() { this.started += 1; }
  stop() { this.stopped += 1; }
  abort() { this.aborted += 1; }
}
const say = (r: Fake, text: string, isFinal = false) => {
  const res = Object.assign([{ transcript: text }], { isFinal });
  r.onresult?.({ resultIndex: 0, results: Object.assign([res], {}) });
};

function fakePage(extra: Record<string, unknown> = {}) {
  const g = globalThis as any;
  const listeners: Record<string, (() => void)[]> = {};
  const doc = {
    hidden: false,
    addEventListener: (t: string, f: () => void) => { (listeners[t] ??= []).push(f); },
    removeEventListener: (t: string, f: () => void) => { listeners[t] = (listeners[t] ?? []).filter((x) => x !== f); },
  };
  g.document = doc;
  g.window = { isSecureContext: true, ...extra };
  return {
    setHidden(h: boolean) { doc.hidden = h; for (const f of listeners.visibilitychange ?? []) f(); },
    listenerCount: () => (listeners.visibilitychange ?? []).length,
  };
}

afterEach(() => {
  mock.timers.reset();
  made = [];
  const g = globalThis as any;
  delete g.window;
  delete g.document;
});

const load = () => import('../web/src/lib/wake.ts');

test('browser: starts continuous with interim words and the right language', async () => {
  fakePage({ webkitSpeechRecognition: FakeRecognition });
  const { startWake, wakeSupported } = await load();
  assert.equal(wakeSupported(), true);
  const states: string[] = [];
  const h = startWake({ lang: 'hi', onWake: () => undefined, onState: (s) => states.push(s) });
  assert.equal(made.length, 1);
  assert.deepEqual([made[0].continuous, made[0].interimResults, made[0].lang, made[0].started], [true, true, 'hi-IN', 1]);
  assert.deepEqual(states, ['listening']);
  const p = h.stop();
  made[0].onend?.();
  await p;

  fakePage({ webkitSpeechRecognition: FakeRecognition });
  startWake({ lang: 'en', onWake: () => undefined, onState: () => undefined }).stop();
  assert.equal(made[1].lang, 'en-IN');
});

test('browser: no recognition or no https means unsupported', async () => {
  fakePage();
  const { startWake, wakeSupported } = await load();
  assert.equal(wakeSupported(), false);
  const states: string[] = [];
  startWake({ lang: 'en', onWake: () => undefined, onState: (s) => states.push(s) });
  assert.deepEqual(states, ['unsupported']);
  fakePage({ webkitSpeechRecognition: FakeRecognition, isSecureContext: false });
  assert.equal(wakeSupported(), false);
});

test('browser: an interim "hey crm" wakes once, with the rest', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  const woke: string[] = [];
  startWake({ lang: 'en', onWake: (r) => woke.push(r), onState: () => undefined });
  const r = made[0];
  say(r, 'open the crm report');
  assert.deepEqual(woke, []);
  say(r, 'hey crm show hot leads');
  say(r, 'hey crm show hot leads', true);
  assert.deepEqual(woke, ['show hot leads']);
  assert.ok(r.aborted >= 1, 'the recogniser lets go of the mic');
  r.onend?.();
  mock.timers.tick(5000);
  assert.equal(made.length, 1, 'it does not start again by itself after waking');
});

test('browser: "hey crm" alone waits for the question said in the same breath', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  const woke: string[] = [];
  startWake({ lang: 'en', onWake: (r) => woke.push(r), onState: () => undefined });
  const r = made[0];
  say(r, 'hey crm');
  mock.timers.tick(500);
  say(r, 'hey crm how');
  mock.timers.tick(500);
  assert.deepEqual(woke, [], 'not yet: more words may come');
  say(r, 'hey crm how many leads today');
  assert.deepEqual(woke, ['how many leads today'], 'acts at once with a question');
  assert.ok(r.aborted >= 1);
});

test('browser: "hey crm" alone wakes after a short quiet spell, or when the recogniser ends', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  const woke: string[] = [];
  const h = startWake({ lang: 'en', onWake: (r) => woke.push(r), onState: () => undefined });
  say(made[0], 'hey crm', true);
  mock.timers.tick(1199);
  assert.deepEqual(woke, []);
  mock.timers.tick(1);
  assert.deepEqual(woke, ['']);
  const p = h.stop();
  made[0].onend?.();
  await p;

  fakePage({ SpeechRecognition: FakeRecognition });
  const woke2: string[] = [];
  startWake({ lang: 'en', onWake: (r) => woke2.push(r), onState: () => undefined });
  say(made[1], 'hey crm');
  made[1].onend?.();
  assert.deepEqual(woke2, [''], 'the recogniser ended, so no more words will come');
  mock.timers.tick(5000);
  assert.equal(made.length, 2, 'it does not start again by itself after waking');

  // "a crm" then the rest of an everyday sentence never wakes it.
  fakePage({ SpeechRecognition: FakeRecognition });
  const woke3: string[] = [];
  startWake({ lang: 'en', onWake: (r) => woke3.push(r), onState: () => undefined });
  say(made[2], 'a crm');
  say(made[2], 'a crm update went out');
  mock.timers.tick(5000);
  assert.deepEqual(woke3, []);
});

test('browser: starts again after Chrome ends it, but not while hidden', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  const page = fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  const states: string[] = [];
  startWake({ lang: 'en', onWake: () => undefined, onState: (s) => states.push(s) });
  made[0].onend?.();
  mock.timers.tick(300);
  assert.equal(made.length, 2, 'restarted after onend');

  page.setHidden(true);
  assert.ok(made[1].aborted >= 1, 'stopped when the page is hidden');
  assert.equal(states.at(-1), 'paused');
  made[1].onend?.();
  mock.timers.tick(20000);
  assert.equal(made.length, 2, 'never starts while hidden');

  page.setHidden(false);
  mock.timers.tick(0);
  assert.equal(made.length, 3, 'starts again when visible');
  assert.equal(states.at(-1), 'listening');
});

test('browser: a blocked mic stops for good', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  const states: string[] = [];
  startWake({ lang: 'en', onWake: () => undefined, onState: (s) => states.push(s) });
  made[0].onerror?.({ error: 'not-allowed' });
  made[0].onend?.();
  mock.timers.tick(30000);
  assert.equal(made.length, 1);
  assert.equal(states.at(-1), 'blocked');
});

test('browser: errors wait longer each time before trying again', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  startWake({ lang: 'en', onWake: () => undefined, onState: () => undefined });
  made[0].onerror?.({ error: 'network' });
  made[0].onend?.();
  mock.timers.tick(999);
  assert.equal(made.length, 1);
  mock.timers.tick(1);
  assert.equal(made.length, 2, 'first retry after 1 s');
  made[1].onerror?.({ error: 'network' });
  made[1].onend?.();
  mock.timers.tick(1999);
  assert.equal(made.length, 2);
  mock.timers.tick(1);
  assert.equal(made.length, 3, 'second retry after 2 s');
});

test('browser: stop() stops, waits for the mic, and never starts again', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  const page = fakePage({ SpeechRecognition: FakeRecognition });
  const { startWake } = await load();
  const states: string[] = [];
  const h = startWake({ lang: 'en', onWake: () => undefined, onState: (s) => states.push(s) });
  let done = false;
  const p = h.stop().then(() => { done = true; });
  assert.ok(made[0].aborted >= 1);
  await Promise.resolve();
  assert.equal(done, false, 'waits for the recogniser to end');
  made[0].onend?.();
  await p;
  assert.equal(states.at(-1), 'off');
  assert.equal(page.listenerCount(), 0);
  page.setHidden(true);
  page.setHidden(false);
  mock.timers.tick(30000);
  assert.equal(made.length, 1);
});

// ---------- The Android app 1.5, with a fake bridge ----------
function fakeApp() {
  const calls: string[] = [];
  const app = {
    pushToken: () => '', takeLink: () => '', micVoice: () => true,
    wakeAvailable: () => true,
    wakeStart: (lang: string, ask: boolean) => { calls.push(`start:${lang}${ask ? ':ask' : ''}`); },
    wakeStop: () => { calls.push('stop'); },
  };
  return { app, calls };
}

test('app: uses the phone through the bridge and wakes on its partial words', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  const { app, calls } = fakeApp();
  fakePage({ ArchstoneApp: app, webkitSpeechRecognition: FakeRecognition });
  const { startWake, wakeSupported } = await load();
  assert.equal(wakeSupported(), true);
  const woke: string[] = [];
  const states: string[] = [];
  const h = startWake({ lang: 'mr', onWake: (r) => woke.push(r), onState: (s) => states.push(s) });
  assert.deepEqual(calls, ['start:mr-IN']);
  assert.equal(made.length, 0, 'the browser recogniser is not used in the app');
  const w = (globalThis as any).window;
  w.archstoneWake('listening', '');
  assert.equal(states.at(-1), 'listening');
  w.archstoneWake('partial', 'open the crm report');
  assert.deepEqual(woke, []);
  w.archstoneWake('partial', 'hey crm');
  assert.deepEqual(woke, [], 'a partial "hey crm" waits for the question');
  w.archstoneWake('partial', 'hey crm show hot leads');
  w.archstoneWake('final', 'hey crm show hot leads');
  assert.deepEqual(woke, ['show hot leads']);
  assert.deepEqual(calls, ['start:mr-IN', 'stop']);

  let done = false;
  const p = h.stop().then(() => { done = true; });
  await Promise.resolve();
  assert.equal(done, false, 'waits for the app to say the mic is free');
  w.archstoneWake('stopped', '');
  await p;
  assert.equal(states.at(-1), 'off');
});

test('app: only the start right after the tap may ask for the mic', async () => {
  const { app, calls } = fakeApp();
  const page = fakePage({ ArchstoneApp: app });
  const { startWake } = await load();
  const h = startWake({ lang: 'en', ask: true, onWake: () => undefined, onState: () => undefined });
  page.setHidden(true);
  page.setHidden(false);
  assert.deepEqual(calls, ['start:en-IN:ask', 'stop', 'start:en-IN']);
  const p = h.stop();
  (globalThis as any).window.archstoneWake('stopped', '');
  await p;
  startWake({ lang: 'en', onWake: () => undefined, onState: () => undefined });
  assert.equal(calls.at(-1), 'start:en-IN', 'a start that is not from a tap never asks');
});

test('app: a final "hey crm" wakes at once; the app restarting by itself is waited for on stop', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1_000_000 });
  const { app } = fakeApp();
  fakePage({ ArchstoneApp: app });
  const { startWake } = await load();
  const woke: string[] = [];
  const states: string[] = [];
  const h = startWake({ lang: 'en', onWake: (r) => woke.push(r), onState: (s) => states.push(s) });
  const w = (globalThis as any).window;
  // A system dialog paused the app; it came back and listens again by itself.
  w.archstoneWake('stopped', '');
  assert.equal(states.at(-1), 'paused');
  w.archstoneWake('listening', '');
  assert.equal(states.at(-1), 'listening');
  let done = false;
  const p = h.stop().then(() => { done = true; });
  await Promise.resolve();
  assert.equal(done, false, 'waits for the app to let go of the mic');
  w.archstoneWake('stopped', '');
  await p;

  const h2 = startWake({ lang: 'en', onWake: (r) => woke.push(r), onState: () => undefined });
  w.archstoneWake('final', 'hey crm');
  assert.deepEqual(woke, ['']);
  const p2 = h2.stop();
  mock.timers.tick(1000);
  await p2;

  const st: string[] = [];
  startWake({ lang: 'mr', onWake: () => undefined, onState: (s) => st.push(s) });
  w.archstoneWake('unsupported', '');
  assert.equal(st.at(-1), 'unsupported');
});

test('app: a refused mic is blocked; hidden stops it; old app is unsupported', async () => {
  const { app, calls } = fakeApp();
  const page = fakePage({ ArchstoneApp: app });
  const { startWake, wakeSupported } = await load();
  const states: string[] = [];
  const h = startWake({ lang: 'en', onWake: () => undefined, onState: (s) => states.push(s) });
  page.setHidden(true);
  assert.deepEqual(calls, ['start:en-IN', 'stop']);
  assert.equal(states.at(-1), 'paused');
  page.setHidden(false);
  assert.deepEqual(calls, ['start:en-IN', 'stop', 'start:en-IN']);
  (globalThis as any).window.archstoneWake('denied', '');
  assert.equal(states.at(-1), 'blocked');
  const p = h.stop();
  (globalThis as any).window.archstoneWake('stopped', '');
  await p;

  fakePage({ ArchstoneApp: { pushToken: () => '', takeLink: () => '', micVoice: () => true }, webkitSpeechRecognition: FakeRecognition });
  assert.equal(wakeSupported(), false, 'app 1.4');
  const old: string[] = [];
  startWake({ lang: 'en', onWake: () => undefined, onState: (s) => old.push(s) });
  assert.deepEqual(old, ['unsupported']);
  assert.equal(made.length, 0);
});

// ---------- Android files and the server ----------
const javaPath = 'mobile/android/app/src/main/java/com/archstone/connect/MainActivity.java';
/** The body of a Java method, from its name to the next method-level closing brace. */
function method(java: string, head: string): string {
  const at = java.indexOf(head);
  assert.ok(at >= 0, head);
  const end = java.indexOf('\n    }\n', at);
  return java.slice(at, end > at ? end : undefined);
}

test('MainActivity: wake listening is for the CRM page, on screen, and asks for the mic only from the wake switch', () => {
  const java = read(javaPath).replace(/\r\n/g, '\n');
  assert.match(java, /@JavascriptInterface\s+public boolean wakeAvailable\(\) \{\s+return onCrmPage\(\)/);
  assert.match(method(java, 'public void wakeStart(String lang, boolean ask)'), /if \(!onCrmPage\(\)\) return;/);
  assert.match(java, /@JavascriptInterface\s+public void wakeStop\(\)/);
  const start = method(java, 'private void startWake(String lang, boolean ask)');
  assert.match(start, /onCrmPage\(\)/);
  assert.match(start, /if \(!visible\) return;/);
  assert.match(start, /requestPermissions\(this, new String\[\] \{ Manifest\.permission\.RECORD_AUDIO \}/);
  // No tap, no prompt: without the permission a start that is not from the switch reports 'denied' and asks nothing.
  const noAsk = start.indexOf('if (!ask)');
  assert.ok(noAsk > 0 && noAsk < start.indexOf('requestPermissions'), 'the ask check comes before the prompt');
  assert.match(start.slice(noAsk, start.indexOf('requestPermissions')), /reportWake\("denied", ""\);\s+return;/);
  // A cancelled prompt (empty results) is not a refusal.
  const result = method(java, 'public void onRequestPermissionsResult(');
  assert.match(result, /if \(grantResults\.length == 0\) \{[\s\S]*?reportWake\("stopped", ""\);\s+return;/);
  // A language the phone cannot listen in is said, not a silent stop; the on-device check matches the one that chose it.
  assert.match(java, /reportWake\("unsupported", ""\);\s+stopWake\(true\);/);
  assert.match(java, /final boolean onDevice = wakeOnDevice && Build\.VERSION\.SDK_INT >= 33 && SpeechRecognizer\.isOnDeviceRecognitionAvailable\(this\);\s+if \(onDevice\)/);
  const listen = method(java, 'private void listenForWake()');
  assert.match(listen, /if \(!wakeWanted \|\| !visible \|\| !onCrmPage\(\)\) return;/);

  // RECORD_AUDIO is asked for in one place only: the wake start path.
  const asks = [...java.matchAll(/requestPermissions\([^;]*RECORD_AUDIO/g)];
  assert.equal(asks.length, 1);
  const create = method(java, 'public void onCreate(Bundle savedInstanceState)');
  assert.doesNotMatch(create, /RECORD_AUDIO|requestPermissions|startWake|listenForWake|startListening/);

  // Any new page (reload, sign-out) stops wake listening; the new page starts it again itself if it should.
  const started = method(java, 'public void onPageStarted(WebView webView)');
  assert.match(started, /if \(wakeWanted \|\| wakeRecognizer != null\) stopWake\(false\);/);

  const pause = method(java, 'public void onPause()');
  assert.match(pause, /destroyWakeRecognizer\(\)/);
  assert.match(pause, /reportWake\("stopped"/);
  assert.match(method(java, 'public void onDestroy()'), /stopWake\(/);
  assert.match(java, /createOnDeviceSpeechRecognizer\(this\)/);
  assert.match(java, /SpeechRecognizer\.createSpeechRecognizer\(this\)/);
  assert.match(java, /JSONObject\.quote\(event\)/);
  assert.doesNotMatch(java, /\bMediaRecorder\b|\bAudioRecord\b/);
  assert.doesNotMatch(java, /extends Service\b|startForeground/);
});

test('manifest: speech service query and the mic comment', () => {
  const xml = read('mobile/android/app/src/main/AndroidManifest.xml');
  assert.match(xml, /<queries>[\s\S]*<action android:name="android\.speech\.RecognitionService" \/>[\s\S]*<\/queries>/);
  assert.match(xml, /opt-in “Hey CRM” wake word while the CRM is open on screen\. Call sync never uses it\./);
  assert.doesNotMatch(xml, /FOREGROUND_SERVICE_MICROPHONE/);
});

test('the admin switching the wake word or voice off stops a running listener', async () => {
  const { wakeAllowedByConfig } = await load();
  assert.equal(wakeAllowedByConfig({ enabled: true, wake_word: true }), true);
  assert.equal(wakeAllowedByConfig({ enabled: true }), true, 'allowed by default');
  assert.equal(wakeAllowedByConfig({ enabled: true, wake_word: false }), false);
  assert.equal(wakeAllowedByConfig({ enabled: false, wake_word: true }), false);
  assert.equal(wakeAllowedByConfig(null), false);
  // Saving the voice settings tells open screens; the assistant fetches them again on that, on screen and every minute.
  const route = read('server/routes/aiExec.ts');
  const put = route.indexOf("aiExec.put('/ai/voice/settings'");
  assert.match(route.slice(put, put + 900), /broadcast\('ai_voice'\)/);
  const tsx = read('web/src/components/Assistant.tsx');
  assert.match(tsx, /wakeAllowedByConfig\(vWake\.c\)/);
  assert.match(tsx, /detail === 'ai_voice'\) void loadVoice\(\)/);
  assert.match(tsx, /setInterval\(onShow, 60000\)/);
  // A replaced listener's late report never hides the pill; reading aloud (spoken alerts too) pauses the listener.
  assert.match(tsx, /onState: \(st\) => \{\s+if \(!live\) return;/);
  assert.match(tsx, /onSpeakingChange\(setSpeakingNow\)/);
  assert.match(tsx, /!speakingNow/);
  // Blocked is remembered until the switch is tapped, so it is not retried (and the notice not repeated) by itself.
  assert.match(tsx, /&& !wakeStuck;/);
});

test('server: wake word is allowed by default and sent with the voice config', async () => {
  const settings = read('server/services/aiExec/settings.ts');
  assert.match(settings, /wake_word: z\.boolean\(\)\.default\(true\)/);
  assert.match(settings, /wake_word: true,/);
  const route = read('server/routes/aiExec.ts');
  const at = route.indexOf("aiExec.get('/ai/voice/config'");
  assert.ok(at > 0);
  assert.match(route.slice(at, at + 600), /wake_word/);
  assert.match(read('web/src/pages/AiCenter.tsx'), /Allow “Hey CRM” wake word \(each person still switches it on for their own device\)/);
});
