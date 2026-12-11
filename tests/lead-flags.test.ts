// Lead warning tags: repeat enquiry, possible duplicate, several callers / people working the lead, the before-calling
// warning and its "Call anyway" note, and who is working a lead right now. All worked out from existing tables.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('lead-flags');
let h: Harness;
let seed = 9811000000;
let device = 0;

before(async () => {
  h = await startHarness(dir);
  await h.addUser('Priya', 'telecaller');
  await h.addUser('Rahul', 'telecaller');
  await h.addUser('Sana', 'telecaller');
});
after(() => h.stop());

function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `Flag lead ${seed}`, phone: `+91${seed++}`, source: 'Website', owner_id: h.ids.Priya, ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const ago = (minutes: number) => new Date(Date.now() - minutes * 60000).toISOString().slice(0, 19).replace('T', ' ');
const appCall = (lead: number, user: number, minutes: number) =>
  h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, created_at) VALUES(?, ?, ?, 'completed', ?)`, lead, user, `test-${seed++}`, ago(minutes));
function phoneCall(lead: number, user: number, minutes: number) {
  const d = h.db.run(`INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at) VALUES(?, ?, ?, '2099-01-01 00:00:00')`, user, `flag-key-${++device}`, `flag-hash-${device}`).id;
  const at = Date.now() - minutes * 60000;
  h.db.run(
    `INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, started_at, started_s, lead_id, match_status) VALUES(?, ?, ?, 'outgoing', 1, '+919800000000', ?, ?, ?, 'matched')`,
    d, `flag-${device}`, user, ago(minutes), Math.floor(at / 1000), lead,
  );
}
const activity = (lead: number, type: string, title: string, body: string, actor: number | null, minutes = 1) =>
  h.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id, created_at) VALUES(?, ?, ?, ?, ?, ?)`, lead, type, title, body, actor, ago(minutes));
const flagsOf = async (who: string, lead: number) => (await h.call('GET', `/api/leads/${lead}`, who)).data.flags;

test('repeat enquiry counts every enquiry', async () => {
  const lead = addLead();
  activity(lead, 'enquiry', 'Enquired again via Website', '', null);
  activity(lead, 'enquiry', 'Enquired again via Meta', '', null);
  activity(lead, 'enquiry', 'Something else', '', null);
  assert.equal((await flagsOf('admin', lead)).enquiries, 3);
  assert.equal((await flagsOf('admin', addLead())).enquiries, 1);
});

test('possible duplicate: same email or same full name, never one-word names, merged, deleted or out-of-scope leads', async () => {
  const a = addLead({ name: 'Rahul  K. Sharma', email: '' });
  const b = addLead({ name: 'rahul k sharma', email: '' });
  const one1 = addLead({ name: 'Amit' });
  const one2 = addLead({ name: 'amit' });
  const e1 = addLead({ name: 'Nita Rao', email: 'Nita@Example.com ' });
  const e2 = addLead({ name: 'N Rao Office', email: 'nita@example.com' });
  const gone = addLead({ name: 'Rahul K Sharma' });
  h.db.run('UPDATE leads SET deleted_at = ? WHERE id = ?', ago(1), gone);
  const merged = addLead({ name: 'Rahul K Sharma' });
  h.db.run('UPDATE leads SET merged_into = ?, deleted_at = ? WHERE id = ?', a, ago(1), merged);
  // Rahul's own lead with Priya's customer email: admin sees the pair, Priya cannot see Rahul's lead so it is not counted for her.
  const hidden = addLead({ name: 'Other Person', email: 'secret@example.com', owner_id: h.ids.Rahul });
  const visible = addLead({ name: 'Someone Else', email: 'secret@example.com' });

  assert.deepEqual((await flagsOf('admin', a)).duplicate_ids, [b]);
  assert.deepEqual((await flagsOf('admin', one1)).duplicate_ids, [], 'one-word names do not match');
  assert.deepEqual((await flagsOf('admin', one2)).duplicate_ids, []);
  assert.deepEqual((await flagsOf('admin', e1)).duplicate_ids, [e2]);
  assert.deepEqual((await flagsOf('admin', visible)).duplicate_ids, [hidden]);
  assert.deepEqual((await flagsOf('Priya', visible)).duplicate_ids, [], 'a lead outside her scope is never revealed');
  const detail = (await h.call('GET', `/api/leads/${a}`, 'admin')).data;
  assert.equal(detail.duplicates.length, 1);
  assert.equal(detail.duplicates[0].id, b);
});

test('team: callers from calls, phone calls and call logs, 7-day window, distinct, owner marked; commenters fold in', async () => {
  const lead = addLead();
  appCall(lead, h.ids.Priya, 60);
  appCall(lead, h.ids.Priya, 30);
  phoneCall(lead, h.ids.Rahul, 120);
  activity(lead, 'call', 'Call: Connected', 'Asked for brochure', h.ids.admin, 10);
  appCall(lead, h.ids.Sana, 10 * 1440); // too old
  activity(lead, 'note', 'Note added', 'old', h.ids.Sana, 9 * 1440); // too old
  let f = await flagsOf('admin', lead);
  assert.deepEqual(f.callers.map((p: any) => p.name).sort(), ['Administrator', 'Priya', 'Rahul']);
  const priya = f.callers.find((p: any) => p.name === 'Priya');
  assert.equal(priya.is_owner, true);
  assert.equal(priya.role, 'owner');
  assert.equal(f.callers.find((p: any) => p.name === 'Rahul').is_owner, false);
  assert.ok(f.callers.every((p: any) => p.called_at));

  // A note from someone who did not call makes it "people working this lead".
  activity(lead, 'note', 'Note added', 'Customer wants 3 BHK', h.ids.Sana, 5);
  activity(lead, 'manager_note', 'Manager note', 'hidden', h.ids.admin, 5);
  f = await flagsOf('admin', lead);
  const sana = f.callers.find((p: any) => p.name === 'Sana');
  assert.ok(sana && sana.commented_at && !sana.called_at);
  assert.equal(f.callers.length, 4);

  const solo = addLead();
  appCall(solo, h.ids.Priya, 5);
  assert.equal((await flagsOf('admin', solo)).callers.length, 1);
});

test('GET /leads carries flags and the flag filter narrows the list and its total', async () => {
  const repeat = addLead({ name: 'Filter Repeat Person' });
  activity(repeat, 'enquiry', 'Enquired again via Website', '', null);
  const team = addLead({ name: 'Filter Team Person' });
  appCall(team, h.ids.Priya, 5);
  appCall(team, h.ids.Rahul, 6);

  const list = (await h.call('GET', '/api/leads?kind=all&q=Filter', 'admin')).data;
  assert.ok(list.leads.every((l: any) => l.flags && Array.isArray(l.live)));
  assert.equal(list.leads.find((l: any) => l.id === repeat).flags.enquiries, 2);

  const r = (await h.call('GET', '/api/leads?kind=all&flag=repeat', 'admin')).data;
  assert.ok(r.leads.some((l: any) => l.id === repeat));
  assert.ok(r.leads.every((l: any) => l.flags.enquiries > 1));
  assert.equal(r.total, r.leads.length);

  const c = (await h.call('GET', '/api/leads?kind=all&flag=callers', 'admin')).data;
  assert.ok(c.leads.some((l: any) => l.id === team));
  assert.ok(c.leads.every((l: any) => l.flags.callers.length >= 2));
  assert.equal(c.total, c.leads.length);
  assert.ok(c.several_callers >= 1, 'managers get the this-week count');

  const d = (await h.call('GET', '/api/leads?kind=all&flag=duplicate', 'admin')).data;
  assert.ok(d.total >= 2);
  assert.ok(d.leads.every((l: any) => l.flags.duplicate_ids.length > 0));
  assert.equal((await h.call('GET', '/api/leads?kind=all&flag=repeat', 'Priya')).data.several_callers, null, 'telecallers do not get the manager count');
});

test('recent callers: scope-checked, warns about others, not about your own calls; Call anyway is logged', async () => {
  const lead = addLead();
  assert.equal((await h.call('GET', `/api/leads/${lead}/recent-callers`, 'Rahul')).status, 404, 'a lead Rahul cannot see');
  assert.equal((await h.call('POST', `/api/leads/${lead}/call-anyway`, 'Rahul', {})).status, 404);

  // The owner, nobody else called: no warning.
  appCall(lead, h.ids.Priya, 12);
  assert.equal((await h.call('GET', `/api/leads/${lead}/recent-callers`, 'Priya')).data.warning, null);

  // Someone else (admin) sees that Priya (owner) called 12 minutes ago.
  const w = (await h.call('GET', `/api/leads/${lead}/recent-callers`, 'admin')).data;
  assert.match(w.warning, /Priya \(owner\) called this lead 12 min ago\./);

  // Not the owner and nobody called recently: told whose lead it is, except in the dialer.
  const quiet = addLead();
  assert.match((await h.call('GET', `/api/leads/${quiet}/recent-callers`, 'admin')).data.warning, /belongs to Priya/);
  assert.equal((await h.call('GET', `/api/leads/${quiet}/recent-callers?dialer=1`, 'admin')).data.warning, null);

  // Older than 30 minutes does not warn the owner.
  const old = addLead();
  appCall(old, h.ids.Rahul, 45);
  assert.equal((await h.call('GET', `/api/leads/${old}/recent-callers`, 'Priya')).data.warning, null);

  assert.equal((await h.call('POST', `/api/leads/${lead}/call-anyway`, 'admin', {})).status, 201);
  const note = h.db.get(`SELECT * FROM activities WHERE lead_id = ? AND title = 'Called despite warning'`, lead) as any;
  assert.equal(note.type, 'note');
  assert.equal(note.actor_id, h.ids.admin);
  assert.match(note.body, /Priya \(owner\) called this lead/);
});

test('live presence: who has a lead open or is on a call, scope-checked, never shown to yourself', async () => {
  const lead = addLead();
  assert.equal((await h.call('POST', `/api/leads/${lead}/presence`, 'Rahul', { mode: 'viewing' })).status, 404);
  assert.equal((await h.call('POST', `/api/leads/${lead}/presence`, 'admin', { mode: 'calling' })).status, 200);
  const seen = (await h.call('GET', `/api/leads/${lead}`, 'Priya')).data.live;
  assert.deepEqual(seen, [{ name: 'Administrator', mode: 'calling' }]);
  assert.deepEqual((await h.call('GET', `/api/leads/${lead}`, 'admin')).data.live, []);
  assert.match((await h.call('GET', `/api/leads/${lead}/recent-callers`, 'Priya')).data.warning, /Administrator is on a call with this lead right now/);
  const list = (await h.call('GET', `/api/leads-live?ids=${lead}`, 'Priya')).data.live;
  assert.deepEqual(list[lead], [{ name: 'Administrator', mode: 'calling' }]);
  assert.deepEqual((await h.call('GET', `/api/leads-live?ids=${lead}`, 'Rahul')).data.live, {}, 'not for a lead Rahul cannot see');

  await h.call('POST', `/api/leads/${lead}/presence`, 'admin', { mode: 'leave' });
  assert.deepEqual((await h.call('GET', `/api/leads/${lead}`, 'Priya')).data.live, []);
});

test('find duplicates shows enquiries and callers per lead', async () => {
  const a = addLead({ name: 'Dup Check Person' });
  addLead({ name: 'dup check person' });
  activity(a, 'enquiry', 'Enquired again via Website', '', null);
  const groups = (await h.call('GET', '/api/leads-duplicates', 'admin')).data.groups;
  const row = groups.flatMap((g: any) => g.leads).find((l: any) => l.id === a);
  assert.equal(row.enquiries, 2);
  assert.equal(typeof row.callers, 'number');
});

test('only typed notes and call comments count as comments; automatic notes and bare call logs do not', async () => {
  const lead = addLead();
  // A bare call log (no words) is a call, never a comment.
  activity(lead, 'call', 'Call: No Answer', '', h.ids.Rahul, 5);
  // Automatic entries with an actor are not comments either.
  activity(lead, 'note', 'Labels updated', 'Hot', h.ids.Sana, 5);
  activity(lead, 'note', 'Called despite warning', 'Priya (owner) called this lead 3 min ago.', h.ids.Sana, 5);
  activity(lead, 'created', 'Lead created', 'Walk-in notes', h.ids.admin, 5);
  activity(lead, 'visit', 'Site visit scheduled', '2026-12-20 11:00', h.ids.admin, 5);
  let f = await flagsOf('admin', lead);
  assert.deepEqual(f.callers.map((p: any) => p.name), ['Rahul']);
  assert.equal(f.callers[0].commented_at, null, 'a bare call log is not a comment');

  activity(lead, 'note', 'Note added', 'Wants a 2 BHK', h.ids.Sana, 1);
  f = await flagsOf('admin', lead);
  assert.ok(f.callers.find((p: any) => p.name === 'Sana').commented_at);
});

test('Call anyway does not make the lead look worked or replace its last comment', async () => {
  const lead = addLead({ name: 'Anyway Person' });
  activity(lead, 'note', 'Note added', 'Customer comment', h.ids.Priya, 60);
  h.db.run('UPDATE leads SET last_activity_at = ? WHERE id = ?', '2020-01-01 00:00:00', lead);
  assert.equal((await h.call('POST', `/api/leads/${lead}/call-anyway`, 'admin', {})).status, 201);
  assert.equal((h.db.get('SELECT last_activity_at FROM leads WHERE id = ?', lead) as any).last_activity_at, '2020-01-01 00:00:00');
  const row = (await h.call('GET', '/api/leads?kind=all&q=Anyway Person', 'admin')).data.leads.find((l: any) => l.id === lead);
  assert.equal(row.last_comment, 'Customer comment');
  assert.equal((await flagsOf('admin', lead)).callers.some((p: any) => p.name === 'Administrator'), false);
});

test('a view-only role cannot say it is on a call with a lead', async () => {
  const project = h.db.run(`INSERT INTO projects(name) VALUES('Flags Tower')`).id as number;
  const unit = h.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'A', 1, 'F1', 80)`, project).id as number;
  await h.addUser('Payee', 'payment_followup', [project]);
  const lead = addLead();
  h.db.run(`INSERT INTO bookings(lead_id, unit_id, amount_lakhs) VALUES(?, ?, 80)`, lead, unit);
  assert.equal((await h.call('POST', `/api/leads/${lead}/presence`, 'Payee', { mode: 'viewing' })).status, 200);
  assert.equal((await h.call('POST', `/api/leads/${lead}/presence`, 'Payee', { mode: 'calling' })).status, 403);
  const w = (await h.call('GET', `/api/leads/${lead}/recent-callers`, 'Priya')).data;
  assert.deepEqual(w.live, []);
  assert.deepEqual((await h.call('GET', `/api/leads/${lead}`, 'Priya')).data.live, [{ name: 'Payee', mode: 'viewing' }]);
  await h.call('POST', `/api/leads/${lead}/presence`, 'Payee', { mode: 'leave' });
});

test('find duplicates groups the same names the tag does, and puts the asked-for lead first', async () => {
  const a = addLead({ name: 'A.K. Zeta Sharma' });
  const b = addLead({ name: 'AK Zeta Sharma' });
  const gone = addLead({ name: 'AK Zeta Sharma' });
  h.db.run('UPDATE leads SET deleted_at = ? WHERE id = ?', ago(1), gone);
  assert.deepEqual((await flagsOf('admin', a)).duplicate_ids, [b]);
  const groups = (await h.call('GET', `/api/leads-duplicates?lead=${a}`, 'admin')).data.groups;
  assert.deepEqual(groups[0].leads.map((l: any) => l.id).sort(), [a, b].sort());
  assert.ok(!groups.flatMap((g: any) => g.leads).some((l: any) => l.id === gone), 'deleted leads are left out');
});
