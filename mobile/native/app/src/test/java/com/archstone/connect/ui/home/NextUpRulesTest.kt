package com.archstone.connect.ui.home

import com.archstone.connect.data.DashboardTask
import com.archstone.connect.data.DashboardVisit
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.QueueLead
import com.archstone.connect.ui.shell.HomeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** What Home's "Next up" card puts first, for each kind of person. */
class NextUpRulesTest {
    private val now = Instant.parse("2026-12-14T06:00:00Z")
    private fun at(minutes: Long) = now.plusSeconds(minutes * 60).toString()
    private fun task(id: Long, minutes: Long, type: String = "Call back") = DashboardTask(id, leadId = 100 + id, type = type, dueAt = at(minutes), leadName = "Priya Nair")
    private fun visit(id: Long, minutes: Long, status: String? = "scheduled") = DashboardVisit(id, leadId = 200 + id, scheduledAt = at(minutes), status = status, leadName = "Rohan Mehta")

    private val queue = listOf(QueueLead(301, "Sneha Kulkarni", "Meta Ads", "Not Contacted", "Hot"))
    private val hot = listOf(LeadSummary(401, "Blocked Person", doNotContact = true), LeadSummary(402, "Imran Shaikh", temperature = "Hot", score = 90))

    private fun pick(
        kind: HomeKind, tasks: List<DashboardTask> = emptyList(), queue: List<QueueLead> = emptyList(),
        visits: List<DashboardVisit> = emptyList(), hot: List<LeadSummary> = emptyList(), approvals: Int = 0,
    ) = NextUpRules.pick(kind, tasks, queue, visits, hot, approvals, now)

    @Test fun theMostLateFollowUpBeatsNewLeads() {
        val n = pick(HomeKind.MyDay, listOf(task(1, -10), task(2, -90)), queue, hot = hot)
        assertEquals(NextUp.Kind.Task, n.kind)
        assertEquals(2L, n.taskId)
        assertTrue(n.late)
        assertTrue("Overdue" in n.why)
    }

    @Test fun aFollowUpLaterTodayWaitsForTheQueue() {
        assertEquals(NextUp.Kind.Task, pick(HomeKind.MyDay, listOf(task(1, 20)), queue).kind)
        val n = pick(HomeKind.MyDay, listOf(task(1, 120)), queue)
        assertEquals(NextUp.Kind.NewLead, n.kind)
        assertEquals(301L, n.leadId)
    }

    @Test fun managersSeeApprovalsAfterTheirOwnLateWork() {
        assertEquals(NextUp.Kind.Task, pick(HomeKind.Manager, listOf(task(1, -5)), queue, approvals = 3).kind)
        val n = pick(HomeKind.Manager, listOf(task(1, 5)), queue, approvals = 3)
        assertEquals("3 approvals", n.title)
        // Never for people who can't approve.
        assertEquals(NextUp.Kind.NewLead, pick(HomeKind.MyDay, queue = queue, approvals = 3).kind)
    }

    @Test fun aVisitAboutToStartComesFirstForClosingRolesOnly() {
        assertEquals(NextUp.Kind.Visit, pick(HomeKind.Site, listOf(task(1, -30)), queue, listOf(visit(1, 60))).kind)
        assertEquals(NextUp.Kind.Task, pick(HomeKind.MyDay, listOf(task(1, -30)), queue, listOf(visit(1, 60))).kind)
        assertEquals(NextUp.Kind.Task, pick(HomeKind.Site, listOf(task(1, -30)), queue, listOf(visit(1, 60, "cancelled"))).kind)
    }

    @Test fun hotLeadsSkipDoNotContactAndATeamsList() {
        assertEquals(402L, pick(HomeKind.MyDay, hot = hot).leadId)
        assertEquals(NextUp.Kind.Clear, pick(HomeKind.Manager, hot = hot).kind)
    }

    @Test fun thePaymentsRoleNeverGetsACall() {
        assertEquals(NextUp.Kind.Payments, pick(HomeKind.Payments, listOf(task(1, -5)), queue, hot = hot).kind)
    }

    @Test fun onlyCallFollowUpsCallFirst() {
        assertTrue(pick(HomeKind.MyDay, listOf(task(1, -5))).isCall)
        assertFalse(pick(HomeKind.MyDay, listOf(task(1, -5, "Send cost sheet"))).isCall)
        assertEquals("Call Priya", NextUpRules.callLabel("Priya Nair"))
        assertEquals("Call now", NextUpRules.callLabel(""))
    }
}
