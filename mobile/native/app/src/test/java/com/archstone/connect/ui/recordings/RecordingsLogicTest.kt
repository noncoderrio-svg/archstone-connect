package com.archstone.connect.ui.recordings

import com.archstone.callsync.Brand
import com.archstone.callsync.CheckResult
import com.archstone.callsync.CheckState
import com.archstone.callsync.CheckStep
import com.archstone.callsync.Detection
import com.archstone.callsync.FixAction
import com.archstone.callsync.FolderCandidate
import com.archstone.callsync.FolderHealth
import com.archstone.callsync.FolderInUse
import com.archstone.callsync.FolderPaths
import com.archstone.callsync.FolderState
import com.archstone.callsync.KnownFolders
import com.archstone.callsync.SetupStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingsLogicTest {
    private fun cand(folder: String, matched: Int) = FolderCandidate(folder, FolderPaths.INTERNAL, 10, 8, matched, 1L, false, true, 50)
    private fun setup(mode: String, detection: Detection? = null, health: FolderHealth = FolderHealth(FolderState.OK, "fine"), audio: Boolean = true) =
        SetupStatus(mode, emptyList<FolderInUse>(), health, detection, null, KnownFolders.guide(Brand.SAMSUNG), audio)

    // ---------- Who sees it ----------

    @Test fun employeesSeeRecordingsAdminsDoNot() {
        for (role in listOf("telecaller", "site_head", "sourcing_manager", "closing_manager", "payment_followup")) {
            assertTrue(role, RecordingsGate.visible(role, null))
            assertTrue(role, RecordingsGate.visible(role, CallSyncFlag(applies = true)))
        }
        for (role in listOf("admin", "super_admin", "owner", "Admin ")) {
            assertFalse(role, RecordingsGate.visible(role, null))
            // The role rule holds even if a server ever said otherwise.
            assertFalse(role, RecordingsGate.visible(role, CallSyncFlag(applies = true)))
        }
    }

    @Test fun serverFlagHidesForEmployeeWhenCallsAreOff() {
        assertFalse(RecordingsGate.visible("telecaller", CallSyncFlag(applies = false, reason = "Call sync is switched off in Settings, Features.")))
    }

    @Test fun parsesTheServerCallSyncBlock() {
        val body = """{"user":{"id":3,"role":"telecaller"},"features":{},"callSync":{"applies":true,"reason":"","scope":"crm_only",
            "recordings_enabled":false,"recordings_for_me":false,"recordings_reason":"Recording upload is off (admin).",
            "notice":"Call sync is on","policy_version":4,"extra":1}}"""
        val f = RecordingsGate.parseMe(body)!!
        assertTrue(f.applies)
        assertFalse(f.recordingsEnabled)
        assertFalse(f.recordingsForMe)
        assertEquals("Recording upload is off (admin).", f.recordingsReason)
        assertEquals(4, f.policyVersion)
        assertFalse(RecordingsGate.recordingsOn(f, localPolicyOn = true))
        val admin = RecordingsGate.parseMe("""{"user":{"role":"admin"},"callSync":{"applies":0,"reason":"Call sync is for employees; admins are not tracked."}}""")!!
        assertFalse(admin.applies)
    }

    @Test fun olderServerWithoutTheBlockFallsBack() {
        assertNull(RecordingsGate.parseMe("""{"user":{"role":"telecaller"}}"""))
        assertNull(RecordingsGate.parseMe("not json"))
        assertTrue(RecordingsGate.recordingsOn(null, localPolicyOn = true))
        assertFalse(RecordingsGate.recordingsOn(null, localPolicyOn = false))
    }

    // ---------- Permission list per role ----------

    @Test fun permissionListForEmployeesOnly() {
        val employee = RecordingPermissions.forUser("telecaller", null, 34, Brand.XIAOMI, emptySet())
        assertEquals(listOf("call_log", "audio", "notifications", "battery", "autostart", "folder"), employee.map { it.id })
        assertEquals(listOf(RecordingPermissions.READ_MEDIA_AUDIO), employee.first { it.id == "audio" }.permissions)
        assertTrue(RecordingPermissions.forUser("admin", null, 34, Brand.XIAOMI, emptySet()).isEmpty())
        assertTrue(RecordingPermissions.forUser("telecaller", CallSyncFlag(applies = false), 34, Brand.XIAOMI, emptySet()).isEmpty())
    }

    @Test fun permissionListFollowsAndroidVersionBrandAndManifest() {
        val old = RecordingPermissions.items(28, Brand.SAMSUNG, setOf(RecordingPermissions.READ_PHONE_STATE, RecordingPermissions.READ_CONTACTS))
        assertEquals(listOf("call_log", "phone_state", "contacts", "audio", "notifications", "battery", "folder"), old.map { it.id })
        assertEquals(listOf(RecordingPermissions.READ_EXTERNAL_STORAGE), old.first { it.id == "audio" }.permissions)
        assertTrue("no runtime prompt for notifications before Android 13", old.first { it.id == "notifications" }.permissions.isEmpty())
        // Never "All files access", never the microphone.
        val all = (old + RecordingPermissions.items(36, Brand.VIVO, emptySet())).flatMap { it.permissions }
        assertFalse(RecordingPermissions.MANAGE_EXTERNAL_STORAGE in all)
        assertFalse("android.permission.RECORD_AUDIO" in all)
        assertTrue(RecordingPermissions.items(36, Brand.OPPO, emptySet()).any { it.kind == RecPermKind.AUTOSTART })
        assertFalse(RecordingPermissions.items(36, Brand.PIXEL, emptySet()).any { it.kind == RecPermKind.AUTOSTART })
    }

    // ---------- Folder card ----------

    @Test fun manualWinsOverAutoAndCandidatesShowWhenUnsure() {
        val unsure = Detection(listOf(cand("Recordings/Call", 3), cand("Music", 1), cand("Download", 0), cand("Extra", 0)), false, Brand.SAMSUNG, 1)
        assertEquals(FolderCardKind.MANUAL, FolderCardKind.of("manual", unsure))
        assertEquals(FolderCardKind.AUTO, FolderCardKind.of("auto", unsure))
        assertEquals(FolderCardKind.CANDIDATES, FolderCardKind.of("none", unsure))
        assertEquals(FolderCardKind.NONE, FolderCardKind.of("none", Detection(emptyList(), false, Brand.SAMSUNG, 1)))
        assertEquals(FolderCardKind.NONE, FolderCardKind.of("none", null))
        val card = FolderCard.of(setup("none", unsure), null)
        assertEquals("top three only", 3, card.candidates.size)
        assertEquals("Internal storage › Recordings › Call", card.candidates.first().label)
        assertTrue(FolderCard.of(setup("auto", unsure), null).candidates.isEmpty())
    }

    @Test fun folderWarningsAndAudioAsk() {
        assertNull(FolderCard.of(setup("auto"), null).warning)
        val stale = FolderCard.of(setup("auto", health = FolderHealth(FolderState.STALE, "No new recordings for 2 days — is your phone's recorder on?")), null)
        assertEquals("No new recordings for 2 days — is your phone's recorder on?", stale.warning)
        assertTrue(FolderCard.of(setup("auto", health = FolderHealth(FolderState.MISSING, "gone")), null).warning != null)
        assertNull("no folder is said by the card itself", FolderCard.of(setup("none", health = FolderHealth(FolderState.NO_FOLDER, "x")), null).warning)
        assertTrue(FolderCard.of(setup("none", audio = false), null).askAudio)
        assertFalse("chosen folders use the picker's permission", FolderCard.of(setup("manual", audio = false), null).askAudio)
    }

    // ---------- Test call recording ----------

    @Test fun summaryCountsAndFinish() {
        val rows = listOf(
            CheckRow(CheckStep.CALL_LOG, result = CheckResult(CheckStep.CALL_LOG, CheckState.OK, "Allowed")),
            CheckRow(CheckStep.FOLDER, result = CheckResult(CheckStep.FOLDER, CheckState.FAIL, "No folder", FixAction.CHOOSE_FOLDER, "Choose folder")),
            CheckRow(CheckStep.RULES, result = CheckResult(CheckStep.RULES, CheckState.WARN, "Wi-Fi only")),
        )
        val s = CheckSummary.of(rows)
        assertEquals(3, s.done); assertEquals(1, s.failed); assertEquals(1, s.warned)
        assertTrue(s.finished); assertFalse(s.allGood)
        val running = CheckSummary.of(rows.take(1) + CheckRow(CheckStep.SERVER, running = true))
        assertTrue(running.running); assertFalse(running.finished)
        val good = CheckSummary.of(listOf(CheckRow(CheckStep.CALL_LOG, result = CheckResult(CheckStep.CALL_LOG, CheckState.OK, "")),
            CheckRow(CheckStep.RULES, result = CheckResult(CheckStep.RULES, CheckState.INFO, ""))))
        assertTrue(good.allGood)
        assertFalse(CheckSummary.of(listOf(CheckRow(CheckStep.CALL_LOG))).finished)
    }

    @Test fun fixButtonsRouteToTheRightPlace() {
        fun r(fix: FixAction, perm: String? = null) = CheckResult(CheckStep.CALL_LOG, CheckState.FAIL, "", fix, "Fix", perm)
        assertEquals(FixKind.PERMISSION, FixRouting.kind(r(FixAction.REQUEST_PERMISSION, "android.permission.READ_CALL_LOG")))
        assertEquals(FixKind.SETTINGS_PAGE, FixRouting.kind(r(FixAction.REQUEST_PERMISSION)))
        assertEquals(FixKind.FOLDER_PICKER, FixRouting.kind(r(FixAction.CHOOSE_FOLDER)))
        assertEquals(FixKind.OPEN_SETUP, FixRouting.kind(r(FixAction.FIND_FOLDER_AGAIN)))
        for (f in listOf(FixAction.OPEN_NOTIFICATION_SETTINGS, FixAction.OPEN_BATTERY_SETTINGS, FixAction.OPEN_AUTOSTART_SETTINGS,
            FixAction.OPEN_RECORDER_SETTINGS, FixAction.OPEN_APP_SETTINGS)) assertEquals(f.name, FixKind.SETTINGS_PAGE, FixRouting.kind(r(f)))
        assertEquals(FixKind.CONNECT, FixRouting.kind(r(FixAction.SIGN_IN)))
        assertEquals(FixKind.RETRY, FixRouting.kind(r(FixAction.RETRY)))
        assertEquals(FixKind.NONE, FixRouting.kind(r(FixAction.NONE)))
    }

    @Test fun aFixRerunsItsStepAndWhatBuildsOnIt() {
        val all = CheckStep.entries.toList()
        assertEquals(listOf(CheckStep.FOLDER, CheckStep.LATEST_CALL, CheckStep.MATCH, CheckStep.TEST_UPLOAD), FixRouting.rerunFrom(CheckStep.FOLDER, all))
        assertEquals(listOf(CheckStep.BATTERY), FixRouting.rerunFrom(CheckStep.BATTERY, all))
        assertEquals(listOf(CheckStep.CALL_LOG, CheckStep.LATEST_CALL, CheckStep.MATCH, CheckStep.TEST_UPLOAD),
            FixRouting.rerunFrom(CheckStep.CALL_LOG, all))
        assertEquals(listOf(CheckStep.SERVER, CheckStep.ALLOWED, CheckStep.TEST_UPLOAD), FixRouting.rerunFrom(CheckStep.SERVER, all))
        // A step left out of the screen (no test upload) is not run.
        assertEquals(listOf(CheckStep.MATCH), FixRouting.rerunFrom(CheckStep.MATCH, all - CheckStep.TEST_UPLOAD))
    }

    @Test fun reportVerdicts() {
        assertEquals(ReportVerdict.COMPATIBLE, ReportVerdict.of("compatible"))
        assertEquals(ReportVerdict.PARTIAL, ReportVerdict.of("partial"))
        assertEquals(ReportVerdict.NOT_COMPATIBLE, ReportVerdict.of("not_compatible"))
        assertEquals(ReportVerdict.UNKNOWN, ReportVerdict.of(null))
    }

    @Test fun recordingsScreensNeverRecord() {
        val dir = java.io.File("src/main/java/com/archstone/connect/ui/recordings")
        assertTrue("run from the app module", dir.isDirectory)
        dir.walk().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText()
            for (bad in listOf("AudioRecord", "MediaRecorder", "RECORD_AUDIO")) assertFalse("${f.name} uses $bad", text.contains(bad))
        }
    }
}
