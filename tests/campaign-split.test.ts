// Real enquiries and calling-list numbers are kept apart: the Leads page and the dashboard count enquiries; CP-list and
// old-database numbers live on Campaign leads until they are interested, get a visit or turn Hot. Searches find everything.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('campaign-split');
let h: Harness;
let listId = 0;
let enquiry = 0;
let numbers: number[] = [];

const ids = (r: any) => r.data.leads.map((l: any) => l.id) as number[];

before(async () => {
  h = await startHarness(dir);
  await h.addUser('rep', 'telecaller');
  enquiry = h.db.run(`INSERT INTO leads(name, phone, source, owner_id, temperature) VALUES('Meta buyer', '+919500000001', 'Meta Ads', ?, 'Cold')`, h.ids.rep).id as number;
  const r = await h.call('POST', '/api/dialer/lists', 'admin', {
    name: 'Old database 2023', kind: 'Database', agent_ids: [h.ids.rep], rows: [{ phone: '9500000101', name: 'DB one' }, { phone: '9500000102', name: 'DB two' }, { phone: '9500000103', name: 'DB three' }],
  });
  assert.equal(r.status, 201, JSON.stringify(r.data));
  listId = r.data.id;
  numbers = (h.db.all('SELECT id FROM leads WHERE call_list_id = ? ORDER BY id', listId) as any[]).map((x) => x.id);
});
after(() => h.stop());

test('the Leads page shows enquiries only, and says how many numbers are on Campaign leads', async () => {
  const r = await h.call('GET', '/api/leads?kind=enquiries', 'admin');
  assert.ok(ids(r).includes(enquiry));
  assert.ok(!numbers.some((n) => ids(r).includes(n)), 'no calling-list numbers');
  assert.equal(r.data.campaign_hidden, 3);
});

test('Campaign leads shows the calling-list numbers, by list', async () => {
  const r = await h.call('GET', `/api/leads?kind=campaign&list=${listId}`, 'admin');
  assert.deepEqual(ids(r).sort(), [...numbers].sort());
  assert.ok(!ids(r).includes(enquiry));
  assert.equal(r.data.leads[0].call_list_name, 'Old database 2023');
});

test('a search finds every lead, wherever it lives', async () => {
  const r = await h.call('GET', '/api/leads?q=DB%20two', 'admin');
  assert.equal(ids(r).length, 1);
  assert.equal(ids(r)[0], numbers[1]);
});

test('a number that becomes interested, gets a visit or turns Hot also shows on the Leads page, marked with its list', async () => {
  h.db.run(`UPDATE leads SET stage = 'Qualified' WHERE id = ?`, numbers[0]);
  h.db.run(`UPDATE leads SET temperature = 'Hot' WHERE id = ?`, numbers[1]);
  const r = await h.call('GET', '/api/leads?kind=enquiries', 'admin');
  assert.ok(ids(r).includes(numbers[0]));
  assert.ok(ids(r).includes(numbers[1]));
  assert.ok(!ids(r).includes(numbers[2]), 'the untouched one stays on Campaign leads');
  assert.equal(r.data.leads.find((l: any) => l.id === numbers[0]).call_list_name, 'Old database 2023');
  assert.equal(r.data.campaign_hidden, 1);
  // It is still on Campaign leads too: one lead, shown in both places.
  assert.ok(ids(await h.call('GET', `/api/leads?kind=campaign&list=${listId}`, 'admin')).includes(numbers[0]));
});

test('a list number that enquires through a real channel, or is saved as Interested on a call, moves to the Leads page', async () => {
  const r = await h.call('POST', '/api/dialer/lists', 'admin', { name: 'Graduates', agent_ids: [h.ids.rep], rows: [{ phone: '9500000201', name: 'G one' }, { phone: '9500000202', name: 'G two' }] });
  const [a, b] = (h.db.all('SELECT id FROM leads WHERE call_list_id = ? ORDER BY id', r.data.id) as any[]).map((x) => x.id);
  const { ingestLead } = await import('../server/services/leads.ts');
  ingestLead({ name: 'G one', phone: '+919500000201', source: 'Meta Ads' });
  assert.equal((await h.call('POST', `/api/leads/${b}/call`, 'rep', { disposition: 'Interested' })).status, 200);
  const shown = ids(await h.call('GET', '/api/leads?kind=enquiries', 'admin'));
  assert.ok(shown.includes(a), 'enquired again through Meta');
  assert.ok(shown.includes(b), 'saved as Interested');
  assert.equal((h.db.get('SELECT stage FROM leads WHERE id = ?', b) as any).stage, 'Qualified');
});

test('the Unassigned count on each page counts that page\'s kind of lead', async () => {
  h.db.run(`INSERT INTO leads(name, phone, source, temperature) VALUES('No owner yet', '+919500000301', 'Website', 'Cold')`);
  const enquiries = (await h.call('GET', '/api/leads?kind=enquiries', 'admin')).data.unassigned;
  const campaign = (await h.call('GET', `/api/leads?kind=campaign&list=${listId}`, 'admin')).data.unassigned;
  assert.equal(enquiries, 1);
  assert.equal(campaign, 0);
});

test('with Calling switched off there is no Campaign leads page, so every lead shows on the Leads page again', async () => {
  const { setSetting, getSetting } = await import('../server/db.ts');
  const features = getSetting<Record<string, boolean>>('features', {});
  setSetting('features', { ...features, dialer: false });
  const r = await h.call('GET', '/api/leads?kind=enquiries', 'admin');
  assert.ok(numbers.every((n) => ids(r).includes(n)));
  assert.equal(r.data.campaign_hidden, null);
  setSetting('features', features);
});

test('dashboard lead counts are enquiries only, so each tile matches the Leads page it opens', async () => {
  const d = (await h.call('GET', '/api/dashboard', 'admin')).data;
  const leadsPage = (await h.call('GET', '/api/leads?kind=enquiries', 'admin')).data.total;
  assert.equal(d.stats.totalLeads, leadsPage);
  const newToday = (await h.call('GET', `/api/leads?kind=enquiries&created_from=${encodeURIComponent(new Date(Date.now() - 86400000).toISOString())}`, 'admin')).data.total;
  assert.ok(d.stats.newToday <= newToday);
  // Sources count the same leads the Leads page shows for that source (list numbers only once they became real leads).
  for (const s of d.bySource) {
    const opened = (await h.call('GET', `/api/leads?kind=enquiries&source=${encodeURIComponent(s.label)}`, 'admin')).data.total;
    assert.equal(s.value, opened, s.label);
  }
  // Each call result bar opens the Leads page with that result: the same count.
  for (const o of d.callOutcomes) {
    const opened = (await h.call('GET', `/api/leads?kind=enquiries&disposition=${encodeURIComponent(o.label)}`, 'admin')).data.total;
    assert.equal(o.value, opened, o.label);
  }
});
