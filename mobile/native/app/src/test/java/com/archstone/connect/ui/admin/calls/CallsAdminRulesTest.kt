package com.archstone.connect.ui.admin.calls

import com.archstone.connect.ui.admin.calls.CallsAdminRules.PhoneGroup
import com.archstone.connect.ui.admin.calls.CallsAdminRules.Tab
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallsAdminRulesTest {
    @Test fun tabsFollowPermissions() {
        assertEquals(emptyList<Tab>(), CallsAdminRules.tabs { false })
        assertEquals(listOf(Tab.Queue, Tab.Phones, Tab.Trash, Tab.Access), CallsAdminRules.tabs { true })
        assertEquals(listOf(Tab.Phones), CallsAdminRules.tabs { it == "calls.monitor" })
        assertEquals(listOf(Tab.Queue, Tab.Phones), CallsAdminRules.tabs { it == "recording.manage" })
        assertEquals(listOf(Tab.Trash), CallsAdminRules.tabs { it == "calls.delete" })
        assertEquals(listOf(Tab.Access), CallsAdminRules.tabs { it == "user.manage" })
    }

    @Test fun hourLabels() {
        assertEquals("12 am", CallsAdminRules.hourLabel(0))
        assertEquals("9 am", CallsAdminRules.hourLabel(9))
        assertEquals("12 noon", CallsAdminRules.hourLabel(12))
        assertEquals("9 pm", CallsAdminRules.hourLabel(21))
        assertEquals("12 midnight", CallsAdminRules.hourLabel(24))
    }

    @Test fun syncHoursMustEndLaterTheSameDay() {
        assertNull(CallsAdminRules.hoursProblem(false, 20, 3))
        assertNull(CallsAdminRules.hoursProblem(true, 9, 21))
        assertNull(CallsAdminRules.hoursProblem(true, 0, 24))
        assertTrue(CallsAdminRules.hoursProblem(true, 21, 9) != null)
        assertTrue(CallsAdminRules.hoursProblem(true, 9, 9) != null)
    }

    @Test fun numberRanges() {
        val ranges = CallsAdminRules.syncRanges(50)
        val ok = mapOf(
            "max_upload_mb" to "40", "sync_interval_minutes" to "15", "lookback_days" to "30", "min_app_version_code" to "0",
            "daily_call_target" to "50", "daily_talk_minutes_target" to "120", "retention_days" to "0", "offline_minutes" to "30",
        )
        assertNull(CallsAdminRules.rangeProblem(ok, ranges))
        assertTrue(CallsAdminRules.rangeProblem(ok + ("max_upload_mb" to "51"), ranges)!!.contains("1 to 50"))
        assertTrue(CallsAdminRules.rangeProblem(ok + ("sync_interval_minutes" to "10"), ranges) != null)
        assertTrue(CallsAdminRules.rangeProblem(ok + ("offline_minutes" to ""), ranges)!!.contains("whole number"))
        assertNull(CallsAdminRules.rangeProblem(mapOf("max_call_minutes" to "120", "max_minutes_per_day" to "60", "min_call_seconds" to "0"), CallsAdminRules.aiRanges))
        assertTrue(CallsAdminRules.rangeProblem(mapOf("max_call_minutes" to "121", "max_minutes_per_day" to "60", "min_call_seconds" to "0"), CallsAdminRules.aiRanges) != null)
    }

    @Test fun confirmLinesMatchTheWeb() {
        assertEquals(emptyList<String>(), CallsAdminRules.syncConfirmLines("crm_only", "crm_only", true, true, true, 0, 0))
        assertEquals(1, CallsAdminRules.syncConfirmLines("all", "crm_only", true, true, true, 0, 0).size)
        // Switching recordings off asks only for an admin who may switch it.
        assertEquals(1, CallsAdminRules.syncConfirmLines("crm_only", "crm_only", true, false, true, 0, 0).size)
        assertEquals(0, CallsAdminRules.syncConfirmLines("crm_only", "crm_only", false, false, true, 0, 0).size)
        // Shorter keeping time, or a first limit, deletes old recordings: confirm. Longer: no confirm.
        assertTrue(CallsAdminRules.syncConfirmLines("crm_only", "crm_only", true, true, true, 30, 90).single().contains("older than 30 days"))
        assertTrue(CallsAdminRules.syncConfirmLines("crm_only", "crm_only", true, true, true, 1, 0).single().contains("older than 1 day "))
        assertEquals(0, CallsAdminRules.syncConfirmLines("crm_only", "crm_only", true, true, true, 120, 90).size)
        assertEquals(3, CallsAdminRules.aiConfirmLines("auto", "manual", "60").size)
        assertEquals(0, CallsAdminRules.aiConfirmLines("auto", "auto", "60").size)
        assertEquals(0, CallsAdminRules.aiConfirmLines("manual", "off", "60").size)
    }

    @Test fun deleteWords() {
        assertEquals("12 recordings, 340 MB", CallsAdminRules.wordsFor(12, 0, 12, 0, 1, "340 MB", "recordings"))
        assertEquals("3 calls, with 2 recordings, 5.1 MB", CallsAdminRules.wordsFor(3, 3, 2, 0, 1, "5.1 MB", "calls"))
        assertEquals("1 call, 1 AI result", CallsAdminRules.wordsFor(1, 1, 0, 1, 0, "", "calls"))
        assertEquals("this phone, 4 calls, 2 recordings", CallsAdminRules.wordsFor(0, 4, 2, 0, 0, "", "phone"))
    }

    @Test fun phoneNames() {
        assertEquals("Samsung SM-A515F", CallsAdminRules.phoneName("SM-A515F", "samsung", "SM-A515F"))
        assertEquals("Ravi's phone · Samsung SM-A515F", CallsAdminRules.phoneName("Ravi's phone", "samsung", "SM-A515F"))
        assertEquals("Phone", CallsAdminRules.phoneName("", "", ""))
    }

    @Test fun phoneGroups() {
        assertTrue(CallsAdminRules.inGroup(PhoneGroup.InUse, "active", true, 0, 0))
        assertTrue(CallsAdminRules.inGroup(PhoneGroup.Offline, "active", false, 0, 0))
        assertFalse(CallsAdminRules.inGroup(PhoneGroup.Offline, "disabled", false, 0, 0))
        assertTrue(CallsAdminRules.inGroup(PhoneGroup.Waiting, "active", true, 2, 0))
        assertTrue(CallsAdminRules.inGroup(PhoneGroup.Failed, "active", true, 0, 1))
        assertTrue(CallsAdminRules.inGroup(PhoneGroup.Other, "unlinked", false, 0, 0))
        assertTrue(CallsAdminRules.inGroup(PhoneGroup.All, "signed_out", false, 0, 0))
    }

    @Test fun appVersionChecks() {
        assertTrue(CallsAdminRules.versionNameOk("2.0"))
        assertFalse(CallsAdminRules.versionNameOk(""))
        assertFalse(CallsAdminRules.versionNameOk("2.0/beta"))
        assertTrue(CallsAdminRules.versionCodeOk("8", 7))
        assertFalse(CallsAdminRules.versionCodeOk("7", 7))
        assertTrue(CallsAdminRules.versionCodeOk("1", null))
        assertFalse(CallsAdminRules.versionCodeOk("x", null))
    }

    @Test fun callWords() {
        assertEquals("Hidden number", CallsAdminRules.numberText(""))
        assertEquals("Outgoing, not answered", CallsAdminRules.callLabel("outgoing", "not_answered"))
        assertEquals("Missed", CallsAdminRules.callLabel("missed", ""))
        assertEquals("1m 05s", CallsAdminRules.callLength(65))
        assertEquals("Channel partner: ABC Realty", CallsAdminRules.contactWords("partner", "ABC Realty"))
    }

    @Test fun jsonReadsFlexibly() {
        val o = JsonObject(mapOf("a" to JsonPrimitive(1), "b" to JsonPrimitive("true"), "n" to JsonPrimitive(12.0), "s" to JsonPrimitive("x")))
        assertTrue(o.bool("a")); assertTrue(o.bool("b")); assertFalse(o.bool("missing"))
        assertEquals(12L, o.long("n")); assertEquals("x", o.str("s")); assertEquals("", o.str("missing"))
        assertEquals("{\"k\":[1,\"x\",null],\"m\":{\"t\":true}}", jsonOf("k" to listOf(1, "x", null), "m" to mapOf("t" to true)).toString())
        assertEquals("a=1&b=x+y", CallsAdminApi.q("a" to "1", "skip" to "", "b" to "x y"))
    }
}
