package com.archstone.connect.ui.queue

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Session
import com.archstone.connect.ui.campaign.CallListsResponse
import com.archstone.connect.ui.campaign.CampaignRules
import com.archstone.connect.ui.hot.HotBoard
import com.archstone.connect.ui.hot.HotRules
import com.archstone.connect.ui.inbox.ChatItem
import com.archstone.connect.ui.inbox.ConversationsResponse
import com.archstone.connect.ui.inbox.InboxRights
import com.archstone.connect.ui.inbox.InboxRules
import com.archstone.connect.ui.inbox.InboxThread
import com.archstone.connect.ui.inbox.InboxThreadViewModel
import com.archstone.connect.ui.inbox.MediaResponse
import com.archstone.connect.ui.inbox.TemplatesResponse
import com.archstone.connect.ui.inbox.WaNumbers
import com.archstone.connect.ui.inbox.dayLabel
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Parsing of the real server shapes and the web pages' rules for Hot leads, Work queue, Campaign leads and Inbox. */
class WorkLogicTest {
    private val now = WorkFakes.now
    private val ist = ZoneId.of("Asia/Kolkata")

    // ---------- My work queue ----------

    @Test fun queueParsesServerShape() {
        val q = CrmJson.decodeFromString(QueueResponse.serializer(), WorkFakes.queue)
        assertEquals(8, q.tabs.size)
        assertEquals("Today's follow-ups", q.tabs[1].label)
        assertEquals(2, q.rows.size)
        assertEquals("Archstone Heights", q.rows[0].projectName)
        assertTrue(q.rows[1].phoneMasked)
        assertFalse(q.rows[0].doNotContact)
        assertEquals(QueueToday(calls = 14, target = 40, followupsDue = 3, overdue = 1, hot = 4, fresh = 2), q.today)
    }

    @Test fun agoMatchesTheWebPage() {
        assertEquals("just now", WorkTime.ago("2026-12-14 07:29:50", now))
        assertEquals("18 min ago", WorkTime.ago("2026-12-14 07:12:00", now))
        assertEquals("4 h ago", WorkTime.ago("2026-12-14 03:30:00", now))
        assertEquals("2 d ago", WorkTime.ago("2026-12-12 07:30:00", now))
        assertEquals("", WorkTime.ago(null, now))
    }

    // ---------- Hot leads ----------

    @Test fun hotBoardParsesAndOpensTheMostUrgentColumn() {
        val b = CrmJson.decodeFromString(HotBoard.serializer(), WorkFakes.hotBoard)
        assertEquals(HotRules.COLUMNS, b.columns.map { it.key })
        assertEquals(6, b.total)
        assertFalse(b.capped)
        val notCalled = b.columns[1].leads
        assertTrue(notCalled[1].setByPerson)
        assertTrue(b.columns[5].leads[0].keptFromEarlier)
        // "Not called" has leads and is urgent, so it opens first even though "New" comes before it.
        assertEquals("Not called", HotRules.firstColumn(b))
        // With no urgent leads, the first column that has any.
        val calm = b.copy(columns = b.columns.map { if (HotRules.urgent(it.key)) it.copy(leads = emptyList()) else it })
        assertEquals("New", HotRules.firstColumn(calm))
        assertEquals("New", HotRules.firstColumn(b.copy(columns = b.columns.map { it.copy(leads = emptyList()) })))
        assertNull(HotRules.firstColumn(HotBoard()))
    }

    @Test fun hotCardLinesAndCounts() {
        val b = CrmJson.decodeFromString(HotBoard.serializer(), WorkFakes.hotBoard)
        val awaiting = b.columns[2].leads[0]
        assertTrue(HotRules.whenLine(awaiting, now).startsWith("Follow-up 15 Dec"))
        // 90 minutes rounds to 2 hours, as on the web.
        assertEquals("Last activity 2 h ago", HotRules.whenLine(b.columns[0].leads[0], now))
        assertEquals("Came in 4 d ago", HotRules.whenLine(b.columns[1].leads[0], now))
        assertEquals("6 leads", HotRules.countLine(b))
        assertEquals("1 lead (the 600 highest scores)", HotRules.countLine(HotBoard(total = 1, capped = true)))
        assertEquals(mapOf("owner" to "", "project" to "2"), HotRules.query("", "2"))
        assertTrue(HotRules.urgent("At risk") && HotRules.urgent("Not called") && !HotRules.urgent("New"))
    }

    @Test fun managersPickOnlyLeadRolesInTheirTeam() {
        val d = CrmJson.decodeFromString(TeamDirectory.serializer(), WorkFakes.directory)
        assertEquals(listOf("Asha Patil", "Vikram Joshi", "Neha Deshpande"), d.callers().map { it.name })
        // Without team_ids (everyone), every lead role shows, never the admin.
        assertEquals(4, d.copy(teamIds = null).callers().size)
        assertEquals("violet", d.labels.first { it.name == "NRI" }.color)
    }

    // ---------- Campaign leads ----------

    @Test fun campaignPageKeepsListNamesAndCounts() {
        val p = CampaignRules.parse(CrmJson.decodeFromString(JsonObject.serializer(), WorkFakes.campaign))
        assertEquals(2, p.leads.size)
        assertEquals(57, p.total)
        assertEquals("CP list - December", p.extras[401]?.callListName)
        assertEquals("diwali_retarget", p.extras[402]?.utmCampaign)
        assertEquals("Busy", p.leads[0].lastDisposition)
        assertEquals(mapOf("Not Contacted" to 40, "Contacted" to 12, "Qualified" to 5), p.stageCounts)
        assertEquals(11, p.resultCounts["Not Reachable"])
        // An odd page (no counts) still reads.
        val bare = CampaignRules.parse(CrmJson.decodeFromString(JsonObject.serializer(), """{"leads":[]}"""))
        assertEquals(0, bare.total)
        assertTrue(bare.stageCounts.isEmpty())
    }

    @Test fun campaignQueryAndTabs() {
        assertEquals(mapOf("kind" to "campaign", "page" to "1"), CampaignRules.query("  ", null, null, null, 1))
        assertEquals(
            mapOf("kind" to "campaign", "q" to "ravi", "stage" to "Contacted", "disposition" to "Busy", "list" to "7", "page" to "3"),
            CampaignRules.query(" ravi ", "Contacted", "Busy", 7, 3),
        )
        val counts = mapOf("Not Contacted" to 40, "Contacted" to 12, "Qualified" to 5)
        assertEquals(listOf(null, "Not Contacted", "Contacted", "Qualified"), CampaignRules.stageTabs(counts, null).map { it.first })
        assertEquals(57, CampaignRules.stageTabs(counts, null)[0].second)
        // A chosen stage with no numbers stays visible so it can be switched off.
        assertTrue(CampaignRules.stageTabs(counts, "Lost").any { it.first == "Lost" && it.second == 0 })
        // Call results in the CRM's order (Interested before Busy before Not Reachable... as DISPOSITIONS).
        assertEquals(listOf("Interested", "Not Reachable", "Busy"), CampaignRules.resultChips(mapOf("Busy" to 8, "Not Reachable" to 11, "Interested" to 4), null).map { it.first })
        assertEquals("57 numbers from CP lists and old databases. Interested ones also show on the Leads page.", CampaignRules.subtitle(57))
        assertTrue(CampaignRules.subtitle(1).startsWith("1 number from"))
    }

    @Test fun callListsParseAndLabel() {
        val l = CrmJson.decodeFromString(CallListsResponse.serializer(), WorkFakes.lists).lists
        assertEquals("CP list - December (CP list)", CampaignRules.listLabel(l[0]))
        assertEquals("Old database 2023", CampaignRules.listLabel(l[1]))
        assertTrue(l[0].rolling && !l[0].paused && l[1].paused)
        assertEquals("Walk-in list (Event)", CampaignRules.listLabel(l[0].copy(name = "Walk-in list", kind = "Event")))
    }

    // ---------- WhatsApp inbox ----------

    @Test fun conversationsAndNumbersParse() {
        val c = CrmJson.decodeFromString(ConversationsResponse.serializer(), WorkFakes.inbox).conversations
        assertEquals(2, c[0].unreadCount)
        assertEquals(listOf("NRI", "Investor"), c[0].labels)
        assertTrue(c[0].windowOpen)
        assertEquals("Can I visit on Saturday?", InboxRules.preview(c[0], monitor = false))
        assertEquals("Sales 1: Can I visit on Saturday?", InboxRules.preview(c[0], monitor = true))
        assertEquals("You: Sharing the brochure here.", InboxRules.preview(c[1], monitor = false))
        assertFalse(CrmJson.decodeFromString(WaNumbers.serializer(), WorkFakes.numbersStaff).monitor)
        assertEquals(2, CrmJson.decodeFromString(WaNumbers.serializer(), WorkFakes.numbersMonitor).numbers.size)
    }

    @Test fun inboxQueryMatchesTheWebPage() {
        assertEquals(mapOf("q" to ""), InboxRules.query(InboxRules.Filters(), now))
        assertEquals(mapOf("q" to "ravi", "unread" to "1"), InboxRules.query(InboxRules.Filters(q = " ravi ", view = InboxRules.View.Unread), now))
        assertEquals("1", InboxRules.query(InboxRules.Filters(view = InboxRules.View.Waiting), now)["awaiting"])
        val full = InboxRules.query(
            InboxRules.Filters(number = "3", label = "NRI", owner = "none", project = "1", stage = "Contacted", temperature = "Hot", date = InboxRules.DatePreset.Today),
            now,
        )
        assertEquals("3", full["number"]); assertEquals("NRI", full["label"]); assertEquals("none", full["owner"])
        assertEquals("1", full["project"]); assertEquals("Contacted", full["stage"]); assertEquals("Hot", full["temperature"])
        // Today in India: 13 Dec 18:30 UTC to 14 Dec 18:29:59.999 UTC (web dateBounds).
        assertEquals("2026-12-13T18:30:00Z", full["message_from"])
        assertEquals("2026-12-14T18:29:59.999Z", full["message_to"])
        assertEquals(6, InboxRules.Filters(label = "NRI", owner = "9", project = "1", stage = "x", temperature = "Hot", date = InboxRules.DatePreset.Last7).moreCount)
    }

    @Test fun dateBoundsInIndiaTime() {
        // Just after midnight in Pune is still the previous day in UTC.
        val early = Instant.parse("2026-12-13T19:00:00Z") // 14 Dec 00:30 IST
        assertEquals("2026-12-13T18:30:00Z" to "2026-12-14T18:29:59.999Z", InboxRules.dateBounds(InboxRules.DatePreset.Today, early, ist))
        assertEquals("2026-12-12T18:30:00Z" to "2026-12-13T18:29:59.999Z", InboxRules.dateBounds(InboxRules.DatePreset.Yesterday, early, ist))
        assertEquals("2026-12-07T18:30:00Z", InboxRules.dateBounds(InboxRules.DatePreset.Last7, early, ist).first)
        assertEquals("2026-11-14T18:30:00Z", InboxRules.dateBounds(InboxRules.DatePreset.Last30, early, ist).first)
        assertEquals("2026-11-30T18:30:00Z" to "2026-12-31T18:29:59.999Z", InboxRules.dateBounds(InboxRules.DatePreset.ThisMonth, early, ist))
    }

    @Test fun threadTimelineSendersButtonsAndMood() {
        val t = CrmJson.decodeFromString(InboxThread.serializer(), WorkFakes.thread)
        val line = InboxRules.timeline(t)
        assertEquals(6, line.size)
        // The note (14 Dec 06:00) sits between the 05:00 and 07:20 messages.
        assertTrue(line[3] is ChatItem.Note)
        assertEquals(listOf("m1", "m2", "m3", "n55", "m4", "m5"), line.map { it.key })
        val m = t.messages
        assertEquals(listOf("Book a site visit", "Call me"), InboxRules.buttons(m[0]))
        assertTrue(InboxRules.buttons(m[1]).isEmpty())
        assertTrue(InboxRules.buttons(m[1].copy(buttons = "not json")).isEmpty())
        assertEquals("Auto", InboxRules.senderLine(m[0]))
        assertEquals("Vikram Joshi on phone", InboxRules.senderLine(m[2]))
        assertEquals("Vikram Joshi", InboxRules.senderLine(m[4]))
        assertEquals("Phone", InboxRules.senderLine(m[2].copy(sender = null)))
        assertEquals("Happy · wants a site visit", InboxRules.mood(t.lead))
        assertEquals("Unhappy", InboxRules.mood(t.lead.copy(sentiment = "negative", intent = "general")))
        assertEquals("Neutral · asking about a home loan", InboxRules.mood(t.lead.copy(sentiment = "neutral", intent = "home loan")))
        assertEquals("Curious · new thing", InboxRules.mood(t.lead.copy(sentiment = "curious", intent = "new_thing")))
        assertNull(InboxRules.mood(t.lead.copy(sentiment = null)))
        assertEquals("Number not on WhatsApp", m[4].error)
        assertEquals(listOf("This customer opted out of WhatsApp messages."), CrmJson.decodeFromString(InboxThread.serializer(), WorkFakes.threadBlocked).blockers)
    }

    @Test fun onlyApprovedTemplatesAndMediaParse() {
        val t = CrmJson.decodeFromString(TemplatesResponse.serializer(), WorkFakes.templates).templates
        assertEquals(listOf("site_visit_invite", "thank_you_call"), InboxRules.approved(t).map { it.name })
        val media = CrmJson.decodeFromString(MediaResponse.serializer(), WorkFakes.media).media
        assertEquals(listOf("document", "video"), media.map { it.kind })
    }

    @Test fun aiDraftBecomesPlainText() {
        assertEquals("Hi Ravi, the price is 95 lakh", InboxThreadViewModel.plain("Hi Ravi, the **price** is __95 lakh__"))
        assertEquals("Visit\nSaturday code", InboxThreadViewModel.plain("## Visit\nSaturday `code`"))
    }

    @Test fun dayLabels() {
        assertEquals("Today", dayLabel(Instant.parse("2026-12-14T02:00:00Z"), now, ist))
        assertEquals("Yesterday", dayLabel(Instant.parse("2026-12-13T10:00:00Z"), now, ist))
        assertEquals("Fri 11 Dec", dayLabel(Instant.parse("2026-12-11T10:00:00Z"), now, ist))
        assertEquals("", dayLabel(null, now, ist))
    }

    @Test fun inboxRightsFollowTheWebRules() {
        val staff = InboxRights.of(Session(WorkFakes.me()))
        assertFalse(staff.readOnly); assertFalse(staff.canAssign); assertTrue(staff.canDraft); assertTrue(staff.canSendFiles); assertFalse(staff.demo)
        // Payment follow-up is view only even with whatsapp.send.
        assertTrue(InboxRights.of(Session(WorkFakes.me(role = "payment_followup"))).readOnly)
        assertTrue(InboxRights.of(Session(WorkFakes.me(permissions = emptyList()))).readOnly)
        // AI off: no drafts. Files feature off: no file button.
        assertFalse(InboxRights.of(Session(WorkFakes.me(features = mapOf("ai" to false)))).canDraft)
        assertFalse(InboxRights.of(Session(WorkFakes.me(features = mapOf("files" to false)))).canSendFiles)
        val admin = Session(WorkFakes.me(role = "admin", permissions = listOf("whatsapp.send", "lead.reassign", "settings.manage"), demo = true, whatsappLive = false))
        assertTrue(InboxRights.of(admin).canAssign)
        assertTrue(InboxRights.of(admin).demo)
        // Never once WhatsApp is live.
        assertFalse(InboxRights.of(Session(WorkFakes.me(role = "admin", permissions = listOf("settings.manage"), demo = true, whatsappLive = true))).demo)
    }

    // ---------- Navigation ----------

    @Test fun crmLinksOpenTheNativeScreens() {
        val s = Session(WorkFakes.me())
        assertEquals(WorkRoutes.HOT, WorkRoutes.forPath("/hot", s))
        assertEquals(WorkRoutes.QUEUE, WorkRoutes.forPath("/queue?tab=hot", s))
        assertEquals(WorkRoutes.CAMPAIGN, WorkRoutes.forPath("/campaign-leads", s))
        assertEquals(WorkRoutes.INBOX, WorkRoutes.forPath("/inbox/", s))
        assertEquals("work/inbox/101", WorkRoutes.forPath("/inbox/101?view=unread", s))
        assertNull(WorkRoutes.forPath("/inbox/abc", s))
        assertNull(WorkRoutes.forPath("/inbox/0", s))
        assertNull(WorkRoutes.forPath("/leads", s))
        // Campaign leads need the dialer feature (web FeatureGuard).
        val noDialer = Session(WorkFakes.me(features = mapOf("dialer" to false)))
        assertNull(WorkRoutes.forPath("/campaign-leads", noDialer))
        assertEquals(listOf("/queue", "/hot", "/inbox"), WorkRoutes.entries(noDialer).map { it.webPath })
        assertEquals(4, WorkRoutes.entries(s).size)
        // Menu entries follow the web menu's roles: payment follow-up only gets the inbox.
        assertEquals(listOf("/inbox"), WorkRoutes.entries(Session(WorkFakes.me(role = "payment_followup"))).map { it.webPath })
    }
}
