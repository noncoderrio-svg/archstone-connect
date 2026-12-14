package com.archstone.connect.sales

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.screens.FakeData
import com.archstone.connect.ui.bookings.BookingRules
import com.archstone.connect.ui.calendar.CalendarRules
import com.archstone.connect.ui.payments.PaymentRules
import com.archstone.connect.ui.projects.BookingDetail
import com.archstone.connect.ui.projects.CheckInBody
import com.archstone.connect.ui.projects.CloseVisitBody
import com.archstone.connect.ui.projects.DatePresets
import com.archstone.connect.ui.projects.Flat
import com.archstone.connect.ui.projects.PaymentsDashboard
import com.archstone.connect.ui.projects.ProjectRules
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesNav
import com.archstone.connect.ui.projects.UnitsResponse
import com.archstone.connect.ui.projects.VisitsResponse
import com.archstone.connect.ui.visits.VisitRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** The sales screens' rules, checked against the web pages they copy (Visits, Calendar, Bookings, Payments, Projects). */
class SalesLogicTest {
    private val now = FakeData.now // Monday 14 Dec 2026, 1:00 pm IST

    // ---------- Formatting ----------

    @Test fun lakhsLikeTheWeb() {
        assertEquals("—", SalesFormat.lakhs(null))
        assertEquals("₹0 L", SalesFormat.lakhs(0.0))
        assertEquals("₹45 L", SalesFormat.lakhs(45.0))
        assertEquals("₹20.8 L", SalesFormat.lakhs(20.8))
        assertEquals("₹1.04 Cr", SalesFormat.lakhs(104.0))
        assertEquals("₹2 Cr", SalesFormat.lakhs(200.0))
    }

    @Test fun fullRupeesUsesIndianGrouping() {
        assertEquals("₹12,50,000", SalesFormat.fullRupees(12.5))
        assertEquals("₹1,04,00,000", SalesFormat.fullRupees(104.0))
    }

    @Test fun rateFromPriceWhenNoBasicRate() {
        assertEquals("₹9,500 / sq ft", SalesFormat.rateText(9500.0, 95.0, 1000.0, null))
        assertEquals("≈ ₹9,500 / sq ft (from price)", SalesFormat.rateText(null, 95.0, 1000.0, 800.0))
        assertEquals("—", SalesFormat.rateText(null, null, 1000.0, null))
    }

    @Test fun datesInIndia() {
        assertEquals(LocalDate.of(2026, 12, 15), SalesFormat.istDay("2026-12-14 19:00:00")) // 12:30 am on the 15th in India
        assertEquals("4 Dec 2026", SalesFormat.prettyDate("2026-12-04"))
        assertEquals("", SalesFormat.prettyDate(null))
    }

    @Test fun datePresetsAreIndianDays() {
        assertTrue(DatePresets.inRange("today", "2026-12-13 19:00:00", now)) // 12:30 am on the 14th IST
        assertFalse(DatePresets.inRange("today", "2026-12-13 18:00:00", now)) // 11:30 pm on the 13th IST
        assertTrue(DatePresets.inRange("next_7", "2026-12-20 10:00:00", now))
        assertFalse(DatePresets.inRange("next_7", "2026-12-21 10:00:00", now))
        assertTrue(DatePresets.inRange("last_month", "2026-11-03 10:00:00", now))
        assertTrue(DatePresets.inRange("", "anything", now))
    }

    // ---------- Site visits ----------

    private val visits = SalesData.visits

    @Test fun lateAndToConfirm() {
        val late = visits.first { it.id == 101L } // 3 h ago, still Scheduled
        val soon = visits.first { it.id == 102L } // in 5 h, Scheduled
        val confirmed = visits.first { it.id == 103L }
        assertTrue(VisitRules.isLate(late, now))
        assertFalse(VisitRules.needsConfirming(late, now))
        assertTrue(VisitRules.needsConfirming(soon, now))
        assertFalse(VisitRules.needsConfirming(confirmed, now))
        assertFalse(VisitRules.isLate(visits.first { it.id == 104L }, now)) // checked in
    }

    @Test fun noNextStepOnlyForCompletedWithoutPlan() {
        assertTrue(VisitRules.noNextStep(visits.first { it.id == 107L }))
        assertFalse(VisitRules.noNextStep(visits.first { it.id == 105L })) // follow-up set
        assertFalse(VisitRules.noNextStep(visits.first { it.id == 106L })) // booked
    }

    @Test fun summaryTiles() {
        val s = VisitRules.summary(visits, now)
        assertEquals(3, s.today) // late one, the one at 6 pm, the checked-in one
        assertEquals(2, s.week) // 102 and 103 are ahead and open
        assertEquals(1, s.toConfirm)
        assertEquals(1, s.late)
        assertEquals(4, s.doneMonth) // 104 checked in + 105, 106, 107 completed
        assertEquals("20%", s.noShowRate) // 1 no-show of 5
        assertEquals("33%", s.bookingRate) // 1 booked of 3 completed
    }

    @Test fun actionsFollowTheWebRules() {
        val scheduled = visits.first { it.id == 102L }
        val checkedIn = visits.first { it.id == 104L }
        val noShow = visits.first { it.id == 108L }
        assertTrue(VisitRules.canConfirm(scheduled, works = true))
        assertFalse(VisitRules.canConfirm(scheduled, works = false))
        assertTrue(VisitRules.canCheckIn(scheduled, works = true, checkInRight = true))
        assertFalse(VisitRules.canCheckIn(scheduled, works = true, checkInRight = false))
        assertFalse(VisitRules.canCheckIn(checkedIn, works = true, checkInRight = true))
        assertTrue(VisitRules.canReschedule(noShow, works = true))
        assertFalse(VisitRules.canClose(noShow, works = true))
        assertTrue(VisitRules.canClose(checkedIn, works = true))
        assertEquals(listOf("Completed", "No Show", "Cancelled"), VisitRules.closeOutcomes(checkedIn))
        assertEquals(listOf("No Show", "Cancelled"), VisitRules.closeOutcomes(scheduled))
        assertEquals(listOf("", "follow_up"), VisitRules.nextSteps("No Show"))
        assertTrue(VisitRules.canOverride("site_head"))
        assertFalse(VisitRules.canOverride("closing_manager"))
    }

    @Test fun filtersAndStageCounts() {
        val f = VisitRules.Filters(project = "Archstone Heights")
        assertEquals(setOf(103L, 104L, 106L), VisitRules.filter(visits, f, now).map { it.id }.toSet())
        assertEquals(listOf(101L), VisitRules.filter(visits, VisitRules.Filters(attention = "late"), now).map { it.id })
        assertEquals(listOf(105L), VisitRules.filter(visits, VisitRules.Filters(kind = "revisit"), now).map { it.id })
        assertEquals(listOf(105L), VisitRules.filter(visits, VisitRules.Filters(q = "loan offers"), now).map { it.id })
        assertEquals(1, VisitRules.Filters(project = "x", q = "y", stage = "Scheduled").active)
    }

    @Test fun columnsOrderOpenSoonestFirstAndClosedNewestFirst() {
        val scheduled = VisitRules.column(visits, VisitRules.COLUMNS[0]).map { it.id }
        assertEquals(listOf(101L, 102L), scheduled)
        val done = VisitRules.column(visits, VisitRules.COLUMNS[3]).map { it.id }
        assertEquals(listOf(105L, 107L, 106L), done)
    }

    @Test fun checkInAndCloseBodiesMatchTheServer() {
        val withCode = CrmJson.encodeToString(CheckInBody.serializer(), CheckInBody(otp = "482915", latitude = 18.5, longitude = 73.8))
        assertEquals("""{"otp":"482915","latitude":18.5,"longitude":73.8}""", withCode)
        val noCode = CrmJson.encodeToString(CheckInBody.serializer(), CheckInBody(overrideReason = "Phone lost"))
        assertEquals("""{"override_reason":"Phone lost"}""", noCode)
        val close = CrmJson.encodeToString(CloseVisitBody.serializer(), CloseVisitBody("No Show", feedback = "", nextStep = "follow_up", nextAt = "2026-12-15 05:30:00"))
        assertEquals("""{"status":"No Show","feedback":"","next_step":"follow_up","next_at":"2026-12-15 05:30:00","next_type":"Call back"}""", close)
    }

    @Test fun visitsParseServerRows() {
        val json = """{"visits":[{"id":7,"lead_id":3,"project_id":1,"scheduled_at":"2026-12-14 10:00:00","status":"Scheduled","pickup":1,"rating":null,
            "feedback":"","checked_in_at":null,"latitude":null,"longitude":null,"confirmed_at":null,"reschedules":0,"next_step":"","closed_at":null,
            "created_at":"2026-12-10 08:00:00","booked_by":"Vikram","lead_stage":"Qualified","lead_source":"Meta","previous_visits":0,
            "lead_name":"Rahul","project_name":"Riverside","host_name":null}]}"""
        val v = CrmJson.decodeFromString(VisitsResponse.serializer(), json).visits.single()
        assertTrue(v.pickup)
        assertNull(v.rating)
        assertEquals("Riverside", v.projectName)
    }

    // ---------- Calendar ----------

    @Test fun gridStartsOnMondayAndHasSixWeeks() {
        val g = CalendarRules.grid(LocalDate.of(2026, 12, 1))
        assertEquals(42, g.size)
        assertEquals(DayOfWeek.MONDAY, g.first().dayOfWeek)
        assertEquals(LocalDate.of(2026, 11, 30), g.first())
        val feb = CalendarRules.grid(LocalDate.of(2027, 2, 1)) // Feb 1st 2027 is a Monday
        assertEquals(LocalDate.of(2027, 2, 1), feb.first())
    }

    @Test fun eventsGroupByIndianDay() {
        val byDay = CalendarRules.byDay(SalesData.calendar)
        assertEquals(listOf("Nikhil Rao", "Sneha Iyer", "Priya Nair"), byDay[LocalDate.of(2026, 12, 14)]!!.map { it.leadName })
        assertEquals(3, CalendarRules.filter(SalesData.calendar, "asha", "task").size) // Nikhil, Ajay and Manoj are Asha's
        assertEquals(3, CalendarRules.filter(SalesData.calendar, "", "visit").size)
    }

    // ---------- Bookings ----------

    @Test fun bookingFiltersAndTotals() {
        val all = SalesData.bookings
        assertEquals(listOf(41L), BookingRules.filter(all, BookingRules.Filters(payment = "overdue"), now).map { it.id })
        assertEquals(listOf(43L), BookingRules.filter(all, BookingRules.Filters(payment = "none"), now).map { it.id })
        assertEquals(listOf(42L, 44L, 41L, 43L), BookingRules.filter(all, BookingRules.Filters(sort = "balance"), now).map { it.id })
        val t = BookingRules.totals(all)
        assertEquals(3, t.active)
        assertEquals(310.5, t.value, 0.001)
        assertEquals(40.0, t.collected, 0.001)
        assertEquals(1, t.withOverdue)
        assertEquals(13, t.collectedPercent)
    }

    @Test fun scheduleEditorStartsFromOpenMilestonesThenPlan() {
        val d = SalesData.bookingDetail
        val open = BookingRules.startItems(d.booking, d.payments, d.defaultPlan)
        assertEquals(listOf("Plinth", "Possession"), open.map { it.label })
        val fresh = BookingRules.startItems(d.booking, emptyList(), d.defaultPlan)
        assertEquals(listOf("10.4", "20.8", "20.8", "52"), fresh.map { it.amount })
        val none = BookingRules.startItems(d.booking, emptyList(), emptyList())
        assertEquals(listOf(BookingRules.Item("Booking amount", "", "104")), none)
    }

    @Test fun scheduleMustAddUpToTheBooking() {
        val d = SalesData.bookingDetail
        val ok = listOf(BookingRules.Item("Plinth", "2026-12-10", "20.8"), BookingRules.Item("Possession", "2027-06-30", "53.2"))
        assertNull(BookingRules.scheduleProblem(ok, d.payments, 104.0))
        val short = listOf(BookingRules.Item("Plinth", "2026-12-10", "20.8"))
        assertEquals("Milestones add up to ₹50.8 L, but the booking is ₹1.04 Cr.", BookingRules.scheduleProblem(short, d.payments, 104.0))
        assertEquals("Each milestone needs a due date.", BookingRules.scheduleProblem(listOf(BookingRules.Item("Plinth", "", "74")), d.payments, 104.0))
    }

    @Test fun bookingRights() {
        val b = SalesData.bookingDetail.booking
        val head = Session(SalesData.siteHead)
        assertTrue(BookingRules.canManage(head, b))
        assertTrue(BookingRules.canRecord(head, b))
        assertFalse(BookingRules.canCancel(head, b))
        val desk = Session(SalesData.paymentDesk)
        assertFalse(BookingRules.canManage(desk, b))
        assertFalse(BookingRules.canRecord(desk, b))
        assertTrue(BookingRules.visible(desk))
        assertFalse(BookingRules.canManage(head, b.copy(status = "cancelled")))
        assertTrue(BookingRules.overdue(SalesData.bookingPayments[2], LocalDate.of(2026, 12, 14)))
    }

    @Test fun bookingParsesServerShape() {
        val json = """{"booking":{"id":41,"lead_id":5,"unit_id":3,"approval_id":null,"amount_lakhs":104,"discount_percent":0,"handover_status":"Booking",
            "status":"active","created_at":"2026-11-24 10:00:00","portal_hash":"","lead_name":"Arjun","tower":"A","unit_number":"602","project_name":"Riverside"},
            "payments":[{"id":1,"booking_id":41,"label":"Booking amount","due_date":"2026-11-24","amount_lakhs":10,"paid_at":null,"reference":"","receipt_number":null,"reminded":0,"recorded_by":null}],
            "default_plan":[{"label":"Booking amount","percent":10}]}"""
        val d = CrmJson.decodeFromString(BookingDetail.serializer(), json)
        assertEquals(104.0, d.booking.amountLakhs, 0.0)
        assertEquals(10.0, d.defaultPlan.single().percent, 0.0)
    }

    // ---------- Payments ----------

    @Test fun paymentFiltersAndFollowUpRule() {
        val all = SalesData.payments.bookings
        assertEquals(listOf(41L), PaymentRules.filter(all, "", "Overdue", "").map { it.id })
        assertEquals(listOf(42L), PaymentRules.filter(all, "", "", "On agreement").map { it.id })
        assertEquals(listOf(41L), PaymentRules.filter(all, "a-602", "", "").map { it.id })
        assertEquals(listOf(42L), PaymentRules.filter(all, "99701", "", "").map { it.id })
        val today = LocalDate.of(2026, 12, 14)
        assertEquals("Add the date they promised to pay.", PaymentRules.followupProblem("Promised to pay", null, today))
        assertEquals("The promised date cannot be in the past.", PaymentRules.followupProblem("No answer", today.minusDays(1), today))
        assertNull(PaymentRules.followupProblem("Promised to pay", today, today))
    }

    @Test fun paymentsDashboardParses() {
        val json = """{"projects":[{"id":1,"name":"Riverside"}],"project_id":1,"today":"2026-12-14",
            "summary":{"overdue_lakhs":20.8,"due_week_lakhs":0,"collected_month_lakhs":30,"without_schedule":1},
            "stages":[{"label":"Plinth","received":0,"overdue":1,"pending_lakhs":20.8,"first_due":"2026-12-10"}],
            "bookings":[{"id":41,"lead_id":5,"amount_lakhs":104,"created_at":"2026-11-24 10:00:00","handover_status":"Booking","lead_name":"Arjun","phone":"98•••••210",
              "tower":"A","unit_number":"602","stages":[{"id":3,"booking_id":41,"label":"Plinth","due_date":"2026-12-10","amount_lakhs":20.8,"paid_at":null,
              "receipt_number":null,"last_outcome":null,"promised_on":null,"last_followup_at":null,"state":"Overdue"}],"current_stage":"Plinth","collected_lakhs":30}],
            "outcomes":["Promised to pay","Other"]}"""
        val d = CrmJson.decodeFromString(PaymentsDashboard.serializer(), json)
        assertEquals("Overdue", d.bookings.single().stages.single().state)
        assertTrue(PaymentRules.hasOverdue(d.bookings.single()))
    }

    // ---------- Projects ----------

    @Test fun projectFiltersAndSort() {
        val all = SalesData.projects
        assertEquals(listOf(1L), ProjectRules.filter(all, ProjectRules.Filters(stock = "available")).map { it.id })
        assertEquals(listOf(2L), ProjectRules.filter(all, ProjectRules.Filters(stock = "sold")).map { it.id })
        assertEquals(listOf(3L), ProjectRules.filter(all, ProjectRules.Filters(stock = "none")).map { it.id })
        assertEquals(listOf(2L), ProjectRules.filter(all, ProjectRules.Filters(rera = "missing")).map { it.id })
        assertEquals(listOf(2L, 1L, 3L), ProjectRules.filter(all, ProjectRules.Filters(sort = "price_low")).map { it.id })
        assertEquals(42, ProjectRules.soldOrHeldPercent(all[0]))
    }

    @Test fun unitRightsMatchTheFlatWindow() {
        val head = Session(SalesData.siteHead)
        val seller = Session(Me(User(id = 30, role = "closing_manager", permissions = listOf("unit.hold", "unit.book")), features = mapOf("approvals" to true)))
        val avail = Flat(1, "A", 1, "101", status = "Available")
        val heldByMe = Flat(2, "A", 1, "102", status = "Hold", heldBy = 30, leadId = 9)
        val heldPending = heldByMe.copy(pendingBooking = true)
        val booked = Flat(3, "A", 1, "103", status = "Booked", leadId = 9, hasBooking = true)
        ProjectRules.rights(seller, avail).let { assertTrue(it.hold); assertTrue(it.book); assertFalse(it.release); assertFalse(it.changeCustomer) }
        ProjectRules.rights(seller, heldByMe).let { assertFalse(it.hold); assertTrue(it.book); assertTrue(it.release); assertTrue(it.changeCustomer) }
        ProjectRules.rights(seller, heldPending).let { assertFalse(it.book); assertFalse(it.changeCustomer); assertTrue(it.release) }
        ProjectRules.rights(seller, booked).let { assertFalse(it.book); assertFalse(it.changeCustomer); assertFalse(it.release) }
        // Someone else's hold: only an inventory manager may release it.
        ProjectRules.rights(head, heldByMe).let { assertTrue(it.release); assertTrue(it.changeCustomer) }
        val viewer = Session(Me(User(id = 31, role = "telecaller", permissions = emptyList())))
        ProjectRules.rights(viewer, heldByMe).let { assertFalse(it.release); assertFalse(it.book); assertFalse(it.hold) }
    }

    @Test fun unitsParseAndFilter() {
        val json = """{"units":[{"id":1,"tower":"A","floor":6,"number":"601","configuration":"2 BHK","carpet_sqft":740,"saleable_sqft":null,"facing":null,"note":null,
            "price_lakhs":95,"rate_psf":null,"status":"Hold","hold_until":"2026-12-15 07:00:00","held_by":7,"lead_id":3,"held_by_name":"Asha","lead_name":"Priya",
            "has_booking":0,"booking_id":null,"pending_booking":1}]}"""
        val u = CrmJson.decodeFromString(UnitsResponse.serializer(), json).units.single()
        assertTrue(u.pendingBooking)
        assertFalse(u.hasBooking)
        val units = SalesData.units
        assertTrue(ProjectRules.filterUnits(units, ProjectRules.UnitFilters(budget = "gt200")).isEmpty())
        assertEquals(units.count { it.tower == "B" }, ProjectRules.filterUnits(units, ProjectRules.UnitFilters(tower = "B")).size)
        assertEquals(listOf(6, 5, 4, 3, 2, 1), ProjectRules.towers(units)["A"]!!.keys.toList())
        assertEquals("2B", ProjectRules.shortConfig("2 BHK"))
    }

    // ---------- Links ----------

    @Test fun crmLinksOpenTheNativeScreens() {
        val head = Session(SalesData.siteHead)
        assertEquals("visits", SalesNav.routeFor("/visits", head))
        assertEquals("booking/42", SalesNav.routeFor("/bookings?open=42", head))
        assertEquals("booking/41/receipt/901", SalesNav.routeFor("/bookings/41/receipt/901", head))
        assertEquals("project/3", SalesNav.routeFor("/projects/3", head))
        assertEquals("payments", SalesNav.routeFor("/payments", head))
        assertNull(SalesNav.routeFor("/reports", head))
        val telecaller = Session(Me(User(id = 9, role = "telecaller", permissions = emptyList()), features = mapOf("bookings" to true)))
        assertNull(SalesNav.routeFor("/bookings", telecaller))
        assertNull(SalesNav.routeFor("/payments", telecaller))
        val visitsOff = Session(Me(User(id = 9, role = "telecaller"), features = mapOf("visits" to false)))
        assertNull(SalesNav.routeFor("/visits", visitsOff))
    }
}
