// The last pre-live findings, each with its twin: the same steps on a lead with one owner, on a shared lead where ann is the main person
// and on one where she is not. The answers and the pages must be the same, and nothing that happens on ann's side may change a single
// word on the pages of bob, who works the same customer with a part of his own. See docs/SHARED-LEADS-SPEC.md 6.2, 7, 8.4, 8.5, 8.6, 23.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-final');
let k: SharedKit;
const T0 = Math.floor(Date.now() / 60000) * 60000;
const at = (days: number) => new Date(T0 + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
let n = 0;
async function call(method: string, path: string, who: string, body?: unknown) {
  n += 1;
  const res = await fetch(`${k.base}/api${path}`, {
    method, headers: { 'Content-Type': 'application/json', cookie: k.cookie(who), 'X-Forwarded-For': `10.6.${Math.floor(n / 100) % 250}.1` }, body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let data: any = text;
  try { data = JSON.parse(text); } catch { /* a file */ }
  return { status: res.status, data };
}
/** The answer of a write: its status, with the words when it was refused. */
const does = async (method: string, path: string, who: string, body?: unknown) => { const r = await call(method, path, who, body); return r.status < 300 ? r.status : `${r.status} ${r.data.error}`; };
const assign = (id: number, by: string, to: string) => does('POST', '/leads/assign', by, { lead_ids: [id], owner_id: k.ids[to], override_reason: 'because I say so' });
const hand = (id: number, by: string, to: string) => does('POST', `/leads/${id}/handoff`, by, { sales_id: k.ids[to], notes: 'please take over' });
const note = (id: number, who: string, body: string) => does('POST', `/leads/${id}/note`, who, { body });
const task = (id: number, who: string, notes: string) => does('POST', `/leads/${id}/tasks`, who, { type: 'Call back', due_at: at(1), notes });
const stage = (id: number, who: string, to: string) => does('POST', `/leads/${id}/stage`, who, { stage: to, ...(to === 'Lost' ? { lost_reason: 'Budget' } : {}) });

// ---- KYC numbers and files
const PAN = 'ABCPE1234F';
const AADHAAR = '234123412346';
const saveKyc = (id: number, who: string, body: unknown) => does('PUT', `/leads/${id}/kyc`, who, body);
const kyc = async (id: number, who: string) => { const r = await call('GET', `/leads/${id}/kyc`, who); return r.status === 200 ? `${r.data.pan || '-'} / ${r.data.aadhaar || '-'}` : r.status; };
async function upload(id: number, who: string, type: string, person?: string) {
  const res = await fetch(`${k.base}/api/leads/${id}/documents?type=${type}&name=file.pdf${person ? `&person_id=${k.ids[person]}` : ''}`, {
    method: 'POST', headers: { 'Content-Type': 'application/pdf', cookie: k.cookie(who) }, body: Buffer.from('%PDF-1.4 test'),
  });
  return res.status < 300 ? res.status : `${res.status} ${(await res.json()).error}`;
}
const newestFile = (id: number) => k.db.get('SELECT id FROM documents WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id as number;
const opens = async (id: number, who: string) => (await call('GET', `/documents/${newestFile(id)}/file`, who)).status;

// ---- bookings
let flats = 0;
const flat = () => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'F', 1, ?, 90)`, k.p1, `F${flats += 1}`).id as number;
const askBooking = (id: number, who: string) => does('POST', '/approvals', who, { type: 'booking', lead_id: id, unit_id: flat(), amount_lakhs: 80, discount_percent: 0, note: 'please book' });
const approve = (id: number) => does('POST', `/approvals/${k.db.get('SELECT id FROM approvals WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id}/review`, 'admin', { approve: true });
const bookingOf = (id: number) => k.db.get('SELECT id FROM bookings WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id as number;
const schedule = (id: number, who: string) => does('PUT', `/bookings/${bookingOf(id)}/schedule`, who, { items: [{ label: 'Token', due_date: '2027-03-01', amount_lakhs: 30 }, { label: 'Agreement', due_date: '2027-06-01', amount_lakhs: 50 }] });
const paid = (id: number, who: string) => does('POST', `/payments/${k.db.get('SELECT id FROM payments WHERE booking_id = ? AND paid_at IS NULL ORDER BY id LIMIT 1', bookingOf(id)).id}/paid`, who, { reference: 'CHQ 123' });
const cancel = (id: number) => does('POST', `/bookings/${bookingOf(id)}/cancel`, 'admin', { reason: 'customer left' });
/** Whose the booking is now, and who it counts for: names from the owner rows. */
const bookingRows = (id: number) => Object.fromEntries(k.db.all(`SELECT w.kind, u.name FROM lead_work_owner w JOIN users u ON u.id = w.user_id WHERE w.lead_id = ? AND w.kind IN ('booking','booking_credit')`, id).map((r: any) => [r.kind, r.name]));

/** Time passes: everything on the lead so far is a minute older. */
function age(id: number) {
  for (const [table, columns] of [['activities', ['created_at']], ['tasks', ['created_at', 'completed_at']], ['approvals', ['created_at']], ['site_visits', ['created_at']],
    ['documents', ['created_at']], ['bookings', ['created_at']], ['lead_members', ['added_at', 'closed_at']]] as const) {
    for (const c of columns) k.db.run(`UPDATE ${table} SET ${c} = datetime(${c}, '-61 seconds') WHERE lead_id = ? AND ${c} IS NOT NULL`, id);
  }
}

/** The lead page as one person reads it: 404, or what is on it, the lines in the order of the page. `count`: only the newest lines. */
async function page(id: number, who: string, count?: number) {
  const r = await call('GET', `/leads/${id}`, who);
  if (r.status !== 200) return r.status;
  const d = r.data;
  const lines = (d.timeline as any[]).map((t) => `${t.title} | ${String(t.body).replace(/Receipt \S+/, 'Receipt R')} <${t.actor}>`);
  return {
    owner: d.lead.owner_name, stage: d.lead.stage, stopped: d.lead.do_not_contact, budget: d.lead.budget_lakhs, booked: Boolean(d.booking),
    lines: count == null ? lines : lines.slice(0, count),
    files: (d.documents as any[]).map((f) => `${f.type} ${f.status} <${f.uploaded_by_name}>`),
    next: (await call('GET', `/leads/${id}/next-action`, who)).data.action,
  };
}
/** The lines about the booking: its request and approval, the stage and its payments. */
const dealLines = async (id: number, who: string) => { const p = await page(id, who); return typeof p === 'number' ? p : p.lines.filter((l) => /^(Payment|Booking|Stage:)/.test(l)); };

/** Every page one person can open that could show the lead, word for word. Only the fields that tell the time are left out. */
const CLOCK = /"(at|now|as_of|generated_at|server_time|minutes_waiting|generated|ago)":"?[^,"}]*"?/g;
async function pagesOf(who: string, id: number) {
  const out: Record<string, string> = {};
  for (const path of [`/leads/${id}`, '/leads', `/leads/${id}/recent-callers`, `/leads/${id}/calls`, `/leads/${id}/next-action`, `/leads/${id}/score`, `/leads/${id}/work`, `/leads/${id}/people`, `/leads/${id}/kyc`,
    `/inbox/${id}`, '/inbox', '/followups', '/followups?view=upcoming', '/followups?view=done', '/followups/summary', '/visits', '/approvals', '/bookings', '/notifications', '/queue', '/performance', '/targets', '/dashboard', '/brief']) {
    const r = await call('GET', path, who);
    out[path] = `${r.status} ${JSON.stringify(r.data).replace(CLOCK, '')}`;
  }
  return out;
}

type Go = <T>(what: string, act: () => Promise<T>, opts?: { sold?: boolean }) => Promise<T>;
/**
 * The same steps on a lead with one owner, a shared lead where ann is the main person, and one where she is not. Each step goes through
 * `go`: on the shared leads bob's pages are read before and after it and must not differ by a word.
 * `sold`: the booking is approved. A sale closes every other part of a shared lead (spec section 7), so bob's pages are not compared.
 */
async function twins(play: (id: number, go: Go, shared: boolean) => Promise<unknown>) {
  const make = () => k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann, stage: 'Contacted' });
  const one = make();
  const main = make(); await k.share(main, ['ann', 'bob', 'cat']);
  const second = make(); await k.share(second, ['bob', 'ann', 'cat']);
  const out: unknown[] = [];
  for (const [id, kind] of [[one, 'one owner'], [main, 'shared, ann is the main person'], [second, 'shared, bob is the main person']] as const) {
    age(id);
    const go: Go = async (what, act, opts = {}) => {
      const watch = id !== one && !opts.sold;
      const was = watch ? await pagesOf('bob', id) : {};
      const answer = await act();
      if (watch) assert.deepEqual(await pagesOf('bob', id), was, `${kind}: bob's pages after "${what}"`);
      age(id);
      return answer;
    };
    out.push(await play(id, go, id !== one));
  }
  assert.deepEqual(out[1], out[0], 'shared, ann is the main person');
  assert.deepEqual(out[2], out[0], 'shared, ann is not the main person');
  return { one, main, second, answer: out[0] as any };
}

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  k.db.run('DELETE FROM workflow_rules');
  await k.addUser('cm2', 'closing_manager', [k.p1]);
  await k.addUser('sm', 'closing_manager', [k.p1]);
  await k.addUser('head', 'site_head', [k.p1]);
  await k.addUser('payp', 'payment_followup', [k.p1]);
  // A telecaller of another team, with a manager of his own: "tel" stands where bob stands in the last two findings.
  await k.addUser('tel', 'telecaller', [k.p2]);
  await k.addUser('mgr', 'closing_manager', [k.p2]);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.sm, k.ids.cm2);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.mgr, k.ids.tel);
});
after(() => k.stop());

// ---------------------------------------------------------------- 1. PAN and Aadhaar numbers

test('PAN and Aadhaar numbers go with the lead: to who gets it, on both ends while it is away, and back with what the holder added', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann saves the PAN', () => saveKyc(id, 'ann', { pan: PAN })), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'))];
    const handed = [await kyc(id, 'ann'), await kyc(id, 'cm2')];
    steps.push(await go('cm2 saves the Aadhaar', () => saveKyc(id, 'cm2', { aadhaar: AADHAAR })));
    const away = [await kyc(id, 'ann'), await kyc(id, 'cm2'), await kyc(id, 'boss')];
    steps.push(await go('cm2 hands to sm', () => hand(id, 'cm2', 'sm')));
    const passed = [await kyc(id, 'ann'), await kyc(id, 'sm'), await kyc(id, 'cm2')];
    steps.push(await go('the admin gives it back', () => assign(id, 'admin', 'ann')));
    return { steps, handed, away, passed, back: await kyc(id, 'ann'), line: ((await page(id, 'ann')) as any).lines.filter((l: string) => l.startsWith('KYC')) };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [200, 200, 200, 200, 200]);
  assert.deepEqual(a.handed, [`${PAN} / -`, `${PAN} / -`], 'the PAN she saved is on the lead of who got it');
  assert.deepEqual(a.away, Array(3).fill(`${PAN} / XXXX XXXX 2346`), 'what the holder adds is on her lead too, and her manager reads it');
  assert.deepEqual(a.passed, [`${PAN} / XXXX XXXX 2346`, `${PAN} / XXXX XXXX 2346`, 404]);
  assert.equal(a.back, `${PAN} / XXXX XXXX 2346`, 'nothing has to be asked for again');
  // She reads the line of what the holder saved, under the holder's name, and no line shows a whole number.
  assert.deepEqual([a.line.length, a.line[0], /^KYC details updated \| PAN \S+ <ann>$/.test(a.line[1]), a.line.join().includes(PAN)], [2, 'KYC details updated | Aadhaar ending 2346 <cm2>', true, false]);
  // Never on the lead of a colleague: the others on the shared leads start empty and stay empty.
  for (const id of [t.main, t.second]) assert.deepEqual([await kyc(id, 'bob'), k.part(id, 'bob').kyc_pan_enc, k.part(id, 'cat').kyc_aadhaar_last4], ['- / -', '', '']);
});

// ---------------------------------------------------------------- 2. files uploaded for someone

test('a file uploaded by her manager or the site head is on her lead, before and after the hand-off, and comes back with it', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('her manager uploads the PAN', () => upload(id, 'boss', 'PAN')), await go('the site head uploads the Aadhaar', () => upload(id, 'head', 'Aadhaar'))];
    const first = { ann: await page(id, 'ann', 2), boss: await page(id, 'boss', 2), head: ((await page(id, 'head')) as any).files, opens: [await opens(id, 'ann'), await opens(id, 'boss')] };
    steps.push(await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')));
    steps.push(await go('the manager of the holder uploads', () => upload(id, 'sm', 'Photo')), await go('the site head uploads again', () => upload(id, 'head', 'Agreement')));
    steps.push(await go('the site head verifies it', () => does('POST', `/documents/${newestFile(id)}/review`, 'head', { status: 'verified' })));
    const away = { ann: await page(id, 'ann', 3), cm2: ((await page(id, 'cm2')) as any).files, sm: ((await page(id, 'sm')) as any).files, opens: [await opens(id, 'ann'), await opens(id, 'cm2')] };
    steps.push(await go('the admin gives it back', () => assign(id, 'admin', 'ann')));
    return { steps, first, away, back: ((await page(id, 'ann')) as any).files };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [201, 201, 200, 201, 201, 200, 200]);
  assert.deepEqual(a.first.ann.files, ['Aadhaar pending <head>', 'PAN pending <boss>']);
  assert.deepEqual(a.first.ann.lines, ['Document uploaded: Aadhaar |  <head>', 'Document uploaded: PAN |  <boss>']);
  assert.deepEqual([a.first.boss, a.first.head, a.first.opens], [a.first.ann, a.first.ann.files, [200, 200]]);
  const all = ['Agreement verified <head>', 'Photo pending <sm>', 'Aadhaar pending <head>', 'PAN pending <boss>'];
  assert.deepEqual([a.away.ann.files, a.away.cm2, a.away.sm, a.away.opens, a.back], [all, all, all, [200, 200], all]);
  assert.deepEqual(a.away.ann.lines, ['Document verified: Agreement |  <head>', 'Document uploaded: Agreement |  <head>', 'Document uploaded: Photo |  <sm>']);
  // The person a file is for can be named: by an admin, and by a site head who reads several people at work. Never one they cannot see.
  const id = await k.shared(['ann', 'bob'], { owner_id: k.ids.ann });
  const was = await pagesOf('bob', id);
  assert.deepEqual([await upload(id, 'admin', 'PAN'), await upload(id, 'admin', 'Photo', 'ann'), await upload(id, 'boss', 'Aadhaar', 'bob')], [201, 201, 201]);
  assert.deepEqual(((await page(id, 'ann')) as any).files, ['Aadhaar pending <boss>', 'Photo pending <Administrator>'], 'an admin\'s file with nobody named stays the office\'s own');
  assert.deepEqual(await pagesOf('bob', id), was, 'her manager cannot put a file on bob\'s lead');
});

// ---------------------------------------------------------------- 3. a booked lead that moves

const sell = async (id: number, go: Go) => [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('the site head asks for the booking', () => askBooking(id, 'head')),
  await go('the admin approves', () => approve(id), { sold: true })];

test('booked, then passed on: the booking is on the lead of who has it, its pre-sales is not stopped, and a cancellation opens it again', async () => {
  const t = await twins(async (id, go) => {
    const steps = [...await sell(id, go), await go('cm2 hands to sm', () => hand(id, 'cm2', 'sm'))];
    const passed = { ann: await page(id, 'ann', 2), boss: await page(id, 'boss', 2), sm: await page(id, 'sm', 2), cm2: await page(id, 'cm2'), list: (await call('GET', '/bookings', 'sm')).data.bookings.filter((b: any) => b.lead_id === id).length };
    steps.push(await go('the site head sets the schedule', () => schedule(id, 'head')), await go('the site head records a payment', () => paid(id, 'head')));
    const paying = [await dealLines(id, 'ann'), await dealLines(id, 'sm')];
    steps.push(await go('the admin cancels', () => cancel(id)));
    const cancelled = { ann: await page(id, 'ann', 2), sm: await page(id, 'sm', 2) };
    steps.push(await go('sm marks it lost', () => stage(id, 'sm', 'Lost')));
    return { steps, passed, paying, cancelled, lost: [((await page(id, 'ann')) as any).stage, ((await page(id, 'sm')) as any).stage] };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [200, 201, 200, 200, 200, 200, 200, 200]);
  assert.deepEqual([a.passed.ann.stage, a.passed.ann.stopped, a.passed.ann.booked, a.passed.ann.owner, a.passed.ann.next, a.passed.cm2, a.passed.list], ['Booked', 0, true, 'sm', a.passed.sm.next, 404, 1]);
  assert.deepEqual([a.passed.boss, a.passed.sm], [a.passed.ann, a.passed.ann], 'her manager and the new holder read the lead as she does');
  assert.equal(a.paying[0][0], 'Payment received: Token | ₹30 Lakhs. Receipt R <head>');
  assert.deepEqual(a.paying[1], a.paying[0]);
  assert.deepEqual([a.cancelled.ann.stage, a.cancelled.ann.booked, a.cancelled.sm], ['Working Deal', false, a.cancelled.ann]);
  assert.deepEqual(a.cancelled.ann.lines, ['Booking cancelled | customer left <Administrator>', 'Stage: Booked → Working Deal |  <Administrator>']);
  assert.deepEqual(a.lost, ['Lost', 'Lost']);
  // The booking row is with who has the lead; the sale still counts for who was credited when it was approved.
  for (const id of [t.main, t.second]) assert.deepEqual(bookingRows(id), { booking: 'sm', booking_credit: 'cm2' });
});

test('booked, then taken by the manager of the holder: the telecaller it came from still reads her sale', async () => {
  const t = await twins(async (id, go) => {
    const steps = [...await sell(id, go), await go('his manager takes it', () => assign(id, 'sm', 'sm'))];
    return { steps, ann: await page(id, 'ann', 2), sm: await page(id, 'sm', 2), cm2: await page(id, 'cm2') };
  });
  const a = t.answer;
  assert.deepEqual([a.steps, a.cm2], [[200, 201, 200, 200], 404]);
  assert.deepEqual([a.ann.stage, a.ann.stopped, a.ann.booked, a.ann.owner], ['Booked', 0, true, 'sm']);
  assert.deepEqual(a.ann.lines, ['Protected lead moved by a manager | Booked. Reason: because I say so <sm>', 'Assigned to sm | Reassigned <sm>']);
  assert.deepEqual(a.sm, a.ann);
});

test('booked, then given back: the booking, its payments and its cancellation are on her lead, and she can work it again', async () => {
  const t = await twins(async (id, go) => {
    const steps = [...await sell(id, go), await go('the admin gives it back', () => assign(id, 'admin', 'ann'))];
    const back = { ann: await page(id, 'ann', 2), boss: await page(id, 'boss', 2), cm2: await page(id, 'cm2'), list: (await call('GET', '/bookings', 'boss')).data.bookings.filter((b: any) => b.lead_id === id).length };
    steps.push(await go('the site head sets the schedule', () => schedule(id, 'head')), await go('the site head records a payment', () => paid(id, 'head')));
    const paying = [await dealLines(id, 'ann'), await dealLines(id, 'boss')];
    steps.push(await go('the admin cancels', () => cancel(id)));
    const cancelled = await page(id, 'ann', 2);
    steps.push(await go('ann marks it lost', () => stage(id, 'ann', 'Lost')));
    return { steps, back, paying, cancelled, lost: ((await page(id, 'ann')) as any).stage };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [200, 201, 200, 200, 200, 200, 200, 200]);
  assert.deepEqual([a.back.ann.stage, a.back.ann.stopped, a.back.ann.booked, a.back.ann.owner, a.back.cm2, a.back.list, a.back.boss], ['Booked', 0, true, 'ann', 404, 1, a.back.ann]);
  assert.equal(a.paying[0][0], 'Payment received: Token | ₹30 Lakhs. Receipt R <head>');
  assert.deepEqual(a.paying[1], a.paying[0]);
  assert.deepEqual([a.cancelled.stage, a.cancelled.booked, a.cancelled.lines], ['Working Deal', false, ['Booking cancelled | customer left <Administrator>', 'Stage: Booked → Working Deal |  <Administrator>']]);
  assert.equal(a.lost, 'Lost');
  for (const id of [t.main, t.second]) assert.deepEqual(bookingRows(id), { booking: 'ann', booking_credit: 'cm2' });
});

// ---------------------------------------------------------------- 4. a lead a rule gives to several people

test('a lead that a rule gives to several people has the same first lines as one a rule gives to one person, for everyone on it', async () => {
  let seq = 0;
  async function byRule(people: string[], by = 'admin') {
    k.db.run('DELETE FROM lead_route_people'); k.db.run('DELETE FROM lead_routes');
    const ids = people.map((w) => k.ids[w]);
    const rule = await call('POST', '/routing/rules', 'admin', {
      name: 'Rule one', match_source: 'Website', user_ids: ids, mode: ids.length > 1 ? 'selected' : 'round_robin', project_id: k.p1,
      ...(ids.length > 1 ? { people_projects: ids.map((u, i) => ({ user_id: u, project_id: [k.p1, k.p2, k.p3][['ann', 'bob', 'cat'].indexOf(people[i])], is_main: i === 0 })) } : {}),
    });
    assert.equal(rule.status, 201, JSON.stringify(rule.data));
    const made = await call('POST', '/leads', by, { name: `Rule Customer${seq += 1}`, phone: `+9198333${String(seq).padStart(5, '0')}`, source: 'Website', notes: 'wants 2 BHK', project_id: k.p1 });
    assert.equal(made.status, 201, JSON.stringify(made.data));
    return made.data.id as number;
  }
  const lines = async (id: number, who: string) => ((await page(id, who)) as any).lines as string[];
  const one = await byRule(['ann']);
  const main = await byRule(['ann', 'bob', 'cat']);
  const second = await byRule(['bob', 'ann', 'cat']);
  const first = ['Assigned by mapping: Rule one |  <Administrator>', 'Lead created from Website | wants 2 BHK <Administrator>'];
  for (const who of ['ann', 'boss', 'head']) assert.deepEqual([await lines(one, who), await lines(main, who), await lines(second, who)], [first, first, first], who);
  // Every person on it reads those two lines and nothing else, and the admin reads the rule's line once.
  for (const id of [main, second]) {
    assert.deepEqual([await lines(id, 'bob'), await lines(id, 'cat')], [first, first]);
    assert.deepEqual(await lines(id, 'admin'), ['Assigned by mapping: Rule one |  <Administrator>', 'Shared with 3 people | ann, bob, cat <Administrator>'.replace('ann, bob, cat', id === main ? 'ann, bob, cat' : 'bob, ann, cat'), first[1]]);
  }
  // Typed in by a member of staff who is not on it: nobody on the lead reads that name, on either line.
  const typed = await byRule(['ann', 'bob', 'cat'], 'src');
  for (const who of ['ann', 'bob']) assert.deepEqual(await lines(typed, who), ['Assigned by mapping: Rule one |  <null>', 'Lead created from Website |  <null>'], who);
  k.db.run('DELETE FROM lead_route_people'); k.db.run('DELETE FROM lead_routes');
});

// ---------------------------------------------------------------- 5. payment follow-up staff

test('payment follow-up staff read the lines of the booking they work: their own payment, the approval and the stage', async () => {
  const t = await twins(async (id, go, shared) => {
    // A colleague's own work, before the sale: none of it may reach the payment person.
    if (shared) assert.deepEqual([await note(id, 'bob', 'BOB NOTE'), await stage(id, 'bob', 'Qualified')], [200, 200]);
    const steps = [await go('the site head asks for the booking', () => askBooking(id, 'head')), await go('the admin approves', () => approve(id), { sold: true }),
      await go('the site head sets the schedule', () => schedule(id, 'head')), await go('the payment person records a payment', () => paid(id, 'payp'))];
    const payp = await page(id, 'payp') as any;
    return { steps, lines: await dealLines(id, 'payp'), hers: await dealLines(id, 'ann'), stage: payp.stage, booked: payp.booked, owner: payp.owner };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [201, 200, 200, 200]);
  assert.deepEqual(a.lines, ['Payment received: Token | ₹30 Lakhs. Receipt R <payp>', 'Booking approved |  <Administrator>', 'Stage: Contacted → Booked | ₹80 Lakhs <Administrator>', 'Booking approval requested | please book <head>']);
  assert.deepEqual([a.hers, a.stage, a.booked, a.owner], [a.lines, 'Booked', true, 'ann']);
  for (const id of [t.main, t.second]) {
    const all = JSON.stringify((await call('GET', `/leads/${id}`, 'payp')).data);
    assert.ok(!all.includes('BOB NOTE') && !all.includes('→ Qualified') && !all.includes('Office'), 'nothing of a colleague, and no word that only a shared lead has');
  }
});

// ---------------------------------------------------------------- 6 and 7. handed to someone who is on the lead already

/**
 * tel hands his lead to cm2 and his manager takes it back with a reason. `others`: who shares the lead with him, the main person first
 * (none: a lead of his own). When ann is on it she hands to cm2 first, so cm2 has it from her; `sameSecond`: both hand-overs in one second.
 */
async function takenBack(others: string[] | null, sameSecond = false) {
  const id = k.lead({ owner_id: k.ids.tel, presales_id: k.ids.tel, stage: 'Contacted', project_id: k.p2 });
  if (others) await k.share(id, others);
  age(id);
  assert.equal(await task(id, 'tel', 'TEL TASK'), 201);
  age(id);
  const fromAnn = Boolean(others?.includes('ann'));
  if (fromAnn) { assert.equal(await hand(id, 'ann', 'cm2'), 200); if (!sameSecond) age(id); }
  assert.equal(await hand(id, 'tel', 'cm2'), 200);
  if (fromAnn && sameSecond) {
    // Both hand-overs happened in one second: the clock cannot tell that cm2 had the lead from ann already.
    const second = k.part(id, 'ann').closed_at;
    k.db.run('UPDATE lead_members SET closed_at = ? WHERE lead_id = ? AND user_id = ?', second, id, k.ids.tel);
    k.db.run('UPDATE lead_members SET added_at = ? WHERE lead_id = ? AND user_id = ?', second, id, k.ids.cm2);
  }
  age(id);
  // What whoever has the colleague's lead does next is not on his page.
  if (others) assert.deepEqual([await note(id, 'cm2', 'CM2 NOTE'), await does('PATCH', `/leads/${id}`, 'cm2', { budget_lakhs: 77 })], [200, 200]);
  age(id);
  const away = await page(id, 'tel') as any;
  const watched = others ? (fromAnn ? ['cm2', 'ann'] : ['cm2']) : [];
  const was = Object.fromEntries(await Promise.all(watched.map(async (w) => [w, await pagesOf(w, id)])));
  const answer = await assign(id, 'mgr', 'tel');
  for (const w of watched) assert.deepEqual(await pagesOf(w, id), was[w], `${w}'s pages after the manager of a colleague took that colleague's lead back (${others}${sameSecond ? ', one second' : ''})`);
  const back = await page(id, 'tel') as any;
  const all = JSON.stringify([away, back]);
  assert.ok(!/CM2 NOTE|<ann>|<Office>/.test(all), `tel reads nothing of ann or of what cm2 does for her (${others}${sameSecond ? ', one second' : ''}): ${all}`);
  return { answer, away: [away.owner, away.budget, away.lines.slice(0, 2).map((l: string) => l.replace('Not Contacted', 'Contacted'))], back: [back.owner, back.budget, back.stopped, back.lines.slice(0, 2)], id };
}

test('his manager takes back a lead he handed to someone already on it: he reads the protected line, and nobody else reads a word of it', async () => {
  const { id: _one, ...one } = await takenBack(null);
  assert.equal(one.answer, 200);
  assert.deepEqual(one.away, ['cm2', null, ['Stage: Contacted → Qualified |  <tel>', 'Assigned to cm2 | please take over <tel>']]);
  assert.deepEqual(one.back, ['tel', null, 0, ['Protected lead moved by a manager | Follow-up scheduled. Reason: because I say so <mgr>', 'Assigned to tel | Reassigned <mgr>']]);
  for (const others of [['ann', 'tel'], ['tel', 'ann'], ['tel', 'cm2'], ['cm2', 'tel']]) {
    const { id, ...shared } = await takenBack(others);
    assert.deepEqual(shared, one, `shared with ${others}`);
    assert.equal(k.part(id, 'tel').status, 'active');
  }
});

test('two hand-overs to the same person within one second: the second giver reads nothing of the first, then or after the take-back', async () => {
  const { id: _one, ...one } = await takenBack(null);
  for (const others of [['ann', 'tel'], ['tel', 'ann']]) {
    const { id, ...shared } = await takenBack(others, true);
    assert.deepEqual(shared, one, `shared with ${others}`);
    // ann and cm2 are one chain; tel and cm2 never were.
    assert.deepEqual(k.db.all(`SELECT u.name FROM lead_work_owner w JOIN lead_members m ON m.id = w.ref_id JOIN users u ON u.id = m.user_id WHERE w.lead_id = ? AND w.kind = 'handed_apart'`, id).map((r: any) => r.name), ['tel']);
  }
});

test('when the colleague\'s lead moves on, nothing changes for who handed his own to that colleague', async () => {
  const id = k.lead({ owner_id: k.ids.tel, presales_id: k.ids.tel, stage: 'Contacted', project_id: k.p2 });
  await k.share(id, ['ann', 'tel']);
  age(id);
  assert.deepEqual([await hand(id, 'ann', 'cm2'), await hand(id, 'tel', 'cm2')], [200, 200]);
  age(id);
  const was = await pagesOf('tel', id);
  assert.deepEqual([await note(id, 'cm2', 'CM2 NOTE'), await hand(id, 'cm2', 'sm'), await note(id, 'sm', 'SM NOTE'), await stage(id, 'sm', 'Working Deal')], [200, 200, 200, 200]);
  assert.deepEqual(await pagesOf('tel', id), was);
  assert.equal(((await page(id, 'ann')) as any).owner, 'sm', 'ann, whose lead it is, reads the new holder');
});

// ---------------------------------------------------------------- 8. what the last re-test found

test('a lead handed over before the numbers went along keeps its PAN and Aadhaar when it comes back', async () => {
  for (const people of [['ann', 'bob'], ['bob', 'ann']]) {
    const id = await k.shared(people);
    assert.equal(await saveKyc(id, 'ann', { pan: PAN, aadhaar: AADHAAR }), 200);
    age(id);
    assert.equal(await hand(id, 'ann', 'cm2'), 200);
    k.db.run("UPDATE lead_members SET kyc_pan_enc = '', kyc_aadhaar_last4 = '', kyc_aadhaar_hash = '' WHERE lead_id = ? AND user_id = ?", id, k.ids.cm2); // as the version before left it
    age(id);
    assert.equal(await assign(id, 'admin', 'ann'), 200);
    assert.equal(await kyc(id, 'ann'), `${PAN} / XXXX XXXX 2346`);
  }
});

test('back from someone who had a part of their own all along: his own numbers, budget and tags, never those of the other part', async () => {
  const by = 'admin';
  for (const people of [['ann', 'bob', 'cat'], ['bob', 'ann', 'cat']]) {
    const id = await k.shared(people);
    assert.deepEqual([await saveKyc(id, 'bob', { pan: PAN }), await does('PATCH', `/leads/${id}`, 'bob', { budget_lakhs: 55 })], [200, 200]);
    assert.equal(await hand(id, 'ann', 'cm2'), 200);
    age(id);
    assert.deepEqual([await saveKyc(id, 'cm2', { pan: 'XYZPE9876K' }), await does('PATCH', `/leads/${id}`, 'cm2', { budget_lakhs: 99 }), await does('POST', `/leads/${id}/labels`, 'cm2', { labels: ['VIP'] })], [200, 200, 200]);
    age(id);
    assert.equal(await hand(id, 'bob', 'cm2'), 200);
    age(id);
    assert.equal(await assign(id, by, 'bob'), 200, by);
    const p: any = (await call('GET', `/leads/${id}`, 'bob')).data.lead;
    assert.deepEqual([await kyc(id, 'bob'), p.budget_lakhs, JSON.stringify(p.labels).includes('VIP')], [`${PAN} / -`, 55, false], by);
  }
});

test('booked first, then handed over: the overdue payment is for who has the lead now, and the sale still counts for who made it', async () => {
  const { sendPaymentReminders } = await import('../server/services/scheduler.ts');
  await twins(async (id, go) => {
    const steps = [await go('the site head asks for the booking', () => askBooking(id, 'head')), await go('the admin approves', () => approve(id), { sold: true }), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'))];
    steps.push(await go('the schedule', () => schedule(id, 'admin')));
    k.db.run("UPDATE payments SET due_date = date('now', '-3 days') WHERE booking_id = ?", bookingOf(id));
    k.db.run('DELETE FROM notifications');
    await sendPaymentReminders();
    const told = k.db.all('SELECT DISTINCT u.name FROM notifications x JOIN users u ON u.id = x.user_id WHERE x.link LIKE ? ORDER BY u.name', `%/leads/${id}%`).map((r: any) => r.name).filter((x: string) => ['ann', 'cm2', 'bob'].includes(x));
    const buyer = k.db.get(`SELECT ${(await import('../server/services/sharedLeads.ts')).BOOKING_HOLDER_SQL} AS who FROM bookings b JOIN leads l ON l.id = b.lead_id WHERE b.id = ?`, bookingOf(id)).who;
    assert.equal(buyer, k.ids.cm2, 'the buyer page names who has the lead now');
    return { steps, told, booked: [((await page(id, 'ann')) as any).booked, ((await page(id, 'cm2')) as any).booked] };
  });
});
