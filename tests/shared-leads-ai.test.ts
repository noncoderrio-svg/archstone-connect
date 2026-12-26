// Shared leads in WhatsApp, broadcasts, the assistant and the Claude connector's tools: the chat belongs to the main person,
// nobody else is told, and every look-up and change stays inside the asker's own part.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-ai');
let k: SharedKit;
let wa: typeof import('../server/services/whatsapp.ts');
let tools: typeof import('../server/services/aiExec/tools.ts');
let auth: typeof import('../server/auth.ts');
let shared: typeof import('../server/services/sharedLeads.ts');
let staff: typeof import('../server/services/staffMessages.ts');
let template = 0;
let phoneNo = 0;

const NO_CHAT = 'WhatsApp is not available for this lead.';
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const user = (who: string) => auth.userById(k.ids[who])!;
const sql = (text: string, ...p: unknown[]) => k.db.run(text, ...p).id as number;
const tool = (who: string, name: string, args: Record<string, unknown> = {}): any => { const t: any = tools.toolByName(name)!; return t.run(user(who), t.args.parse(args)); };
const prepare = (who: string, name: string, args: Record<string, unknown>): any => { const t: any = tools.toolByName(name)!; return t.prepare(user(who), t.args.parse(args), { settings: { high_risk_records: 50 } }); };
const inbox = async (who: string, query = '') => (await k.call('GET', `/api/inbox${query}`, who)).data.conversations as any[];
const open = async (who: string, id: number) => (await k.call('GET', `/api/inbox/${id}`, who)).data;
const says = (id: number, body: string, numberId?: number) => wa.receiveInbound({ phone: k.raw(id).phone, body, simulated: true, numberId });
const messages = (id: number) => k.db.all('SELECT * FROM wa_messages WHERE lead_id = ? ORDER BY id', id);
const number = (who: string | null, label: string) => sql(`INSERT INTO wa_numbers(label, display_number, phone_number_id, user_id) VALUES(?, ?, ?, ?)`, label, `+91700000${++phoneNo}`, `demo-${label}`, who ? k.ids[who] : null);
const visit = (id: number, who: string, project: number) => sql(`INSERT INTO site_visits(lead_id, project_id, host_id, scheduled_at, otp, created_by) VALUES(?, ?, ?, ?, '1', ?)`, id, project, k.ids[who], at(0), k.ids[who]);

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn();
  k.db.run('DELETE FROM workflow_rules');
  k.db.run('UPDATE automations SET enabled = 0');
  wa = await import('../server/services/whatsapp.ts');
  tools = await import('../server/services/aiExec/tools.ts');
  auth = await import('../server/auth.ts');
  shared = await import('../server/services/sharedLeads.ts');
  staff = await import('../server/services/staffMessages.ts');
  template = sql(`INSERT INTO wa_templates(name, category, language, body, status) VALUES('own_part', 'UTILITY', 'en', 'Hi {{name}}, {{agent}} for {{project}}.', 'approved')`);
  for (const who of ['bob', 'boss', 'cm', 'src', 'site']) for (const action of ['whatsapp.monitor', 'reports.view', 'campaign.create']) {
    k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], action);
  }
});
/** Demo messages turn "delivered" and "read" by themselves for a few seconds after they are sent. */
const settled = () => new Promise((done) => { setTimeout(done, 4000); });
after(async () => { await settled(); k.stop(); });

test('the chat belongs to the main person and the admin; nobody else sees it or can send in it', async () => {
  const id = await k.shared(['ann', 'bob']);
  const told = k.notes('bob').length;
  await says(id, 'What is the price?');
  assert.equal(k.notes('ann').at(-1)!.title, 'New WhatsApp message');
  assert.equal(k.notes('bob').length, told);
  for (const who of ['ann', 'boss', 'admin']) {
    assert.ok((await inbox(who)).some((c) => c.id === id && c.last_body === 'What is the price?'), who);
    assert.equal((await open(who, id)).messages.length, 1, who);
  }
  assert.ok(!(await inbox('bob')).some((c) => c.id === id));
  const page = await k.call('GET', `/api/inbox/${id}`, 'bob');
  assert.deepEqual([page.status, page.data.messages, page.data.window_open, page.data.blockers, page.data.lead.owner_id], [200, [], false, [NO_CHAT], k.ids.bob]);
  k.db.run('UPDATE projects SET brochure_url = ?', 'https://files.test/b.pdf');
  const media = sql(`INSERT INTO media_assets(token, title, kind, filename, mime, size, storage_name) VALUES('t', 'Plan', 'image', 'p.png', 'image/png', 5, 's')`);
  for (const [path, body] of [['text', { body: 'hello' }], ['template', { template_id: template }], ['brochure', {}], ['media', { media_id: media }]] as const) {
    const r = await k.call('POST', `/api/inbox/${id}/${path}`, 'bob', body);
    assert.deepEqual([r.status, r.data.error], [422, NO_CHAT], path);
    assert.equal((await k.call('POST', `/api/inbox/${id}/${path}`, 'ann', body)).status, 201, path);
  }
  // A route that forgets the check still sends nothing.
  await assert.rejects(wa.sendText(shared.viewLead(user('bob'), id), 'hello', k.ids.bob), { message: NO_CHAT });
  assert.equal(shared.viewLead(user('bob'), id).first_response_at, null);
  assert.ok(k.part(id, 'ann').first_response_at);
  assert.ok(!tool('bob', 'get_lead_history', { lead_id: id }).activities.some((a: any) => a.type === 'whatsapp'));
  assert.ok(tool('ann', 'get_lead_history', { lead_id: id }).activities.some((a: any) => a.type === 'whatsapp'));
});

test('a reply from an admin shows their name to the main person, and a colleague of before is not named', async () => {
  const id = await k.shared(['bob', 'cat']);
  await says(id, 'Hello');
  assert.equal((await k.call('POST', `/api/inbox/${id}/text`, 'admin', { body: 'From us' })).status, 201);
  await k.call('PATCH', `/api/leads/${id}/people/${k.ids.cat}`, 'admin', { main: true });
  assert.equal((await k.call('POST', `/api/inbox/${id}/text`, 'cat', { body: 'Cat here' })).status, 201);
  assert.deepEqual((await open('cat', id)).messages.map((m: any) => m.sender), [null, 'Administrator', 'cat']);
  assert.deepEqual((await open('bob', id)).messages, []);
  assert.deepEqual((await open('admin', id)).messages.map((m: any) => m.sender)[2], 'cat');
});

test('a manager with their own part reads the chat of someone under them, without taking the unread count', async () => {
  const id = await k.shared(['ann', 'boss', 'bob']);
  await says(id, 'Hello');
  assert.equal((await open('boss', id)).messages.length, 1);
  assert.equal(k.raw(id).unread_count, 1);
  const list = (await k.call('GET', '/api/conversations', 'boss')).data.conversations.find((c: any) => c.lead_id === id);
  assert.equal(list.owner_name, 'ann');
  assert.equal((await open('ann', id)).messages.length, 1);
  assert.equal(k.raw(id).unread_count, 0);
});

test('an automatic message about another person\'s visit has their name and project, and stays out of the main person\'s chat', async () => {
  const id = await k.shared(['ann', 'bob']);
  await says(id, 'Hello');
  k.db.run(`UPDATE automations SET enabled = 1, template_id = ? WHERE key = 'visit_confirm'`, template);
  const annsNumber = number('ann', 'Ann phone');
  k.db.run('UPDATE leads SET wa_number_id = ? WHERE id = ?', annsNumber, id);
  const was = k.raw(id);
  const [chat, line, view] = [await open('ann', id), await inbox('ann'), tool('ann', 'get_lead_history', { lead_id: id })];
  assert.equal(await wa.sendAutomation('visit_confirm', shared.partLead(id, k.ids.bob)), true);
  const sent = messages(id).at(-1);
  const project = k.db.get('SELECT name FROM projects WHERE id = ?', k.p2).name;
  assert.ok(sent.body.includes('bob') && sent.body.includes(project), sent.body);
  assert.notEqual(sent.number_id, annsNumber);
  assert.deepEqual([k.raw(id).last_message_at, k.raw(id).wa_number_id], [was.last_message_at, annsNumber]);
  assert.deepEqual([await open('ann', id), await inbox('ann'), tool('ann', 'get_lead_history', { lead_id: id })], [chat, line, view]);
  assert.ok(tool('bob', 'get_lead_history', { lead_id: id }).activities.some((a: any) => a.title.includes('own_part')));
  assert.equal((await open('admin', id)).messages.at(-1).body, sent.body);
  // The main person's own visit message is part of their chat. A closed part gets none.
  assert.equal(await wa.sendAutomation('visit_confirm', shared.partLead(id, k.ids.ann)), true);
  assert.ok((await open('ann', id)).messages.at(-1).body.includes('ann'));
  shared.closePart(id, k.ids.bob, 'admin', k.ids.admin);
  assert.equal(await wa.sendAutomation('visit_confirm', shared.partLead(id, k.ids.bob)), false);
  k.db.run('UPDATE automations SET enabled = 0');
  k.db.run('DELETE FROM wa_numbers');
});

test('a message on someone else\'s number is kept for the admins only; STOP there still stops the whole customer', async () => {
  const id = await k.shared(['ann', 'bob']);
  await says(id, 'Hello');
  const bobs = number('bob', 'Bob phone');
  const [ann, bob, admin] = ['ann', 'bob', 'admin'].map((w) => k.notes(w).length);
  const chat = await open('ann', id);
  const was = k.raw(id);
  await says(id, 'secret to Bob', bobs);
  wa.receivePhoneEcho({ type: 'text', to: was.phone.slice(1), id: 'echo-1', text: { body: 'secret from Bob' } }, { id: bobs, user_id: k.ids.bob });
  const now = k.raw(id);
  for (const c of ['unread_count', 'last_message_at', 'last_inbound_at', 'wa_number_id', 'bot_state', 'sentiment']) assert.equal(now[c], was[c], c);
  assert.deepEqual([k.notes('ann').length, k.notes('bob').length, k.notes('admin').length], [ann, bob, admin + 1]);
  assert.deepEqual(await open('ann', id), chat);
  assert.deepEqual((await open('bob', id)).messages, []);
  assert.equal((await open('admin', id)).messages.length, 3);
  await says(id, 'STOP', bobs);
  assert.ok(k.raw(id).wa_opted_out_at);
  assert.equal((await k.call('POST', `/api/inbox/${id}/template`, 'ann', { template_id: template })).status, 422);
  k.db.run('DELETE FROM wa_numbers');
});

test('after the main person changes, the old one\'s number is neither shown nor used', async () => {
  const id = await k.shared(['ann', 'bob']);
  const anns = number('ann', 'Ann phone');
  await says(id, 'Hello Ann', anns);
  await k.call('PATCH', `/api/leads/${id}/people/${k.ids.bob}`, 'admin', { main: true });
  assert.ok(!JSON.stringify(await inbox('bob')).includes('Ann phone'));
  assert.deepEqual((await open('bob', id)).messages, []);
  assert.equal((await k.call('POST', `/api/inbox/${id}/template`, 'bob', { template_id: template })).status, 201);
  assert.equal((await open('bob', id)).messages.length, 1, 'their own message is in their chat');
  assert.equal(messages(id).at(-1).number_id, null);
  // Also after the number itself is removed.
  k.db.run('DELETE FROM wa_numbers');
  assert.equal((await open('bob', id)).messages.length, 1);
});

test('while the main person\'s part is closed, the admins hear about new messages', async () => {
  const id = await k.shared(['ann', 'bob']);
  await k.call('PATCH', `/api/leads/${id}`, 'ann', { do_not_contact: true });
  const [ann, bob, admin] = ['ann', 'bob', 'admin'].map((w) => k.notes(w).length);
  await says(id, 'Hello');
  assert.deepEqual([k.notes('ann').length, k.notes('bob').length, k.notes('admin').length], [ann, bob, admin + 1]);
  assert.equal((await k.call('POST', `/api/inbox/${id}/text`, 'ann', { body: 'Hi' })).status, 422);
  // Nobody else is stopped by it, and only "Stop everyone" holds the office back.
  assert.equal((await k.call('POST', `/api/inbox/${id}/text`, 'admin', { body: 'Hi' })).status, 201);
  assert.equal(k.part(id, 'bob').status, 'active');
});

test('the bot writes to the lead and the main person\'s part, and never moves a shared lead', async () => {
  const id = await k.shared(['ann', 'bob']);
  k.db.run(`UPDATE automations SET enabled = 1 WHERE key = 'chatbot'`);
  k.db.run(`UPDATE users SET languages = 'en' WHERE id = ?`, k.ids.ann);
  k.db.run(`UPDATE users SET languages = 'hi' WHERE id = ?`, k.ids.cat);
  k.db.run(`UPDATE leads SET bot_state = 'language' WHERE id = ?`, id);
  const bob = { ...k.part(id, 'bob') };
  for (const text of ['2', '1', '1', '1', '1', '1', '1']) await says(id, text);
  assert.equal(k.raw(id).language, 'hi');
  assert.equal(k.raw(id).owner_id, k.ids.ann);
  const lead = k.raw(id);
  const ann = k.part(id, 'ann');
  assert.ok(lead.configuration || lead.timeline || lead.budget_lakhs, 'the bot saved something');
  for (const c of ['project_id', 'configuration', 'timeline', 'budget_lakhs']) assert.equal(ann[c], lead[c], c);
  assert.deepEqual({ ...k.part(id, 'bob') }, bob);
  k.db.run('UPDATE automations SET enabled = 0');
  k.db.run(`UPDATE users SET languages = ''`);
});

test('a broadcast reaches a shared lead only from the main person or an admin, by the creator\'s own values', async () => {
  const id = await k.shared(['ann', 'bob'], { wa_opt_in: 1 });
  k.db.run(`UPDATE leads SET created_at = '2026-01-01 00:00:00' WHERE id = ?`, id);
  await k.call('POST', `/api/leads/${id}/labels`, 'ann', { labels: ['Investor'] });
  const matched = (who: string, segment: any) => wa.segmentLeads(segment, k.ids[who]).map((l) => l.id);
  assert.ok(matched('ann', { labels: ['Investor'] }).includes(id) && matched('admin', { labels: ['Investor'] }).includes(id));
  assert.ok(!matched('bob', {}).includes(id) && !matched('cm', {}).includes(id) && !matched('site', {}).includes(id));
  assert.ok(!wa.segmentLeads({}, null).some((l) => l.id === id));
  const before = (await k.call('POST', '/api/campaigns/preview', 'bob', { segment: { labels: ['Investor'] } })).data;
  assert.equal(before.matched, 0);
  const c = sql(`INSERT INTO wa_campaigns(name, template_id, segment, status, created_by) VALUES('Mine', ?, '{"labels":["Investor"]}', 'approved', ?)`, template, k.ids.ann);
  assert.equal(wa.queueCampaign(c), 1);
  shared.closePart(id, k.ids.ann, 'do_not_contact', k.ids.ann);
  await wa.processQueue();
  assert.equal(messages(id).at(-1).status, 'failed', 'her part closed after it was queued');
  const o = sql(`INSERT INTO wa_campaigns(name, template_id, segment, status, created_by) VALUES('Office', ?, '{"labels":["Investor"]}', 'approved', ?)`, template, k.ids.admin);
  assert.equal(wa.queueCampaign(o), 1);
  assert.ok(messages(id).at(-1).body.includes('ann'));
  await wa.processQueue();
  assert.equal(messages(id).at(-1).status, 'sent');
});

test('an AI prompt holds only the asker\'s own notes, activity and chat', async () => {
  const { config } = await import('../server/config.ts');
  const { askAssistant, draftReply, summarize } = await import('../server/services/ai.ts');
  const id = await k.shared(['ann', 'bob']);
  await says(id, 'secret message');
  await k.call('POST', `/api/leads/${id}/note`, 'ann', { body: 'secret note' });
  await k.call('PATCH', `/api/leads/${id}`, 'ann', { notes: 'secret notes', budget_lakhs: 777 });
  await k.call('POST', `/api/leads/${id}/note`, 'bob', { body: 'words of bob' });
  const saved = { key: config.gemini.key, claude: config.anthropic.key, fetch: globalThis.fetch };
  const prompts: string[] = [];
  config.gemini.key = 'test-key';
  config.anthropic.key = '';
  globalThis.fetch = (async (input: any, init: any) => {
    if (!String(input?.url ?? input).includes('googleapis.com')) return saved.fetch(input, init);
    prompts.push(String(init.body));
    return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: 'ok' }] } }] }), { status: 200 });
  }) as typeof fetch;
  const last = () => prompts.at(-1)!;
  try {
    for (const path of ['draft', 'summary']) {
      assert.equal((await k.call('POST', `/api/leads/${id}/ai/${path}`, 'bob', { language: 'English' })).status, 200);
      assert.ok(!/secret|777/.test(last()) && last().includes('words of bob'), path);
    }
    assert.equal((await k.call('POST', '/api/ai/assistant', 'bob', { question: 'What next?', lead_id: id })).status, 200);
    assert.ok(!/secret|777/.test(last()) && last().includes('words of bob'));
    await summarize(shared.viewLead(user('ann'), id), user('ann'));
    assert.ok(last().includes('secret message') && last().includes('secret note') && !last().includes('words of bob'));
    // Without a viewer nothing of the timeline or the chat goes in.
    for (const ask of [() => summarize(k.raw(id)), () => draftReply(k.raw(id), 'English'), () => askAssistant({}, k.raw(id), 'Hi', [])]) {
      await ask();
      assert.ok(!/secret (note |message)|words of bob/.test(last()));
    }
  } finally {
    config.gemini.key = saved.key;
    config.anthropic.key = saved.claude;
    globalThis.fetch = saved.fetch;
  }
});

test('changes through the assistant go to the asker\'s part; an admin is sent to the lead page', async () => {
  const id = await k.shared(['ann', 'bob']);
  await k.call('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(2) });
  const due = new Date(Date.parse(`${at(2).replace(' ', 'T')}Z`) + 330 * 60000).toISOString().slice(0, 16).replace('T', ' ');
  assert.equal(prepare('bob', 'create_followup', { lead_id: id, type: 'Call back', due_at: due }).noop, undefined, 'a colleague\'s follow-up is not mentioned');
  assert.ok(prepare('ann', 'create_followup', { lead_id: id, type: 'Call back', due_at: due }).noop);
  const card = prepare('bob', 'update_lead_stage', { lead_id: id, stage: 'Qualified' });
  assert.deepEqual([card.records[0].from, card.records[0].to], ['Not Contacted', 'Qualified']);
  const t: any = tools.toolByName('update_lead_stage');
  t.commit({ user: user('bob'), via: 'ai' }, { lead_id: id, stage: 'Qualified' }, card, {});
  assert.deepEqual([k.part(id, 'bob').stage, k.part(id, 'ann').stage], ['Qualified', 'Not Contacted']);
  for (const [name, args] of [
    ['create_followup', { type: 'Call back', due_at: due }], ['update_lead_stage', { stage: 'Qualified' }], ['update_lead_temperature', { temperature: 'Warm' }],
  ] as const) assert.throws(() => prepare('admin', name, { lead_id: id, ...args }), { message: 'This lead is shared. Open it and choose whose part to change.' }, name);
  assert.throws(() => prepare('admin', 'assign_leads', { lead_ids: [id], to_user_id: k.ids.cat }), /Open the lead to change its people\./);
  await k.call('PATCH', `/api/leads/${id}`, 'bob', { do_not_contact: true });
  assert.ok(prepare('bob', 'create_followup', { lead_id: id, type: 'Call back', due_at: due }).summary, 'as on any other lead they marked themselves');
  assert.ok(prepare('ann', 'update_lead_stage', { lead_id: id, stage: 'Contacted' }).summary, 'nobody else is stopped');
});

test('a staff note never tells the sender who else works a lead', async () => {
  const id = await k.shared(['ann', 'bob', 'cm']);
  const plan = (from: string, to: string) => staff.planStaffMessage({ user: user(from) } as any, { to: [k.ids[to]], text: 'About this lead', leadId: id });
  assert.equal(plan('ann', 'boss').link, `/leads/${id}`);
  // cm is made bob's manager but sees only their own work: they can open the lead because of their own part.
  k.db.run(`UPDATE users SET manager_id = ? WHERE id = ?`, k.ids.cm, k.ids.bob);
  k.db.run(`UPDATE users SET data_scope = 'own' WHERE id = ?`, k.ids.cm);
  assert.deepEqual([plan('bob', 'cm').link, plan('bob', 'cm').link_dropped], ['', true]);
  k.db.run(`UPDATE users SET manager_id = NULL WHERE id = ?`, k.ids.bob);
  k.db.run(`UPDATE users SET data_scope = '' WHERE id = ?`, k.ids.cm);
});

test('numbers per person: a shared lead counts once for each, a visit for who booked it, a booking for who asked', async () => {
  const score = (who: string, name: string) => tool(who, 'telecaller_scorecard', {}).people.rows.find((r: any) => r.name === name);
  const daily = () => tool('admin', 'crm_daily_update', {});
  const was = { ann: score('admin', 'ann'), bob: score('admin', 'bob'), day: daily() };
  const id = await k.shared(['ann', 'bob']);
  visit(id, 'bob', k.p2);
  k.db.run(`UPDATE site_visits SET status = 'Completed' WHERE lead_id = ?`, id);
  const unit = sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'Z', 1, '1', 9)`, k.p2);
  const booking = sql(`INSERT INTO bookings(lead_id, unit_id, amount_lakhs) VALUES(?, ?, 9)`, id, unit);
  shared.tagWork('booking', booking, k.ids.bob, id);
  const now = { ann: score('admin', 'ann'), bob: score('admin', 'bob'), day: daily() };
  const more = (who: 'ann' | 'bob', f: string) => now[who][f] - was[who][f];
  assert.deepEqual([more('ann', 'leads_owned'), more('bob', 'leads_owned'), more('ann', 'new_leads'), more('bob', 'new_leads')], [1, 1, 1, 1]);
  assert.deepEqual([more('ann', 'site_visits_done'), more('bob', 'site_visits_done'), more('ann', 'bookings'), more('bob', 'bookings')], [0, 1, 0, 1]);
  assert.equal(now.day.totals.new_leads - was.day.totals.new_leads, 1, 'one customer, one lead');
  assert.equal(score('boss', 'ann').site_visits_done, was.ann.site_visits_done);
  // Per project the person's own project counts: the lead is on p1, bob works it for p2.
  const p2 = tool('admin', 'telecaller_scorecard', { project_id: k.p2 }).people.rows.find((r: any) => r.name === 'bob');
  assert.ok(p2.leads_owned >= 1 && p2.site_visits_done >= 1 && p2.bookings >= 1);
  assert.ok(tool('admin', 'funnel', { by: 'owner' }).groups.rows.find((g: any) => g.owner === 'bob').reached.site_visit_done >= 1);
  k.db.run('DELETE FROM bookings WHERE id = ?', booking);
  shared.untagWork('booking', booking);
});

// ---------- The twin check for these files ----------
const VIEWERS = ['bob', 'cm', 'wide', 'src', 'site', 'pay'];
const LOOKUPS: [string, Record<string, unknown>][] = [
  ['search_leads', { kind: 'all', limit: 25 }], ['search_leads', { kind: 'all', follow_up: 'overdue' }], ['search_leads', { kind: 'all', stage: 'Working Deal' }],
  ['get_hot_leads', {}], ['get_followups', { view: 'upcoming' }], ['get_site_visits', {}], ['get_bookings', {}], ['list_call_lists', {}],
  ['crm_daily_update', {}], ['telecaller_scorecard', {}], ['speed_to_lead', {}], ['paid_leads_not_called', { hours: 1 }], ['campaign_results', {}], ['campaign_cost', {}],
  ['funnel', { by: 'owner' }], ['lost_reasons', {}], ['period_compare', {}], ['duplicates_overview', {}],
];
/** Fields that only tell the time, and flats, which are company totals. */
const CLOCK = new Set(['minutes_waiting', 'hours_waiting', 'flats']);
const still = (v: any) => JSON.stringify(v, (key, x) => (CLOCK.has(key) ? undefined : x));

/** Many reads: spread over addresses, so the per-address limit does not answer instead of the page. */
let reads = 0;
async function read(page: string, who: string) {
  reads += 1;
  const r = await fetch(`${k.base}/api${page}`, { headers: { cookie: k.cookie(who), 'X-Forwarded-For': `10.1.${Math.floor(reads / 100) % 250}.1` } });
  return { status: r.status, data: await r.json() as any };
}

async function everything(id: number) {
  const out: Record<string, string> = {};
  for (const who of VIEWERS) {
    const look = (name: string, args: Record<string, unknown>) => { try { return tool(who, name, args); } catch (e: any) { return [e.status, e.message]; } };
    for (const [name, args] of [...LOOKUPS, ['get_lead_details', { lead_id: id }], ['get_lead_history', { lead_id: id }], ['search_leads', { owner_id: k.ids.ann, kind: 'all' }]] as typeof LOOKUPS) {
      out[`${who} ${name} ${JSON.stringify(args)}`] = still(look(name, args));
    }
    for (const page of ['/inbox', '/inbox?awaiting=1', `/inbox/${id}`, '/conversations', `/conversations?staff=${k.ids.ann}`, '/conversations?q=secret', `/conversations/${id}`, '/campaigns']) {
      const r = await read(page, who);
      assert.notEqual(r.status, 429);
      out[`${who} ${page}`] = `${r.status} ${still(r.data)}`;
    }
    const monitor = await read('/monitor', who);
    out[`${who} /monitor`] = still(monitor.data.feed ?? monitor.status);
    out[`${who} notifications`] = still(k.notes(who));
  }
  return out;
}

test('nothing a colleague does, or the customer with them, changes a look-up, an inbox or a monitor page', { timeout: 300_000 }, async () => {
  const id = await k.shared(['ann', 'bob', 'cat', 'cm'], { name: 'Twin Person', source: 'Meta Ads', temperature: 'Warm' });
  await k.call('POST', `/api/leads/${id}/note`, 'bob', { body: 'words of bob' });
  const cats = number('cat', 'Cat phone');
  await settled();
  let was = await everything(id);
  assert.ok(was[`bob get_lead_history ${JSON.stringify({ lead_id: id })}`].includes('words of bob'));
  assert.ok(was[`bob ${LOOKUPS[0][0]} ${JSON.stringify(LOOKUPS[0][1])}`].includes('Twin Person'));
  const steps: [string, () => unknown][] = [
    ['the customer writes', () => says(id, 'secret question')],
    ['the main person answers', () => k.call('POST', `/api/inbox/${id}/text`, 'ann', { body: 'secret answer' })],
    ['the customer writes to a colleague\'s number', () => says(id, 'secret to cat', cats)],
    ['a colleague sends from their phone', () => wa.receivePhoneEcho({ type: 'text', to: k.raw(id).phone.slice(1), id: 'echo-2', text: { body: 'secret echo' } }, { id: cats, user_id: k.ids.cat })],
    ['note, stage, call result', async () => {
      await k.call('POST', `/api/leads/${id}/note`, 'ann', { body: 'secret note' });
      await k.call('POST', `/api/leads/${id}/stage`, 'ann', { stage: 'Working Deal' });
      await k.call('POST', `/api/leads/${id}/call`, 'cat', { disposition: 'Interested', notes: 'secret call' });
    }],
    ['follow-ups', async () => {
      await k.call('POST', `/api/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
      sql('INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, ?, ?)', id, k.ids.cat, 'Call back', at(-1));
    }],
    ['a call', () => sql(`INSERT INTO calls(lead_id, user_id, provider_id, status, duration_seconds, simulated) VALUES(?, ?, 'x1', 'completed', 60, 0)`, id, k.ids.ann)],
    ['a visit and its message', async () => {
      visit(id, 'cat', k.p3);
      k.db.run(`UPDATE site_visits SET status = 'Completed' WHERE lead_id = ?`, id);
      k.db.run(`UPDATE automations SET enabled = 1, template_id = ? WHERE key = 'visit_confirm'`, template);
      await wa.sendAutomation('visit_confirm', shared.partLead(id, k.ids.cat));
    }],
    ['a new main person', () => k.call('PATCH', `/api/leads/${id}/people/${k.ids.cat}`, 'admin', { main: true })],
    ['lost and do not contact', async () => {
      await k.call('POST', `/api/leads/${id}/stage`, 'ann', { stage: 'Lost', lost_reason: 'Other' });
      await k.call('PATCH', `/api/leads/${id}`, 'cat', { do_not_contact: true });
    }],
  ];
  const leaks: string[] = [];
  for (const [name, act] of steps) {
    await act();
    const now = await everything(id);
    for (const [page, body] of Object.entries(now)) {
      if (body !== was[page]) leaks.push(`${name}: ${page}`);
      if (/secret/.test(body) && !page.includes('secret')) leaks.push(`${name}: ${page} holds a colleague's words`);
    }
    was = now;
  }
  assert.deepEqual(leaks, []);
});

test('with the switch off, a lead already shared stays private, and a lead with one owner works as before', async () => {
  const id = await k.shared(['ann', 'bob']);
  await k.switchOff();
  await says(id, 'Hello');
  assert.deepEqual((await open('bob', id)).blockers, [NO_CHAT]);
  const one = k.lead({ owner_id: k.ids.bob, project_id: k.p2 });
  await says(one, 'Hello there');
  assert.equal(k.notes('bob').at(-1)!.title, 'New WhatsApp message');
  assert.equal((await k.call('POST', `/api/inbox/${one}/text`, 'bob', { body: 'Hi' })).status, 201);
  assert.deepEqual((await open('bob', one)).messages.map((m: any) => m.sender), [null, 'bob']);
  assert.equal(k.db.get('SELECT COUNT(*) n FROM lead_work_owner WHERE lead_id = ?', one).n, 0);
  await k.switchOn();
});
