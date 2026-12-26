package com.archstone.connect.lead

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.lead.LeadDetailScreen
import com.archstone.connect.ui.lead.LeadDetailViewModel
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.waitUntilDrawn
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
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

/** The admin's shared-lead screens on a narrow phone with large text (360dp, 1.3x) and long names: nothing may be cut off or out of reach. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", application = ScreenshotApp::class)
class SharedLeadSmallPhoneTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
        const val LONG = "Venkatanarasimha Subramaniam"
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

    /** The usual shared lead, with one very long name and long talk time. */
    private class LongNames(shared: Boolean) : Dispatcher() {
        val base = SharedFake("admin", shared)
        override fun dispatch(request: RecordedRequest): MockResponse {
            val r = base.dispatch(request)
            val text = r.getBody()?.readUtf8() ?: return r
            return r.setBody(text.replace("Vikram Joshi", LONG).replace("\"talk_seconds\":512", "\"talk_seconds\":45296"))
        }
    }

    private fun show(shared: Boolean = true) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        server = MockWebServer().apply { dispatcher = LongNames(shared); start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides SnackbarHostState()) {
                ArchstoneTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        LeadDetailScreen(LeadDetailViewModel(graph, Session(SharedJson.admin), 101), onBack = {}, onOpenLead = {}, onBookVisit = {})
                    }
                }
            }
        }
        waitFor("Rahul Deshmukh")
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/shared_small_${name}_${if (dark) "dark" else "light"}.png")
    }

    private fun seen(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntilDrawn(20_000) { seen(text) }
    private fun reveal(text: String) = compose.waitUntilDrawn(20_000) {
        runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true)) }
        seen(text)
    }

    private fun action(label: String) {
        compose.onNodeWithContentDescription("More actions").performClick()
        waitFor("Lead actions")
        val n = compose.onAllNodes(hasText(label) and hasClickAction()).onLast()
        runCatching { n.performScrollTo() }
        n.performClick()
        compose.waitForIdle()
    }

    @Test fun peopleAndTimeline() {
        show()
        reveal("Next visit:")
        shot("01_people")
        reveal("Add a person")
        shot("02_actions")
        reveal("Wants a high floor")
        shot("03_timeline")
    }

    @Test fun personMenu() {
        show()
        reveal("Next visit:")
        compose.onNodeWithContentDescription("Change $LONG").performScrollTo().performClick()
        waitFor("Remove from this lead")
        shot("04_person_menu")
    }

    @Test fun stopEveryone() {
        show()
        action("Stop everyone")
        waitFor("Stop everyone?")
        shot("05_stop")
    }

    @Test fun shareWindow() {
        show(shared = false)
        action("Share with several people")
        waitFor("Choose at least two people")
        compose.onAllNodes(hasText("Neha Deshpande") and hasClickAction()).onLast().performClick()
        waitFor("2 of 5 chosen")
        shot("06_share")
    }
}
