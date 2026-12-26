package com.archstone.connect.data

/**
 * What the signed-in person may see and do, ported from web/src/lib/auth.tsx: `on(feature)` and `can(action)`.
 * The server enforces every rule again; this only hides what someone can't use.
 */
class Session(val me: Me) {
    val user get() = me.user

    fun on(feature: String): Boolean {
        val all = FEATURE_DEFAULTS + me.features
        // A feature that needs another one is off when that one is off (payments need bookings).
        NEEDS[feature]?.let { if (all[it] == false) return false }
        return all[feature] ?: true
    }

    fun can(action: String): Boolean {
        if (action !in user.permissions) return false
        val feature = ACTION_FEATURE[action] ?: return true
        return on(feature)
    }

    fun hasRole(vararg roles: String) = user.role in roles

    val aiEnabled get() = me.aiEnabled && on("ai")
    val viewOnly get() = user.role == "payment_followup"
    val isManager get() = user.role in MANAGER_ROLES

    companion object {
        val MANAGER_ROLES = setOf("admin", "site_head", "sourcing_manager", "closing_manager")
        val CLOSING_ROLES = setOf("site_head", "sourcing_manager", "closing_manager")
        val LEAD_ROLES = setOf("site_head", "sourcing_manager", "closing_manager", "telecaller")

        /** Features default to on when an older server does not send them (web FEATURE_DEFAULTS). */
        val FEATURE_DEFAULTS = mapOf("marketing" to false, "duty" to false)
        val NEEDS = mapOf("payments" to "bookings")
        val ACTION_FEATURE = mapOf(
            "visit.checkin" to "visits",
            "approval.review" to "approvals",
            "payment.record" to "payments",
            "payment.followup" to "payments",
            "partner.manage" to "partners",
            "redevelopment.manage" to "redevelopment",
            "recording.listen" to "calls",
            "recording.download" to "calls",
            "recording.manage" to "calls",
            "calls.monitor" to "calls",
            "calls.delete" to "calls",
            "media.manage" to "files",
            "ai.use" to "ai",
            "marketing.use" to "marketing",
            "marketing.approve" to "marketing",
        )
    }
}
