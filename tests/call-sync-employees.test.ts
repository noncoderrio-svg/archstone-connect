// Call sync is for employees only, with an admin's switch for recording upload, and the phone's recordings folders
// shown to admins (native app 2.0). Admins are never synced or recorded.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('call-sync-employees');
const PASSWORD = 'Str0ng-test-password';
let h: Harness;
let rec: any;
let n = 0;
const tok: Record<string, string> = {};
const dev: Record<string, number> = {};

const device = () => {
  n++;
  return { key: `native-install-${n}-abcdef`, android_id: `native-android-${n}`, name: `Phone ${n}`, manufacturer: 'Xiaomi', model: 'Redmi Note 13', android_version: '15', sdk_int: 35, app_version: '2.0-in-crm-app', app_version_code: 7 };
};
type Reply = { status: number; data: any };
const phone = (method: string, path: string, body?: unknown, auth = '', raw?: Buffer): Promise<Reply> =>
  fetch(`${h.base}/api/call-sync${path}`, {
    method,
    headers: { ...(raw ? { 'Content-Type': 'audio/wav' } : { 'Content-Type': 'application/json' }), ...(auth ? { Authorization: `Bearer ${auth}` } : {}) },
    body: raw ? new Uint8Array(raw) : body === undefined ? undefined : JSON.stringify(body),
  }).then(async (r) => ({ status: r.status, data: await r.json().catch(() => ({})) }));
const login = (who: string) => phone('POST', '/login', { email: who === 'admin' ? 'owner@test.local' : `${who}@test.local`, password: PASSWORD, v: 2, device: device() });
const unique = () => {
  const wav = rec.sampleRecording(1);
  randomBytes(32).copy(wav, 44);
  return wav as Buffer;
};
const settings = (who: string, body: Record<string, unknown>) => h.call('PUT', '/api/call-settings', who, body);

before(async () => {
  h = await startHarness(dir);
  rec = await import('../server/services/recordings.ts');
  await h.addUser('seller', 'telecaller');
  await h.addUser('promoted', 'telecaller');
  await h.addUser('boss', 'closing_manager');
  for (const who of ['seller', 'promoted']) {
    const r = await login(who);
    assert.equal(r.status, 200, JSON.stringify(r.data));
    tok[who] = r.data.token;
    dev[who] = r.data.device.id;
  }
  // Every call is synced, so a call from an unknown number is kept and its recording is wanted.
  assert.equal((await settings('admin', { scope: 'all' })).status, 200);
});
after(() => h.stop());

test('an admin cannot sign in to call sync, with a password or with a code from the CRM app, and it is on record', async () => {
  const r = await login('admin');
  assert.equal(r.status, 403);
  assert.equal(r.data.error, 'Call sync is for employees; admins are not tracked.');
  assert.ok(!r.data.token);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_devices WHERE user_id = ?', h.ids.admin).n, 0, 'no phone is registered for the admin');
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'callsync.login_refused' AND entity_id = ? AND detail LIKE '%admins are not tracked%'`, String(h.ids.admin)));

  const code = await h.call('POST', '/api/mobile-app/call-sync-code', 'admin', {});
  assert.equal(code.status, 403);
  assert.match(code.data.error, /admins are not tracked/);

  // A wrong password still says only "incorrect": nothing about the account is told before the password is right.
  const wrong = await phone('POST', '/login', { email: 'owner@test.local', password: 'not-the-password', v: 2, device: device() });
  assert.equal(wrong.status, 401);
  assert.doesNotMatch(wrong.data.error, /admin/i);
});

test('the app learns from /api/auth/me whether call sync applies to this person', async () => {
  const admin = (await h.call('GET', '/api/auth/me', 'admin')).data.callSync;
  assert.equal(admin.applies, false);
  assert.equal(admin.recordings_for_me, false);
  assert.equal(admin.reason, 'Call sync is for employees; admins are not tracked.');
  assert.equal(admin.notice, '', 'no monitoring notice for someone who is not monitored');

  const seller = (await h.call('GET', '/api/auth/me', 'seller')).data.callSync;
  assert.equal(seller.applies, true);
  assert.equal(seller.reason, '');
  assert.equal(seller.scope, 'all');
  assert.equal(seller.recordings_enabled, true);
  assert.equal(seller.recordings_for_me, true);
  assert.match(seller.notice, /company phone/);
  assert.equal(typeof seller.policy_version, 'number');
});

test('a person made admin later is signed out of call sync, and calls that fall to an admin are never stored', async () => {
  const before = await phone('GET', '/status', undefined, tok.promoted);
  assert.equal(before.status, 200);
  h.db.run(`UPDATE users SET role = 'admin' WHERE id = ?`, h.ids.promoted);
  try {
    const after = await phone('POST', '/calls', { v: 2, calls: [{ started_ms: Date.now() - 60_000, type: 'outgoing', number: '9876500001', duration_seconds: 40 }] }, tok.promoted);
    assert.equal(after.status, 401);
    assert.equal(after.data.error, 'Call sync is for employees; admins are not tracked.');
    assert.equal(h.db.get('SELECT status FROM call_devices WHERE id = ?', dev.promoted).status, 'signed_out');
    assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE user_id = ?', h.ids.promoted).n, 0);

    // The policy check skips admins too, whatever path a call takes.
    const { policyAllowsRecording, syncPolicy } = await import('../server/services/phoneCalls.ts');
    assert.equal(policyAllowsRecording({ type: 'outgoing', user_id: h.ids.promoted }, syncPolicy()), 'Call sync is for employees; admins are not tracked.');
    assert.equal(policyAllowsRecording({ type: 'outgoing', user_id: h.ids.seller }, syncPolicy()), '');
  } finally {
    h.db.run(`UPDATE users SET role = 'telecaller' WHERE id = ?`, h.ids.promoted);
  }
});

test('"Call recording upload": only an admin switches it, it is audited, and when off calls sync but no recording is taken', async () => {
  const shown = (await h.call('GET', '/api/call-settings', 'admin')).data;
  assert.equal(shown.policy.recordings_enabled, true, 'on by default: deploying changes nothing');
  assert.equal(shown.can_switch_recordings, true);

  // A manager who may change settings still cannot turn this one.
  assert.equal((await h.call('PUT', `/api/users/${h.ids.boss}/permissions`, 'admin', { allow: ['settings.manage'], deny: [], data_scope: '' })).status, 200);
  assert.equal((await h.call('GET', '/api/call-settings', 'boss')).data.can_switch_recordings, false);
  const refused = await settings('boss', { recordings_enabled: false });
  assert.equal(refused.status, 403);
  assert.match(refused.data.error, /Only an admin/);
  assert.equal((await settings('boss', { recordings_enabled: true, sync_interval_minutes: 30 })).status, 200, 'sending the unchanged value with other changes is fine');

  const version = (await h.call('GET', '/api/call-settings', 'admin')).data.policy.version;
  const off = await settings('admin', { recordings_enabled: false });
  assert.equal(off.status, 200);
  assert.equal(off.data.policy.recordings_enabled, false);
  assert.ok(off.data.policy.version > version, 'phones pick the change up at their next sync');
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'callsync.recordings_off' AND actor_id = ?`, h.ids.admin));
  assert.equal((await phone('GET', '/policy', undefined, tok.seller)).data.policy.recordings_enabled, false, 'the phone sees the switch');
  const me = (await h.call('GET', '/api/auth/me', 'seller')).data.callSync;
  assert.equal(me.applies, true, 'calls still sync');
  assert.equal(me.recordings_for_me, false);
  assert.equal(me.recordings_reason, 'Recording upload is switched off by an admin.');

  // Calls still sync.
  const started = Date.now() - 10 * 60_000;
  const call = { started_ms: started, type: 'outgoing', number: '9876500002', duration_seconds: 65 };
  const synced = await phone('POST', '/calls', { v: 2, calls: [call] }, tok.seller);
  assert.equal(synced.status, 200, JSON.stringify(synced.data));
  assert.equal(synced.data.stored, 1);

  // Recordings are not wanted, test files included, and an upload is refused with the reason.
  const audio = unique();
  const sha = rec.fingerprint(audio);
  const checked = await phone('POST', '/recordings/check', { v: 2, sha256: sha, size: audio.length, started_ms: started + 2000, duration_seconds: 65, number: call.number, call }, tok.seller);
  assert.equal(checked.data.status, 'not_needed');
  assert.equal(checked.data.reason, 'Recording upload is switched off by an admin.');
  const test = await phone('POST', '/recordings/check', { v: 2, sha256: sha, size: audio.length, test: true }, tok.seller);
  assert.equal(test.data.status, 'not_needed');
  const meta = new URLSearchParams({ v: '2', sha256: sha, started_ms: String(started + 2000), duration_seconds: '65', call_started_ms: String(started), call_type: 'outgoing', call_number: call.number, call_duration: '65' });
  const up = await phone('POST', `/recordings?${meta}`, undefined, tok.seller, audio);
  assert.equal(up.status, 422);
  assert.equal(up.data.error, 'Recording upload is switched off by an admin.');
  const testUp = await phone('POST', `/recordings?${new URLSearchParams({ v: '2', sha256: sha, started_ms: String(Date.now()), test: '1' })}`, undefined, tok.seller, audio);
  assert.equal(testUp.status, 422);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings WHERE file_hash = ?', sha).n + h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE file_hash = ?', sha).n, 0);

  // Back on: the same recording is wanted and uploads.
  assert.equal((await settings('admin', { recordings_enabled: true })).status, 200);
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'callsync.recordings_on' AND actor_id = ?`, h.ids.admin));
  const again = await phone('POST', '/recordings/check', { v: 2, sha256: sha, size: audio.length, started_ms: started + 2000, duration_seconds: 65, number: call.number, call }, tok.seller);
  assert.equal(again.data.status, 'wanted', JSON.stringify(again.data));
  const ok = await phone('POST', `/recordings?${meta}`, undefined, tok.seller, audio);
  assert.equal(ok.status, 201, JSON.stringify(ok.data));
});

test('the phone reports its recordings folders (auto or manual, newest file) and admins see them on the phone', async () => {
  const newest = Date.now() - 10 * 60_000;
  const beat = await phone('POST', '/heartbeat', {
    v: 2, trigger: 'periodic', recording_source: 'folder',
    folders: { paths: ['Internal storage/MIUI/sound_recorder/call_rec', 'SD card/Recordings/Call'], method: 'manual', last_new_file_ms: newest },
  }, tok.seller);
  assert.equal(beat.status, 200, JSON.stringify(beat.data));

  const d = (await h.call('GET', `/api/call-devices/${dev.seller}`, 'admin')).data.device;
  assert.equal(d.recording_folder, 'Internal storage/MIUI/sound_recorder/call_rec | SD card/Recordings/Call');
  assert.deepEqual(d.recording_folders.paths, ['Internal storage/MIUI/sound_recorder/call_rec', 'SD card/Recordings/Call']);
  assert.equal(d.recording_folders.method, 'manual');
  assert.ok(d.recording_folders.last_new_file_at);
  assert.equal(d.recording_folders.stale, false);

  // Nothing new for 3 days: shown as stale, so the admin asks whether the phone's recorder is on.
  await phone('POST', '/heartbeat', { v: 2, folders: { paths: ['Recordings/Call'], method: 'auto', last_new_file_ms: Date.now() - 3 * 86_400_000 } }, tok.seller);
  const stale = (await h.call('GET', `/api/call-devices/${dev.seller}`, 'admin')).data.device.recording_folders;
  assert.equal(stale.method, 'auto');
  assert.equal(stale.stale, true);
  // A wrong clock is not shown as a new file.
  await phone('POST', '/heartbeat', { v: 2, folders: { paths: ['Recordings/Call'], method: 'auto', last_new_file_ms: Date.now() + 10 * 86_400_000 } }, tok.seller);
  assert.equal((await h.call('GET', `/api/call-devices/${dev.seller}`, 'admin')).data.device.recording_folders.last_new_file_at, null);

  // Too many folders, or a bad method, are refused as a whole.
  assert.equal((await phone('POST', '/heartbeat', { v: 2, folders: { paths: ['a', 'b', 'c', 'd', 'e'], method: 'auto' } }, tok.seller)).status, 400);
  assert.equal((await phone('POST', '/heartbeat', { v: 2, folders: { paths: ['a'], method: 'guess' } }, tok.seller)).status, 400);

  // The set-up report sent to the admin carries the folders as one more check line.
  const report = await phone('POST', '/compat', {
    v: 2, manufacturer: 'Xiaomi', model: 'Redmi Note 13', recording_source: 'folder',
    checks: [{ key: 'call_log_permission', ok: true, detail: '' }],
    folders: { paths: ['Recordings/Call'], method: 'auto', last_new_file_ms: newest },
  }, tok.seller);
  assert.equal(report.status, 200, JSON.stringify(report.data));
  const shown = (await h.call('GET', `/api/call-devices/${dev.seller}/reports`, 'admin')).data.reports[0];
  assert.equal(shown.recording_folder, 'Recordings/Call');
  const line = shown.checks.find((c: any) => c.key === 'recordings_folder');
  assert.equal(line.ok, true);
  assert.match(line.detail, /^Found automatically: Recordings\/Call · newest file /);

  // Not for the employees themselves: a telecaller has no phone list.
  assert.equal((await h.call('GET', `/api/call-devices/${dev.seller}`, 'seller')).status, 403);
});
