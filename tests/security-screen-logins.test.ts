// Screenshot protection switches, and everyone's sign-in history.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('screen-logins');
let h: Harness;

const CHROME_WINDOWS = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36';
const ANDROID_APP = 'Mozilla/5.0 (Linux; Android 14; 23076PC4BI Build/UKQ1; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/130.0.0.0 Mobile Safari/537.36';

before(async () => {
  h = await startHarness(dir);
  await h.addUser('tele', 'telecaller');
});
after(() => h.stop());

test('screenshot protection is on by default, only an admin changes it, the apps follow it, and changes are audited', async () => {
  const { syncPolicy } = await import('../server/services/phoneCalls.ts');
  assert.deepEqual((await h.call('GET', '/api/auth/me', 'tele')).data.screen, { block: true, watermark: true, alerts: true }, 'on for everyone by default');
  assert.equal(syncPolicy().screen_block, true, 'the Call Sync app is told to block');

  assert.equal((await h.call('GET', '/api/security/screen', 'tele')).status, 403);
  assert.equal((await h.call('PUT', '/api/security/screen', 'tele', { block: false, watermark: false })).status, 403, 'only an admin');

  assert.equal((await h.call('PUT', '/api/security/screen', 'admin', { block: false, watermark: true })).status, 200);
  assert.deepEqual((await h.call('GET', '/api/auth/me', 'tele')).data.screen, { block: false, watermark: true, alerts: true }, 'everyone follows the switch; alerts keep their setting');
  assert.equal(syncPolicy().screen_block, false, 'the Call Sync app follows it too');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'security.screen_block_off'`), 'switching it off is audited');
  assert.ok(!h.db.get(`SELECT 1 AS x FROM audit_log WHERE action LIKE 'security.watermark_%'`), 'an unchanged switch writes nothing');

  await h.call('PUT', '/api/security/screen', 'admin', { block: true, watermark: false });
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'security.watermark_off'`));
  await h.call('PUT', '/api/security/screen', 'admin', { block: true, watermark: true });
  assert.equal(syncPolicy().screen_block, true);
});

test('the device of a sign-in is named in plain words', async () => {
  const { clientLabel } = await import('../server/services/logins.ts');
  assert.equal(clientLabel(CHROME_WINDOWS), 'Website · Chrome on Windows');
  assert.equal(clientLabel(ANDROID_APP), 'Android app · Android 14');
  assert.equal(clientLabel(undefined), 'Website · unknown browser');
});

test('login history shows every person\'s sign-ins and failures with where and what device, to admins only, and never a password', async () => {
  const wrong = 'Wrong-password-9876';
  const res = await fetch(`${h.base}/api/auth/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'User-Agent': CHROME_WINDOWS }, body: JSON.stringify({ email: 'tele@test.local', password: wrong }),
  });
  assert.equal(res.status, 401);

  assert.equal((await h.call('GET', '/api/security/logins', 'tele')).status, 403, 'admins only');
  const all = (await h.call('GET', `/api/security/logins?user=${h.ids.tele}`, 'admin')).data;
  const failed = all.rows.find((r: any) => r.kind === 'failed');
  assert.ok(failed, JSON.stringify(all.rows));
  assert.equal(failed.name, 'tele', 'a failure is matched to the person by the email typed');
  assert.equal(failed.where, 'Website');
  assert.equal(failed.device, 'Chrome on Windows');
  assert.ok(all.rows.some((r: any) => r.kind === 'success' && r.name === 'tele'), 'the sign-in itself is listed');
  assert.ok(!JSON.stringify(all).includes(wrong), 'the password typed is never stored or shown');

  const person = all.people.find((p: any) => p.id === h.ids.tele);
  assert.ok(person.logins_30d >= 1 && person.failed_30d >= 1 && person.last_login);

  const onlyFailed = (await h.call('GET', '/api/security/logins?kind=failed', 'admin')).data.rows;
  assert.ok(onlyFailed.length >= 1 && onlyFailed.every((r: any) => r.kind === 'failed'));

  await h.call('POST', '/api/auth/logout', 'tele');
  const after = (await h.call('GET', `/api/security/logins?user=${h.ids.tele}&kind=signout`, 'admin')).data.rows;
  assert.equal(after.length, 1, 'signing out is listed');
});

test('a screenshot in the Android app alerts every admin with who, phone and screen, once per burst, and only while alerts are on', async () => {
  await h.addUser('rep', 'telecaller'); // tele signed out in the test before
  const report = () => fetch(`${h.base}/api/security/screen-capture`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'User-Agent': ANDROID_APP, cookie: h.cookie('rep') },
    body: JSON.stringify({ kind: 'screenshot', screen: '/leads/42' }),
  }).then((r) => r.json());

  assert.deepEqual(await report(), { recorded: true });
  assert.equal((await report()).recorded, false, 'a burst of screenshots is one alert');

  const rows = (await h.call('GET', '/api/security/captures', 'admin')).data.rows;
  assert.equal(rows[0].name, 'rep');
  assert.equal(rows[0].kind, 'screenshot');
  assert.equal(rows[0].where, 'Android app');
  assert.equal(rows[0].device, 'Android 14');
  assert.equal(rows[0].screen, '/leads/42');
  assert.equal((await h.call('GET', '/api/security/captures', 'rep')).status, 403, 'admins only');
  assert.ok(h.db.get(`SELECT 1 AS x FROM notifications WHERE user_id = ? AND title = 'Security alert: Screenshot or screen recording'`, h.ids.admin), 'the admin is notified');
  assert.ok(h.db.get(`SELECT 1 AS x FROM activity_flags WHERE rule = 'screen_capture' AND user_id = ?`, h.ids.rep), 'and it is listed in Security alerts');

  h.db.run(`DELETE FROM audit_log WHERE action = 'security.screenshot'`); // past the 30-second window
  await h.call('PUT', '/api/security/screen', 'admin', { block: true, watermark: true, alerts: false });
  assert.deepEqual(await report(), { recorded: false, reason: 'alerts are switched off' });
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'security.capture_alerts_off'`), 'switching alerts off is audited');
  await h.call('PUT', '/api/security/screen', 'admin', { block: true, watermark: true, alerts: true });
});
