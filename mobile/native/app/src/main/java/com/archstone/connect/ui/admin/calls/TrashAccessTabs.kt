@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.calls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.about
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.MoreLink
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val KIND_WORDS = mapOf("recording" to "Recording", "parked" to "Recording", "call" to "Call", "phone" to "Phone", "ai" to "AI results", "app" to "App file")

/**
 * Calls → Trash (web Delete.tsx TrashTab): deleted calls, recordings, phones, AI results and the app file, kept 30
 * days. Better on a phone: tick several and restore or remove them together.
 */
@OptIn(FlowPreview::class)
@Composable
fun CallsTrashTab(graph: AppGraph, session: Session, modifier: Modifier = Modifier) {
    if (!session.can("calls.delete")) { NoAccess(); return }
    val api = remember(graph) { CallsAdminApi(graph.client) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var data by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val picked = remember { mutableStateListOf<String>() }
    var purge by remember { mutableStateOf<Pair<List<JsonObject>?, String>?>(null) }
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { graph.live.topics.about("calls", "recordings", "devices").debounce(800).collect { key++ } }
    LaunchedEffect(key) { error = null; try { data = api.get("call-trash"); picked.clear() } catch (e: Exception) { error = e.plain } }

    fun refs(items: List<JsonObject>) = items.map { mapOf("kind" to it.str("kind"), "id" to it.long("id")) }
    fun restore(items: List<JsonObject>) = scope.launch {
        busy = true
        try { api.post("call-trash/restore", mapOf("items" to refs(items)).toJson()); snackbar.showSnackbar("Brought back."); key++ } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
    }
    fun removeForGood(items: List<JsonObject>?) = scope.launch {
        busy = true
        try {
            val out = api.post("call-trash/purge", (if (items != null) mapOf("items" to refs(items), "confirm" to "DELETE") else mapOf("confirm" to "DELETE")).toJson())
            snackbar.showSnackbar("Removed for good.${if (out.long("bytes") > 0) " ${out.str("size_text")} freed." else ""}")
            key++
        } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false; purge = null; typing = false }
    }

    val d = data
    if (d == null) { if (error != null) ErrorState(error!!, { key++ }) else SkeletonCards(4); return }
    val items = d.objs("items")
    val total = d.long("total")
    val now = Instant.now()
    val chosen = items.filter { it.str("ref") in picked }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionCard(
                "Trash", Modifier.padding(horizontal = 16.dp), icon = CrmIcons.Trash2, iconTone = Tone.Danger, count = total.toInt().takeIf { it > 0 },
                hint = "Deleted items stay here for ${d.long("keep_days", 30)} days, then they are removed for good",
                action = if (total > 0) "Empty trash" else null,
                onAction = { purge = null to "Everything in the Trash (${CallsAdminRules.plural(total, "item")}, ${d.str("size_text")})" },
            ) {}
        }
        if (items.isEmpty()) item {
            EmptyState(CrmIcons.Trash2, "The Trash is empty", "Calls, recordings, phones and AI results you delete wait here for 30 days, so a mistake can be undone.", t = Tone.Slate)
        } else {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TickRow(if (picked.isEmpty()) "Select all" else "${picked.size} selected", picked.size == items.size, { on -> picked.clear(); if (on) picked.addAll(items.map { it.str("ref") }) })
                }
                if (chosen.isNotEmpty()) ActionRow(Modifier.padding(horizontal = 16.dp)) {
                    SmallButton("Restore ${chosen.size}", { restore(chosen) }, CrmIcons.Undo2, ButtonVariant.Primary, enabled = !busy)
                    SmallButton("Remove ${chosen.size} for good", { purge = chosen to CallsAdminRules.plural(chosen.size.toLong(), "item") }, CrmIcons.Trash2, ButtonVariant.Danger)
                }
            }
            items(items, key = { it.str("ref") }) { i ->
                val left = i.long("days_left")
                CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TickRow(i.str("title"), i.str("ref") in picked, { on -> if (on) picked.add(i.str("ref")) else picked.remove(i.str("ref")) })
                        BadgeRow { Badge(KIND_WORDS[i.str("kind")] ?: i.str("kind")) }
                        val detail = listOf(i.str("detail"), i.str("also"), i.long("bytes").takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f MB", it / 1048576.0) }.orEmpty()).filter { it.isNotEmpty() }
                        if (detail.isNotEmpty()) Hint(detail.joinToString(" · "))
                        Hint(
                            "Deleted ${CrmTime.parse(i.str("deleted_at"))?.let { Domain.ago(it, now) }.orEmpty()}${i.str("deleted_by_name").let { if (it.isNotEmpty()) " by $it" else "" }} · " +
                                if (left == 0L) "removed for good today" else "removed for good on ${prettyDate(i.str("purge_on"))}, ${CallsAdminRules.plural(left, "day")} left",
                        )
                        ActionRow {
                            SmallButton("Restore", { restore(listOf(i)) }, CrmIcons.Undo2, enabled = !busy)
                            SmallButton("Remove for good", { purge = listOf(i) to i.str("title") }, variant = ButtonVariant.Ghost)
                        }
                    }
                }
            }
        }
    }

    purge?.let { (list, said) ->
        if (!typing) TypedConfirm(
            if (list != null) "Remove for good?" else "Empty the Trash?",
            "$said will be removed for good, with their recording files. This cannot be undone and there is no Undo.",
            "Remove for good", false, onAnswer = { if (it == null) purge = null else typing = true },
        ) else TypedConfirm(
            "Remove for good", "Type the word DELETE to go on.", "Remove for good", true,
            onAnswer = { t ->
                when {
                    t == null -> { purge = null; typing = false; scope.launch { snackbar.showSnackbar("Nothing was removed.") } }
                    t != "DELETE" -> { purge = null; typing = false; scope.launch { snackbar.showSnackbar("Nothing was removed.") } }
                    else -> removeForGood(list)
                }
            }, busy = busy,
        )
    }
}

private fun prettyDate(s: String): String = runCatching { LocalDate.parse(s.take(10)).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)) }.getOrDefault(s)

// ---------- Access ----------

private val SWITCHES = listOf(
    Triple("listen", "Listen", "Play recordings and read transcripts, only on leads they can see"),
    Triple("download", "Download", "Save recording files to their own device. Works only together with Listen"),
    Triple("manage", "Manage", "Review unmatched calls, manage phones, remove flags and delete recordings"),
    Triple("monitor", "See this section", "See call counts, talk time, the call list and phones for their own team"),
)

/**
 * Calls → Access (web Access.tsx): who may listen, download, manage and see the calls section, by role; who can
 * delete; and the people set differently from their role. Each switch is saved at once and audited by the server.
 */
@Composable
fun CallsAccessTab(graph: AppGraph, session: Session, onOpenTeam: () -> Unit = {}, onAccessChanged: () -> Unit = {}, modifier: Modifier = Modifier) {
    if (!session.can("user.manage")) { NoAccess(); return }
    val api = remember(graph) { CallsAdminApi(graph.client) }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var data by remember { mutableStateOf<JsonObject?>(null) }
    var deletes by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(key) {
        error = null; deleteError = null
        try { data = api.get("call-access") } catch (e: Exception) { error = e.plain }
        try { deletes = api.get("call-delete-access") } catch (e: Exception) { deleteError = e.plain }
    }
    val me = session.user.role
    fun flip(path: String, body: Map<String, Any?>, done: String) = scope.launch {
        busy = true
        try { api.put(path, body.toJson()); snackbar.showSnackbar(done); key++; onAccessChanged() } catch (e: Exception) { snackbar.showSnackbar(e.plain) } finally { busy = false }
    }

    val d = data
    if (d == null) { if (error != null) ErrorState(error!!, { key++ }) else SkeletonCards(4); return }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionCard("Who can listen and download", Modifier.padding(horizontal = 16.dp), icon = CrmIcons.Headphones, hint = "Set by role. Each change is saved at once and written to the audit log.") {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                    SWITCHES.forEach { (_, label, help) -> Text("$label: $help.", style = CrmText.hint, color = Crm.colors.muted) }
                }
                d.objs("roles").forEach { r ->
                    val own = me != "admin" && me == r.str("role")
                    val locked = r.bool("locked")
                    Hairline()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(r.str("label"), style = CrmText.rowTitle, color = Crm.colors.ink)
                        if (locked) Hint("Admins always have everything.")
                        if (own) Hint("This is your own role. Only an admin can change it.")
                        if (!locked && r.bool("download") && !r.bool("listen")) Text("Download is on but Listen is off, so downloads will not work.", style = CrmText.hint, color = Crm.colors.warnInk)
                        SWITCHES.chunked(2).forEach { pair ->
                            Row(Modifier.fillMaxWidth()) {
                                pair.forEach { (k, label, _) ->
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                        CrmSwitch(r.bool(k), { next -> flip("call-access/role/${r.str("role")}", mapOf(k to next), "$label switched ${if (next) "on" else "off"} for ${r.str("label")}.") }, "$label for ${r.str("label")}", enabled = !locked && !own && !busy)
                                        Spacer(Modifier.width(4.dp))
                                        Text(label, style = CrmText.body, color = Crm.colors.body)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            SectionCard("Who can delete", Modifier.padding(horizontal = 16.dp), icon = CrmIcons.Trash2, iconTone = Tone.Danger, hint = "Deleted calls, recordings, phones and AI results stay in the Trash for 30 days, and every delete is written to the audit log") {
                val dd = deletes
                when {
                    dd == null && deleteError != null -> Hint(deleteError!!, Modifier.padding(16.dp))
                    dd == null -> SkeletonCards(1)
                    else -> dd.objs("roles").forEachIndexed { i, r ->
                        if (i > 0) Hairline()
                        val own = me != "admin" && me == r.str("role")
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.str("label"), style = CrmText.rowTitle, color = Crm.colors.ink)
                                if (r.bool("locked")) Hint("Admins always have everything.")
                            }
                            Text("Delete", style = CrmText.body, color = Crm.colors.body)
                            CrmSwitch(r.bool("delete"), { next -> flip("call-delete-access/role/${r.str("role")}", mapOf("delete" to next), "Delete switched ${if (next) "on" else "off"} for ${r.str("label")}.") }, "Delete for ${r.str("label")}", enabled = !r.bool("locked") && !own && !busy)
                        }
                    }
                }
            }
        }
        item {
            val people = d.objs("people")
            SectionCard(
                "People set differently from their role", Modifier.padding(horizontal = 16.dp), icon = CrmIcons.UserCog,
                hint = "Access for one person is changed in Team, with the Permissions button beside their name", action = "Open Team", onAction = onOpenTeam,
            ) {
                if (people.isEmpty()) Hint("Nobody is set differently. Everyone follows their role's switches above.", Modifier.padding(16.dp))
                people.forEachIndexed { i, p ->
                    if (i > 0) Hairline()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(p.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink)
                        Hint(CallsAdminRules.ROLE_LABELS[p.str("role")] ?: p.str("role"))
                        BadgeRow { SWITCHES.forEach { (k, label, _) -> Badge("$label: ${if (p.bool(k)) "yes" else "no"}", if (p.bool(k)) "green" else "neutral") } }
                        MoreLink("Change in Team", onOpenTeam)
                    }
                }
            }
        }
    }
}
