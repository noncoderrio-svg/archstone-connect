// Settings → Integrations card and My Account section for the Claude connector (signed-in CRM routes under /api).
import { Router } from 'express';
import { z } from 'zod';
import { HttpError, requirePermission } from '../auth.ts';
import { audit } from '../services/core.ts';
import { connectorOn, resourceUrl, setConnectorOn } from './common.ts';
import { activeGrants, revokeById } from './oauth.ts';

export const mcpAdmin = Router();

const view = (g: any) => ({ id: g.id, user_id: g.user_id, user_name: g.user_name, client_name: g.client_name, connected_at: g.created_at, last_used_at: g.last_used_at });

mcpAdmin.get('/claude-connector', (req, res) => {
  const manage = req.user.permissions.includes('settings.manage');
  res.json({
    enabled: connectorOn(),
    address: resourceUrl(),
    allowed: req.user.permissions.includes('ai.connector'),
    can_manage: manage,
    mine: activeGrants(req.user.id).map(view),
    connections: manage ? activeGrants().map(view) : undefined,
  });
});

mcpAdmin.put('/claude-connector/settings', requirePermission('settings.manage'), (req, res) => {
  const { enabled } = z.object({ enabled: z.boolean() }).parse(req.body);
  setConnectorOn(enabled);
  audit(req, 'ai.connector_switch', 'settings', 'claude_connector', enabled ? 'Claude connector switched on' : 'Claude connector switched off');
  res.json({ enabled: connectorOn() });
});

mcpAdmin.post('/claude-connector/grants/:id/revoke', (req, res) => {
  const id = z.coerce.number().int().positive().parse(req.params.id);
  const own = activeGrants(req.user.id).some((g) => g.id === id);
  if (!own && !req.user.permissions.includes('settings.manage')) throw new HttpError(403, 'You do not have permission to do that.');
  const g = revokeById(id, req.user.id);
  if (!g) throw new HttpError(404, 'This connection is already gone.');
  audit(req, 'ai.connector_revoke', 'mcp_grant', id, own ? 'Disconnected their own Claude connection' : `Revoked the Claude connection of user ${g.user_id}`);
  res.json({ ok: true });
});
