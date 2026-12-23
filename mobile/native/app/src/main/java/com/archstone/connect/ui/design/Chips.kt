package com.archstone.connect.ui.design

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CopyAll
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadFlags
import com.archstone.connect.ui.theme.Crm

/**
 * A soft status pill (web Badge): tone background, ink text, an optional dot or icon.
 * Tappable when [onClick] is given (the row around it supplies the 48dp target).
 */
@Composable
fun Pill(
    text: String,
    t: Tone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    dot: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: ImageVector? = null,
) {
    val p = tone(t)
    // A pill you can tap to change (stage, temperature) gets a firmer border, more height and a trailing cue.
    val changeable = onClick != null && trailing != null
    Row(
        modifier.clip(CrmShape.chip).background(p.bg)
            .then(if (changeable) Modifier.border(1.dp, p.dot.copy(alpha = 0.55f), CrmShape.chip) else Modifier)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .then(if (changeable) Modifier.heightIn(min = 40.dp) else Modifier)
            .padding(start = if (changeable) 12.dp else 9.dp, end = if (changeable) 8.dp else 9.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) { Box(Modifier.size(6.dp).clip(CircleShape).background(p.dot)); Spacer(Modifier.width(5.dp)) }
        if (icon != null) { Icon(icon, null, Modifier.size(13.dp), tint = p.fg); Spacer(Modifier.width(4.dp)) }
        Text(text, style = if (changeable) CrmText.label else CrmText.badge, color = p.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) { Spacer(Modifier.width(2.dp)); Icon(trailing, null, Modifier.size(18.dp), tint = p.fg) }
    }
}

/** A small grey count, as beside card titles and tabs (web .num rounded-full bg-surface-2). */
@Composable
fun CountPill(count: Int, modifier: Modifier = Modifier, alert: Boolean = false, selected: Boolean = false) {
    val c = Crm.colors
    val bg = when { alert -> c.dangerSoft; selected -> c.brandSoft; else -> c.surface2 }
    val fg = when { alert -> c.dangerInk; selected -> c.brandInk; else -> c.body }
    Text(count.toString(), style = CrmText.count, color = fg, modifier = modifier.clip(CrmShape.chip).background(bg).padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
fun StageChip(stage: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) =
    Pill(stage, Domain.stageTone(stage), modifier, dot = true, onClick = onClick, trailing = if (onClick != null) Icons.Outlined.ExpandMore else null)

/**
 * A lead's temperature, icons over words (3.0): Hot is a flickering flame with the lead's heat score (0–100) beside
 * it, Warm a sun, Cold a snowflake. Screen readers still hear "Hot lead, heat 92".
 */
@Composable
fun TemperatureChip(t: String?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, score: Int? = null) {
    if (t.isNullOrEmpty()) {
        if (onClick != null) Pill("Set temperature", Tone.Slate, modifier, onClick = onClick, trailing = Icons.Outlined.ExpandMore)
        return
    }
    val trailing = if (onClick != null) Icons.Outlined.ExpandMore else null
    when (t) {
        "Hot" -> FireChip(score, modifier, onClick, trailing)
        "Warm" -> Pill(t, Domain.temperatureTone(t), modifier, icon = Icons.Outlined.WbSunny, onClick = onClick, trailing = trailing)
        "Cold" -> Pill(t, Domain.temperatureTone(t), modifier, icon = Icons.Outlined.AcUnit, onClick = onClick, trailing = trailing)
        else -> Pill(t, Domain.temperatureTone(t), modifier, onClick = onClick, trailing = trailing)
    }
}

/** The Hot tag: a coral flame that flickers (still when animations are off) and the heat score, if known. */
@Composable
private fun FireChip(score: Int?, modifier: Modifier, onClick: (() -> Unit)?, trailing: ImageVector?) {
    val c = Crm.colors
    val still = reducedMotion()
    val flicker = if (still) null else rememberInfiniteTransition(label = "fire")
    val s = flicker?.animateFloat(1f, 1.14f, infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "fireScale")
    val r = flicker?.animateFloat(-5f, 5f, infiniteRepeatable(tween(820, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "fireTilt")
    val heat = score?.coerceIn(0, 100)
    val said = if (heat != null) "Hot lead, heat $heat" else "Hot lead"
    Row(
        modifier.clip(CrmShape.chip).background(c.brand2.copy(alpha = 0.16f))
            .then(if (onClick != null) Modifier.border(1.dp, c.brand2.copy(alpha = 0.55f), CrmShape.chip) else Modifier)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "Change temperature", onClick = onClick).heightIn(min = 40.dp) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = said }
            .padding(start = 7.dp, end = if (trailing != null) 8.dp else 9.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.LocalFireDepartment, null,
            Modifier.size(15.dp).graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 0.9f)
                scaleX = s?.value ?: 1f; scaleY = s?.value ?: 1f; rotationZ = r?.value ?: 0f
            },
            tint = c.brand2,
        )
        if (heat != null) { Spacer(Modifier.width(3.dp)); Text(heat.toString(), style = CrmText.badge.copy(fontWeight = FontWeight.ExtraBold, fontFeatureSettings = "tnum"), color = c.brandInk, maxLines = 1) }
        if (trailing != null) { Spacer(Modifier.width(2.dp)); Icon(trailing, null, Modifier.size(18.dp), tint = c.brandInk) }
    }
}

/** Labels (coloured from the CRM directory), then the warning tags (Enquired again, Possible duplicate, Several callers). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagRow(
    labels: List<String>,
    flags: LeadFlags?,
    labelColors: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
    onTag: ((String) -> Unit)? = null,
) {
    val tags = Domain.flagTags(flags)
    if (labels.isEmpty() && tags.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEach { Pill(it, Domain.labelTone(labelColors[it])) }
        tags.forEach { tag ->
            val icon = when (tag.kind) { "repeat" -> Icons.Outlined.Repeat; "duplicate" -> Icons.Outlined.CopyAll; else -> Icons.Outlined.Groups }
            Pill(tag.text, tag.tone, icon = icon, onClick = onTag?.let { { it(tag.kind) } })
        }
    }
}

/**
 * A filter chip you can press (web .chip / .chip-on): 44dp tall, surface with a hairline, and when on the brand-soft
 * fill with bolder brand ink. [count] shows a small number; [onRemove] adds a close button.
 */
@Composable
fun CrmChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    count: Int? = null,
    onRemove: (() -> Unit)? = null,
) {
    val c = Crm.colors
    val bg = if (selected) c.brandSoft else c.surface
    val fg = if (selected) c.brandInk else c.body
    val press = remember { MutableInteractionSource() }
    Row(
        modifier.heightIn(min = 44.dp).pressScale(press).clip(CrmShape.chip).background(bg)
            .then(if (selected) Modifier else Modifier.border(1.dp, c.line, CrmShape.chip))
            .focusRing(press, CrmShape.chip)
            .semantics { this.selected = selected }
            .clickable(press, LocalIndication.current, role = Role.Tab, onClick = onClick)
            .padding(start = 12.dp, end = if (onRemove != null) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(16.dp), tint = fg); Spacer(Modifier.width(6.dp)) }
        Text(text, style = if (selected) CrmText.chip.copy(fontWeight = FontWeight.SemiBold) else CrmText.chip, color = fg, maxLines = 1)
        if (count != null) { Spacer(Modifier.width(6.dp)); Text(count.toString(), style = CrmText.count, color = fg) }
        if (onRemove != null) {
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Remove", onClick = onRemove), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Close, "Remove", Modifier.size(14.dp), tint = fg)
            }
        }
    }
}

/** A row of chips that scrolls sideways, with the page's side padding. */
@Composable
fun ChipRow(modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues(horizontal = Space.page), content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
