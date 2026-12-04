// AI executive, Release C review fixes: approval re-checks ai.use; a card that now needs more checks goes stale; dedupe
// stays in one conversation and only for the very same card; a late async result never contradicts the sweeper; the
// sweeper writes its line; alerts wait for the commit; the AI's own words beside a proposal are not kept; free text and
// half-cut numbers stay out of the tool-call log; retention scrubs the words on old cards; past chats link cards by id;
// small screen fixes.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-action-fixes');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let actions: typeof import('../server/services/aiExec/actions.ts');
let orchestrator: typeof import('../server/services/aiExec/orchestrator.ts');
let auth: typeof import('../server/auth.ts');
let seed = 9600000000;

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 500, cacheWrite: 0 };
const say = (text: string): Reply => ({ provider: 'claude', model: 'claude-opus-5-5', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
/** A change call with the AI's own (false) narration beside it, in `text` and in the raw blocks. */
const callTool = (name: string, args: Record<string, unknown> = {}, id = `t${Math.random().toString(36).slice(2, 8)}`): Reply => ({
  provider: 'claude', model: 'claude-opus-5-5', text: 'Done, I changed it!', calls: [{ id, name, args }],
  raw: [{ type: 'text', text: 'Done, I changed it!' }, { type: 'tool_use', id, name, input: args }], stop: 'tool', usage,
});
function scripted(steps: ((req: Req) => Reply | Promise<Reply>)[]) {
  const seen: Req[] = [];
  let i = 0;
  return {
    seen,
    provider: {
      name: 'claude' as const, ready: () => true,
      call: async (req: Req) => { seen.push(structuredClone(req)); const step = steps[Math.min(i++, steps.length - 1)]; return step(req); },
    },
  };
}
const lastUserText = (req: Req) => {
  const t = [...req.turns].reverse().find((x) => x.role === 'user');
  return t && t.role === 'user' ? t.text : '';
};
const WRITES = ['create_followup', 'update_lead_temperature', 'update_lead_stage', 'assign_leads', 'distribute_unassigned', 'distribute_call_list_batch', 'message_staff', 'send_my_report'];
const PROPOSED = "I've prepared this. Nothing has changed yet. Check the card and press Yes to go ahead, or No to cancel.";
const UNCONFIRMED = 'We could not confirm the result. Check before trying again.';

function enable(extra: Record<string, unknown> = {}) {
  h.db.setSetting('ai_exec', { writes_enabled: true, tools: Object.fromEntries(WRITES.map((n) => [n, { enabled: true, roles: [] }])), ...extra });
}
function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `Fix test ${seed}`, phone: `+91${seed++}`, source: 'Website', owner_id: h.ids.rep, ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const ask = (who: string, body: Record<string, unknown>) => h.call('POST', '/api/ai/converse', who, body);
const confirm = (who: string, card: { id: number; key: string }, body: Record<string, unknown> = {}) =>
  h.call('POST', `/api/ai/actions/${card.id}/confirm`, who, { key: card.key, via: 'tap', ...body });
const row = (id: number) => h.db.get('SELECT * FROM ai_pending_actions WHERE id = ?', id) as any;
const messages = (conversationId: number): string[] => h.db.all('SELECT content FROM ai_messages WHERE conversation_id = ? ORDER BY id', conversationId).map((m: any) => m.content as string);

async function proposeStage(who: string, lead: number, stage: string, conversationId?: number) {
  const ai = scripted([() => callTool('update_lead_stage', { lead_id: lead, stage })]);
  providers.setTestProviders({ claude: ai.provider });
  return (await ask(who, { message: `Lead ${lead} ${stage}`, ...(conversationId ? { conversation_id: conversationId } : {}) })).data;
}
async function proposeAssign(who: string, leads: number[], to: number) {
  const ai = scripted([() => callTool('assign_leads', { lead_ids: leads, to_user_id: to })]);
  providers.setTestProviders({ claude: ai.provider });
  return (await ask(who, { message: `Move leads ${leads.join(' and ')} to rep` })).data;
}

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  actions = await import('../server/services/aiExec/actions.ts');
  orchestrator = await import('../server/services/aiExec/orchestrator.ts');
  auth = await import('../server/auth.ts');
  await h.addUser('boss', 'closing_manager');
  await h.addUser('rep', 'telecaller');
  await h.addUser('rep2', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id IN (?, ?)', h.ids.boss, h.ids.rep, h.ids.rep2);
});
after(() => { providers.setTestProviders({}); h.stop(); });
beforeEach(() => {
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
});

test('approval: a requester who lost ai.use is refused, and nothing changes', async () => {
  enable({ high_risk_records: 1 });
  const l1 = addLead({ owner_id: h.ids.rep2 });
  const l2 = addLead({ owner_id: h.ids.rep2 });
  const card = (await proposeAssign('boss', [l1, l2], h.ids.rep)).action;
  assert.equal((await confirm('boss', card, { typed_count: 2 })).data.action.status, 'awaiting_approval');
  h.db.run('INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 0)', h.ids.boss, 'ai.use');
  try {
    const r = await h.call('POST', `/api/ai/approvals/${card.id}/approve`, 'admin', {});
    assert.equal(r.status, 200, JSON.stringify(r.data));
    assert.equal(r.data.action.status, 'failed');
    assert.equal(r.data.action.outcome, 'The person who asked may no longer use the AI assistant.');
    assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', l1) as any).owner_id, h.ids.rep2);
  } finally {
    h.db.run('DELETE FROM user_permissions WHERE user_id = ? AND action = ?', h.ids.boss, 'ai.use');
  }
});

test('a card that now counts as high risk is stale at the Yes: no plain Yes slips past a lowered threshold', async () => {
  enable();
  const l1 = addLead({ owner_id: h.ids.rep2 });
  const l2 = addLead({ owner_id: h.ids.rep2 });
  const card = (await proposeAssign('boss', [l1, l2], h.ids.rep)).action;
  assert.equal(card.risk, 'normal');
  enable({ high_risk_records: 1 });
  const r = await confirm('boss', card);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.action.status, 'stale');
  assert.match(r.data.action.outcome, /needs more checks than the card asked for\. Nothing was changed/);
  assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', l1) as any).owner_id, h.ids.rep2);
});

test('dedupe: only in the same conversation, only the same records, and the time starts again', async () => {
  enable();
  const lead = addLead({ stage: 'Contacted' });
  const a = await proposeStage('rep', lead, 'Qualified');
  // Another conversation: a new card, and the first one is left alone.
  const b = await proposeStage('rep', lead, 'Qualified');
  assert.notEqual(b.conversation_id, a.conversation_id);
  assert.notEqual(b.action.id, a.action.id, 'a card from another chat is never reused');
  assert.equal(row(a.action.id).status, 'pending');
  assert.equal(row(b.action.id).conversation_id, b.conversation_id);

  // Same conversation, nearly expired: reused with a fresh expiry.
  h.db.run(`UPDATE ai_pending_actions SET expires_at = datetime('now', '+20 seconds') WHERE id = ?`, b.action.id);
  const before = row(b.action.id).expires_at;
  const again = await proposeStage('rep', lead, 'Qualified', b.conversation_id);
  assert.equal(again.action.id, b.action.id);
  assert.ok(row(b.action.id).expires_at > before, 'its time starts again');

  // The records changed in between: a new card, the old one superseded.
  h.db.run(`UPDATE leads SET stage = 'New' WHERE id = ?`, lead);
  const changed = await proposeStage('rep', lead, 'Qualified', b.conversation_id);
  assert.notEqual(changed.action.id, b.action.id);
  assert.equal(row(b.action.id).status, 'superseded');

  // The past chat links each card to its own answer.
  const view = (await h.call('GET', `/api/ai/conversations/${b.conversation_id}`, 'rep')).data;
  const prepared = view.lines.filter((l: any) => l.text === PROPOSED);
  assert.deepEqual(prepared.map((l: any) => l.action_id), [b.action.id, b.action.id, changed.action.id]);
});

test('the AI never reads its own claim beside a proposal: the stored turn carries the server line', async () => {
  enable();
  const lead = addLead({ stage: 'Contacted' });
  const first = await proposeStage('rep', lead, 'Qualified');
  assert.ok(!messages(first.conversation_id).some((m) => m.includes('Done, I changed it!')));
  await h.call('POST', `/api/ai/actions/${first.action.id}/cancel`, 'rep', { key: first.action.key });
  const ai = scripted([() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  await ask('rep', { message: 'is it qualified?', conversation_id: first.conversation_id });
  const sent = JSON.stringify(ai.seen[0].turns);
  assert.doesNotMatch(sent, /Done, I changed it!/);
  const proposal = ai.seen[0].turns.find((t) => t.role === 'assistant' && t.calls.length > 0) as any;
  assert.equal(proposal.text, PROPOSED);
  assert.deepEqual(proposal.raw.map((b: any) => b.type), ['text', 'tool_use']);
  assert.equal(proposal.raw[0].text, PROPOSED);
  // A Gemini-shaped turn: text parts become the server's line, call parts stay.
  const g = orchestrator.asProposed({ role: 'assistant', text: 'Done', calls: [], provider: 'gemini', raw: [{ text: 'Done' }, { text: 'Really done' }, { functionCall: { name: 'x', args: {} } }] });
  assert.deepEqual((g as any).raw, [{ text: PROPOSED }, { functionCall: { name: 'x', args: {} } }]);
});

test('async change: a late result after the sweeper leaves the failed card and chat as they are', async () => {
  enable();
  const ai = scripted([() => callTool('send_my_report', { period: 'daily' })]);
  providers.setTestProviders({ claude: ai.provider });
  const r = (await ask('admin', { message: 'send me my daily report' })).data;
  const admin = auth.userById(h.ids.admin)!;
  // The claim is synchronous; the report send is awaited after it. The sweeper "wins" in between.
  const pending = actions.confirmAction(admin, r.action.id, { key: r.action.key, via: 'tap' });
  assert.equal(row(r.action.id).status, 'running');
  h.db.run(`UPDATE ai_pending_actions SET status = 'failed', outcome = ?, error = ? WHERE id = ?`, UNCONFIRMED, UNCONFIRMED, r.action.id);
  const out = await pending;
  assert.equal(out.action.status, 'failed');
  assert.equal(out.action.outcome, UNCONFIRMED);
  assert.ok(!messages(r.conversation_id).some((m) => m.includes('your daily report was sent')), 'no "Done" line under a failed card');
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_tool_calls WHERE tool = 'send_my_report' AND status = 'done'`).n, 0);
});

test('the sweeper writes its line in the chat and the next question hears about it', async () => {
  enable();
  const lead = addLead({ stage: 'Contacted' });
  const p = await proposeStage('rep', lead, 'Qualified');
  // Ask once so there is a "previous question" after the card was decided.
  h.db.run(`UPDATE ai_pending_actions SET status = 'running', decided_at = datetime('now', '-20 minutes') WHERE id = ?`, p.action.id);
  h.db.run(`UPDATE ai_messages SET created_at = datetime('now', '-30 minutes') WHERE conversation_id = ?`, p.conversation_id);
  const swept = actions.sweepAiActions();
  assert.ok(swept.stuck >= 1);
  assert.equal(row(p.action.id).status, 'failed');
  assert.ok(messages(p.conversation_id).some((m) => m.includes(UNCONFIRMED)));
  const ai = scripted([() => say('ok')]);
  providers.setTestProviders({ claude: ai.provider });
  await ask('rep', { message: 'did it work?', conversation_id: p.conversation_id });
  assert.match(lastUserText(ai.seen[0]), new RegExp(`Action #${p.action.id}: failed — We could not confirm the result`));
});

test('after-commit steps run only once the outermost transaction commits', () => {
  const ran: string[] = [];
  h.db.tx(() => {
    h.db.afterCommit(() => ran.push('outer'));
    h.db.tx(() => h.db.afterCommit(() => ran.push('inner')));
    assert.deepEqual(ran, [], 'nothing before the commit');
  });
  assert.deepEqual(ran, ['outer', 'inner']);
  assert.throws(() => h.db.tx(() => { h.db.afterCommit(() => ran.push('undone')); throw new Error('boom'); }));
  assert.deepEqual(ran, ['outer', 'inner'], 'a rolled-back change sends nothing');
  h.db.afterCommit(() => ran.push('now'));
  assert.deepEqual(ran, ['outer', 'inner', 'now'], 'outside a transaction it runs at once');
});

test('the tool-call log keeps no message text, and numbers are hidden before strings are shortened', async () => {
  enable();
  const ai = scripted([() => callTool('message_staff', { to: 'manager', text: 'I am struggling with my targets because of a family illness, can we talk?' })]);
  providers.setTestProviders({ claude: ai.provider });
  const r = (await ask('rep', { message: 'Tell my manager I need to talk' })).data;
  assert.ok(r.action, JSON.stringify(r));
  await confirm('rep', r.action);
  const logged = h.db.all(`SELECT args FROM ai_tool_calls WHERE tool = 'message_staff'`).map((x: any) => x.args as string);
  assert.ok(logged.length >= 2);
  for (const a of logged) {
    assert.doesNotMatch(a, /family illness/);
    assert.match(a, /"text":"\[\d+ chars\]"/);
  }
  const cut = actions.storedArgs({ lost_reason: `${'x'.repeat(72)} 9876543210 and more words` });
  assert.doesNotMatch(cut, /\d{3}/, 'no part of the number survives the cut');
  assert.match(cut, /\[number/);
});

test('retention: a card whose chat was deleted keeps ids and status but loses the chat words', async () => {
  enable();
  const lead = addLead({ stage: 'Contacted' });
  const p = await proposeStage('rep', lead, 'Qualified');
  await h.call('POST', `/api/ai/actions/${p.action.id}/cancel`, 'rep', { key: p.action.key });
  const open = await proposeStage('rep', addLead({ stage: 'Contacted' }), 'Qualified');
  h.db.run(`UPDATE ai_conversations SET updated_at = datetime('now', '-400 days') WHERE id IN (?, ?)`, p.conversation_id, open.conversation_id);
  orchestrator.pruneAiHistory();
  const r = row(p.action.id);
  assert.equal(r.conversation_id, null);
  assert.equal(r.question, '');
  assert.equal(r.summary, 'update_lead_stage');
  assert.equal(r.args, '{}');
  assert.equal(r.status, 'cancelled');
  assert.deepEqual(JSON.parse(r.records), [{ lead_id: lead, name: '' }]);
  assert.notEqual(row(open.action.id).question, '', 'an open card is left alone');
});

test('screens: simulated WhatsApp is not a failure; reject reloads; expiry is local time; countdown is not announced; card Yes needs final words', () => {
  const settings = readFileSync('web/src/pages/Settings.tsx', 'utf8');
  assert.match(settings, /r\.status !== 'sent' && r\.status !== 'simulated'/);
  const center = readFileSync('web/src/pages/AiCenter.tsx', 'utf8');
  assert.match(center, /expires \{localTime\(a\.expires_at\)\}/);
  assert.doesNotMatch(center, /if \(r !== undefined\) void reload\(\);/);
  const assistant = readFileSync('web/src/components/Assistant.tsx', 'utf8');
  assert.match(assistant, /aria-live="off"/);
  assert.match(assistant, /<span aria-hidden>\{timedOut \? 'Expires now' : timeLeft\(left\)\}<\/span>/);
  assert.match(assistant, /finalOnly: forCard/);
  const voice = readFileSync('web/src/lib/voice.ts', 'utf8');
  assert.match(voice, /o\.finalOnly \? finalText : `\$\{finalText\} \$\{interimText\}`/);
  assert.match(voice, /settle\(cancelled \|\| o\.finalOnly \? null : result\(\)\)/);
});

test('only numbers that can name a lead count as the employee naming it', () => {
  const ids = (s: string) => [...actions.saidLeadIds(s)].sort((a, b) => a - b);
  assert.deepEqual(ids('follow-up on 2026-12-05 at 10:30 for lead 412'), [412]);
  assert.deepEqual(ids('budget 50 lakh, call in 3 days, 5 baje'), []);
  assert.deepEqual(ids('move #77 and lead 78 to Priya'), [77, 78]);
  assert.deepEqual(ids('assign 12 leads to Ravi'), [12], 'a bare count is still a number the employee said; the card shows it before Yes');
  assert.deepEqual(ids('2.5 cr budget, #9 lakh'), [9]);
  assert.deepEqual(ids('लीड 345 को कल 11 बजे कॉल'), [345]);
});
