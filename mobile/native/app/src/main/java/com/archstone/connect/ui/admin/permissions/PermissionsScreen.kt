@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.permissions

import com.archstone.connect.ui.design.PageBand
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.admin.workplace.OpsApi
import com.archstone.connect.ui.admin.workplace.OpsDomain
import com.archstone.connect.ui.admin.workplace.SelectBox
import com.archstone.connect.ui.admin.workplace.a
import com.archstone.connect.ui.admin.workplace.b
import com.archstone.connect.ui.admin.workplace.get
import com.archstone.connect.ui.admin.workplace.jArr
import com.archstone.connect.ui.admin.workplace.jObj
import com.archstone.connect.ui.admin.workplace.jStr
import com.archstone.connect.ui.admin.workplace.o
import com.archstone.connect.ui.admin.workplace.rememberLoad
import com.archstone.connect.ui.admin.workplace.rememberRunner
import com.archstone.connect.ui.admin.workplace.s
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.CardHeader
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Pure rules of web pages/Permissions.tsx, unit-tested. */
object PermissionsLogic {
    /** Roles shown (web: every role but admin, who always keeps every permission). */
    val EDITABLE_ROLES = OpsDomain.ROLES.filter { it != "admin" }

    fun toggled(current: List<String>, action: String, on: Boolean): List<String> =
        if (on) (if (action in current) current else current + action) else current.filter { it != action }

    /** Search: the permission's label or its group's name (web needle test). */
    fun search(q: String): List<OpsDomain.PermGroup> {
        val needle = q.trim().lowercase()
        return OpsDomain.PERMISSION_GROUPS.map { g ->
            g.copy(items = g.items.filter { (_, label) -> needle.isEmpty() || label.lowercase().contains(needle) || g.group.lowercase().contains(needle) })
        }.filter { it.items.isNotEmpty() }
    }

    enum class Choice { Role, Allow, Deny }

    /** web save(): allow / deny lists in the order of ACTIONS. */
    fun pick(choices: Map<String, Choice>, c: Choice): List<String> = OpsDomain.ACTIONS.filter { choices[it] == c }

    fun fromOverrides(overrides: List<Pair<String, Boolean>>): Map<String, Choice> =
        overrides.associate { (a, allowed) -> a to if (allowed) Choice.Allow else Choice.Deny }

    /** What the person ends up with: role permissions, plus allows, minus blocks. */
    fun effective(role: List<String>, choices: Map<String, Choice>): Set<String> =
        OpsDomain.ACTIONS.filter { a -> when (choices[a]) { Choice.Allow -> true; Choice.Deny -> false; else -> a in role } }.toSet()
}

private fun JsonElement?.strings(): List<String> = a.mapNotNull { (it as? JsonPrimitive)?.content }

/** Team → Permissions as its own screen (web /team Permissions tab). */
@Composable
fun RolePermissionsScreen(graph: AppGraph, onBack: () -> Unit) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Permissions", onBack = onBack)
            PageBand("Permissions", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                subtitle = "What each role can do", icon = CrmIcons.ShieldCheck, iconTone = Tone.Brand)
            RolePermissionsContent(graph)
        }
    }
}

/**
 * Role-by-role permission lists with switches (contract F.3: the web's roles × actions matrix as one list per role).
 * Embeddable as the Team screen's Permissions tab.
 */
@Composable
fun RolePermissionsContent(graph: AppGraph, modifier: Modifier = Modifier) {
    val load = rememberLoad(graph, "/permissions")
    val api = remember(graph) { OpsApi(graph) }
    val runner = rememberRunner()
    var role by rememberSaveable { mutableStateOf(PermissionsLogic.EDITABLE_ROLES.last()) }
    var q by rememberSaveable { mutableStateOf("") }
    // Optimistic copy of the server's lists; the server's answer replaces it after each save.
    val local = remember { mutableStateMapOf<String, List<String>>() }
    LaunchedEffect(load.data) { load.data?.let { d -> local.clear(); d["roles"].o.forEach { (r, v) -> local[r] = v.strings() } } }

    if (load.data == null) { if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(5, modifier.padding(16.dp)); return }
    val groups = PermissionsLogic.search(q)
    val actions = local[role].orEmpty()

    LazyColumn(modifier, contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            ChipRow {
                PermissionsLogic.EDITABLE_ROLES.forEach { r ->
                    CrmChip(OpsDomain.roleLabel(r), r == role, { role = r }, count = local[r]?.size ?: 0)
                }
            }
        }
        item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(q, { q = it }, "Search permissions") } }
        item {
            Text(
                "${OpsDomain.roleLabel(role)} has ${actions.size} of ${OpsDomain.ACTIONS.size} permissions. Changes apply immediately.",
                style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (groups.isEmpty()) item { EmptyState(CrmIcons.Search, "No permission matches \"$q\"", "Try another word.") }
        items(groups, key = { it.group }) { g ->
            CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(0.dp), tone = Tone.Violet) {
                Column {
                    CardHeader(g.group, icon = CrmIcons.ShieldCheck, iconTone = Tone.Violet, count = g.items.count { it.first in actions })
                    g.items.forEachIndexed { i, (action, label) ->
                        if (i > 0) Hairline(inset = 16.dp)
                        SwitchRow(label, action in actions, { on ->
                            // One save at a time: while one is on its way the Runner would drop this one silently, so the
                            // switch is left as it is. A refused save puts the switch back to what the server holds.
                            if (runner.busy) return@SwitchRow
                            val r = role
                            val before = local[r].orEmpty()
                            val next = PermissionsLogic.toggled(before, action, on)
                            local[r] = next
                            runner.run(null, {
                                try { api.put("/permissions/role/$r", jObj("actions" to jArr(next.map { jStr(it) }))) }
                                catch (e: Throwable) { local[r] = before; throw e }
                            }) { load.reload() }
                        }, Modifier.padding(horizontal = 16.dp), enabled = !runner.busy)
                    }
                }
            }
        }
        item { Box(Modifier.padding(horizontal = 16.dp)) { InfoNote("Admins always keep every permission, so nobody can be locked out.", CrmIcons.ShieldCheck) } }
    }
}

/**
 * Per-person permissions (web UserPermissions dialog): which leads they see, and for each permission
 * Role (yes/no) / Allow / Block. Save sends allow + deny lists and the data scope.
 */
@Composable
fun UserPermissionsScreen(graph: AppGraph, userId: Long, userName: String, userRole: String, onBack: () -> Unit) {
    val load = rememberLoad(graph, "/users/$userId/permissions")
    val roles = rememberLoad(graph, "/permissions")
    val api = remember(graph) { OpsApi(graph) }
    val runner = rememberRunner()
    val choices = remember { mutableStateMapOf<String, PermissionsLogic.Choice>() }
    var scope by remember { mutableStateOf("") }
    var q by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(load.data) {
        load.data?.let { d ->
            scope = d.s("data_scope").orEmpty()
            choices.clear()
            choices.putAll(PermissionsLogic.fromOverrides(d["overrides"].a.map { (it.s("action").orEmpty()) to it.b("allowed") }))
        }
    }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar("Permissions for $userName", subtitle = OpsDomain.roleLabel(userRole), onBack = onBack)
            when {
                userRole == "admin" -> Box(Modifier.padding(16.dp)) { Notice("Admins always keep every permission.") }
                load.data == null -> if (load.error != null) ErrorState(load.error, load.reload) else SkeletonCards(5, Modifier.padding(16.dp))
                else -> {
                    val fromRole = roles.data["roles"][userRole].strings()
                    val groups = PermissionsLogic.search(q)
                    val effective = PermissionsLogic.effective(fromRole, choices)
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                SelectBox("Which leads can they see?", scope, OpsDomain.DATA_SCOPES, { scope = it })
                            }
                        }
                        item {
                            Text(
                                "They will have ${effective.size} permissions: ${choices.values.count { it == PermissionsLogic.Choice.Allow }} allowed and ${choices.values.count { it == PermissionsLogic.Choice.Deny }} blocked beyond their role.",
                                style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        item { Box(Modifier.padding(horizontal = 16.dp)) { SearchField(q, { q = it }, "Search permissions") } }
                        items(groups, key = { it.group }) { g ->
                            CrmCard(Modifier.padding(horizontal = 16.dp), padding = PaddingValues(0.dp)) {
                                Column {
                                    CardHeader(g.group, icon = CrmIcons.ShieldCheck, iconTone = Tone.Violet)
                                    g.items.forEachIndexed { i, (action, label) ->
                                        if (i > 0) Hairline(inset = 16.dp)
                                        val c = choices[action] ?: PermissionsLogic.Choice.Role
                                        val bg = when (c) { PermissionsLogic.Choice.Allow -> Crm.colors.okSoft; PermissionsLogic.Choice.Deny -> Crm.colors.dangerSoft; else -> Crm.colors.surface }
                                        Column(Modifier.fillMaxWidth().background(bg).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(label, style = CrmText.body, color = Crm.colors.ink)
                                            Segmented(
                                                listOf(
                                                    SegmentOption(PermissionsLogic.Choice.Role, "Role (${if (action in fromRole) "yes" else "no"})"),
                                                    SegmentOption(PermissionsLogic.Choice.Allow, "Allow"),
                                                    SegmentOption(PermissionsLogic.Choice.Deny, "Block"),
                                                ),
                                                c, { v -> if (v == PermissionsLogic.Choice.Role) choices.remove(action) else choices[action] = v },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth().background(Crm.colors.surface).navigationBarsPadding()) {
                        Hairline()
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            BigButton("Save", {
                                val body = jObj(
                                    "allow" to jArr(PermissionsLogic.pick(choices, PermissionsLogic.Choice.Allow).map { jStr(it) }),
                                    "deny" to jArr(PermissionsLogic.pick(choices, PermissionsLogic.Choice.Deny).map { jStr(it) }),
                                    "data_scope" to jStr(scope),
                                )
                                runner.run("Permissions saved", { api.put("/users/$userId/permissions", body) }, onBack)
                            }, Modifier.weight(1f), loading = runner.busy, icon = CrmIcons.Check)
                        }
                    }
                }
            }
            Spacer(Modifier.height(0.dp))
        }
    }
}
