package com.archstone.connect.screens

import com.archstone.connect.waitUntilDrawn
import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CardRecord
import com.archstone.connect.data.CardView
import com.archstone.connect.data.Session
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.data.ToolUse
import com.archstone.connect.ui.assistant.AssistantActions
import com.archstone.connect.ui.assistant.AssistantContent
import com.archstone.connect.ui.assistant.AssistantNav
import com.archstone.connect.ui.assistant.AssistantUi
import com.archstone.connect.ui.assistant.ChatLine
import com.archstone.connect.ui.assistant.Phase
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.onboarding.CallSyncRow
import com.archstone.connect.ui.onboarding.PermissionsScreen
import com.archstone.connect.perm.FeaturePermissions
import com.archstone.connect.perm.PermContext
import com.archstone.connect.perm.PermissionRegistry
import com.archstone.connect.ui.recordings.CallSyncFlag
import com.archstone.connect.ui.recordings.RecordingsOnboardingSection
import com.archstone.connect.ui.shell.DisplayScreen
import com.archstone.connect.ui.signin.ChangePasswordScreen
import com.archstone.connect.ui.signin.ChangePasswordViewModel
import com.archstone.connect.ui.shell.Shell
import com.archstone.connect.ui.signin.SignInScreen
import com.archstone.connect.ui.signin.SignInViewModel
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.voice.VoiceHub
import com.archstone.connect.voice.VoiceLang
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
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
import java.util.Locale
import java.util.TimeZone

/** A plain application: no Firebase, no real CRM address. The screens get a graph pointed at [FakeCrm]. */
class ScreenshotApp : Application()

/**
 * Screenshots of every main screen for the owner's review, with realistic fake data, light and dark, on a phone-sized
 * screen (412 × 915 dp). `gradlew recordRoborazziDebug` writes them to app/screenshots/; a normal test run just checks
 * that each screen and flow renders.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class ScreenshotTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    val compose = createAndroidComposeRule<ComponentActivity>()

    /**
     * The test host activity is registered with Robolectric here, not through ui-test-manifest: the shipped APK is the
     * debug build, and that library would add an exported test activity to it.
     */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    private lateinit var server: MockWebServer
    private lateinit var crm: FakeCrm
    private lateinit var graph: AppGraph
    private val app get() = RuntimeEnvironment.getApplication()
    private val mode get() = if (dark) "dark" else "light"

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        crm = FakeCrm()
        server = MockWebServer().apply { dispatcher = crm; start() }
        graph = AppGraph(app, server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/${name}_$mode.png")
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        // The same fixed clock as the fake data: "5 min ago" and "Overdue · 25 min" never drift between runs.
        CompositionLocalProvider(LocalClock provides FakeData.clock) {
            ArchstoneTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
            }
        }
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun grant(vararg permissions: String) = shadowOf(app).grantPermissions(*permissions)

    private fun ignoreBattery() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
    }

    /** The real app shell (bottom bar, floating mic, real view models) on the fake CRM, opened at [link]. */
    private fun shell(link: String?) {
        val pending = MutableStateFlow(link)
        show {
            Shell(
                graph = graph,
                session = Session(FakeData.me),
                theme = if (dark) ThemeChoice.Dark else ThemeChoice.Light,
                pendingLink = pending,
                consumeLink = { pending.value = null },
                onRoute = {},
            )
        }
    }

    // ---------- Sign in ----------

    @Test fun signIn() {
        show { SignInScreen(SignInViewModel(graph.auth), demoMode = false) }
        compose.onNodeWithText("Email or mobile number").performTextInput("asha.patil@archstone.in")
        compose.onNodeWithText("Password").performTextInput("not-a-real-password")
        shot("01_sign_in")
    }

    @Test fun twoStepCode() {
        show { SignInScreen(SignInViewModel(graph.auth), demoMode = false) }
        compose.onNodeWithText("Email or mobile number").performTextInput("asha.patil@archstone.in")
        compose.onNodeWithText("Password").performTextInput("not-a-real-password")
        compose.onNode(hasText("Sign in") and hasClickAction()).performClick()
        waitFor("Two-step check")
        compose.onNodeWithText("Code").performTextInput("482915")
        shot("02_two_step_code")
    }

    // ---------- Permissions ----------

    @Test fun permissionOnboardingBefore() {
        show { PermissionsScreen(onboarding = true, onDone = {}) }
        waitFor("Allow all")
        shot("03_permissions_onboarding_before")
    }

    @Test fun permissionOnboardingAfter() {
        // Everything allowed except location, which the person refused.
        grant(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.RECORD_AUDIO)
        ignoreBattery()
        show { PermissionsScreen(onboarding = true, onDone = {}, callSync = CallSyncRow(signedIn = false, busy = false) {}) }
        compose.onNodeWithText("Not now").performClick()
        waitFor("Continue")
        shot("04_permissions_onboarding_after")
    }

    @Test fun appPermissions() {
        grant(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_MEDIA_AUDIO,
            Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        show { PermissionsScreen(onboarding = false, onDone = {}, callSync = CallSyncRow(signedIn = true, busy = false) {}) }
        waitFor("App permissions")
        shot("15_app_permissions")
    }

    /** The login onboarding for an employee: the permission list plus the call sync and recordings step. */
    @Test fun onboardingEmployee() {
        grant(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALL_LOG, Manifest.permission.RECORD_AUDIO)
        // What employees really see: the phase-2 alert lines (exact alarms, full-screen alerts, Do Not Disturb,
        // autostart, alarm volume) are registered at app start, so register them here too (a Samsung on Android 15).
        FeaturePermissions.register(35, "samsung")
        try {
            show {
                PermissionsScreen(
                    onboarding = true, onDone = {}, permContext = PermContext(35, role = "telecaller"),
                    callSync = CallSyncRow(signedIn = false, busy = false) {},
                    extra = { RecordingsOnboardingSection("telecaller", null, onOpenSetup = {}) },
                )
            }
            compose.onNodeWithText("Not now").performClick()
            waitFor("Continue")
            shot("25_onboarding_employee")
            // The rest of the list below the fold: the alert lines and the employee-only recordings step.
            compose.onAllNodesWithText("Set up recordings").onLast().performScrollTo()
            shot("25b_onboarding_employee_bottom")
        } finally {
            PermissionRegistry.reset()
        }
    }

    /** The same onboarding for an admin: no call sync, no recordings step (admins are never tracked). */
    @Test fun onboardingAdmin() {
        grant(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
        show {
            PermissionsScreen(
                onboarding = true, onDone = {}, permContext = PermContext(35, role = "admin"),
                extra = { RecordingsOnboardingSection("admin", CallSyncFlag(applies = false), onOpenSetup = {}) },
            )
        }
        compose.onNodeWithText("Not now").performClick()
        waitFor("Continue")
        compose.onNodeWithText("Call sync and recordings").assertDoesNotExist()
        shot("26_onboarding_admin")
    }

    @Test fun setNewPassword() {
        show { ChangePasswordScreen(ChangePasswordViewModel(graph.auth, "")) }
        waitFor("Set a new password")
        shot("24_set_new_password")
    }

    @Test fun displayAndTextSize() {
        show { DisplayScreen(onBack = {}, onTour = {}) }
        waitFor("Display", substring = true)
        shot("27_display_text_size")
    }

    // ---------- The app ----------

    @Test fun home() {
        shell(null)
        waitFor("Priya Nair", substring = true)
        shot("05_home")
    }

    @Test fun leadsList() {
        shell("/leads")
        waitFor("Rohan Mehta")
        waitFor("Imran Shaikh")
        shot("06_leads_list")
    }

    @Test fun leadDetailAndCall() {
        shell("/leads/101")
        waitFor("Call back and confirm Saturday's site visit")
        waitFor("Vikram Joshi", substring = true)
        shot("07_lead_detail")

        // Call → someone else is on a call with this lead → "Call anyway?"
        compose.onNode(hasText("Call") and hasClickAction()).performClick()
        waitFor("Call anyway?")
        shot("08_lead_call_anyway")

        // Yes → the phone's dialer opens → back in the app, the result sheet.
        compose.onAllNodesWithText("Call anyway").onLast().performClick()
        waitFor("How did the call go?")
        shot("09_call_result_sheet")
    }

    @Test fun leadSheetsAndTabs() {
        shell("/leads/101")
        waitFor("Call back and confirm Saturday's site visit")
        compose.onNode(hasText("Follow-up") and hasClickAction()).performClick()
        waitFor("Add a follow-up")
        shot("22_lead_follow_up_sheet")
    }

    @Test fun leadDetailsTab() {
        shell("/leads/101")
        waitFor("Call back and confirm Saturday's site visit")
        // The tab row sits below the lead's cards (new lead page): scroll it into view first.
        if (compose.onAllNodes(hasText("Details") and hasClickAction()).fetchSemanticsNodes().isEmpty()) {
            runCatching { compose.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Details")) }
            compose.waitForIdle()
        }
        compose.onAllNodes(hasText("Details") and hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
        shot("23_lead_details_tab")
    }

    @Test fun followUps() {
        shell("/followups")
        waitFor("Sneha Kulkarni", substring = true)
        shot("10_follow_ups")
    }

    @Test fun callingSession() {
        shell("/dial")
        waitFor("Sneha Kulkarni", substring = true)
        shot("11_calling_session")
    }

    @Test fun notifications() {
        shell("/notifications")
        waitFor("New Hot lead: Imran Shaikh")
        shot("13_notifications")
    }

    @Test fun more() {
        shell(null)
        waitFor("Priya Nair", substring = true)
        compose.onAllNodes(hasText("Me") and hasClickAction()).onLast().performClick()
        waitFor("App permissions")
        shot("14_more")
    }

    // ---------- Loading, empty, error and offline states ----------

    @Test fun homeLoading() {
        crm.slowHome = true
        shell(null)
        waitFor("New today")
        Thread.sleep(300)
        shot("16_home_loading")
    }

    @Test fun leadsNoMatch() {
        crm.empty = true
        shell("/leads")
        waitFor("Rohan Mehta")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Wagholi")
        waitFor("No lead matches", substring = true)
        shot("17_leads_no_match")
    }

    @Test fun followUpsDoneEmpty() {
        crm.empty = true
        shell("/followups")
        waitFor("Sneha Kulkarni", substring = true)
        compose.onAllNodes(hasText("Done") and hasClickAction()).onFirst().performClick()
        waitFor("No finished follow-ups yet")
        shot("18_follow_ups_done_empty")
    }

    @Test fun notificationsEmpty() {
        crm.empty = true
        shell("/notifications")
        waitFor("All quiet")
        shot("19_notifications_empty")
    }

    @Test fun offlineBanner() {
        // Nothing answers at the CRM's address: every request fails like a phone with no signal.
        server.shutdown()
        shell(null)
        waitFor("You're offline", substring = true)
        shot("20_offline")
    }

    @Test fun errorSnackbar() {
        crm.failWrites = true
        shell("/followups")
        waitFor("Sneha Kulkarni", substring = true)
        // The first "Done" is the view switch at the top; the next one is on the first card.
        compose.onAllNodes(hasText("Done") and hasClickAction())[1].performClick()
        waitFor("already closed", substring = true)
        shot("21_error_snackbar")
    }

    // ---------- AI assistant ----------

    private val noActions = AssistantActions(
        ask = {}, mic = {}, stop = {}, newChat = {}, mute = {}, read = {}, pickLang = {}, wake = {},
        confirm = { _, _, _ -> }, cancel = {}, refresh = { _, _ -> },
    )

    private fun assistant(ui: AssistantUi, wakeOn: Boolean, wakeUi: VoiceHub.WakeUi) {
        // The open card counts down every second: step the clock by hand so the test never waits on it.
        compose.mainClock.autoAdvance = false
        show {
            AssistantContent(
                ui = ui, config = FakeData.voiceConfig, lang = VoiceLang.En, wakeUi = wakeUi, wakeOn = wakeOn,
                wakeAllowed = true, voiceAllowed = true, role = FakeData.me.user.role,
                nav = AssistantNav(back = {}), actions = noActions,
            )
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    @Test fun assistantAnswer() {
        val card = CardView(
            id = 9, key = "c9", tool = "create_task", label = "Add a follow-up",
            summary = "Call back Imran Shaikh today at 6:00 pm",
            question = "remind me to call Imran at 6",
            records = listOf(CardRecord(leadId = 103, name = "Imran Shaikh", from = "No follow-up", to = "Call back · 6:00 pm")),
            count = 1, status = "pending", expiresAt = FakeData.at(15), voiceOk = true,
        )
        val ui = AssistantUi(
            lines = listOf(
                ChatLine(1, mine = true, text = "Which hot leads haven't I called today?"),
                ChatLine(
                    2, mine = false,
                    text = "3 Hot leads have no call from you today:\n" +
                        "1. Imran Shaikh: 4 BHK at Skyline, Baner, ₹2.1 Cr. Enquired 12 minutes ago, nobody has called yet.\n" +
                        "2. Aditya Rao: 3 BHK at Greens, Wakad. Negotiating the floor rise with Neha.\n" +
                        "3. Rohan Mehta: visiting Saturday, waiting for the cost sheet.\n\n" +
                        "Start with Imran while the enquiry is fresh.",
                    tools = listOf(ToolUse("search_leads", "Searched your leads"), ToolUse("list_calls", "Checked today's calls")),
                ),
                ChatLine(3, mine = true, text = "Remind me to call Imran at 6"),
                ChatLine(4, mine = false, text = "I've prepared this follow-up. Nothing is saved until you tap Yes.", card = card),
            ),
            reading = 2,
            conversationId = 55,
        )
        assistant(ui, wakeOn = false, wakeUi = VoiceHub.WakeUi.Off)
        shot("12a_assistant_answer")
    }

    @Test fun assistantListening() {
        val ui = AssistantUi(phase = Phase.Listening, partial = "show me site visits for this Saturday")
        assistant(ui, wakeOn = true, wakeUi = VoiceHub.WakeUi.Paused)
        shot("12b_assistant_listening")
    }
}
