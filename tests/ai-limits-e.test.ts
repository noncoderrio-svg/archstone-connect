// AI executive, Release E: cost and use limits. Per-person monthly budget, the company's daily and monthly budgets,
// a chat's time limit, the most steps a command may have (at save, at start, mid-run) and AI requests running at once
// (per person and for the company; the slot is always given back). Scripted stand-in for Claude: no real AI.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-limits-e');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let commands: typeof import('../server/services/aiExec/commands.ts');
let jobs: typeof import('../server/services/aiExec/jobs.ts');
let concurrency: typeof import('../server/services/aiExec/concurrency.ts');
let config: typeof import('../server/config.ts').config;
let seed = 9840000000;
const realFetch = globalThis.fetch;

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 500, cacheWrite: 0 };
const say = (text: string): Reply => ({ provider: 'claude', model: 'claude-opus-5-5', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
const callTool = (name: string, args: Record<string, unknown> = {}, id = `t${Math.random().toString(36).slice(2, 8)}`): Reply => ({
  provider: 'claude', model: 'claude-opus-5-5', text: '', calls: [{ id, name, args }], raw: [{ type: 'tool_use', id, name, input: args }], stop: 'tool', usage,
});
function scripted(steps: ((req: Req) => Reply | Promise<Reply>)[]) {
  const seen: Req[] = [];
  let i = 0;
  return {
    seen,
    provider: { name: 'claude' as const, ready: () => true, call: async (req: Req) => { seen.push(structuredClone(req)); const step = steps[Math.min(i++, steps.length - 1)]; return step(req); } },
  };
}
function gate() {
  let open = () => {};
  const wait = new Promise<void>((r) => { open = r; });
  return { wait, open: () => open() };
}
async function waitFor(check: () => boolean, what: string) {
  for (let i = 0; i < 500; i++) {
    if (check()) return;
    await new Promise((r) => setTimeout(r, 10));
  }
  assert.fail(`timed out waiting for ${what}`);
}

const ask = (who: string, body: Record<string, unknown>) => h.call('POST', '/api/ai/converse', who, body);
const setExec = (extra: Record<string, unknown>) => h.db.setSetting('ai_exec', extra);
const errorOf = (r: { data: any }) => String(r.data?.error ?? JSON.stringify(r.data));
const addUsage = (userId: number, cost: number) =>
  h.db.run(`INSERT INTO ai_usage(user_id, provider, model, cost_usd) VALUES(?, 'claude', 'claude-opus-5-5', ?)`, userId, cost);
function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `Limit test ${seed}`, phone: `+91${seed++}`, source: 'Website', owner_id: h.ids.rep, ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const ai = (instructions: string, tools: string[] = []) => ({ kind: 'ai', instructions, tools });
const lookup = (tool: string, args: Record<string, unknown> = {}, label?: string) => ({ kind: 'lookup', tool, args, ...(label ? { label } : {}) });
/** A live command stored directly (to test run-time checks), or checked by validateDef first. */
function liveCommand(d: Record<string, unknown>, raw = false): number {
  const full = { name: 'Limit command', triggers: [`run limit command ${seed++}`], description: '', instructions: '', roles: [], max_minutes: 10, ...d };
  const def = raw ? full : commands.validateDef(full, { userId: h.ids.admin });
  const text = JSON.stringify(def);
  return h.db.run(`INSERT INTO ai_commands(name, draft, published, version, published_version, tested_version, status) VALUES(?, ?, ?, 1, 1, 1, 'published')`,
    (def as any).name, text, text).id as number;
}
const OVER_STEPS = 'This command has more steps than the current limit. An admin must shorten it.';
const CHAT_LIMIT = 'This chat has reached its time limit. Start a new chat.';

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  commands = await import('../server/services/aiExec/commands.ts');
  jobs = await import('../server/services/aiExec/jobs.ts');
  concurrency = await import('../server/services/aiExec/concurrency.ts');
  config = (await import('../server/config.ts')).config;
  await h.addUser('rep', 'telecaller');
  await h.addUser('rep2', 'telecaller');
});
after(() => { globalThis.fetch = realFetch; providers.setTestProviders({}); h.stop(); });
beforeEach(async () => {
  await jobs.aiJobsTick();
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  h.db.run('UPDATE ai_pending_actions SET job_id = NULL');
  h.db.run('DELETE FROM ai_jobs');
  h.db.run('DELETE FROM ai_commands');
});

// ---------- Budgets ----------
test('the per-person monthly budget stops that person only, with a plain message, before any AI call', async () => {
  const fake = scripted([() => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  setExec({ user_monthly_budget_usd: 0.005 });
  addUsage(h.ids.rep, 0.01);
  const r = await ask('rep', { message: 'hello' });
  assert.equal(r.status, 429);
  assert.equal(r.data.error, 'You have used your AI limit for this month.');
  assert.equal(fake.seen.length, 0, 'no AI call was made');
  assert.equal((await ask('rep2', { message: 'hello' })).status, 200, 'someone else is not stopped');
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  assert.ok(state.budget.month >= 0.01);
  assert.equal(state.budget.user_month, 0, "the admin's own month");
  // Off (0) means no limit.
  setExec({ user_monthly_budget_usd: 0 });
  assert.equal((await ask('rep', { message: 'hello again' })).status, 200);
});

test("the company's daily and monthly budgets give their own 429 messages", async () => {
  providers.setTestProviders({ claude: scripted([() => say('ok')]).provider });
  addUsage(h.ids.rep2, 0.01);
  setExec({ daily_budget_usd: 0.005 });
  const day = await ask('rep', { message: 'q' });
  assert.equal(day.status, 429);
  assert.equal(day.data.error, "Today's AI budget is used up. An admin can raise it in the AI Command Center.");
  setExec({ monthly_budget_usd: 0.005 });
  const month = await ask('rep', { message: 'q' });
  assert.equal(month.status, 429);
  assert.equal(month.data.error, "This month's AI budget is used up. An admin can raise it in the AI Command Center.");
  setExec({ monthly_budget_usd: 1 });
  assert.equal((await ask('rep', { message: 'q' })).status, 200);
});

// ---------- Chat time limit ----------
test('a chat older than its time limit takes no more questions (409, no AI cost); a new chat and an open card still work', async () => {
  const lead = addLead();
  setExec({
    writes_enabled: true, tools: { create_followup: { enabled: true, roles: [] } }, max_conversation_minutes: 30,
  });
  const day = new Date(Date.now() + 330 * 60000 + 86400000).toISOString().slice(0, 10);
  const fake = scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: `${day} 11:00` }), () => say('fine')]);
  providers.setTestProviders({ claude: fake.provider });
  const first = await ask('rep', { message: `Set a call back for lead ${lead} tomorrow at 11` });
  assert.equal(first.status, 200, JSON.stringify(first.data));
  assert.ok(first.data.action, 'a card is waiting');
  const cid = first.data.conversation_id;

  // Still young: the chat goes on.
  assert.equal((await ask('rep', { message: 'and then?', conversation_id: cid })).status, 200);
  h.db.run(`UPDATE ai_conversations SET created_at = datetime('now', '-31 minutes') WHERE id = ?`, cid);
  const seenBefore = fake.seen.length;
  const usageBefore = h.db.get('SELECT COUNT(*) n FROM ai_usage').n;
  const late = await ask('rep', { message: 'one more', conversation_id: cid });
  assert.equal(late.status, 409);
  assert.equal(late.data.error, CHAT_LIMIT);
  assert.equal(fake.seen.length, seenBefore, 'no AI call');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_usage').n, usageBefore, 'no cost');

  // Confirming the open card is never blocked by the chat's age.
  const yes = await h.call('POST', `/api/ai/actions/${first.data.action.id}/confirm`, 'rep', { key: first.data.action.key, via: 'tap' });
  assert.equal(yes.status, 200, JSON.stringify(yes.data));
  assert.equal(h.db.get('SELECT status FROM ai_pending_actions WHERE id = ?', first.data.action.id).status, 'done');

  // A command started into the old chat is refused the same way; a new chat is fine.
  const cmd = liveCommand({ steps: [lookup('get_hot_leads'), ai('Summarise.')] });
  const job = await h.call('POST', '/api/ai/jobs', 'rep', { command_id: cmd, conversation_id: cid });
  assert.equal(job.status, 409);
  assert.equal(job.data.error, CHAT_LIMIT);
  assert.equal((await ask('rep', { message: 'fresh start' })).status, 200);
  // 0 = no limit.
  setExec({ max_conversation_minutes: 0 });
  assert.equal((await ask('rep', { message: 'old chat again', conversation_id: cid })).status, 200);
});

// ---------- Workflow steps ----------
test('max_workflow_steps: checked at save, at start (409) and before each step (the run fails)', async () => {
  // Save.
  setExec({ max_workflow_steps: 3 });
  const four = { name: 'Four steps', triggers: ['four step command'], description: '', instructions: '', steps: [lookup('get_hot_leads'), lookup('get_followups'), lookup('list_projects'), ai('Write.')] };
  const saved = await h.call('POST', '/api/ai/commands', 'admin', { def: four });
  assert.equal(saved.status, 400);
  assert.equal(saved.data.error, 'A command can have 1 to 3 steps.');
  assert.equal((await h.call('POST', '/api/ai/commands', 'admin', { def: { ...four, steps: four.steps.slice(1) } })).status, 200);
  assert.throws(() => commands.validateDef({ ...four, triggers: ['empty steps phrase'], steps: [] }), /A command can have 1 to 3 steps\./);
  setExec({ max_workflow_steps: 40 });
  const many = (n: number) => [...Array.from({ length: n - 1 }, () => lookup('get_hot_leads')), ai('x')];
  assert.equal(commands.validateDef({ ...four, triggers: ['forty steps phrase'], steps: many(40) }).steps.length, 40, 'the highest limit is 40 steps');
  assert.throws(() => commands.validateDef({ ...four, triggers: ['forty one steps phrase'], steps: many(41) }), (e: any) => e.status === 400, 'never more than 40');

  // Start: a command saved under a higher limit no longer runs, and the Command Center marks it.
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  const id = liveCommand({ steps: [lookup('get_hot_leads'), lookup('get_followups'), lookup('list_projects'), ai('Write.')] });
  setExec({ max_workflow_steps: 3 });
  const started = await h.call('POST', '/api/ai/jobs', 'rep', { command_id: id });
  assert.equal(started.status, 409);
  assert.equal(started.data.error, OVER_STEPS);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_jobs').n, 0);
  const list = (await h.call('GET', '/api/ai/commands', 'admin')).data.commands;
  assert.equal(list.find((c: any) => c.id === id).over_limit, true);
  assert.ok(list.filter((c: any) => c.id !== id).every((c: any) => c.over_limit === false));

  // Mid-run: the limit is lowered while a step is under way; the next step check fails the run with the same words.
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  const g = gate();
  const fake = scripted([async () => { await g.wait; return say('first'); }, () => say('second')]);
  providers.setTestProviders({ claude: fake.provider });
  const cmd = liveCommand({ steps: [ai('First.'), lookup('get_hot_leads', {}, 'Hot leads'), ai('Second.', ['get_hot_leads'])] });
  const run = await h.call('POST', '/api/ai/jobs', 'rep', { command_id: cmd });
  assert.equal(run.status, 200, JSON.stringify(run.data));
  await waitFor(() => fake.seen.length === 1, 'the first AI step');
  setExec({ max_workflow_steps: 2 });
  g.open();
  await jobs.aiJobsTick();
  const j = h.db.get('SELECT status, error FROM ai_jobs WHERE id = ?', run.data.job.id);
  assert.equal(j.status, 'failed');
  assert.equal(j.error, OVER_STEPS);
  assert.equal(fake.seen.length, 1, 'nothing after the step under way');
});

// ---------- Requests running at once ----------
test('per person: a second request while one runs is refused (429); the slot comes back after success', async () => {
  setExec({ max_concurrent_per_user: 1 });
  const g = gate();
  const fake = scripted([async () => { await g.wait; return say('slow'); }, () => say('quick')]);
  providers.setTestProviders({ claude: fake.provider });
  const chats = h.db.get('SELECT COUNT(*) n FROM ai_conversations').n;
  const slow = ask('rep', { message: 'slow one' });
  await waitFor(() => fake.seen.length === 1, 'the first AI call');
  assert.equal(concurrency.activeCounts().by_user[h.ids.rep], 1);
  assert.equal((await h.call('GET', '/api/ai/exec/settings', 'admin')).data.running, 1, '"Running now" in the AI center');
  const second = await ask('rep', { message: 'second one' });
  assert.equal(second.status, 429);
  assert.equal(second.data.error, 'You already have AI requests running. Wait for them to finish.');
  assert.equal(fake.seen.length, 1, 'the refused question made no AI call');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_conversations').n, chats + 1, 'the refused first question leaves no empty chat');
  // A voice clip counts too, and is refused before Google is asked.
  const savedKey = config.gemini.key;
  config.gemini.key = 'test-gemini-key';
  let google = 0;
  globalThis.fetch = (async (input: any, init: any) => { if (String(input?.url ?? input).includes('googleapis.com')) google++; return realFetch(input, init); }) as typeof fetch;
  try {
    const clip = await realFetch(`${h.base}/api/ai/voice/transcribe?lang=en`, {
      method: 'POST', headers: { cookie: h.cookie('rep'), 'Content-Type': 'audio/webm' },
      body: new Uint8Array([0x1a, 0x45, 0xdf, 0xa3, 0x9f, 0x42, 0x86, 0x81, 0x01, 0x42, 0xf7, 0x81, 0x01, 0x42, 0xf2, 0x81, 0x04]),
    });
    assert.equal(clip.status, 429);
    assert.equal((await clip.json()).error, 'You already have AI requests running. Wait for them to finish.');
    assert.equal(google, 0);
  } finally {
    globalThis.fetch = realFetch;
    config.gemini.key = savedKey;
  }
  assert.equal((await ask('rep2', { message: 'someone else' })).status, 200, 'other people are not held up');
  g.open();
  assert.equal((await slow).status, 200);
  assert.equal(concurrency.activeCounts().total, 0);
  assert.equal((await ask('rep', { message: 'after' })).status, 200, 'slot given back after success');
  assert.equal(concurrency.activeCounts().total, 0);
});

test('the slot comes back after an error and after Stop (abort), exactly once', async () => {
  setExec({ max_concurrent_per_user: 1, fallback: false });
  providers.setTestProviders({ claude: { name: 'claude', ready: () => true, call: async () => { throw new providers.ProviderError('Claude could not read this request.', false, 400); } } });
  const failed = await ask('rep', { message: 'will fail' });
  assert.ok(failed.status >= 400 && failed.status !== 429, errorOf(failed));
  assert.equal(concurrency.activeCounts().total, 0, 'given back after an error');

  const client = new AbortController();
  providers.setTestProviders({
    claude: {
      name: 'claude', ready: () => true,
      call: async (req) => {
        client.abort();
        await new Promise<void>((resolve) => { if (req.signal?.aborted) resolve(); else req.signal?.addEventListener('abort', () => resolve(), { once: true }); setTimeout(resolve, 3000); });
        return say('too late');
      },
    },
  });
  await assert.rejects(realFetch(`${h.base}/api/ai/converse`, {
    method: 'POST', headers: { cookie: h.cookie('rep'), 'Content-Type': 'application/json' }, body: JSON.stringify({ message: 'stop me' }), signal: client.signal,
  }));
  await waitFor(() => concurrency.activeCounts().total === 0, 'the slot to come back after Stop');
  providers.setTestProviders({ claude: scripted([() => say('ok')]).provider });
  assert.equal((await ask('rep', { message: 'works again' })).status, 200);
  assert.equal((await ask('rep', { message: 'and again' })).status, 200);
  assert.deepEqual(concurrency.activeCounts(), { total: 0, by_user: {} });

  // A release called twice gives back one slot only.
  const s = { max_concurrent_per_user: 2, max_concurrent_total: 0 };
  const a = concurrency.acquireSlot(h.ids.rep, 'converse', s);
  const b = concurrency.acquireSlot(h.ids.rep, 'converse', s);
  a(); a();
  assert.equal(concurrency.activeCounts().by_user[h.ids.rep], 1);
  b();
  assert.equal(concurrency.activeCounts().total, 0);
});

test('company cap: the whole company may have only so many requests running', async () => {
  setExec({ max_concurrent_total: 1 });
  const g = gate();
  const fake = scripted([async () => { await g.wait; return say('slow'); }, () => say('quick')]);
  providers.setTestProviders({ claude: fake.provider });
  const slow = ask('rep', { message: 'slow one' });
  await waitFor(() => fake.seen.length === 1, 'the first AI call');
  const other = await ask('rep2', { message: 'me too' });
  assert.equal(other.status, 429);
  assert.equal(other.data.error, 'The AI is busy right now. Try again in a minute.');
  g.open();
  assert.equal((await slow).status, 200);
  assert.equal((await ask('rep2', { message: 'me too' })).status, 200);
  // Defaults: two per person, no company cap.
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  const two = { max_concurrent_per_user: 2, max_concurrent_total: 0 };
  const r1 = concurrency.acquireSlot(1, 'stt', two);
  const r2 = concurrency.acquireSlot(1, 'converse', two);
  assert.throws(() => concurrency.acquireSlot(1, 'converse', two), (e: any) => e.status === 429);
  r1(); r2();
});
