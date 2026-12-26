import { createHash, randomUUID } from 'node:crypto';
import { rmSync } from 'node:fs';
import { join } from 'node:path';
import { Router, type Request } from 'express';
import { z } from 'zod';
import { soundTypeFor } from '../../shared/sounds.ts';
import { SPOKEN_PRIORITIES } from '../../shared/spokenAlerts.ts';
import { ALERT_DEFAULTS, ROLES, SOURCES, isManager } from '../../shared/domain.ts';
import {
  assertNotLocked, clearFailures, createSession, destroySession, destroyUserSessions, generatePassword, hashPassword,
  HttpError, adminNeedsTwoFactor, adminTwoFactorRequired, recordFailure, requirePermission, sessionRemembered, verifyPassword, type SessionUser,
} from '../auth.ts';
import { config, telephonyLive, whatsappLive } from '../config.ts';
import { all, db, get, getSetting, nowIso, run, setSetting, tx } from '../db.ts';
import { alertRules, quietStatus, spokenFor, spokenState } from '../services/alerts.ts';
import { writeBackup } from '../services/backup.ts';
import { connectionList, saveConnection } from '../services/connections.ts';
import { AI_CHOICES, aiChoice, pickAi } from '../services/aiChoice.ts';
import { featureOn, features } from '../services/workplace.ts';
import { dataDir } from '../services/secrets.ts';
import { audit, broadcast, subscribe } from '../services/core.ts';
import { BOOKING_PERSON_SQL, anyShared, ints, leadView, listedTaskSql, personSql, sharedSql, visitHostSql, workOn, workPeople, workSql } from '../services/sharedLeads.ts';
import { clientLabel, loginHistory, recordLogin, recordOpen } from '../services/logins.ts';
import { RULE_DEFAULTS, RULE_LABELS, listFlags, saveWatchRules, watchRules, type WatchRules } from '../services/watch.ts';
import { screenProtection } from '../services/screen.ts';
import { captureHistory, reportCapture } from '../services/captures.ts';
import {
  clearFcmAccount, clearFcmClient, fcmClient, fcmProject, fcmReady, lastPhoneSend, parseGoogleServices, phonesByPerson, saveFcmAccount, saveFcmClient,
} from '../services/fcm.ts';
import { pushToUser } from '../services/push.ts';
import { ADMIN_NOT_TRACKED, RECORDINGS_OFF, callSyncExempt, istDayStart, monitoringNotice, signOutPhones, storedTime, syncPolicy } from '../services/phoneCalls.ts';
import { assertManager, teamOf } from '../services/hierarchy.ts';
import { topTelecallers, visitPersonSql } from '../services/targets.ts';
import { clauseSql, enquiriesSql, leadFilters } from '../services/filters.ts';
import { inboxNumberSql } from './messaging.ts';
import { approvalsShownSql } from './sales.ts';
import { emailLive } from '../services/mail.ts';
import { REPORT_DEFAULTS, sendReportTo } from '../services/scheduler.ts';
import { decryptText, matchTotp } from '../services/secrets.ts';

export const publicAuth = Router();
export const admin = Router();

const passwordRule = z.string().min(10, 'Use at least 10 characters.').max(128);

/** Checks an authenticator code (each usable once) or a one-time recovery code. */
export function acceptSecondFactor(user: any, code: string) {
  if (/^\d{6}$/.test(code)) {
    const step = matchTotp(decryptText(user.totp_secret), code, user.totp_last_step);
    if (step === null) return false;
    run('UPDATE users SET totp_last_step = ? WHERE id = ?', step, user.id);
    return true;
  }
  const hash = createHash('sha256').update(code.toLowerCase()).digest('hex');
  const left: string[] = JSON.parse(user.recovery_codes);
  if (!left.includes(hash)) return false;
  run('UPDATE users SET recovery_codes = ? WHERE id = ?', JSON.stringify(left.filter((c) => c !== hash)), user.id);
  return true;
}

// ---------- Sign in ----------
publicAuth.post('/auth/login', async (req, res) => {
  const { email, password, code, remember } = z.object({
    email: z.string().trim().toLowerCase(),
    password: z.string().max(200),
    code: z.string().trim().max(20).optional(),
    remember: z.boolean().default(false),
  }).parse(req.body);
  const key = `${req.ip}|${email}`;
  assertNotLocked(key);
  // Staff may sign in with their email or their mobile number.
  const digits = email.replace(/\D/g, '').slice(-10);
  const user = get<any>(
    `SELECT id, password_hash, status, totp_enabled, totp_secret, totp_last_step, recovery_codes FROM users
     WHERE email = ? OR (? != '' AND length(phone) >= 10 AND substr(replace(replace(phone, ' ', ''), '-', ''), -10) = ?)`,
    email, digits.length === 10 && !email.includes('@') ? digits : '', digits,
  );
  const valid = user ? await verifyPassword(password, user.password_hash) : false;
  if (!user || !valid || user.status !== 'active') {
    recordFailure(key);
    recordLogin(req, 'auth.failed', null, `${email} · ${clientLabel(req.get('user-agent'))}`);
    throw new HttpError(401, 'Incorrect email or password.');
  }
  if (user.totp_enabled) {
    if (!code) return res.json({ needs_code: true });
    if (!acceptSecondFactor(user, code)) {
      recordFailure(key);
      recordLogin(req, 'auth.2fa_failed', user.id, clientLabel(req.get('user-agent')));
      throw new HttpError(401, 'That code is not correct.');
    }
  }
  clearFailures(key);
  createSession(res, user.id, req.ip ?? '', remember);
  run('UPDATE users SET last_login_at = ? WHERE id = ?', nowIso(), user.id);
  recordLogin(req, 'auth.login', user.id, clientLabel(req.get('user-agent')));
  res.json({ ok: true });
});

publicAuth.get('/meta', (_req, res) => {
  res.json({ demoMode: config.demoMode, whatsappLive: whatsappLive() });
});

// ---------- Session ----------
admin.get('/auth/me', (req, res) => {
  recordOpen(req, req.user.id); // "Opened the CRM" in Login history, at most once every 30 minutes per device
  res.json({
    user: req.user,
    demoMode: config.demoMode,
    whatsappLive: whatsappLive(),
    telephonyLive: telephonyLive(),
    aiEnabled: Boolean(config.gemini.key || config.anthropic.key),
    mustSetupTwoFactor: adminNeedsTwoFactor(req.user),
    features: features(),
    screen: screenProtection(),
    callSync: callSyncFor(req.user),
  });
});

/**
 * Whether call sync and recording upload apply to this person, so the Android app shows or hides its call-sync set-up.
 * Admins are never synced or recorded. A person on the policy's excluded list still has calls synced, but no recordings.
 */
export function callSyncFor(user: { id: number; role: string }) {
  const policy = syncPolicy();
  const exempt = callSyncExempt(user.role);
  const on = featureOn('calls');
  const applies = on && !exempt;
  const excluded = Array.isArray(policy.excluded_user_ids) && policy.excluded_user_ids.includes(user.id);
  return {
    applies,
    reason: exempt ? ADMIN_NOT_TRACKED : !on ? 'Call sync is switched off in Settings, Features.' : '',
    scope: policy.scope,
    recordings_enabled: policy.recordings_enabled !== false,
    recordings_for_me: applies && policy.recordings_enabled !== false && !excluded,
    recordings_reason: !applies ? '' : policy.recordings_enabled === false ? RECORDINGS_OFF : excluded ? 'You are excluded from call recording by company policy.' : '',
    notice: applies ? monitoringNotice(policy.scope) : '',
    policy_version: policy.version,
  };
}

// ---------- Security: screenshot protection (admin switches) ----------
admin.get('/security/screen', (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can see this.');
  res.json(screenProtection());
});

admin.put('/security/screen', (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can change this.');
  const before = screenProtection();
  const p = z.object({ block: z.boolean(), watermark: z.boolean(), alerts: z.boolean().optional() }).parse(req.body);
  const b = { block: p.block, watermark: p.watermark, alerts: p.alerts ?? before.alerts };
  setSetting('screen_protection', b);
  if (before.block !== b.block) audit(req, b.block ? 'security.screen_block_on' : 'security.screen_block_off', 'setting', 'screen_protection');
  if (before.watermark !== b.watermark) audit(req, b.watermark ? 'security.watermark_on' : 'security.watermark_off', 'setting', 'screen_protection');
  if (before.alerts !== b.alerts) audit(req, b.alerts ? 'security.capture_alerts_on' : 'security.capture_alerts_off', 'setting', 'screen_protection');
  broadcast('features'); // every open screen and app picks up the change at once
  res.json(b);
});

// The CRM Android app saw a screenshot or a screen recording of itself. Any signed-in person's app reports its own.
admin.post('/security/screen-capture', (req, res) => {
  const b = z.object({ kind: z.enum(['screenshot', 'recording']), screen: z.string().max(200).default('') }).parse(req.body);
  const [where, device = ''] = clientLabel(req.get('user-agent')).split(' · ');
  res.json(reportCapture(req, req.user, b.kind, where, device, b.screen));
});

// ---------- Security alerts: unusual-activity flags (admins only) ----------
const adminOnly = (req: Request) => { if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can see security alerts.'); };

admin.get('/security/flags', (req, res) => {
  adminOnly(req);
  const status = (['open', 'reviewed', 'all'] as const).find((s) => s === req.query.status) ?? 'open';
  res.json(listFlags(status));
});

admin.post('/security/flags/:id/review', (req, res) => {
  adminOnly(req);
  const { note } = z.object({ note: z.string().trim().max(300).default('') }).parse(req.body ?? {});
  const flag = get<{ id: number; reviewed_at: string | null }>('SELECT id, reviewed_at FROM activity_flags WHERE id = ?', Number(req.params.id));
  if (!flag) throw new HttpError(404, 'That alert was not found.');
  run('UPDATE activity_flags SET reviewed_at = COALESCE(reviewed_at, ?), reviewed_by = COALESCE(reviewed_by, ?), review_note = ? WHERE id = ?', nowIso(), req.user.id, note, flag.id);
  audit(req, 'security.flag_reviewed', 'activity_flag', flag.id, note);
  broadcast('security');
  res.json({ ok: true });
});

admin.post('/security/flags/review-all', (req, res) => {
  adminOnly(req);
  const { changes } = run('UPDATE activity_flags SET reviewed_at = ?, reviewed_by = ? WHERE reviewed_at IS NULL', nowIso(), req.user.id);
  audit(req, 'security.flags_reviewed_all', 'activity_flag', '', `${changes} alerts`);
  broadcast('security');
  res.json({ reviewed: changes });
});

admin.get('/security/rules', (req, res) => {
  adminOnly(req);
  res.json({ rules: watchRules(), labels: RULE_LABELS, defaults: RULE_DEFAULTS });
});

const ruleBody = z.object({
  failed_logins: z.object({ on: z.boolean(), limit: z.number().int().min(2).max(100), minutes: z.number().int().min(1).max(1440) }),
  new_device: z.object({ on: z.boolean() }),
  odd_hours: z.object({ on: z.boolean(), start: z.number().int().min(0).max(23), end: z.number().int().min(0).max(23) }),
  mass_view: z.object({ on: z.boolean(), limit: z.number().int().min(5).max(5000), minutes: z.number().int().min(1).max(1440) }),
  bulk_export: z.object({ on: z.boolean(), limit: z.number().int().min(1).max(100), minutes: z.number().int().min(1).max(1440) }),
  recordings: z.object({ on: z.boolean(), limit: z.number().int().min(2).max(1000), minutes: z.number().int().min(1).max(1440) }),
  mass_change: z.object({ on: z.boolean(), limit: z.number().int().min(2).max(1000), minutes: z.number().int().min(1).max(1440) }),
  phone_tamper: z.object({ on: z.boolean() }),
  screen_capture: z.object({ on: z.boolean() }),
});

admin.put('/security/rules', (req, res) => {
  adminOnly(req);
  const rules = ruleBody.parse(req.body) as WatchRules;
  saveWatchRules(rules);
  audit(req, 'security.rules_changed', 'setting', 'activity_watch', JSON.stringify(rules).slice(0, 280));
  res.json({ rules: watchRules() });
});

admin.get('/security/captures', (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can see screenshot reports.');
  res.json({ rows: captureHistory() });
});

// ---------- Security: everyone's sign-in history (admin only; passwords are never stored or shown) ----------
admin.get('/security/logins', (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can see sign-in history.');
  const q = req.query as Record<string, string | undefined>;
  res.json(loginHistory({ user: Number(q.user) || undefined, kind: q.kind, from: q.from, to: q.to }));
});

// ---------- Security: whether admins must use two-factor login ----------
admin.get('/security/admin-2fa', (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can see this.');
  res.json({ required: adminTwoFactorRequired(), demo: config.demoMode });
});

/**
 * Switches the "admins must use two-factor login" rule on or off. Only an admin, and only after their own
 * password (and their own code, if they use two-factor) is checked again. Every change is in the audit log.
 */
admin.put('/security/admin-2fa', async (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can change this.');
  const b = z.object({
    required: z.boolean(), password: z.string().max(200), code: z.string().trim().max(20).optional(),
    /** When making it optional: also turn off two-factor on this admin's own account, in the same step. */
    also_mine: z.boolean().optional(),
  }).parse(req.body);
  const key = `admin-2fa|${req.user.id}`;
  assertNotLocked(key);
  const u = get<any>('SELECT id, password_hash, totp_enabled, totp_secret, totp_last_step, recovery_codes FROM users WHERE id = ?', req.user.id)!;
  if (!(await verifyPassword(b.password, u.password_hash))) {
    recordFailure(key);
    throw new HttpError(400, 'Your password is not correct.');
  }
  if (u.totp_enabled) {
    if (!b.code) throw new HttpError(400, 'Enter the code from your authenticator app.');
    if (!acceptSecondFactor(u, b.code)) {
      recordFailure(key);
      throw new HttpError(400, 'That code is not correct.');
    }
  }
  clearFailures(key);
  const before = adminTwoFactorRequired();
  setSetting('admin_2fa_required', b.required);
  if (before !== b.required) {
    audit(req, b.required ? 'security.admin_2fa_required_on' : 'security.admin_2fa_required_off', 'setting', 'admin_2fa_required');
  }
  let mineOff = false;
  if (!b.required && b.also_mine && u.totp_enabled) {
    run(`UPDATE users SET totp_enabled = 0, totp_secret = '', recovery_codes = '[]' WHERE id = ?`, req.user.id);
    audit(req, 'auth.2fa_disabled', 'user', req.user.id);
    mineOff = true;
  }
  res.json({ required: b.required, mine_off: mineOff });
});

admin.post('/auth/logout', (req, res) => {
  recordLogin(req, 'auth.logout', req.user.id, clientLabel(req.get('user-agent')));
  destroySession(req, res);
  res.json({ ok: true });
});

admin.post('/auth/password', async (req, res) => {
  const b = z.object({ current: z.string(), next: passwordRule }).parse(req.body);
  const user = get<any>('SELECT password_hash FROM users WHERE id = ?', req.user.id)!;
  if (!(await verifyPassword(b.current, user.password_hash))) throw new HttpError(400, 'Your current password is not correct.');
  if (b.current === b.next) throw new HttpError(400, 'Choose a different password.');
  run('UPDATE users SET password_hash = ?, must_change_password = 0 WHERE id = ?', await hashPassword(b.next), req.user.id);
  const remember = sessionRemembered(req);
  destroyUserSessions(req.user.id);
  createSession(res, req.user.id, req.ip ?? '', remember);
  // Every other sign-in made with the old password ends, the company phone's included.
  const phones = signOutPhones(req.user.id);
  audit(req, 'auth.password_changed', 'user', req.user.id, phones ? `${phones} company ${phones === 1 ? 'phone' : 'phones'} signed out` : '');
  res.json({ ok: true });
});

admin.get('/events', (req, res) => {
  res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
  res.write('retry: 5000\n\n');
  const unsubscribe = subscribe(req.user.id, res);
  const ping = setInterval(() => res.write(': ping\n\n'), 25000);
  req.on('close', () => {
    clearInterval(ping);
    unsubscribe();
  });
});

// ---------- Notifications ----------
admin.get('/notifications', (req, res) => {
  // Release E: spoken alerts. A row gets only a key from the shared dictionary, never words; none at all when off.
  const spoken = spokenState(req.user);
  res.json({
    notifications: all<any>('SELECT * FROM notifications WHERE user_id = ? ORDER BY id DESC LIMIT 30', req.user.id).map((n) => {
      const said = spoken.on ? spokenFor(n, spoken) : null;
      return { ...n, sound: soundTypeFor(n.kind ?? '', n.title ?? ''), ...(said ?? {}) };
    }),
    unread: get<{ n: number }>('SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND read_at IS NULL', req.user.id)!.n,
    spoken: { on: spoken.on, min_priority: spoken.min_priority },
  });
});

admin.post('/notifications/read', (req, res) => {
  run('UPDATE notifications SET read_at = ? WHERE user_id = ? AND read_at IS NULL', nowIso(), req.user.id);
  res.json({ ok: true });
});

// ---------- Dashboard ----------
function countsFor(req: Request) {
  const base = leadView(req.user);
  const { project, owner, source, created_from, created_to } = req.query;
  const filter = leadFilters({ project, owner, source, created_from, created_to }, { viewer: req.user });
  const scope = { from: `${base.from} l`, sql: base.sql + clauseSql(filter), params: [...base.params, ...filter.params] };
  // Lead counts are real enquiries only, like the Leads page they open: calling-list numbers (CP and old database)
  // are counted on the Campaign leads page. Calls, visits and bookings still count every lead.
  const enquiries = { sql: `${scope.sql} AND ${enquiriesSql(req.user)}`, params: scope.params };
  const count = (extra: string, ...p: (string | number)[]) =>
    get<{ n: number }>(`SELECT COUNT(*) n FROM ${scope.from} WHERE ${enquiries.sql} AND ${extra}`, ...enquiries.params, ...p)!.n;
  return { scope, enquiries, count };
}

// The office works on Indian days. Times are stored in UTC, so "today" and "this month" start at midnight
// India time, written as the matching UTC time. (Cutting by UTC date showed yesterday's leads as "new today"
// between midnight and 5:30 AM, while the leads list, which uses India time, showed none.)
const IST_MS = 330 * 60000;
const dayStart = () => istDayStart();
const monthStart = () => {
  const ist = new Date(Date.now() + IST_MS);
  return storedTime(Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), 1) - IST_MS);
};
/** The India date of a stored UTC time, in SQL. */
const istDate = (column: string) => `date(${column}, '+330 minutes')`;

/** Today's call leaderboard for every signed-in role (the Home card): names and call counts only. One company, so everyone is in scope. */
admin.get('/leaderboard/today', (req, res) => {
  const today = dayStart();
  const rows = all<{ id: number; name: string; calls_today: number }>(
    `SELECT u.id, u.name,
       (SELECT COUNT(*) FROM activities a WHERE a.actor_id = u.id AND a.type = 'call' AND a.created_at >= ?) AS calls_today
     FROM users u WHERE u.role IN ('closing_manager','telecaller') AND u.status = 'active'
     ORDER BY calls_today DESC, u.name ASC LIMIT 10`,
    today,
  );
  res.json({ rows });
});

admin.get('/dashboard', (req, res) => {
  const { scope, enquiries, count } = countsFor(req);
  const user = req.user;
  const today = dayStart();
  const month = monthStart();
  const now = nowIso();

  const activityCount = (type: string, extra = '') =>
    get<{ n: number }>(
      `SELECT COUNT(*) n FROM activities a JOIN ${scope.from} ON l.id = a.lead_id
       WHERE ${scope.sql} AND ${workSql(user, 'activities', 'a')} AND a.type = ? AND a.created_at >= ? ${extra}`,
      ...scope.params, type, today,
    )!.n;

  // A part switched off in Settings → Features gives the dashboard nothing to show for it.
  const visitsToday = !featureOn('visits') ? [] : all(
    `SELECT v.id, v.lead_id, v.scheduled_at, v.status, l.name AS lead_name, p.name AS project_name, ${visitHostSql(user, 'h', 'v')} AS host_name
     FROM site_visits v JOIN ${scope.from} ON l.id = v.lead_id JOIN projects p ON p.id = v.project_id LEFT JOIN users h ON h.id = v.host_id
     WHERE ${scope.sql} AND ${workSql(user, 'site_visits', 'v')} AND ${istDate('v.scheduled_at')} = date('now', '+330 minutes') ORDER BY v.scheduled_at`,
    ...scope.params,
  );

  // On a shared lead the heat is the person's own.
  const ownHeat = !anyShared() ? 'l.temperature'
    : `CASE WHEN ${sharedSql('l.id')} THEN (SELECT mp.temperature FROM lead_members mp WHERE mp.lead_id = l.id AND mp.user_id = t.owner_id) ELSE l.temperature END`;
  const myTasks = all(
    `SELECT t.id, t.lead_id, t.type, t.due_at, t.notes, l.name AS lead_name, ${ownHeat} AS temperature FROM tasks t JOIN leads l ON l.id = t.lead_id
     WHERE t.owner_id = ? AND t.completed_at IS NULL AND l.deleted_at IS NULL AND ${listedTaskSql(user, 't')} ORDER BY t.due_at LIMIT 12`,
    user.id,
  );

  const queue = ['telecaller', 'closing_manager'].includes(user.role)
    ? all(
        `SELECT l.id, l.name, l.source, l.stage, l.temperature, l.created_at, p.name AS project_name FROM ${scope.from} LEFT JOIN projects p ON p.id = l.project_id
         WHERE ${scope.sql} AND COALESCE(l.part_status, 'active') = 'active' AND l.owner_id = ? AND l.stage IN ('Not Contacted','Contacted','Qualified')
         ORDER BY l.first_response_at IS NOT NULL, l.score DESC, l.created_at DESC LIMIT 10`,
        ...scope.params, user.id,
      )
    : [];

  const funnel = ['Not Contacted', 'Contacted', 'Qualified', 'Site Visit Scheduled', 'Site Visit Done', 'Working Deal', 'Booked'].map((stage) => ({
    stage,
    count: count('l.stage = ?', stage),
  }));

  const bySource = all(
    `SELECT l.source AS label, COUNT(*) AS value FROM ${scope.from} WHERE ${enquiries.sql} GROUP BY l.source ORDER BY value DESC LIMIT 7`,
    ...enquiries.params,
  );

  const reports = user.role === 'admin' ? [] : teamOf(user.id);
  const teamFilter = reports.length || ['sourcing_manager', 'closing_manager'].includes(user.role) ? `AND u.id IN (${[user.id, ...reports].map(Number).join(',')})` : '';
  // Each person's own numbers. A shared lead counts for everyone on it, by their own part, so a colleague's work never moves a number here.
  // Only for people whose work the viewer may see: anyone else's totals leave shared leads out.
  const some = anyShared();
  const seen = (lead: string, person: string) => (some ? `AND ${workOn(user, lead, person)}` : '');
  const heldShared = !some ? '' : `+ (SELECT COUNT(*) FROM lead_members mp JOIN leads l ON l.id = mp.lead_id WHERE mp.user_id = u.id AND mp.status != 'removed' AND l.deleted_at IS NULL ${seen('mp.lead_id', 'mp.user_id')}
      ${featureOn('dialer') ? `AND (l.call_list_id IS NULL OR l.enquired_at IS NOT NULL OR mp.temperature = 'Hot'
        OR mp.stage IN ('Qualified','Site Visit Scheduled','Site Visit Done','Working Deal','Booked'))` : ''})`;
  const leaderboard = isManager(user.role)
    ? all(
        `SELECT u.id, u.name, u.role,
           (SELECT COUNT(*) FROM leads l WHERE l.owner_id = u.id AND l.deleted_at IS NULL AND ${enquiriesSql()} ${some ? `AND NOT ${sharedSql('l.id')}` : ''}) ${heldShared} AS leads,
           (SELECT COUNT(*) FROM activities a WHERE a.actor_id = u.id AND a.type = 'call' AND a.created_at >= ? ${seen('a.lead_id', 'a.actor_id')}) AS calls_today,
           (SELECT COUNT(*) FROM site_visits v JOIN leads l ON l.id = v.lead_id
              WHERE ${visitPersonSql()} = u.id AND l.deleted_at IS NULL AND v.status IN ('Checked In','Completed') AND v.scheduled_at >= ? ${seen('v.lead_id', visitPersonSql())}) AS visits_month,
           (SELECT COUNT(*) FROM bookings b JOIN leads l ON l.id = b.lead_id
              WHERE ${BOOKING_PERSON_SQL} = u.id AND l.deleted_at IS NULL AND b.status = 'active' AND b.created_at >= ? ${seen('b.lead_id', BOOKING_PERSON_SQL)}) AS booked_month
         FROM users u WHERE u.role IN ('closing_manager','telecaller') AND u.status = 'active' ${teamFilter}
         ORDER BY booked_month DESC, visits_month DESC, calls_today DESC LIMIT 8`,
        today, month, month,
      )
    : [];

  // "Booked this month" and its revenue are the active bookings made this month: the list the tiles open.
  // (A lead's updated_at moves with every call or note, and direct bookings have no approval, so neither
  // "Booked leads updated this month" nor approved requests matched that list.)
  const bookedMonth = get<{ n: number; v: number }>(
    `SELECT COUNT(*) n, COALESCE(SUM(b.amount_lakhs), 0) v FROM bookings b JOIN ${scope.from} ON l.id = b.lead_id
     WHERE ${scope.sql} AND ${workSql(user, 'bookings', 'b')} AND b.status = 'active' AND b.created_at >= ?`,
    ...scope.params, month,
  )!;
  const revenue = isManager(user.role) ? bookedMonth.v : null;

  // Unread chats, counted the way the WhatsApp inbox lists them: its own-number limit, and the dashboard's
  // project and person (the inbox cannot filter by when a lead was created, so that date is not applied).
  const inboxBase = leadView(user);
  const inboxFilter = leadFilters({ project: req.query.project, owner: req.query.owner }, { viewer: user });
  const unread = get<{ n: number }>(
    `SELECT COUNT(*) n FROM ${inboxBase.from} l WHERE ${inboxBase.sql}${clauseSql(inboxFilter)} AND l.last_message_at IS NOT NULL AND l.unread_count > 0 ${inboxNumberSql(user)}`,
    ...inboxBase.params, ...inboxFilter.params,
  )!.n;
  const approvalsShown = approvalsShownSql(user);
  // Follow-ups lists only a person's own tasks unless they manage people.
  const ownTasks = isManager(user.role) ? '' : `AND t.owner_id = ${Number(user.id)}`;
  // Overdue follow-ups, counted the way the Follow-ups list shows them: by the task's owner (not the lead's),
  // the dashboard's project, and no lead-created date, because that list has no such filter.
  const taskFilter = leadFilters({ project: req.query.project }, { viewer: user });
  const taskOwner = Number(req.query.owner) || null;
  // Unassigned leads ignore the "Assigned to" choice: a lead cannot both belong to someone and to no one,
  // and the link opens every unassigned lead in the dashboard's project and dates.
  const { project, source, created_from, created_to } = req.query;
  const noOwnerFilter = leadFilters({ project, source, created_from, created_to, kind: 'enquiries' }, { viewer: user });
  const unassignedBase = leadView(user);

  // Admins see every telecaller; a Site Head sees results on their own projects.
  const topTele = user.role === 'admin' ? topTelecallers(null) : user.role === 'site_head' ? topTelecallers(user.project_ids) : null;

  // Admin only: the newest bookings, each with an erase button on the dashboard.
  const latestBookings = user.role === 'admin' && featureOn('bookings')
    ? all(
        `SELECT b.id, b.status, b.amount_lakhs, b.created_at, l.id AS lead_id, l.name AS lead_name, u.tower, u.number AS unit_number, p.name AS project_name
         FROM bookings b JOIN leads l ON l.id = b.lead_id JOIN units u ON u.id = b.unit_id JOIN projects p ON p.id = u.project_id
         ORDER BY b.id DESC LIMIT 6`,
      )
    : null;

  // The last 14 days, oldest first and ending today. Days are India days, the same way as dayStart().
  const istNow = new Date(Date.now() + IST_MS);
  const dayList = Array.from({ length: 14 }, (_, i) =>
    new Date(Date.UTC(istNow.getUTCFullYear(), istNow.getUTCMonth(), istNow.getUTCDate() - (13 - i))).toISOString().slice(0, 10));
  const since = istDayStart(-13);
  const perDay = (sql: string, ...p: (string | number)[]) => {
    const found = new Map(all<{ d: string; n: number }>(sql, ...scope.params, ...p).map((r) => [r.d, r.n]));
    return dayList.map((d) => found.get(d) ?? 0);
  };
  const trend = {
    leads: perDay(`SELECT ${istDate('l.created_at')} d, COUNT(*) n FROM ${scope.from} WHERE ${enquiries.sql} AND l.created_at >= ? GROUP BY d`, since),
    calls: perDay(
      `SELECT ${istDate('a.created_at')} d, COUNT(*) n FROM activities a JOIN ${scope.from} ON l.id = a.lead_id
       WHERE ${scope.sql} AND ${workSql(user, 'activities', 'a')} AND a.type = 'call' AND a.created_at >= ? ${!isManager(user.role) ? `AND a.actor_id = ${Number(user.id)}` : ''} GROUP BY d`,
      since,
    ),
    visits: perDay(
      `SELECT ${istDate('v.scheduled_at')} d, COUNT(*) n FROM site_visits v JOIN ${scope.from} ON l.id = v.lead_id
       WHERE ${scope.sql} AND ${workSql(user, 'site_visits', 'v')} AND v.status != 'Cancelled' AND v.scheduled_at >= ? GROUP BY d`,
      since,
    ),
    bookings: perDay(
      `SELECT ${istDate('b.created_at')} d, COUNT(*) n FROM bookings b JOIN ${scope.from} ON l.id = b.lead_id
       WHERE ${scope.sql} AND ${workSql(user, 'bookings', 'b')} AND b.status = 'active' AND b.created_at >= ? GROUP BY d`,
      since,
    ),
  };

  res.json({
    trend,
    top_telecallers: topTele,
    latest_bookings: latestBookings,
    stats: {
      totalLeads: count('1 = 1'),
      newToday: count('l.created_at >= ?', today),
      // Every Hot lead, as the leads list filtered to Hot shows them.
      hot: count(`l.temperature = 'Hot'`),
      awaitingResponse: count(`l.first_response_at IS NULL AND l.stage = 'Not Contacted'`),
      unassigned: get<{ n: number }>(
        `SELECT COUNT(*) n FROM ${unassignedBase.from} l WHERE ${unassignedBase.sql}${clauseSql(noOwnerFilter)} AND l.owner_id IS NULL`,
        ...unassignedBase.params, ...noOwnerFilter.params,
      )!.n,
      unread,
      callsToday: activityCount('call', !isManager(user.role) ? `AND a.actor_id = ${Number(user.id)}` : ''),
      bookedThisMonth: bookedMonth.n,
      overdueTasks: get<{ n: number }>(
        `SELECT COUNT(*) n FROM tasks t JOIN ${unassignedBase.from} l ON l.id = t.lead_id WHERE ${unassignedBase.sql}${clauseSql(taskFilter)} ${ownTasks}
         AND ${workSql(user, 'tasks', 't')} AND ${listedTaskSql(user, 't')}
         ${taskOwner ? 'AND t.owner_id = ?' : ''} AND t.completed_at IS NULL AND t.due_at < ?`,
        ...unassignedBase.params, ...taskFilter.params, ...(taskOwner ? [taskOwner] : []), now,
      )!.n,
      pendingApprovals: !featureOn('approvals') ? 0 : get<{ n: number }>(
        `SELECT COUNT(*) n FROM approvals a JOIN ${scope.from} ON l.id = a.lead_id WHERE ${scope.sql} AND ${workSql(user, 'approvals', 'a')} ${approvalsShown.sql} AND a.status = 'pending'`,
        ...scope.params, ...approvalsShown.params,
      )!.n,
      revenueLakhs: revenue,
    },
    funnel,
    bySource,
    channels: all(`SELECT CASE WHEN l.source IN ('99acres','MagicBricks','Housing.com') THEN 'Portals' WHEN l.source IN ('Manual','Walk-in','Referral','Channel Partner') THEN 'Manual and referrals' WHEN l.source = 'Sheet Upload' THEN 'Sheets' ELSE l.source END AS label, COUNT(*) AS value, SUM(l.created_at >= ?) AS today FROM ${scope.from} WHERE ${enquiries.sql} GROUP BY label ORDER BY value DESC`, today, ...enquiries.params),
    // Leads by the result of their last call, the same way the leads list filters by call result.
    callOutcomes: all(`SELECT l.last_disposition AS label, COUNT(*) AS value FROM ${scope.from} WHERE ${enquiries.sql} AND l.last_disposition != '' GROUP BY l.last_disposition ORDER BY value DESC LIMIT 6`, ...enquiries.params),
    visitsToday,
    myTasks,
    queue,
    leaderboard,
  });
});

admin.post('/ad-spend', requirePermission('campaign.create'), (req, res) => {
  const b = z.object({
    source: z.enum(SOURCES),
    campaign: z.string().trim().max(100).default(''),
    project_id: z.number().int().nullish(),
    spend_date: z.string().regex(/^\d{4}-\d{2}-\d{2}$/),
    amount_inr: z.number().positive(),
  }).parse(req.body);
  run('INSERT INTO ad_spend(source, campaign, project_id, spend_date, amount_inr, created_by) VALUES(?, ?, ?, ?, ?, ?)', b.source, b.campaign, b.project_id ?? null, b.spend_date, b.amount_inr, req.user.id);
  audit(req, 'adspend.add', 'ad_spend', '', `${b.source} ${b.amount_inr}`);
  res.status(201).json({ ok: true });
});

// ---------- Users ----------
const userBody = z.object({
  name: z.string().trim().min(2).max(100),
  email: z.email().transform((v) => v.toLowerCase()),
  phone: z.string().max(20).optional(),
  role: z.enum(ROLES),
  project_ids: z.array(z.number().int()).default([]),
  languages: z.array(z.enum(['en', 'hi', 'mr'])).default([]),
  team: z.string().trim().max(60).default(''),
  manager_id: z.number().int().nullish(),
});

const setProjects = (userId: number, ids: number[]) => {
  run('DELETE FROM user_projects WHERE user_id = ?', userId);
  for (const id of ids) run('INSERT INTO user_projects(user_id, project_id) VALUES(?, ?)', userId, id);
};

admin.get('/users', requirePermission('user.manage'), (_req, res) => {
  const users = all<any>(
    `SELECT u.id, u.name, u.email, u.phone, u.role, u.status, u.languages, u.team, u.last_login_at, u.created_at, u.manager_id, m.name AS manager_name
     FROM users u LEFT JOIN users m ON m.id = u.manager_id ORDER BY u.status, u.name`,
  );
  res.json({
    users: users.map((u) => ({
      ...u,
      languages: u.languages ? u.languages.split(',') : [],
      project_ids: all<any>('SELECT project_id FROM user_projects WHERE user_id = ?', u.id).map((p) => p.project_id),
    })),
  });
});

admin.post('/users', requirePermission('user.manage'), async (req, res) => {
  const b = userBody.parse(req.body);
  if (get('SELECT 1 AS x FROM users WHERE email = ?', b.email)) throw new HttpError(409, 'This email already has an account.');
  if (b.manager_id) assertManager(null, b.manager_id);
  const temporaryPassword = generatePassword();
  const hash = await hashPassword(temporaryPassword);
  const id = tx(() => {
    const r = run('INSERT INTO users(name, email, phone, role, password_hash, languages, team, manager_id) VALUES(?, ?, ?, ?, ?, ?, ?, ?)', b.name, b.email, b.phone ?? '', b.role, hash, b.languages.join(','), b.team, b.manager_id ?? null);
    setProjects(r.id, b.project_ids);
    return r.id;
  });
  audit(req, 'user.create', 'user', id, `${b.email} as ${b.role}`);
  res.status(201).json({ id, temporaryPassword });
});

admin.put('/users/:id', requirePermission('user.manage'), (req, res) => {
  const id = Number(req.params.id);
  const b = userBody.parse(req.body);
  if (id === req.user.id && b.role !== req.user.role) throw new HttpError(400, 'You cannot change your own role.');
  if (b.manager_id) assertManager(id, b.manager_id);
  tx(() => {
    run('UPDATE users SET name = ?, email = ?, phone = ?, role = ?, languages = ?, team = ? WHERE id = ?', b.name, b.email, b.phone ?? '', b.role, b.languages.join(','), b.team, id);
    if (b.manager_id !== undefined) run('UPDATE users SET manager_id = ? WHERE id = ?', b.manager_id, id);
    setProjects(id, b.project_ids);
  });
  destroyUserSessions(id);
  audit(req, 'user.update', 'user', id, `role ${b.role}`);
  res.json({ ok: true });
});

/** Moves everyone reporting to this person, for when a manager leaves or changes teams. */
admin.post('/users/:id/move-team', requirePermission('user.manage'), (req, res) => {
  const id = Number(req.params.id);
  const { manager_id: target } = z.object({ manager_id: z.number().int().nullable() }).parse(req.body);
  if (target) assertManager(id, target);
  const { changes } = run('UPDATE users SET manager_id = ? WHERE manager_id = ?', target, id);
  audit(req, 'user.move_team', 'user', id, `${changes} people to ${target ?? 'no manager'}`);
  res.json({ moved: changes });
});

admin.post('/users/:id/status', requirePermission('user.manage'), (req, res) => {
  const id = Number(req.params.id);
  const { status } = z.object({ status: z.enum(['active', 'paused']) }).parse(req.body);
  if (id === req.user.id) throw new HttpError(400, 'You cannot pause your own account.');
  run('UPDATE users SET status = ? WHERE id = ?', status, id);
  if (status === 'paused') destroyUserSessions(id);
  audit(req, `user.${status}`, 'user', id);
  res.json({ ok: true });
});

// An admin (or a manager with user.manage) gives someone a new password: generated, or typed by the admin.
admin.post('/users/:id/reset-password', requirePermission('user.manage'), async (req, res) => {
  const id = Number(req.params.id);
  const b = z.object({
    password: passwordRule.optional(),
    must_change: z.boolean().default(true),
  }).parse(req.body ?? {});
  const target = get<{ id: number; role: string; status: string }>('SELECT id, role, status FROM users WHERE id = ?', id);
  if (!target) throw new HttpError(404, 'That person was not found.');
  if (id === req.user.id) throw new HttpError(400, 'To change your own password, use Account, Password.');
  // Only an administrator may reset another administrator's password.
  if (target.role === 'admin' && req.user.role !== 'admin') throw new HttpError(403, "Only an administrator can reset an administrator's password.");
  const temporaryPassword = b.password ?? generatePassword();
  // A generated password is always temporary; a typed one is temporary unless the admin chose otherwise.
  const mustChange = b.password ? b.must_change : true;
  run('UPDATE users SET password_hash = ?, must_change_password = ? WHERE id = ?', await hashPassword(temporaryPassword), mustChange ? 1 : 0, id);
  destroyUserSessions(id);
  // The company phone is signed out too: its sign-in was made with the old password.
  const phones = signOutPhones(id);
  const detail = [b.password ? 'typed by admin' : 'generated', mustChange ? 'must change at next sign-in' : 'kept', phones ? `${phones} company ${phones === 1 ? 'phone' : 'phones'} signed out` : ''].filter(Boolean).join(', ');
  audit(req, 'user.reset_password', 'user', id, detail);
  res.json({ temporaryPassword, must_change: mustChange, generated: !b.password });
});

// ---------- Settings ----------
const settingKeys = {
  sla_minutes: 15,
  hold_hours: 24,
  discount_limit_percent: 2,
  business_hours: { start: 10, end: 19 },
  mask_phone_roles: [] as string[],
  record_calls: false,
  recording_retention_days: 0,
  payment_plan: [] as { label: string; percent: number }[],
  routing_mode: 'round_robin',
  inactive_alert_days: 3,
  auto_reassign_days: 0,
  drip_wait_days: 3,
  wa_daily_limit: 1000,
  wa_cost_per_message: null as number | null,
  report_schedule: REPORT_DEFAULTS,
  custom_stages: [] as string[],
  enforce_call_updates: true,
  alert_rules: ALERT_DEFAULTS,
};

admin.get('/settings', requirePermission('settings.manage'), (req, res) => {
  res.json({
    settings: { ...Object.fromEntries(Object.entries(settingKeys).map(([k, v]) => [k, getSetting(k, v)])), alert_rules: alertRules() },
    automations: all(
      `SELECT a.key, a.name, a.description, a.enabled, a.template_id, t.name AS template_name, t.status AS template_status
       FROM automations a LEFT JOIN wa_templates t ON t.id = a.template_id ORDER BY a.name`,
    ),
    integrations: connectionList(req.user.role === 'admin'),
    firebase: {
      connected: fcmReady(), project: fcmProject(), phones: phonesByPerson(), last: lastPhoneSend(), quiet: quietStatus(),
      app_connected: Boolean(fcmClient()), app_project: fcmClient()?.project_id ?? '',
    },
    wa_quality: getSetting('wa_quality', null),
    backup_last: getSetting('backup_last', ''),
    backup_download_last: getSetting('backup_download_last', ''),
    is_admin: req.user.role === 'admin',
    report_runs: all(
      `SELECT r.id, r.period, r.channel, r.status, r.created_at, u.name AS user_name FROM report_runs r JOIN users u ON u.id = r.user_id ORDER BY r.id DESC LIMIT 20`,
    ),
  });
});

admin.put('/connections/:key', requirePermission('settings.manage'), (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an administrator can change connection keys.');
  const b = z.object({
    values: z.record(z.string(), z.string().max(4000)).default({}),
    clear: z.array(z.string().max(40)).max(20).default([]),
  }).parse(req.body);
  const key = String(req.params.key);
  const changed = saveConnection(key, b.values, b.clear);
  if (changed.length) audit(req, 'connection.update', 'connection', key, changed.join(', '));
  res.json({ ok: true, changed });
});

// ---------- Which AI the CRM uses ----------
admin.get('/ai-provider', requirePermission('settings.manage'), (_req, res) => {
  res.json({ choice: aiChoice(), using: pickAi(), claude: Boolean(config.anthropic.key), gemini: Boolean(config.gemini.key) });
});

admin.put('/ai-provider', requirePermission('settings.manage'), (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an administrator can choose which AI the CRM uses.');
  const b = z.object({ choice: z.enum(AI_CHOICES) }).parse(req.body);
  setSetting('ai_provider', b.choice);
  audit(req, 'settings.ai_provider', 'settings', 'ai_provider', b.choice);
  res.json({ ok: true, choice: b.choice, using: pickAi() });
});

admin.put('/settings', requirePermission('settings.manage'), (req, res) => {
  const b = z.object({
    sla_minutes: z.number().int().min(1).max(1440),
    hold_hours: z.number().int().min(1).max(168),
    discount_limit_percent: z.number().min(0).max(50),
    business_hours: z.object({ start: z.number().int().min(0).max(23), end: z.number().int().min(1).max(24) }),
    mask_phone_roles: z.array(z.enum(ROLES)),
    record_calls: z.boolean(),
    recording_retention_days: z.number().int().min(0).max(3650).optional(),
    payment_plan: z.array(z.object({ label: z.string().trim().min(2).max(80), percent: z.number().positive().max(100) })).max(40),
    routing_mode: z.enum(['round_robin', 'workload']),
    inactive_alert_days: z.number().int().min(0).max(90),
    auto_reassign_days: z.number().int().min(0).max(90),
    drip_wait_days: z.number().int().min(1).max(30),
    wa_daily_limit: z.number().int().min(1).max(1000000),
    wa_cost_per_message: z.number().min(0).max(100).nullable(),
    report_schedule: z.object({ daily: z.boolean(), weekly: z.boolean(), hour: z.number().int().min(0).max(23), email: z.boolean(), whatsapp: z.boolean() }),
    custom_stages: z.array(z.string().trim().min(2).max(40)).max(10),
    enforce_call_updates: z.boolean(),
  }).parse(req.body);
  for (const [key, value] of Object.entries(b)) if (value !== undefined) setSetting(key, value);
  audit(req, 'settings.update', 'settings');
  res.json({ ok: true });
});

// ---------- Workflow rules ----------
const workflowBody = z.object({
  name: z.string().trim().min(3).max(80),
  enabled: z.boolean().default(true),
  trigger: z.enum(['lead_created', 'stage_changed', 'lead_idle']),
  conditions: z.object({
    source: z.string().max(40).optional(), project_id: z.number().int().optional(), temperature: z.enum(['Hot', 'Warm', 'Cold']).optional(),
    stage: z.string().max(40).optional(), days: z.number().int().min(1).max(365).optional(),
  }).default({}),
  action: z.enum(['create_task', 'add_label', 'assign_owner', 'notify_owner', 'send_template']),
  config: z.object({
    task_type: z.string().trim().max(30).optional(), after_minutes: z.number().int().min(0).max(43200).optional(), label: z.string().trim().max(40).optional(),
    user_id: z.number().int().optional(), text: z.string().trim().max(120).optional(), template_id: z.number().int().optional(),
  }).default({}),
}).superRefine((b, ctx) => {
  const missing = (b.action === 'add_label' && !b.config.label) || (b.action === 'assign_owner' && !b.config.user_id) || (b.action === 'send_template' && !b.config.template_id);
  if (missing) ctx.addIssue({ code: 'custom', message: 'Complete the action details.' });
  if (b.trigger === 'stage_changed' && !b.conditions.stage) ctx.addIssue({ code: 'custom', message: 'Choose which stage starts this rule.' });
  if (b.trigger === 'lead_idle' && !b.conditions.days) ctx.addIssue({ code: 'custom', message: 'Choose how many quiet days start this rule.' });
});

admin.get('/workflows', requirePermission('settings.manage'), (_req, res) => {
  res.json({ rules: all<any>('SELECT * FROM workflow_rules ORDER BY id DESC').map((r) => ({ ...r, conditions: JSON.parse(r.conditions), config: JSON.parse(r.config) })) });
});

admin.post('/workflows', requirePermission('settings.manage'), (req, res) => {
  const b = workflowBody.parse(req.body);
  const { id } = run('INSERT INTO workflow_rules(name, enabled, trigger, conditions, action, config, created_by) VALUES(?, ?, ?, ?, ?, ?, ?)',
    b.name, b.enabled ? 1 : 0, b.trigger, JSON.stringify(b.conditions), b.action, JSON.stringify(b.config), req.user.id);
  audit(req, 'workflow.create', 'workflow', String(id), b.name);
  res.status(201).json({ id });
});

admin.put('/workflows/:id', requirePermission('settings.manage'), (req, res) => {
  const b = workflowBody.parse(req.body);
  run('UPDATE workflow_rules SET name = ?, enabled = ?, trigger = ?, conditions = ?, action = ?, config = ? WHERE id = ?',
    b.name, b.enabled ? 1 : 0, b.trigger, JSON.stringify(b.conditions), b.action, JSON.stringify(b.config), Number(req.params.id));
  audit(req, 'workflow.update', 'workflow', String(req.params.id), b.name);
  res.json({ ok: true });
});

admin.delete('/workflows/:id', requirePermission('settings.manage'), (req, res) => {
  run('DELETE FROM workflow_rules WHERE id = ?', Number(req.params.id));
  audit(req, 'workflow.delete', 'workflow', String(req.params.id));
  res.json({ ok: true });
});

/** Holds the whole business, so only an administrator can take it, and must prove who they are. */
admin.post('/settings/backup', async (req, res) => {
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an administrator can download a backup.');
  const b = z.object({ password: z.string().min(1), passphrase: z.string().min(12, 'Use a passphrase of at least 12 characters.').max(200) }).parse(req.body);
  const user = get<{ password_hash: string }>('SELECT password_hash FROM users WHERE id = ?', req.user.id)!;
  if (!(await verifyPassword(b.password, user.password_hash))) throw new HttpError(400, 'Your password is not correct.');

  const folder = dataDir();
  const snapshot = join(folder, `.backup-${randomUUID()}.db`);
  db.exec(`VACUUM INTO '${snapshot.replace(/'/g, "''")}'`);
  res.setHeader('Content-Type', 'application/octet-stream');
  res.setHeader('Content-Disposition', `attachment; filename="archstone-connect-${nowIso().slice(0, 10)}.archstonebackup"`);
  res.setHeader('Cache-Control', 'no-store');
  try {
    await writeBackup(snapshot, folder, b.passphrase, res);
    setSetting('backup_download_last', nowIso());
    audit(req, 'backup.download', 'settings');
  } catch (e) {
    console.error('Backup failed:', (e as Error).message);
    res.destroy();
  } finally {
    rmSync(snapshot, { force: true });
  }
});

admin.put('/settings/alerts', requirePermission('settings.manage'), (req, res) => {
  const hour = z.number().int().min(0).max(23);
  const rules = z.object({
    reminder_minutes: z.number().int().min(0).max(1440),
    overdue_repeat_minutes: z.number().int().min(10).max(1440),
    overdue_max_alerts: z.number().int().min(0).max(10),
    escalate_after_minutes: z.number().int().min(0).max(10080),
    quiet_enabled: z.boolean(),
    quiet_start: hour,
    quiet_end: hour,
    morning_summary: z.boolean(),
    summary_hour: hour,
    whatsapp_new_lead: z.boolean(),
    whatsapp_followup: z.boolean(),
    whatsapp_overdue: z.boolean(),
    // Release E: spoken alerts. Optional, so an older screen that does not send them keeps what was saved.
    spoken_enabled: z.boolean().optional(),
    spoken_roles: z.array(z.enum(ROLES)).max(ROLES.length).optional(),
    spoken_blocked_users: z.array(z.number().int().positive()).max(1000).optional(),
    spoken_min_priority: z.enum(SPOKEN_PRIORITIES).optional(),
    spoken_respect_duty: z.boolean().optional(),
  }).parse(req.body);
  const current = alertRules();
  const spoken = {
    spoken_enabled: rules.spoken_enabled ?? current.spoken_enabled,
    spoken_roles: [...new Set(rules.spoken_roles ?? current.spoken_roles)],
    spoken_blocked_users: [...new Set(rules.spoken_blocked_users ?? current.spoken_blocked_users)],
    spoken_min_priority: rules.spoken_min_priority ?? current.spoken_min_priority,
    spoken_respect_duty: rules.spoken_respect_duty ?? current.spoken_respect_duty,
  };
  setSetting('alert_rules', { ...rules, ...spoken });
  audit(req, 'settings.alerts', 'settings', '', `spoken alerts ${spoken.spoken_enabled ? 'on' : 'off'}`);
  res.json({ ok: true });
});

admin.post('/settings/firebase', requirePermission('settings.manage'), (req, res) => {
  const file = z.object({
    type: z.literal('service_account', { error: 'Choose the Firebase service account file.' }),
    project_id: z.string().min(1).max(100),
    client_email: z.email(),
    private_key: z.string().min(100).max(8000),
  }).parse(req.body);
  try {
    saveFcmAccount(file);
  } catch (e) {
    throw new HttpError(400, (e as Error).message);
  }
  audit(req, 'settings.firebase_connected', 'settings');
  res.status(201).json({ ok: true, project: file.project_id });
});

admin.delete('/settings/firebase', requirePermission('settings.manage'), (req, res) => {
  clearFcmAccount();
  audit(req, 'settings.firebase_removed', 'settings');
  res.json({ ok: true });
});

admin.post('/settings/firebase-app', requirePermission('settings.manage'), (req, res) => {
  let client;
  try {
    client = parseGoogleServices(req.body);
  } catch (e) {
    throw new HttpError(400, (e as Error).message);
  }
  saveFcmClient(client);
  audit(req, 'settings.firebase_app_connected', 'settings');
  res.status(201).json({ ok: true, project: client.project_id });
});

admin.delete('/settings/firebase-app', requirePermission('settings.manage'), (req, res) => {
  clearFcmClient();
  audit(req, 'settings.firebase_app_removed', 'settings');
  res.json({ ok: true });
});

admin.post('/settings/firebase/test', requirePermission('settings.manage'), async (req, res) => {
  if (!fcmReady()) throw new HttpError(400, 'Connect Firebase first.');
  // Goes to every device of this admin: the Android app (Firebase) and the installed web app / browsers.
  const result = await pushToUser(req.user.id, 'Archstone Connect test', 'Phone notifications are working.', '/account');
  if (!result.devices && !result.web.devices) {
    throw new HttpError(400, 'No device has notifications on for you. Open My Account → Phone notifications → Turn on for this device, or sign in to the Android app on your phone.');
  }
  if (!result.sent && !result.web.sent) throw new HttpError(502, result.error || result.web.error || 'The notification could not be delivered.');
  res.json(result);
});

admin.post('/reports/send-now', requirePermission('settings.manage'), async (req, res) => {
  const { period } = z.object({ period: z.enum(['daily', 'weekly']) }).parse(req.body);
  const runs = await sendReportTo(req.user.id, period);
  audit(req, 'report.send_now', 'report', '', period);
  res.json({ ok: true, runs }); // each route's real result, so the screen can say when the email or WhatsApp failed
});

admin.put('/automations/:key', requirePermission('settings.manage'), (req, res) => {
  const b = z.object({ enabled: z.boolean(), template_id: z.number().int().nullish() }).parse(req.body);
  run('UPDATE automations SET enabled = ?, template_id = ? WHERE key = ?', b.enabled ? 1 : 0, b.template_id ?? null, String(req.params.key));
  audit(req, 'automation.update', 'automation', String(req.params.key), String(b.enabled));
  res.json({ ok: true });
});

/** Records that belong to a lead, by the name the audit log uses for them. */
const AUDIT_RECORDS: Record<string, string> = {
  document: 'documents x', approval: 'approvals x', visit: 'site_visits x', site_visit: 'site_visits x', booking: 'bookings x',
  payment: 'payments y JOIN bookings x ON x.id = y.booking_id', call_recording: 'call_recordings x', phone_call: 'phone_calls x', call_ai_suggestion: 'call_ai_suggestions x',
};

/**
 * What the audit log leaves out for anyone but an admin, as SQL, or '' when nothing is. Sharing itself is never mentioned, and a row
 * about a shared lead shows only when its actor is one of the viewer's own people. A deleted record cannot be traced to its lead any
 * more, so once leads are shared those rows are left out too. Rows of any other kind count as about a lead when their detail says "lead 26".
 */
function sharedAuditSql(user: SessionUser) {
  const people = workPeople(user);
  if (people === 'all') return '';
  const never = `a.action NOT IN ('settings.shared_leads','lead.share') AND a.action NOT LIKE 'lead.people%' AND a.action NOT LIKE 'lead.stop%'`;
  if (!anyShared()) return never;
  const records = Object.entries(AUDIT_RECORDS).map(([entity, from]) =>
    `WHEN a.entity = '${entity}' AND a.entity_id != '' THEN COALESCE((SELECT CASE WHEN x.lead_id IS NULL THEN 0 ELSE ${sharedSql('x.lead_id')} END
      FROM ${from} WHERE ${from.startsWith('payments') ? 'y' : 'x'}.id = CAST(a.entity_id AS INTEGER)), 1)`).join(' ');
  return `${never} AND (a.actor_id IN (${ints(people.users)}) OR NOT (CASE
    WHEN a.entity = 'lead' AND instr(a.entity_id, ',') = 0 THEN ${sharedSql('CAST(a.entity_id AS INTEGER)')}
    WHEN a.entity = 'lead' THEN EXISTS (SELECT 1 FROM lead_members mp WHERE ',' || a.entity_id || ',' LIKE '%,' || mp.lead_id || ',%')
    WHEN a.action = 'unit.customer' THEN EXISTS (SELECT 1 FROM lead_members mp WHERE ' ' || a.detail || ' ' LIKE '% ' || mp.lead_id || ' %')
    ${records}
    ELSE EXISTS (SELECT 1 FROM lead_members mp WHERE ' ' || replace(replace(replace(a.detail, ';', ' '), ',', ' '), ':', ' ') || ' ' LIKE '% lead ' || mp.lead_id || ' %') END))`;
}

admin.get('/audit', requirePermission('audit.view'), (req, res) => {
  const q = req.query as Record<string, string | undefined>;
  const where = ['1 = 1'];
  const params: (string | number)[] = [];
  if (q.q) { where.push('(a.action LIKE ? OR a.detail LIKE ?)'); params.push(`%${q.q}%`, `%${q.q}%`); }
  if (q.actor) { where.push('a.actor_id = ?'); params.push(q.actor); }
  if (q.group) { where.push('a.action LIKE ?'); params.push(`${q.group}.%`); }
  if (q.created_from) { where.push('datetime(a.created_at) >= datetime(?)'); params.push(q.created_from); }
  if (q.created_to) { where.push('datetime(a.created_at) <= datetime(?)'); params.push(q.created_to); }
  const hidden = sharedAuditSql(req.user);
  if (hidden) where.push(hidden);
  res.json({
    entries: all(
      `SELECT a.*, u.name AS actor FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id WHERE ${where.join(' AND ')} ORDER BY a.id DESC LIMIT 500`,
      ...params,
    ),
    groups: all<{ g: string }>(`SELECT DISTINCT substr(action, 1, instr(action, '.') - 1) AS g FROM audit_log a WHERE instr(action, '.') > 0${hidden ? ` AND ${hidden}` : ''} ORDER BY g`).map((r) => r.g),
  });
});

