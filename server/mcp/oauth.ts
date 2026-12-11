// OAuth 2.1 authorization server for the Claude connector (MCP 2025-06-18): metadata, dynamic client registration,
// sign-in and consent, tokens (PKCE S256 only) and revocation. Tokens are random and only their sha256 is stored.
// Codes live in memory for 10 minutes. Client ids are stateless: the registration itself, signed with the app's key.
import { randomBytes, createHash, timingSafeEqual } from 'node:crypto';
import express, { Router, type Request, type Response } from 'express';
import { z } from 'zod';
import { ROLE_LABELS } from '../../shared/domain.ts';
import { loadUser, userById, type SessionUser } from '../auth.ts';
import { all, get, minutesFromNow, nowIso, run } from '../db.ts';
import { audit } from '../services/core.ts';
import { signHmac, verifyHmac } from '../services/secrets.ts';
import {
  ACCESS_SECONDS, REDIRECT_ALLOWLIST, REFRESH_DAYS, SCOPES, baseUrl, esc, refusal, resourceMetadataUrl, resourceUrl, sha256,
} from './common.ts';

const CODE_MS = 10 * 60000;
const CSRF_MS = 15 * 60000;
const SESSION_COOKIE = 'archstone_session';

// ---------- Metadata ----------
export const protectedResourceMetadata = () => ({
  resource: resourceUrl(),
  authorization_servers: [baseUrl()],
  scopes_supported: [...SCOPES],
  bearer_methods_supported: ['header'],
  resource_name: 'Archstone Connect CRM (read-only)',
});

export const authorizationServerMetadata = () => ({
  issuer: baseUrl(),
  authorization_endpoint: `${baseUrl()}/oauth/authorize`,
  token_endpoint: `${baseUrl()}/oauth/token`,
  registration_endpoint: `${baseUrl()}/oauth/register`,
  revocation_endpoint: `${baseUrl()}/oauth/revoke`,
  response_types_supported: ['code'],
  grant_types_supported: ['authorization_code', 'refresh_token'],
  code_challenge_methods_supported: ['S256'],
  token_endpoint_auth_methods_supported: ['none'],
  revocation_endpoint_auth_methods_supported: ['none'],
  scopes_supported: [...SCOPES],
});

// ---------- Clients (dynamic registration, RFC 7591), stateless ----------
interface Client { name: string; redirect_uris: string[]; iat: number }

const registration = z.object({
  client_name: z.string().trim().max(100).optional(),
  redirect_uris: z.array(z.string().max(300)).min(1).max(5),
  token_endpoint_auth_method: z.string().max(40).optional(),
  grant_types: z.array(z.string().max(40)).max(5).optional(),
  response_types: z.array(z.string().max(20)).max(5).optional(),
  scope: z.string().max(200).optional(),
}).passthrough();

const clientSig = (payload: string) => signHmac(`mcp-client.${payload}`);

export function issueClientId(c: Client) {
  const payload = Buffer.from(JSON.stringify({ n: c.name, r: c.redirect_uris, iat: c.iat })).toString('base64url');
  return `${payload}.${clientSig(payload)}`;
}

/** The registration a client id stands for, or null when it was not issued by this server. */
export function readClientId(id: unknown): Client | null {
  if (typeof id !== 'string' || id.length > 2000) return null;
  const [payload, sig, extra] = id.split('.');
  if (!payload || !sig || extra !== undefined || !verifyHmac(`mcp-client.${payload}`, sig)) return null;
  try {
    const v = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    if (typeof v?.n !== 'string' || !Array.isArray(v?.r) || !v.r.every((u: unknown) => typeof u === 'string')) return null;
    return { name: v.n, redirect_uris: v.r, iat: Number(v.iat) || 0 };
  } catch {
    return null;
  }
}

// ---------- In-memory codes, used codes and retired refresh tokens ----------
interface Code { clientId: string; redirectUri: string; challenge: string; userId: number; resource: string; scope: string; expires: number }
const codes = new Map<string, Code>();
/** Codes already exchanged, kept until they would have expired: a second use revokes what the first gave. */
const usedCodes = new Map<string, { grantId: number; expires: number }>();
/**
 * Refresh tokens replaced by rotation (hash → grant). Using one again revokes the whole grant. The token a grant last
 * replaced is also kept in mcp_grants.prev_refresh_hash, so that reuse is caught after a restart too; this map adds the
 * older ones until a restart.
 */
const retiredRefresh = new Map<string, number>();
const RETIRED_MAX = 20000;

function prune() {
  const now = Date.now();
  for (const [k, v] of codes) if (v.expires < now) codes.delete(k);
  for (const [k, v] of usedCodes) if (v.expires < now) usedCodes.delete(k);
  if (codes.size > 2000) codes.clear();
  if (usedCodes.size > 5000) usedCodes.clear();
  // Maps keep insertion order: drop the oldest retired tokens, never all of them.
  for (const k of retiredRefresh.keys()) {
    if (retiredRefresh.size <= RETIRED_MAX) break;
    retiredRefresh.delete(k);
  }
}

export function clearOauthMemoryForTests() { codes.clear(); usedCodes.clear(); retiredRefresh.clear(); }

const token = () => randomBytes(32).toString('base64url');
const s256 = (verifier: string) => createHash('sha256').update(verifier).digest('base64url');
const sameText = (a: string, b: string) => {
  const x = Buffer.from(a);
  const y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
};

// ---------- CSRF for the consent form, bound to the browser session ----------
function sessionCookie(req: Request) {
  for (const part of (req.headers.cookie ?? '').split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k === SESSION_COOKIE) return v.join('=');
  }
  return '';
}
const csrfFor = (req: Request, at = Date.now()) => `${at}.${signHmac(`mcp-consent.${sha256(sessionCookie(req))}.${at}`)}`;
function csrfOk(req: Request, value: unknown) {
  if (typeof value !== 'string') return false;
  const [at, sig] = value.split('.');
  const t = Number(at);
  if (!Number.isFinite(t) || Date.now() - t > CSRF_MS || t > Date.now() + 60000 || !sig) return false;
  return verifyHmac(`mcp-consent.${sha256(sessionCookie(req))}.${t}`, sig);
}

// ---------- Plain server-rendered pages ----------
const STYLE = `body{margin:0;font-family:system-ui,sans-serif;background:#f6f5f2;color:#1c1b19}main{max-width:28rem;margin:0 auto;padding:2.5rem 1.25rem}
h1{font-size:1.35rem;margin:0 0 .75rem}p{line-height:1.5;margin:0 0 1rem}.b{display:block;width:100%;box-sizing:border-box;text-align:center;padding:.85rem 1rem;border-radius:.75rem;text-decoration:none;font-weight:600;font-size:1rem;margin-bottom:.75rem;cursor:pointer;font-family:inherit}
.p{background:#1c1b19;color:#fff;border:0}.s{border:1px solid #cfccc4;color:#1c1b19;background:#fff}.m{color:#5f5c55;font-size:.9rem}`;

function page(res: Response, status: number, title: string, body: string, extraHead = '') {
  res.status(status).setHeader('Cache-Control', 'no-store');
  // The consent form posts here and is then sent on to Claude's callback, so the form may go to Claude's addresses only.
  res.setHeader('Content-Security-Policy', `default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https://claude.ai https://claude.com; frame-ancestors 'none'; base-uri 'none'`);
  res.type('html').send(`<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">${extraHead}
<title>${esc(title)}</title><style>${STYLE}</style></head><body><main>${body}</main></body></html>`);
}
const refusePage = (res: Response, status: number, message: string) =>
  page(res, status, 'Cannot connect', `<h1>Cannot connect Claude</h1><p>${esc(message)}</p><p class="m">You can close this window.</p>`);

// ---------- The authorize request ----------
const authorizeParams = z.object({
  response_type: z.string().max(20),
  client_id: z.string().max(2000),
  redirect_uri: z.string().max(300),
  code_challenge: z.string().regex(/^[A-Za-z0-9_-]{43}$/, 'code_challenge must be an S256 challenge'),
  code_challenge_method: z.literal('S256'),
  state: z.string().max(1000).optional(),
  scope: z.string().max(200).optional(),
  resource: z.string().max(300).optional(),
});
type AuthorizeParams = z.infer<typeof authorizeParams>;
const PARAM_KEYS = ['response_type', 'client_id', 'redirect_uri', 'code_challenge', 'code_challenge_method', 'state', 'scope', 'resource'] as const;

function redirectWith(res: Response, redirectUri: string, params: Record<string, string | undefined>) {
  const url = new URL(redirectUri);
  for (const [k, v] of Object.entries(params)) if (v !== undefined) url.searchParams.set(k, v);
  res.setHeader('Cache-Control', 'no-store');
  res.redirect(302, url.toString());
}

/** Checks the request in order: the client and its redirect address first, so nothing is ever sent to an address we did not check. */
function checkAuthorize(raw: Record<string, unknown>, res: Response): AuthorizeParams | null {
  const client = readClientId(raw.client_id);
  const redirect = typeof raw.redirect_uri === 'string' ? raw.redirect_uri : '';
  if (!client) { refusePage(res, 400, 'This connection request did not come from a registered app. Start again from Claude.'); return null; }
  if (!client.redirect_uris.includes(redirect) || !(REDIRECT_ALLOWLIST as readonly string[]).includes(redirect)) {
    refusePage(res, 400, 'The return address of this request is not allowed. Start again from Claude.');
    return null;
  }
  const p = authorizeParams.safeParse(raw);
  const state = typeof raw.state === 'string' ? raw.state.slice(0, 1000) : undefined;
  if (!p.success) { redirectWith(res, redirect, { error: 'invalid_request', error_description: p.error.issues[0]?.message ?? 'Invalid request.', state }); return null; }
  if (p.data.response_type !== 'code') { redirectWith(res, redirect, { error: 'unsupported_response_type', state }); return null; }
  if (p.data.resource !== undefined && p.data.resource !== resourceUrl()) {
    redirectWith(res, redirect, { error: 'invalid_target', error_description: 'Unknown resource.', state });
    return null;
  }
  return p.data;
}

function scopeOf(requested: string | undefined) {
  const asked = (requested ?? '').split(/\s+/).filter(Boolean);
  const kept = asked.filter((s) => (SCOPES as readonly string[]).includes(s));
  return [...new Set(['crm.read', ...kept])].join(' ');
}

function hiddenFields(p: AuthorizeParams) {
  return PARAM_KEYS.map((k) => (p[k] === undefined ? '' : `<input type="hidden" name="${k}" value="${esc(p[k])}">`)).join('');
}

function authorizeGet(req: Request, res: Response) {
  const raw = Object.fromEntries(Object.entries(req.query).map(([k, v]) => [k, Array.isArray(v) ? v[0] : v]));
  const p = checkAuthorize(raw, res);
  if (!p) return;
  const user = loadUser(req);
  if (!user) {
    // The CRM's sign-in cookie is SameSite=Strict, so it is not sent on the first visit from claude.ai. One hop
    // through this site makes the visit same-site; after that, a missing cookie really means "not signed in".
    const here = new URL(`${baseUrl()}/oauth/authorize`);
    for (const k of PARAM_KEYS) if (p[k] !== undefined) here.searchParams.set(k, p[k]!);
    here.searchParams.set('hop', '1');
    const again = `/oauth/authorize${here.search}`;
    if (req.query.hop !== '1') {
      return page(res, 200, 'Archstone Connect', `<p>One moment…</p><p><a class="b s" href="${esc(again)}">Continue</a></p>`, `<meta http-equiv="refresh" content="0;url=${esc(again)}">`);
    }
    return page(res, 401, 'Sign in to Archstone Connect', `<h1>Sign in first</h1>
<p>Claude wants to read your Archstone Connect data. Sign in to the CRM in this browser first.</p>
<p>1. Open the CRM sign-in and sign in.<br>2. Come back to this page and tap "I have signed in".</p>
<a class="b p" href="/" target="_blank" rel="noopener">Open the CRM sign-in</a>
<a class="b s" href="${esc(again)}">I have signed in</a>`);
  }
  const blocked = refusal(user);
  if (blocked) return refusePage(res, 403, blocked);
  const role = ROLE_LABELS[user.role] ?? user.role;
  page(res, 200, 'Allow Claude?', `<h1>Allow Claude?</h1>
<p>Claude wants to read your Archstone Connect data as <strong>${esc(user.name)}</strong> (${esc(role)}).</p>
<p>It can only read what you can see in the CRM. It cannot change anything.</p>
<p class="m">You can disconnect at any time under My Account in the CRM.</p>
<form method="post" action="/oauth/authorize">${hiddenFields(p)}<input type="hidden" name="csrf" value="${esc(csrfFor(req))}">
<button class="b p" type="submit" name="decision" value="allow">Allow</button>
<button class="b s" type="submit" name="decision" value="deny">Deny</button></form>`);
}

function authorizePost(req: Request, res: Response) {
  const body = (req.body ?? {}) as Record<string, unknown>;
  const p = checkAuthorize(body, res);
  if (!p) return;
  const user = loadUser(req);
  if (!user) return refusePage(res, 401, 'Your CRM sign-in has ended. Start again from Claude.');
  if (!csrfOk(req, body.csrf)) return refusePage(res, 403, 'This page has expired. Start again from Claude.');
  if (body.decision !== 'allow') return redirectWith(res, p.redirect_uri, { error: 'access_denied', state: p.state });
  const blocked = refusal(user);
  if (blocked) return refusePage(res, 403, blocked);
  prune();
  const code = token();
  codes.set(code, {
    clientId: p.client_id, redirectUri: p.redirect_uri, challenge: p.code_challenge, userId: user.id,
    resource: resourceUrl(), scope: scopeOf(p.scope), expires: Date.now() + CODE_MS,
  });
  redirectWith(res, p.redirect_uri, { code, state: p.state, iss: baseUrl() });
}

// ---------- Tokens ----------
class OAuthError extends Error {
  constructor(public status: number, public code: string, message: string) { super(message); }
}

function sendTokenError(res: Response, e: OAuthError) {
  res.status(e.status).setHeader('Cache-Control', 'no-store');
  res.setHeader('Pragma', 'no-cache');
  res.json({ error: e.code, error_description: e.message });
}

const str = (v: unknown, max = 2000) => (typeof v === 'string' && v.length <= max ? v : '');

function newTokens() {
  const access = token();
  const refresh = token();
  return {
    access, refresh,
    accessHash: sha256(access), refreshHash: sha256(refresh),
    accessExpires: minutesFromNow(ACCESS_SECONDS / 60), refreshExpires: minutesFromNow(REFRESH_DAYS * 1440),
  };
}

function tokenResponse(res: Response, t: ReturnType<typeof newTokens>, scope: string) {
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Pragma', 'no-cache');
  res.json({ access_token: t.access, token_type: 'Bearer', expires_in: ACCESS_SECONDS, refresh_token: t.refresh, scope });
}

function revokeGrant(grantId: number, by: number | null) {
  run('UPDATE mcp_grants SET revoked_at = ?, revoked_by = ? WHERE id = ? AND revoked_at IS NULL', nowIso(), by, grantId);
}

function userReady(userId: number): SessionUser {
  const user = userById(userId);
  const blocked = refusal(user);
  if (blocked) throw new OAuthError(400, 'invalid_grant', blocked);
  return user!;
}

function exchangeCode(body: Record<string, unknown>, res: Response) {
  const code = str(body.code, 200);
  const clientId = str(body.client_id);
  const redirectUri = str(body.redirect_uri, 300);
  const verifier = str(body.code_verifier, 200);
  if (!code || !clientId || !verifier || !redirectUri) {
    throw new OAuthError(400, 'invalid_request', 'code, client_id, redirect_uri and code_verifier are required.');
  }
  const client = readClientId(clientId);
  if (!client) throw new OAuthError(401, 'invalid_client', 'Unknown client.');
  const used = usedCodes.get(code);
  if (used) {
    // A code used twice may have been stolen: what it gave is revoked too.
    usedCodes.delete(code);
    revokeGrant(used.grantId, null);
    audit(null, 'ai.connector_code_reuse', 'mcp_grant', used.grantId, 'An authorization code was used twice; the connection was revoked.');
    throw new OAuthError(400, 'invalid_grant', 'This code has already been used.');
  }
  const c = codes.get(code);
  codes.delete(code); // single use, whatever happens next
  if (!c || c.expires < Date.now()) throw new OAuthError(400, 'invalid_grant', 'The code is not valid or has expired.');
  if (!sameText(c.clientId, clientId)) throw new OAuthError(400, 'invalid_grant', 'The code was issued to another client.');
  if (redirectUri !== c.redirectUri) throw new OAuthError(400, 'invalid_grant', 'redirect_uri does not match.');
  if (!/^[A-Za-z0-9._~-]{43,128}$/.test(verifier) || !sameText(s256(verifier), c.challenge)) throw new OAuthError(400, 'invalid_grant', 'PKCE verification failed.');
  const resource = str(body.resource, 300);
  if (resource && resource !== c.resource) throw new OAuthError(400, 'invalid_target', 'Unknown resource.');
  const user = userReady(c.userId);
  const t = newTokens();
  const grant = run(
    `INSERT INTO mcp_grants(user_id, client_name, client_id, access_hash, access_expires_at, refresh_hash, refresh_expires_at, scope)
     VALUES(?, ?, ?, ?, ?, ?, ?, ?)`,
    user.id, (client.name || 'Claude').slice(0, 100), clientId, t.accessHash, t.accessExpires, t.refreshHash, t.refreshExpires, c.scope,
  );
  usedCodes.set(code, { grantId: grant.id, expires: c.expires });
  audit({ user: { id: user.id } }, 'ai.connector_connect', 'mcp_grant', grant.id, `Connected ${(client.name || 'Claude').slice(0, 100)} (read-only)`);
  tokenResponse(res, t, c.scope);
}

function refreshGrant(body: Record<string, unknown>, res: Response) {
  const refresh = str(body.refresh_token, 200);
  const clientId = str(body.client_id);
  if (!refresh || !clientId) throw new OAuthError(400, 'invalid_request', 'refresh_token and client_id are required.');
  const hash = sha256(refresh);
  const retired = retiredRefresh.get(hash) ?? get<{ id: number }>('SELECT id FROM mcp_grants WHERE prev_refresh_hash = ?', hash)?.id;
  if (retired !== undefined) {
    retiredRefresh.delete(hash);
    revokeGrant(retired, null);
    audit(null, 'ai.connector_refresh_reuse', 'mcp_grant', retired, 'An old refresh token was used again; the connection was revoked.');
    throw new OAuthError(400, 'invalid_grant', 'This refresh token has already been used.');
  }
  const g = get<any>('SELECT * FROM mcp_grants WHERE refresh_hash = ?', hash);
  if (!g || g.revoked_at || !g.refresh_expires_at || g.refresh_expires_at <= nowIso()) throw new OAuthError(400, 'invalid_grant', 'The refresh token is not valid.');
  if (!readClientId(clientId) || !sameText(clientId, g.client_id)) throw new OAuthError(400, 'invalid_grant', 'The refresh token was issued to another client.');
  userReady(g.user_id);
  const t = newTokens();
  run(`UPDATE mcp_grants SET access_hash = ?, access_expires_at = ?, refresh_hash = ?, refresh_expires_at = ?, prev_refresh_hash = ?
       WHERE id = ? AND refresh_hash = ?`,
    t.accessHash, t.accessExpires, t.refreshHash, t.refreshExpires, hash, g.id, hash);
  retiredRefresh.set(hash, g.id);
  tokenResponse(res, t, g.scope);
}

function tokenPost(req: Request, res: Response) {
  const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, unknown>;
  try {
    prune();
    if (body.grant_type === 'authorization_code') return exchangeCode(body, res);
    if (body.grant_type === 'refresh_token') return refreshGrant(body, res);
    throw new OAuthError(400, 'unsupported_grant_type', 'Use authorization_code or refresh_token.');
  } catch (e) {
    if (e instanceof OAuthError) return sendTokenError(res, e);
    console.error('[mcp-oauth] token request failed');
    return sendTokenError(res, new OAuthError(500, 'server_error', 'Something went wrong.'));
  }
}

/** RFC 7009: always 200, whether or not the token was known. */
function revokePost(req: Request, res: Response) {
  const body = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, unknown>;
  const value = str(body.token, 200);
  const clientId = str(body.client_id);
  if (value) {
    const hash = sha256(value);
    const g = get<any>('SELECT id, user_id, client_id FROM mcp_grants WHERE (access_hash = ? OR refresh_hash = ?) AND revoked_at IS NULL', hash, hash);
    if (g && (!clientId || (readClientId(clientId) && sameText(clientId, g.client_id)))) {
      revokeGrant(g.id, g.user_id);
      audit({ user: { id: g.user_id } }, 'ai.connector_revoke', 'mcp_grant', g.id, 'Revoked by Claude');
    }
  }
  res.setHeader('Cache-Control', 'no-store');
  res.status(200).json({});
}

function registerPost(req: Request, res: Response) {
  res.setHeader('Cache-Control', 'no-store');
  const p = registration.safeParse(req.body ?? {});
  if (!p.success) return res.status(400).json({ error: 'invalid_client_metadata', error_description: p.error.issues[0]?.message ?? 'Invalid registration.' });
  const bad = p.data.redirect_uris.find((u) => !(REDIRECT_ALLOWLIST as readonly string[]).includes(u));
  if (bad !== undefined) return res.status(400).json({ error: 'invalid_redirect_uri', error_description: 'Only Claude may connect to this CRM.' });
  if (p.data.token_endpoint_auth_method && p.data.token_endpoint_auth_method !== 'none') {
    return res.status(400).json({ error: 'invalid_client_metadata', error_description: 'Only public clients (token_endpoint_auth_method "none") are supported.' });
  }
  const iat = Math.floor(Date.now() / 1000);
  const name = (p.data.client_name || 'Claude').replace(/[\u0000-\u001f\u007f]/g, '').slice(0, 100);
  const redirect_uris = [...new Set(p.data.redirect_uris)];
  const client_id = issueClientId({ name, redirect_uris, iat });
  res.status(201).json({
    client_id, client_id_issued_at: iat, client_name: name, redirect_uris,
    token_endpoint_auth_method: 'none', grant_types: ['authorization_code', 'refresh_token'], response_types: ['code'], scope: SCOPES.join(' '),
  });
}

// ---------- The bearer check for /mcp ----------
export type BearerResult = { ok: true; user: SessionUser; grantId: number } | { ok: false; status: 401 | 403; error: string; message: string };

const lastTouched = new Map<number, number>();

export function checkBearer(header: string | undefined): BearerResult {
  const m = /^Bearer ([A-Za-z0-9._~+/-]+=*)$/.exec(header ?? '');
  if (!m) return { ok: false, status: 401, error: 'invalid_request', message: 'Sign in with Archstone Connect to use this connector.' };
  const g = get<any>('SELECT id, user_id, access_expires_at, revoked_at, last_used_at FROM mcp_grants WHERE access_hash = ?', sha256(m[1]));
  if (!g || g.revoked_at || !g.access_expires_at || g.access_expires_at <= nowIso()) {
    return { ok: false, status: 401, error: 'invalid_token', message: 'The sign-in has expired or was revoked. Connect again.' };
  }
  const user = userById(g.user_id);
  if (!user) return { ok: false, status: 401, error: 'invalid_token', message: 'This account is not active in Archstone Connect.' };
  const blocked = refusal(user);
  if (blocked) return { ok: false, status: 403, error: 'insufficient_scope', message: blocked };
  // last_used_at at most once a minute.
  const now = Date.now();
  if ((lastTouched.get(g.id) ?? 0) < now - 60000) {
    lastTouched.set(g.id, now);
    if (lastTouched.size > 10000) lastTouched.clear();
    run('UPDATE mcp_grants SET last_used_at = ? WHERE id = ?', nowIso(), g.id);
  }
  return { ok: true, user, grantId: g.id };
}

export function sendBearerError(res: Response, r: Extract<BearerResult, { ok: false }>) {
  const params = [`resource_metadata="${resourceMetadataUrl()}"`];
  // Header values must be plain ASCII: the description drops anything else (the full message is in the JSON body).
  const description = r.message.replace(/[^\x20-\x7e]/g, '').replace(/["\\]/g, '').replace(/\s+/g, ' ').trim();
  if (r.error !== 'invalid_request') params.unshift(`error="${r.error}"`, `error_description="${description}"`);
  res.status(r.status).setHeader('WWW-Authenticate', `Bearer ${params.join(', ')}`);
  res.setHeader('Cache-Control', 'no-store');
  res.json({ jsonrpc: '2.0', error: { code: -32001, message: r.message }, id: null });
}

// ---------- Connections, for Settings and My Account ----------
export function activeGrants(userId?: number) {
  return all<any>(
    `SELECT g.id, g.user_id, u.name AS user_name, u.role, g.client_name, g.created_at, g.last_used_at
     FROM mcp_grants g JOIN users u ON u.id = g.user_id
     WHERE g.revoked_at IS NULL AND g.refresh_expires_at > ?${userId ? ' AND g.user_id = ?' : ''}
     ORDER BY g.id DESC LIMIT 500`,
    nowIso(), ...(userId ? [userId] : []),
  );
}

export function revokeById(grantId: number, by: number) {
  const g = get<any>('SELECT id, user_id, revoked_at FROM mcp_grants WHERE id = ?', grantId);
  if (!g || g.revoked_at) return null;
  revokeGrant(grantId, by);
  return g as { id: number; user_id: number };
}

// ---------- Routes ----------
export const oauthRoutes = Router();
const form = express.urlencoded({ extended: false, limit: '20kb', parameterLimit: 50 });

oauthRoutes.get(['/.well-known/oauth-protected-resource', '/.well-known/oauth-protected-resource/mcp'], (_req, res) => {
  res.setHeader('Cache-Control', 'public, max-age=300');
  res.json(protectedResourceMetadata());
});
oauthRoutes.get('/.well-known/oauth-authorization-server', (_req, res) => {
  res.setHeader('Cache-Control', 'public, max-age=300');
  res.json(authorizationServerMetadata());
});
oauthRoutes.post('/oauth/register', registerPost);
oauthRoutes.get('/oauth/authorize', authorizeGet);
oauthRoutes.post('/oauth/authorize', form, authorizePost);
oauthRoutes.post('/oauth/token', form, tokenPost);
oauthRoutes.post('/oauth/revoke', form, revokePost);
