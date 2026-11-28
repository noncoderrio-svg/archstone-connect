package com.archstone.callsync

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class CallEntry(val number: String, val startMs: Long, val durationSec: Int, val type: String)

data class Recording(val uri: Uri, val name: String, val size: Long, val modifiedMs: Long, val durationMs: Long?, val mime: String, val folder: String) {
    /** Unique enough to remember this file without reading it again. */
    val key get() = "$uri|$size|$modifiedMs"
}

/**
 * Finds the phone's calls and the recordings its own dialer made. Only reads; never deletes or changes anything.
 * Recordings come from Android's audio library (folders whose path mentions calls) and from a folder the employee chose.
 */
class Finder(private val context: Context) {
    fun canReadCalls() = granted(Manifest.permission.READ_CALL_LOG)
    fun canReadAudio() = granted(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)
    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun calls(sinceMs: Long): List<CallEntry> {
        if (!canReadCalls()) return emptyList()
        val out = mutableListOf<CallEntry>()
        val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE)
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, "${CallLog.Calls.DATE} >= ?", arrayOf(sinceMs.toString()), "${CallLog.Calls.DATE} DESC")?.use { c ->
            while (c.moveToNext() && out.size < 1000) {
                val type = when (c.getInt(3)) {
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.MISSED_TYPE -> "missed"
                    CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> "rejected"
                    else -> continue
                }
                out.add(CallEntry(c.getString(0) ?: "", c.getLong(1), c.getInt(2), type))
            }
        }
        return out
    }

    fun recordings(sinceMs: Long, folder: String?): List<Recording> {
        val found = LinkedHashMap<String, Recording>()
        if (canReadAudio()) fromLibrary(sinceMs).forEach { found[it.name + it.size] = it }
        if (folder != null) fromFolder(Uri.parse(folder), sinceMs).forEach { found.putIfAbsent(it.name + it.size, it) }
        return found.values.sortedBy { it.modifiedMs }
    }

    private fun fromLibrary(sinceMs: Long): List<Recording> {
        val out = mutableListOf<Recording>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val pathColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Audio.Media.DURATION, MediaStore.MediaColumns.MIME_TYPE, pathColumn)
        context.contentResolver.query(base, projection, "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?", arrayOf((sinceMs / 1000).toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(6) ?: ""
                val name = c.getString(1) ?: continue
                // Only files the phone filed as call recordings, never music or voice notes.
                if (!looksLikeCallRecording(path, name)) continue
                out.add(Recording(ContentUris.withAppendedId(base, c.getLong(0)), name, c.getLong(2), c.getLong(3) * 1000,
                    c.getLong(4).takeIf { it > 0 }, c.getString(5) ?: "audio/mp4", path.substringBeforeLast('/').ifBlank { path }))
            }
        }
        return out
    }

    private fun fromFolder(tree: Uri, sinceMs: Long): List<Recording> {
        val root = try { DocumentFile.fromTreeUri(context, tree) } catch (e: Exception) { null } ?: return emptyList()
        val out = mutableListOf<Recording>()
        fun walk(dir: DocumentFile, depth: Int) {
            for (f in dir.listFiles()) {
                if (f.isDirectory && depth < 2) walk(f, depth + 1)
                else if (f.isFile && f.lastModified() >= sinceMs && isAudio(f.name ?: "", f.type)) {
                    out.add(Recording(f.uri, f.name ?: "recording", f.length(), f.lastModified(), null, f.type ?: "audio/mp4", root.name ?: "chosen folder"))
                }
            }
        }
        walk(root, 0)
        return out
    }

    companion object {
        private val AUDIO_EXT = Regex("\\.(m4a|mp3|amr|aac|3gp|wav|ogg|opus)$", RegexOption.IGNORE_CASE)

        fun looksLikeCallRecording(path: String, name: String): Boolean {
            val p = path.lowercase(Locale.ROOT)
            return p.contains("call") || p.contains("call_rec") || name.lowercase(Locale.ROOT).startsWith("call")
        }

        fun isAudio(name: String, type: String?) = type?.startsWith("audio/") == true || AUDIO_EXT.containsMatchIn(name)

        /** Dialers put the call time in the file name. These are the common patterns. */
        private val STAMPS = listOf(
            Regex("(20\\d{2})(\\d{2})(\\d{2})[_-]?(\\d{2})(\\d{2})(\\d{2})") to "yyyyMMddHHmmss", // Xiaomi, many others
            Regex("(?<!\\d)(\\d{2})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})(?!\\d)") to "yyMMddHHmmss", // Samsung
        )

        fun timeFromName(name: String): Long? {
            for ((pattern, format) in STAMPS) {
                val m = pattern.find(name) ?: continue
                val digits = m.groupValues.drop(1).joinToString("")
                val parser = SimpleDateFormat(format, Locale.ROOT).apply { timeZone = TimeZone.getDefault(); isLenient = false }
                val t = try { parser.parse(digits)?.time } catch (e: Exception) { null } ?: continue
                if (t in 1_600_000_000_000L..System.currentTimeMillis() + 86_400_000L) return t
            }
            return null
        }

        /** The outgoing call this recording belongs to: its start time is close to the time in the file. */
        fun matchCall(rec: Recording, calls: List<CallEntry>): CallEntry? {
            val named = timeFromName(rec.name)
            val estimate = named ?: (rec.durationMs?.let { rec.modifiedMs - it } ?: rec.modifiedMs)
            return calls.filter { it.type == "outgoing" }
                .filter { c ->
                    val end = c.startMs + c.durationSec * 1000L
                    kotlin.math.abs(c.startMs - estimate) < 3 * 60_000 || (rec.modifiedMs in c.startMs..end + 3 * 60_000)
                }
                .minByOrNull { kotlin.math.abs(it.startMs - estimate) }
        }

        fun digitsOf(name: String) = Regex("\\+?\\d[\\d\\s-]{8,}\\d").find(name)?.value
    }
}
