package com.archstone.connect

import com.archstone.connect.alerts.PendingCallNow
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.LeadTask
import com.archstone.connect.data.LeadVisit
import com.archstone.connect.data.Notification
import com.archstone.connect.data.TimelineItem
import com.archstone.connect.push.Links
import com.archstone.connect.ui.followups.TaskKind
import com.archstone.connect.ui.followups.taskKind
import com.archstone.connect.ui.inbox.Attachments
import com.archstone.connect.ui.lead.LeadFacts
import com.archstone.connect.ui.shell.NotifTab
import com.archstone.connect.ui.shell.isToday
import com.archstone.connect.ui.shell.notificationTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The pure rules behind the review fixes (lead facts, notifications tabs, follow-up kinds, links, phone text). */
class ReviewFixesTest {
    private val now = Instant.parse("2026-12-14T06:30:00Z") // 12:00 IST

    @Test fun leadKeyFacts() {
        val d = LeadDetail(
            lead = LeadFull(stage = "Contacted", createdAt = "2026-12-01 05:00:00", lastActivityAt = "2026-12-14 05:30:00"),
            timeline = listOf(
                TimelineItem(1, "call", "Call", createdAt = "2026-12-14 05:30:00"),
                TimelineItem(2, "stage", "Stage changed", createdAt = "2026-12-11 06:00:00"),
                TimelineItem(3, "phone_call", "Call", createdAt = "2026-12-10 06:00:00"),
            ),
            tasks = listOf(
                LeadTask(1, "Meeting", dueAt = "2026-12-16 06:00:00"),
                LeadTask(2, "Call back", dueAt = "2026-12-15 06:00:00"),
                LeadTask(3, "Email", dueAt = "2026-12-13 06:00:00", completedAt = "2026-12-13 07:00:00"),
            ),
            visits = listOf(LeadVisit(1), LeadVisit(2)),
        )
        assertEquals("Call back", LeadFacts.nextTask(d.tasks)!!.type)
        assertEquals(3L, LeadFacts.daysInStage(d, now))
        assertEquals("3 days", LeadFacts.inStageLabel(3))
        assertEquals("Today", LeadFacts.inStageLabel(0))
        assertEquals("1 day", LeadFacts.inStageLabel(1))
        assertEquals("—", LeadFacts.inStageLabel(null))
        assertEquals(2, LeadFacts.callCount(d))
        assertEquals(Instant.parse("2026-12-14T05:30:00Z"), LeadFacts.lastActivity(d))
        // No stage change on the timeline: days since the lead came in.
        assertEquals(13L, LeadFacts.daysInStage(d.copy(timeline = emptyList()), now))
    }

    @Test fun stageStepper() {
        assertEquals(7, LeadFacts.BOARD_STAGES.size)
        assertEquals(1, LeadFacts.stageIndex("Contacted"))
        assertEquals(-1, LeadFacts.stageIndex("Lost"))
        assertTrue(LeadFacts.BOARD_STAGES.all { it in Domain.STAGES })
        assertFalse("Booked goes through the booking flow", LeadFacts.canPick("Booked", "Working Deal"))
        assertFalse(LeadFacts.canPick("Contacted", "Contacted"))
        assertTrue(LeadFacts.canPick("Qualified", "Contacted"))
    }

    @Test fun notificationTabsAndDays() {
        fun n(title: String, link: String? = null, kind: String? = null) = Notification(1, title, link = link, kind = kind)
        assertEquals(NotifTab.Leads, notificationTab(n("New lead assigned", "/leads/4", "new_lead")))
        assertEquals(NotifTab.FollowUps, notificationTab(n("Follow-up overdue: Call", "/leads/4?task=2", "overdue")))
        assertEquals(NotifTab.FollowUps, notificationTab(n("Team follow-up overdue", "/followups?owner=3", "team")))
        assertEquals(NotifTab.Messages, notificationTab(n("New WhatsApp message", "/inbox/4")))
        assertEquals(NotifTab.All, notificationTab(n("Backup finished", "/settings")))
        assertTrue(isToday("2026-12-14 00:30:00", now))   // 06:00 IST today
        assertFalse(isToday("2026-12-13 18:00:00", now))  // 23:30 IST yesterday
        assertTrue(isToday("2026-12-13 18:40:00", now))   // 00:10 IST today
        assertFalse(isToday(null, now))
    }

    @Test fun followUpKindsAreIconsNotInitials() {
        assertEquals(TaskKind.CallBack, taskKind("Call back"))
        assertEquals(TaskKind.WhatsApp, taskKind("Send WhatsApp"))
        assertEquals(TaskKind.Meeting, taskKind("Meeting"))
        assertEquals(TaskKind.CostSheet, taskKind("Send cost sheet"))
        assertEquals(TaskKind.Email, taskKind("Email"))
        assertEquals(TaskKind.Other, taskKind("Something else"))
    }

    @Test fun phoneNumbersReadAsPeopleWriteThem() {
        assertEquals("+91 98200 12345", Domain.prettyPhone("+919820012345"))
        assertEquals("+91 98200 12345", Domain.prettyPhone("919820012345"))
        assertEquals("98200 12345", Domain.prettyPhone("9820012345"))
        assertEquals("+91 98•••••345", Domain.prettyPhone("+91 98•••••345"))
        assertEquals("+44 20 7946 0958", Domain.prettyPhone("+44 20 7946 0958"))
        assertEquals("", Domain.prettyPhone(null))
    }

    @Test fun outsideLinksMayNavigateButNeverStartACall() {
        assertEquals("/leads/42", Links.withoutActions("/leads/42?open=call"))
        assertEquals("/leads/42?x=1#t", Links.withoutActions("/leads/42?open=call&x=1#t"))
        assertEquals("/leads/42?task=7", Links.withoutActions("/leads/42?OPEN=followup&task=7"))
        assertEquals("/leads/42", Links.withoutActions("/leads/42"))
        assertNull(Links.withoutActions(null))
    }

    @Test fun callNowIsHandedOverOnceAndExpires() {
        PendingCallNow.set(42, now = 1_000)
        assertEquals(42L, PendingCallNow.take(now = 2_000))
        assertEquals("taken once", 0L, PendingCallNow.take(now = 2_000))
        PendingCallNow.set(43, now = 1_000)
        assertEquals("stale", 0L, PendingCallNow.take(now = 1_000 + PendingCallNow.TTL_MS + 1))
        assertEquals(0L, PendingCallNow.take(now = 5_000))
    }

    @Test fun attachmentsAreNamedFromTheMessageOnly() {
        assertEquals("Photo-12.jpg", Attachments.fileName(12, "image", "image/jpeg"))
        assertEquals("Attachment-5.pdf", Attachments.fileName(5, "document", "application/pdf"))
        assertEquals("Audio-9.ogg", Attachments.fileName(9, "audio", "audio/ogg"))
        assertEquals("Attachment-1.bin", Attachments.fileName(1, null, Attachments.mimeFor(null)))
    }
}
