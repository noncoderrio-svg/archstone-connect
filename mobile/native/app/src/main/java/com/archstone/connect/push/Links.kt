package com.archstone.connect.push

/** Where a CRM link (from a notification or the notifications list) opens inside the app. */
sealed interface LinkTarget {
    data object Home : LinkTarget
    data class Lead(val id: Long) : LinkTarget
    data class Leads(val hot: Boolean = false) : LinkTarget
    data object FollowUps : LinkTarget
    data object Calls : LinkTarget
    data object Notifications : LinkTarget
    /** Any other CRM path: the shell opens its native screen (AppRoutes), or stays put when there is none. */
    data class Web(val path: String) : LinkTarget
}

object Links {
    /** Only the CRM's own paths: one leading slash, never "//host" or a full address (device.ts safeLink). */
    fun safe(link: String?): String? {
        val l = link?.trim() ?: return null
        if (!l.startsWith("/") || l.startsWith("//") || l.contains('\\')) return null
        if (l.length > 500 || l.any { it.isISOControl() }) return null
        // "/https://other.site" or "/javascript:x": a scheme hidden after the slash would resolve to another address.
        if (SCHEME_IN_FIRST_SEGMENT.containsMatchIn(l)) return null
        return l
    }

    /**
     * The link without an `open=` action (call / follow-up / visit): a link from outside the app (an intent extra)
     * may navigate, never start something. "/leads/42?open=call&x=1#t" → "/leads/42?x=1#t".
     */
    fun withoutActions(link: String?): String? {
        val l = link ?: return null
        val hash = l.indexOf('#').let { if (it >= 0) l.substring(it) else "" }
        val noHash = l.removeSuffix(hash)
        val q = noHash.indexOf('?')
        if (q < 0) return l
        val kept = noHash.substring(q + 1).split('&').filter { it.isNotEmpty() && !it.substringBefore('=').equals("open", ignoreCase = true) }
        return noHash.substring(0, q) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + hash
    }

    private val SCHEME_IN_FIRST_SEGMENT = Regex("^/[^/?#]*:")
    private val LEAD = Regex("^/leads/(\\d{1,12})/?(?:[?#].*)?$")

    fun target(link: String?): LinkTarget? {
        val l = safe(link) ?: return null
        val path = l.substringBefore('?').substringBefore('#').trimEnd('/').ifEmpty { "/" }
        LEAD.matchEntire(l)?.let { return LinkTarget.Lead(it.groupValues[1].toLong()) }
        return when {
            path == "/" -> LinkTarget.Home
            path == "/followups" -> LinkTarget.FollowUps
            path == "/dial" -> LinkTarget.Calls
            path == "/hot" -> LinkTarget.Leads(hot = true)
            path == "/leads" -> LinkTarget.Leads()
            path == "/notifications" -> LinkTarget.Notifications
            else -> LinkTarget.Web(l)
        }
    }
}
