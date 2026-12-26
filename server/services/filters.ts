/** Lead filters shared by the list, its exports, the inbox, the dashboard and reports. */
import { anyShared, listedTaskSql, seesPerson, sharedSql, workSql, type Viewer } from './sharedView.ts';
import { featureOn } from './workplace.ts';

type Query = Record<string, unknown>;
export interface Clause { where: string[]; params: (string | number)[] }

const text = (q: Query, key: string) => (typeof q[key] === 'string' ? (q[key] as string) : '');
const list = (q: Query, key: string) => text(q, key).split(',').filter(Boolean);

const BUDGETS: Record<string, string> = {
  lt100: 'l.budget_lakhs < 100',
  '100-200': 'l.budget_lakhs BETWEEN 100 AND 200',
  '200-500': 'l.budget_lakhs > 200 AND l.budget_lakhs <= 500',
  gt500: 'l.budget_lakhs > 500',
};

/** Open follow-ups the viewer may know about. Without a viewer, those on shared leads are left out, so nobody can probe for a colleague's. */
function openTask(viewer?: Viewer) {
  const base = 'SELECT 1 FROM tasks t WHERE t.lead_id = l.id AND t.completed_at IS NULL';
  if (!anyShared()) return base;
  return viewer ? `${base} AND ${workSql(viewer, 'tasks', 't')} AND ${listedTaskSql(viewer, 't')}` : `${base} AND NOT ${sharedSql('t.lead_id')}`;
}
// Follow-ups are judged by the Indian calendar day, not the server's UTC day.
const TASKS: Record<string, (open: string) => string> = {
  overdue: (open) => `EXISTS (${open} AND datetime(t.due_at) < datetime('now'))`,
  today: (open) => `EXISTS (${open} AND date(t.due_at, '+330 minutes') = date('now', '+330 minutes') AND datetime(t.due_at) >= datetime('now'))`,
  upcoming: (open) => `EXISTS (${open} AND date(t.due_at, '+330 minutes') > date('now', '+330 minutes'))`,
  none: (open) => `NOT EXISTS (${open})`,
};

const SORTS: Record<string, string> = {
  activity: 'l.last_activity_at DESC',
  newest: 'l.created_at DESC',
  oldest: 'l.created_at ASC',
  score: 'l.score DESC, l.last_activity_at DESC',
  budget_high: 'l.budget_lakhs IS NULL, l.budget_lakhs DESC',
  budget_low: 'l.budget_lakhs IS NULL, l.budget_lakhs ASC',
  name: 'l.name COLLATE NOCASE ASC',
};

export const leadSort = (q: Query) => SORTS[text(q, 'sort')] ?? SORTS.activity;

/**
 * A number from a calling list (CP or old database) that has not turned into a real enquiry yet: not interested,
 * no site visit, not Hot. These live on the Campaign leads page. Once one becomes interested, gets a visit or turns Hot,
 * it shows on the main Leads page as well, marked with its list.
 */
const campaignOnly = (visit: string) => `(l.call_list_id IS NOT NULL AND l.enquired_at IS NULL AND COALESCE(l.temperature, '') != 'Hot'
  AND l.stage NOT IN ('Qualified','Site Visit Scheduled','Site Visit Done','Working Deal','Booked')
  AND NOT EXISTS (SELECT 1 FROM site_visits sv WHERE sv.lead_id = l.id AND sv.status != 'Cancelled'${visit}))`;
/** For raw leads. On a leadView use campaignOnlySql(viewer), which counts only the visits that viewer may see. */
export const CAMPAIGN_ONLY_SQL = campaignOnly('');
export const campaignOnlySql = (viewer?: Viewer) => (viewer && anyShared() ? campaignOnly(` AND ${workSql(viewer, 'site_visits', 'sv')}`) : CAMPAIGN_ONLY_SQL);

/**
 * "Real enquiries only", as SQL. With Calling switched off in Settings there is no Campaign leads page, so nothing is
 * kept apart: every lead shows on the Leads page and in the counts, as before.
 */
export const enquiriesSql = (viewer?: Viewer) => (featureOn('dialer') ? `NOT ${campaignOnlySql(viewer)}` : '1 = 1');

/**
 * A dropped filter must never widen what someone sees, so this only ever adds conditions.
 * `viewer`: pass it with a leadView, so follow-ups, visits and the owner filter use only what that person may know.
 */
export function leadFilters(q: Query, options: { skipStage?: boolean; nameOnly?: boolean; viewer?: Viewer } = {}): Clause {
  const { viewer } = options;
  const open = openTask(viewer);
  const where: string[] = [];
  const params: (string | number)[] = [];
  const equal = (column: string, value: string) => {
    if (value) { where.push(`${column} = ?`); params.push(value); }
  };

  /**
   * An id goes in as a number. In a leadView with a shared lead some columns are worked out, so SQLite no longer turns
   * a text '5' into the number 5 there, and nothing would match.
   */
  const equalId = (column: string, value: string) => {
    if (value) { where.push(`${column} = ?`); params.push(Number(value)); }
  };

  const search = text(q, 'q');
  if (search) {
    // A plain number also finds a lead by its ID.
    const byId = /^\d{1,9}$/.test(search);
    // nameOnly: the AI assistant searches names and ids only, so it cannot test or rebuild hidden phone numbers.
    if (options.nameOnly) {
      where.push(`(l.name LIKE ?${byId ? ' OR l.id = ?' : ''})`);
      params.push(`%${search}%`, ...(byId ? [Number(search)] : []));
    } else {
      where.push(`(l.name LIKE ? OR l.phone LIKE ? OR l.email LIKE ?${byId ? ' OR l.id = ?' : ''})`);
      params.push(`%${search}%`, `%${search}%`, `%${search}%`, ...(byId ? [Number(search)] : []));
    }
  }
  // Which leads: real enquiries (the Leads page), calling-list numbers (the Campaign leads page), or all (searches).
  const kind = text(q, 'kind');
  if (kind === 'enquiries') where.push(enquiriesSql(viewer));
  else if (kind === 'campaign') where.push('l.call_list_id IS NOT NULL');
  equalId('l.call_list_id', text(q, 'list'));
  equal('l.utm_campaign', text(q, 'campaign'));
  equal('l.adset', text(q, 'adset'));
  equal('l.ad', text(q, 'ad'));
  equal('l.last_disposition', text(q, 'disposition'));
  if (!options.skipStage) equal('l.stage', text(q, 'stage'));
  equal('l.source', text(q, 'source'));
  equal('l.temperature', text(q, 'temperature'));
  equalId('l.project_id', text(q, 'project'));

  const owner = text(q, 'owner');
  if (owner === 'none') where.push('l.owner_id IS NULL');
  else if (owner && viewer && anyShared() && seesPerson(viewer, Number(owner))) {
    // Everyone with a part counts as working it. Only for people the viewer may see: otherwise the filter would tell who is on a lead.
    where.push(`(l.owner_id = ? OR EXISTS (SELECT 1 FROM lead_members om WHERE om.lead_id = l.id AND om.user_id = ? AND om.status != 'removed'))`);
    params.push(Number(owner), Number(owner));
  } else equalId('l.owner_id', owner);

  const label = text(q, 'label');
  if (label) { where.push('l.labels LIKE ?'); params.push(`%${JSON.stringify(label)}%`); }

  const configuration = text(q, 'configuration');
  if (configuration) { where.push('l.configuration LIKE ?'); params.push(`%${configuration}%`); }

  const created = [text(q, 'created_from'), text(q, 'created_to')];
  if (created[0]) { where.push('datetime(l.created_at) >= datetime(?)'); params.push(created[0]); }
  if (created[1]) { where.push('datetime(l.created_at) <= datetime(?)'); params.push(created[1]); }

  const budget = BUDGETS[text(q, 'budget')];
  if (budget) where.push(budget);
  const budgetMax = Number(text(q, 'budget_max'));
  if (budgetMax > 0) { where.push('l.budget_lakhs <= ?'); params.push(budgetMax); }

  const tasks = list(q, 'task').map((t) => TASKS[t]?.(open)).filter(Boolean);
  if (tasks.length) where.push(`(${tasks.join(' OR ')})`);
  if (text(q, 'overdue') === '1') where.push(TASKS.overdue(open));

  const action = text(q, 'action');
  if (action) { where.push(`EXISTS (${open} AND t.type = ?)`); params.push(action); }

  if (text(q, 'unread') === '1') where.push('l.unread_count > 0');
  if (text(q, 'waiting') === '1') where.push('l.first_response_at IS NULL');
  return { where, params };
}

export const clauseSql = (clause: Clause) => clause.where.map((w) => ` AND ${w}`).join('');
