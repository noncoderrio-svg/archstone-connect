package com.archstone.connect.ui.leads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.theme.Crm
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Everything the filter sheet needs to show its choices. */
data class FilterChoices(
    val projects: List<LeadProject>,
    val people: List<FilterOption>,
    val labels: List<String>,
    val actions: List<String>,
    val campaigns: LeadCampaigns,
    val saved: List<SavedFilter>,
)

/** One row of the sheet: a web filter pill. */
private enum class FilterKey(val title: String) {
    Created("Created"), Task("Task status"), Action("Action"), Result("Call result"), Source("Source"),
    Campaign("Campaign"), Adset("Ad set"), Ad("Ad"), Score("Score"), Project("Project"), Owner("Assigned to"),
    Label("Label"), Budget("Budget"), BudgetMax("Max budget"), HomeType("Home type"), Sort("Sort"), Saved("Saved view"),
}

/**
 * All the web Leads filters in one bottom sheet (phones: one list, each row opens its choices in place).
 * Changes are a draft until "Show leads"; "Clear all" keeps the sort, like the web.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterSheet(
    current: LeadFilters,
    choices: FilterChoices,
    onCampaignDraft: (LeadFilters) -> Unit,
    onApply: (LeadFilters) -> Unit,
    onApplySaved: (SavedFilter) -> Unit,
    onDeleteSaved: (SavedFilter) -> Unit,
    onSaveView: () -> Unit,
    onDismiss: () -> Unit,
    initialKey: String? = null,
) {
    var draft by remember { mutableStateOf(current) }
    var open by rememberSaveable { mutableStateOf(initialKey?.let { k -> FilterKey.entries.firstOrNull { it.name == k } }) }
    LaunchedEffect(draft.campaign, draft.adset) { onCampaignDraft(draft) }

    CrmBottomSheet(
        onDismiss = onDismiss,
        title = open?.title ?: "Filters",
        subtitle = if (open == null) "${draft.activeCount} on" else null,
        icon = if (open == null) CrmIcons.SlidersHorizontal else null,
    ) {
        val key = open
        if (key == null) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                FilterKey.entries.forEach { k ->
                    if (k == FilterKey.Saved && choices.saved.isEmpty()) return@forEach
                    FilterRow(k.title, valueOf(k, draft, choices), active = isActive(k, draft)) { open = k }
                    Hairline()
                }
                if (current.active.isNotEmpty()) {
                    CrmButton("Save this view", onSaveView, Modifier.fillMaxWidth().padding(top = 12.dp), ButtonVariant.Soft, icon = CrmIcons.Pin)
                }
            }
            SheetActions("Show leads", { onApply(draft) }, secondary = "Clear all", onSecondary = { draft = draft.cleared() })
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.AutoMirrored.Outlined.ArrowBack, "Back to all filters", { open = null })
                Text("All filters", style = CrmText.hint, color = Crm.colors.muted)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Choices(key, draft, choices, onChange = { draft = it }, onSaved = onApplySaved, onDeleteSaved = onDeleteSaved, done = { open = null })
            }
            SheetActions("Show leads", { onApply(draft) }, secondary = "Back", onSecondary = { open = null })
        }
    }
}

private fun isActive(k: FilterKey, f: LeadFilters): Boolean = when (k) {
    FilterKey.Created -> f.date.isNotEmpty(); FilterKey.Task -> f.task.isNotEmpty(); FilterKey.Action -> f.action.isNotEmpty()
    FilterKey.Result -> f.disposition.isNotEmpty(); FilterKey.Source -> f.source.isNotEmpty(); FilterKey.Campaign -> f.campaign.isNotEmpty()
    FilterKey.Adset -> f.adset.isNotEmpty(); FilterKey.Ad -> f.ad.isNotEmpty(); FilterKey.Score -> f.temperature.isNotEmpty()
    FilterKey.Project -> f.project.isNotEmpty(); FilterKey.Owner -> f.owner.isNotEmpty(); FilterKey.Label -> f.label.isNotEmpty()
    FilterKey.Budget -> f.budget.isNotEmpty(); FilterKey.BudgetMax -> f.budgetMax.isNotEmpty(); FilterKey.HomeType -> f.configuration.isNotEmpty()
    FilterKey.Sort -> f.sort.isNotEmpty(); FilterKey.Saved -> false
}

private fun valueOf(k: FilterKey, f: LeadFilters, c: FilterChoices): String = when (k) {
    FilterKey.Created -> FilterText.created(f)
    FilterKey.Task -> FilterText.tasks(f.task)
    FilterKey.Action -> f.action.ifEmpty { "All" }
    FilterKey.Result -> f.disposition.ifEmpty { "All" }
    FilterKey.Source -> f.source.ifEmpty { "All" }
    FilterKey.Campaign -> f.campaign.ifEmpty { "All" }
    FilterKey.Adset -> f.adset.ifEmpty { "All" }
    FilterKey.Ad -> f.ad.ifEmpty { "All" }
    FilterKey.Score -> f.temperature.ifEmpty { "All" }
    FilterKey.Project -> FilterText.pick(c.projects.map { FilterOption(it.id.toString(), it.name) }, f.project)
    FilterKey.Owner -> FilterText.pick(c.people, f.owner)
    FilterKey.Label -> f.label.ifEmpty { "All" }
    FilterKey.Budget -> FilterText.pick(LeadOptions.BUDGETS, f.budget)
    FilterKey.BudgetMax -> FilterText.budgetMax(f.budgetMax)
    FilterKey.HomeType -> f.configuration.ifEmpty { "All" }
    FilterKey.Sort -> FilterText.pick(LeadOptions.SORTS, f.sort, "Latest activity")
    FilterKey.Saved -> "Choose"
}

@Composable
private fun FilterRow(title: String, value: String, active: Boolean, onClick: () -> Unit) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = "Change $title", onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
        Text(value, style = CrmText.body, color = if (active) c.brandInk else c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = c.muted)
    }
}

/** A single-choice row: the whole row is the target, a tick shows the chosen one. */
@Composable
internal fun OptionRow(label: String, chosen: Boolean, count: Int? = null, onClick: () -> Unit) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = chosen }.clickable(role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = CrmText.body.copy(fontSize = CrmText.rowTitle.fontSize), color = if (chosen) c.brandInk else c.ink, modifier = Modifier.weight(1f))
        if (count != null) { Text(count.toString(), style = CrmText.count, color = c.muted); Spacer(Modifier.width(8.dp)) }
        if (chosen) Icon(Icons.Outlined.Check, null, Modifier.size(20.dp), tint = c.brand) else Spacer(Modifier.size(20.dp))
    }
}

@Composable
private fun ColumnScope.Single(options: List<FilterOption>, value: String, all: String? = "All", onPick: (String) -> Unit) {
    if (all != null) OptionRow(all, value.isEmpty()) { onPick("") }
    if (options.isEmpty()) Text("Nothing to choose yet.", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(vertical = 12.dp))
    options.forEach { o -> OptionRow(o.label, value == o.value, o.count) { onPick(o.value) } }
}

@Composable
private fun ColumnScope.Choices(
    key: FilterKey,
    f: LeadFilters,
    c: FilterChoices,
    onChange: (LeadFilters) -> Unit,
    onSaved: (SavedFilter) -> Unit,
    onDeleteSaved: (SavedFilter) -> Unit,
    done: () -> Unit,
) {
    val pick: (String, String) -> Unit = { k, v -> onChange(f.with(k, v)); done() }
    when (key) {
        FilterKey.Created -> CreatedChoices(f, onChange, done)
        FilterKey.Task -> {
            val picked = f.task.split(',').filter { it.isNotEmpty() }.toSet()
            LeadOptions.TASK_STATES.forEach { o ->
                CheckRow(o.label, o.value in picked, { on ->
                    val next = if (on) picked + o.value else picked - o.value
                    onChange(f.copy(task = LeadOptions.TASK_STATES.map { it.value }.filter { it in next }.joinToString(",")))
                })
            }
        }
        FilterKey.Action -> Single(LeadOptions.plain(c.actions), f.action) { pick("action", it) }
        FilterKey.Result -> Single(LeadOptions.plain(Domain.DISPOSITIONS), f.disposition) { pick("disposition", it) }
        FilterKey.Source -> Single(LeadOptions.plain(LeadOptions.SOURCES), f.source) { pick("source", it) }
        FilterKey.Campaign -> Single(LeadOptions.plain(c.campaigns.campaigns), f.campaign) { pick("campaign", it) }
        FilterKey.Adset -> Single(LeadOptions.plain(c.campaigns.adsets), f.adset) { pick("adset", it) }
        FilterKey.Ad -> Single(LeadOptions.plain(c.campaigns.ads), f.ad) { pick("ad", it) }
        FilterKey.Score -> Single(LeadOptions.plain(LeadOptions.SCORES), f.temperature) { pick("temperature", it) }
        FilterKey.Project -> Single(c.projects.map { FilterOption(it.id.toString(), it.name) }, f.project) { pick("project", it) }
        FilterKey.Owner -> Single(c.people, f.owner) { pick("owner", it) }
        FilterKey.Label -> Single(LeadOptions.plain(c.labels), f.label) { pick("label", it) }
        FilterKey.Budget -> Single(LeadOptions.BUDGETS, f.budget) { pick("budget", it) }
        FilterKey.BudgetMax -> BudgetMax(f, onChange, done)
        FilterKey.HomeType -> Single(LeadOptions.plain(LeadOptions.HOME_TYPES), f.configuration) { pick("configuration", it) }
        FilterKey.Sort -> Single(LeadOptions.SORTS.drop(1), f.sort, all = LeadOptions.SORTS.first().label) { pick("sort", it) }
        FilterKey.Saved -> c.saved.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { OptionRow(s.name, false) { onSaved(s) } }
                IconAction(CrmIcons.Trash2, "Remove view ${s.name}", { onDeleteSaved(s) })
            }
        }
    }
}

@Composable
private fun BudgetMax(f: LeadFilters, onChange: (LeadFilters) -> Unit, done: () -> Unit) {
    val max = LeadOptions.BUDGET_MAX
    var draft by remember { mutableFloatStateOf((f.budgetMax.toIntOrNull() ?: max).toFloat()) }
    val c = Crm.colors
    Text("Up to ${LeadOptions.lakhs(draft.toInt())}", style = CrmText.cardTitle, color = c.ink, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    Slider(
        value = draft, onValueChange = { draft = (Math.round(it / LeadOptions.BUDGET_STEP) * LeadOptions.BUDGET_STEP).toFloat() },
        valueRange = LeadOptions.BUDGET_MIN.toFloat()..max.toFloat(),
        colors = SliderDefaults.colors(thumbColor = c.brand, activeTrackColor = c.brand, inactiveTrackColor = c.line),
    )
    Row(Modifier.fillMaxWidth()) {
        Text(LeadOptions.lakhs(LeadOptions.BUDGET_MIN), style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f))
        Text(LeadOptions.lakhs(max), style = CrmText.caption, color = c.muted)
    }
    CrmButton("Use this budget", {
        // At the top of the range means "any budget", as on the web.
        onChange(f.copy(budgetMax = if (draft.toInt() >= max) "" else draft.toInt().toString())); done()
    }, Modifier.fillMaxWidth().padding(top = 8.dp), ButtonVariant.Soft)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.CreatedChoices(f: LeadFilters, onChange: (LeadFilters) -> Unit, done: () -> Unit) {
    var picking by remember { mutableStateOf<String?>(null) }
    OptionRow("All time", f.date.isEmpty()) { onChange(f.copy(date = "", from = "", to = "")); done() }
    LeadOptions.DATE_PRESETS.forEach { o -> OptionRow(o.label, f.date == o.value) { onChange(f.copy(date = o.value, from = "", to = "")); done() } }
    OptionRow("Custom range", f.date == "custom") { picking = "from" }
    if (f.date == "custom" || picking != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
            CrmButton("From ${f.from.ifEmpty { "…" }}", { picking = "from" }, Modifier.weight(1f), ButtonVariant.Secondary, icon = CrmIcons.CalendarDays)
            CrmButton("To ${f.to.ifEmpty { "…" }}", { picking = "to" }, Modifier.weight(1f), ButtonVariant.Secondary, icon = CrmIcons.CalendarDays)
        }
    }
    val which = picking
    if (which != null) {
        val start = (if (which == "from") f.from else f.to).let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val state = rememberDatePickerState(initialSelectedDateMillis = start?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                CrmButton("Use date", {
                    val day = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    if (day != null) {
                        var next = if (which == "from") f.copy(date = "custom", from = day) else f.copy(date = "custom", to = day)
                        // Keep the range the right way round.
                        if (next.from.isNotEmpty() && next.to.isNotEmpty() && next.from > next.to) next = next.copy(from = next.to, to = next.from)
                        onChange(next)
                    }
                    picking = null
                }, variant = ButtonVariant.Primary)
            },
            dismissButton = { CrmButton("Cancel", { picking = null }, variant = ButtonVariant.Ghost) },
        ) { DatePicker(state) }
    }
}
