import { SHARED_LEAD_ROLES } from '../../shared/domain.ts';
import { all, get, nowIso, run } from '../db.ts';
import { peopleOnDuty, sharedRules, type SharePlan } from './sharedLeads.ts';
import { preferOnDuty } from './workplace.ts';

/** Decides who gets a lead, from the campaign, ad set, ad or form it came through. */
export interface RouteInput {
  source?: string;
  utm_campaign?: string;
  adset?: string;
  ad?: string;
  form_name?: string;
}

export interface Route {
  id: number; name: string; priority: number; match_source: string; match_campaign: string; match_adset: string;
  match_ad: string; match_form: string; project_id: number | null; user_ids: string; mode: string; next_index: number;
}

const contains = (value: string | undefined, wanted: string) => !wanted || (value ?? '').toLowerCase().includes(wanted.toLowerCase());

export const routeMatches = (route: Route, lead: RouteInput) =>
  contains(lead.source, route.match_source)
  && contains(lead.utm_campaign, route.match_campaign)
  && contains(lead.adset, route.match_adset)
  && contains(lead.ad, route.match_ad)
  && contains(lead.form_name, route.match_form);

/** The first rule that fits wins, so a narrow rule can sit above a broad one. */
export function matchRoute(lead: RouteInput) {
  return all<Route>('SELECT * FROM lead_routes WHERE enabled = 1 ORDER BY priority, id').find((route) => routeMatches(route, lead));
}

const openLeads = (userId: number) =>
  get<{ n: number }>(`SELECT COUNT(*) n FROM leads WHERE owner_id = ? AND deleted_at IS NULL AND stage NOT IN ('Booked','Lost','Unqualified')`, userId)!.n;

/** The rule modes that give one lead to several people. They work only while sharing leads is switched on. */
export const SHARING_MODES: readonly string[] = ['selected', 'on_duty'];

/**
 * Who a "send to several people" rule gives a new lead to, or null when it should go to one person as usual:
 * another mode, sharing switched off, or fewer than two people free.
 */
export function sharePlan(route: Route): SharePlan | null {
  const rules = sharedRules();
  if (!rules.enabled || !SHARING_MODES.includes(route.mode)) return null;
  if (route.mode === 'on_duty') {
    const ids = peopleOnDuty().slice(0, rules.max_people);
    // The longest wait comes first, so the main person changes from lead to lead by itself.
    return ids.length > 1 ? { people: ids.map((user_id) => ({ user_id })), mainUserId: ids[0], via: 'rule' } : null;
  }
  const chosen = new Map(all<{ user_id: number; project_id: number | null; is_main: number }>('SELECT user_id, project_id, is_main FROM lead_route_people WHERE route_id = ?', route.id).map((p) => [p.user_id, p]));
  const members = (JSON.parse(route.user_ids) as number[])
    .map((id) => get<{ id: number; role: string }>(`SELECT id, role FROM users WHERE id = ? AND status = 'active'`, id))
    .filter((u): u is { id: number; role: string } => Boolean(u && (SHARED_LEAD_ROLES as readonly string[]).includes(u.role)));
  const working = new Set(preferOnDuty(members).map((m) => m.id));
  const order = (id: number) => (chosen.get(id)?.is_main ? 0 : working.has(id) ? 1 : 2);
  const picked = members.map((m, i) => ({ id: m.id, i })).sort((a, b) => order(a.id) - order(b.id) || a.i - b.i).slice(0, rules.max_people).sort((a, b) => a.i - b.i);
  if (picked.length < 2) return null;
  const fixed = picked.find((p) => chosen.get(p.id)?.is_main);
  const turn = route.next_index % picked.length;
  run('UPDATE lead_routes SET next_index = ?, last_used_at = ? WHERE id = ?', fixed ? route.next_index : (turn + 1) % picked.length, nowIso(), route.id);
  return {
    people: picked.map((p) => ({ user_id: p.id, ...(chosen.get(p.id)?.project_id ? { project_id: chosen.get(p.id)!.project_id } : {}) })),
    mainUserId: (fixed ?? picked[turn]).id, via: 'rule',
  };
}

/** Takes turns, or picks the lightest load. A paused person is skipped, and their turn passes on. */
export function nextFromRoute(route: Route) {
  // "Everyone on duty" names nobody: with sharing off, or too few people, the lead is shared out the usual way.
  if (route.mode === 'on_duty') return null;
  const members = (JSON.parse(route.user_ids) as number[])
    .map((id) => get<{ id: number; role: string }>(`SELECT id, role FROM users WHERE id = ? AND status = 'active'`, id))
    .filter((u): u is { id: number; role: string } => Boolean(u));
  if (!members.length) return null;
  // People on duty first (when that feature is on). Anyone off duty is skipped this time round.
  const working = new Set(preferOnDuty(members).map((m) => m.id));
  if (route.mode === 'workload') return members.filter((m) => working.has(m.id)).sort((a, b) => openLeads(a.id) - openLeads(b.id))[0];
  for (let step = 0; step < members.length; step++) {
    const index = (route.next_index + step) % members.length;
    if (!working.has(members[index].id)) continue;
    run('UPDATE lead_routes SET next_index = ?, last_used_at = ? WHERE id = ?', (index + 1) % members.length, nowIso(), route.id);
    return members[index];
  }
  return null;
}
