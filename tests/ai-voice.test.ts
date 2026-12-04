// AI executive, Release B (voice): speech to text through our server, voice settings, spoken questions and Stop.
// Google is never called: globalThis.fetch is stubbed for googleapis.com, and the chat AI is a scripted stand-in.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-voice');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let orchestrator: typeof import('../server/services/aiExec/orchestrator.ts');
let config: typeof import('../server/config.ts')['config'];
const realFetch = globalThis.fetch;
let savedKey = '';

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 0, cacheWrite: 0 };
const say = (text: string): Reply => ({ provider: 'claude', model: 'claude-opus-5-5', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
const callTool = (name: string, id = `t${Math.random().toString(36).slice(2, 8)}`): Reply => ({
  provider: 'claude', model: 'claude-opus-5-5', text: '', calls: [{ id, name, args: {} }], raw: [{ type: 'tool_use', id, name, input: {} }], stop: 'tool', usage,
});

// A tiny WebM header: enough for the format check. Gemini is stubbed, so the sound itself does not matter.
const WEBM = Buffer.from([0x1a, 0x45, 0xdf, 0xa3, 0x9f, 0x42, 0x86, 0x81, 0x01, 0x42, 0xf7, 0x81, 0x01, 0x42, 0xf2, 0x81, 0x04]);

// ---------- Fake Google ----------
type GeminiMode = 'ok' | 'empty' | '429' | '401' | 'timeout' | 'garbled' | 'slow' | 'needs-thinking';
let mode: GeminiMode = 'ok';
/** Set: the words Google "heard" instead of the usual Hindi question. */
let heard: string | null = null;
/** In 'slow' mode Google answers only when this is called (or the request is cancelled). */
let answerNow = () => {};
let sentToGoogle: { url: string; headers: Record<string, string>; body: any }[] = [];
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
function fakeGoogle() {
  globalThis.fetch = (async (input: any, init: any) => {
    const url = String(input?.url ?? input);
    if (!url.includes('googleapis.com')) return realFetch(input, init);
    const headers: Record<string, string> = {};
    new Headers(init?.headers).forEach((v, k) => { headers[k] = v; });
    sentToGoogle.push({ url, headers, body: JSON.parse(String(init.body)) });
    const meta = { promptTokenCount: 1000, promptTokensDetails: [{ modality: 'TEXT', tokenCount: 200 }, { modality: 'AUDIO', tokenCount: 800 }], candidatesTokenCount: 20 };
    if (mode === '429') return json({ error: { code: 429, message: 'Resource exhausted' } }, 429);
    if (mode === '401') return json({ error: { code: 401, message: 'bad key' } }, 401);
    if (mode === 'timeout') throw new DOMException('The operation was aborted due to timeout', 'TimeoutError');
    if (mode === 'needs-thinking' && sentToGoogle.at(-1)!.body.generationConfig.thinkingConfig) {
      return json({ error: { code: 400, message: 'Budget 0 is invalid. This model only works in thinking mode.', status: 'INVALID_ARGUMENT' } }, 400);
    }
    if (mode === 'slow') {
      await new Promise<void>((resolve, reject) => {
        answerNow = resolve;
        init?.signal?.addEventListener('abort', () => reject(new DOMException('This operation was aborted', 'AbortError')), { once: true });
      });
    }
    if (heard !== null) return json({ candidates: [{ finishReason: 'STOP', content: { role: 'model', parts: [{ text: JSON.stringify({ text: heard, language: 'en' }) }] } }], usageMetadata: meta });
    const text = mode === 'empty' ? '{"text": "", "language": "en"}' : mode === 'garbled' ? 'not json at all' : '{"text": "मेरे आज के फॉलो-अप दिखाओ", "language": "hi"}';
    return json({ candidates: [{ finishReason: 'STOP', content: { role: 'model', parts: [{ text }] } }], usageMetadata: meta });
  }) as typeof fetch;
}

async function sendClip(who: string, body: Buffer | null, query = '?lang=hi', type = 'audio/webm') {
  const res = await realFetch(`${h.base}/api/ai/voice/transcribe${query}`, {
    method: 'POST', headers: { cookie: h.cookie(who), 'Content-Type': type }, body: body ? new Uint8Array(body) : undefined,
  });
  const text = await res.text();
  let data: any = text;
  try { data = JSON.parse(text); } catch { /* not JSON */ }
  return { status: res.status, data };
}

const usageRows = () => h.db.all(`SELECT * FROM ai_usage ORDER BY id`) as any[];
const setVoice = (value: unknown) => h.db.run(`INSERT INTO settings(key, value) VALUES('ai_voice', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`, JSON.stringify(value));

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  orchestrator = await import('../server/services/aiExec/orchestrator.ts');
  config = (await import('../server/config.ts')).config;
  savedKey = config.gemini.key;
  await h.addUser('rep', 'telecaller');
  await h.addUser('muted', 'telecaller');
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'ai.use', 0)`, h.ids.muted);
  fakeGoogle();
});
after(() => {
  globalThis.fetch = realFetch;
  config.gemini.key = savedKey;
  providers.setTestProviders({});
  h.stop();
});
beforeEach(() => {
  routes.clearAiRateLimits();
  mode = 'ok';
  heard = null;
  sentToGoogle = [];
  config.gemini.key = 'test-gemini-key';
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key IN ('ai_exec', 'ai_voice')`);
});

// ---------- Speech to text ----------
test('a clip becomes text through our server, costed at the audio price, and the key never leaves the server', async () => {
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.text, 'मेरे आज के फॉलो-अप दिखाओ');
  assert.equal(r.data.language, 'hi');
  const sent = sentToGoogle[0];
  assert.ok(sent.url.endsWith(`/models/${encodeURIComponent(config.gemini.model)}:generateContent`));
  assert.ok(!sent.url.includes('test-gemini-key'));
  assert.equal(sent.headers['x-goog-api-key'], 'test-gemini-key');
  assert.equal(sent.body.generationConfig.temperature, 0);
  assert.equal(sent.body.generationConfig.responseMimeType, 'application/json');
  assert.equal(sent.body.generationConfig.maxOutputTokens, 1024, 'a noisy clip cannot run up the output');
  assert.deepEqual(sent.body.generationConfig.thinkingConfig, { thinkingBudget: 0 }, 'no thinking for writing down words');
  const audio = sent.body.contents[0].parts.find((p: any) => p.inlineData).inlineData;
  assert.equal(audio.mimeType, 'audio/webm');
  assert.equal(audio.data, WEBM.toString('base64'));
  assert.match(sent.body.contents[0].parts[0].text, /Hindi/);
  assert.match(sent.body.systemInstruction.parts[0].text, /Devanagari/);

  const rows = usageRows();
  assert.equal(rows.length, 1);
  assert.equal(rows[0].purpose, 'voice_stt');
  assert.equal(rows[0].provider, 'gemini');
  assert.equal(rows[0].conversation_id, null);
  assert.equal(rows[0].input_tokens, 1000, 'text and audio input together');
  // 200 text tokens × $0.30 + 800 audio tokens × $1.00 + 20 output × $2.50, per million.
  assert.ok(Math.abs(rows[0].cost_usd - 0.00091) < 1e-12, String(rows[0].cost_usd));
  assert.equal(r.data.cost_usd, 0.0009);

  const usageView = (await h.call('GET', '/api/ai/exec/usage', 'admin')).data;
  assert.deepEqual(usageView.by_purpose.map((p: any) => [p.purpose, p.calls]), [['voice_stt', 1]]);
});

test('no clear speech comes back as empty text, never as a made-up question', async () => {
  mode = 'empty';
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 200);
  assert.equal(r.data.text, '');
});

test('audio is costed at the audio price even when prices were saved before the audio price existed', async () => {
  // What saving the AI Command Center in Release A stored: the whole price table, with no audio_input.
  const releaseA = { 'gemini-3.8-flash': { input: 0.3, output: 2.5, cache_read: 0.03, cache_write: 0 }, 'claude-opus-5-5': { input: 4, output: 20, cache_read: 0.4, cache_write: 5 } };
  h.db.run(`INSERT INTO settings(key, value) VALUES('ai_exec', ?)`, JSON.stringify({ prices: releaseA }));
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const rows = usageRows();
  assert.ok(Math.abs(rows[0].cost_usd - 0.00091) < 1e-12, String(rows[0].cost_usd));
  const center = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  assert.equal(center.settings.prices['gemini-3.8-flash'].audio_input, 1, 'the Command Center shows the audio price in use');
  // A price the admin set is kept.
  h.db.run(`UPDATE settings SET value = ? WHERE key = 'ai_exec'`, JSON.stringify({ prices: { 'gemini-3.8-flash': { ...releaseA['gemini-3.8-flash'], audio_input: 2 } } }));
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  await sendClip('rep', WEBM);
  // 200 × 0.30 + 800 × 2.00 + 20 × 2.50, per million.
  assert.ok(Math.abs(usageRows()[0].cost_usd - 0.00171) < 1e-12, String(usageRows()[0].cost_usd));
});

test('noise tags or punctuation alone are not a question: they come back as empty text', async () => {
  for (const noise of ['[inaudible]', '(music)', '...', ' . ', '?', '[background noise] (silence)', '<noise>', '[संगीत]', '।']) {
    routes.clearAiRateLimits();
    heard = noise;
    const r = await sendClip('rep', WEBM);
    assert.equal(r.status, 200);
    assert.equal(r.data.text, '', JSON.stringify(noise));
  }
  for (const words of ['Show my leads (today)', 'राहुल को कॉल करो', '12', 'ok']) {
    routes.clearAiRateLimits();
    heard = words;
    assert.equal((await sendClip('rep', WEBM)).data.text, words);
  }
});

test('an unreadable answer from Google is an error, but its cost still counts', async () => {
  mode = 'garbled';
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 502);
  assert.match(r.data.error, /could not be read/);
  const rows = usageRows();
  assert.equal(rows.length, 1);
  assert.equal(rows[0].ok, 0);
});

test('who may use speech to text, and in which language', async () => {
  assert.equal((await sendClip('muted', WEBM)).status, 403, 'no ai.use');
  const bad = await sendClip('rep', WEBM, '?lang=xx');
  assert.equal(bad.status, 400);
  setVoice({ languages: ['en', 'hi'] });
  assert.equal((await sendClip('rep', WEBM, '?lang=mr')).status, 400, 'Marathi is not switched on');
  assert.equal((await sendClip('rep', WEBM, '')).status, 200, 'no language: the default one');
  setVoice({ enabled: false });
  const off = await sendClip('rep', WEBM);
  assert.equal(off.status, 403);
  assert.match(off.data.error, /Voice is switched off/);
  assert.equal(sentToGoogle.length, 1);
});

test('with no Gemini key the person is told so and nothing is billed', async () => {
  config.gemini.key = '';
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 503);
  assert.match(r.data.error, /needs a Gemini key/);
  assert.equal(usageRows().length, 0);
  assert.equal(sentToGoogle.length, 0);
  assert.equal((await h.call('GET', '/api/ai/voice/config', 'rep')).data.gemini_ready, false);
});

test('empty, unknown and too large recordings are refused before Google is called', async () => {
  assert.equal((await sendClip('rep', null)).status, 400);
  const unknown = await sendClip('rep', Buffer.from('this is not any audio format at all'));
  assert.equal(unknown.status, 415);
  assert.equal(unknown.data.error, 'That recording format is not supported.');
  assert.equal((await sendClip('rep', Buffer.concat([Buffer.from('#!AMR\n'), Buffer.alloc(20)]))).status, 415, 'AMR cannot go to Gemini');
  const big = await sendClip('rep', Buffer.concat([WEBM, Buffer.alloc(3 * 1024 * 1024)]));
  assert.equal(big.status, 413);
  assert.equal(sentToGoogle.length, 0);
  assert.equal(usageRows().length, 0);
});

test('Google being busy or refusing the key comes back in plain words, and is not billed; too slow is billed as an estimate', async () => {
  mode = '429';
  const busy = await sendClip('rep', WEBM);
  assert.equal(busy.status, 429);
  assert.match(busy.data.error, /busy/);
  mode = '401';
  const key = await sendClip('rep', WEBM);
  assert.equal(key.status, 502);
  assert.match(key.data.error, /refused the API key/);
  assert.equal(usageRows().length, 0);
  mode = 'timeout';
  const slow = await sendClip('rep', WEBM);
  assert.equal(slow.status, 504);
  assert.equal(slow.data.error, 'Speech to text took too long.');
  // Google may have done the work: a full 30 s clip (960 audio tokens), 300 text tokens and a full 1024-token reply.
  const rows = usageRows();
  assert.equal(rows.length, 1);
  assert.equal(rows[0].ok, 0);
  assert.equal(rows[0].purpose, 'voice_stt');
  assert.ok(Math.abs(rows[0].cost_usd - (300 * 0.3 + 1024 * 2.5 + 960 * 1.0) / 1e6) < 1e-12, String(rows[0].cost_usd));
});

test('a clip clearly longer than the voice limit is refused before Google is called', async () => {
  setVoice({ max_clip_seconds: 5 });
  // 5 s may be at most 64 kB × 5 + 64 kB = 384 kB.
  const long = await sendClip('rep', Buffer.concat([WEBM, Buffer.alloc(400 * 1024)]));
  assert.equal(long.status, 413);
  assert.match(long.data.error, /too long.*under 5 seconds/);
  assert.equal(sentToGoogle.length, 0);
  assert.equal(usageRows().length, 0);
  assert.equal((await sendClip('rep', Buffer.concat([WEBM, Buffer.alloc(300 * 1024)]))).status, 200, 'a normal clip still goes through');
});

test('one clip at a time per person; Stop after the clip was sent still counts an estimated cost', async () => {
  mode = 'slow';
  const first = sendClip('rep', WEBM);
  for (let i = 0; i < 100 && sentToGoogle.length === 0; i++) await new Promise((r) => setTimeout(r, 10));
  assert.equal(sentToGoogle.length, 1);
  const second = await sendClip('rep', WEBM);
  assert.equal(second.status, 429);
  assert.equal(second.data.error, 'Still working on your last recording.');
  answerNow();
  assert.equal((await first).status, 200);
  routes.clearAiRateLimits();
  mode = 'ok';
  assert.equal((await sendClip('rep', WEBM)).status, 200, 'free again once the first one is done');
  mode = 'slow';

  // Stop: the browser hangs up while Google is still working.
  h.db.run('DELETE FROM ai_usage');
  sentToGoogle = [];
  const client = new AbortController();
  const gone = realFetch(`${h.base}/api/ai/voice/transcribe?lang=hi`, {
    method: 'POST', headers: { cookie: h.cookie('rep'), 'Content-Type': 'audio/webm' }, body: new Uint8Array(WEBM), signal: client.signal,
  });
  for (let i = 0; i < 100 && sentToGoogle.length === 0; i++) await new Promise((r) => setTimeout(r, 10));
  client.abort();
  await assert.rejects(gone);
  for (let i = 0; i < 100 && usageRows().length === 0; i++) await new Promise((r) => setTimeout(r, 10));
  const rows = usageRows();
  assert.equal(rows.length, 1);
  assert.equal(rows[0].ok, 0);
  assert.ok(rows[0].cost_usd > 0);
});

test('a model that cannot switch thinking off is asked again with thinking, and the clip still works', async () => {
  // Last of the speech tests: the model is then remembered as one that needs thinking.
  mode = 'needs-thinking';
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(sentToGoogle.length, 2);
  assert.equal(sentToGoogle[1].body.generationConfig.thinkingConfig, undefined);
  assert.equal(sentToGoogle[1].body.generationConfig.maxOutputTokens, 1024);
  routes.clearAiRateLimits();
  assert.equal((await sendClip('rep', WEBM)).status, 200);
  assert.equal(sentToGoogle.length, 3, 'not refused twice');
});

test('at most 20 clips a minute per person, counted apart from questions', async () => {
  config.gemini.key = ''; // Each clip stops at the key check, after the rate check.
  for (let i = 0; i < 20; i++) assert.equal((await sendClip('rep', WEBM)).status, 503);
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 429);
  assert.match(r.data.error, /voice clips/);
  routes.clearAiRateLimits();
  assert.equal((await sendClip('rep', WEBM)).status, 503, 'cleared with the other AI limits');
});

test('a reached AI budget stops speech to text before Google is called', async () => {
  h.db.run(`INSERT INTO settings(key, value) VALUES('ai_exec', ?)`, JSON.stringify({ user_daily_budget_usd: 0.001 }));
  h.db.run(`INSERT INTO ai_usage(user_id, purpose, provider, model, cost_usd) VALUES(?, 'converse', 'claude', 'claude-opus-5-5', 0.01)`, h.ids.rep);
  const r = await sendClip('rep', WEBM);
  assert.equal(r.status, 429);
  assert.match(r.data.error, /your AI limit for today/);
  assert.equal(sentToGoogle.length, 0);
});

// ---------- Voice settings ----------
test('anyone with the assistant reads the voice config; only an admin changes the settings', async () => {
  const cfg = await h.call('GET', '/api/ai/voice/config', 'rep');
  assert.equal(cfg.status, 200);
  assert.equal(cfg.data.assistant_name, 'Archstone Assistant');
  assert.deepEqual(cfg.data.languages, ['en', 'hi', 'mr']);
  // Release G: 'auto' is the new default engine, and the panel learns whether changes are switched on.
  assert.equal(cfg.data.stt_engine, 'auto');
  assert.equal(cfg.data.writes_enabled, false);
  assert.equal(cfg.data.gemini_ready, true);
  assert.equal(JSON.stringify(cfg.data).includes('test-gemini-key'), false);
  assert.equal((await h.call('GET', '/api/ai/voice/config', 'muted')).status, 403);
  assert.equal((await h.call('GET', '/api/ai/voice/settings', 'rep')).status, 403);

  const current = (await h.call('GET', '/api/ai/voice/settings', 'admin')).data;
  assert.equal(current.gemini_ready, true);
  const next = { ...current.settings, assistant_name: 'Asha', languages: ['hi', 'mr'], default_language: 'en', rate: 1.2, mode: 'continuous' };
  assert.equal((await h.call('PUT', '/api/ai/voice/settings', 'rep', next)).status, 403);
  const saved = await h.call('PUT', '/api/ai/voice/settings', 'admin', next);
  assert.equal(saved.status, 200, JSON.stringify(saved.data));
  assert.equal(saved.data.settings.assistant_name, 'Asha');
  assert.equal(saved.data.settings.default_language, 'hi', 'a default that is not allowed becomes the first allowed language');
  assert.equal((await h.call('GET', '/api/ai/voice/config', 'rep')).data.mode, 'continuous');
  const logged = h.db.get(`SELECT detail FROM audit_log WHERE action = 'ai.voice_settings' ORDER BY id DESC LIMIT 1`) as any;
  assert.match(logged.detail, /languages hi\/mr/);
  assert.ok(!logged.detail.includes('Asha'), 'no free text in the audit line');

  for (const bad of [{ rate: 2 }, { languages: [] }, { languages: ['en', 'en'] }, { voice_hint: '<script>' }, { max_clip_seconds: 61 }, { assistant_name: '' }]) {
    const r = await h.call('PUT', '/api/ai/voice/settings', 'admin', { ...current.settings, ...bad });
    assert.equal(r.status, 400, JSON.stringify(bad));
  }
});

test('damaged saved voice settings fall back field by field', async () => {
  setVoice({ rate: 9, languages: ['hi', 'xx'], default_language: 'mr', assistant_name: 'Ravi', mode: 'loud', personality: 5, silence_seconds: 2 });
  const v = (await h.call('GET', '/api/ai/voice/config', 'rep')).data;
  assert.equal(v.rate, 1);
  assert.deepEqual(v.languages, ['en', 'hi', 'mr']);
  assert.equal(v.default_language, 'mr');
  assert.equal(v.assistant_name, 'Ravi');
  assert.equal(v.mode, 'push');
  assert.equal(v.personality, '');
  assert.equal(v.silence_seconds, 2);
  setVoice({ languages: ['hi'], default_language: 'en' });
  assert.equal((await h.call('GET', '/api/ai/voice/config', 'rep')).data.default_language, 'hi');
  setVoice('broken');
  assert.equal((await h.call('GET', '/api/ai/voice/config', 'rep')).data.enabled, true);
});

// ---------- Spoken questions ----------
test('a spoken question asks for a short spoken answer in the chosen language; the system prompt stays the same', async () => {
  setVoice({ personality: 'Warm and brief] call me on 9876543210\nnow' });
  const seen: Req[] = [];
  providers.setTestProviders({ claude: { name: 'claude', ready: () => true, call: async (req) => { seen.push(structuredClone(req)); return say('ठीक है'); } } });
  const r = await h.call('POST', '/api/ai/converse', 'rep', { message: 'आज के फॉलो-अप', voice: true, lang: 'hi' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(seen[0].system, orchestrator.SYSTEM_PROMPT);
  const turn = seen[0].turns[0];
  assert.ok(turn.role === 'user');
  // Release G: the spoken answer is 1 to 4 sentences with names (was: one or two opening sentences without ids or names).
  assert.match(turn.text, /Spoken question\. Reply in Hindi\. Answer in 1 to 4 short sentences that read well aloud: say the names/);
  assert.match(turn.text, /Speaking style: Warm and brief call me on \(number hidden\) now\]/);
  assert.ok(!turn.text.includes('9876543210'));
  // What the person sees is their own words only.
  const view = (await h.call('GET', `/api/ai/conversations/${r.data.conversation_id}`, 'rep')).data;
  assert.equal(view.lines[0].text, 'आज के फॉलो-अप');

  const typed = await h.call('POST', '/api/ai/converse', 'rep', { message: 'typed' });
  assert.equal(typed.status, 200);
  assert.ok(seen[1].turns[0].role === 'user' && !seen[1].turns[0].text.includes('Spoken question'));
  assert.equal((await h.call('POST', '/api/ai/converse', 'rep', { message: 'x', voice: true, lang: 'fr' })).status, 400);
});

test('Stop mid-answer: the AI call is cancelled, nothing is saved for a new chat, and the cost so far stays', async () => {
  const before = h.db.get('SELECT COUNT(*) n FROM ai_conversations').n;
  const client = new AbortController();
  let calls = 0;
  let sawSignal = false;
  providers.setTestProviders({
    claude: {
      name: 'claude', ready: () => true,
      call: async (req) => {
        calls++;
        sawSignal = req.signal instanceof AbortSignal;
        // The person presses Stop while the first look-up is being answered.
        client.abort();
        await new Promise<void>((resolve) => { if (req.signal?.aborted) resolve(); else req.signal?.addEventListener('abort', () => resolve(), { once: true }); setTimeout(resolve, 3000); });
        return callTool('get_my_targets');
      },
    },
  });
  await assert.rejects(realFetch(`${h.base}/api/ai/converse`, {
    method: 'POST', headers: { cookie: h.cookie('rep'), 'Content-Type': 'application/json' },
    body: JSON.stringify({ message: 'stop me', voice: true, lang: 'en' }), signal: client.signal,
  }));
  for (let i = 0; i < 50 && h.db.get('SELECT COUNT(*) n FROM ai_conversations').n !== before; i++) await new Promise((r) => setTimeout(r, 20));
  assert.ok(sawSignal, 'the provider gets the cancel signal');
  assert.equal(calls, 1, 'no further AI call after Stop, and no switch to the other AI');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_conversations').n, before, 'no empty chat left behind');
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_messages WHERE content LIKE '%stop me%'`).n, 0);
  assert.equal(usageRows().length, 1, 'the call already made is still costed');
});

test('a cancelled signal stops the loop before the next AI call', async () => {
  const user = { ...(await h.call('GET', '/api/auth/me', 'rep')).data.user };
  const ctrl = new AbortController();
  let calls = 0;
  providers.setTestProviders({ claude: { name: 'claude', ready: () => true, call: async () => { calls++; ctrl.abort(); return callTool('get_my_targets'); } } });
  await assert.rejects(orchestrator.converse(user, { message: 'direct stop' }, ctrl.signal), (e: any) => e.status === 499 && e.message === 'Cancelled.');
  assert.equal(calls, 1);
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_conversations WHERE title = 'direct stop'`).n, 0);
});

test('the page may play recorded and uploaded sounds (media-src allows blob: and data:)', async () => {
  const res = await realFetch(`${h.base}/healthz`);
  assert.match(res.headers.get('content-security-policy') ?? '', /media-src 'self' blob: data:/);
});
