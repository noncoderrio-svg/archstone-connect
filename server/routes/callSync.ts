// The CRM Call Sync phone app talks to these routes. It signs in once with the employee's own
// CRM login and keeps only a device token. The server always takes the employee from that token,
// and never trusts an employee, device, lead or number just because the phone sent it.
import { createHash, randomBytes } from 'node:crypto';
import express, { Router, type NextFunction, type Request, type Response } from 'express';
import { z } from 'zod';
import type { Action } from '../../shared/domain.ts';
import { HttpError, adminNeedsTwoFactor, assertNotLocked, clearFailures, recordFailure, requirePermission, userById, verifyPassword } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, setSetting, tx } from '../db.ts';
import { audit, broadcast, notify, phoneMasked } from '../services/core.ts';
import { managerChain } from '../services/hierarchy.ts';
import {
  ADMIN_NOT_TRACKED, RECORDINGS_OFF, callScopeSql, callSyncExempt, inCallScope, ingestCalls, istDayStart, lastCallMs, monitoringNotice, policyAllowsRecording, policyVersion,
  resolveCallForRecording, storedTime, syncPolicy,
  type CallIn, type DeviceRef, type Policy,
} from '../services/phoneCalls.ts';
import { trashParked, trashRecording } from '../services/callTrash.ts';
import {
  MAX_RECORDING_BYTES, audioType, fileParked, findByHash, fingerprint, mayListen, parkRecording, readStored, saveRecording,
  storageFull, storageStats,
} from '../services/recordings.ts';
import { signHmac, verifyHmac } from '../services/secrets.ts';
import { canSeeWork, personSql, viewLead, workLead } from '../services/sharedLeads.ts';
import { acceptSecondFactor } from './admin.ts';
import { recordLogin } from '../services/logins.ts';
import { reportCapture } from '../services/captures.ts';
import { notePhonePermissions } from '../services/watch.ts';

export const callSync = Router();
export const recordings = Router();
export const publicRecordingStream = Router();

const TOKEN_DAYS = 90;
const MB = 1024 * 1024;
const hashToken = (t: string) => createHash('sha256').update(t).digest('hex');
/** A value no real token can hash to, so a phone that was unlinked or handed over stops at once. */
const deadToken = () => `revoked-${randomBytes(24).toString('hex')}`;
const isV2 = (v: unknown) => Number(v) >= 2;
const cut = (max: number) => z.string().transform((s) => s.trim().slice(0, max));

export const offlineMinutes = () => getSetting<number>('call_offline_minutes', 60);
const callApp = () => getSetting<{ version_name: string; version_code: number; size: number; sha256: string; uploaded_at: string; uploaded_by: string } | null>('call_app', null);

// ---------- Sign in from the phone ----------
const deviceInfo = z.object({
  key: z.string().trim().min(8).max(80),
  android_id: z.string().trim().max(64).default(''),
  name: z.string().trim().max(80).default(''),
  manufacturer: z.string().trim().max(60).default(''),
  model: z.string().trim().max(60).default(''),
  android_version: z.string().trim().max(20).default(''),
  sdk_int: z.number().int().min(0).max(1000).default(0),
  app_version: z.string().trim().max(20).default(''),
  app_version_code: z.number().int().min(0).max(1_000_000).default(0),
  dialer_package: z.string().trim().max(120).default(''),
  dialer_label: z.string().trim().max(80).default(''),
});

/**
 * The identity of the physical phone. Set once and never changed, so a phone that is reinstalled
 * or handed to someone else is still the same phone and its calls are not stored twice.
 */
function phoneUid(userId: number, key: string, androidId: string) {
  const own = get<{ phone_uid: string }>('SELECT phone_uid FROM call_devices WHERE user_id = ? AND device_key = ?', userId, key);
  if (own?.phone_uid) return own.phone_uid;
  const sameAndroid = androidId ? get<{ phone_uid: string }>(`SELECT phone_uid FROM call_devices WHERE android_id = ? AND phone_uid != '' ORDER BY id LIMIT 1`, androidId) : undefined;
  if (sameAndroid) return sameAndroid.phone_uid;
  const sameKey = get<{ phone_uid: string }>(`SELECT phone_uid FROM call_devices WHERE device_key = ? AND phone_uid != '' ORDER BY id LIMIT 1`, key);
  return sameKey?.phone_uid ?? (androidId || key);
}

const policyFor = (deviceId: number): Policy => {
  const policy = syncPolicy();
  run('UPDATE call_devices SET policy_version_seen = ? WHERE id = ? AND policy_version_seen != ?', policy.version, deviceId, policy.version);
  return policy;
};

/**
 * The CRM's own Android app, already signed in, asks for a one-time code to sign its built-in call sync in, so staff
 * sign in once. The code lasts 5 minutes, works once, and is kept only as a hash. (Session route: see pairing below.)
 */
export const PAIR_MINUTES = 5;
export function issuePairCode(userId: number) {
  const code = randomBytes(24).toString('base64url');
  run('DELETE FROM call_pair_codes WHERE user_id = ? OR expires_at < ?', userId, nowIso());
  run('INSERT INTO call_pair_codes(code_hash, user_id, expires_at) VALUES(?, ?, ?)', hashToken(code), userId, minutesFromNow(PAIR_MINUTES));
  return code;
}
/** The user a pairing code belongs to, used up in the same step. Null if unknown, used or expired. */
function usePairCode(code: string): number | null {
  const row = get<{ user_id: number }>('SELECT user_id FROM call_pair_codes WHERE code_hash = ? AND expires_at > ?', hashToken(code), nowIso());
  run('DELETE FROM call_pair_codes WHERE code_hash = ?', hashToken(code));
  return row?.user_id ?? null;
}

callSync.post('/login', async (req, res) => {
  const b = z.object({
    email: z.string().trim().toLowerCase().default(''), password: z.string().max(200).default(''), code: z.string().trim().max(20).optional(),
    pair_code: z.string().trim().min(20).max(64).optional(), v: z.unknown().optional(), device: deviceInfo,
  }).parse(req.body);
  let userId: number;
  if (b.pair_code) {
    // Signed in already in the CRM app on this phone (password and two-factor were checked there). The code is
    // 192 random bits, used once, for 5 minutes: it cannot be guessed, so a stale one never locks anyone out.
    const owner = usePairCode(b.pair_code);
    const active = owner ? get<any>(`SELECT id FROM users WHERE id = ? AND status = 'active'`, owner) : null;
    if (!active) throw new HttpError(401, 'This sign-in link has expired. Open Call sync from the CRM app again.');
    userId = active.id;
  } else {
    const key = `${req.ip}|${b.email}`;
    assertNotLocked(key);
    const row = get<any>('SELECT id, password_hash, status, totp_enabled, totp_secret, totp_last_step, recovery_codes FROM users WHERE email = ?', b.email);
    const valid = row && b.password ? await verifyPassword(b.password, row.password_hash) : false;
    if (!row || !valid || row.status !== 'active') {
      recordFailure(key);
      recordLogin(req, 'callsync.login_failed', null, b.email);
      throw new HttpError(401, 'Incorrect email or password.');
    }
    if (row.totp_enabled) {
      if (!b.code) return res.json({ needs_code: true });
      if (!acceptSecondFactor(row, b.code)) {
        recordFailure(key);
        throw new HttpError(401, 'That code is not correct.');
      }
    }
    clearFailures(key);
    userId = row.id;
  }
  const user = userById(userId)!;
  // Call sync is for employees. Checked only after the password, so nothing about the account leaks to a stranger.
  if (callSyncExempt(user.role)) {
    audit(null, 'callsync.login_refused', 'user', user.id, 'admins are not tracked');
    throw new HttpError(403, ADMIN_NOT_TRACKED);
  }
  if (user.must_change_password) throw new HttpError(403, 'Set a new password on the CRM website first, then sign in here.');
  if (adminNeedsTwoFactor(user)) throw new HttpError(403, 'Set up two-factor login on the CRM website first.');

  const d = b.device;
  // Call sync built into the CRM app gets its own phone id (a different signing key from the separate app). Calls the
  // separate app on the same handset already sent are recognised as the same calls when they arrive (see ingestOne).
  const uid = phoneUid(user.id, d.key, d.android_id);
  // One phone, one employee. Checked only after the password, so nothing about phones leaks to a stranger.
  if (get(`SELECT 1 AS x FROM call_devices WHERE phone_uid = ? AND status = 'disabled'`, uid)) {
    audit(null, 'callsync.login_refused', 'user', user.id, 'phone switched off by an admin');
    throw new HttpError(403, 'This phone was switched off by an admin. Ask them to allow it again.');
  }
  const holder = get<{ name: string }>(
    `SELECT u.name FROM call_devices cd JOIN users u ON u.id = cd.user_id WHERE cd.phone_uid = ? AND cd.status = 'active' AND cd.user_id != ? LIMIT 1`, uid, user.id,
  );
  if (holder) {
    audit(null, 'callsync.login_refused', 'user', user.id, `phone is assigned to ${holder.name}`);
    throw new HttpError(409, `This phone is assigned to ${holder.name}. Ask an admin to unlink it first.`);
  }

  const token = randomBytes(32).toString('base64url');
  const now = nowIso();
  run(
    `INSERT INTO call_devices(user_id, device_key, name, manufacturer, model, android_version, app_version, token_hash, token_expires_at, status, last_seen_at,
       android_id, phone_uid, assigned_at, released_at, sdk_int, app_version_code, dialer_package, dialer_label)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?, ?, ?, NULL, ?, ?, ?, ?)
     ON CONFLICT(user_id, device_key) DO UPDATE SET name = excluded.name, manufacturer = excluded.manufacturer, model = excluded.model,
       android_version = excluded.android_version, app_version = excluded.app_version, token_hash = excluded.token_hash,
       token_expires_at = excluded.token_expires_at, status = 'active', last_seen_at = excluded.last_seen_at, deleted_at = NULL, deleted_by = NULL,
       android_id = CASE WHEN excluded.android_id != '' THEN excluded.android_id ELSE android_id END,
       assigned_at = excluded.assigned_at, released_at = NULL,
       sdk_int = CASE WHEN excluded.sdk_int > 0 THEN excluded.sdk_int ELSE sdk_int END,
       app_version_code = excluded.app_version_code,
       dialer_package = CASE WHEN excluded.dialer_package != '' THEN excluded.dialer_package ELSE dialer_package END,
       dialer_label = CASE WHEN excluded.dialer_label != '' THEN excluded.dialer_label ELSE dialer_label END`,
    user.id, d.key, d.name, d.manufacturer, d.model, d.android_version, d.app_version, hashToken(token), minutesFromNow(TOKEN_DAYS * 1440), now,
    d.android_id, uid, now, d.sdk_int, d.app_version_code, d.dialer_package, d.dialer_label,
  );
  recordLogin(req, 'callsync.login', user.id, `${d.manufacturer} ${d.model}${b.pair_code ? ' (from the CRM app)' : ''}`.trim());
  const base = { token, user: { id: user.id, name: user.name, role: user.role }, expires_days: TOKEN_DAYS };
  if (!isV2(b.v)) return res.json(base);
  const device = get<any>('SELECT id, name, status, compat_status FROM call_devices WHERE user_id = ? AND device_key = ?', user.id, d.key)!;
  const policy = policyFor(device.id);
  res.json({ ...base, device, policy, notice: monitoringNotice(policy.scope) });
});

// ---------- Every other route needs the device token ----------
interface DeviceRequest extends Request { device?: DeviceRef & { row: any } }

function deviceAuth(req: DeviceRequest, _res: Response, next: NextFunction) {
  const token = (req.header('authorization') ?? '').replace(/^Bearer\s+/i, '');
  if (!token) throw new HttpError(401, 'Please sign in.');
  const device = get<any>(`SELECT * FROM call_devices WHERE token_hash = ? AND status = 'active' AND token_expires_at > ?`, hashToken(token), nowIso());
  if (!device) throw new HttpError(401, 'This phone is signed out. Please sign in again.');
  const user = userById(device.user_id);
  if (!user) throw new HttpError(401, 'This account is not active.');
  // A phone signed in before this rule, or a person made admin since: signed out, and nothing more is taken from it.
  if (callSyncExempt(user.role)) {
    run(`UPDATE call_devices SET status = 'signed_out', released_at = ? WHERE id = ?`, nowIso(), device.id);
    throw new HttpError(401, ADMIN_NOT_TRACKED);
  }
  req.user = user;
  req.device = { id: device.id, user_id: device.user_id, phone_uid: device.phone_uid || device.device_key, row: device };
  // "Last seen" is what the admin's online check reads. Written at most once a minute.
  // The token stays alive while the phone is in use and still ends after 90 unused days.
  if (!device.last_seen_at || device.last_seen_at < minutesFromNow(-1)) {
    run('UPDATE call_devices SET last_seen_at = ?, token_expires_at = ? WHERE id = ?', nowIso(), minutesFromNow(TOKEN_DAYS * 1440), device.id);
  }
  next();
}
callSync.use(deviceAuth);

/**
 * Far more than one phone produces in a day. These stop a phone, or anyone holding its token,
 * from filling the server with files. The phone tries again the next day.
 */
export const MAX_UPLOADS_PER_DAY = 500;
export const MAX_TEST_UPLOADS_PER_DAY = 20;
/** A first sync sends about a week of calls and a busy day a few hundred. Past this, the rest of the list waits for tomorrow. */
export const MAX_CALLS_PER_DAY = 5000;
export const MAX_COMPAT_REPORTS_PER_DAY = 30;
const testUploadsToday = (deviceId: number, since: string) =>
  get<{ n: number }>(`SELECT COUNT(*) n FROM call_recordings_parked WHERE device_id = ? AND purpose = 'test' AND created_at >= ?`, deviceId, since)!.n;

/**
 * True when a stored file came from this same physical phone. A file from any other phone is only
 * ever answered with "already in the CRM": this phone learns nothing about it and cannot move it.
 */
const ownFile = (d: DeviceRef, seen: { device_id: number | null }) =>
  seen.device_id !== null && (seen.device_id === d.id || Boolean(get('SELECT 1 AS x FROM call_devices WHERE id = ? AND phone_uid = ?', seen.device_id, d.phone_uid)));

const uploadsToday = (deviceId: number, since: string) =>
  get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE device_id = ? AND created_at >= ?', deviceId, since)!.n
  + get<{ n: number }>(`SELECT COUNT(*) n FROM call_recordings_parked WHERE device_id = ? AND purpose = 'review' AND created_at >= ?`, deviceId, since)!.n;

callSync.get('/status', (req: DeviceRequest, res) => {
  const d = req.device!;
  res.json({
    user: { id: req.user.id, name: req.user.name, role: req.user.role },
    device: get('SELECT id, name, manufacturer, model, registered_at, last_upload_at, status, compat_status, last_call_sync_at FROM call_devices WHERE id = ?', d.id),
    uploaded_today: get<{ n: number }>(`SELECT COUNT(*) n FROM call_recordings WHERE device_id = ? AND deleted_at IS NULL AND created_at >= ?`, d.id, istDayStart())!.n
      + get<{ n: number }>(`SELECT COUNT(*) n FROM call_recordings_parked WHERE device_id = ? AND purpose = 'review' AND deleted_at IS NULL AND created_at >= ?`, d.id, istDayStart())!.n,
    uploaded_total: get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE device_id = ? AND deleted_at IS NULL', d.id)!.n
      + get<{ n: number }>(`SELECT COUNT(*) n FROM call_recordings_parked WHERE device_id = ? AND purpose = 'review' AND deleted_at IS NULL`, d.id)!.n,
    calls_today: get<{ n: number }>('SELECT COUNT(*) n FROM phone_calls WHERE phone_uid = ? AND started_at >= ? AND deleted_at IS NULL', d.phone_uid, istDayStart())!.n,
    last_call_ms: lastCallMs(d.phone_uid),
    policy_version: policyVersion(),
  });
});

callSync.post('/logout', (req: DeviceRequest, res) => {
  run(`UPDATE call_devices SET status = 'signed_out', released_at = ? WHERE id = ?`, nowIso(), req.device!.id);
  recordLogin(req, 'callsync.logout', req.user.id, '');
  res.json({ ok: true });
});

// The Call Sync app saw a screenshot or a screen recording of itself.
callSync.post('/screen-capture', (req: DeviceRequest, res) => {
  const b = z.object({ kind: z.enum(['screenshot', 'recording']), screen: z.string().max(200).default('') }).parse(req.body);
  const row = req.device!.row ?? {};
  res.json(reportCapture(req, req.user, b.kind, 'Call Sync app', `${row.manufacturer ?? ''} ${row.model ?? ''}`.trim(), b.screen));
});

callSync.get('/policy', (req: DeviceRequest, res) => {
  const policy = policyFor(req.device!.id);
  res.json({ policy, notice: monitoringNotice(policy.scope) });
});

// ---------- Device health ----------
const heartbeat = z.object({
  v: z.unknown().optional(),
  trigger: z.enum(['periodic', 'call_end', 'manual', 'boot', 'connectivity', 'wizard']).optional(),
  app_version: cut(20).optional(),
  app_version_code: z.number().int().min(0).max(1_000_000).optional(),
  android_version: cut(20).optional(),
  sdk_int: z.number().int().min(0).max(1000).optional(),
  battery_percent: z.number().int().min(0).max(100).optional(),
  charging: z.boolean().optional(),
  network: z.enum(['wifi', 'mobile', 'none']).optional(),
  dialer_package: cut(120).optional(),
  dialer_label: cut(80).optional(),
  permissions: z.object({ call_log: z.boolean(), audio: z.boolean(), notifications: z.boolean(), battery_unrestricted: z.boolean(), folder: z.boolean() }).partial().optional(),
  recording_source: z.enum(['mediastore', 'folder', 'none']).optional(),
  recording_folder: cut(200).optional(),
  queue: z.object({ calls: z.number().int().min(0), pending: z.number().int().min(0), failed: z.number().int().min(0) }).partial().optional(),
  failures: z.array(z.object({
    filename: cut(200).default(''), error: cut(200).default(''), attempts: z.number().int().min(0).max(100000).default(0),
    sha256: z.string().regex(/^[a-f0-9]{64}$/).optional(), call_started_ms: z.number().optional(),
  })).optional(),
  free_storage_mb: z.number().int().min(0).optional(),
  last_error: cut(200).optional(),
  last_call_sync_ms: z.number().optional(),
  last_recording_sync_ms: z.number().optional(),
  notice_ack: z.boolean().optional(),
  selected_sim: cut(40).optional(),
  sim_slots: z.array(cut(40)).max(4).optional(),
  private_numbers_count: z.number().int().min(0).max(10000).optional(),
  call_state: z.enum(['idle', 'ringing', 'offhook']).optional(),
  folders: z.lazy(() => folderReport).optional(),
});

// ---------- The recordings folders a phone uses ----------
// Kept in one JSON setting (no table or column): the folder paths as text, whether the app found them itself or the
// employee chose them, and when the newest recording file appeared there. Shown on Calls, Phones.
const FOLDER_SETTING = 'call_device_folders';
const MAX_FOLDER_ENTRIES = 2000;
/** No new recording file for this long while calls still happen: the phone's own recorder may be off. */
export const STALE_FOLDER_DAYS = 2;
export interface FolderInfo { paths: string[]; method: 'auto' | 'manual'; last_new_file_at: string | null; reported_at: string }
const folderReport = z.object({
  paths: z.array(cut(200)).max(4).default([]),
  method: z.enum(['auto', 'manual']),
  last_new_file_ms: z.number().nullish(),
});
type FolderReport = z.infer<typeof folderReport>;

function saveFolders(deviceId: number, f: FolderReport) {
  const map = getSetting<Record<string, FolderInfo>>(FOLDER_SETTING, {});
  const ms = f.last_new_file_ms;
  // A file time from a wrong clock (before 2000 or in the future) is not shown as "new".
  const last = typeof ms === 'number' && Number.isFinite(ms) && ms > 946684800000 && ms <= Date.now() + 86_400_000 ? storedTime(ms) : null;
  map[String(deviceId)] = { paths: f.paths.filter(Boolean), method: f.method, last_new_file_at: last, reported_at: nowIso() };
  const keys = Object.keys(map);
  if (keys.length > MAX_FOLDER_ENTRIES) {
    keys.sort((a, b) => map[a].reported_at.localeCompare(map[b].reported_at));
    for (const k of keys.slice(0, keys.length - MAX_FOLDER_ENTRIES)) delete map[k];
  }
  setSetting(FOLDER_SETTING, map);
}

/** What the phone last said about its recordings folders, or null if it never said. */
export function foldersOf(deviceId: number, numbersHidden = false) {
  const f = getSetting<Record<string, FolderInfo>>(FOLDER_SETTING, {})[String(deviceId)];
  if (!f) return null;
  const stale = !f.last_new_file_at || f.last_new_file_at < minutesFromNow(-STALE_FOLDER_DAYS * 1440);
  return { ...f, paths: f.paths.map((p) => (numbersHidden ? hideDigits(p) : p)), stale };
}
const folderText = (f: FolderReport) => f.paths.filter(Boolean).join(' | ').slice(0, 200);

/** The phone reports its health. Stored as the phone said it; nothing here changes what the phone may do. */
callSync.post('/heartbeat', (req: DeviceRequest, res) => {
  const b = heartbeat.parse(req.body ?? {});
  const d = req.device!;
  const prevFailed = Number(d.row.queue_failed ?? 0);
  const set: string[] = [];
  const values: (string | number | null)[] = [];
  const put = (column: string, value: string | number | null | undefined) => {
    if (value === undefined) return;
    set.push(`${column} = ?`);
    values.push(value);
  };
  put('app_version', b.app_version);
  put('app_version_code', b.app_version_code);
  put('android_version', b.android_version);
  put('sdk_int', b.sdk_int);
  put('battery_percent', b.battery_percent);
  put('charging', b.charging === undefined ? undefined : b.charging ? 1 : 0);
  put('network', b.network);
  put('dialer_package', b.dialer_package);
  put('dialer_label', b.dialer_label);
  if (b.permissions) {
    let before: Record<string, boolean> = {};
    try { before = JSON.parse(d.row.permissions || '{}'); } catch { /* first report */ }
    notePhonePermissions(req.user.id, `${d.row.manufacturer ?? ''} ${d.row.model ?? ''}`.trim() || 'Company phone', before, b.permissions as Record<string, boolean>);
  }
  put('permissions', b.permissions ? JSON.stringify(b.permissions) : undefined);
  put('recording_source', b.recording_source);
  // Phones that report their folders (app 2.0) fill the same "Recordings folder" line, every folder in one.
  put('recording_folder', b.folders ? folderText(b.folders) : b.recording_folder);
  if (b.folders) saveFolders(d.id, b.folders);
  put('queue_calls', b.queue?.calls);
  put('queue_pending', b.queue?.pending);
  put('queue_failed', b.queue?.failed);
  put('last_failures', b.failures ? JSON.stringify(b.failures.slice(0, 20)) : undefined);
  put('free_storage_mb', b.free_storage_mb);
  put('last_error', b.last_error);
  put('selected_sim', b.selected_sim);
  put('sim_slots', b.sim_slots ? JSON.stringify(b.sim_slots) : undefined);
  put('private_numbers_count', b.private_numbers_count);
  if (b.call_state !== undefined) {
    put('call_state', b.call_state);
    put('call_state_at', nowIso());
  }
  if (b.notice_ack && !d.row.notice_ack_at) put('notice_ack_at', nowIso());
  put('last_seen_at', nowIso());
  run(`UPDATE call_devices SET ${set.join(', ')} WHERE id = ?`, ...values, d.id);

  // Notify administrators/managers when a phone reports new recording upload failures.
  if (b.queue?.failed && b.queue.failed > prevFailed) {
    const label = `${req.user.name} (${d.row.name || d.row.model || 'Phone'}): ${b.queue.failed} failed upload${b.queue.failed === 1 ? '' : 's'}`;
    const recipients = new Set<number>([
      ...all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`).map((u) => u.id),
      ...managerChain(req.user.id).filter((id) => userById(id)?.permissions.includes('recording.manage')),
    ]);
    for (const uid of recipients) {
      if (uid !== req.user.id) notify(uid, 'Phone recording upload failed', label, '/calls?tab=phones&health=failed');
    }
  }

  const policy = policyFor(d.id);
  const row = get<any>('SELECT id, status, compat_status, app_version, app_version_code FROM call_devices WHERE id = ?', d.id)!;
  const app = callApp();
  const since = istDayStart();
  res.json({
    ok: true,
    server_time_ms: Date.now(),
    user: { id: req.user.id, name: req.user.name },
    device: { id: row.id, status: row.status, compat_status: row.compat_status },
    policy,
    notice: monitoringNotice(policy.scope),
    today: {
      calls_synced: get<{ n: number }>('SELECT COUNT(*) n FROM phone_calls WHERE phone_uid = ? AND created_at >= ?', d.phone_uid, since)!.n,
      recordings_uploaded: uploadsToday(d.id, since),
    },
    app: {
      latest_version_code: app?.version_code ?? 0,
      latest_version_name: app?.version_name ?? '',
      // Call sync built into the CRM app is updated with the CRM app, not held to the separate app's version.
      update_required: !String(row.app_version ?? '').endsWith('-in-crm-app') && row.app_version_code < policy.min_app_version_code,
    },
  });
});

// ---------- The phone's call list ----------
const callItem = z.object({
  started_ms: z.number().optional(),
  started_at: z.string().max(40).optional(),
  duration_seconds: z.number().int().min(0).max(36000),
  number: z.string().max(200).nullish(),
  type: z.enum(['outgoing', 'incoming', 'missed', 'rejected']),
  log_id: z.union([z.string(), z.number()]).optional(),
  sim_id: z.string().max(200).optional(),
});

/** Version 2 phones send epoch milliseconds, version 1 phones send ISO text. Both make the same call. */
function startMs(ms: number | undefined, iso: string | undefined) {
  const value = ms !== undefined ? ms : iso !== undefined ? Date.parse(iso) : NaN;
  if (!Number.isFinite(value)) throw new HttpError(400, 'The call time is not valid.');
  return value;
}

/**
 * The phone's call list. In "CRM calls only" mode, only calls made from a lead's Call button are
 * kept and every other call is ignored with nothing stored. In "all calls" mode every call on the
 * company phone is kept once and matched to a lead by number.
 */
callSync.post('/calls', (req: DeviceRequest, res) => {
  const b = z.object({ v: z.unknown().optional(), trigger: z.string().max(40).optional(), calls: z.array(callItem).max(500) }).parse(req.body);
  if (b.calls.length && get<{ n: number }>('SELECT COUNT(*) n FROM phone_calls WHERE phone_uid = ? AND created_at >= ?', req.device!.phone_uid, istDayStart())!.n >= MAX_CALLS_PER_DAY) {
    throw new HttpError(429, 'This phone has sent too many calls today. The rest will be sent tomorrow.');
  }
  const calls: CallIn[] = b.calls.map((c) => ({
    started_ms: startMs(c.started_ms, c.started_at), type: c.type, duration_seconds: c.duration_seconds, number: c.number ?? null,
    log_id: c.log_id === undefined ? '' : String(c.log_id), sim_id: c.sim_id ?? '',
  }));
  const out = ingestCalls(req.device!, calls);
  if (!isV2(b.v)) return res.json({ received: out.received, matched: out.crm_matched });
  res.json({
    received: out.received, stored: out.stored, duplicates: out.duplicates, matched: out.matched, ambiguous: out.ambiguous, unmatched: out.unmatched,
    ignored: out.ignored, last_call_ms: lastCallMs(req.device!.phone_uid), policy_version: policyVersion(),
  });
});

// ---------- Recordings ----------
const sha = z.string().regex(/^[a-f0-9]{64}$/);
const pairedCall = z.object({
  started_ms: z.number(),
  type: z.enum(['outgoing', 'incoming']),
  number: z.string().max(200).nullish(),
  duration_seconds: z.number().int().min(0).max(36000),
  sim_id: z.string().max(200).optional(),
  sim_slot: z.string().max(200).optional(),
});
const checkBody = z.object({
  v: z.unknown().optional(),
  sha256: sha,
  size: z.number().int().min(0).optional(),
  started_ms: z.number().optional(),
  started_at: z.string().max(40).optional(),
  duration_seconds: z.coerce.number().int().min(0).max(36000).optional(),
  number: z.string().max(200).nullish(),
  filename: z.string().max(400).optional(),
  mime: z.string().max(100).optional(),
  test: z.boolean().optional(),
  call: pairedCall.nullish(),
});

const NOT_CRM = 'This recording does not belong to a call made from the CRM.';
/** Why a call's recording is not wanted, or '' when it is. */
function unwanted(call: any | null) {
  // With every call synced, the only calls not kept are ones dated long ago or by a wrong clock.
  if (!call) return syncPolicy().scope === 'crm_only' ? NOT_CRM : 'This recording is from too long ago, or the clock on the phone was wrong when it was made.';
  if (call.contact_kind === 'ignored' && call.match_status !== 'matched') return 'This number is on the ignore list.';
  if (call.dismissed_at) return 'This call was set aside as not a customer call.';
  if (call.deleted_at) return 'This call was deleted in the CRM.';
  if (call.recording_status === 'deleted') return 'A recording of this call was deleted in the CRM.';
  const policyReason = policyAllowsRecording(call);
  if (policyReason) return policyReason;
  return '';
}

/** Asked before uploading, so personal calls and files already uploaded never leave the phone. */
callSync.post('/recordings/check', (req: DeviceRequest, res) => {
  const m = checkBody.parse(req.body);
  const v2 = isV2(m.v);
  const policy = syncPolicy();
  const answer = (status: string, reason = '', call: any | null = null) =>
    res.json(v2 ? { status, reason, upload_id: m.sha256, match_status: call?.match_status ?? null, phone_call_id: call?.id ?? null } : { status });

  const seen = findByHash(m.sha256);
  // A set-up test file that turns out to be a real call is sent again as a normal upload and promoted.
  // Only this phone's own test file: another phone's file is simply "already in the CRM".
  if (seen && !(seen.parked && seen.purpose === 'test' && !m.test && ownFile(req.device!, seen))) return answer('duplicate', 'This recording is already in the CRM.');
  const tooLarge = v2 && m.size !== undefined && m.size > policy.max_upload_mb * MB;
  const full = v2 && m.size !== undefined && !seen && storageFull(m.size);
  if (m.test) {
    if (policy.recordings_enabled === false) return answer('not_needed', RECORDINGS_OFF);
    if (tooLarge) return answer('too_large', `This recording is over the ${policy.max_upload_mb} MB limit.`);
    if (full) return answer('storage_full', 'The CRM storage is full. It will be tried again later.');
    return answer('wanted', 'Test recording.');
  }
  const call = resolveCallForRecording(req.device!, {
    started_ms: startMs(m.started_ms, m.started_at), duration_seconds: m.duration_seconds ?? null, number: m.number ?? null, call: m.call ?? null,
  });
  const why = unwanted(call);
  if (why) return answer('not_needed', why, call);
  if (tooLarge) return answer('too_large', `This recording is over the ${policy.max_upload_mb} MB limit.`, call);
  if (full) return answer('storage_full', 'The CRM storage is full. It will be tried again later.', call);
  if (call.recording_status === 'none') run(`UPDATE phone_calls SET recording_status = 'pending' WHERE id = ?`, call.id);
  answer('wanted', call.match_status === 'matched' ? 'This call is on a lead.' : 'This call will wait for a manager to link it to a lead.', call);
});

const uploadQuery = z.object({
  v: z.unknown().optional(),
  sha256: sha,
  started_ms: z.coerce.number().optional(),
  started_at: z.string().max(40).optional(),
  duration_seconds: z.coerce.number().int().min(0).max(36000).optional(),
  number: z.string().max(200).optional(),
  filename: z.string().max(400).optional(),
  call_started_ms: z.coerce.number().optional(),
  call_type: z.enum(['outgoing', 'incoming']).optional(),
  call_number: z.string().max(200).optional(),
  call_duration: z.coerce.number().int().min(0).max(36000).optional(),
  test: z.string().max(5).optional(),
});

/**
 * The details that come with an uploaded file. Version 2.0 phones send them in the X-Call-Meta header
 * (written like a query string), so the customer's number and the file name never sit in the address,
 * which proxies keep in their logs. Version 1 phones send them in the address, and that still works.
 */
function uploadDetails(req: Request) {
  const header = req.header('x-call-meta');
  if (header && header.length > 8000) throw new HttpError(400, 'Invalid request.');
  return { ...req.query, ...(header ? Object.fromEntries(new URLSearchParams(header)) : {}) };
}

callSync.post('/recordings', express.raw({ type: () => true, limit: MAX_RECORDING_BYTES }), (req: DeviceRequest, res) => {
  const m = uploadQuery.parse(uploadDetails(req));
  const v2 = isV2(m.v);
  const d = req.device!;
  const data = req.body as Buffer;
  if (!Buffer.isBuffer(data) || !data.length) throw new HttpError(400, 'The recording file is empty.');
  if (fingerprint(data) !== m.sha256) throw new HttpError(400, 'The file did not arrive complete. It will be sent again.');
  if (data.length > syncPolicy().max_upload_mb * MB) throw new HttpError(413, 'This recording is too large.');
  if (!audioType(data)) throw new HttpError(415, 'This file is not a recognised audio recording.');
  const started = startMs(m.started_ms, m.started_at);
  const recordedAt = storedTime(started);
  const isTest = m.test === '1' || m.test === 'true';
  const reply = (status: number, id: number, duplicate: boolean, parked: boolean, call: any | null) => {
    run('UPDATE call_devices SET last_upload_at = ? WHERE id = ?', nowIso(), d.id);
    // "verified" is true because the stored bytes were read back and hashed before this answer.
    res.status(status).json(v2
      ? { id, duplicate, parked, verified: true, sha256: m.sha256, size: data.length, match_status: call?.match_status ?? null, phone_call_id: call?.id ?? null }
      : { id, duplicate });
  };

  const seen = findByHash(m.sha256);
  // The same bytes already came from another phone. Nothing about that file, its call or its lead is told to this one.
  if (seen && !ownFile(d, seen)) return reply(200, 0, true, false, null);
  const since = istDayStart();

  if (isTest) {
    if (syncPolicy().recordings_enabled === false) throw new HttpError(422, RECORDINGS_OFF);
    if (!seen && testUploadsToday(d.id, since) >= MAX_TEST_UPLOADS_PER_DAY) throw new HttpError(429, 'This phone has sent too many test recordings today. Try again tomorrow.');
    const saved = parkRecording({ data, phone_call_id: null, user_id: req.user.id, device_id: d.id, purpose: 'test', filename: m.filename, duration_seconds: m.duration_seconds ?? null, recorded_at: recordedAt });
    return reply(saved.duplicate ? 200 : 201, saved.id, saved.duplicate, saved.parked, null);
  }

  if (seen && !(seen.parked && seen.purpose === 'test')) {
    const call = seen.phone_call_id ? get<any>('SELECT id, match_status FROM phone_calls WHERE id = ?', seen.phone_call_id) : null;
    return reply(200, seen.id, true, seen.parked, call ?? null);
  }
  // Checked before the call is looked up, so a phone over its limit leaves nothing behind.
  if (!seen && uploadsToday(d.id, since) >= MAX_UPLOADS_PER_DAY) throw new HttpError(429, 'This phone has reached today\'s limit for recordings. The rest will be sent tomorrow.');

  const call = resolveCallForRecording(d, {
    started_ms: started, duration_seconds: m.duration_seconds ?? null, number: m.number ?? null,
    call: m.call_started_ms !== undefined && m.call_type ? { started_ms: m.call_started_ms, type: m.call_type, number: m.call_number ?? null, duration_seconds: m.call_duration ?? 0 } : null,
  });
  const why = unwanted(call);
  if (why) throw new HttpError(422, why);
  const matched = call.match_status === 'matched' && call.lead_id;

  // The same file was sent earlier as a set-up test: keep the one copy and give it its real place.
  if (seen) {
    const id = tx(() => {
      if (matched) {
        const filed = fileParked(seen.id, call.lead_id, call.call_id ?? null, call.id)!;
        run(`UPDATE phone_calls SET recording_status = 'uploaded' WHERE id = ?`, call.id);
        return filed;
      }
      run(`UPDATE call_recordings_parked SET purpose = 'review', phone_call_id = ? WHERE id = ?`, call.id, seen.id);
      run(`UPDATE phone_calls SET recording_status = 'parked' WHERE id = ?`, call.id);
      return seen.id;
    });
    broadcast('leads');
    return reply(200, id, true, !matched, call);
  }

  const common = { data, user_id: call.user_id as number, device_id: d.id, filename: m.filename, duration_seconds: m.duration_seconds ?? null, recorded_at: recordedAt };
  const saved = matched
    ? saveRecording({ ...common, lead_id: call.lead_id, call_id: call.call_id ?? null, source: 'phone', phone_call_id: call.id })
    : parkRecording({ ...common, phone_call_id: call.id, purpose: 'review' });
  if (!saved.duplicate) run('UPDATE phone_calls SET recording_status = ? WHERE id = ?', saved.parked ? 'parked' : 'uploaded', call.id);
  reply(saved.duplicate ? 200 : 201, saved.id, saved.duplicate, saved.parked, call);
});

/** The set-up wizard asks whether its test file really reached the CRM. Only this phone's own uploads count. */
callSync.get('/recordings/test-status', (req: DeviceRequest, res) => {
  const { sha256 } = z.object({ sha256: sha }).parse(req.query);
  const row = get<any>('SELECT id, size, mime, duration_seconds, created_at FROM call_recordings_parked WHERE file_hash = ? AND device_id = ?', sha256, req.device!.id)
    ?? get<any>('SELECT id, size, mime, duration_seconds, created_at FROM call_recordings WHERE file_hash = ? AND device_id = ?', sha256, req.device!.id);
  if (!row) return res.json({ received: false });
  res.json({ received: true, id: row.id, size: row.size, mime: row.mime, duration_seconds: row.duration_seconds ?? 0, received_at: row.created_at });
});

// ---------- Compatibility ----------
const COMPAT = ['compatible', 'partial', 'not_compatible'] as const;
const compatBody = z.object({
  v: z.unknown().optional(),
  claimed_status: z.enum(COMPAT).optional(),
  manufacturer: cut(60).default(''),
  model: cut(60).default(''),
  android_version: cut(20).default(''),
  sdk_int: z.number().int().min(0).max(1000).default(0),
  app_version: cut(20).default(''),
  dialer_package: cut(120).default(''),
  dialer_label: cut(80).default(''),
  recording_source: z.enum(['mediastore', 'folder', 'none']).default('none'),
  recording_folder: cut(200).default(''),
  recording_format: cut(40).default(''),
  detection_delay_seconds: z.number().int().min(0).max(86400).nullish(),
  upload_result: z.enum(['ok', 'failed', 'skipped']).default('skipped'),
  test_sha256: sha.optional(),
  checks: z.array(z.object({ key: cut(40), ok: z.boolean(), detail: cut(300).default('') })).max(30).default([]),
  notes: cut(2000).default(''),
  folders: folderReport.optional(),
});

/**
 * The phone reports its set-up test. The verdict is the server's own, from what really arrived:
 * a phone that says "compatible" but sent no test recording is not marked compatible.
 */
callSync.post('/compat', (req: DeviceRequest, res) => {
  const b = compatBody.parse(req.body);
  const d = req.device!;
  if (get<{ n: number }>('SELECT COUNT(*) n FROM call_device_reports WHERE device_id = ? AND created_at >= ?', d.id, istDayStart())!.n >= MAX_COMPAT_REPORTS_PER_DAY) {
    throw new HttpError(429, 'This phone has sent too many set-up reports today. Try again tomorrow.');
  }
  const hour = minutesFromNow(-60);
  const test = b.test_sha256
    ? get<any>('SELECT id, 1 AS parked FROM call_recordings_parked WHERE file_hash = ? AND device_id = ? AND created_at >= ?', b.test_sha256, d.id, hour)
      ?? get<any>('SELECT id, 0 AS parked FROM call_recordings WHERE file_hash = ? AND device_id = ? AND created_at >= ?', b.test_sha256, d.id, hour)
    : undefined;
  const fresh = get<any>('SELECT last_call_sync_at FROM call_devices WHERE id = ?', d.id)!;
  const callsArrive = Boolean(get('SELECT 1 AS x FROM phone_calls WHERE phone_uid = ? AND created_at >= ? LIMIT 1', d.phone_uid, hour))
    || Boolean(fresh.last_call_sync_at && fresh.last_call_sync_at >= hour);
  const callLogOk = b.checks.some((c) => c.key === 'call_log_permission' && c.ok);

  const reasons: string[] = [];
  let status: (typeof COMPAT)[number];
  if (test && (callsArrive || callLogOk)) {
    status = 'compatible';
    reasons.push('The test recording reached the CRM and was checked.');
    reasons.push(callsArrive ? 'This phone\'s call list reaches the CRM.' : 'The phone can read its call list.');
  } else if (test) {
    status = 'partial';
    reasons.push('The test recording reached the CRM.');
    reasons.push('No call list has reached the CRM from this phone. Allow the Call logs permission and sync again.');
  } else if (callsArrive) {
    status = 'partial';
    reasons.push('This phone\'s call list reaches the CRM, so calls will be listed.');
    reasons.push('No test recording reached the CRM in the last hour, so recordings cannot be confirmed on this phone.');
  } else {
    status = 'not_compatible';
    reasons.push('No test recording reached the CRM in the last hour.');
    reasons.push('No call list has reached the CRM from this phone in the last hour.');
  }
  if (b.claimed_status && b.claimed_status !== status) reasons.push('The phone reported a different result. The CRM goes by what actually arrived.');
  // The folders the test used, as one more line of the report (same JSON list, no new column).
  const checks = b.folders ? [...b.checks.slice(0, 29), {
    key: 'recordings_folder', ok: b.folders.paths.some(Boolean),
    detail: `${b.folders.method === 'manual' ? 'Chosen by hand' : 'Found automatically'}: ${b.folders.paths.filter(Boolean).join(', ') || 'none'}${
      b.folders.last_new_file_ms ? ` · newest file ${storedTime(b.folders.last_new_file_ms)} UTC` : ''}`.slice(0, 300),
  }] : b.checks;
  if (b.folders) saveFolders(d.id, b.folders);

  const { id } = run(
    `INSERT INTO call_device_reports(device_id, user_id, manufacturer, model, android_version, sdk_int, app_version, dialer_package, dialer_label, status, claimed_status,
       recording_source, recording_folder, recording_format, detection_delay_seconds, upload_result, test_parked_id, checks, notes)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    d.id, req.user.id, b.manufacturer, b.model, b.android_version, b.sdk_int, b.app_version, b.dialer_package, b.dialer_label, status, b.claimed_status ?? '',
    b.recording_source, b.folders ? folderText(b.folders) || b.recording_folder : b.recording_folder, b.recording_format, b.detection_delay_seconds ?? null,
    b.upload_result, test?.parked ? test.id : null, JSON.stringify(checks), b.notes,
  );
  run('UPDATE call_devices SET compat_status = ?, compat_checked_at = ? WHERE id = ?', status, nowIso(), d.id);
  audit(null, 'callsync.compat', 'call_device', d.id, `${status}${b.claimed_status && b.claimed_status !== status ? ` (phone said ${b.claimed_status})` : ''}`);
  res.json({ id, status, reasons });
});

callSync.get('/app-info', (_req, res) => {
  const app = callApp();
  res.json({
    latest_version_code: app?.version_code ?? 0, latest_version_name: app?.version_name ?? '', download_path: '/api/call-app/download',
    size: app?.size ?? 0, sha256: app?.sha256 ?? '',
  });
});

// ---------- Listening in the CRM ----------
const anyOf = (...actions: Action[]) => (req: Request, _res: Response, next: NextFunction) => {
  if (!actions.some((a) => req.user.permissions.includes(a))) throw new HttpError(403, 'You do not have permission to do that.');
  next();
};

const LISTEN_MINUTES = 30;
interface AccessLog { play: string; download: string; entity: string; detail: string }

/**
 * Sends audio with seeking. Every listen and download is on record: a request for the whole file or
 * from its start is always logged, and a request for a later part is logged too unless this same
 * person already has a logged listen of this recording in the last half hour (that is seeking).
 * Nobody can read a recording without a line in the log by asking for it from the second byte.
 */
function stream(req: Request, res: Response, row: { id: number; mime: string }, data: Buffer, name: string, log: AccessLog) {
  const download = req.query.download === '1';
  if (download && !req.user.permissions.includes('recording.download')) throw new HttpError(403, 'You do not have permission to download recordings.');
  const range = /^bytes=(\d*)-(\d*)$/.exec(req.header('range') ?? '');
  const action = download ? log.download : log.play;
  const fromStart = !range || range[1] === '' || Number(range[1]) === 0;
  const onRecord = () => Boolean(get(
    'SELECT 1 AS x FROM audit_log WHERE entity = ? AND entity_id = ? AND action = ? AND actor_id = ? AND created_at >= ? LIMIT 1',
    log.entity, String(row.id), action, req.user.id, minutesFromNow(-LISTEN_MINUTES),
  ));
  if (fromStart || !onRecord()) audit(req, action, log.entity, row.id, log.detail);
  res.setHeader('Content-Type', row.mime);
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Accept-Ranges', 'bytes');
  if (download) res.setHeader('Content-Disposition', `attachment; filename="${name}-${row.id}.${row.mime.split('/')[1].replace('mpeg', 'mp3').replace('mp4', 'm4a')}"`);
  if (range) {
    const start = range[1] === '' ? Math.max(0, data.length - Number(range[2])) : Number(range[1]);
    const end = range[1] !== '' && range[2] ? Math.min(Number(range[2]), data.length - 1) : data.length - 1;
    if (start >= data.length || start > end) return res.status(416).setHeader('Content-Range', `bytes */${data.length}`).end();
    res.status(206).setHeader('Content-Range', `bytes ${start}-${end}/${data.length}`);
    return res.send(data.subarray(start, end + 1));
  }
  res.send(data);
}

/**
 * A recording on a lead this person may work. A recording on a lead they cannot see answers exactly
 * like one that does not exist, so recording ids cannot be probed. The same goes for a colleague's recording on a shared lead.
 * It needs the listen permission, except for the person's own calls on a shared lead. Without it every other id gets the same
 * refusal, real or not.
 */
function listenable(req: Request, id: number) {
  const row = get<any>('SELECT * FROM call_recordings WHERE id = ? AND deleted_at IS NULL', id);
  if (row ? !mayListen(req.user, row) : !req.user.permissions.includes('recording.listen')) throw new HttpError(403, 'You do not have permission to do that.');
  if (!row || !canSeeWork(req.user, 'call_recordings', row.id)) throw new HttpError(404, 'Recording not found.');
  try {
    workLead(req.user, row.lead_id);
  } catch (e) {
    if (e instanceof HttpError && e.status === 404) throw new HttpError(404, 'Recording not found.');
    throw e;
  }
  return row;
}

const SIGNED_TTL_SECONDS = 900; // 15 minutes

/**
 * Generates a short-lived, HMAC-SHA256 signed URL for streaming or downloading a recording.
 * Even with a signed link, the server re-verifies the user's account and permissions on access,
 * and logs every play or download in the audit log.
 */
recordings.post('/call-recordings/:id/signed-url', (req, res) => {
  const { download = false } = z.object({ download: z.boolean().optional() }).parse(req.body ?? {});
  if (download && !req.user.permissions.includes('recording.download')) {
    throw new HttpError(403, 'You do not have permission to download recordings.');
  }
  const row = listenable(req, Number(req.params.id));
  const expires = Math.floor(Date.now() / 1000) + SIGNED_TTL_SECONDS;
  const dl = download ? '1' : '0';
  const sig = signHmac(`rec:${row.id}:${req.user.id}:${expires}:${dl}`);
  const url = `/api/call-recordings/${row.id}/stream?uid=${req.user.id}&expires=${expires}&dl=${dl}&sig=${sig}`;
  audit(req, download ? 'recording.signed_download_url' : 'recording.signed_play_url', 'call_recording', row.id, `lead ${row.lead_id}; expires in ${SIGNED_TTL_SECONDS}s`);
  res.json({ url, token: sig, expires_at: new Date(expires * 1000).toISOString(), expires_in_seconds: SIGNED_TTL_SECONDS });
});

/**
 * Streams a recording via a time-limited HMAC-SHA256 signed link.
 * Mounted before cookie auth so audio players and expiring download links work seamlessly,
 * while strictly validating signature, expiry, active user status, and lead permissions.
 */
publicRecordingStream.get('/call-recordings/:id/stream', (req, res) => {
  const recId = Number(req.params.id);
  const uid = Number(req.query.uid);
  const expires = Number(req.query.expires);
  const dl = String(req.query.dl ?? '0') === '1' ? '1' : '0';
  const sig = String(req.query.sig ?? '');
  if (!Number.isInteger(recId) || recId <= 0 || !Number.isInteger(uid) || uid <= 0 || !Number.isFinite(expires) || !sig) {
    throw new HttpError(403, 'This recording link is not valid.');
  }
  if (expires < Math.floor(Date.now() / 1000)) {
    throw new HttpError(403, 'This recording link has expired.');
  }
  if (!verifyHmac(`rec:${recId}:${uid}:${expires}:${dl}`, sig)) {
    throw new HttpError(403, 'This recording link is not valid.');
  }
  const user = userById(uid);
  // Whether this person may still listen to this recording is checked again below.
  if (!user) {
    throw new HttpError(403, 'You do not have permission to listen to recordings.');
  }
  if ((dl === '1' || req.query.download === '1') && !user.permissions.includes('recording.download')) {
    throw new HttpError(403, 'You do not have permission to download recordings.');
  }
  req.user = user;
  if (dl === '1') req.query.download = '1';
  const row = listenable(req, recId);
  stream(req, res, row, readStored(row.storage_name), 'call', { play: 'recording.play', download: 'recording.download', entity: 'call_recording', detail: `lead ${row.lead_id}` });
});

/**
 * Streams a recording to someone an admin has allowed to listen, and only on leads they can see.
 * Seeking works. Every listen and download is logged.
 */
recordings.get('/call-recordings/:id/play', (req, res) => {
  const row = listenable(req, Number(req.params.id));
  // The file is opened only after the checks, so nothing about it is told to someone who may not hear it.
  stream(req, res, row, readStored(row.storage_name), 'call', { play: 'recording.play', download: 'recording.download', entity: 'call_recording', detail: `lead ${row.lead_id}` });
});

/** A recording with no lead yet. Only people who both listen and manage recordings, and only for their own team's calls. */
recordings.get('/call-recordings/parked/:id/play', requirePermission('recording.listen'), requirePermission('recording.manage'), (req, res) => {
  const row = get<any>('SELECT * FROM call_recordings_parked WHERE id = ? AND deleted_at IS NULL', Number(req.params.id));
  if (!row || !inCallScope(req.user, row.user_id)) throw new HttpError(404, 'Recording not found.');
  stream(req, res, row, readStored(row.storage_name), 'call-unlinked', {
    play: 'recording.play_parked', download: 'recording.download_parked', entity: 'call_recording_parked', detail: `call ${row.phone_call_id ?? 'none'}`,
  });
});

/** A recording on a lead this person may see. Admins can also reach recordings of deleted leads, to remove them. */
function filedRecording(req: Request, id: number) {
  const row = get<any>('SELECT * FROM call_recordings WHERE id = ? AND deleted_at IS NULL', id);
  if (!row) throw new HttpError(404, 'Recording not found.');
  if (req.user.role !== 'admin') {
    if (!canSeeWork(req.user, 'call_recordings', row.id)) throw new HttpError(404, 'Recording not found.');
    try { viewLead(req.user, row.lead_id); } catch { throw new HttpError(404, 'Recording not found.'); }
  }
  return row;
}

recordings.delete('/call-recordings/parked/:id', requirePermission('recording.manage'), (req, res) => {
  const row = get<any>('SELECT id, user_id, phone_call_id FROM call_recordings_parked WHERE id = ? AND deleted_at IS NULL', Number(req.params.id));
  if (!row || !inCallScope(req.user, row.user_id)) throw new HttpError(404, 'Recording not found.');
  // Goes to the Trash for 30 days, where it can be restored.
  trashParked(row.id, req.user.id);
  audit(req, 'recording.delete_parked', 'call_recording_parked', row.id, `call ${row.phone_call_id ?? 'none'}; moved to the Trash`);
  res.json({ ok: true });
});

recordings.delete('/call-recordings/:id', requirePermission('recording.manage'), (req, res) => {
  const row = filedRecording(req, Number(req.params.id));
  trashRecording(row.id, req.user.id);
  audit(req, 'recording.delete', 'call_recording', row.id, `lead ${row.lead_id}; moved to the Trash`);
  broadcast('leads');
  res.json({ ok: true });
});

/** Anyone who may listen can flag a recording for a manager to review. */
recordings.post('/call-recordings/:id/flag', (req, res) => {
  const row = listenable(req, Number(req.params.id));
  const { reason } = z.object({ reason: z.string().trim().min(3, 'Say in a few words why you are flagging this.').max(300) }).parse(req.body);
  const lead = get<any>('SELECT id, name FROM leads WHERE id = ?', row.lead_id)!;
  run('UPDATE call_recordings SET flagged_at = ?, flagged_by = ?, flag_reason = ? WHERE id = ?', nowIso(), req.user.id, reason, row.id);
  audit(req, 'recording.flag', 'call_recording', row.id, reason);
  // Managers above the employee who are allowed to manage recordings are told.
  for (const managerId of row.user_id ? managerChain(row.user_id) : []) {
    if (managerId !== req.user.id && userById(managerId)?.permissions.includes('recording.manage')) {
      notify(managerId, 'A call recording was flagged', `${lead.name}: ${reason}`, `/leads/${lead.id}`);
    }
  }
  broadcast('leads');
  res.json({ ok: true });
});

recordings.delete('/call-recordings/:id/flag', requirePermission('recording.manage'), (req, res) => {
  const row = filedRecording(req, Number(req.params.id));
  run(`UPDATE call_recordings SET flagged_at = NULL, flagged_by = NULL, flag_reason = '' WHERE id = ?`, row.id);
  audit(req, 'recording.unflag', 'call_recording', row.id);
  broadcast('leads');
  res.json({ ok: true });
});

/** Who listened to or downloaded this recording, newest first. */
recordings.get('/call-recordings/:id/access', requirePermission('recording.manage'), (req, res) => {
  const row = filedRecording(req, Number(req.params.id));
  res.json({
    rows: all(
      `SELECT a.action, COALESCE(${personSql(req.user, 'u', String(Number(row.lead_id)))}, 'System') AS actor, a.ip, a.created_at FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id
       WHERE a.entity = 'call_recording' AND a.entity_id = ? ORDER BY a.id DESC LIMIT 100`,
      String(row.id),
    ),
  });
});

// ---------- Phones, for admins and managers ----------
const parseJson = <T>(text: string, fallback: T): T => {
  try { return JSON.parse(text) as T; } catch { return fallback; }
};

/** File names from a phone's dialer usually hold the customer's number. Long runs of digits are hidden for roles that may not see numbers. */
export const hideDigits = (text: string) => String(text ?? '').replace(/\d{7,}/g, '\u2022\u2022\u2022\u2022');

export type DeviceHealthStatus =
  | 'FULLY SUPPORTED'
  | 'PARTIALLY SUPPORTED'
  | 'RECORDING UNAVAILABLE'
  | 'PERMISSION REQUIRED'
  | 'UPLOAD FAILURE'
  | 'DEVICE OFFLINE';

function computeHealthAndTroubleshooting(d: any, online: boolean, permissions: Record<string, boolean>): { health_status: DeviceHealthStatus; troubleshooting: string[] } {
  const steps: string[] = [];
  const maker = `${d.manufacturer ?? ''} ${d.model ?? ''}`.toLowerCase();
  const dialer = String(d.dialer_package ?? '').toLowerCase();
  const hasPerms = Object.keys(permissions).length > 0;
  const missingCallLog = hasPerms && permissions.call_log === false;
  const missingAudioAndFolder = hasPerms && permissions.audio === false && permissions.folder === false;

  if (d.status !== 'active' || !online) {
    steps.push('Open the CRM Call Sync app on the employee phone and check internet connectivity.');
    if (d.status !== 'active') steps.push(`Device status is "${d.status}". Ask the employee to sign in again.`);
    if (maker.includes('samsung')) steps.push('Samsung: Settings → Battery → Background usage limits → Never auto sleeping apps → add CRM Call Sync.');
    else if (maker.includes('xiaomi') || maker.includes('redmi') || maker.includes('poco')) steps.push('Xiaomi/Redmi/POCO: App Info → enable Autostart and set Battery Saver to No restrictions.');
    else if (maker.includes('vivo') || maker.includes('iqoo')) steps.push('Vivo/iQOO: Settings → Battery → Background power consumption → allow High background power usage for CRM Call Sync.');
    else if (maker.includes('oppo') || maker.includes('realme') || maker.includes('oneplus')) steps.push('Oppo/Realme/OnePlus: App Info → Battery usage → enable Allow background activity and Auto-launch.');
    else steps.push('Disable Android battery optimization for CRM Call Sync so background sync is not paused.');
    return { health_status: 'DEVICE OFFLINE', troubleshooting: steps };
  }

  if (missingCallLog || missingAudioAndFolder) {
    if (missingCallLog) steps.push('Allow the Call logs permission inside CRM Call Sync → Permissions and setup.');
    if (missingAudioAndFolder) steps.push('Allow Music and audio permission, or pick the dialer recordings folder in CRM Call Sync → Permissions and setup.');
    if (permissions.battery_unrestricted === false) steps.push('Set Battery usage to Unrestricted in Permissions and setup.');
    return { health_status: 'PERMISSION REQUIRED', troubleshooting: steps };
  }

  if (Number(d.queue_failed) > 0) {
    steps.push('Open CRM Call Sync → Diagnostics on the phone and tap Retry failed uploads.');
    if (d.last_error) steps.push(`Last reported error: ${d.last_error}`);
    steps.push('Check if Wi-Fi-only upload policy or upload hours are holding back files, or if the file exceeds the size limit.');
    return { health_status: 'UPLOAD FAILURE', troubleshooting: steps };
  }

  if (d.compat_status === 'compatible' || (d.compat_status === 'unknown' && hasPerms && permissions.call_log && (permissions.audio || permissions.folder) && (d.recording_source === 'folder' || d.recording_source === 'mediastore'))) {
    if (permissions.battery_unrestricted === false) steps.push('Tip: Allow Unrestricted battery usage so background sync runs without delay.');
    if (!steps.length) steps.push('All required permissions and recording storage access are active.');
    return { health_status: 'FULLY SUPPORTED', troubleshooting: steps };
  }

  if (d.compat_status === 'partial') {
    if (dialer.includes('com.google.android.dialer')) {
      steps.push('This phone uses the Google Phone dialer, which keeps call recordings inside private app storage inaccessible to other apps. Call logs sync normally, but recordings require a phone with a native dialer that saves files to shared storage (e.g., Samsung Indian models).');
    } else if (maker.includes('samsung')) {
      steps.push('Samsung Phone app: open Phone → 3 dots → Settings → Record calls → turn on Auto record calls (All calls), and select Internal storage/Recordings/Call.');
    } else if (maker.includes('xiaomi') || maker.includes('redmi') || maker.includes('poco')) {
      steps.push('MIUI/HyperOS dialer: open Phone → Settings → Call recording → Record calls automatically, and select MIUI/sound_recorder/call_rec.');
    } else {
      steps.push('Calls are syncing, but no test recording reached the CRM. Enable automatic call recording in the native Phone app and run the Setup Wizard test call.');
    }
    return { health_status: 'PARTIALLY SUPPORTED', troubleshooting: steps };
  }

  if (d.compat_status === 'not_compatible') {
    steps.push('Run the 8-step Setup Wizard inside CRM Call Sync and complete the 10-second test call.');
    if (dialer.includes('com.google.android.dialer')) {
      steps.push('Google Phone dialer detected: native recordings are stored privately and cannot be exported automatically.');
    }
    return { health_status: 'RECORDING UNAVAILABLE', troubleshooting: steps };
  }

  steps.push('Setup test has not been completed yet. Open CRM Call Sync on this phone and run the Setup Wizard with a test call.');
  return { health_status: 'PARTIALLY SUPPORTED', troubleshooting: steps };
}

export function deviceView(d: any, numbersHidden = false) {
  const since = istDayStart();
  const version = policyVersion();
  const online = d.status === 'active' && Boolean(d.last_seen_at) && d.last_seen_at >= minutesFromNow(-offlineMinutes());
  const permissions = parseJson<Record<string, boolean>>(d.permissions, {});
  const { health_status, troubleshooting } = computeHealthAndTroubleshooting(d, online, permissions);
  return {
    id: d.id, name: d.name, manufacturer: d.manufacturer, model: d.model, android_version: d.android_version, app_version: d.app_version, status: d.status,
    registered_at: d.registered_at, last_seen_at: d.last_seen_at, last_upload_at: d.last_upload_at, user_name: d.user_name,
    uploads: get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE device_id = ? AND deleted_at IS NULL', d.id)!.n,
    user_id: d.user_id, phone_uid: d.phone_uid,
    online,
    sdk_int: d.sdk_int, app_version_code: d.app_version_code, dialer_package: d.dialer_package, dialer_label: d.dialer_label,
    battery_percent: d.battery_percent, charging: Boolean(d.charging), network: d.network,
    permissions,
    recording_source: d.recording_source, recording_folder: numbersHidden ? hideDigits(d.recording_folder) : d.recording_folder,
    recording_folders: foldersOf(d.id, numbersHidden),
    queue_calls: d.queue_calls, queue_pending: d.queue_pending, queue_failed: d.queue_failed,
    last_failures: parseJson<{ filename: string; error: string; attempts: number }[]>(d.last_failures, [])
      .map((f) => ({ filename: numbersHidden ? hideDigits(f.filename) : f.filename, error: numbersHidden ? hideDigits(f.error) : f.error, attempts: f.attempts })),
    last_error: numbersHidden ? hideDigits(d.last_error) : d.last_error, free_storage_mb: d.free_storage_mb, last_call_sync_at: d.last_call_sync_at,
    compat_status: d.compat_status, compat_checked_at: d.compat_checked_at, notice_ack_at: d.notice_ack_at,
    calls_today: get<{ n: number }>('SELECT COUNT(*) n FROM phone_calls WHERE device_id = ? AND started_at >= ? AND deleted_at IS NULL', d.id, since)!.n,
    uploads_today: uploadsToday(d.id, since),
    policy_current: d.policy_version_seen >= version,
    assigned_at: d.assigned_at, released_at: d.released_at,
    selected_sim: d.selected_sim || 'all',
    sim_slots: parseJson<string[]>(d.sim_slots, []),
    private_numbers_count: d.private_numbers_count ?? 0,
    call_state: d.call_state || 'idle',
    call_state_at: d.call_state_at ?? null,
    health_status,
    troubleshooting,
  };
}

/** A phone whose employee is on this person's team. 404 for anyone else's, so ids cannot be probed. */
export function scopedDevice(req: Request, id: number) {
  const d = get<any>('SELECT d.*, u.name AS user_name FROM call_devices d JOIN users u ON u.id = d.user_id WHERE d.id = ? AND d.deleted_at IS NULL', id);
  if (!d || !inCallScope(req.user, d.user_id)) throw new HttpError(404, 'Phone not found.');
  return d;
}

recordings.get('/call-devices', anyOf('recording.manage', 'calls.monitor'), (req, res) => {
  const scope = callScopeSql(req.user, 'd.user_id');
  const stats = storageStats(req.user);
  res.json({
    devices: all<any>(`SELECT d.*, u.name AS user_name FROM call_devices d JOIN users u ON u.id = d.user_id WHERE d.deleted_at IS NULL AND ${scope.sql} ORDER BY d.status, u.name`, ...scope.params)
      .map((d) => deviceView(d, phoneMasked(req.user))),
    storage_bytes: stats.bytes,
    recordings: stats.recordings,
  });
});

recordings.post('/call-devices/:id/disable', requirePermission('recording.manage'), (req, res) => {
  const d = scopedDevice(req, Number(req.params.id));
  run(`UPDATE call_devices SET status = 'disabled', released_at = COALESCE(released_at, ?) WHERE id = ?`, nowIso(), d.id);
  audit(req, 'callsync.device_disabled', 'call_device', d.id, `${d.user_name}, ${d.name || d.model}`);
  res.json({ ok: true });
});

recordings.post('/call-devices/:id/enable', requirePermission('recording.manage'), (req, res) => {
  const d = scopedDevice(req, Number(req.params.id));
  if (d.status !== 'disabled') throw new HttpError(400, 'This phone is not switched off.');
  // Signing in is allowed again; the employee still has to sign in on the phone.
  run(`UPDATE call_devices SET status = 'signed_out' WHERE id = ?`, d.id);
  audit(req, 'callsync.device_enabled', 'call_device', d.id, `${d.user_name}, ${d.name || d.model}`);
  res.json({ ok: true });
});

recordings.post('/call-devices/:id/unlink', requirePermission('recording.manage'), (req, res) => {
  const d = scopedDevice(req, Number(req.params.id));
  run(`UPDATE call_devices SET status = 'unlinked', released_at = COALESCE(released_at, ?), token_hash = ? WHERE id = ?`, nowIso(), deadToken(), d.id);
  audit(req, 'callsync.device_unlinked', 'call_device', d.id, `${d.user_name}, ${d.name || d.model}`);
  res.json({ ok: true });
});

/**
 * Hands a signed-in phone to another employee without a new sign-in. At its next check-in the phone shows
 * the new name and the notice again, and it sends nothing more until the new person taps "I understand".
 */
recordings.post('/call-devices/:id/reassign', requirePermission('recording.manage'), (req, res) => {
  const { user_id: userId } = z.object({ user_id: z.number().int().positive() }).parse(req.body);
  const d = scopedDevice(req, Number(req.params.id));
  const target = get<any>('SELECT id, name, status FROM users WHERE id = ?', userId);
  if (!target || target.status !== 'active') throw new HttpError(400, 'That user is not active.');
  if (!inCallScope(req.user, target.id)) throw new HttpError(400, 'You can only give a phone to someone on your own team.');
  if (target.id === d.user_id) throw new HttpError(400, 'This phone is already assigned to that person.');
  if (d.status !== 'active') throw new HttpError(400, 'This phone is not signed in. Ask the new person to sign in on it instead.');
  const now = nowIso();
  tx(() => {
    run(`UPDATE call_devices SET status = 'unlinked', released_at = ?, token_hash = ? WHERE id = ?`, now, deadToken(), d.id);
    run(
      `INSERT INTO call_devices(user_id, device_key, name, manufacturer, model, android_version, app_version, token_hash, token_expires_at, status, last_seen_at,
         android_id, phone_uid, assigned_at, released_at, sdk_int, app_version_code, dialer_package, dialer_label, compat_status, compat_checked_at)
       VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(user_id, device_key) DO UPDATE SET name = excluded.name, manufacturer = excluded.manufacturer, model = excluded.model,
         android_version = excluded.android_version, app_version = excluded.app_version, token_hash = excluded.token_hash, token_expires_at = excluded.token_expires_at,
         status = 'active', last_seen_at = excluded.last_seen_at, android_id = excluded.android_id, assigned_at = excluded.assigned_at, released_at = NULL, deleted_at = NULL, deleted_by = NULL,
         sdk_int = excluded.sdk_int, app_version_code = excluded.app_version_code, dialer_package = excluded.dialer_package, dialer_label = excluded.dialer_label,
         compat_status = excluded.compat_status, compat_checked_at = excluded.compat_checked_at, notice_ack_at = NULL`,
      target.id, d.device_key, d.name, d.manufacturer, d.model, d.android_version, d.app_version, d.token_hash, d.token_expires_at, d.last_seen_at,
      d.android_id, d.phone_uid, now, d.sdk_int, d.app_version_code, d.dialer_package, d.dialer_label, d.compat_status, d.compat_checked_at,
    );
  });
  audit(req, 'callsync.device_reassigned', 'call_device', d.id, `${d.name || d.model}: from ${d.user_name} to ${target.name}`);
  res.json({ ok: true });
});
