// Call recordings, kept on the lead that was called. Encrypted on disk, never in a public
// folder, never stored twice, and only played through a signed-in, permission-checked link.
// A recording whose call matches no lead yet is "parked": same encrypted storage, its own table,
// and it moves onto a lead only when a person links the call.
import { createHash, randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, rmSync, statfsSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { HttpError, type SessionUser } from '../auth.ts';
import { config } from '../config.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, setSetting, tx } from '../db.ts';
import { broadcast, normalizePhone } from './core.ts';
import { logActivity } from './leads.ts';
import { dataDir, decrypt, encrypt } from './secrets.ts';
import { anyShared, isShared, workSql } from './sharedLeads.ts';

export const MAX_RECORDING_BYTES = 60 * 1024 * 1024;

/** Audio formats phones and Exotel produce, recognised by their first bytes rather than the file name. */
const AUDIO: { mime: string; test: (d: Buffer) => boolean }[] = [
  { mime: 'audio/mp4', test: (d) => d.subarray(4, 8).toString('latin1') === 'ftyp' }, // m4a, mp4, 3gp
  { mime: 'audio/mpeg', test: (d) => d.subarray(0, 3).toString('latin1') === 'ID3' || (d[0] === 0xff && (d[1] & 0xe0) === 0xe0 && (d[1] & 0x06) !== 0) },
  { mime: 'audio/aac', test: (d) => d[0] === 0xff && (d[1] & 0xf6) === 0xf0 },
  { mime: 'audio/amr', test: (d) => d.subarray(0, 5).toString('latin1') === '#!AMR' },
  { mime: 'audio/ogg', test: (d) => d.subarray(0, 4).toString('latin1') === 'OggS' },
  { mime: 'audio/wav', test: (d) => d.subarray(0, 4).toString('latin1') === 'RIFF' && d.subarray(8, 12).toString('latin1') === 'WAVE' },
  { mime: 'audio/webm', test: (d) => d[0] === 0x1a && d[1] === 0x45 && d[2] === 0xdf && d[3] === 0xa3 },
];
export const audioType = (d: Buffer) => (d.length >= 12 ? AUDIO.find((a) => a.test(d))?.mime ?? null : null);

export const fingerprint = (d: Buffer) => createHash('sha256').update(d).digest('hex');
const folder = () => join(dataDir(), 'recordings');

export interface SaveInput {
  data: Buffer;
  lead_id: number;
  call_id: number | null;
  user_id: number | null;
  source: 'phone';
  device_id?: number | null;
  filename?: string;
  duration_seconds?: number | null;
  recorded_at?: string | null;
  simulated?: boolean;
  /** The phone's own record of the call (table phone_calls), when there is one. */
  phone_call_id?: number | null;
}

export interface ParkInput {
  data: Buffer;
  phone_call_id: number | null;
  user_id: number | null;
  device_id?: number | null;
  purpose?: 'review' | 'test';
  filename?: string;
  duration_seconds?: number | null;
  recorded_at?: string | null;
  simulated?: boolean;
}

export interface StoredFile { id: number; duplicate: boolean; parked: boolean }

/** Where a file with this fingerprint already sits, if anywhere. */
export function findByHash(hash: string): { id: number; parked: boolean; purpose: string; device_id: number | null; phone_call_id: number | null } | null {
  const filed = get<any>('SELECT id, device_id, phone_call_id FROM call_recordings WHERE file_hash = ?', hash);
  if (filed) return { id: filed.id, parked: false, purpose: '', device_id: filed.device_id, phone_call_id: filed.phone_call_id };
  const parked = get<any>('SELECT id, purpose, device_id, phone_call_id FROM call_recordings_parked WHERE file_hash = ?', hash);
  return parked ? { id: parked.id, parked: true, purpose: parked.purpose, device_id: parked.device_id, phone_call_id: parked.phone_call_id } : null;
}

/** Checks the bytes are audio and fit, then writes them encrypted and reads them back to be sure. */
function checkFile(data: Buffer) {
  const mime = audioType(data);
  if (!mime) throw new HttpError(415, 'This file is not a recognised audio recording.');
  if (data.length > MAX_RECORDING_BYTES) throw new HttpError(413, 'This recording is too large.');
  return mime;
}

export const storageFull = (extraBytes: number) => Boolean(config.storageLimitMb) && usedBytes() + extraBytes > config.storageLimitMb * 1024 * 1024;

function writeFile(data: Buffer, hash: string) {
  if (storageFull(data.length)) throw new HttpError(507, 'Storage is full. Ask an admin to free space or shorten how long recordings are kept.');
  const month = nowIso().slice(0, 7);
  const storage = `${month}/${randomBytes(16).toString('hex')}.bin`;
  mkdirSync(join(folder(), month), { recursive: true });
  const path = join(folder(), storage);
  writeFileSync(path, encrypt(data));
  // "Verified" means the stored bytes were read back and still match what the phone sent.
  let ok = false;
  try { ok = fingerprint(decrypt(readFileSync(path))) === hash; } catch { ok = false; }
  if (!ok) {
    rmSync(path, { force: true });
    throw new HttpError(500, 'The recording could not be saved safely. It will be sent again.');
  }
  used = null;
  return storage;
}

/** Saves a recording against its lead. A file already saved (on a lead or parked) is never saved again. */
export function saveRecording(r: SaveInput): StoredFile {
  const mime = checkFile(r.data);
  const hash = fingerprint(r.data);
  return tx(() => {
    const seen = findByHash(hash);
    if (seen) return { id: seen.id, duplicate: true, parked: seen.parked };
    const storage = writeFile(r.data, hash);
    const { id } = run(
      `INSERT INTO call_recordings(call_id, lead_id, user_id, source, device_id, original_filename, storage_name, mime, size, duration_seconds, file_hash, recorded_at, simulated, phone_call_id)
       VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      r.call_id, r.lead_id, r.user_id, r.source, r.device_id ?? null, (r.filename ?? '').slice(0, 200), storage, mime, r.data.length,
      r.duration_seconds ?? null, hash, r.recorded_at ?? null, r.simulated ? 1 : 0, r.phone_call_id ?? null,
    );
    // A timeline note, not a "call": the call itself is already counted once.
    logActivity(r.lead_id, 'recording', r.simulated ? 'Call recording saved (simulated)' : 'Call recording saved', 'From the salesperson\'s phone', r.user_id);
    broadcast('leads');
    return { id, duplicate: false, parked: false };
  });
}

/** Keeps a recording that has no lead yet. Only people who manage recordings can reach it. */
export function parkRecording(r: ParkInput): StoredFile {
  const mime = checkFile(r.data);
  const hash = fingerprint(r.data);
  return tx(() => {
    const seen = findByHash(hash);
    if (seen) return { id: seen.id, duplicate: true, parked: seen.parked };
    const storage = writeFile(r.data, hash);
    const { id } = run(
      `INSERT INTO call_recordings_parked(phone_call_id, user_id, device_id, purpose, original_filename, storage_name, mime, size, duration_seconds, file_hash, recorded_at, simulated)
       VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      r.phone_call_id, r.user_id, r.device_id ?? null, r.purpose ?? 'review', (r.filename ?? '').slice(0, 200), storage, mime, r.data.length,
      r.duration_seconds ?? null, hash, r.recorded_at ?? null, r.simulated ? 1 : 0,
    );
    return { id, duplicate: false, parked: true };
  });
}

/** Moves a parked recording onto a lead. The file itself is not touched or rewritten. */
export function fileParked(parkedId: number, leadId: number, callId: number | null, phoneCallId: number | null): number | null {
  return tx(() => {
    const p = get<any>('SELECT * FROM call_recordings_parked WHERE id = ?', parkedId);
    if (!p) return null;
    const { id } = run(
      `INSERT INTO call_recordings(call_id, lead_id, user_id, source, device_id, original_filename, storage_name, mime, size, duration_seconds, file_hash, recorded_at, simulated, created_at, phone_call_id)
       VALUES(?, ?, ?, 'phone', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      callId, leadId, p.user_id, p.device_id, p.original_filename, p.storage_name, p.mime, p.size, p.duration_seconds, p.file_hash,
      p.recorded_at, p.simulated, p.created_at, phoneCallId ?? p.phone_call_id,
    );
    run('DELETE FROM call_recordings_parked WHERE id = ?', p.id);
    logActivity(leadId, 'recording', p.simulated ? 'Call recording saved (simulated)' : 'Call recording saved', 'From the salesperson\'s phone', p.user_id);
    return id;
  });
}

/** Takes a recording back off a lead and parks it. Its AI results go with it, because they belonged to that lead. */
export function unfileRecording(recordingId: number): number | null {
  return tx(() => {
    const r = get<any>('SELECT * FROM call_recordings WHERE id = ?', recordingId);
    if (!r) return null;
    run('DELETE FROM call_recordings WHERE id = ?', r.id); // call_ai rows go with it (cascade)
    const { id } = run(
      `INSERT INTO call_recordings_parked(phone_call_id, user_id, device_id, purpose, original_filename, storage_name, mime, size, duration_seconds, file_hash, recorded_at, simulated, created_at)
       VALUES(?, ?, ?, 'review', ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      r.phone_call_id, r.user_id, r.device_id, r.original_filename, r.storage_name, r.mime, r.size, r.duration_seconds, r.file_hash, r.recorded_at, r.simulated, r.created_at,
    );
    return id;
  });
}

function readFile(storageName: string) {
  try {
    return decrypt(readFileSync(join(folder(), storageName)));
  } catch {
    throw new HttpError(410, 'This recording file is missing from the server.');
  }
}

/**
 * The decrypted bytes of a stored file, by the name the server itself gave it (never a name from a
 * request). For callers that have already checked who is asking.
 */
export function readStored(storageName: string) {
  if (!/^\d{4}-\d{2}\/[a-f0-9]{32}\.bin$/.test(storageName)) throw new HttpError(410, 'This recording file is missing from the server.');
  return readFile(storageName);
}

export function readRecording(id: number) {
  const row = get<any>('SELECT * FROM call_recordings WHERE id = ?', id);
  if (!row) throw new HttpError(404, 'Recording not found.');
  return { row, data: readFile(row.storage_name) };
}

export function readParked(id: number) {
  const row = get<any>('SELECT * FROM call_recordings_parked WHERE id = ?', id);
  if (!row) throw new HttpError(404, 'Recording not found.');
  return { row, data: readFile(row.storage_name) };
}

/** A call keeps "uploaded" or "parked" while any of its recordings is left, and says "deleted" once none is. */
function afterDelete(phoneCallId: number | null) {
  if (!phoneCallId) return;
  const filed = get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL', phoneCallId)!.n;
  const parked = get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings_parked WHERE phone_call_id = ? AND deleted_at IS NULL', phoneCallId)!.n;
  run('UPDATE phone_calls SET recording_status = ? WHERE id = ?', filed ? 'uploaded' : parked ? 'parked' : 'deleted', phoneCallId);
}

/** Removes one stored file from the disk and forgets the cached storage total. Used when the trash is emptied. */
export function removeStoredFile(storageName: string) {
  if (/^\d{4}-\d{2}\/[a-f0-9]{32}\.bin$/.test(storageName)) rmSync(join(folder(), storageName), { force: true });
  used = null;
}

export function deleteRecording(id: number) {
  const row = get<any>('SELECT storage_name, phone_call_id FROM call_recordings WHERE id = ?', id);
  if (!row) return false;
  rmSync(join(folder(), row.storage_name), { force: true });
  run('DELETE FROM call_recordings WHERE id = ?', id);
  afterDelete(row.phone_call_id);
  used = null;
  return true;
}

export function deleteParked(id: number) {
  const row = get<any>('SELECT storage_name, phone_call_id FROM call_recordings_parked WHERE id = ?', id);
  if (!row) return false;
  rmSync(join(folder(), row.storage_name), { force: true });
  run('DELETE FROM call_recordings_parked WHERE id = ?', id);
  afterDelete(row.phone_call_id);
  used = null;
  return true;
}

let used: { at: number; bytes: number } | null = null;
function usedBytes() {
  if (!used || used.at < Date.now() - 60_000) {
    used = {
      at: Date.now(),
      bytes: get<{ n: number }>('SELECT COALESCE(SUM(size), 0) n FROM call_recordings')!.n + get<{ n: number }>('SELECT COALESCE(SUM(size), 0) n FROM call_recordings_parked')!.n,
    };
  }
  return used.bytes;
}

/**
 * What the admin's storage view shows. Free disk space is 0 when the platform cannot say.
 * For anyone else the total leaves out recordings on shared leads that are not theirs to see, so it does not move with them.
 */
export function storageStats(viewer?: SessionUser) {
  const mine = viewer && viewer.role !== 'admin' && anyShared() ? ` AND ${workSql(viewer, 'call_recordings', 'r')}` : '';
  const filed = get<{ n: number; b: number }>(`SELECT COUNT(*) n, COALESCE(SUM(r.size), 0) b FROM call_recordings r WHERE r.deleted_at IS NULL${mine}`)!;
  const parked = get<{ n: number; b: number }>('SELECT COUNT(*) n, COALESCE(SUM(size), 0) b FROM call_recordings_parked WHERE deleted_at IS NULL')!;
  let free = 0;
  try {
    const s = statfsSync(dataDir());
    free = Number(s.bavail) * Number(s.bsize);
  } catch { free = 0; }
  return { recordings: filed.n, bytes: filed.b, parked: parked.n, parked_bytes: parked.b, limit_mb: config.storageLimitMb, disk_free_bytes: Number.isFinite(free) ? free : 0 };
}

/** Demo mode and tests have no real phone, so a short tone stands in for a recording. Always marked simulated. */
export function sampleRecording(seconds = 3) {
  const rate = 8000;
  const samples = rate * seconds;
  const wav = Buffer.alloc(44 + samples * 2);
  wav.write('RIFF', 0); wav.writeUInt32LE(36 + samples * 2, 4); wav.write('WAVE', 8); wav.write('fmt ', 12);
  wav.writeUInt32LE(16, 16); wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22); wav.writeUInt32LE(rate, 24);
  wav.writeUInt32LE(rate * 2, 28); wav.writeUInt16LE(2, 32); wav.writeUInt16LE(16, 34); wav.write('data', 36); wav.writeUInt32LE(samples * 2, 40);
  const salt = randomBytes(2).readUInt16LE(0) % 200; // Each sample differs, so it is not taken for a repeat.
  for (let i = 0; i < samples; i += 1) wav.writeInt16LE(Math.round(Math.sin((2 * Math.PI * (440 + salt) * i) / rate) * 6000 * Math.min(1, (samples - i) / 800)), 44 + i * 2);
  return wav;
}

// ---------- Phone app ----------
const toStored = (iso: string) => new Date(iso).toISOString().slice(0, 19).replace('T', ' ');

/**
 * On a shared lead another number of the customer belongs to the people who added it. An employee working the same lead is not
 * matched by a number only a colleague knows: their call would show up on the lead by itself and give the colleague away.
 * True for everyone who is not on that lead, and on every other lead.
 */
export const knowsNumberSql = (alias: string, userId: number) => {
  if (!Number.isInteger(userId)) throw new Error('Only whole-number ids may go into SQL.');
  return `(${alias}.created_by IS NULL OR ${alias}.created_by = ${userId}
    OR NOT EXISTS (SELECT 1 FROM lead_members cm WHERE cm.lead_id = ${alias}.lead_id AND cm.user_id = ${userId} AND cm.status != 'removed')
    OR EXISTS (SELECT 1 FROM lead_work_owner co WHERE co.kind = 'lead_phone' AND co.ref_id = ${alias}.id AND co.user_id = ${userId}))`;
};

/** May this person hear this recording, once it is known to be theirs to see? Their own on a shared lead needs no permission. */
export const mayListen = (user: SessionUser, rec: { user_id: number | null; lead_id: number }) =>
  user.permissions.includes('recording.listen') || (rec.user_id === user.id && isShared(rec.lead_id));

/**
 * Finds the call a phone recording belongs to: the lead this salesperson tapped Call on
 * just before the call started, and if a number is known, it must be that lead's number
 * (its main number or one of its other numbers).
 */
export function matchPhoneCall(userId: number, startedAtIso: string, number?: string | null) {
  const start = new Date(startedAtIso);
  if (Number.isNaN(start.getTime())) throw new HttpError(400, 'The call time is not valid.');
  let phone: string | null = null;
  if (number) {
    try { phone = normalizePhone(number); } catch { phone = null; }
  }
  const from = toStored(new Date(start.getTime() - 10 * 60_000).toISOString());
  const to = toStored(new Date(start.getTime() + 3 * 60_000).toISOString());
  const tapped = all<any>(
    `SELECT c.id, c.lead_id, l.phone FROM calls c JOIN leads l ON l.id = c.lead_id
     WHERE c.user_id = ? AND c.created_at BETWEEN ? AND ? AND l.deleted_at IS NULL ORDER BY c.created_at DESC`,
    userId, from, to,
  ).filter((c) => !phone || c.phone === phone || Boolean(get(`SELECT 1 AS x FROM lead_phones p WHERE p.lead_id = ? AND p.phone = ? AND ${knowsNumberSql('p', userId)}`, c.lead_id, phone)));
  if (tapped.length) return { call_id: tapped[0].id as number, lead_id: tapped[0].lead_id as number };
  return null;
}

/** The call log tells us how long the call really lasted, which replaces the estimate. */
export function applyCallLog(callId: number, durationSeconds: number, answered: boolean) {
  run(
    `UPDATE calls SET duration_seconds = ?, synced_duration = 1, status = CASE WHEN provider_id LIKE 'phone-%' THEN ? ELSE status END WHERE id = ?`,
    durationSeconds, answered ? 'completed' : 'no-answer', callId,
  );
}

// ---------- Retention ----------
const TEST_KEEP_DAYS = 7;

/**
 * Once a day: deletes recordings (on leads and parked) older than the admin's retention setting,
 * and set-up test recordings after a week. Retention 0 keeps real recordings for ever.
 * Returns how many recordings on leads were deleted.
 */
export function purgeOldRecordings() {
  const days = getSetting('recording_retention_days', 0);
  const today = nowIso().slice(0, 10);
  if (getSetting('recording_purge_last', '') === today) return 0;
  const tests = all<{ id: number }>(`SELECT id FROM call_recordings_parked WHERE purpose = 'test' AND created_at < ?`, minutesFromNow(-TEST_KEEP_DAYS * 1440));
  if (!days && !tests.length) return 0;
  setSetting('recording_purge_last', today);
  for (const t of tests) deleteParked(t.id);
  if (!days) return 0;
  const cutoff = minutesFromNow(-days * 1440);
  const old = all<{ id: number }>('SELECT id FROM call_recordings WHERE created_at < ?', cutoff);
  for (const r of old) deleteRecording(r.id);
  const parked = all<{ id: number }>(`SELECT id FROM call_recordings_parked WHERE purpose != 'test' AND created_at < ?`, cutoff);
  for (const p of parked) deleteParked(p.id);
  if (old.length || parked.length) {
    run(`INSERT INTO audit_log(action, entity, detail) VALUES('recording.purge', 'call_recording', ?)`, `${old.length} on leads and ${parked.length} waiting for review, older than ${days} days`);
  }
  return old.length;
}
