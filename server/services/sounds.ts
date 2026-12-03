// Notification sounds: company settings, each person's choices, and the checks on uploaded sound files.
import { randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { BUILTIN_KEYS, CHOICE_PATTERN, DEFAULT_SOUND_VOLUME, SOUND_TYPES, SOUND_TYPE_KEYS, type SoundType, defaultChoice } from '../../shared/sounds.ts';
import { HttpError } from '../auth.ts';
import { all, get, getSetting, run } from '../db.ts';
import { alertRules } from './alerts.ts';
import { storageFull } from './recordings.ts';
import { dataDir, decrypt, encrypt } from './secrets.ts';

export interface CompanySounds { choices: Partial<Record<SoundType, string>>; volume: number; respect_quiet: boolean; staff_can_change: boolean }
export interface UserSounds { enabled: boolean; volume: number | null; choices: Partial<Record<SoundType, string>> }

export const companySounds = (): CompanySounds => ({ choices: {}, volume: DEFAULT_SOUND_VOLUME, respect_quiet: true, staff_can_change: true, ...getSetting<Partial<CompanySounds>>('notification_sounds', {}) });

export function userSounds(userId: number): UserSounds {
  const raw = get<{ sound_prefs: string }>('SELECT sound_prefs FROM users WHERE id = ?', userId)?.sound_prefs;
  let saved: Partial<UserSounds> = {};
  try { saved = JSON.parse(raw || '{}'); } catch { /* A damaged value means "use the company default". */ }
  return { enabled: saved.enabled !== false, volume: typeof saved.volume === 'number' ? saved.volume : null, choices: saved.choices ?? {} };
}

export const saveUserSounds = (userId: number, s: UserSounds) => run('UPDATE users SET sound_prefs = ? WHERE id = ?', JSON.stringify(s), userId);

export const uploadedSounds = () => all<{ id: number; name: string; size: number; duration_ms: number | null; mime: string }>('SELECT id, name, size, duration_ms, mime FROM notification_sounds ORDER BY id');

/** A choice that still points at something real, otherwise null. */
function valid(choice: string | undefined, uploads: Set<number>) {
  if (!choice || !CHOICE_PATTERN.test(choice)) return null;
  if (choice.startsWith('builtin:')) return BUILTIN_KEYS.includes(choice.slice(8)) ? choice : null;
  if (choice.startsWith('upload:')) return uploads.has(Number(choice.slice(7))) ? choice : null;
  return choice;
}

/** What each alert type plays: the person's choice (when allowed), then the company's, then the built-in default. */
export function soundConfigFor(userId: number) {
  const company = companySounds();
  const mine = userSounds(userId);
  const uploads = uploadedSounds();
  const ids = new Set(uploads.map((u) => u.id));
  const companyChoices = {} as Record<SoundType, string>;
  const effective = {} as Record<SoundType, string>;
  for (const type of SOUND_TYPE_KEYS) {
    companyChoices[type] = valid(company.choices[type], ids) ?? defaultChoice(type);
    effective[type] = (company.staff_can_change ? valid(mine.choices[type], ids) : null) ?? companyChoices[type];
  }
  const rules = alertRules();
  return {
    types: SOUND_TYPES, uploads,
    company: { choices: companyChoices, volume: company.volume, respect_quiet: company.respect_quiet, staff_can_change: company.staff_can_change },
    mine: { enabled: mine.enabled, volume: mine.volume, choices: company.staff_can_change ? mine.choices : {} },
    effective: { enabled: mine.enabled, volume: mine.volume ?? company.volume, choices: effective },
    quiet: { active: company.respect_quiet && rules.quiet_enabled && rules.quiet_start !== rules.quiet_end, start: rules.quiet_start, end: rules.quiet_end },
  };
}

/** Quiet hours may run past midnight, such as 9 pm to 8 am, in India time (the same rule as the browser). */
export function quietNow(q: { active: boolean; start: number; end: number }, now = Date.now()) {
  if (!q.active || q.start === q.end) return false;
  const hour = new Date(now + 5.5 * 3600000).getUTCHours();
  return q.start < q.end ? hour >= q.start && hour < q.end : hour >= q.start || hour < q.end;
}

/**
 * The sound a phone alert should play for this person: their choice for this alert type (or the company's), or none
 * when they switched sounds off or it is quiet hours. The Android app plays it; built-in sounds ship inside the app.
 */
export function phoneSoundFor(userId: number, type: SoundType) {
  const s = soundConfigFor(userId);
  const choice = !s.effective.enabled || quietNow(s.quiet) ? 'none' : s.effective.choices[type] ?? 'none';
  return { sound: choice, volume: Math.max(0, Math.min(100, Math.round(s.effective.volume))) };
}

// ---------- Uploaded files ----------
const folder = () => join(dataDir(), 'sounds');
const text = (d: Buffer, from: number, to: number) => d.subarray(from, to).toString('latin1');

/** The audio type, judged by the first bytes and never by the file name. MP3, WAV, OGG or M4A only. */
export function soundType(d: Buffer) {
  if (d.length < 12) return null;
  if (text(d, 0, 4) === 'RIFF' && text(d, 8, 12) === 'WAVE') return 'audio/wav';
  if (text(d, 0, 4) === 'OggS') return 'audio/ogg';
  if (text(d, 4, 8) === 'ftyp' && ['M4A ', 'M4B ', 'mp42', 'isom', 'iso2'].includes(text(d, 8, 12))) return 'audio/mp4';
  if (text(d, 0, 3) === 'ID3' || (d[0] === 0xff && (d[1] & 0xe0) === 0xe0 && (d[1] & 0x06) !== 0)) return 'audio/mpeg';
  return null;
}

function wavSeconds(d: Buffer) {
  let rate = 0;
  for (let p = 12; p + 8 <= d.length;) {
    const id = text(d, p, p + 4);
    const size = d.readUInt32LE(p + 4);
    if (id === 'fmt ' && p + 20 <= d.length) rate = d.readUInt32LE(p + 16);
    if (id === 'data') return rate ? Math.min(size, d.length - p - 8) / rate : null;
    p += 8 + size + (size % 2);
  }
  return null;
}

function mp4Seconds(d: Buffer) {
  const find = (start: number, end: number, name: string): [number, number] | null => {
    for (let p = start; p + 8 <= end;) {
      let size = d.readUInt32BE(p);
      if (size === 0) size = end - p;
      if (size < 8) return null;
      if (text(d, p + 4, p + 8) === name) return [p + 8, Math.min(p + size, end)];
      p += size;
    }
    return null;
  };
  const moov = find(0, d.length, 'moov');
  const mvhd = moov && find(moov[0], moov[1], 'mvhd');
  if (!mvhd) return null;
  const at = mvhd[0];
  const version = d[at];
  const scale = version === 1 ? d.readUInt32BE(at + 20) : d.readUInt32BE(at + 12);
  const length = version === 1 ? Number(d.readBigUInt64BE(at + 24)) : d.readUInt32BE(at + 16);
  return scale ? length / scale : null;
}

function oggSeconds(d: Buffer) {
  const vorbis = d.indexOf('\u0001vorbis', 0, 'latin1');
  const opus = d.indexOf('OpusHead', 0, 'latin1');
  let rate = 0;
  let skip = 0;
  if (vorbis >= 0 && vorbis < 200) rate = d.readUInt32LE(vorbis + 12);
  else if (opus >= 0 && opus < 200) { rate = 48000; skip = d.readUInt16LE(opus + 10); }
  const last = d.lastIndexOf('OggS', d.length, 'latin1');
  if (!rate || last < 0 || last + 14 > d.length) return null;
  const granule = Number(d.readBigUInt64LE(last + 6));
  return granule > 0 ? (granule - skip) / rate : null;
}

function mp3Seconds(d: Buffer) {
  let p = 0;
  if (text(d, 0, 3) === 'ID3') p = 10 + (((d[6] & 0x7f) << 21) | ((d[7] & 0x7f) << 14) | ((d[8] & 0x7f) << 7) | (d[9] & 0x7f));
  while (p + 4 < d.length && !(d[p] === 0xff && (d[p + 1] & 0xe0) === 0xe0)) p += 1;
  if (p + 4 >= d.length) return null;
  const h = d.readUInt32BE(p);
  const versionBits = (h >> 19) & 3; // 3 = MPEG 1, 2 = MPEG 2, 0 = MPEG 2.5
  const layer = (h >> 17) & 3; // 1 = Layer III
  const bitrateIndex = (h >> 12) & 15;
  const rateIndex = (h >> 10) & 3;
  if (layer !== 1 || versionBits === 1 || bitrateIndex === 0 || bitrateIndex === 15 || rateIndex === 3) return null;
  const mpeg1 = versionBits === 3;
  const kbps = (mpeg1 ? [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320] : [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160])[bitrateIndex];
  const rate = ({ 3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000] } as Record<number, number[]>)[versionBits][rateIndex];
  const mono = ((h >> 6) & 3) === 3;
  const xing = p + 4 + (mpeg1 ? (mono ? 17 : 32) : (mono ? 9 : 17));
  const tag = text(d, xing, xing + 4);
  if ((tag === 'Xing' || tag === 'Info') && xing + 12 <= d.length && (d[xing + 7] & 1)) {
    return (d.readUInt32BE(xing + 8) * (mpeg1 ? 1152 : 576)) / rate;
  }
  return ((d.length - p) * 8) / (kbps * 1000);
}

/** The length in seconds when it can be worked out from the file, otherwise null. */
export function soundSeconds(d: Buffer, mime: string) {
  try {
    const s = mime === 'audio/wav' ? wavSeconds(d) : mime === 'audio/mp4' ? mp4Seconds(d) : mime === 'audio/ogg' ? oggSeconds(d) : mp3Seconds(d);
    return s !== null && Number.isFinite(s) && s >= 0 ? s : null;
  } catch { return null; }
}

export function saveSoundFile(d: Buffer, name: string, userId: number, limits: { bytes: number; seconds: number; uploads: number }) {
  if (!d.length) throw new HttpError(400, 'The file is empty.');
  if (d.length > limits.bytes) throw new HttpError(413, 'That sound is over 1 MB. Use a shorter or smaller file.');
  const mime = soundType(d);
  if (!mime) throw new HttpError(415, 'Use an MP3, WAV, OGG or M4A sound file.');
  const seconds = soundSeconds(d, mime);
  // A little room is allowed, because encoders add a few milliseconds of padding.
  if (seconds !== null && seconds > limits.seconds + 0.25) throw new HttpError(413, `That sound is ${seconds.toFixed(1)} seconds long. Sounds can be at most ${limits.seconds} seconds.`);
  if ((get<{ n: number }>('SELECT COUNT(*) n FROM notification_sounds')?.n ?? 0) >= limits.uploads) throw new HttpError(400, `You can keep up to ${limits.uploads} uploaded sounds. Delete one you no longer use first.`);
  if (storageFull(d.length)) throw new HttpError(507, 'Storage is full. Ask an admin to free space.');
  mkdirSync(folder(), { recursive: true });
  const storage = `${randomBytes(16).toString('hex')}.bin`;
  writeFileSync(join(folder(), storage), encrypt(d));
  const duration = seconds === null ? null : Math.round(seconds * 1000);
  const r = run('INSERT INTO notification_sounds(name, mime, size, duration_ms, storage_name, uploaded_by) VALUES(?, ?, ?, ?, ?, ?)', name, mime, d.length, duration, storage, userId);
  return { id: r.id, mime, duration_ms: duration };
}

export function readSoundFile(id: number) {
  const row = get<{ storage_name: string; mime: string }>('SELECT storage_name, mime FROM notification_sounds WHERE id = ?', id);
  if (!row) throw new HttpError(404, 'Sound not found.');
  const missing = new HttpError(410, 'This sound file is missing from the server.');
  if (!/^[a-f0-9]{32}\.bin$/.test(row.storage_name)) throw missing;
  try { return { mime: row.mime, data: decrypt(readFileSync(join(folder(), row.storage_name))) }; } catch { throw missing; }
}

export function removeSoundFile(id: number) {
  const row = get<{ storage_name: string; name: string }>('SELECT storage_name, name FROM notification_sounds WHERE id = ?', id);
  if (!row) throw new HttpError(404, 'Sound not found.');
  if (/^[a-f0-9]{32}\.bin$/.test(row.storage_name)) rmSync(join(folder(), row.storage_name), { force: true });
  run('DELETE FROM notification_sounds WHERE id = ?', id);
  return row.name;
}
