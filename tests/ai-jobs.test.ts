// Release D: running a custom command as a job. Look-ups run as the employee, AI steps are limited to the command's
// tools, every step is checked again (Stop button, the person, the command, time, budget), and a change still goes
// through the Release C card and the employee's Yes. Test runs never make a card.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-jobs');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let commands: typeof import('../server/services/aiExec/commands.ts');
let jobs: typeof import('../server/services/aiExec/jobs.ts');
let seed = 9710000000;

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 500, cacheWrite: 0 };
const say = (text: string): Reply => ({ provider: 'claude', model: 'claude-opus-5-5', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
const callTool = (name: string, args: Record<string, unknown> = {}, id = `t${Math.random().toString(36).slice(2, 8)}`): Reply => ({
  provider: 'claude', model: 'claude-opus-5-5', text: '', calls: [{ id, name, args }], raw: [{ type: 'tool_use', id, name, input: args }], stop: 'tool', usage,
});
function scripted(steps: ((req: Req) => Reply | Promise<Reply>)[]) {
  const seen: Req[] = []; let i = 0;
  return { seen, provider: { name: 'claude' as const, ready: () => true,
    call: async (req: Req) => { seen.push(structuredClone(req)); const step = steps[Math.min(i++, steps.length - 1)]; return step(req); } } };
}
const lastToolResult = (req: Req) => { const t = [...req.turns].reverse().find((x) => x.role === 'tool'); return t && t.role === 'tool' ? t.results : []; };
const firstText = (req: Req) => { const t = req.turns[0]; return t.role === 'user' ? t.text : ''; };

function addLead(fields: Record<string, string | number | null> = {}) {
  const row = { name: `Job test ${seed}`, phone: `+91${seed++}`, source: 'Website', owner_id: h.ids.rep, ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => (row as any)[k])).id as number;
}
function istDay(days: number) {
  const d = new Date(Date.now() + 330 * 60000 + days * 86400000).toISOString().slice(0, 10);
  return `${d} 11:00`;
}
const WRITES = ['create_followup', 'update_lead_temperature', 'message_staff', 'send_report'];
function enable(extra: Record<string, unknown> = {}, tools = WRITES) {
  h.db.setSetting('ai_exec', { writes_enabled: true, tools: Object.fromEntries(tools.map((n) => [n, { enabled: true, roles: [] }])), ...extra });
}
const errorOf = (r: { data: any }) => String(r.data?.error ?? JSON.stringify(r.data));

/** A live (published) command, checked by validateDef unless `raw` (to test the run-time checks on their own). */
function liveCommand(d: Record<string, unknown>, raw = false): number {
  const full = raw ? d : commands.validateDef({ name: 'Test command', triggers: [`run test command ${seed++}`], ...d }, { userId: h.ids.admin });
  const text = JSON.stringify(full);
  return h.db.run(`INSERT INTO ai_commands(name, draft, published, version, published_version, tested_version, status) VALUES(?, ?, ?, 1, 1, 1, 'published')`,
    (full as any).name, text, text).id as number;
}
const ai = (instructions: string, tools: string[] = [], label?: string) => ({ kind: 'ai', instructions, tools, ...(label ? { label } : {}) });
const lookup = (tool: string, args: Record<string, unknown> = {}, label?: string) => ({ kind: 'lookup', tool, args, ...(label ? { label } : {}) });

const start = (who: string, commandId: number, body: Record<string, unknown> = {}) => h.call('POST', '/api/ai/jobs', who, { command_id: commandId, ...body });
const view = async (who: string, id: number) => (await h.call('GET', `/api/ai/jobs/${id}`, who)).data.job;
/** Starts a job and lets the runner work until it is finished or waiting for a card. */
async function runJob(who: string, commandId: number, body: Record<string, unknown> = {}) {
  const r = await start(who, commandId, body);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  await jobs.aiJobsTick();
  return view(who, r.data.job.id);
}
const jobRow = (id: number) => h.db.get('SELECT * FROM ai_jobs WHERE id = ?', id) as any;
const cardRow = (id: number) => h.db.get('SELECT * FROM ai_pending_actions WHERE id = ?', id) as any;
const confirm = (who: string, card: { id: number; key: string }, body: Record<string, unknown> = {}) =>
  h.call('POST', `/api/ai/actions/${card.id}/confirm`, who, { key: card.key, via: 'tap', ...body });

/** A model reply that waits until the test opens the gate, so the test can act while a step is under way. */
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

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  commands = await import('../server/services/aiExec/commands.ts');
  jobs = await import('../server/services/aiExec/jobs.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('closer', 'closing_manager');
  await h.addUser('temp', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.closer, h.ids.rep);
});
after(() => { providers.setTestProviders({}); h.stop(); });
beforeEach(async () => {
  await jobs.aiJobsTick();
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  h.db.run(`UPDATE ai_pending_actions SET status = 'cancelled' WHERE status IN ('pending','awaiting_approval')`);
  // Job ids are reused once the rows are deleted: old cards must not point at a new job.
  h.db.run('UPDATE ai_pending_actions SET job_id = NULL');
  h.db.run('DELETE FROM ai_jobs');
  h.db.run('DELETE FROM ai_commands');
  h.db.run(`UPDATE leads SET temperature = 'Cold' WHERE owner_id = ?`, h.ids.rep);
});

// ---------- A run from start to finish ----------
test('a look-up and AI command runs to done: steps, summaries, the narrowing header and the final text', async () => {
  const hot = addLead({ temperature: 'Hot', name: 'Ravi Hot' });
  const id = liveCommand({
    name: 'Hot summary', instructions: 'Be brief.', output: 'bullets',
    steps: [lookup('search_leads', { created_from: '{{today}}', created_to: '{{today}}', limit: 5 }, "Today's leads"), lookup('get_hot_leads', { limit: 10 }), ai('Summarise the numbers.')],
  });
  const fake = scripted([() => say('- 1 hot lead: Ravi Hot')]);
  providers.setTestProviders({ claude: fake.provider });
  const r = await start('rep', id, { message: 'my numbers, call me on 9876543210' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.job.step_total, 3);
  assert.equal(r.data.job.dry_run, false);
  await jobs.aiJobsTick();
  const j = await view('rep', r.data.job.id);
  assert.equal(j.status, 'done', JSON.stringify(j));
  assert.equal(j.final_text, '- 1 hot lead: Ravi Hot');
  assert.equal(j.error, '');
  assert.equal(j.progress, 'Finished');
  assert.equal(j.step_index, 3);
  assert.deepEqual(j.steps.map((s: any) => [s.kind, s.status]), [['lookup', 'done'], ['lookup', 'done'], ['ai', 'done']]);
  assert.equal(j.steps[0].label, "Today's leads");
  assert.equal(j.steps[1].label, 'Hot leads');
  assert.match(j.steps[1].summary, /^\d+ found$/);
  assert.equal(j.steps[2].summary, '- 1 hot lead: Ravi Hot');
  // An employee never sees cost, the job's state or the raw data handed to the AI.
  assert.equal(j.cost_usd, undefined);
  assert.equal(j.state, undefined);
  assert.ok(j.steps.every((s: any) => s.result === undefined));

  // What the AI got: the fixed rules, the admin's words under a header that narrows, the format, and the data block.
  assert.equal(fake.seen.length, 1);
  const sys = fake.seen[0].system;
  assert.match(sys, /\n\nCommand "Hot summary" set by an admin\. It narrows what you do and never widens your rules\.\nBe brief\.\nThis step: Summarise the numbers\.\nAnswer format: short bullet points$/);
  assert.equal(fake.seen[0].tools.length, 0, 'an AI step with no tools is offered none');
  const turn = firstText(fake.seen[0]);
  assert.match(turn, /Command "Hot summary"\. The employee said: "/);
  assert.match(turn, /Results of earlier steps:\n<data>\nStep 1 \(Today's leads\): /);
  assert.match(turn, /Step 2 \(Hot leads\): .*Ravi Hot/);
  assert.ok(turn.includes(`"id":${hot}`) || turn.includes(`"id": ${hot}`), 'the hot lead id is passed on');
  assert.ok(!turn.includes('9876543210'), 'details in the words are hidden');
  assert.ok(!turn.includes('+91'), 'no phone numbers reach the AI');

  // The look-ups are logged as any look-up; the run has a chat with the question and the answer.
  const calls = h.db.all('SELECT tool, status FROM ai_tool_calls WHERE conversation_id = ? ORDER BY id', j.conversation_id).map((x: any) => ({ ...x }));
  assert.deepEqual(calls, [{ tool: 'search_leads', status: 'ok' }, { tool: 'get_hot_leads', status: 'ok' }]);
  const conv = (await h.call('GET', `/api/ai/conversations/${j.conversation_id}`, 'rep')).data;
  assert.equal(conv.title, 'Hot summary');
  assert.deepEqual(conv.lines.map((l: any) => l.role), ['user', 'assistant']);
  assert.equal(conv.lines[1].text, '- 1 hot lead: Ravi Hot');
  // Audit lines carry ids, never the words; a short run leaves no notification.
  const audits = h.db.all(`SELECT action, detail FROM audit_log WHERE entity = 'ai_job' AND entity_id = ? ORDER BY id`, String(j.id)) as any[];
  assert.deepEqual(audits.map((a) => a.action), ['ai.job.start', 'ai.job.done']);
  assert.ok(audits.every((a) => !a.detail.includes('numbers')));
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND link IN ('/ai-center#commands', '/')`, h.ids.rep).n, 0);
  // The person's own list of runs.
  const mine = await h.call('GET', '/api/ai/jobs', 'rep');
  assert.deepEqual(mine.data.jobs.map((x: any) => x.id), [j.id]);
});

test('a run is private: someone else gets 404, the admin list shows who ran it and the cost', async () => {
  const id = liveCommand({ steps: [ai('Answer.')] });
  providers.setTestProviders({ claude: scripted([() => say('ok')]).provider });
  const j = await runJob('rep', id);
  assert.equal((await h.call('GET', `/api/ai/jobs/${j.id}`, 'closer')).status, 404);
  assert.equal((await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'closer')).status, 404);
  assert.equal((await h.call('GET', `/api/ai/jobs/${j.id}`, 'admin')).status, 404, 'even an admin uses the admin list');
  const all = await h.call('GET', '/api/ai/jobs/all', 'admin');
  const mine = all.data.jobs.find((x: any) => x.id === j.id);
  assert.equal(mine.user_name, 'rep');
  assert.ok(mine.cost_usd > 0);
});

test('a message with a command phrase starts a job in converse; usage is counted as cmd:<id> and fast uses the fast model', async () => {
  const id = liveCommand({ name: 'Morning', triggers: ['good morning crm'], model: 'fast', steps: [lookup('get_hot_leads'), ai('Summarise.')] });
  enable({ fast_model: 'claude-haiku-5-5' }, []);
  const fake = scripted([() => say('Morning summary')]);
  providers.setTestProviders({ claude: fake.provider });
  const r = await h.call('POST', '/api/ai/converse', 'rep', { message: 'Good morning, CRM! for Pune' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.deepEqual(Object.keys(r.data).sort(), ['conversation_id', 'cost_usd', 'job', 'model', 'provider', 'text', 'tools']);
  assert.equal(r.data.provider, 'crm');
  assert.equal(r.data.text, '');
  assert.equal(r.data.cost_usd, 0);
  assert.equal(r.data.job.command_id, id);
  assert.equal(r.data.job.conversation_id, r.data.conversation_id);
  await jobs.aiJobsTick();
  const j = await view('rep', r.data.job.id);
  assert.equal(j.status, 'done');
  assert.equal(j.final_text, 'Morning summary');
  assert.equal(fake.seen[0].model, 'claude-haiku-5-5');
  assert.match(firstText(fake.seen[0]), /The employee said: "Good morning, CRM! for Pune"/);
  const used = h.db.all('SELECT purpose, model FROM ai_usage').map((x: any) => ({ ...x }));
  assert.deepEqual(used, [{ purpose: `cmd:${id}`, model: 'claude-opus-5-5' }]);
  // The question went to the command, not to chat: no 'converse' usage.
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_usage WHERE purpose = 'converse'`).n, 0);

  // model 'main' uses the main model even when a fast one is set.
  const main = liveCommand({ name: 'Main one', triggers: ['main model please'], steps: [ai('Answer.')] });
  const fake2 = scripted([() => say('ok')]);
  providers.setTestProviders({ claude: fake2.provider });
  await runJob('rep', main);
  assert.notEqual(fake2.seen[0].model, 'claude-haiku-5-5');
});

test('a spoken question with a command phrase starts the same job, with the spoken answer format', async () => {
  const id = liveCommand({ name: 'Spoken', triggers: ['read my day'], output: 'spoken', steps: [ai('Say it.')] });
  const fake = scripted([() => say('Two calls today.')]);
  providers.setTestProviders({ claude: fake.provider });
  const r = await h.call('POST', '/api/ai/converse', 'rep', { message: 'Read my day.', voice: true, lang: 'en' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.job.command_id, id);
  await jobs.aiJobsTick();
  assert.equal((await view('rep', r.data.job.id)).final_text, 'Two calls today.');
  assert.match(fake.seen[0].system, /Answer format: 2-3 plain sentences to be read aloud, no lists, no ids$/);
});

test('chat with no command phrase is unchanged', async () => {
  // Before any command exists.
  let fake = scripted([() => say('hi')]);
  providers.setTestProviders({ claude: fake.provider });
  const before = await h.call('POST', '/api/ai/converse', 'rep', { message: 'good morning team' });
  const beforeReq = fake.seen[0];
  // With a live command whose phrase is close but not a match.
  liveCommand({ name: 'Morning', triggers: ['good morning crm'], steps: [ai('Summarise.')] });
  fake = scripted([() => say('hi')]);
  providers.setTestProviders({ claude: fake.provider });
  const after = await h.call('POST', '/api/ai/converse', 'rep', { message: 'good morning team' });
  assert.equal(after.status, 200);
  assert.deepEqual(Object.keys(after.data).sort(), Object.keys(before.data).sort());
  assert.equal(after.data.job, undefined);
  assert.equal(after.data.text, 'hi');
  assert.notEqual(after.data.provider, 'crm');
  assert.equal(fake.seen[0].system, beforeReq.system, 'the same system prompt');
  assert.deepEqual(fake.seen[0].tools.map((t) => t.name), beforeReq.tools.map((t) => t.name), 'the same tools');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_jobs').n, 0);
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_usage WHERE purpose = 'converse'`).n, 2);
});

// ---------- Permissions per step ----------
test('a look-up the role may not use is skipped, and the run goes on', async () => {
  const id = liveCommand({ steps: [lookup('get_hot_leads'), lookup('get_bookings', { from: '{{yesterday}}', to: '{{today}}', limit: 10 }, 'Bookings'), ai('Summarise.')] });
  let fake = scripted([() => say('Summary for the telecaller')]);
  providers.setTestProviders({ claude: fake.provider });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'done', JSON.stringify(j));
  assert.equal(j.steps[1].status, 'skipped');
  assert.match(j.steps[1].summary, /^Skipped: /);
  assert.match(firstText(fake.seen[0]), /Step 2 \(Bookings\): Skipped: /);
  assert.equal(h.db.get(`SELECT status FROM ai_tool_calls WHERE tool = 'get_bookings' ORDER BY id DESC LIMIT 1`).status, 'denied');
  // A closing manager may see bookings: the same step runs.
  fake = scripted([() => say('Summary for the closer')]);
  providers.setTestProviders({ claude: fake.provider });
  const c = await runJob('closer', id);
  assert.equal(c.status, 'done');
  assert.equal(c.steps[1].status, 'done', JSON.stringify(c.steps));
});

test('look-up settings that no longer fit the tool fail the run (an admin must fix the command)', async () => {
  const id = liveCommand({ name: 'Broken', triggers: ['broken one'], description: '', instructions: '', roles: [], output: 'short', approval: 'employee', model: 'main', max_tool_calls: 4, max_changes: 0, max_minutes: 5,
    steps: [lookup('get_hot_leads', { limit: 'lots' }), ai('Answer.')] }, true);
  const fake = scripted([() => say('never')]);
  providers.setTestProviders({ claude: fake.provider });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'failed');
  assert.match(j.error, /^Step 1: the look-up settings are not valid/);
  assert.equal(fake.seen.length, 0);
});

test('a tool outside the command is refused even if the model calls it; tools the person may not use are not offered', async () => {
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ steps: [ai('Look at hot leads.', ['get_hot_leads', 'get_bookings'])] });
  const fake = scripted([() => callTool('get_lead_details', { lead_id: lead }), () => say('done')]);
  providers.setTestProviders({ claude: fake.provider });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'done');
  assert.deepEqual(fake.seen[0].tools.map((t) => t.name), ['get_hot_leads'], 'bookings are not for a telecaller');
  const [res] = lastToolResult(fake.seen[1]);
  assert.equal(res.isError, true);
  assert.equal(res.content, 'This tool is not part of this command.');
  const log = h.db.get(`SELECT status, error FROM ai_tool_calls WHERE tool = 'get_lead_details' ORDER BY id DESC LIMIT 1`) as any;
  assert.deepEqual({ ...log }, { status: 'denied', error: 'This tool is not part of this command.' });
});

test('change tools are not offered when the command may make no changes (checked again at run time)', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  // Stored as if an older check had let it through: a change tool with max_changes 0.
  const id = liveCommand({ name: 'Raw', triggers: ['raw command'], description: '', instructions: '', roles: [], output: 'short', approval: 'employee', model: 'main', max_tool_calls: 4, max_changes: 0, max_minutes: 5,
    steps: [lookup('get_hot_leads'), ai('Follow up.', ['create_followup', 'get_hot_leads'])] }, true);
  const fake = scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) }), () => say('no change')]);
  providers.setTestProviders({ claude: fake.provider });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'done');
  assert.deepEqual(fake.seen[0].tools.map((t) => t.name), ['get_hot_leads']);
  assert.match(lastToolResult(fake.seen[1])[0].content, /may not make more changes/);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_pending_actions WHERE job_id = ?', j.id).n, 0);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0);
});

// ---------- Changes: the card and the employee's Yes ----------
test('a change makes a card with the job id; the job waits, the Yes runs it, and the job goes on with the CRM outcome', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot', name: 'Seen Lead' });
  const id = liveCommand({
    name: 'Hot follow up', max_changes: 1,
    steps: [lookup('get_hot_leads'), ai('Make a follow-up for the top hot lead.', ['create_followup']), ai('Say what happened.', ['create_followup', 'get_hot_leads'])],
  });
  const fake = scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) }), () => say('All set for tomorrow.')]);
  providers.setTestProviders({ claude: fake.provider });
  let j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm', JSON.stringify(j));
  assert.equal(fake.seen.length, 1, 'the loop stops at the card');
  assert.match(j.progress, /^Step 2 of 3: waiting for your Yes$/);
  assert.match(j.steps[1].summary, /^Prepared a change: Create a "Call back" follow-up for Seen Lead/);
  assert.equal(j.steps[1].status, 'running');
  const card = j.action;
  assert.equal(card.status, 'pending');
  assert.equal(card.needs_approval, false);
  const row = cardRow(card.id);
  assert.equal(row.job_id, j.id);
  assert.equal(row.force_approval, 0);
  assert.equal(row.conversation_id, j.conversation_id);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0, 'nothing changed before the Yes');
  // Waiting on a card: the runner leaves it alone.
  await jobs.aiJobsTick();
  assert.equal((await view('rep', j.id)).status, 'awaiting_confirm');

  const yes = await confirm('rep', card);
  assert.equal(yes.status, 200, JSON.stringify(yes.data));
  assert.equal(yes.data.action.status, 'done');
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'done', JSON.stringify(j));
  assert.equal(j.final_text, 'All set for tomorrow.');
  assert.equal(j.steps[1].status, 'done');
  assert.equal(j.steps[1].summary, yes.data.action.outcome, 'the step shows the CRM own outcome');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 1);
  // The last step saw the outcome, and was not offered a second change (max 1 per run).
  assert.equal(fake.seen.length, 2);
  assert.ok(firstText(fake.seen[1]).includes(yes.data.action.outcome));
  assert.deepEqual(fake.seen[1].tools.map((t) => t.name), ['get_hot_leads']);
  assert.equal(JSON.parse(jobRow(j.id).state).changes, 1);
  const lines = (await h.call('GET', `/api/ai/conversations/${j.conversation_id}`, 'rep')).data.lines.map((l: any) => l.text);
  assert.ok(lines.includes(yes.data.action.outcome));
  assert.equal(lines[lines.length - 1], 'All set for tomorrow.');
});

test('a change in the last step: the job final text is the CRM own outcome', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup'])] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'WhatsApp', due_at: istDay(2) }), () => say('should not be used')]).provider });
  let j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm');
  const yes = await confirm('rep', j.action);
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'done');
  assert.equal(j.final_text, yes.data.action.outcome);
  assert.match(j.final_text, /^Done/);
});

test('a card cancelled or expired: the job is cancelled and nothing changes', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup']), ai('Report.')] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) })]).provider });
  let j = await runJob('rep', id);
  const no = await h.call('POST', `/api/ai/actions/${j.action.id}/cancel`, 'rep', { key: j.action.key });
  assert.equal(no.status, 200, JSON.stringify(no.data));
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'cancelled');
  assert.match(j.error, /^The change was not made: /);
  assert.equal(j.steps[1].status, 'skipped');
  assert.equal(j.steps[2].status, 'waiting');

  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(3) })]).provider });
  j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm');
  h.db.run(`UPDATE ai_pending_actions SET expires_at = datetime('now','-1 minute') WHERE id = ?`, j.action.id);
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'cancelled');
  assert.equal(cardRow(j.action.id).status, 'expired');
  assert.match(j.error, /^The change was not made: /);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0);
});

test('a card that fails at the Yes fails the job with the CRM own words', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup']), ai('Report.')] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) })]).provider });
  let j = await runJob('rep', id);
  // The lead goes to someone else before the Yes: Release C re-checks and refuses.
  h.db.run('UPDATE leads SET owner_id = ? WHERE id = ?', h.ids.temp, lead);
  const yes = await confirm('rep', j.action);
  assert.notEqual(yes.data.action?.status, 'done', JSON.stringify(yes.data));
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.ok(['failed', 'cancelled'].includes(j.status), j.status);
  assert.notEqual(j.error, '');
  assert.equal(j.final_text, '');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0);
});

test('"admin must approve": a non-admin Yes goes to awaiting_approval; approve lets the job go on, reject cancels it', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ approval: 'admin', max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup']), ai('Report.')] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) }), () => say('Approved and done.')]).provider });
  let j = await runJob('rep', id);
  assert.equal(j.action.needs_approval, true);
  assert.equal(j.action.risk, 'normal', 'not high risk: no typed count needed');
  assert.equal(cardRow(j.action.id).force_approval, 1);
  const yes = await confirm('rep', j.action);
  assert.equal(yes.status, 200, JSON.stringify(yes.data));
  assert.equal(yes.data.action.status, 'awaiting_approval');
  await jobs.aiJobsTick();
  assert.equal((await view('rep', j.id)).status, 'awaiting_confirm');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0);
  const ok = await h.call('POST', `/api/ai/approvals/${j.action.id}/approve`, 'admin', {});
  assert.equal(ok.data.action.status, 'done', JSON.stringify(ok.data));
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'done');
  assert.equal(j.final_text, 'Approved and done.');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 1);

  // Rejected by the admin: the job is cancelled.
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'WhatsApp', due_at: istDay(4) })]).provider });
  j = await runJob('rep', id);
  await confirm('rep', j.action);
  const no = await h.call('POST', `/api/ai/approvals/${j.action.id}/reject`, 'admin', { note: 'not now' });
  assert.equal(no.status, 200, JSON.stringify(no.data));
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'cancelled');
  assert.match(j.error, /^The change was not made/);
});

test('stopping a job that waits for a card cancels the card', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup'])] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) })]).provider });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm');
  const stop = await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'rep');
  assert.equal(stop.status, 200);
  assert.equal(stop.data.job.status, 'cancelled');
  assert.equal(stop.data.job.error, 'Stopped. Nothing more was done.');
  assert.equal(stop.data.job.action.status, 'cancelled');
  assert.equal(cardRow(j.action.id).status, 'cancelled');
  // The card can no longer be confirmed.
  assert.equal((await confirm('rep', j.action)).status, 409);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'ai.job.cancelled' AND entity_id = ?`, String(j.id)));
});

// ---------- Checks between steps ----------
/** Starts a 3-step job whose first AI step waits on a gate; returns once the AI has been called. */
async function gatedJob(who: string, d: Record<string, unknown> = {}) {
  const g = gate();
  const fake = scripted([async () => { await g.wait; return say('first step'); }, () => say('second step')]);
  providers.setTestProviders({ claude: fake.provider });
  const id = liveCommand({ steps: [ai('First.'), lookup('get_hot_leads', {}, 'Hot leads'), ai('Second.', ['get_hot_leads'])], ...d });
  const r = await start(who, id);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  await waitFor(() => fake.seen.length === 1, 'the first AI call');
  return { id, jobId: r.data.job.id as number, fake, open: g.open, conversationId: r.data.job.conversation_id as number };
}

test('Stop between steps: the step under way finishes, nothing after it runs', async () => {
  const g = await gatedJob('rep');
  const stop = await h.call('POST', `/api/ai/jobs/${g.jobId}/cancel`, 'rep');
  assert.equal(stop.data.job.status, 'running', 'a step under way is not cut off');
  g.open();
  await jobs.aiJobsTick();
  const j = await view('rep', g.jobId);
  assert.equal(j.status, 'cancelled');
  assert.equal(j.error, 'Stopped. Nothing more was done.');
  assert.equal(j.steps[0].status, 'done');
  assert.equal(j.steps[1].status, 'waiting');
  assert.equal(g.fake.seen.length, 1);
});

test('a command switched off mid-run fails at the next step', async () => {
  const g = await gatedJob('rep');
  assert.equal((await h.call('POST', `/api/ai/commands/${g.id}/disable`, 'admin')).status, 200);
  g.open();
  await jobs.aiJobsTick();
  const j = await view('rep', g.jobId);
  assert.equal(j.status, 'failed');
  assert.equal(j.error, 'This command was changed or switched off by an admin.');
  assert.equal(g.fake.seen.length, 1);
});

test('a command republished mid-run fails at the next step (a run never mixes versions)', async () => {
  const g = await gatedJob('rep');
  h.db.run('UPDATE ai_commands SET version = 2, published_version = 2, tested_version = 2 WHERE id = ?', g.id);
  g.open();
  await jobs.aiJobsTick();
  const j = await view('rep', g.jobId);
  assert.equal(j.status, 'failed');
  assert.equal(j.error, 'This command was changed or switched off by an admin.');
});

test('a person switched off mid-run: the job fails', async () => {
  const g = await gatedJob('temp');
  h.db.run(`UPDATE users SET status = 'inactive' WHERE id = ?`, h.ids.temp);
  try {
    g.open();
    await jobs.aiJobsTick();
    const j = jobRow(g.jobId);
    assert.equal(j.status, 'failed');
    assert.equal(j.error, 'You can no longer use the AI.');
    assert.equal(g.fake.seen.length, 1);
  } finally {
    h.db.run(`UPDATE users SET status = 'active' WHERE id = ?`, h.ids.temp);
  }
});

test('ai.use taken away mid-run: the job fails', async () => {
  const g = await gatedJob('temp');
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'ai.use', 0)`, h.ids.temp);
  try {
    g.open();
    await jobs.aiJobsTick();
    assert.equal(jobRow(g.jobId).error, 'You can no longer use the AI.');
  } finally {
    h.db.run(`DELETE FROM user_permissions WHERE user_id = ? AND action = 'ai.use'`, h.ids.temp);
  }
});

test('a tool switched off mid-run: its look-up is skipped and the AI is not offered it', async () => {
  addLead({ temperature: 'Hot' });
  const g = await gatedJob('rep');
  h.db.setSetting('ai_exec', { tools: { get_hot_leads: { enabled: false, roles: [] } } });
  g.open();
  await jobs.aiJobsTick();
  const j = await view('rep', g.jobId);
  assert.equal(j.status, 'done', JSON.stringify(j));
  assert.equal(j.steps[1].status, 'skipped');
  assert.match(j.steps[1].summary, /^Skipped: /);
  assert.equal(g.fake.seen[1].tools.length, 0);
  assert.equal(j.final_text, 'second step');
});

test('commands switched off in the AI Command Center mid-run: the job fails', async () => {
  const g = await gatedJob('rep');
  h.db.setSetting('ai_exec', { commands_enabled: false });
  g.open();
  await jobs.aiJobsTick();
  assert.equal(jobRow(g.jobId).error, 'Custom commands are switched off.');
});

test('the time limit stops a run before its next step', async () => {
  const g = await gatedJob('rep', { max_minutes: 1 });
  h.db.run(`UPDATE ai_jobs SET started_at = datetime('now', '-5 minutes') WHERE id = ?`, g.jobId);
  g.open();
  await jobs.aiJobsTick();
  const j = await view('rep', g.jobId);
  assert.equal(j.status, 'failed');
  assert.equal(j.error, 'This took too long and was stopped.');
  assert.equal(g.fake.seen.length, 1);
  // It ran "longer than 30 seconds": a notification without customer details. An employee's link is the home page
  // (the AI Command Center is for admins); the text says to open the assistant.
  const n = h.db.get(`SELECT title, body, link FROM notifications WHERE user_id = ? ORDER BY id DESC LIMIT 1`, h.ids.rep) as any;
  assert.equal(n.title, 'Test command failed');
  assert.equal(n.link, '/');
});

test('the budget is checked before every step', async () => {
  // One AI call costs about $0.008 at the default price.
  h.db.setSetting('ai_exec', { user_daily_budget_usd: 0.005 });
  const id = liveCommand({ steps: [ai('First.'), ai('Second.')] });
  const fake = scripted([() => say('first'), () => say('second')]);
  providers.setTestProviders({ claude: fake.provider });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'failed');
  assert.equal(j.error, 'You have reached your AI limit for today.');
  assert.equal(fake.seen.length, 1);
  assert.equal(j.steps[0].status, 'done');
  const again = await start('rep', id);
  assert.equal(again.status, 429);
  assert.equal(errorOf(again), 'You have reached your AI limit for today.');
});

// ---------- Limits on starting ----------
test('one active job per person', async () => {
  const g = await gatedJob('rep');
  const second = liveCommand({ triggers: ['second command here'], steps: [ai('Answer.')] });
  const r = await start('rep', second);
  assert.equal(r.status, 409);
  assert.equal(errorOf(r), 'A command is already running. Stop it or wait for it to finish.');
  const viaChat = await h.call('POST', '/api/ai/converse', 'rep', { message: 'second command here' });
  assert.equal(viaChat.status, 409);
  // Someone else is not held up.
  providers.setTestProviders({ claude: scripted([() => say('closer ok')]).provider });
  // (the gated fake is replaced, so open the gate first to let the rep's job finish with its own reply)
  g.open();
  const other = await start('closer', second);
  assert.equal(other.status, 200, JSON.stringify(other.data));
  await jobs.aiJobsTick();
  assert.equal(jobRow(g.jobId).status, 'done');
});

test('a chat question into a conversation with a running command gets 409', async () => {
  const g = await gatedJob('rep');
  providers.setTestProviders({ claude: scripted([() => say('should not answer')]).provider });
  const r = await h.call('POST', '/api/ai/converse', 'rep', { message: 'what about tomorrow?', conversation_id: g.conversationId });
  assert.equal(r.status, 409);
  assert.equal(errorOf(r), 'A command is still running in this chat. Wait for it or stop it.');
  g.open();
  await jobs.aiJobsTick();
  // Finished: the chat works again in that conversation.
  const ok = await h.call('POST', '/api/ai/converse', 'rep', { message: 'what about tomorrow?', conversation_id: g.conversationId });
  assert.equal(ok.status, 200, JSON.stringify(ok.data));
});

test('runs per person per day', async () => {
  h.db.setSetting('ai_exec', { jobs_per_user_day: 2 });
  const id = liveCommand({ steps: [ai('Answer.')] });
  providers.setTestProviders({ claude: scripted([() => say('ok')]).provider });
  assert.equal((await runJob('rep', id)).status, 'done');
  assert.equal((await runJob('rep', id)).status, 'done');
  const third = await start('rep', id);
  assert.equal(third.status, 429);
  assert.equal(errorOf(third), "You have reached today's limit of command runs.");
  // 0 means no limit.
  h.db.setSetting('ai_exec', { jobs_per_user_day: 0 });
  assert.equal((await runJob('rep', id)).status, 'done');
});

// ---------- Test runs ----------
test('a test run makes no card, stores the preview, runs as the admin with no chat, and marks the version tested', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const c = await h.call('POST', '/api/ai/commands', 'admin', {
    def: { name: 'Dry follow up', triggers: ['dry follow up'], max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup']), ai('Report.')] },
  });
  assert.equal(c.status, 200, JSON.stringify(c.data));
  const id = c.data.command.id;
  const conversations = h.db.get('SELECT COUNT(*) n FROM ai_conversations').n;
  const fake = scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) }), () => say('Would make it'), () => say('Report written')]);
  providers.setTestProviders({ claude: fake.provider });
  const t = await h.call('POST', `/api/ai/commands/${id}/test`, 'admin', { message: 'try it' });
  assert.equal(t.status, 200, JSON.stringify(t.data));
  assert.equal(t.data.job.dry_run, true);
  assert.equal(t.data.job.conversation_id, null);
  await jobs.aiJobsTick();
  const j = await view('admin', t.data.job.id);
  assert.equal(j.status, 'done', JSON.stringify(j));
  assert.equal(j.final_text, 'Report written');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_pending_actions WHERE job_id = ?', j.id).n, 0);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM tasks WHERE lead_id = ?', lead).n, 0);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_conversations').n, conversations, 'a test run gets no chat');
  const result = JSON.parse(lastToolResult(fake.seen[1])[0].content);
  assert.equal(result.status, 'test_run_not_proposed');
  const preview = j.steps[1].preview;
  assert.equal(preview.tool, 'create_followup');
  assert.match(preview.summary, /Create a "Call back" follow-up/);
  assert.equal(preview.count, 1);
  assert.equal(preview.risk, 'normal');
  assert.equal(preview.needs_reason, false);
  assert.ok(Array.isArray(preview.records) && Array.isArray(preview.warnings));
  assert.equal(typeof j.steps[0].result, 'string', 'the admin sees what each step handed on');
  assert.ok(j.cost_usd > 0);
  // The second AI step was not offered a second change (max 1, the preview counted).
  assert.deepEqual(fake.seen[2].tools.map((t) => t.name), []);
  assert.equal(commands.commandRow(id).tested_version, 1);
  assert.deepEqual(h.db.all('SELECT DISTINCT purpose FROM ai_usage').map((x: any) => x.purpose), [`cmd_test:${id}`]);
  assert.equal((await h.call('POST', `/api/ai/commands/${id}/publish`, 'admin')).status, 200);
});

// ---------- Provenance ----------
test('provenance across steps: a lead seen in a look-up can be the target; an invented id is refused', async () => {
  enable();
  const seen = addLead({ temperature: 'Hot' });
  const unseen = addLead({ temperature: 'Cold' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Follow up.', ['create_followup'])] });
  // Invented: not in any step, not in the employee's words.
  let fake = scripted([() => callTool('create_followup', { lead_id: unseen, type: 'Call back', due_at: istDay(1) }), () => say('Could not')]);
  providers.setTestProviders({ claude: fake.provider });
  let j = await runJob('rep', id);
  assert.equal(j.status, 'done');
  assert.match(lastToolResult(fake.seen[1])[0].content, /Tell me which lead you mean/);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_pending_actions WHERE job_id = ?', j.id).n, 0);
  // Named by the employee in their words: allowed.
  fake = scripted([() => callTool('create_followup', { lead_id: unseen, type: 'Call back', due_at: istDay(1) })]);
  providers.setTestProviders({ claude: fake.provider });
  j = await runJob('rep', id, { message: `follow up lead #${unseen}` });
  assert.equal(j.status, 'awaiting_confirm', JSON.stringify(j));
  await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'rep');
  // Seen in the look-up step: allowed.
  fake = scripted([() => callTool('create_followup', { lead_id: seen, type: 'Call back', due_at: istDay(1) })]);
  providers.setTestProviders({ claude: fake.provider });
  j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm', JSON.stringify(j));
  assert.ok(JSON.parse(jobRow(j.id).state).seen.leads.includes(seen), 'the seen ids are kept with the job');
});

// ---------- Sweep ----------
test('sweep: stale running jobs go back in the queue, old queued ones fail, old finished ones are deleted', () => {
  const ins = (status: string, extra: string, ...p: unknown[]) =>
    h.db.run(`INSERT INTO ai_jobs(user_id, status, heartbeat_at, updated_at, finished_at) VALUES(?, ?, ${extra})`, h.ids.temp, status, ...p).id as number;
  const stale = ins('running', `datetime('now','-10 minutes'), datetime('now','-10 minutes'), NULL`);
  const fresh = ins('running', `datetime('now'), datetime('now'), NULL`);
  const oldQueued = ins('queued', `NULL, datetime('now','-40 minutes'), NULL`);
  const newQueued = ins('queued', `NULL, datetime('now'), NULL`);
  const oldDone = ins('done', `NULL, datetime('now','-400 days'), datetime('now','-400 days')`);
  const newDone = ins('done', `NULL, datetime('now'), datetime('now')`);
  const out = jobs.sweepAiJobs();
  assert.equal(out.requeued, 1);
  assert.equal(out.expired, 1);
  assert.equal(out.deleted, 1);
  assert.equal(jobRow(stale).status, 'queued');
  assert.equal(jobRow(fresh).status, 'running');
  assert.equal(jobRow(oldQueued).status, 'failed');
  assert.equal(jobRow(oldQueued).error, 'Could not start in time.');
  assert.equal(jobRow(newQueued).status, 'queued');
  assert.equal(jobRow(oldDone), undefined);
  assert.ok(jobRow(newDone));
  h.db.run('DELETE FROM ai_jobs');
});

// ---------- Review fixes ----------
test('Stop after the card was decided but before the runner went on: the CRM outcome is kept (done card, not the last step)', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup']), ai('Report.')] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) }), () => say('should not run')]).provider });
  let j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm');
  // The Yes went through, but the runner has not reached this job yet (it was busy with someone else's run).
  h.db.run(`UPDATE ai_pending_actions SET status = 'done', outcome = 'Done. Follow-up made for tomorrow.' WHERE id = ?`, j.action.id);
  const stop = await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'rep');
  assert.equal(stop.status, 200, JSON.stringify(stop.data));
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'cancelled', JSON.stringify(j));
  assert.equal(j.error, 'Stopped after the change. Done. Follow-up made for tomorrow.');
  assert.equal(j.steps[1].status, 'done');
  assert.equal(j.steps[1].summary, 'Done. Follow-up made for tomorrow.');
  assert.equal(j.steps[2].status, 'waiting');
  assert.equal(JSON.parse(jobRow(j.id).state).changes, 1);
});

test('Stop after the card of the last step was decided: the job ends done with the CRM outcome; a failed card fails it', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup'])] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) })]).provider });
  let j = await runJob('rep', id);
  h.db.run(`UPDATE ai_pending_actions SET status = 'done', outcome = 'Done. Follow-up made.' WHERE id = ?`, j.action.id);
  await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'rep');
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'done', JSON.stringify(j));
  assert.equal(j.final_text, 'Done. Follow-up made.');
  assert.equal(j.steps[1].status, 'done');

  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'WhatsApp', due_at: istDay(2) })]).provider });
  j = await runJob('rep', id);
  assert.equal(j.status, 'awaiting_confirm');
  h.db.run(`UPDATE ai_pending_actions SET status = 'failed', outcome = 'Could not make the follow-up: the lead moved.' WHERE id = ?`, j.action.id);
  await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'rep');
  await jobs.aiJobsTick();
  j = await view('rep', j.id);
  assert.equal(j.status, 'failed', JSON.stringify(j));
  assert.equal(j.error, 'Could not make the follow-up: the lead moved.');
  assert.equal(j.steps[1].status, 'failed');
});

test('Stop on a waiting card closes its step: no step stays "running" in a stopped run', async () => {
  enable();
  const lead = addLead({ temperature: 'Hot' });
  const id = liveCommand({ max_changes: 1, steps: [lookup('get_hot_leads'), ai('Make a follow-up.', ['create_followup']), ai('Report.')] });
  providers.setTestProviders({ claude: scripted([() => callTool('create_followup', { lead_id: lead, type: 'Call back', due_at: istDay(1) })]).provider });
  const j = await runJob('rep', id);
  assert.equal(j.steps[1].status, 'running');
  const stop = await h.call('POST', `/api/ai/jobs/${j.id}/cancel`, 'rep');
  assert.equal(stop.data.job.status, 'cancelled');
  assert.equal(stop.data.job.steps[1].status, 'skipped');
  assert.equal(stop.data.job.steps[1].summary, 'Stopped');
  assert.equal(stop.data.job.steps[2].status, 'waiting');
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_job_steps WHERE job_id = ? AND status = 'running'`, j.id).n, 0);
});

test('Stop during an AI step: the step is closed, and the job cost counts the AI calls already made', async () => {
  const g = gate();
  const fake = scripted([async () => { await g.wait; return callTool('get_hot_leads', { limit: 5 }); }, () => say('should not be called')]);
  providers.setTestProviders({ claude: fake.provider });
  const id = liveCommand({ steps: [ai('First.', ['get_hot_leads']), ai('Second.')] });
  const r = await start('rep', id);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  await waitFor(() => fake.seen.length === 1, 'the first AI call');
  await h.call('POST', `/api/ai/jobs/${r.data.job.id}/cancel`, 'rep');
  g.open();
  await jobs.aiJobsTick();
  const row = jobRow(r.data.job.id);
  assert.equal(row.status, 'cancelled');
  assert.equal(fake.seen.length, 1, 'stopped before the next AI call');
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_job_steps WHERE job_id = ? AND status = 'running'`, row.id).n, 0);
  assert.equal(h.db.get('SELECT status FROM ai_job_steps WHERE job_id = ? AND idx = 0', row.id).status, 'skipped');
  const spent = h.db.get(`SELECT COALESCE(SUM(cost_usd), 0) c FROM ai_usage WHERE purpose = ?`, `cmd:${id}`).c;
  assert.ok(spent > 0);
  assert.ok(Math.abs(row.cost_usd - spent) < 1e-9, `job cost ${row.cost_usd} should be ${spent}`);
});

test('a provider failing after earlier rounds: the job fails and its cost still counts the calls made', async () => {
  const fake = scripted([() => callTool('get_hot_leads', { limit: 5 }), () => { throw new providers.ProviderError('The AI is busy.', false); }]);
  providers.setTestProviders({ claude: fake.provider });
  const id = liveCommand({ steps: [ai('First.', ['get_hot_leads'])] });
  const j = await runJob('rep', id);
  assert.equal(j.status, 'failed', JSON.stringify(j));
  assert.equal(j.steps[0].status, 'failed');
  const row = jobRow(j.id);
  const spent = h.db.get(`SELECT COALESCE(SUM(cost_usd), 0) c FROM ai_usage WHERE purpose = ?`, `cmd:${id}`).c;
  assert.ok(spent > 0);
  assert.ok(Math.abs(row.cost_usd - spent) < 1e-9, `job cost ${row.cost_usd} should be ${spent}`);
});
