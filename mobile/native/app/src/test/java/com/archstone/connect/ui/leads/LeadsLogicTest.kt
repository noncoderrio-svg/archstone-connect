package com.archstone.connect.ui.leads

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Me
import com.archstone.connect.data.Session
import com.archstone.connect.data.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The Leads page rules, checked against the web (Leads.tsx, Filters.tsx, format.ts) and the server (crm.ts, filters.ts). */
class LeadsLogicTest {
    /** Monday 14 Dec 2026, 1:00 pm in Pune. */
    private val now = Instant.parse("2026-12-14T07:30:00Z")

    // ---------- Query ----------

    @Test fun plainListAsksForEnquiriesPageOne() {
        assertEquals(mapOf("kind" to "enquiries", "page" to "1"), LeadFilters().toQuery(1, now))
    }

    @Test fun searchLooksAtEveryLead() {
        val q = LeadFilters(q = "98765").toQuery(2, now)
        assertEquals("all", q["kind"]); assertEquals("98765", q["q"]); assertEquals("2", q["page"])
    }

    @Test fun everyFilterGoesToTheServerUnderItsWebName() {
        val f = LeadFilters(
            stage = "Contacted", source = "Meta Ads", temperature = "Hot", project = "3", owner = "9", label = "NRI", task = "overdue,none",
            action = "Call back", budget = "100-200", budgetMax = "250", configuration = "2 BHK", overdue = "1", sort = "budget_low",
            campaign = "Diwali", adset = "Pune 30-55", ad = "Video 2", disposition = "Busy", unread = "1", waiting = "1", flag = "repeat",
        )
        val q = f.toQuery(1, now)
        listOf("stage" to "Contacted", "source" to "Meta Ads", "temperature" to "Hot", "project" to "3", "owner" to "9", "label" to "NRI",
            "task" to "overdue,none", "action" to "Call back", "budget" to "100-200", "budget_max" to "250", "configuration" to "2 BHK",
            "overdue" to "1", "sort" to "budget_low", "campaign" to "Diwali", "adset" to "Pune 30-55", "ad" to "Video 2",
            "disposition" to "Busy", "unread" to "1", "waiting" to "1", "flag" to "repeat").forEach { (k, v) -> assertEquals(k, v, q[k]) }
    }

    @Test fun listIsDroppedOnTheLeadsPage() {
        assertNull(LeadFilters(list = "4").toQuery(1, now)["list"])
    }

    @Test fun createdPresetsUseIndiasDay() {
        val today = LeadFilters(date = "today").toQuery(1, now)
        assertEquals("2026-12-13T18:30:00.000Z", today["created_from"])
        assertEquals("2026-12-14T18:29:59.999Z", today["created_to"])
        assertNull(today["date"])
        val last7 = LeadFilters.dateBounds("last_7", "", "", now)
        assertEquals("2026-12-07T18:30:00.000Z", last7.first)
        assertEquals("2026-12-14T18:29:59.999Z", last7.second)
        val lastMonth = LeadFilters.dateBounds("last_month", "", "", now)
        assertEquals("2026-10-31T18:30:00.000Z", lastMonth.first)
        assertEquals("2026-11-30T18:29:59.999Z", lastMonth.second)
    }

    @Test fun customRangeCoversBothWholeDays() {
        val b = LeadFilters.dateBounds("custom", "2026-12-01", "2026-12-03", now)
        assertEquals("2026-11-30T18:30:00.000Z", b.first)
        assertEquals("2026-12-03T18:29:59.999Z", b.second)
        assertEquals(null to null, LeadFilters.dateBounds("", "", "", now))
        assertEquals("2026-11-30T18:30:00.000Z" to null, LeadFilters.dateBounds("custom", "2026-12-01", "", now))
    }

    @Test fun choosingACampaignClearsItsAdSetAndAd() {
        val f = LeadFilters(campaign = "A", adset = "B", ad = "C")
        assertEquals(LeadFilters(campaign = "D"), f.with("campaign", "D"))
        assertEquals(LeadFilters(campaign = "A", adset = "E"), f.with("adset", "E"))
    }

    @Test fun clearAllKeepsTheSort() {
        assertEquals(LeadFilters(sort = "newest"), LeadFilters(sort = "newest", source = "Website", owner = "none").cleared())
    }

    @Test fun activeCountIgnoresSortSearchAndDateParts() {
        val f = LeadFilters(q = "ravi", sort = "name", date = "custom", from = "2026-12-01", to = "2026-12-02", source = "Website")
        assertEquals(2, f.activeCount)
        assertEquals(setOf("q", "source", "date", "from", "to"), f.active.map { it.first }.toSet())
    }

    // ---------- Saved views ----------

    @Test fun savedViewRoundTripsLikeUrlSearchParams() {
        val f = LeadFilters(source = "Meta Ads", campaign = "Diwali & Co", adset = "Pune 30+", owner = "none", sort = "name")
        val query = f.savedQuery()
        assertFalse("sort is not part of a view", query.contains("sort="))
        assertTrue(query.contains("source=Meta+Ads"))
        val back = LeadFilters.fromSaved(query)
        assertEquals(f.copy(sort = ""), back)
    }

    @Test fun savedViewFromTheWebIsRead() {
        // What the web stores: new URLSearchParams(active).toString()
        val back = LeadFilters.fromSaved("temperature=Hot&task=overdue%2Ctoday&budget_max=300&date=last_7")
        assertEquals(LeadFilters(temperature = "Hot", task = "overdue,today", budgetMax = "300", date = "last_7"), back)
    }

    @Test fun exportLinkCarriesTheFiltersButNoPage() {
        val q = LeadFilters(source = "Website", stage = "Qualified").exportQuery(now)
        assertTrue(q.contains("source=Website")); assertTrue(q.contains("stage=Qualified")); assertTrue(q.contains("kind=enquiries"))
        assertFalse(q.contains("page="))
    }

    // ---------- Quick filters ----------

    @Test fun quickChipsToggleTheirFilter() {
        var f = LeadFilters()
        f = Quick.Mine.toggle(f, 7); assertEquals("7", f.owner); assertTrue(Quick.Mine.isOn(f, 7))
        f = Quick.Unassigned.toggle(f, 7); assertEquals("none", f.owner); assertFalse(Quick.Mine.isOn(f, 7))
        f = Quick.NewToday.toggle(f, 7); assertEquals("today", f.date)
        f = Quick.NewToday.toggle(f, 7); assertEquals("", f.date)
        f = Quick.Repeat.toggle(f, 7); assertEquals("repeat", f.flag)
        f = Quick.Callers.toggle(f, 7); assertEquals("callers", f.flag)
        f = Quick.Callers.toggle(f, 7); assertEquals("", f.flag)
    }

    @Test fun myLeadsOnlyForLeadRoles() {
        assertTrue(Quick.Mine in Quick.forRole("telecaller"))
        assertFalse(Quick.Mine in Quick.forRole("admin"))
        assertEquals(Quick.entries.size - 1, Quick.forRole("payment_followup").size)
    }

    @Test fun presetsFromHomeBecomeFilters() {
        assertEquals(LeadFilters(overdue = "1"), Quick.fromPreset(Domain.QuickFilter.Overdue, 7))
        assertEquals(LeadFilters(owner = "7"), Quick.fromPreset(Domain.QuickFilter.Mine, 7))
        assertEquals(LeadFilters(flag = "duplicate"), Quick.fromPreset(Domain.QuickFilter.Duplicate, 7))
    }

    // ---------- Import ----------

    @Test fun csvWithQuotesBomAndCrlf() {
        val rows = ImportFile.parseCsv("﻿Name, Phone ,Budget Lakhs\r\n\"Kumar, Ravi\",9820012345,85\r\n\"Say \"\"hi\"\"\",+91 98200,\r\n,,\r\n")
        assertEquals(2, rows.size)
        assertEquals(mapOf("name" to "Kumar, Ravi", "phone" to "9820012345", "budget_lakhs" to "85"), rows[0])
        assertEquals("Say \"hi\"", rows[1]["name"])
        assertEquals("", rows[1]["budget_lakhs"])
    }

    @Test fun csvWithoutTrailingNewline() {
        assertEquals(listOf(mapOf("name" to "A", "phone" to "1")), ImportFile.parseCsv("name,phone\nA,1"))
    }

    @Test fun fileNeedsNameAndPhone() {
        assertEquals(ImportFile.NEEDS_COLUMNS, ImportFile.problem(emptyList()))
        assertEquals(ImportFile.NEEDS_COLUMNS, ImportFile.problem(listOf(mapOf("name" to "A"))))
        assertNull(ImportFile.problem(listOf(mapOf("name" to "A", "phone" to "1"))))
        assertTrue(ImportFile.problem(List(10_001) { mapOf("name" to "A", "phone" to "1") })!!.contains("10000"))
        assertTrue(ImportFile.isXlsx("Leads.XLSX")); assertFalse(ImportFile.isXlsx("leads.csv"))
    }

    @Test fun importResultInPlainWords() {
        val r = CrmJson.decodeFromString(ImportResult.serializer(), """{"created":12,"duplicates":3,"failed":[{"row":5,"reason":"Name and phone are required."}]}""")
        assertEquals("12 added, 3 already existed, 1 failed.", ImportFile.summary(r))
        assertEquals(5, r.failed[0].row)
    }

    // ---------- Bulk ----------

    @Test fun assignOnlyToLeadRolesInTheTeam() {
        val dir = LeadsDirectory(
            users = listOf(DirectoryUser(7, "Asha", "sourcing_manager"), DirectoryUser(9, "Vikram", "telecaller"), DirectoryUser(1, "Owner", "admin"), DirectoryUser(14, "Other", "telecaller")),
            teamIds = listOf(7, 9, 1),
        )
        assertEquals(listOf(7L, 9L), LeadsRules.assignees(dir).map { it.id })
        assertEquals(listOf(7L, 9L, 14L), LeadsRules.assignees(dir.copy(teamIds = null)).map { it.id })
        assertTrue(LeadsRules.assignees(null).isEmpty())
    }

    @Test fun bookedIsNeverABulkStage() {
        assertFalse("Booked" in LeadsRules.bulkStages(Domain.STAGES))
        assertEquals(Domain.STAGES.size - 1, LeadsRules.bulkStages(Domain.STAGES).size)
    }

    @Test fun relabelAddsOnceAndRemoves() {
        assertEquals(listOf("NRI", "Investor"), LeadsRules.relabel(listOf("NRI"), "Investor", add = true))
        assertNull(LeadsRules.relabel(listOf("NRI"), "NRI", add = true))
        assertNull(LeadsRules.relabel(List(12) { "L$it" }, "New", add = true))
        assertEquals(emptyList<String>(), LeadsRules.relabel(listOf("NRI"), "NRI", add = false))
        assertNull(LeadsRules.relabel(listOf("NRI"), "Investor", add = false))
    }

    @Test fun bulkSummaryNamesTheFirstProblem() {
        assertEquals("3 leads moved to Contacted.", LeadsRules.bulkSummary(3, "moved to Contacted", emptyList()))
        assertEquals("1 lead moved to Lost. 1 could not: Ravi: This lead is not assigned to you.",
            LeadsRules.bulkSummary(1, "moved to Lost", listOf("Ravi: This lead is not assigned to you.")))
        assertEquals("Nothing changed.", LeadsRules.bulkSummary(0, "x", emptyList()))
        assertTrue(LeadsRules.reasonOk(" price ")); assertFalse(LeadsRules.reasonOk(" ok "))
    }

    @Test fun stageAndResultTabsShowOnlyWhatHasLeads() {
        val stages = LeadsRules.stageTabs(Domain.STAGES, mapOf("Contacted" to 4, "Lost" to 1), "Qualified")
        assertEquals(listOf("" to 5, "Contacted" to 4, "Qualified" to 0, "Lost" to 1), stages)
        assertEquals(listOf("Busy" to 2), LeadsRules.resultTabs(Domain.DISPOSITIONS, mapOf("Busy" to 2), ""))
    }

    @Test fun distributeMessageLikeTheWeb() {
        assertEquals("4 leads assigned.", LeadsRules.distributeMessage(DistributeResult(4, 0)))
        assertEquals("2 assigned. 3 are still waiting because no telecaller is available.", LeadsRules.distributeMessage(DistributeResult(2, 3)))
    }

    // ---------- Gates ----------

    @Test fun gatesFollowPermissions() {
        fun s(role: String, vararg p: String, features: Map<String, Boolean> = emptyMap()) =
            Session(Me(User(id = 1, role = role, permissions = p.toList()), features = features))
        val manager = LeadsGates.of(s("sourcing_manager", "lead.create", "lead.import", "lead.export", "lead.reassign"))
        assertTrue(manager.canAdd && manager.canImport && manager.canExport && manager.canReassign && manager.canSelect)
        val caller = LeadsGates.of(s("telecaller", "lead.create"))
        assertTrue(caller.canAdd); assertFalse(caller.canImport); assertFalse(caller.canExport); assertFalse(caller.canReassign); assertTrue(caller.canSelect)
        assertFalse(LeadsGates.of(s("payment_followup")).canSelect)
        assertFalse(LeadsGates.of(s("telecaller", features = mapOf("dialer" to false))).dialerOn)
    }

    // ---------- JSON shapes (server/routes/crm.ts) ----------

    @Test fun listPageReadsResultCountsAndActions() {
        val page = CrmJson.decodeFromString(LeadsListPage.serializer(), """
            {"campaign_hidden":4,"several_callers":2,"duplicate_groups":null,"leads":[{"id":5,"name":"Ravi","labels":["NRI"],"do_not_contact":0,"flags":{"enquiries":1,"duplicate_ids":[],"callers":[]},"live":[]}],
             "total":1,"page":1,"pageSize":40,"stage_counts":{"Contacted":1},"result_counts":{"Busy":1},"unassigned":0,"actions":["Call back","Meeting"]}
        """.trimIndent())
        assertEquals(mapOf("Busy" to 1), page.resultCounts)
        assertEquals(listOf("Call back", "Meeting"), page.actions)
        assertEquals(4, page.campaignHidden)
        assertNull(page.duplicateGroups)
        val dir = CrmJson.decodeFromString(LeadsDirectory.serializer(), """{"users":[{"id":1,"name":"A","role":"admin"}],"team_ids":null,"canReassign":true,"customStages":["Hold"],"labels":[]}""")
        assertNull(dir.teamIds); assertTrue(dir.canReassign); assertEquals(listOf("Hold"), dir.customStages)
        val created = CrmJson.decodeFromString(CreateLeadResult.serializer(), """{"id":88,"duplicate":true,"created":false}""")
        assertEquals(88, created.id); assertTrue(created.duplicate)
    }

    @Test fun newLeadBodyMatchesTheServerFields() {
        val json = CrmJson.encodeToString(NewLeadBody.serializer(), NewLeadBody(name = "Ravi", phone = "9820012345", projectId = 2, budgetLakhs = 85.0, waOptIn = true))
        listOf("\"name\":\"Ravi\"", "\"project_id\":2", "\"budget_lakhs\":85.0", "\"wa_opt_in\":true", "\"source\":\"Manual\"").forEach { assertTrue(json, json.contains(it)) }
        val noProject = CrmJson.encodeToString(NewLeadBody.serializer(), NewLeadBody(name = "Ravi", phone = "9820012345"))
        assertFalse(noProject.contains("project_id")); assertFalse(noProject.contains("budget_lakhs"))
        val assign = CrmJson.encodeToString(AssignBody.serializer(), AssignBody(listOf(1, 2), 9))
        assertEquals("""{"lead_ids":[1,2],"owner_id":9}""", assign)
    }
}
