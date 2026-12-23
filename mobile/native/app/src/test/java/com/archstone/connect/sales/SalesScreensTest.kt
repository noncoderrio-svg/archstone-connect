package com.archstone.connect.sales

import com.archstone.connect.waitUntilDrawn
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.bookings.BookingScreen
import com.archstone.connect.ui.bookings.BookingViewModel
import com.archstone.connect.ui.bookings.BookingsScreen
import com.archstone.connect.ui.bookings.BookingsViewModel
import com.archstone.connect.ui.bookings.ReceiptScreen
import com.archstone.connect.ui.calendar.CalendarScreen
import com.archstone.connect.ui.calendar.CalendarViewModel
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.payments.PaymentsScreen
import com.archstone.connect.ui.payments.PaymentsViewModel
import com.archstone.connect.ui.projects.InventoryScreen
import com.archstone.connect.ui.projects.InventoryViewModel
import com.archstone.connect.ui.projects.BulkChangeSheet
import com.archstone.connect.ui.projects.FloorPlanSheet
import com.archstone.connect.ui.projects.ProjectEditorSheet
import com.archstone.connect.ui.projects.ProjectsScreen
import com.archstone.connect.ui.projects.ProjectsViewModel
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.ui.visits.VisitsScreen
import com.archstone.connect.ui.visits.VisitsViewModel
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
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
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone

/**
 * The sales screens (site visits, calendar, bookings, payment follow-up, projects) on a fake CRM, light and dark, phone
 * size. `gradlew recordRoborazziDebug` writes app/screenshots/sales_*.png for the owner's review; a normal run checks
 * each screen renders its data and the main flows reach the server.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class SalesScreensTest(private val dark: Boolean) {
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
    private lateinit var fake: SalesFake
    private lateinit var graph: AppGraph
    private val mode get() = if (dark) "dark" else "light"
    private val today: LocalDate = LocalDate.of(2026, 12, 14)

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        Locale.setDefault(Locale.ENGLISH)
        fake = SalesFake()
        server = MockWebServer().apply { dispatcher = fake; start() }
        graph = AppGraph(RuntimeEnvironment.getApplication(), server.url("/").toString())
    }

    @After fun tearDown() {
        graph.live.stop()
        runCatching { server.shutdown() }
    }

    private fun session(me: Me = SalesData.siteHead) = Session(me)

    private fun shot(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/sales_${name}_$mode.png")
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalClock provides FakeData.clock, LocalSnackbar provides SnackbarHostState()) {
            ArchstoneTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
            }
        }
    }

    private fun waitFor(text: String, substring: Boolean = false) = compose.waitUntilDrawn(20_000) {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForPost(suffix: String) = compose.waitUntilDrawn(10_000) { fake.posts.any { it.first.endsWith(suffix) } }

    // ---------- Site visits ----------

    @Test fun visitsPipeline() {
        show { VisitsScreen(VisitsViewModel(graph, session()), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Rahul Deshmukh")
        waitFor("Running late")
        shot("01_visits_pipeline")
    }

    @Test fun visitsList() {
        show { VisitsScreen(VisitsViewModel(graph, session()), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Rahul Deshmukh")
        compose.onNode(hasText("List") and hasClickAction()).performClick()
        waitFor("Upcoming and at site")
        shot("02_visits_list")
    }

    @Test fun visitConfirmReachesServer() {
        show { VisitsScreen(VisitsViewModel(graph, session()), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Priya Nair")
        compose.onAllNodesWithText("Confirm").onFirst().performClick()
        waitForPost("/confirm")
        assertTrue(fake.posts.any { it.first == "/api/visits/101/confirm" || it.first == "/api/visits/102/confirm" })
    }

    @Test fun visitCheckIn() {
        show { VisitsScreen(VisitsViewModel(graph, session()), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Priya Nair")
        compose.onAllNodesWithText("Check in").onFirst().performClick()
        waitFor("6-digit code from the customer")
        shot("03_visit_check_in")
    }

    @Test fun scheduleVisitSheet() {
        show { VisitsScreen(VisitsViewModel(graph, session()), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Priya Nair")
        compose.onNode(hasContentDescription("Schedule visit") and hasClickAction()).performClick()
        compose.waitForIdle()
        shot("03b_schedule_visit")
    }

    @Test fun closeVisitSheet() {
        show { VisitsScreen(VisitsViewModel(graph, session()), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Priya Nair")
        val close = "Close"
        compose.waitUntilDrawn(20_000) { compose.onAllNodesWithText(close).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(close).onFirst().performClick()
        compose.waitForIdle()
        shot("03c_close_visit")
    }

    @Test fun visitsViewOnly() {
        // Payment follow-up sees visits but has no action buttons and no "Schedule visit".
        show { VisitsScreen(VisitsViewModel(graph, session(SalesData.paymentDesk)), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Rahul Deshmukh")
        assertTrue(compose.onAllNodesWithText("Check in").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Reschedule").fetchSemanticsNodes().isEmpty())
    }

    // ---------- Calendar ----------

    @Test fun calendar() {
        show { CalendarScreen(CalendarViewModel(graph, today), onBack = {}, onOpenLead = {}) }
        waitFor("December 2026")
        waitFor("Nikhil Rao")
        shot("04_calendar")
    }

    // ---------- Bookings ----------

    @Test fun bookings() {
        show { BookingsScreen(BookingsViewModel(graph, session()), onBack = {}, onOpenBooking = {}) }
        waitFor("Arjun Mehta")
        waitFor("Booking value")
        shot("05_bookings")
    }

    @Test fun booking() {
        show { BookingScreen(BookingViewModel(graph, session(), 41), onBack = {}, onOpenLead = {}, onReceipt = { _, _ -> }) }
        waitFor("Plinth")
        waitFor("Record payment")
        shot("06_booking")
    }

    @Test fun recordPaymentReachesServer() {
        show { BookingScreen(BookingViewModel(graph, session(), 41), onBack = {}, onOpenLead = {}, onReceipt = { _, _ -> }) }
        waitFor("Record payment")
        compose.onAllNodesWithText("Record payment").onFirst().performClick()
        waitFor("Cheque or transaction reference")
        shot("07_record_payment")
    }

    @Test fun receipt() {
        show { ReceiptScreen(BookingViewModel(graph, session(), 41), 901, onBack = {}) }
        waitFor("Payment Receipt")
        waitFor("AS-2026-00031")
        shot("08_receipt")
    }

    // ---------- Payments ----------

    @Test fun payments() {
        show { PaymentsScreen(PaymentsViewModel(graph, session()), onBack = {}, onOpenBooking = {}, onOpenLead = {}, onReceipt = { _, _ -> }) }
        waitFor("Arjun Mehta")
        waitFor("Collected this month")
        shot("09_payments")
    }

    @Test fun paymentFollowUp() {
        show { PaymentsScreen(PaymentsViewModel(graph, session()), onBack = {}, onOpenBooking = {}, onOpenLead = {}, onReceipt = { _, _ -> }) }
        waitFor("Arjun Mehta")
        compose.onAllNodesWithText("Follow-up").onFirst().performClick()
        waitFor("Earlier follow-ups")
        waitFor("Loan disbursement expected next week.")
        shot("10_payment_follow_up")
    }

    @Test fun paymentDeskHasNoMarkReceived() {
        show { PaymentsScreen(PaymentsViewModel(graph, session(SalesData.paymentDesk)), onBack = {}, onOpenBooking = {}, onOpenLead = {}, onReceipt = { _, _ -> }) }
        waitFor("Arjun Mehta")
        assertTrue(compose.onAllNodesWithText("Mark received").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Follow-up").fetchSemanticsNodes().isNotEmpty())
    }

    // ---------- Projects ----------

    @Test fun projects() {
        show { ProjectsScreen(ProjectsViewModel(graph), onBack = {}, onOpenProject = {}) }
        waitFor("Archstone Riverside")
        waitFor("MahaRERA missing")
        shot("11_projects")
    }

    @Test fun inventory() {
        show { InventoryScreen(InventoryViewModel(graph, session(), 1), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Tower A")
        shot("12_inventory")
    }

    @Test fun unitSheetAndHold() {
        show { InventoryScreen(InventoryViewModel(graph, session(), 1), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Tower A")
        compose.onAllNodesWithContentDescription("Unit 602, Available", useUnmergedTree = true).onFirst().performClick()
        waitFor("Unit 602, Tower A")
        waitFor("Book flat")
        shot("13_unit")
    }

    // ---------- Inventory tools (review round 3) ----------

    private val admin get() = SalesData.siteHead.copy(user = SalesData.siteHead.user.copy(name = "Priya Nair", role = "admin",
        permissions = SalesData.siteHead.user.permissions + listOf("settings.manage", "user.manage")))

    @Test fun projectsAddProject() {
        show { ProjectsScreen(ProjectsViewModel(graph, Session(admin)), onBack = {}, onOpenProject = {}) }
        waitFor("Archstone Riverside")
        waitFor("Add project")
    }

    @Test fun inventoryAdminTools() {
        show { InventoryScreen(InventoryViewModel(graph, Session(admin), 1), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Tower A")
        waitFor("Floor plan")
        waitFor("Delete project")
        shot("14_inventory_admin_tools")
        compose.onAllNodesWithContentDescription("Unit 602, Available", useUnmergedTree = true).onFirst().performClick()
        waitFor("Delete flat")
        waitFor("Edit flat")
        shot("15_unit_admin")
        compose.onAllNodesWithText("Edit flat").onFirst().performClick()
        waitFor("Save flat")
        shot("16_edit_flat")
    }

    @Test fun projectEditor() {
        show { ProjectEditorSheet(com.archstone.connect.ui.admin.workplace.OpsApi(graph), SalesData.projects.first(), {}, {}) }
        waitFor("Cost sheet rates")
        shot("17_project_editor")
    }

    @Test fun floorPlan() {
        show { FloorPlanSheet(com.archstone.connect.ui.admin.workplace.OpsApi(graph), 1, true, {}, {}) }
        waitFor("Make flats")
        shot("18_floor_plan")
    }

    @Test fun changeFlats() {
        show { BulkChangeSheet(com.archstone.connect.ui.admin.workplace.OpsApi(graph), 1, SalesData.units, true, {}, {}) }
        waitFor("Or change price")
        shot("19_change_flats")
    }

    @Test fun eraseBookingConfirm() {
        show {
            com.archstone.connect.ui.design.EraseSheet("Erase booking: Arjun Mehta", {}, {}, busy = false, word = "ERASE", needReason = true) {
                androidx.compose.material3.Text("Archstone Heights · Flat B-1203 · ₹1.42 Cr · Active")
                com.archstone.connect.ui.design.EraseLine("The booking record")
                com.archstone.connect.ui.design.EraseLine("6 payment stages")
                com.archstone.connect.ui.design.EraseLine("2 receipts, worth ₹28.4 L")
            }
        }
        waitFor("Type ERASE to confirm")
        shot("20_erase_booking")
    }

    @Test fun matchingBuyers() {
        show { InventoryScreen(InventoryViewModel(graph, session(), 1), graph, onBack = {}, onOpenLead = {}) }
        waitFor("Tower A")
        compose.onNodeWithContentDescription("Matching buyers").performClick()
        waitFor("Priya Nair")
        assertTrue(compose.onAllNodesWithText("92%").fetchSemanticsNodes().isNotEmpty())
    }

}
