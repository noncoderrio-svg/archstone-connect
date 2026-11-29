package com.archstone.callsync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.archstone.callsync.databinding.ActivityPermissionsBinding
import com.archstone.callsync.databinding.RowPermissionBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * The permission rows, used on the Permissions screen and in the set-up wizard.
 * Each row says in plain words why the permission is needed and what will not work without it.
 * Every permission is asked for through Android's own screens. Saying no never blocks the app.
 */
class PermissionRows(private val activity: AppCompatActivity, private val onChange: () -> Unit) {
    private val store by lazy { Store(activity) }
    private val info by lazy { DeviceInfo(activity) }
    private var asked = ""
    private var askedName = ""
    private var afterFolder: (() -> Unit)? = null

    private val ask = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Android stops showing its question after it was refused twice. Then the only way is the phone's settings.
        if (!granted && asked.isNotBlank() && !activity.shouldShowRequestPermissionRationale(asked)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("Allow $askedName in Settings")
                .setMessage("Android did not show its question, because it was refused before. To allow it: open Settings for this app, tap Permissions, then $askedName, then Allow.\n\n" +
                    "If Android says this is a restricted setting: on the same Settings page for this app, tap the three dots at the top right, then Allow restricted settings, and try again.")
                .setPositiveButton("Open settings") { _, _ -> openAppSettings() }
                .setNegativeButton("Not now", null)
                .show()
        }
        changed()
    }

    private val pickFolder = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                releaseFolder(except = uri.toString())
                store.folderUri = uri.toString()
            } catch (e: Exception) {
                MaterialAlertDialogBuilder(activity).setMessage("Android did not allow that folder. Pick a different one.").setPositiveButton("OK", null).show()
            }
        }
        changed()
        afterFolder?.invoke()
        afterFolder = null
    }

    private fun changed() {
        CallWatch.ensure(activity)
        // A permission may just have been allowed: let a sync use it straight away.
        if (store.signedIn && !store.noticeGate) Jobs.runNow(activity, "manual")
        onChange()
    }

    /** Opens Android's own folder picker. The app can read only the folder the person picks there. */
    fun chooseFolder(then: (() -> Unit)? = null) {
        afterFolder = then
        try { pickFolder.launch(null) } catch (e: Exception) {
            MaterialAlertDialogBuilder(activity).setMessage("This phone has no folder picker, so a folder cannot be chosen.").setPositiveButton("OK", null).show()
        }
    }

    private fun releaseFolder(except: String? = null) {
        for (p in activity.contentResolver.persistedUriPermissions) {
            if (p.uri.toString() == except) continue
            try { activity.contentResolver.releasePersistableUriPermission(p.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
        }
    }

    private fun request(permission: String, name: String) {
        asked = permission
        askedName = name
        ask.launch(permission)
    }

    private fun openAppSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
        } catch (e: Exception) { }
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        try {
            activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")))
        } catch (e: Exception) {
            try { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) { openAppSettings() }
        }
    }

    private fun openNotificationSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
        } catch (e: Exception) { openAppSettings() }
    }

    /** Draws the rows into box, replacing whatever was there. */
    fun render(box: LinearLayout) {
        box.removeAllViews()
        val audioName = if (Build.VERSION.SDK_INT >= 33) "Music and audio" else "Storage"

        row(box, "Call logs", info.canReadCalls(),
            "Needed to list this phone's calls in the CRM, and to know which recording belongs to which call. Without it the CRM cannot list calls.",
            "Allow Call logs") { request(Manifest.permission.READ_CALL_LOG, "Call logs") }

        row(box, audioName, info.canReadAudio(),
            "Needed to find the recordings that this phone's own Phone app saves. The app looks only at audio files in call recording folders. " +
                "Without it recordings cannot be found, unless you choose the recordings folder below.",
            "Allow $audioName") { request(Finder.audioPermission(), audioName) }

        row(box, "Notifications", info.notificationsAllowed(),
            "Used only to tell you when sync has stopped and needs you: signed out, a permission removed, uploads failing, or an update. " +
                "Nothing is shown while all is well. Without it, problems show only inside this app.",
            "Allow Notifications") {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                request(Manifest.permission.POST_NOTIFICATIONS, "Notifications")
            } else openNotificationSettings()
        }

        row(box, "Run in background", info.batteryUnrestricted(),
            "Stops the phone from pausing call sync to save battery. Without it, Android may hold sync back for hours when this app is not opened, " +
                "so calls and recordings reach the CRM late.",
            "Allow Run in background", okText = "Not restricted", notOkText = "The phone may pause sync") { askBattery() }

        val folder = if (info.canReadFolder()) Finder(activity).folderLabel(store.folderUri) else ""
        val folderRow = row(box, "Recordings folder", folder.isNotBlank(),
            "Only needed if recordings are not found by themselves. You pick the folder on Android's own folder screen, and the app can read only that folder. " +
                Compat.likelyFolder(info),
            if (folder.isBlank()) "Choose recordings folder" else "Choose a different folder",
            okText = "Chosen: $folder", notOkText = "Not chosen (not needed on most phones)", neutral = true, alwaysButton = true) { chooseFolder() }
        if (folder.isNotBlank()) {
            folderRow.rowSecond.visibility = View.VISIBLE
            folderRow.rowSecond.text = "Stop using this folder"
            folderRow.rowSecond.setOnClickListener { releaseFolder(); store.folderUri = null; changed() }
        }

        val policy = store.policy
        val network = RowPermissionBinding.inflate(activity.layoutInflater, box, false)
        network.rowTitle.text = "Network"
        network.rowStatus.text = "Recordings upload on ${policy.networkLabel()}, ${policy.hoursLabel()}"
        network.rowStatus.setTextColor(ContextCompat.getColor(activity, R.color.ink))
        network.rowWhy.text = "Set by your admin in the CRM. It cannot be changed on the phone. Call lists are small and use any connection. " +
            "Recordings over ${policy.maxUploadMb} MB are not uploaded."
        box.addView(network.root)

        val sims = store.seenSims.toList().sorted()
        val simRow = row(
            box, "Dual-SIM selection", true,
            "Choose whether to sync both SIM cards or only your work SIM card. Calls on an excluded personal SIM never leave this phone.",
            "Choose SIM to sync",
            okText = if (store.selectedSim == "all") "Both SIMs synced" else "Only SIM ${store.selectedSim}",
            neutral = true, alwaysButton = true,
        ) { chooseSim(sims) }
        if (sims.isEmpty()) simRow.rowAction.visibility = View.GONE

        val privCount = store.privateNumbers.size
        val privRow = row(
            box, "Private numbers (on this phone)", true,
            "Calls and recordings with these numbers never leave this phone and are never sent to the CRM.",
            "Add private number",
            okText = if (privCount == 0) "None added" else "$privCount private number(s) excluded on this phone",
            neutral = true, alwaysButton = true,
        ) { promptPrivateNumber() }
        if (privCount > 0) {
            privRow.rowSecond.visibility = View.VISIBLE
            privRow.rowSecond.text = "Clear private numbers"
            privRow.rowSecond.setOnClickListener { store.privateNumbers = emptySet(); changed() }
        }

        val maker = (info.manufacturer + " " + info.brand).lowercase(Locale.ROOT)
        if (listOf("xiaomi", "redmi", "poco", "vivo", "iqoo", "oppo", "realme", "oneplus").any { maker.contains(it) }) {
            val auto = RowPermissionBinding.inflate(activity.layoutInflater, box, false)
            auto.rowTitle.text = "Autostart (this phone maker)"
            auto.rowStatus.text = "This app cannot check this setting"
            auto.rowStatus.setTextColor(ContextCompat.getColor(activity, R.color.warn))
            auto.rowWhy.text = "On this maker's phones, also allow Autostart for CRM Call Sync in the phone's Security or Battery settings, or sync may stop after a restart. " +
                "This app cannot see or open that setting, so please check it yourself."
            auto.rowAction.visibility = View.VISIBLE
            auto.rowAction.text = "Open this app's settings"
            auto.rowAction.setOnClickListener { openAppSettings() }
            box.addView(auto.root)
        }
    }

    private fun chooseSim(sims: List<String>) {
        val options = arrayOf("Sync both SIMs") + sims.map { "Only SIM code $it" }.toTypedArray()
        val values = arrayOf("all") + sims.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle("Which SIM should sync with the CRM?")
            .setItems(options) { _, which ->
                store.selectedSim = values.getOrElse(which) { "all" }
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptPrivateNumber() {
        val input = android.widget.EditText(activity).apply {
            hint = "10-digit mobile number"
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            val pad = Ui.dp(activity, 16)
            setPadding(pad, pad, pad, pad)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Add a private number")
            .setMessage("Calls and recordings with this number will never leave this phone.")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                if (store.addPrivateNumber(input.text.toString())) changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun row(
        box: LinearLayout, title: String, ok: Boolean, why: String, action: String,
        okText: String = "Allowed", notOkText: String = "Not allowed", neutral: Boolean = false, alwaysButton: Boolean = false, onAsk: () -> Unit,
    ): RowPermissionBinding {
        val row = RowPermissionBinding.inflate(activity.layoutInflater, box, false)
        row.rowTitle.text = title
        row.rowStatus.text = if (ok) okText else notOkText
        row.rowStatus.setTextColor(ContextCompat.getColor(activity, if (ok) R.color.good else if (neutral) R.color.muted else R.color.bad))
        row.rowWhy.text = why
        if (!ok || alwaysButton) {
            row.rowAction.visibility = View.VISIBLE
            row.rowAction.text = action
            row.rowAction.setOnClickListener { onAsk() }
        }
        box.addView(row.root)
        return row
    }
}

/** Permissions and setup: one row per permission, each with its reason and a button. */
class PermissionsActivity : AppCompatActivity() {
    private lateinit var ui: ActivityPermissionsBinding
    private val rows = PermissionRows(this) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityPermissionsBinding.inflate(layoutInflater)
        setContentView(ui.root)
        Ui.fitSystemBars(ui.root)
        Ui.protect(this)
        ui.back.setOnClickListener { finish() }
        ui.title.text = "Permissions and setup"
        ui.intro.text = "Each item says why it is needed. You can say no to any of them: the app keeps working and tells you what will be missing. " +
            "This app never records calls, never deletes anything, and does not read contacts, messages or location."
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (!::ui.isInitialized) return
        rows.render(ui.content)
    }
}
