# Archstone Connect 3.0 — redesign brief (enhanced prompt)

Status: DRAFT for owner approval. Nothing is built until the demo is approved.
Demo (clickable): https://claude.ai/artifact/X1f5ANoQErXBGEu5UpSRuu

## The ask, in the owner's words (cleaned up)

Make the Archstone Connect employee app look and feel like the Archstone HRMS app: simple, attractive, fast and
easy for sales staff. Keep it a native Kotlin APK (Jetpack Compose) with smooth animation and motion, and faster
loading. Calls made from the CRM number go through the phone's own (native) dialer. When a customer calls, show a
Truecaller-style caller card on top of the home screen with who it is and what to say, and read the caller's name
aloud. The AI should run the day for the employee. No extra complexity.

## Goals (what "done" means)

1. **Looks like HRMS.** Same family as ArchstoneHR 2.3: dark charcoal ground, coral accent, big rounded tiles, one
   gradient primary button per screen, Archstone wordmark. Light mode kept as an option.
2. **Same tabs as 2.0, by role.** Each role keeps its 4 tabs plus "Me" (was "More"), which holds every other screen
   (payments, bookings, partners, reports, admin) exactly as in 2.0. No screen moves or disappears.
3. **One-tap workflow.** An employee's day is: open app → see "Next up" → tap Call → talk → AI fills the notes →
   tap Save. Max 2 taps from opening the app to dialling a lead.
4. **Caller card (Truecaller-style).** On an incoming or outgoing call to/from a CRM number, a floating card shows
   over the home screen / lock screen within 1 second: name, lead stage (Hot/Warm/New), project + budget, last
   call date and outcome, one AI tip ("Ask about the site visit he skipped"), and Answer/Decline. Unknown numbers:
   "Not in CRM — tap to add lead". After the call ends, the card turns into a "Save call" sheet.
5. **Speaks the caller.** Optional: announce "Rohan Mehta, hot lead, calling" through the ringtone stream (Android
   TextToSpeech), on/off per user, off in silent/DND.
6. **Native dialer.** Calls start through the phone's own dialer (ACTION_CALL with the chosen SIM) so recording,
   dual-SIM and call quality stay native. The app is NOT the default dialer (no ROLE_DIALER) — fewer permissions,
   nothing breaks on Samsung/Xiaomi/Vivo/Oppo.
7. **AI in control (with the employee's OK).** "Plan my day" builds the call list in order; after each call AI
   writes the summary, sets the outcome and books the next follow-up; employee confirms with one tap. AI never
   sends WhatsApp or changes a lead without a tap.
8. **Fast and smooth.** Cold start < 1.2 s to Home on a mid-range phone (Baseline Profile + R8 + splash screen API),
   cached Home shown instantly then refreshed, skeleton loaders, 60 fps lists, motion 180–300 ms with the
   existing `Motion` curve, haptics on call/answer/save, all motion off under Remove animations.

## Keep every 2.0 detail, re-wrap it (owner decision, 18 Dec 2026)

The owner wants all of 2.0's screens and the information on them kept, because staff use those details every day.
3.0 changes how the app looks and moves. It does not change what is on each screen.

- **Keep:** every screen, every field on lead detail, the stage and result chips, call history, follow-ups, visits,
  bookings, payments, the manager and admin screens, the role-based tabs and the swipe to call / WhatsApp.
  Nothing is removed or hidden behind extra taps.
- **Re-wrap through shared parts only:** the HRMS colours, the Jakarta font, rounder cards and the gradient buttons
  come from `ui/theme` and `ui/design`, so every screen changes at once and no screen layout is rewritten.
- **Icons over words** where it saves space (fire + heat score, sun, snowflake), always with the spoken label kept.
- **Smooth:**
  - screens fade in and rise 1/24 of the height (220–260 ms) and fade out fast (120 ms)
  - list rows glide into place when filtering or sorting
  - buttons sink slightly when pressed
  - the caller card springs in
  - Phone setting "Remove animations" turns all motion off.
- **Fast:** cold start under 1.2 s on a mid-range phone, no blank screens (keep the existing cached first paint and
  skeletons), lists stay at 60 fps, the APK gets no bigger (the old Anek and Playfair fonts were removed for the one Jakarta file).
- **New in 3.0, added on top:**
  - caller card and spoken caller name (Me > Caller card)
  - Win! confetti on a booking
  - voice search on Leads
  - Today's calls leaderboard on Home
  - "More" becomes "Me"
- **Admin AI switch:** Settings > Integrations > "Which AI the CRM uses": Automatic, Claude or Gemini (already in 2.0
  and on the web). Turning call recordings into text still needs Gemini.

## Icons over words (added after review)

- **Fire = hot.** No "Hot" text anywhere: a coral flame icon with the lead's heat score (0–100) next to it, e.g.
  flame 92. The flame flickers gently (off under Remove animations). Heat score = AI conversion probability from
  call intelligence, so staff see *how* hot, not just hot or not.
- Every lead tag gets an icon: clock + due time (follow-up), sparkle (new), map pin (visited).
- Home shows a **calling streak** (flame, "5-day streak") to keep the team motivated, and the "Hot leads" stat
  reads "On fire".
- **Missed call nudge** on Home: unknown number → Call back or Add as lead in one tap.
- Every icon-only tag still has a spoken label for TalkBack ("Hot lead, heat 92").

## How it is built (Android)

- Keep: `com.archstone.connect`, same signing cert, same API and cookie session, existing `callsync-lib`
  (recording upload, dual-SIM privacy), alerts and FCM. versionName 3.0, versionCode 10. New signing key (owner decision 18 Dec 2026): 3.0 is a fresh install, not an update over 2.0.
- Design system: re-skin `ui/theme` + `ui/design` tokens to the HRMS palette (below). Screens keep using the
  components, so most screens change by token, not by rewrite.
- Caller card: `CallScreeningService` (number lookup only, no blocking) + a `PhoneStateListener`/`TelephonyCallback`
  fallback → looks up the number in a local Room cache of the user's leads (works offline, < 100 ms) → shows a
  full-screen-intent notification on the lock screen and a `SYSTEM_ALERT_WINDOW` overlay card on the home screen.
  Permissions asked once in onboarding with a plain-language reason screen; app works (without the card) if denied.
- Speak caller: `TextToSpeech` on `STREAM_RING`, English + Hindi voice, only the lead's name and stage.
- Lead cache: WorkManager sync every 15 min + on FCM "lead changed" push, numbers stored normalised (E.164).
- Performance: Baseline Profiles, R8 full mode, lazy-load admin modules, image cache, no WebView on main paths.

## Look (tokens)

| Token | Dark | Light |
|---|---|---|
| ground | #121317 | #F6F4F1 |
| surface | #1D2027 | #FFFFFF |
| surface-2 | #2A2F38 | #EFECE8 |
| ink | #F5F3F0 | #17181C |
| muted | #A3A6AD | #62656C |
| accent (coral) | #F0643C | #D9542E |
| primary button | gradient #B5561F → #8E5B4C | same |
| ok / warn / hot | #3CC48A / #F2B43C / #FF6B4A | |

Type: Plus Jakarta Sans (same as HRMS) 400/600/700/800. Radius: tiles 24, cards 20, buttons 22, chips full.

## Not in scope for 3.0

Being the default dialer app, auto-dialling without a tap, AI sending messages on its own, iOS.

## Go-live checklist

1. Owner approves the demo. 2. Build 3.0 debug-signed APK, run unit + screenshot tests. 3. Test the caller card
on Samsung, Xiaomi/Redmi, Vivo, Oppo/Realme (each has its own overlay and autostart settings). 4. Pilot with 3
employees for 2 days. 5. Push to all.

- [ ] **New key:** each phone uninstalls 2.0, installs 3.0, signs in again and redoes call sync / recordings set-up and the caller card switch (Me > Caller card). The in-app "Update to 3.0" prompt in 2.0 will fail with "App not installed", so tell staff to uninstall first.
