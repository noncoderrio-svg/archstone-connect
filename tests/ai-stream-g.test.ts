// AI executive, Release G: the streaming answer, end to end. The web's own stream client (web/src/lib/aiStream.ts) and
// event parser (web/src/lib/assistantLogic.ts) run here under node against the real server, with fetch pointed at it.
// Also: limits before the stream stay plain JSON, someone else's chat is refused inside the stream, the deadline shows
// its own step, and the client falls back to the normal route when there is no stream.
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-stream-g');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let orchestrator: typeof import('../server/services/aiExec/orchestrator.ts');
let concurrency: typeof import('../server/services/aiExec/concurrency.ts');
let client: typeof import('../web/src/lib/aiStream.ts');
let logic: typeof import('../web/src/lib/assistantLogic.ts');
let ApiError: typeof import('../web/src/lib/api.ts').ApiError;
const realFetch = globalThis.fetch;

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 500, cacheWrite: 0 };
const say = (text: string): Reply => ({ provider: 'claude', model: 'claude-sonnet-5-5', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
const callTool = (name: string, args: Record<string, unknown> = {}, id = `t${Math.random().toString(36).slice(2, 8)}`): Reply => ({
  provider: 'claude', model: 'claude-sonnet-5-5', text: '', calls: [{ id, name, args }], raw: [{ type: 'tool_use', id, name, input: args }], stop: 'tool', usage,
});
const sleep = (ms: number, signal?: AbortSignal) => new Promise<void>((resolve) => {
  const t = setTimeout(resolve, ms);
  signal?.addEventListener('abort', () => { clearTimeout(t); resolve(); }, { once: true });
});
function scripted(step: (req: Req, n: number) => Reply | Promise<Reply>) {
  const seen: Req[] = [];
  let n = 0;
  providers.setTestProviders({ claude: { name: 'claude' as const, ready: () => true, call: async (req: Req) => { seen.push(structuredClone(req)); return step(req, n++); } } });
  return seen;
}

/** Points the browser's relative `/api/...` requests at the test server, signed in as `who`. Returns the paths asked. */
function browserAs(who: string, override?: (path: string) => Response | null) {
  const asked: string[] = [];
  globalThis.fetch = (async (input: any, init: any = {}) => {
    const path = String(input?.url ?? input);
    if (!path.startsWith('/')) return realFetch(input, init);
    asked.push(path);
    const fake = override?.(path);
    if (fake) return fake;
    return realFetch(h.base + path, { ...init, headers: { ...(init.headers ?? {}), cookie: h.cookie(who) || who } });
  }) as typeof fetch;
  return asked;
}

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  orchestrator = await import('../server/services/aiExec/orchestrator.ts');
  concurrency = await import('../server/services/aiExec/concurrency.ts');
  client = await import('../web/src/lib/aiStream.ts');
  logic = await import('../web/src/lib/assistantLogic.ts');
  ApiError = (await import('../web/src/lib/api.ts')).ApiError;
  await h.addUser('rep', 'telecaller');
  await h.addUser('other', 'telecaller');
});
after(() => { globalThis.fetch = realFetch; providers.setTestProviders({}); orchestrator.setQuestionDeadlineForTests(null); h.stop(); });
beforeEach(() => {
  globalThis.fetch = realFetch;
  routes.clearAiRateLimits();
  orchestrator.setQuestionDeadlineForTests(null);
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key IN ('ai_exec', 'ai_voice')`);
});

describe('the event parser', () => {
  test('whole events only; an unfinished one waits for the next chunk; pings and comments are skipped', () => {
    let r = logic.parseSse(': ping\n\nevent: step\ndata: {"label":"Checking follow-ups"}\n\nevent: do');
    assert.deepEqual(r.events, [{ event: 'step', data: '{"label":"Checking follow-ups"}' }]);
    assert.equal(r.rest, 'event: do');
    r = logic.parseSse(`${r.rest}ne\ndata: {"text":"ok"}\n\n`);
    assert.deepEqual(r.events, [{ event: 'done', data: '{"text":"ok"}' }]);
    assert.equal(r.rest, '');
  });

  test('Windows line ends, several data lines, a missing space after the colon', () => {
    const r = logic.parseSse('event:step\r\ndata: a\r\ndata:b\r\n\r\n');
    assert.deepEqual(r.events, [{ event: 'step', data: 'a\nb' }]);
  });

  test('fed one character at a time it gives the same events', () => {
    const wire = ': ping\n\nevent: step\ndata: {"label":"Reading the report"}\n\nevent: done\ndata: {"conversation_id":1,"text":"हो, 2 leads"}\n\n';
    const got: { event: string; data: string }[] = [];
    let buffer = '';
    for (const ch of wire) {
      const r = logic.parseSse(buffer + ch);
      got.push(...r.events);
      buffer = r.rest;
    }
    assert.deepEqual(got.map((e) => e.event), ['step', 'done']);
    assert.equal(JSON.parse(got[1].data).text, 'हो, 2 leads');
  });
});

describe('the web stream client against the real server', () => {
  test('steps arrive in order and the answer is the same JSON the normal route gives', async () => {
    scripted((_req, n) => (n === 0 ? callTool('get_followups') : n === 1 ? callTool('get_my_targets') : say('All good.')));
    const asked = browserAs('rep');
    const steps: string[] = [];
    const out = await client.converseStream<any>({ message: 'follow-ups and targets' }, new AbortController().signal, (s) => steps.push(s));
    assert.deepEqual(steps, ['Checking follow-ups', 'Checking your targets']);
    assert.equal(out.text, 'All good.');
    assert.deepEqual(out.tools.map((t: any) => t.name), ['get_followups', 'get_my_targets']);
    assert.equal(out.model_label, 'Claude Sonnet');
    assert.equal(typeof out.ms, 'number');
    assert.deepEqual(asked, ['/api/ai/converse/stream'], 'one request, no fallback');
  });

  test('a limit hit inside the stream becomes an ApiError with its status and plain words', async () => {
    h.db.setSetting('ai_exec', { user_daily_budget_usd: 0.000001 });
    h.db.run(`INSERT INTO ai_usage(user_id, purpose, provider, model, input_tokens, output_tokens, cost_usd, ok) VALUES(?, 'converse', 'claude', 'x', 1, 1, 1, 1)`, h.ids.rep);
    scripted(() => say('never'));
    browserAs('rep');
    await assert.rejects(client.converseStream({ message: 'over budget' }, new AbortController().signal, () => undefined), (e: any) => {
      assert.ok(e instanceof ApiError);
      assert.equal(e.status, 429);
      assert.match(e.message, /limit/);
      return true;
    });
  });

  test('the rate limit and a missing permission are plain JSON before any stream, and reach the client as ApiError', async () => {
    scripted(() => say('ok'));
    browserAs('rep');
    let last: any = null;
    for (let i = 0; i < 20; i++) {
      try { await client.converseStream({ message: `q ${i}` }, new AbortController().signal, () => undefined); } catch (e) { last = e; break; }
    }
    assert.ok(last instanceof ApiError, 'the per-minute limit was reached');
    assert.equal(last.status, 429);
    const raw = await realFetch(`${h.base}/api/ai/converse/stream`, { method: 'POST', headers: { cookie: h.cookie('rep'), 'Content-Type': 'application/json' }, body: '{"message":"one more"}' });
    assert.equal(raw.status, 429);
    assert.match(raw.headers.get('content-type') ?? '', /json/);

    routes.clearAiRateLimits();
    h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'ai.use', 0)`, h.ids.other);
    browserAs('other');
    await assert.rejects(client.converseStream({ message: 'hi' }, new AbortController().signal, () => undefined), (e: any) => e instanceof ApiError && e.status === 403);
    h.db.run(`DELETE FROM user_permissions WHERE user_id = ?`, h.ids.other);
  });

  test('someone else\'s chat cannot be continued through the stream, and nothing of it is sent', async () => {
    scripted(() => say('Secret answer for rep.'));
    browserAs('rep');
    const mine = await client.converseStream<any>({ message: 'start' }, new AbortController().signal, () => undefined);
    const before = h.db.get('SELECT COUNT(*) n FROM ai_messages WHERE conversation_id = ?', mine.conversation_id).n;
    browserAs('other');
    await assert.rejects(client.converseStream({ message: 'continue', conversation_id: mine.conversation_id }, new AbortController().signal, () => undefined), (e: any) => {
      assert.ok(e instanceof ApiError);
      assert.ok(e.status === 403 || e.status === 404, String(e.status));
      assert.doesNotMatch(e.message, /Secret/);
      return true;
    });
    assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_messages WHERE conversation_id = ?', mine.conversation_id).n, before);
  });

  test('at the deadline the panel is told "Putting the answer together" and still gets an answer', async () => {
    orchestrator.setQuestionDeadlineForTests({ question: 200, final: 3000 });
    scripted(async (req, n) => {
      if (req.toolChoice === 'none') return say('From what I found: 2 follow-ups.');
      if (n === 0) return callTool('get_followups');
      await sleep(5000, req.signal);
      return say('late');
    });
    browserAs('rep');
    const steps: string[] = [];
    const out = await client.converseStream<any>({ message: 'slow' }, new AbortController().signal, (s) => steps.push(s));
    assert.deepEqual(steps, ['Checking follow-ups', 'Putting the answer together']);
    assert.equal(out.text, 'From what I found: 2 follow-ups.');
  });

  test('Stop: the client says Cancelled and the server frees the slot', async () => {
    let started!: () => void;
    const running = new Promise<void>((r) => { started = r; });
    scripted(async (req) => { started(); await sleep(5000, req.signal); return say('late'); });
    browserAs('rep');
    const ctrl = new AbortController();
    const pending = client.converseStream({ message: 'stop me' }, ctrl.signal, () => undefined).then(() => null, (e) => e);
    await running;
    ctrl.abort();
    const e = await pending;
    assert.ok(e instanceof ApiError);
    assert.equal(e.status, 0);
    for (let i = 0; i < 100 && concurrency.activeCounts().total !== 0; i++) await sleep(20);
    assert.equal(concurrency.activeCounts().total, 0);
  });

  test('no stream on this server (404 page): the client asks the normal route once instead', async () => {
    scripted(() => say('Answered the normal way.'));
    const asked = browserAs('rep', (path) => (path === '/api/ai/converse/stream' ? new Response('<html>Not found</html>', { status: 404, headers: { 'content-type': 'text/html' } }) : null));
    const out = await client.converseStream<any>({ message: 'hello' }, new AbortController().signal, () => undefined);
    assert.equal(out.text, 'Answered the normal way.');
    assert.deepEqual(asked, ['/api/ai/converse/stream', '/api/ai/converse']);
  });

  test('a refused question is never asked twice: an error event does not fall back to the normal route', async () => {
    h.db.setSetting('ai_exec', { user_daily_budget_usd: 0.000001 });
    h.db.run(`INSERT INTO ai_usage(user_id, purpose, provider, model, input_tokens, output_tokens, cost_usd, ok) VALUES(?, 'converse', 'claude', 'x', 1, 1, 1, 1)`, h.ids.rep);
    scripted(() => say('never'));
    const asked = browserAs('rep');
    await assert.rejects(client.converseStream({ message: 'x' }, new AbortController().signal, () => undefined));
    assert.deepEqual(asked, ['/api/ai/converse/stream']);
  });
});

describe('small words for the panel', () => {
  test('model label: the family, never the full id', () => {
    assert.equal(logic.modelLabel('claude', 'claude-sonnet-5-5'), 'Claude Sonnet');
    assert.equal(logic.modelLabel('claude', 'claude-opus-5-5'), 'Claude Opus');
    assert.equal(logic.modelLabel('gemini', 'gemini-3-flash'), 'Gemini');
    assert.equal(logic.modelLabel('crm', ''), '');
  });

  test('the reading voice follows the answer\'s script, not the chip', () => {
    assert.equal(logic.answerLang('You have 3 follow-ups today.', 'mr'), 'en');
    assert.equal(logic.answerLang('तुमचे आज 3 फॉलो-अप आहेत.', 'en'), 'mr');
    assert.equal(logic.answerLang('आपके आज 3 फॉलो-अप हैं।', 'mr'), 'hi');
    assert.equal(logic.answerLang('Rahul Sharma (#12) और Priya', null), 'en', 'mostly English letters');
  });

  test('every role has suggested questions, and none of them is a change', () => {
    for (const role of ['admin', 'site_head', 'closing_manager', 'sourcing_manager', 'telecaller', 'payment_followup', 'something_new']) {
      const list = logic.SUGGEST[logic.roleGroup(role)];
      assert.ok(list.length >= 3, role);
      for (const q of list) assert.doesNotMatch(q, /\b(delete|assign|mark|change|move)\b/i, q);
    }
  });
});
