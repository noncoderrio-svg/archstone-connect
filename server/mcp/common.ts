// Shared pieces of the Claude connector (remote MCP, read-only): the public address, the admin switch and who may use it.
// The address comes from APP_URL only, never from the Host header of a request.
import { createHash } from 'node:crypto';
import { adminNeedsTwoFactor, type SessionUser } from '../auth.ts';
import { config } from '../config.ts';
import { getSetting, setSetting } from '../db.ts';

/** The CRM's public address, e.g. https://crm.example.com (no trailing slash). */
export const baseUrl = () => config.appUrl;
/** The one MCP resource this server issues tokens for. */
export const resourceUrl = () => `${baseUrl()}/mcp`;
export const resourceMetadataUrl = () => `${baseUrl()}/.well-known/oauth-protected-resource`;

export const SCOPES = ['crm.read', 'offline_access'] as const;
/** Claude's OAuth callback addresses. Any other redirect address is refused at registration and at sign-in. */
export const REDIRECT_ALLOWLIST = ['https://claude.ai/api/mcp/auth_callback', 'https://claude.com/api/mcp/auth_callback'] as const;
/** Browsers that may call /mcp directly. Claude's servers send no Origin at all. */
export const allowedOrigins = () => ['https://claude.ai', 'https://claude.com', new URL(baseUrl()).origin];

export const ACCESS_SECONDS = 3600;
export const REFRESH_DAYS = 30;

/** Admin switch in the AI settings (JSON settings, like voice `wake_word`). Off by default: the connector refuses everything. */
const SWITCH_KEY = 'claude_connector';
export const connectorOn = () => getSetting<boolean>(SWITCH_KEY, false) === true;
export const setConnectorOn = (on: boolean) => setSetting(SWITCH_KEY, on === true);

export const sha256 = (v: string) => createHash('sha256').update(v).digest('hex');

/** Why this person may not use the connector now, in plain words; null when they may. */
export function refusal(user: SessionUser | null): string | null {
  if (!connectorOn()) return 'The Claude connector is switched off. An admin can switch it on in Settings → Integrations.';
  if (!user) return 'This account is not active in Archstone Connect.';
  if (!user.permissions.includes('ai.connector')) return 'Your account may not use Archstone in Claude. Ask an admin for the permission "Use Archstone in Claude".';
  if (user.must_change_password) return 'Set a new password in the CRM first, then connect again.';
  if (adminNeedsTwoFactor(user)) return 'Set up two-factor login in the CRM first, then connect again.';
  return null;
}

export const esc = (v: unknown) => String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!);
