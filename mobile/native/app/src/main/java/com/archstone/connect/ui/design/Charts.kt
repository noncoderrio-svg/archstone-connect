package com.archstone.connect.ui.design

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.ui.theme.Crm

/*
 * Basic charts drawn with Compose Canvas, in the web's chart colours (Crm.colors.chart = --chart-1..4) and motion
 * (bars sweep in one after another, lines draw once, 700ms). Every chart carries a plain-words content description.
 */

/** One bar or slice: a label, a value and an optional colour (defaults to the chart colours in order). */
data class ChartPoint(val label: String, val value: Float, val color: Color? = null)

private fun fmt(v: Float): String = if (v % 1f == 0f) v.toLong().toString() else "%.1f".format(v)

@Composable
private fun rememberProgress(key: Any?): Float {
    val a = remember { Animatable(0f) }
    LaunchedEffect(key) { a.snapTo(0f); a.animateTo(1f, tween(Motion.chart, easing = Motion.out)) }
    return a.value
}

/**
 * Horizontal bars with the label above each and the number on the right (web funnel / sources lists).
 * Best on phones: long labels never collide.
 */
@Composable
fun BarChart(points: List<ChartPoint>, modifier: Modifier = Modifier, valueText: (Float) -> String = ::fmt, onTap: ((ChartPoint) -> Unit)? = null) {
    val c = Crm.colors
    val max = points.maxOfOrNull { it.value }?.takeIf { it > 0f } ?: 1f
    val k = rememberProgress(points)
    Column(
        modifier.fillMaxWidth().semantics { contentDescription = points.joinToString("; ") { "${it.label}: ${valueText(it.value)}" } },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        points.forEachIndexed { i, p ->
            val color = p.color ?: c.chart[i % c.chart.size]
            // A tappable bar (web BarList href: "Tap a source to see its leads") is a 48dp row.
            Column(
                (if (onTap != null) Modifier.clip(CrmShape.button).clickable(role = androidx.compose.ui.semantics.Role.Button) { onTap(p) }.heightIn(min = 48.dp).padding(vertical = 4.dp) else Modifier),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.label, style = CrmText.hint, color = c.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(valueText(p.value), style = CrmText.label.copy(fontFeatureSettings = "tnum"), color = c.ink)
                }
                Box(Modifier.fillMaxWidth().height(10.dp).clip(CrmShape.chip).background(c.surface2)) {
                    val share = (p.value / max) * (k * (1f + i * 0.08f)).coerceAtMost(1f)
                    Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(10.dp).clip(CrmShape.chip).background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.7f), color))))
                }
            }
        }
    }
}

/** Vertical columns with labels under them (daily calls, weekly bookings). */
@Composable
fun ColumnChart(points: List<ChartPoint>, modifier: Modifier = Modifier, height: Dp = 140.dp, valueText: (Float) -> String = ::fmt) {
    val c = Crm.colors
    val max = points.maxOfOrNull { it.value }?.takeIf { it > 0f } ?: 1f
    val k = rememberProgress(points)
    Column(modifier.fillMaxWidth().semantics { contentDescription = points.joinToString("; ") { "${it.label}: ${valueText(it.value)}" } }) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val n = points.size.coerceAtLeast(1)
            val slot = size.width / n
            val bar = (slot * 0.56f).coerceAtMost(28.dp.toPx())
            for (g in 1..3) {
                val y = size.height * g / 4f
                drawLine(c.line, Offset(0f, y), Offset(size.width, y), 1f)
            }
            points.forEachIndexed { i, p ->
                val color = p.color ?: c.chart[0]
                val h = size.height * (p.value / max) * k
                val x = slot * i + (slot - bar) / 2
                drawRoundRect(
                    Brush.verticalGradient(listOf(color, color.copy(alpha = 0.55f)), startY = size.height - h, endY = size.height),
                    topLeft = Offset(x, size.height - h), size = Size(bar, h), cornerRadius = CornerRadius(6.dp.toPx()),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            points.forEach { p -> Text(p.label, style = CrmText.caption, color = c.muted, maxLines = 1, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
    }
}

/** A line with a soft area under it (web area chart). Labels under the first, middle and last points. */
@Composable
fun LineChart(points: List<ChartPoint>, modifier: Modifier = Modifier, height: Dp = 140.dp, color: Color? = null, valueText: (Float) -> String = ::fmt) {
    val c = Crm.colors
    val line = color ?: c.chart[0]
    val max = points.maxOfOrNull { it.value }?.takeIf { it > 0f } ?: 1f
    val k = rememberProgress(points)
    Column(modifier.fillMaxWidth().semantics { contentDescription = points.joinToString("; ") { "${it.label}: ${valueText(it.value)}" } }) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            for (g in 1..3) drawLine(c.line, Offset(0f, size.height * g / 4f), Offset(size.width, size.height * g / 4f), 1f)
            if (points.size < 2) return@Canvas
            val pad = 4.dp.toPx()
            val xs = points.indices.map { pad + (size.width - 2 * pad) * it / (points.size - 1) }
            val ys = points.map { size.height - pad - (size.height - 2 * pad) * (it.value / max) }
            val shown = (xs.size * k).coerceAtLeast(1f)
            val path = Path().apply { moveTo(xs[0], ys[0]); for (i in 1 until xs.size) lineTo(xs[i], ys[i]) }
            val area = Path().apply { addPath(path); lineTo(xs.last(), size.height); lineTo(xs.first(), size.height); close() }
            clipRectFraction(shown / xs.size) {
                drawPath(area, Brush.verticalGradient(listOf(line.copy(alpha = 0.22f), Color.Transparent)))
                drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            drawCircle(line, 4.dp.toPx(), Offset(xs.last(), ys.last()), alpha = if (k >= 1f) 1f else 0f)
        }
        Spacer(Modifier.height(6.dp))
        if (points.isNotEmpty()) Row(Modifier.fillMaxWidth()) {
            Text(points.first().label, style = CrmText.caption, color = c.muted)
            Spacer(Modifier.weight(1f))
            if (points.size > 2) Text(points[points.size / 2].label, style = CrmText.caption, color = c.muted)
            Spacer(Modifier.weight(1f))
            Text(points.last().label, style = CrmText.caption, color = c.muted)
        }
    }
}

private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.clipRectFraction(f: Float, block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    drawContext.canvas.save()
    drawContext.canvas.clipRect(0f, 0f, size.width * f.coerceIn(0f, 1f) + 1f, size.height)
    block()
    drawContext.canvas.restore()
}

/** A donut with the total in the middle and a legend beside it (lead sources, stage mix). */
@Composable
fun DonutChart(points: List<ChartPoint>, modifier: Modifier = Modifier, size: Dp = 132.dp, centerLabel: String = "Total", valueText: (Float) -> String = ::fmt) {
    val c = Crm.colors
    val total = points.sumOf { it.value.toDouble() }.toFloat()
    val k = rememberProgress(points)
    Row(
        modifier.fillMaxWidth().semantics { contentDescription = "$centerLabel ${valueText(total)}. " + points.joinToString("; ") { "${it.label}: ${valueText(it.value)}" } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(size)) {
                val w = 16.dp.toPx()
                val arc = Size(this.size.width - w, this.size.height - w)
                drawArc(c.surface2, 0f, 360f, false, Offset(w / 2, w / 2), arc, style = Stroke(w))
                if (total > 0f) {
                    var start = -90f
                    points.forEachIndexed { i, p ->
                        val sweep = 360f * (p.value / total) * k
                        val gap = if (points.size > 1 && sweep > 4f) 2f else 0f
                        drawArc(p.color ?: c.chart[i % c.chart.size], start + gap / 2, (sweep - gap).coerceAtLeast(0f), false, Offset(w / 2, w / 2), arc, style = Stroke(w))
                        start += sweep
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(valueText(total), style = CrmText.statValue.copy(fontSize = CrmText.statValue.fontSize.times(0.8f)), color = c.ink)
                Text(centerLabel, style = CrmText.caption, color = c.muted)
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            points.forEachIndexed { i, p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(p.color ?: c.chart[i % c.chart.size]))
                    Spacer(Modifier.width(8.dp))
                    Text(p.label, style = CrmText.hint, color = c.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(valueText(p.value), style = CrmText.label.copy(fontFeatureSettings = "tnum"), color = c.ink)
                }
            }
        }
    }
}

/** A tiny trend line for stat tiles (web Sparkline). */
@Composable
fun Sparkline(values: List<Float>, modifier: Modifier = Modifier, color: Color? = null) {
    val line = color ?: Crm.colors.brand
    Canvas(modifier.padding(2.dp)) {
        if (values.size < 2) return@Canvas
        val max = values.max(); val min = values.min()
        val span = (max - min).takeIf { it > 0f } ?: 1f
        val xs = values.indices.map { size.width * it / (values.size - 1) }
        val ys = values.map { size.height - size.height * ((it - min) / span) }
        val path = Path().apply { moveTo(xs[0], ys[0]); for (i in 1 until xs.size) lineTo(xs[i], ys[i]) }
        val area = Path().apply { addPath(path); lineTo(xs.last(), size.height); lineTo(0f, size.height); close() }
        drawPath(area, line.copy(alpha = 0.14f))
        drawPath(path, line, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(line, 2.5.dp.toPx(), Offset(xs.last(), ys.last()))
    }
}
