package com.archstone.connect.ui.design

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/** The soft card shadow, light mode only: on the dark ground depth comes from the surface step ([raised] keeps one). */
@Composable
fun Modifier.cardShadow(shape: Shape = CrmShape.card, raised: Boolean = false): Modifier {
    val dark = crmDark()
    if (dark && !raised) return this
    val ink = if (dark) Color.Black else Crm.colors.ink
    return this.shadow(if (raised) 10.dp else 3.dp, shape, clip = false, ambientColor = ink.copy(alpha = if (dark) 0.3f else 0.05f), spotColor = ink.copy(alpha = if (dark) 0.6f else 0.16f))
}

/**
 * The app's card: a flat surface one step above the page, 20dp corners, a barely visible edge and a soft shadow in
 * light mode. Tappable when [onClick] is given (it gives a little under the finger). [tone] tints the whole surface
 * very lightly; use it only when the colour means something.
 */
@Composable
fun CrmCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(16.dp),
    tone: Tone? = null,
    shape: Shape = CrmShape.card,
    content: @Composable () -> Unit,
) {
    val c = Crm.colors
    val fill = tone?.let { mix(tone(it).dot, if (crmDark()) 0.08f else 0.05f, c.surface) } ?: c.surface
    val press = remember { MutableInteractionSource() }
    Box(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.pressScale(press, 0.985f) else Modifier)
            .cardShadow(shape)
            .clip(shape)
            .background(fill)
            .border(1.dp, cardBorder(), shape)
            .then(if (onClick != null) Modifier.focusRing(press, shape).clickable(press, LocalIndication.current, onClick = onClick) else Modifier)
            .padding(padding),
    ) { content() }
}

/** A card holding a header and rows edge to edge (web Card + CardHeader + list). */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTone: Tone = Tone.Brand,
    hint: String? = null,
    count: Int? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    tone: Tone? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    CrmCard(modifier, padding = PaddingValues(0.dp), tone = tone) {
        Column {
            CardHeader(title, icon = icon, iconTone = iconTone, hint = hint, count = count, action = action, onAction = onAction)
            content()
        }
    }
}

/** Sizes of [IconChip] (web CHIP_SIZE). */
enum class ChipSize(val box: Dp, val icon: Dp, val radius: Dp) { Sm(32.dp, 16.dp, 10.dp), Md(40.dp, 20.dp, 12.dp), Lg(48.dp, 24.dp, 14.dp) }

/** A softly coloured square holding an icon; [solid] fills it with the strong colour. */
@Composable
fun IconChip(icon: ImageVector, modifier: Modifier = Modifier, t: Tone = Tone.Brand, size: ChipSize = ChipSize.Md, solid: Boolean = false) {
    val p = tone(t)
    Box(
        modifier.size(size.box).clip(RoundedCornerShape(size.radius)).background(if (solid) p.dot else p.bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size.icon), tint = if (solid) Crm.colors.surface else p.fg)
    }
}

/**
 * The header of a main page: icon, title and one quiet line on the plain page, then its actions. No box and no art, so
 * the first thing that stands out is the work under it.
 */
@Composable
fun PageBand(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: Tone = Tone.Brand,
    meta: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val c = Crm.colors
    Column(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { IconChip(icon, t = iconTone, size = ChipSize.Md); Spacer(Modifier.width(12.dp)) }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = CrmText.pageTitle, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (meta != null) { Spacer(Modifier.width(8.dp)); meta() }
                }
                if (subtitle != null) Text(subtitle, style = CrmText.hint, color = c.muted)
            }
        }
        if (actions != null) actions()
    }
}

/**
 * A panel on the brand banner colours with white text ([heroInk]): the home greeting and the hero stat. [shape]
 * defaults to a card; pass a bottom-only rounded shape for a full-bleed header. [skyline] draws the city behind the
 * content, so switch it on only where nothing sits over the lower right part.
 */
@Composable
fun HeroBanner(
    modifier: Modifier = Modifier,
    shape: Shape = CrmShape.band,
    padding: PaddingValues = PaddingValues(20.dp),
    skyline: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.fillMaxWidth().clip(shape).background(bannerGradient())) {
        if (skyline) Skyline(Modifier.matchParentSize().padding(top = 40.dp, start = 60.dp).fillMaxHeight(), light = true)
        Box(Modifier.padding(padding)) { content() }
    }
}

/** A hairline between rows (web border-line). */
@Composable
fun Hairline(modifier: Modifier = Modifier, inset: Dp = 0.dp) {
    Box(modifier.fillMaxWidth().padding(start = inset).height(1.dp).background(cardBorder()))
}

/** The page background: one flat ground, so cards and numbers do the talking (and lists scroll without redrawing glows). */
@Composable
fun PageBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().background(Crm.colors.bg), content = content)
}

/** The sign-in backdrop (web .aurora): the dark menu gradient with slow brand-coloured glows. Still (no animation). */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val c = Crm.colors
    Box(
        modifier.fillMaxSize()
            .background(Brush.linearGradient(listOf(c.navFrom, c.navTo)))
            .drawBehind {
                fun glow(color: Color, x: Float, y: Float, r: Float, a: Float) = drawCircle(
                    Brush.radialGradient(listOf(color.copy(alpha = a), Color.Transparent), center = Offset(size.width * x, size.height * y), radius = size.maxDimension * r),
                    radius = size.maxDimension * r, center = Offset(size.width * x, size.height * y),
                )
                glow(c.brand, 0.1f, 0.05f, 0.62f, 0.42f)
                glow(c.bannerTo, 0.95f, 0.95f, 0.6f, 0.4f)
            },
        content = content,
    )
}

/** A frosted card on the aurora (web .glass): the card surface, a light rim, a deep soft shadow. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(20.dp), content: @Composable ColumnScope.() -> Unit) {
    val c = Crm.colors
    Column(
        modifier.fillMaxWidth().cardShadow(CrmShape.band, raised = true).clip(CrmShape.band)
            .background(c.surface)
            .border(1.dp, Color.White.copy(alpha = if (crmDark()) 0.1f else 0.35f), CrmShape.band)
            .padding(padding),
        content = content,
    )
}
