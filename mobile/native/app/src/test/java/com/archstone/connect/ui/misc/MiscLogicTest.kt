package com.archstone.connect.ui.misc

import com.archstone.connect.data.CardView
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.Domain
import com.archstone.connect.ui.account.AccountInfo
import com.archstone.connect.ui.account.TwoFactorRules
import com.archstone.connect.ui.account.TwoFactorStart
import com.archstone.connect.ui.assistant.PastChat
import com.archstone.connect.ui.assistant.PastChatRules
import com.archstone.connect.ui.assistant.PastLine
import com.archstone.connect.ui.followups.FilterSection
import com.archstone.connect.ui.followups.FilterSheets
import com.archstone.connect.ui.followups.FollowProject
import com.archstone.connect.ui.followups.FollowUi
import com.archstone.connect.ui.followups.FollowUpRules
import com.archstone.connect.ui.followups.FollowUpRules.Due
import com.archstone.connect.ui.followups.FollowView
import com.archstone.connect.ui.home.HomeRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** Follow-ups filters and bulk rules, Past chats restore, two-factor steps and Home's Ask AI gate. */
class MiscLogicTest {
    /** 13:00 India time on Mon 14 Dec 2026. */
    private val now: Instant = Instant.parse("2026-12-14T07:30:00Z")

    // ---------- Follow-ups: Due bounds (web Filters.tsx dateBounds) ----------

    @Test fun dueBoundsAreIndiaDays() {
        // India midnight of 14 Dec is 13 Dec 18:30 UTC.
        assertEquals("2026-12-13T18:30:00.000Z" to "2026-12-14T18:29:59.999Z", FollowUpRules.dueBounds(Due.Today, null, null, now))
        assertEquals("2026-12-14T18:30:00.000Z" to "2026-12-15T18:29:59.999Z", FollowUpRules.dueBounds(Due.Tomorrow, null, null, now))
        assertEquals("2026-12-12T18:30:00.000Z" to "2026-12-13T18:29:59.999Z", FollowUpRules.dueBounds(Due.Yesterday, null, null, now))
        assertEquals("2026-12-13T18:30:00.000Z" to "2026-12-20T18:29:59.999Z", FollowUpRules.dueBounds(Due.Next7, null, null, now))
        assertEquals("2026-12-07T18:30:00.000Z" to "2026-12-14T18:29:59.999Z", FollowUpRules.dueBounds(Due.Last7, null, null, now))
        assertEquals("2026-11-30T18:30:00.000Z" to "2026-12-31T18:29:59.999Z", FollowUpRules.dueBounds(Due.ThisMonth, null, null, now))
        assertEquals("2026-10-31T18:30:00.000Z" to "2026-11-30T18:29:59.999Z", FollowUpRules.dueBounds(Due.LastMonth, null, null, now))
        assertEquals(null to null, FollowUpRules.dueBounds(Due.All, null, null, now))
    }

    @Test fun dueBoundsLateEveningStillToday() {
        // 23:50 India time is still "today" there, though it is a different hour in UTC.
        val late = Instant.parse("2026-12-14T18:20:00Z")
        assertEquals("2026-12-13T18:30:00.000Z", FollowUpRules.dueBounds(Due.Today, null, null, late).first)
    }

    @Test fun customRangeIsInclusive() {
        val (a, b) = FollowUpRules.dueBounds(Due.Custom, LocalDate.of(2026, 12, 16), LocalDate.of(2026, 12, 20), now)
        assertEquals("2026-12-15T18:30:00.000Z", a)
        assertEquals("2026-12-20T18:29:59.999Z", b)
        assertEquals(null to "2026-12-20T18:29:59.999Z", FollowUpRules.dueBounds(Due.Custom, null, LocalDate.of(2026, 12, 20), now))
    }

    @Test fun queryCarriesEveryFilterLikeTheWeb() {
        val f = FollowUpRules.Filters(q = "  ravi ", owner = 7, project = 2, type = "Call back", due = Due.Tomorrow)
        val q = FollowUpRules.query(FollowView.Upcoming, f, now)
        assertEquals("upcoming", q["view"])
        assertEquals("ravi", q["q"])
        assertEquals("7", q["owner"])
        assertEquals("2", q["project"])
        assertEquals("Call back", q["type"])
        assertEquals("2026-12-14T18:30:00.000Z", q["due_from"])
        assertEquals("2026-12-15T18:29:59.999Z", q["due_to"])
        assertEquals(mapOf("view" to "overdue"), FollowUpRules.query(FollowView.Overdue, FollowUpRules.Filters(), now))
    }

    @Test fun activeCountCountsPillsNotSearch() {
        assertEquals(0, FollowUpRules.Filters(q = "x").activeCount)
        assertTrue(FollowUpRules.Filters(q = "x").any)
        assertEquals(3, FollowUpRules.Filters(owner = 1, type = "Email", due = Due.Today).activeCount)
        assertFalse(FollowUpRules.Filters().any)
    }

    @Test fun dueChipText() {
        assertEquals("Next 7 days", FollowUpRules.dueText(FollowUpRules.Filters(due = Due.Next7)))
        assertEquals("16 Dec to 20 Dec", FollowUpRules.dueText(FollowUpRules.Filters(due = Due.Custom, from = LocalDate.of(2026, 12, 16), to = LocalDate.of(2026, 12, 20))))
        assertEquals("… to 20 Dec", FollowUpRules.dueText(FollowUpRules.Filters(due = Due.Custom, to = LocalDate.of(2026, 12, 20))))
        // The sheet lists future choices first, as the web does.
        assertEquals(listOf(Due.All, Due.Tomorrow, Due.Next7, Due.Today), Due.CHOICES.take(4))
    }

    @Test fun assignedToListsOnlyLeadRoles() {
        val users = listOf(DirectoryUser(1, "Owner", "admin"), DirectoryUser(2, "Vikram", "telecaller"), DirectoryUser(3, "Pay", "payment_followup"), DirectoryUser(4, "Asha", "sourcing_manager"))
        assertEquals(listOf(2L, 4L), FollowUpRules.ownerChoices(users).map { it.id })
        assertEquals(listOf(FilterSection.Due, FilterSection.Action, FilterSection.Project), FilterSheets.sections(manager = false))
        assertTrue(FilterSection.Owner in FilterSheets.sections(manager = true))
    }

    @Test fun dayPartsByIndiaClock() {
        assertEquals(FollowUpRules.DayPart.Morning, FollowUpRules.dayPart("2026-12-14 05:00:00")) // 10:30 IST
        assertEquals(FollowUpRules.DayPart.Afternoon, FollowUpRules.dayPart("2026-12-14 06:30:00")) // 12:00 IST
        assertEquals(FollowUpRules.DayPart.Evening, FollowUpRules.dayPart("2026-12-14 11:30:00")) // 17:00 IST
        val groups = FollowUpRules.byDayPart(listOf("2026-12-14 11:30:00", "2026-12-14 05:00:00", "2026-12-14 12:00:00")) { it }
        assertEquals(listOf(FollowUpRules.DayPart.Morning, FollowUpRules.DayPart.Evening), groups.map { it.first })
        assertEquals(2, groups.last().second.size)
    }

    @Test fun tomorrowTenIsIndiaTime() {
        assertEquals("2026-12-15 04:30:00", CrmTime.toDb(FollowUpRules.tomorrowMorning(now)))
        // Just after midnight IST it is already the next day there.
        assertEquals("2026-12-16 04:30:00", CrmTime.toDb(FollowUpRules.tomorrowMorning(Instant.parse("2026-12-14T18:40:00Z"))))
        val choices = FollowUpRules.snoozeChoices(now)
        assertEquals(listOf("30 minutes", "1 hour", "3 hours", "Tomorrow 10 am"), choices.map { it.label })
        assertEquals(listOf(30, 60, 180, null), choices.map { it.minutes })
    }

    @Test fun pastTimeAndDueTone() {
        assertTrue(FollowUpRules.pastTime(now.minus(Duration.ofMinutes(5)), now))
        assertFalse(FollowUpRules.pastTime(now.minusSeconds(30), now))
        assertFalse(FollowUpRules.pastTime(null, now))
        assertEquals(Domain.Tone.Danger, FollowUpRules.dueTone(now.minusSeconds(60), now))
        assertEquals(Domain.Tone.Warn, FollowUpRules.dueTone(now.plus(Duration.ofMinutes(60)), now))
        assertEquals(Domain.Tone.Slate, FollowUpRules.dueTone(now.plus(Duration.ofMinutes(61)), now))
    }

    @Test fun selectionAndTexts() {
        assertEquals(setOf(1L, 2L), FollowUpRules.toggle(setOf(1L), 2L))
        assertEquals(setOf(1L), FollowUpRules.toggle(setOf(1L, 2L), 2L))
        assertEquals(setOf(2L), FollowUpRules.chosen(setOf(1L, 2L), listOf(2L, 3L)))
        assertEquals("Follow-up completed", FollowUpRules.doneText(1))
        assertEquals("3 follow-ups completed", FollowUpRules.doneText(3))
        assertEquals("2 follow-ups moved to tomorrow", FollowUpRules.movedTomorrowText(2))
        assertEquals("1 follow-up moved to tomorrow", FollowUpRules.movedTomorrowText(1))
        assertEquals("Showing 1 follow-up", FollowUpRules.shownText(1))
    }

    @Test fun chipValuesAndClearing() {
        val ui = FollowUi(
            filters = FollowUpRules.Filters(project = 2, owner = 9, type = "Meeting", due = Due.Today),
            projects = listOf(FollowProject(2, "Archstone Greens")), owners = listOf(DirectoryUser(9, "Vikram Joshi", "telecaller")),
        )
        assertEquals("Archstone Greens", FilterSheets.valueText(FilterSection.Project, ui))
        assertEquals("Vikram Joshi", FilterSheets.valueText(FilterSection.Owner, ui))
        assertEquals("Meeting", FilterSheets.valueText(FilterSection.Action, ui))
        assertEquals("Today", FilterSheets.valueText(FilterSection.Due, ui))
        assertNull(FilterSheets.valueText(FilterSection.Due, FollowUi()))
        assertEquals(Due.All, FilterSheets.cleared(ui.filters, FilterSection.Due).due)
        assertNull(FilterSheets.cleared(ui.filters, FilterSection.Owner).owner)
        assertEquals("Pick a From or To date.", FilterSheets.rangeProblem(null, null))
        assertEquals("From must be on or before To.", FilterSheets.rangeProblem(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 16)))
        assertNull(FilterSheets.rangeProblem(LocalDate.of(2026, 12, 16), null))
        assertEquals(listOf("Wakad"), FilterSheets.matching(listOf("Wakad", "Baner"), "wak") { it })
    }

    @Test fun visibleHidesDonesWaitingForUndo() {
        val t = { id: Long -> com.archstone.connect.data.FollowupTask(id = id, type = "Call back") }
        val ui = FollowUi(tasks = listOf(t(1), t(2), t(3)), leaving = setOf(2), picked = setOf(1, 2), view = FollowView.Today)
        assertEquals(listOf(1L, 3L), ui.visible.map { it.id })
        assertEquals(setOf(1L), ui.chosen)
        assertTrue(ui.selecting)
        assertFalse(ui.copy(view = FollowView.Done).selecting)
    }

    // ---------- Past chats (web Assistant withCards) ----------

    private fun card(id: Long, status: String = "pending", outcome: String = "") = CardView(id = id, key = "k$id", label = "Change $id", status = status, outcome = outcome)

    @Test fun cardsGoBackUnderTheirAnswer() {
        val lines = listOf(
            PastLine("user", "Move Ravi to Site visit"),
            PastLine("assistant", "I've prepared this.", actionId = 5),
            PastLine("assistant", "Done: Ravi moved."),
            PastLine("user", "thanks"),
        )
        val out = PastChatRules.withCards(lines, listOf(card(5, "done", "Done: Ravi moved.")))
        // The outcome line is not repeated: the card shows it.
        assertEquals(listOf("Move Ravi to Site visit", "I've prepared this.", "thanks"), out.map { it.text })
        assertEquals(5L, out[1].card?.id)
        assertTrue(out[0].mine)
    }

    @Test fun olderAnswersMatchByPreparedLineThenLeftoversAtTheEnd() {
        val lines = listOf(
            PastLine("user", "a"), PastLine("assistant", "I've prepared this. Check it."),
            PastLine("user", "b"), PastLine("assistant", "Something else"),
        )
        val out = PastChatRules.withCards(lines, listOf(card(9), card(3)))
        // Lowest id first under the first prepared line; the other card comes last on its own.
        assertEquals(3L, out[1].card?.id)
        assertEquals(9L, out.last().card?.id)
        assertEquals("", out.last().text)
        assertEquals(5, out.size)
    }

    @Test fun sameCardOfferedTwiceShowsUnderNewestAnswer() {
        val lines = listOf(PastLine("assistant", "I've prepared this.", actionId = 4), PastLine("assistant", "I've prepared this.", actionId = 4))
        val out = PastChatRules.withCards(lines, listOf(card(4)))
        assertNull(out[0].card)
        assertEquals(4L, out[1].card?.id)
    }

    @Test fun linesWithoutTextAreDropped() {
        val out = PastChatRules.withCards(listOf(PastLine("assistant", null), PastLine("tool", "x"), PastLine("user", "hi")), emptyList())
        assertEquals(listOf("hi"), out.map { it.text })
    }

    @Test fun pastChatsGroupByIndiaDay() {
        val chats = listOf(
            PastChat(1, "Today's leads", updatedAt = "2026-12-14 06:00:00"),
            PastChat(2, "", updatedAt = "2026-12-13 10:00:00"),
            PastChat(3, "Visits", updatedAt = "2026-12-10 10:00:00"),
            PastChat(4, "Old", updatedAt = "2026-11-01 10:00:00"),
            // 13 Dec 19:00 UTC is already 14 Dec in India.
            PastChat(5, "Late", updatedAt = "2026-12-13 19:00:00"),
        )
        val g = PastChatRules.group(chats, now)
        assertEquals(listOf("Today", "Yesterday", "Earlier this week", "Older"), g.map { it.first })
        assertEquals(listOf(1L, 5L), g[0].second.map { it.id })
        assertEquals("Chat", PastChatRules.title(chats[1]))
        assertEquals(listOf(3L), PastChatRules.matching(chats, "visit").map { it.id })
    }

    // ---------- Two-factor ----------

    @Test fun otpauthLinkMatchesTheServer() {
        assertEquals(
            "otpauth://totp/Archstone%20Connect%3Aasha%40archstone.in?secret=JBSWY3DP&issuer=Archstone%20Connect",
            TwoFactorRules.otpauthUri("asha@archstone.in", "JBSWY3DP"),
        )
        assertEquals("JBSW Y3DP EHPK", TwoFactorRules.groupedKey("JBSWY3DPEHPK"))
        assertEquals("123456", TwoFactorRules.cleanCode("12 34-5678"))
    }

    @Test fun twoFactorSteps() {
        val off = AccountInfo(twoFactor = false)
        assertEquals(TwoFactorRules.Step.Loading, TwoFactorRules.step(null, null, emptyList(), loading = true))
        assertEquals(TwoFactorRules.Step.Off, TwoFactorRules.step(off, null, emptyList(), loading = false))
        assertEquals(TwoFactorRules.Step.Scan, TwoFactorRules.step(off, TwoFactorStart("S", "data:"), emptyList(), loading = false))
        assertEquals(TwoFactorRules.Step.Recovery, TwoFactorRules.step(off.copy(twoFactor = true), null, listOf("a"), loading = false))
        assertEquals(TwoFactorRules.Step.On, TwoFactorRules.step(off.copy(twoFactor = true), null, emptyList(), loading = false))
        // A forced admin whose account could not load still gets the set-up button.
        assertEquals(TwoFactorRules.Step.Off, TwoFactorRules.step(null, null, emptyList(), loading = false))
    }

    // ---------- Home ----------

    @Test fun askAiNeedsAiOnAndPermission() {
        assertTrue(HomeRules.askAiShown(aiEnabled = true, canUseAi = true))
        assertFalse(HomeRules.askAiShown(aiEnabled = false, canUseAi = true))
        assertFalse(HomeRules.askAiShown(aiEnabled = true, canUseAi = false))
    }
}
