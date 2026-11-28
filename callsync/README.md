# CRM Call Sync (Android)

A small companion app for company phones. It sends each recording that the phone's own dialer makes to Archstone Connect. Every recording is filed on the lead whose **Call** button the salesperson tapped.

It does not record anything itself. Android does not allow ordinary apps to record calls. The phone's built-in dialer must have **Auto record calls** switched on.

## Which phones work

Verified from public sources (November 2026). Confirm each model with one test phone before buying more.

| Phone | Recordings can be synced? |
| --- | --- |
| **Samsung Galaxy** (Samsung's own Phone app, Indian model) | **Yes, expected.** Auto-record exists. Files go to `Recordings/Call`, which other apps can read. |
| Poco M7 5G (Indian model) | **Only by hand.** Tested November 2026: it auto-records, but keeps the file inside the Phone app. The upload works only after the salesperson plays it and taps save for every call. Not suitable for the team. |
| Other Xiaomi, Redmi, Poco with Xiaomi's own dialer | Possibly. Newer models often ship the Google Phone app instead. Check before buying. |
| Samsung Galaxy Z Fold (the one tested) | **No recordings found** in the November 2026 test. The cause is not known yet: it may not be an Indian model. |
| Vivo, iQOO | Unverified on current software. Check before buying. |
| Oppo, Realme, OnePlus, Motorola, Nothing, Pixel, and any phone using the **Google Phone** app | **No.** Google Phone stores recordings where no other app can read them, and has no auto-record. |

Calls are still listed in the CRM with their real length on every phone. Only the recording depends on the model.

## Setting up a phone (about 5 minutes)

1. In the **Phone** app: ⋮ → **Settings** → **Record calls** → switch on **Auto record calls** → **All calls**.
2. Install **CRM Call Sync**. Android asks you to allow installs from your browser or file manager the first time.
3. Open it and sign in with your normal Archstone Connect email and password.
4. Allow **Call logs** and **Music and audio**, and **Run in background**.
5. Make one test call from a lead's **Call** button. A few minutes after it ends, check that the lead page in the CRM shows **Recorded**.

On Xiaomi and Vivo phones, also allow **Autostart** for the app in the phone's security settings, or uploads may stop.

If the app shows "No call recordings were found", tap **Choose recordings folder** and pick the folder where the Phone app saves recordings. On Samsung this is **Internal storage → Recordings → Call**.

## What it does, and what it never does

- It checks every 15 minutes, after each restart, and when **Sync now** is tapped. A Wi-Fi-only setting is available.
- It uploads only recordings of calls started from the CRM. The server checks the time and the number, and refuses anything else, so personal calls stay on the phone.
- It never deletes or changes anything on the phone. Each file is fingerprinted, so it is never uploaded twice.
- It keeps a sign-in token, encrypted with the phone's secure key store. It never keeps the password. An admin can sign any phone out from the CRM.
- It talks only to the CRM, over HTTPS.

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

The APK appears at `D:\cs\app\build\outputs\apk\release\app-release.apk`.

**Before the full rollout,** create your own signing key and keep it safe. Android only updates an app that is signed with the same key it was installed with. The pilot build is signed with a standard test key.
