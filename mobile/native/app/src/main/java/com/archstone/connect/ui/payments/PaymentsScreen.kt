package com.archstone.connect.ui.payments

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Domain
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.ReceiptLong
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.bookings.RecordPaymentSheet
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.projects.Choice
import com.archstone.connect.ui.projects.ChoiceField
import com.archstone.connect.ui.projects.CountChips
import com.archstone.connect.ui.projects.DateField
import com.archstone.connect.ui.projects.FilterBar
import com.archstone.connect.ui.projects.Messages
import com.archstone.connect.ui.projects.PaymentBooking
import com.archstone.connect.ui.projects.PaymentStage
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.SalesPage
import com.archstone.connect.ui.projects.StageStrip
import com.archstone.connect.ui.projects.StatStrip
import com.archstone.connect.ui.projects.StripStat
import com.archstone.connect.ui.projects.salesNow
import com.archstone.connect.ui.theme.Crm
import java.time.LocalDate

private sealed interface PaySheet {
    data class FollowUp(val p: PaymentStage, val buyer: String) : PaySheet
    data class Receive(val p: PaymentStage, val buyer: String) : PaySheet
}

/**
 * Payment follow-up (web /payments): one project at a time, its totals, the stage strip (tap a stage to see buyers whose
 * next payment is that stage), then every active booking with its payment stages in order. Each unpaid stage has
 * "Follow-up" and "Mark received"; a paid one opens its receipt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentsScreen(vm: PaymentsViewModel, onBack: (() -> Unit)?, onOpenBooking: (Long) -> Unit, onOpenLead: (Long) -> Unit, onReceipt: (Long, Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    Messages(vm.messages)
    var sheet by remember { mutableStateOf<PaySheet?>(null) }
    val d = ui.data
    val rows = remember(d, ui.q, ui.state, ui.stage) { PaymentRules.filter(d?.bookings.orEmpty(), ui.q, ui.state, ui.stage) }

    SalesPage(stringResource(R.string.sales_payments_title), onBack, subtitle = stringResource(R.string.sales_payments_subtitle)) {
        PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
            when {
                ui.loading && d == null -> SkeletonCards(4)
                d == null -> ErrorState(ui.error ?: "Something went wrong. Please try again.", { vm.load() })
                d.projects.isEmpty() -> EmptyState(Icons.Outlined.Domain, stringResource(R.string.sales_payments_no_projects), stringResource(R.string.sales_payments_no_projects_line))
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                    if (d.projects.size > 1) item("project") {
                        ChoiceField("Project", d.projectId.toString(), d.projects.map { Choice(it.id.toString(), it.name) },
                            { it.toLongOrNull()?.let(vm::setProject) }, Modifier.padding(start = Space.page, end = Space.page, top = 12.dp))
                    }
                    item("stats") {
                        val s = d.summary
                        StatStrip(Modifier.padding(top = if (d.projects.size > 1) 0.dp else 12.dp)) {
                            StripStat("Overdue", SalesFormat.lakhs(s.overdueLakhs), if (s.overdueLakhs > 0) Tone.Danger else Tone.Slate, alert = s.overdueLakhs > 0)
                            StripStat("Due in 7 days", SalesFormat.lakhs(s.dueWeekLakhs), Tone.Gold)
                            StripStat("Collected this month", SalesFormat.lakhs(s.collectedMonthLakhs), Tone.Ok, width = 176.dp)
                            StripStat("Bookings without a schedule", s.withoutSchedule.toString(), if (s.withoutSchedule > 0) Tone.Danger else Tone.Slate,
                                alert = s.withoutSchedule > 0, width = 196.dp)
                        }
                    }
                    if (d.stages.isNotEmpty()) item("strip") { StageRow(d.stages, ui.stage, vm::setStage) }
                    item("filter") {
                        FilterBar(ui.q, vm::setQuery, stringResource(R.string.sales_payments_search), listOf(ui.state, ui.stage).count { it.isNotEmpty() }, null,
                            rows.size, d.bookings.size, "bookings", vm::clear)
                    }
                    item("states") {
                        CountChips(listOf(Choice("", "All") to null) + PaymentRules.STATES.map { st -> Choice(st, st) to d.bookings.count { b -> b.stages.any { it.state == st } } },
                            ui.state, vm::setState)
                    }
                    if (rows.isEmpty()) item("none") {
                        EmptyState(Icons.Outlined.Key, if (d.bookings.isNotEmpty()) "No bookings match" else "No active bookings on this project", if (d.bookings.isNotEmpty()) stringResource(R.string.sales_clear_filter) else "")
                    } else items(rows, key = { it.id }) { b ->
                        PaymentBookingCard(b, ui.stage, vm.canFollowUp, vm.canRecord, Modifier.padding(horizontal = Space.page),
                            onOpenBooking = { onOpenBooking(b.id) }, onOpenLead = { onOpenLead(b.leadId) },
                            onFollowUp = { p -> vm.loadHistory(p); sheet = PaySheet.FollowUp(p, b.leadName) },
                            onReceive = { p -> sheet = PaySheet.Receive(p, b.leadName) },
                            onReceipt = { p -> onReceipt(b.id, p.id) })
                    }
                }
            }
        }
    }

    when (val s = sheet) {
        is PaySheet.FollowUp -> FollowUpSheet(s.p, s.buyer, d?.outcomes?.takeIf { it.isNotEmpty() } ?: PaymentRules.OUTCOMES, ui.history, busy, { sheet = null }) { outcome, notes, promised ->
            vm.followUp(s.p, outcome, notes, promised) { ok -> if (ok) sheet = null }
        }
        is PaySheet.Receive -> RecordPaymentSheet(
            com.archstone.connect.ui.projects.Payment(s.p.id, s.p.bookingId, s.p.label, s.p.dueDate, s.p.amountLakhs), s.buyer, busy, { sheet = null },
        ) { ref -> vm.receive(s.p, ref, { ok -> if (ok) sheet = null }, onReceipt) }
        null -> Unit
    }
}

@Composable
private fun StageRow(stages: List<StageStrip>, picked: String, onPick: (String) -> Unit) {
    val c = Crm.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Stages · tap one to see buyers whose next payment is that stage", style = CrmText.caption, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp))
        androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(stages, key = { it.label }) { st ->
                val on = picked == st.label
                Column(
                    Modifier.width(184.dp).clip(CrmShape.card).background(if (on) c.brandSoft else c.surface)
                        .border(if (on) 2.dp else 1.dp, if (on) c.brand else c.line, CrmShape.card)
                        .clickable(role = Role.Tab) { onPick(st.label) }.padding(12.dp),
                ) {
                    Text(st.label, style = CrmText.label, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${st.received} received · ${st.overdue} overdue", style = CrmText.caption, color = if (st.overdue > 0) c.dangerInk else c.muted)
                    Text("${SalesFormat.lakhs(st.pendingLakhs)} pending", style = CrmText.rowTitle, color = c.ink, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaymentBookingCard(
    b: PaymentBooking, stage: String, canFollowUp: Boolean, canRecord: Boolean, modifier: Modifier,
    onOpenBooking: () -> Unit, onOpenLead: () -> Unit, onFollowUp: (PaymentStage) -> Unit, onReceive: (PaymentStage) -> Unit, onReceipt: (PaymentStage) -> Unit,
) {
    val c = Crm.colors
    val overdue = PaymentRules.hasOverdue(b)
    CrmCard(modifier, padding = PaddingValues(0.dp), tone = if (overdue) Tone.Danger else Tone.Ok) {
        Column {
            Column(Modifier.fillMaxWidth().clickable(onClick = onOpenBooking).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(b.leadName, style = CrmText.rowTitle, color = c.brandInk, modifier = Modifier.clickable(role = Role.Button, onClick = onOpenLead))
                Text("Flat ${b.tower.orEmpty()}-${b.unitNumber.orEmpty()} · ${b.phone} · booked ${SalesFormat.prettyDate(b.createdAt)}", style = CrmText.hint, color = c.muted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(SalesFormat.lakhs(b.collectedLakhs), style = CrmText.label, color = c.ink)
                    Text(" of ${SalesFormat.lakhs(b.amountLakhs)} collected", style = CrmText.hint, color = c.muted)
                }
                if (b.amountLakhs > 0) ProgressBar((b.collectedLakhs / b.amountLakhs).toFloat(), t = if (overdue) Tone.Danger else Tone.Ok, height = 6.dp)
            }
            Hairline()
            if (b.stages.isEmpty()) {
                Text("No payment schedule yet. Create one on the booking.", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(16.dp))
            }
            b.stages.forEachIndexed { i, p ->
                if (i > 0) Hairline(inset = 16.dp)
                Column(
                    Modifier.fillMaxWidth().then(if (stage.isNotEmpty() && p.label == stage) Modifier.background(c.brandSoft.copy(alpha = 0.5f)) else Modifier)
                        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(24.dp).clip(CircleShape).background(c.surface2), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", style = CrmText.caption, color = c.muted)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.label, style = CrmText.label, color = c.ink)
                            Text(
                                "Due ${SalesFormat.prettyDate(p.dueDate)}" + (p.paidAt?.let { " · received ${SalesFormat.dateTime(it)}" } ?: "") +
                                    (if (p.paidAt == null && !p.lastOutcome.isNullOrEmpty()) " · last: ${p.lastOutcome}" + (p.promisedOn?.let { " (${SalesFormat.prettyDate(it)})" } ?: "") else ""),
                                style = CrmText.caption, color = c.muted,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(SalesFormat.lakhs(p.amountLakhs), style = CrmText.label, color = c.ink)
                            Pill(p.state, PaymentRules.stateTone(p.state))
                        }
                    }
                    FlowRow(Modifier.padding(start = 34.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (p.paidAt != null) {
                            CrmButton(p.receiptNumber ?: "Receipt", { onReceipt(p) }, size = ButtonSize.Sm, icon = Icons.Outlined.ReceiptLong)
                        } else {
                            if (canFollowUp) CrmButton(stringResource(R.string.sales_payments_follow_up), { onFollowUp(p) }, size = ButtonSize.Sm, icon = Icons.Outlined.Chat)
                            if (canRecord) CrmButton(stringResource(R.string.sales_payments_mark_received), { onReceive(p) }, variant = ButtonVariant.Primary, size = ButtonSize.Sm, icon = Icons.Outlined.ReceiptLong)
                        }
                    }
                }
            }
        }
    }
}

/** Log a payment follow-up (web FollowUpModal): outcome, promised date, notes, and the earlier follow-ups under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FollowUpSheet(
    p: PaymentStage, buyer: String, outcomes: List<String>, history: List<com.archstone.connect.ui.projects.PaymentFollowup>?, busy: Boolean,
    onDismiss: () -> Unit, onSave: (String, String, LocalDate?) -> Unit,
) {
    val c = Crm.colors
    val today = SalesFormat.today(salesNow())
    var outcome by remember { mutableStateOf(outcomes.first()) }
    var notes by remember { mutableStateOf("") }
    var promised by remember { mutableStateOf<LocalDate?>(null) }
    val problem = PaymentRules.followupProblem(outcome, promised, today)
    CrmBottomSheet(onDismiss, title = "Follow-up: ${p.label}", subtitle = "$buyer · ${SalesFormat.lakhs(p.amountLakhs)} due ${SalesFormat.prettyDate(p.dueDate)}", icon = Icons.Outlined.Chat) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ChoiceField("Outcome", outcome, outcomes.map { Choice(it, it) }, { outcome = it })
            DateField(if (outcome == "Promised to pay") "Promised date (needed)" else "Promised date", promised, { promised = it }, min = today, clearable = true)
            CrmTextField(notes, { notes = it.take(1000) }, label = "Notes", singleLine = false, minLines = 2)
            if (promised != null || outcome != "Promised to pay") problem?.let { ErrorNote(it) }
            Text("Earlier follow-ups", style = CrmText.label, color = c.ink)
            when {
                history == null -> InlineLoader()
                history.isEmpty() -> Text("No follow-ups yet.", style = CrmText.hint, color = c.muted)
                else -> CrmCard(padding = PaddingValues(0.dp)) {
                    Column {
                        history.forEachIndexed { i, x ->
                            if (i > 0) Hairline()
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Pill(x.outcome, PaymentRules.outcomeTone(x.outcome))
                                    Spacer(Modifier.width(8.dp))
                                    Text("${SalesFormat.dateTime(x.createdAt)} · ${x.userName ?: "Someone"}" + (x.promisedOn?.let { " · promised ${SalesFormat.prettyDate(it)}" } ?: ""),
                                        style = CrmText.caption, color = c.muted)
                                }
                                x.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
                            }
                        }
                    }
                }
            }
        }
        SheetActions("Save follow-up", { onSave(outcome, notes, promised) }, enabled = problem == null, loading = busy, secondary = "Close", onSecondary = onDismiss)
    }
}

