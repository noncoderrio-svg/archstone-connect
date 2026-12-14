package com.archstone.connect.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.R
import com.archstone.connect.ui.theme.Crm

/** The Archstone mark (web/public/mark.svg). */
@Composable
fun BrandMark(size: Dp = 56.dp, modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.ic_mark), contentDescription = "Archstone", modifier = modifier.size(size))
}

/**
 * The full ARCHSTONE wordmark with "DESIGN. BUILD. DELIVER." (web/public/logo.svg; logo-light.svg on dark surfaces),
 * as on the web sign-in. [BrandMark] stays the app icon / splash mark.
 */
@Composable
fun BrandWordmark(modifier: Modifier = Modifier, height: Dp = 44.dp) {
    Image(
        painterResource(if (crmDark()) R.drawable.logo_wordmark_light else R.drawable.logo_wordmark),
        contentDescription = "Archstone. Design. Build. Deliver.",
        modifier = modifier.height(height),
    )
}

/**
 * The web's brand gradient (--brand-grad) for primary fills. At night the web keeps the brand light, so the gradient
 * stays light too and carries dark text ([Crm.colors].onBrand).
 */
@Composable
fun brandGradient(): Brush {
    val c = Crm.colors
    return if (crmDark()) Brush.linearGradient(listOf(c.brand2, c.brand, mix(c.brand, 0.88f, Color.Black)))
    else Brush.linearGradient(listOf(mix(c.brand2, 0.42f, c.brand), c.brand, mix(c.brandStrong, 0.74f, Color(0xFF2B1D17))))
}

/** The greeting banner / hero stat gradient (web .banner: --banner-from to --banner-to at 120deg). Text on it is white. */
@Composable
fun bannerGradient(): Brush {
    val c = Crm.colors
    return Brush.linearGradient(listOf(c.bannerFrom, c.bannerTo), start = Offset.Zero, end = Offset(1400f, 700f))
}

/** Text and icons on [bannerGradient]. */
val heroInk: Color = Color.White

// Buildings of the web skyline (ui.tsx Skyline): x, width, height above the ground at y = 100, in a 240 x 100 box.
private val TOWERS = listOf(
    Triple(4f, 26f, 40f), Triple(32f, 22f, 64f), Triple(56f, 32f, 52f), Triple(92f, 24f, 86f),
    Triple(118f, 30f, 50f), Triple(152f, 20f, 62f), Triple(174f, 22f, 44f), Triple(198f, 38f, 34f),
)

private class Win(val x: Float, val y: Float, val lit: Boolean)

private val WINDOWS: List<Win> = TOWERS.flatMapIndexed { b, (x, w, h) ->
    val cols = maxOf(1, ((w - 6) / 7).toInt())
    val rows = maxOf(1, ((h - 12) / 9).toInt())
    (0 until rows).flatMap { r -> (0 until cols).map { c -> Win(x + 4 + c * 7, 100 - h + 7 + r * 9, (r * 5 + c * 3 + b * 2) % 7 < 2) } }
}

private fun roofline(): Path = Path().apply {
    moveTo(0f, 100f)
    TOWERS.forEach { (x, w, h) -> lineTo(x, 100f); lineTo(x, 100 - h); lineTo(x + w, 100 - h); lineTo(x + w, 100f) }
    lineTo(240f, 100f)
}

/**
 * The city skyline with lit windows, a crane and a low sun (web Skyline). [light] = on dark or brand surfaces
 * (banner, hero stat); otherwise drawn in a brand tint for light cards and the page band. Decorative only.
 * It keeps its 240:100 shape and sits on the bottom-right of the space it is given.
 */
@Composable
fun Skyline(modifier: Modifier = Modifier, light: Boolean = false, sun: Boolean = true) {
    val c = Crm.colors
    val body = if (light) Color.White.copy(alpha = 0.09f) else c.brand.copy(alpha = 0.12f)
    val back = if (light) Color.White.copy(alpha = 0.05f) else c.brand.copy(alpha = 0.06f)
    val edge = if (light) Color.White.copy(alpha = 0.30f) else c.brand.copy(alpha = 0.38f)
    val lit = if (light) Color(0xFFFFC46B) else c.gold
    val unlit = if (light) Color.White else c.brand
    Canvas(modifier) { drawSkyline(body, back, edge, lit, unlit, light, sun) }
}

private fun DrawScope.drawSkyline(body: Color, back: Color, edge: Color, lit: Color, unlit: Color, light: Boolean, sun: Boolean) {
    val k = minOf(size.width / 240f, size.height / 100f)
    translate(size.width - 240f * k, size.height - 100f * k) {
        scale(k, k, pivot = Offset.Zero) {
            if (sun) {
                drawCircle(lit.copy(alpha = if (light) 0.4f else 0.28f), 15f, Offset(206f, 30f))
                drawCircle(lit.copy(alpha = if (light) 0.1f else 0.08f), 24f, Offset(206f, 30f))
            }
            val backs = Path().apply {
                moveTo(14f, 100f); lineTo(14f, 70f); lineTo(32f, 70f); lineTo(32f, 62f); lineTo(52f, 62f); lineTo(52f, 100f); close()
                moveTo(120f, 100f); lineTo(120f, 60f); lineTo(136f, 60f); lineTo(136f, 54f); lineTo(154f, 54f); lineTo(154f, 100f); close()
                moveTo(180f, 100f); lineTo(180f, 66f); lineTo(206f, 66f); lineTo(206f, 100f); close()
            }
            drawPath(backs, back)
            val roof = roofline()
            drawPath(roof, body)
            WINDOWS.forEach { w ->
                drawRoundRect(
                    if (w.lit) lit.copy(alpha = if (light) 0.75f else 0.9f) else unlit.copy(alpha = 0.12f),
                    topLeft = Offset(w.x, w.y), size = Size(3f, 4f), cornerRadius = CornerRadius(0.6f),
                )
            }
            drawPath(roof, edge, style = Stroke(1f, join = StrokeJoin.Round))
            drawLine(edge, Offset(104f, 14f), Offset(104f, 5f), 1.5f, StrokeCap.Round)
            val crane = Path().apply {
                moveTo(140f, 50f); lineTo(140f, 10f)
                moveTo(116f, 13f); lineTo(194f, 13f)
                moveTo(140f, 10f); lineTo(120f, 13f)
                moveTo(140f, 10f); lineTo(190f, 13f)
                moveTo(180f, 13f); lineTo(180f, 27f)
                moveTo(176f, 27f); lineTo(184f, 27f); lineTo(184f, 32f); lineTo(176f, 32f); close()
            }
            drawPath(crane, edge, style = Stroke(1.3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** The faint blueprint grid on banners and page bands, strongest on the right (web .banner::before / .page-band::before). */
fun DrawScope.blueprintGrid(color: Color, step: Float) {
    var x = 0f
    while (x < size.width) {
        val a = ((x / size.width - 0.3f) / 0.55f).coerceIn(0f, 1f)
        if (a > 0f) drawLine(color.copy(alpha = color.alpha * a), Offset(x, 0f), Offset(x, size.height), 1f)
        x += step
    }
    var y = 0f
    while (y < size.height) {
        drawLine(
            Brush.horizontalGradient(0.3f to Color.Transparent, 0.85f to color, 1f to color),
            Offset(0f, y), Offset(size.width, y), 1f,
        )
        y += step
    }
}
