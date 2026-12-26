// Shared leads, the sales side: visits, holds, bookings, payments, documents, KYC, score and heat, rules, the first-call clock,
// reminders, absence, reports and credit. Every check asks two things: does each person have their own, and can nobody else tell.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-sales');
let k: SharedKit;
let sl: typeof import('../server/services/sharedLeads.ts');
let flat = 0;
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const minutes = (n: number) => at(n / 1440);
const call = (method: string, path: string, who: string, body?: unknown) => k.call(method, `/api${path}`, who, body);
const ok = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await call(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
};
const refused = async (method: string, path: string, who: string, body: unknown, status: number, error: string) => {
  const r = await call(method, path, who, body);
  assert.deepEqual([r.status, r.data.error], [status, error], `${method} ${path} as ${who}`);
};
/** Someone else's record answers exactly like one that does not exist. */
const sameAsMissing = async (method: string, path: (id: number) => string, id: number, who: string, body?: unknown) => {
  const [hidden, missing] = [await call(method, path(id), who, body), await call(method, path(999999), who, body)];
  assert.equal(hidden.status, 404, `${method} ${path(id)} as ${who}`);
  assert.deepEqual([hidden.status, hidden.data], [missing.status, missing.data], `${method} ${path(id)} as ${who}`);
};
const unit = (project = k.p1) => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'S', 1, ?, 90)`, project, String((flat += 1))).id as number;
const allow = (who: string, ...actions: string[]) => { for (const a of actions) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], a); };
const row = (sql: string, ...p: unknown[]) => { const r = k.db.get(sql, ...p); return r && { ...r }; };
const count = (sql: string, ...p: unknown[]) => Number(k.db.get(sql, ...p).n);
const lastAlert = (who: string) => k.notes(who).at(-1);

before(async () => {
  k = await sharedKit(dir);
  sl = await import('../server/services/sharedLeads.ts');
  await k.switchOn();
  k.db.run('DELETE FROM workflow_rules');
  for (const who of ['ann', 'bob', 'cat', 'cm', 'boss']) allow(who, 'unit.hold', 'unit.book', 'visit.checkin', 'kyc.view', 'reports.view');
});
after(() => k.stop());

// ---------------------------------------------------------------- Visits

test('a visit is the work of the person who booked it, and nobody else can find it', async () => {
  const id = await k.shared(['bob', 'ann', 'cm']);
  const when = at(2);
  const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: when })).id;
  const v = row('SELECT host_id, created_by, otp FROM site_visits WHERE id = ?', visit)!;
  assert.deepEqual([v.host_id, v.created_by], [k.ids.ann, k.ids.ann], 'not the main person');
  assert.equal(row('SELECT owner_id FROM tasks WHERE lead_id = ?', id)!.owner_id, k.ids.ann);
  assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'bob').stage], ['Site Visit Scheduled', 'Not Contacted']);
  assert.equal(k.raw(id).stage, 'Site Visit Scheduled', 'the admin sees the furthest');

  const seen = async (who: string) => (await ok('GET', '/visits', who)).visits.filter((x: any) => x.id === visit).length;
  assert.deepEqual([await seen('ann'), await seen('boss'), await seen('admin')], [1, 1, 1]);
  assert.deepEqual([await seen('bob'), await seen('cm'), await seen('src'), await seen('wide'), await seen('site')], [0, 0, 0, 0, 0]);
  for (const who of ['bob', 'cm']) {
    await sameAsMissing('POST', (n) => `/visits/${n}/confirm`, visit, who);
    await sameAsMissing('POST', (n) => `/visits/${n}/checkin`, visit, who, { otp: v.otp });
    await sameAsMissing('POST', (n) => `/visits/${n}/reschedule`, visit, who, { scheduled_at: at(3) });
    await sameAsMissing('POST', (n) => `/visits/${n}/complete`, visit, who, { status: 'Cancelled' });
  }

  // Bob has a visit at the same moment. Moving ann's visit moves only her follow-up.
  await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: when });
  await ok('POST', `/visits/${visit}/reschedule`, 'ann', { scheduled_at: at(3) });
  assert.equal(row('SELECT due_at FROM tasks WHERE lead_id = ? AND owner_id = ?', id, k.ids.bob)!.due_at, when);
  assert.notEqual(row('SELECT due_at FROM tasks WHERE lead_id = ? AND owner_id = ?', id, k.ids.ann)!.due_at, when);

  await ok('POST', `/visits/${visit}/checkin`, 'ann', { otp: v.otp });
  await ok('POST', `/visits/${visit}/complete`, 'ann', { status: 'Completed', next_step: 'revisit', next_at: at(5) });
  assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'bob').stage], ['Site Visit Done', 'Site Visit Scheduled']);
  const again = row('SELECT id, host_id FROM site_visits WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id)!;
  assert.equal(again.host_id, k.ids.ann);
  assert.equal(sl.workOwnerOf('visit', again.id), k.ids.ann);
  const list = (await ok('GET', '/visits', 'bob')).visits.filter((x: any) => x.lead_id === id);
  assert.deepEqual(list.map((x: any) => [x.host_name, x.booked_by, x.previous_visits]), [['bob', 'bob', 0]], 'no count of a colleague\'s visits');
});

test('the office books a visit for one person, who sees the admin and no colleague', async () => {
  const id = await k.shared(['bob', 'ann']);
  const body = { lead_id: id, project_id: k.p1, scheduled_at: at(2) };
  await refused('POST', '/visits', 'admin', body, 400, 'This lead is shared. Choose whose part to change.');
  const visit = (await ok('POST', '/visits', 'admin', { ...body, person_id: k.ids.ann })).id;
  assert.equal(row('SELECT host_id FROM site_visits WHERE id = ?', visit)!.host_id, k.ids.ann);
  assert.equal(k.part(id, 'ann').stage, 'Site Visit Scheduled');
  const own = (await ok('GET', '/visits', 'ann')).visits.find((x: any) => x.id === visit);
  assert.deepEqual([own.booked_by, own.host_name], ['Administrator', 'ann']);
  assert.equal((await ok('GET', '/visits', 'bob')).visits.some((x: any) => x.id === visit), false);
  // A caller who names a colleague is not told anything: the visit is their own.
  const mine = (await ok('POST', '/visits', 'bob', { ...body, person_id: k.ids.ann })).id;
  assert.equal(row('SELECT host_id FROM site_visits WHERE id = ?', mine)!.host_id, k.ids.bob);
});

test('a closed part takes no new visit, hold or booking request', async () => {
  const id = await k.shared(['bob', 'ann']);
  await ok('PATCH', `/leads/${id}`, 'ann', { do_not_contact: true });
  const u = unit();
  const words = 'This contact is marked do not contact.';
  await refused('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(1) }, 422, words);
  await refused('POST', `/units/${u}/hold`, 'ann', { lead_id: id }, 422, words);
  await refused('POST', `/units/${u}/book`, 'ann', { lead_id: id, amount_lakhs: 9 }, 422, words);
  await refused('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: u, amount_lakhs: 9 }, 422, words);
  await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(1) });
});

test('booking or completing a visit never moves a booked customer back', async () => {
  // One owner, and one person's part of a shared lead.
  const single = k.lead({ owner_id: k.ids.bob, stage: 'Booked' });
  const shared = await k.shared(['ann', 'bob']);
  sl.updatePart(shared, k.ids.bob, { stage: 'Booked' });
  for (const [id, stage] of [[single, () => k.raw(single).stage], [shared, () => k.part(shared, 'bob').stage]] as const) {
    const visit = (await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(1) })).id;
    assert.equal(stage(), 'Booked');
    await ok('POST', `/visits/${visit}/checkin`, 'bob', { otp: row('SELECT otp FROM site_visits WHERE id = ?', visit)!.otp });
    await ok('POST', `/visits/${visit}/complete`, 'bob', { status: 'Completed', next_step: 'negotiation' });
    assert.equal(stage(), 'Booked');
  }
  // Any other stage still moves, as before.
  const other = k.lead({ owner_id: k.ids.bob, stage: 'Working Deal' });
  await ok('POST', '/visits', 'bob', { lead_id: other, project_id: k.p2, scheduled_at: at(1) });
  assert.equal(k.raw(other).stage, 'Site Visit Scheduled');
});

// ---------------------------------------------------------------- Holds, bookings and credit

test('a colleague\'s hold for the same customer reads as any other hold', async () => {
  const id = await k.shared(['bob', 'ann'], { name: 'Hold Customer' });
  const u = unit();
  await ok('POST', `/units/${u}/hold`, 'ann', { lead_id: id });
  const seen = async (who: string) => { const x = (await ok('GET', `/projects/${k.p1}/units`, who)).units.find((y: any) => y.id === u); return [x.lead_id, x.lead_name]; };
  assert.deepEqual(await seen('ann'), [id, 'Hold Customer']);
  assert.deepEqual(await seen('admin'), [id, 'Hold Customer']);
  assert.deepEqual(await seen('bob'), [null, null]);
  await refused('POST', '/approvals', 'bob', { type: 'booking', lead_id: id, unit_id: u, amount_lakhs: 9 }, 409, 'This unit is on hold for another lead.');
  await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: u, amount_lakhs: 9 });
});

test('an approved booking: credit to who asked, the others close, and the alerts name nobody', async () => {
  allow('src', 'approval.review');
  allow('cm', 'approval.review');
  const id = await k.shared(['bob', 'ann', 'cm'], { name: 'Deal Customer' });
  const [u1, u2] = [unit(), unit()];
  const mark = Object.fromEntries(['src', 'cm', 'boss', 'site'].map((w) => [w, k.notes(w).length]));
  const mine = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: u1, amount_lakhs: 100, note: 'ann asks' })).id;
  const other = (await ok('POST', '/approvals', 'bob', { type: 'booking', lead_id: id, unit_id: u2, amount_lakhs: 90, note: 'bob asks' })).id;
  for (const who of ['src', 'cm', 'site']) assert.equal(k.notes(who).length, mark[who], `${who} hears nothing about work they cannot see`);
  const list = async (who: string) => (await ok('GET', '/approvals', who)).approvals.filter((a: any) => a.lead_id === id).map((a: any) => a.id).sort();
  assert.deepEqual([await list('ann'), await list('bob'), await list('cm'), await list('src'), await list('admin')], [[mine], [other], [], [], [mine, other]]);
  await sameAsMissing('POST', (n) => `/approvals/${n}/review`, mine, 'cm', { approve: true });
  await sameAsMissing('POST', (n) => `/approvals/${n}/review`, mine, 'src', { approve: true });

  await ok('POST', `/approvals/${mine}/review`, 'admin', { approve: true });
  const booking = row('SELECT * FROM bookings WHERE lead_id = ?', id)!;
  assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'ann').status], ['Booked', 'active']);
  assert.deepEqual([k.part(id, 'bob').status, k.part(id, 'bob').closed_reason, k.part(id, 'bob').stage], ['closed', 'booked', 'Not Contacted']);
  assert.deepEqual([k.raw(id).stage, k.raw(id).owner_id], ['Booked', k.ids.ann]);
  assert.deepEqual(row('SELECT status, note FROM approvals WHERE id = ?', other), { status: 'rejected', note: 'This lead is closed.' });
  for (const who of ['bob', 'cm']) {
    for (const n of k.notes(who).filter((x) => x.link.startsWith(`/leads/${id}`))) assert.doesNotMatch(`${n.title} ${n.body}`, /ann|booked/i);
    assert.doesNotMatch(JSON.stringify(await ok('GET', `/leads/${id}`, who)), /ann asks|"ann"|Booked/);
  }
  // Only the person credited, their manager, the admin and payment follow-up of that project see the booking.
  const seesIt = async (who: string) => { const r = await call('GET', '/bookings', who); return r.status === 200 && r.data.bookings.some((b: any) => b.id === booking.id); };
  for (const who of ['ann', 'boss', 'admin']) if ((await call('GET', '/bookings', who)).status === 200) assert.equal(await seesIt(who), true, who);
  for (const who of ['cm', 'src', 'site']) assert.equal(await seesIt(who), false, who);
  if ((await call('GET', '/bookings', 'cm')).status === 200) await sameAsMissing('GET', (n) => `/bookings/${n}`, booking.id, 'cm');

  // Credit.
  const { goalActuals, topTelecallers } = await import('../server/services/targets.ts');
  const { agentPerformance } = await import('../server/services/performance.ts');
  const { userById } = await import('../server/auth.ts');
  const deals = (who: string) => goalActuals({ id: k.ids[who], role: 'closing_manager', project_ids: [] }).bookings;
  assert.deepEqual([deals('ann'), deals('bob')], [1, 0]);
  const top = topTelecallers(null, 50);
  assert.equal(top.find((p) => p.id === k.ids.ann)?.bookings, 1);
  assert.equal(top.find((p) => p.id === k.ids.bob)?.bookings ?? 0, 0);
  const perf = agentPerformance(userById(k.ids.admin)!, {}).agents;
  assert.deepEqual(['ann', 'bob'].map((w) => perf.find((a) => a.id === k.ids[w])!.booked), [1, 0]);

  // Payments and the buyer's page speak of the credited person.
  await ok('PUT', `/bookings/${booking.id}/schedule`, 'admin', { items: [{ label: 'Token', due_date: at(-1).slice(0, 10), amount_lakhs: 100 }] });
  const link = (await ok('POST', `/bookings/${booking.id}/portal`, 'admin')).url.split('/').pop();
  assert.equal((await (await fetch(`${k.base}/public/buyer/${link}`)).json() as any).contact, 'ann');
  const { sendPaymentReminders } = await import('../server/services/scheduler.ts');
  await sendPaymentReminders();
  assert.equal(lastAlert('ann')!.title, 'Payment overdue');
  assert.equal(k.notes('bob').some((n) => n.title === 'Payment overdue'), false);

  // Cancelled: only that part goes back, and the admins hear that they may open the others.
  await ok('POST', `/bookings/${booking.id}/cancel`, 'admin', { reason: 'Changed mind' });
  assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'bob').status, k.raw(id).stage], ['Working Deal', 'closed', 'Working Deal']);
  assert.ok(k.notes('admin').some((n) => n.title === 'Shared lead booking cancelled'));
});

test('an admin books at once: for the person chosen, else the main person. Erasing forgets the booking', async () => {
  const [a, b] = [await k.shared(['bob', 'ann']), await k.shared(['bob', 'ann'])];
  const first = (await ok('POST', `/units/${unit()}/book`, 'admin', { lead_id: a, amount_lakhs: 50 })).booking_id;
  const second = (await ok('POST', `/units/${unit()}/book`, 'admin', { lead_id: b, amount_lakhs: 50, person_id: k.ids.ann })).booking_id;
  assert.deepEqual([sl.workOwnerOf('booking', first), sl.workOwnerOf('booking', second)], [k.ids.bob, k.ids.ann]);
  assert.deepEqual([k.part(b, 'ann').stage, k.part(b, 'bob').status], ['Booked', 'closed']);
  await ok('POST', `/erase/bookings/${second}`, 'admin', { reason: 'Mistake', confirm: 'ERASE' });
  assert.equal(sl.workOwnerOf('booking', second), null);
  assert.deepEqual([k.part(b, 'ann').stage, k.raw(b).stage], ['Working Deal', 'Working Deal']);
});

test('a deleted visit or request leaves no owner behind for the next one with its number', async () => {
  const id = await k.shared(['ann', 'bob']);
  const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(1) })).id;
  const ask = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: unit(), amount_lakhs: 9 })).id;
  await ok('DELETE', `/erase/visits/${visit}`, 'admin');
  await ok('DELETE', `/erase/approvals/${ask}`, 'admin');
  assert.deepEqual([sl.workOwnerOf('visit', visit), sl.workOwnerOf('approval', ask)], [null, null]);
  const next = (await ok('POST', '/visits', 'bob', { lead_id: id, project_id: k.p2, scheduled_at: at(1) })).id;
  assert.equal(next, visit, 'the number is used again');
  assert.equal((await ok('GET', '/visits', 'ann')).visits.some((v: any) => v.id === next), false);
  assert.equal((await ok('GET', '/visits', 'bob')).visits.some((v: any) => v.id === next), true);
});

test('a project that people pitch on shared leads can still be erased', async () => {
  const p = k.db.run(`INSERT INTO projects(name) VALUES('Short Lived')`).id as number;
  const id = await k.shared(['ann', 'bob']);
  await ok('PATCH', `/leads/${id}/people/${k.ids.ann}`, 'admin', { project_id: p });
  await ok('POST', `/erase/projects/${p}`, 'admin', { confirm_name: 'Short Lived' });
  assert.equal(k.part(id, 'ann').project_id, null);
});

// ---------------------------------------------------------------- Documents and KYC

test('documents and KYC numbers are each person\'s own', async () => {
  const id = await k.shared(['bob', 'ann']);
  const doc = k.db.run(`INSERT INTO documents(lead_id, type, filename, mime, size, storage_name, uploaded_by) VALUES(?, 'PAN', 'a.pdf', 'application/pdf', 1, 'x', ?)`, id, k.ids.ann).id;
  await sameAsMissing('GET', (n) => `/documents/${n}/file`, doc, 'bob');
  await sameAsMissing('POST', (n) => `/documents/${n}/drive`, doc, 'bob');
  await ok('PUT', `/leads/${id}/kyc`, 'ann', { pan: 'ABCPE1234F', aadhaar: '234123412346' });
  assert.deepEqual(await ok('GET', `/leads/${id}/kyc`, 'bob'), { pan: '', aadhaar: '', aadhaar_also_on: [] });
  assert.equal((await ok('GET', `/leads/${id}/kyc`, 'ann')).pan, 'ABCPE1234F');
  assert.equal((await ok('GET', `/leads/${id}/kyc`, 'admin')).pan, 'ABCPE1234F', 'copied to the lead, which had none');
  // The same Aadhaar on bob's other lead must not point at the one ann works with him.
  const own = k.lead({ owner_id: k.ids.bob });
  await ok('PUT', `/leads/${own}/kyc`, 'bob', { aadhaar: '234123412346' });
  assert.deepEqual((await ok('GET', `/leads/${own}/kyc`, 'bob')).aadhaar_also_on, []);
  assert.deepEqual((await ok('GET', `/leads/${own}/kyc`, 'admin')).aadhaar_also_on, [id]);
  await ok('PUT', `/leads/${id}/kyc`, 'bob', { aadhaar: '234123412346' });
  assert.deepEqual((await ok('GET', `/leads/${own}/kyc`, 'bob')).aadhaar_also_on, [id]);
});

// ---------------------------------------------------------------- Score, heat, suggestions

test('score and heat: each person\'s own, from their own work', async () => {
  const id = await k.shared(['bob', 'ann'], { budget_lakhs: 200, configuration: '2 BHK', timeline: 'Immediately' });
  const start = k.part(id, 'bob').score;
  assert.ok(start > 0 && start === k.part(id, 'ann').score, 'scored when shared');
  const before = { ...k.part(id, 'bob') };
  await ok('POST', `/leads/${id}/call`, 'ann', { disposition: 'Connected' });
  const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(1) })).id;
  await ok('POST', `/visits/${visit}/checkin`, 'ann', { otp: row('SELECT otp FROM site_visits WHERE id = ?', visit)!.otp });
  const { rescore, suggestTemperature } = await import('../server/services/scoring.ts');
  rescore(id); // Everyone again, as a job does.
  assert.ok(k.part(id, 'ann').score > start);
  assert.deepEqual({ ...k.part(id, 'bob') }, before, 'nothing of bob\'s moved, not even a time');
  assert.equal(k.raw(id).score, k.part(id, 'ann').score, 'the summary is the hottest part');

  const mine = await ok('GET', `/leads/${id}/score`, 'bob');
  assert.equal(mine.score, start);
  assert.equal(mine.factors.some((f: any) => ['visited', 'visit_booked', 'spoke'].includes(f.key)), false);
  assert.equal(mine.events.length, 1);
  assert.ok((await ok('GET', `/leads/${id}/score`, 'ann')).events.length > 1);

  await ok('POST', `/leads/${id}/temperature`, 'admin', { temperature: 'Hot', note: 'Strong', person_id: k.ids.ann });
  assert.deepEqual([k.part(id, 'ann').temperature, k.part(id, 'bob').temperature], ['Hot', before.temperature]);
  const hers = await ok('GET', `/leads/${id}/score`, 'ann');
  assert.equal(hers.set_by.name, 'Administrator', 'as on any other lead');
  assert.doesNotMatch(JSON.stringify(hers), /\bbob\b|owner@|office/i);
  const board = async (who: string) => (await ok('GET', '/hot-board', who)).columns.flatMap((c: any) => c.leads).some((l: any) => l.id === id);
  assert.deepEqual([await board('ann'), await board('admin'), await board('bob')], [true, true, false]);

  suggestTemperature(id, 'Warm', 'secret reason', 'Call AI', k.ids.ann);
  const s = row(`SELECT id FROM lead_suggestions WHERE lead_id = ?`, id)!.id;
  assert.deepEqual((await ok('GET', `/leads/${id}/score`, 'bob')).suggestions, []);
  await sameAsMissing('POST', (n) => `/suggestions/${n}/accept`, s, 'bob');
  await ok('POST', `/suggestions/${s}/accept`, 'boss');
  assert.deepEqual([k.part(id, 'ann').temperature, k.part(id, 'bob').temperature], ['Warm', before.temperature]);
});

test('only the person whose part turned hot is told', async () => {
  const id = await k.shared(['bob', 'ann'], { budget_lakhs: 200, configuration: '2 BHK', timeline: 'Immediately', source: 'Referral' });
  const { rescore } = await import('../server/services/scoring.ts');
  k.db.run(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, status, created_by) VALUES(?, ?, ?, ?, '1', 'Completed', ?)`, id, k.p1, k.ids.ann, at(-1), k.ids.ann);
  k.db.run(`INSERT INTO activities(lead_id, type, title, actor_id) VALUES(?, 'call', 'Call: Connected', ?)`, id, k.ids.ann);
  rescore(id);
  assert.equal(k.part(id, 'ann').temperature, 'Hot');
  assert.equal(lastAlert('ann')!.title, 'Lead turned hot');
  assert.notEqual(lastAlert('bob')!.title, 'Lead turned hot');
});

// ---------------------------------------------------------------- Rules

test('workflow rules act on one person\'s part, and message the customer once', async () => {
  const rule = (name: string, trigger: string, action: string, conditions: object, config: object) => k.db.run(
    'INSERT INTO workflow_rules(name, trigger, action, conditions, config, enabled, created_by) VALUES(?, ?, ?, ?, ?, 1, ?)',
    name, trigger, action, JSON.stringify(conditions), JSON.stringify(config), k.ids.admin).id as number;
  rule('Tag it', 'stage_changed', 'add_label', { stage: 'Contacted' }, { label: 'Ruled' });
  rule('Task it', 'stage_changed', 'create_task', { stage: 'Contacted' }, { task_type: 'Rule task' });
  rule('Move it', 'stage_changed', 'assign_owner', { stage: 'Contacted' }, { user_id: k.ids.cat });
  const say = rule('Say it', 'stage_changed', 'send_template', { stage: 'Contacted' }, { template_id: 1 });
  k.db.run(`UPDATE wa_templates SET status = 'approved', category = 'UTILITY' WHERE id = 1`);
  const id = await k.shared(['bob', 'ann', 'cat']);
  const quiet = { ...k.part(id, 'bob') };
  await ok('POST', `/leads/${id}/stage`, 'ann', { stage: 'Contacted' });
  await new Promise((r) => setTimeout(r, 100));
  assert.deepEqual([k.part(id, 'ann').labels, k.part(id, 'bob').labels], ['["Ruled"]', '[]']);
  assert.deepEqual(k.db.all(`SELECT owner_id FROM tasks WHERE lead_id = ? AND type = 'Rule task'`, id).map((t: any) => t.owner_id), [k.ids.ann]);
  assert.equal(k.raw(id).owner_id, k.ids.bob, 'nobody is moved');
  assert.equal(k.part(id, 'bob').last_activity_at, quiet.last_activity_at);
  await ok('POST', `/leads/${id}/stage`, 'cat', { stage: 'Contacted' });
  await new Promise((r) => setTimeout(r, 100));
  assert.equal(count('SELECT COUNT(*) n FROM workflow_runs WHERE rule_id = ? AND lead_id = ?', say, id), 1);
  assert.equal(count(`SELECT COUNT(*) n FROM wa_messages WHERE lead_id = ? AND template_id = 1`, id), 1, 'one message, not one for each person');
  k.db.run('DELETE FROM workflow_runs');
  k.db.run('DELETE FROM workflow_rules');
});

// ---------------------------------------------------------------- Clocks, reminders, absence

test('the first-call clock is each person\'s own, and waits while the queue holds the customer back', async () => {
  const { checkResponseSla } = await import('../server/services/scheduler.ts');
  const { setSetting } = await import('../server/db.ts');
  setSetting('sla_hours', { start: 0, end: 24 });
  k.db.run(`UPDATE leads SET sla_warned = 1, sla_alerted = 1, sla_escalated = 1`);
  for (const m of k.db.all('SELECT lead_id, user_id FROM lead_members')) sl.updatePart(m.lead_id, m.user_id, { sla_warned: 1, sla_alerted: 1, sla_escalated: 1 });
  const id = await k.shared(['ann', 'bob'], { name: 'Clock Customer' });
  const clock = () => k.notes('ann').concat(k.notes('bob')).filter((n) => n.body.startsWith('Clock Customer has had')).length;
  sl.updatePart(id, k.ids.ann, { added_at: minutes(-16) });
  sl.updatePart(id, k.ids.bob, { added_at: minutes(-16), first_response_at: at(0) });
  const [bossHad, srcHad] = [k.notes('boss').length, k.notes('src').length];
  checkResponseSla();
  assert.equal(lastAlert('ann')!.title, 'New lead is waiting');
  assert.deepEqual([clock(), k.notes('boss').length - bossHad, k.notes('src').length - srcHad], [1, 1, 0], 'her manager hears it, other managers do not');
  checkResponseSla();
  assert.equal(clock(), 1, 'once');

  // Cat is given the lead while ann is calling: no alert until the gap has passed, then a full window.
  await ok('POST', `/leads/${id}/people`, 'admin', { people: [{ user_id: k.ids.cat }] });
  sl.updatePart(id, k.ids.cat, { added_at: minutes(-30) });
  k.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, created_at) VALUES(?, ?, 'x1', ?)`, id, k.ids.ann, minutes(-20));
  checkResponseSla();
  assert.equal(k.part(id, 'cat').sla_alerted, 0, 'held');
  k.db.run(`UPDATE calls SET created_at = ? WHERE provider_id = 'x1'`, minutes(-65));
  sl.updatePart(id, k.ids.cat, { added_at: minutes(-300) });
  checkResponseSla();
  assert.equal(k.part(id, 'cat').sla_alerted, 0, 'the clock began five minutes ago');
  k.db.run(`UPDATE calls SET created_at = ? WHERE provider_id = 'x1'`, minutes(-77));
  checkResponseSla();
  assert.equal(k.part(id, 'cat').sla_alerted, 1);
});

test('a quiet lead warns only the person who is quiet; closed parts get no reminders', async () => {
  const { checkInactiveLeads, sendFollowUpReminders } = await import('../server/services/scheduler.ts');
  const id = await k.shared(['ann', 'bob'], { name: 'Quiet Customer' });
  const about = (who: string, title: string) => k.notes(who).filter((n) => n.title.startsWith(title) && n.link.startsWith(`/leads/${id}`)).length;
  sl.updatePart(id, k.ids.bob, { last_activity_at: at(-5) });
  checkInactiveLeads();
  assert.deepEqual([about('ann', 'Lead has gone quiet'), about('bob', 'Lead has gone quiet')], [0, 1]);
  for (const who of ['ann', 'bob']) k.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, 'Call back', ?)`, id, k.ids[who], minutes(1));
  await ok('PATCH', `/leads/${id}`, 'bob', { do_not_contact: true });
  sendFollowUpReminders();
  assert.deepEqual([about('ann', 'Follow-up due'), about('bob', 'Follow-up due')], [1, 0]);
});

test('absence: work on shared leads stays, unless nobody else works the lead', async () => {
  const { getSetting, setSetting } = await import('../server/db.ts');
  setSetting('features', { ...getSetting<object>('features', {}), duty: true });
  const busy = await k.shared(['cat', 'bob']);
  const alone = await k.shared(['cat', 'bob']);
  await ok('DELETE', `/leads/${alone}/people/${k.ids.bob}`, 'admin');
  for (const id of [busy, alone]) await ok('POST', `/leads/${id}/tasks`, 'cat', { type: 'Call back', due_at: at(-0.01) });
  const r = await ok('POST', '/duty/absences', 'admin', { user_id: k.ids.cat, hand_over_followups: true, hand_over_leads: true, to_user_id: k.ids.ann });
  assert.ok(r.shared_kept >= 1);
  assert.equal(k.part(busy, 'cat').status, 'active');
  assert.equal(k.part(busy, 'ann'), undefined);
  assert.equal(row('SELECT owner_id FROM tasks WHERE lead_id = ?', busy)!.owner_id, k.ids.cat);
  assert.deepEqual([k.part(alone, 'cat').status, k.part(alone, 'ann').status], ['removed', 'active']);
  assert.equal(row('SELECT owner_id FROM tasks WHERE lead_id = ?', alone)!.owner_id, k.ids.ann);
});

// ---------------------------------------------------------------- Meta feedback, audit

test('Meta hears "Lost" only when everyone lost the customer', async () => {
  const { queueFeedback } = await import('../server/services/metaFeedback.ts');
  const id = await k.shared(['ann', 'bob'], { source: 'Meta Ads' });
  k.db.run(`INSERT INTO meta_seen(meta_lead_id, lead_id) VALUES('123456789012', ?)`, id);
  const events = () => { queueFeedback(); return k.db.all('SELECT event_name FROM meta_events WHERE lead_id = ?', id).map((e: any) => e.event_name); };
  await ok('POST', `/leads/${id}/stage`, 'ann', { stage: 'Lost', lost_reason: 'Other' });
  assert.equal(events().includes('Disqualified'), false);
  await ok('POST', `/leads/${id}/stage`, 'bob', { stage: 'Lost', lost_reason: 'Other' });
  assert.equal(events().includes('Disqualified'), true);
});

test('the audit log says nothing of sharing or of colleagues to anyone but an admin', async () => {
  allow('bob', 'audit.view');
  const id = await k.shared(['ann', 'bob']);
  const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(1) })).id;
  await ok('GET', `/leads/${id}/cost-sheet?unit_id=${unit()}`, 'ann');
  await ok('GET', `/leads/${id}/cost-sheet?unit_id=${unit()}`, 'bob');
  await ok('DELETE', `/erase/visits/${visit}`, 'admin');
  const log = async (who: string) => (await ok('GET', '/audit', who)).entries as any[];
  const own = await log('bob');
  assert.equal(own.some((e) => /^lead\.(share|people|stop)|shared_leads/.test(e.action)), false);
  assert.deepEqual([...new Set(own.filter((e) => e.entity === 'lead' && e.entity_id === String(id)).map((e) => e.actor))], ['bob']);
  assert.equal(own.some((e) => e.action === 'erase.visit'), false);
  const all = await log('admin');
  assert.ok(all.some((e) => e.action === 'lead.share') && all.some((e) => e.action === 'erase.visit'));
});

// ---------------------------------------------------------------- The twin: everything a colleague does, seen from the other side

test('nothing a colleague does on a shared lead changes a sales page for anyone else', { timeout: 300_000 }, async () => {
  const id = await k.shared(['ann', 'bob', 'cat', 'cm'], { name: 'Mirror Customer', partner_id: k.db.run(`INSERT INTO partners(name, commission_percent) VALUES('Desk', 2)`).id });
  allow('bob', 'approval.review', 'lead.export', 'payment.followup', 'partner.manage');
  allow('cm', 'approval.review', 'payment.followup', 'partner.manage');
  await ok('POST', `/leads/${id}/note`, 'bob', { body: 'my own words' });
  const [u1, u2, u3] = [unit(), unit(), unit()];
  const pages = [`/leads/${id}/score`, `/leads/${id}/next-action`, `/leads/${id}/kyc`, '/hot-board', `/hot-board?owner=${k.ids.ann}`, '/approvals', '/visits', '/bookings', '/payments/dashboard',
    '/calendar?from=2026-01-01&to=2030-01-01', '/dashboard', `/dashboard?owner=${k.ids.ann}`, `/dashboard?project=${k.p1}`, '/performance', '/targets', '/reports?days=30', `/reports?days=30&owner=${k.ids.ann}`,
    '/reports/management', '/partners', '/brief', '/leads-deleted', ...['ann', 'cat', 'admin'].map((w) => `/audit?actor=${k.ids[w]}`), '/notifications'];
  const viewers = ['bob', 'cm', 'wide', 'src', 'site', 'pay'];
  /** Tables with a line of totals for each member of staff. They count each person's own work and name no lead, so a colleague's line may move. */
  const PEOPLE = new Set(['team', 'employees', 'leaderboard', 'agents', 'people', 'top_telecallers']);
  const tidy = (v: any, me: number, key = ''): any => {
    if (Array.isArray(v)) return (PEOPLE.has(key) ? v.filter((r) => r.id === me) : v).map((x) => tidy(x, me));
    if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([n, x]) => [n, tidy(x, me, n)]));
    return v;
  };
  let reads = 0;
  const read = async () => {
    const out = new Map<string, string>();
    for (const who of viewers) for (const page of pages) {
      reads += 1;
      const res = await fetch(`${k.base}/api${page}`, { headers: { cookie: k.cookie(who), 'X-Forwarded-For': `10.9.${Math.floor(reads / 200) % 250}.1` } });
      out.set(`${who} ${page}`, `${res.status} ${JSON.stringify(tidy(await res.json(), k.ids[who]))}`);
    }
    return out;
  };
  // Follow-ups left by the tests above would fall due while this one runs, and change their own owner's pages.
  k.db.run(`UPDATE tasks SET completed_at = datetime('now') WHERE completed_at IS NULL AND lead_id != ?`, id);
  let was = await read();
  assert.ok(was.get(`bob /leads/${id}/score`)!.startsWith('200') && was.get('bob /dashboard')!.startsWith('200') && was.get('src /reports?days=30')!.startsWith('200'));
  let visit = 0; let ask = 0; let deal = 0;
  const steps: [string, () => Promise<unknown>][] = [
    ['call', () => ok('POST', `/leads/${id}/call`, 'cat', { disposition: 'Interested' })],
    ['stage', () => ok('POST', `/leads/${id}/stage`, 'ann', { stage: 'Qualified' })],
    ['visit', async () => { visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: at(0.01) })).id; }],
    ['check-in', () => ok('POST', `/visits/${visit}/checkin`, 'ann', { otp: row('SELECT otp FROM site_visits WHERE id = ?', visit)!.otp })],
    ['visit done', () => ok('POST', `/visits/${visit}/complete`, 'ann', { status: 'Completed', next_step: 'negotiation', feedback: 'secret' })],
    ['visit at the other project', () => ok('POST', '/visits', 'cat', { lead_id: id, project_id: k.p2, scheduled_at: at(0.02) })],
    ['heat', () => ok('POST', `/leads/${id}/temperature`, 'admin', { temperature: 'Hot', person_id: k.ids.ann })],
    ['kyc', () => ok('PUT', `/leads/${id}/kyc`, 'ann', { pan: 'ABCPE1234F' })],
    ['cost sheet', () => ok('GET', `/leads/${id}/cost-sheet?unit_id=${u2}`, 'ann')],
    ['follow-up', () => ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(-1) })],
    ['hold', () => ok('POST', `/units/${u1}/hold`, 'ann', { lead_id: id })],
    ['booking request', async () => { ask = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: u1, amount_lakhs: 70, note: 'secret' })).id; }],
    ['request turned down', () => ok('POST', `/approvals/${ask}/review`, 'admin', { approve: false, note: 'secret' })],
    ['partner', () => ok('POST', `/leads/${id}/partner`, 'admin', { partner_id: k.raw(id).partner_id })],
  ];
  const leaks: string[] = [];
  const compare = async (name: string, skip: RegExp | null = null) => {
    const now = await read();
    for (const [page, body] of now) {
      if (body !== was.get(page) && !skip?.test(page)) leaks.push(`${name}: ${page}`);
      if (/secret/.test(body)) leaks.push(`${name}: ${page} holds a colleague's words`);
    }
    was = now;
    return now;
  };
  for (const [name, act] of steps) { await act(); await compare(name); }
  assert.deepEqual(leaks, []);

  // A booking closes the parts of the others, so their pages do change once. Nothing in them may name a colleague or a booking.
  const again = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: u3, amount_lakhs: 70 })).id;
  await ok('POST', `/approvals/${again}/review`, 'admin', { approve: true });
  deal = row(`SELECT id FROM bookings WHERE lead_id = ?`, id)!.id;
  for (const [page, body] of await compare('booked', /./)) {
    assert.doesNotMatch(body.replaceAll('"bookings"', ''), new RegExp(`"id":${deal},"lead_id":${id}|"lead_id":${id},[^}]*"amount_lakhs":70`), page);
  }
  for (const page of ['/partners', '/bookings', '/payments/dashboard']) assert.doesNotMatch(was.get(`bob ${page}`)!, /"(booking_lakhs|amount_lakhs|due_lakhs)":(70|1\.4)\b/, page);
  // From then on the booking's own life is silent again.
  await ok('PUT', `/bookings/${deal}/schedule`, 'admin', { items: [{ label: 'secret stage', due_date: at(-1).slice(0, 10), amount_lakhs: 70 }] });
  await compare('schedule');
  await ok('POST', `/payments/${row('SELECT id FROM payments WHERE booking_id = ?', deal)!.id}/paid`, 'admin', { reference: 'secret 1' });
  await compare('paid');
  await ok('POST', `/bookings/${deal}/cancel`, 'admin', { reason: 'secret reason' });
  await compare('cancelled');
  assert.deepEqual(leaks, []);
});
