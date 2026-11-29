import type { Request } from 'express';
import { all, get, run } from '../db.ts';
import { notify } from './core.ts';
import { screenProtection } from './screen.ts';
import { raiseFlag, watchRules } from './watch.ts';

export type CaptureKind = 'screenshot' | 'recording';
const ACTION: Record<CaptureKind, string> = { screenshot: 'security.screenshot', recording: 'security.screen_recording' };
const THROTTLE_SECONDS = 30;

/**
 * An Android app saw a screenshot (Android 14 and later) or a screen recording start (Android 15 and later).
 * When the admin's alert switch is on, it is recorded and every active admin is told who, where and when.
 * At most one alert per person and kind every 30 seconds, so a burst of screenshots is one alert.
 */
export function reportCapture(req: Request, user: { id: number; name: string }, kind: CaptureKind, where: string, device: string, screen: string) {
  if (!screenProtection().alerts) return { recorded: false, reason: 'alerts are switched off' };
  const action = ACTION[kind];
  const recent = get(
    `SELECT 1 AS x FROM audit_log WHERE actor_id = ? AND action = ? AND datetime(created_at) > datetime('now', ?)`,
    user.id, action, `-${THROTTLE_SECONDS} seconds`,
  );
  if (recent) return { recorded: false, reason: 'already reported a moment ago' };
  const detail = [where, device, screen].map((s) => s.replace(/ · /g, ' - ').trim().slice(0, 120)).join(' · ');
  run('INSERT INTO audit_log(actor_id, action, entity, entity_id, detail, ip) VALUES(?, ?, ?, ?, ?, ?)', user.id, action, 'user', String(user.id), detail, req.ip ?? '');
  const what = kind === 'screenshot' ? 'Took a screenshot' : 'Started a screen recording';
  // One flag in Security alerts, which also notifies every admin. With that rule off, a plain notification still goes out.
  const place = `${where}${device ? `, ${device}` : ''}${screen ? `, on ${screen}` : ''}`;
  if (watchRules().screen_capture.on) {
    raiseFlag('screen_capture', user.id, `${what}: ${place}.`);
  } else {
    for (const a of all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`)) {
      notify(a.id, `${user.name} ${what.toLowerCase()}`, `${place}.`, '/settings?tab=Security', { kind: 'security' });
    }
  }
  return { recorded: true };
}

export interface CaptureRow { id: number; at: string; user_id: number | null; name: string; role: string; kind: CaptureKind; where: string; device: string; screen: string; ip: string }

/** The newest 300 screenshot and recording reports. Admins only (checked by the route). */
export function captureHistory(): CaptureRow[] {
  return all<any>(
    `SELECT a.id, a.action, a.detail, a.ip, a.created_at, u.id AS user_id, u.name, u.role
     FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id
     WHERE a.action IN ('security.screenshot', 'security.screen_recording') ORDER BY a.id DESC LIMIT 300`,
  ).map((r) => {
    const [where = '', device = '', screen = ''] = String(r.detail ?? '').split(' · ');
    return {
      id: r.id, at: r.created_at, user_id: r.user_id ?? null, name: r.name ?? '', role: r.role ?? '',
      kind: r.action === 'security.screenshot' ? 'screenshot' : 'recording', where, device, screen, ip: r.ip ?? '',
    };
  });
}
