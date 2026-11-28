// Call recordings from company phones: filed on the lead that was called, private, never stored twice.
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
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

// ---------- Version 2 of the server, version 1 of the phone app ----------
/** A valid recording that is never the same file twice (the built-in sample has only a few variants). */
const unique = () => {
  const wav = rec.sampleRecording(1);
  randomBytes(32).copy(wav, 44);
  return wav;
};
test('a switched-off phone cannot sign in again until an admin allows it', async () => {
  const refused = await phone('POST', '/login', { email: 'seller@test.local', password: PASSWORD, device }, '');
  assert.deepEqual([refused.status, refused.data.error], [403, 'This phone was switched off by an admin. Ask them to allow it again.']);
  const id = h.db.get('SELECT id FROM call_devices LIMIT 1').id;
  assert.equal((await h.call('POST', `/api/call-devices/${id}/enable`, 'seller')).status, 403);
  assert.equal((await h.call('POST', `/api/call-devices/${id}/enable`, 'admin')).status, 200);
  const ok = await phone('POST', '/login', { email: 'seller@test.local', password: PASSWORD, device }, '');
  assert.equal(ok.status, 200);
  assert.deepEqual(Object.keys(ok.data).sort(), ['expires_days', 'token', 'user'], 'a version 1 phone gets exactly the answer it knows');
  token = ok.data.token;
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_devices').n, 1, 'the same phone, not a second one');
});

test('a version 1 phone keeps working after the update, with the answers it knows', async () => {
  // The server starts in "CRM calls only", which is what version 1 always did.
  assert.equal(h.db.getSetting('call_sync_policy', null), null);
  // The salesperson saves the result of the first call, then taps Call on another lead.
  assert.equal((await h.call('POST', `/api/leads/${leadId}/call`, 'seller', { disposition: 'Connected' })).status, 200);
  const second = h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Yusuf Test', '+919000088888', 'Website', ?)`, h.ids.seller).id;
  assert.equal((await h.call('POST', `/api/dialer/start/${second}`, 'seller')).status, 201);
  const now = new Date().toISOString();
  const log = { calls: [{ started_at: now, duration_seconds: 95, number: '+91 90000 88888', type: 'outgoing' }] };
  assert.deepEqual((await phone('POST', '/calls', log)).data, { received: 1, matched: 1 });
  assert.deepEqual((await phone('POST', '/calls', log)).data, { received: 1, matched: 1 }, 'sending the list again gives the same answer');
  // The Call-button call is now also kept as the phone's own record of it: once.
  const rows = h.db.all('SELECT * FROM phone_calls WHERE lead_id = ?', second);
  const button = h.db.get('SELECT * FROM calls WHERE lead_id = ?', second);
  assert.equal(rows.length, 1);
  assert.deepEqual([rows[0].call_id, rows[0].match_method, rows[0].origin, rows[0].user_id, rows[0].number], [button.id, 'crm_call', 'log', h.ids.seller, '+919000088888']);
  assert.deepEqual([button.duration_seconds, button.synced_duration, button.status], [95, 1, 'completed']);

  const audio = unique();
  const asked = await phone('POST', '/recordings/check', { sha256: sha(audio), started_at: now, number: '9000088888' });
  assert.deepEqual(asked.data, { status: 'wanted' });
  const saved = await upload(audio, now);
  assert.equal(saved.status, 201);
  assert.deepEqual(Object.keys(saved.data).sort(), ['duplicate', 'id']);
  const filed = h.db.get('SELECT * FROM call_recordings WHERE id = ?', saved.data.id);
  assert.deepEqual([filed.lead_id, filed.call_id, filed.phone_call_id], [second, button.id, rows[0].id]);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE lead_id = ?', second).n, 1);

  const status = (await phone('GET', '/status')).data;
  assert.deepEqual([status.user.name, status.uploaded_today, status.uploaded_total, status.device.name], ['seller', 1, 1, 'Sales phone 1']);
  // The old lead page and the new call history both show the call once, with its recording.
  assert.equal((await h.call('GET', `/api/leads/${second}`, 'seller')).data.calls[0].recording_id, saved.data.id);
  const history = (await h.call('GET', `/api/leads/${second}/calls`, 'seller')).data;
  assert.deepEqual(history.rows.map((c: any) => [c.key, c.call_id, c.status, c.duration_seconds, c.recording?.id, c.recording_status]), [[`p${rows[0].id}`, button.id, 'answered', 95, saved.data.id, 'uploaded']]);
  // A recording that the retention rule already deleted is not taken a second time, for example after the app is reinstalled.
  assert.equal(h.db.get('SELECT recording_status FROM phone_calls WHERE lead_id = ?', leadId).recording_status, 'deleted');
  const old = h.db.get('SELECT started_at FROM phone_calls WHERE lead_id = ?', leadId).started_at;
  assert.deepEqual((await phone('POST', '/recordings/check', { sha256: 'e'.repeat(64), started_at: `${old.replace(' ', 'T')}Z`, number: '9000077777' })).data, { status: 'not_needed' });
});

test('in "CRM calls only" mode nothing about other calls is kept, whatever the phone app version', async () => {
  const before = h.db.get('SELECT COUNT(*) n FROM phone_calls').n;
  const earlier = Date.now() - 5 * 3600_000;
  const out = await phone('POST', '/calls', { v: 2, calls: [
    { started_ms: earlier, duration_seconds: 300, number: '+919811122233', type: 'incoming' },
    { started_ms: earlier + 600_000, duration_seconds: 20, number: '+919811122233', type: 'outgoing' },
    { started_ms: earlier + 900_000, duration_seconds: 0, number: null, type: 'missed' },
  ] });
  assert.deepEqual([out.data.received, out.data.stored, out.data.ignored, out.data.matched], [3, 0, 3, 0]);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls').n, before);
  const audio = unique();
  const asked = await phone('POST', '/recordings/check', {
    v: 2, sha256: sha(audio), size: audio.length, started_ms: earlier + 2000, number: '+919811122233',
    call: { started_ms: earlier, type: 'incoming', number: '+919811122233', duration_seconds: 300 },
  });
  assert.deepEqual([asked.data.status, asked.data.reason, asked.data.phone_call_id], ['not_needed', 'This recording does not belong to a call made from the CRM.', null]);
  assert.equal((await phone('POST', `/recordings?${new URLSearchParams({ v: '2', sha256: sha(audio), started_ms: String(earlier + 2000) })}`, undefined, token, audio)).status, 422);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked').n, 0, 'nothing is parked either');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls').n, before);
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM phone_calls WHERE number LIKE '%9811122233%'`).n, 0);

  // A different call one minute after a Call-button call: a caller whose number is hidden. The phone names
  // that call and has no number to give. Its recording must not land on the Call-button call beside it.
  const tapped = h.db.get(`SELECT started_s, lead_id FROM phone_calls WHERE match_method = 'crm_call' AND recording_status = 'uploaded' ORDER BY id DESC LIMIT 1`);
  const onLead = () => h.db.get('SELECT COUNT(*) n FROM call_recordings WHERE lead_id = ?', tapped.lead_id).n;
  const filedBefore = onLead();
  for (const number of [null, '+919811122233']) {
    const stranger = { started_ms: tapped.started_s * 1000 + 60_000, type: 'incoming', number, duration_seconds: 40 };
    const other = unique();
    const near = await phone('POST', '/recordings/check', { v: 2, sha256: sha(other), size: other.length, started_ms: stranger.started_ms + 2000, duration_seconds: 40, call: stranger });
    assert.deepEqual([near.data.status, near.data.phone_call_id], ['not_needed', null], `a nearby call from ${number ?? 'a hidden number'}`);
    const sent = await phone('POST', `/recordings?${new URLSearchParams({
      v: '2', sha256: sha(other), started_ms: String(stranger.started_ms + 2000), duration_seconds: '40',
      call_started_ms: String(stranger.started_ms), call_type: 'incoming', call_number: number ?? '', call_duration: '40',
    })}`, undefined, token, other);
    assert.equal(sent.status, 422);
  }
  assert.equal(onLead(), filedBefore, 'nothing was added to the lead');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls').n, before);
});
