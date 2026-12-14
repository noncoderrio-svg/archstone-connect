package com.archstone.connect.ui.admin.settings

import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt

/** The settings tabs, their groups and what is inside each, so the hub can list them and search finds fields. Pure. */
object SettingsCatalog {
    data class Tab(val name: String, val line: String, val adminOnly: Boolean = false, val owner: String = "P1", val words: List<String> = emptyList())
    data class Group(val label: String, val tabs: List<Tab>)
    data class Hit(val tab: Tab, val match: String?)

    const val FEATURES = "Features"
    const val MOBILE_APP = "Mobile app"
    const val RULES = "Rules"
    const val LABELS = "Labels"
    const val CALLS_AI = "Calls and AI"
    const val ALERTS = "Alerts"
    const val SOUNDS = "Sounds"
    const val WORKFLOWS = "Workflows"
    const val AUTOMATIONS = "Automations"
    const val REPORTS = "Reports"
    const val INTEGRATIONS = "Integrations"
    const val SECURITY = "Security"
    const val DELETED = "Deleted leads"
    const val AUDIT = "Audit log"

    /** Tabs drawn by another package: the hub hands them to SecurityTabs (P2) or CallsAiSettingsScreen (P4). */
    val SECURITY_TABS = setOf(INTEGRATIONS, SECURITY, DELETED, AUDIT)

    val GROUPS: List<Group> = listOf(
        Group("General", listOf(
            Tab(FEATURES, "Switch parts of the CRM on or off for everyone", adminOnly = true,
                words = listOf("feature switches", "turn off", "hide menu", "menu pins", "reset pins")),
            Tab(MOBILE_APP, "Android app file, download page and QR, iPhone link", adminOnly = true,
                words = listOf("apk", "upload app", "version", "what's new", "qr code", "download page", "testflight", "iphone")),
            Tab(RULES, "Response times, office hours, assignment, payment plan, lead scoring",
                words = listOf("first response", "sla", "hold time", "discount limit", "office hours", "assignment", "round robin", "quiet lead",
                    "auto-reassign", "follow-up nudge", "broadcast limit", "message cost", "pipeline stages", "hide phone numbers", "call result",
                    "record calls", "recording retention", "keep call recordings", "payment plan", "milestones", "lead scoring", "hot from", "warm from")),
            Tab(LABELS, "Labels staff pick on leads and WhatsApp chats", words = listOf("label colour", "tags")),
        )),
        Group("Alerts and automation", listOf(
            Tab(CALLS_AI, "Call sync, recordings and call AI", owner = "P4",
                words = listOf("call sync", "recording upload", "wi-fi", "call ai", "transcripts")),
            Tab(ALERTS, "Reminders, morning summary, quiet hours, spoken alerts",
                words = listOf("remind before due", "overdue", "escalate", "tell the manager", "morning summary", "quiet hours",
                    "whatsapp to staff", "spoken alerts", "read aloud", "menu pins", "reset pins")),
            Tab(SOUNDS, "Alert sounds, company volume and uploads",
                words = listOf("sound", "volume", "upload sound", "staff may change", "my sounds", "test sounds")),
            Tab(WORKFLOWS, "If this happens, do that, automatically",
                words = listOf("workflow rules", "trigger", "when", "then", "new rule", "send template")),
            Tab(AUTOMATIONS, "Automatic WhatsApp messages", words = listOf("automation", "template")),
            Tab(REPORTS, "Daily and weekly reports by email and WhatsApp",
                words = listOf("report schedule", "send at", "send me one now", "recent reports", "weekly report")),
        )),
        Group("Data and security", listOf(
            Tab(INTEGRATIONS, "Connections, which AI, Claude connector, Firebase, backup", owner = "P2",
                words = listOf("connections", "keys", "claude", "firebase", "backup", "ai provider")),
            Tab(SECURITY, "Two-factor, screenshot protection, sign-in history", owner = "P2",
                words = listOf("two-factor", "2fa", "screenshots", "watermark", "login history")),
            Tab(DELETED, "Find and restore deleted leads", owner = "P2", words = listOf("restore")),
            Tab(AUDIT, "Who changed what, and when", owner = "P2", words = listOf("audit", "history")),
        )),
    )

    val ALL: List<Tab> = GROUPS.flatMap { it.tabs }

    /** Features and Mobile app are for administrators only, like the web (`is_admin`). */
    fun visible(isAdmin: Boolean): List<Group> =
        GROUPS.map { g -> g.copy(tabs = g.tabs.filter { isAdmin || !it.adminOnly }) }.filter { it.tabs.isNotEmpty() }

    /** `?tab=Rules` on the web; also accepts "rules" or "mobile-app". Null when unknown or not allowed. */
    fun find(name: String?, isAdmin: Boolean): Tab? {
        val key = name?.trim()?.lowercase()?.replace('-', ' ')?.replace('_', ' ') ?: return null
        return visible(isAdmin).flatMap { it.tabs }.firstOrNull { it.name.lowercase() == key }
    }

    /** Search inside settings (contract F.3): a tab's name, its line, then the fields it holds. */
    fun search(query: String, isAdmin: Boolean): List<Hit> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return visible(isAdmin).flatMap { it.tabs }.mapNotNull { t ->
            when {
                q in t.name.lowercase() -> Hit(t, null)
                q in t.line.lowercase() -> Hit(t, null)
                else -> t.words.firstOrNull { q in it }?.let { Hit(t, it) }
            }
        }
    }
}

/** Feature switches: what changes on save, worked out like the web's FeatureSwitches. */
object FeatureLogic {
    data class Def(val key: String, val group: String, val label: String, val hint: String, val needs: String?)

    val GROUP_ORDER = listOf("Sales", "Money", "Growth", "Calls and AI", "Team and admin options")

    fun catalog(raw: List<JsonObject>): List<Def> = raw.map {
        Def(it.str("key"), it.str("group").ifBlank { "Team and admin options" }, it.str("label").ifBlank { it.str("key") }, it.str("hint"), it.str("needs").ifBlank { null })
    }

    fun grouped(defs: List<Def>): List<Pair<String, List<Def>>> {
        val known = GROUP_ORDER.map { g -> g to defs.filter { it.group == g } }
        val other = defs.filter { it.group !in GROUP_ORDER }.groupBy { it.group }.toList()
        return (known + other).filter { it.second.isNotEmpty() }
    }

    /** On only when its own switch is on and what it needs is on too. */
    fun live(values: Map<String, Boolean>, d: Def) = values[d.key] == true && (d.needs == null || values[d.needs] == true)

    fun changed(saved: Map<String, Boolean>, draft: Map<String, Boolean>, defs: List<Def>) = defs.any { (saved[it.key] == true) != (draft[it.key] == true) }

    data class Diff(val off: List<String>, val on: List<String>)

    fun diff(saved: Map<String, Boolean>, draft: Map<String, Boolean>, defs: List<Def>): Diff {
        fun name(d: Def) = if (d.needs != null && draft[d.key] == true && draft[d.needs] != true) "${d.label} (because ${defs.firstOrNull { it.key == d.needs }?.label ?: d.needs} is off)" else d.label
        return Diff(
            off = defs.filter { live(saved, it) && !live(draft, it) }.map(::name),
            on = defs.filter { !live(saved, it) && live(draft, it) }.map(::name),
        )
    }
}

/** Workflow rules: the summary line and the same checks as the server's workflowBody. */
object WorkflowLogic {
    val TRIGGERS = listOf("lead_created" to "A new lead arrives", "stage_changed" to "A lead moves to a stage", "lead_idle" to "A lead goes quiet")
    val ACTIONS = listOf(
        "create_task" to "Create a follow-up", "notify_owner" to "Alert the assigned person", "add_label" to "Add a label",
        "assign_owner" to "Assign to someone", "send_template" to "Send a WhatsApp template",
    )
    val SOURCES = listOf("Website", "Meta Ads", "Google Ads", "WhatsApp", "99acres", "MagicBricks", "Housing.com", "Walk-in", "Referral", "Channel Partner", "Sheet Upload", "Manual")
    val TEMPERATURES = listOf("Hot", "Warm", "Cold")

    fun summary(r: JsonObject): String {
        val c = r.obj("conditions")
        val whenText = when (r.str("trigger")) {
            "stage_changed" -> "moves to ${c.str("stage")}"
            "lead_idle" -> "quiet for ${c.int("days")} days"
            else -> "arrives"
        }
        val only = listOf(c.str("source"), c.str("temperature")).filter { it.isNotBlank() }.joinToString(", ")
        val action = ACTIONS.firstOrNull { it.first == r.str("action") }?.second?.lowercase() ?: r.str("action")
        return "When a lead $whenText${if (only.isNotEmpty()) " ($only)" else ""}: $action"
    }

    fun ranLine(r: JsonObject, friendly: (String) -> String): String {
        val n = r.int("runs")
        val last = r.str("last_run_at")
        return "Ran $n ${if (n == 1) "time" else "times"}${if (last.isNotBlank()) ", last ${friendly(last)}" else ""}"
    }

    /** The first problem in plain words, or null when the rule can be saved. */
    fun problem(r: JsonObject): String? {
        val c = r.obj("conditions")
        val f = r.obj("config")
        return when {
            r.str("name").trim().length < 3 -> "Give the rule a name of at least 3 letters."
            r.str("trigger") == "stage_changed" && c.str("stage").isBlank() -> "Choose which stage starts this rule."
            r.str("trigger") == "lead_idle" && (c.int("days") < 1 || c.int("days") > 365) -> "Choose how many quiet days start this rule (1 to 365)."
            r.str("action") == "add_label" && f.str("label").isBlank() -> "Complete the action details: which label."
            r.str("action") == "assign_owner" && f.long("user_id") == null -> "Complete the action details: who to assign to."
            r.str("action") == "send_template" && f.long("template_id") == null -> "Complete the action details: which template."
            else -> null
        }
    }
}

/** QR code from the server's /app/qr.svg (node "qrcode" output: one dark path of `M x y.5 h n` runs). */
object QrSvg {
    class Matrix(val size: Int, private val cells: BooleanArray) {
        operator fun get(x: Int, y: Int) = x in 0 until size && y in 0 until size && cells[y * size + x]
        val dark get() = cells.count { it }
    }

    fun parse(svg: String): Matrix? {
        val size = Regex("viewBox=\"0 0 (\\d+) (\\d+)\"").find(svg)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        // The dark modules are the path drawn with a stroke (the light one is a filled background).
        val d = Regex("<path[^>]*stroke=\"[^\"]*\"[^>]*d=\"([^\"]+)\"").find(svg)?.groupValues?.get(1)
            ?: Regex("<path[^>]*d=\"([^\"]+)\"[^>]*stroke=").find(svg)?.groupValues?.get(1) ?: return null
        val cells = BooleanArray(size * size)
        var x = 0f
        var y = 0f
        val tokens = Regex("([MmHhVvLl])([^MmHhVvLl]*)").findAll(d)
        for (t in tokens) {
            val nums = t.groupValues[2].trim().split(Regex("[ ,]+")).filter { it.isNotEmpty() }.mapNotNull { it.toFloatOrNull() }
            when (t.groupValues[1]) {
                "M" -> if (nums.size >= 2) { x = nums[0]; y = nums[1] }
                "m" -> if (nums.size >= 2) { x += nums[0]; y += nums[1] }
                "h" -> nums.firstOrNull()?.let { n -> fill(cells, size, x, y, n); x += n }
                "H" -> nums.firstOrNull()?.let { n -> fill(cells, size, x, y, n - x); x = n }
                "v" -> nums.firstOrNull()?.let { y += it }
                "V" -> nums.firstOrNull()?.let { y = it }
            }
        }
        return Matrix(size, cells)
    }

    private fun fill(cells: BooleanArray, size: Int, x: Float, y: Float, len: Float) {
        val row = kotlin.math.floor(y).toInt()
        if (row !in 0 until size) return
        val from = x.roundToInt()
        for (i in 0 until len.roundToInt()) {
            val col = from + i
            if (col in 0 until size) cells[row * size + col] = true
        }
    }
}

/** Small formatting shared by the tabs. */
object SettingsFormat {
    fun hour(h: Int): String = when (h) {
        0 -> "12 am"
        12 -> "12 noon"
        24 -> "12 midnight"
        else -> "${h % 12} ${if (h < 12) "am" else "pm"}"
    }

    fun mb(bytes: Long): String = if (bytes >= 1_073_741_824) String.format(java.util.Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
    else String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)

    fun kb(bytes: Long): String = "${maxOf(1L, (bytes / 1024.0).roundToInt().toLong())} KB"

    /** Payment plan: the total and a plain warning when it does not add up to 100. */
    fun planNote(percents: List<Double>): String? {
        val total = percents.sum()
        if (percents.isEmpty()) return null
        val t = if (total % 1.0 == 0.0) total.toInt().toString() else String.format(java.util.Locale.US, "%.1f", total)
        return if (kotlin.math.abs(total - 100.0) < 0.01) null else "Adds up to $t%. It should add up to 100%."
    }

    /** "Report is in your notifications, but email: failed" or "Report sent to you" (web ReportSchedule.sendNow). */
    fun sendNowMessage(runs: List<Pair<String, String>>): Pair<String, Boolean> {
        val failed = runs.filter { (channel, status) -> channel != "app" && status != "sent" && status != "simulated" }
        return if (failed.isEmpty()) "Report sent to you" to false
        else "Report is in your notifications, but " + failed.joinToString("; ") { (c, s) -> "${if (c == "email") "email" else "WhatsApp"}: $s" } to true
    }
}
