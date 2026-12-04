// Release D tools: list_staff (who the person works with, no contact details), get_bookings date filters, and the
// send_report change (same recipients rule as a note to staff, nothing sent before the Yes, honest per-channel result).
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-tools-d');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let orchestrator: typeof import('../server/services/aiExec/orchestrator.ts');
let actions: typeof import('../server/services/aiExec/actions.ts');
let settings: typeof import('../server/services/aiExec/settings.ts');
let auth: typeof import('../server/auth.ts');
let seed = 9720000000;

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
const ask = (who: string, body: Record<string, unknown>) => h.call('POST', '/api/ai/converse', who, body);
const user = (who: string) => auth.userById(h.ids[who])!;
/** Runs one read tool as this person, the way the AI does (logged, checked, results made safe). */
function look(who: string, name: string, args: Record<string, unknown> = {}) {
  const r = orchestrator.runTool(user(who), { id: 't1', name, args }, settings.execSettings(), null);
  return { ...r, data: r.ok ? JSON.parse(r.content) : null };
}
function enable(tools = ['send_report', 'message_staff']) {
  h.db.setSetting('ai_exec', { writes_enabled: true, tools: Object.fromEntries(tools.map((n) => [n, { enabled: true, roles: [] }])) });
}

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  orchestrator = await import('../server/services/aiExec/orchestrator.ts');
  actions = await import('../server/services/aiExec/actions.ts');
  settings = await import('../server/services/aiExec/settings.ts');
  auth = await import('../server/auth.ts');
  // head (site head) > boss (closing manager) > rep, rep2 (telecallers). outsider: no manager. gone: inactive, in the team.
  await h.addUser('head', 'site_head');
  await h.addUser('boss', 'closing_manager');
  await h.addUser('rep', 'telecaller');
  await h.addUser('rep2', 'telecaller');
  await h.addUser('outsider', 'telecaller');
  await h.addUser('gone', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.head, h.ids.boss);
  h.db.run('UPDATE users SET manager_id = ? WHERE id IN (?, ?, ?)', h.ids.boss, h.ids.rep, h.ids.rep2, h.ids.gone);
  h.db.run(`UPDATE users SET status = 'inactive' WHERE id = ?`, h.ids.gone);
  h.db.run(`UPDATE users SET phone = '+919999911111' WHERE id = ?`, h.ids.boss);
  // send_report needs reports.view, which a telecaller does not have by default.
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'reports.view', 1)`, h.ids.rep);
});
after(() => { providers.setTestProviders({}); h.stop(); });
beforeEach(() => {
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  h.db.run(`UPDATE ai_pending_actions SET status = 'cancelled' WHERE status IN ('pending','awaiting_approval')`);
});

// ---------- list_staff ----------
test('list_staff: everyone sees themselves, their managers and their team; an admin sees every active person', () => {
  const people = (who: string, args = {}) => look(who, 'list_staff', args).data.people.map((p: any) => [p.id, p.relation]).sort((a: any, b: any) => a[0] - b[0]);
  const { ids } = h;
  assert.deepEqual(people('rep'), [[ids.head, 'manager'], [ids.boss, 'manager'], [ids.rep, 'self']].sort((a: any, b: any) => a[0] - b[0]));
  assert.deepEqual(people('boss'), [[ids.head, 'manager'], [ids.boss, 'self'], [ids.rep, 'team'], [ids.rep2, 'team']].sort((a: any, b: any) => a[0] - b[0]));
  assert.deepEqual(people('head'), [[ids.head, 'self'], [ids.boss, 'team'], [ids.rep, 'team'], [ids.rep2, 'team']].sort((a: any, b: any) => a[0] - b[0]));
  assert.deepEqual(people('outsider'), [[ids.outsider, 'self']]);
  const admin = people('admin');
  for (const who of ['admin', 'head', 'boss', 'rep', 'rep2', 'outsider']) assert.ok(admin.some(([id]: any) => id === ids[who]), who);
  assert.ok(!admin.some(([id]: any) => id === ids.gone), 'an inactive person is never listed');
  assert.ok(admin.filter(([id]: any) => id !== ids.admin).every(([, rel]: any) => rel === 'other'));
  // Filters: role and part of a name.
  assert.deepEqual(look('boss', 'list_staff', { role: 'telecaller' }).data.people.map((p: any) => p.id).sort(), [ids.rep, ids.rep2].sort());
  assert.deepEqual(look('admin', 'list_staff', { text: 'OUTSID' }).data.people.map((p: any) => p.id), [ids.outsider]);
  assert.equal(look('boss', 'list_staff', { role: 'pilot' }).ok, false, 'a role that does not exist is refused');
  assert.equal(look('boss', 'list_staff', { text: 'x'.repeat(61) }).ok, false);
});

test('list_staff: no phone numbers or emails, and the ids count as people seen (provenance)', async () => {
  const r = look('admin', 'list_staff');
  for (const p of r.data.people) assert.deepEqual(Object.keys(p).sort(), ['active', 'id', 'name', 'relation', 'role']);
  assert.ok(!r.content.includes('@'));
  assert.ok(!r.content.includes('+91'));
  assert.ok(!r.content.includes('9999911111'));
  const prov = actions.newProvenance('');
  actions.collectSeenIds('list_staff', r.data, prov);
  assert.ok(prov.seenPeople.has(h.ids.outsider));
  assert.equal(prov.seenLeads.size, 0);
  // Through the AI: a telecaller's model gets the same safe list.
  const fake = scripted([() => callTool('list_staff', {}), () => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  const a = await ask('rep', { message: 'who is my manager?' });
  assert.equal(a.status, 200, JSON.stringify(a.data));
  const content = lastToolResult(fake.seen[1])[0].content;
  assert.ok(!content.includes('@') && !content.includes('+91'));
  assert.deepEqual(JSON.parse(content).people.map((p: any) => p.relation).sort(), ['manager', 'manager', 'self']);
});

// ---------- get_bookings dates ----------
test('get_bookings: from and to are India days, inclusive; without them nothing changes', () => {
  const project = h.db.run(`INSERT INTO projects(name) VALUES('Date Towers')`).id;
  const istDate = (days: number) => new Date(Date.now() + 330 * 60000 + days * 86400000).toISOString().slice(0, 10);
  /** Stored UTC time of an India day and time. */
  const utc = (day: string, hhmm: string) => new Date(Date.parse(`${day}T${hhmm}:00+05:30`)).toISOString().slice(0, 19).replace('T', ' ');
  const book = (createdAt: string) => {
    const lead = h.db.run(`INSERT INTO leads(name, phone, source) VALUES(?, ?, 'Website')`, `Buyer ${seed}`, `+91${seed++}`).id;
    const unit = h.db.run(`INSERT INTO units(project_id, floor, number) VALUES(?, 1, ?)`, project, `D${seed++}`).id;
    return h.db.run('INSERT INTO bookings(lead_id, unit_id, amount_lakhs, created_at) VALUES(?, ?, 50, ?)', lead, unit, createdAt).id as number;
  };
  const y = istDate(-1);
  const t = istDate(0);
  const old = book(utc(istDate(-10), '12:00'));
  const yEarly = book(utc(y, '00:10'));        // 18:40 UTC the day before y
  const yLate = book(utc(y, '23:50'));         // still y in India
  const today = book(utc(t, '00:05'));
  const ids = (args: Record<string, unknown>) => look('admin', 'get_bookings', { project_id: project, limit: 25, ...args }).data.bookings.map((b: any) => b.id).sort();
  assert.deepEqual(ids({}), [old, yEarly, yLate, today].sort(), 'no dates: every booking, as before');
  assert.equal(look('admin', 'get_bookings', { project_id: project }).data.total, 4);
  assert.deepEqual(ids({ from: y, to: y }), [yEarly, yLate].sort());
  assert.deepEqual(ids({ from: y }), [yEarly, yLate, today].sort());
  assert.deepEqual(ids({ to: y }), [old, yEarly, yLate].sort());
  assert.deepEqual(ids({ from: t, to: t }), [today]);
  assert.equal(look('admin', 'get_bookings', { project_id: project, from: y, to: y }).data.total, 2, 'the total follows the dates too');
  assert.equal(look('admin', 'get_bookings', { from: '2026-02-30' }).ok, false, 'not a real date');
  assert.equal(look('admin', 'get_bookings', { from: 'yesterday' }).ok, false);
  // Still not for a telecaller.
  assert.equal(look('rep', 'get_bookings', { from: y }).ok, false);
});

// ---------- send_report ----------
test('send_report is off by default, needs the master switch, its own switch and reports.view', async () => {
  // Default settings: not offered, and a forced call is refused.
  let fake = scripted([() => callTool('send_report', { to: 'manager' }), () => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  await ask('rep', { message: 'send my report to my manager' });
  assert.ok(!fake.seen[0].tools.some((t) => t.name === 'send_report'));
  assert.match(lastToolResult(fake.seen[1])[0].content, /Changes by the AI are switched off/);
  // Master on, tool not switched on.
  enable(['create_followup']);
  fake = scripted([() => callTool('send_report', { to: 'manager' }), () => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  await ask('rep', { message: 'send my report to my manager' });
  assert.ok(!fake.seen[0].tools.some((t) => t.name === 'send_report'));
  assert.match(lastToolResult(fake.seen[1])[0].content, /This change is switched off/);
  // Switched on: offered to someone with reports.view, never to someone without it.
  enable();
  fake = scripted([() => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  await ask('rep', { message: 'hello' });
  assert.ok(fake.seen[0].tools.some((t) => t.name === 'send_report'));
  fake = scripted([() => callTool('send_report', { to: 'manager' }), () => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  await ask('rep2', { message: 'send my report to my manager' });
  assert.ok(!fake.seen[0].tools.some((t) => t.name === 'send_report'));
  assert.match(lastToolResult(fake.seen[1])[0].content, /You do not have permission/);
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM ai_pending_actions WHERE tool = 'send_report' AND status = 'pending'`).n, 0);
  // The Command Center lists it as a change tool, off.
  const state = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  const fresh = (await h.call('GET', '/api/ai/exec/settings', 'admin')).data;
  assert.ok(state.tools.some((t: any) => t.name === 'send_report' && t.kind === 'write'));
  assert.equal(fresh.settings.writes_enabled, false);
  assert.equal(fresh.settings.tools.send_report, undefined);
});

test('send_report: a non-admin may send only to their manager chain or their team', async () => {
  enable();
  const tryTo = async (who: string, args: Record<string, unknown>) => {
    const fake = scripted([() => callTool('send_report', args), () => say('ok')]);
    providers.setTestProviders({ claude: fake.provider });
    const r = await ask(who, { message: 'send the report to rep2 and outsider and boss' });
    assert.equal(r.status, 200, JSON.stringify(r.data));
    return { r, result: fake.seen[1] ? lastToolResult(fake.seen[1])[0] : null };
  };
  // A peer, or someone outside: refused, no card.
  let t = await tryTo('rep', { to: 'people', user_ids: [h.ids.rep2] });
  assert.equal(t.r.data.action, undefined);
  assert.match(t.result!.content, /only your manager and your team/);
  t = await tryTo('rep', { to: 'people', user_ids: [h.ids.outsider] });
  assert.equal(t.r.data.action, undefined);
  // An outsider has no manager at all.
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'reports.view', 1)`, h.ids.outsider);
  t = await tryTo('outsider', { to: 'manager' });
  assert.equal(t.r.data.action, undefined);
  assert.match(t.result!.content, /You have no manager set/);
  // to: people needs the people.
  t = await tryTo('boss', { to: 'people' });
  assert.equal(t.r.data.action, undefined);
  assert.match(t.result!.content, /Choose who gets the report/);
  // A manager to their team: a card for both.
  t = await tryTo('boss', { to: 'people', user_ids: [h.ids.rep2, h.ids.rep], period: 'weekly' });
  const card = t.r.data.action;
  assert.ok(card, JSON.stringify(t.r.data));
  assert.equal(card.count, 2);
  assert.match(card.summary, /^Send the weekly report to /);
  assert.deepEqual(card.records.map((r: any) => r.user_id).sort(), [h.ids.rep, h.ids.rep2].sort());
});

test('send_report: the card sends nothing; the Yes sends it and says honestly what went out on each channel', async () => {
  enable();
  h.db.setSetting('report_schedule', { daily: false, weekly: false, hour: 9, email: true, whatsapp: false });
  const runsBefore = h.db.get('SELECT COUNT(*) n FROM report_runs').n;
  const notesBefore = h.db.get('SELECT COUNT(*) n FROM notifications WHERE user_id = ?', h.ids.boss).n;
  const fake = scripted([() => callTool('send_report', { to: 'manager' }), () => say('should not be used')]);
  providers.setTestProviders({ claude: fake.provider });
  const r = await ask('rep', { message: 'send my report to my manager' });
  const card = r.data.action;
  assert.ok(card, JSON.stringify(r.data));
  assert.equal(card.tool, 'send_report');
  assert.equal(card.summary, 'Send the daily report to boss');
  assert.equal(card.count, 1);
  assert.deepEqual(card.records.map((x: any) => x.user_id), [h.ids.boss]);
  assert.deepEqual(card.warnings, ['Each person gets the report for what they can see in the CRM.']);
  assert.equal(card.risk, 'normal');
  assert.equal(fake.seen.length, 1);
  // Prepared, not sent.
  assert.equal(h.db.get('SELECT COUNT(*) n FROM report_runs').n, runsBefore);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM notifications WHERE user_id = ?', h.ids.boss).n, notesBefore);
  assert.ok(!JSON.stringify(card).includes('9999911111'), 'no phone on the card');

  const yes = await h.call('POST', `/api/ai/actions/${card.id}/confirm`, 'rep', { key: card.key, via: 'tap' });
  assert.equal(yes.status, 200, JSON.stringify(yes.data));
  assert.equal(yes.data.action.status, 'done');
  // In the app it was sent; email is not set up on this server, and the text says so.
  assert.equal(yes.data.action.outcome, 'Done: the daily report was sent. boss: in the app sent, email not set up.');
  const runs = h.db.all('SELECT user_id, channel, status, period FROM report_runs WHERE id > (SELECT COALESCE(MAX(id), 0) - 2 FROM report_runs) ORDER BY id').map((x: any) => ({ ...x }));
  assert.deepEqual(runs, [
    { user_id: h.ids.boss, channel: 'app', status: 'sent', period: 'daily' },
    { user_id: h.ids.boss, channel: 'email', status: 'not set up', period: 'daily' },
  ]);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM notifications WHERE user_id = ?', h.ids.boss).n, notesBefore + 1);
  const audit = h.db.get(`SELECT detail FROM audit_log WHERE action = 'report.send_to' ORDER BY id DESC LIMIT 1`) as any;
  assert.match(audit.detail, new RegExp(`^daily report to ${h.ids.boss}; sent in the app to ${h.ids.boss}; AI action #${card.id}$`));
  // A replayed Yes sends nothing again.
  const again = await h.call('POST', `/api/ai/actions/${card.id}/confirm`, 'rep', { key: card.key, via: 'tap' });
  assert.equal(again.data.replayed, true);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM report_runs').n, runsBefore + 2);
});

test('message_staff still uses the same recipients rule (unchanged by the shared helper)', async () => {
  enable();
  const fake = scripted([() => callTool('message_staff', { to: 'people', user_ids: [h.ids.rep2], text: 'Please call back' }), () => say('ok')]);
  providers.setTestProviders({ claude: fake.provider });
  const r = await ask('rep', { message: 'tell rep2 to call back' });
  assert.equal(r.data.action, undefined);
  assert.match(lastToolResult(fake.seen[1])[0].content, /You can message only your manager and your team\./);
});
