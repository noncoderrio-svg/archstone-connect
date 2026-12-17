package com.archstone.connect.callerid

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm

/** Me > Caller card: the card's switches and the two phone permissions it needs. */
@Composable
fun CallerCardSettings(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val c = Crm.colors
    var card by remember { mutableStateOf(CallerPrefs.cardOn(ctx)) }
    var speak by remember { mutableStateOf(CallerPrefs.speakOn(ctx)) }
    var tick by remember { mutableIntStateOf(0) }
    // Re-read the phone's answers when the person comes back from a system screen.
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val isCallerId = remember(tick) { CallerCard.isCallerIdApp(ctx) }
    val canFloat = remember(tick) { CallerCard.canFloat(ctx) }
    val roleAsk = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }
    val roleIntent = remember(tick) { CallerCard.callerIdRequest(ctx) }

    Column(modifier.fillMaxWidth()) {
        SwitchRow(
            "Caller card",
            card,
            { card = it; CallerPrefs.setCard(ctx, it) },
            line = "When a lead calls, show who it is, their heat and the last note",
        )
        SwitchRow(
            "Say who is calling",
            speak,
            { speak = it; CallerPrefs.setSpeak(ctx, it) },
            line = "\"Rohan Mehta, hot lead, calling\" (only when the ringer is on)",
            enabled = card,
        )
        if (card && (!isCallerId || !canFloat)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                when {
                    Build.VERSION.SDK_INT < 29 ->
                        Text("The caller card needs Android 10 or newer.", style = CrmText.hint, color = c.muted)
                    !isCallerId && roleIntent != null -> {
                        Text("One step: let Archstone show caller ID. It never blocks or silences a call.", style = CrmText.hint, color = c.muted)
                        Spacer(Modifier.height(8.dp))
                        CrmButton("Turn on caller ID", { runCatching { roleAsk.launch(roleIntent) } }, Modifier.fillMaxWidth(),
                            variant = ButtonVariant.Primary, size = ButtonSize.Md, icon = Icons.Outlined.PhoneInTalk)
                    }
                    !isCallerId ->
                        Text("This phone doesn't let apps show caller ID.", style = CrmText.hint, color = c.muted)
                }
                if (isCallerId && !canFloat) {
                    Text("Optional: allow \"Display over other apps\" so the card floats over the dialer. Without it you get a notification.",
                        style = CrmText.hint, color = c.muted)
                    Spacer(Modifier.height(8.dp))
                    CrmButton("Allow floating card", { runCatching { ctx.startActivity(CallerCard.floatSettings(ctx)) } }, Modifier.fillMaxWidth(),
                        variant = ButtonVariant.Soft, size = ButtonSize.Md, icon = Icons.Outlined.Layers)
                    if (!androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Notifications are off for Archstone, so no card can show yet. Allow one of the two above or turn notifications on.",
                            style = CrmText.hint, color = c.danger)
                    }
                }
            }
        }
    }
}
