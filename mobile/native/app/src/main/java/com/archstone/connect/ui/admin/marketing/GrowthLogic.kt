package com.archstone.connect.ui.admin.marketing

import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Pure rules of the growth pages, ported from web Marketing.tsx, Campaigns.tsx and LeadRouting.tsx. Unit-tested. */
object Growth {
    // ---------- Marketing AI ----------
    val BRAIN = mapOf("claude" to "Claude", "gemini" to "Gemini", "simulated" to "Sample answers", "rules" to "Fixed rules", "none" to "Not connected")
    val KIND = mapOf(
        "create_paused" to "Create in Meta, paused", "activate" to "Switch campaign on", "pause" to "Pause campaign",
        "budget" to "Change budget", "advice" to "Suggestion",
    )
    val AGENT_HEAD = mapOf(
        "director" to "Marketing Director", "audience" to "Audience Research", "strategist" to "Meta Ads Strategist",
        "creative" to "Creative", "builder" to "Campaign Builder",
    )
    val TABS = listOf("team" to "Team", "briefs" to "Campaign briefs", "approvals" to "Approvals", "results" to "Results", "reports" to "Reports", "knowledge" to "Knowledge")
    val PERIODS = listOf("1" to "Today", "7" to "Last 7 days", "30" to "Last 30 days")

    fun statusTone(s: String): Tone = when (s) {
        "planned", "done", "live" -> Tone.Ok
        "planning", "running" -> Tone.Brand
        "blocked", "failed" -> Tone.Danger
        "pending", "paused", "in_meta_paused" -> Tone.Warn
        else -> Tone.Slate
    }

    fun agentTone(uses: String, index: Int): Tone = when (uses) {
        "none" -> Tone.Danger
        "simulated" -> Tone.Warn
        else -> listOf(Tone.Brand, Tone.Accent, Tone.Violet, Tone.Gold)[index % 4]
    }

    fun agentRuns(runs: Int, lastAgo: String?): String =
        if (lastAgo == null) "Has not worked yet" else "Worked $runs time${if (runs == 1) "" else "s"}, last $lastAgo"

    fun kindTone(kind: String): Tone = if (kind == "activate" || kind == "budget") Tone.Danger else Tone.Warn

    fun issueBadge(level: String): Pair<String, Tone> = when (level) {
        "blocked" -> "Blocked" to Tone.Danger
        "fixed" -> "Fixed" to Tone.Ok
        else -> "Remember" to Tone.Warn
    }

    /** A brief can be (re)planned unless it is already in Meta or the team is working on it (web BriefView). */
    fun canPlan(briefStatus: String, planStatus: String?): Boolean =
        briefStatus != "planning" && (planStatus == null || planStatus in setOf("draft", "blocked"))

    data class BriefDraft(val projectId: String, val title: String, val goal: String, val budget: String, val days: String, val notes: String)

    /** Null when the brief can be sent, else the plain reason (web form's required/min/max rules). */
    fun briefProblem(d: BriefDraft): String? = when {
        d.projectId.isBlank() -> "Choose a project."
        d.title.trim().length !in 3..80 -> "Give the campaign a name of 3 to 80 letters."
        (d.budget.toDoubleOrNull() ?: 0.0) < 1000 -> "The budget must be at least ₹1,000."
        (d.days.toIntOrNull() ?: 0) !in 3..90 -> "Days must be between 3 and 90."
        else -> null
    }

    fun briefBody(d: BriefDraft): JsonObject = jsonOf(
        "project_id" to (d.projectId.toLongOrNull() ?: 0L), "title" to d.title.trim(), "goal" to d.goal.trim(),
        "budget_inr" to (d.budget.toDoubleOrNull() ?: 0.0), "days" to (d.days.toIntOrNull() ?: 0), "notes" to d.notes.trim(),
    )

    // ---------- Broadcasts ----------
    data class Status(val label: String, val tone: Tone)

    val BROADCAST_STATUS = mapOf(
        "draft" to Status("Draft", Tone.Slate), "pending_approval" to Status("Waiting for approval", Tone.Warn),
        "approved" to Status("Scheduled", Tone.Brand), "sending" to Status("Sending", Tone.Brand), "sent" to Status("Sent", Tone.Ok),
        "rejected" to Status("Rejected", Tone.Danger), "blocked" to Status("Blocked", Tone.Danger),
    )
    val TEMPLATE_STATUS = mapOf(
        "draft" to Status("Draft", Tone.Slate), "pending" to Status("Waiting for Meta", Tone.Warn),
        "approved" to Status("Approved", Tone.Ok), "rejected" to Status("Rejected", Tone.Danger),
    )
    val SORTS = listOf("" to "Newest first", "sent" to "Most sent", "read" to "Best read rate", "replied" to "Most replies", "bookings" to "Most bookings")
    val DATES = listOf("" to "Any time", "today" to "Today", "7d" to "Last 7 days", "30d" to "Last 30 days")
    val SOURCES = listOf("Website", "Meta Ads", "Google Ads", "WhatsApp", "99acres", "MagicBricks", "Housing.com", "Walk-in", "Referral", "Channel Partner", "Sheet Upload", "Manual")

    fun broadcastStatus(s: String): Status = BROADCAST_STATUS[s] ?: BROADCAST_STATUS.getValue("draft")
    fun templateStatus(s: String): Status = TEMPLATE_STATUS[s] ?: Status(s, Tone.Slate)

    data class BroadcastFilter(val q: String = "", val status: String = "", val project: String = "", val creator: String = "", val date: String = "", val sort: String = "") {
        val active get() = listOf(q, status, project, creator, date).count { it.isNotBlank() }
    }

    private fun matchesWords(q: String, vararg fields: String?): Boolean {
        val words = q.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = fields.filterNotNull().joinToString(" ").lowercase()
        return words.all { it in hay }
    }

    fun inDateRange(db: String?, preset: String, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (preset.isBlank()) return true
        val at = CrmTime.parse(db) ?: return false
        return when (preset) {
            "today" -> at.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()
            "7d" -> Duration.between(at, now).toDays() < 7
            "30d" -> Duration.between(at, now).toDays() < 30
            else -> true
        }
    }

    private fun ratio(c: JsonElement, k: String): Double { val t = c.num("total") ?: 0.0; return if (t > 0) (c.num(k) ?: 0.0) / t else 0.0 }

    fun filterBroadcasts(rows: List<JsonElement>, f: BroadcastFilter, now: Instant = Instant.now()): List<JsonElement> {
        val out = rows.filter { c ->
            matchesWords(f.q, c.str("name"), c.str("template_name"), c.strOrNull("project_name"), c.str("created_by_name")) &&
                (f.status.isBlank() || c.str("status") == f.status) &&
                (f.project.isBlank() || c.str("project_name") == f.project) &&
                (f.creator.isBlank() || c.str("created_by_name") == f.creator) &&
                inDateRange(c.strOrNull("scheduled_at") ?: c.strOrNull("created_at"), f.date, now)
        }
        return when (f.sort) {
            "sent" -> out.sortedByDescending { it.num("sent") ?: 0.0 }
            "read" -> out.sortedByDescending { ratio(it, "read") }
            "replied" -> out.sortedByDescending { it.num("replied") ?: 0.0 }
            "bookings" -> out.sortedByDescending { it.num("bookings") ?: 0.0 }
            else -> out
        }
    }

    fun sum(rows: List<JsonElement>, k: String): Long = rows.sumOf { it.num(k)?.toLong() ?: 0L }

    fun options(rows: List<JsonElement>, k: String): List<String> = rows.mapNotNull { it.strOrNull(k)?.takeIf { s -> s.isNotBlank() } }.distinct().sorted()

    data class Segment(
        val projectId: String = "", val stages: Set<String> = emptySet(), val sources: Set<String> = emptySet(),
        val temperature: Set<String> = emptySet(), val labels: Set<String> = emptySet(),
        val budgetMin: String = "", val budgetMax: String = "", val inactiveDays: String = "",
    )

    fun segmentBody(s: Segment): JsonObject = jsonOf(
        "project_id" to s.projectId.toLongOrNull(), "stages" to s.stages.toList(), "sources" to s.sources.toList(),
        "temperature" to s.temperature.toList(), "labels" to s.labels.toList(),
        "budget_min" to s.budgetMin.toDoubleOrNull(), "budget_max" to s.budgetMax.toDoubleOrNull(), "inactive_days" to s.inactiveDays.toIntOrNull(),
    )

    fun broadcastBody(name: String, templateId: String, seg: Segment, scheduledUtc: String?): JsonObject = jsonOf(
        "name" to name.trim(), "template_id" to (templateId.toLongOrNull() ?: 0L), "project_id" to seg.projectId.toLongOrNull(),
        "segment" to segmentBody(seg), "scheduled_at" to scheduledUtc,
    )

    /** "12 people will receive this, from 40 matched. Estimated cost ₹96." (web CampaignBuilder preview). */
    fun audienceLine(preview: JsonElement): String {
        val cost = preview.num("estimated_cost")
        return "${preview.long("eligible")} people will receive this, from ${preview.long("matched")} matched." + (cost?.let { " Estimated cost ${Fmt.inr(it)}." } ?: "")
    }

    fun excludedLines(preview: JsonElement): List<String> =
        (preview.field("excluded") as? JsonObject)?.entries?.map { (reason, n) -> "${(n as? JsonPrimitive)?.contentOrNull ?: n} left out: $reason" } ?: emptyList()

    // ---------- Templates ----------
    data class TemplateButton(val type: String = "QUICK_REPLY", val text: String = "", val value: String = "")
    data class TemplateDraft(
        val name: String = "", val category: String = "MARKETING", val language: String = "en", val body: String = "",
        val headerType: String = "NONE", val headerUrl: String = "", val buttons: List<TemplateButton> = emptyList(),
    )

    val NAME_RULE = Regex("^[a-z0-9_]{3,60}$")
    val CATEGORIES = listOf("MARKETING" to "Marketing", "UTILITY" to "Utility")
    val LANGUAGES = listOf("en" to "English", "hi" to "Hindi", "mr" to "Marathi")
    val HEADERS = listOf("NONE" to "None", "IMAGE" to "Image", "DOCUMENT" to "PDF document", "VIDEO" to "Video")
    val BUTTON_TYPES = listOf("QUICK_REPLY" to "Quick reply", "URL" to "Website", "PHONE_NUMBER" to "Call")

    fun parseButtons(raw: JsonElement?): List<TemplateButton> {
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonPrimitive -> raw.contentOrNull?.let { runCatching { com.archstone.connect.data.CrmJson.parseToJsonElement(it) as? JsonArray }.getOrNull() }
            else -> null
        } ?: return emptyList()
        return arr.map { TemplateButton(it.str("type").ifBlank { "QUICK_REPLY" }, it.str("text"), it.str("value")) }
    }

    fun templateDraft(t: JsonElement?): TemplateDraft = if (t == null) TemplateDraft() else TemplateDraft(
        t.str("name"), t.str("category").ifBlank { "MARKETING" }, t.str("language").ifBlank { "en" }, t.str("body"),
        t.str("header_type").ifBlank { "NONE" }, t.str("header_url"), parseButtons(t.field("buttons")),
    )

    /** The server's checks, said before sending (messaging.ts templateBody). Null when fine. */
    fun templateProblem(d: TemplateDraft): String? {
        if (!NAME_RULE.matches(d.name)) return "Use lowercase letters, numbers and underscores only (3 to 60)."
        if (d.body.trim().length !in 10..1024) return "The message needs 10 to 1024 characters."
        if (d.headerType != "NONE" && d.headerUrl.isBlank()) return "Add a link to the media."
        if (d.headerUrl.isNotBlank() && !d.headerUrl.startsWith("https://")) return "Media links must start with https://."
        if (d.buttons.size > 3) return "Use at most 3 buttons."
        for (b in d.buttons) {
            if (b.text.isBlank()) return "Every button needs a text."
            if (b.text.trim().length > 25) return "Button text can be 25 characters at most."
            if (b.type == "URL" && !b.value.startsWith("https://")) return "Website buttons need an https:// link."
            if (b.type == "PHONE_NUMBER" && !Regex("^\\+\\d{8,15}$").matches(b.value)) return "Call buttons need a number like +919876543210."
        }
        return null
    }

    fun templateBody(d: TemplateDraft): JsonObject = jsonOf(
        "name" to d.name, "category" to d.category, "language" to d.language, "body" to d.body,
        "header_type" to d.headerType, "header_url" to if (d.headerType == "NONE") "" else d.headerUrl,
        "buttons" to d.buttons.map { b -> if (b.type == "QUICK_REPLY") mapOf("type" to b.type, "text" to b.text.trim()) else mapOf("type" to b.type, "text" to b.text.trim(), "value" to b.value.trim()) },
    )

    fun mediaKind(headerType: String): String = when (headerType) { "IMAGE" -> "image"; "DOCUMENT" -> "document"; "VIDEO" -> "video"; else -> "" }

    data class TemplateFilter(val q: String = "", val status: String = "", val category: String = "", val language: String = "") {
        val active get() = listOf(q, status, category, language).count { it.isNotBlank() }
    }

    fun filterTemplates(rows: List<JsonElement>, f: TemplateFilter): List<JsonElement> = rows.filter { t ->
        matchesWords(f.q, t.str("name"), t.str("body")) &&
            (f.status.isBlank() || t.str("status") == f.status) &&
            (f.category.isBlank() || t.str("category") == f.category) &&
            (f.language.isBlank() || t.str("language") == f.language)
    }

    /** Web Templates checkStatus toast. */
    fun syncMessage(simulated: Boolean, changed: Long): String = when {
        simulated -> "Demo mode: nothing to check"
        changed > 0 -> "$changed template${if (changed > 1) "s" else ""} updated from Meta"
        else -> "Already up to date with Meta"
    }

    fun canSubmitTemplate(status: String) = status == "draft" || status == "rejected"

    // ---------- Lead routing ----------
    val MODES = listOf("round_robin" to "Take turns", "workload" to "Fewest open leads first")

    /** Shared leads: every new lead goes to several people. The server shows and takes these from an admin only. */
    val SHARE_MODES = listOf("selected" to "Everyone chosen gets the lead", "on_duty" to "All callers on duty get the lead")

    /** The choices of "How to share": the new ones for an admin while sharing is on, or when the mapping already has one. */
    fun modes(current: String, sharing: Boolean) = if (sharing || SHARE_MODES.any { it.first == current }) MODES + SHARE_MODES else MODES

    /** One person on a mapping that sends the lead to everyone chosen: their own project, and who is the main person. */
    data class RulePerson(val projectId: Long? = null, val main: Boolean = false)

    data class RuleDraft(
        val id: Long? = null, val name: String = "", val enabled: Boolean = true, val priority: String = "100",
        val source: String = "", val campaign: String = "", val adset: String = "", val ad: String = "", val form: String = "",
        val projectId: String = "", val userIds: Set<Long> = emptySet(), val mode: String = "round_robin",
        val people: Map<Long, RulePerson> = emptyMap(),
    ) {
        val canSave get() = name.trim().length >= 3 && (userIds.isNotEmpty() || mode == "on_duty")

        /** At most one main person: choosing another takes the mark off the first. */
        fun withMain(id: Long, on: Boolean) = copy(people = people.mapValues { it.value.copy(main = false) } + (id to (people[id] ?: RulePerson()).copy(main = on)))
        fun withProject(id: Long, project: Long?) = copy(people = people + (id to (people[id] ?: RulePerson()).copy(projectId = project)))
    }

    fun ruleDraft(r: JsonElement): RuleDraft = RuleDraft(
        id = r.num("id")?.toLong(), name = r.str("name"), enabled = r.flag("enabled"), priority = (r.num("priority")?.toLong() ?: 100L).toString(),
        source = r.str("match_source"), campaign = r.str("match_campaign"), adset = r.str("match_adset"), ad = r.str("match_ad"), form = r.str("match_form"),
        projectId = r.num("project_id")?.toLong()?.toString() ?: "", userIds = ruleUserIds(r), mode = r.str("mode").ifBlank { "round_robin" },
        people = r.list("people_projects").mapNotNull { p -> p.num("user_id")?.toLong()?.let { it to RulePerson(p.num("project_id")?.toLong(), p.flag("is_main")) } }.toMap(),
    )

    /** The server keeps user_ids as a JSON text; newer answers may send an array. */
    fun ruleUserIds(r: JsonElement): Set<Long> {
        val raw = r.field("user_ids")
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonPrimitive -> raw.contentOrNull?.let { runCatching { com.archstone.connect.data.CrmJson.parseToJsonElement(it) as? JsonArray }.getOrNull() }
            else -> null
        } ?: return emptySet()
        return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() }.toSet()
    }

    fun ruleBody(d: RuleDraft, enabled: Boolean = d.enabled): JsonObject = jsonOf(
        "name" to d.name.trim(), "enabled" to enabled, "priority" to (d.priority.toIntOrNull() ?: 100),
        "match_source" to d.source, "match_campaign" to d.campaign.trim(), "match_adset" to d.adset.trim(), "match_ad" to d.ad.trim(),
        "match_form" to d.form.trim(), "project_id" to d.projectId.toLongOrNull(), "user_ids" to d.userIds.sorted(), "mode" to d.mode,
    ).let { body ->
        // Left out for the old modes, so they send what they always did. Kept for this one, or saving would wipe each person's project.
        if (d.mode != "selected") body
        else JsonObject(body + jsonOf("people_projects" to d.people.filterKeys { it in d.userIds }.map { (id, p) -> mapOf("user_id" to id, "project_id" to p.projectId, "is_main" to p.main) }))
    }

    fun ruleMatchLine(r: JsonElement): String = listOfNotNull(
        r.str("match_source").ifBlank { null },
        r.str("match_campaign").ifBlank { null }?.let { "Campaign: $it" },
        r.str("match_adset").ifBlank { null }?.let { "Ad set: $it" },
        r.str("match_ad").ifBlank { null }?.let { "Ad: $it" },
        r.str("match_form").ifBlank { null }?.let { "Form: $it" },
    ).joinToString(" · ").ifBlank { "Every lead" }

    fun rulePeopleLine(r: JsonElement): String =
        if (r.str("mode") == "on_duty") "All callers on duty get the lead"
        else if (r.str("mode") == "selected") "Shared with: " + r.strings("people").joinToString(", ").ifBlank { "nobody" }
        else (if (r.str("mode") == "workload") "Fewest open leads" else "Takes turns") + ": " + r.strings("people").joinToString(", ").ifBlank { "nobody" }

    data class CampaignFilter(val q: String = "", val mapped: String = "", val source: String = "") {
        val active get() = listOf(q, mapped, source).count { it.isNotBlank() }
    }

    fun filterCampaigns(rows: List<JsonElement>, f: CampaignFilter): List<JsonElement> = rows.filter { c ->
        matchesWords(f.q, c.str("campaign"), c.strOrNull("rule")) &&
            (f.source.isBlank() || c.str("source") == f.source) &&
            (f.mapped.isBlank() || (f.mapped == "yes") == !c.strOrNull("rule").isNullOrBlank())
    }

    data class Health(val label: String, val value: String, val ok: Boolean?, val now: Double, val goal: Double)

    /** Meta feedback health lines (web Feedback `checks`). */
    fun feedbackHealth(stats: JsonElement?, target: String): List<Health> {
        val leads = stats.num("leads_30_days")
        val coverage = stats.num("coverage")
        val rate = stats.num("target_rate")
        return listOf(
            Health("Meta leads, last 30 days", "${leads?.toLong() ?: 0} (Meta asks for 200 or more)", if (leads == null || leads == 0.0) null else leads >= 200, leads ?: 0.0, 200.0),
            Health("Leads with outcomes sent", "${coverage?.let { trimNum(it) } ?: 0}% (Meta suggests 60% or more)", coverage?.let { it >= 60 }, coverage ?: 0.0, 60.0),
            Health("Leads reaching $target", "${rate?.let { trimNum(it) } ?: 0}% (Meta asks for 1% to 40%)", rate?.let { it in 1.0..40.0 }, rate ?: 0.0, 40.0),
        )
    }

    private fun trimNum(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    fun bookingShare(booked: Long, leads: Long): Int = if (leads <= 0) 0 else Math.round(booked * 100.0 / leads).toInt()
}
