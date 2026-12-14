@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.calls

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Web Badge tones, said once. */
fun badgeTone(t: String): Tone = when (t) { "green" -> Tone.Ok; "amber" -> Tone.Warn; "red" -> Tone.Danger; "brand" -> Tone.Brand; else -> Tone.Slate }

@Composable
fun Badge(text: String, t: String = "neutral", icon: ImageVector? = null) = Pill(text, badgeTone(t), icon = icon)

/** A label over a value (web Fact). */
@Composable
fun Fact(label: String, value: String, modifier: Modifier = Modifier, valueTone: Tone? = null, note: String? = null) {
    Column(modifier.padding(vertical = 4.dp)) {
        Text(label, style = CrmText.caption, color = Crm.colors.muted)
        Text(value, style = CrmText.body, color = valueTone?.let { tone(it).fg } ?: Crm.colors.ink)
        if (note != null) Text(note, style = CrmText.caption, color = tone(Tone.Warn).fg)
    }
}

/** Facts two to a row, so a phone screen reads like the web's grid without sideways scrolling. */
@Composable
fun FactGrid(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        facts.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (l, v) -> Fact(l, v, Modifier.weight(1f)) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A heading inside a settings card. */
@Composable
fun FormHeading(text: String, line: String? = null) {
    Column(Modifier.padding(top = 4.dp)) {
        Text(text, style = CrmText.cardTitle, color = Crm.colors.ink)
        if (line != null) Text(line, style = CrmText.hint, color = Crm.colors.muted)
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, style = CrmText.hint, color = Crm.colors.muted, modifier = modifier)

/** One choice of a radio group, as a big tappable row with the explanation under it. */
@Composable
fun RadioOption(title: String, line: String?, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(if (selected) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, null, Modifier.padding(top = 2.dp).size(22.dp), tint = if (selected) c.brand else c.muted)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = CrmText.body, color = c.ink)
            if (line != null) Text(line, style = CrmText.hint, color = c.muted)
        }
    }
}

/** A whole-number field with its hint; red with the range when outside it. */
@Composable
fun NumberField(label: String, value: String, onChange: (String) -> Unit, hint: String?, min: Long, max: Long, enabled: Boolean = true) {
    val n = value.trim().toLongOrNull()
    val bad = value.isNotEmpty() && (n == null || n < min || n > max)
    CrmTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(7)) },
        label = label,
        supporting = if (bad) "From $min to $max." else hint,
        isError = bad || value.isEmpty(),
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

/** A select box (web SelectField) as a tappable field that opens a sheet of choices. */
@Composable
fun <T> ChoiceField(label: String, options: List<Pair<T, String>>, value: T?, onChange: (T) -> Unit, modifier: Modifier = Modifier, hint: String? = null, placeholder: String = "Choose", enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val c = Crm.colors
    Column(modifier.fillMaxWidth()) {
        CrmCard(onClick = if (enabled) ({ open = true }) else null, padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp), shape = CrmShape.field) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = CrmText.caption, color = c.muted)
                    Text(options.firstOrNull { it.first == value }?.second ?: placeholder, style = CrmText.body, color = if (enabled) c.ink else c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Outlined.ExpandMore, null, tint = c.muted)
            }
        }
        if (hint != null) Hint(hint, Modifier.padding(start = 4.dp, top = 4.dp))
    }
    if (open) {
        CrmBottomSheet(onDismiss = { open = false }, title = label) {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                options.forEachIndexed { i, (v, text) ->
                    if (i > 0) Hairline()
                    ListRow(text, trailing = { if (v == value) Icon(CrmIcons.Check, null, tint = c.brand) }, onClick = { onChange(v); open = false })
                }
            }
        }
    }
}

/** A tick box row whose words wrap (web checkbox label). */
@Composable
fun TickRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, line: String? = null, enabled: Boolean = true) {
    val c = Crm.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Checkbox) { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        androidx.compose.material3.Checkbox(
            checked = checked, onCheckedChange = if (enabled) onChange else null, enabled = enabled,
            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = c.brand, checkmarkColor = c.onBrand),
            modifier = Modifier.size(24.dp).padding(top = 2.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = CrmText.body, color = if (enabled) c.ink else c.muted)
            if (line != null) Text(line, style = CrmText.hint, color = c.muted)
        }
    }
}

/** Badges that wrap onto more lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BadgeRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** Buttons that wrap onto more lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
fun SmallButton(text: String, onClick: () -> Unit, icon: ImageVector? = null, variant: ButtonVariant = ButtonVariant.Secondary, enabled: Boolean = true, loading: Boolean = false) =
    CrmButton(text, onClick, variant = variant, size = ButtonSize.Sm, icon = icon, enabled = enabled, loading = loading)

// ---------- Deleting, the web Delete.tsx steps ----------

/**
 * Count what will go (dry run), say it in words, confirm, ask for the word DELETE on big deletes, delete, then offer
 * Undo for 10 seconds. Everything goes to the Trash for 30 days. Put a [DeleteFlowHost] on the screen.
 */
@Stable
class DeleteFlow(private val api: CallsAdminApi, private val scope: CoroutineScope, private val snackbar: SnackbarHostState, private val onChanged: () -> Unit) {
    class Ask(val title: String, val body: String, val confirm: String, val typing: Boolean, val answer: CompletableDeferred<String?>)

    var ask by mutableStateOf<Ask?>(null)
        private set

    private suspend fun question(title: String, body: String, confirm: String, typing: Boolean): String? {
        val d = CompletableDeferred<String?>()
        ask = Ask(title, body, confirm, typing, d)
        return try { d.await() } finally { ask = null }
    }

    fun answer(text: String?) { ask?.answer?.complete(text) }

    private fun toast(text: String) { scope.launch { snackbar.showSnackbar(text, withDismissAction = true) } }

    suspend fun restore(items: JsonArrayItems) {
        try { api.post("call-trash/restore", jsonOf("items" to items.list)); toast("Brought back.") } catch (e: Exception) { toast(e.plain) }
        onChanged()
    }

    /** Returns true when something was deleted. */
    fun run(path: String, body: Map<String, Any?>, target: String, title: String, intro: String, done: () -> Unit = {}) = scope.launch {
        val preview = try { api.post(path, (body + ("dry_run" to true)).toJson()) } catch (e: Exception) { toast(e.plain); return@launch }
        val count = preview.long("count")
        if (target != "phone" && count == 0L) { toast("There is nothing to delete here."); return@launch }
        val said = CallsAdminRules.wordsFor(count, preview.long("calls"), preview.long("recordings"), preview.long("ai"), preview.long("bytes"), preview.str("size_text"), target)
        val text = listOf(
            intro,
            "This will delete $said.",
            "They go to the Trash and stay there for 30 days. You can bring them back from the Trash tab, or with Undo straight after. After 30 days they are removed for good.",
            "Nothing on the employee's phone is touched, and no lead is deleted.",
        ).filter { it.isNotBlank() }.joinToString("\n\n")
        if (question(title, text, "Delete", false) == null) return@launch
        var typed: String? = null
        if (preview.bool("needs_typing")) {
            val t = question("Delete $said?", "This is a big delete. Type the word DELETE to go on.", "Delete", true)
            if (t != "DELETE") { toast(if (t == null) "Nothing was deleted." else "That was not the word DELETE. Nothing was deleted."); return@launch }
            typed = t
        }
        try {
            val out = api.post(path, (body + ("confirm" to typed)).toJson())
            val items = JsonArrayItems(out.arr("items"))
            onChanged(); done()
            val r = snackbar.showSnackbar("Deleted $said.${if (out.long("bytes") > 0) " Freed ${out.str("size_text")}." else ""}", actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) restore(items)
        } catch (e: Exception) {
            toast(e.plain)
        }
    }

    /** A one-step delete with its own words (AI results, the app file). */
    fun simple(path: String, title: String, body: String, doneText: String) = scope.launch {
        if (question(title, body, "Delete", false) == null) return@launch
        try {
            val out = api.post(path)
            val items = JsonArrayItems(out.arr("items"))
            onChanged()
            val r = snackbar.showSnackbar(doneText, actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) restore(items)
        } catch (e: Exception) {
            toast(e.plain)
        }
    }

    fun recordings(refs: List<String>, label: String = "") = run(
        "call-delete/recordings", mapOf("refs" to refs), "recordings",
        if (refs.size == 1) "Delete this recording${if (label.isNotEmpty()) " of $label" else ""}?" else "Delete ${refs.size} recordings?",
        "The calls stay in the call list. They will say the recording was deleted.",
    )

    fun calls(ids: List<Long>, label: String = "") = run(
        "call-delete/calls", mapOf("ids" to ids), "calls",
        if (ids.size == 1) "Delete this call${if (label.isNotEmpty()) " with $label" else ""}?" else "Delete ${ids.size} calls?",
        "The call disappears from every list, count and report, with its recordings and AI results.",
    )

    fun oldQueueCalls(kind: String) = run(
        "call-delete/calls", mapOf("queue" to mapOf("older_than_days" to 30, "kind" to kind)), "calls",
        "Delete review calls older than 30 days?", "Only calls still waiting for review that are more than 30 days old. Newer calls stay.",
    )
}

/** The list of trash items an action returned, kept as JSON. */
class JsonArrayItems(val list: List<kotlinx.serialization.json.JsonElement>)

@Composable
fun rememberDeleteFlow(api: CallsAdminApi, snackbar: SnackbarHostState, onChanged: () -> Unit): DeleteFlow {
    val scope = rememberCoroutineScope()
    return remember(api) { DeleteFlow(api, scope, snackbar, onChanged) }
}

@Composable
fun DeleteFlowHost(flow: DeleteFlow) {
    val a = flow.ask ?: return
    TypedConfirm(a.title, a.body, a.confirm, a.typing, onAnswer = { flow.answer(it) })
}

/** A danger confirm as a sheet; with [typing] it asks for the word DELETE first. Answers null for Cancel. */
@Composable
fun TypedConfirm(title: String, body: String, confirm: String, typing: Boolean, onAnswer: (String?) -> Unit, busy: Boolean = false) {
    var text by remember(title) { mutableStateOf("") }
    CrmBottomSheet(onDismiss = { onAnswer(null) }, title = title, icon = CrmIcons.Trash2, iconTone = Tone.Danger) {
        Text(body, style = CrmText.body, color = Crm.colors.body)
        if (typing) CrmTextField(text, { text = it }, label = "Type DELETE")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmButton("Cancel", { onAnswer(null) }, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg)
            CrmButton(confirm, { onAnswer(if (typing) text.trim() else "yes") }, Modifier.weight(1.4f), ButtonVariant.Danger, ButtonSize.Lg, enabled = !typing || text.isNotBlank(), loading = busy, haptic = true)
        }
        Spacer(Modifier.size(4.dp))
    }
}

/** A plain list of lines in a confirm sheet (web ConfirmChange). */
@Composable
fun ConfirmLinesSheet(title: String, lines: List<String>, busy: Boolean, onConfirm: () -> Unit, onClose: () -> Unit) {
    CrmBottomSheet(onDismiss = onClose, title = title, icon = CrmIcons.AlertTriangle, iconTone = Tone.Warn) {
        lines.forEach { l -> Row { Text("•", style = CrmText.body, color = Crm.colors.ink); Spacer(Modifier.width(8.dp)); Text(l, style = CrmText.body, color = Crm.colors.ink) } }
        SheetActions("Yes, save", onConfirm, secondary = "Cancel", onSecondary = onClose, loading = busy)
    }
}

/** The sticky save bar (same look as the Settings tabs): "Unsaved changes" + Undo on the left, the one Save on the right. */
@Composable
fun CallsSaveBar(
    dirty: Boolean, busy: Boolean, onSave: () -> Unit, saveLabel: String = "Save",
    onUndo: (() -> Unit)? = null, enabled: Boolean = true, note: String? = null,
) {
    val c = Crm.colors
    Column(Modifier.fillMaxWidth().background(c.surface)) {
        Hairline()
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                note ?: if (dirty) "Unsaved changes" else "No changes yet", style = CrmText.label,
                color = if (dirty && note == null) c.warnInk else c.muted, maxLines = 2, modifier = Modifier.weight(1f),
            )
            if (dirty && onUndo != null && !busy) CrmButton("Undo", onUndo, variant = ButtonVariant.Ghost, size = ButtonSize.Md)
            CrmButton(saveLabel, onSave, variant = ButtonVariant.Primary, size = ButtonSize.Md, enabled = dirty && enabled, loading = busy)
        }
    }
}
