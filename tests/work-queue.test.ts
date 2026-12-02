// Release 1, "never lose a fresh lead": ownership protection, the fresh-lead SLA steps, Next Best Lead and the work queue.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('work-queue');
let h: Harness;
let scheduler: typeof import('../server/services/scheduler.ts');
let seq = 0;

function addLead(fields: Record<string, string | number | null>) {
  seq += 1;
  const row: Record<string, string | number | null> = { name: `Queue lead ${seq}`, phone: `+91970000${String(seq).padStart(4, '0')}`, source: 'Referral', ...fields };
  const keys = Object.keys(row);
  return h.db.run(`INSERT INTO leads(${keys.join(', ')}) VALUES(${keys.map(() => '?').join(', ')})`, ...keys.map((k) => row[k])).id as number;
}
const ago = (minutes: number) => new Date(Date.now() - minutes * 60000).toISOString().slice(0, 19).replace('T', ' ');
const notifications = (userId: number, title: string) => (h.db.get('SELECT COUNT(*) n FROM notifications WHERE user_id = ? AND title = ?', userId, title) as any).n as number;

before(async () => {
  h = await startHarness(dir);
  scheduler = await import('../server/services/scheduler.ts');
  await h.addUser('tele', 'telecaller');
  await h.addUser('tele2', 'telecaller');
  const { setSetting } = await import('../server/db.ts');
  setSetting('sla_minutes', 15);
  setSetting('sla_hours', { start: 0, end: 24 }); // whatever the time the tests run
});
after(() => h.stop());

test('a protected lead is not moved without a manager\'s reason, and the override is recorded', async () => {
  const hot = addLead({ owner_id: h.ids.tele, temperature: 'Hot' });
  const plain = addLead({ owner_id: h.ids.tele });

  const blocked = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [hot, plain], owner_id: h.ids.tele2 });
  assert.equal(blocked.status, 428, 'asks for a reason');
  assert.match(blocked.data.error, /Hot lead/);
  assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', plain) as any).owner_id, h.ids.tele, 'nothing moved, not even the unprotected lead');

  assert.equal((await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [plain], owner_id: h.ids.tele2 })).status, 200, 'an unprotected lead moves freely');

  const ok = await h.call('POST', '/api/leads/assign', 'admin', { lead_ids: [hot], owner_id: h.ids.tele2, override_reason: 'Agent on leave this week' });
  assert.equal(ok.status, 200);
  assert.equal(ok.data.overridden, 1);
  assert.equal((h.db.get('SELECT owner_id FROM leads WHERE id = ?', hot) as any).owner_id, h.ids.tele2);
  const audit = h.db.get(`SELECT detail FROM audit_log WHERE action = 'lead.protection_override' AND entity_id = ?`, String(hot)) as any;
  assert.match(audit.detail, /Hot lead.*reason: Agent on leave this week/);
});

test('every kind of protection is recognised, and the lead page shows it', async () => {
  const { protectionOf } = await import('../server/services/protection.ts');
  const visit = addLead({ owner_id: h.ids.tele, stage: 'Site Visit Scheduled' });
  const deal = addLead({ owner_id: h.ids.tele, stage: 'Working Deal' });
  const withTask = addLead({ owner_id: h.ids.tele });
  h.db.run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', withTask, h.ids.tele, 'Call back', ago(-60));
  assert.equal(protectionOf({ id: visit, stage: 'Site Visit Scheduled' }), 'Site visit scheduled');
  assert.equal(protectionOf({ id: deal, stage: 'Working Deal' }), 'In negotiation');
  assert.equal(protectionOf({ id: withTask, stage: 'Not Contacted' }), 'Follow-up scheduled');
  assert.equal((await h.call('GET', `/api/leads/${deal}`, 'admin')).data.protection, 'In negotiation');
});

test('a fresh enquiry gets a warning before the deadline and an escalation after it; CP and old leads do not', async () => {
  const warned = addLead({ owner_id: h.ids.tele, source: 'Meta Ads', created_at: ago(14) });
  const cpList = h.db.run(`INSERT INTO call_lists(name) VALUES('CP December')`).id;
  addLead({ owner_id: h.ids.tele, source: 'Meta Ads', call_list_id: cpList, created_at: ago(14) });
  const late = addLead({ owner_id: h.ids.tele, source: 'Website', created_at: ago(21), sla_alerted: 1 });
  // The night's backlog (and everything already in the CRM on the day this goes live) must not flood the admins.
  for (const minutesOld of [60, 8 * 60, 3 * 1440]) addLead({ owner_id: h.ids.tele, source: 'Website', created_at: ago(minutesOld), sla_alerted: 1 });

  scheduler.checkResponseSla();
  assert.equal(notifications(h.ids.tele, 'Call this new lead now'), 1, 'one warning: the fresh lead, not the CP list record');
  assert.equal((h.db.get('SELECT sla_warned FROM leads WHERE id = ?', warned) as any).sla_warned, 1);
  assert.equal(notifications(h.ids.admin, 'Fresh lead still not called'), 1, 'the admin hears about the one just-ignored lead, not the backlog');
  assert.equal((h.db.get('SELECT sla_escalated FROM leads WHERE id = ?', late) as any).sla_escalated, 1);

  scheduler.checkResponseSla();
  assert.equal(notifications(h.ids.admin, 'Fresh lead still not called'), 1, 'each step happens once');
});

test('Next Best Lead: a fresh enquiry comes first even while calling a campaign list, then follow-ups, hot leads, campaign records', async () => {
  await h.addUser('caller', 'telecaller');
  const list = h.db.run(`INSERT INTO call_lists(name) VALUES('CP January')`).id;
  const campaign = addLead({ owner_id: h.ids.caller, call_list_id: list, first_response_at: null });
  const hot = addLead({ owner_id: h.ids.caller, temperature: 'Hot', first_response_at: ago(600) });
  const fresh = addLead({ owner_id: h.ids.caller, source: 'Meta Ads', created_at: ago(2) });

  const newer = addLead({ owner_id: h.ids.caller, source: 'Website', created_at: ago(1) });

  let next = (await h.call('GET', `/api/dialer/next?list=${list}`, 'caller')).data;
  assert.equal(next.lead.id, fresh, 'the fresh Meta lead, though a CP list is open, and the one waiting longest');
  assert.equal(next.why, 'Fresh enquiry');

  h.db.run('UPDATE leads SET first_response_at = ? WHERE id IN (?, ?)', ago(1), fresh, newer);
  next = (await h.call('GET', `/api/dialer/next?list=${list}`, 'caller')).data;
  assert.equal(next.lead.id, campaign, 'with the list open: the list record next');
  assert.equal(next.why, 'Campaign list');

  next = (await h.call('GET', '/api/dialer/next', 'caller')).data;
  assert.equal(next.lead.id, hot, 'with no list: the hot lead before the campaign record');
  assert.equal(next.why, 'Hot lead');

  h.db.run('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', campaign, h.ids.caller, 'Call back', ago(5));
  next = (await h.call('GET', '/api/dialer/next', 'caller')).data;
  assert.equal(next.lead.id, campaign, 'a follow-up that is due beats a hot lead');
  assert.equal(next.why, 'Follow-up due');
});

test('the work queue splits a person\'s own leads into tabs with counts', async () => {
  await h.addUser('worker', 'telecaller');
  addLead({ owner_id: h.ids.worker, source: 'WhatsApp', created_at: ago(30) });
  addLead({ owner_id: h.ids.worker, temperature: 'Hot', first_response_at: ago(100) });
  addLead({ owner_id: h.ids.worker, temperature: 'Warm', first_response_at: ago(100) });
  addLead({ owner_id: h.ids.worker, stage: 'Booked', first_response_at: ago(100) });
  addLead({ owner_id: h.ids.tele, temperature: 'Hot' }); // someone else's
  addLead({ owner_id: h.ids.worker, source: 'Meta Ads', stage: 'Unqualified', created_at: ago(20) }); // junk, never offered by the dialer
  addLead({ owner_id: h.ids.worker, source: 'Meta Ads', do_not_contact: 1, created_at: ago(20) });

  const q = (await h.call('GET', '/api/queue', 'worker')).data;
  const count = (key: string) => q.tabs.find((t: any) => t.key === key).count;
  assert.equal(count('fresh'), 1);
  assert.equal(count('hot'), 1, 'only my own hot lead');
  assert.equal(count('warm'), 1);
  assert.equal(count('converted'), 1);
  assert.equal(q.today.fresh, 1);
  assert.equal(q.rows.length, 1, 'the fresh tab opens first');
  assert.equal((await h.call('GET', '/api/queue?tab=hot', 'worker')).data.rows[0].temperature, 'Hot');
});
