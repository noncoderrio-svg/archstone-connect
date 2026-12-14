package com.archstone.callsync

import java.util.Locale
import kotlin.math.abs

/** A recording file as the matcher sees it. No Android types, so the matcher is checked on the laptop (MatcherTest). */
data class FileFacts(val id: String, val name: String, val modifiedMs: Long, val durationMs: Long?, val folder: String = "")

enum class Confidence { HIGH, MEDIUM, LOW }

/** Why a file and a call were paired, part by part (0 to 100 in all). */
data class MatchScore(
    val total: Int,
    /** Up to 40: how close the file's time is to the call's. */
    val time: Int,
    /** 40 when the phone number in the file name is the call's number. */
    val number: Int,
    /** 25 when the contact's full name is in the file name, 15 for the first name only. */
    val name: Int,
    /** Up to 20: how close the file's length is to the call's. */
    val duration: Int,
    /** How far the file's start is from the call's start, for breaking ties. */
    val startGapMs: Long,
) {
    val confidence: Confidence get() = when {
        total >= 70 -> Confidence.HIGH
        total >= 45 -> Confidence.MEDIUM
        else -> Confidence.LOW
    }

    /** "number, name, time, length": what agreed, for the check screen. */
    fun reasons(): List<String> = listOfNotNull(
        if (number > 0) "number in file name" else null,
        if (name > 0) "contact name in file name" else null,
        if (time > 0) "time" else null,
        if (duration > 0) "length" else null,
    )
}

data class RecordingMatch(val file: FileFacts, val call: CallEntry, val score: MatchScore)

data class MatchResult(val matches: List<RecordingMatch>, val unmatched: List<FileFacts>) {
    fun forFile(id: String): RecordingMatch? = matches.firstOrNull { it.file.id == id }
    fun forCall(call: CallEntry): RecordingMatch? = matches.firstOrNull { it.call.startMs == call.startMs && it.call.number == call.number }
}

/**
 * The smart pairing of recordings with calls ("AI search"). For every answered call and every file it scores:
 * (a) the phone number or the contact's name in the file name (+91, 0, spaces and dashes do not matter);
 * (b) the file's time: the time in its name, or when it was saved, must fall in the call's start..end window (± 2 minutes),
 *     within 3 minutes of the call's start, or the file must have been saved during the call or within 3 minutes after it;
 * (c) how close the file's length is to the call's.
 * A file that names a different number than the call's is never that call's recording. A file with no time in its name
 * that is more than 2 minutes longer than the call is not its recording (a song or a voice note saved near a call).
 * The best pairs are taken first, and no file is ever given to two calls, nor a call two files. Files left over are left alone.
 */
object RecordingMatcher {
    const val WINDOW_MS = 2 * 60_000L
    const val NEAR_START_MS = 3 * 60_000L
    const val SAVE_LAG_MS = 3 * 60_000L
    const val LONGER_MS = 2 * 60_000L

    /** The last 10 digits, so +91 98200 12345, 098200-12345 and 9820012345 are the same number. Empty for short codes. */
    fun normalizeNumber(raw: String?): String {
        val digits = raw.orEmpty().filter { it.isDigit() }
        if (digits.length < 7) return ""
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    private fun words(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+")).filter { it.length >= 2 }

    /** 25 when every part of the contact's name is a word in the file name, 15 when the first name (3 letters or more) is. */
    fun nameScore(fileName: String, contact: String): Int {
        val want = words(contact)
        if (want.isEmpty()) return 0
        val have = words(fileName.substringBeforeLast('.')).toSet()
        if (want.all { it in have }) return 25
        if (want.first().length >= 3 && want.first() in have) return 15
        return 0
    }

    fun durationScore(fileMs: Long?, callSec: Int): Int {
        if (fileMs == null || fileMs <= 0 || callSec <= 0) return 0
        val gap = abs(fileMs / 1000.0 - callSec)
        if (gap <= 3) return 20
        return (20 * (1 - (gap - 3) / 117.0)).toInt().coerceAtLeast(0)
    }

    /** The score for one file and one call, or null when the file cannot be this call's recording. */
    fun score(file: FileFacts, call: CallEntry): MatchScore? {
        if (!call.answered) return null
        val nameTime = Finder.timeFromName(file.name)
        val estimate = nameTime ?: file.durationMs?.let { file.modifiedMs - it } ?: file.modifiedMs
        if (nameTime == null && file.durationMs != null && file.durationMs > call.durationSec * 1000L + LONGER_MS) return null

        val callNumber = normalizeNumber(call.number)
        val fileNumber = normalizeNumber(Finder.digitsOf(file.name))
        if (fileNumber.isNotEmpty() && callNumber.isNotEmpty() && fileNumber != callNumber) return null

        val startGap = abs(estimate - call.startMs)
        val nearStart = startGap < NEAR_START_MS
        val inWindow = estimate in (call.startMs - WINDOW_MS)..(call.endMs + WINDOW_MS)
        val savedDuring = file.modifiedMs in call.startMs..(call.endMs + SAVE_LAG_MS)
        if (!nearStart && !inWindow && !savedDuring) return null

        var time = if (nearStart) 20 + (20 * (1 - startGap.toDouble() / NEAR_START_MS)).toInt() else 15
        // No time in the name: a file finished within a minute of the call's end is as good as a time in the name.
        if (nameTime == null && abs(file.modifiedMs - call.endMs) <= 60_000) time = maxOf(time, 35)
        val number = if (fileNumber.isNotEmpty() && fileNumber == callNumber) 40 else 0
        val name = if (number == 0) nameScore(file.name, call.name) else 0
        val duration = durationScore(file.durationMs, call.durationSec)
        return MatchScore(minOf(100, time + number + name + duration), time, number, name, duration, startGap)
    }

    /**
     * Pairs files with calls, best pairs first. takenCalls: start times of calls that already have a file
     * (from an earlier sync); they get no second file.
     */
    fun match(files: List<FileFacts>, calls: List<CallEntry>, takenCalls: Set<Long> = emptySet()): MatchResult {
        val open = calls.filter { it.answered && it.startMs !in takenCalls }
        val pairs = mutableListOf<RecordingMatch>()
        for (f in files) for (c in open) score(f, c)?.let { pairs.add(RecordingMatch(f, c, it)) }
        pairs.sortWith(compareByDescending<RecordingMatch> { it.score.total }.thenBy { it.score.startGapMs }.thenBy { it.file.id })
        val usedFiles = HashSet<String>()
        val usedCalls = HashSet<String>()
        val out = mutableListOf<RecordingMatch>()
        for (p in pairs) {
            val callKey = "${p.call.startMs}|${p.call.number}|${p.call.id}"
            if (p.file.id in usedFiles || callKey in usedCalls) continue
            usedFiles.add(p.file.id)
            usedCalls.add(callKey)
            out.add(p)
        }
        return MatchResult(out.sortedBy { it.call.startMs }, files.filter { it.id !in usedFiles })
    }
}

/**
 * Which paired recordings may leave the phone. Pairing runs over ALL answered calls (private ones too), so a file
 * recorded during a private call pairs with that call and is then kept back here, instead of falling to a
 * neighbouring customer call on time alone.
 */
object RecordingPrivacy {
    /** A call whose recording may be uploaded: not on an excluded (personal) SIM, not with a number marked private. */
    fun allowed(call: CallEntry, allowsSim: (String) -> Boolean, isPrivate: (String?) -> Boolean): Boolean =
        allowsSim(call.simId) && !isPrivate(call.number)

    /** Pairs [files] with every answered call in [allCalls], then keeps only pairs whose call is [allowed]. */
    fun uploadable(
        files: List<FileFacts>,
        allCalls: List<CallEntry>,
        allowsSim: (String) -> Boolean,
        isPrivate: (String?) -> Boolean,
        takenCalls: Set<Long> = emptySet(),
    ): List<RecordingMatch> = RecordingMatcher.match(files, allCalls, takenCalls).matches.filter { allowed(it.call, allowsSim, isPrivate) }
}
