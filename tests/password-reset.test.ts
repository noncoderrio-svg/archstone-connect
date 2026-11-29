// Admin password resets: generated or typed, the "must change" choice, and who may reset whom.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('password-reset');
let h: Harness;

before(async () => { h = await startHarness(dir); });
after(() => h.stop());

const signIn = async (email: string, password: string) =>
  (await fetch(`${h.base}/api/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email, password }) })).status;

test('a generated reset gives a working temporary password that must be changed', async () => {
  const id = await h.addUser('seller', 'closing_manager');
  const r = await h.call('POST', `/api/users/${id}/reset-password`, 'admin', {});
  assert.equal(r.status, 200);
  assert.equal(r.data.generated, true);
  assert.equal(r.data.must_change, true);
  assert.ok(r.data.temporaryPassword.length >= 10);
  assert.equal(await signIn('seller@test.local', r.data.temporaryPassword), 200);
  assert.equal(h.db.get('SELECT must_change_password AS m FROM users WHERE id = ?', id).m, 1);
});

test('an admin can type the password and choose not to force a change', async () => {
  const id = h.ids.seller;
  const r = await h.call('POST', `/api/users/${id}/reset-password`, 'admin', { password: 'Typed-by-admin-123', must_change: false });
  assert.equal(r.status, 200);
  assert.deepEqual([r.data.temporaryPassword, r.data.must_change, r.data.generated], ['Typed-by-admin-123', false, false]);
  assert.equal(await signIn('seller@test.local', 'Typed-by-admin-123'), 200);
  assert.equal(h.db.get('SELECT must_change_password AS m FROM users WHERE id = ?', id).m, 0);
  const log = h.db.get("SELECT detail FROM audit_log WHERE action = 'user.reset_password' ORDER BY id DESC LIMIT 1");
  assert.match(log.detail, /typed by admin/);
  assert.equal((await h.call('POST', `/api/users/${id}/reset-password`, 'admin', { password: 'short' })).status, 400);
});

test('nobody resets their own password here, and only an admin resets an admin', async () => {
  assert.equal((await h.call('POST', `/api/users/${h.ids.admin}/reset-password`, 'admin', {})).status, 400);
  // A site head who was given "Manage users" may reset staff, but never an administrator.
  await h.addUser('head', 'site_head');
  h.db.run('INSERT OR REPLACE INTO user_permissions(user_id, action, allowed) VALUES(?, ?, 1)', h.ids.head, 'user.manage');
  assert.ok((await h.call('GET', '/api/auth/me', 'head')).data.user.permissions.includes('user.manage'));
  assert.equal((await h.call('POST', `/api/users/${h.ids.admin}/reset-password`, 'head', {})).status, 403);
  assert.equal((await h.call('POST', `/api/users/${h.ids.seller}/reset-password`, 'head', {})).status, 200);
  assert.equal((await h.call('POST', '/api/users/999999/reset-password', 'admin', {})).status, 404);
});
