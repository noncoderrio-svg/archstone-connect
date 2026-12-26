package com.archstone.connect.data

/**
 * Every other part of the CRM, listed on the More screen (and in search), grouped like the web sidebar
 * (web/src/components/Layout.tsx NAV: Daily work, Sales, Growth, Admin) plus Account. Each opens its native screen.
 * Same rules as the web menu: a page shows when its feature is on, the person has its permission, and their role
 * is listed; admin pages therefore show to admins (and whoever the admin gave that permission) only.
 */
data class CrmSection(
    val path: String,
    val label: String,
    val group: String,
    val icon: String,
    val need: String? = null,
    val roles: Set<String>? = null,
    val feature: String? = null,
    val show: ((Session) -> Boolean)? = null,
) {
    fun allowed(s: Session): Boolean =
        (feature == null || s.on(feature)) && (need == null || s.can(need)) &&
            (roles == null || s.user.role in roles) && (show == null || show.invoke(s))
}

object CrmSections {
    private val LEAD = setOf("admin") + Session.LEAD_ROLES
    private val CLOSING = setOf("admin") + Session.CLOSING_ROLES
    private val BOOKING = setOf("admin", "site_head", "sourcing_manager", "closing_manager", "payment_followup")

    /** The calls admin page (no web path of its own: the web shows these as /calls tabs). */
    const val CALLS_ADMIN = "/calls/admin"
    private val CALLS_ADMIN_NEEDS = listOf("recording.manage", "calls.monitor", "calls.delete", "user.manage")

    val ALL = listOf(
        CrmSection("/assistant", "Ask AI", "Daily work", "ai", need = "ai.use", feature = "ai"),
        CrmSection("/queue", "My work queue", "Daily work", "queue", roles = LEAD),
        CrmSection("/hot", "Hot leads", "Daily work", "flame", roles = LEAD + "site_head"),
        CrmSection("/campaign-leads", "Campaign leads", "Daily work", "list", roles = LEAD, feature = "dialer"),
        CrmSection("/inbox", "WhatsApp Inbox", "Daily work", "chat"),
        // The web /dial lists page (the Calling tab stays the one-by-one session).
        CrmSection("/dial/lists", "Calling lists", "Daily work", "phone", roles = LEAD, feature = "dialer"),
        CrmSection("/performance", "Performance", "Daily work", "award", roles = LEAD, feature = "performance"),
        CrmSection("/visits", "Site Visits", "Sales", "visit", feature = "visits"),
        CrmSection("/calendar", "Calendar", "Sales", "calendar", feature = "calendar"),
        CrmSection("/projects", "Projects & Units", "Sales", "building", feature = "projects"),
        CrmSection("/files", "Property Files", "Sales", "folder", feature = "files"),
        CrmSection("/approvals", "Approvals", "Sales", "approval", roles = CLOSING, feature = "approvals"),
        CrmSection("/bookings", "Bookings", "Sales", "booking", roles = BOOKING, feature = "bookings"),
        CrmSection("/payments", "Payment Follow-up", "Sales", "wallet", need = "payment.followup", feature = "payments"),
        CrmSection("/leads/duplicates", "Duplicates", "Sales", "duplicate"),
        CrmSection("/routing", "Lead Routing", "Growth", "route", need = "settings.manage", feature = "routing"),
        CrmSection("/marketing", "Marketing AI", "Growth", "ai", feature = "marketing", show = { it.can("marketing.use") }),
        CrmSection("/campaigns", "Broadcasts", "Growth", "megaphone", need = "campaign.create", feature = "campaigns"),
        CrmSection("/partners", "Channel Partners", "Growth", "handshake", need = "partner.manage", feature = "partners"),
        CrmSection("/redevelopment", "Redevelopment", "Growth", "landmark", need = "redevelopment.manage", feature = "redevelopment"),
        CrmSection("/reports", "Reports", "Admin", "chart", need = "reports.view", feature = "reports"),
        CrmSection("/monitor", "Monitor", "Admin", "activity", need = "whatsapp.monitor", feature = "monitor"),
        CrmSection("/calls", "Calls", "Admin", "phone", feature = "calls", show = { it.can("calls.monitor") || it.can("recording.manage") }),
        // Web /calls tabs Review queue, Phones, Trash, Access (each tab has its own permission; the screen shows only those).
        CrmSection(CALLS_ADMIN, "Call review & phones", "Admin", "phone", feature = "calls",
            show = { s -> CALLS_ADMIN_NEEDS.any { s.can(it) } }),
        // Wider than the web menu on purpose: managers with reports.view get the native Team screen's Targets tab.
        CrmSection("/team", "Team", "Admin", "team", show = { it.can("user.manage") || (it.can("reports.view") && !it.viewOnly && it.isManager) }),
        CrmSection("/workplace", "Duty & Bulletin", "Admin", "clock",
            show = { (it.on("duty") && it.can("duty.manage")) || (it.on("bulletin") && it.can("bulletin.manage")) }),
        // Role permissions (web Team -> Permissions tab); one person's overrides open from Team -> a person -> Permissions.
        CrmSection("/permissions", "Permissions", "Admin", "shield", need = "user.manage"),
        CrmSection("/ai-center", "AI Command Center", "Admin", "brain", need = "settings.manage", feature = "ai"),
        CrmSection("/ai-audit", "AI Audit", "Admin", "audit", need = "settings.manage", feature = "ai"),
        CrmSection("/security", "Security alerts", "Admin", "shield", roles = setOf("admin")),
        CrmSection("/settings", "Settings", "Admin", "settings", need = "settings.manage"),
        CrmSection("/account", "My Account", "Account", "account"),
        CrmSection("/account/2fa", "Two-factor sign-in", "Account", "shield"),
    )

    fun forSession(s: Session): List<CrmSection> = ALL.filter { it.allowed(s) }
}
