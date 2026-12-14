package com.archstone.connect.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.archstone.connect.R
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.LeadsPage
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.leads.LeadCard
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUi(
    val query: String = "",
    val screens: List<ScreenEntry> = emptyList(),
    val leads: List<LeadSummary> = emptyList(),
    val total: Int = 0,
    val searching: Boolean = false,
    val error: String? = null,
)

/**
 * Global search (contract C.4): leads by name, phone or ID (the server's `q`, with kind=all like the web when a
 * search is typed) and the app's screens. Leads are asked after a short pause in typing; screens match at once.
 */
class SearchViewModel(
    private val screens: List<ScreenEntry>,
    private val leads: suspend (Map<String, String>) -> LeadsPage,
    private val pauseMs: Long = 300,
) : ViewModel() {
    private val _ui = MutableStateFlow(SearchUi())
    val ui: StateFlow<SearchUi> = _ui.asStateFlow()
    private var job: Job? = null

    fun query(q: String) {
        _ui.update { it.copy(query = q, screens = ScreenIndex.match(screens, q), error = null) }
        job?.cancel()
        val term = SearchTerms.leadQuery(q)
        if (term == null) { _ui.update { it.copy(leads = emptyList(), total = 0, searching = false) }; return }
        _ui.update { it.copy(searching = true) }
        job = viewModelScope.launch {
            delay(pauseMs)
            call { leads(mapOf("kind" to "all", "q" to term, "sort" to "activity", "page" to "1")) }
                .onSuccess { p -> _ui.update { it.copy(leads = p.leads.take(MAX_LEADS), total = p.total, searching = false) } }
                .onFailure { e -> _ui.update { it.copy(searching = false, error = e.message) } }
        }
    }

    companion object { const val MAX_LEADS = 20 }
}

/** What is sent as the lead search, or null when there is nothing worth asking for yet. */
object SearchTerms {
    /**
     * The server matches `q` against name, phone and email, and a plain number also against the ID. So "#123" is sent
     * as "123", a phone typed with spaces or dashes ("+91 98200-12345") as its digits, and a name from 2 letters.
     */
    fun leadQuery(raw: String): String? {
        val q = raw.trim()
        if (q.isEmpty()) return null
        val digits = q.filter { it.isDigit() }
        val numeric = q.all { it.isDigit() || it in "+-() #" }
        return when {
            numeric -> digits.ifEmpty { null }
            q.length >= 2 -> q
            else -> null
        }
    }
}

@Composable
fun SearchScreen(vm: SearchViewModel, onBack: () -> Unit, onOpenLead: (Long) -> Unit, onOpenScreen: (ScreenEntry) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.flow_back), onBack, tint = Crm.colors.ink)
            SearchField(ui.query, vm::query, stringResource(R.string.flow_search_hint), Modifier.weight(1f).focusRequester(focus), onSearch = { keyboard?.hide() })
        }
        Hairline()
        PageBackground(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                if (ui.query.isBlank()) {
                    item {
                        EmptyState(Icons.Outlined.Search, stringResource(R.string.flow_search_empty_title), stringResource(R.string.flow_search_empty_line),
                            Modifier.padding(top = 24.dp))
                    }
                    return@LazyColumn
                }
                if (ui.screens.isNotEmpty()) {
                    item { SectionHeader(stringResource(R.string.flow_search_screens), count = ui.screens.size) }
                    item {
                        CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(0.dp)) {
                            Column {
                                ui.screens.forEachIndexed { i, s ->
                                    if (i > 0) Hairline(inset = 16.dp)
                                    ListRow(s.title, subtitle = s.group, icon = s.icon, chevron = true, onClick = { onOpenScreen(s) })
                                }
                            }
                        }
                    }
                }
                val leadsTitle = if (ui.total > ui.leads.size) R.string.flow_search_leads_more else R.string.flow_search_leads
                if (ui.leads.isNotEmpty() || ui.searching) item { SectionHeader(stringResource(leadsTitle, ui.leads.size, ui.total), count = null) }
                if (ui.searching && ui.leads.isEmpty()) item { SkeletonCards(3, Modifier.padding(horizontal = 16.dp)) }
                items(ui.leads, key = { it.id }) { l ->
                    LeadCard(l, onClick = { onOpenLead(l.id) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
                }
                if (ui.searching && ui.leads.isNotEmpty()) item { Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) { InlineLoader() } }
                ui.error?.let { e -> item { Text(e, style = CrmText.body, color = Crm.colors.dangerInk, modifier = Modifier.padding(20.dp)) } }
                if (!ui.searching && ui.error == null && ui.leads.isEmpty() && ui.screens.isEmpty()) {
                    item {
                        EmptyState(Icons.Outlined.Search, stringResource(R.string.flow_search_none_title), stringResource(R.string.flow_search_none_line, ui.query.trim()),
                            Modifier.padding(top = 24.dp))
                    }
                }
            }
        }
    }
}

@Suppress("unused") private val spacing = Arrangement.spacedBy(8.dp)
