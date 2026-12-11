// AI executive, Release A: the tool loop with a scripted stand-in for Claude and Gemini, so no real AI is called.
// Covers permissions per role, tool switches, phone numbers never reaching the AI, server-side history, fallback,
// budgets, the tool limit, honest failures and the admin Command Center.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-exec');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let seed = 9400000000;

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 500, cacheWrite: 0 };
const say = (text: string, provider: 'claude' | 'gemini' = 'claude'): Reply => ({ provider, model: provider === 'claude' ? 'claude-opus-5-5' : 'gemini-3.8-flash', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
const callTool = (name: string, args: Record<string, unknown> = {}, id = `t${Math.random().toString(36).slice(2, 8)}`): Reply => ({
  provider: 'claude', model: 'claude-opus-5-5', text: '', calls: [{ id, name, args }], raw: [{ type: 'tool_use', id, name, input: args }], stop: 'tool', usage,
});

/** A scripted AI: each step returns the next reply; every request it receives is kept for checks. */
function scripted(name: 'claude' | 'gemini', steps: ((req: Req) => Reply)[]) {
  const seen: Req[] = [];
  let i = 0;
  return {
    seen,
    provider: {
      name, ready: () => true,
      call: async (req: Req) => { seen.push(structuredClone(req)); const step = steps[Math.min(i++, steps.length - 1)]; return step(req); },
    },
  };
}
const lastToolResult = (req: Req) => {
  const t = [...req.turns].reverse().find((x) => x.role === 'tool');
  return t && t.role === 'tool' ? t.results : [];
};

function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `AI test ${seed}`, phone: `+91${seed++}`, source: 'Website', ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const ask = (who: string, body: Record<string, unknown>) => h.call('POST', '/api/ai/converse', who, body);

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('rep2', 'telecaller');
  await h.addUser('payer', 'payment_followup');
});
after(() => { providers.setTestProviders({}); h.stop(); });
beforeEach(() => {
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
});

test('with no AI connected the assistant says so and creates nothing', async () => {
  providers.setTestProviders({});
  const r = await ask('rep', { message: 'Show my leads' });
  assert.equal(r.status, 503);
  assert.match(r.data.error, /No AI is connected/);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_conversations').n, 0);
});

test('a telecaller only gets their own leads back, and no phone numbers ever reach the AI', async () => {
  const mine = addLead({ owner_id: h.ids.rep, name: 'Mine Sharma', temperature: 'Hot' });
  const theirs = addLead({ owner_id: h.ids.rep2, name: 'Theirs Patil', temperature: 'Hot' });
  const ai = scripted('claude', [() => callTool('search_leads', { temperature: 'Hot', kind: 'all' }), (req) => say(`Found: ${lastToolResult(req)[0].content}`)]);
  providers.setTestProviders({ claude: ai.provider });

  const r = await ask('rep', { message: 'Which of my leads are hot?' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const result = lastToolResult(ai.seen[1])[0];
  assert.equal(result.isError, false);
  const data = JSON.parse(result.content);
  assert.deepEqual(data.leads.map((l: any) => l.id), [mine], 'only the leads this person can see');
  assert.ok(!result.content.includes('+91'), 'no phone number in what the AI receives');
  assert.ok(!data.leads.some((l: any) => l.id === theirs));
  assert.deepEqual(r.data.tools, [{ name: 'search_leads', label: 'Search leads', ok: true }]);
  // Tools the role may not use are not even offered.
  assert.ok(!ai.seen[0].tools.some((t) => t.name === 'report_summary'), 'a telecaller has no reports.view');
  assert.ok(ai.seen[0].tools.some((t) => t.name === 'search_leads'));
});

test("another person's lead looks missing, and a forced call to a tool the role lacks is refused and logged", async () => {
  const theirs = addLead({ owner_id: h.ids.rep2, name: 'Hidden Lead' });
  const ai = scripted('claude', [() => callTool('get_lead_details', { lead_id: theirs }), () => callTool('report_summary', { days: 7 }), () => say('Done')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: `Tell me about lead ${theirs}` });
  assert.equal(r.status, 200);
  const first = lastToolResult(ai.seen[1])[0];
  assert.equal(first.isError, true);
  assert.match(first.content, /Lead not found/);
  assert.ok(!first.content.includes('Hidden Lead'));
  const second = lastToolResult(ai.seen[2])[0];
  assert.equal(second.isError, true);
  assert.match(second.content, /permission/);
  const logged = h.db.all('SELECT tool, status FROM ai_tool_calls WHERE user_id = ? ORDER BY id DESC LIMIT 2', h.ids.rep) as any[];
  assert.deepEqual(logged.map((x) => [x.tool, x.status]), [['report_summary', 'denied'], ['get_lead_details', 'error']]);
});

test('an admin can switch a tool off or limit it to roles; the AI cannot be given new tools', async () => {
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  assert.ok(state.tools.length >= 10);
  assert.equal(JSON.stringify(state).includes('sk-'), false);
  const settings = { ...state.settings, tools: { search_leads: { enabled: false, roles: [] }, get_hot_leads: { enabled: true, roles: ['admin'] }, run_sql: { enabled: true, roles: [] } } };
  const saved = await h.call('PUT', '/api/ai/exec/settings', 'admin', settings);
  assert.equal(saved.status, 200, JSON.stringify(saved.data));
  assert.equal(saved.data.settings.tools.run_sql, undefined, 'unknown tools are dropped');
  assert.equal((await h.call('PUT', '/api/ai/exec/settings', 'rep', settings)).status, 403);
  assert.equal((await h.call('GET', '/api/ai/exec/settings', 'rep')).status, 403);

  const ai = scripted('claude', [() => callTool('search_leads', {}), () => callTool('get_hot_leads', {}), () => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  assert.equal((await ask('rep', { message: 'hot leads?' })).status, 200);
  assert.ok(!ai.seen[0].tools.some((t) => t.name === 'search_leads' || t.name === 'get_hot_leads'));
  assert.match(lastToolResult(ai.seen[1])[0].content, /switched off/);
  assert.match(lastToolResult(ai.seen[2])[0].content, /role may not/);
  const bad = await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, max_tool_calls: 500 });
  assert.equal(bad.status, 400);
});

test('history is kept on the server; nobody else can read or continue a conversation', async () => {
  const ai = scripted('claude', [() => say('First answer'), () => say('Second answer')]);
  providers.setTestProviders({ claude: ai.provider });
  const one = await ask('rep', { message: 'Remember the number 42' });
  assert.equal(one.status, 200);
  const cid = one.data.conversation_id;
  const two = await ask('rep', { message: 'What number?', conversation_id: cid });
  assert.equal(two.status, 200);
  const sent = ai.seen[1].turns;
  assert.equal(sent.length, 3, 'question, answer, new question');
  assert.ok(sent[0].role === 'user' && sent[0].text.includes('Remember the number 42'));
  assert.equal((await ask('rep2', { message: 'hi', conversation_id: cid })).status, 404);
  assert.equal((await h.call('GET', `/api/ai/conversations/${cid}`, 'rep2')).status, 404);
  const view = (await h.call('GET', `/api/ai/conversations/${cid}`, 'rep')).data;
  assert.deepEqual(view.lines.map((l: any) => [l.role, l.text]), [['user', 'Remember the number 42'], ['assistant', 'First answer'], ['user', 'What number?'], ['assistant', 'Second answer']]);
  const list = (await h.call('GET', '/api/ai/conversations', 'rep')).data.conversations;
  assert.ok(list.some((c: any) => c.id === cid));
  assert.ok(!(await h.call('GET', '/api/ai/conversations', 'rep2')).data.conversations.some((c: any) => c.id === cid));
});

test('when Claude is down Gemini answers; when no backup is allowed the failure is reported, not hidden', async () => {
  const down = { name: 'claude' as const, ready: () => true, call: async () => { throw new providers.ProviderError('Claude is busy (rate limit). Try again in a minute.', true, 429); } };
  const gemini = scripted('gemini', [() => say('Answer from Gemini', 'gemini')]);
  providers.setTestProviders({ claude: down, gemini: gemini.provider });
  const r = await ask('rep', { message: 'hello' });
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'gemini');
  assert.equal(r.data.text, 'Answer from Gemini');

  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, provider: 'claude', fallback: false });
  const before = h.db.get('SELECT COUNT(*) n FROM ai_conversations').n;
  const failed = await ask('rep', { message: 'hello again' });
  assert.equal(failed.status, 429);
  assert.match(failed.data.error, /Claude is busy/);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_conversations').n, before, 'a failed first question leaves no empty chat');
});

test('every AI call is costed, and a reached budget stops further questions', async () => {
  const ai = scripted('claude', [() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'hi' });
  assert.equal(r.status, 200);
  const row = h.db.get('SELECT * FROM ai_usage ORDER BY id DESC LIMIT 1') as any;
  assert.equal(row.model, 'claude-opus-5-5');
  assert.equal(row.input_tokens, 1000);
  // 1000 × $4 + 200 × $20 + 500 × $0.40 per million.
  assert.ok(Math.abs(row.cost_usd - 0.0082) < 1e-9, String(row.cost_usd));
  assert.equal(row.conversation_id, r.data.conversation_id);

  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, user_daily_budget_usd: 0.005 });
  const stopped = await ask('rep', { message: 'again' });
  assert.equal(stopped.status, 429);
  assert.match(stopped.data.error, /your AI limit for today/);
  assert.equal((await ask('rep2', { message: 'me?' })).status, 200, 'the limit is per person');
  const usageView = (await h.call('GET', '/api/ai/exec/usage', 'admin')).data;
  assert.ok(usageView.totals.calls >= 2);
});

test('the AI cannot loop forever: after the tool limit it must answer, and the stored history stays valid', async () => {
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, max_tool_calls: 2 });
  const ai = scripted('claude', [() => callTool('get_my_targets')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'loop' });
  assert.equal(r.status, 200);
  assert.equal(r.data.tools.length, 2);
  assert.match(r.data.text, /more look-ups than allowed/);
  // The next question sends a history where every tool call has its result.
  const next = scripted('claude', [() => say('fine')]);
  providers.setTestProviders({ claude: next.provider });
  assert.equal((await ask('rep', { message: 'next', conversation_id: r.data.conversation_id })).status, 200);
  const turns = next.seen[0].turns;
  turns.forEach((t, i) => {
    if (t.role === 'assistant' && t.calls.length) {
      const results = turns[i + 1];
      assert.ok(results && results.role === 'tool', 'tool calls are always followed by their results');
      assert.deepEqual(results.role === 'tool' && results.results.map((x) => x.id).sort(), t.calls.map((c) => c.id).sort());
    }
  });
});

test('bad tool arguments come back to the AI as an error, and view-only roles cannot work leads', async () => {
  const ai = scripted('claude', [() => callTool('search_leads', { limit: 9999 }), () => say('sorry')]);
  providers.setTestProviders({ claude: ai.provider });
  assert.equal((await ask('rep', { message: 'all leads' })).status, 200);
  assert.match(lastToolResult(ai.seen[1])[0].content, /Invalid arguments: limit/);

  const payer = scripted('claude', [() => say('ok')]);
  providers.setTestProviders({ claude: payer.provider });
  assert.equal((await ask('payer', { message: 'hi' })).status, 200);
  const offered = payer.seen[0].tools.map((t) => t.name);
  assert.ok(offered.includes('get_bookings'));
  assert.ok(!offered.includes('search_leads'), 'Payment Follow-up sees buyers, not lead work');
});

test('the lead on screen is checked before the AI is told about it', async () => {
  const theirs = addLead({ owner_id: h.ids.rep2 });
  const ai = scripted('claude', [() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  assert.equal((await ask('rep', { message: 'this one?', lead_id: theirs })).status, 404);
  const mine = addLead({ owner_id: h.ids.rep, name: 'Screen Lead' });
  assert.equal((await ask('rep', { message: 'this one?', lead_id: mine })).status, 200);
  const first = ai.seen.at(-1)!.turns[0];
  assert.ok(first.role === 'user' && first.text.includes(`Screen Lead" (#${mine})`));
});

test('one person can ask at most 12 questions a minute', async () => {
  const ai = scripted('claude', [() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  const codes: number[] = [];
  for (let i = 0; i < 13; i++) codes.push((await ask('rep2', { message: `q${i}` })).status);
  assert.deepEqual(codes.slice(0, 12), Array(12).fill(200));
  assert.equal(codes[12], 429);
});

test('every tool runs without error for an admin', async () => {
  const lead = addLead({ owner_id: h.ids.rep, temperature: 'Hot' });
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  // Look-ups only: change tools (Release C) never run from the loop; they are covered in ai-actions.test.ts.
  const names: string[] = state.tools.filter((t: any) => t.kind === 'read').map((t: any) => t.name);
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, max_tool_calls: 20 });
  // One question can run at most 20 look-ups, so the tools are run in batches of 19.
  for (let start = 0; start < names.length; start += 19) {
    const batch = names.slice(start, start + 19);
    const steps = batch.map((n) => () => callTool(n, n.includes('lead_') ? { lead_id: lead } : {}));
    const ai = scripted('claude', [...steps, () => say('done')]);
    providers.setTestProviders({ claude: ai.provider });
    const r = await ask('admin', { message: 'run everything' });
    assert.equal(r.status, 200, JSON.stringify(r.data));
    for (let i = 1; i <= batch.length; i++) {
      const res = lastToolResult(ai.seen[i])[0];
      assert.equal(res.isError, false, `${res.name}: ${res.content}`);
      assert.ok(!/\+91\d{6}/.test(res.content), `${res.name} leaks no phone number`);
    }
  }
});

test('the real Claude and Gemini requests: cached prompt, server-side fallback, tools, and tool results sent back', async () => {
  const { config } = await import('../server/config.ts');
  const saved = { a: config.anthropic.key, g: config.gemini.key, fetch: globalThis.fetch };
  const bodies: { url: string; headers: Record<string, string>; body: any }[] = [];
  globalThis.fetch = (async (input: any, init: any) => {
    const url = String(input?.url ?? input);
    if (!url.includes('anthropic.com') && !url.includes('googleapis.com')) return saved.fetch(input, init);
    const headers: Record<string, string> = {};
    new Headers(init?.headers).forEach((v, k) => { headers[k] = v; });
    bodies.push({ url, headers, body: JSON.parse(String(init.body)) });
    if (url.includes('anthropic.com')) {
      return new Response(JSON.stringify({
        id: 'msg_1', type: 'message', role: 'assistant', model: 'claude-opus-5-5', stop_reason: 'tool_use',
        content: [{ type: 'thinking', thinking: '', signature: 'sig' }, { type: 'tool_use', id: 'toolu_1', name: 'get_my_targets', input: {} }],
        usage: { input_tokens: 10, output_tokens: 5, cache_read_input_tokens: 7, cache_creation_input_tokens: 3 },
      }), { status: 200, headers: { 'content-type': 'application/json' } });
    }
    return new Response(JSON.stringify({
      candidates: [{ finishReason: 'STOP', content: { role: 'model', parts: [{ text: 'Gemini says hi' }] } }],
      usageMetadata: { promptTokenCount: 20, cachedContentTokenCount: 5, candidatesTokenCount: 4, thoughtsTokenCount: 2 },
    }), { status: 200, headers: { 'content-type': 'application/json' } });
  }) as typeof fetch;
  try {
    config.anthropic.key = 'test-claude-key';
    config.gemini.key = 'test-gemini-key';
    const tools = [{ name: 'get_my_targets', description: 'x', schema: { type: 'object', properties: {}, additionalProperties: false } }];
    const reply = await providers.claudeProvider.call({ system: 'SYS', tools, turns: [{ role: 'user', text: 'hi' }], model: 'claude-opus-5-5', effort: 'low', maxTokens: 1000 });
    assert.equal(reply.stop, 'tool');
    assert.deepEqual(reply.calls, [{ id: 'toolu_1', name: 'get_my_targets', args: {} }]);
    assert.deepEqual(reply.usage, { input: 10, output: 5, cacheRead: 7, cacheWrite: 3 });
    const c = bodies[0];
    assert.match(c.headers['anthropic-beta'], /server-side-fallback-2026-07-01/);
    assert.equal(c.body.fallbacks, 'default');
    assert.deepEqual(c.body.system, [{ type: 'text', text: 'SYS', cache_control: { type: 'ephemeral' } }]);
    assert.deepEqual(c.body.tools[0].cache_control, { type: 'ephemeral' });
    assert.deepEqual(c.body.output_config, { effort: 'low' });
    assert.equal(c.body.thinking, undefined, 'Opus 5.5 thinking is never switched off');

    // Second step: the thinking and tool-use blocks go back unchanged, with the result in one user message.
    const turns: any[] = [{ role: 'user', text: 'hi' }, { role: 'assistant', text: '', calls: reply.calls, provider: 'claude', raw: reply.raw },
      { role: 'tool', results: [{ id: 'toolu_1', name: 'get_my_targets', content: '{"ok":1}', isError: false }] }];
    await providers.claudeProvider.call({ system: 'SYS', tools, turns, model: 'claude-opus-5-5', effort: 'low', maxTokens: 1000 });
    const msgs = bodies[1].body.messages;
    assert.deepEqual(msgs[1], { role: 'assistant', content: reply.raw });
    assert.equal(msgs[2].role, 'user');
    assert.equal(msgs[2].content[0].type, 'tool_result');
    assert.equal(msgs[2].content[0].tool_use_id, 'toolu_1');
    assert.deepEqual(msgs[2].content[0].cache_control, { type: 'ephemeral' });

    // Gemini gets the same history rebuilt in its own format, keys in a header and never in the address.
    const g = await providers.geminiProvider.call({ system: 'SYS', tools, turns, model: '', effort: 'low', maxTokens: 1000 });
    assert.equal(g.text, 'Gemini says hi');
    assert.deepEqual(g.usage, { input: 15, output: 6, cacheRead: 5, cacheWrite: 0 });
    const gb = bodies[2];
    assert.ok(!gb.url.includes('test-gemini-key'));
    assert.equal(gb.headers['x-goog-api-key'], 'test-gemini-key');
    assert.equal(gb.body.contents[1].role, 'model');
    assert.equal(gb.body.contents[1].parts[0].functionCall.name, 'get_my_targets');
    assert.equal(gb.body.contents[2].parts[0].functionResponse.response.result, '{"ok":1}');
    assert.equal(gb.body.tools[0].functionDeclarations[0].parameters, undefined, 'a tool with no arguments sends no schema');
  } finally {
    globalThis.fetch = saved.fetch;
    config.anthropic.key = saved.a;
    config.gemini.key = saved.g;
  }
});

// ---------- Review findings, each reproduced ----------
const eachCallAnsweredOnce = (turns: Req['turns']) => {
  turns.forEach((t, i) => {
    if (t.role !== 'assistant' || !t.calls.length) return;
    const next = turns[i + 1];
    assert.ok(next && next.role === 'tool', 'tool calls are followed by their results');
    const ids = next.role === 'tool' ? next.results.map((x) => x.id) : [];
    assert.deepEqual([...ids].sort(), t.calls.map((c) => c.id).sort(), 'exactly one result per call');
  });
};

test('phone numbers, emails and ID numbers inside notes are hidden, and times reach the AI in India time', async () => {
  const id = addLead({ owner_id: h.ids.rep, name: 'Notes Lead' });
  h.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id, created_at) VALUES(?, 'note', 'Merged', ?, ?, '2026-12-03 05:30:00')`,
    id, 'Other number: +91 98765 43210, mail ravi@example.com, PAN ABCPE1234F, Aadhaar 2345 6789 0123', h.ids.rep);
  h.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, 'Call', '2026-12-03 05:30:00', 'call on 9876543210')`, id, h.ids.rep);
  const ai = scripted('claude', [() => callTool('get_lead_history', { lead_id: id }), () => callTool('get_lead_details', { lead_id: id }), () => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  assert.equal((await ask('rep', { message: 'history?' })).status, 200);
  const history = lastToolResult(ai.seen[1])[0].content;
  for (const secret of ['98765', '43210', 'ravi@example.com', 'ABCPE1234F', '2345 6789 0123']) assert.ok(!history.includes(secret), `${secret} hidden: ${history}`);
  assert.match(history, /\[number hidden\]/);
  assert.match(history, /2026-12-03 11:00 IST/, '05:30 UTC is 11:00 in India');
  const details = lastToolResult(ai.seen[2])[0].content;
  assert.ok(!details.includes('9876543210'));
  assert.match(details, /"due_at":"2026-12-03 11:00 IST"/);
});

test('a reply cut short in the middle of a tool call, or an empty refusal, does not break the next question', async () => {
  const cut: Reply = { ...callTool('get_my_targets'), stop: 'max_tokens' };
  const empty: Reply = { provider: 'claude', model: 'claude-opus-5-5', text: '', calls: [], raw: [], stop: 'refusal', usage };
  const ai = scripted('claude', [() => cut]);
  providers.setTestProviders({ claude: ai.provider });
  const first = await ask('rep', { message: 'targets' });
  assert.equal(first.status, 200);
  assert.match(first.data.text, /cut short/);
  providers.setTestProviders({ claude: scripted('claude', [() => empty]).provider });
  const second = await ask('rep', { message: 'and now?', conversation_id: first.data.conversation_id });
  assert.equal(second.data.text, 'The AI declined to answer this request.');
  const next = scripted('claude', [() => say('fine')]);
  providers.setTestProviders({ claude: next.provider });
  assert.equal((await ask('rep', { message: 'again', conversation_id: first.data.conversation_id })).status, 200);
  eachCallAnsweredOnce(next.seen[0].turns);
});

test('at the look-up limit every call still has exactly one result', async () => {
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, max_tool_calls: 1 });
  const ai = scripted('claude', [() => callTool('get_my_targets')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'loop' });
  assert.equal(r.status, 200);
  const next = scripted('claude', [() => say('fine')]);
  providers.setTestProviders({ claude: next.provider });
  assert.equal((await ask('rep', { message: 'next', conversation_id: r.data.conversation_id })).status, 200);
  eachCallAnsweredOnce(next.seen[0].turns);
  // Old look-up results are not sent again.
  const oldResults = next.seen[0].turns.filter((t) => t.role === 'tool').flatMap((t) => (t.role === 'tool' ? t.results : []));
  assert.ok(oldResults.length && oldResults.every((x) => /not kept/.test(x.content)));
});

test('the budget is checked before every AI call, and a model with no price still counts', async () => {
  const settings = await import('../server/services/aiExec/settings.ts');
  const priced = settings.costOf('claude-opus-5-5', usage);
  const unknown = settings.costOf('some-new-model', usage);
  assert.ok(unknown >= priced, 'an unpriced model is costed at the dearest price');
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, user_daily_budget_usd: 0.005 });
  const ai = scripted('claude', [() => callTool('get_my_targets'), () => say('never reached')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'expensive' });
  assert.equal(r.status, 429, 'the first call cost 0.0082, so the second call is refused');
  assert.equal(ai.seen.length, 1);
});

test('a damaged saved setting keeps the rest, and a tool limited to a role that no longer exists stays closed', async () => {
  h.db.run(`INSERT INTO settings(key, value) VALUES('ai_exec', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`, JSON.stringify({
    daily_budget_usd: 'lots', monthly_budget_usd: 50, tools: { search_leads: { enabled: true, roles: ['old_role'] }, get_hot_leads: 'broken' },
  }));
  const s = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data.settings;
  assert.equal(s.monthly_budget_usd, 50);
  assert.equal(s.daily_budget_usd, 0);
  assert.equal(s.tools.search_leads.enabled, false);
  assert.equal(s.tools.get_hot_leads.enabled, false);
});

test('impossible dates are refused as bad arguments; clearing old chats keeps the tool-call log', async () => {
  const ai = scripted('claude', [() => callTool('get_site_visits', { from: '2026-13-45' }), () => callTool('get_site_visits', { from: '2026-02-30' }), () => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'visits' });
  assert.match(lastToolResult(ai.seen[1])[0].content, /Invalid arguments/);
  assert.match(lastToolResult(ai.seen[2])[0].content, /not a real date/);
  const before = h.db.get('SELECT COUNT(*) n FROM ai_tool_calls').n;
  h.db.run(`UPDATE ai_conversations SET updated_at = '2000-01-01 00:00:00' WHERE id = ?`, r.data.conversation_id);
  const orchestrator = await import('../server/services/aiExec/orchestrator.ts');
  assert.ok(orchestrator.pruneAiHistory() >= 1);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_tool_calls').n, before);
});

test('after an Anthropic fallback hop only the final answer counts, and declined tool calls are dropped', () => {
  const content = [
    { type: 'thinking', thinking: '', signature: 's1' }, { type: 'text', text: 'partial' }, { type: 'tool_use', id: 'x', name: 'search_leads', input: {} },
    { type: 'fallback', from: { model: 'a' }, to: { model: 'b' }, trigger: {} },
    { type: 'thinking', thinking: '', signature: 's2' }, { type: 'tool_use', id: 'y', name: 'get_my_targets', input: {} },
  ];
  const { raw, after: tail } = providers.afterFallback(content);
  assert.deepEqual(raw.map((b) => b.type), ['text', 'fallback', 'thinking', 'tool_use']);
  assert.deepEqual(tail.filter((b) => b.type === 'tool_use').map((b) => b.id), ['y']);
});

test('Gemini gets no empty parameter schema, and empty earlier replies are never sent to either AI', async () => {
  const { config } = await import('../server/config.ts');
  const saved = { a: config.anthropic.key, g: config.gemini.key, fetch: globalThis.fetch };
  const bodies: any[] = [];
  globalThis.fetch = (async (input: any, init: any) => {
    const url = String(input?.url ?? input);
    if (!url.includes('anthropic.com') && !url.includes('googleapis.com')) return saved.fetch(input, init);
    bodies.push(JSON.parse(String(init.body)));
    const json = url.includes('anthropic.com')
      ? { id: 'm', type: 'message', role: 'assistant', model: 'claude-opus-5-5', stop_reason: 'end_turn', content: [{ type: 'text', text: 'hi' }], usage: { input_tokens: 1, output_tokens: 1 } }
      : { candidates: [{ finishReason: 'STOP', content: { role: 'model', parts: [{ text: 'hi' }] } }], usageMetadata: {} };
    return new Response(JSON.stringify(json), { status: 200, headers: { 'content-type': 'application/json' } });
  }) as typeof fetch;
  try {
    config.anthropic.key = 'k1';
    config.gemini.key = 'k2';
    const tools = await import('../server/services/aiExec/tools.ts');
    const specs = tools.TOOLS.map(tools.toolSpec);
    const turns: any[] = [
      { role: 'user', text: 'a' }, { role: 'assistant', text: '', calls: [], provider: 'claude', raw: [] },
      { role: 'user', text: 'b' }, { role: 'assistant', text: '', calls: [], provider: 'gemini', raw: [] }, { role: 'user', text: 'c' },
    ];
    await providers.claudeProvider.call({ system: 'S', tools: specs, turns, model: 'claude-opus-5-5', effort: 'medium', maxTokens: 500 });
    await providers.geminiProvider.call({ system: 'S', tools: specs, turns, model: '', effort: 'medium', maxTokens: 500 });
    const [c, g] = bodies;
    assert.ok(c.messages.every((m: any) => m.content.length > 0));
    assert.deepEqual(c.messages.map((m: any) => m.role), ['user'], 'consecutive questions merge into one message');
    assert.ok(g.contents.every((m: any) => m.parts.length > 0));
    const noArgs = g.tools[0].functionDeclarations.find((d: any) => d.name === 'list_projects');
    assert.equal(noArgs.parameters, undefined);
    const withArgs = g.tools[0].functionDeclarations.find((d: any) => d.name === 'search_leads');
    assert.ok(Object.keys(withArgs.parameters.properties).length > 3);
  } finally {
    globalThis.fetch = saved.fetch;
    config.anthropic.key = saved.a;
    config.gemini.key = saved.g;
  }
});

test('numbers in the question and in the lead name never reach the AI, and dates typed in notes stay readable', async () => {
  const { hideDetails } = await import('../server/services/aiExec/scrub.ts');
  for (const raw of ['ph9876543210', '९८७६५४३२१०', '98765.43210', '9876/543/210', '(+91) 98765-43210', 'abcpe1234f', 'ABCPE 1234 F', 'x@ड.भारत'])
    assert.ok(!/\d{4}|1234|@/.test(hideDetails(raw).replace(/\[[a-z ]+hidden\]/gi, '')) && /hidden/.test(hideDetails(raw)), `${raw} -> ${hideDetails(raw)}`);
  for (const kept of ['visit 2026-12-03 10:30 confirmed', 'met on 03/12/2026 10:30', 'Tower1234B flat 1203', 'budget 1,20,00,000', 'lead #12345'])
    assert.equal(hideDetails(kept), kept);
  const id = addLead({ owner_id: h.ids.rep, name: 'Ravi 9876501234' });
  const ai = scripted('claude', [() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'call him on 98765 01234 or ravi@example.com', lead_id: id });
  assert.equal(r.status, 200);
  const sent = JSON.stringify(ai.seen[0].turns);
  for (const secret of ['9876501234', '98765 01234', 'ravi@example.com']) assert.ok(!sent.includes(secret), `${secret} hidden: ${sent}`);
  const view = (await h.call('GET', `/api/ai/conversations/${r.data.conversation_id}`, 'rep')).data;
  assert.ok(JSON.stringify(view).includes('98765 01234'), 'the employee still sees their own words');
});

test('lead search finds by name or id, never by phone number or email', async () => {
  addLead({ owner_id: h.ids.rep, name: 'Searchable Person', phone: '+919811122233', email: 'find.me@example.com' });
  const ai = scripted('claude', [
    () => callTool('search_leads', { text: '9811122233' }), () => callTool('search_leads', { text: 'find.me' }),
    () => callTool('search_leads', { text: 'Searchable' }), () => say('ok'),
  ]);
  providers.setTestProviders({ claude: ai.provider });
  assert.equal((await ask('admin', { message: 'find' })).status, 200);
  assert.ok(!lastToolResult(ai.seen[1])[0].content.includes('Searchable'));
  assert.ok(!lastToolResult(ai.seen[2])[0].content.includes('Searchable'));
  assert.ok(lastToolResult(ai.seen[3])[0].content.includes('Searchable Person'));
});

test('a long chat keeps its latest question when old turns are trimmed', async () => {
  const ai = scripted('claude', [() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  const first = await ask('rep', { message: 'start' });
  const cid = first.data.conversation_id;
  // One question followed by many look-ups: the trim must not drop everything.
  const calls = Array.from({ length: 30 }, (_, i) => ({ id: `c${i}`, name: 'get_my_targets', args: {} }));
  h.db.run(`INSERT INTO ai_messages(conversation_id, role, content, provider) VALUES(?, 'user', ?, '')`, cid, JSON.stringify({ turn: { role: 'user', text: 'big' } }));
  for (const c of calls) {
    h.db.run(`INSERT INTO ai_messages(conversation_id, role, content, provider) VALUES(?, 'assistant', ?, 'claude')`, cid, JSON.stringify({ turn: { role: 'assistant', text: '', calls: [c], provider: 'claude', raw: [{ type: 'tool_use', id: c.id, name: c.name, input: {} }] } }));
    h.db.run(`INSERT INTO ai_messages(conversation_id, role, content, provider) VALUES(?, 'tool', ?, '')`, cid, JSON.stringify({ turn: { role: 'tool', results: [{ id: c.id, name: c.name, content: '{}' }] } }));
  }
  const next = scripted('claude', [() => say('fine')]);
  providers.setTestProviders({ claude: next.provider });
  assert.equal((await ask('rep', { message: 'latest question', conversation_id: cid })).status, 200);
  const turns = next.seen[0].turns;
  assert.equal(turns[0].role, 'user', 'history starts at a question');
  assert.match(JSON.stringify(turns.at(-1)), /latest question/);
  eachCallAnsweredOnce(turns);
});

test('a Claude account with no credit, or a refused Gemini key, hands over to the other AI', async () => {
  const { config } = await import('../server/config.ts');
  const saved = { a: config.anthropic.key, g: config.gemini.key, fetch: globalThis.fetch };
  let mode: 'claude-broke' | 'gemini-key' = 'claude-broke';
  globalThis.fetch = (async (input: any, init: any) => {
    const url = String(input?.url ?? input);
    const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
    if (url.includes('anthropic.com')) return mode === 'claude-broke'
      ? json({ type: 'error', error: { type: 'billing_error', message: 'Your credit balance is too low' } }, 402)
      : json({ id: 'm', type: 'message', role: 'assistant', model: 'claude-opus-5-5', stop_reason: 'end_turn', content: [{ type: 'text', text: 'from claude' }], usage: { input_tokens: 1, output_tokens: 1 } });
    if (url.includes('googleapis.com')) return mode === 'gemini-key'
      ? json({ error: { code: 400, status: 'INVALID_ARGUMENT', details: [{ reason: 'API_KEY_INVALID' }] } }, 400)
      : json({ candidates: [{ finishReason: 'STOP', content: { role: 'model', parts: [{ text: 'from gemini' }] } }], usageMetadata: {} });
    return saved.fetch(input, init);
  }) as typeof fetch;
  try {
    providers.setTestProviders({});
    config.anthropic.key = 'k1';
    config.gemini.key = 'k2';
    const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
    await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, provider: 'claude', fallback: true });
    const a = await ask('rep', { message: 'hello' });
    assert.equal(a.status, 200);
    assert.equal(a.data.text, 'from gemini');
    mode = 'gemini-key';
    await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, provider: 'gemini', fallback: true });
    const b = await ask('rep', { message: 'hello again' });
    assert.equal(b.status, 200);
    assert.equal(b.data.text, 'from claude');
  } finally {
    globalThis.fetch = saved.fetch;
    config.anthropic.key = saved.a;
    config.gemini.key = saved.g;
  }
});

test('stopping at the look-up limit says the answer is not complete', async () => {
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, max_tool_calls: 1 });
  const partial: Reply = { ...callTool('get_my_targets'), text: 'Let me check more.', raw: [{ type: 'text', text: 'Let me check more.' }, ...(callTool('get_my_targets', {}, 'z1').raw as unknown[])] };
  providers.setTestProviders({ claude: scripted('claude', [() => callTool('get_my_targets'), () => partial]).provider });
  const r = await ask('rep', { message: 'everything' });
  assert.equal(r.status, 200);
  assert.match(r.data.text, /Let me check more\.[\s\S]*not a full answer/);
});
