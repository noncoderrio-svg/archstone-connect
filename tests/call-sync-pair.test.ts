// The CRM app (1.3+) has call sync built in: signed in already, it gets a one-time code that signs its call sync in
// as the same person, so staff sign in once. The code works once, for 5 minutes, and only for an active account.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('call-sync-pair');
let h: Harness;
let n = 0;

const device = () => { n++; return { key: `crm-app-install-${n}-abcdef`, android_id: `crm-android-${n}`, name: `Phone ${n}`, manufacturer: 'Xiaomi', model: 'POCO X6', android_version: '15', sdk_int: 35, app_version: '2.6-in-crm-app', app_version_code: 8 }; };
const pairLogin = (code: string) => fetch(`${h.base}/api/call-sync/login`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ v: 2, pair_code: code, device: device() }),
}).then(async (r) => ({ status: r.status, data: await r.json() }));

before(async () => {
  h = await startHarness(dir);
  await h.addUser('caller', 'telecaller');
});
after(() => h.stop());

test('a signed-in person gets a one-time code that signs call sync in as them, with the notice', async () => {
  const issued = await h.call('POST', '/api/mobile-app/call-sync-code', 'caller', {});
  assert.equal(issued.status, 200, JSON.stringify(issued.data));
  assert.ok(issued.data.code.length >= 20);
  assert.equal(issued.data.minutes, 5);

  const r = await pairLogin(issued.data.code);
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.user.id, h.ids.caller);
  assert.ok(r.data.token);
  assert.ok(r.data.notice, 'the monitoring notice still comes first');
  const status = await fetch(`${h.base}/api/call-sync/status`, { headers: { authorization: `Bearer ${r.data.token}` } });
  assert.equal(status.status, 200, 'the phone token works');
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'callsync.pair_code' AND actor_id = ?`, h.ids.caller));
});

test('a code works once, runs out after 5 minutes, and is never stored as it is', async () => {
  const { code } = (await h.call('POST', '/api/mobile-app/call-sync-code', 'caller', {})).data;
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_pair_codes WHERE code_hash = ?', code)?.n, 0, 'only a hash is kept');
  assert.equal((await pairLogin(code)).status, 200);
  assert.equal((await pairLogin(code)).status, 401, 'used up');

  const late = (await h.call('POST', '/api/mobile-app/call-sync-code', 'caller', {})).data.code;
  h.db.run(`UPDATE call_pair_codes SET expires_at = datetime('now', '-1 minute')`);
  assert.equal((await pairLogin(late)).status, 401, 'expired');
  assert.equal((await pairLogin('x'.repeat(30))).status, 401, 'made up');
});

test('only a signed-in person gets a code; a switched-off account cannot use one; Calls switched off means no code', async () => {
  const anon = await fetch(`${h.base}/api/mobile-app/call-sync-code`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
  assert.equal(anon.status, 401);

  const { code } = (await h.call('POST', '/api/mobile-app/call-sync-code', 'caller', {})).data;
  h.db.run(`UPDATE users SET status = 'inactive' WHERE id = ?`, h.ids.caller);
  assert.equal((await pairLogin(code)).status, 401);
  h.db.run(`UPDATE users SET status = 'active' WHERE id = ?`, h.ids.caller);

  const { setSetting, getSetting } = await import('../server/db.ts');
  const features = getSetting<Record<string, boolean>>('features', {});
  setSetting('features', { ...features, calls: false });
  assert.equal((await h.call('POST', '/api/mobile-app/call-sync-code', 'caller', {})).status, 403);
  setSetting('features', features);
});

test('a call sent by both the separate app and the built-in sync on one phone is stored once', async () => {
  await h.addUser('both', 'telecaller');
  const PASSWORD = 'Str0ng-test-password'; // the harness's password for every test account
  const old = await fetch(`${h.base}/api/call-sync/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ v: 2, email: 'both@test.local', password: PASSWORD, device: { ...device(), android_id: 'old-app-android-id', app_version: '2.5', app_version_code: 7 } }),
  }).then(async (r) => ({ status: r.status, data: await r.json() }));
  assert.equal(old.status, 200, JSON.stringify(old.data));
  const oldUid = (h.db.get('SELECT phone_uid FROM call_devices WHERE user_id = ? ORDER BY id LIMIT 1', h.ids.both) as any).phone_uid;

  const { code } = (await h.call('POST', '/api/mobile-app/call-sync-code', 'both', {})).data;
  const fresh = await pairLogin(code);
  assert.equal(fresh.status, 200, JSON.stringify(fresh.data));
  const newUid = (h.db.get('SELECT phone_uid FROM call_devices WHERE user_id = ? ORDER BY id DESC LIMIT 1', h.ids.both) as any).phone_uid;
  assert.notEqual(newUid, oldUid, 'a second app has its own phone id');

  // Both apps send the same real call (as they do until the separate app is uninstalled): it is stored once.
  const { setSetting, getSetting } = await import('../server/db.ts');
  setSetting('call_sync_policy', { ...getSetting<any>('call_sync_policy', {}), scope: 'all' }); // keep every call, not only CRM-started ones
  const call = { started_ms: Date.now() - 600000, type: 'outgoing', number: '+919811122233', duration_seconds: 75 };
  for (const token of [old.data.token, fresh.data.token]) {
    const sent = await fetch(`${h.base}/api/call-sync/calls`, {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` }, body: JSON.stringify({ v: 2, calls: [call] }),
    });
    assert.equal(sent.status, 200);
  }
  assert.equal((h.db.get(`SELECT COUNT(*) n FROM phone_calls WHERE user_id = ? AND number_raw = '+919811122233'`, h.ids.both) as any).n, 1);
});

test('the built-in sync is never told to install the separate app', async () => {
  const { code } = (await h.call('POST', '/api/mobile-app/call-sync-code', 'caller', {})).data;
  const r = await pairLogin(code);
  const { setSetting } = await import('../server/db.ts');
  setSetting('call_sync_policy', { ...(await import('../server/db.ts')).getSetting<any>('call_sync_policy', {}), min_app_version_code: 99 });
  const status = await fetch(`${h.base}/api/call-sync/heartbeat`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', authorization: `Bearer ${r.data.token}` }, body: JSON.stringify({ v: 2 }),
  }).then((x) => x.json());
  assert.equal(status.app?.update_required, false, JSON.stringify(status));
});

test('the normal email and password sign-in still works for the separate app', async () => {
  const r = await fetch(`${h.base}/api/call-sync/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ v: 2, email: 'caller@test.local', password: 'nope-not-it', device: device() }),
  });
  assert.equal(r.status, 401);
});
