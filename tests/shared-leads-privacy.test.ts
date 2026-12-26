// Privacy attack on shared leads, through the API. Two telecallers and two closing managers, none reporting to another, work one lead.
// Each leaves marker words, a name, ids, times and amounts that belong to nobody else. Every GET route in server/routes is then read
// as each of them (the list comes from the code, so a new route fails the first test until someone sorts it), as well as exports,
// filters, AI prompts, the live stream and the phone app's routes. Nothing of one person may reach another, and nobody may change
// another person's work by its id. A failing list below is a list of leaks: fix the product, never the list.
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import ExcelJS from 'exceljs';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('shared-privacy');
let h: Harness;
let wa: typeof import('../server/services/whatsapp.ts');
let recs: typeof import('../server/services/recordings.ts');
let shared: typeof import('../server/services/sharedLeads.ts');
let auth: typeof import('../server/auth.ts');
let tools: typeof import('../server/services/aiExec/tools.ts');
let ACTIONS: readonly string[] = [];

/** t1 is the main person. The user ids (7000001...) appear nowhere else. */
const PEOPLE = ['t1', 't2', 'c1', 'c2'] as const;
type Who = (typeof PEOPLE)[number];
const NAME: Record<Who, string> = { t1: 'wnalpha', t2: 'wnbravo', c1: 'wncharlie', c2: 'wndelta' };
const MARK: Record<Who, string> = { t1: 'mkalpha', t2: 'mkbravo', c1: 'mkcharlie', c2: 'mkdelta' };
const STAGE: Record<Who, string> = { t1: 'Working Deal', t2: 'Future Prospect', c1: 'Did Not Respond', c2: 'Qualified' };
const n = (who: Who) => PEOPLE.indexOf(who) + 1;
/** Amounts and seconds nobody else has. */
const BUDGET = (who: Who) => 173 + n(who) * 100 + 0.21;
const SECONDS = (who: Who) => 1231 + n(who) * 1000;
const others = (who: Who) => PEOPLE.filter((p) => p !== who);

let projects: number[] = [];
let L = 0; // worked by everyone
let B = 0; // booked by t2
const items: Record<Who, Record<string, number[]>> = { t1: {}, t2: {}, c1: {}, c2: {} };
const times: Record<Who, Set<string>> = { t1: new Set(), t2: new Set(), c1: new Set(), c2: new Set() };

const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
const sql = (text: string, ...p: unknown[]) => h.db.run(text, ...p).id as number;
const all = (text: string, ...p: unknown[]) => h.db.all(text, ...p) as any[];
const one = (text: string, ...p: unknown[]) => h.db.get(text, ...p) as any;
const idOf = (who: string) => h.ids[(NAME as any)[who] ?? who];
const allow = (who: Who, actions: readonly string[]) => { for (const a of actions) h.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', idOf(who), a); };
const onlyDefaults = () => h.db.run(`DELETE FROM user_permissions WHERE user_id > 7000000`);

let calls = 0;
interface Answer { status: number; text: string; data: any; type: string }
async function http(method: string, path: string, who: string, body?: unknown, headers: Record<string, string> = {}): Promise<Answer> {
  calls += 1; // Spread over addresses, so the per-address limit does not end the test.
  const raw = Buffer.isBuffer(body);
  const res = await fetch(`${h.base}${path.startsWith('/api') ? path : `/api${path}`}`, {
    method, body: body === undefined ? undefined : raw ? new Uint8Array(body as Buffer) : JSON.stringify(body),
    headers: { ...(raw ? {} : { 'Content-Type': 'application/json' }), cookie: who ? h.cookie((NAME as any)[who] ?? who) : '', 'X-Forwarded-For': `10.7.${Math.floor(calls / 200) % 250}.1`, ...headers },
  });
  const type = res.headers.get('content-type') ?? '';
  const bytes = Buffer.from(await res.arrayBuffer());
  let text = bytes.toString('utf8');
  if (type.includes('spreadsheetml')) {
    const wb = new ExcelJS.Workbook();
    await wb.xlsx.load(bytes as any);
    text = JSON.stringify(wb.worksheets.map((s) => s.getSheetValues()));
  }
  let data: any = text;
  try { data = JSON.parse(text); } catch { /* not JSON */ }
  return { status: res.status, text: `${text} ${res.headers.get('content-disposition') ?? ''}`, data, type };
}
const ok = async (method: string, path: string, who: string, body?: unknown) => {
  const r = await http(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${r.text.slice(0, 200)}`);
  return r.data;
};

// ---------------------------------------------------------------- What must never be read

/** Words that exist only because a lead is shared. No screen of a caller may hold them, not even as the name of a field. */
const HINTS = /"(shared|part_id|part_status|given_at|added_via|main_user_id|shared_kept|can_share|held_until|sharing_on)"\s*:|lead_members|shared[-_ ]?leads?|lead\.(share|people|stop)|Shared with|main person/i;

/** What of other people's is in this answer. `names: false` where a list of the company's staff is expected. */
function leaksIn(viewer: Who, given: string, names = true): string[] {
  // A flat's own page numbers its booking for everyone; opening that booking is refused. A staff table says when each person last did anything.
  const text = names ? given : given.replace(/"booking_id":\d+/g, '').replace(/"last_activity_at":"[^"]*"/g, '');
  return leaksInText(viewer, text.replace(FOLLOW_UP_KINDS, ''), names);
}
/** The company's list of follow-up kinds, on two pages. It has a test of its own, so it does not hide other leaks here. */
const FOLLOW_UP_KINDS = /"(types|actions)":\[("[^"]*",?)*\]/g;
function leaksInText(viewer: Who, text: string, names: boolean): string[] {
  const out: string[] = [];
  const near = (i: number) => text.slice(Math.max(0, i - 50), i + 40).replace(/\s+/g, ' ');
  for (const o of others(viewer)) {
    const hit = (what: string, re: RegExp) => { const m = re.exec(text); if (m) out.push(`${o}'s ${what}: ...${near(m.index)}...`); };
    hit('words', new RegExp(MARK[o], 'i'));
    hit('item id', new RegExp(`(?<![\\d.])${n(o)}\\d{7}(?![\\d.])`));
    if (names) { hit('name', new RegExp(NAME[o], 'i')); hit('user id', new RegExp(`(?<!\\d)700000${n(o)}(?!\\d)`)); }
    hit('budget', new RegExp(`(?<![\\d.])${String(BUDGET(o)).replace('.', '\\.')}(?!\\d)`));
    hit('call length', new RegExp(`(?<![\\d.])${SECONDS(o)}(?![\\d.])`));
    for (const m of text.matchAll(/\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}/g)) if (times[o].has(m[0])) { out.push(`${o}'s time: ...${near(m.index)}...`); break; }
  }
  if (viewer !== 't1' && /mkchat/.test(text)) out.push(`the main person's chat: ...${near(text.indexOf('mkchat'))}...`);
  const hint = HINTS.exec(text);
  if (hint) out.push(`says the lead is shared: ...${near(hint.index)}...`);
  return out;
}

// ---------------------------------------------------------------- The routes, from the code

const routeDir = join(import.meta.dirname, '..', 'server', 'routes');
interface Route { file: string; router: string; method: string; path: string }
const routes: Route[] = readdirSync(routeDir).filter((f) => f.endsWith('.ts')).flatMap((file) =>
  [...readFileSync(join(routeDir, file), 'utf8').matchAll(/^\s*(\w+)\.(get|post|put|patch|delete)\(\s*\[?'(\/[^']*)'/gm)].map((m) => ({ file, router: m[1], method: m[2].toUpperCase(), path: m[3] })));

/** Routers that do not take a person's sign-in cookie: customers, other systems, or the phone (the phone has its own test). */
const NOT_STAFF = new Set(['webhooks', 'legal', 'publicAuth', 'publicGoogle', 'publicMedia', 'publicBuyer', 'appPublic', 'callSync']);
/** Routes with nothing to compare. Every line has a reason. */
const SKIPPED: Record<string, string> = {
  '/events': 'a stream; it has its own test',
  '/google/connect': 'needs a Google account',
  '/call-app/download': 'the phone app file', '/mobile-app/apk': 'the app file',
};

/** Values for the parameters of each GET route: the shared leads, and every item another person has. */
function valuesFor(path: string, viewer: Who): string[] {
  const of = (kind: string) => PEOPLE.flatMap((p) => items[p][kind] ?? []);
  const theirs = (kind: string) => others(viewer).flatMap((p) => items[p][kind] ?? []);
  const fill = (ids: (number | string)[]) => ids.map((i) => path.replace(/:\w+/, String(i)));
  if (/^\/(leads|inbox|conversations)\/:/.test(path)) return fill([L, B]);
  if (path.startsWith('/projects/:id')) return fill(projects);
  if (path.startsWith('/documents/:')) return fill(of('documents'));
  if (path.startsWith('/calls/:')) return fill(theirs('calls'));
  if (path.startsWith('/phone-calls/:')) return fill(of('phone_calls'));
  if (path === '/call-recordings/:id/stream') return fill(of('call_recordings')).map((p) => `${p}?uid=${idOf(viewer)}&expires=9999999999&dl=0&sig=x`);
  if (path.startsWith('/call-recordings/') || path === '/call-ai/recordings/:id') return fill(of('call_recordings'));
  if (path.startsWith('/call-devices/:')) return fill(all('SELECT id FROM call_devices').map((r) => r.id));
  if (path.startsWith('/bookings/:')) return fill(of('bookings'));
  if (path.startsWith('/payments/:')) return fill(of('payments'));
  if (path.startsWith('/dialer/lists/:')) return fill(all('SELECT id FROM call_lists').map((r) => r.id));
  if (path.startsWith('/partners/:')) return fill(all('SELECT id FROM partners').map((r) => r.id));
  if (path.startsWith('/users/:')) return fill([idOf(viewer)]);
  if (/^\/(erase|redevelopment|ai|marketing|sounds)\//.test(path)) return fill([1]);
  return [];
}

/** Extra addresses of routes that take a filter: each asks something only another person's part could answer. */
function questions(viewer: Who): string[] {
  const range = 'from=2020-01-01&to=2035-01-01';
  const out = [
    `/leads-live?ids=${L},${B}`, `/calendar?${range}`, '/queue?tab=followups', '/queue?tab=hot', '/queue?tab=visits', '/queue?tab=recycled', '/queue?tab=converted', '/queue?tab=campaign',
    '/followups?view=today', '/followups?view=upcoming', '/followups?view=done', '/dialer/next?skip=1', '/reports?days=365', '/reports/export?format=xlsx', `/phone-calls?${range}`, `/phone-calls?${range}&to_call_back=1`,
    `/phone-calls/queue?kind=all`, `/call-recordings?lead=${L}`, '/call-recordings?flagged=1', '/call-recordings?ai=done', `/call-monitor/overview?${range}`, `/call-monitor/employees?${range}`, `/call-monitor/export.xlsx?${range}`,
    '/leads?flag=callers', '/leads?flag=repeat', '/leads?flag=duplicate', '/leads?flag=shared', '/leads?board=1', '/leads?sort=score', '/leads/export.xlsx', '/leads/export.xlsx?flag=callers', `/leads-duplicates?lead=${L}`,
    ...items[viewer].held.map((u) => `/leads/${L}/cost-sheet?unit_id=${u}`),
    `/projects/${projects[0]}/qr`,
  ];
  for (const o of others(viewer)) {
    const project = projects[n(o) - 1];
    out.push(`/leads/${L}/calls?person=${idOf(o)}`, `/leads/${L}/work?person=${idOf(o)}`, `/leads/${L}/score?person=${idOf(o)}`, `/leads?owner=${idOf(o)}`, `/leads?project=${project}`, `/leads?label=${MARK[o]}`,
      `/leads?q=${MARK[o]}`, `/leads/export?label=${MARK[o]}`, `/leads/export.xlsx?owner=${idOf(o)}`, `/followups?view=upcoming&owner=${idOf(o)}`, `/phone-calls?${range}&employee=${idOf(o)}`,
      `/phone-calls?${range}&project=${project}`, `/call-recordings?employee=${idOf(o)}`, `/call-recordings?q=${NAME[o]}`, `/hot-board?owner=${idOf(o)}`, `/audit?actor=${idOf(o)}`, `/audit?q=${L}`, `/dashboard?owner=${idOf(o)}`,
      `/dashboard?project=${project}`, `/reports?days=365&owner=${idOf(o)}`, `/reports?days=365&project=${project}`, `/inbox?owner=${idOf(o)}`, `/inbox?label=${MARK[o]}`, `/conversations?staff=${idOf(o)}`, `/payments/dashboard?project=${project}`);
  }
  return out;
}

/**
 * Pages that list the company's staff with each person's own totals, or say who holds a flat. They named everyone before leads could
 * be shared, and tie no name to a lead. Everything else about another person is still a leak there.
 */
const STAFF_PAGES = /^\/(directory|users|leaderboard\/today|reports|performance|monitor|targets|duty|routing|settings|audit|security|ai\/audit|dialer\/lists\/\d+\/(setup|people)|projects\/\d+\/units|call-monitor\/employees|call-monitor\/export|call-monitor\/overview|call-devices|call-access|wa-numbers|permissions|mobile-app|marketing|partners|campaigns)\b/;

async function sweep(viewer: Who, wide: boolean) {
  const paths = new Set<string>();
  for (const r of routes) {
    if (r.method !== 'GET' || NOT_STAFF.has(r.router) || SKIPPED[r.path]) continue;
    for (const p of r.path.includes(':') ? valuesFor(r.path, viewer) : [r.path]) paths.add(p);
  }
  for (const p of questions(viewer)) paths.add(p);
  const leaks: string[] = [];
  let read = 0;
  for (const path of paths) {
    const r = await http('GET', path, viewer);
    if (r.status >= 500 && r.status !== 503) leaks.push(`${viewer} GET ${path}: ${r.status}`);
    if (r.status === 429) throw new Error('rate limit');
    if (r.status < 300) read += 1;
    for (const l of leaksIn(viewer, r.text, !(wide ? STAFF_PAGES : /^\/(directory|leaderboard\/today|reports|performance|projects\/\d+\/units|targets|call-monitor)\b/).test(path))) leaks.push(`${viewer} GET ${path}: ${l}`);
  }
  assert.ok(read > (wide ? 110 : 60), `only ${read} pages answered ${viewer}`);
  return leaks;
}

// ---------------------------------------------------------------- Everyone works the lead

/** Tables whose rows are one person's work, with the column that says whose, and where their ids are also written. */
const WORK: Record<string, { by: string; refs: [string, string][]; kind?: string; entity?: string }> = {
  activities: { by: 'actor_id', refs: [], kind: 'activity' },
  tasks: { by: 'owner_id', refs: [['phone_calls', 'callback_task_id'], ['call_ai_suggestions', 'result_id']] },
  site_visits: { by: 'host_id', refs: [], kind: 'visit', entity: 'visit' },
  approvals: { by: 'requested_by', refs: [['bookings', 'approval_id']], kind: 'approval', entity: 'approval' },
  documents: { by: 'uploaded_by', refs: [], entity: 'document' },
  calls: { by: 'user_id', refs: [['phone_calls', 'call_id'], ['call_recordings', 'call_id']], entity: 'call' },
  phone_calls: { by: 'user_id', refs: [['call_recordings', 'phone_call_id'], ['call_ai', 'phone_call_id']], entity: 'phone_call' },
  call_recordings: { by: 'user_id', refs: [['call_ai', 'recording_id']], entity: 'call_recording' },
  lead_phones: { by: 'created_by', refs: [], kind: 'lead_phone' },
  lead_members: { by: 'user_id', refs: [] },
};

/** What the AI made of a call, every part of it filled in. */
const analysisOf = (mark: string) => ({
  summary: `${mark} summary`, requirement: `${mark} wants`, project_discussed: '', budget: `${mark} budget`, location_preference: '', unit_type: '', purchase_timeline: '',
  interest_level: 'high', qualification: 'warm', qualification_reason: '', objections: [], next_steps: [],
  follow_up: { callback_at: '', callback_text: '', whatsapp_requested: false, site_visit_requested: false, site_visit_when: '', documents_to_send: [], payment_questions: [], next_action: '' },
  suggested_tasks: [], whatsapp_draft: { needed: false, language: 'English', body: '' }, call_quality: { customer_spoke: true, too_short_or_unclear: false }, tags: [],
});

async function work(who: Who, lead: number) {
  const mark = MARK[who];
  const project = projects[n(who) - 1];
  await ok('PATCH', `/leads/${lead}`, who, {
    notes: `${mark} notes`, email: `${mark}@x.test`, configuration: `${mark} bhk`, budget_lakhs: BUDGET(who), preferred_location: `${mark} area`, timeline: `${mark} soon`, project_id: project,
    labels: [mark], profile: { occupation: `${mark} job` },
  });
  await ok('POST', `/leads/${lead}/note`, who, { body: `${mark} note` });
  await ok('POST', `/leads/${lead}/tasks`, who, { type: 'Call back', due_at: at(-1 - n(who) / 9), notes: `${mark} late` });
  await ok('POST', `/leads/${lead}/tasks`, who, { type: 'Call back', due_at: at(3 + n(who) / 9), notes: `${mark} later` });
  await ok('POST', `/dialer/start/${lead}`, who);
  await ok('POST', `/leads/${lead}/call`, who, { disposition: 'Interested', notes: `${mark} call`, duration_seconds: SECONDS(who) });
  await ok('POST', `/leads/${lead}/touch`, who, { channel: 'sms' });
  await ok('POST', `/leads/${lead}/phones`, who, { phone: `+91970000${n(who)}${n(who)}${String(lead % 100).padStart(2, '0')}`, label: `${mark} home` });
  await ok('PUT', `/leads/${lead}/kyc`, who, { pan: `ABCPE12${n(who)}${n(who)}F` });
  const doc = await http('POST', `/leads/${lead}/documents?type=PAN&name=${mark}.pdf`, who, Buffer.from(`%PDF-1.4 ${mark}`));
  assert.equal(doc.status, 201, doc.text);
  // Two visits, each with an outcome of its own.
  const first = (await ok('POST', '/visits', who, { lead_id: lead, project_id: project, scheduled_at: at(0.01 + n(who) / 100) })).id;
  await ok('POST', `/visits/${first}/checkin`, who, { otp: one('SELECT otp FROM site_visits WHERE id = ?', first).otp });
  await ok('POST', `/visits/${first}/complete`, who, { status: 'Completed', rating: n(who), feedback: `${mark} feedback`, next_step: 'follow_up', next_at: at(5 + n(who) / 9), next_type: `${mark} step` });
  await ok('POST', '/visits', who, { lead_id: lead, project_id: project, scheduled_at: at(4 + n(who) / 9) });
  // A held flat and a request to book it.
  const flat = sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'P', 1, ?, 90)`, project, `${n(who)}${lead}`);
  await ok('POST', `/units/${flat}/hold`, who, { lead_id: lead });
  (items[who].held ??= []).push(flat);
  if (lead === L) {
    (items[who].asked ??= []).push((await ok('POST', '/approvals', who, { type: 'booking', lead_id: lead, unit_id: flat, amount_lakhs: 60 + n(who), note: `${mark} ask` })).id);
    await ok('POST', '/approvals', who, { type: 'discount', lead_id: lead, unit_id: flat, amount_lakhs: 60 + n(who), discount_percent: 1, note: `${mark} discount` });
  }
  // The company phone: a call, its recording and what the AI wrote about it. A missed call nobody returned. An office-line call.
  const device = one('SELECT id FROM call_devices WHERE user_id = ?', idOf(who))?.id
    ?? sql(`INSERT INTO call_devices(user_id, device_key, phone_uid, token_hash, token_expires_at, name) VALUES(?, ?, ?, ?, ?, ?)`, idOf(who), `key-${mark}`, `uid-${n(who)}`, `tok-${mark}`, at(99), 'Handset');
  const number = one('SELECT phone FROM leads WHERE id = ?', lead).phone;
  const phone = await import('../server/services/phoneCalls.ts');
  const start = Date.now() - 3600_000 * n(who) - lead * 1000;
  const [talk] = phone.ingestCalls({ id: device, user_id: idOf(who), phone_uid: `uid-${n(who)}` }, [{ started_ms: start, type: 'outgoing', duration_seconds: SECONDS(who), number }]).rows;
  phone.ingestCalls({ id: device, user_id: idOf(who), phone_uid: `uid-${n(who)}` }, [{ started_ms: start + 1800_000, type: 'missed', duration_seconds: 0, number }]);
  await ok('PATCH', `/phone-calls/${talk.id}`, who, { note: `${mark} on the call`, tags: [mark] });
  // There are only 200 different samples, and the same file twice is one recording, so each is marked.
  const sample = recs.sampleRecording(1);
  sample.writeInt16LE(n(who) * 1000 + lead, sample.length - 2);
  const rec = recs.saveRecording({ data: sample, lead_id: lead, call_id: null, user_id: idOf(who), source: 'phone', phone_call_id: talk.id, device_id: device, filename: `${mark}.wav`, duration_seconds: SECONDS(who) } as any).id;
  const ai = sql(`INSERT INTO call_ai(recording_id, lead_id, phone_call_id, status, summary, qualification, interest_level, transcript, analysis, completed_at) VALUES(?, ?, ?, 'done', ?, 'warm', 'high', ?, ?, ?)`, rec, lead, talk.id,
    `${mark} summary`, JSON.stringify({ language: 'en', english: '', segments: [{ start_seconds: 0, speaker: 'customer', text: `${mark} transcript` }] }), JSON.stringify(analysisOf(mark)), at(0));
  (items[who].call_ai ??= []).push(ai);
  (items[who].suggestions ??= []).push(sql(`INSERT INTO call_ai_suggestions(call_ai_id, lead_id, kind, payload) VALUES(?, ?, 'task', ?)`, ai, lead, JSON.stringify({ type: 'Call back', due_at: at(6), notes: `${mark} suggested` })));
  const heat = sql(`INSERT INTO lead_suggestions(lead_id, kind, value, reason, source) VALUES(?, 'temperature', 'Hot', ?, 'Call AI')`, lead, `${mark} heat`);
  shared.tagWork('suggestion', heat, idOf(who), lead);
  (items[who].heat ??= []).push(heat);
  sql(`INSERT INTO calls(lead_id, user_id, provider_id, status, duration_seconds, recording_url) VALUES(?, ?, ?, 'completed', ?, 'https://example.test/a')`, lead, idOf(who), `office-${mark}-${lead}`, SECONDS(who));
  if (n(who) > 2) await ok('POST', `/leads/${lead}/manager-note`, who, { body: `${mark} manager note` });
  await ok('POST', `/leads/${lead}/stage`, who, { stage: STAGE[who] });
  await ok('POST', `/leads/${lead}/temperature`, who, { temperature: 'Warm', note: `${mark} warm` });
}

/** Gives each person's rows ids and times that nobody else has: 1xxxxxxx for t1, 2xxxxxxx for t2, and so on. */
function setApart() {
  h.db.run('PRAGMA foreign_keys = OFF');
  Object.keys(WORK).forEach((table, t) => {
    const { by, refs, kind, entity } = WORK[table];
    for (const who of PEOPLE) {
      const rows = all(`SELECT id FROM ${table} WHERE ${by} = ? ORDER BY id`, idOf(who));
      items[who][table] = rows.map((r, i) => {
        const id = n(who) * 10_000_000 + (t + 1) * 100_000 + i + 1;
        h.db.run(`UPDATE ${table} SET id = ? WHERE id = ?`, id, r.id);
        for (const [other, column] of refs) h.db.run(`UPDATE ${other} SET ${column} = ? WHERE ${column} = ?`, id, r.id);
        if (kind) h.db.run('UPDATE lead_work_owner SET ref_id = ? WHERE kind = ? AND ref_id = ?', id, kind, r.id);
        if (entity) h.db.run('UPDATE audit_log SET entity_id = ? WHERE entity = ? AND entity_id = ?', String(id), entity, String(r.id));
        return id;
      });
      items[who].asked = table === 'approvals' ? items[who].approvals : items[who].asked;
    }
  });
  // What is written from now on (by the admin, by jobs) gets ids of 5xxxxxxx, which are nobody's.
  const filler = sql(`INSERT INTO leads(name, phone, source, deleted_at) VALUES('Filler', '+910000000000', 'Manual', '2026-01-01 00:00:00')`);
  Object.entries(WORK).forEach(([table, { by }], t) => {
    const row = { ...one(`SELECT * FROM ${table} WHERE ${by} = ? ORDER BY id LIMIT 1`, idOf('t1')) };
    Object.assign(row, { id: 50_000_000 + (t + 1) * 100_000, lead_id: filler, [by]: 7000000 });
    for (const c of ['provider_id', 'phone_uid', 'storage_name', 'file_hash']) if (row[c]) row[c] = `filler-${c}`;
    h.db.run(`INSERT INTO ${table}(${Object.keys(row).join(', ')}) VALUES(${Object.keys(row).map(() => '?').join(', ')})`, ...Object.values(row));
  });
  h.db.run('PRAGMA foreign_keys = ON');
  // Times: a few minutes and an odd second apart, and a few seconds apart for each row, so each one belongs to one person however fast this runs.
  for (const [table, { by }] of Object.entries(WORK)) {
    const columns = all(`PRAGMA table_info(${table})`).map((c) => c.name).filter((c) => /(_at|_response_at)$/.test(c) && c !== 'next_attempt_at');
    for (const who of PEOPLE) for (const c of columns) h.db.run(`UPDATE ${table} SET ${c} = datetime(${c}, '-${n(who) * 11} minutes', '-' || ((id % 100) * 4 + ${n(who)}) || ' seconds') WHERE ${by} = ? AND ${c} IS NOT NULL`, idOf(who));
  }
  const seen = new Map<string, Set<Who>>();
  for (const [table, { by }] of Object.entries(WORK)) for (const who of PEOPLE) for (const r of all(`SELECT * FROM ${table} WHERE ${by} = ?`, idOf(who))) {
    for (const v of Object.values(r)) if (typeof v === 'string' && /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(v)) (seen.get(v) ?? seen.set(v, new Set()).get(v)!).add(who);
  }
  const common = new Set([L, B].flatMap((id) => { const l = one('SELECT created_at, wa_opt_in_at, enquired_at FROM leads WHERE id = ?', id); return Object.values(l) as string[]; }));
  for (const [time, who] of seen) if (who.size === 1 && !common.has(time)) times[[...who][0]].add(time);
}

const prompts: string[] = [];
const realFetch = globalThis.fetch;

before(async () => {
  h = await startHarness(dir);
  wa = await import('../server/services/whatsapp.ts');
  recs = await import('../server/services/recordings.ts');
  shared = await import('../server/services/sharedLeads.ts');
  auth = await import('../server/auth.ts');
  tools = await import('../server/services/aiExec/tools.ts');
  ACTIONS = (await import('../shared/domain.ts')).ACTIONS;
  // No request leaves this computer. What would have gone to the AI service is kept, to be read like any other answer.
  globalThis.fetch = (async (input: any, init?: any) => {
    const url = String(input?.url ?? input);
    if (url.startsWith(h.base)) return realFetch(input, init);
    if (/generativelanguage|anthropic/.test(url)) {
      prompts.push(String(init?.body ?? ''));
      return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: 'fine' }] } }] }), { headers: { 'Content-Type': 'application/json' } });
    }
    return new Response('{}', { status: 503 });
  }) as typeof fetch;
  h.db.run('DELETE FROM workflow_rules');
  h.db.run('UPDATE automations SET enabled = 0');
  h.db.setSetting('call_sync_policy', { scope: 'all', auto_callback_task_on_missed: false });
  projects = all('SELECT id FROM projects ORDER BY id LIMIT 4').map((p) => p.id);
  while (projects.length < 4) projects.push(sql(`INSERT INTO projects(name, location) VALUES(?, 'Mumbai')`, `Extra project ${projects.length}`));
  h.db.run(`INSERT INTO users(id, name, email, password_hash, role, status) VALUES(7000000, 'Filler', 'filler@test.local', 'x', 'telecaller', 'inactive')`);
  for (const who of PEOPLE) assert.equal(await h.addUser(NAME[who], n(who) < 3 ? 'telecaller' : 'closing_manager', [projects[n(who) - 1]]), 7000000 + n(who));
  await ok('PUT', '/shared-leads/settings', 'admin', { enabled: true, max_people: 5, gap_minutes: 0, daily_limit: 0 });
  const partner = sql(`INSERT INTO partners(name, commission_percent) VALUES('Desk partner', 2)`);
  const make = (name: string, phone: string) => ok('POST', '/leads', 'admin', { name, phone, source: 'Website', notes: 'asked for a price' });
  L = (await make('Privacy Customer', '9812300001')).id;
  B = (await make('Bookedby Customer', '9812300002')).id;
  h.db.run('UPDATE leads SET partner_id = ? WHERE id = ?', partner, B);
  const r = await ok('POST', '/leads/share', 'admin', { lead_ids: [L, B], to: 'selected', people: PEOPLE.map((w) => ({ user_id: idOf(w) })), main_user_id: idOf('t1') });
  assert.deepEqual([r.shared.length, r.skipped], [2, []]);
  await ok('POST', '/dialer/lists', 'admin', { name: 'Some list', agent_ids: PEOPLE.map(idOf), rows: [{ name: 'Listed One', phone: '9812300011' }] });
  for (const who of PEOPLE) allow(who, ['unit.book', 'unit.hold', 'visit.checkin', 'kyc.view']);
  for (const who of PEOPLE) { await work(who, L); await work(who, B); }
  await wa.receiveInbound({ phone: one('SELECT phone FROM leads WHERE id = ?', L).phone, body: 'mkchat price please', simulated: true } as any);
  // t2 books the second lead: a schedule, a payment follow-up and a commission.
  const ask = (await ok('POST', '/approvals', 't2', { type: 'booking', lead_id: B, unit_id: items.t2.held[1], amount_lakhs: 273.77, note: `${MARK.t2} deal` })).id;
  await ok('POST', `/approvals/${ask}/review`, 'admin', { approve: true });
  setApart();
  const deal = one('SELECT id FROM bookings WHERE lead_id = ?', B).id;
  h.db.run('PRAGMA foreign_keys = OFF');
  h.db.run('UPDATE bookings SET id = 29900001 WHERE id = ?', deal);
  h.db.run(`UPDATE lead_work_owner SET ref_id = 29900001 WHERE kind = 'booking' AND ref_id = ?`, deal);
  h.db.run('UPDATE commissions SET booking_id = 29900001, id = 29900002');
  h.db.run('PRAGMA foreign_keys = ON');
  await ok('PUT', '/bookings/29900001/schedule', 'admin', { items: [{ label: `${MARK.t2} stage`, due_date: at(-3).slice(0, 10), amount_lakhs: 273.77 }] });
  h.db.run('UPDATE payments SET id = 29900003');
  await ok('POST', '/payments/29900003/followups', 'admin', { outcome: 'Promised to pay', promised_on: at(9).slice(0, 10), notes: `${MARK.t2} promise` });
  items.t2.bookings = [29900001]; items.t2.payments = [29900003]; items.t2.commissions = [29900002];
  onlyDefaults();
});
after(async () => {
  await new Promise((done) => { setTimeout(done, 4000); }); // demo messages turn "delivered" by themselves for a few seconds
  globalThis.fetch = realFetch;
  h.stop();
});

// ---------------------------------------------------------------- The tests

test('every GET route in the code is read by this test, or left out for a reason', () => {
  assert.ok(routes.length > 330, `found ${routes.length} routes`);
  const unknown = routes.filter((r) => r.method === 'GET' && !NOT_STAFF.has(r.router) && !SKIPPED[r.path] && r.path.includes(':') && !valuesFor(r.path, 't1').length).map((r) => `${r.file} ${r.path}`);
  assert.deepEqual(unknown, []);
});

test('the markers work: each person reads their own, and the admin reads all four', async () => {
  for (const who of PEOPLE) {
    const page = (await http('GET', `/leads/${L}`, who)).text;
    for (const word of ['notes', 'note', 'call', 'late', 'ask']) assert.ok(page.includes(`${MARK[who]} ${word}`), `${who} ${word}`);
    assert.ok((await http('GET', `/leads/${L}/calls`, who)).text.includes(`${MARK[who]} summary`), who);
    assert.ok(times[who].size > 10 && items[who].tasks.length > 4, `${times[who].size} times, ${items[who].tasks.length} follow-ups`);
  }
  const admin = [await http('GET', `/leads/${L}`, 'admin'), await http('GET', `/leads/${L}/calls`, 'admin'), await http('GET', `/leads/${L}/work`, 'admin'), await http('GET', `/leads/${L}/people`, 'admin')].map((r) => r.text).join(' ');
  for (const who of PEOPLE) for (const what of [MARK[who], NAME[who], String(items[who].documents[0]), String(SECONDS(who))]) assert.ok(admin.includes(what), `${who} ${what}`);
  assert.equal(leaksIn('t2', admin).length > 20, true, 'the scan sees all of it');
});

for (const who of PEOPLE) {
  test(`${who} with the usual permissions reads nothing of the others on any page`, { timeout: 200_000 }, async () => {
    onlyDefaults();
    assert.deepEqual(await sweep(who, false), []);
  });
}

for (const who of PEOPLE) {
  test(`${who} with every permission an admin can give reads nothing of the others on any page`, { timeout: 200_000 }, async () => {
    allow(who, ACTIONS);
    const leaks = await sweep(who, true);
    onlyDefaults();
    assert.deepEqual(leaks, []);
  });
}

test('"All leads" given to a caller opens no colleague\'s work', { timeout: 200_000 }, async () => {
  const leaks: string[] = [];
  h.db.run(`UPDATE leads SET deleted_at = '2026-01-01 00:00:00' WHERE name = 'Listed One'`); // a lead t1 has alone, which "All leads" does open
  for (const who of ['t2', 'c2'] as Who[]) {
    allow(who, ACTIONS);
    h.db.run(`UPDATE users SET data_scope = 'all' WHERE id = ?`, idOf(who));
    leaks.push(...await sweep(who, true));
    h.db.run(`UPDATE users SET data_scope = '' WHERE id = ?`, idOf(who));
  }
  onlyDefaults();
  assert.deepEqual(leaks, []);
});

test('a filter cannot be used to ask what a colleague did', async () => {
  const leaks: string[] = [];
  for (const who of PEOPLE) {
    allow(who, ACTIONS);
    for (const o of others(who)) {
      const asks: [string, string][] = [['label', `label=${MARK[o]}`], ['words', `q=${MARK[o]}`], ['owner', `owner=${idOf(o)}`], ['stage', `stage=${encodeURIComponent(STAGE[o])}`], ['project', `project=${projects[n(o) - 1]}`]];
      for (const [what, query] of asks) for (const page of ['/leads', '/leads/export', '/leads/export.xlsx', '/inbox', '/followups?view=upcoming&', '/hot-board']) {
        const r = await http('GET', page.includes('?') ? `${page}${query}` : `${page}?${query}`, who);
        const ignored = (page === '/hot-board' && !/owner|project/.test(what)) || (page.startsWith('/followups') && ['label', 'stage'].includes(what));
        if (!ignored && r.status < 300 && /Privacy Customer/.test(r.text)) leaks.push(`${who} ${page} ${query}`);
      }
      const count = await http('POST', '/campaigns/preview', who, { segment: { labels: [MARK[o]] } });
      if (count.status < 300 && /"(total|audience|matched|count|eligible|sendable|leads)":[1-9]/.test(count.text)) leaks.push(`${who} /campaigns/preview label ${MARK[o]}: ${count.text.slice(0, 160)}`);
    }
    for (const flag of ['callers']) for (const page of ['/leads', '/leads/export', '/leads/export.xlsx']) if (/Privacy Customer/.test((await http('GET', `${page}?flag=${flag}`, who)).text)) leaks.push(`${who} ${page}?flag=${flag}`);
  }
  onlyDefaults();
  assert.deepEqual(leaks, []);
});

test('the assistant, its look-ups and its prompts hold nothing of the others', async () => {
  const { config } = await import('../server/config.ts');
  const leaks: string[] = [];
  const services = join(routeDir, '..', 'services');
  const names = new Set([join(services, 'aiExec', 'tools.ts'), ...readdirSync(join(services, 'analysis')).map((x) => join(services, 'analysis', x))]
    .flatMap((x) => [...readFileSync(x, 'utf8').matchAll(/^\s+name: '(\w+)'/gm)].map((m) => m[1])));
  (config.gemini as any).key = 'test';
  try {
    for (const who of PEOPLE) {
      allow(who, ACTIONS);
      const user = auth.userById(idOf(who))!;
      let tried = 0;
      for (const name of names) {
        const t: any = tools.toolByName(name);
        if (!t?.run) continue;
        tried += 1;
        for (const args of [{}, { lead_id: L }, { lead_id: B }, { text: 'Customer', kind: 'all' }, { view: 'upcoming' }, { from: '2020-01-01', to: '2035-01-01' }, ...others(who).flatMap((o) => [{ owner_id: idOf(o) }, { user_id: idOf(o) }, { text: MARK[o] }])]) {
          const parsed = t.args.safeParse(args);
          if (!parsed.success) continue;
          let said = '';
          try { said = JSON.stringify(await t.run(user, parsed.data)) ?? ''; } catch (e) { said = (e as Error).message; }
          for (const l of leaksIn(who, said, !['list_staff', 'get_team_performance', 'report_summary'].includes(name) && !('owner_id' in args) && !('user_id' in args))) leaks.push(`${who} ${name} ${JSON.stringify(args)}: ${l}`);
        }
      }
      assert.ok(tried > 12, `only ${tried} look-ups`);
      prompts.length = 0;
      await http('POST', `/leads/${L}/ai/draft`, who, { language: 'English' });
      await http('POST', `/leads/${L}/ai/summary`, who);
      await http('POST', '/ai/assistant', who, { question: 'What happened on this lead?', lead_id: L });
      await http('POST', '/ai/brief', who);
      assert.ok(prompts.length >= 3, `${who}: ${prompts.length} prompts`);
      // The assistant also gets the report, with everyone's totals by name.
      prompts.forEach((p, i) => { for (const l of leaksIn(who, p, i !== 2)) leaks.push(`${who} prompt ${i}: ${l}`); });
    }
  } finally { (config.gemini as any).key = ''; }
  onlyDefaults();
  assert.deepEqual(leaks, []);
});

// ---------------------------------------------------------------- Writing to someone else's items

/** Every row that is not this person's, as text. */
function restOf(who: Who) {
  const out: string[] = [];
  for (const [table, { by }] of Object.entries(WORK)) for (const r of all(`SELECT * FROM ${table} WHERE ${by} IS NOT ? AND lead_id IN (${L}, ${B}) ORDER BY id`, idOf(who))) out.push(`${table} ${JSON.stringify(r)}`);
  for (const [table, where] of [['call_ai', `recording_id IN (SELECT id FROM call_recordings WHERE user_id != ${idOf(who)})`], ['call_ai_suggestions', `call_ai_id IN (SELECT a.id FROM call_ai a JOIN call_recordings r ON r.id = a.recording_id WHERE r.user_id != ${idOf(who)})`],
    ['lead_suggestions', `id IN (${others(who).flatMap((o) => items[o].heat).join(',')})`], ['bookings', '1 = 1'], ['payments', '1 = 1'], ['commissions', '1 = 1'], ['units', `held_by != ${idOf(who)} OR status = 'Booked'`], ['payment_followups', '1 = 1']]) {
    for (const r of all(`SELECT * FROM ${table} WHERE ${where} ORDER BY id`)) out.push(`${table} ${JSON.stringify(r)}`);
  }
  return out;
}

/** Writes that name a row: which rows, and a body that would work on one's own. */
const WRITES: [string, string, string, unknown][] = [
  ['POST', '/tasks/:id/snooze', 'tasks', { minutes: 60 }], ['POST', '/tasks/:id/complete', 'tasks', {}],
  ['POST', '/visits/:id/checkin', 'site_visits', { otp: '000000' }], ['POST', '/visits/:id/confirm', 'site_visits', {}], ['POST', '/visits/:id/reschedule', 'site_visits', { scheduled_at: '2034-01-01 10:00:00' }],
  ['POST', '/visits/:id/complete', 'site_visits', { status: 'Cancelled' }],
  ['POST', '/approvals/:id/review', 'approvals', { approve: false }],
  ['POST', '/documents/:id/review', 'documents', { status: 'rejected' }], ['POST', '/documents/:id/drive', 'documents', {}],
  ['PATCH', '/phone-calls/:id', 'phone_calls', { note: 'x' }], ['POST', '/phone-calls/:id/link', 'phone_calls', { lead_id: 1 }], ['POST', '/phone-calls/:id/unlink', 'phone_calls', {}],
  ['POST', '/phone-calls/:id/dismiss', 'phone_calls', { reason: 'other' }], ['POST', '/phone-calls/:id/restore', 'phone_calls', {}],
  ['POST', '/call-recordings/:id/signed-url', 'call_recordings', {}], ['POST', '/call-recordings/:id/flag', 'call_recordings', { reason: 'a reason' }], ['DELETE', '/call-recordings/:id/flag', 'call_recordings', undefined],
  ['DELETE', '/call-recordings/:id', 'call_recordings', undefined],
  ['POST', '/call-ai/recordings/:id/analyse', 'call_recordings', {}], ['POST', '/call-ai/recordings/:id/transcribe', 'call_recordings', {}], ['PATCH', '/call-ai/recordings/:id', 'call_recordings', { summary: 'changed' }],
  ['POST', '/call-ai/recordings/:id/apply-to-lead', 'call_recordings', {}],
  ['POST', '/call-ai/suggestions/:id/approve', 'suggestions', {}], ['POST', '/call-ai/suggestions/:id/dismiss', 'suggestions', {}],
  ['POST', '/suggestions/:id/accept', 'heat', {}], ['POST', '/suggestions/:id/dismiss', 'heat', {}],
  ['POST', '/bookings/:id/portal', 'bookings', {}], ['DELETE', '/bookings/:id/portal', 'bookings', undefined], ['PUT', '/bookings/:id/schedule', 'bookings', { items: [{ label: 'Stage', due_date: '2030-01-01', amount_lakhs: 5 }] }],
  ['POST', '/bookings/:id/handover', 'bookings', { status: 'Registration' }], ['POST', '/bookings/:id/cancel', 'bookings', { reason: 'a reason' }],
  ['POST', '/payments/:id/paid', 'payments', { reference: 'ref 1' }], ['POST', '/payments/:id/followups', 'payments', { outcome: 'No answer' }],
  ['POST', '/commissions/:id/status', 'commissions', { status: 'approved' }],
  ['POST', '/call-delete/ai/:id', 'call_recordings', {}],
  ['DELETE', '/leads/:lead/phones/:id', 'lead_phones', undefined],
];
/** Writes with an id that are not about one person's work on a lead, or are for admins only. */
const NOT_WORK = /^\/(users|partners|sounds|media|templates|workflows|automations|connections|routing|meta-pages|redevelopment|marketing|bulletins|duty|saved-filters|erase|ai|security|permissions|call-access|call-delete-access|claude-connector|wa-numbers|projects|dialer\/lists|call-devices|call-device-reports|call-ignored-numbers|call-recordings\/parked|call-delete\/phones|campaigns|units)\b/;

test('every write that names one person\'s item is tried here', () => {
  const covered = new Set(WRITES.map(([m, p]) => `${m} ${p.replace(/:lead/, ':id').replace(/:\w+/g, ':x')}`));
  const missing = routes.filter((r) => r.method !== 'GET' && !NOT_STAFF.has(r.router) && r.path.includes(':') && !NOT_WORK.test(r.path) && !/^\/(leads|inbox|dialer\/start)\/:\w+(\/[\w-]+)*$/.test(r.path))
    .map((r) => `${r.method} ${r.path.replace(':decision', 'accept').replace(/:\w+/g, ':x')}`)
    .filter((r) => !covered.has(r) && !/\/people\/:x$/.test(r));
  assert.deepEqual(missing, []);
});

for (const wide of [false, true]) {
  test(`a colleague's item answers every write like an item that does not exist, and stays as it was (${wide ? 'every permission' : 'usual permissions'})`, { timeout: 200_000 }, async () => {
    const leaks: string[] = [];
    for (const who of PEOPLE) {
      if (wide) allow(who, ACTIONS); else onlyDefaults();
      const before = restOf(who);
      const unknown = new Map<string, Answer>();
      for (const [method, path, kind, body] of WRITES) for (const o of others(who)) for (const id of (items[o][kind] ?? []).slice(0, 1)) {
        const url = (x: number) => path.replace(':lead', String(L)).replace(':id', String(x));
        const real = await http(method, url(id), who, body);
        const none = unknown.get(`${method} ${path}`) ?? await http(method, url(99999999), who, body);
        unknown.set(`${method} ${path}`, none);
        if (real.status !== none.status || real.text !== none.text) leaks.push(`${who} ${method} ${path} on ${o}'s: ${real.status} ${real.text.slice(0, 90)} / unknown id: ${none.status} ${none.text.slice(0, 90)}`);
        for (const l of leaksIn(who, real.text)) leaks.push(`${who} ${method} ${path}: ${l}`);
      }
      const theirs = (kind: string) => others(who).flatMap((o) => items[o][kind]);
      for (const [path, body] of [
        ['/call-delete/recordings', { refs: theirs('call_recordings').map((i) => `r${i}`) }], ['/call-delete/calls', { ids: theirs('phone_calls') }],
        ['/call-delete/recordings', { refs: theirs('call_recordings').map((i) => `r${i}`), dry_run: true }], ['/call-delete/calls', { ids: theirs('phone_calls'), dry_run: true }],
        ['/call-trash/restore', { items: theirs('call_recordings').map((id) => ({ kind: 'recording', id })) }],
      ] as const) {
        const r = await http('POST', path, who, body);
        if (r.status < 300 && !/"count":0/.test(r.text)) leaks.push(`${who} POST ${path}: ${r.text.slice(0, 120)}`);
      }
      const now = restOf(who);
      now.forEach((row, i) => { if (row !== before[i]) leaks.push(`${who} changed ${before[i]?.slice(0, 200)} -> ${row.slice(0, 200)}`); });
      if (now.length !== before.length) leaks.push(`${who} added or removed rows of others`);
    }
    onlyDefaults();
    assert.deepEqual(leaks, []);
  });
}

test('naming a colleague in a write changes only one\'s own part, and says nothing', async () => {
  const leaks: string[] = [];
  for (const who of PEOPLE) {
    const o = others(who)[0];
    const before = one('SELECT * FROM lead_members WHERE lead_id = ? AND user_id = ?', L, idOf(o));
    for (const [method, path, body] of [
      ['POST', `/leads/${L}/stage`, { stage: STAGE[who] }], ['POST', `/leads/${L}/note`, { body: `${MARK[who]} again` }], ['POST', `/leads/${L}/labels`, { labels: [MARK[who]] }],
      ['PATCH', `/leads/${L}`, { notes: `${MARK[who]} notes`, configuration: `${MARK[who]} bhk` }], ['POST', `/leads/${L}/temperature`, { temperature: 'Warm' }], ['POST', `/leads/${L}/tasks`, { type: 'Call back', due_at: at(8), notes: `${MARK[who]} t` }],
      ['PUT', `/leads/${L}/kyc`, { pan: `ABCPE12${n(who)}${n(who)}F` }],
    ] as const) {
      const r = await http(method, path, who, { ...body, person_id: idOf(o) });
      if (r.status >= 300) leaks.push(`${who} ${method} ${path}: ${r.status} ${r.text.slice(0, 100)}`);
      for (const l of leaksIn(who, r.text)) leaks.push(`${who} ${method} ${path}: ${l}`);
    }
    assert.deepEqual({ ...one('SELECT * FROM lead_members WHERE lead_id = ? AND user_id = ?', L, idOf(o)) }, { ...before });
    // The admin's own routes look like routes that are not there.
    for (const [method, path, body] of [['GET', `/leads/${L}/people`, undefined], ['GET', `/leads/${L}/work`, undefined], ['POST', `/leads/${L}/people`, { people: [{ user_id: idOf(who) }] }], ['DELETE', `/leads/${L}/people/${idOf(o)}`, undefined],
      ['PATCH', `/leads/${L}/people/${idOf(o)}`, { status: 'closed' }], ['POST', `/leads/${L}/stop`, { on: true }], ['POST', '/leads/share', { lead_ids: [L], to: 'on_duty' }], ['GET', '/shared-leads/settings', undefined],
      ['PUT', '/shared-leads/settings', {}], ['GET', '/shared-leads/people-options', undefined]] as const) {
      const [r, none] = [await http(method, path, who, body), await http(method, '/no-such-page', who, body)];
      if (r.status !== none.status || r.text !== none.text) leaks.push(`${who} ${method} ${path}: ${r.status} ${r.text.slice(0, 80)}`);
    }
  }
  assert.deepEqual(leaks, []);
});

// ---------------------------------------------------------------- The phone app's routes

test('the phone\'s own routes tell a caller nothing of a colleague\'s calls or files', async () => {
  const leaks: string[] = [];
  const number = one('SELECT phone FROM leads WHERE id = ?', L).phone;
  const file = recs.sampleRecording(2);
  const sha = createHash('sha256').update(file).digest('hex');
  let first = true;
  for (const who of PEOPLE) {
    const { code } = await ok('POST', '/mobile-app/call-sync-code', who);
    const login = await http('POST', '/call-sync/login', '', { pair_code: code, v: 2, device: { key: `handset-${MARK[who]}` } });
    assert.equal(login.status, 200, login.text);
    const bearer = { authorization: `Bearer ${login.data.token}` };
    const started = Date.now() - 600_000 - n(who) * 1000;
    const reads: [string, string, unknown][] = [
      ['GET', '/call-sync/status', undefined], ['GET', '/call-sync/policy', undefined], ['GET', '/call-sync/app-info', undefined], ['POST', '/call-sync/heartbeat', { v: 2, call_state: 'offhook' }],
      ['POST', '/call-sync/calls', { v: 2, calls: [{ started_ms: started, type: 'outgoing', duration_seconds: 65, number }] }],
      ['GET', `/call-sync/recordings/test-status?sha256=${sha}`, undefined], ['POST', '/call-sync/recordings/check', { v: 2, sha256: sha, size: file.length, started_ms: started, duration_seconds: 65, number }],
    ];
    const answers: string[] = [login.text];
    for (const [method, path, body] of reads) {
      const r = await http(method, path, '', body, bearer);
      if (r.status >= 300) leaks.push(`${who} ${path}: ${r.status} ${r.text.slice(0, 100)}`);
      answers.push(r.text);
    }
    // The same file again from the next phone: "already in the CRM", and not one word more.
    const up = await http('POST', '/call-sync/recordings', '', file, { ...bearer, 'Content-Type': 'audio/wav', 'X-Call-Meta': new URLSearchParams({ v: '2', sha256: sha, started_ms: String(started), duration_seconds: '65', number, call_started_ms: String(started), call_type: 'outgoing', call_number: number, call_duration: '65' }).toString() });
    answers.push(up.text);
    if (first) assert.equal(up.status, 201, up.text); else if (up.data.id || up.data.phone_call_id) leaks.push(`${who} upload of a colleague's file: ${up.text}`);
    first = false;
    for (const a of answers) for (const l of leaksIn(who, a.replaceAll(login.data.token, ''))) leaks.push(`${who} call-sync: ${l}`);
  }
  assert.deepEqual(leaks, []);
});

// ---------------------------------------------------------------- What a colleague does is not noticed

/** Pages that move by themselves, or list each member of staff with their own totals. */
const MOVING = /^\/(leaderboard|users|directory|reports|performance|monitor|ai\/|account|security|settings|features|sounds|call-trash|call-app|call-devices|call-settings|routing|erase|marketing|claude|audit|scoring|permissions|mobile-app|connections|call-monitor|dialer\/next|targets|wa-numbers|templates|workflows|duty|bulletins|auth)/;
const CLOCK = /"(at|now|as_of|generated_at|server_time|disk_free_bytes|today|used)":"?[^,"}]*"?/g;

test('live: while one person works, the others\' pages, bells and streams stay still', { timeout: 400_000 }, async () => {
  const leaks: string[] = [];
  const pagesOf = (who: Who) => [...new Set([
    ...routes.filter((r) => r.method === 'GET' && !NOT_STAFF.has(r.router) && !SKIPPED[r.path] && !MOVING.test(r.path) && !r.path.includes('/play') && !r.path.includes('/stream') && !r.path.endsWith('/file')).flatMap((r) => (r.path.includes(':') ? valuesFor(r.path, who).filter((p) => !p.startsWith('/leads/') || p.includes(String(L))) : [r.path])),
    '/leads?stage=Lost', '/leads?flag=callers', '/leads?flag=repeat', '/leads?task=overdue', '/leads?task=none', '/followups?view=upcoming', '/calendar?from=2020-01-01&to=2035-01-01', '/queue?tab=followups', '/queue?tab=visits', `/leads-live?ids=${L}`,
    '/phone-calls?from=2020-01-01&to=2035-01-01', '/leads/export.xlsx',
  ])];
  const reading = async (who: Who) => {
    const out = new Map<string, string>();
    for (const path of pagesOf(who)) { const r = await http('GET', path, who); out.set(path, `${r.status} ${r.text.replace(CLOCK, '')}`); }
    return out;
  };
  // The live stream: which topics reach each person.
  const heard: Record<string, string[]> = { t1: [], t2: [], c1: [], c2: [] };
  const stop = new AbortController();
  for (const who of PEOPLE) {
    const res = await realFetch(`${h.base}/api/events`, { headers: { cookie: h.cookie(NAME[who]), 'X-Forwarded-For': '10.99.0.1' }, signal: stop.signal });
    void (async () => { try { for await (const chunk of res.body as any) heard[who].push(Buffer.from(chunk).toString()); } catch { /* closed */ } })();
  }
  const differs = (a: string, b: string) => { let i = 0; while (i < a.length && a[i] === b[i]) i += 1; return `${a.slice(Math.max(0, i - 40), i + 60)}  =>  ${b.slice(Math.max(0, i - 40), i + 60)}`; };
  for (const actor of ['t2', 'c2', 't1'] as Who[]) {
    const mark = MARK[actor];
    const watchers = actor === 't1' ? (['t2', 'c1'] as Who[]) : actor === 't2' ? (['t1', 'c1'] as Who[]) : (['t1', 't2'] as Who[]);
    for (const w of watchers) allow(w, ['lead.export', 'recording.manage', 'recording.listen', 'approval.review', 'partner.manage', 'payment.followup', 'booking.manage', 'calls.monitor', 'whatsapp.monitor', 'lead.import']);
    allow(actor, ['unit.book', 'unit.hold', 'lead.delete', 'recording.manage']);
    const flat = sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'V', 1, ?, 90)`, projects[0], `${n(actor)}`);
    const steps: [string, () => Promise<unknown>][] = [
      ['works the lead', async () => {
        await ok('POST', `/leads/${L}/presence`, actor, { mode: 'calling' });
        await ok('POST', `/leads/${L}/note`, actor, { body: `${mark} live note` });
        await ok('POST', `/leads/${L}/tasks`, actor, { type: 'Call back', due_at: at(0.2), notes: `${mark} live` });
        await ok('POST', '/visits', actor, { lead_id: L, project_id: projects[n(actor) - 1], scheduled_at: at(1.1) });
        await ok('POST', `/leads/${L}/temperature`, 'admin', { temperature: 'Hot', person_id: idOf(actor) });
        await ok('POST', `/leads/${L}/stage`, actor, { stage: 'Contacted' });
        await ok('PATCH', `/leads/${L}`, actor, { labels: [mark, 'live'], budget_lakhs: 12.5 });
      }],
      ['starts a call and leaves it open', () => ok('POST', `/dialer/start/${L}`, actor)],
      ['saves the result', () => ok('POST', `/leads/${L}/call`, actor, { disposition: 'Call Back', notes: `${mark} live call` })],
      ['types the number in again', () => ok('POST', '/leads', actor, { name: 'Privacy Again', phone: '9812300001', notes: `${mark} again`, email: `${mark}@again.test` })],
      ['holds a flat for the lead', () => ok('POST', `/units/${flat}/hold`, actor, { lead_id: L })],
      ['asks to book it', () => ok('POST', '/approvals', actor, { type: 'booking', lead_id: L, unit_id: flat, amount_lakhs: 61, note: `${mark} live ask` })],
      ['deletes their recording', () => ok('DELETE', `/call-recordings/${items[actor].call_recordings[0]}`, actor)],
      ['marks the lead lost', () => ok('POST', `/leads/${L}/stage`, actor, { stage: 'Lost', lost_reason: 'Other' })],
      ['says wrong number', () => ok('POST', `/leads/${L}/call`, actor, { disposition: 'Wrong Number' })],
      ['is opened again by the admin', () => ok('PATCH', `/leads/${L}/people/${idOf(actor)}`, 'admin', { status: 'active' })],
      ['marks do not contact', () => ok('PATCH', `/leads/${L}`, actor, { do_not_contact: true })],
      ['takes the mark off', () => ok('PATCH', `/leads/${L}`, actor, { do_not_contact: false })],
    ];
    const was = new Map<Who, Map<string, string>>();
    for (const w of watchers) was.set(w, await reading(w));
    for (const [name, act] of steps) {
      await new Promise((done) => { setTimeout(done, 30); });
      for (const w of watchers) heard[w].length = 0;
      await act();
      await new Promise((done) => { setTimeout(done, 30); });
      for (const w of watchers) {
        const live = heard[w].join('');
        if (/notifications/.test(live)) leaks.push(`${actor} ${name}: ${w} got a bell`);
        if (/\d{3,}|mk|wn/.test(live.replace(/retry: \d+/g, ''))) leaks.push(`${actor} ${name}: ${w}'s stream says ${live.slice(0, 100)}`);
        const now = await reading(w);
        // The company's flats: one that is held or asked for shows as such to everyone, whoever the customer is. See the test on flats below.
        const flats = /flat|book it/.test(name) ? /^\/projects|\/matches$/ : null;
        for (const [path, body] of now) if (body !== was.get(w)!.get(path) && !flats?.test(path)) leaks.push(`${actor} ${name}: ${w} ${path}: ${differs(was.get(w)!.get(path)!, body)}`);
        was.set(w, now);
      }
    }
    onlyDefaults();
  }
  stop.abort();
  assert.deepEqual(leaks, []);
});

// ---------------------------------------------------------------- A shared lead looks like any other

/** Differences the owner chose. Each is a hint all the same, so each needs a decision before it may stay here. */
const CHOSEN: [RegExp, string][] = [
  [/WhatsApp is not available for this lead|inbox.*blockers/, 'decision 8: only the main person has the chat'],
  [/can\.listen/, 'decision 9: own recordings play on a shared lead without the permission'],
];

test('a caller\'s shared lead reads exactly like a lead they have alone', { timeout: 100_000 }, async () => {
  const leaks: string[] = [];
  for (const [i, who] of (['t2', 'c2'] as Who[]).entries()) {
    allow(who, ['unit.book', 'lead.delete', 'lead.export']);
    const make = async (last: number) => (await ok('POST', '/leads', 'admin', { name: `Pair${['', 'one', 'two'][last]}${i} ${['', 'Solo', 'Duo'][last]}`, phone: `98124${i}000${last}`, source: 'Website', notes: 'asked for a price', project_id: projects[n(who) - 1] })).id as number;
    const [alone, several] = [await make(1), await make(2)];
    h.db.run('UPDATE leads SET owner_id = NULL, presales_id = NULL WHERE id IN (?, ?)', alone, several);
    await ok('POST', '/leads/assign', 'admin', { lead_ids: [alone], owner_id: idOf(who) });
    await ok('POST', '/leads/share', 'admin', { lead_ids: [several], to: 'selected', people: [{ user_id: idOf('t1') }, { user_id: idOf(who), project_id: projects[n(who) - 1] }], main_user_id: idOf('t1') });
    await ok('POST', `/leads/${several}/note`, 't1', { body: 'something' });
    const flats = [1, 2].map((x) => sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'W', 1, ?, 90)`, projects[n(who) - 1], `${i}${x}`));
    /** One line for every value, and one for every row of a list, with the ids, times and names of the two leads taken out. */
    const lines = (v: any, path: string, out: string[]) => {
      const plain = (key: string, x: any) => (/(^|_)(id|ids|phone|number|key|unit)$|_at$/.test(key) ? (x === null ? 'null' : x === '' ? 'empty' : 'set')
        : String(x).replace(/Pair\w+ (Solo|Duo)/g, 'NAME').replace(/\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2})?|\d{1,2}:\d{2}\s?[ap]m/gi, 'T'));
      if (Array.isArray(v)) for (const x of v) out.push(`${path}[] ${x && typeof x === 'object' ? JSON.stringify(x, (key, y) => (y && typeof y === 'object' ? y : plain(key, y))) : plain('', x)}`);
      else if (v && typeof v === 'object') for (const [key, x] of Object.entries(v)) { if (x && typeof x === 'object') lines(x, `${path}.${key}`, out); else out.push(`${path}.${key} ${plain(key, x)}`); }
      else out.push(`${path} ${plain('', v)}`);
      return out;
    };
    const both = async (label: string, ask: (lead: number, k: number) => Promise<Answer>) => {
      const [a, b] = [await ask(alone, 0), await ask(several, 1)];
      const [x, y] = [lines({ status: a.status, body: a.data }, '', []), lines({ status: b.status, body: b.data }, '', [])];
      const extra = (p: string[], q: string[]) => { const left = [...q]; return p.filter((l) => { const at_ = left.indexOf(l); if (at_ >= 0) left.splice(at_, 1); return at_ < 0; }); };
      for (const [side, list] of [['alone', extra(x, y)], ['shared', extra(y, x)]] as const) for (const l of list) if (!CHOSEN.some(([re]) => re.test(`${label} ${l}`))) leaks.push(`${who} ${label}, only when ${side}: ${l.slice(0, 220)}`);
    };
    const pages = async (when: string) => {
      for (const page of ['', '/calls', '/phones', '/score', '/next-action', '/kyc', '/recent-callers', '/people', '/work']) await both(`${when} GET /leads/:id${page}`, (id) => http('GET', `/leads/${id}${page}`, who));
      await both(`${when} GET /inbox/:id`, (id) => http('GET', `/inbox/${id}`, who));
      await both(`${when} its row in GET /leads`, async (id) => { const r = await http('GET', '/leads?q=Pair', who); return { ...r, data: r.data.leads.find((l: any) => l.id === id) }; });
    };
    await pages('when new:');
    await both('POST presence', (id) => http('POST', `/leads/${id}/presence`, who, { mode: 'viewing' }));
    await both('POST note', (id) => http('POST', `/leads/${id}/note`, who, { body: 'same words' }));
    await both('POST dialer/start', (id) => http('POST', `/dialer/start/${id}`, who).then(async (r) => { await http('POST', `/leads/${id}/call`, who, { disposition: 'Interested', notes: 'spoke' }); return r; }));
    await both('POST tasks', (id) => http('POST', `/leads/${id}/tasks`, who, { type: 'Call back', due_at: at(2) }));
    await both('POST labels', (id) => http('POST', `/leads/${id}/labels`, who, { labels: ['Investor'] }));
    await both('POST visits', (id) => http('POST', '/visits', who, { lead_id: id, project_id: projects[0], scheduled_at: at(3) }));
    await both('POST hold', (id, k) => http('POST', `/units/${flats[k]}/hold`, who, { lead_id: id }));
    await both('POST approvals', (id, k) => http('POST', '/approvals', who, { type: 'booking', lead_id: id, unit_id: flats[k], amount_lakhs: 50 }));
    await both('POST stage', (id) => http('POST', `/leads/${id}/stage`, who, { stage: 'Working Deal' }));
    await both('POST same number again', (id) => http('POST', '/leads', who, { name: 'Pair again', phone: one('SELECT phone FROM leads WHERE id = ?', id).phone }));
    await pages('after work:');
    await both('POST heat', (id) => http('POST', `/leads/${id}/temperature`, 'admin', { temperature: 'Cold', person_id: idOf(who) }));
    await both('heat set by the admin: GET /leads/:id/score', (id) => http('GET', `/leads/${id}/score`, who));
    await both('do not contact on', (id) => http('PATCH', `/leads/${id}`, who, { do_not_contact: true }));
    await pages('marked do not contact:');
    await both('do not contact off', (id) => http('PATCH', `/leads/${id}`, who, { do_not_contact: false }));
    if (who === 't2') {
      await both('POST handoff', (id) => http('POST', `/leads/${id}/handoff`, who, { sales_id: idOf('c1'), notes: 'please take this one' }));
      await both('after a hand-off: GET /leads/:id', (id) => http('GET', `/leads/${id}`, who));
    }
    await both('DELETE lead', (id) => http('DELETE', `/leads/${id}`, who));
    onlyDefaults();
  }
  assert.deepEqual([...new Set(leaks)], []);
});

// ---------------------------------------------------------------- Single holes, each with its own test

test('what a colleague typed as the source of a WhatsApp yes is not shown to the others', async () => {
  const leaks: string[] = [];
  for (const who of ['t2', 'c1'] as Who[]) {
    await ok('POST', '/leads', who, { name: 'Privacy Again', phone: '9812300001', wa_opt_in: true, wa_opt_in_source: `${NAME[who]} asked on the call` });
    for (const o of others(who)) for (const path of [`/leads/${L}`, '/queue?tab=followups', '/queue?tab=visits', '/hot-board', '/dialer/next']) {
      if ((await http('GET', path, o)).text.includes(`${NAME[who]} asked on the call`)) leaks.push(`${o} GET ${path} shows what ${who} typed`);
    }
  }
  h.db.run(`UPDATE leads SET wa_opt_in = 0, wa_opt_in_source = '', wa_opt_in_at = NULL WHERE id = ?`, L);
  assert.deepEqual(leaks, []);
});

test('a kind of follow-up a colleague typed on the shared lead is not offered to the others', async () => {
  await ok('POST', `/leads/${L}/tasks`, 't1', { type: 'mkalpha kind', due_at: at(2) });
  const leaks: string[] = [];
  for (const who of others('t1')) for (const path of ['/leads', '/followups']) if ((await http('GET', path, who)).text.includes('mkalpha kind')) leaks.push(`${who} GET ${path}`);
  h.db.run(`DELETE FROM tasks WHERE type = 'mkalpha kind'`);
  assert.deepEqual(leaks, []);
});

test('a flat a colleague holds for the shared lead looks like any other held flat', async () => {
  const leaks: string[] = [];
  const alone = (await ok('POST', '/leads', 'c2', { name: 'Flat Alone', phone: '9812600001' })).id;
  const [f1, f2, f3] = [1, 2, 3].map((x) => sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'F', 1, ?, 90)`, projects[0], String(x)));
  await ok('POST', `/units/${f1}/hold`, 'c2', { lead_id: alone });
  await ok('POST', `/units/${f2}/hold`, 'c2', { lead_id: L });
  const flat = async (id: number) => (await ok('GET', `/projects/${projects[0]}/units`, 't2')).units.find((u: any) => u.id === id);
  const [normal, colleagues] = [await flat(f1), await flat(f2)];
  assert.equal(colleagues.lead_name === 'Privacy Customer', false);
  if (Boolean(normal.lead_name) !== Boolean(colleagues.lead_name)) leaks.push(`a held flat names its customer (${normal.lead_name}); one held by a colleague for the shared lead has no name`);
  // Someone who manages flats moves it to another customer: their own timeline must not say it had been held for this one.
  await ok('POST', `/units/${f3}/hold`, 'c2', { lead_id: L });
  allow('t2', ['inventory.manage']);
  const other = (await ok('POST', '/leads', 't2', { name: 'Flat Taker', phone: '9812600002' })).id;
  await ok('POST', `/units/${f3}/customer`, 't2', { lead_id: other });
  const line = (await ok('GET', `/leads/${L}`, 't2')).timeline.find((a: any) => /F-3/.test(a.title));
  if (line) leaks.push(`t2's own timeline: "${line.title}"`);
  onlyDefaults();
  assert.deepEqual(leaks, []);
});

test('adding a number a colleague already added answers as if it were new', async () => {
  const phone = one('SELECT phone FROM lead_phones WHERE id = ?', items.t1.lead_phones[0]).phone;
  const r = await http('POST', `/leads/${L}/phones`, 't2', { phone, label: 'office' });
  assert.equal(r.status, 201, r.text);
  assert.deepEqual([leaksIn('t2', r.text), leaksIn('t2', (await http('GET', `/leads/${L}/phones`, 't2')).text)], [[], []], 'the id is the colleague\'s row');
});

// ---------------------------------------------------------------- When the others are stopped

test('a booking by one person tells the others only that the lead is closed', async () => {
  const id = (await ok('POST', '/leads', 'admin', { name: 'Closing Customer', phone: '9812500001', source: 'Website' })).id;
  await ok('POST', '/leads/share', 'admin', { lead_ids: [id], to: 'selected', people: PEOPLE.map((w) => ({ user_id: idOf(w) })), main_user_id: idOf('t1') });
  const flat = sql(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'X', 1, '1', 90)`, projects[1]);
  allow('t2', ['unit.book']);
  const ask = (await ok('POST', '/approvals', 't2', { type: 'booking', lead_id: id, unit_id: flat, amount_lakhs: 88.44, note: 'mkbravo closing' })).id;
  const bells = new Map(PEOPLE.map((w) => [w, one('SELECT COALESCE(MAX(id), 0) AS id FROM notifications WHERE user_id = ?', idOf(w)).id]));
  await ok('POST', `/approvals/${ask}/review`, 'admin', { approve: true });
  const leaks: string[] = [];
  for (const who of ['t1', 'c1', 'c2'] as Who[]) {
    for (const note of all('SELECT title, body FROM notifications WHERE user_id = ? AND id > ?', idOf(who), bells.get(who))) {
      if (note.title !== 'Lead closed' || note.body !== 'Closing Customer: this lead is closed.') leaks.push(`${who} was told: ${note.title} / ${note.body}`);
    }
    for (const path of ['', '/calls', '/score', '/next-action', '/recent-callers']) {
      const text = (await http('GET', `/leads/${id}${path}`, who)).text;
      if (/88\.44|Booked|booking approved/i.test(text.replace(/"booking":null/, ''))) leaks.push(`${who} /leads/:id${path} says it is booked: ${/.{40}(88\.44|Booked|booking approved).{40}/i.exec(text)?.[0]}`);
      for (const l of leaksIn(who, text)) leaks.push(`${who} /leads/:id${path}: ${l}`);
    }
    for (const [method, path, body] of [['PATCH', `/leads/${id}`, { do_not_contact: false }], ['POST', `/dialer/start/${id}`, {}], ['POST', '/visits', { lead_id: id, project_id: projects[0], scheduled_at: at(2) }], ['POST', `/leads/${id}/tasks`, { type: 'Call back', due_at: at(2) }]] as const) {
      const r = await http(method, path, who, body);
      if (r.status < 400 || !/^(This lead is closed|This contact is marked do not contact)/.test(r.data.error)) leaks.push(`${who} ${method} ${path}: ${r.status} ${r.text.slice(0, 100)}`);
    }
  }
  onlyDefaults();
  assert.deepEqual(leaks, []);
});
