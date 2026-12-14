package com.archstone.connect.sales

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.LeadsPage
import com.archstone.connect.data.Me
import com.archstone.connect.data.User
import com.archstone.connect.screens.FakeData
import com.archstone.connect.ui.projects.BookingDetail
import com.archstone.connect.ui.projects.BookingInfo
import com.archstone.connect.ui.projects.BookingRow
import com.archstone.connect.ui.projects.BookingsResponse
import com.archstone.connect.ui.projects.Buyer
import com.archstone.connect.ui.projects.BuyersResponse
import com.archstone.connect.ui.projects.CalendarEvent
import com.archstone.connect.ui.projects.CalendarResponse
import com.archstone.connect.ui.projects.Flat
import com.archstone.connect.ui.projects.Payment
import com.archstone.connect.ui.projects.PaymentBooking
import com.archstone.connect.ui.projects.PaymentFollowup
import com.archstone.connect.ui.projects.PaymentFollowups
import com.archstone.connect.ui.projects.PaymentStage
import com.archstone.connect.ui.projects.PaymentSummary
import com.archstone.connect.ui.projects.PaymentsDashboard
import com.archstone.connect.ui.projects.PlanStep
import com.archstone.connect.ui.projects.Project
import com.archstone.connect.ui.projects.ProjectRef
import com.archstone.connect.ui.projects.ProjectsResponse
import com.archstone.connect.ui.projects.StageStrip
import com.archstone.connect.ui.projects.UnitsResponse
import com.archstone.connect.ui.projects.Visit
import com.archstone.connect.ui.projects.VisitsResponse
import kotlinx.serialization.KSerializer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import java.time.Duration

/** Realistic sales data around FakeData.now (Monday 14 Dec 2026, 1:00 pm in Pune). */
object SalesData {
    fun at(minutes: Long): String = CrmTime.toDb(FakeData.now.plus(Duration.ofMinutes(minutes)))
    private const val H = 60L
    private const val D = 24 * 60L

    /** A site head: may check in without a code, book, hold, record payments and follow them up. */
    val siteHead = Me(
        user = User(
            id = 7, name = "Asha Patil", email = "asha.patil@archstone.in", role = "site_head", dataScope = "projects", projectIds = listOf(1, 2),
            permissions = listOf("visit.checkin", "unit.hold", "unit.book", "booking.manage", "payment.record", "payment.followup", "inventory.manage", "approval.review"),
        ),
        features = mapOf("visits" to true, "calendar" to true, "projects" to true, "bookings" to true, "payments" to true, "approvals" to true),
    )

    /** Payment follow-up: looks only (view-only role). */
    val paymentDesk = Me(
        user = User(id = 12, name = "Rohit Kulkarni", role = "payment_followup", permissions = listOf("payment.followup")),
        features = mapOf("bookings" to true, "payments" to true, "visits" to true),
    )

    val visits = listOf(
        Visit(101, 501, 1, at(-3 * H), "Scheduled", pickup = true, leadName = "Rahul Deshmukh", projectName = "Archstone Riverside", hostName = "Asha Patil", bookedBy = "Vikram Joshi", leadStage = "Site Visit Scheduled", leadSource = "Meta"),
        Visit(102, 502, 1, at(5 * H), "Scheduled", leadName = "Priya Nair", projectName = "Archstone Riverside", hostName = "Neha Deshpande", bookedBy = "Asha Patil", leadStage = "Site Visit Scheduled", leadSource = "Google"),
        Visit(103, 503, 2, at(D + 2 * H), "Confirmed", reschedules = 1, leadName = "Sandeep & Kavita Joshi", projectName = "Archstone Heights", hostName = "Asha Patil", bookedBy = "Vikram Joshi", leadStage = "Site Visit Scheduled", leadSource = "Referral"),
        Visit(104, 504, 2, at(-40), "Checked In", latitude = 18.52, longitude = 73.85, leadName = "Imran Shaikh", projectName = "Archstone Heights", hostName = "Neha Deshpande", leadStage = "Site Visit Scheduled", leadSource = "99acres"),
        Visit(105, 505, 1, at(-2 * D), "Completed", rating = 4, feedback = "Liked the 2 BHK on the 9th floor. Wants a better view; asked about loan offers.", nextStep = "follow_up", previousVisits = 1, leadName = "Meera Kulkarni", projectName = "Archstone Riverside", hostName = "Asha Patil", leadStage = "Working Deal", leadSource = "Meta"),
        Visit(106, 506, 2, at(-4 * D), "Completed", rating = 5, feedback = "Ready to book after agreement draft.", leadName = "Arjun Mehta", projectName = "Archstone Heights", hostName = "Neha Deshpande", leadStage = "Booked", leadSource = "Walk-in"),
        Visit(107, 507, 1, at(-3 * D), "Completed", rating = 2, leadName = "Farah Khan", projectName = "Archstone Riverside", hostName = "Asha Patil", leadStage = "Site Visit Done", leadSource = "Google"),
        Visit(108, 508, 1, at(-D), "No Show", leadName = "Kiran Patil", projectName = "Archstone Riverside", hostName = "Asha Patil", leadStage = "Site Visit Scheduled", leadSource = "Meta"),
    )

    val calendar = listOf(
        CalendarEvent(1, 502, "Site visit", at(5 * H), "Priya Nair", "Archstone Riverside", "visit"),
        CalendarEvent(2, 509, "Call back", at(-2 * H), "Nikhil Rao", "Asha Patil", "task"),
        CalendarEvent(3, 510, "Send cost sheet", at(3 * H), "Sneha Iyer", "Vikram Joshi", "task"),
        CalendarEvent(4, 503, "Site visit", at(D + 2 * H), "Sandeep & Kavita Joshi", "Archstone Heights", "visit"),
        CalendarEvent(5, 511, "Meeting", at(2 * D), "Ajay Verma", "Asha Patil", "task"),
        CalendarEvent(6, 512, "Call back", at(3 * D), "Pooja Shah", "Neha Deshpande", "task"),
        CalendarEvent(7, 513, "Site visit", at(4 * D), "Tanvi Gokhale", "Archstone Riverside", "visit"),
        CalendarEvent(8, 514, "Call back", at(-5 * D), "Manoj Pawar", "Asha Patil", "task"),
    )

    val projects = listOf(
        Project(1, "Archstone Riverside", "Baner, Pune", "2 & 3 BHK", "Residential", 92.0, "P52100054321", status = "ongoing", totalUnits = 24, availableUnits = 14, heldUnits = 3, soldUnits = 7),
        Project(2, "Archstone Heights", "Wakad, Pune", "1, 2 & 3 BHK", "Residential", 64.5, "", status = "ongoing", verifyNote = "Confirm the parking charges with accounts.", totalUnits = 40, availableUnits = 0, heldUnits = 2, soldUnits = 38),
        Project(3, "Archstone Business Bay", "Hinjewadi, Pune", "Offices and shops", "Commercial", 145.0, "P52100099887", status = "upcoming"),
    )

    val units: List<Flat> = buildList {
        var id = 1L
        for (tower in listOf("A", "B")) for (floor in 6 downTo 1) for (pos in 1..4) {
            val n = "$floor${pos.toString().padStart(2, '0')}"
            val status = when ((floor * 4 + pos + if (tower == "B") 1 else 0) % 7) { 0 -> "Hold"; 1, 4 -> "Booked"; else -> "Available" }
            val cfg = if (pos <= 2) "2 BHK" else "3 BHK"
            add(Flat(id++, tower, floor, n, cfg, carpetSqft = if (pos <= 2) 740.0 else 1050.0, saleableSqft = if (pos <= 2) 1010.0 else 1420.0,
                facing = if (pos % 2 == 0) "East" else "West", priceLakhs = if (pos <= 2) 92.0 + floor else 128.0 + floor * 1.5, status = status,
                holdUntil = if (status == "Hold") at(20 * H) else null, heldBy = if (status == "Hold") 7 else null,
                leadId = if (status != "Available") 520 + id else null, heldByName = if (status == "Hold") "Asha Patil" else null,
                leadName = if (status == "Hold") "Priya Nair" else if (status == "Booked") "Arjun Mehta" else null,
                hasBooking = status == "Booked", bookingId = if (status == "Booked") 41 else null))
        }
    }

    val buyers = listOf(
        Buyer(502, "Priya Nair", "Site Visit Scheduled", "Neha Deshpande", 92, listOf("Budget fits", "2 BHK", "Baner")),
        Buyer(509, "Nikhil Rao", "Qualified", "Asha Patil", 81, listOf("Budget fits", "3 BHK")),
        Buyer(511, "Ajay Verma", "Contacted", null, 64, listOf("Location")),
    )

    val bookings = listOf(
        BookingRow(41, 506, 104.0, 2.0, "Agreement", "active", at(-20 * D), "Arjun Mehta", "A", "602", "Archstone Riverside", 30.0, 4, 1),
        BookingRow(42, 515, 135.5, 0.0, "Booking", "active", at(-6 * D), "Sunita Bhosale", "B", "403", "Archstone Riverside", 10.0, 3, 0),
        BookingRow(43, 516, 71.0, 0.0, "Registration", "active", at(-45 * D), "Deepak Jadhav", "C", "1104", "Archstone Heights", 0.0, 0, 0),
        BookingRow(44, 517, 88.0, 0.0, "Booking", "cancelled", at(-60 * D), "Rakesh Gupta", "A", "305", "Archstone Riverside", 5.0, 2, 0),
    )

    val bookingPayments = listOf(
        Payment(901, 41, "Booking amount", "2026-11-24", 10.0, at(-20 * D), "UTR 4471209933", "AS-2026-00031"),
        Payment(902, 41, "On agreement", "2026-12-04", 20.0, at(-9 * D), "Cheque 004512", "AS-2026-00044"),
        Payment(903, 41, "Plinth", "2026-12-10", 20.8, null),
        Payment(904, 41, "Possession", "2027-06-30", 53.2, null),
    )

    val bookingDetail = BookingDetail(
        BookingInfo(41, 506, 33, 104.0, 2.0, "Agreement", "active", "abc", at(-20 * D), "Arjun Mehta", "A", "602", "Archstone Riverside"),
        bookingPayments,
        listOf(PlanStep("Booking amount", 10.0), PlanStep("On agreement", 20.0), PlanStep("Plinth", 20.0), PlanStep("Possession", 50.0)),
    )

    private fun stages(b: Long, vararg s: PaymentStage) = s.toList()

    val payments = PaymentsDashboard(
        projects = listOf(ProjectRef(1, "Archstone Riverside"), ProjectRef(2, "Archstone Heights")),
        projectId = 1, today = "2026-12-14",
        summary = PaymentSummary(overdueLakhs = 20.8, dueWeekLakhs = 13.55, collectedMonthLakhs = 30.0, withoutSchedule = 1),
        stages = listOf(
            StageStrip("Booking amount", 2, 0, 0.0, "2026-11-24"),
            StageStrip("On agreement", 1, 0, 27.1, "2026-12-04"),
            StageStrip("Plinth", 0, 1, 20.8, "2026-12-10"),
            StageStrip("Possession", 0, 0, 53.2, "2027-06-30"),
        ),
        bookings = listOf(
            PaymentBooking(41, 506, 104.0, at(-20 * D), "Agreement", "Arjun Mehta", "+91 98220 11223", "A", "602", stages(41,
                PaymentStage(901, 41, "Booking amount", "2026-11-24", 10.0, at(-20 * D), "AS-2026-00031", state = "Received"),
                PaymentStage(902, 41, "On agreement", "2026-12-04", 20.0, at(-9 * D), "AS-2026-00044", state = "Received"),
                PaymentStage(903, 41, "Plinth", "2026-12-10", 20.8, lastOutcome = "Promised to pay", promisedOn = "2026-12-18", state = "Overdue"),
                PaymentStage(904, 41, "Possession", "2027-06-30", 53.2, state = "Upcoming"),
            ), currentStage = "Plinth", collectedLakhs = 30.0),
            PaymentBooking(42, 515, 135.5, at(-6 * D), "Booking", "Sunita Bhosale", "+91 99701 55667", "B", "403", stages(42,
                PaymentStage(905, 42, "Booking amount", "2026-12-08", 10.0, at(-6 * D), "AS-2026-00047", state = "Received"),
                PaymentStage(906, 42, "On agreement", "2026-12-19", 13.55, state = "Due in 7 days"),
            ), currentStage = "On agreement", collectedLakhs = 10.0),
            PaymentBooking(45, 518, 76.0, at(-2 * D), "Booking", "Vaishali More", "+91 90110 33445", "A", "101", emptyList(), collectedLakhs = 0.0),
        ),
        outcomes = listOf("Promised to pay", "Asked for more time", "No answer", "Loan in process", "Dispute", "Other"),
    )

    val followups = listOf(
        PaymentFollowup(1, "Promised to pay", "Loan disbursement expected next week.", "2026-12-18", at(-2 * D), "Rohit Kulkarni"),
        PaymentFollowup(2, "No answer", null, null, at(-4 * D), "Rohit Kulkarni"),
    )

    val leads = LeadsPage(leads = listOf(
        LeadSummary(502, "Priya Nair", "+91 98765 43210", stage = "Site Visit Scheduled"),
        LeadSummary(509, "Nikhil Rao", "+91 98220 99887", stage = "Qualified"),
    ), total = 2)
}

/** A MockWebServer dispatcher answering the sales routes with [SalesData]; every change answers `{ ok: true }`. */
class SalesFake : Dispatcher() {
    val posts = mutableListOf<Pair<String, String>>()

    private fun <T> json(s: KSerializer<T>, v: T) = MockResponse().setHeader("Content-Type", "application/json").setBody(CrmJson.encodeToString(s, v))

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path.orEmpty().substringBefore('?')
        if (request.method != "GET") {
            posts += path to request.body.readUtf8()
            return when {
                path.endsWith("/book") -> MockResponse().setBody("""{"status":"pending","approval_id":9}""")
                path.endsWith("/paid") -> MockResponse().setBody("""{"receipt_number":"AS-2026-00050"}""")
                path.endsWith("/portal") && request.method == "POST" -> MockResponse().setBody("""{"url":"https://crm.example/buyer/abc"}""")
                else -> MockResponse().setBody("""{"ok":true,"id":1}""")
            }
        }
        return when {
            path == "/api/visits" -> json(VisitsResponse.serializer(), VisitsResponse(SalesData.visits))
            path == "/api/calendar" -> json(CalendarResponse.serializer(), CalendarResponse(SalesData.calendar))
            path == "/api/projects" -> json(ProjectsResponse.serializer(), ProjectsResponse(SalesData.projects))
            path == "/api/projects/1/units" -> json(UnitsResponse.serializer(), UnitsResponse(SalesData.units))
            path.matches(Regex("/api/projects/\\d+/units")) -> json(UnitsResponse.serializer(), UnitsResponse(emptyList()))
            path.matches(Regex("/api/projects/\\d+/buyers")) -> json(BuyersResponse.serializer(), BuyersResponse(SalesData.buyers))
            path == "/api/bookings" -> json(BookingsResponse.serializer(), BookingsResponse(SalesData.bookings))
            path.matches(Regex("/api/bookings/\\d+")) -> json(BookingDetail.serializer(), SalesData.bookingDetail)
            path == "/api/payments/dashboard" -> json(PaymentsDashboard.serializer(), SalesData.payments)
            path.matches(Regex("/api/payments/\\d+/followups")) -> json(PaymentFollowups.serializer(), PaymentFollowups(SalesData.followups))
            path == "/api/leads" -> json(LeadsPage.serializer(), SalesData.leads)
            else -> MockResponse().setResponseCode(404).setBody("""{"error":"Not found."}""")
        }
    }
}
