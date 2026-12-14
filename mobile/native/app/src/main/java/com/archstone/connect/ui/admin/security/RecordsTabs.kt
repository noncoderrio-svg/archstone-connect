@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.theme.Crm

// ------------------------------------------------------------------------------------------
// Deleted leads (web Settings.tsx DeletedLeads): search, Deleted period, Restore with a confirm.
// ------------------------------------------------------------------------------------------

val PERIOD_OPTIONS = SecurityLogic.Period.entries.filter { it != SecurityLogic.Period.All }.map { Option(it.name, it.label) }

fun filterDeleted(all: List<DeletedLead>, q: String, period: String, now: java.time.Instant): List<DeletedLead> {
    val p = SecurityLogic.Period.entries.firstOrNull { it.name == period } ?: SecurityLogic.Period.All
    val words = q.trim().lowercase()
    return all.filter { l ->
        (words.isEmpty() || listOfNotNull(l.name, l.stage, l.source).any { it.lowercase().contains(words) }) && SecurityLogic.inPeriod(l.deletedAt, p, now)
    }
}

fun LazyListScope.deletedItems(all: List<DeletedLead>, rows: List<DeletedLead>, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    item("deleted-count") {
        Text(if (rows.size == all.size) "${all.size} deleted leads" else "${rows.size} of ${all.size} deleted leads",
            style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
    if (rows.isEmpty()) item("deleted-empty") {
        CrmCard { EmptyState(CrmIcons.Trash2, "No deleted leads", if (all.isEmpty()) "Leads someone deletes appear here, ready to restore." else "Nothing matches these filters.") }
    }
    items(rows.size, key = { "del-${rows[it].id}" }) { i -> DeletedRow(rows[i], repo, actions, reload) }
    if (all.size >= 200) item("deleted-more") {
        Text("Showing the 200 most recently deleted.", style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun DeletedRow(l: DeletedLead, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val c = Crm.colors
    var asking by remember { mutableStateOf(false) }
    CrmCard(padding = PaddingValues(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(l.name, style = CrmText.rowTitle, color = c.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    l.stage?.takeIf { it.isNotBlank() }?.let { StageChip(it) }
                    l.source?.takeIf { it.isNotBlank() }?.let { Pill(it, Tone.Slate) }
                }
                Text("Deleted ${SecurityLogic.dateTime(l.deletedAt)}", style = CrmText.hint, color = c.muted)
            }
            CrmButton("Restore", { asking = true }, size = ButtonSize.Sm, icon = CrmIcons.Undo2, enabled = !actions.busy)
        }
    }
    if (asking) ConfirmDialog("Restore ${l.name}?", "The lead comes back to the lists with its history, owner and follow-ups.", "Restore",
        onConfirm = { asking = false; actions.run("Lead restored", reload) { repo.restore(l.id) } }, onDismiss = { asking = false })
}

// ------------------------------------------------------------------------------------------
// Audit log (web components/AuditLog.tsx): search, Who, Kind of action, Period, Sensitive only, day headers, expandable rows.
// ------------------------------------------------------------------------------------------

fun LazyListScope.auditItems(page: AuditPage, sensitiveOnly: Boolean, filtered: Boolean, onOpenLead: (Long) -> Unit) {
    val entries = if (sensitiveOnly) page.entries.filter { SecurityLogic.isSensitive(it.action) } else page.entries
    item("audit-count") {
        Text("${entries.size} entries", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
    if (entries.isEmpty()) item("audit-empty") {
        CrmCard { EmptyState(CrmIcons.Search, "No entries", if (filtered || sensitiveOnly) "Nothing matches these filters." else "Nothing has been recorded yet.") }
    }
    var lastDay = ""
    entries.forEach { e ->
        val day = SecurityLogic.dayOf(e.createdAt)
        if (day != lastDay) {
            lastDay = day
            item("day-${e.id}") { Text(day, style = CrmText.overline, color = Crm.colors.muted, modifier = Modifier.padding(start = 4.dp, top = 6.dp)) }
        }
        item("audit-${e.id}") { AuditRow(e, onOpenLead) }
    }
    if (page.entries.size >= 500) item("audit-more") {
        Text("Showing the latest 500 entries. Narrow the dates or search to see older ones.", style = CrmText.caption, color = Crm.colors.muted,
            modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun AuditRow(e: AuditEntry, onOpenLead: (Long) -> Unit) {
    val c = Crm.colors
    var open by rememberSaveable(e.id) { mutableStateOf(false) }
    val sensitive = SecurityLogic.isSensitive(e.action)
    val target = e.entityKey
    val leadId = if (e.entity == "lead") target?.toLongOrNull() else null
    CrmCard(onClick = { open = !open }, padding = PaddingValues(12.dp), tone = if (sensitive) Tone.Warn else null) {
        Column(Modifier.animateContentSize()) {
            Row(verticalAlignment = Alignment.Top) {
                Text(SecurityLogic.timeOf(e.createdAt), style = CrmText.caption, color = c.muted, modifier = Modifier.width(64.dp).padding(top = 2.dp))
                Column(Modifier.weight(1f)) {
                    Text(buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(e.actor ?: "The system") }
                        append(" ")
                        append(SecurityLogic.actionSentence(e.action))
                    }, style = CrmText.body, color = c.ink)
                    if (!e.detail.isNullOrBlank()) Text(e.detail, style = CrmText.hint, color = c.muted, maxLines = if (open) Int.MAX_VALUE else 2)
                    if (sensitive) { Spacer(Modifier.size(4.dp)); Pill("Sensitive", Tone.Warn, icon = CrmIcons.ShieldAlert) }
                }
                Icon(CrmIcons.ChevronRight, if (open) "Less" else "More", Modifier.size(20.dp).rotate(if (open) -90f else 90f), tint = c.muted)
            }
            if (open) {
                Column(Modifier.padding(start = 64.dp, top = 8.dp)) {
                    DetailLine("Kind", SecurityLogic.areaLabel(e.action.substringBefore('.')))
                    DetailLine("Action", e.action)
                    if (target != null) DetailLine("About", "${SecurityLogic.humanize(e.entity ?: "item").replaceFirstChar { it.uppercase() }} $target")
                    DetailLine("When", SecurityLogic.dateTime(e.createdAt))
                    DetailLine("Network address", e.ip)
                    if (leadId != null) CrmButton("Open lead $leadId", { onOpenLead(leadId) }, size = ButtonSize.Sm, icon = CrmIcons.ExternalLink)
                }
            }
        }
    }
}

/** The Who / Kind / Period / Sensitive filter row for the audit log. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AuditFilters(
    people: List<Option>, groups: List<String>, actor: String, onActor: (String) -> Unit, group: String, onGroup: (String) -> Unit,
    period: String, onPeriod: (String) -> Unit, sensitive: Boolean, onSensitive: (Boolean) -> Unit,
) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PickerChip("Period", PERIOD_OPTIONS, period, onPeriod, "All time")
        PickerChip("Who", people, actor, onActor, "Everyone")
        PickerChip("Kind of action", groups.map { Option(it, SecurityLogic.areaLabel(it)) }, group, onGroup, "All")
        CrmChip("Sensitive only", sensitive, { onSensitive(!sensitive) }, icon = CrmIcons.ShieldAlert)
    }
}
