// Release G voice capture rules, run under node with synthetic sound levels (no browser): when a spoken question starts
// and ends, which transcripts are too short to send, which engine turns speech into words, and lead links in answers.
import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import {
  DIDNT_CATCH, MIN_SILENCE_SECONDS, chooseSttEngine, createSpeechGate, effectiveSilenceSeconds, isFragment, type SpeechGateEvent,
} from '../shared/voiceCapture.ts';
import { leadHref, splitLeadRefs } from '../shared/leadRefs.ts';
import { VOICE_LANGS } from '../shared/voiceText.ts';

const FRAME = 16; // about one animation frame
/** Feeds `ms` of frames at a level; returns every event and the time reached. */
function feed(gate: ReturnType<typeof createSpeechGate>, from: number, ms: number, level: number | ((t: number) => number), out: { t: number; ev: SpeechGateEvent }[]) {
  let t = from;
  for (; t < from + ms; t += FRAME) {
    const ev = gate.push(typeof level === 'function' ? level(t) : level, t);
    out.push({ t, ev });
    if (gate.done) return t + FRAME;
  }
  return t;
}
const QUIET = 0.004;
const SPEECH = 0.12;

describe('end of speech', () => {
  test('the silence setting: at least 2.0 s, at most 5 s, 2.5 s when missing', () => {
    assert.equal(MIN_SILENCE_SECONDS, 2);
    assert.equal(effectiveSilenceSeconds(1.5), 2, 'the saved 1.5 s becomes 2.0 s');
    assert.equal(effectiveSilenceSeconds(0.8), 2);
    assert.equal(effectiveSilenceSeconds(3), 3);
    assert.equal(effectiveSilenceSeconds(9), 5);
    assert.equal(effectiveSilenceSeconds(undefined), 2.5);
    assert.equal(effectiveSilenceSeconds(Number.NaN), 2.5);
  });

  test('a quiet start, then speech with 0.8 s pauses does NOT end; 2 s of silence after speech ends it', () => {
    const gate = createSpeechGate({ silenceSeconds: 1.5 });
    const ev: { t: number; ev: SpeechGateEvent }[] = [];
    let t = feed(gate, 0, 600, QUIET, ev);
    assert.ok(ev.some((e) => e.ev === 'calibrating'));
    assert.ok(!gate.heard);
    // Three phrases with 0.8 s pauses between them.
    for (let i = 0; i < 3; i++) {
      t = feed(gate, t, 900, SPEECH, ev);
      if (i < 2) t = feed(gate, t, 800, QUIET, ev);
    }
    assert.ok(gate.heard);
    assert.equal(ev.filter((e) => e.ev === 'speech_start').length, 1);
    assert.ok(!gate.done, 'pauses of 0.8 s never end the question');
    const quietFrom = t;
    t = feed(gate, t, 1900, QUIET, ev);
    assert.ok(!gate.done, 'not before 2.0 s of quiet (the saved 1.5 s is raised)');
    t = feed(gate, t, 400, QUIET, ev);
    assert.ok(gate.done);
    const end = ev.find((e) => e.ev === 'end')!;
    assert.ok(end.t - quietFrom >= 2000 && end.t - quietFrom < 2200, `ended ${end.t - quietFrom} ms after speech`);
  });

  test('about 250 ms of loud sound is needed before speech counts; a click or a cough does not', () => {
    const gate = createSpeechGate({ silenceSeconds: 2 });
    const ev: { t: number; ev: SpeechGateEvent }[] = [];
    let t = feed(gate, 0, 400, QUIET, ev);
    t = feed(gate, t, 120, SPEECH, ev); // a click
    t = feed(gate, t, 400, QUIET, ev);
    assert.ok(!gate.heard, 'a short noise is not speech');
    t = feed(gate, t, 300, SPEECH, ev);
    assert.ok(gate.heard);
    const start = ev.find((e) => e.ev === 'speech_start')!;
    assert.ok(start.t >= 920 + 230, 'heard only after about 250 ms of speech');
  });

  test('never ends sooner than 1.2 s after the first speech, and gives up when nobody speaks', () => {
    const gate = createSpeechGate({ silenceSeconds: 2, minSpeechMs: 3000 });
    const ev: { t: number; ev: SpeechGateEvent }[] = [];
    let t = feed(gate, 0, 400, QUIET, ev);
    t = feed(gate, t, 300, SPEECH, ev);
    t = feed(gate, t, 2100, QUIET, ev);
    assert.ok(!gate.done, 'the minimum time after the first speech holds');
    feed(gate, t, 1500, QUIET, ev);
    assert.ok(gate.done);

    const silent = createSpeechGate({ silenceSeconds: 2, noSpeechSeconds: 3 });
    const evs: { t: number; ev: SpeechGateEvent }[] = [];
    feed(silent, 0, 4000, QUIET, evs);
    assert.equal(evs.at(-1)!.ev, 'no_speech');
    assert.equal(silent.push(SPEECH, 5000), 'no_speech', 'a finished gate stays finished');
  });

  test('the room level does not climb into speech level during a long question', () => {
    const gate = createSpeechGate({ silenceSeconds: 2.5 });
    const ev: { t: number; ev: SpeechGateEvent }[] = [];
    let t = feed(gate, 0, 400, 0.01, ev);
    const startThreshold = gate.threshold;
    // 20 s of speech with soft, breathy parts just under the threshold between words.
    for (let i = 0; i < 20; i++) {
      t = feed(gate, t, 700, SPEECH, ev);
      t = feed(gate, t, 300, startThreshold * 0.9, ev);
    }
    assert.ok(gate.noise <= 0.02 + 1e-9, `room level stays at most twice the start (${gate.noise})`);
    assert.ok(gate.threshold < SPEECH / 2, 'speech is still far above the threshold');
    assert.ok(!gate.done);
    // A quieter room later is learnt quickly.
    t = feed(gate, t, 500, 0.003, ev);
    assert.ok(gate.noise < 0.01);
  });

  test('a person who starts speaking at once is still heard (the quietest start frame is the room)', () => {
    const gate = createSpeechGate({ silenceSeconds: 2 });
    const ev: { t: number; ev: SpeechGateEvent }[] = [];
    let t = feed(gate, 0, 100, QUIET, ev);
    t = feed(gate, t, 1200, SPEECH, ev);
    assert.ok(gate.heard);
    feed(gate, t, 2600, QUIET, ev);
    assert.ok(gate.done);
  });
});

describe('fragments', () => {
  test('empty, or one word under 4 letters, is not sent', () => {
    for (const t of ['', '   ', null, undefined, 'A', 'is', 'um.', 'हाँ', '5', '...']) assert.equal(isFragment(t as string), true, String(t));
    for (const t of ['is pending', 'leads', 'Show hot leads', 'आज के फॉलो-अप', 'नमस्ते', 'what']) assert.equal(isFragment(t), false, t);
  });
  test('the "didn\'t catch that" line exists in every voice language', () => {
    for (const l of VOICE_LANGS) assert.ok(DIDNT_CATCH[l].length > 10);
    assert.equal(DIDNT_CATCH.en, "Sorry, I didn't catch that. Please say it again.");
  });
});

describe('which engine', () => {
  const web = { inApp: false, browserStt: true, recorder: true, geminiReady: true };
  test('auto: browser for English and Hindi on the web; Gemini for Marathi, the app, browsers without recognition, or after a failure', () => {
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'en' }), 'browser');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'hi' }), 'browser');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'mr' }), 'gemini');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'en', inApp: true }), 'gemini');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'en', browserStt: false }), 'gemini', 'Firefox, Safari without recognition');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'en', browserFailed: true }), 'gemini');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'mr', geminiReady: false }), 'browser', 'no Gemini key: the browser is better than nothing');
    assert.equal(chooseSttEngine({ ...web, setting: 'auto', lang: 'en', inApp: true, geminiReady: false }), null);
  });
  test('saved gemini and browser keep their meaning', () => {
    assert.equal(chooseSttEngine({ ...web, setting: 'gemini', lang: 'en' }), 'gemini');
    assert.equal(chooseSttEngine({ ...web, setting: 'gemini', lang: 'en', geminiReady: false }), 'browser');
    assert.equal(chooseSttEngine({ ...web, setting: 'gemini', lang: 'en', recorder: false }), 'browser');
    assert.equal(chooseSttEngine({ ...web, setting: 'browser', lang: 'mr' }), 'browser');
    assert.equal(chooseSttEngine({ ...web, setting: 'browser', lang: 'en', browserStt: false }), 'gemini');
    assert.equal(chooseSttEngine({ ...web, setting: 'browser', lang: 'en', inApp: true }), 'gemini', 'the app never uses browser recognition');
    assert.equal(chooseSttEngine({ ...web, setting: 'gemini', lang: 'en', geminiReady: false, browserStt: false }), null);
  });
});

describe('lead links', () => {
  const join = (t: string) => splitLeadRefs(t).map((p) => p.text).join('');
  test('Name (#id) becomes one lead part; verbs before the name stay text; the text is kept exactly', () => {
    const parts = splitLeadRefs('Call Rahul Sharma (#123) today.');
    assert.deepEqual(parts, [
      { kind: 'text', text: 'Call ' },
      { kind: 'lead', text: 'Rahul Sharma (#123)', id: 123, name: 'Rahul Sharma' },
      { kind: 'text', text: ' today.' },
    ]);
    assert.equal(leadHref(123), '/leads/123');
    for (const t of ['Call Rahul Sharma (#123) today.', 'Top: Rahul (#1), Priya (#2) and 3 more', 'Duplicates (#1, #2) found.', 'Open #88 next.', 'नमस्ते राहुल शर्मा (#45) को'])
      assert.equal(join(t), t);
  });
  test('several ids, a bare id, Devanagari names and "lead #"', () => {
    const many = splitLeadRefs('Duplicates (#1, #2) found.').filter((p) => p.kind === 'lead');
    assert.deepEqual(many.map((p) => p.kind === 'lead' && p.id), [1, 2]);
    const bare = splitLeadRefs('Open lead #88 next.').find((p) => p.kind === 'lead');
    assert.deepEqual(bare, { kind: 'lead', text: '#88', id: 88, name: null });
    assert.ok(splitLeadRefs('Open #88 next.').every((p) => p.kind === 'text'), 'a bare #88 is not a lead');
    const deva = splitLeadRefs('राहुल शर्मा (#45) को कॉल करें').find((p) => p.kind === 'lead');
    assert.equal(deva?.kind === 'lead' && deva.name, 'राहुल शर्मा');
    const word = splitLeadRefs('Priya (lead #5) and Amit [#6]').filter((p) => p.kind === 'lead');
    assert.deepEqual(word.map((p) => p.kind === 'lead' && [p.name, p.id]), [['Priya', 5], ['Amit', 6]]);
  });
  test('no links for things that only look like ids', () => {
    for (const t of ['C# code', 'Tower #0', 'room (#12a)', 'phone 98765#4321', 'no ids here', '']) {
      assert.ok(splitLeadRefs(t).every((p) => p.kind === 'text'), t);
    }
  });
});
