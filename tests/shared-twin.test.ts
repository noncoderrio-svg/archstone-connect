// The most important shared-leads test. Bob and cm work a lead that ann and cat work too. Ann and cat then do everything there is to do.
// After every step, every page that anyone but ann, cat, their manager and the admin can open must read exactly as before.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-twin');
let k: SharedKit;
let id = 0;
const VIEWERS = ['bob', 'cm', 'wide', 'src', 'site', 'pay'];
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');

/** Pages of the core routes. */
const corePages = () => [
  `/leads/${id}`, '/leads', '/leads?kind=enquiries', '/leads?sort=score', '/leads?flag=callers', '/leads?flag=repeat', '/leads?flag=shared', '/leads?flag=duplicate',
  '/leads?task=overdue', '/leads?task=today', '/leads?task=upcoming', '/leads?task=none', '/leads?overdue=1', '/leads?action=Call%20back', '/leads?label=Investor',
  '/leads?stage=Lost', '/leads?temperature=Hot', '/leads?disposition=Interested', '/leads?q=Twin', '/leads?q=secret', '/leads?unread=1', '/leads?waiting=1',
  `/leads?owner=${k.ids.ann}`, `/leads?owner=${k.ids.cat}`, `/leads?project=${k.p1}`, '/leads-campaigns', `/leads-live?ids=${id}`, `/leads/${id}/recent-callers`,
  `/leads/${id}/people`, `/leads/${id}/work`, `/leads/${id}/matches`, '/followups', '/followups?view=today', '/followups?view=upcoming', '/followups?view=done', '/followups/summary',
  '/leads-duplicates', '/notifications', '/leads/export',
];
/** Pages of the files other builders convert (CALLS, SALES, CHAT_AI). */
const otherPages = () => [
  `/leads/${id}/calls`, `/leads/${id}/phones`, `/leads/${id}/score`, `/leads/${id}/next-action`, `/leads/${id}/kyc`, '/queue', '/dialer/next', '/hot-board', '/approvals', '/visits', '/bookings',
  '/payments/dashboard', '/calendar', '/dashboard', '/performance', '/targets', '/reports', '/reports/management', '/inbox', `/inbox/${id}`, '/conversations', '/phone-calls',
  '/call-recordings', '/call-monitor/overview', '/call-ai/jobs', '/partners', '/brief', `/projects/${k.p1}/units`, '/campaigns', '/dialer/lists',
];

/** Fields that only tell the time. */
const CLOCK = /"(at|now|as_of|generated_at|server_time|disk_free_bytes)":"?[^,"}]*"?/g;
let reads = 0;
async function read(pages: string[]) {
  const out = new Map<string, string>();
  for (const who of VIEWERS) for (const page of pages) {
    // Thousands of reads: spread over addresses, so the per-address limit does not end the test.
    reads += 1;
    const res = await fetch(`${k.base}/api${page}`, { headers: { cookie: k.cookie(who), 'X-Forwarded-For': `10.0.${Math.floor(reads / 200) % 250}.1` } });
    let text = (await res.text()).replace(CLOCK, '');
    // That a flat has a booking request waiting is said of every flat, to everyone, so nobody asks for it twice. It names no customer.
    if (page.endsWith('/units')) text = text.replace(/"pending_booking":[01]/g, '');
    out.set(`${who} ${page}`, `${res.status} ${text}`);
  }
  return out;
}

const sql = (text: string, ...p: unknown[]) => k.db.run(text, ...p).id as number;
const api = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await k.call(method, `/api${path}`, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
};

/** Everything a colleague can do. Rows that other builders' routes write are put in directly, as those routes write them. */
const steps = (): [string, () => unknown][] => [
  ['notes', () => api('POST', `/leads/${id}/note`, 'ann', { body: 'secret note' })],
  ['edits', () => api('PATCH', `/leads/${id}`, 'ann', { notes: 'secret notes', budget_lakhs: 321, configuration: '4 BHK', email: 'secret@x.test', project_id: k.p3, profile: { occupation: 'Secret' } })],
  ['tags', () => api('POST', `/leads/${id}/labels`, 'ann', { labels: ['Investor'] })],
  ['stage', () => api('POST', `/leads/${id}/stage`, 'ann', { stage: 'Working Deal' })],
  ['follow-ups', async () => {
    await api('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
    await api('POST', `/leads/${id}/tasks`, 'cat', { type: 'Call back', due_at: at(-1) });
  }],
  ['call result', () => api('POST', `/leads/${id}/call`, 'cat', { disposition: 'Interested', notes: 'secret call' })],
  ['on the page and on a call', async () => {
    await api('POST', `/leads/${id}/presence`, 'ann', { mode: 'calling' });
    sql(`INSERT INTO calls(lead_id, user_id, provider_id, pending) VALUES(?, ?, ?, 1)`, id, k.ids.cat, `phone-${id}`);
  }],
  ['company-phone calls', () => {
    const device = sql(`INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at) VALUES(?, 'd1', 't1', ?)`, k.ids.ann, at(9));
    sql(`INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, started_at, started_s, duration_seconds, lead_id, match_status) VALUES(?, 'd1', ?, 'outgoing', 1, '+919', ?, 5, 60, ?, 'matched')`, device, k.ids.ann, at(0), id);
    sql(`INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, started_at, started_s, duration_seconds, lead_id, match_status) VALUES(?, 'd1', ?, 'missed', 0, '+919', ?, 6, 0, ?, 'matched')`, device, k.ids.ann, at(0), id);
  }],
  ['a recording and its AI summary', () => {
    const rec = sql(`INSERT INTO call_recordings(lead_id, user_id, source, storage_name, mime, size, file_hash) VALUES(?, ?, 'phone', 's1', 'audio/mp4', 9, 'h1')`, id, k.ids.ann);
    sql(`INSERT INTO call_ai(recording_id, lead_id, status, summary) VALUES(?, ?, 'done', 'secret summary')`, rec, id);
  }],
  ['a visit', () => sql(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, created_by) VALUES(?, ?, ?, ?, '1', ?)`, id, k.p1, k.ids.ann, at(1), k.ids.ann)],
  ['a document', () => sql(`INSERT INTO documents(lead_id, type, filename, mime, size, storage_name, uploaded_by) VALUES(?, 'PAN', 'secret.pdf', 'application/pdf', 9, 'doc1', ?)`, id, k.ids.ann)],
  ['another number', () => sql(`INSERT INTO lead_phones(lead_id, phone, created_by) VALUES(?, '+919999999999', ?)`, id, k.ids.ann)],
  ['a booking request', () => {
    const unit = k.db.get(`SELECT id FROM units WHERE tower = 'Q'`).id;
    sql(`INSERT INTO approvals(type, lead_id, unit_id, amount_lakhs, note, requested_by) VALUES('booking', ?, ?, 9, 'secret ask', ?)`, id, unit, k.ids.ann);
  }],
  ['WhatsApp with the main person', () => {
    sql(`INSERT INTO wa_messages(lead_id, direction, body, status) VALUES(?, 'in', 'secret message', 'received')`, id);
    k.db.run('UPDATE leads SET unread_count = 3, last_message_at = ?, last_inbound_at = ?, sentiment = ?, intent = ?, language = ? WHERE id = ?', at(0), at(0), 'positive', 'price', 'Hindi', id);
  }],
  ['the number typed in again', () => api('POST', '/leads', 'cat', { name: 'Twin Again', phone: k.raw(id).phone, notes: 'secret enquiry' })],
  ['office words', async () => {
    await api('POST', `/leads/${id}/note`, 'admin', { body: 'secret of the office' });
    await api('PATCH', `/leads/${id}/people/${k.ids.cat}`, 'admin', { main: true });
    await api('PATCH', `/leads/${id}/people/${k.ids.ann}`, 'admin', { project_id: k.p1 });
  }],
  ['a hand-off to someone new', () => api('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'secret hand-off' })],
  ['a hand-off to someone who is on it', () => api('POST', `/leads/${id}/handoff`, 'cat', { sales_id: k.ids.boss, notes: 'secret hand-off' })],
  ['lost', () => api('POST', `/leads/${id}/stage`, 'boss', { stage: 'Lost', lost_reason: 'Other' })],
  ['do not contact', () => api('PATCH', `/leads/${id}`, 'boss', { do_not_contact: true })],
  ['added, wrong number, removed', async () => {
    await api('DELETE', `/leads/${id}/people/${k.ids.cat}`, 'admin');
    await api('POST', `/leads/${id}/people`, 'admin', { people: [{ user_id: k.ids.cat }] });
    k.db.run('UPDATE calls SET pending = 0');
    await api('POST', `/leads/${id}/call`, 'cat', { disposition: 'Wrong Number' });
  }],
];

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn();
  k.db.run('DELETE FROM workflow_rules');
  for (const who of ['bob', 'cm']) for (const action of ['lead.export', 'approval.review']) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], action);
});
after(() => k.stop());

async function play(pages: () => string[]) {
  id = await k.shared(['ann', 'bob', 'cat', 'cm'], { name: `Twin Customer`, source: 'Website' });
  await api('POST', `/leads/${id}/note`, 'bob', { body: 'my own words' });
  sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'Q', 1, '1', 9)`, k.p1);
  let was = await read(pages());
  // The pages must really show something, or comparing them would prove nothing.
  if (pages === corePages) {
    for (const who of ['bob', 'cm', 'site']) assert.ok(was.get(`${who} /leads/${id}`)!.startsWith('200'), who);
    assert.ok(was.get(`bob /leads/${id}`)!.includes('my own words') && was.get('bob /leads?q=Twin')!.includes('Twin Customer') && was.get('bob /leads/export')!.includes('Twin Customer'));
    const odd = [...was].filter(([page, body]) => !body.startsWith('200') && !/\/(people|work|export)$/.test(page) && !page.includes(`/leads/${id}`));
    assert.deepEqual(odd.map(([page]) => page), []);
  }
  const leaks: string[] = [];
  for (const [name, act] of steps()) {
    await act();
    const now = await read(pages());
    for (const [page, body] of now) if (body !== was.get(page)) leaks.push(`${name}: ${page}`);
    for (const [page, body] of now) if (/secret/i.test(body) && !/q=secret/.test(page)) leaks.push(`${name}: ${page} holds a colleague's words`);
    was = now;
  }
  assert.deepEqual([...new Set(leaks)], []);
}

test('nothing a colleague does changes any core page for anyone else', { timeout: 120_000 }, () => play(corePages));

test('nor any other page', { timeout: 120_000 }, async () => {
  for (const table of ['call_ai', 'call_recordings', 'phone_calls', 'documents', 'approvals', `units WHERE tower = 'Q'`, 'call_devices']) k.db.run(`DELETE FROM ${table}`);
  k.db.run(`UPDATE leads SET deleted_at = '2026-01-01 00:00:00' WHERE id = ?`, id);
  await play(otherPages);
});
