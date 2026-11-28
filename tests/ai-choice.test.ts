// The admin's switch for which AI the CRM uses: Automatic, Claude or Gemini.
import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('ai-choice');
process.env.ANTHROPIC_API_KEY = '';
let h: Harness;
let config: any;
let pickAi: () => string | null;
let brain: (p?: 'claude' | 'gemini') => string;

before(async () => {
  h = await startHarness(dir);
  config = (await import('../server/config.ts')).config;
  pickAi = (await import('../server/services/aiChoice.ts')).pickAi;
  brain = (await import('../server/services/marketing/llm.ts')).brain;
});
after(() => h.stop());

test('the switch decides which AI answers, and falls back when the chosen one has no key', async () => {
  config.anthropic.key = 'claude-test';
  config.gemini.key = 'gemini-test';

  let r = await h.call('GET', '/api/ai-provider', 'admin');
  assert.equal(r.status, 200);
  assert.equal(r.data.choice, 'auto');
  assert.equal(r.data.using, 'claude', 'Automatic prefers Claude when its key is set');
  assert.equal(brain('gemini'), 'claude', 'marketing agents follow the switch, not their old preference');

  r = await h.call('PUT', '/api/ai-provider', 'admin', { choice: 'gemini' });
  assert.equal(r.status, 200);
  assert.equal(r.data.using, 'gemini');
  assert.equal(pickAi(), 'gemini');
  assert.equal(brain('claude'), 'gemini');

  config.gemini.key = '';
  assert.equal(pickAi(), 'claude', 'chosen Gemini has no key, so Claude stands in');

  r = await h.call('PUT', '/api/ai-provider', 'admin', { choice: 'claude' });
  assert.equal(r.data.using, 'claude');
  config.anthropic.key = '';
  assert.equal(pickAi(), null, 'no key at all means AI is off');

  const log = h.db.all("SELECT detail FROM audit_log WHERE action = 'settings.ai_provider' ORDER BY id");
  assert.deepEqual(log.map((l: any) => l.detail), ['gemini', 'claude']);
});

test('only an admin may change the switch, and the value is checked', async () => {
  await h.addUser('closer', 'closing_manager');
  assert.equal((await h.call('PUT', '/api/ai-provider', 'closer', { choice: 'claude' })).status, 403);
  assert.equal((await h.call('PUT', '/api/ai-provider', 'admin', { choice: 'openai' })).status, 400);
});
