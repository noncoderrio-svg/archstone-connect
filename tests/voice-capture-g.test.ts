// AI executive, Release G: voice capture, more cases. The speech gate with frames at the browser's real frame rate,
// the whole choice table for the speech engine, more fragment cases, lead links on any text, and recordClip itself
// (web/src/lib/voice.ts) run under node with a stubbed microphone, recorder, audio meter and animation frames:
// "speak now" only after the recorder really started, pauses do not end a question, the mic stays open inside a
// session and is given back on releaseMic.
import assert from 'node:assert/strict';
import { after, describe, test } from 'node:test';
import { chooseSttEngine, createSpeechGate, effectiveSilenceSeconds, isFragment } from '../shared/voiceCapture.ts';
import { splitLeadRefs } from '../shared/leadRefs.ts';

const FRAME = 1000 / 60;
/** Feeds `ms` of frames at one level, from time `t`; returns the new time and every event seen. */
function feed(gate: ReturnType<typeof createSpeechGate>, t: number, ms: number, level: number | (() => number)) {
  const seen: string[] = [];
  const end = t + ms;
  for (; t < end; t += FRAME) seen.push(gate.push(typeof level === 'number' ? level : level(), t));
  return { t, seen };
}

describe('the speech gate at 60 frames a second', () => {
  test('a saved 1.5 s is used as 2.0 s: still listening after 1.6 s of quiet, ended by 2.1 s', () => {
    const gate = createSpeechGate({ silenceSeconds: 1.5 });
    let { t } = feed(gate, 0, 500, 0.004);
    ({ t } = feed(gate, t, 1500, 0.08));
    let r = feed(gate, t, 1600, 0.004);
    assert.ok(!r.seen.includes('end'), 'not yet after 1.6 s');
    r = feed(gate, r.t, 500, 0.004);
    assert.ok(r.seen.includes('end'), 'ended by 2.1 s');
  });

  test('a slow speaker with ten 0.8 s pauses and soft words is never cut off', () => {
    const gate = createSpeechGate({ silenceSeconds: 2.5 });
    let { t } = feed(gate, 0, 400, 0.003);
    for (let i = 0; i < 10; i++) {
      const a = feed(gate, t, 700, 0.03); // soft speech, 10x the room
      const b = feed(gate, a.t, 800, 0.003);
      assert.ok(![...a.seen, ...b.seen].includes('end'), `pause ${i}`);
      t = b.t;
    }
    assert.ok(gate.heard);
    assert.ok(feed(gate, t, 2700, 0.003).seen.includes('end'));
  });

  test('a fan that gets louder never pushes the speech threshold over normal speech', () => {
    const gate = createSpeechGate({ silenceSeconds: 2.5, noSpeechSeconds: 60 });
    let { t } = feed(gate, 0, 400, 0.004);
    // 20 s of a fan rising from 0.004 to 0.02, no speech.
    let level = 0.004;
    ({ t } = feed(gate, t, 20_000, () => { level = Math.min(0.02, level + 0.00002); return level; }));
    assert.ok(gate.noise <= 0.008 + 1e-9, `room level ${gate.noise} stays at most twice the start`);
    assert.ok(gate.threshold < 0.06, `threshold ${gate.threshold} is below normal speech`);
    const r = feed(gate, t, 400, 0.06);
    assert.ok(r.seen.includes('speech_start'), 'normal speech is still heard');
  });

  test('a beep or a click shorter than 250 ms is not speech, and nobody speaking ends with no_speech', () => {
    const gate = createSpeechGate({ silenceSeconds: 2.5, noSpeechSeconds: 3 });
    let { t } = feed(gate, 0, 400, 0.004);
    const beep = feed(gate, t, 160, 0.2);
    assert.ok(!beep.seen.includes('speech_start'));
    ({ t } = feed(gate, beep.t, 3000, 0.004));
    assert.equal(gate.heard, false);
    assert.equal(gate.done, true);
    assert.equal(gate.push(0.5, t + 10), 'no_speech', 'stays done');
  });

  test('a noisy room with zero frames at the start (meter not flowing yet) still ends after the question', () => {
    const gate = createSpeechGate({ silenceSeconds: 1.5 });
    let { t } = feed(gate, 0, 2 * FRAME, 0); // two zero frames
    ({ t } = feed(gate, t, 1000, 0.02)); // site visit, traffic: 0.02 room level
    ({ t } = feed(gate, t, 3000, 0.12)); // the question
    assert.ok(gate.heard);
    const r = feed(gate, t, 2500, 0.02);
    assert.ok(r.seen.includes('end'), `ended in the noisy room (threshold ${gate.threshold})`);
  });

  test('bad numbers from the meter count as silence, never as speech', () => {
    const gate = createSpeechGate({ silenceSeconds: 2 });
    const r = feed(gate, 0, 1000, () => NaN);
    assert.ok(!r.seen.includes('speech_start'));
    assert.equal(effectiveSilenceSeconds(Number.NaN), 2.5);
    assert.equal(effectiveSilenceSeconds(-1), 2.5);
    assert.equal(effectiveSilenceSeconds(99), 5);
  });
});

describe('which engine, the whole table', () => {
  const langs = ['en', 'hi', 'mr'] as const;
  test('every combination gives a usable engine or none, and the app never uses browser recognition', () => {
    for (const setting of ['auto', 'gemini', 'browser'] as const) {
      for (const lang of langs) {
        for (const inApp of [false, true]) {
          for (const browserStt of [false, true]) {
            for (const recorder of [false, true]) {
              for (const geminiReady of [false, true]) {
                for (const browserFailed of [false, true]) {
                  const o = { setting, lang, inApp, browserStt, recorder, geminiReady, browserFailed };
                  const got = chooseSttEngine(o);
                  const browserOk = browserStt && !inApp && !browserFailed;
                  const geminiOk = geminiReady && recorder;
                  const label = JSON.stringify(o);
                  if (got === 'browser') assert.ok(browserOk, label);
                  if (got === 'gemini') assert.ok(geminiOk, label);
                  if (got === null) assert.ok(inApp ? !geminiOk : !browserOk && !geminiOk, label);
                  if (inApp) assert.notEqual(got, 'browser', label);
                  if (setting === 'auto' && lang === 'mr' && geminiOk) assert.equal(got, 'gemini', `Marathi goes to Gemini: ${label}`);
                  if (setting === 'auto' && lang !== 'mr' && browserOk) assert.equal(got, 'browser', `live words: ${label}`);
                }
              }
            }
          }
        }
      }
    }
  });
});

describe('fragments, more cases', () => {
  test('cut-off starts and one-word noises are held back; short real questions go through', () => {
    for (const s of ['', '   ', 'A', 'is', 'the', 'हाँ', 'ok.', '...', '?', 'uh']) assert.equal(isFragment(s), true, JSON.stringify(s));
    for (const s of ['is pending', 'leads', 'Rahul', 'मेरे लीड', 'आजचे फॉलो-अप', 'hot leads?']) assert.equal(isFragment(s), false, s);
  });
  test('one-word Hindi questions count their vowel signs: "लीड्स" and "बुकिंग" go through', () => {
    for (const s of ['लीड्स', 'बुकिंग', 'फॉलोअप']) assert.equal(isFragment(s), false, s);
    for (const s of ['हाँ', 'कल', 'जी']) assert.equal(isFragment(s), true, s);
  });
});

describe('lead links on any text', () => {
  test('ids of other things never become lead links', () => {
    for (const t of ['Action #12 is waiting for an admin.', 'booking #45 is paid', 'Booking (#45) is paid', 'Flat #304 is free',
      'Skyline Tower (#3) has 4 flats', 'The site visit (#9) moved', 'Payment #7 came in']) {
      assert.ok(splitLeadRefs(t).every((p) => p.kind === 'text'), t);
    }
    const ok = splitLeadRefs('Rahul Sharma (#12) and lead #13').filter((p) => p.kind === 'lead');
    assert.deepEqual(ok.map((p) => p.kind === 'lead' && p.id), [12, 13]);
  });
  test('joining the parts always gives back the text, and every link id is a whole number in range', () => {
    const pieces = ['Rahul Sharma (#12)', ' and ', '#', '(#', '#0', '#1234567890', 'Priya (#3, #4)', 'प्रिया (#77)', 'lead #9', 'flat A-#2', '₹45 lakh', '\n', '(#)', 'x#5'];
    let seed = 7;
    const rand = () => { seed = (seed * 1103515245 + 12345) % 2 ** 31; return seed / 2 ** 31; };
    for (let i = 0; i < 300; i++) {
      const text = Array.from({ length: 1 + Math.floor(rand() * 6) }, () => pieces[Math.floor(rand() * pieces.length)]).join('');
      const parts = splitLeadRefs(text);
      assert.equal(parts.map((p) => p.text).join(''), text, text);
      for (const p of parts) if (p.kind === 'lead') assert.ok(Number.isInteger(p.id) && p.id >= 1 && p.id <= 999_999_999, `${text} -> ${p.id}`);
    }
  });
});

// ---------- recordClip in a stubbed browser ----------
interface Mic { events: string[]; opened: number; stopped: number; level: number; frames: ((now: number) => void)[] }
function stubBrowser(): Mic {
  const mic: Mic = { events: [], opened: 0, stopped: 0, level: 0.004, frames: [] };
  const g = globalThis as any;
  class Track { readyState = 'live'; stop() { if (this.readyState === 'live') { this.readyState = 'ended'; mic.stopped++; } } }
  class Stream { tracks = [new Track()]; getTracks() { return this.tracks; } getAudioTracks() { return this.tracks; } }
  class Recorder {
    static isTypeSupported = (t: string) => t === 'audio/webm;codecs=opus';
    state = 'inactive'; mimeType = 'audio/webm;codecs=opus';
    ondataavailable: any; onstop: any; onerror: any; onstart: any;
    constructor(_s: unknown) { mic.events.push('recorder created'); }
    start() { this.state = 'recording'; mic.events.push('recorder started'); setTimeout(() => this.onstart?.(), 5); }
    stop() { this.state = 'inactive'; this.ondataavailable?.({ data: new Blob(['sound']) }); setTimeout(() => this.onstop?.(), 0); }
  }
  class Ctx {
    state = 'running';
    createMediaStreamSource() { return { connect: () => undefined }; }
    createAnalyser() { return { fftSize: 1024, getFloatTimeDomainData: (a: Float32Array) => a.fill(mic.level) }; }
    close() { this.state = 'closed'; return Promise.resolve(); }
    resume() { return Promise.resolve(); }
  }
  g.window = { isSecureContext: true, AudioContext: Ctx };
  g.MediaRecorder = Recorder;
  g.requestAnimationFrame = (cb: (now: number) => void) => { mic.frames.push(cb); return mic.frames.length; };
  g.cancelAnimationFrame = () => undefined;
  Object.defineProperty(globalThis, 'navigator', {
    value: {
      userAgent: 'test',
      mediaDevices: {
        getUserMedia: async () => {
          mic.events.push('asked for mic');
          await new Promise((r) => setTimeout(r, 30)); // the permission / hardware delay where words used to be lost
          mic.opened++;
          mic.events.push('mic open');
          return new Stream();
        },
      },
    },
    configurable: true, writable: true,
  });
  return mic;
}
const savedNavigator = Object.getOwnPropertyDescriptor(globalThis, 'navigator');
function clearBrowser() {
  const g = globalThis as any;
  for (const k of ['window', 'MediaRecorder', 'requestAnimationFrame', 'cancelAnimationFrame']) delete g[k];
  if (savedNavigator) Object.defineProperty(globalThis, 'navigator', savedNavigator);
}
const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));
/** Runs animation frames for `ms` of browser time at one level. */
async function play(mic: Mic, clock: { t: number }, ms: number, level: number, isDone: () => boolean) {
  mic.level = level;
  const end = clock.t + ms;
  while (clock.t < end && !isDone()) {
    for (let i = 0; i < 50 && !mic.frames.length; i++) await wait(2);
    const cb = mic.frames.shift();
    if (!cb) break;
    clock.t += FRAME;
    cb(clock.t);
  }
}

describe('recordClip with a stubbed microphone', () => {
  after(clearBrowser);

  test('"speak now" comes only after the mic opened and the recorder started; pauses do not end it; silence does', async () => {
    const mic = stubBrowser();
    const voice = await import('../web/src/lib/voice.ts');
    let ended = false;
    const clip = voice.recordClip({ maxSeconds: 60, silenceSeconds: 1.5, onReady: () => mic.events.push('ready'), onSpeech: () => mic.events.push('speech') });
    clip.done.then(() => { ended = true; }, () => { ended = true; });
    const clock = { t: 1000 };
    for (let i = 0; i < 100 && !mic.events.includes('ready'); i++) await wait(5);
    const order = mic.events.filter((e) => e !== 'speech');
    assert.deepEqual(order.slice(0, 5), ['asked for mic', 'mic open', 'recorder created', 'recorder started', 'ready']);

    await play(mic, clock, 400, 0.004, () => ended);
    await play(mic, clock, 900, 0.08, () => ended);
    assert.ok(mic.events.includes('speech'));
    await play(mic, clock, 800, 0.004, () => ended);
    await play(mic, clock, 900, 0.08, () => ended);
    assert.equal(ended, false, 'a 0.8 s pause does not end the question');
    await play(mic, clock, 1500, 0.004, () => ended);
    assert.equal(ended, false, 'a saved 1.5 s is not enough any more');
    await play(mic, clock, 800, 0.004, () => ended);
    for (let i = 0; i < 50 && !ended; i++) await wait(5);
    assert.equal(ended, true, 'ended after 2 s of quiet');
    const blob = await clip.done;
    assert.ok(blob instanceof Blob);
    assert.equal(mic.stopped, 1, 'without keepStream the mic is given back at once');
    voice.releaseMic();
  });

  test('inside a session the mic stays open between questions and releaseMic gives it back', async () => {
    const mic = stubBrowser();
    const voice = await import('../web/src/lib/voice.ts');
    const clock = { t: 50_000 };
    for (let q = 0; q < 2; q++) {
      let ended = false;
      const clip = voice.recordClip({ maxSeconds: 60, silenceSeconds: 2, keepStream: true });
      clip.done.then(() => { ended = true; }, () => { ended = true; });
      for (let i = 0; i < 100 && !mic.frames.length; i++) await wait(5);
      await play(mic, clock, 400, 0.004, () => ended);
      await play(mic, clock, 600, 0.08, () => ended);
      await play(mic, clock, 2600, 0.004, () => ended);
      for (let i = 0; i < 50 && !ended; i++) await wait(5);
      assert.ok(await clip.done instanceof Blob, `question ${q + 1}`);
    }
    assert.equal(mic.opened, 1, 'the second question did not wait for the mic again');
    assert.equal(mic.stopped, 0, 'the mic stays open between questions');
    voice.releaseMic();
    assert.equal(mic.stopped, 1, 'releaseMic gives the mic back (the indicator goes off)');
  });

  test('Stop before the mic is ready gives nothing and leaves the mic closed', async () => {
    const mic = stubBrowser();
    const voice = await import('../web/src/lib/voice.ts');
    let ready = false;
    const clip = voice.recordClip({ maxSeconds: 60, silenceSeconds: 2, onReady: () => { ready = true; } });
    clip.cancel();
    assert.equal(await clip.done, null);
    await wait(60);
    assert.equal(ready, false, 'never said "speak now"');
    assert.equal(mic.opened <= 1 && mic.stopped === mic.opened, true, 'any mic that opened was closed again');
    voice.releaseMic();
  });

  test('inside a session: Stop (or close, or a hidden tab) while the mic is still opening turns the mic off, not kept warm', async () => {
    const mic = stubBrowser();
    const voice = await import('../web/src/lib/voice.ts');
    voice.releaseMic();
    const clip = voice.recordClip({ maxSeconds: 60, silenceSeconds: 2, keepStream: true });
    clip.cancel();
    voice.releaseMic(); // what ending the session does
    assert.equal(await clip.done, null);
    await wait(60); // getUserMedia resolves now
    assert.equal(mic.opened, 1);
    assert.equal(mic.stopped, 1, 'the late mic was stopped at once');
    // A cancel after the recorder started also gives the mic back at once.
    const again = voice.recordClip({ maxSeconds: 60, silenceSeconds: 2, keepStream: true });
    for (let i = 0; i < 100 && !mic.frames.length; i++) await wait(5);
    again.cancel();
    assert.equal(await again.done, null);
    for (let i = 0; i < 50 && mic.stopped < 2; i++) await wait(5);
    assert.equal(mic.stopped, 2, 'a cancelled clip never keeps the mic warm');
    voice.releaseMic();
  });
});
