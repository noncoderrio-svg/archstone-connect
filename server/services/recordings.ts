// Call recordings, kept on the lead that was called. Encrypted on disk, never in a public
// folder, never stored twice, and only played through a signed-in, permission-checked link.
import { createHash, randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { HttpError } from '../auth.ts';
import { config } from '../config.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, setSetting } from '../db.ts';
import { broadcast, normalizePhone } from './core.ts';
import { logActivity } from './leads.ts';
import { dataDir, decrypt, encrypt } from './secrets.ts';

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
}

/** Saves a recording against its lead. A file already saved is never saved again. */
export function saveRecording(r: SaveInput): { id: number; duplicate: boolean } {
  const mime = audioType(r.data);
  if (!mime) throw new HttpError(415, 'This file is not a recognised audio recording.');
  if (r.data.length > MAX_RECORDING_BYTES) throw new HttpError(413, 'This recording is too large.');
  const hash = fingerprint(r.data);
  const seen = get<{ id: number }>('SELECT id FROM call_recordings WHERE file_hash = ?', hash);
  if (seen) return { id: seen.id, duplicate: true };
  if (config.storageLimitMb && usedBytes() + r.data.length > config.storageLimitMb * 1024 * 1024) throw new HttpError(507, 'Storage is full. Ask an admin to free space or shorten how long recordings are kept.');
  const month = nowIso().slice(0, 7);
  const storage = `${month}/${randomBytes(16).toString('hex')}.bin`;
  mkdirSync(join(folder(), month), { recursive: true });
  writeFileSync(join(folder(), storage), encrypt(r.data));
  const { id } = run(
    `INSERT INTO call_recordings(call_id, lead_id, user_id, source, device_id, original_filename, storage_name, mime, size, duration_seconds, file_hash, recorded_at, simulated)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    r.call_id, r.lead_id, r.user_id, r.source, r.device_id ?? null, (r.filename ?? '').slice(0, 200), storage, mime, r.data.length,
    r.duration_seconds ?? null, hash, r.recorded_at ?? null, r.simulated ? 1 : 0,
  );
  // A timeline note, not a "call": the call itself is already counted once.
  logActivity(r.lead_id, 'recording', r.simulated ? 'Call recording saved (simulated)' : 'Call recording saved', 'From the salesperson\'s phone', r.user_id);
  broadcast('leads');
  return { id, duplicate: false };
}

export function readRecording(id: number) {
  const row = get<any>('SELECT * FROM call_recordings WHERE id = ?', id);
  if (!row) throw new HttpError(404, 'Recording not found.');
  let data: Buffer;
  try {
    data = decrypt(readFileSync(join(folder(), row.storage_name)));
  } catch {
    throw new HttpError(410, 'This recording file is missing from the server.');
  }
  return { row, data };
}

export function deleteRecording(id: number) {
  const row = get<any>('SELECT storage_name FROM call_recordings WHERE id = ?', id);
  if (!row) return false;
  rmSync(join(folder(), row.storage_name), { force: true });
  run('DELETE FROM call_recordings WHERE id = ?', id);
  return true;
}

let used: { at: number; bytes: number } | null = null;
function usedBytes() {
  if (!used || used.at < Date.now() - 60_000) used = { at: Date.now(), bytes: get<{ n: number }>('SELECT COALESCE(SUM(size), 0) n FROM call_recordings')!.n };
  return used.bytes;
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
 * Finds the call a phone recording belongs to: the lead this salesperson tapped Call on
 * just before the call started, and if a number is known, it must be that lead's number.
 * Calls that match no lead are personal and are never kept.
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
  ).filter((c) => !phone || c.phone === phone);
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
/** Deletes recordings older than the admin's retention setting, once a day. 0 keeps them for ever. */
export function purgeOldRecordings() {
  const days = getSetting('recording_retention_days', 0);
  const today = nowIso().slice(0, 10);
  if (!days || getSetting('recording_purge_last', '') === today) return 0;
  setSetting('recording_purge_last', today);
  const old = all<{ id: number }>('SELECT id FROM call_recordings WHERE created_at < ?', minutesFromNow(-days * 1440));
  for (const r of old) deleteRecording(r.id);
  if (old.length) run(`INSERT INTO audit_log(action, entity, detail) VALUES('recording.purge', 'call_recording', ?)`, `${old.length} older than ${days} days`);
  return old.length;
}
