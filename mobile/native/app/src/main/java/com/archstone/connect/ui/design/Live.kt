package com.archstone.connect.ui.design

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.ui.theme.Crm

/** Pulsing dot: red = on a call, amber = has it open (web live dot). */
@Composable
fun PulseDot(calling: Boolean, size: Dp = 8.dp) {
    val c = if (calling) Crm.colors.danger else Crm.colors.warn
    val t = rememberInfiniteTransition(label = "pulse")
    val s by t.animateFloat(1f, 2.2f, infiniteRepeatable(tween(1100), RepeatMode.Restart), label = "s")
    val a by t.animateFloat(0.6f, 0f, infiniteRepeatable(tween(1100), RepeatMode.Restart), label = "a")
    Box(Modifier.size(size * 2), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size).scale(s).clip(CircleShape).background(c.copy(alpha = a)))
        Box(Modifier.size(size).clip(CircleShape).background(c))
    }
}

/** "Asha on a call +1" on a list row. */
@Composable
fun LiveDot(live: List<LiveViewer>, modifier: Modifier = Modifier) {
    val text = Domain.liveText(live) ?: return
    val calling = live.first().mode == "calling"
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        PulseDot(calling, 6.dp)
        Spacer(Modifier.width(2.dp))
        Text(text, style = CrmText.badge, color = if (calling) Crm.colors.dangerInk else Crm.colors.warnInk, maxLines = 1)
    }
}

/** On the lead page while someone else has it open or is calling. */
@Composable
fun LiveBanner(live: List<LiveViewer>, modifier: Modifier = Modifier) {
    if (live.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        live.forEach { p ->
            val calling = p.mode == "calling"
            val t = tone(if (calling) Tone.Danger else Tone.Warn)
            Row(
                Modifier.fillMaxWidth().clip(CrmShape.field).background(t.bg).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PulseDot(calling)
                Spacer(Modifier.width(6.dp))
                Text(Domain.liveLine(p), style = CrmText.hint.copy(fontWeight = FontWeight.Medium), color = t.fg)
            }
        }
        if (live.any { it.mode != "calling" }) {
            Text("Check new comments before writing.", style = CrmText.badge, color = Crm.colors.muted)
        }
    }
}
