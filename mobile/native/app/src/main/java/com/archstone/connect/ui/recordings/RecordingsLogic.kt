package com.archstone.connect.ui.recordings

import com.archstone.callsync.CheckResult
import com.archstone.callsync.CheckState
import com.archstone.callsync.CheckStep
import com.archstone.callsync.Detection
import com.archstone.callsync.FixAction
import com.archstone.callsync.FolderCandidate
import com.archstone.callsync.FolderHealth
import com.archstone.callsync.FolderInfo
import com.archstone.callsync.FolderInUse
import com.archstone.callsync.FolderState
import com.archstone.callsync.SetupStatus

// Plain decisions behind the two screens, kept out of Compose so they are checked on the laptop (RecordingsLogicTest).

/** What the call-sync status card says, read from this phone's call sync and the server flag. */
data class RecordingStatus(
    /** Call sync is paired with the CRM on this phone. */
    val connected: Boolean,
    /** The server's rule: call sync applies to this person (false for admins, or Calls switched off). */
    val serverOn: Boolean,
    val offReason: String,
    val recordingsOn: Boolean,
    val recordingsReason: String,
    /** The monitoring notice the employee is shown (server monitoringNotice). */
    val notice: String,
    val deviceName: String,
    val lastSyncMs: Long,
    val lastUploadMs: Long,
    val uploaded: Int,
    val waiting: Int,
)

/** Which body the folder card shows. */
enum class FolderCardKind {
    /** Folders the employee chose (one or more): each can be removed; "Reset to automatic". */
    MANUAL,
    /** The folder the search found and kept. */
    AUTO,
    /** The search found folders but none clearly wins: offer the top three. */
    CANDIDATES,
    /** Nothing found: the brand's usual folder, Find again, Choose folder. */
    NONE;

    companion object {
        fun of(mode: String, detection: Detection?): FolderCardKind = when {
            mode == "manual" -> MANUAL
            mode == "auto" -> AUTO
            detection != null && detection.found -> CANDIDATES
            else -> NONE
        }
    }
}

/** Everything the folder card needs. */
data class FolderCard(
    val kind: FolderCardKind,
    val folders: List<FolderInUse>,
    /** What the found folder holds (AUTO only); null while it is being read. */
    val autoInfo: FolderInfo?,
    /** What each chosen folder holds (MANUAL), by its picker address. */
    val manualInfo: Map<String, FolderInfo>,
    val candidates: List<FolderCandidate>,
    val health: FolderHealth,
    val canReadAudio: Boolean,
) {
    /** A warning line under the folder, or null when the folder is fine (or not set: the card already says so). */
    val warning: String? get() = when (health.state) {
        FolderState.STALE, FolderState.MISSING -> health.message
        else -> null
    }

    /** The audio permission is only needed to search; chosen folders are read through the picker's own permission. */
    val askAudio: Boolean get() = !canReadAudio && kind != FolderCardKind.MANUAL

    companion object {
        fun of(setup: SetupStatus, autoInfo: FolderInfo?, manualInfo: Map<String, FolderInfo> = emptyMap()): FolderCard {
            val kind = FolderCardKind.of(setup.mode, setup.lastDetection)
            return FolderCard(
                kind, setup.folders, autoInfo, manualInfo,
                if (kind == FolderCardKind.CANDIDATES) setup.lastDetection?.candidates.orEmpty().take(3) else emptyList(),
                setup.health, setup.canReadAudio,
            )
        }
    }
}

/** One row of "Test call recording". result is null while the step waits or runs. */
data class CheckRow(val step: CheckStep, val running: Boolean = false, val result: CheckResult? = null)

/** The headline of "Test call recording". */
data class CheckSummary(val done: Int, val total: Int, val failed: Int, val warned: Int, val running: Boolean) {
    val allGood get() = !running && done == total && failed == 0 && warned == 0
    val finished get() = !running && done == total && total > 0

    companion object {
        fun of(rows: List<CheckRow>): CheckSummary {
            val results = rows.mapNotNull { it.result }
            return CheckSummary(
                done = results.size,
                total = rows.size,
                failed = results.count { it.state == CheckState.FAIL },
                warned = results.count { it.state == CheckState.WARN },
                running = rows.any { it.running } || (results.size in 1 until rows.size),
            )
        }
    }
}

/** What a fix button does on this screen. Settings pages bring the employee back here, then the step runs again. */
enum class FixKind { PERMISSION, FOLDER_PICKER, OPEN_SETUP, SETTINGS_PAGE, CONNECT, RETRY, NONE }

object FixRouting {
    fun kind(r: CheckResult): FixKind = when (r.fix) {
        FixAction.NONE -> FixKind.NONE
        FixAction.REQUEST_PERMISSION -> if (r.permission != null) FixKind.PERMISSION else FixKind.SETTINGS_PAGE
        FixAction.CHOOSE_FOLDER -> FixKind.FOLDER_PICKER
        FixAction.FIND_FOLDER_AGAIN -> FixKind.OPEN_SETUP
        FixAction.OPEN_NOTIFICATION_SETTINGS, FixAction.OPEN_BATTERY_SETTINGS, FixAction.OPEN_AUTOSTART_SETTINGS,
        FixAction.OPEN_RECORDER_SETTINGS, FixAction.OPEN_APP_SETTINGS -> FixKind.SETTINGS_PAGE
        FixAction.SIGN_IN -> FixKind.CONNECT
        FixAction.RETRY -> FixKind.RETRY
    }

    /**
     * The steps to run again after a fix: the step itself and every later step that builds on it (the latest call,
     * its match and the test upload depend on the folder and the permissions).
     */
    fun rerunFrom(step: CheckStep, steps: List<CheckStep>): List<CheckStep> {
        val after = DEPENDS[step].orEmpty()
        return steps.filter { it == step || it in after }
    }

    /** Which later steps use what a step found or allowed. */
    private val DEPENDS: Map<CheckStep, Set<CheckStep>> = mapOf(
        CheckStep.CALL_LOG to setOf(CheckStep.LATEST_CALL, CheckStep.MATCH, CheckStep.TEST_UPLOAD),
        CheckStep.AUDIO_OR_FOLDER to setOf(CheckStep.FOLDER, CheckStep.LATEST_CALL, CheckStep.MATCH, CheckStep.TEST_UPLOAD),
        CheckStep.SERVER to setOf(CheckStep.ALLOWED, CheckStep.TEST_UPLOAD),
        CheckStep.FOLDER to setOf(CheckStep.LATEST_CALL, CheckStep.MATCH, CheckStep.TEST_UPLOAD),
        CheckStep.LATEST_CALL to setOf(CheckStep.MATCH, CheckStep.TEST_UPLOAD),
        CheckStep.MATCH to setOf(CheckStep.TEST_UPLOAD),
    )
}

/** The CRM's verdict on a device report ("compatible", "partial", "not_compatible"), from the /compat answer. */
enum class ReportVerdict { COMPATIBLE, PARTIAL, NOT_COMPATIBLE, UNKNOWN;

    companion object {
        fun of(text: String?): ReportVerdict = when (text?.trim()?.lowercase()) {
            "compatible" -> COMPATIBLE
            "partial" -> PARTIAL
            "not_compatible", "incompatible" -> NOT_COMPATIBLE
            else -> UNKNOWN
        }
    }
}
