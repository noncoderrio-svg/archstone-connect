import type { Request } from 'express';
import { all, get, run } from '../db.ts';

/**
 * Where a sign-in came from, in plain words, from the browser's description of itself:
 * "Website · Chrome on Windows" or "Android app · Android 14". Nothing else is kept.
 */
export function clientLabel(userAgent: string | undefined): string {
  const ua = userAgent ?? '';
  const androidVersion = /Android (\d+)/.exec(ua)?.[1];
  const os = androidVersion ? `Android ${androidVersion}` : /iPhone|iPad/.test(ua) ? 'iPhone' : /Windows/.test(ua) ? 'Windows'
    : /Mac OS X/.test(ua) ? 'Mac' : /Linux/.test(ua) ? 'Linux' : '';
  // The CRM's own Android app is a web view, which says "; wv)".
  if (/; wv\)/.test(ua) && /Android/.test(ua)) return `Android app · ${os || 'Android'}`;
  const browser = /Edg\//.test(ua) ? 'Edge' : /OPR\//.test(ua) ? 'Opera' : /Firefox\//.test(ua) ? 'Firefox'
    : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : '';
  return `Website · ${[browser, os].filter(Boolean).join(' on ') || 'unknown browser'}`;
}

/** Writes one sign-in event with the network address. userId is null when nobody was recognised. */
export function recordLogin(req: Request, action: string, userId: number | null, detail: string) {
  run(
    'INSERT INTO audit_log(actor_id, action, entity, entity_id, detail, ip) VALUES(?, ?, ?, ?, ?, ?)',
    userId, action, 'user', userId == null ? '' : String(userId), detail.slice(0, 300), req.ip ?? '',
  );
}

/**
 * Records that someone opened the CRM (the website or the Android app) while already signed in. Most people stay
 * signed in, so this is the real record of when they used it. At most once every 30 minutes per person and device.
 */
export function recordOpen(req: Request, userId: number) {
  const detail = clientLabel(req.get('user-agent'));
  const recent = get(
    `SELECT 1 AS x FROM audit_log WHERE action = 'auth.open' AND actor_id = ? AND detail = ? AND datetime(created_at) > datetime('now', '-30 minutes')`,
    userId, detail,
  );
  if (!recent) recordLogin(req, 'auth.open', userId, detail);
}

const SUCCESS = ['auth.login', 'callsync.login'];
const OPENED = ['auth.open'];
const FAILED = ['auth.failed', 'auth.2fa_failed', 'callsync.login_failed', 'callsync.login_refused'];
const SIGNOUT = ['auth.logout', 'callsync.logout'];
export const LOGIN_ACTIONS = [...SUCCESS, ...OPENED, ...FAILED, ...SIGNOUT];

/** The email typed in a failed attempt: the start of the detail, before " · ". */
const EMAIL_SQL = `lower(trim(CASE WHEN instr(a.detail, ' · ') > 0 THEN substr(a.detail, 1, instr(a.detail, ' · ') - 1) ELSE a.detail END))`;

/** Every sign-in event, joined to the person it belongs to (by id, or by the email typed when it failed). */
const BASE = `
  FROM audit_log a
  LEFT JOIN users u1 ON u1.id = a.actor_id
  LEFT JOIN users u2 ON a.actor_id IS NULL AND a.entity = 'user' AND a.entity_id != '' AND u2.id = CAST(a.entity_id AS INTEGER)
  LEFT JOIN users u3 ON a.action IN ('auth.failed', 'callsync.login_failed') AND lower(u3.email) = ${EMAIL_SQL}
  WHERE a.action IN (${LOGIN_ACTIONS.map(() => '?').join(', ')})`;

export interface LoginRow { id: number; at: string; user_id: number | null; name: string; role: string; result: string; kind: 'success' | 'open' | 'failed' | 'signout'; where: string; device: string; ip: string; typed_email: string }

function present(r: any): LoginRow {
  const parts = String(r.detail ?? '').split(' · ');
  const kind: LoginRow['kind'] = SUCCESS.includes(r.action) ? 'success' : OPENED.includes(r.action) ? 'open' : FAILED.includes(r.action) ? 'failed' : 'signout';
  const phoneApp = r.action.startsWith('callsync.');
  let result = kind === 'success' ? 'Signed in' : kind === 'open' ? 'Opened the CRM' : kind === 'signout' ? 'Signed out' : 'Wrong email or password';
  if (r.action === 'auth.2fa_failed') result = 'Wrong two-factor code';
  if (r.action === 'callsync.login_refused') result = `Refused: ${r.detail}`;
  let where = phoneApp ? 'Call Sync app' : 'Website or app';
  let device = '';
  let typed = '';
  if (r.action === 'auth.failed' || r.action === 'callsync.login_failed') {
    typed = parts[0] ?? '';
    if (parts.length >= 3) { where = parts[1]; device = parts.slice(2).join(' · '); }
  } else if (r.action === 'callsync.login') {
    device = r.detail ?? '';
  } else if (!phoneApp && parts.length >= 2) {
    where = parts[0];
    device = parts.slice(1).join(' · ');
  }
  return {
    id: r.id, at: r.created_at, user_id: r.user_id ?? null, name: r.name ?? '', role: r.role ?? '', result, kind, where, device, ip: r.ip ?? '', typed_email: r.user_id ? '' : typed,
  };
}

/** The newest sign-in events, at most 500, with optional filters. Admins only (checked by the route). */
export function loginHistory(q: { user?: number; kind?: string; from?: string; to?: string }) {
  const where: string[] = [];
  const params: (string | number)[] = [...LOGIN_ACTIONS];
  if (q.user) { where.push('COALESCE(u1.id, u2.id, u3.id) = ?'); params.push(q.user); }
  if (q.kind === 'success') where.push(`a.action IN (${SUCCESS.map((a) => `'${a}'`).join(', ')})`);
  if (q.kind === 'open') where.push(`a.action IN (${OPENED.map((a) => `'${a}'`).join(', ')})`);
  if (q.kind === 'failed') where.push(`a.action IN (${FAILED.map((a) => `'${a}'`).join(', ')})`);
  if (q.kind === 'signout') where.push(`a.action IN (${SIGNOUT.map((a) => `'${a}'`).join(', ')})`);
  if (q.from) { where.push('datetime(a.created_at) >= datetime(?)'); params.push(q.from); }
  if (q.to) { where.push('datetime(a.created_at) <= datetime(?)'); params.push(q.to); }
  const rows = all<any>(
    `SELECT a.id, a.action, a.detail, a.ip, a.created_at, COALESCE(u1.id, u2.id, u3.id) AS user_id,
       COALESCE(u1.name, u2.name, u3.name) AS name, COALESCE(u1.role, u2.role, u3.role) AS role
     ${BASE} ${where.length ? 'AND ' + where.join(' AND ') : ''} ORDER BY a.id DESC LIMIT 500`,
    ...params,
  ).map(present);

  // One line per person for the last 30 days: last sign-in, how many, and how many failed.
  const people = all<any>(
    `SELECT u.id, u.name, u.role, u.status,
       (SELECT MAX(a.created_at) ${BASE} AND COALESCE(u1.id, u2.id, u3.id) = u.id AND a.action IN ('auth.login', 'callsync.login')) AS last_login,
       (SELECT MAX(a.created_at) ${BASE} AND COALESCE(u1.id, u2.id, u3.id) = u.id AND a.action IN ('auth.login', 'callsync.login', 'auth.open')) AS last_active,
       (SELECT COUNT(*) ${BASE} AND COALESCE(u1.id, u2.id, u3.id) = u.id AND a.action IN ('auth.login', 'callsync.login') AND datetime(a.created_at) >= datetime('now', '-30 days')) AS logins_30d,
       (SELECT COUNT(*) ${BASE} AND COALESCE(u1.id, u2.id, u3.id) = u.id AND a.action IN (${FAILED.map((a) => `'${a}'`).join(', ')}) AND datetime(a.created_at) >= datetime('now', '-30 days')) AS failed_30d
     FROM users u ORDER BY u.status = 'active' DESC, u.name`,
    ...LOGIN_ACTIONS, ...LOGIN_ACTIONS, ...LOGIN_ACTIONS, ...LOGIN_ACTIONS,
  );
  return { rows, people };
}
