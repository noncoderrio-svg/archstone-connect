@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.Space
import kotlinx.coroutines.delay

/** The four "Data and security" tabs of Settings (web Settings.tsx group "Data and security"). */
enum class SecurityTab(val label: String) { Integrations("Integrations"), Security("Security"), DeletedLeads("Deleted leads"), AuditLog("Audit log") }

/** Which of the tabs this person may open (the server checks again on every call). */
fun securityTabsFor(session: Session): List<SecurityTab> = buildList {
    val settings = session.can("settings.manage")
    if (settings) add(SecurityTab.Integrations)
    if (settings || session.user.role == "admin") add(SecurityTab.Security)
    if (session.can("lead.delete")) add(SecurityTab.DeletedLeads)
    if (session.can("audit.view")) add(SecurityTab.AuditLog)
}

/**
 * Full screen: the "Data and security" settings with its own tab chips. Route `settings/security?tab=<name>`.
 * [initial] is a [SecurityTab] name (e.g. "AuditLog"); unknown names open the first tab the person may see.
 */
@Composable
fun SecuritySettingsScreen(graph: AppGraph, session: Session, onBack: () -> Unit, initial: String? = null, onOpenLead: (Long) -> Unit = {}) {
    val tabs = remember(session) { securityTabsFor(session) }
    var tab by rememberSaveable { mutableStateOf(tabs.firstOrNull { it.name == initial }?.name ?: tabs.firstOrNull()?.name) }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Data and security", subtitle = "Connections, security, deleted leads and the audit log", onBack = onBack)
            if (tabs.isEmpty()) {
                Box(Modifier.fillMaxSize().navigationBarsPadding()) {
                    LazyColumn(contentPadding = PaddingValues(Space.page)) { item { AdminOnlyCard("Only an admin can open these settings.") } }
                }
                return@Column
            }
            ChipRow(contentPadding = PaddingValues(horizontal = Space.page, vertical = 8.dp)) {
                tabs.forEach { t -> CrmChip(t.label, selected = t.name == tab, onClick = { tab = t.name }) }
            }
            val current = tabs.firstOrNull { it.name == tab } ?: tabs.first()
            SecurityTabs(graph, session, current, Modifier.fillMaxSize(), onOpenLead)
        }
    }
}

/**
 * One tab's content, for the Settings hub (P1) to place below its own tab bar. It scrolls by itself (a LazyColumn
 * with pull-to-refresh), so give it the remaining height; do not put it inside another vertical scroll.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityTabs(graph: AppGraph, session: Session, tab: SecurityTab, modifier: Modifier = Modifier, onOpenLead: (Long) -> Unit = {}) {
    val repo = remember(graph) { SecurityRepo(graph.client) }
    val actions = rememberActions()
    when (tab) {
        SecurityTab.Integrations -> {
            val load = rememberLoader(tab) { loadIntegrations(repo) }
            TabList(load.loading && load.data != null, load::reload, modifier) {
                band(tab)
                state(load) { d -> integrationsItems(d, repo, session, actions, load::reload) }
            }
        }
        SecurityTab.Security -> {
            if (session.user.role != "admin") {
                TabList(false, {}, modifier) { band(tab); item { AdminOnlyCard("Only an admin can change security settings.") } }
                return
            }
            var person by rememberSaveable { mutableStateOf("") }
            var kind by rememberSaveable { mutableStateOf("") }
            val load = rememberLoader(tab) { loadSecurity(repo) }
            val logins = rememberLoader(person, kind) { repo.logins(person.toLongOrNull(), kind) }
            TabList(load.loading && load.data != null, { load.reload(); logins.reload() }, modifier) {
                band(tab)
                state(load) { d ->
                    securityItems(d, session, repo, actions, { load.reload(); logins.reload() }, logins, person, { person = it }, kind, { kind = it })
                }
            }
        }
        SecurityTab.DeletedLeads -> {
            var q by rememberSaveable { mutableStateOf("") }
            var period by rememberSaveable { mutableStateOf("") }
            val now = LocalClock.current.instant()
            val load = rememberLoader(tab) { repo.deletedLeads().leads }
            TabList(load.loading && load.data != null, load::reload, modifier) {
                band(tab)
                item("deleted-search") { SearchField(q, { q = it }, "Search deleted leads") }
                item("deleted-period") {
                    ChipRow(contentPadding = PaddingValues(0.dp)) { PickerChip("Deleted", PERIOD_OPTIONS, period, { period = it }, "All time") }
                }
                state(load) { all -> deletedItems(all, filterDeleted(all, q, period, now), repo, actions, load::reload) }
            }
        }
        SecurityTab.AuditLog -> {
            var q by rememberSaveable { mutableStateOf("") }
            var typed by rememberSaveable { mutableStateOf("") }
            var actor by rememberSaveable { mutableStateOf("") }
            var group by rememberSaveable { mutableStateOf("") }
            var period by rememberSaveable { mutableStateOf("") }
            var sensitive by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(typed) { delay(400); q = typed }
            val clock = LocalClock.current
            val people = rememberLoader(Unit) { graph.directory()?.users.orEmpty().map { Option(it.id.toString(), it.name) } }
            val load = rememberLoader(q, actor, group, period) {
                val p = SecurityLogic.Period.entries.firstOrNull { it.name == period } ?: SecurityLogic.Period.All
                val (from, to) = SecurityLogic.bounds(p, clock.instant())
                repo.audit(q, actor.toLongOrNull(), group, from?.let(CrmTime::toDb), to?.let(CrmTime::toDb))
            }
            TabList(load.loading && load.data != null, load::reload, modifier) {
                band(tab)
                item("audit-search") { SearchField(typed, { typed = it }, "Search actions and details") }
                item("audit-filters") {
                    AuditFilters(people.data.orEmpty(), load.data?.groups.orEmpty(), actor, { actor = it }, group, { group = it }, period, { period = it }, sensitive, { sensitive = it })
                }
                state(load) { page -> auditItems(page, sensitive, q.isNotBlank() || actor.isNotBlank() || group.isNotBlank() || period.isNotBlank(), onOpenLead) }
            }
        }
    }
}

/** The tab's header band (web PageHeader band), so each tab reads like the rest of the app's pages. */
private fun LazyListScope.band(tab: SecurityTab) = item("band") {
    val (line, t) = when (tab) {
        SecurityTab.Integrations -> "Which AI to use, outside services, the Claude connector, phone notifications and the offsite backup." to Tone.Accent
        SecurityTab.Security -> "Admin two-step sign-in, screenshot protection and the login history." to Tone.Danger
        SecurityTab.DeletedLeads -> "Leads removed from the lists. Restore one to bring it back with its history." to Tone.Slate
        SecurityTab.AuditLog -> "Who did what, and when. Sensitive actions are marked." to Tone.Slate
    }
    PageBand(tab.label, subtitle = line, icon = tab.icon(), iconTone = t)
}

/** First load: skeleton; failed first load: plain error with "Try again"; otherwise the content. */
fun <T> LazyListScope.state(load: Loader<T>, content: LazyListScope.(T) -> Unit) {
    val d = load.data
    when {
        d != null -> {
            load.error?.let { e -> item("reload-error") { ErrorNote(e, onRetry = load::reload) } }
            content(d)
        }
        load.error != null -> item("error") { ErrorNote(load.error!!, onRetry = load::reload) }
        else -> item("loading") { SkeletonCards(4) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TabList(refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) {
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Space.page, end = Space.page, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/** Icon for the tab in a Settings hub list. */
fun SecurityTab.icon() = when (this) {
    SecurityTab.Integrations -> CrmIcons.Workflow
    SecurityTab.Security -> CrmIcons.ShieldCheck
    SecurityTab.DeletedLeads -> CrmIcons.Trash2
    SecurityTab.AuditLog -> CrmIcons.ScrollText
}

/**
 * Web paths this package shows natively -> native route, or null. `/security` = Security alerts;
 * `/settings?tab=Integrations|Security|Deleted leads|Audit log` = the Data and security tabs.
 */
fun securityRouteFor(path: String): String? {
    val p = path.substringBefore('#')
    if (p == "/security" || p.startsWith("/security?")) return "security-alerts"
    if (!p.startsWith("/settings")) return null
    val tab = Regex("[?&]tab=([^&]+)").find(p)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: return null
    val t = SecurityTab.entries.firstOrNull { it.label.equals(tab, ignoreCase = true) || it.name.equals(tab, ignoreCase = true) } ?: return null
    return "settings/security?tab=${t.name}"
}
