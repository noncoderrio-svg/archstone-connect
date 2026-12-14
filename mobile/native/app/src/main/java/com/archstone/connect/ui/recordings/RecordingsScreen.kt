package com.archstone.connect.ui.recordings

import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.archstone.callsync.Brand
import com.archstone.callsync.FolderCandidate
import com.archstone.callsync.FolderInfo
import com.archstone.callsync.KnownFolders
import com.archstone.callsync.RecorderGuide
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.theme.Crm

/** The actions of [CallRecordingsContent]; the screen fills them from [RecordingsViewModel]. */
data class RecordingsActions(
    val back: () -> Unit = {},
    val test: () -> Unit = {},
    val connect: () -> Unit = {},
    val findAgain: () -> Unit = {},
    val chooseFolder: () -> Unit = {},
    val useCandidate: (FolderCandidate) -> Unit = {},
    val removeFolder: (String) -> Unit = {},
    val resetToAutomatic: () -> Unit = {},
    val keepPicked: () -> Unit = {},
    val pickAnother: () -> Unit = {},
    val allowAudio: () -> Unit = {},
    val openRecorderSettings: () -> Unit = {},
    val openAutostart: () -> Unit = {},
)

/**
 * More → Call recordings (employees only). [onTest] opens "Test call recording"; [onConnectCallSync] pairs call sync
 * with the CRM (the shell's existing openCallSync flow).
 */
@Composable
fun CallRecordingsScreen(
    vm: RecordingsViewModel,
    onBack: () -> Unit,
    onTest: () -> Unit,
    onConnectCallSync: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val words = mapOf(
        RecMessage.FOLDER_DENIED to stringResource(R.string.rec_folder_denied),
        RecMessage.FOLDER_REMOVED to stringResource(R.string.rec_folder_removed),
        RecMessage.FOLDER_KEPT to stringResource(R.string.rec_folder_kept),
        RecMessage.COULD_NOT_OPEN to stringResource(R.string.rec_could_not_open),
    )
    LaunchedEffect(vm) { vm.messages.collect { m -> words[m]?.let { snackbar.showSnackbar(it) } } }
    // Back from the Phone app's settings, the folder picker or Settings: show what changed.
    var resumed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (resumed) vm.refresh() else resumed = true }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> vm.addFolder(uri) }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.findAgain() }
    val choose = { runCatching { picker.launch(vm.pickerStart()) } }

    CallRecordingsContent(
        ui,
        RecordingsActions(
            back = onBack,
            test = onTest,
            connect = onConnectCallSync,
            findAgain = vm::findAgain,
            chooseFolder = { choose() },
            useCandidate = vm::useCandidate,
            removeFolder = { vm.removeFolder(it) },
            resetToAutomatic = vm::resetToAutomatic,
            keepPicked = vm::keepPicked,
            pickAnother = { vm.dropPicked(); choose() },
            allowAudio = { audio.launch(RecordingPermissions.audioPermission(Build.VERSION.SDK_INT)) },
            openRecorderSettings = { vm.openRecorderSettings(context) },
            openAutostart = { vm.openAutostart(context) },
        ),
    )
}

/** The screen itself, from plain state (the screenshot tests draw it with fake data). */
@Composable
fun CallRecordingsContent(ui: RecordingsUi, actions: RecordingsActions) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(stringResource(R.string.rec_title), subtitle = stringResource(R.string.rec_subtitle), onBack = actions.back)
            when {
                !ui.allowed -> EmptyState(CrmIcons.ShieldCheck, stringResource(R.string.rec_admin_title), stringResource(R.string.rec_admin_line))
                ui.loading -> SkeletonCards(4)
                else -> {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ui.status?.let { StatusCard(it, actions) }
                        ui.folder?.let { FolderSection(it, ui, actions) }
                        ui.guide?.let { GuideCard(it, ui.hasAutostart, actions) }
                        Text(stringResource(R.string.rec_never_records), style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
                        Spacer(Modifier.height(4.dp))
                    }
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        BigButton(stringResource(R.string.rec_test), actions.test, icon = CrmIcons.ListChecks)
                    }
                }
            }
        }
    }
}

/** "10 minutes ago", in the phone's language; "Never" for no time. */
@Composable
internal fun agoText(ms: Long): String {
    if (ms <= 0) return stringResource(R.string.rec_never)
    val now = LocalClock.current.millis()
    return DateUtils.getRelativeTimeSpanString(ms, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

@Composable
private fun StatusCard(s: RecordingStatus, actions: RecordingsActions) {
    val c = Crm.colors
    val on = s.serverOn && s.connected
    CrmCard(tone = if (on) Tone.Ok else Tone.Warn) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(CrmIcons.PhoneCall, t = if (on) Tone.Ok else Tone.Warn, size = ChipSize.Lg, solid = on)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(when {
                            !s.serverOn -> R.string.rec_status_off
                            !s.connected -> R.string.rec_status_not_connected
                            else -> R.string.rec_status_on
                        }),
                        style = CrmText.cardTitle, color = c.ink,
                    )
                    Text(
                        when {
                            !s.serverOn -> s.offReason
                            !s.connected -> stringResource(R.string.rec_status_not_connected_line)
                            else -> s.notice.removePrefix("Call sync is on").trimStart(' ', '—', '-', ':', '.').replaceFirstChar { it.uppercase() }
                                .ifBlank { stringResource(R.string.rec_status_on_line) }
                        },
                        style = CrmText.hint, color = c.body,
                    )
                }
            }
            if (s.serverOn) {
                Pill(
                    if (s.recordingsOn) stringResource(R.string.rec_recordings_on) else stringResource(R.string.rec_recordings_off_admin),
                    if (s.recordingsOn) Tone.Ok else Tone.Warn,
                    icon = if (s.recordingsOn) CrmIcons.CloudUpload else CrmIcons.CloudOff,
                )
                if (!s.recordingsOn && s.recordingsReason.isNotBlank() && !s.recordingsReason.startsWith("Recording upload is off")) {
                    Text(s.recordingsReason, style = CrmText.hint, color = c.muted)
                }
            }
            Hairline()
            StatLine(stringResource(R.string.rec_device), s.deviceName)
            StatLine(stringResource(R.string.rec_last_sync), agoText(s.lastSyncMs))
            StatLine(stringResource(R.string.rec_last_upload), agoText(s.lastUploadMs))
            StatLine(stringResource(R.string.rec_uploaded_count), "${s.uploaded}" + if (s.waiting > 0) " · ${stringResource(R.string.rec_waiting_count)} ${s.waiting}" else "")
            if (s.serverOn && !s.connected) {
                CrmButton(stringResource(R.string.rec_connect), actions.connect, Modifier.fillMaxWidth(), ButtonVariant.Primary, icon = CrmIcons.LogIn, haptic = true)
            }
        }
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
        Text(value, style = CrmText.label, color = Crm.colors.ink)
    }
}

@Composable
private fun FolderSection(card: FolderCard, ui: RecordingsUi, actions: RecordingsActions) {
    val busy = ui.busy != RecBusy.NONE
    SectionCard(
        stringResource(R.string.rec_folder_title),
        icon = CrmIcons.FolderOpen,
        iconTone = when (card.kind) {
            FolderCardKind.AUTO, FolderCardKind.MANUAL -> if (card.warning == null) Tone.Ok else Tone.Warn
            FolderCardKind.CANDIDATES -> Tone.Accent
            FolderCardKind.NONE -> Tone.Warn
        },
        hint = stringResource(when (card.kind) {
            FolderCardKind.AUTO -> R.string.rec_folder_hint_auto
            FolderCardKind.MANUAL -> R.string.rec_folder_hint_manual
            else -> R.string.rec_folder_hint_none
        }),
        count = if (card.kind == FolderCardKind.MANUAL && card.folders.size > 1) card.folders.size else null,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ui.picked?.let { PickedResult(it, actions) }
            if (ui.busy == RecBusy.FINDING || ui.busy == RecBusy.RESETTING) InlineLoader(stringResource(R.string.rec_finding))
            else when (card.kind) {
                FolderCardKind.AUTO -> AutoFolder(card)
                FolderCardKind.MANUAL -> ManualFolders(card, actions)
                FolderCardKind.CANDIDATES -> Candidates(card.candidates, actions)
                FolderCardKind.NONE -> NoFolder(ui.guide)
            }
            card.warning?.let { Notice(it) }
            if (card.askAudio) InfoNote(stringResource(R.string.rec_allow_audio), CrmIcons.KeyRound, actionLabel = stringResource(R.string.rec_allow), onAction = actions.allowAudio)
            FolderButtons(card, busy, actions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolderButtons(card: FolderCard, busy: Boolean, actions: RecordingsActions) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (card.kind) {
            FolderCardKind.MANUAL -> {
                CrmButton(stringResource(R.string.rec_add_folder), actions.chooseFolder, variant = ButtonVariant.Soft, size = ButtonSize.Sm, icon = CrmIcons.Plus, enabled = !busy)
                var confirm by rememberSaveable { mutableStateOf(false) }
                CrmButton(stringResource(R.string.rec_reset_auto), { confirm = true }, size = ButtonSize.Sm, icon = CrmIcons.RotateCcw, enabled = !busy)
                if (confirm) ConfirmDialog(
                    stringResource(R.string.rec_reset_confirm_title), stringResource(R.string.rec_reset_confirm_text), stringResource(R.string.rec_reset_auto),
                    onConfirm = { confirm = false; actions.resetToAutomatic() }, onDismiss = { confirm = false },
                )
            }
            else -> {
                CrmButton(stringResource(R.string.rec_find_again), actions.findAgain, variant = ButtonVariant.Soft, size = ButtonSize.Sm, icon = CrmIcons.Search, enabled = !busy)
                CrmButton(stringResource(R.string.rec_choose_folder), actions.chooseFolder, size = ButtonSize.Sm, icon = CrmIcons.FolderOpen, enabled = !busy)
            }
        }
    }
}

/** "Found: Internal storage › Recordings › Call — 23 recordings, newest 10 min ago ✓ matches your calls". */
@Composable
private fun AutoFolder(card: FolderCard) {
    val label = card.folders.firstOrNull()?.label ?: card.autoInfo?.label.orEmpty()
    Text(stringResource(R.string.rec_found_prefix, label), style = CrmText.rowTitle, color = Crm.colors.ink)
    FolderFacts(card.autoInfo)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolderFacts(info: FolderInfo?) {
    if (info == null) { InlineLoader(); return }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!info.readable) { Pill(stringResource(R.string.rec_folder_unreadable), Tone.Danger, icon = CrmIcons.CircleAlert); return@FlowRow }
        Pill(stringResource(R.string.rec_folder_files, info.files), Tone.Slate, icon = CrmIcons.AudioLines)
        info.newestMs?.let { Pill(stringResource(R.string.rec_folder_newest, agoText(it)), Tone.Slate, icon = CrmIcons.Clock) }
        if (info.matchedCalls > 0) Pill(stringResource(R.string.rec_folder_matches, info.matchedCalls), Tone.Ok, icon = CrmIcons.CircleCheck)
        else Pill(stringResource(R.string.rec_folder_no_matches), Tone.Warn)
    }
}

@Composable
private fun ManualFolders(card: FolderCard, actions: RecordingsActions) {
    Text(stringResource(R.string.rec_manual_wins), style = CrmText.hint, color = Crm.colors.muted)
    card.folders.forEachIndexed { i, f ->
        if (i > 0) Hairline()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(f.label, style = CrmText.rowTitle, color = Crm.colors.ink)
                FolderFacts(f.uri?.let { card.manualInfo[it] })
            }
            f.uri?.let { uri -> GhostButton(stringResource(R.string.rec_remove_folder), { actions.removeFolder(uri) }, color = Crm.colors.dangerInk, icon = CrmIcons.X) }
        }
    }
}

@Composable
private fun Candidates(list: List<FolderCandidate>, actions: RecordingsActions) {
    Text(stringResource(R.string.rec_not_sure), style = CrmText.body, color = Crm.colors.body)
    list.forEachIndexed { i, c ->
        CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(0.dp), tone = if (i == 0) Tone.Accent else null) {
            ListRow(
                c.label,
                subtitle = stringResource(R.string.rec_candidate_line, c.files, c.callLikeFiles, c.matchedCalls) +
                    if (c.newestMs > 0) " · " + stringResource(R.string.rec_folder_newest, agoText(c.newestMs)) else "",
                icon = CrmIcons.FolderOpen,
                iconTone = if (c.matchedCalls > 0) Tone.Ok else Tone.Slate,
                trailing = { CrmButton(stringResource(R.string.rec_use_this), { actions.useCandidate(c) }, variant = if (i == 0) ButtonVariant.Primary else ButtonVariant.Secondary, size = ButtonSize.Sm) },
            )
        }
    }
}

@Composable
private fun NoFolder(guide: RecorderGuide?) {
    Text(stringResource(R.string.rec_not_found), style = CrmText.rowTitle, color = Crm.colors.ink)
    Text(guide?.privateNote ?: stringResource(R.string.rec_not_found_line), style = CrmText.hint, color = Crm.colors.body)
    guide?.usualFolder?.let { Text(it, style = CrmText.hint, color = Crm.colors.muted) }
}

/** After the folder picker: what the folder holds, and "Use this folder" / "Pick another". */
@Composable
private fun PickedResult(info: FolderInfo, actions: RecordingsActions) {
    CrmCard(tone = if (info.files > 0) Tone.Ok else Tone.Warn) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.rec_picked_title), style = CrmText.overline, color = Crm.colors.muted)
            Text(info.label, style = CrmText.cardTitle, color = Crm.colors.ink)
            FolderFacts(info)
            if (info.readable && info.files == 0) Text(stringResource(R.string.rec_picked_empty), style = CrmText.hint, color = Crm.colors.warnInk)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton(stringResource(R.string.rec_pick_another), actions.pickAnother, Modifier.weight(1f))
                CrmButton(stringResource(R.string.rec_use_folder), actions.keepPicked, Modifier.weight(1f), ButtonVariant.Primary, haptic = true)
            }
        }
    }
}

@Composable
private fun GuideCard(guide: RecorderGuide, hasAutostart: Boolean, actions: RecordingsActions) {
    var others by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        stringResource(R.string.rec_guide_title),
        icon = CrmIcons.Smartphone,
        hint = stringResource(R.string.rec_guide_hint, guide.brand.label),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GuideLines(guide)
            CrmButton(stringResource(R.string.rec_open_phone_settings), actions.openRecorderSettings, Modifier.fillMaxWidth(), ButtonVariant.Soft, icon = CrmIcons.Settings)
            if (hasAutostart) CrmButton(stringResource(R.string.rec_open_autostart), actions.openAutostart, Modifier.fillMaxWidth(), icon = CrmIcons.Power)
            GhostButton(stringResource(if (others) R.string.rec_hide_other_brands else R.string.rec_other_brands), { others = !others }, Modifier.fillMaxWidth())
            if (others) Brand.entries.filter { it != guide.brand }.forEach { b ->
                Hairline()
                Text(b.label, style = CrmText.rowTitle, color = Crm.colors.ink)
                GuideLines(KnownFolders.guide(b))
            }
        }
    }
}

@Composable
private fun GuideLines(g: RecorderGuide) {
    val c = Crm.colors
    Text(stringResource(R.string.rec_guide_how), style = CrmText.label, color = c.muted)
    Text(g.howToRecord, style = CrmText.body, color = c.ink)
    Text(stringResource(R.string.rec_guide_where), style = CrmText.label, color = c.muted)
    Text(g.usualFolder, style = CrmText.body, color = c.body)
    g.privateNote?.let { Notice(it) }
}

/** Pick a folder in the system picker from anywhere (the check screen's "Choose folder" fix). */
@Composable
internal fun rememberFolderPicker(onPicked: (Uri?) -> Unit) = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), onPicked)

