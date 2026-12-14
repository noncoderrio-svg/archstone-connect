package com.archstone.connect.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

/**
 * A heading between groups on a page (web SectionHeader: small, uppercase, muted) with an optional count and a
 * "See all" style action on the right.
 */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, count: Int? = null, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), style = CrmText.overline, color = Crm.colors.muted)
        if (count != null && count > 0) { Spacer(Modifier.width(8.dp)); CountPill(count) }
        Spacer(Modifier.weight(1f))
        if (action != null && onAction != null) MoreLink(action, onAction)
    }
}

/** A card's own header (web CardHeader): icon chip, title + count, a hint under it, and a "more" link. */
@Composable
fun CardHeader(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTone: Tone = Tone.Brand,
    hint: String? = null,
    count: Int? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { IconChip(icon, t = iconTone, size = ChipSize.Sm); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = CrmText.cardTitle, color = Crm.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (count != null) { Spacer(Modifier.width(8.dp)); CountPill(count) }
            }
            if (hint != null) Text(hint, style = CrmText.hint, color = Crm.colors.muted)
            // With a hint the action goes under it, so the title and hint keep the card's full width on a phone.
            if (hint != null && action != null && onAction != null) MoreLink(action, onAction, Modifier.offset(x = (-8).dp))
        }
        if (hint == null && action != null && onAction != null) MoreLink(action, onAction)
    }
}

/** "See all →" in the brand ink, 48dp tall. */
@Composable
fun MoreLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.heightIn(min = 48.dp).clip(CrmShape.button).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = CrmText.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = Crm.colors.brandInk)
        Spacer(Modifier.width(2.dp))
        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(15.dp), tint = Crm.colors.brandInk)
    }
}

/**
 * One row of a list (web tile-row): a leading slot (icon chip or avatar), a title, an optional line under it, a
 * trailing slot and a chevron when it opens something. 64dp+ tall. Put rows inside a [CrmCard] with [Hairline]s.
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: Tone = Tone.Brand,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    chevron: Boolean = false,
    titleColor: androidx.compose.ui.graphics.Color? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            leading != null -> { leading(); Spacer(Modifier.width(12.dp)) }
            icon != null -> { IconChip(icon, t = iconTone, size = ChipSize.Md); Spacer(Modifier.width(12.dp)) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = CrmText.rowTitle, color = titleColor ?: Crm.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = CrmText.hint, color = Crm.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
        if (chevron) { Spacer(Modifier.width(4.dp)); Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Crm.colors.muted) }
    }
}

/** A label/value line on a details card. */
@Composable
fun InfoRow(label: String, value: String?, modifier: Modifier = Modifier) {
    if (value.isNullOrBlank()) return
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.width(130.dp))
        Text(value, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
    }
}

/** Initials in a soft circle (web Avatar), tinted by [t]. */
@Composable
fun Avatar(name: String, t: Tone = Tone.Brand, size: Dp = 44.dp) {
    val p = tone(t)
    Box(
        Modifier.size(size).clip(CircleShape).background(Brush.linearGradient(listOf(mix(p.dot, 0.22f, Crm.colors.surface), p.bg))),
        contentAlignment = Alignment.Center,
    ) {
        Text(Domain.initials(name), style = if (size >= 56.dp) CrmText.barTitle else CrmText.cardTitle.copy(fontSize = CrmText.cardTitle.fontSize.times(0.9f)), color = p.fg)
    }
}
