package com.archstone.connect.ui.admin.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.ToggleOn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.calls.CallsAiSettingsScreen
import com.archstone.connect.ui.admin.security.SecurityTab
import com.archstone.connect.ui.admin.security.SecurityTabs
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonObject

/** The icon and colour of each settings tab in the hub list. */
internal fun tabLook(name: String): Pair<ImageVector, Tone> = when (name) {
    SettingsCatalog.FEATURES -> Icons.Outlined.ToggleOn to Tone.Brand
    SettingsCatalog.MOBILE_APP -> Icons.Outlined.PhoneAndroid to Tone.Ok
    SettingsCatalog.RULES -> Icons.Outlined.Rule to Tone.Gold
    SettingsCatalog.LABELS -> Icons.AutoMirrored.Outlined.Label to Tone.Teal
    SettingsCatalog.CALLS_AI -> Icons.Outlined.PhoneInTalk to Tone.Accent
    SettingsCatalog.ALERTS -> Icons.Outlined.Notifications to Tone.Warn
    SettingsCatalog.SOUNDS -> Icons.AutoMirrored.Outlined.VolumeUp to Tone.Violet
    SettingsCatalog.WORKFLOWS -> Icons.Outlined.AccountTree to Tone.Violet
    SettingsCatalog.AUTOMATIONS -> Icons.Outlined.AutoMode to Tone.Wa
    SettingsCatalog.REPORTS -> Icons.Outlined.Assessment to Tone.Brand
    SettingsCatalog.INTEGRATIONS -> Icons.Outlined.Cable to Tone.Accent
    SettingsCatalog.SECURITY -> Icons.Outlined.Shield to Tone.Danger
    SettingsCatalog.DELETED -> Icons.Outlined.DeleteOutline to Tone.Slate
    SettingsCatalog.AUDIT -> Icons.Outlined.History to Tone.Slate
    else -> Icons.Outlined.Settings to Tone.Slate
}

/**
 * Settings (web /settings): a grouped list of every tab with search, then each tab as its own page with a sticky Save.
 * [initialTab] is the web's `?tab=` deep link (e.g. from the "switched off" page). Needs settings.manage; Features and
 * Mobile app only for administrators (the server's `is_admin`).
 */
@Composable
fun SettingsScreen(graph: AppGraph, session: Session, onBack: () -> Unit, initialTab: String? = null, onOpenLead: (Long) -> Unit = {}) {
    val api = androidx.compose.runtime.remember(graph) { SettingsApi(graph.client) }
    if (!session.can("settings.manage")) {
        PageBackground {
            Column(Modifier.fillMaxSize()) {
                CrmTopBar("Settings", onBack = onBack)
                EmptyState(Icons.Outlined.Lock, "Settings are for managers", "You need the settings permission. Ask your administrator.")
            }
        }
        return
    }
    val hub = rememberLoad(Unit) { api.get("/settings") }
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    val data = hub.data
    when {
        data == null && hub.loading -> PageBackground { Column(Modifier.fillMaxSize()) { CrmTopBar("Settings", onBack = onBack); CenteredLoading() } }
        data == null -> PageBackground { Column(Modifier.fillMaxSize()) { CrmTopBar("Settings", onBack = onBack); ErrorState(hub.error ?: "Settings could not be loaded.", hub.reload) } }
        else -> {
            val isAdmin = data.flag("is_admin")
            val current = SettingsCatalog.find(tab, isAdmin)
            BackHandler(enabled = current != null) { tab = null }
            androidx.compose.runtime.CompositionLocalProvider(LocalSettingsApi provides api) {
            AnimatedContent(current?.name, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "settings-tab") { name ->
                val back = { tab = null }
                when (name) {
                    null -> SettingsHub(data, isAdmin, onBack, onOpen = { tab = it })
                    SettingsCatalog.FEATURES -> FeaturesTab(api, back)
                    SettingsCatalog.MOBILE_APP -> MobileAppTab(api, back)
                    SettingsCatalog.RULES -> RulesTab(api, data, isAdmin, session::on, back, hub.reload)
                    SettingsCatalog.LABELS -> LabelsTab(api, back)
                    SettingsCatalog.ALERTS -> AlertsTab(api, data, isAdmin, back, hub.reload)
                    SettingsCatalog.SOUNDS -> SoundsTab(api, back)
                    SettingsCatalog.WORKFLOWS -> WorkflowsTab(api, back)
                    SettingsCatalog.AUTOMATIONS -> AutomationsTab(api, data, back, hub.reload)
                    SettingsCatalog.REPORTS -> ReportsTab(api, data, back, hub.reload)
                    SettingsCatalog.CALLS_AI -> CallsAiSettingsScreen(graph, session, onBack = back, onOpenConnections = { tab = SettingsCatalog.INTEGRATIONS })
                    in SettingsCatalog.SECURITY_TABS -> SecurityTabPage(graph, session, name, back, onOpenLead)
                    else -> SettingsHub(data, isAdmin, onBack, onOpen = { tab = it })
                }
            }
            }
        }
    }
}

/** A "Data and security" tab (P2, ui/admin/security) as its own page under the hub: top bar + the tab's list. */
@Composable
private fun SecurityTabPage(graph: AppGraph, session: Session, name: String, onBack: () -> Unit, onOpenLead: (Long) -> Unit) {
    val tab = SecurityTab.entries.firstOrNull { it.label == name } ?: SecurityTab.Integrations
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(tab.label, onBack = onBack)
            SecurityTabs(graph, session, tab, Modifier.weight(1f).fillMaxWidth(), onOpenLead)
        }
    }
}

@Composable
private fun SettingsHub(data: JsonObject, isAdmin: Boolean, onBack: () -> Unit, onOpen: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val hits = SettingsCatalog.search(query, isAdmin)
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Settings", onBack = onBack)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.page, vertical = Space.md), verticalArrangement = Arrangement.spacedBy(Space.md)) {
                item {
                    PageBand("Settings", subtitle = "Rules, alerts, connections and security for the whole team.", icon = Icons.Outlined.Settings)
                }
                item { SearchField(query, { query = it }, "Search settings, e.g. quiet hours") }
                if (query.isNotBlank()) {
                    if (hits.isEmpty()) item {
                        EmptyState(Icons.Outlined.SearchOff, "Nothing matches", "Try another word, like \"sound\", \"office hours\" or \"backup\".")
                    } else item {
                        CrmCard(padding = PaddingValues(0.dp)) {
                            Column {
                                hits.forEachIndexed { i, h ->
                                    if (i > 0) Hairline(inset = 68.dp)
                                    val (icon, t) = tabLook(h.tab.name)
                                    ListRow(h.tab.name, subtitle = h.match?.let { "Has: ${it.replaceFirstChar { c -> c.uppercase() }}" } ?: h.tab.line, icon = icon, iconTone = t, chevron = true, onClick = { onOpen(h.tab.name) })
                                }
                            }
                        }
                    }
                } else {
                    SettingsCatalog.visible(isAdmin).forEach { g ->
                        item(key = g.label) {
                            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                                SectionHeader(g.label.uppercase())
                                CrmCard(padding = PaddingValues(0.dp)) {
                                    Column {
                                        g.tabs.forEachIndexed { i, t ->
                                            if (i > 0) Hairline(inset = 68.dp)
                                            val (icon, tone) = tabLook(t.name)
                                            ListRow(
                                                t.name, subtitle = t.line, icon = icon, iconTone = tone, chevron = true,
                                                trailing = if (t.adminOnly) ({ Pill("Admin", Tone.Gold) }) else null,
                                                onClick = { onOpen(t.name) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item { HubFooter(data) }
                item { Spacer(Modifier.height(Space.xl).navigationBarsPadding()) }
            }
        }
    }
}

/** Web footer under Integrations: last automatic backup and the latest WhatsApp quality update. */
@Composable
private fun HubFooter(data: JsonObject) {
    val backup = data.str("backup_last")
    val quality = (data["wa_quality"] as? JsonObject)?.str("event").orEmpty()
    val text = buildString {
        append(if (backup.isNotBlank()) "Last automatic backup: $backup." else "The first automatic backup runs shortly after start-up.")
        if (quality.isNotBlank()) append(" WhatsApp quality update: $quality.")
    }
    Text(text, style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp))
}
