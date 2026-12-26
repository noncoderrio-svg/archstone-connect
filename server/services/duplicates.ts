/**
 * The Duplicates page: leads that may be the same customer, grouped by the one rule in leadFlags.ts (the same rule as
 * the "Possible duplicate" tag and the `flag=duplicate` filter). Nothing new is stored except the "Not duplicates"
 * answers, which are kept as pairs of lead ids in the existing settings store.
 */
import { HttpError, type SessionUser } from '../auth.ts';
import { all, setSetting } from '../db.ts';
import { maskPhone, phoneMasked } from './core.ts';
import {
  DISMISSED_CAP, DISMISSED_KEY, DUPLICATE_REASONS, combineGroups, dismissEntry, dismissedPairs, duplicatesChanged, entryIds, leadFlags,
  scopeDuplicateGroups, type DuplicateKind,
} from './leadFlags.ts';
import { leadView } from './sharedLeads.ts';

export const DUPLICATES_PAGE_SIZE = 20;
/** Reasons a group can be filtered by: how the leads match, or what is happening on them. */
export const DUPLICATE_FILTERS = ['email', 'name', 'similar', 'phone', 'repeat', 'callers'] as const;
export const DUPLICATE_SORTS = ['newest', 'biggest', 'callers'] as const;

type Query = Record<string, unknown>;
const text = (q: Query, key: string) => (typeof q[key] === 'string' ? (q[key] as string).trim() : '');

interface LeadRow {
  id: number; name: string; phone: string; email: string; stage: string; source: string; created_at: string; last_activity_at: string;
  project_id: number | null; project_name: string | null; owner_id: number | null; owner_name: string | null;
}

/** Does this lead pass the lead filters (project, owner, source, date added, stage, search)? */
function leadMatcher(q: Query, masked: boolean) {
  const project = text(q, 'project');
  const owner = text(q, 'owner');
  const source = text(q, 'source');
  const stage = text(q, 'stage');
  const days = Number(text(q, 'added'));
  const since = days > 0 ? new Date(Date.now() - days * 86_400_000).toISOString().slice(0, 19).replace('T', ' ') : '';
  const search = text(q, 'q').toLowerCase();
  // A search with no letters is a number however it is written ("98765 43210", "+91 98765-43210"). A hidden number
  // can only be found by its last 4 digits; otherwise its last 10 digits are used, so the country code does not matter.
  const typed = /[a-z@]/.test(search) ? '' : search.replace(/\D/g, '');
  const digits = masked ? (typed.length <= 4 ? typed : '') : typed.slice(-10);
  return (l: LeadRow) => {
    if (project && String(l.project_id ?? '') !== project) return false;
    if (owner === 'none' ? l.owner_id != null : owner && String(l.owner_id ?? '') !== owner) return false;
    if (source && l.source !== source) return false;
    if (stage && l.stage !== stage) return false;
    if (since && l.created_at.replace('T', ' ') < since) return false;
    if (search) {
      // Digits find the end of a number (the last 4 digits); a hidden number can only be found by its last 4.
      const phone = l.phone.replace(/\D/g, '');
      const byPhone = digits && (masked ? digits.length <= 4 && phone.endsWith(digits) : phone.includes(digits));
      const byName = l.name.toLowerCase().includes(search);
      const byEmail = !masked && l.email.toLowerCase().includes(search);
      const byId = typed && String(l.id) === typed;
      if (!byPhone && !byName && !byEmail && !byId) return false;
    }
    return true;
  };
}

/** The page: groups after filters, sorted and paged, with the summary numbers. Built in one pass, no per-lead queries. */
export function duplicatesPage(viewer: SessionUser, q: Query) {
  const { groups: found, dismissed } = scopeDuplicateGroups(viewer);
  const masked = phoneMasked(viewer);
  const reason = text(q, 'reason');
  // One reason: only its groups (an unknown reason is ignored). Groups with exactly the same leads are one card that
  // lists every reason they match, so the same people are never shown or counted twice.
  const byKind = Object.prototype.hasOwnProperty.call(DUPLICATE_REASONS, reason);
  const groups = combineGroups(byKind ? found.filter((g) => g.kind === reason as DuplicateKind) : found);
  const ids = [...new Set(groups.flatMap((g) => g.ids))];
  const v = leadView(viewer);
  const leads = new Map(all<LeadRow>(
    `SELECT l.id, l.name, l.phone, l.email, l.stage, l.source, l.created_at, l.last_activity_at, l.project_id, p.name AS project_name,
       l.owner_id, u.name AS owner_name
     FROM ${v.from} l LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users u ON u.id = l.owner_id WHERE l.id IN (SELECT value FROM json_each(?))`,
    JSON.stringify(ids),
  ).map((l) => [l.id, l]));

  const matches = leadMatcher(q, masked);
  let shown = groups.filter((g) => g.ids.some((id) => { const l = leads.get(id); return l && matches(l); }));

  // How often each customer enquired and who worked each lead this week, for every lead still shown.
  const flags = leadFlags([...new Set(shown.flatMap((g) => g.ids))], viewer, { skipDuplicates: true });
  const enquiries = (id: number) => flags.get(id)?.enquiries ?? 1;
  const people = (id: number) => flags.get(id)?.callers ?? [];
  if (reason === 'repeat') shown = shown.filter((g) => g.ids.some((id) => enquiries(id) > 1));
  if (reason === 'callers') shown = shown.filter((g) => g.ids.some((id) => people(id).length >= 2));

  const newest = (ids: number[]) => ids.reduce((m, id) => { const at = leads.get(id)?.created_at ?? ''; return at > m ? at : m; }, '');
  // Distinct people across the group: someone who worked two of its leads is one person.
  const callerTotal = (ids: number[]) => new Set(ids.flatMap((id) => people(id).map((p) => p.id))).size;
  const sort = text(q, 'sort');
  shown.sort((a, b) => (sort === 'biggest' ? b.ids.length - a.ids.length : 0)
    || (sort === 'callers' ? callerTotal(b.ids) - callerTotal(a.ids) : 0)
    || newest(b.ids).localeCompare(newest(a.ids)));
  // ?lead=<id> (from a lead's "Possible duplicate" tag) puts that lead's groups first.
  const focus = Number(text(q, 'lead')) || 0;
  if (focus) shown = [...shown.filter((g) => g.ids.includes(focus)), ...shown.filter((g) => !g.ids.includes(focus))];

  const inGroups = new Set(shown.flatMap((g) => g.ids));
  // A page past the end (after a merge, or an old link) shows the last page instead of an empty one.
  const lastPage = Math.max(1, Math.ceil(shown.length / DUPLICATES_PAGE_SIZE));
  const page = Math.min(lastPage, Math.max(1, Math.floor(Number(text(q, 'page'))) || 1));
  const slice = shown.slice((page - 1) * DUPLICATES_PAGE_SIZE, page * DUPLICATES_PAGE_SIZE);
  return {
    groups: slice.map((g) => ({
      // Never the matching email or number itself: a hidden number or email must not travel in the key.
      key: `${g.kinds.join('+')}:${g.ids.join('-')}`, kind: g.kind, kinds: g.kinds, reason: g.reason, reasons: g.reasons,
      callers: callerTotal(g.ids),
      leads: g.ids.map((id) => leads.get(id)!).filter(Boolean).map((l) => ({
        id: l.id, name: l.name,
        phone: masked ? maskPhone(l.phone) : l.phone,
        email: masked ? '' : l.email,
        stage: l.stage, source: l.source, created_at: l.created_at, last_activity_at: l.last_activity_at,
        project_id: l.project_id, project_name: l.project_name, owner_id: l.owner_id, owner_name: l.owner_name,
        enquiries: enquiries(l.id),
        callers: people(l.id).length,
        people: people(l.id).map((p) => p.name),
        // Leads in this group already marked "Not duplicates" with this one: never merged together.
        not_duplicate_of: g.ids.filter((other) => other !== l.id && dismissed.has(l.id, other)),
      })),
    })),
    total_groups: shown.length,
    total_leads: inGroups.size,
    several_callers: [...inGroups].filter((id) => people(id).length >= 2).length,
    page, pageSize: DUPLICATES_PAGE_SIZE,
    phone_masked: masked,
    sources: [...new Set([...leads.values()].map((l) => l.source).filter(Boolean))].sort(),
  };
}

/**
 * "Not duplicates": the whole group is remembered as one answer, however many leads it has. Answers this one already
 * covers are folded into it, and answers about leads that were merged away are dropped. Older answers are never pushed
 * out: when the store is full, the answer is refused with a plain message.
 */
export function dismissDuplicates(ids: number[]) {
  const unique = [...new Set(ids)];
  if (unique.length < 2) throw new HttpError(400, 'Choose at least two leads.');
  const entry = dismissEntry(unique);
  const inThis = new Set(unique);
  const current = dismissedPairs().entries;
  const stillThere = new Set(all<{ id: number }>(
    'SELECT id FROM leads WHERE id IN (SELECT value FROM json_each(?)) AND merged_into IS NULL',
    JSON.stringify([...new Set(current.flatMap(entryIds))]),
  ).map((r) => r.id));
  const kept = current.filter((e) => {
    const leadIds = entryIds(e);
    return !leadIds.every((id) => inThis.has(id)) && leadIds.filter((id) => stillThere.has(id)).length >= 2;
  });
  if (kept.length >= DISMISSED_CAP) {
    throw new HttpError(409, 'Too many "Not duplicates" answers are saved already. Ask an admin to merge or clean up old duplicates first.');
  }
  setSetting(DISMISSED_KEY, [...kept, entry]);
  duplicatesChanged();
  return entry;
}
