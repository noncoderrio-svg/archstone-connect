// Unusual-activity alerts (Security alerts) and "Opened the CRM" entries in the login history.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('security-watch');
let h: Harness;
let watch: typeof import('../server/services/watch.ts');
let times: typeof import('../server/services/phoneCalls.ts');

const flagsFor = (rule: string, userId: number) => h.db.all('SELECT * FROM activity_flags WHERE rule = ? AND user_id = ?', rule, userId) as any[];
const notified = (title: string) => (h.db.get(`SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = ?`, h.ids.admin, title) as any).n as number;
const addAudit = (actorId: number | null, action: string, detail = '', createdAt?: string) =>
  h.db.run(`INSERT INTO audit_log(actor_id, action, entity, entity_id, detail, ip, created_at) VALUES(?, ?, 'user', ?, ?, '10.0.0.9', COALESCE(?, datetime('now')))`,
    actorId, action, actorId ? String(actorId) : '', detail, createdAt ?? null);

before(async () => {
  h = await startHarness(dir);
  watch = await import('../server/services/watch.ts');
  times = await import('../server/services/phoneCalls.ts');
  watch.scanActivity(); // the first look only marks where to start; old history raises nothing
  await h.addUser('tele', 'telecaller');
  await h.addUser('rep', 'telecaller');
  watch.scanActivity();
});
after(() => h.stop());

test('only admins see and change security alerts', async () => {
  assert.equal((await h.call('GET', '/api/security/flags', 'tele')).status, 403);
  assert.equal((await h.call('GET', '/api/security/rules', 'tele')).status, 403);
  assert.equal((await h.call('POST', '/api/security/flags/review-all', 'tele', {})).status, 403);
  assert.equal((await h.call('GET', '/api/security/flags', 'admin')).status, 200);
});

test('many wrong passwords raise one high alert, and a repeat adds to it instead of a new notification', async () => {
  for (let i = 0; i < 5; i++) {
    await fetch(`${h.base}/api/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: 'tele@test.local', password: `wrong-${i}` }) });
  }
  watch.scanActivity();
  const [flag] = flagsFor('failed_logins', h.ids.tele);
  assert.ok(flag, 'flagged');
  assert.equal(flag.severity, 'high');
  assert.match(flag.detail, /5 failed sign-ins/);
  assert.equal(notified('Security alert: Many wrong passwords'), 1, 'the admin is notified');

  await fetch(`${h.base}/api/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: 'tele@test.local', password: 'wrong-again' }) });
  watch.scanActivity();
  assert.equal(flagsFor('failed_logins', h.ids.tele).length, 1, 'still one alert');
  assert.ok(flagsFor('failed_logins', h.ids.tele)[0].count >= 2, 'its count went up');
  assert.equal(notified('Security alert: Many wrong passwords'), 1, 'no second notification within the hour');
});

test('a sign-in from a new device is flagged, but not a person\'s very first sign-in', async () => {
  assert.equal(flagsFor('new_device', h.ids.rep).length, 0, 'first sign-in ever: nothing');
  addAudit(h.ids.rep, 'auth.login', 'Website · Chrome on Windows');
  watch.scanActivity();
  assert.equal(flagsFor('new_device', h.ids.rep).length, 1);
  addAudit(h.ids.rep, 'auth.login', 'Website · Chrome on Windows');
  watch.scanActivity();
  assert.equal(flagsFor('new_device', h.ids.rep)[0].count, 1, 'the same device again is not new');
});

test('signing in or opening the CRM at night is flagged; during the day it is not', async () => {
  const istMidnight = Date.parse(`${times.istDayStart().replace(' ', 'T')}Z`);
  addAudit(h.ids.tele, 'auth.open', 'Android app · Android 14', times.storedTime(istMidnight + 2 * 3600_000)); // 2 AM India time
  watch.scanActivity();
  const night = flagsFor('odd_hours', h.ids.tele);
  assert.equal(night.length, 1);
  assert.match(night[0].detail, /Opened the CRM at 02:00/);

  h.db.run(`DELETE FROM activity_flags WHERE rule = 'odd_hours'`);
  addAudit(h.ids.rep, 'auth.open', 'Website · Chrome on Windows', times.storedTime(istMidnight + 11 * 3600_000)); // 11 AM
  watch.scanActivity();
  assert.equal(flagsFor('odd_hours', h.ids.rep).length, 0);
});

test('bulk exports and mass deletes are flagged at their limits', async () => {
  for (let i = 0; i < 3; i++) addAudit(h.ids.rep, 'lead.export');
  for (let i = 0; i < 30; i++) addAudit(h.ids.rep, 'lead.delete');
  watch.scanActivity();
  assert.equal(flagsFor('bulk_export', h.ids.rep).length, 1);
  assert.equal(flagsFor('mass_change', h.ids.rep).length, 1);
  assert.equal(flagsFor('mass_change', h.ids.rep)[0].severity, 'high');
});

test('opening many leads quickly is flagged, using the limit the admin set', async () => {
  const rules = (await h.call('GET', '/api/security/rules', 'admin')).data.rules;
  assert.equal((await h.call('PUT', '/api/security/rules', 'admin', { ...rules, mass_view: { on: true, limit: 5, minutes: 60 } })).status, 200);
  const leads = (await h.call('GET', '/api/leads', 'admin')).data.leads.slice(0, 5);
  assert.equal(leads.length, 5, 'enough sample leads');
  for (const l of leads) await h.call('GET', `/api/leads/${l.id}`, 'admin');
  const [flag] = flagsFor('mass_view', h.ids.admin);
  assert.ok(flag);
  assert.match(flag.detail, /5 leads opened/);
});

test('a rule switched off raises nothing', async () => {
  const rules = (await h.call('GET', '/api/security/rules', 'admin')).data.rules;
  await h.call('PUT', '/api/security/rules', 'admin', { ...rules, bulk_export: { ...rules.bulk_export, on: false } });
  h.db.run(`DELETE FROM activity_flags WHERE rule = 'bulk_export'`);
  for (let i = 0; i < 5; i++) addAudit(h.ids.tele, 'report.export');
  watch.scanActivity();
  assert.equal(flagsFor('bulk_export', h.ids.tele).length, 0);
  await h.call('PUT', '/api/security/rules', 'admin', { ...rules, bulk_export: { ...rules.bulk_export, on: true } });
});

test('a company phone losing a sync permission is flagged', () => {
  watch.notePhonePermissions(h.ids.tele, 'POCO M7', { call_log: true, audio: true }, { call_log: false, audio: true });
  const [flag] = flagsFor('phone_tamper', h.ids.tele);
  assert.ok(flag);
  assert.match(flag.detail, /POCO M7: permission removed: Call logs/);
  watch.notePhonePermissions(h.ids.rep, 'POCO M7', { call_log: true }, { call_log: true });
  assert.equal(flagsFor('phone_tamper', h.ids.rep).length, 0, 'nothing removed, nothing flagged');
});

test('alerts show on the page with counts and the menu badge, and can be marked reviewed', async () => {
  const before = (await h.call('GET', '/api/security/flags', 'admin')).data;
  assert.ok(before.counts.open >= 5 && before.counts.high >= 3);
  assert.equal((await h.call('GET', '/api/followups/summary', 'admin')).data.security_flags, before.counts.open, 'menu badge = open alerts');
  assert.equal((await h.call('GET', '/api/followups/summary', 'tele')).data.security_flags, 0, 'no badge for non-admins');

  const one = before.rows[0];
  assert.equal((await h.call('POST', `/api/security/flags/${one.id}/review`, 'admin', { note: 'Checked with the person' })).status, 200);
  const after1 = (await h.call('GET', '/api/security/flags', 'admin')).data;
  assert.equal(after1.counts.open, before.counts.open - 1);
  const reviewed = (await h.call('GET', '/api/security/flags?status=reviewed', 'admin')).data.rows;
  assert.ok(reviewed.some((r: any) => r.id === one.id && r.reviewed_by_name === 'Administrator'));

  assert.equal((await h.call('POST', '/api/security/flags/review-all', 'admin', {})).status, 200);
  assert.equal((await h.call('GET', '/api/security/flags', 'admin')).data.counts.open, 0);
});

test('opening the CRM is recorded once every 30 minutes per device, and shows as Last active', async () => {
  const opens = () => (h.db.get(`SELECT COUNT(*) n FROM audit_log WHERE action = 'auth.open' AND actor_id = ?`, h.ids.rep) as any).n as number;
  const before = opens();
  await h.call('GET', '/api/auth/me', 'rep');
  await h.call('GET', '/api/auth/me', 'rep');
  assert.ok(opens() - before <= 1, 'at most one entry for two opens in a row');
  const history = (await h.call('GET', `/api/security/logins?user=${h.ids.rep}&kind=open`, 'admin')).data;
  assert.ok(history.rows.length >= 1 && history.rows.every((r: any) => r.result === 'Opened the CRM'));
  assert.ok(history.people.find((p: any) => p.id === h.ids.rep).last_active);
});
