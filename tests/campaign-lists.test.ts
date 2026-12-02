// Release 2, CP and database campaigns: every uploaded row kept with its result, rolling top-ups, one number to one person only,
// known contacts get an enquiry (never a new owner), rejected rows download, and safe hand-over when someone stops working a list.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('campaign-lists');
let h: Harness;
let lists: typeof import('../server/services/callLists.ts');
let seed = 9200000000;

const rows = (n: number) => Array.from({ length: n }, () => ({ phone: String(seed++), name: 'Campaign contact' }));
const owned = (listId: number, who: string) => (h.db.get('SELECT COUNT(*) n FROM leads WHERE call_list_id = ? AND owner_id = ?', listId, h.ids[who]) as any).n as number;
const waiting = (listId: number) => (h.db.get(`SELECT COUNT(*) n FROM call_list_rows WHERE list_id = ? AND status = 'waiting'`, listId) as any).n as number;
const ago = (minutes: number) => new Date(Date.now() - minutes * 60000).toISOString().slice(0, 19).replace('T', ' ');
/** Marks some of a person's list numbers as called, the way a logged call does. */
function callSome(listId: number, who: string, n: number) {
  const leads = h.db.all('SELECT id FROM leads WHERE call_list_id = ? AND owner_id = ? ORDER BY id LIMIT ?', listId, h.ids[who], n) as any[];
  for (const l of leads) {
    h.db.run(`INSERT INTO activities(lead_id, type, title, actor_id) VALUES(?, 'call', 'Called', ?)`, l.id, h.ids[who]);
    h.db.run(`UPDATE leads SET stage = 'Contacted' WHERE id = ?`, l.id);
  }
  return leads.map((l) => l.id as number);
}

before(async () => {
  h = await startHarness(dir);
  lists = await import('../server/services/callLists.ts');
  for (const who of ['a1', 'a2', 'a3']) await h.addUser(who, 'telecaller');
});
after(() => h.stop());

test('a rolling CP list gives each person a starting batch, keeps the rest waiting, and records every row with its result', async () => {
  h.db.run(`INSERT INTO leads(name, phone, source, owner_id, temperature) VALUES('Known buyer', '+919299999901', 'Referral', ?, 'Warm')`, h.ids.a3);
  const file = [...rows(30), { phone: '9299999901', name: 'Known buyer' }, { phone: '12345', name: 'Bad' }, { phone: '', name: 'Empty' }];
  file.push({ ...file[0] }); // a repeat
  const r = await h.call('POST', '/api/dialer/lists', 'admin', {
    name: 'CP December', kind: 'CP', agent_ids: [h.ids.a1, h.ids.a2], rows: file, rolling: { batch_size: 5, refill_below: 2, refill_size: 4 },
  });
  assert.equal(r.status, 201, JSON.stringify(r.data));
  assert.equal(r.data.added, 10, '5 each to start');
  assert.equal(r.data.waiting, 20);
  assert.equal(r.data.already_in_crm, 1);
  assert.equal(r.data.invalid, 2);
  assert.equal(r.data.repeated_in_file, 1);
  assert.equal(r.data.rejected, 4);
  assert.equal(owned(r.data.id, 'a1'), 5);
  assert.equal(owned(r.data.id, 'a2'), 5);
  assert.equal((h.db.get(`SELECT kind, rolling FROM call_lists WHERE id = ?`, r.data.id) as any).kind, 'CP');
  assert.equal((h.db.get('SELECT COUNT(*) n FROM call_list_rows WHERE list_id = ?', r.data.id) as any).n, file.length, 'every row kept');

  // The known buyer keeps their owner, and gets an enquiry note.
  const known = h.db.get(`SELECT id, owner_id, call_list_id FROM leads WHERE phone = '+919299999901'`) as any;
  assert.equal(known.owner_id, h.ids.a3);
  assert.equal(known.call_list_id, null);
  assert.ok(h.db.get(`SELECT 1 x FROM activities WHERE lead_id = ? AND type = 'enquiry' AND title LIKE '%CP December%'`, known.id));

  // Rejected rows download, with the reason.
  const csv = await fetch(`${h.base}/api/dialer/lists/${r.data.id}/rejected.csv`, { headers: { cookie: h.cookie('admin') } });
  assert.equal(csv.status, 200);
  const text = await csv.text();
  assert.match(text, /Invalid number/);
  assert.match(text, /Repeated in file/);
  assert.match(text, /Already in CRM/);
  assert.equal(text.trim().split('\r\n').length, 5, 'header and 4 rows');
  assert.equal((await fetch(`${h.base}/api/dialer/lists/${r.data.id}/rejected.csv`, { headers: { cookie: h.cookie('a1') } })).status, 403, 'callers cannot download it');
});

test('a person is topped up when their untouched numbers fall below the line, only then, and never with a number someone else holds', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Rolling DB', agent_ids: [h.ids.a1, h.ids.a2], rows: rows(40), rolling: { batch_size: 6, refill_below: 3, refill_size: 5 } });
  const id = r.data.id;
  lists.refillList(id);
  assert.equal(owned(id, 'a1'), 6, 'still 6 untouched: no top-up yet');

  callSome(id, 'a1', 4); // 2 untouched left, below 3
  await h.call('GET', '/api/dialer/next', 'a1'); // asking for the next lead tops up straight away
  assert.equal(owned(id, 'a1'), 11, '6 + 5');
  assert.equal(owned(id, 'a2'), 6, 'the other person is not topped up');
  assert.equal(waiting(id), 40 - 17);

  // Each row went to one person only, and each assigned row points at its own lead.
  const dupes = h.db.get(`SELECT COUNT(*) n FROM (SELECT phone FROM leads WHERE call_list_id = ? GROUP BY phone HAVING COUNT(*) > 1)`, id) as any;
  assert.equal(dupes.n, 0);
  const mismatched = h.db.get(`SELECT COUNT(*) n FROM call_list_rows r JOIN leads l ON l.id = r.lead_id WHERE r.list_id = ? AND r.status = 'assigned' AND l.owner_id != r.assigned_to`, id) as any;
  assert.equal(mismatched.n, 0);

  // Paused: no more top-ups.
  await h.call('PATCH', `/api/dialer/lists/${id}`, 'admin', { paused: true });
  callSome(id, 'a2', 6);
  lists.refillList(id);
  assert.equal(owned(id, 'a2'), 6);
});

test('all at once still works: every number shared now, by count and then equally', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Expo all', agent_ids: [h.ids.a1, h.ids.a2], counts: { [h.ids.a1]: 7 }, rows: rows(11) });
  assert.equal(r.data.added, 11);
  assert.equal(r.data.waiting, 0);
  assert.equal(owned(r.data.id, 'a1'), 9, '7 by count, then 2 of the 4 left');
  assert.equal(owned(r.data.id, 'a2'), 2);
});

test('a number that reaches the CRM after the upload becomes an enquiry when its turn comes, not a second lead', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Late dup', agent_ids: [h.ids.a1], rows: rows(3), rolling: { batch_size: 1, refill_below: 1, refill_size: 5 } });
  const next = h.db.get(`SELECT phone FROM call_list_rows WHERE list_id = ? AND status = 'waiting' ORDER BY id LIMIT 1`, r.data.id) as any;
  h.db.run(`INSERT INTO leads(name, phone, source, owner_id, temperature) VALUES('Came via website', ?, 'Website', ?, 'Cold')`, next.phone, h.ids.a2);
  callSome(r.data.id, 'a1', 1);
  lists.refillList(r.data.id);
  assert.equal((h.db.get('SELECT COUNT(*) n FROM leads WHERE phone = ?', next.phone) as any).n, 1);
  assert.equal((h.db.get('SELECT owner_id FROM leads WHERE phone = ?', next.phone) as any).owner_id, h.ids.a2, 'owner kept');
  assert.equal((h.db.get('SELECT status FROM call_list_rows WHERE list_id = ? AND phone = ?', r.data.id, next.phone) as any).status, 'existing');
});

test('taking someone off a list moves only their untouched, unprotected numbers; called and hot leads stay', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Hand over', agent_ids: [h.ids.a1, h.ids.a2], rows: rows(20), rolling: { batch_size: 8, refill_below: 1, refill_size: 1 } });
  const id = r.data.id;
  const called = callSome(id, 'a1', 3);
  const hot = h.db.get(`SELECT id FROM leads WHERE call_list_id = ? AND owner_id = ? AND stage = 'Not Contacted' ORDER BY id LIMIT 1`, id, h.ids.a1) as any;
  h.db.run(`UPDATE leads SET temperature = 'Hot' WHERE id = ?`, hot.id);

  const res = await h.call('PATCH', `/api/dialer/lists/${id}`, 'admin', { members: [{ user_id: h.ids.a1, active: false }] });
  assert.equal(res.status, 200, JSON.stringify(res.data));
  assert.equal(res.data.moved, 4, '8 given - 3 called - 1 hot');
  assert.equal(owned(id, 'a1'), 4, 'the 3 called and the hot one stay');
  for (const leadId of called) assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', leadId) as any).owner_id, h.ids.a1);
  assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', hot.id) as any).owner_id, h.ids.a1);
  assert.equal(owned(id, 'a2'), 12);
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'calllist.redistribute' AND entity_id = ?`, String(id)));

  const setup = (await h.call('GET', `/api/dialer/lists/${id}/setup`, 'admin')).data;
  const a2 = setup.members.find((m: any) => m.id === h.ids.a2);
  assert.equal(a2.untouched, 12);
  assert.equal(setup.rows.assigned, 16);
});

test('idle hand-over counts office time only, so nobody loses numbers overnight', async () => {
  const { setSetting } = await import('../server/db.ts');
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Idle', agent_ids: [h.ids.a1, h.ids.a2], rows: rows(10), rolling: { batch_size: 3, refill_below: 1, refill_size: 1 }, idle_hours: 2 });
  const id = r.data.id;
  h.db.run(`INSERT INTO audit_log(actor_id, action, created_at) VALUES(?, 'auth.open', ?)`, h.ids.a2, ago(1));
  h.db.run(`DELETE FROM audit_log WHERE actor_id = ? AND action != 'auth.open'`, h.ids.a1);
  h.db.run(`DELETE FROM activities WHERE actor_id = ?`, h.ids.a1);
  h.db.run(`DELETE FROM calls WHERE user_id = ?`, h.ids.a1);
  h.db.run(`UPDATE audit_log SET created_at = ? WHERE actor_id = ?`, ago(600), h.ids.a1);
  h.db.run('UPDATE call_list_rows SET assigned_at = ? WHERE assigned_to = ?', ago(600), h.ids.a1);

  const nowIst = new Date(Date.now() + 330 * 60000).getUTCHours();
  setSetting('sla_hours', { start: (nowIst + 2) % 24, end: (nowIst + 3) % 24 || 24 }); // office closed now
  assert.equal(lists.redistributeIdle(id), 0, 'outside office hours nothing moves');
  setSetting('sla_hours', { start: (nowIst + 23) % 24, end: 24 }); // opened under 2 hours ago
  if (nowIst !== 0) assert.equal(lists.redistributeIdle(id), 0, 'the office has not been open 2 hours yet');
  setSetting('sla_hours', { start: 0, end: 24 });
  if (nowIst >= 2) {
    assert.equal(lists.redistributeIdle(id), 3, 'idle for over 2 office hours: their untouched numbers move');
    assert.equal(owned(id, 'a2'), 6);
  }
});

test('calling-list numbers never raise "new lead is waiting" alerts', async () => {
  const { setSetting } = await import('../server/db.ts');
  const { checkResponseSla } = await import('../server/services/scheduler.ts');
  setSetting('sla_minutes', 15);
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'No alerts', agent_ids: [h.ids.a3], rows: rows(5) });
  h.db.run('UPDATE leads SET created_at = ? WHERE call_list_id = ?', ago(30), r.data.id);
  const before = (h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = 'New lead is waiting'`, h.ids.a3) as any).n;
  checkResponseSla();
  const after = (h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = 'New lead is waiting'`, h.ids.a3) as any).n;
  assert.equal(after, before);
});

test('turning rolling off shares the waiting numbers out at once, so none are stranded', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Stop rolling', agent_ids: [h.ids.a1, h.ids.a2], rows: rows(14), rolling: { batch_size: 2, refill_below: 1, refill_size: 2 } });
  assert.equal(waiting(r.data.id), 10);
  const res = await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { rolling: null });
  assert.equal(res.data.shared_out, 10);
  assert.equal(waiting(r.data.id), 0);
  assert.equal(owned(r.data.id, 'a1'), 7);
  assert.equal(owned(r.data.id, 'a2'), 7);
});

test('someone idle is not topped up by the background pass (it would only be moved off them again)', async () => {
  const { setSetting } = await import('../server/db.ts');
  const nowIst = new Date(Date.now() + 330 * 60000).getUTCHours();
  if (nowIst < 2) return; // the office day must have been open 2 hours for idle to count
  setSetting('sla_hours', { start: 0, end: 24 });
  await h.addUser('sleepy', 'telecaller');
  await h.addUser('busy', 'telecaller');
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'No ping-pong', agent_ids: [h.ids.sleepy, h.ids.busy], rows: rows(30), rolling: { batch_size: 2, refill_below: 1, refill_size: 3 }, idle_hours: 2 });
  h.db.run('UPDATE audit_log SET created_at = ? WHERE actor_id = ?', ago(600), h.ids.sleepy);
  h.db.run('UPDATE call_list_rows SET assigned_at = ? WHERE assigned_to = ?', ago(600), h.ids.sleepy);
  h.db.run('UPDATE activities SET created_at = ? WHERE actor_id = ?', ago(600), h.ids.sleepy);
  h.db.run(`INSERT INTO audit_log(actor_id, action) VALUES(?, 'auth.open')`, h.ids.busy);
  lists.callListTick(true);
  lists.callListTick(true);
  lists.callListTick(true);
  assert.equal(owned(r.data.id, 'sleepy'), 0, 'their 2 moved off, and nothing new given');
  assert.equal(owned(r.data.id, 'busy'), 4, 'busy keeps their 2 and takes the 2 moved over; no flood from the pool');

  // Back from a long break: asking for the next lead tops them up, and those numbers stay with them.
  await h.call('GET', '/api/dialer/next', 'sleepy');
  const given = owned(r.data.id, 'sleepy');
  assert.ok(given > 0, 'topped up on request');
  lists.callListTick(true);
  assert.equal(owned(r.data.id, 'sleepy'), given, 'not moved away a minute later');
});

test('a team manager cannot change the settings of a list shared with another team', async () => {
  await h.addUser('lead2', 'sourcing_manager');
  await h.addUser('own2', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.lead2, h.ids.own2);
  const shared = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Shared settings', agent_ids: [h.ids.own2, h.ids.a2], rows: rows(4) });
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${shared.data.id}`, 'lead2', { idle_hours: 1 })).status, 403);
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${shared.data.id}`, 'admin', { idle_hours: 1 })).status, 200);
  const mine = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Own team only', agent_ids: [h.ids.own2], rows: rows(2) });
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${mine.data.id}`, 'lead2', { paused: true })).status, 200, 'their own team\'s list is fine');
});

test('a team manager changes only their own team on a list, and the rejected file stays within the lists they can see', async () => {
  await h.addUser('boss', 'sourcing_manager');
  await h.addUser('mine', 'telecaller');
  await h.addUser('theirs', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.boss, h.ids.mine);
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Mixed teams', agent_ids: [h.ids.mine, h.ids.theirs], rows: [...rows(4), { phone: '1', name: 'bad' }] });
  const off = await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'boss', { members: [{ user_id: h.ids.theirs, active: false }] });
  assert.equal(off.status, 403, JSON.stringify(off.data));
  assert.equal(owned(r.data.id, 'theirs'), 2, 'nothing moved');
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { members: [{ user_id: h.ids.a1, active: false }] })).status, 400, 'cannot take off someone not on the list');

  const other = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Not theirs', agent_ids: [h.ids.a1], rows: [...rows(2), { phone: '2', name: 'bad' }] });
  const res = await fetch(`${h.base}/api/dialer/lists/${other.data.id}/rejected.csv`, { headers: { cookie: h.cookie('boss') } });
  assert.equal(res.status, 404, 'a list the manager cannot see');
});

test('a number called on the company phone (Call Sync) counts as called and never moves in a hand-over', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Phone calls', agent_ids: [h.ids.a1, h.ids.a2], rows: rows(4), rolling: { batch_size: 2, refill_below: 1, refill_size: 1 } });
  const mine = h.db.all('SELECT id FROM leads WHERE call_list_id = ? AND owner_id = ?', r.data.id, h.ids.a1) as any[];
  h.db.run(`INSERT INTO activities(lead_id, type, title, actor_id) VALUES(?, 'phone_call', 'Outgoing call, 2 min', ?)`, mine[0].id, h.ids.a1);
  await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { members: [{ user_id: h.ids.a1, active: false }] });
  assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', mine[0].id) as any).owner_id, h.ids.a1, 'the called one stays');
  assert.notEqual((h.db.get('SELECT owner_id FROM leads WHERE id = ?', mine[1].id) as any).owner_id, h.ids.a1, 'the untouched one moves');
});

test('switching Rolling off with nobody on the list is refused, so waiting numbers are never stranded', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Empty roll', agent_ids: [h.ids.a1], rows: rows(6), rolling: { batch_size: 1, refill_below: 1, refill_size: 1 } });
  await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { members: [{ user_id: h.ids.a1, active: false }] });
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { rolling: null })).status, 400);
  // Paused and not rolling: numbers wait; un-pausing shares them out.
  await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { members: [{ user_id: h.ids.a1, active: true }] });
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { rolling: null, paused: true })).data.shared_out, 0);
  assert.ok(waiting(r.data.id) > 0);
  const un = await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { paused: false });
  assert.ok(un.data.shared_out > 0);
  assert.equal(waiting(r.data.id), 0);
});

test('only people allowed to reassign can change a list, and only active lead workers can be added', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Perms', agent_ids: [h.ids.a1], rows: rows(2) });
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'a1', { paused: true })).status, 403);
  await h.addUser('payer', 'payment_followup');
  assert.equal((await h.call('PATCH', `/api/dialer/lists/${r.data.id}`, 'admin', { members: [{ user_id: h.ids.payer, active: true }] })).status, 400);
});
