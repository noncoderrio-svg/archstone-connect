// Release G: asks the assistant through POST /api/ai/converse/stream, so the panel can show each look-up as it starts
// ("Checking follow-ups…"). The final `done` event carries exactly what POST /api/ai/converse returns. If the stream
// cannot be used (an older server or a proxy that breaks it) the normal JSON route answers. Once the server has started
// an event stream it is already answering, so a dropped stream is an error and the question is never asked twice.
import { ApiError, api } from './api.ts';
import { parseSse } from './assistantLogic.ts';

const cancelled = () => new ApiError(0, 'Cancelled.');
/** Statuses that mean "no stream here", not "your question was refused". */
const NO_STREAM = new Set([404, 405, 501, 502, 503, 504]);

class NoStream extends Error {}

export async function converseStream<T = any>(body: unknown, signal: AbortSignal, onStep: (label: string) => void): Promise<T> {
  try {
    return await readStream<T>(body, signal, onStep);
  } catch (e) {
    if (!(e instanceof NoStream)) throw e;
    if (signal.aborted) throw cancelled();
    return api.post<T>('/ai/converse', body, signal);
  }
}

async function readStream<T>(body: unknown, signal: AbortSignal, onStep: (label: string) => void): Promise<T> {
  if (signal.aborted) throw cancelled();
  let res: Response;
  try {
    res = await fetch('/api/ai/converse/stream', {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify(body),
      signal,
    });
  } catch (e) {
    if (signal.aborted || (e as Error)?.name === 'AbortError') throw cancelled();
    throw new NoStream();
  }
  const type = res.headers.get('content-type') ?? '';
  if (!res.ok) {
    if (NO_STREAM.has(res.status) && !type.includes('json')) throw new NoStream();
    const data = await res.json().catch(() => null) as { error?: string } | null;
    if (signal.aborted) throw cancelled();
    if (!data && NO_STREAM.has(res.status)) throw new NoStream();
    throw new ApiError(res.status, data?.error ?? 'Something went wrong. Please try again.');
  }
  if (!type.includes('text/event-stream') || !res.body) {
    // Not a stream (e.g. a proxy answered): nothing was started on our side we can follow.
    if (type.includes('json')) {
      const data = await res.json().catch(() => null);
      if (signal.aborted) throw cancelled();
      if (data && typeof data === 'object' && 'conversation_id' in data) return data as T;
    }
    throw new NoStream();
  }

  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    for (;;) {
      let chunk: ReadableStreamReadResult<Uint8Array>;
      try {
        chunk = await reader.read();
      } catch (e) {
        if (signal.aborted) throw cancelled();
        throw new ApiError(503, 'The connection dropped before the answer came. Please ask again.');
      }
      if (signal.aborted) throw cancelled();
      if (chunk.done) buffer += decoder.decode();
      else buffer += decoder.decode(chunk.value, { stream: true });
      const { events, rest } = parseSse(chunk.done ? `${buffer}\n\n` : buffer);
      buffer = rest;
      for (const ev of events) {
        let data: any = null;
        try { data = ev.data ? JSON.parse(ev.data) : null; } catch { data = null; }
        if (ev.event === 'step') { if (data && typeof data.label === 'string' && data.label.trim()) onStep(data.label.trim()); }
        else if (ev.event === 'done') { if (data && typeof data === 'object') return data as T; throw new ApiError(500, 'The answer could not be read. Please ask again.'); }
        else if (ev.event === 'error') throw new ApiError(Number(data?.status) || 500, typeof data?.error === 'string' && data.error ? data.error : 'Something went wrong. Please try again.');
      }
      if (chunk.done) break;
    }
  } finally {
    try { reader.releaseLock(); } catch { /* Already released. */ }
  }
  throw new ApiError(503, 'The connection dropped before the answer came. Please ask again.');
}
