package com.archstone.connect.ui.queue

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.campaign.CampaignLeadsScreen
import com.archstone.connect.ui.campaign.CampaignLeadsViewModel
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.hot.HotLeadsScreen
import com.archstone.connect.ui.hot.HotLeadsViewModel
import com.archstone.connect.ui.inbox.InboxListScreen
import com.archstone.connect.ui.inbox.InboxListViewModel
import com.archstone.connect.ui.inbox.InboxThreadScreen
import com.archstone.connect.ui.inbox.InboxThreadViewModel
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.util.Collections
import java.util.Locale
import java.util.TimeZone

/** A pretend CRM serving the four screens' routes with the server's own JSON (see [WorkFakes]); it records writes. */
class WorkCrm : Dispatcher() {
    val writes: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
    val reads: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var thread = WorkFakes.thread
    var numbers = WorkFakes.numbersStaff
    /** The first reassignment without a reason answers 428, as the server does for protected leads. */
    var protectAssign = true

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
        val path = url.encodedPath
        if (request.method == "POST") {
            val body = request.body.readUtf8()
            writes += path to body
            return when {
                path == "/api/leads/assign" && protectAssign && "override_reason" !in body ->
                    json("""{"error":"1 lead is protected (hot). Give a reason to move it."}""", 428)
                path.startsWith("/api/inbox/") || path == "/api/leads/assign" || path.endsWith("/note") || path.endsWith("/labels") -> json("""{"ok":true}""", 201)
                path.endsWith("/ai/draft") -> json("""{"text":"Hi Ravi, **Saturday 11 am** works for the visit."}""")
                else -> json("""{"ok":true}""")
            }
        }
        reads += url.toString().substringAfter(url.host + ":" + url.port)
        return when (path) {
            "/api/queue" -> json(if (url.queryParameter("tab") == "hot") WorkFakes.queue.replace("\"tab\":\"fresh\"", "\"tab\":\"hot\"") else WorkFakes.queue)
            "/api/hot-board" -> json(WorkFakes.hotBoard)
            "/api/projects" -> json(WorkFakes.projects)
            "/api/directory" -> json(WorkFakes.directory)
            "/api/leads" -> json(WorkFakes.campaign)
            "/api/dialer/lists" -> json(WorkFakes.lists)
            "/api/inbox" -> json(WorkFakes.inbox)
            "/api/inbox/101" -> json(thread)
            "/api/wa-numbers/mine" -> json(numbers)
            "/api/templates" -> json(WorkFakes.templates)
            "/api/media" -> json(WorkFakes.media)
            else -> MockResponse().setResponseCode(404).setBody("""{"error":"Not found."}""")
        }
    }
}

/**
 * Hot leads, My work queue, Campaign leads and the WhatsApp inbox on a phone (412 × 915 dp), light and dark, driven
 * by their real view models against [WorkCrm]. `gradlew recordRoborazziDebug` writes app/screenshots/work_*.png;
 * a normal test run checks the screens render and that sends reach the server with the right body.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class WorkScreensTest(private val dark: Boolean) {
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
    private lateinit var crm: WorkCrm
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        crm = WorkCrm()
        server = MockWebServer().apply { dispatcher = crm; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalClock provides WorkFakes.clock) {
            ArchstoneTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
        }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/work_${name}_$mode.png")
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForWrite(path: String): String {
        compose.waitUntilDrawn(20_000) { crm.writes.any { it.first == path } }
        return crm.writes.last { it.first == path }.second
    }

    private val manager = Session(WorkFakes.me(role = "sourcing_manager", permissions = listOf("whatsapp.send", "lead.reassign", "ai.use")))
    private val staff = Session(WorkFakes.me())

    // ---------- My work queue ----------

    @Test fun workQueue() {
        show { WorkQueueScreen(WorkQueueViewModel(graph), WorkQueueNav(back = {}, openLead = {}, nextBest = {})) }
        waitFor("Ravi Kumar")
        waitFor("14 / 40")
        shot("queue")
        // A tap on the Hot leads tile opens that tab: the server is asked for tab=hot.
        compose.onAllNodes(hasText("Hot leads") and hasClickAction()).onFirst().performClick()
        compose.waitUntilDrawn(20_000) { crm.reads.any { it.contains("/api/queue?tab=hot") } }
    }

    // ---------- Hot leads ----------

    @Test fun hotLeads() {
        show { HotLeadsScreen(HotLeadsViewModel(graph, manager), back = {}, openLead = {}) }
        // The urgent "Not called" column opens first.
        waitFor("Arjun Mehta")
        waitFor("Set hot by a person")
        shot("hot_leads")
        compose.onNodeWithText("Negotiation").performScrollTo().performClick()
        waitFor("Kavita Rao")
        waitFor("In negotiation")
    }

    @Test fun hotLeadsOwnerFilter() {
        show { HotLeadsScreen(HotLeadsViewModel(graph, manager), back = {}, openLead = {}) }
        waitFor("Arjun Mehta")
        compose.onNodeWithText("Everyone").performClick()
        // Only lead roles in the manager's team: never the admin, never another team.
        waitFor("Neha Deshpande")
        assertTrue(compose.onAllNodesWithText("Rahul (other team)").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Vikram Joshi").performClick()
        compose.waitUntilDrawn(20_000) { crm.reads.any { it.contains("/api/hot-board?owner=9") } }
    }

    // ---------- Campaign leads ----------

    @Test fun campaignLeads() {
        show { CampaignLeadsScreen(CampaignLeadsViewModel(graph), back = {}, openLead = {}, startCalling = {}) }
        waitFor("Prakash Gupta")
        waitFor("From campaign: CP list - December")
        waitFor("CP list - December (CP list)")
        shot("campaign_leads")
        compose.onAllNodes(hasText("Interested") and hasClickAction()).onFirst().performClick()
        compose.waitUntilDrawn(20_000) { crm.reads.any { it.contains("kind=campaign") && it.contains("disposition=Interested") } }
    }

    // ---------- WhatsApp inbox ----------

    @Test fun inboxList() {
        crm.numbers = WorkFakes.numbersMonitor
        show { InboxListScreen(InboxListViewModel(graph, manager), back = {}, open = {}) }
        waitFor("Ravi Kumar")
        waitFor("Sales 1: Can I visit on Saturday?")
        shot("inbox_list")
        compose.onNodeWithText("Unread").performClick()
        compose.waitUntilDrawn(20_000) { crm.reads.any { it.contains("/api/inbox?") && it.contains("unread=1") } }
    }

    @Test fun inboxThreadSendsAReply() {
        show { InboxThreadScreen(InboxThreadViewModel(graph, staff, 101), graph, back = {}, openLead = {}) }
        waitFor("Can I visit on Saturday?")
        waitFor("Book a site visit")
        shot("inbox_thread")
        compose.onNode(hasSetTextAction() and hasText("Type a reply")).performTextInput("Sure, see you at 11 am.")
        compose.onNode(hasContentDescription("Send") and hasClickAction()).performClick()
        assertEquals("""{"body":"Sure, see you at 11 am."}""", waitForWrite("/api/inbox/101/text"))
    }

    @Test fun inboxThreadClosedWindowSendsATemplate() {
        crm.thread = WorkFakes.threadClosed
        show { InboxThreadScreen(InboxThreadViewModel(graph, staff, 101), graph, back = {}, openLead = {}) }
        waitFor("WhatsApp allows free text only", substring = true)
        shot("inbox_thread_closed")
        compose.onNode(hasText("Send template") and hasClickAction()).performClick()
        waitFor("site_visit_invite")
        // Only approved templates are offered.
        assertTrue(compose.onAllNodesWithText("price_update").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("site_visit_invite").performClick()
        waitFor("would you like to visit", substring = true)
        shot("inbox_template_sheet")
        compose.onNode(hasText("Send") and hasClickAction()).performClick()
        assertEquals("""{"template_id":1}""", waitForWrite("/api/inbox/101/template"))
    }

    @Test fun inboxThreadBlocked() {
        crm.thread = WorkFakes.threadBlocked
        show { InboxThreadScreen(InboxThreadViewModel(graph, staff, 101), graph, back = {}, openLead = {}) }
        waitFor("This customer opted out of WhatsApp messages.")
        assertTrue(compose.onAllNodesWithText("Type a reply").fetchSemanticsNodes().isEmpty())
    }

    @Test fun protectedLeadNeedsAReasonToReassign() {
        show { InboxThreadScreen(InboxThreadViewModel(graph, manager, 101), graph, back = {}, openLead = {}) }
        waitFor("Can I visit on Saturday?")
        compose.onNode(hasContentDescription("Assign conversation") and hasClickAction()).performClick()
        waitFor("Asha Patil")
        compose.onNodeWithText("Asha Patil").performClick()
        waitFor("Move protected leads?")
        compose.onNode(hasSetTextAction() and hasText("Reason")).performTextInput("Customer asked for Asha")
        compose.onNode(hasText("Move with this reason") and hasClickAction()).performClick()
        compose.waitUntilDrawn(20_000) { crm.writes.count { it.first == "/api/leads/assign" } == 2 }
        assertEquals("""{"lead_ids":[101],"owner_id":7,"override_reason":"Customer asked for Asha"}""", crm.writes.last { it.first == "/api/leads/assign" }.second)
    }

    @Test fun readOnlyRoleSeesNoReplyBox() {
        show { InboxThreadScreen(InboxThreadViewModel(graph, Session(WorkFakes.me(role = "payment_followup")), 101), graph, back = {}, openLead = {}) }
        waitFor("Can I visit on Saturday?")
        assertTrue(compose.onAllNodesWithText("Type a reply").fetchSemanticsNodes().isEmpty())
    }
}
