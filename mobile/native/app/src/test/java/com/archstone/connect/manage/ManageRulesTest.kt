package com.archstone.connect.manage

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import com.archstone.connect.ui.account.AccountInfo
import com.archstone.connect.ui.account.AccountRules
import com.archstone.connect.ui.account.AlertTest
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.Goal
import com.archstone.connect.ui.account.Goals
import com.archstone.connect.ui.account.ManageSections
import com.archstone.connect.ui.account.Period
import com.archstone.connect.ui.account.PhoneSend
import com.archstone.connect.ui.approvals.Approval
import com.archstone.connect.ui.approvals.ApprovalFilters
import com.archstone.connect.ui.approvals.ApprovalRules
import com.archstone.connect.ui.approvals.ApprovalsData
import com.archstone.connect.ui.callsdash.Can
import com.archstone.connect.ui.callsdash.CallRules
import com.archstone.connect.ui.callsdash.CallTab
import com.archstone.connect.ui.callsdash.Devices
import com.archstone.connect.ui.callsdash.Overview
import com.archstone.connect.ui.callsdash.RecordingRow
import com.archstone.connect.ui.callsdash.Recordings
import com.archstone.connect.ui.duplicates.DupFilters
import com.archstone.connect.ui.duplicates.DupGroup
import com.archstone.connect.ui.duplicates.DupLead
import com.archstone.connect.ui.duplicates.DupRules
import com.archstone.connect.ui.duplicates.DuplicatesPage
import com.archstone.connect.ui.files.FileRules
import com.archstone.connect.ui.files.MediaItem
import com.archstone.connect.ui.files.MediaList
import com.archstone.connect.ui.files.Storage
import com.archstone.connect.ui.partners.Commission
import com.archstone.connect.ui.partners.Partner
import com.archstone.connect.ui.partners.PartnerFilters
import com.archstone.connect.ui.partners.PartnerRules
import com.archstone.connect.ui.partners.PartnersPage
import com.archstone.connect.ui.performance.Agent
import com.archstone.connect.ui.performance.PerfFilters
import com.archstone.connect.ui.performance.PerfRules
import com.archstone.connect.ui.performance.PerformanceData
import com.archstone.connect.ui.redevelopment.Deal
import com.archstone.connect.ui.redevelopment.DealDetail
import com.archstone.connect.ui.redevelopment.RedevRules
import com.archstone.connect.ui.reports.Management
import com.archstone.connect.ui.reports.Report
import com.archstone.connect.ui.reports.ReportFilters
import com.archstone.connect.ui.reports.ReportRules
import com.archstone.connect.ui.team.TeamRules
import com.archstone.connect.ui.team.TeamUser
import com.archstone.connect.ui.team.UsersData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** The manage screens' rules, ported from the web pages, and their server JSON shapes. */
class ManageRulesTest {
    // 14 Dec 2026, 10:00 in India (04:30 UTC).
    private val now = Instant.parse("2026-12-14T04:30:00Z")

    private fun session(role: String, vararg perms: String, features: Map<String, Boolean> = emptyMap()) =
        Session(Me(User(id = 7, name = "Asha", role = role, permissions = perms.toList()), features = features))

    // ---------- shared ----------

    @Test fun periodBoundsAreIndiaDays() {
        val (from, to) = Period.Today.bounds(now)!!
        assertEquals("2026-12-13T18:30:00.000Z", from)
        assertEquals("2026-12-14T18:29:59.999Z", to)
        val (f30, _) = Period.Last30.bounds(now)!!
        assertEquals("2026-11-14T18:30:00.000Z", f30)
        assertEquals(LocalDate.parse("2026-11-01") to LocalDate.parse("2026-11-30"), Period.LastMonth.days(now))
        assertNull(Period.All.bounds(now))
        // Just after midnight in India is already the next day there.
        assertEquals(LocalDate.parse("2026-12-15"), Period.Today.days(Instant.parse("2026-12-14T19:00:00Z"))!!.first)
    }

    @Test fun indianNumbersAndMoney() {
        assertEquals("1,25,000", Fmt.indian(125000))
        assertEquals("12,34,56,789", Fmt.indian(123456789))
        assertEquals("999", Fmt.indian(999))
        assertEquals("₹1,25,000", Fmt.inr(125000.0))
        assertEquals("—", Fmt.orNone(null, "%"))
        assertEquals("82%", Fmt.orNone(82, "%"))
        assertEquals("1.5 MB", Fmt.size(1572864))
        assertEquals("20 Dec", Fmt.day("2026-12-20"))
    }

    @Test fun menuFollowsWebRules() {
        val tele = session("telecaller", "ai.use")
        val shown = ManageSections.forSession(tele).map { it.route }
        assertTrue("performance" in shown)
        assertTrue("duplicates" in shown && "account" in shown)
        assertFalse("approvals" in shown) // closing roles + admin only
        assertFalse("team" in shown || "reports" in shown || "partners" in shown || "callsdash" in shown)
        val admin = session("admin", "user.manage", "reports.view", "partner.manage", "redevelopment.manage", "calls.monitor", "recording.listen")
        val all = ManageSections.forSession(admin).map { it.route }
        assertTrue(listOf("team", "reports", "partners", "redevelopment", "callsdash", "approvals").all { it in all })
        assertTrue("performance" in all) // the web shows Performance to admin and the lead roles
        // Features off hide the page even with the permission.
        val off = session("admin", "reports.view", features = mapOf("reports" to false, "files" to false))
        assertFalse("reports" in ManageSections.forSession(off).map { it.route })
        assertFalse("files" in ManageSections.forSession(off).map { it.route })
        // A manager without user.manage still gets Team for targets.
        val head = session("site_head", "reports.view")
        assertTrue("team" in ManageSections.forSession(head).map { it.route })
    }

    @Test fun webPathsOpenNativeRoutes() {
        assertEquals("performance?owner=12", ManageSections.routeFor("/performance?owner=12"))
        assertEquals("performance", ManageSections.routeFor("/performance"))
        assertEquals("duplicates?lead=5", ManageSections.routeFor("/leads/duplicates?lead=5"))
        assertEquals("callsdash", ManageSections.routeFor("/calls?tab=phones"))
        assertEquals("approvals", ManageSections.routeFor("/approvals?status=pending"))
        assertEquals("account", ManageSections.routeFor("/account#two-factor"))
        assertNull(ManageSections.routeFor("/settings"))
        assertNull(ManageSections.routeFor(null))
    }

    @Test fun goalsColoursAndText() {
        assertEquals("No target", Goals.badge(null))
        assertEquals("75% met", Goals.badge(75))
        assertEquals("₹12.5 L", Goals.text(Goal(unit = "lakhs"), 12.5))
        assertEquals("40", Goals.text(Goal(), 40.0))
    }

    // ---------- performance ----------

    @Test fun performanceSortAndFigures() {
        val a = Agent(id = 1, name = "A", score = 80, calls = 10, onTimeRate = 90)
        val b = Agent(id = 2, name = "B", score = null, calls = 30, onTimeRate = null, missed = 4)
        val c = Agent(id = 3, name = "C", score = 55, calls = 5, onTimeRate = 60)
        assertEquals(listOf(1L, 3L, 2L), PerfRules.sort(listOf(a, b, c), "score").map { it.id })
        assertEquals(listOf(2L, 1L, 3L), PerfRules.sort(listOf(a, b, c), "calls").map { it.id })
        assertEquals(listOf(1L, 3L, 2L), PerfRules.sort(listOf(a, b, c), "on_time").map { it.id })
        val f = PerfRules.figures(Agent(onTime = 6, late = 2, missed = 2, pending = 1, avgDelayMinutes = 14, connectRate = 40, newLeads = 3))
        assertEquals("6 of 10 finished or missed", f[0].hint)
        assertTrue(f[1].alert)
        assertEquals("On average 14 minutes late", f[2].hint)
        assertEquals("40% connected", f[4].hint)
        assertEquals("82% on time · 1 missed · 9 calls · target 70%", PerfRules.rowLine(Agent(onTimeRate = 82, missed = 1, calls = 9, targetScore = 70)))
        val q = PerfRules.query(PerfFilters(period = Period.Last7, owner = "4", team = "West"), now)
        assertEquals("2026-12-07T18:30:00.000Z", q["created_from"])
        assertEquals("4", q["owner"]); assertEquals("West", q["team"]); assertNull(q["project"])
    }

    @Test fun performanceJson() {
        val d = CrmJson.decodeFromString(PerformanceData.serializer(), """
            {"agents":[{"id":3,"name":"Ravi","role":"telecaller","team":"","set":4,"due":5,"on_time":3,"late":1,"missed":1,"pending":0,"moved":2,
              "on_time_rate":60,"avg_delay_minutes":null,"calls":12,"connected":5,"connect_rate":42,"visits":1,"messages":3,"new_leads":6,"booked":0,
              "response_minutes":18,"score":55,"target_score":null}],
             "totals":{"due":5,"on_time":3,"late":1,"missed":1,"pending":0,"on_time_rate":60},"team_view":true,"grace_minutes":30,"teams":["West"]}""")
        assertEquals(55, d.agents[0].score); assertTrue(d.teamView); assertEquals(30, d.graceMinutes); assertNull(d.agents[0].targetScore)
    }

    // ---------- team ----------

    private fun u(id: Long, role: String, manager: Long? = null, status: String = "active", login: String? = "2026-12-01 10:00:00") =
        TeamUser(id = id, name = "P$id", email = "p$id@x.in", role = role, managerId = manager, status = status, lastLoginAt = login)

    @Test fun teamCountsTreeAndManagers() {
        val list = listOf(u(1, "admin"), u(2, "site_head", 1), u(3, "telecaller", 2), u(4, "telecaller", 3, status = "paused", login = null), u(5, "closing_manager"))
        assertEquals(4, TeamRules.active(list)); assertEquals(1, TeamRules.paused(list))
        assertEquals(1, TeamRules.neverSignedIn(list)); assertEquals(1, TeamRules.noManager(list))
        assertEquals(listOf(3L, 4L), TeamRules.below(list, 2))
        assertEquals(listOf(1L to 0, 2L to 1, 3L to 2, 4L to 3, 5L to 0), TeamRules.tree(list).map { it.first.id to it.second })
        // Moving site head 2's team: nobody inside that team can be the new manager, nor 2 itself.
        assertEquals(listOf(1L, 5L), TeamRules.managers(list, 2, excludeTeamOf = 2).map { it.id })
        assertEquals(listOf(2L), TeamRules.filter(list, "p2", "", "", "").map { it.id })
        assertEquals(listOf(4L), TeamRules.filter(list, "", "paused", "", "").map { it.id })
    }

    @Test fun signInMessageAndWhatsApp() {
        val m = TeamRules.signInMessage("https://crm.example.in", "Ravi Kumar", "ravi@x.in", "Pw-123456789", true)
        assertEquals("Hi Ravi,\nyour Archstone Connect sign-in:\nAddress: https://crm.example.in\nEmail: ravi@x.in\nPassword: Pw-123456789\nYou will be asked to set your own password when you sign in.", m)
        assertTrue(TeamRules.whatsappLink("98200 12345", "Hi there")!!.startsWith("https://wa.me/919820012345?text=Hi%20there"))
        assertNull(TeamRules.whatsappLink("12345", "x"))
    }

    @Test fun usersJson() {
        val d = CrmJson.decodeFromString(UsersData.serializer(), """{"users":[{"id":2,"name":"Neha","email":"n@x.in","phone":"","role":"site_head","status":"active",
            "languages":["en","hi"],"team":"West","last_login_at":null,"created_at":"2026-01-01 00:00:00","manager_id":null,"manager_name":null,"project_ids":[1,3]}]}""")
        assertEquals(listOf(1L, 3L), d.users[0].projectIds); assertNull(d.users[0].lastLoginAt)
    }

    // ---------- approvals ----------

    @Test fun approvalsRules() {
        val mine = Approval(id = 1, requestedBy = 7, status = "pending", createdAt = "2026-12-13 08:00:00")
        val other = Approval(id = 2, requestedBy = 9, status = "pending", type = "discount", projectName = "Harbour", createdAt = "2026-11-01 08:00:00")
        assertFalse(ApprovalRules.canDecide(mine, review = true, meId = 7, role = "site_head"))
        assertTrue(ApprovalRules.canDecide(mine, review = true, meId = 7, role = "admin"))
        assertTrue(ApprovalRules.canDecide(other, review = true, meId = 7, role = "site_head"))
        assertFalse(ApprovalRules.canDecide(other.copy(status = "approved"), true, 7, "admin"))
        assertFalse(ApprovalRules.canDecide(other, review = false, meId = 7, role = "admin"))
        assertEquals(listOf(1L), ApprovalRules.filter(listOf(mine, other), ApprovalFilters(period = Period.Last7), now).map { it.id })
        assertEquals(listOf(2L), ApprovalRules.filter(listOf(mine, other), ApprovalFilters(type = "discount"), now).map { it.id })
        assertEquals("Harbour · Tower B · 1204 · ₹1.2 Cr · 1.5% discount",
            ApprovalRules.detail(Approval(projectName = "Harbour", tower = "B", unitNumber = "1204", amountLakhs = 120.0, discountPercent = 1.5)))
        val d = CrmJson.decodeFromString(ApprovalsData.serializer(), """{"approvals":[{"id":4,"lead_id":9,"type":"booking","unit_id":3,"amount_lakhs":95.5,"discount_percent":0,
            "status":"pending","requested_by":2,"reviewed_by":null,"note":"","created_at":"2026-12-12 10:00:00","lead_name":"Ravi","unit_number":"704","tower":"A","project_name":"Skyline","requested_by_name":"Neha"}]}""")
        assertEquals(95.5, d.approvals[0].amountLakhs!!, 0.0)
    }

    // ---------- duplicates ----------

    @Test fun duplicatesMergeRules() {
        val a = DupLead(id = 1, name = "Ravi")
        val b = DupLead(id = 2, name = "Ravi K", notDuplicateOf = listOf(3))
        val c = DupLead(id = 3, name = "R Kumar", notDuplicateOf = listOf(2))
        val g = DupGroup(leads = listOf(a, b, c))
        assertEquals(listOf(2L, 3L), DupRules.mergeInto(g, a).map { it.id })
        assertEquals(listOf(1L), DupRules.mergeInto(g, b).map { it.id })
        assertEquals(listOf(3L), DupRules.keptApart(g, b).map { it.id })
        assertTrue(DupRules.canKeep(g, b))
        assertFalse(DupRules.canKeep(DupGroup(leads = listOf(a.copy(notDuplicateOf = listOf(2)), b)), a.copy(notDuplicateOf = listOf(2))))
        assertEquals("Keep Ravi and merge 2 other leads into it?", DupRules.mergeTitle(a, DupRules.mergeInto(g, a)))
        assertTrue(DupRules.mergeBody(b, listOf(a), listOf(c)).startsWith("R Kumar was marked as a different customer before, so it is not merged."))
        assertEquals(mapOf("reason" to "email", "page" to "2"), DupRules.query(DupFilters(reason = "email", page = 2)))
        assertEquals(0, DupRules.filterCount(DupFilters(reason = "email", lead = "4", page = 3)))
        val p = CrmJson.decodeFromString(DuplicatesPage.serializer(), """{"groups":[{"key":"email:1-2","kind":"email","kinds":["email"],"reason":"Same email","reasons":["Same email"],"callers":2,
            "leads":[{"id":1,"name":"Ravi","phone":"98200•••345","email":"","stage":"Contacted","source":"Website","created_at":"2026-12-01 10:00:00","last_activity_at":null,
            "project_id":null,"project_name":null,"owner_id":null,"owner_name":null,"enquiries":2,"callers":1,"people":["Neha"],"not_duplicate_of":[]}]}],
            "total_groups":41,"total_leads":90,"several_callers":3,"page":1,"pageSize":20,"phone_masked":true,"sources":["Website"],"can_merge":true}""")
        assertEquals(3, DupRules.lastPage(p)); assertTrue(p.canMerge)
    }

    // ---------- partners ----------

    @Test fun partnersRules() {
        val list = listOf(
            Partner(id = 1, name = "Shah Realty", firm = "Shah", area = "Andheri", leads = 4, bookings = 1, dueLakhs = 2.0, due = true),
            Partner(id = 2, name = "Mehta", status = "paused", leads = 9, managerName = "Kiran"),
        )
        assertEquals(listOf(1L), PartnerRules.filter(list, PartnerFilters(due = true)).map { it.id })
        assertEquals(listOf(2L, 1L), PartnerRules.filter(list, PartnerFilters(sort = "leads")).map { it.id })
        assertEquals(listOf(1L), PartnerRules.filter(list, PartnerFilters(manager = "Not assigned")).map { it.id })
        assertEquals(listOf(1L), PartnerRules.filter(list, PartnerFilters(q = "andheri")).map { it.id })
        assertEquals("Shah · Andheri", PartnerRules.line(list[0]))
        assertEquals("Independent", PartnerRules.line(list[1]))
        assertEquals(3.5, PartnerRules.commissionDue(listOf(Commission(amountLakhs = 1.5), Commission(amountLakhs = 2.0), Commission(status = "paid", amountLakhs = 9.0))), 0.0)
        assertTrue(PartnerRules.canApprove(Commission(status = "pending"), bookingManage = true))
        assertFalse(PartnerRules.canPay(Commission(status = "pending"), admin = true))
        assertTrue(PartnerRules.canPay(Commission(status = "approved"), admin = true))
        assertFalse(PartnerRules.canPay(Commission(status = "approved"), admin = false))
        assertEquals("2026-12-15", PartnerRules.nextChoices(LocalDate.parse("2026-12-14"))[1].value)
        val page = CrmJson.decodeFromString(PartnersPage.serializer(), """{"today":"2026-12-14","partners":[{"id":1,"name":"Shah","firm":"","area":"","phone":"+919820012345","email":"",
            "rera_agent_number":"","commission_percent":2,"status":"active","manager_id":null,"last_contact_at":null,"next_contact_on":null,"created_at":"x","manager_name":null,
            "due":1,"leads":3,"leads_7d":1,"bookings":0,"booking_lakhs":0,"due_lakhs":0,"paid_lakhs":0}],"due_today":[1],"recent_leads":[],"recent_visits":[],"month_bookings":[],
            "counts":{"leads_7d":1,"visits_7d":0},"top_partners":[],"commissions":[],"can_move":true,"managers":[{"id":4,"name":"Kiran"}],"kinds":["Call","WhatsApp","Meeting","Site visit"]}""")
        assertTrue(page.partners[0].due); assertEquals(4L, page.managers[0].id)
    }

    // ---------- redevelopment ----------

    @Test fun redevelopmentStages() {
        assertEquals("Site Survey", RedevRules.next("Identified"))
        assertEquals("Closed", RedevRules.next("Construction"))
        assertNull(RedevRules.next("Closed"))
        assertNull(RedevRules.next("Dropped"))
        assertFalse("Dropped" in RedevRules.stagesShown(listOf(Deal(stage = "Identified"))))
        assertTrue("Dropped" in RedevRules.stagesShown(listOf(Deal(stage = "Dropped"))))
        assertEquals("SRA · Dharavi · 1,20,000 sq ft · 300 tenements", RedevRules.summary(Deal(location = "Dharavi", areaSqft = 120000.0, tenements = 300)))
        val d = CrmJson.decodeFromString(DealDetail.serializer(), """{"deal":{"id":1,"name":"Shanti CHS","scheme":"SRA","location":"","area_sqft":null,"tenements":40,
            "contact_name":"","contact_phone":"","owner_id":2,"stage":"Feasibility","notes":"","created_at":"x","updated_at":"y"},"log":[{"id":5,"deal_id":1,"body":"Stage: A → B","actor":"Neha","created_at":"2026-12-10 10:00:00"}]}""")
        assertEquals(40, d.deal.tenements); assertEquals("Neha", d.log[0].actor)
    }

    // ---------- files ----------

    @Test fun filesRules() {
        val big = MediaItem(kind = "video", size = 20L * 1048576)
        assertTrue(FileRules.sizeWarning(big)!!.startsWith("Over 16 MB"))
        assertNull(FileRules.sizeWarning(MediaItem(kind = "document", size = 90L * 1048576)))
        assertTrue(FileRules.sizeWarning(MediaItem(kind = "image", size = 6L * 1048576))!!.startsWith("Over 5 MB"))
        assertEquals(92, FileRules.storageShare(Storage(used = 92, limit = 100)))
        assertEquals(com.archstone.connect.data.Domain.Tone.Danger, FileRules.storageTone(92))
        assertEquals("skyline brochure v2", FileRules.titleFrom("skyline_brochure-v2.pdf"))
        val list = listOf(MediaItem(id = 1, title = "b plan", size = 5), MediaItem(id = 2, title = "A brochure", size = 9, kind = "image"))
        assertEquals(listOf(2L, 1L), FileRules.filter(list, "", "", "name").map { it.id })
        assertEquals(listOf(2L), FileRules.filter(list, "", "image", "").map { it.id })
        val m = CrmJson.decodeFromString(MediaList.serializer(), """{"media":[{"id":3,"project_id":null,"title":"Brochure","kind":"document","filename":"b.pdf","mime":"application/pdf",
            "size":1200,"token":"abc","created_at":"x","project_name":null,"uploaded_by_name":"Neha","url":"https://crm/public/media/abc/b.pdf","preview":"/public/media/abc/b.pdf"}],
            "storage":{"used":10,"limit":0,"max_file":104857600}}""")
        assertEquals("/public/media/abc/b.pdf", m.media[0].preview); assertEquals(104857600L, m.storage.maxFile)
    }

    // ---------- reports ----------

    @Test fun reportsRules() {
        assertEquals(30, ReportRules.spanDays(Period.Last30, now))
        assertEquals(365, ReportRules.spanDays(Period.All, now))
        assertEquals("12.5%", ReportRules.conversion(8, 1))
        assertEquals("—", ReportRules.conversion(0, 0))
        val q = ReportRules.query(ReportFilters(period = Period.Last7, source = "Meta Ads"), now)
        assertEquals("7", q["days"]); assertEquals("Meta Ads", q["source"])
        assertEquals(mapOf("from" to "2026-12-08", "to" to "2026-12-14", "project" to "2"), ReportRules.managementQuery(ReportFilters(period = Period.Last7, project = "2"), now))
        val r = CrmJson.decodeFromString(Report.serializer(), """{"days":30,"funnel":[{"stage":"Not Contacted","count":4}],"sources":[{"source":"Meta Ads","leads":8,"qualified":3,"visits":2,"booked":1,"spend":null,"cpl":null}],
            "projects":[],"team":[{"id":3,"name":"Ravi","role":"telecaller","leads":5,"calls":20,"connected":9,"visits":1,"booked":0,"avg_response_minutes":12.5}],
            "lost":[{"label":"Budget mismatch","value":2}],"canSeeSpend":false,"collections":{"scheduled":0,"collected":0,"overdue":0},"newLeads":8}""")
        assertEquals(Triple(8, 1, 0.0), ReportRules.totals(r))
        assertEquals("45%", ReportRules.connectRate(r.team[0]))
        val m = CrmJson.decodeFromString(Management.serializer(), """{"period":{"first":"2026-11-15","last":"2026-12-14","days":30},"previous_period":{},"sla_rule":{},
            "current":{"totals":{"new_leads":10,"fresh_leads":7,"unique_contacts":6,"unique_connected":4,"attempts":12,"talk_minutes":30,"sla":{},"sla_percent":80,"visits":null,"bookings":2,"booking_lakhs":180},
            "by_source":[],"by_campaign":[{"key":"Meta Ads|Diwali","source":"Meta Ads","campaign":"Diwali","leads":6,"contacted":5,"visited":null,"booked":1,"hot":2,"sla":{},"sla_percent":75}],"lists":[],"employees":[]},"previous":null}""")
        assertEquals("Diwali", ReportRules.campaignName(m.current.byCampaign[0])); assertNull(m.current.byCampaign[0].visited)
    }

    // ---------- calls ----------

    @Test fun callsRules() {
        assertEquals(listOf(CallTab.Overview, CallTab.Calls, CallTab.Recordings, CallTab.Phones), CallRules.tabs(monitor = true, manage = false))
        assertEquals(listOf(CallTab.Phones), CallRules.tabs(monitor = false, manage = true))
        assertTrue(CallRules.tabs(false, false).isEmpty())
        // Listening needs recording.listen; one not on a lead also needs recording.manage.
        assertTrue(CallRules.canPlay(RecordingRow(parked = false), Can(listen = true)))
        assertFalse(CallRules.canPlay(RecordingRow(parked = true), Can(listen = true)))
        assertTrue(CallRules.canPlay(RecordingRow(parked = true), Can(listen = true, manage = true)))
        assertFalse(CallRules.canPlay(RecordingRow(), Can(listen = false, manage = true)))
        assertEquals("1:05", CallRules.clock(65)); assertEquals("1:02:03", CallRules.clock(3723))
        assertEquals("2h 5m", CallRules.talk(7500)); assertEquals("4m", CallRules.talk(250))
        assertEquals(mapOf("from" to "2026-12-14", "to" to "2026-12-14", "flagged" to "1", "page" to "2", "page_size" to "30"),
            CallRules.recordingsQuery("2026-12-14", "2026-12-14", "", true, 2))
        val o = CrmJson.decodeFromString(Overview.serializer(), """{"range":{},"scope":"all","cards":{"total":12,"incoming":4,"outgoing":7,"missed":1,"rejected":0,"answered":9,"not_answered":2,
            "talk_seconds":3600,"recordings_captured":5,"recordings_uploaded":4,"uploads_pending":1,"uploads_failed":0,"unmatched":2,"ambiguous":0,"employees_no_calls":1,"devices_offline":1,"devices_total":3,"flagged":0},
            "to_call_back":1,"unmatched_listed":2,"ai_temperatures":{"hot":1,"warm":0,"cold":0,"follow_up_required":0,"not_interested":0},"conversions":{"leads_called":6,"leads_visited":1,"leads_booked":0},
            "daily_targets":{"calls":60,"talk_minutes":90},"employees_no_calls":[{"id":5,"name":"Amit"}],"devices_offline":[{"id":2,"name":"Galaxy A15","user_name":"Amit","last_seen_at":null}],
            "by_hour":[{"hour":10,"incoming":1,"outgoing":2,"missed":0}],"storage":{}}""")
        assertEquals(60, o.dailyTargets.calls); assertEquals(1, o.aiTemperatures["hot"])
        val rec = CrmJson.decodeFromString(Recordings.serializer(), """{"rows":[{"ref":"r9","id":9,"parked":false,"play_url":"/api/call-recordings/9/play","lead":{"id":3,"name":"Ravi"},
            "employee":{"id":5,"name":"Amit"},"device":null,"number":"98200•••345","number_masked":true,"recorded_at":"2026-12-14 04:00:00","created_at":"x","duration_seconds":95,"size":120000,
            "mime":"audio/mp4","source":"phone","original_filename":"f","phone_call_id":7,"type":"outgoing","match_status":"matched","flagged":false,"flag_reason":"","flagged_by_name":"","flagged_at":null,
            "ai":null,"simulated":0}],"total":1,"page":1,"page_size":30,"can":{"listen":true,"download":false,"manage":false}}""")
        assertEquals("/api/call-recordings/9/play", rec.rows[0].playUrl); assertFalse(rec.rows[0].simulated)
        val dev = CrmJson.decodeFromString(Devices.serializer(), """{"devices":[{"id":2,"name":"","manufacturer":"samsung","model":"SM-A155","status":"active","user_name":"Amit","user_id":5,
            "uploads":3,"online":true,"charging":0,"battery_percent":55,"health_status":"FULLY SUPPORTED","troubleshooting":[],"uploads_today":2,"permissions":{}}],"storage_bytes":5000,"recordings":3}""")
        assertTrue(dev.devices[0].online); assertEquals(com.archstone.connect.data.Domain.Tone.Ok, CallRules.healthTone(dev.devices[0].healthStatus))
    }

    // ---------- account ----------

    @Test fun accountRules() {
        val a = AccountInfo(twoFactor = true, appPushReady = true, appDevices = 0, googleAvailable = false)
        assertEquals(listOf("Two-factor login" to true, "Phone notifications" to false), AccountRules.steps(a))
        assertEquals(3, AccountRules.steps(a.copy(googleAvailable = true)).size)
        assertTrue(AccountRules.on(emptyMap(), "new_lead"))
        assertFalse(AccountRules.on(mapOf("new_lead" to false), "new_lead"))
        assertFalse(AccountRules.whatsappOn(emptyMap(), "team"))
        assertTrue(AccountRules.validCode("123456")); assertFalse(AccountRules.validCode("12345a"))
        assertEquals("Use at least 10 characters.", AccountRules.passwordProblem("old", "short", "short"))
        assertEquals("The two new passwords are not the same.", AccountRules.passwordProblem("old", "long-enough-1", "long-enough-2"))
        assertNull(AccountRules.passwordProblem("old", "long-enough-1", "long-enough-1"))
        assertEquals("9:00 PM", AccountRules.hour(21)); assertEquals("12:00 AM", AccountRules.hour(0))
        assertTrue(AccountRules.testMessage(AlertTest(PhoneSend(devices = 1, sent = 1), firebaseReady = true)).first.startsWith("Sent to 1"))
        assertTrue(AccountRules.testMessage(AlertTest(PhoneSend(devices = 0), firebaseReady = true)).second)
        val info = CrmJson.decodeFromString(AccountInfo.serializer(), """{"two_factor":false,"admin_rule_blocks":false,"recovery_left":0,"google_available":true,"google_connected":false,
            "google_email":null,"push_key":"k","push_enabled":false,"alert_prefs":{"push":{"new_lead":true},"whatsapp":{"new_lead":false},"spoken":{"enabled":false}},"has_phone":true,
            "app_push_ready":true,"app_devices":1,"quiet":{"now":true,"start":21,"end":8},"spoken_company":{"enabled":false,"allowed":false}}""")
        assertTrue(info.quiet.now); assertEquals(false, info.alertPrefs.whatsapp["new_lead"])
    }
}
