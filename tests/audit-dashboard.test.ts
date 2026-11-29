// Dashboard numbers agree with the lists they open, and cut days and months by India time.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('audit-dashboard');
let h: Harness;
let db: typeof import('../server/db.ts');
let times: typeof import('../server/services/phoneCalls.ts');
let projectId = 0;
let phoneSeq = 0;

const IST_MS = 330 * 60000;
const api = (path: string, who = 'admin') => h.call('GET', `/api${path}`, who);
/** A stored UTC time as a moment. */
const moment = (stored: string) => Date.parse(`${stored.replace(' ', 'T')}Z`);
/** Midnight India time on the 1st of this month, as a moment. */
const monthStartMs = () => {
  const ist = new Date(Date.now() + IST_MS);
  return Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), 1) - IST_MS;
};

function addLead(fields: Record<string, string | number | null> = {}) {
  phoneSeq += 1;
  const row: Record<string, string | number | null> = { name: `Audit lead ${phoneSeq}`, phone: `+91980000${String(phoneSeq).padStart(4, '0')}`, project_id: projectId, ...fields };
  const keys = Object.keys(row);
  return db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id;
}
let unitSeq = 0;
function addBooking(leadId: number, amount: number, createdAt: string) {
  unitSeq += 1;
  const unit = db.run('INSERT INTO units(project_id, tower, floor, number) VALUES(?, ?, ?, ?)', projectId, 'Z', 1, `Z-${unitSeq}`).id;
  return db.run('INSERT INTO bookings(lead_id, unit_id, amount_lakhs, status, created_at) VALUES(?, ?, ?, ?, ?)', leadId, unit, amount, 'active', createdAt).id;
}

before(async () => {
  h = await startHarness(dir);
  db = await import('../server/db.ts');
  times = await import('../server/services/phoneCalls.ts');
  projectId = db.run(`INSERT INTO projects(name) VALUES('Audit Towers')`).id;
  await h.addUser('closer', 'closing_manager', [projectId]);
  await h.addUser('tele', 'telecaller', [projectId]);
});

after(() => h.stop());

test('"Booked this month" and its revenue are the active bookings made this India month, as the bookings list shows', async () => {
  const start = monthStartMs();
  // Booked last month (11:59 PM on the last day, India time), but touched by a note today.
  const old = addLead({ stage: 'Booked', owner_id: h.ids.closer, updated_at: db.nowIso() });
  addBooking(old, 70, times.storedTime(start - 60_000));
  // Booked directly this month (12:01 AM on the 1st, India time), with no approval behind it.
  const fresh = addLead({ stage: 'Booked', owner_id: h.ids.closer });
  addBooking(fresh, 50, times.storedTime(start + 60_000));

  const dash = (await api('/dashboard')).data;
  const list = (await api('/bookings')).data.bookings.filter((b: any) => b.status === 'active' && moment(b.created_at) >= start);
  assert.equal(dash.stats.bookedThisMonth, list.length, 'the tile and the list it opens agree');
  assert.ok(list.some((b: any) => b.lead_id === fresh) && !list.some((b: any) => b.lead_id === old));
  const value = Math.round(list.reduce((t: number, b: any) => t + b.amount_lakhs, 0) * 100) / 100;
  assert.equal(Math.round(dash.stats.revenueLakhs * 100) / 100, value, 'revenue is the value of those bookings');

  // The leaderboard counts the same bookings, and the person's Performance page for this month shows the same number.
  const row = dash.leaderboard.find((u: any) => u.id === h.ids.closer);
  const mine = list.filter((b: any) => [old, fresh].includes(b.lead_id)).length;
  assert.equal(row.booked_month, mine);
  const range = `created_from=${encodeURIComponent(new Date(start).toISOString())}&created_to=${encodeURIComponent(new Date().toISOString())}`;
  const perf = (await api(`/performance?owner=${h.ids.closer}&${range}`)).data;
  assert.equal(perf.agents.find((a: any) => a.id === h.ids.closer).booked, row.booked_month);
});

test('"Hot leads" counts every Hot lead, as the leads list filtered to Hot does', async () => {
  addLead({ temperature: 'Hot', stage: 'Booked' });
  addLead({ temperature: 'Hot', stage: 'Contacted' });
  const dash = (await api('/dashboard')).data;
  const list = (await api('/leads?temperature=Hot&page_size=500')).data;
  assert.equal(dash.stats.hot, list.total);
});

test('"Overdue follow-ups" for a telecaller counts only their own tasks, as their Follow-ups list does', async () => {
  // The telecaller handed this lead to the closer, who now owns an overdue task on it.
  const lead = addLead({ presales_id: h.ids.tele, owner_id: h.ids.closer });
  db.run('INSERT INTO tasks(lead_id, owner_id, due_at) VALUES(?, ?, ?)', lead, h.ids.closer, times.storedTime(Date.now() - 3_600_000));
  const dash = (await api('/dashboard', 'tele')).data;
  const summary = (await api('/followups/summary', 'tele')).data;
  const list = (await api('/followups?view=overdue', 'tele')).data;
  assert.equal(dash.stats.overdueTasks, summary.overdue);
  assert.equal(dash.stats.overdueTasks, list.tasks.length);
});

test('"Unread WhatsApp" counts only the chats in the person\'s own inbox', async () => {
  const mine = db.run(`INSERT INTO wa_numbers(label, display_number, phone_number_id, user_id) VALUES('Tele', '+919811100001', 'audit-tele', ?)`, h.ids.tele).id;
  const other = db.run(`INSERT INTO wa_numbers(label, display_number, phone_number_id) VALUES('Office', '+919811100002', 'audit-office')`).id;
  const now = db.nowIso();
  // In the telecaller's lead scope (presales), but on another number and owned by someone else.
  addLead({ presales_id: h.ids.tele, owner_id: h.ids.closer, wa_number_id: other, unread_count: 2, last_message_at: now });
  addLead({ owner_id: h.ids.tele, wa_number_id: mine, unread_count: 1, last_message_at: now });
  const dash = (await api('/dashboard', 'tele')).data;
  const inbox = (await api('/inbox?unread=1', 'tele')).data.conversations;
  assert.equal(dash.stats.unread, inbox.length);
  assert.equal(dash.stats.unread, 1);
});

test('"Approvals waiting" leaves out discount requests while Discounts is switched off, as the Approvals list does', async () => {
  const lead = addLead({ owner_id: h.ids.closer });
  db.run(`INSERT INTO approvals(type, lead_id, discount_percent, status, requested_by) VALUES('discount', ?, 2, 'pending', ?)`, lead, h.ids.closer);
  const pending = async () => (await api('/approvals')).data.approvals.filter((a: any) => a.status === 'pending').length;
  assert.equal((await api('/dashboard')).data.stats.pendingApprovals, await pending());
  assert.equal((await h.call('PUT', '/api/features', 'admin', { discounts: false })).status, 200);
  try {
    assert.equal((await api('/dashboard')).data.stats.pendingApprovals, await pending());
  } finally {
    await h.call('PUT', '/api/features', 'admin', { discounts: true });
  }
});

test('"Call outcomes" counts leads by their last call result, as the leads list filtered by result does', async () => {
  addLead({ last_disposition: 'Not Reachable' });
  addLead({ last_disposition: 'Not Reachable' });
  const dash = (await api('/dashboard')).data;
  const bar = dash.callOutcomes.find((r: any) => r.label === 'Not Reachable');
  const list = (await api(`/leads?disposition=${encodeURIComponent('Not Reachable')}&page_size=500`)).data;
  assert.ok(bar, 'the bar is shown');
  assert.equal(bar.value, list.total);
});

test('Performance with no dates covers the last 30 India days, the same as the page\'s "Last 30 days"', async () => {
  const lead = addLead({ owner_id: h.ids.tele });
  const first = moment(times.istDayStart(-29)); // midnight India time, 29 days ago
  db.run('INSERT INTO tasks(lead_id, owner_id, due_at) VALUES(?, ?, ?)', lead, h.ids.tele, times.storedTime(first - 60_000)); // 11:59 PM the day before
  db.run('INSERT INTO tasks(lead_id, owner_id, due_at) VALUES(?, ?, ?)', lead, h.ids.tele, times.storedTime(first + 60_000)); // 12:01 AM, inside
  const last30 = `created_from=${encodeURIComponent(new Date(first).toISOString())}&created_to=${encodeURIComponent(new Date(moment(times.istDayStart(1)) - 1).toISOString())}`;
  const plain = (await api('/performance')).data.agents.find((a: any) => a.id === h.ids.tele);
  const page = (await api(`/performance?${last30}`)).data.agents.find((a: any) => a.id === h.ids.tele);
  assert.equal(plain.missed, page.missed);
  assert.equal(plain.due, page.due);
  assert.equal((await api('/performance')).data.totals.missed, (await api(`/performance?${last30}`)).data.totals.missed);
});

test('menu badges count unread chats and approvals the way the dashboard and the screens they open do', async () => {
  // Marked unread but never messaged, so the inbox does not list it.
  addLead({ owner_id: h.ids.tele, unread_count: 2 });
  const chat = addLead({ owner_id: h.ids.tele, unread_count: 1, last_message_at: db.nowIso() });
  // Someone else's request on the telecaller's lead: a telecaller's Approvals page does not show it.
  db.run(`INSERT INTO approvals(type, lead_id, requested_by, status) VALUES('discount', ?, ?, 'pending')`, chat, h.ids.closer);
  for (const who of ['admin', 'tele']) {
    const badge = (await api('/followups/summary', who)).data;
    const dash = (await api('/dashboard', who)).data.stats;
    assert.equal(badge.unread, dash.unread, `${who}: unread badge = dashboard tile`);
    assert.equal(badge.approvals, dash.pendingApprovals, `${who}: approvals badge = dashboard tile`);
  }
  const shownToTele = (await api('/approvals', 'tele')).data.approvals.filter((a: any) => a.status === 'pending').length;
  assert.equal((await api('/followups/summary', 'tele')).data.approvals, shownToTele, 'the badge counts what the Approvals page shows');
});

test('the brief\'s "waiting for a first response" link opens only unanswered leads', async () => {
  addLead({ stage: 'Not Contacted', first_response_at: null });
  const brief = (await api('/brief')).data;
  const waiting = brief.links.find((l: string | null) => l?.startsWith('/leads?stage=Not%20Contacted') && !l.includes('owner='));
  assert.ok(waiting, 'the brief mentions waiting leads');
  assert.ok(waiting.includes('waiting=1'), 'the link carries the "no first response" rule');
});

test('"Unassigned leads" ignores the "Assigned to" choice, and "Overdue follow-ups" counts by the task owner like its list', async () => {
  addLead({ owner_id: null });
  const all = (await api('/dashboard')).data.stats.unassigned;
  assert.ok(all > 0);
  assert.equal((await api(`/dashboard?owner=${h.ids.tele}`)).data.stats.unassigned, all, 'an owner filter does not make it 0');

  // The closer's lead, but the follow-up belongs to the telecaller and is overdue.
  const lead = addLead({ owner_id: h.ids.closer });
  db.run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', lead, h.ids.tele, 'Call back', times.storedTime(Date.now() - 3_600_000));
  for (const owner of [h.ids.tele, h.ids.closer]) {
    const tile = (await api(`/dashboard?owner=${owner}`)).data.stats.overdueTasks;
    const list = (await api(`/followups?view=overdue&owner=${owner}`)).data.tasks.length;
    assert.equal(tile, list, `owner ${owner}: the tile and the Follow-ups list agree`);
  }
});
