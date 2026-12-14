package com.archstone.callsync

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

/**
 * Moves one file through the queue: fingerprint it, ask the CRM whether it is wanted, upload it,
 * and mark it done only when the CRM says it stored and checked the file. Reads the file; never changes or deletes it.
 */
class Uploader(private val context: Context, private val api: Api, private val queue: QueueDb, private val store: Store) {
    private val finder = Finder(context)

    /** True once the CRM could not be reached. Whoever is working through a list stops there, so the other files do not each lose a try. */
    @Volatile var unreachable = false

    /** Step 1: fingerprint the file and ask the CRM. Returns the file's new state. Throws only when the phone is signed out. */
    fun check(row: Upload, test: Boolean = false): String {
        val uri = Uri.parse(row.uri)
        try {
            val size = finder.currentSize(uri)
            if (size < 0) return unreadable(row, size)
            if (size != row.size) { queue.forget(row.key); return "changed" }
            val sha = row.sha256 ?: finder.sha256(uri).also { queue.setSha(row.key, it) }
            val answer = api.check(checkBody(row, sha, test))
            store.lastContactAt = System.currentTimeMillis()
            val reason = answer.optString("reason")
            return when (answer.optString("status")) {
                "wanted" -> { queue.setWanted(row.key); "wanted" }
                "duplicate" -> { queue.setDone(row.key, 0, false); "done" }
                "not_needed" -> { queue.setSkipped(row.key, reason.ifBlank { "The CRM does not need this recording." }); "skipped" }
                "too_large" -> { queue.setFailed(row.key, reason.ifBlank { "This recording is too large." }); "failed" }
                "storage_full" -> { queue.setRetry(row.key, reason.ifBlank { "The CRM storage is full. It will be tried again later." }); "retry" }
                else -> { queue.setRetry(row.key, "The CRM gave an answer this app does not understand."); "retry" }
            }
        } catch (e: ApiError) {
            if (e.signedOut) throw e
            if (e.unreachable) unreachable = true
            return if (e.temporary) { queue.setRetry(row.key, e.message ?: "The CRM could not be reached."); "retry" }
            else { queue.setFailed(row.key, e.message ?: "The CRM refused this file."); "failed" }
        } catch (e: FileNotFoundException) {
            queue.setSkipped(row.key, GONE); return "skipped"
        } catch (e: SecurityException) {
            queue.setRetry(row.key, "This file cannot be read right now. Check the app's permissions."); return "retry"
        } catch (e: Exception) {
            queue.setRetry(row.key, e.message ?: "The file could not be read."); return "retry"
        }
    }

    /** Step 2: send the file. Returns the new state. Throws only when the phone is signed out. */
    fun upload(row0: Upload, test: Boolean = false): String {
        var row = row0
        // A file that failed before is asked about again first: it may have arrived after all.
        if (row.state != "wanted" || row.sha256 == null) {
            val state = check(row, test)
            if (state != "wanted") return state
            row = queue.get(row.key) ?: return "changed"
        }
        val uri = Uri.parse(row.uri)
        val sha = row.sha256 ?: return "retry"
        try {
            val size = finder.currentSize(uri)
            if (size < 0) return unreadable(row, size)
            if (size != row.size) { queue.forget(row.key); return "changed" }
            val meta = mapOf(
                "sha256" to sha,
                "started_ms" to row.recStartedMs.toString(),
                "duration_seconds" to durationSeconds(row)?.toString(),
                "number" to numberOf(row),
                "filename" to row.name.take(200),
                "call_started_ms" to if (row.hasCall) row.callStartedMs.toString() else null,
                "call_type" to if (row.hasCall) row.callType else null,
                "call_number" to if (row.hasCall) row.callNumber.take(200) else null,
                "call_duration" to if (row.hasCall) row.callDuration.coerceIn(0, 36000).toString() else null,
                "test" to if (test) "1" else null,
            )
            val result = api.upload(meta, size, row.mime) { context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException() }
            store.lastContactAt = System.currentTimeMillis()
            // Done only when the CRM says it stored the file and its fingerprint matched.
            if (result.optBoolean("verified") && result.optString("sha256") == sha) {
                queue.setDone(row.key, result.optLong("id"), result.optBoolean("parked"))
                if (!test) store.lastRecordingSyncMs = System.currentTimeMillis()
                return "done"
            }
            queue.setRetry(row.key, "The CRM could not confirm the file. It will be sent again.")
            return "retry"
        } catch (e: ApiError) {
            if (e.signedOut) throw e
            if (e.unreachable) unreachable = true
            val message = e.message ?: "The upload failed."
            return when {
                e.status == 422 -> { queue.setSkipped(row.key, message); "skipped" }
                e.status == 413 || e.status == 415 -> { queue.setFailed(row.key, message); "failed" }
                // 400: the file did not arrive whole, so its fingerprint is worked out afresh next time. 507: the CRM is full. Both can pass later.
                e.status == 400 -> { queue.clearSha(row.key); queue.setRetry(row.key, message); "retry" }
                e.temporary || e.status == 507 -> { queue.setRetry(row.key, message); "retry" }
                else -> { queue.setFailed(row.key, message); "failed" }
            }
        } catch (e: FileNotFoundException) {
            queue.setSkipped(row.key, GONE); return "skipped"
        } catch (e: SecurityException) {
            queue.setRetry(row.key, "This file cannot be read right now. Check the app's permissions."); return "retry"
        } catch (e: Exception) {
            queue.setRetry(row.key, e.message ?: "The upload failed."); return "retry"
        }
    }

    /** The file cannot be opened: either it is gone from the phone (nothing to do), or a permission was removed (try again later). */
    private fun unreadable(row: Upload, size: Long): String {
        val allowed = finder.canReadAudio() || finder.canReadAnyFolder(store.manualFolders)
        if (size == Finder.UNREADABLE || !allowed) {
            queue.setRetry(row.key, "This file cannot be read right now. Check the app's permissions.")
            return "retry"
        }
        queue.setSkipped(row.key, GONE)
        return "skipped"
    }

    private fun durationSeconds(row: Upload): Int? = when {
        row.durationMs > 0 -> (row.durationMs / 1000).toInt().coerceIn(0, 36000)
        row.hasCall -> row.callDuration.coerceIn(0, 36000)
        else -> null
    }

    private fun numberOf(row: Upload): String? =
        (if (row.hasCall) row.callNumber else Finder.digitsOf(row.name))?.take(200)?.ifBlank { null }

    private fun checkBody(row: Upload, sha: String, test: Boolean): JSONObject {
        val body = JSONObject()
            .put("sha256", sha)
            .put("size", row.size)
            .put("started_ms", row.recStartedMs)
            .put("filename", row.name.take(200))
            .put("mime", row.mime.take(100))
        durationSeconds(row)?.let { body.put("duration_seconds", it) }
        numberOf(row)?.let { body.put("number", it) }
        if (test) body.put("test", true)
        if (row.hasCall) {
            body.put("call", JSONObject()
                .put("started_ms", row.callStartedMs)
                .put("type", row.callType)
                .put("number", row.callNumber.take(200))
                .put("duration_seconds", row.callDuration.coerceIn(0, 36000)))
        }
        return body
    }

    companion object {
        const val GONE = "This file is no longer on the phone, so it was not uploaded."
    }
}

/**
 * Sends the waiting recordings, following the admin's rules: Wi-Fi only or any connection,
 * the upload hours, and how many files at once. Android starts it only when the right kind of connection is there.
 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Only one upload run at a time, so no file is ever sent twice at once.
        if (!RUNNING.tryLock()) return@withContext Result.success()
        try { run() } finally { RUNNING.unlock() }
    }

    private fun run(): Result {
        val context = applicationContext
        val store = Store(context)
        val token = store.token ?: return Result.success() // the sync job deals with a sign-in that cannot be read
        if (store.noticeGate) return Result.success()
        val api = try { Api(store.server, token) } catch (e: ApiError) { return Result.failure() }
        val queue = QueueDb.get(context)
        val policy = store.policy
        val info = DeviceInfo(context)

        // The admin's rules. When they say "not now", the queue is left as it is.
        if (!policy.insideUploadHours()) return Result.success()
        if (policy.wifiOnly && info.metered()) return Result.success()

        val rows = queue.due(System.currentTimeMillis(), 200)
        if (rows.isEmpty()) return Result.success()
        val uploader = Uploader(context, api, queue, store)
        val signedOut = AtomicReference<String?>(null)
        val stop = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(policy.concurrentUploads.coerceIn(1, 3))
        for (listed in rows) {
            pool.execute {
                if (stop.get() || isStopped) return@execute
                // The rules can stop being met part-way: Wi-Fi drops, or the upload hours end.
                if (!policy.insideUploadHours() || (policy.wifiOnly && info.metered())) { stop.set(true); return@execute }
                // Never the same file twice at once: an upload left over from an earlier run may still be sending it.
                if (!IN_FLIGHT.add(listed.key)) return@execute
                try {
                    // Read the row again: that earlier upload may have finished it since the list was made.
                    val row = queue.get(listed.key) ?: return@execute
                    if (row.state != "wanted" && row.state != "retry") return@execute
                    uploader.upload(row)
                    // The CRM cannot be reached: stop here, so the other files do not each lose a try for the same fault.
                    if (uploader.unreachable) stop.set(true)
                } catch (e: ApiError) {
                    if (e.signedOut) { signedOut.set(e.message ?: "This phone is signed out. Please sign in again."); stop.set(true) }
                } catch (e: Exception) {
                    queue.setRetry(listed.key, e.message ?: "The upload failed.")
                } finally {
                    IN_FLIGHT.remove(listed.key)
                }
            }
        }
        pool.shutdown()
        // Android gives a background job about 10 minutes. Whatever is not finished stays in the queue.
        try { pool.awaitTermination(9, TimeUnit.MINUTES) } catch (e: InterruptedException) { }
        stop.set(true)

        signedOut.get()?.let { Jobs.signedOutByServer(context, it); return Result.failure() }

        // Tell the person once per new failure, not on every run.
        val failed = queue.failedCount()
        if (failed > store.notifiedFailed) {
            Notifier.show(context, Notifier.UPLOADS, "Some call recordings could not be uploaded", "Open CRM Call Sync, then Diagnostics, to see why and to try again.")
        } else if (failed == 0) {
            Notifier.clear(context, Notifier.UPLOADS)
        }
        store.notifiedFailed = failed
        // Files waiting for another try are picked up when their time comes.
        val now = System.currentTimeMillis()
        val next = queue.nextRetryMs()
        val fromItself = tags.contains(Jobs.UPLOAD_LATER)
        // After "the CRM cannot be reached" the next look waits 5 minutes, not 1, so a CRM that is down is not asked every minute.
        if (queue.dueCount(now) > 0) Jobs.startUploads(context, if (uploader.unreachable) 5 * 60_000L else 60_000L, fromItself)
        else if (next > 0) Jobs.startUploads(context, (next - now).coerceAtLeast(60_000), fromItself)
        return Result.success()
    }

    companion object {
        private val RUNNING = ReentrantLock()
        /** Files being sent right now, by any run in this process. An upload can outlive the run that started it. */
        private val IN_FLIGHT: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}
