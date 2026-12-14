package com.archstone.connect.manage

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import com.archstone.connect.screens.FakeData
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.ui.account.AccountActions
import com.archstone.connect.ui.account.AccountContent
import com.archstone.connect.ui.account.AccountInfo
import com.archstone.connect.ui.account.AccountUi
import com.archstone.connect.ui.account.AlertChoices
import com.archstone.connect.ui.account.ClaudeState
import com.archstone.connect.ui.account.Goal
import com.archstone.connect.ui.account.Grant
import com.archstone.connect.ui.account.Login
import com.archstone.connect.ui.account.Logins
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.TargetProgress
import com.archstone.connect.ui.approvals.Approval
import com.archstone.connect.ui.approvals.ApprovalsContent
import com.archstone.connect.ui.approvals.ApprovalsUi
import com.archstone.connect.ui.callsdash.Ai
import com.archstone.connect.ui.callsdash.Can
import com.archstone.connect.ui.callsdash.CallActions
import com.archstone.connect.ui.callsdash.CallTab
import com.archstone.connect.ui.callsdash.CallsDashboardContent
import com.archstone.connect.ui.callsdash.CallsUi
import com.archstone.connect.ui.callsdash.Cards
import com.archstone.connect.ui.callsdash.Conversions
import com.archstone.connect.ui.callsdash.DailyTargets
import com.archstone.connect.ui.callsdash.Device
import com.archstone.connect.ui.callsdash.Devices
import com.archstone.connect.ui.callsdash.HourRow
import com.archstone.connect.ui.callsdash.NamedId
import com.archstone.connect.ui.callsdash.Overview
import com.archstone.connect.ui.callsdash.RecordingRow
import com.archstone.connect.ui.callsdash.Recordings
import com.archstone.connect.ui.callsdash.Who
import com.archstone.connect.ui.account.Period
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.duplicates.DupGroup
import com.archstone.connect.ui.duplicates.DupLead
import com.archstone.connect.ui.duplicates.DupUi
import com.archstone.connect.ui.duplicates.DuplicatesContent
import com.archstone.connect.ui.duplicates.DuplicatesPage
import com.archstone.connect.ui.files.FilesContent
import com.archstone.connect.ui.files.FilesUi
import com.archstone.connect.ui.files.MediaItem
import com.archstone.connect.ui.files.MediaList
import com.archstone.connect.ui.files.Storage
import com.archstone.connect.ui.partners.Commission
import com.archstone.connect.ui.partners.MonthBooking
import com.archstone.connect.ui.partners.Partner
import com.archstone.connect.ui.partners.PartnerActions
import com.archstone.connect.ui.partners.PartnerCounts
import com.archstone.connect.ui.partners.PartnersContent
import com.archstone.connect.ui.partners.PartnersPage
import com.archstone.connect.ui.partners.PartnersUi
import com.archstone.connect.ui.partners.RecentLead
import com.archstone.connect.ui.partners.TopPartner
import com.archstone.connect.ui.performance.Agent
import com.archstone.connect.ui.performance.PerfFilters
import com.archstone.connect.ui.performance.PerfTotals
import com.archstone.connect.ui.performance.PerfUi
import com.archstone.connect.ui.performance.PerformanceContent
import com.archstone.connect.ui.performance.PerformanceData
import com.archstone.connect.ui.redevelopment.Deal
import com.archstone.connect.ui.redevelopment.RedevActions
import com.archstone.connect.ui.redevelopment.RedevUi
import com.archstone.connect.ui.redevelopment.RedevelopmentContent
import com.archstone.connect.ui.reports.Collections
import com.archstone.connect.ui.reports.GroupRow
import com.archstone.connect.ui.reports.LabelValue
import com.archstone.connect.ui.reports.Management
import com.archstone.connect.ui.reports.MgmtPeriod
import com.archstone.connect.ui.reports.MgmtTotals
import com.archstone.connect.ui.reports.PeriodInfo
import com.archstone.connect.ui.reports.ProjectRow
import com.archstone.connect.ui.reports.Report
import com.archstone.connect.ui.reports.ReportTab
import com.archstone.connect.ui.reports.ReportsContent
import com.archstone.connect.ui.reports.ReportsUi
import com.archstone.connect.ui.reports.SourceRow
import com.archstone.connect.ui.reports.StageCount
import com.archstone.connect.ui.reports.TeamRow
import com.archstone.connect.ui.team.TeamActions
import com.archstone.connect.ui.team.TeamContent
import com.archstone.connect.ui.team.TeamTab
import com.archstone.connect.ui.team.TeamUi
import com.archstone.connect.ui.team.TeamUser
import com.archstone.connect.ui.team.TargetRow
import com.archstone.connect.ui.team.Targets
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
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

/**
 * The ten manage screens with realistic fake data, light and dark, phone size (412 × 915 dp), for the owner's review
 * next to the web references in mobile/native/design-ref/. `gradlew recordRoborazziDebug` writes
 * app/screenshots/manage_*.png; a normal test run checks that each screen renders and shows its key text.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = ScreenshotApp::class)
class ManageScreensTest(private val dark: Boolean) {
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

    private val mode get() = if (dark) "dark" else "light"
    private val nav = ManageNav()
    private fun at(min: Long) = FakeData.at(min)

    private fun shot(name: String, expect: String, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) { ArchstoneTheme(dark = dark) { content() } }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onAllNodesWithText(expect, substring = true).onFirst().assertExists()
        captureScreenRoboImage("screenshots/manage_${name}_$mode.png")
    }

    // ---------- Performance ----------
    private val agents = listOf(
        Agent(1, "Asha Patil", "telecaller", "West", set = 18, due = 22, onTime = 17, late = 3, missed = 2, pending = 4, moved = 5, onTimeRate = 77, avgDelayMinutes = 24,
            calls = 64, connected = 31, connectRate = 48, visits = 5, newLeads = 21, booked = 2, responseMinutes = 9, score = 78, targetScore = 82),
        Agent(2, "Ravi Kumar", "telecaller", "West", due = 15, onTime = 8, late = 3, missed = 4, onTimeRate = 53, calls = 40, connected = 14, connectRate = 35, visits = 2,
            booked = 0, responseMinutes = 22, score = 52, targetScore = 45),
        Agent(3, "Neha Shah", "closing_manager", "", due = 10, onTime = 9, late = 1, onTimeRate = 90, calls = 22, connected = 15, connectRate = 68, visits = 7, booked = 3,
            responseMinutes = 6, score = 88, targetScore = 100),
        Agent(4, "Imran Khan", "telecaller", "East", due = 6, onTime = 1, missed = 5, onTimeRate = 17, calls = 9, connected = 2, connectRate = 22, score = 31),
    )

    @Test fun performanceTeam() = shot("performance_team", "Every agent") {
        PerformanceContent(PerfUi(loading = false, data = PerformanceData(agents, PerfTotals(53, 35, 7, 11, 4, 66), teamView = true, graceMinutes = 30, teams = listOf("East", "West")),
            filters = PerfFilters()), nav, {}, {}, {})
    }

    @Test fun performanceMine() = shot("performance_mine", "Open follow-ups") {
        PerformanceContent(PerfUi(loading = false, data = PerformanceData(agents.take(1), teamView = false, graceMinutes = 30), meId = 1,
            myGoals = TargetProgress("2026-12", streak = 6, goals = listOf(Goal("calls", "Calls", "", 600.0, 412.0, 69), Goal("qualified", "Qualified leads", "", 30.0, 21.0, 70),
                Goal("visits", "Site visits", "", 12.0, 5.0, 42)), score = 60)), nav, {}, {}, {})
    }

    // ---------- Team ----------
    private val people = listOf(
        TeamUser(1, "Vikram Desai", "vikram@archstone.in", "+919820000001", "admin", lastLoginAt = at(-30)),
        TeamUser(2, "Neha Shah", "neha@archstone.in", "+919820000002", "site_head", team = "West", lastLoginAt = at(-120), managerId = 1, managerName = "Vikram Desai"),
        TeamUser(3, "Asha Patil", "asha@archstone.in", "+919820000003", "telecaller", team = "West", lastLoginAt = at(-10), managerId = 2, managerName = "Neha Shah"),
        TeamUser(4, "Ravi Kumar", "ravi@archstone.in", null, "telecaller", status = "paused", team = "West", managerId = 2, managerName = "Neha Shah"),
        TeamUser(5, "Imran Khan", "imran@archstone.in", null, "closing_manager", lastLoginAt = at(-2000)),
    )

    @Test fun teamPeople() = shot("team_people", "Never signed in") {
        TeamContent(TeamUi(loading = false, users = people, meId = 1, canManage = true, canTargets = true), nav, "https://crm.pyunoraomkar.com", TeamActions())
    }

    @Test fun teamTargets() = shot("team_targets", "Set target") {
        TeamContent(TeamUi(loading = false, users = people, meId = 1, canManage = true, canTargets = true, targets = Targets(true, "2026-12", listOf(
            TargetRow(3, "Asha Patil", "telecaller", listOf(Goal("calls", "Calls", "", 600.0, 412.0, 69), Goal("qualified", "Qualified leads", "", 30.0, 21.0, 70), Goal("visits", "Site visits", "", 12.0, 5.0, 42)), 60),
            TargetRow(2, "Neha Shah", "site_head", listOf(Goal("visits", "Site visits", "", 20.0, 22.0, 100), Goal("bookings", "Bookings", "", 4.0, 4.0, 100), Goal("collected_lakhs", "Amount collected", "lakhs", 250.0, 180.0, 72)), 91),
            TargetRow(5, "Imran Khan", "closing_manager", listOf(Goal("calls", "Calls"), Goal("visits", "Site visits"), Goal("bookings", "Bookings")), null),
        ))), nav, "https://crm.pyunoraomkar.com", TeamActions(), startTab = TeamTab.Targets)
    }

    // ---------- Duplicates ----------
    @Test fun duplicates() = shot("duplicates", "Keep this one") {
        val g1 = DupGroup("email:1-2", "email", listOf("email"), "Same email", listOf("Same email"), 2, listOf(
            DupLead(11, "Priya Nair", "+91 98200 11223", "priya.nair@gmail.com", "Contacted", "Meta Ads", at(-4000), at(-90), "Harbour Square", "Asha Patil", 2, 2, listOf("Asha Patil", "Ravi Kumar")),
            DupLead(12, "Priya N", "+91 98200 99881", "priya.nair@gmail.com", "Not Contacted", "Website", at(-600), null, "Harbour Square", "Ravi Kumar", 1, 1, listOf("Ravi Kumar")),
        ))
        val g2 = DupGroup("name:3-4", "similar", listOf("similar", "phone"), "Similar name", listOf("Similar name", "Same number history"), 0, listOf(
            DupLead(13, "Mohammed Irfan", "+91 99300 44556", "", "Qualified", "99acres", at(-20000), at(-3000), "Skyline Residences", "Neha Shah"),
            DupLead(14, "Md Irfan", "+91 99300 44556", "", "Not Contacted", "Housing.com", at(-300), null, null, null),
        ))
        DuplicatesContent(DupUi(loading = false, data = DuplicatesPage(listOf(g1, g2), totalGroups = 2, totalLeads = 4, severalCallers = 1, canMerge = true)), nav, { _, _ -> }, {}, {}, { _, _ -> }, {})
    }

    // ---------- Approvals ----------
    @Test fun approvals() = shot("approvals", "Approve") {
        ApprovalsContent(ApprovalsUi(loading = false, review = true, admin = true, meId = 1, role = "admin", list = listOf(
            Approval(1, 11, "Priya Nair", "booking", "pending", "Harbour Square", "B", "1204", 128.5, 0.0, 3, "Asha Patil", at(-95), "Wants possession by March."),
            Approval(2, 12, "Mohammed Irfan", "discount", "pending", "Skyline Residences", "A", "703", 96.0, 1.5, 5, "Imran Khan", at(-400)),
            Approval(3, 13, "Sunita Rao", "booking", "approved", "Harbour Square", "C", "305", 88.0, 0.0, 3, "Asha Patil", at(-5000)),
            Approval(4, 14, "Kunal Mehta", "booking", "rejected", "Skyline Residences", "A", "1102", 104.0, 0.0, 5, "Imran Khan", at(-9000), "Unit already on hold."),
        )), nav, {}, {}, {}, { _, _ -> }, {})
    }

    // ---------- Partners ----------
    @Test fun partners() = shot("partners", "Contact today") {
        val ps = listOf(
            Partner(1, "Rajesh Shah", "Shah Realty", "Andheri East", "+919820012345", commissionPercent = 2.0, managerName = "Kiran Joshi", due = true, lastContactAt = at(-14000),
                nextContactOn = "2026-12-14", leads = 14, bookings = 3, bookingLakhs = 310.0, dueLakhs = 4.2),
            Partner(2, "Meera Iyer", "Prime Homes", "Powai", "+919820054321", commissionPercent = 1.5, managerName = "Kiran Joshi", leads = 6, bookings = 1, bookingLakhs = 92.0, dueLakhs = 1.4,
                lastContactAt = at(-1500), nextContactOn = "2026-12-20"),
            Partner(3, "Anil Gupta", null, "Thane", null, commissionPercent = 2.0, status = "paused", due = false, leads = 2),
        )
        PartnersContent(PartnersUi(loading = false, admin = true, bookingManage = true, data = PartnersPage("2026-12-14", ps,
            recentLeads = listOf(RecentLead(21, "Sameer Kulkarni", "Contacted", at(-300), "Rajesh Shah", "Harbour Square")),
            monthBookings = listOf(MonthBooking(1, 128.5, 11, "Priya Nair", "Rajesh Shah", "Harbour Square", "B", "1204")),
            counts = PartnerCounts(9, 4), topPartners = listOf(TopPartner(1, "Rajesh Shah", "Shah Realty", 3, 310.0), TopPartner(2, "Meera Iyer", "Prime Homes", 1, 92.0)),
            commissions = listOf(Commission(1, "pending", 2.0, 2.57, "Rajesh Shah", "Priya Nair", 128.5), Commission(2, "approved", 1.5, 1.38, "Meera Iyer", "Sunita Rao", 92.0)),
            canMove = true)), nav, PartnerActions())
    }

    // ---------- Redevelopment ----------
    @Test fun redevelopment() = shot("redevelopment", "Opportunities") {
        RedevelopmentContent(RedevUi(loading = false, deals = listOf(
            Deal(1, "Shanti Nagar CHS", "SRA", "Dharavi", 120000.0, 300, ownerName = "Neha Shah", stage = "Identified"),
            Deal(2, "Gokul Dham Plot", "Private Land", "Borivali West", 45000.0, null, ownerName = "Vikram Desai", stage = "Identified"),
            Deal(3, "Sai Krupa CHS", "BMC Land", "Sion", 18000.0, 64, ownerName = "Neha Shah", stage = "Feasibility"),
        )), nav, RedevActions())
    }

    // ---------- Files ----------
    @Test fun files() = shot("files", "Property Files") {
        FilesContent(FilesUi(loading = false, canManage = true, data = MediaList(listOf(
            MediaItem(1, null, "Harbour Square brochure", "document", "harbour.pdf", "application/pdf", 4_200_000, projectName = "Harbour Square"),
            MediaItem(2, null, "Skyline walkthrough", "video", "walk.mp4", "video/mp4", 24_000_000, projectName = "Skyline Residences"),
            MediaItem(3, null, "Floor plans, Tower B", "document", "plans.pdf", "application/pdf", 1_100_000, projectName = "Harbour Square"),
            MediaItem(4, null, "Price list December", "document", "prices.pdf", "application/pdf", 300_000),
        ), Storage(used = 3_800_000_000, limit = 5_000_000_000))), nav, absolute = { it }, onProject = {}, onRefresh = {}, onRetry = {}, onDelete = {})
    }

    // ---------- Reports ----------
    private val report = Report(30,
        funnel = listOf(StageCount("Not Contacted", 42), StageCount("Contacted", 31), StageCount("Qualified", 18), StageCount("Site Visit Scheduled", 9), StageCount("Site Visit Done", 7),
            StageCount("Working Deal", 4), StageCount("Booked", 3)),
        sources = listOf(SourceRow("Meta Ads", 52, 14, 6, 2, 84000.0, 1615.0), SourceRow("Website", 31, 9, 3, 1, null, null), SourceRow("99acres", 18, 4, 1, 0, 22000.0, 1222.0),
            SourceRow("Walk-in", 6, 4, 4, 1, null, null)),
        projects = listOf(ProjectRow("Harbour Square", 61, 9, 3, 385.5), ProjectRow("Skyline Residences", 46, 5, 1, 96.0)),
        team = listOf(TeamRow(3, "Asha Patil", "telecaller", 40, 64, 31, 5, 2, 9.0), TeamRow(2, "Ravi Kumar", "telecaller", 33, 40, 14, 2, 0, 22.5)),
        lost = listOf(LabelValue("Budget mismatch", 6), LabelValue("Location mismatch", 3), LabelValue("Bought elsewhere", 2)),
        canSeeSpend = true, collections = Collections(820.0, 515.0, 64.0), newLeads = 107)

    @Test fun reportsOverview() = shot("reports_overview", "Conversion") {
        ReportsContent(ReportsUi(loading = false, report = report, canAsk = true, canSpend = true), nav, {}, {}, {}, {}, {}, { _, _ -> })
    }

    @Test fun reportsCampaigns() = shot("reports_campaigns", "Campaign results") {
        ReportsContent(ReportsUi(loading = false, tab = ReportTab.Campaigns, management = Management(PeriodInfo("2026-11-15", "2026-12-14", 30),
            MgmtPeriod(MgmtTotals(107, 71, 88, 61, 240, 380, 82, 22, 4, 512.0), bySource = listOf(GroupRow("Meta Ads", "Meta Ads", "", 52, 44, 6, 2, 9, 79)),
                byCampaign = listOf(GroupRow("a", "Meta Ads", "Diwali Harbour", 31, 27, 4, 2, 6, 84), GroupRow("b", "Meta Ads", "Skyline launch", 21, 17, 2, 0, 3, 71),
                    GroupRow("c", "Google Ads", "Brand search", 12, 11, 1, 1, 1, 92))))), nav, {}, {}, {}, {}, {}, { _, _ -> })
    }

    // ---------- Calls dashboard ----------
    private fun j(s: String) = com.archstone.connect.data.CrmJson.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
    private val employees = listOf(
        j("""{"user_id":3,"name":"Asha Patil","role":"telecaller","team":"West","device":{"id":1,"name":"Galaxy A15","online":true,"battery_percent":76},"total":31,"incoming":9,"outgoing":22,"missed":2,"rejected":0,"connected":24,"to_call_back":1,"talk_seconds":5400,"avg_seconds":225,"recordings":20,"recording_upload_rate":83,"follow_ups_done":7,"daily_call_target":60,"last_call_at":"${at(-3)}","last_activity_at":"${at(-2)}"}"""),
        j("""{"user_id":5,"name":"Imran Khan","role":"telecaller","team":"West","device":{"id":2,"name":"Redmi Note 13","online":false,"last_seen_at":"${at(-500)}"},"total":0,"incoming":0,"outgoing":0,"missed":0,"rejected":0,"connected":0,"talk_seconds":0,"avg_seconds":0,"recordings":0,"follow_ups_done":0}"""),
    )
    private val callList = j("""{"total":3,"page":1,"page_size":25,"rows":[
        {"key":"c1","phone_call_id":1,"type":"outgoing","direction":"outgoing","status":"answered","started_at":"${at(-25)}","duration_seconds":312,"employee":{"id":3,"name":"Asha Patil"},"device":{"id":1,"name":"Galaxy A15"},"number":"98200•••223","number_masked":true,"match_status":"matched","match_method":"exact","recording_status":"uploaded","lead":{"id":11,"name":"Priya Nair","project_name":"Riverside","source":"Meta Ads"},"recording":{"ref":"r1","id":1,"parked":false,"play_url":"/api/call-recordings/1/play","flagged":false},"ai":{"status":"done","summary":"Interested in a 2 BHK in Tower B; wants a site visit on Saturday.","qualification":"hot"},"tags":[],"dismissed":false},
        {"key":"c2","phone_call_id":2,"type":"missed","direction":"incoming","status":"missed","started_at":"${at(-60)}","duration_seconds":0,"employee":{"id":3,"name":"Asha Patil"},"number":"98111•••909","number_masked":true,"match_status":"unmatched","contact_kind":"","recording_status":"none","lead":null,"recording":null,"ai":null,"tags":[],"dismissed":false,"needs_callback":true},
        {"key":"c3","phone_call_id":3,"type":"incoming","direction":"incoming","status":"answered","started_at":"${at(-140)}","duration_seconds":95,"employee":{"id":2,"name":"Ravi Kumar"},"number":"99300•••556","number_masked":true,"match_status":"matched","match_method":"alternate","recording_status":"pending","lead":{"id":13,"name":"Mohammed Irfan"},"recording":null,"ai":null,"tags":["loan"],"dismissed":false}
    ]}""")
    private val calls = CallsUi(tabs = listOf(CallTab.Overview, CallTab.Calls, CallTab.Recordings, CallTab.Phones), loading = false, manage = true, period = Period.Today,
        employees = employees, calls = callList, canDelete = true, canListen = true,
        overview = Overview(Cards(84, 31, 49, 4, 0, 62, 18, 14_400, 41, 38, 2, 1, 6, 1, 1, 1, 5, 1), 3, mapOf("hot" to 4, "warm" to 6, "cold" to 2),
            Conversions(52, 8, 2), DailyTargets(60, 90), listOf(NamedId(5, "Imran Khan")), emptyList(),
            (9..19).map { HourRow(it, it % 3 + 1, it % 5 + 2, if (it == 12) 2 else 0) },
            storage = com.archstone.connect.ui.callsdash.Storage(164, 2_400_000_000, 3, 900_000, 20_000, 40_000_000_000, 180)),
        recordings = Recordings(listOf(
            RecordingRow("r1", 1, false, "/api/call-recordings/1/play", Who(11, "Priya Nair"), Who(3, "Asha Patil"), null, "98200•••223", true, at(-25), at(-25), 312, 1_900_000,
                type = "outgoing", ai = Ai("done", "Interested in a 2 BHK in Tower B; wants a site visit on Saturday.", "hot")),
            RecordingRow("r2", 2, false, "/api/call-recordings/2/play", Who(13, "Mohammed Irfan"), Who(2, "Ravi Kumar"), null, "99300•••556", true, at(-140), at(-140), 95, 600_000,
                type = "incoming", flagged = true, flagReason = "Promised a discount we do not offer", flaggedByName = "Neha Shah"),
            RecordingRow("p3", 3, true, "/api/call-recordings/parked/3/play", null, Who(3, "Asha Patil"), null, "98111•••909", true, at(-300), at(-300), 41, 250_000, type = "incoming"),
        ), 3, can = Can(listen = true, manage = true)),
        devices = Devices(listOf(
            Device(1, "Galaxy A15", "samsung", "SM-A155F", "14", "2.6-in-crm-app", "active", at(-3), at(-20), "Asha Patil", 3, 120, true, 76, false, "wifi", "Recordings/Call",
                callsToday = 31, healthStatus = "FULLY SUPPORTED"),
            Device(2, "Redmi Note 13", "Xiaomi", "23090RA98I", "13", "2.6-in-crm-app", "active", at(-500), at(-900), "Imran Khan", 5, 44, false, 18, false, "mobile",
                "MIUI/sound_recorder/call_rec", queuePending = 3, callsToday = 0, healthStatus = "DEVICE OFFLINE", troubleshooting = listOf("Ask Imran to open the app and check the internet.")),
        ), 2_400_000_000, 164),
    )

    @Test fun callsOverview() = shot("calls_overview", "Total talk time") { CallsDashboardContent(calls, nav, CallActions()) }
    @Test fun callsRecordings() = shot("calls_recordings", "Priya Nair") { CallsDashboardContent(calls.copy(tab = CallTab.Recordings, period = Period.All), nav, CallActions()) }
    @Test fun callsPhones() = shot("calls_phones", "Recordings stored") { CallsDashboardContent(calls.copy(tab = CallTab.Phones), nav, CallActions()) }
    @Test fun callsList() = shot("calls_list", "To call back") { CallsDashboardContent(calls.copy(tab = CallTab.Calls), nav, CallActions()) }
    @Test fun callsListPicked() = shot("calls_list_picked", "Select all on this page") { CallsDashboardContent(calls.copy(tab = CallTab.Calls, picked = setOf(1L, 2L), callSort = com.archstone.connect.ui.callsdash.CallRules.Sort.When to -1), nav, CallActions()) }
    @Test fun callsPhonesFailed() = shot("calls_phones_waiting", "Phones with uploads waiting") { CallsDashboardContent(calls.copy(tab = CallTab.Phones, phonesHealth = "waiting"), nav, CallActions()) }
    @Test fun callsOverviewEmployees() {
        compose.setContent {
            CompositionLocalProvider(LocalClock provides FakeData.clock) { ArchstoneTheme(dark = dark) { CallsDashboardContent(calls, nav, CallActions()) } }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.hasTestTag("calls-overview")).performScrollToNode(androidx.compose.ui.test.hasText("See this person's calls", substring = true))
        compose.waitForIdle()
        compose.onAllNodesWithText("Asha Patil", substring = true).onFirst().assertExists()
        captureScreenRoboImage("screenshots/manage_calls_overview_employees_$mode.png")
        compose.onNode(androidx.compose.ui.test.hasTestTag("calls-overview")).performScrollToNode(androidx.compose.ui.test.hasText("Recording storage"))
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/manage_calls_overview_storage_$mode.png")
    }

    // ---------- Account ----------
    @Test fun account() = shot("account", "Two-factor login") {
        AccountContent(AccountUi(loading = false, name = "Asha Patil", role = "telecaller", email = "asha@archstone.in",
            info = AccountInfo(twoFactor = false, googleAvailable = true, alertPrefs = AlertChoices(mapOf("team" to false), mapOf("new_lead" to true, "overdue" to false)),
                hasPhone = true, appPushReady = true, appDevices = 1),
            alerts = AlertChoices(mapOf("team" to false), mapOf("new_lead" to true, "overdue" to false)),
            logins = Logins(listOf(Login(at(-30), "49.36.10.4"), Login(at(-1500), "49.36.10.4")), 2),
            claude = ClaudeState(true, "https://crm.pyunoraomkar.com/mcp", true, listOf(Grant(1, "Claude", at(-9000), at(-60))))), nav, AccountActions())
    }
}
