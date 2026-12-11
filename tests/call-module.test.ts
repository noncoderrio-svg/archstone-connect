// Call module version 2: every call on a company phone, matched to a lead by number, with a review
// queue for the ones the system cannot place, device health, and who is allowed to see and hear what.
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('callmodule');
let h: Harness;
let rec: typeof import('../server/services/recordings.ts');
let pc: typeof import('../server/services/phoneCalls.ts');

const PASSWORD = 'Str0ng-test-password';
const NOW = Math.floor(Date.now() / 1000) * 1000;
const ago = (minutes: number) => NOW - minutes * 60_000;
const RANGE = `from=${encodeURIComponent(new Date(NOW - 3 * 86_400_000).toISOString())}&to=${encodeURIComponent(new Date(NOW + 86_400_000).toISOString())}`;
const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex');

// Numbers used below. Leads are stored the CRM's way; the phone sends them however its call list holds them.
const A = '+919000011111';
const B = '+919000022222';
const C = '+919000033333';
const ALT = '9811100001';
const UNKNOWN1 = '9822200001';
const UNKNOWN2 = '9833300001';
const LATE = '9844400001';

const lead: Record<string, number> = {};
const tok: Record<string, string> = {};
const dev: Record<string, number> = {};

type Reply = { status: number; data: any };
const phone = (method: string, path: string, body?: unknown, auth = tok.seller, raw?: Buffer): Promise<Reply> =>
  fetch(`${h.base}/api/call-sync${path}`, {
    method,
    headers: { ...(raw ? { 'Content-Type': 'audio/mp4' } : { 'Content-Type': 'application/json' }), ...(auth ? { Authorization: `Bearer ${auth}` } : {}) },
    body: raw ? new Uint8Array(raw) : body === undefined ? undefined : JSON.stringify(body),
  }).then(async (r) => ({ status: r.status, data: await r.json().catch(() => ({})) }));

const device = (n: number) => ({
  key: `install-${n}-abcdef`, android_id: `android-id-${n}`, name: `Sales phone ${n}`, manufacturer: 'samsung', model: 'SM-A356E', android_version: '15', sdk_int: 35,
  app_version: '2.0', app_version_code: 2, dialer_package: 'com.samsung.android.dialer', dialer_label: 'Phone',
});
const signIn = (who: string, n: number, extra: Record<string, unknown> = {}) =>
  phone('POST', '/login', { email: `${who}@test.local`, password: PASSWORD, v: 2, device: { ...device(n), ...extra } }, '');

const sync = (calls: unknown[], auth = tok.seller) => phone('POST', '/calls', { v: 2, calls }, auth);
const aCall = (startedMs: number, type: string, number: string | null, duration = 0) => ({ started_ms: startedMs, type, number, duration_seconds: duration });
const row = (startedMs: number, number?: string) =>
  h.db.get(`SELECT * FROM phone_calls WHERE started_s = ? ${number === undefined ? '' : 'AND number_raw = ?'}`, ...[Math.floor(startedMs / 1000), ...(number === undefined ? [] : [number])]);

/** Asks whether a recording is wanted, the way the phone does once it has paired the file with a call. */
const check = (audio: Buffer, call: { started_ms: number; type: string; number: string | null; duration_seconds: number }, auth = tok.seller, extra: Record<string, unknown> = {}) =>
  phone('POST', '/recordings/check', { v: 2, sha256: sha(audio), size: audio.length, started_ms: call.started_ms + 2000, duration_seconds: call.duration_seconds, number: call.number, call, ...extra }, auth);
const upload = (audio: Buffer, call: { started_ms: number; type: string; number: string | null; duration_seconds: number }, auth = tok.seller, extra: Record<string, string> = {}) =>
  phone('POST', `/recordings?${new URLSearchParams({
    v: '2', sha256: sha(audio), started_ms: String(call.started_ms + 2000), duration_seconds: String(call.duration_seconds), filename: 'Call recording.m4a',
    call_started_ms: String(call.started_ms), call_type: call.type, call_number: call.number ?? '', call_duration: String(call.duration_seconds), ...extra,
  })}`, undefined, auth, audio);

const web = (method: string, path: string, who: string, body?: unknown) => h.call(method, `/api${path}`, who, body);
const play = (path: string, who: string) => fetch(`${h.base}/api${path}`, { headers: who ? { cookie: h.cookie(who) } : {} });
const allow = async (who: string, actions: string[]) =>
  assert.equal((await web('PUT', `/users/${h.ids[who]}/permissions`, 'admin', { allow: actions, deny: [], data_scope: '' })).status, 200);

before(async () => {
  h = await startHarness(dir);
  rec = await import('../server/services/recordings.ts');
  pc = await import('../server/services/phoneCalls.ts');
  await h.addUser('mgr', 'closing_manager');
  await h.addUser('seller', 'telecaller');
  await h.addUser('seller2', 'telecaller');
  await h.addUser('mgr2', 'closing_manager');
  await h.addUser('outsider', 'telecaller');
  await h.addUser('counter', 'telecaller');
  // Two teams: mgr leads seller and seller2; mgr2 leads outsider and counter.
  for (const who of ['seller', 'seller2']) h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.mgr, h.ids[who]);
  for (const who of ['outsider', 'counter']) h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.mgr2, h.ids[who]);
  const add = (name: string, number: string, owner: string) => h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES(?, ?, 'Meta Ads', ?)`, name, number, h.ids[owner]).id;
  lead.A = add('Asha Buyer', A, 'seller');
  lead.B = add('Bina Buyer', B, 'seller2');
  lead.C = add('Chirag Other', C, 'outsider');
});
after(() => h.stop());

test('phone numbers are brought to one form, whatever the call list holds', () => {
  const n = pc.normaliseCallNumber;
  // 1. Nothing, too short, or Android's value for a hidden caller.
  for (const hidden of ['', null, '-1', '-2', '12345']) assert.deepEqual(n(hidden), { number: '', usable: false, hidden: true });
  assert.equal(n('0091 90000 11111').number, A, 'rule 2: 00 is the international prefix');
  assert.equal(n('+91 090000 11111').number, A, 'rule 3: +91 with a trunk zero');
  assert.equal(n('90000 11111').number, A, 'rule 4: ten digits');
  assert.equal(n('090000-11111').number, A, 'rule 5: leading zero, with a dash');
  assert.equal(n('919000011111').number, A, 'rule 6: 91 without the plus');
  assert.equal(n('+91-90000-11111').number, A, 'spaces, dashes and the plus make no difference');
  assert.deepEqual(n('022 2345 6789'), { number: '+912223456789', usable: true, hidden: false }, 'rule 7: a landline with its STD code');
  assert.deepEqual(n('+44 20 7946 0958'), { number: '+442079460958', usable: true, hidden: false }, 'rule 8: other countries are kept');
  assert.deepEqual(n('23456789'), { number: '23456789', usable: false, hidden: false }, 'rule 9: kept to read, but not matched');
});

test('the Calls dashboard permission goes to the roles that manage a team, and nobody else', async () => {
  const { PERMISSIONS, ADDED_ACTIONS, ACTIONS } = await import('../shared/domain.ts');
  assert.ok(ACTIONS.includes('calls.monitor'));
  for (const role of ['site_head', 'sourcing_manager', 'closing_manager'] as const) assert.ok(PERMISSIONS[role].includes('calls.monitor'), role);
  for (const role of ['telecaller', 'payment_followup'] as const) assert.ok(!PERMISSIONS[role].includes('calls.monitor'), role);
  assert.ok(ADDED_ACTIONS.some((a) => a.version === 6 && a.actions.includes('calls.monitor')), 'saved role sets get it once');

  // A company that saved its own role sets before this version: managers get the dashboard once, telecallers do not.
  const { addNewPermissions } = await import('../server/migrations.ts');
  assert.equal(h.db.getSetting('role_permissions', null), null);
  h.db.setSetting('permissions_version', 5);
  h.db.setSetting('role_permissions', { closing_manager: ['lead.create'], site_head: ['lead.create'], telecaller: ['lead.create'] });
  addNewPermissions();
  const saved = h.db.getSetting('role_permissions', {} as Record<string, string[]>);
  assert.deepEqual([saved.closing_manager.sort(), saved.site_head.sort(), saved.telecaller], [['calls.monitor', 'lead.create'], ['calls.monitor', 'lead.create'], ['lead.create']]);
  assert.equal(h.db.getSetting('permissions_version', 0), Math.max(...ADDED_ACTIONS.map((a) => a.version)));
  // An admin who then takes it away keeps that choice.
  h.db.setSetting('role_permissions', { closing_manager: ['lead.create'] });
  addNewPermissions();
  assert.deepEqual(h.db.getSetting('role_permissions', {} as Record<string, string[]>).closing_manager, ['lead.create']);
  assert.equal((await web('GET', `/call-monitor/overview?${RANGE}`, 'mgr')).status, 403);
  h.db.run(`DELETE FROM settings WHERE key = 'role_permissions'`);

  assert.equal((await web('GET', `/call-monitor/overview?${RANGE}`, 'mgr')).status, 200);
  assert.equal((await web('GET', `/call-monitor/overview?${RANGE}`, 'seller')).status, 403);
  // Listening stays admin-only until an admin switches it on.
  assert.ok(!PERMISSIONS.closing_manager.includes('recording.listen'));
});

test('a new phone signs in, starts in "CRM calls only", and an admin switches on all calls', async () => {
  const signed = await signIn('seller', 1);
  assert.equal(signed.status, 200);
  tok.seller = signed.data.token;
  dev.seller = signed.data.device.id;
  assert.deepEqual([signed.data.device.status, signed.data.device.compat_status], ['active', 'unknown']);
  assert.deepEqual([signed.data.policy.scope, signed.data.policy.version, signed.data.policy.upload_network, signed.data.policy.max_upload_mb], ['crm_only', 1, 'any', 60]);
  assert.match(signed.data.notice, /Calls you start from the CRM/);
  const stored = h.db.get('SELECT * FROM call_devices WHERE id = ?', dev.seller);
  assert.deepEqual([stored.phone_uid, stored.android_id, stored.sdk_int, stored.app_version_code], ['android-id-1', 'android-id-1', 35, 2]);
  assert.ok(stored.assigned_at && !stored.released_at);
  assert.ok(!JSON.stringify(stored).includes(tok.seller), 'only a hash of the token is stored');

  // In "CRM calls only" mode a call that was not started from a lead's Call button is not kept at all.
  const ignored = await sync([aCall(ago(400), 'incoming', A, 30), aCall(ago(399), 'outgoing', UNKNOWN1, 12)]);
  assert.deepEqual(ignored.data, { received: 2, stored: 0, duplicates: 0, matched: 0, ambiguous: 0, unmatched: 0, ignored: 2, last_call_ms: ago(399), policy_version: 1 });
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls').n, 0);

  // Only someone who may change settings can change the policy, and the values are checked.
  assert.equal((await web('PUT', '/call-settings', 'seller', { scope: 'all' })).status, 403);
  assert.equal((await web('PUT', '/call-settings', 'mgr', { scope: 'all' })).status, 403);
  assert.equal((await web('PUT', '/call-settings', 'admin', { max_upload_mb: 500 })).status, 400);
  assert.equal((await web('PUT', '/call-settings', 'admin', { scope: 'everything' })).status, 400);
  assert.equal((await web('PUT', '/call-settings', 'admin', { upload_hours: { start: 21, end: 6 } })).status, 400);
  assert.equal(h.db.getSetting('call_sync_policy_version', 1), 1, 'a refused save changes nothing');
  const saved = await web('PUT', '/call-settings', 'admin', { scope: 'all', upload_network: 'wifi_only', upload_hours: { start: 9, end: 21 }, offline_minutes: 90 });
  assert.equal(saved.status, 200);
  assert.deepEqual([saved.data.policy.scope, saved.data.policy.version, saved.data.policy.upload_network], ['all', 2, 'wifi_only']);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'callsync.scope_all'`), 'switching to all calls has its own audit line');
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'callsync.settings' ORDER BY id DESC`).detail, /scope/);

  const settings = (await web('GET', '/call-settings', 'admin')).data;
  assert.deepEqual([settings.devices.active, settings.devices.on_old_policy, settings.offline_minutes, settings.max_upload_mb_limit], [1, 1, 90, 60]);
  assert.match(settings.notice, /Every call on it/);
  // Saving the same values again is not a change, so phones are not told to reload.
  assert.equal((await web('PUT', '/call-settings', 'admin', { scope: 'all' })).data.policy.version, 2);

  const policy = await phone('GET', '/policy');
  assert.deepEqual([policy.data.policy.scope, policy.data.policy.version, policy.data.policy.upload_hours], ['all', 2, { start: 9, end: 21 }]);
  assert.match(policy.data.notice, /Every call on it/);
  assert.equal((await web('GET', '/call-settings', 'admin')).data.devices.on_old_policy, 0);
  assert.equal((await phone('GET', '/policy', undefined, 'not-a-token')).status, 401);
});

test('the phone reports its health, and the admin sees it', async () => {
  const beat = await phone('POST', '/heartbeat', {
    v: 2, trigger: 'periodic', app_version: '2.0', app_version_code: 2, android_version: '15', sdk_int: 35, battery_percent: 81, charging: true, network: 'wifi',
    dialer_package: 'com.samsung.android.dialer', dialer_label: 'Phone',
    permissions: { call_log: true, audio: true, notifications: false, battery_unrestricted: false, folder: false },
    recording_source: 'mediastore', recording_folder: 'Recordings/Call', queue: { calls: 3, pending: 4, failed: 2 },
    failures: [{ filename: 'Call recording X.m4a', error: 'No internet', attempts: 3 }], free_storage_mb: 5120, last_error: 'No internet', notice_ack: true,
  });
  assert.equal(beat.status, 200);
  assert.deepEqual([beat.data.ok, beat.data.user.name, beat.data.device.status, beat.data.policy.version, beat.data.app.update_required], [true, 'seller', 'active', 2, false]);
  assert.deepEqual(beat.data.today, { calls_synced: 0, recordings_uploaded: 0 });
  assert.ok(Math.abs(beat.data.server_time_ms - Date.now()) < 60_000);

  const seen = (await web('GET', '/call-devices', 'admin')).data.devices.find((d: any) => d.id === dev.seller);
  assert.deepEqual(
    [seen.user_name, seen.online, seen.battery_percent, seen.charging, seen.network, seen.queue_calls, seen.queue_pending, seen.queue_failed, seen.free_storage_mb, seen.last_error, seen.policy_current],
    ['seller', true, 81, true, 'wifi', 3, 4, 2, 5120, 'No internet', true],
  );
  assert.deepEqual(seen.permissions, { call_log: true, audio: true, notifications: false, battery_unrestricted: false, folder: false });
  assert.deepEqual(seen.last_failures, [{ filename: 'Call recording X.m4a', error: 'No internet', attempts: 3 }]);
  assert.deepEqual([seen.recording_source, seen.recording_folder, seen.dialer_label], ['mediastore', 'Recordings/Call', 'Phone']);
  assert.ok(seen.notice_ack_at, 'the employee tapped "I understand"');

  // The dashboard adds up what the phones last reported.
  const cards = (await web('GET', `/call-monitor/overview?${RANGE}`, 'admin')).data.cards;
  assert.deepEqual([cards.uploads_pending, cards.uploads_failed, cards.devices_total, cards.devices_offline], [4, 2, 1, 0]);

  // An admin can require a newer app; the phone is told, and call lists keep syncing.
  assert.equal((await web('PUT', '/call-settings', 'admin', { min_app_version_code: 5 })).status, 200);
  assert.equal((await phone('POST', '/heartbeat', { v: 2 })).data.app.update_required, true);
  assert.equal((await web('PUT', '/call-settings', 'admin', { min_app_version_code: 0 })).status, 200);
  assert.equal((await phone('POST', '/heartbeat', { v: 2, battery_percent: 400 })).status, 400);
});

test('every kind of call is stored once, and sending the same list again changes nothing', async () => {
  const batch = [aCall(ago(300), 'incoming', A, 120), aCall(ago(290), 'outgoing', A, 0), aCall(ago(280), 'missed', A, 0), aCall(ago(270), 'rejected', A, 0)];
  const first = await sync(batch);
  assert.deepEqual(
    [first.data.received, first.data.stored, first.data.duplicates, first.data.matched, first.data.ambiguous, first.data.unmatched, first.data.ignored],
    [4, 4, 0, 4, 0, 0, 0],
  );
  assert.equal(first.data.last_call_ms, ago(270));
  const again = await sync(batch);
  assert.deepEqual([again.data.stored, again.data.duplicates], [0, 4]);
  // A version 1 phone sends the time as text and no version number. It is the same call, and gets the old answer.
  const old = await phone('POST', '/calls', { calls: [{ started_at: new Date(ago(300)).toISOString(), type: 'incoming', number: A, duration_seconds: 120 }] });
  assert.deepEqual(old.data, { received: 1, matched: 0 });
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls').n, 4);

  const rows = h.db.all('SELECT type, answered, lead_id, user_id, device_id, phone_uid, match_status, match_method FROM phone_calls ORDER BY started_s');
  assert.deepEqual(rows.map((r: any) => [r.type, r.answered]), [['incoming', 1], ['outgoing', 0], ['missed', 0], ['rejected', 0]]);
  for (const r of rows) assert.deepEqual([r.lead_id, r.user_id, r.device_id, r.phone_uid, r.match_status, r.match_method], [lead.A, h.ids.seller, dev.seller, 'android-id-1', 'matched', 'exact']);

  // One timeline line each, never of the type that performance numbers count.
  const titles = h.db.all(`SELECT title FROM activities WHERE lead_id = ? AND type = 'phone_call' ORDER BY id`, lead.A).map((a: any) => a.title);
  assert.deepEqual(titles, ['Incoming call, 2m 0s', 'Outgoing call, not answered', 'Missed call', 'Incoming call, rejected']);
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM activities WHERE lead_id = ? AND type = 'call'`, lead.A).n, 0);
  assert.ok(h.db.get('SELECT first_response_at FROM leads WHERE id = ?', lead.A).first_response_at, 'an answered call counts as a response');

  assert.equal((await sync([{ started_ms: 'yesterday', type: 'incoming', number: A, duration_seconds: 1 }])).status, 400);
  assert.equal((await phone('POST', '/calls', { calls: [{ started_at: 'not a time', type: 'incoming', number: A, duration_seconds: 1 }] })).status, 400);
  assert.equal((await sync([aCall(ago(1), 'video', A)])).status, 400);
  // One call with an impossible date (a phone whose clock was wrong) is left out and does not block the rest of the list.
  const odd = await sync([aCall(1000, 'incoming', A, 5), aCall(NOW + 40 * 86_400_000, 'incoming', A, 5), aCall(ago(300), 'incoming', A, 120)]);
  assert.deepEqual([odd.status, odd.data.received, odd.data.stored, odd.data.ignored, odd.data.duplicates], [200, 3, 0, 2, 1]);
  assert.ok(odd.data.last_call_ms <= Date.now(), 'and the resume point never runs ahead of the clock');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls').n, 4);
});

test('a number matches its lead however it is written: +91, leading zero, spaces, dashes', async () => {
  const written = ['+91 90000 11111', '090000-11111', '9000011111', '0091 9000011111', '+91-090000-11111'];
  const out = await sync(written.map((number, i) => aCall(ago(260 - i), 'incoming', number, 10)));
  assert.deepEqual([out.data.stored, out.data.matched], [5, 5]);
  for (const [i, number] of written.entries()) {
    const r = row(ago(260 - i), number);
    assert.deepEqual([r.lead_id, r.number, r.match_method], [lead.A, A, 'exact'], number);
  }
});

test('a lead\'s other number matches; a number shared by two leads goes to review and is not attached', async () => {
  const added = await web('POST', `/leads/${lead.A}/phones`, 'seller', { phone: '98111 00001', label: 'Wife' });
  assert.deepEqual([added.status, added.data.matched_calls], [201, 0]);
  assert.equal((await web('POST', `/leads/${lead.A}/phones`, 'seller', { phone: ALT })).status, 409);
  assert.equal((await web('POST', `/leads/${lead.A}/phones`, 'seller', { phone: '090000 11111' })).status, 409, 'the main number is not an "other" number');
  assert.equal((await web('POST', `/leads/${lead.A}/phones`, 'seller', { phone: '123' })).status, 400);
  assert.equal((await web('POST', `/leads/${lead.A}/phones`, 'outsider', { phone: '9811100009' })).status, 404, 'only on leads the person can see');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'lead.phone_add' AND entity_id = ?`, String(lead.A)));
  assert.deepEqual((await web('GET', `/leads/${lead.A}/phones`, 'seller')).data.phones.map((p: any) => [p.phone, p.label, p.source]), [['+919811100001', 'Wife', 'manual']]);

  const one = await sync([aCall(ago(250), 'incoming', `0${ALT}`, 45)]);
  assert.equal(one.data.matched, 1);
  assert.deepEqual([row(ago(250)).lead_id, row(ago(250)).match_method], [lead.A, 'alternate']);

  // The same number is now also on another lead. The system does not guess.
  assert.equal((await web('POST', `/leads/${lead.B}/phones`, 'seller2', { phone: ALT })).status, 201);
  const two = await sync([aCall(ago(249), 'incoming', ALT, 33)]);
  assert.deepEqual([two.data.matched, two.data.ambiguous], [0, 1]);
  const r = row(ago(249));
  assert.deepEqual([r.match_status, r.lead_id, r.match_method, JSON.parse(r.match_candidates)], ['ambiguous', null, '', [lead.A, lead.B]]);
  const activitiesBefore = h.db.get(`SELECT COUNT(*) n FROM activities WHERE type = 'phone_call'`).n;
  for (const l of [lead.A, lead.B]) {
    const calls = (await web('GET', `/leads/${l}/calls`, 'admin')).data.rows;
    assert.ok(!calls.some((c: any) => c.phone_call_id === r.id), 'an ambiguous call is on neither lead');
  }
  assert.equal(h.db.get(`SELECT COUNT(*) n FROM activities WHERE type = 'phone_call'`).n, activitiesBefore);
});

test('the number of a merged lead matches the lead it was merged into, and a merge carries calls and other numbers', async () => {
  lead.M1 = h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Meera Kept', '+919000055555', 'Website', ?)`, h.ids.seller).id;
  lead.M2 = h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Meera Twin', '+919000044444', 'Website', ?)`, h.ids.seller).id;
  assert.equal((await web('POST', `/leads/${lead.M2}/phones`, 'seller', { phone: '9855500001' })).status, 201);
  await sync([aCall(ago(245), 'incoming', '9000044444', 15)]);
  assert.equal(row(ago(245)).lead_id, lead.M2);
  assert.equal((await web('POST', '/leads/merge', 'admin', { keep_id: lead.M1, merge_id: lead.M2 })).status, 200);
  assert.equal(row(ago(245)).lead_id, lead.M1, 'the earlier call moved with the merge');
  assert.equal(h.db.get(`SELECT lead_id FROM lead_phones WHERE phone = '+919855500001'`).lead_id, lead.M1);

  await sync([aCall(ago(244), 'incoming', '9000044444', 20), aCall(ago(243), 'missed', '9855500001')]);
  assert.deepEqual([row(ago(244)).lead_id, row(ago(244)).match_method], [lead.M1, 'merged_number']);
  assert.deepEqual([row(ago(243)).lead_id, row(ago(243)).match_method], [lead.M1, 'alternate']);
});

test('a call from an unknown number is kept unmatched: no lead is created, and only managers of that team see it', async () => {
  const leadsBefore = h.db.get('SELECT COUNT(*) n FROM leads').n;
  const out = await sync([aCall(ago(240), 'incoming', UNKNOWN1, 95), aCall(ago(239), 'incoming', UNKNOWN1, 20), aCall(ago(238), 'incoming', null, 9)]);
  assert.deepEqual([out.data.stored, out.data.unmatched, out.data.matched], [3, 3, 0]);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM leads').n, leadsBefore, 'leads are never created automatically');
  assert.deepEqual([row(ago(240)).match_status, row(ago(240)).lead_id, row(ago(240)).contact_kind], ['unmatched', null, '']);
  assert.equal(row(ago(238)).contact_kind, 'hidden', 'a hidden caller is kept but is not something to review');

  // The employee whose phone it is does not get the monitoring screens.
  for (const path of [`/phone-calls?${RANGE}`, '/phone-calls/queue', `/call-recordings?${RANGE}`, '/call-devices', `/call-monitor/employees?${RANGE}`, '/call-ignored-numbers']) {
    assert.equal((await web('GET', path, 'seller')).status, 403, path);
  }
  const mine = (await web('GET', `/phone-calls?${RANGE}&match=unmatched`, 'mgr')).data;
  assert.equal(mine.total, 3);
  assert.ok(mine.rows.every((r: any) => r.employee.name === 'seller' && r.lead === null && r.match_status === 'unmatched'));
  // Another team's manager sees none of it.
  assert.equal((await web('GET', `/phone-calls?${RANGE}`, 'mgr2')).data.total, 0);
  assert.equal((await web('GET', `/phone-calls/${row(ago(240)).id}`, 'mgr2')).status, 404);
  // Reviewing and linking needs its own permission.
  assert.equal((await web('GET', '/phone-calls/queue', 'mgr')).status, 403);
});

test('the call started from a lead\'s Call button still wins, and a redial keeps the longer call on the button record', async () => {
  assert.equal((await web('POST', `/dialer/start/${lead.A}`, 'seller')).status, 201);
  const t = Math.floor(Date.now() / 1000) * 1000;
  const first = await sync([aCall(t, 'outgoing', '090000 11111', 75)]);
  assert.equal(first.data.matched, 1);
  const one = row(t);
  const button = h.db.get('SELECT * FROM calls WHERE lead_id = ? AND user_id = ?', lead.A, h.ids.seller);
  assert.deepEqual([one.match_method, one.call_id, one.lead_id], ['crm_call', button.id, lead.A]);
  assert.deepEqual([button.duration_seconds, button.synced_duration, button.status], [75, 1, 'completed'], 'the real length replaces the estimate');
  const lines = () => h.db.get(`SELECT COUNT(*) n FROM activities WHERE lead_id = ? AND type = 'phone_call'`, lead.A).n;
  const before = lines();

  await sync([aCall(t + 20_000, 'outgoing', A, 200)]);
  assert.deepEqual([row(t).call_id, row(t + 20_000).call_id, row(t + 20_000).match_method], [null, button.id, 'crm_call']);
  assert.equal(h.db.get('SELECT duration_seconds FROM calls WHERE id = ?', button.id).duration_seconds, 200);
  assert.equal(lines(), before + 1, 'the shorter call gets its own timeline line; the button call is already counted');

  // The old lead page still lists one call for this tap, and the new one lists both real calls.
  const page = (await web('GET', `/leads/${lead.A}/calls`, 'seller')).data.rows;
  assert.equal(page.filter((c: any) => c.call_id === button.id).length, 1);
  assert.ok(page.some((c: any) => c.phone_call_id === row(t).id && c.call_id === null));
});

/** A short, valid recording that is never the same file twice (the built-in sample has only a few variants). */
const unique = (seconds: number) => {
  const wav = rec.sampleRecording(seconds);
  randomBytes(32).copy(wav, 44);
  return wav;
};
const audio1 = () => unique(2);
let parkedAudio: Buffer;
let parkedId = 0;

test('a recording of an unmatched call is accepted, checked and parked, not put on any lead', async () => {
  parkedAudio = audio1();
  const call = aCall(ago(240), 'incoming', UNKNOWN1, 95);
  const asked = await check(parkedAudio, call);
  assert.deepEqual([asked.data.status, asked.data.match_status, asked.data.phone_call_id, asked.data.upload_id], ['wanted', 'unmatched', row(ago(240)).id, sha(parkedAudio)]);
  assert.equal(row(ago(240)).recording_status, 'pending');

  const filedBefore = h.db.get('SELECT COUNT(*) n FROM call_recordings').n;
  const damaged = await phone('POST', `/recordings?${new URLSearchParams({ v: '2', sha256: 'b'.repeat(64), started_ms: String(ago(240)) })}`, undefined, tok.seller, parkedAudio);
  assert.equal(damaged.status, 400, 'bytes that do not match the checksum are refused');
  assert.equal((await upload(Buffer.from('this is plain text, not audio at all'), call)).status, 415);
  const sent = await upload(parkedAudio, call);
  assert.equal(sent.status, 201);
  assert.deepEqual([sent.data.duplicate, sent.data.parked, sent.data.verified, sent.data.sha256, sent.data.size, sent.data.match_status, sent.data.phone_call_id],
    [false, true, true, sha(parkedAudio), parkedAudio.length, 'unmatched', row(ago(240)).id]);
  parkedId = sent.data.id;
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings').n, filedBefore, 'nothing was attached to a lead');
  const parked = h.db.get('SELECT * FROM call_recordings_parked WHERE id = ?', parkedId);
  assert.deepEqual([parked.phone_call_id, parked.user_id, parked.device_id, parked.purpose, parked.mime], [row(ago(240)).id, h.ids.seller, dev.seller, 'review', 'audio/wav']);
  assert.equal(row(ago(240)).recording_status, 'parked');
  assert.ok(!readFileSync(join(dir, 'recordings', parked.storage_name)).subarray(0, 64).toString('latin1').includes('RIFF'), 'parked files are encrypted too');

  const again = await upload(parkedAudio, call);
  assert.deepEqual([again.status, again.data.duplicate, again.data.id, again.data.parked], [200, true, parkedId, true], 'never stored twice');
  assert.equal((await check(parkedAudio, call)).data.status, 'duplicate');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked').n, 1);
  // Today's numbers on the phone come from the server.
  assert.equal((await phone('POST', '/heartbeat', { v: 2 })).data.today.recordings_uploaded, 1);
});

test('a parked recording can be heard only by someone who may both listen and manage, on their own team, and it is logged', async () => {
  const url = `/call-recordings/parked/${parkedId}/play`;
  assert.equal((await play(url, '')).status, 401, 'there is no public link');
  assert.equal((await play(url, 'seller')).status, 403);
  assert.equal((await play(url, 'mgr')).status, 403);
  // With the dashboard permission only, parked recordings are not even listed.
  assert.equal((await web('GET', '/call-recordings?state=all', 'mgr')).data.rows.filter((r: any) => r.parked).length, 0);
  await allow('mgr', ['recording.manage']);
  assert.equal((await play(url, 'mgr')).status, 403, 'managing alone is not listening');
  await allow('mgr', ['recording.listen']);
  assert.equal((await play(url, 'mgr')).status, 403, 'listening alone does not reach unlinked recordings');
  await allow('mgr', ['recording.manage', 'recording.listen']);
  const heard = await play(url, 'mgr');
  assert.equal(heard.status, 200);
  assert.equal(heard.headers.get('content-type'), 'audio/wav');
  assert.equal(sha(Buffer.from(await heard.arrayBuffer())), sha(parkedAudio));
  const part = await fetch(`${h.base}/api${url}`, { headers: { cookie: h.cookie('mgr'), range: 'bytes=0-99' } });
  assert.deepEqual([part.status, (await part.arrayBuffer()).byteLength], [206, 100]);
  assert.equal((await play(`${url}?download=1`, 'mgr')).status, 403, 'downloading needs its own permission');
  const log = h.db.get(`SELECT * FROM audit_log WHERE action = 'recording.play_parked' ORDER BY id DESC`);
  assert.deepEqual([log.actor_id, log.entity, log.entity_id], [h.ids.mgr, 'call_recording_parked', String(parkedId)]);

  // The other team's manager has the same permissions and still cannot reach it.
  await allow('mgr2', ['recording.manage', 'recording.listen']);
  assert.equal((await play(url, 'mgr2')).status, 404);
  assert.equal((await web('DELETE', `/call-recordings/parked/${parkedId}`, 'mgr2')).status, 404);
  assert.equal((await web('GET', '/call-recordings?state=parked', 'mgr2')).data.total, 0);
  const listed = (await web('GET', '/call-recordings?state=parked', 'mgr')).data;
  assert.deepEqual([listed.total, listed.rows[0].ref, listed.rows[0].parked, listed.rows[0].lead, listed.rows[0].match_status, listed.rows[0].employee.name], [1, `p${parkedId}`, true, null, 'unmatched', 'seller']);
  assert.deepEqual(listed.can, { listen: true, download: false, manage: true });
});

test('the review queue shows unmatched and ambiguous calls with the leads to choose from', async () => {
  const q = (await web('GET', '/phone-calls/queue', 'mgr')).data;
  assert.deepEqual(q.counts, { unmatched: 2, ambiguous: 1, with_recording: 1 });
  assert.equal(q.total, 3, 'the hidden-number call is left out unless asked for');
  const waiting = q.rows.find((r: any) => r.phone_call_id === row(ago(240)).id);
  assert.deepEqual([waiting.same_number_calls, waiting.recording.parked, waiting.recording.ref, waiting.candidates.length], [1, true, `p${parkedId}`, 0]);
  const unsure = q.rows.find((r: any) => r.match_status === 'ambiguous');
  assert.deepEqual(unsure.candidates.map((c: any) => [c.id, c.name, c.why]), [[lead.A, 'Asha Buyer', 'alternate'], [lead.B, 'Bina Buyer', 'alternate']]);
  assert.equal((await web('GET', '/phone-calls/queue?kind=hidden', 'mgr')).data.total, 1);
  assert.equal((await web('GET', '/phone-calls/queue?kind=all', 'mgr')).data.total, 4);
  assert.equal((await web('GET', '/phone-calls/queue', 'mgr2')).data.total, 0);
  assert.equal((await web('GET', '/phone-calls/queue?page_size=1&page=2', 'mgr')).data.rows.length, 1);
});

test('a manager links a call to a lead: checked, audited, the recording moves, and the number can be remembered', async () => {
  const callId = row(ago(240)).id;
  assert.equal((await web('POST', `/phone-calls/${callId}/link`, 'seller', { lead_id: lead.A })).status, 403);
  assert.equal((await web('POST', `/phone-calls/${callId}/link`, 'mgr2', { lead_id: lead.C })).status, 404, 'not a call from their team');
  assert.equal((await web('POST', `/phone-calls/${callId}/link`, 'mgr', { lead_id: lead.C })).status, 404, 'not a lead they can see');
  assert.equal((await web('POST', `/phone-calls/${callId}/link`, 'mgr', { lead_id: 987654 })).status, 404);
  assert.equal(row(ago(240)).match_status, 'unmatched', 'a refused link changes nothing');

  const linked = await web('POST', `/phone-calls/${callId}/link`, 'mgr', { lead_id: lead.A, remember: true });
  assert.deepEqual([linked.status, linked.data.moved_recordings, linked.data.also_linked], [200, 1, 1]);
  const r = row(ago(240));
  assert.deepEqual([r.lead_id, r.match_status, r.match_method, r.matched_by, r.recording_status], [lead.A, 'matched', 'manual', h.ids.mgr, 'uploaded']);
  assert.deepEqual([row(ago(239)).lead_id, row(ago(239)).match_method], [lead.A, 'manual'], 'the other call from that number followed');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked').n, 0);
  const filed = h.db.get('SELECT * FROM call_recordings WHERE phone_call_id = ?', callId);
  assert.deepEqual([filed.lead_id, filed.file_hash, filed.user_id], [lead.A, sha(parkedAudio), h.ids.seller]);
  assert.deepEqual({ ...h.db.get(`SELECT lead_id, source, created_by FROM lead_phones WHERE phone = '+919822200001'`) }, { lead_id: lead.A, source: 'call_link', created_by: h.ids.mgr });
  const log = h.db.get(`SELECT * FROM audit_log WHERE action = 'call.link' ORDER BY id DESC`);
  assert.deepEqual([log.actor_id, log.entity, log.entity_id], [h.ids.mgr, 'phone_call', String(callId)]);
  assert.match(log.detail, new RegExp(`lead ${lead.A}; was unmatched; remembered yes; 1 more calls`));
  assert.equal((await web('POST', `/phone-calls/${callId}/link`, 'mgr', { lead_id: lead.A })).status, 409);
  assert.ok(h.db.get(`SELECT 1 AS x FROM activities WHERE lead_id = ? AND type = 'phone_call' AND title = 'Incoming call, 1m 35s'`, lead.A));

  // The recording now plays through the normal lead link, with the normal rules.
  assert.equal((await play(`/call-recordings/${filed.id}/play`, 'mgr')).status, 200);
  assert.equal((await play(`/call-recordings/${filed.id}/play`, 'mgr2')).status, 404);
  // From now on that number matches by itself.
  await sync([aCall(ago(237), 'incoming', UNKNOWN1, 14)]);
  assert.deepEqual([row(ago(237)).lead_id, row(ago(237)).match_method], [lead.A, 'alternate']);
  const detail = (await web('GET', `/phone-calls/${callId}`, 'mgr')).data;
  assert.deepEqual([detail.call.lead.id, detail.call.recording.parked, detail.audit[0].action, detail.audit[0].actor], [lead.A, false, 'call.link', 'mgr']);
});

test('a link can be undone: the call and its recording go back to review', async () => {
  const callId = row(ago(240)).id;
  assert.equal((await web('POST', `/phone-calls/${callId}/unlink`, 'seller')).status, 403);
  // AI results written about this lead go when the recording leaves the lead.
  const recordingId = h.db.get('SELECT id FROM call_recordings WHERE phone_call_id = ?', callId).id;
  const aiId = h.db.run(`INSERT INTO call_ai(recording_id, lead_id, phone_call_id, status, summary) VALUES(?, ?, ?, 'done', 'Wants a 2 BHK')`, recordingId, lead.A, callId).id;
  h.db.run(`INSERT INTO call_ai_suggestions(call_ai_id, lead_id, kind, payload) VALUES(?, ?, 'task', '{}')`, aiId, lead.A);
  assert.equal((await web('POST', `/phone-calls/${callId}/unlink`, 'mgr')).status, 200);
  assert.deepEqual([h.db.get('SELECT COUNT(*) n FROM call_ai').n, h.db.get('SELECT COUNT(*) n FROM call_ai_suggestions').n], [0, 0]);
  const r = row(ago(240));
  assert.deepEqual([r.lead_id, r.match_status, r.match_method, r.recording_status], [null, 'unmatched', '', 'parked']);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings WHERE phone_call_id = ?', callId).n, 0);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE phone_call_id = ?', callId).n, 1);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'call.unlink' AND entity_id = ?`, String(callId)));
  assert.equal((await web('POST', `/phone-calls/${callId}/unlink`, 'mgr')).status, 409);
  // Linked again for the tests that follow.
  assert.equal((await web('POST', `/phone-calls/${callId}/link`, 'mgr', { lead_id: lead.A })).data.moved_recordings, 1);
});

test('"not a customer": the call leaves the queue, the number can be ignored, and its recordings then stay on the phone', async () => {
  await sync([aCall(ago(230), 'incoming', UNKNOWN2, 50), aCall(ago(229), 'incoming', UNKNOWN2, 61)]);
  const first = row(ago(230)).id;
  const matched = row(ago(300)).id;
  assert.equal((await web('POST', `/phone-calls/${matched}/dismiss`, 'mgr', { reason: 'personal' })).status, 409, 'a call on a lead is unlinked first');
  assert.equal((await web('POST', `/phone-calls/${first}/dismiss`, 'mgr', { reason: 'no reason' })).status, 400);
  assert.equal((await web('POST', `/phone-calls/${first}/dismiss`, 'mgr2', { reason: 'personal' })).status, 404);
  const done = await web('POST', `/phone-calls/${first}/dismiss`, 'mgr', { reason: 'personal', ignore_number: true });
  assert.deepEqual(done.data, { ok: true, ignored: true, deleted_recordings: 0 });
  assert.ok(row(ago(230)).dismissed_at);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'call.dismiss' AND entity_id = ?`, String(first)));

  const q = (await web('GET', '/phone-calls/queue', 'mgr')).data;
  assert.ok(!q.rows.some((r: any) => r.number === '+919833300001'), 'ignored numbers are out of the default queue');
  assert.equal((await web('GET', '/phone-calls/queue?kind=ignored', 'mgr')).data.total, 1);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE number = ?', '+919833300001').n, 2, 'nothing is deleted');

  // A new call from that number is still listed, but its recording is not wanted.
  const next = aCall(ago(228), 'incoming', UNKNOWN2, 44);
  const audio = audio1();
  const asked = await check(audio, next);
  assert.deepEqual([asked.data.status, asked.data.reason], ['not_needed', 'This number is on the ignore list.']);
  assert.equal((await upload(audio, next)).status, 422);
  assert.equal(row(ago(228)).contact_kind, 'ignored');
  // The same answer for the call that was set aside.
  assert.equal((await check(audio1(), aCall(ago(230), 'incoming', UNKNOWN2, 50))).data.status, 'not_needed');

  const list = (await web('GET', '/call-ignored-numbers', 'mgr')).data.numbers;
  assert.deepEqual([list.length, list[0].phone, list[0].created_by_name], [1, '+919833300001', 'mgr']);
  assert.equal((await web('DELETE', `/call-ignored-numbers/${list[0].key}`, 'seller')).status, 403);
  assert.equal((await web('DELETE', `/call-ignored-numbers/${list[0].key}`, 'mgr')).status, 200);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'call.ignore_remove'`));
  assert.equal((await web('GET', '/phone-calls/queue?kind=ignored', 'mgr')).data.total, 0);
  assert.equal((await web('POST', `/phone-calls/${first}/restore`, 'mgr')).status, 200);
  assert.equal(row(ago(230)).dismissed_at, null);

  // Setting a call aside can also delete its waiting recording, and the phone is then told not to send it again.
  const call = aCall(ago(229), 'incoming', UNKNOWN2, 61);
  assert.equal((await upload(audio, call)).data.parked, true);
  const gone = await web('POST', `/phone-calls/${row(ago(229)).id}/dismiss`, 'mgr', { reason: 'vendor', delete_recording: true });
  assert.deepEqual(gone.data, { ok: true, ignored: false, deleted_recordings: 1 });
  assert.equal(row(ago(229)).recording_status, 'deleted');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE file_hash = ?', sha(audio)).n, 0);
  assert.equal((await check(audio, call)).data.status, 'not_needed');
});

test('a lead added after the call picks up its earlier calls and their recordings', async () => {
  const call = aCall(ago(220), 'incoming', LATE, 40);
  await sync([call, aCall(ago(219), 'missed', LATE)]);
  const audio = audio1();
  assert.equal((await upload(audio, call)).data.parked, true);
  assert.equal(pc.rematchUnmatched(true), 0, 'nothing to attach while no lead has the number');

  const made = await web('POST', '/leads', 'seller', { name: 'Late Lead', phone: `+91${LATE}`, source: 'Manual' });
  assert.equal(made.status, 201);
  const id = h.db.get('SELECT id FROM leads WHERE phone = ?', `+91${LATE}`).id;
  assert.equal(pc.rematchUnmatched(true), 2);
  assert.deepEqual([row(ago(220)).lead_id, row(ago(220)).match_method, row(ago(220)).recording_status], [id, 'late', 'uploaded']);
  assert.deepEqual([row(ago(219)).lead_id, row(ago(219)).match_method], [id, 'late']);
  assert.equal(h.db.get('SELECT lead_id FROM call_recordings WHERE file_hash = ?', sha(audio)).lead_id, id);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE file_hash = ?', sha(audio)).n, 0);
  // The scheduler runs it too, at most once every ten minutes.
  assert.equal(pc.rematchUnmatched(), 0);
});

test('a manager sees only their own team everywhere, and a lead outside their view stays hidden', async () => {
  // seller's phone gets a call from a lead that belongs to the other team.
  await sync([aCall(ago(210), 'incoming', C, 70)]);
  const hidden = row(ago(210));
  assert.equal(hidden.lead_id, lead.C);
  const shown = (await web('GET', `/phone-calls?${RANGE}&page_size=200`, 'mgr')).data.rows.find((r: any) => r.phone_call_id === hidden.id);
  assert.deepEqual([shown.lead, shown.lead_hidden, shown.number_masked], [null, true, true]);
  assert.ok(!shown.number.includes('33333'), 'the hidden lead\'s number is not shown either');
  assert.equal((await web('GET', `/phone-calls?${RANGE}&q=Chirag`, 'mgr')).data.total, 0, 'and it cannot be found by the lead\'s name');
  assert.equal((await web('GET', `/phone-calls?${RANGE}&q=Asha`, 'mgr')).data.rows.every((r: any) => r.lead?.name === 'Asha Buyer'), true);

  // The other team's manager: nothing of this team in any list or count.
  for (const path of [`/phone-calls?${RANGE}`, `/call-recordings?${RANGE}&state=all`]) assert.equal((await web('GET', path, 'mgr2')).data.total, 0, path);
  const other = (await web('GET', `/call-monitor/overview?${RANGE}`, 'mgr2')).data;
  assert.deepEqual([other.cards.total, other.cards.unmatched, other.cards.devices_total, other.cards.uploads_pending], [0, 0, 0, 0]);
  assert.equal((await web('GET', `/call-monitor/employees?${RANGE}`, 'mgr2')).data.rows.length, 0);
  assert.equal((await web('GET', '/call-devices', 'mgr2')).data.devices.length, 0);
  assert.equal((await web('GET', `/call-devices/${dev.seller}`, 'mgr2')).status, 404);
  assert.equal((await web('POST', `/call-devices/${dev.seller}/disable`, 'mgr2')).status, 404);
  assert.equal((await web('PATCH', `/phone-calls/${row(ago(300)).id}`, 'mgr2', { note: 'x' })).status, 404);
  const own = (await web('GET', `/call-monitor/overview?${RANGE}`, 'mgr')).data;
  assert.equal(own.cards.total, h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE dismissed_at IS NULL').n);
  assert.equal(own.cards.devices_total, 1);

  // A lead's own call list follows the lead's visibility, not the dashboard permission.
  assert.equal((await web('GET', `/leads/${lead.A}/calls`, 'seller')).status, 200);
  assert.equal((await web('GET', `/leads/${lead.A}/calls`, 'outsider')).status, 404);
  assert.equal((await web('GET', `/leads/${lead.A}/calls`, 'mgr2')).status, 404);
  assert.equal((await web('GET', `/leads/${lead.A}/phones`, 'outsider')).status, 404);
  // Listening to a recording on a lead: permission, and the lead.
  const filed = h.db.get('SELECT id FROM call_recordings WHERE lead_id = ?', lead.A).id;
  assert.equal((await play(`/call-recordings/${filed}/play`, 'seller')).status, 403);
  await allow('seller', ['recording.listen']);
  await allow('outsider', ['recording.listen']);
  assert.equal((await play(`/call-recordings/${filed}/play`, 'seller')).status, 200);
  assert.equal((await play(`/call-recordings/${filed}/play`, 'outsider')).status, 404);
  assert.equal((await web('GET', `/call-recordings/${filed}/access`, 'mgr2')).status, 404);
  assert.equal((await web('DELETE', `/call-recordings/${filed}`, 'mgr2')).status, 404);
});

test('roles with hidden phone numbers get masked numbers and cannot search or add by number', async () => {
  h.db.setSetting('mask_phone_roles', ['closing_manager']);
  const list = (await web('GET', `/phone-calls?${RANGE}&page_size=200`, 'mgr')).data.rows.filter((r: any) => r.number);
  assert.ok(list.length > 5);
  assert.ok(list.every((r: any) => r.number_masked && r.number.includes('••••') && !/\d{6}/.test(r.number)));
  assert.equal((await web('GET', `/phone-calls?${RANGE}&q=9000011111`, 'mgr')).data.total, 0);
  const q = (await web('GET', '/phone-calls/queue', 'mgr')).data.rows.find((r: any) => r.match_status === 'ambiguous');
  assert.ok(q.candidates.every((c: any) => c.phone.includes('••••')));
  const calls = (await web('GET', `/leads/${lead.A}/calls`, 'mgr')).data;
  assert.ok(calls.rows.every((c: any) => c.number_masked) && calls.other_numbers.every((p: any) => p.phone.includes('••••')));
  assert.ok((await web('GET', `/call-recordings?${RANGE}`, 'mgr')).data.rows.every((r: any) => r.number_masked));
  const refused = await web('POST', `/leads/${lead.A}/phones`, 'mgr', { phone: '9811100077' });
  assert.deepEqual([refused.status, refused.data.error], [403, 'Phone numbers are hidden for your role.']);
  h.db.setSetting('mask_phone_roles', []);
  assert.equal((await web('GET', `/phone-calls?${RANGE}&q=9000011111`, 'mgr')).data.rows.every((r: any) => r.number === A), true);
});

test('the overview cards and the employee table add up against known calls', async () => {
  const signed = await signIn('counter', 2);
  tok.counter = signed.data.token;
  dev.counter = signed.data.device.id;
  await sync([
    aCall(ago(100), 'incoming', '9700000001', 60), aCall(ago(99), 'incoming', '9700000002', 30), aCall(ago(98), 'outgoing', '9700000003', 0),
    aCall(ago(97), 'missed', '9700000004'), aCall(ago(96), 'rejected', '9700000005'),
  ], tok.counter);
  await phone('POST', '/heartbeat', { v: 2, battery_percent: 55, queue: { calls: 0, pending: 1, failed: 0 } }, tok.counter);

  const o = (await web('GET', `/call-monitor/overview?${RANGE}`, 'mgr2')).data;
  assert.deepEqual(o.cards, {
    total: 5, incoming: 2, outgoing: 1, missed: 1, rejected: 1, answered: 2, not_answered: 1, talk_seconds: 90,
    recordings_captured: 0, recordings_uploaded: 0, uploads_pending: 1, uploads_failed: 0, unmatched: 5, ambiguous: 0,
    employees_no_calls: 0, devices_offline: 0, devices_total: 1, flagged: 0,
  });
  assert.equal(o.scope, 'all');
  assert.equal(o.by_hour.length, 24);
  assert.deepEqual(o.by_hour.reduce((s: number[], x: any) => [s[0] + x.incoming, s[1] + x.outgoing, s[2] + x.missed], [0, 0, 0]), [2, 1, 2]);
  assert.deepEqual(Object.keys(o.storage).sort(), ['bytes', 'disk_free_bytes', 'limit_mb', 'parked', 'parked_bytes', 'recordings', 'retention_days']);

  const e = (await web('GET', `/call-monitor/employees?${RANGE}`, 'mgr2')).data;
  assert.equal(e.rows.length, 1, 'only people with a company phone or calls in the period');
  const r = e.rows[0];
  assert.deepEqual(
    [r.name, r.role, r.total, r.incoming, r.outgoing, r.missed, r.rejected, r.connected, r.talk_seconds, r.avg_seconds, r.recordings, r.recording_upload_rate, r.unmatched, r.follow_ups_done],
    ['counter', 'telecaller', 5, 2, 1, 1, 1, 2, 90, 45, 0, 0, 5, 0],
  );
  assert.deepEqual([r.device.id, r.device.online, r.device.battery_percent, r.last_call_at], [dev.counter, true, 55, pc.storedTime(ago(96))]);
  // The admin sees both teams; one employee can be picked out.
  assert.equal((await web('GET', `/call-monitor/overview?${RANGE}&employee=${h.ids.counter}`, 'admin')).data.cards.total, 5);
  assert.equal((await web('GET', `/call-monitor/overview?${RANGE}&employee=${h.ids.counter}`, 'mgr')).data.cards.total, 0, 'not by a manager of another team');

  // A phone that has not been heard from, and a period with no calls.
  h.db.run(`UPDATE call_devices SET last_seen_at = datetime('now', '-3 hours') WHERE id = ?`, dev.counter);
  const quiet = (await web('GET', `/call-monitor/overview?from=${encodeURIComponent(new Date(NOW + 3_600_000).toISOString())}&to=${encodeURIComponent(new Date(NOW + 7_200_000).toISOString())}`, 'mgr2')).data;
  assert.deepEqual([quiet.cards.total, quiet.cards.devices_offline, quiet.cards.employees_no_calls], [0, 1, 1]);
  assert.deepEqual([quiet.devices_offline[0].user_name, quiet.employees_no_calls[0].name], ['counter', 'counter']);
  assert.equal((await web('GET', `/call-monitor/employees?${RANGE}`, 'mgr2')).data.rows[0].device.online, false);
  assert.equal((await web('GET', '/call-devices', 'mgr2')).data.devices[0].online, false);
  h.db.run('UPDATE call_devices SET last_seen_at = ? WHERE id = ?', h.db.nowIso(), dev.counter);
});

test('filters and pages work on the call list', async () => {
  const list = async (query: string) => (await web('GET', `/phone-calls?${RANGE}&employee=${h.ids.counter}${query}`, 'mgr2')).data;
  const page1 = await list('&page_size=2');
  assert.deepEqual([page1.rows.length, page1.total, page1.page, page1.page_size], [2, 5, 1, 2]);
  assert.equal(page1.rows[0].started_at, pc.storedTime(ago(96)), 'newest first');
  assert.equal((await list('&page_size=2&page=3')).rows.length, 1);
  assert.equal((await list('&page_size=500')).total, undefined, 'a page size over 200 is refused');
  assert.deepEqual([(await list('&type=missed')).total, (await list('&type=incoming')).total, (await list('&status=answered')).total, (await list('&status=not_answered')).total], [1, 2, 2, 3]);
  assert.deepEqual([(await list('&match=unmatched')).total, (await list('&match=matched')).total, (await list('&recording=with')).total, (await list('&recording=without')).total], [5, 0, 0, 5]);
  assert.deepEqual([(await list(`&device=${dev.counter}`)).total, (await list(`&device=${dev.seller}`)).total, (await list('&q=counter')).total, (await list('&q=9700000004')).total], [5, 0, 5, 1]);
  // Project and lead source keep matched calls only.
  assert.equal((await list('&source=Meta%20Ads')).total, 0);
  assert.ok((await web('GET', `/phone-calls?${RANGE}&source=Meta%20Ads&page_size=200`, 'admin')).data.rows.every((r: any) => r.lead?.source === 'Meta Ads'));
  h.db.run(`UPDATE users SET team = 'North' WHERE id = ?`, h.ids.counter);
  assert.deepEqual([(await list('&team=North')).total, (await list('&team=South')).total], [5, 0]);
  assert.deepEqual((await web('GET', `/call-monitor/employees?${RANGE}`, 'mgr2')).data.teams, ['North']);
  // Empty boxes on the page mean "no filter".
  assert.equal((await list('&type=&status=&q=')).total, 5);
  // With no dates, the list is today in India.
  const today = (await web('GET', `/phone-calls?employee=${h.ids.counter}`, 'mgr2')).data;
  assert.equal(today.total, h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE user_id = ? AND started_at >= ?', h.ids.counter, pc.istDayStart()).n);
});

test('a lead\'s call history: every call once, with counts, other numbers and what this person may do', async () => {
  // A Call-button call on another lead that no phone has reported yet.
  assert.equal((await web('POST', `/dialer/start/${lead.B}`, 'seller2')).status, 201);
  const b = (await web('GET', `/leads/${lead.B}/calls`, 'seller2')).data;
  assert.deepEqual(b.rows.map((c: any) => [c.key.startsWith('c'), c.phone_call_id, c.source, c.status, c.direction, c.editable, c.recording_status]), [[true, null, 'crm', 'dialling', 'outgoing', false, 'none']]);

  const a = (await web('GET', `/leads/${lead.A}/calls?page_size=200`, 'seller')).data;
  const expected = h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE lead_id = ? AND dismissed_at IS NULL', lead.A).n;
  assert.deepEqual([a.total, a.counts.total, a.rows.length], [expected, expected, expected]);
  assert.ok(a.rows.every((c: any, i: number) => i === 0 || a.rows[i - 1].started_at >= c.started_at), 'newest first');
  assert.equal(new Set(a.rows.map((c: any) => c.key)).size, expected);
  const talk = h.db.get('SELECT COALESCE(SUM(duration_seconds), 0) s, COUNT(*) n FROM phone_calls WHERE lead_id = ? AND answered = 1', lead.A);
  assert.deepEqual([a.counts.answered, a.counts.talk_seconds, a.counts.recorded], [talk.n, talk.s, 1]);
  assert.deepEqual(a.other_numbers.map((p: any) => p.phone).sort(), ['+919811100001', '+919822200001']);
  assert.deepEqual(a.can, { listen: true, download: false, manage: false, edit: true });
  assert.equal(a.next_follow_up, null);

  const recorded = a.rows.find((c: any) => c.recording);
  assert.deepEqual([recorded.phone_call_id, recorded.recording_status, recorded.recording.play_url, recorded.match_method, recorded.employee.name, recorded.device.name, recorded.ai],
    [row(ago(240)).id, 'uploaded', `/api/call-recordings/${recorded.recording.id}/play`, 'manual', 'seller', 'Sales phone 1', null]);
  // When the AI has looked at a recording, its result rides along with the call. The summary needs only access to the lead.
  const aiId = h.db.run(
    `INSERT INTO call_ai(recording_id, lead_id, phone_call_id, status, summary, qualification, interest_level, objections, transcript)
     VALUES(?, ?, ?, 'done', 'Wants a 2 BHK near the station', 'warm', 'medium', '["price_too_high"]', '{"language":"en","segments":[],"english":""}')`,
    recorded.recording.id, lead.A, recorded.phone_call_id,
  ).id;
  h.db.run(`INSERT INTO call_ai_suggestions(call_ai_id, lead_id, kind, payload) VALUES(?, ?, 'task', '{}')`, aiId, lead.A);
  h.db.run(`INSERT INTO call_ai_suggestions(call_ai_id, lead_id, kind, payload, status) VALUES(?, ?, 'whatsapp', '{}', 'dismissed')`, aiId, lead.A);
  const withAi = (await web('GET', `/leads/${lead.A}/calls?recording=with`, 'seller')).data.rows[0];
  assert.deepEqual(withAi.ai, { status: 'done', summary: 'Wants a 2 BHK near the station', qualification: 'warm', interest_level: 'medium', objections: ['price_too_high'], has_transcript: true, simulated: false, error: '', open_suggestions: 1 });
  assert.ok(!JSON.stringify(withAi).includes('segments'), 'the transcript itself is not sent with the call list');
  const listed = (await web('GET', `/call-recordings?lead=${lead.A}&ai=done`, 'mgr')).data.rows[0];
  assert.deepEqual(listed.ai, { status: 'done', summary: 'Wants a 2 BHK near the station', qualification: 'warm' });
  // Deleting the AI rows again keeps the later tests on their own ground; deleting a recording removes them by itself.
  h.db.run('DELETE FROM call_ai WHERE id = ?', aiId);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_ai_suggestions').n, 0, 'suggestions go with their AI row');

  const missed = a.rows.find((c: any) => c.type === 'missed');
  assert.deepEqual([missed.direction, missed.status, missed.duration_exact, missed.source, missed.number], ['incoming', 'missed', true, 'phone', A]);
  assert.equal((await web('GET', `/leads/${lead.A}/calls?direction=outgoing`, 'seller')).data.rows.every((c: any) => c.direction === 'outgoing'), true);
  assert.equal((await web('GET', `/leads/${lead.A}/calls?recording=with`, 'seller')).data.total, 1);
  assert.equal((await web('GET', `/leads/${lead.A}/calls?status=rejected`, 'seller')).data.total, 1);
  assert.deepEqual([(await web('GET', `/leads/${lead.A}/calls?page_size=3&page=2`, 'seller')).data.rows.length, (await web('GET', `/leads/${lead.A}/calls?page_size=3&page=2`, 'seller')).data.total], [3, expected]);
  await web('POST', `/leads/${lead.A}/tasks`, 'seller', { type: 'Call back', due_at: '2031-01-01 10:00:00' });
  assert.deepEqual([(await web('GET', `/leads/${lead.A}/calls`, 'seller')).data.next_follow_up.type, (await web('GET', `/leads/${lead.A}/calls`, 'seller')).data.next_follow_up.due_at], ['Call back', '2031-01-01 10:00:00']);
  // The older lead page keeps working as before.
  assert.ok(Array.isArray((await web('GET', `/leads/${lead.A}`, 'seller')).data.calls));

  // Notes and tags on a call, by the people who work the lead.
  const callId = row(ago(300)).id;
  assert.equal((await web('PATCH', `/phone-calls/${callId}`, 'seller', { note: 'Asked for the brochure', tags: ['brochure', 'hot', 'hot'] })).status, 200);
  assert.equal((await web('PATCH', `/phone-calls/${callId}`, 'outsider', { note: 'x' })).status, 404);
  assert.equal((await web('PATCH', `/phone-calls/${callId}`, 'seller', { tags: Array.from({ length: 9 }, (_, i) => `t${i}`) })).status, 400);
  const noted = (await web('GET', `/leads/${lead.A}/calls?page_size=200`, 'seller')).data.rows.find((c: any) => c.phone_call_id === callId);
  assert.deepEqual([noted.note, noted.tags], ['Asked for the brochure', ['brochure', 'hot']]);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'call.note' AND entity_id = ?`, String(callId)));
  // An unmatched call belongs to no lead, so only someone who manages recordings for that team can note it.
  const loose = h.db.get(`SELECT id FROM phone_calls WHERE match_status = 'unmatched' AND user_id = ? LIMIT 1`, h.ids.seller).id;
  assert.equal((await web('PATCH', `/phone-calls/${loose}`, 'seller', { note: 'x' })).status, 404);
  assert.equal((await web('PATCH', `/phone-calls/${loose}`, 'mgr', { note: 'Courier' })).status, 200);
});

test('a recording can be flagged for a manager, and every listen is on record', async () => {
  const filed = h.db.get('SELECT id FROM call_recordings WHERE lead_id = ?', lead.A).id;
  assert.equal((await web('POST', `/call-recordings/${filed}/flag`, 'seller', { reason: 'x' })).status, 400);
  assert.equal((await web('POST', `/call-recordings/${filed}/flag`, 'outsider', { reason: 'Not my lead' })).status, 404);
  assert.equal((await web('POST', `/call-recordings/${filed}/flag`, 'seller2', { reason: 'No permission' })).status, 403);
  assert.equal((await web('POST', `/call-recordings/${filed}/flag`, 'seller', { reason: 'Customer was upset about the price' })).status, 200);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'recording.flag' AND entity_id = ?`, String(filed)));
  assert.ok(h.db.get(`SELECT 1 AS x FROM notifications WHERE user_id = ? AND title = 'A call recording was flagged'`, h.ids.mgr), 'the manager above the employee is told');

  const flagged = (await web('GET', '/call-recordings?flagged=1', 'mgr')).data;
  assert.deepEqual([flagged.total, flagged.rows[0].id, flagged.rows[0].flagged, flagged.rows[0].flag_reason, flagged.rows[0].flagged_by_name, flagged.rows[0].lead.name],
    [1, filed, true, 'Customer was upset about the price', 'seller', 'Asha Buyer']);
  assert.equal((await web('GET', `/call-monitor/overview?${RANGE}`, 'mgr')).data.cards.flagged, 1);
  assert.equal((await web('GET', `/phone-calls?${RANGE}&recording=flagged`, 'mgr')).data.total, 1);
  assert.equal((await web('GET', `/leads/${lead.A}/calls?recording=with`, 'seller')).data.rows[0].recording.flagged, true);

  const access = await web('GET', `/call-recordings/${filed}/access`, 'mgr');
  assert.equal(access.status, 200);
  assert.ok(access.data.rows.some((r: any) => r.action === 'recording.play' && r.actor === 'seller'));
  assert.ok(access.data.rows.some((r: any) => r.action === 'recording.flag'));
  assert.equal((await web('GET', `/call-recordings/${filed}/access`, 'seller')).status, 403);

  assert.equal((await web('DELETE', `/call-recordings/${filed}/flag`, 'seller')).status, 403);
  assert.equal((await web('DELETE', `/call-recordings/${filed}/flag`, 'mgr')).status, 200);
  assert.equal((await web('GET', '/call-recordings?flagged=1', 'mgr')).data.total, 0);
  // The list can also be searched and narrowed.
  assert.equal((await web('GET', '/call-recordings?q=Asha', 'mgr')).data.total, 1);
  assert.equal((await web('GET', `/call-recordings?lead=${lead.A}&ai=none`, 'mgr')).data.total, 1);
  assert.equal((await web('GET', '/call-recordings?ai=done', 'mgr')).data.total, 0);
});

test('who may listen and download is switched by an admin, never by the people themselves', async () => {
  assert.equal((await web('GET', '/call-access', 'seller')).status, 403);
  assert.equal((await web('PUT', '/call-access/role/telecaller', 'seller', { listen: true })).status, 403);
  assert.equal((await web('PUT', '/call-access/role/telecaller', 'mgr', { listen: true })).status, 403, 'a manager who cannot manage users is refused too');

  const start = (await web('GET', '/call-access', 'admin')).data;
  const role = (r: string, data = start) => data.roles.find((x: any) => x.role === r);
  assert.deepEqual(role('admin'), { role: 'admin', label: 'Admin', listen: true, download: true, manage: true, monitor: true, locked: true });
  assert.deepEqual(role('telecaller'), { role: 'telecaller', label: 'Telecaller', listen: false, download: false, manage: false, monitor: false, locked: false });
  assert.deepEqual(role('closing_manager'), { role: 'closing_manager', label: 'Closing Manager', listen: false, download: false, manage: false, monitor: true, locked: false });
  // People whose own switches differ from their role are listed by name.
  assert.deepEqual(start.people.find((p: any) => p.name === 'mgr'), { user_id: h.ids.mgr, name: 'mgr', role: 'closing_manager', listen: true, download: false, manage: true, monitor: true });
  assert.ok(!start.people.some((p: any) => p.name === 'seller2'));

  // Grant: every telecaller may now listen (still only on leads they can see).
  const filedB = rec.saveRecording({ data: unique(1), lead_id: lead.B, call_id: null, user_id: h.ids.seller2, source: 'phone' }).id;
  assert.equal((await play(`/call-recordings/${filedB}/play`, 'seller2')).status, 403);
  assert.equal((await web('PUT', '/call-access/role/telecaller', 'admin', { listen: true })).status, 200);
  assert.equal(role('telecaller', (await web('GET', '/call-access', 'admin')).data).listen, true);
  assert.equal((await play(`/call-recordings/${filedB}/play`, 'seller2')).status, 200);
  assert.equal((await play(`/call-recordings/${filedB}/play?download=1`, 'seller2')).status, 403);
  assert.equal((await play(`/call-recordings/${filedB}/play`, 'counter')).status, 404, 'the switch does not widen which leads they see');
  const saved = h.db.getSetting('role_permissions', {}).telecaller;
  assert.ok(saved.includes('recording.listen') && saved.includes('lead.create') && !saved.includes('recording.download'), 'only the call switches changed');
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'permissions.role' ORDER BY id DESC`).detail, /call access: listen on/);
  // Revoke.
  assert.equal((await web('PUT', '/call-access/role/telecaller', 'admin', { listen: false, download: false })).status, 200);
  assert.equal((await play(`/call-recordings/${filedB}/play`, 'seller2')).status, 403);

  // Admins cannot be locked out, and a manager with user rights cannot switch on access for their own role.
  assert.equal((await web('PUT', '/call-access/role/admin', 'admin', { listen: false })).status, 400);
  assert.equal((await web('PUT', '/call-access/role/nobody', 'admin', { listen: true })).status, 400);
  await allow('mgr2', ['user.manage']);
  const self = await web('PUT', '/call-access/role/closing_manager', 'mgr2', { listen: true, download: true });
  assert.deepEqual([self.status, self.data.error], [403, 'You cannot change call access for your own role. Ask an admin.']);
  assert.equal(role('closing_manager', (await web('GET', '/call-access', 'admin')).data).listen, false);
  assert.equal((await play(`/call-recordings/${filedB}/play`, 'mgr2')).status, 403);
  await allow('mgr2', ['recording.manage', 'recording.listen']);
});

test('a phone can be checked for compatibility; the verdict is the server\'s own', async () => {
  // This phone's earlier calls reached the CRM ten minutes ago (times are kept to the second, so the test spaces them out).
  h.db.run(`UPDATE phone_calls SET created_at = datetime('now', '-10 minutes') WHERE user_id = ?`, h.ids.counter);
  // The phone says "compatible" but no test recording arrived. Calls did, so it is "calls only".
  const claim = await phone('POST', '/compat', {
    v: 2, claimed_status: 'compatible', manufacturer: 'samsung', model: 'SM-A356E', android_version: '15', sdk_int: 35, app_version: '2.0',
    dialer_package: 'com.samsung.android.dialer', dialer_label: 'Phone', recording_source: 'mediastore', recording_folder: 'Recordings/Call', recording_format: 'm4a',
    detection_delay_seconds: 12, upload_result: 'ok', checks: [{ key: 'call_log_permission', ok: true, detail: '' }, { key: 'recording_found', ok: true, detail: '' }],
  }, tok.counter);
  assert.deepEqual([claim.status, claim.data.status], [200, 'partial']);
  assert.ok(claim.data.reasons.some((r: string) => /No test recording reached the CRM/.test(r)));
  assert.equal(h.db.get('SELECT compat_status FROM call_devices WHERE id = ?', dev.counter).compat_status, 'partial');

  // A real test upload: kept apart, never shown in the review queue or the recordings list.
  const testAudio = audio1();
  assert.equal((await phone('POST', '/recordings/check', { v: 2, sha256: sha(testAudio), size: testAudio.length, started_ms: Date.now(), test: true }, tok.counter)).data.status, 'wanted');
  assert.equal((await phone('GET', `/recordings/test-status?sha256=${sha(testAudio)}`, undefined, tok.counter)).data.received, false);
  const sent = await phone('POST', `/recordings?${new URLSearchParams({ v: '2', sha256: sha(testAudio), started_ms: String(Date.now()), test: '1', filename: 'test.m4a' })}`, undefined, tok.counter, testAudio);
  assert.deepEqual([sent.status, sent.data.parked, sent.data.verified, sent.data.phone_call_id], [201, true, true, null]);
  assert.equal(h.db.get('SELECT purpose FROM call_recordings_parked WHERE id = ?', sent.data.id).purpose, 'test');
  const status = (await phone('GET', `/recordings/test-status?sha256=${sha(testAudio)}`, undefined, tok.counter)).data;
  assert.deepEqual([status.received, status.id, status.size, status.mime], [true, sent.data.id, testAudio.length, 'audio/wav']);
  assert.equal((await phone('GET', `/recordings/test-status?sha256=${sha(testAudio)}`, undefined, tok.seller)).data.received, false, 'only the phone that sent it');
  assert.equal((await web('GET', '/phone-calls/queue?kind=all', 'mgr2')).data.rows.filter((r: any) => r.recording).length, 0);
  assert.equal((await web('GET', '/call-recordings?state=all', 'admin')).data.rows.filter((r: any) => r.parked && r.id === sent.data.id).length, 0);

  const real = await phone('POST', '/compat', { v: 2, claimed_status: 'compatible', test_sha256: sha(testAudio), checks: [{ key: 'call_log_permission', ok: true, detail: '' }] }, tok.counter);
  assert.equal(real.data.status, 'compatible');
  const fresh = await signIn('outsider', 3);
  tok.outsider = fresh.data.token;
  dev.outsider = fresh.data.device.id;
  const none = await phone('POST', '/compat', { v: 2, claimed_status: 'compatible', test_sha256: sha(testAudio) }, tok.outsider);
  assert.equal(none.data.status, 'not_compatible', 'another phone\'s test upload proves nothing about this one');

  const detail = (await web('GET', `/call-devices/${dev.counter}`, 'mgr2')).data;
  assert.deepEqual([detail.device.compat_status, detail.history.length, detail.history[0].user_name, detail.reports.length], ['compatible', 1, 'counter', 2]);
  const report = detail.reports[0];
  assert.deepEqual([report.status, report.claimed_status, Object.keys(report.scenarios).length, report.scenarios.incoming_answered.result, report.scenarios.phone_restarted.evidence], ['compatible', 'compatible', 15, 'not_tested', '']);
  assert.equal(report.scenarios.incoming_answered.evidence, 'no call of this kind yet');
  assert.deepEqual([detail.reports[1].status, detail.reports[1].detection_delay_seconds, detail.reports[1].checks.length], ['partial', 12, 2]);
  // Evidence comes from real rows after the report; the result itself is set only by a person.
  await sync([aCall(Date.now(), 'incoming', '9700000009', 25)], tok.counter);
  const after = (await web('GET', `/call-devices/${dev.counter}/reports`, 'mgr2')).data.reports[0];
  assert.deepEqual([after.scenarios.incoming_answered.evidence, after.scenarios.short_call.evidence, after.scenarios.incoming_answered.result], ['1 call, 0 recordings', '1 call, 0 recordings', 'not_tested']);
  assert.equal((await web('PATCH', `/call-device-reports/${report.id}`, 'mgr', { scenarios: { incoming_answered: { result: 'pass' } } })).status, 404, 'not their team\'s phone');
  assert.equal((await web('PATCH', `/call-device-reports/${report.id}`, 'mgr2', { scenarios: { made_up: { result: 'pass' } } })).status, 400);
  assert.equal((await web('PATCH', `/call-device-reports/${report.id}`, 'mgr2', { scenarios: { incoming_answered: { result: 'pass', note: 'Checked on the Samsung' } }, notes: 'Pilot phone' })).status, 200);
  const marked = (await web('GET', `/call-devices/${dev.counter}/reports`, 'mgr2')).data.reports[0];
  assert.deepEqual([marked.scenarios.incoming_answered.result, marked.scenarios.incoming_answered.note, marked.scenarios.short_call.result, marked.notes], ['pass', 'Checked on the Samsung', 'not_tested', 'Pilot phone']);
  // Battery use and background behaviour are written down by a person after a day with the phone.
  assert.deepEqual([marked.battery_impact, marked.background_reliability], ['', '']);
  assert.equal((await web('PATCH', `/call-device-reports/${report.id}`, 'mgr2', { battery_impact: 'About 4% over a working day', background_reliability: 'Still syncing the next morning' })).status, 200);
  const day = (await web('GET', `/call-devices/${dev.counter}/reports`, 'mgr2')).data.reports[0];
  assert.deepEqual([day.battery_impact, day.background_reliability, day.notes, day.scenarios.incoming_answered.result], ['About 4% over a working day', 'Still syncing the next morning', 'Pilot phone', 'pass']);
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'callsync.report_update' ORDER BY id DESC`).detail, /battery impact, background reliability/);

  // If the same file later turns out to be a real call, the one stored copy is given its real place.
  h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Tara Test', '+919700000010', 'Manual', ?)`, h.ids.counter);
  const realCall = aCall(ago(90), 'incoming', '9700000010', 31);
  const promoted = await upload(testAudio, realCall, tok.counter);
  assert.deepEqual([promoted.status, promoted.data.duplicate, promoted.data.parked, promoted.data.match_status], [200, true, false, 'matched']);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE file_hash = ?', sha(testAudio)).n, 0);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings WHERE file_hash = ?', sha(testAudio)).n, 1);
});

test('upload limits: a file over the admin\'s size limit, and a full server', async () => {
  const big = unique(70); // a little over 1 MB
  assert.ok(big.length > 1024 * 1024);
  const call = aCall(ago(205), 'incoming', A, 70);
  assert.equal((await web('PUT', '/call-settings', 'admin', { max_upload_mb: 1 })).status, 200);
  const asked = await check(big, call);
  assert.deepEqual([asked.data.status, asked.data.reason], ['too_large', 'This recording is over the 1 MB limit.']);
  assert.equal((await upload(big, call)).status, 413);
  assert.equal((await web('PUT', '/call-settings', 'admin', { max_upload_mb: 60 })).status, 200);

  const { config } = await import('../server/config.ts');
  config.storageLimitMb = 0.0001;
  try {
    assert.equal((await check(big, call)).data.status, 'storage_full');
    assert.equal((await upload(big, call)).status, 507);
  } finally {
    config.storageLimitMb = 0;
  }
  assert.equal((await check(big, call)).data.status, 'wanted');
  const ok = await upload(big, call);
  assert.deepEqual([ok.status, ok.data.parked, ok.data.match_status], [201, false, 'matched']);
  assert.equal(h.db.get('SELECT lead_id FROM call_recordings WHERE id = ?', ok.data.id).lead_id, lead.A);
});

test('erasing a lead also removes its recordings, other numbers and the number on its calls', async () => {
  const number = '9000066666';
  const erased = h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Esha Erase', ?, 'Website', ?)`, `+91${number}`, h.ids.seller).id;
  const call = aCall(ago(200), 'incoming', number, 80);
  await sync([call]);
  const audio = audio1();
  const saved = await upload(audio, call);
  assert.deepEqual([saved.status, saved.data.parked], [201, false]);
  assert.equal((await web('POST', `/leads/${erased}/phones`, 'seller', { phone: '9000066667' })).status, 201);
  await web('PATCH', `/phone-calls/${row(ago(200)).id}`, 'seller', { note: 'Private detail', tags: ['vip'] });
  const file = join(dir, 'recordings', h.db.get('SELECT storage_name FROM call_recordings WHERE id = ?', saved.data.id).storage_name);
  assert.ok(existsSync(file));

  assert.equal((await web('POST', `/leads/${erased}/erase`, 'admin')).status, 200);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings WHERE lead_id = ?', erased).n, 0);
  assert.ok(!existsSync(file), 'the audio file is gone from the disk');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM lead_phones WHERE lead_id = ?', erased).n, 0);
  const kept = h.db.get('SELECT * FROM phone_calls WHERE lead_id = ?', erased);
  assert.deepEqual([kept.number, kept.number_raw, kept.note, kept.tags, kept.duration_seconds, kept.recording_status], ['', 'erased', '', '[]', 80, 'deleted'], 'the count stays, the person does not');
  // The phone sends its recent calls again at the next sync. The erased number must not come back.
  const resent = await sync([call]);
  assert.deepEqual([resent.data.stored, resent.data.duplicates], [0, 1]);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM phone_calls WHERE number LIKE ? OR number_raw LIKE ?', `%${number}%`, `%${number}%`).n, 0);
  assert.equal((await check(audio, call)).data.status, 'not_needed', 'and its recording is not taken again');
});

test('old recordings are deleted after the retention period, parked ones too, and test files after a week', async () => {
  const call = aCall(ago(195), 'incoming', '9866600001', 22);
  await sync([call]);
  const waiting = await upload(audio1(), call);
  assert.equal(waiting.data.parked, true);
  const testFile = audio1();
  const t = await phone('POST', `/recordings?${new URLSearchParams({ v: '2', sha256: sha(testFile), started_ms: String(Date.now()), test: '1' })}`, undefined, tok.seller, testFile);
  assert.equal(t.status, 201);

  // Test files go after 7 days even when real recordings are kept for ever.
  h.db.run(`UPDATE call_recordings_parked SET created_at = datetime('now', '-8 days') WHERE id = ?`, t.data.id);
  assert.equal(h.db.getSetting('recording_retention_days', 0), 0);
  rec.purgeOldRecordings();
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE id = ?', t.data.id).n, 0);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE id = ?', waiting.data.id).n, 1);

  h.db.run(`UPDATE call_recordings_parked SET created_at = datetime('now', '-40 days') WHERE id = ?`, waiting.data.id);
  const file = join(dir, 'recordings', h.db.get('SELECT storage_name FROM call_recordings_parked WHERE id = ?', waiting.data.id).storage_name);
  assert.equal((await web('PUT', '/call-settings', 'admin', { retention_days: 30 })).status, 200);
  h.db.setSetting('recording_purge_last', '');
  const filedBefore = h.db.get('SELECT COUNT(*) n FROM call_recordings').n;
  assert.equal(rec.purgeOldRecordings(), 0, 'nothing on a lead is that old');
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings').n, filedBefore);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_recordings_parked WHERE id = ?', waiting.data.id).n, 0);
  assert.ok(!existsSync(file));
  assert.equal(row(ago(195)).recording_status, 'deleted');
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'recording.purge' ORDER BY id DESC`).detail, /1 waiting for review/);
  assert.equal((await web('PUT', '/call-settings', 'admin', { retention_days: 0 })).status, 200);
});

test('the phone app file: uploaded by someone who manages phones, downloaded only when signed in', async () => {
  const send = (who: string, query: string, body: Buffer) => fetch(`${h.base}/api/call-app/apk?${query}`, { method: 'POST', headers: { cookie: h.cookie(who), 'Content-Type': 'application/octet-stream' }, body: new Uint8Array(body) });
  const apk = Buffer.concat([Buffer.from('PK\u0003\u0004'), Buffer.alloc(4096, 7)]);
  assert.deepEqual((await web('GET', '/call-app', 'seller')).data, { app: null });
  assert.equal((await play('/call-app/download', 'seller')).status, 404);
  assert.deepEqual((await phone('GET', '/app-info')).data, { latest_version_code: 0, latest_version_name: '', download_path: '/api/call-app/download', size: 0, sha256: '' });
  assert.equal((await send('seller', 'version_name=2.0&version_code=2', apk)).status, 403);
  assert.equal((await send('admin', 'version_name=2.0&version_code=2', Buffer.alloc(4096, 1))).status, 400, 'not an Android app');
  assert.equal((await send('admin', 'version_name=2.0', apk)).status, 400);
  const ok = await send('admin', 'version_name=2.0&version_code=2', apk);
  assert.equal(ok.status, 201);
  assert.deepEqual((({ version_name, version_code, size, sha256, uploaded_by }) => [version_name, version_code, size, sha256, uploaded_by])((await ok.json()).app), ['2.0', 2, apk.length, sha(apk), 'Administrator']);
  assert.equal((await send('admin', 'version_name=2.0b&version_code=2', apk)).status, 400, 'the version code must go up');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'callsync.app_upload'`));
  const info = (await phone('GET', '/app-info')).data;
  assert.deepEqual([info.latest_version_code, info.latest_version_name, info.size, info.sha256], [2, '2.0', apk.length, sha(apk)]);
  assert.equal((await phone('POST', '/heartbeat', { v: 2 })).data.app.latest_version_code, 2);
  const got = await play('/call-app/download', 'seller');
  assert.equal(got.status, 200);
  assert.match(got.headers.get('content-disposition') ?? '', /CRM-Call-Sync-2\.0\.apk/);
  assert.equal(sha(Buffer.from(await got.arrayBuffer())), sha(apk));
  assert.equal((await play('/call-app/download', '')).status, 401);
  // The phone app's update button opens this address in the phone's browser. Not signed in, a person gets a
  // plain page saying what to do, and no file. Signed in, the same address downloads the app.
  const page = await fetch(`${h.base}/api/call-app/download`, { headers: { accept: 'text/html,application/xhtml+xml' } });
  const html = await page.text();
  assert.deepEqual([page.status, (page.headers.get('content-type') ?? '').startsWith('text/html')], [401, true]);
  assert.match(html, /Sign in first/);
  assert.ok(html.length < 3000, 'a short page, not the app file');
  const signedIn = await fetch(`${h.base}/api/call-app/download`, { headers: { accept: 'text/html,application/xhtml+xml', cookie: h.cookie('seller') } });
  assert.equal(signedIn.status, 200);
  assert.equal(sha(Buffer.from(await signedIn.arrayBuffer())), sha(apk));
});

test('one phone, one employee: switch off, allow again, unlink', async () => {
  const signed = await signIn('seller2', 4);
  tok.seller2 = signed.data.token;
  dev.seller2 = signed.data.device.id;
  // A second employee cannot sign in on a phone that is assigned to someone, even after a reinstall (new install key, same phone).
  const second = await signIn('counter', 4, { key: 'install-reinstalled-99' });
  assert.deepEqual([second.status, second.data.error], [409, 'This phone is assigned to seller2. Ask an admin to unlink it first.']);
  assert.equal(h.db.get('SELECT COUNT(*) n FROM call_devices WHERE phone_uid = ?', 'android-id-4').n, 1);

  // Switched off: the token stops at once and signing in is refused, for anyone, until an admin allows it again.
  assert.equal((await web('POST', `/call-devices/${dev.seller2}/disable`, 'seller')).status, 403);
  assert.equal((await web('POST', `/call-devices/${dev.seller2}/enable`, 'admin')).status, 400, 'only a switched-off phone can be allowed again');
  assert.equal((await web('POST', `/call-devices/${dev.seller2}/disable`, 'admin')).status, 200);
  assert.equal((await phone('GET', '/status', undefined, tok.seller2)).status, 401);
  assert.equal((await sync([aCall(ago(50), 'incoming', A, 5)], tok.seller2)).status, 401);
  const refused = await signIn('seller2', 4);
  assert.deepEqual([refused.status, refused.data.error], [403, 'This phone was switched off by an admin. Ask them to allow it again.']);
  assert.equal((await signIn('counter', 4, { key: 'install-reinstalled-99' })).status, 403);
  assert.ok(h.db.get('SELECT released_at FROM call_devices WHERE id = ?', dev.seller2).released_at);
  assert.equal((await web('POST', `/call-devices/${dev.seller2}/enable`, 'admin')).status, 200);
  assert.equal((await phone('GET', '/status', undefined, tok.seller2)).status, 401, 'allowing again does not revive the old token');
  const back = await signIn('seller2', 4);
  assert.equal(back.status, 200);
  tok.seller2 = back.data.token;
  for (const action of ['callsync.device_disabled', 'callsync.device_enabled', 'callsync.login_refused']) assert.ok(h.db.get('SELECT 1 AS x FROM audit_log WHERE action = ?', action), action);

  // Unlinked: the token is dead and the phone is free for anyone.
  assert.equal((await web('POST', `/call-devices/${dev.seller2}/unlink`, 'admin')).status, 200);
  assert.equal((await phone('GET', '/status', undefined, tok.seller2)).status, 401);
  assert.equal(h.db.get('SELECT status FROM call_devices WHERE id = ?', dev.seller2).status, 'unlinked');
  const taken = await signIn('counter', 4, { key: 'install-reinstalled-99' });
  assert.equal(taken.status, 200);
  assert.equal(h.db.get('SELECT phone_uid FROM call_devices WHERE id = ?', taken.data.device.id).phone_uid, 'android-id-4', 'still the same physical phone');
  assert.equal((await web('POST', `/call-devices/${taken.data.device.id}/unlink`, 'admin')).status, 200);
  assert.equal((await web('POST', '/call-devices/98765/unlink', 'admin')).status, 404);

  // An account that is paused stops its phone too.
  h.db.run(`UPDATE users SET status = 'paused' WHERE id = ?`, h.ids.outsider);
  assert.equal((await phone('GET', '/status', undefined, tok.outsider)).status, 401);
  h.db.run(`UPDATE users SET status = 'active' WHERE id = ?`, h.ids.outsider);
  assert.equal((await phone('GET', '/status', undefined, tok.outsider)).status, 200);
});

test('a phone can be handed to another employee without signing in again, and earlier calls stay with the first one', async () => {
  // seller has had this phone for two days.
  h.db.run(`UPDATE call_devices SET assigned_at = datetime('now', '-2 days') WHERE id = ?`, dev.seller);
  assert.equal((await web('POST', `/call-devices/${dev.seller}/reassign`, 'admin', { user_id: h.ids.seller })).status, 400, 'already theirs');
  assert.equal((await web('POST', `/call-devices/${dev.seller}/reassign`, 'admin', { user_id: 99999 })).status, 400);
  assert.equal((await web('POST', `/call-devices/${dev.seller}/reassign`, 'mgr2', { user_id: h.ids.counter })).status, 404);
  await allow('mgr', ['recording.manage']);
  const outside = await web('POST', `/call-devices/${dev.seller}/reassign`, 'mgr', { user_id: h.ids.counter });
  assert.deepEqual([outside.status, outside.data.error], [400, 'You can only give a phone to someone on your own team.']);
  assert.equal((await web('POST', `/call-devices/${dev.seller}/reassign`, 'seller', { user_id: h.ids.seller2 })).status, 403);
  const moved = await web('POST', `/call-devices/${dev.seller}/reassign`, 'admin', { user_id: h.ids.seller2 });
  assert.equal(moved.status, 200);
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'callsync.device_reassigned'`).detail, /from seller to seller2/);

  // The same token keeps working and now belongs to the new employee.
  const status = await phone('GET', '/status');
  assert.deepEqual([status.status, status.data.user.name], [200, 'seller2']);
  assert.notEqual(status.data.device.id, dev.seller);
  assert.equal((await phone('POST', '/heartbeat', { v: 2 })).data.user.name, 'seller2');
  const old = h.db.get('SELECT status, released_at FROM call_devices WHERE id = ?', dev.seller);
  assert.ok(old.status === 'unlinked' && old.released_at);
  const detail = (await web('GET', `/call-devices/${status.data.device.id}`, 'admin')).data;
  assert.deepEqual(detail.history.map((x: any) => [x.user_name, x.status]), [['seller2', 'active'], ['seller', 'unlinked']]);
  assert.equal(detail.device.phone_uid, 'android-id-1');

  // A call made an hour ago, sent only now, still belongs to the person who made it.
  const fresh = Math.floor(Date.now() / 1000) * 1000 + 1000;
  await sync([aCall(ago(60), 'incoming', '9877700001', 30), aCall(fresh, 'incoming', '9877700002', 30)]);
  assert.equal(row(ago(60)).user_id, h.ids.seller);
  assert.equal(row(fresh).user_id, h.ids.seller2);
  // And calls already stored are not stored again under the new name.
  assert.deepEqual((await sync([aCall(ago(300), 'incoming', A, 120)])).data.duplicates, 1);
  assert.equal(row(ago(300)).user_id, h.ids.seller);
});

test('signing out on the phone ends its token', async () => {
  assert.equal((await phone('POST', '/logout', undefined, tok.counter)).status, 200);
  assert.equal((await phone('GET', '/status', undefined, tok.counter)).status, 401);
  const d = h.db.get('SELECT status, released_at FROM call_devices WHERE id = ?', dev.counter);
  assert.ok(d.status === 'signed_out' && d.released_at);
  assert.equal((await phone('POST', '/calls', { v: 2, calls: [] }, '')).status, 401);
});
