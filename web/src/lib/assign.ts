import { api, ApiError } from './api.ts';

type Ask = (o: { title: string; label: string; confirmLabel?: string; required?: boolean; maxLength?: number; initial?: string }) => Promise<string | null>;

/**
 * Reassigns leads. When some are protected (hot, follow-up, site visit, negotiation, booked), the server answers 428:
 * the manager is asked for a reason, and the move is sent again with it. Without a reason nothing moves.
 */
export async function assignLeads(body: { lead_ids: number[]; owner_id: number }, ask: Ask) {
  try {
    return await api.post('/leads/assign', body);
  } catch (e) {
    if (!(e instanceof ApiError) || e.status !== 428) throw e;
    const reason = await ask({ title: 'Move protected leads?', label: e.message, confirmLabel: 'Move with this reason', required: true, maxLength: 300 });
    if (!reason || reason.trim().length < 5) throw new Error('Nothing was moved. Protected leads need a reason of at least 5 characters.');
    return api.post('/leads/assign', { ...body, override_reason: reason.trim() });
  }
}
