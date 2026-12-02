// Release 3, hot lead intelligence: a reason, source and time for every score change, admin weights with Hot 75+ and
// Warm 45+, a temperature only a person sets (AI suggests), owners told when a lead turns hot, and the hot lead board.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('hot-leads');
let h: Harness;
let scoring: typeof import('../server/services/scoring.ts');
let seed = 9300000000;

function addLead(fields: Record<string, string | number | null> = {}) {
  const row: Record<string, string | number | null> = { name: `Hot test ${seed}`, phone: `+91${seed++}`, source: 'Website', temperature: 'Cold', ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const lead = (id: number) => h.db.get('SELECT * FROM leads WHERE id = ?', id) as any;
const events = (id: number) => h.db.all('SELECT points, reason, source, temperature_after FROM score_events WHERE lead_id = ? ORDER BY id', id) as any[];
const ago = (minutes: number) => new Date(Date.now() - minutes * 60000).toISOString().slice(0, 19).replace('T', ' ');

before(async () => {
  h = await startHarness(dir);
  scoring = await import('../server/services/scoring.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('rep2', 'telecaller');
  h.db.run(`INSERT INTO projects(name) VALUES('Hot Towers')`);
});
after(() => h.stop());

test('every score change is recorded with its points, reason and source', async () => {
  const id = addLead({ owner_id: h.ids.rep, budget_lakhs: 90 });
  scoring.rescore(id);
  assert.equal(lead(id).score, 15);
  assert.match(events(id)[0].reason, /Score worked out: Budget shared \+15/, 'first time: one line with the working-out');

  const project = (h.db.get('SELECT id FROM projects LIMIT 1') as any).id;
  assert.equal((await h.call('PATCH', `/api/leads/${id}`, 'rep', { project_id: project, configuration: '2 BHK' })).status, 200);
  const later = events(id).slice(1);
  assert.deepEqual(later.map((e) => [e.points, e.reason, e.source]).sort(), [[10, 'Configuration known', 'Lead details'], [10, 'Project chosen', 'Lead details']]);
  assert.equal(lead(id).score, 35);

  h.db.run(`UPDATE leads SET stage = 'Lost' WHERE id = ?`, id);
  scoring.rescore(id);
  const cap = events(id).at(-1);
  assert.equal(cap.points, -15);
  assert.match(cap.reason, /Stage "Lost" limits the score/);
  assert.equal(lead(id).score, 20);

  const explain = (await h.call('GET', `/api/leads/${id}/score`, 'rep')).data;
  assert.equal(explain.factors.reduce((s: number, f: any) => s + f.points, 0), 20, 'the listed points add up to the score');
  assert.equal(explain.lines.hot, 75);
});

test('Hot starts at 75 and Warm at 45; a lead turning hot tells its owner once', async () => {
  const id = addLead({ owner_id: h.ids.rep, budget_lakhs: 80, configuration: '3 BHK', timeline: 'Immediately', source: 'Referral' });
  scoring.rescore(id);
  assert.equal(lead(id).score, 50);
  assert.equal(lead(id).temperature, 'Warm', '50 is Warm: below the new Hot line of 75');

  h.db.run(`INSERT INTO site_visits(lead_id, project_id, scheduled_at, status, otp) VALUES(?, (SELECT id FROM projects LIMIT 1), ?, 'Completed', '1234')`, id, ago(60));
  const before = (h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = 'Lead turned hot'`, h.ids.rep) as any).n;
  scoring.rescore(id);
  assert.equal(lead(id).score, 75);
  assert.equal(lead(id).temperature, 'Hot');
  assert.ok(lead(id).hot_at);
  scoring.rescore(id);
  const after = (h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = 'Lead turned hot'`, h.ids.rep) as any).n;
  assert.equal(after - before, 1);
});

test('a person can set the temperature; the score keeps counting but the temperature stays until handed back', async () => {
  const id = addLead({ owner_id: h.ids.rep });
  scoring.rescore(id);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'rep', { temperature: 'Hot' })).status, 403, 'a caller cannot make a lead hotter than its score');
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'rep', { temperature: 'Warm', note: 'Loan approved, wants to book' })).status, 200);
  assert.equal(lead(id).temperature, 'Warm');
  assert.equal(lead(id).temperature_set_by, h.ids.rep);
  scoring.rescore(id);
  assert.equal(lead(id).temperature, 'Warm', 'the rules do not overwrite a person');
  assert.ok(events(id).some((e) => /Set to Warm by rep: Loan approved/.test(e.reason)));
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'admin', { temperature: 'Hot', note: 'CEO referral' })).status, 200, 'a manager can');
  assert.equal(lead(id).temperature, 'Hot');

  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'rep', { temperature: null })).status, 403, 'a manager set it, so the caller cannot undo it');
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'admin', { temperature: null })).status, 200);
  assert.equal(lead(id).temperature, 'Cold', 'back to what the score says');
  assert.equal(lead(id).temperature_set_by, null);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'rep2', { temperature: 'Hot' })).status, 404, 'not their lead');
});

test('AI only suggests: the temperature changes when a person confirms, never on its own', async () => {
  const id = addLead({ owner_id: h.ids.rep });
  scoring.rescore(id);
  assert.equal(scoring.suggestTemperature(id, 'Hot', 'From a call', 'Call AI'), true);
  assert.equal(lead(id).temperature, 'Cold');
  scoring.suggestTemperature(id, 'Warm', 'From a later call', 'Call AI');
  const pending = h.db.all(`SELECT id, value FROM lead_suggestions WHERE lead_id = ? AND status = 'pending'`, id) as any[];
  assert.equal(pending.length, 1, 'a newer suggestion replaces the older one');
  assert.equal(pending[0].value, 'Warm');

  const explain = (await h.call('GET', `/api/leads/${id}/score`, 'rep')).data;
  assert.equal(explain.suggestions[0].source, 'Call AI');
  assert.equal((await h.call('POST', `/api/suggestions/${pending[0].id}/dismiss`, 'rep', {})).status, 200);
  assert.equal(lead(id).temperature, 'Cold', 'dismissing changes nothing');
  assert.equal((await h.call('POST', `/api/suggestions/${pending[0].id}/accept`, 'rep', {})).status, 404, 'already handled');

  scoring.suggestTemperature(id, 'Hot', 'From a call', 'Call AI');
  const s = h.db.get(`SELECT id FROM lead_suggestions WHERE lead_id = ? AND status = 'pending'`, id) as any;
  assert.equal((await h.call('POST', `/api/suggestions/${s.id}/accept`, 'rep2', {})).status, 404, 'someone who cannot work the lead cannot confirm');
  assert.equal((await h.call('POST', `/api/suggestions/${s.id}/accept`, 'rep', {})).status, 200);
  assert.equal(lead(id).temperature, 'Hot');
  assert.equal(lead(id).temperature_set_by, h.ids.rep);
});

test('only an admin changes the weights; saving rescores every lead and records why', async () => {
  assert.equal((await h.call('GET', '/api/scoring', 'rep')).status, 403);
  const cur = (await h.call('GET', '/api/scoring', 'admin')).data.rules;
  assert.equal((await h.call('PUT', '/api/scoring', 'admin', { ...cur, warm: 80, hot: 70 })).status, 400, 'Warm must start below Hot');
  const id = addLead({ owner_id: h.ids.rep, budget_lakhs: 50 });
  scoring.rescore(id);
  const res = await h.call('PUT', '/api/scoring', 'admin', { ...cur, weights: { ...cur.weights, budget: 50 } });
  assert.equal(res.status, 200, JSON.stringify(res.data));
  assert.ok(res.data.rescoring > 0, 'answers at once; the rescore runs in the background');
  await waitFor(() => lead(id).score === 50);
  assert.equal(lead(id).temperature, 'Warm');
  assert.match(events(id).at(-1).reason, /Scoring rules changed by /);
  await h.call('PUT', '/api/scoring', 'admin', cur);
  await waitFor(() => lead(id).score === 15);
});

async function waitFor(ok: () => boolean) {
  for (let i = 0; i < 100 && !ok(); i++) await new Promise((r) => setTimeout(r, 50));
  assert.ok(ok(), 'timed out waiting for the background rescore');
}

test('going live keeps today\'s Hot leads Hot (and protected), marks them, tells admins once, and runs only once', async () => {
  const { setSetting, getSetting } = await import('../server/db.ts');
  const { protectionOf } = await import('../server/services/protection.ts');
  setSetting('score_model', 1);
  setSetting('score_kept_v2', false);
  // Before the background upgrade runs, a normal rescore (a reply, a call) must not drop a Hot lead either.
  const touched = addLead({ owner_id: h.ids.rep, budget_lakhs: 10 });
  h.db.run(`UPDATE leads SET temperature = 'Hot', score = 65, score_factors = NULL WHERE id = ?`, touched);
  scoring.rescore(touched);
  assert.equal(lead(touched).temperature, 'Hot');
  assert.equal(lead(touched).temperature_set_by, scoring.KEPT_FROM_EARLIER);
  const wasHot = addLead({ owner_id: h.ids.rep, budget_lakhs: 10 });
  h.db.run(`UPDATE leads SET temperature = 'Hot', score = 60, score_factors = NULL, hot_at = NULL WHERE id = ?`, wasHot);
  const deadHot = addLead({ owner_id: h.ids.rep, stage: 'Lost' });
  h.db.run(`UPDATE leads SET temperature = 'Hot' WHERE id = ?`, deadHot);
  assert.ok(await scoring.upgradeScoringOnce() > 0);
  assert.equal(getSetting('score_model', 0), 2);
  assert.equal(lead(wasHot).temperature, 'Hot', 'not quietly dropped to Warm');
  assert.equal(lead(wasHot).temperature_set_by, scoring.KEPT_FROM_EARLIER);
  assert.ok(lead(wasHot).hot_at, 'counts as hot for the board');
  assert.equal(protectionOf(lead(wasHot)), 'Hot lead');
  assert.equal(lead(deadHot).temperature, 'Cold', 'a lost lead is not kept Hot');
  assert.equal((h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = 'Lead scoring updated'`, h.ids.admin) as any).n, 1);
  assert.equal((await h.call('GET', `/api/leads/${wasHot}/score`, 'rep')).data.set_by.name, 'Earlier scoring');
  assert.equal(await scoring.upgradeScoringOnce(), 0, 'only once');

  // The owner can hand it back to the score.
  assert.equal((await h.call('POST', `/api/leads/${wasHot}/temperature`, 'rep', { temperature: null })).status, 200);
  assert.equal(lead(wasHot).temperature, 'Cold');
});

test('a Hot set by hand is released when the lead is lost, so a dead lead is never kept Hot and protected', async () => {
  const id = addLead({ owner_id: h.ids.rep, budget_lakhs: 20 });
  scoring.rescore(id);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'admin', { temperature: 'Hot', note: 'very keen' })).status, 200);
  assert.equal((await h.call('POST', `/api/leads/${id}/stage`, 'rep', { stage: 'Lost', lost_reason: 'Budget' })).status, 200);
  assert.equal(lead(id).temperature, 'Cold');
  assert.equal(lead(id).temperature_set_by, null);
  assert.ok(events(id).some((e) => /released and follows the score again/.test(e.reason)));
});

test('only the owner or a manager decides a temperature, and an owner cannot undo a manager\'s choice', async () => {
  await h.addUser('mgr', 'sourcing_manager');
  h.db.run('UPDATE users SET manager_id = ? WHERE id = ?', h.ids.mgr, h.ids.rep);
  const id = addLead({ owner_id: h.ids.rep });
  scoring.rescore(id);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'mgr', { temperature: 'Hot', note: 'CEO referral' })).status, 200);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'rep', { temperature: null })).status, 403);
  assert.equal((await h.call('GET', `/api/leads/${id}/score`, 'rep')).data.can_decide, false);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'mgr', { temperature: null })).status, 200);
  assert.equal((await h.call('POST', `/api/leads/${id}/temperature`, 'rep', { temperature: 'Warm' })).status, 200, 'their own lead');
});

test('the hot board puts each hot lead in one column with the reason, within what the person may see', async () => {
  const hot = (extra: Record<string, string | number | null>) => {
    const id = addLead({ owner_id: h.ids.rep2, temperature: 'Hot', hot_at: ago(10), ...extra });
    return id;
  };
  const notCalled = hot({});
  const overdue = hot({ first_response_at: ago(100), last_activity_at: ago(30) });
  h.db.run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', overdue, h.ids.rep2, 'Call back', ago(60));
  const waiting = hot({ first_response_at: ago(100), last_activity_at: ago(30) });
  h.db.run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', waiting, h.ids.rep2, 'Call back', ago(-600));
  const quiet = hot({ first_response_at: ago(6000), last_activity_at: ago(5 * 1440) });
  const visit = hot({ stage: 'Site Visit Scheduled', first_response_at: ago(100) });
  const deal = hot({ stage: 'Working Deal', first_response_at: ago(100) });
  const fresh = hot({ first_response_at: ago(20), last_activity_at: ago(20) });
  const booked = hot({ stage: 'Booked', temperature: 'Warm' });
  hot({ stage: 'Booked', temperature: 'Hot', hot_at: null }); // never hot under this tracking: not shown

  const board = (await h.call('GET', '/api/hot-board', 'rep2')).data;
  const where = (id: number) => board.columns.find((c: any) => c.leads.some((l: any) => l.id === id));
  const why = (id: number) => where(id).leads.find((l: any) => l.id === id).why;
  assert.equal(where(notCalled).key, 'Not called');
  assert.equal(where(overdue).key, 'At risk');
  assert.equal(why(overdue), 'Follow-up overdue');
  assert.equal(where(waiting).key, 'Awaiting follow-up');
  assert.equal(where(quiet).key, 'At risk');
  assert.match(why(quiet), /Nothing done for 5 days/);
  assert.equal(where(visit).key, 'Visits');
  assert.equal(where(deal).key, 'Negotiation');
  assert.equal(where(fresh).key, 'New');
  assert.equal(where(booked).key, 'Converted');
  const all = board.columns.flatMap((c: any) => c.leads.map((l: any) => l.id));
  assert.equal(all.length, new Set(all).size, 'no lead in two columns');
  assert.equal(board.columns.length, 8);

  const other = (await h.call('GET', '/api/hot-board', 'rep')).data;
  assert.ok(!other.columns.some((c: any) => c.leads.some((l: any) => l.id === notCalled)), 'another rep does not see these');
});
