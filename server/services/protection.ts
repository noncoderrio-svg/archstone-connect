// Ownership protection: a lead someone is actively working keeps its owner. Moving it needs a manager and a reason.
import { get } from '../db.ts';
import { chainOf, ints, isShared, keptTaskSql } from './sharedView.ts';

/** Stages where the owner is in the middle of the sale. */
export const PROTECTED_STAGES = ['Site Visit Scheduled', 'Site Visit Done', 'Working Deal', 'Booked'] as const;

const STAGE_REASON: Record<string, string> = {
  'Site Visit Scheduled': 'Site visit scheduled',
  'Site Visit Done': 'Site visit done',
  'Working Deal': 'In negotiation',
  Booked: 'Booked',
};

/** Why this lead must keep its owner, or null when it may be moved freely. */
export function protectionOf(lead: { id: number; owner_id?: number | null; part_id?: number | null; temperature?: string | null; stage?: string | null }): string | null {
  if (lead.temperature === 'Hot') return 'Hot lead';
  if (lead.stage && STAGE_REASON[lead.stage]) return STAGE_REASON[lead.stage];
  // On a shared lead only one person's follow-ups count: whose part this is when the lead comes from someone's view, else its owner.
  if (isShared(lead.id)) {
    const person = (lead.part_id ? get<{ user_id: number }>('SELECT user_id FROM lead_members WHERE id = ?', lead.part_id)?.user_id : null) ?? lead.owner_id;
    if (person == null) return null;
    // A lead that was handed over is one lead for its pre-sales and for who has it now: a follow-up of either protects it.
    const chain = chainOf(lead.id, person);
    const people = ints([...new Set([person, ...[chain.giver, chain.holder].flatMap((m) => (m ? [m.user_id] : []))])]);
    return get(`SELECT 1 AS x FROM tasks t WHERE t.lead_id = ? AND t.owner_id IN (${people}) AND t.completed_at IS NULL AND ${keptTaskSql('t')}`, lead.id) ? 'Follow-up scheduled' : null;
  }
  if (get('SELECT 1 AS x FROM tasks WHERE lead_id = ? AND completed_at IS NULL', lead.id)) return 'Follow-up scheduled';
  return null;
}

/** SQL for a lead (aliased `l`) that is not protected, for automatic moves such as re-splitting a calling list. */
export const NOT_PROTECTED_SQL = `COALESCE(l.temperature, '') != 'Hot'
  AND l.stage NOT IN (${PROTECTED_STAGES.map((s) => `'${s}'`).join(', ')})
  AND NOT EXISTS (SELECT 1 FROM tasks pt WHERE pt.lead_id = l.id AND pt.completed_at IS NULL)`;
