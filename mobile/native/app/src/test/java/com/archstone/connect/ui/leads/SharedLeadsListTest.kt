package com.archstone.connect.ui.leads

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.LeadPerson
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.lead.SharedJson
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.waitUntilDrawn
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Shared leads on the Leads list: an admin's chip, tag and "Share with"; for a caller the list is what it always was. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", application = ScreenshotApp::class)
class SharedLeadsListTest {
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager)
                .addActivityIfNotPresent(ComponentName(RuntimeEnvironment.getApplication(), ComponentActivity::class.java))
        }
    }).around(compose)

    /** The usual Leads fake, plus the shared-lead routes. The first lead says it is shared, whoever asks (a wrong server). */
    private class Fake : Dispatcher() {
        val base = LeadsFake()
        val asked: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        @Volatile var shareBody = ""
        private fun ok(b: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(b)

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            asked += request.requestUrl.toString()
            return when {
                path == "/api/shared-leads/settings" -> ok("""{"settings":{"enabled":true,"max_people":5,"gap_minutes":60,"daily_limit":3}}""")
                path == "/api/shared-leads/people-options" -> ok(SharedJson.options)
                path == "/api/leads/share" -> { shareBody = request.body.readUtf8(); ok("""{"ok":true,"shared":[],"people":[9,12],"skipped":[{"lead_id":101,"name":"Rohan Mehta","reason":"This lead is booked."}]}""") }
                path == "/api/leads" && request.method == "GET" -> {
                    val leads = FakeData.leads.mapIndexed { i, l -> if (i == 0) l.copy(shared = true, people = listOf(LeadPerson(9, "Vikram Joshi"), LeadPerson(12, "Neha Deshpande"))) else l }
                    ok(CrmJson.encodeToString(LeadsListPage.serializer(), LeadsListPage(leads = leads, total = leads.size)))
                }
                else -> base.dispatch(request)
            }
        }
    }

    private val fake = Fake()
    private lateinit var server: MockWebServer
    private lateinit var graph: AppGraph

    private fun show(user: User) {
        server = MockWebServer().apply { dispatcher = fake; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
        val vm = LeadsViewModel(graph, Session(Me(user = user)), FakeData.clock)
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides SnackbarHostState()) {
                ArchstoneTheme(dark = false) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { LeadsScreen(vm, MutableStateFlow(null), consumePreset = {}, onOpenLead = {}) }
                }
            }
        }
        waitFor(FakeData.leads.first().name)
    }

    @After fun tearDown() { graph.live.stop(); runCatching { server.shutdown() } }

    private fun seen(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntilDrawn(20_000) { seen(text) }
    private fun pickFirst() = compose.onAllNodesWithText(FakeData.leads.first().name).onFirst().performTouchInput { longClick() }

    @Test fun anAdminSharesPickedLeadsAndReadsWhatWasLeftOut() {
        show(User(id = 1, name = "Owner", role = "admin", permissions = listOf("lead.reassign")))
        waitFor("Shared, 2 people")
        pickFirst()
        waitFor("Share with")
        compose.waitForIdle(); captureScreenRoboImage("screenshots/shared_10_bulk_bar.png")
        compose.onAllNodes(hasText("Share with") and hasClickAction()).onFirst().performClick()
        waitFor("Neha Deshpande")
        listOf("Vikram Joshi", "Neha Deshpande").forEach { compose.onAllNodes(hasText(it) and hasClickAction()).onLast().performClick(); compose.waitForIdle() }
        waitFor("2 of 5 chosen")
        captureScreenRoboImage("screenshots/shared_11_bulk_share.png")
        compose.onAllNodes(hasText("Share") and hasClickAction()).onLast().performClick()
        waitFor("This lead is booked.")
        assertTrue(fake.shareBody, fake.shareBody.contains("\"to\":\"selected\"") && fake.shareBody.contains("\"user_id\":12"))
    }

    @Test fun aCallersListSaysNothingEvenIfAServerDid() {
        show(User(id = 9, name = "Vikram Joshi", role = "telecaller"))
        pickFirst()
        waitFor("Stage")
        compose.waitForIdle()
        assertFalse(seen("Shared")); assertFalse(seen("Share with"))
        assertTrue(fake.asked.toString(), fake.asked.none { it.contains("shared-leads") })
    }
}
