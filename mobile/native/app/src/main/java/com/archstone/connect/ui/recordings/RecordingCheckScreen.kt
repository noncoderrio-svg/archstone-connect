package com.archstone.connect.ui.recordings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.callsync.Brand
import com.archstone.callsync.CheckResult
import com.archstone.callsync.CheckState
import com.archstone.callsync.CheckStep
import com.archstone.callsync.FixAction
import com.archstone.callsync.RecordingSetup
import com.archstone.callsync.SelfCheck
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm

/** What the screen does for a step's fix button. */
data class CheckActions(
    val back: () -> Unit = {},
    val run: () -> Unit = {},
    val fix: (CheckResult) -> Unit = {},
    val setIncludeUpload: (Boolean) -> Unit = {},
    val sendReport: () -> Unit = {},
)

/**
 * More → Call recordings → Test call recording. [onOpenSetup] opens the Call recordings screen (the "Pick a folder"
 * fix shows the search's candidates there); [onConnectCallSync] pairs call sync with the CRM.
 */
@Composable
fun RecordingCheckScreen(
    vm: RecordingCheckViewModel,
    onBack: () -> Unit,
    onOpenSetup: () -> Unit,
    onConnectCallSync: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    // A step whose fix opened another screen: it runs again when the employee comes back.
    var pending by remember { mutableStateOf<CheckStep?>(null) }
    var pickerStep by remember { mutableStateOf<CheckStep?>(null) }
    var permStep by remember { mutableStateOf<CheckStep?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        permStep?.let { vm.rerun(it) }; permStep = null
    }
    val picker = rememberFolderPicker { uri -> pickerStep?.let { vm.addFolder(uri, it) }; pickerStep = null }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { pending?.let { vm.rerun(it) }; pending = null }

    val words = OutcomeWords(
        compatible = stringResource(R.string.rec_report_compatible),
        partial = stringResource(R.string.rec_report_partial),
        notCompatible = stringResource(R.string.rec_report_not_compatible),
        sent = stringResource(R.string.rec_report_sent),
        failed = stringResource(R.string.rec_report_failed, "%s"),
        folderDenied = stringResource(R.string.rec_folder_denied),
    )
    LaunchedEffect(vm) { vm.outcome.collect { snackbar.showSnackbar(words.of(it)) } }

    RecordingCheckContent(
        ui,
        CheckActions(
            back = onBack,
            run = vm::runAll,
            setIncludeUpload = vm::setIncludeUpload,
            sendReport = vm::sendReport,
            fix = { r ->
                when (FixRouting.kind(r)) {
                    FixKind.PERMISSION -> { permStep = r.step; r.permission?.let { permission.launch(it) } }
                    FixKind.FOLDER_PICKER -> {
                        pickerStep = r.step
                        runCatching { picker.launch(runCatching { RecordingSetup(context).initialPickerUri() }.getOrNull()) }
                    }
                    FixKind.OPEN_SETUP -> onOpenSetup()
                    FixKind.SETTINGS_PAGE -> { pending = r.step; openSettingsFor(context, r.fix) }
                    FixKind.CONNECT -> { pending = r.step; onConnectCallSync() }
                    FixKind.RETRY -> vm.rerun(r.step)
                    FixKind.NONE -> Unit
                }
            },
        ),
    )
}

private class OutcomeWords(
    val compatible: String, val partial: String, val notCompatible: String, val sent: String, val failed: String, val folderDenied: String,
) {
    fun of(o: ReportOutcome): String = when (o) {
        is ReportOutcome.Sent -> {
            val head = when (o.verdict) {
                ReportVerdict.COMPATIBLE -> compatible
                ReportVerdict.PARTIAL -> partial
                ReportVerdict.NOT_COMPATIBLE -> notCompatible
                ReportVerdict.UNKNOWN -> sent
            }
            listOf(head).plus(o.reasons.take(1)).joinToString(" ")
        }
        is ReportOutcome.Failed -> failed.replace("%s", o.message)
        ReportOutcome.FolderDenied -> folderDenied
    }
}

/** Opens the settings page a fix points to. Each falls back to this app's info page. */
private fun openSettingsFor(context: Context, fix: FixAction) {
    val ok = when (fix) {
        FixAction.OPEN_NOTIFICATION_SETTINGS -> SelfCheck.openNotificationSettings(context)
        FixAction.OPEN_BATTERY_SETTINGS -> SelfCheck.openBatterySettings(context)
        FixAction.OPEN_AUTOSTART_SETTINGS -> SelfCheck.openAutostart(context, Brand.of(Build.MANUFACTURER, Build.BRAND))
        FixAction.OPEN_RECORDER_SETTINGS -> RecordingSetup(context).openRecorderSettings(context)
        else -> false
    }
    if (!ok) runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
}

/** The check screen from plain state (the screenshot tests draw it with fake results). */
@Composable
fun RecordingCheckContent(ui: CheckUi, actions: CheckActions) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(stringResource(R.string.rec_test), subtitle = stringResource(R.string.rec_test_subtitle), onBack = actions.back)
            if (!ui.allowed) {
                EmptyState(CrmIcons.ShieldCheck, stringResource(R.string.rec_admin_title), stringResource(R.string.rec_admin_line))
                return@Column
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (ui.started) SummaryCard(ui.summary)
                CrmCard(padding = PaddingValues(0.dp)) {
                    Column {
                        SwitchRow(
                            stringResource(R.string.rec_test_upload_switch), ui.includeUpload, actions.setIncludeUpload,
                            line = stringResource(R.string.rec_test_upload_line), enabled = !ui.running,
                        )
                    }
                }
                CrmCard(padding = PaddingValues(0.dp)) {
                    Column {
                        ui.rows.forEachIndexed { i, row ->
                            if (i > 0) Hairline(inset = 68.dp)
                            StepRow(row, actions)
                        }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val summary = ui.summary
                if (summary.finished) {
                    CrmButton(
                        stringResource(R.string.rec_send_report), actions.sendReport, Modifier.fillMaxWidth(), ButtonVariant.Secondary, ButtonSize.Lg,
                        icon = CrmIcons.Send, loading = ui.sending, enabled = !ui.sending,
                    )
                }
                BigButton(
                    stringResource(if (ui.started) R.string.rec_run_again else R.string.rec_run), actions.run,
                    loading = ui.running, enabled = !ui.running, icon = CrmIcons.RefreshCw,
                )
            }
        }
    }
}

@Composable
private fun SummaryCard(s: CheckSummary) {
    val c = Crm.colors
    val t = when {
        s.running -> Tone.Accent
        s.failed > 0 -> Tone.Danger
        s.warned > 0 -> Tone.Warn
        else -> Tone.Ok
    }
    CrmCard(tone = t) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(
                    when (t) { Tone.Ok -> CrmIcons.CircleCheck; Tone.Danger -> CrmIcons.CircleX; Tone.Warn -> CrmIcons.TriangleAlert; else -> CrmIcons.ListChecks },
                    t = t, size = ChipSize.Lg, solid = t == Tone.Ok,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            s.running -> stringResource(R.string.rec_test_running, s.done + 1, s.total)
                            s.allGood -> stringResource(R.string.rec_test_all_good)
                            s.failed > 0 -> stringResource(R.string.rec_test_problems, s.failed)
                            else -> stringResource(R.string.rec_test_warnings, s.warned)
                        },
                        style = CrmText.cardTitle, color = c.ink,
                    )
                    if (!s.running && s.failed > 0 && s.warned > 0) Text(stringResource(R.string.rec_test_warnings, s.warned), style = CrmText.hint, color = c.muted)
                }
            }
            ProgressBar(if (s.total == 0) 0f else s.done.toFloat() / s.total, t = t)
        }
    }
}

@Composable
private fun StepRow(row: CheckRow, actions: CheckActions) {
    val c = Crm.colors
    val r = row.result
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (row.running) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = c.brand)
            else IconChip(iconOf(r?.state), t = toneOf(r?.state), size = ChipSize.Md, solid = r?.state == CheckState.OK)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.step.title, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Pill(stateWord(row), toneOf(r?.state))
            }
            if (r != null && r.detail.isNotBlank()) Text(r.detail, style = CrmText.hint, color = if (r.state == CheckState.FAIL) c.dangerInk else c.body)
            if (r != null && r.fix != FixAction.NONE && !row.running && (r.state != CheckState.OK)) {
                CrmButton(
                    r.fixLabel ?: stringResource(R.string.rec_state_fail), { actions.fix(r) },
                    Modifier.padding(top = 4.dp),
                    if (r.state == CheckState.FAIL) ButtonVariant.Primary else ButtonVariant.Soft, ButtonSize.Sm,
                    haptic = r.state == CheckState.FAIL,
                )
            }
        }
    }
}

@Composable
private fun stateWord(row: CheckRow): String = stringResource(
    when {
        row.running -> R.string.rec_state_running
        else -> when (row.result?.state) {
            CheckState.OK -> R.string.rec_state_ok
            CheckState.FAIL -> R.string.rec_state_fail
            CheckState.WARN -> R.string.rec_state_warn
            CheckState.INFO -> R.string.rec_state_info
            CheckState.SKIPPED -> R.string.rec_state_skipped
            null -> R.string.rec_state_waiting
        }
    },
)

private fun toneOf(s: CheckState?): Tone = when (s) {
    CheckState.OK -> Tone.Ok
    CheckState.FAIL -> Tone.Danger
    CheckState.WARN -> Tone.Warn
    CheckState.INFO -> Tone.Accent
    CheckState.SKIPPED, null -> Tone.Slate
}

private fun iconOf(s: CheckState?) = when (s) {
    CheckState.OK -> CrmIcons.Check
    CheckState.FAIL -> CrmIcons.X
    CheckState.WARN -> CrmIcons.TriangleAlert
    CheckState.INFO -> CrmIcons.Info
    CheckState.SKIPPED -> CrmIcons.Circle
    null -> CrmIcons.CircleDot
}
