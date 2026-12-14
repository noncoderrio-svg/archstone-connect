package com.archstone.connect.ui.projects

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
import androidx.compose.material.icons.outlined.Domain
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
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.theme.Crm

/** Projects & Units (web /projects): search, filters and sort, then one card per project with its availability; "Add project" for settings.manage. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(vm: ProjectsViewModel, onBack: (() -> Unit)?, onOpenProject: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    Messages(vm.messages)
    val f = ui.filters
    val rows = remember(ui.projects, f) { ProjectRules.filter(ui.projects, f) }
    var filtersOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    SalesPage(stringResource(R.string.sales_projects_title), onBack, subtitle = stringResource(R.string.sales_projects_subtitle), actions = {
        // web: "Add project" for settings.manage.
        if (vm.canAdd) com.archstone.connect.ui.design.CrmButton("Add project", { adding = true }, variant = com.archstone.connect.ui.design.ButtonVariant.Primary,
            size = com.archstone.connect.ui.design.ButtonSize.Sm, icon = com.archstone.connect.ui.design.CrmIcons.Plus)
    }) {
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
            when {
                ui.loading && ui.projects.isEmpty() -> SkeletonCards(4)
                ui.error != null && ui.projects.isEmpty() -> ErrorState(ui.error!!, { vm.load() })
                else -> LazyColumn(contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    item("filters") {
                        FilterBar(f.q, vm::setQuery, stringResource(R.string.sales_projects_search), f.active, { filtersOpen = true },
                            rows.size, ui.projects.size, "projects", vm::clearFilters)
                    }
                    if (rows.isEmpty()) item("none") {
                        EmptyState(Icons.Outlined.Domain, stringResource(R.string.sales_projects_none_match), stringResource(R.string.sales_clear_filter))
                    } else items(rows, key = { it.id }) { p -> ProjectCard(p, Modifier.padding(horizontal = Space.page)) { onOpenProject(p.id) } }
                }
            }
        }
    }

    if (adding) ProjectEditorSheet(vm.ops, null, { adding = false }) { adding = false; vm.saved() }

    if (filtersOpen) {
        FilterSheet(
            groups = listOf(
                FilterGroup("type", "Type", optionsFrom(ui.projects) { it.type }),
                FilterGroup("location", "Location", optionsFrom(ui.projects) { it.location }),
                FilterGroup("stock", "Availability", listOf(Choice("available", "Units available"), Choice("sold", "Sold out"), Choice("none", "No units added"))),
                FilterGroup("rera", "MahaRERA", listOf(Choice("added", "Number added"), Choice("missing", "Number missing"))),
                FilterGroup("sort", "Sort", listOf(Choice("", "Default"), Choice("price_low", "Price: low to high"), Choice("price_high", "Price: high to low"), Choice("available", "Most available")), clearable = false),
            ),
            values = f.values(), onChange = vm::setFilter, onClear = vm::clearFilters, shown = rows.size, noun = "projects",
            onDismiss = { filtersOpen = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectCard(p: Project, modifier: Modifier, onClick: () -> Unit) {
    val c = Crm.colors
    CrmCard(modifier, onClick = onClick, tone = ProjectRules.projectTone(p)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.Domain, t = Tone.Brand, size = ChipSize.Lg)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = CrmText.cardTitle.copy(fontSize = CrmText.barTitle.fontSize), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(p.location, style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (p.configuration.isNotBlank()) Text(p.configuration, style = CrmText.body, color = c.body)
            Text("${p.type} · from ${SalesFormat.lakhs(p.priceFromLakhs)}", style = CrmText.hint, color = c.muted)
            if (p.totalUnits > 0) {
                Row {
                    Text("${p.totalUnits - p.availableUnits} of ${p.totalUnits} sold or held", style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f))
                    Text("${ProjectRules.soldOrHeldPercent(p)}%", style = CrmText.caption, color = c.muted)
                }
                ProgressBar((p.totalUnits - p.availableUnits).toFloat() / p.totalUnits, t = Tone.Ok, height = 6.dp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (p.totalUnits > 0) Pill("${p.availableUnits} of ${p.totalUnits} available", Tone.Ok) else Pill("No units added", Tone.Slate)
                if (p.reraNumber.isBlank()) Pill("MahaRERA missing", Tone.Warn)
                if (p.verifyNote.isNotBlank()) Pill("Verify details", Tone.Warn)
            }
        }
    }
}
