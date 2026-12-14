package com.archstone.callsync

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** One row of the phone's own call list. */
data class CallEntry(val id: Long, val number: String, val startMs: Long, val durationSec: Int, val type: String, val simId: String, val name: String = "") {
    /** A real conversation: an incoming or outgoing call that was picked up. Only these can have a recording. */
    val answered get() = durationSec > 0 && (type == "incoming" || type == "outgoing")
    val endMs get() = startMs + durationSec * 1000L
}

/** What one read of the call list found. */
class CallRead(val calls: List<CallEntry>, val skippedTypes: Int)

/** An audio file the phone's own dialer saved. source is "mediastore" (the phone's audio library) or "folder" (the chosen folder). */
data class Recording(val uri: Uri, val name: String, val size: Long, val modifiedMs: Long, val durationMs: Long?, val mime: String, val folder: String, val source: String) {
    /** Unique enough to remember this file without reading it again. */
    val key get() = "$uri|$size|$modifiedMs"
}

/**
 * Finds the phone's calls and the recordings its own dialer made. It only reads. It never records,
 * never deletes and never changes anything. Recordings come from two places Android allows:
 * the phone's audio library (with the audio permission) and a folder the employee chose in the system folder picker.
 */
class Finder(private val context: Context) {
    fun canReadCalls() = granted(Manifest.permission.READ_CALL_LOG)
    fun canReadAudio() = granted(audioPermission())
    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    /** True when the chosen folder is still readable. Android can take the grant back, for example after the folder is deleted. */
    fun canReadFolder(folder: String?): Boolean {
        if (folder.isNullOrBlank()) return false
        return context.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == folder }
    }

    /** True when at least one of the chosen folders is still readable. */
    fun canReadAnyFolder(folders: List<String>): Boolean = folders.any { canReadFolder(it) }

    /** The phone's calls from sinceMs on, oldest first. */
    fun calls(sinceMs: Long): CallRead {
        if (!canReadCalls()) return CallRead(emptyList(), 0)
        return try {
            readCalls(sinceMs, true)
        } catch (e: SecurityException) {
            CallRead(emptyList(), 0)
        } catch (e: Exception) {
            // A few phones do not have the SIM column. Read without it.
            try { readCalls(sinceMs, false) } catch (e2: Exception) { CallRead(emptyList(), 0) }
        }
    }

    private fun readCalls(sinceMs: Long, withSim: Boolean): CallRead {
        val out = mutableListOf<CallEntry>()
        var skipped = 0
        // CACHED_NAME is the contact name the Phone app saved with the call. It needs no contacts permission; it helps pair a file named after the contact.
        val projection = mutableListOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE, CallLog.Calls.CACHED_NAME)
        if (withSim) projection.add(CallLog.Calls.PHONE_ACCOUNT_ID)
        // Read newest first. If a very busy phone has more rows than the limit, it is the oldest that are left out, never the newest.
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection.toTypedArray(), "${CallLog.Calls.DATE} >= ?", arrayOf(sinceMs.toString()), "${CallLog.Calls.DATE} DESC")?.use { c ->
            while (c.moveToNext() && out.size < MAX_CALLS) {
                val type = when (c.getInt(4)) {
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.MISSED_TYPE -> "missed"
                    CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> "rejected"
                    // Voicemail, calls answered on another device, and maker-specific types are not sent.
                    else -> { skipped++; continue }
                }
                val account = if (withSim) c.getString(6) else null
                val name = try { c.getString(5) ?: "" } catch (e: Exception) { "" }
                out.add(CallEntry(c.getLong(0), c.getString(1) ?: "", c.getLong(2), c.getInt(3).coerceIn(0, 36000), type, simTag(account), name.take(80)))
            }
        }
        out.reverse() // oldest first, as the rest of the app expects
        return CallRead(out, skipped)
    }

    /** Every readable audio file that could be a call recording, changed since sinceMs. Oldest first. */
    fun recordings(sinceMs: Long, folder: String?): List<Recording> = recordings(sinceMs, listOfNotNull(folder?.takeIf { it.isNotBlank() }), emptySet())

    /**
     * Every readable audio file that could be a call recording, changed since sinceMs, oldest first.
     * folders: the folders the employee chose (system folder picker), each read on its own.
     * libraryFolders: extra folders (relative paths such as "Recordings/Call") whose files in the audio library count
     * even when the folder's name does not say "call", because the folder search or the employee picked them.
     */
    fun recordings(sinceMs: Long, folders: List<String>, libraryFolders: Set<String>): List<Recording> {
        val found = LinkedHashMap<String, Recording>()
        if (canReadAudio()) {
            // The permission may just have been removed, or this phone's audio library may refuse the question. Neither may stop the sync.
            try { fromLibrary(sinceMs, libraryFolders).forEach { found[it.name + it.size] = it } } catch (e: Exception) { }
        }
        for (folder in folders.distinct()) {
            if (!canReadFolder(folder)) continue
            try { folderFiles(Uri.parse(folder), sinceMs).forEach { found.putIfAbsent(it.name + it.size, it) } } catch (e: Exception) { /* the folder is gone */ }
        }
        return found.values.sortedBy { it.modifiedMs }
    }

    /** Every audio file in the audio library changed since sinceMs, call recording or not, for the folder search. Never music players' own data. */
    fun audioRows(sinceMs: Long, limit: Int = 20_000): List<AudioRow> {
        if (!canReadAudio()) return emptyList()
        val out = mutableListOf<AudioRow>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val q = Build.VERSION.SDK_INT >= 29
        val projection = if (q) arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Audio.Media.DURATION,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.VOLUME_NAME)
        else arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Audio.Media.DURATION, MediaStore.MediaColumns.DATA)
        try {
            context.contentResolver.query(base, projection, "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?", arrayOf((sinceMs / 1000).toString()), null)?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val name = c.getString(0) ?: continue
                    val (volume, folder) = if (q) FolderPaths.volumeLabel(c.getString(4)) to FolderPaths.clean(c.getString(3) ?: "")
                    else FolderPaths.fromAbsolute((c.getString(3) ?: "").substringBeforeLast('/'))
                    out.add(AudioRow(folder, name, c.getLong(1) * 1000, c.getLong(2).takeIf { it > 0 }, volume))
                }
            }
        } catch (e: Exception) { /* the audio library refused the question */ }
        return out
    }

    private fun fromLibrary(sinceMs: Long, libraryFolders: Set<String> = emptySet()): List<Recording> {
        val extra = libraryFolders.map { FolderPaths.key(it) }.filter { it.isNotBlank() }.toSet()
        val out = mutableListOf<Recording>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val pathColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Audio.Media.DURATION, MediaStore.MediaColumns.MIME_TYPE, pathColumn)
        context.contentResolver.query(base, projection, "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?", arrayOf((sinceMs / 1000).toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(6) ?: ""
                val name = c.getString(1) ?: continue
                val folder = if (Build.VERSION.SDK_INT >= 29) path.trimEnd('/') else path.substringBeforeLast('/')
                // Only files the phone filed as call recordings, never music. The folder is judged without the file name in it.
                // A folder the folder search found (or the employee picked) counts too, whatever its name.
                val relative = if (Build.VERSION.SDK_INT >= 29) FolderPaths.clean(folder) else FolderPaths.fromAbsolute(folder).second
                if (!looksLikeCallRecording(folder, name) && FolderPaths.key(relative) !in extra) continue
                out.add(Recording(ContentUris.withAppendedId(base, c.getLong(0)), name, c.getLong(2), c.getLong(3) * 1000,
                    c.getLong(4).takeIf { it > 0 }, c.getString(5) ?: mimeFromName(name), folder.ifBlank { "audio library" }, "mediastore"))
            }
        }
        return out
    }

    /** The chosen folder and up to two levels of folders inside it. One question to Android per folder, however many files it holds. */
    fun folderFiles(tree: Uri, sinceMs: Long): List<Recording> {
        val out = mutableListOf<Recording>()
        val label = folderLabel(tree.toString())
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        fun walk(folderId: String, depth: Int) {
            val inside = mutableListOf<String>()
            context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId), columns, null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < MAX_FOLDER_FILES) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: "recording"
                    val type = c.getString(2)
                    if (type == Document.MIME_TYPE_DIR) { inside.add(id); continue }
                    if (!isAudio(name, type)) continue
                    // A few storage providers do not say when a file changed. Then the time in its name is used.
                    val modified = if (c.isNull(4) || c.getLong(4) <= 0) timeFromName(name) ?: continue else c.getLong(4)
                    if (modified < sinceMs) continue
                    out.add(Recording(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, if (c.isNull(3)) 0 else c.getLong(3), modified, null,
                        type?.takeIf { it.startsWith("audio/") } ?: mimeFromName(name), label, "folder"))
                }
            }
            if (depth < 2) inside.forEach { walk(it, depth + 1) }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), 0)
        return out
    }

    /** The length of an audio file, read from the file itself. Null when the phone cannot tell. */
    fun durationOf(uri: Uri): Long? {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
        } catch (e: Exception) {
            null
        } finally {
            try { reader.release() } catch (e: Exception) { }
        }
    }

    /** The real size of the file right now. GONE when it is no longer there, UNREADABLE when Android will not let the app open it. */
    fun currentSize(uri: Uri): Long = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: GONE
    } catch (e: java.io.FileNotFoundException) {
        GONE
    } catch (e: Exception) {
        UNREADABLE
    }

    /** The file's fingerprint. The CRM uses it to refuse duplicates and to check the upload arrived whole. */
    fun sha256(uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException("The file could not be opened.")
        input.use {
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = it.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun folderLabel(folder: String?): String {
        if (folder.isNullOrBlank()) return ""
        return Uri.parse(folder).lastPathSegment?.substringAfter(':')?.ifBlank { "Internal storage" } ?: "chosen folder"
    }

    companion object {
        const val GONE = -1L
        const val UNREADABLE = -2L
        private const val MAX_CALLS = 5000
        private const val MAX_FOLDER_FILES = 3000
        private val AUDIO_EXT = Regex("\\.(m4a|mp3|amr|aac|3gp|wav|ogg|opus|awb|flac)$", RegexOption.IGNORE_CASE)

        fun audioPermission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

        /**
         * Folder and file names that different makers' dialers use for call recordings. Never one fixed path.
         * "sound_recorder" alone is not here on purpose: on Xiaomi phones that folder holds the person's own voice notes.
         * Xiaomi call recordings are in its "call_rec" folder, which the word "call" already covers.
         */
        private val FOLDER_HINTS = listOf(
            "call", "phonerecord", "callrecord", "record/call", "recordings/call",
            "call_rec", "voicecall", "recordings/voicecall", "call_recordings",
        )

        fun looksLikeCallRecording(path: String, name: String): Boolean {
            val p = path.lowercase(Locale.ROOT)
            val n = name.lowercase(Locale.ROOT)
            return FOLDER_HINTS.any { p.contains(it) } || n.startsWith("call") || n.contains("call_rec") || n.contains("callrec") || n.contains("phonerecord")
        }

        fun isAudio(name: String, type: String?) = type?.startsWith("audio/") == true || AUDIO_EXT.containsMatchIn(name)

        fun mimeFromName(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "amr" -> "audio/amr"
            "awb" -> "audio/amr-wb"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "aac" -> "audio/aac"
            "3gp" -> "audio/3gpp"
            "flac" -> "audio/flac"
            else -> "audio/mp4"
        }

        /** The file type in plain words, for the compatibility report. */
        fun formatOf(rec: Recording): String {
            val ext = rec.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return listOf(ext, rec.mime).filter { it.isNotBlank() }.joinToString(" ").take(40)
        }

        /** Tells one SIM from the other without sending the SIM's serial: a short one-way fingerprint. */
        fun simTag(accountId: String?): String {
            if (accountId.isNullOrBlank()) return ""
            val hash = MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray(Charsets.UTF_8))
            return hash.take(4).joinToString("") { "%02x".format(it) }
        }

        /** Dialers put the call time in the file name. These are the common patterns, most certain first. */
        private val STAMPS = listOf(
            Regex("(20\\d{2})(\\d{2})(\\d{2})[_-]?(\\d{2})(\\d{2})(\\d{2})") to "yyyyMMddHHmmss", // Xiaomi, many others
            Regex("(?<!\\d)(\\d{2})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})(?!\\d)") to "yyMMddHHmmss", // Samsung
            // "2024-12-13 10-15-30", "2024_12_13_10_15_30", "2024.12.13 10.15.30": Vivo, Motorola, recorder apps
            Regex("(20\\d{2})[-._](\\d{2})[-._](\\d{2})[ _T@-]{1,3}(\\d{2})[-._:](\\d{2})[-._:](\\d{2})") to "yyyyMMddHHmmss",
            Regex("(?<!\\d)(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(?!\\d)") to "yyMMddHHmmss", // "241213101530"
            Regex("(?<!\\d)(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(?!\\d)") to "yyMMddHHmm", // Oppo, Realme: "+919820012345-2412131015"
        )

        /** Where a real date and time sits in the name, and the time it says. A phone number that only looks like a date is not one. */
        private fun stamps(name: String): List<Pair<IntRange, Long>> {
            val out = mutableListOf<Pair<IntRange, Long>>()
            for ((pattern, format) in STAMPS) {
                val parser = SimpleDateFormat(format, Locale.ROOT).apply { timeZone = TimeZone.getDefault(); isLenient = false }
                for (m in pattern.findAll(name)) {
                    val digits = m.groupValues.drop(1).joinToString("")
                    val t = try { parser.parse(digits)?.time } catch (e: Exception) { null } ?: continue
                    if (t in 1_600_000_000_000L..System.currentTimeMillis() + 86_400_000L) out.add(m.range to t)
                }
            }
            return out
        }

        fun timeFromName(name: String): Long? = stamps(name).firstOrNull()?.second

        /** Our best estimate of when the recording began. */
        fun startOf(rec: Recording): Long = startOf(rec.name, rec.modifiedMs, rec.durationMs)

        fun startOf(name: String, modifiedMs: Long, durationMs: Long?): Long = timeFromName(name) ?: (durationMs?.let { modifiedMs - it } ?: modifiedMs)

        /**
         * The answered call this recording belongs to. The time in the file name (or the file's own time)
         * must be within 3 minutes of the call's start, or the file must have been saved during the call
         * or within 3 minutes after it. The nearest call wins. Incoming and outgoing calls both count.
         * A file with no call time in its name must also be no longer than the call plus 2 minutes,
         * so a song or a voice note saved around the time of a call is not taken for that call's recording.
         */
        fun matchCall(rec: Recording, calls: List<CallEntry>): CallEntry? = pair(rec.name, rec.modifiedMs, rec.durationMs, calls)

        fun pair(name: String, modifiedMs: Long, durationMs: Long?, calls: List<CallEntry>): CallEntry? {
            val estimate = startOf(name, modifiedMs, durationMs)
            val named = timeFromName(name) != null
            return calls.filter { it.answered }
                .filter { c -> named || durationMs == null || durationMs <= c.durationSec * 1000L + 2 * 60_000 }
                .filter { c -> kotlin.math.abs(c.startMs - estimate) < 3 * 60_000 || (modifiedMs in c.startMs..c.endMs + 3 * 60_000) }
                .minByOrNull { kotlin.math.abs(it.startMs - estimate) }
        }

        /** A phone number in the file name, if there is one. The date and time in the name are not mistaken for it. */
        fun digitsOf(name: String): String? {
            val chars = name.toCharArray()
            for ((range, _) in stamps(name)) for (i in range) chars[i] = ' '
            val rest = String(chars)
            val found = Regex("\\+?\\d[\\d\\s-]{8,14}\\d").find(rest)?.value ?: return null
            val digits = found.filter { it.isDigit() }
            return if (digits.length in 10..13) (if (found.startsWith("+")) "+$digits" else digits) else null
        }

        /** Stricter than looksLikeCallRecording: used when the call list cannot be read to confirm the file belongs to a call. */
        fun clearlyCallRecording(path: String, name: String) =
            path.lowercase(Locale.ROOT).contains("call") || name.lowercase(Locale.ROOT).contains("call")

        /** Hides anything that looks like a phone number, for text that leaves the app. */
        fun hideNumbers(text: String) = Regex("\\+?\\d[\\d\\s-]{8,}\\d").replace(text, "(number hidden)")
    }
}
