# Native app 2.0: API and capability map (read-only survey, 2026-12-13)

Repo: `D:/Projects/archstone connect` (abbreviated `REPO`). Nothing in the repo was edited.

## 0. Conventions every screen needs

- Base: `https://crm.pyunoraomkar.com/api` (server `config.appUrl`). Debug sandbox `http://10.0.2.2:4100/api`.
- Auth: cookie `archstone_session` (httpOnly, SameSite=Strict, path `/`, `Secure` only when env SECURE_COOKIES=true, host-only). maxAge 12 h, or 30 days with `remember: true` (renewed at most once a day by any authed request via a new `Set-Cookie`, hard cap 90 days since session creation). So the OkHttp cookie jar MUST persist updated `Set-Cookie` on any response, not only login.
- Errors: always JSON `{ "error": "plain message" }`. 400 (zod: first issue message), 401 `Please sign in.`, 403 (permission / `Please set a new password first.` / `Please set up two-factor login first.`), 404 (`Not found.` or a switched-off feature: `This feature is switched off by the administrator.`), 409, 413, 422 (`This contact is marked do not contact.`), 429 (`Too many requests. Please wait a minute.` / login lock `Too many attempts. Try again in 15 minutes.`), 500 `Something went wrong. Please try again.`. Show `error` in a snackbar as is.
- Rate limits per IP: /api 1200/min (authed), public auth part 1200/min.
- Times: DB strings `YYYY-MM-DD HH:MM:SS` in UTC, no `Z` (parse as UTC). Some ISO. India time is the business day (dashboard/followups compute IST on the server). Sending times (tasks `due_at`, snooze `due_at`) must be `YYYY-MM-DD HH:MM:SS` UTC (web `localToUtc` = `new Date(local).toISOString().slice(0,19).replace('T',' ')`). Snooze `due_at` is regex-checked `^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$`.
- Booleans from SQLite come as 0/1 ints in many rows (`do_not_contact`, `unread_count`, `has_recording`, `exact`, `in_drive`, `must_change_password`...). Parse leniently (Int-or-Bool).
- Lead JSON goes through `presentLead()` (server/services/core.ts:135): adds `phone_masked: boolean`, `phone` masked as `first5••••last3` when the role is in setting `mask_phone_roles`, `labels` parsed to `string[]`, KYC fields removed.
- Money: `budget_lakhs` (number, lakhs). Display like web `lakhs()`: `>=100 -> ₹X Cr` (v/100, 2dp trimmed), else `₹v L`.
- Shared enums (REPO/shared/domain.ts):
  - ROLES: admin, site_head, sourcing_manager, closing_manager, payment_followup, telecaller. MANAGER_ROLES = admin, site_head, sourcing_manager, closing_manager. LEAD_ROLES = site_head, sourcing_manager, closing_manager, telecaller. VIEW_ONLY = payment_followup. CLOSING = site_head, sourcing_manager, closing_manager.
  - STAGES: Not Contacted, Contacted, Qualified, Site Visit Scheduled, Site Visit Done, Working Deal, Booked, Future Prospect, Did Not Respond, Unqualified, Lost (+ `customStages` from /directory). BOARD_STAGES = first 7.
  - DISPOSITIONS (call results, the server's enum for POST /leads/:id/call): Connected, Interested, Not Reachable, Busy, Call Back, Tentative, Low Budget, Broker, Not To Pitch, Not Interested, Wrong Number, Qualified.
  - LOST_REASONS: Budget mismatch, Location mismatch, Bought elsewhere, Not responding, Plan postponed, Other.
  - SOURCES: Website, Meta Ads, Google Ads, WhatsApp, 99acres, MagicBricks, Housing.com, Walk-in, Referral, Channel Partner, Sheet Upload, Manual.
  - Temperatures: Hot, Warm, Cold.
  - BUYER_FIELDS (lead.profile JSON keys): occupation, address, date_of_birth(date), property_type[Residential|Commercial], preferred_floor, purpose[Self use|Investment], funding[Self|Loan|Self and loan], best_time[Morning|Afternoon|Evening], heard_from[Hoarding|Online|SMS or email|Friends or relatives|IVR|Others], broker_name, broker_contact.
  - Follow-up types: Lead page TaskModal `['Call back','Send WhatsApp','Send cost sheet','Meeting','Email']`; Dialer custom `['Call back','WhatsApp','Meeting','Site visit reminder','Send documents']`. Server accepts any 2-30 char string.
  - Dialer quick follow-ups: In 1 hour, In 2 hours, This evening 6 pm (hidden from 17:00), Tomorrow 11 am, In 3 days (11:00), Next week (+7d 11:00). `NEEDS_FOLLOW_UP = ['Call Back','Busy','Tentative']` (save blocked without one). "connected" dispositions that send `duration_seconds`: Connected, Qualified, Call Back, Not Interested.

## 1. Login, 2FA, must-change-password, session

Server: REPO/server/routes/admin.ts (`publicAuth` + `admin` routers), REPO/server/auth.ts. Web: REPO/web/src/pages/Login.tsx, REPO/web/src/lib/auth.tsx, REPO/web/src/main.tsx `Screens()`.

### POST /api/auth/login (public)
Body: `{ "email": string (trimmed, lowercased; email OR mobile — 10 trailing digits match users.phone when no '@'), "password": string (max 200), "code"?: string (max 20, 6-digit TOTP or a recovery code), "remember": boolean (default false) }`.
Responses:
- 200 `{ "needs_code": true }` — password OK, 2FA on, no `code` sent. No cookie. Show the code step, then re-POST the SAME body plus `code`.
- 200 `{ "ok": true }` + `Set-Cookie: archstone_session=...`.
- 401 `Incorrect email or password.` / `That code is not correct.`; 429 after 5 failures per IP+email for 15 min.
Web default: `remember: true` checked ("Untick this on a shared computer").

### GET /api/auth/me (authed; allowed even when must_change_password or admin-needs-2FA)
```json
{
  "user": { "id": 1, "name": "", "email": "", "phone": "+91..." | null, "role": "telecaller",
            "must_change_password": 0, "data_scope": "own|team|projects|all|bookings",
            "two_factor": false, "project_ids": [1,2], "permissions": ["lead.create", "..."] },
  "demoMode": false, "whatsappLive": true, "telephonyLive": false, "aiEnabled": true,
  "mustSetupTwoFactor": false,
  "features": { "visits": true, "calendar": true, "projects": true, "files": true, "approvals": true, "kyc_docs": true, "kyc": true,
                "bookings": true, "payments": true, "discounts": true, "partners": true, "campaigns": true, "routing": true,
                "redevelopment": true, "marketing": false, "dialer": true, "calls": true, "ai": true, "performance": true,
                "reports": true, "monitor": true, "bulletin": true, "duty": false, "app": true },
  "screen": { "block": true, "watermark": true, "alerts": true }
}
```
401 when signed out. Client rules (port from auth.tsx):
- `on(f)` = effectiveFeatures({...FEATURE_DEFAULTS, ...features})[f]; `payments` is off when `bookings` is off (`needs`).
- `can(a)` = user.permissions.includes(a) && (ACTION_FEATURE[a] == null || on(ACTION_FEATURE[a])). ACTION_FEATURE: visit.checkin→visits, approval.review→approvals, payment.record/payment.followup→payments, partner.manage→partners, redevelopment.manage→redevelopment, recording.listen/download/manage, calls.monitor, calls.delete→calls, media.manage→files, ai.use→ai, marketing.use/approve→marketing.
- `aiEnabled` effective = aiEnabled && on('ai').
- Full action list: lead.create, lead.reassign, lead.import, lead.export, lead.delete, whatsapp.send, campaign.create, campaign.approve, campaign.direct, template.manage, whatsapp.monitor, call.office, visit.checkin, unit.hold, unit.book, inventory.manage, approval.review, booking.manage, payment.record, payment.followup, partner.manage, redevelopment.manage, recording.listen, recording.download, recording.manage, calls.monitor, calls.delete, media.manage, ai.use, ai.connector, marketing.use, marketing.approve, bulletin.view, bulletin.manage, duty.manage, kyc.view, reports.view, user.manage, settings.manage, audit.view.
- Screen protection: app starts with FLAG_SECURE ON; after /auth/me apply `screen.block !== false`.
- Re-fetch /auth/me when SSE topic `features` arrives.

Gate order (main.tsx): loading → no user: Login → `user.must_change_password` (truthy): ChangePassword → `mustSetupTwoFactor`: ForcedTwoFactor (web Account flow; native v1 can open WebView `/account` — requireAuth allows `/account*` and `/security/admin-2fa` for that state) → app.

### POST /api/auth/password (authed)
Body `{ "current": string, "next": string (10..128) }`. Web also has a local "confirm" field (must equal next). 200 `{ "ok": true }` and a NEW session cookie (old sessions incl. this one destroyed; remember flag kept). 400 `Your current password is not correct.` / `Choose a different password.` / `Use at least 10 characters.` Then re-GET /auth/me.

### POST /api/auth/logout (authed)
`{}` → `{ "ok": true }`, clears cookie. Web order on logout: POST /account/device/remove {token} first (alerts must not follow a shared phone), then /auth/logout, then clear offline data. Native: also clear cookie store + WebView CookieManager, stop wake/TTS.

### GET /api/meta (public)
`{ "demoMode": bool, "whatsappLive": bool }` (Login shows "Demo installation." when demoMode).

### GET /public/app-info (public, NOT under /api)
`{ "android": { "version": "1.5", "size": bytes, "updated": "...", "notes": "" } | null, "ios_url": "" }`. Android null when feature `app` off or no APK. This is the update check: compare `android.version` with BuildConfig.VERSION_NAME. Download: `GET /archstone-connect-app.apk` or `/app/download` (public, 404 text if none). Page `/app` has QR.

## 2. Real-time updates

`GET /api/events` (authed SSE, admin.ts:275): headers `text/event-stream`; first line `retry: 5000`; comment `: ping` every 25 s; messages:
```
event: change
data: {"topic":"leads"}
```
Topics actually broadcast: leads (68 sites), inventory, inbox, bookings, visits, marketing, ai_jobs, templates, campaigns, partners, approvals, security, sounds, duty, bulletins, features, notifications (per-user), presence, tasks, ai_voice. Web: `liveUpdates` EventTarget; each `useApi(path, topics)` re-fetches when one of its topics arrives. Native: OkHttp SSE (okhttp-sse) or a manual line reader with the cookie; reconnect after 5 s; expose a `SharedFlow<String>` of topics.
Screen → topics used by web:
- Home: /dashboard ['leads','visits','inbox','approvals']; /brief ['leads','visits','inbox']; /followups/summary ['leads','notifications'].
- Leads: /leads ['leads']; /leads-live ['presence'].
- Lead detail: /leads/:id ['leads','inbox','visits','approvals']; next-action ['leads','inbox','visits']; /leads-live?ids=id ['presence'].
- Follow-ups: ['leads','notifications']. Dialer lists: ['leads']. Notifications: ['notifications']. Menu badges /followups/summary: ['leads','notifications','inbox','approvals','visits','security']. Session: ['features'].

## 3. Endpoints per native screen

### 3.1 Splash
GET /auth/me (decide route). Optional GET /public/app-info.

### 3.2 Home (web: REPO/web/src/pages/Dashboard.tsx, server admin.ts:331, insights.ts:132, crm.ts:555)
GET /api/dashboard?project=&owner=&source=&created_from=&created_to= (all optional) →
```json
{
  "trend": { "leads": [14 ints], "calls": [14], "visits": [14], "bookings": [14] },
  "top_telecallers": [...] | null,
  "latest_bookings": [{ "id","status","amount_lakhs","created_at","lead_id","lead_name","tower","unit_number","project_name" }] | null,
  "stats": { "totalLeads": n, "newToday": n, "hot": n, "awaitingResponse": n, "unassigned": n, "unread": n,
             "callsToday": n, "bookedThisMonth": n, "overdueTasks": n, "pendingApprovals": n, "revenueLakhs": number | null },
  "funnel": [{ "stage": "Not Contacted", "count": n }, ... 7 board stages],
  "bySource": [{ "label": "Meta Ads", "value": n }],
  "channels": [{ "label", "value", "today" }],
  "callOutcomes": [{ "label": "Connected", "value": n }],
  "visitsToday": [{ "id","lead_id","scheduled_at","status","lead_name","project_name","host_name" }],
  "myTasks": [{ "id","lead_id","type","due_at","notes","lead_name","temperature" }],   // max 12, own open tasks
  "queue": [{ "id","name","source","stage","temperature","created_at","project_name" }], // telecaller/closing_manager only, max 10
  "leaderboard": [{ "id","name","role","leads","calls_today","visits_month","booked_month" }] // managers only
}
```
GET /api/brief → `{ "items": [string], "links": [string|null], "progress": {...target progress} }`.
GET /api/followups/summary → `{ "overdue": n, "today": n, "upcoming": n, "unread": n, "security_flags": n, "approvals": n, "visits_today": n }` (also feeds bottom-nav badges).
Hot leads: `GET /leads?kind=enquiries&temperature=Hot&sort=score` ; New leads: `GET /leads?kind=enquiries&date...` (server uses created_from/created_to; web "New today" sets created_from = today IST start in UTC) or `sort=newest`.
Home actions: complete `POST /tasks/:id/complete`, snooze `POST /tasks/:id/snooze` (see 3.5).

### 3.3 Leads list (web: REPO/web/src/pages/Leads.tsx; server crm.ts:49, services/filters.ts, services/leadFlags.ts)
GET /api/leads?{query} with:
- `kind`: `enquiries` (Leads page default), `all` (web uses this when a search `q` is typed), `campaign` (campaign-leads page).
- `page` (1-based; pageSize 40; `board=1` → 300 and the web drops `stage`).
- filters: q (name/phone/email/#id), stage, source, temperature, project, owner (id or `none`), label, configuration, created_from, created_to (UTC strings), budget (lt100|100-200|200-500|gt500), budget_max, task (comma list overdue,today,upcoming,none), overdue=1, action, unread=1, waiting=1, list, campaign, adset, ad, disposition, **flag** = `repeat` (Enquired again) | `duplicate` (Possible duplicates) | `callers` (Several callers), sort = activity (default) | newest | oldest | score | budget_high | budget_low | name.
- Web quick filters: My leads (owner=me, LEAD_ROLES only), Hot, Overdue follow-up, New today, Unassigned (count = `unassigned`), Unread, Waiting, Enquired again, Possible duplicates, Several callers.
Response:
```json
{
  "campaign_hidden": n | null, "several_callers": n | null (only with lead.reassign), "duplicate_groups": n | null,
  "leads": [{
    "id","name","phone","email","source","stage","configuration","budget_lakhs","temperature","score",
    "labels": ["..."], "created_at","last_activity_at","unread_count","do_not_contact","wa_opted_out_at","wa_opt_in",
    "utm_campaign","adset","ad","last_disposition","last_comment","last_actor","project_name","owner_name",
    "call_list_name","call_list_kind","next_task_at","phone_masked": bool,
    "flags": { "enquiries": n, "duplicate_ids": [ids], "callers": [{ "id","name","last_at","is_owner","role": ""|"owner"|"pre-sales","called_at","commented_at" }] },
    "live": [{ "name": "", "mode": "viewing"|"calling" }]
  }],
  "total": n, "page": n, "pageSize": 40,
  "stage_counts": { "Not Contacted": n, ... },   // ignores the chosen stage; "All" = sum
  "result_counts": { "Connected": n, ... },
  "unassigned": n, "actions": ["Call back", ...]
}
```
Tag rules (LeadFlags.tsx): Enquired again when `flags.enquiries > 1` (label "Enquired N times"); Possible duplicate when `duplicate_ids.length > 0`; team tag when 2+ callers in 7 days.
GET /api/leads-live?ids=1,2,3 (max 300) → `{ "live": { "<leadId>": [{ "name","mode" }] } }` (others only; viewer excluded). Re-read on topic `presence`.
GET /api/directory → `{ "users": [{ "id","name","role" }], "team_ids": [ids], "canReassign": bool, "customStages": [string], "labels": [{ "name","color": teal|green|amber|red|violet|slate }] }`.
GET /api/projects → `{ "projects": [{ ...projects row, "total_units","available_units","held_units","sold_units" }] }`.
Swipe Call → same call flow as lead detail (3.4 call check). Swipe WhatsApp → web opens CRM inbox `/inbox/:id` (WebView) — or wa.me if not masked.
Stage change from list: POST /leads/:id/stage.

### 3.4 Lead detail (web: REPO/web/src/pages/LeadDetail.tsx, components/LeadFlags.tsx, components/ActivityTimeline.tsx; server crm.ts:229-420, insights.ts:141, scoring.ts:40, dialer.ts:24,134)
GET /api/leads/:id →
```json
{
  "flags": { "enquiries","duplicate_ids","callers" },
  "duplicates": [{ "id","name","phone","email","stage","owner_name" }],
  "live": [{ "name","mode" }],
  "lead": { ...every leads column (id,name,phone,email,source,stage,project_id,configuration,budget_lakhs,preferred_location,timeline,owner_id,presales_id,
            score,temperature,score_reason,labels[],notes,lost_reason,utm_source,utm_campaign,wa_opt_in,wa_opt_in_source,wa_opt_in_at,wa_opted_out_at,
            do_not_contact,last_inbound_at,last_message_at,unread_count,first_response_at,last_activity_at,created_at,updated_at,partner_id,
            sentiment,intent,language,call_list_id,adset,ad,form_name,last_disposition,profile(JSON string),enquired_at,score_factors,
            temperature_set_by,temperature_set_at,temperature_note,hot_at,...),
            "owner_name", "presales_name", "partner_name", "phone_masked" },
  "project": { projects row } | null,
  "calls": [{ "id","status","duration_seconds","simulated","created_at","has_recording","caller","exact","recording_id","recording_simulated" }],
  "protection": "string" | null,
  "documents": [{ "id","type","filename","size","status","in_drive","created_at","uploaded_by_name" }],
  "booking": { "id","status" } | null,
  "timeline": [{ "id","type","title","body","created_at","actor" }],   // newest first, max 200; actor = name ("by name" chip)
  "tasks": [{ ...tasks row (id,lead_id,owner_id,type,due_at,notes,completed_at,created_at,reminded,snoozes,...), "owner_name" }],
  "visits": [{ "id","scheduled_at","status","rating","feedback","pickup","project_name" }],
  "approvals": [approvals rows]
}
```
GET /api/leads/:id/next-action → `{ "action": string, "reason": string }`.
Actions:
- Note: POST /leads/:id/note `{ "body": 1..2000 }` → `{ ok }`.
- Manager note (managers only): POST /leads/:id/manager-note `{ "body": 1..1000 }` → 201.
- Stage: POST /leads/:id/stage `{ "stage": string, "lost_reason"?: string }` → `{ ok }`. Rules: Lost needs lost_reason; Booked refused (bookings via request); a Booked lead only admin/site_head may change.
- Temperature: POST /leads/:id/temperature `{ "temperature": "Hot"|"Warm"|"Cold"|null, "note"?: string<=200 }` (owner or manager).
- Follow-up: POST /leads/:id/tasks `{ "type": 2..30, "due_at": "YYYY-MM-DD HH:MM:SS" UTC, "notes"?: <=500 }` → 201 `{ ok }`.
- Edit: PATCH /leads/:id partial `{ name, phone, email, project_id, configuration, budget_lakhs, preferred_location, timeline, notes, labels[], do_not_contact, profile{} }`.
- Labels: POST /leads/:id/labels `{ "labels": [<=12 strings] }`.
- Call result: POST /leads/:id/call `{ "disposition": DISPOSITION, "notes"?: <=1000, "duration_seconds"?: 0..7200 }` → `{ ok }` (also closes the pending phone call, may move stage). 422 if do-not-contact.
- SMS/email opened: POST /leads/:id/touch `{ "channel": "sms"|"email" }`.
- Office line (only if telephonyLive||demoMode and can('call.office')): POST /leads/:id/dial → 201 result ("Your phone will ring first, then the customer").
- Hand off: POST /leads/:id/handoff `{ "sales_id": int, "notes": 5..1000 }`.
- AI summary: POST /leads/:id/ai/summary → `{ "text" }` (ai.use).
- Site visit (feature visits): POST /visits `{ lead_id, project_id, scheduled_at (UTC), pickup }` — can stay in WebView in v1.

**Phone call flow (port exactly)** — web lib/calling.ts + LeadFlags.tsx `useCallCheck` + `usePresence`:
1. Tap Call → ignore re-taps while running.
2. `GET /leads/:id/recent-callers` (`?dialer=1` in calling session) → `{ "warning": string|null, "recent": [{ "id","name","role","at","ago" }], "live": [{ "name","mode" }], "owner_name": string|null }`. A failed check = no warning (never blocks).
3. If warning: dialog title "Call anyway?", body = warning, confirm "Call anyway" (danger). Cancel → stop.
4. Place: set presence mode `calling`; `POST /dialer/start/:leadId` → 201 `{ ok }` (409 `Save the result of your call with X first.`, 422 DNC) — on error show snackbar and revert to viewing; then remember start time and `ACTION_DIAL`/`ACTION_CALL` `tel:+<digits>`.
5. Only after the call started and only if there was a warning: `POST /leads/:id/call-anyway { "dialer": bool }` (fire-and-forget).
6. Open the call-result sheet; duration = min(7200, seconds since start); POST /leads/:id/call.
Call disabled when `lead.phone_masked` or `do_not_contact`; view-only role (payment_followup) has no action buttons.
**Presence**: `POST /leads/:id/presence { "mode": "viewing"|"calling"|"leave" }` → `{ "live": [{ "name","mode" }] }`. On open, every 20 s while visible (or while calling even if hidden), on resume; `leave` on background (unless calling) and on leaving the screen.
Banner: others viewing → "X is/are also here. Check new comments before writing."; LiveBanner for calling.

### 3.5 Follow-ups (web: REPO/web/src/pages/FollowUps.tsx; server crm.ts:574-631)
GET /api/followups?view=overdue|today|upcoming|done&q=&owner=&project=&type=&due_from=&due_to= →
`{ "tasks": [{ "id","lead_id","type","due_at","notes","completed_at","lead_name","phone","temperature","project_name","owner_name","masked": bool }], "counts": { "overdue","today","upcoming" }, "types": [string] }` (max 200; non-managers see only own tasks).
POST /tasks/:id/complete → `{ ok }`. POST /tasks/:id/snooze `{ "minutes"?: 5..43200 }` or `{ "due_at": "YYYY-MM-DD HH:MM:SS" }` (future) → `{ ok, due_at }`. Web snooze menu: 30 minutes, 1 hour, 3 hours, Tomorrow 10 am, custom date/time; bulk "move to tomorrow".

### 3.6 Calling session (web: REPO/web/src/pages/Dialer.tsx `Session`; server dialer.ts)
GET /api/dialer/lists → `{ "lists": [{ "id","name","created_at","kind","rolling","paused","project_name","waiting","total","untouched","interested" }] }`.
GET /api/dialer/next?list=<id>&skip=<leadId> →
`{ "lead": presentLead(full row) | null, "project": { "name","location","call_script","objections" } | null, "last": { "title","body","created_at" } | null, "pending": bool, "remaining": n, "calls_today": n, "why": "Fresh enquiry"|"Follow-up due"|"Hot lead"|"Campaign list"|"Your lead"|"Result not saved yet" }`; `{ "lead": null, "remaining": 0, "calls_today": n }` = queue clear.
If `pending` → open straight in the result step. Call = 3.4 flow with `dialer=1`. Save = POST /leads/:id/call then (if a follow-up chosen) POST /leads/:id/tasks `{ type ("Call back" or custom), due_at, notes }`, then reload next. Skip = `skip=<lead.id>`. Also GET /api/queue?tab=fresh|followups|hot|campaign|warm|recycled|visits|converted → `{ tabs:[{key,label,count}], tab, rows:[lead...], today:{calls,target,followups_due,overdue,hot,fresh} }` (My work queue).

### 3.7 AI assistant (web: REPO/web/src/components/Assistant.tsx, lib/aiStream.ts, lib/assistantLogic.ts parseSse, lib/voice.ts, lib/wake.ts; server routes/aiExec.ts, services/aiExec/*)
Needs can('ai.use') and on('ai'); aiEnabled false → show "AI is off".
- GET /api/ai/voice/config → `{ "enabled","assistant_name","welcome_message","personality","stt_engine": auto|gemini|browser,"languages": ["en","hi","mr"],"default_language","mode": push|continuous,"speak_replies","rate": 0.7..1.3,"voice_hint","speak_names","silence_seconds","max_clip_seconds","continuous_idle_seconds","wake_word": bool,"gemini_ready","writes_enabled" }`.
- POST /api/ai/converse/stream (Accept: text/event-stream) body `{ "message": 1..4000, "conversation_id"?: int, "lead_id"?: int, "voice"?: bool, "lang"?: "en"|"hi"|"mr" }`. Stream: `event: step` `{ "label" }` (0..n), then exactly one `event: done` (= ConverseResult) or `event: error` `{ "status", "error" }`; `: ping` every 15 s. Pre-stream failures (permission/validation/rate) return plain JSON error with non-200. Fallback when 404/405/501/502/503/504 non-JSON or not event-stream: POST /api/ai/converse (same body) → ConverseResult. Never re-ask after a stream started.
- ConverseResult: `{ "conversation_id", "text" (markdown), "tools": [{ "name","label","ok" }], "provider","model","cost_usd", "action"?: CardView, "job"?: JobView, "ms"?, "model_label"? }`.
- CardView: `{ "id","key","tool","label","summary","question","records": [{ "lead_id"?,"user_id"?,"name","from"?,"to"?,"note"? }],"count","risk": "normal"|"high","needs_reason","warnings": [],"status","expires_at","outcome","voice_ok","needs_approval" }`.
- Confirm: POST /ai/actions/:id/confirm `{ "key", "via": "tap"|"voice", "reason"?: <=300 (when needs_reason), "typed_count"?: int (high risk) }` → `{ "action": CardView, "replayed"?: true }`. Cancel: POST /ai/actions/:id/cancel `{ "key", "via" }` → `{ action }`. Re-read: GET /ai/actions/:id → `{ action }`. 400 = input problem (card unchanged); other errors → re-GET the card.
- History: GET /ai/conversations → `{ conversations: [{ id,title,lead_id,created_at,updated_at }] }`; GET /ai/conversations/:id → `{ id,title,lead_id,created_at,updated_at, lines: [{ role: user|assistant, text, at, action_id? }], actions: [CardView] }`.
- Commands/jobs: GET /ai/commands/mine → `{ commands: [{ id,name,description,triggers }] }`; POST /ai/jobs `{ command_id, conversation_id? }` → `{ job }`; GET /ai/jobs/:id → `{ job }`; POST /ai/jobs/:id/cancel. JobView in web/src/lib/api.ts.
- Voice in native: Android SpeechRecognizer (no MediaRecorder, so `/ai/voice/transcribe` — Gemini STT from a recorded clip — is NOT used natively). Send with `voice: true, lang`.
- Read aloud: TextToSpeech, only when `speak_replies` and not muted, only on screen, text = `speakable(reply.text, { lang, names: config.speak_names, maxChars: 700 })`; card: `cardSpoken(summary, lang, speak_names) + ON_SCREEN[lang]`. **Port REPO/shared/voiceText.ts exactly** (speakable, cleanInline, sentenceChunks, confirmWord, confirmPrompt, cardSpoken, DETAILS_ON_SCREEN, NOT_LEAD_WORDS/lastWord): it strips markdown, links, `[... hidden]` markers, lead ids (and names before ids when speak_names is false), and NEVER speaks 10+ digit numbers (phones, Aadhaar, accounts) while keeping dates; money words for en/hi/mr. This is "the existing read-aloud rule". LANG_TAGS en-IN/hi-IN/mr-IN; TTS fallback mr→hi-IN, en→UK→US (MainActivity.chooseLanguage).
- Wake word: port REPO/shared/wakeWord.ts `matchWake()` (greetings set, start-only "a/ae/eh", c/r/m spellings, Devanagari). Debounce 3000 ms. Allowed only if `config.enabled && config.wake_word !== false`, device switch `archstone.wake` (default off), screen visible. Speech-recognizer loop rules: see 4.3.
- Voice confirm words: shared/voiceText.ts confirmWord (only if card.voice_ok).

### 3.8 Notifications (web: REPO/web/src/components/Layout.tsx ~559; server admin.ts:287)
GET /api/notifications → `{ "notifications": [{ "id","user_id","title","body","link","read_at","created_at","kind","sound": new_lead|message|reminder|approval|visit|success|other, "spoken_key"?, "priority"? }] (latest 30), "unread": n, "spoken": { "on": bool, "min_priority": "high"|"normal"|"low" } }`. POST /api/notifications/read `{}` → marks all read. Links are app paths: `/leads/<id>`, `/followups`, `/followups?owner=N`, `/dial`, `/hot`, `/approvals`, `/campaigns`, `/security`, `/reports`, `/marketing...`, `/calls?tab=phones...`, `/ai-center#...`, `/settings?tab=Security`, `/inbox/<id>`. Only accept `^/(?!/)` (device.ts `safeLink`). Map native: `/leads/:id` → LeadDetail, `/followups*` → Follow-ups, `/dial` → Calls, `/hot` → Leads(Hot), `/` → Home; everything else → WebView screen at base+link.

### 3.9 More / profile / misc
- GET /api/account → `{ two_factor, admin_rule_blocks, recovery_left, google_available, google_connected, google_email, push_key, push_enabled, alert_prefs, has_phone, app_push_ready, app_devices, quiet, spoken_company: { enabled, allowed } }`.
- Push device: GET /api/account/app-firebase → `{ "config": { "project_id","sender_id","app_id","api_key" } | null }` (public Firebase client options; pass to ArchstoneFirebase.configure). POST /api/account/device `{ "token": 20..4096 }` → 201; POST /api/account/device/remove `{ token }`. Web registers after login and every time the app returns to the foreground; waits up to 60 s for the FCM token.
- Screen capture report: POST /api/security/screen-capture `{ "kind": "screenshot"|"recording", "screen": route string <=200 }`.
- Call sync pairing: POST /api/mobile-app/call-sync-code → `{ "code", "server", "minutes" }` (403 when feature `calls` off).
- WebView sections (More): links from Layout.tsx nav, gated the same way: /assistant(ai.use, ai), /queue, /hot, /campaign-leads(dialer), /inbox, /performance(performance), /visits(visits), /calendar(calendar), /projects(projects), /files(files), /approvals(roles admin+CLOSING, approvals), /bookings(BOOKING_ROLES, bookings), /payments(payment.followup, payments), /routing(settings.manage, routing), /marketing(marketing.use, marketing), /campaigns(campaign.create, campaigns), /partners(partner.manage, partners), /redevelopment(redevelopment.manage, redevelopment), /reports(reports.view, reports), /monitor(whatsapp.monitor, monitor), /calls(calls.monitor or recording.manage, calls), /team(user.manage), /workplace((duty&&duty.manage)||(bulletin&&bulletin.manage)), /ai-center + /ai-audit(settings.manage, ai), /security(admin), /settings(settings.manage), /account, /leads/duplicates. WebView must share the cookie: copy `archstone_session` into CookieManager for the CRM host (and back on change), only for the CRM https host.

## 4. Native capabilities of app 1.5 to port

Source of truth: REPO/mobile/android (identical to the build mirror D:/crmapp/android except generated `assets/` and `res/xml/config.xml` from Capacitor). Files: app/src/main/java/com/archstone/connect/{MainActivity.java (741 lines), ArchstoneApplication.java, ArchstoneFirebase.java, ArchstoneMessagingService.java, AlertSound.java}, app/src/main/AndroidManifest.xml, res/raw/crm_{bell,chime,glow,knock,ping,pop,success,visit}.wav, res/drawable/ic_notification.xml, mipmap ic_launcher*, drawable*/splash.png, values/ic_launcher_background.xml (#15181E).

### 4.1 Manifest (app)
- `<uses-sdk tools:overrideLibrary="com.archstone.callsync"/>` (only because 1.5 had minSdk 24; 2.0 minSdk 26 → not needed).
- queries: package `com.archstone.callsync`; intent `android.intent.action.TTS_SERVICE`; intent `android.speech.RecognitionService`.
- application: name `.ArchstoneApplication`, allowBackup=false, fullBackupContent=false, dataExtractionRules=`@xml/data_extraction_rules` (resource comes from callsync res), usesCleartextTraffic=true (only needed for the debug sandbox; prefer a debug network-security-config), supportsRtl.
- MainActivity: singleTask, exported, LAUNCHER, theme splash.
- service `.ArchstoneMessagingService` exported=false, action `com.google.firebase.MESSAGING_EVENT`.
- FileProvider `${applicationId}.fileprovider` (Capacitor uploads; native likely not needed).
- Permissions: INTERNET, ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION, POST_NOTIFICATIONS, DETECT_SCREEN_CAPTURE, DETECT_SCREEN_RECORDING, RECORD_AUDIO, MODIFY_AUDIO_SETTINGS, uses-feature microphone required=false.

### 4.2 Push (port as Kotlin, same prefs names so a 1.5 install keeps its data)
- ArchstoneApplication.onCreate → `ArchstoneFirebase.start(ctx)`.
- ArchstoneFirebase: prefs `archstone-firebase`, key `config` (JSON project_id/sender_id/app_id/api_key from /account/app-firebase). start(): init FirebaseApp from saved options if none. configure(json): skip empty; if same json and app running → refreshToken; if same project_id+app_id → refreshToken; else delete current FirebaseApp, clear token, initializeApp, refreshToken. refreshToken: FirebaseMessaging.getToken → saveToken.
- No google-services.json exists in D:/crmapp/android/app or REPO/mobile/android/app (checked: absent), so the google-services plugin is not applied; Firebase works only from the server-provided config. Keep that path (and the try/apply-if-present Gradle logic if wanted).
- ArchstoneMessagingService: prefs `archstone-push` key `token`; onNewToken → save. Channels (silent sound, vibration on): `alerts_v2` "General alerts" DEFAULT; `new_leads_v2` "New leads" HIGH; `follow_ups_v2` "Follow-up reminders" HIGH; delete old `alerts`, `new_leads`, `follow_ups`. Channel by data.kind: new_lead→new_leads_v2; followup|overdue|team→follow_ups_v2; else alerts_v2. Data-only message `data = { title, body, link, kind, sound, volume, sound_url?, sound_v? }` (server services/fcm.ts:133, body is "Open Archstone Connect for details." or empty). Notification: small icon `R.drawable.ic_notification`, title/body, PRIORITY_HIGH, autoCancel, tap PendingIntent → MainActivity with extra `archstone_link` = data.link, flags SINGLE_TOP|CLEAR_TOP, request code = currentTimeMillis, FLAG_UPDATE_CURRENT|FLAG_IMMUTABLE. Then `AlertSound.play(ctx, data)`.
- Deep link: MainActivity reads extra `archstone_link` in onCreate (pending) and onNewIntent (navigate now). Native: validate `^/(?!/)` then route (3.8).

### 4.3 AlertSound (port 1:1)
Built-ins map chime/pop/bell/visit/knock/success/ping/glow → res/raw/crm_*.wav. `sound` = `builtin:<key>` | `upload:<id>` | `none`; missing → fallback by kind (new_lead chime, message pop, followup/overdue/team bell, else ping). Skip when `none`, when app visible (1.5: the page played its own sound — in native, decide: either keep skipping and play in-app, or play always), when ringer not NORMAL or DND (interruption filter > ALL), and within 2000 ms of the last. Volume `volume` 0..100 (default 70). MediaPlayer USAGE_NOTIFICATION / SONIFICATION. Upload: id `\d{1,9}`, sound_v `[a-f0-9]{1,32}`, url must be the CRM https host, download with the session Cookie (1.5 took it from WebView CookieManager — native: from the OkHttp cookie store), 5 s timeouts, max 1 MB, file `filesDir/crm-sounds/<id>-<v>.snd`, delete older versions; unplayable file → delete + fallback.

### 4.4 Screen protection and capture detection
- FLAG_SECURE set in onCreate before content; cleared only when /auth/me `screen.block === false` (re-check on topic `features`).
- Android 14+ `registerScreenCaptureCallback(mainExecutor)` in onStart / unregister in onStop → report "screenshot"; Android 15+ `windowManager.addScreenRecordingCallback` (also report if initial state VISIBLE) / remove in onStop → "recording". Each → POST /security/screen-capture `{ kind, screen: current route }`. Wrap in try/catch.

### 4.5 TTS (port; no microphone)
TextToSpeech created lazily; queue one pending utterance while the engine starts; retry engine after failure; QUEUE_FLUSH, STREAM_MUSIC, rate clamp 0.5..2 (server rate 0.7..1.3); text cap 4000 chars; events start/end/error/no-voice (ERROR_NOT_INSTALLED_YET → no-voice). Language choice: tag, else mr→hi-IN, en→Locale.UK→Locale.US, else no-voice. Never speak in background: onPause → stop; speaking while not visible → "end".

### 4.6 "Hey CRM" wake word (port; foreground-only, opt-in)
`wakeCanListen = SpeechRecognizer.isRecognitionAvailable()` at start (no permission asked). Start only after the person turned the switch on; if RECORD_AUDIO not granted: ask only when `ask` (right after the tap) else report denied. Recognizer: on-device first (API 33+ `isOnDeviceRecognitionAvailable` → `createOnDeviceSpeechRecognizer`), fall back to normal on LANGUAGE_NOT_SUPPORTED/UNAVAILABLE; intent FREE_FORM, EXTRA_LANGUAGE, PARTIAL_RESULTS, PREFER_OFFLINE, MAX_RESULTS 3, CALLING_PACKAGE, complete/possibly-complete silence 3000 ms. Loop: results/no-match/speech-timeout → restart after 250 ms (2000 ms after 3+ quiet turns); BUSY → destroy, 1000 ms; other errors → backoff 1/2/5/10 s; INSUFFICIENT_PERMISSIONS → off + denied. Stale-listener guard. Top result trimmed to 500 chars, run `matchWake`. onPause: stop + destroy (keep wish), onResume: restart after 500 ms; leaving the assistant screen stops it. States reported to UI: listening/partial/final/error/denied/unsupported/stopped. Mic is released ~150 ms before the assistant's own SpeechRecognizer takes over.

### 4.7 Microphone policy
1.5 allowed mic only for the CRM https origin and audio-only WebView requests (VoiceChromeClient). Native 2.0: mic only from the assistant's mic button and the Hey CRM loop; in the in-app WebView deny all `onPermissionRequest` (or audio-only for the CRM host if the web assistant is opened there). No MediaRecorder/AudioRecord anywhere.

### 4.8 Back, insets, bars
1.5 forced dark bars (#15181E) and padded for systemBars|displayCutout|ime; back = WebView back else finish. Native: edge-to-edge Compose insets, predictive back (`android:enableOnBackInvokedCallback="true"`), WebView screen handles its own history before popping.

### 4.9 Notification permission
1.5 asked POST_NOTIFICATIONS at launch (API 33+). 2.0: moved into the onboarding screen.

### 4.10 Call sync (module `callsync`)
- Source: REPO/callsync/app/src/main (java/com/archstone/callsync/*.kt: Api, CallWatch, CaptureWatch, Compat, DeviceInfo, DiagnosticsActivity, Finder, LoginActivity, MainActivity, Notifier, PermissionsActivity, QueueDb, SetupWizardActivity, Store, SyncService, SyncWorker, Ui, UploadWorker; res incl. xml/data_extraction_rules.xml, Theme.CallSync). Build copy D:/callsync (identical). Library wrapper: REPO/mobile/android/callsync-lib/ {build.gradle, AndroidManifest.xml, res/values/callsync_bools.xml (false), res/values-v26/callsync_bools.xml (true)}; build.gradle points `def callSyncSrc = file('../../../callsync/app/src/main')` (relative: works from REPO/mobile/android and from D:/crmapp/android with D:/callsync). For REPO/mobile/native/callsync-lib the same `../../../callsync` resolves to `D:/Projects/callsync` — WRONG; use `../../callsync/app/src/main` (from mobile/native/callsync-lib → REPO/callsync) or an absolute/rootDir-based path, and mirror D:/crmapp/native + D:/callsync for the space-free build.
- Library config: namespace `com.archstone.callsync`, minSdk 26, target = app's, buildConfigFields `VERSION_NAME="2.6-in-crm-app"`, `VERSION_CODE=8`, `DEFAULT_SERVER="https://crm.pyunoraomkar.com"`, `IN_CRM_APP=true`; viewBinding + buildConfig on; Java/JVM 17; plugins com.android.library + org.jetbrains.kotlin.android; deps androidx.core:core-ktx:1.17.0, appcompat:1.7.1, com.google.android.material:material:1.13.0, androidx.work:work-runtime-ktx:2.10.0. (Keep unchanged; bumping VERSION_CODE is optional and is what the CRM sees — leaving 8 keeps behaviour identical.)
- Library manifest permissions: INTERNET, ACCESS_NETWORK_STATE, READ_CALL_LOG, READ_MEDIA_AUDIO, READ_EXTERNAL_STORAGE (maxSdk 32), POST_NOTIFICATIONS, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE, RECEIVE_BOOT_COMPLETED; queries intent DIAL. Explicitly NOT: READ_PHONE_STATE, READ_CONTACTS, RECORD_AUDIO, MANAGE_EXTERNAL_STORAGE, SMS, accessibility. Components: activities MainActivity, LoginActivity, PermissionsActivity, SetupWizardActivity, DiagnosticsActivity (exported=false, Theme.CallSync); service `.SyncService` foregroundServiceType=specialUse with PROPERTY_SPECIAL_USE_FGS_SUBTYPE text, enabled=@bool/callsync_enabled; receiver `.BootReceiver` BOOT_COMPLETED + MY_PACKAGE_REPLACED.
  - So onboarding "Phone & call log" = READ_CALL_LOG; plus "recordings" = READ_MEDIA_AUDIO (API 33+) / READ_EXTERNAL_STORAGE (≤32) (`Finder.audioPermission()`); battery = ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS with `package:` uri (fallback ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS). Callsync's own PermissionsActivity also has an SAF folder picker (OpenDocumentTree) for the recordings folder — that stays inside callsync's setup.
- How 1.5 starts it: NOT at launch. Only from the CRM Account page via the JS bridge: web gets `POST /api/mobile-app/call-sync-code` → `{code, server}`, calls `ArchstoneApp.openCallSync(code, server)`. MainActivity (API ≥ 26 only, CRM page only) ignores the page's server and uses `com.archstone.callsync.BuildConfig.DEFAULT_SERVER`; if `!(store.signedIn && store.token != null)` and code non-empty → start `com.archstone.callsync.LoginActivity` with extras `com.archstone.callsync.PAIR_CODE` (LoginActivity.EXTRA_PAIR_CODE) and `com.archstone.callsync.SERVER` (EXTRA_SERVER); else start `com.archstone.callsync.MainActivity`. Status for the page (`callSyncStatus()`): `{available:false, reason:"android"}` below API 26; else `{available:true, signed_in, waiting_for_notice: signed_in && store.noticeGate, name: store.userName, separate_app: package com.archstone.callsync installed}`. After that callsync runs on its own (SyncService, workers, BootReceiver after reboot / package replaced). Native 2.0: replace the bridge with a "Call sync" row (More/Settings and onboarding) calling the same code path directly; no JS bridge needed (WebView pages that call `window.ArchstoneApp.*` will just see it missing — Account page then shows its non-app text). Store prefs file `callsync` (token AES-GCM in Keystore) survives the update because the package id is the same.

### 4.11 Other things 1.5 did through the bridge (all go native)
`pushToken()`, `configureFirebase(json)`, `takeLink()`, `setScreenProtection(on)`, `micVoice()`, `ttsSpeak/ttsStop`, `wakeAvailable/wakeStart/wakeStop`; callbacks `archstoneTts`, `archstoneWake`, `archstoneOpen`, `archstoneCapture`. None needed by native screens.

## 5. Brand tokens (REPO/web/src/styles.css, default theme "Archstone" orange)

Light (:root): bg #F5F4F2, surface #FFFFFF, surface-2 #F8F7F5, ink #1B1F27, body #3B4049, muted #6B7079, line #E6E3DF, brand #B9531B, brand-strong #A8481A, brand-soft #FCEBDF, brand-ink #9A4215, brand-2 #E86920, accent #2F6B8A / soft #E3EFF5 / ink #1F4F68 (info = accent), ok #0F9D76 / #E1F5EE / #0B6B51, warn #B7791F / #FDF3DC / #7A4D0B, danger #DC2626 / #FDEAEA / #991B1B, wa #128C4B / #DCF3E5, violet #7C5CD6 / #EFEAFD / #5236A8, gold #D4931F / #FDF1DC / #87560C, nav-from #15181E, nav-to #1F232B, nav-ink #CBD5E1, nav-muted #94A3B8, nav-accent #F5A25D, banner #A8481A→#7A3412, chart-1 brand, chart-2 #0F9D76, chart-3 accent, chart-4 #7C5CD6.
Dark (.dark): bg #111317, surface #1A1D23, surface-2 #22262E, ink #F1F5F9, body #CBD5E1, muted #94A3B8, line #30343D, brand #E86920, brand-strong #F08A4B, brand-soft #3A2316, brand-ink #F5A877, brand-2 #F5A25D (brand carries DARK text in dark mode), accent #6FB0D0 / #16303D / #A9D3E7, ok #34D399 / #0F2E25 / #A7F3D0, warn #FBBF24 / #3A2A0B / #FDE68A, danger #F87171 / #3B1414 / #FECACA, wa #128C4B / #17452F, violet #A78BFA / #251C45 / #DDD6FE, gold #FBBF24 / #3A2A0B / #FDE68A, nav-from #0C0E11, nav-to #15181E, chart-2 #34D399, chart-4 #A78BFA.
Brand gradient light: 135deg mix(brand-2 42%, brand) → brand @48% → mix(brand-strong 74%, #2B1D17). Motion: out cubic-bezier(0.16,1,0.3,1), in-out (0.65,0,0.35,1); durations 120/180/260 ms, charts 700 ms. Body 15 px / 1.5. Optional alt themes in the same file: teal, indigo, emerald, ocean, plum (brand-only overrides).
Fonts: `--font-sans: 'Anek Latin'` (weights 400/500/600/700), `--font-display: 'Playfair Display Variable'`. Files (woff/woff2 only — Android res/font needs TTF/OTF; convert with Python fontTools 4.69.1 + brotli, both installed):
- REPO/node_modules/@fontsource/anek-latin/files/anek-latin-latin-{400,500,600,700}-normal.woff2 (+ .woff)
- REPO/node_modules/@fontsource-variable/playfair-display/files/playfair-display-latin-wght-normal.woff2 (variable; also latin-ext). No TTFs exist in node_modules.
Logo/brand assets:
- REPO/web/public/logo.svg (dark text, 9123 B) and logo-light.svg (for dark backgrounds, 9123 B); logo.png / logo-light.png 1700x310; mark.svg (512 viewBox: rounded rect #1B1F27 rx112, white arch path, orange #E86920 triangle — easy to hand-convert to a VectorDrawable); icon-192.png, icon-512.png, apple-touch-icon.png; REPO/mobile/www/logo.png (1700x310).
- Existing launcher icons and notification icon: REPO/mobile/android/app/src/main/res/{mipmap-*/ic_launcher*.png, mipmap-anydpi-v26/ic_launcher(.xml,_round.xml), drawable-v24/ic_launcher_foreground.xml, drawable/ic_launcher_background.xml, drawable/ic_notification.xml, drawable*/splash.png}, values/ic_launcher_background.xml #15181E. Reuse them.

## 6. Gradle / toolchain (offline cache = D:/AndroidDev/gradle)

- JDK: D:/AndroidDev/jdk = Temurin 21.0.13.1. SDK: platforms android-36 only; build-tools 35.0.0 only (apksigner at D:/AndroidDev/sdk/build-tools/35.0.0/apksigner.bat, aapt2 in the same folder); platform-tools, cmdline-tools present.
- Wrapper: D:/crmapp/android/gradle/wrapper/{gradle-wrapper.jar, gradle-wrapper.properties} (also D:/crmapp/android/gradlew(.bat), REPO/mobile/android/gradlew(.bat)); distributionUrl `gradle-8.14.3-all.zip`; distribution cached at D:/AndroidDev/gradle/wrapper/dists/gradle-8.14.3-all.
- Cached plugins: AGP `com.android.tools.build:gradle:8.13.0`; Kotlin `kotlin-gradle-plugin:2.2.20` (+ org.jetbrains.kotlin.android marker); `com.google.gms:google-services:4.4.4`. kotlin-stdlib 1.8.22/2.0.21/2.2.0/2.2.20.
- Cached libs: firebase-messaging 24.1.2, androidx.work:work-runtime-ktx 2.10.0, material 1.13.0, core-ktx 1.13.0/1.17.0, appcompat 1.7.1, webkit 1.12.1/1.14.0, core-splashscreen 1.0.1/1.2.0, activity 1.8.0/1.11.0, fragment 1.5.4/1.8.9, lifecycle-runtime/viewmodel 2.6.1/2.6.2, kotlinx-coroutines-android 1.6.4/1.7.3/1.8.1, tink 1.7.0, junit 4.13.2.
- **NOT cached** (need network on first build): Compose BOM / ui / material3 / material-icons-extended / ui-test, activity-compose, navigation-compose, lifecycle-viewmodel-compose / runtime-compose, Kotlin compose compiler plugin (`org.jetbrains.kotlin.plugin.compose` 2.2.20, artifact kotlin-compose-compiler-plugin-embeddable) and serialization plugin, kotlinx-serialization-json, OkHttp (+ okhttp-sse, mockwebserver), Retrofit (+ kotlinx-serialization converter), androidx.security:security-crypto, DataStore, Coil, Robolectric, Roborazzi, androidx.test ext. Network check: dl.google.com (Google Maven) and repo.maven.apache.org both answered HTTP 200, so online resolution works; Robolectric additionally downloads its android-all jar on first test run (needs network or `robolectric.offline` setup).
- Existing gradle.properties: `org.gradle.jvmargs=-Xmx1536m`, `android.useAndroidX=true` (raise Xmx for Compose + Robolectric, e.g. 3–4 g).
- Kotlin 2.2.20 with AGP 8.13.0 is the known-good pair here (callsync already builds with it). Compose compiler must be the Kotlin plugin of the same version (2.2.20).
- 1.5 build: Groovy DSL, versionCode 6, versionName "1.5", minSdk 24, compile/target 36, assembleDebug with default debug keystore at `~/.android/debug.keystore` (exists; not read). Last 1.5 APK: D:/crmapp/android/app/build/outputs/apk/debug/app-debug.apk (useful for an apksigner cert comparison).
- Paths with a space: 1.5 was built from D:/crmapp (space-free mirror) with callsync source mirrored at D:/callsync.

## 7. Useful test fixtures for JSON shapes
REPO/tests/*.test.ts (e.g. api.test.ts, dialer.test.ts, filters.test.ts, ai-stream-g.test.ts, ai-voice.test.ts, android-mic.test.ts, call-sync-pair.test.ts, duplicates-page.test.ts, features.test.ts, firebase-app.test.ts) and REPO/tests/helpers.
