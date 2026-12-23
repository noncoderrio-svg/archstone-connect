package com.archstone.connect.ui.design

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/*
 * Design tokens of the native app, taken from the web CRM (web/src/styles.css and web/src/components/ui.tsx).
 * Colours live in ui/theme/Color.kt (CrmColors, read with Crm.colors); this file holds the sizes, shapes, motion
 * and tone helpers that every component in ui/design uses. Screens use the components, not these numbers.
 */

/** Spacing scale (Tailwind steps the web uses: 1 = 4px). */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
    /** Side padding of a phone page (web: px-4). */
    val page = 16.dp
    /** Minimum touch target. */
    val touch = 48.dp
}

/** Corner radii: web rounded-lg 8, rounded-xl 12, rounded-2xl 16, page band 24. */
object Radius {
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val band = 24.dp
    val pill = 999.dp
}

object CrmShape {
    val chip = RoundedCornerShape(Radius.pill)
    val field = RoundedCornerShape(14.dp)
    val button = RoundedCornerShape(14.dp)
    val bigButton = RoundedCornerShape(Radius.lg)
    val card = RoundedCornerShape(Radius.xl)
    val band = RoundedCornerShape(Radius.band)
    val iconChip = RoundedCornerShape(Radius.md)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    /** A full-bleed header that rounds only at the bottom (home banner). */
    val heroBottom = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
    /** Chat bubbles: mine points to the right, the assistant's to the left. */
    val bubbleMine = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)
    val bubbleTheirs = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
    /** The chat input (pill). */
    val input = RoundedCornerShape(24.dp)
}

/** Motion: the web's --motion-out curve and durations. Everything stays between 120 and 320ms (see MotionKit.kt). */
object Motion {
    val out = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val inOut = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
    const val fast = 120
    const val base = 180
    const val slow = 260
    /** Figures counting up, meters and charts filling: the longest motion in the app. */
    const val long = 320
    const val chart = 320
}

/** A tone's three colours: soft background, ink for text on it, and the strong colour for dots, bars and icons. */
data class TonePair(val bg: Color, val fg: Color, val dot: Color)

/** The web's tone classes (.tone-brand, .tone-ok ...). */
@Composable
fun tone(t: Tone): TonePair {
    val c = Crm.colors
    return when (t) {
        Tone.Brand -> TonePair(c.brandSoft, c.brandInk, c.brand)
        Tone.Accent -> TonePair(c.accentSoft, c.accentInk, c.accent)
        Tone.Ok -> TonePair(c.okSoft, c.okInk, c.ok)
        Tone.Warn -> TonePair(c.warnSoft, c.warnInk, c.warn)
        Tone.Danger -> TonePair(c.dangerSoft, c.dangerInk, c.danger)
        Tone.Violet -> TonePair(c.violetSoft, c.violetInk, c.violet)
        Tone.Gold -> TonePair(c.goldSoft, c.goldInk, c.gold)
        Tone.Teal -> TonePair(c.accentSoft, c.accentInk, c.ok)
        Tone.Wa -> TonePair(c.waSoft, c.waInk, c.wa)
        Tone.Slate -> TonePair(c.surface2, c.body, c.muted)
    }
}

/** CSS color-mix(in srgb, a p%, b). */
fun mix(a: Color, p: Float, b: Color): Color = a.copy(alpha = p.coerceIn(0f, 1f)).compositeOver(b)

/** Whether the CRM colours in use are the dark set. */
@Composable
fun crmDark(): Boolean = Crm.colors.bg.luminance() < 0.5f

/** The card border: a faint neutral edge. Depth comes from the surface step, not from the line. */
@Composable
fun cardBorder(): Color = Crm.colors.line.copy(alpha = if (crmDark()) 0.55f else 0.7f)

/** Fill of quiet controls (secondary buttons, action tiles): one step away from both the page and a card. */
@Composable
fun quietFill(): Color = Crm.colors.let { if (crmDark()) it.surface2 else mix(it.ink, 0.045f, it.surface) }

/**
 * One line that is never cut: when the space is too narrow (a small phone with large text) the words step down in size,
 * to [min] at the smallest, before anything is shortened. For labels of buttons, tiles and tabs.
 */
@Composable
fun FitText(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified, min: TextUnit = 11.sp) {
    val ink = if (color != Color.Unspecified) color else if (style.color != Color.Unspecified) style.color else LocalContentColor.current
    val size = if (style.fontSize.isSp) style.fontSize else 16.sp
    if (size.value <= min.value) BasicText(text, modifier, style.copy(color = ink), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    else BasicText(
        text, modifier, style.copy(color = ink, fontSize = size), overflow = TextOverflow.Ellipsis, maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = min, maxFontSize = size, stepSize = 0.5.sp),
    )
}

/** [style] with the phone's font scale held at [max], for labels in fixed narrow slots (tab bar, action tiles). */
@Composable
fun capScale(style: TextStyle, max: Float): TextStyle {
    val scale = LocalDensity.current.fontScale
    return if (scale <= max) style else style.copy(fontSize = style.fontSize * (max / scale), lineHeight = style.lineHeight * (max / scale))
}

/** The shell's snackbar, so any screen can show a message in plain words (see [CrmToastHost]). */
val LocalSnackbar = compositionLocalOf { SnackbarHostState() }

/** The clock screens read "now" from; the screenshot tests fix it so every capture shows the same times. */
val LocalClock = staticCompositionLocalOf<java.time.Clock> { java.time.Clock.systemDefaultZone() }

@Composable
fun nowInstant(): java.time.Instant = LocalClock.current.instant()
