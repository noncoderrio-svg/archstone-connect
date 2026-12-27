// The last findings before shared leads go live. Each check does the same steps on a lead with one owner and on shared leads,
// and the answers must be the same: nobody may be able to tell that someone else works the customer.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-prelive-last');
let k: SharedKit;
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
let n = 0;
async function call(method: string, path: string, who: string, body?: unknown) {
  n += 1;
  const res = await fetch(`${k.base}/api${path}`, {
    method, headers: { 'Content-Type': 'application/json', cookie: k.cookie(who), 'X-Forwarded-For': `10.2.${Math.floor(n / 100)}.1` }, body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let data: any = text;
  try { data = JSON.parse(text); } catch { /* a file */ }
  return { status: res.status, data };
}
async function ok(method: string, path: string, who: string, body?: unknown) {
  const r = await call(method, path, who, body);
  assert.ok(r.status < 300, `${method} ${path} as ${who}: ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
}
const allow = (who: string, ...actions: string[]) => { for (const a of actions) k.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', k.ids[who], a); };
const own = (fields: Record<string, string | number | null> = {}) => k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann, stage: 'Contacted', ...fields });
const assign = async (id: number, by: string, to: string) => { const r = await call('POST', '/leads/assign', by, { lead_ids: [id], owner_id: k.ids[to], override_reason: 'because I say so' }); return [r.status, r.data.ok ?? r.data.error]; };
/** What each of these people reads of the lead: 404, or who has it, its stage, the stop mark and the newest lines. */
async function reads(id: number, ...people: string[]) {
  const out: Record<string, unknown> = {};
  for (const who of people) {
    const r = await call('GET', `/leads/${id}`, who);
    out[who] = r.status !== 200 ? r.status : [r.data.lead.owner_name, r.data.lead.presales_name, r.data.lead.stage, r.data.lead.do_not_contact, r.data.can_decide ?? null];
  }
  return out;
}
const lines = async (who: string, id: number) => ((await ok('GET', `/leads/${id}`, who)).timeline as any[]).map((t) => `${t.title} <${t.actor}>${t.body ? ` ${t.body}` : ''}`);
/** The same steps on a lead with one owner, a shared lead where ann is the main person, and one where she is not. */
async function twins(play: (id: number, kind: string) => Promise<unknown>, people = ['bob', 'cat'], make = own) {
  const one = make();
  const main = make(); await k.share(main, ['ann', ...people]);
  const second = make(); await k.share(second, [people[0], 'ann', ...people.slice(1)]);
  const out = [await play(one, 'one owner'), await play(main, 'shared, main'), await play(second, 'shared, second')];
  assert.deepEqual(out[1], out[0], 'shared, ann is the main person');
  assert.deepEqual(out[2], out[0], 'shared, ann is not the main person');
  return { one, main, second, answer: out[0] as any };
}

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  k.db.run('DELETE FROM workflow_rules');
  await k.addUser('dee', 'telecaller', [k.p1]);
  await k.addUser('sh1', 'site_head', [k.p1]);
  await k.addUser('cm2', 'closing_manager', [k.p1]);
  await k.addUser('sm', 'closing_manager', [k.p1]);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.boss, k.ids.dee);
  k.db.run('UPDATE users SET manager_id = ? WHERE id = ?', k.ids.sm, k.ids.cm2);
  for (const who of ['ann', 'boss', 'cm', 'sm']) allow(who, 'lead.reassign', 'reports.view');
  for (const who of ['boss', 'sh1']) allow(who, 'visit.checkin');
});
after(() => k.stop());

// ---------------------------------------------------------------- giving a lead back

test('a manager who took a telecaller\'s lead can give it back: she is the owner again and is told', async () => {
  const t = await twins(async (id) => {
    await ok('POST', `/leads/${id}/note`, 'ann', { body: 'mine' });
    await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(1) });
    const took = await assign(id, 'boss', 'boss');
    const then = await reads(id, 'ann', 'boss');
    const alerts = k.notes('ann').length;
    const back = await assign(id, 'boss', 'ann');
    return {
      took, then, back, now: await reads(id, 'ann', 'boss'),
      told: k.notes('ann').slice(alerts).map((x) => x.title),
      newest: [(await lines('ann', id))[0], (await lines('boss', id))[0]],
      queue: JSON.stringify(await ok('GET', '/queue', 'ann')).includes(`"id":${id},`),
      tasks: (await ok('GET', `/leads/${id}`, 'ann')).tasks.length,
      followups: (await ok('GET', '/followups?view=upcoming', 'ann')).tasks.filter((x: any) => x.lead_id === id).length,
      call: (await call('POST', `/leads/${id}/call`, 'ann', { disposition: 'Interested' })).status,
      after: await reads(id, 'ann', 'boss'),
    };
  });
  assert.deepEqual(t.answer.back, [200, true]);
  assert.deepEqual(t.answer.told, ['Lead assigned to you']);
  assert.ok((await lines('ann', t.main)).includes('Assigned to ann <boss> Reassigned'));
  for (const id of [t.main, t.second]) {
    assert.deepEqual([k.part(id, 'ann').status, k.part(id, 'ann').closed_reason, k.part(id, 'boss').status], ['active', '', 'removed']);
    assert.equal(k.part(id, 'bob').status, 'active', 'nobody else is touched');
  }
  assert.equal(k.raw(t.main).owner_id, k.ids.ann, 'she is the main person again where she was');
});

test('a hand-off can be given back by the receiver, and by an admin', async () => {
  const t = await twins(async (id) => {
    const handed = (await call('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'please take over' })).status;
    const back = await assign(id, 'boss', 'ann');
    return { handed, back, now: await reads(id, 'ann', 'boss'), newest: (await lines('ann', id))[0] };
  });
  assert.deepEqual(t.answer.back, [200, true]);
  assert.equal(k.part(t.main, 'ann').status, 'active');
  const u = await twins(async (id) => {
    const handed = (await call('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'please take over' })).status;
    const back = await assign(id, 'admin', 'ann');
    return { handed, back, now: await reads(id, 'ann', 'boss'), newest: (await lines('ann', id))[0] };
  });
  assert.deepEqual(u.answer.back, [200, true]);
  // She takes the place the holder had: the main person where she was it before the hand-off, and bob stays it where he was.
  for (const id of [u.main, u.second]) assert.deepEqual([k.part(id, 'ann').status, k.raw(id).owner_id], ['active', id === u.main ? k.ids.ann : k.ids.bob]);
});

test('taken by a manager and given to another telecaller: the first one no longer has the lead', async () => {
  const t = await twins(async (id) => [await assign(id, 'boss', 'boss'), await assign(id, 'boss', 'dee'), await reads(id, 'ann', 'boss', 'dee')]);
  assert.equal(t.answer[2].ann, 404);
  assert.equal(k.part(t.main, 'ann').status, 'removed');
  // Given on to someone who is no telecaller, the first one stays its pre-sales and reads the new holder.
  await twins(async (id) => {
    const steps = [(await call('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm2, notes: 'please take over' })).status, await assign(id, 'sm', 'sm')];
    return [steps, await reads(id, 'ann', 'sm')];
  });
});

// ---------------------------------------------------------------- targets

test('a manager keeps the target credit for a visit they booked on a team member\'s lead', async () => {
  const visits = async () => {
    const out: Record<string, number> = {};
    for (const who of ['ann', 'boss']) {
      out[`${who} brief`] = (await ok('GET', '/brief', who)).progress?.visits ?? -1;
      out[`${who} targets`] = JSON.stringify((await ok('GET', '/targets', who))).length;
    }
    return out;
  };
  const t = await twins(async (id) => {
    const was = await visits();
    const v = await ok('POST', '/visits', 'boss', { lead_id: id, project_id: k.p1, scheduled_at: at(0.01) });
    await ok('POST', `/visits/${v.id}/checkin`, 'boss', { otp: k.db.get('SELECT otp FROM site_visits WHERE id = ?', v.id).otp });
    const now = await visits();
    return [now['ann brief'] - was['ann brief'], now['boss brief'] - was['boss brief']];
  });
  assert.deepEqual(t.answer, [1, 1]);
});

// ---------------------------------------------------------------- what the telecaller reads after her manager took the lead

let flats = 0;
const unit = () => k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'L', 1, ?, 90)`, k.p1, `L${flats += 1}`).id as number;

test('after a manager takes over, the telecaller\'s page reads as on a lead with one owner, booked or not', async () => {
  allow('ann', 'unit.book');
  for (const booked of [false, true]) {
    const t = await twins(async (id) => {
      await ok('POST', `/leads/${id}/note`, 'boss', { body: 'boss says hello' });
      if (booked) {
        const ask = (await ok('POST', '/approvals', 'ann', { type: 'booking', lead_id: id, unit_id: unit(), amount_lakhs: 70 })).id;
        await ok('POST', `/approvals/${ask}/review`, 'admin', { approve: true });
      }
      const took = await assign(id, 'boss', 'boss');
      const mine = await lines('ann', id);
      return {
        took, who: await reads(id, 'ann', 'boss'),
        note: mine.filter((l) => l.includes('boss says hello')),
        moved: mine.filter((l) => l.startsWith('Protected lead moved') || l.startsWith('Assigned to')),
        bossReads: (await lines('boss', id)).filter((l) => l.startsWith('Protected lead moved') || l.startsWith('Assigned to')),
        next: (await ok('GET', `/leads/${id}/next-action`, 'ann')).action ?? null,
        canNote: (await call('POST', `/leads/${id}/note`, 'ann', { body: 'still mine to note' })).status,
      };
    });
    assert.equal(t.answer.who.ann[3], 0, 'no do not contact mark');
    assert.deepEqual(t.answer.note, ['Note added <boss> boss says hello']);
    assert.equal(t.answer.bossReads.filter((l: string) => l.startsWith('Assigned to boss')).length, 1, 'one line, not two');
    assert.ok(t.answer.moved.some((l: string) => l.startsWith('Protected lead moved by a manager <boss>')) || !t.answer.bossReads.some((l: string) => l.startsWith('Protected')));
  }
});

// ---------------------------------------------------------------- a manager or site head with no part writes on the lead

/** The same steps on a lead with one owner and on one shared with bob. */
async function pair(owner: string, play: (id: number) => Promise<unknown>) {
  const one = k.lead({ owner_id: k.ids[owner], ...(owner === 'dee' ? { presales_id: k.ids.dee } : {}) });
  const shared = k.lead({ owner_id: k.ids[owner], ...(owner === 'dee' ? { presales_id: k.ids.dee } : {}) });
  await k.share(shared, [owner, 'bob']);
  const out = [await play(one), await play(shared)];
  assert.deepEqual(out[1], out[0]);
  return out[0] as any;
}
const callers = async (who: string, id: number) => {
  const page = await ok('GET', `/leads/${id}`, who);
  const warn = await ok('GET', `/leads/${id}/recent-callers`, who);
  return { stage: page.lead.stage, flags: page.flags.callers.map((c: any) => [c.name, c.role, Boolean(c.called_at), Boolean(c.commented_at)]).sort(), warning: warn.warning, recent: warn.recent.map((r: any) => r.name) };
};

test('the owner reads the note and call of a manager and a site head, and gets the warning about other callers', async () => {
  const seen = await pair('cm2', async (id) => {
    await ok('POST', `/leads/${id}/note`, 'sm', { body: 'sm note' });
    await ok('POST', `/leads/${id}/call`, 'sm', { disposition: 'Interested', notes: 'sm call' });
    await ok('POST', `/leads/${id}/note`, 'sh1', { body: 'sh1 note' });
    const out: Record<string, unknown> = {};
    for (const who of ['cm2', 'sm', 'sh1']) out[who] = { ...(await callers(who, id)), lines: await lines(who, id) };
    out.listed = (await ok('GET', '/leads?flag=callers', 'sm')).leads.some((l: any) => l.id === id);
    return out;
  });
  assert.deepEqual(seen.cm2.flags.map((f: any) => f[0]), ['sh1', 'sm']);
  assert.equal(seen.cm2.warning, 'sm called this lead just now.');
  assert.ok(seen.cm2.lines.includes('Note added <sh1> sh1 note') && seen.cm2.lines.includes('Stage: Not Contacted → Contacted <sm>'));
  assert.equal(seen.listed, true);
  // A telecaller: the site head's note and call arrive, and the call moves the lead on.
  const tele = await pair('dee', async (id) => {
    const sent = [(await call('POST', `/leads/${id}/note`, 'sh1', { body: 'site head note' })).status, (await call('POST', `/leads/${id}/call`, 'sh1', { disposition: 'Busy', notes: 'site head call' })).status];
    return { sent, ...(await callers('dee', id)), lines: await lines('dee', id) };
  });
  assert.equal(tele.stage, 'Contacted');
  assert.ok(tele.lines.includes('Note added <sh1> site head note') && tele.lines.includes('Call: Busy <sh1> site head call'));
});

test('a colleague is still never counted or named: only lines the viewer reads count', async () => {
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/leads/${id}/note`, 'bob', { body: 'bob wrote this' });
  await ok('POST', `/leads/${id}/call`, 'bob', { disposition: 'Interested', notes: 'bob called' });
  const seen = await callers('ann', id);
  assert.deepEqual([seen.flags, seen.warning, seen.recent], [[], null, []]);
  assert.equal((await ok('GET', '/leads?flag=callers', 'ann')).leads.some((l: any) => l.id === id), false);
  // A manager with two of their people on the lead: nobody is guessed, the note stays their own.
  const two = await k.shared(['ann', 'dee']);
  await ok('POST', `/leads/${two}/note`, 'boss', { body: 'for one of you' });
  await ok('POST', `/leads/${two}/call`, 'boss', { disposition: 'Busy' });
  for (const who of ['ann', 'dee']) assert.ok(!JSON.stringify(await ok('GET', `/leads/${two}`, who)).includes('for one of you'), who);
  assert.deepEqual([k.part(two, 'ann').stage, k.part(two, 'dee').stage], ['Not Contacted', 'Not Contacted']);
});

// ---------------------------------------------------------------- someone who wrote on the lead gets a part later

test('lines someone could read stay, under the same name, when their writer gets a part', async () => {
  const everything = async (who: string, id: number) => JSON.stringify([
    await lines(who, id), ((await call('GET', `/leads/${id}/work`, who)).data.rows ?? []).map((r: any) => [r.title, r.actor, r.body]),
    (await ok('GET', `/inbox/${id}`, who)).notes.map((x: any) => [x.sender, x.body]), (await callers(who, id)).flags,
  ]);
  // Her manager wrote on the shared lead and is then added to it.
  const a = await k.shared(['ann', 'bob']);
  await ok('POST', `/leads/${a}/note`, 'boss', { body: 'do this' });
  await ok('POST', `/leads/${a}/call`, 'boss', { disposition: 'Interested', notes: 'boss call' });
  const was = await everything('ann', a);
  assert.ok(was.includes('do this') && was.includes('boss call'));
  await ok('POST', `/leads/${a}/people`, 'admin', { people: [{ user_id: k.ids.boss }] });
  assert.equal(await everything('ann', a), was);
  // A colleague wrote on it while it had one owner, and is added after the first share.
  const b = own();
  await ok('POST', `/leads/${b}/note`, 'wide', { body: 'wide was here' });
  const one = await everything('ann', b);
  assert.ok(one.includes('"Note added <wide> wide was here"'));
  await k.share(b, ['ann', 'bob']);
  assert.equal(await everything('ann', b), one, 'the first share');
  const boss = await everything('boss', b);
  await ok('POST', `/leads/${b}/people`, 'admin', { people: [{ user_id: k.ids.wide }] });
  assert.equal(await everything('ann', b), one, 'the writer is added');
  assert.equal(await everything('boss', b), boss, 'her manager reads the same too');
  // What that person writes from now on is their own.
  await ok('POST', `/leads/${b}/note`, 'wide', { body: 'wide works it now' });
  assert.equal(await everything('ann', b), one);
  // The colleague is one of the people of the first share.
  const c = own();
  await ok('POST', `/leads/${c}/note`, 'wide', { body: 'wide was here' });
  const first = await everything('ann', c);
  await k.share(c, ['ann', 'wide']);
  assert.equal(await everything('ann', c), first);
  await ok('POST', `/leads/${c}/note`, 'wide', { body: 'wide works it now' });
  assert.equal(await everything('ann', c), first);
});

// ---------------------------------------------------------------- the first share

test('the first share takes nothing from the owner\'s page: other callers, the manager\'s approval request', async () => {
  const id = own();
  await ok('POST', `/leads/${id}/note`, 'admin', { body: 'office note' });
  await ok('POST', `/leads/${id}/note`, 'boss', { body: 'Ann, offer him the 2 BHK' });
  await ok('POST', `/leads/${id}/call`, 'boss', { disposition: 'Interested', notes: 'boss called' });
  await ok('POST', `/leads/${id}/note`, 'wide', { body: 'wide note' });
  await ok('POST', `/leads/${id}/call`, 'ann', { disposition: 'Interested', notes: 'ann called' });
  await ok('POST', '/approvals', 'boss', { type: 'discount', lead_id: id, unit_id: unit(), amount_lakhs: 80, discount_percent: 5, note: 'for ann' });
  const page = async (who: string) => {
    const p = await ok('GET', `/leads/${id}`, who);
    const list = await ok('GET', '/leads?flag=callers', who);
    return {
      callers: p.flags.callers.map((c: any) => c.name).sort(), approvals: p.approvals.map((x: any) => [x.type, x.status, x.requested_by]),
      listed: list.leads.some((l: any) => l.id === id), several: list.several_callers > 0,
      asked: (await ok('GET', '/approvals', who)).approvals.filter((x: any) => x.lead_id === id).map((x: any) => [x.type, x.requested_by_name]),
    };
  };
  const was = { ann: await page('ann'), boss: await page('boss') };
  assert.deepEqual(was.ann.callers, ['Administrator', 'ann', 'boss', 'wide'].sort());
  assert.equal(was.ann.approvals.length, 1);
  await k.share(id, ['ann', 'bob']);
  assert.deepEqual({ ann: await page('ann'), boss: await page('boss') }, was);
});

// ---------------------------------------------------------------- the last six: giving back, roles, the first share, a manager outside

/** Everything bob can open about one lead, word for word. He is another caller on it: none of it may change when ann's side moves. */
async function bobReads(id: number) {
  const g = async (path: string) => { const r = await call('GET', path, 'bob'); return r.status === 200 ? r.data : r.status; };
  const about = (d: any) => { const list = Array.isArray(d) ? d : d?.leads ?? d?.tasks ?? d?.visits ?? d?.approvals; return Array.isArray(list) ? list.filter((x: any) => x.id === id || x.lead_id === id) : d; };
  return JSON.stringify({
    page: await g(`/leads/${id}`), recent: await g(`/leads/${id}/recent-callers`), work: await g(`/leads/${id}/work`), inbox: await g(`/inbox/${id}`),
    next: await g(`/leads/${id}/next-action`), row: about(await g('/leads')), callers: about(await g('/leads?flag=callers')),
    followups: about(await g('/followups?view=upcoming')), visits: about(await g('/visits')), approvals: about(await g('/approvals')),
    told: k.notes('bob'), goals: (await g('/brief')).progress ?? null,
  });
}
/** One step of ann's side. Bob reads exactly the same pages before and after it. */
async function step<T>(id: number, what: string, run: () => Promise<T>): Promise<T> {
  const was = await bobReads(id);
  const out = await run();
  assert.equal(await bobReads(id), was, `bob's pages after: ${what}`);
  return out;
}
const who = (userId: number | null) => Object.keys(k.ids).find((name) => k.ids[name] === userId) ?? userId;
/**
 * A person's whole page of the lead. Lines are sorted: the order of two lines of the same second is not what is compared here, and
 * the code of a visit is different on every lead. Follow-ups are listed without their person: one the holder set while they had the lead
 * stays the holder's on a lead with one owner, and is the owner's after a shared lead came back (the holder is off that lead).
 */
async function whole(person: string, id: number) {
  const r = await call('GET', `/leads/${id}`, person);
  if (r.status !== 200) return r.status;
  const p = r.data;
  return {
    lead: [p.lead.owner_name, p.lead.presales_name, p.lead.stage, p.lead.do_not_contact],
    lines: (p.timeline as any[]).map((t) => `${t.title} <${t.actor}>${t.body ? ` ${t.body}` : ''}`.replace(/site office: \d+/, 'site office: CODE')).sort(),
    approvals: (p.approvals as any[]).map((a) => `${a.type} ${a.note} ${a.status} by ${who(a.requested_by)}`).sort(),
    open: (p.tasks as any[]).filter((t) => !t.completed_at).map((t) => `${t.type} ${t.due_at} ${t.notes}`.trim()).sort(),
    done: (p.tasks as any[]).filter((t) => t.completed_at).map((t) => `${t.type} ${t.notes}`).sort(),
    visits: (p.visits as any[]).map((v) => `${v.status} ${v.scheduled_at}`).sort(),
    callers: (p.flags.callers as any[]).map((c) => `${c.name}/${c.role}/${c.is_owner}`).sort(),
    asked: (await ok('GET', '/approvals', person)).approvals.filter((x: any) => x.lead_id === id).map((x: any) => `${x.note} by ${x.requested_by_name}`).sort(),
  };
}
/** Site visits this month for each person, twice: on their day page, and against their monthly target. */
const visitGoal = async (...people: string[]) => {
  const { goalActuals } = await import('../server/services/targets.ts');
  const out: number[] = [];
  for (const p of people) out.push((await ok('GET', '/brief', p)).progress?.visits ?? -1);
  for (const p of people) out.push(goalActuals({ id: k.ids[p], role: k.db.get('SELECT role FROM users WHERE id = ?', k.ids[p]).role, project_ids: [k.p1] }).visits ?? -1);
  return out;
};
const gained = (now: number[], was: number[]) => now.map((n, i) => n - was[i]);
const taskOf = async (person: string, id: number, notes: string) => (await ok('GET', `/leads/${id}`, person)).tasks.find((t: any) => t.notes === notes && !t.completed_at).id as number;
const checkIn = (visitId: number, by: string) => call('POST', `/visits/${visitId}/checkin`, by, { otp: k.db.get('SELECT otp FROM site_visits WHERE id = ?', visitId).otp });
/** How the lead leaves ann: she hands it off, or her manager takes it. Then who gives it back. */
const WAYS = [
  { name: 'handed to her manager', holder: 'boss', leave: (id: number) => call('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'please take over' }), back: 'boss' },
  { name: 'taken by her manager', holder: 'boss', leave: (id: number) => call('POST', '/leads/assign', 'boss', { lead_ids: [id], owner_id: k.ids.boss, override_reason: 'because I say so' }), back: 'boss' },
  { name: 'handed outside the team, given back by her manager', holder: 'cm2', leave: (id: number) => call('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.cm2, notes: 'please take over' }), back: 'boss' },
];

test('given back: the owner reads what the holder noted, called and asked, each follow-up once, and keeps the credit for her visit', async () => {
  allow('cm2', 'visit.checkin');
  const [d1, d2, when] = [at(1), at(2), at(0.01)];
  for (const way of WAYS) {
    const t = await twins(async (id) => {
      const goal = await visitGoal('ann', way.holder);
      await step(id, 'ann works', async () => {
        await ok('POST', `/leads/${id}/note`, 'ann', { body: 'mine' });
        for (const notes of ['moved by the holder', 'finished by the holder', 'moved by ann', 'finished by ann', 'left alone']) await ok('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: d1, notes });
      });
      const visit = await step(id, 'ann books a visit', async () => (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: when })).id as number);
      const left = await step(id, way.name, async () => (await way.leave(id)).status);
      const held = await step(id, 'the holder works', async () => [
        (await call('POST', `/leads/${id}/note`, way.holder, { body: 'HOLDER NOTE wants 2 BHK' })).status,
        (await call('POST', `/leads/${id}/call`, way.holder, { disposition: 'Interested', notes: 'HOLDER CALL agreed 80L' })).status,
        (await call('POST', '/approvals', way.holder, { type: 'discount', lead_id: id, unit_id: unit(), amount_lakhs: 80, discount_percent: 5, note: 'HOLDER ASKS' })).status,
        (await call('POST', `/tasks/${await taskOf(way.holder, id, 'moved by the holder')}/snooze`, way.holder, { due_at: d2 })).status,
        (await call('POST', `/tasks/${await taskOf(way.holder, id, 'finished by the holder')}/complete`, way.holder)).status,
        (await call('POST', `/leads/${id}/tasks`, way.holder, { type: 'Call back', due_at: d2, notes: 'set by the holder' })).status,
        (await checkIn(visit, way.holder)).status,
      ]);
      const hers = await step(id, 'ann moves and finishes her follow-ups meanwhile', async () => [
        (await call('POST', `/tasks/${await taskOf('ann', id, 'moved by ann')}/snooze`, 'ann', { due_at: d2 })).status,
        (await call('POST', `/tasks/${await taskOf('ann', id, 'finished by ann')}/complete`, 'ann')).status,
      ]);
      const alerts = k.notes('ann').length;
      const back = await step(id, 'given back', () => assign(id, way.back, 'ann'));
      const now = await visitGoal('ann', way.holder);
      return {
        left, held, hers, back, ann: await whole('ann', id), holder: await reads(id, way.holder), told: k.notes('ann').slice(alerts).map((x) => x.title),
        credit: gained(now, goal),
        upcoming: (await ok('GET', '/followups?view=upcoming', 'ann')).tasks.filter((x: any) => x.lead_id === id && x.type === 'Call back' && x.notes !== 'set by the holder').map((x: any) => `${x.notes} ${x.due_at}`).sort(),
      };
    });
    const a = t.answer;
    assert.deepEqual([a.left, a.back, a.told], [200, [200, true], ['Lead assigned to you']], way.name);
    assert.deepEqual(a.ann.lead.slice(0, 2), ['ann', 'ann'], way.name);
    for (const line of [`Note added <${way.holder}> HOLDER NOTE wants 2 BHK`, `Call: Interested <${way.holder}> HOLDER CALL agreed 80L`, `Discount approval requested <${way.holder}> HOLDER ASKS`]) assert.ok(a.ann.lines.includes(line), `${way.name}: ${line}`);
    assert.deepEqual(a.ann.approvals, [`discount HOLDER ASKS pending by ${way.holder}`], way.name);
    const followUps = [`Call back ${d1} left alone`, `Call back ${d2} moved by ann`, `Call back ${d2} moved by the holder`, `Call back ${d2} set by the holder`];
    assert.deepEqual(a.ann.open.filter((x: string) => x.startsWith('Call back')), followUps, `${way.name}: each follow-up once, at its newest time`);
    assert.deepEqual(a.upcoming, [`left alone ${d1}`, `moved by ann ${d2}`, `moved by the holder ${d2}`], way.name);
    assert.deepEqual(a.ann.done.filter((x: string) => x.startsWith('Call back')), ['Call back finished by ann', 'Call back finished by the holder'], way.name);
    assert.deepEqual(a.ann.visits, [`Checked In ${when}`], way.name);
    assert.deepEqual(a.credit, [1, 0, 1, 0], `${way.name}: the visit counts for the telecaller who booked it`);
    for (const id of [t.main, t.second]) {
      assert.deepEqual([k.part(id, 'ann').status, k.part(id, way.holder).status, k.part(id, 'bob').status], ['active', 'removed', 'active'], way.name);
      assert.equal(k.db.all('SELECT id FROM tasks WHERE lead_id = ? AND type = ?', id, 'Call back').length, 6, 'no copy is left behind');
      assert.equal(k.db.get('SELECT owner_id FROM tasks WHERE lead_id = ? AND notes = ?', id, 'set by the holder').owner_id, k.ids.ann, 'what the holder planned is hers to do now');
    }
  }
});

test('given back: a visit the holder booked is on the owner\'s lead, and counts for both as on any other lead', async () => {
  const when = at(0.01);
  allow('ann', 'visit.checkin');
  const t = await twins(async (id) => {
    const goal = await visitGoal('ann', 'boss');
    await step(id, 'handed over', () => ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'please take over' }));
    const visit = await step(id, 'the holder books a visit', async () => (await ok('POST', '/visits', 'boss', { lead_id: id, project_id: k.p1, scheduled_at: when })).id as number);
    const back = await step(id, 'given back', () => assign(id, 'boss', 'ann'));
    const checked = await step(id, 'ann checks the customer in', async () => (await checkIn(visit, 'ann')).status);
    const now = await visitGoal('ann', 'boss');
    return { back, checked, credit: gained(now, goal), ann: await whole('ann', id) };
  });
  // Her day page counts visits she hosts or booked; her target also counts the visit on her lead, and her manager booked it.
  assert.deepEqual([t.answer.back, t.answer.checked, t.answer.credit, t.answer.ann.visits], [[200, true], 200, [0, 1, 1, 1], [`Checked In ${when}`]]);
  // Her own visit, checked in after the lead came back: hers alone.
  const u = await twins(async (id) => {
    const goal = await visitGoal('ann', 'boss');
    const visit = (await ok('POST', '/visits', 'ann', { lead_id: id, project_id: k.p1, scheduled_at: when })).id as number;
    const moves = [await step(id, 'taken', () => assign(id, 'boss', 'boss')), await step(id, 'given back', () => assign(id, 'boss', 'ann'))];
    const checked = await step(id, 'ann checks the customer in', async () => (await checkIn(visit, 'ann')).status);
    const now = await visitGoal('ann', 'boss');
    return { moves, checked, credit: gained(now, goal), ann: await whole('ann', id) };
  });
  assert.deepEqual([u.answer.checked, u.answer.credit], [200, [1, 0, 1, 0]]);
});

test('flags.callers keeps the role of the new owner after a hand-off or a take-over, and of the owner for a site head', async () => {
  for (const way of WAYS.slice(0, 2)) {
    const t = await twins(async (id) => {
      await ok('POST', `/leads/${id}/note`, 'ann', { body: 'ann note' });
      await ok('POST', `/leads/${id}/call`, 'ann', { disposition: 'Interested', notes: 'ann called' });
      await ok('POST', `/leads/${id}/call`, 'boss', { disposition: 'Busy', notes: 'boss called' });
      await ok('POST', `/leads/${id}/note`, 'sh1', { body: 'sh1 note' });
      const before = { ann: await callers('ann', id), boss: await callers('boss', id), sh1: await callers('sh1', id) };
      await step(id, way.name, () => way.leave(id));
      const row = (await ok('GET', '/leads?flag=callers', 'ann')).leads.find((l: any) => l.id === id);
      return { before, ann: await callers('ann', id), sh1: await callers('sh1', id), row: row?.flags.callers.map((c: any) => [c.name, c.role, c.is_owner]).sort(), header: (await reads(id, 'ann')).ann };
    });
    const a = t.answer;
    assert.equal(a.header[0], 'boss', way.name);
    assert.deepEqual(a.ann.flags.find((f: any) => f[0] === 'boss')?.[1], 'owner', `${way.name}: the page names boss as the owner, and so does the tag`);
    assert.deepEqual(a.row.find((c: any) => c[0] === 'boss'), ['boss', 'owner', true], way.name);
    assert.deepEqual(a.before.sh1.flags.find((f: any) => f[0] === 'ann')?.[1], 'owner', `${way.name}: a site head reads the owner as the owner`);
  }
  // A site head reads by project: the first share changes no role on their page, and nor does one of their own people getting a part.
  const tags = async (person: string, id: number) => JSON.stringify([(await callers(person, id)).flags, (await ok('GET', `/leads/${id}/recent-callers`, person)).recent.map((r: any) => [r.name, r.role])]);
  const id = own();
  for (const person of ['ann', 'dee']) await ok('POST', `/leads/${id}/call`, person === 'ann' ? 'ann' : 'boss', { disposition: 'Interested', notes: `${person} side called` });
  await ok('POST', `/leads/${id}/note`, 'sh1', { body: 'sh1 note' });
  const was = { sh1: await tags('sh1', id), boss: await tags('boss', id), ann: await tags('ann', id) };
  assert.ok(was.sh1.includes('["ann","owner"'), was.sh1);
  await k.share(id, ['ann', 'bob']);
  assert.deepEqual({ sh1: await tags('sh1', id), boss: await tags('boss', id), ann: await tags('ann', id) }, was);
});

test('the first share keeps an approval request on the owner\'s page when the person who asked gets a part', async () => {
  for (const people of [['ann', 'wide'], ['ann', 'bob', 'wide'], ['wide', 'ann']]) {
    const id = own();
    await ok('POST', `/leads/${id}/note`, 'ann', { body: 'ann note' });
    await ok('POST', `/leads/${id}/note`, 'wide', { body: 'wide was here' });
    await ok('POST', `/leads/${id}/call`, 'wide', { disposition: 'Busy', notes: 'wide called' });
    await ok('POST', '/approvals', 'wide', { type: 'discount', lead_id: id, unit_id: unit(), amount_lakhs: 80, discount_percent: 5, note: 'wide asks' });
    await ok('POST', '/approvals', 'boss', { type: 'discount', lead_id: id, unit_id: unit(), amount_lakhs: 81, discount_percent: 4, note: 'boss asks for ann' });
    const pages = async () => ({ ann: await whole('ann', id), boss: await whole('boss', id) });
    const was = await pages();
    assert.deepEqual((was.ann as any).approvals, ['discount boss asks for ann pending by boss', 'discount wide asks pending by wide']);
    await k.share(id, people);
    assert.deepEqual(await pages(), was, `shared with ${people}`);
    // Whoever asked still reads their own request, and what they do from now on is their own.
    assert.deepEqual(((await whole('wide', id)) as any).approvals, ['discount wide asks pending by wide'], `${people}: wide's own page`);
    await step(id, 'wide works on', async () => {
      await ok('POST', `/leads/${id}/note`, 'wide', { body: 'wide works it now' });
      await ok('POST', '/approvals', 'wide', { type: 'discount', lead_id: id, unit_id: unit(), amount_lakhs: 82, discount_percent: 3, note: 'wide asks again' });
    });
    assert.deepEqual(await pages(), was, `${people}: wide works on`);
    if (people.includes('bob')) assert.ok(!(await bobReads(id)).includes('wide'), 'bob reads nothing of wide');
  }
});

test('her own manager can give back or take a lead she handed outside the team, and a do not contact mark goes back with the lead', async () => {
  const hand = (id: number, to: string) => call('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids[to], notes: 'please take over' });
  const plays: Record<string, { to: string; see: string[] }> = { 'gives it back': { to: 'ann', see: ['ann', 'boss', 'cm2'] }, 'takes it': { to: 'boss', see: ['ann', 'boss', 'cm2'] }, 'gives it to another telecaller': { to: 'dee', see: ['ann', 'boss', 'cm2', 'dee'] } };
  for (const [name, p] of Object.entries(plays)) {
    const t = await twins(async (id) => {
      const handed = await step(id, 'handed outside the team', async () => (await hand(id, 'cm2')).status);
      await step(id, 'the holder notes', () => ok('POST', `/leads/${id}/note`, 'cm2', { body: 'cm2 has it' }));
      const alerts = k.notes(p.to).length;
      const moved = await step(id, `her manager ${name}`, () => assign(id, 'boss', p.to));
      // Given back, she reads what the holder wrote. Anyone else starts on the lead without the notes of whoever had it: see spec 8.4.
      return { handed, moved, now: await reads(id, ...p.see), told: k.notes(p.to).slice(alerts).map((x) => x.title), page: p.to === 'ann' ? await whole('ann', id) : null };
    });
    assert.deepEqual([t.answer.handed, t.answer.moved, t.answer.now.cm2], [200, [200, true], 404], name);
    assert.equal(t.answer.now[p.to][0], p.to, `${name}: the lead moved`);
    for (const id of [t.main, t.second]) {
      assert.deepEqual([k.part(id, p.to).status, k.part(id, 'cm2').status, k.part(id, 'bob').status], ['active', 'removed', 'active'], name);
      assert.equal(k.part(id, 'ann').status, { ann: 'active', boss: 'closed', dee: 'removed' }[p.to], name);
    }
  }
  // Marked do not contact by the holder, then given back: by the holder, or by her manager when the holder is outside the team.
  for (const [holder, by] of [['boss', 'boss'], ['cm2', 'boss'], ['boss', 'admin']]) {
    const t = await twins(async (id) => {
      const handed = await step(id, 'handed over', async () => (await hand(id, holder)).status);
      const marked = await step(id, 'the holder marks do not contact', async () => (await call('PATCH', `/leads/${id}`, holder, { do_not_contact: true })).status);
      // An admin's give-back too: she takes the place the holder had, so bob's pages, his chat with them, stay as they were.
      const back = await step(id, 'given back', () => assign(id, by, 'ann'));
      return { handed, marked, back, now: await reads(id, 'ann', 'boss'), call: (await call('POST', `/leads/${id}/call`, 'ann', { disposition: 'Interested' })).status };
    });
    assert.deepEqual([t.answer.marked, t.answer.back, t.answer.now.ann.slice(0, 4)], [200, [200, true], ['ann', 'ann', 'Qualified', 1]], `${holder}, back by ${by}`);
    for (const id of [t.main, t.second]) {
      const hers = k.part(id, 'ann');
      assert.deepEqual([hers.status, hers.closed_reason, hers.do_not_contact, k.part(id, holder).status, k.part(id, 'bob').status], ['closed', 'do_not_contact', 1, 'removed', 'active'], `${holder}, back by ${by}`);
    }
  }
});

// ---------------------------------------------------------------- the background job

test('the background job reads the calls of all waiting shared leads in one go, with the same answers', async () => {
  const shared = await import('../server/services/sharedLeads.ts');
  const { checkResponseSla } = await import('../server/services/scheduler.ts');
  const { db } = await import('../server/db.ts');
  await k.switchOn({ gap_minutes: 60, daily_limit: 2 });
  try {
    k.db.run('UPDATE lead_members SET sla_warned = 1, sla_alerted = 1, sla_escalated = 1');
    const made: number[] = [];
    const device = k.db.run(`INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at) VALUES(?, 'last', 'last', ?)`, k.ids.bob, at(9)).id;
    for (let i = 0; i < 12; i += 1) {
      const id = await k.shared(['ann', 'bob', 'cat']);
      made.push(id);
      // Every way a call is kept, at different times: a result in the timeline, a call from the app (waiting, or reported by a phone), a phone's own call.
      if (i % 4 === 1) k.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id, created_at) VALUES(?, 'call', 'Call: Busy', '', ?, ?)`, id, k.ids.bob, at(-0.01));
      if (i % 4 === 2) k.db.run(`INSERT INTO calls(lead_id, user_id, status, pending, created_at) VALUES(?, ?, 'ringing', 1, ?)`, id, k.ids.cat, at(-0.002));
      if (i % 4 === 3) for (let c = 0; c < 2; c += 1) k.db.run(`INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, started_at, started_s, duration_seconds, lead_id, match_status) VALUES(?, ?, ?, 'outgoing', 1, '+919', ?, ?, 60, ?, 'matched')`, device, `last${i}${c}`, k.ids.bob, at(-0.2), i * 10 + c, id);
      if (i % 6 === 0) k.db.run(`INSERT INTO calls(lead_id, user_id, status, pending, created_at) VALUES(?, ?, 'completed', 0, ?)`, id, k.ids.ann, at(-1.1));
    }
    const clocks = shared.callClocks(made);
    const round = (t: string | null) => t?.slice(0, 16) ?? null;
    let held = 0;
    for (const id of made) for (const who of ['ann', 'bob', 'cat']) {
      assert.equal(round(clocks.heldUntil(id, k.ids[who])), round(shared.heldUntil(id, k.ids[who])), `lead ${id}, ${who}`);
      if (clocks.heldUntil(id, k.ids[who])) held += 1;
    }
    assert.ok(held >= 12, 'some parts are held back');
    // One pass over these 36 waiting parts: the number of questions to the database must not grow with the number of parts.
    const count = () => { const real = db.prepare.bind(db); let n = 0; (db as any).prepare = (q: string) => { n += 1; return real(q); }; return () => { (db as any).prepare = real; return n; }; };
    let stop = count();
    checkResponseSla();
    const many = stop();
    k.db.run(`UPDATE lead_members SET sla_warned = 1, sla_alerted = 1, sla_escalated = 1 WHERE lead_id NOT IN (${made.slice(0, 2).join(',')})`);
    stop = count();
    checkResponseSla();
    const few = stop();
    assert.ok(many - few <= 12, `a pass asked ${many} questions for 36 waiting parts and ${few} for 6`);
  } finally {
    await k.switchOn({ gap_minutes: 0, daily_limit: 0 });
  }
});
