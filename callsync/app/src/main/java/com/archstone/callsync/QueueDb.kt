package com.archstone.callsync

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One recording file the phone has seen, and how far it has got. */
data class Upload(
    val key: String,
    val uri: String,
    val name: String,
    val size: Long,
    val modifiedMs: Long,
    val mime: String,
    val sha256: String?,
    val recStartedMs: Long,
    val durationMs: Long,
    val callStartedMs: Long,
    val callType: String,
    val callNumber: String,
    val callDuration: Int,
    val state: String,
    val attempts: Int,
    val lastError: String,
    val nextAttemptMs: Long,
    val serverId: Long,
    val parked: Boolean,
    val test: Boolean,
    val createdMs: Long,
    val updatedMs: Long,
) {
    val hasCall get() = callStartedMs > 0 && (callType == "incoming" || callType == "outgoing")
}

/**
 * The upload queue. It is a small database on the phone, so it survives the app being closed,
 * the phone restarting and the internet going away. It only remembers files; it never changes or deletes them.
 *
 * States: found (seen, not yet asked about), wanted (the CRM wants it), retry (a temporary fault, try again later),
 * done (the CRM has it and checked it), skipped (the CRM does not need it), failed (will not work without a person).
 */
class QueueDb private constructor(context: Context) : SQLiteOpenHelper(context, "callsync_queue.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS uploads (
                 key TEXT PRIMARY KEY,
                 uri TEXT NOT NULL,
                 name TEXT NOT NULL DEFAULT '',
                 size INTEGER NOT NULL DEFAULT 0,
                 modified_ms INTEGER NOT NULL DEFAULT 0,
                 mime TEXT NOT NULL DEFAULT '',
                 sha256 TEXT,
                 rec_started_ms INTEGER NOT NULL DEFAULT 0,
                 duration_ms INTEGER NOT NULL DEFAULT 0,
                 call_started_ms INTEGER NOT NULL DEFAULT 0,
                 call_type TEXT NOT NULL DEFAULT '',
                 call_number TEXT NOT NULL DEFAULT '',
                 call_duration INTEGER NOT NULL DEFAULT 0,
                 state TEXT NOT NULL DEFAULT 'found',
                 attempts INTEGER NOT NULL DEFAULT 0,
                 last_error TEXT NOT NULL DEFAULT '',
                 next_attempt_ms INTEGER NOT NULL DEFAULT 0,
                 server_id INTEGER NOT NULL DEFAULT 0,
                 parked INTEGER NOT NULL DEFAULT 0,
                 test INTEGER NOT NULL DEFAULT 0,
                 created_ms INTEGER NOT NULL DEFAULT 0,
                 updated_ms INTEGER NOT NULL DEFAULT 0
               )""",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_uploads_state ON uploads(state, next_attempt_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 of this table is the only one so far. Later versions must add to it, never drop it.
    }

    fun known(key: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM uploads WHERE key = ?", arrayOf(key)).use { it.moveToFirst() }

    /** Remembers a newly seen file. Does nothing if it is already in the queue. */
    fun addFound(rec: Recording, recStartedMs: Long, call: CallEntry?, test: Boolean = false, key: String = rec.key) {
        val now = System.currentTimeMillis()
        val v = ContentValues().apply {
            put("key", key)
            put("uri", rec.uri.toString())
            put("name", rec.name)
            put("size", rec.size)
            put("modified_ms", rec.modifiedMs)
            put("mime", rec.mime)
            put("rec_started_ms", recStartedMs)
            put("duration_ms", rec.durationMs ?: 0)
            put("call_started_ms", call?.startMs ?: 0)
            put("call_type", call?.type ?: "")
            put("call_number", call?.number ?: "")
            put("call_duration", call?.durationSec ?: 0)
            put("state", "found")
            put("test", if (test) 1 else 0)
            put("created_ms", now)
            put("updated_ms", now)
        }
        writableDatabase.insertWithOnConflict("uploads", null, v, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Files that version 1 of the app had already dealt with. */
    fun addHandled(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (k in keys) {
                val v = ContentValues().apply {
                    put("key", k); put("uri", k.substringBefore('|')); put("state", "done"); put("created_ms", now); put("updated_ms", now)
                }
                db.insertWithOnConflict("uploads", null, v, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun get(key: String): Upload? = query("SELECT * FROM uploads WHERE key = ?", arrayOf(key)).firstOrNull()

    /** Files not yet asked about. */
    fun found(limit: Int): List<Upload> =
        query("SELECT * FROM uploads WHERE state = 'found' AND test = 0 ORDER BY modified_ms LIMIT $limit", emptyArray())

    /** Files ready to upload now, oldest first. */
    fun due(nowMs: Long, limit: Int): List<Upload> =
        query("SELECT * FROM uploads WHERE test = 0 AND (state = 'wanted' OR (state = 'retry' AND next_attempt_ms <= ?)) ORDER BY modified_ms LIMIT $limit", arrayOf(nowMs.toString()))

    fun dueCount(nowMs: Long): Int =
        count("test = 0 AND (state = 'wanted' OR (state = 'retry' AND next_attempt_ms <= $nowMs))")

    /** The earliest time a waiting retry may run, or 0 when none is waiting. */
    fun nextRetryMs(): Long =
        readableDatabase.rawQuery("SELECT MIN(next_attempt_ms) FROM uploads WHERE state = 'retry' AND test = 0", null).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0 }

    /** Waiting = seen but not finished. Failed = needs a person. */
    fun pendingCount() = count("test = 0 AND state IN ('found', 'wanted', 'retry')")
    fun failedCount() = count("test = 0 AND state = 'failed'")
    fun hasCall(callStartedMs: Long) = count("call_started_ms = $callStartedMs") > 0

    fun waiting(limit: Int = 50): List<Upload> =
        query("SELECT * FROM uploads WHERE test = 0 AND state IN ('found', 'wanted', 'retry') ORDER BY modified_ms DESC LIMIT $limit", emptyArray())

    fun failed(limit: Int = 50): List<Upload> =
        query("SELECT * FROM uploads WHERE test = 0 AND state = 'failed' ORDER BY updated_ms DESC LIMIT $limit", emptyArray())

    /** Faults to report to the CRM: files that failed for good, and files still being retried after an error. */
    fun troubled(limit: Int = 20): List<Upload> =
        query("SELECT * FROM uploads WHERE test = 0 AND (state = 'failed' OR (state = 'retry' AND last_error != '')) ORDER BY updated_ms DESC LIMIT $limit", emptyArray())

    fun doneCount() = count("test = 0 AND state = 'done'")
    fun skippedCount() = count("test = 0 AND state = 'skipped'")

    fun setSha(key: String, sha: String) = update(key) { put("sha256", sha) }

    /** The fingerprint is worked out again next time, in case the file changed. */
    fun clearSha(key: String) = update(key) { putNull("sha256") }

    fun setWanted(key: String) = update(key) { put("state", "wanted"); put("last_error", ""); put("next_attempt_ms", 0) }

    fun setDone(key: String, serverId: Long, parked: Boolean) =
        update(key) { put("state", "done"); put("server_id", serverId); put("parked", if (parked) 1 else 0); put("last_error", "") }

    fun setSkipped(key: String, reason: String) = update(key) { put("state", "skipped"); put("last_error", reason.take(200)) }

    fun setFailed(key: String, error: String) = update(key) { put("state", "failed"); put("last_error", error.take(200)) }

    /**
     * A temporary fault. Tries again after 1, 5, 15, 60 and 180 minutes, then every 6 hours.
     * After about 7 days of that it stops and waits for a person to tap Retry.
     */
    fun setRetry(key: String, error: String): Boolean {
        val row = get(key) ?: return false
        val attempts = row.attempts + 1
        if (attempts > MAX_ATTEMPTS) {
            setFailed(key, "$error (stopped after 7 days of trying)")
            return false
        }
        val minutes = backoffMinutes(attempts)
        update(key) {
            put("state", "retry"); put("attempts", attempts); put("last_error", error.take(200))
            put("next_attempt_ms", System.currentTimeMillis() + minutes * 60_000L)
        }
        return true
    }

    /** The file changed after it was seen. Forget this entry; the next scan picks the file up afresh. */
    fun forget(key: String) {
        writableDatabase.delete("uploads", "key = ?", arrayOf(key))
    }

    /** Manual retry: failed files start again from the beginning, and waiting retries run now. */
    fun retryAll(): Int {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        val failed = ContentValues().apply { put("state", "found"); put("attempts", 0); put("last_error", ""); put("next_attempt_ms", 0); put("updated_ms", now) }
        val a = db.update("uploads", failed, "state = 'failed' AND test = 0", null)
        val waiting = ContentValues().apply { put("next_attempt_ms", 0); put("updated_ms", now) }
        val b = db.update("uploads", waiting, "state = 'retry' AND test = 0", null)
        return a + b
    }

    fun retryOne(key: String) {
        val row = get(key) ?: return
        if (row.state == "failed") update(key) { put("state", "found"); put("attempts", 0); put("last_error", ""); put("next_attempt_ms", 0) }
        else if (row.state == "retry") update(key) { put("next_attempt_ms", 0) }
    }

    /** Finished entries are kept 30 days as the "already handled" list, then removed. Files on the phone are never touched. */
    fun prune() {
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
        writableDatabase.delete("uploads", "state IN ('done', 'skipped') AND updated_ms < ?", arrayOf(cutoff.toString()))
        // Entries made by the set-up test are only a record of the test. They go after 7 days.
        val testCutoff = System.currentTimeMillis() - 7L * 86_400_000L
        writableDatabase.delete("uploads", "test = 1 AND updated_ms < ?", arrayOf(testCutoff.toString()))
    }

    private fun count(where: String): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM uploads WHERE $where", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun update(key: String, fill: ContentValues.() -> Unit) {
        val v = ContentValues().apply { fill(); put("updated_ms", System.currentTimeMillis()) }
        writableDatabase.update("uploads", v, "key = ?", arrayOf(key))
    }

    private fun query(sql: String, args: Array<String>): List<Upload> {
        val out = mutableListOf<Upload>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out.add(row(c))
        }
        return out
    }

    private fun row(c: Cursor): Upload {
        fun s(name: String) = c.getString(c.getColumnIndexOrThrow(name)) ?: ""
        fun l(name: String) = c.getLong(c.getColumnIndexOrThrow(name))
        val shaIndex = c.getColumnIndexOrThrow("sha256")
        return Upload(
            key = s("key"), uri = s("uri"), name = s("name"), size = l("size"), modifiedMs = l("modified_ms"), mime = s("mime"),
            sha256 = if (c.isNull(shaIndex)) null else c.getString(shaIndex),
            recStartedMs = l("rec_started_ms"), durationMs = l("duration_ms"), callStartedMs = l("call_started_ms"),
            callType = s("call_type"), callNumber = s("call_number"), callDuration = l("call_duration").toInt(),
            state = s("state"), attempts = l("attempts").toInt(), lastError = s("last_error"), nextAttemptMs = l("next_attempt_ms"),
            serverId = l("server_id"), parked = l("parked") == 1L, test = l("test") == 1L, createdMs = l("created_ms"), updatedMs = l("updated_ms"),
        )
    }

    companion object {
        private val BACKOFF_MINUTES = listOf(1, 5, 15, 60, 180)
        /** 5 quick tries (about 4 hours) and then one every 6 hours for the rest of 7 days. */
        const val MAX_ATTEMPTS = 32

        /** Minutes to wait before try number attempts + 1. */
        fun backoffMinutes(attempts: Int): Int = BACKOFF_MINUTES.getOrElse(attempts - 1) { 360 }

        @Volatile private var instance: QueueDb? = null

        fun get(context: Context): QueueDb =
            instance ?: synchronized(this) { instance ?: QueueDb(context.applicationContext).also { instance = it } }
    }
}
