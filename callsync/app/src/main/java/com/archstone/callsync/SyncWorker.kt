package com.archstone.callsync

import android.content.Context
import android.net.ConnectivityManager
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * One pass of the sync: send the call list, then upload any new recording of a call made from the CRM.
 * Android runs it every 15 minutes, after a restart, and whenever "Sync now" is tapped.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = Store(applicationContext)
        val token = store.token ?: return@withContext Result.success()
        val api = try { Api(store.server, token) } catch (e: ApiError) { store.lastError = e.message ?: ""; return@withContext Result.failure() }
        val finder = Finder(applicationContext)
        val now = System.currentTimeMillis()
        var retryLater = false
        val notes = StringBuilder()

        try {
            // 1. The call list: the CRM uses it only for calls made from a lead's Call button.
            val calls = finder.calls(maxOf(store.lastCallSync - 6 * HOUR, now - 3 * DAY))
            calls.chunked(200).forEach { chunk ->
                val list = JSONArray()
                chunk.forEach { c -> list.put(JSONObject().put("started_at", iso(c.startMs)).put("duration_seconds", c.durationSec).put("number", c.number).put("type", c.type)) }
                api.sendCalls(list)
            }
            store.lastCallSync = now
            notes.append("Calls read: ${calls.size}${if (!finder.canReadCalls()) " (no permission)" else ""}\n")

            // 2. Recordings from the last three days that are not handled yet.
            val metered = (applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
            val found = finder.recordings(now - 3 * DAY, store.folderUri)
            val todo = found.filterNot { store.isDone(it.key) }
            store.waiting = todo.size
            notes.append("Recordings found: ${found.size}, new: ${todo.size}\n")
            found.map { it.folder }.distinct().take(4).forEach { notes.append("Folder: $it\n") }
            if (store.wifiOnly && metered && todo.isNotEmpty()) {
                notes.append("Waiting for Wi-Fi to upload.\n")
            } else {
                for (rec in todo) {
                    if (!uploadOne(api, store, finder, rec, calls)) retryLater = true
                    store.waiting = maxOf(0, store.waiting - 1)
                }
            }
            store.lastError = ""
        } catch (e: ApiError) {
            if (e.signedOut) {
                store.signOut()
                store.lastError = "This phone was signed out by the CRM. Please sign in again."
                return@withContext Result.failure()
            }
            store.lastError = e.message ?: "Sync failed."
            retryLater = e.temporary
        } catch (e: SecurityException) {
            store.lastError = "A permission was taken away. Open the app to allow it again."
        } finally {
            store.lastSyncAt = System.currentTimeMillis()
            store.diagnostics = notes.toString()
        }
        if (retryLater) Result.retry() else Result.success()
    }

    /** Returns false when it should be tried again later. */
    private fun uploadOne(api: Api, store: Store, finder: Finder, rec: Recording, calls: List<CallEntry>): Boolean {
        val call = Finder.matchCall(rec, calls)
        // The call list shows no outgoing call at this time: it was an incoming or personal call. Leave it on the phone.
        if (call == null && finder.canReadCalls()) { store.markDone(rec.key); return true }
        val startedAt = iso(call?.startMs ?: Finder.timeFromName(rec.name) ?: (rec.modifiedMs - (rec.durationMs ?: 0)))
        val number = call?.number ?: Finder.digitsOf(rec.name)
        return try {
            val sha = sha256(rec)
            when (api.check(sha, startedAt, number)) {
                "duplicate", "not_needed" -> { store.markDone(rec.key); true }
                else -> {
                    val meta = mapOf(
                        "sha256" to sha, "started_at" to startedAt, "number" to number, "filename" to rec.name,
                        "duration_seconds" to (call?.durationSec ?: rec.durationMs?.let { (it / 1000).toInt() })?.toString(),
                    )
                    api.upload(meta, rec.size, rec.mime) { applicationContext.contentResolver.openInputStream(rec.uri) ?: throw ApiError(0, "The file could not be opened.") }
                    store.markDone(rec.key)
                    store.uploaded = store.uploaded + 1
                    true
                }
            }
        } catch (e: ApiError) {
            if (e.signedOut) throw e
            val attempts = store.recordFailure(rec.key, rec.name, e.message ?: "Upload failed")
            // A refusal (wrong file type, too large) will not change by retrying; a dropped connection will.
            if (!e.temporary || attempts >= 8) { if (!e.temporary) store.markDoneKeepFailure(rec.key); true } else false
        } catch (e: Exception) {
            store.recordFailure(rec.key, rec.name, e.message ?: "The file could not be read.")
            false
        }
    }

    private fun sha256(rec: Recording): String {
        val digest = MessageDigest.getInstance("SHA-256")
        applicationContext.contentResolver.openInputStream(rec.uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        } ?: throw ApiError(-1, "The file could not be opened.")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        private const val PERIODIC = "callsync-periodic"
        private const val NOW = "callsync-now"

        fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        /** Every 15 minutes, on Wi-Fi only if the employee chose that. Survives restarts. */
        fun schedule(context: Context) {
            val wifiOnly = Store(context).wifiOnly
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(NOW)
        }

        const val NOW_NAME = NOW
    }
}
