// Sidebar pins: the pages a person keeps at the top of their menu. Shared by the server (to check what is saved) and the web.
import type { Role } from './domain.ts';

/** Every menu page that can be pinned. Must match the paths in the menu (web/src/components/Layout.tsx); a test checks it. */
export const PIN_PATHS = [
  '/', '/dial', '/leads', '/campaign-leads', '/inbox', '/followups', '/performance',
  '/visits', '/calendar', '/projects', '/files', '/approvals', '/bookings', '/payments',
  '/routing', '/marketing', '/campaigns', '/partners', '/redevelopment',
  '/reports', '/monitor', '/calls', '/team', '/workplace', '/security', '/ai-center', '/ai-audit', '/assistant', '/queue', '/hot', '/settings',
] as const;

export const MAX_PINS = 8;

/** Starting pins for someone who has never chosen their own. The menu drops any page the person cannot open. */
export function defaultPins(role: string): string[] {
  const r = role as Role;
  if (r === 'telecaller') return ['/dial', '/leads', '/followups'];
  if (r === 'sourcing_manager' || r === 'closing_manager') return ['/leads', '/followups', '/visits'];
  if (r === 'payment_followup') return ['/', '/payments', '/bookings'];
  return ['/', '/leads', '/approvals']; // admin and site head
}
