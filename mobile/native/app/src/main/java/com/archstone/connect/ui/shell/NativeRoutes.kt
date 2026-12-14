package com.archstone.connect.ui.shell

import android.net.Uri

/** Where a CRM web path opens in the app: always a native screen, or nowhere (no screen for that path). */
sealed interface Destination {
    /** A native screen's nav route. */
    data class Native(val route: String) : Destination

    /** No native screen takes this path (an unknown or retired web path). The app stays where it is. */
    data class Unknown(val path: String) : Destination
}

/**
 * The phase-1 part of the path map (the shell's own tabs). Everything else is in [AppRoutes], which asks each
 * feature's resolver with the person's gates. Extra screens may [register] a path, or a "/projects/{id}" pattern.
 */
object NativeRoutes {
    private val routes = LinkedHashMap<String, String>().apply {
        put("/", "home")
        put("/leads", "leads")
        put("/hot", "leads")
        put("/followups", "followups")
        put("/dial", "calls")
        put("/notifications", "notifications")
        put("/assistant", "assistant?listen=false")
    }

    @Synchronized fun register(path: String, route: String) { routes[normalise(path)] = route }

    @Synchronized fun registered(): Map<String, String> = LinkedHashMap(routes)

    /** "/leads?x=1#y" → "/leads"; trailing slash dropped; always starts with "/". */
    fun normalise(path: String): String {
        val p = path.substringBefore('#').substringBefore('?').trim()
        val withSlash = if (p.startsWith("/")) p else "/$p"
        return if (withSlash.length > 1) withSlash.trimEnd('/') else withSlash
    }

    /** Exact registered paths first, then a registered "/x/{id}" pattern with the id filled in, else [Destination.Unknown]. */
    @Synchronized
    fun resolve(path: String): Destination {
        val p = normalise(path)
        routes[p]?.let { return Destination.Native(it) }
        routes.entries.firstOrNull { (k, _) -> k.contains('{') && matches(k, p) }?.let { (k, v) -> return Destination.Native(fill(k, v, p)) }
        return Destination.Unknown(p)
    }

    private fun matches(pattern: String, path: String): Boolean {
        val a = pattern.trim('/').split('/')
        val b = path.trim('/').split('/')
        return a.size == b.size && a.indices.all { i -> a[i].startsWith("{") || a[i] == b[i] }
    }

    private fun fill(pattern: String, route: String, path: String): String {
        val a = pattern.trim('/').split('/')
        val b = path.trim('/').split('/')
        var out = route
        a.indices.forEach { i -> if (a[i].startsWith("{")) out = out.replace(a[i], Uri.encode(b[i])) }
        return out
    }
}
