package com.archstone.connect.screens

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import android.content.Intent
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
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.archstone.connect.AppGraph
import com.archstone.connect.data.AndroidRelease
import com.archstone.connect.data.AppInfo
import com.archstone.connect.data.Brief
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Dashboard
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.sales.SalesData
import com.archstone.connect.sales.SalesFake
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.search.ScreenIndex
import com.archstone.connect.ui.search.SearchScreen
import com.archstone.connect.ui.search.SearchViewModel
import com.archstone.connect.ui.shell.BriefProgress
import com.archstone.connect.ui.shell.LeaderRow
import com.archstone.connect.ui.shell.Shell
import com.archstone.connect.ui.shell.TargetProgress
import com.archstone.connect.ui.shell.Targets
import com.archstone.connect.ui.shell.TeamDashboard
import com.archstone.connect.ui.shell.update.InstallResult
import com.archstone.connect.ui.shell.update.Progress
import com.archstone.connect.ui.shell.update.UpdateScreen
import com.archstone.connect.ui.shell.update.UpdateViewModel
import com.archstone.connect.ui.shell.update.Updater
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.ui.tour.TourScreen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.io.File
import java.util.Locale
import java.util.TimeZone

/**
 * FakeCrm plus what the flow screens read: the managers' team strip and the month's target progress. Sales screens
 * (visits, calendar, projects, bookings, payments) answer from [SalesFake], so the site and payment roles' tabs load.
 */
internal class FlowCrm(private val base: FakeCrm) : Dispatcher() {
    private val sales = SalesFake()
    private val salesPaths = listOf("/api/visits", "/api/calendar", "/api/projects", "/api/bookings", "/api/payments")

    private fun merge(a: String, b: String): String =
        JsonObject(CrmJson.parseToJsonElement(a).jsonObject + CrmJson.parseToJsonElement(b).jsonObject).toString()

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath
        val json = { body: String -> MockResponse().setHeader("Content-Type", "application/json").setBody(body) }
        return when (path) {
            "/api/dashboard" -> json(merge(merge(CrmJson.encodeToString(Dashboard.serializer(), FakeData.dashboard), CrmJson.encodeToString(TeamDashboard.serializer(), TEAM)), MANAGER_CARDS))
            "/api/performance" -> json(PERFORMANCE)
            "/api/brief" -> json(merge(CrmJson.encodeToString(Brief.serializer(), FakeData.brief), CrmJson.encodeToString(BriefProgress.serializer(), PROGRESS)))
            "/api/leads" -> if (request.method == "POST") json("""{"id":101,"duplicate":false,"created":true}""") else base.dispatch(request)
            else -> if (request.method == "GET" && salesPaths.any { path.orEmpty().startsWith(it) }) sales.dispatch(request) else base.dispatch(request)
        }
    }

    companion object {
        val TEAM = TeamDashboard(listOf(
            LeaderRow(9, "Vikram Joshi", "telecaller", 48, 23, 4, 1),
            LeaderRow(11, "Neha Deshpande", "closing_manager", 31, 9, 6, 2),
            LeaderRow(13, "Rahul Pawar", "telecaller", 40, 0, 1, 0),
        ))
        /** The web Dashboard's manager/admin cards (GET /dashboard extras), as the server sends them. */
        val MANAGER_CARDS = """{
            "funnel":[{"stage":"Not Contacted","count":64},{"stage":"Contacted","count":41},{"stage":"Qualified","count":22},{"stage":"Site Visit Scheduled","count":12},
                      {"stage":"Site Visit Done","count":9},{"stage":"Working Deal","count":5},{"stage":"Booked","count":3}],
            "trend":{"leads":[4,6,3,8,7,5,9,6,4,7,10,8,6,9],"calls":[40,52,38,61,57,44,70,66,49,58,73,69,55,62],"visits":[1,0,2,1,0,1,2,0,1,1,3,1,0,2],"bookings":[0,0,1,0,0,0,0,1,0,0,0,0,1,0]},
            "bySource":[{"label":"Meta Ads","value":58},{"label":"99acres","value":22},{"label":"Walk-in","value":12},{"label":"Referral","value":7}],
            "channels":[{"label":"Meta Ads","value":58,"today":4},{"label":"Portals","value":31,"today":2},{"label":"Manual and referrals","value":25,"today":1},{"label":"Sheets","value":9,"today":0}],
            "callOutcomes":[{"label":"Interested","value":19},{"label":"Call Back","value":14},{"label":"Not Answered","value":11},{"label":"Not Interested","value":6}],
            "top_telecallers":[{"id":9,"name":"Vikram Joshi","bookings":2,"visits":5,"qualified":12,"calls":412},{"id":13,"name":"Rahul Pawar","bookings":0,"visits":2,"qualified":7,"calls":288}],
            "latest_bookings":[{"id":4,"status":"active","amount_lakhs":92.5,"created_at":"2026-12-13 08:00:00","lead_id":21,"lead_name":"Arjun Mehta","tower":"A","unit_number":"602","project_name":"Archstone Riverside"},
                               {"id":3,"status":"cancelled","amount_lakhs":71.0,"created_at":"2026-12-02 08:00:00","lead_id":22,"lead_name":"Sneha Kulkarni","tower":"B","unit_number":"304","project_name":"Archstone Riverside"}]
        }"""
        val PERFORMANCE = """{"agents":[{"id":9,"name":"Vikram Joshi","missed":3},{"id":13,"name":"Rahul Pawar","missed":1},{"id":11,"name":"Neha Deshpande","missed":0}],
            "totals":{"due":48,"on_time":37,"late":7,"missed":4,"pending":5,"on_time_rate":77},"team_view":true}"""
        val PROGRESS = BriefProgress(TargetProgress("2026-12", Targets(calls = 600, visits = 20, bookings = 3), calls = 412, visits = 11, bookings = 1, streak = 9))
    }
}

/**
 * Screenshots of the app flow (contract C.3–C.5): Home by role, search, the + sheet, the first-run tour, "Open on
 * computer" and the update screen, light and dark. `gradlew recordRoborazziDebug` writes them to app/screenshots/.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class FlowScreensTest(private val dark: Boolean) {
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
    private lateinit var graph: AppGraph
    private val app get() = RuntimeEnvironment.getApplication()
    private val mode get() = if (dark) "dark" else "light"

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        server = MockWebServer().apply { dispatcher = FlowCrm(FakeCrm()); start() }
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
        CompositionLocalProvider(LocalClock provides FakeData.clock) {
            ArchstoneTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
            }
        }
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** Home is a lazy list: bring a section into view (and so into the tree) before checking it. */
    private fun scrollTo(text: String) = compose.waitUntilDrawn(20_000) {
        runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, ignoreCase = true)) }
            .isSuccess
    }

    private fun shell(me: Me) {
        val pending = MutableStateFlow<String?>(null)
        show { Shell(graph, Session(me), if (dark) ThemeChoice.Dark else ThemeChoice.Light, pending, { pending.value = null }, {}) }
    }

    private val telecaller = FakeData.me.copy(user = FakeData.me.user.copy(name = "Vikram Joshi", role = "telecaller", permissions = FakeData.me.user.permissions + "lead.create"))

    @Test fun homeMyDay() {
        shell(telecaller)
        // Loaded: the month's target (in view; the plan below it now starts under the fold).
        waitFor("412 / 600")
        waitFor("Unread WhatsApp")
        shot("30_home_my_day")
        scrollTo("This month vs target")
        shot("30b_home_my_day_target")
    }

    @Test fun homeManager() {
        shell(FakeData.me)
        waitFor("New today")
        waitFor("This month vs target".uppercase())
        shot("31_home_manager")
        scrollTo("Your team today")
        scrollTo("23 calls today")
        shot("31_home_manager_team")
    }

    /** Admin: the manager Home (team strip, approvals) and the bar Home · Leads · Team · Follow-ups · More. */
    @Test fun homeAdmin() {
        shell(FakeData.me.copy(user = FakeData.me.user.copy(name = "Priya Nair", role = "admin",
            permissions = FakeData.me.user.permissions + listOf("settings.manage", "user.manage", "audit.view"))))
        waitFor("New today")
        waitFor("This month vs target".uppercase())
        shot("43_home_admin")
        scrollTo("Your team today")
        shot("43b_home_admin_team")
        // The web Dashboard's manager/admin cards.
        scrollTo("Sales funnel")
        shot("43c_home_admin_funnel")
        scrollTo("Where leads come from")
        shot("43d_home_admin_sources")
        scrollTo("Team leaderboard")
        shot("43e_home_admin_leaderboard")
        scrollTo("Latest bookings")
        shot("43f_home_admin_bookings")
    }

    /** Site head: the manager Home for a project team. */
    @Test fun homeSiteHead() {
        shell(FakeData.me.copy(user = FakeData.me.user.copy(name = "Rohan Kulkarni", role = "site_head")))
        waitFor("New today")
        waitFor("This month vs target".uppercase())
        shot("44_home_site_head")
    }

    /** Site / closing role: today's site visits first; bottom bar Home · Leads · Visits · Bookings · More. */
    private val closing = FakeData.me.copy(
        user = FakeData.me.user.copy(name = "Neha Deshpande", role = "closing_manager", permissions = listOf("ai.use", "visit.checkin", "unit.hold", "booking.manage")),
        features = FakeData.me.features + mapOf("calendar" to true, "projects" to true),
    )

    @Test fun homeSite() {
        shell(closing)
        waitFor("New today")
        waitFor("This month vs target".uppercase())
        waitFor("Visits")
        waitFor("Bookings")
        shot("41_home_site")
        scrollTo("Site visits today")
        shot("41b_home_site_visits")
    }

    /** Payment follow-up (view-only): opens on Payments; bottom bar Payments · Home · Leads · More. */
    @Test fun homePaymentFollowUp() {
        shell(SalesData.paymentDesk)
        waitFor("Arjun Mehta")
        shot("42_home_payment_follow_up")
        compose.onAllNodes(hasText("Home") and hasClickAction()).onFirst().performClick()
        waitFor("Rohit", substring = true)
        shot("42b_home_payment_follow_up_home")
    }

    @Test fun quickSheet() {
        shell(telecaller)
        waitFor("412 / 600")
        compose.onNode(hasContentDescription("Quick actions") and hasClickAction()).performClick()
        waitFor("Book visit")
        shot("32_quick_actions")
        compose.onNode(hasText("Add lead") and hasClickAction()).performClick()
        waitFor("Phone number")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Ravi Kumar")
        shot("33_quick_add_lead")
    }

    @Test fun search() {
        show {
            val vm = SearchViewModel(ScreenIndex.forSession(Session(FakeData.me)), { q -> graph.client.api.leads(q) }, pauseMs = 0)
            SearchScreen(vm, onBack = {}, onOpenLead = {}, onOpenScreen = {})
        }
        waitFor("Find anything")
        shot("34_search_empty")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Rohan")
        waitFor("Rohan Mehta")
        shot("35_search_results")
    }

    @Test fun tour() {
        show { TourScreen(onDone = {}) }
        waitFor("Your day in one place")
        shot("36_tour_1")
        compose.onNode(hasText("Next") and hasClickAction()).performClick()
        compose.onNode(hasText("Next") and hasClickAction()).performClick()
        waitFor("Large text")
        shot("37_tour_3")
    }

    private class StuckUpdater : Updater {
        override fun canInstall() = true
        override fun allowInstallsIntent() = Intent()
        override suspend fun download(version: String, onProgress: (Progress) -> Unit): File {
            onProgress(Progress(8_400_000, 13_000_000))
            CompletableDeferred<Unit>().await()
            error("never")
        }
        override suspend fun install(file: File) = InstallResult.Done
    }

    @Test fun update() {
        val vm = UpdateViewModel("2.0", { AppInfo(AndroidRelease("2.1", 13_000_000, notes = "Call recordings and louder lead alerts.")) }, StuckUpdater())
        show { UpdateScreen(vm, onBack = {}) }
        waitFor("Version 2.1 is ready")
        shot("39_update_available")
        compose.onNode(hasText("Download", substring = true) and hasClickAction()).performClick()
        waitFor("Downloading 2.1")
        shot("40_update_downloading")
    }
}
