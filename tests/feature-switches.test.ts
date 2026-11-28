// Settings → Features: every optional part of the CRM has an on/off switch for the whole company.
// Off hides it and the server answers 404. No data is deleted, and switching it back on brings it back.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { FEATURES, FEATURE_DEFAULTS, REDEVELOPMENT_SCHEMES, type FeatureKey } from '../shared/domain.ts';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('feature-switches');
process.env.WEBSITE_API_KEY = 'switch-test-key';
let h: Harness;
let leadId = 0;

/** The switches that existed before this change keep their old defaults; every new one starts on. */
const OLDER = ['bulletin', 'duty', 'app', 'kyc', 'marketing'];
const NEW_KEYS = FEATURES.map((f) => f.key).filter((k) => !OLDER.includes(k));

const off = (r: { status: number; data: any }) => r.status === 404 && /switched off by the administrator/.test(String(r.data?.error ?? ''));
const put = (body: Record<string, boolean>, who = 'admin') => h.call('PUT', '/api/features', who, body);
const allTo = (value: boolean) => Object.fromEntries(FEATURES.map((f) => [f.key, value]));

async function websiteLead(name: string, phone: string) {
  const res = await fetch(`${h.base}/webhooks/website`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'x-api-key': 'switch-test-key' }, body: JSON.stringify({ name, phone }),
  });
  return { status: res.status, data: await res.json() };
}

/** One request per switch that reaches its part of the server. Bodies are left incomplete where that is enough to reach the route. */
const ENDPOINTS: Record<string, () => [string, string, unknown?][]> = {
  visits: () => [['GET', '/api/visits']],
  calendar: () => [['GET', '/api/calendar?from=2026-11-01&to=2026-11-30']],
  projects: () => [['POST', '/api/projects', {}], ['GET', `/api/leads/${leadId}/matches`], ['GET', '/api/projects/1/units']],
  files: () => [['GET', '/api/media']],
  approvals: () => [['GET', '/api/approvals'], ['POST', '/api/approvals/999999/review', { approve: true }]],
  kyc_docs: () => [['GET', '/api/documents/999999/file'], ['POST', `/api/leads/${leadId}/documents`]],
  bookings: () => [['GET', '/api/bookings'], ['GET', '/api/bookings/999999']],
  payments: () => [['GET', '/api/payments/dashboard'], ['PUT', '/api/bookings/999999/schedule', {}]],
  discounts: () => [['POST', '/api/approvals', { type: 'discount', lead_id: leadId, unit_id: 999999, amount_lakhs: 10, discount_percent: 2 }]],
  partners: () => [['GET', '/api/partners'], ['POST', `/api/leads/${leadId}/partner`, {}]],
  campaigns: () => [['GET', '/api/campaigns']],
  routing: () => [['GET', '/api/routing']],
  redevelopment: () => [['GET', '/api/redevelopment'], ['POST', '/api/redevelopment', {}]],
  dialer: () => [['GET', '/api/dialer/lists']],
  calls: () => [['GET', '/api/call-monitor/overview'], ['GET', `/api/leads/${leadId}/calls`], ['GET', '/api/call-ai/status']],
  ai: () => [['POST', '/api/ai/assistant', { question: 'x' }], ['POST', `/api/leads/${leadId}/ai/summary`]],
  performance: () => [['GET', '/api/performance']],
  reports: () => [['GET', '/api/reports']],
  monitor: () => [['GET', '/api/monitor']],
};

before(async () => {
  h = await startHarness(dir);
  await h.addUser('cm', 'closing_manager');
  const made = await websiteLead('Switch Test Lead', '9812300001');
  assert.equal(made.status, 201, JSON.stringify(made.data));
  leadId = made.data.id;
});
after(() => h.stop());

test('every new switch starts on, so a deploy changes nothing', async () => {
  const saved = await h.call('GET', '/api/features', 'admin');
  assert.equal(saved.status, 200);
  assert.deepEqual(saved.data.features, FEATURE_DEFAULTS);
  assert.ok(NEW_KEYS.length >= 19, 'every optional part has a switch');
  for (const key of NEW_KEYS) assert.equal(FEATURE_DEFAULTS[key], true, `${key} defaults to on`);
  assert.equal(FEATURE_DEFAULTS.duty, false, 'older defaults are kept');
  assert.equal(FEATURE_DEFAULTS.marketing, false, 'older defaults are kept');
  const me = await h.call('GET', '/api/auth/me', 'cm');
  for (const key of NEW_KEYS) assert.equal(me.data.features[key], true, `${key} is on for staff`);
  // Every switch belongs to one of the five groups, and the KYC switches are separate and clearly named.
  for (const f of FEATURES) assert.ok(['Sales', 'Money', 'Growth', 'Calls and AI', 'Team and admin options'].includes(f.group), f.key);
  assert.equal(FEATURES.find((f) => f.key === 'kyc')!.label, 'KYC number checks');
  assert.equal(FEATURES.find((f) => f.key === 'kyc_docs')!.label, 'KYC documents');
  assert.equal(FEATURES.find((f) => f.key === 'payments')!.needs, 'bookings');
});

test('only an admin sees or changes the switches', async () => {
  assert.equal((await h.call('GET', '/api/features', 'cm')).status, 403);
  assert.equal((await put({ redevelopment: false }, 'cm')).status, 403);
  assert.equal((await h.call('GET', '/api/features', 'admin')).data.features.redevelopment, true, 'nothing changed');
});

test('each new switch, when off, closes its endpoints with 404, and on opens them again', async () => {
  assert.deepEqual(Object.keys(ENDPOINTS).sort(), [...NEW_KEYS].sort(), 'every new switch is checked here');
  for (const key of NEW_KEYS as FeatureKey[]) {
    assert.equal((await put({ [key]: false })).status, 200);
    for (const [method, path, body] of ENDPOINTS[key]()) {
      const r = await h.call(method, path, 'admin', body);
      assert.ok(off(r), `${key} off: ${method} ${path} gave ${r.status} ${JSON.stringify(r.data).slice(0, 120)}`);
    }
    assert.equal((await put({ [key]: true })).status, 200);
    for (const [method, path, body] of ENDPOINTS[key]()) {
      const r = await h.call(method, path, 'admin', body);
      assert.ok(!off(r), `${key} on: ${method} ${path} is still switched off`);
    }
  }
});

test('the plain project list stays open for lead forms while Projects is off', async () => {
  await put({ projects: false });
  assert.equal((await h.call('GET', '/api/projects', 'cm')).status, 200);
  await put({ projects: true });
});

test('Bookings off also switches Payment follow-up off, and keeps its own setting for later', async () => {
  await put({ bookings: false });
  const me = await h.call('GET', '/api/auth/me', 'cm');
  assert.equal(me.data.features.bookings, false);
  assert.equal(me.data.features.payments, false, 'payments belong to bookings');
  const saved = await h.call('GET', '/api/features', 'admin');
  assert.equal(saved.data.features.payments, true, 'the saved choice is kept');
  assert.equal(saved.data.effective.payments, false);
  assert.ok(off(await h.call('GET', '/api/payments/dashboard', 'admin')));
  await put({ bookings: true });
  assert.equal((await h.call('GET', '/api/auth/me', 'cm')).data.features.payments, true);
  assert.ok(!off(await h.call('GET', '/api/payments/dashboard', 'admin')));
});

test('switching off hides data but never deletes it, and switching back on shows it again', async () => {
  const deal = await h.call('POST', '/api/redevelopment', 'admin', { name: 'Shanti Nagar CHS', scheme: REDEVELOPMENT_SCHEMES[0] });
  assert.equal(deal.status, 201, JSON.stringify(deal.data));
  h.db.run(`INSERT INTO approvals(type, lead_id, amount_lakhs, discount_percent, requested_by) VALUES('discount', ?, 90, 3, ?)`, leadId, h.ids.cm);
  h.db.run(`INSERT INTO documents(lead_id, type, filename, mime, size, storage_name, uploaded_by) VALUES(?, 'PAN', 'pan.pdf', 'application/pdf', 10, 'none', ?)`, leadId, h.ids.admin);
  const counts = () => ({
    deals: h.db.get('SELECT COUNT(*) n FROM redevelopment').n,
    approvals: h.db.get('SELECT COUNT(*) n FROM approvals').n,
    documents: h.db.get('SELECT COUNT(*) n FROM documents').n,
  });
  const before = counts();
  const lead = () => h.call('GET', `/api/leads/${leadId}`, 'admin');
  assert.equal((await lead()).data.documents.length, 1);
  assert.ok((await lead()).data.approvals.some((a: any) => a.type === 'discount'));

  await put({ redevelopment: false, discounts: false, kyc_docs: false, approvals: true });
  assert.ok(off(await h.call('GET', '/api/redevelopment', 'admin')));
  const approvals = await h.call('GET', '/api/approvals', 'admin');
  assert.equal(approvals.status, 200);
  assert.ok(!approvals.data.approvals.some((a: any) => a.type === 'discount'), 'discount requests are hidden on Approvals');
  assert.deepEqual((await lead()).data.documents, [], 'the lead page shows no KYC documents');
  assert.ok(!(await lead()).data.approvals.some((a: any) => a.type === 'discount'), 'nor discount requests');
  assert.deepEqual(counts(), before, 'nothing was deleted');

  await put({ approvals: false });
  const dash = await h.call('GET', '/api/dashboard', 'admin');
  assert.equal(dash.data.stats.pendingApprovals, 0, 'the dashboard has no approvals tile number while Approvals is off');
  assert.deepEqual((await lead()).data.approvals, []);

  await put({ redevelopment: true, discounts: true, kyc_docs: true, approvals: true });
  const deals = await h.call('GET', '/api/redevelopment', 'admin');
  assert.equal(deals.status, 200);
  assert.ok(JSON.stringify(deals.data).includes('Shanti Nagar CHS'), 'the deal is back');
  assert.ok((await h.call('GET', '/api/approvals', 'admin')).data.approvals.some((a: any) => a.type === 'discount'), 'the discount request is back');
  assert.equal((await lead()).data.documents.length, 1, 'the document is back');
  assert.ok((await h.call('GET', '/api/dashboard', 'admin')).data.stats.pendingApprovals > 0);
  assert.deepEqual(counts(), before);
});

test('inbound webhooks keep accepting leads with every switch off', async () => {
  assert.equal((await put(allTo(false))).status, 200);
  const r = await websiteLead('Everything Off Lead', '9812300002');
  assert.equal(r.status, 201, JSON.stringify(r.data));
  assert.ok(h.db.get('SELECT id FROM leads WHERE id = ?', r.data.id), 'the lead is saved');
  // The core of the CRM has no switch and keeps working.
  assert.equal((await h.call('GET', '/api/leads', 'admin')).status, 200);
  assert.equal((await h.call('GET', `/api/leads/${r.data.id}`, 'admin')).status, 200);
  assert.equal((await h.call('GET', '/api/dashboard', 'admin')).status, 200);
  assert.equal((await h.call('GET', '/api/features', 'admin')).status, 200, 'Settings stays reachable');
  assert.equal((await put(FEATURE_DEFAULTS)).status, 200);
});

test('each change is audited with the switches that changed, and a partial body keeps the rest', async () => {
  await put({ redevelopment: false, payments: false });
  const log = h.db.get(`SELECT detail FROM audit_log WHERE action = 'settings.features' ORDER BY id DESC`);
  assert.match(log.detail, /redevelopment off \(Redevelopment\)/);
  assert.match(log.detail, /payments off \(Payment follow-up\)/);
  assert.doesNotMatch(log.detail, /bulletin|visits/, 'only what changed is listed');
  assert.equal((await put({})).status, 200);
  const saved = (await h.call('GET', '/api/features', 'admin')).data.features;
  assert.equal(saved.redevelopment, false);
  assert.equal(saved.visits, true);
  await put({ redevelopment: true, payments: true });
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'settings.features' ORDER BY id DESC`).detail, /redevelopment on/);
});

test('payment reminders stop while Payment follow-up is off', async () => {
  const scheduler = await import('../server/services/scheduler.ts');
  const db = await import('../server/db.ts');
  const project = db.run(`INSERT INTO projects(name, location) VALUES('Switch Towers', 'Pune')`);
  const u = db.run(`INSERT INTO units(project_id, tower, number, floor, configuration, status) VALUES(?, 'A', '101', 1, '2 BHK', 'Booked')`, project.id);
  const b = db.run('INSERT INTO bookings(lead_id, unit_id, amount_lakhs, discount_percent) VALUES(?, ?, 50, 0)', leadId, u.id);
  const p = db.run(`INSERT INTO payments(booking_id, label, due_date, amount_lakhs) VALUES(?, 'Token', date('now', '-1 day'), 5)`, b.id);
  await put({ payments: false });
  await scheduler.sendPaymentReminders();
  assert.equal(db.get<{ reminded: number }>('SELECT reminded FROM payments WHERE id = ?', p.id)!.reminded, 0, 'no reminder while off');
  const booking = await h.call('GET', `/api/bookings/${b.id}`, 'admin');
  assert.equal(booking.status, 200, 'Bookings stays on');
  assert.deepEqual(booking.data.payments, [], 'the payment schedule is hidden on the booking');
  await put({ payments: true });
  await scheduler.sendPaymentReminders();
  assert.ok(db.get<{ reminded: number }>('SELECT reminded FROM payments WHERE id = ?', p.id)!.reminded > 0, 'reminders run again once on');
  assert.equal((await h.call('GET', `/api/bookings/${b.id}`, 'admin')).data.payments.length, 1);
});
