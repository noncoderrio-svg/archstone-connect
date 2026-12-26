// A short note from one employee to their manager or their team, added to the recipients' notifications (the bell, and a
// phone alert when their settings allow). New with the AI assistant (Release C); there is no screen for it yet.
// Who may write to whom: anyone to their own managers; a person with reports also to their team; an admin to anyone active.
// Phone numbers, emails and ID numbers never travel in these notes.
import { HttpError, userById } from '../auth.ts';
import { all, get } from '../db.ts';
import { alertUser } from './alerts.ts';
import { audit, type Actor } from './core.ts';
import { managerChain, teamOf } from './hierarchy.ts';
import { seesPerson, viewLead, workPeople } from './sharedLeads.ts';
import { hideDetails } from './aiExec/scrub.ts';

export const MAX_RECIPIENTS = 25;
const HIDDEN = /\[(number|email|ID) hidden\]/;

export type Relation = 'manager' | 'team' | 'any';

export interface StaffMessagePlan {
  recipients: { id: number; name: string; relation: Relation }[];
  title: string;
  body: string;
  link: string;
  /** A lead was named, but the speaker or a recipient cannot see it, so the note goes without the link. */
  link_dropped: boolean;
}

const aiNote = (actor: Actor) => (actor.via === 'ai' && actor.actionId ? `; AI action #${actor.actionId}` : '');

/**
 * Who something from this person may go to (a note, or a report since Release D): their nearest manager, or chosen
 * people who are their managers or their team (an admin: anyone active). Never themselves. Every check, no writes.
 */
export function resolveStaffRecipients(actor: Actor, to: 'manager' | number[]): StaffMessagePlan['recipients'] {
  const { user } = actor;
  const chain = managerChain(user.id);
  let ids: number[];
  if (to === 'manager') {
    if (!chain.length) throw new HttpError(400, 'You have no manager set. Ask an admin to set one.');
    ids = [chain[0]];
  } else {
    ids = [...new Set(to.map(Number))];
    if (!ids.length) throw new HttpError(400, 'Choose who gets the message.');
    if (ids.length > MAX_RECIPIENTS) throw new HttpError(400, `Send to at most ${MAX_RECIPIENTS} people at a time.`);
  }
  const team = teamOf(user.id);
  const relationOf = (id: number): Relation => (chain.includes(id) ? 'manager' : team.includes(id) ? 'team' : 'any');
  const allowed = (id: number) => id !== user.id && (user.role === 'admin' || chain.includes(id) || (team.length > 0 && team.includes(id)));
  if (!ids.every(allowed)) throw new HttpError(403, 'You can message only your manager and your team.');
  const people = all<{ id: number; name: string }>(
    `SELECT id, name FROM users WHERE status = 'active' AND id IN (${ids.map(() => '?').join(',')})`, ...ids,
  );
  if (people.length !== ids.length) throw new HttpError(400, 'Choose people whose accounts are active.');
  const names = new Map(people.map((p) => [p.id, p.name]));
  return ids.map((id) => ({ id, name: names.get(id)!, relation: relationOf(id) }));
}

/** Checks who the note goes to and what it says. Every check, no writes. */
export function planStaffMessage(actor: Actor, input: { to: 'manager' | number[]; text: string; leadId?: number | null }): StaffMessagePlan {
  const { user } = actor;
  const recipients = resolveStaffRecipients(actor, input.to);

  const trimmed = String(input.text ?? '').trim();
  if (trimmed.length < 2 || trimmed.length > 300) throw new HttpError(400, 'Write a message of 2 to 300 characters.');
  const body = hideDetails(trimmed);
  if (HIDDEN.test(body)) throw new HttpError(400, 'Write the message without phone numbers, emails or ID numbers.');

  let link = '';
  let linkDropped = false;
  if (input.leadId) {
    const seen = (who: Parameters<typeof viewLead>[0] | null) => {
      if (!who) return null;
      try { return viewLead(who, Number(input.leadId)); } catch { return null; }
    };
    const own = seen(user);
    // On a shared lead a receiver may be able to open it only because they work it themselves. When the sender may not know
    // that, the link is left out, as it would be on any other lead.
    const mayKnow = (r: { id: number }) => {
      const to = userById(r.id);
      if (!to || !seen(to)) return false;
      if (!own.shared || user.role === 'admin' || seesPerson(user, r.id) || seesPerson(to, own.owner_id)) return true;
      const people = workPeople(to);
      return people === 'all' || people.projects.includes(own.project_id);
    };
    if (own && recipients.every(mayKnow)) link = `/leads/${Number(input.leadId)}`;
    else linkDropped = true;
  }
  return { recipients, title: `Message from ${user.name}`, body, link, link_dropped: linkDropped };
}

/**
 * Adds the note to each recipient's notifications. The phone alert is sent in the background and may not arrive, so callers
 * say "added to their notifications", never "they were alerted". The audit records who got it, not what it said.
 */
export function sendStaffMessage(actor: Actor, plan: StaffMessagePlan) {
  const delivered: { id: number; bell: true }[] = [];
  for (const r of plan.recipients) {
    if (!get(`SELECT 1 AS x FROM users WHERE id = ? AND status = 'active'`, r.id)) continue;
    alertUser(r.id, 'team', plan.title, plan.body, plan.link);
    delivered.push({ id: r.id, bell: true });
  }
  audit({ user: actor.user, ip: actor.ip }, 'staff.message', 'user', delivered.map((d) => d.id).join(','),
    `to ${delivered.map((d) => d.id).join(',') || 'nobody'}${plan.link ? `, lead ${plan.link.split('/').pop()}` : ''}${aiNote(actor)}`);
  return { delivered };
}
