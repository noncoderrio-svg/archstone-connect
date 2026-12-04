// One shape for talking to Claude or Gemini with tools, so the orchestrator does not care which AI answers.
// Keys come from config (filled from the encrypted connections store); they never leave the server.
import Anthropic from '@anthropic-ai/sdk';
import { config } from '../../config.ts';

export type ProviderName = 'claude' | 'gemini';

/** A tool as the AI sees it: name, what it does, and a plain JSON schema for its arguments. */
export interface ToolSpec { name: string; description: string; schema: Record<string, unknown> }
export interface ToolCall { id: string; name: string; args: Record<string, unknown> }
export interface ToolResult { id: string; name: string; content: string; isError: boolean }

/** A conversation turn, stored on the server. `raw` keeps the provider's own blocks so they go back unchanged. */
export type Turn =
  | { role: 'user'; text: string }
  | { role: 'assistant'; text: string; calls: ToolCall[]; provider: ProviderName; raw: unknown }
  | { role: 'tool'; results: ToolResult[] };

/** Tokens used. `audioInput` (spoken audio sent in) is counted apart from `input` and priced on its own. */
export interface Usage { input: number; output: number; cacheRead: number; cacheWrite: number; audioInput?: number }
export interface ModelReply {
  provider: ProviderName;
  model: string;
  text: string;
  calls: ToolCall[];
  raw: unknown;
  stop: 'end' | 'tool' | 'max_tokens' | 'refusal' | 'other';
  usage: Usage;
}

export interface ModelRequest {
  system: string;
  tools: ToolSpec[];
  turns: Turn[];
  model: string;
  effort: 'low' | 'medium' | 'high';
  maxTokens: number;
  /** Release G: 'none' turns the tools off for this call, so the AI must answer in words (the forced final answer). */
  toolChoice?: 'auto' | 'none';
  /** Release G: this call's own time limit in ms (a question's calls get at most 30 s; command steps keep the default). */
  timeoutMs?: number;
  /** Cancels the call (the person pressed Stop or left). See withSignal: kept out of copies of the request. */
  signal?: AbortSignal;
}

/**
 * Adds a cancel signal to a request without making it an own enumerable field, so copies of the request
 * (structuredClone, JSON) still work: an AbortSignal cannot be cloned.
 */
export function withSignal<T extends object>(req: T, signal?: AbortSignal): T & { signal?: AbortSignal } {
  if (signal) Object.defineProperty(req, 'signal', { value: signal, enumerable: false, configurable: true });
  return req;
}

const CANCELLED = () => new ProviderError('Cancelled.', false, 499);

export interface Provider { name: ProviderName; ready: () => boolean; call: (req: ModelRequest) => Promise<ModelReply> }

/** A provider failure. `fallback`: the other AI may still answer (key refused, rate limit, outage, timeout). */
export class ProviderError extends Error {
  constructor(message: string, public fallback: boolean, public status = 502) { super(message); }
}

/** Default time limit for one AI call (command steps). Questions pass their own, shorter one (CALL_TIMEOUT_MS). */
const TIMEOUT_MS = 90_000;
/** Release G: one AI call inside a question gets at most this long. */
export const CALL_TIMEOUT_MS = 30_000;
const timeoutOf = (req: ModelRequest) => (req.timeoutMs && req.timeoutMs > 0 ? Math.min(req.timeoutMs, TIMEOUT_MS) : TIMEOUT_MS);

// ---------- Claude ----------
type Block = Record<string, any>;

function claudeMessages(turns: Turn[]) {
  const out: { role: 'user' | 'assistant'; content: Block[] }[] = [];
  const push = (role: 'user' | 'assistant', blocks: Block[]) => {
    const last = out[out.length - 1];
    if (last && last.role === role) last.content.push(...blocks);
    else out.push({ role, content: blocks });
  };
  for (const t of turns) {
    if (t.role === 'user') push('user', [{ type: 'text', text: t.text }]);
    else if (t.role === 'tool') {
      push('user', t.results.map((r) => ({ type: 'tool_result', tool_use_id: r.id, content: r.content, ...(r.isError ? { is_error: true } : {}) })));
    } else if (t.provider === 'claude' && Array.isArray(t.raw)) {
      // An empty reply (a refusal can be empty, or hold only fallback markers) is skipped: the API rejects it.
      if ((t.raw as Block[]).some((b) => b.type !== 'fallback')) push('assistant', structuredClone(t.raw as Block[]));
    } else {
      // Written by Gemini: rebuild as plain text and tool-use blocks.
      const blocks: Block[] = [];
      if (t.text) blocks.push({ type: 'text', text: t.text });
      for (const c of t.calls) blocks.push({ type: 'tool_use', id: c.id, name: c.name, input: c.args });
      if (blocks.length) push('assistant', blocks);
    }
  }
  // Cache everything up to the newest message, so the next step of this answer reads it from the cache.
  const last = out[out.length - 1];
  if (last?.role === 'user' && last.content.length) last.content[last.content.length - 1] = { ...last.content[last.content.length - 1], cache_control: { type: 'ephemeral' } };
  return out;
}

const supportsEffort = (model: string) => /opus|sonnet/.test(model);

export const claudeProvider: Provider = {
  name: 'claude',
  ready: () => Boolean(config.anthropic.key),
  async call(req) {
    const client = new Anthropic({ apiKey: config.anthropic.key, timeout: timeoutOf(req), maxRetries: 1 });
    const tools = req.tools.map((t, i) => ({
      name: t.name, description: t.description, input_schema: t.schema as any,
      ...(i === req.tools.length - 1 ? { cache_control: { type: 'ephemeral' as const } } : {}),
    }));
    let res: any;
    try {
      res = await client.beta.messages.create({
        model: req.model,
        max_tokens: req.maxTokens,
        // When the chosen model declines for policy reasons, Anthropic retries on its default fallback model itself.
        // (Overload and rate limits are not covered; those go to the Gemini backup instead.)
        betas: ['server-side-fallback-2026-07-01'],
        fallbacks: 'default',
        system: [{ type: 'text', text: req.system, cache_control: { type: 'ephemeral' } }],
        // A command step may offer no tools at all (it only writes the answer); chat always offers some.
        ...(tools.length ? { tools } : {}),
        // The forced final answer: tools stay described (the history holds tool calls) but may not be used.
        ...(tools.length && req.toolChoice === 'none' ? { tool_choice: { type: 'none' } } : {}),
        messages: claudeMessages(req.turns) as any,
        ...(supportsEffort(req.model) ? { output_config: { effort: req.effort } } : {}),
      } as any, req.signal ? { signal: req.signal } : undefined);
    } catch (e) {
      if (req.signal?.aborted) throw CANCELLED();
      throw claudeError(e);
    }
    const { raw: content, after } = afterFallback(res.content ?? []);
    const text = after.filter((b) => b.type === 'text').map((b) => b.text).join('').trim();
    const calls = after.filter((b) => b.type === 'tool_use').map((b) => ({ id: b.id, name: b.name, args: (b.input ?? {}) as Record<string, unknown> }));
    const stop = res.stop_reason === 'tool_use' ? 'tool' : res.stop_reason === 'end_turn' || res.stop_reason === 'stop_sequence' ? 'end'
      : res.stop_reason === 'max_tokens' ? 'max_tokens' : res.stop_reason === 'refusal' ? 'refusal' : 'other';
    const u = res.usage ?? {};
    return {
      provider: 'claude', model: res.model ?? req.model, text, calls, raw: content, stop,
      usage: { input: u.input_tokens ?? 0, output: u.output_tokens ?? 0, cacheRead: u.cache_read_input_tokens ?? 0, cacheWrite: u.cache_creation_input_tokens ?? 0 },
    };
  },
};

/**
 * After a server-side fallback hop the reply holds `fallback` blocks. Only what follows the last one is the answer.
 * Sent back, the turn keeps text and fallback blocks, drops thinking and tool calls from before the last hop
 * (Anthropic's "continuing the conversation" rules), and keeps everything after it. Those dropped calls are never run.
 */
export function afterFallback(content: Block[]): { raw: Block[]; after: Block[] } {
  const last = content.map((b) => b.type).lastIndexOf('fallback');
  if (last < 0) return { raw: content, after: content };
  const before = content.slice(0, last).filter((b) => b.type === 'text' || b.type === 'fallback');
  return { raw: [...before, ...content.slice(last)], after: content.slice(last + 1) };
}

function claudeError(e: unknown): ProviderError {
  if (e instanceof Anthropic.APIUserAbortError || (e as Error)?.name === 'AbortError') return CANCELLED();
  if (e instanceof Anthropic.AuthenticationError) return new ProviderError('Claude refused the API key. Check it in Settings → Integrations.', true);
  if (e instanceof Anthropic.PermissionDeniedError) return new ProviderError('This Claude key may not use the chosen model.', true);
  if (e instanceof Anthropic.NotFoundError) return new ProviderError('Claude does not know the chosen model name. Check it in the AI Command Center.', true);
  if (e instanceof Anthropic.RateLimitError) return new ProviderError('Claude is busy (rate limit). Try again in a minute.', true, 429);
  if (e instanceof Anthropic.APIConnectionTimeoutError) return new ProviderError('Claude took too long to answer.', true, 504);
  if (e instanceof Anthropic.APIConnectionError) return new ProviderError('Could not reach Claude.', true);
  // No credit left is an account problem, not a bad request: the other AI may still answer.
  const status = (e as { status?: number })?.status;
  const kind = (e as { error?: { error?: { type?: string } } })?.error?.error?.type;
  if (status === 402 || kind === 'billing_error' || (status === 400 && /credit balance/i.test(String((e as Error)?.message)))) {
    return new ProviderError('The Claude account has no credit left. Top it up in the Anthropic console.', true, 402);
  }
  if (e instanceof Anthropic.BadRequestError) return new ProviderError('Claude could not read this request.', false);
  if (e instanceof Anthropic.APIError) return new ProviderError('Claude had a problem answering.', (e.status ?? 500) >= 500);
  return new ProviderError('Claude had a problem answering.', true);
}

// ---------- Gemini ----------
// Gemini accepts a subset of JSON schema; keep only the parts it understands.
function geminiSchema(s: any): any {
  if (!s || typeof s !== 'object') return s;
  const out: any = {};
  for (const key of ['type', 'description', 'enum', 'minimum', 'maximum', 'required']) if (s[key] !== undefined) out[key] = s[key];
  if (s.properties) out.properties = Object.fromEntries(Object.entries(s.properties).map(([k, v]) => [k, geminiSchema(v)]));
  if (s.items) out.items = geminiSchema(s.items);
  return out;
}

function geminiContents(turns: Turn[]) {
  const out: { role: 'user' | 'model'; parts: Block[] }[] = [];
  const push = (role: 'user' | 'model', parts: Block[]) => {
    const last = out[out.length - 1];
    if (last && last.role === role) last.parts.push(...parts);
    else out.push({ role, parts });
  };
  for (const t of turns) {
    if (t.role === 'user') push('user', [{ text: t.text }]);
    else if (t.role === 'tool') push('user', t.results.map((r) => ({ functionResponse: { id: r.id, name: r.name, response: r.isError ? { error: r.content } : { result: r.content } } })));
    else if (t.provider === 'gemini' && Array.isArray(t.raw)) { if ((t.raw as Block[]).length) push('model', structuredClone(t.raw as Block[])); }
    else {
      const parts: Block[] = [];
      if (t.text) parts.push({ text: t.text });
      // Calls written by another AI carry no Gemini thought signature; Google documents this marker for that case.
      for (const c of t.calls) parts.push({ functionCall: { id: c.id, name: c.name, args: c.args }, thoughtSignature: 'skip_thought_signature_validator' });
      if (parts.length) push('model', parts);
    }
  }
  return out;
}

export const geminiProvider: Provider = {
  name: 'gemini',
  ready: () => Boolean(config.gemini.key),
  async call(req) {
    const model = config.gemini.model;
    let res: Response;
    try {
      res = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'x-goog-api-key': config.gemini.key },
        body: JSON.stringify({
          systemInstruction: { parts: [{ text: req.system }] },
          contents: geminiContents(req.turns),
          tools: req.tools.length ? [{ functionDeclarations: req.tools.map((t) => {
            // Gemini rejects an object schema with no properties, so a tool without arguments sends none.
            const params = geminiSchema(t.schema);
            return { name: t.name, description: t.description, ...(params.properties && Object.keys(params.properties).length ? { parameters: params } : {}) };
          }) }] : undefined,
          ...(req.tools.length && req.toolChoice === 'none' ? { toolConfig: { functionCallingConfig: { mode: 'NONE' } } } : {}),
          generationConfig: { temperature: 0.3, maxOutputTokens: req.maxTokens },
        }),
        signal: req.signal ? AbortSignal.any([AbortSignal.timeout(timeoutOf(req)), req.signal]) : AbortSignal.timeout(timeoutOf(req)),
      });
    } catch (e) {
      if (req.signal?.aborted) throw CANCELLED();
      throw new ProviderError((e as Error).name === 'TimeoutError' ? 'Gemini took too long to answer.' : 'Could not reach Gemini.', true, 504);
    }
    if (!res.ok) {
      const status = res.status;
      if (status === 400) {
        // Google answers a bad or expired key, and an unsupported region, with 400 too.
        const b: any = await res.json().catch(() => null);
        const reasons = ((b?.error?.details ?? []) as { reason?: string }[]).map((d) => d.reason);
        if (reasons.includes('API_KEY_INVALID') || reasons.includes('API_KEY_EXPIRED')) throw new ProviderError('Gemini refused the API key. Check it in Settings → Integrations.', true);
        if (b?.error?.status === 'FAILED_PRECONDITION') throw new ProviderError('Gemini is not available for this account or region.', true);
        throw new ProviderError('Gemini could not read this request.', false);
      }
      if (status === 401 || status === 403) throw new ProviderError('Gemini refused the API key. Check it in Settings → Integrations.', true);
      if (status === 404) throw new ProviderError('Gemini does not know the chosen model name.', true);
      if (status === 429) throw new ProviderError('Gemini is busy (rate limit). Try again in a minute.', true, 429);
      throw new ProviderError('Gemini had a problem answering.', true);
    }
    let body: any;
    try {
      body = await res.json();
    } catch (e) {
      if (req.signal?.aborted) throw CANCELLED();
      throw new ProviderError('Gemini had a problem answering.', true);
    }
    const cand = body.candidates?.[0];
    const parts: Block[] = cand?.content?.parts ?? [];
    const text = parts.filter((p) => typeof p.text === 'string' && !p.thought).map((p) => p.text).join('').trim();
    const calls = parts.filter((p) => p.functionCall).map((p, i) => ({ id: String(p.functionCall.id ?? `g${Date.now().toString(36)}_${i}`), name: String(p.functionCall.name), args: (p.functionCall.args ?? {}) as Record<string, unknown> }));
    // Keep our ids on the stored parts so the replies match when this history is sent back.
    let n = 0;
    const raw = parts.map((p) => (p.functionCall ? { ...p, functionCall: { ...p.functionCall, id: calls[n++].id } } : p));
    const reason = String(cand?.finishReason ?? '');
    const stop = calls.length ? 'tool' : reason === 'STOP' ? 'end' : reason === 'MAX_TOKENS' ? 'max_tokens'
      : ['SAFETY', 'PROHIBITED_CONTENT', 'BLOCKLIST', 'RECITATION'].includes(reason) || body.promptFeedback?.blockReason ? 'refusal' : 'other';
    const u = body.usageMetadata ?? {};
    const cached = u.cachedContentTokenCount ?? 0;
    return {
      provider: 'gemini', model, text, calls, raw, stop,
      usage: { input: Math.max(0, (u.promptTokenCount ?? 0) - cached), output: (u.candidatesTokenCount ?? 0) + (u.thoughtsTokenCount ?? 0), cacheRead: cached, cacheWrite: 0 },
    };
  },
};

// ---------- Choice ----------
let overrides: Partial<Record<ProviderName, Provider>> = {};
/** Tests swap in scripted providers, so no real AI is called and nothing is paid. */
export function setTestProviders(p: Partial<Record<ProviderName, Provider>>) { overrides = p; }
export const providerFor = (name: ProviderName): Provider => overrides[name] ?? (name === 'claude' ? claudeProvider : geminiProvider);
