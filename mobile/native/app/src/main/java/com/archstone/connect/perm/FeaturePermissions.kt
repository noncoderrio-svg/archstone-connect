package com.archstone.connect.perm

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.DoNotDisturbOn
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.ui.graphics.vector.ImageVector
import com.archstone.connect.alerts.AlertPermItem
import com.archstone.connect.alerts.AlertPermKey
import com.archstone.connect.alerts.AlertPermissionCatalog
import com.archstone.connect.alerts.AlertPermissionChecker

/**
 * The lines the phase-2/3 features add to "Allow Archstone to work fully" and App permissions, through
 * [PermissionRegistry]. Registered once at app start (ArchstoneApplication.onCreate).
 *
 * - Strong alerts (alerts/): exact alarms, full-screen alerts, Do Not Disturb (optional), Autostart guidance on the
 *   brands that need it (optional, the phone can't report it), alarm volume. Battery is the core line already.
 * - Call recordings: the runtime part (call log + audio files) is the core "Phone & call log" line; the folder,
 *   autostart and recorder steps are the employee-only RecordingsOnboardingSection shown under the list.
 * - Voice: the core Microphone line, worded as the owner approved (voice/VoicePermissions.onboarding).
 */
object FeaturePermissions {
    fun register(sdk: Int = Build.VERSION.SDK_INT, manufacturer: String = Build.MANUFACTURER ?: "") {
        PermissionRegistry.registerAll(alertItems(sdk, manufacturer))
    }

    fun alertItems(sdk: Int, manufacturer: String): List<PermissionItem> =
        AlertPermissionCatalog.items(sdk, manufacturer)
            .filter { it.key != AlertPermKey.Battery } // the core Battery line already asks this
            .map { AlertLine(it) }

    private class AlertLine(private val item: AlertPermItem) : PermissionItem {
        override val id = "alerts." + item.key.name.lowercase()
        override val title = item.title
        override val why = item.why
        override val icon: ImageVector = when (item.key) {
            AlertPermKey.ExactAlarm -> Icons.Outlined.Alarm
            AlertPermKey.FullScreen -> Icons.Outlined.NotificationsActive
            AlertPermKey.DoNotDisturb -> Icons.Outlined.DoNotDisturbOn
            AlertPermKey.Autostart -> Icons.Outlined.RestartAlt
            AlertPermKey.AlarmVolume -> Icons.AutoMirrored.Outlined.VolumeUp
            AlertPermKey.Battery -> Icons.Outlined.Alarm
        }
        override val order = when (item.key) {
            AlertPermKey.ExactAlarm -> 50
            AlertPermKey.FullScreen -> 52
            AlertPermKey.DoNotDisturb -> 54
            AlertPermKey.Battery -> 90
            AlertPermKey.Autostart -> 92
            AlertPermKey.AlarmVolume -> 94
        }
        // Autostart can't be read by an app, and the alarm volume is only raised on a tap in Alerts: never pushed.
        override val optional = item.optional || item.key == AlertPermKey.Autostart

        override fun isGranted(context: Context) = AlertPermissionChecker(context).granted(item)

        override fun request(context: Context): PermRequest = when (item.key) {
            // Guidance and the volume are never "asked": the row opens the place to change them.
            AlertPermKey.Autostart, AlertPermKey.AlarmVolume -> PermRequest.None
            else -> AlertPermissionChecker(context).settingsIntent(item.key)?.let { i -> PermRequest.Screen { i } } ?: PermRequest.None
        }

        override fun settings(context: Context): Intent {
            val checker = AlertPermissionChecker(context)
            return when (item.key) {
                AlertPermKey.AlarmVolume -> Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                else -> checker.settingsIntent(item.key) ?: checker.fallbackIntent()
            }
        }
    }
}
