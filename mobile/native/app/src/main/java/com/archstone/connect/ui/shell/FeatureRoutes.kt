package com.archstone.connect.ui.shell

import com.archstone.connect.data.Session
import com.archstone.connect.ui.account.ManageSections
import com.archstone.connect.ui.projects.SalesNav
import com.archstone.connect.ui.queue.WorkRoutes

/**
 * The native screens built in phases 2-3, seen from the shell: which CRM web paths they take over (links from
 * notifications, More, Home, search, the lead page) and which bottom-bar tabs they make possible.
 * Each feature keeps its own gates; this only asks them in order.
 */
object FeatureRoutes {
    /**
     * The native route for a CRM path, or null when no phase-2/3 screen covers it (or the person may not open it).
     * Work (hot, queue, campaign leads, inbox) → sales (visits, calendar, bookings, payments, projects) → manage
     * (performance, duplicates, team, approvals, partners, redevelopment, files, reports, calls, account).
     */
    fun forPath(path: String, session: Session): String? {
        WorkRoutes.forPath(path, session)?.let { return it }
        SalesNav.routeFor(path, session)?.let { return it }
        val manage = ManageSections.routeFor(path) ?: return null
        val key = manage.substringBefore('?')
        // A manage page the person can't use falls through to the shell's own handling (never a page the web hides).
        return manage.takeIf { ManageSections.ALL.firstOrNull { it.route == key }?.allowed?.invoke(session) == true }
    }

    /** Bottom-bar routes these features provide for this person (RoleFlows decides which of them become tabs). */
    fun tabRoutes(session: Session): Set<String> = buildSet {
        if (ManageSections.ALL.firstOrNull { it.route == "team" }?.allowed?.invoke(session) == true) add("team")
        if (SalesNav.visitsAllowed(session)) add(SalesNav.VISITS)
        if (SalesNav.bookingsAllowed(session)) add(SalesNav.BOOKINGS)
        if (SalesNav.paymentsAllowed(session)) add(SalesNav.PAYMENTS)
    }

    /** "/leads/12?open=call" (a "Call now" alert): the lead and what to start on arrival, else null. */
    fun leadAction(link: String): Pair<Long, String>? {
        val m = LEAD_ACTION.matchEntire(link) ?: return null
        val id = m.groupValues[1].toLongOrNull() ?: return null
        val open = m.groupValues[2].takeIf { it in setOf("call", "followup", "visit") } ?: return null
        return id to open
    }

    private val LEAD_ACTION = Regex("""^/leads/(\d{1,12})\?(?:.*&)?open=([a-z]+)(?:&.*)?$""")
}
