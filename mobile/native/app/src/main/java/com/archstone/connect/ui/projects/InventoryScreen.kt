package com.archstone.connect.ui.projects

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Domain
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.AppGraph
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch

private sealed interface InvSheet {
    data class UnitInfo(val u: Flat) : InvSheet
    data object Buyers : InvSheet
    data object Qr : InvSheet
    data object Filters : InvSheet
    data object EditProject : InvSheet
    data object Upload : InvSheet
    data object Bulk : InvSheet
    data object FloorPlan : InvSheet
    data class DeleteShown(val units: List<Flat>, val preview: kotlinx.serialization.json.JsonElement) : InvSheet
    data class DeleteProject(val preview: kotlinx.serialization.json.JsonElement) : InvSheet
}

/**
 * One project's flats (web /projects/:id): availability numbers, a legend, filters, then each tower's floors with a
 * coloured button per flat. Tapping a flat shows its details and what this person may do: book, hold, change the
 * customer, release the hold, edit the flat, erase its booking or delete it. The manage row has the web's Edit project,
 * Upload sheet, Change flats, Floor plan and Delete project; admins can also delete the shown flats. The project's
 * property files show as chips. Gates follow the web and the server checks each again.
 */
@Composable
fun InventoryScreen(vm: InventoryViewModel, graph: AppGraph, onBack: () -> Unit, onOpenLead: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    Messages(vm.messages)
    var sheet by remember { mutableStateOf<InvSheet?>(null) }
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val snackbar = com.archstone.connect.ui.design.LocalSnackbar.current
    var previewing by remember { mutableStateOf(false) }
    /** Erase windows start with the server's preview (web startBulkDelete / startDeleteProject). */
    val preview: (suspend () -> kotlinx.serialization.json.JsonElement, (kotlinx.serialization.json.JsonElement) -> InvSheet) -> Unit = { load, open ->
        if (!previewing) {
            previewing = true
            scope.launch {
                try { sheet = open(load()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { snackbar.showSnackbar(e.message ?: "Could not check what would be removed.") }
                finally { previewing = false }
            }
        }
    }
    val p = ui.project
    val f = ui.filters
    val shown = remember(ui.units, f) { ProjectRules.filterUnits(ui.units, f) }
    val towers = remember(shown) { ProjectRules.towers(shown) }

    SalesPage(p?.name ?: "Project", onBack, subtitle = p?.let { listOf(it.location, it.configuration).filter { s -> s.isNotBlank() }.joinToString(" · ") }, actions = {
        IconAction(Icons.Outlined.Groups, stringResource(R.string.sales_projects_buyers), { vm.loadBuyers(); sheet = InvSheet.Buyers }, tint = Crm.colors.ink)
        IconAction(Icons.Outlined.QrCode2, stringResource(R.string.sales_projects_qr), { vm.loadQr { sheet = InvSheet.Qr } }, tint = Crm.colors.ink)
    }) {
        when {
            p == null && ui.error != null -> ErrorState(ui.error!!, vm::load)
            p == null -> CenteredLoading()
            else -> LazyColumn(contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                if (p.reraNumber.isBlank()) item("rera") { Notice("MahaRERA number is missing, so project marketing is blocked.", Modifier.padding(horizontal = Space.page)) }
                if (p.verifyNote.isNotBlank()) item("verify") { Notice(p.verifyNote, Modifier.padding(horizontal = Space.page)) }
                item("stats") {
                    StatStrip {
                        StripStat("Available", p.availableUnits.toString(), Tone.Ok, width = 120.dp)
                        StripStat("On hold", p.heldUnits.toString(), Tone.Warn, width = 120.dp)
                        StripStat("Booked", p.soldUnits.toString(), Tone.Slate, width = 120.dp)
                    }
                }
                if (vm.canEdit || vm.canManage || vm.isAdmin) item("manage") {
                    FlowRow(Modifier.padding(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (vm.canEdit) CrmButton("Edit project", { sheet = InvSheet.EditProject }, size = com.archstone.connect.ui.design.ButtonSize.Sm, icon = com.archstone.connect.ui.design.CrmIcons.Pencil)
                        if (vm.canManage) CrmButton("Upload sheet", { sheet = InvSheet.Upload }, size = com.archstone.connect.ui.design.ButtonSize.Sm, icon = com.archstone.connect.ui.design.CrmIcons.Upload)
                        if (vm.canManage && shown.isNotEmpty()) CrmButton("Change flats", { sheet = InvSheet.Bulk }, size = com.archstone.connect.ui.design.ButtonSize.Sm, icon = com.archstone.connect.ui.design.CrmIcons.Pencil)
                        if (vm.canManage) CrmButton("Floor plan", { sheet = InvSheet.FloorPlan }, variant = ButtonVariant.Primary, size = com.archstone.connect.ui.design.ButtonSize.Sm, icon = com.archstone.connect.ui.design.CrmIcons.Plus)
                        if (vm.isAdmin) EraseButton("Delete project", { preview({ vm.ops.get("/erase/projects/${p.id}") }) { InvSheet.DeleteProject(it) } }, loading = previewing)
                    }
                }
                item("legend") {
                    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        listOf("Available" to p.availableUnits, "Hold" to p.heldUnits, "Booked" to p.soldUnits).forEach { (s, n) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val tn = tone(ProjectRules.unitTone(s))
                                Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(tn.bg).border(1.dp, tn.dot, RoundedCornerShape(3.dp)))
                                Spacer(Modifier.width(6.dp))
                                Text("$s ($n)", style = CrmText.caption, color = Crm.colors.muted)
                            }
                        }
                    }
                }
                if (ui.units.isNotEmpty()) item("filters") {
                    FilterBar(f.q, vm::setQuery, stringResource(R.string.sales_projects_find_unit), f.active, { sheet = InvSheet.Filters },
                        shown.size, ui.units.size, "units", vm::clearFilters)
                }
                if (vm.isAdmin && shown.isNotEmpty()) item("delete-shown") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page), horizontalArrangement = Arrangement.End) {
                        val label = "Delete ${if (shown.size == ui.units.size) "all" else "the"} ${shown.size} shown flat${if (shown.size == 1) "" else "s"}"
                        EraseButton(label, {
                            val ids = shown
                            preview({ vm.ops.post("/erase/units/preview", com.archstone.connect.ui.admin.workplace.jObj("ids" to com.archstone.connect.ui.admin.workplace.jArr(ids.map { com.archstone.connect.ui.admin.workplace.jNum(it.id) }))) }) { InvSheet.DeleteShown(ids, it) }
                        }, loading = previewing)
                    }
                }
                when {
                    ui.loading && ui.units.isEmpty() -> item("loading") { InlineLoader() }
                    ui.units.isEmpty() -> item("empty") {
                        EmptyState(Icons.Outlined.Domain, stringResource(R.string.sales_projects_units_empty), stringResource(R.string.sales_projects_units_empty_line))
                    }
                    shown.isEmpty() -> item("none") { EmptyState(Icons.Outlined.Domain, "No units match", stringResource(R.string.sales_clear_filter)) }
                    else -> towers.forEach { (tower, floors) ->
                        item("t-$tower") { TowerCard(tower, floors, Modifier.padding(horizontal = Space.page)) { sheet = InvSheet.UnitInfo(it) } }
                    }
                }
                if (ui.media.isNotEmpty()) item("media") {
                    // web Projects.tsx "Files": the project's property files as chips; a tap opens the file.
                    CrmCard(Modifier.padding(horizontal = Space.page), padding = PaddingValues(14.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Files", style = CrmText.cardTitle, color = Crm.colors.ink)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ui.media.forEach { m ->
                                    Pill(m.title, Tone.Brand, Modifier.heightIn(min = 40.dp).semantics { contentDescription = "Open ${m.title}" }, onClick = {
                                        val url = graph.client.absolute(m.preview.ifBlank { m.url }) ?: m.url
                                        if (!com.archstone.connect.ui.account.openUri(context, url)) scope.launch { snackbar.showSnackbar("No app on this phone can open this file.") }
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    when (val s = sheet) {
        is InvSheet.UnitInfo -> UnitSheet(ui.units.firstOrNull { it.id == s.u.id } ?: s.u, vm, graph, busy) { sheet = null }
        InvSheet.EditProject -> p?.let { ProjectEditorSheet(vm.ops, it, { sheet = null }) { sheet = null; vm.saved() } }
        InvSheet.Upload -> UploadSheetSheet(vm.ops, vm.projectId, vm.pricing, { sheet = null }) { sheet = null; vm.saved() }
        InvSheet.Bulk -> BulkChangeSheet(vm.ops, vm.projectId, shown, vm.pricing, { sheet = null }) { sheet = null; vm.saved() }
        InvSheet.FloorPlan -> FloorPlanSheet(vm.ops, vm.projectId, vm.pricing, { sheet = null }) { sheet = null; vm.saved() }
        is InvSheet.DeleteShown -> DeleteShownFlatsSheet(vm.ops, s.units, s.preview, { sheet = null }) { sheet = null; vm.saved() }
        is InvSheet.DeleteProject -> p?.let { DeleteProjectSheet(vm.ops, it, s.preview, { sheet = null }) { sheet = null; vm.saved(); onBack() } }
        InvSheet.Buyers -> BuyersSheet(p?.name.orEmpty(), ui.buyers, { sheet = null }) { id -> sheet = null; onOpenLead(id) }
        InvSheet.Qr -> QrSheet(p?.name.orEmpty(), ui, { sheet = null })
        InvSheet.Filters -> FilterSheet(
            groups = listOf(
                FilterGroup("status", "Status", optionsFrom(ui.units) { it.status }),
                FilterGroup("tower", "Tower", optionsFrom(ui.units) { it.tower }),
                FilterGroup("configuration", "Home type", optionsFrom(ui.units) { it.configuration }),
                FilterGroup("budget", "Price", listOf(Choice("lt100", "Under ₹1 Cr"), Choice("100-200", "₹1 to 2 Cr"), Choice("gt200", "Above ₹2 Cr"))),
            ),
            values = f.values(), onChange = vm::setFilter, onClear = vm::clearFilters, shown = shown.size, noun = "units",
            onDismiss = { sheet = null },
        )
        null -> Unit
    }
}

@Composable
private fun TowerCard(tower: String, floors: Map<Int, List<Flat>>, modifier: Modifier, onUnit: (Flat) -> Unit) {
    CrmCard(modifier, tone = Tone.Brand, padding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.Domain, size = ChipSize.Sm)
                Spacer(Modifier.width(8.dp))
                Text("Tower $tower", style = CrmText.cardTitle, color = Crm.colors.ink)
            }
            floors.forEach { (floor, units) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Floor $floor", style = CrmText.caption, color = Crm.colors.muted, modifier = Modifier.width(56.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        units.forEach { u -> FlatButton(u) { onUnit(u) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun FlatButton(u: Flat, onClick: () -> Unit) {
    val booked = u.status in setOf("Booked", "Sold")
    val notForSale = u.status == "Not for sale"
    val t = tone(ProjectRules.unitTone(u.status))
    val c = Crm.colors
    Column(
        Modifier.heightIn(min = 52.dp).widthIn(min = 64.dp).clip(CrmShape.button)
            .background(if (booked || notForSale) c.surface2 else t.bg)
            .border(1.dp, if (booked || notForSale) c.line else t.dot.copy(alpha = 0.55f), CrmShape.button)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Unit ${u.number}, ${u.status}" }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(u.number, style = CrmText.label, color = if (booked || notForSale) c.muted else t.fg)
        Text(ProjectRules.shortConfig(u.configuration), style = CrmText.caption.copy(fontSize = CrmText.count.fontSize), color = (if (booked || notForSale) c.muted else t.fg).copy(alpha = 0.75f))
    }
}

private enum class UnitAction { None, Hold, Book, Customer, Edit, EraseBooking, DeleteFlat }

/** One flat (web UnitModal): its details and the actions this person may take. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnitSheet(u: Flat, vm: InventoryViewModel, graph: AppGraph, busy: Boolean, onDismiss: () -> Unit) {
    val rights = ProjectRules.rights(vm.session, u)
    var action by remember { mutableStateOf(UnitAction.None) }
    var customer by remember { mutableStateOf<Customer?>(null) }
    var amount by remember { mutableStateOf(u.priceLakhs?.let { com.archstone.connect.ui.bookings.BookingRules.num(it) }.orEmpty()) }
    val open: (UnitAction) -> Unit = { a ->
        action = a
        // Booking a held flat starts with the customer it is held for.
        customer = if (a == UnitAction.Book && u.status == "Hold" && u.leadId != null) Customer(u.leadId, u.leadName.orEmpty(), "", "Held for") else null
    }
    // The erase windows replace the flat sheet (one sheet at a time).
    if (action != UnitAction.EraseBooking && action != UnitAction.DeleteFlat) CrmBottomSheet(onDismiss, title = "Unit ${u.number}, Tower ${u.tower}", icon = Icons.Outlined.Key, iconTone = ProjectRules.unitTone(u.status)) {
        Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FactGrid(listOf(
                "Status" to u.status,
                "Configuration" to (u.configuration?.takeIf { it.isNotBlank() } ?: "—"),
                "Price" to SalesFormat.lakhs(u.priceLakhs),
                "Basic rate" to SalesFormat.rateText(u.ratePsf, u.priceLakhs, u.saleableSqft, u.carpetSqft),
                "Carpet area" to (u.carpetSqft?.let { "${com.archstone.connect.ui.bookings.BookingRules.num(it)} sq ft" } ?: "—"),
                "Saleable area" to (u.saleableSqft?.let { "${com.archstone.connect.ui.bookings.BookingRules.num(it)} sq ft" } ?: "—"),
                "Facing" to u.facing,
                "Customer" to u.leadName,
                "Held until" to u.holdUntil?.let { SalesFormat.dateTime(it) },
                "Held by" to u.heldByName,
            ))
            u.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = Crm.colors.body) }
            if (u.pendingBooking) Notice("A booking request for this flat is waiting for approval.")
            if (u.hasBooking) Text("This flat has a booking record, so it keeps its buyer. Manage it from Bookings.", style = CrmText.hint, color = Crm.colors.muted)

            if (action == UnitAction.Edit) EditFlatForm(vm.ops, u, vm.pricing, onDone = { vm.saved(); onDismiss() }, onCancel = { action = UnitAction.None })
            if (action in setOf(UnitAction.Hold, UnitAction.Book, UnitAction.Customer)) {
                Hairline()
                CustomerPicker(graph, customer, { customer = it }, label = if (action == UnitAction.Hold) "Hold for customer" else "Customer")
                if (action == UnitAction.Book) {
                    CrmTextField(amount, { v -> amount = v.filter { it.isDigit() || it == '.' }.take(10) }, label = "Booking amount (₹ Lakhs)",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Text(ProjectRules.bookNote(vm.isAdmin), style = CrmText.hint, color = Crm.colors.muted)
                }
            }
        }
        if (action == UnitAction.None) {
            val any = rights.book || rights.hold || rights.changeCustomer || rights.release || vm.canEditFlats || vm.isAdmin
            if (any) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rights.book) CrmButton(stringResource(R.string.sales_projects_book), { open(UnitAction.Book) }, variant = ButtonVariant.Primary, icon = Icons.Outlined.CheckCircle)
                if (rights.hold) CrmButton(stringResource(R.string.sales_projects_hold), { open(UnitAction.Hold) }, icon = Icons.Outlined.HourglassTop)
                if (rights.changeCustomer) CrmButton(if (u.leadId != null) "Change customer" else "Set customer", { open(UnitAction.Customer) })
                if (rights.release) CrmButton(stringResource(R.string.sales_projects_release), { vm.release(u) { ok -> if (ok) onDismiss() } }, loading = busy)
                // web UnitModal: Edit flat (inventory.manage), Erase booking and Delete flat (admin).
                if (vm.canEditFlats) CrmButton("Edit flat", { action = UnitAction.Edit }, icon = com.archstone.connect.ui.design.CrmIcons.Pencil)
                if (vm.isAdmin && u.bookingId != null) EraseButton("Erase booking", { action = UnitAction.EraseBooking })
                if (vm.isAdmin) EraseButton("Delete flat", { action = UnitAction.DeleteFlat })
            }
            Spacer(Modifier.height(4.dp))
        } else if (action == UnitAction.Hold || action == UnitAction.Book || action == UnitAction.Customer) {
            val c = customer
            val amt = amount.toDoubleOrNull()
            when (action) {
                UnitAction.Hold -> SheetActions(stringResource(R.string.sales_projects_hold), { c?.let { vm.hold(u, it.id) { ok -> if (ok) onDismiss() } } },
                    enabled = c != null, loading = busy, secondary = "Back", onSecondary = { action = UnitAction.None })
                UnitAction.Book -> SheetActions(if (vm.isAdmin) "Book now" else "Send for approval", { if (c != null && amt != null) vm.book(u, c.id, amt) { ok -> if (ok) onDismiss() } },
                    enabled = c != null && (amt ?: 0.0) > 0, loading = busy, secondary = "Back", onSecondary = { action = UnitAction.None })
                else -> SheetActions("Save customer", { c?.let { vm.setCustomer(u, it.id) { ok -> if (ok) onDismiss() } } },
                    enabled = c != null, loading = busy, secondary = "Back", onSecondary = { action = UnitAction.None })
            }
        }
    }
    if (action == UnitAction.EraseBooking && u.bookingId != null) {
        com.archstone.connect.ui.bookings.EraseBookingSheet(vm.ops, u.bookingId, { action = UnitAction.None }) {
            graph.live.emit("bookings"); vm.saved(); onDismiss()
        }
    }
    if (action == UnitAction.DeleteFlat) DeleteFlatSheet(vm.ops, u, { action = UnitAction.None }) { vm.saved(); onDismiss() }
}

/** Buyers who may fit this project (web "Matching buyers"), best match first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BuyersSheet(project: String, buyers: List<Buyer>?, onDismiss: () -> Unit, onOpenLead: (Long) -> Unit) {
    CrmBottomSheet(onDismiss, title = "Buyers who may fit $project", icon = Icons.Outlined.Groups) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
            when {
                buyers == null -> InlineLoader()
                buyers.isEmpty() -> EmptyState(Icons.Outlined.Groups, "No matching buyers yet", "Add budget and home type to your leads to see matches.")
                else -> buyers.forEachIndexed { i, b ->
                    if (i > 0) Hairline()
                    ListRow(
                        title = b.name,
                        subtitle = (listOfNotNull(b.stage, b.ownerName) + b.reasons).joinToString(" · "),
                        trailing = { Pill("${b.match}%", if (b.match >= 80) Tone.Ok else Tone.Brand) },
                        onClick = { onOpenLead(b.id) },
                    )
                }
            }
        }
    }
}

/** The hoarding QR code (web "WhatsApp QR"): scanning opens a WhatsApp chat with the team about this project. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QrSheet(project: String, ui: InventoryUi, onDismiss: () -> Unit) {
    val context = LocalContext.current
    CrmBottomSheet(onDismiss, title = "QR code for $project", icon = Icons.Outlined.QrCode2) {
        ui.qr?.let { bmp ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Image(bmp.asImageBitmap(), "WhatsApp QR code", Modifier.size(240.dp).clip(CrmShape.button).background(Color.White))
            }
        }
        Text("Print this on hoardings. Scanning opens a WhatsApp chat with your team, and the project is recorded automatically.",
            style = CrmText.hint, color = Crm.colors.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        if (ui.qrLink.isNotEmpty()) CrmButton("Share link", {
            runCatching {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ui.qrLink), null)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Share)
        Spacer(Modifier.height(4.dp))
    }
}

