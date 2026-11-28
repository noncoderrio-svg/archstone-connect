// AI on call recordings: honest "not set up" answers, a strict shape for what the AI returns,
// who may start it and read it, limits, retries, and that nothing is created or sent until a
// person approves. Every request to an AI service is answered by this file. Nothing leaves the machine.
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('callai');
Object.assign(process.env, { ANTHROPIC_API_KEY: '' });

let h: Harness;
let ai: typeof import('../server/services/callAi.ts');
let rec: typeof import('../server/services/recordings.ts');
let config: any;

const lead: Record<string, number> = {};
let deviceId = 0;
let startedS = 1_700_000_000;

// ---------- The stand-in for Google's service ----------
type Handler = (url: string, init: any) => Response | Promise<Response>;
const realFetch = globalThis.fetch;
let gemini: Handler | null = null;
let claude: Handler | null = null;
const sent: { url: string; init: any; body: any }[] = [];
const text = (o: unknown) => Response.json({ candidates: [{ content: { parts: [{ text: typeof o === 'string' ? o : JSON.stringify(o) }] }, finishReason: 'STOP' }] });
const isTranscription = (body: any) => Boolean(body?.contents?.[0]?.parts?.some((p: any) => p.inlineData || p.fileData));

const goodTranscript = () => ({
  language: 'mixed',
  segments: [
    { start_seconds: 0, speaker: 'agent', text: 'Namaste, Archstone se bol raha hoon.' },
    { start_seconds: 5, speaker: 'customer', text: 'Haan, 2 BHK ka price thoda zyada lag raha hai.' },
  ],
  english: 'Agent: Hello, I am calling from Archstone. Customer: Yes, the 2 BHK price feels a bit high.',
});
const goodAnalysis = (extra: Record<string, unknown> = {}) => ({
  summary: 'The customer wants a 2 BHK in Wakad and asked for the price sheet on WhatsApp.',
  requirement: '2 BHK for own use', project_discussed: 'Skyline', budget: 'About 85 lakhs', location_preference: 'Wakad', unit_type: '2 BHK', purchase_timeline: 'Within 3 months',
  interest_level: 'high', qualification: 'hot', qualification_reason: 'Asked for a site visit this week.',
  objections: [
    { type: 'price_too_high', detail: 'Feels the price is above budget.', quote: 'The 2 BHK price feels a bit high.' },
    { type: 'loan_issue', detail: 'Not sure the loan will be approved.', quote: '' },
    { type: 'price_too_high', detail: 'Asked for a discount.', quote: '' },
  ],
  next_steps: ['Send the price sheet'],
  follow_up: {
    callback_at: '2026-12-01T17:00', callback_text: 'Tomorrow at 5', whatsapp_requested: true, site_visit_requested: true, site_visit_when: 'Saturday',
    documents_to_send: ['Price sheet'], payment_questions: [], next_action: 'Call back tomorrow at 5',
  },
  suggested_tasks: [
    { type: 'Call back', due_at: '2026-12-01T17:00', notes: 'Customer asked for a call at 5 pm.' },
    { type: 'Send documents', due_at: '', notes: 'Send the price sheet.' },
  ],
  whatsapp_draft: { needed: true, language: 'English', body: 'Hello, thank you for your time today. Sharing the details we discussed.' },
  call_quality: { customer_spoke: true, too_short_or_unclear: false },
  tags: ['2bhk'],
  ...extra,
});
/** Google answering both steps properly: the transcript for a request with audio, the form for one without. */
const working = (analysis: unknown = goodAnalysis(), transcript: unknown = goodTranscript()): Handler =>
  (_url, init) => (isTranscription(JSON.parse(init.body)) ? text(transcript) : text(analysis));

// ---------- Helpers ----------
const web = (method: string, path: string, who: string, body?: unknown) => h.call(method, `/api${path}`, who, body);
const allow = async (who: string, actions: string[], deny: string[] = [], scope = '') =>
  assert.equal((await web('PUT', `/users/${h.ids[who]}/permissions`, 'admin', { allow: actions, deny, data_scope: scope })).status, 200);
const settings = async (patch: Record<string, unknown>) => assert.equal((await web('PUT', '/call-ai/settings', 'admin', patch)).status, 200);
const job = (recordingId: number) => h.db.get('SELECT * FROM call_ai WHERE recording_id = ?', recordingId);
const audits = (action: string) => h.db.all('SELECT * FROM audit_log WHERE action = ? ORDER BY id', action) as any[];
const count = (sql: string, ...p: unknown[]) => h.db.get(`SELECT COUNT(*) n FROM ${sql}`, ...p).n as number;
const due = (recordingId: number) => h.db.run(`UPDATE call_ai SET next_attempt_at = '2000-01-01 00:00:00' WHERE recording_id = ?`, recordingId);
/** Runs the queue until it has nothing left to do right now. */
const drain = async () => { for (let i = 0; i < 20 && await ai.callAiTick(); i += 1); };

/** A recording filed on a lead. Each one gets a few different bytes, so no two are the same file. */
function recording(leadId: number, o: { seconds?: number | null; phoneCallId?: number | null; data?: Buffer } = {}) {
  const audio = o.data ?? rec.sampleRecording(1);
  if (!o.data) randomBytes(16).copy(audio, 60);
  const saved = rec.saveRecording({
    data: audio, lead_id: leadId, call_id: null, user_id: h.ids.seller, source: 'phone', filename: 'Call recording.wav',
    duration_seconds: o.seconds === undefined ? 95 : o.seconds, phone_call_id: o.phoneCallId ?? null,
  });
  assert.equal(saved.duplicate, false);
  return { id: saved.id, audio };
}
function phoneCall(leadId: number, type: string, answered: number, seconds: number) {
  startedS += 600;
  return h.db.run(
    `INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, number_raw, started_at, started_s, duration_seconds, lead_id, match_status, match_method, recording_status)
     VALUES(?, 'test-phone', ?, ?, ?, '+919000011111', '9000011111', '2026-11-28 09:45:00', ?, ?, ?, 'matched', 'exact', 'uploaded')`,
    deviceId, h.ids.seller, type, answered, startedS, seconds, leadId,
  ).id as number;
}
/** Starts a job the way the Analyse button does and runs the queue. */
async function analyse(recordingId: number, who = 'seller', body: Record<string, unknown> = {}) {
  const r = await web('POST', `/call-ai/recordings/${recordingId}/analyse`, who, body);
  assert.equal(r.status, 202, JSON.stringify(r.data));
  await drain();
  return job(recordingId);
}

before(async () => {
  globalThis.fetch = (async (url: string | URL, init?: RequestInit) => {
    const u = String(url);
    if (u.startsWith('http://127.0.0.1')) return realFetch(url, init);
    let body: any = null;
    try { body = typeof init?.body === 'string' ? JSON.parse(init.body) : null; } catch { body = null; }
    sent.push({ url: u, init, body });
    if (claude && u.startsWith('https://api.anthropic.com/')) return claude(u, init ?? {});
    if (!gemini || !u.startsWith('https://generativelanguage.googleapis.com/')) throw new Error(`A test tried to reach the outside world: ${u}`);
    return gemini(u, init ?? {});
  }) as typeof fetch;
  h = await startHarness(dir);
  ai = await import('../server/services/callAi.ts');
  rec = await import('../server/services/recordings.ts');
  config = (await import('../server/config.ts')).config;
  await h.addUser('mgr', 'closing_manager');
  await h.addUser('seller', 'telecaller');
  await h.addUser('seller2', 'telecaller');
  await h.addUser('outsider', 'telecaller');
  await h.addUser('accounts', 'payment_followup');
  h.db.run('UPDATE users SET manager_id = ? WHERE id IN (?, ?)', h.ids.mgr, h.ids.seller, h.ids.seller2);
  const add = (name: string, number: string, owner: string) => h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES(?, ?, 'Meta Ads', ?)`, name, number, h.ids[owner]).id;
  lead.A = add('Asha Buyer', '+919000011111', 'seller');
  lead.B = add('Bina Buyer', '+919000022222', 'seller');
  lead.C = add('Chirag Other', '+919000033333', 'outsider');
  deviceId = h.db.run(
    `INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at, phone_uid) VALUES(?, 'test-phone', 'not-a-real-token-hash', '2099-01-01 00:00:00', 'test-phone')`, h.ids.seller,
  ).id;
  // The seller may listen and use AI; the outsider too, but on other leads. seller2 and the manager may not listen.
  await allow('seller', ['recording.listen']);
  await allow('outsider', ['recording.listen']);
});
after(() => {
  globalThis.fetch = realFetch;
  h.stop();
});

test('with no AI key on a live system every answer says "not set up", and nothing is made up', async () => {
  const r = recording(lead.A);
  config.demoMode = false;
  try {
    const status = (await web('GET', '/call-ai/status', 'seller')).data;
    assert.equal(status.ready, false);
    assert.deepEqual(status.transcription, { available: false, provider: null, model: '', reason: 'no_gemini_key' });
    assert.deepEqual(status.analysis, { available: false, provider: null, model: '' });
    assert.equal(status.simulated, false);
    assert.equal(status.message, 'AI is not set up. Add a Gemini key in Settings, Integrations.');

    for (const path of ['analyse', 'transcribe']) {
      const start = await web('POST', `/call-ai/recordings/${r.id}/${path}`, 'seller', {});
      assert.equal(start.status, 503);
      assert.equal(start.data.error, 'AI is not set up. Add a Gemini key in Settings, Integrations.');
    }
    const read = await web('GET', `/call-ai/recordings/${r.id}`, 'seller');
    assert.deepEqual([read.status, read.data.job, read.data.status.ready], [200, null, false]);
    assert.equal(await ai.callAiTick(), false);
    assert.equal(count('call_ai'), 0, 'no job, no sample result');
    assert.equal(count(`activities WHERE type = 'ai_call'`), 0);

    // Claude alone cannot do this job, because it cannot listen. The page is told exactly that.
    config.anthropic.key = 'claude-key-for-test';
    const claudeOnly = (await web('GET', '/call-ai/status', 'seller')).data;
    assert.equal(claudeOnly.ready, false);
    assert.equal(claudeOnly.transcription.available, false);
    assert.equal(claudeOnly.message, 'Only a Claude key is set. Claude cannot listen to audio, so add a Gemini key for transcription.');
    const start = await web('POST', `/call-ai/recordings/${r.id}/analyse`, 'seller', {});
    assert.deepEqual([start.status, start.data.error], [503, claudeOnly.message]);

    // A key that is taken away while a job waits: the job says so instead of waiting for ever.
    h.db.run(`INSERT INTO call_ai(recording_id, lead_id, status) VALUES(?, ?, 'queued')`, r.id, lead.A);
    config.anthropic.key = '';
    assert.equal(await ai.callAiTick(), false);
    assert.deepEqual([job(r.id).status, job(r.id).error], ['failed', 'AI is not set up. Add a Gemini key in Settings, Integrations.']);
    assert.equal(sent.length, 0, 'no AI service was called');
  } finally {
    config.demoMode = true;
    config.anthropic.key = '';
    h.db.run('DELETE FROM call_ai');
  }
});

test('demo mode with no key shows sample results, and every one is marked as a sample', async () => {
  const status = (await web('GET', '/call-ai/status', 'seller')).data;
  assert.deepEqual([status.ready, status.simulated, status.transcription.provider, status.analysis.provider], [true, true, 'simulated', 'simulated']);
  assert.equal(status.message, 'Sample results only: this is demo mode with no AI key.');

  const r = recording(lead.A);
  const done = await analyse(r.id);
  assert.deepEqual([done.status, done.simulated, done.transcribe_provider, done.analyse_provider], ['done', 1, 'simulated', 'simulated']);
  const shown = (await web('GET', `/call-ai/recordings/${r.id}`, 'seller')).data.job;
  assert.equal(shown.simulated, true);
  assert.match(shown.analysis.summary, /^Sample result \(demo mode, no AI key\)/);
  assert.match(shown.transcript.segments[0].text, /^Sample transcript/);
  assert.equal(h.db.get(`SELECT title FROM activities WHERE lead_id = ? AND type = 'ai_call'`, lead.A).title, 'AI call summary (sample)');
  assert.equal(sent.length, 0, 'no AI service was called');
  h.db.run('DELETE FROM call_ai');
  h.db.run(`DELETE FROM activities WHERE type = 'ai_call'`);
});

test('AI settings: only for people who change settings, checked, and on the audit trail', async () => {
  assert.equal((await web('GET', '/call-ai/settings', 'seller')).status, 403);
  assert.equal((await web('PUT', '/call-ai/settings', 'mgr', { mode: 'auto' })).status, 403);
  const first = await web('GET', '/call-ai/settings', 'admin');
  assert.deepEqual(first.data.settings, {
    mode: 'manual', analysis_provider: 'auto', transcribe_model: '', max_call_minutes: 30, max_minutes_per_day: 120, min_call_seconds: 20,
    languages: ['en', 'hi', 'mr'], whatsapp_drafts: true, task_suggestions: true,
  });
  assert.equal(first.data.status.mode, 'manual');

  const bad: [Record<string, unknown>, RegExp][] = [
    [{ mode: 'always' }, /./],
    [{ max_call_minutes: 500 }, /at most 120 minutes/],
    [{ max_call_minutes: 0 }, /at least 1 minute/],
    [{ max_minutes_per_day: 0 }, /at least 1 minute/],
    [{ min_call_seconds: -1 }, /./],
    [{ languages: [] }, /at least one language/],
    [{ languages: ['fr'] }, /./],
    [{ transcribe_model: 'gemini/../../secret' }, /model name is not valid/],
    [{ whatsapp_drafts: 'yes' }, /./],
  ];
  for (const [body, message] of bad) {
    const r = await web('PUT', '/call-ai/settings', 'admin', body);
    assert.equal(r.status, 400, JSON.stringify(body));
    assert.match(r.data.error, message);
  }
  assert.equal(audits('call_ai.settings').length, 0);

  const saved = await web('PUT', '/call-ai/settings', 'admin', { max_call_minutes: 45, analysis_provider: 'gemini', transcribe_model: 'gemini-3.8-flash' });
  assert.equal(saved.status, 200);
  assert.deepEqual([saved.data.settings.max_call_minutes, saved.data.settings.analysis_provider, saved.data.settings.mode], [45, 'gemini', 'manual']);
  const line = audits('call_ai.settings');
  assert.equal(line.length, 1);
  assert.equal(line[0].actor_id, h.ids.admin);
  assert.match(line[0].detail, /max_call_minutes: 30 to 45/);
  // Saving the same again changes nothing and writes nothing.
  await settings({ max_call_minutes: 45 });
  assert.equal(audits('call_ai.settings').length, 1);
  await settings({ max_call_minutes: 30, analysis_provider: 'auto', transcribe_model: '' });
});

test('a call is transcribed and analysed: results are stored on the call and the lead, and the lead itself is not changed', async () => {
  config.gemini.key = 'gemini-key-for-test';
  const status = (await web('GET', '/call-ai/status', 'seller')).data;
  assert.deepEqual([status.ready, status.simulated, status.transcription.provider, status.analysis.provider, status.mode], [true, false, 'gemini', 'gemini', 'manual']);
  assert.equal(status.message, 'AI is ready. Calls are analysed when someone taps Analyse.');

  const call = phoneCall(lead.A, 'incoming', 1, 95);
  const r = recording(lead.A, { phoneCallId: call });
  const before = JSON.stringify(h.db.get('SELECT * FROM leads WHERE id = ?', lead.A));
  const long = 'x'.repeat(900);
  gemini = working(goodAnalysis({
    summary: long,
    tags: ['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'],
    suggested_tasks: Array.from({ length: 7 }, (_, i) => ({ type: 'Call back', due_at: i === 0 ? '2026-12-01T17:00' : 'next week', notes: `Task ${i + 1}` })),
  }));
  sent.length = 0;

  const start = await web('POST', `/call-ai/recordings/${r.id}/analyse`, 'seller', {});
  assert.equal(start.status, 202);
  assert.deepEqual([start.data.job.status, start.data.job.step, start.data.job.requested_by_name, start.data.job.audio_seconds], ['queued', 'full', 'seller', 95]);
  assert.equal(count(`activities WHERE lead_id = ? AND type = 'ai_call'`, lead.A), 0);
  const again = await web('POST', `/call-ai/recordings/${r.id}/analyse`, 'seller', {});
  assert.deepEqual([again.status, again.data.error], [409, 'This call is already being analysed.']);
  await drain();

  // What went to Google: the key in a header (never in the address), the audio itself, and the fixed shape to fill.
  assert.equal(sent.length, 2);
  const [listen, read] = sent;
  assert.equal(listen.url, `https://generativelanguage.googleapis.com/v1beta/models/${config.gemini.model}:generateContent`);
  assert.equal(listen.init.headers['x-goog-api-key'], 'gemini-key-for-test');
  assert.ok(!sent.some((s) => s.url.includes('gemini-key-for-test')));
  const audioPart = listen.body.contents[0].parts.find((p: any) => p.inlineData).inlineData;
  assert.deepEqual([audioPart.mimeType, audioPart.data], ['audio/wav', r.audio.toString('base64')]);
  assert.equal(listen.body.generationConfig.responseMimeType, 'application/json');
  assert.match(read.body.contents[0].parts[0].text, /Customer name in the CRM: Asha Buyer/);
  assert.match(read.body.contents[0].parts[0].text, /Call started: 2026-11-28T15:15 \(Saturday\), Indian time/);
  assert.match(read.body.contents[0].parts[0].text, /\[0:05\] customer: Haan, 2 BHK/);
  assert.ok(!isTranscription(read.body), 'the analysis reads the transcript, not the audio again');

  const done = job(r.id);
  assert.deepEqual([done.status, done.error, done.attempts, done.simulated, done.lead_id, done.phone_call_id], ['done', '', 1, 0, lead.A, call]);
  assert.deepEqual([done.transcribe_provider, done.analyse_provider, done.transcript_language], ['gemini', 'gemini', 'mixed']);
  assert.deepEqual([done.qualification, done.interest_level, done.objections], ['hot', 'high', '["price_too_high","loan_issue"]']);
  assert.equal(done.summary.length, 600, 'a long summary is cut to 600 characters');
  assert.ok(done.completed_at);
  const stored = JSON.parse(done.analysis);
  assert.equal(stored.tags.length, 6);
  assert.equal(stored.suggested_tasks.length, 5);
  assert.equal(stored.suggested_tasks[1].due_at, '', 'a time that is not a real time is dropped, not guessed');

  // Suggestions wait for a person. Nothing is created or sent yet.
  const suggestions = h.db.all('SELECT * FROM call_ai_suggestions WHERE call_ai_id = ? ORDER BY id', done.id) as any[];
  assert.deepEqual(suggestions.map((s) => [s.kind, s.status, s.lead_id]), [...Array(5).fill(['task', 'suggested', lead.A]), ['whatsapp', 'suggested', lead.A]]);
  assert.deepEqual(JSON.parse(suggestions[0].payload), { type: 'Call back', due_at: '2026-12-01 11:30:00', notes: 'Task 1' }, '5 pm in India is 11:30 UTC');
  assert.equal(JSON.parse(suggestions[1].payload).due_at, null);
  assert.equal(count('tasks WHERE lead_id = ?', lead.A), 0);
  assert.equal(count('wa_messages WHERE lead_id = ?', lead.A), 0);

  // One line on the lead's timeline, from nobody, and the lead's own fields are exactly as they were.
  const line = h.db.all(`SELECT * FROM activities WHERE lead_id = ? AND type = 'ai_call'`, lead.A) as any[];
  assert.deepEqual(line.map((a) => [a.title, a.body, a.actor_id]), [['AI call summary', done.summary, null]]);
  assert.equal(JSON.stringify(h.db.get('SELECT * FROM leads WHERE id = ?', lead.A)), before, 'stage, owner, labels and last activity are untouched');
  assert.deepEqual(audits('call_ai.analyse').map((a) => [a.actor_id, a.entity, a.entity_id, a.detail]).at(-1), [h.ids.seller, 'call_recording', String(r.id), `lead ${lead.A}`]);

  // Asking again needs "force", and then only the transcript is read again: no second upload of the audio.
  const repeat = await web('POST', `/call-ai/recordings/${r.id}/analyse`, 'seller', {});
  assert.deepEqual([repeat.status, repeat.data.error], [409, 'This call is already analysed.']);
  sent.length = 0;
  gemini = working();
  const redone = await analyse(r.id, 'seller', { force: true });
  assert.deepEqual([redone.status, redone.id, sent.length, isTranscription(sent[0].body)], ['done', done.id, 1, false]);
  assert.equal(redone.summary, goodAnalysis().summary);
  assert.equal(count('call_ai_suggestions WHERE call_ai_id = ?', done.id), 3, 'the old undecided suggestions were replaced');
  lead.jobA = r.id;
});

test('the transcript is only for people who may listen; the summary is for anyone who may work the lead', async () => {
  const id = lead.jobA;
  const listener = (await web('GET', `/call-ai/recordings/${id}`, 'seller')).data;
  assert.equal(listener.job.has_transcript, true);
  assert.equal(listener.job.transcript.segments.length, 2);
  assert.equal(listener.job.analysis.objections[0].quote, 'The 2 BHK price feels a bit high.');
  assert.deepEqual(listener.job.providers, { transcribe: { provider: 'gemini', model: config.gemini.model }, analyse: { provider: 'gemini', model: config.gemini.model } });
  assert.deepEqual(listener.job.suggestions.map((s: any) => s.kind), ['task', 'task', 'whatsapp']);
  assert.equal(listener.status.ready, true);
  await web('GET', `/call-ai/recordings/${id}`, 'seller');
  const reads = () => audits('recording.transcript_read').filter((a) => a.entity_id === String(id));
  assert.deepEqual(reads().map((a) => [a.actor_id, a.entity, a.detail]), [[h.ids.seller, 'call_recording', `lead ${lead.A}`]], 'reading the transcript is on the audit trail, once');

  // The manager sees the team's lead but has not been allowed to listen.
  const manager = (await web('GET', `/call-ai/recordings/${id}`, 'mgr')).data;
  assert.deepEqual([manager.job.has_transcript, manager.job.transcript], [true, null]);
  assert.equal(manager.job.analysis.summary, goodAnalysis().summary);
  assert.deepEqual(manager.job.analysis.objections.map((o: any) => o.quote), ['', '', ''], 'the customer\'s own words stay with the transcript');
  assert.equal(reads().length, 1, 'no transcript was given, so there is nothing to record');
  assert.ok(!JSON.stringify(manager).includes('gemini-key-for-test'), 'no key reaches the browser');
});

test('starting and reading AI needs the right permissions and a lead the person may work', async () => {
  const r = recording(lead.A);
  const other = recording(lead.C);
  const refused = async (who: string, id: number, status: number, error?: string) => {
    for (const path of ['analyse', 'transcribe']) {
      const res = await web('POST', `/call-ai/recordings/${id}/${path}`, who, {});
      assert.equal(res.status, status, `${who} ${path}`);
      if (error) assert.equal(res.data.error, error);
    }
  };
  await refused('seller2', r.id, 403); // may use AI, may not listen
  await refused('mgr', r.id, 403);
  await allow('seller', ['recording.listen'], ['ai.use']);
  await refused('seller', r.id, 403); // may listen, may not use AI
  await allow('seller', ['recording.listen']);
  await refused('seller', other.id, 404, 'Recording not found.'); // someone else's lead
  await refused('outsider', r.id, 404, 'Recording not found.');
  await refused('seller', 999999, 404, 'Recording not found.');
  assert.equal((await h.call('POST', `/api/call-ai/recordings/${r.id}/analyse`, '', {})).status, 401);
  assert.equal(count('call_ai WHERE recording_id IN (?, ?)', r.id, other.id), 0);

  assert.equal((await web('GET', `/call-ai/recordings/${lead.jobA}`, 'outsider')).status, 404);
  assert.equal((await web('GET', `/call-ai/recordings/${lead.jobA}`, 'seller2')).status, 404, 'a colleague\'s lead is not theirs to read');
  assert.equal((await h.call('GET', `/api/call-ai/recordings/${lead.jobA}`, '')).status, 401);
  // A view-only role that can see the customer still cannot work the lead.
  await allow('accounts', ['recording.listen'], [], 'all');
  assert.equal((await web('GET', `/call-ai/recordings/${lead.jobA}`, 'accounts')).status, 403);
  await refused('accounts', lead.jobA, 403);

  // The job list is for settings or recording managers, and shows only leads the person may see.
  assert.equal((await web('GET', '/call-ai/jobs', 'seller')).status, 403);
  assert.equal((await web('GET', '/call-ai/jobs', 'mgr')).status, 403);
  const mine = await analyse(other.id, 'outsider');
  assert.equal(mine.status, 'done');
  const all = (await web('GET', '/call-ai/jobs', 'admin')).data;
  assert.deepEqual(all.rows.map((j: any) => j.lead_name).sort(), ['Asha Buyer', 'Chirag Other']);
  assert.deepEqual([all.total, all.page, all.page_size, all.usage_today.limit_minutes, all.usage_today.calls], [2, 1, 50, 120, 2]);
  assert.equal(all.usage_today.audio_minutes, 4, '95 seconds twice is 190 seconds: 4 minutes started');
  assert.ok(!('transcript' in all.rows[0]));
  await allow('mgr', ['recording.manage']);
  const team = (await web('GET', '/call-ai/jobs?status=done&page_size=10', 'mgr')).data;
  assert.deepEqual(team.rows.map((j: any) => j.lead_name), ['Asha Buyer']);
  assert.equal((await web('GET', '/call-ai/jobs?status=failed', 'admin')).data.total, 0);
  assert.equal((await web('GET', '/call-ai/jobs?status=nonsense', 'admin')).status, 400);
  await allow('mgr', []);
});

test('what the AI sends back must fit the fixed form, or the job fails with a plain message', async () => {
  // An objection that is not on the fixed list.
  let r = recording(lead.B);
  gemini = working(goodAnalysis({ objections: [{ type: 'bad_vibes', detail: 'x', quote: '' }] }));
  let failed = await analyse(r.id);
  assert.deepEqual([failed.status, failed.attempts, failed.next_attempt_at], ['failed', 1, null]);
  assert.match(failed.error, /The AI answer was missing parts: objections/);
  assert.ok(failed.transcript, 'the good transcript is kept');
  assert.deepEqual([failed.summary, failed.analysis, failed.qualification], ['', '', '']);

  // A missing field, a wrong type, and an answer that is not JSON at all.
  const { summary: _gone, ...noSummary } = goodAnalysis();
  for (const [answer, message] of [
    [noSummary, /missing parts: summary/],
    [goodAnalysis({ qualification: 'super hot' }), /missing parts: qualification/],
    [goodAnalysis({ whatsapp_draft: { needed: 'yes', language: 'English', body: '' } }), /missing parts: whatsapp_draft/],
    ['Sure! Here is the summary you asked for.', /could not be read/],
  ] as [unknown, RegExp][]) {
    r = recording(lead.B);
    gemini = working(answer);
    failed = await analyse(r.id);
    assert.equal(failed.status, 'failed');
    assert.match(failed.error, message);
  }
  // A transcript in the wrong shape never reaches the analysis step.
  for (const transcript of [{ language: 'en', segments: 'none', english: '' }, { language: 'en', segments: [{ start_seconds: 0, speaker: 'agent' }], english: '' }, 'not json']) {
    r = recording(lead.B);
    sent.length = 0;
    gemini = working(goodAnalysis(), transcript);
    failed = await analyse(r.id);
    assert.deepEqual([failed.status, failed.error, failed.transcript, sent.length], ['failed', 'The AI service returned a transcript that could not be read.', '', 1]);
  }
  // Google declining, or cutting the answer short.
  r = recording(lead.B);
  gemini = () => Response.json({ promptFeedback: { blockReason: 'OTHER' } });
  assert.equal((await analyse(r.id)).error, 'The AI service declined to transcribe this call.');
  r = recording(lead.B);
  gemini = () => Response.json({ candidates: [{ content: { parts: [{ text: '{"language":"en","segm' }] }, finishReason: 'MAX_TOKENS' }] });
  assert.equal((await analyse(r.id)).error, 'This call is too long to transcribe in one go.');

  // Labels the model made up become "unknown" or "other"; its thinking is left out; fenced JSON is read.
  r = recording(lead.B);
  gemini = (_url, init) => (isTranscription(JSON.parse(init.body))
    ? Response.json({ candidates: [{ content: { parts: [
      { text: 'Let me think about who is speaking.', thought: true },
      { text: `\`\`\`json\n${JSON.stringify({ language: 'hinglish', segments: [{ start_seconds: '7.6', speaker: 'Speaker 1', text: 'Hello' }, { start_seconds: 9, speaker: 'customer', text: '  ' }], english: '' })}\n\`\`\`` },
    ] }, finishReason: 'STOP' }] })
    : text(goodAnalysis()));
  const ok = await analyse(r.id);
  assert.equal(ok.status, 'done');
  assert.deepEqual(JSON.parse(ok.transcript), { language: 'other', segments: [{ start_seconds: 8, speaker: 'unknown', text: 'Hello' }], english: '' });

  assert.equal(count(`activities WHERE lead_id = ? AND type = 'ai_call'`, lead.B), 1, 'only the one good analysis reached the timeline');
  assert.equal(count('call_ai_suggestions WHERE lead_id = ?', lead.B), 3);
  assert.equal(count('tasks WHERE lead_id = ?', lead.B) + count('wa_messages WHERE lead_id = ?', lead.B), 0);
});

test('a busy AI service is tried again after 2, 10 and 60 minutes, then the job fails; a bad key fails at once', async () => {
  const minutesAway = (stored: string) => Math.round((Date.parse(`${stored.replace(' ', 'T')}Z`) - Date.now()) / 60_000);
  const r = recording(lead.B);
  let calls = 0;
  gemini = () => { calls += 1; return Response.json({ error: { message: 'The model is overloaded. Please try again later.' } }, { status: 503 }); };
  let j = await analyse(r.id);
  for (const [attempt, wait] of [[1, 2], [2, 10], [3, 60]] as const) {
    assert.deepEqual([j.status, j.attempts, j.error, minutesAway(j.next_attempt_at)], ['queued', attempt, 'The AI service had a problem.', wait]);
    assert.equal(await ai.callAiTick(), false, 'it waits until the time comes');
    assert.equal(calls, attempt);
    const shown = (await web('GET', `/call-ai/recordings/${r.id}`, 'seller')).data.job;
    assert.deepEqual([shown.status, shown.next_attempt_at], ['queued', j.next_attempt_at]);
    due(r.id);
    await drain();
    j = job(r.id);
  }
  assert.deepEqual([j.status, j.attempts, j.next_attempt_at, calls], ['failed', 4, null, 4]);
  assert.ok(j.completed_at);

  // Too many requests, a dropped connection and a slow answer are all temporary too.
  const temporary: [Handler, string][] = [
    [() => Response.json({ error: { message: 'Quota exceeded' } }, { status: 429 }), 'The AI service is busy or over its limit right now.'],
    [() => { throw new TypeError('fetch failed'); }, 'The AI service could not be reached.'],
    [() => { throw Object.assign(new Error('timed out'), { name: 'TimeoutError' }); }, 'The AI service took too long to answer.'],
  ];
  for (const [handler, message] of temporary) {
    const t = recording(lead.B);
    gemini = handler;
    j = await analyse(t.id);
    assert.deepEqual([j.status, j.attempts, j.error], ['queued', 1, message]);
    // It works the next time, and the retry finishes the job.
    gemini = working();
    due(t.id);
    await drain();
    assert.deepEqual([job(t.id).status, job(t.id).attempts, job(t.id).error], ['done', 2, '']);
  }
  // The analysis step failing for a while keeps the transcript: the audio is not sent twice.
  const half = recording(lead.B);
  sent.length = 0;
  gemini = (_url, init) => (isTranscription(JSON.parse(init.body)) ? text(goodTranscript()) : Response.json({ error: { message: 'The model is overloaded. Please try again later.' } }, { status: 503 }));
  j = await analyse(half.id);
  assert.deepEqual([j.status, j.attempts, Boolean(j.transcript)], ['queued', 1, true]);
  gemini = working();
  due(half.id);
  await drain();
  assert.deepEqual([job(half.id).status, sent.filter((s) => isTranscription(s.body)).length], ['done', 1]);

  // Faults that will not fix themselves fail at once, with a message a person can act on.
  const permanent: [Handler, RegExp][] = [
    [() => Response.json({ error: { message: 'API key not valid. Please pass a valid API key.' } }, { status: 400 }), /^Gemini refused the API key\. Check it in Settings, Integrations\.$/],
    [() => Response.json({ error: { message: 'Permission denied' } }, { status: 403 }), /^Gemini refused the API key/],
    [() => Response.json({ error: { message: 'models/old-flash is not found for API version v1beta' } }, { status: 404 }), /is not offered by Google/],
    [() => Response.json({ error: { message: 'Audio could not be decoded.' } }, { status: 400 }), /^The AI service did not accept this recording: Audio could not be decoded\.$/],
  ];
  for (const [handler, message] of permanent) {
    const p = recording(lead.B);
    gemini = handler;
    j = await analyse(p.id);
    assert.deepEqual([j.status, j.attempts, j.next_attempt_at], ['failed', 1, null]);
    assert.match(j.error, message);
    assert.ok(!j.error.includes('gemini-key-for-test'));
  }
  // The same rules with the two provider calls replaced outright.
  const real = { ...ai.providers };
  try {
    const s = recording(lead.B);
    ai.providers.transcribe = async () => { throw new ai.AiFault('The AI service is busy or over its limit right now.', true); };
    assert.deepEqual([(await analyse(s.id)).status, job(s.id).attempts], ['queued', 1]);
    ai.providers.transcribe = async () => ({ transcript: goodTranscript() as any, provider: 'gemini', model: 'stub', simulated: false });
    ai.providers.analyse = async () => { throw new ai.AiFault('Claude refused the API key. Check it in Settings, Integrations.'); };
    due(s.id);
    await drain();
    assert.deepEqual([job(s.id).status, job(s.id).error, job(s.id).attempts], ['failed', 'Claude refused the API key. Check it in Settings, Integrations.', 2]);
    // A failed job can be started again by a person, without "force".
    ai.providers.analyse = async () => ({ analysis: goodAnalysis() as any, provider: 'claude', model: 'stub-claude', simulated: false });
    const fixed = await analyse(s.id);
    assert.deepEqual([fixed.status, fixed.analyse_provider, fixed.analyse_model, fixed.transcribe_model], ['done', 'claude', 'stub-claude', 'stub']);
    // A recording that is deleted while the AI is still working leaves nothing behind.
    const gone = recording(lead.B);
    const linesBefore = count(`activities WHERE type = 'ai_call'`);
    ai.providers.analyse = async () => { rec.deleteRecording(gone.id); return { analysis: goodAnalysis() as any, provider: 'claude', model: 'stub-claude', simulated: false }; };
    await web('POST', `/call-ai/recordings/${gone.id}/analyse`, 'seller', {});
    await drain();
    assert.equal(job(gone.id), undefined);
    assert.equal(count(`activities WHERE type = 'ai_call'`), linesBefore);
  } finally {
    Object.assign(ai.providers, real);
  }
});

test('with a Claude key as well, Gemini listens and Claude fills the form, in the strict shape', async () => {
  // The shape handed to Claude: every field required, nothing extra allowed, the fixed lists as enums.
  const { zodOutputFormat } = await import('@anthropic-ai/sdk/helpers/zod');
  const format: any = zodOutputFormat(ai.analysisSchema);
  assert.equal(format.type, 'json_schema');
  assert.equal(format.schema.additionalProperties, false);
  assert.deepEqual([...format.schema.required].sort(), Object.keys(goodAnalysis()).sort());
  assert.deepEqual(format.schema.properties.objections.items.properties.type.enum, [
    'price_too_high', 'location_concern', 'construction_concern', 'possession_timeline', 'loan_issue', 'family_decision',
    'competitor_project', 'not_ready_to_buy', 'infrastructure_concern', 'lack_of_availability', 'other',
  ]);
  assert.deepEqual(format.schema.properties.qualification.enum, ['hot', 'warm', 'cold', 'not_interested', 'follow_up_required']);
  assert.deepEqual(format.schema.properties.suggested_tasks.items.properties.type.enum, ['Call back', 'Site Visit', 'Send documents', 'WhatsApp', 'Other']);

  const message = (o: unknown) => Response.json({
    id: 'msg_test', type: 'message', role: 'assistant', model: config.anthropic.model, stop_reason: 'end_turn', stop_sequence: null,
    content: [{ type: 'text', text: JSON.stringify(o) }], usage: { input_tokens: 10, output_tokens: 10 },
  });
  config.anthropic.key = 'claude-key-for-test';
  try {
    const status = (await web('GET', '/call-ai/status', 'seller')).data;
    assert.deepEqual([status.transcription.provider, status.analysis.provider, status.analysis.model], ['gemini', 'claude', config.anthropic.model]);

    let r = recording(lead.B);
    const asked: any[] = [];
    sent.length = 0;
    gemini = working();
    claude = (url, init) => { asked.push({ url, body: JSON.parse(init.body) }); return message(goodAnalysis()); };
    let j = await analyse(r.id);
    assert.deepEqual([j.status, j.transcribe_provider, j.analyse_provider, j.analyse_model, j.qualification], ['done', 'gemini', 'claude', config.anthropic.model, 'hot']);
    assert.equal(sent.filter((s) => s.url.includes('generativelanguage')).length, 1, 'Gemini was asked only for the transcript');
    assert.equal(asked.length, 1);
    assert.equal(asked[0].url, 'https://api.anthropic.com/v1/messages');
    assert.equal(asked[0].body.model, config.anthropic.model);
    assert.equal(asked[0].body.output_config.format.type, 'json_schema');
    assert.match(asked[0].body.messages[0].content, /<data>[\s\S]*Transcript:[\s\S]*<\/data>/);
    assert.ok(!JSON.stringify(asked[0].body).includes('inlineData'), 'no audio goes to Claude');

    // Claude answering outside the fixed lists is not accepted: nothing is stored. (marketing/llm.ts reports an
    // unreadable Claude answer the same way as a lost connection, so the job is tried again rather than failed at once.)
    r = recording(lead.B);
    claude = () => message(goodAnalysis({ interest_level: 'very keen' }));
    j = await analyse(r.id);
    assert.deepEqual([j.status, j.error, j.attempts], ['queued', 'Claude could not be reached.', 1]);
    assert.deepEqual([j.analysis, j.summary, j.interest_level], ['', '', '']);
    assert.equal(count('call_ai_suggestions WHERE call_ai_id = ?', j.id), 0);

    // Claude refusing the key fails at once, and says where to fix it.
    r = recording(lead.B);
    claude = () => Response.json({ type: 'error', error: { type: 'authentication_error', message: 'invalid x-api-key' } }, { status: 401 });
    j = await analyse(r.id);
    assert.deepEqual([j.status, j.error, j.next_attempt_at], ['failed', 'Claude refused the API key. Check it in Settings, Integrations.', null]);
    assert.ok(j.transcript, 'the transcript is kept for the next try');

    // Claude declining the request is final too.
    r = recording(lead.B);
    claude = () => Response.json({
      id: 'msg_test', type: 'message', role: 'assistant', model: config.anthropic.model, stop_reason: 'refusal', stop_sequence: null, content: [], usage: { input_tokens: 10, output_tokens: 0 },
    });
    j = await analyse(r.id);
    assert.deepEqual([j.status, j.error], ['failed', 'Claude declined this request.']);

    // Claude being busy is temporary: the job waits and is tried again.
    r = recording(lead.B);
    claude = () => Response.json({ type: 'error', error: { type: 'rate_limit_error', message: 'rate limited' } }, { status: 429, headers: { 'retry-after': '0' } });
    j = await analyse(r.id);
    assert.deepEqual([j.status, j.error, j.attempts], ['queued', 'Claude is busy right now. Please try again in a minute.', 1]);
    claude = () => message(goodAnalysis());
    due(r.id);
    await drain();
    assert.deepEqual([job(r.id).status, job(r.id).attempts], ['done', 2]);

    // An admin can keep everything on Gemini even when a Claude key is set.
    await settings({ analysis_provider: 'gemini' });
    assert.equal((await web('GET', '/call-ai/status', 'seller')).data.analysis.provider, 'gemini');
    r = recording(lead.B);
    asked.length = 0;
    claude = (url, init) => { asked.push({ url, body: JSON.parse(init.body) }); return message(goodAnalysis()); };
    j = await analyse(r.id);
    assert.deepEqual([j.status, j.analyse_provider, asked.length], ['done', 'gemini', 0]);
  } finally {
    await settings({ analysis_provider: 'auto' });
    config.anthropic.key = '';
    claude = null;
  }
});

test('an AMR recording is refused with a plain message, before anything is sent', async () => {
  const amr = Buffer.concat([Buffer.from('#!AMR\n'), randomBytes(400)]);
  const threeGp = Buffer.concat([Buffer.from([0, 0, 0, 24]), Buffer.from('ftyp3gp4'), randomBytes(400)]);
  assert.equal(rec.audioType(amr), 'audio/amr');
  assert.equal(rec.audioType(threeGp), 'audio/mp4');
  sent.length = 0;
  gemini = working();
  for (const data of [amr, threeGp]) {
    const r = recording(lead.B, { data });
    const j = await analyse(r.id);
    assert.deepEqual([j.status, j.error, j.attempts], ['failed', `This recording's format (AMR) cannot be transcribed.`, 0]);
  }
  assert.equal(sent.length, 0);
  // The types Google does take are named the way Google names them.
  const m4a = Buffer.concat([Buffer.from([0, 0, 0, 24]), Buffer.from('ftypM4A '), randomBytes(40)]);
  assert.equal(ai.geminiAudioType('audio/mp4', m4a), 'audio/m4a');
  assert.equal(ai.geminiAudioType('audio/mpeg', Buffer.concat([Buffer.from('ID3'), randomBytes(40)])), 'audio/mp3');
  assert.equal(ai.geminiAudioType('audio/wav', rec.sampleRecording(1)), 'audio/wav');
});

test('limits: switched off, a call that is too long, and the daily limit', async () => {
  const r = recording(lead.B);
  gemini = working();
  sent.length = 0;

  await settings({ mode: 'off' });
  const off = (await web('GET', '/call-ai/status', 'seller')).data;
  assert.deepEqual([off.ready, off.mode, off.message], [false, 'off', 'AI call analysis is switched off in Settings.']);
  const refused = await web('POST', `/call-ai/recordings/${r.id}/analyse`, 'seller', {});
  assert.deepEqual([refused.status, refused.data.error], [422, 'AI call analysis is switched off in Settings.']);
  // A job that was already waiting does not run while AI is off.
  h.db.run(`INSERT INTO call_ai(recording_id, lead_id, status) VALUES(?, ?, 'queued')`, r.id, lead.B);
  assert.equal(await ai.callAiTick(), false);
  assert.deepEqual([job(r.id).status, sent.length], ['queued', 0]);
  h.db.run('DELETE FROM call_ai WHERE recording_id = ?', r.id);
  await settings({ mode: 'manual' });

  const long = recording(lead.B, { seconds: 31 * 60 });
  const tooLong = await web('POST', `/call-ai/recordings/${long.id}/analyse`, 'seller', {});
  assert.deepEqual([tooLong.status, tooLong.data.error], [413, 'This call is longer than the 30-minute limit for AI.']);
  // When the recording does not know its own length, the phone's record of the call is used.
  const byCall = recording(lead.B, { seconds: null, phoneCallId: phoneCall(lead.B, 'outgoing', 1, 45 * 60) });
  assert.equal((await web('POST', `/call-ai/recordings/${byCall.id}/transcribe`, 'seller', {})).status, 413);
  await settings({ max_call_minutes: 60 });
  assert.equal((await web('POST', `/call-ai/recordings/${byCall.id}/transcribe`, 'seller', {})).data.job.audio_seconds, 45 * 60);
  h.db.run('DELETE FROM call_ai WHERE recording_id = ?', byCall.id);
  await settings({ max_call_minutes: 30 });

  const used = (await web('GET', '/call-ai/status', 'seller')).data.usage_today;
  assert.ok(used.audio_minutes >= 2 && used.calls >= 2 && used.limit_minutes === 120, JSON.stringify(used));
  await settings({ max_minutes_per_day: 1 });
  const limited = await web('POST', `/call-ai/recordings/${r.id}/analyse`, 'seller', {});
  assert.deepEqual([limited.status, limited.data.error], [429, `Today's AI limit of 1 minutes is used up. It starts again tomorrow.`]);
  assert.equal((await web('GET', '/call-ai/status', 'seller')).data.message, `Today's AI limit of 1 minutes is used up. It starts again tomorrow.`);
  // Reading an existing transcript again sends no audio, so the limit does not stop it.
  assert.equal((await web('POST', `/call-ai/recordings/${lead.jobA}/analyse`, 'seller', { force: true })).status, 202);
  await drain();
  assert.equal(job(lead.jobA).status, 'done');
  await settings({ max_minutes_per_day: 120 });
  assert.equal(sent.filter((s) => isTranscription(s.body)).length, 0);
});

test('a transcript on its own, and a large recording that goes through Google\'s file upload', async () => {
  // Just over 12 MB of sound, so it cannot travel inside the request.
  const big = Buffer.concat([rec.sampleRecording(1), randomBytes(64), Buffer.alloc(12 * 1024 * 1024 + 1000)]);
  const r = recording(lead.B, { data: big, seconds: 600 });
  const order: string[] = [];
  let uploaded = 0;
  gemini = (url, init) => {
    const method = init.method ?? 'GET';
    if (url === 'https://generativelanguage.googleapis.com/upload/v1beta/files') {
      order.push('start');
      assert.deepEqual(
        [init.headers['X-Goog-Upload-Protocol'], init.headers['X-Goog-Upload-Command'], init.headers['X-Goog-Upload-Header-Content-Length'], init.headers['X-Goog-Upload-Header-Content-Type']],
        ['resumable', 'start', String(big.length), 'audio/wav'],
      );
      assert.equal(init.body, '{"file":{"display_name":"call-recording"}}', 'no customer or employee name goes with the file');
      return new Response('{}', { status: 200, headers: { 'x-goog-upload-url': 'https://generativelanguage.googleapis.com/upload/v1beta/files?upload_id=abc' } });
    }
    if (url.includes('upload_id=abc')) {
      order.push('bytes');
      uploaded = init.body.length;
      assert.equal(init.headers['X-Goog-Upload-Command'], 'upload, finalize');
      return Response.json({ file: { name: 'files/abc123', uri: 'https://generativelanguage.googleapis.com/v1beta/files/abc123', state: 'PROCESSING' } });
    }
    if (url.endsWith('/v1beta/files/abc123') && method === 'GET') { order.push('check'); return Response.json({ name: 'files/abc123', state: 'ACTIVE' }); }
    if (url.endsWith('/v1beta/files/abc123') && method === 'DELETE') { order.push('delete'); return Response.json({}); }
    order.push('transcribe');
    const part = JSON.parse(init.body).contents[0].parts.find((p: any) => p.fileData);
    assert.deepEqual(part.fileData, { mimeType: 'audio/wav', fileUri: 'https://generativelanguage.googleapis.com/v1beta/files/abc123' });
    return text(goodTranscript());
  };
  const start = await web('POST', `/call-ai/recordings/${r.id}/transcribe`, 'seller', {});
  assert.deepEqual([start.status, start.data.job.step], [202, 'transcript_only']);
  await drain();
  assert.deepEqual(order, ['start', 'bytes', 'check', 'transcribe', 'delete'], 'the uploaded copy is removed from Google as soon as the transcript is back');
  assert.equal(uploaded, big.length);
  const done = job(r.id);
  assert.deepEqual([done.status, done.step, done.analysis, done.summary, done.transcript_language], ['done', 'transcript_only', '', '', 'mixed']);
  assert.equal(count('call_ai_suggestions WHERE call_ai_id = ?', done.id), 0);
  assert.equal(audits('call_ai.transcribe').at(-1).entity_id, String(r.id));
  const again = await web('POST', `/call-ai/recordings/${r.id}/transcribe`, 'seller', {});
  assert.deepEqual([again.status, again.data.error], [409, 'This call already has a transcript.']);

  // Analysing it later reads the stored transcript.
  sent.length = 0;
  gemini = working();
  const full = await analyse(r.id);
  assert.deepEqual([full.status, full.step, sent.length, isTranscription(sent[0].body)], ['done', 'full', 1, false]);

  // An upload address that is not Google's never gets the recording.
  const other = recording(lead.B, { data: Buffer.concat([rec.sampleRecording(1), randomBytes(64), Buffer.alloc(12 * 1024 * 1024 + 1000)]), seconds: 600 });
  sent.length = 0;
  gemini = () => new Response('{}', { status: 200, headers: { 'x-goog-upload-url': 'https://example.com/upload?upload_id=abc' } });
  await web('POST', `/call-ai/recordings/${other.id}/transcribe`, 'seller', {});
  await drain();
  assert.deepEqual([job(other.id).status, job(other.id).error], ['queued', 'The AI service did not accept the recording upload.']);
  assert.deepEqual(sent.map((s) => s.url), ['https://generativelanguage.googleapis.com/upload/v1beta/files']);
  h.db.run('DELETE FROM call_ai WHERE recording_id = ?', other.id);
});

test('a suggested follow-up becomes a task only when a person approves it, once', async () => {
  const r = recording(lead.A);
  gemini = working();
  const done = await analyse(r.id);
  const [timed, untimed, draft] = (h.db.all('SELECT * FROM call_ai_suggestions WHERE call_ai_id = ? ORDER BY id', done.id) as any[]);
  assert.deepEqual([timed.kind, untimed.kind, draft.kind], ['task', 'task', 'whatsapp']);
  assert.equal(count('tasks WHERE lead_id = ?', lead.A), 0, 'nothing exists before approval');

  // Someone who cannot work this lead cannot approve or dismiss, and learns nothing about it.
  for (const who of ['outsider', 'seller2']) {
    for (const action of ['approve', 'dismiss']) {
      const res = await web('POST', `/call-ai/suggestions/${timed.id}/${action}`, who, {});
      assert.deepEqual([res.status, res.data.error], [404, 'Suggestion not found.']);
    }
  }
  assert.equal((await web('POST', `/call-ai/suggestions/${timed.id}/approve`, 'accounts', {})).status, 403, 'a view-only role cannot approve');
  assert.equal((await h.call('POST', `/api/call-ai/suggestions/${timed.id}/approve`, '', {})).status, 401);
  assert.equal((await web('POST', '/call-ai/suggestions/999999/approve', 'seller', {})).status, 404);

  // The AI gave no time for this one, so the person must choose it.
  const noTime = await web('POST', `/call-ai/suggestions/${untimed.id}/approve`, 'seller', {});
  assert.deepEqual([noTime.status, noTime.data.error], [400, 'Choose a date and time.']);
  assert.equal((await web('POST', `/call-ai/suggestions/${untimed.id}/approve`, 'seller', { due_at: 'tomorrow' })).status, 400);
  assert.equal((await web('POST', `/call-ai/suggestions/${untimed.id}/approve`, 'seller', { due_at: '2026-12-02 06:30:00', type: 'x' })).status, 400);
  assert.equal(count('tasks WHERE lead_id = ?', lead.A), 0);
  assert.equal(h.db.get('SELECT status FROM call_ai_suggestions WHERE id = ?', untimed.id).status, 'suggested');

  // The manager approves as suggested; the task goes to the lead's owner, exactly like a follow-up set by hand.
  const approved = await web('POST', `/call-ai/suggestions/${timed.id}/approve`, 'mgr', {});
  assert.equal(approved.status, 201);
  const tasks = h.db.all('SELECT * FROM tasks WHERE lead_id = ?', lead.A) as any[];
  assert.deepEqual(tasks.map((t) => [t.id, t.owner_id, t.type, t.due_at, t.notes, t.completed_at]), [[approved.data.result_id, h.ids.seller, 'Call back', '2026-12-01 11:30:00', 'Customer asked for a call at 5 pm.', null]]);
  const line = h.db.get(`SELECT * FROM activities WHERE lead_id = ? AND type = 'task' ORDER BY id DESC`, lead.A);
  assert.deepEqual([line.title, line.body, line.actor_id], ['Follow-up set: Call back', 'Customer asked for a call at 5 pm.\nSuggested by AI, approved by mgr', h.ids.mgr]);
  const row = h.db.get('SELECT * FROM call_ai_suggestions WHERE id = ?', timed.id);
  assert.deepEqual([row.status, row.result_id, row.decided_by], ['approved', approved.data.result_id, h.ids.mgr]);
  assert.ok(row.decided_at);
  const twice = await web('POST', `/call-ai/suggestions/${timed.id}/approve`, 'seller', {});
  assert.deepEqual([twice.status, twice.data.error], [409, 'This suggestion was already handled.']);
  assert.equal((await web('POST', `/call-ai/suggestions/${timed.id}/dismiss`, 'seller', {})).status, 409);
  assert.equal(count('tasks WHERE lead_id = ?', lead.A), 1);

  // The person may change the type, time and note before approving.
  const edited = await web('POST', `/call-ai/suggestions/${untimed.id}/approve`, 'seller', { type: 'Site Visit', due_at: '2026-12-05T04:30', notes: 'Bring the price sheet.' });
  assert.equal(edited.status, 201);
  const made = h.db.get('SELECT * FROM tasks WHERE id = ?', edited.data.result_id);
  assert.deepEqual([made.type, made.due_at, made.notes, made.lead_id], ['Site Visit', '2026-12-05 04:30:00', 'Bring the price sheet.', lead.A]);

  const trail = audits('call_ai.suggestion_approved');
  assert.deepEqual(trail.slice(-2).map((a) => [a.actor_id, a.entity, a.entity_id]), [[h.ids.mgr, 'call_ai_suggestion', String(timed.id)], [h.ids.seller, 'call_ai_suggestion', String(untimed.id)]]);
  assert.match(trail.at(-2).detail, new RegExp(`^task ${approved.data.result_id} on lead ${lead.A}: Call back, due 2026-12-01 11:30:00$`));
  const shown = (await web('GET', `/call-ai/recordings/${r.id}`, 'seller')).data.job.suggestions;
  assert.deepEqual(shown.map((s: any) => [s.status, s.decided_by_name]), [['approved', 'mgr'], ['approved', 'seller'], ['suggested', null]]);
  lead.draft = draft.id;
});

test('a WhatsApp draft is sent only when a person approves it, through the normal WhatsApp rules', async () => {
  const draftId = lead.draft;
  const sentTo = () => h.db.all(`SELECT * FROM wa_messages WHERE lead_id = ? AND direction = 'out'`, lead.A) as any[];
  const state = () => h.db.get('SELECT * FROM call_ai_suggestions WHERE id = ?', draftId);
  assert.equal(sentTo().length, 0, 'nothing was sent when the AI wrote the draft');

  // Needs the WhatsApp permission, on top of being able to work the lead.
  await allow('seller', ['recording.listen'], ['whatsapp.send']);
  assert.equal((await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', { body: 'Hello' })).status, 403);
  await allow('seller', ['recording.listen']);
  assert.equal((await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', { body: '   ' })).status, 400);
  assert.equal((await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', {})).status, 400, 'the text the person saw must be sent with the approval');

  // The customer has not written in the last 24 hours: WhatsApp's own rule is passed on, and nothing is sent.
  const closed = await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', { body: 'Hello Asha' });
  assert.deepEqual([closed.status, closed.data.error], [422, 'The 24-hour reply window is closed. Send an approved template instead.']);
  assert.deepEqual([state().status, state().decided_by, sentTo().length], ['suggested', null, 0], 'it can be tried again later');
  // A customer who must not be contacted is never messaged.
  h.db.run(`UPDATE leads SET last_inbound_at = datetime('now'), do_not_contact = 1 WHERE id = ?`, lead.A);
  const blocked = await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', { body: 'Hello Asha' });
  assert.deepEqual([blocked.status, blocked.data.error, sentTo().length], [422, 'Contact is on the do-not-contact list.', 0]);
  h.db.run('UPDATE leads SET do_not_contact = 0 WHERE id = ?', lead.A);

  // Approved with the person's own wording: that text, once.
  const ok = await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', { body: 'Hello Asha, here is the price sheet we spoke about.' });
  assert.equal(ok.status, 201);
  // The test system has no live WhatsApp number, so the message is a sample, and the answer says so for the screen to show.
  assert.equal(ok.data.simulated, Boolean(h.db.get('SELECT simulated FROM wa_messages WHERE id = ?', ok.data.result_id).simulated));
  assert.equal(ok.data.simulated, true);
  const out = sentTo();
  assert.deepEqual(out.map((m) => [m.id, m.body, m.actor_id]), [[ok.data.result_id, 'Hello Asha, here is the price sheet we spoke about.', h.ids.seller]]);
  assert.deepEqual([state().status, state().result_id, state().decided_by], ['approved', ok.data.result_id, h.ids.seller]);
  const twice = await web('POST', `/call-ai/suggestions/${draftId}/approve`, 'seller', { body: 'Hello again' });
  assert.deepEqual([twice.status, twice.data.error], [409, 'This suggestion was already handled.']);
  assert.equal(sentTo().length, 1);
  const trail = audits('call_ai.suggestion_approved').at(-1);
  assert.deepEqual([trail.actor_id, trail.entity_id, trail.detail], [h.ids.seller, String(draftId), `whatsapp message ${ok.data.result_id} to lead ${lead.A}; edited before sending`]);

  // Dismissing: nothing is created, and it cannot be approved afterwards.
  const r = recording(lead.A);
  gemini = working();
  const done = await analyse(r.id);
  const [task, , draft] = h.db.all('SELECT * FROM call_ai_suggestions WHERE call_ai_id = ? ORDER BY id', done.id) as any[];
  const tasksBefore = count('tasks WHERE lead_id = ?', lead.A);
  for (const s of [task, draft]) {
    const gone = await web('POST', `/call-ai/suggestions/${s.id}/dismiss`, 'seller', {});
    assert.deepEqual([gone.status, gone.data], [200, { ok: true }]);
    assert.equal((await web('POST', `/call-ai/suggestions/${s.id}/dismiss`, 'seller', {})).status, 409);
    assert.equal((await web('POST', `/call-ai/suggestions/${s.id}/approve`, 'seller', { body: 'Hello', due_at: '2026-12-02 06:30:00' })).status, 409);
  }
  assert.deepEqual([count('tasks WHERE lead_id = ?', lead.A), sentTo().length], [tasksBefore, 1]);
  assert.deepEqual(audits('call_ai.suggestion_dismissed').slice(-2).map((a) => [a.actor_id, a.entity_id, a.detail]), [
    [h.ids.seller, String(task.id), `task on lead ${lead.A}`], [h.ids.seller, String(draft.id), `whatsapp on lead ${lead.A}`],
  ]);
  // Sent exactly as drafted is recorded as such.
  h.db.run(`UPDATE call_ai_suggestions SET status = 'suggested', decided_by = NULL, decided_at = NULL WHERE id = ?`, draft.id);
  await web('POST', `/call-ai/suggestions/${draft.id}/approve`, 'seller', { body: goodAnalysis().whatsapp_draft.body });
  assert.match(audits('call_ai.suggestion_approved').at(-1).detail, /sent as drafted$/);
});

test('an admin can switch task and WhatsApp suggestions off', async () => {
  await settings({ task_suggestions: false, whatsapp_drafts: false });
  const r = recording(lead.B);
  sent.length = 0;
  gemini = working();
  const done = await analyse(r.id);
  assert.equal(done.status, 'done');
  assert.equal(count('call_ai_suggestions WHERE call_ai_id = ?', done.id), 0);
  assert.match(sent[1].body.contents[0].parts[0].text, /Leave "suggested_tasks" empty\. Set whatsapp_draft\.needed to false/);
  await settings({ task_suggestions: true, whatsapp_drafts: true });
});

test('automatic mode takes only recordings on leads that arrive after it was switched on, and skips the ones not worth sending', async () => {
  const earlier = recording(lead.B);
  // Everything saved so far is from before the switch.
  h.db.run(`UPDATE call_recordings SET created_at = datetime('now', '-1 hour')`);
  gemini = working();
  await drain();
  assert.equal(job(earlier.id), undefined, 'manual mode never starts on its own');

  await settings({ mode: 'auto' });
  assert.equal((await web('GET', '/call-ai/status', 'seller')).data.message, 'AI is ready. New call recordings are analysed automatically.');
  const fresh = recording(lead.B, { phoneCallId: phoneCall(lead.B, 'incoming', 1, 95) });
  const short = recording(lead.B, { seconds: 8 });
  const long = recording(lead.B, { seconds: 31 * 60 });
  const missed = recording(lead.B, { seconds: 40, phoneCallId: phoneCall(lead.B, 'outgoing', 0, 0) });
  const unknown = recording(lead.B, { seconds: null });
  const amr = recording(lead.B, { data: Buffer.concat([Buffer.from('#!AMR\n'), randomBytes(300)]) });
  // A recording that matches no lead yet is parked, and parked recordings are never analysed.
  const parkedAudio = rec.sampleRecording(1);
  randomBytes(16).copy(parkedAudio, 60);
  const parked = rec.parkRecording({ data: parkedAudio, phone_call_id: null, user_id: h.ids.seller, duration_seconds: 95 });
  assert.equal(parked.parked, true);
  const jobsBefore = count('call_ai');
  sent.length = 0;
  await drain();

  assert.equal(job(earlier.id), undefined, 'older recordings are left alone');
  const auto = job(fresh.id);
  assert.deepEqual([auto.status, auto.requested_by, auto.step], ['done', null, 'full']);
  assert.deepEqual(
    [short, long, missed, unknown, amr].map((r) => [job(r.id).status, job(r.id).error]),
    [
      ['skipped', 'The call is shorter than 20 seconds.'],
      ['skipped', 'The call is longer than the 30-minute limit for AI.'],
      ['skipped', 'The call was not answered.'],
      ['skipped', 'The length of this call is not known. Tap Analyse to run it anyway.'],
      ['skipped', `This recording's format (AMR) cannot be transcribed.`],
    ],
  );
  assert.equal(count('call_ai'), jobsBefore + 6, 'the parked recording has no job');
  assert.equal(sent.filter((s) => isTranscription(s.body)).length, 1, 'only one recording was sent to AI');
  const shown = (await web('GET', `/call-ai/recordings/${fresh.id}`, 'seller')).data.job;
  assert.deepEqual([shown.requested_by_name, shown.status], [null, 'done']);

  // A person can still run a short call that automatic mode skipped.
  assert.equal((await analyse(short.id)).status, 'done');
  // Once today's limit is reached, new recordings wait for tomorrow instead of being skipped.
  await settings({ max_minutes_per_day: 1 });
  const waiting = recording(lead.B);
  await drain();
  assert.equal(job(waiting.id), undefined);
  await settings({ max_minutes_per_day: 120 });
  await drain();
  assert.equal(job(waiting.id).status, 'done');

  // Back to manual: nothing more is picked up.
  await settings({ mode: 'manual' });
  const later = recording(lead.B);
  await drain();
  assert.equal(job(later.id), undefined);
});

test('a job cut off by a restart goes back into the queue', async () => {
  const r = recording(lead.B);
  gemini = working();
  h.db.run(`INSERT INTO call_ai(recording_id, lead_id, status, attempts, audio_seconds, updated_at) VALUES(?, ?, 'transcribing', 1, 95, datetime('now', '-5 minutes'))`, r.id, lead.B);
  await drain();
  assert.equal(job(r.id).status, 'transcribing', 'it may still be running, so it is left for now');
  h.db.run(`UPDATE call_ai SET updated_at = datetime('now', '-16 minutes') WHERE recording_id = ?`, r.id);
  await drain();
  assert.deepEqual([job(r.id).status, job(r.id).attempts], ['done', 2]);
});

test('deleting a recording or erasing a lead takes the AI results with it', async () => {
  const r = recording(lead.B);
  gemini = working();
  const done = await analyse(r.id);
  assert.equal(count('call_ai_suggestions WHERE call_ai_id = ?', done.id), 3);
  assert.equal(rec.deleteRecording(r.id), true);
  assert.equal(job(r.id), undefined);
  assert.equal(count('call_ai_suggestions WHERE call_ai_id = ?', done.id), 0);
  assert.equal((await web('GET', `/call-ai/recordings/${r.id}`, 'seller')).status, 404);

  assert.ok(count('call_ai WHERE lead_id = ?', lead.A) > 0);
  assert.ok(count(`activities WHERE lead_id = ? AND type = 'ai_call' AND body != ''`, lead.A) > 0);
  assert.equal((await web('POST', `/leads/${lead.A}/erase`, 'admin')).status, 200);
  assert.equal(count('call_ai WHERE lead_id = ?', lead.A), 0, 'transcripts and analyses are gone');
  assert.equal(count('call_ai_suggestions WHERE lead_id = ?', lead.A), 0);
  assert.equal(count(`activities WHERE lead_id = ? AND type = 'ai_call' AND body != ''`, lead.A), 0, 'the summary text is wiped from the timeline');
  config.gemini.key = '';
});
