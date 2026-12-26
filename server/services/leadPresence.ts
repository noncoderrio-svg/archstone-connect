/**
 * Who has a lead open, or is on a call with it, right now. Kept in this process's memory only:
 * never saved to the database and never logged. Each entry lasts 45 seconds unless the page keeps sending a heartbeat.
 */
import { all, minutesFromNow } from '../db.ts';
import { broadcast } from './core.ts';
import { isShared, seesPerson, type Viewer } from './sharedLeads.ts';

export type PresenceMode = 'viewing' | 'calling';
export interface LivePerson { user_id: number; name: string; mode: PresenceMode; at: number }

export const PRESENCE_TTL_MS = 45_000;
/** A call started from the app (a `calls` row still waiting for its result) counts as "on a call" for this long. */
const OPEN_CALL_MINUTES = 15;

const presence = new Map<number, Map<number, { name: string; mode: PresenceMode; at: number }>>();

/**
 * Screens are told at most once every 2.5 seconds, however many people arrive, leave or switch apps in that time,
 * so a busy floor does not make every open list re-read who is live several times a second.
 */
const BROADCAST_EVERY_MS = 2_500;
let pending: ReturnType<typeof setTimeout> | null = null;
function announce() {
  if (pending) return;
  pending = setTimeout(() => { pending = null; broadcast('presence'); }, BROADCAST_EVERY_MS);
  pending.unref?.();
}

/** Drops entries older than 45 seconds. Returns true when anything was removed. */
function prune(now = Date.now()) {
  let removed = false;
  for (const [leadId, people] of presence) {
    for (const [userId, p] of people) if (now - p.at > PRESENCE_TTL_MS) { people.delete(userId); removed = true; }
    if (!people.size) presence.delete(leadId);
  }
  return removed;
}

/** A heartbeat. Screens are told only when someone arrives or changes between viewing and calling. */
export function touchPresence(leadId: number, user: { id: number; name: string }, mode: PresenceMode) {
  prune();
  const people = presence.get(leadId) ?? new Map();
  const before = people.get(user.id);
  people.set(user.id, { name: user.name, mode, at: Date.now() });
  presence.set(leadId, people);
  if (!before || before.mode !== mode) announce();
}

export function leavePresence(leadId: number, userId: number) {
  const people = presence.get(leadId);
  if (!people?.delete(userId)) return;
  if (!people.size) presence.delete(leadId);
  announce();
}

/**
 * Everyone working these leads right now, except the viewer. Also counts a call started from the app and not yet saved.
 * On a shared lead only people whose work the viewer may see; without a `viewer` shared leads are left out.
 */
export function livePeople(leadIds: number[], viewerId: number, viewer?: Viewer): Map<number, LivePerson[]> {
  prune();
  const out = new Map<number, LivePerson[]>();
  const add = (leadId: number, p: LivePerson) => {
    const list = out.get(leadId) ?? [];
    const same = list.find((x) => x.user_id === p.user_id);
    if (same) { if (p.mode === 'calling') same.mode = 'calling'; return; }
    list.push(p);
    out.set(leadId, list);
  };
  for (const id of leadIds) {
    for (const [userId, p] of presence.get(id) ?? []) if (userId !== viewerId) add(id, { user_id: userId, name: p.name, mode: p.mode, at: p.at });
  }
  if (leadIds.length) {
    const open = all<{ lead_id: number; user_id: number; name: string }>(
      `SELECT c.lead_id, c.user_id, u.name FROM calls c JOIN users u ON u.id = c.user_id
       WHERE c.lead_id IN (SELECT value FROM json_each(?)) AND c.pending = 1 AND c.user_id != ? AND c.created_at >= ?`,
      JSON.stringify(leadIds), viewerId, minutesFromNow(-OPEN_CALL_MINUTES),
    );
    for (const c of open) add(c.lead_id, { user_id: c.user_id, name: c.name, mode: 'calling', at: Date.now() });
  }
  for (const [leadId, list] of out) {
    if (!isShared(leadId)) continue;
    const shown = viewer ? list.filter((p) => seesPerson(viewer, p.user_id)) : [];
    if (shown.length) out.set(leadId, shown); else out.delete(leadId);
  }
  // Someone on a call comes first.
  for (const list of out.values()) list.sort((a, b) => (a.mode === b.mode ? 0 : a.mode === 'calling' ? -1 : 1));
  return out;
}

/** For tests. */
export function clearPresence() {
  presence.clear();
  if (pending) { clearTimeout(pending); pending = null; }
}

// Entries that time out quietly still need the screens told, so a sweep runs every 15 seconds.
const sweep = setInterval(() => { if (prune()) announce(); }, 15_000);
sweep.unref?.();
