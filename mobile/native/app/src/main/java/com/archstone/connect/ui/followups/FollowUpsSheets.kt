@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.followups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.FollowupTask
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.DateTimePicker
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.theme.Crm
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The filters of the Follow-ups page, each with its own sheet. "Assigned to" is for managers only (web). */
enum class FilterSection(val label: String, val icon: ImageVector) {
    Due("Due", CrmIcons.CalendarDays),
    Action("Action", CrmIcons.ListChecks),
    Project("Project", CrmIcons.Building2),
    Owner("Assigned to", CrmIcons.UserRound),
}

/** What the chips and sheets show; pure so the tests check it. */
object FilterSheets {
    fun sections(manager: Boolean): List<FilterSection> =
        FilterSection.entries.filter { it != FilterSection.Owner || manager }

    /** The chip's value, or null when the filter is not in use. */
    fun valueText(s: FilterSection, ui: FollowUi): String? {
        val f = ui.filters
        return when (s) {
            FilterSection.Due -> if (f.due == FollowUpRules.Due.All) null else FollowUpRules.dueText(f)
            FilterSection.Action -> f.type
            FilterSection.Project -> f.project?.let { id -> ui.projects.firstOrNull { it.id == id }?.name ?: "#$id" }
            FilterSection.Owner -> f.owner?.let { id -> ui.owners.firstOrNull { it.id == id }?.name ?: "#$id" }
        }
    }

    /** The filters with one of them cleared (the chip's ×). */
    fun cleared(f: FollowUpRules.Filters, s: FilterSection): FollowUpRules.Filters = when (s) {
        FilterSection.Due -> f.copy(due = FollowUpRules.Due.All, from = null, to = null)
        FilterSection.Action -> f.copy(type = null)
        FilterSection.Project -> f.copy(project = null)
        FilterSection.Owner -> f.copy(owner = null)
    }

    /** A custom range: at least one end, and From never after To. */
    fun rangeProblem(from: LocalDate?, to: LocalDate?): String? = when {
        from == null && to == null -> "Pick a From or To date."
        from != null && to != null && from.isAfter(to) -> "From must be on or before To."
        else -> null
    }

    /** Long lists get a search box in their sheet. */
    const val SEARCH_FROM = 8

    fun <T> matching(items: List<T>, q: String, name: (T) -> String): List<T> =
        if (q.isBlank()) items else items.filter { name(it).contains(q.trim(), ignoreCase = true) }
}

private data class Choice(val key: String?, val label: String)

@Composable
fun FilterSheet(section: FilterSection, ui: FollowUi, onApply: (FollowUpRules.Filters) -> Unit, onDismiss: () -> Unit) {
    val f = ui.filters
    CrmBottomSheet(onDismiss = onDismiss, title = section.label, subtitle = when (section) {
        FilterSection.Due -> "When the follow-up is due"
        FilterSection.Action -> "What has to be done"
        FilterSection.Project -> "The lead's project"
        FilterSection.Owner -> "Whose follow-ups to show"
    }, icon = section.icon) {
        when (section) {
            FilterSection.Due -> DueChoices(f, onApply)
            FilterSection.Action -> ChoiceList(
                listOf(Choice(null, "All actions")) + ui.types.map { Choice(it, it) }, f.type,
            ) { onApply(f.copy(type = it)) }
            FilterSection.Project -> ChoiceList(
                listOf(Choice(null, "All projects")) + ui.projects.map { Choice(it.id.toString(), it.name) }, f.project?.toString(),
                empty = "No projects yet.",
            ) { onApply(f.copy(project = it?.toLongOrNull())) }
            FilterSection.Owner -> ChoiceList(
                listOf(Choice(null, "Everyone")) + ui.owners.map { Choice(it.id.toString(), it.name) }, f.owner?.toString(),
                empty = "Nobody to choose yet.",
            ) { onApply(f.copy(owner = it?.toLongOrNull())) }
        }
    }
}

@Composable
private fun ChoiceList(choices: List<Choice>, selected: String?, empty: String = "Nothing to choose yet.", onPick: (String?) -> Unit) {
    var q by remember { mutableStateOf("") }
    if (choices.size > FilterSheets.SEARCH_FROM) SearchField(q, { q = it }, "Search")
    val shown = FilterSheets.matching(choices, q) { it.label }
    CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(shown, key = { it.key ?: "__all" }) { ch ->
                val on = ch.key == selected
                ListRow(
                    ch.label,
                    titleColor = if (on) Crm.colors.brandInk else null,
                    trailing = { if (on) Icon(CrmIcons.Check, "Selected", tint = Crm.colors.brandInk) },
                    onClick = { onPick(ch.key) },
                )
                Hairline(inset = 16.dp)
            }
        }
    }
    if (choices.size <= 1) Text(empty, style = CrmText.hint, color = Crm.colors.muted)
}

private val DAY_TEXT = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DueChoices(f: FollowUpRules.Filters, onApply: (FollowUpRules.Filters) -> Unit) {
    var from by remember { mutableStateOf(f.from) }
    var to by remember { mutableStateOf(f.to) }
    var picking by remember { mutableStateOf<String?>(null) }
    CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(FollowUpRules.Due.CHOICES, key = { it.name }) { d ->
                val on = f.due == d
                ListRow(
                    d.label,
                    titleColor = if (on) Crm.colors.brandInk else null,
                    trailing = { if (on) Icon(CrmIcons.Check, "Selected", tint = Crm.colors.brandInk) },
                    onClick = { onApply(f.copy(due = d, from = null, to = null)) },
                )
                Hairline(inset = 16.dp)
            }
        }
    }
    SectionHeader("Custom range")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CrmButton(from?.format(DAY_TEXT) ?: "From date", { picking = "from" }, Modifier.weight(1f), icon = CrmIcons.CalendarDays)
        CrmButton(to?.format(DAY_TEXT) ?: "To date", { picking = "to" }, Modifier.weight(1f), icon = CrmIcons.CalendarDays)
    }
    val problem = if (from != null && to != null) FilterSheets.rangeProblem(from, to) else null
    if (problem != null) ErrorNote(problem)
    CrmButton(
        "Apply range", { onApply(f.copy(due = FollowUpRules.Due.Custom, from = from, to = to)) }, Modifier.fillMaxWidth(),
        ButtonVariant.Primary, ButtonSize.Lg, enabled = FilterSheets.rangeProblem(from, to) == null, haptic = true,
    )
    picking?.let { which ->
        val start = (if (which == "from") from else to) ?: LocalDate.now(Domain.IST)
        val state = rememberDatePickerState(initialSelectedDateMillis = start.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    val day = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    if (which == "from") from = day else to = day
                    picking = null
                }) { Text("Done") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/**
 * Snooze / Reschedule (web Snooze menu + "Move follow-up for …" dialog): quick times, or a date and time of your own.
 * A time that has passed can't be used (the server refuses it too).
 */
@Composable
fun SnoozeSheet(
    task: FollowupTask,
    now: Instant,
    onSnooze: (Domain.Snooze) -> Unit,
    onReschedule: (Instant) -> Unit,
    onDismiss: () -> Unit,
    initialChosen: Instant? = null,
) {
    var chosen by remember { mutableStateOf(initialChosen) }
    var picking by remember { mutableStateOf(false) }
    CrmBottomSheet(
        onDismiss = onDismiss,
        title = "Move follow-up for ${task.leadName ?: "this lead"}",
        subtitle = "${task.type} · now ${Domain.dueLabel(CrmTime.parse(task.dueAt), now).lowercase()}",
        icon = CrmIcons.AlarmClock, iconTone = Domain.Tone.Warn,
    ) {
        CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Column {
                FollowUpRules.snoozeChoices(now).forEach { s ->
                    ListRow(s.label, icon = if (s.at != null) CrmIcons.Sunrise else CrmIcons.Clock, iconTone = Domain.Tone.Warn, onClick = { onSnooze(s) })
                    Hairline(inset = 16.dp)
                }
                ListRow(
                    "Choose date and time",
                    subtitle = chosen?.let { "New date and time: " + CrmTime.friendly(CrmTime.toDb(it)) },
                    icon = CrmIcons.CalendarClock, iconTone = Domain.Tone.Brand, chevron = true,
                    onClick = { picking = true },
                )
            }
        }
        val past = FollowUpRules.pastTime(chosen, now)
        if (past) ErrorNote("That time has already passed. Pick a time ahead.")
        if (chosen != null) SheetActions("Move", { chosen?.let(onReschedule) }, secondary = "Cancel", onSecondary = onDismiss, enabled = !past)
    }
    if (picking) DateTimePicker(onPicked = { picking = false; chosen = it }, onDismiss = { picking = false })
}
