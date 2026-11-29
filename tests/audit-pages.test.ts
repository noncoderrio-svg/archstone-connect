// Page audit: numbers on the Channel Partners and Calls overview screens must agree with the lists they open,
// and "this month" / "last 7 days" are Indian days and months.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('auditpages');
let h: Harness;
let pc: typeof import('../server/services/phoneCalls.ts');
const web = (method: string, path: string, who = 'admin', body?: unknown) => h.call(method, `/api${path}`, who, body);
const ms = (stored: string) => Date.parse(`${stored.replace(' ', 'T')}Z`);
let phoneSeq = 0;
const newLead = (source: string, createdAt: string, partnerId: number | null = null) =>
  h.db.run(`INSERT INTO leads(name, phone, source, partner_id, created_at) VALUES(?, ?, ?, ?, ?)`,
    `Audit lead ${++phoneSeq}`, `+9198${String(70000000 + phoneSeq).padStart(8, '0')}`, source, partnerId, createdAt).id;

before(async () => {
  h = await startHarness(dir);
  pc = await import('../server/services/phoneCalls.ts');
});
after(() => h?.stop());

test('Partners: "Bookings this month" starts at midnight India time on the 1st', async () => {
  const project = (h.db.get('SELECT id FROM projects ORDER BY id LIMIT 1') as { id: number }).id;
  const ist = new Date(Date.now() + 330 * 60000);
  const monthStart = Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), 1) - 330 * 60000; // 1st, 00:00 India time
  const partner = h.db.run(`INSERT INTO partners(name, commission_percent) VALUES('Audit Partner', 1)`).id;
  const unit = (n: string) => h.db.run(`INSERT INTO units(project_id, tower, floor, number) VALUES(?, 'Z', 1, ?)`, project, n).id;
  const before = newLead('Channel Partner', pc.storedTime(monthStart - 86_400_000), partner);
  const afterLead = newLead('Channel Partner', pc.storedTime(monthStart - 86_400_000), partner);
  const late = h.db.run(`INSERT INTO bookings(lead_id, unit_id, amount_lakhs, created_at) VALUES(?, ?, 50, ?)`, before, unit('Z-1'), pc.storedTime(monthStart - 60_000)).id;
  const early = h.db.run(`INSERT INTO bookings(lead_id, unit_id, amount_lakhs, created_at) VALUES(?, ?, 60, ?)`, afterLead, unit('Z-2'), pc.storedTime(monthStart + 60_000)).id;

  const data = (await web('GET', '/partners')).data;
  const ids = data.month_bookings.map((b: any) => b.id);
  assert.ok(ids.includes(early), '12:01 AM India time on the 1st is this month');
  assert.ok(!ids.includes(late), '11:59 PM India time on the last day of last month is not this month');
});

test('Partners: the 7-day lead and visit tiles count what the Leads and Visits lists show', async () => {
  const project = (h.db.get('SELECT id FROM projects ORDER BY id LIMIT 1') as { id: number }).id;
  const weekStart = ms(pc.istDayStart(-6)); // midnight India time, 6 days ago
  const dayAfter = ms(pc.istDayStart(1));
  const partner = h.db.run(`INSERT INTO partners(name, commission_percent) VALUES('Week Partner', 1)`).id;
  // Just inside and just outside the 7 India days, a Channel Partner lead with no partner, and a partner lead from another source.
  newLead('Channel Partner', pc.storedTime(weekStart + 60_000), partner);
  newLead('Channel Partner', pc.storedTime(weekStart - 60_000), partner);
  newLead('Channel Partner', pc.storedTime(weekStart + 120_000));
  const other = newLead('Walk-in', pc.storedTime(weekStart + 180_000), partner);
  const visitLead = newLead('Channel Partner', pc.storedTime(weekStart - 3 * 86_400_000), partner);
  const visit = (at: number, lead = visitLead) => h.db.run(`INSERT INTO site_visits(lead_id, project_id, scheduled_at, otp) VALUES(?, ?, ?, '123456')`, lead, project, pc.storedTime(at));
  visit(weekStart + 60_000);
  visit(weekStart - 60_000);
  visit(dayAfter - 60_000); // later today, India time: the Visits list's "last 7 days" includes it
  visit(weekStart + 60_000, other);

  const data = (await web('GET', '/partners')).data;
  const from = encodeURIComponent(new Date(weekStart).toISOString());
  const to = encodeURIComponent(new Date(dayAfter - 1).toISOString());
  const leads = (await web('GET', `/leads?source=Channel%20Partner&created_from=${from}&created_to=${to}`)).data;
  assert.equal(data.counts.leads_7d, leads.total, 'the leads tile and the leads list it opens agree');

  const visits = (await web('GET', '/visits')).data.visits.filter((v: any) =>
    v.lead_source === 'Channel Partner' && ms(v.scheduled_at) >= weekStart && ms(v.scheduled_at) <= dayAfter - 1);
  assert.equal(data.counts.visits_7d, visits.length, 'the visits tile and the visits list it opens agree');
  assert.ok(data.recent_leads.every((l: any) => ms(l.created_at) >= weekStart), 'the 7-day card starts at midnight India time');
});

test('Calls overview: captured recordings, unmatched calls and flagged recordings agree with their lists', async () => {
  const admin = h.ids.admin;
  const other = await h.addUser('seller2', 'telecaller');
  const device = (user: number, n: number) => h.db.run(
    `INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at) VALUES(?, ?, ?, '2099-01-01 00:00:00')`, user, `audit-key-${n}`, `audit-hash-${n}`,
  ).id;
  const dA = device(admin, 1);
  const dB = device(other, 2);
  const now = Date.now() - 60_000;
  let uid = 0;
  const call = (user: number, dev: number, extra: { match?: string; kind?: string; rec?: string }) => {
    const at = now - ++uid * 1000;
    return h.db.run(
      `INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, started_at, started_s, match_status, contact_kind, recording_status)
       VALUES(?, ?, ?, 'outgoing', 1, ?, ?, ?, ?, ?, ?)`,
      dev, `audit-${uid}`, user, `+91900000${String(uid).padStart(4, '0')}`, pc.storedTime(at), Math.floor(at / 1000),
      extra.match ?? 'matched', extra.kind ?? '', extra.rec ?? 'none',
    ).id;
  };
  call(admin, dA, { rec: 'pending' });
  call(admin, dA, { rec: 'uploaded' });
  call(admin, dA, { rec: 'parked' });
  call(admin, dA, { match: 'unmatched' });
  call(admin, dA, { match: 'unmatched', kind: 'staff' });
  call(admin, dA, { match: 'ambiguous' });

  const overview = (await web('GET', '/call-monitor/overview')).data;
  const cards = overview.cards;
  const captured = (await web('GET', '/phone-calls?recording=captured')).data;
  assert.equal(captured.total, cards.recordings_captured, '"Recordings captured" opens a list with the same calls, pending ones included');
  const unmatched = (await web('GET', '/phone-calls?match=unmatched')).data;
  assert.equal(overview.unmatched_listed, unmatched.total, 'the number shown to non-managers matches the list they open');

  // Flagged recordings: one for each employee. With the Employee filter on, the count is that employee's only.
  const lead = newLead('Walk-in', pc.storedTime(now - 86_400_000));
  const flag = (user: number, dev: number, n: number) => {
    const callId = call(user, dev, { rec: 'uploaded' });
    h.db.run(
      `INSERT INTO call_recordings(lead_id, user_id, source, device_id, storage_name, mime, size, file_hash, recorded_at, phone_call_id, flagged_at, flag_reason)
       VALUES(?, ?, 'phone', ?, ?, 'audio/mp4', 10, ?, ?, ?, datetime('now'), 'check')`,
      lead, user, dev, `audit-${n}.m4a`, `audit-hash-file-${n}`, pc.storedTime(now), callId,
    );
  };
  flag(admin, dA, 1);
  flag(other, dB, 2);
  const filtered = (await web('GET', `/call-monitor/overview?employee=${other}`)).data.cards;
  const review = (await web('GET', `/call-recordings?flagged=1&employee=${other}`)).data;
  assert.equal(filtered.flagged, review.total, 'the flagged count uses the Employee filter, as the Review link does');
  assert.equal(filtered.flagged, 1);
});
