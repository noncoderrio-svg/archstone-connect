package com.archstone.connect.ui.misc

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTouchInput
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CardRecord
import com.archstone.connect.data.CardView
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.FollowupCounts
import com.archstone.connect.data.FollowupTask
import com.archstone.connect.data.Session
import com.archstone.connect.data.ToolUse
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.account.AccountInfo
import com.archstone.connect.ui.account.TwoFactorActions
import com.archstone.connect.ui.account.TwoFactorContent
import com.archstone.connect.ui.account.TwoFactorScreen
import com.archstone.connect.ui.account.TwoFactorStart
import com.archstone.connect.ui.account.TwoFactorUi
import com.archstone.connect.ui.assistant.AssistantActions
import com.archstone.connect.ui.assistant.AssistantContent
import com.archstone.connect.ui.assistant.AssistantNav
import com.archstone.connect.ui.assistant.AssistantUi
import com.archstone.connect.ui.assistant.ChatLine
import com.archstone.connect.ui.assistant.ConversationView
import com.archstone.connect.ui.assistant.PastChat
import com.archstone.connect.ui.assistant.PastChatRules
import com.archstone.connect.ui.assistant.PastChatsRepository
import com.archstone.connect.ui.assistant.PastChatsSource
import com.archstone.connect.ui.assistant.PastLine
import com.archstone.connect.ui.design.CrmToastHost
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.followups.FilterSection
import com.archstone.connect.ui.followups.FollowActions
import com.archstone.connect.ui.followups.FollowProject
import com.archstone.connect.ui.followups.FollowSheet
import com.archstone.connect.ui.followups.FollowUi
import com.archstone.connect.ui.followups.FollowUpRules
import com.archstone.connect.ui.followups.FollowUpsContent
import com.archstone.connect.ui.followups.FollowUpsScreen
import com.archstone.connect.ui.followups.FollowUpsViewModel
import com.archstone.connect.ui.followups.FollowView
import com.archstone.connect.ui.followups.SnoozeSheet
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.voice.VoiceHub
import com.archstone.connect.voice.VoiceLang
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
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
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.Collections
import java.util.Locale
import java.util.TimeZone

/** A pretend CRM with the routes of Follow-ups, Past chats and two-factor login, in the server's own JSON. Records every call. */
class MiscCrm : Dispatcher() {
    val calls: MutableList<Triple<String, String, String>> = Collections.synchronizedList(mutableListOf())
    var qr = ""

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun at(min: Long) = FakeData.at(min)

    private fun followups(view: String?): String {
        val rows = when (view) {
            "done" -> """[{"id":51,"lead_id":201,"type":"Call back","due_at":"${at(-300)}","completed_at":"${at(-30)}","lead_name":"Kiran Desai","phone":"+91 98200 11223","temperature":"Hot","project_name":"Archstone Greens, Wakad","owner_name":"Vikram Joshi","masked":false}]"""
            else -> """[
              {"id":41,"lead_id":102,"type":"Call back","due_at":"${at(-25)}","notes":"Cost sheet for 2 BHK","lead_name":"Priya Nair","phone":"+91 99230 11874","temperature":"Warm","project_name":"Archstone Greens, Wakad","owner_name":"Vikram Joshi","masked":false},
              {"id":44,"lead_id":104,"type":"Meeting","due_at":"${at(-90)}","lead_name":"Sneha Kulkarni","phone":"+91 97654 22019","project_name":"Archstone Riverside, Kharadi","owner_name":"Asha Patil","masked":false}
            ]"""
        }
        return """{"tasks":$rows,"counts":{"overdue":2,"today":5,"upcoming":9},"types":["Call back","Meeting","Send WhatsApp"]}"""
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
        val path = url.encodedPath
        val body = request.body.readUtf8()
        calls += Triple(request.method ?: "", path + (url.encodedQuery?.let { "?$it" } ?: ""), body)
        return when {
            path == "/api/followups" -> json(followups(url.queryParameter("view")))
            path == "/api/projects" -> json("""{"projects":[{"id":1,"name":"Archstone Skyline, Baner"},{"id":2,"name":"Archstone Greens, Wakad"}]}""")
            path == "/api/directory" -> json("""{"users":[{"id":7,"name":"Asha Patil","role":"sourcing_manager"},{"id":9,"name":"Vikram Joshi","role":"telecaller"},{"id":1,"name":"Owner","role":"admin"}]}""")
            path.matches(Regex("/api/tasks/\\d+/(complete|snooze)")) -> json("""{"ok":true}""")
            path == "/api/ai/conversations" -> json("""{"conversations":[{"id":12,"title":"Hot leads not called today","lead_id":null,"created_at":"${at(-60)}","updated_at":"${at(-20)}"},{"id":11,"title":"Visits this Saturday","lead_id":104,"created_at":"${at(-3000)}","updated_at":"${at(-2900)}"}]}""")
            path == "/api/ai/conversations/12" -> json("""{"id":12,"title":"Hot leads","lead_id":null,"lines":[{"role":"user","text":"Move Imran to Site visit","at":"${at(-21)}"},{"role":"assistant","text":"I've prepared this.","at":"${at(-21)}","action_id":3},{"role":"assistant","text":"Done: Imran moved.","at":"${at(-20)}"}],"actions":[{"id":3,"key":"k3","tool":"update_lead_stage","label":"Change stage","summary":"Imran Shaikh to Site visit","status":"done","outcome":"Done: Imran moved.","count":1}]}""")
            path == "/api/account" -> json("""{"two_factor":false,"admin_rule_blocks":true,"recovery_left":0}""")
            path == "/api/account/2fa/start" -> json("""{"secret":"JBSWY3DPEHPK3PXP","qr":"$qr"}""")
            path == "/api/account/2fa/enable" ->
                if ("\"123456\"" in body) json("""{"recovery_codes":["a1b2c3d4e5","f6a7b8c9d0","1122334455","66778899aa","bbccddeeff","0011223344","5566778899","aabbccddee"]}""")
                else json("""{"error":"That code is not correct. Check the time on your phone."}""", 400)
            path == "/api/security/admin-2fa" -> json("""{"required":false,"mine_off":false}""")
            else -> json("""{"error":"Not found."}""", 404)
        }
    }

    fun writes(prefix: String) = calls.filter { it.first != "GET" && it.second.startsWith(prefix) }
}

/**
 * Screens of the misc parity pass (Follow-ups filters / reschedule / bulk, Past chats, two-factor login), light and
 * dark at 412 × 915 dp, plus flows that drive the real view models against [MiscCrm] and check what is sent.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class MiscScreensTest(private val dark: Boolean) {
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
    private lateinit var crm: MiscCrm
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        crm = MiscCrm().apply { qr = fakeQr() }
        server = MockWebServer().apply { dispatcher = crm; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    /** A QR-looking PNG data URL (a fixed pattern), so the scan step shows a real image. */
    private fun fakeQr(): String {
        val n = 29
        val bmp = Bitmap.createBitmap(n * 6, n * 6, Bitmap.Config.ARGB_8888)
        for (x in 0 until n) for (y in 0 until n) {
            val finder = (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
            val on = if (finder) (x % (n - 7) in listOf(0, 6) || y % (n - 7) in listOf(0, 6) || (x % (n - 7) in 2..4 && y % (n - 7) in 2..4)) else ((x * 7 + y * 13 + x * y) % 3 == 0)
            for (dx in 0 until 6) for (dy in 0 until 6) bmp.setPixel(x * 6 + dx, y * 6 + dy, if (on) Color.BLACK else Color.WHITE)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/${name}_$mode.png")
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val snack = remember { SnackbarHostState() }
        CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides snack) {
            ArchstoneTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize()) {
                        content()
                        CrmToastHost(snack, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }

    /** Waits for a condition outside the UI, letting the main thread run in between (the views models post there). */
    private fun until(ms: Long = 15_000, cond: () -> Boolean) = compose.waitUntilDrawn(ms) { compose.waitForIdle(); cond() }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    // ---------- Follow-ups (fake data) ----------

    private fun task(id: Long, name: String, type: String, dueMin: Long, project: String?, owner: String, temp: String? = null, notes: String? = null) =
        FollowupTask(id, id + 100, type, FakeData.at(dueMin), notes, null, name, "+91 98${id}0 11223", temp, project, owner)

    private val todayTasks = listOf(
        task(1, "Priya Nair", "Call back", -150, "Archstone Greens, Wakad", "Vikram Joshi", "Warm", "Cost sheet for 2 BHK, comparing with Wakad Heights"),
        task(2, "Rohan Mehta", "Meeting", 40, "Archstone Skyline, Baner", "Asha Patil", "Hot"),
        task(3, "Meera Iyer", "Send WhatsApp", 150, "Archstone Greens, Wakad", "Vikram Joshi", notes = "Send revised payment plan"),
        task(4, "Imran Shaikh", "Call back", 330, "Archstone Skyline, Baner", "Neha Sawant", "Hot"),
    )

    private val baseUi = FollowUi(
        view = FollowView.Today, loading = false, tasks = todayTasks, counts = FollowupCounts(overdue = 3, today = 4, upcoming = 14),
        types = listOf("Call back", "Meeting", "Send WhatsApp", "Send cost sheet", "Email"), manager = true,
        projects = listOf(FollowProject(1, "Archstone Skyline, Baner"), FollowProject(2, "Archstone Greens, Wakad")),
        owners = listOf(DirectoryUser(7, "Asha Patil", "sourcing_manager"), DirectoryUser(9, "Vikram Joshi", "telecaller"), DirectoryUser(11, "Neha Sawant", "telecaller")),
    )

    @Test fun followUpsTodayFiltered() {
        val ui = baseUi.copy(filters = FollowUpRules.Filters(project = 2, type = "Call back"), search = "")
        show { FollowUpsContent(ui, "Asha Patil", FollowActions()) }
        waitFor("Priya Nair")
        shot("misc_01_followups_today_filters")
    }

    @Test fun followUpsBulkSelect() {
        val ui = baseUi.copy(view = FollowView.Overdue, tasks = todayTasks.map { it.copy(dueAt = FakeData.at(-60)) }, picked = setOf(1, 3))
        show { FollowUpsContent(ui, "Asha Patil", FollowActions()) }
        waitFor("2 selected")
        shot("misc_02_followups_bulk_select")
    }

    @Test fun followUpsDueSheet() {
        show { FollowUpsContent(baseUi.copy(filters = FollowUpRules.Filters(due = FollowUpRules.Due.Next7)), "Asha Patil", FollowActions(), initialSheet = FollowSheet.Filter(FilterSection.Due)) }
        waitFor("Apply range")
        shot("misc_03_followups_due_sheet")
    }

    @Test fun followUpsAssignedToSheet() {
        show { FollowUpsContent(baseUi.copy(filters = FollowUpRules.Filters(owner = 9)), "Asha Patil", FollowActions(), initialSheet = FollowSheet.Filter(FilterSection.Owner)) }
        waitFor("Everyone")
        shot("misc_04_followups_assigned_sheet")
    }

    @Test fun followUpsRescheduleSheet() {
        show {
            FollowUpsContent(baseUi, "Asha Patil", FollowActions())
            SnoozeSheet(todayTasks[0], FakeData.now, onSnooze = {}, onReschedule = {}, onDismiss = {}, initialChosen = FakeData.now.minus(Duration.ofHours(2)))
        }
        waitFor("That time has already passed", substring = true)
        shot("misc_05_followups_reschedule_sheet")
    }

    @Test fun followUpsNoMatch() {
        val ui = baseUi.copy(tasks = emptyList(), filters = FollowUpRules.Filters(q = "zzz", owner = 11), search = "zzz")
        show { FollowUpsContent(ui, "Asha Patil", FollowActions()) }
        waitFor("No follow-ups here")
        shot("misc_06_followups_no_match")
    }

    // ---------- Follow-ups flows (real view model + MiscCrm) ----------

    @Test fun followUpsSearchFiltersAndBulkTomorrow() {
        assumeFalse(dark)
        val vm = FollowUpsViewModel(graph, undoMs = 800)
        show { FollowUpsScreen(vm, onOpenLead = {}, myName = "Asha Patil", session = Session(FakeData.me)) }
        waitFor("Priya Nair")
        // Managers get Assigned to; the people come from the directory, lead roles only.
        until { vm.ui.value.owners.map { it.id } == listOf(7L, 9L) && vm.ui.value.projects.size == 2 }
        compose.onNode(hasSetTextAction()).performTextInput("Priya")
        until { crm.calls.any { it.second.contains("q=Priya") } }
        vm.setFilters(vm.ui.value.filters.copy(project = 2, type = "Call back", due = FollowUpRules.Due.Tomorrow))
        until { crm.calls.any { "project=2" in it.second && "type=Call%20back" in it.second && "due_from=" in it.second && "q=Priya" in it.second } }
        // Long-press picks; the sticky bar moves both to tomorrow 10 am, India time.
        vm.clearFilters()
        waitFor("Sneha Kulkarni")
        compose.onNodeWithText("Priya Nair", useUnmergedTree = true).performTouchInput { longClick() }
        waitFor("1 selected")
        vm.pickAll()
        waitFor("2 selected")
        compose.onNode(hasText("Tomorrow 10 am") and hasClickAction()).performClick()
        until { crm.writes("/api/tasks/").size == 2 }
        assertTrue(crm.writes("/api/tasks/").all { it.second.endsWith("/snooze") && Regex("\"due_at\":\"\\d{4}-\\d\\d-\\d\\d 04:30:00\"").containsMatchIn(it.third) })
        waitFor("2 follow-ups moved to tomorrow")
    }

    @Test fun followUpsDoneWaitsForUndo() {
        assumeFalse(dark)
        val vm = FollowUpsViewModel(graph, undoMs = 2500)
        show { FollowUpsScreen(vm, onOpenLead = {}, myName = "Asha Patil") }
        waitFor("Priya Nair")
        // Done hides the card at once; Undo inside the time sends nothing.
        compose.onAllNodes(hasText("Done") and hasClickAction())[1].performClick()
        waitFor("Undo")
        assertTrue(vm.ui.value.leaving.isNotEmpty())
        compose.onNode(hasText("Undo") and hasClickAction()).performClick()
        until { vm.ui.value.leaving.isEmpty() }
        Thread.sleep(3_000)
        assertEquals(0, crm.writes("/api/tasks/").size)
        // Without Undo it is sent, and "completed" shows only after the server said yes.
        compose.onAllNodes(hasText("Done") and hasClickAction())[1].performClick()
        until { crm.writes("/api/tasks/").any { it.second.endsWith("/complete") } }
        waitFor("Follow-up completed")
    }

    // ---------- Past chats ----------

    private val noActions = AssistantActions(
        ask = {}, mic = {}, stop = {}, newChat = {}, mute = {}, read = {}, pickLang = {}, wake = {},
        confirm = { _, _, _ -> }, cancel = {}, refresh = { _, _ -> },
    )

    private val fakeChats = object : PastChatsSource {
        override suspend fun list() = listOf(
            PastChat(12, "Hot leads not called today", updatedAt = FakeData.at(-20)),
            PastChat(13, "Follow-ups due this evening", updatedAt = FakeData.at(-95)),
            PastChat(11, "Site visits this Saturday", leadId = 104, updatedAt = FakeData.at(-60 * 24)),
            PastChat(9, "Booking amount for Rohan Mehta", leadId = 106, updatedAt = FakeData.at(-60 * 24 * 3)),
            PastChat(7, "Team calls last week", updatedAt = FakeData.at(-60 * 24 * 12)),
            PastChat(5, "", updatedAt = FakeData.at(-60 * 24 * 20)),
        )
        override suspend fun open(id: Long) = ConversationView(id)
    }

    private fun assistant(ui: AssistantUi, source: PastChatsSource?, initialPast: Boolean, actions: AssistantActions = noActions) = show {
        AssistantContent(
            ui = ui, config = FakeData.voiceConfig, lang = VoiceLang.En, wakeUi = VoiceHub.WakeUi.Off, wakeOn = false,
            wakeAllowed = true, voiceAllowed = true, role = FakeData.me.user.role,
            nav = AssistantNav(back = {}, pastChats = source), actions = actions, initialPast = initialPast,
        )
    }

    @Test fun pastChatsSheet() {
        assistant(AssistantUi(), fakeChats, initialPast = true)
        waitFor("Hot leads not called today")
        shot("misc_07_assistant_past_chats")
    }

    @Test fun pastChatOpened() {
        val view = ConversationView(
            id = 12, title = "Hot leads not called today",
            lines = listOf(
                PastLine("user", "Which hot leads haven't I called today?"),
                PastLine("assistant", "2 Hot leads have no call from you today:\n1. Imran Shaikh, 4 BHK at Skyline, Baner.\n2. Aditya Rao, 3 BHK at Greens, Wakad."),
                PastLine("user", "Move Imran to Site visit"),
                PastLine("assistant", "I've prepared this.", actionId = 3),
                PastLine("assistant", "Done: Imran Shaikh moved to Site visit."),
            ),
            actions = listOf(CardView(
                id = 3, key = "k3", tool = "update_lead_stage", label = "Change stage", summary = "Imran Shaikh to Site visit",
                records = listOf(CardRecord(leadId = 103, name = "Imran Shaikh", from = "Contacted", to = "Site visit")),
                count = 1, status = "done", outcome = "Done: Imran Shaikh moved to Site visit.",
            )),
        )
        var n = 1L
        val lines = PastChatRules.withCards(view.lines, view.actions).map { ChatLine(n++, it.mine, it.text, card = it.card, tools = if (!it.mine && it.card == null) listOf(ToolUse("search_leads", "Searched your leads")) else emptyList()) }
        assistant(AssistantUi(lines = lines, conversationId = 12), fakeChats, initialPast = false)
        waitFor("Move Imran to Site visit")
        shot("misc_08_assistant_past_chat_opened")
    }

    @Test fun pastChatsPickOpensItAndRepositoryReadsServer() {
        assumeFalse(dark)
        var opened: ConversationView? = null
        val repo = PastChatsRepository(graph.client)
        assistant(AssistantUi(), repo, initialPast = true, actions = noActions.copy(openPast = { opened = it }))
        waitFor("Visits this Saturday")
        compose.onNodeWithText("Hot leads not called today").performClick()
        until { opened != null }
        assertEquals(12L, opened!!.id)
        val restored = PastChatRules.withCards(opened!!.lines, opened!!.actions)
        assertEquals(listOf("Move Imran to Site visit", "I've prepared this."), restored.map { it.text })
        assertEquals("done", restored[1].card?.status)
        assertEquals(2, runBlocking { repo.list() }.size)
    }

    @Test fun noPastChatsButtonWithoutSource() {
        assumeFalse(dark)
        assistant(AssistantUi(), null, initialPast = false)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithContentDescription("Past chats").fetchSemanticsNodes().isEmpty())
    }

    // ---------- Two-factor login ----------

    private val info = AccountInfo(twoFactor = false, adminRuleBlocks = true)

    @Test fun twoFactorForced() {
        show { TwoFactorContent(TwoFactorUi(loading = false, info = info), "owner@archstone.in", forced = true, isAdmin = true, actions = TwoFactorActions()) }
        waitFor("Protect this account")
        shot("misc_09_two_factor_forced")
    }

    @Test fun twoFactorScan() {
        val ui = TwoFactorUi(loading = false, info = info, setup = TwoFactorStart("JBSWY3DPEHPK3PXP", crm.qr))
        show { TwoFactorContent(ui, "owner@archstone.in", forced = true, isAdmin = true, actions = TwoFactorActions()) }
        waitFor("Add to authenticator app")
        shot("misc_10_two_factor_scan")
    }

    @Test fun twoFactorRecovery() {
        val ui = TwoFactorUi(loading = false, info = info.copy(twoFactor = true), recovery = listOf("a1b2c3d4e5", "f6a7b8c9d0", "1122334455", "66778899aa", "bbccddeeff", "0011223344", "5566778899", "aabbccddee"))
        show { TwoFactorContent(ui, "owner@archstone.in", forced = true, isAdmin = true, actions = TwoFactorActions()) }
        waitFor("I have saved them")
        shot("misc_11_two_factor_recovery")
    }

    @Test fun twoFactorManageOn() {
        val ui = TwoFactorUi(loading = false, info = info.copy(twoFactor = true, recoveryLeft = 6))
        show { TwoFactorContent(ui, "asha.patil@archstone.in", forced = false, isAdmin = false, actions = TwoFactorActions(back = {})) }
        waitFor("6 recovery codes left")
        shot("misc_12_two_factor_on")
    }

    @Test fun twoFactorTurnOffSheet() {
        val ui = TwoFactorUi(loading = false, info = info.copy(twoFactor = true, recoveryLeft = 6))
        show { TwoFactorContent(ui, "owner@archstone.in", forced = false, isAdmin = true, actions = TwoFactorActions(back = {}), initialDisabling = true) }
        waitFor("Confirm your password")
        shot("misc_13_two_factor_turn_off")
    }

    @Test fun twoFactorMakeOptional() {
        show { TwoFactorContent(TwoFactorUi(loading = false, info = info), "owner@archstone.in", forced = true, isAdmin = true, actions = TwoFactorActions(), initialOptional = true) }
        waitFor("Yes, make it optional")
        shot("misc_14_two_factor_make_optional")
    }

    @Test fun twoFactorForcedFlow() {
        assumeFalse(dark)
        var done = 0
        val admin = Session(FakeData.me.copy(user = FakeData.me.user.copy(id = 1, role = "admin", email = "owner@archstone.in", twoFactor = false)))
        show { TwoFactorScreen(graph, admin, forced = true, onDone = { done++ }, onSignOut = {}) }
        waitFor("Set up two-factor login")
        compose.onNode(hasText("Set up two-factor login") and hasClickAction()).performClick()
        waitFor("Add to authenticator app")
        // A wrong code shows the server's words and turns nothing on.
        compose.onNode(hasSetTextAction()).performTextInput("000000")
        compose.onNode(hasText("Turn on") and hasClickAction()).performClick()
        waitFor("That code is not correct", substring = true)
        assertEquals(0, done)
        compose.onNode(hasSetTextAction()).performTextReplacement("123456")
        until { compose.onAllNodesWithText("123456", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Turn on") and hasClickAction()).performClick()
        waitFor("I have saved them")
        assertTrue(crm.writes("/api/account/2fa/enable").last().third.contains("\"code\":\"123456\""))
        compose.onNode(hasText("I have saved them") and hasClickAction()).performClick()
        until { done == 1 }
    }

    @Test fun twoFactorMakeOptionalFlow() {
        assumeFalse(dark)
        var done = 0
        val admin = Session(FakeData.me.copy(user = FakeData.me.user.copy(id = 1, role = "admin", email = "owner@archstone.in", twoFactor = false)))
        show { TwoFactorScreen(graph, admin, forced = true, onDone = { done++ }, onSignOut = {}) }
        waitFor("Make two-factor optional for admins instead")
        compose.onNode(hasText("Make two-factor optional for admins instead") and hasClickAction()).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("not-a-real-password")
        compose.onNode(hasText("Yes, make it optional") and hasClickAction()).performClick()
        until { done == 1 }
        val put = crm.writes("/api/security/admin-2fa").single()
        assertEquals("PUT", put.first)
        assertTrue(put.third.contains("\"required\":false"))
        waitFor("Two-factor login is now optional for admins")
    }
}
