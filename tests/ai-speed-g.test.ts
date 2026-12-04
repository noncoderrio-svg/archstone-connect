// AI executive, Release G (more server checks): which questions get the main model, the forced final answer never
// runs a look-up or a change and never follows a change card, the final answer gets its own time after the deadline,
// smaller results, the spoken-answer note, the reading-aloud limit, and the "today at a glance" counts for visits and
// follow-ups due today.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-speed-g');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let orchestrator: typeof import('../server/services/aiExec/orchestrator.ts');
let settings: typeof import('../server/services/aiExec/settings.ts');
let scrub: typeof import('../server/services/aiExec/scrub.ts');
let seed = 9400000000;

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
const firstTurn = (req: Req) => (req.turns[0] as { text: string }).text;
const ask = (who: string, body: Record<string, unknown>) => h.call('POST', '/api/ai/converse', who, body);
const toolCalls = () => h.db.get('SELECT COUNT(*) n FROM ai_tool_calls').n as number;
function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `Speed test ${seed}`, phone: `+91${seed++}`, source: 'Website', ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
/** India date (YYYY-MM-DD) and a UTC timestamp at 23:59 India time that day. */
const istDay = () => new Date(Date.now() + 330 * 60000).toISOString().slice(0, 10);
const istLateUtc = (day: string) => new Date(Date.parse(`${day}T23:59:00+05:30`)).toISOString().slice(0, 19).replace('T', ' ');

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  orchestrator = await import('../server/services/aiExec/orchestrator.ts');
  settings = await import('../server/services/aiExec/settings.ts');
  scrub = await import('../server/services/aiExec/scrub.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('other', 'telecaller');
});
after(() => { providers.setTestProviders({}); orchestrator.setQuestionDeadlineForTests(null); h.stop(); });
beforeEach(() => {
  routes.clearAiRateLimits();
  orchestrator.setQuestionDeadlineForTests(null);
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key IN ('ai_exec', 'ai_voice')`);
});

test('model routing: only planning and "why" questions go to the main model; everyday look-ups use the fast one', () => {
  const s = { ...settings.DEFAULT_EXEC, claude_model: 'claude-opus-5-5' };
  const fast = [
    'what should I do first today', 'show my hot leads', 'follow-ups due today', 'how many site visits this week',
    'bookings in Skyline Heights this month', 'who is Rahul Sharma', 'leads from Facebook yesterday', 'मेरे आज के फॉलो-अप',
    'whyte road leads', 'planned visits', // "why" and "plan" only as whole words
  ];
  const deep = [
    'Why are bookings down?', 'plan my week', 'compare Skyline and Green Valley', 'analyse the sources', 'analyze my team',
    'what strategy for cold leads', 'suggest who to call', 'recommend a project for Rahul', 'explain this drop',
  ];
  for (const q of fast) assert.equal(orchestrator.claudeModelFor(s, q), 'claude-sonnet-5-5', q);
  for (const q of deep) assert.equal(orchestrator.claudeModelFor(s, q), 'claude-opus-5-5', q);
});

test('the forced final answer cannot look anything up: a tool call in it is not run, and the next question still works', async () => {
  h.db.setSetting('ai_exec', { max_tool_calls: 1 });
  const seen = scripted((req, n) => (req.toolChoice === 'none' ? { ...callTool('get_hot_leads'), text: 'Here is what I have.' } : n === 0 ? callTool('get_my_targets') : say('x')));
  const before = toolCalls();
  const r = await ask('rep', { message: 'targets please' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(toolCalls() - before, 1, 'only the look-up before the limit ran');
  assert.equal(seen.at(-1)!.toolChoice, 'none');
  assert.deepEqual(r.data.tools.map((t: any) => t.name), ['get_my_targets']);
  const next = scripted(() => say('fine'));
  const again = await ask('rep', { message: 'and now?', conversation_id: r.data.conversation_id });
  assert.equal(again.status, 200, JSON.stringify(again.data));
  // Every stored tool call has its result right after it.
  next[0].turns.forEach((t, i) => {
    if (t.role === 'assistant' && t.calls.length) assert.equal(next[0].turns[i + 1]?.role, 'tool', `turn ${i}`);
  });
});

test('a change card at the look-up limit ends the answer: no forced final call that could claim it was done', async () => {
  h.db.setSetting('ai_exec', { max_tool_calls: 2, writes_enabled: true, tools: { update_lead_temperature: { enabled: true, roles: [] } } });
  const lead = addLead({ owner_id: h.ids.rep, temperature: 'Warm' });
  const seen = scripted((req, n) => {
    if (req.toolChoice === 'none') return say('Done, the lead is now Cold.');
    return n === 0 ? callTool('get_lead_details', { lead_id: lead }) : callTool('update_lead_temperature', { lead_id: lead, temperature: 'Cold' });
  });
  const r = await ask('rep', { message: `make lead ${lead} cold` });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.ok(r.data.action, `a card was prepared: ${JSON.stringify(r.data)}`);
  assert.ok(seen.every((q) => q.toolChoice !== 'none'), 'no final call after the card');
  assert.doesNotMatch(r.data.text, /Done/);
  assert.equal(h.db.get('SELECT temperature FROM leads WHERE id = ?', lead).temperature, 'Warm', 'nothing changed without a Yes');
});

test('after the deadline the final answer still gets its own time', async () => {
  orchestrator.setQuestionDeadlineForTests({ question: 150, final: 2000 });
  const seen = scripted(async (req, n) => {
    if (req.toolChoice === 'none') { await sleep(300); return say('Slow but complete.'); }
    if (n === 0) return callTool('get_my_targets');
    await sleep(5000, req.signal);
    return say('too late');
  });
  const r = await ask('rep', { message: 'slow final' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.text, 'Slow but complete.', 'the final call is not cut off by the question deadline');
  assert.equal(seen.at(-1)!.toolChoice, 'none');
  assert.ok(r.data.ms >= 300);
  assert.equal(r.data.model_label, 'Claude Sonnet');
});

test('smaller results: empty fields dropped (0 and false kept), long lists shortened under 6000 characters', () => {
  assert.deepEqual(scrub.forAi({ a: null, b: '', c: undefined, d: 0, e: false, f: 'x', g: { h: null, i: [] } }), { d: 0, e: false, f: 'x', g: { i: [] } });
  const big = { leads: Array.from({ length: 400 }, (_, i) => ({ id: i + 1, name: `Lead number ${i + 1}`, stage: 'Contacted', source: 'Website campaign' })) };
  const text = orchestrator.capResult(big);
  assert.ok(text.length <= 6000, `${text.length}`);
  const back = JSON.parse(text);
  assert.match(String(back.leads.at(-1)), /more not shown/, 'says how many were left out');
  assert.equal(orchestrator.capResult({ a: 1 }), '{"a":1}');
});

test('spoken answers: short, names not ids, and the language follows the words', () => {
  const note = orchestrator.voiceNote('en', 'my follow-ups today');
  assert.match(note, /Spoken question\./);
  assert.match(note, /1 to 4 short sentences/);
  assert.match(note, /say the names, leave out ids/);
  assert.match(orchestrator.voiceNote('mr', 'is pending'), /reply in English/);
  assert.doesNotMatch(orchestrator.voiceNote('mr', 'is pending'), /Reply in Marathi/);
  assert.match(orchestrator.voiceNote('mr', 'माझे फॉलो-अप'), /Reply in Marathi\./);
  assert.match(orchestrator.voiceNote('hi', 'मेरे फॉलो-अप'), /Reply in Hindi\./);
  // Numbers only: nothing to go by except the hint.
  assert.equal(orchestrator.replyLanguage('123', 'mr'), 'Reply in Marathi.');
  assert.equal(orchestrator.replyLanguage('123'), 'Reply in the language of the question.');
});

test('reading aloud: up to about 700 characters by default, whole sentences', async () => {
  const { speakable } = await import('../shared/voiceText.ts');
  const sentence = 'Rahul Sharma has a site visit at 2:30 PM today in Skyline Heights. ';
  const long = sentence.repeat(20);
  const out = speakable(long, { lang: 'en', names: true });
  assert.ok(out.length > 400, `longer than the old 400 limit (${out.length})`);
  assert.ok(out.length <= 720, `about 700 at most (${out.length})`);
  assert.doesNotMatch(out, /#\d/);
});

test('today at a glance also counts follow-ups due today and site visits today, for this person only', async () => {
  const project = h.db.run(`INSERT INTO projects(name) VALUES('Glance Towers')`).id;
  const mine = addLead({ owner_id: h.ids.rep });
  const theirs = addLead({ owner_id: h.ids.other });
  const today = istDay();
  const noon = istLateUtc(today); // later today, so not yet overdue
  h.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, 'Call', ?)`, mine, h.ids.rep, noon);
  h.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, 'Call', ?)`, theirs, h.ids.other, noon);
  h.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, 'Call', ?)`, theirs, h.ids.other, noon);
  h.db.run(`INSERT INTO site_visits(lead_id, project_id, scheduled_at, otp) VALUES(?, ?, ?, '1234')`, mine, project, noon);
  h.db.run(`INSERT INTO site_visits(lead_id, project_id, scheduled_at, otp) VALUES(?, ?, ?, '1234')`, theirs, project, noon);
  h.db.run(`INSERT INTO site_visits(lead_id, project_id, scheduled_at, otp) VALUES(?, ?, ?, '1234')`, theirs, project, noon);
  h.db.run(`INSERT INTO site_visits(lead_id, project_id, scheduled_at, otp) VALUES(?, ?, ?, '1234')`, theirs, project, noon);
  const count = (text: string, what: string) => Number(new RegExp(`(\\d+) ${what}`).exec(text)?.[1] ?? NaN);

  const seen = scripted(() => say('ok'));
  assert.equal((await ask('rep', { message: 'what first today?' })).status, 200);
  assert.equal((await ask('other', { message: 'what first today?' })).status, 200);
  const rep = firstTurn(seen[0]);
  const other = firstTurn(seen[1]);
  assert.equal(count(rep, 'follow-ups due today'), 1, rep);
  assert.equal(count(other, 'follow-ups due today'), 2, other);
  assert.equal(count(rep, 'site visits today'), 1, rep);
  assert.equal(count(other, 'site visits today'), 3, other);
  assert.doesNotMatch(rep, /\+91|\d{10}/, 'counts only, never phone numbers');
});
