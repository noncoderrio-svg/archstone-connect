package com.archstone.connect.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.ui.theme.Crm

/**
 * The top bar of a pushed screen (web phone header: frosted surface, bold title, icon actions, hairline under it).
 * Handles the status bar inset itself.
 */
@Composable
fun CrmTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = Crm.colors
    Column(modifier.fillMaxWidth().background(c.surface.copy(alpha = 0.96f)).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconAction(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack, tint = c.ink) else Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text(title, style = CrmText.barTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) Text(subtitle, style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            actions()
        }
        Hairline()
    }
}

/** One destination of the bottom bar. */
data class NavItem(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector = icon, val badge: Int = 0)

/**
 * The phone tab bar (web: a floating frosted bar; the open tab is a brand-gradient pill with white text). 64dp tall,
 * every item a full touch target, a light haptic on change.
 */
@Composable
fun CrmBottomBar(items: List<NavItem>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    val haptics = LocalHapticFeedback.current
    Box(modifier.fillMaxWidth().background(c.bg.copy(alpha = 0f)).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 8.dp, top = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().height(68.dp).cardShadow(CrmShape.band, raised = true).clip(CrmShape.band)
                .background(c.surface).border(1.dp, cardBorder(), CrmShape.band).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val on = item.route == selected
                val ink by animateColorAsState(if (on) c.onBrand else c.muted, tween(Motion.base), label = "ink")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(CrmShape.bigButton)
                        .then(if (on) Modifier.background(brandGradient()) else Modifier)
                        .semantics { this.selected = on }
                        .clickable(role = Role.Tab) { if (!on) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(item.route) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Icon(if (on) item.selectedIcon else item.icon, null, Modifier.size(22.dp), tint = ink)
                            if (item.badge > 0) CountBadge(item.badge, Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-6).dp))
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(item.label, style = CrmText.badge.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = ink, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** The round floating action (the AI mic): brand gradient, 60dp, soft brand glow. */
@Composable
fun CrmFab(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    Box(
        modifier.size(60.dp).cardShadow(androidx.compose.foundation.shape.CircleShape, raised = true).clip(androidx.compose.foundation.shape.CircleShape)
            .background(brandGradient())
            .clickable(role = Role.Button, onClickLabel = label) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(26.dp), tint = Crm.colors.onBrand) }
}

/** One tab of [CrmTabs]. */
data class TabItem(val label: String, val count: Int? = null, val alert: Boolean = false)

/**
 * Tabs as a sideways-scrolling row of pills (web phone stage tabs): the chosen one is the brand gradient with a count
 * bubble, the rest are surface chips. 44dp tall.
 */
@Composable
fun CrmTabs(tabs: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tabs.forEachIndexed { i, t ->
            val on = i == selected
            Row(
                Modifier.heightIn(min = 44.dp).clip(CrmShape.chip)
                    .then(if (on) Modifier.background(brandGradient()) else Modifier.background(c.surface).border(1.dp, c.line, CrmShape.chip))
                    .semantics { this.selected = on }
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(t.label, style = CrmText.chip.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = if (on) c.onBrand else c.body, maxLines = 1)
                if (t.count != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        t.count.toString(), style = CrmText.count,
                        color = if (on) c.onBrand else if (t.alert) c.dangerInk else c.body,
                        modifier = Modifier.clip(CrmShape.chip).background(if (on) Color.White.copy(alpha = 0.22f) else if (t.alert) c.dangerSoft else c.surface2).padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/** Underlined tabs for sections inside a page (web Tabs: a gradient line slides under the chosen tab). */
@Composable
fun CrmUnderlineTabs(tabs: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            tabs.forEachIndexed { i, t ->
                val on = i == selected
                val bar by animateDpAsState(if (on) 3.dp else 0.dp, tween(Motion.base, easing = Motion.out), label = "ink")
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = on }.clickable(role = Role.Tab) { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t.label, style = CrmText.body.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = if (on) c.ink else c.muted, maxLines = 1)
                        if (t.count != null) { Spacer(Modifier.width(6.dp)); CountPill(t.count, alert = t.alert) }
                    }
                    Box(Modifier.fillMaxWidth(0.7f).height(bar).clip(CrmShape.chip).background(brandGradient()))
                }
            }
        }
        Hairline()
    }
}
