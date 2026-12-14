package com.archstone.connect.ui.queue

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Session
import com.archstone.connect.ui.campaign.CampaignLeadsScreen
import com.archstone.connect.ui.campaign.CampaignLeadsViewModel
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.hot.HotLeadsScreen
import com.archstone.connect.ui.hot.HotLeadsViewModel
import com.archstone.connect.ui.inbox.InboxListScreen
import com.archstone.connect.ui.inbox.InboxListViewModel
import com.archstone.connect.ui.inbox.InboxThreadScreen
import com.archstone.connect.ui.inbox.InboxThreadViewModel

/** A menu entry for one of these screens (More list, home quick links). */
data class WorkEntry(val route: String, val label: String, val icon: ImageVector, val webPath: String)

/**
 * Navigation for Hot leads, My work queue, Campaign leads and the WhatsApp inbox. The shell calls [register] inside
 * its NavHost and sends CRM links through [forPath], so `/hot`, `/queue`, `/campaign-leads`, `/inbox` and
 * `/inbox/<id>` (notifications, More, lead page) open these native screens instead of the web page.
 */
object WorkRoutes {
    const val HOT = "work/hot"
    const val QUEUE = "work/queue"
    const val CAMPAIGN = "work/campaign"
    const val INBOX = "work/inbox"
    const val THREAD = "work/inbox/{id}"

    fun thread(leadId: Long) = "work/inbox/$leadId"

    /**
     * Android permissions these screens add to the sign-in onboarding: none. Calls use the phase-1 call flow, photos
     * load over the CRM connection, attachments download without a storage permission.
     */
    val ONBOARDING_PERMISSIONS: List<String> = emptyList()

    /**
     * The menu entries this person sees, as the web menu (Layout.tsx NAV) shows them: My work queue and Campaign leads
     * for admin + lead roles (Campaign leads also needs the dialer feature), Hot leads for admin + site head + lead
     * roles, the WhatsApp inbox for everyone.
     */
    fun entries(s: Session): List<WorkEntry> {
        val lead = s.user.role == "admin" || s.user.role in Session.LEAD_ROLES
        return buildList {
            if (lead) add(WorkEntry(QUEUE, "My work queue", CrmIcons.ListChecks, "/queue"))
            if (lead || s.user.role == "site_head") add(WorkEntry(HOT, "Hot leads", CrmIcons.Flame, "/hot"))
            if (lead && s.on("dialer")) add(WorkEntry(CAMPAIGN, "Campaign leads", CrmIcons.List, "/campaign-leads"))
            add(WorkEntry(INBOX, "WhatsApp Inbox", CrmIcons.MessageCircle, "/inbox"))
        }
    }

    /** The native route for a CRM path, or null when it is not one of these screens (or the person can't use it). */
    fun forPath(path: String, s: Session): String? {
        val clean = path.substringBefore('?').substringBefore('#').trimEnd('/').ifEmpty { "/" }
        return when {
            clean == "/hot" -> HOT
            clean == "/queue" -> QUEUE
            clean == "/campaign-leads" -> if (s.on("dialer")) CAMPAIGN else null
            clean == "/inbox" -> INBOX
            clean.startsWith("/inbox/") -> clean.removePrefix("/inbox/").toLongOrNull()?.takeIf { it > 0 }?.let(::thread)
            else -> null
        }
    }

    fun register(
        builder: NavGraphBuilder,
        graph: AppGraph,
        session: Session,
        nav: NavHostController,
        openLead: (Long) -> Unit,
        /** The calling session (Calls tab): "Next best lead" and "Start calling". */
        openCalls: () -> Unit,
    ) = with(builder) {
        val back: () -> Unit = { nav.popBackStack() }
        val dialer = session.on("dialer")
        composable(QUEUE) {
            val vm: WorkQueueViewModel = viewModel { WorkQueueViewModel(graph) }
            WorkQueueScreen(vm, WorkQueueNav(back = back, openLead = openLead, nextBest = if (dialer) openCalls else null))
        }
        composable(HOT) {
            val vm: HotLeadsViewModel = viewModel { HotLeadsViewModel(graph, session) }
            HotLeadsScreen(vm, back, openLead)
        }
        composable(CAMPAIGN) {
            val vm: CampaignLeadsViewModel = viewModel { CampaignLeadsViewModel(graph) }
            CampaignLeadsScreen(vm, back, openLead, startCalling = if (dialer) openCalls else null)
        }
        composable(INBOX) {
            val vm: InboxListViewModel = viewModel { InboxListViewModel(graph, session) }
            InboxListScreen(vm, back) { id -> nav.navigate(thread(id)) }
        }
        composable(THREAD, arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
            val id = e.arguments?.getLong("id") ?: 0L
            val vm: InboxThreadViewModel = viewModel(key = "thread-$id") { InboxThreadViewModel(graph, session, id) }
            InboxThreadScreen(vm, graph, back, openLead)
        }
    }
}
