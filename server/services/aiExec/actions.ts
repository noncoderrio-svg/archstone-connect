// Release C: changes the AI may propose. A change never runs when the AI asks for it: the AI's call only PREPARES it
// (every rule the screen runs, no writes) and a card is shown to the employee. Only the employee's Yes on that card
// (POST /api/ai/actions/:id/confirm, with the card's own key) runs it, through the same services the screens use,
// after checking everything again as the employee is now. High-risk changes by someone who is not an admin go to an
// admin for approval and then run as the person who asked. The outcome shown is built from what the service returned.
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { z } from 'zod';
import { CALL_TASK_TYPES, LOST_REASONS } from '../../../shared/domain.ts';
import { HttpError, userById, type SessionUser } from '../../auth.ts';
import { all, get, getSetting, minutesFromNow, nowIso, run, tx } from '../../db.ts';
import { applyListBatch, planListBatch, type ListBatchPlan } from '../callLists.ts';
import { audit, notify, notifyUrgent, type Actor } from '../core.ts';
import { managerChain, teamOf } from '../hierarchy.ts';
import {
  allowedAssignees, assignLeads, autoDistribute, changeLeadStage, checkLeadStage, checkLeadTemperature, createFollowUp,
  planAssign, planAutoDistribute, setLeadTemperature, takesFollowUp,
} from '../leadWrites.ts';
import { PROTECTED_STAGES, protectionOf } from '../protection.ts';
import { REPORT_DEFAULTS, sendReportTo } from '../scheduler.ts';
import { temperatureFor } from '../scoring.ts';
import { isShared, partFor, workLead, workSql } from '../sharedLeads.ts';
import { planStaffMessage, resolveStaffRecipients, sendStaffMessage, type StaffMessagePlan } from '../staffMessages.ts';
import type { ToolCall, ToolResult } from './providers.ts';
import { hideDetails, storedArgs, toIst } from './scrub.ts';
import { execSettings, type ExecSettings } from './settings.ts';
import { toolAllowed, type Outcome, type Prepared, type WriteTool } from './toolBase.ts';

export type { Outcome, Prepared, WriteTool } from './toolBase.ts';

/** One change card as the browser sees it. `key` is given only to the person who asked. */
export type CardView = {
  id: number;
  key: string;
  tool: string;
  label: string;
  summary: string;
  question: string;
  records: Prepared['records'];
  count: number;
  risk: 'normal' | 'high';
  needs_reason: boolean;
  warnings: string[];
  status: string;
  expires_at: string;
  outcome: string;
  /** voice_confirm is on, the change is normal risk and needs no reason. */
  voice_ok: boolean;
  /** High risk (or made by a command that needs an admin's approval) and the person who asked is not an admin: their Yes sends it to an admin. */
  needs_approval: boolean;
};

// ---------- Small helpers ----------
const sha = (v: unknown) => createHash('sha256').update(typeof v === 'string' ? v : JSON.stringify(v)).digest('hex');
/** Plain text for a card: contact and ID numbers hidden, one line. */
const clean = (v: unknown) => hideDetails(String(v ?? '')).replace(/\s+/g, ' ').trim();
const HIDDEN = /\[(number|email|ID) hidden\]/i;
const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;
const leadLabel = (l: { id: number; name: string }) => `${clean(l.name)} (#${l.id})`;
const istLabel = (utc: string) => toIst(utc) ?? utc;
const aiActor = (user: SessionUser): Actor => ({ user, via: 'ai' });
const id = z.coerce.number().int().positive();
const sortedIds = (ids: number[]) => [...new Set(ids)].sort((a, b) => a - b);
const listNames = (names: string[], max = 3) => (names.length <= max ? names.join(', ') : `${names.slice(0, max).join(', ')} and ${names.length - max} more`);
const userNames = (ids: number[]) => {
  if (!ids.length) return new Map<number, string>();
  return new Map(all<{ id: number; name: string }>(`SELECT id, name FROM users WHERE id IN (${ids.map(() => '?').join(',')})`, ...ids).map((u) => [u.id, clean(u.name)]));
};

/** Free text the AI wrote (notes, messages) must not carry hidden-detail markers into CRM records. */
function refuseHidden(text: string, what: string) {
  if (HIDDEN.test(text) || HIDDEN.test(hideDetails(text))) throw new HttpError(400, `Write the ${what} without phone numbers, emails or ID numbers.`);
}

/** India date and time (`YYYY-MM-DD HH:MM`) as the stored UTC form `YYYY-MM-DD HH:MM:SS`. */
function istToUtc(value: string) {
  const m = /^(\d{4}-\d{2}-\d{2}) (\d{2}):(\d{2})$/.exec(value);
  const ms = m ? Date.parse(`${m[1]}T${m[2]}:${m[3]}:00+05:30`) : Number.NaN;
  if (!m || Number.isNaN(ms) || new Date(ms + 330 * 60000).toISOString().slice(0, 16).replace('T', ' ') !== value) {
    throw new HttpError(400, 'That follow-up date and time is not valid.');
  }
  return new Date(ms).toISOString().slice(0, 19).replace('T', ' ');
}

/** An admin sees everyone on a shared lead at once, so a change that belongs to one person is made on the lead page. */
function refuseUnlessOnePerson(user: SessionUser, leadId: number) {
  const lead = workLead(user, leadId);
  if (user.role === 'admin' && isShared(lead.id)) throw new HttpError(400, 'This lead is shared. Open it and choose whose part to change.');
  return lead;
}

const BECOMES_PROTECTED = 'The lead becomes protected: it keeps its owner while this lasts.';

// ---------- The change tools ----------
export const WRITE_TOOLS: WriteTool[] = [
  {
    name: 'create_followup',
    label: 'Create a follow-up',
    kind: 'write',
    description: 'Propose a follow-up task on one lead. Nothing changes until the employee presses Yes on the card. due_at is India time.',
    args: z.object({
      lead_id: id,
      type: z.enum(CALL_TASK_TYPES),
      due_at: z.string().regex(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/, 'use YYYY-MM-DD HH:MM (India time)').describe('India time, YYYY-MM-DD HH:MM'),
      notes: z.string().max(300).default(''),
    }),
    targets: (a) => ({ leads: [a.lead_id], people: [] }),
    prepare(user, a) {
      const lead = refuseUnlessOnePerson(user, a.lead_id);
      const part = partFor(user, lead);
      if (part && !takesFollowUp(part)) throw new HttpError(422, 'This contact is marked do not contact.');
      const notes = String(a.notes ?? '').trim();
      refuseHidden(notes, 'note');
      const due = istToUtc(a.due_at);
      const dueMs = Date.parse(`${due.replace(' ', 'T')}Z`);
      if (dueMs <= Date.now()) throw new HttpError(400, 'Choose a follow-up time in the future.');
      if (dueMs > Date.now() + 365 * 86400000) throw new HttpError(400, 'Choose a follow-up time within a year.');
      const dup = get<{ due_at: string }>(
        `SELECT t.due_at FROM tasks t WHERE t.lead_id = ? AND t.type = ? AND t.completed_at IS NULL
           AND datetime(t.due_at) BETWEEN datetime(?, '-30 minutes') AND datetime(?, '+30 minutes') AND ${workSql(user, 'tasks', 't')}${part ? ' AND t.owner_id = ?' : ''} ORDER BY t.id LIMIT 1`,
        lead.id, a.type, due, due, ...(part ? [part.user_id] : []),
      );
      const name = leadLabel(lead);
      return {
        summary: `Create a "${a.type}" follow-up for ${name} on ${istLabel(due)}`,
        records: [{ lead_id: lead.id, name: clean(lead.name), to: istLabel(due), ...(notes ? { note: notes } : {}) }],
        count: 1,
        needsReason: false,
        highRisk: false,
        fingerprint: sha({ owner: lead.owner_id ?? null, duplicate: Boolean(dup) }),
        warnings: protectionOf(lead) ? [] : [BECOMES_PROTECTED],
        ...(dup ? { noop: `A "${a.type}" follow-up already exists for ${name} at ${istLabel(dup.due_at)}.` } : {}),
        canonicalArgs: { lead_id: lead.id, type: a.type, due_at: a.due_at, notes },
        plan: { due },
      };
    },
    commit(actor, a, p) {
      const { due } = p.plan as { due: string };
      const r = createFollowUp(actor, a.lead_id, { type: a.type, due_at: due, notes: a.notes });
      return {
        ok: true,
        text: `Done: "${a.type}" follow-up for ${p.records[0].name} (#${a.lead_id}) on ${istLabel(r.dueAt)}.`,
        result: { task_id: r.taskId, lead_id: a.lead_id, owner_id: r.ownerId, due_at: r.dueAt },
      };
    },
  },
  {
    name: 'update_lead_temperature',
    label: 'Change a lead\'s temperature',
    kind: 'write',
    description: 'Propose marking one lead Hot, Warm or Cold, or "automatic" to let its score decide again. Nothing changes until the employee presses Yes on the card.',
    args: z.object({ lead_id: id, temperature: z.enum(['Hot', 'Warm', 'Cold', 'automatic']), note: z.string().max(200).default('') }),
    targets: (a) => ({ leads: [a.lead_id], people: [] }),
    prepare(user, a) {
      const note = String(a.note ?? '').trim();
      refuseHidden(note, 'note');
      const auto = a.temperature === 'automatic';
      refuseUnlessOnePerson(user, a.lead_id);
      const c = checkLeadTemperature(aiActor(user), a.lead_id, { temperature: auto ? null : a.temperature, note });
      const lead = c.lead;
      const name = leadLabel(lead);
      const byScore = temperatureFor(lead.score);
      return {
        summary: auto ? `Let ${name} follow its score again (${byScore} now)` : `Mark ${name} ${a.temperature}`,
        records: [{ lead_id: lead.id, name: clean(lead.name), from: lead.temperature ?? 'none', to: auto ? `automatic (${byScore})` : a.temperature, ...(note ? { note } : {}) }],
        count: 1,
        needsReason: false,
        highRisk: false,
        fingerprint: sha({ owner: lead.owner_id ?? null, temperature: lead.temperature ?? null, set_by: lead.temperature_set_by ?? null, by_score: byScore }),
        warnings: a.temperature === 'Hot' && !protectionOf(lead) ? [BECOMES_PROTECTED] : [],
        ...(!c.changed ? { noop: auto ? `${name} already follows its score.` : `${name} is already ${a.temperature}.` } : {}),
        canonicalArgs: { lead_id: lead.id, temperature: a.temperature, note },
      };
    },
    commit(actor, a, p) {
      const r = setLeadTemperature(actor, a.lead_id, { temperature: a.temperature === 'automatic' ? null : a.temperature, note: a.note });
      return { ok: true, text: `Done: ${p.records[0].name} (#${a.lead_id}) ${r.temperature ? `is now ${r.temperature}` : 'follows its score again'}.`, result: { lead_id: a.lead_id, temperature: r.temperature } };
    },
  },
  {
    name: 'update_lead_stage',
    label: 'Move a lead to another stage',
    kind: 'write',
    description: 'Propose moving one lead to another stage. Lost needs lost_reason. Booked and "Site Visit Scheduled" are not done here (bookings need an approved request; visits are booked on the lead page). Nothing changes until the employee presses Yes on the card.',
    args: z.object({ lead_id: id, stage: z.string().min(2).max(60), lost_reason: z.enum(LOST_REASONS).optional() }),
    targets: (a) => ({ leads: [a.lead_id], people: [] }),
    prepare(user, a) {
      refuseUnlessOnePerson(user, a.lead_id);
      const c = checkLeadStage(aiActor(user), a.lead_id, { stage: a.stage, ...(a.lost_reason ? { lost_reason: a.lost_reason } : {}) });
      if (c.changed && c.to === 'Site Visit Scheduled') throw new HttpError(400, 'Book the visit on the lead page so a time and host are set.');
      const lead = c.lead;
      const name = leadLabel(lead);
      const warnings = ['Automation rules for this stage may also run.'];
      if ((PROTECTED_STAGES as readonly string[]).includes(c.to) && !protectionOf(lead)) warnings.push(BECOMES_PROTECTED);
      return {
        summary: `Move ${name} from "${c.from}" to "${c.to}"`,
        records: [{ lead_id: lead.id, name: clean(lead.name), from: c.from, to: c.to, ...(c.to === 'Lost' && a.lost_reason ? { note: a.lost_reason } : {}) }],
        count: 1,
        needsReason: false,
        highRisk: false,
        fingerprint: sha({ stage: lead.stage, deleted: lead.deleted_at ?? null }),
        warnings,
        ...(!c.changed ? { noop: `${name} is already at "${c.to}".` } : {}),
        canonicalArgs: { lead_id: lead.id, stage: c.to, ...(c.to === 'Lost' && a.lost_reason ? { lost_reason: a.lost_reason } : {}) },
      };
    },
    commit(actor, a, p) {
      const r = changeLeadStage(actor, a.lead_id, { stage: a.stage, ...(a.lost_reason ? { lost_reason: a.lost_reason } : {}) });
      return { ok: true, text: `Done: ${p.records[0].name} (#${a.lead_id}) moved from "${r.from}" to "${r.to}".`, result: { lead_id: a.lead_id, from: r.from, to: r.to } };
    },
  },
  {
    name: 'assign_leads',
    label: 'Reassign leads',
    kind: 'write',
    permission: 'lead.reassign',
    description: 'Propose moving leads to one person (same rules as the Leads screen, including your team limit and protected leads). The employee types any reason needed on the card. Nothing changes until they press Yes.',
    args: z.object({ lead_ids: z.array(id).min(1).max(500), to_user_id: id }),
    targets: (a) => ({ leads: a.lead_ids, people: [a.to_user_id] }),
    prepare(user, a, ctx) {
      const plan = planAssign(aiActor(user), { leadIds: sortedIds(a.lead_ids), ownerId: a.to_user_id });
      const target = clean(plan.target.name);
      const several = user.role === 'admin' ? plan.leads.find((l) => l.shared) : undefined;
      if (several) throw new HttpError(400, `${leadLabel(several)} is shared. Open the lead to change its people.`);
      const moving = plan.leads.filter((l) => l.owner_id !== plan.target.id);
      const owners = userNames(sortedIds(moving.map((l) => l.owner_id).filter((x): x is number => Boolean(x))));
      const why = new Map(plan.guarded.map((g) => [g.lead.id as number, g.why]));
      const count = moving.length;
      const warnings: string[] = [];
      if (plan.guarded.length) warnings.push(`${plural(plan.guarded.length, 'protected lead')}: type a reason on the card to move ${plan.guarded.length === 1 ? 'it' : 'them'}.`);
      if (count && plan.unchanged.length) warnings.push(`${plural(plan.unchanged.length, 'lead')} already ${plan.unchanged.length === 1 ? 'belongs' : 'belong'} to ${target} and ${plan.unchanged.length === 1 ? 'is' : 'are'} left as ${plan.unchanged.length === 1 ? 'it is' : 'they are'}.`);
      return {
        summary: count === 1 ? `Reassign ${leadLabel(moving[0])} to ${target}` : `Reassign ${count} leads to ${target}`,
        records: moving.map((l) => ({
          lead_id: l.id, name: clean(l.name), from: l.owner_id ? owners.get(l.owner_id) ?? 'someone' : 'Unassigned', to: target,
          ...(why.get(l.id) ? { note: `Protected: ${why.get(l.id)}` } : {}),
        })),
        count,
        needsReason: plan.guarded.length > 0,
        highRisk: count > ctx.settings.high_risk_records,
        fingerprint: sha({ leads: moving.map((l) => [l.id, l.owner_id ?? null, l.deleted_at ?? null, protectionOf(l)]), target: [plan.target.id, plan.target.status, plan.target.role] }),
        warnings,
        ...(!count ? { noop: plan.leads.length === 1 ? `${leadLabel(plan.leads[0])} already belongs to ${target}.` : `These leads already belong to ${target}.` } : {}),
        canonicalArgs: { lead_ids: sortedIds(moving.map((l) => l.id)), to_user_id: plan.target.id },
      };
    },
    commit(actor, a, p, ctx) {
      const r = assignLeads(actor, { leadIds: a.lead_ids, ownerId: a.to_user_id, overrideReason: ctx.reason }, { quiet: a.lead_ids.length > 1 });
      const target = p.records[0]?.to ?? 'them';
      return {
        ok: true,
        text: `Done: ${plural(r.changed.length, 'lead')} moved to ${target}${r.overridden ? ` (${plural(r.overridden, 'protected lead')} moved with your reason)` : ''}.`,
        result: { changed: r.changed, overridden: r.overridden, to_user_id: a.to_user_id },
      };
    },
  },
  {
    name: 'distribute_unassigned',
    label: 'Share out unassigned leads',
    kind: 'write',
    permission: 'lead.reassign',
    description: 'Propose sharing unassigned leads out to telecallers in turn (the same rule as new leads), within your team limit. Optional project, a limit (default 100), or exact lead_ids. Nothing changes until the employee presses Yes on the card.',
    args: z.object({
      project_id: id.optional(),
      limit: z.coerce.number().int().min(1).max(500).default(100),
      lead_ids: z.array(id).min(1).max(500).optional().describe('Only these unassigned leads'),
    }),
    targets: (a) => ({ leads: a.lead_ids ?? [], people: [] }),
    prepare(user, a, ctx) {
      const p = planAutoDistribute(aiActor(user), { leadIds: a.lead_ids ? sortedIds(a.lead_ids) : undefined, projectId: a.project_id ?? null, limit: a.limit, among: allowedAssignees(user) });
      const n = p.leadIds.length;
      const names = new Map(n ? all<{ id: number; name: string }>(`SELECT id, name FROM leads WHERE id IN (${p.leadIds.map(() => '?').join(',')})`, ...p.leadIds).map((l) => [l.id, clean(l.name)]) : []);
      const warnings = ['Each lead goes to the next telecaller in turn, as for new leads.'];
      if (p.telecallers.length) warnings.push(`Telecallers: ${listNames(p.telecallers.map((t) => clean(t.name)), 8)}.`);
      if (p.capped) warnings.push(`${plural(p.total - n, 'more unassigned lead')} ${p.total - n === 1 ? 'is' : 'are'} left for later.`);
      const noop = !n ? 'There are no unassigned leads to share out.' : !p.telecallers.length ? 'No telecaller is free to take leads.' : undefined;
      return {
        summary: `Share out ${plural(n, 'unassigned lead')} among ${plural(p.telecallers.length, 'telecaller')}`,
        records: p.leadIds.map((leadId) => ({ lead_id: leadId, name: names.get(leadId) ?? `Lead ${leadId}`, from: 'Unassigned', to: 'next telecaller in turn' })),
        count: n,
        needsReason: false,
        highRisk: n > ctx.settings.high_risk_records,
        fingerprint: sha(sortedIds(p.leadIds)),
        warnings,
        ...(noop ? { noop } : {}),
        canonicalArgs: { ...(a.project_id ? { project_id: a.project_id } : {}), limit: a.limit, lead_ids: sortedIds(p.leadIds) },
      };
    },
    commit(actor, a) {
      const r = autoDistribute(actor, { onlyLeadIds: a.lead_ids, among: allowedAssignees(actor.user), quiet: true });
      const names = userNames(Object.keys(r.byUser).map(Number));
      const per = Object.entries(r.byUser).map(([uid, n]) => `${names.get(Number(uid)) ?? 'someone'} ${n}`).join(', ');
      let text = r.assigned ? `Done: ${plural(r.assigned, 'lead')} shared out (${per}).` : 'No lead was shared out.';
      if (r.skipped.length) text += ` ${plural(r.skipped.length, 'lead')} skipped: no longer unassigned or not in your list.`;
      if (r.waiting) text += ` ${plural(r.waiting, 'lead')} left waiting: no telecaller was free.`;
      return { ok: r.assigned > 0, text, result: { assigned: r.assigned, by_user: r.byUser, skipped: r.skipped, waiting: r.waiting } };
    },
  },
  {
    name: 'distribute_call_list_batch',
    label: 'Give out calling-list numbers',
    kind: 'write',
    permission: 'lead.reassign',
    feature: 'dialer',
    description: 'Propose giving a number of waiting numbers from one calling list to some people, shared equally, oldest first. Nothing changes until the employee presses Yes on the card.',
    args: z.object({ list_id: id, user_ids: z.array(id).min(1).max(50), count: z.coerce.number().int().min(1).max(500) }),
    targets: (a) => ({ leads: [], people: a.user_ids }),
    prepare(user, a, ctx) {
      const plan = planListBatch(aiActor(user), { listId: a.list_id, people: sortedIds(a.user_ids), count: a.count });
      const listName = clean(plan.list.name);
      const n = plan.rows.length;
      const people = Object.keys(plan.perPerson).map(Number);
      const names = userNames(sortedIds(a.user_ids));
      const warnings: string[] = [];
      if (plan.list.paused) warnings.push('This list is paused.');
      if (n && n < a.count) warnings.push(`Only ${plural(n, 'number')} ${n === 1 ? 'is' : 'are'} waiting on this list.`);
      return {
        summary: `Give ${plural(n, 'waiting number')} from "${listName}" to ${plural(people.length, 'person', 'people')}`,
        records: people.map((uid) => ({ user_id: uid, name: names.get(uid) ?? 'someone', to: plural(plan.perPerson[uid], 'number') })),
        count: n,
        needsReason: false,
        highRisk: n > ctx.settings.high_risk_records,
        fingerprint: sha(sortedIds(plan.rows.map((r) => r.rowId))),
        warnings,
        ...(!n ? { noop: `"${listName}" has no numbers waiting.` } : {}),
        canonicalArgs: { list_id: plan.list.id, user_ids: sortedIds(a.user_ids), count: a.count },
        plan,
      };
    },
    commit(actor, _a, p) {
      const r = applyListBatch(actor, p.plan as ListBatchPlan);
      const given = Object.entries(r.given).filter(([, n]) => n > 0);
      const total = given.reduce((s, [, n]) => s + n, 0);
      const names = userNames(given.map(([uid]) => Number(uid)));
      let text = total ? `Done: ${plural(total, 'number')} given (${given.map(([uid, n]) => `${names.get(Number(uid)) ?? 'someone'} ${n}`).join(', ')}).` : 'No number was given.';
      if (r.skipped) text += ` ${plural(r.skipped, 'number')} skipped: taken meanwhile.`;
      return { ok: total > 0, text, result: { given: r.given, skipped: r.skipped } };
    },
  },
  {
    name: 'message_staff',
    label: 'Message your manager or team',
    kind: 'write',
    description: 'Propose a short note (2 to 300 characters, no phone numbers or emails) to your manager (to: "manager") or to people in your team (to: "people" with user_ids). It is added to their notifications. Optional lead_id adds a link when everyone can see that lead. Nothing is sent until the employee presses Yes on the card.',
    args: z.object({
      to: z.enum(['manager', 'people']).default('people'),
      user_ids: z.array(id).min(1).max(25).optional(),
      text: z.string().min(2).max(300),
      lead_id: id.optional(),
    }),
    targets: (a) => ({ leads: a.lead_id ? [a.lead_id] : [], people: a.to === 'people' ? a.user_ids ?? [] : [] }),
    prepare(user, a) {
      if (a.to === 'people' && !a.user_ids?.length) throw new HttpError(400, 'Choose who gets the message.');
      const text = String(a.text).trim();
      refuseHidden(text, 'message');
      const plan = planStaffMessage(aiActor(user), { to: a.to === 'manager' ? 'manager' : sortedIds(a.user_ids), text, leadId: a.lead_id ?? null });
      const names = plan.recipients.map((r) => clean(r.name));
      const warnings = ['It is added to their notifications.'];
      if (plan.link) warnings.push(`It links to lead #${a.lead_id}.`);
      if (plan.link_dropped) warnings.push('The lead link is left out: not everyone can see that lead.');
      return {
        summary: `Send ${listNames(names)} this message: "${clean(plan.body)}"`,
        records: plan.recipients.map((r) => ({ user_id: r.id, name: clean(r.name), ...(r.relation !== 'any' ? { note: r.relation === 'manager' ? 'Your manager' : 'Your team' } : {}) })),
        count: plan.recipients.length,
        needsReason: false,
        highRisk: false,
        fingerprint: sha({ to: sortedIds(plan.recipients.map((r) => r.id)), text: sha(plan.body), link: plan.link }),
        warnings,
        canonicalArgs: { to: a.to, ...(a.to === 'people' ? { user_ids: sortedIds(a.user_ids) } : {}), text, ...(a.lead_id ? { lead_id: a.lead_id } : {}) },
        plan,
      };
    },
    commit(actor, _a, p) {
      const plan = p.plan as StaffMessagePlan;
      const r = sendStaffMessage(actor, plan);
      const names = plan.recipients.filter((x) => r.delivered.some((d) => d.id === x.id)).map((x) => clean(x.name));
      return {
        ok: r.delivered.length > 0,
        text: r.delivered.length ? `Done: your message was added to the notifications of ${listNames(names, 5)}.` : 'The message was not sent: nobody on it is active now.',
        result: { delivered: r.delivered.map((d) => d.id) },
      };
    },
  },
  {
    name: 'send_my_report',
    label: 'Send me my report now',
    kind: 'write',
    async: true,
    permission: 'settings.manage',
    feature: 'reports',
    description: 'Propose sending the employee their own daily or weekly report now (in the app, and by email or WhatsApp when the report schedule says so). Nothing is sent until the employee presses Yes on the card.',
    args: z.object({ period: z.enum(['daily', 'weekly']).default('daily') }),
    targets: () => ({ leads: [], people: [] }),
    prepare(user, a) {
      const schedule = getSetting('report_schedule', REPORT_DEFAULTS);
      const channels = ['in the app', ...(schedule.email ? ['by email'] : []), ...(schedule.whatsapp ? ['on WhatsApp'] : [])];
      return {
        summary: `Send you the ${a.period} report now (${channels.join(', ')})`,
        records: [{ user_id: user.id, name: clean(user.name), note: channels.join(', ') }],
        count: 1,
        needsReason: false,
        highRisk: false,
        fingerprint: sha({ period: a.period }),
        warnings: [],
        canonicalArgs: { period: a.period },
      };
    },
    async commit(actor, a) {
      const runs = await sendReportTo(actor.user.id, a.period);
      const label: Record<string, string> = { app: 'In the app', email: 'Email', whatsapp: 'WhatsApp' };
      const app = runs.find((r) => r.channel === 'app');
      const ok = app?.status === 'sent';
      const parts = runs.map((r) => `${label[r.channel] ?? r.channel}: ${clean(r.status)}`);
      const notSent = runs.filter((r) => r.status !== 'sent').map((r) => label[r.channel] ?? r.channel);
      const text = ok
        ? `Done: your ${a.period} report was sent. ${parts.join('. ')}.${notSent.length ? ` Not sent: ${notSent.join(', ')}.` : ''}`
        : `Your ${a.period} report could not be sent.${parts.length ? ` ${parts.join('. ')}.` : ''}`;
      return { ok, text, result: { runs } };
    },
  },
  {
    // Release D. The same people a note may go to (staffMessages.ts); each person gets the report built for what THEY
    // can see, so sending it never shows anyone more than their own screens do.
    name: 'send_report',
    label: 'Send the report to your manager or team',
    kind: 'write',
    async: true,
    permission: 'reports.view',
    feature: 'reports',
    description: 'Propose sending the daily or weekly report now to your manager (to: "manager") or to people in your team (to: "people" with user_ids, at most 10). Each person gets the report for what they can see. Nothing is sent until the employee presses Yes on the card.',
    args: z.object({
      to: z.enum(['manager', 'people']).default('manager'),
      user_ids: z.array(id).min(1).max(10).optional(),
      period: z.enum(['daily', 'weekly']).default('daily'),
    }),
    targets: (a) => ({ leads: [], people: a.to === 'people' ? a.user_ids ?? [] : [] }),
    prepare(user, a) {
      if (a.to === 'people' && !a.user_ids?.length) throw new HttpError(400, 'Choose who gets the report.');
      const recipients = resolveStaffRecipients(aiActor(user), a.to === 'manager' ? 'manager' : sortedIds(a.user_ids));
      const schedule = getSetting('report_schedule', REPORT_DEFAULTS);
      const channels = ['in the app', ...(schedule.email ? ['by email'] : []), ...(schedule.whatsapp ? ['on WhatsApp'] : [])].join(', ');
      const ids = sortedIds(recipients.map((r) => r.id));
      return {
        summary: `Send the ${a.period} report to ${listNames(recipients.map((r) => clean(r.name)))}`,
        records: recipients.map((r) => ({ user_id: r.id, name: clean(r.name), note: channels })),
        count: recipients.length,
        needsReason: false,
        highRisk: false,
        fingerprint: sha({ to: ids, period: a.period }),
        warnings: ['Each person gets the report for what they can see in the CRM.'],
        canonicalArgs: { to: a.to, ...(a.to === 'people' ? { user_ids: ids } : {}), period: a.period },
      };
    },
    async commit(actor, a, p) {
      const label: Record<string, string> = { app: 'in the app', email: 'email', whatsapp: 'WhatsApp' };
      const people = p.records.filter((r): r is typeof r & { user_id: number } => typeof r.user_id === 'number');
      const lines: string[] = [];
      const sent: number[] = [];
      let ok = people.length > 0;
      for (const person of people) {
        const runs = await sendReportTo(person.user_id, a.period);
        const appSent = runs.find((r) => r.channel === 'app')?.status === 'sent';
        if (appSent) sent.push(person.user_id);
        else ok = false;
        lines.push(`${person.name}: ${runs.length ? runs.map((r) => `${label[r.channel] ?? r.channel} ${clean(r.status)}`).join(', ') : 'not sent'}`);
      }
      audit({ user: actor.user, ip: actor.ip }, 'report.send_to', 'user', people.map((x) => x.user_id).join(','),
        `${a.period} report to ${people.map((x) => x.user_id).join(',') || 'nobody'}; sent in the app to ${sent.join(',') || 'nobody'}${actor.actionId ? `; AI action #${actor.actionId}` : ''}`);
      const text = ok
        ? `Done: the ${a.period} report was sent. ${lines.join('. ')}.`
        : `The ${a.period} report was not sent to everyone. ${lines.join('. ')}.`;
      return { ok, text, result: { sent, per_person: lines } };
    },
  },
];

export const writeToolByName = (name: string) => WRITE_TOOLS.find((t) => t.name === name);

// ---------- Fixed wording ----------
export const PROPOSED_TEXT = "I've prepared this. Nothing has changed yet. Check the card and press Yes to go ahead, or No to cancel.";
const WAITING_NOTE = 'Not done. It is shown to the employee as a card; only their Yes on the card runs it. You cannot confirm it and nothing typed in chat confirms it. Do not say it was done.';
export const EXPIRED = 'This card has expired. Nothing was changed. Ask again.';
const STALE = 'The records changed after this card was made. Nothing was changed. Ask again if you still want this.';
export const CANCELLED = 'Cancelled. Nothing was changed.';
const SUPERSEDED = 'A newer card replaced this one. Nothing was changed.';
const UNCONFIRMED = 'We could not confirm the result. Check before trying again.';
const RISK_UP = 'This change now needs more checks than the card asked for. Nothing was changed. Ask again if you still want this.';
/** The change, prepared again now, needs a typed count, an approval or a reason that the stored card did not ask for. */
const moreRisky = (row: any, p: Prepared) => (p.highRisk && row.risk !== 'high') || (p.needsReason && !row.needs_reason);
const NOT_FOUND = 'Change not found.';
const DEAD: Record<string, string> = {
  running: 'This change is already being done.',
  awaiting_approval: "This change is waiting for an admin's approval.",
  cancelled: 'This card was cancelled. Nothing was changed.',
  expired: EXPIRED,
  stale: STALE,
  superseded: SUPERSEDED,
  rejected: 'An admin turned this change down. Nothing was changed.',
};

// ---------- Cards ----------
const parse = <T>(text: string, fallback: T): T => { try { return JSON.parse(text) as T; } catch { return fallback; } };

export function cardView(row: any, viewerId: number, s: ExecSettings = execSettings()): CardView {
  const risk = row.risk === 'high' ? 'high' : 'normal';
  const needsReason = Boolean(row.needs_reason);
  const extra = parse<{ warnings?: unknown }>(row.result, {});
  const owner = get<{ role: string }>('SELECT role FROM users WHERE id = ?', row.user_id);
  return {
    id: row.id,
    key: row.user_id === viewerId ? row.confirm_key : '',
    tool: row.tool,
    label: writeToolByName(row.tool)?.label ?? row.tool,
    summary: row.summary,
    question: row.question,
    records: parse(row.records, []),
    count: row.record_count,
    risk,
    needs_reason: needsReason,
    warnings: Array.isArray(extra.warnings) ? extra.warnings.map(String) : [],
    status: row.status,
    expires_at: row.expires_at,
    outcome: row.outcome,
    voice_ok: s.voice_confirm && risk === 'normal' && !needsReason,
    // A command an admin set to "admin must approve changes" (Release D) routes like a high-risk change.
    needs_approval: (risk === 'high' || Boolean(row.force_approval)) && owner?.role !== 'admin',
  };
}

/** Every text on a card passes through the detail scrubber, whatever the tool built. */
function cleanPrepared(p: Prepared): Prepared {
  return {
    ...p,
    summary: clean(p.summary).slice(0, 400),
    records: p.records.map((r) => ({
      ...r, name: clean(r.name).slice(0, 120),
      ...(r.from !== undefined ? { from: clean(r.from).slice(0, 120) } : {}),
      ...(r.to !== undefined ? { to: clean(r.to).slice(0, 120) } : {}),
      ...(r.note !== undefined ? { note: clean(r.note).slice(0, 300) } : {}),
    })),
    warnings: p.warnings.map((w) => clean(w).slice(0, 300)),
    ...(p.noop !== undefined ? { noop: clean(p.noop) } : {}),
  };
}

/** Cards past their time. Called lazily wherever cards are read, and by the scheduler's tick. */
export function expireDue() {
  const now = nowIso();
  return run(`UPDATE ai_pending_actions SET status = 'expired', outcome = ?, decided_at = ? WHERE status IN ('pending','awaiting_approval') AND expires_at <= ?`, EXPIRED, now, now).changes;
}

/** Scheduler tick: expire old cards; a change still "running" after 15 minutes is marked failed (we cannot confirm it). */
export function sweepAiActions() {
  const expired = expireDue();
  let stuck = 0;
  const cutoff = minutesFromNow(-15);
  for (const row of all<any>(`SELECT * FROM ai_pending_actions WHERE status = 'running' AND COALESCE(approved_at, decided_at, created_at) <= ?`, cutoff)) {
    // decided_at moves to now so the next question's state line reports it; the chat gets the same honest line.
    tx(() => {
      const r = run(`UPDATE ai_pending_actions SET status = 'failed', outcome = ?, error = ?, decided_at = ? WHERE id = ? AND status = 'running'`,
        UNCONFIRMED, UNCONFIRMED, nowIso(), row.id);
      if (r.changes !== 1) return;
      stuck++;
      appendOutcome(row.conversation_id, UNCONFIRMED);
    });
  }
  return { expired, stuck };
}

// ---------- Limits ----------
const IST_DAY = `datetime(date('now', '+330 minutes'), '-330 minutes')`;

function assertDailyLimit(userId: number, s: ExecSettings) {
  if (!s.max_writes_per_user_day) return;
  const n = get<{ n: number }>(`SELECT COUNT(*) n FROM ai_pending_actions WHERE user_id = ? AND status IN ('running','done','awaiting_approval') AND decided_at >= ${IST_DAY}`, userId)!.n;
  if (n >= s.max_writes_per_user_day) throw new HttpError(429, "You have reached today's limit of changes through the AI.");
}

// ---------- Provenance: which leads and people a proposal may touch ----------
export interface Provenance {
  /** The employee's own words for this question. */
  message: string;
  /** The lead open on screen. */
  leadOnScreen?: number;
  /** Ids returned by look-ups earlier in this same answer. */
  seenLeads: Set<number>;
  seenPeople: Set<number>;
}

export const newProvenance = (message: string, leadOnScreen?: number): Provenance => ({ message, leadOnScreen, seenLeads: new Set(), seenPeople: new Set() });

/** Collects lead and person ids from a look-up's own result (database columns, never free text). */
export function collectSeenIds(toolName: string, data: unknown, prov: Provenance) {
  const addTo = (set: Set<number>, v: unknown) => { if (typeof v === 'number' && Number.isInteger(v) && v > 0) set.add(v); };
  const walk = (v: unknown, parentKey: string, depth: number) => {
    if (depth > 8 || !v || typeof v !== 'object') return;
    if (Array.isArray(v)) { for (const x of v) walk(x, parentKey, depth + 1); return; }
    for (const [k, x] of Object.entries(v)) {
      if (k === 'lead_id') addTo(prov.seenLeads, x);
      else if (k === 'owner_id' || k === 'user_id' || k === 'host_id') addTo(prov.seenPeople, x);
      else if (k === 'id' && (parentKey === 'leads' || parentKey === 'lead')) addTo(prov.seenLeads, x);
      else if (k === 'id' && toolName === 'get_team_performance') addTo(prov.seenPeople, x);
      else if (k === 'id' && parentKey === 'people') addTo(prov.seenPeople, x);
      else walk(x, k, depth + 1);
    }
  };
  if (toolName === 'get_lead_details' && data && typeof data === 'object') addTo(prov.seenLeads, (data as { id?: unknown }).id);
  walk(data, '', 0);
}

const escapeRe = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

const NOT_AN_ID_AFTER = /^\s*(?:(?:lakhs?|lacs?|l|cr|crores?|k|rs|rupees?|am|pm|mins?|minutes?|hrs?|hours?|days?|weeks?|months?|years?|baje)(?![\p{L}\p{N}])|%|बजे|लाख|करोड़|दिन|मिनट|तास|वाजता)/iu;
/** Numbers in the employee's own words that may name a lead. */
export function saidLeadIds(message: string): Set<number> {
  const ids = new Set<number>();
  for (const m of message.matchAll(/(?<![\p{L}\p{N}\-/:.])(#?)(\d{1,9})(?![\p{N}\-/:]|\.\d)/gu)) {
    const rest = message.slice((m.index ?? 0) + m[0].length);
    if (!m[1] && NOT_AN_ID_AFTER.test(rest)) continue;
    ids.add(Number(m[2]));
  }
  return ids;
}

function checkProvenance(user: SessionUser, tool: WriteTool, args: unknown, prov: Provenance) {
  const { leads, people } = tool.targets(args);
  // Ids typed by the employee ("lead 123", "#123"); a name alone is not enough for a lead.
  // Only numbers that can be a lead id count: not part of a date or time (2026-12-05, 10:30), and not an amount or
  // a time span (50 lakh, 3 days, 5 baje). A lead id written as #123 always counts.
  const said = saidLeadIds(prov.message);
  for (const leadId of leads) {
    if (leadId !== prov.leadOnScreen && !said.has(leadId) && !prov.seenLeads.has(leadId)) throw new HttpError(400, 'Tell me which lead you mean (search for it first).');
  }
  if (!people.length) return;
  const known = new Set<number>([user.id, ...managerChain(user.id), ...teamOf(user.id), ...(allowedAssignees(user) ?? []), ...prov.seenPeople]);
  let named: Set<number> | null = null;
  for (const personId of people) {
    if (known.has(personId)) continue;
    named ??= new Set(all<{ id: number; name: string }>(`SELECT id, name FROM users WHERE status = 'active'`)
      .filter((u) => u.name.trim().length >= 2 && new RegExp(`(?<![\\p{L}\\p{N}])${escapeRe(u.name.trim())}(?![\\p{L}\\p{N}])`, 'iu').test(prov.message))
      .map((u) => u.id));
    if (!named.has(personId)) throw new HttpError(400, 'Tell me which person you mean (use their name).');
  }
}

// ---------- Proposal (inside an answer) ----------
export interface PendingProposal { tool: WriteTool; prepared: Prepared; callId: string; result: ToolResult }

// Arguments as logged in ai_tool_calls: see storedArgs in scrub.ts (shared with read tools).
export { storedArgs } from './scrub.ts';

/**
 * A change call from the AI: checks and prepares it, writes nothing in the CRM. Never throws: a refusal goes back to the
 * AI as an error result. A prepared change comes back as `proposal`; its card is saved with the answer.
 */
export function proposeChange(user: SessionUser, tool: WriteTool, call: ToolCall, s: ExecSettings, conversationId: number | null, prov: Provenance) {
  const started = Date.now();
  let status = 'proposed';
  let error = '';
  let content = '';
  let proposal: PendingProposal | null = null;
  try {
    const blocked = toolAllowed(user, tool, s);
    if (blocked) { status = 'denied'; throw new HttpError(403, blocked); }
    const parsed = tool.args.safeParse(call.args ?? {});
    if (!parsed.success) { status = 'invalid'; throw new HttpError(400, `Invalid arguments: ${parsed.error.issues.map((i) => `${i.path.join('.') || 'input'} ${i.message}`).join('; ')}`); }
    checkProvenance(user, tool, parsed.data, prov);
    assertDailyLimit(user.id, s);
    const prepared = cleanPrepared(tool.prepare(user, parsed.data, { settings: s }));
    if (prepared.noop) {
      status = 'ok';
      content = JSON.stringify({ status: 'nothing_to_change', reason: prepared.noop });
    } else {
      // Filled in with the card's number when the answer is saved.
      const result: ToolResult = { id: call.id, name: call.name, content: '', isError: false };
      proposal = { tool, prepared, callId: call.id, result };
    }
  } catch (e) {
    if (status === 'proposed') status = 'error';
    error = e instanceof HttpError ? e.message : 'The CRM could not prepare this change.';
    if (!(e instanceof HttpError)) console.error('[ai-exec] prepare failed', call.name, e);
    content = error;
  }
  run('INSERT INTO ai_tool_calls(conversation_id, user_id, tool, args, status, error, result_rows, duration_ms) VALUES(?,?,?,?,?,?,?,?)',
    conversationId, user.id, call.name.slice(0, 60), storedArgs(call.args), status, error.slice(0, 500), proposal ? proposal.prepared.count : null, Date.now() - started);
  const result: ToolResult = proposal ? proposal.result : { id: call.id, name: call.name, content, isError: status !== 'ok' };
  return { result, ok: status === 'ok' || status === 'proposed', proposal };
}

/**
 * Saves the card with the answer (inside its save transaction). The same change still open is reused; a new card makes
 * the older open cards of this conversation `superseded`. Fills in the AI's tool result with the card's number.
 */
export function saveProposal(user: SessionUser, conversationId: number, p: PendingProposal, question: string, s: ExecSettings, job?: { jobId: number; forceApproval: boolean }) {
  const canonical = JSON.stringify(p.prepared.canonicalArgs ?? {});
  const dedupe = sha(`${user.id}|${p.tool.name}|${canonical}`);
  const now = nowIso();
  // Reused only when it is the very same card: this conversation, the same records and the same checks. Its time
  // starts again, as for a new card. Anything else gets a new card (and the old one is superseded below).
  let row = get<any>(`SELECT * FROM ai_pending_actions WHERE user_id = ? AND conversation_id = ? AND dedupe_key = ? AND fingerprint = ? AND risk = ? AND needs_reason = ?
    AND status = 'pending' AND expires_at > ? ORDER BY id DESC LIMIT 1`,
  user.id, conversationId, dedupe, p.prepared.fingerprint, p.prepared.highRisk ? 'high' : 'normal', p.prepared.needsReason ? 1 : 0, now);
  if (row) {
    run('UPDATE ai_pending_actions SET expires_at = ? WHERE id = ?', minutesFromNow(s.action_expiry_minutes), row.id);
    row = get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', row.id);
  }
  run(`UPDATE ai_pending_actions SET status = 'superseded', outcome = ?, decided_at = ? WHERE conversation_id = ? AND status = 'pending' AND id != ?`,
    SUPERSEDED, now, conversationId, row?.id ?? 0);
  if (!row) {
    const { id: newId } = run(
      `INSERT INTO ai_pending_actions(conversation_id, user_id, tool, args, summary, records, record_count, fingerprint, risk, needs_reason, question, status, confirm_key, dedupe_key, expires_at, result)
       VALUES(?,?,?,?,?,?,?,?,?,?,?,'pending',?,?,?,?)`,
      conversationId, user.id, p.tool.name, canonical, p.prepared.summary, JSON.stringify(p.prepared.records), p.prepared.count, p.prepared.fingerprint,
      p.prepared.highRisk ? 'high' : 'normal', p.prepared.needsReason ? 1 : 0, clean(question).slice(0, 200), randomBytes(24).toString('base64url'), dedupe,
      minutesFromNow(s.action_expiry_minutes), JSON.stringify({ warnings: p.prepared.warnings }),
    );
    row = get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', newId);
  }
  if (job) {
    // Made by a command run (Release D): the job waits for this card. An approval rule is only ever made stricter.
    run('UPDATE ai_pending_actions SET job_id = ?, force_approval = MAX(force_approval, ?) WHERE id = ?', job.jobId, job.forceApproval ? 1 : 0, row.id);
    row = get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', row.id);
  }
  p.result.content = JSON.stringify({ status: 'waiting_for_employee', action_id: row.id, summary: row.summary, count: row.record_count, note: WAITING_NOTE });
  return row;
}

/** Cards of one conversation, for redrawing a past chat. */
export function conversationActions(user: SessionUser, conversationId: number): CardView[] {
  expireDue();
  const s = execSettings();
  return all<any>('SELECT * FROM ai_pending_actions WHERE conversation_id = ? AND user_id = ? ORDER BY id', conversationId, user.id).map((r) => cardView(r, user.id, s));
}

/**
 * The note added to each new question: open cards of this conversation, and outcomes decided since the previous question.
 * It comes from the database, so the AI always knows what really happened.
 */
export function actionStateNote(conversationId: number): string {
  expireDue();
  const safe = (t: unknown) => hideDetails(String(t ?? '')).replace(/[\]\r\n]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 160).replace(/[.\s]+$/, '');
  let note = '';
  for (const a of all<any>(`SELECT id, summary, status FROM ai_pending_actions WHERE conversation_id = ? AND status IN ('pending','awaiting_approval') ORDER BY id`, conversationId)) {
    note += a.status === 'pending'
      ? ` Waiting for the employee's Yes on action #${a.id}: ${safe(a.summary)}.`
      : ` Action #${a.id} is waiting for an admin's approval: ${safe(a.summary)}.`;
  }
  const lastQuestion = get<{ at: string | null }>(`SELECT MAX(created_at) at FROM ai_messages WHERE conversation_id = ? AND role = 'user'`, conversationId)?.at;
  if (lastQuestion) {
    const decided = all<any>(`SELECT id, status, outcome FROM ai_pending_actions WHERE conversation_id = ? AND status IN ('done','failed','cancelled','expired','stale','rejected')
      AND MAX(COALESCE(approved_at, ''), COALESCE(decided_at, '')) >= ? ORDER BY id`, conversationId, lastQuestion);
    for (const a of decided) note += ` Action #${a.id}: ${a.status} — ${safe(a.outcome)}.`;
  }
  return note;
}

// ---------- After the Yes ----------
/** The CRM's own line in the conversation: what really happened. */
export function appendOutcome(conversationId: number | null, text: string) {
  if (!conversationId || !get('SELECT 1 AS x FROM ai_conversations WHERE id = ?', conversationId)) return;
  run('INSERT INTO ai_messages(conversation_id, role, content, provider) VALUES(?, ?, ?, ?)', conversationId, 'assistant',
    JSON.stringify({ turn: { role: 'assistant', text, calls: [], provider: 'crm', raw: null }, display: text }), '');
  run("UPDATE ai_conversations SET updated_at = datetime('now') WHERE id = ?", conversationId);
}

const recordIds = (row: any) => parse<Prepared['records']>(row.records, []).map((r) => (r.lead_id ? `lead ${r.lead_id}` : r.user_id ? `user ${r.user_id}` : '')).filter(Boolean);

function logOutcome(row: any, actor: Actor, status: 'done' | 'failed', error: string, started: number) {
  run('INSERT INTO ai_tool_calls(conversation_id, user_id, tool, args, status, error, result_rows, duration_ms) VALUES(?,?,?,?,?,?,?,?)',
    row.conversation_id, row.user_id, row.tool, storedArgs(parse(row.args, {})), status, error.slice(0, 500), row.record_count, Date.now() - started);
  // Ids and the tool only: no note or message text.
  audit({ user: actor.user, ip: actor.ip }, `ai.action.${row.tool}`, 'ai_action', row.id, `action #${row.id}; ${status}; ${recordIds(row).slice(0, 60).join(', ') || 'no records'}`.slice(0, 1000));
}

/** Ends a card without running it (stale, failed checks, rejected...), only from the status it had. */
function settle(row: any, from: string[], status: string, text: string, by: { userId?: number; via?: string } = {}) {
  const r = run(`UPDATE ai_pending_actions SET status = ?, outcome = ?, error = ?, decided_by = COALESCE(decided_by, ?), decided_at = COALESCE(decided_at, ?), decided_via = CASE WHEN decided_via = '' THEN ? ELSE decided_via END
    WHERE id = ? AND status IN (${from.map(() => '?').join(',')})`,
  status, text, status === 'failed' ? text : '', by.userId ?? null, nowIso(), by.via ?? '', row.id, ...from);
  if (r.changes) appendOutcome(row.conversation_id, text);
  return r.changes > 0;
}

const freshRow = (rowId: number) => get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', rowId);

type Recheck = { ok: true; args: any; prepared: Prepared } | { ok: false; status: 'failed' | 'stale'; text: string };

/** Prepares the stored change again as `user` is now (no provenance check), and compares the records with the card. */
function reprepare(user: SessionUser, row: any, tool: WriteTool, s: ExecSettings): Recheck {
  try {
    const parsed = tool.args.safeParse(parse(row.args, {}));
    if (!parsed.success) return { ok: false, status: 'failed', text: 'The CRM could not prepare this change. Nothing was changed.' };
    const prepared = cleanPrepared(tool.prepare(user, parsed.data, { settings: s }));
    if (prepared.noop || prepared.fingerprint !== row.fingerprint) return { ok: false, status: 'stale', text: STALE };
    return { ok: true, args: parsed.data, prepared };
  } catch (e) {
    if (!(e instanceof HttpError)) {
      console.error('[ai-exec] re-check failed', row.tool, e);
      return { ok: false, status: 'failed', text: 'The CRM could not prepare this change. Nothing was changed.' };
    }
    const text = e.status === 404 && /Lead not found/i.test(e.message) ? 'This lead is no longer in your list. Nothing was changed.' : e.message;
    return { ok: false, status: 'failed', text };
  }
}

/**
 * Runs the change. A synchronous change claims the card, runs the service and records the outcome in ONE transaction
 * (nothing is awaited in between). An async one (sending a report) is claimed as `running`, awaited, then recorded.
 */
async function runCommit(actor: Actor, row: any, tool: WriteTool, args: any, prepared: Prepared, reason: string, claim: { sql: string; params: (string | number | null)[]; from: string }) {
  const started = Date.now();
  const warnings = parse<{ warnings?: string[] }>(row.result, {}).warnings ?? [];
  const finish = (out: Outcome) => {
    const status = out.ok ? 'done' : 'failed';
    const text = clean(out.text).slice(0, 1000);
    const r = run(`UPDATE ai_pending_actions SET status = ?, result = ?, outcome = ?, error = ? WHERE id = ? AND status = 'running'`,
      status, JSON.stringify({ warnings, outcome: out.result ?? null }), text, out.ok ? '' : text, row.id);
    if (r.changes !== 1) {
      // The sweeper already marked it failed ("could not confirm"): the card and the chat keep saying that. The late
      // result is only logged, so nobody is told two different things.
      console.warn('[ai-exec] late result for a change already marked failed', row.id, status);
      return;
    }
    appendOutcome(row.conversation_id, text);
    logOutcome(row, actor, status, out.ok ? '' : text, started);
  };
  const failure = (e: unknown, nothingChanged: boolean) => {
    if (!(e instanceof HttpError)) console.error('[ai-exec] change failed', row.tool, e);
    return e instanceof HttpError ? e.message : nothingChanged ? 'The CRM could not do this. Nothing was changed.' : 'The CRM could not do this.';
  };

  if (tool.async) {
    if (run(claim.sql, ...claim.params).changes !== 1) throw new HttpError(409, DEAD.running);
    let out: Outcome;
    try { out = await tool.commit(actor, args, prepared, { reason }); } catch (e) { out = { ok: false, text: failure(e, false), result: null }; }
    tx(() => finish(out));
    return;
  }

  let claimed = false;
  try {
    tx(() => {
      if (run(claim.sql, ...claim.params).changes !== 1) throw new HttpError(409, DEAD.running);
      claimed = true;
      const out = tool.commit(actor, args, prepared, { reason });
      if (out instanceof Promise) throw new Error('A change that sends something must be marked async.');
      finish(out);
    });
  } catch (e) {
    if (!claimed) throw e;
    // Rolled back: the card is back where it was, so it is marked failed from there.
    const text = failure(e, true);
    if (settle(row, [claim.from], 'failed', text, { userId: actor.user.id })) logOutcome(row, actor, 'failed', text, started);
  }
}

/** The card, if it is this person's and the key matches. Anything else looks missing. */
export function ownAction(user: SessionUser, actionId: number, key?: unknown) {
  const row = Number.isInteger(actionId) ? get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', actionId) : undefined;
  if (!row || row.user_id !== user.id) throw new HttpError(404, NOT_FOUND);
  if (key !== undefined) {
    const a = Buffer.from(String(row.confirm_key));
    const b = Buffer.from(String(key ?? ''));
    if (a.length !== b.length || !timingSafeEqual(a, b)) throw new HttpError(404, NOT_FOUND);
  }
  return row;
}

export function getAction(user: SessionUser, actionId: number) {
  expireDue();
  return { action: cardView(ownAction(user, actionId), user.id) };
}

export interface ConfirmInput { key: string; via: 'tap' | 'voice'; reason?: string; typed_count?: number }

/** The employee's Yes. Everything is checked again as they are now; the change runs only if nothing moved since the card. */
export async function confirmAction(user: SessionUser, actionId: number, input: ConfirmInput, ip?: string): Promise<{ action: CardView; replayed?: true }> {
  const s = execSettings();
  const row = ownAction(user, actionId, input.key);
  const view = () => cardView(freshRow(row.id), user.id, s);
  if (row.status === 'done' || row.status === 'failed') return { action: cardView(row, user.id, s), replayed: true };
  if (row.status !== 'pending') throw new HttpError(409, DEAD[row.status] ?? 'This card can no longer be confirmed.');
  if (row.expires_at <= nowIso()) {
    run(`UPDATE ai_pending_actions SET status = 'expired', outcome = ?, decided_at = ? WHERE id = ? AND status = 'pending'`, EXPIRED, nowIso(), row.id);
    throw new HttpError(410, EXPIRED);
  }
  const card = cardView(row, user.id, s);
  if (input.via === 'voice' && !card.voice_ok) throw new HttpError(400, 'Please confirm this one on screen.');
  if (card.risk === 'high' && input.typed_count !== row.record_count) throw new HttpError(400, 'Type the number of records to confirm.');
  const reason = String(input.reason ?? '').trim().slice(0, 300);
  if (card.needs_reason && reason.length < 5) throw new HttpError(400, 'Type a reason of at least 5 characters.');

  const tool = writeToolByName(row.tool);
  if (!tool) { settle(row, ['pending'], 'failed', 'This change is no longer offered. Nothing was changed.', { userId: user.id, via: input.via }); return { action: view() }; }
  const blocked = toolAllowed(user, tool, s);
  if (blocked) throw new HttpError(403, blocked);
  assertDailyLimit(user.id, s);
  const check = reprepare(user, row, tool, s);
  if (!check.ok) { settle(row, ['pending'], check.status, check.text, { userId: user.id, via: input.via }); return { action: view() }; }
  // The rules may be stricter now (a lower high-risk threshold, a protected lead): the card's own checks no longer fit.
  if (moreRisky(row, check.prepared)) { settle(row, ['pending'], 'stale', RISK_UP, { userId: user.id, via: input.via }); return { action: view() }; }

  if (card.needs_approval) {
    // High risk from someone who is not an admin: the Yes sends it to the admins. Nothing changes in the CRM yet.
    const until = new Date(Date.now() + s.approval_expiry_hours * 3600000).toISOString().slice(0, 19).replace('T', ' ');
    const claimed = run(`UPDATE ai_pending_actions SET status = 'awaiting_approval', expires_at = ?, decided_by = ?, decided_at = ?, decided_via = ?, reason = ? WHERE id = ? AND status = 'pending'`,
      until, user.id, nowIso(), input.via, reason, row.id);
    if (claimed.changes !== 1) throw new HttpError(409, DEAD.running);
    for (const a of all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`)) notifyUrgent(a.id, 'AI change waiting for approval', '', '/ai-center#approvals');
    audit({ user, ip }, 'ai.action.requested', 'ai_action', row.id, `action #${row.id}; ${row.tool}; ${row.record_count} records`);
    appendOutcome(row.conversation_id, "Sent to an admin for approval. Nothing has changed yet.");
    return { action: view() };
  }

  const actor: Actor = { user, ip, via: 'ai', actionId: row.id };
  await runCommit(actor, row, tool, check.args, check.prepared, reason, {
    sql: `UPDATE ai_pending_actions SET status = 'running', decided_by = ?, decided_at = ?, decided_via = ?, reason = ? WHERE id = ? AND status = 'pending'`,
    params: [user.id, nowIso(), input.via, reason, row.id],
    from: 'pending',
  });
  return { action: view() };
}

/** The employee's No. A card waiting for Yes or for approval is cancelled; any other card is returned as it is. */
export function cancelAction(user: SessionUser, actionId: number, key: unknown, via: 'tap' | 'voice' = 'tap') {
  const row = ownAction(user, actionId, key);
  if (row.status === 'pending' || row.status === 'awaiting_approval') settle(row, ['pending', 'awaiting_approval'], 'cancelled', CANCELLED, { userId: user.id, via });
  return { action: cardView(freshRow(row.id), user.id) };
}

// ---------- Admin approval ----------
export function listApprovals(admin: SessionUser) {
  expireDue();
  const s = execSettings();
  return all<any>(`SELECT a.*, u.name AS requester_name FROM ai_pending_actions a JOIN users u ON u.id = a.user_id WHERE a.status = 'awaiting_approval' ORDER BY a.id`)
    .map((r) => ({ ...cardView(r, admin.id, s), key: '', requester_id: r.user_id, requester_name: clean(r.requester_name) }));
}

function approvalRow(actionId: number) {
  expireDue();
  const row = Number.isInteger(actionId) ? get<any>('SELECT * FROM ai_pending_actions WHERE id = ?', actionId) : undefined;
  if (!row) throw new HttpError(404, NOT_FOUND);
  if (row.status !== 'awaiting_approval') throw new HttpError(409, row.status === 'expired' ? EXPIRED : 'This change was already handled.');
  return row;
}

const approvalView = (rowId: number, adminId: number) => ({ ...cardView(freshRow(rowId), adminId), key: '' });

/** An admin approves: the change is checked and run AS THE PERSON WHO ASKED (an admin cannot widen their reach). */
export async function approveAction(admin: SessionUser, actionId: number, ip?: string) {
  const s = execSettings();
  const row = approvalRow(actionId);
  const tell = () => {
    const r = freshRow(row.id);
    notify(row.user_id, r.status === 'done' ? 'Your AI change was approved and done' : 'Your AI change was not done', r.outcome, '');
  };
  audit({ user: admin, ip }, 'ai.action.approved', 'ai_action', row.id, `action #${row.id}; ${row.tool}; requested by user ${row.user_id}`);
  const requester = userById(row.user_id);
  const tool = writeToolByName(row.tool);
  // The change runs as the person who asked, so they must still be allowed to use the assistant at all.
  const blocked = !requester ? 'The person who asked is no longer active.'
    : !requester.permissions.includes('ai.use') ? 'The person who asked may no longer use the AI assistant.'
      : !tool ? 'This change is no longer offered.' : toolAllowed(requester, tool, s);
  if (blocked || !requester || !tool) {
    settle(row, ['awaiting_approval'], 'failed', blocked ?? 'The CRM could not do this.', {});
    run('UPDATE ai_pending_actions SET approved_by = ?, approved_at = ? WHERE id = ?', admin.id, nowIso(), row.id);
    tell();
    return { action: approvalView(row.id, admin.id) };
  }
  const check = reprepare(requester, row, tool, s);
  if (!check.ok || moreRisky(row, check.prepared)) {
    const end = !check.ok ? check : { status: 'stale' as const, text: RISK_UP };
    settle(row, ['awaiting_approval'], end.status, end.text, {});
    run('UPDATE ai_pending_actions SET approved_by = ?, approved_at = ? WHERE id = ?', admin.id, nowIso(), row.id);
    tell();
    return { action: approvalView(row.id, admin.id) };
  }
  const actor: Actor = { user: requester, ip, via: 'ai', actionId: row.id };
  await runCommit(actor, row, tool, check.args, check.prepared, row.reason, {
    sql: `UPDATE ai_pending_actions SET status = 'running', approved_by = ?, approved_at = ? WHERE id = ? AND status = 'awaiting_approval'`,
    params: [admin.id, nowIso(), row.id],
    from: 'awaiting_approval',
  });
  tell();
  return { action: approvalView(row.id, admin.id) };
}

export function rejectAction(admin: SessionUser, actionId: number, note: string | undefined, ip?: string) {
  const row = approvalRow(actionId);
  const why = clean(note ?? '').slice(0, 200).replace(/[.\s]+$/, '');
  const text = `An admin turned this down${why ? `: ${why}` : ''}. Nothing was changed.`;
  const r = run(`UPDATE ai_pending_actions SET status = 'rejected', outcome = ?, approved_by = ?, approved_at = ? WHERE id = ? AND status = 'awaiting_approval'`, text, admin.id, nowIso(), row.id);
  if (r.changes !== 1) throw new HttpError(409, 'This change was already handled.');
  appendOutcome(row.conversation_id, text);
  notify(row.user_id, 'Your AI change was turned down', text, '');
  audit({ user: admin, ip }, 'ai.action.rejected', 'ai_action', row.id, `action #${row.id}; ${row.tool}; requested by user ${row.user_id}`);
  return { action: approvalView(row.id, admin.id) };
}

/** Counts for the Command Center. */
export function actionCounts(since: string) {
  const rows = all<{ status: string; n: number }>(`SELECT status, COUNT(*) n FROM ai_pending_actions WHERE created_at >= datetime('now', ?) GROUP BY status`, since);
  const by = Object.fromEntries(rows.map((r) => [r.status, r.n]));
  return {
    proposed: rows.reduce((s, r) => s + r.n, 0),
    done: by.done ?? 0, failed: by.failed ?? 0, cancelled: by.cancelled ?? 0, expired: by.expired ?? 0, stale: by.stale ?? 0,
    superseded: by.superseded ?? 0, rejected: by.rejected ?? 0, pending: by.pending ?? 0, awaiting_approval: by.awaiting_approval ?? 0, running: by.running ?? 0,
  };
}

/**
 * Retention: once a card's conversation has been deleted (ai_conversations past retention_days), the words that came
 * from the chat go too: the question, the summary and message text, the typed reason, names on the records. Ids,
 * tool, status, counts and who decided stay for the audit trail. Open cards are left alone.
 */
export function scrubOrphanCards() {
  let n = 0;
  const rows = all<any>(`SELECT id, tool, records FROM ai_pending_actions WHERE conversation_id IS NULL AND status NOT IN ('pending','awaiting_approval','running')
    AND (question != '' OR args != '{}' OR reason != '' OR summary != tool)`);
  for (const row of rows) {
    const ids = parse<Prepared['records']>(row.records, []).map((r) => ({
      ...(r.lead_id ? { lead_id: r.lead_id } : {}), ...(r.user_id ? { user_id: r.user_id } : {}), name: '',
    }));
    n += run(`UPDATE ai_pending_actions SET question = '', summary = tool, args = '{}', reason = '', records = ?, result = '{}' WHERE id = ?`, JSON.stringify(ids), row.id).changes;
  }
  return n;
}
