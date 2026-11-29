# CRM Call Sync (Android), version 2.0

A small companion app for company phones. It sends the phone's call list to Archstone Connect, and uploads the recordings that the phone's own Phone app makes. The CRM matches each call to a lead by its number.

It does not record anything itself. Android does not allow ordinary apps to record calls. The phone's built-in Phone app must have **Auto record calls** switched on, and it must save its recordings where other apps are allowed to read them. Some phones do, some do not. The set-up test in the app finds out for each phone.

The contract this app is built to is `docs/CALL-MODULE-PLAN.md` (sections 5.1 and 8).

## What changed from version 1.0

| | 1.0 | 2.0 |
| --- | --- | --- |
| Calls sent | Only used for calls started from the CRM | Every call on the phone: incoming, outgoing, missed, rejected. The admin chooses in the CRM whether the CRM keeps all of them or only CRM calls. |
| Sending calls | The last 3 days, every time | Only what is new since the last call the CRM accepted, plus a 6 hour overlap. The CRM drops repeats. |
| Upload queue | A list in the app's settings | A small database on the phone. Survives restarts. Retries after 1, 5, 15, 60 and 180 minutes, then every 6 hours for about 7 days. Manual Retry. |
| Rules | A Wi-Fi switch on the phone | Set by the admin in the CRM: Wi-Fi only or any connection, upload hours, largest file, how many at once, how often to sync. The phone cannot change them. |
| Health | None | Battery, network, permissions, queue counts, last errors, Phone app, Android version and app version go to the CRM with every sync. |
| After a call | Waited for the 15 minute timer | Android wakes the app when the call list or the audio library changes. The timer is still there as the fallback. |
| Screens | One | Dashboard, Permissions and setup, Set-up test, Diagnostics |
| Notice | None | The CRM's monitoring notice is shown at sign-in and always on the dashboard. The tap on "I understand" is reported to the CRM. |

## What it does, and what it never does

- It reads the phone's call list and the Phone app's recording files. Nothing else.
- It never records, never listens to calls, and never deletes or changes anything on the phone.
- It does not read contacts, messages, location, the microphone, the phone's own number, the IMEI or the SIM serial.
- It asks the CRM about each recording before sending it. Only the file's fingerprint and the call's time and number go in that question. A file the CRM does not want stays on the phone.
- A file is marked done only when the CRM answers that it stored the file and the fingerprint matched.
- It keeps a sign-in token, encrypted with a key in the phone's secure key store. It never keeps the password. There are no keys or passwords inside the app file.
- A recording's details (the customer's number, the file name, the call it belongs to) travel in a request header, not in the address, so they do not end up in the server's or a proxy's access log.
- It talks only to the CRM address, over HTTPS, and does not follow redirects. If someone types a different address on the sign-in screen, the app asks before it sends the password there.
- No service keeps running. All background work is ordinary Android scheduled work (WorkManager).
- Nothing the app stores is copied to a cloud backup or to a new phone. A new phone signs in afresh.
- Nothing is sent before the person holding the phone has tapped **I understand** on the notice. That holds after a sign-in, and also after an admin assigns the phone to another employee in the CRM: sync stops, the phone shows a notification, and it starts again when the new person taps the button.
- When the notice text changes (for example the admin switches to "all calls"), the phone shows one notification asking the person to read it. Sync carries on meanwhile; the CRM shows whether the notice was acknowledged.

### Permissions

| Permission | Why | If refused |
| --- | --- | --- |
| Internet | Talk to the CRM | The app cannot work |
| Network state | Know Wi-Fi from mobile data, to follow the admin's "Wi-Fi only" rule | (granted by Android without asking) |
| Call logs | List calls in the CRM; know which recording belongs to which call | No calls are listed |
| Music and audio (Android 13 and later) or Storage (Android 12 and earlier) | Find the Phone app's recording files | No recordings, unless a recordings folder is chosen |
| Notifications (Android 13 and later asks) | Tell the employee when sync has stopped and needs them | Problems show only inside the app |
| Ignore battery optimisation | Lets the employee allow background sync | Android may hold sync back for hours on a phone where nobody opens the app, so calls and recordings arrive late. Treat this one as needed. |

The job library the app uses (WorkManager) adds three more by itself, none of which shows a question: keep the phone awake while a job runs (`WAKE_LOCK`), start again after a restart (`RECEIVE_BOOT_COMPLETED`), and an internal one named after the app (`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`). The library also asks for `FOREGROUND_SERVICE`; version 2.0 removes it, because the app never runs a foreground service.

Not requested, on purpose: phone state, record audio, all-files access, contacts, location, SMS, accessibility.

## Which phones work

Only a test on the real phone proves it. This table is what is known on 29 November 2026.

| Phone | Calls listed | Recordings synced | How we know |
| --- | --- | --- | --- |
| Samsung Galaxy with Samsung's own Phone app, Indian model | Expected yes | **Expected yes.** Files should go to `Recordings/Call`, which other apps can read. | Public information only. **Not confirmed on a real phone.** |
| Poco M7 5G, Indian model | Expected yes | **No. Not compatible.** It records, but the Phone app keeps each file private until a person opens it and taps save. | Our own test, 28 November 2026 (with app 1.0) |
| Samsung Galaxy Z Fold (the unit tested) | Expected yes | **None found.** Cause unknown; it may not be an Indian model. | Our own test, 28 November 2026 (with app 1.0) |
| Other Xiaomi, Redmi, Poco | Expected yes | Unknown. Some models save to `MIUI/sound_recorder/call_rec`, newer ones often use Google's Phone app. | Not tested |
| Vivo, iQOO, Oppo, Realme, OnePlus | Expected yes | Unknown | Not tested |
| Any phone that uses **Google's Phone app** (Pixel, Motorola, Nothing, many others) | Expected yes | Expected no. Its recordings are private to the Phone app. | Public information only |

"Calls listed" has not been confirmed with app 2.0 on any phone yet. Buy one phone of a model, run the set-up test, and only then buy more.

The app shows a warning on a Poco M7 5G before the test. It recognises that phone by its model code (`24108PCE2…`) or the words "Poco M7" in the model name. That code is from public sources and has not been checked on the real phone. The warning is only a hint; the test decides.

## Setting up a phone (about 5 minutes)

1. Install **CRM Call Sync** (see "Getting the app onto phones").
2. Open it and sign in with the employee's normal Archstone Connect email and password.
3. Read the notice and tap **I understand**.
4. Tap **Start the set-up test** and follow the 8 steps:
   1. **This phone.** Shows the maker, model, Android version and Phone app.
   2. **Permissions.** Allow Call logs, Music and audio, Notifications and Run in background.
   3. **Switch on auto-record** in the Phone app, for all calls. The app shows the steps for this phone.
   4. **Test call.** Call any number, talk for 10 seconds, hang up, come back.
   5. **Find the recording.** The app looks for up to 3 minutes. Do not open or save the recording yourself.
   6. **Upload** the test file.
   7. **Confirm.** The app asks the CRM whether the file really arrived.
   8. **Result.** The CRM's own verdict: **Compatible**, **Calls only** (recordings not compatible), or **Not compatible**, with the reasons.
5. The same report is in the CRM under Calls, Phones.

One phone belongs to one employee. If the phone is already assigned to someone else, sign-in is refused and names that person; an admin unlinks or reassigns it in the CRM.

On Xiaomi, Redmi, Poco, Vivo, Oppo and Realme phones, also allow **Autostart** for the app in the phone's Security or Battery settings. The app cannot check or open that setting.

If the admin's rule is "Wi-Fi only", step 6 waits for Wi-Fi like every other recording upload. The upload hours are not applied to the one small test file.

If the test says no recording was found, the app offers **Choose recordings folder**. Pick the folder where the Phone app saves recordings (on Samsung usually Internal storage, Recordings, Call) and look again. If it still finds nothing, that phone's recordings cannot be synced.

## Test scenarios checklist (for the Device Compatibility Report)

Run these on each new phone model after the set-up test. Mark each one pass or fail in the CRM (Calls, Phones, the phone's report). For the first six the CRM also shows what really arrived.

| # | Scenario | What to do | Pass when |
| --- | --- | --- | --- |
| 1 | Incoming answered | Receive a call and talk for 30 seconds | The call and its recording appear in the CRM |
| 2 | Incoming missed | Let a call ring out | The call appears as missed; no recording is expected |
| 3 | Outgoing answered | Call a number and talk for 30 seconds | The call and its recording appear |
| 4 | Outgoing unanswered | Call a number that does not pick up | The call appears as not answered; no recording |
| 5 | Short call | An answered call under 30 seconds | Call and recording appear |
| 6 | Long call | An answered call of 10 minutes or more | Call and recording appear, and the recording plays to the end |
| 7 | Phone offline | Switch on aeroplane mode and leave it on for longer than the CRM's "offline after" time (60 minutes unless an admin changed it), then switch it off | The CRM shows the phone offline, then online again |
| 8 | Recording created offline | With mobile data and Wi-Fi off, make an answered call | The call and recording appear after the internet returns |
| 9 | Upload after internet returns | As 8, with several calls | All of them arrive, none twice |
| 10 | Duplicate recording | Tap Sync now several times; reinstall the app and sign in again | Nothing appears twice in the CRM |
| 11 | App restarted | Swipe the app away from recent apps, then make a call | The call and recording still arrive |
| 12 | Phone restarted | Restart the phone, do not open the app, make a call | The call and recording still arrive |
| 13 | Employee logged out | Sign out in the app, make a call, sign in again | Nothing is sent while signed out; calls made meanwhile arrive after sign-in |
| 14 | Permissions revoked | Remove Call logs in the phone's settings | The app shows a notification and the dashboard says what is missing; the CRM's phone list shows the permission off |
| 15 | Storage almost full | Fill the phone until under 200 MB is free, make a call | The call arrives; the CRM shows the free space; if the Phone app could not save the recording the app says none was found |

Also worth noting for each model: the Phone app's name, where it saves files, the file type (AMR files cannot be transcribed by the AI), how many seconds after the call the file appears, and battery use over a working day.

## Getting the app onto phones

The app is not in the Play Store. It is given out by the CRM itself, to signed-in people only.

1. An admin opens the CRM, **Calls**, **Phones**, and uploads the APK file there with its version name and version code (for this build: `2.0` and `2`).
2. On the phone, open the browser, sign in to the CRM, and open `https://crm.pyunoraomkar.com/api/call-app/download`. The file downloads.
3. Open the downloaded file. Android asks once to allow installs from the browser.

The CRM page for step 1 and the download route were built by other engineers in this version. They have not been tried with this APK yet.

## Updating phones

1. Raise `versionCode` and `versionName` in `callsync/app/build.gradle.kts`. The CRM refuses an upload whose version code is not higher than the one it has.
2. Build the APK (below) and upload it in the CRM as above.
3. To make it required, set the lowest app version code allowed in the CRM's call settings (the `min_app_version_code` rule). Phones below it show **Update this app** on the dashboard and a notification. The button opens the download in the browser. Call lists keep syncing meanwhile.
4. The employee installs the file over the old app. Sign-in, the queue and the chosen folder are kept.

**Signing key.** Android only updates an app with a file signed by the same key. From version 2.1 the app is signed with its own release key, not the laptop's test key.

- **Where it lives:** `D:\AndroidDev\keys\` holds `archstone-callsync-release.jks` (the key), `keystore.properties` (its password and name) and `README-KEEP-SAFE.txt`. None of this is in the repo and none of it must ever be added to it.
- **Back it up:** copy the whole `keys` folder to two safe places, for example an encrypted USB drive and the owner's password manager. If the key or its password is lost, updates are impossible: every phone must uninstall the app and install a new one.
- **How builds pick it up:** `app/build.gradle.kts` reads the properties file named in the environment variable `CALLSYNC_KEYSTORE_PROPS`, or else `D:/AndroidDev/keys/keystore.properties`. If the file is missing the build still works but signs with the test key and prints a WARNING in the Gradle output. Do not hand that APK to staff.
- **One-time step for phones that have the 2.0 pilot app:** that app was signed with the old test key, so Android will not install 2.1 over it. On each such phone, uninstall CRM Call Sync once, then install 2.1 and sign in again. From 2.1 onward, updates install over the top as normal.
After updating from 1.0, the app keeps the sign-in and the list of files it already handled. The dashboard shows the notice with an **I understand** button, and the phone shows as "Not tested yet" until the set-up test is run.

## How sync works

| When | What happens |
| --- | --- |
| Every 15 minutes or as the admin set (never under 15) | One sync pass, when there is a connection |
| After a call ends | Android wakes the app when the call list or audio library changes; a pass starts within about a minute. If the call's recording is not there yet, the app looks again 2 minutes later, up to 3 times. |
| When the internet returns | Waiting work starts by itself |
| Sync now | A pass straight away |
| After a restart | Android restores the scheduled work |

One pass: send the health report and pick up the admin's rules; send new calls; look for new recording files and pair each with an answered call (by the time in the file name, or when the file was saved); ask the CRM which files it wants; start the uploads. Uploads follow the admin's Wi-Fi rule and upload hours. Android can delay background work to save battery; how much depends on the phone maker.

A recording file is uploaded only if it pairs with an answered call in the call list (or, when Call logs is not allowed, only if it is clearly a call recording by its folder or name).

Two rules keep personal audio out:

- In the phone's audio library the app looks only in folders or file names that say "call" (or OnePlus's `PhoneRecord`). The plan also listed the bare `sound_recorder` folder; that was taken out in review, because on Xiaomi phones it holds the person's own voice notes. Xiaomi call recordings sit in `sound_recorder/call_rec`, which is still covered. A phone that saves call recordings somewhere else is handled with **Choose recordings folder**.
- A file with no call time in its name is paired with a call only if it is no longer than that call plus 2 minutes. A song or a long voice note saved just after a call is left alone.

The phone reads at most the 5,000 newest calls in the look-back window. The mark for "calls already accepted" never moves past the present time, so a call with a wrong future date cannot hide later calls.

## Building the APK

The tools are on this laptop in `D:\AndroidDev`: Java 21, the Android SDK and Gradle's cache. Build from a short path, because Windows path limits break Android builds:

```powershell
robocopy "C:\Users\Lenovo\archstone connect\callsync" D:\cs /MIR /XD build .gradle /XF local.properties *.apk
```

```powershell
Set-Content D:\cs\local.properties 'sdk.dir=D:/AndroidDev/sdk'
```

```powershell
$env:JAVA_HOME='D:\AndroidDev\jdk'; $env:GRADLE_USER_HOME='D:\AndroidDev\gradle'; cd D:\cs; .\gradlew.bat assembleRelease
```

The APK appears at `D:\cs\app\build\outputs\apk\release\app-release.apk`. Copy it to `callsync\CRM-Call-Sync-2.1.apk` (APK files are not kept in git).

Checks that run on the laptop (file-name times, pairing a file with a call, retry timing, upload hours):

```powershell
$env:JAVA_HOME='D:\AndroidDev\jdk'; $env:GRADLE_USER_HOME='D:\AndroidDev\gradle'; cd D:\cs; .\gradlew.bat testReleaseUnitTest
```

To see what the APK asks for, and which key signed it:

```powershell
D:\AndroidDev\sdk\build-tools\35.0.0\aapt2.exe dump permissions D:\cs\app\build\outputs\apk\release\app-release.apk
```

```powershell
$env:JAVA_HOME='D:\AndroidDev\jdk'; D:\AndroidDev\sdk\build-tools\35.0.0\apksigner.bat verify --print-certs D:\cs\app\build\outputs\apk\release\app-release.apk
```

A successful build proves the app compiles. It does not prove it works on a phone.

## Source map

| File | What it does |
| --- | --- |
| `Api.kt` | The CRM's phone routes (`/api/call-sync/...`), always as a version 2 app |
| `Store.kt` | Settings, the encrypted token, the admin's rules, what the CRM last said |
| `QueueDb.kt` | The upload queue (a small database on the phone) |
| `Finder.kt` | Reads the call list and finds recording files; pairs a file with a call |
| `DeviceInfo.kt` | Phone facts and the health report |
| `SyncWorker.kt` | One sync pass, and the list of background jobs (`Jobs`) |
| `UploadWorker.kt` | Asks the CRM about a file and uploads it (`Uploader`), under the admin's rules |
| `CallWatch.kt` | The "after a call ends" trigger |
| `Notifier.kt` | The one quiet notification channel for problems |
| `Compat.kt` | Phone app hints, the compatibility checks, the report text |
| `LoginActivity.kt` | Sign in, then the monitoring notice |
| `MainActivity.kt` | Dashboard |
| `PermissionsActivity.kt` | Permissions and setup |
| `SetupWizardActivity.kt` | The 8 step set-up test |
| `DiagnosticsActivity.kt` | Diagnostics and the shareable Device Compatibility Report |
| `src/test/.../RulesTest.kt` | The laptop checks |
