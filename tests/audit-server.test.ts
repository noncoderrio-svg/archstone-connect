// Audit fixes: every "today" and "this month" count is cut by India days (IST, UTC+5:30), the same as the lists they open,
// and report figures stay inside the chosen date range.
import assert from 'node:assert/strict';
import { after, before, mock, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('audit-server');
let h: Harness;
let pc: typeof import('../server/services/phoneCalls.ts');
const MIN = 60_000;
const DAY = 86_400_000;
const IST = 330 * MIN;
const PASSWORD = 'Str0ng-test-password';
const ids: Record<string, number> = {};

/** Midnight today in India, as a UTC moment. */
let T0 = 0;
const at = (ms: number) => pc.storedTime(ms);
const istDay = (ms: number) => new Date(ms + IST).toISOString().slice(0, 10);
/** Midnight on the 1st of this month in India, as a UTC moment. */
const monthStartMs = () => {
  const ist = new Date(Date.now() + IST);
  return Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), 1) - IST;
};
const call = (method: string, path: string, who: string, body?: unknown) => h.call(method, `/api${path}`, who, body);

before(async () => {
  h = await startHarness(dir);
  pc = await import('../server/services/phoneCalls.ts');
  T0 = Date.parse(`${pc.istDayStart().replace(' ', 'T')}Z`);
  ids.project = h.db.run(`INSERT INTO projects(name) VALUES('Audit Heights')`).id;
  await h.addUser('tele', 'telecaller', [ids.project]);
  ids.lead = h.db.run(`INSERT INTO leads(name, phone, source, owner_id, project_id, stage) VALUES('Audit Lead', '+919811100001', 'Audit Ads', ?, ?, 'Contacted')`, h.ids.tele, ids.project).id;
  // Two calls by the telecaller: one minute before and one minute after midnight India time.
  for (const ms of [T0 - MIN, T0 + MIN]) {
    h.db.run(`INSERT INTO activities(lead_id, type, title, actor_id, created_at) VALUES(?, 'call', 'Call: Connected', ?, ?)`, ids.lead, h.ids.tele, at(ms));
  }
});
after(() => h.stop());

test('dialer "calls made today" counts from midnight India time', async () => {
  const r = await call('GET', '/dialer/next', 'tele');
  assert.equal(r.status, 200);
  assert.equal(r.data.calls_today, 1, '12:01 AM India time is today, 11:59 PM yesterday is not');
});

test('WhatsApp monitor counts today from midnight India time', async () => {
  const number = h.db.run(`INSERT INTO wa_numbers(label, display_number, phone_number_id, user_id) VALUES('Audit', '+919800000001', 'audit-pnid', ?)`, h.ids.tele).id;
  h.db.run('UPDATE leads SET wa_number_id = ? WHERE id = ?', number, ids.lead);
  for (const ms of [T0 - MIN, T0 + MIN]) {
    h.db.run(`INSERT INTO wa_messages(lead_id, direction, body, status, actor_id, number_id, created_at) VALUES(?, 'out', 'hi', 'sent', ?, ?, ?)`, ids.lead, h.ids.tele, number, at(ms));
  }
  const monitor = (await call('GET', '/monitor', 'admin')).data;
  const tele = monitor.staff.find((s: any) => s.id === h.ids.tele);
  assert.equal(tele.calls, 1, 'calls today');
  assert.equal(tele.messages, 1, 'messages today');
  const numbers = (await call('GET', '/wa-numbers', 'admin')).data.numbers;
  assert.equal(numbers.find((n: any) => n.id === number).sent_today, 1, 'sent today');
});

test('phone app "uploaded today" counts from midnight India time, like calls today and the upload limit', async () => {
  const login = await fetch(`${h.base}/api/call-sync/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      email: 'tele@test.local', password: PASSWORD, v: 2,
      device: { key: 'audit-install-1-abcdef', android_id: 'audit-android-1', name: 'Audit Phone', manufacturer: 'xiaomi', model: 'Redmi Note 13 Pro', android_version: '14', sdk_int: 34, app_version: '2.2', app_version_code: 4, dialer_package: 'com.miui.Phone', dialer_label: 'MIUI Phone' },
    }),
  }).then((r) => r.json() as Promise<any>);
  assert.ok(login.token, JSON.stringify(login));
  let i = 0;
  for (const ms of [T0 - MIN, T0 + MIN]) {
    i++;
    h.db.run(
      `INSERT INTO call_recordings(lead_id, user_id, source, device_id, storage_name, mime, size, file_hash, created_at) VALUES(?, ?, 'phone', ?, ?, 'audio/mp4', 10, ?, ?)`,
      ids.lead, h.ids.tele, login.device.id, `audit-${i}.m4a`, `audit-hash-${i}`, at(ms),
    );
  }
  const status = await fetch(`${h.base}/api/call-sync/status`, { headers: { Authorization: `Bearer ${login.token}` } }).then((r) => r.json() as Promise<any>);
  assert.equal(status.uploaded_today, 1);
});

test('menu badge and brief count site visits on the India day, and the brief opens only the visits it counts', async () => {
  const before = (await call('GET', '/followups/summary', 'admin')).data.visits_today;
  // 6 PM and 11:59 PM yesterday, 12:01 AM and 11:58 PM today (India time).
  for (const ms of [T0 - 6 * 3600_000, T0 - MIN, T0 + MIN, T0 + DAY - 2 * MIN]) {
    h.db.run(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, status, otp) VALUES(?, ?, ?, ?, 'Scheduled', '1234')`, ids.lead, ids.project, h.ids.tele, at(ms));
  }
  const now = (await call('GET', '/followups/summary', 'admin')).data.visits_today;
  assert.equal(now - before, 2, 'only the two visits on today\'s India date');

  // A visit already completed today still shows in the visits list the brief opens, so the brief counts it too.
  h.db.run(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, status, otp) VALUES(?, ?, ?, ?, 'Completed', '1234')`, ids.lead, ids.project, h.ids.tele, at(T0 + 2 * MIN));
  const brief = (await call('GET', '/brief', 'tele')).data;
  const i = brief.items.findIndex((t: string) => t.startsWith('You have'));
  assert.ok(i >= 0, JSON.stringify(brief.items));
  assert.equal(brief.items[i], 'You have 3 site visits today.', 'every status for today, as the visits list shows');
  assert.equal(brief.links[i], '/visits?view=list&date=today&host=tele', 'the link opens this person\'s visits only');
});

test('monthly target progress starts at midnight India time on the 1st', async () => {
  const { goalActuals } = await import('../server/services/targets.ts');
  const { targetProgress } = await import('../server/services/reports.ts');
  const user = { id: h.ids.tele, role: 'telecaller', project_ids: [ids.project] };
  const beforeGoal = goalActuals(user).calls ?? 0;
  const beforeProgress = targetProgress(h.ids.tele).calls;
  const start = monthStartMs();
  const added = [start - MIN, start + MIN].map((ms) =>
    h.db.run(`INSERT INTO activities(lead_id, type, title, actor_id, created_at) VALUES(?, 'call', 'Call: Connected', ?, ?)`, ids.lead, h.ids.tele, at(ms)).id);
  try {
    assert.equal((goalActuals(user).calls ?? 0) - beforeGoal, 1, '12:01 AM on the 1st counts; 11:59 PM the night before does not');
    assert.equal(targetProgress(h.ids.tele).calls - beforeProgress, 1);
  } finally {
    for (const id of added) h.db.run('DELETE FROM activities WHERE id = ?', id);
  }
});

async function bookingWithStages(phone: string, stages: { label: string; due_date: string; amount_lakhs: number }[]) {
  const unit = h.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'A', 1, ?, 100)`, ids.project, phone.slice(-3)).id;
  const lead = (await call('POST', '/leads', 'admin', { name: `Buyer ${phone.slice(-3)}`, phone, source: 'Manual', project_id: ids.project })).data.id;
  const total = stages.reduce((sum, x) => sum + x.amount_lakhs, 0);
  const r = await call('POST', `/units/${unit}/book`, 'admin', { lead_id: lead, amount_lakhs: total });
  assert.equal(r.data.status, 'booked', JSON.stringify(r.data));
  const booking = r.data.booking_id as number;
  const s = await call('PUT', `/bookings/${booking}/schedule`, 'admin', { items: stages });
  assert.equal(s.status, 200, JSON.stringify(s.data));
  const payments = h.db.all('SELECT id, label FROM payments WHERE booking_id = ? ORDER BY due_date', booking) as { id: number; label: string }[];
  return { booking, payments };
}

test('"Collected this month" takes the India date of the payment', async () => {
  const today = istDay(Date.now());
  const { payments } = await bookingWithStages('9822200001', [
    { label: 'Late night', due_date: today, amount_lakhs: 7 },
    { label: 'Last month', due_date: today, amount_lakhs: 3 },
  ]);
  for (const p of payments) assert.equal((await call('POST', `/payments/${p.id}/paid`, 'admin', { reference: `UTR-${p.id}-x` })).status, 200);
  const start = monthStartMs();
  h.db.run('UPDATE payments SET paid_at = ? WHERE id = ?', at(start + MIN), payments.find((p) => p.label === 'Late night')!.id); // 12:01 AM on the 1st
  h.db.run('UPDATE payments SET paid_at = ? WHERE id = ?', at(start - MIN), payments.find((p) => p.label === 'Last month')!.id); // 11:59 PM the night before
  const d = (await call('GET', `/payments/dashboard?project=${ids.project}`, 'admin')).data;
  assert.equal(d.summary.collected_month_lakhs, 7);
});

test('overdue on the bookings list uses the India date (only differs from UTC between 12 AM and 5:30 AM IST)', async () => {
  const { booking } = await bookingWithStages('9822200002', [
    { label: 'Due yesterday', due_date: istDay(Date.now() - DAY), amount_lakhs: 5 },
    { label: 'Due today', due_date: istDay(Date.now()), amount_lakhs: 5 },
  ]);
  const list = (await call('GET', '/bookings', 'admin')).data.bookings;
  assert.equal(list.find((b: any) => b.id === booking).overdue, 1, 'due yesterday (India) is overdue, due today is not');
  const report = (await call('GET', `/reports?project=${ids.project}`, 'admin')).data;
  assert.ok(report.collections.overdue >= 5);
});

test('receipt numbers take the India year', async () => {
  const { payments } = await bookingWithStages('9822200003', [{ label: 'New year', due_date: istDay(Date.now()), amount_lakhs: 2 }]);
  const year = new Date(Date.now() + IST).getUTCFullYear();
  // 3 AM on 1 January in India is still 31 December in UTC.
  mock.timers.enable({ apis: ['Date'], now: Date.UTC(year, 0, 1) - IST + 3 * 3600_000 });
  let r;
  try {
    r = await call('POST', `/payments/${payments[0].id}/paid`, 'admin', { reference: 'UTR-new-year' });
  } finally {
    mock.timers.reset();
  }
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const receipt = (h.db.get('SELECT receipt_number r FROM payments WHERE id = ?', payments[0].id) as { r: string }).r;
  assert.match(receipt, new RegExp(`-${year}-\\d{5}$`));
});

test('report ad spend covers the India days of the range, and team figures stop at the end date', async () => {
  // A lead in range so the source row appears.
  h.db.run(`INSERT INTO leads(name, phone, source, owner_id, project_id, stage, created_at) VALUES('Spend Lead', '+919811100009', 'Spend Ads', ?, ?, 'Contacted', ?)`, h.ids.tele, ids.project, at(T0 + MIN));
  h.db.run(`INSERT INTO ad_spend(source, campaign, project_id, spend_date, amount_inr, created_by) VALUES('Spend Ads', 'c', ?, ?, 1000, ?)`, ids.project, istDay(T0 - DAY), h.ids.admin);
  h.db.run(`INSERT INTO ad_spend(source, campaign, project_id, spend_date, amount_inr, created_by) VALUES('Spend Ads', 'c', ?, ?, 500, ?)`, ids.project, istDay(T0), h.ids.admin);
  const today = `created_from=${encodeURIComponent(new Date(T0).toISOString())}&created_to=${encodeURIComponent(new Date(T0 + DAY - 1).toISOString())}`;
  const r = (await call('GET', `/reports?project=${ids.project}&${today}`, 'admin')).data;
  assert.equal(r.sources.find((s: any) => s.source === 'Spend Ads').spend, 500, 'only today\'s spend');

  // Yesterday (India): the 11:59 PM call is in range, the 12:01 AM call today is not.
  const yesterday = `created_from=${encodeURIComponent(new Date(T0 - DAY).toISOString())}&created_to=${encodeURIComponent(new Date(T0 - 1).toISOString())}`;
  const y = (await call('GET', `/reports?owner=${h.ids.tele}&${yesterday}`, 'admin')).data;
  const tele = y.team.find((t: any) => t.id === h.ids.tele);
  assert.equal(tele.calls, 1);
  assert.equal(tele.connected, 1);
});
