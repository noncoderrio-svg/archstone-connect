// Shared leads on the calling side: the queue, call history, recordings, other numbers, AI on calls, calling lists and the monitor.
// Ann, Bob and Cat are telecallers on the same lead; nobody but the admin may notice the others. See docs/SHARED-LEADS-SPEC.md.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-calls');
let k: SharedKit;
let recs: typeof import('../server/services/recordings.ts');
let phone: typeof import('../server/services/phoneCalls.ts');
let ai: typeof import('../server/services/callAi.ts');
const device: Record<string, number> = {};
let clock = Math.floor(Date.now() / 1000) - 5000;

const stamp = (minutes: number) => new Date(Date.now() + minutes * 60_000).toISOString().slice(0, 19).replace('T', ' ');
const get = async (path: string, who: string) => k.call('GET', `/api${path}`, who);
const send = async (method: string, path: string, who: string, body: unknown = {}) => k.call(method, `/api${path}`, who, body);
const allow = (who: string, ...actions: string[]) => { for (const a of actions) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], a); };

/** A call as this person's company phone reports it, through the real intake. */
function rings(who: string, number: string, type: 'outgoing' | 'incoming' | 'missed', seconds = type === 'missed' ? 0 : 60) {
  device[who] ??= k.db.run(`INSERT INTO call_devices(user_id, device_key, phone_uid, token_hash, token_expires_at) VALUES(?, ?, ?, ?, ?)`, k.ids[who], `d-${who}`, `p-${who}`, `t-${who}`, stamp(9999)).id;
  clock += 7;
  const out = phone.ingestCalls({ id: device[who], user_id: k.ids[who], phone_uid: `p-${who}` }, [{ started_ms: clock * 1000, type, duration_seconds: seconds, number }]);
  return out.rows[0];
}
const records = (who: string, leadId: number, phoneCallId: number | null = null) =>
  recs.saveRecording({ data: recs.sampleRecording(1), lead_id: leadId, call_id: null, user_id: k.ids[who], source: 'phone', phone_call_id: phoneCallId, duration_seconds: 60 }).id;
/** A finished AI result on a recording, made by the real job with a stand-in for the AI service. */
async function analyses(recordingId: number, qualification = 'warm') {
  const seen: any = {};
  const real = { ...ai.providers };
  ai.providers.transcribe = async () => ({ transcript: { language: 'en', english: '', segments: [{ start_seconds: 0, speaker: 'customer', text: 'secret words' }] }, provider: 'gemini', model: 'm', simulated: false });
  ai.providers.analyse = async (input) => {
    seen.project = input.project_name;
    return {
      provider: 'gemini', model: 'm', simulated: false,
      analysis: {
        summary: `Summary ${recordingId}`, requirement: '', project_discussed: '', budget: '90 lakhs', location_preference: 'Powai', unit_type: '2 BHK', purchase_timeline: '',
        interest_level: 'high', qualification, qualification_reason: '', objections: [], next_steps: [],
        follow_up: { callback_at: '', callback_text: '', whatsapp_requested: false, site_visit_requested: false, site_visit_when: '', documents_to_send: [], payment_questions: [], next_action: '' },
        suggested_tasks: [{ type: 'Call back', due_at: '2030-01-02T10:00', notes: 'as agreed' }], whatsapp_draft: { needed: true, language: 'English', body: 'Hello' },
        call_quality: { customer_spoke: true, too_short_or_unclear: false }, tags: [],
      } as any,
    };
  };
  const { config } = await import('../server/config.ts');
  const key = config.gemini.key;
  (config.gemini as any).key = 'test';
  try {
    const admin = (await import('../server/auth.ts')).userById(k.ids.admin)!;
    ai.requestJob(admin, recordingId, 'full', false);
    assert.equal(await ai.callAiTick(), true);
  } finally { (config.gemini as any).key = key; Object.assign(ai.providers, real); }
  assert.equal(k.db.get('SELECT status, error FROM call_ai WHERE recording_id = ?', recordingId).status, 'done', JSON.stringify(k.db.get('SELECT error FROM call_ai WHERE recording_id = ?', recordingId)));
  return seen;
}

before(async () => {
  k = await sharedKit(dir);
  recs = await import('../server/services/recordings.ts');
  phone = await import('../server/services/phoneCalls.ts');
  ai = await import('../server/services/callAi.ts');
  k.db.run('DELETE FROM workflow_rules');
  k.db.setSetting('call_sync_policy', { scope: 'all', auto_callback_task_on_missed: true });
  await k.switchOn();
});
beforeEach(() => {
  // Each test starts with empty queues.
  k.db.run('UPDATE calls SET pending = 0');
  k.db.run(`UPDATE leads SET deleted_at = '2026-01-01 00:00:00' WHERE deleted_at IS NULL`);
});
after(() => k.stop());

test('call history: each caller reads only their own calls, the admin reads all and can choose one person', async () => {
  const id = await k.shared(['ann', 'bob', 'cat']);
  const number = k.raw(id).phone;
  const mine = rings('bob', number, 'outgoing');
  const theirs = rings('ann', number, 'incoming');
  assert.deepEqual([mine.lead_id, theirs.lead_id], [id, id]);
  const page = (await get(`/leads/${id}/calls`, 'bob')).data;
  assert.deepEqual([page.rows.map((r: any) => r.employee.name), page.counts.total, page.counts.talk_seconds], [['bob'], 1, 60]);
  assert.deepEqual((await get(`/leads/${id}/calls?person=${k.ids.ann}`, 'bob')).data, page, 'asking for a colleague changes nothing');
  assert.deepEqual((await get(`/leads/${id}/calls`, 'cat')).data.rows, []);
  assert.deepEqual((await get(`/leads/${id}/calls`, 'admin')).data.rows.map((r: any) => r.employee.name), ['ann', 'bob']);
  assert.deepEqual((await get(`/leads/${id}/calls?person=${k.ids.bob}`, 'admin')).data.rows.map((r: any) => r.employee.name), ['bob']);
  assert.deepEqual((await get(`/leads/${id}/calls`, 'boss')).data.rows.map((r: any) => r.employee.name), ['ann'], 'a manager reads their own team');
  // One call by its id.
  allow('bob', 'recording.manage', 'calls.monitor');
  k.db.run(`UPDATE users SET data_scope = 'all' WHERE id = ?`, k.ids.bob);
  for (const who of ['bob', 'cat']) {
    const [real, none] = [await get(`/phone-calls/${theirs.id}`, who), await get('/phone-calls/999999', who)];
    assert.deepEqual([real.status, real.data], [none.status, none.data], who);
    const [note, nothing] = [await send('PATCH', `/phone-calls/${theirs.id}`, who, { note: 'x' }), await send('PATCH', '/phone-calls/999999', who, { note: 'x' })];
    assert.deepEqual([note.status, note.data], [nothing.status, nothing.data], who);
  }
  assert.equal((await send('POST', `/phone-calls/${theirs.id}/unlink`, 'bob')).status, 404);
  assert.equal((await get(`/phone-calls/${mine.id}`, 'bob')).status, 200);
  k.db.run(`UPDATE users SET data_scope = '' WHERE id = ?`, k.ids.bob);
  k.db.run('DELETE FROM user_permissions WHERE user_id = ?', k.ids.bob);
  // Work went to the right part.
  assert.ok(k.part(id, 'bob').first_response_at && k.part(id, 'ann').first_response_at);
  assert.equal(k.part(id, 'cat').first_response_at, null);
});

test('recordings: a caller plays their own without the permission, and never learns of anyone else\'s', async () => {
  const id = await k.shared(['ann', 'bob']);
  const number = k.raw(id).phone;
  const own = records('bob', id, rings('bob', number, 'outgoing').id);
  const other = records('ann', id, rings('ann', number, 'outgoing').id);
  const page = (await get(`/leads/${id}/calls`, 'bob')).data;
  assert.deepEqual([page.can.listen, page.can.download, page.rows.length, page.rows[0].recording.id, page.rows[0].recording.can_play], [true, false, 1, own, true]);
  assert.equal((await get(`/call-recordings/${own}/play`, 'bob')).status, 200);
  assert.equal((await get(`/call-recordings/${own}/play?download=1`, 'bob')).status, 403, 'playing is not downloading');
  const signed = await send('POST', `/call-recordings/${own}/signed-url`, 'bob');
  assert.equal(signed.status, 200);
  assert.equal((await fetch(k.base + signed.data.url)).status, 200);
  const same = async (method: string, path: (rec: number) => string, who: string, body?: unknown) => {
    const [a, b] = [await k.call(method, `/api${path(other)}`, who, body), await k.call(method, `/api${path(999999)}`, who, body)];
    assert.ok(a.status >= 400, `${method} ${path(other)} as ${who}`);
    assert.deepEqual([a.status, a.data], [b.status, b.data], `${method} ${path(other)} as ${who}`);
  };
  const probe = async () => {
    await same('GET', (r) => `/call-recordings/${r}/play`, 'bob');
    await same('POST', (r) => `/call-recordings/${r}/signed-url`, 'bob', {});
    await same('POST', (r) => `/call-recordings/${r}/flag`, 'bob', { reason: 'just asking' });
    await same('GET', (r) => `/call-ai/recordings/${r}`, 'bob');
    await same('GET', (r) => `/call-recordings/${r}/access`, 'bob');
    await same('DELETE', (r) => `/call-recordings/${r}`, 'bob');
  };
  await probe();
  allow('bob', 'recording.listen', 'recording.manage', 'calls.monitor', 'calls.delete');
  await probe();
  assert.equal((await send('POST', '/call-delete/recordings', 'bob', { refs: [`r${other}`], dry_run: true })).data.count, 0);
  assert.deepEqual((await get('/call-recordings', 'bob')).data.rows.map((r: any) => r.id), [own]);
  assert.equal((await get(`/call-recordings/${other}/play`, 'admin')).status, 200);
  k.db.run('DELETE FROM user_permissions WHERE user_id = ?', k.ids.bob);
  // On a lead with one owner the permission is still needed.
  const plain = k.lead({ owner_id: k.ids.bob });
  const solo = records('bob', plain);
  assert.equal((await get(`/call-recordings/${solo}/play`, 'bob')).status, 403);
  assert.equal((await get(`/leads/${plain}/calls`, 'bob')).data.can.listen, false);
  // A part that is closed keeps its own recordings.
  await send('PATCH', `/leads/${id}`, 'bob', { do_not_contact: true });
  assert.equal((await get(`/call-recordings/${own}/play`, 'bob')).status, 200);
});

test('other numbers: two people add the same one and each keeps their own', async () => {
  const id = await k.shared(['ann', 'bob', 'cat']);
  const number = '+919800011122';
  const a = await send('POST', `/leads/${id}/phones`, 'ann', { phone: number, label: 'secret wife' });
  assert.equal(a.status, 201);
  assert.deepEqual((await get(`/leads/${id}/phones`, 'bob')).data.phones, []);
  // Bob does not know the number, so his call from it waits for a person instead of turning up on the lead.
  assert.equal(rings('bob', number, 'incoming').lead_id, null);
  assert.equal(rings('ann', number, 'incoming').lead_id, id);
  const b = await send('POST', `/leads/${id}/phones`, 'bob', { phone: number, label: 'Office' });
  assert.deepEqual([b.status, b.data.matched_calls], [201, 1], 'as for a new number, counting only his own call');
  assert.equal((await send('POST', `/leads/${id}/phones`, 'bob', { phone: number })).status, 409, 'his own second try');
  const shown = (await get(`/leads/${id}/phones`, 'bob')).data.phones;
  assert.deepEqual(shown.map((p: any) => [p.phone, p.label]), [[number, 'Office']]);
  assert.ok(!/secret/.test(JSON.stringify((await get(`/leads/${id}/calls`, 'bob')).data)));
  assert.equal(rings('bob', number, 'incoming').lead_id, id);
  // Someone who never added it gets the answer of an unknown number.
  const [real, none] = [await send('DELETE', `/leads/${id}/phones/${a.data.id}`, 'cat'), await send('DELETE', `/leads/${id}/phones/999999`, 'cat')];
  assert.deepEqual([real.status, real.data], [none.status, none.data]);
  // The one who added it first takes it off: only their side goes.
  assert.equal((await send('DELETE', `/leads/${id}/phones/${a.data.id}`, 'ann')).status, 200);
  assert.deepEqual((await get(`/leads/${id}/phones`, 'ann')).data.phones, []);
  assert.deepEqual((await get(`/leads/${id}/phones`, 'bob')).data.phones, shown);
  assert.equal((await send('DELETE', `/leads/${id}/phones/${b.data.id}`, 'bob')).status, 200);
  assert.equal(k.db.get('SELECT COUNT(*) n FROM lead_phones WHERE lead_id = ?', id).n, 0);
  assert.equal(k.db.get(`SELECT COUNT(*) n FROM lead_work_owner WHERE kind = 'lead_phone' AND lead_id = ?`, id).n, 0);
  assert.deepEqual(k.db.getSetting('lead_phone_claims', {}), {});
  // From the office: everyone on the lead gets it.
  assert.equal((await send('POST', `/leads/${id}/phones`, 'admin', { phone: '+919800011133', label: 'Home' })).status, 201);
  for (const who of ['ann', 'bob', 'cat']) assert.deepEqual((await get(`/leads/${id}/phones`, who)).data.phones.map((p: any) => p.label), ['Home'], who);
});

test('the calling queue: a customer a colleague just called waits at the end, and is never hidden or refused', async () => {
  const first = await k.shared(['ann', 'bob'], { name: 'First Lead' });
  const second = await k.shared(['ann', 'bob'], { name: 'Second Lead' });
  k.db.run('UPDATE lead_members SET added_at = ? WHERE lead_id = ?', stamp(-60), first);
  k.db.run('UPDATE lead_members SET added_at = ? WHERE lead_id = ?', stamp(-30), second);
  const next = async (who: string) => (await get('/dialer/next', who)).data;
  const before = await next('bob');
  assert.deepEqual([before.lead.id, before.remaining, before.why], [first, 2, 'Fresh enquiry']);
  assert.ok(!('shared' in before.lead) && !('part_id' in before.lead) && !('given_at' in before.lead));
  assert.equal((await next('ann')).lead.id, second, 'offered to someone else a moment ago');
  assert.equal((await next('bob')).lead.id, first, 'and Bob keeps his own offer');

  await send('POST', `/leads/${first}/call`, 'ann', { disposition: 'Interested' });
  const later = await next('bob');
  assert.deepEqual([later.remaining, later.why], [2, 'Fresh enquiry'], 'the count and the reason stay');
  // The newest lead of all, but nobody else is near it: it comes first.
  const alone = k.lead({ owner_id: k.ids.bob, created_at: stamp(-1) });
  const queue = (await get('/queue?tab=fresh', 'bob')).data;
  assert.deepEqual([queue.rows.map((r: any) => r.id), queue.today.fresh], [[alone, first, second], 3]);
  assert.equal((await next('bob')).lead.id, alone);
  k.db.run(`UPDATE leads SET deleted_at = '2026-01-01 00:00:00' WHERE id = ?`, alone);
  // Only held leads are left: one is offered all the same, and calling works without a word.
  await send('POST', `/leads/${second}/call`, 'ann', { disposition: 'Interested' });
  assert.ok((await next('bob')).lead);
  assert.deepEqual((await send('POST', `/dialer/start/${first}`, 'bob')).data, { ok: true });
  assert.deepEqual([(await next('bob')).lead.id, (await next('bob')).pending], [first, true]);
  // Ann finished with both, so nothing is left for her; her calls are not Bob's.
  assert.deepEqual([(await next('ann')).lead, (await next('bob')).calls_today], [null, 0]);
  await send('POST', `/leads/${first}/call`, 'bob', { disposition: 'Interested' });
  // Taken off the lead while a result was waiting: it does not hold him up.
  k.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, pending) VALUES(?, ?, 'phone-x1', 1)`, second, k.ids.bob);
  k.db.run(`UPDATE lead_members SET status = 'removed' WHERE lead_id = ? AND user_id = ?`, second, k.ids.bob);
  assert.equal((await next('bob')).lead, null);
});

test('the daily limit and a call going on also only change the order', async () => {
  await k.switchOn({ gap_minutes: 0, daily_limit: 1 });
  const shared = await k.shared(['ann', 'bob']);
  k.db.run('UPDATE lead_members SET added_at = ? WHERE lead_id = ?', stamp(-60), shared);
  const own = k.lead({ owner_id: k.ids.bob, created_at: stamp(-5) });
  const order = async () => (await get('/queue?tab=fresh', 'bob')).data.rows.map((r: any) => r.id);
  assert.deepEqual(await order(), [shared, own]);
  rings('ann', k.raw(shared).phone, 'outgoing');
  assert.deepEqual(await order(), [own, shared]);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  assert.deepEqual(await order(), [shared, own]);
  k.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, pending) VALUES(?, ?, 'phone-x2', 1)`, shared, k.ids.ann);
  assert.deepEqual(await order(), [own, shared]);
  await k.switchOn();
});

test('a closed part cannot be dialled, in the usual words; the others can', async () => {
  const id = await k.shared(['ann', 'bob']);
  await send('PATCH', `/leads/${id}`, 'ann', { do_not_contact: true });
  const refused = await send('POST', `/dialer/start/${id}`, 'ann');
  assert.deepEqual([refused.status, refused.data.error], [422, 'This contact is marked do not contact.']);
  assert.equal((await send('POST', `/dialer/start/${id}`, 'bob')).status, 201);
  assert.equal((await send('POST', `/leads/${id}/touch`, 'bob', { channel: 'sms' })).status, 200);
  assert.ok(k.part(id, 'bob').first_response_at);
  assert.equal(k.part(id, 'ann').first_response_at, null);
});

test('warnings, live dots and tags say nothing about a colleague', async () => {
  const id = await k.shared(['ann', 'bob']);
  const { leadFlags, callWarning, flagFilter, teamTag } = await import('../server/services/leadFlags.ts');
  const { livePeople, touchPresence } = await import('../server/services/leadPresence.ts');
  const { userById } = await import('../server/auth.ts');
  const { viewLead } = await import('../server/services/sharedLeads.ts');
  const user = (who: string) => userById(k.ids[who])!;
  await send('POST', `/leads/${id}/call`, 'ann', { disposition: 'Interested', notes: 'hello' });
  await send('POST', `/leads/${id}/call`, 'bob', { disposition: 'Interested', notes: 'hello' });
  await send('POST', '/leads', 'ann', { name: 'Typed Again', phone: k.raw(id).phone });
  touchPresence(id, { id: k.ids.ann, name: 'ann' }, 'calling');
  const bob = leadFlags([id], user('bob')).get(id)!;
  assert.deepEqual([bob.callers.map((c) => c.name), bob.enquiries, teamTag(bob)], [['bob'], 1, null]);
  assert.equal(leadFlags([id], user('admin')).get(id)!.callers.length, 2);
  assert.deepEqual([livePeople([id], k.ids.bob).size, livePeople([id], k.ids.bob, user('bob')).size, livePeople([id], k.ids.admin, user('admin')).size, livePeople([id], k.ids.boss, user('boss')).size], [0, 0, 1, 1]);
  assert.deepEqual(callWarning(viewLead(user('bob'), id), user('bob')), { warning: null, recent: [], live: [], owner_name: 'bob' });
  assert.match(callWarning(viewLead(user('admin'), id), user('admin')).warning!, /ann/);
  const hits = (flag: string, who: string) => { const f = flagFilter(flag, user(who)); return k.db.all(`SELECT l.id FROM leads l WHERE l.id = ${id} AND ${f.where[0]}`, ...f.params).length; };
  assert.deepEqual([hits('callers', 'bob'), hits('callers', 'admin'), hits('repeat', 'bob'), hits('repeat', 'ann')], [0, 1, 0, 1]);
});

test('a missed call is the business of the person who was called', async () => {
  const id = await k.shared(['ann', 'bob']);
  const number = k.raw(id).phone;
  allow('bob', 'calls.monitor');
  const missed = rings('bob', number, 'missed');
  const task = k.db.get('SELECT owner_id FROM tasks WHERE lead_id = ?', id);
  assert.equal(task.owner_id, k.ids.bob, 'not the main person');
  assert.equal(k.notes('ann').filter((n) => /Missed call/.test(n.title)).length, 0);
  rings('ann', number, 'outgoing');
  const row = async (who: string) => (await get('/phone-calls', who)).data.rows.find((r: any) => r.phone_call_id === missed.id);
  assert.equal((await row('bob')).needs_callback, true, 'a colleague\'s call does not switch it off');
  assert.equal((await row('admin')).needs_callback, false);
  assert.equal((await get('/phone-calls?to_call_back=1', 'bob')).data.rows.filter((r: any) => r.phone_call_id === missed.id).length, 1);
  rings('bob', number, 'outgoing');
  assert.equal((await row('bob')).needs_callback, false);
  // Someone who is not working the lead: only the admins hear of it, and nobody gets a follow-up.
  const tasks = k.db.get('SELECT COUNT(*) n FROM tasks').n;
  rings('cat', number, 'missed');
  assert.equal(k.db.get('SELECT COUNT(*) n FROM tasks').n, tasks);
  assert.match(k.notes('admin').at(-1)!.body, /called cat/);
  k.db.run('DELETE FROM user_permissions WHERE user_id = ?', k.ids.bob);
});

test('AI on a call belongs to the person who made the call', async () => {
  const id = await k.shared(['ann', 'bob'], { name: 'Ai Lead' });
  const number = k.raw(id).phone;
  const rec = records('bob', id, rings('bob', number, 'outgoing').id);
  const bossNotes = k.notes('boss').length;
  const seen = await analyses(rec, 'hot');
  assert.equal(seen.project, k.db.get('SELECT name FROM projects WHERE id = ?', k.p2).name, 'read with Bob\'s own project');
  assert.equal(k.notes('boss').length, bossNotes, 'the manager above Ann, the main person, is not told of Bob\'s call');
  const timeline = async (who: string) => JSON.stringify((await get(`/leads/${id}`, who)).data.timeline);
  assert.match(await timeline('bob'), /AI call summary/);
  assert.doesNotMatch(await timeline('ann'), /AI call summary/);
  const job = (await get(`/call-ai/recordings/${rec}`, 'bob')).data.job;
  assert.equal(job.transcript.segments[0].text, 'secret words', 'their own, without the listen permission');
  assert.equal(job.requested_by_name, 'Administrator');
  assert.deepEqual(job.suggestions.map((s: any) => s.kind), ['task'], 'no WhatsApp message for someone without the chat');
  const suggestion = job.suggestions[0].id;
  const [real, none] = [await send('POST', `/call-ai/suggestions/${suggestion}/approve`, 'ann'), await send('POST', '/call-ai/suggestions/999999/approve', 'ann')];
  assert.deepEqual([real.status, real.data], [none.status, none.data]);
  const done = await send('POST', `/call-ai/suggestions/${suggestion}/approve`, 'bob');
  assert.equal(done.status, 201);
  assert.equal(k.db.get('SELECT owner_id FROM tasks WHERE id = ?', done.data.result_id).owner_id, k.ids.bob);
  // Apply to lead: Bob's part only.
  assert.equal((await send('POST', `/call-ai/recordings/${rec}/apply-to-lead`, 'ann')).status, 404);
  assert.equal((await send('POST', `/call-ai/recordings/${rec}/apply-to-lead`, 'bob')).status, 200);
  assert.deepEqual([k.part(id, 'bob').preferred_location, k.part(id, 'ann').preferred_location, k.raw(id).preferred_location], ['Powai', '', '']);
  // An admin edits the summary; Bob reads who it was, as on any other lead.
  const edit = await send('PATCH', `/call-ai/recordings/${rec}`, 'admin', { summary: 'Better words' });
  assert.equal(edit.status, 200);
  const mine = await get(`/leads/${id}`, 'bob');
  assert.ok(mine.data.timeline.some((r: any) => r.title === 'AI call summary edited' && r.actor === 'Administrator'));
  // A WhatsApp message suggested to the main person cannot be sent by anyone else.
  const annRec = records('ann', id, rings('ann', number, 'outgoing').id);
  await analyses(annRec);
  assert.deepEqual((await get(`/call-ai/recordings/${annRec}`, 'ann')).data.job.suggestions.map((s: any) => s.kind), ['task', 'whatsapp']);
  const message = k.db.get(`SELECT s.id FROM call_ai_suggestions s JOIN call_ai a ON a.id = s.call_ai_id WHERE a.recording_id = ? AND s.kind = 'whatsapp'`, annRec).id;
  assert.equal((await send('POST', `/call-ai/suggestions/${message}/approve`, 'bob', { body: 'Hi' })).status, 404);
  await send('PATCH', `/leads/${id}/people/${k.ids.bob}`, 'admin', { main: true });
  const late = await send('POST', `/call-ai/suggestions/${message}/approve`, 'ann', { body: 'Hi' });
  assert.deepEqual([late.status, late.data.error], [422, 'WhatsApp is not available for this lead.']);
  allow('bob', 'recording.manage');
  assert.deepEqual((await get('/call-ai/jobs', 'bob')).data.rows.map((r: any) => r.recording_id), [rec]);
  k.db.run('DELETE FROM user_permissions WHERE user_id = ?', k.ids.bob);
});

test('calling lists: a shared lead never moves with a list, and an upload names nobody', async () => {
  const list = (await send('POST', '/dialer/lists', 'admin', { name: 'Twin list', agent_ids: [k.ids.ann], rows: [{ name: 'One', phone: '9811100001' }, { name: 'Two', phone: '9811100002' }] })).data.id;
  const [one, two] = k.db.all('SELECT id FROM leads WHERE call_list_id = ? ORDER BY id', list).map((l: any) => l.id);
  await k.share(one, ['ann', 'bob']);
  const counts = async (who: string) => (await get('/dialer/lists', who)).data.lists.find((l: any) => l.id === list);
  assert.deepEqual([(await counts('admin')).total, (await counts('ann')).total, (await counts('bob')).total], [2, 2, 1]);
  const people = (await get(`/dialer/lists/${list}/people`, 'admin')).data.people;
  assert.deepEqual(people.map((p: any) => [p.name, p.uncalled]), [['ann', 1]]);
  const moved = await send('POST', `/dialer/lists/${list}/resplit`, 'admin', { from_ids: [k.ids.ann], to_ids: [k.ids.cat] });
  assert.equal(moved.data.moved, 1);
  assert.deepEqual([k.raw(one).owner_id, k.raw(two).owner_id], [k.ids.ann, k.ids.cat]);
  // Ann is taken off the list: her shared lead stays where it is.
  await send('PATCH', `/dialer/lists/${list}`, 'admin', { members: [{ user_id: k.ids.ann, active: false }, { user_id: k.ids.cat, active: true }] });
  assert.equal(k.raw(one).owner_id, k.ids.ann);
  assert.equal((await get(`/dialer/lists/${list}/setup`, 'admin')).data.members.find((m: any) => m.name === 'ann').total, 1);
  // The number turns up in a list a colleague uploads.
  allow('ann', 'lead.import');
  assert.equal((await send('POST', '/dialer/lists', 'ann', { name: 'Second list', agent_ids: [k.ids.ann], rows: [{ name: 'One', phone: '9811100001' }] })).status, 201);
  // The list is ann's own work, in her own words: she reads the line, bob reads nothing at all, not even without her name.
  const line = async (who: string) => (await get(`/leads/${one}`, who)).data.timeline.find((r: any) => /Second list/.test(r.title));
  assert.equal((await line('ann'))?.actor, 'ann');
  assert.equal(await line('bob'), undefined);
  // From the office it is a fact for everyone, and it names nobody.
  assert.equal((await send('POST', '/dialer/lists', 'admin', { name: 'Office list', agent_ids: [k.ids.cat], rows: [{ name: 'One', phone: '9811100001' }] })).status, 201);
  const row = (await get(`/leads/${one}`, 'bob')).data.timeline.find((r: any) => /Office list/.test(r.title));
  assert.ok(row && !row.actor);
  k.db.run('DELETE FROM user_permissions WHERE user_id = ?', k.ids.ann);
});

test('linking calls: a manager links only what they may see, and a colleague\'s waiting call is left alone', async () => {
  const id = await k.shared(['ann', 'bob', 'boss']);
  const number = '+919800022233';
  const mine = rings('ann', number, 'incoming');
  const theirs = rings('bob', number, 'incoming');
  allow('boss', 'recording.manage');
  const linked = await send('POST', `/phone-calls/${mine.id}/link`, 'boss', { lead_id: id, remember: true });
  assert.deepEqual([linked.status, linked.data.also_linked], [200, 0]);
  assert.equal(k.db.get('SELECT lead_id FROM phone_calls WHERE id = ?', theirs.id).lead_id, null);
  assert.equal(rings('ann', number, 'incoming').lead_id, id, 'Ann\'s next call from it is recognised');
  assert.equal(rings('bob', number, 'incoming').lead_id, null);
  assert.equal((await send('POST', `/phone-calls/${mine.id}/unlink`, 'boss')).status, 200);
  const line = (await get(`/leads/${id}`, 'ann')).data.timeline.find((r: any) => r.title === 'A call was taken off this lead');
  assert.equal(line?.actor, 'boss', 'her own manager, named as on any other lead');
  assert.ok(!(await get(`/leads/${id}`, 'bob')).data.timeline.some((r: any) => /taken off/.test(r.title)));
  k.db.run('DELETE FROM user_permissions WHERE user_id = ?', k.ids.boss);
});

test('the Trash and the old recording link follow the same rule', async () => {
  const id = await k.shared(['ann', 'bob']);
  const call = rings('ann', k.raw(id).phone, 'outgoing');
  records('ann', id, call.id);
  assert.equal((await send('POST', '/call-delete/calls', 'admin', { ids: [call.id] })).status, 200);
  allow('wide', 'calls.delete');
  assert.equal((await get('/call-trash', 'wide')).data.items.filter((i: any) => i.kind === 'call' && i.id === call.id).length, 0);
  const [real, none] = [await send('POST', '/call-trash/restore', 'wide', { items: [{ kind: 'call', id: call.id }] }), await send('POST', '/call-trash/restore', 'wide', { items: [{ kind: 'call', id: 999999 }] })];
  assert.deepEqual([real.status, real.data], [none.status, none.data]);
  assert.ok((await get('/call-trash', 'admin')).data.items.some((i: any) => i.kind === 'call' && i.id === call.id));
  const old = k.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, recording_url) VALUES(?, ?, 'office-1', 'https://example.test/a')`, id, k.ids.ann).id;
  const [a, b] = [await get(`/calls/${old}/recording`, 'bob'), await get('/calls/999999/recording', 'bob')];
  assert.deepEqual([a.status, a.data], [b.status, b.data]);
});

test('nothing a colleague does on the phone changes any calling page of anyone else', { timeout: 100_000 }, async () => {
  const viewers = ['bob', 'cm', 'wide', 'src', 'site'];
  for (const who of viewers) allow(who, 'calls.monitor', 'recording.manage', 'recording.listen', 'calls.delete', 'lead.reassign');
  const list = (await send('POST', '/dialer/lists', 'admin', { name: 'Quiet list', agent_ids: [k.ids.ann], rows: [{ name: 'Quiet Customer', phone: '9811100009' }] })).data.id;
  const id = k.db.get('SELECT id FROM leads WHERE call_list_id = ?', list).id;
  await k.share(id, ['ann', 'bob', 'cat', 'cm']);
  const number = k.raw(id).phone;
  const ownCall = rings('bob', number, 'missed');
  records('bob', id, ownCall.id);
  const pages = () => [
    `/leads/${id}/calls`, `/leads/${id}/calls?person=${k.ids.ann}`, `/leads/${id}/phones`, '/queue', '/queue?tab=followups', '/queue?tab=campaign', '/queue?tab=visits', '/dialer/next', '/dialer/lists',
    `/dialer/lists/${list}/people`, '/phone-calls', '/phone-calls?to_call_back=1', '/phone-calls?q=Quiet', `/phone-calls?project=${k.p1}`, `/phone-calls?employee=${k.ids.ann}`, '/phone-calls/queue',
    `/phone-calls/${ownCall.id}`, '/call-recordings', `/call-recordings?lead=${id}`, `/call-recordings?project=${k.p1}`, '/call-recordings?flagged=1', '/call-monitor/overview', `/call-monitor/overview?project=${k.p1}`,
    '/call-ai/jobs', '/call-trash', '/leads-duplicates', `/leads/${id}/recent-callers`, `/leads-live?ids=${id}`, '/notifications',
  ];
  // The disk, and today's AI minutes of the whole company, are not about any lead.
  let reads = 0;
  const read = async () => {
    const out = new Map<string, string>();
    for (const who of viewers) for (const page of pages()) {
      // Spread over addresses, so the per-address limit does not end the test.
      reads += 1;
      const r = await fetch(`${k.base}/api${page}`, { headers: { cookie: k.cookie(who), 'X-Forwarded-For': `10.1.${Math.floor(reads / 200)}.1` } });
      out.set(`${who} ${page}`, `${r.status} ${(await r.text()).replace(/"(disk_free_bytes|now|at|trash|trash_bytes)":[^,}]*/g, '').replace(/"usage_today":\{[^}]*\}/, '')}`);
    }
    return out;
  };
  let was = await read();
  const office = async () => JSON.stringify((await get(`/leads/${id}/calls`, 'admin')).data.counts);
  const atFirst = await office();
  assert.ok(was.get(`bob /leads/${id}/calls`)!.includes('"total":1') && was.get('bob /phone-calls')!.includes('Quiet Customer') && was.get('site /call-monitor/overview')!.startsWith('200'));
  let rec = 0;
  const steps: [string, () => unknown][] = [
    ['calls out', () => rings('ann', number, 'outgoing')],
    ['a missed call', () => rings('cat', number, 'missed')],
    ['a recording', () => { rec = records('ann', id, rings('ann', number, 'incoming').id); }],
    ['a flag', async () => assert.equal((await send('POST', `/call-recordings/${rec}/flag`, 'admin', { reason: 'secret reason' })).status, 200)],
    ['AI', () => analyses(rec, 'hot')],
    ['another number', () => send('POST', `/leads/${id}/phones`, 'ann', { phone: '+919800044455', label: 'secret' })],
    ['a call result', () => send('POST', `/leads/${id}/call`, 'ann', { disposition: 'Interested', notes: 'secret' })],
    ['a call going on', () => send('POST', `/dialer/start/${id}`, 'cat')],
    ['a deleted recording', () => send('DELETE', `/call-recordings/${rec}`, 'admin')],
    ['do not contact', () => send('PATCH', `/leads/${id}`, 'ann', { do_not_contact: true })],
  ];
  const leaks: string[] = [];
  for (const [name, act] of steps) {
    await act();
    const now = await read();
    for (const [page, body] of now) {
      if (body !== was.get(page)) leaks.push(`${name}: ${page}`);
      if (/secret/.test(body)) leaks.push(`${name}: ${page} holds a colleague's words`);
    }
    was = now;
  }
  assert.deepEqual(leaks, []);
  assert.notEqual(await office(), atFirst, 'the admin did see it all happen');
});
