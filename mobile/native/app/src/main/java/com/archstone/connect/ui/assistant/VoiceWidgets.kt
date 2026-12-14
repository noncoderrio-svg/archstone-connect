package com.archstone.connect.ui.assistant

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SecondaryButton
import com.archstone.connect.ui.design.brandGradient
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.voice.SpokenNumbers
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

/**
 * The big mic: tap to talk (stops by itself after the admin's silence time), hold to talk (stops when the finger
 * lifts), slide left while holding to cancel. A ring around it follows the sound level. Haptic on start and stop.
 */
@Composable
fun MicButton(
    active: Boolean,
    level: Float,
    onTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 56.dp,
) {
    val c = Crm.colors
    val haptics = LocalHapticFeedback.current
    val cancelPx = with(LocalDensity.current) { 96.dp.toPx() }
    val tap by rememberUpdatedState(onTap)
    val holdStart by rememberUpdatedState(onHoldStart)
    val holdEnd by rememberUpdatedState(onHoldEnd)
    val cancel by rememberUpdatedState(onCancel)
    val isActive by rememberUpdatedState(active)
    var drag by remember { mutableFloatStateOf(0f) }
    val ring by animateFloatAsState(if (active) 1f + level.coerceIn(0f, 1f) * 0.45f else 1f, tween(90), label = "ring")
    val label = stringResource(if (active) R.string.voice_mic_stop else R.string.voice_mic_ask)
    val hint = stringResource(R.string.voice_tap_or_hold)

    Box(modifier.size(size + 16.dp), contentAlignment = Alignment.Center) {
        if (active) {
            Box(Modifier.size(size).scale(ring).clip(CircleShape).background(c.danger.copy(alpha = 0.18f)))
        }
        Box(
            Modifier.size(size)
                .graphicsLayer { translationX = drag.coerceIn(-cancelPx * 1.3f, 0f) }
                .clip(CircleShape)
                .background(if (active) androidx.compose.ui.graphics.SolidColor(c.danger) else brandGradient())
                .semantics {
                    contentDescription = label
                    stateDescription = hint
                    role = Role.Button
                    onClick(label) { tap(); true }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        drag = 0f
                        val up = withTimeoutOrNull(HOLD_MS) { waitForUpOrCancellation() }
                        if (up != null) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            tap()
                            return@awaitEachGesture
                        }
                        if (isActive) { waitForUpOrCancellation(); return@awaitEachGesture }
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        holdStart()
                        var cancelled = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            drag = ch.position.x - down.position.x
                            cancelled = drag < -cancelPx
                            if (!ch.pressed) break
                        }
                        drag = 0f
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (cancelled) cancel() else holdEnd()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (active) Icons.Outlined.Stop else Icons.Outlined.Mic, null, tint = c.onBrand, modifier = Modifier.size(size * 0.48f))
        }
    }
}

private const val HOLD_MS = 350L

/** A live waveform: the last few sound levels as rounded bars. */
@Composable
fun LevelMeter(level: Float, modifier: Modifier = Modifier, bars: Int = 28, color: Color = Crm.colors.brand) {
    // Starts from the current level shaped like a voice (not a flat line), then scrolls with each new level.
    val history = remember { mutableStateListOf<Float>().apply { repeat(bars) { i -> add(level.coerceIn(0f, 1f) * (0.45f + 0.55f * abs(sin(i * 0.7f)))) } } }
    LaunchedEffect(level) {
        history.removeAt(0)
        history.add(level.coerceIn(0f, 1f))
    }
    val shown = history
    val desc = stringResource(R.string.voice_level)
    Canvas(modifier.fillMaxWidth().height(44.dp).semantics { contentDescription = desc }) {
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (bars - 1)) / bars
        shown.forEachIndexed { i, v ->
            val h = (size.height * (0.12f + 0.88f * v)).coerceAtMost(size.height)
            drawRoundRect(
                color = color.copy(alpha = 0.35f + 0.65f * v),
                topLeft = Offset(i * (w + gap), (size.height - h) / 2),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2, w / 2),
            )
        }
    }
}

/**
 * The listening panel: what is being heard (live words), the level meter, the silence countdown, and Done / Cancel.
 * Swipe it sideways to cancel.
 */
@Composable
fun VoiceListeningCard(ui: AssistantUi, done: () -> Unit, cancel: () -> Unit) {
    val c = Crm.colors
    val forAnswer = ui.phase == Phase.AwaitingAnswer
    var offset by remember { mutableFloatStateOf(0f) }
    val limit = with(LocalDensity.current) { 120.dp.toPx() }
    val pulse = rememberInfiniteTransition(label = "mic").animateFloat(1f, 1.08f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "scale")
    CrmCard(
        Modifier.fillMaxWidth()
            .graphicsLayer { translationX = offset; alpha = 1f - (abs(offset) / (limit * 2)).coerceIn(0f, 0.6f) }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { if (abs(offset) > limit) cancel(); offset = 0f },
                    onDragCancel = { offset = 0f },
                ) { _, d -> offset += d }
            },
        tone = Tone.Brand,
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).scale(pulse.value).clip(CircleShape).background(c.danger))
                Text(stringResource(R.string.voice_listening), style = CrmText.label, color = c.brandInk)
                val left = ui.countdownMs
                if (left != null && !ui.holding) {
                    Pill(stringResource(R.string.voice_stops_in, ceil(left / 1000.0).toInt().coerceAtLeast(0)), Tone.Warn)
                }
            }
            Spacer(Modifier.height(10.dp))
            LevelMeter(ui.level)
            Spacer(Modifier.height(10.dp))
            Text(
                ui.partial.ifBlank {
                    stringResource(
                        when {
                            forAnswer -> R.string.voice_answer_hint
                            ui.holding -> R.string.voice_holding_hint
                            else -> R.string.voice_listening_hint
                        },
                    )
                },
                style = CrmText.body, color = if (ui.partial.isBlank()) c.muted else c.ink, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.voice_swipe_cancel), style = CrmText.hint, color = c.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(stringResource(R.string.voice_cancel), cancel)
                if (!ui.holding) SecondaryButton(done) { Text(stringResource(R.string.voice_done)) }
            }
        }
    }
}

/**
 * A spoken question that would change data, shown for editing before it is sent. The server still makes a card that
 * needs a Yes, so nothing changes from here.
 */
@Composable
fun ReviewCard(words: String, send: (String) -> Unit, again: () -> Unit, cancel: () -> Unit) {
    val c = Crm.colors
    var text by remember(words) { mutableStateOf(words) }
    val runs = remember(text) { SpokenNumbers.digitRuns(text) }
    CrmCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(Icons.Outlined.Edit, t = Tone.Warn, size = ChipSize.Sm)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.voice_review_title), style = CrmText.rowTitle, color = c.ink)
                    Text(stringResource(R.string.voice_review_line), style = CrmText.hint, color = c.muted)
                }
            }
            Spacer(Modifier.height(10.dp))
            CrmTextField(value = text, onValueChange = { text = it.take(4000) }, label = "Your words", singleLine = false, maxLines = 5)
            if (runs.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.voice_numbers_heard, runs.joinToString(", ")), style = CrmText.hint, color = c.muted)
            }
            Spacer(Modifier.height(10.dp))
            BigButton(stringResource(R.string.voice_review_send), { send(text) }, enabled = text.isNotBlank())
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                GhostButton(stringResource(R.string.voice_review_again), again, icon = Icons.Outlined.Mic)
                GhostButton(stringResource(R.string.voice_cancel), cancel)
            }
        }
    }
}
