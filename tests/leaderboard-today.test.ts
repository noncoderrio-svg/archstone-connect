// Today's call leaderboard: GET /api/leaderboard/today, names and counts only, for any signed-in role.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('leaderboard');
let h: Harness;
let lead = 0;

const call = (who: string, when?: string) =>
  when
    ? h.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id, created_at) VALUES(?, 'call', 'Call', 'x', ?, ?)`, lead, h.ids[who], when)
    : h.db.run(`INSERT INTO activities(lead_id, type, title, body, actor_id) VALUES(?, 'call', 'Call', 'x', ?)`, lead, h.ids[who]);

before(async () => {
  h = await startHarness(dir);
  const project = h.db.run(`INSERT INTO projects(name) VALUES('Board Tower')`).id;
  await h.addUser('ann', 'telecaller');
  await h.addUser('bob', 'telecaller');
  await h.addUser('cara', 'closing_manager');
  await h.addUser('head', 'site_head', [project]);
  lead = (await h.call('POST', '/api/leads', 'admin', { name: 'Buyer', phone: '9811100777', source: 'Manual', project_id: project })).data.id;
  call('ann'); call('ann'); call('ann');
  call('bob');
  call('bob', '2000-01-01 00:00:00'); // an old call does not count today
  call('head'); // not a caller role: not listed
});
after(() => h.stop());

test('needs a signed-in person', async () => {
  assert.equal((await h.call('GET', '/api/leaderboard/today', '')).status, 401);
});

test('lists telecallers and closing managers by calls today, names and counts only', async () => {
  for (const who of ['ann', 'head']) {
    const r = await h.call('GET', '/api/leaderboard/today', who);
    assert.equal(r.status, 200);
    const rows = r.data.rows as Array<Record<string, unknown>>;
    assert.ok(rows.length <= 10);
    assert.deepEqual(Object.keys(rows[0]).sort(), ['calls_today', 'id', 'name']);
    assert.equal(rows[0].id, h.ids.ann);
    assert.equal(rows[0].calls_today, 3);
    assert.equal(rows.find((x) => x.id === h.ids.bob)?.calls_today, 1);
    assert.equal(rows.find((x) => x.id === h.ids.cara)?.calls_today, 0);
    assert.ok(!rows.some((x) => x.id === h.ids.head), 'site heads are not on the board');
  }
});
