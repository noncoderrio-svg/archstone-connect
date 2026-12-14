package com.archstone.connect.ui.shell

import android.net.Uri
import com.archstone.connect.data.CrmSections
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.calls.CallsAdminRules
import com.archstone.connect.ui.admin.security.securityRouteFor

/** Native nav routes of the screens the shell hosts itself (admin pages, two-factor, the assistant, a lead). */
object ShellRoutes {
    const val SETTINGS = "settings?tab={tab}"
    const val SECURITY_ALERTS = "security-alerts"
    const val SECURITY_SETTINGS = "settings/security?tab={tab}"
    const val ADMIN_CALLS = "admin-calls?tab={tab}"
    const val CALLS_AI = "settings/calls-ai"
    const val AI_CENTER = "ai-center"
    const val AI_AUDIT = "ai-audit"
    const val MARKETING = "marketing?tab={tab}"
    const val BROADCASTS = "broadcasts?tab={tab}"
    const val ROUTING = "routing?tab={tab}"
    const val WORKPLACE = "ops/workplace"
    const val MONITOR = "ops/monitor"
    const val DIAL_LISTS = "ops/dial?list={list}&now={now}"
    const val PERMISSIONS = "ops/permissions"
    const val USER_PERMISSIONS = "ops/user-permissions/{id}?name={name}&role={role}"
    const val COST_SHEET = "ops/costsheet/{lead}?unit={unit}&discount={discount}"
    const val TWO_FACTOR = "account/2fa"
    const val ASSISTANT = "assistant?listen={listen}&q={q}&lead={lead}"

    fun userPermissions(id: Long, name: String, role: String) =
        "ops/user-permissions/$id?name=${Uri.encode(name)}&role=${Uri.encode(role)}"

    fun costSheet(lead: Long, unit: Long, discount: Double) = "ops/costsheet/$lead?unit=$unit&discount=$discount"
}

fun leadRoute(id: Long) = "lead/$id"

/** A lead with a sheet to open on arrival (quick actions): open = call | followup | visit. */
fun leadActionRoute(id: Long, open: String) = "lead/$id?open=${Uri.encode(open)}"

/**
 * The native AI assistant. [listen] = start listening at once (the floating mic); [question] = ask this at once
 * (the lead page's "Ask AI"); [lead] = the lead the question is about (sent as lead_id, like the web on /leads/:id).
 */
fun assistantRoute(listen: Boolean = false, question: String? = null, lead: Long? = null): String {
    val q = question?.trim().orEmpty()
    return "assistant?listen=$listen" + (if (q.isNotEmpty()) "&q=${Uri.encode(q)}" else "") + (if (lead != null && lead > 0) "&lead=$lead" else "")
}

/** The web assistant page (and its sub-pages) open the native assistant. */
fun isAssistantPath(path: String) = path == "/assistant" || path.startsWith("/assistant?") || path.startsWith("/assistant#") || path.startsWith("/assistant/")

/** The native Settings hub, optionally opened on a tab (web name, e.g. "Rules"). */
fun settingsRoute(tab: String? = null) = "settings?tab=${Uri.encode(tab.orEmpty())}"

/**
 * Web /calls?tab=queue|phones|trash|access -> the native calls admin page on that tab, for people the tab's
 * permission allows (web Calls.tsx). Other /calls tabs (overview, calls, recordings) go to the calls dashboard.
 */
fun adminCallsRouteFor(path: String, session: Session? = null): String? {
    if (NativeRoutes.normalise(path) != "/calls") return null
    val tab = Uri.parse(path).getQueryParameter("tab")?.lowercase() ?: return null
    val t = CallsAdminRules.Tab.entries.firstOrNull { it.name.equals(tab, ignoreCase = true) } ?: return null
    if (session != null && (!session.on("calls") || !CallsAdminRules.tabAllowed(t, session::can))) return null
    return "admin-calls?tab=${Uri.encode(tab)}"
}

/**
 * Web /marketing, /campaigns and /routing (each with ?tab=) -> the native Marketing AI, Broadcasts and Lead routing
 * screens, only for people the web menu shows them to (CrmSections rules); the server checks again.
 */
fun growthRouteFor(path: String, session: Session): String? {
    val p = NativeRoutes.normalise(path)
    val route = when (p) { "/marketing" -> "marketing"; "/campaigns" -> "broadcasts"; "/routing" -> "routing"; else -> return null }
    if (CrmSections.ALL.firstOrNull { it.path == p }?.allowed(session) != true) return null
    val tab = Uri.parse(path).getQueryParameter("tab")?.lowercase().orEmpty()
    return "$route?tab=${Uri.encode(tab)}"
}

/**
 * Web /workplace, /monitor, /dial?lists (calling lists), /permissions and /leads/:id/cost-sheet?unit=&discount= ->
 * the native Duty & Bulletin, Monitor, Calling lists, Role permissions and Cost sheet screens, with the web gates;
 * each screen and the server check again.
 */
fun opsRouteFor(path: String, session: Session): String? {
    val p = NativeRoutes.normalise(path)
    val uri = Uri.parse(path)
    COST_SHEET.matchEntire(p)?.let { m ->
        if (!session.on("projects")) return null
        val unit = uri.getQueryParameter("unit")?.toLongOrNull() ?: -1L
        val discount = uri.getQueryParameter("discount")?.toDoubleOrNull() ?: 0.0
        return ShellRoutes.costSheet(m.groupValues[1].toLong(), unit, discount)
    }
    return when (p) {
        "/workplace" -> "ops/workplace".takeIf {
            (session.on("duty") && session.can("duty.manage")) || (session.on("bulletin") && session.can("bulletin.manage"))
        }
        "/monitor" -> "ops/monitor".takeIf { session.on("monitor") && session.can("whatsapp.monitor") }
        "/dial" -> "ops/dial".takeIf { session.on("dialer") && uri.getQueryParameter("lists") != null }
        "/dial/lists" -> "ops/dial".takeIf { session.on("dialer") }
        "/permissions" -> "ops/permissions".takeIf { session.can("user.manage") }
        else -> null
    }
}

private val COST_SHEET = Regex("""^/leads/(\d{1,12})/cost-sheet$""")
private val LEAD_PAGE = Regex("""^/leads/(\d{1,12})$""")

/**
 * The one map from a CRM web path (web/src/main.tsx routes, notification links, More, search, Home tiles) to the
 * app's native screen for this person. Null = no screen this person may open (an unknown path, or a page the web
 * would hide for their role, permissions or company features); the caller then stays where it is. Never a web page.
 */
object AppRoutes {
    fun forPath(path: String, session: Session, aiUsable: Boolean = session.aiEnabled && session.can("ai.use")): String? {
        val p = NativeRoutes.normalise(path)
        if (isAssistantPath(path)) return if (aiUsable) assistantRoute() else null
        FeatureRoutes.leadAction(path)?.let { (id, open) -> return leadActionRoute(id, open) }
        LEAD_PAGE.matchEntire(p)?.let { return leadRoute(it.groupValues[1].toLong()) }
        when (p) {
            "/ai-center" -> return ShellRoutes.AI_CENTER.takeIf { session.on("ai") && session.can("settings.manage") }
            "/ai-audit" -> return ShellRoutes.AI_AUDIT.takeIf { session.on("ai") && session.can("settings.manage") }
            "/account/2fa" -> return ShellRoutes.TWO_FACTOR
            CrmSections.CALLS_ADMIN -> return CallsAdminRules.tabs(session::can).firstOrNull()?.takeIf { session.on("calls") }
                ?.let { "admin-calls?tab=${it.name.lowercase()}" }
        }
        if (p.startsWith("/ai-center/")) return ShellRoutes.AI_CENTER.takeIf { session.on("ai") && session.can("settings.manage") }
        opsRouteFor(path, session)?.let { return it }
        growthRouteFor(path, session)?.let { return it }
        adminCallsRouteFor(path, session)?.let { return it }
        securityRouteFor(path)?.let { r ->
            val ok = if (r == ShellRoutes.SECURITY_ALERTS) session.user.role == "admin" else session.can("settings.manage")
            return r.takeIf { ok }
        }
        if (p == "/settings") return if (session.can("settings.manage")) settingsRoute(Uri.parse(path).getQueryParameter("tab")) else null
        FeatureRoutes.forPath(path, session)?.let { return it }
        return (NativeRoutes.resolve(path) as? Destination.Native)?.route
    }
}
