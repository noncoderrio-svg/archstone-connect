package com.archstone.connect.ui.alerts

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.alerts.AlertPermKey
import com.archstone.connect.alerts.AlertPermStatus
import com.archstone.connect.alerts.AlertSettings
import com.archstone.connect.alerts.AlertSounds
import com.archstone.connect.alerts.AlertsApi
import com.archstone.connect.alerts.Loudness
import com.archstone.connect.alerts.QuietHours
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm

/** What the Alerts screen can do (kept apart from the view model so screenshots can show any state). */
data class AlertsActions(
    val change: ((AlertSettings) -> AlertSettings) -> Unit = {},
    val fix: (AlertPermKey) -> Unit = {},
    val autostartDone: () -> Unit = {},
    val pickSound: (SoundFor, String) -> Unit = { _, _ -> },
    val preview: (String) -> Unit = {},
    val stopPreview: () -> Unit = {},
    val testLead: () -> Unit = {},
    val testFollowUp: () -> Unit = {},
)

/** The Alerts screen wired to the app: call from the nav graph as `AlertsSettingsRoute(graph, onBack)`. */
@Composable
fun AlertsSettingsRoute(graph: AppGraph, onBack: () -> Unit) {
    val context = LocalContext.current
    val vm: AlertsSettingsViewModel = viewModel { AlertsSettingsViewModel(context.applicationContext, AlertsApi.create(graph.client)) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshPermissions() }
    LaunchedEffect(ui.message) { ui.message?.let { snackbar.showSnackbar(it); vm.messageShown() } }
    AlertsSettingsScreen(
        ui = ui,
        onBack = onBack,
        actions = AlertsActions(
            change = vm::change,
            fix = { key ->
                if (key == AlertPermKey.AlarmVolume) vm.raiseAlarmVolume()
                else {
                    val opened = vm.intentFor(key)?.let { i -> runCatching { context.startActivity(i) }.isSuccess } ?: false
                    if (!opened) try { context.startActivity(vm.fallbackIntent()) } catch (_: ActivityNotFoundException) {}
                }
            },
            autostartDone = vm::autostartDone,
            pickSound = vm::pickSound,
            preview = vm::preview,
            stopPreview = vm::stopPreview,
            testLead = vm::testLead,
            testFollowUp = vm::testFollowUp,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsSettingsScreen(ui: AlertsUi, onBack: () -> Unit, actions: AlertsActions = AlertsActions()) {
    val s = ui.settings
    var picking by remember { mutableStateOf<SoundFor?>(null) }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Alerts", subtitle = "New leads and follow-up reminders", onBack = onBack)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 16.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ReadinessCard(ui.perms, actions)

                SectionCard("How it rings", icon = CrmIcons.BellRing) {
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Segmented(
                            listOf(SegmentOption(Loudness.Normal, "Normal"), SegmentOption(Loudness.Strong, "Strong")),
                            s.loudness, { l -> actions.change { it.copy(loudness = l) } },
                        )
                        Text(
                            if (s.loudness == Loudness.Strong) "Rings again and again until you tap it, for up to 60 seconds."
                            else "Rings once, then waits in your notifications.",
                            style = CrmText.hint, color = Crm.colors.muted,
                        )
                    }
                    SwitchRow("Ring full screen", s.fullScreen, { v -> actions.change { it.copy(fullScreen = v) } },
                        line = "Like an incoming call, also on the lock screen.")
                    SwitchRow("Vibrate", s.vibrate, { v -> actions.change { it.copy(vibrate = v) } }, line = "Strong buzzes with the sound.")
                }

                SectionCard("Sounds", icon = CrmIcons.Volume2, hint = "Rings at your alarm volume") {
                    if (ui.soundsLocked) Notice("Your administrator has set the alert sounds.", Modifier.padding(horizontal = 16.dp))
                    ListRow(
                        "New lead", subtitle = AlertSounds.BUILTIN[s.leadSound], icon = CrmIcons.UserPlus, chevron = !ui.soundsLocked,
                        onClick = if (ui.soundsLocked) null else ({ picking = SoundFor.Lead }),
                        trailing = { IconAction(CrmIcons.Play, "Play", { actions.preview(s.leadSound) }) },
                    )
                    Hairline(inset = 16.dp)
                    ListRow(
                        "Follow-up", subtitle = AlertSounds.BUILTIN[s.followUpSound], icon = CrmIcons.AlarmClock, iconTone = Tone.Accent,
                        chevron = !ui.soundsLocked, onClick = if (ui.soundsLocked) null else ({ picking = SoundFor.FollowUp }),
                        trailing = { IconAction(CrmIcons.Play, "Play", { actions.preview(s.followUpSound) }) },
                    )
                    if (ui.soundsError != null) Text(
                        "Couldn't load the CRM's sounds. ${ui.soundsError}", style = CrmText.hint, color = Crm.colors.muted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                SectionCard("Follow-up reminders", icon = CrmIcons.CalendarClock, iconTone = Tone.Accent) {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Remind me before it is due", style = CrmText.body, color = Crm.colors.ink)
                        Segmented(
                            AlertSettings.BEFORE_CHOICES.map { SegmentOption(it, if (it == 0) "Off" else "$it min") },
                            s.minutesBefore, { m -> actions.change { it.copy(minutesBefore = m) } },
                        )
                    }
                    SwitchRow("Ring at the due time", s.atDueTime, { v -> actions.change { it.copy(atDueTime = v) } },
                        line = "A full alarm when the follow-up is due.")
                }

                SectionCard("Quiet hours", icon = CrmIcons.Moon, iconTone = Tone.Violet) {
                    SwitchRow(
                        "Quiet hours", s.quietEnabled, { v -> actions.change { it.copy(quietEnabled = v) } },
                        line = "From ${QuietHours.label(s.quietStart)} to ${QuietHours.label(s.quietEnd)} alerts arrive without sound.",
                    )
                    if (s.quietEnabled) {
                        Text("Starts", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 16.dp))
                        ChipRow(Modifier.padding(vertical = 6.dp)) {
                            listOf(20, 21, 22, 23).forEach { h ->
                                CrmChip(QuietHours.label(h * 60), s.quietStart == h * 60, { actions.change { it.copy(quietStart = h * 60) } })
                            }
                        }
                        Text("Ends", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 16.dp))
                        ChipRow(Modifier.padding(vertical = 6.dp)) {
                            listOf(6, 7, 8, 9).forEach { h ->
                                CrmChip(QuietHours.label(h * 60), s.quietEnd == h * 60, { actions.change { it.copy(quietEnd = h * 60) } })
                            }
                        }
                    }
                    SwitchRow("Hot leads still ring", s.hotRingsInQuiet, { v -> actions.change { it.copy(hotRingsInQuiet = v) } },
                        line = "During quiet hours, ring anyway for leads marked hot.", enabled = s.quietEnabled)
                }

                SectionCard("Lock screen", icon = CrmIcons.Lock, iconTone = Tone.Slate) {
                    SwitchRow(
                        "Show the customer's name", s.nameOnLockScreen, { v -> actions.change { it.copy(nameOnLockScreen = v) } },
                        line = "Off: the lock screen just says \"New lead\". Phone numbers are never shown there.",
                    )
                }

                SectionCard("Try it", icon = CrmIcons.Play, iconTone = Tone.Ok, hint = "Nothing is sent to the CRM") {
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BigButton("Play new-lead alert", actions.testLead, Modifier.fillMaxWidth(), icon = CrmIcons.BellRing)
                        CrmButton("Play follow-up alarm", actions.testFollowUp, Modifier.fillMaxWidth(), variant = ButtonVariant.Secondary,
                            size = ButtonSize.Lg, icon = CrmIcons.AlarmClock)
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    picking?.let { target ->
        val current = if (target == SoundFor.Lead) s.leadSound else s.followUpSound
        CrmBottomSheet(
            onDismiss = { actions.stopPreview(); picking = null },
            title = "${target.label} sound", subtitle = "Tap ▶ to listen, tap a name to choose", icon = CrmIcons.Volume2,
        ) {
            AlertSounds.BUILTIN.forEach { (key, label) ->
                ListRow(
                    label,
                    trailing = {
                        IconAction(CrmIcons.Play, "Play $label", { actions.preview(key) })
                        if (key == current) Pill("Chosen", Tone.Ok, icon = CrmIcons.Check)
                    },
                    onClick = { actions.stopPreview(); actions.pickSound(target, key); picking = null },
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ReadinessCard(perms: List<AlertPermStatus>, actions: AlertsActions) {
    val needed = perms.filterNot { it.item.optional }
    val ok = needed.count { it.ok }
    SectionCard(
        "Phone readiness", icon = CrmIcons.ShieldCheck, iconTone = if (ok == needed.size) Tone.Ok else Tone.Warn,
        hint = if (needed.isEmpty()) null else "$ok of ${needed.size} ready",
        tone = if (ok == needed.size) null else Tone.Warn,
    ) {
        if (perms.isEmpty()) InfoNote("Checking this phone…", CrmIcons.Info, Modifier.padding(16.dp))
        perms.forEachIndexed { i, p ->
            if (i > 0) Hairline(inset = 16.dp)
            ListRow(
                p.item.title,
                subtitle = p.detail ?: p.item.why,
                icon = iconFor(p.item.key),
                iconTone = when { p.ok -> Tone.Ok; p.item.optional -> Tone.Slate; else -> Tone.Warn },
                trailing = {
                    if (p.ok) Pill(if (p.item.key == AlertPermKey.AlarmVolume) "OK" else "On", Tone.Ok, icon = CrmIcons.Check)
                    else CrmButton(p.item.action, { actions.fix(p.item.key) }, variant = ButtonVariant.Soft, size = ButtonSize.Sm)
                },
            )
            if (p.item.key == AlertPermKey.Autostart && !p.ok) {
                GhostButton("I've switched it on", actions.autostartDone, Modifier.padding(start = 68.dp), icon = CrmIcons.Check)
            }
        }
    }
}

private fun iconFor(key: AlertPermKey): ImageVector = when (key) {
    AlertPermKey.ExactAlarm -> CrmIcons.AlarmClock
    AlertPermKey.FullScreen -> CrmIcons.Smartphone
    AlertPermKey.DoNotDisturb -> CrmIcons.Moon
    AlertPermKey.Battery -> CrmIcons.Zap
    AlertPermKey.Autostart -> CrmIcons.Power
    AlertPermKey.AlarmVolume -> CrmIcons.Volume2
}
