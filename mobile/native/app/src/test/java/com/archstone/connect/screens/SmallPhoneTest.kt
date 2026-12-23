package com.archstone.connect.screens

import com.archstone.connect.waitUntilDrawn
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import android.content.ComponentName
import android.graphics.Rect
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.ui.admin.dialer.DialerNav
import com.archstone.connect.ui.admin.dialer.DialerScreen
import com.archstone.connect.ui.calls.CallResultSheet
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.shell.Shell
import com.archstone.connect.ui.signin.SignInScreen
import com.archstone.connect.ui.signin.SignInViewModel
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
import org.robolectric.shadows.ShadowDialog
import java.util.Locale
import java.util.TimeZone

/**
 * The daily screens on the hardest phone: 360 x 740 dp, 1.3x text, edge to edge with a status bar (28dp) and the three
 * button bar (48dp). Checks that the main button is whole and clear of both bars, and writes screenshots/small_*.png.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", application = ScreenshotApp::class)
class SmallPhoneTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))

        // xhdpi: 2 px to a dp.
        const val STATUS = 28 * 2
        const val NAV = 48 * 2
        const val KEYBOARD = 290 * 2
        const val HEIGHT = 740 * 2
    }

    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setFontScale(1.3f)
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    private lateinit var server: MockWebServer
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        server = MockWebServer().apply { dispatcher = FlowCrm(FakeCrm()); start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    /** Gives [view]'s window the phone's bars, and the keyboard when [keyboard] is set. */
    private fun bars(view: View, keyboard: Boolean = false) {
        val b = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, NAV))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (keyboard) KEYBOARD else 0))
            .setVisible(WindowInsetsCompat.Type.ime(), keyboard)
        ViewCompat.dispatchApplyWindowInsets(view, b.build())
    }

    private fun show(content: @Composable () -> Unit) {
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) {
                ArchstoneTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
                }
            }
        }
        compose.runOnUiThread { bars(compose.activity.window.decorView) }
        compose.waitForIdle()
    }

    private fun shell(link: String?, me: Me = FakeData.me) {
        val pending = MutableStateFlow(link)
        show { Shell(graph, Session(me), if (dark) ThemeChoice.Dark else ThemeChoice.Light, pending, { pending.value = null }, {}) }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/small_${name}_$mode.png")
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** The control is fully on screen, between the bars, and at least 44dp tall (nothing squeezed or cut). */
    private fun assertClear(m: SemanticsMatcher, bottom: Int = HEIGHT - NAV) {
        val n = compose.onAllNodes(m and hasClickAction()).onLast().fetchSemanticsNode()
        val b = n.boundsInWindow
        val r = Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
        assertTrue("under the status bar: $r", r.top >= STATUS)
        assertTrue("under the bottom bar or keyboard ($bottom): $r", r.bottom <= bottom)
        assertTrue("off the side: $r", r.left >= 0 && r.right <= 720)
        assertTrue("shown height ${r.height()} of ${n.size.height}", r.height() >= 88 && r.height() >= n.size.height - 2)
    }

    /** Every line with this text shows all of it: nothing shortened, clipped or broken inside the word. */
    private fun assertWhole(vararg texts: String) = texts.forEach { t ->
        val nodes = compose.onAllNodes(hasText(t), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("no $t", nodes.isNotEmpty())
        nodes.forEach { n ->
            val got = mutableListOf<TextLayoutResult>()
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(got)
            got.forEach { r ->
                val last = r.lineCount - 1
                val wide = (0..last).maxOf { l -> r.getLineRight(l) - r.getLineLeft(l) }
                val facts = "$t is cut: words $wide x ${r.getLineBottom(last)}, room ${r.size}, at ${n.boundsInWindow}"
                assertTrue(facts, !r.isLineEllipsized(last) && !r.didOverflowHeight && r.getLineEnd(last) >= t.length && wide <= r.size.width + 1f)
                (0 until r.lineCount - 1).forEach { l -> assertTrue("$t breaks inside a word", t[r.getLineEnd(l) - 1] in " -" ) }
            }
        }
    }

    @Test fun signIn() {
        show { SignInScreen(SignInViewModel(graph.auth), demoMode = false) }
        waitFor("Sign in")
        shot("sign_in")
        assertClear(hasText("Sign in"))
    }

    @Test fun home() {
        shell(null, FakeData.me.copy(user = FakeData.me.user.copy(name = "Vikram Joshi", role = "telecaller")))
        waitFor("412 / 600")
        shot("home")
        assertClear(hasContentDescription("Notifications"))
        listOf("Home", "Leads", "Follow-ups", "Me").forEach { assertClear(hasText(it)) }
    }

    @Test fun homeManager() {
        shell(null)
        waitFor("Priya Nair")
        shot("home_manager")
        assertWhole("Follow-ups", "Start calling", "Ask AI")
    }

    @Test fun leads() {
        shell("/leads")
        waitFor("Rohan Mehta")
        shot("leads")
        assertClear(hasContentDescription("Filters"))
    }

    @Test fun me() {
        shell(null)
        waitFor("Next up")
        compose.onAllNodes(hasText("Me") and hasClickAction()).onLast().performClick()
        waitFor("App permissions")
        shot("me")
    }

    @Test fun leadDetail() {
        shell("/leads/101")
        waitFor("Call back and confirm Saturday's site visit")
        shot("lead")
        listOf("Call", "WhatsApp", "Note", "Follow-up").forEach { assertClear(hasText(it)) }
        assertWhole("WhatsApp", "Note", "Follow-up")
        // Scrolled: the bar takes over the name, whole and clear of the status bar.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(4)
        compose.waitForIdle()
        shot("lead_scrolled")
        assertWhole("Site Visit Scheduled", "Summarise", "What should I say?", "Activity", "Details", "Documents")
        val name = compose.onAllNodes(hasText("Rohan Mehta"), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInWindow
        assertTrue("the bar shows the name: $name", name.top >= STATUS && name.bottom <= STATUS + 60 * 2)
    }

    @Test fun calling() {
        shell("/dial")
        waitFor("Sneha Kulkarni", substring = true)
        shot("calling")
        listOf("Call Sneha", "Skip", "Open lead").forEach { assertClear(hasText(it)) }
        assertWhole("Call Sneha", "Skip", "Open lead")
    }

    /** The calling lists page has its own bar: "Calling" shows once, and the call button still clears the phone's buttons. */
    @Test fun callingFromTheListsPage() {
        show { DialerScreen(graph, Session(FakeData.me), DialerNav(back = {}, openLead = {}), startNow = true) }
        waitFor("Sneha Kulkarni", substring = true)
        shot("calling_list")
        assertEquals(1, compose.onAllNodesWithText("Calling").fetchSemanticsNodes().size)
        assertClear(hasText("Call Sneha"))
    }

    /** With the keyboard up, Save and Save later stay above it and the notes box is still reachable. */
    @Test fun callResultWithKeyboard() {
        show { CallResultSheet("Rohan Mehta", saving = false, error = null, onSave = { _, _, _ -> }, onLater = {}) }
        waitFor("How did the call go?")
        val sheet = { ShadowDialog.getLatestDialog().window!!.decorView }
        compose.runOnUiThread { bars(sheet()) }
        shot("call_result")
        assertClear(hasText("Save result"))
        assertClear(hasText("Save later"))
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Wants a corner flat")
        compose.runOnUiThread { bars(sheet(), keyboard = true) }
        shot("call_result_keyboard")
        assertClear(hasText("Save result"), bottom = HEIGHT - KEYBOARD)
        assertClear(hasText("Save later"), bottom = HEIGHT - KEYBOARD)
    }
}
