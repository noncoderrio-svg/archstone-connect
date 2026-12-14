package com.archstone.connect.perm

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.archstone.connect.data.Session

/**
 * Who is asking, on which phone: the facts a [PermissionItem] uses to decide whether it belongs on this person's
 * "Allow Archstone to work fully" list. [role] is null before anyone is signed in (the device list only).
 */
data class PermContext(
    val sdk: Int,
    val role: String? = null,
    val features: (String) -> Boolean = { true },
    val can: (String) -> Boolean = { true },
) {
    /** Call sync and call recordings are for employees only: admins are never tracked (phase-2 contract A.3). */
    val isEmployee: Boolean get() = role != null && role !in NOT_TRACKED_ROLES

    companion object {
        /** Roles that call sync never covers. Kept here so the list, the app gating and the tests agree. */
        val NOT_TRACKED_ROLES = setOf("admin", "super_admin", "owner")

        fun of(session: Session, sdk: Int) = PermContext(sdk, session.user.role, session::on, session::can)
    }
}

/** How an item is switched on when "Allow all" runs. */
sealed interface PermRequest {
    /** Android's own runtime prompt for these permissions (one dialog per group). */
    data class Runtime(val permissions: List<String>) : PermRequest

    /** A system screen the person answers there (battery exemption, exact alarms, full-screen alerts, a folder picker). */
    data class Screen(val intent: (Context) -> Intent) : PermRequest

    /** Nothing to ask (already implied, or guidance only). */
    data object None : PermRequest
}

/**
 * One line on the permission onboarding and the App permissions screen. Features plug their own lines in through
 * [PermissionRegistry.register] (call recordings, strong alerts, voice), so the screens never need editing.
 *
 * - [id] stable and unique ("notifications", "recordings.folder", "alerts.exact_alarm" ...). Registering the same id
 *   again replaces the earlier item.
 * - [order] sorts the list (core items use 10, 20, 30 ...; put yours between them).
 * - [appliesTo] hides the item when it doesn't fit the person or the phone (role, feature, Android version).
 * - [isGranted] reads the current state; [request] is what "Allow all" runs; [settings] opens the place to fix it by
 *   hand when refused.
 * - [optional] items are shown and asked, but a refusal is shown as "Optional" rather than a warning.
 */
interface PermissionItem {
    val id: String
    val title: String
    val why: String
    val icon: ImageVector
    val order: Int
    val optional: Boolean get() = false
    fun appliesTo(ctx: PermContext): Boolean = true
    fun isGranted(context: Context): Boolean
    fun request(context: Context): PermRequest
    fun settings(context: Context): Intent = appDetails(context)

    companion object {
        fun appDetails(context: Context): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun has(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * The simplest kind of item: a group of Android runtime permissions. [anyOf] = allowed when at least one is (precise
 * or approximate location). [permissionsFor] may depend on the Android version.
 */
open class RuntimePermissionItem(
    override val id: String,
    override val title: String,
    override val why: String,
    override val icon: ImageVector,
    override val order: Int,
    private val permissionsFor: (Int) -> List<String>,
    private val anyOf: Boolean = false,
    override val optional: Boolean = false,
    private val applies: (PermContext) -> Boolean = { true },
    private val sdk: () -> Int = { android.os.Build.VERSION.SDK_INT },
) : PermissionItem {
    fun permissions(sdkInt: Int = sdk()) = permissionsFor(sdkInt)
    override fun appliesTo(ctx: PermContext) = applies(ctx)
    override fun isGranted(context: Context): Boolean {
        val p = permissions()
        if (p.isEmpty()) return true
        return if (anyOf) p.any { PermissionItem.has(context, it) } else p.all { PermissionItem.has(context, it) }
    }
    override fun request(context: Context): PermRequest =
        permissions().filterNot { PermissionItem.has(context, it) }.let { if (it.isEmpty()) PermRequest.None else PermRequest.Runtime(it) }
}

/** The items 2.0 ships with (native contract "Permissions at login"). */
object CorePermissions {
    val Notifications: PermissionItem = object : RuntimePermissionItem(
        "notifications", "Notifications", "New leads, follow-up reminders and messages.", Icons.Outlined.Notifications, 10,
        { sdk -> if (sdk >= 33) listOf(PermissionCatalog.POST_NOTIFICATIONS) else emptyList() },
    ) {
        override fun isGranted(context: Context) = NotificationManagerCompat.from(context).areNotificationsEnabled() && super.isGranted(context)
        override fun settings(context: Context): Intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Call sync reads the call list and the dialer's own recording files; it never records and never uses the mic.
     * Employees only once someone is signed in (admins are never tracked); shown on the device list before sign-in.
     */
    val Calls: PermissionItem = RuntimePermissionItem(
        "calls", "Phone & call log",
        "Your calls with customers are saved to the right lead. If your phone's own recorder is on, those recordings are uploaded too. The app itself never records.",
        Icons.Outlined.Call, 20,
        { sdk -> listOf(PermissionCatalog.READ_CALL_LOG, PermissionCatalog.recordingsPermission(sdk)) },
        applies = { ctx -> ctx.role == null || (ctx.isEmployee && ctx.features("calls")) },
    )

    val Microphone: PermissionItem = RuntimePermissionItem(
        "microphone", "Microphone",
        "Ask the AI assistant by voice and say 'Hey CRM'. Only used when you tap the mic or turn on Hey CRM.",
        Icons.Outlined.Mic, 30, { listOf(PermissionCatalog.RECORD_AUDIO) },
        applies = { ctx -> ctx.role == null || (ctx.features("ai") && ctx.can("ai.use")) },
    )

    val Location: PermissionItem = RuntimePermissionItem(
        "location", "Location", "Site-visit check-in.", Icons.Outlined.LocationOn, 40,
        { listOf(PermissionCatalog.FINE_LOCATION, PermissionCatalog.COARSE_LOCATION) }, anyOf = true,
        applies = { ctx -> ctx.role == null || ctx.features("visits") },
    )

    val Battery: PermissionItem = object : PermissionItem {
        override val id = "battery"
        override val title = "Battery"
        override val why = "So reminders and call sync keep working."
        override val icon = Icons.Outlined.BatteryChargingFull
        override val order = 90
        override fun isGranted(context: Context) =
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
        override fun request(context: Context): PermRequest = PermRequest.Screen { c ->
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${c.packageName}"))
        }
        override fun settings(context: Context): Intent =
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    val ALL: List<PermissionItem> = listOf(Notifications, Calls, Microphone, Location, Battery)
}

/**
 * The one list every permission screen reads. Core items are always there; features add theirs at app start
 * (Application.onCreate) with [register]. Thread-safe; [items] returns a sorted snapshot for this person and phone.
 */
object PermissionRegistry {
    private val extra = LinkedHashMap<String, PermissionItem>()

    @Synchronized fun register(item: PermissionItem) { extra[item.id] = item }
    @Synchronized fun registerAll(items: Iterable<PermissionItem>) = items.forEach(::register)
    @Synchronized fun unregister(id: String) { extra.remove(id) }

    /** For tests: back to the core list only. */
    @Synchronized fun reset() = extra.clear()

    @Synchronized fun all(): List<PermissionItem> {
        val byId = LinkedHashMap<String, PermissionItem>()
        CorePermissions.ALL.forEach { byId[it.id] = it }
        extra.values.forEach { byId[it.id] = it } // a feature may replace a core line by using its id
        return byId.values.sortedWith(compareBy({ it.order }, { it.id }))
    }

    fun items(ctx: PermContext): List<PermissionItem> = all().filter { it.appliesTo(ctx) }
}
