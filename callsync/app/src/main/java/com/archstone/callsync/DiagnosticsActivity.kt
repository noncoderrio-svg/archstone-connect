package com.archstone.callsync

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.archstone.callsync.databinding.ActivityDiagnosticsBinding
import com.google.android.material.card.MaterialCardView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostics and the Device Compatibility Report: what this phone is, where recordings were found,
 * the last set-up test with each check, the upload queue with every error and a Retry button,
 * and the notes from the last sync. The whole report can be shared as text.
 */
class DiagnosticsActivity : AppCompatActivity() {
    private lateinit var ui: ActivityDiagnosticsBinding
    private lateinit var store: Store
    private lateinit var info: DeviceInfo
    private lateinit var queue: QueueDb
    private val time = SimpleDateFormat("d MMM, HH:mm", Locale.ENGLISH)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        info = DeviceInfo(this)
        queue = QueueDb.get(this)
        ui = ActivityDiagnosticsBinding.inflate(layoutInflater)
        setContentView(ui.root)
        Ui.fitSystemBars(ui.root)
        Ui.protect(this)
        ui.back.setOnClickListener { finish() }
        ui.title.text = "Diagnostics"
        ui.intro.text = "What this phone is, what the set-up test found, and what is waiting to upload. Share the report with your admin if something is not working."
        val work = WorkManager.getInstance(this)
        for (name in listOf(Jobs.NOW, Jobs.UPLOAD, Jobs.UPLOAD_LATER)) {
            work.getWorkInfosForUniqueWorkLiveData(name).observe(this) { infos -> if (infos.none { it.state == WorkInfo.State.RUNNING }) render() }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun card(title: String): LinearLayout {
        val card = MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewOutlinedStyle).apply {
            radius = Ui.dp(context, 16).toFloat()
            setCardBackgroundColor(getColor(R.color.card))
            strokeColor = getColor(R.color.line)
            val pad = Ui.dp(context, 16)
            setContentPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 12) }
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(Ui.text(this, title, R.style.CardTitle))
        card.addView(box)
        ui.content.addView(card)
        return box
    }

    private fun render() {
        if (!::ui.isInitialized || isFinishing) return
        ui.content.removeAllViews()

        ui.content.addView(Ui.button(this, "Share the Device Compatibility Report as text") { share() })

        // This phone
        val phone = card("This phone")
        phone.addView(Ui.text(this, "Maker and model: ${info.manufacturer} ${info.model}"))
        phone.addView(Ui.text(this, "Android: ${info.androidVersion} (SDK ${info.sdkInt})"))
        phone.addView(Ui.text(this, "App version: ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"))
        val dialer = info.dialerPackage()
        phone.addView(Ui.text(this, "Phone app (dialer): ${info.dialerLabel().ifBlank { "not named by Android" }}${if (dialer.isBlank()) "" else " ($dialer)"}"))
        phone.addView(Ui.text(this, Compat.dialerHint(info), R.style.Small, 4))
        Compat.knownModelWarning(info).takeIf { it.isNotBlank() }?.let { phone.addView(Ui.coloured(this, it, R.color.bad, 6)) }

        // Where recordings were found
        val rec = card("Call recordings")
        val where = when (store.recordingSource) {
            "mediastore" -> "Found in the phone's audio library: ${store.recordingFolder}"
            "folder" -> "Found in the folder you chose: ${store.recordingFolder}"
            else -> "No readable recording file was found in the last ${store.policy.lookbackDays} days."
        }
        rec.addView(Ui.text(this, where))
        rec.addView(Ui.text(this, "In that time: ${store.answeredSeen} answered calls on this phone, ${store.recordingsSeen} recording files that belong to a call.", R.style.Small, 4))
        if (info.canReadFolder()) rec.addView(Ui.text(this, "Chosen folder: ${Finder(this).folderLabel(store.folderUri)}", R.style.Small, 4))
        if (store.recordingsSeen == 0 && store.answeredSeen > 0) {
            rec.addView(Ui.coloured(this, "Calls were answered but no recording file can be read. Either auto-record is off in the Phone app, " +
                "or this phone keeps its recordings private to the Phone app. Run the set-up test to find out.", R.color.bad, 6))
        }

        // The last set-up test
        val test = card("Set-up test (compatibility)")
        val report = try { JSONObject(store.lastReport) } catch (e: Exception) { null }
        if (report == null) {
            test.addView(Ui.text(this, "The set-up test has not been run on this phone. The CRM shows it as: ${Compat.statusLabel(store.compatStatus)}."))
        } else {
            val server = report.optJSONObject("server")
            test.addView(Ui.text(this, "Done: ${time.format(Date(report.optLong("created_ms")))}", R.style.Small))
            if (server != null) {
                val status = server.optString("status")
                test.addView(Ui.coloured(this, "The CRM's result: ${Compat.statusLabel(status, Compat.recordingArrived(store))}",
                    when (status) { "compatible" -> R.color.good; "partial" -> R.color.warn; else -> R.color.bad }, 4).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
                val reasons = server.optJSONArray("reasons") ?: JSONArray()
                for (i in 0 until reasons.length()) test.addView(Ui.text(this, "• ${reasons.optString(i)}", R.style.Small, 2))
            } else {
                test.addView(Ui.coloured(this, "The report could not be sent to the CRM, so there is no result: ${report.optString("server_error")}", R.color.bad, 4))
            }
            val checks = report.optJSONArray("checks") ?: JSONArray()
            for (i in 0 until checks.length()) {
                val c = checks.getJSONObject(i)
                val ok = c.optBoolean("ok")
                test.addView(Ui.coloured(this, "${if (ok) "Yes" else "No"}: ${Compat.CHECK_LABELS[c.optString("key")] ?: c.optString("key")}", if (ok) R.color.good else R.color.bad, 8))
                c.optString("detail").takeIf { it.isNotBlank() }?.let { test.addView(Ui.text(this, it, R.style.Small)) }
            }
            if (report.has("detection_delay_seconds")) {
                test.addView(Ui.text(this, "The recording file was saved ${report.optInt("detection_delay_seconds")} seconds after the call ended.", R.style.Small, 8))
            }
            report.optString("notes").takeIf { it.isNotBlank() }?.let { test.addView(Ui.text(this, it, R.style.Small, 4)) }
        }
        test.addView(Ui.button(this, if (report == null) "Run the set-up test" else "Run the set-up test again", outlined = true) {
            startActivity(Intent(this, SetupWizardActivity::class.java))
        })

        // The upload queue
        val waiting = queue.waiting(30)
        val failed = queue.failed(30)
        val q = card("Upload queue")
        q.addView(Ui.text(this, "${queue.pendingCount()} waiting, ${queue.failedCount()} failed, ${queue.doneCount()} done, ${queue.skippedCount()} not needed by the CRM."))
        val policy = store.policy
        q.addView(Ui.text(this, "Admin's rule: upload on ${policy.networkLabel()}, ${policy.hoursLabel()}, files up to ${policy.maxUploadMb} MB.", R.style.Small, 2))
        if (failed.isNotEmpty() || waiting.any { it.state == "retry" }) {
            q.addView(Ui.button(this, "Retry all now", outlined = true) { queue.retryAll(); Jobs.runNow(this, "manual"); render() })
        }
        for (f in failed) {
            q.addView(Ui.coloured(this, "Failed: ${f.name}", R.color.bad, 10))
            q.addView(Ui.text(this, "${f.lastError.ifBlank { "No reason was given." }} Tried ${f.attempts} time(s). ${sizeOf(f.size)}.", R.style.Small))
            q.addView(Ui.button(this, "Retry this file", outlined = true, topDp = 2) { queue.retryOne(f.key); Jobs.runNow(this, "manual"); render() })
        }
        for (w in waiting) {
            q.addView(Ui.text(this, w.name, R.style.Body, 10))
            val state = when (w.state) {
                "found" -> "Found. The CRM has not been asked about it yet."
                "wanted" -> "The CRM wants it. Waiting to upload."
                else -> "Will be tried again ${if (w.nextAttemptMs <= System.currentTimeMillis()) "at the next sync" else "at ${time.format(Date(w.nextAttemptMs))}"}. " +
                    "Last problem: ${w.lastError.ifBlank { "none recorded" }} Tried ${w.attempts} time(s)."
            }
            q.addView(Ui.text(this, "$state ${sizeOf(w.size)}.", R.style.Small))
        }
        if (failed.isEmpty() && waiting.isEmpty()) q.addView(Ui.text(this, "Nothing is waiting.", R.style.Small, 4))

        // The last sync
        val sync = card("Last sync")
        sync.addView(Ui.text(this, "Last sync: ${if (store.lastSyncAt == 0L) "never" else time.format(Date(store.lastSyncAt))}. " +
            "Last sync with no problem: ${if (store.lastGoodSyncAt == 0L) "never" else time.format(Date(store.lastGoodSyncAt))}."))
        store.lastError.takeIf { it.isNotBlank() }?.let { sync.addView(Ui.coloured(this, "Current problem: $it", R.color.bad, 4)) }
        sync.addView(Ui.text(this, store.diagnostics.trim().ifBlank { "No sync has run yet." }, R.style.Mono, 6).apply { setTextIsSelectable(true) })
        sync.addView(Ui.button(this, "Sync now", outlined = true) { Jobs.runNow(this, "manual") })
    }

    private fun sizeOf(bytes: Long) = if (bytes >= 1024 * 1024) "%.1f MB".format(Locale.ENGLISH, bytes / 1048576.0) else "${bytes / 1024} KB"

    /** Opens Android's share sheet with the report as plain text. The person chooses where it goes. */
    private fun share() {
        val text = Compat.text(this)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "CRM Call Sync report: ${info.manufacturer} ${info.model}")
            .putExtra(Intent.EXTRA_TEXT, text)
        try { startActivity(Intent.createChooser(send, "Share the report")) } catch (e: Exception) { }
    }
}
