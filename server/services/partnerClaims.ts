/**
 * The channel partner of a shared lead. On a lead with one owner everything stays in leads.partner_id. On a shared lead a partner that
 * someone other than an admin sets is kept for the part it was set on: that person, their managers and the admins read it. The others
 * go on reading "no partner", because one that appears with no line to explain it would be a colleague's work. An admin's choice settles
 * it for everyone, with a line on each person's timeline.
 */
import type { SessionUser } from '../auth.ts';
import { get, run, tx } from '../db.ts';
import { logActivity } from './leads.ts';
import { ints, isShared, membersOf, tagWork, tellAdmins, workOn, workPeople, type Viewer } from './sharedLeads.ts';

const anyClaim = () => Boolean(get('SELECT 1 AS x FROM lead_partner_claims LIMIT 1'));

/** `mine`: SQL that is true for a claim `pc` of a part these people may read. A part keeps the partner when it is handed over. */
function claimed(lead: string, raw: string, mine: string, users: readonly number[]) {
  return `(CASE WHEN EXISTS (SELECT 1 FROM lead_partner_claims pc WHERE pc.lead_id = ${lead})
    THEN (SELECT pc.partner_id FROM lead_partner_claims pc WHERE pc.lead_id = ${lead} AND (${mine}
      OR EXISTS (SELECT 1 FROM lead_work_owner pf JOIN lead_members pp ON pp.id = pf.ref_id
        WHERE pf.kind = 'part_from' AND pf.user_id = pc.user_id AND pp.lead_id = pc.lead_id AND pp.user_id IN (${ints(users)})))
      ORDER BY pc.user_id IN (${ints(users)}) DESC, pc.rowid LIMIT 1) ELSE ${raw} END)`;
}

/** The partner of a lead as this viewer may read it, as SQL. `lead` and `raw`: the lead's id and its partner_id. */
export function partnerSql(viewer: Viewer, lead = 'l.id', raw = 'l.partner_id'): string {
  const people = workPeople(viewer);
  return people === 'all' || !anyClaim() ? raw : claimed(lead, raw, workOn(viewer, lead, 'pc.user_id'), people.users);
}

/** The partner of a lead as far as these people's own parts go, as SQL. */
export const partnerOfPeopleSql = (users: readonly number[], lead = 'l.id', raw = 'l.partner_id') =>
  (anyClaim() ? claimed(lead, raw, `pc.user_id IN (${ints(users)})`, users) : raw);

/** The partner id this viewer reads on one lead, or null. */
export const partnerSeen = (viewer: Viewer, leadId: number): number | null =>
  get<{ p: number | null }>(`SELECT ${partnerSql(viewer)} AS p FROM leads l WHERE l.id = ?`, leadId)?.p ?? null;

/** Who earns from a booking that counts for this person: the partner of their own part, else the partner on the lead. */
export const partnerOfBooking = (leadId: number, userId: number | null): number | null => {
  const lead = get<{ p: number | null; raw: number | null }>(`SELECT ${userId == null ? 'l.partner_id' : partnerOfPeopleSql([userId])} AS p, l.partner_id AS raw FROM leads l WHERE l.id = ?`, leadId);
  return lead?.p ?? lead?.raw ?? null;
};

/** SQL: may this viewer read commission `c` of a booking they may see? Not when its partner was set on somebody else's side. */
export const commissionSql = (viewer: Viewer, c: string) => (viewer.role === 'admin' || !anyClaim() ? '1 = 1'
  : `EXISTS (SELECT 1 FROM bookings cx JOIN leads cl ON cl.id = cx.lead_id WHERE cx.id = ${c}.booking_id
      AND (NOT EXISTS (SELECT 1 FROM lead_partner_claims pq WHERE pq.lead_id = cl.id) OR ${partnerSql(viewer, 'cl.id', 'cl.partner_id')} = ${c}.partner_id))`);
export const seesCommission = (viewer: Viewer, id: number) => Boolean(get(`SELECT 1 AS x FROM commissions c WHERE c.id = ? AND ${commissionSql(viewer, 'c')}`, id));

/** Sets the partner from the lead page. `lead`: the actor's own view of it. */
export function setPartner(actor: SessionUser, lead: any, partnerId: number | null) {
  const title = 'Channel partner updated';
  if (!isShared(lead.id)) {
    run('UPDATE leads SET partner_id = ? WHERE id = ?', partnerId, lead.id);
    logActivity(lead.id, 'partner', title, '', actor.id);
    return;
  }
  tx(() => {
    const before = get<{ partner_id: number | null }>('SELECT partner_id FROM leads WHERE id = ?', lead.id)!.partner_id;
    if (actor.role === 'admin') {
      const settled = run('DELETE FROM lead_partner_claims WHERE lead_id = ?', lead.id).changes > 0;
      run('UPDATE leads SET partner_id = ? WHERE id = ?', partnerId, lead.id);
      if (!settled && before === partnerId) { logActivity(lead.id, 'partner', title, '', actor.id); return; }
      const line = logActivity(lead.id, 'partner', title, '', actor.id, { for: 'everyone' });
      for (const m of membersOf(lead.id, 'on_lead')) tagWork('activity_seen', line, m.user_id, lead.id);
      return;
    }
    const part = get<{ user_id: number }>('SELECT user_id FROM lead_members WHERE id = ?', lead.part_id);
    const person = part?.user_id ?? actor.id;
    if (partnerId != null) {
      run('INSERT OR REPLACE INTO lead_partner_claims(lead_id, user_id, partner_id) VALUES(?, ?, ?)', lead.id, person, partnerId);
      if (before == null) run('UPDATE leads SET partner_id = ? WHERE id = ?', partnerId, lead.id);
      else if (before !== partnerId) {
        const name = (id: number) => get<{ name: string }>('SELECT name FROM partners WHERE id = ?', id)?.name ?? '';
        tellAdmins(lead.id, 'Two channel partners on one lead', `${lead.name}: ${actor.name} set ${name(partnerId)}, and the lead already has ${name(before)}. Choose the partner on the lead.`);
      }
    }
    logActivity(lead.id, 'partner', title, '', actor.id, { for: person });
  });
}
