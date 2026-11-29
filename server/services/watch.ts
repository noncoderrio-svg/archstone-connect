// Unusual-activity alerts. Fixed rules (not guesses) look at the activity log once a minute, plus two direct
// hooks (opening leads, and a company phone losing a permission). A match becomes a flag that every admin is
// notified about and can mark reviewed. Nothing here blocks anyone: it only flags.
import { all, get, getSetting, nowIso, run, setSetting } from '../db.ts';
import { broadcast, notify } from './core.ts';

export type Severity = 'high' | 'medium' | 'low';

/** The rules an admin can switch and tune in Security alerts. */
export interface WatchRules {
  failed_logins: { on: boolean; limit: number; minutes: number };
  new_device: { on: boolean };
  odd_hours: { on: boolean; start: number; end: number };
  mass_view: { on: boolean; limit: number; minutes: number };
  bulk_export: { on: boolean; limit: number; minutes: number };
  recordings: { on: boolean; limit: number; minutes: number };
  mass_change: { on: boolean; limit: number; minutes: number };
  phone_tamper: { on: boolean };
  screen_capture: { on: boolean };
}

export const RULE_DEFAULTS: WatchRules = {
  failed_logins: { on: true, limit: 5, minutes: 15 },
  new_device: { on: true },
  odd_hours: { on: true, start: 23, end: 6 },
  mass_view: { on: true, limit: 100, minutes: 60 },
  bulk_export: { on: true, limit: 3, minutes: 60 },
  recordings: { on: true, limit: 20, minutes: 60 },
  mass_change: { on: true, limit: 30, minutes: 10 },
  phone_tamper: { on: true },
  screen_capture: { on: true },
};

/** Plain names, used on the screen and in notifications. */
export const RULE_LABELS: Record<keyof WatchRules, { title: string; severity: Severity }> = {
  failed_logins: { title: 'Many wrong passwords', severity: 'high' },
  new_device: { title: 'Sign-in from a new device', severity: 'medium' },
  odd_hours: { title: 'Activity at odd hours', severity: 'low' },
  mass_view: { title: 'Many leads opened quickly', severity: 'high' },
  bulk_export: { title: 'Bulk export or backup', severity: 'high' },
  recordings: { title: 'Many recordings played or downloaded', severity: 'medium' },
  mass_change: { title: 'Many leads or calls changed or deleted', severity: 'high' },
  phone_tamper: { title: 'Company phone tampered with', severity: 'medium' },
  screen_capture: { title: 'Screenshot or screen recording', severity: 'medium' },
};

export function watchRules(): WatchRules {
  const saved = getSetting<Partial<Record<keyof WatchRules, Record<string, unknown>>>>('activity_watch', {});
  const out = {} as WatchRules;
  for (const key of Object.keys(RULE_DEFAULTS) as (keyof WatchRules)[]) out[key] = { ...RULE_DEFAULTS[key], ...(saved[key] ?? {}) } as never;
  return out;
}

export const saveWatchRules = (rules: WatchRules) => setSetting('activity_watch', rules);

const DEDUPE_MINUTES = 60;

/**
 * Raises a flag and tells every active admin. The same rule for the same person within an hour adds to the
 * open flag (its count goes up) instead of a new alert, so a burst is one notification.
 */
export function raiseFlag(rule: keyof WatchRules, userId: number | null, detail: string, link = '/security') {
  const { title, severity } = RULE_LABELS[rule];
  const open = get<{ id: number }>(
    `SELECT id FROM activity_flags WHERE rule = ? AND COALESCE(user_id, 0) = ? AND reviewed_at IS NULL AND datetime(last_at) > datetime('now', ?)`,
    rule, userId ?? 0, `-${DEDUPE_MINUTES} minutes`,
  );
  if (open) {
    run('UPDATE activity_flags SET count = count + 1, last_at = ?, detail = ? WHERE id = ?', nowIso(), detail.slice(0, 400), open.id);
    broadcast('security');
    return { id: open.id, repeated: true };
  }
  const { id } = run(
    'INSERT INTO activity_flags(rule, severity, user_id, title, detail, link, last_at) VALUES(?, ?, ?, ?, ?, ?, ?)',
    rule, severity, userId, title, detail.slice(0, 400), link, nowIso(),
  );
  const who = userId ? get<{ name: string }>('SELECT name FROM users WHERE id = ?', userId)?.name ?? 'Someone' : 'Someone';
  for (const a of all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`)) {
    notify(a.id, `Security alert: ${title}`, `${who}: ${detail}`, '/security', { kind: 'security' });
  }
  broadcast('security');
  return { id: Number(id), repeated: false };
}

// ---------- Hooks that do not go through the activity log ----------

/** Lead opens are counted in memory (they are not logged): many in a short time can mean someone is copying the list. */
const opens = new Map<number, number[]>();
export function noteLeadOpen(userId: number) {
  const rule = watchRules().mass_view;
  if (!rule.on) return;
  const now = Date.now();
  const since = now - rule.minutes * 60_000;
  const list = (opens.get(userId) ?? []).filter((t) => t > since);
  list.push(now);
  opens.set(userId, list);
  if (list.length >= rule.limit) {
    raiseFlag('mass_view', userId, `${list.length} leads opened in ${rule.minutes} minutes. Opening a lead shows its phone number.`);
    opens.set(userId, []); // count afresh after a flag
  }
}

/** A company phone reported that the Call logs or recordings permission was taken away. */
export function notePhonePermissions(userId: number, device: string, before: Record<string, boolean>, after: Record<string, boolean>) {
  if (!watchRules().phone_tamper.on) return;
  const lost = [['call_log', 'Call logs'], ['audio', 'Music and audio (recordings)']].filter(([k]) => before[k] === true && after[k] === false).map(([, l]) => l);
  if (lost.length) raiseFlag('phone_tamper', userId, `${device}: permission removed: ${lost.join(', ')}. Calls or recordings stop syncing.`, '/calls?tab=phones');
}

// ---------- The once-a-minute look at the activity log ----------

const SUCCESS = ['auth.login', 'callsync.login'];
const OPENS = ['auth.open'];
const FAILED = ['auth.failed', 'auth.2fa_failed', 'callsync.login_failed'];
const EXPORTS = ['lead.export', 'report.export', 'call.export_xlsx', 'backup.download'];
const RECORDINGS = ['recording.play', 'recording.download', 'recording.play_parked', 'recording.download_parked'];
const CHANGES = ['lead.delete', 'lead.erase', 'lead.reassign', 'lead.merge', 'lead.do_not_contact', 'call.delete', 'calls.delete_bulk', 'calls.purge', 'calls.trash_empty'];

const istHour = (stored: string) => new Date(Date.parse(`${stored.replace(' ', 'T')}Z`) + 330 * 60000).getUTCHours();
const inWindow = (hour: number, start: number, end: number) => (start === end ? false : start < end ? hour >= start && hour < end : hour >= start || hour < end);
const emailOf = (detail: string) => detail.split(' · ')[0].trim().toLowerCase();

function countSince(actions: string[], actorId: number, minutes: number) {
  return get<{ n: number }>(
    `SELECT COUNT(*) n FROM audit_log WHERE actor_id = ? AND action IN (${actions.map(() => '?').join(', ')}) AND datetime(created_at) > datetime('now', ?)`,
    actorId, ...actions, `-${minutes} minutes`,
  )!.n;
}

/** Looks at everything logged since the last look. Called by the scheduler; safe to call often. */
export function scanActivity() {
  const maxId = get<{ id: number }>('SELECT COALESCE(MAX(id), 0) id FROM audit_log')!.id;
  const last = getSetting<number | null>('activity_watch_last_id', null);
  // The first time, start from now: old history is not turned into a wave of alerts.
  if (last === null) { setSetting('activity_watch_last_id', maxId); return 0; }
  if (maxId <= last) return 0;
  const rules = watchRules();
  const rows = all<any>('SELECT * FROM audit_log WHERE id > ? ORDER BY id LIMIT 2000', last);
  for (const r of rows) {
    const actor: number | null = r.actor_id ?? (r.entity === 'user' && r.entity_id ? Number(r.entity_id) : null);

    if (FAILED.includes(r.action) && rules.failed_logins.on) {
      const email = r.action === 'auth.2fa_failed' ? '' : emailOf(r.detail ?? '');
      const user = actor ?? (email ? get<{ id: number }>('SELECT id FROM users WHERE lower(email) = ?', email)?.id ?? null : null);
      const n = get<{ n: number }>(
        `SELECT COUNT(*) n FROM audit_log WHERE action IN (${FAILED.map(() => '?').join(', ')}) AND datetime(created_at) > datetime('now', ?)
           AND (${user ? 'actor_id = ? OR entity_id = ? OR ' : ''}lower(substr(detail, 1, ?)) = ?)`,
        ...FAILED, `-${rules.failed_logins.minutes} minutes`, ...(user ? [user, String(user)] : []), Math.max(email.length, 1), email || '\u0000',
      )!.n;
      if (n >= rules.failed_logins.limit) raiseFlag('failed_logins', user, `${n} failed sign-ins in ${rules.failed_logins.minutes} minutes${email ? ` for ${email}` : ''}, last from ${r.ip || 'an unknown address'}. Someone may be guessing the password.`);
    }

    if ((SUCCESS.includes(r.action) || OPENS.includes(r.action)) && actor) {
      if (rules.odd_hours.on && inWindow(istHour(r.created_at), rules.odd_hours.start, rules.odd_hours.end)) {
        const what = r.action === 'auth.open' ? 'Opened the CRM' : 'Signed in';
        raiseFlag('odd_hours', actor, `${what} at ${String(istHour(r.created_at)).padStart(2, '0')}:00 India time (${r.detail || 'device unknown'}).`);
      }
      if (rules.new_device.on && SUCCESS.includes(r.action) && r.detail) {
        const before = get<{ n: number }>(`SELECT COUNT(*) n FROM audit_log WHERE action = ? AND actor_id = ? AND id < ?`, r.action, actor, r.id)!.n;
        const seen = get(`SELECT 1 AS x FROM audit_log WHERE action = ? AND actor_id = ? AND detail = ? AND id < ?`, r.action, actor, r.detail, r.id);
        if (before > 0 && !seen) raiseFlag('new_device', actor, `First sign-in from ${r.detail}, address ${r.ip || 'unknown'}.`);
      }
    }

    if (EXPORTS.includes(r.action) && actor && rules.bulk_export.on) {
      const n = countSince(EXPORTS, actor, rules.bulk_export.minutes);
      if (n >= rules.bulk_export.limit) raiseFlag('bulk_export', actor, `${n} exports or backups in ${rules.bulk_export.minutes} minutes (latest: ${r.action}).`);
    }

    if (RECORDINGS.includes(r.action) && actor && rules.recordings.on) {
      const n = countSince(RECORDINGS, actor, rules.recordings.minutes);
      if (n >= rules.recordings.limit) raiseFlag('recordings', actor, `${n} recordings played or downloaded in ${rules.recordings.minutes} minutes.`, '/calls?tab=recordings');
    }

    if (CHANGES.includes(r.action) && actor && rules.mass_change.on) {
      const n = countSince(CHANGES, actor, rules.mass_change.minutes);
      if (n >= rules.mass_change.limit) raiseFlag('mass_change', actor, `${n} leads or calls deleted, reassigned or changed in ${rules.mass_change.minutes} minutes.`, '/settings?tab=Audit%20log');
    }

    if (r.action === 'callsync.logout' && actor && rules.phone_tamper.on) {
      raiseFlag('phone_tamper', actor, 'Signed out of the Call Sync app on a company phone. Calls stop syncing until someone signs in again.', '/calls?tab=phones');
    }
  }
  setSetting('activity_watch_last_id', rows.length ? rows[rows.length - 1].id : maxId);
  return rows.length;
}

// ---------- Reading flags ----------

export function listFlags(status: 'open' | 'reviewed' | 'all') {
  const where = status === 'open' ? 'f.reviewed_at IS NULL' : status === 'reviewed' ? 'f.reviewed_at IS NOT NULL' : '1 = 1';
  const rows = all<any>(
    `SELECT f.*, u.name AS user_name, u.role AS user_role, r.name AS reviewed_by_name
     FROM activity_flags f LEFT JOIN users u ON u.id = f.user_id LEFT JOIN users r ON r.id = f.reviewed_by
     WHERE ${where} ORDER BY f.reviewed_at IS NOT NULL, CASE f.severity WHEN 'high' THEN 0 WHEN 'medium' THEN 1 ELSE 2 END, f.last_at DESC LIMIT 300`,
  );
  const counts = get<{ open: number; high: number; medium: number; low: number; today: number }>(
    `SELECT SUM(reviewed_at IS NULL) open, SUM(reviewed_at IS NULL AND severity = 'high') high, SUM(reviewed_at IS NULL AND severity = 'medium') medium,
       SUM(reviewed_at IS NULL AND severity = 'low') low, SUM(date(created_at, '+330 minutes') = date('now', '+330 minutes')) today FROM activity_flags`,
  )!;
  return { rows, counts: { open: counts.open ?? 0, high: counts.high ?? 0, medium: counts.medium ?? 0, low: counts.low ?? 0, today: counts.today ?? 0 } };
}

export const openFlagCount = () => get<{ n: number }>('SELECT COUNT(*) n FROM activity_flags WHERE reviewed_at IS NULL')!.n;
