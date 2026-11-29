# CallBix compared with our own phone app

Written 29 November 2026. Sources: the CallBix app file `callbix-1.0.48.apk` (its permission list and parts list only; no code was copied), the CallBix help pages, the CallBix dashboard in the trial account, and our own `docs/CALL-MODULE-STATUS.md`.

## 1. The short answer

Most of the "build my own CallBix" request is already built. It is the **CRM Call Sync** phone app (`callsync/`, latest file `callsync/CRM-Call-Sync-2.1.apk`) and the **Calls** section of the CRM, both live on the server since 29 November 2026.

What is missing is not a new app. It is:

1. A test of our app on a real phone. This has never been done.
2. Six smaller features CallBix has and we do not (section 4).
3. One decision about CallBix's own microphone recorder (section 5).

## 2. How CallBix really works

| Part | What CallBix does | Evidence |
| --- | --- | --- |
| Finding calls | Reads the phone's call list, and also listens for "call started / call ended" signals | Permissions: call log, phone state. Parts: `CallStateReceiver`, `CallMonitorService` |
| Main recording method | Uses the recording the phone's own dialer saves, exactly like our app | Their help page: "CallBix uses the recordings your phone's dialer saves" |
| Fallback recording | Its own recorder, which records through the microphone using an Accessibility service | Permissions: record audio, microphone service. Part: `CallRecorderAccessibilityService` |
| Staying alive | A permanent notification service, restart after reboot | `CallMonitorService`, `BootReceiver` |
| Extras | Contact names, pop-up notes screen after a call, WhatsApp call logging (reads notifications), follow-up reminders, location for field visits, Google advertising ID and analytics | Permission list |

CallBix asks the phone for 30 permissions. Ours asks for 9.

## 3. What CallBix achieved on your phone

From the trial dashboard, last 7 days, one phone:

- 101 calls logged, 95 connected.
- **11 recorded, which is 12% of connected calls.**
- Your phone's Accessibility screen shows "CallBix call recorder: Not working".

So CallBix does not get most recordings on this phone either. Its own help page says why: on phones that use Google's Phone app (many Xiaomi, Redmi, POCO, OnePlus, Oppo, Realme, Motorola and Pixel models) the dialer keeps recordings private, and "no app can get around it". Its fallback recorder hears your side clearly, and the customer only on speaker or wired earphones.

## 4. Feature by feature

| Feature | CallBix | Ours today |
| --- | --- | --- |
| Log incoming, outgoing, missed, rejected calls with duration | Yes | Yes |
| Upload the dialer's own recordings and match them to calls | Yes | Yes |
| Match calls to CRM leads by number; review queue for unclear ones | Through an outside CRM link | Yes, built in |
| No duplicates, offline queue, retry, Wi-Fi only setting | Yes | Yes |
| Phones page with health of each phone | Yes | Yes |
| Player, speed control, AI transcript and summary | Yes (paid AI minutes) | Yes (your own AI key) |
| Who may listen and download, audit of every listen | Partly | Yes |
| Recordings encrypted on the server, retention period | Yes | Yes |
| Set-up wizard with a test call and honest verdict | Simple | Yes |
| **Choose which SIM is logged; keep the personal SIM private** | Yes | **No** |
| **Private numbers that never leave the phone** | Yes | **No** (our ignore list is on the server) |
| **Contact names from the phone** | Yes | **No** (we show the CRM lead name) |
| **Very large recordings resume after a break** | Unknown | **No** |
| **"To call back" list: missed calls not yet returned** | Yes | **No** |
| **Daily targets per person (calls, talk time)** | Yes | **No** |
| Notes pop-up the moment a call ends | Yes | No |
| WhatsApp calls logged | Yes | No |
| Own microphone recorder | Yes, with limits | No, by your earlier decision |
| Instant sync when a call ends | Yes (always-on service) | Within about a minute where Android allows, else 15 minutes |

## 5. The one real decision: the microphone recorder

Since Android 10, a normal app that records the microphone during a phone call gets silence. The only way round it is an Accessibility service. That is what CallBix uses.

Your brief says two things that pull against each other:

- "Do not use Accessibility Services to bypass Android privacy restrictions."
- "Build the same as CallBix."

Facts to weigh:

- It would be a second recording method only for phones whose dialer hides recordings.
- Quality is poor unless the employee uses the speaker or wired earphones.
- On your phone CallBix's recorder shows "Not working" and only 12% of calls were recorded.
- The customer hears no "this call is recorded" announcement. A legal adviser should confirm this is acceptable before you rely on it.
- Android 13 and later make the employee switch on "Allow restricted settings" by hand on each phone.

My recommendation: do not build it. Buy phones whose own dialer saves recordings as files (Samsung Indian models are the usual choice) and prove one with our set-up wizard first.

## 6. Phone compatibility, as known today

Nothing in this table is proven by our own test yet. It comes from public sources and CallBix's help pages.

| Maker | Call list | Dialer recordings our app can read | Notes |
| --- | --- | --- | --- |
| Samsung (Indian models) | Expected yes | Expected yes | Best candidate. Remove the app from "Sleeping apps". |
| Xiaomi, Redmi, POCO | Expected yes | Depends on model. Older MIUI dialer: yes. Google Phone dialer: no | Poco M7 5G is known private. Needs Autostart on. |
| Vivo, iQOO | Expected yes | Often yes | Needs background activity allowed. |
| Oppo, Realme | Expected yes | Depends on dialer | Needs Auto launch allowed. |
| OnePlus | Expected yes | Newer models use Google Phone: no | |
| Motorola, Pixel | Expected yes | No | Google Phone dialer, recordings private. |

Statuses the CRM already shows for each phone: Compatible, Calls only, Permission needed, Sync error, Offline.

## 7. Company-owned phones and central management

- Our APK is signed with your own release key (`D:\AndroidDev\keys`). Phones accept updates only from that key.
- Installing from a link always shows Android's "unknown app" warning. This is normal for every app outside the Play Store.
- For 10 phones, hand installation is practical. For more, a phone-management service (Android Enterprise, for example the free tier of a managed-device product) can install the app and pre-approve the call-log permission on company-owned phones. That needs each phone factory-reset and enrolled; it is a later step.

## 8. Suggested order of work

1. Install `CRM-Call-Sync-2.1.apk` on your phone and run the set-up wizard. Ten minutes, and it tells us more than any further coding.
2. Add the privacy and reliability gaps on the phone: SIM choice, private numbers, contact names, resumable uploads.
3. Add the two dashboard items: "To call back" and daily targets.
4. Decide on the microphone recorder (section 5).
