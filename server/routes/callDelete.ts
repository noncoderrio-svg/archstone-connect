// Admin delete for the call system: recordings, calls, phones, AI results and the phone app file,
// one at a time, in bulk or by filter, with a count first. Everything goes to a 30-day Trash and can be
// restored. See docs/CALL-DELETE-BRIEF.md. Every route needs the calls.delete permission, the server
// checks that each item exists and belongs to someone the person may manage, and every step is audited.
import { Router, type Request } from 'express';
import { ROLES, ROLE_LABELS, type Action } from '../../shared/domain.ts';
import { z } from 'zod';
import { HttpError, requirePermission } from '../auth.ts';
import { all, get, getSetting, setSetting, tx } from '../db.ts';
import { audit, broadcast, phoneMasked } from '../services/core.ts';
import {
  TRASH_DAYS, trashStats, ownedItems, previewCalls, previewPhone, previewRecordings, purge, restoreItem, sizeText, trashAi, trashApp, trashCall, trashList, trashParked,
  trashPhone, trashRecording, type ItemRef, type Preview,
} from '../services/callTrash.ts';
import { inCallScope } from '../services/phoneCalls.ts';
import { storageStats } from '../services/recordings.ts';
import { canSeeWork, viewLead } from '../services/sharedLeads.ts';
import { callFrom, callWhere, clean, filterQuery, id, rangeOf, recordingFilter, roleSet } from './callMonitor.ts';
import { scopedDevice } from './callSync.ts';

export const callDelete = Router();

/** More than this many items also needs the person to type DELETE. */
export const TYPE_TO_CONFIRM_ABOVE = 20;
const HARD_CAP = 10_000;
const guard = requirePermission('calls.delete');

const confirmField = z.string().max(20).optional();
const needTyping = (count: number, confirm: string | undefined) => {
  if (count > TYPE_TO_CONFIRM_ABOVE && confirm !== 'DELETE') throw new HttpError(400, `Deleting more than ${TYPE_TO_CONFIRM_ABOVE} items needs you to type DELETE to confirm.`);
};
const summary = (p: Preview) => ({
  count: p.count, calls: p.calls, recordings: p.recordings, ai: p.ai, bytes: p.bytes, size_text: sizeText(p.bytes), needs_typing: p.count > TYPE_TO_CONFIRM_ABOVE,
});
const storage = (req: Request) => ({ ...storageStats(req.user), ...trashStats() });
/** A recording on a lead this person may see, and, on a shared lead, one that is theirs to see. */
function onVisibleLead(req: Request, row: { id: number; lead_id: number }) {
  if (!canSeeWork(req.user, 'call_recordings', row.id)) return false;
  if (req.user.role === 'admin') return true;
  try { viewLead(req.user, row.lead_id); return true; } catch { return false; }
}

// ---------- Who may delete (the Access tab) ----------
// Kept apart from the listen, download and manage switches. Admins always have it; other roles get it only when an admin switches it on.
callDelete.get('/call-delete-access', requirePermission('user.manage'), (_req, res) => {
  res.json({ roles: ROLES.map((role) => ({ role, label: ROLE_LABELS[role], delete: roleSet(role).includes('calls.delete'), locked: role === 'admin' })) });
});

callDelete.put('/call-delete-access/role/:role', requirePermission('user.manage'), (req, res) => {
  const role = z.enum(ROLES).parse(req.params.role);
  if (role === 'admin') throw new HttpError(400, 'Admins always keep every permission.');
  if (req.user.role !== 'admin' && req.user.role === role) throw new HttpError(403, 'You cannot change call access for your own role. Ask an admin.');
  const { delete: on } = z.object({ delete: z.boolean() }).parse(req.body);
  const set = new Set<Action>(roleSet(role));
  if (on === set.has('calls.delete')) return res.json({ ok: true });
  if (on) set.add('calls.delete'); else set.delete('calls.delete');
  setSetting('role_permissions', { ...getSetting('role_permissions', {}), [role]: [...set] });
  audit(req, 'permissions.role', 'role', role, `call access: delete ${on ? 'on' : 'off'}`);
  res.json({ ok: true });
});

// ---------- Recordings ----------
const recordingsBody = z.object({
  refs: z.array(z.string().regex(/^[rp]\d{1,12}$/)).max(HARD_CAP).optional(),
  filter: z.record(z.string(), z.unknown()).optional(),
  dry_run: z.boolean().default(false),
  confirm: confirmField,
});

/** The recordings this person may delete from what they sent. Anything they may not touch is simply left out. */
function pickRecordings(req: Request, b: z.infer<typeof recordingsBody>): { kind: 'recording' | 'parked'; id: number }[] {
  const out = new Map<string, { kind: 'recording' | 'parked'; id: number }>();
  if (b.refs?.length) {
    for (const ref of b.refs) {
      const n = Number(ref.slice(1));
      if (ref[0] === 'r') {
        const row = get<any>('SELECT id, user_id, lead_id FROM call_recordings WHERE id = ? AND deleted_at IS NULL', n);
        if (!row || !inCallScope(req.user, row.user_id)) continue;
        if (!onVisibleLead(req, row)) continue;
        out.set(ref, { kind: 'recording', id: n });
      } else {
        const row = get<any>('SELECT id, user_id FROM call_recordings_parked WHERE id = ? AND deleted_at IS NULL', n);
        if (!row || !inCallScope(req.user, row.user_id) || !req.user.permissions.includes('recording.manage')) continue;
        out.set(ref, { kind: 'parked', id: n });
      }
    }
  } else if (b.filter) {
    const q = clean(b.filter as Request['query']);
    if (!Object.keys(q).length) throw new HttpError(400, 'Choose what to delete first.');
    const { from, where, params } = recordingFilter(req.user, { state: 'filed', ...q });
    for (const r of all<{ kind: string; id: number }>(`SELECT rr.kind, rr.id FROM ${from} WHERE ${where} LIMIT ${HARD_CAP}`, ...params)) {
      out.set(`${r.kind}${r.id}`, { kind: r.kind === 'r' ? 'recording' : 'parked', id: r.id });
    }
  } else {
    throw new HttpError(400, 'Choose what to delete first.');
  }
  return [...out.values()];
}

callDelete.post('/call-delete/recordings', guard, (req, res) => {
  const b = recordingsBody.parse(req.body);
  const items = pickRecordings(req, b);
  const preview = previewRecordings(items);
  if (b.dry_run) return res.json({ dry_run: true, ...summary(preview) });
  if (!items.length) throw new HttpError(404, 'Nothing to delete. These recordings were already deleted or are not yours to manage.');
  needTyping(items.length, b.confirm);
  const done: ItemRef[] = [];
  tx(() => {
    for (const i of items) {
      const out = i.kind === 'recording' ? trashRecording(i.id, req.user.id) : trashParked(i.id, req.user.id);
      if (!out) continue;
      done.push(i);
      audit(req, 'recording.delete', i.kind === 'recording' ? 'call_recording' : 'call_recording_parked', i.id, `moved to the Trash${items.length > 1 ? ` (1 of ${items.length})` : ''}; ${sizeText(out.bytes)}`);
    }
  });
  if (items.length > 1) audit(req, 'calls.delete_bulk', 'call_recording', '', `${done.length} recordings, ${sizeText(preview.bytes)}${b.filter ? `; by filter ${JSON.stringify(clean(b.filter as Request['query'])).slice(0, 300)}` : ''}`);
  broadcast('leads');
  res.json({ ok: true, ...summary({ ...preview, count: done.length }), items: done.map((d) => ({ kind: d.kind, id: d.id })), storage: storage(req) });
});

// ---------- Calls ----------
const KINDS = ['unknown', 'partner', 'staff', 'ignored', 'hidden', 'all'] as const;
const callsBody = z.object({
  ids: z.array(z.number().int().positive()).max(HARD_CAP).optional(),
  filter: z.record(z.string(), z.unknown()).optional(),
  /** The Review queue's "delete everything older than 30 days". */
  queue: z.object({ older_than_days: z.number().int().min(30).max(3650).default(30), kind: z.enum(KINDS).default('all') }).optional(),
  dry_run: z.boolean().default(false),
  confirm: confirmField,
});

function pickCalls(req: Request, b: z.infer<typeof callsBody>): number[] {
  if (b.ids?.length) {
    return [...new Set(b.ids)].filter((n) => {
      const row = get<any>('SELECT user_id FROM phone_calls WHERE id = ? AND deleted_at IS NULL', n);
      return Boolean(row) && inCallScope(req.user, row.user_id) && canSeeWork(req.user, 'phone_calls', n);
    });
  }
  if (b.queue) {
    const f = filterQuery.parse(clean((b.filter ?? {}) as Request['query']));
    const w = callWhere(req.user, f, rangeOf(f, false));
    w.sql.push(`pc.match_status IN ('unmatched', 'ambiguous')`, 'pc.dismissed_at IS NULL', 'pc.started_at < ?');
    w.params.push(new Date(Date.now() - b.queue.older_than_days * 86_400_000).toISOString().slice(0, 19).replace('T', ' '));
    if (b.queue.kind !== 'all') { w.sql.push('pc.contact_kind = ?'); w.params.push(b.queue.kind === 'unknown' ? '' : b.queue.kind); }
    return all<{ id: number }>(`SELECT pc.id FROM ${callFrom(req.user)} WHERE ${w.sql.join(' AND ')} LIMIT ${HARD_CAP}`, ...w.params).map((r) => r.id);
  }
  if (b.filter) {
    const q = clean(b.filter as Request['query']);
    if (!Object.keys(q).length) throw new HttpError(400, 'Choose what to delete first.');
    const f = filterQuery.parse(q);
    const w = callWhere(req.user, f, rangeOf(f, true));
    if (q.dismissed !== '1') w.sql.push('pc.dismissed_at IS NULL');
    return all<{ id: number }>(`SELECT pc.id FROM ${callFrom(req.user)} WHERE ${w.sql.join(' AND ')} LIMIT ${HARD_CAP}`, ...w.params).map((r) => r.id);
  }
  throw new HttpError(400, 'Choose what to delete first.');
}

callDelete.post('/call-delete/calls', guard, (req, res) => {
  const b = callsBody.parse(req.body);
  const ids = pickCalls(req, b);
  const preview = previewCalls(ids);
  if (b.dry_run) return res.json({ dry_run: true, ...summary(preview) });
  if (!ids.length) throw new HttpError(404, 'Nothing to delete. These calls were already deleted or are not yours to manage.');
  needTyping(ids.length, b.confirm);
  const done: ItemRef[] = [];
  let bytes = 0;
  tx(() => {
    for (const callId of ids) {
      const out = trashCall(callId, req.user.id);
      if (!out) continue;
      done.push({ kind: 'call', id: callId });
      bytes += out.bytes;
      audit(req, 'call.delete', 'phone_call', callId, `moved to the Trash with ${out.recordings} ${out.recordings === 1 ? 'recording' : 'recordings'}, ${sizeText(out.bytes)}${b.queue ? '; review queue clean-up' : ''}`);
    }
  });
  if (ids.length > 1) audit(req, 'calls.delete_bulk', 'phone_call', '', `${done.length} calls, ${preview.recordings} recordings, ${sizeText(bytes)}${b.queue ? `; review queue older than ${b.queue.older_than_days} days` : ''}`);
  broadcast('leads');
  res.json({ ok: true, ...summary({ ...preview, count: done.length }), items: done, storage: storage(req) });
});

// ---------- A phone ----------
callDelete.post('/call-delete/phones/:id', guard, (req, res) => {
  const b = z.object({ with_calls: z.boolean().default(false), dry_run: z.boolean().default(false), confirm: confirmField }).parse(req.body ?? {});
  const d = scopedDevice(req, id(req.params.id));
  const preview = previewPhone(d.id, b.with_calls);
  const big = b.with_calls && preview.calls + preview.recordings > TYPE_TO_CONFIRM_ABOVE;
  if (b.dry_run) return res.json({ dry_run: true, name: d.name || d.model || 'Phone', user_name: d.user_name, ...summary(preview), needs_typing: big });
  // With the calls, this can be a lot at once, so it needs the same typed confirmation as any large delete.
  if (b.with_calls) needTyping(preview.calls + preview.recordings, b.confirm);
  const out = trashPhone(d.id, req.user.id, b.with_calls);
  if (!out) throw new HttpError(404, 'Phone not found.');
  audit(req, 'callsync.device_deleted', 'call_device', d.id, `${d.user_name}, ${d.name || d.model}; signed out and moved to the Trash${b.with_calls ? ` with ${out.calls} calls and ${out.recordings} recordings, ${sizeText(out.bytes)}` : '; its calls and recordings were kept'}`);
  broadcast('leads');
  res.json({ ok: true, ...summary({ ...preview, count: 1 }), items: [{ kind: 'phone', id: d.id }], storage: storage(req) });
});

// ---------- AI results ----------
callDelete.post('/call-delete/ai/:recordingId', guard, (req, res) => {
  const recordingId = id(req.params.recordingId);
  const row = get<any>('SELECT id, user_id, lead_id FROM call_recordings WHERE id = ? AND deleted_at IS NULL', recordingId);
  let allowed = Boolean(row) && inCallScope(req.user, row.user_id);
  if (allowed) allowed = onVisibleLead(req, row);
  if (!allowed) throw new HttpError(404, 'Recording not found.');
  const job = get<{ id: number }>('SELECT id FROM call_ai WHERE recording_id = ? AND deleted_at IS NULL', recordingId);
  if (!job) throw new HttpError(404, 'This recording has no AI results.');
  trashAi(recordingId, req.user.id);
  audit(req, 'call_ai.delete', 'call_ai', job.id, `recording ${recordingId}; summary, transcript and suggestions moved to the Trash; the recording was kept`);
  broadcast('leads');
  res.json({ ok: true, items: [{ kind: 'ai', id: job.id }] });
});

// ---------- The phone app file ----------
callDelete.post('/call-delete/app', guard, (req, res) => {
  if (!inCallScope(req.user, null)) throw new HttpError(403, 'Only someone who sees every team can remove the phone app file.');
  const info = trashApp(req.user.id);
  if (!info) throw new HttpError(404, 'There is no phone app file to delete.');
  audit(req, 'callsync.app_delete', 'settings', '', `version ${info.version_name} (code ${info.version_code}) moved to the Trash`);
  res.json({ ok: true, items: [{ kind: 'app', id: 1 }] });
});

// ---------- The Trash ----------
callDelete.get('/call-trash', guard, (req, res) => {
  const out = trashList(req.user, phoneMasked(req.user));
  res.json({ items: out.items, total: out.items.length, bytes: out.bytes, size_text: sizeText(out.bytes), keep_days: TRASH_DAYS, storage: storage(req) });
});

const itemsBody = z.object({ items: z.array(z.object({ kind: z.enum(['recording', 'parked', 'call', 'phone', 'ai', 'app']), id: z.number().int().positive() })).min(1).max(HARD_CAP) });
const entityOf: Record<ItemRef['kind'], string> = { recording: 'call_recording', parked: 'call_recording_parked', call: 'phone_call', phone: 'call_device', ai: 'call_ai', app: 'settings' };

callDelete.post('/call-trash/restore', guard, (req, res) => {
  const b = itemsBody.parse(req.body);
  const items = ownedItems(req.user, b.items);
  if (!items.length) throw new HttpError(404, 'Nothing to restore. It may already be back, or removed for good.');
  const done: ItemRef[] = [];
  // All or nothing: one item that cannot come back (for example a recording whose call is still in the Trash) stops the whole restore.
  tx(() => { for (const i of items) if (restoreItem(i)) done.push(i); });
  for (const i of done) audit(req, 'calls.restore', entityOf[i.kind], i.kind === 'app' ? '' : i.id, `${i.kind} restored from the Trash`);
  if (!done.length) throw new HttpError(404, 'Nothing to restore. It may already be back, or removed for good.');
  broadcast('leads');
  res.json({ ok: true, restored: done.length, items: done, storage: storage(req) });
});

/** Empties the Trash for good: all of it, or the items listed. Always needs DELETE typed. */
callDelete.post('/call-trash/purge', guard, (req, res) => {
  const b = z.object({ items: itemsBody.shape.items.optional(), confirm: confirmField }).parse(req.body ?? {});
  if (b.confirm !== 'DELETE') throw new HttpError(400, 'Type DELETE to remove these for good.');
  // Always an explicit list: the person's own view of the Trash, or what they chose from it.
  const mine = trashList(req.user, false).items.map((i) => ({ kind: i.kind, id: i.id }));
  const chosen = b.items ? ownedItems(req.user, b.items) : mine;
  if (!chosen.length) throw new HttpError(404, 'The Trash is empty.');
  const out = purge({ items: chosen }, req.user.id, b.items ? 'removed from the Trash by an admin' : 'Trash emptied by an admin');
  audit(req, 'calls.trash_empty', 'call_trash', '', `${out.recordings} recordings, ${out.calls} calls, ${out.phones} phones, ${out.ai} AI results${out.app ? ', the phone app file' : ''}; ${sizeText(out.bytes)} removed for good`);
  res.json({ ok: true, ...out, size_text: sizeText(out.bytes), storage: storage(req) });
});
