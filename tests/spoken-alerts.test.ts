// Release E: spoken alerts. The server only marks which fixed sentence a new alert may use (a key from the shared
// dictionary), and only when the company, the person's role, the person's own switch, quiet hours and duty all allow
// it. Rows never carry words; the browser looks the sentence up. The clock is injected, so nothing here depends on the
// time of day (as in commit f69ec25). The browser half (web/src/lib/spokenAlerts.ts) runs here with a stubbed window.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('spoken-alerts');
let h: Harness;
let alerts: typeof import('../server/services/alerts.ts');
let dict: typeof import('../shared/spokenAlerts.ts');
let core: typeof import('../server/services/core.ts');

// 2026-06-10 12:00 India time: never inside the default quiet hours (21:00-08:00).
const NOW = Date.parse('2026-06-10T06:30:00Z');
const stored = (ms: number) => new Date(ms).toISOString().slice(0, 19).replace('T', ' ');
const ALL_DAYS = '0,1,2,3,4,5,6';

function addNote(who: string, kind: string, title: string, o: { ageMs?: number; read?: boolean; body?: string } = {}) {
  return h.db.run('INSERT INTO notifications(user_id, title, body, link, kind, created_at, read_at) VALUES(?, ?, ?, ?, ?, ?, ?)',
    h.ids[who], title, o.body ?? 'Rahul Sharma · 9876543210', '/leads/1', kind, stored(NOW - (o.ageMs ?? 60_000)), o.read ? stored(NOW) : null).id as number;
}
const rulesWith = (extra: Record<string, unknown>) => h.db.setSetting('alert_rules', { quiet_enabled: true, quiet_start: 21, quiet_end: 8, spoken_enabled: true, ...extra });
const myPrefs = (who: string, spoken: unknown) => h.db.run('UPDATE users SET alert_prefs = ? WHERE id = ?', JSON.stringify({ push: {}, whatsapp: {}, spoken }), h.ids[who]);
const bell = async (who = 'rep') => (await h.call('GET', '/api/notifications', who)).data;
const keyed = (data: any) => data.notifications.filter((n: any) => 'spoken_key' in n);

before(async () => {
  h = await startHarness(dir);
  alerts = await import('../server/services/alerts.ts');
  dict = await import('../shared/spokenAlerts.ts');
  core = await import('../server/services/core.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('boss', 'closing_manager');
  alerts.spokenClock.now = () => NOW;
});
after(() => { alerts.spokenClock.now = () => Date.now(); h.stop(); });
beforeEach(() => {
  h.db.run('DELETE FROM notifications');
  h.db.run(`DELETE FROM settings WHERE key IN ('alert_rules', 'features')`);
  h.db.run(`UPDATE users SET alert_prefs = '{}', weekly_off = '', shift_start = '', shift_end = ''`);
});

// ---------- The dictionary ----------
/** Real titles from the notify / notifyUrgent / alertUser calls in server/ (see audit-e-alerts.md section 2). */
const REAL: [string, string, string | null][] = [
  ['new_lead', 'New lead assigned', 'new_lead'],
  ['new_lead', 'Lead assigned to you', 'new_lead'],
  ['new_lead', 'Existing lead enquired again', 'new_lead'],
  ['new_lead', '12 new numbers to call', 'new_lead'],
  ['new_lead', '3 leads assigned to you', 'new_lead'],
  ['new_lead', 'Call this new lead now', 'new_lead'],
  ['new_lead', 'Test alert', 'new_lead'],
  ['followup', 'Follow-up due: Call back', 'followup_due'],
  ['followup', 'Your follow-ups today', 'followup_due'],
  ['followup', 'Call Rahul Sharma about the 2BHK', 'followup_due'],
  ['overdue', 'Follow-up overdue: Site visit', 'followup_overdue'],
  ['team', 'Team follow-up overdue', 'team_overdue'],
  ['team', 'Message from Priya Patil', 'staff_message'],
  ['team', "Download this week's backup", null],
  ['message', 'New WhatsApp message', 'whatsapp'],
  ['security', 'Priya Patil took a screenshot', 'security'],
  ['security', 'Security alert: many failed sign-ins', 'security'],
  ['ai_job', 'Morning list done', 'ai_job'],
  ['', 'AI change waiting for approval', 'ai_change'],
  ['', 'Approval needed', 'approval'],
  ['', 'Broadcast needs approval', 'approval'],
  ['', 'Lead turned hot', 'hot_lead'],
  ['', 'Hot lead identified on call', 'hot_lead'],
  ['', 'Missed call: callback task created', 'missed_call'],
  ['', 'Payment overdue', 'payment_overdue'],
  ['', 'Response time missed', 'response_due'],
  ['', 'New lead is waiting', 'response_due'],
  ['', 'Fresh lead still not called', 'response_due'],
  ['', 'Customer wants a site visit', 'site_visit'],
  ['', 'Phone recording upload failed', null],
  ['', 'A call recording was flagged', null],
  ['', 'New calling list', null],
  ['', 'More numbers for you', null],
  ['', 'Calling list re-split', null],
  ['', 'Campaign approved', null],
  ['', 'Campaign rejected', null],
  ['', 'Booking approved', null],
  ['', 'Discount rejected', null],
  ['', 'Follow-ups handed to you', null],
  ['', 'Your AI change was approved and done', null],
  ['', 'Your AI change was turned down', null],
  ['', 'Campaign draft needs a fix', null],
  ['', 'Lead has gone quiet', null],
  ['', 'Lead was reassigned', null],
  ['', 'Weekly report is ready', null],
  ['', 'Employee phone stopped syncing', null],
  ['', 'Lead scoring updated', null],
  ['', 'WhatsApp lead is ready for you', null],
  ['', 'Numbers moved to you', null],
  ['', 'Rahul Sharma 9876543210', null],
  ['something_new', 'New lead assigned', null],
];

test('every real notification title maps to a fixed sentence (or none); no sentence holds a digit or a name', () => {
  for (const [kind, title, want] of REAL) assert.equal(dict.spokenKeyFor({ kind, title }), want, `${kind || "''"} / ${title}`);
  for (const key of dict.SPOKEN_KEYS) {
    for (const lang of ['en', 'hi', 'mr'] as const) {
      const phrase = dict.SPOKEN_PHRASES[key][lang];
      assert.ok(phrase && phrase.trim().length > 3, `${key} ${lang}`);
      assert.doesNotMatch(phrase, /\p{Nd}/u, `${key} ${lang} has no digit in any script`);
      assert.doesNotMatch(phrase, /Rahul|Priya|Sharma|Patil|₹|@/);
    }
    assert.ok(['high', 'normal', 'low'].includes(dict.PRIORITY[key]));
    assert.ok(dict.SPOKEN_LABELS[key]);
  }
  assert.deepEqual(Object.keys(dict.SPOKEN_PHRASES).sort(), [...dict.SPOKEN_KEYS].sort());
  assert.equal(dict.PRIORITY.followup_overdue, 'high');
  assert.equal(dict.PRIORITY.new_lead, 'normal');
  assert.equal(dict.PRIORITY.ai_job, 'low');
  assert.equal(dict.summaryPhrase(2, 'en'), 'And 2 more alerts.');
  assert.equal(dict.summaryPhrase(1, 'en'), 'And 1 more alert.');
  assert.match(dict.summaryPhrase(3, 'hi'), /3/);
  assert.match(dict.summaryPhrase(3, 'mr'), /3/);
  assert.equal(dict.summaryPhrase(-5, 'en'), 'And 1 more alert.');
});

// ---------- GET /notifications ----------
test('nothing is marked while the company has spoken alerts off (the default), and rows never carry words', async () => {
  myPrefs('rep', { enabled: true });
  addNote('rep', 'new_lead', 'New lead assigned');
  const data = await bell();
  assert.deepEqual(data.spoken, { on: false, min_priority: 'normal' });
  assert.equal(keyed(data).length, 0);
  assert.equal((await h.call('GET', '/api/settings', 'admin')).data.settings.alert_rules.spoken_enabled, false);
});

test('marked only when every check passes; each failing check alone turns it off', async () => {
  const fresh = addNote('rep', 'new_lead', 'New lead assigned');
  addNote('rep', 'ai_job', 'Morning list done');
  rulesWith({});
  myPrefs('rep', { enabled: true });
  let data = await bell();
  assert.equal(data.spoken.on, true);
  const row = data.notifications.find((n: any) => n.id === fresh);
  assert.equal(row.spoken_key, 'new_lead');
  assert.equal(row.priority, 'normal');
  assert.equal(keyed(data).length, 1, 'the low-priority AI job is below the default lowest priority');
  for (const n of data.notifications) {
    assert.ok(!Object.values(dict.SPOKEN_PHRASES).some((p) => Object.values(p).some((w) => JSON.stringify(n).includes(w))), 'no sentence in the row');
  }

  const offCases: [string, () => void][] = [
    ['company off', () => rulesWith({ spoken_enabled: false })],
    ['role not allowed', () => rulesWith({ spoken_roles: ['admin', 'closing_manager'] })],
    ['person blocked', () => rulesWith({ spoken_blocked_users: [h.ids.rep] })],
    ['person has not switched it on', () => myPrefs('rep', { enabled: false })],
    ['switch not exactly true', () => myPrefs('rep', { enabled: 'yes' })],
    ['quiet hour', () => rulesWith({ quiet_enabled: true, quiet_start: 11, quiet_end: 13 })],
    ['quiet hours past midnight', () => rulesWith({ quiet_enabled: true, quiet_start: 10, quiet_end: 2 })],
    ['off duty (weekly off)', () => { h.db.setSetting('features', { duty: true }); h.db.run('UPDATE users SET weekly_off = ? WHERE id = ?', ALL_DAYS, h.ids.rep); }],
    ['off duty (outside the shift)', () => { h.db.setSetting('features', { duty: true }); h.db.run(`UPDATE users SET shift_start = '14:00', shift_end = '22:00' WHERE id = ?`, h.ids.rep); }],
  ];
  for (const [name, apply] of offCases) {
    rulesWith({});
    myPrefs('rep', { enabled: true });
    h.db.run(`DELETE FROM settings WHERE key = 'features'`);
    h.db.run(`UPDATE users SET weekly_off = '', shift_start = '', shift_end = '' WHERE id = ?`, h.ids.rep);
    apply();
    data = await bell();
    assert.equal(data.spoken.on, false, name);
    assert.equal(keyed(data).length, 0, name);
  }

  // Off duty does not matter when the company says so; an allowed role and other people's blocks do not matter either.
  rulesWith({ spoken_respect_duty: false, spoken_roles: ['telecaller'], spoken_blocked_users: [h.ids.boss] });
  myPrefs('rep', { enabled: true });
  h.db.setSetting('features', { duty: true });
  h.db.run('UPDATE users SET weekly_off = ? WHERE id = ?', ALL_DAYS, h.ids.rep);
  data = await bell();
  assert.equal(data.spoken.on, true);
  assert.equal(keyed(data).length, 1);
  // On duty with duty respected: on.
  rulesWith({});
  h.db.run(`UPDATE users SET weekly_off = '', shift_start = '09:00', shift_end = '18:00' WHERE id = ?`, h.ids.rep);
  assert.equal((await bell()).spoken.on, true);
});

test('per row: read, older than five minutes, no sentence, a kind switched off or below the lowest priority are not marked', async () => {
  rulesWith({});
  myPrefs('rep', { enabled: true, kinds: { whatsapp: false } });
  const ok = addNote('rep', 'new_lead', 'New lead assigned', { ageMs: 4 * 60_000 });
  const old = addNote('rep', 'new_lead', 'New lead assigned', { ageMs: 6 * 60_000 });
  const read = addNote('rep', 'new_lead', 'New lead assigned', { read: true });
  const unknown = addNote('rep', '', 'Lead has gone quiet');
  const off = addNote('rep', 'message', 'New WhatsApp message', { body: 'Rahul: call me on 9876543210' });
  const hot = addNote('rep', '', 'Lead turned hot');
  const future = addNote('rep', 'new_lead', 'New lead assigned', { ageMs: -60_000 });
  let data = await bell();
  const by = (id: number) => data.notifications.find((n: any) => n.id === id);
  assert.equal(by(ok).spoken_key, 'new_lead');
  for (const id of [old, read, unknown, off]) assert.ok(!('spoken_key' in by(id)), String(id));
  assert.equal(by(hot).spoken_key, 'hot_lead');
  assert.equal(by(hot).priority, 'high');
  assert.equal(by(future).spoken_key, 'new_lead', 'a row made a moment "after" the clock still counts');

  rulesWith({ spoken_min_priority: 'high' });
  data = await bell();
  assert.equal(data.spoken.min_priority, 'high');
  assert.ok(!('spoken_key' in by(ok)), 'normal is below high');
  assert.equal(by(hot).spoken_key, 'hot_lead');

  rulesWith({ spoken_min_priority: 'low' });
  addNote('rep', 'ai_job', 'Morning list done');
  data = await bell();
  assert.ok(data.notifications.some((n: any) => n.spoken_key === 'ai_job' && n.priority === 'low'));
  // A damaged lowest priority falls back to normal.
  rulesWith({ spoken_min_priority: 'loud' });
  assert.equal((await bell()).spoken.min_priority, 'normal');
});

// ---------- Saving ----------
test('PUT /account/alerts saves spoken choices without wiping phone or WhatsApp choices, and the other way round', async () => {
  const put = (body: unknown) => h.call('PUT', '/api/account/alerts', 'rep', body);
  const prefs = async () => (await h.call('GET', '/api/account', 'rep')).data.alert_prefs;
  assert.deepEqual((await prefs()).spoken, { enabled: false, kinds: {} }, 'off by default');
  assert.equal((await put({ push: { new_lead: false }, whatsapp: { overdue: false } })).status, 200);
  assert.equal((await put({ spoken: { enabled: true, kinds: { ai_job: false, whatsapp: false } } })).status, 200);
  let p = await prefs();
  assert.deepEqual(p.push, { new_lead: false });
  assert.deepEqual(p.whatsapp, { overdue: false });
  assert.deepEqual(p.spoken, { enabled: true, kinds: { ai_job: false, whatsapp: false } });

  assert.equal((await put({ push: { followup: false }, whatsapp: { overdue: false } })).status, 200);
  p = await prefs();
  assert.deepEqual(p.spoken, { enabled: true, kinds: { ai_job: false, whatsapp: false } }, 'an older screen keeps the spoken choices');
  assert.deepEqual(p.push, { followup: false });

  assert.equal((await put({ spoken: { enabled: false } })).status, 200);
  p = await prefs();
  assert.deepEqual(p.spoken, { enabled: false, kinds: { ai_job: false, whatsapp: false } }, 'kinds not sent are kept');
  assert.deepEqual(p.push, { followup: false });
  assert.equal((await put({ spoken: { enabled: true, kinds: { not_a_key: true } } })).status, 200);
  assert.ok(!('not_a_key' in (await prefs()).spoken.kinds), 'unknown kinds are dropped');
  assert.equal((await put({ spoken: { kinds: {} } })).status, 400, 'enabled must be sent');

  // What the Account page shows about the company side.
  let me = (await h.call('GET', '/api/account', 'rep')).data;
  assert.deepEqual(me.spoken_company, { enabled: false, allowed: false });
  rulesWith({ spoken_roles: ['telecaller'] });
  me = (await h.call('GET', '/api/account', 'rep')).data;
  assert.deepEqual(me.spoken_company, { enabled: true, allowed: true });
  assert.deepEqual((await h.call('GET', '/api/account', 'boss')).data.spoken_company, { enabled: true, allowed: false });
});

test('PUT /settings/alerts keeps the spoken settings when an older screen does not send them', async () => {
  const get = async () => (await h.call('GET', '/api/settings', 'admin')).data.settings.alert_rules;
  const base = await get();
  assert.deepEqual([base.spoken_enabled, base.spoken_roles, base.spoken_blocked_users, base.spoken_min_priority, base.spoken_respect_duty], [false, [], [], 'normal', true]);
  const r = await h.call('PUT', '/api/settings/alerts', 'admin', {
    ...base, spoken_enabled: true, spoken_roles: ['telecaller', 'telecaller'], spoken_blocked_users: [h.ids.boss], spoken_min_priority: 'high', spoken_respect_duty: false,
  });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  const old: Record<string, unknown> = { ...base };
  for (const k of ['spoken_enabled', 'spoken_roles', 'spoken_blocked_users', 'spoken_min_priority', 'spoken_respect_duty']) delete old[k];
  assert.equal((await h.call('PUT', '/api/settings/alerts', 'admin', { ...old, quiet_start: 22 })).status, 200);
  const now = await get();
  assert.equal(now.quiet_start, 22);
  assert.deepEqual([now.spoken_enabled, now.spoken_roles, now.spoken_blocked_users, now.spoken_min_priority, now.spoken_respect_duty], [true, ['telecaller'], [h.ids.boss], 'high', false]);
  assert.match(h.db.get(`SELECT detail FROM audit_log WHERE action = 'settings.alerts' ORDER BY id DESC`).detail, /spoken alerts on/);
  assert.equal((await h.call('PUT', '/api/settings/alerts', 'admin', { ...old, spoken_roles: ['king'] })).status, 400);
  assert.equal((await h.call('PUT', '/api/settings/alerts', 'admin', { ...old, spoken_min_priority: 'loud' })).status, 400);
  assert.equal((await h.call('PUT', '/api/settings/alerts', 'rep', { ...old })).status, 403);
});

test('the live update (Server-Sent Events) still carries only a topic, never alert words', async () => {
  rulesWith({});
  myPrefs('rep', { enabled: true });
  const ctrl = new AbortController();
  const res = await fetch(`${h.base}/api/events`, { headers: { cookie: h.cookie('rep') }, signal: ctrl.signal });
  assert.equal(res.status, 200);
  const reader = res.body!.getReader();
  const decoder = new TextDecoder();
  let text = '';
  const readUntil = async (needle: string) => {
    const stop = Date.now() + 3000;
    while (!text.includes(needle) && Date.now() < stop) {
      const chunk = await Promise.race([reader.read(), new Promise<null>((r) => setTimeout(() => r(null), 200))]);
      if (chunk && !chunk.done) text += decoder.decode(chunk.value, { stream: true });
    }
  };
  await readUntil('retry:');
  core.notify(h.ids.rep, 'New WhatsApp message', 'Rahul Sharma: call me on 9876543210', '/inbox/1', { kind: 'message', push: false });
  await readUntil('event: change');
  ctrl.abort();
  const events = text.split('\n\n').filter((e) => e.includes('event: change'));
  assert.equal(events.length, 1, text);
  assert.equal(events[0].trim(), 'event: change\ndata: {"topic":"notifications"}');
  assert.ok(!/Rahul|9876|WhatsApp|spoken/i.test(text));
});

// ---------- The browser half ----------
interface Stub { spoken: string[]; langs: string[]; cancels: number }
function browser(o: { tts?: boolean; visible?: boolean; app?: boolean; device?: string | null; lang?: string } = {}): Stub {
  const stub: Stub = { spoken: [], langs: [], cancels: 0 };
  const store = new Map<string, string>();
  if (o.device !== undefined && o.device !== null) store.set('archstone-spoken-alerts', o.device);
  if (o.lang) store.set('ai-voice-lang', o.lang);
  const synth = {
    paused: false, speak: (u: any) => { stub.spoken.push(u.text); stub.langs.push(u.lang); setTimeout(() => u.onend?.(), 0); }, cancel: () => { stub.cancels++; }, resume: () => undefined,
    getVoices: () => [{ lang: 'en-IN', name: 'English' }, { lang: 'hi-IN', name: 'Hindi' }, { lang: 'mr-IN', name: 'Marathi' }],
    addEventListener: () => undefined, removeEventListener: () => undefined,
  };
  const g = globalThis as any;
  g.window = { isSecureContext: true, ...(o.tts === false ? {} : { speechSynthesis: synth }), ...(o.app ? { ArchstoneApp: {} } : {}) };
  g.document = { visibilityState: o.visible === false ? 'hidden' : 'visible' };
  g.localStorage = { getItem: (k: string) => store.get(k) ?? null, setItem: (k: string, v: string) => { store.set(k, v); } };
  if (o.tts === false) delete g.SpeechSynthesisUtterance;
  else g.SpeechSynthesisUtterance = class { text: string; lang = ''; voice: unknown = null; rate = 1; volume = 1; onstart: any; onend: any; onerror: any; constructor(t: string) { this.text = t; } };
  return stub;
}
function clearBrowser() {
  const g = globalThis as any;
  for (const k of ['window', 'document', 'localStorage', 'SpeechSynthesisUtterance']) delete g[k];
}
const tick = () => new Promise((r) => setTimeout(r, 5));

test('speakAlerts (browser): speaks one fixed sentence for the most important alert, plus "And N more", in the chosen language', async () => {
  const voice = await import('../web/src/lib/voice.ts');
  const spoken = await import('../web/src/lib/spokenAlerts.ts');
  const realNow = Date.now;
  let now = realNow();
  Date.now = () => now;
  const next = () => { voice.stopSpeaking(); now += 11_000; };
  try {
    let s = browser();
    spoken.speakAlerts([{ id: 1, spoken_key: 'new_lead', priority: 'normal' }, { id: 2, spoken_key: 'followup_overdue', priority: 'high' }, { id: 3 }], { on: true });
    await tick();
    assert.equal(s.spoken.join(' '), 'A follow-up is overdue. And 1 more alert.', 'the high one first; the row with no key does not count');
    assert.equal(voice.isSpeaking(), false, 'finished');
    next();

    s = browser({ lang: 'hi' });
    spoken.speakAlerts([{ id: 4, spoken_key: 'new_lead' }], { on: true });
    await tick();
    assert.match(s.spoken.join(' '), /नई लीड/);
    assert.ok(s.langs.every((l) => l === 'hi-IN'));
    next();

    // Each of these alone keeps it silent.
    const silent: [string, () => Stub, unknown][] = [
      ['server says off', () => browser(), { on: false }],
      ['no spoken state', () => browser(), undefined],
      ['device switched off', () => browser({ device: '0' }), { on: true }],
      ['tab hidden', () => browser({ visible: false }), { on: true }],
      ['Android app', () => browser({ app: true }), { on: true }],
      ['no device voice', () => browser({ tts: false }), { on: true }],
    ];
    for (const [name, make, state] of silent) {
      const st = make();
      spoken.speakAlerts([{ id: 9, spoken_key: 'new_lead' }], state as any);
      await tick();
      assert.deepEqual(st.spoken, [], name);
      now += 11_000;
    }
    s = browser();
    spoken.speakAlerts([{ id: 10, spoken_key: null }], { on: true });
    await tick();
    assert.deepEqual(s.spoken, [], 'no key, no words');

    // Never over the assistant: while it is speaking or listening.
    s = browser();
    voice.setAssistantBusy(true);
    spoken.speakAlerts([{ id: 11, spoken_key: 'new_lead' }], { on: true });
    voice.setAssistantBusy(false);
    voice.speak('The answer is ready.', { lang: 'en', rate: 1 });
    spoken.speakAlerts([{ id: 12, spoken_key: 'new_lead' }], { on: true });
    await tick();
    assert.deepEqual(s.spoken, ['The answer is ready.'], 'the assistant is not talked over');
    next();

    // At most one every 10 seconds and three a minute.
    s = browser();
    now += 60_000;
    const say = async () => { spoken.speakAlerts([{ id: 20, spoken_key: 'new_lead' }], { on: true }); await tick(); };
    await say(); now += 5_000; await say(); now += 6_000; await say(); now += 11_000; await say(); now += 11_000; await say();
    assert.equal(s.spoken.length, 3, 'the one 5 s after the first and the fourth in a minute are dropped');
    now += 60_000;
    await say();
    assert.equal(s.spoken.length, 4, 'a new minute speaks again');
    assert.ok(s.spoken.every((w) => w === 'You have a new lead.'));

    // The device switch helpers.
    browser();
    assert.equal(spoken.spokenOnDevice(), true, 'on unless switched off here');
    spoken.setSpokenOnDevice(false);
    assert.equal(spoken.spokenOnDevice(), false);
    browser({ lang: 'fr' });
    assert.equal(spoken.spokenLang(), 'en');
  } finally {
    Date.now = realNow;
    voice.stopSpeaking();
    voice.setAssistantBusy(false);
    clearBrowser();
  }
});
