package com.archstone.connect.ui.recordings

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.callsync.Brand
import com.archstone.callsync.FolderCandidate
import com.archstone.callsync.FolderInfo
import com.archstone.callsync.QueueDb
import com.archstone.callsync.RecorderGuide
import com.archstone.callsync.RecordingSetup
import com.archstone.callsync.SelfCheck
import com.archstone.callsync.Store
import com.archstone.connect.data.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Call recordings screen is doing right now. */
enum class RecBusy { NONE, FINDING, ADDING, RESETTING }

/** One-off lines for a toast, mapped to strings by the screen. */
enum class RecMessage { FOLDER_DENIED, FOLDER_REMOVED, FOLDER_KEPT, COULD_NOT_OPEN }

data class RecordingsUi(
    val loading: Boolean = true,
    /** False for admins (server flag or role): the screen shows "Not for admins" and nothing else. */
    val allowed: Boolean = true,
    val status: RecordingStatus? = null,
    val brand: Brand = Brand.OTHER,
    val guide: RecorderGuide? = null,
    val folder: FolderCard? = null,
    val busy: RecBusy = RecBusy.NONE,
    /** The folder just picked in the system folder picker, shown with its file count and match test. */
    val picked: FolderInfo? = null,
    /** This maker has an Autostart page the app can open. */
    val hasAutostart: Boolean = false,
)

/**
 * The Call recordings screen (phase-2 contract A.1 + A2) over the call-sync engine (com.archstone.callsync.RecordingSetup).
 * Reads and searches the phone off the main thread. Never records, never asks for "All files access".
 */
class RecordingsViewModel(
    context: Context,
    private val role: String?,
    private var flag: CallSyncFlag?,
    private val client: ApiClient? = null,
) : ViewModel() {
    private val app = context.applicationContext
    private val setup by lazy { RecordingSetup(app) }

    private val _ui = MutableStateFlow(RecordingsUi(allowed = RecordingsGate.visible(role, flag)))
    val ui: StateFlow<RecordingsUi> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<RecMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<RecMessage> = _messages

    init { refresh(firstOpen = true) }

    fun refresh(firstOpen: Boolean = false) {
        viewModelScope.launch {
            if (flag == null && client != null) flag = RecordingsGate.load(client)
            val allowed = RecordingsGate.visible(role, flag)
            if (!allowed) { _ui.update { it.copy(loading = false, allowed = false) }; return@launch }
            // First the cheap part (what the phone remembers), then the slow part (reading the folders).
            val quick = withContext(Dispatchers.IO) { readQuick() }
            _ui.update { quick.copy(busy = it.busy, picked = it.picked) }
            val setupNow = withContext(Dispatchers.IO) { setup.status() }
            // First setup: search once by itself when nothing was ever searched and no folder is set.
            if (firstOpen && setupNow.mode == "none" && setupNow.lastDetection == null && setupNow.canReadAudio) {
                find()
                return@launch
            }
            readFolders()
        }
    }

    private fun readQuick(): RecordingsUi {
        val store = Store(app)
        val queue = QueueDb.get(app)
        val f = flag
        val policyOn = store.policy.recordingsEnabled
        val status = RecordingStatus(
            connected = store.signedIn && store.token != null,
            serverOn = f?.applies ?: true,
            offReason = f?.reason.orEmpty(),
            recordingsOn = RecordingsGate.recordingsOn(f, policyOn),
            recordingsReason = f?.recordingsReason?.ifBlank { null } ?: if (!policyOn) "Recording upload is off (admin)." else "",
            notice = f?.notice?.ifBlank { null } ?: store.notice,
            deviceName = store.deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".trim() },
            lastSyncMs = store.lastGoodSyncAt.takeIf { it > 0 } ?: store.lastSyncAt,
            lastUploadMs = store.lastRecordingSyncMs,
            uploaded = queue.doneCount(),
            waiting = queue.pendingCount(),
        )
        val s = setup.status()
        return RecordingsUi(
            loading = false,
            allowed = true,
            status = status,
            brand = setup.brand,
            guide = s.guide,
            folder = FolderCard.of(s, null),
            hasAutostart = SelfCheck.autostartIntents(setup.brand).isNotEmpty(),
        )
    }

    /** What each folder in use holds (file count, newest file, calls matched). Slow: reads the folders. */
    private suspend fun readFolders() {
        val card = withContext(Dispatchers.IO) {
            val s = setup.status()
            val auto = if (s.mode == "auto") runCatching { setup.autoFolderInfo() }.getOrNull() else null
            val manual = if (s.mode == "manual") s.folders.mapNotNull { f -> f.uri?.let { uri -> runCatching { uri to setup.folderInfo(uri) }.getOrNull() } }.toMap()
            else emptyMap()
            FolderCard.of(s, auto, manual)
        }
        _ui.update { it.copy(folder = card) }
    }

    /** The folder card from what the phone remembers (fast), before the folders are read again. */
    private suspend fun reloadCard() {
        val card = withContext(Dispatchers.IO) { FolderCard.of(setup.status(), null) }
        _ui.update { it.copy(folder = card) }
    }

    private suspend fun busy(kind: RecBusy, block: suspend () -> Unit) {
        _ui.update { it.copy(busy = kind) }
        try { block() } finally { _ui.update { it.copy(busy = RecBusy.NONE) } }
    }

    /** "Find again": searches the audio library (and the makers' folders on Android 9 and older) for the last 30 days. */
    fun findAgain() { viewModelScope.launch { find() } }

    private suspend fun find() = busy(RecBusy.FINDING) {
        withContext(Dispatchers.IO) { runCatching { setup.detect(true) } }
        reloadCard()
        readFolders()
    }

    fun useCandidate(c: FolderCandidate) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { setup.useCandidate(c) }
            reloadCard()
            readFolders()
        }
    }

    /** Where the system folder picker opens: the folder in use, else this maker's usual folder. */
    fun pickerStart(): Uri? = runCatching { setup.initialPickerUri() }.getOrNull()

    /** The employee picked a folder: keep its read permission, add it, and show what it holds. */
    fun addFolder(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            busy(RecBusy.ADDING) {
                val info = withContext(Dispatchers.IO) { setup.addManualFolder(uri) }
                if (info == null) _messages.tryEmit(RecMessage.FOLDER_DENIED) else _ui.update { it.copy(picked = info) }
                reloadCard()
                readFolders()
            }
        }
    }

    /** "Use this folder": it is already in use; close the result. */
    fun keepPicked() {
        _ui.update { it.copy(picked = null) }
        _messages.tryEmit(RecMessage.FOLDER_KEPT)
    }

    /** "Pick another": forget the folder just picked. The screen opens the picker again. */
    fun dropPicked() {
        val uri = _ui.value.picked?.uri
        _ui.update { it.copy(picked = null) }
        if (uri != null) removeFolder(uri, quiet = true)
    }

    fun removeFolder(uri: String, quiet: Boolean = false) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { setup.removeManualFolder(uri) }
            if (!quiet) _messages.tryEmit(RecMessage.FOLDER_REMOVED)
            reloadCard()
            readFolders()
        }
    }

    /** "Reset to automatic": forgets the chosen folders and searches again. */
    fun resetToAutomatic() {
        viewModelScope.launch {
            busy(RecBusy.RESETTING) {
                withContext(Dispatchers.IO) { runCatching { setup.resetToAutomatic() } }
                reloadCard()
                readFolders()
            }
        }
    }

    fun openRecorderSettings(from: Context) {
        if (!setup.openRecorderSettings(from)) _messages.tryEmit(RecMessage.COULD_NOT_OPEN)
    }

    fun openAutostart(from: Context) {
        if (!SelfCheck.openAutostart(from, setup.brand)) _messages.tryEmit(RecMessage.COULD_NOT_OPEN)
    }
}
