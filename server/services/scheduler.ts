import { syncTemplateStatuses } from './whatsapp.ts';
import { mkdirSync, readdirSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { config } from '../config.ts';
import { all, db, get, getSetting, minutesFromNow, nowIso, run, setSetting } from '../db.ts';
import { alertRules, alertUser, isQuietNow, istHour } from './alerts.ts';
import { broadcast, notify, notifyUrgent } from './core.ts';
import { managerChain } from './hierarchy.ts';
import { sendFeedback } from './metaFeedback.ts';
import { syncMetaLeads } from './metaLeads.ts';
import { assignLead, logActivity, nextTelecaller } from './leads.ts';
import { emailLive, sendMail } from './mail.ts';
import { buildReport, reportPdf, reportWorkbook, summaryLine } from './reports.ts';
import { dataDir } from './secrets.ts';
import { BOOKING_PERSON_SQL, anyShared, heldUntil, isShared, liveTaskSql, partLead, personOf, sharedRules, sharedSql, touchPart, updatePart, type PartFields } from './sharedLeads.ts';
import { formatIst, processQueue, queueCampaign, sendAutomation, sendToStaff } from './whatsapp.ts';
import { runIdleWorkflows } from './workflows.ts';
import { marketingTick } from './marketing/pipeline.ts';
import { purgeOldRecordings } from './recordings.ts';
import { rematchUnmatched } from './phoneCalls.ts';
import { callAiTick } from './callAi.ts';
import { purgeOldTrash } from './callTrash.ts';
import { featureOn } from './workplace.ts';
import { scanActivity } from './watch.ts';
import { callListTick } from './callLists.ts';
import { upgradeScoringOnce } from './scoring.ts';

export function releaseExpiredHolds() {
  const expired = all<any>(`SELECT id FROM units WHERE status = 'Hold' AND hold_until <= ?`, nowIso());
  for (const u of expired) {
    run(`UPDATE units SET status = 'Available', held_by = NULL, hold_until = NULL, lead_id = NULL WHERE id = ?`, u.id);
  }
  if (expired.length) broadcast('inventory');
  return expired.length;
}

/** Fresh enquiries from ads, the website and WhatsApp: the leads that must never wait behind database calling. */
export const FRESH_SOURCES = ['Website', 'Meta Ads', 'Google Ads', 'WhatsApp'] as const;
const freshSql = `l.source IN (${FRESH_SOURCES.map((s) => `'${s}'`).join(', ')}) AND l.call_list_id IS NULL`;

/** Office hours in India time, when first-call alerts go out. Outside them the clock waits for the morning. */
export const slaHours = () => getSetting<{ start: number; end: number }>('sla_hours', { start: 9, end: 21 });

/**
 * The first-call clock for fresh enquiries, in three steps:
 * 1. a warning to the owner 2 minutes before the deadline,
 * 2. the deadline: the owner and their manager are told (this step also covers every other new lead, as before),
 * 3. 5 minutes after the deadline with still no response: every admin and site head is told.
 */
export function checkResponseSla() {
  const minutes = getSetting('sla_minutes', 15);
  const hours = slaHours();
  const hour = new Date(Date.now() + 330 * 60000).getUTCHours();
  const inHours = hour >= hours.start && hour < hours.end; // the two new steps wait for office hours; step 2 works as before

  // 1. Two minutes before the deadline, only for leads that are still inside their window.
  if (inHours && minutes > 2) {
    const soon = all<any>(
      `SELECT l.id, l.name, l.owner_id FROM leads l
       WHERE NOT ${sharedSql('l.id')} AND l.first_response_at IS NULL AND l.sla_warned = 0 AND l.deleted_at IS NULL AND l.stage = 'Not Contacted' AND l.owner_id IS NOT NULL
         AND ${freshSql} AND l.created_at <= ? AND l.created_at > ?`,
      minutesFromNow(-(minutes - 2)), minutesFromNow(-minutes),
    );
    for (const lead of soon) {
      run('UPDATE leads SET sla_warned = 1 WHERE id = ?', lead.id);
      notify(lead.owner_id, 'Call this new lead now', `${lead.name}: the first-call time ends in 2 minutes.`, `/leads/${lead.id}`, { kind: 'new_lead' });
    }
  }

  // 3. Escalation, only for leads that crossed the line in the last half hour of office time. Anything older
  //    (the night's leads, or everything already in the CRM when this went live) is marked as passed, silently:
  //    the owner was already told at step 2, and the work queue shows them. So the morning never brings a flood.
  const escalateAt = minutesFromNow(-(minutes + 5));
  const tooOld = minutesFromNow(-(minutes + 35));
  const ignored = !inHours ? [] : all<any>(
    `SELECT l.id, l.name, l.owner_id, u.name AS owner_name FROM leads l LEFT JOIN users u ON u.id = l.owner_id
     WHERE NOT ${sharedSql('l.id')} AND l.first_response_at IS NULL AND l.sla_alerted = 1 AND l.sla_escalated = 0 AND l.deleted_at IS NULL AND l.stage = 'Not Contacted'
       AND ${freshSql} AND l.created_at <= ? AND l.created_at > ?`,
    escalateAt, tooOld,
  );
  run('UPDATE leads SET sla_escalated = 1 WHERE sla_escalated = 0 AND created_at <= ?', tooOld);
  if (ignored.length) {
    const bosses = all<{ id: number }>(`SELECT id FROM users WHERE role IN ('admin','site_head') AND status = 'active'`);
    for (const lead of ignored) {
      run('UPDATE leads SET sla_escalated = 1 WHERE id = ?', lead.id);
      for (const b of bosses) {
        notifyUrgent(b.id, 'Fresh lead still not called', `${lead.name} (${lead.owner_name ?? 'no owner'}) has waited ${minutes + 5}+ minutes.`, `/leads/${lead.id}`);
      }
    }
  }
  const late = all<any>(
    `SELECT id, name, owner_id FROM leads
     WHERE first_response_at IS NULL AND sla_alerted = 0 AND deleted_at IS NULL AND stage = 'Not Contacted' AND created_at <= ?
       AND call_list_id IS NULL AND NOT ${sharedSql('leads.id')}`,
    minutesFromNow(-minutes),
  );
  // Calling-list numbers are not enquiries: nobody is waiting on them, so they never raise "new lead is waiting".
  run(`UPDATE leads SET sla_alerted = 1 WHERE sla_alerted = 0 AND call_list_id IS NOT NULL AND created_at <= ?`, minutesFromNow(-minutes));
  const managers = all<any>(`SELECT id FROM users WHERE role IN ('admin','sourcing_manager') AND status = 'active'`);
  for (const lead of late) {
    run('UPDATE leads SET sla_alerted = 1 WHERE id = ?', lead.id);
    notifyUrgent(lead.owner_id, 'New lead is waiting', `${lead.name} has had no response for ${minutes} minutes`, `/leads/${lead.id}`);
    const direct = lead.owner_id ? managerChain(lead.owner_id)[0] : undefined;
    for (const m of direct ? [{ id: direct }] : managers) notify(m.id, 'Response time missed', lead.name, `/leads/${lead.id}`);
  }
  return late.length + checkPartSla(minutes, inHours);
}

const msOf = (at: string) => Date.parse(`${at.replace(' ', 'T').slice(0, 19)}Z`);

/**
 * When the first-call clock of a person's part began: when they were given it, or when the queue stopped holding the customer back
 * from them, whichever is later. Null while it is held: nobody is told to hurry while they are made to wait.
 */
function clockStart(leadId: number, userId: number, addedAt: string): number | null {
  if (heldUntil(leadId, userId)) return null;
  const { gap_minutes: gap, daily_limit: limit } = sharedRules();
  const starts = [msOf(addedAt)];
  const calls = all<{ user_id: number; at: string; listed: number }>(
    `SELECT user_id, created_at AS at, NOT EXISTS (SELECT 1 FROM phone_calls p WHERE p.call_id = c.id) AS listed FROM calls c WHERE c.lead_id = ?
     UNION ALL SELECT user_id, datetime(started_at), 1 FROM phone_calls WHERE lead_id = ? AND deleted_at IS NULL AND (type = 'outgoing' OR answered = 1)
     UNION ALL SELECT actor_id, created_at, 0 FROM activities WHERE lead_id = ? AND type = 'call' AND hidden_at IS NULL AND actor_id IS NOT NULL`, leadId, leadId, leadId,
  );
  const others = calls.filter((c) => c.user_id !== userId).map((c) => msOf(c.at));
  if (gap && others.length) starts.push(Math.max(...others) + gap * 60_000);
  // The daily limit was reached yesterday: the wait ended at midnight, India time.
  const midnight = Math.floor((Date.now() + 330 * 60_000) / 86_400_000) * 86_400_000 - 330 * 60_000;
  const yesterday = calls.filter((c) => c.listed && msOf(c.at) < midnight && msOf(c.at) >= midnight - 86_400_000).length;
  if (limit && yesterday >= limit) starts.push(midnight);
  return Math.max(...starts);
}

/** The same three steps for each person on a shared lead, on their own clock. Nobody but the admins hears about anyone outside their own team. */
function checkPartSla(minutes: number, inHours: boolean) {
  if (!anyShared()) return 0;
  const waiting = all<any>(
    `SELECT m.lead_id, m.user_id, m.project_id, m.added_at, m.updated_at, m.sla_warned, m.sla_alerted, m.sla_escalated, l.name, l.source, l.call_list_id, u.name AS person
     FROM lead_members m JOIN leads l ON l.id = m.lead_id JOIN users u ON u.id = m.user_id
     WHERE m.status = 'active' AND m.first_response_at IS NULL AND m.stage = 'Not Contacted' AND l.deleted_at IS NULL AND (m.sla_alerted = 0 OR m.sla_escalated = 0)`,
  );
  let late = 0;
  for (const m of waiting) {
    const start = clockStart(m.lead_id, m.user_id, m.added_at);
    if (start == null) continue;
    const waited = (Date.now() - start) / 60_000;
    const mark = (fields: PartFields) => updatePart(m.lead_id, m.user_id, { ...fields, updated_at: m.updated_at });
    const link = `/leads/${m.lead_id}`;
    if (m.call_list_id != null) { if (waited >= minutes) mark({ sla_warned: 1, sla_alerted: 1, sla_escalated: 1 }); continue; }
    const fresh = (FRESH_SOURCES as readonly string[]).includes(m.source);
    if (inHours && minutes > 2 && fresh && !m.sla_warned && waited >= minutes - 2 && waited < minutes) {
      mark({ sla_warned: 1 });
      notify(m.user_id, 'Call this new lead now', `${m.name}: the first-call time ends in 2 minutes.`, link, { kind: 'new_lead' });
    }
    if (!m.sla_escalated && waited >= minutes + 35) mark({ sla_escalated: 1 });
    else if (!m.sla_escalated && m.sla_alerted && inHours && fresh && waited >= minutes + 5) {
      mark({ sla_escalated: 1 });
      const bosses = all<{ id: number }>(
        `SELECT u.id FROM users u WHERE u.status = 'active' AND (u.role = 'admin' OR (u.role = 'site_head' AND u.data_scope IN ('','projects')
           AND EXISTS (SELECT 1 FROM user_projects up WHERE up.user_id = u.id AND up.project_id = ?)))`, m.project_id ?? 0,
      );
      for (const b of bosses) notifyUrgent(b.id, 'Fresh lead still not called', `${m.name} (${m.person}) has waited ${minutes + 5}+ minutes.`, link);
    }
    if (!m.sla_alerted && waited >= minutes) {
      late += 1;
      mark({ sla_alerted: 1 });
      notifyUrgent(m.user_id, 'New lead is waiting', `${m.name} has had no response for ${minutes} minutes`, link);
      const direct = managerChain(m.user_id)[0];
      for (const boss of direct ? [{ id: direct }] : adminsNow()) notify(boss.id, 'Response time missed', m.name, link);
    }
  }
  return late;
}
const adminsNow = () => all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`);

export async function sendVisitReminders() {
  if (!featureOn('visits')) return; // Site visits switched off in Settings → Features.
  const due = all<any>(
    `SELECT l.*, v.scheduled_at, v.otp, v.id AS visit_id, CASE WHEN ${sharedSql('l.id')} THEN ${personOf('site_visits', 'v')} END AS visit_person FROM site_visits v JOIN leads l ON l.id = v.lead_id
     WHERE v.status IN ('Scheduled','Confirmed') AND v.reminder_sent = 0 AND v.scheduled_at <= ? AND v.scheduled_at > ?`,
    minutesFromNow(1440), nowIso(),
  );
  for (const row of due) {
    // On a shared lead the reminder is about one person's visit: their project, their name, and none once their part is closed.
    const part = isShared(row.id) && row.visit_person ? partLead(row.id, row.visit_person) : null;
    if (isShared(row.id) && part?.part_status !== 'active') continue;
    run('UPDATE site_visits SET reminder_sent = 1 WHERE id = ?', row.visit_id);
    const sent = await sendAutomation('visit_reminder', part ?? row, { visit_time: formatIst(row.scheduled_at), otp: row.otp });
    if (sent) logActivity(row.id, 'whatsapp', 'Site visit reminder sent', '', null, part ? { for: row.visit_person } : {});
  }
}

/** Reminds customers 3 days before a milestone, and alerts the owner once it is overdue. */
export async function sendPaymentReminders() {
  if (!featureOn('payments')) return; // Payment follow-up (or Bookings) switched off. The payments stay.
  const today = nowIso().slice(0, 10);
  const soon = minutesFromNow(3 * 1440).slice(0, 10);
  const due = all<any>(
    `SELECT l.*, p.id AS payment_id, p.label, p.due_date, p.amount_lakhs, p.reminded, ${BOOKING_PERSON_SQL} AS booked_by FROM payments p
     JOIN bookings b ON b.id = p.booking_id JOIN leads l ON l.id = b.lead_id
     WHERE p.paid_at IS NULL AND b.status = 'active' AND p.reminded < 2 AND p.due_date <= ?`,
    soon,
  );
  for (const row of due) {
    if (row.due_date < today) {
      run('UPDATE payments SET reminded = 2 WHERE id = ?', row.payment_id);
      notify(row.booked_by, 'Payment overdue', row.name, `/leads/${row.id}`);
    } else if (row.reminded === 0) {
      run('UPDATE payments SET reminded = 1 WHERE id = ?', row.payment_id);
      const sent = await sendAutomation('payment_reminder', isShared(row.id) && row.booked_by ? partLead(row.id, row.booked_by) ?? row : row, {
        milestone: row.label,
        amount: `₹${row.amount_lakhs} Lakhs`,
        due_date: row.due_date,
      });
      if (sent) logActivity(row.id, 'whatsapp', 'Payment reminder sent', row.label, null, isShared(row.id) && row.booked_by ? { for: row.booked_by } : {});
    }
  }
}

export async function launchScheduledCampaigns() {
  if (!featureOn('campaigns')) return; // Broadcasts switched off: scheduled ones wait, they are not deleted.
  const due = all<any>(`SELECT id FROM wa_campaigns WHERE status = 'approved' AND scheduled_at IS NOT NULL AND scheduled_at <= ?`, nowIso());
  for (const c of due) {
    try {
      queueCampaign(c.id);
    } catch (e) {
      run(`UPDATE wa_campaigns SET status = 'blocked' WHERE id = ?`, c.id);
      console.error(`Campaign ${c.id} was blocked:`, (e as Error).message);
    }
  }
}

/** Warns owners about idle leads, then moves them on if an admin has turned that on. */
export function checkInactiveLeads() {
  const alertDays = getSetting('inactive_alert_days', 3);
  const reassignDays = getSetting('auto_reassign_days', 0);
  const open = `l.deleted_at IS NULL AND l.stage NOT IN ('Booked','Lost','Unqualified','Future Prospect') AND l.owner_id IS NOT NULL AND NOT ${sharedSql('l.id')}`;
  if (alertDays) {
    const idle = all<any>(`SELECT l.id, l.name, l.owner_id FROM leads l WHERE ${open} AND l.inactive_alerted = 0 AND l.last_activity_at <= ?`, minutesFromNow(-alertDays * 1440));
    for (const l of idle) {
      run('UPDATE leads SET inactive_alerted = 1 WHERE id = ?', l.id);
      notify(l.owner_id, 'Lead has gone quiet', `${l.name}: no activity for ${alertDays} days`, `/leads/${l.id}`);
    }
  }
  // Each person on a shared lead goes quiet on their own. Those leads are never moved to someone else here.
  if (alertDays && anyShared()) {
    const quiet = all<any>(
      `SELECT m.lead_id, m.user_id, m.updated_at, l.name FROM lead_members m JOIN leads l ON l.id = m.lead_id
       WHERE m.status = 'active' AND l.deleted_at IS NULL AND m.stage NOT IN ('Booked','Lost','Unqualified','Future Prospect') AND m.inactive_alerted = 0
         AND m.last_activity_at <= ?`, minutesFromNow(-alertDays * 1440),
    );
    for (const m of quiet) {
      if (heldUntil(m.lead_id, m.user_id)) continue;
      updatePart(m.lead_id, m.user_id, { inactive_alerted: 1, updated_at: m.updated_at });
      notify(m.user_id, 'Lead has gone quiet', `${m.name}: no activity for ${alertDays} days`, `/leads/${m.lead_id}`);
    }
  }
  if (reassignDays) {
    const stale = all<any>(
      `SELECT l.id, l.name, l.owner_id, l.project_id, l.language FROM leads l JOIN users u ON u.id = l.owner_id
       WHERE ${open} AND u.role = 'telecaller' AND l.stage IN ('Not Contacted','Contacted') AND l.last_activity_at <= ?`,
      minutesFromNow(-reassignDays * 1440),
    );
    for (const l of stale) {
      const next = nextTelecaller(l.project_id, l.language || undefined, l.owner_id);
      if (!next) continue;
      notify(l.owner_id, 'Lead was reassigned', `${l.name}: no activity for ${reassignDays} days`);
      assignLead(l.id, next.id, next.id, `No activity for ${reassignDays} days`);
    }
  }
}

/** A heads-up shortly before each follow-up, on the phone, in the app and on WhatsApp. */
export function sendFollowUpReminders() {
  const rules = alertRules();
  const due = all<any>(
    `SELECT t.id, t.type, t.owner_id, t.lead_id, t.due_at, l.name FROM tasks t JOIN leads l ON l.id = t.lead_id
     WHERE t.completed_at IS NULL AND t.reminded = 0 AND l.deleted_at IS NULL AND t.due_at <= ? AND t.due_at >= ? AND ${liveTaskSql('t')}`,
    minutesFromNow(rules.reminder_minutes), minutesFromNow(-60),
  );
  for (const t of due) {
    run('UPDATE tasks SET reminded = 1 WHERE id = ?', t.id);
    // The task id rides on the link so the phone treats this push and its own alarm for the task as one alert.
    alertUser(t.owner_id, 'followup', `Follow-up due: ${t.type}`, t.name, `/leads/${t.lead_id}?task=${t.id}`, {
      template: 'staff_followup', vars: { task: t.type, lead: t.name, time: formatIst(t.due_at) },
    });
  }
}

/** The people responsible for someone's follow-ups: managers, and site heads on that project. */
function managersFor(ownerId: number, projectId: number | null) {
  const people = all<{ id: number }>(
    `SELECT u.id FROM users u WHERE u.status = 'active' AND u.id != ? AND (u.role = 'sourcing_manager'
       OR (u.role = 'site_head' AND u.id IN (SELECT user_id FROM user_projects WHERE project_id = ?)))`,
    ownerId, projectId ?? 0,
  );
  return people.length ? people : all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active' AND id != ?`, ownerId);
}

/**
 * Alerts the owner when a follow-up is missed, repeats a limited number of times,
 * then tells their manager. Waits for morning during quiet hours. Follow-ups older
 * than three days appear in the morning summary instead, so upgrades cannot flood anyone.
 */
export function sendOverdueAlerts() {
  const rules = alertRules();
  if (isQuietNow(rules)) return;
  const late = all<any>(
    `SELECT t.id, t.type, t.owner_id, t.lead_id, t.due_at, t.overdue_alerts, t.last_overdue_at, t.escalated, l.name, l.project_id, u.name AS owner_name
     FROM tasks t JOIN leads l ON l.id = t.lead_id JOIN users u ON u.id = t.owner_id
     WHERE t.completed_at IS NULL AND l.deleted_at IS NULL AND u.status = 'active' AND t.due_at < ? AND t.due_at >= ? AND ${liveTaskSql('t')}`,
    nowIso(), minutesFromNow(-3 * 1440),
  );
  const repeatBefore = minutesFromNow(-rules.overdue_repeat_minutes);

  for (const t of late) {
    const repeat = t.overdue_alerts < rules.overdue_max_alerts && (!t.last_overdue_at || t.last_overdue_at <= repeatBefore);
    if (repeat) {
      run('UPDATE tasks SET overdue_alerts = overdue_alerts + 1, last_overdue_at = ? WHERE id = ?', nowIso(), t.id);
      // The lead and the task, so each overdue follow-up is its own alert on the phone (not one replacing the next).
      alertUser(t.owner_id, 'overdue', `Follow-up overdue: ${t.type}`, t.name, `/leads/${t.lead_id}?task=${t.id}`, {
        template: 'staff_overdue', vars: { task: t.type, lead: t.name, time: formatIst(t.due_at) },
      });
    }
    // Climbs one level each time the wait passes, starting with the person's own manager.
    const chain = managerChain(t.owner_id);
    const levels = chain.length || 1;
    const waited = rules.escalate_after_minutes > 0 && t.due_at <= minutesFromNow(-rules.escalate_after_minutes * (t.escalated + 1));
    if (waited && t.escalated < levels) {
      run('UPDATE tasks SET escalated = escalated + 1 WHERE id = ?', t.id);
      const people = chain.length ? [{ id: chain[t.escalated] }] : isShared(t.lead_id) ? adminsNow() : managersFor(t.owner_id, t.project_id);
      for (const m of people) {
        alertUser(m.id, 'team', 'Team follow-up overdue', `${t.owner_name}: ${t.name}, ${t.type}`, `/followups?owner=${t.owner_id}`);
      }
    }
  }
}

/** One message each morning with what is overdue and due today. */
export function sendMorningSummary() {
  const rules = alertRules();
  if (!rules.morning_summary || istHour() < rules.summary_hour || isQuietNow(rules)) return;
  const today = new Date(Date.now() + 5.5 * 3600000).toISOString().slice(0, 10);
  if (getSetting('summary_last', '') === today) return;
  setSetting('summary_last', today);
  const rows = all<any>(
    `SELECT u.id, u.name,
       SUM(t.due_at < ?) AS overdue,
       SUM(t.due_at >= ? AND date(t.due_at, '+330 minutes') = date('now', '+330 minutes')) AS today
     FROM tasks t JOIN users u ON u.id = t.owner_id JOIN leads l ON l.id = t.lead_id
     WHERE t.completed_at IS NULL AND l.deleted_at IS NULL AND u.status = 'active' AND ${liveTaskSql('t')} GROUP BY u.id`,
    nowIso(), nowIso(),
  );
  for (const r of rows) {
    if (!r.overdue && !r.today) continue;
    alertUser(r.id, 'followup', 'Your follow-ups today', `${r.overdue} overdue, ${r.today} due today`, r.overdue ? '/followups' : '/followups?view=today', {
      template: 'staff_summary', vars: { name: r.name.split(' ')[0], overdue: String(r.overdue), today: String(r.today) },
    });
  }
}

/** Up to two gentle template nudges for leads that stopped responding. On a shared lead: when the main person's own part did. */
export async function sendFollowUpDrips() {
  const waitDays = getSetting('drip_wait_days', 3);
  const quietSince = minutesFromNow(-waitDays * 1440);
  // The summary on a shared lead mixes everyone's stage and activity, so there the main person's part is what counts.
  const leads = all<any>(
    `SELECT l.* FROM leads l WHERE l.deleted_at IS NULL AND l.drip_count < 2 AND CASE WHEN ${sharedSql('l.id')}
       THEN EXISTS (SELECT 1 FROM lead_members m WHERE m.lead_id = l.id AND m.user_id = l.owner_id AND m.status = 'active' AND m.stage IN ('Contacted','Did Not Respond') AND m.last_activity_at <= ?)
       ELSE l.stage IN ('Contacted','Did Not Respond') AND l.last_activity_at <= ? END`, quietSince, quietSince,
  );
  for (const lead of leads) {
    // A shared lead's chat is the main person's, so the message is in their name and about their project.
    if (await sendAutomation('follow_up', lead.owner_id ? partLead(lead.id, lead.owner_id) ?? lead : lead)) {
      run('UPDATE leads SET drip_count = drip_count + 1 WHERE id = ?', lead.id);
      if (isShared(lead.id)) touchPart(lead.id, lead.owner_id); // The wait before the next one starts again, as on any other lead.
    }
  }
}

const istNow = () => new Date(Date.now() + 5.5 * 3600000);

/**
 * Sends one report to one person by every enabled route, records each attempt, and returns what was recorded.
 * The report is built with the person's own view, including a scope an admin set for them (data_scope): without it a
 * narrowed person would get a wider report by email than they see on screen.
 */
export async function sendReportTo(userId: number, period: 'daily' | 'weekly'): Promise<{ channel: string; status: string }[]> {
  const u = get<any>('SELECT id, name, email, phone, role, data_scope FROM users WHERE id = ?', userId);
  const runs: { channel: string; status: string }[] = [];
  if (!u) return runs;
  const project_ids = all<any>('SELECT project_id FROM user_projects WHERE user_id = ?', userId).map((p) => p.project_id);
  const report = buildReport({ ...u, project_ids, must_change_password: 0, two_factor: false }, period === 'daily' ? 1 : 7);
  const summary = summaryLine(report);
  const label = period === 'daily' ? 'Daily' : 'Weekly';
  const schedule = getSetting('report_schedule', REPORT_DEFAULTS);
  const record = (channel: string, status: string) => {
    run('INSERT INTO report_runs(period, user_id, channel, status, summary) VALUES(?, ?, ?, ?, ?)', period, userId, channel, status, summary);
    runs.push({ channel, status });
  };

  notify(userId, `${label} report is ready`, summary, '/reports');
  record('app', 'sent');
  if (schedule.email) {
    if (!emailLive()) record('email', 'not set up');
    else {
      try {
        const [xlsx, pdf] = await Promise.all([reportWorkbook(report), reportPdf(report, u.name)]);
        await sendMail({
          to: u.email,
          subject: `Archstone Connect ${label.toLowerCase()} report`,
          text: `${summary}\n\nThe full report is attached.`,
          attachments: [{ filename: 'archstone-report.xlsx', content: xlsx }, { filename: 'archstone-report.pdf', content: pdf }],
        });
        record('email', 'sent');
      } catch (e) {
        record('email', `failed: ${(e as Error).message.slice(0, 120)}`);
      }
    }
  }
  if (schedule.whatsapp) {
    if (!u.phone) record('whatsapp', 'no mobile number');
    else {
      record('whatsapp', await sendToStaff(u.phone, 'staff_report', { period: label, summary }).catch((e) => `failed: ${(e as Error).message.slice(0, 120)}`));
    }
  }
  return runs;
}

export const REPORT_DEFAULTS = { daily: false, weekly: false, hour: 9, email: true, whatsapp: false };

export async function runScheduledReports() {
  if (!featureOn('reports')) return;
  const schedule = getSetting('report_schedule', REPORT_DEFAULTS);
  const now = istNow();
  if (now.getUTCHours() < schedule.hour) return;
  const today = now.toISOString().slice(0, 10);
  const due: ('daily' | 'weekly')[] = [];
  if (schedule.daily && getSetting('report_last_daily', '') !== today) due.push('daily');
  if (schedule.weekly && now.getUTCDay() === 1 && getSetting('report_last_weekly', '') !== today) due.push('weekly');
  if (!due.length) return;
  const people = all<any>(`SELECT id FROM users WHERE role IN ('admin','sourcing_manager','site_head') AND status = 'active'`);
  for (const period of due) {
    setSetting(`report_last_${period}`, today);
    for (const p of people) await sendReportTo(p.id, period);
  }
}

/** Daily copies live on the same disk as the data, so admins are nudged to keep one elsewhere. */
export function remindOffsiteBackup() {
  const week = minutesFromNow(-7 * 1440);
  const last = getSetting<string>('backup_download_last', '');
  const reminded = getSetting<string>('backup_reminded', '');
  if ((last && last > week) || (reminded && reminded > week)) return;
  setSetting('backup_reminded', nowIso());
  const admins = all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`);
  for (const a of admins) alertUser(a.id, 'team', 'Download this week\'s backup', last ? 'Your last offsite copy is over a week old.' : 'You have no offsite copy yet.', '/settings');
}

/** A daily copy of the database, kept for two weeks. */
export function backupDatabase() {
  if (config.dbPath === ':memory:') return;
  const today = nowIso().slice(0, 10);
  if (getSetting('backup_last', '') === today) return;
  const folder = join(dataDir(), 'backups');
  mkdirSync(folder, { recursive: true });
  const target = join(folder, `archstone-${today}.db`);
  rmSync(target, { force: true }); // VACUUM INTO will not overwrite an earlier copy.
  db.exec(`VACUUM INTO '${target.replace(/'/g, "''")}'`);
  setSetting('backup_last', today);
  const old = readdirSync(folder).filter((f) => f.endsWith('.db')).sort().slice(0, -14);
  for (const file of old) rmSync(join(folder, file), { force: true });
}

/** Alerts administrators once when an active company phone that was syncing calls stops checking in past the offline threshold. */
export function checkOfflinePhones() {
  if (!featureOn('calls')) return 0;
  const offlineMins = getSetting<number>('call_offline_minutes', 60);
  const cutoff = minutesFromNow(-offlineMins);
  const alerted = getSetting<Record<string, string>>('call_offline_alerted', {});
  let changed = false;
  let count = 0;

  const devices = all<any>(
    `SELECT d.id, d.name, d.model, d.last_seen_at, d.user_id, u.name AS user_name
     FROM call_devices d JOIN users u ON u.id = d.user_id
     WHERE d.status = 'active' AND u.status = 'active' AND d.deleted_at IS NULL AND d.last_call_sync_at IS NOT NULL`,
  );
  const admins = all<{ id: number }>(`SELECT id FROM users WHERE role = 'admin' AND status = 'active'`);
  for (const d of devices) {
    const key = String(d.id);
    const isOffline = !d.last_seen_at || d.last_seen_at < cutoff;
    if (!isOffline) {
      if (alerted[key]) { delete alerted[key]; changed = true; }
      continue;
    }
    if (alerted[key] === d.last_seen_at) continue;
    alerted[key] = d.last_seen_at || 'never';
    changed = true;
    count += 1;
    const label = `${d.user_name} (${d.name || d.model || 'Phone'}) has not synced for over ${offlineMins} minutes`;
    for (const a of admins) notify(a.id, 'Employee phone stopped syncing', label, '/calls?tab=phones&health=offline');
  }
  if (changed) setSetting('call_offline_alerted', alerted);
  return count;
}

export async function tick() {
  releaseExpiredHolds();
  checkResponseSla();
  checkInactiveLeads();
  sendFollowUpReminders();
  sendOverdueAlerts();
  sendMorningSummary();
  await runIdleWorkflows();
  void syncMetaLeads().catch((e) => console.error('Meta pull failed:', e.message));
  void sendFeedback().catch((e) => console.error('Meta feedback failed:', e.message));
  try { purgeOldRecordings(); } catch (e) { console.error('Recording clean-up failed:', (e as Error).message); }
  try { scanActivity(); } catch (e) { console.error('Security alert check failed:', (e as Error).message); }
  void upgradeScoringOnce().catch((e) => console.error('Scoring upgrade failed:', (e as Error).message)); // runs once, in small batches
  if (featureOn('dialer')) try { callListTick(); } catch (e) { console.error('Calling list top-up failed:', (e as Error).message); }
  try { rematchUnmatched(); } catch (e) { console.error('Call re-match failed:', (e as Error).message); }
  try { purgeOldTrash(); } catch (e) { console.error('Call trash clean-up failed:', (e as Error).message); }
  try { checkOfflinePhones(); } catch (e) { console.error('Phone health check failed:', (e as Error).message); }
  void import('./aiExec/actions.ts').then((m) => m.sweepAiActions()).catch((e) => console.error('AI change sweep failed:', (e as Error).message)); // expire old AI change cards
  void import('./aiExec/jobs.ts').then((m) => m.aiJobsTick()).catch((e) => console.error('AI command runs failed:', (e as Error).message)); // custom command runs (Release D)
  void import('./aiExec/audit.ts').then((m) => m.pruneAiAuditHourly()).catch((e) => console.error('AI history clean-up failed:', (e as Error).message)); // old AI chats and logs, hourly (Release E)
  if (featureOn('calls')) void callAiTick().catch((e) => console.error('Call AI failed:', e.message));
  void marketingTick().catch((e) => console.error('Marketing team failed:', e.message));
  void checkPendingTemplates().catch((e) => console.error('Template status check failed:', e.message));
  await sendVisitReminders();
  await sendPaymentReminders();
  await sendFollowUpDrips();
  await launchScheduledCampaigns();
  await processQueue();
  await runScheduledReports();
  backupDatabase();
  remindOffsiteBackup();
}

let running = false;

/** While a template waits for Meta's review, asks Meta every 15 minutes, in case its webhook does not arrive. */
async function checkPendingTemplates() {
  if (!get('SELECT 1 AS x FROM wa_templates WHERE status = ? LIMIT 1', 'pending')) return;
  const last = getSetting<string>('template_sync_last', '');
  if (last && last > minutesFromNow(-15)) return;
  setSetting('template_sync_last', nowIso());
  await syncTemplateStatuses();
}

/** Runs one pass of the scheduled jobs, never two at once. Returns false if a pass was already running. */
export async function tickOnce() {
  if (running) return false;
  running = true;
  try {
    await tick();
    return true;
  } finally {
    running = false;
  }
}

export function startScheduler() {
  const timer = setInterval(() => tickOnce().catch((e) => console.error('Scheduler error:', e)), 10000);
  timer.unref();
}
