package com.archstone.connect.ui.recordings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.archstone.callsync.Brand
import com.archstone.callsync.SelfCheck
import com.archstone.callsync.Store

/** How a recording permission line is switched on. */
enum class RecPermKind {
    /** Android runtime permissions (a system prompt). */
    RUNTIME,
    /** The "ignore battery optimisation" system question. */
    BATTERY,
    /** The maker's Autostart page (Xiaomi, Oppo/Realme/OnePlus, Vivo). The phone does not let apps read it. */
    AUTOSTART,
    /** The recordings folder: found by the app, or chosen in the Call recordings screen. */
    FOLDER,
}

/**
 * One line of the employee-only "Call sync and recordings" step in the permission onboarding and the App permissions
 * screen. [permissions] are asked together (empty for the non-runtime kinds and for notifications before Android 13).
 */
data class RecordingPermItem(
    val id: String,
    val title: String,
    val why: String,
    val kind: RecPermKind,
    val permissions: List<String> = emptyList(),
)

/** The recording permission list (phase-2 contract A.2 / A2), built for this phone. Admins get an empty list. */
object RecordingPermissions {
    const val READ_CALL_LOG = "android.permission.READ_CALL_LOG"
    const val READ_PHONE_STATE = "android.permission.READ_PHONE_STATE"
    const val READ_CONTACTS = "android.permission.READ_CONTACTS"
    const val READ_MEDIA_AUDIO = "android.permission.READ_MEDIA_AUDIO"
    const val READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    /** Never asked: the app does not need "All files access" (contract A2). */
    const val MANAGE_EXTERNAL_STORAGE = "android.permission.MANAGE_EXTERNAL_STORAGE"

    fun audioPermission(sdk: Int) = if (sdk >= 33) READ_MEDIA_AUDIO else READ_EXTERNAL_STORAGE

    /**
     * declared: the permissions the app's manifest asks for. Phone state and contacts are listed only when declared
     * (call sync itself needs neither; they help with dual-SIM and contact-named files).
     */
    fun items(sdk: Int, brand: Brand, declared: Set<String>): List<RecordingPermItem> = buildList {
        add(RecordingPermItem("call_log", "Call logs",
            "Your calls with customers are saved to the right lead. Calls are never recorded by this app.",
            RecPermKind.RUNTIME, listOf(READ_CALL_LOG)))
        if (READ_PHONE_STATE in declared) add(RecordingPermItem("phone_state", "Phone state",
            "Tells which SIM a call used, for phones with two SIMs.", RecPermKind.RUNTIME, listOf(READ_PHONE_STATE)))
        if (READ_CONTACTS in declared) add(RecordingPermItem("contacts", "Contacts",
            "Helps pair recordings that your phone names after a contact.", RecPermKind.RUNTIME, listOf(READ_CONTACTS)))
        add(RecordingPermItem("audio", if (sdk >= 33) "Music and audio" else "Storage",
            "Finds the recordings your phone's own call recorder saves, to upload them to the right lead.",
            RecPermKind.RUNTIME, listOf(audioPermission(sdk))))
        add(RecordingPermItem("notifications", "Notifications",
            "Tells you when call sync stops or the recorder saves nothing.",
            RecPermKind.RUNTIME, if (sdk >= 33) listOf(POST_NOTIFICATIONS) else emptyList()))
        add(RecordingPermItem("battery", "Battery optimisation off",
            "So call sync keeps running in the background.", RecPermKind.BATTERY))
        if (SelfCheck.autostartIntents(brand).isNotEmpty()) add(RecordingPermItem("autostart", "Autostart",
            "On ${brand.label} phones, allow Autostart so call sync starts again after a restart.", RecPermKind.AUTOSTART))
        add(RecordingPermItem("folder", "Recordings folder",
            "Found automatically, or choose it yourself. Only that folder is read.", RecPermKind.FOLDER))
    }

    /** The list for the signed-in person: empty for admins and whenever the server says call sync does not apply. */
    fun forUser(role: String?, flag: CallSyncFlag?, sdk: Int, brand: Brand, declared: Set<String>): List<RecordingPermItem> =
        if (RecordingsGate.visible(role, flag)) items(sdk, brand, declared) else emptyList()

    /** The same, for this phone. */
    fun forUser(context: Context, role: String?, flag: CallSyncFlag?): List<RecordingPermItem> =
        forUser(role, flag, Build.VERSION.SDK_INT, Brand.of(Build.MANUFACTURER, Build.BRAND), declared(context))

    fun declared(context: Context): Set<String> = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.toSet().orEmpty()
    } catch (_: Exception) {
        emptySet()
    }
}

/** Reads the recording lines' state on the phone. null = the phone cannot tell (Autostart). */
class RecordingPermChecker(context: Context) {
    private val app = context.applicationContext

    private fun has(p: String) = ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    fun granted(item: RecordingPermItem): Boolean? = when (item.kind) {
        RecPermKind.RUNTIME -> if (item.id == "notifications") NotificationManagerCompat.from(app).areNotificationsEnabled() && item.permissions.all(::has)
            else item.permissions.all(::has)
        RecPermKind.BATTERY -> app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) == true
        RecPermKind.AUTOSTART -> null
        RecPermKind.FOLDER -> Store(app).let { it.manualFolders.isNotEmpty() || it.autoFolder.isNotBlank() }
    }

    fun toAsk(item: RecordingPermItem): List<String> = if (item.kind != RecPermKind.RUNTIME) emptyList() else item.permissions.filterNot(::has)
}
