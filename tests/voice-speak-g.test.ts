// Release G fix: answers are read aloud on phones that list no voices, and inside the Android app 1.5 by the
// phone's own text-to-speech. Runs web/src/lib/voice.ts under node with a stubbed window (as ai-matrix does).
import { test, after, mock } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const g = globalThis as any;
const savedNavigator = Object.getOwnPropertyDescriptor(globalThis, 'navigator');
after(() => {
  for (const k of ['window', 'SpeechSynthesisUtterance']) delete g[k];
  if (savedNavigator) Object.defineProperty(globalThis, 'navigator', savedNavigator);
});

interface Fake { utterances: any[]; cancels: number }
function browser(voices: { lang: string; name: string }[], app?: Record<string, unknown>): Fake {
  const f: Fake = { utterances: [], cancels: 0 };
  g.window = {
    isSecureContext: true,
    speechSynthesis: {
      paused: false, resume: () => undefined, addEventListener: () => undefined, removeEventListener: () => undefined,
      getVoices: () => voices, speak: (u: any) => { f.utterances.push(u); }, cancel: () => { f.cancels++; },
    },
    ...(app ? { ArchstoneApp: app } : {}),
  };
  Object.defineProperty(globalThis, 'navigator', { value: { userAgent: 'test' }, configurable: true, writable: true });
  g.SpeechSynthesisUtterance = class { text: string; lang = ''; voice: unknown = null; rate = 1; volume = 1; onstart: any; onend: any; onerror: any; constructor(t: string) { this.text = t; } };
  return f;
}
const flush = async () => { for (let i = 0; i < 5; i++) await Promise.resolve(); };
const voiceLib = () => import('../web/src/lib/voice.ts');

test('a phone that lists no voices still reads the answer, in English, with its default voice', async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    const voice = await voiceLib();
    const f = browser([]);
    const errs: any[] = [];
    let starts = 0, ends = 0;
    voice.speak('Three new leads today. Call Ravi first.', { lang: 'en', rate: 1, onStart: () => starts++, onEnd: () => ends++, onError: (e) => errs.push(e) });
    mock.timers.tick(1600); // the one-time wait for a voice list
    await flush();
    assert.equal(errs.length, 0);
    assert.ok(f.utterances.length >= 1, 'speech was started');
    assert.equal(f.utterances[0].voice, null, 'no voice forced: the phone picks its default');
    assert.equal(f.utterances[0].lang, 'en-IN');
    f.utterances[0].onstart();
    assert.equal(starts, 1);
    while (f.utterances.length && ends === 0) { const u = f.utterances.shift(); u.onend(); await flush(); }
    assert.equal(ends, 1);

    // The second answer does not wait for a voice list again.
    voice.speak('Done.', { lang: 'en', rate: 1 });
    await flush();
    assert.equal(f.utterances.length, 1, 'spoken at once');
    voice.stopSpeaking();
  } finally {
    mock.timers.reset();
  }
});

test('voices listed but none English: English is still tried; Hindi without a Hindi voice is refused', async () => {
  const voice = await voiceLib();
  const f = browser([{ lang: 'de-DE', name: 'German' }]);
  voice.speak('Hello.', { lang: 'en', rate: 1 });
  await flush();
  assert.equal(f.utterances[0]?.lang, 'en-IN');
  voice.stopSpeaking();

  browser([{ lang: 'en-IN', name: 'English' }]);
  const errs: any[] = [];
  voice.speak('नमस्ते', { lang: 'hi', rate: 1, onError: (e) => errs.push(e) });
  await flush();
  assert.equal(errs[0]?.code, 'no-voice');
});

test('a device that accepts speech but never starts it reports "no voice" after a few seconds and goes quiet', async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    const voice = await voiceLib();
    const f = browser([{ lang: 'en-IN', name: 'English' }]);
    const errs: any[] = [];
    let ends = 0;
    voice.speak('Hello there.', { lang: 'en', rate: 1, onEnd: () => ends++, onError: (e) => errs.push(e) });
    await flush();
    assert.equal(f.utterances.length, 1);
    const cancels = f.cancels;
    mock.timers.tick(7000);
    assert.equal(errs.length, 0, 'still waiting');
    mock.timers.tick(1500);
    assert.equal(errs[0]?.code, 'no-start', 'not "no voice": the device has one, it just did not start');
    assert.equal(ends, 1);
    assert.ok(f.cancels > cancels, 'the stuck speech is cancelled');
    assert.equal(voice.isSpeaking(), false);
  } finally {
    mock.timers.reset();
  }
});

test('a speech that started is never cut off by the start check; language-unavailable says "no voice"', async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    const voice = await voiceLib();
    const f = browser([{ lang: 'en-IN', name: 'English' }]);
    const errs: any[] = [];
    voice.speak('Hello there.', { lang: 'en', rate: 1, onError: (e) => errs.push(e) });
    await flush();
    f.utterances[0].onstart();
    mock.timers.tick(20000);
    assert.equal(errs.length, 0);
    voice.stopSpeaking();

    const f2 = browser([{ lang: 'en-IN', name: 'English' }]);
    voice.speak('Hello.', { lang: 'en', rate: 1, onError: (e) => errs.push(e) });
    await flush();
    f2.utterances[0].onerror({ error: 'language-unavailable' });
    assert.equal(errs[0]?.code, 'no-voice');
  } finally {
    mock.timers.reset();
  }
});

test('Android app 1.5: the phone reads the answer; events with the right id only; Stop silences the phone', async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    const voice = await voiceLib();
    const calls: any[] = [];
    let stops = 0;
    const app = { pushToken: () => '', takeLink: () => '', micVoice: () => true, ttsSpeak: (...a: any[]) => { calls.push(a); }, ttsStop: () => { stops++; } };
    const f = browser([], app);
    delete g.window.speechSynthesis; // the WebView's own speech is not needed
    assert.equal(voice.voiceSupport().tts, true, 'the app can read aloud even without browser speech');

    let starts = 0, ends = 0;
    const errs: any[] = [];
    voice.speak('Two hot leads. Call Meera first.', { lang: 'en', rate: 1.1, onStart: () => starts++, onEnd: () => ends++, onError: (e) => errs.push(e) });
    assert.equal(calls.length, 1);
    const [id, text, lang, rate] = calls[0];
    assert.match(id, /^a\d+$/);
    assert.equal(text, 'Two hot leads. Call Meera first.');
    assert.equal(lang, 'en-IN');
    assert.equal(rate, 1.1);
    assert.equal(f.utterances.length, 0, 'no browser speech in the app');

    g.window.archstoneTts('a999', 'end'); // another answer's event
    assert.equal(ends, 0);
    g.window.archstoneTts(id, 'start');
    assert.equal(starts, 1);
    mock.timers.tick(60000);
    assert.equal(errs.length, 0, 'a started answer is not cut off');
    g.window.archstoneTts(id, 'end');
    g.window.archstoneTts(id, 'end');
    assert.equal(ends, 1, 'onEnd once');

    // Stop while reading: the phone is told to stop, and the answer ends once.
    voice.speak('Another answer.', { lang: 'hi', rate: 1, onEnd: () => ends++ });
    assert.equal(calls[1][2], 'hi-IN');
    voice.stopSpeaking();
    assert.ok(stops >= 1);
    assert.equal(ends, 2);
    g.window.archstoneTts(calls[1][0], 'end');
    assert.equal(ends, 2, 'a late end changes nothing');

    // No voice on the phone for the language: said plainly.
    voice.speak('मराठी उत्तर', { lang: 'mr', rate: 1, onError: (e) => errs.push(e) });
    g.window.archstoneTts(calls[2][0], 'no-voice');
    assert.equal(errs[0]?.code, 'no-voice');
    assert.match(errs[0].message, /Text-to-speech/);

    // The engine never answers: reported after a while, and the phone is told to stop.
    const before = stops;
    voice.speak('Hello.', { lang: 'en', rate: 1, onError: (e) => errs.push(e) });
    mock.timers.tick(12500);
    assert.equal(errs[1]?.code, 'no-start');
    assert.match(errs[1].message, /Text-to-speech/);
    assert.ok(stops > before);
  } finally {
    mock.timers.reset();
  }
});

test('a device that lists no voices and stays silent holds up only the first answer, not every answer', async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    const voice = await voiceLib();
    browser([]);
    const errs: any[] = [];
    voice.speak('First.', { lang: 'en', rate: 1, onError: (e) => errs.push(e) });
    await flush();
    mock.timers.tick(8100);
    assert.equal(errs[0]?.code, 'no-start');
    let ends = 0;
    voice.speak('Second.', { lang: 'en', rate: 1, onEnd: () => ends++, onError: (e) => errs.push(e) });
    await flush();
    assert.equal(errs[1]?.code, 'no-start', 'fails at once, no new 8 s wait');
    assert.equal(ends, 1);
  } finally {
    mock.timers.reset();
  }
});

test('the app reads aloud for the CRM only, stops when left, and still never records', () => {
  const java = readFileSync('mobile/android/app/src/main/java/com/archstone/connect/MainActivity.java', 'utf8').replace(/\r\n/g, '\n');
  const at = java.indexOf('public void ttsSpeak(');
  assert.ok(at > 0);
  assert.match(java.slice(at, at + 300), /if \(!onCrmPage\(\)/);
  assert.match(java, /public void ttsStop\(\)/);
  const pause = java.slice(java.indexOf('public void onPause()'), java.indexOf('public void onDestroy()'));
  assert.match(pause, /stopSpeaking\(\)/);
  assert.match(java, /tts\.shutdown\(\)/);
  assert.doesNotMatch(java, /\bMediaRecorder\b|\bAudioRecord\b/);
  // App 1.5: the mic is asked for only from the "Hey CRM" switch, never at app start.
  const create = java.slice(java.indexOf('public void onCreate(Bundle'), java.indexOf('\n    }\n', java.indexOf('public void onCreate(Bundle')));
  assert.ok(create.length > 50, 'onCreate was found');
  assert.doesNotMatch(create, /RECORD_AUDIO|requestPermissions/);
  assert.match(java.slice(at, at + 500), /if \(!visible\)/, 'nothing is read aloud in the background');
  assert.match(java, /if \(ttsFailed\) \{ ttsFailed = false;/, 'a failed engine is tried again');
  const manifest = readFileSync('mobile/android/app/src/main/AndroidManifest.xml', 'utf8');
  assert.match(manifest, /android\.intent\.action\.TTS_SERVICE/);
});
