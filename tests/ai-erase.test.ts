// Release F: erasing a lead (POST /api/leads/:id/erase) also clears what the AI assistant kept about that person: chat
// words, change cards, runs, look-up arguments and AI notifications. Ids, counts, status and cost stay. Other leads are
// untouched (lead 12 never matches lead 120), audit_log and ai_usage are never touched, a second erase changes nothing,
// and everything rolls back with the erase.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-erase');
let h: Harness;
let jobs: typeof import('../server/services/aiExec/jobs.ts');
let project = 0;
let phoneSeed = 9811100000;

/** Inserts a row with the given columns and returns its id. */
function insert(table: string, row: Record<string, unknown>) {
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO ${table}(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k] as any)).id as number;
}
let keySeed = 0;
const card = (row: Record<string, unknown>) => insert('ai_pending_actions', {
  user_id: h.ids.rep, tool: 'change_stage', summary: 'Move a lead', confirm_key: `erase-k${++keySeed}`, expires_at: '2099-01-01 00:00:00', ...row,
});
const msg = (conversationId: number, role: string, text: string) => insert('ai_messages', {
  conversation_id: conversationId, role, content: JSON.stringify({ turn: { role, text }, display: text }),
});
const chat = (row: Record<string, unknown> = {}) => insert('ai_conversations', { user_id: h.ids.rep, title: 'A chat', ...row });
const row = (table: string, id: number) => h.db.get(`SELECT * FROM ${table} WHERE id = ?`, id);
const rows = (sql: string, ...p: unknown[]) => h.db.all(sql, ...p) as any[];
const AI_TABLES = ['ai_conversations', 'ai_messages', 'ai_tool_calls', 'ai_pending_actions', 'ai_jobs', 'ai_job_steps', 'ai_usage', 'ai_commands', 'notifications', 'audit_log'];
const dump = () => Object.fromEntries(AI_TABLES.map((t) => [t, rows(`SELECT * FROM ${t} ORDER BY id`)]));
const dumpAi = () => { const d = dump(); delete (d as any).audit_log; return d; };
const erase = (leadId: number, who = 'admin') => h.call('POST', `/api/leads/${leadId}/erase`, who);
const eraseLine = (leadId: number) => rows(`SELECT * FROM audit_log WHERE action = 'lead.erase' AND entity_id = ? ORDER BY id`, String(leadId));

async function newLead(name: string) {
  const phone = String(++phoneSeed);
  const r = await h.call('POST', '/api/leads', 'admin', { name, phone, source: 'Manual', project_id: project });
  assert.equal(r.status, 201, JSON.stringify(r.data));
  return { id: r.data.id as number, phone };
}

before(async () => {
  h = await startHarness(dir);
  jobs = await import('../server/services/aiExec/jobs.ts');
  project = h.db.run(`INSERT INTO projects(name) VALUES('AI Erase Estate')`).id;
  await h.addUser('rep', 'telecaller');
});
after(() => h.stop());

test('erasing a lead clears its AI chats, cards, runs, look-ups and AI notifications; other leads stay byte for byte', async () => {
  const A = await newLead('Rahul Verma Test');
  const B = await newLead('Bina Kale Other');
  const a = A.id;
  const tenfold = Number(`${a}0`); // lead 12 vs lead 120: never matched

  // Chats about A: opened on A; one that only names A (any case); one that only has A's phone.
  const convA = chat({ title: 'Call Rahul Verma Test', lead_id: a });
  msg(convA, 'user', 'The employee has lead "Rahul Verma Test" (#' + a + ') open on screen. When to call?');
  msg(convA, 'tool', JSON.stringify({ results: [{ id: 't1', name: 'get_lead_details', content: `{"lead":{"id":${a},"name":"Rahul Verma Test"}}` }] }));
  msg(convA, 'assistant', 'Call him tomorrow.');
  const usageA = insert('ai_usage', { user_id: h.ids.rep, conversation_id: convA, provider: 'claude', model: 'claude-opus-5-5', input_tokens: 900, output_tokens: 100, cost_usd: 0.42 });
  const callInChat = insert('ai_tool_calls', { conversation_id: convA, user_id: h.ids.rep, tool: 'search_leads', args: '{"query":"rahul"}', status: 'ok', result_rows: 3, duration_ms: 12 });
  const convName = chat({ title: 'Who is hot?' });
  msg(convName, 'assistant', 'rahul verma test looks keen.');
  const convPhone = chat({ title: 'A number' });
  msg(convPhone, 'user', `Whose number is +91${A.phone}?`);

  // Chats about B, including "#A" text and a "lead_id": A0 number: both must stay.
  const convB = chat({ title: 'About Bina', lead_id: B.id });
  msg(convB, 'user', `Bina Kale Other, also see action #${a} and {"lead_id":${tenfold}}`);
  const convOther = chat({ title: 'Other' });
  msg(convOther, 'assistant', `Booking (#${a}) is fine. Call ${A.phone}1 later.`);

  // Look-ups.
  const t1 = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'get_lead_details', args: JSON.stringify({ lead_id: a }), status: 'ok', result_rows: 1, duration_ms: 30 });
  const t2 = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'assign_leads', args: JSON.stringify({ lead_ids: [B.id, a], to_user_id: h.ids.rep }), status: 'denied', error: 'Not allowed for Rahul', result_rows: 2, duration_ms: 5 });
  const t3 = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'assign_leads', args: `{"lead_ids":[1,2,${a},4`, status: 'ok', result_rows: 4, duration_ms: 7 });
  const t4 = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'get_lead_details', args: JSON.stringify({ lead_id: tenfold }), status: 'ok', result_rows: 1, duration_ms: 8 });
  const t5 = insert('ai_tool_calls', { conversation_id: convB, user_id: h.ids.rep, tool: 'get_lead_details', args: JSON.stringify({ lead_id: B.id }), status: 'ok', result_rows: 1, duration_ms: 9 });

  // Cards.
  const doneOutcome = `Done: Rahul Verma Test (#${a}) moved to Site Visit.`;
  const done = card({ conversation_id: convA, status: 'done', decided_by: h.ids.rep, record_count: 1, question: 'move rahul to site visit', reason: 'he asked', outcome: doneOutcome,
    args: JSON.stringify({ lead_id: a, stage: 'Site Visit', notes: 'keen' }), result: JSON.stringify({ lead_id: a }),
    records: JSON.stringify([{ lead_id: a, name: 'Rahul Verma Test', from: 'New', to: 'Site Visit', note: 'keen' }]) });
  const multi = card({ tool: 'assign_leads', status: 'done', record_count: 2, summary: 'Reassign 2 leads to rep', outcome: 'Done: 2 leads moved.',
    args: JSON.stringify({ lead_ids: [a, B.id], to_user_id: h.ids.rep }),
    records: JSON.stringify([{ lead_id: a, name: 'Rahul Verma Test', from: 'admin', to: 'rep' }, { lead_id: B.id, name: 'Bina Kale Other', from: 'admin', to: 'rep' }]) });
  const pending = card({ status: 'pending', question: 'call rahul', args: JSON.stringify({ lead_id: a }), records: JSON.stringify([{ lead_id: a, name: 'Rahul Verma Test' }]), record_count: 1 });
  const approval = card({ status: 'awaiting_approval', risk: 'high', args: JSON.stringify({ lead_ids: [a] }), records: '[]', record_count: 1 });
  const expiredText = 'This card has expired. Nothing was changed. Ask again.';
  const expired = card({ status: 'expired', outcome: expiredText, args: JSON.stringify({ lead_id: a }), records: '[]' });
  const cardTenfold = card({ status: 'done', outcome: `Done: someone (#${tenfold}) moved.`, args: JSON.stringify({ lead_id: tenfold }), records: JSON.stringify([{ lead_id: tenfold, name: 'Someone Else' }]) });
  const cardB = card({ status: 'pending', args: JSON.stringify({ lead_id: B.id }), records: JSON.stringify([{ lead_id: B.id, name: 'Bina Kale Other' }]) });

  // Runs: one that saw A and B; one waiting on A's open card; one that saw only B.
  const state = (leads: number[]) => JSON.stringify({ seen: { leads, people: [h.ids.rep] }, changes: 1, tool_calls: 2, waited_ms: 0 });
  const jobA = insert('ai_jobs', { user_id: h.ids.rep, title: 'Hot leads', status: 'done', step_index: 1, step_total: 2, cost_usd: 0.2, message: 'about rahul', final_text: 'Rahul Verma Test is hot.', state: state([B.id, a]) });
  insert('ai_job_steps', { job_id: jobA, idx: 0, kind: 'lookup', label: 'Find hot leads', status: 'done', summary: '2 leads', result: '{"leads":[{"name":"Rahul Verma Test"}]}', preview: '{"x":1}' });
  const jobWait = insert('ai_jobs', { user_id: h.ids.rep, title: 'Move', status: 'awaiting_confirm', step_index: 0, step_total: 1, message: 'move rahul', pending_action_id: pending, state: state([]) });
  h.db.run('UPDATE ai_pending_actions SET job_id = ? WHERE id = ?', jobWait, pending);
  insert('ai_job_steps', { job_id: jobWait, idx: 0, kind: 'ai', label: 'Move', status: 'running', summary: 'Prepared a change: move Rahul' });
  const jobB = insert('ai_jobs', { user_id: h.ids.rep, title: 'B only', status: 'done', message: 'about bina', final_text: 'Bina is warm.', state: state([B.id, tenfold]) });

  // Notifications.
  const nStaffA = insert('notifications', { user_id: h.ids.rep, title: 'Message from admin', body: 'Call Rahul today', link: `/leads/${a}`, kind: 'team' });
  const nStaffB = insert('notifications', { user_id: h.ids.rep, title: 'Message from admin', body: 'Call Bina today', link: `/leads/${B.id}`, kind: 'team' });
  const nJob = insert('notifications', { user_id: h.ids.rep, title: 'Hot leads finished', body: 'Open the AI assistant to see the answer.', link: '/', kind: 'ai_job' });
  const nChange = insert('notifications', { user_id: h.ids.rep, title: 'Your AI change was approved and done', body: doneOutcome, link: '' });
  const nPlain = insert('notifications', { user_id: h.ids.rep, title: 'New lead', body: 'A new lead', link: `/leads/${a}`, kind: 'new_lead' });
  const nTenfold = insert('notifications', { user_id: h.ids.rep, title: 'Message from admin', body: 'x', link: `/leads/${tenfold}`, kind: 'team' });
  insert('audit_log', { actor_id: h.ids.rep, action: 'ai.action.change_stage', entity: 'ai_action', entity_id: String(done), detail: `action #${done}; done; lead ${a}` });

  const before = dump();
  const keepB = {
    convB: row('ai_conversations', convB), convOther: row('ai_conversations', convOther),
    msgsB: rows('SELECT * FROM ai_messages WHERE conversation_id IN (?, ?) ORDER BY id', convB, convOther),
    t4: row('ai_tool_calls', t4), t5: row('ai_tool_calls', t5), cardTenfold: row('ai_pending_actions', cardTenfold), cardB: row('ai_pending_actions', cardB),
    jobB: row('ai_jobs', jobB), nStaffB: row('notifications', nStaffB), nJob: row('notifications', nJob), nPlain: row('notifications', nPlain), nTenfold: row('notifications', nTenfold),
  };

  // Without "Delete and erase leads": refused, nothing changes.
  const refused = await erase(a, 'rep');
  assert.equal(refused.status, 403);
  assert.deepEqual(dump(), before);

  const r = await erase(a);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.deepEqual(r.data, { ok: true });
  await jobs.aiJobsTick();

  // Other lead and lookalike ids: unchanged.
  assert.deepEqual({
    convB: row('ai_conversations', convB), convOther: row('ai_conversations', convOther),
    msgsB: rows('SELECT * FROM ai_messages WHERE conversation_id IN (?, ?) ORDER BY id', convB, convOther),
    t4: row('ai_tool_calls', t4), t5: row('ai_tool_calls', t5), cardTenfold: row('ai_pending_actions', cardTenfold), cardB: row('ai_pending_actions', cardB),
    jobB: row('ai_jobs', jobB), nStaffB: row('notifications', nStaffB), nJob: row('notifications', nJob), nPlain: row('notifications', nPlain), nTenfold: row('notifications', nTenfold),
  }, keepB);

  // Chats: words gone, rows kept, usage untouched.
  for (const c of [convA, convName, convPhone]) {
    assert.equal(rows('SELECT id FROM ai_messages WHERE conversation_id = ?', c).length, 0, `chat ${c} words`);
    const conv = row('ai_conversations', c);
    assert.equal(conv.title, 'Erased');
    assert.equal(conv.lead_id, null);
  }
  assert.deepEqual(rows('SELECT * FROM ai_usage ORDER BY id'), before.ai_usage);
  assert.equal(row('ai_usage', usageA).conversation_id, convA);

  // Look-ups: args and error cleared; tool, status, counts and duration kept; the row count is the same.
  for (const t of [t1, t2, t3, callInChat]) {
    const now = row('ai_tool_calls', t);
    const was = before.ai_tool_calls.find((x: any) => x.id === t);
    assert.equal(now.args, '{}');
    assert.equal(now.error, '');
    assert.deepEqual([now.tool, now.status, now.result_rows, now.duration_ms, now.conversation_id], [was.tool, was.status, was.result_rows, was.duration_ms, was.conversation_id]);
  }
  assert.equal(rows('SELECT id FROM ai_tool_calls').length, before.ai_tool_calls.length);

  // Finished card: words gone, ids and numbers kept.
  const d = row('ai_pending_actions', done);
  assert.deepEqual([d.question, d.summary, d.args, d.reason, d.result, d.outcome, d.error], ['', 'change_stage', '{}', '', '{}', '', '']);
  assert.deepEqual(JSON.parse(d.records), [{ lead_id: a, name: '' }]);
  assert.deepEqual([d.status, d.record_count, d.decided_by, d.tool], ['done', 1, h.ids.rep, 'change_stage']);

  // Multi-lead card: only A's entry loses its details; B keeps name and id.
  const m = row('ai_pending_actions', multi);
  assert.deepEqual(JSON.parse(m.records), [{ lead_id: a, name: '' }, { lead_id: B.id, name: 'Bina Kale Other', from: 'admin', to: 'rep' }]);
  assert.equal(m.record_count, 2);
  assert.equal(m.status, 'done');
  assert.equal(m.summary, 'assign_leads');

  // Open cards are cancelled with the fixed words; the expired card keeps its fixed text.
  for (const c of [pending, approval]) {
    const now = row('ai_pending_actions', c);
    assert.equal(now.status, 'cancelled');
    assert.equal(now.outcome, 'Cancelled because the lead was erased. Nothing was changed.');
    assert.ok(now.decided_at);
  }
  assert.equal(row('ai_pending_actions', expired).outcome, expiredText);
  // Its key can no longer run it.
  const confirm = await h.call('POST', `/api/ai/actions/${pending}/confirm`, 'rep', { key: before.ai_pending_actions.find((x: any) => x.id === pending).confirm_key });
  assert.notEqual(confirm.status, 200);

  // Runs: words gone, A left out of seen.leads, B kept, cost and status kept; the waiting run ended as cancelled.
  const j = row('ai_jobs', jobA);
  assert.deepEqual([j.message, j.final_text, j.error, j.status, j.cost_usd, j.step_index], ['', '', '', 'done', 0.2, 1]);
  assert.deepEqual(JSON.parse(j.state).seen, { leads: [B.id], people: [h.ids.rep] });
  assert.equal(JSON.parse(j.state).changes, 1);
  const step = rows('SELECT * FROM ai_job_steps WHERE job_id = ?', jobA)[0];
  assert.deepEqual([step.summary, step.result, step.preview, step.label, step.status], ['', '{}', '', 'Find hot leads', 'done']);
  const w = row('ai_jobs', jobWait);
  assert.equal(w.status, 'cancelled');
  assert.equal(w.message, '');
  assert.doesNotMatch(JSON.stringify(rows('SELECT * FROM ai_job_steps WHERE job_id = ?', jobWait)) + w.error, /Rahul/i);

  // Notifications: the AI ones about A are gone, everything else stays.
  assert.equal(row('notifications', nStaffA), undefined);
  assert.equal(row('notifications', nChange), undefined);

  // Nothing with A's name or phone is left in any AI table (normal lead alerts are outside this change).
  const { notifications: _plain, ...aiOnly } = dumpAi() as any;
  const ai = JSON.stringify(aiOnly);
  assert.doesNotMatch(ai, /Rahul Verma/i);
  assert.ok(!ai.includes(A.phone + '?'), 'phone gone');

  // audit_log: nothing deleted or changed; the erase line has numbers only.
  const auditNow = rows('SELECT * FROM audit_log ORDER BY id');
  assert.deepEqual(auditNow.slice(0, before.audit_log.length), before.audit_log);
  const line = eraseLine(a);
  assert.equal(line.length, 1);
  assert.equal(line[0].detail, 'AI: 3 chats cleared, 5 cards, 2 runs, 4 look-ups');
  assert.doesNotMatch(line[0].detail, /Rahul|\+91/);

  // A second erase changes nothing: the lead is gone (404), and once restored, erasing it again leaves the AI tables as they are.
  const settled = dumpAi();
  assert.equal((await erase(a)).status, 404);
  assert.equal((await h.call('POST', `/api/leads/${a}/restore`, 'admin')).status, 200);
  const again = await erase(a);
  assert.equal(again.status, 200);
  await jobs.aiJobsTick();
  assert.deepEqual(dumpAi(), settled);
  assert.equal(eraseLine(a).at(-1).detail, 'AI: 0 chats cleared, 0 cards, 0 runs, 0 look-ups');
});

test('a short name is never looked for in chats; a lead with no AI rows reports zeros', async () => {
  const C = await newLead('Ravi');
  const conv = chat({ title: 'Ravi called' });
  msg(conv, 'user', 'Ravi called about a flat.');
  const before = dumpAi();
  assert.equal((await erase(C.id)).status, 200);
  assert.deepEqual(dumpAi(), before);
  assert.equal(eraseLine(C.id)[0].detail, 'AI: 0 chats cleared, 0 cards, 0 runs, 0 look-ups');
});

test('a lead named like an employee does not clear that employee\'s chats', async () => {
  const sunil = await h.addUser('sunil', 'telecaller');
  h.db.run(`UPDATE users SET name = 'Sunil Mehra' WHERE id = ?`, sunil);
  const D = await newLead('Sunil Mehra');
  const conv = chat({ title: 'Mine', user_id: sunil });
  msg(conv, 'user', '[10:00. Employee: Sunil Mehra.] What is due today?');
  const before = dumpAi();
  assert.equal((await erase(D.id)).status, 200);
  assert.deepEqual(dumpAi(), before);
});

test('if anything fails inside the erase, nothing is erased: the lead and its AI rows roll back', async () => {
  const E = await newLead('Kiran Patil Rollback');
  const conv = chat({ title: 'About Kiran', lead_id: E.id });
  msg(conv, 'user', 'Kiran Patil Rollback wants a 2BHK.');
  const c = card({ status: 'pending', args: JSON.stringify({ lead_id: E.id }), records: JSON.stringify([{ lead_id: E.id, name: 'Kiran Patil Rollback' }]) });
  const before = dump();
  // A test-only trigger makes a later write of the erase fail.
  h.db.db.exec(`CREATE TEMP TRIGGER erase_fail BEFORE UPDATE OF body ON activities BEGIN SELECT RAISE(ABORT, 'forced failure'); END;`);
  h.db.run(`INSERT INTO activities(lead_id, type, title, body) VALUES(?, 'note', 'Note', 'x')`, E.id);
  const failedBefore = dump();
  try {
    const r = await erase(E.id);
    assert.equal(r.status, 500);
  } finally {
    h.db.db.exec('DROP TRIGGER IF EXISTS temp.erase_fail');
  }
  assert.deepEqual(dump(), failedBefore);
  assert.equal(row('leads', E.id).name, 'Kiran Patil Rollback');
  assert.equal(row('ai_pending_actions', c).status, 'pending');
  assert.equal(before.ai_messages.length, failedBefore.ai_messages.length);
});

test('a name matches only as a whole name: "Amit Shah" never clears a chat about "Amit Shahani"', async () => {
  const G = await newLead('Amit Shah');
  const lookalike = chat({ title: 'Other person' });
  msg(lookalike, 'user', 'Amit Shahani wants a villa. Amit Shahid too.');
  const callLike = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'search_leads', args: '{"query":"Amit Shahani"}', status: 'ok', result_rows: 1, duration_ms: 3 });
  const real = chat({ title: 'About him' });
  msg(real, 'assistant', 'amit shah, booked a visit.');
  const keep = { conv: row('ai_conversations', lookalike), msgs: rows('SELECT * FROM ai_messages WHERE conversation_id = ?', lookalike), call: row('ai_tool_calls', callLike) };
  assert.equal((await erase(G.id)).status, 200);
  assert.deepEqual({ conv: row('ai_conversations', lookalike), msgs: rows('SELECT * FROM ai_messages WHERE conversation_id = ?', lookalike), call: row('ai_tool_calls', callLike) }, keep);
  assert.equal(rows('SELECT * FROM ai_messages WHERE conversation_id = ?', real).length, 0);
  assert.equal(row('ai_conversations', real).title, 'Erased');
});

test('runs still in progress are stopped, not cleared under the runner; a card being done is left alone', async () => {
  const F = await newLead('Farhan Qureshi Busy');
  const state = JSON.stringify({ seen: { leads: [F.id], people: [h.ids.rep] }, changes: 0, tool_calls: 1, waited_ms: 0 });
  const queued = insert('ai_jobs', { user_id: h.ids.rep, title: 'Queued', status: 'queued', step_index: 0, step_total: 2, message: 'about farhan', state });
  const busy = insert('ai_jobs', { user_id: h.ids.rep, title: 'Busy', status: 'running', step_index: 0, step_total: 2, message: 'about farhan', state, heartbeat_at: '2099-01-01 00:00:00' });
  const runningCard = card({ status: 'running', question: 'send farhan the brochure', args: JSON.stringify({ lead_id: F.id }), records: JSON.stringify([{ lead_id: F.id, name: 'Farhan Qureshi Busy' }]) });
  const cardBefore = row('ai_pending_actions', runningCard);
  assert.equal((await erase(F.id)).status, 200);
  await jobs.aiJobsTick();
  const q = row('ai_jobs', queued);
  assert.deepEqual([q.status, q.cancel_requested, q.message, JSON.parse(q.state).seen.leads], ['cancelled', 1, '', []]);
  const b = row('ai_jobs', busy);
  assert.deepEqual([b.status, b.cancel_requested, b.message], ['running', 1, 'about farhan']);
  assert.deepEqual(row('ai_pending_actions', runningCard), cardBefore);
  assert.equal(eraseLine(F.id)[0].detail, 'AI: 0 chats cleared, 0 cards, 2 runs, 0 look-ups');
  // Asking again does not count the same stop twice.
  assert.equal((await h.call('POST', `/api/leads/${F.id}/restore`, 'admin')).status, 200);
  assert.equal((await erase(F.id)).status, 200);
  assert.equal(eraseLine(F.id).at(-1).detail, 'AI: 0 chats cleared, 0 cards, 0 runs, 0 look-ups');
  h.db.run(`UPDATE ai_jobs SET status = 'cancelled' WHERE id = ?`, busy);
});

test('a second erase keeps messages written later in a chat whose card was already cleared', async () => {
  const K = await newLead('Komal Desai Later');
  const conv = chat({ title: 'Many leads' });
  card({ conversation_id: conv, status: 'done', outcome: 'Done.', args: JSON.stringify({ lead_id: K.id }), records: JSON.stringify([{ lead_id: K.id, name: 'Komal Desai Later' }]) });
  msg(conv, 'user', 'move komal');
  assert.equal((await erase(K.id)).status, 200);
  assert.equal(rows('SELECT * FROM ai_messages WHERE conversation_id = ?', conv).length, 0);
  const later = msg(conv, 'user', 'Now about someone else entirely.');
  assert.equal((await h.call('POST', `/api/leads/${K.id}/restore`, 'admin')).status, 200);
  assert.equal((await erase(K.id)).status, 200);
  assert.ok(row('ai_messages', later), 'later message kept');
  assert.equal(eraseLine(K.id).at(-1).detail, 'AI: 0 chats cleared, 0 cards, 0 runs, 0 look-ups');
});
