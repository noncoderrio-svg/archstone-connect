// The Claude connector: OAuth 2.1 (metadata, DCR, consent, PKCE, refresh rotation, revoke) and the read-only MCP endpoint.
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { after, before, beforeEach, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

const dir = prepareEnv('mcp-connector');
const BASE = 'https://crm.test.local';
process.env.APP_URL = BASE;
const CALLBACK = 'https://claude.ai/api/mcp/auth_callback';

let h: Harness;
let mcp: typeof import('../server/mcp/server.ts');
let oauth: typeof import('../server/mcp/oauth.ts');
let tools: typeof import('../server/services/aiExec/tools.ts');
let auth: typeof import('../server/auth.ts');
let clientId = '';

const pkce = () => {
  const verifier = randomBytes(32).toString('base64url');
  return { verifier, challenge: createHash('sha256').update(verifier).digest('base64url') };
};

async function raw(method: string, path: string, init: { headers?: Record<string, string>; body?: string } = {}) {
  const res = await fetch(h.base + path, { method, redirect: 'manual', headers: init.headers, body: init.body });
  const text = await res.text();
  let data: any = text;
  try { data = JSON.parse(text); } catch { /* html */ }
  return { status: res.status, data, text, headers: res.headers };
}
const form = (o: Record<string, string>) => new URLSearchParams(o).toString();
const formHeaders = (cookie = '') => ({ 'Content-Type': 'application/x-www-form-urlencoded', ...(cookie ? { cookie } : {}) });

async function register(redirect_uris = [CALLBACK]) {
  return raw('POST', '/oauth/register', { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ client_name: 'Claude', redirect_uris }) });
}

function authorizeQuery(challenge: string, extra: Record<string, string> = {}) {
  return new URLSearchParams({
    response_type: 'code', client_id: clientId, redirect_uri: CALLBACK, code_challenge: challenge, code_challenge_method: 'S256',
    state: 'st-1', scope: 'crm.read offline_access', resource: `${BASE}/mcp`, ...extra,
  });
}

/** Signs in as `who`, allows on the consent page, and returns the code from Claude's callback. */
async function getCode(who: string, challenge: string) {
  const q = authorizeQuery(challenge);
  const page = await raw('GET', `/oauth/authorize?${q}&hop=1`, { headers: { cookie: h.cookie(who) } });
  assert.equal(page.status, 200, page.text);
  assert.match(page.text, /It cannot change anything/);
  const csrf = /name="csrf" value="([^"]+)"/.exec(page.text)![1];
  const res = await raw('POST', '/oauth/authorize', { headers: formHeaders(h.cookie(who)), body: form({ ...Object.fromEntries(q), csrf, decision: 'allow' }) });
  assert.equal(res.status, 302, res.text);
  const loc = new URL(res.headers.get('location')!);
  assert.equal(`${loc.origin}${loc.pathname}`, CALLBACK);
  assert.equal(loc.searchParams.get('state'), 'st-1');
  return loc.searchParams.get('code')!;
}

const tokenWith = (body: Record<string, string>) => raw('POST', '/oauth/token', { headers: formHeaders(), body: form(body) });

async function connect(who: string) {
  const { verifier, challenge } = pkce();
  const code = await getCode(who, challenge);
  const t = await tokenWith({ grant_type: 'authorization_code', code, code_verifier: verifier, client_id: clientId, redirect_uri: CALLBACK, resource: `${BASE}/mcp` });
  assert.equal(t.status, 200, t.text);
  assert.equal(t.headers.get('cache-control'), 'no-store');
  return t.data as { access_token: string; refresh_token: string; expires_in: number; token_type: string };
}

let rpcId = 1;
function rpc(token: string, method: string, params: unknown = {}, headers: Record<string, string> = {}) {
  return raw('POST', '/mcp', {
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream', ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body: JSON.stringify({ jsonrpc: '2.0', id: rpcId++, method, params }),
  });
}

before(async () => {
  h = await startHarness(dir);
  mcp = await import('../server/mcp/server.ts');
  oauth = await import('../server/mcp/oauth.ts');
  tools = await import('../server/services/aiExec/tools.ts');
  auth = await import('../server/auth.ts');
  await h.addUser('rep', 'telecaller');
  await h.addUser('plain', 'telecaller');
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'ai.connector', 1)`, h.ids.rep);
  h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Zeta Own Lead', '+919811122233', 'Meta Ads', ?)`, h.ids.rep);
  h.db.run(`INSERT INTO leads(name, phone, source, owner_id) VALUES('Zeta Other Lead', '+919844455566', 'Meta Ads', ?)`, h.ids.admin);
  const r = await register();
  assert.equal(r.status, 201, r.text);
  clientId = r.data.client_id;
});
after(() => h.stop());
beforeEach(() => {
  h.db.setSetting('claude_connector', true);
  mcp.setMcpRateLimitForTests(60);
});

test('metadata documents', async () => {
  for (const path of ['/.well-known/oauth-protected-resource', '/.well-known/oauth-protected-resource/mcp']) {
    const r = await raw('GET', path);
    assert.equal(r.status, 200);
    assert.deepEqual(r.data, { resource: `${BASE}/mcp`, authorization_servers: [BASE], scopes_supported: ['crm.read', 'offline_access'], bearer_methods_supported: ['header'], resource_name: 'Archstone Connect CRM (read-only)' });
  }
  const as = (await raw('GET', '/.well-known/oauth-authorization-server')).data;
  assert.equal(as.issuer, BASE);
  assert.equal(as.authorization_endpoint, `${BASE}/oauth/authorize`);
  assert.equal(as.token_endpoint, `${BASE}/oauth/token`);
  assert.equal(as.registration_endpoint, `${BASE}/oauth/register`);
  assert.equal(as.revocation_endpoint, `${BASE}/oauth/revoke`);
  assert.deepEqual(as.code_challenge_methods_supported, ['S256']);
  assert.deepEqual(as.token_endpoint_auth_methods_supported, ['none']);
  assert.deepEqual(as.grant_types_supported, ['authorization_code', 'refresh_token']);
  assert.equal('client_id_metadata_document_supported' in as, false);
});

test('no token: 401 with the resource metadata header; GET and DELETE are 405', async () => {
  const r = await rpc('', 'tools/list');
  assert.equal(r.status, 401);
  assert.equal(r.headers.get('www-authenticate'), `Bearer resource_metadata="${BASE}/.well-known/oauth-protected-resource"`);
  const bad = await rpc('not-a-real-token', 'tools/list');
  assert.equal(bad.status, 401);
  assert.match(bad.headers.get('www-authenticate')!, /error="invalid_token"/);
  assert.equal((await raw('GET', '/mcp')).status, 405);
  assert.equal((await raw('DELETE', '/mcp')).status, 405);
});

test('registration accepts only Claude callback addresses', async () => {
  const evil = await register(['https://evil.example/cb']);
  assert.equal(evil.status, 400);
  assert.equal(evil.data.error, 'invalid_redirect_uri');
  const mixed = await register([CALLBACK, 'https://evil.example/cb']);
  assert.equal(mixed.status, 400);
  const ok = await register(['https://claude.com/api/mcp/auth_callback']);
  assert.equal(ok.status, 201);
  assert.equal(ok.data.token_endpoint_auth_method, 'none');
  // A forged client id (signature changed) is refused on the sign-in page, before any redirect.
  const forged = `${clientId.split('.')[0]}.${'0'.repeat(64)}`;
  const page = await raw('GET', `/oauth/authorize?${authorizeQuery(pkce().challenge, { client_id: forged })}`, { headers: { cookie: h.cookie('rep') } });
  assert.equal(page.status, 400);
  // A registered client asking for another return address is refused too.
  const other = await raw('GET', `/oauth/authorize?${authorizeQuery(pkce().challenge, { redirect_uri: 'https://claude.com/api/mcp/auth_callback' })}`, { headers: { cookie: h.cookie('rep') } });
  assert.equal(other.status, 400);
});

test('not signed in: one same-site hop, then a sign-in page', async () => {
  const q = authorizeQuery(pkce().challenge);
  const first = await raw('GET', `/oauth/authorize?${q}`);
  assert.equal(first.status, 200);
  assert.match(first.text, /http-equiv="refresh"/);
  const second = await raw('GET', `/oauth/authorize?${q}&hop=1`);
  assert.equal(second.status, 401);
  assert.match(second.text, /Sign in first/);
  // A consent POST without the CSRF token bound to the session is refused.
  const post = await raw('POST', '/oauth/authorize', { headers: formHeaders(h.cookie('rep')), body: form({ ...Object.fromEntries(q), decision: 'allow', csrf: 'x.y' }) });
  assert.equal(post.status, 403);
  // Deny goes back to Claude with access_denied.
  const page = await raw('GET', `/oauth/authorize?${q}&hop=1`, { headers: { cookie: h.cookie('rep') } });
  const csrf = /name="csrf" value="([^"]+)"/.exec(page.text)![1];
  const deny = await raw('POST', '/oauth/authorize', { headers: formHeaders(h.cookie('rep')), body: form({ ...Object.fromEntries(q), csrf, decision: 'deny' }) });
  assert.equal(deny.status, 302);
  assert.equal(new URL(deny.headers.get('location')!).searchParams.get('error'), 'access_denied');
});

test('full flow: tools are read-only, chosen per person, and return scoped data without phone numbers', async () => {
  const t = await connect('rep');
  assert.equal(t.token_type, 'Bearer');
  assert.equal(t.expires_in, 3600);
  const init = await rpc(t.access_token, 'initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'test', version: '1' } });
  assert.equal(init.status, 200, init.text);
  assert.equal(init.data.result.serverInfo.name, 'archstone-connect');

  const list = await rpc(t.access_token, 'tools/list');
  assert.equal(list.status, 200, list.text);
  const listed = list.data.result.tools as any[];
  const names = listed.map((x) => x.name).sort();
  const expected = mcp.toolsFor(auth.userById(h.ids.rep)!).map((x) => x.name).sort();
  assert.deepEqual(names, expected);
  assert.ok(names.includes('search_leads'));
  assert.ok(!names.includes('report_summary'), 'a telecaller has no reports.view');
  const writes = tools.TOOLS.filter((x) => x.kind === 'write').map((x) => x.name);
  assert.equal(names.filter((n) => writes.includes(n)).length, 0);
  for (const x of listed) {
    assert.equal(x.annotations.readOnlyHint, true, x.name);
    assert.equal(x.annotations.destructiveHint, false, x.name);
    assert.equal(x.annotations.openWorldHint, false, x.name);
    assert.ok(x.title && x.annotations.title, x.name);
    assert.equal(x.inputSchema.type, 'object');
  }

  const call = await rpc(t.access_token, 'tools/call', { name: 'search_leads', arguments: { text: 'Zeta', kind: 'all', limit: 25 } });
  assert.equal(call.status, 200, call.text);
  assert.notEqual(call.data.result.isError, true, call.text);
  const text = call.data.result.content[0].text as string;
  assert.match(text, /Zeta Own Lead/);
  assert.doesNotMatch(text, /Zeta Other Lead/);
  assert.doesNotMatch(text, /9811122233|9844455566/);

  // A change tool cannot be called, even by name.
  const write = await rpc(t.access_token, 'tools/call', { name: 'assign_leads', arguments: {} });
  assert.ok(write.data.error || write.data.result?.isError);
  // Bad arguments come back as a plain tool error.
  const bad = await rpc(t.access_token, 'tools/call', { name: 'search_leads', arguments: { limit: 'lots' } });
  assert.ok(bad.data.error || bad.data.result?.isError);

  const logged = h.db.all(`SELECT tool, args, status FROM ai_tool_calls WHERE user_id = ? AND args LIKE '%claude_connector%' ORDER BY id`, h.ids.rep);
  assert.ok(logged.some((r: any) => r.tool === 'search_leads' && r.status === 'ok'));
  assert.ok(logged.every((r: any) => !r.args.includes(t.access_token)));
  assert.equal(h.db.get('SELECT COUNT(*) n FROM mcp_grants WHERE access_hash = ?', t.access_token).n, 0, 'only hashes are stored');
});

test('an admin gets the shared analysis tools, and each one answers with its defaults', async () => {
  const { ANALYSIS_TOOLS } = await import('../server/services/analysis/index.ts');
  const t = await connect('admin');
  const list = await rpc(t.access_token, 'tools/list');
  assert.equal(list.status, 200, list.text);
  const names = (list.data.result.tools as any[]).map((x) => x.name);
  const expected = mcp.toolsFor(auth.userById(h.ids.admin)!).map((x) => x.name);
  assert.deepEqual(names.sort(), [...expected].sort());
  for (const tool of ANALYSIS_TOOLS.filter((x) => names.includes(x.name))) {
    const r = await rpc(t.access_token, 'tools/call', { name: tool.name, arguments: {} });
    assert.equal(r.status, 200, `${tool.name}: ${r.text}`);
    assert.notEqual(r.data.result?.isError, true, `${tool.name}: ${r.text}`);
    assert.ok(r.data.result.content[0].text.length <= mcp.MAX_RESULT_CHARS);
  }
});

test('end to end over MCP: campaign_results and crm_daily_update as a scoped sales user and as an admin', async () => {
  // A past India day, so the demo data the seed makes "now" never falls inside it.
  const D = new Date(Date.now() + 330 * 60000 - 9 * 86400000).toISOString().slice(0, 10);
  await h.addUser('sam', 'sourcing_manager');
  h.db.run(`INSERT INTO user_permissions(user_id, action, allowed) VALUES(?, 'ai.connector', 1)`, h.ids.sam);
  const lead = (name: string, phone: string, owner: number, campaign: string) => h.db.run(
    `INSERT INTO leads(name, phone, source, utm_campaign, owner_id, created_at) VALUES(?, ?, 'Meta Ads', ?, ?, ?)`, name, phone, campaign, owner, `${D} 05:00:00`);
  lead('E2E Sam One', '+919700000001', h.ids.sam, 'E2E Monsoon');
  lead('E2E Sam Two', '+919700000002', h.ids.sam, 'E2E Monsoon');
  lead('E2E Admin One', '+919700000003', h.ids.admin, 'E2E Monsoon');
  lead('E2E Admin Two', '+919700000004', h.ids.admin, 'E2E Other');

  const callTool = async (token: string, name: string, args: Record<string, unknown>) => {
    const r = await rpc(token, 'tools/call', { name, arguments: args });
    assert.equal(r.status, 200, `${name}: ${r.text}`);
    assert.notEqual(r.data.result?.isError, true, `${name}: ${r.text}`);
    const text = r.data.result.content[0].text as string;
    assert.doesNotMatch(text, /970000000[1-4]/, `${name}: a full phone number leaked`);
    return JSON.parse(text);
  };
  const campaigns = (r: any) => Object.fromEntries(r.groups.rows.map((g: any) => [g.campaign, g.leads]));

  const sales = (await connect('sam')).access_token;
  const salesNames = ((await rpc(sales, 'tools/list')).data.result.tools as any[]).map((x) => x.name);
  assert.ok(salesNames.includes('campaign_results') && salesNames.includes('crm_daily_update'), salesNames.join(','));
  const sc = await callTool(sales, 'campaign_results', { from: D, to: D });
  assert.equal(sc.totals.leads, 2, 'only the sales user\'s own leads');
  assert.deepEqual(campaigns(sc), { 'E2E Monsoon': 2 });
  const sd = await callTool(sales, 'crm_daily_update', { from: D, to: D });
  assert.equal(sd.totals.new_leads, 2);

  const admin = (await connect('admin')).access_token;
  const ac = await callTool(admin, 'campaign_results', { from: D, to: D });
  assert.equal(ac.totals.leads, 4);
  assert.deepEqual(campaigns(ac), { 'E2E Monsoon': 3, 'E2E Other': 1 });
  const ad = await callTool(admin, 'crm_daily_update', { from: D, to: D });
  assert.equal(ad.scope, 'team');
  assert.equal(ad.totals.new_leads, 4);

  const logged = h.db.all(`SELECT user_id, tool FROM ai_tool_calls WHERE status = 'ok' AND args LIKE '%claude_connector%' AND tool IN ('campaign_results', 'crm_daily_update') AND args LIKE ?`, `%${D}%`);
  for (const who of [h.ids.sam, h.ids.admin]) assert.equal(logged.filter((r: any) => r.user_id === who).length, 2);
});

test('wrong PKCE verifier fails, and a code works once only', async () => {
  const { verifier, challenge } = pkce();
  const code = await getCode('rep', challenge);
  const wrong = await tokenWith({ grant_type: 'authorization_code', code, code_verifier: pkce().verifier, client_id: clientId, redirect_uri: CALLBACK });
  assert.equal(wrong.status, 400);
  assert.equal(wrong.data.error, 'invalid_grant');
  // The failed try used the code up.
  const afterFail = await tokenWith({ grant_type: 'authorization_code', code, code_verifier: verifier, client_id: clientId, redirect_uri: CALLBACK });
  assert.equal(afterFail.status, 400);

  const second = pkce();
  const code2 = await getCode('rep', second.challenge);
  const ok = await tokenWith({ grant_type: 'authorization_code', code: code2, code_verifier: second.verifier, client_id: clientId, redirect_uri: CALLBACK });
  assert.equal(ok.status, 200);
  const again = await tokenWith({ grant_type: 'authorization_code', code: code2, code_verifier: second.verifier, client_id: clientId, redirect_uri: CALLBACK });
  assert.equal(again.status, 400);
  assert.equal(again.data.error, 'invalid_grant');
  // Reusing a code revokes what it gave.
  assert.equal((await rpc(ok.data.access_token, 'tools/list')).status, 401);
});

test('refresh rotates; an old refresh token used again revokes the connection', async () => {
  const t = await connect('rep');
  const r1 = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: clientId });
  assert.equal(r1.status, 200, r1.text);
  assert.notEqual(r1.data.refresh_token, t.refresh_token);
  assert.equal((await rpc(t.access_token, 'tools/list')).status, 401, 'the old access token is replaced');
  assert.equal((await rpc(r1.data.access_token, 'tools/list')).status, 200);
  const reuse = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: clientId });
  assert.equal(reuse.status, 400);
  assert.equal(reuse.data.error, 'invalid_grant');
  assert.equal((await rpc(r1.data.access_token, 'tools/list')).status, 401, 'the whole grant is revoked');
  const newer = await tokenWith({ grant_type: 'refresh_token', refresh_token: r1.data.refresh_token, client_id: clientId });
  assert.equal(newer.status, 400);
});

test('revoke: by Claude (RFC 7009) and from My Account', async () => {
  const t = await connect('rep');
  const r = await raw('POST', '/oauth/revoke', { headers: formHeaders(), body: form({ token: t.refresh_token, client_id: clientId }) });
  assert.equal(r.status, 200);
  assert.equal((await rpc(t.access_token, 'tools/list')).status, 401);

  const t2 = await connect('rep');
  const mine = await h.call('GET', '/api/claude-connector', 'rep');
  assert.equal(mine.status, 200);
  assert.equal(mine.data.connections, undefined, 'a telecaller does not see everyone');
  const grant = mine.data.mine[0];
  assert.ok(grant);
  // Someone else cannot revoke it without the settings permission.
  assert.equal((await h.call('POST', `/api/claude-connector/grants/${grant.id}/revoke`, 'plain')).status, 403);
  assert.equal((await h.call('POST', `/api/claude-connector/grants/${grant.id}/revoke`, 'rep')).status, 200);
  assert.equal((await rpc(t2.access_token, 'tools/list')).status, 401);
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'ai.connector_revoke' AND entity_id = ?`, String(grant.id)));

  // The admin sees and revokes anyone's connection.
  const t3 = await connect('rep');
  const all = await h.call('GET', '/api/claude-connector', 'admin');
  const theirs = all.data.connections.find((c: any) => c.user_id === h.ids.rep);
  assert.equal((await h.call('POST', `/api/claude-connector/grants/${theirs.id}/revoke`, 'admin')).status, 200);
  assert.equal((await rpc(t3.access_token, 'tools/list')).status, 401);
});

test('the admin switch: off refuses consent and every /mcp call', async () => {
  const t = await connect('rep');
  assert.equal((await h.call('PUT', '/api/claude-connector/settings', 'rep', { enabled: false })).status, 403);
  assert.equal((await h.call('PUT', '/api/claude-connector/settings', 'admin', { enabled: false })).status, 200);
  const r = await rpc(t.access_token, 'tools/list');
  assert.equal(r.status, 403);
  assert.match(r.data.error.message, /switched off/);
  const page = await raw('GET', `/oauth/authorize?${authorizeQuery(pkce().challenge)}&hop=1`, { headers: { cookie: h.cookie('rep') } });
  assert.equal(page.status, 403);
  assert.match(page.text, /switched off/);
  const refresh = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: clientId });
  assert.equal(refresh.status, 400);
  assert.equal((await h.call('PUT', '/api/claude-connector/settings', 'admin', { enabled: true })).status, 200);
  assert.equal((await rpc(t.access_token, 'tools/list')).status, 200);
});

test('without ai.connector: refused at consent and at /mcp', async () => {
  const page = await raw('GET', `/oauth/authorize?${authorizeQuery(pkce().challenge)}&hop=1`, { headers: { cookie: h.cookie('plain') } });
  assert.equal(page.status, 403);
  assert.match(page.text, /Use Archstone in Claude/);
  assert.doesNotMatch(page.text, /name="csrf"/);
  const t = await connect('rep');
  h.db.run(`UPDATE user_permissions SET allowed = 0 WHERE user_id = ? AND action = 'ai.connector'`, h.ids.rep);
  try {
    const r = await rpc(t.access_token, 'tools/list');
    assert.equal(r.status, 403);
  } finally {
    h.db.run(`UPDATE user_permissions SET allowed = 1 WHERE user_id = ? AND action = 'ai.connector'`, h.ids.rep);
  }
  // A person switched off loses access at once.
  h.db.run(`UPDATE users SET status = 'inactive' WHERE id = ?`, h.ids.rep);
  try {
    assert.equal((await rpc(t.access_token, 'tools/list')).status, 401);
  } finally {
    h.db.run(`UPDATE users SET status = 'active' WHERE id = ?`, h.ids.rep);
  }
});

test('an Origin other than Claude or the CRM is refused', async () => {
  const t = await connect('rep');
  assert.equal((await rpc(t.access_token, 'tools/list', {}, { Origin: 'https://evil.com' })).status, 403);
  assert.equal((await rpc(t.access_token, 'tools/list', {}, { Origin: 'https://claude.ai' })).status, 200);
  assert.equal((await rpc(t.access_token, 'tools/list', {}, { Origin: BASE })).status, 200);
});

test('rate limit per person: 429', async () => {
  const t = await connect('rep');
  mcp.setMcpRateLimitForTests(3);
  for (let i = 0; i < 3; i++) assert.equal((await rpc(t.access_token, 'tools/list')).status, 200);
  const r = await rpc(t.access_token, 'tools/list');
  assert.equal(r.status, 429);
  assert.equal(r.headers.get('retry-after'), '60');
});

test('long results are shortened with a note', () => {
  const big = { total: 5000, leads: Array.from({ length: 5000 }, (_, i) => ({ id: i, name: `Lead number ${i} with a longer name to fill space` })) };
  const text = mcp.capText(big);
  assert.ok(text.length <= mcp.MAX_RESULT_CHARS);
  const v = JSON.parse(text);
  assert.equal(v.truncated, true);
  assert.equal(v.result.total, 5000);
  assert.ok(oauth.readClientId(clientId));
});

test('every tools/call is logged: unknown or not-allowed names as denied, bad arguments as invalid', async () => {
  const t = await connect('rep');
  const since = h.db.get('SELECT COALESCE(MAX(id), 0) n FROM ai_tool_calls').n;
  const write = await rpc(t.access_token, 'tools/call', { name: 'assign_leads', arguments: { lead_ids: [1] } });
  assert.equal(write.data.result?.isError, true, write.text);
  const unknown = await rpc(t.access_token, 'tools/call', { name: 'no_such_tool', arguments: {} });
  assert.equal(unknown.data.result?.isError, true, unknown.text);
  const bad = await rpc(t.access_token, 'tools/call', { name: 'search_leads', arguments: { limit: 'lots' } });
  assert.equal(bad.data.result?.isError, true, bad.text);
  assert.match(bad.data.result.content[0].text, /Invalid arguments/);
  const rows = h.db.all(`SELECT tool, status, args FROM ai_tool_calls WHERE id > ? AND user_id = ? ORDER BY id`, since, h.ids.rep);
  assert.deepEqual(rows.map((r: any) => [r.tool, r.status]), [['assign_leads', 'denied'], ['no_such_tool', 'denied'], ['search_leads', 'invalid']]);
  assert.ok(rows.every((r: any) => r.args.includes('claude_connector')));
});

test('an admin can switch off an analysis tool for the connector', async () => {
  const t = await connect('admin');
  const state = await h.call('GET', '/api/ai/exec/settings', 'admin');
  assert.equal(state.status, 200, JSON.stringify(state.data));
  const listed = state.data.tools.find((x: any) => x.name === 'campaign_cost');
  assert.ok(listed, 'the Command Center lists the analysis tools');
  assert.equal(listed.kind, 'read');
  assert.equal(listed.connector_only, false, 'the in-app assistant has the analysis tools too');
  const settings = state.data.settings;
  const put = await h.call('PUT', '/api/ai/exec/settings', 'admin', { ...settings, tools: { ...settings.tools, campaign_cost: { enabled: false, roles: [] } } });
  assert.equal(put.status, 200, JSON.stringify(put.data));
  try {
    const names = ((await rpc(t.access_token, 'tools/list')).data.result.tools as any[]).map((x) => x.name);
    assert.ok(!names.includes('campaign_cost'));
    assert.ok(names.includes('campaign_results'));
    const call = await rpc(t.access_token, 'tools/call', { name: 'campaign_cost', arguments: {} });
    assert.equal(call.data.result?.isError, true, call.text);
  } finally {
    assert.equal((await h.call('PUT', '/api/ai/exec/settings', 'admin', settings)).status, 200);
  }
  const names = ((await rpc(t.access_token, 'tools/list')).data.result.tools as any[]).map((x) => x.name);
  assert.ok(names.includes('campaign_cost'));
});

test('the token endpoint needs redirect_uri for a code and client_id for a refresh', async () => {
  const { verifier, challenge } = pkce();
  const code = await getCode('rep', challenge);
  const noRedirect = await tokenWith({ grant_type: 'authorization_code', code, code_verifier: verifier, client_id: clientId });
  assert.equal(noRedirect.status, 400);
  assert.equal(noRedirect.data.error, 'invalid_request');

  const t = await connect('rep');
  const noClient = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token });
  assert.equal(noClient.status, 400);
  assert.equal(noClient.data.error, 'invalid_request');
  // A client id of the same length in characters but not in bytes is a plain invalid_grant, never a server error.
  const odd = 'é'.repeat(clientId.length);
  const wrong = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: odd });
  assert.equal(wrong.status, 400, wrong.text);
  assert.equal(wrong.data.error, 'invalid_grant');
  const revoke = await raw('POST', '/oauth/revoke', { headers: formHeaders(), body: form({ token: t.refresh_token, client_id: odd }) });
  assert.equal(revoke.status, 200);
  assert.equal((await rpc(t.access_token, 'tools/list')).status, 200, 'a revoke from another client changes nothing');
  assert.equal((await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: clientId })).status, 200);
});

test('reuse of an old refresh token is caught after a restart too', async () => {
  const t = await connect('rep');
  const r1 = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: clientId });
  assert.equal(r1.status, 200, r1.text);
  oauth.clearOauthMemoryForTests(); // what a restart forgets
  const reuse = await tokenWith({ grant_type: 'refresh_token', refresh_token: t.refresh_token, client_id: clientId });
  assert.equal(reuse.status, 400);
  assert.equal(reuse.data.error, 'invalid_grant');
  assert.equal((await rpc(r1.data.access_token, 'tools/list')).status, 401, 'the whole grant is revoked');
  assert.ok(h.db.get(`SELECT 1 x FROM audit_log WHERE action = 'ai.connector_refresh_reuse'`));
});
