// AI on call recordings: status, settings, starting a job, reading its result, and the approval
// step. A suggested follow-up or WhatsApp message only becomes real here, when a signed-in person
// who may work the lead approves it. See docs/CALL-MODULE-PLAN.md section 5.4.
import { Router, type NextFunction, type Request, type RequestHandler, type Response } from 'express';
import { z } from 'zod';
import { CALL_INTEREST, CALL_QUALIFICATIONS, isManager, type Action } from '../../shared/domain.ts';
import { HttpError, assertCan, requirePermission } from '../auth.ts';
import { all, get, nowIso, run, tx } from '../db.ts';
import { audit, broadcast } from '../services/core.ts';
import {
  aiSettings, aiStatus, deriveRealEstateIntelligence, jobFor, parseBudgetLakhs, presentJob, recordingFor, requestJob, saveAiSettings, settingsBody, tidyAnalysis, usageToday,
  type Analysis, type Transcript,
} from '../services/callAi.ts';
import { logActivity } from '../services/leads.ts';
import { mayListen } from '../services/recordings.ts';
import { suggestTemperature } from '../services/scoring.ts';
import { takesFollowUp } from '../services/leadWrites.ts';
import { canSeeWork, isShared, leadView, partFor, partLead, personSql, updatePart, workLead, workSql, type PartFields } from '../services/sharedLeads.ts';
import { assertChat, sendText } from '../services/whatsapp.ts';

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
  res.status(202).json({ job: presentJob(job, true, req.user) });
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
  const canListen = mayListen(req.user, rec);
  if (job?.transcript && canListen) noteTranscriptRead(req, rec.id, rec.lead_id);
  res.json({ job: job ? presentJob(job, canListen, req.user) : null, status: aiStatus() });
});

const QUAL_KEYS = CALL_QUALIFICATIONS.map((q) => q[0]) as [(typeof CALL_QUALIFICATIONS)[number][0], ...(typeof CALL_QUALIFICATIONS)[number][0][]];
const editSummaryBody = z.object({
  summary: z.string().trim().min(3, 'Enter a summary of at least 3 characters.').max(600),
  requirement: z.string().trim().max(500).optional(),
  budget: z.string().trim().max(200).optional(),
  location_preference: z.string().trim().max(200).optional(),
  unit_type: z.string().trim().max(200).optional(),
  purchase_timeline: z.string().trim().max(200).optional(),
  qualification: z.enum(QUAL_KEYS).optional(),
  interest_level: z.enum(CALL_INTEREST).optional(),
});

/**
 * Allows managers (or staff with recording.manage / calls.monitor) to edit an AI-generated call summary
 * while preserving the original AI summary and recording who edited it.
 */
callAi.patch('/call-ai/recordings/:id', (req, res) => {
  if (!isManager(req.user.role) && !req.user.permissions.includes('recording.manage') && !req.user.permissions.includes('calls.monitor')) {
    throw new HttpError(403, 'Only managers can edit AI call summaries.');
  }
  const rec = recordingFor(req.user, id(req.params.id));
  const job = jobFor(rec.id);
  if (!job || job.status !== 'done' || !job.analysis) throw new HttpError(409, 'This call does not have a finished AI summary to edit.');
  const b = editSummaryBody.parse(req.body ?? {});
  const current = parse<Analysis | null>(job.analysis, null);
  if (!current) throw new HttpError(409, 'This call does not have a valid AI analysis.');
  const updated = tidyAnalysis({
    ...current,
    summary: b.summary,
    requirement: b.requirement !== undefined ? b.requirement : current.requirement,
    budget: b.budget !== undefined ? b.budget : current.budget,
    location_preference: b.location_preference !== undefined ? b.location_preference : current.location_preference,
    unit_type: b.unit_type !== undefined ? b.unit_type : current.unit_type,
    purchase_timeline: b.purchase_timeline !== undefined ? b.purchase_timeline : current.purchase_timeline,
    qualification: b.qualification !== undefined ? b.qualification : current.qualification,
    interest_level: b.interest_level !== undefined ? b.interest_level : current.interest_level,
  });
  const transcript = parse<Transcript | null>(job.transcript, null);
  const re = deriveRealEstateIntelligence(transcript, updated);
  const now = nowIso();
  tx(() => {
    run(
      `UPDATE call_ai SET analysis = ?, summary = ?, original_summary = CASE WHEN original_summary = '' THEN ? ELSE original_summary END,
         qualification = ?, interest_level = ?, edited_by = ?, edited_at = ?, updated_at = ?, real_estate = ?,
         conversion_probability = ?, agent_score = ?, customer_sentiment = ? WHERE id = ?`,
      JSON.stringify(updated), updated.summary, job.summary, updated.qualification, updated.interest_level,
      req.user.id, now, now, JSON.stringify(re), re.conversion_probability, re.agent_performance.score, re.customer_sentiment, job.id,
    );
    // On a shared lead the employee reads this line too, and is not told who in the office wrote it.
    const shared = isShared(rec.lead_id);
    logActivity(rec.lead_id, 'note', shared ? 'AI call summary edited' : `AI call summary edited by ${req.user.name}`, updated.summary, req.user.id, shared && rec.user_id ? { for: rec.user_id } : {});
  });
  audit(req, 'call_ai.edit_summary', 'call_recording', rec.id, `lead ${rec.lead_id}; edited by ${req.user.name}`);
  broadcast('leads');
  const fresh = jobFor(rec.id)!;
  res.json({ ok: true, job: presentJob(fresh, mayListen(req.user, rec), req.user) });
});

/**
 * Applies reliable real-estate intelligence extracted from the call to the CRM lead record.
 * By default only fills or updates fields that were clearly extracted in the call.
 */
callAi.post('/call-ai/recordings/:id/apply-to-lead', (req, res) => {
  const { only_empty = false } = z.object({ only_empty: z.boolean().optional() }).parse(req.body ?? {});
  const rec = recordingFor(req.user, id(req.params.id));
  const seen = workLead(req.user, rec.lead_id);
  // On a shared lead this fills in the part of the person who made the call, and nobody else's.
  const part = partFor(req.user, seen, rec.user_id);
  const lead = part ? partLead(seen.id, part.user_id) : seen;
  const job = jobFor(rec.id);
  if (!job || job.status !== 'done' || !job.analysis) throw new HttpError(409, 'This call has not been analysed yet.');
  const analysis = parse<Analysis | null>(job.analysis, null)!;
  const transcript = parse<Transcript | null>(job.transcript, null);
  const re = parse<any>(job.real_estate, null) ?? deriveRealEstateIntelligence(transcript, analysis);

  const updates: Record<string, string | number | null> = {};
  const changedFields: string[] = [];
  const put = (col: string, val: string | number | null, currentVal: unknown, label: string) => {
    if (val === null || val === '') return;
    if (only_empty && currentVal !== null && currentVal !== '' && currentVal !== 0) return;
    if (String(currentVal ?? '') === String(val)) return;
    updates[col] = val;
    changedFields.push(`${label}: ${val}`);
  };

  const budgetLakhs = re.budget_lakhs ?? parseBudgetLakhs(analysis.budget);
  put('budget_lakhs', budgetLakhs, lead.budget_lakhs, 'Budget (Lakhs)');
  put('configuration', (analysis.unit_type || '').slice(0, 60), lead.configuration, 'Configuration');
  put('preferred_location', (analysis.location_preference || '').slice(0, 120), lead.preferred_location, 'Location');
  put('timeline', (analysis.purchase_timeline || re.possession_timeline || '').slice(0, 120), lead.timeline, 'Timeline');
  // The AI never sets the temperature itself: it is left as a suggestion for a person to confirm on the lead page.
  if (re.lead_temperature && suggestTemperature(lead.id, re.lead_temperature, `From the call on ${String(rec.created_at ?? '').slice(0, 10)}`, 'Call AI', part?.user_id)) {
    changedFields.push(`Temperature suggested: ${re.lead_temperature} (confirm it on the lead page)`);
  }

  const profile = parse<Record<string, string>>(lead.profile, {});
  let profileChanged = false;
  if (re.property_type && (!only_empty || !profile.property_type) && profile.property_type !== re.property_type) {
    profile.property_type = re.property_type;
    profileChanged = true;
    changedFields.push(`Property type: ${re.property_type}`);
  }
  if (re.loan_required === 'Yes' && (!only_empty || !profile.funding) && profile.funding !== 'Loan') {
    profile.funding = 'Loan';
    profileChanged = true;
    changedFields.push('Funding: Loan');
  } else if (re.loan_required === 'No' && (!only_empty || !profile.funding) && profile.funding !== 'Self') {
    profile.funding = 'Self';
    profileChanged = true;
    changedFields.push('Funding: Self');
  }
  if (profileChanged) updates.profile = JSON.stringify(profile);

  const keys = Object.keys(updates);
  if (keys.length > 0) {
    tx(() => {
      // The lead row of a shared lead keeps the main person's version, for the admin's list.
      const main = part && get<{ owner_id: number | null }>('SELECT owner_id FROM leads WHERE id = ?', lead.id)?.owner_id === part.user_id;
      if (!part || main) run(`UPDATE leads SET ${keys.map((k) => `${k} = ?`).join(', ')}, updated_at = ? WHERE id = ?`, ...keys.map((k) => updates[k]), nowIso(), lead.id);
      if (part) updatePart(lead.id, part.user_id, updates as PartFields);
      logActivity(lead.id, 'note', 'Lead updated from AI Call Intelligence', changedFields.join(' · '), req.user.id, part ? { for: part.user_id } : {});
    });
    audit(req, 'call_ai.apply_to_lead', 'lead', lead.id, `from recording ${rec.id}: ${changedFields.join(', ')}`);
    broadcast('leads');
  }
  res.json({ ok: true, updated_fields: changedFields });
});

callAi.get('/call-ai/jobs', anyOf('settings.manage', 'recording.manage'), (req, res) => {
  const q = z.object({
    status: z.enum(['queued', 'transcribing', 'analysing', 'done', 'failed', 'skipped']).optional(),
    page: z.coerce.number().int().min(1).max(100000).default(1),
    page_size: z.coerce.number().int().min(1).max(200).default(50),
  }).parse(Object.fromEntries(Object.entries(req.query).filter(([, v]) => typeof v === 'string' && v.trim() !== '')));
  // Only jobs on leads this person may see, and on a shared lead only of calls that are theirs to see.
  const v = leadView(req.user);
  const where = `a.deleted_at IS NULL AND ${v.sql} AND ${workSql(req.user, 'call_ai', 'a')}${q.status ? ' AND a.status = ?' : ''}`;
  const params = q.status ? [q.status] : [];
  const from = `call_ai a JOIN ${v.from} l ON l.id = a.lead_id LEFT JOIN users u ON u.id = a.requested_by`;
  const total = get<{ n: number }>(`SELECT COUNT(*) n FROM ${from} WHERE ${where}`, ...params)!.n;
  const rows = all<any>(
    `SELECT a.recording_id, a.lead_id, l.name AS lead_name, a.status, a.error, a.attempts, a.audio_seconds, ${personSql(req.user, 'u', 'a.lead_id')} AS requested_by_name, a.created_at, a.completed_at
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
  const s = get<any>(
    `SELECT s.*, r.user_id AS caller_id FROM call_ai_suggestions s JOIN call_ai a ON a.id = s.call_ai_id LEFT JOIN call_recordings r ON r.id = a.recording_id
     WHERE s.id = ? AND a.deleted_at IS NULL`, id(req.params.id),
  );
  if (!s || !canSeeWork(req.user, 'call_ai', s.call_ai_id)) throw new HttpError(404, 'Suggestion not found.');
  let lead: any;
  try {
    lead = workLead(req.user, s.lead_id);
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
    // On a shared lead the follow-up is for the person who made the call.
    const part = partFor(req.user, lead, s.caller_id);
    if (part && !takesFollowUp(part)) throw new HttpError(422, 'This contact is marked do not contact.');
    // The same two steps as POST /api/leads/:id/tasks: the task row, then the "Follow-up set" line on the timeline.
    const taskId = tx(() => {
      decide(req, s.id, 'approved');
      const owner = part?.user_id ?? lead.owner_id ?? req.user.id;
      const task = run('INSERT INTO tasks(lead_id, owner_id, type, due_at, notes) VALUES(?, ?, ?, ?, ?)', lead.id, owner, type, due, notes);
      logActivity(lead.id, 'task', `Follow-up set: ${type}`, [notes, part && part.user_id !== req.user.id ? 'Suggested by AI' : `Suggested by AI, approved by ${req.user.name}`].filter(Boolean).join('\n'), req.user.id, part ? { for: part.user_id } : {});
      run('UPDATE call_ai_suggestions SET result_id = ? WHERE id = ?', task.id, s.id);
      return task.id;
    });
    audit(req, 'call_ai.suggestion_approved', 'call_ai_suggestion', s.id, `task ${taskId} on lead ${lead.id}: ${type}, due ${due}`);
    broadcast('leads');
    return void res.status(201).json({ ok: true, result_id: taskId });
  }

  assertCan(req.user, 'whatsapp.send');
  // On a shared lead the chat belongs to the main person. Nobody else can write in it.
  const chat = assertChat(req.user, lead);
  const { body } = z.object({ body: z.string().trim().min(1, 'Write the message first.').max(4096) }).parse(req.body ?? {});
  // Taken first, so a second tap cannot send the message twice. Given back if the send is refused.
  decide(req, s.id, 'approved');
  let message: any;
  try {
    // The existing WhatsApp path, with all its rules: opt-out, do-not-contact and the 24-hour window.
    message = await sendText(chat, body, req.user.id);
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
