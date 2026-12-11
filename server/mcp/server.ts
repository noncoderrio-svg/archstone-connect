// The Claude connector's MCP endpoint (POST /mcp, stateless: a new server and transport per request).
// Read-only: the in-app assistant's look-up tools plus the shared analysis tools, chosen per person exactly as the
// assistant chooses them (toolAllowed). Never a change tool. Every call runs as the signed-in CRM person and is logged.
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js';
import { CallToolRequestSchema, ListToolsRequestSchema } from '@modelcontextprotocol/sdk/types.js';
import { Router, type Request, type Response } from 'express';
import type { SessionUser } from '../auth.ts';
import { HttpError } from '../auth.ts';
import { run } from '../db.ts';
import { ANALYSIS_TOOLS } from '../services/analysis/index.ts';
import { forAi, storedArgs } from '../services/aiExec/scrub.ts';
import { execSettings } from '../services/aiExec/settings.ts';
import { TOOLS, toolAllowed, type ReadTool } from '../services/aiExec/tools.ts';
import { allowedOrigins } from './common.ts';
import { checkBearer, sendBearerError } from './oauth.ts';

export const MAX_RESULT_CHARS = 100_000;
const CHANNEL = 'claude_connector';

const INSTRUCTIONS = `Archstone Connect is a real-estate sales CRM used in India. These tools are read-only and run as the signed-in
CRM person: they see only what that person may see in the CRM, and phone numbers and emails are never returned.
Dates are India business days (YYYY-MM-DD, IST). Campaign tools return the exact campaign, ad set and ad names and any
stored Meta ids, so results can be matched with the Meta Ads connector's figures.`;

/** Every read tool, assistant look-ups first. A name used twice keeps the first. Change tools are never included. */
export function connectorTools(): ReadTool[] {
  const seen = new Set<string>();
  const out: ReadTool[] = [];
  for (const t of [...TOOLS, ...ANALYSIS_TOOLS] as { kind: string }[]) {
    if (t.kind !== 'read') continue;
    const tool = t as ReadTool;
    if (seen.has(tool.name)) continue;
    seen.add(tool.name);
    out.push(tool);
  }
  return out;
}

/** The tools this person may use now, decided exactly like the in-app assistant. */
export function toolsFor(user: SessionUser): ReadTool[] {
  const s = execSettings();
  return connectorTools().filter((t) => !toolAllowed(user, t, s));
}

/** Long results are shortened (lists first), never cut mid-way, with a note saying so. */
export function capText(value: unknown): string {
  let text = JSON.stringify(value ?? null);
  if (text.length <= MAX_RESULT_CHARS) return text;
  for (const n of [200, 100, 50, 25, 12, 6, 3]) {
    const shrink = (v: any): any => {
      if (Array.isArray(v)) return v.length > n ? [...v.slice(0, n).map(shrink), `… ${v.length - n} more not shown`] : v.map(shrink);
      if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, shrink(x)]));
      if (typeof v === 'string' && v.length > 2000) return `${v.slice(0, 2000)}…`;
      return v;
    };
    text = JSON.stringify({ note: 'The result was too long and lists were shortened. Ask a narrower question for the rest.', truncated: true, result: shrink(value) });
    if (text.length <= MAX_RESULT_CHARS) return text;
  }
  return JSON.stringify({ error: 'The result was too large. Ask a narrower question, e.g. with a project, a person or a date range.', truncated: true });
}

function logCall(user: SessionUser, tool: string, args: unknown, status: string, error: string, rows: number | null, ms: number) {
  try {
    // Arguments are scrubbed like the in-app assistant's; the channel is kept with them. Never the token.
    const stored = storedArgs({ via: CHANNEL, ...(args && typeof args === 'object' ? args as object : {}) });
    run('INSERT INTO ai_tool_calls(conversation_id, user_id, tool, args, status, error, result_rows, duration_ms) VALUES(?,?,?,?,?,?,?,?)',
      null, user.id, tool.slice(0, 60), stored, status, error.slice(0, 500), rows, ms);
  } catch {
    console.error('[mcp] could not log a tool call');
  }
}

type CallResult = { content: { type: 'text'; text: string }[]; isError?: boolean };
const NOT_AVAILABLE = 'This tool is not available to you in Archstone Connect.';

/**
 * One tools/call, start to end, logged whatever happens: an unknown or not-allowed name ('denied'), arguments that fail
 * the tool's zod check ('invalid'), a failure ('error') or a result ('ok'). The SDK's own handler is replaced so that
 * nothing is refused before it reaches the log.
 */
export async function callTool(user: SessionUser, allowed: Map<string, ReadTool>, name: unknown, args: unknown): Promise<CallResult> {
  const started = Date.now();
  const toolName = typeof name === 'string' ? name : '';
  let status = 'ok';
  let error = '';
  let rows: number | null = null;
  try {
    const tool = allowed.get(toolName);
    if (!tool) { status = 'denied'; throw new HttpError(403, NOT_AVAILABLE); }
    // Checked again at the moment of the call: a switch or permission may have changed since tools/list.
    const blocked = toolAllowed(user, tool, execSettings());
    if (blocked) { status = 'denied'; throw new HttpError(403, blocked); }
    const parsed = tool.args.safeParse(args ?? {});
    if (!parsed.success) {
      status = 'invalid';
      throw new HttpError(400, `Invalid arguments: ${parsed.error.issues.map((i) => `${i.path.join('.') || 'input'} ${i.message}`).join('; ')}`);
    }
    const data = await tool.run(user, parsed.data);
    rows = Array.isArray((data as any)?.leads) ? (data as any).leads.length : null;
    return { content: [{ type: 'text', text: capText(forAi(data)) }] };
  } catch (e) {
    if (status === 'ok') status = 'error';
    error = e instanceof HttpError ? e.message : 'The CRM could not run this look-up.';
    if (!(e instanceof HttpError)) console.error('[mcp] tool failed', toolName.slice(0, 60));
    return { content: [{ type: 'text', text: error }], isError: true };
  } finally {
    logCall(user, toolName || '(none)', args, status, error, rows, Date.now() - started);
  }
}

export function buildServer(user: SessionUser) {
  const server = new McpServer({ name: 'archstone-connect', title: 'Archstone Connect CRM', version: '1.0.0' }, { instructions: INSTRUCTIONS });
  const allowed = new Map<string, ReadTool>();
  for (const tool of toolsFor(user)) {
    allowed.set(tool.name, tool);
    // Registered for tools/list (name, title, the real input schema, annotations). Calls go through callTool below.
    server.registerTool(tool.name, {
      title: tool.label,
      description: tool.description,
      inputSchema: tool.args,
      annotations: { title: tool.label, readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false },
    }, (args: unknown) => callTool(user, allowed, tool.name, args));
  }
  if (allowed.size === 0) {
    server.server.registerCapabilities({ tools: {} });
    server.server.setRequestHandler(ListToolsRequestSchema, () => ({ tools: [] }));
  }
  server.server.setRequestHandler(CallToolRequestSchema, (request) =>
    callTool(user, allowed, request.params.name, request.params.arguments));
  return server;
}

// ---------- Per-person rate limit (in memory) ----------
let perMinute = 60;
const calls = new Map<number, { count: number; resets: number }>();
export function setMcpRateLimitForTests(n: number) { perMinute = n; calls.clear(); }
export function clearMcpRateLimits() { calls.clear(); }
function overLimit(userId: number) {
  const now = Date.now();
  const e = calls.get(userId);
  if (!e || e.resets < now) {
    if (calls.size > 5000) calls.clear();
    calls.set(userId, { count: 1, resets: now + 60000 });
    return false;
  }
  e.count += 1;
  return e.count > perMinute;
}

const rpcError = (res: Response, status: number, message: string) =>
  res.status(status).setHeader('Cache-Control', 'no-store').json({ jsonrpc: '2.0', error: { code: -32000, message }, id: null });

async function handlePost(req: Request, res: Response) {
  const origin = req.get('origin');
  if (origin && !allowedOrigins().includes(origin)) return rpcError(res, 403, 'This origin may not use the connector.');
  const auth = checkBearer(req.get('authorization'));
  if (!auth.ok) return sendBearerError(res, auth);
  if (overLimit(auth.user.id)) {
    res.setHeader('Retry-After', '60');
    return rpcError(res, 429, 'Too many requests. Please wait a minute.');
  }
  const server = buildServer(auth.user);
  const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
  res.on('close', () => { void transport.close(); void server.close(); });
  try {
    await server.connect(transport);
    await transport.handleRequest(req, res, req.body);
  } catch {
    console.error('[mcp] request failed');
    if (!res.headersSent) rpcError(res, 500, 'Something went wrong. Please try again.');
  }
}

export const mcpRoutes = Router();
mcpRoutes.post('/mcp', (req, res) => {
  handlePost(req, res).catch(() => {
    console.error('[mcp] request failed');
    if (!res.headersSent) rpcError(res, 500, 'Something went wrong. Please try again.');
  });
});
mcpRoutes.all('/mcp', (_req, res) => {
  res.setHeader('Allow', 'POST');
  rpcError(res, 405, 'Method not allowed. This connector answers POST only.');
});
