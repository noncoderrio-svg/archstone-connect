// The last holes found in shared leads, each with its own test. Where a shared lead must read like any other, the same steps are done
// on a lead with one owner and the two answers are compared.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-final');
let k: SharedKit;
let sl: typeof import('../server/services/sharedLeads.ts');
let wa: typeof import('../server/services/whatsapp.ts');
let flats = 0;

const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const sql = (text: string, ...p: unknown[]) => k.db.run(text, ...p).id as number;
const call = (method: string, path: string, who: string, body?: unknown) => k.call(method, `/api${path}`, who, body);
const ok = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await call(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
};
const see = (who: string, id: number) => ok('GET', `/leads/${id}`, who);
const allow = (who: string, ...actions: string[]) => { for (const a of actions) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], a); };
const usual = () => k.db.run('DELETE FROM user_permissions');
const unit = () => sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'Z', 1, ?, 90)`, k.p1, String(flats += 1));
const flat = async (who: string, id: number) => (await ok('GET', `/projects/${k.p1}/units`, who)).units.find((u: any) => u.id === id);
const says = (id: number, body: string) => wa.receiveInbound({ phone: k.raw(id).phone, body, simulated: true });
const chat = async (who: string, id: number) => (await ok('GET', `/inbox/${id}`, who));
const row = async (who: string, id: number) => (await ok('GET', '/inbox', who)).conversations.find((c: any) => c.id === id);
const lines = (v: any) => v.timeline.map((t: any) => `${t.type} | ${t.title} | ${t.body} | ${t.actor}`).sort();

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  sl = await import('../server/services/sharedLeads.ts');
  wa = await import('../server/services/whatsapp.ts');
  k.db.run('DELETE FROM workflow_rules');
  k.db.run('UPDATE automations SET enabled = 0');
});
after(async () => { await new Promise((done) => { setTimeout(done, 4000); }); k.stop(); });

// ---------------------------------------------------------------- WhatsApp and the main person

test('a new main person does not read what was written while a colleague had the chat', async () => {
  const id = await k.shared(['ann', 'bob']);
  await says(id, 'What is the price?');
  await ok('POST', `/inbox/${id}/text`, 'ann', { body: 'Hello, this is Ann from Archstone, I called you today' });
  await says(id, 'Thank you Ann');
  const annsRow = await row('ann', id);
  await ok('PATCH', `/leads/${id}/people/${k.ids.bob}`, 'admin', { main: true });
  // What the customer wrote first stays: it names nobody.
  const bobs = await chat('bob', id);
  assert.deepEqual(bobs.messages.map((m: any) => m.body), ['What is the price?']);
  const inbox = await row('bob', id);
  assert.deepEqual([inbox.last_body, inbox.last_direction, inbox.unread_count], ['What is the price?', 'in', 0]);
  assert.doesNotMatch(JSON.stringify([bobs, inbox, await see('bob', id)]), /\bann\b/i);
  assert.deepEqual((await chat('ann', id)).messages, []);
  assert.equal((await chat('admin', id)).messages.length, 3);
  assert.equal(k.notes('admin').at(-1)!.title, 'WhatsApp waits for an answer', 'the customer was waiting, and only the office can see it');
  // The chat goes on as usual, and back again: each reads their own time.
  await says(id, 'Is it still free?');
  assert.equal((await row('bob', id)).unread_count, 1);
  await ok('POST', `/inbox/${id}/text`, 'bob', { body: 'Yes, bob here' });
  await ok('PATCH', `/leads/${id}/people/${k.ids.ann}`, 'admin', { main: true });
  const back = await chat('ann', id);
  assert.ok(back.messages.some((m: any) => m.body === 'Thank you Ann') && !JSON.stringify(back).includes('bob here'));
  assert.ok((await row('ann', id)).last_message_at >= annsRow.last_message_at);
});

test('with nothing left to read, the chat page and its columns are those of a lead without a chat', async () => {
  const id = await k.shared(['ann', 'bob']);
  await says(id, 'Hi Ann, you called me');
  k.db.run(`UPDATE leads SET sentiment = 'positive', intent = 'price', language = 'hi', drip_count = 2, bot_state = 'done' WHERE id = ?`, id);
  allow('ann', 'lead.delete');
  await ok('DELETE', `/leads/${id}`, 'ann'); // No admin step: the server makes bob the main person by itself.
  assert.equal(k.raw(id).owner_id, k.ids.bob);
  const never = sl.viewLead(await userOf('bob'), await k.shared(['bob', 'cat']));
  const mine = sl.viewLead(await userOf('bob'), id);
  for (const c of ['unread_count', 'last_message_at', 'last_inbound_at', 'sentiment', 'intent', 'bot_state', 'drip_count']) assert.equal(mine[c] || 0, never[c] || 0, c);
  assert.equal(await row('bob', id), undefined);
  assert.deepEqual([(await chat('bob', id)).messages, (await chat('bob', id)).window_open], [[], false]);
  // The office can still answer in the open window.
  assert.equal((await chat('admin', id)).window_open, true);
  await ok('POST', `/inbox/${id}/text`, 'admin', { body: 'From the office' });
  assert.deepEqual((await chat('bob', id)).messages.map((m: any) => m.body), ['From the office']);
  usual();
});

test('a booking by someone else and a merge switch the chat the same way', async () => {
  allow('bob', 'unit.book');
  const id = await k.shared(['ann', 'bob']);
  await ok('PATCH', `/leads/${id}`, 'admin', { name: 'Chat Customer' });
  await says(id, 'Hello');
  await ok('POST', `/inbox/${id}/text`, 'ann', { body: 'Ann again' });
  const ask = (await ok('POST', '/approvals', 'bob', { type: 'booking', lead_id: id, unit_id: unit(), amount_lakhs: 70 })).id;
  await ok('POST', `/approvals/${ask}/review`, 'admin', { approve: true });
  assert.equal(k.raw(id).owner_id, k.ids.bob);
  assert.ok(!JSON.stringify([await chat('bob', id), await row('bob', id)]).includes('Ann again'));
  const keep = await k.shared(['bob', 'cat']);
  const other = k.lead({ owner_id: k.ids.ann });
  await says(other, 'Hello');
  await ok('POST', `/inbox/${other}/text`, 'ann', { body: 'Ann once more' });
  await ok('POST', '/leads/merge', 'admin', { keep_id: keep, merge_id: other });
  assert.ok(!JSON.stringify([await chat('bob', keep), await row('bob', keep)]).includes('Ann once more'));
  assert.ok(JSON.stringify(await chat('admin', keep)).includes('Ann once more'));
  usual();
});

const userOf = async (who: string) => (await import('../server/auth.ts')).userById(k.ids[who])!;

// ---------------------------------------------------------------- A manager's people page

test('a manager gets the same people page for a lead with one owner', async () => {
  const [one, two] = [k.lead({ owner_id: k.ids.ann }), await k.shared(['ann', 'bob'])];
  for (const id of [one, two]) await ok('POST', `/leads/${id}/note`, 'ann', { body: 'a note' });
  k.db.run(`INSERT INTO activities(lead_id, type, title, actor_id) VALUES(?, 'note', 'Note added', ?)`, one, k.ids.bob);
  const pages = await Promise.all([one, two].map((id) => ok('GET', `/leads/${id}/people`, 'boss')));
  const shape = (p: any) => ({ ...p, lead: Object.keys(p.lead), people: p.people.map((c: any) => ({ ...c, added_at: '', score: 0 })) });
  assert.deepEqual(shape(pages[0]), shape(pages[1]));
  assert.deepEqual((await ok('GET', `/leads/${one}/work?person=${k.ids.ann}`, 'boss')).rows.map((r: any) => r.actor), ['ann']);
  // Nobody else learns that the page exists, on either lead.
  for (const id of [one, two]) for (const who of ['ann', 'bob', 'cm', 'src', 'site']) if (!(who === 'site' && id === two)) assert.equal((await call('GET', `/leads/${id}/people`, who)).status, 404, `${who} ${id}`);
  // After a hand-off to somebody else's team, on both.
  for (const id of [one, two]) await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  const later = await Promise.all([one, two].map((id) => ok('GET', `/leads/${id}/people`, 'boss')));
  for (const p of later) assert.deepEqual(p.people.map((c: any) => [c.name, c.status, c.closed_reason]), [['ann', 'closed', 'handed_over']]);
});

// ---------------------------------------------------------------- After a hand-off

test('the receiver of a hand-off reads the same names, pre-sales and lines as on any other lead', async () => {
  allow('bob', 'lead.reassign');
  const views: any[] = [];
  const answers: any[] = [];
  const when = at(2);
  const next = at(3);
  for (const id of [k.lead({ owner_id: k.ids.bob, presales_id: k.ids.bob, project_id: k.p2 }), await k.shared(['bob', 'ann'], { project_id: k.p2 })]) {
    await ok('POST', `/leads/${id}/tasks`, 'bob', { type: 'Call back', due_at: next, notes: 'after lunch' });
    await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: when });
    await ok('POST', `/leads/${id}/handoff`, 'bob', { sales_id: k.ids.cm, notes: 'please take over' });
    const v = await see('cm', id);
    assert.doesNotMatch(JSON.stringify(v), /Office/);
    views.push({ owner: v.lead.owner_name, presales: v.lead.presales_name, stage: v.lead.stage, lines: lines(v).filter((l: string) => !/^assign \| Assigned to bob/.test(l)), tasks: v.tasks.length, visits: v.visits.length });
    // Bob can still plan on it, and give it to someone else, with the same answers.
    const mine = [await call('POST', `/leads/${id}/tasks`, 'bob', { type: 'Call back', due_at: next }), await call('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(4) })];
    answers.push(mine.map((r) => [r.status, r.data.error]));
  }
  assert.deepEqual(views[1], views[0]);
  assert.deepEqual(answers, Array(2).fill(Array(2).fill([201, undefined])));
  const given: unknown[] = [];
  for (const id of [k.lead({ owner_id: k.ids.bob, presales_id: k.ids.bob }), await k.shared(['bob', 'ann'])]) {
    await ok('POST', `/leads/${id}/handoff`, 'bob', { sales_id: k.ids.cm, notes: 'please take over' });
    const r = await call('POST', '/leads/assign', 'bob', { lead_ids: [id], owner_id: k.ids.boss });
    const v = await see('boss', id);
    given.push([r.status, r.data, (await see('bob', id)).lead.owner_name, v.lead.owner_name, v.lead.presales_name, (await call('GET', `/leads/${id}`, 'cm')).status]);
  }
  assert.deepEqual(given[1], given[0]);
  assert.equal((given[0] as any)[0], 200);
  usual();
});

test('a visit planned after a hand-off still sends its code, and a stop still stops it', async () => {
  const template = sql(`INSERT INTO wa_templates(name, category, body, status) VALUES('final_visit', 'UTILITY', 'Your code is {{otp}}', 'approved')`);
  k.db.run(`UPDATE automations SET enabled = 1, template_id = ? WHERE key = 'visit_confirm'`, template);
  const id = await k.shared(['bob', 'ann']);
  await ok('POST', `/leads/${id}/handoff`, 'bob', { sales_id: k.ids.cm, notes: 'please take over' });
  const visit = await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(2) });
  assert.equal(visit.whatsapp_sent, true);
  assert.equal((await ok('POST', `/visits/${visit.id}/reschedule`, 'bob', { scheduled_at: at(3) })).whatsapp_sent, true);
  await ok('POST', `/leads/${id}/stop`, 'admin', { on: true });
  assert.equal((await call('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(2) })).status, 422);
  k.db.run('UPDATE automations SET enabled = 0');
});

test('giving a handed-over lead on when the receiver had a part of their own moves nobody and tells only the admins', async () => {
  allow('bob', 'lead.reassign');
  const id = await k.shared(['bob', 'cm']);
  await ok('POST', `/leads/${id}/handoff`, 'bob', { sales_id: k.ids.cm, notes: 'please take over' });
  const cm = await see('cm', id);
  await ok('POST', '/leads/assign', 'bob', { lead_ids: [id], owner_id: k.ids.cat, override_reason: 'cat knows him' });
  assert.equal((await see('bob', id)).lead.owner_name, 'cat');
  assert.deepEqual([await see('cm', id), k.part(id, 'cat')], [cm, undefined]);
  assert.equal(k.notes('admin').at(-1)!.title, 'Shared lead needs a person');
  usual();
});

// ---------------------------------------------------------------- Approvals and flats

test('a request turned down by a colleague\'s booking does not say whose manager approved it', async () => {
  allow('ann', 'unit.book'); allow('bob', 'unit.book'); allow('boss', 'approval.review');
  const id = await k.shared(['ann', 'bob']);
  const asks: Record<string, number> = {};
  for (const who of ['ann', 'bob']) asks[who] = (await ok('POST', '/approvals', who, { type: 'booking', lead_id: id, unit_id: unit(), amount_lakhs: 70 })).id;
  await ok('POST', `/approvals/${asks.ann}/review`, 'boss', { approve: true });
  const both = async (who: string) => [(await see(who, id)).approvals.find((a: any) => a.id === asks[who]), (await ok('GET', '/approvals', who)).approvals.find((a: any) => a.id === asks[who])];
  for (const a of await both('bob')) assert.deepEqual([a.status, a.reviewed_by, a.requested_by], ['rejected', null, k.ids.bob]);
  for (const a of await both('ann')) assert.equal(a.reviewed_by, k.ids.boss, 'her own manager, as on any other lead');
  assert.equal((await see('admin', id)).approvals.find((a: any) => a.id === asks.bob).reviewed_by, k.ids.boss);
  usual();
});

test('a booking never takes the flat a colleague holds for the same customer', async () => {
  allow('ann', 'unit.book'); allow('bob', 'unit.book'); allow('boss', 'approval.review');
  const u = unit();
  const id = await k.shared(['ann', 'bob'], { name: 'Hold Customer' });
  const other = await k.shared(['ann', 'cat']);
  const refusals: unknown[] = [];
  for (const lead of [id, other]) {
    const ask = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: lead, unit_id: u, amount_lakhs: 70 })).id;
    await ok('POST', `/units/${u}/hold`, 'bob', { lead_id: id });
    const held = await flat('bob', u);
    const r = await call('POST', `/approvals/${ask}/review`, 'boss', { approve: true });
    refusals.push([r.status, r.data.error]);
    assert.deepEqual(await flat('bob', u), held, 'still held by bob, with the customer\'s name');
    assert.equal(k.part(id, 'bob').status, 'active');
    if (lead === id) {
      const own = await call('POST', `/units/${u}/book`, 'admin', { lead_id: id, amount_lakhs: 70, person_id: k.ids.ann });
      assert.deepEqual([own.status, own.data.error], [409, 'bob holds this flat for the customer. Book it for them, or release that hold first.']);
    }
    await ok('POST', `/approvals/${ask}/review`, 'admin', { approve: false });
    await ok('POST', `/units/${u}/release`, 'bob');
  }
  assert.deepEqual(refusals, Array(2).fill([409, 'This unit has already been booked.']));
  // Their own hold still becomes their booking.
  await ok('POST', `/units/${u}/hold`, 'ann', { lead_id: id });
  const ask = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: u, amount_lakhs: 70 })).id;
  await ok('POST', `/approvals/${ask}/review`, 'boss', { approve: true });
  assert.equal(k.part(id, 'ann').stage, 'Booked');
  usual();
});

test('setting the customer of a held flat does the same whoever it was held for', async () => {
  allow('cm', 'inventory.manage');
  k.db.run('INSERT OR IGNORE INTO user_projects(user_id, project_id) VALUES(?, ?)', k.ids.cm, k.p1);
  const id = await k.shared(['ann', 'cm'], { name: 'Set Customer' });
  const elsewhere = k.lead({ owner_id: k.ids.ann });
  const seen: any[] = [];
  for (const lead of [elsewhere, id]) {
    const u = unit();
    await ok('POST', `/units/${u}/hold`, 'ann', { lead_id: lead });
    await ok('POST', `/units/${u}/customer`, 'cm', { lead_id: id });
    const f = await flat('cm', u);
    seen.push([f.status, f.lead_name, f.held_by_name]);
  }
  assert.deepEqual(seen, Array(2).fill(['Hold', 'Set Customer', 'ann']));
  const ann = (await see('ann', id)).timeline.filter((t: any) => /moved to another customer/.test(t.title));
  assert.deepEqual(ann.map((t: any) => t.body), ['']);
  usual();
});

// ---------------------------------------------------------------- The first share

test('the owner who stays keeps the office\'s files, the numbers and the visits they could read', async () => {
  const id = k.lead({ owner_id: k.ids.ann });
  sql(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', 'Note added', 'word of cat', ?)`, id, k.ids.cat);
  sql(`INSERT INTO documents(lead_id, type, filename, mime, size, storage_name, uploaded_by) VALUES(?, 'PAN', 'office.pdf', 'application/pdf', 1, 'f1', ?)`, id, k.ids.admin);
  await ok('POST', `/leads/${id}/phones`, 'admin', { phone: '9833300011', label: 'wife' });
  await ok('POST', `/leads/${id}/phones`, 'admin', { phone: '9833300012', label: 'work' });
  sql(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, status, created_by) VALUES(?, ?, ?, ?, '1', 'Completed', ?)`, id, k.p1, k.ids.ann, at(-2), k.ids.admin);
  const read = async () => { const v = await see('ann', id); return { documents: v.documents, visits: v.visits, phones: (await ok('GET', `/leads/${id}/phones`, 'ann')).phones }; };
  const was = await read();
  assert.deepEqual([was.documents.length, was.visits.length, was.phones.length], [1, 1, 2]);
  await k.share(id, ['ann', 'bob']);
  assert.deepEqual(await read(), was);
  const bob = await see('bob', id);
  assert.deepEqual([bob.documents, bob.visits, (await ok('GET', `/leads/${id}/phones`, 'bob')).phones], [[], [], []]);
  // cat gets no part, so the owner keeps reading what cat wrote, as before the share. The new person does not.
  assert.ok(JSON.stringify(await see('ann', id)).includes('word of cat'));
  assert.ok(!JSON.stringify(bob).includes('word of cat'));
  await ok('DELETE', `/leads/${id}/phones/${was.phones[0].id}`, 'ann');
  assert.deepEqual((await ok('GET', `/leads/${id}/phones`, 'ann')).phones, [was.phones[1]]);
});

// ---------------------------------------------------------------- Moving a team member's work

test('a manager who moves an absent person\'s work leaves nothing behind that marks a shared lead', async () => {
  const { getSetting, setSetting } = await import('../server/db.ts');
  setSetting('features', { ...getSetting<object>('features', {}), duty: true });
  allow('boss', 'duty.manage', 'lead.reassign');
  const run = async (leads: boolean) => {
    const pair = [k.lead({ owner_id: k.ids.ann }), await k.shared(['ann', 'bob'])];
    for (const id of pair) await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(-0.01) });
    const bob = await see('bob', pair[1]);
    const r = await ok('POST', '/duty/absences', 'boss', { user_id: k.ids.ann, hand_over_followups: true, hand_over_leads: leads, to_user_id: k.ids.cat });
    assert.ok(!('shared_kept' in r));
    const owners = pair.map((id) => k.db.get('SELECT owner_id FROM tasks WHERE lead_id = ?', id).owner_id);
    assert.deepEqual(owners, [k.ids.cat, k.ids.cat]);
    assert.deepEqual(await see('bob', pair[1]), bob, 'the other caller notices nothing');
    return pair;
  };
  const [one, two] = await run(false);
  assert.equal((await call('GET', `/leads/${two}`, 'cat')).status, (await call('GET', `/leads/${one}`, 'cat')).status);
  const [, moved] = await run(true);
  assert.deepEqual([k.part(moved, 'ann').status, k.part(moved, 'cat').status, k.part(moved, 'bob').status], ['removed', 'active', 'active']);
  // A stand-in who works the same lead must not read ann's follow-up on it.
  const known = await k.shared(['ann', 'cat']);
  await ok('POST', `/leads/${known}/tasks`, 'ann', { type: 'Call back', due_at: at(-0.01), notes: 'word of ann' });
  await ok('POST', '/duty/absences', 'boss', { user_id: k.ids.ann, hand_over_followups: true, to_user_id: k.ids.cat });
  assert.ok(!JSON.stringify(await see('cat', known)).includes('word of ann'));
  setSetting('features', { ...getSetting<object>('features', {}), duty: false });
  usual();
});

test('a re-split by a manager moves their person\'s part of a shared number too', async () => {
  allow('boss', 'lead.reassign');
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.boss, k.ids.cat);
  const list = (await ok('POST', '/dialer/lists', 'admin', { name: 'Split list', agent_ids: [k.ids.ann], rows: [1, 2, 3].map((n) => ({ name: `Split ${n}`, phone: `981440000${n}` })) })).id;
  const [one, two, three] = k.db.all('SELECT id FROM leads WHERE call_list_id = ? ORDER BY id', list).map((l: any) => l.id);
  await k.share(two, ['ann', 'bob']);
  await k.share(three, ['ann', 'cat']);
  await ok('POST', `/leads/${two}/call`, 'bob', { disposition: 'Busy' }); // Bob's call must not make it "called" for boss.
  await ok('POST', `/leads/${two}/tasks`, 'bob', { type: 'Call back', due_at: at(1) }); // Nor his follow-up "protected".
  const people = async () => (await ok('GET', `/dialer/lists/${list}/people`, 'boss')).people.filter((p: any) => p.name === 'ann').map((p: any) => [p.total, p.uncalled]);
  assert.deepEqual(await people(), [[3, 3]]);
  const [bob, bells] = [await see('bob', two), k.notes('cat').length];
  const r = await ok('POST', `/dialer/lists/${list}/resplit`, 'boss', { from_ids: [k.ids.ann], to_ids: [k.ids.cat] });
  assert.deepEqual([r.moved, r.left], [3, 0]);
  assert.deepEqual([k.raw(one).owner_id, k.part(two, 'ann').status, k.part(two, 'cat').status, k.part(three, 'ann').status], [k.ids.cat, 'removed', 'active', 'removed']);
  assert.deepEqual(await see('bob', two), bob);
  assert.deepEqual(k.notes('cat').slice(bells).map((n) => n.body), ['Split list: 2 more numbers for you'], 'the one they had already is not mentioned');
  // An admin chose those people, so for an admin a shared number stays.
  assert.deepEqual((await ok('GET', `/dialer/lists/${list}/people`, 'admin')).people.reduce((n: number, p: any) => n + p.uncalled, 0), 1);
  k.db.run('UPDATE users SET manager_id = NULL WHERE id = ?', k.ids.cat);
  usual();
});

// ---------------------------------------------------------------- Lists, consent, deleting

test('a list a colleague uploads leaves no line and no new time on the others\' pages', async () => {
  allow('cm', 'lead.import');
  const id = await k.shared(['bob', 'cm']);
  sl.updatePart(id, k.ids.bob, { last_activity_at: at(-5) });
  const bob = await see('bob', id);
  await ok('POST', '/dialer/lists', 'cm', { name: 'cm private buyers', agent_ids: [k.ids.cm], rows: [{ name: 'x', phone: k.raw(id).phone }] });
  assert.deepEqual(await see('bob', id), bob);
  assert.ok((await see('cm', id)).timeline.some((t: any) => /cm private buyers/.test(t.title) && t.actor === 'cm'));
  assert.ok((await see('admin', id)).timeline.some((t: any) => /cm private buyers/.test(t.title)));
  usual();
});

test('a WhatsApp yes typed by a colleague changes nothing for the others, until the customer speaks', async () => {
  const id = await k.shared(['cat', 'ann', 'bob']);
  await says(id, 'STOP');
  const pages = async (who: string) => [await see(who, id), await chat(who, id)];
  await pages('cat'); // Reading the chat takes the unread count away.
  const [bob, cat] = [await pages('bob'), await pages('cat')];
  assert.ok(bob[0].lead.wa_opted_out_at);
  await ok('POST', '/leads', 'ann', { name: 'Same Person', phone: k.raw(id).phone, wa_opt_in: true });
  assert.deepEqual([await pages('bob'), await pages('cat')], [bob, cat]);
  assert.deepEqual([(await see('ann', id)).lead.wa_opt_in, (await see('ann', id)).lead.wa_opted_out_at], [1, null], 'for ann it is as she typed it');
  assert.equal((await see('admin', id)).lead.wa_opt_in, 1);
  assert.equal(sl.partLead(id, k.ids.cat).wa_opt_in, 0, 'the main person does not send on a yes they cannot see');
  assert.match(k.notes('admin').at(-1)!.body, /ann says the customer agreed to WhatsApp/);
  // Bob hears the same from the customer: now he reads it too. A yes that stands already changes nobody's page.
  await ok('POST', '/leads', 'bob', { name: 'Same Person', phone: k.raw(id).phone, wa_opt_in: true });
  assert.equal((await see('bob', id)).lead.wa_opt_in, 1);
  assert.deepEqual(await pages('cat'), cat);
  await says(id, 'STOP');
  for (const who of ['cat', 'ann', 'bob']) assert.deepEqual([(await see(who, id)).lead.wa_opt_in, Boolean((await see(who, id)).lead.wa_opted_out_at)], [0, true], who);
  const { ingestLead } = await import('../server/services/leads.ts');
  ingestLead({ name: 'Same Person', phone: k.raw(id).phone, source: 'Website', wa_opt_in: true });
  for (const who of ['cat', 'ann', 'bob']) assert.deepEqual([(await see(who, id)).lead.wa_opt_in, (await see(who, id)).lead.wa_opted_out_at], [1, null], who);
});

test('a lead deleted on one\'s own side comes back when its number is typed in again', async () => {
  allow('bob', 'lead.delete');
  const answers: unknown[] = [];
  for (const id of [k.lead({ owner_id: k.ids.bob }), await k.shared(['ann', 'bob'])]) {
    const ann = id && sl.isShared(id) ? await see('ann', id) : null;
    await ok('DELETE', `/leads/${id}`, 'bob');
    const again = await call('POST', '/leads', 'bob', { name: 'Typed Again', phone: k.raw(id).phone });
    const listed = (await ok('GET', '/leads-deleted', 'bob')).leads.some((l: any) => l.id === id);
    answers.push([again.status, again.data.id === id, (await call('GET', `/leads/${id}`, 'bob')).status, listed, k.notes('bob').at(-1)!.title]);
    if (ann) assert.deepEqual(await see('ann', id), ann);
  }
  assert.deepEqual(answers, Array(2).fill([200, true, 200, false, 'Existing lead enquired again']));
  usual();
});

// ---------------------------------------------------------------- The audit log and targets

test('the audit log hides a colleague\'s message about a shared lead', async () => {
  const { planStaffMessage, sendStaffMessage } = await import('../server/services/staffMessages.ts');
  allow('bob', 'audit.view');
  const [one, two] = [k.lead({ owner_id: k.ids.ann }), await k.shared(['ann', 'bob'])];
  const actor = { user: await userOf('ann'), via: 'ai' as const, actionId: 1 };
  for (const leadId of [one, two]) sendStaffMessage(actor, planStaffMessage(actor, { to: 'manager', text: 'Please look at this', leadId }));
  const rows = async (who: string) => (await ok('GET', '/audit?q=staff.message', who)).entries.map((e: any) => e.detail).filter((d: string) => /lead \d/.test(d));
  assert.equal((await rows('admin')).length, 2);
  assert.deepEqual((await rows('bob')).map((d: string) => Number(/lead (\d+)/.exec(d)![1])), [one]);
  usual();
});

test('a partner manager\'s target and partner page agree about a shared lead', async () => {
  const partner = sql(`INSERT INTO partners(name, commission_percent, manager_id) VALUES('Final Partner', 2, ?)`, k.ids.src);
  const goals = async () => Object.fromEntries((await ok('GET', '/targets', 'src')).mine?.goals?.map((g: any) => [g.key, g.actual]) ?? []);
  const { goalActuals } = await import('../server/services/targets.ts');
  const mine = () => { const g = goalActuals({ id: k.ids.src, role: 'sourcing_manager', project_ids: [] }); return [g.partner_visits, g.partner_bookings]; };
  await goals();
  const page = async () => (await ok('GET', '/partners', 'src')).partners.find((p: any) => p.id === partner).bookings;
  const book = async (id: number) => {
    sql(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, status, created_by) VALUES(?, ?, ?, ?, '1', 'Completed', ?)`, id, k.p1, k.ids.ann, at(0), k.ids.ann);
    await ok('POST', `/units/${unit()}/book`, 'admin', { lead_id: id, amount_lakhs: 50, person_id: k.ids.ann });
  };
  const was = mine();
  await book(await k.shared(['ann', 'bob'], { partner_id: partner }));
  assert.deepEqual([mine(), await page()], [was, 0]);
  await book(k.lead({ owner_id: k.ids.ann, partner_id: partner }));
  assert.deepEqual([mine(), await page()], [was.map((n) => n! + 1), 1], 'a lead with one owner counts as before');
});
