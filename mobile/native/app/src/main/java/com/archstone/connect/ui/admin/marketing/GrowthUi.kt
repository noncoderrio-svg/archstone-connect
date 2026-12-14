@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.marketing

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SkeletonCards
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

@Composable
fun rememberGrowthApi(graph: AppGraph): GrowthApi = remember(graph) { GrowthApi(graph.client.http, graph.client.serverUrl) }

/** One GET kept on screen: data, error, loading and reload (web useApi). Refreshes when the CRM says [topics] changed. */
@Stable
class Remote(private val load: suspend () -> Result<JsonObject>) {
    var data by mutableStateOf<JsonObject?>(null)
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(true)
    suspend fun reload() {
        loading = true
        load().onSuccess { data = it; error = null }.onFailure { error = it.message ?: "Something went wrong." }
        loading = false
    }
}

@Composable
fun rememberRemote(graph: AppGraph, path: String, topics: Set<String> = emptySet(), tick: Int = 0): Remote {
    val api = rememberGrowthApi(graph)
    val remote = remember(path) { Remote { api.get(path) } }
    LaunchedEffect(path, tick) { remote.reload() }
    if (topics.isNotEmpty()) LaunchedEffect(path, topics) { graph.live.topics.collect { if (it in topics) remote.reload() } }
    return remote
}

/** Runs one change with a busy flag and says the outcome in a toast only after the server confirms (web useAction). */
@Stable
class Runner(private val say: suspend (String) -> Unit) {
    var busy by mutableStateOf(false)
    suspend fun <T> run(done: String? = null, block: suspend () -> Result<T>): T? {
        busy = true
        val r = block()
        busy = false
        r.onFailure { say(it.message ?: "Something went wrong.") }
        return r.getOrNull()?.also { if (done != null) say(done) }
    }
}

@Composable
fun rememberRunner(): Runner {
    val snack = LocalSnackbar.current
    return remember(snack) { Runner { snack.showSnackbar(it) } }
}

/** The page frame: top bar with back, a scrolling list under it. */
@Composable
fun GrowthPage(title: String, onBack: () -> Unit, subtitle: String? = null, bottom: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(title, subtitle = subtitle, onBack = onBack)
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            if (bottom != null) Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) { bottom() }
        }
    }
}

/** The page band (web PageHeader band) as the first item of a list. */
fun LazyListScope.band(title: String, subtitle: String, icon: ImageVector, actions: (@Composable () -> Unit)? = null) {
    item("band") { PageBand(title, subtitle = subtitle, icon = icon, actions = actions) }
}

/** Loading skeleton / error with retry for a [Remote] without data yet. Returns true when the data is there. */
fun LazyListScope.loadState(remote: Remote, retry: () -> Unit): Boolean {
    if (remote.data != null) return true
    item("state") {
        if (remote.error != null) ErrorState(remote.error!!, retry) else SkeletonCards(3)
    }
    return false
}

/** A small titled block (web Marketing `Block`). */
@Composable
fun Block(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = CrmText.label, color = Crm.colors.muted)
        content()
    }
}

@Composable
fun BlockText(title: String, text: String?) = Block(title) { Text(text?.takeIf { it.isNotBlank() } ?: "None.", style = CrmText.body, color = Crm.colors.ink) }

/** A bullet list, "None." when empty (web `Bullets`). [numbered] gives 1. 2. 3. */
@Composable
fun Bullets(items: List<String>, numbered: Boolean = false) {
    if (items.isEmpty()) { Text("None.", style = CrmText.body, color = Crm.colors.muted); return }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { i, s ->
            Row {
                Text(if (numbered) "${i + 1}." else "•", style = CrmText.body, color = Crm.colors.muted, modifier = Modifier.width(20.dp))
                Text(s, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun BlockList(title: String, items: List<String>, numbered: Boolean = false) = Block(title) { Bullets(items, numbered) }

/** A field that opens a sheet of choices (web SelectField), 56dp tall like the text boxes. */
@Composable
fun OptionField(label: String, value: String, options: List<Pair<String, String>>, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String? = null, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val c = Crm.colors
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CrmShape.field).border(1.dp, c.line, CrmShape.field)
                .clickable(enabled = enabled, role = Role.Button) { open = true }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = CrmText.caption, color = c.muted)
                Text(options.firstOrNull { it.first == value }?.second ?: value.ifBlank { "Choose" }, style = CrmText.body, color = if (enabled) c.ink else c.muted)
            }
            Icon(CrmIcons.ChevronRight, null, tint = c.muted)
        }
        if (hint != null) Text(hint, style = CrmText.hint, color = c.muted, modifier = Modifier.padding(start = 14.dp, top = 2.dp))
    }
    if (open) OptionSheet(label, options, value, onPick = { onChange(it); open = false }, onDismiss = { open = false })
}

/** A bottom sheet listing choices; the chosen one has a tick. */
@Composable
fun OptionSheet(title: String, options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = title) {
        Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            options.forEachIndexed { i, (v, l) ->
                if (i > 0) Hairline()
                ListRow(l, trailing = if (v == value) ({ Icon(CrmIcons.Check, null, tint = Crm.colors.brandInk) }) else null, onClick = { onPick(v) })
            }
        }
    }
}

/** A filter pill: "Status" or "Status: Sent"; tapping opens its choices with "Any" first (web FilterPill). */
@Composable
fun FilterPill(label: String, value: String, options: List<Pair<String, String>>, onChange: (String) -> Unit, anyLabel: String? = "Any") {
    var open by remember { mutableStateOf(false) }
    val shown = options.firstOrNull { it.first == value }?.second
    CrmChip(if (shown != null && value.isNotBlank()) "$label: $shown" else label, selected = value.isNotBlank(), onClick = { open = true },
        icon = CrmIcons.Filter, onRemove = if (value.isNotBlank() && anyLabel != null) ({ onChange("") }) else null)
    if (open) OptionSheet(label, (if (anyLabel != null) listOf("" to anyLabel) else emptyList()) + options, value, onPick = { onChange(it); open = false }, onDismiss = { open = false })
}

/** A sideways row of filter pills with a "Clear" chip when any is set. */
@Composable
fun FilterRow(activeCount: Int, onClear: () -> Unit, content: @Composable () -> Unit) {
    ChipRow(contentPadding = PaddingValues(0.dp)) {
        content()
        if (activeCount > 0) CrmChip("Clear ($activeCount)", selected = false, onClick = onClear, icon = CrmIcons.X)
    }
}

/** Many-choice chips that wrap (web Campaigns `Chips`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipPicker(label: String, options: List<String>, value: Set<String>, onChange: (Set<String>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = CrmText.label, color = Crm.colors.ink)
        if (options.isEmpty()) Text("None set up yet.", style = CrmText.hint, color = Crm.colors.muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { o -> val on = o in value; CrmChip(o, selected = on, onClick = { onChange(if (on) value - o else value + o) }) }
        }
    }
}

/** The "Simulated" badge the web shows on sample data. */
@Composable fun SimulatedPill() = Pill("Simulated", Tone.Warn)

/** A label over a number (web dl/dt/dd in cards). */
@Composable
fun MiniFigure(label: String, value: String, modifier: Modifier = Modifier, share: String? = null, alert: Boolean = false, onClick: (() -> Unit)? = null) {
    Column(modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 2.dp)) {
        Text(label, style = CrmText.caption, color = Crm.colors.muted)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = CrmText.cardTitle.copy(fontSize = CrmText.rowTitle.fontSize), color = if (alert) Crm.colors.danger else if (onClick != null) Crm.colors.warnInk else Crm.colors.ink)
            if (share != null) { Spacer(Modifier.width(4.dp)); Text(share, style = CrmText.caption, color = Crm.colors.muted) }
        }
    }
}

/** Remembers a coroutine scope runner for buttons. */
@Composable
fun rememberLaunch(): (suspend () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    return remember(scope) { { block -> scope.launch { block() } } }
}

@Composable fun Gap(h: Int = 8) = Spacer(Modifier.size(h.dp))
