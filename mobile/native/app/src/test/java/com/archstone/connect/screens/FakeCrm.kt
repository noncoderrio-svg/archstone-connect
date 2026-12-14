package com.archstone.connect.screens

import com.archstone.connect.data.AppInfo
import com.archstone.connect.data.Brief
import com.archstone.connect.data.Caller
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Dashboard
import com.archstone.connect.data.DashboardStats
import com.archstone.connect.data.DashboardTask
import com.archstone.connect.data.DashboardVisit
import com.archstone.connect.data.DialerList
import com.archstone.connect.data.DialerLists
import com.archstone.connect.data.DialerNext
import com.archstone.connect.data.Directory
import com.archstone.connect.data.DirectoryLabel
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.DuplicateLead
import com.archstone.connect.data.FollowupCounts
import com.archstone.connect.data.FollowupTask
import com.archstone.connect.data.FollowupsResponse
import com.archstone.connect.data.FollowupsSummary
import com.archstone.connect.data.LastTouch
import com.archstone.connect.data.LeadCall
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.LeadFlags
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.LeadTask
import com.archstone.connect.data.LeadVisit
import com.archstone.connect.data.LeadsLive
import com.archstone.connect.data.LeadsPage
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.data.LoginResponse
import com.archstone.connect.data.Me
import com.archstone.connect.data.MetaInfo
import com.archstone.connect.data.NextAction
import com.archstone.connect.data.Notification
import com.archstone.connect.data.NotificationsResponse
import com.archstone.connect.data.OkResponse
import com.archstone.connect.data.PresenceResponse
import com.archstone.connect.data.ProjectInfo
import com.archstone.connect.data.QueueLead
import com.archstone.connect.data.RecentCaller
import com.archstone.connect.data.RecentCallers
import com.archstone.connect.data.TimelineItem
import com.archstone.connect.data.User
import com.archstone.connect.data.VoiceConfig
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * A pretend CRM for the screenshot tests: realistic data for a Pune real-estate sales team, served over a local
 * MockWebServer with exactly the JSON shapes the app reads (encoded from the app's own models).
 */
object FakeData {
    /** A fixed "now" (Monday 14 Dec 2026, 1:00 pm in Pune), so every capture shows the same times in both themes. */
    val now: Instant = Instant.parse("2026-12-14T07:30:00Z")
    val clock: Clock = Clock.fixed(now, ZoneId.of("Asia/Kolkata"))
    fun at(minutes: Long): String = CrmTime.toDb(now.plus(Duration.ofMinutes(minutes)))

    val me = Me(
        user = User(
            id = 7, name = "Asha Patil", email = "asha.patil@archstone.in", phone = "+91 98220 41736",
            role = "sourcing_manager", dataScope = "team", twoFactor = true, projectIds = listOf(1, 2, 3),
            permissions = listOf("ai.use", "lead.reassign", "visit.checkin", "recording.listen", "calls.monitor", "payment.followup"),
        ),
        aiEnabled = true, whatsappLive = true, telephonyLive = false,
        features = mapOf("ai" to true, "calls" to true, "dialer" to true, "visits" to true, "bookings" to true, "payments" to true),
    )

    val summary = FollowupsSummary(overdue = 3, today = 6, upcoming = 14, unread = 4, approvals = 2, visitsToday = 2)

    val directory = Directory(
        users = listOf(DirectoryUser(7, "Asha Patil", "sourcing_manager"), DirectoryUser(9, "Vikram Joshi", "telecaller"), DirectoryUser(11, "Neha Deshpande", "closing_manager")),
        labels = listOf(DirectoryLabel("NRI", "violet"), DirectoryLabel("Investor", "gold"), DirectoryLabel("Referral", "teal"), DirectoryLabel("Loan approved", "green")),
    )

    private fun lead(
        id: Long, name: String, phone: String, stage: String, temp: String?, project: String, config: String, budget: Double,
        source: String, owner: String?, activity: Long, labels: List<String> = emptyList(), flags: LeadFlags = LeadFlags(),
        live: List<LiveViewer> = emptyList(), unread: Int = 0, disposition: String? = null, comment: String? = null,
        actor: String? = null, next: Long? = null, score: Int? = null,
    ) = LeadSummary(
        id = id, name = name, phone = phone, source = source, stage = stage, configuration = config, budgetLakhs = budget,
        temperature = temp, score = score, labels = labels, createdAt = at(-60L * 24 * 3), lastActivityAt = at(activity),
        unreadCount = unread, projectName = project, ownerName = owner, nextTaskAt = next?.let { at(it) }, flags = flags,
        live = live, lastDisposition = disposition, lastComment = comment, lastActor = actor,
    )

    private val callers = listOf(
        Caller(7, "Asha Patil", at(-180), isOwner = true, role = "sourcing_manager"),
        Caller(9, "Vikram Joshi", at(-3), role = "telecaller"),
    )

    val leads = listOf(
        lead(101, "Rohan Mehta", "+91 98765 43210", "Site Visit Scheduled", "Hot", "Archstone Skyline, Baner", "3 BHK", 145.0,
            "Facebook", "Asha Patil", -4, listOf("NRI", "Investor"), LeadFlags(3, listOf(118), callers),
            listOf(LiveViewer("Vikram Joshi", "calling")), unread = 2, disposition = "Interested",
            comment = "Wants the corner flat, visiting Saturday with family", actor = "Asha", next = 120, score = 86),
        lead(102, "Priya Nair", "+91 99230 11874", "Qualified", "Warm", "Archstone Greens, Wakad", "2 BHK", 82.0,
            "Website", "Vikram Joshi", -35, listOf("Loan approved"), LeadFlags(enquiries = 2), disposition = "Call Back",
            comment = "Asked for the cost sheet on WhatsApp", actor = "Vikram", next = 45, score = 71),
        lead(103, "Imran Shaikh", "+91 90110 55628", "Not Contacted", "Hot", "Archstone Skyline, Baner", "4 BHK", 210.0,
            "99acres", null, -12, flags = LeadFlags(duplicateIds = listOf(131)), score = 78),
        lead(104, "Sneha Kulkarni", "+91 97654 22019", "Contacted", null, "Archstone Riverside, Kharadi", "2 BHK", 74.5,
            "Google Ads", "Asha Patil", -95, disposition = "Not Reachable", comment = "Switched off twice, try after 6 pm", actor = "Asha"),
        lead(105, "Aditya Rao", "+91 98901 76543", "Working Deal", "Hot", "Archstone Greens, Wakad", "3 BHK", 118.0,
            "Referral", "Neha Deshpande", -180, listOf("Referral"), LeadFlags(callers = listOf(Caller(11, "Neha Deshpande", at(-180), true, "closing_manager"), Caller(7, "Asha Patil", at(-1440), false, "sourcing_manager"))),
            disposition = "Tentative", comment = "Negotiating floor rise, decision by Friday", actor = "Neha", next = 1440, score = 90),
        lead(106, "Kavita Joshi", "+91 93720 88415", "Future Prospect", "Cold", "Archstone Riverside, Kharadi", "1 BHK", 48.0,
            "Walk-in", "Vikram Joshi", -2880, disposition = "Low Budget"),
        lead(107, "Rahul Bhosale", "+91 96040 31207", "Site Visit Done", "Warm", "Archstone Skyline, Baner", "3 BHK", 132.0,
            "Facebook", "Asha Patil", -400, listOf("Investor"), unread = 1, disposition = "Connected", comment = "Liked the show flat, comparing with Kolte Patil", actor = "Asha"),
        lead(108, "Meera Iyer", "+91 99600 47152", "Did Not Respond", null, "Archstone Greens, Wakad", "2 BHK", 79.0,
            "MagicBricks", "Vikram Joshi", -5000, disposition = "Busy"),
    )

    val leadsPage = LeadsPage(
        leads = leads, total = 248, page = 1, pageSize = 40,
        stageCounts = mapOf("Not Contacted" to 42, "Contacted" to 61, "Qualified" to 38, "Site Visit Scheduled" to 17, "Site Visit Done" to 22,
            "Working Deal" to 9, "Booked" to 6, "Future Prospect" to 28, "Did Not Respond" to 19, "Unqualified" to 4, "Lost" to 2),
        unassigned = 7, severalCallers = 5, duplicateGroups = 3,
    )

    val leadDetail = LeadDetail(
        lead = LeadFull(
            id = 101, name = "Rohan Mehta", phone = "+91 98765 43210", email = "rohan.mehta@gmail.com", source = "Facebook",
            stage = "Site Visit Scheduled", projectId = 1, configuration = "3 BHK", budgetLakhs = 145.0, preferredLocation = "Baner, Balewadi",
            timeline = "Within 3 months", ownerId = 7, score = 86, temperature = "Hot", scoreReason = "Visit booked, budget fits, replied today",
            labels = listOf("NRI", "Investor"), unreadCount = 2, lastActivityAt = at(-4), createdAt = at(-60L * 24 * 9),
            lastDisposition = "Interested", formName = "Skyline launch form", adset = "Pune NRI 30-55", language = "English, Hindi",
            profile = JsonPrimitive("""{"occupation":"Software architect (Dubai)","purpose":"Investment + own use","funding":"Home loan, 30% own"}"""),
            ownerName = "Asha Patil", presalesName = "Vikram Joshi",
        ),
        flags = LeadFlags(3, listOf(118), callers),
        duplicates = listOf(DuplicateLead(118, "Rohan M", "+91 98765 43210", "Contacted", "Vikram Joshi")),
        live = listOf(LiveViewer("Vikram Joshi", "calling")),
        project = ProjectInfo(1, "Archstone Skyline, Baner", "Baner, Pune"),
        calls = listOf(LeadCall(1, "completed", 312, at(-180), "Asha Patil", true)),
        timeline = listOf(
            TimelineItem(1, "call", "Call · Interested · 5m 12s", "Wants the corner flat on a higher floor. Visiting Saturday 11 am with family.", at(-4), "Asha Patil"),
            TimelineItem(2, "whatsapp", "WhatsApp sent", "Brochure and floor plans for 3 BHK (Tower B)", at(-50), "Vikram Joshi"),
            TimelineItem(3, "stage", "Stage → Site Visit Scheduled", null, at(-55), "Asha Patil"),
            TimelineItem(4, "note", "Note", "Prefers east-facing. Parents will stay with them, needs lift and covered parking.", at(-60L * 26), "Asha Patil"),
            TimelineItem(5, "enquiry", "Enquired again (Facebook)", "Skyline launch form", at(-60L * 24 * 3), null),
        ),
        tasks = listOf(
            LeadTask(31, "Call back", at(120), "Confirm Saturday visit and share cost sheet", null, "Asha Patil"),
            LeadTask(30, "Send cost sheet", at(-60L * 20), null, at(-60L * 19), "Vikram Joshi"),
        ),
        visits = listOf(LeadVisit(5, at(60L * 24 * 2), "scheduled", "Archstone Skyline, Baner")),
    )

    val next = NextAction("Call back and confirm Saturday's site visit", "He asked for the cost sheet before the visit; visit is in 2 days.")

    val recentCallers = RecentCallers(
        warning = "Vikram Joshi is on a call with Rohan right now.",
        recent = listOf(RecentCaller(9, "Vikram Joshi", "telecaller", at(-3), "3 min ago")),
        live = listOf(LiveViewer("Vikram Joshi", "calling")), ownerName = "Asha Patil",
    )

    val dashboard = Dashboard(
        stats = DashboardStats(totalLeads = 248, newToday = 12, hot = 31, awaitingResponse = 8, unassigned = 7, unread = 4, callsToday = 18, bookedThisMonth = 6, overdueTasks = 3),
        myTasks = listOf(
            DashboardTask(41, 102, "Call back", at(-25), "Cost sheet for 2 BHK", "Priya Nair", "Warm"),
            DashboardTask(42, 101, "Call back", at(120), "Confirm Saturday visit", "Rohan Mehta", "Hot"),
            DashboardTask(43, 105, "Meeting", at(300), "Negotiation with Neha", "Aditya Rao", "Hot"),
        ),
        queue = listOf(
            QueueLead(103, "Imran Shaikh", "99acres", "Not Contacted", "Hot", at(-12), "Archstone Skyline, Baner"),
            QueueLead(109, "Pooja Gaikwad", "Facebook", "Not Contacted", null, at(-40), "Archstone Greens, Wakad"),
        ),
        visitsToday = listOf(DashboardVisit(6, 107, at(150), "scheduled", "Rahul Bhosale", "Archstone Skyline, Baner")),
    )

    val brief = Brief(
        items = listOf(
            "3 follow-ups are overdue. Priya Nair has waited the longest (25 min).",
            "12 new leads today, 4 of them Hot. Imran Shaikh (4 BHK, ₹2.1 Cr) has not been called yet.",
            "2 site visits today at Skyline, Baner.",
        ),
        links = listOf("/followups", "/hot", null),
    )

    private fun task(id: Long, leadId: Long, type: String, due: Long, notes: String?, name: String, phone: String, temp: String?, project: String) =
        FollowupTask(id, leadId, type, at(due), notes, null, name, phone, temp, project, "Asha Patil")

    val followups = FollowupsResponse(
        tasks = listOf(
            task(41, 102, "Call back", -25, "Cost sheet for 2 BHK, she is comparing with Wakad Heights", "Priya Nair", "+91 99230 11874", "Warm", "Archstone Greens, Wakad"),
            task(44, 104, "Call back", -90, "Not reachable twice, try after 6 pm", "Sneha Kulkarni", "+91 97654 22019", null, "Archstone Riverside, Kharadi"),
            task(45, 108, "Send WhatsApp", -60L * 26, "Send revised payment plan", "Meera Iyer", "+91 99600 47152", null, "Archstone Greens, Wakad"),
        ),
        counts = FollowupCounts(overdue = 3, today = 6, upcoming = 14),
        types = listOf("Call back", "Send WhatsApp", "Send cost sheet", "Meeting", "Email"),
    )

    val dialerLists = DialerLists(listOf(
        DialerList(1, "Skyline hot leads", "smart", false, "Archstone Skyline, Baner", 23, 40),
        DialerList(2, "Wakad re-engage", "manual", false, "Archstone Greens, Wakad", 11, 35),
    ))

    val dialerNext = DialerNext(
        lead = LeadFull(id = 104, name = "Sneha Kulkarni", phone = "+91 97654 22019", source = "Google Ads", stage = "Contacted",
            configuration = "2 BHK", budgetLakhs = 74.5, temperature = "Warm", labels = listOf("Loan approved"), ownerName = "Asha Patil",
            lastDisposition = "Not Reachable", preferredLocation = "Kharadi, Viman Nagar"),
        project = ProjectInfo(3, "Archstone Riverside, Kharadi", "Kharadi, Pune", callScript = "Introduce Riverside's river-facing 2 BHKs, ask about loan status and a weekend visit."),
        last = LastTouch("Call · Not Reachable", "Switched off twice, try after 6 pm", at(-95)),
        remaining = 23, callsToday = 18, why = "Follow-up due now",
    )

    val notifications = NotificationsResponse(
        listOf(
            Notification(1, "New Hot lead: Imran Shaikh", "4 BHK at Skyline, Baner · ₹2.1 Cr · 99acres", "/leads/103", null, at(-12), "lead"),
            Notification(2, "Follow-up overdue", "Call back Priya Nair (cost sheet for 2 BHK)", "/followups", null, at(-25), "task"),
            Notification(3, "Rohan Mehta replied on WhatsApp", "\"Saturday 11 works. Please share the cost sheet.\"", "/leads/101", null, at(-50), "whatsapp"),
            Notification(4, "Site visit today", "Rahul Bhosale at Skyline, Baner · 4:30 pm", "/leads/107", null, at(-120), "visit"),
            Notification(5, "Booking approved", "Unit B-1204 for Aditya Rao was approved by Neha", "/leads/105", at(-200), at(-300), "approval"),
            Notification(6, "Lead assigned to you", "Kavita Joshi · Riverside, Kharadi", "/leads/106", at(-1400), at(-1500), "lead"),
            Notification(7, "Weekly report ready", "Your team made 412 calls and 9 site visits this week", "/reports", at(-2900), at(-3000), "report"),
        ),
        unread = 4,
    )

    val voiceConfig = VoiceConfig(
        enabled = true, assistantName = "Archstone AI", welcomeMessage = "Namaste Asha! What should we work on?",
        languages = listOf("en", "hi", "mr"), defaultLanguage = "en", speakReplies = true, wakeWord = true,
    )
}

/** Routes each request to the right fake answer; anything unknown is a 404 like the real server. */
class FakeCrm : Dispatcher() {
    /** The home screen's data never arrives (to show the loading skeletons). */
    @Volatile var slowHome = false
    /** Nothing in the lists: searches, finished follow-ups and notifications come back empty. */
    @Volatile var empty = false
    /** Marking a follow-up done fails on the server (to show the error snackbar). */
    @Volatile var failWrites = false

    private fun <T> json(s: KSerializer<T>, v: T) = MockResponse().setResponseCode(200)
        .setHeader("Content-Type", "application/json").setBody(CrmJson.encodeToString(s, v))

    private val ok get() = json(OkResponse.serializer(), OkResponse(true))

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
        val path = url.encodedPath
        val post = request.method == "POST"
        if (slowHome && path in setOf("/api/dashboard", "/api/brief", "/api/leads")) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        if (failWrites && post && path.matches(Regex("/api/tasks/\\d+/complete"))) {
            return MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("""{"error":"This follow-up was already closed by Vikram Joshi."}""")
        }
        if (empty) when {
            path == "/api/leads" && !url.queryParameter("q").isNullOrBlank() ->
                return json(LeadsPage.serializer(), FakeData.leadsPage.copy(leads = emptyList(), total = 0))
            path == "/api/followups" && url.queryParameter("view") == "done" ->
                return json(FollowupsResponse.serializer(), FakeData.followups.copy(tasks = emptyList()))
            path == "/api/notifications" -> return json(NotificationsResponse.serializer(), NotificationsResponse(emptyList(), 0))
        }
        return when {
            path == "/api/meta" -> json(MetaInfo.serializer(), MetaInfo())
            path == "/api/auth/login" -> json(LoginResponse.serializer(), LoginResponse(ok = false, needsCode = true))
            path == "/api/auth/me" -> json(Me.serializer(), FakeData.me)
            path == "/api/followups/summary" -> json(FollowupsSummary.serializer(), FakeData.summary)
            path == "/public/app-info" -> json(AppInfo.serializer(), AppInfo())
            path == "/api/directory" -> json(Directory.serializer(), FakeData.directory)
            path == "/api/dashboard" -> json(Dashboard.serializer(), FakeData.dashboard)
            path == "/api/brief" -> json(Brief.serializer(), FakeData.brief)
            path == "/api/leads" -> json(LeadsPage.serializer(), FakeData.leadsPage)
            path == "/api/leads-live" -> json(LeadsLive.serializer(), LeadsLive(mapOf("101" to listOf(LiveViewer("Vikram Joshi", "calling")))))
            path == "/api/leads/101" -> json(LeadDetail.serializer(), FakeData.leadDetail)
            path.matches(Regex("/api/leads/\\d+/next-action")) -> json(NextAction.serializer(), FakeData.next)
            path.matches(Regex("/api/leads/\\d+/recent-callers")) -> json(RecentCallers.serializer(), FakeData.recentCallers)
            path.matches(Regex("/api/leads/\\d+/presence")) ->
                json(PresenceResponse.serializer(), PresenceResponse(listOf(LiveViewer("Vikram Joshi", "calling"))))
            path.startsWith("/api/dialer/start/") || path.matches(Regex("/api/leads/\\d+/call-anyway")) -> ok
            path == "/api/followups" -> json(FollowupsResponse.serializer(), FakeData.followups)
            path == "/api/dialer/lists" -> json(DialerLists.serializer(), FakeData.dialerLists)
            path == "/api/dialer/next" -> json(DialerNext.serializer(), FakeData.dialerNext)
            path == "/api/notifications" -> json(NotificationsResponse.serializer(), FakeData.notifications)
            path == "/api/ai/voice/config" -> json(VoiceConfig.serializer(), FakeData.voiceConfig)
            post -> ok
            else -> MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"error":"Not found."}""")
        }
    }
}
