package com.archstone.callsync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.archstone.callsync.databinding.ActivityMainBinding
import com.google.android.material.button.MaterialButton

/** The dashboard. Once set up, the employee never needs to open it: sync runs by itself. */
class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var store: Store
    private lateinit var finder: Finder

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh(); SyncWorker.runNow(this) }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            store.folderUri = uri.toString()
            SyncWorker.runNow(this)
        }
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        if (store.token == null) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }
        finder = Finder(this)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        SyncWorker.schedule(this)

        ui.syncNow.setOnClickListener { SyncWorker.runNow(this); ui.health.text = "Syncing…" }
        ui.wifiOnly.isChecked = store.wifiOnly
        ui.wifiOnly.setOnCheckedChangeListener { _, on -> store.wifiOnly = on; SyncWorker.schedule(this) }
        ui.retry.setOnClickListener { store.clearFailures(); SyncWorker.runNow(this); refresh() }
        ui.chooseFolder.setOnClickListener { pickFolder.launch(null) }
        ui.signOut.setOnClickListener { signOut() }

        // The screen updates when a sync finishes.
        WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(SyncWorker.NOW_NAME).observe(this) { infos ->
            if (infos.any { it.state == WorkInfo.State.RUNNING }) ui.health.text = "Syncing…" else refresh()
        }
        if (missingPermissions().isNotEmpty()) askPermissions.launch(missingPermissions().toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        if (::ui.isInitialized) { refresh(); SyncWorker.runNow(this) }
    }

    private fun missingPermissions(): List<String> {
        val wanted = mutableListOf(Manifest.permission.READ_CALL_LOG)
        wanted.add(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)
        return wanted.filter { ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
    }

    private fun batteryFree() = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun refresh() {
        ui.name.text = store.userName.ifBlank { "Signed in" }
        ui.who.text = "Employee ID ${store.userId} · ${Uri.parse(store.server).host} · ${Build.MANUFACTURER} ${Build.MODEL}"

        val failures = store.failures()
        val problem = store.lastError
        ui.waiting.text = store.waiting.toString()
        ui.synced.text = store.uploaded.toString()
        ui.failed.text = failures.length().toString()
        ui.health.text = when {
            problem.isNotBlank() -> problem
            missingPermissions().isNotEmpty() -> "Allow the permissions below so calls can be recorded to the CRM."
            else -> "Connected. Recordings upload automatically."
        }
        ui.health.setTextColor(ContextCompat.getColor(this, if (problem.isNotBlank() || missingPermissions().isNotEmpty()) R.color.bad else R.color.good))
        ui.lastSync.text = if (store.lastSyncAt == 0L) "Not synced yet" else "Last sync ${DateUtils.getRelativeTimeSpanString(store.lastSyncAt)}"

        // Permissions, each with the reason and a button to allow it.
        val box = ui.permissions
        while (box.childCount > 1) box.removeViewAt(1)
        permissionRow(box, "Call logs", "To match each recording to the CRM call it belongs to.", finder.canReadCalls()) { askPermissions.launch(missingPermissions().toTypedArray()) }
        permissionRow(box, "Music and audio", "To find the recordings your phone's dialer saves.", finder.canReadAudio()) { askPermissions.launch(missingPermissions().toTypedArray()) }
        permissionRow(box, "Run in background", "So the phone does not stop uploads to save battery.", batteryFree()) { askBattery() }

        // Where recordings come from, and an honest warning if none are found.
        val folder = store.folderUri?.let { Uri.parse(it).lastPathSegment?.substringAfter(':') }
        ui.folder.text = if (folder != null) "Also reading the folder: $folder" else "Searching automatically for your phone's call recordings."
        val recent = finder.recordings(System.currentTimeMillis() - 7 * DateUtils.DAY_IN_MILLIS, store.folderUri)
        val outgoing = finder.calls(System.currentTimeMillis() - 7 * DateUtils.DAY_IN_MILLIS).count { it.type == "outgoing" && it.durationSec > 0 }
        if (recent.isEmpty() && outgoing > 0) {
            ui.compat.visibility = View.VISIBLE
            ui.compat.text = "No call recordings were found on this phone in the last 7 days, although $outgoing calls were made. " +
                "Open the Phone app, Settings, Record calls, and switch on Auto record calls for all calls. " +
                "If your phone has no such setting, its recordings cannot be synced."
        } else ui.compat.visibility = View.GONE

        val lines = StringBuilder()
        lines.append("App ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE}\n")
        lines.append("Recordings in last 7 days: ${recent.size}\n")
        lines.append(store.diagnostics)
        val keys = failures.keys()
        while (keys.hasNext()) { val f = failures.getJSONObject(keys.next()); lines.append("Failed: ${f.optString("name")} · ${f.optString("error")}\n") }
        ui.diagnostics.text = lines.toString().trim()
    }

    private fun permissionRow(box: LinearLayout, title: String, why: String, ok: Boolean, ask: () -> Unit) {
        val row = layoutInflater.inflate(android.R.layout.simple_list_item_2, box, false)
        row.findViewById<TextView>(android.R.id.text1).apply { text = if (ok) "✓  $title" else "✗  $title"; setTextColor(ContextCompat.getColor(this@MainActivity, if (ok) R.color.good else R.color.bad)) }
        row.findViewById<TextView>(android.R.id.text2).text = why
        box.addView(row)
        if (!ok) box.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = "Allow $title"; setOnClickListener { ask() } })
    }

    private fun signOut() {
        val token = store.token
        val server = store.server
        Thread { try { if (token != null) Api(server, token).logout() } catch (_: Exception) { } }.start()
        SyncWorker.stop(this)
        store.token = null
        store.signOut()
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }
}
