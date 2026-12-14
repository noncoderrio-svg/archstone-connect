package com.archstone.connect.ui.design

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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

/** The soft card shadow (web --shadow-card): a hairline plus a long, faint drop. */
@Composable
fun Modifier.cardShadow(shape: Shape = CrmShape.card, raised: Boolean = false): Modifier {
    val ink = if (crmDark()) Color.Black else Crm.colors.ink
    return this.shadow(if (raised) 10.dp else 5.dp, shape, clip = false, ambientColor = ink.copy(alpha = if (crmDark()) 0.3f else 0.05f), spotColor = ink.copy(alpha = if (crmDark()) 0.6f else 0.16f))
}

/**
 * The app's card (web .card): surface colour, a hairline border tinted by the brand, 16dp corners, a faint warm wash
 * from the top and a soft shadow. Tappable when [onClick] is given. [tone] adds the web's card-accent: a thin glowing
 * line along the top and a wash of that colour in the corner.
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
    val wash = if (crmDark()) Color.White.copy(alpha = 0.025f) else c.brand.copy(alpha = 0.03f)
    val accent = tone?.let { tone(it).dot }
    Box(
        modifier.fillMaxWidth()
            .cardShadow(shape)
            .clip(shape)
            .background(c.surface)
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(wash, Color.Transparent), endY = 120.dp.toPx()))
                if (accent != null) {
                    drawRect(Brush.radialGradient(listOf(accent.copy(alpha = 0.07f), Color.Transparent), center = Offset.Zero, radius = 260.dp.toPx()))
                    val inset = 20.dp.toPx()
                    drawLine(
                        Brush.horizontalGradient(listOf(Color.Transparent, accent, Color.Transparent), startX = inset, endX = size.width - inset),
                        Offset(inset, 1f), Offset(size.width - inset, 1f), 2.dp.toPx(),
                    )
                }
            }
            .border(BorderStroke(1.dp, cardBorder()), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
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

/** A coloured square holding an icon (web .icon-chip / .icon-chip-solid). */
@Composable
fun IconChip(icon: ImageVector, modifier: Modifier = Modifier, t: Tone = Tone.Brand, size: ChipSize = ChipSize.Md, solid: Boolean = false) {
    val p = tone(t)
    val c = Crm.colors
    val shape = RoundedCornerShape(size.radius)
    val fill = if (solid) {
        if (crmDark()) Brush.linearGradient(listOf(p.dot, mix(p.dot, 0.7f, Color.Black))) else Brush.linearGradient(listOf(mix(p.dot, 0.68f, Color.White), p.dot))
    } else Brush.linearGradient(listOf(mix(p.dot, 0.2f, c.surface), p.bg))
    Box(
        modifier.size(size.box).clip(shape).background(fill).border(1.dp, p.dot.copy(alpha = if (solid) 0f else 0.16f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size.icon), tint = if (solid) c.surface else p.fg)
    }
}

/**
 * The header band on main pages (web PageHeader band): a soft brand wash, the blueprint grid and the skyline on the
 * right, with an optional solid icon chip, a title, a subtitle and actions under it.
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
    val shape = CrmShape.band
    Box(
        modifier.fillMaxWidth().cardShadow(shape).clip(shape).background(c.surface)
            .background(Brush.linearGradient(listOf(c.brand.copy(alpha = 0.11f), Color.Transparent, c.gold.copy(alpha = 0.10f))))
            .drawBehind { blueprintGrid(c.brand.copy(alpha = 0.09f), 26.dp.toPx()) }
            .border(1.dp, mix(c.brand, 0.16f, c.line), shape),
    ) {
        // The skyline sits in the right ~third only, bottom-aligned and capped in height, and is softened, so it never
        // draws behind the title or a long subtitle on a narrow phone (it used to start 120dp in, under the words).
        Box(Modifier.matchParentSize()) {
            Skyline(
                Modifier.align(Alignment.BottomEnd).fillMaxWidth(0.32f).heightIn(max = 56.dp).fillMaxHeight()
                    .graphicsLayer { alpha = 0.4f },
                light = false,
            )
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) { IconChip(icon, t = iconTone, size = ChipSize.Md, solid = true); Spacer(Modifier.width(10.dp)) }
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
}

/**
 * The greeting banner (web .banner): brand banner gradient, blueprint grid, a soft glow and the light skyline, white
 * text. Used for the home "My day" header and the hero stat. [shape] defaults to a card; pass a bottom-only rounded
 * shape for a full-bleed header.
 */
@Composable
fun HeroBanner(
    modifier: Modifier = Modifier,
    shape: Shape = CrmShape.band,
    padding: PaddingValues = PaddingValues(20.dp),
    skyline: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier.fillMaxWidth().clip(shape).background(bannerGradient())
            .drawBehind {
                blueprintGrid(Color.White.copy(alpha = 0.07f), 28.dp.toPx())
                drawCircle(
                    Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), center = Offset(size.width * 0.95f, size.height * 0.1f), radius = size.width * 0.55f),
                    radius = size.width * 0.55f, center = Offset(size.width * 0.95f, size.height * 0.1f),
                )
            },
    ) {
        if (skyline) Skyline(Modifier.matchParentSize().padding(top = 40.dp, start = 60.dp).fillMaxHeight(), light = true)
        Box(Modifier.padding(padding)) { content() }
    }
}

/** A hairline between rows (web border-line). */
@Composable
fun Hairline(modifier: Modifier = Modifier, inset: Dp = 0.dp) {
    Box(modifier.fillMaxWidth().padding(start = inset).height(1.dp).background(Crm.colors.line))
}

/** The page background: the web's warm bg with a faint brand glow top-right and gold bottom-left. */
@Composable
fun PageBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val c = Crm.colors
    Box(
        modifier.fillMaxSize().background(c.bg).drawBehind {
            drawCircle(
                Brush.radialGradient(listOf(c.brand.copy(alpha = 0.08f), Color.Transparent), center = Offset(size.width * 0.9f, -size.height * 0.05f), radius = size.width * 1.1f),
                radius = size.width * 1.1f, center = Offset(size.width * 0.9f, -size.height * 0.05f),
            )
            drawCircle(
                Brush.radialGradient(listOf(c.gold.copy(alpha = 0.07f), Color.Transparent), center = Offset(-size.width * 0.1f, size.height * 1.05f), radius = size.width),
                radius = size.width, center = Offset(-size.width * 0.1f, size.height * 1.05f),
            )
        },
        content = content,
    )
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
                glow(c.brand, 0.1f, 0.05f, 0.62f, 0.55f)
                glow(c.bannerTo, 0.95f, 0.95f, 0.6f, 0.6f)
                glow(c.brandStrong, 0.55f, 0.5f, 0.32f, 0.22f)
            },
        content = content,
    )
}

/** A frosted card on the aurora (web .glass): surface at 92%, a light rim, a deep soft shadow. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(20.dp), content: @Composable ColumnScope.() -> Unit) {
    val c = Crm.colors
    Column(
        modifier.fillMaxWidth().cardShadow(CrmShape.band, raised = true).clip(CrmShape.band)
            .background(c.surface.copy(alpha = 0.94f))
            .border(1.dp, Color.White.copy(alpha = if (crmDark()) 0.1f else 0.35f), CrmShape.band)
            .padding(padding),
        content = content,
    )
}
