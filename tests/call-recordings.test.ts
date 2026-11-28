// Call recordings from company phones: filed on the lead that was called, private, never stored twice.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('recordings');
let h: Harness;
let rec: typeof import('../server/services/recordings.ts');
let leadId = 0;
let token = '';
const PASSWORD = 'Str0ng-test-password';
const device = { key: 'install-1234-abcd', name: 'Sales phone 1', manufacturer: 'samsung', model: 'SM-A356E', android_version: '15', app_version: '1.0' };
const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex');

const phone = (method: string, path: string, body?: unknown, auth = token, raw?: Buffer) =>
  fetch(`${h.base}/api/call-sync${path}`, {
    method,
    headers: { ...(raw ? { 'Content-Type': 'audio/mp4' } : { 'Content-Type': 'application/json' }), ...(auth ? { Authorization: `Bearer ${auth}` } : {}) },
    body: raw ? new Uint8Array(raw) : body === undefined ? undefined : JSON.stringify(body),
  }).then(async (r) => ({ status: r.status, data: await r.json().catch(() => ({})) }));

const upload = (data: Buffer, startedAt: string, extra: Record<string, string> = {}) =>
  phone('POST', `/recordings?${new URLSearchParams({ sha256: sha(data), started_at: startedAt, duration_seconds: '125', filename: 'Call recording Zoya.m4a', ...extra })}`, undefined, token, data);

before(async () => {
  h = await startHarness(dir);
  rec = await import('../server/services/recordings.ts');
  await h.addUser('seller', 'telecaller');
  await h.addUser('other', 'telecaller');
  leadId = h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Zoya Test', '+919000077777', 'Meta Ads', ?)`, h.ids.seller).id;
});
after(() => h.stop());

test('the phone signs in with the CRM login and keeps only a token', async () => {
  assert.equal((await phone('POST', '/login', { email: 'seller@test.local', password: 'wrong-password-123', device }, '')).status, 401);
  const ok = await phone('POST', '/login', { email: 'seller@test.local', password: PASSWORD, device }, '');
  assert.equal(ok.status, 200);
  token = ok.data.token;
  assert.equal(ok.data.user.id, h.ids.seller);
  assert.ok(!JSON.stringify(h.db.all('SELECT * FROM call_devices')).includes(token), 'only a hash of the token is stored');
  assert.equal((await phone('GET', '/status', undefined, 'not-a-token')).status, 401);
  assert.equal((await phone('GET', '/status')).data.user.name, 'seller');
});

test('a recording of a call made from the Call button is filed on that lead', async () => {
  assert.equal((await h.call('POST', `/api/dialer/start/${leadId}`, 'seller')).status, 201);
  const now = new Date().toISOString();
  assert.equal((await phone('POST', '/recordings/check', { sha256: 'a'.repeat(64), started_at: now, number: '090000 77777' })).data.status, 'wanted');

  const audio = rec.sampleRecording(2);
  assert.equal((await phone('POST', `/recordings?${new URLSearchParams({ sha256: 'b'.repeat(64), started_at: now })}`, undefined, token, audio)).status, 400, 'a damaged upload is refused');
  assert.equal((await upload(Buffer.from('this is not audio at all, just text'), now)).status, 415);
  const saved = await upload(audio, now);
  assert.equal(saved.status, 201);
  const row = h.db.get('SELECT * FROM call_recordings WHERE id = ?', saved.data.id);
  assert.equal(row.lead_id, leadId);
  assert.equal(row.user_id, h.ids.seller);
  assert.equal(row.mime, 'audio/wav');
  assert.equal(h.db.get('SELECT duration_seconds, synced_duration FROM calls WHERE id = ?', row.call_id).synced_duration, 1, 'the real call length replaces the estimate');

  const again = await upload(audio, now);
  assert.deepEqual([again.status, again.data.duplicate, again.data.id], [200, true, saved.data.id], 'the same file is never stored twice');
  assert.equal((await phone('POST', '/recordings/check', { sha256: sha(audio), started_at: now })).data.status, 'duplicate');

  const lead = (await h.call('GET', `/api/leads/${leadId}`, 'seller')).data;
  assert.equal(lead.calls[0].recording_id, saved.data.id);
});

test('personal calls are never taken: no Call button tap, or a different number', async () => {
  const later = new Date(Date.now() + 60 * 60_000).toISOString();
  assert.equal((await phone('POST', '/recordings/check', { sha256: 'c'.repeat(64), started_at: later })).data.status, 'not_needed');
  const now = new Date().toISOString();
  assert.equal((await phone('POST', '/recordings/check', { sha256: 'd'.repeat(64), started_at: now, number: '+919811122233' })).data.status, 'not_needed');
  assert.equal((await upload(rec.sampleRecording(1), later)).status, 422);
  const log = await phone('POST', '/calls', { calls: [
    { started_at: later, duration_seconds: 40, number: '+919811122233', type: 'outgoing' },
    { started_at: now, duration_seconds: 0, number: '+919811122233', type: 'missed' },
  ] });
  assert.deepEqual(log.data, { received: 2, matched: 0 });
});

test('only people an admin allows can listen, only on their leads; seeking works, and every listen is logged', async () => {
  const id = h.db.get('SELECT id FROM call_recordings LIMIT 1').id;
  const listen = (who: string, range?: string, q = '') => fetch(`${h.base}/api/call-recordings/${id}/play${q}`, { headers: { cookie: h.cookie(who), ...(range ? { range } : {}) } });
  assert.equal((await listen('seller')).status, 403, 'nobody but admins can listen until an admin allows it');
  const allow = (who: string) => h.call('PUT', `/api/users/${h.ids[who]}/permissions`, 'admin', { allow: ['recording.listen'], deny: [], data_scope: '' });
  assert.equal((await allow('seller')).status, 200);
  assert.equal((await allow('other')).status, 200);
  assert.notEqual((await listen('other')).status, 200, 'permission to listen still covers only leads the person can see');
  const full = await listen('seller');
  assert.equal(full.status, 200);
  assert.equal(full.headers.get('content-type'), 'audio/wav');
  const part = await listen('admin', 'bytes=0-99');
  assert.equal(part.status, 206);
  assert.equal((await part.arrayBuffer()).byteLength, 100);
  assert.equal((await listen('seller', undefined, '?download=1')).status, 403, 'downloads need their own permission');
  assert.equal((await listen('admin', undefined, '?download=1')).status, 200);
  assert.ok(h.db.all(`SELECT 1 FROM audit_log WHERE action = 'recording.play'`).length >= 2);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'recording.download'`));
  assert.equal((await fetch(`${h.base}/api/call-recordings/${id}/play`)).status, 401, 'there is no public link');
});

test('the file on disk is encrypted', async () => {
  const { readdirSync, readFileSync } = await import('node:fs');
  const { join } = await import('node:path');
  const row = h.db.get('SELECT storage_name FROM call_recordings LIMIT 1');
  const stored = readFileSync(join(dir, 'recordings', row.storage_name));
  assert.ok(!stored.subarray(0, 64).toString('latin1').includes('RIFF'));
  assert.ok(readdirSync(join(dir, 'recordings')).length);
});

test('an admin can switch a phone off, and old recordings are deleted after the retention period', async () => {
  const devices = (await h.call('GET', '/api/call-devices', 'admin')).data;
  assert.equal(devices.devices[0].uploads, 1);
  assert.equal((await h.call('GET', '/api/call-devices', 'seller')).status, 403);
  assert.equal((await h.call('POST', `/api/call-devices/${devices.devices[0].id}/disable`, 'admin')).status, 200);
  assert.equal((await phone('GET', '/status')).status, 401);

  h.db.run(`UPDATE call_recordings SET created_at = datetime('now', '-40 days')`);
  h.db.setSetting('recording_retention_days', 30);
  assert.equal(rec.purgeOldRecordings(), 1);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings').n, 0);
});
