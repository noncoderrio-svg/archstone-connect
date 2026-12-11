// The Duplicates page: one matching rule shared with the "Possible duplicate" tag and the flag=duplicate filter,
// its filters, paging, scope, "Not duplicates" (kept in the settings store) and hidden phone numbers.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('duplicates-page');
let h: Harness;
let seed = 9822000000;

before(async () => {
  h = await startHarness(dir);
  await h.addUser('Priya', 'telecaller');
  await h.addUser('Rahul', 'telecaller');
});
after(() => h.stop());

function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `Dup lead ${seed}`, phone: `+91${seed++}`, source: 'Website', owner_id: h.ids.Priya, ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const ago = (minutes: number) => new Date(Date.now() - minutes * 60000).toISOString().slice(0, 19).replace('T', ' ');
const page = async (who: string, query = '') => {
  const r = await h.call('GET', `/api/leads-duplicates${query ? `?${query}` : ''}`, who);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  return r.data;
};
const groupWith = (data: any, ...ids: number[]) => data.groups.find((g: any) => ids.every((id) => g.leads.some((l: any) => l.id === id)));
const flagsOf = async (who: string, lead: number) => (await h.call('GET', `/api/leads/${lead}`, who)).data.flags;

test('similar-name normalisation', async () => {
  const { similarName, similarKey, nameKey, phoneTail } = await import('../server/services/leadFlags.ts');
  const table: [string, string][] = [
    ['Mr. Rahul  Sharma', 'rahul sharma'],
    ['MRS. Nita Rao', 'nita rao'],
    ['Dr A.K. Singh', 'ak singh'],
    ['Shri Ram Lal', 'ram lal'],
    ['Smt. Kamla Devi', 'kamla devi'],
    ['Ms Priya   Iyer', 'priya iyer'],
    ['Mohd Ali Khan', 'mohammed ali khan'],
    ['Md. Ali Khan', 'mohammed ali khan'],
    ['MOHAMMED ali khan', 'mohammed ali khan'],
    // Titles typed without a space still come off; initials stay together.
    ['Dr.Rahul Sharma', 'rahul sharma'],
    ['Mr.Md.Ali Khan', 'mohammed ali khan'],
    ['Smt.Kamla Devi', 'kamla devi'],
    ['Mohd.Irfan Shaikh', 'mohammed irfan shaikh'],
  ];
  for (const [raw, want] of table) assert.equal(similarName(raw), want, raw);
  assert.equal(similarKey('Mr Rahul'), '', 'one word once the title is gone: never matched');
  assert.equal(similarKey('Rahul'), '');
  assert.equal(nameKey('Mr Rahul'), 'name:mr rahul');
  assert.equal(phoneTail('+91 98200-12345'), '9820012345');
  assert.equal(phoneTail('09820012345'), '9820012345');
  assert.equal(phoneTail('12345'), '');
});

test('groups by email, full name, similar name and number history; the tag and the filter agree', async () => {
  const e1 = addLead({ name: 'Kiran Patil', email: 'Kiran@Mail.test ' });
  const e2 = addLead({ name: 'K Patil Office', email: 'kiran@mail.test' });
  const n1 = addLead({ name: 'Sunil  V. Joshi' });
  const n2 = addLead({ name: 'sunil v joshi' });
  const s1 = addLead({ name: 'Mr. Md Irfan Shaikh' });
  const s2 = addLead({ name: 'Mohammed Irfan Shaikh' });
  const lone1 = addLead({ name: 'Mr Rahul' });
  const lone2 = addLead({ name: 'Dr Rahul' });
  // Number history: an old lead merged into "keeper", whose number came back as a new lead, written another way.
  const keeper = addLead({ name: 'Keeper Customer' });
  const old = addLead({ name: 'Old Record', phone: '+919822777001' });
  const back = addLead({ name: 'Came Back', phone: '09822777001' });
  assert.equal((await h.call('POST', '/api/leads/merge', 'admin', { keep_id: keeper, merge_id: old })).status, 200);

  const data = await page('admin');
  assert.equal(groupWith(data, e1, e2).reason, 'Same email');
  assert.equal(groupWith(data, n1, n2).reason, 'Same full name');
  const similar = groupWith(data, s1, s2);
  assert.equal(similar.reason, 'Similar name');
  assert.equal(similar.kind, 'similar');
  assert.ok(!data.groups.some((g: any) => g.kind === 'similar' && g.leads.some((l: any) => l.id === n1)), 'an identical full name is not repeated as Similar name');
  assert.equal(groupWith(data, lone1, lone2), undefined, 'one-word names never match');
  const history = groupWith(data, keeper, back);
  assert.equal(history.reason, 'Same number history');
  assert.ok(!history.leads.some((l: any) => l.id === old), 'merged leads are never shown');

  // One rule: the tag on each lead names the same matches, and the filter finds them.
  assert.deepEqual((await flagsOf('admin', s1)).duplicate_ids, [s2]);
  assert.deepEqual((await flagsOf('admin', back)).duplicate_ids, [keeper]);
  assert.deepEqual((await flagsOf('admin', lone1)).duplicate_ids, []);
  const filtered = (await h.call('GET', '/api/leads?kind=all&flag=duplicate', 'admin')).data;
  for (const id of [e1, e2, n1, n2, s1, s2, keeper, back]) assert.ok(filtered.leads.some((l: any) => l.id === id), `lead ${id} in flag=duplicate`);
  assert.ok(!filtered.leads.some((l: any) => l.id === lone1));
  assert.equal(typeof filtered.duplicate_groups, 'number');

  // Each lead carries what the cards show.
  const row = groupWith(data, e1, e2).leads.find((l: any) => l.id === e1);
  for (const k of ['name', 'phone', 'email', 'project_name', 'owner_name', 'stage', 'created_at', 'last_activity_at', 'enquiries', 'callers']) assert.ok(k in row, k);
  assert.equal(data.total_groups, data.groups.length);
});

test('filters: reason, project, owner, source, date added, stage, search, sort and paging', async () => {
  const project = h.db.run(`INSERT INTO projects(name) VALUES('Dup Heights')`).id as number;
  const a = addLead({ name: 'Filter Alpha Person', email: 'alpha@filter.test', project_id: project, source: 'Walk-in', stage: 'Qualified' });
  const b = addLead({ name: 'Filter Alpha Other', email: 'alpha@filter.test', owner_id: h.ids.Rahul, created_at: ago(40 * 1440) });
  h.db.run(`INSERT INTO activities(lead_id, type, title, body) VALUES(?, 'enquiry', 'Enquired again via Website', '')`, a);
  const c = addLead({ name: 'Filter Beta Person', email: 'beta@filter.test', created_at: ago(40 * 1440) });
  const d = addLead({ name: 'Filter Beta Other', email: 'beta@filter.test', created_at: ago(40 * 1440), phone: '+919822555123' });
  h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, created_at) VALUES(?, ?, 'dup-1', 'completed', ?)`, c, h.ids.Priya, ago(30));
  h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, created_at) VALUES(?, ?, 'dup-2', 'completed', ?)`, c, h.ids.Rahul, ago(20));

  const ids = (data: any) => data.groups.map((g: any) => g.leads.map((l: any) => l.id).sort().join(','));
  const alpha = [a, b].sort().join(',');
  const beta = [c, d].sort().join(',');
  const both = 'q=filter.test';

  assert.deepEqual(ids(await page('admin', `${both}&reason=email`)).sort(), [alpha, beta].sort());
  assert.deepEqual(ids(await page('admin', `${both}&reason=name`)), []);
  assert.deepEqual(ids(await page('admin', `${both}&project=${project}`)), [alpha]);
  assert.deepEqual(ids(await page('admin', `${both}&owner=${h.ids.Rahul}`)), [alpha]);
  assert.deepEqual(ids(await page('admin', `${both}&source=Walk-in`)), [alpha]);
  assert.deepEqual(ids(await page('admin', `${both}&stage=Qualified`)), [alpha]);
  assert.deepEqual(ids(await page('admin', `${both}&added=30`)), [alpha], 'beta was added 40 days ago');
  assert.deepEqual(ids(await page('admin', `${both}&reason=repeat`)), [alpha]);
  assert.deepEqual(ids(await page('admin', `${both}&reason=callers`)), [beta]);
  assert.deepEqual(ids(await page('admin', 'q=5123')), [beta], 'last 4 digits of a number');
  assert.deepEqual(ids(await page('admin', 'q=98225%2055123')), [beta], 'a number typed with a space');
  assert.deepEqual(ids(await page('admin', `q=${encodeURIComponent('+91 98225-55123')}`)), [beta], 'a number with the country code and a dash');
  assert.deepEqual(ids(await page('admin', `${both}&reason=toString`)).sort(), [alpha, beta].sort(), 'an unknown reason is ignored');
  assert.deepEqual(ids(await page('admin', 'q=Alpha%20Other')), [alpha]);
  assert.deepEqual(ids(await page('admin', `${both}&sort=callers`))[0], beta);

  const summary = await page('admin', both);
  assert.equal(summary.total_groups, 2);
  assert.equal(summary.total_leads, 4);
  assert.equal(summary.several_callers, 1);
  assert.equal(summary.groups.find((g: any) => g.leads.some((l: any) => l.id === c)).leads.find((l: any) => l.id === c).callers, 2);

  // 21 groups: 20 on the first page, 1 on the second.
  for (let i = 0; i < 21; i++) {
    addLead({ name: `Paging Person ${i}`, email: `paging${i}@page.test` });
    addLead({ name: `Paging Copy ${i}`, email: `paging${i}@page.test` });
  }
  const p1 = await page('admin', 'q=page.test');
  assert.equal(p1.total_groups, 21);
  assert.equal(p1.pageSize, 20);
  assert.equal(p1.groups.length, 20);
  assert.equal((await page('admin', 'q=page.test&page=2')).groups.length, 1);
  const past = await page('admin', 'q=page.test&page=9');
  assert.equal(past.page, 2, 'a page past the end shows the last page');
  assert.equal(past.groups.length, 1);
  // Biggest first: a group of three beats the pairs.
  addLead({ name: 'Paging Third', email: 'paging7@page.test' });
  assert.equal((await page('admin', 'q=page.test&sort=biggest')).groups[0].leads.length, 3);
});

test('one card per set of leads, and people are counted once per group', async () => {
  const a = addLead({ name: 'Combo Same Person', email: 'combo@join.test' });
  const b = addLead({ name: 'Combo Same Person', email: 'combo@join.test' });
  // Priya called both leads, Rahul one of them: two people, not three.
  h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, created_at) VALUES(?, ?, 'combo-1', 'completed', ?)`, a, h.ids.Priya, ago(10));
  h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, created_at) VALUES(?, ?, 'combo-2', 'completed', ?)`, b, h.ids.Priya, ago(9));
  h.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, status, created_at) VALUES(?, ?, 'combo-3', 'completed', ?)`, b, h.ids.Rahul, ago(8));
  const data = await page('admin', 'q=join.test');
  assert.equal(data.total_groups, 1, 'same email and same full name make one card');
  assert.deepEqual(data.groups[0].kinds, ['email', 'name']);
  assert.equal(data.groups[0].reason, 'Same email · Same full name');
  assert.equal(data.groups[0].callers, 2);
  assert.equal((await page('admin', 'q=join.test&reason=name')).groups[0].reason, 'Same full name');
});

test('scope: a telecaller sees only groups among her own leads, and cannot merge', async () => {
  const mine1 = addLead({ name: 'Scope Mine One', email: 'scope@own.test' });
  const mine2 = addLead({ name: 'Scope Mine Two', email: 'scope@own.test' });
  const hers = addLead({ name: 'Scope Cross One', email: 'cross@own.test' });
  const his = addLead({ name: 'Scope Cross Two', email: 'cross@own.test', owner_id: h.ids.Rahul });

  const priya = await page('Priya', 'q=own.test');
  assert.equal(priya.can_merge, false);
  assert.ok(groupWith(priya, mine1, mine2));
  assert.ok(!priya.groups.some((g: any) => g.leads.some((l: any) => l.id === his || l.id === hers)), 'a group with a lead outside her scope is never shown');
  assert.ok(groupWith(await page('admin', 'q=own.test'), hers, his));
  assert.equal((await page('admin')).can_merge, true);
});

test('Not duplicates hides the group for everyone, needs lead.delete, is audited, and a new match brings it back', async () => {
  const a = addLead({ name: 'Dismiss One', email: 'dismiss@hide.test' });
  const b = addLead({ name: 'Dismiss Two', email: 'dismiss@hide.test' });
  assert.equal((await h.call('POST', '/api/leads-duplicates/dismiss', 'Priya', { ids: [a, b] })).status, 403);
  assert.equal((await h.call('POST', '/api/leads-duplicates/dismiss', 'admin', { ids: [a] })).status, 400);
  const hidden = addLead({ name: 'Rahul Hidden', owner_id: h.ids.Rahul });
  h.db.run('UPDATE leads SET deleted_at = ? WHERE id = ?', ago(1), hidden);
  assert.equal((await h.call('POST', '/api/leads-duplicates/dismiss', 'admin', { ids: [a, hidden] })).status, 404, 'only leads you can see');

  assert.deepEqual((await flagsOf('admin', a)).duplicate_ids, [b]);
  assert.equal((await h.call('POST', '/api/leads-duplicates/dismiss', 'admin', { ids: [b, a] })).status, 200);
  assert.equal(groupWith(await page('admin', 'q=hide.test'), a, b), undefined);
  assert.equal(groupWith(await page('Priya', 'q=hide.test'), a, b), undefined, 'hidden for everyone');
  assert.deepEqual((await flagsOf('admin', a)).duplicate_ids, [], 'the tag goes too');
  const filtered = (await h.call('GET', '/api/leads?kind=all&flag=duplicate&q=hide.test', 'admin')).data;
  assert.ok(!filtered.leads.some((l: any) => l.id === a));

  const stored = JSON.parse((h.db.get(`SELECT value FROM settings WHERE key = 'duplicate_dismissed'`) as any).value);
  assert.ok(stored.includes(`${Math.min(a, b)}-${Math.max(a, b)}`));
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'lead.duplicates_dismissed' AND actor_id = ?`, h.ids.admin));

  const c = addLead({ name: 'Dismiss Three', email: 'dismiss@hide.test' });
  const back = groupWith(await page('admin', 'q=hide.test'), a, b, c);
  assert.ok(back, 'a new matching lead brings the group back');
  assert.deepEqual((await flagsOf('admin', a)).duplicate_ids, [c], 'but the dismissed pair stays apart');
  assert.deepEqual(back.leads.find((l: any) => l.id === a).not_duplicate_of, [b], 'the card says which leads were marked apart');
  assert.deepEqual(back.leads.find((l: any) => l.id === c).not_duplicate_of, []);
});

test('Not duplicates works on a big group as one answer, and keeps earlier answers', async () => {
  const big = Array.from({ length: 60 }, () => addLead({ name: 'Facebook User', email: '' }));
  const group = groupWith(await page('admin', 'q=Facebook%20User'), ...big);
  assert.ok(group, 'one group of 60');
  const before = JSON.parse((h.db.get(`SELECT value FROM settings WHERE key = 'duplicate_dismissed'`) as any).value) as string[];
  const r = await h.call('POST', '/api/leads-duplicates/dismiss', 'admin', { ids: group.leads.map((l: any) => l.id) });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const after = JSON.parse((h.db.get(`SELECT value FROM settings WHERE key = 'duplicate_dismissed'`) as any).value) as string[];
  assert.equal(after.length, before.length + 1, 'stored as one answer, not 1770 pairs');
  for (const e of before) assert.ok(after.includes(e), 'earlier answers are kept');
  assert.equal(groupWith(await page('admin', 'q=Facebook%20User'), big[0], big[1]), undefined);
  assert.deepEqual((await flagsOf('admin', big[0])).duplicate_ids, []);
});

test('hidden numbers: masked roles see masked phones, no email, and can search only by the last 4 digits', async () => {
  const a = addLead({ name: 'Masked Person', email: 'masked@mask.test', phone: '+919822444321' });
  addLead({ name: 'Masked Copy', email: 'masked@mask.test' });
  addLead({ name: 'Masked Again', phone: '09822444321' });
  h.db.run(`INSERT INTO settings(key, value) VALUES('mask_phone_roles', '["telecaller"]') ON CONFLICT(key) DO UPDATE SET value = excluded.value`);
  try {
    const data = await page('Priya', 'q=Masked');
    assert.equal(data.phone_masked, true);
    const row = groupWith(data, a).leads.find((l: any) => l.id === a);
    assert.match(row.phone, /••••/);
    assert.ok(!JSON.stringify(data).includes('9822444321'), 'the full number never leaves the server, not even in a group key');
    assert.ok(!JSON.stringify(data).includes('masked@mask.test'), 'nor the email');
    assert.ok(data.groups.some((g: any) => g.kind === 'phone'), 'the same-number group is shown');
    assert.equal(row.email, '');
    assert.ok(groupWith(await page('Priya', 'q=4321'), a), 'last 4 digits work');
    assert.equal(groupWith(await page('Priya', 'q=22444321'), a), undefined, 'longer digit searches would reveal a hidden number');
    assert.equal(groupWith(await page('Priya', 'q=masked@mask'), a), undefined, 'a hidden email cannot be searched');
    assert.equal(groupWith(await page('admin', 'q=Masked'), a).leads.find((l: any) => l.id === a).phone, '+919822444321');
  } finally {
    h.db.run(`DELETE FROM settings WHERE key = 'mask_phone_roles'`);
  }
});
