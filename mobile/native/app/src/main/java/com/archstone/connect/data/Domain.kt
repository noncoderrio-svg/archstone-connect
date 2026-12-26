package com.archstone.connect.data

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The CRM's shared lists (REPO/shared/domain.ts) and small rules the native screens use. All pure, all tested. */
object Domain {
    val STAGES = listOf(
        "Not Contacted", "Contacted", "Qualified", "Site Visit Scheduled", "Site Visit Done", "Working Deal", "Booked",
        "Future Prospect", "Did Not Respond", "Unqualified", "Lost",
    )
    val DISPOSITIONS = listOf(
        "Connected", "Interested", "Not Reachable", "Busy", "Call Back", "Tentative", "Low Budget", "Broker",
        "Not To Pitch", "Not Interested", "Wrong Number", "Qualified",
    )
    val LOST_REASONS = listOf("Budget mismatch", "Location mismatch", "Bought elsewhere", "Not responding", "Plan postponed", "Other")
    val TEMPERATURES = listOf("Hot", "Warm", "Cold")

    /** Lead page follow-up types (web TaskModal). The server takes any 2-30 characters. */
    val TASK_TYPES = listOf("Call back", "Send WhatsApp", "Send cost sheet", "Meeting", "Email")

    /** A call result that can't be saved without a follow-up time (web Dialer NEEDS_FOLLOW_UP). */
    val NEEDS_FOLLOW_UP = setOf("Call Back", "Busy", "Tentative")

    /** Results where the person spoke to the customer, so the call's length is sent. */
    val CONNECTED = setOf("Connected", "Qualified", "Call Back", "Not Interested")

    const val ISTZ = "Asia/Kolkata"
    val IST: ZoneId = ZoneId.of(ISTZ)

    fun needsFollowUp(disposition: String?) = disposition in NEEDS_FOLLOW_UP
    fun sendsDuration(disposition: String?) = disposition in CONNECTED

    /** Web `lakhs()`: 150 → "₹1.5 Cr", 85 → "₹85 L". */
    fun lakhs(v: Double?): String? {
        if (v == null || v <= 0) return null
        fun trim(d: Double) = String.format(Locale.US, "%.2f", d).trimEnd('0').trimEnd('.')
        return if (v >= 100) "₹${trim(v / 100)} Cr" else "₹${trim(v)} L"
    }

    fun greeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    fun initials(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "?"
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> (parts[0].take(1) + parts.last().take(1)).uppercase()
        }
    }

    // ---- Phones ----

    fun digits(phone: String?) = phone.orEmpty().filter { it.isDigit() }

    /**
     * An Indian mobile number the way people read it: "+919820012345" → "+91 98200 12345", "9820012345" →
     * "98200 12345". Masked numbers (with •) and anything else are shown as the server sent them.
     */
    fun prettyPhone(phone: String?): String {
        val p = phone?.trim().orEmpty()
        if (p.isEmpty() || p.contains('•') || p.any { it.isLetter() }) return p
        val d = digits(p)
        return when {
            d.length == 12 && d.startsWith("91") -> "+91 ${d.substring(2, 7)} ${d.substring(7)}"
            d.length == 10 -> "${d.substring(0, 5)} ${d.substring(5)}"
            else -> p
        }
    }

    /** A masked number (first5••••last3) can't be dialled; neither can an empty one. */
    fun dialable(phone: String?, masked: Boolean) = !masked && digits(phone).length >= 7 && phone?.contains('•') != true

    /** Web calling.ts: `tel:+<digits>`. */
    fun telUri(phone: String) = "tel:+${digits(phone)}"
    fun whatsappUri(phone: String) = "https://wa.me/${digits(phone)}"

    /** Web calling.ts callSeconds(): seconds since the call started, capped at two hours. */
    fun callSeconds(startedAt: Instant?, now: Instant): Int? {
        startedAt ?: return null
        return Duration.between(startedAt, now).seconds.coerceIn(0, 7200).toInt()
    }

    // ---- Tags (LeadFlags.tsx) ----

    enum class Tone { Brand, Accent, Ok, Warn, Danger, Violet, Gold, Slate, Teal, Wa }

    data class Tag(val text: String, val tone: Tone, val kind: String)

    /** "Called by N people" / "N people working this lead" when 2+ staff called or commented in 7 days. */
    fun teamTag(f: LeadFlags?): Tag? {
        if (f == null || f.callers.size < 2) return null
        val allCalled = f.callers.all { it.calledAt != null }
        val text = if (allCalled) "Called by ${f.callers.size} people" else "${f.callers.size} people working this lead"
        return Tag(text, if (f.callers.any { !it.isOwner }) Tone.Danger else Tone.Slate, "team")
    }

    fun flagTags(f: LeadFlags?): List<Tag> {
        f ?: return emptyList()
        return buildList {
            if (f.enquiries > 1) add(Tag("Enquired ${f.enquiries}×", Tone.Warn, "repeat"))
            if (f.duplicateIds.isNotEmpty()) add(Tag("Possible duplicate", Tone.Violet, "duplicate"))
            teamTag(f)?.let { add(it) }
        }
    }

    /** List row: "Asha on a call +1" / "Asha has it open". */
    fun liveText(live: List<LiveViewer>): String? {
        val first = live.firstOrNull() ?: return null
        val what = if (first.mode == "calling") " on a call" else " has it open"
        return first.name + what + if (live.size > 1) " +${live.size - 1}" else ""
    }

    /** Lead page: one line per person, as the web LiveBanner. */
    fun liveLine(p: LiveViewer) =
        if (p.mode == "calling") "${p.name} is on a call with this lead now" else "${p.name} has this lead open"

    fun labelTone(color: String?): Tone = when (color) {
        "teal" -> Tone.Teal
        "green" -> Tone.Ok
        "amber" -> Tone.Warn
        "red" -> Tone.Danger
        "violet" -> Tone.Violet
        else -> Tone.Slate
    }

    fun stageTone(stage: String): Tone = when (stage) {
        "Not Contacted" -> Tone.Slate
        "Contacted" -> Tone.Accent
        "Qualified" -> Tone.Violet
        "Site Visit Scheduled", "Site Visit Done" -> Tone.Gold
        "Working Deal" -> Tone.Brand
        "Booked" -> Tone.Ok
        "Future Prospect" -> Tone.Teal
        "Did Not Respond" -> Tone.Warn
        "Lost" -> Tone.Danger
        else -> Tone.Slate
    }

    fun temperatureTone(t: String?): Tone = when (t) {
        "Hot" -> Tone.Danger
        "Warm" -> Tone.Warn
        "Cold" -> Tone.Accent
        else -> Tone.Slate
    }

    fun dispositionTone(d: String): Tone = when (d) {
        "Connected", "Interested", "Qualified" -> Tone.Ok
        "Not Reachable", "Busy" -> Tone.Warn
        "Call Back" -> Tone.Accent
        "Tentative" -> Tone.Gold
        "Not Interested", "Wrong Number" -> Tone.Danger
        else -> Tone.Slate
    }

    // ---- Leads list filters (web Leads.tsx quick filters) ----

    enum class QuickFilter(val label: String) {
        Mine("My leads"), Hot("Hot"), Overdue("Overdue follow-up"), NewToday("New today"), Unassigned("Unassigned"),
        Unread("Unread"), Waiting("Waiting"), Repeat("Enquired again"), Duplicate("Possible duplicates"), Callers("Several callers"),
    }

    enum class Sort(val key: String, val label: String) {
        Activity("activity", "Recent activity"), Newest("newest", "Newest first"), Oldest("oldest", "Oldest first"),
        Score("score", "Best score"), BudgetHigh("budget_high", "Budget: high to low"), Name("name", "Name A–Z"),
    }

    /** Start of today in India (the CRM's business day), as the server's UTC string. */
    fun todayStartUtc(now: Instant): String =
        CrmTime.toDb(now.atZone(IST).toLocalDate().atStartOfDay(IST).toInstant())

    /** The query for GET /api/leads. A search looks at every lead (web: kind=all while a search is typed). */
    fun leadsQuery(
        q: String,
        stage: String?,
        filter: QuickFilter?,
        page: Int,
        meId: Long,
        now: Instant,
        sort: Sort = Sort.Activity,
    ): Map<String, String> = buildMap {
        val search = q.trim()
        put("kind", if (search.isNotEmpty()) "all" else "enquiries")
        put("page", page.toString())
        if (search.isNotEmpty()) put("q", search)
        if (!stage.isNullOrEmpty()) put("stage", stage)
        if (sort != Sort.Activity) put("sort", sort.key)
        when (filter) {
            QuickFilter.Mine -> put("owner", meId.toString())
            QuickFilter.Hot -> put("temperature", "Hot")
            QuickFilter.Overdue -> put("overdue", "1")
            QuickFilter.NewToday -> put("created_from", todayStartUtc(now))
            QuickFilter.Unassigned -> put("owner", "none")
            QuickFilter.Unread -> put("unread", "1")
            QuickFilter.Waiting -> put("waiting", "1")
            QuickFilter.Repeat -> put("flag", "repeat")
            QuickFilter.Duplicate -> put("flag", "duplicate")
            QuickFilter.Callers -> put("flag", "callers")
            null -> Unit
        }
    }

    // ---- Times ----

    /** "just now", "5 min ago", "3 h ago", "yesterday", "4 d ago", else "12 Mar". */
    fun ago(at: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        at ?: return ""
        val s = Duration.between(at, now).seconds
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86400 -> "${s / 3600} h ago"
            else -> {
                val days = ChronoUnit.DAYS.between(at.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate())
                when {
                    days <= 1 -> "yesterday"
                    days < 7 -> "$days d ago"
                    else -> DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).format(at.atZone(zone))
                }
            }
        }
    }

    private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun clock(t: ZonedDateTime): String = CLOCK.format(t).replace("AM", "am").replace("PM", "pm")

    /** Follow-up due time: "Overdue · 2 h", "Today 4:30 pm", "Tomorrow 11:00 am", "Sat 14 Dec, 11:00 am". */
    fun dueLabel(due: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        due ?: return "No time set"
        val d = due.atZone(zone)
        val today = now.atZone(zone).toLocalDate()
        if (due.isBefore(now)) {
            val s = Duration.between(due, now).seconds
            val late = when {
                s < 3600 -> "${maxOf(1, s / 60)} min"
                s < 86400 -> "${s / 3600} h"
                else -> "${s / 86400} d"
            }
            return "Overdue · $late"
        }
        return when (d.toLocalDate()) {
            today -> "Today ${clock(d)}"
            today.plusDays(1) -> "Tomorrow ${clock(d)}"
            else -> "${DAY.format(d)}, ${clock(d)}"
        }
    }

    /** A follow-up time choice (web Dialer quick follow-ups). */
    data class QuickTime(val label: String, val at: Instant)

    private fun atDay(now: ZonedDateTime, plusDays: Long, hour: Int): Instant =
        now.toLocalDate().plusDays(plusDays).atTime(LocalTime.of(hour, 0)).atZone(now.zone).toInstant()

    fun quickFollowUps(now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<QuickTime> {
        val z = now.atZone(zone)
        return buildList {
            add(QuickTime("In 1 hour", now.plusSeconds(3600)))
            add(QuickTime("In 2 hours", now.plusSeconds(7200)))
            if (z.hour < 17) add(QuickTime("This evening 6 pm", atDay(z, 0, 18)))
            add(QuickTime("Tomorrow 11 am", atDay(z, 1, 11)))
            add(QuickTime("In 3 days", atDay(z, 3, 11)))
            add(QuickTime("Next week", atDay(z, 7, 11)))
        }
    }

    /** Snooze menu (web FollowUps): minutes, or an exact time. */
    data class Snooze(val label: String, val minutes: Int? = null, val at: Instant? = null)

    fun snoozeChoices(now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<Snooze> {
        val z = now.atZone(zone)
        return listOf(
            Snooze("30 minutes", minutes = 30),
            Snooze("1 hour", minutes = 60),
            Snooze("3 hours", minutes = 180),
            Snooze("Tomorrow 10 am", at = atDay(z, 1, 10)),
        )
    }

    fun localDateTime(date: LocalDate, time: LocalTime, zone: ZoneId = ZoneId.systemDefault()): Instant =
        date.atTime(time).atZone(zone).toInstant()

    /** Buyer details in `lead.profile` (shared BUYER_FIELDS), in the order the web shows them. */
    val PROFILE_FIELDS = listOf(
        "occupation" to "Occupation", "address" to "Address", "date_of_birth" to "Date of birth",
        "property_type" to "Property type", "preferred_floor" to "Preferred floor", "purpose" to "Purpose",
        "funding" to "Funding", "best_time" to "Best time to call", "heard_from" to "Heard from",
        "broker_name" to "Broker", "broker_contact" to "Broker contact",
    )
}
