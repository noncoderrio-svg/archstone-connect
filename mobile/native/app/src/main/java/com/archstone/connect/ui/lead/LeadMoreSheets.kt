package com.archstone.connect.ui.lead

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.AlarmAdd
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContactPhone
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.PhoneForwarded
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadFull
import com.archstone.connect.data.ProjectInfo
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonHint
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.theme.Crm

/** A sheet whose body scrolls (long forms on small phones). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun FormSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: Tone = Tone.Brand,
    /** Save / Cancel kept under the scrolling form, always in reach (sticky actions). */
    footer: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    CrmBottomSheet(onDismiss = onDismiss, title = title, subtitle = subtitle, icon = icon, iconTone = iconTone) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        if (footer != null) Column(Modifier.fillMaxWidth()) { Hairline(); Spacer(Modifier.size(10.dp)); footer() }
    }
}

/**
 * A pick-one field (the web's <select>) for phones: the chosen value in a field-shaped box; tap to open the choices
 * right under it, tap a choice to close. No nested sheet, no tiny dropdown.
 */
@Composable
internal fun <T> SelectField(
    label: String,
    selected: T?,
    options: List<T>,
    text: (T) -> String,
    onPick: (T?) -> Unit,
    modifier: Modifier = Modifier,
    empty: String = "Choose",
    noneLabel: String? = null,
    loading: Boolean = false,
) {
    val c = Crm.colors
    var open by rememberSaveable(label) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CrmShape.field)
                .border(1.dp, if (open) c.brand else c.line, CrmShape.field)
                .clickable(role = Role.DropdownList, onClickLabel = label) { open = !open }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = CrmText.caption, color = c.muted)
                Text(selected?.let(text) ?: noneLabel ?: empty, style = CrmText.body, color = if (selected == null) c.muted else c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = c.muted)
        }
        if (open) Column(Modifier.fillMaxWidth().padding(top = 4.dp).clip(CrmShape.field).background(c.surface2)) {
            when {
                loading -> InlineLoader()
                options.isEmpty() && noneLabel == null -> Text("Nothing to choose yet.", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(14.dp))
            }
            if (noneLabel != null) OptionRow(noneLabel, selected == null) { onPick(null); open = false }
            options.forEach { o -> OptionRow(text(o), o == selected) { onPick(o); open = false } }
        }
    }
}

@Composable
private fun OptionRow(text: String, on: Boolean, onClick: () -> Unit) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = CrmText.body, color = if (on) c.brandInk else c.ink, modifier = Modifier.weight(1f))
        if (on) Icon(Icons.Outlined.Check, null, tint = c.brandInk, modifier = Modifier.size(18.dp))
    }
}

// ---------- All actions (web header buttons, as one sheet in thumb reach) ----------

data class LeadAction(val key: String, val label: String, val icon: ImageVector, val tone: Tone, val hint: String? = null)

/** Which actions this person gets on this lead, in the web's order. Pure: unit-tested. */
fun leadActions(
    s: Session,
    lead: LeadFull,
    project: ProjectInfo?,
    hasBooking: Boolean,
    canSms: Boolean,
    onAskAi: Boolean,
    onCostSheet: Boolean,
    onBookVisit: Boolean,
    onBooking: Boolean,
    /** Admins only: this lead can be shared now. */
    canShare: Boolean = false,
    /** An admin on a shared lead: its people are changed on the People tab, and "do not contact" stops everyone. */
    sharedAdmin: Boolean = false,
): List<LeadAction> {
    if (s.viewOnly) return emptyList()
    val dnc = lead.doNotContact
    return buildList {
        add(LeadAction("stage", "Change stage", Icons.Outlined.Flag, Tone.Brand))
        add(LeadAction("temperature", "Temperature", Icons.Outlined.LocalFireDepartment, Tone.Danger))
        add(LeadAction("labels", "Labels", Icons.AutoMirrored.Outlined.Label, Tone.Violet))
        add(LeadAction("edit", "Edit requirement", Icons.Outlined.EditNote, Tone.Brand, "Name, email, project, budget, buyer details"))
        add(LeadAction("log", "Log call", Icons.AutoMirrored.Outlined.Assignment, Tone.Accent, "A call made outside the app"))
        add(LeadAction("followup", "Set follow-up", Icons.Outlined.AlarmAdd, Tone.Warn))
        if ((s.me.telephonyLive || s.me.demoMode) && s.can("call.office") && !dnc) add(LeadAction("office", "Office line", Icons.Outlined.PhoneForwarded, Tone.Brand, "Your phone rings first, then the customer"))
        if (canSms && !dnc) add(LeadAction("sms", "SMS", Icons.Outlined.Sms, Tone.Slate))
        if (!lead.email.isNullOrBlank() && !dnc) add(LeadAction("email", "Email", Icons.Outlined.Mail, Tone.Slate))
        if (project != null) add(LeadAction("script", "Call script", Icons.Outlined.Description, Tone.Gold, project.name))
        if (onAskAi && s.on("ai")) add(LeadAction("ask", "What should I say?", Icons.Outlined.AutoAwesome, Tone.Violet, "Ask the AI assistant"))
        if (onBookVisit && s.on("visits")) add(LeadAction("visit", "Schedule site visit", Icons.Outlined.EventAvailable, Tone.Violet))
        if (canShare && !sharedAdmin) add(LeadAction("share", "Share with several people", Icons.Outlined.Groups, Tone.Brand, "Each works it on their own"))
        if (!sharedAdmin && LeadRules.canHandoff(s, lead)) add(LeadAction("handoff", "Hand off", Icons.Outlined.SwapHoriz, Tone.Teal, "To a closing manager"))
        if (!sharedAdmin && LeadRules.canAssign(s)) add(LeadAction("assign", "Change assigned to", Icons.Outlined.ManageAccounts, Tone.Brand, lead.ownerName ?: "Unassigned"))
        if (onCostSheet && s.on("projects")) add(LeadAction("cost", "Create cost sheet", Icons.Outlined.CurrencyRupee, Tone.Gold))
        if (LeadRules.canBook(s) && lead.stage != "Booked") add(LeadAction("book", LeadRules.bookTitle(s), Icons.Outlined.ReceiptLong, Tone.Ok))
        if (hasBooking && onBooking) add(LeadAction("booking", "View booking", Icons.Outlined.ReceiptLong, Tone.Ok))
        if (!lead.phoneMasked && !lead.phone.isNullOrBlank()) add(LeadAction("contact", "Save contact", Icons.Outlined.ContactPhone, Tone.Accent, "Add to this phone's contacts"))
        if (LeadRules.showFiles(s)) add(LeadAction("upload", "Upload document", Icons.Outlined.UploadFile, Tone.Gold))
        if (sharedAdmin) add(LeadAction("stop", if (dnc) "Undo stop everyone" else "Stop everyone", Icons.Outlined.Block, Tone.Danger, if (dnc) null else "Nobody can contact this customer"))
        else add(LeadAction("dnc", if (dnc) "Remove do not contact" else "Mark do not contact", Icons.Outlined.Block, Tone.Danger))
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ActionsSheet(actions: List<LeadAction>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = "Lead actions") {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            actions.forEachIndexed { i, a ->
                if (i > 0) Hairline()
                ListRow(a.label, subtitle = a.hint, icon = a.icon, iconTone = a.tone, chevron = true, onClick = { onPick(a.key) })
            }
        }
    }
}

// ---------- Edit requirement (web EditModal) ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditRequirementSheet(
    initial: LeadRules.EditForm,
    projects: List<ProjectPick>?,
    busy: Boolean,
    onDismiss: () -> Unit,
    /** Shared lead, admin: only what is the same for everyone (LeadRules.editBody). */
    customerOnly: Boolean = false,
    onSave: (LeadRules.EditForm) -> Unit,
) {
    var f by remember { mutableStateOf(initial) }
    var buyerOpen by rememberSaveable { mutableStateOf(false) }
    val error = LeadRules.editError(f)
    FormSheet("Edit requirement", onDismiss, subtitle = if (customerOnly) "Changes this for everyone on the lead" else null, icon = Icons.Outlined.EditNote, footer = {
        SheetActions("Save", { onSave(f) }, secondary = "Cancel", onSecondary = onDismiss, enabled = error == null && f != initial, loading = busy)
        ButtonHint(error ?: if (f == initial) "Change a field to save" else null)
    }) {
        CrmTextField(f.name, { f = f.copy(name = it) }, label = "Full name")
        CrmTextField(f.email, { f = f.copy(email = it) }, label = "Email", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        if (!customerOnly) SelectField("Project", projects?.firstOrNull { it.id == f.projectId } ?: f.projectId?.let { ProjectPick(it, "Project $it") },
            projects.orEmpty(), { it.name }, { f = f.copy(projectId = it?.id) }, noneLabel = "Not decided", loading = projects == null)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(f.configuration, { f = f.copy(configuration = it) }, Modifier.weight(1f), label = "Configuration")
            CrmTextField(f.budget, { f = f.copy(budget = it) }, Modifier.weight(1f), label = "Budget (₹ Lakhs)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        CrmTextField(f.location, { f = f.copy(location = it) }, label = "Preferred location")
        SelectField("Buying timeline", f.timeline.takeIf { it.isNotBlank() }, (LeadRules.TIMELINES + listOfNotNull(f.timeline.takeIf { it.isNotBlank() && it !in LeadRules.TIMELINES })),
            { it }, { f = f.copy(timeline = it.orEmpty()) }, noneLabel = "Unknown")
        if (customerOnly) {
            Text("Each person has their own project, tags and notes. Change a project on the People tab.", style = CrmText.hint, color = Crm.colors.muted)
            return@FormSheet
        }
        // Buyer details, folded like the web's <details>.
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CrmShape.field).border(1.dp, Crm.colors.line, CrmShape.field)
                .clickable(role = Role.Button) { buyerOpen = !buyerOpen }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Buyer details", style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
            Icon(if (buyerOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = Crm.colors.muted)
        }
        if (buyerOpen) LeadRules.BUYER_FIELDS.forEach { b ->
            val v = f.profile[b.key].orEmpty()
            if (b.options.isNotEmpty()) {
                SelectField(b.label, v.takeIf { it.isNotBlank() }, (b.options + listOfNotNull(v.takeIf { it.isNotBlank() && it !in b.options })), { it },
                    { f = f.copy(profile = f.profile + (b.key to it.orEmpty())) }, noneLabel = "Not known")
            } else {
                CrmTextField(v, { f = f.copy(profile = f.profile + (b.key to it)) }, label = b.label,
                    placeholder = if (b.date) "YYYY-MM-DD" else null,
                    keyboardOptions = if (b.key == "broker_contact") KeyboardOptions(keyboardType = KeyboardType.Phone) else KeyboardOptions.Default)
            }
        }
        CrmTextField(f.labels, { f = f.copy(labels = it) }, label = "Labels", supporting = "Separate with commas.")
        CrmTextField(f.notes, { f = f.copy(notes = it) }, label = "Notes", singleLine = false, minLines = 2, maxLines = 6)
    }
}

// ---------- Call script (web ScriptModal) ----------

@Composable
fun ScriptSheet(project: ProjectInfo, onDismiss: () -> Unit) {
    val c = Crm.colors
    FormSheet("Call script: ${project.name}", onDismiss, icon = Icons.Outlined.Description, iconTone = Tone.Gold) {
        Text("Script", style = CrmText.rowTitle, color = c.ink)
        Text(project.callScript?.takeIf { it.isNotBlank() } ?: "No script added yet. Add one in Projects.", style = CrmText.body, color = c.body)
        Text("Objection handling", style = CrmText.rowTitle, color = c.ink)
        Text(project.objections?.takeIf { it.isNotBlank() } ?: "Nothing added yet.", style = CrmText.body, color = c.body)
        Spacer(Modifier.size(8.dp))
    }
}

// ---------- Hand off (web HandoffModal) ----------

@Composable
fun HandoffSheet(people: PeopleDirectory?, busy: Boolean, onDismiss: () -> Unit, onSave: (Long, String) -> Unit) {
    var to by remember { mutableStateOf<Person?>(null) }
    var notes by rememberSaveable { mutableStateOf("") }
    val error = LeadRules.handoffError(to?.id, notes)
    FormSheet("Hand off to a closing manager", onDismiss, icon = Icons.Outlined.SwapHoriz, iconTone = Tone.Teal) {
        SelectField("Closing manager", to, LeadRules.closingManagers(people?.users.orEmpty()), { it.name }, { to = it }, loading = people == null)
        CrmTextField(notes, { if (it.length <= 1000) notes = it }, label = "Handoff notes",
            supporting = "What the customer wants, and the best time to call.", singleLine = false, minLines = 3, maxLines = 6)
        SheetActions("Hand off", { to?.let { onSave(it.id, notes) } }, secondary = "Cancel", onSecondary = onDismiss, enabled = error == null, loading = busy)
        ButtonHint(error)
    }
}

// ---------- Change "Assigned to" (POST /leads/assign; protected leads need a reason) ----------

@Composable
fun AssignSheet(
    current: LeadFull,
    people: PeopleDirectory?,
    reasonAsked: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (Long, String?) -> Unit,
) {
    var to by remember { mutableStateOf<Person?>(null) }
    var reason by rememberSaveable { mutableStateOf("") }
    val list = people?.let { LeadRules.assignees(it) }.orEmpty().filter { it.id != current.ownerId }
    val needReason = reasonAsked != null
    FormSheet("Change assigned to", onDismiss, subtitle = "Now: ${current.ownerName ?: "Unassigned"}", icon = Icons.Outlined.ManageAccounts) {
        SelectField("Assigned to", to, list, { p -> p.name + roleSuffix(p.role) }, { to = it }, loading = people == null)
        Text("Pre-sales: ${current.presalesName ?: "—"}. It is set when a lead is handed to a closing manager.", style = CrmText.hint, color = Crm.colors.muted)
        if (needReason) {
            Notice(reasonAsked!!)
            CrmTextField(reason, { if (it.length <= 300) reason = it }, label = "Reason for moving", singleLine = false, minLines = 2, maxLines = 4)
        }
        val error = when { to == null -> "Choose a person"; needReason && reason.trim().length < 5 -> "Protected leads need a reason of at least 5 characters"; else -> null }
        SheetActions(if (needReason) "Move with this reason" else "Reassign", { to?.let { onSave(it.id, if (needReason) reason else null) } },
            secondary = "Cancel", onSecondary = onDismiss, enabled = error == null, loading = busy)
        ButtonHint(error)
    }
}

private fun roleSuffix(role: String) = when (role) {
    "telecaller" -> " · Telecaller"; "site_head" -> " · Site head"; "sourcing_manager" -> " · Sourcing manager"; "closing_manager" -> " · Closing manager"; else -> ""
}

// ---------- Book unit (web BookingModal) ----------

@Composable
fun BookUnitSheet(
    s: Session,
    lead: LeadFull,
    units: List<UnitPick>?,
    busy: Boolean,
    onDismiss: () -> Unit,
    /** The project whose flats are offered: the lead's, or on a shared lead the chosen person's. */
    projectId: Long? = lead.projectId,
    onSave: (unitId: Long, amount: Double, discount: Double, note: String) -> Unit,
) {
    var unit by remember { mutableStateOf<UnitPick?>(null) }
    var amount by rememberSaveable { mutableStateOf("") }
    var discount by rememberSaveable { mutableStateOf("0") }
    var note by rememberSaveable { mutableStateOf("") }
    val discounts = s.on("discounts")
    FormSheet(LeadRules.bookTitle(s), onDismiss, icon = Icons.Outlined.ReceiptLong, iconTone = Tone.Ok, footer = if (projectId == null) null else ({
        val error = if (unit == null) "Choose a unit" else LeadRules.bookError(amount, discount, discounts)
        SheetActions(LeadRules.bookAction(s), {
            val u = unit ?: return@SheetActions
            onSave(u.id, amount.trim().toDouble(), if (discounts) discount.trim().ifEmpty { "0" }.toDouble() else 0.0, note)
        }, secondary = "Cancel", onSecondary = onDismiss, enabled = error == null, loading = busy)
        ButtonHint(error)
    })) {
        if (projectId == null) {
            Notice("Choose a project for this lead first.")
            return@FormSheet
        }
        val list = units?.let { LeadRules.bookableUnits(it, lead.id) }
        SelectField("Unit", unit, list.orEmpty(), LeadRules::unitLabel, { u -> unit = u; amount = u?.priceLakhs?.let { p -> if (p == Math.floor(p)) p.toLong().toString() else p.toString() }.orEmpty() },
            empty = if (list?.isEmpty() == true) "No units available" else "Choose an available unit", loading = units == null)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(amount, { amount = it }, Modifier.weight(1f), label = "Amount (₹ Lakhs)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            // Discount approvals switched off: no discount can be asked for.
            if (discounts) CrmTextField(discount, { discount = it }, Modifier.weight(1f), label = "Discount (%)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        CrmTextField(note, { if (it.length <= 500) note = it }, label = "Note for approver", singleLine = false, minLines = 2, maxLines = 4)
    }
}

// ---------- Create cost sheet (web CostSheetModal; the sheet itself is the native Cost sheet screen) ----------

@Composable
fun CostSheetPickSheet(s: Session, lead: LeadFull, units: List<UnitPick>?, onDismiss: () -> Unit, onOpen: (unitId: Long, discount: Double) -> Unit) {
    var unit by remember { mutableStateOf<UnitPick?>(null) }
    var discount by rememberSaveable { mutableStateOf("0") }
    val discounts = s.on("discounts")
    FormSheet("Create cost sheet", onDismiss, icon = Icons.Outlined.CurrencyRupee, iconTone = Tone.Gold) {
        if (lead.projectId == null) {
            Notice("Choose a project for this lead first.")
            return@FormSheet
        }
        val list = units?.let { LeadRules.costSheetUnits(it) }
        SelectField("Unit", unit, list.orEmpty(), LeadRules::unitLabel, { unit = it },
            empty = if (list?.isEmpty() == true) "No priced units available" else "Choose a unit", loading = units == null)
        if (discounts) CrmTextField(discount, { discount = it }, label = "Discount (%)", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        val d = if (discounts) discount.trim().ifEmpty { "0" }.toDoubleOrNull() else 0.0
        val error = when { unit == null -> "Choose a unit"; d == null || d < 0 || d > 50 -> "Discount can be 0 to 50%"; else -> null }
        SheetActions("Open cost sheet", { unit?.let { onOpen(it.id, d ?: 0.0) } }, secondary = "Cancel", onSecondary = onDismiss, enabled = error == null)
        ButtonHint(error)
    }
}

// ---------- KYC numbers (web KycNumbers editor) ----------

@Composable
fun KycSheet(busy: Boolean, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var pan by rememberSaveable { mutableStateOf("") }
    var aadhaar by remember { mutableStateOf("") } // never saved across process death
    val error = LeadRules.kycError(pan, aadhaar)
    FormSheet("PAN and Aadhaar", onDismiss, subtitle = "Only the last 4 Aadhaar digits are kept. Leave a box empty to keep what is saved.", icon = Icons.Outlined.ContactPhone, iconTone = Tone.Gold) {
        CrmTextField(pan, { if (it.length <= 10) pan = it.uppercase() }, label = "PAN", placeholder = "ABCPE1234F")
        CrmTextField(aadhaar, { if (it.length <= 14) aadhaar = it.filter { ch -> ch.isDigit() || ch == ' ' } }, label = "Aadhaar number",
            placeholder = "12 digits", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
        SheetActions("Save", { onSave(pan, aadhaar) }, secondary = "Cancel", onSecondary = onDismiss, enabled = error == null, loading = busy)
        ButtonHint(error.takeIf { pan.isNotBlank() || aadhaar.isNotBlank() })
    }
}

// ---------- Upload a document (web Documents: type + file) ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UploadDocumentSheet(uploading: Boolean, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    var type by rememberSaveable { mutableStateOf(LeadRules.DOCUMENT_TYPES.first()) }
    FormSheet("Upload a document", onDismiss, subtitle = "Stored encrypted. PDF, JPG or PNG, up to 10 MB.", icon = Icons.Outlined.UploadFile, iconTone = Tone.Gold) {
        Text("Document type", style = CrmText.rowTitle, color = Crm.colors.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LeadRules.DOCUMENT_TYPES.forEach { t -> CrmChip(t, t == type, onClick = { type = t }) }
        }
        BigButton(if (uploading) "Uploading…" else "Choose file", { onChoose(type) }, loading = uploading, icon = Icons.Outlined.UploadFile)
    }
}

// ---------- Manager note (managers only; hidden from agents) ----------

@Composable
fun ManagerNoteSheet(busy: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    FormSheet("Manager note", onDismiss, subtitle = "Hidden from agents, their AI summaries and the lead list.", icon = Icons.Outlined.EditNote, iconTone = Tone.Warn) {
        CrmTextField(text, { if (it.length <= 1000) text = it }, label = "Manager note, hidden from agents", supporting = "${text.length} / 1000",
            singleLine = false, minLines = 3, maxLines = 8)
        BigButton("Add manager note", { onSave(text) }, enabled = text.isNotBlank(), loading = busy)
    }
}

/** Errors shown in a sheet after the server refused (kept for completeness of the design kit use). */
@Composable
internal fun SheetError(text: String?) { if (text != null) ErrorNote(text) }

@Composable
internal fun LoadOnce(key: Any?, block: () -> Unit) { LaunchedEffect(key) { block() } }

/** Chat icon re-export for the screen file. */
internal val ChatIcon get() = Icons.AutoMirrored.Outlined.Chat
internal val CalendarIcon get() = Icons.Outlined.CalendarMonth
internal val DocIcon get() = Icons.Outlined.Description
internal fun lakhsOrDash(v: Double?) = Domain.lakhs(v) ?: "—"
