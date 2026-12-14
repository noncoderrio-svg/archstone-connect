package com.archstone.callsync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The rules an admin sets in the CRM. The phone follows them; it cannot change them. */
data class Policy(
    val version: Int = 0,
    val scope: String = "crm_only",
    val uploadNetwork: String = "any",
    val maxUploadMb: Int = 60,
    val concurrentUploads: Int = 1,
    val uploadHoursStart: Int? = null,
    val uploadHoursEnd: Int? = null,
    val syncIntervalMinutes: Int = 15,
    val lookbackDays: Int = 7,
    val minAppVersionCode: Int = 0,
    val recordIncoming: Boolean = true,
    val recordOutgoing: Boolean = true,
    /** The admin's screenshot switch (Settings, Security in the CRM). Blocked until the CRM says otherwise. */
    val screenBlock: Boolean = true,
    /** The admin's "Call recording upload" switch. Off: calls still sync, recordings are not uploaded. On until the CRM says otherwise. */
    val recordingsEnabled: Boolean = true,
) {
    val wifiOnly get() = uploadNetwork == "wifi_only"
    val allCalls get() = scope == "all"

    fun allowsRecording(callType: String): Boolean = when (callType) {
        "incoming" -> recordIncoming
        "outgoing" -> recordOutgoing
        else -> false
    }

    /** Upload hours are in India time, the same as the CRM shows them. */
    fun insideUploadHours(nowMs: Long = System.currentTimeMillis()): Boolean {
        val start = uploadHoursStart ?: return true
        val end = uploadHoursEnd ?: return true
        val hour = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata")).apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        return hour in start until end
    }

    fun networkLabel() = if (wifiOnly) "Wi-Fi only" else "Wi-Fi or mobile data"

    fun hoursLabel(): String {
        val start = uploadHoursStart ?: return "any time"
        val end = uploadHoursEnd ?: return "any time"
        return "between $start:00 and $end:00 (India time)"
    }

    companion object {
        fun parse(text: String?): Policy {
            val j = try { JSONObject(text ?: "{}") } catch (e: Exception) { JSONObject() }
            val hours = j.optJSONObject("upload_hours")
            return Policy(
                version = j.optInt("version", 0),
                scope = j.optString("scope", "crm_only").ifBlank { "crm_only" },
                uploadNetwork = j.optString("upload_network", "any").ifBlank { "any" },
                maxUploadMb = j.optInt("max_upload_mb", 60).coerceIn(1, 60),
                concurrentUploads = j.optInt("concurrent_uploads", 1).coerceIn(1, 3),
                uploadHoursStart = hours?.optInt("start", 0),
                uploadHoursEnd = hours?.optInt("end", 24),
                syncIntervalMinutes = j.optInt("sync_interval_minutes", 15).coerceIn(15, 360),
                lookbackDays = j.optInt("lookback_days", 7).coerceIn(1, 30),
                minAppVersionCode = j.optInt("min_app_version_code", 0),
                recordIncoming = j.optBoolean("record_incoming", true),
                recordOutgoing = j.optBoolean("record_outgoing", true),
                screenBlock = j.optBoolean("screen_block", true),
                recordingsEnabled = j.optBoolean("recordings_enabled", true),
            )
        }
    }
}

/**
 * Everything the app remembers. The sign-in token is encrypted with a key that lives in the
 * phone's secure hardware (Android Keystore) and never leaves it. The CRM password is never stored.
 * The upload queue is in QueueDb, not here.
 */
class Store(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("callsync", Context.MODE_PRIVATE)

    private fun str(key: String, default: String = "") = prefs.getString(key, default) ?: default
    private fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()
    private fun long(key: String) = prefs.getLong(key, 0)
    private fun put(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
    private fun int(key: String) = prefs.getInt(key, 0)
    private fun put(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
    private fun bool(key: String) = prefs.getBoolean(key, false)
    private fun put(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    var server: String
        get() = prefs.getString("server", null) ?: BuildConfig.DEFAULT_SERVER
        set(v) = put("server", v.trimEnd('/'))

    /** True once this phone has signed in to the saved CRM address at least once. */
    val signedInBefore: Boolean get() = prefs.contains("server")

    var userName: String get() = str("user_name"); set(v) = put("user_name", v)
    var userId: Long get() = long("user_id"); set(v) = put("user_id", v)

    /** The name the CRM gave this phone, and its id there. */
    var deviceName: String get() = str("device_name"); set(v) = put("device_name", v)
    var deviceId: Long get() = long("device_id"); set(v) = put("device_id", v)

    /** A random id for this installation, so the CRM can tell one phone from another. */
    val deviceKey: String
        get() = prefs.getString("device_key", null) ?: UUID.randomUUID().toString().also { put("device_key", it) }

    /**
     * The first folder the employee chose with the system folder picker. Setting it replaces every chosen folder with this one
     * (the older screens choose one folder); null forgets them all. The newer setup screen keeps several: see manualFolders.
     */
    var folderUri: String?
        get() = manualFolders.firstOrNull()
        set(v) { manualFolders = listOfNotNull(v?.takeIf { it.isNotBlank() }) }

    /** Every folder the employee chose with the system folder picker (for example SIM 1 and SIM 2, or the phone and the SD card). Chosen folders always win over the folder search. */
    var manualFolders: List<String>
        get() {
            val saved = prefs.getString("folder_uris", null)
            if (saved == null) return listOfNotNull(prefs.getString("folder_uri", null)?.takeIf { it.isNotBlank() }) // before several folders
            return saved.split('\n').filter { it.isNotBlank() }
        }
        set(v) {
            val list = v.filter { it.isNotBlank() }.distinct()
            val edit = prefs.edit().putString("folder_uris", list.joinToString("\n"))
            // The first one is also kept where an older app version on this phone looks for it.
            if (list.isEmpty()) edit.remove("folder_uri") else edit.putString("folder_uri", list.first())
            edit.apply()
        }

    // ---------- The folder search (RecordingSetup) ----------
    /** The folder the search found, relative to its storage ("Recordings/Call"), and that storage. Empty when none. */
    var autoFolder: String get() = str("auto_folder"); set(v) = put("auto_folder", v)
    var autoFolderVolume: String get() = str("auto_folder_volume", FolderPaths.INTERNAL); set(v) = put("auto_folder_volume", v)
    /** When the search last ran, and on which phone build and app version: a phone or app update makes it run again. */
    var autoDetectedAt: Long get() = long("auto_detected_at"); set(v) = put("auto_detected_at", v)
    var detectStamp: String get() = str("detect_stamp"); set(v) = put("detect_stamp", v)
    /** The last search's best three, as JSON, so the screen shows them without searching again. */
    var lastDetection: String get() = str("last_detection"); set(v) = put("last_detection", v)
    /** When the folder in use was set (found or chosen). The "no new recordings" warning waits at least 2 days after it. */
    var folderSetAt: Long get() = long("folder_set_at"); set(v) = put("folder_set_at", v)
    /** The daily folder check: when it ran, what it found, and the newest recording it saw. */
    var folderCheckAt: Long get() = long("folder_check_at"); set(v) = put("folder_check_at", v)
    var folderState: String get() = str("folder_state", "NO_FOLDER"); set(v) = put("folder_state", v)
    var folderMessage: String get() = str("folder_message"); set(v) = put("folder_message", v)
    var newestRecordingMs: Long get() = long("newest_recording_ms"); set(v) = put("newest_recording_ms", v)

    // ---------- Dual-SIM selection & On-device private numbers ----------
    /** Which SIM slot is synced: "all" (both SIMs) or a specific 8-char SIM tag so the personal SIM stays private. */
    var selectedSim: String
        get() = str("selected_sim", "all").ifBlank { "all" }
        set(v) = put("selected_sim", v.ifBlank { "all" })

    var seenSims: Set<String>
        get() = prefs.getStringSet("seen_sims", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("seen_sims", v.filter { it.isNotBlank() }.toSet()).apply()

    fun allowsSim(simId: String): Boolean {
        val sel = selectedSim
        return sel == "all" || sel.isBlank() || simId.isBlank() || simId == sel
    }

    /** Numbers kept strictly on the phone that never leave the device. Stored normalized (last 10 digits). */
    var privateNumbers: Set<String>
        get() = prefs.getStringSet("private_numbers", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("private_numbers", v.mapNotNull { normalizeDigits(it).takeIf { d -> d.length >= 7 } }.toSet()).apply()

    fun addPrivateNumber(raw: String): Boolean {
        val norm = normalizeDigits(raw)
        if (norm.length < 7) return false
        privateNumbers = privateNumbers + norm
        return true
    }

    fun isPrivate(rawNumber: String?): Boolean = isPrivateNumber(rawNumber, privateNumbers)

    // ---------- The admin's rules ----------
    var policyJson: String get() = str("policy", "{}"); set(v) = put("policy", v)
    val policy: Policy get() = Policy.parse(policyJson)

    // ---------- The monitoring notice ----------
    /** The notice text from the CRM. Shown at sign-in and always on the dashboard. */
    var notice: String get() = str("notice"); set(v) = put("notice", v)
    /** The exact notice text the employee tapped "I understand" on. A changed notice is shown again. */
    var noticeAckText: String get() = str("notice_ack_text"); set(v) = put("notice_ack_text", v)
    /** True until one heartbeat has told the CRM about the tap. */
    var noticeAckPending: Boolean get() = bool("notice_ack_pending"); set(v) = put("notice_ack_pending", v)
    val noticeAcknowledged: Boolean get() = notice.isNotBlank() && notice == noticeAckText

    /** True from a new sign-in until the employee taps "I understand". Nothing is sent while it is true. */
    var noticeGate: Boolean get() = bool("notice_gate"); set(v) = put("notice_gate", v)

    /** The notice text the person has already been sent a notification about, so each new notice is announced once. */
    var noticeToldText: String get() = str("notice_told_text"); set(v) = put("notice_told_text", v)

    fun acknowledgeNotice() {
        noticeAckText = notice
        noticeAckPending = true
    }

    // ---------- Call list ----------
    /** Start time of the newest call the CRM has accepted. Moves forward only after the CRM accepts a batch. */
    var callCursorMs: Long
        get() = if (prefs.contains("call_cursor_ms")) long("call_cursor_ms") else long("last_call_sync") // version 1 kept its last sync time here
        set(v) = put("call_cursor_ms", v)
    /** Calls on the phone that the CRM has not accepted yet. */
    var pendingCalls: Int get() = int("pending_calls"); set(v) = put("pending_calls", v)
    var lastCallSyncMs: Long get() = long("last_call_sync_ms"); set(v) = put("last_call_sync_ms", v)
    var lastRecordingSyncMs: Long get() = long("last_recording_sync_ms"); set(v) = put("last_recording_sync_ms", v)

    // ---------- What the last sync saw ----------
    var lastSyncAt: Long get() = long("last_sync_at"); set(v) = put("last_sync_at", v)
    /** The last time every step of a sync finished without a fault. */
    var lastGoodSyncAt: Long get() = long("last_good_sync_at"); set(v) = put("last_good_sync_at", v)
    /** The last time the CRM answered this phone. */
    var lastContactAt: Long get() = long("last_contact_at"); set(v) = put("last_contact_at", v)
    var lastError: String get() = str("last_error"); set(v) = put("last_error", v)
    /** True when the last pass could not reach the CRM, so the next one is "the internet came back". */
    var lastPassOffline: Boolean get() = bool("last_pass_offline"); set(v) = put("last_pass_offline", v)
    /** Plain notes from the last sync, shown on the Diagnostics screen. */
    var diagnostics: String get() = str("diagnostics"); set(v) = put("diagnostics", v)

    /** Where recordings were last found: mediastore, folder or none. */
    var recordingSource: String get() = str("recording_source", "none"); set(v) = put("recording_source", v)
    var recordingFolder: String get() = str("recording_folder"); set(v) = put("recording_folder", v)
    /** Answered calls and readable recordings seen in the look-back window, for the honest "none found" warning. */
    var answeredSeen: Int get() = int("answered_seen"); set(v) = put("answered_seen", v)
    var recordingsSeen: Int get() = int("recordings_seen"); set(v) = put("recordings_seen", v)

    // ---------- What the CRM last told us (the dashboard shows these, not the phone's own count) ----------
    var callsToday: Int get() = int("calls_today"); set(v) = put("calls_today", v)
    var recordingsToday: Int get() = int("recordings_today"); set(v) = put("recordings_today", v)
    var todayAsOf: Long get() = long("today_as_of"); set(v) = put("today_as_of", v)
    var compatStatus: String get() = str("compat_status", "unknown"); set(v) = put("compat_status", v)
    var updateRequired: Boolean get() = bool("update_required"); set(v) = put("update_required", v)
    var latestVersionName: String get() = str("latest_version_name"); set(v) = put("latest_version_name", v)
    var latestVersionCode: Int get() = int("latest_version_code"); set(v) = put("latest_version_code", v)

    // ---------- Set-up test ----------
    /** The last compatibility report, with the CRM's verdict, as JSON. */
    var lastReport: String get() = str("last_report"); set(v) = put("last_report", v)
    /** The employee ticked "I switched on auto-record". The app cannot read that setting itself. */
    var autoRecordConfirmed: Boolean get() = bool("auto_record_confirmed"); set(v) = put("auto_record_confirmed", v)
    /** Where the wizard is, so it survives the trip to the Phone app and back. */
    var wizardState: String get() = str("wizard_state"); set(v) = put("wizard_state", v)

    // ---------- Small yes/no memories (for example: "this permission was allowed before") ----------
    fun flag(name: String) = bool("flag_$name")
    fun setFlag(name: String, value: Boolean) { if (flag(name) != value) put("flag_$name", value) }

    // ---------- "Look again" after a call whose recording was not there yet ----------
    var followUpCallMs: Long get() = long("follow_up_call_ms"); set(v) = put("follow_up_call_ms", v)
    var followUpCount: Int get() = int("follow_up_count"); set(v) = put("follow_up_count", v)
    /** How many failed uploads the person has already been told about. */
    var notifiedFailed: Int get() = int("notified_failed"); set(v) = put("notified_failed", v)
    /** When the after-call watch last asked for a sync, so a burst of changes makes one sync, not many. */
    var lastWatchMs: Long get() = long("last_watch_ms"); set(v) = put("last_watch_ms", v)

    /** Version 1 kept handled files in a set here. They move to the queue once, so nothing is checked twice. */
    fun takeVersion1Done(): Set<String> {
        val done = prefs.getStringSet("done", null) ?: return emptySet()
        prefs.edit().remove("done").remove("failures").remove("waiting").remove("uploaded").remove("wifi_only").apply()
        return done.toSet()
    }

    // ---------- The sign-in token, encrypted ----------
    var token: String?
        get() {
            val stored = prefs.getString("token", null) ?: return null
            return try {
                val bytes = Base64.decode(stored, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
                String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
            } catch (e: Exception) {
                null // The key was reset, for example after a restore. The employee signs in again.
            }
        }
        set(value) {
            if (value == null) { prefs.edit().remove("token").apply(); return }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            put("token", Base64.encodeToString(sealed, Base64.NO_WRAP))
        }

    val signedIn: Boolean get() = prefs.contains("token")

    /** How many syncs in a row found a saved sign-in that could not be read back. */
    var tokenMisses: Int get() = int("token_misses"); set(v) { if (int("token_misses") != v) put("token_misses", v) }

    /** Forgets the sign-in. The phone's id, the CRM address, the chosen folder and the upload queue stay. */
    fun signOut() {
        prefs.edit()
            .remove("token").remove("user_name").remove("user_id").remove("device_name").remove("device_id")
            .remove("notice_ack_text").remove("notice_ack_pending").remove("notice_gate").remove("notice_told_text").remove("token_misses")
            .remove("calls_today").remove("recordings_today").remove("today_as_of")
            .remove("wizard_state").remove("pending_calls")
            .apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ALIAS = "callsync_token"

        /** Canonical digit form for on-device private number matching (keeps last 10 digits for Indian/mobile numbers). */
        fun normalizeDigits(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val digits = raw.filter { it.isDigit() }
            if (digits.length < 7) return ""
            return if (digits.length > 10) digits.takeLast(10) else digits
        }

        fun isPrivateNumber(raw: String?, privateSet: Set<String>): Boolean {
            if (privateSet.isEmpty() || raw.isNullOrBlank()) return false
            val norm = normalizeDigits(raw)
            return norm.isNotBlank() && privateSet.contains(norm)
        }
    }
}
