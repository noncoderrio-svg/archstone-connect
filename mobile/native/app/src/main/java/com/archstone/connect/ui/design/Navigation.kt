package com.archstone.connect.ui.design

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.archstone.connect.ui.theme.Crm

/**
 * The top bar of a pushed screen: the page colour, bold title, icon actions and a faint edge under it.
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
    Column(modifier.fillMaxWidth().background(c.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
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
 * The phone tab bar: a floating bar where a soft pill slides under the open tab. It stays quiet (no gradient), so the
 * screen's own main button is the loudest thing in view. Every item is a full touch target, a light haptic on change.
 */
@Composable
fun CrmBottomBar(items: List<NavItem>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    val haptics = LocalHapticFeedback.current
    val index = items.indexOfFirst { it.route == selected }
    val at = animateFloatAsState(index.coerceAtLeast(0).toFloat(), tween(Motion.slow, easing = Motion.out), label = "tab")
    val pill = c.brandSoft
    // One label size for every tab: as big as the phone's font asks, but "Follow-ups" must fit its slot (about 5.9 times its size).
    val scale = LocalDensity.current.fontScale
    val slot = (LocalConfiguration.current.screenWidthDp - 28f) / items.size.coerceAtLeast(1)
    val labelSize = (minOf(12f * scale, slot / 5.9f) / scale).sp
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(start = 10.dp, end = 10.dp, bottom = 8.dp, top = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().height(66.dp).cardShadow(CrmShape.band, raised = true).clip(CrmShape.band)
                .background(c.surface).border(1.dp, cardBorder(), CrmShape.band).padding(4.dp)
                .drawBehind {
                    if (index >= 0) {
                        val w = size.width / items.size
                        val gap = 2.dp.toPx()
                        drawRoundRect(pill, Offset(w * at.value + gap, 0f), Size(w - 2 * gap, size.height), CornerRadius(20.dp.toPx()))
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val on = item.route == selected
                val ink by animateColorAsState(if (on) c.brandInk else c.muted, tween(Motion.base), label = "ink")
                val press = remember { MutableInteractionSource() }
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(CrmShape.card).focusRing(press, CrmShape.card)
                        .semantics { this.selected = on }
                        .clickable(press, LocalIndication.current, role = Role.Tab) { if (!on) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(item.route) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(Modifier.pressScale(press, 0.92f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Icon(if (on) item.selectedIcon else item.icon, null, Modifier.size(24.dp), tint = ink)
                            if (item.badge > 0) CountBadge(item.badge, Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-6).dp))
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            item.label, style = CrmText.badge.copy(fontSize = labelSize, lineHeight = labelSize * 1.25f, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium),
                            color = ink, maxLines = 1, softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The round floating action (+ or the AI mic), 56dp: a raised neutral disc with a brand icon, so it never competes
 * with the screen's main button. The shell hides it while a list scrolls down.
 */
@Composable
fun CrmFab(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    val haptics = LocalHapticFeedback.current
    val press = remember { MutableInteractionSource() }
    val round = androidx.compose.foundation.shape.CircleShape
    Box(
        modifier.size(56.dp).pressScale(press, 0.92f).cardShadow(round, raised = true).clip(round)
            .background(if (crmDark()) mix(c.ink, 0.14f, c.surface) else c.surface).border(1.dp, cardBorder(), round).focusRing(press, round)
            .clickable(press, LocalIndication.current, role = Role.Button, onClickLabel = label) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(26.dp), tint = c.brandInk) }
}

/** One tab of [CrmTabs]. */
data class TabItem(val label: String, val count: Int? = null, val alert: Boolean = false)

/**
 * Tabs as a sideways-scrolling row of pills (web phone stage tabs): the chosen one is brand-soft with bold ink and a
 * count bubble, the rest are surface chips. 44dp tall.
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
            val press = remember { MutableInteractionSource() }
            Row(
                Modifier.heightIn(min = 44.dp).pressScale(press).clip(CrmShape.chip)
                    .then(if (on) Modifier.background(c.brandSoft) else Modifier.background(c.surface).border(1.dp, c.line, CrmShape.chip))
                    .focusRing(press, CrmShape.chip)
                    .semantics { this.selected = on }
                    .clickable(press, LocalIndication.current, role = Role.Tab) { onSelect(i) }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(t.label, style = CrmText.chip.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium), color = if (on) c.brandInk else c.body, maxLines = 1)
                if (t.count != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        t.count.toString(), style = CrmText.count,
                        color = if (t.alert) c.dangerInk else if (on) c.brandInk else c.body,
                        modifier = Modifier.clip(CrmShape.chip).background(if (t.alert) c.dangerSoft else if (on) c.surface.copy(alpha = 0.6f) else c.surface2).padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/**
 * Underlined tabs for sections inside a page (web Tabs: a line grows under the chosen tab). Each tab is as wide as its
 * name needs; on a small phone with large text all names step down together, so none is shortened.
 */
@Composable
fun CrmUnderlineTabs(tabs: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Crm.colors
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val bold = CrmText.body.copy(fontWeight = FontWeight.SemiBold)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val names = remember(tabs.map { it.label }, density, bold) { tabs.map { with(density) { measurer.measure(it.label, bold, maxLines = 1).size.width.toDp().value } } }
        // Room that is not the name: the gap at each side, and the count with its space.
        val rest = tabs.map { t -> 8f + if (t.count != null) 14f + 9f * density.fontScale * t.count.toString().length.coerceAtMost(3) + 6f else 0f }
        val fit = ((maxWidth.value - rest.sum()) / names.sum().coerceAtLeast(1f)).coerceIn(0.7f, 1f)
        val style = CrmText.body.copy(fontSize = CrmText.body.fontSize * (if (fit < 1f) fit * 0.99f else 1f))
        Column {
            Row(Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { i, t ->
                    val on = i == selected
                    val bar = animateFloatAsState(if (on) 1f else 0f, tween(Motion.base, easing = Motion.out), label = "ink")
                    Column(
                        Modifier.weight(names[i] * fit + rest[i]).heightIn(min = 48.dp).semantics { this.selected = on }.clickable(role = Role.Tab) { onSelect(i) }.padding(horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            FitText(t.label, Modifier.weight(1f, fill = false), style.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), if (on) c.ink else c.muted)
                            if (t.count != null) { Spacer(Modifier.width(6.dp)); CountPill(t.count, alert = t.alert) }
                        }
                        Box(Modifier.fillMaxWidth(0.7f).height(3.dp).graphicsLayer { scaleX = bar.value; alpha = bar.value }.clip(CrmShape.chip).background(c.brand))
                    }
                }
            }
            Hairline()
        }
    }
}
