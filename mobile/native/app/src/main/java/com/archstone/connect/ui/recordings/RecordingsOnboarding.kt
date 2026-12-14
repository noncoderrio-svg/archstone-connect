package com.archstone.connect.ui.recordings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.archstone.callsync.Brand
import com.archstone.callsync.SelfCheck
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.theme.Crm

fun iconFor(item: RecordingPermItem): ImageVector = when (item.id) {
    "call_log" -> CrmIcons.PhoneCall
    "phone_state" -> CrmIcons.Smartphone
    "contacts" -> CrmIcons.Contact
    "audio" -> CrmIcons.AudioLines
    "notifications" -> CrmIcons.Bell
    "battery" -> CrmIcons.Zap
    "autostart" -> CrmIcons.Power
    "folder" -> CrmIcons.FolderOpen
    else -> CrmIcons.ShieldCheck
}

/**
 * The employee-only "Call sync and recordings" step for the permission onboarding and the App permissions screen.
 * Shows nothing for admins (server flag or role). Each line is explained before Android asks; "Allow" asks for that
 * line only, never blocks the app. [onOpenSetup] opens More → Call recordings (for the folder line).
 */
@Composable
fun RecordingsOnboardingSection(
    role: String?,
    flag: CallSyncFlag?,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
    /** Fixed list and states for screenshots; null = read this phone. */
    preview: List<Pair<RecordingPermItem, Boolean?>>? = null,
) {
    val context = LocalContext.current
    val items = remember(role, flag) {
        if (!RecordingsGate.visible(role, flag)) emptyList() else preview?.map { it.first } ?: RecordingPermissions.forUser(context, role, flag)
    }
    if (items.isEmpty()) return
    val checker = remember { RecordingPermChecker(context) }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val states = remember(tick, items) { preview?.toMap() ?: items.associateWith { checker.granted(it) } }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    fun allow(item: RecordingPermItem) {
        when (item.kind) {
            RecPermKind.RUNTIME -> {
                val ask = checker.toAsk(item)
                // Asked before and refused for good, or notifications switched off: only Settings can change it.
                if (ask.isNotEmpty()) runtime.launch(ask.toTypedArray())
                else if (item.id == "notifications") SelfCheck.openNotificationSettings(context)
                else runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")))
                }
            }
            RecPermKind.BATTERY -> try { SelfCheck.openBatterySettings(context) } catch (_: ActivityNotFoundException) { }
            RecPermKind.AUTOSTART -> SelfCheck.openAutostart(context, Brand.of(android.os.Build.MANUFACTURER, android.os.Build.BRAND))
            RecPermKind.FOLDER -> onOpenSetup()
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.rec_onboard_title), style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.padding(top = 8.dp))
        Text(stringResource(R.string.rec_onboard_line), style = CrmText.hint, color = Crm.colors.muted)
        items.forEach { item -> RecordingPermRow(item, states[item]) { allow(item) } }
        CrmButton(stringResource(R.string.rec_open_setup), onOpenSetup, Modifier.fillMaxWidth(), ButtonVariant.Soft, icon = CrmIcons.FolderOpen)
    }
}

@Composable
private fun RecordingPermRow(item: RecordingPermItem, granted: Boolean?, onAllow: () -> Unit) {
    val c = Crm.colors
    CrmCard(tone = if (granted == false) Tone.Warn else null) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconChip(iconFor(item), t = if (granted == true) Tone.Ok else Tone.Brand, size = ChipSize.Lg)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = CrmText.rowTitle, color = c.ink)
                Text(item.why, style = CrmText.hint, color = c.muted)
                if (granted == true) Pill(stringResource(R.string.rec_state_ok), Tone.Ok, Modifier.padding(top = 4.dp), icon = CrmIcons.CircleCheck)
            }
            if (granted != true) {
                Spacer(Modifier.width(8.dp))
                CrmButton(
                    stringResource(if (item.kind == RecPermKind.FOLDER) R.string.rec_choose_folder else R.string.rec_allow),
                    onAllow, variant = if (granted == false) ButtonVariant.Primary else ButtonVariant.Secondary, size = ButtonSize.Sm,
                )
            }
        }
    }
}
