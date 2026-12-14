@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import com.archstone.connect.data.CrmTime
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Plain rules shared by the admin-security screens, ported from the web (AuditLog.tsx, Settings.tsx, SecurityAlerts.tsx). */
object SecurityLogic {
    val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    // ---------------- Audit log words (components/AuditLog.tsx) ----------------
    private val SENTENCES = mapOf(
        "call.recording_played" to "played a call recording",
        "call.dial" to "placed a call from the office line",
        "call.link" to "linked a call to a lead",
        "call.unlink" to "took a call off a lead",
        "call.note" to "added a note to a call",
        "recording.flag" to "flagged a recording",
        "recording.unflag" to "removed a flag from a recording",
        "recording.delete" to "deleted a recording",
        "recording.delete_parked" to "deleted a parked recording",
        "recording.transcript_read" to "read a call transcript",
        "permissions.role" to "changed what a role can do",
        "permissions.user" to "changed what one person can do",
        "lead.view" to "opened a lead",
        "lead.delete" to "deleted a lead",
        "lead.erase" to "erased a lead for good",
        "lead.export" to "exported leads",
        "lead.import" to "imported leads",
        "lead.reassign" to "reassigned a lead",
        "lead.merge" to "merged two leads",
        "lead.restore" to "restored a deleted lead",
        "lead.do_not_contact" to "changed the do-not-contact setting on a lead",
        "kyc.view" to "looked at KYC details",
        "kyc.update" to "updated KYC details",
        "document.view" to "opened a document",
        "document.upload" to "uploaded a document",
        "costsheet.view" to "opened a cost sheet",
        "conversation.view" to "read a WhatsApp chat in Monitor",
        "user.create" to "added a team member",
        "user.update" to "changed a team member",
        "user.reset_password" to "reset a password",
        "auth.password_changed" to "changed their password",
        "auth.failed" to "had a failed sign-in",
        "callsync.login" to "signed in on a phone for call sync",
        "callsync.login_failed" to "had a failed phone sign-in for call sync",
        "callsync.login_refused" to "was refused a phone sign-in for call sync",
        "callsync.device_disabled" to "turned off a company phone",
        "callsync.device_enabled" to "turned on a company phone",
        "callsync.device_reassigned" to "gave a company phone to someone else",
        "callsync.device_unlinked" to "unlinked a company phone",
        "backup.download" to "downloaded a backup",
        "report.export" to "exported a report",
        "booking.cancel" to "cancelled a booking",
        "payment.record" to "recorded a payment",
        "settings.update" to "changed a setting",
        "settings.features" to "changed the feature switches",
        "ai.converse" to "asked the AI assistant",
        "ai.settings" to "changed the AI settings",
        "ai.voice_settings" to "changed the AI voice settings",
        "ai.action.requested" to "asked for approval of an AI change",
        "ai.action.approved" to "approved an AI change",
        "ai.action.rejected" to "rejected an AI change",
        "ai.audit.view_conversation" to "opened an AI chat in AI Audit",
        "ai.audit.export" to "downloaded an AI Audit file",
        "ai.audit.purge" to "removed old AI logs",
    )
    private val AI_COMMAND = mapOf(
        "create" to "created a custom AI command", "save" to "changed a custom AI command", "update" to "changed a custom AI command",
        "publish" to "made a custom AI command live", "disable" to "switched off a custom AI command", "enable" to "switched on a custom AI command",
        "delete" to "deleted a custom AI command", "test" to "tested a custom AI command",
    )
    private val AI_JOB = mapOf(
        "start" to "started a custom AI command", "cancel" to "asked to stop a custom AI command", "done" to "finished a custom AI command",
        "failed" to "had a custom AI command fail", "cancelled" to "stopped a custom AI command",
    )
    private val AREAS = mapOf(
        "call" to "Calls", "recording" to "Recordings", "permissions" to "Permissions", "lead" to "Leads", "kyc" to "KYC", "document" to "Documents",
        "user" to "Team", "auth" to "Sign-in", "callsync" to "Phones", "backup" to "Backups", "report" to "Reports", "booking" to "Bookings",
        "payment" to "Payments", "settings" to "Settings", "erase" to "Erased data", "ai" to "AI",
    )
    private val SENSITIVE = Regex("^(call\\.recording_played|recording\\.|permissions\\.|lead\\.(delete|erase|export)|erase\\.|kyc\\.view|callsync\\.(login|device_)|backup\\.|report\\.export|auth\\.failed|user\\.reset_password|ai\\.audit\\.(view_conversation|export))")

    fun humanize(action: String) = action.replace('.', ' ').replace('_', ' ')

    fun actionSentence(action: String): String {
        SENTENCES[action]?.let { return it }
        if (action.startsWith("ai.action.")) return "made a change through the AI assistant"
        val m = Regex("^ai\\.(command|job)\\.(.+)$").find(action) ?: return humanize(action)
        val (kind, verb) = m.destructured
        return if (kind == "command") AI_COMMAND[verb] ?: "changed a custom AI command" else AI_JOB[verb] ?: "ran a custom AI command"
    }

    fun areaLabel(g: String) = AREAS[g] ?: g.replaceFirstChar { it.uppercase() }
    fun isSensitive(action: String) = SENSITIVE.containsMatchIn(action)

    // ---------------- Date periods (components/Filters.tsx DATE_PRESETS, India time) ----------------
    enum class Period(val label: String) {
        All("All time"), Today("Today"), Yesterday("Yesterday"), Last7("Last 7 days"), Last30("Last 30 days"),
        Last90("Last 90 days"), ThisMonth("This month"), LastMonth("Last month"),
    }

    /** [from, to) of a period in India time; nulls for "All time". */
    fun bounds(p: Period, now: Instant): Pair<Instant?, Instant?> {
        val today = now.atZone(IST).toLocalDate()
        fun at(d: LocalDate) = d.atStartOfDay(IST).toInstant()
        return when (p) {
            Period.All -> null to null
            Period.Today -> at(today) to at(today.plusDays(1))
            Period.Yesterday -> at(today.minusDays(1)) to at(today)
            Period.Last7 -> at(today.minusDays(6)) to at(today.plusDays(1))
            Period.Last30 -> at(today.minusDays(29)) to at(today.plusDays(1))
            Period.Last90 -> at(today.minusDays(89)) to at(today.plusDays(1))
            Period.ThisMonth -> at(today.withDayOfMonth(1)) to at(today.withDayOfMonth(1).plusMonths(1))
            Period.LastMonth -> at(today.withDayOfMonth(1).minusMonths(1)) to at(today.withDayOfMonth(1))
        }
    }

    fun inPeriod(stored: String?, p: Period, now: Instant): Boolean {
        if (p == Period.All) return true
        val t = CrmTime.parse(stored) ?: return false
        val (from, to) = bounds(p, now)
        return (from == null || !t.isBefore(from)) && (to == null || t.isBefore(to))
    }

    // ---------------- Times ----------------
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val FULL = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH)

    fun dayOf(stored: String?, zone: ZoneId = IST): String = CrmTime.parse(stored)?.let { DAY.format(it.atZone(zone)) } ?: ""
    fun timeOf(stored: String?, zone: ZoneId = IST): String = CrmTime.parse(stored)?.let { TIME.format(it.atZone(zone)).lowercase(Locale.ENGLISH) } ?: ""
    fun dateTime(stored: String?, zone: ZoneId = IST): String =
        CrmTime.parse(stored)?.let { FULL.format(it.atZone(zone)).replace("AM", "am").replace("PM", "pm") } ?: (stored ?: "")

    /** "5 min ago", as on the Security alerts page. */
    fun ago(stored: String?, now: Instant): String {
        val t = CrmTime.parse(stored) ?: return ""
        val m = Math.round(Duration.between(t, now).toMillis() / 60000.0)
        if (m < 1) return "just now"
        if (m < 60) return "$m min ago"
        val h = Math.round(m / 60.0)
        return if (h < 24) "$h h ago" else "${Math.round(h / 24.0)} d ago"
    }

    // ---------------- Backup + connection keys ----------------
    /** The first thing stopping a backup download, in plain words; null when it can go (Settings.tsx BackupCard). */
    fun backupProblem(password: String, passphrase: String, repeat: String): String? = when {
        password.isEmpty() -> "Enter your login password."
        passphrase.length < 12 -> "Your passphrase needs ${12 - passphrase.length} more characters."
        passphrase != repeat -> "The two passphrases do not match yet."
        else -> null
    }

    /** 48 hex characters, like the web's "Generate a key". */
    fun randomKey(rnd: SecureRandom = SecureRandom()): String = ByteArray(24).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    fun backupFileName(now: Instant): String = "archstone-connect-${now.atZone(java.time.ZoneOffset.UTC).toLocalDate()}.archstonebackup"

    // ---------------- Security alert rules (services/watch.ts limits) ----------------
    data class Range(val min: Int, val max: Int)

    /** The server's allowed range for each rule field (routes/admin.ts ruleBody). */
    fun range(rule: String, field: String): Range = when (field) {
        "minutes" -> Range(1, 1440)
        "start", "end" -> Range(0, 23)
        else -> when (rule) {
            "failed_logins" -> Range(2, 100)
            "mass_view" -> Range(5, 5000)
            "bulk_export" -> Range(1, 100)
            "recordings", "mass_change" -> Range(2, 1000)
            else -> Range(1, 5000)
        }
    }

    fun clamp(rule: String, field: String, text: String): Int {
        val r = range(rule, field)
        return (text.filter { it.isDigit() }.take(5).toIntOrNull() ?: r.min).coerceIn(r.min, r.max)
    }

    /** Brings every number of a rule into the server's allowed range before saving. */
    fun clampRule(rule: String, r: WatchRule): WatchRule {
        fun fix(field: String, v: Int?) = v?.let { range(rule, field).let { g -> it.coerceIn(g.min, g.max) } }
        return r.copy(limit = fix("limit", r.limit), minutes = fix("minutes", r.minutes), start = fix("start", r.start), end = fix("end", r.end))
    }

    fun limitText(key: String, r: WatchRule): String = when (key) {
        "failed_logins" -> "${r.limit} wrong passwords within ${r.minutes} minutes"
        "odd_hours" -> "between ${r.start}:00 and ${r.end}:00 India time"
        "mass_view" -> "${r.limit} leads opened within ${r.minutes} minutes"
        "bulk_export" -> "${r.limit} exports or backups within ${r.minutes} minutes"
        "recordings" -> "${r.limit} recordings played or downloaded within ${r.minutes} minutes"
        "mass_change" -> "${r.limit} leads or calls changed or deleted within ${r.minutes} minutes"
        "new_device" -> "a sign-in from a phone or browser not used before"
        "phone_tamper" -> "a company phone signed out or a sync permission removed"
        "screen_capture" -> "a screenshot or screen recording in the Android apps"
        else -> "unusual activity"
    }

    /** The order the server lists rules in (labels keep insertion order in JSON; this is a fallback). */
    val RULE_ORDER = listOf("failed_logins", "new_device", "odd_hours", "mass_view", "bulk_export", "recordings", "mass_change", "phone_tamper", "screen_capture")

    fun severityLabel(s: String) = when (s) { "high" -> "High"; "medium" -> "Medium"; else -> "Low" }

    /** `/leads/123` (optionally with more after it) -> 123, for opening the native lead screen. */
    fun leadIdFromLink(link: String?): Long? = link?.let { Regex("^/leads/(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    // ---------------- AI provider words ----------------
    fun aiWord(v: String?) = when (v) { "claude" -> "Claude"; "gemini" -> "Gemini"; "auto" -> "Automatic"; else -> "nothing" }
}
