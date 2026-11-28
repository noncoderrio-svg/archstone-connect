# Call recording sync: architecture audit and plan

Written 28 November 2026. Branch: `call-recording-sync`.

## Decisions made (28 November 2026)

- **No Exotel.** Staff keep calling from the company phones' own SIMs. The existing Exotel code is left untouched and unused.
- **Recording is done by the phone's own dialer** ("auto-record all calls" switched on). The CRM Call Sync app uploads each recording.
- **Each recording is filed on the lead whose Call button was tapped.** Calls that were not started from the CRM are personal and never leave the phone.
- **Listening is a permission an admin grants** ("Listen to call recordings", on the Permissions screen, by role or per person). Even then, a person hears only recordings on leads they can already see. Downloading is a separate permission.

## What is built so far (server and CRM)

- Encrypted recording storage on `/data/recordings`, duplicate check by fingerprint, retention setting (Settings, Rules).
- Phone app API: sign-in with the CRM login (device token only), call list, recording check and upload, status, sign-out.
- **Call history** on every lead page, with player, speed, and download for permitted people.
- Admin list of signed-in phones, with switch-off.
- Tests: 6 new, full suite 328 passing.

Not built yet: the Kotlin phone app (needs Android build tools on this laptop), the company-wide Call Recordings page and dashboard.

## 1. What your CRM has today

| Area | What exists | What it means for call sync |
| --- | --- | --- |
| Stack | One Node server (Express 5, TypeScript) with a SQLite database, and a React web app. | Call sync is added to the same server and screens. No new stack. |
| Hosting | Docker. All data lives on the `/data` disk: database, uploads, encryption key, backups. Live at crm.pyunoraomkar.com (Coolify on your Hostinger VPS). A second copy runs on Railway with a 500 MB disk. | Recordings go on `/data` too. The Railway copy's 500 MB disk is far too small for recordings. |
| Sign-in | Email and password, two-factor codes for admins, a secure browser cookie. Lockout after 5 wrong tries. | A phone app cannot use the browser cookie. It needs its own revocable device sign-in (section 3). Your existing login is not changed. |
| People and roles | Users with six roles, per-person permission switches, reporting lines (`manager_id`), and lead visibility rules ("own", "team", "projects", "all"). | Recording access reuses the same lead visibility rules. Managers see only their team's calls. |
| Leads | One phone number per lead, stored as `+91XXXXXXXXXX`. No second phone field. A phone-number cleaner already exists. | Matching works on the existing number. A "second phone" field must be added if you want priority-2 matching. |
| Calls today | A `calls` table. Tapping **Call** in Calling mode opens a call record until the result is saved. Exotel office-line calls record exact duration and recordings, played through a signed-in, audited link. | Synced phone calls attach to these records, so the **real** duration replaces today's estimate. |
| Lead timeline | An `activities` table. Calling mode saves results there, and Performance counts calls from it. | Synced calls must not add a second "call" activity, or every call would be counted twice. |
| File storage | KYC documents encrypted on disk and served only after a permission check, with every opening logged. Property files have long private links. A storage limit (`STORAGE_LIMIT_MB`) exists. | Recordings use the KYC pattern: encrypted, private, permission-checked, logged. |
| Backups | Daily database copy. The admin "encrypted backup" download includes documents and property files. | Recordings would make that download very large. They need their own backup plan (section 6). |
| Android app | "Archstone Connect": a Capacitor app that opens your live site in a window, with Java code for phone notifications. Minimum Android 7, target Android 16. Distributed as an APK from `/app`, not the Play Store. | Not distributing through the Play Store matters: Google lets only dialer apps read call logs on the Play Store, but an APK installed from your own site may. |
| Android build tools | Not installed on this laptop (no Java, no Android SDK). | Building the APK needs these installed first (about 3 to 5 GB). |

## 2. What phones can and cannot do

This is the part that decides how much will be automatic. **None of it is confirmed until it is tested on your team's actual phones.**

| Phone | Native call recorder | Where it saves | Can our app pick it up? (expected) |
| --- | --- | --- | --- |
| Samsung (One UI dialer) | Yes, can be set to record every call automatically | Shared storage, `Recordings/Call` | **Likely yes**, through the audio library or a chosen folder |
| Xiaomi, Redmi, Poco with the Xiaomi dialer | Yes, auto-record available | Shared storage, `MIUI/sound_recorder/call_rec` | **Likely yes** |
| Phones using the **Google Phone** app (Pixel, Motorola, Nokia, and many newer Realme, Oppo, OnePlus, Vivo and Xiaomi models sold in India) | Yes, and the customer hears "this call is being recorded" | Inside the Google Phone app's private storage | **Expected no.** Android does not let other apps read it. Call logs still sync. |
| Older ColorOS, OxygenOS or Funtouch dialers | Varies by model | Usually shared storage | Must test each model |

Rules that apply to every phone:

- Since Android 10, no ordinary app can record a mobile call itself. The only way is the phone's own recorder. We will not use root, hidden system functions, accessibility tricks or secret microphone recording.
- The call list (incoming, outgoing, missed, rejected, number, time, duration) can be synced on every Android phone, once the employee allows "Call logs".
- Airtel does not record calls on ordinary SIMs.
- **Because these are company phones, choose a model that works.** Samsung Galaxy phones with Samsung's own Phone app are the most likely to work. Test one before buying more.

## 3. How the pieces fit

```
Employee's phone                                    Your CRM server (/data disk)
┌───────────────────────────┐                       ┌────────────────────────────────────┐
│ Phone's own dialer        │  saves recordings     │ /api/call-sync/*  (device sign-in)  │
│   └─► shared storage ─────┼──┐                    │   • register device                 │
│ Call log (Android)        │  │                    │   • receive call list               │
│                           │  ▼                    │   • receive recordings              │
│ CRM Call Sync app         │  watch, fingerprint,  │      ▼                              │
│   • reads call log        │  queue, upload ──────►│ match number → lead (no new leads)  │
│   • finds new recordings  │  (HTTPS, retries,     │ attach to the Calling-mode call     │
│   • WorkManager queue     │   Wi-Fi-only option)  │ store recording encrypted           │
└───────────────────────────┘                       │ unmatched calls → review queue      │
                                                    └────────────┬───────────────────────┘
                                                                 ▼
                         Web CRM: Call Recordings page, lead Call History, admin dashboard,
                         player (permission-checked, every play and download logged)
```

### The Android app: CRM Call Sync

- **Language:** Kotlin, as you asked. It is a **separate, small app**, so the existing Archstone Connect app and its users are not affected.
- **Sign-in:** the employee enters their CRM email and password, and a two-factor code if their account uses one. The server checks them exactly as the website does and returns a **device token**. The app keeps only that token, in the phone's secure key store. The password is never saved.
- **Device token:** tied to one employee and one phone. It lasts 90 days and renews while in use. An admin can switch any phone off from the CRM. The server always takes the employee from the token, never from what the phone sends.
- **Finding recordings:**
  1. Android's audio library (permission "Music and audio").
  2. Known folders for Samsung and Xiaomi.
  3. A folder the employee picks once (the system folder picker), for any other phone.
  4. If none works, the app says so plainly and points to Exotel.
- **Matching a recording to a call:** by start time (the file name or file date, compared with the call log, within a few minutes), then by the number in the file name where there is one.
- **Fingerprint:** a SHA-256 of the file, so a recording is never uploaded twice. Nothing on the phone is ever deleted.
- **Background work:** WorkManager runs every 15 minutes and after each call. It has a Wi-Fi-only setting, retries with growing waits, and survives a restart. A **Sync now** button is on the dashboard.
- **Screens:** sign-in, permissions (each explained), dashboard (name, connection, waiting, synced, failed, last sync, Sync now), queue, synced, failed, settings, diagnostics, sign out.
- **Permissions it asks for:**

| Permission | Why |
| --- | --- |
| Internet | Upload |
| Call logs | Read calls |
| Music and audio (Android 13+), or Storage (Android 11–12) | Find recordings |
| Notifications | Show sync progress and problems |
| Ignore battery optimisation | Optional, so Xiaomi and Oppo phones do not stop background sync |

It does not ask for contacts, microphone, location or SMS. If any permission is refused, the app keeps working with less, and says what is missing.

### Server additions (same stack, new files only)

New tables, all additive. Nothing existing is changed or dropped.

- `call_devices`: each phone, its employee, model, Android version, app version, last sync, active or switched off, and the token's hash.
- `phone_calls`: one row per call from the call log. Holds employee, device, direction (in, out, missed, rejected), number, time and duration. It also holds the matched lead (may be empty), the linked Calling-mode call (may be empty), and the recording status.
- `call_recordings`: the file's fingerprint, size, type, length, encrypted storage name, upload status and source device.
- Indexes on employee, lead, number, date, status and fingerprint.

New API, under `/api/call-sync/` (phone) and `/api/call-recordings/` (web):

| Route | What it does |
| --- | --- |
| `POST /call-sync/device/login` | Sign in; returns a device token. Uses the same lockout as the website. |
| `POST /call-sync/logs` | Send call list entries. Safe to send twice. |
| `POST /call-sync/recordings` | Upload one recording. Checks the fingerprint first, so a repeat is skipped. Audio types only, size limit, rate limit. |
| `GET /call-sync/status` | What the server has received from this phone. |
| `GET /call-recordings`, `GET /call-recordings/:id` | List with filters, and detail. Only calls the person may see. |
| `GET /call-recordings/:id/play` | Streams audio with seeking, after a permission check. Logged. No public links. |
| `POST /call-recordings/:id/lead` | A manager attaches an unmatched call to a lead. |
| `DELETE /call-recordings/:id` | Admin only, logged. |

New permissions, set on the existing Permissions screen:

- **Listen to call recordings:** off for everyone except admins until an admin switches it on; covers only the leads the person can already see.
- **Download call recordings:** off by default.
- **Manage call recordings:** attach unmatched calls, delete, switch off phones.

### Matching rules

1. Clean the number with the CRM's existing cleaner. It accepts +91, 91, 0-prefixed and 10-digit numbers, with or without spaces and dashes.
2. Match the lead's phone.
3. Then a second phone field, if you want one added.
4. No match: the call goes to an **Unmatched calls** queue, visible to the employee's managers and admins, who can attach it to a lead.
5. A lead is **never** created automatically.

Calls that match a lead the employee had open in Calling mode attach to that call, so the real duration replaces the estimate. They do not add a second "call" entry, so Performance numbers stay correct.

### Web screens (your existing design)

- **Call Recordings** page, with list, filters and search as you listed.
- **Call History** on each lead page: time, employee, direction, duration, recording, and the player (play, pause, seek, speed, download if allowed).
- **Dashboard:**
  - Today's calls, incoming, outgoing and missed.
  - Recorded calls, calls without recordings, and upload failures.
  - Storage used and average call length.
  - An employee table: total, recorded, missed, duration and sync health.
- **Phones** list for admins, showing each device, its last sync, and a switch-off button.

## 4. Security and privacy

- Uploads are accepted only over HTTPS. The live server already refuses to start without it.
- Recordings are encrypted on disk with the same key as KYC documents. They are never in a public folder and never in the database.
- Every play and download is written to the audit log with who and when.
- Retention period (for example 90 days) set by an admin. Older recordings are deleted automatically and the deletion is logged.
- Customers must be told calls may be recorded. Add a line to your privacy notice and your call script. India's data protection law (DPDP Act 2023) treats recordings as personal data. Please have your legal adviser confirm the wording.

## 5. Storage estimate

Phone recordings usually take 0.25 to 1 MB per minute, depending on the phone. Real sizes will be measured during the pilot.

| Team | Recorded talk per day | Per month (26 days) | 90-day retention |
| --- | --- | --- | --- |
| 3 people (pilot) | 3 × 40 calls × 2 min = 240 min | 1.5 to 6 GB | 5 to 19 GB |
| 20 people | 1,600 min | 10 to 42 GB | 31 to 125 GB |

Check how much free space your Hostinger VPS disk has before rolling out to the whole team. A 90-day retention setting keeps the total from growing forever.

## 6. Backups

- Recordings are left **out** of the in-app encrypted backup download, which would otherwise grow to many gigabytes.
- They need a separate copy: Coolify's volume backup, or a nightly copy of `/data/recordings` to cheap storage such as Hostinger backups or an S3-compatible bucket.

## 7. Plan

| Phase | Work | Who |
| --- | --- | --- |
| 1 Audit | This document | Done |
| 2 Design | Confirm the decisions below | You |
| 3 Server | Tables, device sign-in, upload, matching, encrypted storage, permissions, retention, tests | Me, on this laptop |
| 4 CRM screens | Call Recordings page, lead Call History, player, dashboard, Phones list | Me, demo on this laptop |
| 5 Android app | Kotlin app, sign-in, call log sync, recording finder, WorkManager queue, screens | Me, after build tools are installed |
| 6 Integration | App against a demo copy of the CRM | Me, with one phone |
| 7 Testing | Three real phones, including at least one Samsung and one with Google Phone; compatibility report | You hold the phones, I guide |
| 8 Deploy | Backup, then deploy to the VPS; rollback steps written | Needs your approval |
| 9 Pilot | Three salespeople for two weeks | You |

Phases 3 and 4 do not depend on the phones and can start now.

## 8. Decisions needed from you

1. **Which phones does the team use?** Brand and model for each person, or at least the three pilot phones. This decides how many calls will have recordings.
2. **Retention:** how long to keep recordings (for example 90 days).
3. **Who may download** recordings, beyond admins.
4. **Customer notice:** confirm you will add a recording notice to your script and privacy page.
5. **Android build tools:** may I install Java (Temurin JDK 17, about 200 MB) and the Android command-line tools and SDK (about 3 to 5 GB) on this laptop? Or will you build the APK on another computer with Android Studio?
6. **Second phone number on leads:** add it, yes or no.
