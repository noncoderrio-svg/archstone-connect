@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.theme.Crm

/** A bold field title with an optional grey line under it (web Field label + hint). */
@Composable
fun FieldTitle(title: String, hint: String? = null, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = CrmText.label.copy(fontWeight = FontWeight.Bold), color = Crm.colors.ink)
        if (hint != null) Text(hint, style = CrmText.caption, color = Crm.colors.muted)
    }
}

/** Grey help text. */
@Composable
fun Muted(text: String, modifier: Modifier = Modifier) = Text(text, style = CrmText.hint, color = Crm.colors.muted, modifier = modifier)

/** The soft grey explainer box the web uses under switches (rounded-xl bg-surface-2). */
@Composable
fun ExplainBox(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = CrmText.caption, color = Crm.colors.muted,
        modifier = modifier.fillMaxWidth().background(Crm.colors.surface2, CrmShape.field).padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** Monospace details, e.g. a tool call's arguments. */
@Composable
fun CodeText(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = CrmText.caption.copy(fontFamily = FontFamily.Monospace), color = Crm.colors.body,
        modifier = modifier.fillMaxWidth().background(Crm.colors.surface2, CrmShape.field).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/**
 * A number box with its rule as the hint. Keeps what is typed ("0." while typing 0.5) and only passes on a valid
 * number; outside [min]..[max] it says so in red. The server checks every limit again on Save.
 */
@Composable
fun NumberField(
    label: String,
    value: Double,
    onChange: (Double) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    min: Double? = null,
    max: Double? = null,
    decimals: Boolean = false,
    placeholder: String? = null,
) {
    var text by remember { mutableStateOf(AiLogic.plain(value)) }
    LaunchedEffect(value) { if (text.toDoubleOrNull() != value) text = AiLogic.plain(value) }
    val n = text.toDoubleOrNull()
    val bad = n == null || (min != null && n < min) || (max != null && n > max) || (!decimals && n != Math.floor(n))
    val rule = when {
        n == null -> "Type a number."
        min != null && max != null && (n < min || n > max) -> "From ${AiLogic.plain(min)} to ${AiLogic.plain(max)}."
        min != null && n < min -> "At least ${AiLogic.plain(min)}."
        max != null && n > max -> "At most ${AiLogic.plain(max)}."
        !decimals && n != Math.floor(n) -> "A whole number."
        else -> null
    }
    CrmTextField(
        value = text,
        onValueChange = { t -> text = t.filter { it.isDigit() || it == '.' || it == '-' }.take(12); text.toDoubleOrNull()?.let(onChange) },
        modifier = modifier,
        label = label,
        placeholder = placeholder,
        supporting = rule ?: hint,
        isError = bad,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimals) KeyboardType.Decimal else KeyboardType.Number),
    )
}

/** A title, a segmented choice and a line under it. */
@Composable
fun <T> ChoiceField(title: String, options: List<Pair<T, String>>, value: T, onChange: (T) -> Unit, hint: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldTitle(title)
        Segmented(options.map { SegmentOption(it.first, it.second) }, value, onChange)
        if (hint != null) Muted(hint)
    }
}

/** A small framed number (web rounded-xl border px-3 py-2 tiles in Usage and Cost). */
@Composable
fun MiniTile(label: String, value: String, modifier: Modifier = Modifier, line: String? = null, t: Tone? = null) {
    val c = Crm.colors
    Column(modifier.border(1.dp, c.line, CrmShape.field).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, style = CrmText.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = CrmText.cardTitle.copy(fontSize = CrmText.barTitle.fontSize, fontWeight = FontWeight.Bold), color = if (t == Tone.Danger) c.danger else c.ink, maxLines = 1)
        if (line != null) Text(line, style = CrmText.caption, color = c.muted)
    }
}

/** Two tiles a row. */
@Composable
fun TileGrid(items: List<Pair<String, String>>, lines: List<String?> = emptyList()) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEachIndexed { i, (k, v) -> MiniTile(k, v, Modifier.weight(1f), lines.getOrNull(r * 2 + i)) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A label left, a value right, on one line (web divide-y lists "name … 12 calls · $0.40"). */
@Composable
fun SplitRow(left: String, right: String, modifier: Modifier = Modifier, sub: String? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(left, style = CrmText.body, color = Crm.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = CrmText.caption, color = Crm.colors.muted)
        }
        Spacer(Modifier.width(8.dp))
        Text(right, style = CrmText.label, color = Crm.colors.body)
    }
}

/** A list of [SplitRow]s with hairlines between them, under a bold title. */
@Composable
fun SplitList(title: String, rows: List<Triple<String, String, String?>>) {
    if (rows.isEmpty()) return
    Column {
        FieldTitle(title)
        rows.forEachIndexed { i, (l, r, s) ->
            if (i > 0) Hairline()
            SplitRow(l, r, sub = s)
        }
    }
}

/** A heading that opens and closes the content under it (web <details>). */
@Composable
fun Expander(title: String, modifier: Modifier = Modifier, startOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = CrmText.label.copy(fontWeight = FontWeight.Bold), color = Crm.colors.ink, modifier = Modifier.weight(1f))
            Icon(if (open) CrmIcons.ArrowUp else CrmIcons.ArrowDown, null, tint = Crm.colors.muted)
        }
        AnimatedVisibility(open) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } }
    }
}

/** A status word in its colour. */
@Composable
fun StatusPill(status: String?, modifier: Modifier = Modifier) {
    if (status.isNullOrEmpty()) { Text("—", style = CrmText.caption, color = Crm.colors.muted); return }
    Pill(status.replace('_', ' '), AiLogic.statusTone(status), modifier)
}

/** A list of choices in a sheet; the first row clears the filter when [clearLabel] is given. */
@Composable
fun PickSheet(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    clearLabel: String? = "Any",
    icon: ImageVector? = null,
) {
    CrmBottomSheet(onDismiss = onDismiss, title = title, icon = icon) {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            val all = (if (clearLabel != null) listOf("" to clearLabel) else emptyList()) + options
            all.forEach { (v, l) ->
                val on = v == selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { onPick(v); onDismiss() }.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(l, style = CrmText.body.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = if (on) Crm.colors.brandInk else Crm.colors.ink, modifier = Modifier.weight(1f))
                    if (on) Icon(CrmIcons.Check, null, tint = Crm.colors.brand)
                }
            }
        }
    }
}
