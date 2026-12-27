// A lead that is handed over, passed on and given back is ONE lead going on: for the person who gave it (its pre-sales) and for whoever
// has it now. Every check does the same steps on a lead with one owner, on a shared lead where ann is the main person and on one where
// she is not. The answers and the pages must be the same, line for line and in the same order, and nothing that happens on ann's side
// may change a single word on the pages of bob, who works the same customer with a part of his own.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-handoff');
let k: SharedKit;
let names: Record<number, string> = {};
/** Whole minutes from one moment, so a time typed in comes back as it was sent and is the same on every lead of a check. */
const T0 = Math.floor(Date.now() / 60000) * 60000;
const at = (days: number) => new Date(T0 + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
let n = 0;
async function call(method: string, path: string, who: string, body?: unknown) {
  n += 1;
  const res = await fetch(`${k.base}/api${path}`, {
    method, headers: { 'Content-Type': 'application/json', cookie: k.cookie(who), 'X-Forwarded-For': `10.4.${Math.floor(n / 100) % 250}.1` }, body: body === undefined ? undefined : JSON.stringify(body),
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
const task = (id: number, who: string, notes: string, days = 1) => does('POST', `/leads/${id}/tasks`, who, { type: 'Call back', due_at: at(days), notes });
const visit = (id: number, who: string, days = 2) => does('POST', '/visits', who, { lead_id: id, project_id: k.p1, scheduled_at: at(days) });
const stop = (id: number, who: string) => does('PATCH', `/leads/${id}`, who, { do_not_contact: true });
let flats = 0;
const discount = (id: number, who: string, words: string) => {
  const unit = k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'H', 1, ?, 90)`, k.p1, `H${flats += 1}`).id;
  return does('POST', '/approvals', who, { type: 'discount', lead_id: id, unit_id: unit, amount_lakhs: 80, discount_percent: 5, note: words });
};
/** Time passes: everything on the lead so far is a minute older. */
function age(id: number) {
  for (const [table, columns] of [['activities', ['created_at']], ['tasks', ['created_at', 'completed_at']], ['approvals', ['created_at']], ['site_visits', ['created_at']],
    ['documents', ['created_at']], ['lead_members', ['added_at', 'closed_at']]] as const) {
    for (const c of columns) k.db.run(`UPDATE ${table} SET ${c} = datetime(${c}, '-61 seconds') WHERE lead_id = ? AND ${c} IS NOT NULL`, id);
  }
}

/** The lead page as one person reads it: 404, or everything on it, the lines in the order of the page. */
async function page(id: number, who: string) {
  const r = await call('GET', `/leads/${id}`, who);
  if (r.status !== 200) return r.status;
  const d = r.data;
  return {
    owner: d.lead.owner_name, pre: d.lead.presales_name, stage: d.lead.stage, stopped: d.lead.do_not_contact,
    // The code of a visit is drawn anew for each visit.
    lines: (d.timeline as any[]).map((t) => `${t.title} | ${String(t.body).replace(/\b\d{6}\b/g, 'CODE')} <${t.actor}>`),
    open: (d.tasks as any[]).filter((t) => !t.completed_at).map((t) => `${t.type} ${t.due_at} ${t.notes}`),
    done: (d.tasks as any[]).filter((t) => t.completed_at).map((t) => `${t.type} ${t.notes}`),
    visits: (d.visits as any[]).map((v) => `${v.status} ${v.scheduled_at}`),
    asked: (d.approvals as any[]).map((a) => `${a.type} ${a.note} ${a.status} <${names[a.requested_by] ?? a.requested_by}>`),
  };
}
/** The same without the lines: for someone who got the lead, whose page begins where the hand-over begins. */
const held = async (id: number, who: string) => { const p = await page(id, who); return typeof p === 'number' ? p : { ...p, lines: p.lines.length > 0 }; };
const newest = async (id: number, who: string, count: number) => { const p = await page(id, who); return typeof p === 'number' ? p : p.lines.slice(0, count); };
const upcoming = async (id: number, who: string) => ((await call('GET', '/followups?view=upcoming', who)).data.tasks as any[]).filter((t) => t.lead_id === id).map((t) => `${t.type} ${t.due_at} ${t.notes}`);
/** Whose name each follow-up on the page carries. */
const owners = async (id: number, who: string) => ((await call('GET', `/leads/${id}`, who)).data.tasks as any[]).map((t) => t.owner_name);
const openTask = async (id: number, who: string) => ((await call('GET', `/leads/${id}`, who)).data.tasks as any[]).find((t) => !t.completed_at && t.type === 'Call back')?.id as number;

/** Every page bob can open that could show the lead, word for word. Only the fields that tell the time are left out. */
const CLOCK = /"(at|now|as_of|generated_at|server_time|minutes_waiting|generated|ago)":"?[^,"}]*"?/g;
async function bobs(id: number) {
  const out: Record<string, string> = {};
  for (const path of [`/leads/${id}`, '/leads', `/leads/${id}/recent-callers`, `/leads/${id}/calls`, `/leads/${id}/next-action`, `/leads/${id}/score`, `/leads/${id}/work`, `/leads/${id}/people`,
    `/inbox/${id}`, '/inbox', '/followups', '/followups?view=upcoming', '/followups?view=done', '/followups/summary', '/visits', '/approvals', '/notifications', '/queue', '/performance', '/targets', '/dashboard', '/brief']) {
    const r = await call('GET', path, 'bob');
    out[path] = `${r.status} ${JSON.stringify(r.data).replace(CLOCK, '')}`;
  }
  return out;
}

type Go = <T>(what: string, act: () => Promise<T>, opts?: { byAdmin?: boolean; sold?: boolean }) => Promise<T>;
/**
 * The same steps on a lead with one owner, a shared lead where ann is the main person, and one where she is not. Each step goes through
 * `go`: on the shared leads bob's pages are read before and after it and must not differ by a word. That holds for an admin who gives
 * the lead back too: the returning person takes the place the holder had, and bob stays the main person where he was.
 * `sold`: the booking is approved. A sale closes every other part of a shared lead (spec section 7), so bob's pages are not compared.
 */
async function twins(play: (id: number, go: Go) => Promise<unknown>) {
  const make = () => k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann, stage: 'Contacted' });
  const one = make();
  const main = make(); await k.share(main, ['ann', 'bob', 'cat']);
  const second = make(); await k.share(second, ['bob', 'ann', 'cat']);
  const out: unknown[] = [];
  for (const [id, kind] of [[one, 'one owner'], [main, 'shared, ann is the main person'], [second, 'shared, bob is the main person']] as const) {
    age(id);
    const go: Go = async (what, act, opts = {}) => {
      const watch = id !== one && !opts.sold;
      const was = watch ? await bobs(id) : {};
      const answer = await act();
      if (watch) assert.deepEqual(await bobs(id), was, `${kind}: bob's pages after "${what}"`);
      age(id);
      return answer;
    };
    out.push(await play(id, go));
  }
  assert.deepEqual(out[1], out[0], 'shared, ann is the main person');
  assert.deepEqual(out[2], out[0], 'shared, ann is not the main person');
  return { one, main, second, answer: out[0] as any };
}

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  k.db.run('DELETE FROM workflow_rules');
  await k.addUser('dee', 'telecaller', [k.p1]);
  await k.addUser('cm2', 'closing_manager', [k.p1]);
  await k.addUser('sm', 'closing_manager', [k.p1]);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.boss, k.ids.dee);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.sm, k.ids.cm2);
  for (const who of ['ann', 'boss', 'cm2', 'sm', 'dee']) for (const action of ['lead.reassign', 'reports.view', 'visit.checkin', 'unit.hold', 'unit.book']) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], action);
  names = Object.fromEntries(Object.entries(k.ids).map(([name, id]) => [id, name]));
});
after(() => k.stop());

// ---------------------------------------------------------------- 1. through several holders and back

test('given back after two holders: the owner reads what every holder did, by name, and the pending request is on her page', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'))];
    steps.push(await go('cm2 notes', () => note(id, 'cm2', 'CM2 NOTE')), await go('cm2 asks', () => discount(id, 'cm2', 'CM2 ASKS')), await go('cm2 plans', () => task(id, 'cm2', 'CM2 TASK', 3)));
    steps.push(await go('cm2 hands to sm', () => hand(id, 'cm2', 'sm')));
    const between = { ann: await held(id, 'ann'), cm2: await page(id, 'cm2'), sm: await held(id, 'sm') };
    steps.push(await go('sm notes', () => note(id, 'sm', 'SM NOTE')));
    steps.push(await go('the admin gives it back', () => assign(id, 'admin', 'ann'), { byAdmin: true }));
    return { steps, between, ann: await page(id, 'ann'), cm2: await page(id, 'cm2'), sm: await page(id, 'sm') };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [200, 200, 201, 201, 200, 200, 200]);
  // Whoever passed it on in between no longer has the lead, as on any other lead; its pre-sales reads the new holder.
  assert.deepEqual([a.between.cm2, a.between.ann.owner, a.between.sm.owner, a.between.sm.pre], [404, 'sm', 'sm', 'ann']);
  assert.deepEqual(a.between.sm.asked, ['discount CM2 ASKS pending <cm2>'], 'the request of whoever had it before is on the new holder\'s page');
  assert.deepEqual([a.ann.owner, a.cm2, a.sm], ['ann', 404, 404]);
  for (const line of ['Note added | CM2 NOTE <cm2>', 'Discount approval requested | CM2 ASKS <cm2>', 'Follow-up set: Call back | CM2 TASK <cm2>', 'Assigned to sm | please take over <cm2>', 'Note added | SM NOTE <sm>']) {
    assert.ok(a.ann.lines.includes(line), line);
  }
  assert.ok(!a.ann.lines.some((l: string) => l.includes('<Office>')), 'a word that only a shared lead has');
  assert.deepEqual(a.ann.asked, ['discount CM2 ASKS pending <cm2>']);
  assert.equal(a.ann.open.length, 1);
  for (const id of [t.main, t.second]) {
    // The follow-up a holder set is hers now: whoever set it is off the lead, and somebody has to be reminded of it.
    assert.deepEqual([await upcoming(id, 'ann'), await owners(id, 'ann')], [[`Call back ${at(3)} CM2 TASK`], ['ann']]);
    assert.deepEqual(['ann', 'cm2', 'sm', 'bob'].map((who) => k.part(id, who).status), ['active', 'removed', 'removed', 'active']);
    // She took the place the last holder had: the main person where she was it before, and bob stays it where he was.
    assert.equal(k.raw(id).owner_id, id === t.main ? k.ids.ann : k.ids.bob);
  }
});

test('given back by her manager after he and a second holder had it: his note and his line come back too', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann hands to boss', () => hand(id, 'ann', 'boss')), await go('boss notes', () => note(id, 'boss', 'BOSS NOTE')), await go('boss hands to cm2', () => hand(id, 'boss', 'cm2'))];
    const between = { ann: await held(id, 'ann'), cm2: await held(id, 'cm2') };
    steps.push(await go('cm2 notes', () => note(id, 'cm2', 'CM2 NOTE')), await go('boss gives it back', () => assign(id, 'boss', 'ann')));
    return { steps, between, ann: await page(id, 'ann'), boss: await page(id, 'boss'), cm2: await page(id, 'cm2') };
  });
  assert.deepEqual(t.answer.steps, [200, 200, 200, 200, 200]);
  assert.deepEqual([t.answer.between.ann.owner, t.answer.between.ann.pre, t.answer.between.cm2.pre, t.answer.cm2], ['cm2', 'ann', 'ann', 404]);
  for (const line of ['Note added | BOSS NOTE <boss>', 'Assigned to cm2 | please take over <boss>', 'Note added | CM2 NOTE <cm2>', 'Assigned to ann | Reassigned <boss>']) assert.ok(t.answer.ann.lines.includes(line), line);
  assert.deepEqual(t.answer.boss, t.answer.ann, 'her manager reads her lead as she does');
});

test('passed on and given back to the holder before, then to her: nobody in between keeps the lead', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('sm takes it', () => assign(id, 'sm', 'sm')), await go('sm sets a follow-up', () => task(id, 'sm', 'SM TASK')),
      await go('sm gives it to cm2', () => assign(id, 'sm', 'cm2'))];
    const between = { ann: await held(id, 'ann'), cm2: await held(id, 'cm2'), sm: await held(id, 'sm') };
    steps.push(await go('the admin gives it back', () => assign(id, 'admin', 'ann'), { byAdmin: true }));
    return { steps, between, ann: await page(id, 'ann'), cm2: await page(id, 'cm2'), sm: await page(id, 'sm') };
  });
  assert.deepEqual(t.answer.steps, [200, 200, 201, 200, 200]);
  assert.deepEqual(t.answer.between.cm2.open, [`Call back ${at(1)} SM TASK`]);
  assert.deepEqual([t.answer.ann.open.length, t.answer.cm2, t.answer.sm], [1, 404, 404]);
});

test('her manager hands the lead she handed over on to someone else: whoever had it is off it, and she reads the new holder', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('boss hands it to sm', () => hand(id, 'boss', 'sm'))];
    return { steps, ann: await held(id, 'ann'), boss: await held(id, 'boss'), cm2: await page(id, 'cm2'), sm: await held(id, 'sm'), hers: await newest(id, 'ann', 3) };
  });
  assert.deepEqual([t.answer.steps, t.answer.cm2, t.answer.ann.owner, t.answer.sm.pre], [[200, 200], 404, 'sm', 'ann']);
  assert.deepEqual(t.answer.boss, t.answer.ann);
  assert.deepEqual(t.answer.hers, ['Assigned to sm | please take over <boss>', 'Stage: Contacted → Qualified |  <ann>', 'Assigned to cm2 | please take over <ann>'], 'she reads who it went to, while it is away');
});

// ---------------------------------------------------------------- 2. her own do-not-contact mark

test('after marking it do not contact she can still take the lead back, or give it to someone else', async () => {
  const back = await twins(async (id, go) => [await go('hands over', () => hand(id, 'ann', 'cm2')), await go('marks it', () => stop(id, 'ann')), await go('takes it back', () => assign(id, 'ann', 'ann')),
    await page(id, 'ann'), await page(id, 'cm2')]);
  assert.deepEqual(back.answer.slice(0, 3), [200, 200, 200]);
  assert.deepEqual([back.answer[3].owner, back.answer[3].stopped, back.answer[4]], ['ann', 1, 404]);
  for (const id of [back.main, back.second]) assert.deepEqual([k.part(id, 'ann').status, k.part(id, 'ann').do_not_contact, k.part(id, 'cm2').status], ['closed', 1, 'removed']);

  const on = await twins(async (id, go) => [await go('hands over', () => hand(id, 'ann', 'cm2')), await go('marks it', () => stop(id, 'ann')), await go('gives it to boss', () => assign(id, 'ann', 'boss')),
    await held(id, 'ann'), await page(id, 'cm2'), (await held(id, 'boss') as any).owner]);
  assert.deepEqual(on.answer.slice(0, 3), [200, 200, 200]);
  assert.deepEqual([on.answer[3].owner, on.answer[3].stopped, on.answer[4], on.answer[5]], ['boss', 1, 404, 'boss']);

  // Marked by her manager on her part, then given on by her; and marked by him and given back by him.
  const his = await twins(async (id, go) => [await go('hands over', () => hand(id, 'ann', 'cm2')), await go('boss marks it', () => stop(id, 'boss')), await go('she gives it to sm', () => assign(id, 'boss', 'boss')),
    (await held(id, 'ann') as any).owner, await page(id, 'cm2')]);
  assert.deepEqual(his.answer, [200, 200, 200, 'boss', 404]);
  const mgr = await twins(async (id, go) => [await go('hands over', () => hand(id, 'ann', 'cm2')), await go('boss marks it', () => stop(id, 'boss')), await go('boss gives it back', () => assign(id, 'boss', 'ann')),
    await page(id, 'ann'), await page(id, 'cm2')]);
  assert.deepEqual([mgr.answer.slice(0, 3), mgr.answer[3].owner, mgr.answer[4]], [[200, 200, 200], 'ann', 404]);
});

// ---------------------------------------------------------------- 3. each follow-up once

test('a manager who gets his own telecaller\'s lead sees each follow-up once, and finishing it finishes it for both', async () => {
  const t = await twins(async (id, go) => {
    await go('ann plans', () => task(id, 'ann', 'once'));
    await go('ann hands to boss', () => hand(id, 'ann', 'boss'));
    const first = { boss: await held(id, 'boss'), ann: await held(id, 'ann'), list: [await upcoming(id, 'boss'), await upcoming(id, 'ann')], names: [await owners(id, 'boss'), await owners(id, 'ann')] };
    const done = await go('boss finishes it', async () => does('POST', `/tasks/${await openTask(id, 'boss')}/complete`, 'boss'));
    return { first, done, boss: await held(id, 'boss'), ann: await held(id, 'ann'), list: [await upcoming(id, 'boss'), await upcoming(id, 'ann')] };
  });
  const a = t.answer;
  assert.deepEqual([a.first.boss.open, a.first.ann.open, a.first.list, a.first.names], [[`Call back ${at(1)} once`], [`Call back ${at(1)} once`], [[`Call back ${at(1)} once`], [`Call back ${at(1)} once`]], [['ann'], ['ann']]]);
  assert.deepEqual([a.done, a.boss.open, a.ann.open, a.boss.done, a.ann.done, a.list], [200, [], [], ['Call back once'], ['Call back once'], [[], []]]);
  for (const id of [t.main, t.second]) assert.equal(k.db.all('SELECT id FROM tasks WHERE lead_id = ?', id).length, 1, 'nothing was copied');
});

test('a follow-up moved or finished on either side while the lead is away is there once when it comes back', async () => {
  const moved = await twins(async (id, go) => {
    await go('ann plans', () => task(id, 'ann', 'mine'));
    await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'));
    const his = await held(id, 'cm2');
    const later = await go('cm2 moves it', async () => does('POST', `/tasks/${await openTask(id, 'cm2')}/snooze`, 'cm2', { due_at: at(4) }));
    const away = [await held(id, 'ann'), await held(id, 'cm2')];
    await go('cm2 plans too', () => task(id, 'cm2', 'his'));
    // The one due first is his. She reads it on the lead she handed over, and can finish it, as on any other lead.
    await go('ann finishes the first one', async () => does('POST', `/tasks/${await openTask(id, 'ann')}/complete`, 'ann'));
    await go('the admin gives it back', () => assign(id, 'admin', 'ann'), { byAdmin: true });
    return { his: his === 404 ? his : (his as any).open, later, away: away.map((p: any) => p.open), ann: await held(id, 'ann') };
  });
  const a = moved.answer;
  assert.deepEqual([a.his, a.later, a.away], [[`Call back ${at(1)} mine`], 200, [[`Call back ${at(4)} mine`], [`Call back ${at(4)} mine`]]]);
  assert.deepEqual([a.ann.open, a.ann.done], [[`Call back ${at(4)} mine`], ['Call back his']]);
  for (const id of [moved.main, moved.second]) assert.equal(k.db.all('SELECT id FROM tasks WHERE lead_id = ?', id).length, 2, 'nothing was copied');
});

// ---------------------------------------------------------------- 4. what is added after the hand-off reaches who has the lead

test('a visit or follow-up added by the telecaller or her manager after the hand-off is on the lead of who has it', async () => {
  const hers = await twins(async (id, go) => {
    const steps = [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('ann books a visit', () => visit(id, 'ann')), await go('ann notes', () => note(id, 'ann', 'after the hand-off'))];
    return { steps, ann: await held(id, 'ann'), cm2: await held(id, 'cm2'), his: await newest(id, 'cm2', 3), list: await upcoming(id, 'cm2'), visits: ((await call('GET', '/visits', 'cm2')).data.visits as any[]).filter((v) => v.lead_id === id).map((v) => [v.status, v.host_name, v.booked_by]) };
  });
  assert.deepEqual(hers.answer.steps, [200, 201, 200]);
  assert.deepEqual([hers.answer.cm2.stage, hers.answer.cm2.visits.length, hers.answer.cm2.open, hers.answer.visits], ['Site Visit Scheduled', 1, [`Site Visit ${at(2)} `], [['Scheduled', 'cm2', 'ann']]]);
  assert.deepEqual(hers.answer.cm2, hers.answer.ann, 'the two read one lead');
  assert.deepEqual(hers.answer.his.slice(0, 1), ['Note added | after the hand-off <ann>']);
  for (const id of [hers.main, hers.second]) {
    const v = k.db.get('SELECT id, host_id FROM site_visits WHERE lead_id = ?', id);
    assert.deepEqual([v.host_id, k.db.all(`SELECT kind, user_id FROM lead_work_owner WHERE ref_id = ? AND kind IN ('visit','visit_from') ORDER BY kind`, v.id).map((w: any) => [w.kind, w.user_id])],
      [k.ids.cm2, [['visit', k.ids.cm2], ['visit_from', k.ids.ann]]]);
  }

  const his = await twins(async (id, go) => {
    const steps = [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('boss plans', () => task(id, 'boss', 'from her manager')), await go('boss books a visit', () => visit(id, 'boss'))];
    return { steps, ann: await held(id, 'ann'), cm2: await held(id, 'cm2'), boss: await held(id, 'boss'), lists: [await upcoming(id, 'ann'), await upcoming(id, 'cm2')], names: await owners(id, 'ann') };
  });
  assert.deepEqual(his.answer.steps, [200, 201, 201]);
  assert.deepEqual([his.answer.cm2.open, his.answer.names], [[`Call back ${at(1)} from her manager`, `Site Visit ${at(2)} `], ['cm2', 'cm2']]);
  assert.deepEqual([his.answer.ann, his.answer.boss], [his.answer.cm2, his.answer.cm2]);
  assert.deepEqual(his.answer.lists[0], [], 'a follow-up set after the hand-off is not in her own list, as on any other lead');
});

test('handed to someone who had a part of their own all along: nothing reaches that part, and the admins hear of the visit', async () => {
  const id = await k.shared(['ann', 'bob', 'cm']);
  await note(id, 'cm', 'my own customer');
  assert.equal(await hand(id, 'ann', 'cm'), 200);
  const [was, told] = [await page(id, 'cm'), k.notes('admin').length];
  assert.deepEqual([await visit(id, 'ann'), await task(id, 'ann', 'still mine'), await note(id, 'ann', 'still mine')], [201, 201, 200]);
  assert.deepEqual(await page(id, 'cm'), was, 'his own part reads as before');
  assert.deepEqual(k.notes('admin').slice(told).map((x) => x.title), ['Site visit needs a person']);
  const mine = await page(id, 'ann') as any;
  assert.deepEqual([mine.owner, mine.visits.length, mine.open.length], ['cm', 1, 2]);
});

test('a visit done while the lead is away counts for its pre-sales, as on any other lead', async () => {
  const { goalActuals } = await import('../server/services/targets.ts');
  const done = (who: string) => goalActuals({ id: k.ids[who], role: 'telecaller', project_ids: [k.p1] }).visits ?? -1;
  const t = await twins(async (id, go) => {
    const was = [done('ann'), done('dee')];
    await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'));
    await go('cm2 books a visit', () => visit(id, 'cm2', 0.01));
    const v = k.db.get('SELECT id, otp FROM site_visits WHERE lead_id = ?', id);
    const checked = await go('cm2 checks the customer in', () => does('POST', `/visits/${v.id}/checkin`, 'cm2', { otp: v.otp }));
    return { checked, counted: [done('ann') - was[0], done('dee') - was[1]] };
  });
  assert.deepEqual(t.answer, { checked: 200, counted: [1, 0] });
});

// ---------------------------------------------------------------- 5. the order of the lines

test('after a hand-off the lines come in the same order as on any other lead, for both, also after it is given back', async () => {
  const t = await twins(async (id, go) => {
    const handed = await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'));
    const first = [await newest(id, 'ann', 2), await newest(id, 'cm2', 2), await newest(id, 'boss', 2)];
    const back = await go('cm2 is told to give it back', () => assign(id, 'admin', 'ann'), { byAdmin: true });
    return { handed, first, back, ann: await page(id, 'ann'), boss: await page(id, 'boss') };
  });
  const lines = ['Stage: Contacted → Qualified |  <ann>', 'Assigned to cm2 | please take over <ann>'];
  assert.deepEqual(t.answer.first, [lines, lines, lines]);
  assert.deepEqual(t.answer.ann.lines.slice(0, 3), ['Assigned to ann | Reassigned <Administrator>', ...lines]);
  assert.deepEqual(t.answer.boss, t.answer.ann);
  for (const id of [t.main, t.second]) assert.deepEqual([k.part(id, 'ann').stage, k.part(id, 'cm2').stage], ['Qualified', 'Qualified']);
});

test('a stage set by either while the lead is away is the stage of the lead for both', async () => {
  const t = await twins(async (id, go) => {
    await go('boss takes it', () => assign(id, 'boss', 'boss'));
    await go('boss hands to cm2', () => hand(id, 'boss', 'cm2'));
    const first = [await held(id, 'ann'), await held(id, 'boss'), await held(id, 'cm2')].map((p: any) => [p.owner, p.pre, p.stage]);
    await go('cm2 moves it on', () => does('POST', `/leads/${id}/stage`, 'cm2', { stage: 'Working Deal' }));
    return { first, then: [await held(id, 'ann'), await held(id, 'cm2')].map((p: any) => p.stage), line: await newest(id, 'ann', 1) };
  });
  assert.deepEqual(t.answer.first, [['cm2', 'ann', 'Qualified'], ['cm2', 'ann', 'Qualified'], ['cm2', 'ann', 'Qualified']]);
  assert.deepEqual([t.answer.then, t.answer.line], [['Working Deal', 'Working Deal'], ['Stage: Qualified → Working Deal |  <cm2>']]);
});

// ---------------------------------------------------------------- 6. one part going on: the deal, the flat, the visit, the edits

const newFlat = () => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'H', 1, ?, 90)`, k.p1, `H${flats += 1}`).id as number;
const hold = (id: number, who: string, unit: number) => does('POST', `/units/${unit}/hold`, who, { lead_id: id });
const ask = (id: number, who: string, type: 'booking' | 'discount', unit: number) =>
  does('POST', '/approvals', who, { type, lead_id: id, unit_id: unit, amount_lakhs: 80, discount_percent: type === 'discount' ? 5 : 0, note: `${who} asks` });
const approve = (id: number) => does('POST', `/approvals/${k.db.get('SELECT id FROM approvals WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id}/review`, 'admin', { approve: true });
const moveVisit = (id: number, who: string, days: number) =>
  does('POST', `/visits/${k.db.get('SELECT id FROM site_visits WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id}/reschedule`, who, { scheduled_at: at(days) });
const endVisit = (id: number, who: string, status: string) =>
  does('POST', `/visits/${k.db.get('SELECT id FROM site_visits WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id}/complete`, who, { status });
const setStage = (id: number, who: string, stage: string) => does('POST', `/leads/${id}/stage`, who, { stage, ...(stage === 'Lost' ? { lost_reason: 'Budget' } : {}) });
const cancelBooking = (id: number, who: string) =>
  does('POST', `/bookings/${k.db.get('SELECT id FROM bookings WHERE lead_id = ? ORDER BY id DESC LIMIT 1', id).id}/cancel`, who, { reason: 'changed their mind' });
const edit = (id: number, who: string, body: unknown) => does('PATCH', `/leads/${id}`, who, body);
const tag = (id: number, who: string, labels: string[]) => does('POST', `/leads/${id}/labels`, who, { labels });
const result = (id: number, who: string, disposition: string) => does('POST', `/leads/${id}/call`, who, { disposition, notes: `${who} called` });
/** What the lead itself says to one person: the deal, the customer's wishes, the visit and its follow-up. */
async function facts(id: number, who: string) {
  const r = await call('GET', `/leads/${id}`, who);
  if (r.status !== 200) return r.status;
  const d = r.data;
  const list = ((await call('GET', '/leads?pageSize=200', who)).data.leads as any[]).find((l) => l.id === id);
  return {
    owner: d.lead.owner_name, stage: d.lead.stage, stopped: d.lead.do_not_contact, booked: Boolean(d.booking), budget: d.lead.budget_lakhs, wants: d.lead.configuration,
    tags: JSON.stringify(d.lead.labels), last: d.lead.last_disposition, score: d.lead.score, heat: d.lead.temperature,
    open: (d.tasks as any[]).filter((t) => !t.completed_at).map((t) => `${t.type} ${t.due_at}`), visits: (d.visits as any[]).map((v) => `${v.status} ${v.scheduled_at}`),
    listed: list ? [list.stage, list.score, list.next_task_at ?? null] : null,
  };
}
const three = async (id: number, ...who: string[]) => Object.fromEntries(await Promise.all(who.map(async (w) => [w, await facts(id, w)] as const)));

test('handed over, flat held, visit booked and moved, booking asked and approved: sold for the telecaller and her manager too, and neither can undo it', async () => {
  const t = await twins(async (id, go) => {
    const flat = newFlat();
    const steps = [await go('ann holds a flat', () => hold(id, 'ann', flat)), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 books a visit', () => visit(id, 'cm2')),
      await go('cm2 moves the visit', () => moveVisit(id, 'cm2', 3)), await go('cm2 asks for the booking', () => ask(id, 'cm2', 'booking', flat))];
    const asked = await three(id, 'ann', 'boss', 'cm2');
    steps.push(await go('the admin approves', () => approve(id), { sold: true }));
    const sold = await three(id, 'ann', 'boss', 'cm2');
    const pages = { ann: await page(id, 'ann'), boss: await page(id, 'boss'), cm2: await held(id, 'cm2') };
    const tries = [await go('ann sets a stage', () => setStage(id, 'ann', 'Contacted')), await go('boss marks it lost', () => setStage(id, 'boss', 'Lost')), await go('cm2 sets a stage', () => setStage(id, 'cm2', 'Working Deal')),
      await go('ann cancels the booking', () => cancelBooking(id, 'ann')), await go('boss cancels the booking', () => cancelBooking(id, 'boss'))];
    const still = await three(id, 'ann', 'boss', 'cm2');
    const undone = await go('the admin cancels the booking', () => cancelBooking(id, 'admin'));
    return { steps, asked, sold, pages, tries, still, undone, after: await three(id, 'ann', 'boss', 'cm2'), lines: await newest(id, 'ann', 2) };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [200, 200, 201, 200, 201, 200]);
  for (const who of ['ann', 'boss', 'cm2']) {
    assert.deepEqual([a.asked[who].visits, a.asked[who].open], [[`Scheduled ${at(3)}`], [`Site Visit ${at(3)}`]], `${who}: the follow-up moved with the visit`);
    assert.deepEqual([a.sold[who].owner, a.sold[who].stage, a.sold[who].booked, a.sold[who].stopped, a.sold[who].listed[0]], ['cm2', 'Booked', true, 0, 'Booked'], `${who} reads the sale`);
    assert.deepEqual(a.still[who], a.sold[who], `${who}: nothing changed`);
    assert.deepEqual([a.after[who].stage, a.after[who].booked], ['Working Deal', false]);
  }
  assert.deepEqual([a.sold.ann, a.sold.boss], [a.sold.cm2, a.sold.cm2], 'the three read one lead');
  assert.deepEqual(a.pages.boss, a.pages.ann);
  for (const line of ['Booking approved |  <Administrator>', 'Stage: Site Visit Scheduled → Booked | ₹80 Lakhs <Administrator>', 'Booking approval requested | cm2 asks <cm2>', 'Site visit scheduled']) {
    assert.ok(a.pages.ann.lines.some((l: string) => l.startsWith(line)), line);
  }
  const no = '403 Only an admin or site head can change a booked lead.';
  assert.deepEqual(a.tries.slice(0, 3), [no, no, no]);
  assert.ok(a.tries.slice(3).every((x: unknown) => String(x).startsWith('403')), JSON.stringify(a.tries));
  assert.deepEqual([a.undone, a.lines], [200, ['Booking cancelled | changed their mind <Administrator>', 'Stage: Booked → Working Deal |  <Administrator>']]);
  for (const id of [t.main, t.second]) {
    assert.deepEqual(['ann', 'cm2', 'bob'].map((who) => [k.part(id, who).status, k.part(id, who).closed_reason, k.part(id, who).stage]),
      [['closed', 'handed_over', 'Working Deal'], ['active', '', 'Working Deal'], ['closed', 'booked', 'Not Contacted']]);
    assert.equal(k.raw(id).owner_id, k.ids.cm2, 'the sale is credited to who has the lead');
  }
});

test('a visit booked before the hand-off: its follow-up moves with it, whoever moves it and wherever the lead goes', async () => {
  const t = await twins(async (id, go) => {
    const seen: unknown[] = [];
    const read = async (...who: string[]) => { const f = await three(id, ...who); seen.push(Object.fromEntries(who.map((w) => [w, typeof f[w] === 'number' ? f[w] : [f[w]!.visits, f[w]!.open, f[w]!.listed![2]]]))); };
    const steps = [await go('ann books a visit', () => visit(id, 'ann', 2)), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 moves it', () => moveVisit(id, 'cm2', 3))];
    await read('ann', 'cm2', 'boss');
    steps.push(await go('ann moves it', () => moveVisit(id, 'ann', 4)));
    await read('ann', 'cm2');
    steps.push(await go('cm2 hands to sm', () => hand(id, 'cm2', 'sm')), await go('sm moves it', () => moveVisit(id, 'sm', 5)));
    await read('ann', 'sm');
    steps.push(await go('the admin gives it back', () => assign(id, 'admin', 'ann')), await go('ann moves it again', () => moveVisit(id, 'ann', 6)));
    await read('ann', 'boss');
    return { steps, seen, list: await upcoming(id, 'ann') };
  });
  assert.deepEqual(t.answer.steps, [201, 200, 200, 200, 200, 200, 200, 200]);
  const both = (days: number) => [[`Scheduled ${at(days)}`], [`Site Visit ${at(days)}`], at(days)];
  assert.deepEqual(t.answer.seen, [{ ann: both(3), cm2: both(3), boss: both(3) }, { ann: both(4), cm2: both(4) }, { ann: both(5), sm: both(5) }, { ann: both(6), boss: both(6) }]);
  assert.deepEqual(t.answer.list, [`Site Visit ${at(6)} `]);
  for (const id of [t.main, t.second]) assert.equal(k.db.all(`SELECT id FROM tasks WHERE lead_id = ? AND type = 'Site Visit'`, id).length, 1, 'one follow-up, never a copy');
});

test('a flat held for the customer is held for the lead: for who gets it, and for who gets it back', async () => {
  const flats = new Map<number, number>();
  const forward = await twins(async (id, go) => {
    const flat = newFlat(); flats.set(id, flat);
    return [await go('ann holds', () => hold(id, 'ann', flat)), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 asks for a discount', () => ask(id, 'cm2', 'discount', flat)),
      await go('cm2 asks to book it', () => ask(id, 'cm2', 'booking', flat)), (await newest(id, 'cm2', 20) as string[]).filter((l) => l.startsWith('Unit held'))];
  });
  assert.deepEqual(forward.answer, [200, 200, 201, 201, ['Unit held for 24 hours |  <ann>']]);
  // Someone who works the same customer on a part of their own still reads the flat as held for another lead.
  for (const id of [forward.main, forward.second]) assert.equal(await ask(id, 'bob', 'discount', flats.get(id)!), '409 This unit is on hold for another lead.');

  const back = await twins(async (id, go) => [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 holds', async () => hold(id, 'cm2', (flats.set(id, newFlat()), flats.get(id)!))),
    await go('the admin gives it back', () => assign(id, 'admin', 'ann')), await go('ann asks to book it', () => ask(id, 'ann', 'booking', flats.get(id)!))]);
  assert.deepEqual(back.answer, [200, 200, 200, 201]);

  const asked = await twins(async (id, go) => {
    const steps = [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 holds', async () => hold(id, 'cm2', (flats.set(id, newFlat()), flats.get(id)!))),
      await go('cm2 asks to book it', () => ask(id, 'cm2', 'booking', flats.get(id)!)), await go('the admin gives it back', () => assign(id, 'admin', 'ann')), await go('the admin approves', () => approve(id), { sold: true })];
    return { steps, ann: await facts(id, 'ann'), cm2: await facts(id, 'cm2') };
  });
  assert.deepEqual([asked.answer.steps, asked.answer.ann.owner, asked.answer.ann.stage, asked.answer.ann.booked, asked.answer.cm2], [[200, 200, 201, 200, 200], 'ann', 'Booked', true, 404]);
});

test('a booking asked for before the hand-off, or by the telecaller after it, is booked for who has the lead', async () => {
  for (const when of ['before', 'after'] as const) {
    const t = await twins(async (id, go) => {
      const flat = newFlat();
      const steps = when === 'before' ? [await go('boss asks for ann', () => ask(id, 'boss', 'booking', flat)), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2'))]
        : [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('ann asks', () => ask(id, 'ann', 'booking', flat))];
      steps.push(await go('the admin approves', () => approve(id), { sold: true }));
      return { steps, read: await three(id, 'ann', 'boss', 'cm2') };
    });
    assert.deepEqual(t.answer.steps, when === 'before' ? [201, 200, 200] : [200, 201, 200], when);
    for (const who of ['ann', 'boss', 'cm2']) assert.deepEqual([t.answer.read[who].owner, t.answer.read[who].stage, t.answer.read[who].booked, t.answer.read[who].stopped], ['cm2', 'Booked', true, 0], `${when}: ${who}`);
    for (const id of [t.main, t.second]) {
      const booking = k.db.get('SELECT id FROM bookings WHERE lead_id = ?', id).id;
      assert.deepEqual([k.raw(id).owner_id, k.db.get(`SELECT user_id FROM lead_work_owner WHERE kind = 'booking' AND ref_id = ?`, booking).user_id, k.part(id, 'ann').status, k.part(id, 'cm2').status],
        [k.ids.cm2, k.ids.cm2, 'closed', 'active'], `${when}: the sale is the holder's, and nobody on the deal is closed as a colleague`);
    }
  }
});

test('what either of them corrects, tags or notes down as a call result after the hand-off is on the lead for both, and stays when it comes back', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann fills in', () => edit(id, 'ann', { budget_lakhs: 80, configuration: '2 BHK' })), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')),
      await go('ann corrects it', () => edit(id, 'ann', { budget_lakhs: 120, configuration: '3 BHK' })), await go('ann tags it', () => tag(id, 'ann', ['NRI']))];
    const hers = await three(id, 'ann', 'cm2', 'boss');
    steps.push(await go('cm2 corrects it', () => edit(id, 'cm2', { budget_lakhs: 95 })), await go('cm2 tags it', () => tag(id, 'cm2', ['NRI', 'VIP'])), await go('ann calls', () => result(id, 'ann', 'Call Back')));
    const his = await three(id, 'ann', 'cm2', 'boss');
    steps.push(await go('the admin gives it back', () => assign(id, 'admin', 'ann')), await go('ann tags it again', () => tag(id, 'ann', ['VIP'])));
    return { steps, hers, his, back: await facts(id, 'ann') };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [200, 200, 200, 200, 200, 200, 200, 200, 200]);
  const wishes = (f: any) => [f.budget, f.wants, f.tags, f.last];
  for (const who of ['ann', 'cm2', 'boss']) {
    assert.deepEqual(wishes(a.hers[who]), [120, '3 BHK', '["NRI"]', a.hers.ann.last], who);
    assert.deepEqual(wishes(a.his[who]), [95, '3 BHK', '["NRI","VIP"]', 'Call Back'], who);
    assert.deepEqual(a.his[who], a.his.ann, `${who} reads the lead as she does, score and all`);
  }
  assert.deepEqual(wishes(a.back), [95, '3 BHK', '["VIP"]', 'Call Back']);
});

test('after the hand-off she reads every line the holder adds, by name, and her score follows what happens to the visit', async () => {
  const t = await twins(async (id, go) => {
    const steps = [await go('ann books a visit', () => visit(id, 'ann')), await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 notes', () => note(id, 'cm2', 'CM2 NOTE')),
      await go('cm2 plans', () => task(id, 'cm2', 'CM2 TASK')), await go('cm2 finishes it', async () => does('POST', `/tasks/${await openTask(id, 'cm2')}/complete`, 'cm2')),
      await go('cm2 calls', () => result(id, 'cm2', 'Interested'))];
    const before = await three(id, 'ann', 'cm2');
    steps.push(await go('cm2 cancels the visit', () => endVisit(id, 'cm2', 'Cancelled')));
    return { steps, before, after: await three(id, 'ann', 'cm2'), ann: await page(id, 'ann'), boss: await page(id, 'boss') };
  });
  const a = t.answer;
  assert.deepEqual(a.steps, [201, 200, 200, 201, 200, 200, 200]);
  assert.deepEqual(a.ann.lines.slice(0, 5), ['Site visit cancelled |  <cm2>', 'Call: Interested | cm2 called <cm2>', 'Completed: Call back |  <cm2>', 'Follow-up set: Call back | CM2 TASK <cm2>', 'Note added | CM2 NOTE <cm2>']);
  assert.deepEqual(a.boss, a.ann);
  assert.deepEqual([a.before.ann, a.after.ann], [a.before.cm2, a.after.cm2], 'one lead, one score, one last result');
  assert.ok(a.after.ann.score < a.before.ann.score, 'the cancelled visit no longer counts for her either');
});

test('an admin gives a handed-over lead back: the main person stays who it was, and their chat stays theirs', async () => {
  const t = await twins(async (id, go) => [await go('ann hands to cm2', () => hand(id, 'ann', 'cm2')), await go('cm2 notes', () => note(id, 'cm2', 'mine for now')),
    await go('the admin gives it back', () => assign(id, 'admin', 'ann')), (await page(id, 'ann') as any).owner, await page(id, 'cm2')]);
  assert.deepEqual(t.answer, [200, 200, 200, 'ann', 404]);
  assert.deepEqual([k.raw(t.main).owner_id, k.raw(t.second).owner_id], [k.ids.ann, k.ids.bob], 'she is the main person only where the holder was');
  assert.deepEqual((await call('GET', `/inbox/${t.second}`, 'bob')).data.blockers, []);
});
