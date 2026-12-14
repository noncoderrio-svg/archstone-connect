package com.archstone.connect.ui.recordings

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.archstone.callsync.Brand
import com.archstone.callsync.CheckResult
import com.archstone.callsync.CheckState
import com.archstone.callsync.CheckStep
import com.archstone.callsync.Detection
import com.archstone.callsync.FixAction
import com.archstone.callsync.FolderCandidate
import com.archstone.callsync.FolderHealth
import com.archstone.callsync.FolderInUse
import com.archstone.callsync.FolderInfo
import com.archstone.callsync.FolderPaths
import com.archstone.callsync.FolderState
import com.archstone.callsync.KnownFolders
import com.archstone.callsync.SetupStatus
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Call recordings + Test call recording (phase-2 contract A / A2), light and dark, with fake data:
 * folder found, three candidates, nothing found, a picked folder with two chosen folders, the admin view,
 * the check all OK and with problems, and the employee onboarding step. Written to app/screenshots/recordings_*.png.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class RecordingsScreenshotTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))

        private val now = FakeData.now.toEpochMilli()
        private fun minAgo(m: Long) = now - m * 60_000
        private val guide = KnownFolders.guide(Brand.SAMSUNG)
        private val ok = FolderHealth(FolderState.OK, "The recordings folder is fine.")

        val status = RecordingStatus(
            connected = true, serverOn = true, offReason = "", recordingsOn = true, recordingsReason = "",
            notice = "Call sync is on — your calls with customers are saved to the lead; recordings from your phone's recorder are uploaded.",
            deviceName = "Samsung Galaxy A54", lastSyncMs = minAgo(4), lastUploadMs = minAgo(12), uploaded = 148, waiting = 2,
        )

        fun ui(setup: SetupStatus, auto: FolderInfo? = null, manual: Map<String, FolderInfo> = emptyMap(), picked: FolderInfo? = null, s: RecordingStatus = status) =
            RecordingsUi(loading = false, status = s, brand = Brand.SAMSUNG, guide = guide, folder = FolderCard.of(setup, auto, manual), picked = picked)
    }

    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    private val mode get() = if (dark) "dark" else "light"

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) { ArchstoneTheme(dark = dark) { content() } }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/recordings_${name}_$mode.png")
    }

    @Test fun autoFound() {
        val setup = SetupStatus("auto", listOf(FolderInUse("Internal storage › Recordings › Call", null, false)), ok, null, minAgo(10), guide, true)
        val info = FolderInfo(null, "Internal storage › Recordings › Call", true, 23, minAgo(10), "Call recording Ravi Kumar_261214_125015.m4a", 19)
        shot("auto_found") { CallRecordingsContent(ui(setup, auto = info), RecordingsActions()) }
        compose.onNodeWithText("Found: Internal storage › Recordings › Call").assertExists()
        compose.onNodeWithText("Test call recording").assertExists()
    }

    @Test fun threeCandidates() {
        val d = Detection(listOf(
            FolderCandidate("Recordings/Call", FolderPaths.INTERNAL, 31, 28, 6, minAgo(45), true, true, 71),
            FolderCandidate("Music/Recordings", FolderPaths.INTERNAL, 12, 9, 2, minAgo(300), false, false, 52),
            FolderCandidate("Call", "1a2b-3c4d", 7, 7, 0, minAgo(60 * 24 * 6), true, true, 40),
        ), false, Brand.SAMSUNG, now)
        shot("candidates") { CallRecordingsContent(ui(SetupStatus("none", emptyList(), FolderHealth(FolderState.NO_FOLDER, "No recordings folder yet."), d, null, guide, true)), RecordingsActions()) }
        compose.onNodeWithText("SD card › Call").assertExists()
    }

    @Test fun notFound() {
        val off = status.copy(connected = false, lastSyncMs = 0, lastUploadMs = 0, uploaded = 0, waiting = 0, recordingsOn = false, recordingsReason = "Recording upload is off (admin).")
        val setup = SetupStatus("none", emptyList(), FolderHealth(FolderState.NO_FOLDER, "No recordings folder yet."), Detection(emptyList(), false, Brand.SAMSUNG, now), null, guide, false)
        shot("not_found") { CallRecordingsContent(ui(setup, s = off), RecordingsActions()) }
        compose.onNodeWithText("No recordings folder found").assertExists()
        compose.onNodeWithText("Connect call sync").assertExists()
    }

    @Test fun manualPickedAndMultiFolder() {
        val sim1 = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall"
        val sd = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ACall"
        val setup = SetupStatus("manual", listOf(
            FolderInUse("Internal storage › Recordings › Call", sim1, true),
            FolderInUse("SD card › Call", sd, true),
        ), FolderHealth(FolderState.STALE, "No new recordings for 2 days — is your phone's recorder on?"), null, minAgo(60 * 50), guide, true)
        val a = FolderInfo(sim1, "Internal storage › Recordings › Call", true, 23, minAgo(60 * 50), "a.m4a", 17)
        val b = FolderInfo(sd, "SD card › Call", true, 4, minAgo(60 * 24 * 9), "b.amr", 0)
        shot("manual_folders") { CallRecordingsContent(ui(setup, manual = mapOf(sim1 to a, sd to b), picked = b), RecordingsActions()) }
        compose.onNodeWithText("Reset to automatic").assertExists()
        compose.onNodeWithText("Use this folder").assertExists()
    }

    @Test fun adminSeesNothing() {
        shot("admin") { CallRecordingsContent(RecordingsUi(loading = false, allowed = false), RecordingsActions()) }
        compose.onNodeWithText("Call sync is for employees; admins are not tracked.").assertExists()
    }

    private fun r(step: CheckStep, state: CheckState, detail: String, fix: FixAction = FixAction.NONE, label: String? = null) =
        CheckRow(step, result = CheckResult(step, state, detail, fix, label))

    @Test fun checkAllGood() {
        val rows = listOf(
            r(CheckStep.CALL_LOG, CheckState.OK, "Allowed"),
            r(CheckStep.AUDIO_OR_FOLDER, CheckState.OK, "Audio files allowed"),
            r(CheckStep.NOTIFICATIONS, CheckState.OK, "Allowed"),
            r(CheckStep.BATTERY, CheckState.OK, "Off: call sync can run in the background"),
            r(CheckStep.SERVER, CheckState.OK, "Connected to crm.pyunoraomkar.com as Asha Patil"),
            r(CheckStep.ALLOWED, CheckState.OK, "Call sync is on for you. Calls with CRM customers are saved to the lead."),
            r(CheckStep.FOLDER, CheckState.OK, "Found: Internal storage › Recordings › Call"),
            r(CheckStep.LATEST_CALL, CheckState.OK, "Outgoing call, 2 min 14 s, 14 Dec 12:41, number ending 2345"),
            r(CheckStep.MATCH, CheckState.OK, "Call recording Ravi Kumar_261214_124102.m4a · score 92 (high: number, time, duration)"),
            r(CheckStep.TEST_UPLOAD, CheckState.OK, "Uploaded and checked by the CRM: Call recording Ravi Kumar_261214_124102.m4a"),
            r(CheckStep.RULES, CheckState.INFO, "Recordings upload on any network, any time."),
        )
        shot("check_all_ok") { RecordingCheckContent(CheckUi(rows = rows, started = true), CheckActions()) }
        compose.onNodeWithText("All good. Your recordings will upload.").assertExists()
        compose.onNodeWithText("Send report to admin").assertExists()
    }

    @Test fun checkSomeFail() {
        val rows = listOf(
            r(CheckStep.CALL_LOG, CheckState.OK, "Allowed"),
            r(CheckStep.AUDIO_OR_FOLDER, CheckState.FAIL, "Not allowed: recordings cannot be found. Allow Music and audio, or choose the recordings folder.", FixAction.REQUEST_PERMISSION, "Allow"),
            r(CheckStep.NOTIFICATIONS, CheckState.OK, "Allowed"),
            r(CheckStep.BATTERY, CheckState.FAIL, "On: the phone may stop call sync in the background.", FixAction.OPEN_BATTERY_SETTINGS, "Turn off for this app"),
            r(CheckStep.AUTOSTART, CheckState.INFO, "On Xiaomi, Redmi, POCO phones, allow Autostart for this app so call sync starts after a restart.", FixAction.OPEN_AUTOSTART_SETTINGS, "Open Autostart"),
            r(CheckStep.SERVER, CheckState.OK, "Connected to crm.pyunoraomkar.com as Asha Patil"),
            r(CheckStep.ALLOWED, CheckState.WARN, "Recording upload is off (admin). Your calls still sync."),
            r(CheckStep.FOLDER, CheckState.FAIL, "No recordings folder found. Usually Internal storage › MIUI › sound_recorder › call_rec.", FixAction.CHOOSE_FOLDER, "Choose folder"),
            CheckRow(CheckStep.LATEST_CALL, running = true),
            CheckRow(CheckStep.MATCH),
            CheckRow(CheckStep.TEST_UPLOAD),
            CheckRow(CheckStep.RULES),
        )
        shot("check_some_fail") { RecordingCheckContent(CheckUi(rows = rows, started = true), CheckActions()) }
        compose.onNodeWithText("Turn off for this app").assertExists()
    }

    @Test fun onboardingStepForEmployees() {
        val items = RecordingPermissions.items(35, Brand.XIAOMI, emptySet())
        val states: List<Pair<RecordingPermItem, Boolean?>> = items.map { it to when (it.id) { "call_log", "notifications" -> true; "autostart" -> null; else -> false } }
        shot("onboarding_employee") {
            PageBackground {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    CrmTopBar("App permissions", onBack = {})
                    RecordingsOnboardingSection("telecaller", null, onOpenSetup = {}, modifier = Modifier.padding(horizontal = 20.dp), preview = states)
                }
            }
        }
        compose.onNodeWithText("Call sync and recordings").assertExists()
    }

    @Test fun onboardingStepHiddenForAdmins() {
        shot("onboarding_admin") {
            PageBackground {
                Column(Modifier.fillMaxSize()) {
                    CrmTopBar("App permissions", onBack = {})
                    RecordingsOnboardingSection("admin", CallSyncFlag(applies = false), onOpenSetup = {})
                }
            }
        }
        compose.onNodeWithText("Call sync and recordings").assertDoesNotExist()
    }
}
