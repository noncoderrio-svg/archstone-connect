@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

private fun severityTone(s: String) = when (s) { "high" -> Tone.Danger; "medium" -> Tone.Warn; else -> Tone.Slate }

private fun ruleIcon(rule: String) = when (rule) {
    "failed_logins" -> CrmIcons.KeyRound
    "new_device" -> CrmIcons.MonitorSmartphone
    "odd_hours" -> CrmIcons.Moon
    "mass_view" -> CrmIcons.Eye
    "bulk_export" -> CrmIcons.Download
    "recordings" -> CrmIcons.Headphones
    "mass_change" -> CrmIcons.Trash2
    "phone_tamper" -> CrmIcons.Smartphone
    "screen_capture" -> CrmIcons.Camera
    else -> CrmIcons.ShieldAlert
}

/**
 * Security alerts (web SecurityAlerts.tsx, route /security): admins only. Counts, Show alerts (open / reviewed / all),
 * Mark all reviewed, the alert list (tap for details, review one), recent sign-ins and the unusual-activity rules.
 * Native route: `security-alerts`.
 */
@Composable
fun SecurityAlertsScreen(
    graph: AppGraph,
    session: Session,
    onBack: () -> Unit,
    onOpenLead: (Long) -> Unit = {},
    onOpenSecuritySettings: () -> Unit = {},
) {
    val repo = remember(graph) { SecurityRepo(graph.client) }
    val actions = rememberActions()
    val admin = session.user.role == "admin"
    var status by rememberSaveable { mutableStateOf("open") }
    var selected by remember { mutableStateOf<SecurityFlag?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    val now = LocalClock.current.instant()
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Security alerts", onBack = onBack)
            if (!admin) {
                TabList(false, {}, Modifier.fillMaxSize()) { item { AdminOnlyCard("Only an admin can see security alerts.") } }
                return@Column
            }
            val flags = rememberLoader(status) { repo.flags(status) }
            val signIns = rememberLoader(Unit) { repo.logins() }
            val rules = rememberLoader(Unit) { repo.rules() }
            // The server says "security" whenever an alert is raised or reviewed: refresh then.
            LaunchedEffect(Unit) { graph.live.topics.collect { if (it == "security") { flags.reload(); signIns.reload() } } }
            val reloadAll = { flags.reload(); signIns.reload(); rules.reload() }
            TabList(flags.loading && flags.data != null, reloadAll, Modifier.fillMaxSize()) {
                item("band") {
                    PageBand("Security alerts", subtitle = "Unusual activity across the CRM and the company phones. Each alert is also sent to every admin as a notification.",
                        icon = CrmIcons.ShieldAlert, iconTone = Tone.Danger)
                }
                item("counts") { Counts(flags.data?.counts) }
                item("filter") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Segmented(listOf(SegmentOption("open", "Open"), SegmentOption("reviewed", "Reviewed"), SegmentOption("all", "All")), status, { status = it })
                        if (status != "reviewed" && (flags.data?.counts?.open ?: 0) > 0) {
                            CrmButton("Mark all reviewed", { confirmAll = true }, icon = CrmIcons.CheckCheck, loading = actions.busy, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                item("list") {
                    val title = when (status) { "open" -> "Open alerts"; "reviewed" -> "Reviewed alerts"; else -> "All alerts" }
                    SectionCard(title, icon = CrmIcons.ShieldAlert, iconTone = Tone.Danger, count = flags.data?.rows?.size,
                        hint = "Most serious and newest first. Tap an alert to see the details.") {
                        val d = flags.data
                        when {
                            d == null && flags.error != null -> com.archstone.connect.ui.design.ErrorNote(flags.error!!, Modifier.padding(16.dp), flags::reload)
                            d == null -> SkeletonCards(3, Modifier.padding(16.dp))
                            d.rows.isEmpty() -> EmptyState(CrmIcons.ShieldCheck, if (status == "open") "No open alerts" else "Nothing here yet",
                                if (status == "open") "All clear. New alerts appear here and as a notification." else "Reviewed alerts are kept here.", t = Tone.Ok)
                            else -> d.rows.forEachIndexed { i, f ->
                                if (i > 0) Hairline(inset = 16.dp)
                                FlagRow(f, now, actions.busy, onOpen = { selected = f }, onReview = { actions.run("Marked reviewed", { flags.reload() }) { repo.review(f.id) } })
                            }
                        }
                    }
                }
                item("signins") { RecentSignIns(signIns, now, onOpenSecuritySettings) }
                item("rules") { RulesCard(rules, repo, actions) }
            }
        }
    }
    if (confirmAll) ConfirmDialog("Mark all alerts reviewed?", "Every open alert moves to Reviewed, with your name on it. The alerts are kept.", "Mark all reviewed",
        onConfirm = { confirmAll = false; actions.run("All alerts marked reviewed") { repo.reviewAll() } }, onDismiss = { confirmAll = false })
    selected?.let { f ->
        FlagSheet(f, now, actions.busy, onClose = { selected = null }, onOpenLead = { id -> selected = null; onOpenLead(id) },
            onReview = { selected = null; actions.run("Marked reviewed") { repo.review(f.id) } })
    }
}

@Composable
private fun Counts(c: FlagCounts?) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("Open", c?.open?.toString() ?: "—", Modifier.weight(1f), t = if ((c?.open ?: 0) > 0) Tone.Brand else Tone.Ok, icon = CrmIcons.ShieldAlert, loading = c == null)
            StatTile("High", c?.high?.toString() ?: "—", Modifier.weight(1f), t = Tone.Danger, alert = (c?.high ?: 0) > 0, icon = CrmIcons.TriangleAlert, loading = c == null)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("Medium", c?.medium?.toString() ?: "—", Modifier.weight(1f), t = Tone.Warn, icon = CrmIcons.CircleAlert, loading = c == null)
            StatTile("Today", c?.today?.toString() ?: "—", Modifier.weight(1f), t = Tone.Violet, icon = CrmIcons.CalendarDays, loading = c == null)
        }
    }
}

@Composable
private fun FlagRow(f: SecurityFlag, now: Instant, busy: Boolean, onOpen: () -> Unit, onReview: () -> Unit) {
    val c = Crm.colors
    val reviewed = f.reviewedAt != null
    Row(
        Modifier.fillMaxWidth().alpha(if (reviewed) 0.65f else 1f)
            .then(Modifier.padding(0.dp)),
        verticalAlignment = Alignment.Top,
    ) {
        CrmCard(onClick = onOpen, padding = PaddingValues(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), shape = androidx.compose.ui.graphics.RectangleShape) {
            Row(verticalAlignment = Alignment.Top) {
                IconChip(ruleIcon(f.rule), t = if (reviewed) Tone.Slate else severityTone(f.severity), size = ChipSize.Sm)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.title, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f, fill = false))
                        if (f.count > 1) { Spacer(Modifier.width(6.dp)); Pill("${f.count} times", Tone.Slate) }
                    }
                    if (f.detail.isNotBlank()) Text(f.detail, style = CrmText.hint, color = c.body, maxLines = 2)
                    Text(listOfNotNull(SecurityLogic.ago(f.lastAt, now), f.userName ?: "Unknown person", SecurityLogic.severityLabel(f.severity),
                        f.reviewedAt?.let { "reviewed by ${f.reviewedByName ?: "an admin"}" }).joinToString(" · "), style = CrmText.caption, color = c.muted)
                    if (!reviewed) {
                        Spacer(Modifier.height(4.dp))
                        CrmButton("Mark reviewed", onReview, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = CrmIcons.Check, enabled = !busy)
                    }
                }
            }
        }
    }
}

@Composable
private fun FlagSheet(f: SecurityFlag, now: Instant, busy: Boolean, onClose: () -> Unit, onOpenLead: (Long) -> Unit, onReview: () -> Unit) {
    val lead = SecurityLogic.leadIdFromLink(f.link)
    CrmBottomSheet(onDismiss = onClose, title = f.title, subtitle = "${SecurityLogic.severityLabel(f.severity)} · ${SecurityLogic.ago(f.lastAt, now)}",
        icon = ruleIcon(f.rule), iconTone = severityTone(f.severity)) {
        SheetBody {
            if (f.detail.isNotBlank()) Text(f.detail, style = CrmText.body, color = Crm.colors.ink)
            DetailLine("Who", listOfNotNull(f.userName ?: "Unknown person", f.userRole?.takeIf { it.isNotBlank() }?.replace('_', ' ')).joinToString(" · "))
            DetailLine("Seriousness", SecurityLogic.severityLabel(f.severity))
            DetailLine("How often", if (f.count > 1) "${f.count} times" else "Once")
            DetailLine("First seen", SecurityLogic.dateTime(f.createdAt))
            DetailLine("Last seen", SecurityLogic.dateTime(f.lastAt))
            DetailLine("Reviewed", f.reviewedAt?.let { "${SecurityLogic.dateTime(it)} by ${f.reviewedByName ?: "an admin"}" })
            DetailLine("Review note", f.reviewNote)
            Spacer(Modifier.height(8.dp))
            if (lead != null) CrmButton("Open lead $lead", { onOpenLead(lead) }, icon = CrmIcons.ExternalLink, modifier = Modifier.fillMaxWidth())
            if (f.reviewedAt == null) CrmButton("Mark reviewed", onReview, variant = ButtonVariant.Primary, icon = CrmIcons.Check, loading = busy, haptic = true,
                modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun RecentSignIns(load: Loader<Logins>, now: Instant, onFull: () -> Unit) {
    val c = Crm.colors
    SectionCard("Recent sign-in activity", icon = CrmIcons.Activity, hint = "Who opened the CRM, signed in or out, and failed attempts.", action = "Full log", onAction = onFull) {
        val rows = load.data?.rows.orEmpty().take(15)
        when {
            load.data == null && load.error != null -> com.archstone.connect.ui.design.ErrorNote(load.error!!, Modifier.padding(16.dp), load::reload)
            load.data == null -> SkeletonCards(2, Modifier.padding(16.dp))
            rows.isEmpty() -> EmptyState(CrmIcons.LogIn, "Nothing recorded yet", "Sign-ins appear here.")
            else -> rows.forEachIndexed { i, r ->
                if (i > 0) Hairline(inset = 56.dp)
                val (icon, t) = when (r.kind) {
                    "success" -> CrmIcons.LogIn to Tone.Ok
                    "open" -> CrmIcons.MonitorSmartphone to Tone.Brand
                    "failed" -> CrmIcons.KeyRound to Tone.Danger
                    else -> CrmIcons.LogOut to Tone.Slate
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    IconChip(icon, t = t, size = ChipSize.Sm)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${r.name.ifBlank { r.typedEmail.ifBlank { "Unknown" } }}: ${r.result}", style = CrmText.rowTitle, color = c.ink)
                        listOf(r.where, r.device).filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
                        Text(listOf(SecurityLogic.ago(r.at, now), r.ip).filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.caption, color = c.muted)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun RulesCard(load: Loader<WatchRules>, repo: SecurityRepo, actions: Actions) {
    val c = Crm.colors
    val d = load.data ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    val edit = remember(d) { mutableStateMapOf<String, WatchRule>().apply { putAll(d.rules) } }
    var confirmDefaults by remember { mutableStateOf(false) }
    val keys = d.labels.keys.toList().ifEmpty { SecurityLogic.RULE_ORDER.filter { it in d.rules } }
    SectionCard("What counts as unusual", icon = CrmIcons.ShieldCheck, hint = "Switch rules on or off and change their limits. Alerts never block anyone; they only flag.",
        action = if (open) "Hide" else "Change rules", onAction = { if (open) { edit.clear(); edit.putAll(d.rules) }; open = !open }) {
        keys.forEachIndexed { i, key ->
            val r = edit[key] ?: return@forEachIndexed
            val label = d.labels[key] ?: RuleLabel(key, "low")
            if (i > 0) Hairline(inset = 16.dp)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label.title, style = CrmText.rowTitle, color = if (r.on) c.ink else c.muted, modifier = Modifier.weight(1f, fill = false))
                            Spacer(Modifier.width(6.dp))
                            Pill(SecurityLogic.severityLabel(label.severity), severityTone(label.severity))
                        }
                        Text("Flags ${SecurityLogic.limitText(key, r)}.", style = CrmText.hint, color = c.muted)
                    }
                    CrmSwitch(r.on, { edit[key] = r.copy(on = it) }, label.title, enabled = open)
                }
                if (open && r.limit != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberBox("Limit", r.limit, Modifier.weight(1f)) { edit[key] = r.copy(limit = it.toIntOrNull() ?: 0) }
                    NumberBox("Within (minutes)", r.minutes ?: 1, Modifier.weight(1f)) { edit[key] = r.copy(minutes = it.toIntOrNull() ?: 0) }
                }
                if (open && key == "odd_hours") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberBox("From (hour 0-23)", r.start ?: 0, Modifier.weight(1f)) { edit[key] = r.copy(start = it.toIntOrNull() ?: 0) }
                    NumberBox("To (hour 0-23)", r.end ?: 0, Modifier.weight(1f)) { edit[key] = r.copy(end = it.toIntOrNull() ?: 0) }
                }
            }
        }
        if (open) {
            Hairline()
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Save rules", {
                    actions.run("Rules saved", { open = false; load.reload() }) { repo.saveRules(keys.associateWith { SecurityLogic.clampRule(it, edit[it]!!) }) }
                }, variant = ButtonVariant.Primary, icon = CrmIcons.Check, loading = actions.busy, haptic = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton("Back to defaults", { confirmDefaults = true }, icon = CrmIcons.RotateCcw, modifier = Modifier.weight(1f))
                    CrmButton("Cancel", { edit.clear(); edit.putAll(d.rules); open = false }, variant = ButtonVariant.Ghost, modifier = Modifier.weight(1f))
                }
                Text("Back to defaults fills in the standard rules here. Nothing changes until you tap Save rules.", style = CrmText.caption, color = c.muted)
            }
        } else Spacer(Modifier.height(6.dp))
    }
    if (confirmDefaults) ConfirmDialog("Use the standard rules?", "Every rule and limit below is set back to the standard values. Tap Save rules afterwards to keep them.",
        "Back to defaults", onConfirm = { confirmDefaults = false; edit.clear(); edit.putAll(d.defaults) }, onDismiss = { confirmDefaults = false })
}

@Composable
private fun NumberBox(label: String, value: Int, modifier: Modifier, onChange: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    CrmTextField(text, { v -> text = v.filter { it.isDigit() }.take(5); if (text.isNotEmpty()) onChange(text) }, modifier.widthIn(min = 100.dp), label = label,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
