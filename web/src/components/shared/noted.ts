import { BUYER_FIELDS } from '../../../../shared/domain.ts';
import { lakhs } from '../../lib/format.ts';
import type { PersonDetails } from './types.ts';

/** What one person wrote down about the customer, as rows to read. Only what has a value; an older server sends nothing. */
export function notedRows(d?: PersonDetails | null): { label: string; value: string }[] {
  if (!d) return [];
  let profile: Record<string, unknown> = {};
  try { profile = (typeof d.profile === 'string' ? JSON.parse(d.profile || '{}') : d.profile) ?? {}; } catch { /* not readable: left out */ }
  return [
    { label: 'Notes', value: d.notes }, { label: 'Email', value: d.email }, { label: 'Configuration', value: d.configuration },
    { label: 'Budget', value: d.budget_lakhs ? lakhs(d.budget_lakhs) : '' }, { label: 'Location', value: d.preferred_location }, { label: 'Timeline', value: d.timeline },
    ...BUYER_FIELDS.map((b) => ({ label: b.label, value: profile[b.key] })),
  ].map((r) => ({ label: r.label, value: String(r.value ?? '').trim() })).filter((r) => r.value);
}

/** Only the fields that are not as they were, so a save on a shared lead never writes over what each person noted. */
export function changedOnly<T extends object>(now: T, before: T): Partial<T> {
  return Object.fromEntries(Object.entries(now).filter(([k, v]) => v !== before[k as keyof T])) as Partial<T>;
}
