# Owner's brief: call recording and auto-sync module (version 2)

This is the owner's master brief, condensed without dropping requirements. It upgrades the call sync already built (see `docs/CALL-SYNC-PLAN.md`, `server/routes/callSync.ts`, `server/services/recordings.ts`, `callsync/`). Integrate into the existing CRM. Do not rebuild it, replace the database, remove features, or create duplicate lead or employee systems.

## Business need
About 10 company-owned Android phones (expandable to 100+), used for real-estate sales, pre-sales, follow-up, incoming and outgoing calls. Wanted:
- The phone's own supported dialer records calls. The companion app never records. (Companion app = call sync. The main CRM app 1.4+ uses the microphone for the AI assistant only, never for calls; call sync never does.)
- Detect incoming, outgoing, missed, rejected and answered calls; sync call logs to the CRM.
- Detect recording files the app is allowed to read; upload them securely.
- Match calls and recordings to CRM leads by phone number, and to the employee and device.
- Call history and recordings on the lead profile; admins can listen; AI transcribes and analyses.
- Employee activity and call performance dashboard; admin monitors all phones.

## Android companion app
- Login with existing CRM sign-in; secure token; device registration; logout.
- One phone is assigned to one CRM employee. Admin can revoke, unlink, or reassign a device.
- Device status reported to the server: online/offline (last seen), battery level, last sync time, app version, permissions status, call sync status, recording sync status, upload queue (pending, failed).
- Dashboard screen: employee name, assigned phone, CRM connection, recording sync status, call logs synced today, recordings uploaded today, pending uploads, failed uploads, last successful sync.
- Permissions and setup screen: call log, media/file access where permitted, background operation, notifications, battery optimisation, network. Explain plainly why each is needed. No bypassing permissions, no deceptive flows.

## Call log sync
- Capture where supported and permitted: number, type (incoming, outgoing, missed, rejected, answered), date and time, duration, device, employee, SIM info where available without extra dangerous permissions, call log record identifier, recording sync status.
- No duplicates: unique identifier or (device, number, timestamp, type, duration).
- Incremental sync, not the whole log each time. Background worker with retry (WorkManager).
- Sync after calls end where Android permits, periodically, when the internet returns, and on Sync now. Respect Android background limits.

## Recording file detection
- No covert recording. No bypass of Android security, OEM security, permissions or sandboxing.
- Support several makers and dialers: MediaStore, a user-authorised folder (Storage Access Framework), OEM folders reachable by permitted means. Never assume one folder.
- Device compatibility detection: Android version, maker, model, default dialer app, recording capability, file accessibility, folder configuration, permissions, compatibility status.
- Setup wizard for a new phone: detect model and Android version, identify the dialer, guide enabling native auto-record, let the user authorise a folder if needed, do a test call, detect the test recording, upload it, confirm it appears in the CRM, then mark the phone compatible. If recordings cannot be read, say so clearly with the required solution. Never report sync working when it is not.

## Recording upload
- Per file: detect, extract metadata, find the related call, match to a lead, unique upload id, size and checksum, upload, verify on the server, save the reference, mark done, remove from the retry queue.
- On failure: automatic retry with backoff, survive network loss, no duplicates, persistent queue, manual retry, clear error messages for employee and admin.
- Upload policy set by admin: immediately on Wi-Fi, mobile data if enabled, Wi-Fi only, maximum upload size, concurrency limit, scheduled uploads.
- Never delete a recording from the phone before server verification and only per company retention policy. (Decision for this version: the app deletes nothing from the phone at all.)

## Lead matching engine
- Use the existing leads. Normalise numbers: +91, with or without +91, spaces, dashes, leading zeros, duplicates, alternate numbers on leads.
- Priority: (0) the call the employee started from the CRM Call button, (1) exact normalised number, (2) alternate number, (3) existing customer/contact number, (4) other configured rules.
- Several leads match: do not attach silently. Mark ambiguous and show in an admin review queue.
- No lead matches: an Unmatched Calls section; authorised admins can link the call to a lead, or use the existing Create Lead flow. Never auto-create leads.
- Calls are also tied to the employee and device.

## CRM call history (lead profile)
- Per call: direction, employee, number, date, time, duration, status, recording status, playback, AI transcription status, AI summary, call notes, next follow-up, upload status.
- Modern interface: timeline view, filters, search, audio player, permission-controlled download, transcript, AI summary, call tags, follow-up notes.

## Admin call dashboard
- Overview cards: total calls today, incoming, outgoing, missed, total duration, recordings captured, recordings uploaded, pending uploads, failed uploads, unmatched calls, employees with no calls, devices offline.
- Employee performance: employee, assigned device, total, incoming, outgoing, missed, connected, total talk time, average duration, recording upload rate, lead follow-ups, last activity, device online status.
- Filters: date range, employee, sales team, project, lead source, call type, call status, recording status.
- Recording management: listen, metadata, transcripts, AI summaries, authorised download, link unmatched recordings to leads, flag recordings, search by number, employee, lead, date.
- Admin grants who may listen and who may download (existing permissions `recording.listen`, `recording.download`, `recording.manage`).

## AI call intelligence
- Configurable provider: Anthropic Claude and Google Gemini. Keys only in secure server-side configuration, never in the app or browser.
- Transcription (Indian English and common Indian languages where the model supports them).
- Summary: requirement, project discussed, budget, location preference, unit type, purchase timeline, objections, interest level, next steps.
- Qualification suggestion: Hot, Warm, Cold, Not interested, Follow-up required. AI only suggests; people decide.
- Objection detection: price too high, location concern, construction concern, possession timeline, loan issue, family decision, competitor project, not ready to buy, nearby infrastructure concerns, lack of availability, other.
- Follow-up extraction: callback time, WhatsApp message requested, site visit requested, documents to send, payment or booking questions, next action. Produce suggested follow-up tasks.
- Never send anything to a customer without employee approval. Store AI results against the lead and the call.

## WhatsApp
The CRM already has WhatsApp. Show calls and WhatsApp in one lead timeline; offer AI-suggested WhatsApp follow-ups that the employee approves and sends through the existing integration. Do not build another WhatsApp system.

## Backend
- APIs: device registration, authentication and status; call metadata upload; incremental sync; recording upload, verification and retry; recording metadata; lead matching; unmatched call management; AI transcription and analysis; employee and admin dashboards; device revocation; retention deletion.
- Use existing auth, DB conventions, role-based access, secure tokens, HTTPS, validation, rate limiting, audit logging, file size limits, MIME validation, security checks where feasible.
- Never trust client-sent phone numbers, employee ids, device ids or lead ids without server-side verification.

## Database
- Reuse existing tables. Add only what is needed (devices, call records, recordings, sync status, AI analysis, transcripts, unmatched, access logs), named to the existing conventions.
- Indexes, unique constraints, foreign keys, duplicate protection, efficient date-range queries, pagination, soft deletion where appropriate, retention. Additive migrations only. Never destroy or reset data.

## Storage
- Private storage, no public URLs, authorised playback only, role-restricted, encrypted where practical, storage monitoring, retention settings, backup strategy.
- Admin configures: retention period, storage usage view, maximum recording size, access and download permissions.

## Security and privacy
Employee and device authentication, HTTPS, role-based access, recording access audit logs, token and device revocation, retention, recording notice workflows for customers and employees, consent and policy documentation, no public URLs, no covert recording. Employees are told that company devices and call activity may be monitored under company policy.

## Reliability
Background and network-aware sync, persistent queue, retry with backoff, duplicate detection, upload verification, offline call and recording queues, pagination, server-side filtering, storage monitoring, error logs, device health monitoring. No continuous polling.

## Compatibility testing module
Test the exact model before bulk purchase. Record maker, model, Android version, dialer, auto-record support, file location, accessibility, format, detection delay, upload result, battery impact, background reliability. Produce a Device Compatibility Report. Scenarios: incoming answered, incoming missed, outgoing answered, outgoing unanswered, short call, long call, phone offline, recording created offline, upload after internet returns, duplicate recording, app restarted, phone restarted, employee logged out, permissions revoked, storage almost full.

## UI
Premium, clean, professional, real-estate oriented, responsive; desktop-first for admin, phone-friendly for employees. Use the existing design system. Audio player: play/pause, timeline, duration, speed, progress, permission-gated download, transcript toggle, AI summary, employee, date and time.

## Deployment
Fit the existing VPS deployment (Coolify, Dockerfile, data volume) without changing working configuration. Provide migrations, environment configuration, Android build configuration, API documentation, deployment steps, storage and backup notes, logging, the APK, an internal distribution method, and an update procedure.

## Rules
1. Inspect before coding. 2. Do not rebuild the CRM. 3. Remove nothing. 4. No duplicate employee or lead modules. 5. Existing database and authentication. 6. No hardcoded keys. 7. No fake data in production features. 8. No dead buttons. 9. Never claim something works without testing it. 10. Never bypass Android permissions. 11. No covert recording. 12. Never assume one recording path. 13. Never assume recordings are readable just because the phone records. 14. Real-device testing is required before calling it production-ready. 15. 10 phones now, expandable. 16. Clean code. 17. Proper error handling. 18. Keep the CRM working throughout. 19. Back up before migrations. 20. End-to-end features, not mock-ups.

## Known facts from real-phone tests (28 Nov 2026)
- Poco M7 5G: auto-records, but its dialer keeps recordings private. A file becomes readable only after the user plays it and taps save. Not suitable.
- Samsung Galaxy Z Fold (tested unit): signed in, found no recordings; cause unknown, maybe a non-Indian model.
- Samsung's own Phone app on Indian models is expected to save to `Recordings/Call`; unconfirmed on a real phone.
- The owner does not want a "this call is being recorded" announcement. We do not help bypass it; advise a privacy-notice line instead.
