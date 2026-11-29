// Notification sounds: company settings, staff choices, uploads, private streaming and the fall-back on delete.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('sounds');
let h: Harness;
let wav: (seconds: number) => Buffer;

before(async () => {
  h = await startHarness(dir);
  await h.addUser('rep', 'telecaller');
  ({ sampleRecording: wav } = await import('../server/services/recordings.ts'));
  const { soundTypeFor } = await import('../shared/sounds.ts');
  assert.equal(soundTypeFor('new_lead', 'x'), 'new_lead');
});
after(() => h.stop());

async function upload(who: string, file: Buffer, name = 'Office bell') {
  const res = await fetch(`${h.base}/api/sounds/upload?name=${encodeURIComponent(name)}`, {
    method: 'POST', headers: { cookie: h.cookie(who), 'Content-Type': 'application/octet-stream' }, body: new Uint8Array(file),
  });
  return { status: res.status, data: await res.json().catch(() => ({})) };
}

const company = (over: Record<string, unknown> = {}) => ({ choices: {}, volume: 70, respect_quiet: true, staff_can_change: true, ...over });

test('company sounds default to the built-in set and 70% volume', async () => {
  const r = await h.call('GET', '/api/sounds', 'admin');
  assert.equal(r.status, 200);
  assert.equal(r.data.company.volume, 70);
  assert.equal(r.data.company.staff_can_change, true);
  assert.equal(r.data.effective.choices.new_lead, 'builtin:chime');
  assert.equal(r.data.effective.choices.other, 'builtin:ping');
  assert.equal(r.data.can_manage, true);
});

test('the admin saves company sounds and every change is written to the activity log', async () => {
  const r = await h.call('PUT', '/api/sounds/company', 'admin', company({ choices: { message: 'none', approval: 'builtin:glow' }, volume: 40 }));
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const rep = await h.call('GET', '/api/sounds', 'rep');
  assert.equal(rep.data.effective.choices.message, 'none');
  assert.equal(rep.data.effective.choices.approval, 'builtin:glow');
  assert.equal(rep.data.effective.volume, 40);
  const log = h.db.get(`SELECT detail FROM audit_log WHERE action = 'sounds.settings' ORDER BY id DESC LIMIT 1`);
  assert.match(log.detail, /message: none/);
  assert.match(log.detail, /volume 40%/);
});

test('bad choices are refused', async () => {
  assert.equal((await h.call('PUT', '/api/sounds/company', 'admin', company({ choices: { new_lead: 'builtin:nope' } }))).status, 400);
  assert.equal((await h.call('PUT', '/api/sounds/company', 'admin', company({ choices: { new_lead: 'upload:999' } }))).status, 400);
  assert.equal((await h.call('PUT', '/api/sounds/company', 'admin', company({ choices: { not_a_type: 'none' } }))).status, 400);
  assert.equal((await h.call('PUT', '/api/sounds/company', 'admin', company({ volume: 300 }))).status, 400);
});

test('a non-admin cannot change company sounds or upload', async () => {
  assert.equal((await h.call('PUT', '/api/sounds/company', 'rep', company({ volume: 10 }))).status, 403);
  assert.equal((await upload('rep', wav(2))).status, 403);
  assert.equal((await h.call('DELETE', '/api/sounds/files/1', 'rep')).status, 403);
  assert.equal((await h.call('GET', '/api/sounds', 'admin')).data.company.volume, 40);
});

test('staff choose their own sounds when allowed, and reset to the company default', async () => {
  await h.call('PUT', '/api/sounds/company', 'admin', company({ choices: { approval: 'builtin:glow' }, volume: 40 }));
  const r = await h.call('PUT', '/api/sounds/mine', 'rep', { volume: 90, choices: { new_lead: 'builtin:ping', reminder: 'none' } });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.effective.choices.new_lead, 'builtin:ping');
  assert.equal(r.data.effective.choices.reminder, 'none');
  assert.equal(r.data.effective.volume, 90);
  const reset = await h.call('POST', '/api/sounds/mine/reset', 'rep');
  assert.equal(reset.data.effective.choices.new_lead, 'builtin:chime');
  assert.equal(reset.data.effective.volume, 40);
});

test('when the admin locks the sounds, staff choices are refused and ignored, but volume and on/off still work', async () => {
  await h.call('PUT', '/api/sounds/mine', 'rep', { choices: { new_lead: 'builtin:ping' } });
  await h.call('PUT', '/api/sounds/company', 'admin', company({ staff_can_change: false, volume: 40 }));
  const refused = await h.call('PUT', '/api/sounds/mine', 'rep', { choices: { new_lead: 'builtin:bell' } });
  assert.equal(refused.status, 403);
  const now = await h.call('GET', '/api/sounds', 'rep');
  assert.equal(now.data.effective.choices.new_lead, 'builtin:chime', 'an earlier personal choice is ignored while locked');
  const volume = await h.call('PUT', '/api/sounds/mine', 'rep', { enabled: false, volume: 20 });
  assert.equal(volume.status, 200);
  assert.equal(volume.data.effective.enabled, false);
  assert.equal(volume.data.effective.volume, 20);
  await h.call('PUT', '/api/sounds/company', 'admin', company({ volume: 40 }));
  await h.call('POST', '/api/sounds/mine/reset', 'rep');
  await h.call('PUT', '/api/sounds/mine', 'rep', { enabled: true });
});

test('uploads that are not audio, are too big or too long are refused', async () => {
  const html = await upload('admin', Buffer.from('<html><script>alert(1)</script></html>'.repeat(20)), 'Fake');
  assert.equal(html.status, 415);
  const pdf = await upload('admin', Buffer.concat([Buffer.from('%PDF-1.4\n'), Buffer.alloc(500)]), 'Pdf');
  assert.equal(pdf.status, 415);
  const big = Buffer.concat([wav(1).subarray(0, 44), Buffer.alloc(1024 * 1024 + 10)]);
  assert.equal((await upload('admin', big, 'Huge')).status, 413);
  const long = await upload('admin', wav(8), 'Long');
  assert.equal(long.status, 413);
  assert.match(long.data.error, /5 seconds/);
  assert.equal((await upload('admin', Buffer.alloc(0), 'Empty')).status, 400);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM notification_sounds').n, 0);
});

let soundId = 0;
test('a real sound uploads, is stored privately and is listed', async () => {
  const r = await upload('admin', wav(2), 'Office bell');
  assert.equal(r.status, 201, JSON.stringify(r.data));
  soundId = r.data.id;
  assert.ok(Math.abs(r.data.duration_ms - 2000) < 50);
  const list = await h.call('GET', '/api/sounds', 'rep');
  assert.deepEqual(list.data.uploads.map((u: any) => u.name), ['Office bell']);
  const row = h.db.get('SELECT storage_name FROM notification_sounds WHERE id = ?', soundId);
  assert.ok(!JSON.stringify(list.data).includes(row.storage_name), 'the storage name is never sent to the browser');
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'sounds.upload' ORDER BY id DESC LIMIT 1`).detail, /Office bell/);
});

test('the stream needs a signed-in session and returns the audio', async () => {
  const anonymous = await fetch(`${h.base}/api/sounds/files/${soundId}`);
  assert.equal(anonymous.status, 401);
  const publicTry = await fetch(`${h.base}/public/sounds/${soundId}`);
  assert.ok(!(publicTry.headers.get('content-type') ?? '').startsWith('audio'), 'there is no public link to the sound');
  const signedIn = await fetch(`${h.base}/api/sounds/files/${soundId}`, { headers: { cookie: h.cookie('rep') } });
  assert.equal(signedIn.status, 200);
  assert.equal(signedIn.headers.get('content-type'), 'audio/wav');
  const bytes = Buffer.from(await signedIn.arrayBuffer());
  assert.equal(bytes.subarray(0, 4).toString('latin1'), 'RIFF');
});

test('an uploaded sound can be used, and deleting it falls back to the default', async () => {
  const use = await h.call('PUT', '/api/sounds/company', 'admin', company({ choices: { new_lead: `upload:${soundId}` }, volume: 40 }));
  assert.equal(use.status, 200, JSON.stringify(use.data));
  await h.call('PUT', '/api/sounds/mine', 'rep', { choices: { message: `upload:${soundId}` } });
  assert.equal((await h.call('GET', '/api/sounds', 'rep')).data.effective.choices.new_lead, `upload:${soundId}`);

  const del = await h.call('DELETE', `/api/sounds/files/${soundId}`, 'admin');
  assert.equal(del.status, 200);
  const after = await h.call('GET', '/api/sounds', 'rep');
  assert.equal(after.data.effective.choices.new_lead, 'builtin:chime');
  assert.equal(after.data.effective.choices.message, 'builtin:pop', 'a personal choice that was deleted falls back to the company default');
  assert.equal(after.data.uploads.length, 0);
  assert.equal((await fetch(`${h.base}/api/sounds/files/${soundId}`, { headers: { cookie: h.cookie('rep') } })).status, 404);
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'sounds.delete' ORDER BY id DESC LIMIT 1`).detail, /Office bell/);
});

test('each notification is labelled with the alert type that decides its sound', async () => {
  const repId = h.ids.rep;
  h.db.run(`INSERT INTO notifications(user_id, title, body, link, kind) VALUES(?, 'New WhatsApp message', '', '', 'message')`, repId);
  h.db.run(`INSERT INTO notifications(user_id, title, body, link, kind) VALUES(?, 'Approval needed', '', '', '')`, repId);
  h.db.run(`INSERT INTO notifications(user_id, title, body, link, kind) VALUES(?, 'Follow-up overdue: call', '', '', 'overdue')`, repId);
  h.db.run(`INSERT INTO notifications(user_id, title, body, link, kind) VALUES(?, 'Booking approved', '', '', '')`, repId);
  h.db.run(`INSERT INTO notifications(user_id, title, body, link, kind) VALUES(?, 'Lead has gone quiet', '', '', '')`, repId);
  const types = (await h.call('GET', '/api/notifications', 'rep')).data.notifications.map((n: any) => n.sound).reverse();
  assert.deepEqual(types, ['message', 'approval', 'reminder', 'success', 'other']);
});
