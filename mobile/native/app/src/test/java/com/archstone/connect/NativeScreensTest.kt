package com.archstone.connect

import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CallCheck
import com.archstone.connect.data.Caller
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.DialerNext
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.QuickFilter
import com.archstone.connect.data.FollowupsResponse
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.LeadFlags
import com.archstone.connect.data.LeadsLive
import com.archstone.connect.data.LiveEvents
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.data.RecentCallers
import com.archstone.connect.data.profileFields
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class NativeScreensTest {
    private val ist = ZoneId.of("Asia/Kolkata")

    // ---- Call check (web useCallCheck) ----

    @Test fun callCheckWithoutWarningPlacesAndLeavesNoNote() = runBlocking {
        val log = mutableListOf<String>()
        val out = CallCheck(
            fetchWarning = { log += "check"; null },
            confirm = { log += "ask"; true },
            place = { log += "place" },
            reportAnyway = { log += "anyway" },
        ).run()
        assertEquals(CallCheck.Outcome.Placed, out)
        assertEquals(listOf("check", "place"), log)
    }

    @Test fun callCheckWarningAskedThenNoteOnlyAfterPlaced() = runBlocking {
        val log = mutableListOf<String>()
        val out = CallCheck(
            fetchWarning = { "Asha called this lead 5 minutes ago." },
            confirm = { w -> log += "ask:$w"; true },
            place = { log += "place" },
            reportAnyway = { log += "anyway" },
        ).run()
        assertEquals(CallCheck.Outcome.Placed, out)
        assertEquals(listOf("ask:Asha called this lead 5 minutes ago.", "place", "anyway"), log)
    }

    @Test fun callCheckCancelStopsBeforePlacing() = runBlocking {
        val log = mutableListOf<String>()
        val out = CallCheck({ "Busy lead" }, { false }, { log += "place" }, { log += "anyway" }).run()
        assertEquals(CallCheck.Outcome.Cancelled, out)
        assertTrue(log.isEmpty())
    }

    @Test fun failedCheckNeverBlocksAndFailedPlaceLeavesNoNote() = runBlocking {
        val log = mutableListOf<String>()
        val placed = CallCheck({ throw ApiError(0, "offline") }, { log += "ask"; true }, { log += "place" }, { log += "anyway" }).run()
        assertEquals(CallCheck.Outcome.Placed, placed)
        assertEquals(listOf("place"), log)

        log.clear()
        val failed = CallCheck({ "warn" }, { true }, { throw ApiError(409, "Save the result of your call with Ravi first.") }, { log += "anyway" }).run()
        assertEquals(CallCheck.Outcome.Failed("Save the result of your call with Ravi first."), failed)
        assertTrue("no 'called despite warning' note when the call did not start", log.isEmpty())
    }

    @Test fun secondTapWhileCheckingIsIgnored() = runBlocking {
        val gate = CompletableDeferred<Boolean>()
        val check = CallCheck({ "warn" }, { gate.await() }, {}, {})
        val first = async { check.run() }
        yield()
        assertTrue(check.busy)
        assertEquals(CallCheck.Outcome.Busy, check.run())
        gate.complete(true)
        assertEquals(CallCheck.Outcome.Placed, first.await())
        assertFalse(check.busy)
    }

    // ---- Tags and live (LeadFlags.tsx) ----

    @Test fun flagTagsMatchTheWeb() {
        val two = listOf(Caller(1, "Asha", isOwner = true, calledAt = "2026-12-12 10:00:00"), Caller(2, "Ravi", isOwner = false, calledAt = "2026-12-12 11:00:00"))
        val tags = Domain.flagTags(LeadFlags(enquiries = 3, duplicateIds = listOf(9), callers = two))
        assertEquals(listOf("Enquired 3×", "Possible duplicate", "Called by 2 people"), tags.map { it.text })
        assertEquals(Domain.Tone.Danger, tags.last().tone) // someone other than the owner
        val commented = two.map { it.copy(isOwner = true) }.mapIndexed { i, c -> if (i == 1) c.copy(calledAt = null, commentedAt = "x") else c }
        assertEquals("2 people working this lead", Domain.teamTag(LeadFlags(callers = commented))!!.text)
        assertEquals(Domain.Tone.Slate, Domain.teamTag(LeadFlags(callers = commented))!!.tone)
        assertNull(Domain.teamTag(LeadFlags(callers = two.take(1))))
        assertTrue(Domain.flagTags(LeadFlags(enquiries = 1)).isEmpty())
    }

    @Test fun liveTexts() {
        assertNull(Domain.liveText(emptyList()))
        assertEquals("Asha on a call +1", Domain.liveText(listOf(LiveViewer("Asha", "calling"), LiveViewer("Ravi", "viewing"))))
        assertEquals("Ravi has it open", Domain.liveText(listOf(LiveViewer("Ravi", "viewing"))))
        assertEquals("Asha is on a call with this lead now", Domain.liveLine(LiveViewer("Asha", "calling")))
    }

    // ---- Leads query (web Leads.tsx) ----

    @Test fun leadsQueryFilters() {
        val now = Instant.parse("2026-12-13T05:00:00Z") // 10:30 in India
        val base = Domain.leadsQuery("", null, null, 1, 7, now)
        assertEquals(mapOf("kind" to "enquiries", "page" to "1"), base)
        val search = Domain.leadsQuery("  98765 ", "Contacted", QuickFilter.Hot, 2, 7, now, Domain.Sort.Newest)
        assertEquals("all", search["kind"])
        assertEquals("98765", search["q"])
        assertEquals("Contacted", search["stage"])
        assertEquals("Hot", search["temperature"])
        assertEquals("newest", search["sort"])
        assertEquals("2", search["page"])
        assertEquals("repeat", Domain.leadsQuery("", null, QuickFilter.Repeat, 1, 7, now)["flag"])
        assertEquals("duplicate", Domain.leadsQuery("", null, QuickFilter.Duplicate, 1, 7, now)["flag"])
        assertEquals("callers", Domain.leadsQuery("", null, QuickFilter.Callers, 1, 7, now)["flag"])
        assertEquals("7", Domain.leadsQuery("", null, QuickFilter.Mine, 1, 7, now)["owner"])
        assertEquals("none", Domain.leadsQuery("", null, QuickFilter.Unassigned, 1, 7, now)["owner"])
        assertEquals("1", Domain.leadsQuery("", null, QuickFilter.Overdue, 1, 7, now)["overdue"])
        // "New today" starts at midnight India time, sent in UTC.
        assertEquals("2026-12-12 18:30:00", Domain.leadsQuery("", null, QuickFilter.NewToday, 1, 7, now)["created_from"])
    }

    // ---- Formatting and phone rules ----

    @Test fun moneyPhonesAndInitials() {
        assertEquals("₹85 L", Domain.lakhs(85.0))
        assertEquals("₹1.5 Cr", Domain.lakhs(150.0))
        assertEquals("₹2.25 Cr", Domain.lakhs(225.0))
        assertNull(Domain.lakhs(null))
        assertEquals("tel:+919876543210", Domain.telUri("+91 98765-43210"))
        assertEquals("https://wa.me/919876543210", Domain.whatsappUri("+91 98765 43210"))
        assertFalse(Domain.dialable("98765••••210", false))
        assertFalse(Domain.dialable("+919876543210", true))
        assertTrue(Domain.dialable("+919876543210", false))
        assertEquals("AK", Domain.initials("Asha  Kumar"))
        assertEquals("RA", Domain.initials("ravi"))
        assertEquals(7200, Domain.callSeconds(Instant.EPOCH, Instant.EPOCH.plusSeconds(99999)))
        assertEquals(65, Domain.callSeconds(Instant.EPOCH, Instant.EPOCH.plusSeconds(65)))
        assertNull(Domain.callSeconds(null, Instant.EPOCH))
        assertTrue(Domain.needsFollowUp("Call Back") && Domain.needsFollowUp("Busy") && !Domain.needsFollowUp("Connected"))
        assertTrue(Domain.sendsDuration("Connected") && !Domain.sendsDuration("Not Reachable"))
    }

    @Test fun timesAndFollowUpChoices() {
        val now = Instant.parse("2026-12-13T05:00:00Z") // 10:30 am IST
        assertEquals("Overdue · 2 h", Domain.dueLabel(now.minusSeconds(7300), now, ist))
        assertEquals("Today 3:30 pm", Domain.dueLabel(Instant.parse("2026-12-13T10:00:00Z"), now, ist))
        assertEquals("Tomorrow 11:00 am", Domain.dueLabel(Instant.parse("2026-12-14T05:30:00Z"), now, ist))
        assertEquals("5 min ago", Domain.ago(now.minusSeconds(300), now, ist))
        assertEquals("yesterday", Domain.ago(now.minusSeconds(86400), now, ist))
        val quick = Domain.quickFollowUps(now, ist)
        assertEquals(listOf("In 1 hour", "In 2 hours", "This evening 6 pm", "Tomorrow 11 am", "In 3 days", "Next week"), quick.map { it.label })
        assertEquals("2026-12-13 12:30:00", CrmTime.toDb(quick[2].at)) // 6 pm IST in UTC
        // After 5 pm "This evening" is gone.
        val late = Domain.quickFollowUps(Instant.parse("2026-12-13T12:00:00Z"), ist)
        assertFalse(late.any { it.label.startsWith("This evening") })
        val snooze = Domain.snoozeChoices(now, ist)
        assertEquals(listOf(30, 60, 180, null), snooze.map { it.minutes })
        assertEquals("2026-12-14 04:30:00", CrmTime.toDb(snooze.last().at!!))
    }

    // ---- Real response shapes (server crm.ts, dialer.ts) ----

    @Test fun parsesLeadDetail() {
        val json = """{"flags":{"enquiries":2,"duplicate_ids":[],"callers":[]},"duplicates":[],"live":[{"name":"Ravi","mode":"viewing"}],
          "lead":{"id":42,"name":"Asha Kumar","phone":"98765••••210","stage":"Contacted","budget_lakhs":120,"labels":["NRI"],
                  "do_not_contact":0,"profile":"{\"occupation\":\"Doctor\",\"purpose\":\"Investment\",\"broker_name\":\"\"}",
                  "owner_name":"Meera","phone_masked":true,"some_new_column":1},
          "project":{"id":3,"name":"Skyline","location":"Pune"},
          "calls":[{"id":1,"status":"completed","duration_seconds":95,"created_at":"2026-12-12 09:00:00","has_recording":1}],
          "protection":null,"documents":[],"booking":null,
          "timeline":[{"id":9,"type":"call","title":"Call: Connected","body":"Wants 3 BHK","created_at":"2026-12-12 09:02:00","actor":"Meera"}],
          "tasks":[{"id":5,"type":"Call back","due_at":"2026-12-14 05:30:00","completed_at":null,"owner_name":"Meera"}],
          "visits":[],"approvals":[]}"""
        val d = CrmJson.decodeFromString(LeadDetail.serializer(), json)
        assertEquals(42L, d.lead.id)
        assertTrue(d.lead.phoneMasked)
        assertFalse(d.lead.doNotContact)
        assertEquals("Meera", d.timeline.first().actor)
        assertTrue(d.calls.first().hasRecording)
        assertEquals(mapOf("occupation" to "Doctor", "purpose" to "Investment"), profileFields(d.lead.profile))
        assertEquals("Ravi", d.live.single().name)
    }

    @Test fun parsesFollowupsDialerAndPresence() {
        val f = CrmJson.decodeFromString(FollowupsResponse.serializer(),
            """{"tasks":[{"id":1,"lead_id":4,"type":"Call back","due_at":"2026-12-13 04:00:00","lead_name":"Asha","phone":"+919876543210","masked":0}],
               "counts":{"overdue":1,"today":3,"upcoming":7},"types":["Call back"]}""")
        assertEquals(1, f.counts.overdue)
        assertFalse(f.tasks.single().masked)

        val next = CrmJson.decodeFromString(DialerNext.serializer(),
            """{"lead":{"id":8,"name":"Ravi","phone":"+919800000000","stage":"Not Contacted"},"project":{"name":"Skyline","call_script":"Hi"},
               "last":null,"pending":true,"remaining":12,"calls_today":4,"why":"Fresh enquiry"}""")
        assertTrue(next.pending)
        assertEquals("Hi", next.project?.callScript)
        val clear = CrmJson.decodeFromString(DialerNext.serializer(), """{"lead":null,"remaining":0,"calls_today":9}""")
        assertNull(clear.lead)

        val rc = CrmJson.decodeFromString(RecentCallers.serializer(),
            """{"warning":"Ravi called this lead 4 minutes ago.","recent":[{"id":2,"name":"Ravi","role":"telecaller","at":"x","ago":"4 minutes ago"}],"live":[],"owner_name":"Meera"}""")
        assertEquals("Ravi called this lead 4 minutes ago.", rc.warning)
        val live = CrmJson.decodeFromString(LeadsLive.serializer(), """{"live":{"8":[{"name":"Asha","mode":"calling"}]}}""")
        assertEquals("calling", live.live["8"]!!.single().mode)
    }

    @Test fun changeFeedTopics() {
        assertEquals("leads", LiveEvents.topicOf("""{"topic":"leads"}"""))
        assertEquals("presence", LiveEvents.topicOf("""{"topic":"presence","extra":1}"""))
        assertNull(LiveEvents.topicOf("not json"))
        assertNull(LiveEvents.topicOf("""{"other":"x"}"""))
        assertTrue(profileFields(null).isEmpty())
    }
}
