package com.archstone.connect.ui.shell

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlarmOn
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.archstone.connect.AppGraph
import com.archstone.connect.BuildConfig
import com.archstone.connect.CallSync
import com.archstone.connect.R
import com.archstone.connect.alerts.FollowUpSync
import com.archstone.connect.data.AiRepository
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Session
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.data.about
import com.archstone.connect.perm.PermContext
import com.archstone.connect.push.LinkTarget
import com.archstone.connect.push.Links
import com.archstone.connect.ui.account.TwoFactorScreen
import com.archstone.connect.ui.account.manageDestinations
import com.archstone.connect.ui.admin.settings.SettingsScreen
import com.archstone.connect.ui.alerts.AlertsSettingsRoute
import com.archstone.connect.ui.assistant.AssistantNav
import com.archstone.connect.ui.assistant.AssistantScreen
import com.archstone.connect.ui.assistant.AssistantViewModel
import com.archstone.connect.ui.calls.CallingScreen
import com.archstone.connect.ui.calls.CallingViewModel
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomBar
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmFab
import com.archstone.connect.ui.design.CrmToastHost
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Motion
import com.archstone.connect.ui.design.NavItem
import com.archstone.connect.ui.design.brandGradient
import com.archstone.connect.ui.design.cardShadow
import com.archstone.connect.ui.followups.FollowUpsScreen
import com.archstone.connect.ui.followups.FollowUpsViewModel
import com.archstone.connect.ui.home.HomeNav
import com.archstone.connect.ui.home.HomeScreen
import com.archstone.connect.ui.home.HomeViewModel
import com.archstone.connect.ui.lead.LeadDetailScreen
import com.archstone.connect.ui.lead.LeadDetailViewModel
import com.archstone.connect.ui.lead.SharedRules
import com.archstone.connect.ui.lead.WhosePartSheet
import com.archstone.connect.ui.leads.LeadsScreen
import com.archstone.connect.ui.leads.LeadsViewModel
import com.archstone.connect.ui.more.MoreScreen
import com.archstone.connect.ui.onboarding.CallSyncRow
import com.archstone.connect.ui.onboarding.PermissionsScreen
import com.archstone.connect.ui.projects.Customer
import com.archstone.connect.ui.projects.Messages
import com.archstone.connect.ui.projects.SalesNav
import com.archstone.connect.ui.projects.salesScreens
import com.archstone.connect.ui.queue.WorkRoutes
import com.archstone.connect.ui.quick.AddLeadSheet
import com.archstone.connect.ui.quick.AddLeadViewModel
import com.archstone.connect.ui.quick.LeadPickerSheet
import com.archstone.connect.ui.quick.LeadPickerViewModel
import com.archstone.connect.ui.quick.QuickAction
import com.archstone.connect.ui.quick.QuickActionSheet
import com.archstone.connect.ui.recordings.RecordingsGate
import com.archstone.connect.ui.recordings.RecordingsOnboardingSection
import com.archstone.connect.ui.recordings.RecordingsRoutes
import com.archstone.connect.ui.recordings.recordingsScreens
import com.archstone.connect.ui.search.ScreenIndex
import com.archstone.connect.ui.search.ScreenTarget
import com.archstone.connect.ui.search.SearchScreen
import com.archstone.connect.ui.search.SearchViewModel
import com.archstone.connect.ui.shell.update.AppUpdater
import com.archstone.connect.ui.shell.update.UpdateScreen
import com.archstone.connect.ui.shell.update.UpdateViewModel
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.tour.TourScreen
import com.archstone.connect.ui.visits.ScheduleVisitSheet
import com.archstone.connect.ui.visits.VisitsViewModel
import com.archstone.connect.voice.VoiceHub
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * What the integrator plugs into the Shell: native screens built outside it (Team, Visits, Bookings, Payments, ...).
 * [tabRoutes] are the bottom-bar routes these add (see [TabDest]); [routes] registers their composables.
 */
class ShellExtras(
    val tabRoutes: Set<String> = emptySet(),
    val routes: NavGraphBuilder.(ShellNav) -> Unit = {},
)

/** Navigation helpers handed to extra screens. */
class ShellNav(
    val controller: NavHostController,
    val openLead: (Long) -> Unit,
    /** Opens a CRM path on its native screen ([AppRoutes]); a path with no screen for this person does nothing. */
    val openPath: (String, String) -> Unit,
    val back: () -> Unit,
)

/**
 * Opens a CRM link (from a notification or the list) on its native screen. [native] maps a path to the person's
 * native route ([AppRoutes]) and wins over the phase-1 mapping (e.g. "/hot" opens the Hot leads board). A link with
 * no screen for this person calls [onUnavailable] and stays put.
 */
fun NavHostController.openLink(
    link: String?,
    onLeadsPreset: (Domain.QuickFilter?) -> Unit = {},
    native: (String) -> String? = { null },
    onUnavailable: () -> Unit = {},
) {
    val safe = Links.safe(link) ?: return
    FeatureRoutes.leadAction(safe)?.let { (id, open) -> navigate(leadActionRoute(id, open)); return }
    when (val t = Links.target(safe) ?: return) {
        LinkTarget.Home -> navigateTab("home")
        is LinkTarget.Leads -> {
            val hot = native(safe)
            if (t.hot && hot != null) navigate(hot) else { onLeadsPreset(if (t.hot) Domain.QuickFilter.Hot else null); navigateTab("leads") }
        }
        LinkTarget.FollowUps -> navigateTab("followups")
        LinkTarget.Calls -> native(safe)?.takeIf { it != "calls" }?.let { navigate(it) } ?: navigateTab("calls")
        LinkTarget.Notifications -> navigate("notifications")
        is LinkTarget.Lead -> navigate(leadRoute(t.id))
        is LinkTarget.Web -> native(t.path)?.let { navigate(it) { launchSingleTop = true } } ?: onUnavailable()
    }
}

fun NavHostController.navigateTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
fun Shell(
    graph: AppGraph,
    session: Session,
    theme: ThemeChoice,
    pendingLink: StateFlow<String?>,
    consumeLink: () -> Unit,
    onRoute: (String) -> Unit,
    extras: ShellExtras = ShellExtras(),
    /** A screen to open once, right after the app starts (the onboarding's "Call recordings" button). */
    openOnStart: String? = null,
    onStartOpened: () -> Unit = {},
) = LargeTextScope {
    val nav = rememberNavController()
    val vm: ShellViewModel = viewModel { ShellViewModel(graph) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val summary by vm.summary.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()
    val link by pendingLink.collectAsStateWithLifecycle()
    val entry by nav.currentBackStackEntryAsState()
    // Team / Visits / Bookings / Payments become tabs for the roles that use them, once their native screens exist.
    val flow = remember(session, extras.tabRoutes) {
        RoleFlows.forSession(session, RoleFlows.BUILT_IN + FeatureRoutes.tabRoutes(session) + extras.tabRoutes)
    }
    // Every CRM path the person may open maps to a native screen (AppRoutes keeps each page's web gates).
    val aiUsable = session.aiEnabled && session.can("ai.use")
    val nativeFor: (String) -> String? = remember(session, aiUsable) { { p -> AppRoutes.forPath(p, session, aiUsable) } }
    val unavailable = stringResource(R.string.flow_page_unavailable)
    val route = entry?.destination?.route ?: flow.start.route
    val onTab = flow.tabs.any { it.route == route }
    var quick by remember { mutableStateOf<QuickAction?>(null) }
    var quickOpen by remember { mutableStateOf(false) }

    // Leads tab presets (Home tiles, "/hot" links): applied by the Leads screen, then cleared.
    val leadsPreset = remember { MutableStateFlow<Domain.QuickFilter?>(null) }
    val setPreset: (Domain.QuickFilter?) -> Unit = { f -> if (f != null) leadsPreset.value = f }
    // Leads tab filter queries from Home's dashboard cards (stage, source, call result, owner), applied the same way.
    val leadsQueryPreset = remember { MutableStateFlow<String?>(null) }

    // The floating button follows the scroll: only a list that really moved hides it, and a new screen brings it back.
    var fabShown by remember { mutableStateOf(true) }
    val fabScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < -1f) fabShown = false else if (consumed.y > 1f || available.y > 1f) fabShown = true
                return Offset.Zero
            }
        }
    }
    val tabRoutes = remember(flow) { flow.tabs.map { it.route }.toSet() }

    LaunchedEffect(route) { fabShown = true; onRoute(route) }
    // Wait for the first back-stack entry: the NavHost sets its graph during layout, after this effect first runs, and a
    // link that was already waiting (a notification tapped while the app was closed) would otherwise crash navigate().
    val navReady = entry != null
    LaunchedEffect(link, navReady) {
        if (link != null && navReady) { nav.openLink(link, setPreset, nativeFor) { scope.launch { snackbar.showSnackbar(unavailable) } }; consumeLink() }
    }
    LaunchedEffect(openOnStart, navReady) {
        if (openOnStart != null && navReady) { nav.navigate(openOnStart) { launchSingleTop = true }; onStartOpened() }
    }
    LaunchedEffect(Unit) {
        graph.registerForPush()
        // Strong alerts: follow-up alarms on this phone, synced now and every 15 minutes (also after a restart).
        FollowUpSync.start(context.applicationContext)
    }
    // A follow-up was added, done or moved (here or by the CRM): move this phone's alarms at once.
    LaunchedEffect(Unit) {
        graph.live.topics.about("tasks").debounce(1500).collect { FollowUpSync.requestNow(context.applicationContext) }
    }

    // Voice for the assistant, the floating mic and the opt-in "Hey CRM" (only while the app is on screen).
    // Keyed on stable values, not the Session object, so a refresh on resume doesn't throw away the speaker and mic.
    val voice = remember(session.user.id, aiUsable) { VoiceHub(context.applicationContext, AiRepository(graph.client), graph.prefs, graph.live, aiUsable) }
    DisposableEffect(voice) { onDispose { voice.dispose() } }
    val woke by voice.woke.collectAsStateWithLifecycle()
    // "Hey CRM" heard on another screen: open the assistant, which takes the question.
    LaunchedEffect(woke, route) {
        if (woke != null && !route.startsWith("assistant")) nav.navigate(assistantRoute()) { launchSingleTop = true }
    }

    // The live change feed runs while the app is on screen; it stops in the background to save battery.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> graph.live.start()
                Lifecycle.Event.ON_STOP -> graph.live.stop()
                // 1.5 onResume / onPause: listening and reading aloud happen only while the app is on screen.
                Lifecycle.Event.ON_RESUME -> voice.setVisible(true)
                Lifecycle.Event.ON_PAUSE -> voice.setVisible(false)
                else -> Unit
            }
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs); graph.live.stop(); voice.setVisible(false) }
    }

    // A CRM path (Home tiles, More, search, links inside screens) opens its native screen; tabs open as tabs.
    val go: (String) -> Unit = { r ->
        if (TabDest.of(r) != null && flow.tabs.any { it.route == r }) nav.navigateTab(r) else nav.navigate(r) { launchSingleTop = true }
    }
    val openPath: (String, String) -> Unit = { path, _ ->
        nativeFor(path)?.let(go) ?: scope.launch { snackbar.showSnackbar(unavailable) }
    }
    val openLead: (Long) -> Unit = { id -> nav.navigate(leadRoute(id)) }
    val openInbox: (Long) -> Unit = { id -> nav.navigate(WorkRoutes.thread(id)) { launchSingleTop = true } }
    val shellNav = remember(nav) { ShellNav(nav, openLead, openPath, { nav.popBackStack() }) }
    val quickActions = remember(session) { QuickAction.forSession(session) }
    val onQuick: (QuickAction) -> Unit = { a ->
        quickOpen = false
        when (a) {
            QuickAction.AskAi -> nav.navigate(assistantRoute(listen = true)) { launchSingleTop = true }
            else -> quick = a
        }
    }

    CompositionLocalProvider(LocalSnackbar provides snackbar) {
    Scaffold(
        containerColor = Crm.colors.bg,
        snackbarHost = { CrmToastHost(snackbar) },
        floatingActionButton = {
            // One floating button only: + opens the quick sheet, which already holds "Ask AI". The mic alone shows
            // only when there is nothing else in that sheet.
            // It steps aside while the list scrolls down (so it never covers a row) and returns on the way up.
            if (quickActions.isNotEmpty() || aiUsable) AnimatedVisibility(
                visible = (route == "home" || route == "leads") && fabShown,
                enter = fadeIn(tween(Motion.base)) + scaleIn(tween(Motion.base, easing = Motion.out), initialScale = 0.8f),
                exit = fadeOut(tween(Motion.fast)) + scaleOut(tween(Motion.fast), targetScale = 0.8f),
            ) {
                if (quickActions.isNotEmpty()) CrmFab(Icons.Outlined.Add, stringResource(R.string.flow_quick_title), { quickOpen = true })
                else CrmFab(Icons.Outlined.Mic, "Ask the AI assistant", { nav.navigate(assistantRoute(listen = true)) { launchSingleTop = true } })
            }
        },
        bottomBar = {
            if (onTab) CrmBottomBar(
                items = flow.tabs.map { tab ->
                    NavItem(tab.route, stringResource(tab.label), tab.icon, tab.selectedIcon, badge = when (tab) {
                        TabDest.FollowUps -> summary?.overdue ?: 0
                        TabDest.Team -> summary?.approvals ?: 0
                        TabDest.Visits -> summary?.visitsToday ?: 0
                        else -> 0
                    })
                },
                selected = route,
                onSelect = { nav.navigateTab(it) },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(bottom = if (onTab) pad.calculateBottomPadding() else androidx.compose.ui.unit.Dp(0f))) {
            if (offline) com.archstone.connect.ui.design.OfflineBanner()
            Box(Modifier.weight(1f).nestedScroll(fabScroll)) {
                // Tab to tab only fades; opening a screen slides it in from the right, and Back slides it out again.
                NavHost(
                    nav, startDestination = flow.start.route,
                    enterTransition = {
                        val fade = fadeIn(tween(Motion.base))
                        if (initialState.destination.route in tabRoutes && targetState.destination.route in tabRoutes) fade
                        else fade + slideInHorizontally(tween(Motion.slow, easing = Motion.out)) { it / 12 }
                    },
                    exitTransition = { fadeOut(tween(Motion.fast)) },
                    popEnterTransition = { fadeIn(tween(Motion.base)) },
                    popExitTransition = {
                        val fade = fadeOut(tween(Motion.fast))
                        if (initialState.destination.route in tabRoutes) fade
                        else fade + slideOutHorizontally(tween(Motion.base, easing = Motion.out)) { it / 12 }
                    },
                ) {
                    composable("home") {
                        val home: HomeViewModel = viewModel { HomeViewModel(graph, session) }
                        HomeScreen(home, session, summary, HomeNav(
                            lead = openLead,
                            leads = { f -> setPreset(f); nav.navigateTab("leads") },
                            followUps = { nav.navigateTab("followups") },
                            calls = { nav.navigateTab("calls") },
                            notifications = { nav.navigate("notifications") },
                            web = openPath,
                            search = { nav.navigate("search") },
                            team = { if (flow.tabs.any { it == TabDest.Team }) nav.navigateTab("team") else openPath("/team", "Team") },
                            askAi = if (aiUsable) ({ nav.navigate(assistantRoute()) { launchSingleTop = true } }) else null,
                            leadsQuery = { q -> leadsQueryPreset.value = q; nav.navigateTab("leads") },
                        ))
                    }
                    composable("leads") {
                        val leads: LeadsViewModel = viewModel { LeadsViewModel(graph, session) }
                        LeadsScreen(
                            leads, leadsPreset, consumePreset = { leadsPreset.value = null }, onOpenLead = openLead,
                            onOpenInbox = openInbox,
                            onOpenDuplicates = { openPath("/leads/duplicates", "Duplicates") },
                            onOpenCampaignLeads = { openPath("/campaign-leads", "Campaign leads") },
                            queryPreset = leadsQueryPreset, consumeQueryPreset = { leadsQueryPreset.value = null },
                        )
                    }
                    composable("calls") {
                        val calling: CallingViewModel = viewModel { CallingViewModel(graph, session) }
                        CallingScreen(calling, onOpenLead = openLead)
                    }
                    composable("followups") {
                        val follow: FollowUpsViewModel = viewModel { FollowUpsViewModel(graph) }
                        FollowUpsScreen(follow, onOpenLead = openLead, myName = session.user.name, session = session, onOpenInbox = openInbox)
                    }
                    // `open` (call | followup | visit) comes from the + sheet; the lead screen opens that sheet on arrival.
                    composable(
                        "lead/{id}?open={open}",
                        arguments = listOf(navArgument("id") { type = NavType.LongType }, navArgument("open") { type = NavType.StringType; defaultValue = "" }),
                    ) { e ->
                        val id = e.arguments?.getLong("id") ?: 0L
                        val lead: LeadDetailViewModel = viewModel { LeadDetailViewModel(graph, session, id) }
                        // What to start on arrival (+ sheet, "Call now" alert); handled once, then cleared.
                        var open by rememberSaveable(id) { mutableStateOf(e.arguments?.getString("open").orEmpty()) }
                        LeadDetailScreen(
                            lead, onBack = { nav.popBackStack() }, onOpenLead = openLead,
                            open = open.takeIf { it != "visit" }.orEmpty(), onOpened = { open = "" },
                            onBookVisit = if (SalesNav.visitsAllowed(session) && !session.viewOnly) ({ open = "visit" }) else null,
                            onOpenInbox = openInbox,
                            onOpenDuplicates = { leadId -> openPath("/leads/duplicates?lead=$leadId", "Duplicates") },
                            onAskAi = if (aiUsable) ({ q -> nav.navigate(assistantRoute(question = q, lead = id)) }) else null,
                            onOpenCostSheet = if (session.on("projects")) ({ leadId, unit, discount -> nav.navigate(ShellRoutes.costSheet(leadId, unit, discount)) }) else null,
                            onOpenBooking = if (SalesNav.bookingsAllowed(session)) ({ b -> nav.navigate(SalesNav.booking(b)) }) else null,
                            onOpenProject = { p -> openPath("/projects/$p", "Projects") },
                        )
                        if (open == "visit") {
                            if (!SalesNav.visitsAllowed(session) || session.viewOnly) LaunchedEffect(Unit) { open = "" }
                            else BookVisitSheet(graph, session, id, lead) { open = "" }
                        }
                    }
                    composable("more") {
                        // Call sync is for employees only (contract A.3): admins never see the row and can't open call sync's sign-in.
                        val callSyncAllowed = session.on("calls") && RecordingsGate.visible(session.user.role, session.me.callSync)
                        val callSyncStatus = remember(route) { if (callSyncAllowed) CallSync.status(context) else null }
                        MoreScreen(
                            session = session,
                            version = BuildConfig.VERSION_NAME,
                            theme = theme,
                            update = update,
                            callSyncOn = callSyncStatus?.signedIn,
                            onTheme = { scope.launch { graph.prefs.setTheme(it) } },
                            onOpenSection = { s -> openPath(s.path, s.label) },
                            onPermissions = { nav.navigate("permissions") },
                            onNotifications = { nav.navigate("notifications") },
                            onCallSync = { if (callSyncAllowed) vm.openCallSync { code -> CallSync.open(context, code) } },
                            onCheckUpdate = { nav.navigate("update") { launchSingleTop = true } },
                            onDownloadUpdate = { nav.navigate("update") { launchSingleTop = true } },
                            onSignOut = { vm.signOut() },
                            onAlerts = { nav.navigate("alerts") { launchSingleTop = true } },
                            onRecordings = if (session.on("calls") && RecordingsGate.visible(session.user.role, session.me.callSync)) ({
                                nav.navigate(RecordingsRoutes.SETUP) { launchSingleTop = true }
                            }) else null,
                            onDisplay = { nav.navigate("display") { launchSingleTop = true } },
                        )
                    }
                    composable(
                        ShellRoutes.ASSISTANT,
                        arguments = listOf(
                            navArgument("listen") { type = NavType.BoolType; defaultValue = false },
                            navArgument("q") { type = NavType.StringType; defaultValue = "" },
                            navArgument("lead") { type = NavType.LongType; defaultValue = -1L },
                        ),
                    ) { e ->
                        if (!aiUsable) {
                            LaunchedEffect(Unit) { nav.popBackStack() }
                        } else {
                            val leadId = e.arguments?.getLong("lead")?.takeIf { it > 0 }
                            // One assistant per voice hub (and per lead it is asked about): a new hub gets a fresh one.
                            val assistant: AssistantViewModel = viewModel(key = "assistant-${System.identityHashCode(voice)}-${leadId ?: 0}") {
                                AssistantViewModel(AiRepository(graph.client), voice, graph.prefs, session.me.user.role, leadId)
                            }
                            // "Ask AI" on a lead: ask its question once, like the web's openAssistant(prompt).
                            var asked by rememberSaveable { mutableStateOf(false) }
                            val question = e.arguments?.getString("q").orEmpty()
                            LaunchedEffect(question) { if (question.isNotBlank() && !asked) { asked = true; assistant.askTyped(question) } }
                            AssistantScreen(
                                assistant,
                                AssistantNav(back = { nav.popBackStack() }),
                                startListening = e.arguments?.getBoolean("listen") == true,
                            )
                        }
                    }
                    composable("permissions") {
                        val permCtx = remember(session) { PermContext.of(session, android.os.Build.VERSION.SDK_INT) }
                        val st = remember { if (session.on("calls") && permCtx.isEmployee) CallSync.status(context) else null }
                        PermissionsScreen(
                            onboarding = false,
                            onDone = { nav.popBackStack() },
                            permContext = permCtx,
                            callSync = st?.let { CallSyncRow(it.signedIn, false) { vm.openCallSync { code -> CallSync.open(context, code) } } },
                            extra = {
                                if (session.on("calls")) RecordingsOnboardingSection(session.user.role, session.me.callSync, onOpenSetup = {
                                    nav.navigate(RecordingsRoutes.SETUP) { launchSingleTop = true }
                                })
                                // Strong alerts have their own screen with test buttons, sound and quiet hours.
                                CrmButton("Alert settings", { nav.navigate("alerts") { launchSingleTop = true } }, Modifier.fillMaxWidth(), ButtonVariant.Soft)
                            },
                        )
                    }
                    composable("notifications") {
                        LaunchedEffect(Unit) {
                            vm.loadNotifications()
                            graph.live.topics.about("notifications").collect { vm.loadNotifications() }
                        }
                        val ui by vm.notifications.collectAsStateWithLifecycle()
                        NotificationsScreen(ui, onBack = { nav.popBackStack() }, onRefresh = { vm.loadNotifications() }, onReadAll = { vm.markAllRead() }) { n ->
                            nav.openLink(n.link, setPreset, nativeFor) { scope.launch { snackbar.showSnackbar(unavailable) } }
                        }
                    }
                    composable("search") {
                        val search: SearchViewModel = viewModel { SearchViewModel(ScreenIndex.forSession(session), { q -> graph.client.api.leads(q) }) }
                        SearchScreen(search, onBack = { nav.popBackStack() }, onOpenLead = openLead) { s ->
                            when (val t = s.target) {
                                is ScreenTarget.Route -> if (TabDest.of(t.route) != null && flow.tabs.any { it.route == t.route }) nav.navigateTab(t.route)
                                    else nav.navigate(t.route) { launchSingleTop = true }
                                is ScreenTarget.Path -> openPath(t.path, s.title)
                            }
                        }
                    }
                    composable("display") { DisplayScreen(onBack = { nav.popBackStack() }, onTour = { nav.navigate("tour") }) }
                    composable("tour") { TourScreen(onDone = { nav.popBackStack() }) }
                    composable("update") {
                        val updater = remember { AppUpdater(context.applicationContext, graph.client.http, vm.updateUrl()) }
                        val upd: UpdateViewModel = viewModel { UpdateViewModel(BuildConfig.VERSION_NAME, { graph.client.public.appInfo() }, updater) }
                        UpdateScreen(upd, onBack = { nav.popBackStack() })
                    }
                    // ---- Phase 2-3 native screens ----
                    // Hot leads, My work queue, Campaign leads, WhatsApp inbox.
                    WorkRoutes.register(this, graph, session, nav, openLead = openLead, openCalls = { nav.navigateTab("calls") })
                    // Site visits, calendar, bookings (+ receipts), payment follow-up, projects + inventory.
                    salesScreens(nav, graph, session, openLead, isTab = { r -> flow.tabs.any { it.route == r } })
                    // Performance, team, duplicates, approvals, partners, redevelopment, files, reports, calls dashboard, account.
                    manageDestinations(
                        graph, session, nav, openLead = openLead, openFollowUps = { nav.navigateTab("followups") },
                        userPermissions = if (session.can("user.manage")) ({ id, name, role -> nav.navigate(ShellRoutes.userPermissions(id, name, role)) }) else null,
                    )
                    // Call recordings + Test call recording (employees only; the screens check again).
                    recordingsScreens(
                        nav, role = { session.user.role }, flag = { session.me.callSync }, client = graph.client,
                        onConnectCallSync = { vm.openCallSync { code -> CallSync.open(context, code) } },
                    )
                    // Strong alerts settings (everyone).
                    composable("alerts") { AlertsSettingsRoute(graph, onBack = { nav.popBackStack() }) }
                    // ---- Admin pages (each screen checks its permission again; the server checks every save) ----
                    // Company Settings hub and its tabs (?tab= deep link, web names).
                    composable(
                        ShellRoutes.SETTINGS,
                        arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "" }),
                    ) { e ->
                        SettingsScreen(graph, session, onBack = { nav.popBackStack() }, initialTab = e.arguments?.getString("tab")?.takeIf { it.isNotBlank() }, onOpenLead = openLead)
                    }
                    // Security alerts and the Data and security tabs (?tab= SecurityTab name).
                    composable(ShellRoutes.SECURITY_ALERTS) {
                        com.archstone.connect.ui.admin.security.SecurityAlertsScreen(
                            graph, session, onBack = { nav.popBackStack() }, onOpenLead = openLead,
                            onOpenSecuritySettings = { nav.navigate("settings/security?tab=Security") { launchSingleTop = true } },
                        )
                    }
                    composable(
                        ShellRoutes.SECURITY_SETTINGS,
                        arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "" }),
                    ) { e ->
                        com.archstone.connect.ui.admin.security.SecuritySettingsScreen(
                            graph, session, onBack = { nav.popBackStack() },
                            initial = e.arguments?.getString("tab")?.takeIf { it.isNotBlank() }, onOpenLead = openLead,
                        )
                    }
                    // Calls admin tabs (?tab= web key) and Settings, Calls and AI on its own.
                    composable(
                        ShellRoutes.ADMIN_CALLS,
                        arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "" }),
                    ) { e ->
                        com.archstone.connect.ui.admin.calls.AdminCallsScreen(
                            graph, session, onBack = { nav.popBackStack() },
                            start = com.archstone.connect.ui.admin.calls.CallsAdminRules.Tab.entries.firstOrNull { it.name.equals(e.arguments?.getString("tab"), ignoreCase = true) },
                            onOpenLead = openLead,
                            onOpenTeam = { openPath("/team", "Team") },
                        )
                    }
                    composable(ShellRoutes.CALLS_AI) {
                        com.archstone.connect.ui.admin.calls.CallsAiSettingsScreen(
                            graph, session, onBack = { nav.popBackStack() },
                            onOpenConnections = { nav.navigate("settings/security?tab=Integrations") { launchSingleTop = true } },
                        )
                    }
                    // AI Command Center and AI Audit.
                    composable(ShellRoutes.AI_CENTER) {
                        com.archstone.connect.ui.admin.ai.AiCenterScreen(
                            graph, onBack = { nav.popBackStack() }, session = session,
                            onOpenAudit = { nav.navigate("ai-audit") { launchSingleTop = true } },
                            onOpenIntegrations = { nav.navigate("settings/security?tab=Integrations") { launchSingleTop = true } },
                        )
                    }
                    composable(ShellRoutes.AI_AUDIT) {
                        com.archstone.connect.ui.admin.ai.AiAuditScreen(
                            graph, onBack = { nav.popBackStack() }, session = session,
                            onOpenCenter = { nav.navigate("ai-center") { launchSingleTop = true } },
                        )
                    }
                    // Marketing AI, Broadcasts + templates, Lead routing (?tab= web key).
                    composable(ShellRoutes.MARKETING, arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "" })) { e ->
                        com.archstone.connect.ui.admin.marketing.MarketingScreen(
                            graph, session, onBack = { nav.popBackStack() },
                            initialTab = e.arguments?.getString("tab")?.takeIf { it.isNotBlank() } ?: "team",
                        )
                    }
                    composable(ShellRoutes.BROADCASTS, arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "" })) { e ->
                        com.archstone.connect.ui.admin.broadcasts.BroadcastsScreen(
                            graph, session, onBack = { nav.popBackStack() },
                            initialTab = e.arguments?.getString("tab")?.takeIf { it.isNotBlank() } ?: "campaigns",
                        )
                    }
                    composable(ShellRoutes.ROUTING, arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "" })) { e ->
                        com.archstone.connect.ui.admin.routing.LeadRoutingScreen(
                            graph, session, onBack = { nav.popBackStack() },
                            onOpenLeads = { q -> nav.openLink("/leads?$q", setPreset, nativeFor) },
                            initialTab = e.arguments?.getString("tab")?.takeIf { it.isNotBlank() } ?: "campaigns",
                        )
                    }
                    // Duty & Bulletin, Monitor, Calling lists, Permissions, Cost sheet.
                    composable(ShellRoutes.WORKPLACE) {
                        com.archstone.connect.ui.admin.workplace.WorkplaceScreen(graph, session, onBack = { nav.popBackStack() })
                    }
                    composable(ShellRoutes.MONITOR) {
                        com.archstone.connect.ui.admin.monitor.MonitorScreen(
                            graph, session,
                            com.archstone.connect.ui.admin.monitor.MonitorNav(
                                back = { nav.popBackStack() }, openLead = openLead,
                                openInbox = openInbox,
                                openCampaigns = { openPath("/campaigns", "Broadcasts") },
                            ),
                        )
                    }
                    composable(
                        ShellRoutes.DIAL_LISTS,
                        arguments = listOf(
                            navArgument("list") { type = NavType.LongType; defaultValue = -1L },
                            navArgument("now") { type = NavType.BoolType; defaultValue = false },
                        ),
                    ) { e ->
                        com.archstone.connect.ui.admin.dialer.DialerScreen(
                            graph, session,
                            com.archstone.connect.ui.admin.dialer.DialerNav(back = { nav.popBackStack() }, openLead = openLead),
                            startList = e.arguments?.getLong("list")?.takeIf { it > 0 },
                            startNow = e.arguments?.getBoolean("now") == true,
                        )
                    }
                    composable(ShellRoutes.PERMISSIONS) {
                        com.archstone.connect.ui.admin.permissions.RolePermissionsScreen(graph, onBack = { nav.popBackStack() })
                    }
                    composable(
                        ShellRoutes.USER_PERMISSIONS,
                        arguments = listOf(
                            navArgument("id") { type = NavType.LongType },
                            navArgument("name") { type = NavType.StringType; defaultValue = "" },
                            navArgument("role") { type = NavType.StringType; defaultValue = "" },
                        ),
                    ) { e ->
                        com.archstone.connect.ui.admin.permissions.UserPermissionsScreen(
                            graph, e.arguments?.getLong("id") ?: 0L, e.arguments?.getString("name").orEmpty(),
                            e.arguments?.getString("role").orEmpty(), onBack = { nav.popBackStack() },
                        )
                    }
                    composable(
                        ShellRoutes.COST_SHEET,
                        arguments = listOf(
                            navArgument("lead") { type = NavType.LongType },
                            navArgument("unit") { type = NavType.LongType; defaultValue = -1L },
                            navArgument("discount") { type = NavType.FloatType; defaultValue = 0f },
                        ),
                    ) { e ->
                        com.archstone.connect.ui.admin.costsheet.CostSheetScreen(
                            graph, session, e.arguments?.getLong("lead") ?: 0L, e.arguments?.getLong("unit")?.takeIf { it > 0 },
                            discount = (e.arguments?.getFloat("discount") ?: 0f).toDouble(), onBack = { nav.popBackStack() },
                        )
                    }
                    // Two-factor sign-in (My Account): set up, recovery codes, turn off.
                    composable(ShellRoutes.TWO_FACTOR) {
                        TwoFactorScreen(
                            graph, session, forced = false, onDone = { nav.popBackStack() },
                            onSignOut = { vm.signOut() }, onBack = { nav.popBackStack() },
                        )
                    }
                    extras.routes(this, shellNav)
                }
            }
        }
    }

    // The (+) sheet and what it opens.
    if (quickOpen) QuickActionSheet(quickActions, onQuick, onDismiss = { quickOpen = false })
    when (val a = quick) {
        null, QuickAction.AskAi -> Unit
        QuickAction.AddLead -> {
            val add: AddLeadViewModel = viewModel(key = "quick-add-${session.user.id}") { AddLeadViewModel { b -> FlowApi.create(graph.client).createLead(b) } }
            val already = stringResource(R.string.flow_add_lead_exists)
            AddLeadSheet(add, onDismiss = { quick = null }) { id, existed ->
                quick = null
                if (existed) scope.launch { snackbar.showSnackbar(already) }
                graph.live.emit("leads")
                if (id > 0) openLead(id)
            }
        }
        else -> {
            val pick: LeadPickerViewModel = viewModel(key = "quick-pick-${a.key}") { LeadPickerViewModel({ q -> graph.client.api.leads(q) }) }
            LeadPickerSheet(a, pick, onDismiss = { quick = null }) { id ->
                quick = null
                nav.navigate(leadActionRoute(id, a.key))
            }
        }
    }
    }
}

/** "Book visit" from the + sheet: the visits screen's own scheduling sheet, with this lead already chosen. */
@Composable
private fun BookVisitSheet(graph: AppGraph, session: Session, leadId: Long, lead: LeadDetailViewModel, onDone: () -> Unit) {
    val visits: VisitsViewModel = viewModel(key = "lead-visit-$leadId") { VisitsViewModel(graph, session) }
    LaunchedEffect(visits) { visits.loadProjects() }
    val vui by visits.ui.collectAsStateWithLifecycle()
    val busy by visits.busy.collectAsStateWithLifecycle()
    val detail by lead.ui.collectAsStateWithLifecycle()
    Messages(visits.messages)
    val l = detail.detail?.lead
    // An admin on a shared lead says whose visit it is. The lead page asks before it opens this; the + sheet comes straight here.
    val people by lead.people.ui.collectAsStateWithLifecycle()
    var person by remember { mutableStateOf(lead.visitFor) }
    val done = { lead.visitFor = null; onDone() }
    if (person == null && SharedRules.adminOn(session, detail.extras)) {
        WhosePartSheet("Whose site visit?", people, office = false, openOnly = true, onRetry = lead.people::reload, onDismiss = done) { id -> person = people.page?.people?.firstOrNull { it.userId == id } }
        return
    }
    ScheduleVisitSheet(graph, visits, vui.projects, busy, initial = Customer(leadId, l?.name.orEmpty(), l?.phone.orEmpty(), l?.stage.orEmpty()),
        personId = person?.userId, projectId = person?.project?.id, onDone = done)
}
