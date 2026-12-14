package com.archstone.connect.perm

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/*
 * LEGACY (phase 1). The screens now read [PermissionRegistry] (PermissionRegistry.kt), where features plug in their
 * own lines. PermKey / PermItem / PermissionCatalog / PermissionChecker stay only because LogicTest still checks the
 * phase-1 list; PermissionCatalog's permission constants are still used by the core items. Remove with that test.
 */
enum class PermKey { Notifications, Calls, Microphone, Location, Battery }

/**
 * One line on the "Allow Archstone to work fully" screen. [permissions] are the Android runtime permissions asked for
 * this line (empty for the battery exemption, which is a system screen, and for notifications before Android 13).
 * [anyOf] = granted when at least one is allowed (precise or approximate location).
 */
data class PermItem(
    val key: PermKey,
    val title: String,
    val why: String,
    val permissions: List<String>,
    val anyOf: Boolean = false,
)

/** The list the owner asked for (native contract "Permissions at login"), built for this phone's Android version. */
object PermissionCatalog {
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val READ_CALL_LOG = "android.permission.READ_CALL_LOG"
    const val READ_MEDIA_AUDIO = "android.permission.READ_MEDIA_AUDIO"
    const val READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
    const val RECORD_AUDIO = "android.permission.RECORD_AUDIO"
    const val FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"

    /** Call sync's own choice of permission for the dialer's recording files (callsync Finder.audioPermission()). */
    fun recordingsPermission(sdk: Int) = if (sdk >= 33) READ_MEDIA_AUDIO else READ_EXTERNAL_STORAGE

    fun items(sdk: Int): List<PermItem> = buildList {
        add(PermItem(PermKey.Notifications, "Notifications", "New leads, follow-up reminders and messages.",
            if (sdk >= 33) listOf(POST_NOTIFICATIONS) else emptyList()))
        // Call sync needs Android 8 or later (minSdk 26 here, so always). It reads the call list and the dialer's own
        // recording files; it never records and never uses the microphone.
        if (sdk >= 26) add(PermItem(PermKey.Calls, "Phone & call log",
            "Your calls with customers are saved to the right lead. If your phone's own recorder is on, those recordings are uploaded too. The app itself never records.",
            listOf(READ_CALL_LOG, recordingsPermission(sdk))))
        add(PermItem(PermKey.Microphone, "Microphone",
            "Ask the AI assistant by voice and say 'Hey CRM'. Only used when you tap the mic or turn on Hey CRM.",
            listOf(RECORD_AUDIO)))
        add(PermItem(PermKey.Location, "Location", "Site-visit check-in.", listOf(FINE_LOCATION, COARSE_LOCATION), anyOf = true))
        add(PermItem(PermKey.Battery, "Battery", "So reminders and call sync keep working.", emptyList()))
    }
}

/** Reads and opens permissions on the phone. */
class PermissionChecker(private val context: Context) {
    private fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun granted(item: PermItem): Boolean = when (item.key) {
        PermKey.Notifications -> NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            item.permissions.all(::has)
        PermKey.Battery -> context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
        else -> if (item.anyOf) item.permissions.any(::has) else item.permissions.all(::has)
    }

    /** The permissions still to ask for this line (all of them, so "precise" is offered with "approximate"). */
    fun toAsk(item: PermItem): List<String> = if (granted(item)) emptyList() else item.permissions.filterNot(::has)

    /** The system's "Allow Archstone to run in the background" question. */
    fun batteryRequest(): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    /** Where a refused permission can be switched on by hand. */
    fun settingsFor(item: PermItem): Intent = when (item.key) {
        PermKey.Battery -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        PermKey.Notifications -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
