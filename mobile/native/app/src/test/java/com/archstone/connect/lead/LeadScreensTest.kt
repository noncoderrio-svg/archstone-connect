package com.archstone.connect.lead

import com.archstone.connect.waitUntilDrawn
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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.lead.LeadDetailScreen
import com.archstone.connect.ui.lead.LeadDetailViewModel
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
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
import java.util.Locale
import java.util.TimeZone

/**
 * The lead page's new native parts (web LeadDetail.tsx) on a fake CRM, light and dark, phone size (412 x 915 dp).
 * `gradlew recordRoborazziDebug` writes app/screenshots/lead_*.png; a normal run checks each part renders and that
 * the main actions reach the server with the web's request shapes.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class LeadScreensTest(private val dark: Boolean) {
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
    private lateinit var fake: LeadFake
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"
    private var asked: String? = null
    private var costSheet: Triple<Long, Long, Double>? = null

    private fun start(protectedMove: Boolean = false) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        fake = LeadFake(protectedMove)
        server = MockWebServer().apply { dispatcher = fake; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @Before fun setUp() = start()

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/lead_${name}_$mode.png")
    }

    private fun show(me: Me = LeadJson.manager) = compose.setContent {
        CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides SnackbarHostState()) {
            ArchstoneTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LeadDetailScreen(
                        LeadDetailViewModel(graph, Session(me), 101), onBack = {}, onOpenLead = {},
                        onBookVisit = {}, onOpenInbox = {}, onOpenDuplicates = {},
                        onAskAi = { asked = it }, onOpenCostSheet = { l, u, d -> costSheet = Triple(l, u, d) },
                        onOpenBooking = {}, onOpenProject = {},
                    )
                }
            }
        }
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForPost(path: String) = compose.waitUntilDrawn(10_000) { fake.posts.any { it.second == path } }

    /** Brings a row of the lead page's lazy list into view (rows below the fold are not composed yet). */
    private fun reveal(text: String, substring: Boolean = false) {
        if (compose.onAllNodes(hasText(text, substring)).fetchSemanticsNodes().isNotEmpty()) return
        runCatching { compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring)) }
        compose.waitForIdle()
    }

    private fun click(text: String) {
        reveal(text)
        val n = compose.onAllNodes(hasText(text) and hasClickAction()).onFirst()
        runCatching { n.performScrollTo() }
        n.performClick()
    }

    private fun tab(name: String) {
        reveal(name, substring = true)
        compose.onAllNodes(hasText(name, substring = true) and hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun action(label: String) {
        compose.onNodeWithContentDescription("More actions").performClick()
        waitFor("Lead actions")
        click(label)
    }

    private fun loaded() { show(); waitFor("Rahul Deshmukh"); waitFor("Suggested next step") }

    // ---------- Page and tabs ----------

    @Test fun overviewWithAiCard() {
        loaded()
        reveal("AI assistant")
        click("Summarise")
        waitFor("Warm 2 BHK buyer", substring = true)
        shot("01_overview_ai")
    }

    @Test fun activityTabWithManagerNote() {
        loaded()
        reveal("Manager note")
        waitFor("Manager note")
        shot("02_activity")
        click("Manager note")
        waitFor("Hidden from agents", substring = true)
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Offer the Diwali price only after the visit")
        shot("02b_manager_note_sheet")
        click("Add manager note")
        waitForPost("/api/leads/101/manager-note")
        assertTrue(fake.posts.first { it.second == "/api/leads/101/manager-note" }.third.contains("Diwali"))
    }

    @Test fun activityHistoryAndCalls() {
        loaded()
        compose.waitUntilDrawn(20_000) { reveal("Next follow-up", substring = true); compose.onAllNodesWithText("Next follow-up", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        shot("02e_call_history")
        reveal("Search this history")
        shot("02f_history_search_chips")
        reveal("Send the Diwali price", substring = true)
        compose.onAllNodes(hasText("Send the Diwali price", substring = true) and hasClickAction()).onFirst().performClick()
        waitFor("Notes and tags")
        shot("02g_call_details")
    }

    @Test fun scoreCardOnDetails() {
        loaded()
        tab("Details")
        compose.waitUntilDrawn(20_000) { reveal("Score 72"); compose.onAllNodesWithText("Score 72", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        reveal("AI suggestion, not a fact", substring = true)
        waitFor("AI suggestion, not a fact", substring = true)
        shot("04b_score_card")
    }

    @Test fun addNoteSheet() {
        loaded()
        reveal("Add a note")
        click("Add a note")
        waitFor("Add a note")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Wants a corner flat facing the garden. Wife joins the visit on Sunday.")
        shot("02c_add_note_sheet")
    }

    @Test fun temperatureSheet() {
        loaded()
        click("Warm")
        waitFor("How warm is this lead?")
        shot("02d_temperature_sheet")
    }

    @Test fun followUpsTabWithSiteVisits() {
        loaded()
        tab("Follow-ups")
        reveal("Site visits")
        waitFor("Site visits")
        shot("03_followups_visits")
    }

    @Test fun detailsTab() {
        loaded()
        tab("Details")
        reveal("Requirement")
        waitFor("Requirement")
        shot("04_details")
        reveal("Matching homes")
        shot("05a_details_matches")
        reveal("Consent")
        waitFor("WhatsApp consent: Website form")
        shot("05_details_consent")
    }

    @Test fun documentsTab() {
        loaded()
        tab("Documents")
        reveal("KYC and documents")
        waitFor("XXXX XXXX 0124")
        reveal("light-bill.jpg", substring = true)
        runCatching { compose.onAllNodes(hasText("Verify") and hasClickAction()).onFirst().performScrollTo() }
        shot("06_documents")
        click("Verify")
        waitForPost("/api/documents/31/review")
        assertTrue(fake.posts.first { it.second == "/api/documents/31/review" }.third.contains("verified"))
    }

    @Test fun documentsLockedForAgents() {
        show(LeadJson.agent)
        waitFor("Rahul Deshmukh")
        tab("Documents")
        reveal("KYC and documents")
        waitFor("You do not have permission to open KYC documents.")
        reveal("light-bill.jpg", substring = true)
        // No KYC numbers, no verify, no delete for a telecaller.
        assertTrue(compose.onAllNodesWithText("Verify").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Delete file").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("PAN").fetchSemanticsNodes().size == 1) // the document row only
        shot("07_documents_agent")
    }

    // ---------- Sheets ----------

    @Test fun actionsSheet() {
        loaded()
        compose.onNodeWithContentDescription("More actions").performClick()
        waitFor("Lead actions")
        waitFor("Edit requirement")
        shot("08_actions")
    }

    @Test fun editRequirement() {
        loaded()
        action("Edit requirement")
        waitFor("Full name")
        click("Buyer details")
        waitFor("Reason for purchase")
        shot("09_edit_requirement")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput(" Kumar")
        click("Save")
        waitForPost("/api/leads/101")
        val body = fake.posts.first { it.first == "PATCH" && it.second == "/api/leads/101" }.third
        assertTrue(body, body.contains("Kumar") && body.contains("\"labels\":[\"NRI\"]") && body.contains("\"project_id\":1"))
    }

    @Test fun callScript() {
        loaded()
        action("Call script")
        waitFor("Objection handling")
        shot("10_call_script")
    }

    @Test fun askAi() {
        loaded()
        click("Ask AI")
        assertEquals("What should I say to this customer next?", asked)
    }

    @Test fun handoff() {
        loaded()
        action("Hand off")
        waitFor("Closing manager")
        click("Closing manager")
        waitFor("Kiran More")
        click("Kiran More")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Wants a 2 BHK, call after 6 pm")
        shot("11_handoff")
        compose.onAllNodes(hasText("Hand off") and hasClickAction()).onFirst().performClick()
        waitForPost("/api/leads/101/handoff")
        assertTrue(fake.posts.first { it.second == "/api/leads/101/handoff" }.third.contains("\"sales_id\":15"))
    }

    @Test fun reassignAsksForAReasonWhenProtected() {
        tearDown(); start(protectedMove = true)
        loaded()
        action("Change assigned to")
        waitFor("Now: Vikram Joshi")
        click("Assigned to")
        waitFor("Neha Deshpande · Telecaller")
        click("Neha Deshpande · Telecaller")
        click("Reassign")
        waitFor("Type a reason to move it", substring = true)
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Vikram is on leave this week")
        shot("12_reassign_reason")
        click("Move with this reason")
        compose.waitUntilDrawn(10_000) { fake.posts.count { it.second == "/api/leads/assign" } == 2 }
        assertTrue(fake.posts.last { it.second == "/api/leads/assign" }.third.contains("override_reason"))
    }

    @Test fun bookUnit() {
        loaded()
        action("Request booking")
        waitFor("Note for approver")
        click("Unit")
        waitFor("Tower A · 1204", substring = true)
        // Booked flats are never offered.
        assertTrue(compose.onAllNodesWithText("Tower B · 304", substring = true).fetchSemanticsNodes().isEmpty())
        click("Tower A · 1203 · 2 BHK · ₹84 L")
        shot("13_book_unit")
        click("Send for approval")
        waitForPost("/api/units/11/book")
        assertTrue(fake.posts.first { it.second == "/api/units/11/book" }.third.contains("\"amount_lakhs\":84"))
    }

    @Test fun costSheet() {
        loaded()
        action("Create cost sheet")
        waitFor("Open cost sheet")
        click("Unit")
        click("Tower A · 1204 · 2 BHK · ₹86.5 L")
        shot("14_cost_sheet")
        click("Open cost sheet")
        compose.waitUntilDrawn(5_000) { costSheet != null }
        assertEquals(Triple(101L, 12L, 0.0), costSheet)
    }

    @Test fun kycNumbers() {
        loaded()
        tab("Documents")
        reveal("Add or change")
        click("Add or change")
        waitFor("PAN and Aadhaar")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("abcpe1234f")
        shot("15_kyc")
        click("Save")
        waitForPost("/api/leads/101/kyc")
        assertTrue(fake.posts.first { it.second == "/api/leads/101/kyc" }.third.contains("ABCPE1234F"))
    }

    @Test fun uploadDocument() {
        loaded()
        action("Upload document")
        waitFor("Document type")
        click("Address proof")
        shot("16_upload")
    }

    @Test fun eraseConfirms() {
        loaded()
        tab("Details")
        click("Erase data")
        waitFor("Erase this person's personal data?")
        shot("17_erase_confirm")
    }

    @Test fun deleteDocumentConfirms() {
        loaded()
        tab("Documents")
        reveal("KYC and documents")
        // Site heads can't delete files; only an admin can (no button here).
        assertTrue(compose.onAllNodesWithText("Delete file").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithContentDescription("You do not have permission to open KYC documents").fetchSemanticsNodes().isEmpty())
    }
}
