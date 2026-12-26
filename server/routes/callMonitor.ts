// The Calls dashboard, the review queue, the recordings list, call settings and the lead's own
// call history. Every list is limited to the employees this person may watch (their team) and,
// where a lead is shown, to leads they may see. See docs/CALL-MODULE-PLAN.md section 5.
import { createHash } from 'node:crypto';
import { createWriteStream, existsSync, mkdirSync, renameSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import ExcelJS from 'exceljs';
import { Router, type NextFunction, type Request, type Response } from 'express';
import { z } from 'zod';
import { PERMISSIONS, ROLES, ROLE_LABELS, isViewOnly, type Action, type Role } from '../../shared/domain.ts';
import { HttpError, loadUser, permissionsFor, requirePermission, type SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, setSetting, tx } from '../db.ts';
import { audit, broadcast, maskPhone, phoneMasked } from '../services/core.ts';
import { logActivity } from '../services/leads.ts';
import {
  POLICY_DEFAULTS, addNumber, callScopeSql, dismissCall, inCallScope, istDayStart, linkCall, monitoringNotice, nameFor, normaliseCallNumber, numbersOf, policyVersion,
  rematchNumber, removeNumber, restoreCall, seesLeadSql, storedTime, syncPolicy, unignoreNumber, unlinkCall, type Policy,
} from '../services/phoneCalls.ts';
import { mayListen, storageStats } from '../services/recordings.ts';
import { dataDir } from '../services/secrets.ts';
import { anyShared, canSeeWork, isShared, leadView, listedTaskSql, personSql, seesPerson, sharedSql, viewLead, workLead, workOn, workSql } from '../services/sharedLeads.ts';
import { deviceView, hideDigits, offlineMinutes, scopedDevice } from './callSync.ts';

export const callMonitor = Router();

const MB = 1024 * 1024;
export const id = (v: unknown) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n <= 0) throw new HttpError(400, 'Invalid id.');
  return n;
};
const has = (user: SessionUser, action: Action) => user.permissions.includes(action);
const anyOf = (...actions: Action[]) => (req: Request, _res: Response, next: NextFunction) => {
  if (!actions.some((a) => has(req.user, a))) throw new HttpError(403, 'You do not have permission to do that.');
  next();
};
const parseJson = <T>(text: string | null | undefined, fallback: T): T => {
  try { return text ? (JSON.parse(text) as T) : fallback; } catch { return fallback; }
};
/** Pages send empty boxes as empty text. Those mean "no filter". */
export const clean = (q: Request['query']) => Object.fromEntries(Object.entries(q).filter(([, v]) => typeof v === 'string' && v.trim() !== ''));
const likeText = (s: string) => `%${s.replace(/[\\%_]/g, (c) => `\\${c}`)}%`;

// ---------- Filters shared by the monitor screens ----------
export const filterQuery = z.object({
  from: z.string().max(40).optional(),
  to: z.string().max(40).optional(),
  employee: z.coerce.number().int().positive().optional(),
  team: z.string().trim().max(80).optional(),
  project: z.coerce.number().int().positive().optional(),
  source: z.string().trim().max(60).optional(),
  type: z.enum(['incoming', 'outgoing', 'missed', 'rejected']).optional(),
  status: z.enum(['answered', 'not_answered']).optional(),
  // 'captured' also counts recordings still waiting on the phone, as the Overview's "Recordings captured" tile does.
  recording: z.enum(['with', 'captured', 'without', 'parked', 'flagged']).optional(),
  match: z.enum(['matched', 'ambiguous', 'unmatched']).optional(),
  device: z.coerce.number().int().positive().optional(),
  to_call_back: z.literal('1').optional(),
  min_duration: z.coerce.number().int().min(0).max(36000).optional(),
  q: z.string().trim().max(80).optional(),
  page: z.coerce.number().int().min(1).max(100000).default(1),
  page_size: z.coerce.number().int().min(1).max(200).default(50),
});
export type Filters = z.infer<typeof filterQuery>;

/** Is there a shared lead whose colleagues this person must not notice? While there is none, every query stays as it was. */
const hides = (user: SessionUser) => user.role !== 'admin' && anyShared();

/**
 * A missed call (`pc`) nobody has returned. On a shared lead a colleague's later call would switch the reminder off and give them
 * away, so for everyone but an admin only a later call by the same employee counts there.
 */
export const unreturnedSql = (user: SessionUser) => `pc.type IN ('missed', 'rejected') AND pc.dismissed_at IS NULL AND NOT EXISTS (
  SELECT 1 FROM phone_calls pc2
  WHERE pc2.deleted_at IS NULL AND pc2.answered = 1 AND pc2.started_s > pc.started_s
    AND ((pc.number != '' AND pc2.number = pc.number) OR (pc.lead_id IS NOT NULL AND pc2.lead_id = pc.lead_id))
    ${hides(user) ? `AND (pc2.user_id = pc.user_id OR NOT (${sharedSql('pc.lead_id')} OR ${sharedSql('pc2.lead_id')}))` : ''}
)`;

/**
 * Calls (`pc`) with their employee (`u`) and lead (`l`). On a shared lead the part of the employee who made the call comes along
 * (`cp`), because the lead row there sums up everyone's work. Use callField for the stage and the project.
 */
export const callFrom = (user: SessionUser) => `phone_calls pc JOIN users u ON u.id = pc.user_id LEFT JOIN leads l ON l.id = pc.lead_id${
  hides(user) ? ' LEFT JOIN lead_members cp ON cp.lead_id = pc.lead_id AND cp.user_id = pc.user_id' : ''}`;
/** The lead's stage or project as the person looking may know it. Needs callFrom, or `l` and `cp` joined the same way. */
const callField = (user: SessionUser, column: 'stage' | 'project_id') =>
  (hides(user) ? `CASE WHEN ${sharedSql('l.id')} THEN cp.${column} ELSE l.${column} END` : `l.${column}`);

/** A day on its own means that day in India. Anything else is read as an exact time. */
function parseTime(text: string, endOfDay: boolean) {
  const day = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text.trim());
  if (day) return storedTime(Date.UTC(Number(day[1]), Number(day[2]) - 1, Number(day[3]) + (endOfDay ? 1 : 0)) - 330 * 60_000);
  const ms = Date.parse(/[zZ]|[+-]\d{2}:?\d{2}$/.test(text.trim()) ? text.trim() : `${text.trim().replace(' ', 'T')}Z`);
  if (Number.isNaN(ms)) throw new HttpError(400, 'That date is not valid.');
  return storedTime(ms);
}

/** The time range asked for. With `todayByDefault`, no dates means today in India. */
export function rangeOf(f: Filters, todayByDefault: boolean) {
  const from = f.from ? parseTime(f.from, false) : todayByDefault ? istDayStart() : null;
  const to = f.to ? parseTime(f.to, true) : todayByDefault ? istDayStart(1) : null;
  return { from, to };
}

interface Where { sql: string[]; params: (string | number)[] }

/**
 * Conditions on phone calls (`pc`), their employee (`u`) and their lead (`l`).
 * Always starts with the team limit, so no screen can show another team's calls, and leaves out a colleague's calls on a shared lead.
 */
export function callWhere(user: SessionUser, f: Filters, range: { from: string | null; to: string | null }): Where {
  const scope = callScopeSql(user, 'pc.user_id');
  const w: Where = { sql: [scope.sql, 'pc.deleted_at IS NULL', ...(hides(user) ? [workSql(user, 'phone_calls', 'pc')] : [])], params: [...scope.params] };
  const add = (sql: string, ...params: (string | number)[]) => { w.sql.push(sql); w.params.push(...params); };
  if (range.from) add('pc.started_at >= ?', range.from);
  if (range.to) add('pc.started_at < ?', range.to);
  if (f.employee) add('pc.user_id = ?', f.employee);
  if (f.team) add('u.team = ?', f.team);
  if (f.project) add(`pc.lead_id IS NOT NULL AND ${callField(user, 'project_id')} = ?`, f.project);
  if (f.source) add('pc.lead_id IS NOT NULL AND l.source = ?', f.source);
  if (f.type) add('pc.type = ?', f.type);
  if (f.status) add(`pc.answered = ?`, f.status === 'answered' ? 1 : 0);
  if (f.recording === 'with') add(`pc.recording_status IN ('uploaded', 'parked')`);
  if (f.recording === 'captured') add(`pc.recording_status IN ('pending', 'uploaded', 'parked')`);
  if (f.recording === 'without') add(`pc.recording_status NOT IN ('uploaded', 'parked')`);
  if (f.recording === 'parked') add(`pc.recording_status = 'parked'`);
  if (f.recording === 'flagged') add('EXISTS (SELECT 1 FROM call_recordings fr WHERE fr.phone_call_id = pc.id AND fr.flagged_at IS NOT NULL AND fr.deleted_at IS NULL)');
  if (f.match) add('pc.match_status = ?', f.match);
  if (f.device) add('pc.device_id = ?', f.device);
  if (f.to_call_back === '1') add(unreturnedSql(user));
  if (f.min_duration !== undefined && f.min_duration > 0) add('pc.duration_seconds >= ?', f.min_duration);
  if (f.q) {
    const digits = f.q.replace(/\D/g, '');
    // Someone whose role hides phone numbers cannot search by number either.
    const byNumber = digits.length >= 3 && !phoneMasked(user);
    add(
      `(u.name LIKE ? ESCAPE '\\' OR (pc.lead_id IS NOT NULL AND l.name LIKE ? ESCAPE '\\' AND ${seesLeadSql(user, 'l.id')})${byNumber ? ` OR pc.number LIKE ? ESCAPE '\\'` : ''})`,
      likeText(f.q), likeText(f.q), ...(byNumber ? [likeText(digits)] : []),
    );
  }
  return w;
}

// ---------- Presenting one call ----------
const direction = (c: { type: string; match_method?: string }) =>
  (c.type === 'outgoing' || c.match_method === 'crm_call' ? 'outgoing' : c.type === 'unknown' ? 'unknown' : 'incoming');
const callStatus = (c: { type: string; answered: number }) =>
  (c.answered ? 'answered' : c.type === 'missed' ? 'missed' : c.type === 'rejected' ? 'rejected' : c.type === 'unknown' ? 'unknown' : 'not_answered');

/** Which of these leads this person may see. */
function visibleLeadIds(user: SessionUser, ids: (number | null)[]) {
  const wanted = [...new Set(ids.filter((i): i is number => Boolean(i)))];
  if (!wanted.length) return new Set<number>();
  const v = leadView(user);
  return new Set(all<{ id: number }>(`SELECT l.id FROM ${v.from} l WHERE l.id IN (${wanted.map(() => '?').join(',')}) AND ${v.sql}`, ...wanted).map((r) => r.id));
}

const aiFor = (recordingId: number) =>
  get<any>('SELECT id, status, summary, qualification, interest_level, objections, transcript, simulated, error FROM call_ai WHERE recording_id = ? AND deleted_at IS NULL', recordingId);

const callSelect = (user: SessionUser) => `SELECT pc.*, u.name AS employee_name, d.name AS device_name, d.model AS device_model, l.name AS lead_name, l.source AS lead_source, p.name AS project_name
  FROM ${callFrom(user)} LEFT JOIN call_devices d ON d.id = pc.device_id LEFT JOIN projects p ON p.id = ${callField(user, 'project_id')}`;

/** A call as the monitor screens show it. Lead details and AI appear only when this person may see the lead. */
function callRows(user: SessionUser, rows: any[]) {
  const visible = visibleLeadIds(user, rows.map((r) => r.lead_id));
  const masked = phoneMasked(user);
  const manage = has(user, 'recording.manage');
  const own = hides(user);
  return rows.map((c) => {
    const leadShown = Boolean(c.lead_id) && visible.has(c.lead_id);
    const leadHidden = Boolean(c.lead_id) && !leadShown;
    const filed = leadShown ? get<any>('SELECT id, flagged_at FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL ORDER BY id LIMIT 1', c.id) : undefined;
    const parked = !filed && manage ? get<any>(`SELECT id FROM call_recordings_parked WHERE phone_call_id = ? AND purpose = 'review' AND deleted_at IS NULL ORDER BY id LIMIT 1`, c.id) : undefined;
    const ai = filed ? aiFor(filed.id) : undefined;
    // The number of a lead this person cannot see stays hidden, exactly like the lead itself.
    const hideNumber = masked || leadHidden;
    return {
      key: `p${c.id}`, phone_call_id: c.id, call_id: c.call_id, type: c.type, direction: direction(c), status: callStatus(c),
      started_at: c.started_at, duration_seconds: c.duration_seconds,
      employee: { id: c.user_id, name: c.employee_name },
      device: c.device_id ? { id: c.device_id, name: c.device_name || c.device_model || 'Phone' } : null,
      number: c.number ? (hideNumber ? maskPhone(c.number) : c.number) : '', number_masked: Boolean(c.number) && hideNumber,
      sim_id: c.sim_id, match_method: c.match_method, recording_status: c.recording_status,
      note: leadHidden ? '' : c.note, tags: leadHidden ? [] : parseJson<string[]>(c.tags, []),
      match_status: c.match_status, contact_kind: c.contact_kind, contact_label: c.contact_label,
      lead: leadShown ? { id: c.lead_id, name: c.lead_name, project_name: c.project_name ?? '', source: c.lead_source ?? '' } : null,
      ...(leadHidden ? { lead_hidden: true } : {}),
      recording: filed
        ? { ref: `r${filed.id}`, id: filed.id, parked: false, play_url: `/api/call-recordings/${filed.id}/play`, flagged: Boolean(filed.flagged_at) }
        : parked ? { ref: `p${parked.id}`, id: parked.id, parked: true, play_url: `/api/call-recordings/parked/${parked.id}/play`, flagged: false } : null,
      ai: ai ? { status: ai.status, summary: ai.summary, qualification: ai.qualification } : null,
      recording_deleted_by: c.recording_status === 'deleted' && c.recording_deleted_by ? nameFor(user, c.lead_id, c.recording_deleted_by) : '',
      dismissed: Boolean(c.dismissed_at), dismiss_reason: c.dismiss_reason,
      needs_callback: !c.dismissed_at && (c.type === 'missed' || c.type === 'rejected') && !Boolean(get(
        `SELECT 1 AS x FROM phone_calls pc2 WHERE pc2.deleted_at IS NULL AND pc2.answered = 1 AND pc2.started_s > ?
         AND ((? != '' AND pc2.number = ?) OR (? IS NOT NULL AND pc2.lead_id = ?))
         ${own ? `AND (pc2.user_id = ? OR NOT (${c.lead_id && isShared(c.lead_id) ? '1 = 1' : sharedSql('pc2.lead_id')}))` : ''} LIMIT 1`,
        c.started_s, c.number ?? '', c.number ?? '', c.lead_id ?? null, c.lead_id ?? null, ...(own ? [c.user_id] : []),
      )),
      callback_task_id: c.callback_task_id ?? null,
    };
  });
}

// ---------- Overview ----------
callMonitor.get('/call-monitor/overview', requirePermission('calls.monitor'), (req, res) => {
  const f = filterQuery.parse(clean(req.query));
  const range = rangeOf(f, true);
  const w = callWhere(req.user, f, range);
  const where = `${w.sql.join(' AND ')} AND pc.dismissed_at IS NULL`;
  const c = get<any>(
    `SELECT COUNT(*) AS total,
       COALESCE(SUM(pc.type = 'incoming'), 0) AS incoming, COALESCE(SUM(pc.type = 'outgoing'), 0) AS outgoing,
       COALESCE(SUM(pc.type = 'missed'), 0) AS missed, COALESCE(SUM(pc.type = 'rejected'), 0) AS rejected,
       COALESCE(SUM(pc.answered), 0) AS answered, COALESCE(SUM(pc.type = 'outgoing' AND pc.answered = 0), 0) AS not_answered,
       COALESCE(SUM(CASE WHEN pc.answered = 1 THEN pc.duration_seconds ELSE 0 END), 0) AS talk_seconds,
       COALESCE(SUM(pc.recording_status IN ('pending', 'uploaded', 'parked')), 0) AS recordings_captured,
       COALESCE(SUM(pc.recording_status IN ('uploaded', 'parked')), 0) AS recordings_uploaded,
       COALESCE(SUM(pc.match_status = 'unmatched' AND pc.contact_kind = ''), 0) AS unmatched,
       COALESCE(SUM(pc.match_status = 'ambiguous' AND pc.contact_kind = ''), 0) AS ambiguous,
       COALESCE(SUM(pc.match_status = 'unmatched'), 0) AS unmatched_listed
     FROM ${callFrom(req.user)} WHERE ${where}`,
    ...w.params,
  )!;

  // Phones are not date-filtered: they show how things stand right now.
  const dScope = callScopeSql(req.user, 'd.user_id');
  const dWhere = [`d.status = 'active'`, `u.status = 'active'`, dScope.sql];
  const dParams: (string | number)[] = [...dScope.params];
  if (f.employee) { dWhere.push('d.user_id = ?'); dParams.push(f.employee); }
  if (f.team) { dWhere.push('u.team = ?'); dParams.push(f.team); }
  if (f.device) { dWhere.push('d.id = ?'); dParams.push(f.device); }
  const devices = all<any>(`SELECT d.id, d.name, d.model, d.user_id, d.last_seen_at, d.queue_pending, d.queue_failed, u.name AS user_name FROM call_devices d JOIN users u ON u.id = d.user_id WHERE d.deleted_at IS NULL AND ${dWhere.join(' AND ')}`, ...dParams);
  const cutoff = minutesFromNow(-offlineMinutes());
  const offline = devices.filter((d) => !d.last_seen_at || d.last_seen_at < cutoff);
  const holders = [...new Map(devices.map((d) => [d.user_id, d.user_name])).entries()];
  const active = new Set(all<{ user_id: number }>(`SELECT DISTINCT pc.user_id FROM ${callFrom(req.user)} WHERE ${w.sql.join(' AND ')}`, ...w.params).map((r) => r.user_id));
  const noCalls = holders.filter(([userId]) => !active.has(userId)).map(([userId, name]) => ({ id: userId, name }));

  const rScope = callScopeSql(req.user, 'r.user_id');
  // The Review link opens Recordings with the employee, team, project and source kept, so the count uses them too.
  const fWhere: string[] = [];
  const fParams: (string | number)[] = [];
  if (f.employee) { fWhere.push('r.user_id = ?'); fParams.push(f.employee); }
  if (f.team) { fWhere.push('u.team = ?'); fParams.push(f.team); }
  if (f.project) { fWhere.push(`${callField(req.user, 'project_id')} = ?`); fParams.push(f.project); }
  if (f.source) { fWhere.push('l.source = ?'); fParams.push(f.source); }
  const flagged = get<{ n: number }>(
    `SELECT COUNT(*) n FROM call_recordings r JOIN leads l ON l.id = r.lead_id LEFT JOIN users u ON u.id = r.user_id
     LEFT JOIN phone_calls pc ON pc.id = r.phone_call_id${hides(req.user) ? ' LEFT JOIN lead_members cp ON cp.lead_id = r.lead_id AND cp.user_id = r.user_id' : ''}
     WHERE r.flagged_at IS NOT NULL AND r.deleted_at IS NULL AND pc.deleted_at IS NULL AND ${seesLeadSql(req.user, 'l.id')} AND ${workSql(req.user, 'call_recordings', 'r')} AND ${rScope.sql}${fWhere.map((x) => ` AND ${x}`).join('')}`,
    ...rScope.params, ...fParams,
  )!.n;

  const hours = new Map(all<any>(
    `SELECT CAST(strftime('%H', pc.started_at, '+330 minutes') AS INTEGER) AS hour,
       COALESCE(SUM(pc.type = 'incoming'), 0) AS incoming, COALESCE(SUM(pc.type = 'outgoing'), 0) AS outgoing, COALESCE(SUM(pc.type IN ('missed', 'rejected')), 0) AS missed
     FROM ${callFrom(req.user)} WHERE ${where} GROUP BY hour`,
    ...w.params,
  ).map((h) => [h.hour, h]));

  const toCallBack = get<{ n: number }>(
    `SELECT COUNT(*) n FROM ${callFrom(req.user)} WHERE ${where} AND ${unreturnedSql(req.user)}`,
    ...w.params,
  )!.n;

  const aiRows = all<{ qualification: string; n: number }>(
    `SELECT ai.qualification, COUNT(*) n FROM ${callFrom(req.user)}
     JOIN call_recordings r ON r.phone_call_id = pc.id AND r.deleted_at IS NULL
     JOIN call_ai ai ON ai.recording_id = r.id AND ai.deleted_at IS NULL AND ai.status = 'done'
     WHERE ${where} GROUP BY ai.qualification`,
    ...w.params,
  );
  const aiTemperatures: Record<string, number> = { hot: 0, warm: 0, cold: 0, follow_up_required: 0, not_interested: 0 };
  for (const row of aiRows) if (row.qualification) aiTemperatures[row.qualification] = (aiTemperatures[row.qualification] ?? 0) + row.n;

  const conv = get<any>(
    `SELECT COUNT(DISTINCT pc.lead_id) AS leads_called,
       COUNT(DISTINCT CASE WHEN ${callField(req.user, 'stage')} = 'Booked' THEN pc.lead_id END) AS leads_booked,
       COUNT(DISTINCT CASE WHEN ${callField(req.user, 'stage')} IN ('Site Visit Scheduled', 'Site Visit Done', 'Booked') THEN pc.lead_id END) AS leads_visited
     FROM ${callFrom(req.user)} WHERE ${where} AND pc.lead_id IS NOT NULL`,
    ...w.params,
  )!;
  const policy = syncPolicy();

  res.json({
    range, scope: policy.scope,
    cards: {
      total: c.total, incoming: c.incoming, outgoing: c.outgoing, missed: c.missed, rejected: c.rejected, answered: c.answered, not_answered: c.not_answered,
      talk_seconds: c.talk_seconds, recordings_captured: c.recordings_captured, recordings_uploaded: c.recordings_uploaded,
      uploads_pending: devices.reduce((n, d) => n + d.queue_pending, 0), uploads_failed: devices.reduce((n, d) => n + d.queue_failed, 0),
      unmatched: c.unmatched, ambiguous: c.ambiguous, employees_no_calls: noCalls.length, devices_offline: offline.length, devices_total: devices.length, flagged,
    },
    to_call_back: toCallBack,
    // What the call list shows for "No lead found" (any contact kind), for people who open that list instead of the queue.
    unmatched_listed: c.unmatched_listed,
    ai_temperatures: aiTemperatures,
    conversions: {
      leads_called: conv.leads_called ?? 0,
      leads_visited: conv.leads_visited ?? 0,
      leads_booked: conv.leads_booked ?? 0,
    },
    daily_targets: {
      calls: policy.daily_call_target,
      talk_minutes: policy.daily_talk_minutes_target,
    },
    employees_no_calls: noCalls,
    devices_offline: offline.map((d) => ({ id: d.id, name: d.name || d.model || 'Phone', user_name: d.user_name, last_seen_at: d.last_seen_at })),
    by_hour: Array.from({ length: 24 }, (_, hour) => ({ hour, incoming: hours.get(hour)?.incoming ?? 0, outgoing: hours.get(hour)?.outgoing ?? 0, missed: hours.get(hour)?.missed ?? 0 })),
    storage: { ...storageStats(req.user), retention_days: getSetting('recording_retention_days', 0) },
  });
});

// ---------- Employee performance ----------
callMonitor.get('/call-monitor/employees', requirePermission('calls.monitor'), (req, res) => {
  const f = filterQuery.parse(clean(req.query));
  const range = rangeOf(f, true);
  const w = callWhere(req.user, f, range);
  const stats = new Map(all<any>(
    `SELECT pc.user_id, COUNT(*) AS total,
       COALESCE(SUM(pc.type = 'incoming'), 0) AS incoming, COALESCE(SUM(pc.type = 'outgoing'), 0) AS outgoing,
       COALESCE(SUM(pc.type = 'missed'), 0) AS missed, COALESCE(SUM(pc.type = 'rejected'), 0) AS rejected, COALESCE(SUM(pc.answered), 0) AS connected,
       COALESCE(SUM(CASE WHEN pc.answered = 1 THEN pc.duration_seconds ELSE 0 END), 0) AS talk_seconds,
       COALESCE(SUM(pc.recording_status IN ('uploaded', 'parked')), 0) AS recordings,
       COALESCE(SUM(pc.answered = 1 AND pc.recording_status IN ('uploaded', 'parked')), 0) AS recorded_answered,
       COALESCE(SUM(pc.match_status = 'unmatched' AND pc.contact_kind = ''), 0) AS unmatched,
       COALESCE(SUM(${unreturnedSql(req.user)}), 0) AS to_call_back,
       MAX(pc.started_at) AS last_call_at
     FROM ${callFrom(req.user)} WHERE ${w.sql.join(' AND ')} AND pc.dismissed_at IS NULL GROUP BY pc.user_id`,
    ...w.params,
  ).map((s) => [s.user_id, s]));

  const scope = callScopeSql(req.user, 'u.id');
  const uWhere = [scope.sql];
  const uParams: (string | number)[] = [...scope.params];
  if (f.employee) { uWhere.push('u.id = ?'); uParams.push(f.employee); }
  if (f.team) { uWhere.push('u.team = ?'); uParams.push(f.team); }
  const people = all<any>(`SELECT u.id, u.name, u.role, u.team, u.status FROM users u WHERE ${uWhere.join(' AND ')} ORDER BY u.name`, ...uParams);
  const cutoff = minutesFromNow(-offlineMinutes());
  const dialCutoff = minutesFromNow(-15);
  const policy = syncPolicy();
  const rows = people.map((p) => {
    const s = stats.get(p.id);
    const d = get<any>(`SELECT id, name, model, last_seen_at, battery_percent, compat_status, call_state, call_state_at FROM call_devices WHERE user_id = ? AND status = 'active' ORDER BY last_seen_at DESC LIMIT 1`, p.id);
    // Only people who hold a company phone, or who made calls in this period, belong in the table.
    if (!s && (!d || p.status !== 'active')) return null;
    const connected = s?.connected ?? 0;
    const done = get<{ n: number }>(
      `SELECT COUNT(*) n FROM tasks WHERE owner_id = ? AND completed_at IS NOT NULL ${range.from ? 'AND completed_at >= ?' : ''} ${range.to ? 'AND completed_at < ?' : ''}`,
      ...[p.id, ...(range.from ? [range.from] : []), ...(range.to ? [range.to] : [])],
    )!.n;
    const dialling = Boolean(get(`SELECT 1 AS x FROM calls WHERE user_id = ? AND status = 'dialling' AND created_at >= ? LIMIT 1`, p.id, dialCutoff));
    const liveCallState = d?.call_state && d.call_state !== 'idle' && d.call_state_at && d.call_state_at >= dialCutoff
      ? d.call_state
      : dialling ? 'ringing' : 'idle';
    return {
      user_id: p.id, name: p.name, role: p.role, team: p.team,
      device: d ? { id: d.id, name: d.name || d.model || 'Phone', model: d.model, online: Boolean(d.last_seen_at) && d.last_seen_at >= cutoff, last_seen_at: d.last_seen_at, battery_percent: d.battery_percent, compat_status: d.compat_status, call_state: liveCallState } : null,
      total: s?.total ?? 0, incoming: s?.incoming ?? 0, outgoing: s?.outgoing ?? 0, missed: s?.missed ?? 0, rejected: s?.rejected ?? 0, connected,
      to_call_back: s?.to_call_back ?? 0,
      talk_seconds: s?.talk_seconds ?? 0, avg_seconds: connected ? Math.round((s?.talk_seconds ?? 0) / connected) : 0,
      recordings: s?.recordings ?? 0, recording_upload_rate: connected ? Math.round(((s?.recorded_answered ?? 0) / connected) * 100) : null,
      unmatched: s?.unmatched ?? 0, follow_ups_done: done, last_call_at: s?.last_call_at ?? null,
      last_activity_at: get<{ t: string | null }>('SELECT MAX(created_at) t FROM activities WHERE actor_id = ? AND hidden_at IS NULL', p.id)?.t ?? null,
      daily_call_target: policy.daily_call_target,
      daily_talk_minutes_target: policy.daily_talk_minutes_target,
      call_state: liveCallState,
    };
  }).filter((r) => r !== null);
  const teamScope = callScopeSql(req.user, 'u.id');
  res.json({
    rows,
    teams: all<{ team: string }>(`SELECT DISTINCT u.team FROM users u WHERE u.team != '' AND u.status = 'active' AND ${teamScope.sql} ORDER BY u.team`, ...teamScope.params).map((t) => t.team),
    range,
    daily_targets: {
      calls: policy.daily_call_target,
      talk_minutes: policy.daily_talk_minutes_target,
    },
  });
});

// ---------- Excel Export for Call Analytics & Reports ----------
callMonitor.get('/call-monitor/export.xlsx', requirePermission('calls.monitor'), async (req, res) => {
  const f = filterQuery.parse(clean(req.query));
  const range = rangeOf(f, true);
  const w = callWhere(req.user, f, range);
  const where = `${w.sql.join(' AND ')} AND pc.dismissed_at IS NULL`;
  const policy = syncPolicy();

  const summary = get<any>(
    `SELECT COUNT(*) AS total,
       COALESCE(SUM(pc.type = 'incoming'), 0) AS incoming, COALESCE(SUM(pc.type = 'outgoing'), 0) AS outgoing,
       COALESCE(SUM(pc.type = 'missed'), 0) AS missed, COALESCE(SUM(pc.type = 'rejected'), 0) AS rejected,
       COALESCE(SUM(pc.answered), 0) AS answered,
       COALESCE(SUM(CASE WHEN pc.answered = 1 THEN pc.duration_seconds ELSE 0 END), 0) AS talk_seconds,
       COALESCE(SUM(pc.recording_status IN ('uploaded', 'parked')), 0) AS recordings_uploaded,
       COALESCE(SUM(${unreturnedSql(req.user)}), 0) AS to_call_back
     FROM ${callFrom(req.user)} WHERE ${where}`,
    ...w.params,
  )!;

  const agentRows = all<any>(
    `SELECT u.id AS user_id, u.name, u.role, u.team, COUNT(*) AS total,
       COALESCE(SUM(pc.type = 'incoming'), 0) AS incoming, COALESCE(SUM(pc.type = 'outgoing'), 0) AS outgoing,
       COALESCE(SUM(pc.type = 'missed'), 0) AS missed, COALESCE(SUM(pc.type = 'rejected'), 0) AS rejected,
       COALESCE(SUM(pc.answered), 0) AS connected,
       COALESCE(SUM(${unreturnedSql(req.user)}), 0) AS to_call_back,
       COALESCE(SUM(CASE WHEN pc.answered = 1 THEN pc.duration_seconds ELSE 0 END), 0) AS talk_seconds,
       COALESCE(SUM(pc.recording_status IN ('uploaded', 'parked')), 0) AS recordings
     FROM ${callFrom(req.user)} WHERE ${where} GROUP BY u.id ORDER BY total DESC, u.name`,
    ...w.params,
  );

  const rawCalls = all<any>(`${callSelect(req.user)} WHERE ${where} ORDER BY pc.started_at DESC, pc.id DESC LIMIT 2000`, ...w.params);
  const shownCalls = callRows(req.user, rawCalls);

  const wb = new ExcelJS.Workbook();
  wb.creator = 'Archstone Connect CRM';
  wb.created = new Date();

  const s1 = wb.addWorksheet('Summary & KPIs');
  s1.columns = [
    { header: 'Metric', key: 'metric', width: 36 },
    { header: 'Value', key: 'value', width: 24 },
  ];
  const connectedPct = summary.total ? `${Math.round((summary.answered / summary.total) * 100)}%` : '0%';
  const missedPct = summary.total ? `${Math.round(((summary.missed + summary.rejected) / summary.total) * 100)}%` : '0%';
  const recSuccessPct = summary.answered ? `${Math.round((summary.recordings_uploaded / summary.answered) * 100)}%` : '0%';
  const avgSec = summary.answered ? Math.round(summary.talk_seconds / summary.answered) : 0;
  s1.addRows([
    { metric: 'Period From (UTC)', value: range.from ?? 'All time' },
    { metric: 'Period To (UTC)', value: range.to ?? 'Now' },
    { metric: 'Total Calls', value: summary.total },
    { metric: 'Incoming Calls', value: summary.incoming },
    { metric: 'Outgoing Calls', value: summary.outgoing },
    { metric: 'Answered / Connected Calls', value: summary.answered },
    { metric: 'Connected Call Percentage', value: connectedPct },
    { metric: 'Missed Calls', value: summary.missed },
    { metric: 'Rejected Calls', value: summary.rejected },
    { metric: 'Missed + Rejected Percentage', value: missedPct },
    { metric: 'To Call Back (Unreturned Missed Calls)', value: summary.to_call_back },
    { metric: 'Total Talk Time (Seconds)', value: summary.talk_seconds },
    { metric: 'Total Talk Time (Minutes)', value: Math.round(summary.talk_seconds / 60) },
    { metric: 'Average Call Duration (Seconds)', value: avgSec },
    { metric: 'Recordings Uploaded', value: summary.recordings_uploaded },
    { metric: 'Calls Without Recordings', value: Math.max(0, summary.answered - summary.recordings_uploaded) },
    { metric: 'Recording Success Percentage', value: recSuccessPct },
    { metric: 'Daily Call Target per Agent', value: policy.daily_call_target },
    { metric: 'Daily Talk Time Target (Minutes)', value: policy.daily_talk_minutes_target },
  ]);

  const s2 = wb.addWorksheet('Agent Performance');
  s2.columns = [
    { header: 'Agent', key: 'name', width: 22 },
    { header: 'Role', key: 'role', width: 18 },
    { header: 'Team', key: 'team', width: 16 },
    { header: 'Total Calls', key: 'total', width: 12 },
    { header: 'Incoming', key: 'incoming', width: 12 },
    { header: 'Outgoing', key: 'outgoing', width: 12 },
    { header: 'Connected', key: 'connected', width: 12 },
    { header: 'Connected %', key: 'connected_pct', width: 14 },
    { header: 'Missed', key: 'missed', width: 10 },
    { header: 'To Call Back', key: 'to_call_back', width: 14 },
    { header: 'Talk Time (Min)', key: 'talk_min', width: 16 },
    { header: 'Avg Duration (Sec)', key: 'avg_sec', width: 18 },
    { header: 'Recordings', key: 'recordings', width: 12 },
    { header: 'Recording %', key: 'rec_pct', width: 14 },
  ];
  for (const a of agentRows) {
    s2.addRow({
      name: a.name,
      role: ROLE_LABELS[a.role as Role] ?? a.role,
      team: a.team || '—',
      total: a.total,
      incoming: a.incoming,
      outgoing: a.outgoing,
      connected: a.connected,
      connected_pct: a.total ? `${Math.round((a.connected / a.total) * 100)}%` : '0%',
      missed: a.missed + a.rejected,
      to_call_back: a.to_call_back,
      talk_min: Math.round((a.talk_seconds ?? 0) / 60),
      avg_sec: a.connected ? Math.round((a.talk_seconds ?? 0) / a.connected) : 0,
      recordings: a.recordings,
      rec_pct: a.connected ? `${Math.round((a.recordings / a.connected) * 100)}%` : '0%',
    });
  }

  const s3 = wb.addWorksheet('Call Log');
  s3.columns = [
    { header: 'Started At (UTC)', key: 'started_at', width: 20 },
    { header: 'Type', key: 'type', width: 12 },
    { header: 'Status', key: 'status', width: 14 },
    { header: 'Duration (Sec)', key: 'duration', width: 14 },
    { header: 'Agent', key: 'agent', width: 20 },
    { header: 'Device', key: 'device', width: 20 },
    { header: 'Number', key: 'number', width: 18 },
    { header: 'Lead', key: 'lead', width: 24 },
    { header: 'Project', key: 'project', width: 20 },
    { header: 'Match Status', key: 'match', width: 14 },
    { header: 'Recording', key: 'recording', width: 14 },
    { header: 'Needs Callback', key: 'callback', width: 14 },
    { header: 'AI Qualification', key: 'ai_qual', width: 16 },
    { header: 'AI Summary', key: 'ai_summary', width: 45 },
    { header: 'Note', key: 'note', width: 30 },
  ];
  for (const c of shownCalls) {
    s3.addRow({
      started_at: c.started_at,
      type: c.type,
      status: c.status,
      duration: c.duration_seconds,
      agent: c.employee.name,
      device: c.device?.name ?? '',
      number: c.number,
      lead: c.lead?.name ?? '',
      project: c.lead?.project_name ?? '',
      match: c.match_status,
      recording: c.recording_status,
      callback: c.needs_callback ? 'Yes' : 'No',
      ai_qual: c.ai?.qualification ?? '',
      ai_summary: c.ai?.summary ?? '',
      note: c.note ?? '',
    });
  }

  audit(req, 'call.export_xlsx', 'phone_call', '', `${shownCalls.length} calls exported`);
  const buffer = Buffer.from(await wb.xlsx.writeBuffer());
  res.setHeader('Content-Type', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet');
  res.setHeader('Content-Disposition', `attachment; filename="archstone-calls-report-${nowIso().slice(0, 10)}.xlsx"`);
  res.send(buffer);
});

// ---------- Call list ----------
callMonitor.get('/phone-calls', requirePermission('calls.monitor'), (req, res) => {
  const q = clean(req.query);
  const f = filterQuery.parse(q);
  const range = rangeOf(f, true);
  const w = callWhere(req.user, f, range);
  if (q.dismissed !== '1') w.sql.push('pc.dismissed_at IS NULL');
  const where = w.sql.join(' AND ');
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM ${callFrom(req.user)} WHERE ${where}`, ...w.params)!.n;
  const rows = all<any>(`${callSelect(req.user)} WHERE ${where} ORDER BY pc.started_at DESC, pc.id DESC LIMIT ? OFFSET ?`, ...w.params, f.page_size, (f.page - 1) * f.page_size);
  res.json({ rows: callRows(req.user, rows), total, page: f.page, page_size: f.page_size, range });
});

// ---------- Review queue ----------
const KINDS = ['unknown', 'partner', 'staff', 'ignored', 'hidden', 'all'] as const;

/** Unmatched and ambiguous calls waiting for a person. By default all dates, so nothing old is lost from view. */
callMonitor.get('/phone-calls/queue', requirePermission('recording.manage'), (req, res) => {
  const q = clean(req.query);
  const f = filterQuery.parse(q);
  const kind = z.enum(KINDS).default('unknown').parse(q.kind);
  const w = callWhere(req.user, f, rangeOf(f, false));
  w.sql.push(`pc.match_status IN ('unmatched', 'ambiguous')`, 'pc.dismissed_at IS NULL');
  const base = w.sql.join(' AND ');
  if (kind !== 'all') { w.sql.push('pc.contact_kind = ?'); w.params.push(kind === 'unknown' ? '' : kind); }
  const where = w.sql.join(' AND ');
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM ${callFrom(req.user)} WHERE ${where}`, ...w.params)!.n;
  const raw = all<any>(`${callSelect(req.user)} WHERE ${where} ORDER BY pc.started_at DESC, pc.id DESC LIMIT ? OFFSET ?`, ...w.params, f.page_size, (f.page - 1) * f.page_size);
  const masked = phoneMasked(req.user);
  const v = leadView(req.user);
  const shown = callRows(req.user, raw);
  const rows = raw.map((c, i) => {
    const ids = parseJson<number[]>(c.match_candidates, []).filter((n) => Number.isInteger(n));
    const candidates = ids.length
      ? all<any>(
          `SELECT l.id, l.name, l.phone, l.stage, o.name AS owner_name, p.name AS project_name FROM ${v.from} l LEFT JOIN users o ON o.id = l.owner_id LEFT JOIN projects p ON p.id = l.project_id
           WHERE l.id IN (${ids.map(() => '?').join(',')}) AND ${v.sql}`,
          ...ids,
        ).map((l) => ({ id: l.id, name: l.name, phone: masked ? maskPhone(l.phone) : l.phone, stage: l.stage, owner_name: l.owner_name ?? '', project_name: l.project_name ?? '', why: 'alternate' }))
      : [];
    const scope = callScopeSql(req.user, 'user_id');
    const same = c.number
      ? get<{ n: number }>(
          `SELECT COUNT(*) n FROM phone_calls WHERE number = ? AND id != ? AND match_status IN ('unmatched', 'ambiguous') AND dismissed_at IS NULL AND deleted_at IS NULL AND ${scope.sql}`, c.number, c.id, ...scope.params,
        )!.n
      : 0;
    return { ...shown[i], candidates, same_number_calls: same };
  });
  const counts = get<any>(
    `SELECT COALESCE(SUM(pc.match_status = 'unmatched'), 0) AS unmatched, COALESCE(SUM(pc.match_status = 'ambiguous'), 0) AS ambiguous,
       COALESCE(SUM(pc.recording_status = 'parked'), 0) AS with_recording
     FROM ${callFrom(req.user)} WHERE ${base} AND pc.contact_kind = ''`,
    ...w.params.slice(0, kind === 'all' ? w.params.length : w.params.length - 1),
  )!;
  res.json({ rows, total, page: f.page, page_size: f.page_size, counts });
});

callMonitor.get('/phone-calls/:id', (req, res) => {
  const c = get<any>(`${callSelect(req.user)} WHERE pc.id = ? AND pc.deleted_at IS NULL`, id(req.params.id));
  const monitor = Boolean(c) && has(req.user, 'calls.monitor') && inCallScope(req.user, c.user_id);
  const onLead = Boolean(c?.lead_id) && visibleLeadIds(req.user, [c.lead_id]).has(c.lead_id);
  if (!c || (!monitor && !onLead) || !canSeeWork(req.user, 'phone_calls', c.id)) throw new HttpError(404, 'Call not found.');
  const trail = has(req.user, 'recording.manage')
    ? all(
        `SELECT a.action, COALESCE(${personSql(req.user, 'u', c.lead_id ? String(Number(c.lead_id)) : 'NULL')}, 'System') AS actor, a.detail, a.created_at FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id
         WHERE a.entity = 'phone_call' AND a.entity_id = ? ORDER BY a.id DESC LIMIT 100`,
        String(c.id),
      )
    : [];
  res.json({ call: callRows(req.user, [c])[0], audit: trail });
});

callMonitor.post('/phone-calls/:id/link', requirePermission('recording.manage'), (req, res) => {
  const b = z.object({ lead_id: z.number().int().positive(), remember: z.boolean().default(false) }).parse(req.body);
  const callId = id(req.params.id);
  const out = linkCall(req.user, callId, b.lead_id, b.remember);
  audit(req, 'call.link', 'phone_call', callId, out.detail);
  res.json({ ok: true, moved_recordings: out.moved_recordings, also_linked: out.also_linked });
});

callMonitor.post('/phone-calls/:id/unlink', requirePermission('recording.manage'), (req, res) => {
  const callId = id(req.params.id);
  const out = unlinkCall(req.user, callId);
  audit(req, 'call.unlink', 'phone_call', callId, out.detail);
  res.json({ ok: true });
});

callMonitor.post('/phone-calls/:id/dismiss', requirePermission('recording.manage'), (req, res) => {
  const b = z.object({ reason: z.enum(['personal', 'vendor', 'wrong_number', 'other']), ignore_number: z.boolean().default(false), delete_recording: z.boolean().default(false) }).parse(req.body);
  const callId = id(req.params.id);
  const out = dismissCall(req.user, callId, b);
  audit(req, 'call.dismiss', 'phone_call', callId, out.detail);
  res.json({ ok: true, ignored: out.ignored, deleted_recordings: out.deleted_recordings });
});

callMonitor.post('/phone-calls/:id/restore', requirePermission('recording.manage'), (req, res) => {
  const callId = id(req.params.id);
  restoreCall(req.user, callId);
  audit(req, 'call.restore', 'phone_call', callId);
  res.json({ ok: true });
});

/** A note and tags on one call. For the people who work the lead, or who manage recordings for that team. */
callMonitor.patch('/phone-calls/:id', (req, res) => {
  const b = z.object({ note: z.string().trim().max(1000).optional(), tags: z.array(z.string().trim().min(1).max(30)).max(8).optional() }).parse(req.body);
  const c = get<any>('SELECT * FROM phone_calls WHERE id = ? AND deleted_at IS NULL', id(req.params.id));
  let allowed = Boolean(c) && has(req.user, 'recording.manage') && inCallScope(req.user, c.user_id);
  if (c && !allowed && c.match_status === 'matched' && c.lead_id) {
    try { workLead(req.user, c.lead_id); allowed = true; } catch { allowed = false; }
  }
  if (allowed) allowed = canSeeWork(req.user, 'phone_calls', c.id);
  if (!c || !allowed) throw new HttpError(404, 'Call not found.');
  if (b.note !== undefined) run('UPDATE phone_calls SET note = ? WHERE id = ?', b.note, c.id);
  if (b.tags !== undefined) run('UPDATE phone_calls SET tags = ? WHERE id = ?', JSON.stringify([...new Set(b.tags)]), c.id);
  audit(req, 'call.note', 'phone_call', c.id, [b.note !== undefined ? 'note' : '', b.tags !== undefined ? 'tags' : ''].filter(Boolean).join(', '));
  broadcast('leads');
  res.json({ ok: true });
});

// ---------- Ignore list ----------
// The list often holds employees' own family numbers. A manager sees, and can take off, only the numbers
// their own team put there; someone who sees every team sees the whole list.
callMonitor.get('/call-ignored-numbers', requirePermission('recording.manage'), (req, res) => {
  const masked = phoneMasked(req.user);
  const scope = callScopeSql(req.user, 'n.created_by');
  res.json({
    numbers: all<any>(
      `SELECT n.rowid AS row_id, n.phone, n.note, COALESCE(u.name, '') AS created_by_name, n.created_at FROM call_ignored_numbers n LEFT JOIN users u ON u.id = n.created_by
       WHERE ${scope.sql} ORDER BY n.created_at DESC`,
      ...scope.params,
    ).map(({ row_id, ...n }) => ({ ...n, phone: masked ? maskPhone(n.phone) : n.phone, key: `id-${row_id}` })),
  });
});

callMonitor.delete('/call-ignored-numbers/:phone', requirePermission('recording.manage'), (req, res) => {
  // Takes the number itself, or the list's own key (id-<n>) so a masked number can still be removed.
  const given = String(req.params.phone);
  const byKey = /^id-(\d+)$/.exec(given);
  const row = byKey
    ? get<{ phone: string; created_by: number | null }>('SELECT phone, created_by FROM call_ignored_numbers WHERE rowid = ?', Number(byKey[1]))
    : get<{ phone: string; created_by: number | null }>('SELECT phone, created_by FROM call_ignored_numbers WHERE phone = ?', normaliseCallNumber(given).number);
  // A number another team put on the list answers exactly like one that is not there.
  if (!row || !inCallScope(req.user, row.created_by) || !unignoreNumber(row.phone)) throw new HttpError(404, 'That number is not on the ignore list.');
  const phone = row.phone;
  audit(req, 'call.ignore_remove', 'call_ignored_number', '', maskPhone(phone));
  res.json({ ok: true });
});

// ---------- Recordings list ----------
/**
 * The recordings a person may list, narrowed by the screen's filters. The list and the "delete everything shown"
 * action both use it, so what is counted before a delete is exactly what the list shows.
 */
export function recordingFilter(user: SessionUser, q: Record<string, unknown>) {
  const f = filterQuery.parse(q);
  const extra = z.object({ state: z.enum(['filed', 'parked', 'all']).default('filed'), flagged: z.literal('1').optional(), ai: z.enum(['done', 'none', 'failed']).optional(), lead: z.coerce.number().int().positive().optional() })
    .parse({ state: q.state, flagged: q.flagged, ai: q.ai, lead: q.lead });
  const manage = has(user, 'recording.manage');
  const range = rangeOf(f, false);
  const scope = callScopeSql(user, 'rr.user_id');
  const sql: string[] = [];
  const params: (string | number)[] = [];
  const add = (s: string, ...p: (string | number)[]) => { sql.push(s); params.push(...p); };
  // Recordings on leads: the lead must be one this person sees. Parked ones: only for people who manage recordings.
  add(`((rr.kind = 'r' AND ${seesLeadSql(user, 'rr.lead_id')}) OR (rr.kind = 'p' AND ?))`, manage ? 1 : 0);
  // On a shared lead only recordings of people whose work they may see.
  if (hides(user)) add(workSql(user, 'call_recordings', 'rr'));
  // A recording whose employee is unknown (very old rows) is shown to admins only.
  add(`(${user.role === 'admin' ? 'rr.user_id IS NULL OR ' : ''}${scope.sql})`, ...scope.params);
  // A recording of a call that is in the trash is never shown, even if it somehow stayed behind.
  add('pc.deleted_at IS NULL');
  if (extra.state === 'filed') add(`rr.kind = 'r'`);
  if (extra.state === 'parked') add(`rr.kind = 'p'`);
  if (range.from) add('COALESCE(rr.recorded_at, rr.created_at) >= ?', range.from);
  if (range.to) add('COALESCE(rr.recorded_at, rr.created_at) < ?', range.to);
  if (f.employee) add('rr.user_id = ?', f.employee);
  if (f.team) add('u.team = ?', f.team);
  if (f.project) add(`${callField(user, 'project_id')} = ?`, f.project);
  if (f.source) add('l.source = ?', f.source);
  if (f.type) add('pc.type = ?', f.type);
  if (f.status) add('pc.answered = ?', f.status === 'answered' ? 1 : 0);
  if (f.match) add(`COALESCE(pc.match_status, CASE WHEN rr.kind = 'r' THEN 'matched' ELSE 'unmatched' END) = ?`, f.match);
  if (f.device) add('rr.device_id = ?', f.device);
  if (extra.flagged || f.recording === 'flagged') add('rr.flagged_at IS NOT NULL');
  if (extra.lead) add('rr.lead_id = ?', extra.lead);
  if (extra.ai === 'done') add(`ai.status = 'done'`);
  if (extra.ai === 'failed') add(`ai.status = 'failed'`);
  if (extra.ai === 'none') add('ai.id IS NULL');
  if (f.q) {
    const digits = f.q.replace(/\D/g, '');
    const hidden = phoneMasked(user);
    const byNumber = digits.length >= 3 && !hidden;
    // A dialer's file name usually holds the customer's number, so someone whose role hides numbers
    // cannot find a recording by typing digits that are in its file name.
    const byFile = !hidden || digits.length < 3;
    add(
      `(u.name LIKE ? ESCAPE '\\' OR l.name LIKE ? ESCAPE '\\'${byFile ? ` OR rr.original_filename LIKE ? ESCAPE '\\'` : ''}${byNumber ? ` OR COALESCE(pc.number, l.phone, '') LIKE ? ESCAPE '\\'` : ''})`,
      likeText(f.q), likeText(f.q), ...(byFile ? [likeText(f.q)] : []), ...(byNumber ? [likeText(digits)] : []),
    );
  }
  const from = `(
      SELECT 'r' AS kind, r.id, r.lead_id, r.user_id, r.device_id, r.recorded_at, r.created_at, r.duration_seconds, r.size, r.mime, r.source, r.original_filename,
        r.phone_call_id, r.flagged_at, r.flagged_by, r.flag_reason, r.simulated FROM call_recordings r WHERE r.deleted_at IS NULL
      UNION ALL
      SELECT 'p', k.id, NULL, k.user_id, k.device_id, k.recorded_at, k.created_at, k.duration_seconds, k.size, k.mime, 'phone', k.original_filename,
        k.phone_call_id, NULL, NULL, '', k.simulated FROM call_recordings_parked k WHERE k.purpose = 'review' AND k.deleted_at IS NULL
    ) rr
    LEFT JOIN phone_calls pc ON pc.id = rr.phone_call_id LEFT JOIN leads l ON l.id = rr.lead_id LEFT JOIN users u ON u.id = rr.user_id
    LEFT JOIN call_devices d ON d.id = rr.device_id LEFT JOIN call_ai ai ON ai.recording_id = rr.id AND rr.kind = 'r' AND ai.deleted_at IS NULL LEFT JOIN users fb ON fb.id = rr.flagged_by${
      hides(user) ? ' LEFT JOIN lead_members cp ON cp.lead_id = rr.lead_id AND cp.user_id = rr.user_id' : ''}`;
  return { f, from, where: sql.join(' AND '), params, manage };
}

callMonitor.get('/call-recordings', requirePermission('calls.monitor'), (req, res) => {
  const { f, from, where, params, manage } = recordingFilter(req.user, clean(req.query));
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM ${from} WHERE ${where}`, ...params)!.n;
  const masked = phoneMasked(req.user);
  const rows = all<any>(
    `SELECT rr.*, pc.type, pc.number AS call_number, pc.match_status, l.name AS lead_name, l.phone AS lead_phone, u.name AS employee_name, d.name AS device_name, d.model AS device_model,
       ai.status AS ai_status, ai.summary AS ai_summary, ai.qualification AS ai_qualification, ${personSql(req.user, 'fb', 'rr.lead_id')} AS flagged_by_name
     FROM ${from} WHERE ${where} ORDER BY COALESCE(rr.recorded_at, rr.created_at) DESC, rr.id DESC LIMIT ? OFFSET ?`,
    ...params, f.page_size, (f.page - 1) * f.page_size,
  ).map((r) => {
    const parked = r.kind === 'p';
    const number = r.call_number || r.lead_phone || '';
    return {
      ref: `${r.kind}${r.id}`, id: r.id, parked, play_url: parked ? `/api/call-recordings/parked/${r.id}/play` : `/api/call-recordings/${r.id}/play`,
      lead: r.lead_id ? { id: r.lead_id, name: r.lead_name } : null,
      employee: r.user_id ? { id: r.user_id, name: r.employee_name } : null,
      device: r.device_id ? { id: r.device_id, name: r.device_name || r.device_model || 'Phone' } : null,
      number: number ? (masked ? maskPhone(number) : number) : '', number_masked: Boolean(number) && masked,
      recorded_at: r.recorded_at, created_at: r.created_at, duration_seconds: r.duration_seconds, size: r.size, mime: r.mime, source: r.source,
      original_filename: masked ? hideDigits(r.original_filename) : r.original_filename,
      phone_call_id: r.phone_call_id, type: r.type ?? null, match_status: r.match_status ?? (parked ? 'unmatched' : 'matched'),
      flagged: Boolean(r.flagged_at), flag_reason: r.flag_reason, flagged_by_name: r.flagged_by_name ?? '', flagged_at: r.flagged_at,
      ai: r.ai_status ? { status: r.ai_status, summary: r.ai_summary, qualification: r.ai_qualification } : null,
      simulated: Boolean(r.simulated),
    };
  });
  res.json({
    rows, total, page: f.page, page_size: f.page_size,
    can: { listen: has(req.user, 'recording.listen'), download: has(req.user, 'recording.download'), manage },
  });
});

// ---------- Phones: detail and compatibility reports ----------
export const SCENARIOS = [
  'incoming_answered', 'incoming_missed', 'outgoing_answered', 'outgoing_unanswered', 'short_call', 'long_call', 'phone_offline', 'recorded_offline',
  'upload_after_reconnect', 'duplicate_recording', 'app_restarted', 'phone_restarted', 'logged_out', 'permissions_revoked', 'storage_almost_full',
] as const;
/** What the server can see for itself. Short means under 30 seconds, long means 10 minutes or more. */
const EVIDENCE: Record<string, string> = {
  incoming_answered: `type = 'incoming' AND answered = 1`,
  incoming_missed: `type = 'missed'`,
  outgoing_answered: `type = 'outgoing' AND answered = 1`,
  outgoing_unanswered: `type = 'outgoing' AND answered = 0`,
  short_call: 'answered = 1 AND duration_seconds < 30',
  long_call: 'answered = 1 AND duration_seconds >= 600',
};

function reportView(r: any, numbersHidden = false) {
  // What the phone wrote about its test can name a recording file, and those names usually hold the number.
  const shown = (text: string) => (numbersHidden ? hideDigits(text) : text);
  const phone = get<{ phone_uid: string }>('SELECT phone_uid FROM call_devices WHERE id = ?', r.device_id);
  const saved = parseJson<Record<string, { result?: string; note?: string }>>(r.scenarios, {});
  const scenarios: Record<string, { result: string; note: string; evidence: string }> = {};
  for (const key of SCENARIOS) {
    let evidence = '';
    if (EVIDENCE[key]) {
      // Real rows from this phone since the report was made. The result itself is set only by a person.
      const seen = get<{ calls: number; recs: number }>(
        `SELECT COUNT(*) AS calls, COALESCE(SUM(recording_status IN ('uploaded', 'parked')), 0) AS recs FROM phone_calls WHERE phone_uid = ? AND created_at >= ? AND deleted_at IS NULL AND ${EVIDENCE[key]}`,
        phone?.phone_uid ?? '', r.created_at,
      )!;
      evidence = seen.calls ? `${seen.calls} ${seen.calls === 1 ? 'call' : 'calls'}, ${seen.recs} ${seen.recs === 1 ? 'recording' : 'recordings'}` : 'no call of this kind yet';
    }
    scenarios[key] = { result: saved[key]?.result ?? 'not_tested', note: saved[key]?.note ?? '', evidence };
  }
  return {
    id: r.id, device_id: r.device_id, user_name: r.user_name ?? '', created_at: r.created_at, manufacturer: r.manufacturer, model: r.model, android_version: r.android_version,
    sdk_int: r.sdk_int, app_version: r.app_version, dialer_package: r.dialer_package, dialer_label: r.dialer_label, status: r.status, claimed_status: r.claimed_status,
    recording_source: r.recording_source, recording_folder: r.recording_folder, recording_format: r.recording_format, detection_delay_seconds: r.detection_delay_seconds,
    upload_result: r.upload_result,
    checks: parseJson<{ key: string; ok: boolean; detail: string }[]>(r.checks, []).map((c) => ({ ...c, detail: shown(c.detail ?? '') })),
    scenarios, notes: shown(r.notes), battery_impact: r.battery_impact ?? '', background_reliability: r.background_reliability ?? '',
  };
}
const reportsFor = (deviceId: number, numbersHidden: boolean) =>
  all<any>('SELECT r.*, u.name AS user_name FROM call_device_reports r LEFT JOIN users u ON u.id = r.user_id WHERE r.device_id = ? ORDER BY r.id DESC LIMIT 20', deviceId)
    .map((r) => reportView(r, numbersHidden));

callMonitor.get('/call-devices/:id', anyOf('recording.manage', 'calls.monitor'), (req, res) => {
  const d = scopedDevice(req, id(req.params.id));
  // Every row for the same physical phone: who had it, and when.
  const sameKeys = all<any>(
    `SELECT u.name AS user_name, d.assigned_at, d.released_at, d.status FROM call_devices d JOIN users u ON u.id = d.user_id WHERE d.phone_uid = ? AND d.deleted_at IS NULL ORDER BY d.assigned_at DESC`, d.phone_uid,
  );
  const reports = all<any>(
    `SELECT r.*, u.name AS user_name FROM call_device_reports r LEFT JOIN users u ON u.id = r.user_id
     WHERE r.device_id IN (SELECT id FROM call_devices WHERE phone_uid = ? AND deleted_at IS NULL) ORDER BY r.id DESC LIMIT 20`, d.phone_uid,
  ).map((r) => reportView(r, phoneMasked(req.user)));
  res.json({ device: deviceView(d, phoneMasked(req.user)), history: sameKeys, reports });
});

callMonitor.get('/call-devices/:id/reports', anyOf('recording.manage', 'calls.monitor'), (req, res) => {
  const d = scopedDevice(req, id(req.params.id));
  res.json({ reports: reportsFor(d.id, phoneMasked(req.user)) });
});

callMonitor.patch('/call-device-reports/:id', requirePermission('recording.manage'), (req, res) => {
  const b = z.object({
    scenarios: z.record(z.string(), z.object({ result: z.enum(['pass', 'fail', 'not_tested']), note: z.string().trim().max(300).default('') })).optional(),
    notes: z.string().trim().max(2000).optional(),
    battery_impact: z.string().trim().max(300).optional(),
    background_reliability: z.string().trim().max(300).optional(),
  }).parse(req.body);
  const r = get<any>('SELECT * FROM call_device_reports WHERE id = ?', id(req.params.id));
  if (!r) throw new HttpError(404, 'Report not found.');
  scopedDevice(req, r.device_id);
  if (b.scenarios) {
    const unknown = Object.keys(b.scenarios).find((k) => !(SCENARIOS as readonly string[]).includes(k));
    if (unknown) throw new HttpError(400, `"${unknown}" is not a test scenario.`);
    run('UPDATE call_device_reports SET scenarios = ? WHERE id = ?', JSON.stringify({ ...parseJson<Record<string, unknown>>(r.scenarios, {}), ...b.scenarios }), r.id);
  }
  // Someone whose role hides numbers was shown the notes with the numbers taken out, so they cannot save over the real text.
  if (b.notes !== undefined && b.notes !== r.notes && phoneMasked(req.user) && hideDigits(r.notes) !== r.notes) {
    throw new HttpError(403, 'These notes hold a phone number, and numbers are hidden for your role. Ask an admin to change them.');
  }
  if (b.notes !== undefined) run('UPDATE call_device_reports SET notes = ? WHERE id = ?', b.notes, r.id);
  if (b.battery_impact !== undefined) run('UPDATE call_device_reports SET battery_impact = ? WHERE id = ?', b.battery_impact, r.id);
  if (b.background_reliability !== undefined) run('UPDATE call_device_reports SET background_reliability = ? WHERE id = ?', b.background_reliability, r.id);
  const changed = [
    ...(b.scenarios ? Object.entries(b.scenarios).map(([k, v]) => `${k}: ${v.result}`) : []),
    ...(b.notes !== undefined ? ['notes'] : []), ...(b.battery_impact !== undefined ? ['battery impact'] : []), ...(b.background_reliability !== undefined ? ['background reliability'] : []),
  ];
  audit(req, 'callsync.report_update', 'call_device_report', r.id, changed.join(', '));
  res.json({ ok: true });
});

// ---------- Settings ----------
const MAX_UPLOAD_MB_LIMIT = 60;
const settingsBody = z.object({
  scope: z.enum(['crm_only', 'all']),
  upload_network: z.enum(['wifi_only', 'any']),
  max_upload_mb: z.number().int().min(1).max(MAX_UPLOAD_MB_LIMIT),
  concurrent_uploads: z.number().int().min(1).max(3),
  upload_hours: z.object({ start: z.number().int().min(0).max(23), end: z.number().int().min(1).max(24) }).nullable(),
  sync_interval_minutes: z.number().int().min(15).max(360),
  lookback_days: z.number().int().min(1).max(30),
  min_app_version_code: z.number().int().min(0).max(100000),
  retention_days: z.number().int().min(0).max(3650),
  offline_minutes: z.number().int().min(30).max(1440),
  record_incoming: z.boolean(),
  record_outgoing: z.boolean(),
  excluded_user_ids: z.array(z.number().int().positive()).max(500),
  allowed_teams: z.array(z.string().trim().min(1).max(80)).max(100),
  allowed_sims: z.array(z.string().trim().min(1).max(40)).max(50),
  excluded_stages: z.array(z.string().trim().min(1).max(60)).max(50),
  daily_call_target: z.number().int().min(0).max(1000),
  daily_talk_minutes_target: z.number().int().min(0).max(1440),
  auto_callback_task_on_missed: z.boolean(),
  recordings_enabled: z.boolean(),
}).partial();
const POLICY_KEYS = Object.keys(POLICY_DEFAULTS) as (keyof typeof POLICY_DEFAULTS)[];

callMonitor.get('/call-settings', requirePermission('settings.manage'), (req, res) => {
  const policy = syncPolicy();
  res.json({
    policy, notice: monitoringNotice(policy.scope), retention_days: getSetting('recording_retention_days', 0), offline_minutes: offlineMinutes(),
    storage: storageStats(),
    devices: {
      active: get<{ n: number }>(`SELECT COUNT(*) n FROM call_devices WHERE status = 'active' AND deleted_at IS NULL`)!.n,
      on_old_policy: get<{ n: number }>(`SELECT COUNT(*) n FROM call_devices WHERE status = 'active' AND deleted_at IS NULL AND policy_version_seen < ?`, policy.version)!.n,
    },
    max_upload_mb_limit: MAX_UPLOAD_MB_LIMIT,
    // Only an admin turns "Call recording upload" on or off; admins themselves are never synced or recorded.
    can_switch_recordings: req.user.role === 'admin',
  });
});

callMonitor.put('/call-settings', requirePermission('settings.manage'), (req, res) => {
  const b = settingsBody.parse(req.body);
  if (b.upload_hours && b.upload_hours.start >= b.upload_hours.end) throw new HttpError(400, 'The upload hours must end after they start.');
  const before = syncPolicy();
  // "Call recording upload" is the admin's own switch: someone else who may manage settings cannot turn it.
  const recordingsSwitched = b.recordings_enabled !== undefined && b.recordings_enabled !== before.recordings_enabled;
  if (recordingsSwitched && req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can switch call recording upload on or off.');
  const changed: string[] = [];
  tx(() => {
    const next: Record<string, unknown> = {};
    for (const key of POLICY_KEYS) {
      next[key] = b[key] !== undefined ? b[key] : before[key];
      if (b[key] !== undefined && JSON.stringify(b[key]) !== JSON.stringify(before[key])) changed.push(key);
    }
    if (changed.length) {
      setSetting('call_sync_policy', next);
      setSetting('call_sync_policy_version', before.version + 1);
    }
    if (b.retention_days !== undefined && b.retention_days !== getSetting('recording_retention_days', 0)) { setSetting('recording_retention_days', b.retention_days); changed.push('retention_days'); }
    if (b.offline_minutes !== undefined && b.offline_minutes !== offlineMinutes()) { setSetting('call_offline_minutes', b.offline_minutes); changed.push('offline_minutes'); }
  });
  if (changed.length) audit(req, 'callsync.settings', 'settings', '', changed.join(', '));
  // Syncing every call on company phones is a big step, so it gets its own line in the audit log.
  if (changed.includes('scope') && b.scope === 'all') audit(req, 'callsync.scope_all', 'settings', '', 'Every call on company phones is now synced');
  if (recordingsSwitched) {
    audit(req, b.recordings_enabled ? 'callsync.recordings_on' : 'callsync.recordings_off', 'settings', 'call_sync_policy',
      b.recordings_enabled ? 'Call recordings from company phones are uploaded again' : 'Call recordings are no longer uploaded; calls still sync');
  }
  res.json({ ok: true, policy: syncPolicy() });
});

// ---------- Who may listen and download ----------
const SWITCHES = { listen: 'recording.listen', download: 'recording.download', manage: 'recording.manage', monitor: 'calls.monitor' } as const satisfies Record<string, Action>;
type Switch = keyof typeof SWITCHES;
export const roleSet = (role: Role): Action[] => (role === 'admin' ? [...PERMISSIONS.admin] : getSetting<Partial<Record<Role, Action[]>>>('role_permissions', {})[role] ?? PERMISSIONS[role]);
const switchesOf = (actions: Action[]) => Object.fromEntries((Object.keys(SWITCHES) as Switch[]).map((k) => [k, actions.includes(SWITCHES[k])])) as Record<Switch, boolean>;

callMonitor.get('/call-access', requirePermission('user.manage'), (_req, res) => {
  const roles = ROLES.map((role) => ({ role, label: ROLE_LABELS[role], ...switchesOf(roleSet(role)), locked: role === 'admin' }));
  const people = all<any>(`SELECT id, name, role FROM users WHERE status = 'active' AND role != 'admin' ORDER BY name`)
    .map((u) => ({ user_id: u.id, name: u.name, role: u.role, ...switchesOf(permissionsFor(u.id, u.role)), base: switchesOf(roleSet(u.role)) }))
    // Only people whose own switches differ from their role.
    .filter((p) => (Object.keys(SWITCHES) as Switch[]).some((k) => p[k] !== p.base[k]))
    .map(({ base: _base, ...p }) => p);
  res.json({ roles, people });
});

callMonitor.put('/call-access/role/:role', requirePermission('user.manage'), (req, res) => {
  const role = z.enum(ROLES).parse(req.params.role);
  if (role === 'admin') throw new HttpError(400, 'Admins always keep every permission.');
  // Nobody switches on call access for their own role. An admin does it.
  if (req.user.role !== 'admin' && req.user.role === role) throw new HttpError(403, 'You cannot change call access for your own role. Ask an admin.');
  const b = z.object({ listen: z.boolean(), download: z.boolean(), manage: z.boolean(), monitor: z.boolean() }).partial().parse(req.body);
  const set = new Set<Action>(roleSet(role));
  const changes: string[] = [];
  for (const k of Object.keys(SWITCHES) as Switch[]) {
    if (b[k] === undefined || b[k] === set.has(SWITCHES[k])) continue;
    if (b[k]) set.add(SWITCHES[k]); else set.delete(SWITCHES[k]);
    changes.push(`${k} ${b[k] ? 'on' : 'off'}`);
  }
  if (changes.length) {
    setSetting('role_permissions', { ...getSetting('role_permissions', {}), [role]: [...set] });
    audit(req, 'permissions.role', 'role', role, `call access: ${changes.join(', ')}`);
  }
  res.json({ ok: true });
});

// ---------- The phone app file ----------
const MAX_CALL_APK = 80 * MB;
interface CallApp { version_name: string; version_code: number; size: number; sha256: string; uploaded_at: string; uploaded_by: string }
const callAppDir = () => join(dataDir(), 'callsync');
const callAppPath = () => join(callAppDir(), 'crm-call-sync.apk');
const callAppInfo = () => {
  const info = getSetting<CallApp | null>('call_app', null);
  return info && existsSync(callAppPath()) ? info : null;
};

callMonitor.get('/call-app', (_req, res) => res.json({ app: callAppInfo() }));

callMonitor.post('/call-app/apk', requirePermission('recording.manage'), async (req, res) => {
  const q = z.object({
    version_name: z.string().trim().min(1, 'Enter the version name, like 2.0.').max(20).regex(/^[\w.\- ]+$/, 'Use letters, numbers and dots for the version name.'),
    version_code: z.coerce.number().int().min(1, 'Enter the version code, a whole number.').max(100000),
  }).parse(req.query);
  const current = callAppInfo();
  const refuse = (error: HttpError) => {
    res.setHeader('Connection', 'close');
    throw error;
  };
  if (current && q.version_code <= current.version_code) refuse(new HttpError(400, 'The version code must be higher than the current one.'));
  const tooLarge = new HttpError(413, `The app file is over the ${MAX_CALL_APK / MB} MB limit.`);
  if ((Number(req.headers['content-length']) || 0) > MAX_CALL_APK) refuse(tooLarge);

  mkdirSync(callAppDir(), { recursive: true });
  const partial = join(callAppDir(), `upload-${Date.now()}.part`);
  const hash = createHash('sha256');
  let size = 0;
  let head = Buffer.alloc(0);
  // Written to disk as it arrives, so the file never sits in the server's memory.
  const meter = new Transform({
    transform(chunk: Buffer, _encoding, done) {
      size += chunk.length;
      if (size > MAX_CALL_APK) return done(tooLarge);
      if (head.length < 2) head = Buffer.concat([head, chunk]).subarray(0, 2);
      hash.update(chunk);
      done(null, chunk);
    },
  });
  try {
    await pipeline(req, meter, createWriteStream(partial));
  } catch (e) {
    rmSync(partial, { force: true });
    if (e instanceof HttpError) refuse(e);
    throw e;
  }
  // An APK is a ZIP file, which always starts with "PK".
  if (size < 1024 || head[0] !== 0x50 || head[1] !== 0x4b) {
    rmSync(partial, { force: true });
    throw new HttpError(400, 'That file is not an Android app.');
  }
  renameSync(partial, callAppPath());
  const app: CallApp = { version_name: q.version_name, version_code: q.version_code, size, sha256: hash.digest('hex'), uploaded_at: nowIso(), uploaded_by: req.user.name };
  setSetting('call_app', app);
  audit(req, 'callsync.app_upload', 'settings', '', `version ${q.version_name} (code ${q.version_code}), ${(size / MB).toFixed(1)} MB`);
  res.status(201).json({ app });
});

/**
 * The phone app's "Update this app" button, and the link an admin sends round, open this address in the
 * phone's browser. Someone who is not signed in there gets a plain page that says what to do, instead of
 * a line of code. Nothing is downloaded until they have signed in. Mounted before the sign-in check.
 */
export function callAppSignInPage(req: Request, res: Response, next: NextFunction) {
  if (!(req.get('accept') ?? '').includes('text/html') || loadUser(req)) return next();
  res.status(401).setHeader('Cache-Control', 'no-store');
  res.type('html').send(`<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Sign in to download the app</title>
<style>body{margin:0;font-family:system-ui,sans-serif;background:#f6f5f2;color:#1c1b19}main{max-width:26rem;margin:0 auto;padding:2.5rem 1.25rem}
h1{font-size:1.35rem;margin:0 0 .75rem}p{line-height:1.5;margin:0 0 1rem}a.b{display:block;text-align:center;padding:.85rem 1rem;border-radius:.75rem;text-decoration:none;font-weight:600;margin-bottom:.75rem}
a.p{background:#1c1b19;color:#fff}a.s{border:1px solid #cfccc4;color:#1c1b19}</style></head><body><main>
<h1>Sign in first</h1>
<p>The CRM Call Sync app is given only to people who are signed in to the CRM.</p>
<p>1. Sign in to the CRM in this browser.<br>2. Come back to this page and tap "Download the app".</p>
<a class="b p" href="/" target="_blank" rel="noopener">Open the CRM sign-in</a>
<a class="b s" href="/api/call-app/download">Download the app</a>
</main></body></html>`);
}

/** For signed-in staff only. The app file holds no keys or passwords. */
callMonitor.get('/call-app/download', (_req, res) => {
  const app = callAppInfo();
  if (!app) throw new HttpError(404, 'The phone app has not been uploaded yet.');
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Content-Type', 'application/vnd.android.package-archive');
  res.setHeader('Content-Disposition', `attachment; filename="CRM-Call-Sync-${app.version_name.replace(/[^\w.-]/g, '')}.apk"`);
  res.sendFile(callAppPath());
});

// ---------- The lead's own page ----------
const leadCallsQuery = z.object({
  direction: z.enum(['incoming', 'outgoing']).optional(),
  status: z.enum(['answered', 'missed', 'rejected', 'not_answered', 'dialling', 'unknown']).optional(),
  recording: z.enum(['with', 'without']).optional(),
  page: z.coerce.number().int().min(1).max(100000).default(1),
  page_size: z.coerce.number().int().min(1).max(200).default(50),
  /** Only this person's calls, when they are someone the viewer may see. Otherwise it is ignored without a word. */
  person: z.coerce.number().int().positive().optional().catch(undefined),
});

/** One line per real call on this lead that the viewer may see: calls the phone reported, then Call-button and office-line calls no phone reported. */
callMonitor.get('/leads/:id/calls', (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  const f = leadCallsQuery.parse(clean(req.query));
  const shared = isShared(lead.id);
  const byProject = (userId: number) => shared && Boolean(get(`SELECT 1 AS x FROM lead_members m WHERE m.lead_id = ? AND m.user_id = ? AND ${workOn(req.user, 'm.lead_id', 'm.user_id')}`, lead.id, userId));
  const person = f.person && (seesPerson(req.user, f.person) || byProject(f.person)) ? f.person : null;
  const only = person ? [person] : [];
  const masked = phoneMasked(req.user);
  const editable = !isViewOnly(req.user.role);
  const show = (n: string) => (n ? (masked ? maskPhone(n) : n) : '');
  const recordingOf = (r: any) => (r
    ? { id: r.id, can_play: mayListen(req.user, r), play_url: `/api/call-recordings/${r.id}/play`, duration_seconds: r.duration_seconds, size: r.size, mime: r.mime, simulated: Boolean(r.simulated), flagged: Boolean(r.flagged_at), flag_reason: r.flag_reason }
    : null);
  const aiOf = (recordingId: number | undefined) => {
    const ai = recordingId ? aiFor(recordingId) : undefined;
    if (!ai) return null;
    return {
      status: ai.status, summary: ai.summary, qualification: ai.qualification, interest_level: ai.interest_level, objections: parseJson<string[]>(ai.objections, []),
      has_transcript: Boolean(ai.transcript), simulated: Boolean(ai.simulated), error: ai.error,
      open_suggestions: get<{ n: number }>(`SELECT COUNT(*) n FROM call_ai_suggestions WHERE call_ai_id = ? AND status = 'suggested'`, ai.id)!.n,
    };
  };

  const phone = all<any>(
    `SELECT pc.*, u.name AS employee_name, d.name AS device_name, d.model AS device_model FROM phone_calls pc JOIN users u ON u.id = pc.user_id
     LEFT JOIN call_devices d ON d.id = pc.device_id WHERE pc.lead_id = ? AND pc.dismissed_at IS NULL AND pc.deleted_at IS NULL
       AND ${workSql(req.user, 'phone_calls', 'pc')} ${person ? 'AND pc.user_id = ?' : ''}`,
    lead.id, ...only,
  ).map((c) => {
    const rec = get<any>('SELECT * FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL ORDER BY id LIMIT 1', c.id)
      ?? (c.call_id ? get<any>('SELECT * FROM call_recordings WHERE call_id = ? AND deleted_at IS NULL ORDER BY id LIMIT 1', c.call_id) : undefined);
    return {
      key: `p${c.id}`, phone_call_id: c.id as number | null, call_id: c.call_id as number | null, source: 'phone',
      direction: direction(c), type: c.type, status: callStatus(c), started_at: c.started_at, duration_seconds: c.duration_seconds, duration_exact: true,
      employee: { id: c.user_id, name: c.employee_name }, device: c.device_id ? { id: c.device_id, name: c.device_name || c.device_model || 'Phone' } : null,
      number: show(c.number), number_masked: Boolean(c.number) && masked, sim_id: c.sim_id, match_method: c.match_method, simulated: false,
      recording_status: rec ? 'uploaded' : c.recording_status === 'parked' ? 'pending' : c.recording_status,
      recording: recordingOf(rec), ai: aiOf(rec?.id), note: c.note, tags: parseJson<string[]>(c.tags, []), editable,
      recording_deleted_by: c.recording_status === 'deleted' && c.recording_deleted_by ? nameFor(req.user, c.lead_id, c.recording_deleted_by) : '',
    };
  });
  const office = all<any>(
    `SELECT c.*, u.name AS employee_name FROM calls c JOIN users u ON u.id = c.user_id
     WHERE c.lead_id = ? AND NOT EXISTS (SELECT 1 FROM phone_calls pc WHERE pc.call_id = c.id)
       AND ${workSql(req.user, 'calls', 'c')} ${person ? 'AND c.user_id = ?' : ''}`,
    lead.id, ...only,
  ).map((c) => {
    const fromButton = String(c.provider_id ?? '').startsWith('phone-');
    const rec = get<any>('SELECT * FROM call_recordings WHERE call_id = ? AND deleted_at IS NULL ORDER BY id LIMIT 1', c.id);
    const status = c.status === 'dialling' ? 'dialling' : c.status === 'completed' ? 'answered' : 'not_answered';
    return {
      key: `c${c.id}`, phone_call_id: null as number | null, call_id: c.id as number | null, source: fromButton ? 'crm' : 'office_line',
      direction: 'outgoing', type: 'outgoing', status, started_at: c.created_at, duration_seconds: c.duration_seconds ?? 0, duration_exact: !fromButton || c.synced_duration === 1,
      employee: { id: c.user_id, name: c.employee_name }, device: null,
      number: show(lead.phone), number_masked: masked, sim_id: '', match_method: 'crm_call', simulated: Boolean(c.simulated),
      recording_status: rec ? 'uploaded' : !fromButton && c.recording_url ? 'office_line' : 'none',
      recording: recordingOf(rec), ai: aiOf(rec?.id), note: '', tags: [] as string[], editable: false,
    };
  });
  const everything = [...phone, ...office].sort((a, b) => (a.started_at < b.started_at ? 1 : a.started_at > b.started_at ? -1 : 0));
  const hasRecording = (c: (typeof everything)[number]) => Boolean(c.recording) || c.recording_status === 'office_line';
  const counts = {
    total: everything.length,
    incoming: everything.filter((c) => c.direction === 'incoming').length,
    outgoing: everything.filter((c) => c.direction === 'outgoing').length,
    missed: everything.filter((c) => c.status === 'missed' || c.status === 'rejected').length,
    answered: everything.filter((c) => c.status === 'answered').length,
    recorded: everything.filter(hasRecording).length,
    talk_seconds: everything.filter((c) => c.status === 'answered').reduce((n, c) => n + c.duration_seconds, 0),
  };
  const rows = everything
    .filter((c) => !f.direction || c.direction === f.direction)
    .filter((c) => !f.status || c.status === f.status)
    .filter((c) => !f.recording || hasRecording(c) === (f.recording === 'with'));
  const task = get<any>(
    `SELECT t.id, t.type, t.due_at FROM tasks t WHERE t.lead_id = ? AND t.completed_at IS NULL AND ${workSql(req.user, 'tasks', 't')} AND ${listedTaskSql(req.user, 't')} ${person ? 'AND t.owner_id = ?' : ''}
     ORDER BY t.due_at LIMIT 1`, lead.id, ...only,
  );
  // Today's app shows its player by this one switch: on a shared lead it is on when every call in view is the person's own.
  const allOwn = shared && everything.length > 0 && everything.every((c) => c.employee.id === req.user.id);
  res.json({
    rows: rows.slice((f.page - 1) * f.page_size, f.page * f.page_size), total: rows.length, page: f.page, page_size: f.page_size,
    next_follow_up: task ? { id: task.id, type: task.type, due_at: task.due_at } : null,
    counts,
    other_numbers: numbersOf(req.user, lead.id).map((p) => ({ id: p.id, phone: show(p.phone), label: p.label, source: p.source })),
    can: { listen: has(req.user, 'recording.listen') || allOwn, download: has(req.user, 'recording.download'), manage: has(req.user, 'recording.manage'), edit: editable },
  });
});

// ---------- A lead's other numbers ----------
callMonitor.get('/leads/:id/phones', (req, res) => {
  const lead = viewLead(req.user, id(req.params.id));
  const masked = phoneMasked(req.user);
  res.json({
    phones: numbersOf(req.user, lead.id).map((p) => ({ ...p, phone: masked ? maskPhone(p.phone) : p.phone })),
  });
});

callMonitor.post('/leads/:id/phones', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  if (phoneMasked(req.user)) throw new HttpError(403, 'Phone numbers are hidden for your role.');
  const b = z.object({ phone: z.string().trim().min(1).max(30), label: z.string().trim().max(40).default('') }).parse(req.body);
  const n = normaliseCallNumber(b.phone);
  if (!n.usable) throw new HttpError(400, `"${b.phone}" is not a valid phone number.`);
  if (n.number === lead.phone) throw new HttpError(409, 'This is already the lead\'s main number.');
  const out = tx(() => {
    // A number a colleague already added to a shared lead is added for this person as if it were new.
    const { id: phoneId, added } = addNumber(req.user, lead.id, n.number, b.label, 'manual');
    if (!added) throw new HttpError(409, 'This number is already on this lead.');
    logActivity(lead.id, 'note', 'Other number added', b.label, req.user.id);
    // Earlier calls from this number that were waiting now go to the lead (or to review, if two leads share it).
    return { id: phoneId, matched_calls: rematchNumber(n.number, 'late', null, 0, req.user) };
  });
  audit(req, 'lead.phone_add', 'lead', lead.id, `${maskPhone(n.number)}; ${out.matched_calls} earlier calls attached`);
  broadcast('leads');
  res.status(201).json(out);
});

callMonitor.delete('/leads/:id/phones/:phoneId', (req, res) => {
  const lead = workLead(req.user, id(req.params.id));
  // Calls already matched stay matched. On a shared lead a number a colleague also added stays on their side.
  const phone = tx(() => removeNumber(req.user, lead.id, id(req.params.phoneId)));
  if (!phone) throw new HttpError(404, 'Number not found.');
  audit(req, 'lead.phone_remove', 'lead', lead.id, maskPhone(phone));
  broadcast('leads');
  res.json({ ok: true });
});
