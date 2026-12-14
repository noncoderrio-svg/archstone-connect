@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.quick

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddIcCall
import androidx.compose.material.icons.outlined.AlarmAdd
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadsPage
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.ActionTile
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.leads.LeadCard
import com.archstone.connect.ui.search.SearchTerms
import com.archstone.connect.ui.shell.NewLead
import com.archstone.connect.ui.shell.NewLeadResult
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The (+) sheet's actions (contract C.4). [key] is passed to the lead screen as `open=` for the lead-based ones. */
enum class QuickAction(val key: String, @StringRes val label: Int, val icon: ImageVector, val tone: Tone, val needsLead: Boolean) {
    AddLead("add", R.string.flow_quick_add_lead, Icons.Outlined.PersonAddAlt, Tone.Brand, false),
    LogCall("call", R.string.flow_quick_log_call, Icons.Outlined.AddIcCall, Tone.Accent, true),
    AddFollowUp("followup", R.string.flow_quick_follow_up, Icons.Outlined.AlarmAdd, Tone.Warn, true),
    BookVisit("visit", R.string.flow_quick_book_visit, Icons.Outlined.Place, Tone.Ok, true),
    AskAi("ai", R.string.flow_quick_ask_ai, Icons.Outlined.AutoAwesome, Tone.Violet, false);

    companion object {
        /** What this person may do (server rules again on save). */
        fun forSession(s: Session): List<QuickAction> = entries.filter { a ->
            when (a) {
                AddLead -> s.can("lead.create")
                LogCall, AddFollowUp -> !s.viewOnly
                BookVisit -> !s.viewOnly && s.on("visits")
                AskAi -> s.aiEnabled && s.can("ai.use")
            }
        }
    }
}

/** The (+) sheet: big tiles, two or three to a row, thumb reach. */
@Composable
fun QuickActionSheet(actions: List<QuickAction>, onPick: (QuickAction) -> Unit, onDismiss: () -> Unit) {
    CrmBottomSheet(onDismiss, title = stringResource(R.string.flow_quick_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            actions.chunked(if (actions.size == 4) 2 else 3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { a -> ActionTile(stringResource(a.label), a.icon, a.tone, onClick = { onPick(a) }) }
                }
            }
        }
    }
}

// ---------- Add lead ----------

data class AddLeadUi(val name: String = "", val phone: String = "", val note: String = "", val busy: Boolean = false, val error: String? = null)

/** Add a lead by hand (web "Add lead": source Manual). The server de-duplicates by phone and says so. */
class AddLeadViewModel(private val create: suspend (NewLead) -> NewLeadResult) : ViewModel() {
    private val _ui = MutableStateFlow(AddLeadUi())
    val ui: StateFlow<AddLeadUi> = _ui.asStateFlow()

    fun name(v: String) = _ui.update { it.copy(name = v.take(100), error = null) }
    fun phone(v: String) = _ui.update { it.copy(phone = v.filter { c -> c.isDigit() || c in "+ -" }.take(20), error = null) }
    fun note(v: String) = _ui.update { it.copy(note = v.take(2000)) }

    /** [done] gets the lead's id and whether it was already in the CRM. */
    fun save(done: (Long, Boolean) -> Unit) {
        val s = _ui.value
        if (s.busy) return
        addLeadProblem(s.name, s.phone)?.let { p -> _ui.update { it.copy(error = p) }; return }
        _ui.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            call { create(NewLead(s.name.trim(), s.phone.trim(), notes = s.note.trim().ifEmpty { null })) }
                .onSuccess { r -> _ui.value = AddLeadUi(); done(r.id, r.duplicate || !r.created) }
                .onFailure { e -> _ui.update { it.copy(busy = false, error = e.message ?: "Couldn't add the lead.") } }
        }
    }
}

/** The web form's checks before sending (the server checks again): name 2+ letters, phone 8–20 characters with 8+ digits. */
fun addLeadProblem(name: String, phone: String): String? = when {
    name.trim().length < 2 -> "Please enter a name."
    phone.count { it.isDigit() } < 8 || phone.trim().length > 20 -> "Enter a phone number with at least 8 digits."
    else -> null
}

@Composable
fun AddLeadSheet(vm: AddLeadViewModel, onDismiss: () -> Unit, onSaved: (Long, Boolean) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    CrmBottomSheet(onDismiss, title = stringResource(R.string.flow_quick_add_lead), subtitle = stringResource(R.string.flow_add_lead_line),
        icon = Icons.Outlined.PersonAddAlt) {
        CrmTextField(ui.name, vm::name, label = stringResource(R.string.flow_add_lead_name), leadingIcon = Icons.Outlined.Person,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
        CrmTextField(ui.phone, vm::phone, label = stringResource(R.string.flow_add_lead_phone), leadingIcon = Icons.Outlined.Phone,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next))
        CrmTextField(ui.note, vm::note, label = stringResource(R.string.flow_add_lead_note), singleLine = false, minLines = 2, maxLines = 4)
        ui.error?.let { ErrorNote(it) }
        SheetActions(stringResource(R.string.flow_add_lead_save), { vm.save(onSaved) }, loading = ui.busy,
            secondary = stringResource(R.string.flow_cancel), onSecondary = onDismiss)
    }
}

// ---------- Pick a lead (Log call, Add follow-up, Book visit) ----------

data class PickUi(val query: String = "", val page: LeadsPage? = null, val searching: Boolean = false, val error: String? = null)

/** "Which lead?" for a lead-based quick action. Opens with the person's recently active leads. */
class LeadPickerViewModel(private val leads: suspend (Map<String, String>) -> LeadsPage, private val pauseMs: Long = 300) : ViewModel() {
    private val _ui = MutableStateFlow(PickUi())
    val ui: StateFlow<PickUi> = _ui.asStateFlow()
    private var job: Job? = null

    init { load(null) }

    fun query(q: String) { _ui.update { it.copy(query = q) }; load(SearchTerms.leadQuery(q), pause = true) }

    private fun load(term: String?, pause: Boolean = false) {
        job?.cancel()
        _ui.update { it.copy(searching = true, error = null) }
        job = viewModelScope.launch {
            if (pause) delay(pauseMs)
            val params = if (term == null) mapOf("kind" to "enquiries", "sort" to "activity", "page" to "1")
            else mapOf("kind" to "all", "q" to term, "sort" to "activity", "page" to "1")
            call { leads(params) }
                .onSuccess { p -> _ui.update { it.copy(page = p, searching = false) } }
                .onFailure { e -> _ui.update { it.copy(searching = false, error = e.message) } }
        }
    }
}

@Composable
fun LeadPickerSheet(action: QuickAction, vm: LeadPickerViewModel, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    CrmBottomSheet(onDismiss, title = stringResource(action.label), subtitle = stringResource(R.string.flow_pick_lead_line), icon = action.icon, iconTone = action.tone) {
        SearchField(ui.query, vm::query, stringResource(R.string.flow_search_hint))
        ui.error?.let { ErrorNote(it) }
        val leads = ui.page?.leads.orEmpty().take(30)
        if (ui.searching && leads.isEmpty()) InlineLoader()
        if (!ui.searching && leads.isEmpty() && ui.error == null) {
            Text(stringResource(R.string.flow_pick_lead_none), style = CrmText.body, color = Crm.colors.muted)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), contentPadding = PaddingValues(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(leads, key = { it.id }) { l -> LeadCard(l, onClick = { onPick(l.id) }) }
        }
    }
}
