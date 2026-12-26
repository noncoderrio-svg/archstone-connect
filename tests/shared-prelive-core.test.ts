// Shared leads, the checks before going live: each test does the same steps on a lead with one owner and on a shared lead, and the
// two answers must be the same for a caller. An admin must still read everything each person did.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-prelive-core');
let k: SharedKit;
let sl: typeof import('../server/services/sharedLeads.ts');
let wa: typeof import('../server/services/whatsapp.ts');
let auth: typeof import('../server/auth.ts');
let flats = 0;

const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const call = (method: string, path: string, who: string, body?: unknown) => k.call(method, `/api${path}`, who, body);
const ok = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await call(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
};
const see = (who: string, id: number) => ok('GET', `/leads/${id}`, who);
const allow = (who: string, ...actions: string[]) => { for (const a of actions) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], a); };
const unit = (project: number) => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'Y', 1, ?, 90)`, project, `Y${flats += 1}`).id as number;
const says = (id: number, body: string) => wa.receiveInbound({ phone: k.raw(id).phone, body, simulated: true });
const lines = (page: any) => page.timeline.map((t: any) => `${t.title} <${t.actor}> ${t.body}`);
const titles = (page: any) => page.timeline.map((t: any) => `${t.title} <${t.actor}>`).sort();

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  sl = await import('../server/services/sharedLeads.ts');
  wa = await import('../server/services/whatsapp.ts');
  auth = await import('../server/auth.ts');
  k.db.run('DELETE FROM workflow_rules');
  k.db.run('UPDATE automations SET enabled = 0');
  // dee: a second telecaller under boss. sh1: the site head of the first project.
  await k.addUser('dee', 'telecaller', [k.p1]);
  await k.addUser('sh1', 'site_head', [k.p1]);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.boss, k.ids.dee);
  allow('sh1', 'approval.review', 'visit.checkin');
  allow('dee', 'unit.book');
  allow('boss', 'lead.reassign');
});
after(async () => { await new Promise((done) => { setTimeout(done, 4000); }); k.stop(); });

// ---------------------------------------------------------------- (a) number columns keep their type

test('an id sent as text matches a shared lead just as it matches a lead with one owner', async () => {
  const normal = [1, 2, 3].map((n) => k.lead({ name: `Typed ${n}`, owner_id: k.ids.ann, presales_id: k.ids.ann }));
  await k.shared(['bob', 'cat'], { name: 'Typed elsewhere' });
  const mine = await k.shared(['ann', 'bob'], { name: 'Typed shared' });
  const expected = [...normal, mine].sort((a, b) => a - b);

  for (const who of ['ann', 'boss']) {
    const v = sl.leadView(auth.userById(k.ids[who])!);
    const ids = (where: string, value: unknown) => k.db.all(`SELECT l.id FROM ${v.from} l WHERE ${v.sql} AND l.name LIKE 'Typed%' AND ${where}`, value).map((r: any) => r.id).sort((a: number, b: number) => a - b);
    for (const column of ['owner_id', 'presales_id']) {
      assert.deepEqual(ids(`l.${column} = ?`, String(k.ids.ann)), expected, `${who}: ${column} as text`);
      assert.deepEqual(ids(`l.${column} = ?`, k.ids.ann), expected, `${who}: ${column} as a number`);
    }
    for (const column of ['do_not_contact', 'unread_count', 'wa_opt_in', 'bot_tries', 'drip_count']) {
      assert.deepEqual(ids(`l.${column} = ?`, '0'), ids(`l.${column} = ?`, 0), `${who}: ${column}`);
      assert.ok(ids(`l.${column} = ?`, '0').includes(mine), `${who}: ${column} = '0' finds the shared lead`);
    }
    const types = k.db.all(`SELECT DISTINCT typeof(l.owner_id) AS o, typeof(l.presales_id) AS p, typeof(l.do_not_contact) AS d, typeof(l.unread_count) AS u FROM ${v.from} l WHERE l.name LIKE 'Typed%'`)
      .map((r: any) => `${r.o} ${r.p} ${r.d} ${r.u}`);
    assert.deepEqual(types, ['integer integer integer integer'], `${who}: the same types on every lead`);

    const page = await ok('GET', `/leads?owner=${k.ids.ann}&q=Typed`, who);
    assert.deepEqual(page.leads.map((l: any) => l.id).sort((a: number, b: number) => a - b), expected, `${who}: the person filter lists normal and shared leads`);
  }
  // Whose booking it is, as a number too.
  const typeOf = k.db.get(`SELECT typeof(${sl.BOOKING_PERSON_SQL}) AS t FROM leads l LEFT JOIN bookings b ON b.lead_id = l.id WHERE l.id = ?`, normal[0]).t;
  assert.equal(typeOf, 'integer');
});

// ---------------------------------------------------------------- (b) the word Office

test('a site head who checks in and approves is named on a shared lead as on any other', async () => {
  const one = k.lead({ name: 'Head One', owner_id: k.ids.dee, presales_id: k.ids.dee });
  const shared = await k.shared(['dee', 'bob'], { name: 'Head Shared' });
  const seen: Record<number, { titles: string[]; reviewed: unknown[]; listed: unknown[] }> = {};
  for (const id of [one, shared]) {
    const v = await ok('POST', '/visits', 'dee', { lead_id: id, project_id: k.p1, scheduled_at: at(0.01) });
    await ok('POST', `/visits/${v.id}/checkin`, 'sh1', { otp: k.db.get('SELECT otp FROM site_visits WHERE id = ?', v.id).otp });
    await ok('POST', `/visits/${v.id}/complete`, 'sh1', { status: 'Completed', rating: 4, feedback: 'liked it' });
    const a = await ok('POST', '/approvals', 'dee', { type: 'booking', lead_id: id, unit_id: unit(k.p1), amount_lakhs: 80 });
    await ok('POST', `/approvals/${a.id}/review`, 'sh1', { approve: true });
    const page = await see('dee', id);
    seen[id] = {
      titles: titles(page).filter((t: string) => !t.startsWith('Assigned to')),
      reviewed: page.approvals.map((x: any) => x.reviewed_by),
      listed: (await ok('GET', '/approvals', 'dee')).approvals.filter((x: any) => x.lead_id === id).map((x: any) => x.reviewed_by),
    };
  }
  assert.ok(seen[one].titles.some((t) => t.endsWith('<sh1>')), 'the site head is named on the lead with one owner');
  assert.deepEqual(seen[shared].titles, seen[one].titles);
  assert.ok(!seen[shared].titles.some((t) => t.includes('Office')));
  assert.deepEqual(seen[shared].reviewed, [k.ids.sh1]);
  assert.deepEqual(seen[shared].reviewed, seen[one].reviewed);
  assert.deepEqual(seen[shared].listed, seen[one].listed);
  // A colleague with a part of their own is still never named: the admin sees bob, dee's page does not hold his name.
  await ok('POST', `/leads/${shared}/note`, 'bob', { body: 'bob was here' });
  assert.ok(!JSON.stringify(await see('dee', shared)).includes('bob was here'));
});

test('after a hand-off the receiver reads the name of the manager who booked the visit', async () => {
  const one = k.lead({ name: 'Hand One', owner_id: k.ids.ann, presales_id: k.ids.ann });
  const shared = await k.shared(['ann', 'bob'], { name: 'Hand Shared' });
  const seen: Record<number, { titles: string[]; booked: unknown[] }> = {};
  for (const id of [one, shared]) {
    await ok('POST', '/visits', 'boss', { lead_id: id, project_id: k.p1, scheduled_at: at(2) });
    await ok('POST', `/leads/${id}/tasks`, 'boss', { type: 'Call back', due_at: at(1) });
    await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
    const page = await see('cm', id);
    seen[id] = { titles: titles(page), booked: (await ok('GET', '/visits', 'cm')).visits.filter((x: any) => x.lead_id === id).map((x: any) => x.booked_by) };
  }
  assert.deepEqual(seen[one].booked, ['boss']);
  assert.deepEqual(seen[shared].booked, ['boss']);
  assert.ok(!seen[shared].titles.some((t) => t.includes('Office')), JSON.stringify(seen[shared].titles));
  assert.ok(seen[shared].titles.includes('Site visit scheduled <boss>'), JSON.stringify(seen[shared].titles));
});

// ---------------------------------------------------------------- (c) the first share

test('at the first share the owner who stays keeps the lines of their manager and of people who get no part', async () => {
  const id = k.lead({ name: 'First Share Keeps', owner_id: k.ids.ann, presales_id: k.ids.ann });
  k.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'created', 'Lead created', '', ?)`, id, k.ids.boss);
  await ok('POST', `/leads/${id}/note`, 'boss', { body: 'Ann, offer him the 2 BHK' });
  await ok('POST', `/leads/${id}/call`, 'boss', { disposition: 'Interested', notes: 'boss called' });
  await ok('POST', `/leads/${id}/labels`, 'boss', { labels: ['VIP'] });
  await ok('POST', `/leads/${id}/tasks`, 'boss', { type: 'Call back', due_at: at(1) });
  await ok('POST', '/visits', 'boss', { lead_id: id, project_id: k.p1, scheduled_at: at(2) });
  // Someone who will have no part either: a site head adds a note.
  k.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', 'Note added', 'site head saw them', ?)`, id, k.ids.sh1);
  // And a colleague who will get a part: the owner read their old note, so it stays on her page under the same name. Only what
  // that colleague writes from then on is out of her sight.
  k.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', 'Note added', 'bob wrote this before', ?)`, id, k.ids.bob);

  const was = await see('ann', id);
  await k.share(id, ['ann', 'bob']);
  const now = await see('ann', id);
  const gone = lines(was).filter((l: string) => !lines(now).includes(l));
  assert.deepEqual(gone, [], 'nothing the owner read yesterday is gone');
  assert.ok(lines(now).some((l: string) => l.startsWith('Lead created <boss>')));
  assert.ok(lines(now).some((l: string) => l.includes('site head saw them')));
  assert.ok(lines(now).some((l: string) => l.startsWith('Note added <bob>') && l.includes('bob wrote this before')), 'a line she read does not vanish or lose its name');
  await ok('POST', `/leads/${id}/note`, 'bob', { body: 'bob works it now' });
  assert.ok(!JSON.stringify(await see('ann', id)).includes('bob works it now'), 'what the colleague writes now is their own');
  assert.deepEqual([now.tasks.length, now.visits.length], [was.tasks.length, was.visits.length]);

  const bob = JSON.stringify(await see('bob', id));
  for (const secret of ['offer him the 2 BHK', 'boss called', 'site head saw them']) assert.ok(!bob.includes(secret), `the new person does not read "${secret}"`);
  const admin = lines(await see('admin', id));
  assert.equal(admin.filter((l: string) => l.startsWith('Lead created')).length, 1, 'the admin still reads the first line once');
  for (const text of ['offer him the 2 BHK', 'site head saw them', 'bob wrote this before']) assert.ok(admin.some((l: string) => l.includes(text)), `the admin reads "${text}"`);
});

// ---------------------------------------------------------------- (d) what each person wrote down

test('the admin reads the notes and buyer details of every caller on their card, a manager those of their own people', async () => {
  const id = await k.shared(['ann', 'bob'], { name: 'Admin Reads' });
  await ok('PATCH', `/leads/${id}`, 'bob', { notes: 'BOBNOTES wants sea view', email: 'bobgot@x.test', budget_lakhs: 777, configuration: '9 BHK', preferred_location: 'Bobtown', timeline: 'Bob months', profile: { occupation: 'BOBPROFILE' } });
  await ok('PATCH', `/leads/${id}`, 'ann', { notes: 'ANNNOTES', budget_lakhs: 111 });

  const cards = (await ok('GET', `/leads/${id}/people`, 'admin')).people;
  const bob = cards.find((c: any) => c.user_id === k.ids.bob).details;
  assert.deepEqual([bob.notes, bob.email, bob.budget_lakhs, bob.configuration, bob.preferred_location, bob.timeline],
    ['BOBNOTES wants sea view', 'bobgot@x.test', 777, '9 BHK', 'Bobtown', 'Bob months']);
  assert.equal(bob.profile.occupation, 'BOBPROFILE');
  assert.equal(cards.find((c: any) => c.user_id === k.ids.ann).details.notes, 'ANNNOTES');

  // The manager: only ann's card, with ann's details and nothing of bob's.
  const forBoss = await ok('GET', `/leads/${id}/people`, 'boss');
  assert.deepEqual(forBoss.people.map((c: any) => c.user_id), [k.ids.ann]);
  assert.deepEqual([forBoss.people[0].details.notes, forBoss.people[0].details.budget_lakhs], ['ANNNOTES', 111]);
  assert.ok(!JSON.stringify(forBoss).includes('BOB'));

  // The same card on a lead with one owner has the same fields.
  const one = k.lead({ name: 'One Reads', owner_id: k.ids.ann, presales_id: k.ids.ann, notes: 'ONENOTES', budget_lakhs: 55 });
  const oneCard = (await ok('GET', `/leads/${one}/people`, 'boss')).people[0];
  assert.deepEqual(Object.keys(oneCard).sort(), Object.keys(forBoss.people[0]).sort());
  assert.deepEqual(Object.keys(oneCard.details).sort(), ['budget_lakhs', 'configuration', 'email', 'notes', 'preferred_location', 'profile', 'timeline']);
  assert.deepEqual([oneCard.details.notes, oneCard.details.budget_lakhs], ['ONENOTES', 55]);

  // A site head sees a part by its project, not as a manager of that person: no details.
  const head = sl.peopleCards(auth.userById(k.ids.site)!, id);
  assert.ok(head.every((c) => c.details === undefined));
});

// ---------------------------------------------------------------- (e) a manager cannot tell which leads are shared

test('a manager reads the same card, the same "for" and reaches the team member, shared or not', async () => {
  const one = k.lead({ name: 'Boss One', owner_id: k.ids.ann, presales_id: k.ids.ann });
  const shared = await k.shared(['ann', 'bob'], { name: 'Boss Shared' });
  const seen: Record<number, any> = {};
  for (const id of [one, shared]) {
    // ann calls first, so the stage has moved already: a manager's call moves nobody's stage on a shared lead (routes/crm.ts).
    await ok('POST', `/leads/${id}/call`, 'ann', { disposition: 'Busy' });
    await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
    await ok('POST', `/leads/${id}/tasks`, 'boss', { type: 'Send brochure', due_at: at(2) });
    await ok('POST', `/leads/${id}/note`, 'boss', { body: 'Ann, call him today' });
    await ok('POST', `/leads/${id}/call`, 'boss', { disposition: 'Interested', notes: 'boss spoke to him' });
    const ann = lines(await see('ann', id));
    await ok('PATCH', `/leads/${id}`, 'ann', { do_not_contact: true });
    const card = (await ok('GET', `/leads/${id}/people`, 'boss')).people[0];
    const work = (await ok('GET', `/leads/${id}/work`, 'boss')).rows;
    seen[id] = {
      ann: ann.filter((l: string) => l.includes('<boss>')).sort(),
      card: [card.status, card.closed_reason, card.closed_at, card.next_follow_up?.type ?? null],
      work: work.map((r: any) => `${r.title} by ${r.actor} for ${r.for}`).filter((l: string) => !l.startsWith('Assigned to')).sort(),
      onlyAnn: (await ok('GET', `/leads/${id}/work?person=${k.ids.ann}`, 'boss')).rows.map((r: any) => `${r.title} by ${r.actor}`).filter((l: string) => !l.startsWith('Assigned to')).sort(),
    };
  }
  assert.ok(seen[one].ann.some((l: string) => l.includes('Ann, call him today')) && seen[one].ann.some((l: string) => l.includes('boss spoke to him')));
  assert.deepEqual(seen[shared].ann, seen[one].ann, 'the manager\'s note and call reach the team member');
  assert.deepEqual(seen[one].card, ['closed', 'do_not_contact', null, 'Call back']);
  assert.deepEqual(seen[shared].card, seen[one].card, 'closed_at and the next follow-up read the same');
  assert.ok(seen[one].work.includes('Follow-up set: Send brochure by boss for boss'));
  assert.deepEqual(seen[shared].work, seen[one].work, '"for" follows the rule of a lead with one owner');
  assert.deepEqual(seen[shared].onlyAnn, seen[one].onlyAnn);
  // The colleague reads none of it, and the admin all of it.
  const bob = JSON.stringify(await see('bob', shared));
  assert.ok(!bob.includes('Ann, call him today') && !bob.includes('boss spoke to him'));
  assert.ok(JSON.stringify(await see('admin', shared)).includes('Ann, call him today'));
  // The admin still reads the time the part was closed.
  assert.ok((await ok('GET', `/leads/${shared}/people`, 'admin')).people.find((c: any) => c.user_id === k.ids.ann).closed_at);
});

test('a manager with two of their people on one lead: a note with no name reaches neither', async () => {
  const id = await k.shared(['ann', 'dee'], { name: 'Two Of Boss' });
  await ok('POST', `/leads/${id}/note`, 'boss', { body: 'meant for one of you' });
  for (const who of ['ann', 'dee']) assert.ok(!JSON.stringify(await see(who, id)).includes('meant for one of you'), who);
  assert.ok(JSON.stringify(await see('boss', id)).includes('meant for one of you'));
});

// ---------------------------------------------------------------- (f) a manager takes over a telecaller's part

test('a telecaller whose lead a manager takes over keeps it as pre-sales, shared or not', async () => {
  const one = k.lead({ name: 'Take One', owner_id: k.ids.ann, presales_id: k.ids.ann });
  const shared = await k.shared(['ann', 'bob'], { name: 'Take Shared' });
  const seen: Record<number, any> = {};
  for (const id of [one, shared]) {
    await ok('POST', `/leads/${id}/note`, 'ann', { body: 'my own note' });
    await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
    await ok('POST', '/leads/assign', 'boss', { lead_ids: [id], owner_id: k.ids.boss, override_reason: 'I will close this one' });
    const page = await call('GET', `/leads/${id}`, 'ann');
    assert.equal(page.status, 200, `ann still opens ${id}`);
    seen[id] = {
      who: [page.data.lead.owner_id, page.data.lead.presales_id, page.data.lead.do_not_contact],
      listed: (await ok('GET', '/leads?q=Take', 'ann')).leads.some((l: any) => l.id === id),
      note: lines(page.data).some((l: string) => l.includes('my own note')),
      assigned: titles(page.data).filter((t: string) => t.startsWith('Assigned to boss')),
      tasks: page.data.tasks.length,
      canNote: (await call('POST', `/leads/${id}/note`, 'ann', { body: 'still here' })).status,
      boss: (await see('boss', id)).lead.owner_id,
    };
  }
  assert.deepEqual(seen[one].who, [k.ids.boss, k.ids.ann, 0]);
  assert.deepEqual(seen[shared], seen[one]);
  const part = k.part(shared, 'ann');
  assert.deepEqual([part.status, part.closed_reason], ['closed', 'handed_over']);
  assert.equal(k.part(shared, 'bob').status, 'active', 'nobody else is touched');

  // Given to another telecaller, that one is the pre-sales and the first no longer has the lead: on both kinds of lead.
  const one2 = k.lead({ name: 'Give One', owner_id: k.ids.ann, presales_id: k.ids.ann });
  const shared2 = await k.shared(['ann', 'bob'], { name: 'Give Shared' });
  for (const id of [one2, shared2]) {
    await ok('POST', '/leads/assign', 'boss', { lead_ids: [id], owner_id: k.ids.dee });
    assert.equal((await call('GET', `/leads/${id}`, 'ann')).status, 404, `ann no longer has ${id}`);
    assert.equal((await see('dee', id)).lead.owner_id, k.ids.dee);
  }
  assert.equal(k.part(shared2, 'ann').status, 'removed');
});

// ---------------------------------------------------------------- (g) the chat after a change of main person

test('a new main person reads no message that names a colleague, by any word of the name', async () => {
  const cases: [string, string][] = [
    ['Om Sharma', 'Hi Om, you called me about the flat'],
    ['Ravi Kulkarni', 'Mr Kulkarni called me yesterday'],
    ['Neha Joshi', 'Hi Neha, you called me'],
  ];
  try {
    for (const [name, text] of cases) {
      k.db.run('UPDATE users SET name = ? WHERE id = ?', name, k.ids.cat);
      const id = await k.shared(['cat', 'bob']);
      await says(id, 'Is the flat still free?');
      await says(id, text);
      await ok('PATCH', `/leads/${id}/people/${k.ids.bob}`, 'admin', { main: true });
      const bodies = (await ok('GET', `/inbox/${id}`, 'bob')).messages.map((m: any) => m.body);
      // The old main person did nothing on the lead, so what the customer wrote before the name stays, as on any other lead.
      assert.deepEqual(bodies, ['Is the flat still free?'], name);
      const row = (await ok('GET', '/inbox', 'bob')).conversations.find((c: any) => c.id === id);
      assert.ok(!JSON.stringify(row ?? {}).includes(text), `${name}: not in the inbox list`);
      assert.equal((await ok('GET', `/inbox/${id}`, 'admin')).messages.length, 2, 'the admin reads all');
    }
  } finally { k.db.run(`UPDATE users SET name = 'cat' WHERE id = ?`, k.ids.cat); }
});

test('once the old main person has worked the lead, the next person starts with an empty chat and the office is told', async () => {
  try {
    k.db.run('UPDATE users SET name = ? WHERE id = ?', 'Priya Nair', k.ids.cat);
    for (const work of ['note', 'call', 'stage', 'task']) {
      const id = await k.shared(['cat', 'bob']);
      if (work === 'note') await ok('POST', `/leads/${id}/note`, 'cat', { body: 'spoke to her' });
      else if (work === 'call') await ok('POST', `/leads/${id}/call`, 'cat', { disposition: 'Interested' });
      else if (work === 'stage') await ok('POST', `/leads/${id}/stage`, 'cat', { stage: 'Qualified' });
      else await ok('POST', `/leads/${id}/tasks`, 'cat', { type: 'Call back', due_at: new Date(Date.now() + 86400000).toISOString() });
      await says(id, 'प्रिया जी ने मुझे कॉल किया था');
      k.db.run('DELETE FROM notifications WHERE user_id = ?', k.ids.admin);
      await ok('PATCH', `/leads/${id}/people/${k.ids.bob}`, 'admin', { main: true });
      assert.deepEqual((await ok('GET', `/inbox/${id}`, 'bob')).messages, [], `${work}: nothing from before the change`);
      const row = (await ok('GET', '/inbox', 'bob')).conversations.find((c: any) => c.id === id);
      assert.ok(!JSON.stringify(row ?? {}).includes('प्रिया'), `${work}: not in the inbox list`);
      assert.equal((await ok('GET', `/inbox/${id}`, 'admin')).messages.length, 1, 'the admin reads all');
      assert.ok(k.notes('admin').some((n) => n.title === 'WhatsApp waits for an answer'), 'the admins are told that the customer waits');
      // The chat goes on from here for the new person.
      await says(id, 'Hello again');
      assert.deepEqual((await ok('GET', `/inbox/${id}`, 'bob')).messages.map((m: any) => m.body), ['Hello again']);
    }
  } finally { k.db.run(`UPDATE users SET name = 'cat' WHERE id = ?`, k.ids.cat); }
});
