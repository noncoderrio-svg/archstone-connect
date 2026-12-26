import type { Request, Response } from 'express';
import { DEFAULT_SCOPE, isViewOnly, type Role } from '../../shared/domain.ts';
import type { SessionUser } from '../auth.ts';
import { HttpError } from '../auth.ts';
import { afterCommit, get, getSetting, run } from '../db.ts';
import { sendMail } from './mail.ts';
import { teamOf } from './hierarchy.ts';
import { pushToUser } from './push.ts';
import { anyShared, sharedSql } from './sharedView.ts';

// ---------- Audit ----------
/** Who is doing a write, for shared services that both the screens and the AI assistant call. */
export type Actor = { user: SessionUser; ip?: string; via?: 'screen' | 'ai'; actionId?: number };

/** An Express request fits this shape too, so routes keep passing `req`. */
export type AuditBy = { user?: { id: number } | null; ip?: string } | Request | null;

export function audit(req: AuditBy, action: string, entity = '', entityId: string | number = '', detail = '') {
  run(
    'INSERT INTO audit_log(actor_id, action, entity, entity_id, detail, ip) VALUES(?, ?, ?, ?, ?, ?)',
    req?.user?.id ?? null,
    action,
    entity,
    String(entityId),
    detail,
    req?.ip ?? '',
  );
}

// ---------- Live updates (server-sent events) ----------
// Events only say "something changed"; the browser re-fetches through the
// normal permission-checked API, so no customer data leaks through this channel.
const streams = new Map<number, Set<Response>>();

export function subscribe(userId: number, res: Response) {
  const set = streams.get(userId) ?? new Set();
  set.add(res);
  streams.set(userId, set);
  return () => {
    set.delete(res);
    if (!set.size) streams.delete(userId);
  };
}

export function broadcast(topic: string, userIds?: number[]) {
  const payload = `event: change\ndata: ${JSON.stringify({ topic })}\n\n`;
  // Inside a transaction the screens are told only once it has committed (never about a change that was undone).
  afterCommit(() => {
    for (const [userId, set] of streams) {
      if (userIds && !userIds.includes(userId)) continue;
      for (const res of set) res.write(payload);
    }
  });
}

// ---------- Notifications ----------
export function notify(userId: number | null | undefined, title: string, body = '', link = '', options: { kind?: string; push?: boolean } = {}) {
  if (!userId) return;
  const { kind = '', push = true } = options;
  run('INSERT INTO notifications(user_id, title, body, link, kind) VALUES(?, ?, ?, ?, ?)', userId, title, body, link, kind);
  broadcast('notifications', [userId]);
  // The phone push goes out after the transaction commits: a rolled-back change sends nothing.
  if (push) afterCommit(() => { void pushToUser(userId, title, body, link, kind).catch(() => undefined); });
}

/** An in-app alert that also goes by email, for things that should not wait. */
export function notifyUrgent(userId: number | null | undefined, title: string, body = '', link = '') {
  if (!userId) return;
  notify(userId, title, body, link);
  const user = get<{ email: string }>('SELECT email FROM users WHERE id = ?', userId);
  if (user) afterCommit(() => void sendMail({ to: user.email, subject: `Archstone Connect: ${title}`, text: `${title}\n\nOpen Archstone Connect for details.` }).catch(() => undefined));
}

// ---------- Lead visibility ----------
/**
 * SQL condition limiting leads (aliased `l`) to what this user may see. Closed by default: for anyone but an admin it leaves
 * shared leads out. A page that should show a person's own part of a shared lead uses leadView (services/sharedLeads.ts) instead.
 */
export function leadScope(user: SessionUser): { sql: string; params: number[] } {
  const scope = rawLeadScope(user);
  return user.role === 'admin' || !anyShared() ? scope : { sql: `${scope.sql} AND NOT ${sharedSql('l.id')}`, params: scope.params };
}

/** The scope without the shared-lead rule. Only for leadScope and leadView. */
export function rawLeadScope(user: SessionUser): { sql: string; params: number[] } {
  if (user.role === 'admin') return { sql: 'l.deleted_at IS NULL', params: [] };
  const reports = teamOf(user.id);
  const leads = reports.length > 0;
  // Each role has a default in shared/domain.ts. Anyone with people reporting to them also sees their team.
  const fallback: string = DEFAULT_SCOPE[user.role as Role] ?? 'own';
  // An admin can widen or narrow any one person's view from the permissions screen.
  const scope = user.data_scope || (fallback === 'own' && leads ? 'team' : fallback);
  if (scope === 'all') return { sql: 'l.deleted_at IS NULL', params: [] };
  if (scope === 'bookings') {
    // Buyers with a booking on one of this person's projects, and nothing else.
    const ids = user.project_ids;
    if (!ids.length) return { sql: '1 = 0', params: [] };
    return {
      sql: `l.deleted_at IS NULL AND EXISTS (SELECT 1 FROM bookings bk JOIN units bu ON bu.id = bk.unit_id WHERE bk.lead_id = l.id AND bu.project_id IN (${ids.map(() => '?').join(',')}))`,
      params: ids,
    };
  }

  const people = [user.id, ...reports];
  const marks = people.map(() => '?').join(',');
  const byTeam = `(l.owner_id IN (${marks}) OR l.presales_id IN (${marks}))`;
  if (scope === 'projects') {
    const ids = user.project_ids;
    const byProject = `l.project_id IN (${ids.map(() => '?').join(',')})`;
    if (leads && ids.length) return { sql: `l.deleted_at IS NULL AND (${byProject} OR ${byTeam})`, params: [...ids, ...people, ...people] };
    if (leads) return { sql: `l.deleted_at IS NULL AND ${byTeam}`, params: [...people, ...people] };
    if (!ids.length) return { sql: '1 = 0', params: [] };
    return { sql: `l.deleted_at IS NULL AND ${byProject}`, params: ids };
  }
  // A Sourcing Manager also sees leads from their own channel partners and from partners nobody owns yet.
  const partners = user.role === 'sourcing_manager' && !user.data_scope
    ? { sql: ' OR l.partner_id IN (SELECT x.id FROM partners x WHERE x.manager_id = ? OR x.manager_id IS NULL)', params: [user.id] }
    : { sql: '', params: [] as number[] };
  if (scope === 'team') return { sql: `l.deleted_at IS NULL AND (${byTeam}${partners.sql})`, params: [...people, ...people, ...partners.params] };
  return { sql: `l.deleted_at IS NULL AND (l.owner_id = ? OR l.presales_id = ?${partners.sql})`, params: [user.id, user.id, ...partners.params] };
}

/** Returns the lead only if this user may see it. Responds 404 otherwise, so ids cannot be probed. */
export function visibleLead(user: SessionUser, leadId: number) {
  const scope = leadScope(user);
  const lead = get<any>(`SELECT l.* FROM leads l WHERE l.id = ? AND ${scope.sql}`, leadId, ...scope.params);
  if (!lead) throw new HttpError(404, 'Lead not found.');
  return lead;
}

/** Some roles, such as Payment Follow-up, may view buyers but never work leads. */
export function workableLead(user: SessionUser, leadId: number) {
  const lead = visibleLead(user, leadId);
  if (isViewOnly(user.role)) throw new HttpError(403, 'Your role can view this customer but not work the lead.');
  return lead;
}

// ---------- Phone masking ----------
export const maskPhone = (phone: string) => (phone.length > 6 ? `${phone.slice(0, 5)}••••${phone.slice(-3)}` : '••••');

export function phoneMasked(user: SessionUser) {
  return getSetting<string[]>('mask_phone_roles', []).includes(user.role);
}

export function presentLead<T extends { phone: string; labels?: string }>(user: SessionUser, lead: T) {
  const masked = phoneMasked(user);
  // KYC numbers never travel with the lead; they have their own permission-checked request.
  // The columns a lead view adds are for the server; only an admin is told that a lead is shared.
  const { kyc_pan_enc: _p, kyc_aadhaar_hash: _h, kyc_aadhaar_last4: _l, part_id: _i, part_status: _s, given_at: _g, ...rest } = lead as T & Record<string, unknown>;
  if (user.role !== 'admin') delete rest.shared;
  return {
    ...(rest as unknown as T),
    phone: masked ? maskPhone(lead.phone) : lead.phone,
    phone_masked: masked,
    labels: lead.labels ? JSON.parse(lead.labels) : [],
  };
}

// ---------- Phone numbers ----------
/** Normalises Indian numbers to +91XXXXXXXXXX and keeps other E.164 numbers. */
export function normalizePhone(input: string): string {
  const digits = input.replace(/[^\d+]/g, '');
  const plain = digits.replace(/^\+/, '');
  if (/^[6-9]\d{9}$/.test(plain)) return `+91${plain}`;
  if (/^0[6-9]\d{9}$/.test(plain)) return `+91${plain.slice(1)}`;
  if (/^91[6-9]\d{9}$/.test(plain)) return `+${plain}`;
  if (digits.startsWith('+') && /^\+\d{8,15}$/.test(digits)) return digits;
  throw new HttpError(400, `"${input}" is not a valid phone number.`);
}
