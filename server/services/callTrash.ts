// Admin delete for the call system, with a 30-day trash (docs/CALL-DELETE-BRIEF.md).
// A delete only sets deleted_at, so the item vanishes from every list, count, player and AI step while its
// file stays on disk. Restore clears it. The scheduler removes what is older than 30 days, files included.
// Nothing here touches an employee's phone or a lead.
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, renameSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { HttpError } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, setSetting, tx } from '../db.ts';
import { maskPhone } from './core.ts';
import { removeStoredFile } from './recordings.ts';
import { dataDir } from './secrets.ts';
import { aiLineSql, dropAiLine } from './callAi.ts';
import { inCallScope } from './phoneCalls.ts';
import { canSeeWork, personSql, workSql } from './sharedLeads.ts';
import type { SessionUser } from '../auth.ts';

export const TRASH_DAYS = 30;

/** What can sit in the trash. A "recording" is one on a lead, "parked" one still waiting for a lead. */
export type Kind = 'recording' | 'parked' | 'call' | 'phone' | 'ai' | 'app';
export interface ItemRef { kind: Kind; id: number }

const TABLE = { recording: 'call_recordings', parked: 'call_recordings_parked', call: 'phone_calls', phone: 'call_devices', ai: 'call_ai' } as const;
const LETTER = { recording: 'r', parked: 'k', call: 'c', phone: 'd', ai: 'a' } as const;
/** The group name a listed item gives to the things that were hidden along with it. */
const groupOf = (kind: Exclude<Kind, 'app'>, id: number) => `${LETTER[kind]}${id}`;
const deadToken = () => `revoked-${randomBytes(24).toString('hex')}`;

// ---------- Phone app file ----------
const appDir = () => join(dataDir(), 'callsync');
const appPath = () => join(appDir(), 'crm-call-sync.apk');
const appTrashPath = () => join(appDir(), 'trash-crm-call-sync.apk');
interface AppInfo { version_name: string; version_code: number; size: number; sha256: string; uploaded_at: string; uploaded_by: string }
interface AppTrash extends AppInfo { deleted_at: string; deleted_by: number | null }

// ---------- Small helpers ----------
const mb = (bytes: number) => (bytes >= 1024 * 1024 * 1024 ? `${(bytes / 1024 / 1024 / 1024).toFixed(1)} GB` : `${Math.max(0.1, bytes / 1024 / 1024).toFixed(bytes >= 10 * 1024 * 1024 ? 0 : 1)} MB`);
export const sizeText = (bytes: number) => (bytes <= 0 ? '0 MB' : mb(bytes));

/** The timeline line a call put on its lead is hidden while the call is in the trash. */
function setTimeline(c: { lead_id: number | null; started_at: string; user_id: number }, hide: boolean) {
  if (!c.lead_id) return;
  if (hide) {
    run(`UPDATE activities SET hidden_at = ? WHERE lead_id = ? AND type = 'phone_call' AND created_at = ? AND actor_id = ? AND hidden_at IS NULL`, nowIso(), c.lead_id, c.started_at, c.user_id);
  } else {
    run(`UPDATE activities SET hidden_at = NULL WHERE lead_id = ? AND type = 'phone_call' AND created_at = ? AND actor_id = ? AND hidden_at IS NOT NULL`, c.lead_id, c.started_at, c.user_id);
  }
}

/** The "AI call summary" line on a lead's timeline repeats the summary, so it is hidden, brought back or removed together with the AI result. */
function setAiTimeline(a: { lead_id: number | null; summary: string | null; recording_id: number }, mode: 'hide' | 'show' | 'drop') {
  if (!a.lead_id || !a.summary) return;
  const caller = get<{ user_id: number | null }>('SELECT user_id FROM call_recordings WHERE id = ?', a.recording_id)?.user_id ?? null;
  const mine = aiLineSql(a.lead_id, caller);
  if (mode === 'hide') run(`UPDATE activities SET hidden_at = ? WHERE lead_id = ? AND type = 'ai_call' AND body = ? AND hidden_at IS NULL${mine}`, nowIso(), a.lead_id, a.summary);
  else if (mode === 'show') run(`UPDATE activities SET hidden_at = NULL WHERE lead_id = ? AND type = 'ai_call' AND body = ? AND hidden_at IS NOT NULL${mine}`, a.lead_id, a.summary);
  else dropAiLine(a.lead_id, a.summary, caller);
}

/** A call says "uploaded" or "parked" while a recording of it is left, and "deleted" (with who) once none is. */
function refreshStatus(phoneCallId: number | null, by: number | null) {
  if (!phoneCallId) return;
  const filed = get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL', phoneCallId)!.n;
  const parked = get<{ n: number }>('SELECT COUNT(*) n FROM call_recordings_parked WHERE phone_call_id = ? AND deleted_at IS NULL', phoneCallId)!.n;
  if (filed || parked) {
    run(`UPDATE phone_calls SET recording_status = ?, recording_deleted_by = NULL WHERE id = ? AND recording_status IN ('deleted', 'uploaded', 'parked')`, filed ? 'uploaded' : 'parked', phoneCallId);
  } else {
    run(`UPDATE phone_calls SET recording_status = 'deleted', recording_deleted_by = ? WHERE id = ?`, by, phoneCallId);
  }
}

// ---------- Moving things to the trash ----------
/** One recording. With a group, it went along with a call or a phone and is not listed on its own. */
function trashRecordingRow(kind: 'recording' | 'parked', id: number, by: number | null, group = ''): { bytes: number; phone_call_id: number | null } | null {
  const table = TABLE[kind];
  const row = get<any>(`SELECT id, size, phone_call_id, deleted_at FROM ${table} WHERE id = ?`, id);
  if (!row || row.deleted_at) return null;
  run(`UPDATE ${table} SET deleted_at = ?, deleted_by = ?, delete_group = ? WHERE id = ?`, nowIso(), by, group, id);
  if (kind === 'recording') {
    for (const a of all<any>('SELECT lead_id, summary, recording_id FROM call_ai WHERE recording_id = ? AND deleted_at IS NULL', id)) setAiTimeline(a, 'hide');
    run('UPDATE call_ai SET deleted_at = ?, deleted_by = ?, delete_group = ? WHERE recording_id = ? AND deleted_at IS NULL', nowIso(), by, group || groupOf('recording', id), id);
  }
  if (!group) refreshStatus(row.phone_call_id, by);
  return { bytes: row.size, phone_call_id: row.phone_call_id };
}

export const trashRecording = (id: number, by: number | null) => trashRecordingRow('recording', id, by);
export const trashParked = (id: number, by: number | null) => trashRecordingRow('parked', id, by);

/** A call and, with it, its recordings and their AI results. */
export function trashCall(id: number, by: number | null, group = ''): { recordings: number; bytes: number } | null {
  const c = get<any>('SELECT * FROM phone_calls WHERE id = ?', id);
  if (!c || c.deleted_at) return null;
  const g = group || groupOf('call', id);
  let recordings = 0;
  let bytes = 0;
  for (const r of all<{ id: number }>('SELECT id FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL', id)) {
    const out = trashRecordingRow('recording', r.id, by, g);
    if (out) { recordings += 1; bytes += out.bytes; }
  }
  for (const r of all<{ id: number }>('SELECT id FROM call_recordings_parked WHERE phone_call_id = ? AND deleted_at IS NULL', id)) {
    const out = trashRecordingRow('parked', r.id, by, g);
    if (out) { recordings += 1; bytes += out.bytes; }
  }
  setTimeline(c, true);
  run('UPDATE phone_calls SET deleted_at = ?, deleted_by = ?, delete_group = ? WHERE id = ?', nowIso(), by, group, id);
  return { recordings, bytes };
}

/**
 * A phone: signed out for good (its token stops working) and taken off the list. With `withCalls`, the calls
 * and recordings that came from this phone go with it. The phone itself is never touched.
 */
export function trashPhone(id: number, by: number | null, withCalls: boolean): { calls: number; recordings: number; bytes: number } | null {
  const d = get<any>('SELECT * FROM call_devices WHERE id = ?', id);
  if (!d || d.deleted_at) return null;
  // A phone an admin had switched off stays switched off, so deleting and restoring it never lets it back in.
  run(
    `UPDATE call_devices SET deleted_at = ?, deleted_by = ?, delete_group = '', status = CASE WHEN status = 'disabled' THEN 'disabled' ELSE 'deleted' END,
       token_hash = ?, released_at = COALESCE(released_at, ?) WHERE id = ?`,
    nowIso(), by, deadToken(), nowIso(), id,
  );
  const out = { calls: 0, recordings: 0, bytes: 0 };
  if (!withCalls) return out;
  const g = groupOf('phone', id);
  for (const c of all<{ id: number }>('SELECT id FROM phone_calls WHERE device_id = ? AND deleted_at IS NULL', id)) {
    const r = trashCall(c.id, by, g);
    if (r) { out.calls += 1; out.recordings += r.recordings; out.bytes += r.bytes; }
  }
  // Files from this phone that belong to no call (for example a set-up test file).
  for (const kind of ['recording', 'parked'] as const) {
    for (const r of all<{ id: number }>(`SELECT id FROM ${TABLE[kind]} WHERE device_id = ? AND deleted_at IS NULL`, id)) {
      const x = trashRecordingRow(kind, r.id, by, g);
      if (x) { out.recordings += 1; out.bytes += x.bytes; }
    }
  }
  return out;
}

/** Only the AI summary, transcript and pending suggestions. The recording stays. */
export function trashAi(recordingId: number, by: number | null): boolean {
  const a = get<any>('SELECT id, lead_id, summary, recording_id FROM call_ai WHERE recording_id = ? AND deleted_at IS NULL', recordingId);
  if (!a) return false;
  setAiTimeline(a, 'hide');
  run(`UPDATE call_ai SET deleted_at = ?, deleted_by = ?, delete_group = '' WHERE id = ?`, nowIso(), by, a.id);
  return true;
}

/** The uploaded phone app file. The file moves aside, so downloads stop until a new one is uploaded. */
export function trashApp(by: number | null): AppInfo | null {
  const info = getSetting<AppInfo | null>('call_app', null);
  if (!info || !existsSync(appPath())) return null;
  rmSync(appTrashPath(), { force: true });
  renameSync(appPath(), appTrashPath());
  setSetting('call_app_trash', { ...info, deleted_at: nowIso(), deleted_by: by } satisfies AppTrash);
  setSetting('call_app', null);
  return info;
}

// ---------- Restoring ----------
/** Everything that went to the trash along with one listed item. */
function restoreGroup(group: string) {
  const touched = new Set<number>();
  for (const c of all<any>('SELECT * FROM phone_calls WHERE delete_group = ? AND deleted_at IS NOT NULL', group)) {
    setTimeline(c, false);
    run(`UPDATE phone_calls SET deleted_at = NULL, deleted_by = NULL, delete_group = '' WHERE id = ?`, c.id);
    touched.add(c.id);
  }
  for (const table of ['call_recordings', 'call_recordings_parked'] as const) {
    for (const r of all<{ id: number; phone_call_id: number | null }>(`SELECT id, phone_call_id FROM ${table} WHERE delete_group = ? AND deleted_at IS NOT NULL`, group)) {
      run(`UPDATE ${table} SET deleted_at = NULL, deleted_by = NULL, delete_group = '' WHERE id = ?`, r.id);
      if (r.phone_call_id) touched.add(r.phone_call_id);
    }
  }
  for (const a of all<any>('SELECT lead_id, summary, recording_id FROM call_ai WHERE delete_group = ? AND deleted_at IS NOT NULL', group)) setAiTimeline(a, 'show');
  run(`UPDATE call_ai SET deleted_at = NULL, deleted_by = NULL, delete_group = '' WHERE delete_group = ? AND deleted_at IS NOT NULL`, group);
  for (const id of touched) refreshStatus(id, null);
}

/** Brings one listed item, and everything that went with it, back exactly as it was. */
export function restoreItem(ref: ItemRef): boolean {
  if (ref.kind === 'app') {
    const t = getSetting<AppTrash | null>('call_app_trash', null);
    if (!t || !existsSync(appTrashPath())) return false;
    if (getSetting('call_app', null)) throw new HttpError(409, 'A newer phone app file was uploaded since. Delete or keep that one; the older file cannot come back over it.');
    mkdirSync(appDir(), { recursive: true });
    renameSync(appTrashPath(), appPath());
    const { deleted_at: _a, deleted_by: _b, ...info } = t;
    setSetting('call_app', info);
    setSetting('call_app_trash', null);
    return true;
  }
  const table = TABLE[ref.kind];
  const row = get<any>(`SELECT * FROM ${table} WHERE id = ? AND deleted_at IS NOT NULL`, ref.id);
  if (!row) return false;
  if (row.delete_group) return false; // went with something else: restore that instead

  if (ref.kind === 'recording' || ref.kind === 'parked') {
    const call = row.phone_call_id ? get<any>('SELECT deleted_at FROM phone_calls WHERE id = ?', row.phone_call_id) : null;
    if (call?.deleted_at) throw new HttpError(409, 'This recording belongs to a call that is also in the Trash. Restore the call first.');
  }
  if (ref.kind === 'ai') {
    const rec = get<any>('SELECT deleted_at FROM call_recordings WHERE id = ?', row.recording_id);
    if (!rec || rec.deleted_at) throw new HttpError(409, 'The recording of this call is in the Trash. Restore the recording first.');
  }
  if (ref.kind === 'ai') {
    setAiTimeline(row, 'show');
    run('UPDATE call_ai SET deleted_at = NULL, deleted_by = NULL WHERE id = ?', ref.id);
  } else if (ref.kind === 'phone') {
    run(`UPDATE call_devices SET deleted_at = NULL, deleted_by = NULL, status = CASE WHEN status = 'deleted' THEN 'signed_out' ELSE status END WHERE id = ?`, ref.id);
  } else if (ref.kind === 'call') {
    setTimeline(row, false);
    run(`UPDATE phone_calls SET deleted_at = NULL, deleted_by = NULL WHERE id = ?`, ref.id);
  } else {
    run(`UPDATE ${table} SET deleted_at = NULL, deleted_by = NULL WHERE id = ?`, ref.id);
    refreshStatus(row.phone_call_id, null);
  }
  restoreGroup(groupOf(ref.kind, ref.id));
  return true;
}

// ---------- Permanent removal ----------
export interface PurgeResult { recordings: number; calls: number; phones: number; ai: number; app: number; bytes: number }

/** Which trashed rows a purge covers: everything, only what is older than 30 days, or the listed items and what went with them. */
function purgeWhere(mode: { all?: boolean; items?: ItemRef[] }, kind: Exclude<Kind, 'app'>): { sql: string; params: (string | number)[] } {
  if (mode.items) {
    const own = mode.items.filter((i) => i.kind === kind).map((i) => i.id);
    const groups = mode.items.filter((i) => i.kind !== 'app').map((i) => groupOf(i.kind as Exclude<Kind, 'app'>, i.id));
    const parts: string[] = [];
    const params: (string | number)[] = [];
    if (own.length) { parts.push(`(delete_group = '' AND id IN (${own.map(() => '?').join(',')}))`); params.push(...own); }
    if (groups.length) { parts.push(`delete_group IN (${groups.map(() => '?').join(',')})`); params.push(...groups); }
    return parts.length ? { sql: `deleted_at IS NOT NULL AND (${parts.join(' OR ')})`, params } : { sql: '1 = 0', params: [] };
  }
  if (mode.all) return { sql: 'deleted_at IS NOT NULL', params: [] };
  return { sql: 'deleted_at IS NOT NULL AND deleted_at < ?', params: [minutesFromNow(-TRASH_DAYS * 1440)] };
}

/** Removes trashed rows and their files for good. Each row is audited. `by` is null when the scheduler does it. */
export function purge(mode: { all?: boolean; items?: ItemRef[] }, by: number | null, why: string): PurgeResult {
  const out: PurgeResult = { recordings: 0, calls: 0, phones: 0, ai: 0, app: 0, bytes: 0 };
  const log = (entity: string, id: number, detail: string) =>
    run(`INSERT INTO audit_log(actor_id, action, entity, entity_id, detail) VALUES(?, 'calls.purge', ?, ?, ?)`, by, entity, String(id), `${detail}; ${why}`);
  tx(() => {
    // AI results first: they hang off recordings.
    const ai = purgeWhere(mode, 'ai');
    for (const a of all<any>(`SELECT id, recording_id, lead_id, summary FROM call_ai WHERE ${ai.sql}`, ...ai.params)) {
      setAiTimeline(a, 'drop');
      run('DELETE FROM call_ai_suggestions WHERE call_ai_id = ?', a.id);
      run('DELETE FROM call_ai WHERE id = ?', a.id);
      out.ai += 1;
      log('call_ai', a.id, `recording ${a.recording_id}`);
    }
    for (const kind of ['recording', 'parked'] as const) {
      const w = purgeWhere(mode, kind);
      for (const r of all<any>(`SELECT id, storage_name, size, phone_call_id FROM ${TABLE[kind]} WHERE ${w.sql}`, ...w.params)) {
        if (kind === 'recording') {
          for (const a of all<any>('SELECT lead_id, summary, recording_id FROM call_ai WHERE recording_id = ?', r.id)) setAiTimeline(a, 'drop');
          run('DELETE FROM call_ai_suggestions WHERE call_ai_id IN (SELECT id FROM call_ai WHERE recording_id = ?)', r.id);
          run('DELETE FROM call_ai WHERE recording_id = ?', r.id);
        }
        run(`DELETE FROM ${TABLE[kind]} WHERE id = ?`, r.id);
        // Two recordings never share a file, but a file already gone from the disk is not an error.
        removeStoredFile(r.storage_name);
        out.recordings += 1;
        out.bytes += r.size;
        log(kind === 'recording' ? 'call_recording' : 'call_recording_parked', r.id, `${mb(r.size)}`);
      }
    }
    const calls = purgeWhere(mode, 'call');
    for (const c of all<any>(`SELECT * FROM phone_calls WHERE ${calls.sql}`, ...calls.params)) {
      // Anything still pointing at this call lets go of it, so no row is left dangling.
      run('UPDATE call_recordings SET phone_call_id = NULL WHERE phone_call_id = ?', c.id);
      run('UPDATE call_recordings_parked SET phone_call_id = NULL WHERE phone_call_id = ?', c.id);
      run('UPDATE call_ai SET phone_call_id = NULL WHERE phone_call_id = ?', c.id);
      if (c.lead_id) {
        const line = `lead_id = ? AND type = 'phone_call' AND created_at = ? AND actor_id = ? AND hidden_at IS NOT NULL`;
        run(`DELETE FROM lead_work_owner WHERE kind = 'activity' AND ref_id IN (SELECT id FROM activities WHERE ${line})`, c.lead_id, c.started_at, c.user_id);
        run(`DELETE FROM activities WHERE ${line}`, c.lead_id, c.started_at, c.user_id);
      }
      run('DELETE FROM phone_calls WHERE id = ?', c.id);
      out.calls += 1;
      log('phone_call', c.id, `call at ${c.started_at}`);
    }
    const phones = purgeWhere(mode, 'phone');
    for (const d of all<any>(`SELECT id, name, model FROM call_devices WHERE ${phones.sql} AND status != 'purged'`, ...phones.params)) {
      run('DELETE FROM call_device_reports WHERE device_id = ?', d.id);
      try {
        run('DELETE FROM call_devices WHERE id = ?', d.id);
      } catch {
        // Calls kept without this phone still point at it. The row stays as a blank, hidden stub.
        run(`UPDATE call_devices SET status = 'purged', name = '', manufacturer = '', model = '', android_id = '', token_hash = ? WHERE id = ?`, deadToken(), d.id);
      }
      out.phones += 1;
      log('call_device', d.id, `${d.name || d.model || 'phone'}`);
    }
    const t = getSetting<AppTrash | null>('call_app_trash', null);
    const appDue = t && (mode.all || (mode.items?.some((i) => i.kind === 'app') ?? false) || (!mode.items && t.deleted_at < minutesFromNow(-TRASH_DAYS * 1440)));
    if (t && appDue) {
      rmSync(appTrashPath(), { force: true });
      setSetting('call_app_trash', null);
      out.app += 1;
      log('settings', 0, `phone app version ${t.version_name}`);
    }
  });
  return out;
}

/** Scheduler job, at most once an hour: removes what has sat in the trash for 30 days. */
let lastPurge = 0;
export function purgeOldTrash(force = false) {
  if (!force && Date.now() - lastPurge < 3_600_000) return null;
  lastPurge = Date.now();
  const out = purge({}, null, `in the trash for over ${TRASH_DAYS} days`);
  return out.recordings + out.calls + out.phones + out.ai + out.app ? out : null;
}

// ---------- Counting before deleting ----------
export interface Preview { count: number; recordings: number; ai: number; bytes: number; calls: number }

const sizeOf = (kind: 'recording' | 'parked', id: number) =>
  get<{ size: number }>(`SELECT size FROM ${TABLE[kind]} WHERE id = ? AND deleted_at IS NULL`, id)?.size ?? 0;

/** What deleting these recordings would remove. Nothing is changed. */
export function previewRecordings(refs: { kind: 'recording' | 'parked'; id: number }[]): Preview {
  const p: Preview = { count: 0, recordings: 0, ai: 0, bytes: 0, calls: 0 };
  for (const r of refs) {
    const row = get<{ size: number }>(`SELECT size FROM ${TABLE[r.kind]} WHERE id = ? AND deleted_at IS NULL`, r.id);
    if (!row) continue;
    p.count += 1; p.recordings += 1; p.bytes += row.size;
    if (r.kind === 'recording') p.ai += get<{ n: number }>('SELECT COUNT(*) n FROM call_ai WHERE recording_id = ? AND deleted_at IS NULL', r.id)!.n;
  }
  return p;
}

/** What deleting these calls would remove, with their recordings and AI results. Nothing is changed. */
export function previewCalls(ids: number[]): Preview {
  const p: Preview = { count: 0, recordings: 0, ai: 0, bytes: 0, calls: 0 };
  for (const id of ids) {
    if (!get('SELECT 1 AS x FROM phone_calls WHERE id = ? AND deleted_at IS NULL', id)) continue;
    p.count += 1; p.calls += 1;
    for (const r of all<{ id: number }>('SELECT id FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL', id)) {
      p.recordings += 1; p.bytes += sizeOf('recording', r.id);
      p.ai += get<{ n: number }>('SELECT COUNT(*) n FROM call_ai WHERE recording_id = ? AND deleted_at IS NULL', r.id)!.n;
    }
    for (const r of all<{ id: number }>('SELECT id FROM call_recordings_parked WHERE phone_call_id = ? AND deleted_at IS NULL', id)) { p.recordings += 1; p.bytes += sizeOf('parked', r.id); }
  }
  return p;
}

/** What deleting a phone would remove: with `withCalls`, its calls and recordings too. */
export function previewPhone(id: number, withCalls: boolean): Preview {
  const p: Preview = { count: 1, recordings: 0, ai: 0, bytes: 0, calls: 0 };
  if (!withCalls) return p;
  const calls = previewCalls(all<{ id: number }>('SELECT id FROM phone_calls WHERE device_id = ? AND deleted_at IS NULL', id).map((c) => c.id));
  Object.assign(p, { calls: calls.calls, recordings: calls.recordings, ai: calls.ai, bytes: calls.bytes });
  // Files from this phone with no call.
  for (const kind of ['recording', 'parked'] as const) {
    for (const r of all<{ id: number; size: number }>(`SELECT id, size FROM ${TABLE[kind]} WHERE device_id = ? AND deleted_at IS NULL AND (phone_call_id IS NULL OR phone_call_id NOT IN (SELECT id FROM phone_calls WHERE device_id = ?))`, id, id)) {
      p.recordings += 1; p.bytes += r.size;
    }
  }
  return p;
}

/** Deleted recordings still sit on the disk until the Trash is emptied, so the storage view shows them on their own line. */
export function trashStats() {
  const r = get<{ n: number; b: number }>(
    `SELECT (SELECT COUNT(*) FROM call_recordings WHERE deleted_at IS NOT NULL) + (SELECT COUNT(*) FROM call_recordings_parked WHERE deleted_at IS NOT NULL) AS n,
       (SELECT COALESCE(SUM(size), 0) FROM call_recordings WHERE deleted_at IS NOT NULL) + (SELECT COALESCE(SUM(size), 0) FROM call_recordings_parked WHERE deleted_at IS NOT NULL) AS b`,
  )!;
  return { trash: r.n, trash_bytes: r.b };
}

// ---------- The trash list ----------
const daysLeft = (deletedAt: string) => Math.max(0, Math.ceil((Date.parse(`${deletedAt.replace(' ', 'T')}Z`) + TRASH_DAYS * 86_400_000 - Date.now()) / 86_400_000));
const purgeOn = (deletedAt: string) => new Date(Date.parse(`${deletedAt.replace(' ', 'T')}Z`) + TRASH_DAYS * 86_400_000).toISOString().slice(0, 10);

export interface TrashItem {
  kind: Kind; id: number; ref: string; title: string; detail: string; bytes: number; also: string;
  deleted_at: string; deleted_by_name: string; days_left: number; purge_on: string; user_id: number | null;
}

const seconds = (n: number | null) => (n ? `${Math.floor(n / 60)}:${String(n % 60).padStart(2, '0')}` : '');

/** Everything in the trash that this person may see, newest delete first. On a shared lead: only work that is theirs to see. */
export function trashList(user: SessionUser, masked: boolean, only?: 'recordings' | 'calls' | 'phones' | 'ai' | 'app'): { items: TrashItem[]; bytes: number } {
  const num = (n: string) => (n ? (masked ? maskPhone(n) : n) : '');
  const items: TrashItem[] = [];
  const add = (i: Omit<TrashItem, 'ref' | 'days_left' | 'purge_on'>) => items.push({ ...i, ref: `${i.kind}:${i.id}`, days_left: daysLeft(i.deleted_at), purge_on: purgeOn(i.deleted_at) });

  if (!only || only === 'recordings') {
    for (const r of all<any>(
      `SELECT r.id, r.user_id, r.size, r.duration_seconds, r.recorded_at, r.created_at, r.deleted_at, l.name AS lead_name, u.name AS employee_name, ${personSql(user, 'du', 'r.lead_id')} AS by_name, pc.number,
         (SELECT COUNT(*) FROM call_ai a WHERE a.recording_id = r.id AND a.deleted_at IS NOT NULL) AS ai_n
       FROM call_recordings r LEFT JOIN leads l ON l.id = r.lead_id LEFT JOIN users u ON u.id = r.user_id LEFT JOIN users du ON du.id = r.deleted_by LEFT JOIN phone_calls pc ON pc.id = r.phone_call_id
       WHERE r.deleted_at IS NOT NULL AND r.delete_group = '' AND ${workSql(user, 'call_recordings', 'r')}`,
    )) {
      add({
        kind: 'recording', id: r.id, title: `Recording${r.lead_name ? ` of ${r.lead_name}` : ''}`,
        detail: [r.employee_name, (r.recorded_at ?? r.created_at ?? '').slice(0, 16), seconds(r.duration_seconds), num(r.number ?? '')].filter(Boolean).join(' · '),
        bytes: r.size, also: r.ai_n ? 'with its AI results' : '', deleted_at: r.deleted_at, deleted_by_name: r.by_name ?? '', user_id: r.user_id,
      });
    }
    for (const r of all<any>(
      `SELECT k.id, k.user_id, k.size, k.duration_seconds, k.recorded_at, k.created_at, k.deleted_at, u.name AS employee_name, du.name AS by_name, pc.number
       FROM call_recordings_parked k LEFT JOIN users u ON u.id = k.user_id LEFT JOIN users du ON du.id = k.deleted_by LEFT JOIN phone_calls pc ON pc.id = k.phone_call_id
       WHERE k.deleted_at IS NOT NULL AND k.delete_group = '' AND k.purpose = 'review'`,
    )) {
      add({
        kind: 'parked', id: r.id, title: 'Recording waiting for a lead',
        detail: [r.employee_name, (r.recorded_at ?? r.created_at ?? '').slice(0, 16), seconds(r.duration_seconds), num(r.number ?? '')].filter(Boolean).join(' · '),
        bytes: r.size, also: '', deleted_at: r.deleted_at, deleted_by_name: r.by_name ?? '', user_id: r.user_id,
      });
    }
  }
  if (!only || only === 'calls') {
    for (const c of all<any>(
      `SELECT pc.id, pc.user_id, pc.type, pc.number, pc.started_at, pc.duration_seconds, pc.deleted_at, u.name AS employee_name, l.name AS lead_name, ${personSql(user, 'du', 'pc.lead_id')} AS by_name,
         (SELECT COUNT(*) FROM call_recordings r WHERE r.delete_group = 'c' || pc.id) + (SELECT COUNT(*) FROM call_recordings_parked k WHERE k.delete_group = 'c' || pc.id) AS recs,
         (SELECT COALESCE(SUM(size), 0) FROM call_recordings r WHERE r.delete_group = 'c' || pc.id) + (SELECT COALESCE(SUM(size), 0) FROM call_recordings_parked k WHERE k.delete_group = 'c' || pc.id) AS bytes
       FROM phone_calls pc JOIN users u ON u.id = pc.user_id LEFT JOIN leads l ON l.id = pc.lead_id LEFT JOIN users du ON du.id = pc.deleted_by
       WHERE pc.deleted_at IS NOT NULL AND pc.delete_group = '' AND ${workSql(user, 'phone_calls', 'pc')}`,
    )) {
      add({
        kind: 'call', id: c.id, title: `${c.type[0].toUpperCase()}${c.type.slice(1)} call${c.lead_name ? ` with ${c.lead_name}` : c.number ? ` with ${num(c.number)}` : ''}`,
        detail: [c.employee_name, c.started_at.slice(0, 16), seconds(c.duration_seconds)].filter(Boolean).join(' · '),
        bytes: c.bytes, also: c.recs ? `with ${c.recs} ${c.recs === 1 ? 'recording' : 'recordings'}` : '', deleted_at: c.deleted_at, deleted_by_name: c.by_name ?? '', user_id: c.user_id,
      });
    }
  }
  if (!only || only === 'phones') {
    for (const d of all<any>(
      `SELECT d.id, d.user_id, d.name, d.model, d.deleted_at, u.name AS user_name, du.name AS by_name,
         (SELECT COUNT(*) FROM phone_calls c WHERE c.delete_group = 'd' || d.id) AS calls,
         (SELECT COUNT(*) FROM call_recordings r WHERE r.delete_group IN ('d' || d.id) OR r.delete_group IN (SELECT 'c' || c.id FROM phone_calls c WHERE c.delete_group = 'd' || d.id)) AS recs,
         (SELECT COALESCE(SUM(size), 0) FROM call_recordings r WHERE r.delete_group = 'd' || d.id) + (SELECT COALESCE(SUM(size), 0) FROM call_recordings_parked k WHERE k.delete_group = 'd' || d.id) AS bytes
       FROM call_devices d JOIN users u ON u.id = d.user_id LEFT JOIN users du ON du.id = d.deleted_by
       WHERE d.deleted_at IS NOT NULL AND d.status != 'purged'`,
    )) {
      add({
        kind: 'phone', id: d.id, title: `Phone: ${d.name || d.model || 'Company phone'}`, detail: `Held by ${d.user_name}`,
        bytes: d.bytes, also: d.calls ? `with ${d.calls} ${d.calls === 1 ? 'call' : 'calls'} and their recordings` : 'phone only',
        deleted_at: d.deleted_at, deleted_by_name: d.by_name ?? '', user_id: d.user_id,
      });
    }
  }
  if (!only || only === 'ai') {
    for (const a of all<any>(
      `SELECT a.id, a.recording_id, a.deleted_at, l.name AS lead_name, r.user_id, ${personSql(user, 'du', 'a.lead_id')} AS by_name, a.summary
       FROM call_ai a JOIN call_recordings r ON r.id = a.recording_id LEFT JOIN leads l ON l.id = a.lead_id LEFT JOIN users du ON du.id = a.deleted_by
       WHERE a.deleted_at IS NOT NULL AND a.delete_group = '' AND ${workSql(user, 'call_ai', 'a')}`,
    )) {
      add({ kind: 'ai', id: a.id, title: `AI summary and transcript${a.lead_name ? ` of ${a.lead_name}` : ''}`, detail: 'The recording itself was kept', bytes: 0, also: '', deleted_at: a.deleted_at, deleted_by_name: a.by_name ?? '', user_id: a.user_id });
    }
  }
  if (!only || only === 'app') {
    const t = getSetting<AppTrash | null>('call_app_trash', null);
    if (t) {
      add({
        kind: 'app', id: 1, title: `Phone app file, version ${t.version_name}`, detail: 'Downloads stopped until a new file is uploaded', bytes: t.size, also: '',
        deleted_at: t.deleted_at, deleted_by_name: t.deleted_by ? get<{ name: string }>('SELECT name FROM users WHERE id = ?', t.deleted_by)?.name ?? '' : '', user_id: null,
      });
    }
  }
  // Only what this person's team may see. The phone app file belongs to nobody, so only people who see every team get it.
  const visible = items.filter((i) => (i.kind === 'app' ? inCallScope(user, null) : inCallScope(user, i.user_id)));
  visible.sort((a, b) => (a.deleted_at < b.deleted_at ? 1 : a.deleted_at > b.deleted_at ? -1 : 0));
  return { items: visible, bytes: visible.reduce((n, i) => n + i.bytes, 0) };
}

/** The trashed items among these that this person may act on. Others answer like items that do not exist. */
export function ownedItems(user: SessionUser, refs: ItemRef[]): ItemRef[] {
  const owner = (r: ItemRef): number | null | undefined => {
    if (r.kind === 'app') return inCallScope(user, null) ? null : undefined;
    if (r.kind === 'ai') return get<{ user_id: number | null }>('SELECT r.user_id FROM call_ai a JOIN call_recordings r ON r.id = a.recording_id WHERE a.id = ?', r.id)?.user_id;
    return get<{ user_id: number | null }>(`SELECT user_id FROM ${TABLE[r.kind]} WHERE id = ? AND deleted_at IS NOT NULL`, r.id)?.user_id;
  };
  return refs.filter((r) => {
    if ((r.kind === 'recording' || r.kind === 'call' || r.kind === 'ai') && !canSeeWork(user, TABLE[r.kind], r.id)) return false;
    const u = owner(r);
    return u !== undefined && (r.kind === 'app' ? true : inCallScope(user, u));
  });
}
