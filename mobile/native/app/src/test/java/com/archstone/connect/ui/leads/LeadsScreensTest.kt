package com.archstone.connect.ui.leads

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.design.CrmToastHost
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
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

/** A pretend CRM for the Leads page: the JSON shapes of server/routes/crm.ts and insights.ts. */
class LeadsFake : Dispatcher() {
    // Written on the server thread, read by waitUntil on the test thread: a list that is safe to iterate meanwhile.
    val gets: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    val posts: MutableList<Pair<String, String>> = java.util.concurrent.CopyOnWriteArrayList()
    @Volatile var empty = false
    @Volatile var protectFirstAssign = true

    private val masked = FakeData.leads.first().copy(id = 109, name = "Sunita Rane", phone = "+91 98•••• 4521", phoneMasked = true, labels = emptyList(), live = emptyList(), unreadCount = 0)
    private val page get() = LeadsListPage(
        leads = if (empty) emptyList() else listOf(masked) + FakeData.leads,
        total = if (empty) 0 else 249, page = 1, pageSize = 40,
        stageCounts = if (empty) emptyMap() else FakeData.leadsPage.stageCounts,
        resultCounts = if (empty) emptyMap() else mapOf("Interested" to 31, "Call Back" to 22, "Not Reachable" to 18, "Busy" to 9, "Low Budget" to 4),
        unassigned = 7, severalCallers = 5, duplicateGroups = 3, campaignHidden = 12,
        actions = listOf("Call back", "Meeting", "Send cost sheet", "Site visit"),
    )

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath
        val post = request.method == "POST"
        if (post || request.method == "DELETE") posts += path to request.body.readUtf8() else gets += url.toString()
        return when {
            path == "/api/leads" && post -> json("""{"id":131,"duplicate":false,"created":true}""", 201)
            path == "/api/leads" -> json(CrmJson.encodeToString(LeadsListPage.serializer(), page))
            path == "/api/leads-live" -> json("""{"live":{}}""")
            path == "/api/directory" -> json("""
                {"users":[{"id":7,"name":"Asha Patil","role":"sourcing_manager"},{"id":9,"name":"Vikram Joshi","role":"telecaller"},
                  {"id":11,"name":"Neha Deshpande","role":"closing_manager"},{"id":1,"name":"Owner","role":"admin"},{"id":14,"name":"Rahul (other team)","role":"telecaller"}],
                 "team_ids":[7,9,11],"canReassign":true,"customStages":[],
                 "labels":[{"name":"NRI","color":"violet"},{"name":"Investor","color":"gold"},{"name":"Referral","color":"teal"},{"name":"Loan approved","color":"green"}]}
            """.trimIndent())
            path == "/api/projects" -> json("""{"projects":[{"id":1,"name":"Archstone Skyline, Baner","status":"Active"},{"id":2,"name":"Archstone Greens, Wakad"},{"id":3,"name":"Archstone Riverside, Kharadi"}]}""")
            path == "/api/leads-campaigns" -> json("""{"campaigns":["Skyline launch","Greens Diwali"],"adsets":["Pune NRI 30-55","Wakad families"],"ads":["Video 1","Carousel 2"]}""")
            path == "/api/saved-filters" && post -> json("""{"ok":true}""", 201)
            path == "/api/saved-filters" -> json("""{"filters":[{"id":3,"name":"Hot Meta leads","query":"temperature=Hot&source=Meta+Ads"},{"id":4,"name":"Overdue in Baner","query":"overdue=1&project=1"}]}""")
            path.startsWith("/api/saved-filters/") -> json("""{"ok":true}""")
            path == "/api/leads/assign" -> {
                val body = posts.last().second
                if (protectFirstAssign && !body.contains("override_reason")) json("""{"error":"2 of these leads are protected (Hot, follow-up due or site visit). Give a reason to move them."}""", 428)
                else json("""{"ok":true,"overridden":2}""")
            }
            path == "/api/leads/auto-distribute" -> json("""{"assigned":5,"waiting":2}""")
            path.matches(Regex("/api/leads/\\d+/(stage|labels)")) -> json("""{"ok":true}""")
            path == "/api/leads/import" -> json("""{"created":2,"duplicates":1,"failed":[{"row":4,"reason":"Name and phone are required."}]}""")
            path == "/api/leads/parse-xlsx" -> json("""{"rows":[{"name":"Ravi Kumar","phone":"9820012345"}]}""")
            else -> json("""{"error":"Not found."}""", 404)
        }
    }
}

/**
 * The Leads page on a fake CRM, light and dark, phone size (412 x 915 dp): the list, the filter sheet, picking leads
 * with the bulk bar and its sheets, Add lead, Import and Save view. `gradlew recordRoborazziDebug` writes
 * app/screenshots/leads_*.png; a normal run checks every flow reaches the right server route.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class LeadsScreensTest(private val dark: Boolean) {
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
    private lateinit var fake: LeadsFake
    private lateinit var graph: AppGraph
    private lateinit var vm: LeadsViewModel
    private val mode get() = if (dark) "dark" else "light"
    private val opened = mutableListOf<Long>()
    private val inbox = mutableListOf<Long>()

    private val manager = Me(
        user = User(
            id = 7, name = "Asha Patil", role = "sourcing_manager",
            permissions = listOf("lead.create", "lead.import", "lead.export", "lead.reassign", "ai.use"),
        ),
        features = mapOf("dialer" to true, "ai" to true),
    )

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        fake = LeadsFake()
        server = MockWebServer().apply { dispatcher = fake; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/leads_${name}_$mode.png")
    }

    private fun show(me: Me = manager) {
        vm = LeadsViewModel(graph, Session(me), FakeData.clock)
        compose.setContent {
            val snackbar = remember { SnackbarHostState() }
            CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides snackbar) {
                ArchstoneTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) {
                            LeadsScreen(
                                vm, MutableStateFlow(null), consumePreset = {}, onOpenLead = { opened += it },
                                onOpenInbox = { inbox += it },
                            )
                            CrmToastHost(snackbar, Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
        waitFor("Rohan Mehta")
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForPost(match: (Pair<String, String>) -> Boolean) = compose.waitUntilDrawn(10_000) { fake.posts.any(match) }

    // The 3.0 rows are taller (flame + heat score, Jakarta type), so a lead further down the page may not be composed yet: bring it in.
    private fun reveal(text: String) {
        if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
            compose.waitForIdle()
        }
    }

    private fun click(text: String) { reveal(text); compose.onAllNodesWithText(text).onLast().performClick() }

    private fun pick(name: String) { reveal(name); compose.onNodeWithText(name).performTouchInput { longClick() } }

    // ---------- List ----------

    @Test fun list() {
        show()
        waitFor("All call results")
        waitFor("Interested")
        shot("01_list")
        assertTrue(fake.gets.any { it.contains("/api/leads?") && it.contains("kind=enquiries") && it.contains("page=1") })
    }

    @Test fun firstRun() {
        fake.empty = true
        vm = LeadsViewModel(graph, Session(manager), FakeData.clock)
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) {
                ArchstoneTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        LeadsScreen(vm, MutableStateFlow(null), consumePreset = {}, onOpenLead = {})
                    }
                }
            }
        }
        waitFor("No leads yet")
        shot("02_first_run")
    }

    @Test fun telecallerSeesNoImportExportOrAssign() {
        show(Me(User(id = 9, name = "Vikram Joshi", role = "telecaller", permissions = listOf("lead.create")), features = mapOf("dialer" to true)))
        pick("Rohan Mehta")
        waitFor("1 selected")
        assertTrue(compose.onAllNodesWithText("Assign").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Stage").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithContentDescription("Stop picking").performClick()
        compose.onNodeWithContentDescription("More lead actions").performClick()
        waitFor("Duplicates (3)")
        assertTrue(compose.onAllNodesWithText("Download Excel").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Import from Excel or CSV").fetchSemanticsNodes().isEmpty())
    }

    // ---------- Filters ----------

    @Test fun filterSheet() {
        show()
        compose.onNodeWithContentDescription("Filters").performClick()
        waitFor("Show leads")
        waitFor("Max budget")
        shot("03_filters")
    }

    @Test fun createdFilterReachesServer() {
        show()
        compose.onNodeWithContentDescription("Filters").performClick()
        waitFor("Show leads")
        compose.onNode(hasText("Created") and hasClickAction()).performClick()
        waitFor("Last 7 days")
        shot("04_filter_created")
        click("Last 7 days")
        click("Show leads")
        compose.waitUntilDrawn(10_000) { fake.gets.any { it.contains("created_from=2026-12-07T18") } }
    }

    @Test fun activeFilterChips() {
        show()
        compose.runOnIdle { vm.setFilters(LeadFilters(source = "Meta Ads", budget = "100-200", task = "overdue")) }
        waitFor("Source: Meta Ads")
        compose.waitUntilDrawn(10_000) { fake.gets.any { it.contains("source=Meta%20Ads") && it.contains("task=overdue") } }
        shot("05_active_filters")
    }

    @Test fun savedViewApplies() {
        show()
        compose.waitUntilDrawn(10_000) { compose.onAllNodesWithText("Rohan Mehta").fetchSemanticsNodes(); vm.ui.value.saved.isNotEmpty() }
        compose.onNodeWithContentDescription("Filters").performClick()
        waitFor("Saved view")
        compose.onNode(hasText("Saved view") and hasClickAction()).performScrollTo().performClick()
        waitFor("Hot Meta leads")
        shot("06_saved_views")
        click("Hot Meta leads")
        compose.waitUntilDrawn(10_000) { fake.gets.any { it.contains("temperature=Hot") && it.contains("source=Meta") } }
    }

    @Test fun saveView() {
        show()
        compose.runOnIdle { vm.setFilters(LeadFilters(temperature = "Hot", project = "1")) }
        compose.onNodeWithContentDescription("More lead actions").performClick()
        click("Save this view")
        waitFor("Name this view")
        compose.onNode(hasSetTextAction() and hasText("Name this view")).performTextInput("Hot in Baner")
        shot("07_save_view")
        click("Save view")
        waitForPost { it.first == "/api/saved-filters" && it.second.contains("Hot in Baner") && it.second.contains("temperature=Hot") }
    }

    // ---------- Bulk ----------

    @Test fun pickingShowsTheBulkBar() {
        show()
        pick("Rohan Mehta")
        waitFor("1 selected")
        click("Priya Nair")
        waitFor("2 selected")
        shot("08_picking")
    }

    @Test fun bulkAssignAsksForAReasonForProtectedLeads() {
        show()
        pick("Rohan Mehta")
        click("Priya Nair")
        waitFor("2 selected")
        click("Assign")
        waitFor("Choose who works them next")
        click("Vikram Joshi")
        shot("09_assign")
        assertTrue(compose.onAllNodesWithText("Rahul (other team)").fetchSemanticsNodes().isEmpty())
        click("Assign")
        waitFor("Move protected leads?")
        compose.onNode(hasSetTextAction() and hasText("Reason")).performTextInput("Owner on leave this week")
        shot("10_assign_reason")
        click("Move with this reason")
        waitForPost { it.first == "/api/leads/assign" && it.second.contains("override_reason") && it.second.contains("\"owner_id\":9") }
        waitFor("reassigned to Vikram Joshi", substring = true)
    }

    @Test fun bulkStageToLostNeedsReason() {
        show()
        pick("Rohan Mehta")
        waitFor("1 selected")
        click("Stage")
        waitFor("Each lead's history records the move")
        click("Lost")
        waitFor("Budget mismatch")
        click("Budget mismatch")
        shot("11_stage")
        click("Move")
        waitForPost { it.first == "/api/leads/101/stage" && it.second.contains("\"stage\":\"Lost\"") && it.second.contains("Budget mismatch") }
        waitFor("Undo")
    }

    @Test fun bulkLabelAndUndo() {
        show()
        pick("Priya Nair")
        waitFor("1 selected")
        click("Label")
        waitFor("Add label")
        click("Investor")
        shot("12_label")
        compose.onAllNodesWithText("Add label").onLast().performClick()
        waitForPost { it.first == "/api/leads/102/labels" && it.second.contains("Investor") && it.second.contains("Loan approved") }
        waitFor("Undo")
        click("Undo")
        waitForPost { it.first == "/api/leads/102/labels" && it.second == """{"labels":["Loan approved"]}""" }
    }

    // ---------- Add, import, WhatsApp ----------

    @Test fun addLead() {
        show()
        compose.onAllNodesWithText("Add lead").onFirst().performClick()
        waitFor("Full name *")
        compose.onNode(hasSetTextAction() and hasText("Full name *")).performTextInput("Ravi Kumar")
        compose.onNode(hasSetTextAction() and hasText("Phone *")).performTextInput("9820012345")
        shot("13_add_lead")
        click("Add lead")
        waitForPost { it.first == "/api/leads" && it.second.contains("\"name\":\"Ravi Kumar\"") && it.second.contains("\"source\":\"Manual\"") }
        waitFor("Lead added")
        compose.runOnIdle { assertEquals(listOf(131L), opened) }
    }

    @Test fun importFromCsv() {
        show()
        compose.onNodeWithContentDescription("More lead actions").performClick()
        click("Import from Excel or CSV")
        waitFor("Download template")
        shot("14_import")
        compose.runOnIdle { vm.readFile("expo-leads.csv", "name,phone,project\nRavi Kumar,9820012345,Archstone Skyline\nMeena Shah,9822098220,\n".toByteArray()) }
        waitFor("2 rows ready.")
        compose.onNode(hasSetTextAction() and hasText("WhatsApp consent source (optional)")).performTextInput("Expo sign-up form, Dec 2026")
        shot("15_import_ready")
        click("Import 2 leads")
        waitForPost { it.first == "/api/leads/import" && it.second.contains("Meena Shah") && it.second.contains("Expo sign-up form") }
        waitFor("2 added, 1 already existed, 1 failed.")
        shot("16_import_done")
    }

    @Test fun importRejectsAFileWithoutPhone() {
        show()
        compose.onNodeWithContentDescription("More lead actions").performClick()
        click("Import from Excel or CSV")
        compose.runOnIdle { vm.readFile("bad.csv", "name,email\nRavi,r@x.in\n".toByteArray()) }
        waitFor(ImportFile.NEEDS_COLUMNS)
    }

    @Test fun xlsxIsReadByTheServer() {
        show()
        compose.onNodeWithContentDescription("More lead actions").performClick()
        click("Import from Excel or CSV")
        compose.runOnIdle { vm.readFile("leads.xlsx", byteArrayOf(0x50, 0x4b, 3, 4)) }
        waitFor("1 rows ready.")
        assertTrue(fake.posts.any { it.first == "/api/leads/parse-xlsx" })
    }

    @Test fun whatsappOnAMaskedNumberOpensTheCrmChat() {
        show()
        compose.onNodeWithText("Sunita Rane").performTouchInput { swipeLeft() }
        compose.waitUntilDrawn(10_000) { compose.onAllNodesWithText("Sunita Rane").fetchSemanticsNodes().isNotEmpty() && inbox.isNotEmpty() }
        assertEquals(listOf(109L), inbox)
    }

    @Test fun autoDistributeWhenUnassigned() {
        show()
        compose.runOnIdle { vm.toggleQuick(Quick.Unassigned) }
        compose.waitUntilDrawn(10_000) { fake.gets.any { it.contains("owner=none") } }
        compose.onNodeWithContentDescription("More lead actions").performClick()
        click("Auto distribute")
        waitFor("5 assigned. 2 are still waiting because no telecaller is available.")
    }
}
