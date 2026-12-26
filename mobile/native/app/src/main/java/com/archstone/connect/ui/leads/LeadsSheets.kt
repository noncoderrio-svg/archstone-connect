package com.archstone.connect.ui.leads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.DirectoryUser
import com.archstone.connect.data.Domain
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SuccessNote
import com.archstone.connect.ui.lead.ShareResult
import com.archstone.connect.ui.lead.SharedRules
import com.archstone.connect.ui.theme.Crm

// ---------- Bulk actions ----------

/** Bulk reassign (lead.reassign): choose a person in this manager's team, or take them yourself. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssignSheet(count: Int, people: List<DirectoryUser>, busy: Boolean, onAssign: (Long) -> Unit, onAssignToMe: () -> Unit, onDismiss: () -> Unit) {
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    CrmBottomSheet(onDismiss, title = "Assign $count ${if (count == 1) "lead" else "leads"}", subtitle = "Choose who works them next", icon = CrmIcons.UserCheck) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (people.isEmpty()) Text("Nobody in your team can take leads right now.", style = CrmText.hint, color = Crm.colors.muted)
            people.forEach { p -> OptionRow(p.name, chosen == p.id) { chosen = p.id } }
        }
        SheetActions("Assign", { chosen?.let(onAssign) }, secondary = "Assign to me", onSecondary = onAssignToMe, enabled = chosen != null, loading = busy)
    }
}

/** After a share: what was shared, and each lead that was left out with its reason. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkippedSheet(result: ShareResult, onDismiss: () -> Unit) {
    CrmBottomSheet(onDismiss, title = SharedRules.shareSummary(result), subtitle = "${result.skipped.size} left out", icon = CrmIcons.Users) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            result.skipped.forEach { s -> Text(SharedRules.skippedLine(s), style = CrmText.body, color = Crm.colors.ink) }
        }
        CrmButton("Done", onDismiss, Modifier.fillMaxWidth(), ButtonVariant.Primary)
    }
}

/** Moving protected leads (hot, follow-up, site visit, negotiation, booked) needs a reason (web assign.ts). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReasonSheet(question: String, busy: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var reason by rememberSaveable { mutableStateOf("") }
    CrmBottomSheet(onDismiss, title = "Move protected leads?", icon = CrmIcons.ShieldAlert) {
        Notice(question)
        CrmTextField(reason, { reason = it.take(300) }, label = "Reason", singleLine = false, minLines = 2,
            supporting = "At least 5 characters. Without a reason nothing moves.")
        SheetActions("Move with this reason", { onConfirm(reason) }, secondary = "Cancel", onSecondary = onDismiss,
            enabled = LeadsRules.reasonOk(reason), loading = busy)
    }
}

/** Bulk stage move. Booked is not offered (bookings need an approved request); Lost asks for its reason. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StageSheet(count: Int, stages: List<String>, busy: Boolean, onMove: (String, String?) -> Unit, onDismiss: () -> Unit) {
    var stage by rememberSaveable { mutableStateOf<String?>(null) }
    var reason by rememberSaveable { mutableStateOf<String?>(null) }
    CrmBottomSheet(onDismiss, title = "Move $count ${if (count == 1) "lead" else "leads"}", subtitle = "Each lead's history records the move", icon = CrmIcons.ArrowRightLeft) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            LeadsRules.bulkStages(stages).forEach { s -> OptionRow(s, stage == s) { stage = s } }
            if (stage == "Lost") {
                Text("Lost reason", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                Domain.LOST_REASONS.forEach { r -> OptionRow(r, reason == r) { reason = r } }
            }
        }
        SheetActions("Move", { stage?.let { onMove(it, reason) } }, secondary = "Cancel", onSecondary = onDismiss,
            enabled = stage != null && (stage != "Lost" || reason != null), loading = busy)
    }
}

/** Bulk label: add one label to every chosen lead, or take it off. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelSheet(count: Int, labels: List<String>, busy: Boolean, onApply: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var label by rememberSaveable { mutableStateOf<String?>(null) }
    var add by rememberSaveable { mutableStateOf(true) }
    CrmBottomSheet(onDismiss, title = "Label $count ${if (count == 1) "lead" else "leads"}", icon = CrmIcons.Tag) {
        Segmented(listOf(SegmentOption(true, "Add label"), SegmentOption(false, "Remove label")), add, { add = it })
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (labels.isEmpty()) Text("No labels yet. An admin adds them in Settings, Labels.", style = CrmText.hint, color = Crm.colors.muted)
            labels.forEach { l -> OptionRow(l, label == l) { label = l } }
        }
        SheetActions(if (add) "Add label" else "Remove label", { label?.let { onApply(it, add) } }, secondary = "Cancel", onSecondary = onDismiss,
            enabled = label != null, loading = busy)
    }
}

/** Name a saved view (server: 2 to 40 characters; the same name replaces that view). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaveViewSheet(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    CrmBottomSheet(onDismiss, title = "Save this view", subtitle = "Your filters, one tap away next time", icon = CrmIcons.Pin) {
        CrmTextField(name, { name = it.take(40) }, label = "Name this view", keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        SheetActions("Save view", { onSave(name) }, secondary = "Cancel", onSecondary = onDismiss, enabled = name.trim().length >= 2)
    }
}

// ---------- Add lead ----------

/** web AddLeadModal: the same fields, the same rules; the lead opens once the server has saved it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddLeadSheet(projects: List<LeadProject>, state: AddLeadUi, onSave: (NewLeadBody) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf("Manual") }
    var project by rememberSaveable { mutableStateOf<Long?>(null) }
    var config by rememberSaveable { mutableStateOf("") }
    var budget by rememberSaveable { mutableStateOf("") }
    var timeline by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var consent by rememberSaveable { mutableStateOf(false) }
    val nameOk = name.trim().length >= 2
    val phoneOk = phone.filter { it.isDigit() }.length >= 8
    val budgetValue = budget.toDoubleOrNull()
    val budgetOk = budget.isBlank() || (budgetValue != null && budgetValue > 0)
    CrmBottomSheet(onDismiss, title = "Add lead", icon = CrmIcons.UserPlus) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            state.error?.let { ErrorNote(it) }
            CrmTextField(name, { name = it.take(100) }, label = "Full name *", keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
            CrmTextField(phone, { phone = it.take(20) }, label = "Phone *", placeholder = "98XXXXXXXX", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            CrmTextField(email, { email = it.take(120) }, label = "Email", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PickField("Source", source, LeadOptions.SOURCES.map { it to it }, { source = it }, Modifier.weight(1f))
                PickField("Project", projects.firstOrNull { it.id == project }?.name ?: "Not decided",
                    listOf("" to "Not decided") + projects.map { it.id.toString() to it.name }, { project = it.toLongOrNull() }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmTextField(config, { config = it.take(60) }, Modifier.weight(1f), label = "Configuration", placeholder = "e.g. 2 BHK")
                CrmTextField(budget, { budget = it.filter { ch -> ch.isDigit() || ch == '.' }.take(9) }, Modifier.weight(1f), label = "Budget (₹ Lakhs)",
                    isError = !budgetOk, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
            PickField("Buying timeline", timeline.ifEmpty { "Unknown" }, listOf("" to "Unknown") + LeadOptions.TIMELINES.map { it to it }, { timeline = it }, Modifier.fillMaxWidth())
            CrmTextField(notes, { notes = it.take(2000) }, label = "Notes", singleLine = false, minLines = 3)
            CheckRow("Customer agreed to receive WhatsApp updates", consent, { consent = it })
        }
        SheetActions("Add lead", {
            onSave(NewLeadBody(
                name = name.trim(), phone = phone.trim(), email = email.trim(), source = source, projectId = project,
                configuration = config.trim(), budgetLakhs = budgetValue, timeline = timeline, notes = notes.trim(), waOptIn = consent,
            ))
        }, secondary = "Cancel", onSecondary = onDismiss, enabled = nameOk && phoneOk && budgetOk, loading = state.saving)
    }
}

/** A read-only field that opens a short menu of choices (a web <select>). */
@Composable
internal fun PickField(label: String, shown: String, options: List<Pair<String, String>>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        CrmTextField(shown, {}, label = label, trailing = { Icon(Icons.Outlined.ArrowDropDown, null) }, enabled = true)
        // The whole field opens the menu (a read-only text box would swallow the tap).
        Box(Modifier.matchParentSize().clickable(role = Role.DropdownList, onClickLabel = "Choose $label") { open = true })
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onPick(value) }) }
        }
    }
}

// ---------- Import ----------

/**
 * web ImportModal: an Excel (.xlsx, read by the server) or CSV file with name and phone columns, up to 10,000 rows,
 * an optional WhatsApp consent source, then the server's summary (added, already existed, failed with reasons).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSheet(state: ImportUi, onPick: () -> Unit, onTemplate: () -> Unit, onImport: (String) -> Unit, onDismiss: () -> Unit) {
    var consent by rememberSaveable { mutableStateOf("") }
    val c = Crm.colors
    CrmBottomSheet(onDismiss, title = "Import leads", subtitle = "Excel or CSV file", icon = CrmIcons.Upload) {
        val result = state.result
        if (result != null) {
            SuccessNote(ImportFile.summary(result))
            result.failed.take(5).forEach { f -> Text("Row ${f.row}: ${f.reason}", style = CrmText.hint, color = c.muted) }
            CrmButton("Done", onDismiss, Modifier.fillMaxWidth(), ButtonVariant.Primary)
            return@CrmBottomSheet
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Upload an Excel or CSV file with these columns: name, phone, email, project, configuration, budget_lakhs, notes. Up to 10,000 rows.",
                style = CrmText.body, color = c.body,
            )
            CrmButton("Download template", onTemplate, variant = ButtonVariant.Ghost, icon = CrmIcons.Download)
            state.fileError?.let { ErrorNote(it) }
            state.error?.let { ErrorNote(it) }
            CrmButton(
                if (state.fileName != null) "Choose another file" else "Choose Excel or CSV file", onPick, Modifier.fillMaxWidth(),
                ButtonVariant.Secondary, icon = CrmIcons.Paperclip, loading = state.reading,
            )
            if (state.fileName != null && !state.reading) Text(state.fileName, style = CrmText.hint, color = c.muted)
            if (state.rows.isNotEmpty()) Text("${state.rows.size} rows ready.", style = CrmText.rowTitle, color = c.ink)
            CrmTextField(
                consent, { consent = it.take(120) }, label = "WhatsApp consent source (optional)", placeholder = "e.g. Expo sign-up form, Jan 2026",
                supporting = "Fill this in only if these people agreed to WhatsApp messages. Leave blank otherwise.",
            )
        }
        SheetActions(
            if (state.rows.isEmpty()) "Import leads" else "Import ${state.rows.size} leads", { onImport(consent) },
            secondary = "Cancel", onSecondary = onDismiss, enabled = state.rows.isNotEmpty(), loading = state.importing,
        )
    }
}
