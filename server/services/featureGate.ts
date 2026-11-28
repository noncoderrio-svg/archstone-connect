// Company-wide switches from Settings → Features, applied to the API in one place.
// A switched-off part answers 404 "This feature is switched off by the administrator." Permissions still apply when it is on.
// Inbound webhooks (/webhooks) and the company phones' call sync (/api/call-sync) are not behind this, so no outside data is lost.
import type { NextFunction, Request, Response } from 'express';
import type { FeatureKey } from '../../shared/domain.ts';
import { assertFeature } from './workplace.ts';

type Method = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
/** [feature, path under /api, only these methods (all when left out)]. */
type Rule = [FeatureKey, RegExp, Method[]?];

const under = (...prefixes: string[]) => new RegExp(`^/(?:${prefixes.join('|')})(?:/|$)`);

export const FEATURE_ROUTES: Rule[] = [
  // Money
  ['payments', under('payments')],
  ['payments', /^\/bookings\/\d+\/schedule$/],
  ['bookings', under('bookings', 'erase/bookings')],
  ['bookings', /^\/units\/\d+\/book$/],
  // Sales
  ['visits', under('visits', 'erase/visits')],
  ['calendar', under('calendar')],
  // The plain project list stays open: lead forms and filters use it for project names.
  ['projects', /^\/projects$/, ['POST', 'PUT', 'PATCH', 'DELETE']],
  ['projects', /^\/projects\/[^/]+(?:\/|$)/],
  ['projects', under('units', 'erase/units', 'erase/projects')],
  ['projects', /^\/leads\/\d+\/(?:matches|cost-sheet)$/],
  ['files', under('media')],
  ['files', /^\/inbox\/\d+\/media$/],
  ['approvals', under('approvals', 'erase/approvals')],
  ['kyc_docs', under('documents', 'erase/documents')],
  ['kyc_docs', /^\/leads\/\d+\/documents$/],
  // Growth
  ['partners', under('partners', 'commissions', 'erase/partners')],
  ['partners', /^\/leads\/\d+\/partner$/],
  ['campaigns', under('campaigns')],
  ['routing', under('routing')],
  ['redevelopment', under('redevelopment')],
  // Calls and AI
  ['dialer', under('dialer', 'erase/call-lists')],
  ['calls', under('call-monitor', 'phone-calls', 'call-ignored-numbers', 'call-recordings', 'call-devices', 'call-device-reports', 'call-settings', 'call-access', 'call-app', 'call-delete', 'call-delete-access', 'call-trash', 'call-ai')],
  ['calls', /^\/leads\/\d+\/(?:calls|phones)(?:\/|$)/],
  ['ai', under('ai')],
  ['ai', /^\/leads\/\d+\/ai\//],
  // Team and admin options
  ['performance', under('performance')],
  ['reports', under('reports')],
  ['monitor', under('monitor', 'conversations')],
];

/** The switches a request to this path needs. */
export function featuresFor(method: string, path: string): FeatureKey[] {
  return FEATURE_ROUTES.filter(([, re, methods]) => (!methods || methods.includes(method as Method)) && re.test(path)).map(([key]) => key);
}

export function featureGate(req: Request, _res: Response, next: NextFunction) {
  for (const key of featuresFor(req.method, req.path)) assertFeature(key);
  next();
}
