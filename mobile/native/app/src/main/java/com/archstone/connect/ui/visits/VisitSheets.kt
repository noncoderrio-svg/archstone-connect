package com.archstone.connect.ui.visits

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.HowToReg
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.R
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.projects.Choice
import com.archstone.connect.ui.projects.ChoiceField
import com.archstone.connect.ui.projects.Customer
import com.archstone.connect.ui.projects.CustomerPicker
import com.archstone.connect.ui.projects.DateTimeField
import com.archstone.connect.ui.projects.Project
import com.archstone.connect.ui.projects.SalesFormat
import com.archstone.connect.ui.projects.Visit
import com.archstone.connect.ui.projects.salesNow
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Check a customer in (web CheckInModal): the 6-digit code they were sent, or for an admin / site head "No code?" with
 * a reason for the audit log. The phone's location goes with it when allowed (asked here, once, if not yet decided).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckInSheet(v: Visit, vm: VisitsViewModel, busy: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var otp by remember { mutableStateOf("") }
    var override by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var locating by remember { mutableStateOf(false) }
    val ready = if (override) reason.isNotBlank() else otp.length == 6

    val submit: () -> Unit = {
        locating = true
        scope.launch {
            val place = CheckInLocation.current(context)
            locating = false
            vm.checkIn(v, otp.trim(), if (override) reason.trim() else null, place) { ok -> if (ok) onDone() }
        }
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { submit() }

    CrmBottomSheet(onDone, title = "Check in ${v.leadName}", subtitle = "${SalesFormat.dateTime(v.scheduledAt)} · ${v.projectName.orEmpty()}", icon = Icons.Outlined.HowToReg) {
        if (override) {
            CrmTextField(reason, { reason = it.take(200) }, label = "Why is there no code?", singleLine = false, minLines = 2,
                supporting = "This is recorded in the audit log.")
        } else {
            CrmTextField(otp, { s -> otp = s.filter { it.isDigit() }.take(6) }, label = stringResource(R.string.sales_visits_code_label),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
        }
        Text(stringResource(R.string.sales_visits_location_note), style = CrmText.hint, color = Crm.colors.muted)
        if (vm.canOverride) {
            CrmButton(if (override) stringResource(R.string.sales_visits_use_code) else stringResource(R.string.sales_visits_no_code),
                { override = !override }, variant = ButtonVariant.Ghost)
        }
        SheetActions(
            primary = stringResource(R.string.sales_visits_check_in), enabled = ready, loading = busy || locating,
            onPrimary = {
                if (CheckInLocation.allowed(context)) submit()
                else askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            },
            secondary = stringResource(R.string.sales_cancel), onSecondary = onDone,
        )
    }
}

/** A new date and time (web RescheduleModal). The code stays the same; the customer is sent the new time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RescheduleSheet(v: Visit, vm: VisitsViewModel, busy: Boolean, onDone: () -> Unit) {
    val now = salesNow()
    var at by remember { mutableStateOf<Instant?>(null) }
    var reason by remember { mutableStateOf("") }
    val future = VisitRules.inFuture(at, now)
    CrmBottomSheet(onDone, title = "Reschedule ${v.leadName}", icon = Icons.Outlined.CalendarMonth) {
        Text("Now ${SalesFormat.dateTime(v.scheduledAt)} at ${v.projectName.orEmpty()}. The customer's code stays the same and they are sent the new time on WhatsApp.",
            style = CrmText.hint, color = Crm.colors.muted)
        DateTimeField("New date and time", at, { at = it })
        CrmTextField(reason, { reason = it.take(200) }, label = "Reason (optional)", placeholder = "e.g. Customer travelling, asked for Sunday")
        if (at != null && !future) ErrorNote("Choose a time in the future.")
        SheetActions(stringResource(R.string.sales_visits_reschedule), { at?.let { t -> vm.reschedule(v, t, reason) { ok -> if (ok) onDone() } } },
            enabled = future, loading = busy, secondary = stringResource(R.string.sales_cancel), onSecondary = onDone)
    }
}

/** Close a visit (web CloseModal): the outcome, interest, feedback and what happens next. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CloseVisitSheet(v: Visit, vm: VisitsViewModel, busy: Boolean, onDone: () -> Unit) {
    val now = salesNow()
    val outcomes = VisitRules.closeOutcomes(v)
    var outcome by remember { mutableStateOf(if (v.status == "Checked In") "Completed" else "No Show") }
    var rating by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var step by remember { mutableStateOf("") }
    var nextAt by remember { mutableStateOf<Instant?>(null) }
    var nextType by remember { mutableStateOf("Call back") }
    val needsTime = VisitRules.needsTime(step)
    val ok = !needsTime || VisitRules.inFuture(nextAt, now)
    CrmBottomSheet(onDone, title = "Close visit", subtitle = v.leadName, icon = Icons.Outlined.TaskAlt) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ChoiceField("Outcome", outcome, outcomes.map { Choice(it, it) }, { outcome = it; step = "" })
            if (outcome == "Completed") {
                ChoiceField("Customer interest", rating, listOf(Choice("", "Not rated")) + (5 downTo 1).map { Choice("$it", "$it of 5") }, { rating = it })
            }
            CrmTextField(feedback, { feedback = it.take(1000) }, label = "Feedback", singleLine = false, minLines = 2)
            Text("Next step", style = CrmText.label, color = Crm.colors.ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VisitRules.nextSteps(outcome).forEach { s ->
                    CrmChip(VisitRules.nextStepLabel(s), step == s, { step = s }, icon = if (step == s) Icons.Outlined.Check else null)
                }
            }
            if (needsTime) {
                DateTimeField(if (step == "revisit") "Revisit date and time" else "Follow-up date and time", nextAt, { nextAt = it })
                if (step == "follow_up") ChoiceField("Follow-up type", nextType, VisitRules.FOLLOW_UP_TYPES.map { Choice(it, it) }, { nextType = it })
                if (nextAt != null && !VisitRules.inFuture(nextAt, now)) ErrorNote("Choose a time in the future.")
            }
        }
        SheetActions(stringResource(R.string.sales_save), {
            vm.close(v, outcome, rating.toIntOrNull(), feedback, step, nextAt, nextType) { done -> if (done) onDone() }
        }, enabled = ok, loading = busy, secondary = stringResource(R.string.sales_cancel), onSecondary = onDone)
    }
}

/**
 * Book a site visit (web LeadDetail VisitModal), here with a customer search so it can start from the visits list.
 * The server moves the lead to Site Visit Scheduled, adds the reminder and sends the check-in code on WhatsApp.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleVisitSheet(graph: AppGraph, vm: VisitsViewModel, projects: List<Project>, busy: Boolean, initial: Customer? = null,
    /** An admin booking for one person on a shared lead: whose visit it is, and their project to start with. */
    personId: Long? = null, projectId: Long? = null, onDone: () -> Unit) {
    val now = salesNow()
    var customer by remember { mutableStateOf(initial) }
    var project by remember { mutableStateOf(projectId?.toString().orEmpty()) }
    var at by remember { mutableStateOf<Instant?>(null) }
    var pickup by remember { mutableStateOf(false) }
    val ready = customer != null && project.isNotEmpty() && VisitRules.inFuture(at, now)
    CrmBottomSheet(onDone, title = "Schedule site visit", icon = Icons.Outlined.EventAvailable) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CustomerPicker(graph, customer, { customer = it })
            ChoiceField("Project", project, projects.map { Choice(it.id.toString(), it.name) }, { project = it })
            DateTimeField("Date and time", at, { at = it })
            CheckRow("Customer needs pickup", pickup, { pickup = it })
            InfoNote("A check-in code is sent on WhatsApp when the customer has allowed messages.", Icons.Outlined.HowToReg)
        }
        SheetActions("Schedule", {
            val c = customer; val p = project.toLongOrNull(); val t = at
            if (c != null && p != null && t != null) vm.schedule(c.id, p, t, pickup, personId.takeIf { c.id == initial?.id }) { ok -> if (ok) onDone() }
        }, enabled = ready, loading = busy, secondary = stringResource(R.string.sales_cancel), onSecondary = onDone)
    }
}
