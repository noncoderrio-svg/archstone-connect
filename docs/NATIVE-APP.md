# Archstone Connect 2.0: the native Android app

Archstone Connect 2.0 replaces the 1.5 Capacitor/WebView app with a native app built in Kotlin and Jetpack Compose (Material 3).
It uses the same server and the same API (`https://crm.pyunoraomkar.com/api/...`), so nothing changed on the server.
It also keeps the same package name and signing key, so it installs over 1.5.

- Source: `mobile/native/` (a standalone Gradle project: `app/` plus the `callsync` module, whose code comes from `callsync/` at the top of the repository).
- Package `com.archstone.connect`, versionCode 7 (1.5 was 6), versionName 2.0, minSdk 26 (Android 8), target/compile SDK 36.
- Screenshots of every main screen, in light and dark: `mobile/native/app/screenshots/*.png`.

## What is native

| Screen | What it does |
|---|---|
| Splash and sign in | Email or mobile number plus password, show password, always kept signed in on this phone, the phone's password manager (Credential Manager) to fill and save the login, the two-step code step, and the set-a-new-password step. The password stays in memory only and is never stored. |
| Permission onboarding | "Allow Archstone to work fully" appears after sign-in (and once after updating to 2.0). Every permission is listed with a reason *before* any system prompt. "Allow all" then runs Android's prompts one by one. The summary marks each item ✓ or "Not allowed — tap to open Settings". The app is never blocked. |
| Home | Greeting, today's numbers, today's plan (AI brief), my follow-ups due, hot and new leads, quick actions. |
| Leads | Search, stage tabs with counts, quick filters (incl. Enquired again, Possible duplicates, Several callers), and lead cards with stage, temperature, labels, warning tags and a live "on a call" dot. Also infinite scroll, pull to refresh, and swipe to call or WhatsApp. |
| Lead detail | Header with tags, a live banner ("Vikram Joshi is on a call with this lead now"), Call / WhatsApp / Note / Follow-up, and the "Call anyway?" check (`recent-callers` → `call-anyway`). Also presence heartbeats, the stage and temperature sheets, the call result sheet, and Activity / Follow-ups / Details tabs. |
| Follow-ups | Overdue / Today / Upcoming / Done, with call, complete and snooze. |
| Calls (calling session) | The web Dialer flow: pick a list, next lead, call, save result, next (or skip). |
| AI assistant | Streamed answers, voice questions (Android SpeechRecognizer), read aloud (TextToSpeech, with the same rule for sensitive details), opt-in "Hey CRM" while the app is on screen, and action cards that need an explicit Yes. |
| Notifications | The CRM's notification list. Tapping one opens the right screen (lead, follow-ups, ...). |
| More | Profile, App permissions, Alerts, call sync, Call recordings (employees), Display & text size, theme, app version and update, sign out, and every other CRM section (native screens). |
| App permissions | The same list as onboarding, available at any time. |

Live updates use the server's change feed (`GET /api/events`, server-sent events). Lists refresh when `leads`, `presence`, `tasks` and other topics change.

## Phase 2-3: every employee screen is native (no WebView)

There is no WebView for employee pages any more. More, Home, search, the lead page and notification links open these native screens (same data, rules and permission gates as the web pages):

| Area | Screens |
|---|---|
| Daily work (`ui/hot`, `ui/queue`, `ui/campaign`, `ui/inbox`) | Hot leads board, My work queue, Campaign leads (calling lists), WhatsApp inbox (chat list, conversation, templates, files, notes, labels, assign). |
| Sales (`ui/visits`, `ui/calendar`, `ui/bookings`, `ui/payments`, `ui/projects`) | Site visits (schedule, check in with location, reschedule, close), Calendar, Bookings with receipts, Payment follow-up, Projects and flat inventory. |
| Manage (`ui/performance`, `ui/team`, `ui/duplicates`, `ui/approvals`, `ui/partners`, `ui/redevelopment`, `ui/files`, `ui/reports`, `ui/callsdash`, `ui/account`) | Performance + targets, Team, Duplicates, Approvals, Channel partners, Redevelopment, Property files, Reports, Calls dashboard (recordings player for `recording.listen`), My Account (two-step sign-in, alerts, password, Claude connection). |
| Phone set-up | Call recordings + Test call recording (employees only), Alerts, Display & text size, App update. |

Role-based bottom bar (`ui/shell/RoleFlow.kt`): telecallers Home · Leads · Calls · Follow-ups · More; admin / site head / sourcing manager get Team; closing managers get Visits and Bookings; payment follow-up starts on Payments. Global search, the (+) quick-action sheet (Add lead, Log call, Add follow-up, Book visit, Ask AI) and a 3-card first-run tour.

Admin set-up pages (Settings, Lead routing, AI Command Center, AI audit, Security, Monitor, Marketing, Broadcasts) are not native yet (contract F.0 asks for them; see PARITY.md P1-P6, pending the owner's decision). Until they are, the page shows a plain card that names it ("Settings is not in the app yet") with the address and a copy-link button. Any other page without a native screen shows the same card. The two-step sign-in set-up at sign-in uses the native My Account screen.

## Strong alerts (`alerts/`, `ui/alerts`)

- Channels "New lead — urgent" and "Follow-up due": high importance, the CRM's built-in sounds on the alarm stream, strong vibration. Do Not Disturb is bypassed only when the person allowed it. The lock screen never shows the phone number (the name only if the person switches that on).
- New-lead pushes (`alert`, `lead_id`, `sent_ms`) ring full screen like a call: Call now (opens the lead and starts the call check), Snooze 10 min, Open, Stop ringing. Rings for at most 60 s. Late (over 15 min), muted, quiet-hours and repeat pushes don't ring.
- Follow-up alarms: a reminder (5 min before by default) and an exact alarm at the due time, up to 7 days ahead; synced at app start, on follow-up changes and pushes, every 15 min (WorkManager) and after a restart or time change.
- More → Alerts: phone readiness with fix buttons, loudness, sound, vibrate, reminder timing, quiet hours, lock-screen name, test buttons.

## Voice (assistant only, `voice/`)

- Live words from the phone's recogniser (on-device first, en-IN / hi-IN / mr-IN), plus the CRM's own speech-to-text (`POST /api/ai/voice/transcribe`) when the admin's engine is gemini, for Marathi, or when the phone's words are weak (empty, low confidence, Hinglish, numbers).
- Owner-approved exception: `AudioRecord` only in `voice/AudioCapture.kt`, 16 kHz mono WAV kept in memory, only while the assistant's mic is active on screen, never during a phone call, never in the background. A static test enforces it. No `MediaRecorder` anywhere.
- Tap or hold to talk, level meter, silence countdown, cancel by swipe, haptics; spoken changes are shown for review before sending. "Hey CRM" stays opt-in and foreground-only, with a watchdog, paused during calls and while the app speaks.

## Permissions (from the built APK)

| Permission | Why |
|---|---|
| INTERNET, ACCESS_NETWORK_STATE | Talking to the CRM. |
| POST_NOTIFICATIONS, com.google.android.c2dm RECEIVE, WAKE_LOCK | Push notifications (Firebase Cloud Messaging) for new leads, follow-up reminders and messages. |
| READ_CALL_LOG, READ_MEDIA_AUDIO (READ_EXTERNAL_STORAGE up to Android 12) | Call sync: saves calls to the right lead. It reads the call list and the phone dialer's own recording files. **The app never records calls and call sync never uses the microphone.** |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE, RECEIVE_BOOT_COMPLETED, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | Call sync and reminders keep working in the background and after a restart. |
| RECORD_AUDIO, MODIFY_AUDIO_SETTINGS, BLUETOOTH (Android 8-11) | The AI assistant only: when the person taps the mic, or after they switch on "Hey CRM" (which listens only while the app is open on screen). A headset mic is used when connected. No MediaRecorder anywhere; AudioRecord only in the assistant (see Voice). |
| SCHEDULE_EXACT_ALARM (Android 12), USE_EXACT_ALARM, USE_FULL_SCREEN_INTENT, ACCESS_NOTIFICATION_POLICY, VIBRATE | Strong alerts: follow-up alarms at the right minute, the full-screen new-lead ring, optional ring on Do Not Disturb. |
| REQUEST_INSTALL_PACKAGES | In-app update: hands the downloaded APK to Android's own installer (Android asks to confirm). |
| ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION | Site-visit check-in. |
| USE_BIOMETRIC, USE_FINGERPRINT | Added by the AndroidX Credential Manager library (saved login through the phone's password manager). The app never stores the password. |
| DETECT_SCREEN_CAPTURE, DETECT_SCREEN_RECORDING | The CRM's screen-capture rules (block / alert), same as 1.5. |

`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` is added automatically by AndroidX and is internal to the app.

## How to build

PowerShell, from `mobile/native`:

```powershell
$env:JAVA_HOME='D:\AndroidDev\jdk'; $env:GRADLE_USER_HOME='D:\AndroidDev\gradle'; $env:ANDROID_HOME='D:\AndroidDev\sdk'
.\gradlew.bat assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
.\gradlew.bat testDebugUnitTest      # JVM unit tests + screenshot tests (render check only)
.\gradlew.bat recordRoborazziDebug   # re-records app/screenshots/*.png
```

- The shipped APK is the **debug build**, signed with this machine's default debug key, exactly like 1.5. Check the certificate with `D:\AndroidDev\sdk\build-tools\35.0.0\apksigner.bat verify --print-certs <apk>`. Its SHA-256 must be `61eaa2dc10f1047942c58e3371c32bcff7913ab21a46dbf740d4f59c75bcb921` from 3.0 on (owner decision 18 Dec 2026: the old debug key was lost on 17 Dec, so 3.0 is a fresh install; 1.x–2.0 used `4f4218b8…6232f2`). Never create or replace a keystore: a different key means the app can't install over 1.5.
- To point a build at the local sandbox in the emulator, add `-Parchstone.server=http://10.0.2.2:4100`.
- Check the package with `aapt2 dump badging <apk>`: it should show package `com.archstone.connect`, versionCode 7, versionName 2.0.

### Screenshot tests

Roborazzi screenshot tests run on Robolectric on the JVM, in light and dark, on a 412 × 915 dp phone (the design-system reference sheets in `DesignSystemTest` are taller, 412 × 1400 dp). `.\gradlew.bat recordRoborazziDebug` writes 106 screens × 2 themes = 212 PNGs to `mobile/native/app/screenshots/` (`<name>_light.png`, `<name>_dark.png`). A normal `testDebugUnitTest` run only checks that each screen and flow renders.

Fake servers (MockWebServer, data encoded from the app's own models, fixed clock Monday 14 Dec 2026, 1:00 pm IST): `screens/FakeCrm.kt` (leads, follow-ups, notifications, dashboard), `sales/SalesFake.kt` (visits, calendar, projects, bookings, payments), `ui/queue/WorkFakes.kt` (hot leads, queue, campaigns, inbox).

| Test file | Screens |
|---|---|
| `screens/ScreenshotTest.kt` | 01 sign in, 02 two-step code, 24 set new password, 03/04 permission onboarding before/after, 25 onboarding (employee: with call sync + recordings step), 26 onboarding (admin: no call sync, no recordings), 15 App permissions, 27 Display & text size, 05 home, 06 leads, 07 lead detail, 08 "Call anyway?", 09 call result sheet, 22 lead follow-up sheet, 23 lead details tab, 10 follow-ups, 11 calling session, 12a/12b assistant answer/listening, 13 notifications, 14 More, 16 loading, 17 no match, 18 done empty, 19 notifications empty, 20 offline, 21 error toast |
| `screens/FlowScreensTest.kt` | Home and bottom bar per role: 30/30b telecaller "My day" (Home · Leads · Calls · Follow-ups · More), 31/31_team manager (Home · Leads · Team · Follow-ups · More), 41/41b site/closing (Home · Leads · Visits · Bookings · More, today's visits), 42/42b payment follow-up (opens on Payments; Payments · Home · Leads · More); 32 quick actions, 33 quick add lead, 34/35 search, 36/37 tour, 38 open on computer, 39/40 update |
| `screens/VoiceStatesTest.kt` | voice_1 listening, 2 holding, 3 writing down, 4 thinking, 5 speaking, 6 review a change, 7 mic blocked, 8 in a call |
| `alerts/AlertsScreenshotTest.kt` | alerts_new_lead (full-screen alert), new_lead_locked (lock screen), follow_up (alarm), settings (some missing), settings_ready |
| `ui/recordings/RecordingsScreenshotTest.kt` | recordings_auto_found, candidates (top 3), not_found, manual_folders (multi-folder), admin (hidden), check_all_ok, check_some_fail, onboarding_employee, onboarding_admin |
| `ui/queue/WorkScreensTest.kt` | work_queue, hot_leads, campaign_leads, inbox_list, inbox_thread, inbox_thread_closed, inbox_template_sheet |
| `sales/SalesScreensTest.kt` | sales_01 visits pipeline, 02 visits list, 03 check-in, 04 calendar, 05 bookings, 06 booking, 07 record payment, 08 receipt, 09 payments, 10 payment follow-up, 11 projects, 12 inventory, 13 unit |
| `manage/ManageScreensTest.kt` | manage_performance_team/mine, team_people/targets, duplicates, approvals, partners, redevelopment, files, reports_overview/campaigns, calls_overview/recordings/phones, account |
| `screens/DesignSystemTest.kt` | design_foundations, components, charts |

The call sync engine's own tests (`callsync/app/src/test`: FolderTest, MatcherTest, RulesTest) run with `.\gradlew.bat testDebugUnitTest` in `callsync/`. If Gradle fails with "The filename, directory name, or volume label syntax is incorrect", `callsync/local.properties` has `sdk.dir` with single backslashes; use `sdk.dir=D:/AndroidDev/sdk` (or build a copy, e.g. `D:/crmapp/callsync-test`).

## Installing over 1.5

1. Copy `D:/Archstone-Connect-2.0.apk` to the phone (or serve it from the CRM's app download page) and open it. Android shows "Do you want to install an update to this existing application?". Tap **Update**.
2. The update works because the package name and signing certificate are the same and versionCode 7 is higher than 1.5's 6. Call sync's pairing and settings are kept.
3. On first start, 2.0 takes over the 1.5 web sign-in when it is still valid. Otherwise the person signs in once.
4. The permission screen appears once after the update. "Allow all" walks through Android's prompts. Anything refused can be switched on later in More → App permissions.

Installing over 1.5 fails only if the APK was signed with a different key (see the certificate check above). In that case uninstall 1.5 first, but this loses call sync's pairing.

## Review fixes (2026-12-14)

- **Lead page**: the "open in new" icon is gone (it led to the "not in the app" card). A native overflow menu has Change stage, Temperature, Label, Office line (when telephony is on and allowed), SMS, Email, Log call, Add follow-up and Book site visit. Under the header: Last activity, Next follow-up, Site visits and In this stage, plus the stage stepper. Call is a solid brand button and WhatsApp a solid green one; the stage and temperature chips show a ▾ cue.
- **One floating button** (+) on Home and Leads; Ask AI lives in its sheet. Home adds Unread WhatsApp and Site visits today, shows "–" and one error card with Retry when nothing could load (never "all caught up" offline).
- **Disabled buttons** look disabled (grey, no brand fill) with a hint line saying what is still needed.
- **Security**: "Call now" reaches the app in-process only (MainActivity is exported, so call-now extras and `open=` actions from other apps are ignored); the ring screen honours the screenshot block; sign-out cancels snoozed and settling alerts and clears alert notifications; chat attachments from the CRM download in-process into the app's private cache and open through a FileProvider (no session cookie in DownloadManager, nothing in the shared Downloads folder); QUICKBOOT_POWERON has its own receiver, honoured only just after start-up and at most once a minute.
- **Alerts**: follow-up pushes carry `task_id` (the server puts `?task=<id>` on the link; overdue alerts now open the lead), so the push and the phone's own alarm for one task are one notification and ring once; ids for new leads, task follow-ups and lead-only follow-ups never overlap.
- **Call recordings**: recordings are paired against all answered calls, private ones included, and a private call's file is never queued; the "Test call recording" check never picks or uploads a private call. Heartbeat and device report now send the structured `folders` report (plain-words paths, auto/manual, newest file time) for Calls → Phones.
