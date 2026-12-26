/**
 * Warning tags on a lead, worked out from what is already stored (leads, activities, calls, phone_calls).
 * Nothing new is saved: no table, column or index is added for these.
 *
 *  - Repeat enquiry: the customer enquired again ("Enquired 3×").
 *  - Possible duplicate: another lead the viewer can see has the same email, the same or a similar full name (two words or
 *    more), or the same number history. The Duplicates page groups leads by the very same rule.
 *  - Team: two or more staff called or commented on the lead in the last 7 days.
 *
 * On a shared lead every tag counts only what the viewer may see, so a caller can never read a colleague out of one.
 */
import type { SessionUser } from '../auth.ts';
import { all, get, getSetting, minutesFromNow } from '../db.ts';
import type { Clause } from './filters.ts';
import { maskPhone, phoneMasked } from './core.ts';
import { livePeople } from './leadPresence.ts';
import { isShared, leadView, memberOf, personSql, seesPart, workOn, workSql } from './sharedLeads.ts';

export const TEAM_WINDOW_DAYS = 7;
export const RECENT_CALL_MINUTES = 30;

export interface TeamPerson {
  id: number; name: string; last_at: string; is_owner: boolean;
  /** 'owner' or 'pre-sales' when this person holds the lead. */
  role: '' | 'owner' | 'pre-sales';
  called_at: string | null; commented_at: string | null;
}
export interface LeadFlags {
  enquiries: number;
  duplicate_ids: number[];
  /** Everyone who called or commented in the last 7 days, newest first. */
  callers: TeamPerson[];
}

const json = (ids: number[]) => JSON.stringify(ids);
const IN_IDS = '(SELECT value FROM json_each(?))';

/**
 * Titles of notes a person typed in. Automatic notes ("Labels updated", "SMS opened from the app",
 * "Called despite warning" and so on) are not comments.
 */
export const HAND_WRITTEN_NOTE_TITLES = ['Note added'] as const;
/** The note logged when someone chose "Call anyway". It is for managers only and is never treated as a comment. */
export const CALL_ANYWAY_TITLE = 'Called despite warning';

/**
 * A comment a person wrote: a typed note, or a call result with words in it. A bare call log, automatic notes,
 * hidden entries, manager notes and every other kind of entry do not count.
 */
const COMMENT_SQL = `a.hidden_at IS NULL AND a.actor_id IS NOT NULL AND a.body != ''
  AND ((a.type = 'note' AND a.title IN (${HAND_WRITTEN_NOTE_TITLES.map((t) => `'${t}'`).join(',')})) OR a.type = 'call')`;

/**
 * Every (lead, person, what, when) in the window, from the three places calls are kept plus comments. On a shared lead only what the
 * viewer may read: a call or comment is counted when its line is on their timeline under the person's name, by the timeline's own rule.
 * So the manager, site head or earlier owner whose line they read is counted, as on any other lead, and a colleague never is.
 */
function peopleSql(leadFilter: string, viewer: SessionUser) {
  const line = (a: string) => `${workSql(viewer, 'activities', a)} AND ${personSql(viewer, 'pu', `${a}.lead_id`)} != 'Office'`;
  return `SELECT c.lead_id, c.user_id, c.created_at AS at, 'called' AS kind FROM calls c WHERE ${leadFilter.replace(/\$/g, 'c')} AND c.created_at >= ? AND ${workOn(viewer, 'c.lead_id', 'c.user_id')}
    UNION ALL SELECT p.lead_id, p.user_id, datetime(p.started_at), 'called' FROM phone_calls p WHERE ${leadFilter.replace(/\$/g, 'p')} AND p.deleted_at IS NULL AND datetime(p.started_at) >= ? AND ${workOn(viewer, 'p.lead_id', 'p.user_id')}
    UNION ALL SELECT a.lead_id, a.actor_id, a.created_at, 'called' FROM activities a JOIN users pu ON pu.id = a.actor_id WHERE ${leadFilter.replace(/\$/g, 'a')} AND a.type = 'call' AND a.hidden_at IS NULL AND a.actor_id IS NOT NULL AND a.created_at >= ? AND ${line('a')}
    UNION ALL SELECT a.lead_id, a.actor_id, a.created_at, 'commented' FROM activities a JOIN users pu ON pu.id = a.actor_id WHERE ${leadFilter.replace(/\$/g, 'a')} AND ${COMMENT_SQL} AND a.created_at >= ? AND ${line('a')}`;
}

// ---------- Possible duplicates: ONE rule, used by the tag, the `flag=duplicate` filter and the Duplicates page ----------

/** Titles left out of a name before comparing ("Mr Rahul Sharma" is "rahul sharma"). */
export const NAME_TITLES = ['mr', 'mrs', 'ms', 'miss', 'dr', 'shri', 'smt'] as const;
const TITLE_SET = new Set<string>(NAME_TITLES);
/** Spellings of one name that count as the same ("Mohd", "Md" and "Mohammed" match). */
export const NAME_VARIANTS = ['mohammed', 'mohammad', 'mohamed', 'mohamad', 'muhammad', 'mohd', 'md'] as const;
const VARIANT_OF = new Map<string, string>(NAME_VARIANTS.map((v) => [v, 'mohammed']));

/** Lower case, dots removed, spaces collapsed. */
export const normalName = (name: string) => (name ?? '').toLowerCase().replace(/\./g, '').replace(/\s+/g, ' ').trim();
/** A title or short spelling followed by a dot ("dr.", "md."): the dot ends that word even with no space after it. */
const TITLE_DOT = new RegExp(`\\b(${[...NAME_TITLES, ...NAME_VARIANTS].join('|')})\\.`, 'g');
/**
 * The name with titles taken out and spellings of the same name made one ("Mr. Md. Ali Khan" is "mohammed ali khan").
 * A title typed without a space still comes off ("Dr.Rahul Sharma" is "rahul sharma", "Mr.Md.Ali Khan" is
 * "mohammed ali khan"), while initials keep together ("A.K. Singh" is "ak singh").
 */
export const similarName = (name: string) => normalName((name ?? '').toLowerCase().replace(TITLE_DOT, '$1 '))
  .split(' ').filter((w) => w && !TITLE_SET.has(w)).map((w) => VARIANT_OF.get(w) ?? w).join(' ');
/** The "same full name" key: only for names of two words or more, so "Rahul" alone never matches. */
export const nameKey = (name: string) => { const n = normalName(name ?? ''); return n.includes(' ') ? `name:${n}` : ''; };
/** The "similar name" key: two words or more once titles are taken out. */
export const similarKey = (name: string) => { const s = similarName(name ?? ''); return s.includes(' ') ? `similar:${s}` : ''; };
/** The "same email" key: trimmed and lower case. */
export const emailKey = (email: string) => { const e = (email ?? '').trim().toLowerCase(); return e ? `email:${e}` : ''; };
/** The last 10 digits of a number, so "+91 98200 12345" and "098200 12345" are the same number. */
export const phoneTail = (phone: string) => { const d = (phone ?? '').replace(/\D/g, ''); return d.length >= 10 ? d.slice(-10) : ''; };

export const DUPLICATE_REASONS = { email: 'Same email', name: 'Same full name', similar: 'Similar name', phone: 'Same number history' } as const;
export type DuplicateKind = keyof typeof DUPLICATE_REASONS;
export interface DupRow { id: number; name: string; email: string; phone: string }
export interface DuplicateGroup { key: string; kind: DuplicateKind; reason: string; ids: number[] }

/**
 * "Not duplicates" answers, kept in the settings store: "12-40" for two leads (smaller first), "12,40,77" for a bigger
 * group (every pair inside it). One answer is one entry however big the group, so a large group never pushes out others.
 */
export const DISMISSED_KEY = 'duplicate_dismissed';
/** At most this many answers are kept. */
export const DISMISSED_CAP = 5000;
/** At most this many leads in one answer. */
export const DISMISS_MAX_IDS = 2000;
export const pairKey = (a: number, b: number) => (a < b ? `${a}-${b}` : `${b}-${a}`);
/** The stored entry for one "Not duplicates" answer. */
export const dismissEntry = (ids: number[]) => {
  const sorted = [...new Set(ids)].sort((a, b) => a - b);
  return sorted.length === 2 ? pairKey(sorted[0], sorted[1]) : sorted.join(',');
};
/** The lead ids in a stored entry. */
export const entryIds = (entry: string) => String(entry).split(/[-,]/).map(Number).filter((n) => Number.isInteger(n) && n > 0);
export interface Dismissed {
  /** How many answers are stored. */
  size: number;
  /** The stored entries, oldest first. */
  entries: string[];
  /** Were these two leads marked "Not duplicates" (on their own or inside a group)? */
  has(a: number, b: number): boolean;
}
export function dismissedPairs(): Dismissed {
  const raw = getSetting<unknown>(DISMISSED_KEY, []);
  const entries = Array.isArray(raw) ? raw.filter((e): e is string => typeof e === 'string') : [];
  const pairs = new Set<string>();
  const setsOf = new Map<number, Set<number>[]>();
  for (const e of entries) {
    if (!e.includes(',')) { pairs.add(e); continue; }
    const set = new Set(entryIds(e));
    for (const id of set) (setsOf.get(id) ?? setsOf.set(id, []).get(id)!).push(set);
  }
  return {
    size: entries.length,
    entries,
    has: (a, b) => pairs.has(pairKey(a, b)) || (setsOf.get(a) ?? []).some((set) => set.has(b)),
  };
}
/** Bumped when leads are merged or a group is marked "Not duplicates", so cached answers are not reused. */
let duplicateVersion = 0;
export function duplicatesChanged() { duplicateVersion++; duplicateCache.clear(); }

/**
 * The numbers of leads merged into each live lead (following merges of merges). A customer whose old, merged number
 * comes back as a new lead (for example typed in another format) is found by "Same number history".
 */
export function numberHistory(): Map<number, string[]> {
  const merged = all<{ id: number; phone: string; merged_into: number }>('SELECT id, phone, merged_into FROM leads WHERE merged_into IS NOT NULL');
  const next = new Map(merged.map((m) => [m.id, m.merged_into]));
  const out = new Map<number, string[]>();
  for (const m of merged) {
    let keeper = m.merged_into;
    for (let hops = 0; next.has(keeper) && hops < 20; hops++) keeper = next.get(keeper)!;
    const tail = phoneTail(m.phone);
    if (tail) (out.get(keeper) ?? out.set(keeper, []).get(keeper)!).push(tail);
  }
  return out;
}

function keysOf(r: DupRow, history: Map<number, string[]>) {
  const keys = [emailKey(r.email), nameKey(r.name), similarKey(r.name)];
  for (const tail of new Set([phoneTail(r.phone), ...(history.get(r.id) ?? [])])) if (tail) keys.push(`phone:${tail}`);
  return keys.filter(Boolean);
}

function everyPairDismissed(ids: number[], dismissed: Dismissed) {
  if (!dismissed.size) return false;
  for (let i = 0; i < ids.length; i++) for (let j = i + 1; j < ids.length; j++) if (!dismissed.has(ids[i], ids[j])) return false;
  return true;
}

/**
 * Groups with exactly the same leads made one, listing every reason they match ("Same email · Same full name"), so the
 * same people are never shown or counted twice. The first group's kind leads.
 */
export function combineGroups(groups: DuplicateGroup[]): (DuplicateGroup & { kinds: DuplicateKind[]; reasons: string[] })[] {
  const order = Object.keys(DUPLICATE_REASONS) as DuplicateKind[];
  const bySet = new Map<string, DuplicateGroup & { kinds: DuplicateKind[]; reasons: string[] }>();
  for (const g of groups) {
    const set = g.ids.join(',');
    const hit = bySet.get(set);
    if (!hit) { bySet.set(set, { ...g, kinds: [g.kind], reasons: [g.reason] }); continue; }
    if (!hit.kinds.includes(g.kind)) hit.kinds.push(g.kind);
  }
  return [...bySet.values()].map((g) => {
    const kinds = [...g.kinds].sort((a, b) => order.indexOf(a) - order.indexOf(b));
    const reasons = kinds.map((k) => DUPLICATE_REASONS[k]);
    return { ...g, kind: kinds[0], kinds, reasons, reason: reasons.join(' · ') };
  });
}

/**
 * The duplicate groups among these leads, in one pass. A group whose every pair was marked "Not duplicates" is left
 * out; a new lead joining it brings it back. A "Similar name" group that is exactly one full name is not repeated.
 */
export function duplicateGroups(rows: DupRow[], history: Map<number, string[]>, dismissed: Dismissed): DuplicateGroup[] {
  const byKey = new Map<string, Set<number>>();
  const fullName = new Map<number, string>();
  for (const r of rows) {
    fullName.set(r.id, nameKey(r.name));
    for (const k of keysOf(r, history)) (byKey.get(k) ?? byKey.set(k, new Set()).get(k)!).add(r.id);
  }
  const groups: DuplicateGroup[] = [];
  for (const [key, set] of byKey) {
    if (set.size < 2) continue;
    const ids = [...set].sort((a, b) => a - b);
    const kind = key.slice(0, key.indexOf(':')) as DuplicateKind;
    if (kind === 'similar' && new Set(ids.map((id) => fullName.get(id))).size === 1) continue;
    if (everyPairDismissed(ids, dismissed)) continue;
    groups.push({ key, kind, reason: DUPLICATE_REASONS[kind], ids });
  }
  return groups;
}

/** For each lead in the groups, the other leads it may be (pairs marked "Not duplicates" left out). */
function matchesOf(groups: DuplicateGroup[], dismissed: Dismissed) {
  const out = new Map<number, Set<number>>();
  for (const g of groups) for (const a of g.ids) for (const b of g.ids) {
    if (a !== b && !dismissed.has(a, b)) (out.get(a) ?? out.set(a, new Set()).get(a)!).add(b);
  }
  return out;
}

/**
 * The name with dots taken out, in SQL, to find candidate names by a word (confirmed in JS). Taking dots out (rather
 * than making them spaces) keeps every word of both forms inside it: "dr.rahul sharma" becomes "drrahul sharma", which
 * holds "drrahul" (its full name) as well as "rahul" and "sharma" (its similar name, see similarName).
 */
const NAME_PLAIN_SQL = `replace(lower(l.name), '.', '')`;
/** The number with common separators taken out, in SQL; its last 10 digits match phoneTail for usual numbers. */
const PHONE_DIGITS_SQL = `replace(replace(replace(replace(replace(replace(l.phone, ' ', ''), '-', ''), '+', ''), '(', ''), ')', ''), '.', '')`;
const longest = (words: string[]) => words.reduce((a, b) => (b.length > a.length ? b : a), '');

/**
 * The possible duplicates of just these leads, among leads this viewer can see. Merged and deleted leads are left out.
 * Only leads sharing an email, a name word or a number are read, then the same rule as the Duplicates page decides,
 * so a page of 40 never groups the whole table.
 */
function duplicatesOf(leadIds: number[], viewer: SessionUser): Map<number, number[]> {
  const out = new Map<number, number[]>();
  const v = leadView(viewer);
  const live = `${v.sql} AND l.merged_into IS NULL`;
  const mine = all<DupRow>(`SELECT l.id, l.name, l.email, l.phone FROM ${v.from} l WHERE l.id IN ${IN_IDS} AND ${live}`, json(leadIds));
  if (!mine.length) return out;
  const history = numberHistory();
  const emails = new Set<string>();
  const words = new Set<string>();
  const tails = new Set<string>();
  for (const r of mine) {
    const e = emailKey(r.email);
    if (e) emails.add(e.slice('email:'.length));
    // Any lead with the same full name has this name's longest word; any lead with a similar name has its longest
    // word that is not a spelling of "Mohammed" (or one of those spellings, when that is all there is).
    if (nameKey(r.name)) words.add(longest(normalName(r.name).split(' ')));
    if (similarKey(r.name)) {
      const plain = similarName(r.name).split(' ').filter((w) => w !== 'mohammed');
      if (plain.length) words.add(longest(plain)); else for (const v of NAME_VARIANTS) words.add(v);
    }
    for (const t of [phoneTail(r.phone), ...(history.get(r.id) ?? [])]) if (t) tails.add(t);
  }
  const keepers = [...history].filter(([, ts]) => ts.some((t) => tails.has(t))).map(([id]) => id);
  const candidates = all<DupRow>(
    `SELECT l.id, l.name, l.email, l.phone FROM ${v.from} l WHERE ${live}
       AND (lower(trim(l.email)) IN ${IN_IDS} OR EXISTS (SELECT 1 FROM json_each(?) w WHERE instr(${NAME_PLAIN_SQL}, w.value) > 0)
         OR substr(${PHONE_DIGITS_SQL}, -10) IN ${IN_IDS} OR l.id IN ${IN_IDS})`,
    JSON.stringify([...emails]), JSON.stringify([...words]), JSON.stringify([...tails]), json(keepers),
  );
  const rows = new Map<number, DupRow>();
  for (const r of [...mine, ...candidates]) rows.set(r.id, r);
  const dismissed = dismissedPairs();
  const matches = matchesOf(duplicateGroups([...rows.values()], history, dismissed), dismissed);
  for (const r of mine) out.set(r.id, [...(matches.get(r.id) ?? [])].sort((a, b) => a - b));
  return out;
}

/** Every lead this viewer can see, for the Duplicates page (fresh) and the cached counts. */
export function scopeDuplicateGroups(viewer: SessionUser) {
  const v = leadView(viewer);
  const rows = all<DupRow>(`SELECT l.id, l.name, l.email, l.phone FROM ${v.from} l WHERE ${v.sql} AND l.merged_into IS NULL`);
  const dismissed = dismissedPairs();
  const groups = duplicateGroups(rows, numberHistory(), dismissed);
  return { groups, dismissed };
}

/** The leads with a possible duplicate and the number of groups, for the `flag=duplicate` filter and the Leads page count. Kept for a minute per scope. */
const DUPLICATE_CACHE_MS = 60_000;
const duplicateCache = new Map<string, { at: number; ids: number[]; groups: number }>();
function cachedDuplicates(viewer: SessionUser) {
  const cacheKey = JSON.stringify([leadView(viewer).from, duplicateVersion]);
  const hit = duplicateCache.get(cacheKey);
  if (hit && Date.now() - hit.at < DUPLICATE_CACHE_MS) return hit;
  const { groups, dismissed } = scopeDuplicateGroups(viewer);
  const result = { at: Date.now(), ids: [...matchesOf(groups, dismissed).keys()], groups: combineGroups(groups).length };
  for (const [k, v] of duplicateCache) if (Date.now() - v.at >= DUPLICATE_CACHE_MS) duplicateCache.delete(k);
  duplicateCache.set(cacheKey, result);
  return result;
}
const duplicateIds = (viewer: SessionUser) => cachedDuplicates(viewer).ids;
/** How many duplicate groups this viewer can see (at most a minute old), for the "Duplicates (N)" button. */
export const duplicateGroupCount = (viewer: SessionUser) => cachedDuplicates(viewer).groups;

/**
 * What a person is on a shared lead, for anyone but an admin: the owner of their own part, or the pre-sales once they handed it over.
 * Only for people whose part the viewer may read (a site head reads by project). Anyone else whose line they read (their manager, an
 * earlier owner) has no role in their eyes, with or without a part of their own. Whoever the viewer's own view of the lead names as
 * its owner or pre-sales (the person they handed it to) has that role first: see the callers of this function.
 */
function partRole(viewer: SessionUser, leadId: number, userId: number | null): TeamPerson['role'] {
  const part = userId != null ? memberOf(leadId, userId) : undefined;
  if (!part || part.status === 'removed' || !seesPart(viewer, part)) return '';
  return part.closed_reason === 'handed_over' ? 'pre-sales' : 'owner';
}

/** The tags for many leads at once: one query for each kind, so a page of 40 stays quick. */
export function leadFlags(leadIds: number[], viewer: SessionUser, options: { skipDuplicates?: boolean } = {}): Map<number, LeadFlags> {
  const out = new Map<number, LeadFlags>();
  if (!leadIds.length) return out;
  for (const id of leadIds) out.set(id, { enquiries: 1, duplicate_ids: [], callers: [] });

  for (const r of all<{ lead_id: number; n: number }>(
    `SELECT a.lead_id, COUNT(*) n FROM activities a WHERE a.lead_id IN ${IN_IDS} AND a.type = 'enquiry' AND a.title LIKE 'Enquired again%' AND ${workSql(viewer, 'activities', 'a')} GROUP BY a.lead_id`, json(leadIds),
  )) out.get(r.lead_id)!.enquiries = r.n + 1;

  if (!options.skipDuplicates) for (const [id, dups] of duplicatesOf(leadIds, viewer)) out.get(id)!.duplicate_ids = dups;

  const holders = new Map(all<{ id: number; owner_id: number | null; presales_id: number | null }>(
    `SELECT id, owner_id, presales_id FROM leads WHERE id IN ${IN_IDS}`, json(leadIds),
  ).map((l) => [l.id, l]));
  const since = minutesFromNow(-TEAM_WINDOW_DAYS * 1440);
  const rows = all<{ lead_id: number; user_id: number; kind: string; at: string; name: string }>(
    `SELECT x.lead_id, x.user_id, x.kind, MAX(x.at) AS at, u.name FROM (${peopleSql(`$.lead_id IN ${IN_IDS}`, viewer)}) x
     JOIN users u ON u.id = x.user_id GROUP BY x.lead_id, x.user_id, x.kind`,
    json(leadIds), since, json(leadIds), since, json(leadIds), since, json(leadIds), since,
  );
  const people = new Map<string, TeamPerson>();
  // Whoever has a part of a shared lead is its owner as far as anyone but an admin can tell. Someone with no part, such as a
  // manager who wrote a note, has no role, as on any other lead.
  const parted = viewer.role === 'admin' ? new Set<number>() : new Set(all<{ lead_id: number }>(`SELECT DISTINCT lead_id FROM lead_members WHERE lead_id IN ${IN_IDS}`, json(leadIds)).map((r) => r.lead_id));
  // On those the owner and pre-sales are the ones the viewer's own view of the lead names, as its page header does.
  if (parted.size) {
    for (const id of parted) holders.delete(id);
    const v = leadView(viewer);
    for (const l of all<{ id: number; owner_id: number | null; presales_id: number | null }>(`SELECT l.id, l.owner_id, l.presales_id FROM ${v.from} l WHERE l.id IN ${IN_IDS} AND l.shared = 1`, json(leadIds))) holders.set(l.id, l);
  }
  const roleOf = (lead: { owner_id: number | null; presales_id: number | null } | undefined, userId: number) => (lead?.owner_id === userId ? 'owner' : lead?.presales_id === userId ? 'pre-sales' : '');
  for (const r of rows) {
    const key = `${r.lead_id}:${r.user_id}`;
    const lead = holders.get(r.lead_id);
    const role = roleOf(lead, r.user_id) || (parted.has(r.lead_id) ? partRole(viewer, r.lead_id, r.user_id) : '');
    const p = people.get(key) ?? { id: r.user_id, name: r.name, last_at: r.at, is_owner: Boolean(role), role, called_at: null, commented_at: null };
    if (r.kind === 'called') p.called_at = r.at; else p.commented_at = r.at;
    if (r.at > p.last_at) p.last_at = r.at;
    if (!people.has(key)) { people.set(key, p); out.get(r.lead_id)?.callers.push(p); }
  }
  for (const f of out.values()) f.callers.sort((a, b) => b.last_at.localeCompare(a.last_at));
  return out;
}

/** How a lead's tags read, for anything that wants the same words as the screens (and the tests). */
export function teamTag(f: LeadFlags) {
  if (f.callers.length < 2) return null;
  const allCalled = f.callers.every((p) => p.called_at);
  return {
    text: allCalled ? `Called by ${f.callers.length} people` : `${f.callers.length} people working this lead`,
    tone: f.callers.some((p) => !p.is_owner) ? 'red' : 'slate',
  };
}

export const FLAG_FILTERS = ['repeat', 'duplicate', 'callers'] as const;

/** `flag=repeat|duplicate|callers` on the lead list, as SQL on leads `l`. Only ever narrows the list. */
export function flagFilter(flag: unknown, viewer: SessionUser): Clause {
  if (flag === 'repeat') {
    return { where: [`EXISTS (SELECT 1 FROM activities ea WHERE ea.lead_id = l.id AND ea.type = 'enquiry' AND ea.title LIKE 'Enquired again%' AND ${workSql(viewer, 'activities', 'ea')})`], params: [] };
  }
  if (flag === 'duplicate') return { where: [`l.id IN ${IN_IDS}`], params: [json(duplicateIds(viewer))] };
  if (flag === 'callers') {
    const since = minutesFromNow(-TEAM_WINDOW_DAYS * 1440);
    return {
      where: [`l.id IN (SELECT x.lead_id FROM (${peopleSql('$.lead_id IS NOT NULL', viewer)}) x GROUP BY x.lead_id HAVING COUNT(DISTINCT x.user_id) >= 2)`],
      params: [since, since, since, since],
    };
  }
  return { where: [], params: [] };
}

const minutesAgo = (at: string) => {
  const m = Math.max(0, Math.round((Date.now() - new Date(`${at.replace(' ', 'T')}Z`).getTime()) / 60000));
  return m < 1 ? 'just now' : `${m} min ago`;
};
const label = (p: { name: string; role: string }) => (p.role ? `${p.name} (${p.role})` : p.name);

/**
 * Before someone calls: who else called in the last 30 minutes, who is on a call with it now, and whether the lead
 * belongs to someone else. `dialer` is for calling lists that already hand each number to one person.
 * Returns the warning to show, or null when there is nothing to warn about. `lead` is the viewer's own view. On a shared lead only
 * people whose work the viewer may see are in it, and those whose call is a line on the viewer's timeline (their manager, a site head):
 * a caller reads nothing about colleagues, and everyone reads what any other lead says.
 */
export function callWarning(lead: { id: number; owner_id: number | null; presales_id: number | null }, viewer: SessionUser, options: { dialer?: boolean } = {}) {
  const hidden = viewer.role !== 'admin' && isShared(lead.id);
  const since = minutesFromNow(-RECENT_CALL_MINUTES);
  const rows = all<{ user_id: number; at: string; name: string }>(
    `SELECT x.user_id, MAX(x.at) AS at, u.name FROM (
       SELECT c.user_id, c.created_at AS at FROM calls c WHERE c.lead_id = ? AND c.created_at >= ? AND ${workOn(viewer, 'c.lead_id', 'c.user_id')}
       UNION ALL SELECT p.user_id, datetime(p.started_at) FROM phone_calls p WHERE p.lead_id = ? AND p.deleted_at IS NULL AND datetime(p.started_at) >= ? AND ${workOn(viewer, 'p.lead_id', 'p.user_id')}
       UNION ALL SELECT a.actor_id, a.created_at FROM activities a JOIN users pu ON pu.id = a.actor_id WHERE a.lead_id = ? AND a.type = 'call' AND a.hidden_at IS NULL AND a.actor_id IS NOT NULL AND a.created_at >= ?
         AND ${workSql(viewer, 'activities', 'a')} AND ${personSql(viewer, 'pu', 'a.lead_id')} != 'Office'
     ) x JOIN users u ON u.id = x.user_id WHERE x.user_id != ? GROUP BY x.user_id ORDER BY at DESC`,
    lead.id, since, lead.id, since, lead.id, since, viewer.id,
  );
  const roleOf = (userId: number | null) => (userId != null && userId === lead.owner_id ? 'owner' : userId != null && userId === lead.presales_id ? 'pre-sales' : hidden ? partRole(viewer, lead.id, userId) : '');
  const recent = rows.map((r) => ({ id: r.user_id, name: r.name, role: roleOf(r.user_id), at: r.at, ago: minutesAgo(r.at) }));
  const live = (livePeople([lead.id], viewer.id, viewer).get(lead.id) ?? []).filter((p) => p.mode === 'calling');
  const holder = viewer.id === lead.owner_id || viewer.id === lead.presales_id;
  const owner = lead.owner_id ? get<{ name: string }>('SELECT name FROM users WHERE id = ?', lead.owner_id)?.name ?? null : null;

  const lines: string[] = [];
  for (const p of live) lines.push(`${label({ name: p.name, role: roleOf(p.user_id) })} is on a call with this lead right now.`);
  for (const p of recent.filter((r) => !live.some((l) => l.user_id === r.id))) lines.push(`${label(p)} called this lead ${p.ago}.`);
  if (!options.dialer && !holder && lead.owner_id && owner && !lines.length) lines.push(`This lead belongs to ${owner}.`);
  return { warning: lines.length ? lines.join(' ') : null, recent, live: live.map((p) => ({ name: p.name, mode: p.mode })), owner_name: owner };
}

/** The matching leads for the "Possible duplicate" tag, with phone numbers hidden where this viewer's role hides them. */
export function duplicateLeads(ids: number[], viewer: SessionUser) {
  if (!ids.length) return [];
  const v = leadView(viewer);
  const masked = phoneMasked(viewer);
  return all<any>(
    `SELECT l.id, l.name, l.phone, l.email, l.stage, u.name AS owner_name FROM ${v.from} l LEFT JOIN users u ON u.id = l.owner_id
     WHERE l.id IN ${IN_IDS} AND ${v.sql} ORDER BY l.id`, json(ids),
  ).map((l) => ({ ...l, email: masked ? '' : l.email, phone: masked ? maskPhone(l.phone) : l.phone }));
}
