package com.archstone.connect.ui.design

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private class Piece(
    val angle: Float, val speed: Float, val size: Float, val spin: Float, val color: Int, val round: Boolean,
)

/** True when the person turned "Remove animations" on (animator duration scale 0). */
@Composable
private fun reducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember { runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
}

/**
 * Full-screen "Win!" moment (about 1.6 s): a burst of confetti, a trophy that springs in, [title] and [subtitle].
 * Dismisses itself, or on tap; [onDone] is called once either way. With "Remove animations" on, only the text card
 * shows, with no confetti and no motion. One long haptic buzz when it appears.
 */
@Composable
fun WinCelebration(visible: Boolean, title: String, subtitle: String?, onDone: () -> Unit) {
    if (!visible) return
    val reduced = reducedMotion()
    val haptic = LocalHapticFeedback.current
    val crm = Crm.colors
    val palette = remember(crm) { listOf(crm.brand, crm.warn, crm.gold, crm.ok, crm.accent, crm.danger) }
    val pieces = remember { val r = Random(7); List(40) { i ->
        Piece(
            angle = (r.nextFloat() * 2f * Math.PI.toFloat()), speed = 0.35f + r.nextFloat() * 0.65f,
            size = 6f + r.nextFloat() * 8f, spin = (r.nextFloat() - 0.5f) * 720f, color = i % 6, round = r.nextInt(3) == 0,
        )
    } }
    val burst = remember { Animatable(0f) }
    val pop = remember { Animatable(if (reduced) 1f else 0f) }
    val fade = remember { Animatable(1f) }
    val finished = remember { booleanArrayOf(false) }
    val finish: () -> Unit = { if (!finished[0]) { finished[0] = true; onDone() } }

    LaunchedEffect(Unit) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        if (reduced) {
            delay(1600)
        } else {
            coroutineScope {
                launch { burst.animateTo(1f, tween(1300, easing = LinearEasing)) }
                launch { pop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)) }
                launch { delay(1250); fade.animateTo(0f, tween(350)) }
                delay(1600)
            }
        }
        finish()
    }

    Dialog(
        onDismissRequest = finish,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier.fillMaxSize()
                .alpha(if (reduced) 1f else fade.value)
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { finish() }
                .semantics { contentDescription = "$title ${subtitle.orEmpty()}" },
            contentAlignment = Alignment.Center,
        ) {
            if (!reduced) {
                Canvas(Modifier.fillMaxSize()) {
                    val p = burst.value
                    val origin = Offset(size.width / 2f, size.height * 0.42f)
                    val reach = size.minDimension * 1.1f
                    pieces.forEach { c ->
                        // Out fast, then gravity pulls the piece down while it fades near the end.
                        val dist = c.speed * reach * (1f - (1f - p) * (1f - p))
                        val x = origin.x + cos(c.angle) * dist
                        val y = origin.y + sin(c.angle) * dist + p * p * size.height * 0.28f
                        val a = (1f - ((p - 0.65f) / 0.35f).coerceIn(0f, 1f))
                        val col = palette[c.color].copy(alpha = a)
                        if (c.round) drawCircle(col, radius = c.size / 2f, center = Offset(x, y))
                        else {
                            val w = c.size * 1.4f
                            graphicsLayerRect(x, y, w, c.size, c.spin * p, col)
                        }
                    }
                }
            }
            Column(
                Modifier.padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(104.dp).scale(pop.value.coerceAtLeast(0.01f)).background(crm.gold, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(CrmIcons.Trophy, null, tint = crm.onBrand, modifier = Modifier.size(56.dp)) }
                Text(title, style = CrmText.hero, color = Color.White, textAlign = TextAlign.Center)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = CrmText.cardTitle, color = Color.White.copy(alpha = 0.9f), textAlign = TextAlign.Center)
            }
        }
    }
}

/** A small rotated rectangle. */
private fun DrawScope.graphicsLayerRect(x: Float, y: Float, w: Float, h: Float, degrees: Float, color: Color) {
    rotate(degrees, pivot = Offset(x, y)) { drawRect(color, topLeft = Offset(x - w / 2f, y - h / 2f), size = Size(w, h)) }
}
