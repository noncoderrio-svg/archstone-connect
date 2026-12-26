import { all, get, minutesFromNow, nowIso, run } from '../db.ts';
import { alertUser } from './alerts.ts';
import { broadcast } from './core.ts';
import { assignLead, logActivity } from './leads.ts';
import { isShared, membersOf, partLead, sharedSql, updatePart } from './sharedLeads.ts';
import { sendBlockers, sendTemplate } from './whatsapp.ts';

export type Trigger = 'lead_created' | 'stage_changed' | 'lead_idle';

interface Rule {
  id: number; name: string; trigger: string; action: string; created_by: number;
  conditions: { source?: string; project_id?: number; temperature?: string; stage?: string; days?: number };
  config: { task_type?: string; after_minutes?: number; label?: string; user_id?: number; text?: string; template_id?: number };
}

const activeRules = (trigger: Trigger) => all<any>('SELECT * FROM workflow_rules WHERE enabled = 1 AND trigger = ?', trigger)
  .map((r): Rule => ({ ...r, conditions: JSON.parse(r.conditions), config: JSON.parse(r.config) }));

function matches(rule: Rule, lead: any) {
  const c = rule.conditions;
  return (!c.source || c.source === lead.source)
    && (!c.project_id || c.project_id === lead.project_id)
    && (!c.temperature || c.temperature === lead.temperature)
    && (!c.stage || c.stage === lead.stage);
}

/** `person`: whose part of a shared lead the rule acts on. `lead` is then that person's own view of it. */
async function perform(rule: Rule, lead: any, person?: number) {
  const { action, config } = rule;
  if (action === 'create_task') {
    const owner = lead.owner_id ?? rule.created_by;
    run('INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, ?, ?, ?)', lead.id, owner, config.task_type || 'Call back', minutesFromNow(config.after_minutes ?? 60), `Created by rule: ${rule.name}`);
  } else if (action === 'add_label') {
    const labels: string[] = JSON.parse(lead.labels);
    if (config.label && !labels.includes(config.label)) {
      if (person != null) updatePart(lead.id, person, { labels: JSON.stringify([...labels, config.label]) });
      else run('UPDATE leads SET labels = ? WHERE id = ?', JSON.stringify([...labels, config.label]), lead.id);
    }
  } else if (action === 'assign_owner') {
    // A shared lead has people, not one owner. Only an admin changes them.
    if (person != null) return false;
    if (config.user_id) assignLead(lead.id, config.user_id, rule.created_by, `Rule: ${rule.name}`);
  } else if (action === 'notify_owner') {
    alertUser(lead.owner_id, 'followup', config.text || rule.name, lead.name, `/leads/${lead.id}`);
  } else if (action === 'send_template') {
    const template = get<any>('SELECT * FROM wa_templates WHERE id = ?', config.template_id ?? 0);
    // The same consent and MahaRERA checks as every other message.
    if (!template || sendBlockers(lead, template).length) return false;
    await sendTemplate(lead, template.id, null);
  }
  return true;
}

/** Runs once per rule, lead and occasion. A rule that fails must never stop the sale. */
async function apply(rule: Rule, leadId: number, occasion: string) {
  const lead = get<any>('SELECT * FROM leads WHERE id = ? AND deleted_at IS NULL', leadId);
  if (!lead || !matches(rule, lead)) return;
  await runOnce(rule, lead, occasion);
}

async function runOnce(rule: Rule, lead: any, occasion: string, person?: number) {
  const { changes } = run('INSERT OR IGNORE INTO workflow_runs(rule_id, lead_id, occasion) VALUES(?, ?, ?)', rule.id, lead.id, occasion);
  if (!changes) return;
  try {
    if (await perform(rule, lead, person)) {
      logActivity(lead.id, 'automation', `Rule ran: ${rule.name}`, '', null, person != null ? { for: person } : {});
      run('UPDATE workflow_rules SET runs = runs + 1, last_run_at = ? WHERE id = ?', nowIso(), rule.id);
      broadcast('leads');
    }
  } catch (e) {
    console.error(`Rule ${rule.id} failed:`, (e as Error).message);
  }
}

/**
 * The same for one person's part of a shared lead: the rule's conditions are checked on `conditions` (their own view unless given).
 * A message to the customer goes once for each stage, whoever's part reaches it first, so nobody gets it five times.
 */
async function applyToPart(rule: Rule, leadId: number, userId: number, occasion: string, conditions?: any) {
  const own = partLead(leadId, userId);
  if (!own || own.deleted_at || own.part_status !== 'active' || !matches(rule, conditions ?? own)) return;
  const once = occasion.replace(/:\d{4}-\d\d-\d\d[ T].*$/, '');
  await runOnce(rule, own, rule.action === 'send_template' ? once : `u${userId}:${occasion}`, userId);
}

/** `userId`: whose stage changed, on a shared lead. */
export async function runWorkflows(trigger: 'lead_created' | 'stage_changed', leadId: number, occasion = '', userId?: number) {
  if (isShared(leadId)) {
    const lead = get<any>('SELECT * FROM leads WHERE id = ? AND deleted_at IS NULL', leadId);
    if (!lead) return;
    for (const rule of activeRules(trigger)) {
      if (trigger === 'stage_changed') { if (userId != null) await applyToPart(rule, leadId, userId, occasion); continue; }
      // A new lead: a message goes once, in the main person's name. Everything else is done for each person.
      const people = rule.action === 'send_template' ? [lead.owner_id] : membersOf(leadId, 'active').map((m) => m.user_id);
      for (const person of people) if (person) await applyToPart(rule, leadId, person, occasion, lead);
    }
    return;
  }
  for (const rule of activeRules(trigger)) await apply(rule, leadId, occasion);
}

export async function runIdleWorkflows() {
  for (const rule of activeRules('lead_idle')) {
    const leads = all<{ id: number; last_activity_at: string }>(
      `SELECT id, last_activity_at FROM leads WHERE deleted_at IS NULL AND stage NOT IN ('Booked','Lost','Unqualified') AND last_activity_at <= ?
         AND NOT ${sharedSql('leads.id')} LIMIT 500`,
      minutesFromNow(-(rule.conditions.days || 3) * 1440),
    );
    // A lead that wakes up and goes quiet again counts as a new occasion.
    for (const lead of leads) await apply(rule, lead.id, lead.last_activity_at);
    // On a shared lead each person goes quiet on their own. A message to the customer waits for the main person's part only.
    const parts = all<{ lead_id: number; user_id: number; last_activity_at: string }>(
      `SELECT m.lead_id, m.user_id, m.last_activity_at FROM lead_members m JOIN leads l ON l.id = m.lead_id
       WHERE l.deleted_at IS NULL ${rule.action === 'send_template' ? 'AND l.owner_id = m.user_id' : ''} AND m.status = 'active' AND m.stage NOT IN ('Booked','Lost','Unqualified') AND m.last_activity_at <= ? LIMIT 500`,
      minutesFromNow(-(rule.conditions.days || 3) * 1440),
    );
    for (const m of parts) await applyToPart(rule, m.lead_id, m.user_id, m.last_activity_at);
  }
}
