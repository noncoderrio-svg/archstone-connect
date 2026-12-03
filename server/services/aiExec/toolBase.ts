// The shape of an AI tool and the rule for who may use one. Kept apart from tools.ts and actions.ts so the list of tools
// (tools.ts, which includes the change tools from actions.ts) and the change logic (actions.ts) never import each other.
import type { z } from 'zod';
import { isViewOnly, type Action, type FeatureKey, type Role } from '../../../shared/domain.ts';
import type { SessionUser } from '../../auth.ts';
import type { Actor } from '../core.ts';
import { featureOn } from '../workplace.ts';
import type { ExecSettings } from './settings.ts';

interface ToolBase {
  name: string;
  /** What the AI is told the tool does. */
  description: string;
  /** Shown to admins in the Command Center and on change cards. */
  label: string;
  args: z.ZodObject<any>;
  permission?: Action;
  feature?: FeatureKey;
  /** Only these roles, whatever an admin chooses (for example bookings). */
  roles?: readonly Role[];
  /** View-only roles (Payment Follow-up) may use it. No change tool has this. */
  viewOnlyOk?: true;
}

/** A look-up: runs at once, as the person asking. */
export interface ReadTool extends ToolBase {
  kind: 'read';
  run: (user: SessionUser, args: any) => unknown;
}

/** What a change would do, worked out with every rule the screen runs and no writes. Shown on the card exactly. */
export interface Prepared {
  /** Server-built plain words, details hidden, e.g. 'Reassign 2 leads to Priya Shah'. */
  summary: string;
  /** The exact records shown on the card. */
  records: { lead_id?: number; user_id?: number; name: string; from?: string; to?: string; note?: string }[];
  /** Number of records affected (leads, rows or recipients). */
  count: number;
  /** A protected reassignment: the employee must type a reason on the card. */
  needsReason: boolean;
  /** count above the high-risk threshold, or a campaign-wide change. */
  highRisk: boolean;
  /** sha256 of the state the change depends on (never updated_at or last_activity_at). */
  fingerprint: string;
  warnings: string[];
  /** Set when nothing would change: no card is made, and the AI is told why. */
  noop?: string;
  /** The arguments the change is stored and re-checked with (ids sorted, defaults filled). */
  canonicalArgs: unknown;
  /** The service's own plan, handed to commit. Never stored or shown. */
  plan?: unknown;
}

/** `text` is built by the server from the service's return value only. */
export interface Outcome { ok: boolean; text: string; result: unknown }

export interface PrepareCtx { settings: ExecSettings }

/** A change: prepared for a card, run only after the employee's Yes. */
export interface WriteTool extends ToolBase {
  kind: 'write';
  /** Runs past the request (sends something); confirmed in two steps with a 'running' state. */
  async?: true;
  /** The lead ids and person ids in the arguments, for the provenance check. */
  targets: (args: any) => { leads: number[]; people: number[] };
  prepare: (user: SessionUser, args: any, ctx: PrepareCtx) => Prepared;
  commit: (actor: Actor, args: any, prepared: Prepared, ctx: { reason?: string }) => Outcome | Promise<Outcome>;
}

export type ExecTool = ReadTool | WriteTool;

export type ToolSwitches = Record<string, { enabled: boolean; roles: string[] }>;
export type ToolSettings = { tools: ToolSwitches; writes_enabled?: boolean };

/**
 * Whether this person may use this tool now: switched on, their role allowed, the CRM permission and part switched on.
 * Change tools are off until an admin switches each one on, and all are off while changes by the AI are switched off.
 */
export function toolAllowed(user: SessionUser, tool: ExecTool, s: ToolSettings): string | null {
  const sw = s.tools[tool.name];
  if (tool.kind === 'write') {
    if (!s.writes_enabled) return 'Changes by the AI are switched off in the AI Command Center.';
    if (!sw || !sw.enabled) return 'This change is switched off in the AI Command Center.';
  }
  if (sw && !sw.enabled) return 'This tool is switched off in the AI Command Center.';
  if (sw && sw.roles.length && !sw.roles.includes(user.role)) return 'Your role may not use this tool.';
  if (tool.roles && !tool.roles.includes(user.role as Role)) return 'Your role may not use this tool.';
  if (tool.feature && !featureOn(tool.feature)) return 'This part of the CRM is switched off.';
  if (tool.permission && !user.permissions.includes(tool.permission)) return 'You do not have permission for this.';
  if (isViewOnly(user.role) && !tool.viewOnlyOk) {
    // View-only roles (Payment Follow-up) see buyers, not lead work.
    return 'Your role can view bookings but not work leads.';
  }
  return null;
}
