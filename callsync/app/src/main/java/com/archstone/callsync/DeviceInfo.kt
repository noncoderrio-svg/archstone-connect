package com.archstone.callsync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Facts about this phone that the CRM's phone list shows: maker, model, Android version, the Phone app in use,
 * battery, network, free storage and which permissions are allowed.
 * Never read: location, contacts, messages, the microphone, the phone's own number, IMEI or SIM serial.
 */
class DeviceInfo(private val context: Context) {
    private val store = Store(context)
    private val finder = Finder(context)

    val manufacturer: String get() = Build.MANUFACTURER ?: ""
    val model: String get() = Build.MODEL ?: ""
    val brand: String get() = Build.BRAND ?: ""
    val androidVersion: String get() = Build.VERSION.RELEASE ?: ""
    val sdkInt: Int get() = Build.VERSION.SDK_INT
    val name: String get() = "$manufacturer $model".trim()

    /** An id Android gives this app on this phone. It stays the same after a reinstall, so the CRM knows it is the same phone. */
    @SuppressLint("HardwareIds")
    fun androidId(): String = try {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)?.take(64) ?: ""
    } catch (e: Exception) {
        ""
    }

    /** The Phone app that makes and receives calls on this phone. Android tells any app this; no permission is needed. */
    fun dialerPackage(): String = try {
        (context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage ?: ""
    } catch (e: Exception) {
        ""
    }

    fun dialerLabel(): String {
        val pkg = dialerPackage()
        if (pkg.isBlank()) return ""
        return try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().take(80)
        } catch (e: Exception) {
            ""
        }
    }

    fun batteryPercent(): Int? {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (level in 0..100) level else null
    }

    fun charging(): Boolean = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)?.isCharging == true

    /** wifi, mobile or none. "wifi" here means any connection that is not charged by the megabyte. */
    fun network(): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return "none") ?: return "none"
            when {
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "wifi"
                else -> "mobile"
            }
        } catch (e: Exception) {
            "none"
        }
    }

    /** True when Android counts the current connection as paid-by-use (mobile data or a metered hotspot). */
    fun metered(): Boolean = try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (e: Exception) {
        true
    }

    fun freeStorageMb(): Int? = try {
        (StatFs(context.filesDir.absolutePath).availableBytes / (1024 * 1024)).toInt()
    } catch (e: Exception) {
        null
    }

    fun canReadCalls() = finder.canReadCalls()
    fun canReadAudio() = finder.canReadAudio()
    fun canReadFolder() = finder.canReadAnyFolder(store.manualFolders)

    /** Where recordings were last found, and the folders in use with how they were set (auto or manual) and the newest file's time. Path text only. */
    fun folderReport(): String {
        val inUse = try { RecordingSetup(context).reportText() } catch (e: Exception) { "" }
        return listOf(store.recordingFolder, inUse.takeIf { it.isNotBlank() }?.let { "in use: $it" }).filter { !it.isNullOrBlank() }.joinToString(" | ")
    }

    /** The folders in use as the server's structured `folders` report (web Calls > Phones), or null when none is set. */
    fun folders(): org.json.JSONObject? = try {
        RecordingSetup(context).plan().report(store.newestRecordingMs)?.toJson()
    } catch (e: Exception) {
        null
    }

    fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun batteryUnrestricted(): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)

    fun permissions(): JSONObject = JSONObject()
        .put("call_log", canReadCalls())
        .put("audio", canReadAudio())
        .put("notifications", notificationsAllowed())
        .put("battery_unrestricted", batteryUnrestricted())
        .put("folder", canReadFolder())

    /** The health report sent at the start of every sync. See the list at the top of this class for what is never sent. */
    fun heartbeat(trigger: String, queue: QueueDb): JSONObject {
        val body = JSONObject()
            .put("v", 2)
            .put("trigger", trigger)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("app_version_code", BuildConfig.VERSION_CODE)
            .put("android_version", androidVersion.take(20))
            .put("sdk_int", sdkInt)
            .put("charging", charging())
            .put("network", network())
            .put("dialer_package", dialerPackage().take(120))
            .put("dialer_label", dialerLabel())
            .put("permissions", permissions())
            .put("recording_source", store.recordingSource.takeIf { it in listOf("mediastore", "folder", "none") } ?: "none")
            .put("recording_folder", folderReport().take(200))
            .put("queue", JSONObject().put("calls", store.pendingCalls).put("pending", queue.pendingCount()).put("failed", queue.failedCount()))
            .put("last_error", store.lastError.take(200))
            .put("last_call_sync_ms", store.lastCallSyncMs)
            .put("last_recording_sync_ms", store.lastRecordingSyncMs)
        batteryPercent()?.let { body.put("battery_percent", it) }
        freeStorageMb()?.let { body.put("free_storage_mb", it) }
        val failures = org.json.JSONArray()
        for (f in queue.troubled(20)) {
            val item = JSONObject().put("filename", f.name.take(200)).put("error", f.lastError.take(200)).put("attempts", f.attempts)
            if (f.sha256 != null && f.sha256.length == 64) item.put("sha256", f.sha256)
            if (f.callStartedMs > 0) item.put("call_started_ms", f.callStartedMs)
            failures.put(item)
        }
        body.put("failures", failures)
        // Which folders, found or chosen, and the newest file's time: the admin's view and its 2-day "recorder off?" warning.
        folders()?.let { body.put("folders", it) }
        body.put("selected_sim", store.selectedSim)
        body.put("sim_slots", org.json.JSONArray(store.seenSims.toList()))
        body.put("private_numbers_count", store.privateNumbers.size)
        if (store.noticeAckPending) body.put("notice_ack", true)
        return body
    }
}
