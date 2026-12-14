package com.archstone.connect.ui.admin.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Space
import com.archstone.connect.ui.design.cardBorder
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What a screen loaded: the data, or a plain error, and whether it is loading. */
class Loaded<T>(val data: T?, val error: String?, val loading: Boolean, val reload: () -> Unit)

/** Loads once per [keys] and again on reload(). Errors come back in plain words. */
@Composable
fun <T> rememberLoad(vararg keys: Any?, load: suspend () -> T): Loaded<T> {
    var tick by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(*keys, tick) {
        loading = true
        try {
            data = load(); error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            error = e.message
        } catch (e: Throwable) {
            error = "Something went wrong. Please try again."
        }
        loading = false
    }
    return Loaded(data, error, loading) { tick++ }
}

/** Runs a change against the server. Success shows only after the server confirms; errors are shown as they come. */
class Runner(private val scope: CoroutineScope, private val snack: SnackbarHostState) {
    var busy by mutableStateOf(false)
        private set

    fun toast(text: String) { scope.launch { snack.showSnackbar(text) } }

    fun run(success: String? = null, onDone: suspend (kotlinx.serialization.json.JsonObject) -> Unit = {}, block: suspend () -> kotlinx.serialization.json.JsonObject) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val r = block()
                success?.let(::toast)
                onDone(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                toast(e.message)
            } catch (e: Throwable) {
                toast(e.message?.takeIf { it.isNotBlank() } ?: "Something went wrong. Please try again.")
            } finally {
                busy = false
            }
        }
    }
}

@Composable
fun rememberRunner(): Runner {
    val scope = rememberCoroutineScope()
    val snack = LocalSnackbar.current
    return remember(scope, snack) { Runner(scope, snack) }
}

/**
 * One settings page: top bar with back, a scrolling form, and an optional sticky bar at the bottom (Save in thumb
 * reach, contract F.3).
 */
@Composable
fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    subtitle: String? = null,
    bottom: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    PageBackground {
        Column(Modifier.fillMaxSize().imePadding()) {
            // A settings tab gets the page header band (icon + colour as in the hub list), like the other main pages;
            // sub-pages such as the workflow rule editor keep the plain top bar with their subtitle.
            val isTab = SettingsCatalog.GROUPS.any { g -> g.tabs.any { it.name == title } }
            CrmTopBar(title, subtitle = if (isTab) null else subtitle, onBack = onBack)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                if (isTab) {
                    val (icon, tone) = tabLook(title)
                    com.archstone.connect.ui.design.PageBand(title, subtitle = subtitle ?: SettingsCatalog.GROUPS.flatMap { it.tabs }.firstOrNull { it.name == title }?.line, icon = icon, iconTone = tone)
                }
                content()
                Spacer(Modifier.height(Space.xxl))
            }
            if (bottom != null) bottom()
        }
    }
}

/** The sticky save bar: "Unsaved changes" + Undo on the left, the one main action on the right. */
@Composable
fun SaveBar(
    dirty: Boolean,
    busy: Boolean,
    onSave: () -> Unit,
    saveLabel: String = "Save",
    onUndo: (() -> Unit)? = null,
    enabled: Boolean = true,
    note: String? = null,
) {
    val c = Crm.colors
    Column(Modifier.fillMaxWidth().background(c.surface)) {
        Hairline()
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.page, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(note ?: if (dirty) "Unsaved changes" else "No changes yet", style = CrmText.label, color = if (dirty && note == null) c.warnInk else c.muted, maxLines = 2)
            }
            if (dirty && onUndo != null) CrmButton("Undo", onUndo, variant = ButtonVariant.Ghost, size = ButtonSize.Md)
            CrmButton(saveLabel, onSave, variant = ButtonVariant.Primary, size = ButtonSize.Md, enabled = dirty && enabled, loading = busy, haptic = true)
        }
    }
}

/** A short section title inside a card form. */
@Composable
fun FormTitle(text: String, line: String? = null) {
    Column(Modifier.padding(top = 4.dp)) {
        Text(text, style = CrmText.cardTitle, color = Crm.colors.ink)
        if (line != null) Text(line, style = CrmText.hint, color = Crm.colors.muted)
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) = Text(text, style = CrmText.hint, color = Crm.colors.muted, modifier = modifier)

/**
 * A whole-number field with its allowed range; shows the problem under it when out of range. An [optional] field may be
 * left empty (the server then uses its default), so empty is not shown as a problem.
 */
@Composable
fun NumField(label: String, value: Long?, onChange: (Long?) -> Unit, modifier: Modifier = Modifier, hint: String? = null, min: Long? = null, max: Long? = null, enabled: Boolean = true, optional: Boolean = false) {
    var text by remember { mutableStateOf(value?.toString().orEmpty()) }
    LaunchedEffect(value) { if (text.toLongOrNull() != value) text = value?.toString().orEmpty() }
    val n = text.toLongOrNull()
    val bad = text.isNotEmpty() && (n == null || (min != null && n < min) || (max != null && n > max))
    val range = when {
        min != null && max != null -> "$min to $max"
        min != null -> "$min or more"
        else -> null
    }
    CrmTextField(
        text, { t -> val clean = t.filter { it.isDigit() || it == '-' }.take(9); text = clean; onChange(clean.toLongOrNull()) },
        modifier, label = label, enabled = enabled, isError = bad || (text.isEmpty() && min != null && !optional),
        supporting = if (bad || (text.isEmpty() && min != null && !optional)) "Use a number${range?.let { " from $it" } ?: ""}." else hint,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

/** A number with decimals (₹ per message, percent); empty is allowed when [allowEmpty]. */
@Composable
fun DecimalField(label: String, value: Double?, onChange: (Double?) -> Unit, modifier: Modifier = Modifier, hint: String? = null, allowEmpty: Boolean = true, max: Double? = null) {
    var text by remember { mutableStateOf(value?.let(::plain).orEmpty()) }
    LaunchedEffect(value) { if (text.toDoubleOrNull() != value) text = value?.let(::plain).orEmpty() }
    val n = text.toDoubleOrNull()
    val bad = (text.isNotEmpty() && (n == null || n < 0 || (max != null && n > max))) || (!allowEmpty && text.isEmpty())
    CrmTextField(
        text, { t -> val clean = t.filter { it.isDigit() || it == '.' }.take(10); text = clean; onChange(clean.toDoubleOrNull()) },
        modifier, label = label, isError = bad, supporting = if (bad) "Use a number${max?.let { " up to ${plain(it)}" } ?: ""}." else hint,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

internal fun plain(d: Double): String = if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
/** A select box (web SelectField): shows the choice, opens a bottom sheet of options with a tick on the current one. */
@Composable
fun <T> ChoiceField(label: String, value: T, options: List<Pair<T, String>>, onChange: (T) -> Unit, modifier: Modifier = Modifier, hint: String? = null, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val c = Crm.colors
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CrmShape.field).background(c.surface).border(1.dp, c.line, CrmShape.field)
                .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = label) { open = true }
                .alpha(if (enabled) 1f else 0.5f).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = CrmText.caption, color = c.muted, maxLines = 1)
                Text(options.firstOrNull { it.first == value }?.second ?: "Choose", style = CrmText.body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Outlined.KeyboardArrowDown, null, tint = c.muted)
        }
        if (hint != null) Text(hint, style = CrmText.caption, color = c.muted, modifier = Modifier.padding(start = 14.dp, top = 4.dp))
    }
    if (open) {
        CrmBottomSheet(onDismiss = { open = false }, title = label) {
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(options) { (v, text) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(CrmShape.button).clickable(role = Role.RadioButton) { onChange(v); open = false }.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text, style = CrmText.body, color = c.ink, modifier = Modifier.weight(1f))
                        if (v == value) Icon(Icons.Outlined.Check, "Chosen", tint = c.brand)
                    }
                }
            }
        }
    }
}

/** 24 hour choices, "9 am", "12 noon". */
@Composable
fun HourField(label: String, value: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier, range: IntRange = 0..23) =
    ChoiceField(label, value, range.map { it to SettingsFormat.hour(it) }, onChange, modifier)

/** A plain bordered box for grouped controls inside a card. */
@Composable
fun Boxed(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(CrmShape.card).border(1.dp, cardBorder(), CrmShape.card).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

/** A small round colour dot. */
@Composable
fun Dot(t: Tone) {
    Box(Modifier.size(10.dp).clip(CrmShape.chip).background(com.archstone.connect.ui.design.tone(t).dot))
    Spacer(Modifier.width(6.dp))
}
