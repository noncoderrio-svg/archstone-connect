package com.archstone.connect.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Session
import com.archstone.connect.perm.PermItem
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.theme.Crm
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/*
 * Shared pieces of the "manage" screens (Performance, Team, Duplicates, Approvals, Partners, Redevelopment, Files,
 * Reports, Calls dashboard, Account). Each screen has its own Retrofit interface in its own package; this file holds
 * what they share: building those interfaces on the app's signed-in HTTP client, the web's period choices (India days),
 * role names, a choice sheet for filters, the screens' navigation callbacks and their menu entries.
 */

/** A Retrofit interface for <server>/api/ on the app's own client (same cookie jar, user agent and error rules). */
inline fun <reified T> AppGraph.manageService(): T = Retrofit.Builder()
    .baseUrl(client.serverUrl.resolve("api/")!!)
    .client(client.http)
    .addConverterFactory(CrmJson.asConverterFactory("application/json".toMediaType()))
    .build()
    .create(T::class.java)

/** Where a manage screen can send the person. Everything has a safe default so a screen can be shown alone. */
data class ManageNav(
    val back: () -> Unit = {},
    val lead: (Long) -> Unit = {},
    /** Follow-ups, optionally of one person (web `/followups?owner=N`). */
    val followUps: (Long?) -> Unit = {},
    /** The Performance screen, optionally opened on one person (web `/performance?owner=N`). */
    val performance: (Long?) -> Unit = {},
    /** One person's permission overrides (id, name, role); null = not offered (needs user.manage). */
    val userPermissions: ((Long, String, String) -> Unit)? = null,
)

/** Role names as the web shows them (shared/domain.ts ROLE_LABELS). */
object Roles {
    val LABELS = linkedMapOf(
        "admin" to "Admin",
        "site_head" to "Site Head",
        "sourcing_manager" to "Sourcing Manager",
        "closing_manager" to "Closing Manager",
        "payment_followup" to "Payment Follow-up",
        "telecaller" to "Telecaller",
    )
    val ALL = LABELS.keys.toList()
    fun label(role: String?) = LABELS[role] ?: role.orEmpty().replace('_', ' ').replaceFirstChar { it.uppercase() }
    fun isLeadRole(role: String?) = role in Session.LEAD_ROLES
}

/**
 * The web's date choices (components/Filters.tsx DATE_PRESETS). India days: "today" never shifts with the phone's
 * time zone. [bounds] gives the ISO instants the web sends as created_from / created_to; [days] the plain
 * YYYY-MM-DD India days the Calls and Management views take.
 */
enum class Period(val key: String, val label: String) {
    Today("today", "Today"),
    Yesterday("yesterday", "Yesterday"),
    Last7("last_7", "Last 7 days"),
    Last30("last_30", "Last 30 days"),
    Last90("last_90", "Last 90 days"),
    ThisMonth("this_month", "This month"),
    LastMonth("last_month", "Last month"),
    All("", "All time");

    /** First and last India day of the period (inclusive); null for All time. */
    fun days(now: Instant): Pair<LocalDate, LocalDate>? {
        val today = now.atZone(Domain.IST).toLocalDate()
        return when (this) {
            Today -> today to today
            Yesterday -> today.minusDays(1) to today.minusDays(1)
            Last7 -> today.minusDays(6) to today
            Last30 -> today.minusDays(29) to today
            Last90 -> today.minusDays(89) to today
            ThisMonth -> today.withDayOfMonth(1) to today
            LastMonth -> today.withDayOfMonth(1).minusMonths(1).let { it to it.plusMonths(1).minusDays(1) }
            All -> null
        }
    }

    /** web dateBounds(): from = start of the first India day, to = one millisecond before the end of the last one. */
    fun bounds(now: Instant): Pair<String, String>? {
        val d = days(now) ?: return null
        val start = d.first.atStartOfDay(Domain.IST).toInstant()
        val end = d.second.plusDays(1).atStartOfDay(Domain.IST).toInstant().minusMillis(1)
        return iso(start) to iso(end)
    }

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: All
        /** Same text as JavaScript's toISOString(): always with milliseconds. */
        fun iso(t: Instant): String = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
            .format(t.atOffset(java.time.ZoneOffset.UTC))
    }
}

/** Plain helpers the screens share. */
object Fmt {
    /** "—" for a missing number, like the web's orNone(). */
    fun orNone(v: Number?, suffix: String = ""): String = if (v == null) "—" else "${trimNum(v)}$suffix"

    fun trimNum(v: Number): String = when (v) {
        is Double, is Float -> v.toDouble().let { if (it % 1.0 == 0.0) it.toLong().toString() else String.format(java.util.Locale.US, "%.1f", it) }
        else -> v.toString()
    }

    /** Indian grouping: 125000 → "1,25,000" (web toLocaleString('en-IN')). */
    fun indian(n: Long): String {
        val neg = n < 0
        val s = kotlin.math.abs(n).toString()
        if (s.length <= 3) return (if (neg) "-" else "") + s
        val last3 = s.takeLast(3)
        var rest = s.dropLast(3)
        val parts = mutableListOf<String>()
        while (rest.length > 2) { parts.add(0, rest.takeLast(2)); rest = rest.dropLast(2) }
        if (rest.isNotEmpty()) parts.add(0, rest)
        return (if (neg) "-" else "") + parts.joinToString(",") + "," + last3
    }

    /** Rupees as the web's inr(): "₹1,25,000". */
    fun inr(v: Double?): String = if (v == null) "—" else "₹" + indian(Math.round(v))

    fun lakhs(v: Double?): String = Domain.lakhs(v) ?: "₹0"

    fun dateTime(s: String?): String = if (s.isNullOrBlank()) "" else CrmTime.friendly(s, Domain.IST)

    fun ago(s: String?, now: Instant): String = CrmTime.parse(s)?.let { Domain.ago(it, now, Domain.IST) } ?: ""

    /** "2026-12-20" (a plain day) → "20 Dec". */
    fun day(d: String?): String = runCatching {
        LocalDate.parse(d).format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH))
    }.getOrDefault(d.orEmpty())

    fun size(bytes: Long): String = if (bytes > 1048576) String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0) else "${Math.round(bytes / 1024.0)} KB"

    fun istToday(now: Instant): LocalDate = ZonedDateTime.ofInstant(now, Domain.IST).toLocalDate()
    fun zone(): ZoneId = Domain.IST
}

/** One choice in a [ChoiceSheet]. An empty value means "all" (no filter). */
data class Choice(val value: String, val label: String)

/**
 * A filter chip that opens a sheet of choices (web FilterPill). Shows "Label: chosen" when something is picked;
 * [all] is the first row that clears it, unless [clearable] is false.
 */
@Composable
fun PickChip(
    label: String,
    value: String,
    options: List<Choice>,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    all: String = "All",
    clearable: Boolean = true,
    icon: ImageVector? = null,
) {
    var open by remember { mutableStateOf(false) }
    val chosen = options.firstOrNull { it.value == value }
    CrmChip(
        text = if (chosen != null && (value.isNotEmpty() || !clearable)) "$label: ${chosen.label}" else label,
        selected = value.isNotEmpty() && clearable,
        onClick = { open = true },
        modifier = modifier,
        icon = icon,
    )
    if (open) {
        ChoiceSheet(label, if (clearable) listOf(Choice("", all)) + options else options, value, onDismiss = { open = false }) {
            open = false
            onChange(it)
        }
    }
}

/** A bottom sheet listing choices with a tick on the current one (web select / FilterPill menu). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ChoiceSheet(title: String, options: List<Choice>, value: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = title) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            options.forEachIndexed { i, o ->
                if (i > 0) Hairline()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.RadioButton) { onPick(o.value) }.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(o.label, style = CrmText.body, color = if (o.value == value) Crm.colors.brandInk else Crm.colors.ink, modifier = Modifier.weight(1f))
                    if (o.value == value) Icon(CrmIcons.Check, "Chosen", Modifier.size(20.dp), tint = Crm.colors.brandInk)
                }
            }
        }
    }
}

/** A label above a value on a details sheet. */
@Composable
fun Field(label: String, value: String?, modifier: Modifier = Modifier) {
    if (value.isNullOrBlank()) return
    Column(modifier.padding(vertical = 4.dp)) {
        Text(label, style = CrmText.hint, color = Crm.colors.muted)
        Text(value, style = CrmText.body, color = Crm.colors.ink)
    }
}

/** A row of small numbers ("Leads 4 · Bookings 1") used on list cards (web <dl> blocks). */
@Composable
fun Figures(items: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        items.forEach { (k, v) ->
            Column {
                Text(k, style = CrmText.hint, color = Crm.colors.muted)
                Text(v, style = CrmText.rowTitle, color = Crm.colors.ink)
            }
        }
    }
}

/** Space at the end of a scrolling page so the last card clears the gesture bar. */
@Composable
fun EndSpace() = Spacer(Modifier.size(32.dp))

val PagePadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)

@Composable
fun Gap(w: Int = 8) = Spacer(Modifier.width(w.dp))

/**
 * The manage screens as menu entries, with the same rules as the web menu (Layout.tsx NAV) and the API's own
 * permission checks. [route] is the in-app destination; [path] the web page it replaces (CrmSections uses paths).
 */
data class ManageSection(
    val route: String,
    val path: String,
    val label: String,
    val group: String,
    val icon: ImageVector,
    val allowed: (Session) -> Boolean,
)

object ManageSections {
    private val CLOSING = setOf("admin") + Session.CLOSING_ROLES
    private val LEAD = setOf("admin") + Session.LEAD_ROLES

    val ALL = listOf(
        ManageSection("performance", "/performance", "Performance", "Daily work", CrmIcons.Gauge) { it.user.role in LEAD && it.on("performance") },
        ManageSection("approvals", "/approvals", "Approvals", "Sales", CrmIcons.ClipboardCheck) { it.user.role in CLOSING && it.on("approvals") },
        ManageSection("files", "/files", "Property Files", "Sales", CrmIcons.FolderOpen) { it.on("files") },
        ManageSection("duplicates", "/leads/duplicates", "Duplicates", "Sales", CrmIcons.CopyPlus) { true },
        ManageSection("partners", "/partners", "Channel Partners", "Growth", CrmIcons.Handshake) { it.on("partners") && it.can("partner.manage") },
        ManageSection("redevelopment", "/redevelopment", "Redevelopment", "Growth", CrmIcons.Landmark) { it.on("redevelopment") && it.can("redevelopment.manage") },
        ManageSection("reports", "/reports", "Reports", "Admin", CrmIcons.BarChart3) { it.on("reports") && it.can("reports.view") },
        ManageSection("callsdash", "/calls", "Calls", "Admin", CrmIcons.PhoneCall) { it.on("calls") && (it.can("calls.monitor") || it.can("recording.manage")) },
        ManageSection("team", "/team", "Team", "Admin", CrmIcons.Users) { it.can("user.manage") || (it.can("reports.view") && !it.viewOnly && it.isManager) },
        ManageSection("account", "/account", "My Account", "Account", CrmIcons.UserRound) { true },
    )

    fun forSession(s: Session) = ALL.filter { it.allowed(s) }

    /** The native route for a CRM web path (notification links, More entries), or null when it is not one of these. */
    fun routeFor(path: String?): String? {
        val p = path?.substringBefore('#') ?: return null
        val base = p.substringBefore('?')
        val q = p.substringAfter('?', "")
        val params = q.split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return when (base) {
            "/performance" -> params["owner"]?.toLongOrNull()?.let { "performance?owner=$it" } ?: "performance"
            "/leads/duplicates" -> params["lead"]?.toLongOrNull()?.let { "duplicates?lead=$it" } ?: "duplicates"
            "/approvals" -> "approvals"
            "/files" -> "files"
            "/partners" -> "partners"
            "/redevelopment" -> "redevelopment"
            "/reports" -> "reports"
            "/calls" -> "callsdash"
            "/team" -> "team"
            "/account" -> "account"
            else -> null
        }
    }
}

/**
 * Permissions these screens add to the sign-in onboarding / App permissions list: none. Property file upload uses the
 * system file picker (no storage permission), the recordings player streams over the signed-in connection, and
 * links open other apps through intents.
 */
val MANAGE_PERMISSION_ITEMS: List<PermItem> = emptyList()
