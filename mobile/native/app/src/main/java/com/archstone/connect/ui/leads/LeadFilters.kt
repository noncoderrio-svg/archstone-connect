package com.archstone.connect.ui.leads

import com.archstone.connect.data.Domain
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The Leads page filters, exactly the web's (web/src/pages/Leads.tsx FILTER_KEYS): the same keys go to GET /api/leads,
 * into a saved view's query string and into the export link, so a phone, the web and a file all agree.
 * Empty string = not set.
 */
data class LeadFilters(
    val q: String = "",
    val stage: String = "",
    val source: String = "",
    val temperature: String = "",
    val project: String = "",
    val owner: String = "",
    val label: String = "",
    /** Created: a preset key ([DATE_PRESETS]) or "custom" with [from] / [to] as yyyy-MM-dd. */
    val date: String = "",
    val from: String = "",
    val to: String = "",
    /** Task status: comma-joined [TASK_STATES] keys. */
    val task: String = "",
    val action: String = "",
    val budget: String = "",
    val budgetMax: String = "",
    val configuration: String = "",
    val overdue: String = "",
    val sort: String = "",
    val campaign: String = "",
    val adset: String = "",
    val ad: String = "",
    val disposition: String = "",
    val unread: String = "",
    val waiting: String = "",
    val list: String = "",
    val flag: String = "",
) {
    /** Key/value pairs in web FILTER_KEYS order (the address-bar names). */
    fun entries(): List<Pair<String, String>> = listOf(
        "q" to q, "stage" to stage, "source" to source, "temperature" to temperature, "project" to project, "owner" to owner,
        "label" to label, "date" to date, "from" to from, "to" to to, "task" to task, "action" to action, "budget" to budget,
        "budget_max" to budgetMax, "configuration" to configuration, "overdue" to overdue, "sort" to sort, "campaign" to campaign,
        "adset" to adset, "ad" to ad, "disposition" to disposition, "unread" to unread, "waiting" to waiting, "list" to list, "flag" to flag,
    )

    /** What is narrowing the list (web `active`): every set key except sort. */
    val active: List<Pair<String, String>> get() = entries().filter { (k, v) -> v.isNotEmpty() && k != "sort" }

    /** The number on the Filters button: active filters, with search, the stage tab and a date range counted once each. */
    val activeCount: Int get() = active.count { (k, _) -> k != "q" && k != "from" && k != "to" }

    fun with(key: String, value: String): LeadFilters = when (key) {
        "q" -> copy(q = value); "stage" -> copy(stage = value); "source" -> copy(source = value)
        "temperature" -> copy(temperature = value); "project" -> copy(project = value); "owner" -> copy(owner = value)
        "label" -> copy(label = value); "date" -> copy(date = value); "from" -> copy(from = value); "to" -> copy(to = value)
        "task" -> copy(task = value); "action" -> copy(action = value); "budget" -> copy(budget = value)
        "budget_max" -> copy(budgetMax = value); "configuration" -> copy(configuration = value); "overdue" -> copy(overdue = value)
        "sort" -> copy(sort = value); "campaign" -> copy(campaign = value, adset = "", ad = ""); "adset" -> copy(adset = value, ad = "")
        "ad" -> copy(ad = value); "disposition" -> copy(disposition = value); "unread" -> copy(unread = value)
        "waiting" -> copy(waiting = value); "list" -> copy(list = value); "flag" -> copy(flag = value)
        else -> this
    }

    fun value(key: String): String = entries().firstOrNull { it.first == key }?.second.orEmpty()

    /** Clear all (web `clear`): keeps the sort the person chose. */
    fun cleared(): LeadFilters = LeadFilters(sort = sort)

    /**
     * The query for GET /api/leads, built like the web's `filterQuery` + `query`: date preset -> created_from/created_to
     * (India's calendar day), kind = all while searching else enquiries, `list` dropped on the Leads page.
     */
    fun toQuery(page: Int, now: Instant): Map<String, String> = buildMap {
        entries().forEach { (k, v) -> if (v.isNotEmpty() && k != "date" && k != "from" && k != "to" && k != "list") put(k, v) }
        val (lo, hi) = dateBounds(date, from, to, now)
        lo?.let { put("created_from", it) }
        hi?.let { put("created_to", it) }
        put("kind", if (q.isNotEmpty()) "all" else "enquiries")
        put("page", page.toString())
    }

    /** The same filters for an export link (no page). */
    fun exportQuery(now: Instant): String = encode(toQuery(1, now).filterKeys { it != "page" }.toList())

    /** A saved view's query (web: `new URLSearchParams(active).toString()`). */
    fun savedQuery(): String = encode(active)

    companion object {
        val KEYS = LeadFilters().entries().map { it.first }

        /** Applying a saved view sets every key from it, missing ones cleared (web `applySaved`). */
        fun fromSaved(query: String): LeadFilters {
            val params = decode(query)
            return KEYS.fold(LeadFilters()) { f, k -> f.with(k, params[k].orEmpty()) }.let {
                // `with` clears adset/ad when campaign is set; restore them from the view.
                it.copy(adset = params["adset"].orEmpty(), ad = params["ad"].orEmpty())
            }
        }

        fun encode(pairs: List<Pair<String, String>>): String =
            pairs.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}" }

        fun decode(query: String): Map<String, String> = query.removePrefix("?").split('&').filter { it.isNotEmpty() }.associate { part ->
            val i = part.indexOf('=')
            val k = if (i < 0) part else part.substring(0, i)
            val v = if (i < 0) "" else part.substring(i + 1)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

        private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneId.of("UTC"))

        /**
         * web Filters.tsx dateBounds: a preset or a custom range -> ISO instants in UTC, days counted in India.
         * `to` is the last millisecond of the range.
         */
        fun dateBounds(preset: String, from: String, to: String, now: Instant): Pair<String?, String?> {
            if (preset.isEmpty()) return null to null
            val ist = Domain.IST
            val today = now.atZone(ist).toLocalDate()
            fun start(d: LocalDate) = d.atStartOfDay(ist).toInstant()
            fun range(a: LocalDate, b: LocalDate) = ISO.format(start(a)) to ISO.format(start(b).minusMillis(1))
            return when (preset) {
                "today" -> range(today, today.plusDays(1))
                "yesterday" -> range(today.minusDays(1), today)
                "tomorrow" -> range(today.plusDays(1), today.plusDays(2))
                "next_7" -> range(today, today.plusDays(7))
                "last_7" -> range(today.minusDays(6), today.plusDays(1))
                "last_30" -> range(today.minusDays(29), today.plusDays(1))
                "last_90" -> range(today.minusDays(89), today.plusDays(1))
                "this_month" -> range(today.withDayOfMonth(1), today.withDayOfMonth(1).plusMonths(1))
                "last_month" -> range(today.withDayOfMonth(1).minusMonths(1), today.withDayOfMonth(1))
                "custom" -> {
                    val a = runCatching { LocalDate.parse(from) }.getOrNull()
                    val b = runCatching { LocalDate.parse(to) }.getOrNull()
                    a?.let { ISO.format(start(it)) } to b?.let { ISO.format(start(it.plusDays(1)).minusMillis(1)) }
                }
                else -> null to null
            }
        }
    }
}

/** One choice in a filter list. */
data class FilterOption(val value: String, val label: String, val count: Int? = null)

/** The web's option lists (Leads.tsx, Filters.tsx, shared/domain.ts). */
object LeadOptions {
    val SOURCES = listOf("Website", "Meta Ads", "Google Ads", "WhatsApp", "99acres", "MagicBricks", "Housing.com", "Walk-in", "Referral", "Channel Partner", "Sheet Upload", "Manual")
    val TASK_STATES = listOf(FilterOption("overdue", "Overdue"), FilterOption("today", "Due today"), FilterOption("upcoming", "Upcoming"), FilterOption("none", "No follow-up"))
    val BUDGETS = listOf(FilterOption("lt100", "Under ₹1 Cr"), FilterOption("100-200", "₹1 to 2 Cr"), FilterOption("200-500", "₹2 to 5 Cr"), FilterOption("gt500", "Above ₹5 Cr"))
    val SORTS = listOf(
        FilterOption("", "Latest activity"), FilterOption("newest", "Newest first"), FilterOption("oldest", "Oldest first"), FilterOption("score", "Highest score"),
        FilterOption("budget_high", "Budget: high to low"), FilterOption("budget_low", "Budget: low to high"), FilterOption("name", "Name A to Z"),
    )
    val DATE_PRESETS = listOf(
        FilterOption("today", "Today"), FilterOption("yesterday", "Yesterday"), FilterOption("last_7", "Last 7 days"), FilterOption("last_30", "Last 30 days"),
        FilterOption("last_90", "Last 90 days"), FilterOption("this_month", "This month"), FilterOption("last_month", "Last month"),
    )
    val HOME_TYPES = listOf("1 BHK", "2 BHK", "3 BHK", "4 BHK")
    val SCORES = listOf("Hot", "Warm", "Cold")
    val TIMELINES = listOf("Immediately", "Within 3 months", "Within 6 months", "Exploring")
    const val BUDGET_MIN = 20
    const val BUDGET_MAX = 1000
    const val BUDGET_STEP = 10

    fun plain(values: List<String>) = values.map { FilterOption(it, it) }

    fun lakhs(v: Int): String = Domain.lakhs(v.toDouble()) ?: "₹$v L"
}

/** The quick filter chips above the list (web `quick`); each is a view on [LeadFilters], so they stay in step with the sheet. */
enum class Quick(val label: String) {
    Mine("My leads"), Hot("Hot"), Overdue("Overdue follow-up"), NewToday("New today"), Unassigned("Unassigned"),
    Unread("Unread"), Waiting("Waiting"), Repeat("Enquired again"), Duplicate("Possible duplicates"), Callers("Several callers");

    fun isOn(f: LeadFilters, meId: Long): Boolean = when (this) {
        Mine -> f.owner == meId.toString()
        Hot -> f.temperature == "Hot"
        Overdue -> f.overdue == "1"
        NewToday -> f.date == "today"
        Unassigned -> f.owner == "none"
        Unread -> f.unread == "1"
        Waiting -> f.waiting == "1"
        Repeat -> f.flag == "repeat"
        Duplicate -> f.flag == "duplicate"
        Callers -> f.flag == "callers"
    }

    fun toggle(f: LeadFilters, meId: Long): LeadFilters {
        val on = isOn(f, meId)
        return when (this) {
            Mine -> f.copy(owner = if (on) "" else meId.toString())
            Hot -> f.copy(temperature = if (on) "" else "Hot")
            Overdue -> f.copy(overdue = if (on) "" else "1")
            NewToday -> if (on) f.copy(date = "", from = "", to = "") else f.copy(date = "today", from = "", to = "")
            Unassigned -> f.copy(owner = if (on) "" else "none")
            Unread -> f.copy(unread = if (on) "" else "1")
            Waiting -> f.copy(waiting = if (on) "" else "1")
            Repeat -> f.copy(flag = if (on) "" else "repeat")
            Duplicate -> f.copy(flag = if (on) "" else "duplicate")
            Callers -> f.copy(flag = if (on) "" else "callers")
        }
    }

    companion object {
        /** Which chips this person sees: "My leads" only for lead roles (web isLeadRole); the rest for everyone. */
        fun forRole(role: String): List<Quick> = entries.filter { it != Mine || role in com.archstone.connect.data.Session.LEAD_ROLES }

        /** A preset from Home or a notification (Domain.QuickFilter) as filters. */
        fun fromPreset(p: Domain.QuickFilter, meId: Long): LeadFilters = when (p) {
            Domain.QuickFilter.Mine -> Mine; Domain.QuickFilter.Hot -> Hot; Domain.QuickFilter.Overdue -> Overdue
            Domain.QuickFilter.NewToday -> NewToday; Domain.QuickFilter.Unassigned -> Unassigned; Domain.QuickFilter.Unread -> Unread
            Domain.QuickFilter.Waiting -> Waiting; Domain.QuickFilter.Repeat -> Repeat; Domain.QuickFilter.Duplicate -> Duplicate
            Domain.QuickFilter.Callers -> Callers
        }.toggle(LeadFilters(), meId)
    }
}

/** How a filter's value reads on its row and on the active chip ("Score: Hot", "Created: Last 7 days"). */
object FilterText {
    fun created(f: LeadFilters): String = when (f.date) {
        "" -> "All time"
        "custom" -> "${short(f.from)} to ${short(f.to)}"
        else -> LeadOptions.DATE_PRESETS.firstOrNull { it.value == f.date }?.label ?: f.date
    }

    private fun short(v: String): String = runCatching { LocalDate.parse(v).format(DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)) }.getOrDefault("…")

    fun tasks(v: String): String {
        val picked = v.split(',').filter { it.isNotEmpty() }
        return when {
            picked.isEmpty() -> "Any"
            picked.size == 1 -> LeadOptions.TASK_STATES.firstOrNull { it.value == picked[0] }?.label ?: picked[0]
            else -> "${picked.size} chosen"
        }
    }

    fun pick(options: List<FilterOption>, v: String, none: String = "All"): String =
        if (v.isEmpty()) none else options.firstOrNull { it.value == v }?.label ?: v

    fun budgetMax(v: String): String = v.toIntOrNull()?.let { "Up to ${LeadOptions.lakhs(it)}" } ?: "Any"
}
