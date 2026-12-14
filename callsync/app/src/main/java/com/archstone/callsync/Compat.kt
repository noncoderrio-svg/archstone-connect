package com.archstone.callsync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the set-up test found on this phone. Filled in step by step by the wizard. */
class TestResult {
    var autoRecordConfirmed = false
    var callSeen = false
    var callType = ""
    var callDurationSec = 0
    var recordingFound = false
    var recordingSource = "none"   // mediastore | folder | none
    var recordingFolder = ""
    var recordingFormat = ""
    var detectionDelaySeconds: Int? = null
    var uploaded = false
    var uploadError = ""
    var serverConfirmed = false
    var testSha256: String? = null
    var notes = ""
}

/**
 * Compatibility: what is known about this phone's Phone app before the test, the checks the test makes,
 * and the Device Compatibility Report. The result shown to people is always the CRM's own verdict,
 * made from what really arrived there. This app's own opinion is sent only as "claimed".
 */
object Compat {
    val CHECK_LABELS = linkedMapOf(
        "call_log_permission" to "Call logs permission",
        "audio_permission" to "Music and audio permission",
        "notifications" to "Notifications",
        "battery" to "Run in background",
        "dialer_known" to "Phone app identified",
        "auto_record_confirmed" to "Auto-record switched on (as the person said)",
        "test_call_seen" to "Test call seen in the call list",
        "recording_found" to "Recording file found",
        "recording_uploaded" to "Recording uploaded",
        "server_confirmed" to "CRM confirmed it arrived",
    )

    /**
     * The CRM's verdict in words. "partial" means one half works: recordingArrived says which half,
     * when this phone's own last test is known (true: the test recording arrived; false: it did not; null: not known).
     */
    fun statusLabel(status: String, recordingArrived: Boolean? = null) = when (status) {
        "compatible" -> "Compatible"
        "partial" -> when (recordingArrived) {
            false -> "Calls only. Recordings NOT compatible"
            true -> "Recordings only. Call list NOT reaching the CRM"
            null -> "Partly compatible"
        }
        "not_compatible" -> "Not compatible"
        else -> "Not tested yet"
    }

    fun statusMeaning(status: String, recordingArrived: Boolean? = null) = when (status) {
        "compatible" -> "Calls and their recordings reach the CRM from this phone."
        "partial" -> when (recordingArrived) {
            false -> "Calls are listed in the CRM, but recordings are NOT compatible on this phone: no recording file reached the CRM."
            true -> "The test recording reached the CRM, but this phone's call list did not. Allow the Call logs permission and run the test again."
            null -> "Only one of the two reaches the CRM from this phone: the call list or the recordings. Open Diagnostics to see which."
        }
        "not_compatible" -> "Neither the test recording nor this phone's call list reached the CRM."
        else -> "Run the set-up test to find out whether this phone's recordings can be synced."
    }

    /** Whether the last set-up test on this phone got its recording to the CRM. Null when no test has been run here. */
    fun recordingArrived(store: Store): Boolean? {
        val report = try { JSONObject(store.lastReport) } catch (e: Exception) { return null }
        val checks = report.optJSONArray("checks") ?: return null
        for (i in 0 until checks.length()) {
            val c = checks.optJSONObject(i) ?: continue
            if (c.optString("key") == "server_confirmed") return c.optBoolean("ok")
        }
        return null
    }

    /** A hint about this Phone app, from what is publicly known. It never decides the result: only the test does. */
    fun dialerHint(info: DeviceInfo): String {
        val pkg = info.dialerPackage()
        val maker = (info.manufacturer + " " + info.brand).lowercase(Locale.ROOT)
        return when {
            pkg == "com.samsung.android.dialer" -> "Samsung's own Phone app. It usually saves recordings to Recordings, Call, where this app can read them. It usually works, but must still be tested."
            pkg == "com.google.android.dialer" -> "Google's Phone app. Its recordings are usually private to the Phone app, so other apps cannot read them. Expect calls only."
            pkg.isBlank() -> "Android did not say which Phone app this phone uses. The test will show what works."
            maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco") -> "A Xiaomi, Redmi or Poco Phone app. Some models save recordings where this app can read them and some keep them private. It must be tested."
            maker.contains("oppo") || maker.contains("realme") || maker.contains("oneplus") -> "An Oppo, Realme or OnePlus Phone app. It must be tested."
            maker.contains("vivo") || maker.contains("iqoo") -> "A Vivo or iQOO Phone app. It must be tested."
            else -> "This Phone app is not one we know. It must be tested."
        }
    }

    /** Results from our own real-phone tests. Shown as a warning; the test on this phone still decides. */
    fun knownModelWarning(info: DeviceInfo): String {
        val text = "${info.manufacturer} ${info.brand} ${info.model}".lowercase(Locale.ROOT)
        val pocoM7 = text.contains("poco m7") || info.model.uppercase(Locale.ROOT).startsWith("24108PCE2")
        return if (pocoM7) {
            "Known result for the Poco M7 5G (our test, 28 November 2026): NOT compatible for recordings. " +
                "It records calls, but its Phone app keeps each recording private until a person opens it and taps save. " +
                "Automatic sync of recordings does not work on this model. Calls are still listed."
        } else ""
    }

    /** How to switch on automatic recording in this Phone app, in plain steps. */
    fun autoRecordSteps(info: DeviceInfo): String {
        val pkg = info.dialerPackage()
        val maker = (info.manufacturer + " " + info.brand).lowercase(Locale.ROOT)
        return when {
            pkg == "com.samsung.android.dialer" ->
                "1. Open the Phone app.\n2. Tap the three dots, then Settings.\n3. Tap Record calls.\n4. Switch on Auto record calls and choose All calls."
            pkg == "com.google.android.dialer" ->
                "1. Open the Phone app.\n2. Tap the three dots, then Settings.\n3. Look for Call recording.\n" +
                    "If there is no Call recording, this phone cannot record calls. Where it exists, the recordings usually stay inside the Phone app."
            maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco") ->
                "1. Open the Phone app.\n2. Open its Settings.\n3. Tap Call recording.\n4. Switch on Record calls automatically and choose All numbers."
            else ->
                "1. Open the Phone app.\n2. Open its Settings.\n3. Look for Call recording or Record calls.\n4. Switch on automatic recording for all calls.\n" +
                    "If there is no such setting, this phone cannot record calls by itself."
        }
    }

    /** Where this maker's Phone app usually saves recordings, to help the person in the folder picker. A guess, said as one. */
    fun likelyFolder(info: DeviceInfo): String {
        val maker = (info.manufacturer + " " + info.brand).lowercase(Locale.ROOT)
        return when {
            maker.contains("samsung") -> "On Samsung it is usually: Internal storage, Recordings, Call (or Internal storage, Call)."
            maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco") -> "On Xiaomi, Redmi and POCO phones it is usually: Internal storage, MIUI, sound_recorder, call_rec."
            maker.contains("oppo") || maker.contains("realme") || maker.contains("oneplus") -> "On Oppo, Realme and OnePlus it is usually: Internal storage, Music, Recordings, Call Recordings (or Recordings, Call Recordings)."
            maker.contains("vivo") || maker.contains("iqoo") -> "On Vivo and iQOO it is usually: Internal storage, Recordings, Record, Call (or Record, PhoneRecord)."
            maker.contains("motorola") || maker.contains("moto") -> "On Motorola phones using Google Phone, recordings are private to the dialer; if using a custom folder, pick Recordings, Call."
            else -> "Pick the folder where your Phone app saves call recordings."
        }
    }

    /** The ten checks, in the order the CRM lists them. */
    fun checks(info: DeviceInfo, test: TestResult): JSONArray {
        val list = JSONArray()
        fun add(key: String, ok: Boolean, detail: String) = list.put(JSONObject().put("key", key).put("ok", ok).put("detail", detail.take(300)))
        add("call_log_permission", info.canReadCalls(), if (info.canReadCalls()) "Allowed" else "Not allowed, so calls cannot be listed")
        add("audio_permission", info.canReadAudio(), when {
            info.canReadAudio() -> "Allowed"
            info.canReadFolder() -> "Not allowed, but a recordings folder was chosen"
            else -> "Not allowed, so recordings cannot be found"
        })
        add("notifications", info.notificationsAllowed(), if (info.notificationsAllowed()) "Allowed" else "Not allowed, so problems are shown only inside the app")
        add("battery", info.batteryUnrestricted(), if (info.batteryUnrestricted()) "Not restricted" else "The phone may pause background sync to save battery")
        val dialer = info.dialerPackage()
        add("dialer_known", dialer.isNotBlank(), if (dialer.isBlank()) "Android did not name the Phone app" else "${info.dialerLabel()} ($dialer)".trim())
        add("auto_record_confirmed", test.autoRecordConfirmed, if (test.autoRecordConfirmed) "The person said it is switched on. The app cannot read this setting." else "Not confirmed by the person")
        add("test_call_seen", test.callSeen, if (test.callSeen) "A ${test.callType} call of ${test.callDurationSec} seconds" else "No answered call was seen after the test began")
        add("recording_found", test.recordingFound, if (test.recordingFound) {
            "${if (test.recordingSource == "folder") "Chosen folder" else "Audio library"}: ${test.recordingFolder}. ${test.recordingFormat}".trim()
        } else "No recording file that other apps can read")
        add("recording_uploaded", test.uploaded, if (test.uploaded) "Sent" else test.uploadError.ifBlank { "Not sent" })
        add("server_confirmed", test.serverConfirmed, if (test.serverConfirmed) "The CRM has the test file" else "The CRM did not confirm the test file")
        return list
    }

    /** What this app would guess. The CRM does not trust it; it is sent so a disagreement is visible to the admin. */
    fun claimed(info: DeviceInfo, test: TestResult) = when {
        test.serverConfirmed && (test.callSeen || info.canReadCalls()) -> "compatible"
        test.callSeen || info.canReadCalls() || test.serverConfirmed -> "partial"
        else -> "not_compatible"
    }

    /** The body for POST /compat. */
    fun report(info: DeviceInfo, test: TestResult): JSONObject {
        val body = JSONObject()
            .put("claimed_status", claimed(info, test))
            .put("manufacturer", info.manufacturer.take(60))
            .put("model", info.model.take(60))
            .put("android_version", info.androidVersion.take(20))
            .put("sdk_int", info.sdkInt)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("dialer_package", info.dialerPackage().take(120))
            .put("dialer_label", info.dialerLabel())
            .put("recording_source", if (test.recordingFound) test.recordingSource else "none")
            .put("recording_folder", test.recordingFolder.take(200))
            .put("recording_format", test.recordingFormat.take(40))
            .put("upload_result", if (test.uploaded) "ok" else if (test.recordingFound) "failed" else "skipped")
            .put("checks", checks(info, test))
            .put("notes", test.notes.take(2000))
        test.detectionDelaySeconds?.let { body.put("detection_delay_seconds", it.coerceIn(0, 86400)) }
        test.testSha256?.takeIf { it.length == 64 }?.let { body.put("test_sha256", it) }
        info.folders()?.let { body.put("folders", it) }
        return body
    }

    /** Keeps the report and the CRM's answer on the phone, for the Diagnostics screen. */
    fun save(store: Store, sent: JSONObject, verdict: JSONObject?, error: String) {
        val saved = JSONObject(sent.toString()).put("created_ms", System.currentTimeMillis())
        if (verdict != null) saved.put("server", verdict) else saved.put("server_error", error)
        store.lastReport = saved.toString()
    }

    /** The Device Compatibility Report as plain text, for sharing with the admin. No sign-in details and no phone numbers. */
    fun text(context: Context): String {
        val store = Store(context)
        val info = DeviceInfo(context)
        val queue = QueueDb.get(context)
        val time = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.ENGLISH)
        val out = StringBuilder()
        out.append("CRM Call Sync: Device Compatibility Report\n")
        out.append("Written: ${time.format(Date())}\n\n")
        out.append("THIS PHONE\n")
        out.append("Maker and model: ${info.manufacturer} ${info.model}\n")
        out.append("Android: ${info.androidVersion} (SDK ${info.sdkInt})\n")
        out.append("App: ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})\n")
        out.append("Phone app (dialer): ${info.dialerLabel().ifBlank { "not named" }} ${info.dialerPackage().let { if (it.isBlank()) "" else "($it)" }}\n")
        out.append("Signed in as: ${store.userName.ifBlank { "nobody" }}\n")
        knownModelWarning(info).takeIf { it.isNotBlank() }?.let { out.append("$it\n") }

        out.append("\nSET-UP TEST\n")
        val report = try { JSONObject(store.lastReport) } catch (e: Exception) { null }
        if (report == null) {
            out.append("The set-up test has not been run on this phone.\n")
            out.append("Status in the CRM: ${statusLabel(store.compatStatus)}\n")
        } else {
            out.append("Test done: ${time.format(Date(report.optLong("created_ms")))}\n")
            val server = report.optJSONObject("server")
            if (server != null) {
                out.append("Result from the CRM: ${statusLabel(server.optString("status"), recordingArrived(store))}\n")
                val reasons = server.optJSONArray("reasons")
                if (reasons != null) for (i in 0 until reasons.length()) out.append("  - ${reasons.optString(i)}\n")
            } else {
                out.append("Result from the CRM: none. The report could not be sent: ${report.optString("server_error")}\n")
            }
            out.append("Checks:\n")
            val checks = report.optJSONArray("checks") ?: JSONArray()
            for (i in 0 until checks.length()) {
                val c = checks.getJSONObject(i)
                out.append("  [${if (c.optBoolean("ok")) "YES" else "NO "}] ${CHECK_LABELS[c.optString("key")] ?: c.optString("key")}: ${c.optString("detail")}\n")
            }
            out.append("Recording found in: ${report.optString("recording_source")} ${report.optString("recording_folder")}\n")
            out.append("Recording format: ${report.optString("recording_format").ifBlank { "none" }}\n")
            out.append("Seconds from call end until the file was seen: ${if (report.has("detection_delay_seconds")) report.optInt("detection_delay_seconds").toString() else "not measured"}\n")
            out.append("Upload: ${report.optString("upload_result")}\n")
            report.optString("notes").takeIf { it.isNotBlank() }?.let { out.append("Notes: $it\n") }
        }

        out.append("\nRIGHT NOW\n")
        out.append("Call logs: ${yes(info.canReadCalls())}. Music and audio: ${yes(info.canReadAudio())}. Notifications: ${yes(info.notificationsAllowed())}. " +
            "Run in background: ${yes(info.batteryUnrestricted())}. Recordings folder chosen: ${if (info.canReadFolder()) "yes" else "no"}.\n")
        out.append("Recordings last found in: ${store.recordingSource} ${store.recordingFolder}\n")
        out.append("In the last ${store.policy.lookbackDays} days: ${store.answeredSeen} answered calls, ${store.recordingsSeen} recording files that belong to a call.\n")
        out.append("Battery: ${info.batteryPercent()?.let { "$it%" } ?: "unknown"}. Network: ${info.network()}. Free storage: ${info.freeStorageMb()?.let { "$it MB" } ?: "unknown"}.\n")
        out.append("Upload queue: ${queue.pendingCount()} waiting, ${queue.failedCount()} failed, ${queue.doneCount()} done, ${queue.skippedCount()} not needed by the CRM.\n")
        for (f in queue.failed(20)) out.append("  Failed: ${Finder.hideNumbers(f.name)}: ${f.lastError} (${f.attempts} tries)\n")
        out.append("Last sync: ${if (store.lastSyncAt == 0L) "never" else time.format(Date(store.lastSyncAt))}. " +
            "Last sync with no problem: ${if (store.lastGoodSyncAt == 0L) "never" else time.format(Date(store.lastGoodSyncAt))}.\n")
        store.lastError.takeIf { it.isNotBlank() }?.let { out.append("Current problem: $it\n") }
        val p = store.policy
        out.append("Admin's rules: ${if (p.allCalls) "all calls on this phone" else "only calls started from the CRM"}; upload on ${p.networkLabel()}; " +
            "${p.hoursLabel()}; files up to ${p.maxUploadMb} MB; sync every ${p.syncIntervalMinutes} minutes.\n")
        out.append("\nSYNC NOTES\n")
        out.append(store.diagnostics.ifBlank { "No sync has run yet.\n" })
        return out.toString()
    }

    private fun yes(ok: Boolean) = if (ok) "allowed" else "NOT allowed"
}
