package com.archstone.connect.ui.alerts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.alerts.AlertChannels
import com.archstone.connect.alerts.AlertInfo
import com.archstone.connect.alerts.AlertKind
import com.archstone.connect.alerts.AlertNotifier
import com.archstone.connect.alerts.AlertPermKey
import com.archstone.connect.alerts.AlertPermStatus
import com.archstone.connect.alerts.AlertPermissionChecker
import com.archstone.connect.alerts.AlertPreview
import com.archstone.connect.alerts.AlertSettings
import com.archstone.connect.alerts.AlertSettingsStore
import com.archstone.connect.alerts.AlertSounds
import com.archstone.connect.alerts.AlertsApi
import com.archstone.connect.alerts.FollowUpAlarms
import com.archstone.connect.alerts.SoundConfig
import com.archstone.connect.alerts.SoundsMineBody
import com.archstone.connect.alerts.statuses
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.call
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

/** Which of the two strong alerts a sound is for, with the CRM sound type it saves to (shared/sounds.ts). */
enum class SoundFor(val crmType: String, val label: String) { Lead("new_lead", "New lead"), FollowUp("reminder", "Follow-up") }

data class AlertsUi(
    val settings: AlertSettings = AlertSettings(),
    val perms: List<AlertPermStatus> = emptyList(),
    val sounds: SoundConfig? = null,
    val soundsLoading: Boolean = true,
    val soundsError: String? = null,
    val message: String? = null,
) {
    /** The admin locked the sounds (Settings → Sounds, "staff can change" off). */
    val soundsLocked get() = sounds?.company?.staffCanChange == false
    val ready get() = perms.count { it.ok || it.item.optional }
}

class AlertsSettingsViewModel(private val context: Context, private val api: AlertsApi?) : ViewModel() {
    private val store = AlertSettingsStore(context)
    private val checker = AlertPermissionChecker(context)
    private val _ui = MutableStateFlow(AlertsUi(settings = store.load()))
    val ui: StateFlow<AlertsUi> = _ui.asStateFlow()

    init {
        refreshPermissions()
        loadSounds()
    }

    fun refreshPermissions() = _ui.update { it.copy(perms = checker.statuses()) }

    private fun loadSounds() {
        val a = api ?: run { _ui.update { it.copy(soundsLoading = false) }; return }
        viewModelScope.launch {
            call { a.sounds() }
                .onSuccess { cfg ->
                    // The CRM is where the choice lives (same as the web's My Account → Notification sounds).
                    change { s ->
                        s.copy(
                            leadSound = AlertSounds.fromChoice(cfg.leadChoice, AlertSounds.DEFAULT_LEAD),
                            followUpSound = AlertSounds.fromChoice(cfg.followUpChoice, AlertSounds.DEFAULT_FOLLOW_UP),
                        )
                    }
                    _ui.update { it.copy(sounds = cfg, soundsLoading = false, soundsError = null) }
                }
                .onFailure { e -> _ui.update { it.copy(soundsLoading = false, soundsError = e.message) } }
        }
    }

    /** Saves a change on this phone, makes the matching channels and sets the reminder alarms again. */
    fun change(f: (AlertSettings) -> AlertSettings) {
        val next = f(_ui.value.settings)
        if (next == _ui.value.settings) return
        store.save(next)
        _ui.update { it.copy(settings = next) }
        runCatching { AlertChannels.ensure(context, next) }
        runCatching { FollowUpAlarms.reschedule(context) }
    }

    fun pickSound(target: SoundFor, key: String) {
        val before = _ui.value.settings
        change { if (target == SoundFor.Lead) it.copy(leadSound = key) else it.copy(followUpSound = key) }
        val a = api ?: return
        val cfg = _ui.value.sounds ?: return
        if (cfg.company.staffCanChange.not()) return
        viewModelScope.launch {
            // PUT /api/sounds/mine replaces the whole map, so send the person's other choices with it.
            call { a.saveMine(SoundsMineBody(cfg.mine.choices + (target.crmType to "builtin:$key"))) }
                .onSuccess { saved -> _ui.update { it.copy(sounds = saved, message = "${target.label} sound saved.") } }
                .onFailure { e ->
                    change { before }
                    _ui.update { it.copy(message = e.message ?: "Couldn't save the sound.") }
                }
        }
    }

    fun preview(key: String) = AlertPreview.play(context, key)

    fun stopPreview() = AlertPreview.stop()

    fun raiseAlarmVolume() {
        val ok = checker.raiseAlarmVolume()
        refreshPermissions()
        _ui.update { it.copy(message = if (ok) "Alarm volume raised." else "Couldn't change the alarm volume. Use the phone's volume buttons.") }
    }

    fun autostartDone() {
        store.autostartConfirmed = true
        refreshPermissions()
    }

    fun intentFor(key: AlertPermKey) = checker.settingsIntent(key)
    fun fallbackIntent() = checker.fallbackIntent()

    fun testLead() = AlertNotifier.show(
        context,
        AlertInfo(AlertKind.NewLead, title = "New lead", leadName = "Test lead", source = "Meta Ads", project = "Sample project", test = true),
    )

    fun testFollowUp() = AlertNotifier.show(
        context,
        AlertInfo(
            AlertKind.FollowUp, title = "Follow-up due", leadName = "Test lead", taskType = "call", project = "Sample project",
            dueAt = CrmTime.toDb(Instant.now()), test = true,
        ),
    )

    fun messageShown() = _ui.update { it.copy(message = null) }

    override fun onCleared() = AlertPreview.stop()
}
