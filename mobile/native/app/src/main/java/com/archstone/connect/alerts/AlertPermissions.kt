package com.archstone.connect.alerts

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** The phone settings strong alerts need, in the order they are asked. */
enum class AlertPermKey { ExactAlarm, FullScreen, DoNotDisturb, Battery, Autostart, AlarmVolume }

/**
 * One line for the login onboarding and the App permissions / Alerts screens. None of these is a runtime permission
 * prompt: each opens a system settings page (or, for the alarm volume, raises it to a safe level on a tap).
 * [optional] lines are offered, never pushed.
 */
data class AlertPermItem(
    val key: AlertPermKey,
    val title: String,
    val why: String,
    val optional: Boolean = false,
    /** The button that fixes it. */
    val action: String = "Allow",
)

object AlertPermissionCatalog {
    /** Brands whose phones stop apps in the background unless "Autostart" is switched on by hand. */
    private val AUTOSTART_BRANDS = setOf("xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "iqoo", "huawei", "honor", "asus", "letv", "tecno", "infinix")

    fun needsAutostart(manufacturer: String) = manufacturer.trim().lowercase() in AUTOSTART_BRANDS

    /** Exported for the login onboarding ("Allow Archstone to work fully") and the App permissions screen. */
    fun items(sdk: Int = Build.VERSION.SDK_INT, manufacturer: String = Build.MANUFACTURER ?: ""): List<AlertPermItem> = buildList {
        // Android 12 asks for exact alarms in settings; 13+ grants USE_EXACT_ALARM at install (this app is sideloaded),
        // so the line simply shows as allowed there.
        if (sdk >= 31) add(AlertPermItem(AlertPermKey.ExactAlarm, "Exact reminder alarms",
            "Follow-up reminders ring at the right minute, not a few minutes late."))
        add(AlertPermItem(AlertPermKey.FullScreen, "Full-screen alerts",
            "A new lead rings like an incoming call, even on the lock screen."))
        add(AlertPermItem(AlertPermKey.DoNotDisturb, "Ring on Do Not Disturb",
            "Ring even on silent or Do Not Disturb for urgent leads. You can leave this off.", optional = true))
        add(AlertPermItem(AlertPermKey.Battery, "Battery", "So reminders and call sync keep working."))
        if (needsAutostart(manufacturer)) add(AlertPermItem(AlertPermKey.Autostart, "Autostart",
            autostartHow(manufacturer), action = "Open"))
        add(AlertPermItem(AlertPermKey.AlarmVolume, "Alarm volume",
            "Lead alerts and reminders ring at your alarm volume.", action = "Raise"))
    }

    /** One plain line per brand on where the switch is. */
    fun autostartHow(manufacturer: String): String = when (manufacturer.trim().lowercase()) {
        "xiaomi", "redmi", "poco" -> "Security app → Permissions → Autostart → switch on Archstone Connect."
        "oppo", "realme", "oneplus" -> "Settings → Apps → Archstone Connect → Battery → allow background and auto launch."
        "vivo", "iqoo" -> "i Manager → App manager → Autostart → switch on Archstone Connect."
        "huawei", "honor" -> "Settings → Battery → App launch → Archstone Connect → Manage manually, all on."
        else -> "Allow Archstone Connect to start in the background (Autostart) in your phone's settings."
    }
}

/** Reads and fixes the [AlertPermItem]s on this phone. */
class AlertPermissionChecker(private val context: Context) {
    private val pkg = context.packageName

    fun granted(item: AlertPermItem): Boolean = granted(item.key)

    fun granted(key: AlertPermKey): Boolean = when (key) {
        AlertPermKey.ExactAlarm -> AlertNotifier.canExact(context)
        AlertPermKey.FullScreen -> AlertNotifier.canUseFullScreen(context)
        AlertPermKey.DoNotDisturb -> AlertChannels.dndGranted(context)
        AlertPermKey.Battery -> context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(pkg) == true
        AlertPermKey.Autostart -> AlertSettingsStore(context).autostartConfirmed
        AlertPermKey.AlarmVolume -> alarmVolume().let { (v, _) -> v > 0 }
    }

    /** (current, max) of the alarm stream. */
    fun alarmVolume(): Pair<Int, Int> {
        val audio = context.getSystemService(AudioManager::class.java) ?: return 1 to 1
        return audio.getStreamVolume(AudioManager.STREAM_ALARM) to audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    }

    /** Raises the alarm volume to a safe level (about 60 %) when it is lower — only when the person taps the button. */
    fun raiseAlarmVolume(): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        val (now, max) = alarmVolume()
        val safe = safeVolume(max)
        if (now >= safe) return true
        return runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, safe, AudioManager.FLAG_SHOW_UI); true }.getOrDefault(false)
    }

    /** The settings page that fixes [key], or null when the fix is not a page (alarm volume). */
    fun settingsIntent(key: AlertPermKey): Intent? = when (key) {
        AlertPermKey.ExactAlarm -> if (Build.VERSION.SDK_INT >= 31)
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg")) else null
        AlertPermKey.FullScreen -> if (Build.VERSION.SDK_INT >= 34)
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$pkg")) else appNotificationSettings()
        AlertPermKey.DoNotDisturb -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        AlertPermKey.Battery -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))
        AlertPermKey.Autostart -> autostartIntent()
        AlertPermKey.AlarmVolume -> null
    }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** When a settings page can't be opened on this phone: the app's own details page. */
    fun fallbackIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun appNotificationSettings() = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)

    private fun autostartIntent(): Intent {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"),
        )
        val pm = context.packageManager
        for (c in candidates) {
            val i = Intent().setComponent(c)
            if (runCatching { pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) != null }.getOrDefault(false)) return i
        }
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
    }

    companion object {
        fun safeVolume(max: Int): Int = ((max * 0.6f) + 0.5f).toInt().coerceIn(1, maxOf(1, max))
    }
}

/** Status of one line, for the screens. */
data class AlertPermStatus(val item: AlertPermItem, val ok: Boolean, val detail: String? = null)

fun AlertPermissionChecker.statuses(items: List<AlertPermItem> = AlertPermissionCatalog.items()): List<AlertPermStatus> = items.map { item ->
    val ok = granted(item)
    val detail = when {
        item.key == AlertPermKey.AlarmVolume -> alarmVolume().let { (v, m) -> if (v == 0) "Alarm volume is off — alerts would be silent." else "Alarm volume $v of $m." }
        item.key == AlertPermKey.ExactAlarm && !ok -> "Reminders may ring a few minutes late."
        item.key == AlertPermKey.FullScreen && !ok -> "Alerts show as a banner only."
        else -> null
    }
    AlertPermStatus(item, ok, detail)
}
