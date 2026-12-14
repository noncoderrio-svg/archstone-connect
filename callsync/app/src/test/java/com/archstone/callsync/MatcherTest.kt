package com.archstone.callsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** The smart pairing of recordings with calls, against file names real phones write. Runs on the laptop. */
class MatcherTest {
    private fun local(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        Calendar.getInstance().apply { clear(); set(y, mo - 1, d, h, mi, s) }.timeInMillis

    private var nextId = 1L
    private fun call(start: Long, seconds: Int, type: String, number: String, name: String = "") =
        CallEntry(nextId++, number, start, seconds, type, "", name)

    // One morning of calls on 13 December 2024.
    private val ravi = call(local(2024, 12, 13, 10, 15, 0), 90, "outgoing", "+919820012345", "Ravi Kumar")
    private val priya = call(local(2024, 12, 13, 10, 20, 0), 45, "incoming", "09876543210", "Priya Sharma")
    private val unknown = call(local(2024, 12, 13, 10, 40, 0), 300, "outgoing", "8888877777")
    private val missed = call(local(2024, 12, 13, 10, 50, 0), 0, "missed", "7777766666", "Missed Person")
    private val amit = call(local(2024, 12, 13, 11, 0, 0), 60, "incoming", "+91 91234 56789", "Amit")
    private val calls = listOf(ravi, priya, unknown, missed, amit)

    private data class Row(val name: String, val modifiedMs: Long, val durationMs: Long?, val want: CallEntry?)

    /** Real-world file name styles: which call each file belongs to (null: none, left alone). */
    private val table = listOf(
        // Samsung: "Call recording <contact>_yyMMdd_HHmmss"
        Row("Call recording Ravi Kumar_241213_101500.m4a", ravi.endMs + 2_000, 89_000, ravi),
        // Xiaomi, Redmi, POCO: "<contact>(<number>)_yyyyMMddHHmmss"
        Row("Ravi(+919820012345)_20241213101501.mp3", ravi.endMs + 3_000, 88_000, ravi),
        // Oppo, Realme: "<number>-yyMMddHHmm" (no seconds)
        Row("+919820012345-2412131015.amr", ravi.endMs + 1_000, null, ravi),
        // Google Pixel style: "Call with <contact>", no time in the name: paired by when it was saved, its length and the name
        Row("Call with Ravi.m4a", ravi.endMs + 3_000, 88_000, ravi),
        // Vivo: "<contact> yyyy-MM-dd HH-mm-ss"
        Row("Priya Sharma 2024-12-13 10-20-02.m4a", priya.endMs + 2_000, 43_000, priya),
        // A number written with the 0 prefix
        Row("09876543210_20241213102003.m4a", priya.endMs + 2_000, 42_000, priya),
        // OnePlus: a number with spaces, Samsung-style time
        Row("Call recording 98765 43210_241213_102001.m4a", priya.endMs + 2_000, 44_000, priya),
        // Motorola and recorder apps: "Call_yyyy_MM_dd_HH_mm_ss"
        Row("Call_2024_12_13_10_40_05.mp3", unknown.endMs + 4_000, 295_000, unknown),
        // Huawei, Honor: "<number>_yyyyMMddHHmmss"
        Row("8888877777_20241213104002.amr", unknown.endMs + 1_000, 297_000, unknown),
        // A plain "recording.m4a" saved as the call ended, about as long as the call
        Row("recording.m4a", unknown.endMs + 5_000, 298_000, unknown),
        // Samsung with the contact's first name only
        Row("Amit_241213_110002.m4a", amit.endMs + 2_000, 58_000, amit),
        // Realme with no seconds and a name
        Row("Amit Call_2412131100.amr", amit.endMs + 2_000, null, amit),
        // A spaced +91 number
        Row("Call recording +91 91234 56789_241213_110001.m4a", amit.endMs + 2_000, 59_000, amit),
        // Never: a recording named for the missed call's number (missed calls have no recording)
        Row("7777766666_20241213105000.m4a", missed.startMs + 30_000, 20_000, null),
        // Never: a different number at Ravi's time is not Ravi's call
        Row("9999900000_20241213101500.m4a", ravi.endMs + 2_000, 89_000, null),
        // Never: a WhatsApp voice note an hour later
        Row("PTT-20241213-WA0001.opus", local(2024, 12, 13, 12, 30, 0), 12_000, null),
        // Never: a 4-minute song saved just after a 1-minute call
        Row("song.mp3", amit.endMs + 5_000, 240_000, null),
        // Never: saved 10 minutes after the last call ended, with no time in its name
        Row("recording2.m4a", amit.endMs + 10 * 60_000, null, null),
    )

    @Test fun pairsEachRealWorldFileNameWithItsCall() {
        for (row in table) {
            val result = RecordingMatcher.match(listOf(FileFacts(row.name, row.name, row.modifiedMs, row.durationMs)), calls)
            val got = result.matches.firstOrNull()?.call
            assertEquals("file ${row.name}", row.want?.startMs, got?.startMs)
            if (row.want == null) assertEquals("left alone: ${row.name}", 1, result.unmatched.size)
        }
    }

    @Test fun readsTheTimeInEveryStyle() {
        assertEquals(local(2024, 12, 13, 10, 15, 0), Finder.timeFromName("Call recording Ravi Kumar_241213_101500.m4a"))
        assertEquals(local(2024, 12, 13, 10, 15, 1), Finder.timeFromName("Ravi(+919820012345)_20241213101501.mp3"))
        assertEquals(local(2024, 12, 13, 10, 15, 0), Finder.timeFromName("+919820012345-2412131015.amr"))
        assertEquals(local(2024, 12, 13, 10, 20, 2), Finder.timeFromName("Priya Sharma 2024-12-13 10-20-02.m4a"))
        assertEquals(local(2024, 12, 13, 10, 40, 5), Finder.timeFromName("Call_2024_12_13_10_40_05.mp3"))
        assertEquals(local(2024, 12, 13, 10, 15, 30), Finder.timeFromName("Ravi 241213101530.m4a"))
        // A 10-digit Indian mobile number is never read as a time (it would be a year before 2000 or after now).
        assertNull(Finder.timeFromName("9820012345.m4a"))
        assertNull(Finder.timeFromName("Call with Ravi.m4a"))
    }

    @Test fun findsTheNumberInEveryStyleButNotTheTime() {
        assertEquals("+919820012345", Finder.digitsOf("Ravi(+919820012345)_20241213101501.mp3"))
        assertEquals("+919820012345", Finder.digitsOf("+919820012345-2412131015.amr"))
        assertEquals("09876543210", Finder.digitsOf("09876543210_20241213102003.m4a"))
        assertEquals("9876543210", Finder.digitsOf("Call recording 98765 43210_241213_102001.m4a"))
        assertEquals("9820123456", Finder.digitsOf("Call recording 9820123456_261128_101500.m4a"))
        assertNull(Finder.digitsOf("Priya Sharma 2024-12-13 10-20-02.m4a"))
        assertNull(Finder.digitsOf("Call_2024_12_13_10_40_05.mp3"))
        assertNull(Finder.digitsOf("+919820012345-2412131015.amr".substringAfter('-')))
    }

    @Test fun numbersMatchAcrossPlus91ZeroSpacesAndDashes() {
        val want = "9820012345"
        listOf("+91 98200 12345", "09820012345", "98200-12345", "919820012345", "+919820012345").forEach {
            assertEquals(it, want, RecordingMatcher.normalizeNumber(it))
        }
        assertEquals("", RecordingMatcher.normalizeNumber("121"))
    }

    @Test fun aNumberInTheNameMakesAHighConfidencePair() {
        val s = RecordingMatcher.score(FileFacts("x", "Ravi(+919820012345)_20241213101501.mp3", ravi.endMs + 3_000, 90_000), ravi)
        assertNotNull(s)
        assertEquals(40, s!!.number)
        assertEquals(20, s.duration)
        assertEquals(Confidence.HIGH, s.confidence)
        assertTrue(s.reasons().contains("number in file name"))
    }

    @Test fun theContactNameCountsWhenThereIsNoNumber() {
        assertEquals(25, RecordingMatcher.nameScore("Call recording Ravi Kumar_241213_101500.m4a", "Ravi Kumar"))
        assertEquals(15, RecordingMatcher.nameScore("Call with Ravi.m4a", "Ravi Kumar"))
        assertEquals(0, RecordingMatcher.nameScore("Call with Ravi.m4a", "Priya Sharma"))
        assertEquals(0, RecordingMatcher.nameScore("x.m4a", ""))
        val named = RecordingMatcher.score(FileFacts("a", "Call with Ravi.m4a", ravi.endMs + 3_000, 88_000), ravi)!!
        val plain = RecordingMatcher.score(FileFacts("b", "Call with someone.m4a", ravi.endMs + 3_000, 88_000), ravi)!!
        assertTrue(named.total > plain.total)
    }

    @Test fun theLengthCloseToTheCallScoresHigher() {
        assertEquals(20, RecordingMatcher.durationScore(91_000, 90))
        assertTrue(RecordingMatcher.durationScore(60_000, 90) in 1..19)
        assertEquals(0, RecordingMatcher.durationScore(null, 90))
        assertEquals(0, RecordingMatcher.durationScore(500_000, 90))
    }

    @Test fun neverAttachesOneFileToTwoCallsNorTwoFilesToOneCall() {
        val first = call(local(2024, 12, 13, 15, 0, 0), 30, "outgoing", "9000000001")
        val second = call(local(2024, 12, 13, 15, 1, 0), 30, "outgoing", "9000000002")
        val a = FileFacts("a", "rec_20241213150002.m4a", first.endMs + 1_000, 29_000)
        val b = FileFacts("b", "rec_20241213150101.m4a", second.endMs + 1_000, 30_000)
        val result = RecordingMatcher.match(listOf(a, b), listOf(first, second))
        assertEquals(2, result.matches.size)
        assertEquals(first.startMs, result.forFile("a")!!.call.startMs)
        assertEquals(second.startMs, result.forFile("b")!!.call.startMs)

        // Two copies of a recording for one call: the better one is paired, the other is left alone.
        val dup = FileFacts("dup", "rec_20241213150030.m4a", first.endMs + 50_000, 10_000)
        val one = RecordingMatcher.match(listOf(a, dup), listOf(first))
        assertEquals(1, one.matches.size)
        assertEquals("a", one.matches.single().file.id)
        assertEquals(listOf("dup"), one.unmatched.map { it.id })
    }

    @Test fun aCallThatAlreadyHasAFileGetsNoSecondOne() {
        val f = FileFacts("x", "Call recording Ravi Kumar_241213_101500.m4a", ravi.endMs + 2_000, 89_000)
        assertTrue(RecordingMatcher.match(listOf(f), calls, takenCalls = setOf(ravi.startMs)).matches.isEmpty())
    }

    @Test fun theBestPairsAreTakenFirstNotTheFirstFileListed() {
        // Two calls a minute apart; the file with the number belongs to the second even though its time is near both.
        val one = call(local(2024, 12, 13, 16, 0, 0), 40, "outgoing", "9000000011")
        val two = call(local(2024, 12, 13, 16, 1, 0), 40, "outgoing", "9000000022")
        val plain = FileFacts("plain", "recording.m4a", one.endMs + 2_000, 40_000)
        val numbered = FileFacts("numbered", "9000000022_20241213160100.m4a", two.endMs + 2_000, 40_000)
        val result = RecordingMatcher.match(listOf(plain, numbered), listOf(one, two))
        assertEquals(two.startMs, result.forFile("numbered")!!.call.startMs)
        assertEquals(one.startMs, result.forFile("plain")!!.call.startMs)
    }

    @Test fun keepsTheOldPairingRules() {
        val c = call(local(2026, 11, 28, 10, 15, 0), 600, "incoming", "9876543210")
        assertNotNull(RecordingMatcher.score(FileFacts("a", "recording.m4a", c.endMs + 4_000, null), c))
        assertNull(RecordingMatcher.score(FileFacts("b", "recording.m4a", c.endMs + 10 * 60_000, null), c))
        val short = call(local(2026, 11, 28, 10, 15, 0), 20, "outgoing", "9876543210")
        assertNull(RecordingMatcher.score(FileFacts("c", "call me.mp3", short.endMs + 1_000, 240_000), short))
        assertNotNull(RecordingMatcher.score(FileFacts("d", "Call recording Rahul_261128_101501.m4a", short.endMs + 1_000, 240_000), short))
        assertFalse(RecordingMatcher.match(listOf(FileFacts("e", "x_261128_101500.m4a", short.endMs, 10_000)), listOf(call(short.startMs, 0, "missed", "1"))).matches.isNotEmpty())
    }

    @Test fun aPrivateCallsRecordingNeverGoesToTheNextCustomerCall() {
        // A private call at 10:00 (personal SIM), a customer call at 10:01, and one name-only file saved as the
        // private call ended. Matched against only the allowed calls, time alone would give it to the customer call.
        val private = CallEntry(901, "9811111111", local(2024, 12, 13, 10, 0, 0), 50, "outgoing", "sim-personal", "Mum")
        val customer = CallEntry(902, "9822222222", local(2024, 12, 13, 10, 1, 0), 60, "outgoing", "sim-work", "Ravi Kumar")
        val file = FileFacts("f", "Call recording.m4a", private.endMs + 2_000, 50_000)
        val allowsSim = { sim: String -> sim != "sim-personal" }
        val isPrivate = { _: String? -> false }
        assertNotNull("the old way would have paired it", RecordingMatcher.match(listOf(file), listOf(customer)).forFile("f"))

        val all = RecordingMatcher.match(listOf(file), listOf(private, customer))
        assertEquals(private.startMs, all.forFile("f")!!.call.startMs)
        assertTrue("never uploaded", RecordingPrivacy.uploadable(listOf(file), listOf(private, customer), allowsSim, isPrivate).isEmpty())

        // The same for a number marked private on this phone (both calls on the work SIM).
        val privNumber = private.copy(simId = "sim-work")
        assertTrue(RecordingPrivacy.uploadable(listOf(file), listOf(privNumber, customer), allowsSim, { n -> n == "9811111111" }).isEmpty())
        // And a customer call's own file still goes.
        val custFile = FileFacts("c", "Call recording Ravi Kumar_241213_100100.m4a", customer.endMs + 2_000, 59_000)
        assertEquals(listOf("c"), RecordingPrivacy.uploadable(listOf(file, custFile), listOf(private, customer), allowsSim, isPrivate).map { it.file.id })
    }
}
