// The last checks before shared leads go live, server side: a shared lead must answer exactly like a lead with one owner.
// Most checks do the same steps on both kinds and compare.
import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv } from './helpers/harness.ts';
import { sharedKit, type SharedKit } from './helpers/sharedLeads.ts';

const dir = prepareEnv('shared-prelive-server');
let k: SharedKit;
const at = (days: number) => new Date(Date.now() + days * 86400000).toISOString().slice(0, 19).replace('T', ' ');
let n = 0;
async function call(method: string, path: string, who: string, body?: unknown) {
  n += 1;
  const res = await fetch(`${k.base}/api${path}`, {
    method, headers: { 'Content-Type': 'application/json', cookie: k.cookie(who), 'X-Forwarded-For': `10.1.${Math.floor(n / 100)}.1` }, body: body === undefined ? undefined : JSON.stringify(body),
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
const single = (fields: Record<string, string | number | null> = {}) => k.lead({ owner_id: k.ids.ann, presales_id: k.ids.ann, ...fields });
const viewer = async (who: string) => (await import('../server/auth.ts')).userById(k.ids[who])!;

before(async () => {
  k = await sharedKit(dir);
  await k.switchOn();
  k.db.run('DELETE FROM workflow_rules');
  for (const who of ['ann', 'boss']) allow(who, 'reports.view', 'lead.export', 'lead.reassign', 'calls.monitor');
});
after(() => k.stop());
/** Every test starts with no live lead, so its numbers are its own. */
beforeEach(() => { k.db.run('UPDATE leads SET deleted_at = ? WHERE deleted_at IS NULL', at(0)); k.db.run('DELETE FROM tasks'); k.db.run('DELETE FROM activities'); });

test('the person filter keeps finding normal leads once any lead is shared, everywhere it is used', async () => {
  const { toolByName } = await import('../server/services/aiExec/tools.ts');
  const device = k.db.run(`INSERT INTO call_devices(user_id, device_key, token_hash, token_expires_at) VALUES(?, 'pre', 'pre', ?)`, k.ids.ann, at(9)).id;
  const list = k.db.run(`INSERT INTO call_lists(name, kind) VALUES('Old numbers', 'old')`).id;
  for (let i = 0; i < 5; i += 1) {
    const id = single({ name: `Normal ${i}`, temperature: 'Hot', unread_count: 1, last_message_at: at(0), last_inbound_at: at(0), created_at: at(0) });
    k.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at) VALUES(?, ?, 'Call back', ?)`, id, k.ids.ann, at(-1));
    k.db.run(`INSERT INTO wa_messages(lead_id, direction, body, status) VALUES(?, 'in', 'hello', 'received')`, id);
    k.db.run(`INSERT INTO phone_calls(device_id, phone_uid, user_id, type, answered, number, started_at, started_s, duration_seconds, lead_id, match_status) VALUES(?, ?, ?, 'outgoing', 1, '+919', ?, ?, 60, ?, 'matched')`, device, `pre${i}`, k.ids.ann, at(0), i, id);
    k.db.run(`INSERT INTO call_recordings(lead_id, user_id, source, storage_name, mime, size, file_hash) VALUES(?, ?, 'phone', ?, 'audio/mp4', 9, ?)`, id, k.ids.ann, `pre${i}`, `pre${i}`);
  }
  k.db.run('UPDATE leads SET call_list_id = ? WHERE name = ?', list, 'Normal 0');
  const ann = k.ids.ann;
  const numbers = async (who: string) => {
    const rows = async (path: string) => (await ok('GET', path, who));
    const user = await viewer(who);
    const tool = (name: string, args: object) => { const t: any = toolByName(name); return t.run(user, t.args.parse(args)); };
    const dash = await rows(`/dashboard?owner=${ann}`);
    return {
      list: (await rows(`/leads?owner=${ann}`)).total,
      project: (await rows(`/leads?owner=${ann}&project=${k.p1}`)).total,
      callList: (await rows(`/leads?list=${list}`)).total,
      hot: (await rows(`/leads?owner=${ann}&temperature=Hot`)).total,
      stages: (await rows(`/leads?owner=${ann}`)).stage_counts['Not Contacted'],
      export: String(await rows(`/leads/export?owner=${ann}`)).trim().split('\n').length - 1,
      reports: (await rows(`/reports?owner=${ann}`)).newLeads,
      followups: (await rows(`/followups?owner=${ann}&project=${k.p1}`)).tasks.length,
      inbox: (await rows(`/inbox?owner=${ann}&project=${k.p1}`)).conversations.length,
      dashboard: [dash.stats.totalLeads, dash.stats.newToday, dash.stats.hotLeads ?? null, dash.stats.unread ?? null],
      board: JSON.stringify(await rows(`/hot-board?owner=${ann}&project=${k.p1}`)).split('"Normal ').length,
      performance: (await rows(`/performance?owner=${ann}&project=${k.p1}`)).agents.map((a: any) => [a.name, a.due, a.new_leads]),
      calls: (await rows(`/phone-calls?employee=${ann}&project=${k.p1}`)).total,
      recordings: (await rows(`/call-recordings?employee=${ann}&project=${k.p1}`)).total,
      ai: tool('search_leads', { owner: 'ann', kind: 'all' }).total,
      aiHot: tool('get_hot_leads', { owner: 'ann' }).total,
      aiProject: tool('search_leads', { owner_id: ann, project_id: k.p1, kind: 'all' }).total,
      aiFollowups: tool('get_followups', { owner_id: ann }).counts.overdue,
    };
  };
  const was = { ann: await numbers('ann'), boss: await numbers('boss') };
  assert.deepEqual([was.ann.list, was.boss.list, was.ann.export, was.boss.reports, was.boss.ai, was.ann.inbox, was.ann.callList, was.boss.calls, was.boss.recordings], [5, 5, 5, 5, 5, 5, 1, 5, 5]);
  await k.shared(['bob', 'cat'], { name: 'Somebody elses' });
  assert.deepEqual({ ann: await numbers('ann'), boss: await numbers('boss') }, was, 'a lead shared between two other people changes nothing');
  await k.shared(['ann', 'bob'], { name: 'Hers too' });
  for (const who of ['ann', 'boss']) {
    const now = await numbers(who);
    assert.deepEqual([now.list, now.export, now.ai, now.reports], [6, 6, 6, 6], who);
  }
  assert.equal((await ok('GET', '/leads?owner=abc', 'ann')).total, 0, 'words that are no id find nobody, as before');
});

/** The bodies the two screens send, with every field the form shows. */
const forms = (lead: any, name: string) => {
  const facts = { name, email: lead.email, configuration: lead.configuration, budget_lakhs: lead.budget_lakhs, preferred_location: lead.preferred_location, timeline: lead.timeline };
  return {
    web: { ...facts, project_id: lead.project_id },
    app: facts,
    'app 3.1': { ...facts, project_id: lead.project_id, notes: lead.notes, labels: lead.labels, profile: { ...JSON.parse(lead.profile || '{}'), occupation: '' } },
  };
};
for (const form of ['web', 'app', 'app 3.1'] as const) {
  test(`an admin who corrects only the name leaves everyone's own values alone (${form})`, async () => {
    const id = await k.shared(['ann', 'bob']);
    await ok('PATCH', `/leads/${id}`, 'ann', { budget_lakhs: 90, notes: 'ann notes' });
    await ok('PATCH', `/leads/${id}`, 'bob', { email: 'rahul@x.test', budget_lakhs: 150, configuration: '3 BHK', preferred_location: 'Andheri', timeline: '3 months', project_id: k.p3, notes: 'bob notes' });
    const own = (who: string) => { const { updated_at: _u, score: _s, score_factors: _f, score_reason: _r, ...rest } = k.part(id, who); return { ...rest }; };
    const was = [own('ann'), own('bob')];
    const seen = (await ok('GET', `/leads/${id}`, 'admin')).lead;
    await ok('PATCH', `/leads/${id}`, 'admin', forms(seen, 'Rahul Corrected')[form]);
    assert.deepEqual([own('ann'), own('bob')], was);
    assert.equal((await ok('GET', `/leads/${id}`, 'bob')).lead.name, 'Rahul Corrected');
    // A value the admin really changes reaches everyone, and only that one.
    await ok('PATCH', `/leads/${id}`, 'admin', { ...forms(seen, 'Rahul Corrected')[form], email: 'right@x.test' });
    assert.deepEqual([k.part(id, 'ann').email, k.part(id, 'bob').email, k.raw(id).email], ['right@x.test', 'right@x.test', 'right@x.test']);
    assert.deepEqual([k.part(id, 'ann').budget_lakhs, k.part(id, 'bob').budget_lakhs, k.part(id, 'bob').configuration, k.part(id, 'bob').project_id], [90, 150, '3 BHK', k.p3]);
    // Emptying a field on purpose is a change too.
    await ok('PATCH', `/leads/${id}`, 'admin', { ...forms(k.raw(id), 'Rahul Corrected')[form === 'app 3.1' ? 'web' : form], budget_lakhs: null });
    assert.deepEqual([k.part(id, 'ann').budget_lakhs, k.part(id, 'bob').budget_lakhs], [null, null]);
  });
}

test('marking one\'s own part do not contact reads and works like any other lead: performance and a new follow-up', async () => {
  const play = async (id: number) => {
    k.db.run(`INSERT INTO tasks(lead_id, owner_id, type, due_at, created_at) VALUES(?, ?, 'Call back', ?, ?)`, id, k.ids.ann, at(-1), at(-2));
    const row = async () => { const a = (await ok('GET', '/performance', 'ann')).agents[0]; return [a.set, a.due, a.missed, a.on_time_rate, a.score]; };
    const out: unknown[] = [await row()];
    await ok('PATCH', `/leads/${id}`, 'ann', { do_not_contact: true });
    out.push(await row());
    const plan = (await import('../server/services/aiExec/actions.ts')).writeToolByName('create_followup') as any;
    out.push(plan.prepare(await viewer('ann'), plan.args.parse({ lead_id: id, type: 'Call back', due_at: at(3).slice(0, 16) })).count);
    const made = await call('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(2) });
    out.push(made.status, await row(), (await ok('GET', '/followups?view=upcoming', 'ann')).tasks.length);
    k.db.run('UPDATE leads SET deleted_at = ? WHERE id = ?', at(0), id);
    k.db.run('DELETE FROM tasks');
    return out;
  };
  const alone = await play(single());
  assert.deepEqual(alone[0], alone[1], 'on a lead with one owner the mark changes no figure');
  assert.deepEqual(await play(await k.shared(['ann', 'bob'])), alone);
  // A part the office closed still takes nothing new.
  const id = await k.shared(['ann', 'bob']);
  await ok('PATCH', `/leads/${id}/people/${k.ids.ann}`, 'admin', { status: 'closed' });
  assert.equal((await call('POST', `/leads/${id}/tasks`, 'ann', { type: 'Call back', due_at: at(2) })).status, 422);
});

test('a manager reads the same caller warning and the same roles on a shared lead as on any other', async () => {
  const play = async (id: number) => {
    const out: unknown[] = [];
    const look = async () => {
      for (const who of ['boss', 'ann']) {
        for (const q of ['', '?dialer=1']) out.push(who, (await ok('GET', `/leads/${id}/recent-callers${q}`, who)));
        const { flags } = await ok('GET', `/leads/${id}`, who);
        const listed = (await ok('GET', '/leads', who)).leads.find((l: any) => l.id === id).flags;
        out.push(flags.callers.map((p: any) => [p.name, p.role, p.is_owner]), listed.callers.map((p: any) => [p.name, p.role]));
      }
    };
    await look();
    await ok('POST', `/leads/${id}/call`, 'ann', { disposition: 'Connected', notes: 'spoke' });
    await look();
    k.db.run(`INSERT INTO calls(lead_id, user_id, provider_id, pending) VALUES(?, ?, ?, 1)`, id, k.ids.ann, `phone-${id}`);
    await look();
    k.db.run('UPDATE calls SET pending = 0');
    await ok('POST', `/leads/${id}/call-anyway`, 'boss', {});
    out.push((await ok('GET', `/leads/${id}`, 'boss')).timeline.filter((t: any) => t.title === 'Called despite warning').map((t: any) => [t.body, t.actor]));
    return JSON.parse(JSON.stringify(out).replace(/\d{4}-\d\d-\d\d \d\d:\d\d:\d\d/g, 'T'));
  };
  const alone = await play(single());
  assert.ok(JSON.stringify(alone).includes('This lead belongs to ann.') && JSON.stringify(alone).includes('ann (owner) called this lead just now.'));
  const id = await k.shared(['ann', 'bob']);
  await ok('POST', `/leads/${id}/call`, 'bob', { disposition: 'Connected', notes: 'secret' });
  assert.deepEqual(await play(id), alone);
  // The manager's own note gives them no role in what the flags say.
  const role = async (lead: number) => {
    await ok('POST', `/leads/${lead}/note`, 'boss', { body: 'Offer him the 2 BHK' });
    return (await ok('GET', `/leads/${lead}`, 'boss')).flags.callers.map((p: any) => [p.name, p.role, p.is_owner]);
  };
  const [normal, shared] = [await role(single()), await role(await k.shared(['ann', 'bob']))];
  assert.deepEqual([normal, shared], [[['boss', '', false]], [['boss', '', false]]]);
  // A caller still reads nothing about a colleague.
  assert.deepEqual(await ok('GET', `/leads/${id}/recent-callers`, 'bob'), { warning: null, recent: [], live: [], owner_name: 'bob' });
});

test('app 3.1 turns a rule for everyone chosen off and on: projects and the main person stay', async () => {
  const body = { name: 'Everyone chosen', enabled: true, priority: 5, match_source: 'Website', match_campaign: 'Prelive', match_adset: '', match_ad: '', match_form: '', project_id: null, user_ids: [k.ids.ann, k.ids.bob], mode: 'selected' };
  await ok('POST', '/routing/rules', 'admin', { ...body, people_projects: [{ user_id: k.ids.ann, project_id: k.p1, is_main: true }, { user_id: k.ids.bob, project_id: k.p2, is_main: false }] });
  const rule = async () => (await ok('GET', '/routing', 'admin')).rules.find((r: any) => r.name === body.name);
  const was = (await rule()).people_projects;
  assert.equal(was.length, 2);
  const id = (await rule()).id;
  for (const enabled of [false, true]) await ok('PUT', `/routing/rules/${id}`, 'admin', { ...body, enabled });
  assert.deepEqual((await rule()).people_projects, was);
  await ok('PUT', `/routing/rules/${id}`, 'admin', { ...body, user_ids: [k.ids.bob] });
  assert.deepEqual((await rule()).people_projects.map((p: any) => p.user_id), [k.ids.bob], 'someone taken off the rule loses their row');
  await ok('PUT', `/routing/rules/${id}`, 'admin', { ...body, people_projects: [] });
  assert.deepEqual((await rule()).people_projects, [], 'an empty list still clears them');
  await ok('DELETE', `/routing/rules/${id}`, 'admin');
});

test('a partner set on one side is read there and by the admins only, until an admin sets it', async () => {
  allow('boss', 'partner.manage');
  allow('cm', 'partner.manage', 'booking.manage');
  const partner = (name: string) => k.db.run('INSERT INTO partners(name, commission_percent) VALUES(?, 2)', name).id as number;
  const [shree, other] = [partner('Shree Realty'), partner('Other Realty')];
  const sees = async (who: string, id: number) => { const r = await ok('GET', `/leads/${id}`, who); return [r.lead.partner_id, r.lead.partner_name, r.timeline.filter((t: any) => t.type === 'partner').map((t: any) => t.actor)]; };
  const count = async (who: string, id: number) => (await ok('GET', '/partners', who)).partners.find((p: any) => p.id === id).leads;

  // One owner: as it always was.
  const one = single();
  await ok('POST', `/leads/${one}/partner`, 'boss', { partner_id: shree });
  assert.deepEqual([await sees('ann', one), await sees('boss', one)], [[shree, 'Shree Realty', ['boss']], [shree, 'Shree Realty', ['boss']]]);
  assert.equal((await call('POST', `/leads/${one}/partner`, 'boss', { partner_id: other })).status, 403);
  k.db.run('UPDATE leads SET deleted_at = ? WHERE id = ?', at(0), one);

  const id = await k.shared(['ann', 'bob', 'cm']);
  const quiet = [JSON.stringify(await ok('GET', `/leads/${id}`, 'bob')), JSON.stringify(await ok('GET', `/leads/${id}`, 'cm')), JSON.stringify(await ok('GET', '/partners', 'cm'))];
  await ok('POST', `/leads/${id}/partner`, 'boss', { partner_id: shree });
  assert.deepEqual([await sees('ann', id), await sees('boss', id), (await sees('admin', id))[1]], [[shree, 'Shree Realty', ['boss']], [shree, 'Shree Realty', ['boss']], 'Shree Realty']);
  assert.deepEqual([JSON.stringify(await ok('GET', `/leads/${id}`, 'bob')), JSON.stringify(await ok('GET', `/leads/${id}`, 'cm')), JSON.stringify(await ok('GET', '/partners', 'cm'))], quiet);
  assert.deepEqual([await count('boss', shree), await count('cm', shree), await count('admin', shree)], [1, 0, 1]);
  assert.equal((await call('POST', `/leads/${id}/partner`, 'boss', { partner_id: other })).status, 403, 'their own side has one already');

  // The other side is answered as on a lead without a partner, and the admins are told to choose.
  await ok('POST', `/leads/${id}/partner`, 'cm', { partner_id: other });
  assert.deepEqual([await sees('cm', id), (await sees('ann', id))[1], (await sees('bob', id))[1], (await sees('admin', id))[1]], [[other, 'Other Realty', ['cm']], 'Shree Realty', null, 'Shree Realty']);
  assert.deepEqual([await count('cm', other), await count('cm', shree), await count('boss', other)], [1, 0, 0]);
  assert.equal(k.notes('admin').at(-1)!.title, 'Two channel partners on one lead');

  // A booking earns for the partner of the side that made it. The other side's partner is not named to anyone who sees the booking.
  const { partnerOfBooking } = await import('../server/services/partnerClaims.ts');
  assert.deepEqual([partnerOfBooking(id, k.ids.ann), partnerOfBooking(id, k.ids.cm), partnerOfBooking(id, k.ids.bob)], [shree, other, shree]);

  // The part keeps its partner when it is handed over.
  await ok('POST', `/leads/${id}/handoff`, 'ann', { sales_id: k.ids.boss, notes: 'please take over' });
  assert.equal((await sees('boss', id))[1], 'Shree Realty');

  // An admin's choice is for everyone, with the line that explains it.
  await ok('POST', `/leads/${id}/partner`, 'admin', { partner_id: shree });
  for (const who of ['bob', 'cm', 'boss']) { const [p, , lines] = await sees(who, id); assert.deepEqual([p, lines.at(0)], [shree, 'Administrator'], who); }
  assert.equal((await ok('GET', `/erase/partners/${other}`, 'admin')).partner.name, 'Other Realty');
});

test('a commission for a partner another side set is not shown with the booking', async () => {
  allow('cm', 'partner.manage', 'booking.manage');
  const partner = k.db.run(`INSERT INTO partners(name, commission_percent) VALUES('Quiet Realty', 2)`).id;
  const id = await k.shared(['ann', 'cm']);
  await ok('POST', `/leads/${id}/partner`, 'boss', { partner_id: partner });
  const unit = k.db.run(`INSERT INTO units(project_id, tower, floor, number, price_lakhs) VALUES(?, 'PL', 1, '1', 100)`, k.p2).id;
  await ok('POST', `/units/${unit}/book`, 'admin', { lead_id: id, amount_lakhs: 100, person_id: k.ids.cm });
  const c = k.db.get('SELECT id, amount_lakhs FROM commissions WHERE partner_id = ?', partner);
  assert.equal(c.amount_lakhs, 2, 'the office still has it');
  const listed = async (who: string) => (await ok('GET', '/partners', who)).commissions.filter((x: any) => x.id === c.id).length;
  assert.deepEqual([await listed('admin'), await listed('cm')], [1, 0]);
  assert.equal((await call('POST', `/commissions/${c.id}/status`, 'cm', { status: 'approved' })).status, 404);
  await ok('POST', `/commissions/${c.id}/status`, 'admin', { status: 'approved' });
});
