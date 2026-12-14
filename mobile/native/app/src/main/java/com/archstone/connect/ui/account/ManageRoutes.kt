package com.archstone.connect.ui.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.ui.approvals.ApprovalsScreen
import com.archstone.connect.ui.callsdash.CallsDashboardScreen
import com.archstone.connect.ui.duplicates.DuplicatesScreen
import com.archstone.connect.ui.files.FilesScreen
import com.archstone.connect.ui.partners.PartnersScreen
import com.archstone.connect.ui.performance.PerformanceScreen
import com.archstone.connect.ui.redevelopment.RedevelopmentScreen
import com.archstone.connect.ui.reports.ReportsScreen
import com.archstone.connect.ui.team.TeamScreen

/** Route builders for the manage screens (the integrator's NavHost uses these strings). */
object ManageRoutes {
    const val PERFORMANCE = "performance?owner={owner}"
    const val DUPLICATES = "duplicates?lead={lead}"
    const val TEAM = "team"
    const val APPROVALS = "approvals"
    const val PARTNERS = "partners"
    const val REDEVELOPMENT = "redevelopment"
    const val FILES = "files"
    const val REPORTS = "reports"
    const val CALLS = "callsdash"
    const val ACCOUNT = "account"

    fun performance(owner: Long? = null) = if (owner != null) "performance?owner=$owner" else "performance"
    fun duplicates(lead: Long? = null) = if (lead != null) "duplicates?lead=$lead" else "duplicates"

    /** Every route these screens register, as the NavHost sees them (with argument placeholders). */
    val ALL = listOf(PERFORMANCE, DUPLICATES, TEAM, APPROVALS, PARTNERS, REDEVELOPMENT, FILES, REPORTS, CALLS, ACCOUNT)
}

/**
 * Adds the ten manage screens to a NavHost. Each screen checks [ManageSections] again and leaves when the signed-in
 * person may not open it (a stale link, a role change), so a route reached from a notification never shows a page the
 * web would hide. [openLead] and [openFollowUps] go to the app's own Lead and Follow-ups screens.
 */
fun NavGraphBuilder.manageDestinations(
    graph: AppGraph,
    session: Session,
    nav: NavHostController,
    openLead: (Long) -> Unit,
    openFollowUps: (Long?) -> Unit,
    /** One person's permission overrides (Team -> Permissions); null = not offered. */
    userPermissions: ((Long, String, String) -> Unit)? = null,
) {
    val manageNav = ManageNav(
        back = { nav.popBackStack() },
        lead = openLead,
        followUps = openFollowUps,
        performance = { owner -> nav.navigate(ManageRoutes.performance(owner)) },
        userPermissions = userPermissions,
    )
    val gated: NavGraphBuilder.(String, String, @Composable () -> Unit) -> Unit = { route, key, content ->
        composable(route) { Guard(session, key, manageNav) { content() } }
    }
    composable(
        ManageRoutes.PERFORMANCE,
        arguments = listOf(navArgument("owner") { type = NavType.LongType; defaultValue = -1L }),
    ) { e ->
        val owner = e.arguments?.getLong("owner")?.takeIf { it > 0 }
        Guard(session, "performance", manageNav) { PerformanceScreen(graph, session, manageNav, owner) }
    }
    composable(
        ManageRoutes.DUPLICATES,
        arguments = listOf(navArgument("lead") { type = NavType.LongType; defaultValue = -1L }),
    ) { e ->
        val lead = e.arguments?.getLong("lead")?.takeIf { it > 0 }
        Guard(session, "duplicates", manageNav) { DuplicatesScreen(graph, session, manageNav, lead) }
    }
    gated(ManageRoutes.TEAM, "team") { TeamScreen(graph, session, manageNav) }
    gated(ManageRoutes.APPROVALS, "approvals") { ApprovalsScreen(graph, session, manageNav) }
    gated(ManageRoutes.PARTNERS, "partners") { PartnersScreen(graph, session, manageNav) }
    gated(ManageRoutes.REDEVELOPMENT, "redevelopment") { RedevelopmentScreen(graph, session, manageNav) }
    gated(ManageRoutes.FILES, "files") { FilesScreen(graph, session, manageNav) }
    gated(ManageRoutes.REPORTS, "reports") { ReportsScreen(graph, session, manageNav) }
    gated(ManageRoutes.CALLS, "callsdash") { CallsDashboardScreen(graph, session, manageNav) }
    gated(ManageRoutes.ACCOUNT, "account") { AccountScreen(graph, session, manageNav) }
}

@Composable
private fun Guard(session: Session, key: String, nav: ManageNav, content: @Composable () -> Unit) {
    val allowed = ManageSections.ALL.firstOrNull { it.route == key }?.allowed?.invoke(session) ?: false
    if (allowed) content() else LaunchedEffect(Unit) { nav.back() }
}
