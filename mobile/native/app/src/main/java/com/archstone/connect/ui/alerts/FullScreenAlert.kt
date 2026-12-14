package com.archstone.connect.ui.alerts

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.alerts.AlertInfo
import com.archstone.connect.alerts.AlertKind
import com.archstone.connect.alerts.AlertNotifier
import com.archstone.connect.data.CrmTime
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Skyline
import com.archstone.connect.ui.design.bannerGradient
import com.archstone.connect.ui.design.heroInk
import com.archstone.connect.ui.theme.Crm

/**
 * The ring screen (like an incoming call): who, from where, and three big thumb-reach buttons. [withName] is false on
 * a locked phone unless the person allowed names there; the phone number is never shown.
 */
@Composable
fun FullScreenAlert(
    alert: AlertInfo,
    withName: Boolean,
    secondsLeft: Int,
    onCall: () -> Unit,
    onSnooze: () -> Unit,
    onOpen: () -> Unit,
    onSilence: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Crm.colors
    val lead = alert.kind == AlertKind.NewLead
    val pulse = rememberInfiniteTransition(label = "ring")
    val scale by pulse.animateFloat(1f, 1.18f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "scale")
    val glow by pulse.animateFloat(0.35f, 0.08f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "glow")
    val name = alert.leadName?.takeIf { withName && it.isNotBlank() }

    Box(modifier.fillMaxSize().background(bannerGradient())) {
        Skyline(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(180.dp), light = true, sun = false)
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.clip(CircleShape).background(heroInk.copy(alpha = 0.16f)).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (lead) CrmIcons.BellRing else CrmIcons.AlarmClock, null, Modifier.size(16.dp), tint = heroInk)
                Spacer(Modifier.size(6.dp))
                Text(
                    when (alert.kind) { AlertKind.NewLead -> "NEW LEAD"; AlertKind.FollowUp -> "FOLLOW-UP DUE"; AlertKind.FollowUpSoon -> "FOLLOW-UP SOON" },
                    style = CrmText.label, color = heroInk,
                )
            }
            Spacer(Modifier.weight(0.6f))
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.size(150.dp).scale(scale).clip(CircleShape).background(heroInk.copy(alpha = glow)))
                Box(
                    Modifier.size(112.dp).clip(CircleShape).background(heroInk.copy(alpha = 0.18f)).border(2.dp, heroInk.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    val initials = name?.split(' ')?.filter { it.isNotBlank() }?.take(2)?.joinToString("") { it.take(1).uppercase() }
                    if (initials != null) Text(initials, style = CrmText.hero, color = heroInk)
                    else Icon(if (lead) CrmIcons.UserPlus else CrmIcons.CalendarClock, null, Modifier.size(48.dp), tint = heroInk)
                }
            }
            Spacer(Modifier.height(28.dp))
            Text(
                name ?: if (lead) "New lead" else "Follow-up due",
                style = CrmText.hero, color = heroInk, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            val detail = buildList {
                alert.taskType?.takeIf { it.isNotBlank() && !lead }?.let { add(it.replaceFirstChar { ch -> ch.uppercase() }) }
                alert.line.takeIf { it.isNotBlank() }?.let { add(it) }
            }.joinToString(" · ")
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(detail, style = CrmText.body, color = heroInk.copy(alpha = 0.9f), textAlign = TextAlign.Center)
            }
            if (!lead && alert.dueAt != null) {
                Spacer(Modifier.height(4.dp))
                Text("Due ${CrmTime.friendly(alert.dueAt)}", style = CrmText.hint, color = heroInk.copy(alpha = 0.8f))
            }
            if (alert.hot) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.clip(CircleShape).background(c.dangerSolid).padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(CrmIcons.Flame, null, Modifier.size(14.dp), tint = Color.White)
                    Spacer(Modifier.size(4.dp))
                    Text("Hot lead", style = CrmText.label, color = Color.White)
                }
            }
            if (alert.test) {
                Spacer(Modifier.height(10.dp))
                Text("This is a test alert.", style = CrmText.hint, color = heroInk.copy(alpha = 0.85f))
            }
            Spacer(Modifier.weight(1f))
            CrmButton(
                text = "Call now", onClick = onCall, variant = ButtonVariant.WhatsApp,
                size = ButtonSize.Lg, icon = CrmIcons.PhoneCall, haptic = true, enabled = alert.leadId > 0,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CrmButton("Snooze ${AlertNotifier.SNOOZE_MINUTES} min", onSnooze, Modifier.weight(1f), variant = ButtonVariant.Secondary, size = ButtonSize.Lg, icon = CrmIcons.AlarmClock)
                CrmButton("Open", onOpen, Modifier.weight(1f), variant = ButtonVariant.Secondary, size = ButtonSize.Lg, icon = CrmIcons.ExternalLink)
            }
            Spacer(Modifier.height(8.dp))
            // On a dark translucent pill so the skyline's lit windows never show through the one control that silences it.
            CrmButton(
                onSilence,
                Modifier.widthIn(min = 220.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                variant = ButtonVariant.Ghost, size = ButtonSize.Md, shape = CircleShape,
            ) {
                Icon(CrmIcons.VolumeX, null, Modifier.size(18.dp), tint = heroInk)
                Spacer(Modifier.size(8.dp))
                Text(if (secondsLeft > 0) "Stop ringing (${secondsLeft}s)" else "Stop ringing", style = CrmText.button, color = heroInk)
            }
        }
    }
}
