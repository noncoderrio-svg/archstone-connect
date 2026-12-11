# Archstone Connect in Claude (read-only connector)

## What it is

Archstone Connect can be added to Claude as a **custom connector** (a remote MCP server). After that, you can ask
Claude about the CRM in the same chat as your other connectors, for example:

> "Compare last week's Meta Ads spend per campaign with the leads, site visits and bookings each campaign brought in the CRM."

Claude uses the Meta Ads connector for the ad figures and Archstone Connect for what happened to the leads. The CRM
returns exact campaign, ad set and ad names (and any stored Meta ids), so Claude can match the two.

- Address to paste: `https://crm.pyunoraomkar.com/mcp` (Settings → Integrations shows it with a Copy button).
- Sign-in: your normal CRM account (OAuth). No keys or passwords are typed into Claude.

## Setup

### 1. In the CRM (an admin, once)

1. Settings → Integrations → **Claude (MCP connector)** → switch it **on**.
2. Permissions page → give **"Use Archstone in Claude"** to the people (or roles) who should use it.
   Only admins have it at the start. Nobody else gets it unless an admin gives it.

### 2. In Claude

**Pro or Max plan**

1. Customize → Connectors → **Add custom connector**.
2. Paste the address above and tap **Add**, then **Connect**.
3. A browser page opens: sign in to the CRM if asked, then tap **Allow**.
4. Keep your **Meta Ads** connector switched on too, so Claude can compare ad figures with CRM results.

**Team or Enterprise plan**

1. An Owner adds the connector once for the organisation (Admin settings → Connectors → Add custom connector → paste the address).
2. Then each person opens Customize → Connectors, finds Archstone Connect and taps **Connect**, signs in with their own CRM account and taps **Allow**.

If the sign-in page says "Sign in first": tap "Open the CRM sign-in", sign in in that tab, come back and tap "I have signed in".

## What it can and cannot do

**Can (read only, as you):**

- The AI assistant's look-ups: search leads, lead details and history, hot leads, follow-ups, site visits, bookings,
  projects, calling lists, report summary, team performance, targets, staff list.
- Analysis: daily update, campaign results, campaign cost (with spend the CRM stores), funnel, telecaller scorecard,
  speed to lead, paid leads not called, lost reasons, period compare, duplicates overview, inventory vs demand.

Each tool follows the same rules as the CRM screens and the in-app assistant: your lead visibility (own, team, project),
your permissions, the parts of the CRM that are switched on, and the tool switches in the AI Command Center.

**Cannot:**

- Change anything. There are no change tools in the connector at all (no reassigning, no stage changes, no messages).
- See phone numbers, emails, PAN or Aadhaar numbers. They are removed before Claude sees a result.
- Run its own database queries, fetch web addresses or run commands. Only the fixed, checked tools exist.

## Security

- **Off by default.** With the admin switch off, sign-in is refused and every call is refused at once.
- **Permission.** "Use Archstone in Claude" is checked at sign-in and on every call. Taking it away, or switching the
  person's account off, stops their connector immediately.
- **OAuth 2.1 with PKCE (S256).** Only Claude's own callback addresses (`https://claude.ai/api/mcp/auth_callback`,
  `https://claude.com/api/mcp/auth_callback`) may register or receive a code.
- **Tokens.** Access tokens last 1 hour, refresh tokens 30 days (renewed while in use). Refresh tokens rotate on every use;
  an old one used again revokes the whole connection (the one it last replaced is kept with the connection, so this
  also works after a restart). Only SHA-256 hashes of tokens are stored (table `mcp_grants`).
  Sign-in codes live in memory for 10 minutes and work once.
- **Consent.** The Allow page names the CRM person and role and is protected against cross-site requests.
- **Limits.** 60 requests a minute per person. Results are capped at 100,000 characters.
- **Audit.** Every tool call is written to the AI tool-call log (AI audit page) with the person, tool, scrubbed
  arguments (marked `via: claude_connector`), time taken and result, including refused calls (a tool the person may not
  use: `denied`; arguments that fail the check: `invalid`). Connect, revoke and switch changes are in the audit log.
  Tokens are never logged.

## Disconnect (revoke)

- **Yourself:** My Account → Claude connection → **Disconnect**. Or remove the connector in Claude.
- **An admin, for anyone:** Settings → Integrations → Claude (MCP connector) → Connected people → **Revoke**.
- **Everyone at once:** switch the connector off.

## Troubleshooting

| What you see | What to do |
| --- | --- |
| "The Claude connector is switched off" | An admin switches it on in Settings → Integrations. |
| "Your account may not use Archstone in Claude" | An admin gives you "Use Archstone in Claude" on the Permissions page. |
| "Sign in first" keeps coming back | Sign in to the CRM in the same browser that Claude opened, then tap "I have signed in". |
| "Set a new password / two-factor login first" | Finish that in the CRM, then connect again. |
| Claude says the connector needs to reconnect | The connection was revoked, expired (30 days unused) or the password/permission changed. Tap Connect again. |
| "Too many requests" | Wait a minute; the limit is 60 requests a minute per person. |
| Figures differ from the Meta Ads connector | The CRM counts leads by the day they arrived (India time); Meta counts by its own attribution. Ask Claude to say which source each number comes from. |

## For developers

- Endpoints: `POST /mcp` (GET/DELETE → 405), `GET /.well-known/oauth-protected-resource[/mcp]`,
  `GET /.well-known/oauth-authorization-server`, `POST /oauth/register`, `GET|POST /oauth/authorize`,
  `POST /oauth/token`, `POST /oauth/revoke`. CRM screens: `GET /api/claude-connector`,
  `PUT /api/claude-connector/settings`, `POST /api/claude-connector/grants/:id/revoke`.
- The public address comes from `APP_URL` only (never the Host header). Client ids are signed with the app's key (`SECRET_KEY`).
- Code: `server/mcp/` (common, oauth, server, admin). Tests: `tests/mcp-connector.test.ts`.
