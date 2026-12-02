// Call module v3.0 enterprise capabilities: advanced recording policy rules, dual-SIM & privacy
// telemetry, standardized device health status, "To call back" tracking & automatic missed-call
// tasks, expiring HMAC signed streaming URLs, Excel analytics export, real estate AI intelligence,
// manager-editable AI summaries, and applying AI insights to lead fields.
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('callv3');
let h: Harness;
let rec: typeof import('../server/services/recordings.ts');
let ai: typeof import('../server/services/callAi.ts');
let secrets: typeof import('../server/services/secrets.ts');
let config: any;

const PASSWORD = 'Str0ng-test-password';
const NOW = Math.floor(Date.now() / 1000) * 1000;
const ago = (minutes: number) => NOW - minutes * 60_000;
const RANGE = `from=${encodeURIComponent(new Date(NOW - 3 * 86_400_000).toISOString())}&to=${encodeURIComponent(new Date(NOW + 86_400_000).toISOString())}`;
const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex');

const LEAD_A_PHONE = '+919700011111';
const LEAD_B_PHONE = '+919700022222';

const lead: Record<string, number> = {};
const tok: Record<string, string> = {};
const dev: Record<string, number> = {};

const realFetch = globalThis.fetch;

type Reply = { status: number; data: any };
const phone = (method: string, path: string, body?: unknown, auth = tok.seller, raw?: Buffer): Promise<Reply> =>
  realFetch(`${h.base}/api/call-sync${path}`, {
    method,
    headers: { ...(raw ? { 'Content-Type': 'audio/mp4' } : { 'Content-Type': 'application/json' }), ...(auth ? { Authorization: `Bearer ${auth}` } : {}) },
    body: raw ? new Uint8Array(raw) : body === undefined ? undefined : JSON.stringify(body),
  }).then(async (r) => ({ status: r.status, data: await r.json().catch(() => ({})) }));

const web = (method: string, path: string, who: string, body?: unknown) => h.call(method, `/api${path}`, who, body);

const devicePayload = (n: number) => ({
  key: `v3-install-${n}-abcdef`,
  android_id: `v3-android-${n}`,
  name: `Sales Phone ${n}`,
  manufacturer: 'xiaomi',
  model: 'Redmi Note 13 Pro',
  android_version: '14',
  sdk_int: 34,
  app_version: '2.2',
  app_version_code: 4,
  dialer_package: 'com.miui.Phone',
  dialer_label: 'MIUI Phone',
});

before(async () => {
  globalThis.fetch = (async (url: string | URL, init?: RequestInit) => {
    const u = String(url);
    if (u.startsWith('http://127.0.0.1')) return realFetch(url, init);
    if (u.startsWith('https://generativelanguage.googleapis.com/')) {
      const body = typeof init?.body === 'string' ? JSON.parse(init.body) : {};
      const isTranscript = Boolean(body?.contents?.[0]?.parts?.some((p: any) => p.inlineData || p.fileData));
      if (isTranscript) {
        return Response.json({
          candidates: [{
            content: {
              parts: [{
                text: JSON.stringify({
                  language: 'mixed',
                  segments: [
                    { start_seconds: 0, speaker: 'agent', text: 'Namaste sir, Archstone Realty se bol raha hoon. Aap 3 BHK flat देख रहे थे Baner में?' },
                    { start_seconds: 8, speaker: 'customer', text: 'Haan, 1.25 Cr budget hai, 1150 sq ft carpet area chahiye. Ready to move ya under construction chalega? Home loan SBI se lena hai. RERA number kya hai?' },
                    { start_seconds: 22, speaker: 'agent', text: 'Sir RERA registered project hai, Saturday site visit book kar dete hain.' },
                  ],
                  english: 'Agent: Hello sir, calling from Archstone Realty regarding 3 BHK in Baner. Customer: Yes, budget is 1.25 Cr, need 1150 sq ft carpet area, home loan from SBI. What is the RERA number? Agent: Let us book a Saturday site visit.',
                }),
              }],
            },
            finishReason: 'STOP',
          }],
        });
      }
      return Response.json({
        candidates: [{
          content: {
            parts: [{
              text: JSON.stringify({
                summary: 'Customer is looking for a 3 BHK residential flat in Baner with a 1.25 Cr budget and 1150 sq ft carpet area, needs an SBI home loan, and agreed to a Saturday site visit.',
                requirement: '3 BHK residential apartment, 1150 sq ft carpet area',
                project_discussed: 'Archstone Skyline',
                budget: '1.25 Cr',
                location_preference: 'Baner',
                unit_type: '3 BHK',
                purchase_timeline: 'Within 1 month',
                interest_level: 'high',
                qualification: 'hot',
                qualification_reason: 'Confirmed budget of 1.25 Cr and requested a Saturday site visit.',
                objections: [],
                next_steps: ['Send brochure and RERA certificate', 'Confirm Saturday site visit'],
                follow_up: {
                  callback_at: '2026-12-01T11:00',
                  callback_text: 'Tomorrow at 11 AM',
                  whatsapp_requested: true,
                  site_visit_requested: true,
                  site_visit_when: 'Saturday 11 AM',
                  documents_to_send: ['Brochure', 'Price sheet'],
                  payment_questions: ['SBI home loan eligibility'],
                  next_action: 'Book Saturday site visit',
                },
                suggested_tasks: [{ type: 'Call back', due_at: '2026-12-01T11:00', notes: 'Confirm Saturday visit' }],
                whatsapp_draft: { needed: true, language: 'English', body: 'Hello sir, sharing the 3 BHK Baner brochure and MahaRERA details.' },
                call_quality: { customer_spoke: true, too_short_or_unclear: false },
                tags: ['3bhk', 'baner'],
              }),
            }],
          },
          finishReason: 'STOP',
        }],
      });
    }
    throw new Error(`Unexpected external fetch: ${u}`);
  }) as typeof fetch;

  h = await startHarness(dir);
  rec = await import('../server/services/recordings.ts');
  ai = await import('../server/services/callAi.ts');
  secrets = await import('../server/services/secrets.ts');
  config = (await import('../server/config.ts')).config;

  await h.addUser('mgr', 'closing_manager');
  await h.addUser('seller', 'telecaller');
  await h.addUser('seller2', 'telecaller');
  h.db.run('UPDATE users SET manager_id = ? WHERE id IN (?, ?)', h.ids.mgr, h.ids.seller, h.ids.seller2);

  // Grant recording.listen to seller and mgr so they can listen and run AI on their leads' recordings.
  await web('PUT', `/users/${h.ids.seller}/permissions`, 'admin', { allow: ['recording.listen'], deny: [], data_scope: '' });
  await web('PUT', `/users/${h.ids.mgr}/permissions`, 'admin', { allow: ['recording.listen'], deny: [], data_scope: '' });

  lead.A = h.db.run(`INSERT INTO leads(name, phone, source, owner_id, stage) VALUES('Rohan Sharma', ?, 'Meta Ads', ?, 'new')`, LEAD_A_PHONE, h.ids.seller).id as number;
  lead.B = h.db.run(`INSERT INTO leads(name, phone, source, owner_id, stage) VALUES('Priya Patel', ?, 'Website', ?, 'qualified')`, LEAD_B_PHONE, h.ids.seller2).id as number;

  const r1 = await phone('POST', '/login', { email: 'seller@test.local', password: PASSWORD, v: 2, device: devicePayload(1) }, '');
  assert.equal(r1.status, 200);
  tok.seller = r1.data.token;
  dev.seller = r1.data.device.id;

  const r2 = await phone('POST', '/login', { email: 'seller2@test.local', password: PASSWORD, v: 2, device: devicePayload(2) }, '');
  assert.equal(r2.status, 200);
  tok.seller2 = r2.data.token;
  dev.seller2 = r2.data.device.id;
});

after(() => {
  globalThis.fetch = realFetch;
  h.stop();
});

test('v3.0 recording policy rules filter incoming/outgoing direction, excluded users, allowed SIMs, and excluded lead stages', async () => {
  const audio = rec.sampleRecording(1);
  randomBytes(12).copy(audio, 48);

  // Switch scope to 'all' and disable incoming recordings.
  const save1 = await web('PUT', '/call-settings', 'admin', {
    scope: 'all',
    record_incoming: false,
    record_outgoing: true,
    excluded_user_ids: [h.ids.seller2],
    allowed_sims: ['SIM 1'],
    excluded_stages: ['lost'],
  });
  assert.equal(save1.status, 200);
  assert.equal(save1.data.policy.record_incoming, false);
  assert.equal(save1.data.policy.record_outgoing, true);

  // 1. Incoming call should not want recording when record_incoming is false.
  const incomingCall = { started_ms: ago(50), type: 'incoming', number: LEAD_A_PHONE, duration_seconds: 45, sim_id: 'SIM 1' };
  const checkIn = await phone('POST', '/recordings/check', {
    v: 2, sha256: sha(audio), size: audio.length, started_ms: incomingCall.started_ms + 1000, duration_seconds: 45, number: LEAD_A_PHONE, call: incomingCall,
  }, tok.seller);
  assert.equal(checkIn.status, 200);
  assert.equal(checkIn.data.status, 'not_needed', 'Incoming recording rejected when record_incoming=false');

  // 2. Outgoing call on SIM 1 for seller should be wanted.
  const outgoingCallSim1 = { started_ms: ago(45), type: 'outgoing', number: LEAD_A_PHONE, duration_seconds: 65, sim_id: 'SIM 1' };
  const checkOutSim1 = await phone('POST', '/recordings/check', {
    v: 2, sha256: sha(audio), size: audio.length, started_ms: outgoingCallSim1.started_ms + 1000, duration_seconds: 65, number: LEAD_A_PHONE, call: outgoingCallSim1,
  }, tok.seller);
  assert.equal(checkOutSim1.status, 200);
  assert.equal(checkOutSim1.data.status, 'wanted', 'Outgoing recording on allowed SIM 1 is wanted');

  // 3. Outgoing call on SIM 2 should be rejected because allowed_sims only allows SIM 1.
  const outgoingCallSim2 = { started_ms: ago(40), type: 'outgoing', number: LEAD_A_PHONE, duration_seconds: 65, sim_id: 'SIM 2' };
  const checkOutSim2 = await phone('POST', '/recordings/check', {
    v: 2, sha256: sha(audio), size: audio.length, started_ms: outgoingCallSim2.started_ms + 1000, duration_seconds: 65, number: LEAD_A_PHONE, call: outgoingCallSim2,
  }, tok.seller);
  assert.equal(checkOutSim2.status, 200);
  assert.equal(checkOutSim2.data.status, 'not_needed', 'Outgoing recording on SIM 2 rejected when allowed_sims=["SIM 1"]');

  // 4. Excluded user (seller2) should have recordings rejected.
  const seller2Call = { started_ms: ago(38), type: 'outgoing', number: LEAD_B_PHONE, duration_seconds: 50, sim_id: 'SIM 1' };
  const checkExcludedUser = await phone('POST', '/recordings/check', {
    v: 2, sha256: sha(audio), size: audio.length, started_ms: seller2Call.started_ms + 1000, duration_seconds: 50, number: LEAD_B_PHONE, call: seller2Call,
  }, tok.seller2);
  assert.equal(checkExcludedUser.status, 200);
  assert.equal(checkExcludedUser.data.status, 'not_needed', 'Excluded employee recording rejected');

  // 5. Excluded lead stage ('lost') should reject recordings.
  h.db.run(`UPDATE leads SET stage = 'lost' WHERE id = ?`, lead.A);
  const lostLeadCall = { started_ms: ago(35), type: 'outgoing', number: LEAD_A_PHONE, duration_seconds: 70, sim_id: 'SIM 1' };
  const checkLostStage = await phone('POST', '/recordings/check', {
    v: 2, sha256: sha(audio), size: audio.length, started_ms: lostLeadCall.started_ms + 1000, duration_seconds: 70, number: LEAD_A_PHONE, call: lostLeadCall,
  }, tok.seller);
  assert.equal(checkLostStage.status, 200);
  assert.equal(checkLostStage.data.status, 'not_needed', 'Excluded lead stage recording rejected');

  // Restore lead stage and reset policy to allow all recordings.
  h.db.run(`UPDATE leads SET stage = 'qualified' WHERE id = ?`, lead.A);
  const reset = await web('PUT', '/call-settings', 'admin', {
    scope: 'all',
    record_incoming: true,
    record_outgoing: true,
    excluded_user_ids: [],
    allowed_sims: [],
    excluded_stages: [],
    auto_callback_task_on_missed: true,
    daily_call_target: 45,
    daily_talk_minutes_target: 90,
  });
  assert.equal(reset.status, 200);
});

test('v3.0 heartbeat stores dual-SIM selection, on-device private numbers count, live call state, and standardized health status', async () => {
  const hb = await phone('POST', '/heartbeat', {
    v: 2,
    battery_percent: 82,
    charging: true,
    network: 'wifi',
    permissions: { call_log: true, audio: true, notifications: true, battery_unrestricted: true, folder: true },
    recording_source: 'folder',
    recording_folder: 'MIUI/sound_recorder/call_rec',
    selected_sim: 'SIM 1',
    sim_slots: ['SIM 1', 'SIM 2'],
    private_numbers_count: 3,
    call_state: 'offhook',
    queue: { calls: 0, pending: 0, failed: 0 },
    notice_ack: true,
  }, tok.seller);
  assert.equal(hb.status, 200);

  const devicesRes = await web('GET', '/call-devices', 'admin');
  assert.equal(devicesRes.status, 200);
  const sellerDevice = devicesRes.data.devices.find((d: any) => d.id === dev.seller);
  assert.ok(sellerDevice);
  assert.equal(sellerDevice.selected_sim, 'SIM 1');
  assert.deepEqual(sellerDevice.sim_slots, ['SIM 1', 'SIM 2']);
  assert.equal(sellerDevice.private_numbers_count, 3);
  assert.equal(sellerDevice.call_state, 'offhook');
  assert.equal(sellerDevice.health_status, 'FULLY SUPPORTED');
  assert.ok(Array.isArray(sellerDevice.troubleshooting) && sellerDevice.troubleshooting.length > 0);

  // When permissions are missing on seller2's device, health_status should be PERMISSION REQUIRED.
  await phone('POST', '/heartbeat', {
    v: 2,
    battery_percent: 55,
    charging: false,
    network: 'mobile',
    permissions: { call_log: true, audio: false, notifications: true, battery_unrestricted: false, folder: false },
    recording_source: 'none',
    queue: { calls: 0, pending: 0, failed: 0 },
  }, tok.seller2);
  const devicesRes2 = await web('GET', '/call-devices', 'admin');
  const seller2Device = devicesRes2.data.devices.find((d: any) => d.id === dev.seller2);
  assert.equal(seller2Device.health_status, 'PERMISSION REQUIRED');

  // Employees monitor endpoint reflects live call_state and configured daily targets.
  const empRes = await web('GET', `/call-monitor/employees?${RANGE}`, 'admin');
  assert.equal(empRes.status, 200);
  const sellerRow = empRes.data.rows.find((e: any) => e.user_id === h.ids.seller);
  assert.ok(sellerRow);
  assert.equal(sellerRow.call_state, 'offhook');
  assert.equal(sellerRow.daily_call_target, 45);
  assert.equal(sellerRow.daily_talk_minutes_target, 90);
});

test('v3.0 missed call auto-creates callback task when enabled and powers the "To call back" filter until returned', async () => {
  // Remove earlier test calls so we can test the missed -> callback lifecycle cleanly.
  h.db.run('DELETE FROM phone_calls');

  const missedTime = ago(25);
  const syncMissed = await phone('POST', '/calls', {
    v: 2,
    calls: [{ started_ms: missedTime, type: 'missed', number: LEAD_A_PHONE, duration_seconds: 0, sim_id: 'SIM 1' }],
  }, tok.seller);
  assert.equal(syncMissed.status, 200);

  // Verify a 'Call back' task was created and linked to phone_calls.callback_task_id.
  const callRow = h.db.get('SELECT * FROM phone_calls WHERE started_s = ?', Math.floor(missedTime / 1000));
  assert.ok(callRow?.callback_task_id, 'callback_task_id should be populated on missed call');
  const task = h.db.get('SELECT * FROM tasks WHERE id = ?', callRow.callback_task_id);
  assert.equal(task?.type, 'Call back');
  assert.equal(task?.lead_id, lead.A);

  // Verify the call appears in the "To call back" filter and overview count.
  const toCallBackList = await web('GET', `/phone-calls?${RANGE}&to_call_back=1`, 'admin');
  assert.equal(toCallBackList.status, 200);
  assert.equal(toCallBackList.data.total, 1);
  assert.equal(toCallBackList.data.rows[0].needs_callback, true);
  assert.equal(toCallBackList.data.rows[0].callback_task_id, callRow.callback_task_id);

  const ov1 = await web('GET', `/call-monitor/overview?${RANGE}`, 'admin');
  assert.equal(ov1.status, 200);
  assert.equal(ov1.data.to_call_back, 1);

  // Now sync a subsequent answered call to the same lead (120 seconds duration).
  const callbackTime = ago(15);
  const syncCallback = await phone('POST', '/calls', {
    v: 2,
    calls: [{ started_ms: callbackTime, type: 'outgoing', number: LEAD_A_PHONE, duration_seconds: 120, sim_id: 'SIM 1' }],
  }, tok.seller);
  assert.equal(syncCallback.status, 200);

  // Now "To call back" should be 0 because the missed call was returned.
  const toCallBackAfter = await web('GET', `/phone-calls?${RANGE}&to_call_back=1`, 'admin');
  assert.equal(toCallBackAfter.status, 200);
  assert.equal(toCallBackAfter.data.total, 0);

  // Test min_duration filter (min_duration=60 returns only the 120s answered call).
  const minDurRes = await web('GET', `/phone-calls?${RANGE}&min_duration=60`, 'admin');
  assert.equal(minDurRes.status, 200);
  assert.equal(minDurRes.data.total, 1);
  assert.equal(minDurRes.data.rows[0].duration_seconds, 120);
});

let uploadedRecordingId = 0;

test('v3.0 expiring HMAC signed URLs stream recordings securely and reject expired or tampered tokens', async () => {
  const callTime = ago(15);
  const audio = rec.sampleRecording(2);
  randomBytes(16).copy(audio, 64);

  const up = await phone('POST', `/recordings?${new URLSearchParams({
    v: '2',
    sha256: sha(audio),
    started_ms: String(callTime + 2000),
    duration_seconds: '120',
    filename: 'Baner_3BHK_Inquiry.wav',
    call_started_ms: String(callTime),
    call_type: 'outgoing',
    call_number: LEAD_A_PHONE,
    call_duration: '120',
  })}`, undefined, tok.seller, audio);
  assert.equal(up.status, 201);
  assert.ok(up.data.id);
  uploadedRecordingId = up.data.id;

  // Create a signed URL as seller.
  const signedRes = await web('POST', `/call-recordings/${uploadedRecordingId}/signed-url`, 'seller', { download: false });
  assert.equal(signedRes.status, 200);
  assert.ok(signedRes.data.token);
  assert.equal(signedRes.data.expires_in_seconds, 900);

  // Stream using the signed URL without cookies (simulating <audio> or external player).
  const streamRes = await realFetch(`${h.base}${signedRes.data.url}`);
  assert.equal(streamRes.status, 200);
  const streamedBytes = Buffer.from(await streamRes.arrayBuffer());
  assert.deepEqual(streamedBytes, audio);

  // Tampered token must be rejected with 403.
  const tamperedRes = await realFetch(`${h.base}${signedRes.data.url}tampered`);
  assert.equal(tamperedRes.status, 403);

  // Expired token must be rejected with 403.
  const expiredTs = Math.floor(Date.now() / 1000) - 10;
  const expiredSig = secrets.signHmac(`rec:${uploadedRecordingId}:${h.ids.seller}:${expiredTs}:0`);
  const expiredRes = await realFetch(`${h.base}/api/call-recordings/${uploadedRecordingId}/stream?uid=${h.ids.seller}&expires=${expiredTs}&dl=0&sig=${expiredSig}`);
  assert.equal(expiredRes.status, 403);

  // Verify audit_log entries for signed_play_url.
  const signedAudits = h.db.all(`SELECT * FROM audit_log WHERE action = 'recording.signed_play_url' AND entity_id = ?`, String(uploadedRecordingId));
  assert.equal(signedAudits.length, 1);
});

test('v3.0 Excel analytics export produces a valid multi-sheet .xlsx workbook and records an audit entry', async () => {
  const res = await realFetch(`${h.base}/api/call-monitor/export.xlsx?${RANGE}`, {
    headers: { cookie: h.cookie('admin') },
  });
  assert.equal(res.status, 200);
  assert.ok(res.headers.get('content-type')?.includes('spreadsheetml.sheet'));
  const buf = Buffer.from(await res.arrayBuffer());
  // XLSX is a ZIP archive starting with 'PK' (0x50, 0x4b).
  assert.equal(buf[0], 0x50);
  assert.equal(buf[1], 0x4b);
  assert.ok(buf.length > 2000, 'Workbook should contain populated sheets');

  const exportAudits = h.db.all(`SELECT * FROM audit_log WHERE action = 'call.export_xlsx'`);
  assert.equal(exportAudits.length, 1);
});

test('v3.0 Real Estate AI intelligence extraction, manager-editable summaries, and apply-to-lead workflow', async () => {
  // Enable AI analysis with a test Gemini key.
  config.demoMode = false;
  config.gemini.key = 'test-gemini-key-123456';
  await web('PUT', '/call-ai/settings', 'admin', { enabled: true });

  const startRes = await web('POST', `/call-ai/recordings/${uploadedRecordingId}/analyse`, 'seller', {});
  assert.equal(startRes.status, 202);
  for (let i = 0; i < 10 && await ai.callAiTick(); i += 1);

  const jobRes = await web('GET', `/call-ai/recordings/${uploadedRecordingId}`, 'seller');
  assert.equal(jobRes.status, 200);
  const job = jobRes.data.job;
  assert.equal(job.status, 'done');

  // Verify Real Estate Intelligence fields.
  assert.ok(job.real_estate, 'real_estate object should be present on completed AI job');
  assert.equal(job.real_estate.property_type, 'Residential');
  assert.equal(job.real_estate.budget_lakhs, 125);
  assert.equal(job.real_estate.carpet_area, '1150 sq ft');
  assert.equal(job.real_estate.loan_required, 'Yes');
  assert.equal(job.real_estate.site_visit_interest, 'Interested (Saturday 11 AM)');
  assert.equal(job.real_estate.lead_temperature, 'Hot');
  assert.ok(job.real_estate.conversion_probability >= 70);
  assert.ok(job.real_estate.agent_performance.score >= 60);
  assert.ok(job.real_estate.customer_questions.length >= 1);

  // Verify hot lead notification was sent to the manager.
  const hotNotif = h.db.get(`SELECT * FROM notifications WHERE user_id = ? AND title LIKE 'Hot lead identified%'`, h.ids.mgr);
  assert.ok(hotNotif, 'Manager should receive a Hot lead identified notification');

  // Telecaller without calls.monitor cannot edit the AI summary.
  const forbiddenEdit = await web('PATCH', `/call-ai/recordings/${uploadedRecordingId}`, 'seller', {
    summary: 'Telecaller attempt to edit summary directly',
  });
  assert.equal(forbiddenEdit.status, 403);

  // Manager (closing_manager has calls.monitor) can edit the AI summary, preserving original_summary.
  const originalSummary = job.analysis.summary;
  const mgrEdit = await web('PATCH', `/call-ai/recordings/${uploadedRecordingId}`, 'mgr', {
    summary: 'Manager verified: 3 BHK Baner, 1.25 Cr budget (1150 sq.ft. carpet), SBI loan required, Saturday site visit confirmed.',
    qualification: 'hot',
  });
  assert.equal(mgrEdit.status, 200);
  assert.equal(mgrEdit.data.job.original_summary, originalSummary);
  assert.ok(mgrEdit.data.job.edited_by_name);
  assert.ok(mgrEdit.data.job.edited_at);
  assert.equal(
    mgrEdit.data.job.analysis.summary,
    'Manager verified: 3 BHK Baner, 1.25 Cr budget (1150 sq.ft. carpet), SBI loan required, Saturday site visit confirmed.',
  );

  // Apply AI insights to lead fields.
  const applyRes = await web('POST', `/call-ai/recordings/${uploadedRecordingId}/apply-to-lead`, 'seller', {});
  assert.equal(applyRes.status, 200);
  assert.ok(applyRes.data.updated_fields.some((f: string) => f.startsWith('Budget (Lakhs):')));
  assert.ok(applyRes.data.updated_fields.some((f: string) => f.startsWith('Configuration:')));
  assert.ok(applyRes.data.updated_fields.some((f: string) => f.startsWith('Location:')));

  const updatedLead = h.db.get('SELECT * FROM leads WHERE id = ?', lead.A);
  assert.equal(updatedLead.budget_lakhs, 125);
  assert.equal(updatedLead.configuration, '3 BHK');
  assert.equal(updatedLead.preferred_location, 'Baner');
  // The AI never sets the temperature itself: it waits as a suggestion until a person confirms it.
  assert.ok(applyRes.data.updated_fields.some((f: string) => f.startsWith('Temperature suggested: Hot')));
  assert.notEqual(updatedLead.temperature_set_by, h.ids.seller);
  const suggestion = h.db.get(`SELECT id, value, source FROM lead_suggestions WHERE lead_id = ? AND status = 'pending'`, lead.A);
  assert.equal(suggestion.value, 'Hot');
  assert.equal(suggestion.source, 'Call AI');
  assert.equal((await web('POST', `/suggestions/${suggestion.id}/accept`, 'seller', {})).status, 200);
  const confirmed = h.db.get('SELECT temperature, temperature_set_by FROM leads WHERE id = ?', lead.A);
  assert.equal(confirmed.temperature, 'Hot');
  assert.equal(confirmed.temperature_set_by, h.ids.seller, 'set by the person who confirmed');
});
