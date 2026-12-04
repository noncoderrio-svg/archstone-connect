import { useCallback, useEffect, useRef, useState } from 'react';

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

const cancelled = () => new ApiError(0, 'Cancelled.');

/** Sends a request; a request stopped with its AbortSignal rejects with ApiError(0, 'Cancelled.'). */
async function send<T>(path: string, init: RequestInit, failure: string): Promise<T> {
  const signal = init.signal ?? undefined;
  if (signal?.aborted) throw cancelled();
  let res: Response;
  try {
    res = await fetch(`/api${path}`, { credentials: 'same-origin', ...init });
  } catch (e) {
    if (signal?.aborted || (e as Error)?.name === 'AbortError') throw cancelled();
    throw e;
  }
  const data = await res.json().catch(() => ({}));
  // Reading the body can be cut short by the abort too; never treat that as an empty success.
  if (signal?.aborted) throw cancelled();
  if (!res.ok) throw new ApiError(res.status, data.error ?? failure);
  return data as T;
}

function request<T>(method: string, path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
  return send<T>(path, {
    method,
    headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal,
  }, 'Something went wrong. Please try again.');
}

export const api = {
  get: <T = any>(path: string) => request<T>('GET', path),
  post: <T = any>(path: string, body: unknown = {}, signal?: AbortSignal) => request<T>('POST', path, body, signal),
  put: <T = any>(path: string, body: unknown) => request<T>('PUT', path, body),
  patch: <T = any>(path: string, body: unknown) => request<T>('PATCH', path, body),
  del: <T = any>(path: string) => request<T>('DELETE', path),
  /** Sends a file as raw bytes. */
  upload: async <T = any>(path: string, file: File) => {
    const res = await fetch(`/api${path}`, {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/octet-stream' },
      body: file,
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new ApiError(res.status, data.error ?? 'The upload failed.');
    return data as T;
  },
  /** Sends a recording as raw bytes, typed by the blob (for speech to text). */
  sendAudio: <T = any>(path: string, blob: Blob, signal?: AbortSignal) =>
    send<T>(path, {
      method: 'POST',
      headers: { 'Content-Type': blob.type || 'application/octet-stream' },
      body: blob,
      signal,
    }, 'Something went wrong. Please try again.'),
};

/** Uploads with progress, because a large brochure can take minutes on a phone. */
export function uploadWithProgress<T = any>(path: string, file: File, onProgress: (percent: number) => void) {
  return new Promise<T>((resolve, reject) => {
    const request = new XMLHttpRequest();
    request.open('POST', `/api${path}`);
    request.setRequestHeader('Content-Type', 'application/octet-stream');
    request.upload.onprogress = (e) => { if (e.lengthComputable) onProgress(Math.round((e.loaded / e.total) * 100)); };
    const failed = () => reject(new ApiError(0, 'The upload stopped. Check your connection and try again.'));
    request.onerror = failed;
    request.onabort = failed;
    request.onload = () => {
      let data: any = {};
      try { data = JSON.parse(request.responseText); } catch { /* Not JSON. */ }
      if (request.status >= 200 && request.status < 300) resolve(data);
      else reject(new ApiError(request.status, data.error ?? 'The upload failed.'));
    };
    request.send(file);
  });
}

// Live updates: the server only says "this topic changed", and pages re-fetch.
export const liveUpdates = new EventTarget();

export function connectLiveUpdates() {
  const source = new EventSource('/api/events');
  source.addEventListener('change', (e) => {
    const { topic } = JSON.parse((e as MessageEvent).data);
    liveUpdates.dispatchEvent(new CustomEvent('change', { detail: topic }));
  });
  return () => source.close();
}

export function useApi<T = any>(path: string | null, topics: string[] = []) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(Boolean(path));
  const latest = useRef(0);

  const load = useCallback(async () => {
    if (!path) return;
    const call = ++latest.current;
    try {
      const result = await api.get<T>(path);
      if (call === latest.current) {
        setData(result);
        setError('');
      }
    } catch (e) {
      if (call === latest.current) setError((e as Error).message);
    } finally {
      if (call === latest.current) setLoading(false);
    }
  }, [path]);

  useEffect(() => {
    setLoading(Boolean(path));
    void load();
  }, [load, path]);

  const topicKey = topics.join(',');
  useEffect(() => {
    if (!topicKey) return;
    const wanted = topicKey.split(',');
    const handler = (e: Event) => {
      if (wanted.includes((e as CustomEvent).detail)) void load();
    };
    liveUpdates.addEventListener('change', handler);
    return () => liveUpdates.removeEventListener('change', handler);
  }, [topicKey, load]);

  return { data, error, loading, reload: load };
}

// ---------- AI: custom commands and their runs (Release D) ----------
/** A change the AI prepared, exactly as the server built it (Release C card). */
export interface AiCardRecord { lead_id?: number; user_id?: number; name: string; from?: string; to?: string; note?: string }
export interface AiCardView {
  id: number; key: string; tool: string; label: string; summary: string; question: string; records: AiCardRecord[]; count: number;
  risk: 'normal' | 'high'; needs_reason: boolean; warnings: string[]; status: string; expires_at: string; outcome: string;
  voice_ok: boolean; needs_approval: boolean;
}
export type CommandStep =
  | { kind: 'lookup'; tool: string; args: Record<string, unknown>; label?: string }
  | { kind: 'ai'; instructions: string; tools: string[]; label?: string };
export interface CommandDef {
  name: string; triggers: string[]; description: string; instructions: string; roles: string[]; steps: CommandStep[];
  output: 'short' | 'bullets' | 'report' | 'spoken'; approval: 'employee' | 'admin'; model: 'main' | 'fast';
  max_tool_calls: number; max_changes: number; max_minutes: number;
}
/** What a test run would have asked the employee to say Yes to. Nothing was saved. */
export interface JobPreview { tool: string; summary: string; count: number; records: AiCardRecord[]; warnings: string[]; risk: string; needs_reason: boolean }
export interface JobStepView { idx: number; kind: 'lookup' | 'ai'; label: string; status: string; summary: string; error: string; preview?: JobPreview | null }
export type JobStatus = 'queued' | 'running' | 'awaiting_confirm' | 'done' | 'failed' | 'cancelled';
export interface JobView {
  id: number; title: string; command_id: number | null; status: JobStatus | string; step_index: number; step_total: number; progress: string;
  steps: JobStepView[]; final_text: string; error: string; cost_usd?: number; dry_run: boolean | number; conversation_id: number | null;
  created_at: string; started_at: string | null; finished_at: string | null; action?: AiCardView | null; user_name?: string;
}
/** A published command this person may run (GET /ai/commands/mine). */
export interface MyCommand { id: number; name: string; description: string; triggers: string[] }
/** One command as admins see it (GET /ai/commands). */
export interface CommandRow {
  id: number; name: string; status: 'draft' | 'published' | 'disabled' | string; version: number; published_version: number | null;
  tested_version: number | null; draft: CommandDef | string; published: CommandDef | string | null; updated_at: string; last_test?: JobView | null;
  /** More steps than the company's current limit: it will not run until shortened (Release E). */
  over_limit?: boolean;
}
/** A run still going: keep checking it. */
export const JOB_ACTIVE = new Set(['queued', 'running', 'awaiting_confirm']);
