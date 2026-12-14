package com.archstone.connect.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.TrendingDown
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/** The web's stat colours by position (.stat:nth-child: brand, chart-2, chart-3, chart-4). */
fun statTone(index: Int): Tone = when (index % 4) { 0 -> Tone.Brand; 1 -> Tone.Ok; 2 -> Tone.Accent; else -> Tone.Violet }

/**
 * A stat tile (web .stat): card with a glowing colour bar on the left edge, a soft glow of the colour in the corner,
 * label + icon chip on top, the big number, and a hint or delta under it. [alert] turns it red (web stat-alert).
 * Tappable when [onClick] is given (shows the → like the web tile).
 */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    t: Tone = Tone.Brand,
    icon: ImageVector? = null,
    hint: String? = null,
    delta: Delta? = null,
    alert: Boolean = false,
    spark: List<Float>? = null,
    loading: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val c = Crm.colors
    val tn = if (alert) Tone.Danger else t
    val color = tone(tn).dot
    val shape = CrmShape.card
    Box(
        modifier.fillMaxWidth().heightIn(min = 96.dp).cardShadow(shape).clip(shape).background(c.surface)
            .drawBehind {
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.13f), Color.Transparent), center = Offset(size.width, 0f), radius = 150.dp.toPx()), 150.dp.toPx(), Offset(size.width, 0f))
                val top = 12.dp.toPx()
                drawRoundRect(
                    Brush.verticalGradient(listOf(color, color.copy(alpha = 0.35f)), startY = top, endY = size.height - top),
                    topLeft = Offset(0f, top), size = Size(4.dp.toPx(), size.height - 2 * top), cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
            .border(1.dp, cardBorder(), shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.Top) {
                Text(label, style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(top = 2.dp))
                if (icon != null) IconChip(icon, t = tn, size = ChipSize.Sm)
                else if (onClick != null) Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(15.dp), tint = c.muted)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                if (loading) Box(Modifier.weight(1f).padding(vertical = 4.dp)) { Skeleton(Modifier.width(44.dp), 24.dp) }
                else Text(value, style = CrmText.statValue, color = if (alert) c.danger else c.ink, maxLines = 1, modifier = Modifier.weight(1f))
                if (spark != null && spark.size > 1) Sparkline(spark, Modifier.size(64.dp, 24.dp), color)
            }
            if (hint != null || delta != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (delta != null) DeltaPill(delta)
                    if (hint != null) Text(hint, style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The one number that matters most, on the banner colours with the light skyline (web stat-hero). */
@Composable
fun HeroStat(label: String, value: String, modifier: Modifier = Modifier, hint: String? = null, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    HeroBanner(modifier.then(if (onClick != null) Modifier.clip(CrmShape.card).clickable(role = Role.Button, onClick = onClick) else Modifier), shape = CrmShape.card, padding = androidx.compose.foundation.layout.PaddingValues(18.dp)) {
        Column {
            Row(verticalAlignment = Alignment.Top) {
                Text(label, style = CrmText.label, color = Color.White.copy(alpha = 0.8f), modifier = Modifier.weight(1f))
                if (icon != null) Box(Modifier.size(40.dp).clip(CrmShape.iconChip).background(Color.White.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White) }
            }
            Text(value, style = CrmText.heroValue, color = Color.White)
            if (hint != null) Text(hint, style = CrmText.hint, color = Color.White.copy(alpha = 0.8f))
        }
    }
}

/** A change against the last period (web Delta). [goodWhenUp] = false for numbers where down is good (overdue). */
data class Delta(val value: Double, val label: String? = null, val goodWhenUp: Boolean = true, val unit: String = "%")

@Composable
fun DeltaPill(d: Delta) {
    val up = d.value >= 0
    val good = if (d.goodWhenUp) up else !up
    val p = tone(if (d.value == 0.0) Tone.Slate else if (good) Tone.Ok else Tone.Danger)
    Row(Modifier.clip(CrmShape.chip).background(p.bg).padding(horizontal = 6.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (up) Icons.AutoMirrored.Outlined.TrendingUp else Icons.AutoMirrored.Outlined.TrendingDown, null, Modifier.size(12.dp), tint = p.fg)
        Spacer(Modifier.width(3.dp))
        val n = kotlin.math.abs(d.value)
        Text((if (n % 1.0 == 0.0) n.toLong().toString() else "%.1f".format(n)) + d.unit, style = CrmText.count, color = p.fg)
    }
    if (d.label != null) Text(d.label, style = CrmText.caption, color = Crm.colors.muted)
}

/** A meter (web Progress): the fill slides in once inside a rounded track. [value] 0..1. */
@Composable
fun ProgressBar(value: Float, modifier: Modifier = Modifier, t: Tone = Tone.Brand, height: Dp = 8.dp) {
    val p = tone(t)
    val anim = remember { Animatable(0f) }
    LaunchedEffect(value) { anim.animateTo(value.coerceIn(0f, 1f), tween(Motion.slow * 3, easing = Motion.out)) }
    Box(modifier.fillMaxWidth().height(height).clip(CrmShape.chip).background(Crm.colors.surface2)) {
        Box(Modifier.fillMaxWidth(anim.value).height(height).clip(CrmShape.chip).background(Brush.horizontalGradient(listOf(p.dot.copy(alpha = 0.75f), p.dot))))
    }
}

/** A ring that fills to [value] 0..1 (web Ring), with content in the middle. */
@Composable
fun Ring(value: Float, modifier: Modifier = Modifier, size: Dp = 56.dp, stroke: Dp = 6.dp, t: Tone = Tone.Brand, content: @Composable () -> Unit = {}) {
    val p = tone(t)
    val track = Crm.colors.surface2
    val anim = remember { Animatable(0f) }
    LaunchedEffect(value) { anim.animateTo(value.coerceIn(0f, 1f), tween(Motion.chart, easing = Motion.out)) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = stroke.toPx()
            val inset = w / 2
            val arc = Size(this.size.width - w, this.size.height - w)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(w))
            drawArc(p.dot, -90f, 360f * anim.value, false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round))
        }
        content()
    }
}
