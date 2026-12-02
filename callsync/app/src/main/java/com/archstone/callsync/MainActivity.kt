package com.archstone.callsync

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.archstone.callsync.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The dashboard. It shows who is signed in, whether the CRM can be reached, whether recordings are syncing,
 * and today's numbers. Today's numbers are the CRM's own count, not this phone's guess.
 * Once the phone is set up the employee never needs to open it: sync runs by itself.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var store: Store
    private lateinit var info: DeviceInfo
    private lateinit var queue: QueueDb
    private var syncing = false
    private var uploading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        // Not signed in, or signed in but the notice has not been acknowledged yet: both are handled on the sign-in screen.
        if (!store.signedIn || store.token == null || store.noticeGate) {
            startActivity(Intent(this, LoginActivity::class.java)); finish(); return
        }
        info = DeviceInfo(this)
        queue = QueueDb.get(this)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        Ui.fitSystemBars(ui.root)
        Ui.protect(this)
        Jobs.start(this)

        ui.syncNow.setOnClickListener {
            Jobs.runNow(this, "manual")
            ui.connection.text = if (info.network() == "none") "No internet. Sync will start when it returns." else "Syncing now"
        }
        ui.retry.setOnClickListener { queue.retryAll(); Jobs.runNow(this, "manual"); refresh() }
        ui.understand.setOnClickListener { store.acknowledgeNotice(); Notifier.clear(this, Notifier.NOTICE); Jobs.runNow(this, "manual"); refresh() }
        ui.update.setOnClickListener { openUpdate() }
        ui.startSetup.setOnClickListener { startActivity(Intent(this, SetupWizardActivity::class.java)) }
        ui.openWizard.setOnClickListener { startActivity(Intent(this, SetupWizardActivity::class.java)) }
        ui.openPermissions.setOnClickListener { startActivity(Intent(this, PermissionsActivity::class.java)) }
        ui.openDiagnostics.setOnClickListener { startActivity(Intent(this, DiagnosticsActivity::class.java)) }
        ui.signOut.setOnClickListener { confirmSignOut() }

        // The screen updates when a sync or an upload starts and finishes.
        val work = WorkManager.getInstance(this)
        for (name in listOf(Jobs.NOW, Jobs.PERIODIC, Jobs.FOLLOW)) {
            work.getWorkInfosForUniqueWorkLiveData(name).observe(this) { infos ->
                val running = infos.any { it.state == WorkInfo.State.RUNNING }
                if (running != syncing || !running) { syncing = running; refresh() }
            }
        }
        for (name in listOf(Jobs.UPLOAD, Jobs.UPLOAD_LATER)) {
            work.getWorkInfosForUniqueWorkLiveData(name).observe(this) { infos ->
                uploading = infos.any { it.state == WorkInfo.State.RUNNING }
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::ui.isInitialized) return
        Ui.protect(this) // the admin may have changed the screenshot switch since the app was opened
        // Signed out by the CRM while the app was closed, or handed to a new person who has not read the notice yet.
        if (!store.signedIn || store.noticeGate) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }
        refresh()
        // Fresh numbers when the app is opened, but not more than once a minute.
        if (System.currentTimeMillis() - store.lastSyncAt > 60_000) Jobs.runNow(this, "manual")
    }

    private fun refresh() {
        if (!::ui.isInitialized || isFinishing) return
        if (!store.signedIn || store.noticeGate) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }
        val policy = store.policy
        val pending = queue.pendingCount()
        val failed = queue.failedCount()
        val good = ContextCompat.getColor(this, R.color.good)
        val warn = ContextCompat.getColor(this, R.color.warn)
        val bad = ContextCompat.getColor(this, R.color.bad)
        val ink = ContextCompat.getColor(this, R.color.ink)

        ui.name.text = store.userName.ifBlank { "Signed in" }
        ui.who.text = "This phone: ${store.deviceName.ifBlank { info.name }} · ${Uri.parse(store.server).host ?: store.server}"

        // The notice is always shown. The button appears when this person has not yet tapped it for this exact text.
        ui.notice.text = store.notice.ifBlank { LoginActivity.FALLBACK_NOTICE }
        ui.understand.visibility = if (store.noticeAcknowledged) View.GONE else View.VISIBLE

        // Built into the CRM app: it is updated with the CRM app, so the separate app's update card never shows.
        ui.updateCard.visibility = if (store.updateRequired && !BuildConfig.IN_CRM_APP) View.VISIBLE else View.GONE
        ui.updateText.text = "Your admin needs version ${store.latestVersionName.ifBlank { "a newer one" }} or later on this phone. You have ${BuildConfig.VERSION_NAME}. " +
            "The button opens the CRM in your browser. Sign in there and the download starts. Call lists keep syncing meanwhile."
        ui.setupCard.visibility = if (store.compatStatus == "unknown" && store.lastReport.isBlank()) View.VISIBLE else View.GONE

        // CRM connection
        val problem = store.lastError
        when {
            syncing -> { ui.connection.text = "Syncing now"; ui.connection.setTextColor(ink) }
            store.lastPassOffline || info.network() == "none" -> {
                ui.connection.text = "Not connected. Last contact ${Ui.ago(store.lastContactAt)}."
                ui.connection.setTextColor(warn)
            }
            store.lastContactAt == 0L -> { ui.connection.text = "Not checked yet"; ui.connection.setTextColor(warn) }
            else -> { ui.connection.text = "Connected. Last contact ${Ui.ago(store.lastContactAt)}."; ui.connection.setTextColor(good) }
        }
        ui.problem.visibility = if (problem.isBlank()) View.GONE else View.VISIBLE
        ui.problem.text = problem

        // Recording sync, said honestly: working, waiting, none found, not allowed, or not possible on this phone.
        val canFind = info.canReadAudio() || info.canReadFolder()
        val status: Pair<String, Int> = when {
            !info.canReadCalls() && !canFind -> "Not allowed. Open Permissions and setup." to bad
            !canFind -> "Not allowed. Allow Music and audio, or choose the recordings folder." to bad
            uploading -> "Uploading now" to ink
            pending > 0 && !policy.insideUploadHours() -> "Waiting for upload hours (${policy.hoursLabel()})" to warn
            pending > 0 && policy.wifiOnly && info.metered() -> "Waiting for Wi-Fi" to warn
            pending > 0 && info.network() == "none" -> "Waiting for the internet" to warn
            store.recordingsSeen == 0 && store.answeredSeen > 0 ->
                "No recordings found. ${store.answeredSeen} answered calls in the last ${policy.lookbackDays} days had no readable recording file." to bad
            store.recordingsSeen == 0 -> "No recordings found yet" to warn
            failed > 0 -> "Some uploads failed. See Diagnostics." to bad
            else -> "Working" to good
        }
        ui.recordingStatus.text = status.first
        ui.recordingStatus.setTextColor(status.second)

        ui.callsToday.text = store.callsToday.toString()
        ui.recordingsToday.text = store.recordingsToday.toString()
        ui.waiting.text = pending.toString()
        ui.failed.text = failed.toString()
        ui.failed.setTextColor(if (failed > 0) bad else ink)
        ui.todayNote.text = when {
            store.todayAsOf == 0L -> "Today's numbers come from the CRM. It has not answered yet."
            !sameDay(store.todayAsOf) -> "These numbers are from ${SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(store.todayAsOf))}. The CRM has not been reached today."
            else -> "Counted by the CRM, ${Ui.ago(store.todayAsOf)}." + if (policy.allCalls) "" else " The CRM is set to keep only calls started from the CRM."
        }
        ui.retry.visibility = if (failed > 0) View.VISIBLE else View.GONE

        ui.lastSync.text = if (store.lastGoodSyncAt == 0L) "Not yet" else Ui.ago(store.lastGoodSyncAt)
        ui.compat.text = Compat.statusLabel(store.compatStatus, Compat.recordingArrived(store))
        ui.compat.setTextColor(when (store.compatStatus) { "compatible" -> good; "partial" -> warn; "not_compatible" -> bad; else -> ink })
        ui.compatNote.text = Compat.statusMeaning(store.compatStatus, Compat.recordingArrived(store))
    }

    private fun sameDay(ms: Long): Boolean {
        val f = SimpleDateFormat("yyyyMMdd", Locale.ROOT)
        return f.format(Date(ms)) == f.format(Date())
    }

    /** The app file is served by the CRM to signed-in people only, so the browser asks for the CRM sign-in. */
    private fun openUpdate() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(store.server + "/api/call-app/download")))
        } catch (e: Exception) {
            MaterialAlertDialogBuilder(this).setMessage("No browser could be opened. Ask your admin for the new app file.").setPositiveButton("OK", null).show()
        }
    }

    private fun confirmSignOut() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Sign out of this phone?")
            .setMessage("Calls and recordings will stop going to the CRM until someone signs in again. Nothing on the phone is deleted.")
            .setPositiveButton("Sign out") { _, _ -> signOut() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun signOut() {
        val token = store.token
        val server = store.server
        Thread { try { if (token != null) Api(server, token).logout() } catch (_: Exception) { } }.start()
        Jobs.stopAll(this)
        store.token = null
        store.signOut()
        store.lastError = ""
        listOf(Notifier.PERMISSION, Notifier.UPLOADS, Notifier.UPDATE, Notifier.SIGNED_OUT, Notifier.NOTICE).forEach { Notifier.clear(this, it) }
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }
}
