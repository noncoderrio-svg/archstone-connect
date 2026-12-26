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
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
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
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

/** A shared lead on the lead page: everything for an admin, one's own people for a manager, and nothing at all for a caller. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class SharedLeadScreensTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }

    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    private lateinit var server: MockWebServer
    private lateinit var fake: SharedFake
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"

    private fun show(me: Me, shared: Boolean = true) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        fake = SharedFake(me.user.role, shared)
        server = MockWebServer().apply { dispatcher = fake; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides SnackbarHostState()) {
                ArchstoneTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        LeadDetailScreen(LeadDetailViewModel(graph, Session(me), 101), onBack = {}, onOpenLead = {}, onBookVisit = {})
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
        captureScreenRoboImage("screenshots/shared_${name}_$mode.png")
    }

    private fun seen(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntilDrawn(20_000) { seen(text) }
    private fun waitForPost(method: String, path: String) = compose.waitUntilDrawn(10_000) { fake.posts.any { it.first == method && it.second == path } }

    private fun reveal(text: String) {
        compose.waitUntilDrawn(20_000) {
            if (!seen(text)) runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true)) }
            seen(text)
        }
    }

    private fun click(text: String) {
        reveal(text)
        val n = compose.onAllNodes(hasText(text) and hasClickAction()).onLast()
        runCatching { n.performScrollTo() }
        n.performClick()
        compose.waitForIdle()
    }

    private fun action(label: String) {
        compose.onNodeWithContentDescription("More actions").performClick()
        waitFor("Lead actions")
        click(label)
    }

    // ---------- Admin ----------

    @Test fun adminSeesOneCardPerPersonAndOneTimeline() {
        show(SharedJson.admin)
        reveal("Everyone")
        shot("01_people")
        reveal("Archstone Heights")
        reveal("Marked do not contact")
        reveal("Customer safety")
        shot("02_people_actions")
        reveal("What everyone did")
        reveal("Wants a high floor")
        reveal("by Vikram Joshi")
        reveal("Stage: Contacted")
        shot("03_timeline")
    }

    @Test fun choosingAPersonShowsOnlyTheirWork() {
        show(SharedJson.admin)
        reveal("Everyone")
        compose.onAllNodes(hasText("Neha Deshpande") and hasClickAction()).onFirst().performClick()
        reveal("What Neha Deshpande did")
        compose.waitUntilDrawn(10_000) { fake.gets.any { it.contains("/work?person=12") } && fake.gets.any { it.contains("/calls?") && it.contains("person=12") } }
        reveal("Stage: Contacted")
        compose.waitForIdle()
        assertFalse("someone else's note", seen("Wants a high floor"))
        assertTrue("someone else's recording", compose.onAllNodesWithContentDescription("Play Vikram Joshi's recording").fetchSemanticsNodes().isEmpty())
        shot("04_one_person")
    }

    @Test fun aRecordingCanBePlayedFromTheTimeline() {
        show(SharedJson.admin)
        reveal("What everyone did")
        compose.waitUntilDrawn(20_000) {
            runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasContentDescription("Play Vikram Joshi's recording")) }
            compose.onAllNodesWithContentDescription("Play Vikram Joshi's recording").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun whatAPersonNotedOpensOnTheirCard() {
        show(SharedJson.admin)
        reveal("What they noted")
        assertEquals("nothing noted, nothing shown", 1, compose.onAllNodesWithText("What they noted").fetchSemanticsNodes().size)
        assertFalse(seen("Prefers the east wing"))
        click("What they noted")
        reveal("Prefers the east wing")
        reveal("₹1.75 Cr")
        assertFalse("opening it does not choose the person", seen("What Vikram Joshi did"))
        shot("10_noted")
    }

    @Test fun openWorkCanBeGivenToSomeone() {
        show(SharedJson.admin)
        compose.waitUntilDrawn(20_000) {
            runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasContentDescription("Change Neha Deshpande")) }
            compose.onAllNodesWithContentDescription("Change Neha Deshpande").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Change Neha Deshpande").performScrollTo().performClick()
        waitFor("Give open work")
        click("Give open work")
        waitFor("Give open work to Neha Deshpande")
        shot("11_give_work")
        assertTrue(fake.posts.none { it.first == "PATCH" })
        click("Give work")
        waitForPost("PATCH", "/api/leads/101/people/12")
        assertEquals("""{"work_from":15}""", fake.posts.first { it.first == "PATCH" }.third)
    }

    @Test fun aStageChangeAsksWhosePartFirst() {
        show(SharedJson.admin)
        action("Change stage")
        waitFor("Whose stage?")
        shot("05_whose_part")
        click("Neha Deshpande")
        waitFor("Move to stage")
        assertTrue(fake.posts.none { it.second.endsWith("/stage") })
        compose.onAllNodes(hasText("Move") and hasClickAction()).onFirst().performClick()
        waitForPost("POST", "/api/leads/101/stage")
        assertTrue(fake.posts.first { it.second.endsWith("/stage") }.third.contains("\"person_id\":12"))
    }

    @Test fun stopEveryoneNeedsItsOwnConfirm() {
        show(SharedJson.admin)
        action("Stop everyone")
        waitFor("Stop everyone?")
        shot("06_stop_everyone")
        assertTrue(fake.posts.none { it.second.endsWith("/stop") })
        click("Stop everyone")
        waitForPost("POST", "/api/leads/101/stop")
        assertEquals("""{"on":true,"reason":""}""", fake.posts.first { it.second.endsWith("/stop") }.third)
    }

    @Test fun sharingALeadWithOneOwner() {
        show(SharedJson.admin, shared = false)
        assertFalse(seen("Everyone"))
        assertTrue("no people page for a lead with one owner", fake.gets.none { it.endsWith("/people") })
        action("Share with several people")
        waitFor("Choose at least two people")
        compose.onAllNodes(hasText("Neha Deshpande") and hasClickAction()).onLast().performClick()
        waitFor("2 of 5 chosen")
        waitFor("Callers will not see each other.")
        shot("07_share")
        click("Share")
        waitForPost("POST", "/api/leads/share")
        assertEquals("""{"lead_ids":[101],"to":"selected","people":[{"user_id":9},{"user_id":12}],"main_user_id":9}""", fake.posts.first { it.second == "/api/leads/share" }.third)
    }

    // ---------- Manager: their own people, and no word about others ----------

    @Test fun aManagerSeesTheirPeopleReadOnly() {
        show(Me(User(id = 7, name = "Asha Patil", role = "sourcing_manager", permissions = listOf("lead.reassign")), features = mapOf("calls" to false, "ai" to false)))
        click("People")
        reveal("Archstone Heights")
        shot("08_manager")
        reveal("Stage: Contacted")
        listOf("by Vikram Joshi", "Everyone", "everyone", "Kiran More", "Customer safety", "Stop everyone", "Add a person", "shared").forEach { assertFalse(it, seen(it)) }
        assertTrue(compose.onAllNodesWithContentDescription("Change Neha Deshpande").fetchSemanticsNodes().isEmpty())
    }

    @Test fun aManagerWithOnePersonGetsNoPeopleTab() {
        show(Me(User(id = 8, name = "Kavita Rao", role = "closing_manager", permissions = listOf("lead.reassign")), features = mapOf("calls" to false, "ai" to false)))
        compose.waitUntilDrawn(20_000) { fake.gets.any { it.contains("/people") } }
        compose.waitForIdle()
        reveal("Add a note")
        listOf("People", "My team", "Neha Deshpande").forEach { assertFalse(it, seen(it)) }
    }

    // ---------- Caller: today's page, and the app does not even ask ----------

    @Test fun aCallerGetsNoHintAtAll() {
        show(Me(User(id = 9, name = "Vikram Joshi", role = "telecaller"), features = mapOf("calls" to false, "ai" to false)))
        reveal("Add a note")
        compose.waitForIdle()
        listOf("People", "Everyone", "Neha Deshpande", "Kiran More", "Shared", "Share with", "Stop everyone").forEach { assertFalse(it, seen(it)) }
        assertTrue(fake.gets.toString(), fake.gets.none { it.contains("/people") || it.contains("/work") || it.contains("shared-leads") })
        compose.onNodeWithContentDescription("More actions").performClick()
        waitFor("Lead actions")
        listOf("Share", "Stop everyone").forEach { assertFalse(it, seen(it)) }
        shot("09_caller")
    }
}
