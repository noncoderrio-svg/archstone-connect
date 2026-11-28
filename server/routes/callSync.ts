// The CRM Call Sync phone app talks to these routes. It signs in once with the employee's own
// CRM login and keeps only a device token. The server always takes the employee from that token.
import { createHash, randomBytes } from 'node:crypto';
import express, { Router, type NextFunction, type Request, type Response } from 'express';
import { z } from 'zod';
import { HttpError, adminNeedsTwoFactor, assertNotLocked, clearFailures, recordFailure, requirePermission, userById, verifyPassword } from '../auth.ts';
import { all, get, minutesFromNow, nowIso, run } from '../db.ts';
import { audit, broadcast, workableLead } from '../services/core.ts';
import { MAX_RECORDING_BYTES, applyCallLog, deleteRecording, fingerprint, matchPhoneCall, readRecording, saveRecording } from '../services/recordings.ts';
import { acceptSecondFactor } from './admin.ts';

export const callSync = Router();
export const recordings = Router();

const TOKEN_DAYS = 90;
const hashToken = (t: string) => createHash('sha256').update(t).digest('hex');

// ---------- Sign in from the phone ----------
const deviceInfo = z.object({
  key: z.string().trim().min(8).max(80),
  name: z.string().trim().max(80).default(''),
  manufacturer: z.string().trim().max(60).default(''),
  model: z.string().trim().max(60).default(''),
  android_version: z.string().trim().max(20).default(''),
  app_version: z.string().trim().max(20).default(''),
});

callSync.post('/login', async (req, res) => {
  const b = z.object({ email: z.string().trim().toLowerCase(), password: z.string().max(200), code: z.string().trim().max(20).optional(), device: deviceInfo }).parse(req.body);
  const key = `${req.ip}|${b.email}`;
  assertNotLocked(key);
  const row = get<any>('SELECT id, password_hash, status, totp_enabled, totp_secret, totp_last_step, recovery_codes FROM users WHERE email = ?', b.email);
  const valid = row ? await verifyPassword(b.password, row.password_hash) : false;
  if (!row || !valid || row.status !== 'active') {
    recordFailure(key);
    audit(null, 'callsync.login_failed', 'user', '', b.email);
    throw new HttpError(401, 'Incorrect email or password.');
  }
  if (row.totp_enabled) {
    if (!b.code) return res.json({ needs_code: true });
    if (!acceptSecondFactor(row, b.code)) {
      recordFailure(key);
      throw new HttpError(401, 'That code is not correct.');
    }
  }
  const user = userById(row.id)!;
  if (user.must_change_password) throw new HttpError(403, 'Set a new password on the CRM website first, then sign in here.');
  if (adminNeedsTwoFactor(user)) throw new HttpError(403, 'Set up two-factor login on the CRM website first.');
  clearFailures(key);
  const token = randomBytes(32).toString('base64url');
  const d = b.device;
  run(
    `INSERT INTO call_devices(user_id, device_key, name, manufacturer, model, android_version, app_version, token_hash, token_expires_at, status, last_seen_at)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?)
     ON CONFLICT(user_id, device_key) DO UPDATE SET name = excluded.name, manufacturer = excluded.manufacturer, model = excluded.model,
       android_version = excluded.android_version, app_version = excluded.app_version, token_hash = excluded.token_hash,
       token_expires_at = excluded.token_expires_at, status = 'active', last_seen_at = excluded.last_seen_at`,
    user.id, d.key, d.name, d.manufacturer, d.model, d.android_version, d.app_version, hashToken(token), minutesFromNow(TOKEN_DAYS * 1440), nowIso(),
  );
  audit(null, 'callsync.login', 'user', user.id, `${d.manufacturer} ${d.model}`.trim());
  res.json({ token, user: { id: user.id, name: user.name, role: user.role }, expires_days: TOKEN_DAYS });
});

// ---------- Every other route needs the device token ----------
interface DeviceRequest extends Request { device?: { id: number; user_id: number } }

function deviceAuth(req: DeviceRequest, _res: Response, next: NextFunction) {
  const token = (req.header('authorization') ?? '').replace(/^Bearer\s+/i, '');
  if (!token) throw new HttpError(401, 'Please sign in.');
  const device = get<any>(`SELECT * FROM call_devices WHERE token_hash = ? AND status = 'active' AND token_expires_at > ?`, hashToken(token), nowIso());
  if (!device) throw new HttpError(401, 'This phone is signed out. Please sign in again.');
  const user = userById(device.user_id);
  if (!user) throw new HttpError(401, 'This account is not active.');
  req.user = user;
  req.device = { id: device.id, user_id: device.user_id };
  // Kept signed in while in use; the token still ends if the phone is not used for 90 days.
  if (!device.last_seen_at || device.last_seen_at < minutesFromNow(-1440)) {
    run('UPDATE call_devices SET last_seen_at = ?, token_expires_at = ? WHERE id = ?', nowIso(), minutesFromNow(TOKEN_DAYS * 1440), device.id);
  }
  next();
}
callSync.use(deviceAuth);

callSync.get('/status', (req: DeviceRequest, res) => {
  const d = req.device!;
  res.json({
    user: { id: req.user.id, name: req.user.name, role: req.user.role },
    device: get('SELECT id, name, manufacturer, model, registered_at, last_upload_at FROM call_devices WHERE id = ?', d.id),
    uploaded_today: get<{ n: number }>(`SELECT COUNT(*) n FROM call_recordings WHERE device_id = ? AND created_at >= date('now')`, d.id)!.n,
    uploaded_total: get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE device_id = ?', d.id)!.n,
  });
});

callSync.post('/logout', (req: DeviceRequest, res) => {
  run(`UPDATE call_devices SET status = 'signed_out' WHERE id = ?`, req.device!.id);
  res.json({ ok: true });
});

/**
 * The phone's call list. Only calls made from a lead's Call button are used, to record how long
 * they really lasted. Every other call is ignored and nothing about it is stored.
 */
callSync.post('/calls', (req, res) => {
  const { calls } = z.object({
    calls: z.array(z.object({
      started_at: z.string().max(40),
      duration_seconds: z.number().int().min(0).max(36000),
      number: z.string().max(30).nullish(),
      type: z.enum(['outgoing', 'incoming', 'missed', 'rejected']),
    })).max(500),
  }).parse(req.body);
  let matched = 0;
  for (const c of calls) {
    if (c.type !== 'outgoing') continue;
    const hit = matchPhoneCall(req.user.id, c.started_at, c.number);
    if (!hit) continue;
    applyCallLog(hit.call_id, c.duration_seconds, c.duration_seconds > 0);
    matched += 1;
  }
  if (matched) broadcast('leads');
  res.json({ received: calls.length, matched });
});

const recordingMeta = z.object({
  sha256: z.string().regex(/^[a-f0-9]{64}$/),
  started_at: z.string().max(40),
  duration_seconds: z.coerce.number().int().min(0).max(36000).optional(),
  number: z.string().max(30).optional(),
  filename: z.string().max(200).optional(),
});

/** Asked before uploading, so personal calls and files already uploaded never leave the phone. */
callSync.post('/recordings/check', (req, res) => {
  const m = recordingMeta.parse(req.body);
  if (get('SELECT 1 AS x FROM call_recordings WHERE file_hash = ?', m.sha256)) return res.json({ status: 'duplicate' });
  res.json({ status: matchPhoneCall(req.user.id, m.started_at, m.number) ? 'wanted' : 'not_needed' });
});

callSync.post('/recordings', express.raw({ type: () => true, limit: MAX_RECORDING_BYTES }), (req: DeviceRequest, res) => {
  const m = recordingMeta.parse(req.query);
  const data = req.body as Buffer;
  if (!Buffer.isBuffer(data) || !data.length) throw new HttpError(400, 'The recording file is empty.');
  if (fingerprint(data) !== m.sha256) throw new HttpError(400, 'The file did not arrive complete. It will be sent again.');
  const hit = matchPhoneCall(req.user.id, m.started_at, m.number);
  if (!hit) throw new HttpError(422, 'This recording does not belong to a call made from the CRM.');
  const saved = saveRecording({
    data, lead_id: hit.lead_id, call_id: hit.call_id, user_id: req.user.id, source: 'phone', device_id: req.device!.id,
    filename: m.filename, duration_seconds: m.duration_seconds ?? null, recorded_at: m.started_at.slice(0, 19).replace('T', ' '),
  });
  if (m.duration_seconds) applyCallLog(hit.call_id, m.duration_seconds, true);
  run('UPDATE call_devices SET last_upload_at = ? WHERE id = ?', nowIso(), req.device!.id);
  res.status(saved.duplicate ? 200 : 201).json(saved);
});

// ---------- Listening in the CRM ----------
/**
 * Streams a recording to someone an admin has allowed to listen, and only on leads they can see.
 * Seeking works. Every listen and download is logged.
 */
recordings.get('/call-recordings/:id/play', requirePermission('recording.listen'), (req, res) => {
  const { row, data } = readRecording(Number(req.params.id));
  workableLead(req.user, row.lead_id);
  const download = req.query.download === '1';
  if (download && !req.user.permissions.includes('recording.download')) throw new HttpError(403, 'You do not have permission to download recordings.');
  const range = /^bytes=(\d*)-(\d*)$/.exec(req.header('range') ?? '');
  if (!range || range[1] === '0' || range[1] === '') audit(req, download ? 'recording.download' : 'recording.play', 'call_recording', row.id, `lead ${row.lead_id}`);
  res.setHeader('Content-Type', row.mime);
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Accept-Ranges', 'bytes');
  if (download) res.setHeader('Content-Disposition', `attachment; filename="call-${row.id}.${row.mime.split('/')[1].replace('mpeg', 'mp3').replace('mp4', 'm4a')}"`);
  if (range) {
    const start = range[1] === '' ? Math.max(0, data.length - Number(range[2])) : Number(range[1]);
    const end = range[1] !== '' && range[2] ? Math.min(Number(range[2]), data.length - 1) : data.length - 1;
    if (start >= data.length || start > end) return res.status(416).setHeader('Content-Range', `bytes */${data.length}`).end();
    res.status(206).setHeader('Content-Range', `bytes ${start}-${end}/${data.length}`);
    return res.send(data.subarray(start, end + 1));
  }
  res.send(data);
});

recordings.delete('/call-recordings/:id', requirePermission('recording.manage'), (req, res) => {
  const row = get<any>('SELECT id, lead_id FROM call_recordings WHERE id = ?', Number(req.params.id));
  if (!row) throw new HttpError(404, 'Recording not found.');
  deleteRecording(row.id);
  audit(req, 'recording.delete', 'call_recording', row.id, `lead ${row.lead_id}`);
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- Phones, for admins ----------
recordings.get('/call-devices', requirePermission('recording.manage'), (_req, res) => {
  res.json({
    devices: all(
      `SELECT d.id, d.name, d.manufacturer, d.model, d.android_version, d.app_version, d.status, d.registered_at, d.last_seen_at, d.last_upload_at,
         u.name AS user_name, (SELECT COUNT(*) FROM call_recordings r WHERE r.device_id = d.id) AS uploads
       FROM call_devices d JOIN users u ON u.id = d.user_id ORDER BY d.status, u.name`,
    ),
    storage_bytes: get<{ n: number }>('SELECT COALESCE(SUM(size), 0) n FROM call_recordings')!.n,
    recordings: get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings')!.n,
  });
});

recordings.post('/call-devices/:id/disable', requirePermission('recording.manage'), (req, res) => {
  const { changes } = run(`UPDATE call_devices SET status = 'disabled' WHERE id = ?`, Number(req.params.id));
  if (!changes) throw new HttpError(404, 'Phone not found.');
  audit(req, 'callsync.device_disabled', 'call_device', String(req.params.id));
  res.json({ ok: true });
});
