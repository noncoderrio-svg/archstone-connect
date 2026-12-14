package com.archstone.callsync

import java.util.Locale

/**
 * The folder search for call recordings, and everything about folders that needs no phone: the makers' usual folders,
 * scoring the folders the audio library shows, which folder wins (the employee's choice always does), and the daily
 * "is the recorder still saving files?" check. All of it is plain Kotlin, so it is checked on the laptop (FolderTest).
 * Nothing here reads or changes a file; RecordingSetup does the reading, through Finder.
 */

/** One audio file as the audio library lists it. folder is relative to its storage, such as "Recordings/Call". */
data class AudioRow(val folder: String, val name: String, val modifiedMs: Long, val durationMs: Long? = null, val volume: String = FolderPaths.INTERNAL)

/** The phone makers whose Phone apps save recordings differently. */
enum class Brand(val label: String) {
    SAMSUNG("Samsung"),
    XIAOMI("Xiaomi, Redmi, POCO"),
    VIVO("Vivo, iQOO"),
    OPPO("Oppo, Realme, OnePlus"),
    MOTOROLA("Motorola"),
    PIXEL("Google Pixel"),
    OTHER("Nokia and others");

    companion object {
        fun of(manufacturer: String?, brand: String? = null): Brand {
            val m = "${manufacturer ?: ""} ${brand ?: ""}".lowercase(Locale.ROOT)
            return when {
                m.contains("samsung") -> SAMSUNG
                m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> XIAOMI
                m.contains("vivo") || m.contains("iqoo") -> VIVO
                m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> OPPO
                m.contains("motorola") || m.contains("moto") || m.contains("lenovo") -> MOTOROLA
                m.contains("google") || m.contains("pixel") -> PIXEL
                else -> OTHER
            }
        }
    }
}

/** What the setup screen says about one maker's Phone app. */
data class RecorderGuide(
    val brand: Brand,
    /** One plain line: how to switch on automatic call recording in this maker's Phone app. */
    val howToRecord: String,
    /** Where this maker's Phone app usually saves the files, said as a guess. */
    val usualFolder: String,
    /** Set for phones whose Phone app keeps recordings to itself, where no folder can ever be found. */
    val privateNote: String? = null,
)

object KnownFolders {
    /** The makers' usual folders, checked in this order. Relative to the storage root; the same paths are looked for on an SD card. */
    val BY_BRAND: Map<Brand, List<String>> = linkedMapOf(
        Brand.SAMSUNG to listOf("Recordings/Call", "Call", "Sounds/Call", "Recordings/Voice Recorder/Call"),
        Brand.XIAOMI to listOf("MIUI/sound_recorder/call_rec", "Recordings/call_rec", "Recordings/Call", "Music/Recordings/Call Recordings"),
        Brand.VIVO to listOf("Record/Call", "Recordings/Record/Call", "Recordings/Call", "Record/PhoneRecord"),
        Brand.OPPO to listOf("Recordings/Call Recordings", "Music/Recordings/Call Recordings", "Record/PhoneRecord", "Recordings/PhoneRecord", "Recordings/Call"),
        Brand.MOTOROLA to listOf("Recordings/Call", "Call Recordings", "Recordings"),
        Brand.PIXEL to listOf("Recordings/Call", "Call Recordings"),
        Brand.OTHER to listOf("Recordings/Call", "Recordings", "CallRecordings", "Call Recordings", "Call", "Record/Call", "PhoneRecord"),
    )

    /** Every known folder, this maker's first. */
    fun forBrand(brand: Brand): List<String> = (BY_BRAND[brand].orEmpty() + BY_BRAND.values.flatten()).distinctBy { FolderPaths.key(it) }

    fun isKnownFor(brand: Brand, folder: String): Boolean = BY_BRAND[brand].orEmpty().any { FolderPaths.key(it) == FolderPaths.key(folder) }

    fun isKnown(folder: String): Boolean = BY_BRAND.values.flatten().any { FolderPaths.key(it) == FolderPaths.key(folder) }

    fun guide(brand: Brand): RecorderGuide = when (brand) {
        Brand.SAMSUNG -> RecorderGuide(brand, "Phone app › ⋮ › Settings › Record calls › switch on Auto record calls (All calls).",
            "Usually Internal storage › Recordings › Call (older phones: Internal storage › Call).")
        Brand.XIAOMI -> RecorderGuide(brand, "Phone app › Settings › Call recording › switch on Record calls automatically (All numbers).",
            "Usually Internal storage › MIUI › sound_recorder › call_rec.")
        Brand.VIVO -> RecorderGuide(brand, "Phone app › Settings › Call recording › switch on Auto record calls (All calls).",
            "Usually Internal storage › Recordings › Record › Call (older phones: Record › Call).")
        Brand.OPPO -> RecorderGuide(brand, "Phone app › ⋮ › Settings › Call recording › switch on Auto record (All calls).",
            "Usually Internal storage › Recordings › Call Recordings (or Music › Recordings › Call Recordings).")
        Brand.MOTOROLA -> RecorderGuide(brand, "Phone app › ⋮ › Settings › Call recording › switch on Always record (if your phone shows it).",
            "Usually Internal storage › Recordings › Call.",
            "If your Motorola uses the Google Phone app, recordings stay inside the Phone app; no folder can be found.")
        Brand.PIXEL -> RecorderGuide(brand, "Phone app › ⋮ › Settings › Call recording › Always record (where allowed).",
            "None: the Google Phone app keeps recordings to itself.",
            "Pixel keeps call recordings inside the Phone app. Share a recording from there, or use a recorder that saves files.")
        Brand.OTHER -> RecorderGuide(brand, "Phone app › Settings › look for Call recording › switch on automatic recording for all calls.",
            "Usually Internal storage › Recordings (or Call Recordings).")
    }
}

/** Folder names, written the same way everywhere. */
object FolderPaths {
    const val INTERNAL = "internal"

    /** "Recordings/Call/" and "/Recordings/Call" are "Recordings/Call". */
    fun clean(path: String): String = path.replace('\\', '/').trim().trim('/').replace(Regex("/{2,}"), "/")

    /** For comparing: case and the slashes do not matter. */
    fun key(path: String): String = clean(path).lowercase(Locale.ROOT)

    /** MediaStore's volume name in plain words: the phone's own storage, or an SD card. */
    fun volumeLabel(volume: String?): String = when {
        volume.isNullOrBlank() || volume == "external" || volume == "external_primary" -> INTERNAL
        else -> volume.lowercase(Locale.ROOT)
    }

    /**
     * An old-style absolute folder (Android 9 and older) split into its storage and its relative path:
     * "/storage/emulated/0/Recordings/Call" is (internal, "Recordings/Call"); "/storage/1A2B-3C4D/Call" is ("1a2b-3c4d", "Call").
     */
    fun fromAbsolute(path: String): Pair<String, String> {
        val p = clean(path)
        Regex("^(?:storage/emulated|mnt/sdcard|sdcard)(?:/\\d+)?(?:/|$)(.*)$", RegexOption.IGNORE_CASE).find(p)?.let { return INTERNAL to clean(it.groupValues[1]) }
        Regex("^storage/([^/]+)(?:/|$)(.*)$", RegexOption.IGNORE_CASE).find(p)?.let {
            val vol = it.groupValues[1]
            return (if (vol.equals("self", true) || vol.equals("emulated", true)) INTERNAL else vol.lowercase(Locale.ROOT)) to clean(it.groupValues[2])
        }
        return INTERNAL to p
    }

    /**
     * The storage and folder of a folder picked in the system folder picker, from its tree document id:
     * "primary:Recordings/Call" is (internal, "Recordings/Call"); "1A2B-3C4D:Call" is ("1a2b-3c4d", "Call").
     * Null for folders from other providers (Drive and similar), which have no path.
     */
    fun fromTreeDocumentId(docId: String?): Pair<String, String>? {
        if (docId.isNullOrBlank() || !docId.contains(':')) return null
        val vol = docId.substringBefore(':')
        if (vol.isBlank() || vol.contains('/')) return null
        return (if (vol.equals("primary", true)) INTERNAL else vol.lowercase(Locale.ROOT)) to clean(docId.substringAfter(':'))
    }

    /** "Internal storage › Recordings › Call", "SD card › Call". */
    fun label(volume: String, folder: String): String {
        val root = if (volume == INTERNAL) "Internal storage" else "SD card"
        val parts = clean(folder).split('/').filter { it.isNotBlank() }
        return (listOf(root) + parts).joinToString(" › ")
    }
}

/** One folder the search found, with what it holds. */
data class FolderCandidate(
    val folder: String,
    val volume: String,
    /** Audio files in it from the look-back window. */
    val files: Int,
    /** Of those, files named like call recordings (a phone number, "call"/"rec", or a date and time). */
    val callLikeFiles: Int,
    /** Of those, files that pair with an answered call in the phone's call list. The strongest sign. */
    val matchedCalls: Int,
    val newestMs: Long,
    /** One of this maker's usual folders. */
    val knownForBrand: Boolean,
    /** One of any maker's usual folders. */
    val knownPath: Boolean,
    val score: Int,
) {
    val label get() = FolderPaths.label(volume, folder)
}

/** What one folder search found. */
data class Detection(
    /** The best folders, best first: at most three. */
    val candidates: List<FolderCandidate>,
    /** True when the best folder clearly wins. When false, show the candidates and let the employee pick. */
    val sure: Boolean,
    val brand: Brand,
    val atMs: Long,
) {
    val best: FolderCandidate? get() = candidates.firstOrNull()
    val found: Boolean get() = candidates.isNotEmpty()
}

object FolderDetector {
    const val LOOKBACK_MS = 30L * 24 * 60 * 60_000

    /** Folders that are never call recordings even when their files have dates and numbers in their names. */
    private val NEVER = listOf("whatsapp", "telegram", "signal", "ringtone", "notification", "alarm", "podcast", "audiobook", "voice notes", "android/data", "android/media")

    fun neverRecordings(folder: String): Boolean {
        val k = FolderPaths.key(folder)
        // Xiaomi keeps the person's own voice notes in sound_recorder itself; call recordings are in sound_recorder/call_rec.
        if (k.substringAfterLast('/') == "sound_recorder") return true
        return NEVER.any { k.contains(it) }
    }

    /** A file name a call recorder would write: a phone number, "call"/"rec", or a date and time. */
    fun callLikeName(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return n.contains("call") || n.contains("rec") || n.contains("phonerecord") || Finder.digitsOf(name) != null || Finder.timeFromName(name) != null
    }

    /**
     * Scores every folder the audio library shows and returns the best three.
     * Score: up to 30 for call-like files, 3 for each file that pairs with a real answered call (up to 60), 15 for one of
     * this maker's usual folders, 8 for any maker's usual folder, 10 for "call" in the folder's name, 5 for a file in the last 2 days.
     */
    fun detect(rows: List<AudioRow>, calls: List<CallEntry>, brand: Brand, nowMs: Long, lookbackMs: Long = LOOKBACK_MS): Detection {
        val since = nowMs - lookbackMs
        val groups = rows.filter { it.modifiedMs >= since && !neverRecordings(it.folder) }
            .groupBy { it.volume to FolderPaths.key(it.folder) }
        val answered = calls.filter { it.answered }
        val scored = groups.mapNotNull { (where, files) ->
            val folder = FolderPaths.clean(files.first().folder)
            val callLike = files.count { callLikeName(it.name) }
            val matched = if (answered.isEmpty()) 0 else RecordingMatcher.match(
                files.mapIndexed { i, r -> FileFacts("$i", r.name, r.modifiedMs, r.durationMs, folder) }, answered,
            ).matches.size
            val forBrand = KnownFolders.isKnownFor(brand, folder)
            val known = KnownFolders.isKnown(folder)
            val hint = Finder.looksLikeCallRecording(folder, "")
            // A folder with nothing call-like, not a usual folder and no paired call is ordinary audio.
            if (callLike == 0 && matched == 0 && !known && !hint) return@mapNotNull null
            if (folder.isBlank() && matched == 0) return@mapNotNull null // the storage root: never a recordings folder by itself
            val newest = files.maxOf { it.modifiedMs }
            val score = minOf(callLike, 30) + minOf(matched * 3, 60) + (if (forBrand) 15 else 0) + (if (known) 8 else 0) +
                (if (hint) 10 else 0) + (if (nowMs - newest <= 2 * DAY_MS) 5 else 0)
            FolderCandidate(folder, where.first, files.size, callLike, matched, newest, forBrand, known, score)
        }.sortedWith(compareByDescending<FolderCandidate> { it.score }.thenByDescending { it.newestMs })
        val top = scored.take(3)
        return Detection(top, isSure(top), brand, nowMs)
    }

    /** The best folder clearly wins: alone, or well ahead, or the only one whose files pair with real calls. */
    fun isSure(top: List<FolderCandidate>): Boolean {
        val best = top.firstOrNull() ?: return false
        val second = top.getOrNull(1)
        val strong = best.matchedCalls >= 1 || best.knownPath || best.callLikeFiles >= 3
        val ahead = second == null || best.score >= second.score + 10 || (best.matchedCalls >= 1 && second.matchedCalls == 0)
        return strong && ahead
    }

    const val DAY_MS = 24L * 60 * 60_000
}

/**
 * Which folders are in use. The employee's own choice always wins: with any chosen folder, the search's folder is not used.
 * manual: the chosen folders (system folder picker addresses), in the order chosen.
 * manualPaths: the storage and relative path of each chosen folder, where the picker gives one.
 * auto: the folder the search found and the employee kept (relative path), or null.
 */
data class FolderPlan(
    /** "manual", "auto" or "none". */
    val mode: String,
    /** Folders read through the folder picker's permission. */
    val pickerFolders: List<String>,
    /** Folders whose files in the audio library count even when the folder's name does not say "call". */
    val libraryFolders: Set<String>,
    /** In plain words, for the screen and the device report. */
    val labels: List<String>,
) {
    companion object {
        fun resolve(manual: List<String>, manualPaths: List<Pair<String, String>?>, auto: String?, autoVolume: String = FolderPaths.INTERNAL): FolderPlan {
            val chosen = manual.filter { it.isNotBlank() }.distinct()
            if (chosen.isNotEmpty()) {
                val paths = manualPaths.filterNotNull()
                return FolderPlan("manual", chosen, paths.map { it.second }.filter { it.isNotBlank() }.toSet(),
                    chosen.indices.map { i -> manualPaths.getOrNull(i)?.let { FolderPaths.label(it.first, it.second) } ?: "Chosen folder ${i + 1}" })
            }
            if (!auto.isNullOrBlank()) return FolderPlan("auto", emptyList(), setOf(FolderPaths.clean(auto)), listOf(FolderPaths.label(autoVolume, auto)))
            return FolderPlan("none", emptyList(), emptySet(), emptyList())
        }
    }

    /**
     * What the device report says about the folders in use (the server's `folders`: paths, method, last_new_file_ms).
     * Null when no folder is set. Only plain-words labels (never a content:// address), at most 4, 200 characters each.
     */
    fun report(newestRecordingMs: Long): FolderReportData? {
        if (mode == "none") return null
        val paths = labels.map { it.trim() }.filter { it.isNotEmpty() && !it.contains("://") }.take(4).map { it.take(200) }
        if (paths.isEmpty()) return null
        return FolderReportData(paths, if (mode == "manual") "manual" else "auto", newestRecordingMs.takeIf { it > 0 })
    }
}

/** The folders part of the heartbeat and the device report. */
data class FolderReportData(val paths: List<String>, val method: String, val lastNewFileMs: Long?) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject()
        .put("paths", org.json.JSONArray(paths))
        .put("method", method)
        .apply { lastNewFileMs?.let { put("last_new_file_ms", it) } }
}

enum class FolderState { OK, NO_FOLDER, MISSING, STALE }

/** The daily check of the recordings folder, in plain words. */
data class FolderHealth(val state: FolderState, val message: String) {
    val ok get() = state == FolderState.OK

    companion object {
        const val STALE_MS = 2 * FolderDetector.DAY_MS

        /**
         * hasFolder: a folder is set (chosen or found). readable: it can still be read (a chosen folder's permission is
         * still there and it still exists; a found folder still shows files). newestFileMs: the newest recording in it.
         * lastAnsweredCallMs: the newest answered call on the phone. setupAtMs: when the folder was set.
         * "Stale" only when calls were answered after the newest file and that file is more than 2 days old:
         * a quiet phone with no calls is not warned.
         */
        fun check(nowMs: Long, hasFolder: Boolean, readable: Boolean, newestFileMs: Long?, lastAnsweredCallMs: Long?, setupAtMs: Long): FolderHealth {
            if (!hasFolder) return FolderHealth(FolderState.NO_FOLDER, "No recordings folder yet. Tap Find again, or Choose folder.")
            if (!readable) return FolderHealth(FolderState.MISSING, "The recordings folder is gone or can no longer be read. Tap Find again, or Choose folder.")
            val newest = newestFileMs ?: 0L
            val callsSince = lastAnsweredCallMs != null && lastAnsweredCallMs > newest
            if (callsSince && nowMs - newest > STALE_MS && nowMs - setupAtMs > STALE_MS) {
                return FolderHealth(FolderState.STALE, "No new recordings for 2 days — is your phone's recorder on?")
            }
            return FolderHealth(FolderState.OK, "The recordings folder is fine.")
        }
    }
}
