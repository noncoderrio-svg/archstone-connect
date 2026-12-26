# Archstone Connect native Android app 2.0 — contract (BINDING)

Owner asked (2026-12-13): "build real app, not web app, I need a real app with good UI/UX screens, not PWA" and "when login, all permission want to ask and allow". Owner did not pick options; the session chose: **Android first, fully native Kotlin + Jetpack Compose (Material 3)**, same applicationId `com.archstone.connect`, versionCode 7, versionName "2.0", so it installs OVER the current Capacitor app 1.5 and keeps people signed in where possible (they may need to sign in once).

## Where
- Source in the repo: `D:/Projects/archstone connect/mobile/native/` (a standalone Gradle project: settings.gradle.kts, app/, and the existing call sync module reused — see below). Build copy: if Gradle has trouble with the space in the repo path, mirror to `D:/crmapp/native/` and build there (copy back any source change; the repo copy is the source of truth).
- Build env (PowerShell): `$env:JAVA_HOME='D:\AndroidDev\jdk'; $env:GRADLE_USER_HOME='D:\AndroidDev\gradle'; $env:ANDROID_HOME='D:\AndroidDev\sdk'` then `.\gradlew.bat assembleDebug` (+ `testDebugUnitTest`). Use a Gradle wrapper (copy the wrapper from D:/crmapp/android). compileSdk/targetSdk 36, minSdk 26 (Android 8; call sync needs 8+).
- Signing: build exactly like today's app (assembleDebug with the machine's default debug keystore) so the certificate SHA-256 stays `61eaa2dc10f1047942c58e3371c32bcff7913ab21a46dbf740d4f59c75bcb921` (from 3.0; the debug key was recreated on 17 Dec 2026, so 3.0 needs a fresh install over 2.0, whose key was `4f4218b8…6232f2`). Verify with apksigner (`D:\AndroidDev\sdk\build-tools\<ver>\apksigner.bat verify --print-certs`, JAVA_HOME set and jdk\bin on PATH). NEVER read, copy, move or regenerate anything in `D:/AndroidDev/keys` or any keystore; never create a new keystore.
- Output: copy the final APK to `D:/Archstone-Connect-2.0.apk`.

## Hard rules
- Same server, same API (`https://crm.pyunoraomkar.com/api/...`, base URL in BuildConfig; a debug-only override for the sandbox `http://10.0.2.2:4100` is fine). NO server changes unless unavoidable; if one is needed, make it minimal, additive, no DB schema changes, with a test, and report it.
- Auth = the existing cookie session (`archstone_session`) via OkHttp with a persistent, encrypted cookie store (EncryptedSharedPreferences / DataStore + Android Keystore). Support the existing flows: login (`POST /api/auth/login` in server/routes/admin.ts — read it for the exact body/response incl. "remember me", two-factor code step, must-change-password), `/api/auth/me`, logout. Never log passwords, cookies or tokens. Never store the password.
- Call sync: the existing `callsync` module (D:/crmapp/android/callsync or its source in the repo — find it) must be included unchanged in behaviour. Still NO MediaRecorder/AudioRecord anywhere, no covert recording, no Accessibility mic bypass. Call sync never uses the mic.
- Microphone use only for the AI assistant (voice questions, opt-in "Hey CRM" while the app is open on screen). Wake word stays foreground-only and opt-in per the old rules.
- Never speak sensitive customer details aloud unless the existing read-aloud rule allows it (port the same rule).
- Keep everything the 1.5 app does working: FCM push notifications (port ArchstoneFirebase/ArchstoneMessagingService, google-services.json from D:/crmapp/android/app if present — copy the file, don't print its contents), alert sounds (AlertSound), screen-capture detection flags if used, deep links from notifications to a lead, the app update check (server/routes/mobileApp.ts), TTS read-aloud, wake word.
- Kotlin files LF, UTF-8, no BOM. Do not commit/push/deploy. Never read .env, orbit-hr/data, D:/Elite Purchase.

## Permissions at login (OWNER'S DECISION, replaces the 1.5 rule "mic only when Hey CRM is switched on")
Right after a successful login (and once after updating to 2.0), show a native onboarding screen "Allow Archstone to work fully" listing each permission with an icon and one plain line why:
- Notifications — "New leads, follow-up reminders and messages."
- Phone & call log (whatever call sync needs: READ_CALL_LOG / READ_PHONE_STATE / READ_CONTACTS if the callsync module declares them — read its manifest) — "Your calls with customers are saved to the right lead automatically. Calls are never recorded."
- Microphone — "Ask the AI assistant by voice and say 'Hey CRM'. Only used when you tap the mic or turn on Hey CRM."
- Location — "Site-visit check-in."
- Battery optimisation exemption if call sync needs it — "So reminders and call sync keep working."
One big "Allow all" button runs the system permission prompts one after another (that is what Android allows; the app can't grant itself). Then a summary with ✓ / "Not allowed — tap to open Settings" per item, and "Continue". Never block the app if refused; Settings → "App permissions" screen in the app shows the same list any time. Transparent: the screen is shown before any system prompt.

## Design (good UI/UX — this is the point)
- Material 3, brand colours from the web app's tokens (read web/src/styles.css @theme: --brand, --brand-soft, --line, etc.) and the Archstone logo (web/public or mobile www assets). Light + dark theme. Typography: a clean sans (the web uses Anek Latin / Playfair for headings — bundle Anek Latin; Playfair only for big headings if available offline), sizes for phones, 48dp touch targets, edge-to-edge with proper insets, predictive back, smooth transitions, pull-to-refresh, skeleton loaders, empty states with a friendly line, snackbar errors in plain words, offline banner.
- Bottom navigation: Home · Leads · Calls (calling session) · Follow-ups · More. Floating AI button (mic) on Home/Leads.
- Screens (native):
  1. Sign in (email/mobile + password, show password, remember me, 2FA code step, set-new-password step), splash.
  2. Permission onboarding (above) + Settings/App permissions.
  3. Home: greeting, today's numbers (from existing dashboard/management endpoints the web Home uses), my follow-ups due, hot leads, new leads, quick actions.
  4. Leads list: search, stage tabs with counts, quick filters incl. the new ones (Enquired again, Possible duplicates, Several callers), lead cards with stage chip, temperature, labels and the new tags (flags) and live dot, infinite scroll (page param), swipe actions (call / WhatsApp).
  5. Lead detail: header (name, masked/full phone per server, stage, owner, project, tags, live banner), big Call / WhatsApp / Note buttons, the "Call anyway?" check (`GET /api/leads/:id/recent-callers`, `POST /api/leads/:id/call-anyway` after the call starts — mirror LeadFlags.tsx useCallCheck), presence heartbeats (`POST /api/leads/:id/presence`), stage change, follow-up/task create, call result sheet (dispositions from the server), activity timeline with "by name" chips, details tab (budget, config, location...).
  6. Follow-ups: overdue / today / upcoming with complete & snooze.
  7. Calling session (the web Dialer page's flow): next lead, call, save result, next.
  8. AI assistant: chat with streaming answers (use the same endpoints as web Assistant.tsx), mic (Android SpeechRecognizer), read aloud (TextToSpeech), "Hey CRM" switch, action cards needing Yes.
  9. Notifications list.
  10. More: profile, App permissions, theme, sign out, app version + update check, and links to every other CRM section (Site visits, Bookings, Payments, Projects, Duplicates, Reports, Settings…) which open in an in-app WebView screen that shares the session cookie (CookieManager), with a top bar and back — so nothing is lost in v1.
- Respect server permissions/features (from /api/auth/me and the features endpoint the web uses) — hide what the person can't use.

## Architecture
Single-activity Compose app, Navigation Compose, ViewModel + StateFlow, Kotlin coroutines, OkHttp + Retrofit + kotlinx.serialization (lenient, ignore unknown keys), a small repository layer per area, Coil for images. Real-time: the server broadcast (SSE? find how the web client listens — web/src/lib) → refresh lists when 'leads'/'presence' events arrive.

## Tests / proof
- Unit tests (JVM) for: API JSON parsing of real response shapes (capture shapes from the server code/tests), cookie store, call-check logic, permission list builder, read-aloud rule.
- **Roborazzi (Robolectric) screenshot tests** for every main screen with fake data, light + dark, phone size, written to `mobile/native/app/screenshots/*.png` — these are how the owner reviews the UI.
- `assembleDebug` succeeds; aapt2 badging shows package com.archstone.connect, versionCode 7, versionName 2.0, the permissions list; apksigner cert matches.
- `docs/NATIVE-APP.md`: what's native, what opens as web, permissions, how to build, how to install over 1.5.

## 3.1 (23 Dec 2026)

- versionName 3.1, versionCode 11. Same certificate as 3.0 (`61eaa2dc...b921`), so it installs over 3.0.
- Design pass "calm cockpit" on web and app: one main action per screen, large figures, colour only for meaning. No server change.
- New: `ui/home/NextUp.kt` (next best action), `ui/design/MotionKit.kt` (shared motion), web `components/FigureStrip.tsx`.
- Tests: screens can rarely time out because the test rule resumes loads on a worker thread; see `UiWait.kt`.

## 3.2 (26 Dec 2026)

- versionName 3.2, versionCode 12. Shared leads (`docs/SHARED-LEADS-SPEC.md`): one customer, several callers, one admin view.
- Admin: People tab on a shared lead (cards, one timeline with names, person filter, recordings), share one or many leads, Stop everyone, "Whose part?" before a change, sharing rules in Lead routing, the switch in Settings, Features.
- Manager: the same tab, read only, with their own people only.
- Caller: nothing new. The app never asks for the shared-lead routes and drops those fields if it ever got them.
- Code: `ui/lead/SharedLeadData.kt` (routes, shapes, rules), `PeopleController.kt`, `PeopleSection.kt`. Tests: `lead/Shared*Test.kt`, `ui/leads/SharedLeadsListTest.kt`.
