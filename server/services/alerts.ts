import { ALERT_DEFAULTS, type AlertKind } from '../../shared/domain.ts';
import { PRIORITY, PRIORITY_RANK, SPOKEN_KEYS, SPOKEN_PRIORITIES, spokenKeyFor, type SpokenKey, type SpokenPriority } from '../../shared/spokenAlerts.ts';
import { afterCommit, get, getSetting, run } from '../db.ts';
import { notify } from './core.ts';
import { sendToStaff } from './whatsapp.ts';
import { dutyStateOf, featureOn, offDutyNow } from './workplace.ts';

export type AlertRules = typeof ALERT_DEFAULTS;
/** Release E: spoken alerts for this person. Off unless `enabled` is exactly true; a kind not listed is on. */
export interface SpokenPrefs { enabled: boolean; kinds: Partial<Record<SpokenKey, boolean>> }
export interface AlertPrefs { push: Partial<Record<AlertKind, boolean>>; whatsapp: Partial<Record<AlertKind, boolean>>; spoken: SpokenPrefs }

export const alertRules = (): AlertRules => ({ ...ALERT_DEFAULTS, ...getSetting<Partial<AlertRules>>('alert_rules', {}) });

export const istHour = (at = Date.now()) => new Date(at + 5.5 * 3600000).getUTCHours();

/** Quiet hours may run past midnight, such as 21:00 to 08:00. */
export function isQuietNow(rules = alertRules(), hour = istHour()) {
  if (!rules.quiet_enabled || rules.quiet_start === rules.quiet_end) return false;
  return rules.quiet_start < rules.quiet_end
    ? hour >= rules.quiet_start && hour < rules.quiet_end
    : hour >= rules.quiet_start || hour < rules.quiet_end;
}

export function quietStatus() {
  const rules = alertRules();
  return { now: isQuietNow(rules), start: rules.quiet_start, end: rules.quiet_end };
}

function savedPrefs(userId: number): Record<string, any> {
  const row = get<{ alert_prefs: string }>('SELECT alert_prefs FROM users WHERE id = ?', userId);
  try {
    const saved = JSON.parse(row?.alert_prefs || '{}');
    return saved && typeof saved === 'object' && !Array.isArray(saved) ? saved : {};
  } catch { return {}; }
}

/** Only real spoken keys with a true/false value are kept. */
function spokenOf(raw: unknown): SpokenPrefs {
  const r = raw && typeof raw === 'object' ? raw as Record<string, any> : {};
  const kinds: Partial<Record<SpokenKey, boolean>> = {};
  for (const key of SPOKEN_KEYS) if (typeof r.kinds?.[key] === 'boolean') kinds[key] = r.kinds[key];
  return { enabled: r.enabled === true, kinds };
}

export function alertPrefs(userId: number): AlertPrefs {
  const saved = savedPrefs(userId);
  return { push: saved.push ?? {}, whatsapp: saved.whatsapp ?? {}, spoken: spokenOf(saved.spoken) };
}

/** Saves the branches given and keeps the others as stored (a save of phone choices never wipes spoken ones). */
export function saveAlertPrefs(userId: number, prefs: Partial<Omit<AlertPrefs, 'spoken'>> & { spoken?: { enabled: boolean; kinds?: SpokenPrefs['kinds'] } }) {
  const next = { ...savedPrefs(userId) };
  if (prefs.push) next.push = prefs.push;
  if (prefs.whatsapp) next.whatsapp = prefs.whatsapp;
  // Spoken kinds not sent keep what was saved.
  if (prefs.spoken) next.spoken = spokenOf({ enabled: prefs.spoken.enabled, kinds: prefs.spoken.kinds ?? spokenOf(next.spoken).kinds });
  run('UPDATE users SET alert_prefs = ? WHERE id = ?', JSON.stringify(next), userId);
}

// ---------- Spoken alerts (Release E) ----------
/** The clock spoken alerts read. Tests may replace `now` so nothing depends on the time of day. */
export const spokenClock = { now: () => Date.now() };

/** The company allows spoken alerts for this person (switch on, role allowed, not blocked). */
export function spokenAllowed(user: { id: number; role: string }, rules: AlertRules = alertRules()) {
  if (rules.spoken_enabled !== true) return false;
  const roles = Array.isArray(rules.spoken_roles) ? rules.spoken_roles : [];
  if (roles.length && !roles.includes(user.role)) return false;
  const blocked = Array.isArray(rules.spoken_blocked_users) ? rules.spoken_blocked_users : [];
  return !blocked.includes(user.id);
}

const minPriorityOf = (rules: AlertRules): SpokenPriority =>
  ((SPOKEN_PRIORITIES as readonly string[]).includes(rules.spoken_min_priority) ? rules.spoken_min_priority : 'normal');

/**
 * Whether this person's open CRM tab may read new alerts aloud right now: the company allows it, they switched it on,
 * it is not quiet hours, and (when the company says so) they are on duty.
 */
export function spokenState(user: { id: number; role: string }, at = spokenClock.now()) {
  const rules = alertRules();
  const prefs = alertPrefs(user.id).spoken;
  const offDuty = rules.spoken_respect_duty !== false && featureOn('duty') && dutyStateOf(user.id, at) !== 'on';
  const on = spokenAllowed(user, rules) && prefs.enabled === true && !isQuietNow(rules, istHour(at)) && !offDuty;
  return { on, min_priority: minPriorityOf(rules), kinds: prefs.kinds };
}

const SPOKEN_WINDOW_MS = 5 * 60000;
const storedMs = (t: string | null | undefined) => (t ? Date.parse(`${t.replace(' ', 'T')}Z`) : Number.NaN);

/**
 * The spoken key and priority for one notification row, or null when it is not to be spoken: read, older than five
 * minutes, no fixed sentence, a kind the person switched off, or below the lowest priority.
 */
export function spokenFor(
  n: { kind?: string | null; title?: string | null; read_at?: string | null; created_at?: string | null },
  s: { min_priority: SpokenPriority; kinds: Partial<Record<SpokenKey, boolean>> },
  at = spokenClock.now(),
): { spoken_key: SpokenKey; priority: SpokenPriority } | null {
  if (n.read_at) return null;
  const made = storedMs(n.created_at);
  if (!Number.isFinite(made) || at - made > SPOKEN_WINDOW_MS) return null;
  const key = spokenKeyFor({ kind: n.kind ?? '', title: n.title ?? '' });
  if (!key || s.kinds[key] === false) return null;
  const priority = PRIORITY[key];
  if (PRIORITY_RANK[priority] < PRIORITY_RANK[s.min_priority]) return null;
  return { spoken_key: key, priority };
}

const WHATSAPP_RULE: Partial<Record<AlertKind, keyof AlertRules>> = {
  new_lead: 'whatsapp_new_lead', followup: 'whatsapp_followup', overdue: 'whatsapp_overdue', team: 'whatsapp_overdue',
};

/**
 * The one way staff are alerted. The bell always records it. Phone alerts and
 * WhatsApp respect quiet hours, the company rules and each person's choices.
 */
export function alertUser(
  userId: number | null | undefined, kind: AlertKind, title: string, body: string, link: string,
  whatsapp?: { template: string; vars: Record<string, string> },
) {
  if (!userId) return;
  const rules = alertRules();
  const prefs = alertPrefs(userId);
  const quiet = isQuietNow(rules) || offDutyNow(userId); // Off duty: the bell only, never a phone alert on a day off.
  notify(userId, title, body, link, { kind, push: !quiet && prefs.push[kind] !== false });

  const rule = WHATSAPP_RULE[kind];
  if (!whatsapp || quiet || !rule || !rules[rule] || prefs.whatsapp[kind] === false) return;
  const phone = get<{ phone: string | null }>('SELECT phone FROM users WHERE id = ?', userId)?.phone;
  // Sent after the transaction commits, like the phone push: a rolled-back change sends nothing.
  if (phone) afterCommit(() => void sendToStaff(phone, whatsapp.template, whatsapp.vars).catch(() => undefined));
}
