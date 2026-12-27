// Shared leads, where work could get lost or a customer could be called again: hand-offs from closed parts, merged bookings, visits and
// follow-ups whose person leaves, buyers who come back, the switch, the wrong person's part, and deleting one's own side.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-safety');
let k: SharedKit;
let sl: typeof import('../server/services/sharedLeads.ts');
let flat = 0;
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const call = (method: string, path: string, who: string, body?: unknown) => k.call(method, `/api${path}`, who, body);
const ok = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await call(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
};
const refused = async (method: string, path: string, who: string, body: unknown, status: number, error: string) => {
  const r = await call(method, path, who, body);
  assert.deepEqual([r.status, r.data.error], [status, error], `${method} ${path} as ${who}`);
};
const unit = (project = k.p1) => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'Y', 1, ?, 90)`, project, String((flat += 1))).id as number;
const allow = (who: string, ...actions: string[]) => { for (const a of actions) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], a); };
const see = async (who: string, id: number) => ok('GET', `/leads/${id}`, who);
/** What an admin or anyone else was told about one lead, from now on. */
const listen = (who: string, id: number) => { const from = k.notes(who).length; return () => k.notes(who).slice(from).filter((n) => n.link.startsWith(`/leads/${id}`)).map((n) => n.title); };
const visitsOf = async (who: string, id: number) => (await ok('GET', '/visits', who)).visits.filter((v: any) => v.lead_id === id);
const book = async (who: string, id: number, project = k.p1) => {
  const ask = (await ok('POST', '/approvals', who, { type: 'booking', lead_id: id, unit_id: unit(project), amount_lakhs: 50 })).id;
  await ok('POST', `/approvals/${ask}/review`, 'admin', { approve: true });
};

before(async () => {
  k = await sharedKit(dir);
  sl = await import('../server/services/sharedLeads.ts');
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  k.db.run('DELETE FROM workflow_rules');
  for (const who of ['ann', 'bob', 'cat', 'cm']) allow(who, 'unit.hold', 'unit.book', 'visit.checkin');
});
after(async () => {
  await new Promise((done) => { setTimeout(done, 4000); }); // demo messages turn "delivered" by themselves for a few seconds
  k.stop();
});

// ---------------------------------------------------------------- Hand-offs

test('a part that is closed cannot be handed on: a customer who booked, or said no, gets no new caller', async () => {
  const id = await k.shared(['ann', 'bob']);
  await book('ann', id);
  assert.equal(k.part(id, 'bob').closed_reason, 'booked');
  await refused('POST', `/leads/${id}/handoff`, 'bob', { sales_id: k.ids.cm, notes: 'please take over' }, 403, 'This lead is closed. Ask an admin.');
  assert.equal(k.part(id, 'cm'), undefined);

  const two = await k.shared(['ann', 'bob']);
  await ok('PATCH', `/leads/${two}`, 'bob', { do_not_contact: true });
  await refused('POST', `/leads/${two}/handoff`, 'bob', { sales_id: k.ids.cm, notes: 'please take over' }, 422, 'This contact is marked do not contact.');
  // A manager who moves their person's closed part meets the same rule.
  await ok('PATCH', `/leads/${two}/people/${k.ids.ann}`, 'admin', { status: 'closed' });
  await refused('POST', '/leads/assign', 'boss', { lead_ids: [two], owner_id: k.ids.boss }, 403, 'This lead is closed. Ask an admin.');
  assert.equal(k.part(two, 'boss'), undefined);
});

test('handing over again is refused in the words of any other lead, so the limit on people holds', async () => {
  await k.switchOn({ max_people: 2, gap_minutes: 0, daily_limit: 0 });
  const id = await k.shared(['ann', 'bob']);
  const alone = k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann });
  for (const lead of [id, alone]) {
    await ok('POST', `/leads/${lead}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'please take over' });
    await refused('POST', `/leads/${lead}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' }, 403, 'This lead is not assigned to you.');
  }
  assert.equal(sl.membersOf(id, 'active').length, 2);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
});

test('after a hand-off the telecaller has the lead as pre-sales, until the customer books with a colleague or everyone is stopped', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1), notes: 'both of us' });
  await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  const mine = await see('ann', id);
  assert.deepEqual([mine.lead.owner_name, mine.lead.presales_name, mine.lead.do_not_contact, mine.tasks.length], ['cm', 'ann', 0, 1]);
  assert.deepEqual([k.part(id, 'ann').status, sl.membersOf(id, 'active').length], ['closed', 2]);
  await ok('POST', `/leads/${id}/note`, 'ann', { body: 'one more thing' });
  await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'WhatsApp', due_at: at(2) });
  // The lead is one lead for the two of them, as with one owner: he reads her follow-up on it, and the one she sets now is his.
  assert.deepEqual([(await see('cm', id)).tasks.length, (await see('ann', id)).tasks.length], [2, 2]);
  assert.deepEqual(k.db.all('SELECT type, owner_id FROM tasks WHERE lead_id = ? ORDER BY id', id).map((t: any) => [t.type, t.owner_id]), [['Call back', k.ids.ann], ['WhatsApp', k.ids.cm]]);
  // Her own mark works, stays hers, and can be taken off without making her a caller again.
  const admin = listen('admin', id);
  await ok('PATCH', `/leads/${id}`, 'ann', { do_not_contact: true });
  assert.deepEqual([admin().includes('Do not contact marked'), (await see('ann', id)).lead.do_not_contact, (await see('cm', id)).lead.do_not_contact], [true, 1, 0]);
  await ok('PATCH', `/leads/${id}`, 'ann', { do_not_contact: false });
  assert.deepEqual([(await see('ann', id)).lead.do_not_contact, k.part(id, 'ann').closed_reason], [0, 'handed_over']);
  // Nothing was copied, so each follow-up is due once: hers for her, as on any other lead, and the later one for who has the lead.
  k.db.run('UPDATE tasks SET due_at = ? WHERE lead_id = ?', at(0.0007), id);
  const [hers, his] = [listen('ann', id), listen('cm', id)];
  (await import('../server/services/scheduler.ts')).sendFollowUpReminders();
  assert.deepEqual([hers().length, his().length], [1, 1]);
  // The person she handed it to books: the same deal going on, which stops nothing for the pre-sales on any other lead.
  await book('cm', id, k.p2);
  assert.equal((await see('ann', id)).lead.do_not_contact, 0);
  await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
  // A colleague books: the lead closes for her, in words that name nobody.
  const other = await k.shared(['ann', 'bob']);
  await ok('POST', `/leads/${other}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  assert.equal((await see('ann', other)).lead.do_not_contact, 0);
  await book('bob', other, k.p2);
  assert.equal((await see('ann', other)).lead.do_not_contact, 1);
  await refused('POST', `/leads/${other}/tasks`, 'ann', { type: 'Call back', due_at: at(1) }, 422, 'This contact is marked do not contact.');
  await refused('PATCH', `/leads/${other}`, 'ann', { do_not_contact: false }, 403, 'This lead is closed. Ask an admin.');
});

test('a hand-off to someone whose own part is closed is told to the admins', async () => {
  const id = await k.shared(['ann', 'cm']);
  await ok('PATCH', `/leads/${id}`, 'cm', { do_not_contact: true });
  const admin = listen('admin', id);
  assert.deepEqual(await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' }), { ok: true });
  assert.deepEqual(admin(), ['Nobody is working this lead']);
  // With someone else at work, they become the main person instead of the one who is closed.
  const more = await k.shared(['ann', 'cm', 'bob']);
  await ok('PATCH', `/leads/${more}`, 'cm', { do_not_contact: true });
  const second = listen('admin', more);
  await ok('POST', `/leads/${more}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  assert.deepEqual([second(), k.raw(more).owner_id], [['Hand-over was not taken'], k.ids.bob]);
});

test('a visit handed over with the lead: both see it, each reads their own name, and the credit stays with who booked it', async () => {
  const id = await k.shared(['ann', 'bob']);
  const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(1) })).id;
  await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  assert.deepEqual([(await visitsOf('ann', id)).map((v: any) => v.host_name), (await visitsOf('cm', id)).map((v: any) => v.host_name), (await visitsOf('bob', id)).length], [['ann'], ['cm'], 0]);
  await ok('POST', `/visits/${visit}/confirm`, 'ann');
  assert.ok((await see('ann', id)).timeline.some((t: any) => t.title === 'Customer confirmed the site visit' && t.actor === 'ann'));
  await ok('POST', `/visits/${visit}/checkin`, 'cm', { otp: k.db.get('SELECT otp FROM site_visits WHERE id = ?', visit).otp });
  // What the receiver writes about it is on the lead she handed over, as its pre-sales reads on any other lead. Never for bob.
  await ok('POST', `/visits/${visit}/complete`, 'cm', { status: 'Completed', rating: 4, feedback: 'cm says yes', next_step: 'negotiation' });
  assert.ok(JSON.stringify(await see('cm', id)).includes('cm says yes'));
  const hers = [await see('ann', id), await visitsOf('ann', id)];
  assert.ok(JSON.stringify(hers[0]).includes('cm says yes'));
  assert.deepEqual(hers[1].map((v: any) => [v.status, v.rating, v.feedback, v.next_step]), [['Completed', 4, 'cm says yes', 'negotiation']]);
  assert.ok(!JSON.stringify([await see('bob', id), await visitsOf('bob', id)]).includes('cm says yes'));
  const { visitPersonSql } = await import('../server/services/targets.ts');
  assert.equal(k.db.get(`SELECT ${visitPersonSql()} AS who FROM site_visits v WHERE v.id = ?`, visit).who, k.ids.ann);
  // One stage for the lead that was handed over, as its pre-sales reads on any other lead.
  assert.deepEqual([k.part(id, 'cm').stage, k.part(id, 'ann').stage, (await see('ann', id)).lead.stage], ['Working Deal', 'Working Deal', 'Working Deal']);
});

// ---------------------------------------------------------------- Merge

test('merging a booked lead into a shared one keeps the credit and closes the others', async () => {
  const booked = k.lead({ owner_id: k.ids.cm, project_id: k.p2 });
  await ok('POST', `/units/${unit(k.p2)}/book`, 'admin', { lead_id: booked, amount_lakhs: 70 });
  const booking = k.db.get('SELECT id FROM bookings WHERE lead_id = ?', booked).id;
  const id = await k.shared(['ann', 'bob']);
  const [ann, cm] = [listen('ann', id), listen('cm', id)];
  await ok('POST', '/leads/merge', 'admin', { keep_id: id, merge_id: booked });
  assert.deepEqual([sl.workOwnerOf('booking', booking), k.raw(id).stage, k.raw(id).owner_id], [k.ids.cm, 'Booked', k.ids.cm]);
  assert.deepEqual(['ann', 'bob', 'cm'].map((w) => [k.part(id, w).status, k.part(id, w).closed_reason]), [['closed', 'booked'], ['closed', 'booked'], ['active', '']]);
  assert.deepEqual([ann(), cm()], [['Lead closed'], []]);
  assert.equal((await see('cm', id)).booking.id, booking);
  assert.equal((await see('bob', id)).lead.do_not_contact, 1);
  await refused('POST', `/dialer/start/${id}`, 'bob', undefined, 422, 'This contact is marked do not contact.');
  // The other way round too: the shared lead goes into the booked one.
  const second = k.lead({ owner_id: k.ids.cm, project_id: k.p2 });
  await ok('POST', `/units/${unit(k.p2)}/book`, 'admin', { lead_id: second, amount_lakhs: 70 });
  await ok('POST', '/leads/merge', 'admin', { keep_id: second, merge_id: await k.shared(['ann', 'bob']) });
  assert.deepEqual([k.raw(second).stage, sl.membersOf(second, 'active').map((m) => m.user_id)], ['Booked', [k.ids.cm]]);
});

// ---------------------------------------------------------------- Visits and follow-ups whose person leaves

test('sharing a lead leaves no visit or follow-up with someone who is not working it', async () => {
  const { sendVisitReminders } = await import('../server/services/scheduler.ts');
  // Ann booked the visit and handed the lead to cm. Then it is shared with cm and bob.
  const id = k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann });
  const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(0.5) })).id;
  await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  assert.equal((await visitsOf('cm', id)).length, 1);
  await ok('POST', '/leads/share', 'admin', { lead_ids: [id], to: 'selected', people: [{ user_id: k.ids.cm }, { user_id: k.ids.bob }] });
  assert.deepEqual([(await visitsOf('cm', id)).length, (await visitsOf('bob', id)).length, (await visitsOf('ann', id)).length], [1, 0, 0]);
  assert.deepEqual(k.db.all('SELECT owner_id FROM tasks WHERE lead_id = ? AND completed_at IS NULL', id).map((t: any) => t.owner_id), [k.ids.cm]);
  await sendVisitReminders();
  assert.equal(k.db.get('SELECT reminder_sent FROM site_visits WHERE id = ?', visit).reminder_sent, 1);
  await ok('POST', `/visits/${visit}/confirm`, 'cm');
  assert.equal(k.db.get(`SELECT ${sl.visitBookerSql('v')} AS who FROM site_visits v WHERE v.id = ?`, visit).who, k.ids.ann, 'ann booked it');

  // Shared without the owner: the main person gets their open work.
  const gone = k.lead({ owner_id: k.ids.ann });
  await ok('POST', '/visits', 'ann', { lead_id: gone, project_id: k.p1, scheduled_at: at(0.5) });
  await k.share(gone, ['bob', 'cat']);
  assert.deepEqual([(await visitsOf('bob', gone)).length, (await visitsOf('cat', gone)).length], [1, 0]);
  assert.equal((await see('bob', gone)).tasks.length, 1);
});

test('when a person with a visit ahead leaves, the admins hear it and can give the work to someone else', async () => {
  const id = await k.shared(['ann', 'bob']);
  const visit = (await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(1) })).id;
  const [admin, ann] = [listen('admin', id), listen('ann', id)];
  await ok('DELETE', `/leads/${id}/people/${k.ids.bob}`, 'admin');
  assert.deepEqual([admin(), ann(), (await visitsOf('ann', id)).length], [['Site visit needs a person'], [], 0]);
  await refused('PATCH', `/leads/${id}/people/${k.ids.cat}`, 'admin', { work_from: k.ids.bob }, 409, 'Choose someone who is working this lead now.');
  assert.equal((await call('PATCH', `/leads/${id}/people/${k.ids.ann}`, 'bob', { work_from: k.ids.bob })).status, 404);
  await ok('PATCH', `/leads/${id}/people/${k.ids.ann}`, 'admin', { work_from: k.ids.bob });
  assert.deepEqual([(await visitsOf('ann', id)).map((v: any) => v.id), (await see('ann', id)).tasks.length], [[visit], 1]);
  assert.ok(!/\bbob\b/.test(JSON.stringify([await visitsOf('ann', id), await see('ann', id)])), 'and nothing says whose it was');
  // Closing a part does the same.
  const two = await k.shared(['ann', 'bob']);
  await ok('POST', '/visits', 'bob', { lead_id: two, project_id: k.p2, scheduled_at: at(1) });
  const told = listen('admin', two);
  await ok('PATCH', `/leads/${two}/people/${k.ids.bob}`, 'admin', { status: 'closed' });
  assert.deepEqual(told(), ['Site visit needs a person']);
});

// ---------------------------------------------------------------- A customer who comes back

test('a customer who enquires again always reaches someone', async () => {
  const { ingestLead } = await import('../server/services/leads.ts');
  const id = await k.shared(['ann', 'bob']);
  const again = (actor: string | null) => ingestLead({ name: 'Same Person', phone: k.raw(id).phone, source: 'Walk-in' }, actor ? k.ids[actor] : null);
  for (const who of ['ann', 'bob']) await ok('POST', `/leads/${id}/stage`, who, { stage: 'Lost', lost_reason: 'Other' });
  let heard = ['ann', 'bob', 'admin'].map((w) => listen(w, id));
  again(null);
  assert.deepEqual(heard.map((h) => h()), Array(3).fill(['Existing lead enquired again']), 'all Lost: they hear it, as the owner of any Lost lead does, and so do the admins');
  for (const who of ['ann', 'bob']) await ok('PATCH', `/leads/${id}`, who, { do_not_contact: true });
  heard = ['ann', 'bob', 'admin'].map((w) => listen(w, id));
  again(null);
  assert.deepEqual(heard.map((h) => h()), [[], [], ['Existing lead enquired again']], 'all closed: the admins');
  // Typed in by a member of staff: the callers must not hear it, the admins must.
  const open = await k.shared(['ann', 'bob']);
  heard = ['ann', 'bob', 'admin'].map((w) => listen(w, open));
  ingestLead({ name: 'Same Person', phone: k.raw(open).phone, source: 'Walk-in' }, k.ids.src);
  assert.deepEqual(heard.map((h) => h()), [[], [], ['Existing lead enquired again']]);
  // By an admin it is the office speaking, and everyone hears it.
  heard = ['ann', 'bob'].map((w) => listen(w, open));
  ingestLead({ name: 'Same Person', phone: k.raw(open).phone, source: 'Walk-in' }, k.ids.admin);
  assert.deepEqual(heard.map((h) => h()), Array(2).fill(['Existing lead enquired again']));
});

test('the follow-up message waits for the main person\'s own stage and activity', async () => {
  const { sendFollowUpDrips } = await import('../server/services/scheduler.ts');
  k.db.run(`UPDATE wa_templates SET status = 'approved'`);
  k.db.run('UPDATE automations SET enabled = 1');
  k.db.run(`UPDATE projects SET rera_number = 'P51800000001'`);
  k.db.run('UPDATE leads SET drip_count = 2');
  const make = async () => { const id = await k.shared(['ann', 'bob']); k.db.run(`UPDATE leads SET wa_opt_in = 1, wa_opt_in_source = 'Website' WHERE id = ?`, id); return id; };
  const [lost, busy, quiet] = [await make(), await make(), await make()];
  await ok('POST', `/leads/${lost}/stage`, 'ann', { stage: 'Lost', lost_reason: 'Other' });
  for (const id of [busy, quiet]) await ok('POST', `/leads/${id}/stage`, 'ann', { stage: 'Contacted' });
  for (const id of [lost, busy, quiet]) await ok('POST', `/leads/${id}/stage`, 'bob', { stage: 'Contacted' });
  sl.updatePart(lost, k.ids.ann, { last_activity_at: at(-9) });
  sl.updatePart(quiet, k.ids.ann, { last_activity_at: at(-9) });
  k.db.run('UPDATE leads SET last_activity_at = ? WHERE id IN (?, ?)', at(-9), lost, busy);
  await sendFollowUpDrips();
  assert.deepEqual([lost, busy, quiet].map((id) => k.raw(id).drip_count), [0, 0, 1], 'not for a Lost part or one worked lately; bob\'s work does not stop it');
  k.db.run('UPDATE automations SET enabled = 0');
});

// ---------------------------------------------------------------- Whose part, holds, reports

test('someone who sees several people at work must say whose part they mean', async () => {
  const id = k.lead();
  await ok('POST', '/leads/share', 'admin', { lead_ids: [id], to: 'selected', people: [{ user_id: k.ids.bob, project_id: k.p2 }, { user_id: k.ids.cm, project_id: k.p2 }] });
  const visit = { lead_id: id, project_id: k.p2, scheduled_at: at(1) };
  await refused('POST', '/visits', 'site', visit, 400, 'Choose whose part to change.');
  await refused('PATCH', `/leads/${id}`, 'site', { do_not_contact: true }, 400, 'Choose whose part to change.');
  assert.deepEqual(['bob', 'cm'].map((w) => k.part(id, w).status), ['active', 'active']);
  await ok('GET', `/leads/${id}/score`, 'site');
  await ok('POST', '/visits', 'site', { ...visit, person_id: k.ids.cm });
  assert.deepEqual(['bob', 'cm'].map((w) => k.part(id, w).stage), ['Not Contacted', 'Site Visit Scheduled']);
  // Only one person of theirs: nothing to choose, as before.
  const one = await k.shared(['ann', 'bob']);
  await ok('POST', '/visits', 'site', { lead_id: one, project_id: k.p2, scheduled_at: at(1) });
  assert.deepEqual([k.part(one, 'ann').stage, k.part(one, 'bob').stage], ['Not Contacted', 'Site Visit Scheduled']);
});

test('a flat the office holds for a caller can be booked by that caller, and by nobody else', async () => {
  const id = await k.shared(['ann', 'cm'], { name: 'Held Customer' });
  const mine = unit();
  await ok('POST', `/units/${mine}/hold`, 'admin', { lead_id: id, person_id: k.ids.cm });
  const name = async (who: string, u: number) => (await ok('GET', `/projects/${k.p1}/units`, who)).units.find((x: any) => x.id === u).lead_name;
  assert.deepEqual([await name('cm', mine), await name('ann', mine)], ['Held Customer', null]);
  await refused('POST', `/units/${mine}/book`, 'ann', { lead_id: id, amount_lakhs: 9 }, 409, 'This unit is on hold for another lead.');
  assert.equal((await call('POST', `/units/${mine}/book`, 'cm', { lead_id: id, amount_lakhs: 9 })).status, 202);
  // Held again for nobody in particular: the old name on it is gone, and whoever sells first may ask.
  await ok('POST', `/approvals/${k.db.get('SELECT MAX(id) AS id FROM approvals').id}/review`, 'admin', { approve: false });
  await ok('POST', `/units/${mine}/release`, 'admin');
  await ok('POST', `/units/${mine}/hold`, 'admin', { lead_id: id });
  assert.equal((await call('POST', `/units/${mine}/book`, 'ann', { lead_id: id, amount_lakhs: 9 })).status, 202);
});

test('the team table never shows a caller that a colleague booked their customer', async () => {
  allow('cm', 'reports.view');
  const id = await k.shared(['ann', 'cm']);
  const row = async (viewer: string, who: string) => { const { id: _id, ...r } = (await ok('GET', '/reports?days=30', viewer)).team.find((u: any) => u.id === k.ids[who]); return r; };
  const [was, own, full] = [await row('cm', 'ann'), await row('cm', 'cm'), await row('admin', 'ann')];
  await ok('POST', `/leads/${id}/call`, 'ann', { disposition: 'Connected' });
  await book('ann', id);
  assert.deepEqual(await row('cm', 'ann'), was);
  const now = await row('admin', 'ann');
  assert.deepEqual([now.calls - full.calls, now.booked - full.booked], [1, 1], 'an admin sees all of it');
  // Their own numbers, and everyone's work on leads with one owner, are as they were.
  const alone = k.lead({ owner_id: k.ids.ann });
  await ok('POST', `/leads/${alone}/call`, 'ann', { disposition: 'Connected' });
  assert.deepEqual([(await row('cm', 'ann')).calls - was.calls, (await row('cm', 'cm')).leads], [1, own.leads]);
});

// ---------------------------------------------------------------- The switch, adding again, alerts

test('with the switch off, Assign adds nobody to a shared lead', async () => {
  const id = await k.shared(['ann', 'bob'], { name: 'Switched Off' });
  await k.switchOff();
  await refused('POST', '/leads/assign', 'admin', { lead_ids: [id], owner_id: k.ids.cat }, 409, 'Switched Off is shared and sharing is switched off, so nobody can be added. Open the lead to choose its main person.');
  assert.equal(k.part(id, 'cat'), undefined);
  await ok('POST', '/leads/assign', 'admin', { lead_ids: [id], owner_id: k.ids.bob });
  assert.equal(k.raw(id).owner_id, k.ids.bob, 'someone on it can still become the main person');
  await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm, notes: 'please take over' });
  assert.equal(sl.membersOf(id, 'active').length, 2, 'a hand-off replaces one person');
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
});

test('a person added again starts now, with their first-call alerts ahead of them', async () => {
  const id = await k.shared(['ann', 'bob']);
  sl.updatePart(id, k.ids.bob, { added_at: at(-5), sla_warned: 1, sla_alerted: 1, sla_escalated: 1, inactive_alerted: 1, last_activity_at: at(-5) });
  await ok('DELETE', `/leads/${id}/people/${k.ids.bob}`, 'admin');
  await ok('POST', `/leads/${id}/people`, 'admin', { people: [{ user_id: k.ids.bob }] });
  const p = k.part(id, 'bob');
  assert.ok(p.added_at > at(-0.01) && p.last_activity_at > at(-0.01), p.added_at);
  assert.deepEqual([p.sla_warned, p.sla_alerted, p.sla_escalated, p.inactive_alerted], [0, 0, 0, 0]);
  const { checkResponseSla } = await import('../server/services/scheduler.ts');
  const heard = listen('bob', id);
  checkResponseSla();
  assert.deepEqual(heard(), []);
});

test('a bulk move counts only the leads the person really got, and says it once', async () => {
  const { assignLeads } = await import('../server/services/leadWrites.ts');
  const { userById } = await import('../server/auth.ts');
  const boss = userById(k.ids.boss)!;
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.boss, k.ids.cat);
  allow('boss', 'lead.reassign');
  // cat is on both; boss sees the parts of both his people on the first two.
  const [on, off] = [await k.shared(['ann', 'cat']), await k.shared(['ann', 'bob'])];
  const from = k.notes('cat').length;
  assignLeads({ user: boss }, { leadIds: [on, off], ownerId: k.ids.cat, overrideReason: 'ann is leaving' }, { quiet: true });
  assert.deepEqual(k.notes('cat').slice(from).map((n) => n.title), ['1 lead assigned to you']);
  k.db.run('UPDATE users SET manager_id = NULL WHERE id = ?', k.ids.cat);
});

// ---------------------------------------------------------------- Deleting one's own side

test('deleting a shared lead takes it from that person only; restoring answers alike for every lead', async () => {
  allow('bob', 'lead.delete');
  allow('cat', 'lead.delete');
  const id = await k.shared(['ann', 'bob'], { name: 'Deleted Side' });
  await ok('POST', `/leads/${id}/note`, 'bob', { body: 'words of bob' });
  const before = await see('ann', id);
  const admin = listen('admin', id);
  assert.deepEqual(await ok('DELETE', `/leads/${id}`, 'bob'), { ok: true });
  assert.equal((await call('GET', `/leads/${id}`, 'bob')).status, 404);
  assert.deepEqual([await see('ann', id), k.raw(id).deleted_at, admin()], [before, null, ['Lead deleted by a caller']]);
  assert.ok((await ok('GET', '/leads-deleted', 'bob')).leads.some((l: any) => l.id === id));
  assert.ok(!(await ok('GET', '/leads-deleted', 'cat')).leads.some((l: any) => l.id === id));
  // Cat is not on the lead: the answer is the one of any other lead, and nothing happens.
  const alone = k.lead({ owner_id: k.ids.ann });
  assert.deepEqual([await call('POST', `/leads/${id}/restore`, 'cat')].map((r) => [r.status, r.data]), [await call('POST', `/leads/${alone}/restore`, 'cat')].map((r) => [r.status, r.data]));
  assert.deepEqual([k.part(id, 'cat'), k.part(id, 'bob').status], [undefined, 'removed']);
  await ok('POST', `/leads/${id}/restore`, 'bob');
  assert.ok((await see('bob', id)).timeline.some((t: any) => t.body === 'words of bob'));
  // Put back after the customer booked with someone else: it comes back closed.
  await ok('DELETE', `/leads/${id}`, 'bob');
  await book('ann', id);
  await ok('POST', `/leads/${id}/restore`, 'bob');
  assert.deepEqual([k.part(id, 'bob').status, k.part(id, 'bob').closed_reason], ['closed', 'booked']);
});

test('a lead a colleague typed in begins for a new person like any other, without the colleague or their words', async () => {
  const id = (await ok('POST', '/leads', 'ann', { name: 'Typed By Ann', phone: '9812777001', source: 'Walk-in', notes: 'ann says he is rich' })).id;
  await k.share(id, ['ann', 'bob']);
  const bob = await see('bob', id);
  assert.deepEqual(bob.timeline.map((t: any) => [t.type, t.title, t.body, t.actor]).reverse(), [['created', 'Lead created from Walk-in', '', null], ['assign', 'Assigned to bob', 'Reassigned', 'Administrator']]);
  assert.ok(!/\bann\b/i.test(JSON.stringify({ ...bob, lead: { ...bob.lead, name: '' } })));
  const made = async (who: string) => (await see(who, id)).timeline.filter((t: any) => t.type === 'created').map((t: any) => t.actor);
  assert.deepEqual([await made('ann'), await made('admin')], [['ann'], ['ann']], 'the copy is only for bob');
  assert.equal((await ok('GET', `/leads/${id}/work`, 'admin')).rows.filter((r: any) => r.type === 'created').length, 1);
});
