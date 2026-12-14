package com.archstone.connect.ui.bookings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EventNote
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Wallet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonHint
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.projects.BookingDetail
import com.archstone.connect.ui.projects.Choice
import com.archstone.connect.ui.projects.ChoiceField
import com.archstone.connect.ui.projects.DateField
import com.archstone.connect.ui.projects.Messages
import com.archstone.connect.ui.projects.Payment
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesPage
import com.archstone.connect.ui.projects.salesNow
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * One booking (web BookingModal), as its own page on a phone: the unit and amount, the handover stage, the payment
 * schedule with "Record payment" and receipts, the buyer page link, and (admin) cancelling.
 */
@Composable
fun BookingScreen(vm: BookingViewModel, onBack: () -> Unit, onOpenLead: (Long) -> Unit, onReceipt: (bookingId: Long, paymentId: Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    Messages(vm.messages)
    val d = ui.detail
    SalesPage(d?.booking?.let { "${it.leadName}: ${it.projectName.orEmpty()}" } ?: "Booking", onBack) {
        when {
            d == null && ui.error != null -> ErrorState(ui.error!!, vm::load)
            d == null -> CenteredLoading()
            else -> BookingBody(d, vm, ui.portal, busy, onOpenLead, onReceipt, onErased = onBack)
        }
    }
}

private sealed interface BookingSheet {
    data class Pay(val p: Payment) : BookingSheet
    data object Schedule : BookingSheet
    data object Cancel : BookingSheet
    data object Erase : BookingSheet
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookingBody(d: BookingDetail, vm: BookingViewModel, portal: String, busy: Boolean, onOpenLead: (Long) -> Unit, onReceipt: (Long, Long) -> Unit, onErased: () -> Unit) {
    val c = Crm.colors
    val b = d.booking
    val s = vm.session
    val manage = BookingRules.canManage(s, b)
    val payOn = s.on("payments")
    val today = SalesFormat.today(salesNow())
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var sheet by remember { mutableStateOf<BookingSheet?>(null) }
    val collected = BookingRules.paid(d.payments)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.page), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CrmCard(onClick = { onOpenLead(b.leadId) }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(b.leadName, style = CrmText.cardTitle, color = c.ink)
                Text(
                    "Tower ${b.tower.orEmpty()} · Unit ${b.unitNumber.orEmpty()} · ${SalesFormat.lakhs(b.amountLakhs)}" +
                        (if (b.discountPercent > 0) " · ${BookingRules.num(b.discountPercent)}% discount" else ""),
                    style = CrmText.hint, color = c.muted,
                )
                if (payOn && b.amountLakhs > 0) {
                    Text("${SalesFormat.lakhs(collected)} of ${SalesFormat.lakhs(b.amountLakhs)} collected", style = CrmText.label, color = c.ink)
                    ProgressBar((collected / b.amountLakhs).toFloat(), t = if (d.payments.any { BookingRules.overdue(it, today) }) Tone.Danger else Tone.Ok, height = 6.dp)
                }
            }
        }
        if (b.status == "cancelled") Notice("This booking was cancelled.")

        ChoiceField("Handover stage", b.handoverStatus, BookingRules.HANDOVER_STAGES.map { Choice(it, it) }, vm::handover, enabled = manage && !busy)

        // Payment follow-up switched off: the payment section is hidden. The payments are kept.
        if (payOn) {
            SectionCard(
                "Payments", icon = Icons.Outlined.Wallet, iconTone = Tone.Ok, count = d.payments.size.takeIf { it > 0 },
                action = if (manage) (if (d.payments.isEmpty()) "Create schedule" else "Edit schedule") else null,
                onAction = { sheet = BookingSheet.Schedule },
            ) {
                if (d.payments.isEmpty()) Text("No schedule yet", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(16.dp))
                d.payments.forEachIndexed { i, p ->
                    if (i > 0) Hairline(inset = 16.dp)
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.label, style = CrmText.rowTitle, color = c.ink)
                            Text("Due ${SalesFormat.prettyDate(p.dueDate)}" + (p.paidAt?.let { " · Paid ${SalesFormat.dateTime(it)}" } ?: ""),
                                style = CrmText.caption, color = if (BookingRules.overdue(p, today)) c.dangerInk else c.muted)
                            Text(SalesFormat.lakhs(p.amountLakhs), style = CrmText.label, color = c.ink)
                        }
                        if (p.paidAt != null) {
                            CrmButton(p.receiptNumber ?: "Receipt", { onReceipt(b.id, p.id) }, size = ButtonSize.Sm, icon = Icons.Outlined.ReceiptLong)
                        } else if (BookingRules.canRecord(s, b)) {
                            CrmButton(stringResource(R.string.sales_bookings_record_payment), { sheet = BookingSheet.Pay(p) }, variant = ButtonVariant.Primary, size = ButtonSize.Sm)
                        }
                    }
                }
            }
        }

        if (manage) {
            SectionCard("Buyer page", icon = Icons.Outlined.Link) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        (if (payOn) "A private link where the buyer sees their payments and handover progress, with no login."
                        else "A private link where the buyer sees their handover progress, with no login.") + " Creating a new link stops the old one.",
                        style = CrmText.hint, color = c.muted,
                    )
                    if (portal.isNotEmpty()) {
                        Text(portal, style = CrmText.caption, color = c.ink, modifier = Modifier.fillMaxWidth().background(c.surface2, CrmShape.button).padding(10.dp))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrmButton(if (!b.portalHash.isNullOrEmpty()) "Create new link" else "Create link", vm::makePortal, size = ButtonSize.Sm, loading = busy)
                        if (portal.isNotEmpty()) {
                            CrmButton("Copy link", {
                                copy(context, portal)
                                scope.launch { snackbar.showSnackbar("Link copied") }
                            }, size = ButtonSize.Sm, icon = Icons.Outlined.ContentCopy)
                            CrmButton("Share", { share(context, portal) }, size = ButtonSize.Sm, icon = Icons.Outlined.Share)
                        }
                        if (!b.portalHash.isNullOrEmpty()) CrmButton("Turn off", vm::stopPortal, variant = ButtonVariant.Ghost, size = ButtonSize.Sm)
                    }
                }
            }
        }

        if (BookingRules.canCancel(s, b)) {
            CrmButton("Cancel booking (keeps the record)", { sheet = BookingSheet.Cancel }, variant = ButtonVariant.Ghost, icon = Icons.Outlined.Delete)
        }
        // web Bookings.tsx: admins also get "Erase booking" (POST /erase/bookings/:id, typed ERASE + reason).
        if (BookingRules.canErase(s)) {
            CrmButton("Erase booking", { sheet = BookingSheet.Erase }, variant = ButtonVariant.Danger, icon = Icons.Outlined.Delete)
        }
    }

    when (val sh = sheet) {
        is BookingSheet.Pay -> RecordPaymentSheet(sh.p, b.leadName, busy, { sheet = null }) { ref ->
            vm.record(sh.p, ref) { ok -> if (ok) sheet = null }
        }
        BookingSheet.Schedule -> ScheduleSheet(d, busy, { sheet = null }) { items -> vm.saveSchedule(items) { ok -> if (ok) sheet = null } }
        BookingSheet.Cancel -> CancelBookingSheet(busy, { sheet = null }) { reason -> vm.cancel(reason) { ok -> if (ok) sheet = null } }
        BookingSheet.Erase -> EraseBookingSheet(vm.ops, b.id, { sheet = null }) { sheet = null; vm.erased(); onErased() }
        null -> Unit
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Buyer page", text))
}

private fun share(context: Context, text: String) = runCatching {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Record a received payment (web "Record payment" / "Mark received"): the cheque or transaction reference. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordPaymentSheet(p: Payment, buyer: String, busy: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var reference by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss, title = "Record ${p.label}", subtitle = "$buyer · ${SalesFormat.lakhs(p.amountLakhs)}", icon = Icons.Outlined.ReceiptLong, iconTone = Tone.Ok) {
        CrmTextField(reference, { reference = it.take(80) }, label = "Cheque or transaction reference")
        ButtonHint(if (reference.trim().length < 3) "Type the cheque or transaction reference (3+ characters)" else null)
        SheetActions(stringResource(R.string.sales_bookings_save_receipt), { onSave(reference) }, enabled = reference.trim().length >= 3, loading = busy,
            secondary = stringResource(R.string.sales_cancel), onSecondary = onDismiss)
    }
}

/** The payment schedule (web ScheduleEditor): milestones with a date and amount that add up to the booking. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleSheet(d: BookingDetail, busy: Boolean, onDismiss: () -> Unit, onSave: (List<BookingRules.Item>) -> Unit) {
    val c = Crm.colors
    val items = remember { mutableStateListOf<BookingRules.Item>().apply { addAll(BookingRules.startItems(d.booking, d.payments, d.defaultPlan)) } }
    val paid = BookingRules.paid(d.payments)
    val total = BookingRules.total(items, d.payments)
    val problem = BookingRules.scheduleProblem(items, d.payments, d.booking.amountLakhs)
    CrmBottomSheet(onDismiss, title = "Payment schedule", subtitle = d.booking.leadName, icon = Icons.Outlined.EventNote) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items.forEachIndexed { i, item ->
                CrmCard(padding = PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Milestone ${i + 1}", style = CrmText.label, color = c.muted, modifier = Modifier.weight(1f))
                            IconAction(Icons.Outlined.Delete, "Remove milestone", { items.removeAt(i) }, tint = c.muted)
                        }
                        CrmTextField(item.label, { items[i] = item.copy(label = it.take(80)) }, label = "Milestone")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DateField("Due date", item.dueDate.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                                { picked -> items[i] = item.copy(dueDate = picked?.toString().orEmpty()) }, Modifier.weight(1.3f))
                            CrmTextField(item.amount, { v -> items[i] = item.copy(amount = v.filter { it.isDigit() || it == '.' }.take(10)) }, Modifier.weight(1f),
                                label = "₹ Lakhs", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        }
                    }
                }
            }
            CrmButton("Add milestone", { items.add(BookingRules.Item("", "", "")) }, size = ButtonSize.Sm, icon = Icons.Outlined.Add)
            Text(
                "Total " + (if (paid > 0) "(including ${SalesFormat.lakhs(paid)} paid) " else "") + "${SalesFormat.lakhs(total)} of ${SalesFormat.lakhs(d.booking.amountLakhs)}",
                style = CrmText.label, color = c.ink,
            )
            problem?.let { Pill(it, Tone.Warn) }
        }
        SheetActions("Save schedule", { onSave(items.toList()) }, enabled = problem == null, loading = busy,
            secondary = stringResource(R.string.sales_cancel), onSecondary = onDismiss)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CancelBookingSheet(busy: Boolean, onDismiss: () -> Unit, onCancel: (String) -> Unit) {
    var reason by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss, title = "Cancel this booking?", icon = Icons.Outlined.Delete, iconTone = Tone.Danger) {
        Notice("The unit becomes available again, and unpaid commission is reversed.")
        CrmTextField(reason, { reason = it.take(300) }, label = "Reason")
        if (reason.isNotEmpty() && reason.trim().length < 3) ErrorNote("Give a reason.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmButton("Keep booking", onDismiss, Modifier.weight(1f), size = ButtonSize.Lg)
            CrmButton("Cancel booking", { onCancel(reason) }, Modifier.weight(1f), variant = ButtonVariant.Danger, size = ButtonSize.Lg,
                enabled = reason.trim().length >= 3, loading = busy)
        }
    }
}
