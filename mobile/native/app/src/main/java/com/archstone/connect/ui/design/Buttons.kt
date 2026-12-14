package com.archstone.connect.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/** Button looks, from the web's Button variants (ui.tsx) plus a soft brand one. */
enum class ButtonVariant { Primary, Secondary, Soft, Ghost, Danger, WhatsApp }

/** Heights: Sm 40dp (inline), Md 48dp (default, a full touch target), Lg 56dp (the one main action). */
enum class ButtonSize(val height: Dp, val padX: Dp, val icon: Dp) { Sm(40.dp, 12.dp, 16.dp), Md(48.dp, 16.dp, 18.dp), Lg(56.dp, 20.dp, 20.dp) }

private class Look(val fill: Brush, val ink: Color, val border: Color?)

@Composable
private fun look(v: ButtonVariant, enabled: Boolean = true): Look {
    val c = Crm.colors
    // A disabled button gets one neutral look (no brand fill, muted ink) so it never reads as tappable.
    if (!enabled && v != ButtonVariant.Ghost) return Look(SolidColor(c.surface2), c.muted, c.line)
    if (!enabled) return Look(SolidColor(Color.Transparent), c.muted, null)
    return when (v) {
        ButtonVariant.Primary -> Look(brandGradient(), c.onBrand, null)
        ButtonVariant.Secondary -> Look(SolidColor(c.surface), c.ink, cardBorder())
        ButtonVariant.Soft -> Look(SolidColor(c.brandSoft), c.brandInk, c.brand.copy(alpha = 0.2f))
        ButtonVariant.Ghost -> Look(SolidColor(Color.Transparent), c.brandInk, null)
        ButtonVariant.Danger -> Look(SolidColor(c.dangerSolid), Color.White, null)
        ButtonVariant.WhatsApp -> Look(SolidColor(c.wa), Color.White, null)
    }
}

/**
 * The one button of the design system. A press gives a light haptic when [haptic] is on (use it for key actions:
 * call, save, done). While [loading] it shows a spinner and ignores taps.
 */
@Composable
fun CrmButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ButtonVariant = ButtonVariant.Secondary,
    size: ButtonSize = ButtonSize.Md,
    enabled: Boolean = true,
    loading: Boolean = false,
    haptic: Boolean = false,
    shape: Shape = if (size == ButtonSize.Lg) CrmShape.bigButton else CrmShape.button,
    content: @Composable RowScope.() -> Unit,
) {
    val l = look(variant, enabled)
    val haptics = LocalHapticFeedback.current
    val active = enabled && !loading
    Row(
        modifier.heightIn(min = size.height).widthIn(min = size.height)
            .then(if (variant == ButtonVariant.Primary && active) Modifier.cardShadow(shape) else Modifier)
            .clip(shape)
            .background(l.fill)
            .then(if (l.border != null) Modifier.border(1.dp, l.border, shape) else Modifier)
            .clickable(enabled = active, role = Role.Button) { if (haptic) haptics.performHapticFeedback(HapticFeedbackType.LongPress); onClick() }
            .padding(horizontal = size.padX),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides l.ink, LocalTextStyle provides CrmText.button.copy(color = l.ink)) {
            if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = l.ink)
            else content()
        }
    }
}

/** A button with a text and an optional leading icon. */
@Composable
fun CrmButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ButtonVariant = ButtonVariant.Secondary,
    size: ButtonSize = ButtonSize.Md,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    haptic: Boolean = false,
) = CrmButton(onClick, modifier, variant, size, enabled, loading, haptic) {
    if (icon != null) { Icon(icon, null, Modifier.size(size.icon)); Spacer(Modifier.width(8.dp)) }
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The screen's main action: brand gradient, 56dp tall, full width. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false, icon: ImageVector? = null) =
    CrmButton(text, onClick, modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Lg, icon, enabled, loading, haptic = true)

/**
 * The quieter action next to a [BigButton] (web secondary: surface, hairline border, ink text). Takes a content slot,
 * so it can hold an icon and text.
 */
@Composable
fun SecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CrmShape.button,
    content: @Composable RowScope.() -> Unit,
) = CrmButton(onClick, modifier, ButtonVariant.Secondary, ButtonSize.Md, enabled, shape = shape, content = content)

/** A text-only action, in the brand ink (web "more" links and ghost buttons). 48dp tall. */
@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color? = null, icon: ImageVector? = null) =
    CrmButton(onClick, modifier, ButtonVariant.Ghost, ButtonSize.Md, enabled) {
        val ink = if (!enabled) Crm.colors.muted else color ?: Crm.colors.brandInk
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = ink); Spacer(Modifier.width(6.dp)) }
        Text(text, color = if (enabled) ink else Crm.colors.muted, maxLines = 1)
    }

/** A 48dp icon button (web IconButton). [t] gives it a soft tone background, as on the lead actions. */
@Composable
fun IconAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    t: Tone? = null,
    tint: Color? = null,
    enabled: Boolean = true,
    badge: Int? = null,
) {
    val p = t?.let { tone(it) }
    Box(
        modifier.size(48.dp).clip(CrmShape.button)
            .then(if (p != null) Modifier.background(p.bg) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(22.dp), tint = tint ?: p?.fg ?: Crm.colors.body)
        if (badge != null && badge > 0) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp)) { CountBadge(badge) }
        }
    }
}

/** A small red count on an icon (notifications). */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    val c = Crm.colors
    Box(
        modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).clip(CrmShape.chip).background(c.dangerSolid).padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) { Text(if (count > 99) "99+" else count.toString(), style = CrmText.count, color = Color.White) }
}

/**
 * A coloured action tile: an icon over a label, 64dp+, in a row of equals (Call / WhatsApp / Note). [solid] makes it
 * the row's main action, like the web: Brand = the brand gradient, Wa = solid WhatsApp green, both with white ink.
 */
@Composable
fun RowScope.ActionTile(label: String, icon: ImageVector, t: Tone, enabled: Boolean = true, solid: Boolean = false, onClick: () -> Unit) {
    val p = tone(t)
    val c = Crm.colors
    val haptics = LocalHapticFeedback.current
    val fill: Brush = when {
        !enabled -> SolidColor(c.surface2)
        solid && t == Tone.Wa -> SolidColor(c.wa)
        solid -> brandGradient()
        else -> SolidColor(p.bg)
    }
    val ink = when { !enabled -> c.muted; solid -> Color.White; else -> p.fg }
    androidx.compose.foundation.layout.Column(
        Modifier.weight(1f).heightIn(min = 64.dp)
            .then(if (solid && enabled) Modifier.cardShadow(CrmShape.bigButton) else Modifier)
            .clip(CrmShape.bigButton)
            .background(fill)
            .then(if (solid && enabled) Modifier else Modifier.border(1.dp, if (enabled) p.dot.copy(alpha = 0.18f) else c.line, CrmShape.bigButton))
            .clickable(enabled = enabled, role = Role.Button) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onClick() }
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = ink, modifier = Modifier.size(22.dp))
        Spacer(Modifier.size(4.dp))
        Text(label, style = CrmText.label, color = ink)
    }
}

/** A short plain line under a disabled main button saying what is still needed ("Pick how the call went"). Shows nothing when [text] is null. */
@Composable
fun ButtonHint(text: String?, modifier: Modifier = Modifier) {
    if (text == null) return
    Text(text, style = CrmText.caption, color = Crm.colors.muted, textAlign = TextAlign.Center, modifier = modifier.fillMaxWidth())
}
