// Shared leads, the core: sharing, each person's own values, two people never overwriting each other, removal,
// lost / booked / do not contact, managers, routing rules, merge and erase, the switch, and leads with one owner unchanged.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-leads');
let k: SharedKit;
let sl: typeof import('../server/services/sharedLeads.ts');
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const see = async (who: string, id: number) => (await k.call('GET', `/api/leads/${id}`, who)).data;
const ok = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await k.call(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
};
const refused = async (method: string, path: string, who: string, body: unknown, status: number, error: string) => {
  const r = await k.call(method, path, who, body);
  assert.deepEqual([r.status, r.data.error], [status, error], `${method} ${path} as ${who}`);
};
const user = async (who: string) => (await import('../server/auth.ts')).userById(k.ids[who])!;
const unit = (project: number, n: string) => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'Z', 1, ?, 90)`, project, n).id as number;

before(async () => {
  k = await sharedKit(dir);
  sl = await import('../server/services/sharedLeads.ts');
});
after(() => k.stop());

// ---------------------------------------------------------------- The switch

test('off: nothing can be shared, and nobody but an admin can tell the routes exist', async () => {
  const id = k.lead({ owner_id: k.ids.ann });
  const people = [{ user_id: k.ids.ann }, { user_id: k.ids.bob }];
  await refused('POST', '/api/leads/share', 'admin', { lead_ids: [id], to: 'selected', people }, 404, 'This feature is switched off by the administrator.');
  await refused('POST', `/api/leads/${id}/people`, 'admin', { people }, 404, 'This feature is switched off by the administrator.');
  assert.equal(sl.isShared(id), false);
  const routes: [string, string][] = [['GET', '/api/shared-leads/settings'], ['PUT', '/api/shared-leads/settings'], ['GET', '/api/shared-leads/people-options'],
    ['POST', '/api/leads/share'], ['GET', `/api/leads/${id}/people`], ['GET', '/api/leads/abc/people'], ['POST', `/api/leads/${id}/people`], ['PATCH', `/api/leads/${id}/people/3`],
    ['DELETE', `/api/leads/${id}/people/3`], ['POST', `/api/leads/${id}/stop`], ['GET', `/api/leads/${id}/work`]];
  for (const [method, path] of routes) for (const who of ['ann', 'cm', 'site', 'src']) {
    const r = await k.call(method, path, who, method === 'GET' ? undefined : {});
    assert.deepEqual([r.status, r.data], [404, { error: 'Not found.' }], `${method} ${path} as ${who}`);
  }
  const me = JSON.stringify((await k.call('GET', '/api/auth/me', 'ann')).data);
  assert.ok(!/shared/i.test(me), 'sign-in says nothing about sharing');
});

test('settings are checked and saved', async () => {
  assert.deepEqual((await ok('GET', '/api/shared-leads/settings', 'admin')).settings, { enabled: false, max_people: 5, gap_minutes: 60, daily_limit: 3 });
  assert.equal((await k.call('PUT', '/api/shared-leads/settings', 'admin', { enabled: true, max_people: 1, gap_minutes: 60, daily_limit: 3 })).status, 400);
  await k.switchOn();
  assert.equal(sl.sharedRules().enabled, true);
});

// ---------------------------------------------------------------- Sharing

test('sharing: the owner keeps their work, new people start fresh with their own project', async () => {
  const id = k.lead({ owner_id: k.ids.ann, stage: 'Qualified', labels: '["Investor"]', notes: 'Ann wrote this', email: 'c@x.test', budget_lakhs: 120, last_disposition: 'Interested' });
  k.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', 'Note added', 'secret of ann', ?)`, id, k.ids.ann);
  await k.share(id, ['ann', 'bob', 'cm']);
  const [ann, bob, cm] = ['ann', 'bob', 'cm'].map((w) => k.part(id, w));
  assert.deepEqual([ann.stage, ann.labels, ann.notes, ann.added_via, ann.last_disposition, ann.project_id], ['Qualified', '["Investor"]', 'Ann wrote this', 'owner', 'Interested', k.p1]);
  assert.deepEqual([bob.stage, bob.labels, bob.notes, bob.last_disposition, bob.project_id], ['Not Contacted', '[]', '', '', k.p2]);
  assert.deepEqual([bob.email, bob.budget_lakhs], ['c@x.test', 120], 'facts about the customer are copied');
  assert.equal(cm.project_id, k.p2);
  assert.equal(k.raw(id).owner_id, k.ids.ann);
  assert.ok(k.notes('bob').some((n) => n.title === 'New lead assigned' && n.link === `/leads/${id}`));
  assert.ok(!k.notes('ann').some((n) => n.link === `/leads/${id}`), 'the owner is told nothing');

  const mine = await see('bob', id);
  assert.deepEqual([mine.lead.stage, mine.lead.notes, mine.lead.labels, mine.lead.owner_id, mine.lead.owner_name, mine.project.id], ['Not Contacted', '', [], k.ids.bob, 'bob', k.p2]);
  assert.ok(!JSON.stringify(mine).includes('secret of ann'));
  assert.ok(!/\bann\b/.test(JSON.stringify(mine)), 'no colleague is named');
  assert.equal((await see('ann', id)).lead.notes, 'Ann wrote this');
});

test('the enquiry text is passed on only while nobody has worked the lead', async () => {
  const { ingestLead } = await import('../server/services/leads.ts');
  const make = (n: number) => ingestLead({ name: 'Enquiry Person', phone: `+9197700000${n}`, source: 'Website', notes: 'Wants a high floor', owner_id: k.ids.ann }).id;
  const a = make(10);
  await k.share(a, ['ann', 'bob']);
  assert.equal(k.part(a, 'bob').notes, 'Wants a high floor');
  const b = make(11);
  await ok('PATCH', `/api/leads/${b}`, 'ann', { notes: 'My private view of him' });
  await k.share(b, ['ann', 'bob']);
  assert.equal(k.part(b, 'bob').notes, '');
});

test('a lead that is booked, stopped or unknown is skipped with the reason, and the limit holds', async () => {
  const booked = k.lead({ stage: 'Booked' });
  const dnc = k.lead({ do_not_contact: 1 });
  const good = k.lead();
  const people = [{ user_id: k.ids.ann }, { user_id: k.ids.bob }];
  const r = await ok('POST', '/api/leads/share', 'admin', { lead_ids: [booked, dnc, good, 999999], to: 'selected', people });
  assert.deepEqual(r.shared, [good]);
  assert.deepEqual(r.skipped.map((s: any) => [s.lead_id, s.reason]), [[booked, 'This lead is booked.'], [dnc, 'This lead is marked do not contact.'], [999999, 'This lead was not found.']]);
  assert.ok(k.notes('ann').some((n) => n.title === '1 lead assigned to you'), 'one alert for a bulk share');
  await refused('POST', '/api/leads/share', 'admin', { lead_ids: [good], to: 'selected', people: [{ user_id: k.ids.src }, { user_id: k.ids.ann }] }, 400, 'src is not a telecaller or closing manager.');
  await k.switchOn({ max_people: 2 });
  await refused('POST', `/api/leads/${good}/people`, 'admin', { people: [{ user_id: k.ids.cat }] }, 409, 'At most 2 people can work one lead.');
  await k.switchOn();
});

test('everyone on duty: telecallers only, cut to the limit', async () => {
  await k.switchOn({ max_people: 3 });
  const id = k.lead();
  const r = await ok('POST', '/api/leads/share', 'admin', { lead_ids: [id], to: 'on_duty' });
  assert.equal(r.people.length, 3);
  assert.ok(sl.membersOf(id).every((m) => k.db.get('SELECT role FROM users WHERE id = ?', m.user_id).role === 'telecaller'));
  await k.switchOn();
});

// ---------------------------------------------------------------- Own work

test('two people change the same things and never overwrite each other', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/stage`, 'ann', { stage: 'Working Deal' });
  await ok('POST', `/api/leads/${id}/stage`, 'bob', { stage: 'Contacted' });
  await ok('POST', `/api/leads/${id}/labels`, 'ann', { labels: ['Investor'] });
  await ok('POST', `/api/leads/${id}/labels`, 'bob', { labels: ['NRI'] });
  await ok('PATCH', `/api/leads/${id}`, 'ann', { notes: 'ann notes', budget_lakhs: 200, configuration: '3 BHK' });
  await ok('PATCH', `/api/leads/${id}`, 'bob', { notes: 'bob notes', budget_lakhs: 90, project_id: k.p3, profile: { occupation: 'Doctor' } });
  await ok('POST', `/api/leads/${id}/note`, 'ann', { body: 'typed by ann' });
  await ok('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1), notes: 'ann task' });
  await ok('POST', `/api/leads/${id}/tasks`, 'bob', { type: 'WhatsApp', due_at: at(2) });
  const [a, b] = [(await see('ann', id)), (await see('bob', id))];
  assert.deepEqual([a.lead.stage, a.lead.labels, a.lead.notes, a.lead.budget_lakhs, a.lead.configuration, a.lead.project_id], ['Working Deal', ['Investor'], 'ann notes', 200, '3 BHK', k.p1]);
  assert.deepEqual([b.lead.stage, b.lead.labels, b.lead.notes, b.lead.budget_lakhs, b.lead.configuration, b.lead.project_id], ['Contacted', ['NRI'], 'bob notes', 90, '', k.p3]);
  assert.deepEqual(a.tasks.map((t: any) => t.notes), ['ann task']);
  assert.deepEqual(b.tasks.map((t: any) => t.type), ['WhatsApp']);
  assert.ok(!JSON.stringify(b).includes('ann'));
  // The admin's one row: the furthest stage, everyone's tags, the main person's requirement.
  const raw = k.raw(id);
  assert.deepEqual([raw.stage, JSON.parse(raw.labels).sort(), raw.budget_lakhs, raw.project_id], ['Working Deal', ['Investor', 'NRI'], 200, k.p1]);
  const admin = await see('admin', id);
  assert.equal(admin.tasks.length, 2);
  assert.ok(admin.timeline.some((t: any) => t.body === 'typed by ann' && t.actor === 'ann'));
});

test('a colleague\'s follow-up answers exactly like one that does not exist', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(-0.01) });
  const task = k.db.get('SELECT id FROM tasks WHERE lead_id = ?', id).id;
  for (const what of ['complete', 'snooze']) {
    const body = what === 'snooze' ? { minutes: 30 } : undefined;
    const theirs = await k.call('POST', `/api/tasks/${task}/${what}`, 'bob', body);
    const none = await k.call('POST', `/api/tasks/999999/${what}`, 'bob', body);
    assert.deepEqual([theirs.status, theirs.data], [none.status, none.data]);
  }
  for (const probe of ['task=overdue', 'overdue=1', 'action=Call back', `owner=${k.ids.ann}`, 'flag=callers']) {
    assert.ok(!(await ok('GET', `/api/leads?${probe}`, 'bob')).leads.some((l: any) => l.id === id), probe);
  }
  assert.ok((await ok('GET', '/api/leads?task=overdue', 'ann')).leads.some((l: any) => l.id === id));
  assert.ok((await ok('GET', '/api/leads?task=none', 'bob')).leads.some((l: any) => l.id === id));
  assert.equal((await ok('GET', '/api/followups', 'bob')).tasks.filter((t: any) => t.lead_id === id).length, 0);
  await ok('POST', `/api/tasks/${task}/complete`, 'ann');
});

test('lists, counts and search show each person their own values', async () => {
  const id = await k.shared(['ann', 'bob'], { name: 'Findme Uniquename' });
  await ok('POST', `/api/leads/${id}/stage`, 'ann', { stage: 'Qualified' });
  const find = async (who: string, q: string) => (await ok('GET', `/api/leads?q=Findme&${q}`, who));
  assert.equal((await find('ann', 'stage=Qualified')).total, 1);
  assert.equal((await find('bob', 'stage=Qualified')).total, 0);
  const row = (await find('bob', '')).leads[0];
  assert.deepEqual([row.stage, row.owner_name, row.project_name, row.last_actor, row.live], ['Not Contacted', 'bob', k.db.get('SELECT name FROM projects WHERE id = ?', k.p2).name, 'Administrator', []], 'who assigned it, as on any other lead');
  for (const key of ['shared', 'people', 'part_id', 'part_status', 'given_at']) assert.ok(!(key in row), `${key} is not sent to a caller`);
  assert.equal((await find('bob', `owner=${k.ids.bob}&project=${k.p2}`)).total, 1);
  const normal = k.lead({ owner_id: k.ids.bob });
  const [one, two] = [(await see('bob', id)), (await see('bob', normal))];
  assert.deepEqual([Object.keys(one).sort(), Object.keys(one.lead).sort()], [Object.keys(two).sort(), Object.keys(two.lead).sort()], 'same shape as any other lead');
  const admin = (await ok('GET', '/api/leads?flag=shared&q=Findme', 'admin')).leads[0];
  assert.deepEqual([admin.shared, admin.people.map((p: any) => [p.name, p.stage])], [1, [['ann', 'Qualified'], ['bob', 'Not Contacted']]]);
  assert.equal((await ok('GET', '/api/leads?flag=shared', 'bob')).total, (await ok('GET', '/api/leads', 'bob')).total, 'the shared filter means nothing to a caller');
});

test('call results stay with the caller', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/call`, 'ann', { disposition: 'Interested', notes: 'liked it' });
  assert.deepEqual([k.part(id, 'ann').last_disposition, k.part(id, 'ann').stage, Boolean(k.part(id, 'ann').first_response_at)], ['Interested', 'Contacted', true]);
  assert.deepEqual([k.part(id, 'bob').last_disposition, k.part(id, 'bob').stage, k.part(id, 'bob').first_response_at], ['', 'Not Contacted', null]);
  const before = k.part(id, 'bob').last_activity_at;
  k.db.run(`UPDATE lead_members SET last_activity_at = '2026-01-01 00:00:00' WHERE lead_id = ? AND user_id = ?`, id, k.ids.bob);
  await ok('POST', `/api/leads/${id}/note`, 'ann', { body: 'x' });
  assert.equal((await see('bob', id)).lead.last_activity_at, '2026-01-01 00:00:00', `bob's last activity did not move (${before})`);
  assert.deepEqual(await ok('GET', `/api/leads/${id}/recent-callers`, 'bob'), { warning: null, recent: [], live: [], owner_name: 'bob' });
  await ok('POST', `/api/leads/${id}/call-anyway`, 'bob', {});
  assert.equal(k.db.get(`SELECT COUNT(*) n FROM activities WHERE lead_id = ? AND title = 'Called despite warning'`, id).n, 1, 'written as on any other lead');
  assert.ok(!JSON.stringify(await see('ann', id)).includes('Called despite warning'), 'and nobody else reads it');
  await ok('POST', `/api/leads/${id}/presence`, 'ann', { mode: 'viewing' });
  assert.deepEqual((await ok('POST', `/api/leads/${id}/presence`, 'bob', { mode: 'viewing' })).live, []);
  assert.deepEqual((await see('bob', id)).flags.callers, []);
});

test('"All leads", a manager and a site head see only what they may', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/note`, 'ann', { body: 'word of ann' });
  await ok('POST', `/api/leads/${id}/note`, 'bob', { body: 'word of bob' });
  for (const who of ['wide', 'cat', 'cm', 'src', 'pay']) assert.equal((await k.call('GET', `/api/leads/${id}`, who)).status, 404, who);
  const boss = JSON.stringify(await see('boss', id));
  assert.ok(boss.includes('word of ann') && !boss.includes('bob'), 'a manager sees their own person only');
  const site = JSON.stringify(await see('site', id));
  assert.ok(site.includes('word of bob') && !site.includes('word of ann'), 'a site head sees the work of their project');
  const page = await ok('GET', `/api/leads/${id}/people`, 'boss');
  assert.deepEqual([page.people.map((p: any) => p.name), page.can_edit], [['ann'], false]);
  for (const key of ['safety', 'max_people', 'sharing_on', 'shared']) assert.ok(!(key in page), key);
  assert.ok(!('main_user_id' in page.lead) && !('main' in page.people[0]) && !JSON.stringify(page).includes('bob'));
  const work = await ok('GET', `/api/leads/${id}/work?person=${k.ids.bob}`, 'boss');
  assert.ok(work.rows.length && !JSON.stringify(work).includes('bob'), 'someone else\'s id is ignored without a word');
  assert.equal((await k.call('GET', `/api/leads/${id}/people`, 'bob')).status, 404);
  // A manager who changes their person's part is named to that person, as on any other lead: "Office" there would mark a shared one.
  await ok('POST', `/api/leads/${id}/stage`, 'boss', { stage: 'Qualified', person_id: k.ids.bob });
  assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'bob').stage], ['Qualified', 'Not Contacted']);
  assert.equal((await see('ann', id)).timeline.find((t: any) => t.type === 'stage').actor, 'boss');
});

test('an admin must say whose part to change', async () => {
  const id = await k.shared(['ann', 'bob']);
  const say = 'This lead is shared. Choose whose part to change.';
  await refused('POST', `/api/leads/${id}/stage`, 'admin', { stage: 'Contacted' }, 400, say);
  await refused('POST', `/api/leads/${id}/labels`, 'admin', { labels: ['X'] }, 400, say);
  await refused('PATCH', `/api/leads/${id}`, 'admin', { notes: 'x' }, 400, say);
  await refused('POST', `/api/leads/${id}/stage`, 'admin', { stage: 'Contacted', person_id: k.ids.cat }, 400, 'That person is not on this lead.');
  await ok('POST', `/api/leads/${id}/stage`, 'admin', { stage: 'Contacted', person_id: k.ids.bob });
  assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'bob').stage], ['Not Contacted', 'Contacted']);
  await ok('PATCH', `/api/leads/${id}`, 'admin', { email: 'right@x.test', budget_lakhs: 77 });
  assert.deepEqual(['ann', 'bob'].map((w) => [k.part(id, w).email, k.part(id, w).budget_lakhs]), [['right@x.test', 77], ['right@x.test', 77]], 'a correction reaches everyone');
});

// ---------------------------------------------------------------- Lost, do not contact, wrong number, stop everyone

test('lost closes one person\'s part; the lead is Lost only when everyone\'s is', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/stage`, 'ann', { stage: 'Lost', lost_reason: 'Budget mismatch' });
  assert.deepEqual([k.raw(id).stage, (await see('bob', id)).lead.stage, (await see('bob', id)).lead.do_not_contact], ['Not Contacted', 'Not Contacted', 0]);
  await ok('POST', `/api/leads/${id}/stage`, 'bob', { stage: 'Lost', lost_reason: 'Other' });
  assert.deepEqual([k.raw(id).stage, k.raw(id).lost_reason], ['Lost', 'Budget mismatch']);
});

test('do not contact by a caller closes only their part; the admin is told', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
  const bobBefore = await see('bob', id);
  const bobNotes = k.notes('bob').length;
  await ok('PATCH', `/api/leads/${id}`, 'ann', { do_not_contact: true });
  assert.deepEqual([k.part(id, 'ann').status, k.part(id, 'ann').closed_reason, k.raw(id).do_not_contact], ['closed', 'do_not_contact', 0]);
  assert.deepEqual([(await see('ann', id)).lead.do_not_contact, (await see('ann', id)).tasks.length], [1, 1], 'her follow-up stays listed, as on any other lead marked do not contact');
  assert.deepEqual(await see('bob', id), bobBefore, 'nothing changed for the other person');
  assert.equal(k.notes('bob').length, bobNotes);
  const told = k.notes('admin').at(-1)!;
  assert.deepEqual([told.title, told.link], ['Do not contact marked', `/leads/${id}?people=1`]);
  assert.match(told.body, /: ann marked their part do not contact\. Nobody else was stopped\. Choose a new main person\.$/);
  await ok('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) }); // allowed on any other lead with this mark too
  await refused('POST', `/api/leads/${id}/call`, 'ann', { disposition: 'Connected' }, 422, 'This contact is marked do not contact.');
  await ok('POST', `/api/leads/${id}/call`, 'bob', { disposition: 'Connected' });
  const card = (await ok('GET', `/api/leads/${id}/people`, 'admin')).people.find((p: any) => p.name === 'ann');
  assert.deepEqual([card.status, card.closed_reason], ['closed', 'do_not_contact']);
  await ok('PATCH', `/api/leads/${id}`, 'ann', { do_not_contact: false });
  assert.deepEqual([k.part(id, 'ann').status, (await see('ann', id)).lead.do_not_contact, (await see('ann', id)).tasks.length], ['active', 0, 2]);
  assert.equal(k.notes('admin').at(-1)!.title, 'Do not contact removed');
});

test('wrong number closes only that person\'s part', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/call`, 'bob', { disposition: 'Wrong Number' });
  assert.deepEqual([k.part(id, 'bob').stage, k.part(id, 'bob').closed_reason, k.part(id, 'ann').status, k.raw(id).do_not_contact], ['Unqualified', 'wrong_number', 'active', 0]);
  assert.equal(k.notes('admin').at(-1)!.title, 'Wrong number marked');
  assert.equal((await see('ann', id)).lead.do_not_contact, 0);
});

test('stop everyone: only an admin stops and undoes it, and undo opens only what it closed', async () => {
  const id = await k.shared(['ann', 'bob', 'cat']);
  await ok('PATCH', `/api/leads/${id}`, 'cat', { do_not_contact: true });
  await ok('POST', `/api/leads/${id}/stop`, 'admin', { on: true, reason: 'Asked us to stop' });
  assert.deepEqual([k.raw(id).do_not_contact, k.part(id, 'ann').closed_reason, k.part(id, 'cat').closed_reason], [1, 'stopped', 'do_not_contact']);
  assert.deepEqual([(await see('ann', id)).lead.do_not_contact, k.notes('ann').at(-1)!.title], [1, 'Lead closed']);
  for (const who of ['ann', 'cat']) await refused('PATCH', `/api/leads/${id}`, who, { do_not_contact: false }, 403, 'This lead is closed. Ask an admin.');
  await refused('PATCH', `/api/leads/${id}/people/${k.ids.ann}`, 'admin', { status: 'active' }, 409, 'This lead is stopped. Undo Stop everyone first.');
  // The button in app 3.1 sends the same thing without a person.
  await ok('PATCH', `/api/leads/${id}`, 'admin', { do_not_contact: false });
  assert.deepEqual([k.raw(id).do_not_contact, k.part(id, 'ann').status, k.part(id, 'bob').status, k.part(id, 'cat').status], [0, 'active', 'active', 'closed']);
  assert.ok(!JSON.stringify(await see('ann', id)).includes('Asked us to stop'));
});

test('an admin closes and opens one part', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('PATCH', `/api/leads/${id}/people/${k.ids.bob}`, 'admin', { status: 'closed' });
  assert.deepEqual([k.part(id, 'bob').closed_reason, k.part(id, 'ann').status], ['admin', 'active']);
  await refused('PATCH', `/api/leads/${id}`, 'bob', { do_not_contact: false }, 403, 'This lead is closed. Ask an admin.');
  await ok('PATCH', `/api/leads/${id}/people/${k.ids.bob}`, 'admin', { status: 'active', project_id: k.p3 });
  assert.deepEqual([k.part(id, 'bob').status, k.part(id, 'bob').project_id], ['active', k.p3]);
});

// ---------------------------------------------------------------- Bookings

test('a booking closes the others and credits the person; a cancel leaves them closed', async () => {
  const id = await k.shared(['ann', 'bob', 'cat']);
  const ask = (who: string, n: string) => k.db.run(`INSERT INTO approvals(type, lead_id, unit_id, amount_lakhs, requested_by) VALUES('booking', ?, ?, 90, ?)`, id, unit(k.p2, n), k.ids[who]).id as number;
  const [mine, other] = [ask('bob', '101'), ask('ann', '102')];
  const booking = k.db.tx(() => {
    const b = k.db.run('INSERT INTO bookings(lead_id, unit_id, approval_id, amount_lakhs) SELECT lead_id, unit_id, id, 90 FROM approvals WHERE id = ?', mine).id as number;
    sl.bookPart(id, b, k.ids.bob, k.ids.admin);
    return b;
  });
  k.db.run(`UPDATE approvals SET status = 'approved' WHERE id = ?`, mine);
  assert.deepEqual([k.raw(id).stage, k.raw(id).owner_id, k.part(id, 'bob').stage, k.part(id, 'ann').closed_reason, k.part(id, 'cat').closed_reason], ['Booked', k.ids.bob, 'Booked', 'booked', 'booked']);
  assert.deepEqual({ ...k.db.get('SELECT status, note FROM approvals WHERE id = ?', other) }, { status: 'rejected', note: 'This lead is closed.' });
  const ann = await see('ann', id);
  assert.deepEqual([ann.lead.stage, ann.lead.do_not_contact, ann.booking], ['Not Contacted', 1, null]);
  assert.ok(!JSON.stringify([ann, k.notes('ann')]).includes('bob'));
  assert.equal((await see('bob', id)).booking.id, booking);
  assert.deepEqual(k.db.all(`SELECT ${sl.BOOKING_PERSON_SQL} AS who FROM bookings b JOIN leads l ON l.id = b.lead_id WHERE b.id = ?`, booking).map((r: any) => r.who), [k.ids.bob]);
  assert.match(k.notes('admin').at(-1)!.body, /booked by bob/);
  const money = await user('pay');
  assert.equal(sl.canSeeWork(money, 'bookings', booking), true, 'payment follow-up still sees bookings of their project');
  assert.equal(sl.viewLead(money, id).stage, 'Booked');
  await refused('PATCH', `/api/leads/${id}/people/${k.ids.ann}`, 'admin', { status: 'active' }, 409, 'This lead is booked.');
  k.db.tx(() => { k.db.run(`UPDATE bookings SET status = 'cancelled' WHERE id = ?`, booking); sl.unbookPart(id, booking, k.ids.admin, 'Working Deal'); });
  assert.deepEqual([k.raw(id).stage, k.part(id, 'bob').stage, k.part(id, 'ann').status], ['Working Deal', 'Working Deal', 'closed']);
});

test('a visit never moves a booked part back', async () => {
  const id = await k.shared(['ann', 'bob']);
  sl.updatePart(id, k.ids.ann, { stage: 'Booked' });
  const { changeStage } = await import('../server/services/leads.ts');
  changeStage(sl.viewLead(await user('ann'), id), 'Site Visit Done', k.ids.ann);
  assert.equal(k.part(id, 'ann').stage, 'Booked');
});

// ---------------------------------------------------------------- Removing and moving

test('removing a person: they lose the lead, the admin keeps their work, and adding them again brings it back', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/api/leads/${id}/note`, 'ann', { body: 'kept for the admin' });
  await ok('POST', `/api/leads/${id}/stage`, 'ann', { stage: 'Qualified' });
  k.db.run('INSERT INTO calls(lead_id, user_id, pending) VALUES(?, ?, 1)', id, k.ids.ann);
  const page = await ok('DELETE', `/api/leads/${id}/people/${k.ids.ann}`, 'admin');
  assert.deepEqual([page.people.map((p: any) => p.name), page.earlier.map((p: any) => p.name), page.lead.main_user_id], [['bob'], ['ann'], k.ids.bob]);
  assert.equal((await k.call('GET', `/api/leads/${id}`, 'ann')).status, 404);
  assert.equal(k.db.get('SELECT pending FROM calls WHERE lead_id = ?', id).pending, 0);
  assert.ok((await ok('GET', `/api/leads/${id}/work`, 'admin')).rows.some((r: any) => r.body === 'kept for the admin' && r.for === 'ann'));
  assert.ok(!JSON.stringify(await see('bob', id)).includes('kept for the admin'), 'still private with one person left');
  await refused('DELETE', `/api/leads/${id}/people/${k.ids.bob}`, 'admin', undefined, 409, 'Keep at least one person on this lead.');
  await ok('POST', `/api/leads/${id}/people`, 'admin', { people: [{ user_id: k.ids.ann }] });
  assert.equal((await see('ann', id)).lead.stage, 'Qualified');
});

test('a hand-off reads the same to the telecaller whether or not the receiver was on the lead', async () => {
  const answers: unknown[] = [];
  const views: any[] = [];
  for (const already of [false, true]) {
    const id = await k.shared(already ? ['ann', 'bob', 'cm'] : ['ann', 'bob']);
    await ok('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1), notes: 'for the next person' });
    k.db.run('INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, created_by) VALUES(?, ?, ?, ?, ?, ?)', id, k.p1, k.ids.ann, at(2), '1', k.ids.ann);
    const told = k.notes('cm').length;
    const cmBefore = already ? await see('cm', id) : null;
    answers.push(await ok('POST', `/api/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'Very keen, call at six' }));
    const v = await see('ann', id);
    views.push({ stage: v.lead.stage, dnc: v.lead.do_not_contact, owner: v.lead.owner_name, tasks: v.tasks.length, visits: v.visits.length, timeline: v.timeline.map((t: any) => [t.type, t.title, t.body, t.actor]) });
    assert.equal(k.raw(id).owner_id, k.ids.cm);
    const cm = await see('cm', id);
    if (already) {
      assert.deepEqual([k.notes('cm').length, cm.lead.stage, cm.tasks.length], [told, cmBefore.lead.stage, 0], 'nothing copied, nothing said');
      assert.ok(!JSON.stringify(cm).includes('Very keen'));
      assert.equal(k.notes('admin').at(-1)!.title, 'Site visit needs a person');
    } else {
      assert.deepEqual([cm.lead.stage, cm.project.id, cm.tasks.length, cm.visits.length], ['Qualified', k.p1, 1, 1]);
      // Named, as on any other lead: "Office" is a word only a shared lead has. See shared-leads-final.test.ts for the comparison.
      assert.ok(cm.timeline.some((t: any) => t.body === 'Very keen, call at six' && t.actor === 'ann'));
      assert.equal(k.notes('cm').at(-1)!.title, 'Lead assigned to you');
    }
  }
  assert.deepEqual(answers, [{ ok: true }, { ok: true }]);
  assert.deepEqual(views[0], views[1]);
});

test('assigning a shared lead: an admin adds the person as the main one, a manager moves their own person\'s part', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', '/api/leads/assign', 'admin', { lead_ids: [id], owner_id: k.ids.cat });
  assert.deepEqual([k.raw(id).owner_id, sl.membersOf(id, 'active').length], [k.ids.cat, 3]);
  await ok('POST', '/api/leads/assign', 'boss', { lead_ids: [id], owner_id: k.ids.boss });
  // ann is a telecaller and boss is not: she keeps the lead as its pre-sales, as on a lead with one owner.
  assert.deepEqual([k.part(id, 'ann').status, k.part(id, 'ann').closed_reason, k.part(id, 'boss').status, k.part(id, 'bob').status], ['closed', 'handed_over', 'active', 'active']);
  const { assignLead } = await import('../server/services/leads.ts');
  assert.throws(() => assignLead(id, k.ids.bob, k.ids.admin, 'x'));
});

// ---------------------------------------------------------------- New leads by rule, re-enquiry

test('rules: everyone chosen or everyone on duty, one person when sharing is off, and only an admin may choose them', async () => {
  const rule = (mode: string, campaign: string, who: string[], extra = {}) => ({ name: `Rule ${campaign}`, match_campaign: campaign, user_ids: who.map((w) => k.ids[w]), mode, priority: 1, ...extra });
  k.db.run(`INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, 'settings.manage', 1)`, k.ids.src);
  await refused('POST', '/api/routing/rules', 'src', rule('selected', 'zzz', ['ann', 'bob']), 400, 'Choose how leads are shared out.');
  const { id: ruleId } = await ok('POST', '/api/routing/rules', 'admin', rule('selected', 'everyone-camp', ['ann', 'bob'], { people_projects: [{ user_id: k.ids.bob, project_id: k.p3, is_main: true }] }));
  await ok('POST', '/api/routing/rules', 'admin', rule('on_duty', 'duty-camp', []));
  assert.equal((await ok('GET', '/api/routing', 'src')).rules.find((r: any) => r.id === ruleId).mode, 'round_robin', 'the new way of sharing is not shown');
  const { ingestLead } = await import('../server/services/leads.ts');
  let n = 20;
  const arrive = (campaign: string) => ingestLead({ name: 'Rule Lead', phone: `+9197711000${++n}`, source: 'Website', utm_campaign: campaign, notes: 'enquiry words', project_id: k.p1 }).id;
  const a = arrive('everyone-camp');
  assert.deepEqual([k.raw(a).owner_id, k.part(a, 'bob').project_id, k.part(a, 'ann').project_id, k.part(a, 'ann').notes, k.part(a, 'ann').added_via], [k.ids.bob, k.p3, k.p1, 'enquiry words', 'rule']);
  assert.ok(!JSON.stringify(await see('ann', a)).includes('bob'));
  assert.ok(sl.membersOf(arrive('duty-camp')).length >= 4);
  await k.switchOff();
  for (const camp of ['everyone-camp', 'duty-camp']) {
    const one = arrive(camp);
    assert.ok(!sl.isShared(one) && k.raw(one).owner_id, `${camp}: one owner while sharing is off`);
  }
  // Leads shared before stay private, and can still be closed and stopped.
  assert.equal((await k.call('GET', `/api/leads/${a}`, 'cat')).status, 404);
  assert.ok(!JSON.stringify(await see('ann', a)).includes('bob'));
  await ok('POST', `/api/leads/${a}/stop`, 'admin', { on: true });
  await ok('POST', `/api/leads/${a}/stop`, 'admin', { on: false });
  await k.switchOn();
  const waiting = k.lead({ utm_campaign: 'everyone-camp' });
  await ok('POST', '/api/routing/apply', 'admin');
  assert.equal(sl.membersOf(waiting).length, 2);
  k.db.run('DELETE FROM lead_routes');
});

test('enquiring again: the customer\'s own enquiry reaches everyone, a colleague typing the number in reaches nobody', async () => {
  const id = await k.shared(['ann', 'bob']);
  const { phone } = k.raw(id);
  const { ingestLead } = await import('../server/services/leads.ts');
  const annBefore = await see('ann', id);
  const annNotes = k.notes('ann').length;
  const typed = await ok('POST', '/api/leads', 'bob', { name: 'Same Person', phone, notes: 'bob met him' });
  assert.deepEqual(typed, { id, duplicate: true, created: false });
  assert.deepEqual(await see('ann', id), annBefore);
  assert.equal(k.notes('ann').length, annNotes);
  ingestLead({ name: 'Same Person', phone, source: 'Website', email: 'new@x.test', notes: 'Is it still free?' });
  for (const who of ['ann', 'bob']) {
    const v = await see(who, id);
    assert.ok(v.timeline.some((t: any) => t.body === 'Is it still free?' && t.actor === null), who);
    assert.equal(v.lead.email, 'new@x.test');
    assert.equal(k.notes(who).at(-1)!.title, 'Existing lead enquired again');
  }
  assert.equal((await see('ann', id)).flags.enquiries, 2);
  assert.equal((await see('bob', id)).flags.enquiries, 3);
});

// ---------------------------------------------------------------- Merge, erase, limits

test('merge joins the people; erase clears what each wrote; only an admin may do either', async () => {
  const keep = await k.shared(['ann', 'bob']);
  const other = await k.shared(['bob', 'cat']);
  await ok('POST', `/api/leads/${keep}/labels`, 'bob', { labels: ['One'] });
  await ok('POST', `/api/leads/${other}/labels`, 'bob', { labels: ['Two'] });
  await ok('POST', `/api/leads/${other}/stage`, 'bob', { stage: 'Qualified' });
  await ok('POST', `/api/leads/${other}/note`, 'cat', { body: 'cat wrote this' });
  k.db.run(`INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, 'lead.delete', 1)`, k.ids.bob);
  // Never words that only a shared lead has: the answer of a lead that has just gone, and the admins hear what was asked for.
  await refused('POST', '/api/leads/merge', 'bob', { keep_id: keep, merge_id: other }, 404, 'Lead not found.');
  await refused('POST', `/api/leads/${keep}/erase`, 'bob', undefined, 404, 'Lead not found.');
  assert.deepEqual(k.notes('admin').slice(-3).map((n) => n.title), ['Merge asked for', 'Merge asked for', 'Erase asked for']);
  assert.deepEqual([sl.membersOf(keep).length, sl.membersOf(other).length, k.raw(keep).name === 'Erased contact'], [2, 2, false], 'nothing was merged or erased');
  await ok('POST', '/api/leads/merge', 'admin', { keep_id: keep, merge_id: other });
  assert.equal(sl.membersOf(other).length, 0);
  assert.deepEqual(sl.membersOf(keep).map((m) => m.user_id).sort(), [k.ids.ann, k.ids.bob, k.ids.cat].sort());
  assert.deepEqual([k.part(keep, 'bob').stage, JSON.parse(k.part(keep, 'bob').labels).sort()], ['Qualified', ['One', 'Two']]);
  assert.ok(!/\bcat\b/.test(JSON.stringify(await see('ann', keep))));
  // One side with a single owner: the owner joins with their own work.
  const single = k.lead({ owner_id: k.ids.cm, stage: 'Contacted', notes: 'cm only' });
  await ok('POST', '/api/leads/merge', 'admin', { keep_id: keep, merge_id: single });
  assert.deepEqual([k.part(keep, 'cm').notes, k.part(keep, 'cm').added_via], ['cm only', 'merge']);
  await ok('POST', `/api/leads/${keep}/erase`, 'admin');
  assert.ok(sl.membersOf(keep).every((m) => m.notes === '' && m.labels === '[]' && m.status !== 'active'));
});

test('limits only change the order: held for the others, never for the caller, and never a refusal', async () => {
  const id = await k.shared(['ann', 'bob']);
  const held = async (who: string) => {
    const v = sl.leadView(await user(who));
    return [k.db.get(`SELECT ${sl.heldSql(k.ids[who])} AS h FROM ${v.from} l WHERE l.id = ?`, id).h, Boolean(sl.heldUntil(id, k.ids[who]))];
  };
  assert.deepEqual([await held('ann'), await held('bob')], [[0, false], [0, false]]);
  await ok('POST', `/api/leads/${id}/call`, 'ann', { disposition: 'Busy' });
  assert.deepEqual([await held('ann'), await held('bob')], [[0, false], [1, true]]);
  await ok('POST', `/api/leads/${id}/call`, 'bob', { disposition: 'Busy' });
  k.db.run(`UPDATE activities SET created_at = datetime('now', '-3 hours') WHERE lead_id = ?`, id);
  assert.deepEqual(await held('bob'), [0, false]);
  for (let i = 0; i < 3; i += 1) k.db.run('INSERT INTO calls(lead_id, user_id, status) VALUES(?, ?, ?)', id, k.ids.ann, 'completed');
  assert.deepEqual([await held('ann'), sl.safetyOf(id).calls_today, sl.safetyOf(id).last_caller], [[1, true], 3, 'ann'], 'the daily limit counts everyone\'s calls');
  const card = (await ok('GET', `/api/leads/${id}/people`, 'admin')).people.find((p: any) => p.name === 'ann');
  assert.deepEqual([card.calls, card.connected], [3, 3]);
});

// ---------------------------------------------------------------- One owner: exactly as today

test('a lead with one owner is untouched by all this', async () => {
  const id = k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann });
  await ok('POST', `/api/leads/${id}/call`, 'ann', { disposition: 'Wrong Number' });
  assert.deepEqual([k.raw(id).stage, k.raw(id).do_not_contact, k.raw(id).last_disposition], ['Unqualified', 1, 'Wrong Number']);
  await ok('PATCH', `/api/leads/${id}`, 'ann', { do_not_contact: false, notes: 'kept' });
  assert.deepEqual([k.raw(id).do_not_contact, k.raw(id).notes], [0, 'kept'], 'the owner may remove the mark, as today');
  await ok('POST', `/api/leads/${id}/stage`, 'boss', { stage: 'Contacted', person_id: 12345 });
  await ok('POST', `/api/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  assert.deepEqual([k.raw(id).owner_id, k.raw(id).presales_id, k.raw(id).stage], [k.ids.cm, k.ids.ann, 'Qualified']);
  assert.ok((await see('wide', id)).timeline.some((t: any) => t.actor === 'ann'), 'everyone who sees the lead still sees everyone\'s work');
  assert.equal(sl.isShared(id), false);
  assert.equal(k.db.get('SELECT COUNT(*) n FROM lead_work_owner WHERE lead_id = ?', id).n, 0);
  const page = await ok('GET', `/api/leads/${id}/people`, 'admin');
  assert.deepEqual([page.shared, page.people.map((p: any) => p.name), page.earlier.map((p: any) => p.name).sort()], [false, ['cm'], ['ann', 'boss']]);
});
