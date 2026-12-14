package com.archstone.connect.admin.settings

import com.archstone.connect.ui.admin.settings.FeatureLogic
import com.archstone.connect.ui.admin.settings.QrSvg
import com.archstone.connect.ui.admin.settings.SettingsCatalog
import com.archstone.connect.ui.admin.settings.SettingsFormat
import com.archstone.connect.ui.admin.settings.WorkflowLogic
import com.archstone.connect.ui.admin.settings.alertsProblem
import com.archstone.connect.ui.admin.settings.automationBody
import com.archstone.connect.ui.admin.settings.ruleBody
import com.archstone.connect.ui.admin.settings.rulesProblem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLogicTest {
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test fun hubHidesAdminTabsForManagers() {
        val names = SettingsCatalog.visible(isAdmin = false).flatMap { g -> g.tabs.map { it.name } }
        assertFalse("Features" in names)
        assertFalse("Mobile app" in names)
        assertTrue("Rules" in names && "Audit log" in names)
        assertEquals(14, SettingsCatalog.visible(isAdmin = true).sumOf { it.tabs.size })
        assertEquals(listOf("General", "Alerts and automation", "Data and security"), SettingsCatalog.visible(true).map { it.label })
    }

    @Test fun deepLinkFindsTabAndRespectsAdminGate() {
        assertEquals("Mobile app", SettingsCatalog.find("mobile-app", isAdmin = true)?.name)
        assertEquals("Rules", SettingsCatalog.find("Rules", isAdmin = false)?.name)
        assertNull(SettingsCatalog.find("Features", isAdmin = false))
        assertNull(SettingsCatalog.find("nope", isAdmin = true))
        assertNull(SettingsCatalog.find(null, isAdmin = true))
    }

    @Test fun searchFindsFieldsInsideTabs() {
        assertEquals("Alerts", SettingsCatalog.search("quiet hours", true).first().tab.name)
        assertTrue(SettingsCatalog.search("milestones", true).any { it.tab.name == "Rules" && it.match == "milestones" })
        assertTrue(SettingsCatalog.search("apk", false).isEmpty())
        assertTrue(SettingsCatalog.search("  ", true).isEmpty())
    }

    @Test fun featureDiffNamesWhatChangesIncludingDependants() {
        val defs = listOf(
            FeatureLogic.Def("bookings", "Money", "Bookings", "", null),
            FeatureLogic.Def("payments", "Money", "Payment follow-up", "", "bookings"),
            FeatureLogic.Def("visits", "Sales", "Site visits", "", null),
        )
        val saved = mapOf("bookings" to true, "payments" to true, "visits" to false)
        val draft = mapOf("bookings" to false, "payments" to true, "visits" to true)
        val d = FeatureLogic.diff(saved, draft, defs)
        assertEquals(listOf("Bookings", "Payment follow-up (because Bookings is off)"), d.off)
        assertEquals(listOf("Site visits"), d.on)
        assertTrue(FeatureLogic.changed(saved, draft, defs))
        assertFalse(FeatureLogic.changed(saved, saved, defs))
        assertEquals(listOf("Sales", "Money"), FeatureLogic.grouped(defs).map { it.first })
    }

    @Test fun workflowSummaryAndChecksMatchTheServer() {
        val r = obj("""{"name":"Call Meta leads","trigger":"stage_changed","conditions":{"stage":"Qualified","source":"Meta Ads"},"action":"create_task","config":{},"enabled":1,"runs":1,"last_run_at":null}""")
        assertEquals("When a lead moves to Qualified (Meta Ads): create a follow-up", WorkflowLogic.summary(r))
        assertEquals("Ran 1 time", WorkflowLogic.ranLine(r) { it })
        assertNull(WorkflowLogic.problem(r))
        assertNotNull(WorkflowLogic.problem(obj("""{"name":"ab","trigger":"lead_created","action":"create_task"}""")))
        assertNotNull(WorkflowLogic.problem(obj("""{"name":"Quiet","trigger":"lead_idle","conditions":{},"action":"create_task"}""")))
        assertNotNull(WorkflowLogic.problem(obj("""{"name":"Label","trigger":"lead_created","action":"add_label","config":{}}""")))
        val body = ruleBody(obj("""{"id":4,"runs":3,"name":" X rule ","enabled":1,"trigger":"lead_created","conditions":{"source":""},"action":"notify_owner","config":{"text":"Hi"}}"""))
        assertEquals(setOf("name", "enabled", "trigger", "conditions", "action", "config"), body.keys)
        assertEquals("X rule", body["name"].toString().trim('"'))
        assertEquals("true", body["enabled"].toString())
        assertTrue(body["conditions"]!!.jsonObject.isEmpty())
    }

    @Test fun rulesAndAlertsRangesFollowTheServer() {
        val ok = obj("""{"sla_minutes":15,"hold_hours":48,"discount_limit_percent":5,"business_hours":{"start":9,"end":19},"inactive_alert_days":3,
            "auto_reassign_days":0,"drip_wait_days":3,"wa_daily_limit":1000,"wa_cost_per_message":null,"custom_stages":["Hold"],"payment_plan":[{"label":"Booking","percent":10}]}""")
        assertNull(rulesProblem(ok))
        assertNotNull(rulesProblem(ok.toMutableMap().apply { put("sla_minutes", Json.parseToJsonElement("0")) }.let(::JsonObject)))
        assertNotNull(rulesProblem(ok.toMutableMap().apply { put("custom_stages", Json.parseToJsonElement("[\"A\"]")) }.let(::JsonObject)))
        val alerts = obj("""{"reminder_minutes":10,"overdue_repeat_minutes":60,"overdue_max_alerts":3,"escalate_after_minutes":0}""")
        assertNull(alertsProblem(alerts))
        assertNotNull(alertsProblem(obj("""{"reminder_minutes":10,"overdue_repeat_minutes":5,"overdue_max_alerts":3,"escalate_after_minutes":0}""")))
    }

    @Test fun qrPathFromServerSvgIsDrawnCellByCell() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 5 5" shape-rendering="crispEdges"><path fill="#ffffff" d="M0 0h5v5H0z"/><path stroke="#1b1f27" d="M1 1.5h3m-3 1h1m2 0h1M2 3.5h1"/></svg>"""
        val m = QrSvg.parse(svg)!!
        assertEquals(5, m.size)
        assertTrue(m[1, 1] && m[2, 1] && m[3, 1])
        assertTrue(m[1, 2] && !m[2, 2] && !m[3, 2] && m[4, 2])
        assertTrue(m[2, 3])
        assertEquals(6, m.dark)
        assertNull(QrSvg.parse("<svg></svg>"))
    }

    @Test fun formatsMatchTheWeb() {
        assertEquals("12 am", SettingsFormat.hour(0))
        assertEquals("12 noon", SettingsFormat.hour(12))
        assertEquals("7 pm", SettingsFormat.hour(19))
        assertEquals("1.5 MB", SettingsFormat.mb(1_572_864))
        assertNull(SettingsFormat.planNote(listOf(10.0, 90.0)))
        assertEquals("Adds up to 95%. It should add up to 100%.", SettingsFormat.planNote(listOf(10.0, 85.0)))
        assertEquals("Report sent to you" to false, SettingsFormat.sendNowMessage(listOf("app" to "sent", "whatsapp" to "simulated")))
        assertEquals("Report is in your notifications, but email: failed", SettingsFormat.sendNowMessage(listOf("email" to "failed")).first)
        assertEquals("""{"enabled":true,"template_id":null}""", automationBody(true, null).toString())
    }
}
