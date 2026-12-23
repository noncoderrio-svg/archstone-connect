package com.archstone.connect.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/** The web's stat colours by position (.stat:nth-child: brand, chart-2, chart-3, chart-4). */
fun statTone(index: Int): Tone = when (index % 4) { 0 -> Tone.Brand; 1 -> Tone.Ok; 2 -> Tone.Accent; else -> Tone.Violet }

/**
 * A stat tile: a small quiet label, then the number as the hero (it counts up once). Neutral by default; [alert] turns
 * the number and icon red, and a Danger or Warn [t] colours the icon only, so colour always means something.
 * Tappable when [onClick] is given.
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
    val iconInk = if (tn == Tone.Danger || tn == Tone.Warn) tone(tn).dot else c.muted
    val shape = CrmShape.card
    val press = remember { MutableInteractionSource() }
    // Long values ("₹12.5 Cr") step down in size so they stay on one line in a half-width tile.
    val figure = when {
        value.length > 9 -> CrmText.statValue.copy(fontSize = 20.sp)
        value.length > 6 -> CrmText.statValue.copy(fontSize = 24.sp)
        else -> CrmText.statValue
    }
    Box(
        modifier.fillMaxWidth().heightIn(min = 96.dp)
            .then(if (onClick != null) Modifier.pressScale(press) else Modifier)
            .cardShadow(shape).clip(shape)
            .background(if (alert) mix(c.danger, if (crmDark()) 0.08f else 0.04f, c.surface) else c.surface)
            .border(1.dp, cardBorder(), shape)
            .then(if (onClick != null) Modifier.focusRing(press, shape).clickable(press, LocalIndication.current, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.Top) {
                Text(label, style = CrmText.hint, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (icon != null) Icon(icon, null, Modifier.padding(start = 6.dp).size(18.dp), tint = iconInk)
                else if (onClick != null) Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(15.dp), tint = c.muted)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (loading) Box(Modifier.weight(1f).padding(vertical = 6.dp)) { Skeleton(Modifier.width(44.dp), 24.dp) }
                else CountUpText(value, figure, if (alert) c.danger else c.ink, Modifier.weight(1f))
                if (spark != null && spark.size > 1) Sparkline(spark, Modifier.size(64.dp, 24.dp), tone(tn).dot)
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

/** The one number that matters most, on the banner colours. */
@Composable
fun HeroStat(label: String, value: String, modifier: Modifier = Modifier, hint: String? = null, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    HeroBanner(modifier.then(if (onClick != null) Modifier.clip(CrmShape.card).clickable(role = Role.Button, onClick = onClick) else Modifier), shape = CrmShape.card, padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = CrmText.label, color = heroInk, modifier = Modifier.weight(1f))
                if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = heroInk)
            }
            Spacer(Modifier.height(4.dp))
            CountUpText(value, CrmText.heroValue, heroInk)
            if (hint != null) Text(hint, style = CrmText.hint, color = heroInk)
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

/** A meter: the fill slides in once inside a rounded track (drawn, so nothing is measured again). [value] 0..1. */
@Composable
fun ProgressBar(value: Float, modifier: Modifier = Modifier, t: Tone = Tone.Brand, height: Dp = 8.dp) {
    val fill = tone(t).dot
    val track = progressTrack()
    val anim = remember { Animatable(0f) }
    LaunchedEffect(value) { anim.animateTo(value.coerceIn(0f, 1f), tween(Motion.long, easing = Motion.out)) }
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2f)
        drawRoundRect(track, cornerRadius = r)
        if (anim.value > 0f) drawRoundRect(fill, size = Size((size.width * anim.value).coerceAtLeast(size.height).coerceAtMost(size.width), size.height), cornerRadius = r)
    }
}

/** The empty part of meters and rings: visible on the page and on a card. */
@Composable
internal fun progressTrack(): Color = Crm.colors.let { mix(it.ink, if (crmDark()) 0.12f else 0.08f, it.surface) }

/** A ring that fills to [value] 0..1 (web Ring), with content in the middle. */
@Composable
fun Ring(value: Float, modifier: Modifier = Modifier, size: Dp = 56.dp, stroke: Dp = 6.dp, t: Tone = Tone.Brand, content: @Composable () -> Unit = {}) {
    val p = tone(t)
    val track = progressTrack()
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
