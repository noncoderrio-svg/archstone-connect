package com.archstone.connect.ui.design

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.theme.Crm

// ---------- Toasts ----------

/**
 * Toasts (web ToastProvider): a dark rounded card that pops up above the bottom bar, with an optional action
 * ("Undo", "Retry"). Errors in plain words. Screens post through [LocalSnackbar].
 */
@Composable
fun CrmToastHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data -> CrmToast(data) }
}

@Composable
private fun CrmToast(data: SnackbarData) {
    val c = Crm.colors
    val dark = crmDark()
    val bg = if (dark) c.surface2 else c.navTo
    val fg = if (dark) c.ink else androidx.compose.ui.graphics.Color.White
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().cardShadow(CrmShape.card, raised = true).clip(CrmShape.card).background(bg)
            .border(1.dp, if (dark) c.line else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.08f), CrmShape.card)
            .heightIn(min = 52.dp).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(data.visuals.message, style = CrmText.body, color = fg, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
        val action = data.visuals.actionLabel
        if (action != null) {
            Box(
                Modifier.heightIn(min = 48.dp).clip(CrmShape.button).clickable(role = Role.Button) { data.performAction() }.padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Text(action, style = CrmText.button, color = c.navAccent) }
        }
    }
}

// ---------- Empty and error states ----------

/** A friendly empty state (web Empty): an icon chip, a title and one plain line, then an optional action. */
@Composable
fun EmptyState(icon: ImageVector, title: String, line: String, modifier: Modifier = Modifier, t: Tone = Tone.Brand, action: (@Composable () -> Unit)? = null) {
    val p = tone(t)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(80.dp).clip(CircleShape).background(Brush.radialGradient(listOf(p.bg, p.bg.copy(alpha = 0.35f)))),
            contentAlignment = Alignment.Center,
        ) { IconChip(icon, t = t, size = ChipSize.Lg) }
        Text(title, style = CrmText.cardTitle, textAlign = TextAlign.Center, color = Crm.colors.ink)
        Text(line, style = CrmText.body, textAlign = TextAlign.Center, color = Crm.colors.muted)
        if (action != null) { Spacer(Modifier.height(4.dp)); action() }
    }
}

/** A whole list or page failed to load: say so plainly, with a retry. */
@Composable
fun ErrorState(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    EmptyState(Icons.Outlined.ErrorOutline, "Couldn't load this", message, modifier, t = Tone.Danger) {
        SecondaryButton(onClick = onRetry) { Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Try again") }
    }
}

/** An inline error line (web ErrorNote): danger-soft box, warning icon, optional "Try again". */
@Composable
fun ErrorNote(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) =
    NoteBox(text, Tone.Danger, Icons.Outlined.WarningAmber, modifier, if (onRetry != null) "Try again" else null, onRetry)

/** A heads-up note (web Notice): warn-soft box with a warning icon. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null) =
    NoteBox(text, Tone.Warn, Icons.Outlined.WarningAmber, modifier, actionLabel, onAction)

/** A good-news note: ok-soft box with a tick. */
@Composable
fun SuccessNote(text: String, modifier: Modifier = Modifier) = NoteBox(text, Tone.Ok, Icons.Outlined.CheckCircle, modifier, null, null)

/** An information note in the accent tone. */
@Composable
fun InfoNote(text: String, icon: ImageVector, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null) =
    NoteBox(text, Tone.Accent, icon, modifier, actionLabel, onAction)

@Composable
private fun NoteBox(text: String, t: Tone, icon: ImageVector, modifier: Modifier, actionLabel: String?, onAction: (() -> Unit)?) {
    val p = tone(t)
    Row(
        modifier.fillMaxWidth().clip(CrmShape.field).background(p.bg).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = p.fg)
        Spacer(Modifier.width(8.dp))
        Text(text, style = CrmText.body.copy(fontSize = CrmText.hint.fontSize.times(1.07f)), color = p.fg, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        if (actionLabel != null && onAction != null) {
            Box(Modifier.heightIn(min = 44.dp).clip(CrmShape.button).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Text(actionLabel, style = CrmText.button, color = p.fg)
            }
        }
    }
}

/** "You're offline" strip at the top of the app. */
@Composable
fun OfflineBanner(text: String = "You're offline. Showing what was loaded last.") {
    val c = Crm.colors
    Row(Modifier.fillMaxWidth().background(c.warnSoft).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp), tint = c.warnInk)
        Spacer(Modifier.width(10.dp))
        Text(text, style = CrmText.hint, color = c.warnInk)
    }
}

// ---------- Loading ----------

/** A shimmering placeholder block (web .skeleton: surface-2, 12dp corners, a slow pulse). */
@Composable
fun Skeleton(modifier: Modifier = Modifier, height: Dp = 16.dp, delayMs: Int = 0) {
    val t = rememberInfiniteTransition(label = "skeleton")
    val a by t.animateFloat(1f, 0.45f, infiniteRepeatable(tween(700, delayMillis = delayMs), RepeatMode.Reverse), label = "alpha")
    val bg = if (crmDark()) androidx.compose.ui.graphics.Color(0xFF262A33) else Crm.colors.line.copy(alpha = 0.7f)
    Box(modifier.height(height).alpha(a).clip(RoundedCornerShape(Radius.sm)).background(bg))
}

/** Placeholders shaped like list rows with an avatar, inside cards. */
@Composable
fun SkeletonCards(count: Int = 6, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(count) { i ->
            CrmCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Skeleton(Modifier.size(44.dp).clip(CircleShape), 44.dp, i * 80)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Skeleton(Modifier.fillMaxWidth(0.55f), 14.dp, i * 80)
                        Skeleton(Modifier.fillMaxWidth(0.8f), 11.dp, i * 80)
                        Skeleton(Modifier.fillMaxWidth(0.35f), 11.dp, i * 80)
                    }
                }
            }
        }
    }
}

/** Placeholder stat tiles, two per row (web Skeleton kind="tiles"). */
@Composable
fun SkeletonTiles(count: Int = 4, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        (0 until count).chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { i -> Skeleton(Modifier.weight(1f), 84.dp, i * 120) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A spinner in the middle of the space. Prefer skeletons for lists and pages. */
@Composable
fun CenteredLoading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Crm.colors.brand) }
}

/** A small spinner with a word, for sheets and small cards (web InlineLoader). */
@Composable
fun InlineLoader(label: String = "Loading") {
    Row(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Crm.colors.muted)
        Spacer(Modifier.width(8.dp))
        Text(label, style = CrmText.hint, color = Crm.colors.muted)
    }
}
