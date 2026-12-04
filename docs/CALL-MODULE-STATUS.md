# Call module version 2: final status

Last updated 29 November 2026, after the four reviews (security, Android, web, brief) and the final engineering pass, on branch `crm-ui-upgrade`. Requirements come from `docs/CALL-MODULE-BRIEF.md`. The contract is `docs/CALL-MODULE-PLAN.md`; what changed after it was written is in its sections 12 to 15.

**In one line:** the server, the web screens and the phone app are all written, and everything that can be checked on a laptop passes in one clean run (type check, web build, 397 of 397 tests, Android build with 13 of 13 unit tests). Nothing has run on a real phone, with a real AI key, or on the live server. Nothing is committed and nothing is deployed. It is not production-ready until the real-phone checklist in section 7 is done (brief rule 14).

## 1. How to read this file

| Status | Meaning |
| --- | --- |
| **Done** | The code was read, and an automated test or build run in the review or the final pass passes for it. For a screen this means the type check and the web build pass; if nobody clicked a button in a browser, the note says so. |
| **Partly** | Some of it works. The note says what is missing. |
| **Not done** | Not built. The note says why. |
| **Cannot be tested here** | Written and it compiles, but only a real phone, a real AI key or the live server can prove it. |

Many rows have two halves: the server half (testable here) and the phone app half (not testable here). Those rows show both.

Who checked what:

| Mark | Meaning |
| --- | --- |
| T | A passing automated test. The test name is given. All of them ran again in the final pass. |
| P | A probe the brief reviewer wrote and ran against a throwaway server, then deleted. |
| B | Type check or build, run again in the final pass. |
| S | Seen in a browser, by the engineer who built it or by the web reviewer (their reports). The final pass opened only the three things it changed. |
| C | Code read only. |

## 2. What was run in the final pass, with the real output

All of this ran after the last code change, in one pass with no failures.

| Command | Result |
| --- | --- |
| `npx tsc --noEmit` | `tsc exit: 0`, no output |
| `npx vite build` | `✓ built in 688ms`, `vite exit: 0` (`Calls-*.js` 92.52 kB) |
| `npm test` (whole suite) | `tests 397, pass 397, fail 0` (381 before the reviews, 392 after the security review, 397 now) |
| The four call test files on their own | `tests 75, pass 75, fail 0` |
| The new tests with the final-pass fixes taken out again (a temporary copy of four files, restored and checked by fingerprint afterwards) | `tests 56, pass 49, fail 7`: the seven tests that cover the fixes fail without them |
| An older copy of the database opened by the new code, twice | `battery_impact true, background_reliability true`, the existing report row kept, `integrity: ok`, `foreign keys broken: 0` both times |
| `git diff HEAD -- server/db.ts` | Additions only (198 lines). No `DROP`, `RENAME` or `DELETE`. |
| Phone app: `gradlew.bat clean testReleaseUnitTest assembleRelease` from `D:\cs` | `BUILD SUCCESSFUL in 21s`, `58 actionable tasks: 57 executed, 1 up-to-date`, no Kotlin errors or warnings. Unit tests: `tests="13" skipped="0" failures="0" errors="0"`. |
| The APK `callsync/CRM-Call-Sync-2.0-pilot.apk` | 5,609,950 bytes, SHA-256 `793729e8e3cfafad6f376569a13a6b41791b33ea57e4bb4ec4cbef53bc263b5f`, `versionCode='2' versionName='2.0'`, target SDK 36, signed `CN=Android Debug` (certificate `4f4218b8…6232f2`, the same as the 1.0 pilot) |
| `aapt2 dump permissions` on that APK | Internet, network state, call log, media audio, external storage (up to Android 12), notifications, battery optimisation, plus wake lock and boot completed from the background job library. No record audio, no phone state, no all-files access, no foreground service, no contacts, location or SMS. The same list as before the reviews. |
| Browser, on a throwaway CRM (fresh temp database, demo mode, no keys; stopped and deleted afterwards) | The phone's compatibility report: typed "Battery use" and "keeps syncing" notes, pressed Save, and the server held both. Review queue: the "Lead match" filter offers only "No lead found" and "More than one lead". The app download address, opened without signing in, shows the "Sign in first" page and no file. |

Earlier runs by the reviewers (search of the app source for recording, accessibility, root, hidden-API and file-delete calls: none found; the brief reviewer's probe script; the web reviewer's browser session; the security reviewer's fail-before-fix run) are in the plan, section 14, and were not repeated.

Not run by anyone: a real phone or emulator, a real AI key, the live server.

## 3. Every requirement in the brief

### 3.1 Business need

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 1 | The phone's own dialer records. The app never records. | Done | B: APK permission list has no `RECORD_AUDIO`. C: no `MediaRecorder` or `AudioRecord` anywhere in `callsync/app/src/main`. | Note (2026-12-04): the main CRM app 1.4 and later uses the microphone for the AI assistant only, while its mic button is used. Call sync (built in or separate) never records and never uses the microphone; `tests/android-mic.test.ts` checks this. |
| 2 | Detect incoming, outgoing, missed, rejected, answered calls and sync them | Server: Done. Phone app: Cannot be tested here | T: `every kind of call is stored once, and sending the same list again changes nothing`. C: `Finder.readCalls`, `SyncWorker.pass`. | Reading each maker's call list needs real phones. |
| 3 | Detect recording files the app may read; upload securely | Server: Done. Phone app: Cannot be tested here | T: `a recording of an unmatched call is accepted, checked and parked`, `the file on disk is encrypted`. C: `Finder.recordings`, `Uploader`. | Whether a dialer's files are readable at all is unknown until tested per model. |
| 4 | Match calls and recordings to leads by number, and to the employee and device | Done | T: `a number matches its lead however it is written`, `a lead's other number matches…`, `a phone can be handed to another employee… earlier calls stay with the first one`. | |
| 5 | Call history and recordings on the lead; admins listen; AI transcribes and analyses | Done (AI with real keys: Cannot be tested here) | T: `a lead's call history: every call once…`, `only people an admin allows can listen…`, `a call is transcribed and analysed…`. B, S: `CallHistory.tsx`, `CallPlayer.tsx`. | AI answers in tests come from the test file, not from Google or Anthropic. |
| 6 | Employee performance dashboard; admin monitors all phones | Done | T: `the overview cards and the employee table add up against known calls`, `the phone reports its health, and the admin sees it`. B, S: `web/src/pages/calls/Overview.tsx`, `Phones.tsx`. | |

### 3.2 Android companion app

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 7 | Sign in with the CRM login; secure token; device registration; logout | Server: Done. Phone app: Cannot be tested here | T: `the phone signs in with the CRM login and keeps only a token`, `signing out on the phone ends its token`. C: `LoginActivity.kt`, token kept with the Android Keystore in `Store.kt`. | Keystore storage on a real device not seen. |
| 8 | One phone, one employee. Admin can revoke, unlink, reassign | Done | T: `one phone, one employee: switch off, allow again, unlink`, `a switched-off phone cannot sign in again until an admin allows it`, `a phone can be handed to another employee without signing in again…`. B: `Phones.tsx`. | The four buttons on the Phones tab were type-checked only; nobody clicked them in a browser. |
| 9 | Device status to the server: last seen, battery, last sync, app version, permissions, call sync, recording sync, queue | Server: Done. Phone app: Cannot be tested here | T: `the phone reports its health, and the admin sees it`. C: `DeviceInfo.heartbeat`. | |
| 10 | App dashboard screen with the nine items | Cannot be tested here | C: `MainActivity.kt`, `activity_main.xml`. B: compiles. | The screen has never been drawn on a phone or emulator. |
| 11 | Permissions and setup screen, plain reasons, no bypass | Cannot be tested here | C: `PermissionsActivity.kt` (call log, audio, notifications, battery, folder picker). | Permission dialogs only exist on a phone. |

### 3.3 Call log sync

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 12 | Capture number, type, time, duration, device, employee, SIM, call log id, recording status | Server: Done. Phone app: Cannot be tested here | T: as row 2. C: table `phone_calls` in `server/db.ts`; `SyncWorker.callJson`. | SIM is a short hash of the SIM slot's account id, which needs no extra permission. Dual-SIM values untested. |
| 13 | No duplicates | Done | T: `every kind of call is stored once…`. C: `UNIQUE (phone_uid, started_s, type, number_raw, duration_seconds)`. | |
| 14 | Incremental sync; background worker with retry | Server: Done. Phone app: Cannot be tested here | T: `last_call_ms` asserted in `a new phone signs in…` and `every kind of call…`. C: cursor in `Store.kt`, WorkManager in `SyncWorker.kt`. | |
| 15 | Sync after a call ends, on a timer, when internet returns, on Sync now | Cannot be tested here | C: `CallWatch.kt` (content triggers on the call list and audio library), `Jobs` in `SyncWorker.kt`. | Whether Android fires the after-call trigger, and how fast, is unknown. The 15-minute timer is the fallback. |

### 3.4 Recording file detection

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 16 | No covert recording, no bypass of Android security | Done | B: APK permission list. C: no accessibility service, no root call, no hidden API, no phone-state receiver. | |
| 17 | Several makers and dialers: audio library, a folder the user allows, never one fixed path | Cannot be tested here | C: `Finder.fromLibrary`, `Finder.fromFolder`, `FOLDER_HINTS`; a file must also pair with an answered call. Unit test `knowsCallRecordingFoldersFromMusic` (builder's run). | Real folder names per maker unknown. |
| 18 | Compatibility detection: Android version, maker, model, dialer, recording ability, file access, folder, permissions, status | Server: Done. Phone app: Cannot be tested here | T: `a phone can be checked for compatibility; the verdict is the server's own`. C: `DeviceInfo.kt`, `Compat.kt`. | Recording ability cannot be read from Android; only the test call proves it. |
| 19 | Setup wizard with a test call; honest result; never report sync working when it is not | Server: Done. Phone app: Cannot be tested here | T: same test (a claimed "compatible" with no test upload is downgraded). C: `SetupWizardActivity.kt`, 8 steps. | The wizard has never been walked through on a phone. |

### 3.5 Recording upload

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 20 | Per file: detect, metadata, find call, match lead, upload id, size and checksum, upload, verify, save, mark done | Server: Done. Phone app: Cannot be tested here | T: `a recording of a call made from the Call button is filed on that lead`, `a recording of an unmatched call is accepted, checked and parked`. P: wrong checksum gives 400, a text file gives 415. C: `recordings.ts writeFile` reads the file back and hashes it before answering `verified: true`. | The upload id is the file's SHA-256. |
| 21 | Failure: retry with backoff, survive network loss, no duplicates, persistent queue, manual retry, clear errors for employee and admin | Server: Done. Phone app: Cannot be tested here | C: `QueueDb.kt`, `Uploader`, Retry in `DiagnosticsActivity.kt`. Unit test `retriesAfter1_5_15_60_180Minutes…` (builder's run). T: failures shown to the admin in `the phone reports its health…`. | Network loss and resume need a phone. |
| 22 | Admin upload policy: Wi-Fi only, mobile data, max size, concurrency, upload hours | Server and settings screen: Done. Phone app: Cannot be tested here | T: `a new phone signs in, starts in "CRM calls only", and an admin switches on all calls`, `upload limits: a file over the admin's size limit, and a full server`. S: Settings, Calls and AI tab saved values. | Whether the phone really waits for Wi-Fi or for the hours is unproven. Overnight upload windows are not offered. |
| 23 | Delete nothing from the phone | Done | C: the only deletes in the app are rows of its own queue database. | |

### 3.6 Lead matching engine

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 24 | Normalise numbers: +91, spaces, dashes, leading zeros, alternates | Done | T: `phone numbers are brought to one form, whatever the call list holds`. | |
| 25 | Priority: Call button, exact number, alternate number, known contact, configured rules | Done | T: `the call started from a lead's Call button still wins…`, `a lead's other number matches…`, `the number of a merged lead matches…`. C: `phoneCalls.ts matchNumber`. | Partner and staff numbers are only labelled, not attached to a lead. The one configured rule is the ignore list. |
| 26 | Several leads match: do not attach; show in a review queue | Done | T: `a lead's other number matches; a number shared by two leads goes to review and is not attached`, `the review queue shows unmatched and ambiguous calls…`. | |
| 27 | No match: unmatched section, link to a lead, Create Lead, never auto-create | Done | T: `a call from an unknown number is kept unmatched: no lead is created…`, `a manager links a call to a lead…`. P: lead count 13 before and 13 after syncing unknown calls. B: `Queue.tsx`, `Dialogs.tsx`. | Create lead uses a copy of the Add lead form that posts to the same `POST /api/leads`. It sends `wa_opt_in: false`, so no welcome message goes out. Create lead and "not a customer" were never clicked in a browser. |
| 28 | Calls tied to employee and device | Done | T: `a phone can be handed to another employee… earlier calls stay with the first one`. P: `user_id`, `lead_id`, `device_id` sent by the phone were ignored. | |

### 3.7 Call history on the lead

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 29 | Per call: direction, employee, number, date, time, duration, status, recording status, playback, AI status, AI summary, notes, next follow-up, upload status | Done | T: `a lead's call history: every call once, with counts, other numbers and what this person may do`. B, S: `CallHistory.tsx`. | The next follow-up is shown once for the lead, not on each call. View-only roles do not see the card at all (as in version 1). |
| 30 | Timeline, filters, search, player, permission-controlled download, transcript, AI summary, tags, notes | Partly | B, S: `CallHistory.tsx`, `CallPlayer.tsx`. T: download refused without permission in `only people an admin allows can listen…`. | Search only looks through the calls on the page shown (100 per page). Save notes, flag, remove number and Analyse were not clicked in a browser. Anyone allowed to listen receives the audio and could save it from the browser; "download" only governs the button and the file name. |

### 3.8 Admin call dashboard

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 31 | The 12 overview cards | Done | T: `the overview cards and the employee table add up against known calls`. C: 12 tiles in `Overview.tsx`. S. | "Recordings captured" and "Recordings uploaded" open the same filtered list. |
| 32 | Employee performance table with the 13 columns | Done | T: same test. C: `/call-monitor/employees`. | The table sits inside the Overview tab, not in its own tab. |
| 33 | Filters: date, employee, team, project, source, type, status, recording | Done | T: `filters and pages work on the call list`. C: `CallFilterBar` in `shared.tsx`. | No filter pill for one phone (the server supports `device`). |
| 34 | Recordings: listen, details, transcripts, AI summaries, download, link unmatched, flag, search | Done | T: `a parked recording can be heard only by someone who may both listen and manage…`, `a recording can be flagged for a manager, and every listen is on record`, `every listen and download is on record, whatever part of the file is asked for`, `a recording's file name does not show, or find, a customer number for roles that may not see numbers`. B, S: `Recordings.tsx`, `Player.tsx`. | Flag, unflag, delete, "who listened" and download were not clicked in a browser. |
| 35 | Admin grants who may listen and download | Done | T: `who may listen and download is switched by an admin, never by the people themselves`. S: Access tab. | |

### 3.9 AI call intelligence

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 36 | Claude and Gemini selectable; keys only on the server | Done | T: `with a Claude key as well, Gemini listens and Claude fills the form…`, `with no AI key on a live system every answer says "not set up", and nothing is made up`. | Transcription is Gemini only, because Claude does not accept audio. With only a Claude key the screens say so. |
| 37 | Transcription in Indian English and Indian languages | Cannot be tested here | T (mocked): `a call is transcribed and analysed…`. C: `callAi.ts transcribeWithGemini`. | Never run against Google. Accuracy in Hindi, Marathi and mixed speech unknown. Whether the configured model accepts audio is unverified. AMR files are refused with a plain message. |
| 38 | Summary: requirement, project, budget, location, unit type, timeline, objections, interest, next steps | Done (quality: Cannot be tested here) | C: `analysisSchema` in `callAi.ts` has every field. T: `what the AI sends back must fit the fixed form…`. | |
| 39 | Qualification suggestion (5 values); AI only suggests | Done | C: `CALL_QUALIFICATIONS` in `shared/domain.ts`. T: `…the lead itself is not changed`. | |
| 40 | Objection detection (11 kinds) | Done | C: `CALL_OBJECTIONS` has all 11. | |
| 41 | Follow-up extraction and suggested tasks | Done | T: `a suggested follow-up becomes a task only when a person approves it, once`. | |
| 42 | Nothing sent without approval; results stored on the lead and the call | Done | T: `a WhatsApp draft is sent only when a person approves it, through the normal WhatsApp rules`, `instructions spoken in a call or written by the AI are never acted on…`. C: tables `call_ai`, `call_ai_suggestions`. | In demo mode (no live WhatsApp number) the screen now says the message was "saved as a sample only", not "sent". |

### 3.10 WhatsApp

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 43 | Calls and WhatsApp in one timeline; AI drafts approved and sent through the existing system | Done (live send: Cannot be tested here) | T: as row 42. C: `LeadDetail.tsx` Activity groups; approve calls the existing `sendText()`. | No message has gone through the live WhatsApp connection. When the 24-hour window is closed the draft is refused and stays open. |

### 3.11 Backend, database, storage, security, reliability

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 44 | All the listed APIs | Done | Section 5 below lists every route, taken from the code. | |
| 45 | Existing auth, roles, tokens, validation, rate limit, audit, size limits, file-type check | Done | C: `rateLimit(600)` on `/api/call-sync` in `server/app.ts`; zod on every body; file type read from the first bytes. T: `a phone cannot fill the server with files…`, `a phone cannot flood the call list or the set-up reports either`, `a phone cannot write calls into the distant past…`. P: 11 admin routes gave 403 to a telecaller, 5 routes gave 401 with no cookie, a device token gave 401 on a web route. | HTTPS comes from the server's proxy; the app refuses any address that is not `https://`. Daily limits for one phone: 500 recordings, 20 test files, 5,000 calls, 30 set-up reports; calls older than 90 days are not kept. |
| 46 | Never trust client-sent numbers, employee, device or lead ids | Done | P and T as rows 27 and 28. T: `the server takes the employee, the phone and the lead from its own records, never from what the phone sends`, `one phone cannot take over another phone's files, or learn about its calls`, `in "CRM calls only" mode nothing about other calls is kept…`. | The hole the brief review found in "CRM calls only" mode is fixed (section 4, row 1). Still true by design: in "every call" mode a phone learns whether a number is on a lead, because that is what matching by number means. |
| 47 | Reuse tables; add only what is needed | Done | C: 7 new tables, new columns on `call_devices` and `call_recordings`. | |
| 48 | Indexes, unique rules, foreign keys, pagination, soft delete, retention, additive only | Done | B: diff of `server/db.ts` is additions only. T: `old recordings are deleted after the retention period…`. | The upgrade of an old database was checked on copies by the builder and by the security reviewer, and again in the final pass for the two newest columns (section 2). The live database has not been upgraded. |
| 49 | Private storage, no public links, authorised playback, encrypted, storage view, retention, backup | Partly | T: `the file on disk is encrypted`, `only people an admin allows can listen…`. C: `storageStats`. | Recordings are **not** in the app's own backup download and nothing here backs them up. A volume backup in Coolify has to be set up by hand. No warning is sent when storage is nearly full; the card just shows it. |
| 50 | Admin sets retention, sees storage, sets max size, sets access | Done | T: rows 22 and 35. S: Settings, Calls and AI. | |
| 51 | Authentication, roles, access audit, token and device revocation | Done | T: rows 7, 8, 34, and `when an admin resets someone's password, their company phone is signed out too`. P: a switched-off employee's phone token gave 401. | A password reset or a password change now signs the person's company phone out; they sign in on it again with the new password. |
| 52 | Recording notice for customers and employees; consent and policy documents | Partly | T: `notice_ack_at` stored in `the phone reports its health…`. C: `monitoringNotice` in `phoneCalls.ts`. | Employees: built. The CRM keeps the first time each person tapped "I understand" on a phone; a second tap after the notice text changes is not stored separately. Customers: not built, by the owner's decision (no announcement, and no bypass). No consent or policy document was written; that needs a legal adviser. |
| 53 | Employees are told the phone is monitored | Server: Done. Phone app: Cannot be tested here | As row 52. C: notice step in `LoginActivity.kt` and on the dashboard. | |
| 54 | Reliability: background sync, queues, backoff, verification, pagination, server-side filters, health, no continuous polling | Server: Done. Phone app: Cannot be tested here | T: rows 13, 20, 33. C: all app jobs are WorkManager jobs; no service runs. | Uploads and playback hold the whole file in the server's memory (up to 60 MB each). Fine for 10 phones; unmeasured for 100. |

### 3.12 Compatibility testing, screens, deployment

| # | Requirement | Status | Evidence | Gap or reason |
| --- | --- | --- | --- | --- |
| 55 | Test each model; Device Compatibility Report; 15 scenarios | Partly | T: `a phone can be checked for compatibility…` (now also battery use, background reliability and notes). C: `call_device_reports`, 15 scenarios in `callMonitor.ts SCENARIOS` and `Phones.tsx`. S: the three fields typed and saved in a browser in the final pass. | The report now has "Battery use", "Does it keep syncing in the background?" and editable notes, filled in by a person after a working day. No real report exists yet, because no real phone has been tested. |
| 56 | Premium, clean, responsive screens in the existing design system | Partly | B. S: seen at 1440 px and 375 px by the builders; the web reviewer saw Recordings, the player, the AI panel and the Overview in dark mode and at phone width. | Long lists and masked-number roles were never looked at in a browser. Whether it feels premium is the owner's call. |
| 57 | Player: play, pause, timeline, duration, speed, progress, download by permission, transcript, summary, employee, date | Done | C: `calls/Player.tsx`, `CallPlayer.tsx`. S: playback, skip and speed seen working. | A format the browser cannot play (AMR) shows a plain message; not seen with a real file. |
| 58 | Fit the existing Coolify deployment without changing it | Done (not deployed) | C: `Dockerfile` and `package.json` are unchanged; no new npm package. | |
| 59 | Migrations, settings, Android build notes, API list, deployment steps, backup notes, the APK, distribution, update steps | Partly | This file; `callsync/README.md`; the APK. T: `the phone app file: uploaded by someone who manages phones, downloaded only when signed in`. | The upload and download were tested with a stand-in file, never with the real APK. Nothing has been deployed. The app's "Update this app" button opens the download address in the phone's browser; someone not signed in there now gets a plain "Sign in first" page instead of an error. |

### 3.13 The 20 rules

| Rule | Status | Note |
| --- | --- | --- |
| 1 Inspect before coding | Done | Plan section 1. |
| 2, 3, 4, 5 Do not rebuild, remove nothing, no duplicate modules, existing database and sign-in | Done | 397 of 397 existing and new tests pass. |
| 6 No hardcoded keys | Done | Keys come only from the encrypted settings (`config.gemini.key`, `config.anthropic.key`). |
| 7 No fake data in production | Done | The live server refuses to start in demo mode (`server/index.ts`); with no key the AI screens say "not set up". In demo mode an approved WhatsApp draft is labelled a sample. |
| 8 No dead buttons | Partly | Every button calls a real route (checked by address). About 20 of them were never clicked in a browser. |
| 9 Never claim it works without testing | Done | This file. |
| 10, 11 No permission bypass, no covert recording | Done | Rows 1 and 16. |
| 12, 13 Never assume one path or that recordings are readable | Done in code | Rows 17 and 19. |
| 14 Real-device testing before production | **Not done** | No phone has run version 2.0. |
| 15 10 phones now, more later | Cannot be tested here | See row 54. |
| 16, 17 Clean code, error handling | Done | Type check clean. |
| 18 Keep the CRM working | Done | Whole suite passes. |
| 19 Back up before migrations | Not done yet | A step for the owner, section 6. |
| 20 End-to-end, not mock-ups | Partly | End to end on a laptop with a generated tone as the "recording". |

### 3.14 Known facts from the phone tests

| Fact | Handling |
| --- | --- |
| Poco M7 5G keeps recordings private | The wizard warns for that model, and the server's verdict for "calls arrive, no recording" is "Calls only". The model code used for the warning is from public sources and is unverified. |
| Galaxy Z Fold found no recordings | No change possible in code. Needs the wizard run on that phone. |
| Samsung Indian models expected to save to `Recordings/Call` | Covered by the folder hints, but unconfirmed. |
| No "this call is recorded" announcement | Not bypassed, not built. Advice: add a privacy-notice line and ask a legal adviser. |

## 4. Problems found by the reviews, and where each one stands

### 4.1 Fixed in the final pass (each with a test that fails without the fix)

| # | Where | Problem | Fix |
| --- | --- | --- | --- |
| 1 | `server/services/phoneCalls.ts` (`resolveCallForRecording`) | In "CRM calls only" mode a recording of a **different** call could be filed on a lead: a call within 3 minutes of a Call-button call, named by the phone, with no number of its own (a hidden-number caller). | When the phone names the call and that call is not a Call-button call, the file is refused. The named call's number is also used when the file has none. Test: `in "CRM calls only" mode nothing about other calls is kept…`. |
| 2 | `server/routes/callMonitor.ts` (`GET /call-recordings`) | A recording's file name (which usually holds the customer's number) was shown to, and searchable by, roles whose numbers are hidden. | Long runs of digits are hidden in the file name for those roles, and digits typed in the search no longer match file names. |
| 3 | `server/routes/callMonitor.ts` (`GET /call-devices/:id`, reports) | One phone opened on its own showed failed-file names, the last error and the report's notes with numbers in full to those same roles. | The same hiding as the phone list. A report's notes that hold a number cannot be overwritten by such a role. |
| 4 | `server/routes/callMonitor.ts` (ignore list) | The ignore list was company-wide: any manager who manages recordings saw, and could remove, numbers another team had ignored (often an employee's family). | A manager sees and removes only numbers their own team added. Someone who sees every team sees the whole list. |
| 5 | `server/routes/admin.ts` | An admin's password reset ended browser sessions but not the phone's sign-in, which lasts 90 days. | A password reset, and a person's own password change, sign their company phone out at once. |
| 6 | `server/routes/callSync.ts`, `callsync/.../Api.kt` | The phone put the customer's number and the file name in the upload address, where server and proxy logs keep them. | The app sends them in a request header (`X-Call-Meta`). The server reads the header and still accepts the old way from version 1 phones. The APK was rebuilt. |
| 7 | `server/routes/callMonitor.ts`, `server/app.ts` | The app's update button opens the download address in the browser, but a person not signed in there got a line of code (`{"error":"Please sign in."}`). | They now get a plain "Sign in first" page with two buttons. Nothing downloads until they are signed in. |
| 8 | `server/services/phoneCalls.ts` | The look-back days were only advice to the phone; a changed app could write calls into any past date. | Calls older than 90 days are not kept, whatever the phone sends. |
| 9 | `server/routes/callAi.ts`, `web/src/components/CallPlayer.tsx` | In demo mode an approved AI WhatsApp draft said "Sent on WhatsApp" though only a sample was recorded. | The server says when the message is a sample, and the screen says "Saved as a sample only. WhatsApp is not connected, so nothing was sent." |
| 10 | `server/services/callAi.ts` | AI messages said "Settings, Connections"; the tab is called Integrations. | They now say "Settings, Integrations", like the rest of the CRM. Seven lines in `tests/call-ai.test.ts` that quote the message were changed to match (wording only). |
| 11 | `web/src/pages/calls/Phones.tsx`, `server/db.ts` | The compatibility report had no place for battery impact or background reliability, and its notes could not be edited. | Two new fields and editable notes. Two columns added to `call_device_reports` (additive). |
| 12 | `web/src/pages/calls/Queue.tsx` | The review queue's "Lead match" filter offered "On a lead", which can never match there. | That choice is not offered in the queue. |
| 13 | `server/routes/callSync.ts` (reassign) | Giving a phone to someone outside the manager's team answered "That user is not active." | It now says "You can only give a phone to someone on your own team." |
| 14 | `callsync/.../activity_login.xml` | The two-factor box on the phone took digits only, so a recovery code could not be typed. | It takes letters and digits, and the label says a recovery code works. |
| 15 | `server/routes/callSync.ts` | In "every call" mode a refused recording said it "does not belong to a call made from the CRM", which is not the reason there. | It says the recording is from too long ago or the phone's clock was wrong. |

Fixed earlier by the reviewers themselves: 9 security problems (listening without an audit line, probing for recording ids, one phone taking another's test file, a duplicate reply leaking another phone's call, no daily limits, two ways round the AI limits, automatic AI with no audit line, numbers in phone-health file names); 19 phone-app problems (plan section 14 and the Android review); 16 web problems, including "Who listened" showing raw codes.

### 4.2 Still open, known and left as they are

| # | Where | What | Why it was left |
| --- | --- | --- | --- |
| 1 | `server/services/phoneCalls.ts` (`employeeFor`) | A call is credited to whoever held the phone when it started. After a handover the new holder's phone could send made-up calls dated in the earlier person's time (now at most 90 days back). | The plan wants late calls to stay with the person who made them. Every such call is a stored row a manager can see. |
| 2 | "CRM calls only" mode | The phone still sends every call's details; the server keeps only Call-button calls and discards the rest. | That is the plan, so the server decides and the phone cannot. The data does leave the phone. |
| 3 | "Every call" mode | A phone learns from the answers whether a number is on a lead, and a changed app could add timeline lines to a lead by number. | It follows from matching calls by number. Capped at 5,000 calls a day per phone. |
| 4 | Monitoring notice | Only the first "I understand" per person and phone is stored. | The phone would have to say which notice text was accepted. |
| 5 | `POST /api/call-app/apk` | Anyone with "manage recordings" can replace the app file every phone downloads; the server checks only that it is a ZIP with a higher version code. | Keep that permission with admins (section 8). |
| 6 | Compatibility verdict | With no call list received yet, the verdict accepts the phone's own word that it has the call-log permission. | It affects a status label only. |
| 7 | "Switch off" a phone | It goes by the identity the app reports; a changed app could present a new one. | Pausing the user is the real block, and it works. |
| 8 | `GET /api/call-ai/status` | Shows company-wide AI queue and usage counts to every signed-in person. | Counts only. |
| 9 | `GET /api/call-ai/jobs` | Has no screen. | The brief does not ask for one. |
| 10 | Reassign dialog | Lists every active user; picking someone outside the team is refused with a plain message. | Works, just not as tidy as a shorter list. |
| 11 | Phone app, large files | A file that cannot upload within Android's roughly 10-minute job limit keeps retrying. | Needs a resumable upload; not in this version. |
| 12 | Phone app, folder-only mode without the Call logs permission | A file the dialer is still writing could be uploaded part-way and again when complete. | Rare set-up; the wizard asks for Call logs. |
| 13 | Phone app signing | Still this laptop's test key. | Owner step, section 8. |
| 14 | Android `lintRelease` (not part of the build steps) | 1 error (a path in `D:\cs\local.properties` on the build machine, not app code) and 83 warnings, 52 of them not read. | Housekeeping. `lintVitalRelease`, which is part of the build, passes. |
| 15 | Whole branch | Nothing is committed. The live site builds from `main`. This branch also carries an unfinished design commit (`0decd4d`), which would go live with a plain merge. | An owner decision, section 6. |
| 16 | Older code, not part of this work | `PUT /api/users/:id/permissions` has no guard against a person granting to themselves; an unreadable Claude answer is retried instead of failing at once. | Reported by the builders, not re-checked. |

## 5. API reference (taken from the routes in the code)

Request and answer shapes are in the plan: section 5, with the differences in sections 12.2 and 13.1. Errors are always `{ "error": "plain sentence" }`.

### 5.1 Phone app: `/api/call-sync` (`server/routes/callSync.ts`)

Sign-in is by email and password. Every other route needs `Authorization: Bearer <device token>`. Limit: 600 requests a minute for each network address.

| Method and path | Purpose |
| --- | --- |
| `POST /login` | Sign in, register the phone, get a token. 403 if the phone was switched off, 409 if it belongs to someone else. |
| `GET /status` | Who is signed in, today's counts, `last_call_ms` to resume from. |
| `POST /logout` | End the token. |
| `GET /policy` | The admin's sync rules and the notice text. |
| `POST /heartbeat` | Report health; get rules, notice, today's numbers, whether an update is required. |
| `POST /calls` | Send up to 500 call-list rows. Sending the same rows again stores nothing new. |
| `POST /recordings/check` | Ask whether a file is wanted before sending it: `wanted`, `duplicate`, `not_needed`, `too_large`, `storage_full`. |
| `POST /recordings` | Upload the file bytes. The file's details come in the `X-Call-Meta` header, written like a query string (version 1 phones put them in the address; both work). The server checks the SHA-256, the file type and the size, and answers `verified: true`. A file another phone already sent answers `duplicate: true` with `id: 0`. |
| `GET /recordings/test-status` | The wizard asks whether its test file arrived. |
| `POST /compat` | Send the set-up test result; the server answers with its own verdict. |
| `GET /app-info` | Latest app version and download path. |

`POST /calls`, `POST /recordings` and `POST /compat` answer 429 when a phone passes its daily limit (5,000 calls, 500 recordings, 20 test files, 30 reports); the app tries again later. Calls older than 90 days are counted as `ignored`.

### 5.2 Web: `/api`, signed-in browser session

| Method and path | Permission | Purpose |
| --- | --- | --- |
| `GET /call-monitor/overview` | `calls.monitor` | Cards, calls by hour, storage. |
| `GET /call-monitor/employees` | `calls.monitor` | Employee table and team names. |
| `GET /phone-calls` | `calls.monitor` | Call list with filters and pages. |
| `GET /phone-calls/queue` | `recording.manage` | Unmatched and ambiguous calls. |
| `GET /phone-calls/:id` | monitor on own team, or can see the lead | One call and its audit trail. |
| `PATCH /phone-calls/:id` | can work the lead, or `recording.manage` | Note and tags. |
| `POST /phone-calls/:id/link`, `/unlink`, `/dismiss`, `/restore` | `recording.manage` | Review actions. All audited. |
| `GET /call-ignored-numbers`, `DELETE /call-ignored-numbers/:phone` | `recording.manage` | Ignore list. A manager sees and removes only numbers their own team added. |
| `GET /call-recordings` | `calls.monitor` | Recordings list. Unlinked ones only for `recording.manage`. |
| `GET /call-recordings/:id/play` | `recording.listen` and can work the lead | Stream with seeking. `?download=1` also needs `recording.download`. Audited. |
| `GET /call-recordings/parked/:id/play` | `recording.listen` and `recording.manage`, own team | Stream an unlinked recording. Audited. |
| `POST /call-recordings/:id/flag` | `recording.listen` | Flag for a manager. |
| `DELETE /call-recordings/:id/flag` | `recording.manage` | Remove the flag. |
| `GET /call-recordings/:id/access` | `recording.manage` | Who listened or downloaded. |
| `DELETE /call-recordings/:id`, `DELETE /call-recordings/parked/:id` | `recording.manage` | Delete from the CRM. |
| `GET /call-devices`, `GET /call-devices/:id`, `GET /call-devices/:id/reports` | `recording.manage` or `calls.monitor` | Phones, health, history, reports. |
| `POST /call-devices/:id/disable`, `/enable`, `/unlink`, `/reassign` | `recording.manage` | Switch off, allow again, unlink, hand over. |
| `PATCH /call-device-reports/:id` | `recording.manage` | Save scenario results, `battery_impact`, `background_reliability` and `notes`. |
| `GET /call-settings`, `PUT /call-settings` | `settings.manage` | Sync rules, retention, offline minutes, storage. |
| `GET /call-access`, `PUT /call-access/role/:role` | `user.manage` | Listen, download, manage and monitor switches for a role. |
| `GET /call-app` | signed in | Details of the uploaded app file. |
| `POST /call-app/apk?version_name=&version_code=` | `recording.manage` | Upload the APK (up to 80 MB). |
| `GET /call-app/download` | signed in | Download the APK. A browser that is not signed in gets a "Sign in first" page (status 401) instead. |
| `GET /leads/:id/calls` | can see the lead | The lead's call history. |
| `GET /leads/:id/phones`, `POST /leads/:id/phones`, `DELETE /leads/:id/phones/:phoneId` | see the lead; work the lead to change | A lead's other numbers. |
| `GET /call-ai/status` | signed in | Whether AI is set up, in plain words. |
| `GET /call-ai/settings`, `PUT /call-ai/settings` | `settings.manage` | AI mode, provider, limits. |
| `POST /call-ai/recordings/:id/analyse`, `/transcribe` | `ai.use`, `recording.listen`, can work the lead | Start AI on one recording. 429 after 5 runs of one recording in a day. |
| `GET /call-ai/recordings/:id` | can work the lead | Result. Transcript only with `recording.listen`. |
| `GET /call-ai/jobs` | `settings.manage` or `recording.manage` | List of AI jobs. No screen uses it. |
| `POST /call-ai/suggestions/:id/approve`, `/dismiss` | can work the lead (`whatsapp.send` for a message) | Turn a suggestion into a task or a WhatsApp message, or drop it. For a message the answer has `simulated: true` when no live WhatsApp number is connected. |
| `PATCH /call-ai/recordings/:id` | manager or `calls.monitor` / `recording.manage` | Edit an AI call summary while preserving `original_summary` and logging `edited_by` and `edited_at`. |
| `POST /call-ai/recordings/:id/apply-to-lead` | can work the lead | Apply extracted AI real estate fields (`budget_lakhs`, `configuration`, `preferred_location`, `timeline`, `temperature`, `profile`) to the lead record with audit logging. |
| `POST /call-recordings/:id/signed-url` | `recording.listen` (and `recording.download` if `download: true`) | Issue a 15-minute expiring HMAC-SHA256 signed URL for `/api/call-recordings/:id/stream`. |
| `GET /call-recordings/:id/stream` | valid HMAC signature + active user with `recording.listen` | Stream or download a recording using a short-lived signed link with HTTP Range seeking and audit logging. |
| `GET /call-monitor/export.xlsx` | `calls.monitor` | Export a 3-sheet Excel workbook (`Summary & KPIs`, `Agent Performance`, `Call Log`) for the selected filter range. |

### 5.3 Version 3.0 Enterprise Enhancements Summary

- **Advanced Recording Policy Engine (`server/services/phoneCalls.ts`)**: Added `record_incoming`, `record_outgoing`, `excluded_user_ids`, `allowed_teams`, `allowed_sims`, `excluded_stages`, `daily_call_target`, `daily_talk_minutes_target`, and `auto_callback_task_on_missed`.
- **Android Companion App v2.2 (`callsync/`)**: Added Dual-SIM selection (`Both SIMs` or specific SIM slot), On-device Private Numbers list (hashed/normalized on device so excluded personal contacts never leave the phone), policy-aware incoming/outgoing recording filtering, and expanded multi-OEM folder hints (Samsung, Xiaomi/Redmi/POCO, Vivo/iQOO, Oppo/Realme/OnePlus, Motorola).
- **Standardized Device Health & Troubleshooting (`server/routes/callSync.ts`, `Phones.tsx`)**: Computes `FULLY SUPPORTED`, `PARTIALLY SUPPORTED`, `RECORDING UNAVAILABLE`, `PERMISSION REQUIRED`, `UPLOAD FAILURE`, or `DEVICE OFFLINE` along with OEM-specific troubleshooting instructions.
- **Missed Call Follow-Up & "To Call Back" Queue (`server/routes/callMonitor.ts`, `Overview.tsx`, `CallList.tsx`)**: Identifies unreturned missed/rejected calls (`to_call_back=1`, `needs_callback`), supports `min_duration` filtering, and optionally auto-creates a `'Call back'` task on missed calls from known leads.
- **Recording Player & Signed Streaming (`CallPlayer.tsx`, `Player.tsx`, `callSync.ts`)**: Added `0.75x, 1x, 1.25x, 1.5x, 2x` playback speeds and 15-minute expiring HMAC-SHA256 signed URLs.
- **Real Estate AI Call Intelligence (`server/services/callAi.ts`, `server/routes/callAi.ts`, `CallPlayer.tsx`)**: Extracts `property_type`, `budget_lakhs`, `carpet_area`, `possession_timeline`, `loan_required`, `site_visit_interest`, `customer_questions`, `customer_sentiment`, `lead_temperature`, `conversion_probability`, and `agent_performance` (`score`, `talk_ratio_agent_percent`, `coaching_note`), notifies managers on Hot leads, supports manager-editable summaries (`PATCH /api/call-ai/recordings/:id`), and provides 1-click lead field updates (`POST /api/call-ai/recordings/:id/apply-to-lead`).

## 6. Deployment steps (existing Coolify setup)

Nothing below has been done. Each step that touches the live site needs the owner's go-ahead.

1. **Decide what goes live.** The work is uncommitted on branch `crm-ui-upgrade`. That branch also has the unfinished design commit `0decd4d`. Either ship both, or have an engineer put only the call work onto `main`.
2. **Read section 4.2** (what is still open) and accept it knowingly, or ask for more work first.
3. **Commit, merge to `main`, push** to GitHub. A push alone does not deploy.
4. **Back up first.** In the CRM: Settings, Integrations, download the encrypted backup. In Coolify: take a backup or snapshot of the app's data volume (`/data`). The recordings folder `/data/recordings` is only covered by the volume backup.
5. **Press Redeploy** in Coolify (project "Archstone Crm", app `archstone-connect`). Expect a few seconds of 502 while the container swaps. Check the deployment history shows Success for the right commit.
6. **The database updates itself on start.** The changes only add: 7 new tables, new columns and one index. Existing rows are not rewritten. No command to run.
7. **What changes for people on day one:**
   - Site Head, Sourcing Manager and Closing Manager get a new "Calls" menu for their own team (permission `calls.monitor`). Listening stays admin-only.
   - Sync stays on "CRM calls only", exactly as today. Version 1.0 phones keep working unchanged.
   - AI starts in "manual": nothing is sent to an AI service until someone taps Analyse.
   - Resetting or changing a password signs that person's company phone out. They sign in on the phone again with the new password.
8. **New settings** (Settings, Calls and AI): which calls to sync, Wi-Fi only or any network, largest recording, upload hours, sync interval, look-back days, oldest allowed app version, retention days, offline minutes, AI mode and limits. No new environment variable is needed. `STORAGE_LIMIT_MB` (existing, optional) caps recording storage.
9. **AI key:** add a Gemini key in Settings, Integrations tab, Connections card. Without it the screens say "AI is not set up". A Claude key is optional and only used to read the transcript.
10. **Hand out the phone app:**
    - In the CRM open Calls, Phones and upload `callsync/CRM-Call-Sync-2.0-pilot.apk` with version name `2.0` and version code `2`.
    - Use the APK built in the final pass (SHA-256 `793729e8…263b5f`, section 2). An older 2.0 file from earlier in the day is out of date.
    - On each phone: open the browser, sign in to the CRM, open `https://crm.pyunoraomkar.com/api/call-app/download`, install the file. If the phone's browser is not signed in, the page says so.
    - Sign in to the app as that phone's employee, tap "I understand", run the setup wizard.
11. **Updating the app later:** raise `versionCode` and `versionName` in `callsync/app/build.gradle.kts`, build as in `callsync/README.md`, upload the new file. To force it, raise "oldest app version allowed" in Settings. The file must be signed with the same key (today: this laptop's test key), or phones need one reinstall.
12. **Only after the real-phone checklist passes** on a model: switch "which calls to sync" to "every call" in Settings. From then every call on company phones is listed.
13. **Backups from now on:** set a daily Coolify volume backup that includes `/data/recordings`. The app's own daily copy and the backup download hold the database only.
14. **Going back:** redeploy the previous commit. The new tables and columns stay and do no harm to the older code. Phones already on app 2.0 would then fail to upload recordings (the older server does not read the new header) and would retry once the new version is back; call lists are not affected by this.

## 7. Real-phone test checklist

Do this on one phone of each model before buying more. Mark each scenario pass or fail in the CRM: Calls, Phones, open the phone, its report.

First, on every phone:

| Step | Pass when |
| --- | --- |
| Install 2.0 over the 1.0 pilot app | It installs without removing the old app, and the sign-in is kept |
| Sign in; read the notice; tap "I understand" | The dashboard shows the right name and phone; the CRM shows the notice as accepted |
| Open Permissions and allow each one | Each row turns to allowed; refusing one only says what will not work |
| Run the setup wizard with a 10-second test call | The result matches what you see in the CRM. A phone with private recordings must end as "Calls only", not "Compatible" |
| Share the Device Compatibility Report from Diagnostics | The report opens and has maker, model, Android version, dialer, folder, format and delay |

Then the 15 scenarios from the brief:

| # | Scenario | What to do | Pass when |
| --- | --- | --- | --- |
| 1 | Incoming answered | Receive a call, talk 30 seconds | Call and recording appear in the CRM |
| 2 | Incoming missed | Let a call ring out | Appears as missed, no recording |
| 3 | Outgoing answered | Call out, talk 30 seconds | Call and recording appear |
| 4 | Outgoing unanswered | Call a number that does not pick up | Appears as not answered, no recording |
| 5 | Short call | Answered call under 30 seconds | Call and recording appear |
| 6 | Long call | Answered call of 10 minutes or more | Both appear and the recording plays to the end |
| 7 | Phone offline | Aeroplane mode for longer than the "offline after" time, then off | CRM shows offline, then online |
| 8 | Recording created offline | Internet off, make an answered call | Call and recording arrive after the internet returns |
| 9 | Upload after internet returns | As 8 with several calls | All arrive, none twice |
| 10 | Duplicate recording | Tap Sync now several times; reinstall and sign in again | Nothing appears twice |
| 11 | App restarted | Swipe the app away, make a call | Call and recording still arrive |
| 12 | Phone restarted | Restart, do not open the app, make a call | Call and recording still arrive |
| 13 | Employee logged out | Sign out, make a call, sign in | Nothing sent while signed out; the call arrives after sign-in |
| 14 | Permissions revoked | Remove Call logs in phone settings | A notification appears; the CRM shows the permission off |
| 15 | Storage almost full | Fill the phone to under 200 MB free, make a call | The call arrives; the CRM shows the free space |

Also write down for each model: how many seconds after a call the recording appears in the CRM, the file type (AMR cannot be transcribed), battery used over a working day, and whether sync survives a night without opening the app (Xiaomi, Oppo, Vivo and Realme need Autostart allowed).

Then, from the CRM side with a real phone:

| Check | Pass when |
| --- | --- |
| Switch a phone off in Calls, Phones | The app signs out and shows the reason; sign-in is refused until "allow again" |
| Reassign a phone to another employee | The app shows the new name and the notice again, and sends nothing until the new person taps "I understand"; older calls stay with the first person |
| Reset the employee's password in the CRM | The phone signs out and says so; after they set a new password on the website, the phone signs in again and nothing is lost |
| Sign in on the phone with a two-factor recovery code (an admin account) | The code box accepts letters, and the sign-in works |
| Tap "Update this app" on a phone whose browser is not signed in to the CRM | A "Sign in first" page opens; after signing in, "Download the app" downloads the file |
| Set Wi-Fi only, and upload hours | Uploads wait, and the app says why |
| Call from a number that is not a lead | It lands in the Review queue; no lead is created |
| Link that call to a lead with "remember this number" | The recording moves to the lead; the next call from that number attaches by itself |
| With a real Gemini key, tap Analyse on a real Hindi or Marathi call | A transcript and summary appear and make sense |
| Approve an AI WhatsApp draft | It arrives on the customer's WhatsApp, once |
| Ten phones on the office Wi-Fi for a day | No phone is refused for "too many requests" |

## 8. What the owner must do

1. **Do not treat this as finished.** It works on a laptop. No real phone has run it.
2. **Decide** whether the unfinished design commit ships with it (section 6, step 1).
3. **Read what is still open** (section 4.2). Nothing in it stops a pilot, but you should know it.
4. **Take a backup**, then press Redeploy in Coolify. Say yes to this step yourself; nobody else should.
5. **Upload the app file** in Calls, Phones, and install it on one test phone.
6. **Run the checklist** in section 7 on the exact phone model you plan to buy. Do not buy in bulk until it ends as "Compatible".
7. **Add a Gemini key** in Settings, Integrations, Connections if you want transcripts and summaries. Expect a cost per call; the daily limit in Settings caps it.
8. **Choose** when to switch from "CRM calls only" to "every call", and tell the staff first. The app also shows them a notice.
9. **Keep "manage recordings" with admins only**, at least until the team is used to it.
10. **Set a daily volume backup** in Coolify so recordings are backed up too.
11. **Ask a legal adviser** for a privacy-notice line about call recording, and a short staff policy. Neither was written here.
12. **Before buying more phones**, have an engineer create a proper signing key for the app. Phones then need one reinstall.

## 9. Not tested, in one list

- Any real phone, any emulator, any screen of the app actually drawn. This includes every one of the 19 fixes from the Android review and the two app changes from the final pass (details in a header, recovery codes): they compile and the unit tests pass, nothing more.
- The app's new upload header through the real proxy in front of the live server (tests send it straight to the server).
- Safari's and Chrome's own range requests against the listen log (only hand-made requests were tried).
- Real dialer recordings (tests use a generated tone), files near 60 MB, AMR files.
- Any real Gemini or Claude key; the Google large-file upload path; real cost.
- A live WhatsApp send from an approved AI draft.
- The live database upgrade, and free disk space reporting on the Linux server.
- The real APK through the CRM's upload and download.
- About 20 buttons on the new screens (listed in rows 8, 27, 30, 34), long lists, masked-number roles in a browser. On the AI panel: the failed, skipped, retry-wait and daily-limit states, and the "sample only" WhatsApp message. In Settings: the confirm dialogs for "every call" and automatic AI.
- 100 phones, or 10 phones behind one office address for a day.
- The nightly retention job, the 10-minute re-match and the AI queue under the real clock (the functions were called directly in tests).
