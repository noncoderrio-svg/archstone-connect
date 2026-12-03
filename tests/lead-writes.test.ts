// Release C, lead write services. Part 1 pins what the screens' routes do today (status, message, rows written),
// so moving the rules into server/services/leadWrites.ts changes nothing for them. Part 2 tests the new service options.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('lead-writes');
let h: Harness;
let seq = 0;
let project = 0;

function addLead(fields: Record<string, string | number | null> = {}) {
  seq += 1;
  const row: Record<string, string | number | null> = { name: `Write lead ${seq}`, phone: `+91955${String(seq).padStart(7, '0')}`, source: 'Referral', ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const lead = (id: number) => h.db.get('SELECT * FROM leads WHERE id = ?', id) as any;
const plain = (rows: any[]) => rows.map((r) => ({ ...r }));
const activities = (id: number) => plain(h.db.all('SELECT type, title, body, actor_id FROM activities WHERE lead_id = ? ORDER BY id', id));
const audits = (action: string) => plain(h.db.all('SELECT actor_id, entity, entity_id, detail FROM audit_log WHERE action = ? ORDER BY id', action));
const lastAudit = (action: string) => audits(action).at(-1);
const notes = (userId: number, title: string) => plain(h.db.all('SELECT title, body, link, kind FROM notifications WHERE user_id = ? AND title = ? ORDER BY id', userId, title));
const future = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');

before(async () => {
  h = await startHarness(dir);
  project = (h.db.get('SELECT id FROM projects ORDER BY id LIMIT 1') as any).id;
  await h.addUser('tele', 'telecaller');
  await h.addUser('tele2', 'telecaller');
  await h.addUser('teleR', 'telecaller');
  await h.addUser('mgr', 'closing_manager');
  await h.addUser('site', 'site_head', [project]);
  await h.addUser('pay', 'payment_followup');
  await h.addUser('gone', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.mgr, h.ids.tele);
  h.db.run(`UPDATE users SET data_scope = 'all' WHERE id = ?`, h.ids.pay);
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'lead.reassign', 1)`, h.ids.teleR);
  h.db.run(`UPDATE users SET status = 'inactive' WHERE id = ?`, h.ids.gone);
});
after(() => h.stop());

// ---------------------------------------------------------------- Part 1: the routes as they are

test('assign: permission, team limit, scope and an inactive target refuse with today\'s messages, and nothing moves', async () => {
  const a = addLead({ owner_id: h.ids.tele });
  const outside = addLead({ owner_id: h.ids.tele2 });

  const noPerm = await h.call('POST', '/api/leads/assign', 'tele', { lead_ids: [a], owner_id: h.ids.tele2 });
  assert.deepEqual([noPerm.status, noPerm.data.error], [403, 'You do not have permission to do that.']);

  const team = await h.call('POST', '/api/leads/assign', 'mgr', { lead_ids: [a], owner_id: h.ids.tele2 });
  assert.deepEqual([team.status, team.data.error], [403, 'You can assign leads only within your team.']);

  const scope = await h.call('POST', '/api/leads/assign', 'mgr', { lead_ids: [a, outside], owner_id: h.ids.mgr });
  assert.deepEqual([scope.status, scope.data.error], [404, 'Lead not found.']);
  assert.equal(lead(a).owner_id, h.ids.tele, 'the visible lead did not move either');

  const b = addLead({ owner_id: h.ids.tele });
  const inactive = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [a, b], owner_id: h.ids.gone });
  assert.deepEqual([inactive.status, inactive.data.error], [400, 'That user is not active.']);
  assert.equal(lead(a).owner_id, h.ids.tele);
  assert.equal(lead(b).owner_id, h.ids.tele);

  const empty = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [], owner_id: h.ids.tele2 });
  assert.equal(empty.status, 400);
});

test('assign: a protected lead needs a manager, and a reason of at least 5 characters', async () => {
  const hot = addLead({ owner_id: h.ids.tele, presales_id: h.ids.teleR, temperature: 'Hot' });
  const hot2 = addLead({ owner_id: h.ids.tele, presales_id: h.ids.teleR, temperature: 'Hot' });

  const one = await h.call('POST', '/api/leads/assign', 'teleR', { lead_ids: [hot], owner_id: h.ids.tele2, override_reason: 'Long enough reason' });
  assert.deepEqual([one.status, one.data.error], [403, `${lead(hot).name} is protected (Hot lead). Only a manager can move it.`]);
  const two = await h.call('POST', '/api/leads/assign', 'teleR', { lead_ids: [hot, hot2], owner_id: h.ids.tele2 });
  assert.deepEqual([two.status, two.data.error], [403, '2 leads are protected (Hot lead). Only a manager can move them.']);

  const short = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [hot], owner_id: h.ids.tele2, override_reason: ' abcd ' });
  assert.deepEqual([short.status, short.data.error], [428, `Protected: ${lead(hot).name} (Hot lead). Type a reason to move it.`]);

  const many = [0, 1, 2, 3, 4, 5].map(() => addLead({ owner_id: h.ids.tele, stage: 'Working Deal' }));
  const big = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: many, owner_id: h.ids.tele2 });
  const listed = many.slice(0, 5).map((id) => `${lead(id).name} (In negotiation)`).join(', ');
  assert.deepEqual([big.status, big.data.error], [428, `Protected: ${listed} and 1 more. Type a reason to move them.`]);
  assert.ok(many.every((id) => lead(id).owner_id === h.ids.tele));

  const booked = addLead({ owner_id: h.ids.tele, stage: 'Booked' });
  const visited = addLead({ owner_id: h.ids.tele, stage: 'Site Visit Done' });
  const kinds = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [booked, visited], owner_id: h.ids.tele2 });
  assert.equal(kinds.status, 428);
  assert.match(kinds.data.error, /\(Booked\).*\(Site visit done\)/);
});

test('assign: the same owner, or no owner, is never guarded; a move writes the owner, presales, timeline, alert and audit', async () => {
  const same = addLead({ owner_id: h.ids.tele2, temperature: 'Hot' });
  const unowned = addLead({ temperature: 'Hot' });
  const r = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [same, unowned], owner_id: h.ids.tele2 });
  assert.deepEqual([r.status, r.data], [200, { ok: true, overridden: 0 }]);
  assert.equal(lead(unowned).owner_id, h.ids.tele2);
  assert.equal(lead(unowned).presales_id, h.ids.tele2, 'a telecaller target also becomes presales');
  assert.deepEqual(activities(unowned).at(-1), { type: 'assign', title: 'Assigned to tele2', body: 'Reassigned', actor_id: h.ids.admin });
  assert.deepEqual(notes(h.ids.tele2, 'Lead assigned to you').filter((n) => n.link === `/leads/${same}`), [
    { title: 'Lead assigned to you', body: lead(same).name, link: `/leads/${same}`, kind: 'new_lead' },
  ], 'alerted even though the owner did not change');
  assert.deepEqual(lastAudit('lead.reassign'), { actor_id: h.ids.admin, entity: 'lead', entity_id: `${same},${unowned}`, detail: `to user ${h.ids.tele2}` });

  const toMgr = addLead({ owner_id: h.ids.tele, presales_id: h.ids.tele });
  assert.equal((await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [toMgr], owner_id: h.ids.mgr })).status, 200);
  assert.equal(lead(toMgr).presales_id, h.ids.tele, 'a non-telecaller target leaves presales alone');

  const hot = addLead({ owner_id: h.ids.tele, temperature: 'Hot' });
  const ok = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [hot], owner_id: h.ids.tele2, override_reason: '  Agent on leave  ' });
  assert.deepEqual([ok.status, ok.data], [200, { ok: true, overridden: 1 }]);
  assert.deepEqual(lastAudit('lead.protection_override'), {
    actor_id: h.ids.admin, entity: 'lead', entity_id: String(hot), detail: `Hot lead; from user ${h.ids.tele} to ${h.ids.tele2}; reason: Agent on leave`,
  });
  assert.deepEqual(activities(hot).slice(-2), [
    { type: 'assign', title: 'Assigned to tele2', body: 'Reassigned', actor_id: h.ids.admin },
    { type: 'assign', title: 'Protected lead moved by a manager', body: 'Hot lead. Reason: Agent on leave', actor_id: h.ids.admin },
  ]);
});

test('auto-distribute: permission, the manager\'s own scope, targets from the whole company, audit, and waiting', async () => {
  const denied = await h.call('POST', '/api/leads/auto-distribute', 'tele', {});
  assert.deepEqual([denied.status, denied.data.error], [403, 'You do not have permission to do that.']);

  // Today the targets are any active telecaller, not only the manager's team. Push the team's telecaller to the back.
  h.db.run(`UPDATE users SET last_assigned_at = '9999-12-31 00:00:00' WHERE id = ?`, h.ids.tele);
  const mine = addLead({ presales_id: h.ids.tele });
  const notMine = addLead({});
  const r = await h.call('POST', '/api/leads/auto-distribute', 'mgr', {});
  assert.equal(r.status, 200);
  assert.deepEqual(r.data, { assigned: 1, waiting: 0 });
  const owner = h.db.get('SELECT id, name, role FROM users WHERE id = ?', lead(mine).owner_id) as any;
  assert.equal(owner.role, 'telecaller');
  assert.notEqual(owner.id, h.ids.tele, 'went to a telecaller outside the manager\'s team');
  assert.equal(lead(notMine).owner_id, null, 'a lead outside the manager\'s scope stays unassigned');
  assert.deepEqual(activities(mine).at(-1), { type: 'assign', title: `Assigned to ${owner.name}`, body: 'Auto distributed', actor_id: h.ids.mgr });
  assert.equal(notes(owner.id, 'Lead assigned to you').filter((n) => n.link === `/leads/${mine}`).length, 1);
  assert.deepEqual(lastAudit('lead.auto_distribute'), { actor_id: h.ids.mgr, entity: 'lead', entity_id: '', detail: '1 leads' });
  assert.match((h.db.get('SELECT last_assigned_at FROM users WHERE id = ?', owner.id) as any).last_assigned_at, /^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.001$/);
  h.db.run('UPDATE users SET last_assigned_at = NULL WHERE id = ?', h.ids.tele);

  // Nobody free: the leads wait.
  const active = (h.db.all(`SELECT id FROM users WHERE role = 'telecaller' AND status = 'active'`) as any[]).map((u) => u.id);
  h.db.run(`UPDATE users SET status = 'inactive' WHERE id IN (${active.join(',')})`);
  const waiting = addLead({ presales_id: h.ids.mgr });
  const none = await h.call('POST', '/api/leads/auto-distribute', 'mgr', {});
  h.db.run(`UPDATE users SET status = 'active' WHERE id IN (${active.join(',')})`);
  assert.deepEqual([none.status, none.data], [200, { assigned: 0, waiting: 1 }]);
  assert.equal(lead(waiting).owner_id, null);
  assert.deepEqual(lastAudit('lead.auto_distribute').detail, '0 leads');
  h.db.run('UPDATE leads SET deleted_at = ? WHERE id IN (?, ?)', future(0), waiting, notMine);
});

test('stage: unknown, booked rules (in order), lost reason, view-only, scope, and a same-stage no-op', async () => {
  const booked = addLead({ owner_id: h.ids.tele, stage: 'Booked', project_id: project });
  const byMgr = await h.call('POST', `/api/leads/${booked}/stage`, 'mgr', { stage: 'Working Deal' });
  assert.deepEqual([byMgr.status, byMgr.data.error], [403, 'Only an admin or site head can change a booked lead.']);
  const order = await h.call('POST', `/api/leads/${booked}/stage`, 'mgr', { stage: 'Booked' });
  assert.deepEqual([order.status, order.data.error], [403, 'Only an admin or site head can change a booked lead.'], 'the booked-lead rule comes first');
  const bySite = await h.call('POST', `/api/leads/${booked}/stage`, 'site', { stage: 'Working Deal' });
  assert.deepEqual([bySite.status, bySite.data], [200, { ok: true }]);
  assert.equal(lead(booked).stage, 'Working Deal');
  assert.deepEqual(activities(booked).at(-1), { type: 'stage', title: 'Stage: Booked → Working Deal', body: '', actor_id: h.ids.site });
  assert.equal(audits('lead.stage').length, 0, 'a stage change writes no audit row');

  const l = addLead({ owner_id: h.ids.tele });
  const unknown = await h.call('POST', `/api/leads/${l}/stage`, 'tele', { stage: 'Made Up' });
  assert.deepEqual([unknown.status, unknown.data.error], [400, 'Unknown stage.']);
  const toBooked = await h.call('POST', `/api/leads/${l}/stage`, 'tele', { stage: 'Booked' });
  assert.deepEqual([toBooked.status, toBooked.data.error], [400, 'Bookings are created through an approved booking request.']);
  const lost = await h.call('POST', `/api/leads/${l}/stage`, 'tele', { stage: 'Lost' });
  assert.deepEqual([lost.status, lost.data.error], [400, 'Please choose a lost reason.']);
  const view = await h.call('POST', `/api/leads/${l}/stage`, 'pay', { stage: 'Contacted' });
  assert.deepEqual([view.status, view.data.error], [403, 'Your role can view this customer but not work the lead.']);
  const scope = await h.call('POST', `/api/leads/${l}/stage`, 'tele2', { stage: 'Contacted' });
  assert.deepEqual([scope.status, scope.data.error], [404, 'Lead not found.']);
  const badId = await h.call('POST', '/api/leads/abc/stage', 'tele', { stage: 'Contacted' });
  assert.deepEqual([badId.status, badId.data.error], [400, 'Invalid id.']);

  const before = activities(l).length;
  const same = await h.call('POST', `/api/leads/${l}/stage`, 'tele', { stage: 'Not Contacted' });
  assert.deepEqual([same.status, same.data], [200, { ok: true }]);
  assert.equal(activities(l).length, before, 'same stage: nothing written');

  const lostOk = await h.call('POST', `/api/leads/${l}/stage`, 'tele', { stage: 'Lost', lost_reason: 'Budget mismatch' });
  assert.equal(lostOk.status, 200);
  assert.deepEqual([lead(l).stage, lead(l).lost_reason], ['Lost', 'Budget mismatch']);
  assert.deepEqual(activities(l).at(-1), { type: 'stage', title: 'Stage: Not Contacted → Lost', body: 'Budget mismatch', actor_id: h.ids.tele });
});

test('temperature: order of checks, who may decide, the Hot rule, junk ids, and the audit row', async () => {
  const theirs = addLead({ owner_id: h.ids.mgr, presales_id: h.ids.tele, score: 10, temperature: 'Cold' });
  const notOwner = await h.call('POST', `/api/leads/${theirs}/temperature`, 'tele', { temperature: 'Lukewarm' });
  assert.deepEqual([notOwner.status, notOwner.data.error], [403, 'Only the lead\'s owner or a manager can set its temperature.'], 'refused before the body is read');
  const view = await h.call('POST', `/api/leads/${theirs}/temperature`, 'pay', { temperature: 'Warm' });
  assert.deepEqual([view.status, view.data.error], [403, 'Your role can view this customer but not work the lead.']);
  const junk = await h.call('POST', '/api/leads/abc/temperature', 'admin', { temperature: 'Warm' });
  assert.deepEqual([junk.status, junk.data.error], [404, 'Lead not found.'], 'this route reads ids with Number(), so junk is not found');

  const mine = addLead({ owner_id: h.ids.tele, score: 10, temperature: 'Cold' });
  const bad = await h.call('POST', `/api/leads/${mine}/temperature`, 'tele', { temperature: 'Lukewarm' });
  assert.equal(bad.status, 400);
  const hot = await h.call('POST', `/api/leads/${mine}/temperature`, 'tele', { temperature: 'Hot' });
  assert.deepEqual([hot.status, hot.data.error], [403, 'Ask a manager to mark this lead Hot. Its score says it is not Hot yet.']);

  const warm = await h.call('POST', `/api/leads/${mine}/temperature`, 'tele', { temperature: 'Warm', note: '  Called twice ' });
  assert.deepEqual([warm.status, warm.data], [200, { ok: true }]);
  assert.deepEqual([lead(mine).temperature, lead(mine).temperature_set_by, lead(mine).temperature_note], ['Warm', h.ids.tele, 'Called twice']);
  assert.deepEqual(lastAudit('lead.temperature'), { actor_id: h.ids.tele, entity: 'lead', entity_id: String(mine), detail: 'Warm: Called twice' });
  assert.equal(activities(mine).length, 0, 'no timeline row, only score history');

  assert.equal((await h.call('POST', `/api/leads/${mine}/temperature`, 'admin', { temperature: 'Hot' })).status, 200);
  const locked = await h.call('POST', `/api/leads/${mine}/temperature`, 'tele', { temperature: null });
  assert.deepEqual([locked.status, locked.data.error], [403, 'A manager set this temperature. Ask a manager to change it.']);
  assert.equal((await h.call('POST', `/api/leads/${mine}/temperature`, 'admin', { temperature: null })).status, 200);
  assert.deepEqual(lastAudit('lead.temperature'), { actor_id: h.ids.admin, entity: 'lead', entity_id: String(mine), detail: 'automatic' });
  assert.notEqual(lead(mine).temperature_set_by, h.ids.admin, 'handed back to the score');
});

test('follow-up create: owner is the lead owner, the date is stored as sent, scope and view-only refuse, no audit', async () => {
  const l = addLead({ owner_id: h.ids.tele });
  const r = await h.call('POST', `/api/leads/${l}/tasks`, 'admin', { type: 'Call back', due_at: '2099-01-02 10:00:00', notes: 'Ask about loan' });
  assert.deepEqual([r.status, r.data], [201, { ok: true }]);
  const task = h.db.get('SELECT * FROM tasks WHERE lead_id = ? ORDER BY id DESC', l) as any;
  assert.deepEqual([task.owner_id, task.type, task.due_at, task.notes], [h.ids.tele, 'Call back', '2099-01-02 10:00:00', 'Ask about loan']);
  assert.deepEqual(activities(l).at(-1), { type: 'task', title: 'Follow-up set: Call back', body: 'Ask about loan', actor_id: h.ids.admin });

  const raw = await h.call('POST', `/api/leads/${l}/tasks`, 'tele', { type: 'Meeting', due_at: '2099-12-05T04:30:00.000Z' });
  assert.equal(raw.status, 201);
  assert.equal((h.db.get('SELECT due_at FROM tasks WHERE lead_id = ? ORDER BY id DESC', l) as any).due_at, '2099-12-05T04:30:00.000Z', 'stored verbatim (the screens always send the plain form)');

  const unowned = addLead({});
  assert.equal((await h.call('POST', `/api/leads/${unowned}/tasks`, 'admin', { type: 'Call back', due_at: '2099-01-02 10:00:00' })).status, 201);
  assert.equal((h.db.get('SELECT owner_id FROM tasks WHERE lead_id = ?', unowned) as any).owner_id, h.ids.admin, 'no owner: the creator');

  const nonsense = await h.call('POST', `/api/leads/${l}/tasks`, 'tele', { type: 'Call back', due_at: 'not-a-date-at-all' });
  assert.deepEqual([nonsense.status, nonsense.data.error], [400, 'That follow-up date and time is not valid.']);
  const scope = await h.call('POST', `/api/leads/${l}/tasks`, 'tele2', { type: 'Call back', due_at: '2099-01-02 10:00:00' });
  assert.deepEqual([scope.status, scope.data.error], [404, 'Lead not found.']);
  const view = await h.call('POST', `/api/leads/${l}/tasks`, 'pay', { type: 'Call back', due_at: '2099-01-02 10:00:00' });
  assert.deepEqual([view.status, view.data.error], [403, 'Your role can view this customer but not work the lead.']);
  assert.equal((h.db.get(`SELECT COUNT(*) n FROM audit_log WHERE entity = 'task' OR action LIKE 'task.%'`) as any).n, 0);
});

test('follow-up snooze with a time, and complete twice, behave as today', async () => {
  const l = addLead({ owner_id: h.ids.tele });
  const t = h.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at, reminded, overdue_alerts, escalated) VALUES(?, ?, 'Call back', ?, 1, 2, 1)`, l, h.ids.tele, future(-1)).id;
  const moved = await h.call('POST', `/api/tasks/${t}/snooze`, 'tele', { due_at: '2099-03-04 05:06:07' });
  assert.deepEqual([moved.status, moved.data], [200, { ok: true, due_at: '2099-03-04 05:06:07' }]);
  const row = h.db.get('SELECT * FROM tasks WHERE id = ?', t) as any;
  assert.deepEqual([row.due_at, row.reminded, row.overdue_alerts, row.escalated, row.snoozes], ['2099-03-04 05:06:07', 0, 0, 0, 1]);
  const badFormat = await h.call('POST', `/api/tasks/${t}/snooze`, 'tele', { due_at: '2099-03-04T05:06' });
  assert.equal(badFormat.status, 400);

  assert.deepEqual((await h.call('POST', `/api/tasks/${t}/complete`, 'tele')).data, { ok: true });
  assert.equal((await h.call('POST', `/api/tasks/${t}/complete`, 'tele')).status, 200, 'completing again is accepted');
  assert.equal(activities(l).filter((a) => a.title === 'Completed: Call back').length, 2);
  const done = await h.call('POST', `/api/tasks/${t}/snooze`, 'tele', { minutes: 60 });
  assert.deepEqual([done.status, done.data.error], [404, 'Follow-up not found.']);
  const view = await h.call('POST', `/api/tasks/${t}/complete`, 'pay');
  assert.deepEqual([view.status, view.data.error], [403, 'Your role can view this customer but not work the lead.']);
});

test('the directory still gives the team limit', async () => {
  assert.deepEqual((await h.call('GET', '/api/directory', 'mgr')).data.team_ids, [h.ids.mgr, h.ids.tele]);
  assert.equal((await h.call('GET', '/api/directory', 'admin')).data.team_ids, null);
  assert.equal((await h.call('GET', '/api/directory', 'teleR')).data.team_ids, null);
});

// ---------------------------------------------------------------- Part 2: the shared services and their new options

type Services = typeof import('../server/services/leadWrites.ts');
let w: Services;
let leadsSvc: typeof import('../server/services/leads.ts');
let me: (who: string) => any;
const count = (sql: string, ...p: unknown[]) => (h.db.get(sql, ...p) as any).n as number;
const thrown = (fn: () => unknown) => {
  try { fn(); } catch (e: any) { return [e.status, e.message]; }
  return 'no error';
};

test('services load', async () => {
  w = await import('../server/services/leadWrites.ts');
  leadsSvc = await import('../server/services/leads.ts');
  const { userById } = await import('../server/auth.ts');
  me = (who: string) => userById(h.ids[who]);
});

test('planAssign runs every check and writes nothing; a missing reason is reported, not thrown', () => {
  const hot = addLead({ owner_id: h.ids.tele, temperature: 'Hot' });
  const mine = addLead({ owner_id: h.ids.tele2 });
  const writes = () => [count('SELECT COUNT(*) n FROM activities'), count('SELECT COUNT(*) n FROM audit_log'), count('SELECT COUNT(*) n FROM notifications')];
  const before = writes();
  const plan = w.planAssign({ user: me('admin') }, { leadIds: [hot, mine], ownerId: h.ids.tele2 });
  assert.deepEqual(writes(), before, 'no writes');
  assert.equal(lead(hot).owner_id, h.ids.tele);
  assert.equal(plan.needsReason, true);
  assert.deepEqual(plan.guarded.map((g) => [g.lead.id, g.why]), [[hot, 'Hot lead']]);
  assert.deepEqual(plan.target, { id: h.ids.tele2, name: 'tele2', role: 'telecaller', status: 'active' });
  assert.deepEqual(plan.unchanged, [mine]);
  assert.deepEqual(plan.leads.map((l) => l.id), [hot, mine]);
  assert.equal(w.planAssign({ user: me('admin') }, { leadIds: [hot], ownerId: h.ids.tele2, overrideReason: 'Agent on leave' }).needsReason, false);
  assert.equal(w.planAssign({ user: me('admin') }, { leadIds: [hot], ownerId: h.ids.tele2, overrideReason: ' abcd ' }).needsReason, true);

  assert.deepEqual(thrown(() => w.planAssign({ user: me('tele') }, { leadIds: [hot], ownerId: h.ids.tele2 })), [403, 'You do not have permission to do that.']);
  assert.deepEqual(thrown(() => w.planAssign({ user: me('mgr') }, { leadIds: [hot], ownerId: h.ids.tele2 })), [403, 'You can assign leads only within your team.']);
  assert.deepEqual(thrown(() => w.planAssign({ user: me('mgr') }, { leadIds: [mine], ownerId: h.ids.tele })), [404, 'Lead not found.']);
  assert.deepEqual(thrown(() => w.planAssign({ user: me('admin') }, { leadIds: [mine], ownerId: h.ids.gone })), [400, 'That user is not active.']);
  const seen = addLead({ owner_id: h.ids.tele, presales_id: h.ids.teleR, temperature: 'Hot' });
  assert.deepEqual(thrown(() => w.planAssign({ user: me('teleR') }, { leadIds: [seen], ownerId: h.ids.tele2, overrideReason: 'Long enough' })), [403, `${lead(seen).name} is protected (Hot lead). Only a manager can move it.`]);
  // Today's order is kept: a needed reason (428) is reported before an inactive target (400).
  assert.deepEqual(thrown(() => w.assignLeads({ user: me('admin') }, { leadIds: [hot], ownerId: h.ids.gone })), [428, `Protected: ${lead(hot).name} (Hot lead). Type a reason to move it.`]);
});

test('assignLeads on the AI path: quiet sends one alert per person, titles and audit name the AI, changed lists real moves', () => {
  const a = addLead({ owner_id: h.ids.tele });
  const b = addLead({});
  const same = addLead({ owner_id: h.ids.tele2 });
  const hot = addLead({ owner_id: h.ids.tele, temperature: 'Hot' });
  const actor = { user: me('admin'), ip: '10.0.0.9', via: 'ai' as const, actionId: 77 };
  const r = w.assignLeads(actor, { leadIds: [a, b, same, hot], ownerId: h.ids.tele2, overrideReason: 'Agent on leave' }, { quiet: true });
  assert.deepEqual(r, { ok: true, overridden: 1, changed: [a, b, hot] });
  assert.ok([a, b, same, hot].every((id) => lead(id).owner_id === h.ids.tele2));
  assert.equal(notes(h.ids.tele2, 'Lead assigned to you').filter((n) => [a, b, same, hot].map((id) => `/leads/${id}`).includes(n.link)).length, 0, 'no per-lead alert');
  assert.deepEqual(notes(h.ids.tele2, '3 leads assigned to you'), [{ title: '3 leads assigned to you', body: 'Assigned by Administrator', link: '/leads', kind: 'new_lead' }]);
  assert.deepEqual(activities(a).at(-1), { type: 'assign', title: 'Assigned to tele2 (via AI assistant)', body: 'Reassigned', actor_id: h.ids.admin });
  assert.deepEqual(activities(hot).at(-1), { type: 'assign', title: 'Protected lead moved by a manager (via AI assistant)', body: 'Hot lead. Reason: Agent on leave', actor_id: h.ids.admin });
  assert.deepEqual(lastAudit('lead.reassign'), { actor_id: h.ids.admin, entity: 'lead', entity_id: `${a},${b},${same},${hot}`, detail: `to user ${h.ids.tele2}; AI action #77` });
  assert.equal(lastAudit('lead.protection_override').detail, `Hot lead; from user ${h.ids.tele} to ${h.ids.tele2}; reason: Agent on leave; AI action #77`);
  assert.equal((h.db.get(`SELECT ip FROM audit_log WHERE action = 'lead.reassign' ORDER BY id DESC`) as any).ip, '10.0.0.9');

  // Not quiet: the per-lead alert as on the screen; a screen actor's rows carry no AI marks.
  const c = addLead({ owner_id: h.ids.tele });
  assert.deepEqual(w.assignLeads({ user: me('admin') }, { leadIds: [c], ownerId: h.ids.tele2 }), { ok: true, overridden: 0, changed: [c] });
  assert.equal(notes(h.ids.tele2, 'Lead assigned to you').filter((n) => n.link === `/leads/${c}`).length, 1);
  assert.equal(activities(c).at(-1).title, 'Assigned to tele2');
  assert.equal(lastAudit('lead.reassign').detail, `to user ${h.ids.tele2}`);
});

test('assignLead keeps its default, and takes quiet and via', () => {
  const a = addLead({});
  leadsSvc.assignLead(a, h.ids.tele, h.ids.admin, 'Because', { quiet: true, via: 'ai' });
  assert.equal(notes(h.ids.tele, 'Lead assigned to you').filter((n) => n.link === `/leads/${a}`).length, 0);
  assert.deepEqual(activities(a).at(-1), { type: 'assign', title: 'Assigned to tele (via AI assistant)', body: 'Because', actor_id: h.ids.admin });
  leadsSvc.assignLead(a, h.ids.tele2, h.ids.admin, 'Again');
  assert.equal(notes(h.ids.tele2, 'Lead assigned to you').filter((n) => n.link === `/leads/${a}`).length, 1);
  assert.equal(activities(a).at(-1).title, 'Assigned to tele2');
});

test('stage: the check writes nothing, the change reports changed/from/to, and the AI path marks the timeline', () => {
  const l = addLead({ owner_id: h.ids.tele });
  const check = w.checkLeadStage({ user: me('tele') }, l, { stage: 'Contacted' });
  assert.deepEqual([check.from, check.to, check.changed, check.lead.id], ['Not Contacted', 'Contacted', true, l]);
  assert.equal(activities(l).length, 0);
  assert.deepEqual(thrown(() => w.checkLeadStage({ user: me('tele') }, l, { stage: 'Lost' })), [400, 'Please choose a lost reason.']);
  assert.deepEqual(thrown(() => w.checkLeadStage({ user: me('tele') }, l, { stage: 'Booked' })), [400, 'Bookings are created through an approved booking request.']);
  assert.deepEqual(thrown(() => w.checkLeadStage({ user: me('tele2') }, l, { stage: 'Contacted' })), [404, 'Lead not found.']);
  assert.equal(w.checkLeadStage({ user: me('tele') }, l, { stage: 'Not Contacted' }).changed, false);

  assert.deepEqual(w.changeLeadStage({ user: me('tele'), via: 'ai', actionId: 5 }, l, { stage: 'Contacted' }), { ok: true, changed: true, from: 'Not Contacted', to: 'Contacted' });
  assert.deepEqual(activities(l).at(-1), { type: 'stage', title: 'Stage: Not Contacted → Contacted (via AI assistant)', body: '', actor_id: h.ids.tele });
  assert.deepEqual(w.changeLeadStage({ user: me('tele') }, l, { stage: 'Contacted' }), { ok: true, changed: false, from: 'Contacted', to: 'Contacted' });
  assert.equal(activities(l).length, 1);
});

test('temperature: the check writes nothing, changed is honest, and the AI path marks the audit', () => {
  const l = addLead({ owner_id: h.ids.tele, score: 10, temperature: 'Cold' });
  const events = () => count('SELECT COUNT(*) n FROM score_events WHERE lead_id = ?', l);
  const before = events();
  const c = w.checkLeadTemperature({ user: me('tele') }, l, { temperature: 'Warm', note: ' x ' });
  assert.deepEqual([c.temperature, c.note, c.changed], ['Warm', 'x', true]);
  assert.equal(events(), before);
  assert.equal(w.checkLeadTemperature({ user: me('tele') }, l, { temperature: 'Cold' }).changed, true, 'Cold by the score: setting it by hand changes who decides');
  assert.equal(w.checkLeadTemperature({ user: me('tele') }, l, { temperature: null }).changed, false, 'already follows the score');
  assert.deepEqual(thrown(() => w.checkLeadTemperature({ user: me('tele') }, l, { temperature: 'Hot' })), [403, 'Ask a manager to mark this lead Hot. Its score says it is not Hot yet.']);

  assert.deepEqual(w.setLeadTemperature({ user: me('tele'), via: 'ai', actionId: 9 }, l, { temperature: 'Warm' }), { ok: true, changed: true, temperature: 'Warm' });
  assert.equal(lastAudit('lead.temperature').detail, 'Warm; AI action #9');
  assert.equal(w.checkLeadTemperature({ user: me('tele') }, l, { temperature: 'Warm' }).changed, false, 'already Warm, set by a person');
  assert.equal(w.checkLeadTemperature({ user: me('tele') }, l, { temperature: null }).changed, true);
  assert.deepEqual(w.setLeadTemperature({ user: me('tele') }, l, { temperature: 'Warm', note: 'same' }), { ok: true, changed: false, temperature: 'Warm' });
  assert.equal(lastAudit('lead.temperature').detail, 'Warm: same');
});

test('createFollowUp returns the task id, owner and time, and the AI path marks the timeline', () => {
  const l = addLead({ owner_id: h.ids.tele });
  const r = w.createFollowUp({ user: me('admin'), via: 'ai', actionId: 3 }, l, { type: 'Call back', due_at: '2099-05-06 07:08:00', notes: 'n' });
  const task = h.db.get('SELECT * FROM tasks WHERE id = ?', r.taskId) as any;
  assert.deepEqual(r, { ok: true, taskId: task.id, ownerId: h.ids.tele, dueAt: '2099-05-06 07:08:00' });
  assert.equal(task.lead_id, l);
  assert.deepEqual(activities(l).at(-1), { type: 'task', title: 'Follow-up set: Call back (via AI assistant)', body: 'n', actor_id: h.ids.admin });
});

test('nextTelecaller can be limited to some people; left out, it picks from everyone as before', () => {
  assert.equal(leadsSvc.nextTelecaller(null, undefined, undefined, [h.ids.tele2])?.id, h.ids.tele2);
  assert.equal(leadsSvc.nextTelecaller(null, undefined, undefined, []), undefined);
  assert.equal(leadsSvc.nextTelecaller(null, undefined, undefined, [h.ids.mgr]), undefined, 'only telecallers take leads');
  assert.equal(leadsSvc.nextTelecaller(null, undefined, h.ids.tele2, [h.ids.tele2]), undefined);
  assert.ok(leadsSvc.nextTelecaller(null, undefined, undefined, null));
});

test('planAutoDistribute shows the leads and who could take them, and writes nothing', () => {
  const a = addLead({ presales_id: h.ids.tele, project_id: project });
  const b = addLead({ presales_id: h.ids.tele });
  const owned = addLead({ owner_id: h.ids.tele });
  const plan = w.planAutoDistribute({ user: me('mgr') }, { leadIds: [a, b, owned] });
  assert.deepEqual(plan, { leadIds: [a, b], total: 2, telecallers: [{ id: h.ids.tele, name: 'tele' }], capped: false }, 'the manager\'s team only');
  assert.deepEqual(w.planAutoDistribute({ user: me('mgr') }, { leadIds: [a, b], limit: 1 }), { leadIds: [a], total: 2, telecallers: [{ id: h.ids.tele, name: 'tele' }], capped: true });
  assert.deepEqual(w.planAutoDistribute({ user: me('mgr') }, { leadIds: [a, b], projectId: project }).leadIds, [a]);
  assert.deepEqual(w.planAutoDistribute({ user: me('mgr') }, { leadIds: [] }).leadIds, []);
  assert.ok(w.planAutoDistribute({ user: me('admin') }, { leadIds: [a] }).telecallers.length >= 3, 'admin: any telecaller');
  assert.deepEqual(thrown(() => w.planAutoDistribute({ user: me('tele') })), [403, 'You do not have permission to do that.']);
  assert.equal(lead(a).owner_id, null);
  h.db.run('UPDATE leads SET deleted_at = ? WHERE id IN (?, ?)', future(0), a, b);
});

test('autoDistribute with onlyLeadIds, among and quiet: only those leads, only those people, one alert each, skipped reported', () => {
  const a = addLead({});
  const b = addLead({});
  const taken = addLead({ owner_id: h.ids.tele });
  const other = addLead({});
  const actor = { user: me('admin'), via: 'ai' as const, actionId: 12 };
  const r = w.autoDistribute(actor, { onlyLeadIds: [a, b, taken, 999999], among: [h.ids.tele2], quiet: true });
  assert.deepEqual(r, { assigned: 2, waiting: 0, byUser: { [h.ids.tele2]: 2 }, skipped: [taken, 999999] });
  assert.deepEqual([lead(a).owner_id, lead(b).owner_id, lead(other).owner_id], [h.ids.tele2, h.ids.tele2, null]);
  assert.equal(notes(h.ids.tele2, 'Lead assigned to you').filter((n) => [`/leads/${a}`, `/leads/${b}`].includes(n.link)).length, 0);
  assert.equal(notes(h.ids.tele2, '2 leads assigned to you').length, 1);
  assert.deepEqual(activities(a).at(-1), { type: 'assign', title: 'Assigned to tele2 (via AI assistant)', body: 'Auto distributed', actor_id: h.ids.admin });
  assert.deepEqual(lastAudit('lead.auto_distribute'), { actor_id: h.ids.admin, entity: 'lead', entity_id: '', detail: '2 leads; AI action #12' });

  const c = addLead({});
  assert.deepEqual(w.autoDistribute(actor, { onlyLeadIds: [c], among: [] }), { assigned: 0, waiting: 1, byUser: {}, skipped: [] }, 'nobody allowed: the lead waits');
  assert.deepEqual(w.autoDistribute(actor, { onlyLeadIds: [] }), { assigned: 0, waiting: 0, byUser: {}, skipped: [] });
  assert.deepEqual(thrown(() => w.autoDistribute({ user: me('tele') }, { onlyLeadIds: [c] })), [403, 'You do not have permission to do that.']);
  h.db.run('UPDATE leads SET deleted_at = ? WHERE id IN (?, ?)', future(0), other, c);
});
