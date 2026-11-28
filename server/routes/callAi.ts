// AI on call recordings: status, settings, starting a job, reading its result, and the approval
// step. A suggested follow-up or WhatsApp message only becomes real here, when a signed-in person
// who may work the lead approves it. See docs/CALL-MODULE-PLAN.md section 5.4.
import { Router, type NextFunction, type Request, type RequestHandler, type Response } from 'express';
import { z } from 'zod';
import type { Action } from '../../shared/domain.ts';
import { HttpError, assertCan, requirePermission } from '../auth.ts';
import { all, get, nowIso, run, tx } from '../db.ts';
import { audit, broadcast, leadScope, workableLead } from '../services/core.ts';
import { aiSettings, aiStatus, jobFor, presentJob, recordingFor, requestJob, saveAiSettings, settingsBody, usageToday } from '../services/callAi.ts';
import { logActivity } from '../services/leads.ts';
import { sendText } from '../services/whatsapp.ts';

export const callAi = Router();

const id = (v: unknown) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n <= 0) throw new HttpError(400, 'Invalid id.');
  return n;
};
const anyOf = (...actions: Action[]) => (req: Request, _res: Response, next: NextFunction) => {
  if (!actions.some((a) => req.user.permissions.includes(a))) throw new HttpError(403, 'You do not have permission to do that.');
  next();
};
const parse = <T>(text: string | null | undefined, fallback: T): T => {
  try { return text ? (JSON.parse(text) as T) : fallback; } catch { return fallback; }
};

// ---------- Status and settings ----------
callAi.get('/call-ai/status', (_req, res) => {
  res.json(aiStatus());
});

callAi.get('/call-ai/settings', requirePermission('settings.manage'), (_req, res) => {
  res.json({ settings: aiSettings(), status: aiStatus() });
});

callAi.put('/call-ai/settings', requirePermission('settings.manage'), (req, res) => {
  const before = aiSettings();
  const { settings, changed } = saveAiSettings(settingsBody.parse(req.body ?? {}));
  if (changed.length) {
    audit(req, 'call_ai.settings', 'settings', 'call_ai', changed.map((k) => `${k}: ${JSON.stringify(before[k])} to ${JSON.stringify(settings[k])}`).join('; ').slice(0, 500));
    broadcast('leads');
  }
  res.json({ ok: true, settings });
});

// ---------- Jobs ----------
const start = (step: 'full' | 'transcript_only'): RequestHandler => (req, res) => {
  const recordingId = id(req.params.id);
  const { force } = z.object({ force: z.boolean().default(false) }).parse(req.body ?? {});
  requestJob(req.user, recordingId, step, force);
  const job = jobFor(recordingId)!;
  // Sending a recording to an AI service is a use of that recording, so it is on the record like a play.
  audit(req, step === 'full' ? 'call_ai.analyse' : 'call_ai.transcribe', 'call_recording', recordingId, `lead ${job.lead_id}${force ? '; run again' : ''}`);
  broadcast('leads');
  res.status(202).json({ job: presentJob(job, true) });
};
callAi.post('/call-ai/recordings/:id/analyse', start('full'));
callAi.post('/call-ai/recordings/:id/transcribe', start('transcript_only'));

// The page asks again every few seconds while a job runs. One audit line for each person and
// recording every ten minutes says the transcript was read, without filling the log.
const transcriptReads = new Map<string, number>();
function noteTranscriptRead(req: Request, recordingId: number, leadId: number) {
  const key = `${req.user.id}:${recordingId}`;
  const now = Date.now();
  if ((transcriptReads.get(key) ?? 0) > now - 10 * 60_000) return;
  if (transcriptReads.size > 5000) transcriptReads.clear();
  transcriptReads.set(key, now);
  audit(req, 'recording.transcript_read', 'call_recording', recordingId, `lead ${leadId}`);
}

callAi.get('/call-ai/recordings/:id', (req, res) => {
  const rec = recordingFor(req.user, id(req.params.id));
  const job = jobFor(rec.id);
  const canListen = req.user.permissions.includes('recording.listen');
  if (job?.transcript && canListen) noteTranscriptRead(req, rec.id, rec.lead_id);
  res.json({ job: job ? presentJob(job, canListen) : null, status: aiStatus() });
});

callAi.get('/call-ai/jobs', anyOf('settings.manage', 'recording.manage'), (req, res) => {
  const q = z.object({
    status: z.enum(['queued', 'transcribing', 'analysing', 'done', 'failed', 'skipped']).optional(),
    page: z.coerce.number().int().min(1).max(100000).default(1),
    page_size: z.coerce.number().int().min(1).max(200).default(50),
  }).parse(Object.fromEntries(Object.entries(req.query).filter(([, v]) => typeof v === 'string' && v.trim() !== '')));
  // Only jobs on leads this person may see.
  const scope = leadScope(req.user);
  const where = `a.deleted_at IS NULL AND ${scope.sql}${q.status ? ' AND a.status = ?' : ''}`;
  const params = [...scope.params, ...(q.status ? [q.status] : [])];
  const from = 'call_ai a JOIN leads l ON l.id = a.lead_id LEFT JOIN users u ON u.id = a.requested_by';
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM ${from} WHERE ${where}`, ...params)!.n;
  const rows = all<any>(
    `SELECT a.recording_id, a.lead_id, l.name AS lead_name, a.status, a.error, a.attempts, a.audio_seconds, u.name AS requested_by_name, a.created_at, a.completed_at
     FROM ${from} WHERE ${where} ORDER BY a.updated_at DESC, a.id DESC LIMIT ? OFFSET ?`,
    ...params, q.page_size, (q.page - 1) * q.page_size,
  );
  const used = usageToday();
  res.json({
    rows, total, page: q.page, page_size: q.page_size,
    usage_today: { audio_minutes: Math.ceil(used.seconds / 60), calls: used.calls, limit_minutes: aiSettings().max_minutes_per_day },
  });
});

// ---------- Approving or dismissing what the AI suggested ----------
/** The suggestion and its lead, only when this person may work that lead. */
function suggestionFor(req: Request) {
  const s = get<any>('SELECT s.* FROM call_ai_suggestions s JOIN call_ai a ON a.id = s.call_ai_id WHERE s.id = ? AND a.deleted_at IS NULL', id(req.params.id));
  if (!s) throw new HttpError(404, 'Suggestion not found.');
  let lead: any;
  try {
    lead = workableLead(req.user, s.lead_id);
  } catch (e) {
    if (e instanceof HttpError && e.status === 404) throw new HttpError(404, 'Suggestion not found.');
    throw e;
  }
  if (s.status !== 'suggested') throw new HttpError(409, 'This suggestion was already handled.');
  return { s, lead };
}

/** Marks the suggestion as decided by this person. Two people tapping at once cannot both win. */
function decide(req: Request, suggestionId: number, status: 'approved' | 'dismissed') {
  const { changes } = run(
    `UPDATE call_ai_suggestions SET status = ?, decided_by = ?, decided_at = ? WHERE id = ? AND status = 'suggested'`, status, req.user.id, nowIso(), suggestionId,
  );
  if (!changes) throw new HttpError(409, 'This suggestion was already handled.');
}

/** A date and time as the tasks table keeps it (UTC, `YYYY-MM-DD HH:MM:SS`), or null when it is not one. */
function taskTime(text: string | null | undefined) {
  const m = /^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2})(:\d{2})?/.exec((text ?? '').trim());
  if (!m) return null;
  const stored = `${m[1]} ${m[2]}${m[3] ?? ':00'}`;
  return Number.isNaN(Date.parse(`${stored.replace(' ', 'T')}Z`)) ? null : stored;
}

callAi.post('/call-ai/suggestions/:id/approve', async (req, res) => {
  const { s, lead } = suggestionFor(req);
  const payload = parse<Record<string, unknown>>(s.payload, {});

  if (s.kind === 'task') {
    const b = z.object({
      type: z.string().trim().min(2, 'Choose what the follow-up is.').max(30).optional(),
      due_at: z.string().max(40).nullish(),
      notes: z.string().max(500).optional(),
    }).parse(req.body ?? {});
    const type = b.type ?? String(payload.type ?? 'Call back');
    const due = taskTime(b.due_at ?? (typeof payload.due_at === 'string' ? payload.due_at : ''));
    if (!due) throw new HttpError(400, 'Choose a date and time.');
    const notes = (b.notes ?? String(payload.notes ?? '')).slice(0, 500);
    // The same two steps as POST /api/leads/:id/tasks: the task row, then the "Follow-up set" line on the timeline.
    const taskId = tx(() => {
      decide(req, s.id, 'approved');
      const owner = lead.owner_id ?? req.user.id;
      const task = run('INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, ?, ?, ?)', lead.id, owner, type, due, notes);
      logActivity(lead.id, 'task', `Follow-up set: ${type}`, [notes, `Suggested by AI, approved by ${req.user.name}`].filter(Boolean).join('\n'), req.user.id);
      run('UPDATE call_ai_suggestions SET result_id = ? WHERE id = ?', task.id, s.id);
      return task.id;
    });
    audit(req, 'call_ai.suggestion_approved', 'call_ai_suggestion', s.id, `task ${taskId} on lead ${lead.id}: ${type}, due ${due}`);
    broadcast('leads');
    return void res.status(201).json({ ok: true, result_id: taskId });
  }

  assertCan(req.user, 'whatsapp.send');
  const { body } = z.object({ body: z.string().trim().min(1, 'Write the message first.').max(4096) }).parse(req.body ?? {});
  // Taken first, so a second tap cannot send the message twice. Given back if the send is refused.
  decide(req, s.id, 'approved');
  let message: any;
  try {
    // The existing WhatsApp path, with all its rules: opt-out, do-not-contact and the 24-hour window.
    message = await sendText(lead, body, req.user.id);
  } catch (e) {
    run(`UPDATE call_ai_suggestions SET status = 'suggested', decided_by = NULL, decided_at = NULL WHERE id = ?`, s.id);
    throw e;
  }
  run('UPDATE call_ai_suggestions SET result_id = ? WHERE id = ?', message.id, s.id);
  audit(req, 'call_ai.suggestion_approved', 'call_ai_suggestion', s.id, `whatsapp message ${message.id} to lead ${lead.id}; ${body === String(payload.body ?? '').trim() ? 'sent as drafted' : 'edited before sending'}`);
  broadcast('leads');
  // In demo mode no WhatsApp number is connected and the message is only a sample; the screen must say so.
  res.status(201).json({ ok: true, result_id: message.id, simulated: Boolean(message.simulated) });
});

callAi.post('/call-ai/suggestions/:id/dismiss', (req, res) => {
  const { s, lead } = suggestionFor(req);
  decide(req, s.id, 'dismissed');
  audit(req, 'call_ai.suggestion_dismissed', 'call_ai_suggestion', s.id, `${s.kind} on lead ${lead.id}`);
  broadcast('leads');
  res.json({ ok: true });
});
