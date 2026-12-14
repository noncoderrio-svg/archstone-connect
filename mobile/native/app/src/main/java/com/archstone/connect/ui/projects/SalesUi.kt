package com.archstone.connect.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.DateTimePicker
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** A sales page: the app's top bar (with back when opened from More) over the warm page background. */
@Composable
fun SalesPage(
    title: String,
    onBack: (() -> Unit)?,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(title, subtitle = subtitle, onBack = onBack, actions = actions)
            content()
        }
    }
}

/** Shows a view model's messages as toasts. */
@Composable
fun Messages(flow: Flow<String>) {
    val snackbar = LocalSnackbar.current
    LaunchedEffect(flow) { flow.collect { snackbar.showSnackbar(it) } }
}

/** Search box + a "Filters" chip with the number of filters on + "Showing x of y" (web FilterBar on a phone). */
@Composable
fun FilterBar(
    query: String,
    onQuery: (String) -> Unit,
    placeholder: String,
    active: Int,
    onFilters: (() -> Unit)?,
    shown: Int,
    total: Int,
    noun: String,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = Space.page), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchField(query, onQuery, placeholder, Modifier.weight(1f))
            if (onFilters != null) CrmChip("Filters", active > 0, onFilters, icon = Icons.Outlined.Tune, count = active.takeIf { it > 0 })
        }
        if (active > 0 || query.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Showing $shown of $total $noun", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                TextButton(onClick = onClear) { Text("Clear", style = CrmText.label, color = Crm.colors.brandInk) }
            }
        }
    }
}

/** One group of chips in the filter sheet (web FilterPill). Picking the chosen value again clears it. */
data class FilterGroup(val key: String, val label: String, val options: List<Choice>, val clearable: Boolean = true)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FilterSheet(
    groups: List<FilterGroup>,
    values: Map<String, String>,
    onChange: (String, String) -> Unit,
    onClear: () -> Unit,
    shown: Int,
    noun: String,
    onDismiss: () -> Unit,
) {
    CrmBottomSheet(onDismiss, title = "Filters", subtitle = "$shown $noun match", icon = Icons.Outlined.Tune) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            groups.filter { it.options.isNotEmpty() }.forEach { g ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(g.label, style = CrmText.label, color = Crm.colors.ink)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val current = values[g.key].orEmpty()
                        g.options.forEach { o ->
                            val on = current == o.value
                            CrmChip(o.label, on, { onChange(g.key, if (on && g.clearable) "" else o.value) }, icon = if (on) Icons.Outlined.Check else null)
                        }
                    }
                }
            }
        }
        SheetActions(primary = "Show $shown", onPrimary = onDismiss, secondary = "Clear all", onSecondary = onClear)
    }
}

/** Big numbers in a row that scrolls sideways (the web's stat grid, on a phone). */
@Composable
fun StatStrip(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/** A stat tile of a fixed width for [StatStrip]; tappable ones work as a filter and show as picked. */
@Composable
fun StripStat(label: String, value: String, t: Tone, hint: String? = null, picked: Boolean = false, alert: Boolean = false, width: Dp = 156.dp, onClick: (() -> Unit)? = null) {
    val border = if (picked) Modifier.border(2.dp, Crm.colors.brand, CrmShape.card) else Modifier
    StatTile(label, value, Modifier.width(width).then(border), t = t, hint = hint, alert = alert, onClick = onClick)
}

/** A select box (web SelectField): the label and the chosen value; tapping opens the list. */
@Composable
fun ChoiceField(label: String, value: String, options: List<Choice>, onChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val c = Crm.colors
    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CrmShape.field).background(c.surface).border(1.dp, c.line, CrmShape.field)
                .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = label) { open = true }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(label, style = CrmText.caption, color = c.muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(options.firstOrNull { it.value == value }?.label ?: value.ifEmpty { "Choose" }, style = CrmText.body,
                    color = if (enabled) c.ink else c.muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (enabled) Icon(Icons.Outlined.ExpandMore, null, tint = c.muted)
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { o ->
                DropdownMenuItem(text = { Text(o.label) }, onClick = { open = false; onChange(o.value) },
                    leadingIcon = if (o.value == value) ({ Icon(Icons.Outlined.Check, null) }) else null)
            }
        }
    }
}

/** A field that opens a calendar (date only). [min] = the first day allowed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(label: String, date: LocalDate?, onPick: (LocalDate?) -> Unit, modifier: Modifier = Modifier, min: LocalDate? = null, clearable: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    PickerBox(label, date?.let { SalesFormat.prettyDate(it.toString()) }, Icons.Outlined.CalendarMonth, { open = true }, modifier,
        onClear = if (clearable && date != null) ({ onPick(null) }) else null)
    if (open) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (date ?: min ?: LocalDate.now()).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    min == null || !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isBefore(min)
            },
        )
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                }) { Text("Done") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/** A field that opens date then time (future only, the app's DateTimePicker). */
@Composable
fun DateTimeField(label: String, at: Instant?, onPick: (Instant) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    PickerBox(label, at?.let { SalesFormat.dateTime(SalesFormat.toServer(it)) }, Icons.Outlined.Schedule, { open = true }, modifier)
    if (open) DateTimePicker(onPicked = { open = false; onPick(it) }, onDismiss = { open = false })
}

@Composable
private fun PickerBox(label: String, value: String?, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit, modifier: Modifier, onClear: (() -> Unit)? = null) {
    val c = Crm.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CrmShape.field).background(c.surface).border(1.dp, c.line, CrmShape.field)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick).padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = CrmText.caption, color = c.muted)
            Text(value ?: "Choose", style = CrmText.body, color = if (value != null) c.ink else c.muted)
        }
        if (onClear != null) {
            Box(Modifier.size(44.dp).clip(CrmShape.button).clickable(role = Role.Button, onClickLabel = "Clear", onClick = onClear), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Close, "Clear", tint = c.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** A customer found by the search (web CustomerSearch Customer). */
data class Customer(val id: Long, val name: String, val phone: String = "", val stage: String = "")

/**
 * Find a customer by name or phone (web CustomerSearch): only customers this person may see come back, because the
 * server filters them. Picking one shows it as a card with a clear button.
 */
@Composable
fun CustomerPicker(graph: AppGraph, value: Customer?, onChange: (Customer?) -> Unit, label: String = "Customer") {
    val c = Crm.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = CrmText.label, color = c.ink)
        if (value != null) {
            Row(
                Modifier.fillMaxWidth().clip(CrmShape.field).background(c.surface2).border(1.dp, c.line, CrmShape.field).padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(value.name, style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(value.phone, value.stage).filter { it.isNotBlank() }.joinToString(" · "), style = CrmText.hint, color = c.muted, maxLines = 1)
                }
                Box(Modifier.size(44.dp).clip(CrmShape.button).clickable(role = Role.Button, onClickLabel = "Choose someone else") { onChange(null) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Close, "Choose someone else", tint = c.muted)
                }
            }
            return@Column
        }
        var q by remember { mutableStateOf("") }
        var results by remember { mutableStateOf<List<Customer>>(emptyList()) }
        var loading by remember { mutableStateOf(false) }
        LaunchedEffect(q) {
            val term = q.trim()
            if (term.length < 2) { results = emptyList(); loading = false; return@LaunchedEffect }
            loading = true
            delay(250)
            results = call { graph.client.api.leads(mapOf("q" to term)) }.getOrNull()?.leads.orEmpty().take(8)
                .map { Customer(it.id, it.name, it.phone.orEmpty(), it.stage) }
            loading = false
        }
        SearchField(q, { q = it }, "Search by name or phone")
        if (q.trim().length >= 2) {
            Column(Modifier.fillMaxWidth().clip(CrmShape.field).border(1.dp, c.line, CrmShape.field).background(c.surface)) {
                when {
                    loading && results.isEmpty() -> Text("Searching…", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(14.dp))
                    results.isEmpty() -> Text("No customer found", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(14.dp))
                    else -> results.forEach { r ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onChange(r); q = "" }.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Search, null, tint = c.muted, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(r.name, style = CrmText.body, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(r.phone, style = CrmText.caption, color = c.muted)
                        }
                    }
                }
            }
        }
    }
}

/** Label / value pairs two to a row (the web's `<dl className="grid grid-cols-2">`). Blank values are left out. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FactGrid(facts: List<Pair<String, String?>>, modifier: Modifier = Modifier) {
    val shown = facts.filter { !it.second.isNullOrBlank() }
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = 2) {
        shown.forEach { (k, v) ->
            Column(Modifier.weight(1f)) {
                Text(k, style = CrmText.caption, color = Crm.colors.muted)
                Text(v!!, style = CrmText.label, color = Crm.colors.ink)
            }
        }
        if (shown.size % 2 == 1) Spacer(Modifier.weight(1f))
    }
}

/** A row of chips that pick one value (tabs with counts, web CountTabs), scrolling sideways. */
@Composable
fun CountChips(options: List<Pair<Choice, Int?>>, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    ChipRow(modifier, contentPadding = PaddingValues(horizontal = Space.page)) {
        options.forEach { (o, n) -> CrmChip(o.label, value == o.value, { onChange(o.value) }, count = n) }
    }
}

/** Today in the composition's clock (fixed in screenshot tests). */
@Composable
fun salesNow(): Instant = nowInstant()

/** Plain tone for a lead stage chip, re-exported so sales screens need one import. */
fun stageTone(stage: String): Tone = Domain.stageTone(stage)
