// Release E: how many AI requests (questions, voice clips) are running at once, per person and for the whole company.
// In memory, for this one server process (like the per-minute counters in routes/aiExec.ts). Command runs are not
// counted here: a person can have only one at a time already, and the runner does one job at a time.
import { HttpError } from '../../auth.ts';
import type { ExecSettings } from './settings.ts';

export type SlotKind = 'converse' | 'stt';

const byUser = new Map<number, number>();
let total = 0;
/** Bumped by clearSlots, so a slot taken before a clear is not given back twice. */
let generation = 0;

export const TOO_MANY_MINE = 'You already have AI requests running. Wait for them to finish.';
export const TOO_MANY_ALL = 'The AI is busy right now. Try again in a minute.';

/**
 * Takes one slot or throws 429. Returns the release function; calling it more than once does nothing, so a request
 * that is aborted and also fails still gives back exactly one slot.
 */
export function acquireSlot(userId: number, _kind: SlotKind, s: Pick<ExecSettings, 'max_concurrent_per_user' | 'max_concurrent_total'>): () => void {
  const mine = byUser.get(userId) ?? 0;
  if (mine >= Math.max(1, s.max_concurrent_per_user)) throw new HttpError(429, TOO_MANY_MINE);
  if (s.max_concurrent_total > 0 && total >= s.max_concurrent_total) throw new HttpError(429, TOO_MANY_ALL);
  byUser.set(userId, mine + 1);
  total++;
  // Counters cleared (tests) while this slot was held: the release must not take away someone else's slot.
  const gen = generation;
  let done = false;
  return () => {
    if (done) return;
    done = true;
    if (gen !== generation) return;
    const n = (byUser.get(userId) ?? 0) - 1;
    if (n > 0) byUser.set(userId, n); else byUser.delete(userId);
    total = Math.max(0, total - 1);
  };
}

/** Requests running now: the company total and per person. */
export function activeCounts() {
  return { total, by_user: Object.fromEntries(byUser) as Record<number, number> };
}

/** For tests (through clearAiRateLimits): forget every slot. */
export function clearSlots() {
  byUser.clear();
  total = 0;
  generation++;
}
