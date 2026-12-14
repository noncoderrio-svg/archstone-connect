package com.archstone.callsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** The recordings folder search, the precedence of chosen folders, several folders, and the daily check. Fake audio library rows per maker. */
class FolderTest {
    private fun local(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        Calendar.getInstance().apply { clear(); set(y, mo - 1, d, h, mi, s) }.timeInMillis

    private val day = FolderDetector.DAY_MS
    private val now = local(2024, 12, 13, 18, 0, 0)

    /** Five answered calls over the last five days, each at 10:15. */
    private val calls = (1..5).map { i ->
        CallEntry(i.toLong(), "98200123${40 + i}", local(2024, 12, 13 - i + 1, 10, 15, 0), 60, "outgoing", "")
    }

    /** Samsung-style files for those calls, in folder. */
    private fun samsungFiles(folder: String, volume: String = FolderPaths.INTERNAL) = calls.map { c ->
        val cal = Calendar.getInstance().apply { timeInMillis = c.startMs }
        val stamp = "%02d%02d%02d_%02d%02d%02d".format(cal.get(Calendar.YEAR) % 100, cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH), 10, 15, 1)
        AudioRow(folder, "Call recording Ravi_$stamp.m4a", c.endMs + 2_000, 59_000, volume)
    }

    private val music = listOf(
        AudioRow("Music", "Song One.mp3", now - 3 * day, 200_000),
        AudioRow("Music", "Song Two.mp3", now - 4 * day, 210_000),
        AudioRow("Download", "podcast.m4a", now - 2 * day, 1_800_000),
    )
    private val whatsapp = (1..6).map { AudioRow("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/202450", "PTT-20241213-WA000$it.opus", now - it * 3_600_000L, 9_000) }

    @Test fun samsungFindsRecordingsCallAndIsSure() {
        val d = FolderDetector.detect(samsungFiles("Recordings/Call") + music + whatsapp, calls, Brand.SAMSUNG, now)
        assertEquals("Recordings/Call", d.best!!.folder)
        assertEquals(5, d.best!!.matchedCalls)
        assertTrue(d.best!!.knownForBrand)
        assertTrue(d.sure)
        assertEquals("Internal storage › Recordings › Call", d.best!!.label)
        assertTrue("WhatsApp voice notes are never call recordings", d.candidates.none { it.folder.contains("WhatsApp") })
    }

    @Test fun xiaomiPrefersCallRecOverItsVoiceNotes() {
        val voiceNotes = (1..8).map { AudioRow("MIUI/sound_recorder", "20241213_1${it}0000.mp3", now - it * 3_600_000L, 30_000) }
        val callRec = calls.map { c -> AudioRow("MIUI/sound_recorder/call_rec", "Ravi(${c.number})_${stamp14(c.startMs + 1_000)}.mp3", c.endMs + 1_000, 60_000) }
        val d = FolderDetector.detect(voiceNotes + callRec, calls, Brand.XIAOMI, now)
        assertEquals("MIUI/sound_recorder/call_rec", d.best!!.folder)
        assertTrue(d.candidates.none { it.folder == "MIUI/sound_recorder" })
        assertTrue(d.sure)
    }

    @Test fun oppoVivoAndOthersFindTheirOwnFolders() {
        assertEquals("Music/Recordings/Call Recordings",
            FolderDetector.detect(samsungFiles("Music/Recordings/Call Recordings") + music, calls, Brand.OPPO, now).best!!.folder)
        assertEquals("Record/Call", FolderDetector.detect(samsungFiles("Record/Call") + music, calls, Brand.VIVO, now).best!!.folder)
        // Nokia and others: a folder named only "Recordings" still wins when its files pair with real calls.
        val nokia = FolderDetector.detect(calls.map { AudioRow("Recordings", "recording_${it.id}.m4a", it.endMs + 3_000, 60_000) } + music, calls, Brand.OTHER, now)
        assertEquals("Recordings", nokia.best!!.folder)
        assertEquals(5, nokia.best!!.matchedCalls)
    }

    @Test fun anSdCardFolderIsLabelledAsSuch() {
        val d = FolderDetector.detect(samsungFiles("Call", "1a2b-3c4d"), calls, Brand.SAMSUNG, now)
        assertEquals("SD card › Call", d.best!!.label)
    }

    @Test fun unsureGivesAtMostThreeCandidates() {
        // Five look-alike folders with call-like names but no files that pair with a call: offer three, do not pick.
        val rows = (1..5).flatMap { f -> (1..2).map { AudioRow("Stuff$f/rec", "rec_$f$it.m4a", now - f * day, 30_000) } }
        val d = FolderDetector.detect(rows, calls, Brand.OTHER, now)
        assertEquals(3, d.candidates.size)
        assertFalse(d.sure)
    }

    @Test fun nothingFoundOnAPhoneWithOnlyMusic() {
        val d = FolderDetector.detect(music + whatsapp, calls, Brand.PIXEL, now)
        assertFalse(d.found)
        assertNull(d.best)
        assertTrue(KnownFolders.guide(Brand.PIXEL).privateNote!!.contains("Pixel"))
    }

    @Test fun filesOlderThan30DaysAreIgnored() {
        val old = samsungFiles("Recordings/Call").map { it.copy(modifiedMs = it.modifiedMs - 40 * day) }
        assertFalse(FolderDetector.detect(old, calls, Brand.SAMSUNG, now).found)
    }

    @Test fun chosenFoldersAlwaysWinOverTheFoundFolder() {
        val auto = FolderPlan.resolve(emptyList(), emptyList(), "Recordings/Call")
        assertEquals("auto", auto.mode)
        assertEquals(setOf("Recordings/Call"), auto.libraryFolders)

        val sim1 = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FSIM1"
        val sim2 = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FSIM2"
        val manual = FolderPlan.resolve(listOf(sim1, sim2, sim1), listOf("internal" to "Recordings/SIM1", "internal" to "Recordings/SIM2", "internal" to "Recordings/SIM1"), "Recordings/Call")
        assertEquals("manual", manual.mode)
        assertEquals(listOf(sim1, sim2), manual.pickerFolders)
        assertEquals(setOf("Recordings/SIM1", "Recordings/SIM2"), manual.libraryFolders)
        assertFalse("the found folder is not used once a folder is chosen", manual.libraryFolders.contains("Recordings/Call"))
        assertEquals(listOf("Internal storage › Recordings › SIM1", "Internal storage › Recordings › SIM2"), manual.labels)

        // Removing one chosen folder keeps the other; removing all (Reset to automatic) goes back to the found folder.
        assertEquals(listOf(sim2), FolderPlan.resolve(listOf(sim2), listOf("internal" to "Recordings/SIM2"), "Recordings/Call").pickerFolders)
        assertEquals("auto", FolderPlan.resolve(emptyList(), emptyList(), "Recordings/Call").mode)
        assertEquals("none", FolderPlan.resolve(emptyList(), emptyList(), null).mode)

        // A folder from a provider with no path (Drive and similar) is still read, labelled plainly.
        val drive = FolderPlan.resolve(listOf("content://drive/tree/x"), listOf(null), null)
        assertEquals(listOf("Chosen folder 1"), drive.labels)
        assertTrue(drive.libraryFolders.isEmpty())
    }

    @Test fun folderPathsFromEveryAndroidVersion() {
        assertEquals(FolderPaths.INTERNAL to "Recordings/Call", FolderPaths.fromAbsolute("/storage/emulated/0/Recordings/Call"))
        assertEquals("1a2b-3c4d" to "Call", FolderPaths.fromAbsolute("/storage/1A2B-3C4D/Call"))
        assertEquals(FolderPaths.INTERNAL to "MIUI/sound_recorder/call_rec", FolderPaths.fromAbsolute("/sdcard/MIUI/sound_recorder/call_rec"))
        assertEquals(FolderPaths.INTERNAL to "Recordings/Call", FolderPaths.fromTreeDocumentId("primary:Recordings/Call"))
        assertEquals("1a2b-3c4d" to "Call", FolderPaths.fromTreeDocumentId("1A2B-3C4D:Call"))
        assertNull(FolderPaths.fromTreeDocumentId("acc=1;doc=encoded"))
        assertEquals("recordings/call", FolderPaths.key("/Recordings/Call/"))
        assertEquals(FolderPaths.INTERNAL, FolderPaths.volumeLabel("external_primary"))
    }

    @Test fun theDailyCheckWarnsOnlyWhenCallsCameButRecordingsStopped() {
        val setAt = now - 10 * day
        assertEquals(FolderState.NO_FOLDER, FolderHealth.check(now, false, false, null, null, setAt).state)
        assertEquals(FolderState.MISSING, FolderHealth.check(now, true, false, now - day, now, setAt).state)
        val stale = FolderHealth.check(now, true, true, now - 3 * day, now - 3_600_000, setAt)
        assertEquals(FolderState.STALE, stale.state)
        assertEquals("No new recordings for 2 days — is your phone's recorder on?", stale.message)
        // A quiet phone (no calls since the newest file) is fine.
        assertEquals(FolderState.OK, FolderHealth.check(now, true, true, now - 5 * day, now - 6 * day, setAt).state)
        // A recent file is fine.
        assertEquals(FolderState.OK, FolderHealth.check(now, true, true, now - day, now - 3_600_000, setAt).state)
        // A folder set up yesterday is not warned about yet.
        assertEquals(FolderState.OK, FolderHealth.check(now, true, true, null, now - 3_600_000, now - day).state)
    }

    @Test fun brandsFromManufacturer() {
        assertEquals(Brand.SAMSUNG, Brand.of("samsung"))
        assertEquals(Brand.XIAOMI, Brand.of("Xiaomi", "POCO"))
        assertEquals(Brand.XIAOMI, Brand.of("Redmi"))
        assertEquals(Brand.VIVO, Brand.of("vivo"))
        assertEquals(Brand.VIVO, Brand.of("iQOO"))
        assertEquals(Brand.OPPO, Brand.of("realme"))
        assertEquals(Brand.OPPO, Brand.of("OnePlus"))
        assertEquals(Brand.MOTOROLA, Brand.of("motorola"))
        assertEquals(Brand.PIXEL, Brand.of("Google"))
        assertEquals(Brand.OTHER, Brand.of("HMD Global", "Nokia"))
        assertEquals("Recordings/Call", KnownFolders.forBrand(Brand.SAMSUNG).first())
        assertEquals("MIUI/sound_recorder/call_rec", KnownFolders.forBrand(Brand.XIAOMI).first())
        assertTrue(KnownFolders.forBrand(Brand.SAMSUNG).contains("Record/PhoneRecord"))
        Brand.entries.forEach { assertTrue(KnownFolders.guide(it).howToRecord.isNotBlank()) }
    }

    @Test fun callSyncIsForEmployeesNotAdmins() {
        assertFalse(CallSyncAudience.appliesTo("admin"))
        assertFalse(CallSyncAudience.appliesTo(" Admin "))
        assertFalse(CallSyncAudience.appliesTo("super_admin"))
        assertTrue(CallSyncAudience.appliesTo("sales"))
        assertTrue(CallSyncAudience.appliesTo("manager"))
    }

    @Test fun theAdminsRecordingSwitchIsOnUntilTheCrmSaysOff() {
        assertTrue(Policy().recordingsEnabled)
        assertFalse(Policy(recordingsEnabled = false).recordingsEnabled)
    }

    private fun stamp14(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return "%04d%02d%02d%02d%02d%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
    }

    @Test fun theDeviceReportNamesTheFoldersInPlainWords() {
        val sim1 = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FSIM1"
        val manual = FolderPlan.resolve(listOf(sim1), listOf("internal" to "Recordings/SIM1"), "Recordings/Call")
        val r = manual.report(1_765_000_000_000L)!!
        assertEquals(listOf("Internal storage › Recordings › SIM1"), r.paths)
        assertEquals("manual", r.method)
        assertEquals(1_765_000_000_000L, r.lastNewFileMs)
        assertTrue("never a content:// address", r.paths.none { it.contains("://") })

        val auto = FolderPlan.resolve(emptyList(), emptyList(), "Recordings/Call").report(0L)!!
        assertEquals("auto", auto.method)
        assertNull("no file seen yet", auto.lastNewFileMs)
        assertNull("nothing to report without a folder", FolderPlan.resolve(emptyList(), emptyList(), null).report(5L))
        // A raw address as a label (never expected) is dropped, not sent.
        assertNull(FolderPlan("manual", listOf(sim1), emptySet(), listOf(sim1)).report(5L))
        // At most 4 folders, 200 characters each.
        val many = FolderPlan("manual", List(6) { "u$it" }, emptySet(), List(6) { "Folder $it " + "x".repeat(300) }).report(5L)!!
        assertEquals(4, many.paths.size)
        assertTrue(many.paths.all { it.length == 200 })
    }
}
