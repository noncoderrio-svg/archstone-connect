package com.archstone.callsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** Checks of the rules that need no phone: reading the time from a file name, pairing a file with a call, and the retry timing. */
class RulesTest {
    private fun local(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        Calendar.getInstance().apply { clear(); set(y, mo - 1, d, h, mi, s) }.timeInMillis

    private fun call(start: Long, seconds: Int, type: String) = CallEntry(1, "+919876543210", start, seconds, type, "")

    @Test fun readsSamsungAndXiaomiFileTimes() {
        val want = local(2026, 11, 28, 10, 15, 0)
        assertEquals(want, Finder.timeFromName("Call recording Rahul_261128_101500.m4a"))
        assertEquals(want, Finder.timeFromName("20261128_101500.mp3"))
        assertEquals(want, Finder.timeFromName("Rahul(9876543210)_20261128101500.mp3"))
        assertNull(Finder.timeFromName("voice note.m4a"))
    }

    @Test fun aPhoneNumberInTheNameIsNotReadAsTheTime() {
        // "20123456_261128" looks like a date to the first pattern. The real time is the Samsung one after it.
        assertEquals(local(2026, 11, 28, 10, 15, 0), Finder.timeFromName("Call recording 9820123456_261128_101500.m4a"))
    }

    @Test fun pairsAFileWithOutgoingAndIncomingAnsweredCalls() {
        val start = local(2026, 11, 28, 10, 15, 0)
        val out = call(start, 60, "outgoing")
        val inc = call(start, 60, "incoming")
        val end = start + 62_000
        assertEquals(out, Finder.pair("Call recording Rahul_261128_101503.m4a", end, 58_000, listOf(out)))
        assertEquals(inc, Finder.pair("Call recording Rahul_261128_101520.m4a", end, 40_000, listOf(inc)))
    }

    @Test fun neverPairsWithMissedRejectedOrUnansweredCalls() {
        val start = local(2026, 11, 28, 10, 15, 0)
        val calls = listOf(call(start, 0, "missed"), call(start, 0, "rejected"), call(start, 0, "outgoing"), call(start, 30, "missed"))
        assertNull(Finder.pair("Call recording_261128_101500.m4a", start + 30_000, 30_000, calls))
    }

    @Test fun theNearestCallWins() {
        val first = call(local(2026, 11, 28, 10, 15, 0), 30, "outgoing")
        val second = call(local(2026, 11, 28, 10, 17, 0), 30, "outgoing")
        assertEquals(second, Finder.pair("rec_20261128_101702.amr", second.endMs + 1000, null, listOf(first, second)))
        assertEquals(first, Finder.pair("rec_20261128_101501.amr", first.endMs + 1000, null, listOf(first, second)))
    }

    @Test fun aFileWithNoTimeInItsNameIsPairedByWhenItWasSaved() {
        val c = call(local(2026, 11, 28, 10, 15, 0), 600, "incoming")
        // No time in the name and no length known: saved a few seconds after the 10-minute call ended.
        assertEquals(c, Finder.pair("recording.m4a", c.endMs + 4_000, null, listOf(c)))
        // Saved 10 minutes after the call ended: not this call's recording.
        assertNull(Finder.pair("recording.m4a", c.endMs + 10 * 60_000, null, listOf(c)))
    }

    @Test fun findsANumberInAFileNameButNotTheTimestamp() {
        assertEquals("+919876543210", Finder.digitsOf("Call recording +91 98765 43210_261128_101500.m4a"))
        assertEquals("9876543210", Finder.digitsOf("9876543210(1).amr"))
        assertNull(Finder.digitsOf("Recording_20261128101500.m4a"))
        assertNull(Finder.digitsOf("Call recording Rahul_261128_101500.m4a"))
    }

    @Test fun knowsCallRecordingFoldersFromMusic() {
        assertTrue(Finder.looksLikeCallRecording("Recordings/Call/", "Rahul_261128_101500.m4a"))
        assertTrue(Finder.looksLikeCallRecording("MIUI/sound_recorder/call_rec/", "x.mp3"))
        assertTrue(Finder.looksLikeCallRecording("Music/Recordings/Call Recordings/", "x.mp3"))
        assertFalse(Finder.looksLikeCallRecording("Music/", "song.mp3"))
        assertFalse(Finder.looksLikeCallRecording("Download/", "podcast.m4a"))
        assertFalse(Finder.clearlyCallRecording("MIUI/sound_recorder/", "memo.mp3"))
        // The person's own voice notes on a Xiaomi phone are not call recordings, even with a time in the name.
        assertFalse(Finder.looksLikeCallRecording("MIUI/sound_recorder", "20261128_101500.mp3"))
        assertTrue(Finder.looksLikeCallRecording("Record/PhoneRecord", "x.amr"))
    }

    @Test fun aSongOrLongVoiceNoteSavedNearACallIsNotItsRecording() {
        val c = call(local(2026, 11, 28, 10, 15, 0), 20, "outgoing")
        // No call time in the name, and four minutes long against a 20 second call: not this call.
        assertNull(Finder.pair("call me.mp3", c.endMs + 1_000, 240_000, listOf(c)))
        // The same file name at about the call's own length is its recording.
        assertEquals(c, Finder.pair("call me.mp3", c.endMs + 1_000, 21_000, listOf(c)))
        // A recording that began while the phone was still ringing (up to 2 minutes longer) still pairs.
        assertEquals(c, Finder.pair("recording.m4a", c.endMs + 1_000, 80_000, listOf(c)))
        // A file with the call's time in its name pairs whatever length the phone reports for it.
        assertEquals(c, Finder.pair("Call recording Rahul_261128_101501.m4a", c.endMs + 1_000, 240_000, listOf(c)))
    }

    @Test fun simTagIsShortStableAndNotTheSimId() {
        val tag = Finder.simTag("8991000012345678901")
        assertEquals(8, tag.length)
        assertEquals(tag, Finder.simTag("8991000012345678901"))
        assertFalse(tag.contains("8991"))
        assertEquals("", Finder.simTag(null))
    }

    @Test fun hidesNumbersInSharedText() {
        assertEquals("Failed: Call recording (number hidden).m4a", Finder.hideNumbers("Failed: Call recording 9876543210.m4a"))
    }

    @Test fun retriesAfter1_5_15_60_180MinutesThenEvery6HoursForAbout7Days() {
        assertEquals(listOf(1, 5, 15, 60, 180, 360, 360), (1..7).map { QueueDb.backoffMinutes(it) })
        val totalMinutes = (1..QueueDb.MAX_ATTEMPTS).sumOf { QueueDb.backoffMinutes(it) }
        assertTrue("about 7 days, was ${totalMinutes / 1440.0}", totalMinutes in 6 * 1440..7 * 1440 + 360)
    }

    // Android's JSON reader is only a stand-in in laptop tests, so Policy.parse() is checked on the phone, not here.
    @Test fun screenshotsAreBlockedUntilTheCrmSaysOtherwise() {
        assertTrue("no rules yet: blocked", Policy().screenBlock)
        assertFalse("the admin switched it off", Policy(screenBlock = false).screenBlock)
    }

    @Test fun uploadHoursAreInIndiaTime() {
        val policy = Policy(uploadHoursStart = 9, uploadHoursEnd = 18)
        val ist = TimeZone.getTimeZone("Asia/Kolkata")
        fun at(hour: Int) = Calendar.getInstance(ist).apply { clear(); set(2026, 10, 28, hour, 30, 0) }.timeInMillis
        assertTrue(policy.insideUploadHours(at(9)))
        assertTrue(policy.insideUploadHours(at(17)))
        assertFalse(policy.insideUploadHours(at(18)))
        assertFalse(policy.insideUploadHours(at(8)))
        assertTrue(Policy().insideUploadHours(at(3)))
        assertNotNull(policy.hoursLabel())
    }

    @Test fun privateNumbersMatchAcrossPrefixesAndFormatting() {
        val priv = setOf(Store.normalizeDigits("+91 98765-43210"))
        assertEquals("9876543210", priv.first())
        assertTrue(Store.isPrivateNumber("098765 43210", priv))
        assertTrue(Store.isPrivateNumber("+919876543210", priv))
        assertTrue(Store.isPrivateNumber("9876543210", priv))
        assertFalse(Store.isPrivateNumber("9876543211", priv))
        assertFalse(Store.isPrivateNumber("", priv))
    }

    @Test fun policyControlsIncomingAndOutgoingRecordingEligibility() {
        val both = Policy(recordIncoming = true, recordOutgoing = true)
        assertTrue(both.allowsRecording("incoming"))
        assertTrue(both.allowsRecording("outgoing"))
        assertFalse(both.allowsRecording("missed"))

        val incomingOnly = Policy(recordIncoming = true, recordOutgoing = false)
        assertTrue(incomingOnly.allowsRecording("incoming"))
        assertFalse(incomingOnly.allowsRecording("outgoing"))

        val outgoingOnly = Policy(recordIncoming = false, recordOutgoing = true)
        assertFalse(outgoingOnly.allowsRecording("incoming"))
        assertTrue(outgoingOnly.allowsRecording("outgoing"))
    }
}
