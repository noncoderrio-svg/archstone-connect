import { HttpError } from '../auth.ts';
import { all, get, getSetting, nowIso, run, tx } from '../db.ts';
import { alertUser } from './alerts.ts';
import { broadcast, normalizePhone, notify } from './core.ts';
import { matchRoute, nextFromRoute, sharePlan } from './routing.ts';
import { RULE_LINE, isShared, memberOf, membersOf, otherEnd, restoreOwnSide, scorePart, settleConsent, shareNewLead, tagWork, tellAdmins, touchPart, typedConsent, untagWork, updatePart } from './sharedLeads.ts';
import { assignmentExclusions, featureOn } from './workplace.ts';
import { runWorkflows } from './workflows.ts';
import { rescore } from './scoring.ts';

export interface LeadInput {
  name: string;
  phone: string;
  email?: string;
  source: string;
  project_id?: number | null;
  configuration?: string;
  budget_lakhs?: number | null;
  preferred_location?: string;
  timeline?: string;
  notes?: string;
  utm_source?: string;
  utm_campaign?: string;
  adset?: string;
  ad?: string;
  form_name?: string;
  wa_opt_in?: boolean;
  wa_opt_in_source?: string;
  owner_id?: number | null;
  partner_id?: number | null;
}

/**
 * Adds a timeline row and marks the lead as worked. Returns the row's id. `for` matters on shared leads only: the person whose
 * work this is when someone else does it (they read an admin's or their manager's name, else "Office"), or 'everyone' for something the customer did.
 * A row by an admin, or by nobody, with no `for` is read by admins only, except how the customer came in.
 */
export function logActivity(leadId: number, type: string, title: string, body = '', actorId: number | null = null, opts: { for?: number | 'everyone' } = {}): number {
  const { id } = run('INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, ?, ?, ?, ?)', leadId, type, title, body, actorId);
  if (!isShared(leadId)) {
    run('UPDATE leads SET last_activity_at = ?, updated_at = ?, inactive_alerted = 0 WHERE id = ?', nowIso(), nowIso(), leadId);
    return id;
  }
  untagWork('activity', id); // An id can be used again after its row was deleted.
  let whose: number | null = null;
  if (opts.for === 'everyone') touchPart(leadId, 'everyone');
  else if (opts.for != null) {
    if (opts.for !== actorId) tagWork('activity', id, opts.for, leadId);
    touchPart(leadId, whose = opts.for);
  } else {
    const own = memberOf(leadId, actorId);
    if (own && own.status !== 'removed') touchPart(leadId, whose = own.user_id);
    else if (actorId != null && get<{ role: string }>('SELECT role FROM users WHERE id = ?', actorId)?.role === 'admin') {
      run('UPDATE leads SET last_activity_at = ?, updated_at = ? WHERE id = ?', nowIso(), nowIso(), leadId);
    }
  }
  // A line on either end of a hand-off chain is on the lead of the other end too, as the pre-sales and the owner of any other lead
  // both read every line: whoever has the lead reads what is done on the part that was handed over, and the other way round.
  const other = whose != null ? otherEnd(leadId, whose) : undefined;
  if (other) tagWork('activity_seen', id, other.user_id, leadId);
  return id;
}

/** The score, with a reason, source and time for every change: see services/scoring.ts. */
export { rescore } from './scoring.ts';

/**
 * Picks a telecaller: on this project and speaking this language where possible,
 * then by the routing rule (longest wait, or fewest open leads).
 * `among` limits the choice to these people (a manager's team); null or left out means any telecaller, as before.
 */
export function nextTelecaller(projectId?: number | null, language?: string, excludeId?: number, among?: number[] | null) {
  const order = getSetting<string>('routing_mode', 'round_robin') === 'workload'
    ? `(SELECT COUNT(*) FROM leads o WHERE o.owner_id = u.id AND o.deleted_at IS NULL AND o.stage NOT IN ('Booked','Lost','Unqualified')) ASC, u.id ASC`
    : `COALESCE(u.last_assigned_at, '') ASC, u.id ASC`;
  const people = among ? among.filter(Number.isInteger) : null;
  if (people && !people.length) return undefined;
  const within = people ? ` AND u.id IN (${people.join(',')})` : '';
  let skip: number[] = [];
  const pick = (extra: string, ...p: (number | string)[]) =>
    get<{ id: number }>(
      `SELECT u.id FROM users u WHERE u.role = 'telecaller' AND u.status = 'active' AND u.id != ?${within} ${skip.length ? `AND u.id NOT IN (${skip.join(',')})` : ''} ${extra} ORDER BY ${order} LIMIT 1`,
      excludeId ?? 0, ...p,
    );
  const onProject = 'AND u.id IN (SELECT user_id FROM user_projects WHERE project_id = ?)';
  const speaks = `AND (u.languages = '' OR ',' || u.languages || ',' LIKE ?)`;
  const lang = `%,${language},%`;
  // With duty-aware assignment on, people on duty are tried first, then anyone working today, then everyone.
  for (const excluded of assignmentExclusions()) {
    skip = excluded.filter(Number.isInteger);
    const found =
      (projectId && language ? pick(`${onProject} ${speaks}`, projectId, lang) : undefined) ??
      (language ? pick(speaks, lang) : undefined) ??
      (projectId ? pick(onProject, projectId) : undefined) ??
      pick('');
    if (found) return found;
  }
  return undefined;
}

export type IngestResult = { id: number; duplicate: boolean; created: boolean };

/**
 * The one way leads enter the system: website, ads, WhatsApp, imports and
 * manual entry all pass through here, so de-duplication and routing are uniform.
 */
/** `quiet` skips the per-lead "new lead" alert, for bulk files where each person is told once instead. */
export function ingestLead(input: LeadInput, actorId: number | null = null, options: { quiet?: boolean } = {}): IngestResult {
  const phone = normalizePhone(input.phone);
  const result = tx(() => {
    const match = get<any>('SELECT id, owner_id, presales_id, deleted_at, merged_into FROM leads WHERE phone = ?', phone);
    // A merged number belongs to the lead it was merged into.
    const existing = match?.merged_into ? get<any>('SELECT id, owner_id, presales_id, deleted_at FROM leads WHERE id = ?', match.merged_into) : match;
    if (existing && isShared(existing.id)) return enquiredOnShared(existing, input, actorId);
    if (existing) {
      if (existing.deleted_at) run('UPDATE leads SET deleted_at = NULL WHERE id = ?', existing.id);
      if (input.wa_opt_in) grantOptIn(existing.id, input.wa_opt_in_source || input.source);
      if (input.email) run(`UPDATE leads SET email = ? WHERE id = ? AND email = ''`, input.email, existing.id); // Never overwrites one a person may have corrected.
      logActivity(existing.id, 'enquiry', `Enquired again via ${input.source}`, input.notes ?? '', actorId);
      // A calling-list number that enquires through a real channel is a real enquiry now: it shows on the Leads page.
      run('UPDATE leads SET enquired_at = COALESCE(enquired_at, ?) WHERE id = ? AND call_list_id IS NOT NULL', nowIso(), existing.id);
      const owner = existing.owner_id ?? existing.presales_id;
      alertUser(owner, 'new_lead', 'Existing lead enquired again', `${input.name} via ${input.source}`, `/leads/${existing.id}`);
      broadcast('leads');
      return { id: existing.id, duplicate: true, created: false };
    }

    // A campaign mapping decides first. Anything unmapped falls back to the usual routing.
    // Lead routing switched off: its rules are skipped and the lead is shared out the usual way. The rules are kept.
    const route = input.owner_id || !featureOn('routing') ? undefined : matchRoute(input);
    // A rule may give the lead to several people, each with their own part (services/sharedLeads.ts).
    const plan = route ? sharePlan(route) : null;
    const routed = plan ? get<{ id: number; role: string }>('SELECT id, role FROM users WHERE id = ?', plan.mainUserId)! : route ? nextFromRoute(route) : null;
    const projectId = input.project_id ?? route?.project_id ?? null;
    const telecaller = input.owner_id || routed ? undefined : nextTelecaller(projectId);
    const ownerId = input.owner_id ?? routed?.id ?? telecaller?.id ?? null;
    const presalesId = telecaller?.id ?? (routed?.role === 'telecaller' ? routed.id : null);
    const optIn = Boolean(input.wa_opt_in);
    const { id } = run(
      `INSERT INTO leads(name, phone, email, source, project_id, configuration, budget_lakhs, preferred_location, timeline, notes,
         utm_source, utm_campaign, adset, ad, form_name, owner_id, presales_id, wa_opt_in, wa_opt_in_source, wa_opt_in_at, partner_id)
       VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      input.name.trim(), phone, input.email ?? '', input.source, projectId, input.configuration ?? '',
      input.budget_lakhs ?? null, input.preferred_location ?? '', input.timeline ?? '', input.notes ?? '',
      input.utm_source ?? '', input.utm_campaign ?? '', input.adset ?? '', input.ad ?? '', input.form_name ?? '', ownerId, presalesId,
      optIn ? 1 : 0, optIn ? input.wa_opt_in_source || input.source : '', optIn ? nowIso() : null, input.partner_id ?? null,
    );
    if (ownerId && (telecaller || routed)) run('UPDATE users SET last_assigned_at = ? WHERE id = ?', nowIso(), ownerId);
    logActivity(id, 'created', `Lead created from ${input.source}`, input.notes ?? '', actorId);
    if (route && routed && !plan) logActivity(id, 'assign', `${RULE_LINE}${route.name}`, '', actorId);
    if (plan) {
      shareNewLead(id, plan, actorId, { quiet: options.quiet, notes: input.notes ?? '' });
      // The line every lead from a rule has, once, for everyone on it (workSql), by whoever it is by on any other lead. A member of
      // staff who typed the lead in is not named: their "Lead created" line reaches the others without a name too (firstRows).
      const office = actorId == null || get<{ role: string }>('SELECT role FROM users WHERE id = ?', actorId)?.role === 'admin';
      logActivity(id, 'assign', `${RULE_LINE}${route!.name}`, '', office ? actorId : null);
      if (!options.quiet) broadcast('leads');
      return { id, duplicate: false, created: true };
    }
    rescore(id);
    if (!options.quiet) {
      alertUser(ownerId, 'new_lead', 'New lead assigned', `${input.name} · ${input.source}`, `/leads/${id}`, {
        template: 'staff_new_lead', vars: { lead: input.name.trim(), source: input.source },
      });
      broadcast('leads');
    }
    return { id, duplicate: false, created: true };
  });
  if (result.created) void runWorkflows('lead_created', result.id).catch(() => undefined);
  return result;
}

/**
 * A number that is on a shared lead comes in again. From the customer, or entered by an admin: everyone on it hears the usual words.
 * Typed in by a member of staff: the row is theirs alone and they get the same answer as for any lead. Only the admins are told, so
 * a customer standing in the office is not missed.
 */
function enquiredOnShared(lead: { id: number; deleted_at: string | null }, input: LeadInput, actorId: number | null): IngestResult {
  if (lead.deleted_at) run('UPDATE leads SET deleted_at = NULL WHERE id = ?', lead.id);
  const actor = actorId == null ? undefined : get<{ id: number; name: string; role: string }>('SELECT id, name, role FROM users WHERE id = ?', actorId);
  const byCustomer = !actor || actor.role === 'admin';
  // Someone who had deleted the lead on their own side gets it back by typing the number, as with any deleted lead.
  if (!byCustomer) restoreOwnSide({ user: actor }, lead.id, true);
  if (input.wa_opt_in) {
    // A yes a colleague typed in would change the others' page with nothing to explain it, so it is that person's alone.
    if (byCustomer) settleConsent(lead.id);
    if (byCustomer || typedConsent(lead.id, actor.id)) grantOptIn(lead.id, input.wa_opt_in_source || input.source);
  }
  if (input.email) {
    if (byCustomer) run(`UPDATE leads SET email = ? WHERE id = ? AND email = ''`, input.email, lead.id);
    for (const m of membersOf(lead.id, 'on_lead')) if (!m.email && (byCustomer || m.user_id === actorId)) updatePart(lead.id, m.user_id, { email: input.email });
  }
  logActivity(lead.id, 'enquiry', `Enquired again via ${input.source}`, input.notes ?? '', actorId, byCustomer ? { for: 'everyone' } : {});
  if (byCustomer) {
    run('UPDATE leads SET enquired_at = COALESCE(enquired_at, ?) WHERE id = ? AND call_list_id IS NOT NULL', nowIso(), lead.id);
    // Nobody has it open any more: whoever marked it Lost hears it, as on any other lead, and so do the admins. A buyer who comes back is not lost.
    const open = membersOf(lead.id, 'open');
    for (const m of open.length ? open : membersOf(lead.id, 'active')) alertUser(m.user_id, 'new_lead', 'Existing lead enquired again', `${input.name} via ${input.source}`, `/leads/${lead.id}`);
    if (!open.length) tellAdmins(lead.id, 'Existing lead enquired again', `${input.name} via ${input.source}. Nobody is working this lead now.`);
  } else {
    // Whoever types their own lead in hears it, as the owner of any lead does.
    if (memberOf(lead.id, actor.id)?.status === 'active') alertUser(actor.id, 'new_lead', 'Existing lead enquired again', `${input.name} via ${input.source}`, `/leads/${lead.id}`);
    tellAdmins(lead.id, 'Existing lead enquired again', `${input.name} via ${input.source}, entered by ${actor.name}. The other people on this lead were not told.${input.wa_opt_in ? ` ${actor.name} says the customer agreed to WhatsApp.` : ''}`);
  }
  broadcast('leads');
  return { id: lead.id, duplicate: true, created: false };
}

export function grantOptIn(leadId: number, source: string) {
  run(
    `UPDATE leads SET wa_opt_in = 1, wa_opt_in_source = ?, wa_opt_in_at = ?, wa_opted_out_at = NULL WHERE id = ?`,
    source, nowIso(), leadId,
  );
}

/**
 * Changes the stage. On a shared lead it changes one person's part only: `for`, else the person whose view `lead` is, else the actor.
 * `byHand`: someone chose this stage themselves. Without it (a visit, a call result) a booked part stays Booked.
 */
export function changeStage(lead: any, stage: string, actorId: number | null, lostReason = '', opts: { via?: 'screen' | 'ai'; for?: number; byHand?: boolean } = {}) {
  if (isShared(lead.id)) return changePartStage(lead, stage, actorId, lostReason, opts);
  if (stage === lead.stage) return;
  if (stage === 'Lost' && !lostReason) throw new HttpError(400, 'Please choose a lost reason.');
  run('UPDATE leads SET stage = ?, lost_reason = ?, updated_at = ? WHERE id = ?', stage, stage === 'Lost' ? lostReason : '', nowIso(), lead.id);
  logActivity(lead.id, 'stage', viaTitle(`Stage: ${lead.stage} → ${stage}`, opts.via), lostReason, actorId);
  rescore(lead.id);
  broadcast('leads');
  void runWorkflows('stage_changed', lead.id, `${stage}:${nowIso()}`).catch(() => undefined);
}

function changePartStage(lead: any, stage: string, actorId: number | null, lostReason: string, opts: { via?: 'screen' | 'ai'; for?: number; byHand?: boolean }) {
  const viewed = lead.part_id != null ? membersOf(lead.id).find((m) => m.id === lead.part_id)?.user_id : undefined;
  const part = memberOf(lead.id, opts.for ?? viewed ?? actorId);
  if (!part || part.status === 'removed') throw new HttpError(400, 'Choose whose part to change.');
  if (stage === part.stage || (part.stage === 'Booked' && !opts.byHand)) return;
  if (stage === 'Lost' && !lostReason) throw new HttpError(400, 'Please choose a lost reason.');
  // A lead that was handed over has one stage, for its pre-sales and for who has it now, and both read the line and are scored again:
  // see chainOf. updatePart, logActivity and rescore each see to the other end.
  tx(() => {
    updatePart(lead.id, part.user_id, { stage, lost_reason: stage === 'Lost' ? lostReason : '' });
    logActivity(lead.id, 'stage', viaTitle(`Stage: ${part.stage} → ${stage}`, opts.via), lostReason, actorId, { for: part.user_id });
    scorePart(lead.id, part.user_id);
  });
  broadcast('leads');
  // The rules run on this person's own part.
  const forPerson: (trigger: 'stage_changed', leadId: number, occasion: string, userId: number) => Promise<void> = runWorkflows;
  void forPerson('stage_changed', lead.id, `${stage}:${nowIso()}`, part.user_id).catch(() => undefined);
}

/** Records the first human contact, which stops the response-time alert. `userId`: who made it, for their own part of a shared lead. */
export function markResponded(leadId: number, userId?: number | null) {
  run('UPDATE leads SET first_response_at = COALESCE(first_response_at, ?) WHERE id = ?', nowIso(), leadId);
  const part = userId != null ? memberOf(leadId, userId) : undefined;
  if (part && part.status !== 'removed' && !part.first_response_at) updatePart(leadId, part.user_id, { first_response_at: nowIso() });
}

/** The timeline title for a change the AI assistant made after the employee's Yes. Screen titles stay as they are. */
export const viaTitle = (title: string, via?: 'screen' | 'ai') => (via === 'ai' ? `${title} (via AI assistant)` : title);

/**
 * `quiet` skips the per-lead "Lead assigned to you" alert (bulk moves tell each person once instead);
 * `via: 'ai'` marks the timeline row as done through the AI assistant.
 */
export function assignLead(leadId: number, ownerId: number, actorId: number, reason: string, opts: { quiet?: boolean; via?: 'screen' | 'ai' } = {}) {
  // A shared lead has people, not one owner. Moving it here would hand one person's work to another: see movePart and addPeople.
  if (isShared(leadId)) throw new Error('assignLead cannot be used on a shared lead.');
  const user = get<any>(`SELECT id, name, role, status FROM users WHERE id = ?`, ownerId);
  if (!user || user.status !== 'active') throw new HttpError(400, 'That user is not active.');
  run('UPDATE leads SET owner_id = ?, updated_at = ? WHERE id = ?', ownerId, nowIso(), leadId);
  if (user.role === 'telecaller') run('UPDATE leads SET presales_id = ? WHERE id = ?', ownerId, leadId);
  logActivity(leadId, 'assign', viaTitle(`Assigned to ${user.name}`, opts.via), reason, actorId);
  if (!opts.quiet) {
    const lead = get<any>('SELECT name FROM leads WHERE id = ?', leadId);
    alertUser(ownerId, 'new_lead', 'Lead assigned to you', lead?.name ?? '', `/leads/${leadId}`);
  }
  broadcast('leads');
}

export const openTaskCount = (userId: number) =>
  all('SELECT id FROM tasks WHERE owner_id = ? AND completed_at IS NULL', userId).length;
