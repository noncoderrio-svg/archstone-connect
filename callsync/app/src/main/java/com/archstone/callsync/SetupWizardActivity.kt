package com.archstone.callsync

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.archstone.callsync.databinding.ActivityWizardBinding
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The set-up test for a new phone. Eight steps:
 *   1 this phone, 2 permissions, 3 switch on auto-record, 4 test call,
 *   5 find the recording, 6 upload it, 7 the CRM confirms it arrived, 8 the result.
 *
 * The result is the CRM's verdict, made from what really arrived there. The app never says "working" by itself.
 * If no recording file can be read, the test says so plainly, with the reason and what would fix it.
 */
class SetupWizardActivity : AppCompatActivity() {
    private lateinit var ui: ActivityWizardBinding
    private lateinit var store: Store
    private lateinit var info: DeviceInfo
    private lateinit var finder: Finder
    private lateinit var queue: QueueDb
    private val rows = PermissionRows(this) { if (step == 2) show() }
    private val handler = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private val searcher = Executors.newSingleThreadExecutor() // looking through folders, kept off the screen's own thread

    private var step = 1
    private val test = TestResult()
    private var testStartedMs = 0L          // when "Start the test call" was tapped
    private var call: CallEntry? = null     // the test call, once the call list shows it
    private var unansweredSeen = false
    private var noCallList = false          // the person went on without the Call logs permission
    private var searchStartedMs = 0L
    private var searchRounds = 0
    private var recording: Recording? = null
    private var searching = false           // a look for the recording is running
    private var working = false             // a background step is running
    private var stepError = ""
    private var confirmStartedMs = 0L
    private var verdict: JSONObject? = null
    private var resumed = false
    private var drawn = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        if (!store.signedIn || store.token == null || store.noticeGate) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }
        info = DeviceInfo(this)
        finder = Finder(this)
        queue = QueueDb.get(this)
        ui = ActivityWizardBinding.inflate(layoutInflater)
        setContentView(ui.root)
        Ui.fitSystemBars(ui.root)
        Ui.protect(this)
        ui.back.setOnClickListener { confirmClose() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmClose()
        })
        test.autoRecordConfirmed = store.autoRecordConfirmed
        restore()
        show()
    }

    override fun onResume() {
        super.onResume()
        if (!::ui.isInitialized) return
        resumed = true
        if (step == 2) show() // a permission may have been changed in the phone's settings
        tick()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        handler.removeCallbacksAndMessages(null)
        if (::ui.isInitialized) save()
    }

    override fun onDestroy() {
        super.onDestroy()
        background.shutdown()
        searcher.shutdown()
    }

    private fun confirmClose() {
        if (step == 1 || step == 8) { if (step == 8) store.wizardState = ""; finish(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Close the set-up test?")
            .setMessage("The phone stays as it is. You can run the test again at any time from the dashboard.")
            .setPositiveButton("Close") { _, _ -> store.wizardState = ""; finish() }
            .setNegativeButton("Keep going", null)
            .show()
    }

    // ---------- Remembering where the test is, across the trip to the Phone app and back ----------
    private fun save() {
        if (step == 8 || step == 1) { store.wizardState = ""; return }
        val j = JSONObject().put("step", step).put("saved_ms", System.currentTimeMillis())
            .put("test_started_ms", testStartedMs).put("auto", test.autoRecordConfirmed).put("no_call_list", noCallList)
            .put("search_started_ms", searchStartedMs)
        call?.let { j.put("call", JSONObject().put("id", it.id).put("number", it.number).put("start", it.startMs).put("duration", it.durationSec).put("type", it.type).put("sim", it.simId)) }
        store.wizardState = j.toString()
    }

    private fun restore() {
        val j = try { JSONObject(store.wizardState) } catch (e: Exception) { return }
        if (System.currentTimeMillis() - j.optLong("saved_ms") > 60 * 60_000) { store.wizardState = ""; return }
        testStartedMs = j.optLong("test_started_ms")
        test.autoRecordConfirmed = j.optBoolean("auto")
        noCallList = j.optBoolean("no_call_list")
        searchStartedMs = j.optLong("search_started_ms")
        j.optJSONObject("call")?.let { c ->
            call = CallEntry(c.optLong("id"), c.optString("number"), c.optLong("start"), c.optInt("duration"), c.optString("type"), c.optString("sim"))
            noteCall(call!!)
        }
        // Steps 6 and 7 are quick and safe to do again, so a restored test goes back to finding the file.
        step = j.optInt("step", 1).coerceIn(1, 5)
        if (step == 4 && call != null) step = 5
    }

    // ---------- Drawing ----------
    private fun go(next: Int) {
        step = next
        stepError = ""
        working = false
        handler.removeCallbacksAndMessages(null)
        save()
        show()
        ui.scroll.scrollTo(0, 0)
        if (resumed) tick()
    }

    private fun add(view: View) = ui.content.addView(view)
    private fun say(text: String, style: Int = R.style.Body, top: Int = 8) = add(Ui.text(this, text, style, top))
    private fun warn(text: String, top: Int = 8) = add(Ui.coloured(this, text, R.color.bad, top))
    private fun action(label: String, outlined: Boolean = false, onClick: () -> Unit) = ui.actions.addView(Ui.button(this, label, outlined, 6, onClick))

    private fun show() {
        if (!::ui.isInitialized || isFinishing) return
        ui.content.removeAllViews()
        ui.actions.removeAllViews()
        ui.stepLabel.text = "Step $step of 8"
        ui.progress.progress = step
        when (step) {
            1 -> showPhone()
            2 -> showPermissions()
            3 -> showAutoRecord()
            4 -> showTestCall()
            5 -> showFind()
            6 -> showUpload()
            7 -> showConfirm()
            else -> showResult()
        }
    }

    // ---------- Step 1: this phone ----------
    private fun showPhone() {
        ui.title.text = "This phone"
        say("This test finds out whether this phone's call recordings can be sent to the CRM. It takes about 5 minutes and needs one short test call.")
        say("Maker and model: ${info.manufacturer} ${info.model}", top = 12)
        say("Android: ${info.androidVersion} (SDK ${info.sdkInt})", top = 2)
        val dialer = info.dialerPackage()
        say("Phone app: ${info.dialerLabel().ifBlank { "not named by Android" }}${if (dialer.isBlank()) "" else " ($dialer)"}", top = 2)
        say(Compat.dialerHint(info), R.style.Small, 10)
        say("This is only a hint. The test call decides.", R.style.Small, 2)
        Compat.knownModelWarning(info).takeIf { it.isNotBlank() }?.let { warn(it, 12) }
        say("This app does not record calls. Android does not let ordinary apps do that. The phone's own Phone app must record, and this app can only send the files that the Phone app lets other apps read.", R.style.Small, 12)
        action("Next") { go(2) }
    }

    // ---------- Step 2: permissions ----------
    private fun showPermissions() {
        ui.title.text = "Permissions"
        say("Allow what you can. Nothing here is forced: the test carries on and tells you what is missing.")
        if (!info.canReadCalls()) warn("Without Call logs the CRM cannot list calls.")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        add(box)
        rows.render(box)
        action("Next") { go(3) }
        action("Back", outlined = true) { go(1) }
    }

    // ---------- Step 3: auto-record ----------
    private fun showAutoRecord() {
        ui.title.text = "Switch on auto-record"
        say("Call recording is done by the phone's own Phone app. Switch on automatic recording there, for all calls:")
        say(Compat.autoRecordSteps(info), top = 10)
        add(Ui.button(this, "Open the Phone app", outlined = true, topDp = 10) { openDialer() })
        val tick = MaterialCheckBox(this).apply {
            text = "I switched it on"
            isChecked = test.autoRecordConfirmed
            setOnCheckedChangeListener { _, on -> test.autoRecordConfirmed = on; store.autoRecordConfirmed = on }
        }
        add(tick)
        say("This app cannot read that setting, so it takes your word for it. The test call in the next step is what proves it.", R.style.Small, 2)
        action("Next") { go(4) }
        action("Back", outlined = true) { go(2) }
    }

    private fun openDialer() {
        try { startActivity(Intent(Intent.ACTION_DIAL)) } catch (e: Exception) {
            MaterialAlertDialogBuilder(this).setMessage("The Phone app could not be opened from here. Open it from the home screen.").setPositiveButton("OK", null).show()
        }
    }

    // ---------- Step 4: test call ----------
    private fun showTestCall() {
        ui.title.text = "Test call"
        if (testStartedMs == 0L) {
            say("Call any number now, talk for 10 seconds, hang up, and come back to this screen.")
            say("It can be a call you make or a call you receive. It must be answered, or there is nothing to record. Do not open or save the recording yourself: the test must find it without help.", R.style.Small)
            if (!info.canReadCalls()) warn("The Call logs permission is not allowed, so this app cannot see the call. Go back and allow it, or carry on without the call list.")
            action("Start the test call") {
                testStartedMs = System.currentTimeMillis()
                call = null; unansweredSeen = false; noCallList = false
                save(); show(); openDialer()
            }
            action("Back", outlined = true) { go(3) }
            return
        }
        val waitedMs = System.currentTimeMillis() - testStartedMs
        if (!info.canReadCalls()) {
            warn("No call was seen. Check the Call logs permission.")
            say("Without Call logs this app cannot see calls at all, and the CRM cannot list them.", R.style.Small)
            action("Go back to permissions") { go(2) }
            action("Carry on without the call list", outlined = true) { noCallList = true; go(5) }
            return
        }
        say("Waiting for the call. Call any number now, talk for 10 seconds, hang up, and come back here.")
        say("This screen checks the phone's call list every few seconds while it is open.", R.style.Small)
        if (unansweredSeen) warn("A call was seen, but it was not answered, so there was nothing to record. Call a number that will pick up.")
        if (waitedMs > 3 * 60_000) warn("No call was seen. Check the Call logs permission, and that the call was answered and has ended.")
        action("Open the Phone app") { openDialer() }
        action("I made the call. Check again", outlined = true) { if (lookForCall()) go(5) else show() }
        action("Start this step again", outlined = true) { testStartedMs = 0; unansweredSeen = false; go(4) }
        if (waitedMs > 3 * 60_000) action("Finish without a test call", outlined = true) { go(8) }
    }

    private fun lookForCall(): Boolean {
        if (testStartedMs == 0L || !info.canReadCalls()) return false
        val since = finder.calls(testStartedMs - 5_000).calls
        unansweredSeen = since.isNotEmpty() && since.none { it.answered }
        val hit = since.lastOrNull { it.answered } ?: return false
        // The call must be over: its end is in the past.
        if (hit.endMs > System.currentTimeMillis()) return false
        call = hit
        noteCall(hit)
        sendTestCall(hit)
        return true
    }

    private fun noteCall(c: CallEntry) {
        test.callSeen = true
        test.callType = c.type
        test.callDurationSec = c.durationSec
    }

    /** Sends the test call to the CRM straight away, so the CRM can see that this phone's call list reaches it. */
    private fun sendTestCall(c: CallEntry) {
        val api = api() ?: return
        background.execute {
            try {
                val row = JSONObject().put("started_ms", c.startMs).put("type", c.type).put("duration_seconds", c.durationSec.coerceIn(0, 36000))
                    .put("number", c.number.take(30)).put("log_id", c.id.toString())
                if (c.simId.isNotBlank()) row.put("sim_id", c.simId)
                api.sendCalls(JSONArray().put(row), "wizard")
            } catch (e: Exception) {
                // The result step asks the CRM what arrived, so a failure here shows up there.
            }
        }
    }

    // ---------- Step 5: find the recording ----------
    private fun showFind() {
        ui.title.text = "Find the recording"
        val canLook = info.canReadAudio() || info.canReadFolder()
        if (call != null) say("The test call was seen: ${call!!.type}, ${call!!.durationSec} seconds.", R.style.Small)
        if (noCallList) say("The call list cannot be read, so the test looks for any new call recording file made since the test began.", R.style.Small)
        if (!canLook) {
            warn("This app is not allowed to look for recordings. Allow ${if (android.os.Build.VERSION.SDK_INT >= 33) "Music and audio" else "Storage"}, or choose the folder where the Phone app saves recordings.")
            action("Go back to permissions") { go(2) }
            action("Choose recordings folder", outlined = true) { rows.chooseFolder { startSearch() } }
            action("Finish without a recording", outlined = true) { go(8) }
            return
        }
        if (searchStartedMs == 0L) searchStartedMs = System.currentTimeMillis()
        val waitedMs = System.currentTimeMillis() - searchStartedMs
        if (waitedMs < SEARCH_MS) {
            say("Looking for the recording of that call. Some phones save the file a little after the call ends, so this waits up to 3 minutes and looks every 15 seconds.")
            say("Looked ${searchRounds} time(s). ${((SEARCH_MS - waitedMs) / 1000).coerceAtLeast(0)} seconds left.", R.style.Small)
            say("Do not open or save the recording yourself. The test must find it without help.", R.style.Small)
            action("Look now", outlined = true) { searchOnce(); if (step == 5) show() }
            return
        }
        warn("This phone made the call but no recording file can be read by other apps. Either auto-record is not switched on, or its Phone app keeps recordings private. " +
            "Calls will still be listed in the CRM. To get recordings, use a phone model that saves them to shared storage.")
        say("Before you accept that, check two things: that auto-record is really switched on in the Phone app (open the Phone app and see whether it lists a recording of the test call, but do not save or share it from there), " +
            "and whether the recordings are in a folder this app has not been shown.", R.style.Small)
        say(Compat.likelyFolder(info), R.style.Small, 4)
        Compat.knownModelWarning(info).takeIf { it.isNotBlank() }?.let { warn(it) }
        action("Choose recordings folder and look again") { rows.chooseFolder { startSearch() } }
        action("Look again for 3 minutes", outlined = true) { startSearch() }
        action("Finish without a recording", outlined = true) { go(8) }
    }

    private fun startSearch() {
        searchStartedMs = System.currentTimeMillis()
        searchRounds = 0
        go(5)
    }

    /**
     * One look for the test recording. It runs off the screen's own thread, so a folder with thousands of files
     * cannot freeze the app. Moves on to the upload step when the file is found.
     */
    private fun searchOnce() {
        if (searching) return
        searching = true
        searchRounds++
        val c = call
        val began = testStartedMs
        val plan = RecordingSetup(this).plan()
        try {
            searcher.execute {
                val now = System.currentTimeMillis()
                val hit = try {
                    val files = finder.recordings((c?.startMs ?: began) - 60_000, plan.pickerFolders, plan.libraryFolders)
                        .filter { it.size > 0 && it.modifiedMs <= now - 5_000 } // skip a file that is still being written
                    if (c != null) files.filter { Finder.matchCall(it, listOf(c)) != null }.maxByOrNull { it.modifiedMs }
                    else files.filter { it.modifiedMs >= began && (it.source == "folder" || Finder.clearlyCallRecording(it.folder, it.name)) }.maxByOrNull { it.modifiedMs }
                } catch (e: Exception) {
                    null
                }
                runOnUiThread {
                    searching = false
                    // The person may have moved on, or closed the test, while this look was running.
                    if (hit == null || isFinishing || isDestroyed || step != 5 || recording != null) return@runOnUiThread
                    recording = hit
                    test.recordingFound = true
                    test.recordingSource = hit.source
                    test.recordingFolder = hit.folder
                    test.recordingFormat = Finder.formatOf(hit)
                    if (c != null) {
                        // How long after the call ended the file was finished, and how long until this app first saw it.
                        test.detectionDelaySeconds = ((hit.modifiedMs - c.endMs) / 1000).toInt().coerceAtLeast(0)
                        test.notes = "First seen by the app ${((now - c.endMs) / 1000).coerceAtLeast(0)} seconds after the call ended (this includes the time the person took to come back to the app)."
                    }
                    go(6)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            searching = false // the screen is closing
        }
    }

    // ---------- Step 6: upload ----------
    private fun showUpload() {
        ui.title.text = "Upload the test recording"
        val rec = recording
        if (rec == null) { go(5); return }
        say("Found: ${rec.name}")
        say("${if (rec.source == "folder") "In the folder you chose" else "In the phone's audio library"}: ${rec.folder}. ${Finder.formatOf(rec)}.", R.style.Small, 2)
        if (stepError.isNotBlank()) {
            warn(stepError)
            action("Try the upload again") { stepError = ""; show() }
            action("Finish without uploading", outlined = true) { go(8) }
            return
        }
        // The admin's "Wi-Fi only" rule holds for the test file too.
        if (!working && store.policy.wifiOnly && info.metered()) {
            warn("Your admin allows recordings to upload on Wi-Fi only, and this phone is not on Wi-Fi now. Connect to Wi-Fi, then try again.")
            action("Try again") { show() }
            action("Finish without uploading", outlined = true) { test.uploadError = "Not sent: the admin's rule is Wi-Fi only and the phone was not on Wi-Fi."; go(8) }
            return
        }
        say("Sending it to the CRM as a test file. It is kept apart from real recordings there and removed after 7 days.", R.style.Small)
        if (!working) upload()
    }

    private fun upload() {
        val rec = recording ?: return
        val api = api() ?: return
        working = true
        background.execute {
            var error = ""
            var sha: String? = null
            try {
                val key = "test|${rec.key}"
                queue.forget(key)
                val full = if (rec.durationMs == null) rec.copy(durationMs = finder.durationOf(rec.uri)) else rec
                queue.addFound(full, Finder.startOf(full), call, test = true, key = key)
                val row = queue.get(key) ?: throw IllegalStateException("The test file could not be queued.")
                val state = Uploader(this, api, queue, store).upload(row, test = true)
                val after = queue.get(key)
                sha = after?.sha256
                if (state != "done") error = after?.lastError?.ifBlank { null } ?: "The upload did not finish."
            } catch (e: ApiError) {
                error = e.message ?: "The upload failed."
            } catch (e: Exception) {
                error = e.message ?: "The upload failed."
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                working = false
                test.testSha256 = sha
                if (error.isBlank()) {
                    test.uploaded = true
                    test.uploadError = ""
                    confirmStartedMs = System.currentTimeMillis()
                    go(7)
                } else {
                    test.uploaded = false
                    test.uploadError = error
                    stepError = error
                    if (step == 6) show()
                }
            }
        }
    }

    // ---------- Step 7: the CRM confirms ----------
    private fun showConfirm() {
        ui.title.text = "Confirm with the CRM"
        if (stepError.isNotBlank()) {
            warn("The upload did not reach the CRM. Check the internet connection and try again.")
            say(stepError, R.style.Small)
            action("Upload again") { go(6) }
            action("Finish anyway", outlined = true) { go(8) }
            return
        }
        say("Asking the CRM whether the test recording really arrived. This is the CRM's answer, not this app's guess.")
        say("Waiting up to 60 seconds.", R.style.Small)
    }

    private fun confirmOnce() {
        val sha = test.testSha256
        val api = api()
        if (sha == null || api == null) { stepError = "The test file's fingerprint is missing."; show(); return }
        if (working) return
        working = true
        background.execute {
            var received = false
            var error = ""
            try { received = api.testStatus(sha).optBoolean("received") } catch (e: Exception) { error = e.message ?: "The CRM could not be reached." }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                working = false
                if (step != 7) return@runOnUiThread
                if (received) { test.serverConfirmed = true; go(8) }
                else if (System.currentTimeMillis() - confirmStartedMs > 60_000) {
                    test.serverConfirmed = false
                    stepError = error.ifBlank { "The CRM says it does not have the test file." }
                    show()
                }
            }
        }
    }

    // ---------- Step 8: the result ----------
    private fun showResult() {
        ui.title.text = "Result"
        val v = verdict
        if (v == null) {
            if (stepError.isNotBlank()) {
                warn("The result could not be sent to the CRM, so this phone is not marked as tested. Nothing is shown as working.")
                say(stepError, R.style.Small)
                action("Try again") { stepError = ""; show() }
                action("Close", outlined = true) { store.wizardState = ""; finish() }
                return
            }
            say("Sending what the test found to the CRM, and asking for its verdict.")
            if (!working) sendReport()
            return
        }
        val status = v.optString("status")
        add(Ui.coloured(this, Compat.statusLabel(status, test.serverConfirmed), when (status) { "compatible" -> R.color.good; "partial" -> R.color.warn; else -> R.color.bad }, 4).apply {
            setTextAppearance(R.style.Big)
            setTextColor(getColor(when (status) { "compatible" -> R.color.good; "partial" -> R.color.warn; else -> R.color.bad }))
        })
        say(Compat.statusMeaning(status, test.serverConfirmed), top = 4)
        say("Why the CRM says so:", R.style.Small, 12)
        val reasons = v.optJSONArray("reasons") ?: JSONArray()
        for (i in 0 until reasons.length()) say("• ${reasons.optString(i)}", top = 2)

        // The exact reason from this phone's side, when recordings did not get through.
        if (status != "compatible") {
            val exact = when {
                !test.callSeen && !info.canReadCalls() -> "The Call logs permission is not allowed, so this phone cannot send its call list."
                !test.callSeen -> "No answered test call was seen in this phone's call list."
                !test.recordingFound && !(info.canReadAudio() || info.canReadFolder()) -> "This app is not allowed to look for recordings: the audio permission is off and no folder was chosen."
                !test.recordingFound -> "This phone made the call but no recording file can be read by other apps. Either auto-record is off in the Phone app, or the Phone app keeps recordings private. " +
                    "To get recordings, use a phone model that saves them to shared storage."
                !test.uploaded -> "The recording was found but the upload failed: ${test.uploadError}"
                !test.serverConfirmed -> "The recording was sent, but the CRM did not confirm that it arrived."
                else -> ""
            }
            if (exact.isNotBlank()) { say("What stopped it on this phone:", R.style.Small, 12); warn(exact, 2) }
        }
        Compat.knownModelWarning(info).takeIf { it.isNotBlank() }?.let {
            warn(it, 12)
            if (status == "compatible") warn("If you opened or saved the test recording by hand, this result does not mean automatic sync will work on this model.", 4)
        }

        say("The checks:", R.style.Small, 12)
        val checks = Compat.checks(info, test)
        for (i in 0 until checks.length()) {
            val c = checks.getJSONObject(i)
            val ok = c.optBoolean("ok")
            add(Ui.coloured(this, "${if (ok) "Yes" else "No"}: ${Compat.CHECK_LABELS[c.optString("key")]}", if (ok) R.color.good else R.color.bad, 6))
            say(c.optString("detail"), R.style.Small, 0)
        }
        say("Your admin can see this report in the CRM, under Calls, Phones.", R.style.Small, 12)
        action("Done") { store.wizardState = ""; finish() }
        action("Open Diagnostics to share the report", outlined = true) { startActivity(Intent(this, DiagnosticsActivity::class.java)); finish() }
        action("Run the test again", outlined = true) { restart() }
    }

    private fun restart() {
        verdict = null; call = null; recording = null; testStartedMs = 0; searchStartedMs = 0; searchRounds = 0; noCallList = false; unansweredSeen = false
        test.callSeen = false; test.recordingFound = false; test.uploaded = false; test.serverConfirmed = false; test.testSha256 = null
        test.uploadError = ""; test.notes = ""; test.detectionDelaySeconds = null; test.recordingSource = "none"; test.recordingFolder = ""; test.recordingFormat = ""
        go(1)
    }

    private fun sendReport() {
        val api = api() ?: return
        working = true
        val body = Compat.report(info, test)
        val beat = info.heartbeat("wizard", queue)
        background.execute {
            var answer: JSONObject? = null
            var error = ""
            try {
                // A health report first, so the CRM's phone list is up to date when the verdict is made.
                try { SyncWorker.applyHeartbeat(this, store, api.heartbeat(beat), beat.optBoolean("notice_ack")) } catch (e: ApiError) { if (e.signedOut) throw e }
                answer = api.compat(JSONObject(body.toString()))
            } catch (e: Exception) {
                error = e.message ?: "The CRM could not be reached."
            }
            Compat.save(store, body, answer, error)
            answer?.optString("status")?.takeIf { it.isNotBlank() }?.let { store.compatStatus = it }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                working = false
                verdict = answer
                stepError = error
                store.wizardState = ""
                if (step == 8) show()
                // A normal sync now, so the test call and its recording take their usual path too.
                Jobs.runNow(this, "wizard")
            }
        }
    }

    // ---------- The clock: what each waiting step does while the screen is open ----------
    private fun tick() {
        handler.removeCallbacksAndMessages(null)
        if (!resumed || isFinishing) return
        when (step) {
            4 -> if (testStartedMs > 0 && call == null) {
                if (lookForCall()) { go(5); return }
                // Draw again only when what the screen says has changed, so buttons do not jump under a finger.
                val state = "$unansweredSeen|${System.currentTimeMillis() - testStartedMs > 3 * 60_000}|${info.canReadCalls()}"
                if (state != drawn) { drawn = state; show() }
                handler.postDelayed({ tick() }, 5_000)
            }
            5 -> if (recording == null && (info.canReadAudio() || info.canReadFolder())) {
                if (searchStartedMs == 0L) searchStartedMs = System.currentTimeMillis()
                if (System.currentTimeMillis() - searchStartedMs < SEARCH_MS) {
                    searchOnce() // moves to step 6 by itself when the file is found
                    show()
                    handler.postDelayed({ tick() }, 15_000)
                } else show()
            }
            7 -> if (stepError.isBlank()) {
                confirmOnce()
                handler.postDelayed({ tick() }, 5_000)
            }
        }
    }

    private fun api(): Api? {
        val token = store.token
        if (token == null) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return null }
        return try { Api(store.server, token) } catch (e: ApiError) { null }
    }

    companion object {
        private const val SEARCH_MS = 3 * 60_000L
    }
}
