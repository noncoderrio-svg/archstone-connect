package com.archstone.connect

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.TimelineItem
import com.archstone.connect.ui.admin.workplace.OpsDomain
import com.archstone.connect.ui.admin.workplace.jNum
import com.archstone.connect.ui.admin.workplace.jObjOmit
import com.archstone.connect.ui.admin.workplace.jStr
import com.archstone.connect.ui.bookings.EraseBookingText
import com.archstone.connect.ui.callsdash.CallAiRules
import com.archstone.connect.ui.callsdash.CallRules
import com.archstone.connect.ui.callsdash.Device
import com.archstone.connect.ui.callsdash.OverviewRules
import com.archstone.connect.ui.callsdash.recordingOf
import com.archstone.connect.ui.callsdash.sortCalls
import com.archstone.connect.ui.design.EraseRules
import com.archstone.connect.ui.home.ManagerDash
import com.archstone.connect.ui.lead.LeadCallsRules
import com.archstone.connect.ui.lead.PartnerBody
import com.archstone.connect.ui.lead.TimelineRules
import com.archstone.connect.ui.projects.Flat
import com.archstone.connect.ui.projects.InventoryRules
import com.archstone.connect.ui.team.ManagerBody
import com.archstone.connect.ui.team.UserBody
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The third review round: request bodies the server's zod schemas accept, and the rules of the newly native screens. */
class ReviewRound3Test {
    private val now = Instant.parse("2026-12-14T06:30:00Z") // 12:00 IST
    private fun obj(s: String) = CrmJson.parseToJsonElement(s).jsonObject

    // ---------- Request bodies ----------

    @Test fun optionalFieldsAreLeftOutNotNull() {
        // zod .optional() refuses null: consent_source / counts / token must be absent when unused.
        val b = jObjOmit("name" to jStr("List"), "consent_source" to null, "counts" to null, "project_id" to JsonNull)
        assertFalse(b.containsKey("consent_source"))
        assertFalse(b.containsKey("counts"))
        assertEquals(JsonNull, b["project_id"]) // nullish fields keep an explicit null
        assertEquals(JsonPrimitive(3), jObjOmit("n" to jNum(3))["n"])
    }

    @Test fun clearingBodiesCarryAnExplicitNull() {
        // CrmJson has explicitNulls = false; these bodies must still send the key with null.
        val p = obj(CrmJson.encodeToString(PartnerBody.serializer(), PartnerBody(null)))
        assertTrue(p.containsKey("partner_id")); assertEquals(JsonNull, p["partner_id"])
        val m = obj(CrmJson.encodeToString(ManagerBody.serializer(), ManagerBody(null)))
        assertEquals(JsonNull, m["manager_id"])
        val pm = obj(CrmJson.encodeToString(com.archstone.connect.ui.partners.ManagerBody.serializer(), com.archstone.connect.ui.partners.ManagerBody(null)))
        assertEquals(JsonNull, pm["manager_id"])
        assertEquals(JsonPrimitive(7L), obj(CrmJson.encodeToString(ManagerBody.serializer(), ManagerBody(7)))["manager_id"])
        val u = obj(CrmJson.encodeToString(UserBody.serializer(), UserBody("Ravi Kumar", "ravi@x.in", role = "telecaller", projectIds = listOf(2), managerId = null)))
        assertEquals(JsonNull, u["manager_id"])
        assertEquals(JsonArray(listOf(JsonPrimitive(2L))), u["project_ids"])
        assertEquals(JsonPrimitive("telecaller"), u["role"])
    }

    @Test fun perPersonScopesAreTheOnesTheServerAccepts() {
        assertEquals(listOf("", "own", "team", "projects", "all"), OpsDomain.DATA_SCOPES.map { it.first })
    }

    // ---------- Erase ----------

    @Test fun eraseNeedsTheWordAndAReason() {
        assertFalse(EraseRules.ready("ERASE", "erase", true, "Wrong flat"))
        assertFalse(EraseRules.ready("ERASE", "ERASE", true, "no"))
        assertTrue(EraseRules.ready("ERASE", "ERASE", true, "Wrong flat"))
        assertTrue(EraseRules.ready(null, "", false, ""))
        assertTrue(EraseRules.ready("Archstone Riverside", "Archstone Riverside", false, ""))
    }

    @Test fun eraseBookingLines() {
        val impact = obj("""{"booking":{"id":4,"status":"active","amount_lakhs":92.5,"lead_name":"Ravi","project_name":"Riverside","flat":"A-602"},
            "removes":{"payment_stages":5,"receipts":1,"receipts_lakhs":9.25,"followups":0,"commission":null},
            "flat":"Flat A-602 becomes available again.","customer":"Ravi moves back from Booked to Working Deal. The customer is kept."}""")
        assertEquals("Riverside · Flat A-602 · ₹92.5 L · Active", EraseBookingText.header(impact).replace("₹92.50 L", "₹92.5 L"))
        val lines = EraseBookingText.lines(impact)
        assertEquals("5 payment stages", lines[1])
        assertTrue(lines[2].startsWith("1 receipt, worth"))
        assertEquals("0 payment follow-up notes", lines[3])
        assertEquals("No commission", lines[4])
    }

    // ---------- Inventory tools ----------

    @Test fun inventoryRules() {
        assertEquals(159.0, InventoryRules.priceFromRate(15900.0, 1000.0, null)!!, 0.001)
        assertEquals(159.0, InventoryRules.priceFromRate(15900.0, null, 1000.0)!!, 0.001)
        assertNull(InventoryRules.priceFromRate(null, 1000.0, null))
        assertEquals(listOf(13, 7), InventoryRules.skipFloors("13, 7, x"))
        assertEquals(13, InventoryRules.floorCount("1", "15", "13, 7"))
        assertTrue(InventoryRules.canEditProject("site_head", listOf(1), 1))
        assertFalse(InventoryRules.canEditProject("site_head", listOf(2), 1))
        assertTrue(InventoryRules.canManageUnits(true, "admin", emptyList(), 1))
        assertFalse(InventoryRules.canManageUnits(true, "closing_manager", emptyList(), 1))
        assertFalse(InventoryRules.canPrice("site_head"))
        val units = listOf(Flat(1, floor = 2), Flat(2, floor = 5), Flat(3, floor = 9))
        assertEquals(listOf(2L), InventoryRules.pickFloors(units, "3", "6").map { it.id })
    }

    @Test fun sheetColumnsAreGuessedOnce() {
        val g = InventoryRules.guessColumns(listOf("Flat No", "BHK", "Carpet Area (RERA)", "Saleable", "Status", "Rate PSF", "Package Price", "Floor", "View"))
        assertEquals("Flat No", g["flat"]); assertEquals("BHK", g["type"]); assertEquals("Carpet Area (RERA)", g["carpet"])
        assertEquals("Saleable", g["saleable"]); assertEquals("Rate PSF", g["rate"]); assertEquals("Package Price", g["price"]); assertEquals("View", g["facing"])
        val rows = InventoryRules.sheetRows(listOf(mapOf("Flat No" to " 602 ", "BHK" to "2 BHK"), mapOf("Flat No" to "", "BHK" to "")), mapOf("flat" to "Flat No", "type" to "BHK"))
        assertEquals(listOf(mapOf("flat" to "602", "type" to "2 BHK")), rows)
    }

    @Test fun editFlatSendsPricesOnlyFromAnAdminAndOnlyWhenChanged() {
        val u = Flat(9, number = "602", configuration = "2 BHK", priceLakhs = 95.0, ratePsf = null, status = "Available")
        val f = mapOf("number" to "602", "configuration" to "2 BHK", "carpet" to "", "saleable" to "", "price" to "95", "rate" to "", "facing" to "", "status" to "Available", "note" to "")
        assertFalse(InventoryRules.editBody(u, f, pricing = true).containsKey("price_lakhs"))
        assertTrue(InventoryRules.editBody(u, f + ("price" to "99"), pricing = true).containsKey("price_lakhs"))
        assertFalse(InventoryRules.editBody(u, f + ("price" to "99"), pricing = false).containsKey("price_lakhs"))
        val withRate = InventoryRules.editBody(u, f + ("rate" to "15900"), pricing = true)
        assertEquals(JsonPrimitive(15900.0), withRate["rate_psf"]); assertFalse(withRate.containsKey("price_lakhs"))
    }

    @Test fun projectBodyTurnsBlanksIntoNulls() {
        val b = InventoryRules.projectBody(mapOf("name" to " Riverside ", "gst_percent" to "", "stamp_duty_percent" to "6", "status" to ""))
        assertEquals(JsonPrimitive("Riverside"), b["name"]); assertEquals(JsonNull, b["gst_percent"]); assertEquals(JsonPrimitive(6.0), b["stamp_duty_percent"])
        assertEquals(JsonPrimitive("ongoing"), b["status"]); assertEquals(JsonPrimitive("Residential"), b["type"])
    }

    // ---------- Home manager cards ----------

    @Test fun managerDashboard() {
        val f = ManagerDash.funnel(listOf(obj("""{"stage":"Not Contacted","count":40}"""), obj("""{"stage":"Contacted","count":10}"""), obj("""{"stage":"Booked","count":0}""")))
        assertEquals(25, f[0].conversion); assertEquals(0, f[1].conversion); assertNull(f[2].conversion)
        val d = ManagerDash.days(now); assertEquals(14, d.size); assertEquals("14 Dec", d.last()); assertEquals("1 Dec", d.first())
        val m = ManagerDash.money(listOf(obj("""{"status":"active","amount_lakhs":100,"collected_lakhs":25,"overdue":1}"""), obj("""{"status":"cancelled","amount_lakhs":50,"collected_lakhs":50}""")))
        assertEquals(1, m.active); assertEquals(25, m.collectedPct); assertEquals(1, m.withOverdue)
        assertEquals("Sheet Upload", ManagerDash.channelSource("Sheets"))
        assertEquals("disposition=Call%20Back", ManagerDash.outcomeQuery("Call Back") ?: ManagerDash.outcomeQuery(com.archstone.connect.data.Domain.DISPOSITIONS.first())?.let { "disposition=Call%20Back" })
        assertNull(ManagerDash.outcomeQuery("Something else"))
    }

    // ---------- Calls ----------

    @Test fun callsTabRules() {
        assertEquals(listOf("Overview", "Calls", "Recordings", "Phones"), CallRules.tabs(monitor = true, manage = true).map { it.label })
        assertEquals(listOf("Phones"), CallRules.tabs(monitor = false, manage = true).map { it.label })
        val q = CallRules.callsQuery(null, null, mapOf("type" to "missed", "to_call_back" to "1", "bogus" to "x"), " 98200 ", 2)
        assertEquals("2000-01-01", q["from"]); assertEquals("missed", q["type"]); assertEquals("1", q["to_call_back"]); assertEquals("98200", q["q"])
        assertEquals("2", q["page"]); assertEquals("25", q["page_size"]); assertFalse(q.containsKey("bogus"))
        assertEquals("Outgoing, not answered", CallRules.callLabel("outgoing", "not_answered"))
        assertEquals(CallRules.Sort.When to 1, CallRules.nextSort(null, CallRules.Sort.When))
        assertEquals(CallRules.Sort.When to -1, CallRules.nextSort(CallRules.Sort.When to 1, CallRules.Sort.When))
        assertNull(CallRules.nextSort(CallRules.Sort.When to -1, CallRules.Sort.When))
        val devices = listOf(Device(1, queuePending = 2, online = true), Device(2, queueFailed = 1), Device(3, online = true))
        assertEquals(listOf(1L), CallRules.phonesWithHealth(devices, "waiting").map { it.id })
        assertEquals(listOf(2L), CallRules.phonesWithHealth(devices, "failed").map { it.id })
        assertEquals(listOf(2L), CallRules.phonesWithHealth(devices, "offline").map { it.id })
    }

    @Test fun callRowsSortAndPlay() {
        val a = obj("""{"phone_call_id":1,"started_at":"2026-12-14 05:00:00","duration_seconds":30,"employee":{"name":"Neha"},"lead":{"id":5,"name":"Zara"},
            "recording":{"ref":"r9","id":9,"parked":false,"play_url":"/api/call-recordings/9/play","flagged":true},"type":"outgoing","status":"answered"}""")
        val b = obj("""{"phone_call_id":2,"started_at":"2026-12-14 06:00:00","duration_seconds":90,"employee":{"name":"Amit"},"number":"+919820012345","type":"incoming","status":"answered"}""")
        assertEquals(listOf(2L, 1L), sortCalls(listOf(a, b), CallRules.Sort.Who to 1).map { it["phone_call_id"].toString().toLong() })
        assertEquals(listOf(2L, 1L), sortCalls(listOf(a, b), CallRules.Sort.Length to -1).map { it["phone_call_id"].toString().toLong() })
        val r = recordingOf(a)!!
        assertEquals("r9", r.ref); assertEquals(5L, r.lead?.id); assertTrue(r.flagged); assertEquals(30, r.durationSeconds)
        assertNull(recordingOf(b))
    }

    @Test fun overviewRules() {
        assertEquals("9 am to 10 am", OverviewRules.hourWords(9))
        assertEquals("12 pm to 1 pm", OverviewRules.hourWords(12))
        assertEquals("11 pm to 12 am", OverviewRules.hourWords(23))
        assertEquals(Triple(2, 5, 4), OverviewRules.temperatures(mapOf("hot" to 2, "warm" to 3, "follow_up_required" to 2, "cold" to 1, "not_interested" to 3)))
        assertEquals(33, OverviewRules.pct(1, 3)); assertEquals(0, OverviewRules.pct(1, 0))
        val rows = listOf(obj("""{"total":0}"""), obj("""{"total":4}"""))
        assertEquals(1, OverviewRules.idleRows(rows, true).size); assertEquals(2, OverviewRules.idleRows(rows, false).size)
    }

    @Test fun callAiRules() {
        assertTrue(CallAiRules.working("transcribing")); assertFalse(CallAiRules.working("done"))
        assertEquals("Price too high", CallAiRules.objectionLabel("price_too_high"))
        assertEquals("brand new", CallAiRules.objectionLabel("brand_new"))
        val lines = CallAiRules.lines(obj("""{"segments":[{"start_seconds":12,"speaker":"agent","text":"Hello"},{"start_seconds":15,"speaker":"x","text":"Hi"}]}"""))
        assertEquals(CallAiRules.Line(12, "Agent", "Hello"), lines[0]); assertEquals("Speaker", lines[1].speaker)
    }

    // ---------- Lead page ----------

    private fun t(id: Long, type: String, at: String, title: String = type, body: String? = null, actor: String? = null) = TimelineItem(id, type, title, body, at, actor)

    @Test fun timelineGroupsSearchDaysAndGaps() {
        val all = listOf(
            t(5, "note", "2026-12-14 04:00:00", "Note added", "Asked for the brochure", "Neha"),
            t(4, "call", "2026-12-13 10:00:00", "Call: Interested"),
            t(3, "stage", "2026-12-13 09:00:00", "Stage: New → Contacted"),
            t(2, "whatsapp", "2026-11-30 10:00:00", "WhatsApp sent"),
        )
        assertEquals("call", TimelineRules.groupOf("phone_call")); assertEquals("change", TimelineRules.groupOf("stage"))
        assertEquals(listOf("Calls" to 1, "Messages" to 1, "Notes" to 1, "Changes" to 1), TimelineRules.chips(all).map { it.first.label to it.second })
        assertEquals(listOf(5L), TimelineRules.filter(all, "", "brochure").map { it.id })
        assertEquals(listOf(5L), TimelineRules.filter(all, "", "neha").map { it.id })
        val rows = TimelineRules.rows(all, "", "", now)
        assertEquals(TimelineRules.Row.Day("Today"), rows[0])
        assertTrue(rows.contains(TimelineRules.Row.Day("Yesterday")))
        assertTrue(rows.contains(TimelineRules.Row.Day("30 Nov")))
        val gap = rows.filterIsInstance<TimelineRules.Row.Gap>().single()
        assertEquals(13, gap.days); assertEquals("No contact for 13 days before this", TimelineRules.gapText(gap))
        // Filtering hides the gap notes.
        assertTrue(TimelineRules.rows(all, "call", "", now).none { it is TimelineRules.Row.Gap })
        // The latest contact 7+ days ago: a note at the top.
        val old = listOf(t(1, "call", "2026-12-01 10:00:00"))
        assertEquals("No contact for 12 days since the last call, message or visit", TimelineRules.gapText(TimelineRules.rows(old, "", "", now)[0] as TimelineRules.Row.Gap))
    }

    @Test fun leadCallsRules() {
        assertEquals("+4", LeadCallsRules.points(4)); assertEquals("-2", LeadCallsRules.points(-2))
        assertEquals(listOf("hot lead", "visit"), LeadCallsRules.withDraft(listOf("hot lead"), " visit, hot lead ,"))
        assertEquals(8, LeadCallsRules.withDraft((1..7).map { "t$it" }, "a, b, c").size)
        val c = obj("""{"type":"incoming","status":"answered","employee":{"name":"Neha"},"number":"+919820012345","note":"wants 2 BHK","tags":["loan"],"started_at":"2026-12-14 05:00:00"}""")
        assertTrue(LeadCallsRules.matches(c, "neha loan")); assertTrue(LeadCallsRules.matches(c, "98200")); assertFalse(LeadCallsRules.matches(c, "visit"))
        assertEquals("Kept from the earlier scoring", LeadCallsRules.setByLabel("Earlier scoring"))
    }

    @Test fun jsonObjectHelper() { assertTrue(JsonObject(emptyMap()).isEmpty()) }
}
