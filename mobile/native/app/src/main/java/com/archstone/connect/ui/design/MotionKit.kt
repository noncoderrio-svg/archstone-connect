package com.archstone.connect.ui.design

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.archstone.connect.ui.theme.Crm

/*
 * The app's shared motion (3.1): press feedback, a short staggered entry and numbers that count up once. All of it
 * runs on graphicsLayer (nothing is measured again) and all of it is off when "Remove animations" is on.
 */

/** True when the person turned "Remove animations" on (animator duration scale 0). */
@Composable
fun reducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember { runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
}

/** Shrinks a touch while pressed. Give the same [source] to the clickable, and put this before clip and background. */
@Composable
fun Modifier.pressScale(source: InteractionSource, down: Float = 0.97f): Modifier {
    if (reducedMotion()) return this
    val pressed by source.collectIsPressedAsState()
    val s = animateFloatAsState(if (pressed) down else 1f, tween(Motion.fast, easing = Motion.out), label = "press")
    return graphicsLayer { scaleX = s.value; scaleY = s.value }
}

/** A clear outline while the control has keyboard or switch focus. Put it after the background. */
@Composable
fun Modifier.focusRing(source: InteractionSource, shape: Shape): Modifier {
    val focused by source.collectIsFocusedAsState()
    return if (focused) border(2.dp, Crm.colors.ink, shape) else this
}

/**
 * A short entry: fades in while rising 12dp, once. [index] staggers items of one group (35ms each, six steps at most).
 * It does not play again when the item scrolls back into a lazy list.
 */
@Composable
fun Modifier.enterMotion(index: Int = 0): Modifier {
    if (reducedMotion()) return this
    var played by rememberSaveable { mutableStateOf(false) }
    val k = remember { Animatable(if (played) 1f else 0f) }
    LaunchedEffect(Unit) {
        played = true
        if (k.value < 1f) k.animateTo(1f, tween(Motion.slow, delayMillis = index.coerceIn(0, 6) * 35, easing = Motion.out))
    }
    return graphicsLayer { alpha = k.value; translationY = (1f - k.value) * 12.dp.toPx() }
}

private val WHOLE_NUMBER = Regex("^(\\D*)(\\d{1,9})(\\D*)$")

/**
 * What a counting number shows at [k] (0..1): "38" and "68%" count, anything with more than one number in it
 * ("4.2 Cr", "1,204", "10:30") and zero show as they are.
 */
internal fun countUpText(value: String, k: Float): String {
    if (k >= 1f) return value
    val m = WHOLE_NUMBER.matchEntire(value) ?: return value
    val (before, digits, after) = m.destructured
    return before + (digits.toLong() * k.coerceAtLeast(0f)).toLong() + after
}

/** A big figure that counts up once when it first shows, then changes in place. Screen readers hear only the final value. */
@Composable
fun CountUpText(value: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val still = reducedMotion()
    var played by rememberSaveable { mutableStateOf(false) }
    val k = remember { Animatable(if (played || still) 1f else 0f) }
    LaunchedEffect(Unit) {
        played = true
        if (k.value < 1f) k.animateTo(1f, tween(Motion.long, easing = Motion.out))
    }
    val shown by remember(value) { derivedStateOf { countUpText(value, k.value) } }
    Text(shown, modifier.clearAndSetSemantics { text = AnnotatedString(value) }, color = color, style = style, maxLines = 1)
}
