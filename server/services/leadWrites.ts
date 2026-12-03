// Lead write rules, shared by the screens' routes and the AI assistant (which runs them only after the employee's Yes).
// Each write keeps the route's checks in the same order with the same status and message. A check*/plan* twin runs
// every check and writes nothing, for the confirmation card and for checking again at the moment of Yes.
import { z } from 'zod';
import { STAGES, isManager } from '../../shared/domain.ts';
import { HttpError, assertCan, type SessionUser } from '../auth.ts';
import { all, get, getSetting, nowIso, run, tx } from '../db.ts';
import { alertUser } from './alerts.ts';
import { audit, broadcast, leadScope, visibleLead, workableLead, type Actor } from './core.ts';
import { teamOf } from './hierarchy.ts';
import { assignLead, changeStage, logActivity, nextTelecaller, viaTitle } from './leads.ts';
import { protectionOf } from './protection.ts';
import { KEPT_FROM_EARLIER, setTemperature, temperatureFor, type Temperature } from './scoring.ts';

export type { Actor } from './core.ts';

// ---------- Shared helpers ----------
const auditBy = (actor: Actor) => ({ user: actor.user, ip: actor.ip });

/** Audit detail on the AI path names the pending action; screen rows stay byte-identical. */
const aiDetail = (actor: Actor, detail: string) =>
  actor.via === 'ai' ? `${detail}; ${actor.actionId != null ? `AI action #${actor.actionId}` : 'via AI assistant'}` : detail;

const unique = (ids: number[]) => [...new Set(ids)];

/** Sourcing and Closing Managers, and anyone leading a team below company level, assign only within that team. */
export function allowedAssignees(user: SessionUser) {
  if (user.role === 'admin') return null;
  const reports = teamOf(user.id);
  return reports.length || user.role === 'sourcing_manager' || user.role === 'closing_manager' ? [user.id, ...reports] : null;
}

/** One summary alert per person after a bulk move, instead of one per lead. */
function tellOnce(counts: Map<number, number>, actor: Actor) {
  for (const [userId, n] of counts) {
    if (n > 0) alertUser(userId, 'new_lead', `${n} ${n === 1 ? 'lead' : 'leads'} assigned to you`, `Assigned by ${actor.user.name}`, '/leads');
  }
}

// ---------- Reassign ----------
export type AssignInput = { leadIds: number[]; ownerId: number; overrideReason?: string };
export type AssignPlan = {
  leads: any[];
  target: { id: number; name: string; role: string; status: string };
  guarded: { lead: any; why: string }[];
  needsReason: boolean;
  unchanged: number[];
};

function planAssignChecks(actor: Actor, input: AssignInput) {
  const user = actor.user;
  assertCan(user, 'lead.reassign');
  const limited = allowedAssignees(user);
  if (limited && !limited.includes(input.ownerId)) throw new HttpError(403, 'You can assign leads only within your team.');

  // Leads someone is actively working keep their owner, unless a manager gives a reason.
  const leads = input.leadIds.map((leadId) => visibleLead(user, leadId));
  const guarded = leads
    .filter((l) => l.owner_id && l.owner_id !== input.ownerId)
    .map((l) => ({ lead: l, why: protectionOf(l) }))
    .filter((g): g is { lead: any; why: string } => Boolean(g.why));
  if (guarded.length && !isManager(user.role) && user.role !== 'admin') {
    throw new HttpError(403, `${guarded.length === 1 ? `${guarded[0].lead.name} is` : `${guarded.length} leads are`} protected (${guarded[0].why}). Only a manager can move ${guarded.length === 1 ? 'it' : 'them'}.`);
  }
  const reason = input.overrideReason?.trim() ?? '';
  const needsReason = guarded.length > 0 && reason.length < 5;
  return { leads, guarded, needsReason };
}

function reasonNeeded(guarded: { lead: any; why: string }[]) {
  const list = guarded.slice(0, 5).map((g) => `${g.lead.name} (${g.why})`).join(', ');
  return new HttpError(428, `Protected: ${list}${guarded.length > 5 ? ` and ${guarded.length - 5} more` : ''}. Type a reason to move ${guarded.length === 1 ? 'it' : 'them'}.`);
}

/** Every check of a reassignment, no writes. A missing reason is reported as `needsReason`, not thrown as 428. */
export function planAssign(actor: Actor, input: AssignInput): AssignPlan {
  const { leads, guarded, needsReason } = planAssignChecks(actor, input);
  const target = get<any>('SELECT id, name, role, status FROM users WHERE id = ?', input.ownerId);
  if (!target || target.status !== 'active') throw new HttpError(400, 'That user is not active.');
  return {
    leads,
    target: { id: target.id, name: target.name, role: target.role, status: target.status },
    guarded,
    needsReason,
    unchanged: unique(leads.filter((l) => l.owner_id === input.ownerId).map((l) => l.id)),
  };
}

/**
 * Moves leads to one person (POST /leads/assign). The checks run again here, at the moment of writing.
 * `quiet`: no per-lead alert; the receiving person gets one summary alert after the commit.
 */
export function assignLeads(actor: Actor, input: AssignInput, opts: { quiet?: boolean } = {}) {
  const { leads, guarded, needsReason } = planAssignChecks(actor, input);
  if (needsReason) throw reasonNeeded(guarded);
  const reason = input.overrideReason?.trim();
  const changed = unique(leads.filter((l) => l.owner_id !== input.ownerId).map((l) => l.id));
  tx(() => {
    for (const lead of leads) assignLead(lead.id, input.ownerId, actor.user.id, 'Reassigned', { quiet: opts.quiet, via: actor.via });
  });
  if (opts.quiet) tellOnce(new Map([[input.ownerId, changed.length]]), actor);
  for (const g of guarded) {
    audit(auditBy(actor), 'lead.protection_override', 'lead', g.lead.id, aiDetail(actor, `${g.why}; from user ${g.lead.owner_id} to ${input.ownerId}; reason: ${reason}`));
    logActivity(g.lead.id, 'assign', viaTitle('Protected lead moved by a manager', actor.via), `${g.why}. Reason: ${reason}`, actor.user.id);
  }
  audit(auditBy(actor), 'lead.reassign', 'lead', input.leadIds.join(','), aiDetail(actor, `to user ${input.ownerId}`));
  return { ok: true as const, overridden: guarded.length, changed };
}

// ---------- Auto-distribute ----------
const unassignedSql = (scopeSql: string, extra: string) =>
  `SELECT l.id, l.project_id FROM leads l WHERE ${scopeSql} AND l.owner_id IS NULL${extra} ORDER BY l.created_at LIMIT 500`;

const idList = (ids: number[]) => ids.filter(Number.isInteger).join(',');

/** Which unassigned leads a share-out would take, and who could take them. No writes. */
export function planAutoDistribute(actor: Actor, input: { leadIds?: number[]; projectId?: number | null; limit?: number; among?: number[] | null } = {}) {
  assertCan(actor.user, 'lead.reassign');
  const scope = leadScope(actor.user);
  const limit = Math.max(1, Math.min(500, Math.trunc(input.limit ?? 500)));
  const only = input.leadIds ? unique(input.leadIds.filter(Number.isInteger)) : null;
  let where = `${scope.sql} AND l.owner_id IS NULL`;
  const params: (number | string)[] = [...scope.params];
  if (only) where += only.length ? ` AND l.id IN (${idList(only)})` : ' AND 1 = 0';
  if (input.projectId != null) { where += ' AND l.project_id = ?'; params.push(input.projectId); }
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM leads l WHERE ${where}`, ...params)!.n;
  const leadIds = all<{ id: number }>(`SELECT l.id FROM leads l WHERE ${where} ORDER BY l.created_at LIMIT ${limit}`, ...params).map((l) => l.id);
  const among = input.among !== undefined ? input.among : allowedAssignees(actor.user);
  const people = among ? among.filter(Number.isInteger) : null;
  const telecallers = people && !people.length ? [] : all<{ id: number; name: string }>(
    `SELECT id, name FROM users WHERE role = 'telecaller' AND status = 'active'${people ? ` AND id IN (${people.join(',')})` : ''} ORDER BY name`,
  ).map((u) => ({ id: u.id, name: u.name }));
  return { leadIds, total, telecallers, capped: total > leadIds.length };
}

/**
 * Shares unassigned leads out by the same routing rule used for new leads (POST /leads/auto-distribute).
 * With no options the query and behaviour are exactly the screen's. `onlyLeadIds` limits it to the leads on a card
 * (those no longer unassigned or visible come back in `skipped`); `among` limits who may receive; `quiet` sends
 * one summary alert per person instead of one per lead.
 */
export function autoDistribute(actor: Actor, opts: { onlyLeadIds?: number[]; among?: number[] | null; quiet?: boolean } = {}) {
  assertCan(actor.user, 'lead.reassign');
  const scope = leadScope(actor.user);
  const only = opts.onlyLeadIds ? unique(opts.onlyLeadIds.filter(Number.isInteger)) : null;
  const extra = only ? (only.length ? ` AND l.id IN (${idList(only)})` : ' AND 1 = 0') : '';
  const leads = all<{ id: number; project_id: number | null }>(unassignedSql(scope.sql, extra), ...scope.params);
  let assigned = 0;
  const byUser: Record<number, number> = {};
  tx(() => {
    for (const lead of leads) {
      const next = nextTelecaller(lead.project_id, undefined, undefined, opts.among);
      if (!next) break;
      assignLead(lead.id, next.id, actor.user.id, 'Auto distributed', { quiet: opts.quiet, via: actor.via });
      assigned += 1;
      byUser[next.id] = (byUser[next.id] ?? 0) + 1;
      // Many leads share one second here, so a counter keeps the turns in order.
      run('UPDATE users SET last_assigned_at = ? WHERE id = ?', `${nowIso()}.${String(assigned).padStart(3, '0')}`, next.id);
    }
  });
  if (opts.quiet) tellOnce(new Map(Object.entries(byUser).map(([k, v]) => [Number(k), v])), actor);
  audit(auditBy(actor), 'lead.auto_distribute', 'lead', '', aiDetail(actor, `${assigned} leads`));
  const found = new Set(leads.map((l) => l.id));
  return { assigned, waiting: leads.length - assigned, byUser, skipped: only ? only.filter((leadId) => !found.has(leadId)) : [] };
}

// ---------- Stage ----------
const stageBody = z.object({ stage: z.string().max(60), lost_reason: z.string().max(100).optional() });

/** Every check of a stage change (POST /leads/:id/stage), no writes. */
export function checkLeadStage(actor: Actor, leadId: number, input: unknown) {
  const lead = workableLead(actor.user, leadId);
  const body = stageBody.parse(input);
  if (![...STAGES, ...getSetting<string[]>('custom_stages', [])].includes(body.stage)) throw new HttpError(400, 'Unknown stage.');
  if (lead.stage === 'Booked' && !['admin', 'site_head'].includes(actor.user.role)) {
    throw new HttpError(403, 'Only an admin or site head can change a booked lead.');
  }
  if (body.stage === 'Booked') throw new HttpError(400, 'Bookings are created through an approved booking request.');
  const changed = body.stage !== lead.stage;
  if (changed && body.stage === 'Lost' && !body.lost_reason) throw new HttpError(400, 'Please choose a lost reason.');
  return { lead, from: lead.stage as string, to: body.stage, lostReason: body.lost_reason, changed };
}

export function changeLeadStage(actor: Actor, leadId: number, input: unknown) {
  const { lead, from, to, lostReason, changed } = checkLeadStage(actor, leadId, input);
  changeStage(lead, to, actor.user.id, lostReason, { via: actor.via });
  return { ok: true as const, changed, from, to };
}

// ---------- Temperature ----------
const TEMPS = ['Hot', 'Warm', 'Cold'] as const;
const temperatureBody = z.object({ temperature: z.enum(TEMPS).nullable(), note: z.string().trim().max(200).default('') });

/**
 * Who may decide a lead's temperature: its owner, or a manager. A Hot set by hand protects the lead's owner,
 * so a colleague cannot lock someone else's lead, and only a manager overrides what another person set.
 */
export function assertMayDecideTemperature(user: { id: number; role: string }, lead: any) {
  if (isManager(user.role as never)) return;
  if (lead.owner_id !== user.id) throw new HttpError(403, 'Only the lead\'s owner or a manager can set its temperature.');
  if (lead.temperature_set_by != null && lead.temperature_set_by !== user.id && lead.temperature_set_by !== KEPT_FROM_EARLIER) {
    throw new HttpError(403, 'A manager set this temperature. Ask a manager to change it.');
  }
}

/**
 * Every check of POST /leads/:id/temperature, in its order (scope, who decides, body, the Hot rule), no writes.
 * `changed` is false when the lead already has this temperature set by a person, or already follows the score (null).
 */
export function checkLeadTemperature(actor: Actor, leadId: number, input: unknown) {
  const lead = workableLead(actor.user, leadId);
  assertMayDecideTemperature(actor.user, lead);
  const b = temperatureBody.parse(input);
  // A hand-set Hot protects the lead's owner, so only a manager may make a lead hotter than its score says.
  if (b.temperature === 'Hot' && !isManager(actor.user.role as never) && temperatureFor(lead.score) !== 'Hot') {
    throw new HttpError(403, 'Ask a manager to mark this lead Hot. Its score says it is not Hot yet.');
  }
  const changed = b.temperature === null
    ? lead.temperature_set_by != null
    : lead.temperature !== b.temperature || lead.temperature_set_by == null;
  return { lead, temperature: b.temperature as Temperature | null, note: b.note, changed };
}

/** A person sets the temperature, or hands it back to the score (temperature null). */
export function setLeadTemperature(actor: Actor, leadId: number, input: unknown) {
  const { lead, temperature, note, changed } = checkLeadTemperature(actor, leadId, input);
  setTemperature(lead.id, temperature, { id: actor.user.id, name: actor.user.name }, note);
  audit(auditBy(actor), 'lead.temperature', 'lead', lead.id, aiDetail(actor, `${temperature ?? 'automatic'}${note ? `: ${note}` : ''}`));
  broadcast('leads');
  return { ok: true as const, changed, temperature };
}

// ---------- Follow-ups ----------
const followUpBody = z.object({ type: z.string().min(2).max(30), due_at: z.string().min(10), notes: z.string().max(500).optional() });

/** POST /leads/:id/tasks. The time is stored as given (the screens send `YYYY-MM-DD HH:MM:SS` UTC). */
export function createFollowUp(actor: Actor, leadId: number, input: unknown) {
  const lead = workableLead(actor.user, leadId);
  const body = followUpBody.parse(input);
  if (Number.isNaN(Date.parse(`${body.due_at.replace(' ', 'T').slice(0, 19)}Z`))) throw new HttpError(400, 'That follow-up date and time is not valid.');
  const owner = lead.owner_id ?? actor.user.id;
  const { id: taskId } = run('INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, ?, ?, ?)', lead.id, owner, body.type, body.due_at, body.notes ?? '');
  logActivity(lead.id, 'task', viaTitle(`Follow-up set: ${body.type}`, actor.via), body.notes ?? '', actor.user.id);
  broadcast('leads');
  return { ok: true as const, taskId, ownerId: owner as number, dueAt: body.due_at };
}
