// The fixed list of tools the AI may use: look-ups, which run at once, and changes (Release C, in actions.ts), which only
// make a card that the employee must confirm. Every tool runs as the person asking, inside the same visibility rules the
// screens use (leadScope and friends). The AI cannot add tools: an admin can only switch these off or limit them to some roles.
import { z } from 'zod';
import { BOOKING_ROLES, ROLES, isManager } from '../../../shared/domain.ts';
import { HttpError, type SessionUser } from '../../auth.ts';
import { all, get, nowIso } from '../../db.ts';
import { leadScope, visibleLead } from '../core.ts';
import { clauseSql, leadFilters } from '../filters.ts';
import { managerChain, teamOf } from '../hierarchy.ts';
import { agentPerformance } from '../performance.ts';
import { protectionOf } from '../protection.ts';
import { buildReport, summaryLine, targetProgress } from '../reports.ts';
import { featureOn } from '../workplace.ts';
import { WRITE_TOOLS } from './actions.ts';
import { toolAllowed, type ExecTool, type ReadTool } from './toolBase.ts';

export type { ExecTool, Outcome, Prepared, ReadTool, WriteTool } from './toolBase.ts';
export { toolAllowed };

const id = z.coerce.number().int().positive();
const limit = (max: number, fallback: number) => z.coerce.number().int().min(1).max(max).default(fallback);
const day = z.string().regex(/^\d{4}-\d{2}-\d{2}$/, 'use YYYY-MM-DD')
  .refine((d) => !Number.isNaN(Date.parse(`${d}T00:00:00Z`)) && new Date(`${d}T00:00:00Z`).toISOString().startsWith(d), 'is not a real date');

/** India date (YYYY-MM-DD) to the stored UTC timestamp of its midnight. */
export const istMidnightUtc = (d: string) => new Date(Date.parse(`${d}T00:00:00+05:30`)).toISOString().slice(0, 19).replace('T', ' ');
/** Today's India date, YYYY-MM-DD. Also used for the date words in custom commands (commands.ts). */
export const istToday = () => new Date(Date.now() + 330 * 60000).toISOString().slice(0, 10);
export const addDays = (d: string, n: number) => new Date(Date.parse(`${d}T00:00:00Z`) + n * 86400000).toISOString().slice(0, 10);

// Columns safe to hand to the AI. Phone numbers, emails and KYC never go to the AI: it works with names and lead ids.
const LEAD_COLUMNS = `l.id, l.name, l.stage, l.temperature, l.score, l.source, l.configuration, l.budget_lakhs, l.created_at, l.last_activity_at,
  l.last_disposition, p.name AS project, u.name AS owner,
  (SELECT MIN(t.due_at) FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL) AS next_follow_up`;
const LEAD_JOINS = 'LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users u ON u.id = l.owner_id';

function leadRows(user: SessionUser, q: Record<string, unknown>, order: string, max: number, extra = '', extraParams: (string | number)[] = []) {
  const scope = leadScope(user);
  const filter = leadFilters(q, { nameOnly: true });
  const where = `${scope.sql}${clauseSql(filter)}${extra}`;
  const params = [...scope.params, ...filter.params, ...extraParams];
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM leads l WHERE ${where}`, ...params)!.n;
  const leads = all<any>(`SELECT ${LEAD_COLUMNS} FROM leads l ${LEAD_JOINS} WHERE ${where} ORDER BY ${order} LIMIT ?`, ...params, max);
  return { total, shown: leads.length, leads };
}

const SORT_SQL = { activity: 'l.last_activity_at DESC', newest: 'l.created_at DESC', score: 'l.score DESC, l.last_activity_at DESC' } as const;

const READ_TOOLS: ReadTool[] = [
  {
    name: 'search_leads',
    label: 'Search leads',
    description: 'Find leads the user may see. Filters are optional and combine. Returns a total and up to `limit` leads (id, name, stage, temperature, score, source, project, owner, next follow-up). No phone numbers.',
    kind: 'read',
    args: z.object({
      text: z.string().max(80).optional().describe('Part of a name, or a lead id'),
      stage: z.string().max(40).optional().describe('Exact stage, e.g. "Qualified", "Site Visit Scheduled"'),
      temperature: z.enum(['Hot', 'Warm', 'Cold']).optional(),
      source: z.string().max(40).optional(),
      project_id: id.optional(),
      owner_id: id.optional().describe('Leads owned by this person'),
      unassigned: z.boolean().optional().describe('Only leads with no owner'),
      follow_up: z.enum(['overdue', 'today', 'upcoming', 'none']).optional(),
      created_from: day.optional().describe('India date YYYY-MM-DD'),
      created_to: day.optional().describe('India date YYYY-MM-DD, inclusive'),
      kind: z.enum(['enquiries', 'campaign', 'all']).default('enquiries').describe('enquiries: real enquiries (Leads page); campaign: calling-list numbers'),
      sort: z.enum(['activity', 'newest', 'score']).default('activity'),
      limit: limit(25, 10),
    }),
    run: (user, a) => leadRows(user, {
      q: a.text, stage: a.stage, temperature: a.temperature, source: a.source, project: a.project_id ? String(a.project_id) : undefined,
      owner: a.unassigned ? 'none' : a.owner_id ? String(a.owner_id) : undefined, task: a.follow_up,
      created_from: a.created_from ? istMidnightUtc(a.created_from) : undefined,
      created_to: a.created_to ? istMidnightUtc(addDays(a.created_to, 1)) : undefined,
      kind: a.kind === 'all' ? undefined : a.kind,
    }, SORT_SQL[a.sort as keyof typeof SORT_SQL], a.limit),
  },
  {
    name: 'get_lead_details',
    label: 'Lead details',
    description: 'One lead the user may see: stage, temperature, budget, project, owner, open follow-ups, site visits and whether it is protected from reassignment. No phone numbers.',
    kind: 'read',
    args: z.object({ lead_id: id }),
    run: (user, a) => {
      const l = visibleLead(user, a.lead_id);
      const names = get<any>('SELECT p.name AS project, o.name AS owner, s.name AS presales FROM leads l LEFT JOIN projects p ON p.id = l.project_id LEFT JOIN users o ON o.id = l.owner_id LEFT JOIN users s ON s.id = l.presales_id WHERE l.id = ?', l.id);
      return {
        id: l.id, name: l.name, stage: l.stage, temperature: l.temperature, score: l.score, source: l.source, configuration: l.configuration,
        budget_lakhs: l.budget_lakhs, created_at: l.created_at, last_activity_at: l.last_activity_at, last_result: l.last_disposition,
        sentiment: l.sentiment, labels: l.labels ? JSON.parse(l.labels) : [], ...names,
        protected_reason: protectionOf(l),
        open_follow_ups: all('SELECT t.id, t.type, t.due_at, t.notes, u.name AS owner FROM tasks t LEFT JOIN users u ON u.id = t.owner_id WHERE t.lead_id = ? AND t.completed_at IS NULL ORDER BY t.due_at LIMIT 10', l.id),
        site_visits: featureOn('visits')
          ? all('SELECT v.id, v.scheduled_at, v.status, p.name AS project FROM site_visits v LEFT JOIN projects p ON p.id = v.project_id WHERE v.lead_id = ? ORDER BY v.scheduled_at DESC LIMIT 5', l.id)
          : [],
      };
    },
  },
  {
    name: 'get_lead_history',
    label: 'Lead history',
    description: 'Recent activity on one lead the user may see (calls, notes, stage changes, messages), newest first.',
    kind: 'read',
    args: z.object({ lead_id: id, limit: limit(30, 15) }),
    run: (user, a) => {
      const l = visibleLead(user, a.lead_id);
      // Manager notes are for managers only, as on the lead page.
      const notes = isManager(user.role) ? '' : " AND a.type != 'manager_note'";
      return {
        lead: { id: l.id, name: l.name },
        activities: all(`SELECT a.created_at, a.type, a.title, substr(a.body, 1, 400) AS body, u.name AS by_person FROM activities a LEFT JOIN users u ON u.id = a.actor_id
          WHERE a.lead_id = ? AND a.hidden_at IS NULL${notes} ORDER BY a.id DESC LIMIT ?`, l.id, a.limit),
      };
    },
  },
  {
    name: 'get_hot_leads',
    label: 'Hot leads',
    description: 'Open Hot leads the user may see, highest score first, with owner and next follow-up.',
    kind: 'read',
    args: z.object({ project_id: id.optional(), owner_id: id.optional(), limit: limit(25, 10) }),
    run: (user, a) => leadRows(user, { temperature: 'Hot', project: a.project_id ? String(a.project_id) : undefined, owner: a.owner_id ? String(a.owner_id) : undefined },
      'l.score DESC, l.last_activity_at DESC', a.limit, " AND l.stage NOT IN ('Booked','Lost','Unqualified')"),
  },
  {
    name: 'get_followups',
    label: 'Follow-ups',
    description: 'Open follow-up tasks: overdue, due today, or upcoming. Managers see their team; others see their own. Returns counts for all three and the list for the chosen view.',
    kind: 'read',
    args: z.object({ view: z.enum(['overdue', 'today', 'upcoming']).default('overdue'), owner_id: id.optional(), limit: limit(25, 10) }),
    run: (user, a) => {
      const scope = leadScope(user);
      const mine = !isManager(user.role);
      const base = `${scope.sql}${mine ? ' AND t.owner_id = ?' : ''}${a.owner_id ? ' AND t.owner_id = ?' : ''}`;
      const params = [...scope.params, ...(mine ? [user.id] : []), ...(a.owner_id ? [a.owner_id] : [])];
      const due: Record<string, string> = {
        overdue: 't.due_at < ?',
        today: `t.due_at >= ? AND date(t.due_at, '+330 minutes') = date('now', '+330 minutes')`,
        upcoming: `t.due_at >= ? AND date(t.due_at, '+330 minutes') > date('now', '+330 minutes')`,
      };
      const now = nowIso();
      const count = (v: string) => get<{ n: number }>(`SELECT COUNT(*) n FROM tasks t JOIN leads l ON l.id = t.lead_id WHERE ${base} AND t.completed_at IS NULL AND ${due[v]}`, ...params, now)!.n;
      return {
        counts: { overdue: count('overdue'), today: count('today'), upcoming: count('upcoming') },
        view: a.view,
        tasks: all(`SELECT t.id, t.lead_id, l.name AS lead_name, l.temperature, t.type, t.due_at, substr(t.notes, 1, 200) AS notes, u.name AS owner
          FROM tasks t JOIN leads l ON l.id = t.lead_id LEFT JOIN users u ON u.id = t.owner_id
          WHERE ${base} AND t.completed_at IS NULL AND ${due[a.view]} ORDER BY ${a.view === 'overdue' ? 'l.score DESC, t.due_at ASC' : 't.due_at ASC'} LIMIT ?`, ...params, now, a.limit),
      };
    },
  },
  {
    name: 'get_site_visits',
    label: 'Site visits',
    description: 'Site visits on leads the user may see, between two India dates (default: today). Returns a count by status and the visits.',
    kind: 'read',
    feature: 'visits',
    args: z.object({ from: day.optional(), to: day.optional().describe('Inclusive'), status: z.string().max(30).optional(), limit: limit(30, 15) }),
    run: (user, a) => {
      const scope = leadScope(user);
      const from = a.from ?? istToday();
      const to = a.to ?? from;
      const where = `${scope.sql} AND datetime(v.scheduled_at) >= datetime(?) AND datetime(v.scheduled_at) < datetime(?)${a.status ? ' AND v.status = ?' : ''}`;
      const params = [...scope.params, istMidnightUtc(from), istMidnightUtc(addDays(to, 1)), ...(a.status ? [a.status] : [])];
      return {
        from, to,
        by_status: Object.fromEntries(all<{ status: string; n: number }>(`SELECT v.status, COUNT(*) n FROM site_visits v JOIN leads l ON l.id = v.lead_id WHERE ${where} GROUP BY v.status`, ...params).map((r) => [r.status, r.n])),
        visits: all(`SELECT v.id, v.lead_id, l.name AS lead_name, v.scheduled_at, v.status, p.name AS project, h.name AS host
          FROM site_visits v JOIN leads l ON l.id = v.lead_id LEFT JOIN projects p ON p.id = v.project_id LEFT JOIN users h ON h.id = v.host_id
          WHERE ${where} ORDER BY v.scheduled_at LIMIT ?`, ...params, a.limit),
      };
    },
  },
  {
    name: 'get_bookings',
    label: 'Bookings',
    description: 'Recent bookings on leads the user may see: buyer, flat, project, amount in lakhs, status, money collected. Optional from/to: India dates the booking was made (inclusive).',
    kind: 'read',
    feature: 'bookings',
    roles: BOOKING_ROLES,
    viewOnlyOk: true,
    args: z.object({ project_id: id.optional(), from: day.optional().describe('Booked on or after this India date'), to: day.optional().describe('Booked on or before this India date (inclusive)'), limit: limit(25, 10) }),
    run: (user, a) => {
      const scope = leadScope(user);
      const where = `${scope.sql}${a.project_id ? ' AND u.project_id = ?' : ''}${a.from ? ' AND datetime(b.created_at) >= datetime(?)' : ''}${a.to ? ' AND datetime(b.created_at) < datetime(?)' : ''}`;
      const params = [...scope.params, ...(a.project_id ? [a.project_id] : []), ...(a.from ? [istMidnightUtc(a.from)] : []), ...(a.to ? [istMidnightUtc(addDays(a.to, 1))] : [])];
      return {
        total: get<{ n: number }>(`SELECT COUNT(*) n FROM bookings b JOIN leads l ON l.id = b.lead_id JOIN units u ON u.id = b.unit_id WHERE ${where}`, ...params)!.n,
        bookings: all(`SELECT b.id, b.lead_id, l.name AS buyer, u.tower, u.number AS flat, p.name AS project, b.amount_lakhs, b.status, b.handover_status, b.created_at,
            COALESCE((SELECT SUM(x.amount_lakhs) FROM payments x WHERE x.booking_id = b.id AND x.paid_at IS NOT NULL), 0) AS collected_lakhs
          FROM bookings b JOIN leads l ON l.id = b.lead_id JOIN units u ON u.id = b.unit_id JOIN projects p ON p.id = u.project_id
          WHERE ${where} ORDER BY b.id DESC LIMIT ?`, ...params, a.limit),
      };
    },
  },
  {
    name: 'list_projects',
    label: 'Projects and inventory',
    viewOnlyOk: true,
    description: 'Projects with their id, location, type, configurations, starting price in lakhs, RERA number and flat counts by status (Available, Held, Booked, Sold). Use the id in other tools.',
    kind: 'read',
    args: z.object({}),
    run: () => {
      // The same facts the old assistant had: where, what sizes, from what price, RERA number.
      const projects = all<any>('SELECT id, name, location, type, configuration, price_from_lakhs, rera_number FROM projects ORDER BY name LIMIT 60');
      if (!featureOn('projects')) return { projects };
      const counts = all<{ project_id: number; status: string; n: number }>('SELECT project_id, status, COUNT(*) n FROM units GROUP BY project_id, status');
      return { projects: projects.map((p) => ({ ...p, flats: Object.fromEntries(counts.filter((c) => c.project_id === p.id).map((c) => [c.status, c.n])) })) };
    },
  },
  {
    name: 'list_call_lists',
    label: 'Calling lists',
    description: 'Calling lists (CP and old-database campaigns) with how many numbers are waiting, untouched and interested, counted on leads the user may see.',
    kind: 'read',
    feature: 'dialer',
    args: z.object({}),
    run: (user) => {
      const scope = leadScope(user);
      return {
        lists: all(`SELECT c.id, c.name, c.kind, c.paused, p.name AS project, COUNT(l.id) AS total,
            (SELECT COUNT(*) FROM call_list_rows r WHERE r.list_id = c.id AND r.status = 'waiting') AS waiting,
            SUM(l.stage = 'Not Contacted') AS untouched,
            SUM(l.stage IN ('Qualified','Site Visit Scheduled','Site Visit Done','Working Deal','Booked')) AS interested
          FROM call_lists c LEFT JOIN projects p ON p.id = c.project_id JOIN leads l ON l.call_list_id = c.id AND ${scope.sql}
          GROUP BY c.id ORDER BY c.id DESC LIMIT 30`, ...scope.params),
      };
    },
  },
  {
    name: 'report_summary',
    label: 'Report summary',
    description: 'The sales report for the last N days (new leads, funnel by stage, site visits, bookings, sources, team), limited to what the user may see. Same numbers as the Reports page.',
    kind: 'read',
    permission: 'reports.view',
    feature: 'reports',
    args: z.object({ days: z.coerce.number().int().min(1).max(365).default(30), project_id: id.optional() }),
    run: (user, a) => {
      const r = buildReport(user, a.days, { project: a.project_id ? String(a.project_id) : undefined });
      return { days: a.days, summary: summaryLine(r), report: r };
    },
  },
  {
    name: 'get_team_performance',
    label: 'Team performance',
    description: 'Calls, follow-ups done on time, site visits and bookings per person, for people the user may see (their team; just themselves for non-managers). Default: last 30 days.',
    kind: 'read',
    feature: 'performance',
    args: z.object({ from: day.optional(), to: day.optional().describe('Inclusive'), project_id: id.optional() }),
    run: (user, a) => agentPerformance(user, {
      ...(a.from ? { created_from: new Date(Date.parse(`${a.from}T00:00:00+05:30`)).toISOString() } : {}),
      ...(a.to ? { created_to: new Date(Date.parse(`${addDays(a.to, 1)}T00:00:00+05:30`) - 1).toISOString() } : {}),
      ...(a.project_id ? { project: String(a.project_id) } : {}),
    } as Record<string, string>),
  },
  {
    name: 'get_my_targets',
    label: 'My targets',
    viewOnlyOk: true,
    description: "The user's own monthly targets and progress.",
    kind: 'read',
    args: z.object({}),
    run: (user) => targetProgress(user.id),
  },
  {
    name: 'list_staff',
    label: 'Staff list',
    description: 'Active staff the user works with: themselves, their managers and their team (an admin sees everyone). Optional role and part of a name. Returns id, name, role and how they relate to the user. No phone numbers or emails.',
    kind: 'read',
    args: z.object({ role: z.enum(ROLES).optional(), text: z.string().max(60).optional().describe('Part of a name') }),
    run: (user, a) => {
      const chain = managerChain(user.id);
      const team = teamOf(user.id);
      const everyone = user.role === 'admin';
      const ids = everyone ? null : [...new Set([user.id, ...chain, ...team])];
      const text = String(a.text ?? '').trim().toLowerCase();
      const rows = all<{ id: number; name: string; role: string }>(
        `SELECT id, name, role FROM users WHERE status = 'active'${ids ? ` AND id IN (${ids.map(() => '?').join(',')})` : ''}${a.role ? ' AND role = ?' : ''}${text ? ' AND instr(lower(name), ?) > 0' : ''} ORDER BY name`,
        ...(ids ?? []), ...(a.role ? [a.role] : []), ...(text ? [text] : []),
      );
      const relation = (id: number): 'self' | 'manager' | 'team' | 'other' => (id === user.id ? 'self' : chain.includes(id) ? 'manager' : team.includes(id) ? 'team' : 'other');
      const rank = { self: 0, manager: 1, team: 2, other: 3 } as const;
      const people = rows.map((r) => ({ id: r.id, name: r.name, role: r.role, relation: relation(r.id), active: true }))
        .sort((x, y) => rank[x.relation] - rank[y.relation]);
      return { people: people.slice(0, 50) };
    },
  },
];

/** Every tool, look-ups first. One list, so the Command Center and its saved switches always cover the change tools too. */
export const TOOLS: ExecTool[] = [...READ_TOOLS, ...WRITE_TOOLS];

export const toolByName = (name: string) => TOOLS.find((t) => t.name === name);

/** JSON schema for the AI, from the zod arguments. */
export function toolSpec(tool: ExecTool) {
  const s = z.toJSONSchema(tool.args, { io: 'input' }) as Record<string, unknown>;
  delete s.$schema;
  return { name: tool.name, description: tool.description, schema: s };
}

export { HttpError };
