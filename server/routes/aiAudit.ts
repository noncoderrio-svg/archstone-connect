// Release E: the AI audit center. Admins only (settings.manage AND the admin role, like approvals of AI changes).
// Read-only, except that opening a chat and downloading a file are themselves written to the audit log.
import express, { Router } from 'express';
import { z } from 'zod';
import { HttpError, assertCan } from '../auth.ts';
import { audit } from '../services/core.ts';
import {
  conversationDetail, costReport, EXPORT_VIEWS, exportRows, listApprovalsAudit, listChanges, listConversations, listFailures, listToolCalls,
  parseFilters, retentionView,
} from '../services/aiExec/audit.ts';
import { istDate, toCsv } from '../services/exportFile.ts';

export const aiAudit = Router();

/** The audit center is for admins who manage settings. */
export function requireAuditor(req: express.Request, _res: express.Response, next: express.NextFunction) {
  assertCan(req.user, 'settings.manage');
  if (req.user.role !== 'admin') throw new HttpError(403, 'Only an admin can open the AI audit.');
  next();
}

aiAudit.use('/ai/audit', requireAuditor);

aiAudit.get('/ai/audit/conversations', (req, res) => {
  res.json(listConversations(parseFilters(req.query)));
});

aiAudit.get('/ai/audit/conversations/:id', (req, res) => {
  const id = Number(req.params.id);
  if (!Number.isInteger(id) || id <= 0) throw new HttpError(404, 'Chat not found.');
  const out = conversationDetail(id);
  // Reading someone's chat is recorded every time.
  audit(req, 'ai.audit.view_conversation', 'ai_conversation', id, `chat #${id} of user ${out.conversation.user_id}`);
  res.json(out);
});

aiAudit.get('/ai/audit/tool-calls', (req, res) => {
  res.json(listToolCalls(parseFilters(req.query)));
});

aiAudit.get('/ai/audit/changes', (req, res) => {
  res.json(listChanges(parseFilters(req.query)));
});

aiAudit.get('/ai/audit/failures', (req, res) => {
  res.json(listFailures(parseFilters(req.query)));
});

aiAudit.get('/ai/audit/approvals', (req, res) => {
  res.json(listApprovalsAudit(parseFilters(req.query)));
});

aiAudit.get('/ai/audit/cost', (req, res) => {
  res.json(costReport(req.query.days));
});

aiAudit.get('/ai/audit/retention', (_req, res) => {
  res.json(retentionView());
});

aiAudit.get('/ai/audit/export', (req, res) => {
  const { view, format, days, ...rest } = req.query as Record<string, unknown>;
  const v = z.enum(EXPORT_VIEWS, { message: 'Choose what to download.' }).parse(view);
  z.literal('csv', { message: 'Only CSV files can be downloaded.' }).parse(format ?? 'csv');
  const { columns, rows } = exportRows(v, parseFilters(rest), days);
  audit(req, 'ai.audit.export', 'ai_audit', '', `${v}, ${rows.length} rows`);
  res.setHeader('Content-Type', 'text/csv; charset=utf-8');
  res.setHeader('Content-Disposition', `attachment; filename="archstone-ai-${v}-${istDate()}.csv"`);
  res.send(toCsv(columns, rows));
});
