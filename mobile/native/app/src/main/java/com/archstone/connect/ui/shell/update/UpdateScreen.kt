package com.archstone.connect.ui.shell.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.UpdateCheck
import com.archstone.connect.data.AppInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** The update screen's state, one at a time. */
sealed interface UpdateState {
    data object Checking : UpdateState
    data class UpToDate(val installed: String) : UpdateState
    data class Available(val version: String, val size: Long, val notes: String?) : UpdateState
    data class Downloading(val version: String, val progress: Progress) : UpdateState
    data class Ready(val version: String, val file: File, val needsPermission: Boolean) : UpdateState
    data class Installing(val version: String) : UpdateState
    data class Failed(val message: String, val version: String?) : UpdateState
}

/** The version check + download + install, testable without Android's installer ([updater] is swapped in tests). */
class UpdateViewModel(
    private val installed: String,
    private val appInfo: suspend () -> AppInfo,
    private val updater: Updater,
) : ViewModel() {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Checking)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null

    init { check() }

    fun check() {
        job?.cancel()
        _state.value = UpdateState.Checking
        job = viewModelScope.launch {
            call { appInfo() }
                .onSuccess { info ->
                    val a = info.android
                    _state.value = if (a != null && UpdateCheck.isNewer(a.version, installed)) UpdateState.Available(a.version, a.size, a.notes)
                    else UpdateState.UpToDate(installed)
                }
                .onFailure { e -> _state.value = UpdateState.Failed(e.message ?: "Couldn't check for updates.", null) }
        }
    }

    fun download() {
        val v = (state.value as? UpdateState.Available)?.version ?: (state.value as? UpdateState.Failed)?.version ?: return
        job?.cancel()
        _state.value = UpdateState.Downloading(v, Progress(0, 0))
        job = viewModelScope.launch {
            runCatching { updater.download(v) { p -> _state.value = UpdateState.Downloading(v, p) } }
                .onSuccess { f -> _state.value = UpdateState.Ready(v, f, !updater.canInstall()); install() }
                .onFailure { e -> if (e !is kotlinx.coroutines.CancellationException) _state.value = UpdateState.Failed(e.message ?: "Download failed. Try again.", v) }
        }
    }

    fun cancel() { job?.cancel(); check() }

    /** Back from "Install unknown apps": try again if it was switched on. */
    fun recheckPermission() {
        val s = state.value as? UpdateState.Ready ?: return
        if (s.needsPermission && updater.canInstall()) { _state.value = s.copy(needsPermission = false); install() }
    }

    fun install() {
        val s = state.value as? UpdateState.Ready ?: return
        if (s.needsPermission) return
        _state.value = UpdateState.Installing(s.version)
        viewModelScope.launch {
            when (val r = updater.install(s.file)) {
                InstallResult.Done -> _state.value = s // Android's confirmation is on screen; stay ready to try again.
                InstallResult.NeedsPermission -> _state.value = s.copy(needsPermission = true)
                is InstallResult.Failed -> _state.value = UpdateState.Failed(r.message, s.version)
            }
        }
    }

    fun allowInstallsIntent() = updater.allowInstallsIntent()
}

@Composable
fun UpdateScreen(vm: UpdateViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.recheckPermission() }

    Column(Modifier.fillMaxSize()) {
        CrmTopBar(stringResource(R.string.flow_update_title), onBack = onBack)
        PageBackground(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                UpdateCard(state)
                when (val s = state) {
                    UpdateState.Checking -> Unit
                    is UpdateState.UpToDate -> CrmButton(stringResource(R.string.flow_update_check_again), vm::check, Modifier.fillMaxWidth(), ButtonVariant.Secondary, ButtonSize.Lg, icon = Icons.Outlined.Refresh)
                    is UpdateState.Available -> BigButton(
                        stringResource(R.string.flow_update_download, AppUpdater.sizeText(s.size)).trim(), vm::download, icon = Icons.Outlined.Download,
                    )
                    is UpdateState.Downloading -> CrmButton(stringResource(R.string.flow_cancel), vm::cancel, Modifier.fillMaxWidth(), ButtonVariant.Secondary, ButtonSize.Lg)
                    is UpdateState.Ready -> if (s.needsPermission) {
                        InfoNote(stringResource(R.string.flow_update_allow_line), Icons.Outlined.InstallMobile)
                        BigButton(stringResource(R.string.flow_update_allow), { runCatching { context.startActivity(vm.allowInstallsIntent()) } })
                    } else BigButton(stringResource(R.string.flow_update_install), vm::install, icon = Icons.Outlined.InstallMobile)
                    is UpdateState.Installing -> BigButton(stringResource(R.string.flow_update_install), {}, loading = true)
                    is UpdateState.Failed -> {
                        ErrorNote(s.message)
                        BigButton(stringResource(R.string.flow_try_again), { if (s.version != null) vm.download() else vm.check() })
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateCard(state: UpdateState) {
    val c = Crm.colors
    CrmCard(tone = if (state is UpdateState.UpToDate) Tone.Ok else Tone.Brand) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            IconChip(if (state is UpdateState.UpToDate) Icons.Outlined.CheckCircle else Icons.Outlined.SystemUpdate,
                t = if (state is UpdateState.UpToDate) Tone.Ok else Tone.Brand, size = ChipSize.Lg, solid = true)
            val (title, line) = when (state) {
                UpdateState.Checking -> stringResource(R.string.flow_update_checking) to null
                is UpdateState.UpToDate -> stringResource(R.string.flow_update_latest) to stringResource(R.string.flow_update_installed, state.installed)
                is UpdateState.Available -> stringResource(R.string.flow_update_new, state.version) to (state.notes ?: stringResource(R.string.flow_update_new_line))
                is UpdateState.Downloading -> stringResource(R.string.flow_update_downloading, state.version) to
                    (state.progress.fraction?.let { "${(it * 100).toInt()}%" } ?: AppUpdater.sizeText(state.progress.done))
                is UpdateState.Ready -> stringResource(R.string.flow_update_ready, state.version) to stringResource(R.string.flow_update_ready_line)
                is UpdateState.Installing -> stringResource(R.string.flow_update_ready, state.version) to stringResource(R.string.flow_update_ready_line)
                is UpdateState.Failed -> stringResource(R.string.flow_update_failed) to null
            }
            Text(title, style = CrmText.pageTitle, color = c.ink)
            if (line != null) Text(line, style = CrmText.body, color = c.body)
            if (state is UpdateState.Downloading) ProgressBar(state.progress.fraction ?: 0f, Modifier.fillMaxWidth())
        }
    }
}
