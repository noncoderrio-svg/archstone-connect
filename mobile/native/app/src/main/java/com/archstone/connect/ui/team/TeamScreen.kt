@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.team

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.account.ActionItem
import com.archstone.connect.ui.account.ActionSheet
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.ChoiceSheet
import com.archstone.connect.ui.account.CommonApi
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.Goals
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.MultiCheck
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.ProjectRef
import com.archstone.connect.ui.account.Roles
import com.archstone.connect.ui.account.copySecret
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.account.openUri
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.BigButton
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
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.CrmUnderlineTabs
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.StatTile
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TeamTab(val label: String) { People("People"), Structure("Structure"), Targets("Targets") }

/** A new password to show once (web NewPassword). */
data class NewPassword(val value: String, val name: String?, val email: String?, val phone: String?, val mustChange: Boolean)

data class TeamUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val users: List<TeamUser> = emptyList(),
    val targets: Targets? = null,
    val projects: List<ProjectRef> = emptyList(),
    val busy: Boolean = false,
    val password: NewPassword? = null,
    val meId: Long = 0,
    val canManage: Boolean = false,
    val canTargets: Boolean = false,
)

class TeamViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: TeamApi = graph.manageService()
    private val common: CommonApi = graph.manageService()
    private val _ui = MutableStateFlow(
        TeamUi(meId = session.user.id, canManage = session.can("user.manage"), canTargets = session.can("reports.view") && !session.viewOnly),
    )
    val ui: StateFlow<TeamUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    val address: String = graph.client.serverUrl.toString().trimEnd('/')

    init {
        load()
        viewModelScope.launch { call { common.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } } }
    }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val st = _ui.value
            var err: String? = null
            if (st.canManage) call { api.users() }.onSuccess { r -> _ui.update { it.copy(users = r.users) } }.onFailure { e -> err = e.message; signOutIf(e) }
            if (st.canTargets) call { api.targets() }.onSuccess { r -> _ui.update { it.copy(targets = r) } }.onFailure { e -> if (!st.canManage) err = e.message; signOutIf(e) }
            _ui.update { it.copy(loading = false, refreshing = false, error = err) }
        }
    }

    private suspend fun signOutIf(e: Throwable) { if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer() }

    /** Runs a change, says [done] on success, reloads; returns through [after] only when the server agreed. */
    private fun <T> act(done: String?, block: suspend () -> T, after: (T) -> Unit = {}) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { r -> done?.let { _messages.tryEmit(it) }; after(r); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun save(user: TeamUser?, body: UserBody, onDone: () -> Unit) {
        if (user == null) act(null, { api.create(body) }) { r ->
            onDone()
            r.temporaryPassword?.let { p -> _ui.update { it.copy(password = NewPassword(p, body.name, body.email, body.phone, true)) } }
        } else act("User updated", { api.update(user.id, body) }) { onDone() }
    }

    fun setStatus(u: TeamUser, status: String) =
        act(if (status == "paused") "${u.name} can no longer sign in" else "${u.name} restored", { api.status(u.id, StatusBody(status)) })

    fun reset2fa(u: TeamUser) = act("Two-factor login reset", { api.reset2fa(u.id) })

    fun resetPassword(u: TeamUser, typed: String?, mustChange: Boolean, onDone: () -> Unit) =
        act(null, { api.resetPassword(u.id, if (typed != null) ResetBody(typed, mustChange) else ResetBody()) }) { r ->
            onDone()
            _ui.update { it.copy(password = NewPassword(r.temporaryPassword, u.name, u.email, u.phone, r.mustChange)) }
        }

    fun moveTeam(u: TeamUser, managerId: Long?, onDone: () -> Unit) = act(null, { api.moveTeam(u.id, ManagerBody(managerId)) }) { onDone() }

    fun setTarget(p: TargetRow, goals: Map<String, Double>, onDone: () -> Unit) = act("Target saved", { api.setTarget(p.id, TargetBody(goals)) }) { onDone() }

    fun closePassword() = _ui.update { it.copy(password = null) }
}

/** Team (web /team): people, reporting lines and monthly targets. */
@Composable
fun TeamScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: TeamViewModel = viewModel { TeamViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    TeamContent(ui, nav, vm.address, TeamActions(
        refresh = vm::refresh, retry = { vm.load() }, save = vm::save, setStatus = vm::setStatus, reset2fa = vm::reset2fa,
        resetPassword = vm::resetPassword, moveTeam = vm::moveTeam, setTarget = vm::setTarget, closePassword = vm::closePassword,
    ))
}

data class TeamActions(
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val save: (TeamUser?, UserBody, () -> Unit) -> Unit = { _, _, _ -> },
    val setStatus: (TeamUser, String) -> Unit = { _, _ -> },
    val reset2fa: (TeamUser) -> Unit = {},
    val resetPassword: (TeamUser, String?, Boolean, () -> Unit) -> Unit = { _, _, _, _ -> },
    val moveTeam: (TeamUser, Long?, () -> Unit) -> Unit = { _, _, _ -> },
    val setTarget: (TargetRow, Map<String, Double>, () -> Unit) -> Unit = { _, _, _ -> },
    val closePassword: () -> Unit = {},
)

@Composable
fun TeamContent(ui: TeamUi, nav: ManageNav, address: String, act: TeamActions, startTab: TeamTab? = null) {
    val tabs = buildList {
        if (ui.canManage) { add(TeamTab.People); add(TeamTab.Structure) }
        if (ui.canTargets) add(TeamTab.Targets)
    }
    var tab by rememberSaveable { mutableStateOf(startTab ?: tabs.firstOrNull() ?: TeamTab.People) }
    var status by rememberSaveable { mutableStateOf("") }
    var q by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf("") }
    var teamName by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<TeamUser?>(null) }
    var adding by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<TeamUser?>(null) }
    var resetting by remember { mutableStateOf<TeamUser?>(null) }
    var twoFa by remember { mutableStateOf<TeamUser?>(null) }
    var moving by remember { mutableStateOf<TeamUser?>(null) }
    var targetFor by remember { mutableStateOf<TargetRow?>(null) }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_team), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_team_sub), onBack = nav.back) {
                if (ui.canManage) IconAction(CrmIcons.UserPlus, "Add team member", { adding = true }, t = Tone.Brand)
            }
            if (tabs.size > 1) CrmUnderlineTabs(tabs.map { TabItem(it.label) }, tabs.indexOf(tab).coerceAtLeast(0), { tab = tabs[it] })
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && ui.users.isEmpty() && ui.targets == null -> SkeletonCards(5)
                    ui.error != null && ui.users.isEmpty() && ui.targets == null -> ErrorState(ui.error, act.retry)
                    tabs.isEmpty() -> EmptyState(CrmIcons.Users, "You do not have access to this section", "Ask an admin to switch it on for your role.")
                    tab == TeamTab.Targets -> TargetsList(ui.targets, nav) { targetFor = it }
                    tab == TeamTab.Structure -> StructureList(ui.users, nav, onEdit = { editing = it }, onMove = { moving = it })
                    else -> {
                        val people = TeamRules.filter(ui.users, q, status, role, teamName)
                        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        StatTile("Active", TeamRules.active(ui.users).toString(), Modifier.weight(1f), Tone.Ok, CrmIcons.Users, onClick = { status = if (status == "active") "" else "active" })
                                        val paused = TeamRules.paused(ui.users)
                                        StatTile("Paused", paused.toString(), Modifier.weight(1f), if (paused > 0) Tone.Warn else Tone.Slate, CrmIcons.Pause, onClick = { status = if (status == "paused") "" else "paused" })
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        val never = TeamRules.neverSignedIn(ui.users)
                                        val noMgr = TeamRules.noManager(ui.users)
                                        StatTile("Never signed in", never.toString(), Modifier.weight(1f), Tone.Accent, CrmIcons.KeyRound, hint = if (never > 0) "Share their temporary password" else null)
                                        StatTile("No manager", noMgr.toString(), Modifier.weight(1f), if (noMgr > 0) Tone.Violet else Tone.Slate, CrmIcons.ListChecks, hint = if (noMgr > 0) "Set who they report to" else null)
                                    }
                                    Segmented(
                                        listOf(
                                            SegmentOption("", "All", ui.users.size),
                                            SegmentOption("active", "Active", TeamRules.active(ui.users)),
                                            SegmentOption("paused", "Paused", TeamRules.paused(ui.users)),
                                        ),
                                        status, { status = it },
                                    )
                                    SearchField(q, { q = it }, "Search name, email or phone")
                                    ChipRow(contentPadding = PaddingValues(0.dp)) {
                                        PickChip("Role", role, Roles.ALL.map { Choice(it, Roles.label(it)) }, { role = it })
                                        PickChip("Team", teamName, ui.users.mapNotNull { it.team?.takeIf { t -> t.isNotBlank() } }.distinct().sorted().map { Choice(it, it) }, { teamName = it })
                                    }
                                    Text("${people.size} of ${ui.users.size} people", style = CrmText.hint, color = Crm.colors.muted)
                                }
                            }
                            if (people.isEmpty()) item { CrmCard { EmptyState(CrmIcons.Users, "Nobody matches these filters", "Change or clear the filters.") } }
                            else item {
                                CrmCard(padding = PaddingValues(0.dp)) {
                                    Column {
                                        people.forEachIndexed { i, u ->
                                            if (i > 0) Hairline(inset = 72.dp)
                                            PersonRow(u, u.id == ui.meId, onOpen = { nav.performance(u.id) }, onMenu = { menuFor = u }, onEdit = { editing = u })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    menuFor?.let { u ->
        val me = u.id == ui.meId
        ActionSheet(u.name, buildList {
            add(ActionItem("Edit", CrmIcons.Pencil) { editing = u })
            if (!me) add(ActionItem("Reset password", CrmIcons.KeyRound) { resetting = u })
            if (!me) add(ActionItem("Reset 2FA", CrmIcons.ShieldOff) { twoFa = u })
            add(ActionItem("Follow-ups", CrmIcons.ListChecks) { nav.followUps(u.id) })
            add(ActionItem("Performance", CrmIcons.Gauge) { nav.performance(u.id) })
            nav.userPermissions?.let { open -> if (!me) add(ActionItem("Permissions", CrmIcons.ShieldCheck) { open(u.id, u.name, u.role) }) }
            if (!me) add(
                if (u.status == "active") ActionItem("Pause", CrmIcons.Pause, danger = true) { act.setStatus(u, "paused") }
                else ActionItem("Restore", CrmIcons.Play) { act.setStatus(u, "active") },
            )
        }, onDismiss = { menuFor = null })
    }
    if (adding || editing != null) {
        UserSheet(editing, ui.users, ui.projects, ui.busy, onDismiss = { adding = false; editing = null }) { body ->
            act.save(editing, body) { adding = false; editing = null }
        }
    }
    resetting?.let { u -> ResetPasswordSheet(u, ui.busy, onDismiss = { resetting = null }) { typed, must -> act.resetPassword(u, typed, must) { resetting = null } } }
    twoFa?.let { u ->
        ConfirmDialog(
            "Reset two-factor login for ${u.name}?", "Do this only if you have confirmed who they are.", "Reset 2FA",
            onConfirm = { twoFa = null; act.reset2fa(u) }, onDismiss = { twoFa = null }, danger = true,
        )
    }
    moving?.let { u ->
        val options = listOf(Choice("", "No manager")) + TeamRules.managers(ui.users, u.id, excludeTeamOf = u.id).map { Choice(it.id.toString(), it.name) }
        ChoiceSheet("Move ${u.name}'s team to", options, "", onDismiss = { moving = null }) { v ->
            act.moveTeam(u, v.toLongOrNull()) { moving = null }
        }
    }
    targetFor?.let { p -> TargetSheet(p, ui.busy, onDismiss = { targetFor = null }) { goals -> act.setTarget(p, goals) { targetFor = null } } }
    ui.password?.let { p -> PasswordSheet(p, address, onDismiss = act.closePassword) }
}

@Composable
private fun PersonRow(u: TeamUser, me: Boolean, onOpen: () -> Unit, onMenu: () -> Unit, onEdit: () -> Unit) {
    val now = nowInstant()
    ListRow(
        u.name + if (me) " (you)" else "",
        subtitle = (u.managerName?.let { "Reports to $it" } ?: u.email) + " · last login " + (u.lastLoginAt?.let { Fmt.ago(it, now) }?.ifBlank { null } ?: "never"),
        leading = { Avatar(u.name, if (u.status == "paused") Tone.Danger else Tone.Brand, 44.dp) },
        trailing = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Pill(Roles.label(u.role), if (u.role == "admin") Tone.Violet else Tone.Accent)
                if (u.status == "paused") Pill("Paused", Tone.Danger)
            }
            IconAction(CrmIcons.Ellipsis, "More for ${u.name}", onMenu)
        },
        onClick = onOpen,
    )
}

@Composable
private fun StructureList(users: List<TeamUser>, nav: ManageNav, onEdit: (TeamUser) -> Unit, onMove: (TeamUser) -> Unit) {
    val tree = TeamRules.tree(users)
    val linked = users.any { it.managerId != null }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!linked) item { Notice("No reporting lines yet, so access works by role. Edit each person and choose who they report to. Managers then see only their own team.") }
        item {
            CrmCard(padding = PaddingValues(0.dp), tone = Tone.Accent) {
                Column {
                    tree.forEachIndexed { i, (u, depth) ->
                        if (i > 0) Hairline()
                        val reports = users.count { it.managerId == u.id }
                        val below = TeamRules.below(users, u.id).size
                        ListRow(
                            u.name,
                            modifier = Modifier.padding(start = (depth.coerceAtMost(4) * 18).dp),
                            subtitle = Roles.label(u.role) + (if (reports > 0) " · $below in team" else "") + (if (u.status == "paused") " · Paused" else ""),
                            leading = { Avatar(u.name, size = 36.dp) },
                            trailing = {
                                if (reports > 0) CrmButton("Move team", { onMove(u) }, size = ButtonSize.Sm)
                                CrmButton("Edit", { onEdit(u) }, size = ButtonSize.Sm)
                            },
                            onClick = { nav.performance(u.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetsList(t: Targets?, nav: ManageNav, onSet: (TargetRow) -> Unit) {
    if (t == null) { SkeletonCards(3); return }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                if (t.canEdit) "Each role is measured on its own work. Target met averages each goal, capped at 100%." else "Only an admin can set targets.",
                style = CrmText.hint, color = Crm.colors.muted,
            )
        }
        if (t.people.isEmpty()) item { CrmCard { EmptyState(CrmIcons.Users, "Nobody to show", "People with monthly goals appear here.") } }
        items(t.people, key = { it.id }) { p ->
            CrmCard(onClick = { nav.performance(p.id) }, tone = Goals.tone(p.score)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(p.name, size = 40.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(p.name, style = CrmText.rowTitle, color = Crm.colors.ink)
                            Text(Roles.label(p.role), style = CrmText.hint, color = Crm.colors.muted)
                        }
                        Pill(Goals.badge(p.score), Goals.tone(p.score))
                    }
                    if (p.score != null) ProgressBar(p.score.coerceAtMost(100) / 100f, t = Goals.tone(p.score), height = 6.dp)
                    p.goals.forEach { g ->
                        Row {
                            Text(g.label, style = CrmText.body, color = Crm.colors.body, modifier = Modifier.weight(1f))
                            Text("${Goals.text(g, g.actual)}/${if (g.target > 0) Goals.text(g, g.target) else "—"}", style = CrmText.label, color = Crm.colors.ink)
                        }
                    }
                    if (t.canEdit) CrmButton("Set target", { onSet(p) }, Modifier.fillMaxWidth(), size = ButtonSize.Sm, icon = CrmIcons.Crosshair)
                }
            }
        }
    }
}

@Composable
private fun UserSheet(user: TeamUser?, people: List<TeamUser>, projects: List<ProjectRef>, busy: Boolean, onDismiss: () -> Unit, onSave: (UserBody) -> Unit) {
    var name by remember { mutableStateOf(user?.name ?: "") }
    var email by remember { mutableStateOf(user?.email ?: "") }
    var phone by remember { mutableStateOf(user?.phone ?: "") }
    var role by remember { mutableStateOf(user?.role ?: "telecaller") }
    var manager by remember { mutableStateOf(user?.managerId?.toString() ?: "") }
    var team by remember { mutableStateOf(user?.team ?: "") }
    var langs by remember { mutableStateOf(user?.languages?.toSet() ?: emptySet()) }
    var picked by remember { mutableStateOf(user?.projectIds?.map { it.toString() }?.toSet() ?: emptySet()) }
    val managers = TeamRules.managers(people, user?.id)
    CrmBottomSheet(onDismiss = onDismiss, title = if (user != null) "Edit ${user.name}" else "Add team member", icon = CrmIcons.UserPlus) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(name, { name = it }, label = "Full name")
            CrmTextField(email, { email = it }, label = "Work email", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            CrmTextField(phone, { phone = it }, label = "Phone", supporting = "Needed for office line calling.", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            ChipRow(contentPadding = PaddingValues(0.dp)) {
                PickChip("Role", role, Roles.ALL.map { Choice(it, Roles.label(it)) }, { role = it }, clearable = false)
                PickChip("Reports to", manager, managers.map { Choice(it.id.toString(), "${it.name} (${Roles.label(it.role)})") }, { manager = it }, all = "No manager")
            }
            Text("Their manager sees their leads and gets their overdue alerts.", style = CrmText.hint, color = Crm.colors.muted)
            CrmTextField(team, { team = it }, label = "Team", placeholder = "e.g. West zone sales")
            Text("Languages", style = CrmText.label, color = Crm.colors.ink)
            Text("Used to route WhatsApp leads. Leave blank if they speak all.", style = CrmText.hint, color = Crm.colors.muted)
            MultiCheck(TeamRules.LANGUAGES.map { Choice(it.first, it.second) }, langs, { langs = it })
            if (projects.isNotEmpty()) {
                Text("Projects", style = CrmText.label, color = Crm.colors.ink)
                Text("Site heads see only these. Telecallers receive new leads from these first.", style = CrmText.hint, color = Crm.colors.muted)
                MultiCheck(projects.map { Choice(it.id.toString(), it.name) }, picked, { picked = it })
            }
            SheetActions(
                if (user != null) "Save" else "Create account",
                {
                    onSave(UserBody(
                        name = name.trim(), email = email.trim(), phone = phone.trim(), role = role,
                        projectIds = picked.mapNotNull { it.toLongOrNull() }, languages = TeamRules.LANGUAGES.map { it.first }.filter { it in langs },
                        team = team.trim(), managerId = manager.toLongOrNull(),
                    ))
                },
                secondary = "Cancel", onSecondary = onDismiss, enabled = name.trim().length >= 2 && email.contains('@'), loading = busy,
            )
        }
    }
}

@Composable
private fun ResetPasswordSheet(u: TeamUser, busy: Boolean, onDismiss: () -> Unit, onReset: (String?, Boolean) -> Unit) {
    var typeIt by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var must by remember { mutableStateOf(true) }
    val tooShort = typeIt && typed.length < 10
    CrmBottomSheet(onDismiss = onDismiss, title = "Reset password for ${u.name}", icon = CrmIcons.KeyRound) {
        Segmented(listOf(SegmentOption(false, "Generate"), SegmentOption(true, "Type one")), typeIt, { typeIt = it })
        Text(
            if (!typeIt) "The CRM makes a random password. They set their own at the next sign-in." else "At least 10 characters. Useful when you are giving it in person.",
            style = CrmText.hint, color = Crm.colors.muted,
        )
        if (typeIt) {
            PasswordField(typed, { typed = it.take(128) }, "New password")
            Text(if (tooShort) "${10 - typed.length} more characters needed" else "Good length.", style = CrmText.hint, color = if (tooShort) Crm.colors.warnInk else Crm.colors.okInk)
            CheckRow("Ask them to set their own password at the next sign-in", must, { must = it })
        }
        Text("They are signed out everywhere, their company phone included. The change is written to the activity log.", style = CrmText.hint, color = Crm.colors.muted)
        SheetActions("Reset password", { onReset(if (typeIt) typed else null, must) }, secondary = "Cancel", onSecondary = onDismiss, enabled = !tooShort, loading = busy)
    }
}

@Composable
private fun PasswordSheet(p: NewPassword, address: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(said) { said?.let { snackbar.showSnackbar(it); said = null } }
    val message = TeamRules.signInMessage(address, p.name, p.email, p.value, p.mustChange)
    val wa = TeamRules.whatsappLink(p.phone, message)
    CrmBottomSheet(onDismiss = onDismiss, title = p.name?.let { "New password for $it" } ?: "Temporary password", icon = CrmIcons.KeyRound) {
        Notice("This is shown only once. Share it privately, never in a group. " + if (p.mustChange) "They must set their own password when they sign in." else "They can keep using this password.")
        CrmCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.value, style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                CrmButton("Copy", { said = if (copySecret(context, "Password", p.value)) "Password copied" else "Could not copy." }, size = ButtonSize.Sm, icon = CrmIcons.Copy)
            }
        }
        CrmButton("Copy sign-in message", { said = if (copySecret(context, "Sign-in", message)) "Sign-in message copied" else "Could not copy." }, Modifier.fillMaxWidth(), icon = CrmIcons.Copy)
        if (wa != null) {
            CrmButton("Send on WhatsApp", { openUri(context, wa) }, Modifier.fillMaxWidth(), variant = ButtonVariant.WhatsApp, icon = CrmIcons.MessageCircle)
            Text("WhatsApp opens with the message ready. Nothing is sent until you press send there.", style = CrmText.hint, color = Crm.colors.muted)
        }
        BigButton("Done", onDismiss)
    }
}

@Composable
private fun TargetSheet(p: TargetRow, busy: Boolean, onDismiss: () -> Unit, onSave: (Map<String, Double>) -> Unit) {
    var values by remember { mutableStateOf(p.goals.associate { it.key to if (it.target > 0) Fmt.trimNum(it.target) else "" }) }
    CrmBottomSheet(onDismiss = onDismiss, title = "${p.name}: target for this month", subtitle = "${Roles.label(p.role)} goals. Leave a goal empty to skip it.", icon = CrmIcons.Crosshair, iconTone = Tone.Gold) {
        p.goals.forEach { g ->
            CrmTextField(
                values[g.key].orEmpty(), { v -> values = values + (g.key to v.filter { c -> c.isDigit() || c == '.' }) },
                label = if (g.unit == "lakhs") "${g.label} (₹ Lakhs)" else g.label,
                keyboardOptions = KeyboardOptions(keyboardType = if (g.unit == "lakhs") KeyboardType.Decimal else KeyboardType.Number),
            )
        }
        SheetActions("Save", { onSave(p.goals.associate { it.key to (values[it.key]?.toDoubleOrNull() ?: 0.0) }) }, secondary = "Cancel", onSecondary = onDismiss, loading = busy)
    }
}

