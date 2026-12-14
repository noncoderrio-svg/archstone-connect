package com.archstone.callsync

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.telecom.TelecomManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One folder in use, for the setup screen's list. uri is set for a chosen folder (it can be removed); null for the found one. */
data class FolderInUse(val label: String, val uri: String?, val manual: Boolean)

/** What one folder holds, shown after the employee picks it ("23 recordings, newest 10 min ago, 5 match your calls"). */
data class FolderInfo(
    val uri: String?,
    val label: String,
    val readable: Boolean,
    val files: Int,
    val newestMs: Long?,
    val newestName: String?,
    /** Files in it that pair with answered calls in the phone's call list (last 30 days). */
    val matchedCalls: Int,
)

/** Everything the "Call recordings" screen shows about folders, read from what this phone remembers. Cheap: no searching. */
data class SetupStatus(
    /** "manual", "auto" or "none". */
    val mode: String,
    val folders: List<FolderInUse>,
    val health: FolderHealth,
    val lastDetection: Detection?,
    val newestRecordingMs: Long?,
    val guide: RecorderGuide,
    val canReadAudio: Boolean,
)

/**
 * The recordings folder, found by itself and chosen by hand. Reads only; never records, never deletes, never asks for
 * "All files access". The audio library (Android 10+) and file paths (Android 9 and older) are searched; a chosen folder
 * is read through the system folder picker's permission on every Android version.
 *
 * The slow calls (detect, inspect, folderInfo, dailyCheckIfDue, resetToAutomatic) read the phone's storage: run them off the main thread.
 */
class RecordingSetup(context: Context) {
    private val app = context.applicationContext
    private val store = Store(app)
    private val finder = Finder(app)

    val brand: Brand = Brand.of(Build.MANUFACTURER, Build.BRAND)

    fun guide(): RecorderGuide = KnownFolders.guide(brand)

    // ---------- Which folders are in use ----------

    /** The storage and relative path of a chosen folder, from its folder picker address. Null when the picker gives no path. */
    fun pathOfTree(uri: String): Pair<String, String>? = try {
        FolderPaths.fromTreeDocumentId(DocumentsContract.getTreeDocumentId(Uri.parse(uri)))
    } catch (e: Exception) {
        null
    }

    /** The folders in use now. Chosen folders always win: with any chosen folder, the found folder is not used. */
    fun plan(): FolderPlan {
        val manual = store.manualFolders
        return FolderPlan.resolve(manual, manual.map { pathOfTree(it) }, store.autoFolder.ifBlank { null }, store.autoFolderVolume)
    }

    fun status(): SetupStatus {
        val plan = plan()
        val folders = if (plan.mode == "manual") plan.pickerFolders.mapIndexed { i, uri -> FolderInUse(plan.labels.getOrElse(i) { "Chosen folder" }, uri, true) }
        else plan.labels.map { FolderInUse(it, null, false) }
        return SetupStatus(plan.mode, folders, savedHealth(), lastDetection(), store.newestRecordingMs.takeIf { it > 0 }, guide(), finder.canReadAudio())
    }

    // ---------- Finding the folder by itself ----------

    /**
     * Searches the audio library (and, on Android 9 and older, the makers' usual folders) for the last 30 days, and scores
     * each folder against the phone's own calls. When the best folder clearly wins it is kept as the found folder.
     * When it does not, the best three are kept for the screen to offer (Detection.sure is false); call useCandidate with the pick.
     */
    fun detect(save: Boolean = true): Detection {
        val now = System.currentTimeMillis()
        val since = now - FolderDetector.LOOKBACK_MS
        val calls = finder.calls(since).calls
        val d = FolderDetector.detect(scanRows(since), calls, brand, now)
        if (save) {
            store.lastDetection = toJson(d).toString()
            store.autoDetectedAt = now
            store.detectStamp = stamp()
            val best = d.best
            if (best != null && d.sure) keepAuto(best.folder, best.volume)
        }
        return d
    }

    /** The employee picked one of the search's candidates. It becomes the found folder (chosen folders still win over it). */
    fun useCandidate(candidate: FolderCandidate) = keepAuto(candidate.folder, candidate.volume)

    private fun keepAuto(folder: String, volume: String) {
        if (FolderPaths.key(folder) != FolderPaths.key(store.autoFolder) || volume != store.autoFolderVolume) store.folderSetAt = System.currentTimeMillis()
        store.autoFolder = FolderPaths.clean(folder)
        store.autoFolderVolume = volume
    }

    /** The last search's result as saved, so the screen shows it without searching again. */
    fun lastDetection(): Detection? = try {
        store.lastDetection.takeIf { it.isNotBlank() }?.let { fromJson(JSONObject(it)) }
    } catch (e: Exception) {
        null
    }

    /** Audio files in the last 30 days, from the audio library and, on Android 9 and older, from the makers' usual folders directly. */
    fun scanRows(sinceMs: Long): List<AudioRow> {
        val rows = finder.audioRows(sinceMs).toMutableList()
        if (Build.VERSION.SDK_INT <= 28 && finder.canReadAudio()) {
            val seen = rows.map { "${it.volume}|${FolderPaths.key(it.folder)}|${it.name}" }.toHashSet()
            for ((volume, root) in storageRoots()) for (path in KnownFolders.forBrand(brand)) {
                val dir = File(root, path)
                val list = try { dir.listFiles() } catch (e: Exception) { null } ?: continue
                for (f in list) {
                    if (!f.isFile || !Finder.isAudio(f.name, null) || f.lastModified() < sinceMs) continue
                    if (seen.add("$volume|${FolderPaths.key(path)}|${f.name}")) rows.add(AudioRow(path, f.name, f.lastModified(), null, volume))
                }
            }
        }
        return rows
    }

    /** The phone's own storage and any SD card, for Android 9 and older. */
    @Suppress("DEPRECATION")
    private fun storageRoots(): List<Pair<String, File>> {
        val out = mutableListOf(FolderPaths.INTERNAL to Environment.getExternalStorageDirectory())
        try {
            for (dir in app.getExternalFilesDirs(null)) {
                val path = dir?.absolutePath ?: continue
                val root = path.substringBefore("/Android/", "")
                if (root.isBlank()) continue
                val (volume, _) = FolderPaths.fromAbsolute(root)
                if (volume != FolderPaths.INTERNAL) out.add(volume to File(root))
            }
        } catch (e: Exception) { }
        return out
    }

    // ---------- Choosing folders by hand ----------

    /**
     * Where the system folder picker should open: the folder in use, else this maker's usual folder.
     * Pass it to ActivityResultContracts.OpenDocumentTree().launch(uri).
     */
    fun initialPickerUri(): Uri? {
        val (volume, path) = plan().let { p ->
            when {
                p.mode == "manual" -> pathOfTree(p.pickerFolders.first()) ?: (FolderPaths.INTERNAL to "")
                p.mode == "auto" -> store.autoFolderVolume to store.autoFolder
                else -> FolderPaths.INTERNAL to (KnownFolders.BY_BRAND[brand]?.firstOrNull() ?: "")
            }
        }
        val root = if (volume == FolderPaths.INTERNAL) "primary" else volume.uppercase(Locale.ROOT)
        return try { DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "$root:$path") } catch (e: Exception) { null }
    }

    /**
     * Adds a folder the employee picked in the system folder picker. Keeps a read-only permission that lasts after a restart.
     * Returns what the folder holds, or null when Android would not give the permission (pick another folder).
     */
    fun addManualFolder(uri: Uri): FolderInfo? {
        try {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            return null
        }
        val text = uri.toString()
        if (text !in store.manualFolders) store.manualFolders = store.manualFolders + text
        store.folderSetAt = System.currentTimeMillis()
        return folderInfo(text)
    }

    /** Stops using one chosen folder and gives its permission back. */
    fun removeManualFolder(uri: String) {
        store.manualFolders = store.manualFolders - uri
        release(uri)
        store.folderSetAt = System.currentTimeMillis()
    }

    /** "Reset to automatic": forgets every chosen folder (and gives the permissions back), then searches again. */
    fun resetToAutomatic(): Detection {
        store.manualFolders.forEach { release(it) }
        store.manualFolders = emptyList()
        store.folderSetAt = System.currentTimeMillis()
        return detect(true)
    }

    private fun release(uri: String) {
        try { app.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
    }

    /** What a chosen folder holds: file count, newest file and how many files pair with the phone's calls (last 30 days). */
    fun folderInfo(uri: String): FolderInfo {
        val path = pathOfTree(uri)
        val label = path?.let { FolderPaths.label(it.first, it.second) } ?: finder.folderLabel(uri)
        if (!finder.canReadFolder(uri)) return FolderInfo(uri, label, false, 0, null, null, 0)
        val since = System.currentTimeMillis() - FolderDetector.LOOKBACK_MS
        val files = try { finder.folderFiles(Uri.parse(uri), since) } catch (e: Exception) { return FolderInfo(uri, label, false, 0, null, null, 0) }
        val newest = files.maxByOrNull { it.modifiedMs }
        return FolderInfo(uri, label, true, files.size, newest?.modifiedMs, newest?.name, matchedCount(files.map { facts(it) }, since))
    }

    /** The same for the found folder, from the audio library. */
    fun autoFolderInfo(): FolderInfo? {
        val folder = store.autoFolder.ifBlank { return null }
        val volume = store.autoFolderVolume
        val since = System.currentTimeMillis() - FolderDetector.LOOKBACK_MS
        val rows = scanRows(since).filter { it.volume == volume && FolderPaths.key(it.folder) == FolderPaths.key(folder) }
        val newest = rows.maxByOrNull { it.modifiedMs }
        val facts = rows.mapIndexed { i, r -> FileFacts("$i", r.name, r.modifiedMs, r.durationMs, folder) }
        return FolderInfo(null, FolderPaths.label(volume, folder), rows.isNotEmpty(), rows.size, newest?.modifiedMs, newest?.name, matchedCount(facts, since))
    }

    private fun facts(r: Recording) = FileFacts(r.key, r.name, r.modifiedMs, r.durationMs, r.folder)

    private fun matchedCount(files: List<FileFacts>, since: Long): Int {
        if (files.isEmpty() || !finder.canReadCalls()) return 0
        return RecordingMatcher.match(files, finder.calls(since).calls).matches.size
    }

    // ---------- The daily check ----------

    /** The phone build and this app's version. When either changes (a phone or app update), the folder is searched for again. */
    fun stamp(): String = "${Build.FINGERPRINT}|${BuildConfig.VERSION_CODE}"

    fun savedHealth(): FolderHealth {
        val state = try { FolderState.valueOf(store.folderState) } catch (e: Exception) { FolderState.NO_FOLDER }
        return FolderHealth(state, store.folderMessage.ifBlank { if (state == FolderState.OK) "The recordings folder is fine." else "No recordings folder yet." })
    }

    /**
     * Once a day (and after a phone or app update): does the folder still exist, and does it still get new files?
     * calls: the phone's calls (the sync already read them). files: the recordings the sync already found, to save a second look.
     * Warns once with a notification when no new recordings came for 2 days although calls were answered.
     */
    fun dailyCheckIfDue(calls: List<CallEntry>, files: List<Recording>? = null, force: Boolean = false): FolderHealth {
        val now = System.currentTimeMillis()
        val updated = store.detectStamp != stamp()
        if (!force && !updated && now - store.folderCheckAt < FolderDetector.DAY_MS) return savedHealth()
        // A phone or app update can move the folder. A chosen folder is the employee's: it is never replaced by a search.
        if ((updated || store.autoFolder.isBlank()) && store.manualFolders.isEmpty()) {
            try { detect(true) } catch (e: Exception) { }
        }
        val plan = plan()
        val since = now - FolderDetector.LOOKBACK_MS
        val seen = files ?: try { finder.recordings(since, plan.pickerFolders, plan.libraryFolders) } catch (e: Exception) { emptyList() }
        val readable = when (plan.mode) {
            "manual" -> finder.canReadAnyFolder(plan.pickerFolders)
            "auto" -> scanRows(since).any { FolderPaths.key(it.folder) == FolderPaths.key(store.autoFolder) } || seen.isNotEmpty()
            else -> false
        }
        val newest = seen.maxOfOrNull { it.modifiedMs }
        if (newest != null) store.newestRecordingMs = maxOf(store.newestRecordingMs, newest)
        val health = FolderHealth.check(now, plan.mode != "none", readable, store.newestRecordingMs.takeIf { it > 0 },
            calls.filter { it.answered }.maxOfOrNull { it.endMs }, store.folderSetAt)
        val before = store.folderState
        store.folderCheckAt = now
        store.folderState = health.state.name
        store.folderMessage = health.message
        if (health.state == FolderState.STALE && before != FolderState.STALE.name) {
            Notifier.show(app, Notifier.FOLDER, "No new call recordings", health.message)
        } else if (health.state == FolderState.OK) {
            Notifier.clear(app, Notifier.FOLDER)
        }
        return health
    }

    /** For the device report the admin sees (path text only): the folders in use, auto or manual, and the newest file's time. */
    fun reportText(): String {
        val plan = plan()
        if (plan.mode == "none") return ""
        val newest = store.newestRecordingMs.takeIf { it > 0 }?.let { "; newest file ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(it))}" } ?: ""
        return "${plan.labels.joinToString(", ")} (${plan.mode})$newest".take(200)
    }

    // ---------- The Phone app's own recording setting ----------

    /**
     * Opens the Phone app's call settings, where automatic call recording is switched on. Falls back to the Phone app itself,
     * then its app info page, then this app's. Returns false only when nothing could be opened.
     */
    @SuppressLint("QueryPermissionsNeeded")
    fun openRecorderSettings(from: Context): Boolean {
        val dialer = try { (app.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage } catch (e: Exception) { null }
        val tries = listOfNotNull(
            Intent(TelecomManager.ACTION_SHOW_CALL_SETTINGS),
            dialer?.let { app.packageManager.getLaunchIntentForPackage(it) },
            dialer?.let { Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$it")) },
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")),
        )
        for (intent in tries) {
            if (from !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { from.startActivity(intent); return true } catch (e: Exception) { }
        }
        return false
    }

    companion object {
        const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

        fun toJson(d: Detection): JSONObject = JSONObject()
            .put("sure", d.sure).put("brand", d.brand.name).put("at", d.atMs)
            .put("candidates", JSONArray().apply {
                d.candidates.forEach {
                    put(JSONObject().put("folder", it.folder).put("volume", it.volume).put("files", it.files).put("call_like", it.callLikeFiles)
                        .put("matched", it.matchedCalls).put("newest", it.newestMs).put("brand_known", it.knownForBrand).put("known", it.knownPath).put("score", it.score))
                }
            })

        fun fromJson(j: JSONObject): Detection {
            val list = j.optJSONArray("candidates") ?: JSONArray()
            val candidates = (0 until list.length()).map { i ->
                val c = list.getJSONObject(i)
                FolderCandidate(c.optString("folder"), c.optString("volume", FolderPaths.INTERNAL), c.optInt("files"), c.optInt("call_like"), c.optInt("matched"),
                    c.optLong("newest"), c.optBoolean("brand_known"), c.optBoolean("known"), c.optInt("score"))
            }
            val brand = try { Brand.valueOf(j.optString("brand")) } catch (e: Exception) { Brand.OTHER }
            return Detection(candidates, j.optBoolean("sure"), brand, j.optLong("at"))
        }
    }
}
