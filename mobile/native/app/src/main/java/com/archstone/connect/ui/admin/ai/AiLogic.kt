package com.archstone.connect.ui.admin.ai

import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Domain.Tone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * The plain rules of the AI Command Center and AI Audit pages, ported from web/src/pages/AiCenter.tsx, AiAudit.tsx and
 * web/src/lib/commandEdit.ts. No Android here, so the JVM tests load it.
 */
object AiLogic {
    // ---------- Money and numbers ----------

    /** Dollars as the web shows them: 2 decimals from $1, else 4 (AI calls cost fractions of a cent). */
    fun usd(n: Double?): String {
        val v = n ?: 0.0
        return "$" + String.format(Locale.US, if (v >= 1) "%.2f" else "%.4f", v)
    }

    /** Indian grouping, as toLocaleString('en-IN'): 12,34,567. */
    fun count(n: Double?): String {
        val v = (n ?: 0.0).toLong()
        val neg = v < 0
        val s = kotlin.math.abs(v).toString()
        if (s.length <= 3) return (if (neg) "-" else "") + s
        val last3 = s.takeLast(3)
        val rest = s.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        return (if (neg) "-" else "") + rest + "," + last3
    }

    /** A number for a text box: no ".0" on whole numbers. */
    fun plain(v: Double): String = if (v == Math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()

    // ---------- Usage ----------

    private val PURPOSES = mapOf("converse" to "Answers", "voice_stt" to "Speech to text")

    /** A usage purpose in plain words; custom command runs are 'cmd:<id>' and their tests 'cmd_test:<id>'. */
    fun purposeLabel(p: String?): String {
        if (p.isNullOrEmpty()) return "Other"
        Regex("^(cmd|cmd_test):(\\d+)$").find(p)?.let { m ->
            return if (m.groupValues[1] == "cmd") "Custom command #${m.groupValues[2]}" else "Custom command #${m.groupValues[2]}, tests"
        }
        return PURPOSES[p] ?: p
    }

    val ACTION_COUNTS = listOf("proposed" to "Proposed", "done" to "Done", "failed" to "Failed", "cancelled" to "Cancelled")

    /** A new model starts at the dearest prices in the table, so it is never free by mistake. */
    fun dearest(prices: JsonObject): JsonObject {
        val all = prices.values.map { it.obj() }
        fun top(k: String) = all.maxOfOrNull { it.num(k) } ?: 0.0
        val audio = all.maxOfOrNull { it.d("audio_input") ?: it.num("input") } ?: 0.0
        return jsonOf(
            "input" to jnum(top("input")), "output" to jnum(top("output")), "cache_read" to jnum(top("cache_read")),
            "cache_write" to jnum(top("cache_write")), "audio_input" to jnum(audio),
        )
    }

    fun validModelName(name: String) = Regex("^[\\w.-]{2,60}$").matches(name)

    // ---------- Voice ----------

    val VOICE_LANGS = listOf("en", "hi", "mr")
    val LANG_NAMES = mapOf("en" to "English", "hi" to "Hindi", "mr" to "Marathi")

    /** A plain-words reason the voice settings cannot be saved, or "" when they are fine (web voiceProblem). */
    fun voiceProblem(v: JsonObject): String {
        val maxClip = v.num("max_clip_seconds")
        val idle = v.num("continuous_idle_seconds")
        val rate = v.num("rate", 1.0)
        val silence = v.num("silence_seconds", 2.5)
        return when {
            v.str("assistant_name").isBlank() -> "Give the assistant a name."
            v.strings("languages").isEmpty() -> "Keep at least one voice language."
            !Regex("^[\\w .()-]*$").matches(v.str("voice_hint").trim()) -> "Use letters, numbers, spaces, dots, brackets or dashes in the voice name."
            rate < 0.7 || rate > 1.3 -> "Speaking speed must be between 0.7 and 1.3."
            silence < 0.8 || silence > 5 -> "End-of-speech silence must be between 0.8 and 5 seconds."
            maxClip != Math.floor(maxClip) || maxClip < 5 || maxClip > 60 -> "Longest clip must be a whole number from 5 to 60 seconds."
            idle != Math.floor(idle) || idle < 10 || idle > 300 -> "Continuous mode timeout must be a whole number from 10 to 300 seconds."
            else -> ""
        }
    }

    /** Switching a voice language on or off; at least one stays, and the default follows (web toggleLang). */
    fun toggleLang(v: JsonObject, l: String): JsonObject {
        val langs = v.strings("languages")
        return if (l in langs) {
            if (langs.size == 1) return v
            val next = langs - l
            val def = v.str("default_language").takeIf { it in next } ?: next.first()
            v.with("languages", jsonStrings(next)).with("default_language", def)
        } else {
            v.with("languages", jsonStrings(VOICE_LANGS.filter { it == l || it in langs }))
        }
    }

    fun sttHint(engine: String) = when (engine) {
        "auto" -> "Phone speech for English and Hindi where the phone has it (fast, words show live); Gemini for Marathi and other devices."
        "gemini" -> "Needs a Gemini key. Works on every phone and browser; each clip costs a little (see Usage)."
        else -> "Free, but only where the phone or browser has speech recognition, and the audio is handled by Google."
    }

    // ---------- Commands ----------

    data class Pill(val label: String, val tone: Tone)

    private val JOB_TONE = mapOf(
        "queued" to Pill("Starting", Tone.Accent), "running" to Pill("Running", Tone.Accent), "awaiting_confirm" to Pill("Waiting for a Yes", Tone.Warn),
        "done" to Pill("Done", Tone.Ok), "failed" to Pill("Failed", Tone.Danger), "cancelled" to Pill("Stopped", Tone.Slate),
    )
    fun jobTone(status: String): Pill = JOB_TONE[status] ?: Pill(status, Tone.Slate)

    private val STEP_TONE = mapOf(
        "running" to Pill("Working", Tone.Accent), "done" to Pill("Done", Tone.Ok), "failed" to Pill("Failed", Tone.Danger), "skipped" to Pill("Skipped", Tone.Warn),
    )
    fun stepTone(status: String): Pill = STEP_TONE[status] ?: Pill(status, Tone.Slate)

    val JOB_ACTIVE = setOf("queued", "running", "awaiting_confirm")

    /** What the list says about a command: live, off, a draft, or changed since it went live. */
    fun commandPill(c: JsonObject): Pill {
        val status = c.str("status")
        val version = c.long("version")
        val tested = c.long("tested_version")
        if (status == "disabled") return Pill("Off", Tone.Slate)
        if (status == "published") {
            if (c.long("published_version") == version) return Pill("Live", Tone.Ok)
            return if (tested != null && tested == version) Pill("Live · new version tested", Tone.Accent) else Pill("Changed, test again", Tone.Warn)
        }
        return if (tested != null && tested == version) Pill("Draft · tested", Tone.Accent) else Pill("Draft", Tone.Slate)
    }
    fun passedTest(c: JsonObject) = c.long("tested_version") != null && c.long("tested_version") == c.long("version")
    fun isLive(c: JsonObject) = c.str("status") == "published" && c.long("published_version") == c.long("version")
    fun neverLive(c: JsonObject) = c.long("published_version") == null && !c.has("published")

    /** The command saved as a JSON string or an object. */
    fun parseDef(d: JsonElement?): JsonObject? = when (d) {
        is JsonObject -> d
        is JsonPrimitive -> if (d.isString) runCatching { CrmJson.parseToJsonElement(d.content) as? JsonObject }.getOrNull() else null
        else -> null
    }

    val OUTPUTS = listOf("short" to "Short answer", "bullets" to "Bullet points", "report" to "Short report", "spoken" to "Read aloud")
    const val DATE_WORDS = "Write it as {\"name\": \"value\"}. Date words: {{today}}, {{yesterday}}, {{tomorrow}}, {{days_ago:7}}, {{week_start}}, {{month_start}}. {{me}} is the person running the command."

    private val keys = AtomicLong(0)

    data class EditStep(
        val key: Long, val kind: String, val tool: String = "", val argsText: String = "{}", val instructions: String = "",
        val tools: List<String> = emptyList(), val label: String = "",
    )

    data class EditDef(
        val name: String = "", val triggers: List<String> = emptyList(), val description: String = "", val instructions: String = "",
        val roles: List<String> = emptyList(), val steps: List<EditStep> = listOf(aiStep("")), val output: String = "short",
        val approval: String = "employee", val model: String = "main", val maxToolCalls: Int = 5, val maxChanges: Int = 0, val maxMinutes: Int = 5,
        /** Fields of the saved command this app does not edit; sent back unchanged. */
        val extra: JsonObject = JsonObject(emptyMap()),
    )

    fun lookup(tool: String, args: JsonObject = JsonObject(emptyMap()), label: String = "") = EditStep(keys.incrementAndGet(), "lookup", tool = tool, argsText = args.toString(), label = label)
    fun aiStep(instructions: String, tools: List<String> = emptyList(), label: String = "") = EditStep(keys.incrementAndGet(), "ai", instructions = instructions, tools = tools, label = label)

    private val DEF_KEYS = setOf("name", "triggers", "description", "instructions", "roles", "steps", "output", "approval", "model", "max_tool_calls", "max_changes", "max_minutes")

    fun toEdit(d: JsonObject): EditDef = EditDef(
        name = d.str("name"), triggers = d.strings("triggers"), description = d.str("description"), instructions = d.str("instructions"),
        roles = d.strings("roles"),
        steps = d.a("steps").map { st ->
            if (st.str("kind") == "lookup") lookup(st.str("tool"), st.o("args"), st.str("label"))
            else aiStep(st.str("instructions"), st.strings("tools"), st.str("label"))
        }.ifEmpty { listOf(aiStep("")) },
        output = d.str("output", "short"), approval = d.str("approval", "employee"), model = d.str("model", "main"),
        maxToolCalls = d.int("max_tool_calls", 5), maxChanges = d.int("max_changes", 0), maxMinutes = d.int("max_minutes", 5),
        extra = JsonObject(d.filterKeys { it !in DEF_KEYS }),
    )

    /** Adds a phrase: 3+ letters, at most 5, no repeats (case ignored). Returns the new list, or null when not added. */
    fun addPhrase(list: List<String>, phrase: String): List<String>? {
        val p = phrase.trim().replace(Regex("\\s+"), " ")
        if (p.length < 3 || list.size >= 5) return null
        if (list.any { it.equals(p, ignoreCase = true) }) return list
        return list + p
    }

    /** The editor's text back into a command, or a plain-words problem (web fromEdit). */
    fun fromEdit(e: EditDef, writeTools: Set<String>): Pair<JsonObject?, String?> {
        val steps = mutableListOf<JsonElement>()
        e.steps.forEachIndexed { i, st ->
            val label = st.label.trim().takeIf { it.isNotEmpty() }
            if (st.kind == "ai") {
                val tools = if (e.maxChanges == 0) st.tools.filter { it !in writeTools } else st.tools
                val m = mutableMapOf<String, JsonElement>("kind" to JsonPrimitive("ai"), "instructions" to JsonPrimitive(st.instructions), "tools" to jsonStrings(tools))
                if (label != null) m["label"] = JsonPrimitive(label)
                steps += JsonObject(m)
            } else {
                val args = if (st.argsText.isBlank()) JsonObject(emptyMap()) else runCatching { CrmJson.parseToJsonElement(st.argsText.trim()) }.getOrNull()
                    ?: return null to "Step ${i + 1}: the details are not written correctly. Use the form {\"name\": \"value\"}."
                if (args !is JsonObject) return null to "Step ${i + 1}: write the details as {\"name\": \"value\"}."
                val m = mutableMapOf<String, JsonElement>("kind" to JsonPrimitive("lookup"), "tool" to JsonPrimitive(st.tool), "args" to args)
                if (label != null) m["label"] = JsonPrimitive(label)
                steps += JsonObject(m)
            }
        }
        val def = JsonObject(
            e.extra + mapOf(
                "name" to JsonPrimitive(e.name.trim()), "triggers" to jsonStrings(e.triggers), "description" to JsonPrimitive(e.description.trim()),
                "instructions" to JsonPrimitive(e.instructions), "roles" to jsonStrings(e.roles), "steps" to JsonArray(steps),
                "output" to JsonPrimitive(e.output), "approval" to JsonPrimitive(e.approval), "model" to JsonPrimitive(e.model),
                "max_tool_calls" to JsonPrimitive(e.maxToolCalls), "max_changes" to JsonPrimitive(e.maxChanges), "max_minutes" to JsonPrimitive(e.maxMinutes),
            ),
        )
        return def to null
    }

    private fun args(vararg p: Pair<String, Any>): JsonObject = JsonObject(p.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) })

    /** Starting points for "New command". Nothing is saved until the admin presses Save. */
    data class Example(val title: String, val about: String, val make: () -> EditDef)
    val EXAMPLES = listOf(
        Example("Morning sales summary", "Yesterday's and today's leads, hot leads, overdue follow-ups, today's visits and recent bookings.") {
            EditDef(
                name = "Morning sales summary", triggers = listOf("good morning crm"), model = "fast", output = "bullets",
                description = "Yesterday's and today's leads, hot leads, overdue follow-ups, today's visits and recent bookings.",
                steps = listOf(
                    lookup("search_leads", args("created_from" to "{{yesterday}}", "created_to" to "{{yesterday}}", "limit" to 1), "Yesterday's leads"),
                    lookup("search_leads", args("created_from" to "{{today}}", "created_to" to "{{today}}", "limit" to 1), "Today's new leads"),
                    lookup("get_hot_leads", args("limit" to 10), "Hot leads"),
                    lookup("get_followups", args("view" to "overdue", "limit" to 10), "Overdue follow-ups"),
                    lookup("get_site_visits", args("from" to "{{today}}", "to" to "{{today}}"), "Today's site visits"),
                    lookup("get_bookings", args("from" to "{{yesterday}}", "to" to "{{today}}", "limit" to 10), "Recent bookings"),
                    aiStep("Summarise the numbers and list the 3 most urgent actions.", emptyList(), "Summary"),
                ),
            )
        },
        Example("CP recovery", "Picks a CP call list and shares a fair batch with the telecallers. An admin approves it.") {
            EditDef(
                name = "CP recovery", triggers = listOf("start cp recovery"), approval = "admin", maxChanges = 1,
                description = "Picks a CP call list and shares a fair batch with the telecallers. An admin approves it.",
                steps = listOf(
                    lookup("list_call_lists", JsonObject(emptyMap()), "Call lists"),
                    lookup("list_staff", args("role" to "telecaller"), "Telecallers"),
                    aiStep(
                        "Pick the CP list with the most waiting numbers and prepare a fair batch for the available telecallers. Ask which list if it is unclear.",
                        listOf("list_call_lists", "list_staff", "distribute_call_list_batch"), "Prepare the batch",
                    ),
                ),
            )
        },
        Example("Report to my manager", "Prepares today's report for your manager. You say Yes before it is sent.") {
            EditDef(
                name = "Report to my manager", triggers = listOf("send today's report to my manager"), maxChanges = 1,
                description = "Prepares today's report for your manager. You say Yes before it is sent.",
                steps = listOf(
                    lookup("report_summary", args("days" to 1), "Today's numbers"),
                    aiStep("Prepare to send the daily report to my manager.", listOf("send_report"), "Send the report"),
                ),
            )
        },
    )

    // ---------- Audit ----------

    enum class AuditTab(val key: String, val label: String) {
        Chats("chats", "Chats"), Tools("tools", "Tool calls"), Failures("failures", "Failures"), Approvals("approvals", "Approvals"),
        Changes("changes", "Admin changes"), Cost("cost", "Cost"), Keep("keep", "Keep data"),
    }

    /** The list behind a tab: its path after /ai/audit/, its export view, its extra filters and the noun for counts. */
    data class ListSpec(val path: String, val view: String, val extra: List<String>, val noun: String)
    val SPECS = mapOf(
        AuditTab.Chats to ListSpec("conversations", "conversations", listOf("channel"), "chats"),
        AuditTab.Tools to ListSpec("tool-calls", "tool_calls", listOf("tool", "status"), "tool calls"),
        AuditTab.Failures to ListSpec("failures", "failures", listOf("kind"), "failures"),
        AuditTab.Approvals to ListSpec("approvals", "approvals", listOf("status"), "cards"),
        AuditTab.Changes to ListSpec("changes", "changes", emptyList(), "changes"),
    )

    val DATE_PRESETS = listOf(
        "today" to "Today", "yesterday" to "Yesterday", "last_7" to "Last 7 days", "last_30" to "Last 30 days",
        "last_90" to "Last 90 days", "this_month" to "This month", "last_month" to "Last month",
    )
    val CHANNELS = listOf("voice" to "Spoken", "text" to "Typed")
    val TOOL_STATUSES = listOf("ok" to "Done", "proposed" to "Card made", "denied" to "Refused", "invalid" to "Bad request", "error" to "Error", "failed" to "Failed")
    val FAILURE_KINDS = listOf("job" to "Command run", "action" to "Change card", "tool" to "Tool call", "usage" to "AI call")
    val APPROVAL_STATUSES = listOf(
        "awaiting_approval" to "Waiting for an admin", "running" to "Running", "done" to "Done", "failed" to "Failed",
        "rejected" to "Rejected", "expired" to "Expired", "cancelled" to "Cancelled",
    )
    val COST_PERIODS = listOf("7" to "7 days", "30" to "30 days", "90" to "90 days", "366" to "1 year")
    val TABLE_NAMES = mapOf(
        "ai_conversations" to "Chats", "ai_messages" to "Chat words", "ai_tool_calls" to "Tool calls", "ai_usage" to "AI calls and cost",
        "ai_pending_actions" to "Change cards", "ai_jobs" to "Command runs",
    )

    /** India days (YYYY-MM-DD) for a date preset, as the server expects them; [today] is today in India. */
    fun auditDays(preset: String, today: LocalDate): Pair<String?, String?> {
        fun p(a: LocalDate, b: LocalDate) = a.toString() to b.toString()
        return when (preset) {
            "today" -> p(today, today)
            "yesterday" -> p(today.minusDays(1), today.minusDays(1))
            "last_7" -> p(today.minusDays(6), today)
            "last_30" -> p(today.minusDays(29), today)
            "last_90" -> p(today.minusDays(89), today)
            "this_month" -> p(today.withDayOfMonth(1), today.withDayOfMonth(today.lengthOfMonth()))
            "last_month" -> today.minusMonths(1).let { p(it.withDayOfMonth(1), it.withDayOfMonth(it.lengthOfMonth())) }
            else -> null to null
        }
    }

    data class Filters(
        val date: String = "", val user: String = "", val q: String = "", val status: String = "", val tool: String = "",
        val channel: String = "", val kind: String = "",
    ) {
        fun value(k: String) = when (k) { "status" -> status; "tool" -> tool; "channel" -> channel; "kind" -> kind; else -> "" }
        fun activeCount(extra: List<String>) = listOf(date, user, q.trim()).count { it.isNotEmpty() } + extra.count { value(it).isNotEmpty() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** The query string for a list and its CSV download: the same filters for both (web queryFor). */
    fun auditQuery(f: Filters, extra: List<String>, today: LocalDate): List<Pair<String, String>> {
        val q = mutableListOf<Pair<String, String>>()
        val (from, to) = auditDays(f.date, today)
        if (from != null) q += "from" to from
        if (to != null) q += "to" to to
        if (f.user.isNotEmpty()) q += "user_id" to f.user
        if (f.q.isNotBlank()) q += "q" to f.q.trim().take(100)
        for (k in extra) f.value(k).takeIf { it.isNotEmpty() }?.let { q += k to it }
        return q
    }

    fun queryString(q: List<Pair<String, String>>): String = q.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    fun exportPath(view: String, q: List<Pair<String, String>>): String =
        "ai/audit/export?" + queryString(q + listOf("view" to view, "format" to "csv"))

    /** Badge colours of a record status (web STATUS_TONE). */
    fun statusTone(s: String): Tone = when (s) {
        "ok", "done" -> Tone.Ok
        "proposed", "pending", "awaiting_approval", "running" -> Tone.Accent
        "denied", "rejected", "stale" -> Tone.Warn
        "error", "invalid", "failed" -> Tone.Danger
        else -> Tone.Slate
    }

    /** Tool call status in the Usage card (web tone for recent tool calls). */
    fun toolCallTone(s: String): Tone = when (s) {
        "ok", "done" -> Tone.Ok
        "proposed" -> Tone.Accent
        "denied" -> Tone.Warn
        else -> Tone.Danger
    }

    private val SENTENCES = mapOf(
        "ai.converse" to "asked the AI assistant", "ai.settings" to "changed the AI settings", "ai.voice_settings" to "changed the AI voice settings",
        "ai.action.requested" to "asked for approval of an AI change", "ai.action.approved" to "approved an AI change",
        "ai.action.rejected" to "rejected an AI change", "ai.audit.view_conversation" to "opened an AI chat in AI Audit",
        "ai.audit.export" to "downloaded an AI Audit file", "ai.audit.purge" to "removed old AI logs",
    )
    private val COMMAND_WORDS = mapOf(
        "create" to "created a custom AI command", "save" to "changed a custom AI command", "update" to "changed a custom AI command",
        "publish" to "made a custom AI command live", "disable" to "switched off a custom AI command", "enable" to "switched on a custom AI command",
        "delete" to "deleted a custom AI command", "test" to "tested a custom AI command",
    )
    private val JOB_WORDS = mapOf(
        "start" to "started a custom AI command", "cancel" to "asked to stop a custom AI command", "done" to "finished a custom AI command",
        "failed" to "had a custom AI command fail", "cancelled" to "stopped a custom AI command",
    )

    /** Plain words for an AI audit action (web actionSentence for the ai.* actions). */
    fun actionSentence(action: String): String {
        SENTENCES[action]?.let { return it }
        if (action.startsWith("ai.action.")) return "made a change through the AI assistant"
        Regex("^ai\\.(command|job)\\.(.+)$").find(action)?.let { m ->
            val words = if (m.groupValues[1] == "command") COMMAND_WORDS else JOB_WORDS
            words[m.groupValues[2]]?.let { return it }
        }
        return action.replace(Regex("[._]"), " ")
    }

    /** "Tool calls and cost logs" keep time, as the Keep tab says it. */
    fun keepAuditText(days: Int): String = if (days > 0) "${count(maxOf(days, 62).toDouble())} days" + (if (days < 62) " (never less than 62 days)" else "") else "kept for ever"

    /** CSV text shared as a message is cut at this size; bigger files are saved instead. */
    const val SHARE_LIMIT = 400_000
}
