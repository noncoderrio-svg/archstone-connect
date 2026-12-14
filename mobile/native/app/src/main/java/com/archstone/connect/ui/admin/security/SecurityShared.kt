@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.toApiError
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One loaded thing: shows the last good data while it reloads, and the error in plain words. */
class Loader<T>(private val scope: CoroutineScope, private val block: suspend () -> T) {
    var data by mutableStateOf<T?>(null)
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    private var job: Job? = null

    fun reload() {
        job?.cancel()
        job = scope.launch {
            loading = true
            try {
                data = block()
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.toApiError().message
            } finally {
                loading = false
            }
        }
    }
}

/** Loads with [block] now and again whenever one of [keys] changes. */
@Composable
fun <T> rememberLoader(vararg keys: Any?, block: suspend () -> T): Loader<T> {
    val scope = rememberCoroutineScope()
    val latest = rememberUpdatedState(block)
    val loader = remember { Loader(scope) { latest.value() } }
    LaunchedEffect(*keys) { loader.reload() }
    return loader
}

/** Runs a change; success shows only after the server confirms, errors show the server's own words. */
class Actions(private val scope: CoroutineScope, private val toast: suspend (String) -> Unit) {
    var busy by mutableStateOf(false)
        private set

    fun run(success: String?, after: () -> Unit = {}, onError: (ApiError) -> Unit = {}, block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                block()
                success?.let { toast(it) }
                after()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val err = e.toApiError()
                onError(err)
                toast(err.message)
            } finally {
                busy = false
            }
        }
    }
}

@Composable
fun rememberActions(): Actions {
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    return remember { Actions(scope) { snackbar.showSnackbar(it) } }
}

/** An address in a soft box with a Copy button (Claude connector, webhook addresses). */
@Composable
fun CopyAddress(address: String, toast: String = "Address copied", onCopied: (String) -> Unit = {}) {
    val clip = LocalClipboardManager.current
    val c = Crm.colors
    Row(Modifier.fillMaxWidth().clip(CrmShape.field).background(c.surface2).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        SelectionContainer(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(address, style = CrmText.label, color = c.body)
        }
        IconAction(CrmIcons.Copy, "Copy address", { clip.setText(AnnotatedString(address)); onCopied(toast) }, tint = c.brandInk)
    }
}

data class Option(val value: String, val label: String)

/**
 * A filter chip that reads "Who: Everyone" and opens a sheet of choices: thumb-friendly on a phone where
 * the web uses a select box.
 */
@Composable
fun PickerChip(label: String, options: List<Option>, value: String, onPick: (String) -> Unit, allLabel: String) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.value == value }?.label
    CrmChip(if (current == null) "$label: $allLabel" else "$label: $current", selected = current != null, onClick = { open = true },
        icon = CrmIcons.Filter, onRemove = if (current != null) ({ onPick("") }) else null)
    if (open) {
        CrmBottomSheet(onDismiss = { open = false }, title = label) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                (listOf(Option("", allLabel)) + options).forEach { o ->
                    ListRow(o.label, trailing = { if (o.value == value) Icon(CrmIcons.Check, null, Modifier.size(20.dp), tint = Crm.colors.brand) },
                        onClick = { onPick(o.value); open = false })
                }
            }
        }
    }
}

/** label · value lines inside a details sheet. */
@Composable
fun DetailLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.width(120.dp))
        Spacer(Modifier.width(8.dp))
        Text(value, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
    }
}

/** Page padding column for cards inside a sheet. */
@Composable
fun SheetBody(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
