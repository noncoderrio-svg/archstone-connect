// Release D: custom commands. Checking a command (validateDef), the admin routes (create, save, test, publish, switch
// off, delete), which version runs, and matching an employee's message to a command (plain server code, no AI call).
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-commands');
let h: Harness;
let providers: typeof import('../server/services/aiExec/providers.ts');
let routes: typeof import('../server/routes/aiExec.ts');
let commands: typeof import('../server/services/aiExec/commands.ts');
let jobs: typeof import('../server/services/aiExec/jobs.ts');
let auth: typeof import('../server/auth.ts');

type Req = import('../server/services/aiExec/providers.ts').ModelRequest;
type Reply = import('../server/services/aiExec/providers.ts').ModelReply;
const usage = { input: 1000, output: 200, cacheRead: 500, cacheWrite: 0 };
const say = (text: string): Reply => ({ provider: 'claude', model: 'claude-opus-5-5', text, calls: [], raw: [{ type: 'text', text }], stop: 'end', usage });
function scripted(steps: ((req: Req) => Reply | Promise<Reply>)[]) {
  const seen: Req[] = []; let i = 0;
  return { seen, provider: { name: 'claude' as const, ready: () => true,
    call: async (req: Req) => { seen.push(structuredClone(req)); const step = steps[Math.min(i++, steps.length - 1)]; return step(req); } } };
}

/** A small valid command; fields can be replaced. */
function def(over: Record<string, unknown> = {}) {
  return {
    name: 'Hot list', triggers: ['show my hot list'], description: 'Your hot leads', instructions: '',
    steps: [{ kind: 'lookup', tool: 'get_hot_leads', args: { limit: 5 } }, { kind: 'ai', instructions: 'Summarise.', tools: [] }],
    ...over,
  };
}
const ai = (instructions = 'Answer.', tools: string[] = []) => ({ kind: 'ai', instructions, tools });
const errorOf = (r: { data: any }) => String(r.data?.error ?? JSON.stringify(r.data));

const create = (d: unknown, who = 'admin') => h.call('POST', '/api/ai/commands', who, { def: d });
/** Creates, tests (fake AI) and publishes a command. Returns its id. */
async function live(d: unknown): Promise<number> {
  const c = await create(d);
  assert.equal(c.status, 200, JSON.stringify(c.data));
  await testAndPublish(c.data.command.id);
  return c.data.command.id;
}
async function testAndPublish(id: number) {
  providers.setTestProviders({ claude: scripted([() => say('test ok')]).provider });
  const t = await h.call('POST', `/api/ai/commands/${id}/test`, 'admin', {});
  assert.equal(t.status, 200, JSON.stringify(t.data));
  await jobs.aiJobsTick();
  const done = (await h.call('GET', `/api/ai/jobs/${t.data.job.id}`, 'admin')).data.job;
  assert.equal(done.status, 'done', JSON.stringify(done));
  const p = await h.call('POST', `/api/ai/commands/${id}/publish`, 'admin');
  assert.equal(p.status, 200, JSON.stringify(p.data));
}
const user = (who: string) => auth.userById(h.ids[who])!;

before(async () => {
  h = await startHarness(dir);
  providers = await import('../server/services/aiExec/providers.ts');
  routes = await import('../server/routes/aiExec.ts');
  commands = await import('../server/services/aiExec/commands.ts');
  jobs = await import('../server/services/aiExec/jobs.ts');
  auth = await import('../server/auth.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('closer', 'closing_manager');
});
after(() => { providers.setTestProviders({}); h.stop(); });
beforeEach(async () => {
  await jobs.aiJobsTick();
  routes.clearAiRateLimits();
  h.db.run('DELETE FROM ai_usage');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);
  h.db.run('DELETE FROM ai_jobs');
  // Every test starts with no commands, so phrases never clash between tests.
  h.db.run('DELETE FROM ai_commands');
});

// ---------- validateDef ----------
test('validateDef: unknown tools, change tools in look-ups, bad settings, date words', () => {
  const v = (d: unknown) => () => commands.validateDef(d, { userId: h.ids.admin });
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'run_sql', args: {} }, ai()] })), /Step 1: choose a look-up\. There is no tool "run_sql"/);
  assert.throws(v(def({ steps: [ai('x', ['delete_lead'])] })), /Step 1: there is no tool "delete_lead"/);
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'assign_leads', args: {} }, ai()] })), /Step 1: .* makes changes, so it cannot be a look-up step/);
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'get_hot_leads', args: { limit: 'ten' } }, ai()] })), /Step 1: the settings for "Hot leads" are not valid \(limit/);
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'get_hot_leads', args: { limit: 5 } }, { kind: 'lookup', tool: 'get_bookings', args: { from: 'yesterday' } }, ai()] })), /Step 2: the settings for "Bookings" are not valid \(from/);
  // Date words: unknown, out of range, badly written.
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'get_bookings', args: { from: '{{someday}}' } }, ai()] })), /Step 1: "\{\{someday\}\}" is not a known word/);
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'get_bookings', args: { from: '{{days_ago:400}}' } }, ai()] })), /Step 1: .*not a known word/);
  assert.throws(v(def({ steps: [{ kind: 'lookup', tool: 'get_bookings', args: { from: '{{today}' } }, ai()] })), /Step 1: A \{\{word\}\} is not written properly/);
  // Good date words pass, and are stored as written (filled in at run time).
  const ok = commands.validateDef(def({ steps: [{ kind: 'lookup', tool: 'get_bookings', args: { from: '{{days_ago:7}}', to: '{{today}}' } }, ai()] }), { userId: h.ids.admin });
  assert.deepEqual((ok.steps[0] as any).args, { from: '{{days_ago:7}}', to: '{{today}}' });
});

test('date words: India dates, week and month start, {{me}} as a number when it is the whole value', () => {
  const r = commands.resolveTemplates({
    a: '{{today}}', b: '{{yesterday}}', c: '{{tomorrow}}', d: '{{days_ago:0}}', e: '{{days_ago:30}}', f: '{{week_start}}', g: '{{month_start}}',
    me: '{{me}}', note: 'owner {{me}} on {{today}}', list: ['{{yesterday}}'], n: 5,
  }, 42, '2026-12-04') as Record<string, unknown>;
  assert.deepEqual(r, {
    a: '2026-12-04', b: '2026-12-03', c: '2026-12-05', d: '2026-12-04', e: '2026-11-04', f: '2026-11-30', g: '2026-12-01',
    me: 42, note: 'owner 42 on 2026-12-04', list: ['2026-12-03'], n: 5,
  });
  assert.equal(commands.resolveTemplates('{{week_start}}', 1, '2026-11-30'), '2026-11-30', 'a Monday is its own week start');
  assert.equal(commands.resolveTemplates('{{week_start}}', 1, '2026-12-06'), '2026-11-30', 'Sunday belongs to the week before');
  assert.equal(commands.resolveTemplates('{{yesterday}}', 1, '2026-03-01'), '2026-02-28');
});

test('validateDef: the last step writes the answer, at most 4 AI steps and 10 steps, change tools need changes per run', () => {
  const v = (d: unknown) => () => commands.validateDef(d, { userId: h.ids.admin });
  assert.throws(v(def({ steps: [ai(), { kind: 'lookup', tool: 'get_hot_leads', args: {} }] })), /The last step must be an AI step/);
  assert.throws(v(def({ steps: [ai(), ai(), ai(), ai(), ai()] })), /at most 4 AI steps/);
  assert.throws(v(def({ steps: [...Array.from({ length: 10 }, () => ({ kind: 'lookup', tool: 'get_hot_leads', args: {} })), ai()] })), /1 to 10 steps/);
  assert.throws(v(def({ steps: [] })), /1 to 10 steps/);
  assert.throws(v(def({ steps: [ai('x', ['create_followup'])] })), /makes changes, so set "changes per run" above 0/);
  const w = commands.validateDef(def({ max_changes: 1, steps: [ai('x', ['create_followup', 'get_hot_leads', 'create_followup'])] }), { userId: h.ids.admin });
  assert.deepEqual((w.steps[0] as any).tools, ['create_followup', 'get_hot_leads'], 'duplicates dropped');
  assert.throws(v(def({ max_changes: 4 })), /changes per run \(0 to 3\)/);
  assert.throws(v(def({ max_tool_calls: 0 })), /look-ups per AI step/);
  assert.throws(v(def({ max_minutes: 31 })), /time limit/);
});

test('validateDef: phrases are normalised and deduplicated, names and roles are checked', () => {
  const d = commands.validateDef(def({ name: '  Morning\n summary ', triggers: ['Good Morning, CRM!', 'good morning crm', 'शुभ प्रभात।'], roles: ['telecaller', 'telecaller'] }), { userId: h.ids.admin });
  assert.equal(d.name, 'Morning summary');
  assert.deepEqual(d.triggers, ['good morning crm', 'शुभ प्रभात']);
  assert.deepEqual(d.roles, ['telecaller']);
  assert.throws(() => commands.validateDef(def({ roles: ['pilot'] })), /"pilot" is not a role/);
  assert.throws(() => commands.validateDef(def({ triggers: [] })), /Add 1 to 5 phrases/);
  assert.throws(() => commands.validateDef(def({ triggers: ['a', 'b', 'c', 'd', 'e', 'f'].map((x) => `${x}${x}${x} phrase`) })), /Add 1 to 5 phrases/);
  assert.throws(() => commands.validateDef(def({ triggers: ['hi'] })), /must be 3 to 80 characters/);
  assert.throws(() => commands.validateDef(def({ name: 'x' })), /name of 2 to 60/);
  assert.throws(() => commands.validateDef(def({ description: 'd'.repeat(201) })), /description under 200/);
  // Control characters never get stored.
  const clean = commands.validateDef(def({ instructions: 'Be brief.\u0008\u0007 Thanks.' }));
  assert.equal(clean.instructions, 'Be brief. Thanks.');
});

test('a phrase used by another command that is not switched off is refused (400 with the owner name)', async () => {
  const first = await create(def({ name: 'First one', triggers: ['good morning crm'] }));
  assert.equal(first.status, 200, JSON.stringify(first.data));
  const clash = await create(def({ name: 'Second one', triggers: ['Good morning, CRM!'] }));
  assert.equal(clash.status, 400);
  assert.equal(errorOf(clash), 'The phrase "good morning crm" is already used by "First one".');
  // Saving the same command again with its own phrase is fine.
  assert.equal((await h.call('PUT', `/api/ai/commands/${first.data.command.id}`, 'admin', { def: def({ name: 'First one', triggers: ['good morning crm'], description: 'changed' }) })).status, 200);
  // Switched off: the phrase is free again.
  assert.equal((await h.call('POST', `/api/ai/commands/${first.data.command.id}/disable`, 'admin')).status, 200);
  const second = await create(def({ name: 'Second one', triggers: ['good morning crm'] }));
  assert.equal(second.status, 200, JSON.stringify(second.data));
  // ...and the first cannot be switched back on while its phrase is taken.
  const back = await h.call('POST', `/api/ai/commands/${first.data.command.id}/enable`, 'admin');
  assert.equal(back.status, 409);
  assert.match(errorOf(back), /now used by "Second one"/);
});

test('validateDef does not check the admin own tool rights: an admin may build a command for telecallers', () => {
  const d = commands.validateDef(def({ roles: ['telecaller'], max_changes: 1, steps: [{ kind: 'lookup', tool: 'get_followups', args: { view: 'overdue' } }, ai('x', ['create_followup'])] }), { userId: h.ids.admin });
  assert.equal(d.steps.length, 2);
});

// ---------- Admin routes ----------
test('the command routes need settings.manage', async () => {
  const id = (await create(def())).data.command.id;
  const routesToTry: [string, string, unknown?][] = [
    ['GET', '/api/ai/commands'],
    ['POST', '/api/ai/commands', { def: def({ triggers: ['another phrase'] }) }],
    ['PUT', `/api/ai/commands/${id}`, { def: def() }],
    ['POST', `/api/ai/commands/${id}/test`, {}],
    ['POST', `/api/ai/commands/${id}/publish`],
    ['POST', `/api/ai/commands/${id}/disable`],
    ['POST', `/api/ai/commands/${id}/enable`],
    ['DELETE', `/api/ai/commands/${id}`],
    ['GET', '/api/ai/jobs/all'],
  ];
  for (const [method, path, body] of routesToTry) {
    for (const who of ['rep', 'closer']) {
      const r = await h.call(method, path, who, body);
      assert.equal(r.status, 403, `${who} ${method} ${path}: ${JSON.stringify(r.data)}`);
    }
  }
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_commands').n, 1, 'nothing was created by a non-admin');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM ai_jobs').n, 0, 'no test run was started by a non-admin');
  const list = await h.call('GET', '/api/ai/commands', 'admin');
  assert.equal(list.status, 200);
  assert.equal(list.data.commands.length, 1);
  assert.ok(list.data.tools.some((t: any) => t.name === 'get_hot_leads' && t.kind === 'read'));
  assert.ok(list.data.tools.some((t: any) => t.name === 'send_report' && t.kind === 'write'));
  // Audit rows carry ids only.
  const audit = h.db.get(`SELECT detail FROM audit_log WHERE action = 'ai.command.create' ORDER BY id DESC LIMIT 1`) as any;
  assert.equal(audit.detail, `command #${id}`);
});

test('publish needs a passing test of the same version; a failed test or a later edit means test again', async () => {
  const c = await create(def());
  const id = c.data.command.id;
  assert.equal(c.data.command.version, 1);
  assert.equal(c.data.command.status, 'draft');
  let p = await h.call('POST', `/api/ai/commands/${id}/publish`, 'admin');
  assert.equal(p.status, 409);
  assert.equal(errorOf(p), 'Test this version first.');

  // A test that fails (the AI breaks) does not mark the version tested.
  providers.setTestProviders({ claude: { name: 'claude', ready: () => true, call: async () => { throw new Error('boom'); } } as any });
  const bad = await h.call('POST', `/api/ai/commands/${id}/test`, 'admin', {});
  assert.equal(bad.status, 200, JSON.stringify(bad.data));
  assert.equal(bad.data.job.dry_run, true);
  await jobs.aiJobsTick();
  assert.equal((await h.call('GET', `/api/ai/jobs/${bad.data.job.id}`, 'admin')).data.job.status, 'failed');
  assert.equal(commands.commandRow(id).tested_version, null);
  assert.equal((await h.call('POST', `/api/ai/commands/${id}/publish`, 'admin')).status, 409);

  await testAndPublish(id);
  let row = commands.commandRow(id);
  assert.equal(row.status, 'published');
  assert.equal(row.published_version, 1);
  assert.equal(row.tested_version, 1);

  // Saving the same definition again changes nothing; a real change bumps the version, which is untested.
  const same = await h.call('PUT', `/api/ai/commands/${id}`, 'admin', { def: def() });
  assert.equal(same.data.command.version, 1);
  const edit = await h.call('PUT', `/api/ai/commands/${id}`, 'admin', { def: def({ description: 'Changed' }) });
  assert.equal(edit.data.command.version, 2);
  p = await h.call('POST', `/api/ai/commands/${id}/publish`, 'admin');
  assert.equal(p.status, 409);
  row = commands.commandRow(id);
  assert.equal(row.published_version, 1, 'the live version is still 1');
  // The list shows the last test run.
  const list = await h.call('GET', '/api/ai/commands', 'admin');
  assert.equal(list.data.commands[0].last_test.status, 'done');
  assert.equal(list.data.commands[0].last_test.dry_run, true);
});

test('after an edit the live command keeps running its published copy until it is published again', async () => {
  const id = await live(def({ instructions: 'OLD RULES', triggers: ['show my hot list'] }));
  await h.call('PUT', `/api/ai/commands/${id}`, 'admin', { def: def({ instructions: 'NEW RULES', triggers: ['show the new list'] }) });

  // The employee still gets the old phrase and the old instructions.
  assert.equal(commands.matchCommand(user('rep'), 'show the new list'), null);
  assert.equal(commands.matchCommand(user('rep'), 'show my hot list')?.id, id);
  let fake = scripted([() => say('answer')]);
  providers.setTestProviders({ claude: fake.provider });
  let r = await h.call('POST', '/api/ai/jobs', 'rep', { command_id: id });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  await jobs.aiJobsTick();
  assert.equal((await h.call('GET', `/api/ai/jobs/${r.data.job.id}`, 'rep')).data.job.status, 'done');
  assert.match(fake.seen[0].system, /OLD RULES/);
  assert.doesNotMatch(fake.seen[0].system, /NEW RULES/);

  // Test and publish again: now the new version runs.
  await testAndPublish(id);
  assert.equal(commands.commandRow(id).published_version, 2);
  assert.equal(commands.matchCommand(user('rep'), 'show my hot list'), null);
  assert.equal(commands.matchCommand(user('rep'), 'show the new list')?.id, id);
  fake = scripted([() => say('answer')]);
  providers.setTestProviders({ claude: fake.provider });
  r = await h.call('POST', '/api/ai/jobs', 'rep', { command_id: id });
  await jobs.aiJobsTick();
  assert.match(fake.seen[0].system, /NEW RULES/);
});

test('delete: only a command that never went live; a live or switched-off one has a history', async () => {
  const draft = (await create(def({ triggers: ['draft only phrase'] }))).data.command.id;
  const del = await h.call('DELETE', `/api/ai/commands/${draft}`, 'admin');
  assert.equal(del.status, 200);
  assert.equal(commands.commandRow(draft), undefined);
  assert.equal((await h.call('DELETE', `/api/ai/commands/${draft}`, 'admin')).status, 404);

  const id = await live(def());
  let r = await h.call('DELETE', `/api/ai/commands/${id}`, 'admin');
  assert.equal(r.status, 409);
  assert.equal(errorOf(r), 'Switch it off instead; it has a history.');
  await h.call('POST', `/api/ai/commands/${id}/disable`, 'admin');
  r = await h.call('DELETE', `/api/ai/commands/${id}`, 'admin');
  assert.equal(r.status, 409);
  assert.ok(commands.commandRow(id));
  // Switched back on: live again (it has a published copy).
  const on = await h.call('POST', `/api/ai/commands/${id}/enable`, 'admin');
  assert.equal(on.data.command.status, 'published');
  // A draft that was switched off goes back to draft.
  const d2 = (await create(def({ triggers: ['second draft phrase'] }))).data.command.id;
  await h.call('POST', `/api/ai/commands/${d2}/disable`, 'admin');
  assert.equal((await h.call('POST', `/api/ai/commands/${d2}/enable`, 'admin')).data.command.status, 'draft');
});

// ---------- Matching ----------
test('matchCommand: normalising, phrase plus extra words, longest phrase wins', async () => {
  const short = await live(def({ name: 'Report', triggers: ['send report'] }));
  const long = await live(def({ name: 'Report to manager', triggers: ['send report to my manager'] }));
  const hindi = await live(def({ name: 'Hindi', triggers: ['आज की रिपोर्ट'] }));
  const rep = user('rep');
  const m = (text: string) => commands.matchCommand(rep, text);
  assert.equal(m('Send Report')?.id, short);
  assert.equal(m('  send   report!! ')?.id, short);
  assert.equal(m('"Send, report."')?.id, short);
  assert.equal(m('send report to my manager')?.id, long, 'longest phrase wins');
  assert.equal(m('Send report to my manager, please')?.id, long);
  assert.equal(m('Send report to my manager, please')?.extra, 'please');
  assert.equal(m('send report for pune')?.id, short);
  assert.equal(m('send report for pune')?.extra, 'for pune');
  assert.equal(m('आज की रिपोर्ट।')?.id, hindi, 'Devanagari full stop is punctuation');
  assert.equal(m('send reports'), null, 'a phrase must end at a word boundary');
  assert.equal(m('please send report'), null, 'the phrase must start the message');
  assert.equal(m('hey send report'), null, 'a leading "hey" is not stripped');
  assert.equal(m(''), null);
  assert.equal(m('!!!'), null);
});

test('matchCommand: role filter, drafts and switched-off commands never match, needs ai.use and commands on', async () => {
  const forClosers = await live(def({ name: 'Closers', triggers: ['closer summary'], roles: ['closing_manager'] }));
  const off = await live(def({ name: 'Off one', triggers: ['switched off phrase'] }));
  await h.call('POST', `/api/ai/commands/${off}/disable`, 'admin');
  await create(def({ name: 'Draft one', triggers: ['draft phrase here'] }));
  const everyone = await live(def({ name: 'Everyone', triggers: ['for everyone'] }));

  assert.equal(commands.matchCommand(user('rep'), 'closer summary'), null, 'not for a telecaller');
  assert.equal(commands.matchCommand(user('closer'), 'closer summary')?.id, forClosers);
  assert.equal(commands.matchCommand(user('admin'), 'closer summary'), null, 'roles are a list, admin is not added');
  assert.equal(commands.matchCommand(user('rep'), 'switched off phrase'), null);
  assert.equal(commands.matchCommand(user('rep'), 'draft phrase here'), null);
  assert.equal(commands.matchCommand(user('rep'), 'for everyone')?.id, everyone);
  // A role-limited command cannot be started directly by someone else either (looks missing).
  assert.equal((await h.call('POST', '/api/ai/jobs', 'rep', { command_id: forClosers })).status, 404);
  assert.equal((await h.call('POST', '/api/ai/jobs', 'rep', { command_id: off })).status, 404);

  // Commands switched off in the AI Command Center: nothing matches, and chat goes on as before.
  h.db.setSetting('ai_exec', { commands_enabled: false });
  assert.equal(commands.matchCommand(user('rep'), 'for everyone'), null);
  assert.deepEqual(commands.commandsFor(user('rep')), []);
  const r = await h.call('POST', '/api/ai/jobs', 'rep', { command_id: everyone });
  assert.equal(r.status, 403);
  assert.equal(errorOf(r), 'Custom commands are switched off.');
  h.db.run(`DELETE FROM settings WHERE key = 'ai_exec'`);

  // No ai.use: nothing matches.
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'ai.use', 0)`, h.ids.rep);
  try {
    assert.equal(commands.matchCommand(user('rep'), 'for everyone'), null);
    assert.equal((await h.call('GET', '/api/ai/commands/mine', 'rep')).status, 403);
  } finally {
    h.db.run(`DELETE FROM user_permissions WHERE user_id = ? AND action = 'ai.use'`, h.ids.rep);
  }
});

test('/commands/mine lists the live commands this person may run, without the steps', async () => {
  const everyone = await live(def({ name: 'Everyone', description: 'For all', triggers: ['for everyone', 'for all of us'] }));
  const closers = await live(def({ name: 'Closers', triggers: ['closer summary'], roles: ['closing_manager'] }));
  await create(def({ name: 'Draft one', triggers: ['draft phrase here'] }));

  const rep = await h.call('GET', '/api/ai/commands/mine', 'rep');
  assert.equal(rep.status, 200);
  assert.deepEqual(rep.data.commands, [{ id: everyone, name: 'Everyone', description: 'For all', triggers: ['for everyone', 'for all of us'] }]);
  const closer = await h.call('GET', '/api/ai/commands/mine', 'closer');
  assert.deepEqual(closer.data.commands.map((c: any) => c.id).sort(), [everyone, closers].sort());
  assert.ok(!JSON.stringify(closer.data).includes('steps'));
});

// ---------- Review fixes ----------
test('editor: with "Changes per run" at 0, change tools ticked earlier are not saved (their boxes show unticked)', async () => {
  const edit = await import('../web/src/lib/commandEdit.ts');
  const { TOOLS } = await import('../server/services/aiExec/tools.ts');
  const writes = new Set(TOOLS.filter((t) => t.kind === 'write').map((t) => t.name));
  assert.ok(writes.has('send_report'));
  // The "Report to my manager" example, then Changes per run set to 0.
  const e = {
    name: 'Report to my manager', triggers: ['send the report up'], description: '', instructions: '', roles: [], output: 'short' as const,
    approval: 'employee' as const, model: 'main' as const, max_tool_calls: 5, max_changes: 0, max_minutes: 5,
    steps: [edit.lookup('report_summary', { days: 1 }), edit.aiStep('Prepare to send the daily report to my manager.', ['send_report', 'get_hot_leads'])],
  };
  const out = edit.fromEdit(e, writes);
  assert.equal(typeof out, 'object', String(out));
  const saved = out as Exclude<typeof out, string>;
  assert.deepEqual((saved.steps[1] as { tools: string[] }).tools, ['get_hot_leads']);
  assert.deepEqual(e.steps[1].kind === 'ai' && e.steps[1].tools, ['send_report', 'get_hot_leads'], 'the working copy keeps them, so raising the number ticks them again');
  const c = await create(saved);
  assert.equal(c.status, 200, errorOf(c));
  // Above 0 the ticked change tool is saved as it is.
  const withChange = edit.fromEdit({ ...e, max_changes: 1 }, writes) as Exclude<typeof out, string>;
  assert.deepEqual((withChange.steps[1] as { tools: string[] }).tools, ['send_report', 'get_hot_leads']);
});
