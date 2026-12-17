package com.archstone.connect.ui.shell

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AlarmOn
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.SupervisorAccount
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.SupervisorAccount
import androidx.compose.ui.graphics.vector.ImageVector
import com.archstone.connect.R
import com.archstone.connect.data.Session

/** The kind of Home a person gets (contract C.3). */
enum class HomeKind {
    /** Telecaller / sales: calls to make, follow-ups due, new and hot leads, today vs target. */
    MyDay,
    /** Team leader / sales manager / site head / admin: My day plus the team strip and approvals. */
    Manager,
    /** Closing / site roles: My day with today's site visits and bookings first. */
    Site,
    /** Payment follow-up (view-only): payments first. */
    Payments,
}

/** The bottom-bar destinations the app knows. [route] is the Shell's nav route. */
enum class TabDest(val route: String, @StringRes val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    Home("home", R.string.flow_tab_home, Icons.Outlined.Home, Icons.Filled.Home),
    Leads("leads", R.string.flow_tab_leads, Icons.Outlined.Groups, Icons.Filled.Groups),
    Calls("calls", R.string.flow_tab_calls, Icons.Outlined.PhoneInTalk, Icons.Filled.PhoneInTalk),
    FollowUps("followups", R.string.flow_tab_followups, Icons.Outlined.AlarmOn, Icons.Filled.AlarmOn),
    Team("team", R.string.flow_tab_team, Icons.Outlined.SupervisorAccount, Icons.Filled.SupervisorAccount),
    Visits("visits", R.string.flow_tab_visits, Icons.Outlined.Place, Icons.Filled.Place),
    Bookings("bookings", R.string.flow_tab_bookings, Icons.Outlined.EventAvailable, Icons.Filled.EventAvailable),
    Payments("payments", R.string.flow_tab_payments, Icons.Outlined.AccountBalanceWallet, Icons.Filled.AccountBalanceWallet),
    More("more", R.string.flow_tab_more, Icons.Outlined.AccountCircle, Icons.Filled.AccountCircle);

    companion object {
        fun of(route: String) = entries.firstOrNull { it.route == route }
    }
}

/** What a person sees: their Home and their five tabs (the first tab is where the app opens). */
data class RoleFlow(val home: HomeKind, val tabs: List<TabDest>) {
    val start: TabDest get() = tabs.first()
}

object RoleFlows {
    /** Tabs every build has natively (phase 1). Others (Team, Visits, Bookings, Payments) are used once registered. */
    val BUILT_IN = setOf("home", "leads", "calls", "followups", "more")

    val TEAM_ROLES = setOf("admin", "site_head", "sourcing_manager")
    val SITE_ROLES = setOf("closing_manager")

    fun homeFor(s: Session): HomeKind = when {
        s.viewOnly -> HomeKind.Payments
        s.user.role in TEAM_ROLES -> HomeKind.Manager
        s.user.role in SITE_ROLES -> HomeKind.Site
        else -> HomeKind.MyDay
    }

    /**
     * The person's bottom bar. A tab is used only when its screen exists in this build ([available]) and the person may
     * use it (feature on, permission held); otherwise the next choice fills the slot. Always five or fewer, More last.
     */
    fun forSession(s: Session, available: Set<String> = BUILT_IN): RoleFlow {
        fun ok(t: TabDest): Boolean = t.route in available && when (t) {
            TabDest.Calls -> !s.viewOnly && s.on("dialer")
            TabDest.Team -> s.isManager
            TabDest.Visits -> s.on("visits")
            TabDest.Bookings -> s.on("bookings")
            TabDest.Payments -> s.on("payments") && s.can("payment.followup")
            TabDest.FollowUps -> !s.viewOnly
            else -> true
        }
        val home = homeFor(s)
        // Each slot lists its first choice, then what fills it when that can't be used.
        val slots: List<List<TabDest>> = when (home) {
            HomeKind.MyDay -> listOf(listOf(TabDest.Home), listOf(TabDest.Leads), listOf(TabDest.Calls, TabDest.Visits), listOf(TabDest.FollowUps))
            HomeKind.Manager -> listOf(listOf(TabDest.Home), listOf(TabDest.Leads), listOf(TabDest.Team, TabDest.Calls), listOf(TabDest.FollowUps))
            HomeKind.Site -> listOf(
                listOf(TabDest.Home), listOf(TabDest.Leads),
                listOf(TabDest.Visits, TabDest.Calls), listOf(TabDest.Bookings, TabDest.FollowUps),
            )
            HomeKind.Payments -> listOf(listOf(TabDest.Payments, TabDest.Home), listOf(TabDest.Home, TabDest.Leads), listOf(TabDest.Leads, TabDest.Bookings))
        }
        val chosen = mutableListOf<TabDest>()
        slots.forEach { choices -> choices.firstOrNull { ok(it) && it !in chosen }?.let(chosen::add) }
        // A slot left empty (everything off) is filled with the first useful tab not yet there, so the bar stays stable.
        val spare = listOf(TabDest.FollowUps, TabDest.Calls, TabDest.Leads, TabDest.Home)
        while (chosen.size < slots.size) {
            val extra = spare.firstOrNull { ok(it) && it !in chosen } ?: break
            chosen += extra
        }
        if (TabDest.Home !in chosen) chosen.add(0, TabDest.Home)
        return RoleFlow(home, chosen.take(4) + TabDest.More)
    }
}
