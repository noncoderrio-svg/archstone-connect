package com.archstone.callsync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * One pass of the sync:
 *   1. tell the CRM how this phone is doing (and pick up the admin's rules),
 *   2. send the calls the CRM has not accepted yet,
 *   3. look for new recording files and pair each with its call,
 *   4. ask the CRM which of them it wants,
 *   5. start the uploads.
 * Android runs it on a timer, after a call ends, when the internet returns and when "Sync now" is tapped.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { PASS.withLock { pass() } }

    private fun pass(): Result {
        val context = applicationContext
        val store = Store(context)
        val token = store.token
        if (token == null) {
            // Signed in, but the saved sign-in cannot be read back (the phone's key store lost its key).
            // After three syncs like that, say so and ask for a new sign-in, instead of doing nothing for ever.
            if (store.signedIn) {
                store.tokenMisses = store.tokenMisses + 1
                if (store.tokenMisses >= 3) Jobs.signedOutByServer(context, "The sign-in saved on this phone can no longer be read. Please sign in again.")
            }
            return Result.success()
        }
        store.tokenMisses = 0
        if (store.noticeGate) return Result.success() // a new sign-in, or a new person: nothing is sent until "I understand" is tapped
        val api = try { Api(store.server, token) } catch (e: ApiError) { store.lastError = e.message ?: ""; return Result.failure() }
        val queue = QueueDb.get(context)
        val finder = Finder(context)
        val info = DeviceInfo(context)
        val now = System.currentTimeMillis()
        val notes = StringBuilder()
        var retryLater = false
        var fault = ""
        var signedOut = false
        var trigger = inputData.getString("trigger") ?: "periodic"
        if (trigger == "periodic" && store.lastPassOffline) trigger = "connectivity"

        try {
            queue.addHandled(store.takeVersion1Done())
            queue.prune()

            // After a reinstall, ask the CRM where this phone's call list had got to.
            if (store.callCursorMs == 0L && !store.flag("cursor_asked")) {
                val status = api.status()
                store.lastContactAt = System.currentTimeMillis()
                store.callCursorMs = status.optLong("last_call_ms", 0).coerceIn(0, now)
                store.setFlag("cursor_asked", true)
            }

            // The phone's call list for the look-back window. Read once, used for sending and for pairing recordings.
            var policy = store.policy
            val windowStart = now - policy.lookbackDays * DAY
            val rawRead = finder.calls(windowStart)
            val detectedSims = rawRead.calls.mapNotNull { it.simId.takeIf { s -> s.isNotBlank() } }.toSet()
            if (detectedSims.isNotEmpty()) store.seenSims = store.seenSims + detectedSims
            // Filter out calls on an excluded personal SIM or matching an on-device private number so they never leave the phone.
            val allowedCalls = rawRead.calls.filter { store.allowsSim(it.simId) && !store.isPrivate(it.number) }
            val privateFiltered = rawRead.calls.size - allowedCalls.size
            val read = CallRead(allowedCalls, rawRead.skippedTypes)
            // The mark never sits in the future. A call dated ahead of today (the phone's clock was wrong for a while)
            // would otherwise push it there, and every real call after it would be skipped.
            var cursor = store.callCursorMs
            if (cursor > now) { cursor = now; store.callCursorMs = now }
            store.pendingCalls = read.calls.count { it.startMs > cursor }

            // 1. Health report. The answer carries the admin's rules, the notice, today's numbers and the name to show.
            val beat = info.heartbeat(trigger, queue)
            try {
                applyHeartbeat(context, store, api.heartbeat(beat), beat.optBoolean("notice_ack"))
            } catch (e: ApiError) {
                // A health report the CRM will not read must not stop the calls from being sent. Anything else stops the pass as before.
                if (e.signedOut || e.temporary || e.status !in 400..499) throw e
                fault = "The CRM did not accept this phone's health report: ${e.message}"
            }
            // An admin gave this phone to someone else. Nothing more is sent until the new person has read the notice.
            if (store.noticeGate) throw Paused("This phone was given to ${store.userName.ifBlank { "someone else" }}. Nothing is sent until they open the app and tap I understand.")
            policy = store.policy

            // 2. Calls. Everything from a little before the last accepted call; the CRM drops repeats.
            if (finder.canReadCalls()) {
                store.setFlag("had_call_log", true)
                val since = maxOf(cursor - 6 * HOUR, windowStart)
                var accepted = cursor
                val toSend = read.calls.filter { it.startMs >= since }
                var stored = 0; var refused = 0
                for (chunk in toSend.chunked(200)) {
                    try {
                        stored += api.sendCalls(JSONArray().apply { chunk.forEach { put(callJson(it)) } }, trigger).optInt("stored")
                    } catch (e: ApiError) {
                        if (e.status != 400) throw e
                        // One row the CRM cannot read must not block the rest: send this batch one call at a time.
                        for (c in chunk) {
                            try { stored += api.sendCalls(JSONArray().put(callJson(c)), trigger).optInt("stored") }
                            catch (e2: ApiError) { if (e2.status == 400) refused++ else throw e2 }
                        }
                    }
                    accepted = maxOf(accepted, minOf(chunk.maxOf { it.startMs }, now))
                    store.callCursorMs = accepted
                }
                store.pendingCalls = 0
                store.lastCallSyncMs = System.currentTimeMillis()
                notes.append("Calls on the phone (last ${policy.lookbackDays} days): ${read.calls.size}. Sent: ${toSend.size}. New in the CRM: $stored.\n")
                if (refused > 0) notes.append("Calls the CRM could not read: $refused.\n")
                if (read.skippedTypes > 0) notes.append("Call list rows of other kinds (voicemail and similar), not sent: ${read.skippedTypes}.\n")
                if (!policy.allCalls) notes.append("The CRM is set to keep only calls started from the CRM.\n")
            } else {
                notes.append("Calls: the Call logs permission is not allowed, so no calls can be sent.\n")
            }

            // 3. Recordings the phone's own dialer saved, that this app is allowed to read: the audio library, every chosen folder,
            // and the folder the search found (chosen folders always win over it). See RecordingSetup.
            val setup = RecordingSetup(context)
            val plan = setup.plan()
            val files = finder.recordings(windowStart, plan.pickerFolders, plan.libraryFolders)
            var added = 0; var unpaired = 0; var stillSaving = 0; var policySkipped = 0
            if (privateFiltered > 0) notes.append("Private SIM or private number calls kept on the phone: $privateFiltered.\n")
            // Pair files with calls all at once, best pairs first: one file per call, never one file for two calls.
            // Files already in the queue keep their calls: those calls get no second file.
            // ALL answered calls take part, private ones included: a recording made during a private-SIM or
            // private-number call must pair with that call (and then stay on the phone below), never fall to a
            // neighbouring customer call on time alone.
            val paired: Map<String, CallEntry> = if (finder.canReadCalls()) {
                val facts = files.filter { it.size > 0 && !queue.known(it.key) }.map { FileFacts(it.key, it.name, it.modifiedMs, it.durationMs, it.folder) }
                val taken = rawRead.calls.filter { it.answered && queue.hasCall(it.startMs) }.map { it.startMs }.toSet()
                RecordingMatcher.match(facts, rawRead.calls, taken).matches.associate { it.file.id to it.call }
            } else emptyMap()
            for (rec in files) {
                if (queue.known(rec.key)) continue
                if (rec.size <= 0 || rec.modifiedMs > now - 15_000) { stillSaving++; continue }
                if (!policy.recordingsEnabled) { policySkipped++; continue }
                val fileDigits = Finder.digitsOf(rec.name)
                if (store.isPrivate(fileDigits)) { policySkipped++; continue }
                val call = paired[rec.key]
                if (finder.canReadCalls() && call == null) { unpaired++; continue } // not a call recording, or its call is not in the list yet
                // A private call's file (personal SIM, or a number marked private on this phone) is never queued.
                if (call != null && (!policy.allowsRecording(call.type) || !RecordingPrivacy.allowed(call, store::allowsSim, store::isPrivate))) {
                    policySkipped++
                    continue
                }
                if (!finder.canReadCalls() && rec.source == "mediastore" && !Finder.clearlyCallRecording(rec.folder, rec.name)) continue
                val full = if (rec.durationMs == null) rec.copy(durationMs = finder.durationOf(rec.uri)) else rec
                queue.addFound(full, Finder.startOf(full), call)
                added++
            }
            if (!policy.recordingsEnabled) notes.append("Recording upload is off (admin). Calls still sync.\n")
            val usable = files.filter { queue.known(it.key) }
            val newest = usable.maxByOrNull { it.modifiedMs }
            store.recordingSource = newest?.source ?: "none"
            store.recordingFolder = newest?.folder ?: ""
            store.recordingsSeen = usable.size
            store.answeredSeen = read.calls.count { it.answered }
            files.maxOfOrNull { it.modifiedMs }?.let { if (it > store.newestRecordingMs) store.newestRecordingMs = it }
            // Once a day, and after a phone or app update: is the recordings folder still there, and still getting new files?
            try {
                val health = setup.dailyCheckIfDue(read.calls, files)
                if (health.state == FolderState.STALE || health.state == FolderState.MISSING) notes.append("${health.message}\n")
            } catch (e: Exception) { /* the check must never stop a sync */ }
            when {
                !finder.canReadAudio() && !finder.canReadAnyFolder(store.manualFolders) ->
                    notes.append("Recordings: not allowed. Allow Music and audio, or choose the recordings folder.\n")
                else -> {
                    notes.append("Recording files that belong to a call: ${usable.size}. New this time: $added.\n")
                    if (unpaired > 0) notes.append("Audio files in call folders with no matching answered call: $unpaired (left alone).\n")
                    if (stillSaving > 0) notes.append("Files still being saved: $stillSaving (next time).\n")
                    usable.map { "${if (it.source == "folder") "Chosen folder" else "Audio library"}: ${it.folder}" }.distinct().take(4).forEach { notes.append("$it\n") }
                }
            }

            // 4. Ask the CRM about each new file. Only its fingerprint and call details are sent here, not the audio.
            val uploader = Uploader(context, api, queue, store)
            var asked = 0
            for (row in queue.found(40)) {
                // When the CRM stops answering, stop asking: the other files keep their tries for the next sync.
                if (isStopped || uploader.unreachable) break
                uploader.check(row)
                asked++
            }
            if (asked > 0) notes.append("Asked the CRM about $asked file(s).\n")
            if (uploader.unreachable) {
                notes.append("The CRM stopped answering part-way. The rest waits for the next sync.\n")
                retryLater = true
            }

            // 5. Uploads run as their own job, under the admin's network rule.
            val due = queue.dueCount(System.currentTimeMillis())
            if (due > 0) {
                Jobs.startUploads(context)
                notes.append(when {
                    !policy.insideUploadHours() -> "Waiting to upload: $due. Uploads run ${policy.hoursLabel()}.\n"
                    policy.wifiOnly && info.metered() -> "Waiting to upload: $due. Waiting for Wi-Fi.\n"
                    else -> "Uploading: $due.\n"
                })
            }

            // Some dialers save the file a little after the call. Look again in 2 minutes, at most 3 times per call.
            // Not on a phone the set-up test already showed has no readable recordings: there is nothing to wait for.
            val last = read.calls.lastOrNull { it.answered }
            val hopeless = usable.isEmpty() && (store.compatStatus == "partial" || store.compatStatus == "not_compatible")
            if (last != null && !hopeless && now - last.endMs < 10 * 60_000 && !queue.hasCall(last.startMs) && (finder.canReadAudio() || finder.canReadAnyFolder(store.manualFolders))) {
                if (store.followUpCallMs != last.startMs) { store.followUpCallMs = last.startMs; store.followUpCount = 0 }
                if (store.followUpCount < 3) {
                    store.followUpCount = store.followUpCount + 1
                    Jobs.followUp(context, tags.contains(Jobs.FOLLOW))
                    notes.append("The last call has no recording file yet. Looking again in 2 minutes (try ${store.followUpCount} of 3).\n")
                }
            }

            // Problems a person has to fix.
            if (store.flag("had_call_log") && !finder.canReadCalls()) {
                Notifier.show(context, Notifier.PERMISSION, "Call sync has stopped", "The Call logs permission was removed. Open CRM Call Sync to allow it again.")
            } else {
                Notifier.clear(context, Notifier.PERMISSION)
            }
            if (queue.failedCount() == 0) Notifier.clear(context, Notifier.UPLOADS)
            store.lastPassOffline = uploader.unreachable
        } catch (e: Paused) {
            fault = e.message ?: ""
        } catch (e: ApiError) {
            fault = e.message ?: "Sync failed."
            if (e.signedOut) {
                signedOut = true
                fault = e.message ?: "This phone is signed out. Please sign in again."
                Jobs.signedOutByServer(context, fault)
            } else {
                store.lastPassOffline = e.unreachable
                retryLater = e.temporary
            }
        } catch (e: SecurityException) {
            fault = "A permission was taken away. Open the app to allow it again."
        } catch (e: Exception) {
            fault = "Sync stopped: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            val end = System.currentTimeMillis()
            store.lastSyncAt = end
            store.lastError = fault
            if (fault.isBlank()) store.lastGoodSyncAt = end else notes.append("Problem: $fault\n")
            store.diagnostics = notes.toString()
            if (!signedOut) CallWatch.ensure(context)
        }
        if (signedOut) return Result.failure()
        return if (retryLater) Result.retry() else Result.success()
    }

    private fun callJson(c: CallEntry): JSONObject {
        val j = JSONObject()
            .put("started_ms", c.startMs)
            .put("type", c.type)
            .put("duration_seconds", c.durationSec.coerceIn(0, 36000))
            .put("number", c.number.take(30))
            .put("log_id", c.id.toString())
        if (c.simId.isNotBlank()) j.put("sim_id", c.simId)
        return j
    }

    /** The pass stops here on purpose: the phone has a new holder who has not yet tapped "I understand". */
    private class Paused(message: String) : Exception(message)

    companion object {
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        private val PASS = Mutex()

        /** Saves what the CRM said in its heartbeat answer. Also used by the set-up wizard. */
        fun applyHeartbeat(context: Context, store: Store, answer: JSONObject, sentAck: Boolean) {
            store.lastContactAt = System.currentTimeMillis()
            if (sentAck) store.noticeAckPending = false
            answer.optJSONObject("user")?.let { user ->
                val id = user.optLong("id")
                // An admin gave this phone to someone else. The new person must see the notice themselves,
                // and until they tap "I understand" nothing more is sent, exactly as after a new sign-in.
                val handedOver = id != 0L && store.userId != 0L && id != store.userId
                if (handedOver) { store.noticeAckText = ""; store.noticeAckPending = false; store.noticeToldText = ""; store.noticeGate = true }
                if (id != 0L) store.userId = id
                user.optString("name").takeIf { it.isNotBlank() }?.let { store.userName = it }
                if (handedOver) {
                    Notifier.show(context, Notifier.NOTICE, "This phone has a new user",
                        "An admin assigned this phone to ${store.userName.ifBlank { "someone else" }}. Open CRM Call Sync, read the notice and tap I understand. Nothing is sent until then.")
                }
            }
            answer.optJSONObject("device")?.let { device ->
                if (device.optLong("id") != 0L) store.deviceId = device.optLong("id")
                device.optString("compat_status").takeIf { it.isNotBlank() }?.let { store.compatStatus = it }
            }
            answer.optString("notice").takeIf { it.isNotBlank() }?.let { store.notice = it }
            // A notice that is new or has changed, and that this person has not tapped "I understand" on: tell them once.
            // (After a hand-over the notification above is already showing.)
            if (!store.noticeGate) {
                if (store.noticeAcknowledged) {
                    Notifier.clear(context, Notifier.NOTICE)
                } else if (store.notice.isNotBlank() && store.noticeToldText != store.notice) {
                    Notifier.show(context, Notifier.NOTICE, "Please read the notice about this phone",
                        "The company's notice about calls on this phone is new or has changed. Open CRM Call Sync to read it and tap I understand.")
                    store.noticeToldText = store.notice
                }
            }
            answer.optJSONObject("today")?.let { today ->
                store.callsToday = today.optInt("calls_synced")
                store.recordingsToday = today.optInt("recordings_uploaded")
                store.todayAsOf = System.currentTimeMillis()
            }
            answer.optJSONObject("app")?.let { app ->
                store.updateRequired = app.optBoolean("update_required")
                store.latestVersionName = app.optString("latest_version_name")
                store.latestVersionCode = app.optInt("latest_version_code")
            }
            if (store.updateRequired && !BuildConfig.IN_CRM_APP) { // inside the CRM app, updates come with the CRM app
                Notifier.show(context, Notifier.UPDATE, "Update CRM Call Sync", "Your admin needs a newer version of this app on this phone. Open the app and tap Update this app.")
            } else {
                Notifier.clear(context, Notifier.UPDATE)
            }
            answer.optJSONObject("policy")?.let { fresh ->
                val before = store.policy
                store.policyJson = fresh.toString()
                // New rules from the admin: set the timer and the upload job up again under them.
                if (before.version != store.policy.version) Jobs.applyPolicy(context)
            }
        }
    }
}

/** The background jobs. All of them are ordinary WorkManager jobs: no service keeps running and nothing polls. */
object Jobs {
    const val PERIODIC = "callsync-periodic"
    const val NOW = "callsync-now"
    const val FOLLOW = "callsync-followup"
    const val UPLOAD = "callsync-upload"
    const val UPLOAD_LATER = "callsync-upload-later"
    const val WATCH = "callsync-watch"

    private fun online() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Called after sign-in and whenever the app is opened. Safe to call again and again. */
    fun start(context: Context) {
        schedulePeriodic(context)
        CallWatch.ensure(context)
        // Keeps sync running on phones that freeze background apps (Xiaomi, POCO, Oppo, Vivo, Realme...).
        SyncService.start(context)
    }

    /** The timer: every sync_interval_minutes (15 at least), whenever there is a connection. Android restores it after a restart. */
    fun schedulePeriodic(context: Context) {
        val minutes = Store(context).policy.syncIntervalMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(online())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(workDataOf("trigger" to "periodic"))
            .addTag(PERIODIC)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** One pass as soon as there is a connection. trigger is manual, call_end or wizard. */
    fun runNow(context: Context, trigger: String, delayMs: Long = 0) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(online())
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("trigger" to trigger))
            .addTag(NOW)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /** One more look, 2 minutes after a call whose recording was not on the phone yet. */
    fun followUp(context: Context, fromItself: Boolean) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(online())
            .setInitialDelay(2, TimeUnit.MINUTES)
            .setInputData(workDataOf("trigger" to "call_end"))
            .addTag(FOLLOW)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(FOLLOW, if (fromItself) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Starts the upload job. Android runs it only on Wi-Fi when the admin's rule is "Wi-Fi only", otherwise on any connection.
     * With a delay it is the "try again later" run for files that hit a temporary fault.
     */
    fun startUploads(context: Context, delayMs: Long = 0, fromItself: Boolean = false) {
        val policy = Store(context).policy
        val constraints = Constraints.Builder().setRequiredNetworkType(if (policy.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()
        val later = delayMs > 0
        val builder = OneTimeWorkRequestBuilder<UploadWorker>().setConstraints(constraints).addTag(if (later) UPLOAD_LATER else UPLOAD)
        if (later) builder.setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
        val rule = when {
            !later -> ExistingWorkPolicy.KEEP
            fromItself -> ExistingWorkPolicy.APPEND_OR_REPLACE
            else -> ExistingWorkPolicy.REPLACE
        }
        WorkManager.getInstance(context).enqueueUniqueWork(if (later) UPLOAD_LATER else UPLOAD, rule, builder.build())
    }

    /** The admin changed the rules: the timer and any waiting upload job are set up again under the new ones. */
    fun applyPolicy(context: Context) {
        schedulePeriodic(context)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(UPLOAD)
        wm.cancelUniqueWork(UPLOAD_LATER)
        if (QueueDb.get(context).pendingCount() > 0) startUploads(context)
    }

    fun stopAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        listOf(PERIODIC, NOW, FOLLOW, UPLOAD, UPLOAD_LATER, WATCH).forEach { wm.cancelUniqueWork(it) }
        SyncService.stop(context)
    }

    /** The CRM no longer accepts this phone's sign-in: an admin signed it out, switched it off or unlinked it, or the sign-in expired. */
    fun signedOutByServer(context: Context, message: String) {
        val store = Store(context)
        store.token = null
        store.signOut()
        store.lastError = message
        stopAll(context)
        Notifier.clear(context, Notifier.NOTICE)
        Notifier.show(context, Notifier.SIGNED_OUT, "CRM Call Sync is signed out", "$message Calls and recordings are not being sent until someone signs in again.")
    }
}
