package com.archstone.connect.ui.bookings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.projects.BookingRow
import com.archstone.connect.ui.projects.Choice
import com.archstone.connect.ui.projects.DatePresets
import com.archstone.connect.ui.projects.FilterBar
import com.archstone.connect.ui.projects.FilterGroup
import com.archstone.connect.ui.projects.FilterSheet
import com.archstone.connect.ui.projects.Messages
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesPage
import com.archstone.connect.ui.projects.StatStrip
import com.archstone.connect.ui.projects.StripStat
import com.archstone.connect.ui.projects.choices
import com.archstone.connect.ui.projects.optionsFrom
import com.archstone.connect.ui.projects.salesNow
import com.archstone.connect.ui.theme.Crm

/**
 * Bookings (web /bookings): totals, search and filters, and one card per booking with its handover stage and, when
 * payment follow-up is on, how much is collected. Tapping a booking opens it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookingsScreen(vm: BookingsViewModel, onBack: (() -> Unit)?, onOpenBooking: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    Messages(vm.messages)
    val now = salesNow()
    val pay = vm.payments
    val f = ui.filters
    val rows = remember(ui.bookings, f, now) { BookingRules.filter(ui.bookings, f, now) }
    val t = remember(rows) { BookingRules.totals(rows) }
    var filtersOpen by remember { mutableStateOf(false) }

    SalesPage(stringResource(R.string.sales_bookings_title), onBack,
        subtitle = stringResource(if (pay) R.string.sales_bookings_subtitle_pay else R.string.sales_bookings_subtitle)) {
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
            when {
                ui.loading && ui.bookings.isEmpty() -> SkeletonCards(5)
                ui.error != null && ui.bookings.isEmpty() -> ErrorState(ui.error!!, { vm.load() })
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    item("stats") {
                        StatStrip(Modifier.padding(top = 12.dp)) {
                            StripStat("Active bookings", t.active.toString(), Tone.Accent)
                            StripStat("Booking value", SalesFormat.lakhs(t.value), Tone.Brand)
                            if (pay) StripStat("Collected", SalesFormat.lakhs(t.collected), Tone.Ok, t.collectedPercent?.let { "$it% collected" })
                            if (pay) StripStat("With overdue payments", t.withOverdue.toString(), if (t.withOverdue > 0) Tone.Danger else Tone.Slate, alert = t.withOverdue > 0, width = 176.dp)
                        }
                    }
                    item("filters") {
                        FilterBar(f.q, vm::setQuery, stringResource(R.string.sales_bookings_search), f.active, { filtersOpen = true },
                            rows.size, ui.bookings.size, "bookings", vm::clearFilters)
                    }
                    when {
                        ui.bookings.isEmpty() -> item("empty") {
                            EmptyState(Icons.Outlined.Key, stringResource(R.string.sales_bookings_empty_title), stringResource(R.string.sales_bookings_empty_line))
                        }
                        rows.isEmpty() -> item("none") {
                            EmptyState(Icons.Outlined.Key, stringResource(R.string.sales_bookings_none_match), stringResource(R.string.sales_clear_filter))
                        }
                        else -> items(rows, key = { it.id }) { b -> BookingCard(b, pay, Modifier.padding(horizontal = Space.page)) { onOpenBooking(b.id) } }
                    }
                }
            }
        }
    }

    if (filtersOpen) {
        FilterSheet(
            groups = listOfNotNull(
                FilterGroup("date", "Booked", DatePresets.PAST),
                FilterGroup("status", "Status", optionsFrom(ui.bookings) { it.status }),
                FilterGroup("project", "Project", optionsFrom(ui.bookings) { it.projectName }),
                FilterGroup("handover", "Handover", choices(*BookingRules.HANDOVER_STAGES.toTypedArray())),
                if (pay) FilterGroup("payment", "Payments", listOf(Choice("overdue", "Overdue"), Choice("clear", "On track"), Choice("none", "No schedule"))) else null,
                FilterGroup("sort", "Sort", listOf(Choice("", "Newest first"), Choice("value", "Highest value"), Choice("balance", "Largest balance")), clearable = false),
            ),
            values = f.values(), onChange = vm::setFilter, onClear = vm::clearFilters, shown = rows.size, noun = "bookings",
            onDismiss = { filtersOpen = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookingCard(b: BookingRow, pay: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Crm.colors
    CrmCard(modifier, onClick = onClick, tone = if (pay && b.overdue > 0) Tone.Danger else null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(b.leadName)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(b.leadName, style = CrmText.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${b.projectName.orEmpty()} · Tower ${b.tower.orEmpty()} · ${b.unitNumber.orEmpty()}", style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (b.status == "cancelled") Pill("Cancelled", Tone.Danger)
                if (pay && b.overdue > 0) Pill("${b.overdue} overdue", Tone.Danger)
                if (pay && b.milestones == 0 && b.status == "active") Pill("No schedule", Tone.Warn)
                Pill(b.handoverStatus, Tone.Brand, icon = Icons.Outlined.Bookmarks)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pay) "${SalesFormat.lakhs(b.collectedLakhs)} of ${SalesFormat.lakhs(b.amountLakhs)}" else SalesFormat.lakhs(b.amountLakhs),
                    style = CrmText.label, color = c.ink, modifier = Modifier.weight(1f),
                )
                if (b.discountPercent > 0) Text("${BookingRules.num(b.discountPercent)}% discount", style = CrmText.caption, color = c.muted)
            }
            if (pay && b.amountLakhs > 0 && b.status == "active") {
                ProgressBar((b.collectedLakhs / b.amountLakhs).toFloat(), t = if (b.overdue > 0) Tone.Danger else Tone.Ok, height = 6.dp)
            }
        }
    }
}
