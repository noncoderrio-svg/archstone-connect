// Menu pins: saved per person on the server, starting pins by role, and an administrator reset that is audited.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { after, before, test } from 'node:test';
import { MAX_PINS, PIN_PATHS, defaultPins } from '../shared/pins.ts';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('sidebar-pins');
let h: Harness;

before(async () => {
  h = await startHarness(dir);
  await h.addUser('tele', 'telecaller');
  await h.addUser('closer', 'closing_manager');
  await h.addUser('sourcer', 'sourcing_manager');
  await h.addUser('head', 'site_head');
  await h.addUser('pay', 'payment_followup');
});
after(() => h.stop());

const get = (who: string) => h.call('GET', '/api/account/pins', who);
const put = (who: string, pins: unknown) => h.call('PUT', '/api/account/pins', who, { pins });

test('every pinnable path is a page in the menu, and every menu page can be pinned', () => {
  const layout = readFileSync(new URL('../web/src/components/Layout.tsx', import.meta.url), 'utf8');
  const menu = [...layout.matchAll(/\{ to: '(\/[a-z-]*)', label:/g)].map((m) => m[1]).sort();
  assert.deepEqual([...PIN_PATHS].sort(), menu);
});

test('people who never chose get the starting pins for their role', async () => {
  const expected: Record<string, string[]> = {
    tele: ['/dial', '/leads', '/followups'],
    closer: ['/leads', '/followups', '/visits'],
    sourcer: ['/leads', '/followups', '/visits'],
    head: ['/', '/leads', '/approvals'],
    admin: ['/', '/leads', '/approvals'],
  };
  for (const [who, pins] of Object.entries(expected)) {
    const r = await get(who);
    assert.equal(r.status, 200);
    assert.deepEqual(r.data.pins, pins, who);
    assert.equal(r.data.is_default, true);
    assert.equal(r.data.max, MAX_PINS);
  }
  assert.deepEqual(defaultPins('payment_followup'), ['/', '/payments', '/bookings']);
  for (const role of ['admin', 'telecaller', 'site_head', 'payment_followup']) for (const p of defaultPins(role)) assert.ok((PIN_PATHS as readonly string[]).includes(p));
});

test('pins are saved in order and read back', async () => {
  const saved = await put('tele', ['/inbox', '/', '/leads']);
  assert.equal(saved.status, 200);
  const r = await get('tele');
  assert.deepEqual(r.data.pins, ['/inbox', '/', '/leads']);
  assert.equal(r.data.is_default, false);
  // An empty list is a real choice: nothing pinned, and the starting pins do not come back.
  assert.equal((await put('tele', [])).status, 200);
  const empty = await get('tele');
  assert.deepEqual(empty.data.pins, []);
  assert.equal(empty.data.is_default, false);
});

test('a page that is not in the menu is refused, and nothing is saved', async () => {
  await put('closer', ['/leads']);
  for (const bad of [['/not-a-page'], ['/leads/12'], ['leads'], [5], ['/api/users']]) {
    const r = await put('closer', bad);
    assert.equal(r.status, 400, JSON.stringify(bad));
  }
  assert.equal((await put('closer', 'nope')).status, 400);
  assert.equal((await put('closer', ['/leads', '/leads'])).status, 400);
  assert.deepEqual((await get('closer')).data.pins, ['/leads']);
});

test('more than 8 pins is refused with a plain message', async () => {
  const nine = PIN_PATHS.slice(0, MAX_PINS + 1);
  const r = await put('sourcer', nine);
  assert.equal(r.status, 400);
  assert.match(JSON.stringify(r.data), /up to 8/);
  assert.equal((await put('sourcer', PIN_PATHS.slice(0, MAX_PINS))).status, 200);
});

test('one person\'s pins never touch another person\'s', async () => {
  await put('head', ['/team', '/reports']);
  assert.deepEqual((await get('head')).data.pins, ['/team', '/reports']);
  assert.deepEqual((await get('closer')).data.pins, ['/leads']);
  assert.deepEqual((await get('admin')).data.pins, ['/', '/leads', '/approvals']);
  assert.equal((await h.call('GET', '/api/account/pins', '')).status, 401);
});

test('only an administrator can reset everyone, and it needs a confirmation', async () => {
  for (const who of ['tele', 'head', 'pay']) {
    const r = await h.call('POST', '/api/account/pins/reset-all', who, { confirm: true });
    assert.equal(r.status, 403, who);
  }
  assert.deepEqual((await get('head')).data.pins, ['/team', '/reports']);
  assert.equal((await h.call('POST', '/api/account/pins/reset-all', 'admin', {})).status, 400);
  assert.equal((await h.call('POST', '/api/account/pins/reset-all', 'admin', { confirm: false })).status, 400);
  assert.deepEqual((await get('head')).data.pins, ['/team', '/reports']);
});

test('the reset puts everyone back on the starting pins and is written to the audit log', async () => {
  const before = h.db.get('SELECT COUNT(*) AS n FROM audit_log WHERE action = ?', 'pins.reset_all').n;
  const r = await h.call('POST', '/api/account/pins/reset-all', 'admin', { confirm: true });
  assert.equal(r.status, 200);
  assert.ok(r.data.reset >= 3);
  for (const [who, role] of [['tele', 'telecaller'], ['closer', 'closing_manager'], ['head', 'site_head']]) {
    const now = await get(who);
    assert.deepEqual(now.data.pins, defaultPins(role), who);
    assert.equal(now.data.is_default, true);
  }
  const row = h.db.get('SELECT actor_id, detail FROM audit_log WHERE action = ? ORDER BY id DESC LIMIT 1', 'pins.reset_all');
  assert.equal(h.db.get('SELECT COUNT(*) AS n FROM audit_log WHERE action = ?', 'pins.reset_all').n, before + 1);
  assert.equal(row.actor_id, h.ids.admin);
  assert.match(row.detail, /reset to the role defaults/);
});
