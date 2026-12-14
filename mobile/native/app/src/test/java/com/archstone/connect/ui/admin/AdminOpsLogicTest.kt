package com.archstone.connect.ui.admin

import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.admin.costsheet.CostSheet
import com.archstone.connect.ui.admin.costsheet.CostSheetPdf
import com.archstone.connect.ui.admin.dialer.DialerLogic
import com.archstone.connect.ui.admin.monitor.MonitorLogic
import com.archstone.connect.ui.admin.permissions.PermissionsLogic
import com.archstone.connect.ui.admin.workplace.OpsDomain
import com.archstone.connect.ui.admin.workplace.OpsTime
import com.archstone.connect.ui.admin.workplace.WorkplaceLogic
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.b
import com.archstone.connect.ui.admin.workplace.fullRupees
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.i
import com.archstone.connect.ui.admin.workplace.s
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AdminOpsLogicTest {
    private fun bulletin(start: String, end: String, active: Boolean = true, roles: List<String> = emptyList(), kind: String = "news", text: String = "Launch") =
        WorkplaceLogic.Bulletin(1, text, kind, start, end, roles, active, "Asha")

    @Test fun bulletinStatusFollowsTheWeb() {
        val today = "2026-12-14"
        assertEquals("Paused", WorkplaceLogic.bulletinStatus(bulletin("2026-12-01", "2026-12-30", active = false), today).first)
        assertEquals("Ended", WorkplaceLogic.bulletinStatus(bulletin("2026-12-01", "2026-12-13"), today).first)
        assertEquals("Scheduled" to Tone.Brand, WorkplaceLogic.bulletinStatus(bulletin("2026-12-15", "2026-12-20"), today))
        assertEquals("Showing now" to Tone.Ok, WorkplaceLogic.bulletinStatus(bulletin("2026-12-14", "2026-12-14"), today))
    }

    @Test fun bulletinFilters() {
        val list = listOf(bulletin("2026-12-01", "2026-12-30", text = "Tower B launch"), bulletin("2026-12-01", "2026-12-30", roles = listOf("telecaller"), kind = "offer", text = "Diwali offer"))
        assertEquals(1, WorkplaceLogic.filterBulletins(list, "2026-12-14", "tower", "", "", "").size)
        assertEquals(1, WorkplaceLogic.filterBulletins(list, "2026-12-14", "", "", "", "everyone").size)
        assertEquals("Diwali offer", WorkplaceLogic.filterBulletins(list, "2026-12-14", "", "", "", "telecaller").single().text)
        assertEquals(1, WorkplaceLogic.filterBulletins(list, "2026-12-14", "asha", "Showing now", "offer", "").size)
        assertEquals("Everyone", WorkplaceLogic.whoSees(emptyList()))
        assertEquals("Telecaller, Site Head", WorkplaceLogic.whoSees(listOf("telecaller", "site_head")))
    }

    @Test fun dutyFiltersAndLines() {
        val p = WorkplaceLogic.Person(1, "Ravi", "telecaller", "North", "absent", listOf(0, 6), "10:00", "19:00", "Sick")
        val q = WorkplaceLogic.Person(2, "Meera", "site_head", null, "on", emptyList(), null, null, null)
        assertEquals("Telecaller · Off: Sun, Sat · Shift: 10:00–19:00 · Sick", WorkplaceLogic.dutyLine(p))
        assertEquals("Site Head · Off: none · Shift: not fixed", WorkplaceLogic.dutyLine(q))
        assertEquals(listOf(q), WorkplaceLogic.filterPeople(listOf(p, q), "", "", "", "", "none"))
        assertEquals(listOf(p), WorkplaceLogic.filterPeople(listOf(p, q), "north", "absent", "telecaller", "North", "6"))
        assertEquals("Ravi is absent today. Nothing was handed over.", WorkplaceLogic.absentResult("Ravi", null, 0, 0))
        assertEquals("Ravi is absent today. 1 follow-up and 3 leads moved to Meera.", WorkplaceLogic.absentResult("Ravi", "Meera", 1, 3))
        assertEquals("Ravi is absent today. 2 follow-ups moved to Meera.", WorkplaceLogic.absentResult("Ravi", "Meera", 2, 0))
    }

    @Test fun monitorDateBoundsUseIndianDays() {
        // 2026-12-14 20:00 UTC is 15 Dec 01:30 in India.
        val now = Instant.parse("2026-12-14T20:00:00Z")
        val (from, to) = MonitorLogic.dateBounds("today", now)
        assertEquals("2026-12-14T18:30:00Z", from)
        assertEquals("2026-12-15T18:29:59.999Z", to)
        assertEquals(null to null, MonitorLogic.dateBounds("", now))
        assertEquals("2026-11-30T18:30:00Z", MonitorLogic.dateBounds("this_month", now).first)
    }

    @Test fun monitorQueryAndTabs() {
        val path = MonitorLogic.conversationsPath("3", "awaiting", "", " site visit ", "", 100)
        assertEquals("/conversations?number=3&status=awaiting&q=site+visit&limit=100", path)
        assertEquals(500, MonitorLogic.nextLimit(450))
        val tabs = MonitorLogic.tabs(10, 4, 2, 1, 0, 60)
        assertEquals(listOf("", "awaiting", "slow", "unassigned", "failed"), tabs.map { it.value })
        assertEquals("Waiting over 1 hour", tabs[2].label)
        assertEquals("Phone · Ravi", MonitorLogic.who("phone", "Ravi", null))
        assertEquals("Broadcast", MonitorLogic.who(null, null, 4))
        assertEquals("Automatic", MonitorLogic.who(null, null, null))
        assertEquals(Tone.Danger, MonitorLogic.limitTone(250, 250))
        assertEquals(Tone.Warn, MonitorLogic.limitTone(200, 250))
        assertEquals(Tone.Brand, MonitorLogic.limitTone(10, 250))
    }

    @Test fun waitedAndAgo() {
        val now = Instant.parse("2026-12-14T12:00:00Z")
        assertEquals("45m", OpsTime.waited("2026-12-14 11:15:00", now))
        assertEquals("2h 5m", OpsTime.waited("2026-12-14 09:55:00", now))
        assertEquals("1d 3h", OpsTime.waited("2026-12-13 09:00:00", now))
        assertEquals("now", OpsTime.ago("2026-12-14T12:00:00Z", now))
        assertEquals("3h", OpsTime.ago("2026-12-14 09:00:00", now))
    }

    @Test fun csvParsingAndColumnGuessing() {
        val csv = "﻿Mobile No,Customer Name,Remarks\r\n\"98200 12345\",\"Kumar, Ravi\",\"said \"\"call later\"\"\"\r\n,,\r\n+447700900123,Anna,\n"
        val rows = DialerLogic.parseCsv(csv)
        assertEquals(2, rows.size)
        assertEquals("Kumar, Ravi", rows[0]["customer_name"])
        assertEquals("said \"call later\"", rows[0]["remarks"])
        val map = DialerLogic.guessColumns(rows.first().keys.toList())
        assertEquals(mapOf("phone" to "mobile_no", "name" to "customer_name", "notes" to "remarks"), map)
        val mapped = DialerLogic.mapRows(rows, map)
        assertEquals(mapOf("phone" to "+447700900123", "name" to "Anna"), mapped[1])
        assertTrue(DialerLogic.mapRows(rows, emptyMap()).isEmpty())
    }

    @Test fun phoneRuleAndPreview() {
        assertTrue(DialerLogic.looksValid("098200 12345"))
        assertTrue(DialerLogic.looksValid("+91 98200 12345"))
        assertTrue(DialerLogic.looksValid("+447700900123"))
        assertFalse(DialerLogic.looksValid("12345"))
        assertFalse(DialerLogic.looksValid("5820012345"))
        val p = DialerLogic.preview(listOf(mapOf("phone" to "9820012345"), mapOf("phone" to "+919820012345"), mapOf("phone" to "123")))
        assertEquals(DialerLogic.Preview(invalid = 1, repeats = 1), p)
        assertEquals("100 numbers shared out now, the rest wait in the list and go out as people work.", DialerLogic.shareLine(500, 2, true, 50, 0))
        assertEquals("About 34 each.", DialerLogic.shareLine(100, 3, false, 0, 0))
    }

    @Test fun listFiltersAndProgress() {
        val a = DialerLogic.ListCard(1, "Expo", null, "Skyline", true, false, total = 100, untouched = 40, waiting = 100, interested = 3)
        val b = DialerLogic.ListCard(2, "CP list", "CP", null, false, false, total = 10, untouched = 0, waiting = 0, interested = 5)
        assertEquals(30, a.percent)
        assertTrue(b.finished)
        assertEquals(listOf(b), DialerLogic.filterLists(listOf(a, b), "", "", "done", ""))
        assertEquals(listOf(b, a), DialerLogic.filterLists(listOf(a, b), "", "", "", "interested"))
        assertEquals(listOf(a), DialerLogic.filterLists(listOf(a, b), "sky", "Skyline", "open", "left"))
        assertEquals(7, DialerLogic.available(listOf(Triple(1L, 3, 9), Triple(2L, 4, 4), Triple(3L, 8, 8)), setOf(1L, 2L)))
    }

    @Test fun permissionsRules() {
        assertEquals(listOf("lead.create", "ai.use"), PermissionsLogic.toggled(listOf("lead.create"), "ai.use", true))
        assertEquals(listOf("lead.create"), PermissionsLogic.toggled(listOf("lead.create"), "lead.create", true))
        assertEquals(emptyList<String>(), PermissionsLogic.toggled(listOf("lead.create"), "lead.create", false))
        assertFalse("admin" in PermissionsLogic.EDITABLE_ROLES)
        assertEquals(listOf("Workplace"), PermissionsLogic.search("bulletin").map { it.group })
        assertEquals(OpsDomain.PERMISSION_GROUPS.first { it.group == "Leads" }.items.size, PermissionsLogic.search("leads").first().items.size)
        val choices = PermissionsLogic.fromOverrides(listOf("ai.use" to false, "reports.view" to true))
        assertEquals(listOf("reports.view"), PermissionsLogic.pick(choices, PermissionsLogic.Choice.Allow))
        assertEquals(listOf("ai.use"), PermissionsLogic.pick(choices, PermissionsLogic.Choice.Deny))
        assertEquals(setOf("lead.create", "reports.view"), PermissionsLogic.effective(listOf("lead.create", "ai.use"), choices))
        assertEquals(40, OpsDomain.ACTIONS.size)
    }

    @Test fun costSheetParsingAndMoney() {
        val json = Json.parseToJsonElement(
            """{"lead":{"name":"Ravi Kumar"},"project":{"name":"Skyline","location":"Thane","rera_number":"P517"},
               "unit":{"tower":"B","number":"1203","floor":12,"configuration":"2 BHK","carpet_sqft":650},
               "lines":[{"label":"Unit price","amount":95.5},{"label":"Discount (2%)","amount":-1.91},{"label":"Agreement value","amount":93.59},{"label":"Stamp duty (6%)","amount":5.62}],
               "total":99.21,"missing":["GST"],"prepared_by":"Asha"}""",
        )
        val sheet = CostSheet.from(json)
        assertEquals("Tower B, 1203 (Floor 12)", sheet.unit)
        assertEquals("2 BHK, 650 sq ft carpet", sheet.configuration)
        assertEquals(4, sheet.lines.size)
        assertEquals("− ₹1,91,000", CostSheet.amount(-1.91))
        assertEquals("₹99,21,000", fullRupees(99.21))
        assertEquals("₹95,50,000", fullRupees(95.5))
        assertTrue(sheet.footnote.contains("Excludes GST.") && sheet.footnote.endsWith("Prepared by Asha."))
        assertEquals(listOf("one two", "three"), CostSheetPdf.wrap("one two three", 8))
    }

    @Test fun looseJsonReading() {
        val j = Json.parseToJsonElement("""{"a":1,"b":"0","c":true,"n":null,"arr":[1,2],"o":{"x":"y"}}""")
        assertTrue(j.b("a")); assertFalse(j.b("b")); assertTrue(j.b("c"))
        assertNull(j.s("n")); assertEquals(2, j["arr"].a.size); assertEquals("y", j["o"].s("x")); assertEquals(0, j.i("missing"))
    }
}
