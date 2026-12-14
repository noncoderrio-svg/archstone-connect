package com.archstone.connect.ui.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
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
    val field = RoundedCornerShape(Radius.md)
    val button = RoundedCornerShape(Radius.md)
    val bigButton = RoundedCornerShape(Radius.lg)
    val card = RoundedCornerShape(Radius.lg)
    val band = RoundedCornerShape(Radius.band)
    val iconChip = RoundedCornerShape(Radius.md)
    val sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    /** A full-bleed header that rounds only at the bottom (home banner). */
    val heroBottom = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
    /** Chat bubbles: mine points to the right, the assistant's to the left. */
    val bubbleMine = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)
    val bubbleTheirs = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
    /** The chat input (pill). */
    val input = RoundedCornerShape(24.dp)
}

/** Motion: the web's --motion-out curve and --dur-1..3 + chart duration. */
object Motion {
    val out = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val inOut = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
    const val fast = 120
    const val base = 180
    const val slow = 260
    const val chart = 700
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

/** The card border: the line colour with a hint of brand (web .card border-color). */
@Composable
fun cardBorder(): Color = Crm.colors.let { mix(it.brand, if (crmDark()) 0.12f else 0.14f, it.line) }

/** The shell's snackbar, so any screen can show a message in plain words (see [CrmToastHost]). */
val LocalSnackbar = compositionLocalOf { SnackbarHostState() }

/** The clock screens read "now" from; the screenshot tests fix it so every capture shows the same times. */
val LocalClock = staticCompositionLocalOf<java.time.Clock> { java.time.Clock.systemDefaultZone() }

@Composable
fun nowInstant(): java.time.Instant = LocalClock.current.instant()
