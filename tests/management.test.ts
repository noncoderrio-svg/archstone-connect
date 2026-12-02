// Release 4, management view: unique contacts (a repeat call, or one call seen by both the CRM and Call Sync, counts once),
// first-call SLA in office hours, source / campaign / calling-list / employee tables, the period before, and who sees what.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('management');
let h: Harness;
let m: typeof import('../server/services/management.ts');
let seed = 9400000000;

const at = (minutesAgo: number) => new Date(Date.now() - minutesAgo * 60000).toISOString().slice(0, 19).replace('T', ' ');
const istToday = () => new Date(Date.now() + 330 * 60000).toISOString().slice(0, 10);
function addLead(fields: Record<string, string | number | null>) {
  const row: Record<string, string | number | null> = { name: `Mgmt ${seed}`, phone: `+91${seed++}`, source: 'Website', temperature: 'Cold', ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
let device = 0;
function phoneCall(userId: number, leadId: number, when: string, extra: Record<string, string | number | null> = {}) {
  if (!device) device = h.db.run(`INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at) VALUES(?, 'dev-mgmt', 'hash-mgmt', '2099-01-01 00:00:00')`, userId).id as number;
  const row: Record<string, string | number | null> = {
    user_id: userId, device_id: device, phone_uid: 'uid-mgmt', type: 'outgoing', answered: 1, number: '+910000000000', number_raw: `${Math.random()}`,
    started_at: when, started_s: Math.floor(Date.parse(`${when.replace(' ', 'T')}Z`) / 1000), duration_seconds: 120, lead_id: leadId, ...extra,
  };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO phone_calls(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}

before(async () => {
  h = await startHarness(dir);
  m = await import('../server/services/management.ts');
  await h.addUser('ana', 'telecaller');
  await h.addUser('ben', 'telecaller');
  await h.addUser('boss', 'sourcing_manager');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.boss, h.ids.ana);
  const { setSetting } = await import('../server/db.ts');
  setSetting('sla_minutes', 15);
  setSetting('sla_hours', { start: 0, end: 24 });
});
after(() => h.stop());

test('the SLA clock starts at opening time for enquiries that come in at night', () => {
  const hours = { start: 9, end: 21 };
  // 23:30 India time on 1 Dec = 18:00 UTC; the clock starts 09:00 India on 2 Dec = 03:30 UTC, +15 minutes.
  assert.equal(new Date(m.slaDeadline('2026-12-01 18:00:00', 15, hours)).toISOString(), '2026-12-02T03:45:00.000Z');
  // 07:00 India on 2 Dec = 01:30 UTC: the clock starts at 09:00 the same day.
  assert.equal(new Date(m.slaDeadline('2026-12-02 01:30:00', 15, hours)).toISOString(), '2026-12-02T03:45:00.000Z');
  // 12:00 India: 15 minutes later.
  assert.equal(new Date(m.slaDeadline('2026-12-02 06:30:00', 15, hours)).toISOString(), '2026-12-02T06:45:00.000Z');
  assert.equal(m.slaPercent({ within: 3, late: 1, missed: 0, open: 5 }), 75, 'leads still inside their time are not counted');
});

test('a period never runs past today, so "This month" early in the month compares like with like', () => {
  const today = istToday();
  const monthStart = `${today.slice(0, 8)}01`;
  const p = m.periodOf(monthStart, `${today.slice(0, 8)}31`);
  assert.equal(p.last, today);
  assert.equal(m.previousOf(p).days, p.days);
});

test('a missed or rejected call reached nobody: it is not a call made or a customer reached', async () => {
  const lead = addLead({ owner_id: h.ids.ben, source: 'Referral', created_at: at(300) });
  phoneCall(h.ids.ben, lead, at(15), { type: 'missed', answered: 0, duration_seconds: 0 });
  phoneCall(h.ids.ben, lead, at(14), { type: 'incoming', answered: 0, duration_seconds: 0 });
  const p = m.periodOf(istToday(), istToday());
  const before = (await h.call('GET', `/api/reports/management?from=${istToday()}&to=${istToday()}`, 'admin')).data.current.employees.find((e: any) => e.id === h.ids.ben);
  phoneCall(h.ids.ben, lead, at(13), { type: 'incoming', answered: 1 });
  const after = (await h.call('GET', `/api/reports/management?from=${istToday()}&to=${istToday()}`, 'admin')).data.current.employees.find((e: any) => e.id === h.ids.ben);
  assert.equal(after.attempts - before.attempts, 1, 'only the answered incoming call counts');
  assert.ok(p.days >= 1);
});

test('periods are India days, and the period before has the same length', () => {
  const p = m.periodOf('2026-11-01', '2026-11-30');
  assert.equal(p.days, 30);
  assert.equal(p.from, '2026-10-31 18:30:00');
  assert.equal(p.to, '2026-11-30 18:30:00');
  const before = m.previousOf(p);
  assert.equal(before.first, '2026-10-02');
  assert.equal(before.last, '2026-10-31');
  assert.equal(before.days, 30);
});

test('unique contacts: repeat calls and one call seen twice count once; employees, sources, SLA and lists add up', async () => {
  const project = h.db.run(`INSERT INTO projects(name) VALUES('Mgmt Heights')`).id;
  const a = addLead({ owner_id: h.ids.ana, source: 'Meta Ads', utm_campaign: 'Diwali 2BHK', project_id: project, created_at: at(120), first_response_at: at(110) });
  const b = addLead({ owner_id: h.ids.ana, source: 'Meta Ads', utm_campaign: 'Diwali 2BHK', project_id: project, created_at: at(120), first_response_at: at(60) });
  const c = addLead({ owner_id: h.ids.ben, source: 'Website', project_id: project, created_at: at(200) });
  addLead({ owner_id: h.ids.ben, source: 'Referral', project_id: project, created_at: at(90) });

  // Ana calls lead a three times (one real call is both a CRM call and a Call Sync row), and lead b once.
  const crm = h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, duration_seconds, created_at) VALUES(?, ?, 'phone-x1', 'completed', 60, ?)`, a, h.ids.ana, at(100)).id;
  phoneCall(h.ids.ana, a, at(100), { call_id: crm });
  phoneCall(h.ids.ana, a, at(50));
  phoneCall(h.ids.ana, a, at(40), { answered: 0, duration_seconds: 0, type: 'missed' });
  phoneCall(h.ids.ana, b, at(30));
  phoneCall(h.ids.ben, a, at(20)); // Ben also reaches lead a

  const today = istToday();
  const v = (await h.call('GET', `/api/reports/management?from=${today}&to=${today}&project=${project}`, 'admin')).data;
  const t = v.current.totals;
  assert.equal(t.unique_contacts, 2, 'leads a and b, however many calls');
  assert.equal(t.attempts, 4, 'the CRM call with a Call Sync copy counts once, the missed call not at all');
  assert.equal(t.new_leads, 4);
  assert.equal(t.fresh_leads, 3, 'the referral is not a fresh enquiry');

  const ana = v.current.employees.find((e: any) => e.id === h.ids.ana);
  const ben = v.current.employees.find((e: any) => e.id === h.ids.ben);
  assert.equal(ana.attempts, 3);
  assert.equal(ana.unique_contacts, 2);
  assert.equal(ana.unique_connected, 2);
  assert.equal(ben.unique_contacts, 1);

  // SLA (office hours all day here): a called in 10 min (met), b in 60 (late), c never and past its time (missed).
  assert.deepEqual(t.sla, { within: 1, late: 1, missed: 1, open: 0 });
  assert.equal(t.sla_percent, 33);
  assert.equal(ana.sla_percent, 50);
  assert.equal(ben.sla_percent, 0);

  const meta = v.current.by_source.find((s: any) => s.source === 'Meta Ads');
  assert.equal(meta.leads, 2);
  assert.equal(meta.contacted, 2);
  const camp = v.current.by_campaign.find((s: any) => s.campaign === 'Diwali 2BHK');
  assert.equal(camp.leads, 2);
  assert.equal(camp.sla_percent, 50);
  assert.ok(v.previous, 'the period before is included');
  assert.equal(v.previous.totals.new_leads, 0);
});

test('the period before is counted on its own', async () => {
  const yesterday = new Date(Date.parse(`${istToday()}T00:00:00Z`) - 86400000).toISOString().slice(0, 10);
  const start = Date.parse(`${yesterday}T00:00:00Z`) - 330 * 60000 + 6 * 3600000; // 06:00 India yesterday
  const when = new Date(start).toISOString().slice(0, 19).replace('T', ' ');
  addLead({ owner_id: h.ids.ana, source: 'Website', created_at: when, first_response_at: when });
  const v = (await h.call('GET', `/api/reports/management?from=${istToday()}&to=${istToday()}`, 'admin')).data;
  assert.equal(v.previous_period.first, yesterday);
  assert.ok(v.previous.totals.new_leads >= 1);
  assert.equal((await h.call('GET', `/api/reports/management?from=${istToday()}&to=${istToday()}&compare=0`, 'admin')).data.previous, null);
});

test('calling-list leads are counted under lists, not as enquiries, and never count against the SLA', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Mgmt CP list', kind: 'CP', agent_ids: [h.ids.ben], rows: [{ phone: '9455500001', name: 'CP one' }, { phone: '9455500002', name: 'CP two' }] });
  const listLead = (h.db.get('SELECT id FROM leads WHERE call_list_id = ? LIMIT 1', r.data.id) as any).id;
  phoneCall(h.ids.ben, listLead, at(5));
  const v = (await h.call('GET', `/api/reports/management?from=${istToday()}&to=${istToday()}`, 'admin')).data;
  const list = v.current.lists.find((x: any) => x.id === r.data.id);
  assert.equal(list.handed_out, 2);
  assert.equal(list.unique_contacts, 1);
  assert.ok(!v.current.by_source.some((s: any) => s.source === 'Sheet Upload'), 'list numbers are not enquiries');
});

test('a manager sees their own team only; people without reports permission see nothing', async () => {
  const v = (await h.call('GET', `/api/reports/management?from=${istToday()}&to=${istToday()}`, 'boss')).data;
  const names = v.current.employees.map((e: any) => e.id);
  assert.ok(names.includes(h.ids.ana));
  assert.ok(!names.includes(h.ids.ben), 'not in their team');
  assert.equal((await h.call('GET', '/api/reports/management', 'ana')).status, 403);
});
