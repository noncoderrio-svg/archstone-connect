// Calls as the company phones report them: storing each call once, working out which lead and
// which employee it belongs to, and the review steps a person takes when the system cannot tell.
// Nothing here ever creates a lead, and nothing trusts an employee, lead or device id from a request.
import { randomBytes } from 'node:crypto';
import { DEFAULT_SCOPE, type Role } from '../../shared/domain.ts';
import { HttpError, type SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, tx } from '../db.ts';
import { broadcast, normalizePhone, notify, visibleLead } from './core.ts';
import { teamOf } from './hierarchy.ts';
import { logActivity, markResponded } from './leads.ts';
import { screenProtection } from './screen.ts';
import { applyCallLog, deleteParked, deleteRecording, fileParked, matchPhoneCall, unfileRecording } from './recordings.ts';

// ---------- Sync policy ----------
export interface Policy {
  version: number;
  scope: 'crm_only' | 'all';
  upload_network: 'wifi_only' | 'any';
  max_upload_mb: number;
  concurrent_uploads: number;
  upload_hours: { start: number; end: number } | null;
  sync_interval_minutes: number;
  lookback_days: number;
  min_app_version_code: number;
  record_incoming: boolean;
  record_outgoing: boolean;
  excluded_user_ids: number[];
  allowed_teams: string[];
  allowed_sims: string[];
  excluded_stages: string[];
  daily_call_target: number;
  daily_talk_minutes_target: number;
  auto_callback_task_on_missed: boolean;
  /** The admin's "Call recording upload" switch. Off: calls still sync, recording files stay on the phones. */
  recordings_enabled: boolean;
}

/** Starts as "CRM calls only", exactly what version 1 did, so deploying changes nothing until an admin chooses. */
export const POLICY_DEFAULTS: Omit<Policy, 'version'> = {
  scope: 'crm_only', upload_network: 'any', max_upload_mb: 60, concurrent_uploads: 1, upload_hours: null,
  sync_interval_minutes: 15, lookback_days: 7, min_app_version_code: 0,
  record_incoming: true, record_outgoing: true,
  excluded_user_ids: [], allowed_teams: [], allowed_sims: [], excluded_stages: [],
  daily_call_target: 50, daily_talk_minutes_target: 120, auto_callback_task_on_missed: false,
  recordings_enabled: true,
};

// ---------- Who call sync is for ----------
/** Call sync is for employees. Admins (the top role; there is no separate owner or super-admin role) are never synced or recorded. */
export const CALL_SYNC_EXEMPT_ROLES: readonly string[] = ['admin'];
export const callSyncExempt = (role: string | null | undefined) => CALL_SYNC_EXEMPT_ROLES.includes(String(role ?? ''));
export const ADMIN_NOT_TRACKED = 'Call sync is for employees; admins are not tracked.';
export const RECORDINGS_OFF = 'Recording upload is switched off by an admin.';
const exemptUserId = (userId: unknown) => {
  const id = Number(userId);
  return Number.isInteger(id) && id > 0 && callSyncExempt(get<{ role: string }>('SELECT role FROM users WHERE id = ?', id)?.role);
};

export const policyVersion = () => getSetting<number>('call_sync_policy_version', 1);
/** The rules as the phone receives them. screen_block is not one of the saved sync rules; it comes from Settings, Security. */
export const syncPolicy = (): Policy & { screen_block: boolean } => ({
  ...POLICY_DEFAULTS, ...getSetting<Partial<Policy>>('call_sync_policy', {}), version: policyVersion(),
  // The admin's screenshot switch (Settings, Security), so the Call Sync app blacks out screenshots too.
  screen_block: screenProtection().block,
});

/**
 * Checks whether the admin's recording policy allows recording this call.
 * Returns '' when allowed, or a plain-English reason when the recording must be skipped.
 */
export function policyAllowsRecording(call: any, policy: Policy = syncPolicy()): string {
  if (!call) return '';
  if (policy.recordings_enabled === false) return RECORDINGS_OFF;
  if (exemptUserId(call.user_id)) return ADMIN_NOT_TRACKED;
  if (!policy.record_incoming && call.type === 'incoming') return 'Incoming call recordings are switched off by company policy.';
  if (!policy.record_outgoing && call.type === 'outgoing') return 'Outgoing call recordings are switched off by company policy.';
  if (Array.isArray(policy.excluded_user_ids) && policy.excluded_user_ids.includes(Number(call.user_id))) {
    return 'This employee is excluded from call recording by company policy.';
  }
  if (Array.isArray(policy.allowed_teams) && policy.allowed_teams.length > 0 && call.user_id) {
    const u = get<{ team: string }>('SELECT team FROM users WHERE id = ?', call.user_id);
    if (!u?.team || !policy.allowed_teams.includes(u.team)) return 'This team is not selected for call recording.';
  }
  if (Array.isArray(policy.allowed_sims) && policy.allowed_sims.length > 0 && call.sim_id) {
    if (!policy.allowed_sims.includes(call.sim_id)) return 'This SIM is excluded from call recording.';
  }
  if (Array.isArray(policy.excluded_stages) && policy.excluded_stages.length > 0 && call.lead_id) {
    const l = get<{ stage: string }>('SELECT stage FROM leads WHERE id = ?', call.lead_id);
    if (l?.stage && policy.excluded_stages.includes(l.stage)) return `Leads in stage "${l.stage}" are excluded from call recording.`;
  }
  return '';
}

/** Shown to the employee on the phone. Fixed text, so nobody can soften it. */
export const monitoringNotice = (scope: Policy['scope']) => (scope === 'all'
  ? 'This is a company phone. Every call on it, and its recording when the phone makes one, is sent to the company CRM under company policy.'
  : 'This is a company phone. Calls you start from the CRM, and their recordings, are sent to the company CRM under company policy.');

// ---------- Time ----------
const IST_MS = 330 * 60_000;
export const storedTime = (ms: number) => new Date(ms).toISOString().slice(0, 19).replace('T', ' ');
/** Midnight in India, as a stored UTC time. "Today" on every call screen means the Indian day. */
export function istDayStart(offsetDays = 0) {
  const ist = new Date(Date.now() + IST_MS);
  return storedTime(Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), ist.getUTCDate() + offsetDays) - IST_MS);
}
export const callLength = (s: number) => (s >= 60 ? `${Math.floor(s / 60)}m ${s % 60}s` : `${s}s`);

// ---------- Numbers ----------
/**
 * Turns whatever the phone's call list holds into one form, so "+91 90000 77777", "090000-77777"
 * and "9000077777" are the same number. `usable` is false when the number cannot identify anyone.
 */
export function normaliseCallNumber(raw: string | null | undefined): { number: string; usable: boolean; hidden: boolean } {
  const text = String(raw ?? '').trim();
  const kept = text.replace(/[^\d+]/g, '');
  let digits = kept.replace(/\+/g, '');
  let plus = kept.startsWith('+');
  // 1. Nothing, too short, or Android's values for a hidden number (-1, -2, -3).
  if (digits.length < 7 || /^-[123]$/.test(text)) return { number: '', usable: false, hidden: true };
  // 2. International prefix written as 00.
  if (!plus && digits.startsWith('00')) { digits = digits.slice(2); plus = true; }
  // 3. +91 followed by a trunk 0 and ten digits.
  if (plus && /^910\d{10}$/.test(digits)) digits = `91${digits.slice(3)}`;
  // 7. A landline dialled with its STD code: 0 and ten digits starting 1 to 5.
  if (!plus && /^0[1-5]\d{9}$/.test(digits)) return { number: `+91${digits.slice(1)}`, usable: true, hidden: false };
  // 4, 5, 6 and 8 are the CRM's own rule for lead numbers.
  try {
    return { number: normalizePhone(`${plus ? '+' : ''}${digits}`), usable: true, hidden: false };
  } catch {
    // 9. Kept so a person can read it, but it cannot be matched (for example an 8-digit local landline).
    return { number: digits, usable: false, hidden: false };
  }
}

export const isIgnored = (number: string) => Boolean(number) && Boolean(get('SELECT 1 AS x FROM call_ignored_numbers WHERE phone = ?', number));

let contacts: { at: number; partners: Map<string, string>; staff: Map<string, string> } | null = null;
/** Partner and staff numbers, so their calls can be told apart from unknown callers. Refreshed every 30 seconds. */
function knownContacts() {
  if (contacts && contacts.at > Date.now() - 30_000) return contacts;
  const build = (rows: { name: string; phone: string | null }[]) => {
    const map = new Map<string, string>();
    for (const r of rows) {
      const n = normaliseCallNumber(r.phone);
      if (n.usable && !map.has(n.number)) map.set(n.number, r.name);
    }
    return map;
  };
  contacts = {
    at: Date.now(),
    partners: build(all(`SELECT name, phone FROM partners WHERE phone != ''`)),
    staff: build(all(`SELECT name, phone FROM users WHERE phone IS NOT NULL AND phone != '' AND status = 'active'`)),
  };
  return contacts;
}
export const forgetContacts = () => { contacts = null; };

// ---------- Matching ----------
export interface Match {
  status: 'matched' | 'ambiguous' | 'unmatched';
  method: '' | 'crm_call' | 'exact' | 'merged_number' | 'alternate';
  lead_id: number | null;
  call_id: number | null;
  candidates: number[];
  contact_kind: '' | 'partner' | 'staff' | 'ignored' | 'hidden';
  contact_label: string;
}
const NO_MATCH: Match = { status: 'unmatched', method: '', lead_id: null, call_id: null, candidates: [], contact_kind: '', contact_label: '' };

/** Follows a merged lead to the lead it now lives in. Null when that lead is deleted. */
function mergedTarget(leadId: number): number | null {
  let current: any = get('SELECT id, merged_into, deleted_at FROM leads WHERE id = ?', leadId);
  for (let hops = 0; current && hops < 10; hops += 1) {
    if (!current.merged_into) return current.deleted_at ? null : current.id;
    current = get('SELECT id, merged_into, deleted_at FROM leads WHERE id = ?', current.merged_into);
  }
  return null;
}

/** Levels 1 and 2: the lead whose main number this is, then leads that list it as another number. */
export function leadsForNumber(number: string): Pick<Match, 'status' | 'method' | 'lead_id' | 'candidates'> {
  const exact = get<any>('SELECT id, merged_into, deleted_at FROM leads WHERE phone = ?', number);
  if (exact && !exact.merged_into && !exact.deleted_at) return { status: 'matched', method: 'exact', lead_id: exact.id, candidates: [] };
  if (exact?.merged_into) {
    const target = mergedTarget(exact.merged_into);
    if (target) return { status: 'matched', method: 'merged_number', lead_id: target, candidates: [] };
  }
  const others = all<{ id: number }>(
    `SELECT DISTINCT l.id FROM lead_phones p JOIN leads l ON l.id = p.lead_id WHERE p.phone = ? AND l.deleted_at IS NULL ORDER BY l.id`, number,
  ).map((r) => r.id);
  if (others.length === 1) return { status: 'matched', method: 'alternate', lead_id: others[0], candidates: [] };
  if (others.length > 1) return { status: 'ambiguous', method: '', lead_id: null, candidates: others };
  return { status: 'unmatched', method: '', lead_id: null, candidates: [] };
}

/**
 * Which lead a call belongs to. The call the employee started from the CRM Call button always wins;
 * then the lead's own number; then its other numbers. Two leads at the same level is "ambiguous"
 * and is never attached without a person choosing.
 */
export function matchNumber(userId: number, type: string, startedAtIso: string, number: string | null | undefined, crmOnly = false): Match {
  const n = normaliseCallNumber(number);
  if (type === 'outgoing') {
    const hit = matchPhoneCall(userId, startedAtIso, n.usable ? n.number : null);
    if (hit) return { ...NO_MATCH, status: 'matched', method: 'crm_call', lead_id: hit.lead_id, call_id: hit.call_id };
  }
  if (crmOnly) return NO_MATCH;
  if (!n.usable) return { ...NO_MATCH, contact_kind: n.hidden ? 'hidden' : '' };
  const found = leadsForNumber(n.number);
  if (found.status !== 'unmatched') return { ...NO_MATCH, ...found };
  if (isIgnored(n.number)) return { ...NO_MATCH, contact_kind: 'ignored' };
  const known = knownContacts();
  if (known.partners.has(n.number)) return { ...NO_MATCH, contact_kind: 'partner', contact_label: known.partners.get(n.number)! };
  if (known.staff.has(n.number)) return { ...NO_MATCH, contact_kind: 'staff', contact_label: known.staff.get(n.number)! };
  return NO_MATCH;
}

// ---------- Who can see whose calls ----------
/** Null means every employee. Otherwise this person and everyone below them. */
export function callScope(user: SessionUser): number[] | null {
  if (user.role === 'admin') return null;
  const scope = user.data_scope || DEFAULT_SCOPE[user.role as Role] || 'own';
  if (scope === 'all') return null;
  return [user.id, ...teamOf(user.id)];
}
export function inCallScope(user: SessionUser, employeeId: number | null) {
  const scope = callScope(user);
  return scope === null || (employeeId !== null && scope.includes(employeeId));
}
/** SQL for "this employee column is one I may see". */
export function callScopeSql(user: SessionUser, column: string): { sql: string; params: number[] } {
  const scope = callScope(user);
  if (scope === null) return { sql: '1 = 1', params: [] };
  return { sql: `${column} IN (${scope.map(() => '?').join(',')})`, params: scope };
}

// ---------- Storing calls ----------
export interface DeviceRef { id: number; user_id: number; phone_uid: string }
/** The oldest call the server accepts from a phone, whatever look-back the phone claims to use. */
export const MAX_CALL_AGE_DAYS = 90;
export interface CallIn {
  started_ms: number;
  type: 'outgoing' | 'incoming' | 'missed' | 'rejected' | 'unknown';
  duration_seconds: number;
  number?: string | null;
  log_id?: string;
  sim_id?: string;
  origin?: 'log' | 'recording';
}
export interface IngestResult {
  received: number; stored: number; duplicates: number; matched: number; ambiguous: number; unmatched: number; ignored: number;
  /** Rows that belong to a CRM Call-button call, counted the way version 1 of the phone app expects. */
  crm_matched: number;
  /** The stored row for each call sent, in order; null when the call was not kept. */
  rows: (any | null)[];
}

/** The employee who held this phone when the call started. Falls back to the signed-in employee. */
export function employeeFor(phoneUid: string, startedAt: string, fallbackUserId: number) {
  const row = get<{ user_id: number }>(
    `SELECT user_id FROM call_devices WHERE phone_uid = ? AND assigned_at IS NOT NULL AND assigned_at <= ? AND (released_at IS NULL OR released_at > ?)
     ORDER BY assigned_at DESC LIMIT 1`,
    phoneUid, startedAt, startedAt,
  );
  return row?.user_id ?? fallbackUserId;
}

function callTitle(c: { type: string; answered: number; duration_seconds: number }) {
  if (c.type === 'missed') return 'Missed call';
  if (c.type === 'rejected') return 'Incoming call, rejected';
  if (c.type === 'incoming') return c.answered ? `Incoming call, ${callLength(c.duration_seconds)}` : 'Incoming call, not answered';
  if (c.type === 'outgoing') return c.answered ? `Outgoing call, ${callLength(c.duration_seconds)}` : 'Outgoing call, not answered';
  return 'Phone call';
}

/**
 * One line on the lead's timeline for a call that has no Call-button record. Never type "call":
 * that type means a saved call result and is what performance numbers count.
 */
function addTimeline(c: any) {
  if (!c.lead_id || c.call_id || c.type === 'unknown') return;
  if (c.answered) {
    logActivity(c.lead_id, 'phone_call', callTitle(c), 'From the company phone', c.user_id);
    markResponded(c.lead_id);
    // The timeline shows when the call happened, not when the phone got round to sending it.
    run(`UPDATE activities SET created_at = ? WHERE id = (SELECT MAX(id) FROM activities WHERE lead_id = ? AND type = 'phone_call')`, c.started_at, c.lead_id);
  } else {
    // Inserted directly, so a missed call does not reset the "lead has gone quiet" clock.
    run(`INSERT INTO activities(lead_id, type, title, body, actor_id, created_at) VALUES(?, 'phone_call', ?, 'From the company phone', ?, ?)`, c.lead_id, callTitle(c), c.user_id, c.started_at);
  }
}

const rowById = (id: number) => get<any>('SELECT * FROM phone_calls WHERE id = ?', id);

/** Moves a call's waiting recordings onto its lead. */
function fileRecordings(c: any) {
  const parked = all<{ id: number }>(`SELECT id FROM call_recordings_parked WHERE phone_call_id = ? AND purpose = 'review' AND deleted_at IS NULL ORDER BY id`, c.id);
  for (const p of parked) fileParked(p.id, c.lead_id, c.call_id ?? null, c.id);
  if (parked.length) run(`UPDATE phone_calls SET recording_status = 'uploaded' WHERE id = ?`, c.id);
  return parked.length;
}

/**
 * One Call-button record links to one phone call. When the employee redials inside the same
 * few minutes, both calls go on the lead, and the longer one carries the Call-button record.
 */
function claimCrmCall(c: any, callId: number): number | null {
  const holder = get<any>('SELECT * FROM phone_calls WHERE call_id = ? AND id != ?', callId, c.id);
  if (holder && holder.duration_seconds >= c.duration_seconds) return null;
  if (holder) {
    run('UPDATE phone_calls SET call_id = NULL WHERE id = ?', holder.id);
    run('UPDATE call_recordings SET call_id = NULL WHERE phone_call_id = ?', holder.id);
    addTimeline({ ...holder, call_id: null });
  }
  // A row made from a recording alone does not know the call's length until the file arrives.
  if (c.origin === 'log' || c.duration_seconds > 0) applyCallLog(callId, c.duration_seconds, c.duration_seconds > 0);
  return callId;
}

/**
 * When a missed or rejected call is matched to a lead and the admin's policy has
 * `auto_callback_task_on_missed` enabled, creates a callback task (if no open callback
 * task already exists on that lead) and notifies the assigned agent.
 */
function maybeCreateMissedCallbackTask(c: any) {
  if (!c?.lead_id || (c.type !== 'missed' && c.type !== 'rejected') || c.callback_task_id) return;
  const policy = syncPolicy();
  if (!policy.auto_callback_task_on_missed) return;
  // If an answered call already happened after this missed call, no callback task is needed.
  const returned = get(
    `SELECT 1 AS x FROM phone_calls WHERE deleted_at IS NULL AND answered = 1 AND lead_id = ? AND started_s > ? LIMIT 1`,
    c.lead_id, c.started_s,
  );
  if (returned) return;
  const lead = get<{ id: number; name: string; owner_id: number | null }>('SELECT id, name, owner_id FROM leads WHERE id = ? AND deleted_at IS NULL', c.lead_id);
  if (!lead) return;
  const ownerId = lead.owner_id ?? c.user_id;
  const existing = get<{ id: number }>(
    `SELECT id FROM tasks WHERE lead_id = ? AND completed_at IS NULL AND type IN ('Call', 'Call back') ORDER BY due_at LIMIT 1`,
    lead.id,
  );
  if (existing) {
    run('UPDATE phone_calls SET callback_task_id = ? WHERE id = ?', existing.id, c.id);
    return;
  }
  const due = minutesFromNow(30);
  const task = run(
    `INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, 'Call back', ?, ?)`,
    lead.id, ownerId, due, `Auto-created from missed call at ${c.started_at} UTC`,
  );
  run('UPDATE phone_calls SET callback_task_id = ? WHERE id = ?', task.id, c.id);
  notify(ownerId, 'Missed call: callback task created', `${lead.name} (${c.number || 'customer'}) called and was missed`, `/leads/${lead.id}`);
}

/** Writes a match onto a stored call and does what follows from it. Returns the fresh row. */
function applyMatch(c: any, m: Match, method?: string, by?: number | null) {
  const callId = m.status === 'matched' && m.call_id ? claimCrmCall(c, m.call_id) : null;
  run(
    `UPDATE phone_calls SET lead_id = ?, call_id = ?, match_status = ?, match_method = ?, match_candidates = ?, contact_kind = ?, contact_label = ?,
       matched_by = ?, matched_at = ? WHERE id = ?`,
    m.lead_id, callId, m.status, m.status === 'matched' ? method ?? m.method : '', JSON.stringify(m.candidates), m.contact_kind, m.contact_label,
    m.status === 'matched' ? by ?? null : null, m.status === 'matched' ? nowIso() : null, c.id,
  );
  const fresh = rowById(c.id);
  if (fresh.match_status === 'matched') {
    fileRecordings(fresh);
    addTimeline(fresh);
    maybeCreateMissedCallbackTask(fresh);
  }
  return rowById(c.id);
}

function ingestOne(device: DeviceRef, call: CallIn, policy: Policy): { row: any | null; outcome: 'stored' | 'duplicate' | 'ignored' } {
  if (!Number.isFinite(call.started_ms)) throw new HttpError(400, 'The call time is not valid.');
  // A time before 2000 or more than a day ahead comes from a phone whose clock was wrong when the call
  // was made. That one call is left out; refusing the whole list would stop the phone syncing for good.
  if (call.started_ms < 946684800000 || call.started_ms > Date.now() + 86_400_000) return { row: null, outcome: 'ignored' };
  // A call from long ago is left out too. An honest phone sends the admin's look-back (30 days at most) plus
  // whatever time it spent offline; nothing the phone says can write calls into last year's numbers.
  if (call.started_ms < Date.now() - MAX_CALL_AGE_DAYS * 86_400_000) return { row: null, outcome: 'ignored' };
  const startedS = Math.floor(call.started_ms / 1000);
  const startedAt = storedTime(startedS * 1000);
  const raw = String(call.number ?? '').trim().slice(0, 30);
  const n = normaliseCallNumber(raw);
  const duration = Math.max(0, Math.floor(call.duration_seconds || 0));
  const origin = call.origin ?? 'log';
  const answered = (call.type === 'incoming' || call.type === 'outgoing') && duration > 0 ? 1 : 0;
  const userId = employeeFor(device.phone_uid, startedAt, device.user_id);
  // Admins are never tracked: a call that falls to an admin is not stored at all.
  if (exemptUserId(userId)) return { row: null, outcome: 'ignored' };

  // The same call sent again. A call whose lead was erased keeps its row, with the number scrubbed.
  // Also the same person's call sent by a second app on the same handset (the separate Call Sync app and the one built
  // into the CRM app have different phone ids): same second, type, length and number cannot be two real calls.
  const same = get<any>(
    `SELECT * FROM phone_calls WHERE (phone_uid = ? OR user_id = ?) AND started_s = ? AND type = ? AND duration_seconds = ? AND (number_raw = ? OR number_raw LIKE 'erased%') LIMIT 1`,
    device.phone_uid, device.user_id, startedS, call.type, duration, raw,
  );
  if (same) return { row: same, outcome: 'duplicate' };

  // A recording reached us before the call list did: fill that row in instead of adding a second one.
  if (origin === 'log' && answered) {
    const early = get<any>(
      `SELECT * FROM phone_calls WHERE phone_uid = ? AND origin = 'recording' AND started_s BETWEEN ? AND ? AND (number = ? OR number = '')
       ORDER BY ABS(started_s - ?) LIMIT 1`,
      device.phone_uid, startedS - 180, startedS + 180, n.number, startedS,
    );
    if (early) {
      run(
        `UPDATE phone_calls SET origin = 'log', type = ?, answered = ?, number = ?, number_raw = ?, started_at = ?, started_s = ?, duration_seconds = ?, sim_id = ?, log_id = ?, user_id = ? WHERE id = ?`,
        call.type, answered, n.number, raw, startedAt, startedS, duration, (call.sim_id ?? '').slice(0, 16), (call.log_id ?? '').slice(0, 40), userId, early.id,
      );
      const row = rowById(early.id);
      if (row.match_method !== 'manual' && !row.dismissed_at) {
        const m = matchNumber(userId, call.type, new Date(startedS * 1000).toISOString(), raw, policy.scope === 'crm_only');
        if (row.match_status !== 'matched') applyMatch(row, m);
        else {
          if (m.method === 'crm_call' && m.lead_id === row.lead_id && !row.call_id) {
            const callId = claimCrmCall(row, m.call_id!);
            if (callId) {
              run(`UPDATE phone_calls SET call_id = ?, match_method = 'crm_call' WHERE id = ?`, callId, row.id);
              run('UPDATE call_recordings SET call_id = ? WHERE phone_call_id = ? AND call_id IS NULL', callId, row.id);
            }
          } else if (row.call_id) applyCallLog(row.call_id, duration, true);
          // The timeline line was held back until the call's direction was known.
          if (early.type === 'unknown') addTimeline(rowById(row.id));
        }
      }
      return { row: rowById(early.id), outcome: 'stored' };
    }
  }

  const m = matchNumber(userId, call.type, new Date(startedS * 1000).toISOString(), raw, policy.scope === 'crm_only');
  // "CRM calls only": a call that was not started from a lead's Call button is not kept at all.
  if (policy.scope === 'crm_only' && m.status !== 'matched') return { row: null, outcome: 'ignored' };
  const { id } = run(
    `INSERT INTO phone_calls(device_id, phone_uid, user_id, origin, type, answered, number, number_raw, started_at, started_s, duration_seconds, sim_id, log_id, contact_kind, contact_label)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    device.id, device.phone_uid, userId, origin, call.type, answered, n.number, raw, startedAt, startedS, duration,
    (call.sim_id ?? '').slice(0, 16), (call.log_id ?? '').slice(0, 40), m.contact_kind, m.contact_label,
  );
  const row = m.status === 'unmatched' ? rowById(id) : applyMatch(rowById(id), m);
  return { row, outcome: 'stored' };
}

/** Stores a batch from a phone's call list. Sending the same calls again changes nothing. */
export function ingestCalls(device: DeviceRef, calls: CallIn[]): IngestResult {
  const policy = syncPolicy();
  const out: IngestResult = { received: calls.length, stored: 0, duplicates: 0, matched: 0, ambiguous: 0, unmatched: 0, ignored: 0, crm_matched: 0, rows: [] };
  let newest = 0;
  tx(() => {
    for (const c of calls) {
      const { row, outcome } = ingestOne(device, c, policy);
      out.rows.push(row);
      // The resume point never runs ahead of the server's own clock.
      newest = Math.max(newest, Math.min(Math.floor(c.started_ms / 1000), Math.floor(Date.now() / 1000)));
      if (outcome === 'ignored' || !row) { out.ignored += 1; continue; }
      if (row.match_method === 'crm_call') out.crm_matched += 1;
      if (outcome === 'duplicate') { out.duplicates += 1; continue; }
      out.stored += 1;
      out[row.match_status as 'matched' | 'ambiguous' | 'unmatched'] += 1;
    }
    if (calls.some((c) => (c.origin ?? 'log') === 'log')) {
      run('UPDATE call_devices SET last_call_sync_at = ?, last_call_s = MAX(last_call_s, ?) WHERE id = ?', nowIso(), newest, device.id);
    }
  });
  if (out.stored) broadcast('leads');
  return out;
}

/**
 * Signs every phone of this employee out, for example when an admin resets their password.
 * The old token stops working at once; the employee signs in on the phone again with the new password.
 */
export function signOutPhones(userId: number) {
  const phones = all<{ id: number }>(`SELECT id FROM call_devices WHERE user_id = ? AND status = 'active'`, userId);
  for (const p of phones) {
    run(`UPDATE call_devices SET status = 'signed_out', released_at = COALESCE(released_at, ?), token_hash = ? WHERE id = ?`, nowIso(), `revoked-${randomBytes(24).toString('hex')}`, p.id);
  }
  return phones.length;
}

/** The newest call start the server has seen from this physical phone, so a reinstalled app knows where to resume. */
export const lastCallMs = (phoneUid: string) =>
  (get<{ s: number | null }>('SELECT MAX(last_call_s) s FROM call_devices WHERE phone_uid = ?', phoneUid)?.s ?? 0) * 1000;

// ---------- Tying a recording to a call ----------
export interface RecordingMeta {
  started_ms: number;
  duration_seconds?: number | null;
  number?: string | null;
  call?: { started_ms: number; type: 'outgoing' | 'incoming'; number?: string | null; duration_seconds: number; sim_id?: string; sim_slot?: string } | null;
}

/**
 * Finds, or in "all calls" mode creates, the call a recording file belongs to.
 * Null means the recording is not wanted: in "CRM calls only" mode it matched no Call-button call.
 */
export function resolveCallForRecording(device: DeviceRef, meta: RecordingMeta): any | null {
  const policy = syncPolicy();
  if (!Number.isFinite(meta.started_ms)) throw new HttpError(400, 'The call time is not valid.');
  // 1. The phone already paired the file with a row of its call list.
  if (meta.call) {
    const sent = ingestCalls(device, [{ ...meta.call, sim_id: meta.call.sim_id || meta.call.sim_slot || '', origin: 'log' }]);
    if (sent.rows[0]) return sent.rows[0];
    // "CRM calls only": the phone named the call this file belongs to, and that call was not started
    // from a lead's Call button. The file is not wanted, and it must never land on a Call-button call
    // that happened to be made a minute or two earlier or later.
    if (policy.scope === 'crm_only') return null;
  }
  // 2. The nearest answered call from this phone, within three minutes of the recording's start.
  // The number is the file's own, or else the number of the call the phone paired it with.
  const s = Math.floor(meta.started_ms / 1000);
  const number = meta.number || meta.call?.number || null;
  const n = normaliseCallNumber(number);
  const near = get<any>(
    `SELECT * FROM phone_calls WHERE phone_uid = ? AND (answered = 1 OR origin = 'recording') AND started_s BETWEEN ? AND ? ${n.number ? `AND (number = ? OR (origin = 'recording' AND number = ''))` : ''}
     ORDER BY ABS(started_s - ?) LIMIT 1`,
    ...[device.phone_uid, s - 180, s + 180, ...(n.number ? [n.number] : []), s],
  );
  if (near) {
    // A row made from an earlier check of this same file learns its length when the file's details arrive.
    if (near.origin === 'recording' && !near.duration_seconds && meta.duration_seconds) {
      try {
        run('UPDATE phone_calls SET duration_seconds = ? WHERE id = ?', Math.floor(meta.duration_seconds), near.id);
        if (near.call_id) applyCallLog(near.call_id, Math.floor(meta.duration_seconds), true);
      } catch { /* another row already holds that exact call; leave this one as it is */ }
      return rowById(near.id);
    }
    return near;
  }
  // 3 and 4. No call row yet: make one from the recording itself. In "CRM calls only" mode it is kept
  // only when it belongs to a Call-button call, which is exactly the version 1 rule.
  const made = ingestCalls(device, [{
    started_ms: s * 1000, type: policy.scope === 'crm_only' ? 'outgoing' : 'unknown', duration_seconds: meta.duration_seconds ?? 0,
    number, origin: 'recording',
  }]);
  return made.rows[0] ?? null;
}

// ---------- Later matches ----------
/** Matches waiting calls from this number now that a lead has it. Returns how many were attached. */
export function rematchNumber(number: string, method: 'late' | 'manual' = 'late', by: number | null = null, sinceDays = 0) {
  if (!number) return 0;
  const found = leadsForNumber(number);
  if (found.status === 'unmatched') return 0;
  const waiting = all<any>(
    `SELECT * FROM phone_calls WHERE number = ? AND match_status = 'unmatched' AND dismissed_at IS NULL AND deleted_at IS NULL ${sinceDays ? 'AND started_at >= ?' : ''} ORDER BY id`,
    ...[number, ...(sinceDays ? [minutesFromNow(-sinceDays * 1440)] : [])],
  );
  let attached = 0;
  for (const c of waiting) {
    const row = applyMatch(c, { ...NO_MATCH, ...found }, found.status === 'matched' ? method : undefined, by);
    if (row.match_status === 'matched') attached += 1;
  }
  return attached;
}

let lastRematch = 0;
/**
 * Covers leads created after the call: unmatched calls from the last 30 days whose number now
 * belongs to a lead are attached, and their waiting recordings are filed. At most once every 10 minutes.
 */
export function rematchUnmatched(force = false) {
  if (!force && Date.now() - lastRematch < 10 * 60_000) return 0;
  lastRematch = Date.now();
  const numbers = all<{ number: string }>(
    `SELECT DISTINCT pc.number FROM phone_calls pc
     WHERE pc.match_status = 'unmatched' AND pc.dismissed_at IS NULL AND pc.deleted_at IS NULL AND pc.number != '' AND pc.started_at >= ?
       AND (EXISTS (SELECT 1 FROM leads l WHERE l.phone = pc.number) OR EXISTS (SELECT 1 FROM lead_phones p WHERE p.phone = pc.number))`,
    minutesFromNow(-30 * 1440),
  );
  let attached = 0;
  tx(() => { for (const r of numbers) attached += rematchNumber(r.number, 'late', null, 30); });
  if (attached) broadcast('leads');
  return attached;
}

// ---------- What a person does in the review queue ----------
function scopedCall(user: SessionUser, id: number) {
  const c = rowById(id);
  if (!c || c.deleted_at || !inCallScope(user, c.user_id)) throw new HttpError(404, 'Call not found.');
  return c;
}

/** Takes a call's recordings and Call-button link with it when it moves to another lead. */
function moveToLead(c: any, leadId: number, by: number) {
  if (c.lead_id && c.lead_id !== leadId) {
    // AI results were written about the other lead, so they are removed; the recording can be analysed again.
    run('DELETE FROM call_ai WHERE recording_id IN (SELECT id FROM call_recordings WHERE phone_call_id = ?)', c.id);
    run('UPDATE call_recordings SET lead_id = ?, call_id = NULL WHERE phone_call_id = ?', leadId, c.id);
    run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', 'A call was moved to another lead', '', ?)`, c.lead_id, by);
  }
  run(
    `UPDATE phone_calls SET lead_id = ?, call_id = CASE WHEN lead_id = ? THEN call_id ELSE NULL END, match_status = 'matched', match_method = 'manual', match_candidates = '[]',
       contact_kind = '', contact_label = '', matched_by = ?, matched_at = ?, dismissed_at = NULL, dismissed_by = NULL, dismiss_reason = '' WHERE id = ?`,
    leadId, leadId, by, nowIso(), c.id,
  );
  const fresh = rowById(c.id);
  const moved = fileRecordings(fresh);
  if (c.lead_id !== leadId) addTimeline(fresh);
  return moved;
}

/**
 * A person says which lead a call belongs to. The lead must be one they can see and the call
 * must be by someone on their team. With `remember`, the number is saved on the lead and every
 * other waiting call from it follows.
 */
export function linkCall(user: SessionUser, phoneCallId: number, leadId: number, remember: boolean) {
  const c = scopedCall(user, phoneCallId);
  const lead = visibleLead(user, leadId);
  if (c.match_status === 'matched' && c.lead_id === lead.id) throw new HttpError(409, 'This call is already on that lead.');
  const was = c.match_status === 'matched' ? `lead ${c.lead_id}` : c.match_status;
  let moved = 0;
  let also = 0;
  let remembered = false;
  tx(() => {
    moved = moveToLead(c, lead.id, user.id);
    const n = normaliseCallNumber(c.number);
    if (remember && n.usable && n.number !== lead.phone) {
      run(`INSERT INTO lead_phones(lead_id, phone, source, created_by) VALUES(?, ?, 'call_link', ?) ON CONFLICT(lead_id, phone) DO NOTHING`, lead.id, n.number, user.id);
      remembered = true;
      const others = all<any>(`SELECT * FROM phone_calls WHERE number = ? AND match_status = 'unmatched' AND dismissed_at IS NULL AND deleted_at IS NULL AND id != ?`, n.number, c.id);
      for (const o of others) { moved += moveToLead(o, lead.id, user.id); also += 1; }
    }
  });
  broadcast('leads');
  return { moved_recordings: moved, also_linked: also, detail: `lead ${lead.id}; was ${was}; remembered ${remembered ? 'yes' : 'no'}; ${also} more calls` };
}

/** Takes a call back off its lead. Its recordings wait in the review queue again. */
export function unlinkCall(user: SessionUser, phoneCallId: number) {
  const c = scopedCall(user, phoneCallId);
  if (c.match_status !== 'matched' || !c.lead_id) throw new HttpError(409, 'This call is not linked to a lead.');
  visibleLead(user, c.lead_id);
  tx(() => {
    const filed = all<{ id: number }>('SELECT id FROM call_recordings WHERE phone_call_id = ? AND deleted_at IS NULL', c.id);
    for (const r of filed) unfileRecording(r.id);
    run(
      `UPDATE phone_calls SET lead_id = NULL, call_id = NULL, match_status = 'unmatched', match_method = '', match_candidates = '[]', matched_by = NULL, matched_at = NULL,
         recording_status = CASE WHEN ? > 0 THEN 'parked' ELSE recording_status END WHERE id = ?`,
      filed.length, c.id,
    );
    run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'note', 'A call was taken off this lead', '', ?)`, c.lead_id, user.id);
  });
  broadcast('leads');
  return { detail: `was lead ${c.lead_id}` };
}

/** "Not a customer call." The call stays in the records but leaves the queue. */
export function dismissCall(user: SessionUser, phoneCallId: number, o: { reason: string; ignore_number: boolean; delete_recording: boolean }) {
  const c = scopedCall(user, phoneCallId);
  if (c.match_status === 'matched') throw new HttpError(409, 'Unlink this call from its lead first.');
  let ignored = false;
  let deleted = 0;
  tx(() => {
    run('UPDATE phone_calls SET dismissed_at = ?, dismissed_by = ?, dismiss_reason = ? WHERE id = ?', nowIso(), user.id, o.reason, c.id);
    const n = normaliseCallNumber(c.number);
    if (o.ignore_number && n.usable) {
      run('INSERT INTO call_ignored_numbers(phone, note, created_by) VALUES(?, ?, ?) ON CONFLICT(phone) DO NOTHING', n.number, o.reason, user.id);
      run(`UPDATE phone_calls SET contact_kind = 'ignored', contact_label = '' WHERE number = ? AND match_status = 'unmatched'`, n.number);
      ignored = true;
    }
    if (o.delete_recording) {
      for (const p of all<{ id: number }>('SELECT id FROM call_recordings_parked WHERE phone_call_id = ?', c.id)) { deleteParked(p.id); deleted += 1; }
    }
  });
  return { ignored, deleted_recordings: deleted, detail: `${o.reason}${ignored ? '; number ignored from now on' : ''}${deleted ? `; ${deleted} recordings deleted` : ''}` };
}

export function restoreCall(user: SessionUser, phoneCallId: number) {
  const c = scopedCall(user, phoneCallId);
  run(`UPDATE phone_calls SET dismissed_at = NULL, dismissed_by = NULL, dismiss_reason = '' WHERE id = ?`, c.id);
}

/** Taking a number off the ignore list puts its waiting calls back in the queue. */
export function unignoreNumber(phone: string) {
  const { changes } = run('DELETE FROM call_ignored_numbers WHERE phone = ?', phone);
  run(`UPDATE phone_calls SET contact_kind = '' WHERE number = ? AND contact_kind = 'ignored'`, phone);
  return changes > 0;
}

// ---------- Lead erase ----------
/**
 * Part of a personal-data erase: the lead's recordings and their files, AI results and other
 * numbers go, and the number is scrubbed from its calls. The call counts stay.
 */
export function eraseLeadCalls(leadId: number) {
  for (const r of all<{ id: number }>('SELECT id FROM call_recordings WHERE lead_id = ?', leadId)) deleteRecording(r.id);
  run('DELETE FROM call_ai_suggestions WHERE lead_id = ?', leadId);
  run('DELETE FROM call_ai WHERE lead_id = ?', leadId);
  run('DELETE FROM lead_phones WHERE lead_id = ?', leadId);
  for (const c of all<{ id: number }>('SELECT id FROM phone_calls WHERE lead_id = ?', leadId)) {
    // Two calls can share a second only in theory; the fallback keeps the unique rule satisfied either way.
    try {
      run(`UPDATE phone_calls SET number = '', number_raw = 'erased', note = '', tags = '[]', match_candidates = '[]' WHERE id = ?`, c.id);
    } catch {
      run(`UPDATE phone_calls SET number = '', number_raw = ?, note = '', tags = '[]', match_candidates = '[]' WHERE id = ?`, `erased-${c.id}`, c.id);
    }
  }
}
