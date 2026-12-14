package com.archstone.connect.ui.admin.ai

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Domain.Tone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AiLogicTest {
    private fun j(s: String) = CrmJson.parseToJsonElement(s) as JsonObject

    @Test fun money_and_counts_match_the_web() {
        assertEquals("$0.0012", AiLogic.usd(0.00123))
        assertEquals("$12.50", AiLogic.usd(12.5))
        assertEquals("$0.0000", AiLogic.usd(null))
        assertEquals("12,34,567", AiLogic.count(1234567.0))
        assertEquals("999", AiLogic.count(999.0))
        assertEquals("1,000", AiLogic.count(1000.0))
        assertEquals("5", AiLogic.plain(5.0))
        assertEquals("0.5", AiLogic.plain(0.5))
    }

    @Test fun purposes_in_plain_words() {
        assertEquals("Answers", AiLogic.purposeLabel("converse"))
        assertEquals("Speech to text", AiLogic.purposeLabel("voice_stt"))
        assertEquals("Custom command #4", AiLogic.purposeLabel("cmd:4"))
        assertEquals("Custom command #4, tests", AiLogic.purposeLabel("cmd_test:4"))
        assertEquals("Other", AiLogic.purposeLabel(null))
    }

    @Test fun new_model_gets_the_dearest_prices() {
        val prices = j("""{"a":{"input":3,"output":15,"cache_read":0.3,"cache_write":3.75},"b":{"input":1,"output":20,"cache_read":0.1,"cache_write":1,"audio_input":7}}""")
        val d = AiLogic.dearest(prices)
        assertEquals(3.0, d.num("input"), 0.0)
        assertEquals(20.0, d.num("output"), 0.0)
        assertEquals(7.0, d.num("audio_input"), 0.0)
        assertTrue(AiLogic.validModelName("claude-sonnet-5-5"))
        assertFalse(AiLogic.validModelName("x"))
        assertFalse(AiLogic.validModelName("bad name"))
    }

    @Test fun voice_rules() {
        val ok = j("""{"assistant_name":"Archie","languages":["en"],"voice_hint":"Google","rate":1,"silence_seconds":2.5,"max_clip_seconds":30,"continuous_idle_seconds":60}""")
        assertEquals("", AiLogic.voiceProblem(ok))
        assertEquals("Give the assistant a name.", AiLogic.voiceProblem(ok.with("assistant_name", " ")))
        assertEquals("Speaking speed must be between 0.7 and 1.3.", AiLogic.voiceProblem(ok.with("rate", 1.5)))
        assertTrue(AiLogic.voiceProblem(ok.with("max_clip_seconds", 4)).startsWith("Longest clip"))
        assertTrue(AiLogic.voiceProblem(ok.with("voice_hint", "a<b")).startsWith("Use letters"))
        // At least one language stays on; the default follows the remaining ones.
        val two = ok.with("languages", jsonStrings(listOf("en", "hi"))).with("default_language", "hi")
        val one = AiLogic.toggleLang(two, "hi")
        assertEquals(listOf("en"), one.strings("languages"))
        assertEquals("en", one.str("default_language"))
        assertEquals(one, AiLogic.toggleLang(one, "en"))
        assertEquals(listOf("en", "mr"), AiLogic.toggleLang(one, "mr").strings("languages"))
    }

    @Test fun command_pills() {
        assertEquals(AiLogic.Pill("Off", Tone.Slate), AiLogic.commandPill(j("""{"status":"disabled","version":2}""")))
        assertEquals("Live", AiLogic.commandPill(j("""{"status":"published","version":2,"published_version":2}""")).label)
        assertEquals("Live · new version tested", AiLogic.commandPill(j("""{"status":"published","version":3,"published_version":2,"tested_version":3}""")).label)
        assertEquals("Changed, test again", AiLogic.commandPill(j("""{"status":"published","version":3,"published_version":2,"tested_version":2}""")).label)
        assertEquals("Draft · tested", AiLogic.commandPill(j("""{"status":"draft","version":1,"tested_version":1}""")).label)
        assertEquals("Draft", AiLogic.commandPill(j("""{"status":"draft","version":1,"tested_version":null}""")).label)
        assertTrue(AiLogic.neverLive(j("""{"published_version":null,"published":null}""")))
        assertFalse(AiLogic.neverLive(j("""{"published_version":1}""")))
    }

    @Test fun editor_round_trip_and_problems() {
        val saved = j(
            """{"name":"Morning","triggers":["good morning crm"],"description":"d","instructions":"","roles":["telecaller"],"output":"bullets","approval":"employee",
            "model":"fast","max_tool_calls":5,"max_changes":0,"max_minutes":5,"future_field":7,
            "steps":[{"kind":"lookup","tool":"get_hot_leads","args":{"limit":10},"label":"Hot"},{"kind":"ai","instructions":"Sum up","tools":["get_hot_leads","send_report"]}]}""",
        )
        val e = AiLogic.toEdit(AiLogic.parseDef(JsonPrimitive(saved.toString()))!!)
        assertEquals(2, e.steps.size)
        val (def, problem) = AiLogic.fromEdit(e, setOf("send_report"))
        assertNull(problem)
        def!!
        assertEquals(7, def.int("future_field"))
        val steps = def.a("steps")
        assertEquals(10, steps[0].o("args").int("limit"))
        // Changes per run 0: tools that change data are left out.
        assertEquals(listOf("get_hot_leads"), steps[1].strings("tools"))
        assertFalse(steps[1].has("label"))

        val broken = e.copy(steps = listOf(e.steps[0].copy(argsText = "{limit: 10"), e.steps[1]))
        assertEquals("Step 1: the details are not written correctly. Use the form {\"name\": \"value\"}.", AiLogic.fromEdit(broken, emptySet()).second)
        val array = e.copy(steps = listOf(e.steps[0].copy(argsText = "[1]"), e.steps[1]))
        assertEquals("Step 1: write the details as {\"name\": \"value\"}.", AiLogic.fromEdit(array, emptySet()).second)
    }

    @Test fun phrases() {
        assertEquals(listOf("good morning crm"), AiLogic.addPhrase(emptyList(), "  good   morning crm "))
        assertNull(AiLogic.addPhrase(emptyList(), "hi"))
        assertEquals(listOf("A b c"), AiLogic.addPhrase(listOf("A b c"), "a B C"))
        assertNull(AiLogic.addPhrase(listOf("a1a", "b2b", "c3c", "d4d", "e5e"), "f6f"))
    }

    @Test fun examples_are_valid_commands() {
        AiLogic.EXAMPLES.forEach { x ->
            val (def, problem) = AiLogic.fromEdit(x.make(), emptySet())
            assertNull(x.title, problem)
            assertEquals("ai", def!!.a("steps").last().str("kind"))
        }
    }

    @Test fun audit_dates_are_india_days() {
        val today = LocalDate.of(2026, 12, 14)
        assertEquals("2026-12-14" to "2026-12-14", AiLogic.auditDays("today", today))
        assertEquals("2026-12-08" to "2026-12-14", AiLogic.auditDays("last_7", today))
        assertEquals("2026-12-01" to "2026-12-31", AiLogic.auditDays("this_month", today))
        assertEquals("2026-11-01" to "2026-11-30", AiLogic.auditDays("last_month", today))
        assertEquals(null to null, AiLogic.auditDays("", today))
    }

    @Test fun audit_query_and_export_path() {
        val f = AiLogic.Filters(date = "yesterday", user = "7", q = "  hot leads ", status = "ok", tool = "get_hot_leads", channel = "voice")
        val q = AiLogic.auditQuery(f, listOf("tool", "status"), LocalDate.of(2026, 12, 14))
        assertEquals(listOf("from" to "2026-12-13", "to" to "2026-12-13", "user_id" to "7", "q" to "hot leads", "tool" to "get_hot_leads", "status" to "ok"), q)
        assertEquals(5, f.activeCount(listOf("tool", "status")))
        assertEquals(
            "ai/audit/export?from=2026-12-13&to=2026-12-13&user_id=7&q=hot+leads&tool=get_hot_leads&status=ok&view=tool_calls&format=csv",
            AiLogic.exportPath("tool_calls", q),
        )
        assertEquals("archstone-ai-cost-2026-12-14.csv", AiAdminApi.fileName("attachment; filename=\"archstone-ai-cost-2026-12-14.csv\""))
    }

    @Test fun audit_words() {
        assertEquals("opened an AI chat in AI Audit", AiLogic.actionSentence("ai.audit.view_conversation"))
        assertEquals("made a change through the AI assistant", AiLogic.actionSentence("ai.action.set_stage"))
        assertEquals("made a custom AI command live", AiLogic.actionSentence("ai.command.publish"))
        assertEquals("had a custom AI command fail", AiLogic.actionSentence("ai.job.failed"))
        assertEquals("ai something new", AiLogic.actionSentence("ai.something_new"))
        assertEquals(Tone.Ok, AiLogic.statusTone("done"))
        assertEquals(Tone.Danger, AiLogic.statusTone("invalid"))
        assertEquals(Tone.Warn, AiLogic.statusTone("stale"))
        assertEquals("kept for ever", AiLogic.keepAuditText(0))
        assertEquals("62 days (never less than 62 days)", AiLogic.keepAuditText(30))
        assertEquals("90 days", AiLogic.keepAuditText(90))
    }

    @Test fun loose_json_reading() {
        val o = j("""{"a":1,"b":"0","c":true,"d":"2.5","e":null,"f":[1,"x"]}""")
        assertTrue(o.bool("a"))
        assertFalse(o.bool("b"))
        assertTrue(o.bool("c"))
        assertEquals(2.5, o.num("d"), 0.0)
        assertNull(o.s("e"))
        assertFalse(o.has("e"))
        assertEquals(listOf("1", "x"), o.strings("f"))
        assertEquals("5", jnum(5.0).toString())
        assertEquals("0.25", jnum(0.25).toString())
    }
}
