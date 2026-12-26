// Duplicates at a glance and flats on hand against demand.
import { z } from 'zod';
import type { SessionUser } from '../../auth.ts';
import { all, get, minutesFromNow } from '../../db.ts';
import { DUPLICATE_REASONS, TEAM_WINDOW_DAYS, combineGroups, leadFlags, scopeDuplicateGroups } from '../leadFlags.ts';
import { seesPerson, workSql } from '../sharedLeads.ts';
import { featureOn } from '../workplace.ts';
import type { ReadTool } from '../aiExec/toolBase.ts';
import {
  BOOKING_VALUE_NOTE, CAP, capped, fromArg, groupBy, leadFacts, periodFor, periodOut, projectArg, round, scopeOf, seesBookingValue, toArg,
} from './common.ts';

/** Most recently worked leads looked at for "called by several people". */
const RECENT_LEADS = 5000;

const duplicatesOverview: ReadTool = {
  name: 'duplicates_overview',
  label: 'Duplicates overview',
  kind: 'read',
  description: 'Possible duplicate leads among the leads the user may see, by the same rule as the Duplicates page: number of groups and '
    + 'leads, groups by reason (same email, same full name, similar name, same number history), customers who enquired more than once, '
    + `and leads called by two or more people in the last ${TEAM_WINDOW_DAYS} days. No phone numbers or emails.`,
  args: z.object({}),
  run: (user: SessionUser) => {
    const { groups } = scopeDuplicateGroups(user);
    const combined = combineGroups(groups);
    const inGroups = new Set(combined.flatMap((g) => g.ids));
    const scope = scopeOf(user);
    const recent = all<{ id: number; name: string; owner: string | null; shared: number }>(
      `SELECT l.id, l.name, u.name AS owner, l.shared FROM ${scope.from} l LEFT JOIN users u ON u.id = l.owner_id
       WHERE ${scope.sql} AND l.merged_into IS NULL AND l.last_activity_at >= ? ORDER BY l.last_activity_at DESC LIMIT ?`,
      ...scope.params, minutesFromNow(-TEAM_WINDOW_DAYS * 1440), RECENT_LEADS,
    );
    const flags = leadFlags(recent.map((l) => l.id), user, { skipDuplicates: true });
    // On a shared lead only what this person may see counts, whatever the tags say.
    if (user.role !== 'admin') for (const l of recent) {
      const f = l.shared ? flags.get(l.id) : undefined;
      if (!f) continue;
      f.callers = f.callers.filter((c) => seesPerson(user, c.id));
      f.enquiries = 1 + get<{ n: number }>(
        `SELECT COUNT(*) n FROM activities a WHERE a.lead_id = ? AND a.type = 'enquiry' AND a.title LIKE 'Enquired again%' AND ${workSql(user, 'activities', 'a')}`, l.id,
      )!.n;
    }
    const several = recent.map((l) => ({ l, callers: (flags.get(l.id)?.callers ?? []).filter((c) => c.called_at) }))
      .filter((x) => x.callers.length >= 2)
      .sort((a, b) => b.callers.length - a.callers.length);
    const leadNames = new Map(all<{ id: number; name: string }>(
      `SELECT l.id, l.name FROM ${scope.from} l WHERE ${scope.sql} AND l.id IN (SELECT value FROM json_each(?))`, ...scope.params, JSON.stringify([...inGroups].slice(0, 2000)),
    ).map((r) => [r.id, r.name]));
    return {
      totals: {
        duplicate_groups: combined.length,
        leads_in_groups: inGroups.size,
        repeat_enquiries_recent: recent.filter((l) => (flags.get(l.id)?.enquiries ?? 1) > 1).length,
        called_by_several_people: several.length,
      },
      groups_by_reason: Object.entries(DUPLICATE_REASONS).map(([kind, label]) => ({
        reason: label, kind, groups: combined.filter((g) => (g.kinds as string[]).includes(kind)).length,
      })),
      largest_groups: capped([...combined].sort((a, b) => b.ids.length - a.ids.length).map((g) => ({
        reasons: g.reasons, leads: g.ids.length, lead_ids: g.ids.slice(0, 10), names: g.ids.slice(0, 10).map((x) => leadNames.get(x) ?? null),
      })), 10),
      called_by_several_people: capped(several.map((x) => ({
        lead_id: x.l.id, name: x.l.name, owner: x.l.owner ?? '(no owner)', people: x.callers.map((c) => c.name),
      })), 20),
      notes: [`"Recent" means leads worked in the last ${TEAM_WINDOW_DAYS} days (the newest ${RECENT_LEADS} at most).`],
    };
  },
};

const tidy = (c: string) => (c ?? '').toLowerCase().replace(/\s+/g, '').trim();

const inventoryVsDemand: ReadTool = {
  name: 'inventory_vs_demand',
  label: 'Inventory against demand',
  kind: 'read',
  feature: 'projects',
  description: 'Per project: flats by status (Available, Held, Booked, Sold, Not for sale) against demand in an India date period (default '
    + 'last 30 days): leads that came in, hot leads, site visits done, bookings and value, leads per available flat, and by configuration '
    + '(e.g. 2 BHK) available flats against leads asking for it.',
  args: z.object({ from: fromArg, to: toArg, project_id: projectArg }),
  run: (user, a) => {
    const p = periodFor(a);
    const scope = scopeOf(user);
    const valueOn = seesBookingValue(user);
    const projects = all<{ id: number; name: string; location: string; status: string }>(
      `SELECT id, name, location, status FROM projects${a.project_id ? ' WHERE id = ?' : ''} ORDER BY name`, ...(a.project_id ? [a.project_id] : []),
    );
    const units = all<{ project_id: number; status: string; configuration: string; n: number }>(
      'SELECT project_id, status, configuration, COUNT(*) n FROM units GROUP BY project_id, status, configuration',
    );
    const leads = leadFacts(scope, p, { project_id: a.project_id });
    const byProject = new Map(groupBy(leads, (l) => l.project_id ?? 0, String).map((g) => [g.key, g.leads]));
    const visits = featureOn('visits') ? new Map(all<{ project_id: number; n: number }>(
      `SELECT v.project_id, COUNT(*) n FROM site_visits v JOIN ${scope.from} l ON l.id = v.lead_id WHERE ${scope.sql} AND ${scope.sees('site_visits', 'v')}
       AND v.status IN ('Checked In','Completed') AND v.scheduled_at >= ? AND v.scheduled_at < ? GROUP BY v.project_id`, ...scope.params, p.from, p.to,
    ).map((r) => [r.project_id, r.n])) : null;
    const bookings = featureOn('bookings') ? new Map(all<{ project_id: number; n: number; lakhs: number }>(
      `SELECT un.project_id, COUNT(*) n, COALESCE(SUM(b.amount_lakhs), 0) lakhs FROM bookings b JOIN units un ON un.id = b.unit_id JOIN ${scope.from} l ON l.id = b.lead_id
       WHERE ${scope.sql} AND ${scope.sees('bookings', 'b')} AND b.status = 'active' AND b.created_at >= ? AND b.created_at < ? GROUP BY un.project_id`, ...scope.params, p.from, p.to,
    ).map((r) => [r.project_id, r])) : null;
    const rows = projects.map((pr) => {
      const mine = units.filter((u) => u.project_id === pr.id);
      const status = (s: string) => mine.filter((u) => u.status === s).reduce((t, u) => t + u.n, 0);
      const available = status('Available');
      const demand = byProject.get(pr.id) ?? [];
      const configs = new Map<string, { configuration: string; available_flats: number; leads: number }>();
      for (const u of mine) {
        if (!u.configuration) continue;
        const c = configs.get(tidy(u.configuration)) ?? { configuration: u.configuration, available_flats: 0, leads: 0 };
        if (u.status === 'Available') c.available_flats += u.n;
        configs.set(tidy(u.configuration), c);
      }
      for (const l of demand) {
        if (!l.configuration) continue;
        const c = configs.get(tidy(l.configuration)) ?? { configuration: l.configuration, available_flats: 0, leads: 0 };
        c.leads++;
        configs.set(tidy(l.configuration), c);
      }
      return {
        project_id: pr.id, project: pr.name, location: pr.location, project_status: pr.status,
        flats: { total: mine.reduce((t, u) => t + u.n, 0), available, held: status('Held'), booked: status('Booked'), sold: status('Sold'), not_for_sale: status('Not for sale') },
        leads: demand.length,
        hot_leads: demand.filter((l) => l.temperature === 'Hot').length,
        site_visits_done: visits ? visits.get(pr.id) ?? 0 : null,
        bookings: bookings ? bookings.get(pr.id)?.n ?? 0 : null,
        booking_value_lakhs: bookings && valueOn ? round(bookings.get(pr.id)?.lakhs ?? 0) : null,
        leads_per_available_flat: available ? round(demand.length / available, 1) : null,
        by_configuration: [...configs.values()].sort((x, y) => y.leads - x.leads || y.available_flats - x.available_flats).slice(0, 10),
      };
    }).sort((x, y) => y.leads - x.leads || x.project.localeCompare(y.project));
    return {
      period: periodOut(p),
      totals: {
        projects: rows.length,
        available_flats: rows.reduce((t, r) => t + r.flats.available, 0),
        leads: leads.length,
        leads_without_project: (byProject.get(0) ?? []).length,
      },
      projects: capped(rows, CAP),
      notes: [
        'Flat counts are for the whole project; leads, visits and bookings are only those this user may see.',
        ...(bookings && !valueOn ? [BOOKING_VALUE_NOTE] : []),
      ],
    };
  },
};

export const OTHER_TOOLS: ReadTool[] = [duplicatesOverview, inventoryVsDemand];
