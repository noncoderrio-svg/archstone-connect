package com.archstone.connect.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.design.brandGradient
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.projects.CalendarEvent
import com.archstone.connect.ui.projects.Choice
import com.archstone.connect.ui.projects.CountChips
import com.archstone.connect.ui.projects.Messages
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesPage
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.projects.salesNow
import com.archstone.connect.ui.theme.Crm
import java.time.LocalDate

private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/**
 * Calendar (web /calendar): follow-ups and site visits on a month grid. On a phone the grid shows dots per day and the
 * chosen day's list sits under it, so every item is readable and tappable (the web squeezes names into each cell).
 */
@Composable
fun CalendarScreen(vm: CalendarViewModel, onBack: (() -> Unit)?, onOpenLead: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    Messages(vm.messages)
    val today = SalesFormat.today(salesNow())
    val rows = remember(ui.events, ui.q, ui.kind) { CalendarRules.filter(ui.events, ui.q, ui.kind) }
    val byDay = remember(rows) { CalendarRules.byDay(rows) }
    val days = remember(ui.month) { CalendarRules.grid(ui.month) }
    val dayItems = byDay[ui.selected].orEmpty()

    SalesPage(stringResource(R.string.sales_calendar_title), onBack, subtitle = stringResource(R.string.sales_calendar_subtitle)) {
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
            item("month") {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = Space.page, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous month", { vm.shift(-1) }, tint = Crm.colors.ink)
                    Text(SalesFormat.month(ui.month), style = CrmText.cardTitle, color = Crm.colors.ink, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                    IconAction(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next month", { vm.shift(1) }, tint = Crm.colors.ink)
                    Spacer(Modifier.width(4.dp))
                    CrmButton(stringResource(R.string.sales_calendar_today), vm::goToday, size = ButtonSize.Sm)
                }
            }
            item("search") { SearchField(ui.q, vm::setQuery, stringResource(R.string.sales_calendar_search), Modifier.padding(horizontal = Space.page)) }
            item("kind") {
                CountChips(
                    listOf(
                        Choice("", "All") to rows.size.takeIf { ui.kind.isEmpty() },
                        Choice("visit", "Site visits") to ui.events.count { it.kind == "visit" && CalendarRules.filter(listOf(it), ui.q, "").isNotEmpty() },
                        Choice("task", "Follow-ups") to ui.events.count { it.kind == "task" && CalendarRules.filter(listOf(it), ui.q, "").isNotEmpty() },
                    ),
                    ui.kind, vm::setKind,
                )
            }
            item("legend") {
                Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Legend("Site visit", Tone.Brand)
                    Legend("Follow-up", Tone.Violet)
                    Text("${rows.size} in view", style = CrmText.caption, color = Crm.colors.muted)
                }
            }
            ui.error?.let { item("error") { ErrorNote(it, Modifier.padding(horizontal = Space.page)) { vm.load() } } }
            item("grid") { MonthGrid(days, ui.month, ui.selected, today, byDay, vm::select) }
            item("day") {
                Text(
                    (if (ui.selected == today) "Today, " else "") + SalesFormat.dayLong(ui.selected),
                    style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
                )
            }
            if (dayItems.isEmpty()) {
                item("empty") {
                    EmptyState(Icons.Outlined.EventAvailable, stringResource(R.string.sales_calendar_nothing), stringResource(R.string.sales_calendar_nothing_line))
                }
            } else {
                item("list") {
                    CrmCard(Modifier.padding(horizontal = Space.page), padding = PaddingValues(0.dp)) {
                        Column {
                            dayItems.forEachIndexed { i, e ->
                                if (i > 0) Hairline(inset = 16.dp)
                                EventRow(e) { onOpenLead(e.leadId) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Legend(label: String, t: Tone) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(tone(t).dot))
        Spacer(Modifier.width(6.dp))
        Text(label, style = CrmText.caption, color = Crm.colors.muted)
    }
}

@Composable
private fun EventRow(e: CalendarEvent, onClick: () -> Unit) {
    val visit = e.kind == "visit"
    ListRow(
        title = e.leadName,
        subtitle = listOfNotNull(SalesFormat.time(e.at), e.title, e.owner).joinToString(" · "),
        icon = if (visit) Icons.Outlined.LocationOn else Icons.Outlined.AlarmOn,
        iconTone = if (visit) Tone.Brand else Tone.Violet,
        trailing = { Pill(if (visit) "Site visit" else "Follow-up", if (visit) Tone.Brand else Tone.Violet) },
        chevron = true,
        onClick = onClick,
    )
}

@Composable
private fun MonthGrid(days: List<LocalDate>, month: LocalDate, selected: LocalDate, today: LocalDate, byDay: Map<LocalDate, List<CalendarEvent>>, onSelect: (LocalDate) -> Unit) {
    val c = Crm.colors
    CrmCard(Modifier.padding(horizontal = Space.page), padding = PaddingValues(8.dp)) {
        Column {
            Row(Modifier.fillMaxWidth()) {
                WEEKDAYS.forEach { d ->
                    Text(d.uppercase(), style = CrmText.caption.copy(fontWeight = FontWeight.SemiBold), color = c.muted, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(vertical = 4.dp))
                }
            }
            days.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    week.forEach { d ->
                        val items = byDay[d].orEmpty()
                        val inMonth = d.month == month.month
                        val isSel = d == selected
                        Column(
                            Modifier.weight(1f).height(52.dp).padding(2.dp).clip(CrmShape.button)
                                .then(if (isSel) Modifier.background(c.brandSoft).border(1.dp, c.brand.copy(alpha = 0.4f), CrmShape.button) else Modifier)
                                .clickable(role = Role.Button) { onSelect(d) }
                                .semantics { contentDescription = "${SalesFormat.dayLong(d)}, ${items.size} items" },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            val isToday = d == today
                            Box(
                                Modifier.size(26.dp).clip(CircleShape).then(if (isToday) Modifier.background(brandGradient()) else Modifier),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(d.dayOfMonth.toString(), style = CrmText.label.copy(fontWeight = if (isToday || isSel) FontWeight.Bold else FontWeight.Medium),
                                    color = when { isToday -> c.onBrand; !inMonth -> c.muted.copy(alpha = 0.6f); else -> c.ink })
                            }
                            Spacer(Modifier.height(3.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                items.take(3).forEach { e ->
                                    Box(Modifier.size(5.dp).clip(CircleShape).background(tone(if (e.kind == "visit") Tone.Brand else Tone.Violet).dot))
                                }
                                if (items.size > 3) Text("+${items.size - 3}", style = CrmText.caption.copy(fontSize = CrmText.count.fontSize), color = c.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}
