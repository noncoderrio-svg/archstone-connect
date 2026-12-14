# Web to native parity checklist (contract F.1)

Source of truth: every route in `web/src/main.tsx`, and every tab, modal, drawer and section inside each page.
Native code checked: `mobile/native/app/src/main/java/com/archstone/connect/ui/**` (phases 1-3).

Legend
- ✓ already native (in the Kotlin app, no WebView)
- ✗ missing (no native equivalent yet; listed under "Remaining gaps" at the end)
- N/A with an owner-visible reason

Rule from contract F: no WebView anywhere. Status 2026-12-14 (final merge): the app has no WebView, no WebScreen and no "open on computer" card; every route below opens a native screen through `ui/shell/AppRoutes.kt` with the web's gates.
API endpoints: see `native-api-map.md`; web endpoints are quoted below where they define the screen.

---

## 0. Route inventory (`web/src/main.tsx`)

| Route | Web page | Gate | Native status | Native route |
|---|---|---|---|---|
| (signed out) | Login | none | ✓ | `ui/signin` |
| (must change password) | ChangePassword | user.must_change_password | ✓ | `ui/signin` ChangePasswordScreen |
| (forced 2FA) | ForcedTwoFactor / TwoFactorSetup | mustSetupTwoFactor | ✓ AppRoot Gate.TwoFactor = native `TwoFactorScreen(forced = true)` | `ui/account/TwoFactorScreen.kt` |
| `/` | Dashboard | none | ✓ (managers/admins: Sales funnel, Last 14 days, Money, Where leads come from, Call outcomes, Calls and recordings, Team follow-ups, Team leaderboard, Top telecallers, Latest bookings with Erase; see 9.0) | `home` |
| `/leads` | Leads | none | ✓ (see 9.1) | `leads` |
| `/campaign-leads` | CampaignLeads | feature dialer | ✓ | `work/campaign` |
| `/leads/duplicates` | Duplicates | none | ✓ | `duplicates?lead=` |
| `/leads/:id` | LeadDetail | none | ✓ except Change Pre-sales and the offline queue (see 9.2 and 11) | `lead/{id}?open=` |
| `/leads/:id/cost-sheet` | CostSheet | feature projects | ✓ | `ops/costsheet/{lead}` |
| `/bookings/:id/receipt/:paymentId` | Receipt | feature payments | ✓ | `booking/{id}/receipt/{paymentId}` |
| `/inbox`, `/inbox/:id` | Inbox | none | ✓ | `work/inbox`, `work/inbox/{id}` |
| `/campaigns` | Campaigns (Broadcasts and templates) | campaign.* / template.manage | ✓ | `broadcasts?tab=` |
| `/projects`, `/projects/:id` | Projects | none; Add project settings.manage; edit admin/site head; flats inventory.manage; prices and erase admin | ✓ Add/Edit project, Upload sheet (Check, Save), Change flats, Floor plan, Edit flat, Delete flat / shown flats / project, Erase booking, Files chips (see 9.8) | `projects`, `project/{id}` |
| `/visits` | Visits | none | ✓ | `visits` |
| `/approvals` | Approvals | none | ✓ | `approvals` |
| `/reports` | Reports | none | ✓ | `reports` |
| `/team` | Team (People, Structure, Permissions, Targets) | user.manage | ✓ (Permissions tab = More → Permissions; a person's overrides = Team → person → Permissions) | `team`, `ops/permissions`, `ops/user-permissions/{id}` |
| `/settings` | Settings (14 tabs) | settings.manage; Features + Mobile app admin only | ✓ | `settings?tab=`, `settings/security?tab=`, `settings/calls-ai` |
| `/security` | SecurityAlerts | admin | ✓ | `security-alerts` |
| `/ai-center` | AiCenter | feature ai + settings.manage | ✓ | `ai-center` |
| `/ai-audit` | AiAudit | feature ai | ✓ | `ai-audit` |
| `/assistant` | AssistantPage | feature ai | ✓ incl. Past chats | `assistant?listen=&q=&lead=` |
| `/queue` | WorkQueue | none | ✓ | `work/queue` |
| `/hot` | HotLeads | none | ✓ | `work/hot` |
| `/workplace` | Workplace (Duty and Bulletin) | duty.manage / bulletin.manage | ✓ | `ops/workplace` |
| `/account` | Account | none | ✓ (+ Two-factor sign-in, `/account/2fa`) | `account`, `account/2fa` |
| `/calendar` | Calendar | none | ✓ | `calendar` |
| `/followups` | FollowUps | none | ✓ (see 9.3) | `followups` |
| `/routing` | LeadRouting | settings.manage | ✓ | `routing?tab=` |
| `/performance` | Performance | none | ✓ | `performance?owner=` |
| `/dial` | Dialer (calling lists) | lead.import / lead.reassign | ✓ (Calls tab = one-by-one session; `/dial?lists`, `/dial/lists` = lists) | `calls`, `ops/dial` |
| `/files` | Media | none | ✓ | `files` |
| `/monitor` | Monitor (WhatsApp monitor) | settings.manage / whatsapp.send | ✓ | `ops/monitor` |
| `/bookings` | Bookings | none; Erase booking admin | ✓ incl. admin Erase booking (preview, reason, typed ERASE) | `bookings`, `booking/{id}` |
| `/payments` | Payments | none | ✓ | `payments` |
| `/partners` | Partners | none | ✓ | `partners` |
| `/marketing` | Marketing AI | none (admin in nav) | ✓ | `marketing?tab=` |
| `/redevelopment` | Redevelopment | none | ✓ | `redevelopment` |
| `/calls` | Calls and Recordings (7 tabs) | calls.monitor / recording.manage / user.manage / calls.delete | ✓ `callsdash` tabs Overview (all tiles, Call mix, conversions & AI temperature, Needs attention, Employees, Recording storage), Calls (full list: filters, sort, select all, details with How matched + audit, Link / Take off the lead / Bring back / Not a customer, delete), Recordings (player with AI panel, Download, Delete, Who opened), Phones; Review queue, Phones admin, Trash, Access = `admin-calls?tab=` | `callsdash`, `admin-calls?tab=` |
| (component) BuyerPortal | buyer-facing portal | buyer session | N/A: customer-facing, not a staff screen; staff see the same data in Bookings/Payments | none |
| `*` | redirect to `/` | | ✓ unknown paths open nothing and show "That page is not open to your account." | shell |

More (ui/more) lists every section the person's permissions and company features allow (`data/CrmSections.kt`, same rules as web Layout.tsx NAV), grouped Daily work / Sales / Growth / Admin / Account like the web sidebar; admin pages appear only for people the web would show them to. Search uses the same list. Unit test `shell/AppRoutesTest.kt` checks that every listed entry opens a native route for admin, telecaller, sourcing manager, closing manager and payment follow-up, and that admin pages stay closed to employees.

---

## 1. Settings (`/settings`, web/src/pages/Settings.tsx)

### 1.0 Settings hub — P1
- ✓ Header band "Settings", subtitle "Rules, alerts, connections and security for the whole team."
- ✓ Groups: General (Features, Mobile app, Rules, Labels); Alerts and automation (Calls and AI, Alerts, Sounds, Workflows, Automations, Reports); Data and security (Integrations, Security, Deleted leads, Audit log)
- ✓ Gate: Features and Mobile app shown only when `is_admin`; whole page needs settings.manage
- ✓ Deep link `?tab=<name>` opens that tab (used by "switched off" page)
- ✓ Loading spinner, error note on `/settings` failure
- ✓ Better-than-web: search inside settings (contract F.3), sticky Save per section, success only after server confirms
- ✓ Footer note: last automatic backup time, WhatsApp quality update event (Integrations tab)

### 1.1 Features tab (FeatureSwitches, `/features`) — P1
- ✓ Every feature switch (list from `/features`), current on/off
- ✓ "Undo changes" (ghost) resets to saved
- ✓ Confirm dialog "Save feature switches?" listing what changes, "Go back" / confirm
- ✓ Gate: admin only

### 1.2 Mobile app tab (MobileAppSettings, `/mobile-app`, `/mobile-app/links`) — P1
- ✓ Card "Android app": current file, version, what's new, Download, Remove (confirm "Remove the Android app?")
- ✓ Upload new APK: Version (e.g. 1.2.0), What's new (optional), upload progress bar
- ✓ Card "Download page": link + QR code, copy/share, "Open page"
- ✓ Card "iPhone app": TestFlight link field, Save
- ✓ Gate: admin only

### 1.3 Rules tab (Rules + ScoringCard, `/settings`, `/scoring`, `/projects`) — P1
- ✓ First response alert (minutes); Unit hold time (hours); Site head discount limit (%); Office opens / closes (hour)
- ✓ Lead assignment mode; Quiet lead alert (days, 0 off); Auto-reassign after (days, 0 off); Follow-up nudge after (days)
- ✓ Daily WhatsApp broadcast limit; Cost per marketing message (₹); Extra pipeline stages (comma list)
- ✓ Keep call recordings for (days, 0 forever)
- ✓ Payment milestones list: Milestone name, Percent, Remove, Add
- ✓ Lead scoring card (admin only): Hot from, Warm from, WhatsApp replies most, Lost or unqualified at most, per-signal weights, reset defaults, Save

### 1.4 Labels tab (LabelSettings, `/labels`) — P1
- ✓ Rows: Label name, Label colour picker, Remove label; Add label; Save
- ✓ Labels modal component (components/Labels.tsx) reuse for pickers

### 1.5 Workflows tab (Workflows, `/workflows`) — P1
- ✓ Card "Workflow rules — If this happens, do that, automatically."; empty "No rules yet"
- ✓ Row: name, when/then summary, on/off toggle, Edit, Delete rule (confirm)
- ✓ Rule editor: Rule name; When (trigger); Stage; Quiet for (days); Only for source / score / project; Then (action); Follow-up type; Due after (minutes); Label; Alert text; Assign to; Template (hint: consent and MahaRERA checks still apply); Cancel / Save

### 1.6 Alerts tab (AlertRules, `/settings/alerts`, `/directory`, `/account/pins/reset-all`) — P1
- ✓ Spoken alerts: per-alert "Read aloud" switches; Add a person (directory picker)
- ✓ Follow-up reminders: Remind before due (min); Repeat overdue alert every (min); Overdue alerts per follow-up (0 off); Tell the manager after (min, 0 off)
- ✓ Morning summary (on/off, time); Quiet hours (from/until)
- ✓ WhatsApp messages to staff (which events)
- ✓ Menu pins: "Reset everyone's pins to the default" (confirm)

### 1.7 Sounds tab (AdminSounds, components/SoundSettings.tsx) — P1
- ✓ Sound for each alert: Built-in sounds / Uploaded sounds picker, preview play
- ✓ Volume, quiet hours and staff choice: Company volume, "Staff may change their own sounds"
- ✓ Your own sounds: upload file + Name, list, delete; empty "No uploaded sounds yet"
- ✓ Personal alert sounds (Play alert sounds, My volume, Test, Use company default) — also shown to non-admins

### 1.8 Reports tab (ReportSchedule) — P1
- ✓ Send at (hour, IST), on/off, recipients; "Send me one now"
- ✓ "Recent reports" list (report_runs): when, status, open

### 1.9 Automations tab (Automations, `/automations/:key`) — P1
- ✓ List of automations with on/off, description, last run; per-automation settings and Save

### 1.10 Integrations tab (Integrations, ClaudeConnectorCard, FirebaseCard, BackupCard, `/connections/:key`, `/ai-provider`, `/settings/firebase*`, `/settings/backup`) — P2
- ✓ Card "Which AI to use" (provider select)
- ✓ Card "Connections": each integration (status, last check), Edit dialog with its fields (keys stored encrypted; never echoed back), Test, Cancel / Save
- ✓ Claude (MCP connector) card: address with "Copy address", read-only note, on/off, who may use it
- ✓ Android app notifications (Firebase): service-account upload/remove, app config remove, "Send test to my phone"
- ✓ Offsite backup (admin): Your login password, Backup passphrase (12+), Repeat passphrase, Download backup; last download time
- ✓ Footer: last automatic backup, WhatsApp quality update

### 1.11 Security tab (SecuritySettings, `/security/screen`, `/security/captures`, `/security/admin-2fa`) — P2
- ✓ Screenshot protection: Block screenshots in the Android apps; Watermark on the website; Alert admins about screenshot attempts
- ✓ Screenshot attempts list (person, device, screen, when); empty "No screenshot attempts reported"
- ✓ Login history: filters Person, Result; rows (who, when, app/web, IP, result); empty "No sign-ins match"
- ✓ Two-factor login for admins: Require switch, confirm with Your login password + Code from authenticator app

### 1.12 Deleted leads tab (DeletedLeads, `/leads-deleted`, `/leads/:id/restore`) — P2
- ✓ Search deleted leads; Deleted (period) filter; rows (name, phone, deleted by, when); Restore (confirm)
- ✓ Empty "No deleted leads"

### 1.13 Audit log tab (components/AuditLog.tsx) — P2
- ✓ Search actions and details; Who filter; Kind of action filter; rows (when, who, action, details, expandable); paging; empty "No entries"

### 1.14 Calls and AI tab (CallsAndAi, `/call-settings`, `/call-ai/settings`) — P4
- ✓ Which calls are synced (rules)
- ✓ Call recording upload (on/off, consent notice)
- ✓ Uploads from the phones: Upload recordings over (Wi-Fi/any); Largest recording (MB); Uploads at the same time per phone; Check for new calls every (15-360 min); Look back for calls (1-30 days); Oldest app version allowed (version code)
- ✓ Sync hours: From / Until (validation: Until later than From, same day)
- ✓ Recording direction and missed-call follow-up; Daily calls target per employee; Daily talk-time target (min)
- ✓ Keeping recordings: Keep for (days); Show a phone as offline after (30-1440 min)
- ✓ Storage card (used / limit); "Please confirm" dialog for destructive changes
- ✓ AI call analysis: mode (off/manual/automatic) with confirm "Switch on automatic AI?"; When the AI runs; AI service: Analysis by, Gemini model for transcription; Limits: Longest call (min), Most audio a day (min), Shortest call (s); Suggestions for the team; link "open Connections" to Integrations tab

---

## 2. Security alerts (`/security`, SecurityAlerts.tsx) — P2
- ✓ Gate: admin only, else card "Only an admin can see security alerts."
- ✓ Header "Security alerts"; Show alerts filter (open / reviewed / all); "Mark all reviewed"
- ✓ Alert list, most serious and newest first; tap for details (who, what, when, device, IP); review single
- ✓ Recent sign-in activity card; empty "Nothing recorded yet"
- ✓ "What counts as unusual": rule switches and thresholds, expand/collapse, "Back to defaults", Save

## 3. AI Command Center (`/ai-center`, AiCenter.tsx) — P3
- ✓ Gate: feature ai; edit needs settings.manage
- ✓ AI connections (keys encrypted; status; Test button)
- ✓ The brain: Main AI; fallback "If the main AI is down, try the other one"; Claude model; Fast model (off); Thinking effort; Look-ups per question; Longest answer (tokens); Custom commands on; Command runs per person per day
- ✓ Budgets: per day company, per month company, per person per day, per person per month
- ✓ Company instructions text; Keep chats for (days)
- ✓ Limits: Chat time limit (min); Most steps in a command (1-40); AI requests at once per person (1-10) and company (0-200); Keep tool and cost logs for (days, min 62)
- ✓ What the AI may look up (tool switches); What the AI may change (each needs the employee's Yes)
- ✓ Prices: per model input/output USD per million tokens; add model; default
- ✓ Changes by the AI: Let the AI prepare changes; card expires after (2-60 min); admin approval waits (1-72 h); changes per person per day; large change from (records); Allow a spoken yes
- ✓ Approvals list (count): pending AI change approvals, approve/reject
- ✓ Voice card: Voice on; Assistant name; Welcome message; Speaking style; Speech to text engine; languages; Default language; Default mode; Read answers aloud; Say customer names aloud; Allow "Hey CRM"; speed (1 normal); Preferred voice name; End-of-speech silence; Longest clip (5-60); Continuous mode ends after (10-300)
- ✓ Usage, last 30 days (cost estimates, per provider/person)
- ✓ Custom commands: list (count), Edit, Test; "New command" picker modal; editor: Name, What it does, phrases (add/remove), General instructions, AI model, Changes need, Answer format, Look-ups per AI step, Changes per run, Longest run; steps (Label, What to look up, Details, What the AI does), add step / add AI step limits; Test dialog with "What the employee says"

## 4. AI Audit (`/ai-audit`, AiAudit.tsx) — P3
- ✓ Tabs: chats, tools, failures, approvals, changes, cost, keep
- ✓ Chats: Search, Person, Spoken or typed; columns Started, Person, Chat, Questions (voice count), Look-ups, Cost, AI, Last activity; open chat transcript
- ✓ Tools: Tool, Status filters; When, Person, Tool, Kind, Status, Details asked for, Rows, Time, Problem, Chat
- ✓ Failures: Kind filter; approvals: Status filter; changes list
- ✓ Cost: Period; Where the money goes; By month; Per person per month; Per person per day (tables as card lists)
- ✓ Keep: How long AI records are kept; What is stored now
- ✓ Export (CSV `/api/ai/audit/export`) — native: share/save file
- ✓ Empty "Nothing here"

## 5. Calls admin tabs (`/calls`, pages/calls/*) — P4
- ✓ Tab gating: Review queue (recording.manage), Phones (calls.monitor or recording.manage), Trash (calls.delete), Access (user.manage); no-access state "You do not have access to this section"
- Review queue (Queue.tsx): ✓ unmatched calls list, match to lead (search "Type a name or phone number", Leads with this number), Create a lead from this call (Full name, Phone, Source, Project, Configuration, Budget, Notes), Not a customer call (Why?), empty state
- Phones (Phones.tsx): ✓ Call Sync app card (download, upload new: Version name, Version code; more actions); phones list with group filter "Which phones"; per phone: Last seen, Battery, Network, Android, Phone app (dialer), Call Sync app, Today, Waiting on the phone, Failed uploads, SIM & privacy; actions Details and tests, Give to someone else (New employee), sign out / remove (confirm); Phone details sheet (Maker and model, Android, App version, dialer, Recordings come from, How the folder was set, Newest recording file, SIM cards synced, Private numbers, Free space, Last call list sync, Last recording upload, Monitoring notice, Sync rules, Compatibility checked); compatibility test results (dialer, where found, folder, format, time to find, test upload) and field notes (Battery use, Keeps syncing in background, Notes); empty "No company phone has signed in yet", "No phones in this group"
- Trash (Delete.tsx): ✓ deleted calls, recordings, phones, AI results kept 30 days; select, Restore, delete forever (confirm); empty "The Trash is empty"
- Access (Access.tsx): ✓ Who can delete; Who can listen and download (by role, saved at once, audited); People set differently from their role; empty "Nobody is set differently"

## 6. Marketing AI (`/marketing`, Marketing.tsx) — P5
- ✓ Tabs: Team, Campaign briefs, Approvals (count badge), Results, Reports, Knowledge; `?tab=`
- ✓ Team: Ask the Marketing Director input; What is connected
- ✓ Briefs: list, empty "No briefs yet" + New brief; New campaign brief (Project, Campaign name, Goal, Total budget ₹, Days, Verified facts and notes); brief detail sections (Positioning, Key messages, Funnel, Budget split, Estimate, Risks, Questions for you, Where, Interests, Compliance, Objective, Ad sets, Lead form questions, Why, Hooks, Video brief, Canva brief); regenerate/plan actions; "← All briefs"
- ✓ Approvals: Waiting for you (approve/reject with what will change); History; empty "Nothing is waiting"
- ✓ Results: Period; Update results (sync); KPIs Spend, Leads, Cost per lead, Qualified leads, Cost per qualified lead; Performance Analyst (Strong, Weak, Observations); Campaigns table (Meta vs CRM); funnel health (Hot leads no follow-up, Overdue follow-ups, Unassigned, Waiting for first call, Site visits next 7 days)
- ✓ Reports: generate by period; report sections (Status, Performance, Problems, Opportunities, Urgent, Approval required, AI actions completed, Next priorities); empty state
- ✓ Knowledge: Your company notes (edit, Save); Built-in market knowledge

## 7. Broadcasts and templates (`/campaigns`, Campaigns.tsx) — P5
- ✓ Tabs: Broadcasts, Templates
- ✓ Broadcasts: KPIs Sent, Read, Replied, Bookings; Search, Status, Project, Created by, Sort; list rows; approve / Reject (campaign.approve); empty states
- ✓ New broadcast (campaign.direct): Broadcast name, Approved template, Project, Stage, Lead score, Labels, Source, Budget from/to (₹L), Inactive days, Send later; audience count; consent-only note
- ✓ Templates (template.manage): Search, Status, Category, Language filters; Edit; editor: Name (lowercase rule), Category, Language, AI "Describe the message", Message, Media at top (picker), Buttons (type, text, link/number, remove); submit for Meta approval

## 8. Lead routing (`/routing`, LeadRouting.tsx) — P5
- ✓ Tabs: rules, meta (pages), feedback (conversions)
- ✓ Rules: mappings list (on/off, Edit, Delete); "New mapping"; editor: Mapping name, Campaign/Ad set/Ad/Form contains, Source, Set project to, people, How to share, Order; recent campaigns picker (Search campaigns, Mapping, Source; empty "No campaigns in the last 30 days"); empty "No mappings yet"
- ✓ Meta pages: Connected Facebook pages (sync now, Disconnect); Connect a page (Page ID, Page access token); empty "No pages connected"
- ✓ Feedback: Health card; Connection (Meta Dataset ID, Conversions API token, Test event code, Main quality stage); What Meta is told (stage-to-event mapping)

## 9. Screens that were native in phase 1 (gap packages merged 2026-12-14)

### 9.0 Dashboard `/` — ui/home (managers and admins)
- ✓ Stat tiles, quick actions, target card, team strip, Today's plan, calls to make, follow-ups, hot and new leads, site visits
- ✓ Sales funnel (tap a stage opens Leads with that stage), Last 14 days (new leads and calls, India days), Money from active bookings (Active, Collected so far, With overdue payments)
- ✓ Where leads come from: Channels tiles (Portals / Manual and referrals open a member source; "N today") and Sources bars (tap opens Leads by source)
- ✓ Call outcomes (tap opens Leads by call result), Calls and recordings card, Team follow-ups donut (on time / late / missed) with most-missed people
- ✓ Team leaderboard (Leads, Calls today, Visits, Booked; tap opens Leads / Performance), Top telecallers (+ "No telecaller results yet this month"), Latest bookings (+ "No bookings yet", Cancelled, admin Erase)

### 9.1 Leads `/leads` — ui/leads
- ✓ list, search, stage tabs with counts, sort, call/WhatsApp from card, Do not contact, clear filters, labels colours
- ✓ Filters: Source, Project, Score, Label, Assigned to, Created (presets + custom range), Budget / Max budget, Home type, Campaign / Ad set / Ad (cascading), Task status, Call result (sheet + pills with counts), Action, Sort
- ✓ Quick filters (My leads, Hot, Overdue follow-up, New today, Unassigned, Unread, Waiting, Enquired again, Possible duplicates, Several callers); Saved views (apply, save, remove)
- ✓ Bulk: long press to pick, select all on page, Assign / Assign to me (protected-lead reason step); phone extras bulk Stage and bulk Label with Undo
- ✓ Add lead dialog (Full name, Phone, Email, Source, Project, Configuration, Budget, Buying timeline, Notes, WhatsApp consent)
- ✓ Import leads (Excel via the server, CSV on the phone, template, result with first failures); Download Excel / CSV; Duplicates (N); Auto distribute; several-callers banner; campaign-numbers note
- ✓ WhatsApp fallback opens the native inbox thread (`work/inbox/{id}`)
- N/A List filter: the web shows it only on Campaign leads (native `work/campaign`), not on Leads
- N/A Board (kanban) view: the web hides it on phones; stage pills + bulk Stage cover it. Page numbers: infinite scroll instead
- ✗ Card lines "From campaign: <list>" and ad campaign name (LeadSummary has no `call_list_name` / `utm_campaign`)
- ✗ `?new=1` link opening Add lead directly; Lead routing "Open leads" links (`/leads?campaign=…`) open Leads without applying those filters

### 9.2 Lead detail `/leads/:id` — ui/lead
- ✓ details, stage move, lost reason, temperature, notes, follow-ups add/mark done, activity, recent calls, duplicates hint, suggested next step, who worked this week
- ✓ No "Open the full CRM page" button; actions in a native "Lead actions" sheet
- ✓ Edit requirement (Full name, Email, Project, Configuration, Budget, Preferred location, Buying timeline, Buyer details, Labels, Notes); Channel partner
- ✓ Log call; Set follow-up; Call script (+ objection handling); AI "What should I say" opens the native assistant with the question and the lead (lead_id), AI Summarise card
- ✓ Schedule site visit (shell sheet); Site visits section (status, pickup, rating, feedback, Add to calendar)
- ✓ Book unit (Unit, Amount, Discount, Note for approver; Book now vs Send for approval); Create cost sheet opens native `ops/costsheet`
- ✓ Hand off to a closing manager; change Assigned to (team limit, protected-lead reason)
- ✓ KYC documents (type, upload, open with kyc.view, Verify/Reject, Drive, Delete), PAN and Aadhaar (Verhoeff check); gate "You do not have permission to open KYC documents"
- ✓ Manager note (managers only); Matching homes (open the project); Requests; Email, SMS, Save contact, To Google; Consent + Do not contact; Danger zone erase
- ✓ WhatsApp fallback and "Open Duplicates" open native screens; "View booking" opens `booking/{id}`
- ✗ Change Pre-sales (no server route sets presales_id; server change not allowed)
- ✓ ScoreCard (Details tab): score lines with points, AI temperature suggestions Confirm / Dismiss (`/suggestions/:id/:decision`), who set it, Set temperature with "Why (optional)", Follow the score again, Score history
- ✓ CallHistory card (Activity tab, calls feature): counts, next follow-up, All / Incoming / Outgoing, search and filters, day headings, call details (facts, recording, Flag for review, Notes and tags with Save notes, delete), the recordings player with the AI panel, Other numbers (Add number with "Whose number?", remove)
- ✓ Activity timeline: Search this history, Show activity chips with counts, day headings, "No contact for N days" notes
- ✗ Offline queue for note/call (web postOrQueue); errors show a toast

### 9.3 Follow-ups `/followups` — ui/followups
- ✓ Overdue / Today / Upcoming / Done lists with counts, mark done (with Undo, sent after 4 s), type chips, Today grouped Morning / Afternoon / Evening
- ✓ Search customer or phone; filters Due (presets + custom range), Action, Project, Assigned to (managers)
- ✓ Snooze / Reschedule (Choose date and time, past-time check); bulk Done and Tomorrow 10 am
- ✓ WhatsApp opens the lead's native inbox thread

### 9.4 Calls (calling queue) — ui/calls
- ✓ My queue, call, save result, objections, follow-up, skip, call anyway

### 9.5 More — ui/more
- ✓ Every item opens its native screen through `AppRoutes`; grouped like the web sidebar; admin pages for admins (by permission) only; extra entries Calling lists, Duplicates, Permissions, Call review & phones, Two-factor sign-in

### 9.6 Notifications — ui/shell
- ✓ list, mark all read, open target (native screen; a link with no screen for this person shows a short note and stays)

### 9.7 Former WebView uses
- ✓ AppRoot Gate.TwoFactor = native TwoFactorScreen (forced): set-up steps, Make two-factor optional for admins, Sign out
- ✓ Assistant Past chats = native sheet (restores lines and cards, continues the chat)
- ✓ Home Ask AI = native assistant
- ✓ Shell `webRoute`, the `web?` / `desktop?` routes, WebScreen and OnComputerScreen are deleted. The only `android.webkit` use left is `CookieManager` in `ArchstoneApplication.adoptLegacySession()`, which moves an app-1.5 sign-in cookie into the encrypted jar once and deletes it (no web view is shown)

### 9.8 Projects & Units `/projects` — ui/projects
- ✓ Add project (settings.manage) and Edit project (admin or the project's site head): name, location, configuration, starting price, status, MahaRERA, brochure link, GST / stamp duty / registration / other charges, call script, objection handling, details to verify
- ✓ Upload sheet (inventory.manage): Excel via `/leads/parse-xlsx` or CSV, column matching with the web's guesses, Tower, "Check the sheet" preview (new / changed / right, rate mismatch, prices ignored, kept, skipped rows), Save to inventory
- ✓ Change flats on the shown flats with floor range: new type, status, basic rate, price or price change (₹/sq ft or %), Check then Save changes
- ✓ Floor plan: tower, from/to floor, skip floors, flat positions with type, carpet, saleable, rate or price (admin pricing)
- ✓ Flat sheet: Book, Hold, Change customer, Release, Edit flat (inventory.manage), Erase booking and Delete flat (admin)
- ✓ Admin: "Delete the N shown flats" (preview, typed DELETE) and Delete project (preview, type the project name); project Files chips (`/media?project=`)

## 10. Ops pages — P6

### 10.1 Workplace (`/workplace`, Duty & Bulletin)
- ✓ Gates: duty.manage, bulletin.manage (tabs shown per permission)
- ✓ Bulletin: Search messages; Status, Type, Who sees it filters; New / Edit / Delete; editor (Message, Type, Show from, Show until, roles); empty states
- ✓ Duty: Search name or team; Now, Role, Team, Weekly off filters; per person Weekly off & shift (Shift starts / ends), on/off duty toggle, Mark absent (Reason, Hand over to) with result "Marked absent"; empty "Nobody to manage"

### 10.2 Monitor (`/monitor`, WhatsApp monitor)
- ✓ Sections: chats, numbers, staff, live
- ✓ Chats: All numbers picker; Search words in any chat; Staff, Last message, Chat status; tabs All / Waiting for reply / Not assigned / Failed (counts); chat thread view (Back, Open lead, Reply gated whatsapp.send); load more (to 500); empty "Choose a chat", "No chats here"
- ✓ Numbers (settings.manage): add/edit (Name, WhatsApp number, Phone number ID, Access token, Assigned to, Broadcast limit per day, Status), View chats; empty "No numbers yet"
- ✓ Staff: KPIs Messages sent today, received, Unanswered chats, Failed today; Search staff or number; Role, Status (signed in/out); Staff activity today; See this person's chats
- ✓ Live activity feed; empty "Nothing yet"

### 10.3 Dialer (`/dial`, calling lists)
- ✓ Lists: Search, Project, Progress, Sort; list cards with progress; open, Share (lead.reassign), Re-split, Delete list; empty "No calling lists yet"
- ✓ New calling list (lead.import): List name, Type of list, Project, Excel/CSV file, people, Numbers each person starts with, Top-up size, Top up when below, Move untouched numbers when idle, Equal share, WhatsApp consent source; "List ready" report with rejected CSV
- ✓ Sharing: members on/off, add a person; re-split result "Numbers moved"
- ✓ Calling session: one lead at a time, today's progress, Notes, result, Follow-up date/time + type, Back to lists

### 10.4 Permissions (Team tab "Permissions" + per-person dialog, Permissions.tsx)
- ✓ RolePermissions (`/permissions`, PUT `/permissions/role/:role`): Search permissions; role-by-role lists with toggles (contract F.3)
- ✓ UserPermissions (`/users/:id/permissions`): allow / deny overrides, "Which leads can they see?" data scope, Cancel / Save
- ✓ Team → a person → Permissions opens the per-person screen (user.manage); More → Permissions opens the role lists.

### 10.5 Cost sheet (`/leads/:id/cost-sheet`)
- ✓ Gate: feature projects; logo, lead/unit header, line items, Agreement value total; "Print or save as PDF" (native: share PDF)

---

## 11. Remaining gaps (owner-visible)

- Leads: "From campaign" / ad campaign lines on cards (needs `call_list_name` / `utm_campaign` in LeadSummary); `?new=1`; Lead routing's "Open leads" query filters are not applied to the Leads list.
- Lead detail: change Pre-sales (no server route); offline queue for note/call.
- Settings: Automations show no "last run" (server sends none); Reports runs have no "open" link (server gives none); spoken alerts are a company priority level, as on the web.
- AI Audit: date filter presets only (no custom from/to range).
- Calls Review queue: no Team filter or date range; its inline Play is play/stop only (the full player with the AI panel and transcript opens from the Calls and Recordings tabs and the lead's Call history).
- Monitor: Last message filter presets only (no custom range); attachments show as a chip, not an inline photo viewer.
- Reports "Management" employee table and previous-period comparison are not shown.
- Calls tab: "Delete all N matching calls" by filter and Export Excel are not offered on the phone (select all on the page + Delete is).
- Data scope "Buyers on assigned projects" (bookings) is not offered per person: PUT /users/:id/permissions refuses it (server/shared mismatch reported to the owner).
- Follow-ups "Assigned to" owner link from Team (`/followups?owner=N`) opens Follow-ups without the owner filter.
- Screenshots: the P1 Settings screens have no Roborazzi screenshots yet.
- BuyerPortal: N/A (customer-facing).
