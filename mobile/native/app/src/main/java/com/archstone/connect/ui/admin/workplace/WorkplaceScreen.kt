@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.workplace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PageBand
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.SuccessNote
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Duty & Bulletin (web /workplace). Tabs per permission: Duty (duty feature + duty.manage) and Bulletin
 * (bulletin feature + bulletin.manage). Entry point for the shell and the More menu.
 */
@Composable
fun WorkplaceScreen(graph: AppGraph, session: Session, onBack: () -> Unit) {
    val tabs = buildList {
        if (session.on("duty") && session.can("duty.manage")) add("Duty")
        if (session.on("bulletin") && session.can("bulletin.manage")) add("Bulletin")
    }
    var tab by rememberSaveable { mutableStateOf(0) }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Duty & Bulletin", onBack = onBack)
            PageBand("Duty & Bulletin", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                subtitle = "Who is on shift, and the messages everyone sees", icon = CrmIcons.Clock, iconTone = Tone.Brand)
            if (tabs.isEmpty()) {
                Box(Modifier.padding(16.dp)) {
                    Notice("These features are switched off, or you do not have permission. An administrator can change this in Settings → Features and Team → Permissions.")
                }
                return@Column
            }
            if (tabs.size > 1) CrmTabs(tabs.map { TabItem(it) }, tab.coerceIn(0, tabs.lastIndex), { tab = it }, Modifier.padding(top = 8.dp))
            when (tabs[tab.coerceIn(0, tabs.lastIndex)]) {
                "Duty" -> DutyTab(graph)
                else -> BulletinTab(graph)
            }
        }
    }
}

// ---------------- Bulletin ----------------

private fun JsonElement.toBulletin() = WorkplaceLogic.Bulletin(
    id = l("id") ?: 0, text = s("text").orEmpty(), kind = s("kind") ?: "news", startsOn = s("starts_on").orEmpty(), endsOn = s("ends_on").orEmpty(),
    roles = this["roles"].a.mapNotNull { (it as? JsonPrimitive)?.content }, active = b("active"), author = s("author"),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BulletinTab(graph: AppGraph) {
    val load = rememberLoad(graph, "/bulletins", "bulletins")
    val api = remember(graph) { OpsApi(graph) }
    val runner = rememberRunner()
    var editing by remember { mutableStateOf<WorkplaceLogic.Bulletin?>(null) }
    var deleting by remember { mutableStateOf<WorkplaceLogic.Bulletin?>(null) }
    var q by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf("") }

    val data = load.data
    if (data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(4, Modifier.padding(16.dp)); return }
    val today = data.s("today") ?: OpsTime.istToday()
    val all = data["bulletins"].a.map { it.toBulletin() }
    val shown = WorkplaceLogic.filterBulletins(all, today, q, status, kind, role)
    val active = listOf(q, status, kind, role).count { it.isNotEmpty() }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Messages scroll under the top bar for the people you choose, between the dates you set.", style = CrmText.hint, color = Crm.colors.muted)
                }
            }
            if (all.isNotEmpty()) {
                item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(q, { q = it }, "Search messages") } }
                item {
                    ChipRow {
                        FilterPill("Status", status, WorkplaceLogic.BULLETIN_STATUSES.map { it to it }, { status = it })
                        FilterPill("Type", kind, OpsDomain.BULLETIN_KINDS.toList(), { kind = it })
                        FilterPill("Who sees it", role, listOf("everyone" to "Everyone") + OpsDomain.ROLES.map { it to OpsDomain.roleLabel(it) }, { role = it })
                    }
                }
                item { ShownLine(shown.size, all.size, "messages", active) { q = ""; status = ""; kind = ""; role = "" } }
            }
            when {
                all.isEmpty() -> item { EmptyState(CrmIcons.Megaphone, "No messages yet", "Add a target, launch, offer or birthday wish.", t = Tone.Gold) }
                shown.isEmpty() -> item { EmptyState(CrmIcons.Search, "No messages match", "Change or reset the filters.") }
                else -> items(shown, key = { it.id }) { b ->
                    val (label, tone) = WorkplaceLogic.bulletinStatus(b, today)
                    CrmCard(Modifier.padding(horizontal = 16.dp), tone = Tone.Gold, onClick = { editing = b }) {
                        Row(verticalAlignment = Alignment.Top) {
                            IconChip(CrmIcons.Megaphone, t = Tone.Gold)
                            Spacer(Modifier.padding(start = 12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(b.text, style = CrmText.body, color = Crm.colors.ink)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Pill(label, tone, dot = true)
                                    Pill(OpsDomain.BULLETIN_KINDS[b.kind] ?: "News", Tone.Gold)
                                }
                                Text(
                                    "${b.startsOn} to ${b.endsOn} · ${WorkplaceLogic.whoSees(b.roles)}${b.author?.let { " · by $it" } ?: ""}",
                                    style = CrmText.hint, color = Crm.colors.muted,
                                )
                            }
                            Column {
                                IconAction(CrmIcons.Pencil, "Edit message", { editing = b })
                                IconAction(CrmIcons.Trash2, "Delete message", { deleting = b })
                            }
                        }
                    }
                }
            }
        }
        CrmButton(
            "New message", {
                editing = WorkplaceLogic.Bulletin(0, "", "news", today, OpsTime.plusDays(today, 7), emptyList(), true, null)
            },
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp), ButtonVariant.Primary, ButtonSize.Lg, icon = CrmIcons.Plus, haptic = true,
        )
    }

    editing?.let { item ->
        BulletinSheet(item, runner, onSave = { body ->
            runner.run("Message saved", { if (item.id > 0) api.put("/bulletins/${item.id}", body) else api.post("/bulletins", body) }) { editing = null; load.reload() }
        }, onDismiss = { editing = null })
    }
    deleting?.let { b ->
        ConfirmDialog("Delete this message?", "\"${b.text.take(80)}\" stops showing for everyone.", "Delete", onConfirm = {
            deleting = null
            runner.run("Message deleted", { api.delete("/bulletins/${b.id}") }) { load.reload() }
        }, onDismiss = { deleting = null }, danger = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BulletinSheet(item: WorkplaceLogic.Bulletin, runner: Runner, onSave: (JsonElement) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(item.text) }
    var kind by remember { mutableStateOf(item.kind) }
    var from by remember { mutableStateOf(item.startsOn) }
    var until by remember { mutableStateOf(item.endsOn) }
    var roles by remember { mutableStateOf(item.roles) }
    var active by remember { mutableStateOf(item.active) }
    CrmBottomSheet(onDismiss, title = if (item.id > 0) "Edit message" else "New message", icon = CrmIcons.Megaphone, iconTone = Tone.Gold) {
        FormColumn {
            CrmTextField(text, { if (it.length <= 280) text = it }, label = "Message", placeholder = "e.g. Skyline Residences Tower B launches on Saturday", singleLine = false, minLines = 3, supporting = "${text.length}/280")
            SelectBox("Type", kind, OpsDomain.BULLETIN_KINDS.toList(), { kind = it })
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DateBox("Show from", from, { from = it }, Modifier.weight(1f))
                DateBox("Show until", until, { until = it }, Modifier.weight(1f))
            }
            Text("Who sees it", style = CrmText.label, color = Crm.colors.ink)
            Text("Leave all unticked for everyone.", style = CrmText.hint, color = Crm.colors.muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OpsDomain.ROLES.forEach { r ->
                    CrmChip(OpsDomain.roleLabel(r), r in roles, { roles = if (r in roles) roles - r else roles + r })
                }
            }
            SwitchRow("Showing", active, { active = it }, line = "Switch off to pause it")
            if (until < from) Text("\"Show until\" is before \"Show from\".", style = CrmText.hint, color = Crm.colors.danger)
            SheetActions(
                "Save", {
                    onSave(jObj("text" to jStr(text.trim()), "kind" to jStr(kind), "starts_on" to jStr(from), "ends_on" to jStr(until),
                        "roles" to jArr(roles.map { jStr(it) }), "active" to JsonPrimitive(active)))
                },
                secondary = "Cancel", onSecondary = onDismiss, enabled = text.isNotBlank() && from.isNotEmpty() && until.isNotEmpty(), loading = runner.busy,
            )
        }
    }
}

// ---------------- Duty ----------------

private fun JsonElement.toPerson() = WorkplaceLogic.Person(
    id = l("id") ?: 0, name = s("name").orEmpty(), role = s("role").orEmpty(), team = s("team"), state = s("state") ?: "on",
    weeklyOff = this["weekly_off"].a.mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() },
    shiftStart = s("shift_start"), shiftEnd = s("shift_end"), absentReason = s("absent_reason"),
)

@Composable
private fun DutyTab(graph: AppGraph) {
    val load = rememberLoad(graph, "/duty", "duty")
    val api = remember(graph) { OpsApi(graph) }
    val runner = rememberRunner()
    var editing by remember { mutableStateOf<WorkplaceLogic.Person?>(null) }
    var absent by remember { mutableStateOf<WorkplaceLogic.Person?>(null) }
    var q by rememberSaveable { mutableStateOf("") }
    var state by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf("") }
    var team by rememberSaveable { mutableStateOf("") }
    var off by rememberSaveable { mutableStateOf("") }

    val data = load.data
    if (data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(5, Modifier.padding(16.dp)); return }
    val all = data["people"].a.map { it.toPerson() }
    val date = data.s("date") ?: data.s("today") ?: OpsTime.istToday()
    val shown = WorkplaceLogic.filterPeople(all, q, state, role, team, off)
    val active = listOf(q, state, role, team, off).count { it.isNotEmpty() }

    LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            val tiles = listOf(
                Triple("on", "On duty", Tone.Ok to CrmIcons.UserCheck), Triple("absent", "Absent", Tone.Danger to CrmIcons.UserX),
                Triple("off_shift", "Outside shift", Tone.Warn to CrmIcons.Clock), Triple("weekly_off", "Weekly off", Tone.Slate to CrmIcons.CalendarOff),
            )
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tiles.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { (key, label, look) ->
                            StatTile(
                                if (state == key) "$label ✓" else label, all.count { it.state == key }.toString(), Modifier.weight(1f),
                                t = look.first, icon = look.second, onClick = { state = if (state == key) "" else key },
                            )
                        }
                    }
                }
            }
        }
        item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                InfoNote("New leads go only to people on duty now. If nobody is, leads are shared as usual, so none are left waiting. Today is ${data.s("today") ?: date}.", CrmIcons.Info)
            }
        }
        if (all.isNotEmpty()) {
            item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(q, { q = it }, "Search name or team") } }
            item {
                ChipRow {
                    FilterPill("Now", state, WorkplaceLogic.STATE.map { (k, v) -> k to v.first }, { state = it })
                    FilterPill("Role", role, all.map { it.role }.distinct().map { it to OpsDomain.roleLabel(it) }, { role = it })
                    FilterPill("Team", team, all.mapNotNull { it.team }.distinct().sorted().map { it to it }, { team = it })
                    FilterPill("Weekly off", off, OpsDomain.WEEKDAYS.mapIndexed { i, d -> i.toString() to d } + ("none" to "No weekly off set"), { off = it })
                }
            }
            item { ShownLine(shown.size, all.size, "people", active) { q = ""; state = ""; role = ""; team = ""; off = "" } }
        }
        when {
            all.isEmpty() -> item { EmptyState(CrmIcons.Users, "Nobody to manage", "People who report to you appear here.", t = Tone.Ok) }
            shown.isEmpty() -> item { EmptyState(CrmIcons.Search, "Nobody matches", "Change or reset the filters.") }
            else -> items(shown, key = { it.id }) { p ->
                val (label, tone) = WorkplaceLogic.STATE[p.state] ?: WorkplaceLogic.STATE.getValue("on")
                CrmCard(Modifier.padding(horizontal = 16.dp), tone = Tone.Ok) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(p.name, tone)
                            Spacer(Modifier.padding(start = 12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = CrmText.rowTitle, color = Crm.colors.ink)
                                Text(WorkplaceLogic.dutyLine(p), style = CrmText.hint, color = Crm.colors.muted)
                            }
                            Pill(label, tone, dot = true)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CrmButton("Weekly off & shift", { editing = p }, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.CalendarClock)
                            if (p.state == "absent") {
                                CrmButton("Mark present", {
                                    runner.run("Marked present", { api.delete("/duty/absences/${p.id}/$date") }) { load.reload() }
                                }, Modifier.weight(1f), ButtonVariant.Soft, ButtonSize.Sm, icon = CrmIcons.UserCheck, loading = runner.busy)
                            } else {
                                CrmButton("Mark absent", { absent = p }, Modifier.weight(1f), ButtonVariant.Soft, ButtonSize.Sm, icon = CrmIcons.UserX)
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { p -> DutySheet(p, runner, api, onDone = { editing = null; load.reload() }, onDismiss = { editing = null }) }
    absent?.let { p -> AbsentSheet(p, all, runner, api, onDone = { absent = null; load.reload() }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DutySheet(p: WorkplaceLogic.Person, runner: Runner, api: OpsApi, onDone: () -> Unit, onDismiss: () -> Unit) {
    var weeklyOff by remember { mutableStateOf(p.weeklyOff) }
    var start by remember { mutableStateOf(p.shiftStart.orEmpty()) }
    var end by remember { mutableStateOf(p.shiftEnd.orEmpty()) }
    CrmBottomSheet(onDismiss, title = "Duty for ${p.name}", icon = CrmIcons.CalendarClock, iconTone = Tone.Ok) {
        FormColumn {
            Text("Weekly off", style = CrmText.label, color = Crm.colors.ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OpsDomain.WEEKDAYS.forEachIndexed { i, d ->
                    CrmChip(d.take(3), i in weeklyOff, { weeklyOff = if (i in weeklyOff) weeklyOff - i else weeklyOff + i })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TimeBox("Shift starts", start, { start = it }, Modifier.weight(1f))
                TimeBox("Shift ends", end, { end = it }, Modifier.weight(1f))
            }
            Text(
                "Leave both times empty for no fixed shift. A shift can run past midnight. Outside their shift and on their weekly off, people get no new leads and no phone alerts; the bell still keeps everything.",
                style = CrmText.hint, color = Crm.colors.muted,
            )
            CrmButton("Clear shift", { start = ""; end = "" }, variant = ButtonVariant.Ghost, icon = CrmIcons.X)
            SheetActions("Save", {
                val body = jObj("weekly_off" to jArr(weeklyOff.sorted().map { jNum(it) }), "shift_start" to jStr(start), "shift_end" to jStr(end))
                runner.run("Duty saved", { api.put("/duty/users/${p.id}", body) }, onDone)
            }, secondary = "Cancel", onSecondary = onDismiss, loading = runner.busy, enabled = (start.isEmpty()) == (end.isEmpty()))
        }
    }
}

@Composable
private fun AbsentSheet(p: WorkplaceLogic.Person, people: List<WorkplaceLogic.Person>, runner: Runner, api: OpsApi, onDone: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    var followups by remember { mutableStateOf(true) }
    var leads by remember { mutableStateOf(false) }
    var to by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    CrmBottomSheet(onDone, title = if (result != null) "Marked absent" else "${p.name} is absent today", icon = CrmIcons.UserX, iconTone = Tone.Danger) {
        FormColumn {
            val r = result
            if (r != null) {
                SuccessNote(r)
                SheetActions("Done", onDone)
                return@FormColumn
            }
            CrmTextField(reason, { if (it.length <= 120) reason = it }, label = "Reason (optional)", placeholder = "e.g. Sick, family function")
            CheckRow("Hand over today's and overdue follow-ups", followups, { followups = it })
            CheckRow("Also move all their open leads", leads, { leads = it }, line = "Permanent")
            if (followups || leads) {
                SelectBox(
                    "Hand over to", to,
                    listOf("" to "Automatic") + people.filter { it.id != p.id }.map { it.id.toString() to "${it.name} (${OpsDomain.roleLabel(it.role)})" },
                    { to = it }, hint = "Automatic picks someone with the same role, from the same team first, who is on duty.",
                )
            }
            SheetActions("Mark absent", {
                val pairs = mutableListOf("user_id" to jNum(p.id), "reason" to jStr(reason.trim()), "hand_over_followups" to JsonPrimitive(followups), "hand_over_leads" to JsonPrimitive(leads))
                to.toLongOrNull()?.let { pairs += "to_user_id" to jNum(it) }
                var answer: JsonElement? = null
                runner.run("Marked absent", { answer = api.post("/duty/absences", jObj(*pairs.toTypedArray())) }) {
                    val a = answer
                    result = WorkplaceLogic.absentResult(p.name, a["to"].s("name"), a.i("followups"), a.i("leads"))
                }
            }, secondary = "Cancel", onSecondary = onDone, loading = runner.busy)
            Spacer(Modifier.height(4.dp))
        }
    }
}
