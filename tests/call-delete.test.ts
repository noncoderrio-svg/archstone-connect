// Admin delete for the call system (docs/CALL-DELETE-BRIEF.md): every delete goes to a 30-day Trash,
// disappears from every list, count and player, comes back exactly on restore, and is removed for good
// (files too) only after 30 days or when the Trash is emptied. Leads and the audit log are never touched.
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('calldelete');
let h: Harness;
let rec: typeof import('../server/services/recordings.ts');
let trash: typeof import('../server/services/callTrash.ts');
let dataDir: () => string;
let adminName = '';

const PASSWORD = 'Str0ng-test-password';
const NOW = Date.now();
const RANGE = `from=${encodeURIComponent(new Date(NOW - 60 * 86_400_000).toISOString())}&to=${encodeURIComponent(new Date(NOW + 86_400_000).toISOString())}`;
const stored = (ms: number) => new Date(ms).toISOString().slice(0, 19).replace('T', ' ');

const web = (method: string, path: string, who: string, body?: unknown) => h.call(method, `/api${path}`, who, body);
const raw = (path: string, who: string) => fetch(`${h.base}/api${path}`, { headers: { cookie: h.cookie(who) } });
const phone = (path: string, token: string) => fetch(`${h.base}/api/call-sync${path}`, { headers: { Authorization: `Bearer ${token}` } });
const count = (sql: string, ...p: unknown[]) => h.db.get(sql, ...p).n as number;

const lead: Record<string, number> = {};
const dev: Record<string, number> = {};
const tok: Record<string, string> = {};
let nextMin = 10;

const unique = (seconds = 1) => {
  const wav = rec.sampleRecording(seconds);
  randomBytes(32).copy(wav, 44);
  return wav;
};

async function signIn(who: string, n: number) {
  const r = await fetch(`${h.base}/api/call-sync/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: `${who}@test.local`, password: PASSWORD, v: 2, device: { key: `install-${n}-abcdef`, android_id: `android-id-${n}`, name: `Phone ${n}`, manufacturer: 'samsung', model: 'SM-A356E', android_version: '15', sdk_int: 35, app_version: '2.0', app_version_code: 2 } }),
  });
  assert.equal(r.status, 200);
  const data: any = await r.json();
  tok[who] = data.token;
  dev[who] = data.device.id;
}

interface Made { call: number; rec: number | null; parked: number | null }
/** A call on a phone, with a recording on its lead (or parked, when it has no lead), made the way the server stores them. */
function seed(who: string, o: { lead?: string; recording?: boolean; type?: string; daysAgo?: number; number?: string; ai?: boolean } = {}): Made {
  const started = NOW - (o.daysAgo ?? 0) * 86_400_000 - (nextMin += 3) * 60_000;
  const startedS = Math.floor(started / 1000);
  const leadId = o.lead ? lead[o.lead] : null;
  const device = h.db.get('SELECT id, phone_uid FROM call_devices WHERE id = ?', dev[who]);
  const number = o.number ?? `+9190000${String(Math.floor(Math.random() * 90000) + 10000)}`;
  const call = h.db.run(
    `INSERT INTO phone_calls(device_id, phone_uid, user_id, origin, type, answered, number, number_raw, started_at, started_s, duration_seconds, lead_id, match_status, match_method, recording_status)
     VALUES(?, ?, ?, 'log', ?, 1, ?, ?, ?, ?, 60, ?, ?, ?, 'none')`,
    device.id, device.phone_uid, h.ids[who], o.type ?? 'incoming', number, number, stored(startedS * 1000), startedS, leadId, leadId ? 'matched' : 'unmatched', leadId ? 'number' : '',
  ).id as number;
  let recId: number | null = null;
  let parkedId: number | null = null;
  if (o.recording !== false) {
    const common = { data: unique(), user_id: h.ids[who], device_id: device.id, duration_seconds: 60, recorded_at: stored(startedS * 1000) };
    if (leadId) {
      recId = rec.saveRecording({ ...common, lead_id: leadId, call_id: null, source: 'phone', phone_call_id: call }).id;
      h.db.run(`UPDATE phone_calls SET recording_status = 'uploaded' WHERE id = ?`, call);
      if (o.ai) {
        const job = h.db.run(`INSERT INTO call_ai(recording_id, lead_id, phone_call_id, status, step, summary, transcript, simulated) VALUES(?, ?, ?, 'done', 'full', 'They want a 2 BHK.', '{"segments":[]}', 1)`, recId, leadId, call).id;
        h.db.run(`INSERT INTO call_ai_suggestions(call_ai_id, lead_id, kind, payload) VALUES(?, ?, 'task', '{}')`, job, leadId);
      }
    } else {
      parkedId = rec.parkRecording({ ...common, phone_call_id: call, purpose: 'review' }).id;
      h.db.run(`UPDATE phone_calls SET recording_status = 'parked' WHERE id = ?`, call);
    }
  }
  if (leadId) h.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id, created_at) VALUES(?, 'phone_call', 'Incoming call, 1m', 'From the company phone', ?, ?)`, leadId, h.ids[who], stored(startedS * 1000));
  return { call, rec: recId, parked: parkedId };
}

const callList = async (who = 'admin', extra = '') => (await web('GET', `/phone-calls?${RANGE}&page_size=200${extra}`, who)).data;
const recList = async (who = 'admin', extra = '') => (await web('GET', `/call-recordings?${RANGE}&state=all&page_size=200${extra}`, who)).data;
const leadCalls = async (leadKey: string) => (await web('GET', `/leads/${lead[leadKey]}/calls`, 'admin')).data;
const trashItems = async () => (await web('GET', '/call-trash', 'admin')).data;
const del = (path: string, body: unknown, who = 'admin') => web('POST', path, who, body);
const fileOf = (table: string, id: number) => join(dataDir(), 'recordings', h.db.get(`SELECT storage_name FROM ${table} WHERE id = ?`, id).storage_name);

before(async () => {
  h = await startHarness(dir);
  rec = await import('../server/services/recordings.ts');
  trash = await import('../server/services/callTrash.ts');
  dataDir = (await import('../server/services/secrets.ts')).dataDir;
  adminName = (await web('GET', '/auth/me', 'admin')).data.user.name;
  await h.addUser('mgr', 'closing_manager');
  await h.addUser('seller', 'telecaller');
  await h.addUser('seller2', 'telecaller');
  await h.addUser('outsider', 'telecaller');
  await h.addUser('bulk', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id IN (?, ?)', h.ids.mgr, h.ids.seller, h.ids.seller2);
  const add = (name: string, number: string, owner: string) => h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES(?, ?, 'Meta Ads', ?)`, name, number, h.ids[owner]).id;
  lead.A = add('Asha Buyer', '+919000011111', 'seller');
  lead.B = add('Bina Buyer', '+919000022222', 'seller2');
  lead.C = add('Chirag Other', '+919000033333', 'outsider');
  for (const [i, who] of ['seller', 'seller2', 'outsider', 'bulk'].entries()) await signIn(who, i + 1);
});
after(() => h.stop());

test('only an admin holds the delete permission, and everyone else is refused on every route', async () => {
  const { PERMISSIONS, ACTIONS, ADDED_ACTIONS } = await import('../shared/domain.ts');
  assert.ok(ACTIONS.includes('calls.delete'));
  assert.ok(PERMISSIONS.admin.includes('calls.delete'));
  for (const role of ['site_head', 'sourcing_manager', 'closing_manager', 'payment_followup', 'telecaller'] as const) assert.ok(!PERMISSIONS[role].includes('calls.delete'), role);
  assert.ok(ADDED_ACTIONS.some((a) => a.actions.includes('calls.delete')), 'rolled out through the added-permissions list');

  const made = seed('seller', { lead: 'A', ai: true });
  for (const who of ['mgr', 'seller']) {
    assert.equal((await del('/call-delete/recordings', { refs: [`r${made.rec}`] }, who)).status, 403, who);
    assert.equal((await del('/call-delete/recordings', { refs: [`r${made.rec}`], dry_run: true }, who)).status, 403, who);
    assert.equal((await del('/call-delete/calls', { ids: [made.call] }, who)).status, 403, who);
    assert.equal((await del(`/call-delete/phones/${dev.seller}`, {}, who)).status, 403, who);
    assert.equal((await del(`/call-delete/ai/${made.rec}`, {}, who)).status, 403, who);
    assert.equal((await del('/call-delete/app', {}, who)).status, 403, who);
    assert.equal((await web('GET', '/call-trash', who)).status, 403, who);
    assert.equal((await del('/call-trash/restore', { items: [{ kind: 'call', id: made.call }] }, who)).status, 403, who);
    assert.equal((await del('/call-trash/purge', { confirm: 'DELETE' }, who)).status, 403, who);
  }
  // The older delete route still needs recording.manage, so a seller cannot use it either.
  assert.equal((await web('DELETE', `/call-recordings/${made.rec}`, 'seller')).status, 403);
  assert.equal(count('SELECT COUNT(*) n FROM call_recordings WHERE deleted_at IS NOT NULL'), 0, 'every refusal changed nothing');
  assert.equal(count(`SELECT COUNT(*) n FROM audit_log WHERE action IN ('recording.delete', 'call.delete')`), 0);

  // The Access tab shows the switch and an admin can hand it to a role; a manager given it works only on their own team.
  const access = (await web('GET', '/call-delete-access', 'admin')).data;
  assert.equal(access.roles.find((r: any) => r.role === 'closing_manager').delete, false);
  assert.equal(access.roles.find((r: any) => r.role === 'admin').delete, true);
  assert.equal((await web('GET', '/call-delete-access', 'mgr')).status, 403);
  assert.equal((await web('PUT', '/call-delete-access/role/closing_manager', 'mgr', { delete: true })).status, 403, 'a manager cannot give themselves the switch');
  assert.equal((await web('PUT', '/call-delete-access/role/admin', 'admin', { delete: false })).status, 400);
  assert.equal((await web('PUT', '/call-delete-access/role/closing_manager', 'admin', { delete: true })).status, 200);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'permissions.role' AND detail LIKE '%delete on%'`), 'audited');
  assert.equal((await web('PUT', '/call-access/role/closing_manager', 'admin', { manage: true, monitor: true })).status, 200);
  const other = seed('outsider', { lead: 'C' });
  assert.equal((await del('/call-delete/calls', { ids: [other.call] }, 'mgr')).status, 404, 'another team\'s call answers like one that does not exist');
  assert.equal((await del('/call-delete/calls', { ids: [made.call], dry_run: true }, 'mgr')).status, 200, 'their own team\'s call counts');
  assert.equal((await web('PUT', '/call-delete-access/role/closing_manager', 'admin', { delete: false })).status, 200);
  assert.equal((await web('PUT', '/call-access/role/closing_manager', 'admin', { manage: false, monitor: false })).status, 200);
  assert.equal((await del('/call-delete/calls', { ids: [made.call] }, 'mgr')).status, 403, 'switched off again');
});

test('a recording goes to the Trash: gone from lists, counts and play, the call stays, and restore brings it back', async () => {
  const made = seed('seller', { lead: 'A', ai: true });
  const callRow = () => h.db.get('SELECT * FROM phone_calls WHERE id = ?', made.call);
  const before = await recList();
  assert.ok(before.rows.some((r: any) => r.id === made.rec));
  const storageBefore = (await web('GET', `/call-monitor/overview?${RANGE}`, 'admin')).data.storage;
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 200);
  const file = fileOf('call_recordings', made.rec!);

  const preview = await del('/call-delete/recordings', { refs: [`r${made.rec}`], dry_run: true });
  assert.deepEqual([preview.data.count, preview.data.recordings, preview.data.ai, preview.data.needs_typing], [1, 1, 1, false]);
  assert.ok(preview.data.bytes > 0);
  assert.equal(count('SELECT COUNT(*) n FROM call_recordings WHERE id = ? AND deleted_at IS NULL', made.rec), 1, 'a count changes nothing');

  const gone = await del('/call-delete/recordings', { refs: [`r${made.rec}`] });
  assert.equal(gone.status, 200);
  assert.equal(gone.data.count, 1);
  assert.deepEqual(gone.data.items, [{ kind: 'recording', id: made.rec }]);

  assert.ok(!(await recList()).rows.some((r: any) => r.id === made.rec), 'not in the recordings list');
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 404, 'cannot play');
  assert.equal((await raw(`/call-recordings/${made.rec}/play?download=1`, 'admin')).status, 404, 'cannot download');
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).status, 404, 'AI results unreachable');
  assert.equal((await web('POST', `/call-ai/recordings/${made.rec}/analyse`, 'admin', {})).status, 404, 'cannot send it to AI');
  assert.equal((await web('POST', `/call-recordings/${made.rec}/flag`, 'admin', { reason: 'check this' })).status, 404);
  const storageNow = (await web('GET', `/call-monitor/overview?${RANGE}`, 'admin')).data.storage;
  assert.equal(storageNow.recordings, storageBefore.recordings - 1, 'storage numbers update at once');
  assert.ok(storageNow.bytes < storageBefore.bytes);
  assert.ok(existsSync(file), 'the file waits on disk for the 30 days');

  // The call itself stays, marked as having lost its recording, and says who did it.
  const shown = (await callList()).rows.find((c: any) => c.phone_call_id === made.call);
  assert.ok(shown, 'the call entry stays');
  assert.equal(shown.recording, null);
  assert.equal(shown.recording_status, 'deleted');
  assert.equal(shown.recording_deleted_by, adminName);
  assert.equal(callRow().recording_deleted_by, h.ids.admin);
  const onLead = (await leadCalls('A')).rows.find((c: any) => c.phone_call_id === made.call);
  assert.equal(onLead.recording, null);
  assert.equal(onLead.recording_deleted_by, adminName);

  const item = (await trashItems()).items.find((i: any) => i.kind === 'recording' && i.id === made.rec);
  assert.ok(item && item.days_left === 30 && item.bytes > 0 && item.also === 'with its AI results');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'recording.delete' AND entity = 'call_recording' AND entity_id = ? AND actor_id = ?`, String(made.rec), h.ids.admin), 'audited');

  const back = await del('/call-trash/restore', { items: [{ kind: 'recording', id: made.rec }] });
  assert.deepEqual([back.status, back.data.restored], [200, 1]);
  assert.ok((await recList()).rows.some((r: any) => r.id === made.rec));
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 200);
  assert.equal(callRow().recording_status, 'uploaded');
  assert.equal(callRow().recording_deleted_by, null);
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).data.job.status, 'done', 'its AI results came back with it');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'calls.restore' AND entity_id = ?`, String(made.rec)), 'restore is audited');
  assert.equal((await trashItems()).items.some((i: any) => i.id === made.rec && i.kind === 'recording'), false);

  // The older single-recording delete (recording.manage) still works, and now also goes to the Trash.
  assert.equal((await web('DELETE', `/call-recordings/${made.rec}`, 'admin')).status, 200);
  assert.equal(count('SELECT COUNT(*) n FROM call_recordings WHERE id = ?', made.rec), 1, 'the row is still there');
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 404);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'recording', id: made.rec }] })).status, 200);

  // A parked recording (no lead yet) works the same way, from the same route.
  const waiting = seed('seller', {});
  assert.ok((await recList()).rows.some((r: any) => r.ref === `p${waiting.parked}`));
  assert.equal((await del('/call-delete/recordings', { refs: [`p${waiting.parked}`] })).status, 200);
  assert.ok(!(await recList()).rows.some((r: any) => r.ref === `p${waiting.parked}`));
  assert.equal((await raw(`/call-recordings/parked/${waiting.parked}/play`, 'admin')).status, 404);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'parked', id: waiting.parked }] })).status, 200);
  assert.equal((await raw(`/call-recordings/parked/${waiting.parked}/play`, 'admin')).status, 200);

  // Ids that do not exist, or were already deleted, are never trusted.
  assert.equal((await del('/call-delete/recordings', { refs: ['r999999'] })).status, 404);
  assert.equal((await del('/call-delete/recordings', { refs: ['x12'] })).status, 400);
  assert.equal((await del('/call-delete/recordings', {})).status, 400);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'recording', id: 999999 }] })).status, 404);
});

test('a call entry goes to the Trash with its recording and AI results, and comes back exactly', async () => {
  const made = seed('seller2', { lead: 'B', ai: true });
  const totals = async () => ({
    calls: (await callList()).total,
    overview: (await web('GET', `/call-monitor/overview?${RANGE}`, 'admin')).data.cards.total,
    lead: (await leadCalls('B')).counts,
    recordings: (await recList()).total,
    storage: (await web('GET', `/call-monitor/overview?${RANGE}`, 'admin')).data.storage.recordings,
  });
  const before = await totals();
  const timeline = () => (h.db.all('SELECT id FROM activities WHERE lead_id = ? AND hidden_at IS NULL AND type = ?', lead.B, 'phone_call') as any[]).length;
  const timelineBefore = timeline();
  assert.equal((await web('GET', `/leads/${lead.B}`, 'admin')).data.timeline.filter((t: any) => t.type === 'phone_call').length, timelineBefore);

  const preview = await del('/call-delete/calls', { ids: [made.call], dry_run: true });
  assert.deepEqual([preview.data.count, preview.data.recordings, preview.data.ai], [1, 1, 1]);
  const gone = await del('/call-delete/calls', { ids: [made.call] });
  assert.equal(gone.status, 200);

  const after = await totals();
  assert.equal(after.calls, before.calls - 1);
  assert.equal(after.overview, before.overview - 1, 'the dashboard number drops');
  assert.equal(after.lead.total, before.lead.total - 1, 'and so does the lead\'s own call count');
  assert.equal(after.recordings, before.recordings - 1);
  assert.equal(after.storage, before.storage - 1);
  assert.equal((await web('GET', `/phone-calls/${made.call}`, 'admin')).status, 404);
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 404);
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).status, 404);
  assert.equal((await web('POST', `/phone-calls/${made.call}/dismiss`, 'admin', { reason: 'other' })).status, 404, 'a deleted call cannot be worked on');
  assert.equal(timeline(), timelineBefore - 1, 'its line on the lead\'s timeline is hidden');
  assert.equal((await web('GET', `/leads/${lead.B}`, 'admin')).data.timeline.filter((t: any) => t.type === 'phone_call').length, timelineBefore - 1);
  assert.equal((await web('GET', '/call-ai/jobs', 'admin')).data.rows.some((j: any) => j.recording_id === made.rec), false);
  assert.equal(count('SELECT COUNT(*) n FROM leads WHERE id = ? AND deleted_at IS NULL', lead.B), 1, 'the lead is untouched');
  // The same call sent again by the phone does not bring it back.
  const dup = await fetch(`${h.base}/api/call-sync/calls`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${tok.seller2}` },
    body: JSON.stringify({ v: 2, calls: [{ started_ms: h.db.get('SELECT started_s FROM phone_calls WHERE id = ?', made.call).started_s * 1000, type: 'incoming', number: h.db.get('SELECT number_raw FROM phone_calls WHERE id = ?', made.call).number_raw, duration_seconds: 60 }] }),
  });
  assert.equal(dup.status, 200);
  assert.equal((await callList()).total, after.calls);

  const item = (await trashItems()).items.find((i: any) => i.kind === 'call' && i.id === made.call);
  assert.ok(item && item.also === 'with 1 recording' && item.bytes > 0);
  assert.equal((await trashItems()).items.some((i: any) => i.kind === 'recording' && i.id === made.rec), false, 'its recording is listed with the call, not on its own');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'call.delete' AND entity = 'phone_call' AND entity_id = ?`, String(made.call)));

  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'call', id: made.call }] })).status, 200);
  assert.deepEqual(await totals(), before, 'every number is exactly as it was');
  assert.equal(timeline(), timelineBefore);
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 200);
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).data.job.status, 'done');
  assert.equal(h.db.get('SELECT recording_status FROM phone_calls WHERE id = ?', made.call).recording_status, 'uploaded');

  // A recording deleted on its own first stays in the Trash when its call is deleted and restored.
  const second = seed('seller2', { lead: 'B' });
  assert.equal((await del('/call-delete/recordings', { refs: [`r${second.rec}`] })).status, 200);
  assert.equal((await del('/call-delete/calls', { ids: [second.call] })).status, 200);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'recording', id: second.rec }] })).status, 409, 'restore the call first');
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'call', id: second.call }] })).status, 200);
  assert.equal((await raw(`/call-recordings/${second.rec}/play`, 'admin')).status, 404, 'it was deleted before the call, so it stays deleted');
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'recording', id: second.rec }] })).status, 200);
});

test('deleting a phone revokes its token; with the option its calls and recordings go too, and restore brings them back', async () => {
  const keep = seed('outsider', { lead: 'C' });
  assert.equal((await phone('/status', tok.outsider)).status, 200);
  const preview = await del(`/call-delete/phones/${dev.outsider}`, { with_calls: true, dry_run: true });
  assert.deepEqual([preview.data.calls, preview.data.recordings], [count('SELECT COUNT(*) n FROM phone_calls WHERE device_id = ?', dev.outsider), count('SELECT COUNT(*) n FROM call_recordings WHERE device_id = ?', dev.outsider)]);
  assert.equal((await phone('/status', tok.outsider)).status, 200, 'a count does not sign anyone out');

  // Without the option: the phone is signed out and removed, its calls and recordings stay.
  const calls = (await callList()).total;
  const plain = await del(`/call-delete/phones/${dev.outsider}`, {});
  assert.equal(plain.status, 200);
  assert.equal((await phone('/status', tok.outsider)).status, 401, 'the token is revoked');
  assert.ok(h.db.get('SELECT token_hash FROM call_devices WHERE id = ?', dev.outsider).token_hash.startsWith('revoked-'));
  assert.equal((await web('GET', '/call-devices', 'admin')).data.devices.some((d: any) => d.id === dev.outsider), false, 'off the Phones list');
  assert.equal((await web('GET', `/call-devices/${dev.outsider}`, 'admin')).status, 404);
  assert.equal((await callList()).total, calls, 'calls stay');
  assert.equal((await raw(`/call-recordings/${keep.rec}/play`, 'admin')).status, 200, 'recordings stay');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'callsync.device_deleted' AND entity_id = ?`, String(dev.outsider)));
  assert.equal((await del(`/call-delete/phones/${dev.outsider}`, {})).status, 404, 'already deleted');
  const back = await del('/call-trash/restore', { items: [{ kind: 'phone', id: dev.outsider }] });
  assert.equal(back.status, 200);
  assert.equal(h.db.get('SELECT status FROM call_devices WHERE id = ?', dev.outsider).status, 'signed_out');
  assert.equal((await phone('/status', tok.outsider)).status, 401, 'a restored phone must sign in again');
  assert.equal((await web('GET', '/call-devices', 'admin')).data.devices.some((d: any) => d.id === dev.outsider), true);
  // Signing in again on the phone works.
  await signIn('outsider', 3);
  assert.equal((await phone('/status', tok.outsider)).status, 200);

  // With the option.
  const before = { calls: (await callList()).total, recs: (await recList()).total };
  const mine = { calls: count('SELECT COUNT(*) n FROM phone_calls WHERE device_id = ?', dev.outsider), recs: count('SELECT COUNT(*) n FROM call_recordings WHERE device_id = ?', dev.outsider) };
  assert.ok(mine.calls >= 1 && mine.recs >= 1);
  const all = await del(`/call-delete/phones/${dev.outsider}`, { with_calls: true });
  assert.equal(all.status, 200);
  assert.equal((await phone('/status', tok.outsider)).status, 401);
  assert.equal((await callList()).total, before.calls - mine.calls);
  assert.equal((await recList()).total, before.recs - mine.recs);
  assert.equal((await raw(`/call-recordings/${keep.rec}/play`, 'admin')).status, 404);
  const item = (await trashItems()).items.find((i: any) => i.kind === 'phone' && i.id === dev.outsider);
  assert.ok(item && item.also.includes(`${mine.calls} call`));
  assert.equal((await trashItems()).items.filter((i: any) => i.kind === 'call' && i.id === keep.call).length, 0, 'its calls are not listed on their own');
  assert.equal(count('SELECT COUNT(*) n FROM leads WHERE id = ?', lead.C), 1, 'leads are never deleted');

  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'phone', id: dev.outsider }] })).status, 200);
  assert.deepEqual({ calls: (await callList()).total, recs: (await recList()).total }, before, 'calls and recordings are back');
  assert.equal((await raw(`/call-recordings/${keep.rec}/play`, 'admin')).status, 200);

  // A phone an admin switched off stays switched off after delete and restore.
  assert.equal((await web('POST', `/call-devices/${dev.bulk}/disable`, 'admin', {})).status, 200);
  assert.equal((await del(`/call-delete/phones/${dev.bulk}`, {})).status, 200);
  assert.equal(h.db.get('SELECT status FROM call_devices WHERE id = ?', dev.bulk).status, 'disabled');
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'phone', id: dev.bulk }] })).status, 200);
  assert.equal(h.db.get('SELECT status FROM call_devices WHERE id = ?', dev.bulk).status, 'disabled');
  assert.equal((await web('POST', `/call-devices/${dev.bulk}/enable`, 'admin', {})).status, 200);
});

test('deleting only the AI results keeps the recording, and restore brings the results back', async () => {
  const made = seed('seller', { lead: 'A', ai: true });
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).data.job.status, 'done');
  assert.equal((await del(`/call-delete/ai/${made.rec}`, {})).status, 200);
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).data.job, null);
  assert.equal((await raw(`/call-recordings/${made.rec}/play`, 'admin')).status, 200, 'the recording stays');
  const row = (await recList()).rows.find((r: any) => r.id === made.rec);
  assert.equal(row.ai, null, 'the summary is gone from the list');
  assert.equal((await leadCalls('A')).rows.find((c: any) => c.phone_call_id === made.call).ai, null);
  assert.equal(count('SELECT COUNT(*) n FROM call_ai_suggestions s JOIN call_ai a ON a.id = s.call_ai_id WHERE a.recording_id = ? AND a.deleted_at IS NULL', made.rec), 0);
  assert.equal((await del(`/call-delete/ai/${made.rec}`, {})).status, 404, 'nothing left to delete');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'call_ai.delete'`));
  const item = (await trashItems()).items.find((i: any) => i.kind === 'ai');
  assert.ok(item);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'ai', id: item.id }] })).status, 200);
  assert.equal((await web('GET', `/call-ai/recordings/${made.rec}`, 'admin')).data.job.status, 'done');
  assert.equal((await recList()).rows.find((r: any) => r.id === made.rec).ai.status, 'done');
});

test('the phone app file can be deleted, downloads stop, and restore puts it back', async () => {
  const apk = Buffer.concat([Buffer.from('PK'), randomBytes(4000)]);
  const up = await fetch(`${h.base}/api/call-app/apk?version_name=2.1&version_code=21`, { method: 'POST', headers: { cookie: h.cookie('admin'), 'Content-Type': 'application/octet-stream' }, body: new Uint8Array(apk) });
  assert.equal(up.status, 201);
  assert.equal((await raw('/call-app/download', 'admin')).status, 200);
  assert.equal((await del('/call-delete/app', {})).status, 200);
  assert.equal((await raw('/call-app/download', 'admin')).status, 404, 'download stops');
  assert.equal((await web('GET', '/call-app', 'admin')).data.app, null);
  assert.ok((await trashItems()).items.some((i: any) => i.kind === 'app'));
  assert.equal((await del('/call-delete/app', {})).status, 404);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'app', id: 1 }] })).status, 200);
  assert.equal((await raw('/call-app/download', 'admin')).status, 200);
  assert.equal((await web('GET', '/call-app', 'admin')).data.app.version_name, '2.1');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'callsync.app_delete'`));
});

test('the review queue can delete everything older than 30 days, and only that', async () => {
  const old1 = seed('seller', { daysAgo: 40, recording: false });
  const old2 = seed('seller', { daysAgo: 45 });
  const fresh = seed('seller', { daysAgo: 5 });
  const matched = seed('seller', { lead: 'A', daysAgo: 50, recording: false });
  const queue = async () => (await web('GET', `/phone-calls/queue?kind=all&page_size=200`, 'admin')).data;
  const before = await queue();
  assert.ok([old1, old2, fresh].every((m) => before.rows.some((r: any) => r.phone_call_id === m.call)));

  const dry = await del('/call-delete/calls', { queue: { older_than_days: 30, kind: 'all' }, dry_run: true });
  assert.equal(dry.status, 200);
  assert.ok(dry.data.count >= 2);
  const tooSoon = await del('/call-delete/calls', { queue: { older_than_days: 7, kind: 'all' }, dry_run: true });
  assert.equal(tooSoon.status, 400, 'the clean-up is only for calls over 30 days old');

  const done = await del('/call-delete/calls', { queue: { older_than_days: 30, kind: 'all' }, confirm: dry.data.count > 20 ? 'DELETE' : undefined });
  assert.equal(done.status, 200);
  const after = await queue();
  assert.ok(!after.rows.some((r: any) => r.phone_call_id === old1.call || r.phone_call_id === old2.call));
  assert.ok(after.rows.some((r: any) => r.phone_call_id === fresh.call), 'a recent call stays');
  assert.equal(count('SELECT COUNT(*) n FROM phone_calls WHERE id = ? AND deleted_at IS NULL', matched.call), 1, 'a call already on a lead is not a queue item');
  assert.equal((await raw(`/call-recordings/parked/${old2.parked}/play`, 'admin')).status, 404, 'its waiting recording is gone too');
  assert.equal((await raw(`/call-recordings/parked/${fresh.parked}/play`, 'admin')).status, 200);
  assert.equal(after.total, before.total - done.data.count);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'call', id: old2.call }] })).status, 200);
  assert.equal((await raw(`/call-recordings/parked/${old2.parked}/play`, 'admin')).status, 200);
});

test('bulk delete and filtered delete count first, and more than 20 items needs DELETE typed', async () => {
  const mine = Array.from({ length: 22 }, () => seed('bulk', { lead: 'A' }));
  const filter = { employee: String(h.ids.bulk), state: 'filed' };
  const before = (await recList('admin', `&employee=${h.ids.bulk}`)).total;
  assert.equal(before, 22);

  const dry = await del('/call-delete/recordings', { filter, dry_run: true });
  assert.deepEqual([dry.status, dry.data.count, dry.data.needs_typing], [200, 22, true]);
  const sum = count('SELECT COALESCE(SUM(size), 0) n FROM call_recordings WHERE user_id = ?', h.ids.bulk);
  assert.equal(dry.data.bytes, sum, 'the size is exact');
  assert.match(dry.data.size_text, /MB$/);
  assert.equal((await recList('admin', `&employee=${h.ids.bulk}`)).total, 22, 'counting deletes nothing');

  const refused = await del('/call-delete/recordings', { filter });
  assert.equal(refused.status, 400);
  assert.match(refused.data.error ?? refused.data.message ?? JSON.stringify(refused.data), /DELETE/);
  assert.equal((await del('/call-delete/recordings', { filter, confirm: 'delete' })).status, 400, 'it must be typed exactly');
  assert.equal(count('SELECT COUNT(*) n FROM call_recordings WHERE user_id = ? AND deleted_at IS NULL', h.ids.bulk), 22);
  assert.equal((await del('/call-delete/recordings', { filter: {} })).status, 400, 'a filter must say something');

  // Twenty or fewer need no typing; a bulk list of ids works the same way.
  const some = mine.slice(0, 5).map((m) => `r${m.rec}`);
  assert.equal((await del('/call-delete/recordings', { refs: some })).data.count, 5);
  assert.equal((await recList('admin', `&employee=${h.ids.bulk}`)).total, 17);

  const rest = await del('/call-delete/recordings', { filter, confirm: 'DELETE' });
  assert.deepEqual([rest.status, rest.data.count], [200, 17]);
  assert.equal((await recList('admin', `&employee=${h.ids.bulk}`)).total, 0);
  assert.ok(rest.data.storage.trash >= 22);
  assert.equal(count(`SELECT COUNT(*) n FROM audit_log WHERE action = 'recording.delete' AND detail LIKE '%Trash%' AND actor_id = ?`, h.ids.admin) >= 22, true, 'each recording has its own audit line');
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'calls.delete_bulk'`));

  // Calls too: the filter is the same one the list uses.
  const callFilter = { employee: String(h.ids.bulk), from: new Date(NOW - 60 * 86_400_000).toISOString(), to: new Date(NOW + 86_400_000).toISOString() };
  const callDry = await del('/call-delete/calls', { filter: callFilter, dry_run: true });
  assert.equal(callDry.data.count, 22);
  assert.equal(callDry.data.recordings, 0, 'their recordings are already in the Trash');
  assert.equal((await del('/call-delete/calls', { filter: callFilter })).status, 400);
  assert.equal((await del('/call-delete/calls', { filter: callFilter, confirm: 'DELETE' })).data.count, 22);
  assert.equal((await callList('admin', `&employee=${h.ids.bulk}`)).total, 0);

  // One undo brings the whole batch back.
  const items = (await trashItems()).items.filter((i: any) => i.kind === 'call' && mine.some((m) => m.call === i.id)).map((i: any) => ({ kind: i.kind, id: i.id }));
  assert.equal(items.length, 22);
  assert.equal((await del('/call-trash/restore', { items })).data.restored, 22);
  assert.equal((await callList('admin', `&employee=${h.ids.bulk}`)).total, 22);
});

test('after 30 days the trash is removed for good, files included, with an audit line for each; leads and the audit log stay', async () => {
  const oldCall = seed('seller', { lead: 'A', ai: true });
  const oldRec = seed('seller', { lead: 'A' });
  const oldParked = seed('seller', {});
  const recent = seed('seller', { lead: 'A' });
  await del('/call-delete/calls', { ids: [oldCall.call, oldParked.call] });
  await del('/call-delete/recordings', { refs: [`r${oldRec.rec}`, `r${recent.rec}`] });
  const files = [fileOf('call_recordings', oldCall.rec!), fileOf('call_recordings', oldRec.rec!), fileOf('call_recordings_parked', oldParked.parked!), fileOf('call_recordings', recent.rec!)];
  assert.ok(files.every((f) => existsSync(f)));

  // Thirty-one days on for everything except the recent recording, which has only waited five.
  const old = stored(NOW - 31 * 86_400_000);
  h.db.run(`UPDATE phone_calls SET deleted_at = ? WHERE id IN (?, ?)`, old, oldCall.call, oldParked.call);
  h.db.run(`UPDATE call_recordings SET deleted_at = ? WHERE id IN (?, ?)`, old, oldCall.rec, oldRec.rec);
  h.db.run(`UPDATE call_recordings_parked SET deleted_at = ? WHERE id = ?`, old, oldParked.parked);
  h.db.run(`UPDATE call_ai SET deleted_at = ? WHERE recording_id = ?`, old, oldCall.rec);
  h.db.run(`UPDATE call_recordings SET deleted_at = ? WHERE id = ?`, stored(NOW - 5 * 86_400_000), recent.rec);
  const { items } = await trashItems();
  assert.equal(items.find((i: any) => i.kind === 'recording' && i.id === recent.rec).days_left, 25);
  assert.equal(items.find((i: any) => i.kind === 'call' && i.id === oldCall.call).days_left, 0);

  const leads = count('SELECT COUNT(*) n FROM leads');
  const auditRows = count('SELECT COUNT(*) n FROM audit_log');
  const out = trash.purgeOldTrash(true)!;
  assert.deepEqual([out.calls, out.recordings, out.ai >= 0], [2, 3, true]);
  assert.ok(out.bytes > 0);
  assert.deepEqual(files.map((f) => existsSync(f)), [false, false, false, true], 'files of the old items are removed from the disk; the recent one stays');
  assert.deepEqual(
    [count('SELECT COUNT(*) n FROM phone_calls WHERE id IN (?, ?)', oldCall.call, oldParked.call), count('SELECT COUNT(*) n FROM call_recordings WHERE id IN (?, ?)', oldCall.rec, oldRec.rec),
      count('SELECT COUNT(*) n FROM call_recordings_parked WHERE id = ?', oldParked.parked), count('SELECT COUNT(*) n FROM call_ai WHERE recording_id = ?', oldCall.rec)],
    [0, 0, 0, 0],
  );
  assert.equal(count('SELECT COUNT(*) n FROM call_recordings WHERE id = ?', recent.rec), 1);
  assert.equal(count('SELECT COUNT(*) n FROM leads'), leads, 'no lead is deleted');
  assert.ok(count('SELECT COUNT(*) n FROM audit_log') >= auditRows + 5, 'the audit log only grows');
  assert.equal(count(`SELECT COUNT(*) n FROM audit_log WHERE action = 'calls.purge' AND actor_id IS NULL`) >= 5, true, 'the scheduler\'s removals are on the record');
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'call', id: oldCall.call }] })).status, 404, 'removed for good cannot be restored');
  assert.equal((await trashItems()).items.some((i: any) => i.id === oldCall.call && i.kind === 'call'), false);
  assert.equal(trash.purgeOldTrash(true), null, 'nothing more to remove');

  // Emptying the trash early is permanent and needs DELETE typed.
  assert.equal((await del('/call-trash/purge', {})).status, 400);
  assert.equal((await del('/call-trash/purge', { confirm: 'yes' })).status, 400);
  assert.ok(existsSync(files[3]));
  const emptied = await del('/call-trash/purge', { items: [{ kind: 'recording', id: recent.rec }], confirm: 'DELETE' });
  assert.equal(emptied.status, 200);
  assert.equal(emptied.data.recordings, 1);
  assert.equal(existsSync(files[3]), false);
  assert.ok(h.db.get(`SELECT 1 AS x FROM audit_log WHERE action = 'calls.trash_empty' AND actor_id = ?`, h.ids.admin));

  const lastOne = seed('seller', { lead: 'A' });
  await del('/call-delete/calls', { ids: [lastOne.call] });
  const all = await del('/call-trash/purge', { confirm: 'DELETE' });
  assert.equal(all.status, 200);
  assert.equal((await trashItems()).total, 0);
  assert.equal(count('SELECT COUNT(*) n FROM phone_calls WHERE id = ?', lastOne.call), 0);
  assert.equal(count('SELECT COUNT(*) n FROM leads'), leads);
});

test('the AI summary line on the lead timeline hides with the AI result, returns on restore and is removed when purged', async () => {
  const summary = `Wants a sea view ${randomBytes(4).toString('hex')}.`;
  const timeline = async () => (await web('GET', `/leads/${lead.A}`, 'admin')).data.timeline as { body: string }[];
  const shown = async () => (await timeline()).some((t) => t.body === summary);
  const make = () => {
    const made = seed('seller', { lead: 'A', ai: true });
    h.db.run(`UPDATE call_ai SET summary = ? WHERE recording_id = ?`, summary, made.rec);
    h.db.run(`INSERT INTO activities(lead_id, type, title, body) VALUES(?, 'ai_call', 'AI call summary', ?)`, lead.A, summary);
    return made;
  };

  // Only the AI results deleted.
  const one = make();
  assert.equal(await shown(), true);
  await del(`/call-delete/ai/${one.rec}`, {});
  assert.equal(await shown(), false, 'the summary text is gone from the timeline');
  const item = (await trashItems()).items.find((i: any) => i.kind === 'ai');
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'ai', id: item.id }] })).status, 200);
  assert.equal(await shown(), true, 'restore brings the line back');

  // The whole call deleted, restored, then deleted again and removed for good.
  await del('/call-delete/calls', { ids: [one.call] });
  assert.equal(await shown(), false);
  assert.equal((await del('/call-trash/restore', { items: [{ kind: 'call', id: one.call }] })).status, 200);
  assert.equal(await shown(), true);
  await del('/call-delete/recordings', { refs: [`r${one.rec}`] });
  assert.equal(await shown(), false, 'deleting the recording hides its AI line too');
  assert.equal((await del('/call-trash/purge', { items: [{ kind: 'recording', id: one.rec! }], confirm: 'DELETE' })).status, 200);
  assert.equal(count(`SELECT COUNT(*) n FROM activities WHERE type = 'ai_call' AND body = ?`, summary), 0, 'purged for good, nothing is left behind');
  assert.equal(count('SELECT COUNT(*) n FROM leads WHERE id = ?', lead.A), 1);
});
