// AI executive, Release E: the AI audit center. Admins only; every free text is shown with phone numbers, emails and
// ID numbers hidden; opening a chat and downloading a file are themselves recorded; old logs are pruned only when an
// admin asks for it (and never below 62 days). A scripted stand-in for Claude, as in ai-exec.test.ts: no real AI.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-audit');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let auditSvc: typeof import('../server/services/aiExec/audit.ts');
let settings: typeof import('../server/services/aiExec/settings.ts');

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
const ask = (who: string, body: Record<string, unknown>) => h.call('POST', '/api/ai/converse', who, body);
const answerWith = (text = 'Done.') => providers.setTestProviders({ claude: scripted([() => say(text)]).provider });
const PHONE = '9876543210';
const auditRows = (action: string) => h.db.all('SELECT * FROM audit_log WHERE action = ? ORDER BY id', action) as any[];

/** Inserts a row with the given columns and returns its id. */
function insert(table: string, row: Record<string, unknown>) {
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO ${table}(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k] as any)).id as number;
}
let keySeed = 0;
const card = (row: Record<string, unknown>) => insert('ai_pending_actions', {
  user_id: h.ids.rep, tool: 'create_followup', summary: 'Call back', confirm_key: `k${++keySeed}-${Date.now()}`, expires_at: '2099-01-01 00:00:00', ...row,
});

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  auditSvc = await import('../server/services/aiExec/audit.ts');
  settings = await import('../server/services/aiExec/settings.ts');
  await h.addUser('rep', 'telecaller');
  // A non-admin who was given "Change settings" (no fixture role has it, so it is granted to this person).
  await h.addUser('head', 'site_head');
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'settings.manage', 1)`, h.ids.head);
});
after(() => { providers.setTestProviders({}); h.stop(); });
beforeEach(() => {
  routes.clearAiRateLimits();
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
});

const ROUTES = ['conversations', 'conversations/1', 'tool-calls', 'changes', 'failures', 'approvals', 'cost', 'retention', 'export?view=conversations&format=csv'];

test('every audit route: 403 for a telecaller and for a non-admin who may change settings, 200 for the admin', async () => {
  answerWith();
  const chat = await ask('rep', { message: 'hello' });
  assert.equal(chat.status, 200, JSON.stringify(chat.data));
  for (const path of ROUTES) {
    const p = path.replace('conversations/1', `conversations/${chat.data.conversation_id}`);
    const rep = await h.call('GET', `/api/ai/audit/${p}`, 'rep');
    assert.equal(rep.status, 403, `rep ${p}`);
    const head = await h.call('GET', `/api/ai/audit/${p}`, 'head');
    assert.equal(head.status, 403, `site head with settings.manage ${p}`);
    assert.equal(head.data.error, 'Only an admin can open the AI audit.');
    assert.equal((await h.call('GET', `/api/ai/audit/${p}`, 'admin')).status, 200, `admin ${p}`);
  }
  assert.equal((await h.call('GET', '/api/ai/audit/conversations/999999', 'admin')).status, 404);
  assert.equal((await h.call('GET', '/api/ai/audit/conversations?limit=500', 'admin')).status, 400, 'bad paging is refused');
  assert.equal((await h.call('GET', '/api/ai/audit/conversations?from=yesterday', 'admin')).status, 400);
  // Nothing a refused person asked for was recorded as a view.
  assert.equal(auditRows('ai.audit.view_conversation').filter((r) => r.actor_id !== h.ids.admin).length, 0);
});

test('voice or typed is recorded on the question, filterable by channel, and the audit line says "voice <lang>"', async () => {
  answerWith('Here you go.');
  const spoken = await ask('rep', { message: 'voice question', voice: true, lang: 'hi' });
  const typed = await ask('rep', { message: 'typed question' });
  assert.equal(spoken.status, 200, JSON.stringify(spoken.data));
  assert.equal(typed.status, 200);
  const stored = JSON.parse(h.db.get(`SELECT content FROM ai_messages WHERE conversation_id = ? AND role = 'user'`, spoken.data.conversation_id).content);
  assert.equal(stored.via, 'voice');
  assert.equal(stored.lang, 'hi');
  assert.equal(JSON.parse(h.db.get(`SELECT content FROM ai_messages WHERE conversation_id = ? AND role = 'user'`, typed.data.conversation_id).content).via, 'text');
  // An older row without "via" reads as typed.
  const old = insert('ai_conversations', { user_id: h.ids.rep, title: 'old chat' });
  insert('ai_messages', { conversation_id: old, role: 'user', content: JSON.stringify({ turn: { role: 'user', text: 'x' }, display: 'old words' }) });

  const voice = (await h.call('GET', '/api/ai/audit/conversations?channel=voice&limit=200', 'admin')).data;
  const text = (await h.call('GET', '/api/ai/audit/conversations?channel=text&limit=200', 'admin')).data;
  const ids = (d: any) => d.rows.map((r: any) => r.id);
  assert.ok(ids(voice).includes(spoken.data.conversation_id));
  assert.ok(!ids(voice).includes(typed.data.conversation_id));
  assert.ok(ids(text).includes(typed.data.conversation_id) && ids(text).includes(old));
  assert.ok(!ids(text).includes(spoken.data.conversation_id));
  const row = voice.rows.find((r: any) => r.id === spoken.data.conversation_id);
  assert.equal(row.voice_questions, 1);
  assert.equal(row.questions, 1);
  assert.ok(row.cost_usd > 0);
  assert.equal(row.providers, 'claude');
  assert.equal(row.user_name, 'rep');
  assert.equal((await h.call('GET', '/api/ai/audit/conversations?channel=both', 'admin')).status, 400);

  const lines = auditRows('ai.converse');
  assert.match(lines.find((l) => String(l.entity_id) === String(spoken.data.conversation_id)).detail, /; voice hi$/);
  assert.doesNotMatch(lines.find((l) => String(l.entity_id) === String(typed.data.conversation_id)).detail, /voice/);
  assert.ok(lines.every((l) => !/voice question|typed question/.test(l.detail)), 'the words are never in the audit log');
});

test('opening a chat shows the scrubbed transcript and writes ai.audit.view_conversation every time', async () => {
  answerWith(`Call them on ${PHONE} or mail x@y.com`);
  const r = await ask('rep', { message: `Spoken: lead with number ${PHONE}`, voice: true, lang: 'en' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const before = auditRows('ai.audit.view_conversation').length;
  const one = await h.call('GET', `/api/ai/audit/conversations/${r.data.conversation_id}`, 'admin');
  const two = await h.call('GET', `/api/ai/audit/conversations/${r.data.conversation_id}`, 'admin');
  assert.equal(one.status, 200);
  assert.equal(two.status, 200);
  const views = auditRows('ai.audit.view_conversation');
  assert.equal(views.length, before + 2, 'every opening is recorded');
  assert.equal(views.at(-1).actor_id, h.ids.admin);
  assert.equal(String(views.at(-1).entity_id), String(r.data.conversation_id));

  const d = one.data;
  assert.equal(d.conversation.user_name, 'rep');
  assert.equal(d.messages[0].role, 'user');
  assert.equal(d.messages[0].via, 'voice');
  assert.equal(d.messages[0].lang, 'en');
  assert.equal(d.messages[1].via, null, 'answers have no channel');
  assert.equal(d.usage.length, 1);
  const raw = JSON.stringify(d);
  assert.ok(!raw.includes(PHONE), 'no phone number in the transcript');
  assert.ok(!raw.includes('x@y.com'), 'no email in the transcript');
  assert.match(d.messages[0].text, /\[number hidden\]/);
  assert.match(d.messages[1].text, /\[email hidden\]/);
});

test('a read tool searched by phone: the arguments are stored scrubbed and never returned raw', async () => {
  const ai = scripted([
    () => callTool('search_leads', { source: PHONE, kind: 'all' }),
    () => callTool('search_leads', { text: `+91 ${PHONE}`, kind: 'all' }),
    () => say('No one found.'),
  ]);
  providers.setTestProviders({ claude: ai.provider });
  const r = await ask('rep', { message: 'find the lead whose number I have' });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const stored = h.db.all(`SELECT args, status FROM ai_tool_calls WHERE conversation_id = ? ORDER BY id`, r.data.conversation_id) as any[];
  assert.equal(stored.length, 2);
  assert.ok(stored.every((s) => s.status === 'ok'));
  assert.match(stored[0].args, /\[number hidden\]/);
  assert.match(stored[1].args, /"text":"\[\d+ chars\]"/, 'free text is kept only as its length');
  for (const s of stored) assert.ok(!/\d{6}/.test(s.args), s.args);

  const list = await h.call('GET', `/api/ai/audit/tool-calls?conversation_id=${r.data.conversation_id}`, 'admin');
  assert.equal(list.data.total, 2);
  assert.ok(list.data.rows.every((t: any) => t.kind === 'read' && t.tool === 'search_leads' && t.user_name === 'rep'));
  assert.ok(!JSON.stringify(list.data).includes(PHONE));
  // Even a row written before the fix (raw number in args) is scrubbed on the way out.
  const legacy = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'search_leads', args: JSON.stringify({ source: PHONE }), status: 'ok' });
  const all = await h.call('GET', '/api/ai/audit/tool-calls?tool=search_leads&limit=200', 'admin');
  const back = all.data.rows.find((t: any) => t.id === legacy);
  assert.ok(back && !back.args.includes(PHONE) && back.args.includes('[number hidden]'));
  const csv = await h.call('GET', '/api/ai/audit/export?view=tool_calls&format=csv', 'admin');
  assert.ok(!String(csv.data).includes(PHONE));
  assert.equal((await h.call('GET', '/api/ai/audit/tool-calls?tool=DROP TABLE', 'admin')).status, 400);
});

test('failures list a failed job (with its step), a failed card, a denied tool call and an ok=0 usage row', async () => {
  const job = insert('ai_jobs', { user_id: h.ids.rep, title: 'Morning list', status: 'failed', error: `Could not reach ${PHONE}` });
  insert('ai_job_steps', { job_id: job, idx: 0, kind: 'lookup', label: 'Hot leads', status: 'done' });
  insert('ai_job_steps', { job_id: job, idx: 1, kind: 'ai', label: 'Write it up', status: 'failed' });
  const failedCard = card({ status: 'failed', error: 'The lead changed meanwhile.' });
  card({ status: 'done' });
  const denied = insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'report_summary', status: 'denied', error: 'You do not have permission to do that.' });
  insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'search_leads', status: 'ok' });
  const bad = insert('ai_usage', { user_id: h.ids.rep, purpose: 'voice_stt', provider: 'gemini', model: 'gemini-x', cost_usd: 0.001, ok: 0 });

  const all = (await h.call('GET', '/api/ai/audit/failures?limit=200', 'admin')).data;
  const find = (kind: string, id: number) => all.rows.find((r: any) => r.kind === kind && r.id === id);
  const j = find('job', job);
  assert.ok(j, 'the failed job');
  assert.match(j.what, /Morning list/);
  assert.match(j.what, /Write it up/, 'the failed step is named');
  assert.ok(!j.error.includes(PHONE) && j.error.includes('[number hidden]'));
  assert.ok(find('action', failedCard), 'the failed card');
  assert.ok(find('tool', denied), 'the denied tool call');
  assert.ok(find('usage', bad), 'the AI call that could not be used');
  assert.ok(!all.rows.some((r: any) => r.kind === 'tool' && r.what.startsWith('search_leads')), 'a call that worked is not a failure');
  for (let i = 1; i < all.rows.length; i++) assert.ok(all.rows[i - 1].created_at >= all.rows[i].created_at, 'newest first');

  const jobsOnly = (await h.call('GET', '/api/ai/audit/failures?kind=job', 'admin')).data;
  assert.ok(jobsOnly.rows.length >= 1 && jobsOnly.rows.every((r: any) => r.kind === 'job'));
  const paged = (await h.call('GET', '/api/ai/audit/failures?limit=1&offset=1', 'admin')).data;
  assert.equal(paged.rows.length, 1);
  assert.equal(paged.total, all.total);
});

test('approvals list high-risk and approval cards with who decided, reasons scrubbed', async () => {
  const high = card({ risk: 'high', record_count: 120, status: 'awaiting_approval', reason: `customer asked, call ${PHONE}` });
  const approved = card({ status: 'done', approved_by: h.ids.admin, approved_at: '2026-01-01 10:00:00', decided_by: h.ids.rep, decided_via: 'tap', outcome: 'Done.' });
  const normal = card({ status: 'pending' });
  const all = (await h.call('GET', '/api/ai/audit/approvals?limit=200', 'admin')).data;
  const ids = all.rows.map((r: any) => r.id);
  assert.ok(ids.includes(high) && ids.includes(approved));
  assert.ok(!ids.includes(normal), 'an ordinary card the employee alone decides is not an approval');
  const h1 = all.rows.find((r: any) => r.id === high);
  assert.equal(h1.risk, 'high');
  assert.equal(h1.record_count, 120);
  assert.equal(h1.requester_name, 'rep');
  assert.ok(!h1.reason.includes(PHONE) && h1.reason.includes('[number hidden]'));
  const a1 = all.rows.find((r: any) => r.id === approved);
  assert.equal(a1.approved_by_name, 'Administrator');
  assert.equal(a1.decided_via, 'tap');
  const waiting = (await h.call('GET', '/api/ai/audit/approvals?status=awaiting_approval', 'admin')).data;
  assert.ok(waiting.rows.every((r: any) => r.status === 'awaiting_approval'));
});

test('admin changes list ai.settings with the names of the changed keys, never their text', async () => {
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  const put = await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, max_workflow_steps: 12, audit_retention_days: 400 });
  assert.equal(put.status, 200, JSON.stringify(put.data));
  const line = auditRows('ai.settings').at(-1);
  assert.match(line.detail, /changed: max_workflow_steps, audit_retention_days$/);
  const same = await h.call('PUT', '/api/ai/exec/settings', 'admin', put.data.settings);
  assert.equal(same.status, 200);
  assert.match(auditRows('ai.settings').at(-1).detail, /changed: nothing$/);

  const changes = (await h.call('GET', '/api/ai/audit/changes?limit=200', 'admin')).data;
  const row = changes.rows.find((r: any) => r.id === line.id);
  assert.ok(row, 'listed');
  assert.equal(row.action, 'ai.settings');
  assert.equal(row.actor_name, 'Administrator');
  assert.ok(changes.rows.every((r: any) => /^(ai\.settings|ai\.voice_settings|settings\.ai_provider|settings\.alerts|ai\.command\.|ai\.audit\.)/.test(r.action)));
  assert.ok(!changes.rows.some((r: any) => r.action === 'ai.converse'), 'questions are not admin changes');
  const searched = (await h.call('GET', '/api/ai/audit/changes?q=max_workflow', 'admin')).data;
  assert.ok(searched.rows.some((r: any) => r.id === line.id));
  // % and _ typed in the search are matched as themselves, not as wildcards.
  assert.equal((await h.call('GET', '/api/ai/audit/changes?q=%25%25%25', 'admin')).data.total, 0);
});

test('cost splits speech-to-text from AI answers, and reading aloud costs nothing', async () => {
  h.db.run('DELETE FROM ai_usage');
  insert('ai_usage', { user_id: h.ids.rep, purpose: 'voice_stt', provider: 'gemini', model: 'g', input_tokens: 900, output_tokens: 20, cost_usd: 0.01 });
  insert('ai_usage', { user_id: h.ids.rep, purpose: 'converse', provider: 'claude', model: 'c', input_tokens: 1000, output_tokens: 200, cost_usd: 0.02 });
  insert('ai_usage', { user_id: h.ids.admin, purpose: 'cmd:1', provider: 'claude', model: 'c', input_tokens: 10, output_tokens: 5, cost_usd: 0.03 });
  insert('ai_usage', { user_id: h.ids.rep, purpose: 'converse', provider: 'claude', model: 'c', cost_usd: 5 });
  h.db.run(`UPDATE ai_usage SET created_at = datetime('now', '-400 days') WHERE cost_usd = 5`);
  const c = (await h.call('GET', '/api/ai/audit/cost?days=30', 'admin')).data;
  assert.equal(c.days, 30);
  assert.deepEqual([c.split.stt.calls, c.split.stt.cost_usd, c.split.stt.input_tokens], [1, 0.01, 900]);
  assert.deepEqual([c.split.llm.calls, c.split.llm.cost_usd], [2, 0.05]);
  assert.deepEqual([c.split.tts.calls, c.split.tts.cost_usd], [0, 0]);
  const rep = c.by_user_day.find((r: any) => r.user_id === h.ids.rep);
  assert.deepEqual([rep.calls, rep.cost_usd, rep.stt_cost_usd, rep.llm_cost_usd], [2, 0.03, 0.01, 0.02]);
  assert.equal(rep.user_name, 'rep');
  assert.equal(c.by_month.reduce((n: number, m: any) => n + m.cost_usd, 0).toFixed(2), '0.06', 'the old row is outside the window');
  assert.ok(c.by_user_month.some((r: any) => r.user_id === h.ids.admin && r.llm_cost_usd === 0.03));
  assert.equal((await h.call('GET', '/api/ai/audit/cost?days=9999', 'admin')).data.days, 366);
});

test('CSV export: a real BOM, every cell quoted, formulas made plain, recorded in the audit log, refused to a rep', async () => {
  answerWith('ok');
  const r = await ask('rep', { message: `=HYPERLINK("http://x") call ${PHONE}` });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const before = auditRows('ai.audit.export').length;
  const res = await fetch(`${h.base}/api/ai/audit/export?view=conversations&format=csv`, { headers: { cookie: h.cookie('admin') } });
  assert.equal(res.status, 200);
  assert.match(res.headers.get('content-type') ?? '', /text\/csv/);
  assert.match(res.headers.get('content-disposition') ?? '', /^attachment; filename="archstone-ai-conversations-\d{4}-\d{2}-\d{2}\.csv"$/);
  const bytes = new Uint8Array(await res.arrayBuffer());
  assert.deepEqual([...bytes.slice(0, 3)], [0xef, 0xbb, 0xbf], 'starts with a real UTF-8 BOM');
  const text = new TextDecoder('utf-8', { ignoreBOM: true }).decode(bytes).slice(1);
  const lines = text.split('\r\n');
  assert.equal(lines.at(-1), '', 'every row ends with CRLF');
  assert.ok(lines[0].startsWith('"id","created_at"'), 'a quoted header row');
  const row = lines.find((l) => l.includes('HYPERLINK'))!;
  assert.ok(row, text);
  assert.ok(row.includes(`"'=HYPERLINK(""http://x"") call [number hidden]"`), row);
  assert.ok(!text.includes(PHONE));
  for (const l of lines.slice(0, -1)) assert.match(l, /^"(?:[^"]|"")*"(?:,"(?:[^"]|"")*")*$/, 'every cell is quoted');

  const rows = auditRows('ai.audit.export');
  assert.equal(rows.length, before + 1);
  assert.match(rows.at(-1).detail, /^conversations, \d+ rows$/);
  assert.equal(rows.at(-1).actor_id, h.ids.admin);

  for (const view of ['tool_calls', 'changes', 'failures', 'approvals', 'cost']) {
    const v = await fetch(`${h.base}/api/ai/audit/export?view=${view}&format=csv`, { headers: { cookie: h.cookie('admin') } });
    assert.equal(v.status, 200, view);
    assert.equal((await v.arrayBuffer()).byteLength > 3, true);
  }
  const denied = await fetch(`${h.base}/api/ai/audit/export?view=conversations&format=csv`, { headers: { cookie: h.cookie('rep') } });
  assert.equal(denied.status, 403);
  assert.equal((await h.call('GET', '/api/ai/audit/export?view=leads&format=csv', 'admin')).status, 400);
  assert.equal((await h.call('GET', '/api/ai/audit/export?view=conversations&format=xlsx', 'admin')).status, 400);
  assert.equal(auditRows('ai.audit.export').length, before + 6, 'refused downloads are not recorded');

  const { csvCell } = await import('../server/services/exportFile.ts');
  for (const start of ['=', '+', '-', '@', '\t', '\r']) assert.equal(csvCell(`${start}1`), `"'${start}1"`);
  assert.equal(csvCell(null), '""');
  assert.equal(csvCell('a "b"'), '"a ""b"""');
});

test('retention: 0 keeps every log, 100 deletes older than 100 days, never newer than 62; old chats go too', async () => {
  h.db.run('DELETE FROM ai_tool_calls');
  h.db.run('DELETE FROM ai_usage');
  const at = (days: number) => `datetime('now', '-${days} days')`;
  for (const d of [10, 70, 120]) {
    h.db.run(`INSERT INTO ai_tool_calls(user_id, tool, status, created_at) VALUES(?, 'search_leads', 'ok', ${at(d)})`, h.ids.rep);
    h.db.run(`INSERT INTO ai_usage(user_id, provider, model, cost_usd, created_at) VALUES(?, 'claude', 'c', 0.01, ${at(d)})`, h.ids.rep);
  }
  const oldChat = insert('ai_conversations', { user_id: h.ids.rep, title: 'ancient' });
  h.db.run(`UPDATE ai_conversations SET updated_at = ${at(400)} WHERE id = ?`, oldChat);
  const count = (t: string) => h.db.get(`SELECT COUNT(*) n FROM ${t}`).n as number;
  const auditBefore = count('audit_log');
  const purges = () => auditRows('ai.audit.purge').length;
  const base = settings.execSettings();
  assert.equal(base.audit_retention_days, 0, 'keep for ever by default');

  const p0 = purges();
  const keep = auditSvc.pruneAiAudit({ ...base, audit_retention_days: 0 });
  assert.deepEqual([keep.tool_calls, keep.usage], [0, 0]);
  assert.equal(keep.chats, 1, 'old chats are pruned by the scheduler too (retention_days)');
  assert.ok(!h.db.get('SELECT 1 AS x FROM ai_conversations WHERE id = ?', oldChat));
  assert.equal(count('ai_tool_calls'), 3);
  assert.equal(count('ai_usage'), 3);
  assert.equal(purges(), p0 + 1, 'the deleted chat is recorded');

  const hundred = auditSvc.pruneAiAudit({ ...base, audit_retention_days: 100 });
  assert.deepEqual([hundred.tool_calls, hundred.usage], [1, 1]);
  assert.equal(count('ai_tool_calls'), 2);
  const purge = auditRows('ai.audit.purge').at(-1);
  assert.match(purge.detail, /tool calls 1, cost rows 1/);
  assert.equal(purge.actor_id, null);

  const thirty = auditSvc.pruneAiAudit({ ...base, audit_retention_days: 30 });
  assert.deepEqual([thirty.tool_calls, thirty.usage], [1, 1], '30 days counts as 62: the 70-day rows go, the 10-day rows stay');
  assert.equal(count('ai_tool_calls'), 1);
  assert.equal(count('ai_usage'), 1);

  const p1 = purges();
  const nothing = auditSvc.pruneAiAudit({ ...base, audit_retention_days: 30 });
  assert.deepEqual([nothing.chats, nothing.tool_calls, nothing.usage], [0, 0, 0]);
  assert.equal(purges(), p1, 'nothing deleted, nothing recorded');
  assert.ok(count('audit_log') >= auditBefore, 'the audit log itself is never pruned');

  const view = (await h.call('GET', '/api/ai/audit/retention', 'admin')).data;
  assert.deepEqual(view.settings, { retention_days: base.retention_days, audit_retention_days: 0 });
  assert.deepEqual(view.tables.map((t: any) => t.name), ['ai_conversations', 'ai_messages', 'ai_tool_calls', 'ai_usage', 'ai_pending_actions', 'ai_jobs']);
  assert.equal(view.tables.find((t: any) => t.name === 'ai_tool_calls').rows, 1);

  // The hourly runner does the work at most once an hour.
  const first = auditSvc.pruneAiAuditHourly(Date.now() + 10 * 3600_000);
  assert.ok(first);
  assert.equal(auditSvc.pruneAiAuditHourly(Date.now() + 10 * 3600_000 + 1000), null);
});

test('settings outside the allowed ranges are refused and older saved settings still read', async () => {
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  for (const bad of [{ audit_retention_days: -1 }, { audit_retention_days: 4000 }, { max_workflow_steps: 0 }, { max_workflow_steps: 41 }, { max_concurrent_per_user: 0 }, { user_monthly_budget_usd: 20000 }]) {
    assert.equal((await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...state.settings, ...bad })).status, 400, JSON.stringify(bad));
  }
  // An older screen that does not send the new keys still saves, and the defaults apply.
  const old = { ...state.settings };
  for (const k of ['user_monthly_budget_usd', 'max_conversation_minutes', 'max_workflow_steps', 'max_concurrent_per_user', 'max_concurrent_total', 'audit_retention_days']) delete old[k];
  const saved = await h.call('PUT', '/api/ai/exec/settings', 'admin', old);
  assert.equal(saved.status, 200, JSON.stringify(saved.data));
  assert.deepEqual(
    [saved.data.settings.user_monthly_budget_usd, saved.data.settings.max_conversation_minutes, saved.data.settings.max_workflow_steps, saved.data.settings.max_concurrent_per_user, saved.data.settings.max_concurrent_total, saved.data.settings.audit_retention_days],
    [0, 0, 10, 2, 0, 0],
  );
  assert.equal(typeof saved.data.running, 'number');
  assert.deepEqual(Object.keys(saved.data.budget).sort(), ['month', 'today', 'user_month', 'user_today']);
});

test('review fixes: numeric phone args, the usage list and a title cut through a phone number never show the number', async () => {
  const { storedArgs } = await import('../server/services/aiExec/scrub.ts');
  const args = JSON.parse(storedArgs({ query: 9876543210, phone: 919876543210, limit: 5 }));
  assert.equal(args.query, '[number hidden]');
  assert.equal(args.phone, '[number hidden]');
  assert.equal(args.limit, 5, 'ordinary numbers stay numbers');

  // The older usage list (open to anyone with "Change settings") scrubs args and errors written before the fix.
  insert('ai_tool_calls', { user_id: h.ids.rep, tool: 'search_leads', args: JSON.stringify({ query: PHONE }), status: 'error', error: `No lead ${PHONE}` });
  const usageView = await h.call('GET', '/api/ai/exec/usage', 'head');
  assert.equal(usageView.status, 200, JSON.stringify(usageView.data));
  assert.ok(usageView.data.recent_tool_calls.length > 0);
  assert.ok(!JSON.stringify(usageView.data.recent_tool_calls).includes(PHONE));

  // A chat title is the first 80 characters of the question, so a number can be cut in half at the end.
  const long = `please find the customer who called yesterday about the flat, number is +91 98765 43210`;
  const title = long.slice(0, 80);
  assert.match(title, /\d{4}$/, 'the cut leaves part of the number');
  const conv = insert('ai_conversations', { user_id: h.ids.rep, title });
  const list = await h.call('GET', '/api/ai/audit/conversations?limit=200', 'admin');
  const row = list.data.rows.find((c: any) => c.id === conv);
  assert.ok(row && !/\d{4}/.test(row.title) && row.title.endsWith('[number hidden]'), row?.title);
  const one = await h.call('GET', `/api/ai/audit/conversations/${conv}`, 'admin');
  assert.ok(!/\d{4}/.test(one.data.conversation.title));
  const csv = await h.call('GET', '/api/ai/audit/export?view=conversations&format=csv', 'admin');
  assert.ok(!String(csv.data).includes('98765'));
});
