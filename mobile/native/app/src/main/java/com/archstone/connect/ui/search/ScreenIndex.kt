package com.archstone.connect.ui.search

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.ui.graphics.vector.ImageVector
import com.archstone.connect.data.CrmSections
import com.archstone.connect.data.Session
import com.archstone.connect.ui.more.sectionIcon

/** Where a search result for a screen goes. */
sealed interface ScreenTarget {
    /** A Shell nav route ("followups", "permissions", "display"). */
    data class Route(val route: String) : ScreenTarget

    /** A CRM web path ("/visits"): the Shell opens its native screen (AppRoutes). */
    data class Path(val path: String) : ScreenTarget
}

/** One screen that search can find. [keywords] are extra words people use for it ("dialer" for Calls). */
data class ScreenEntry(
    val id: String,
    val title: String,
    val group: String,
    val icon: ImageVector,
    val target: ScreenTarget,
    val keywords: List<String> = emptyList(),
)

/** The screens a person may open, for search. Same visibility rules as the More list and the bottom bar. */
object ScreenIndex {
    fun forSession(s: Session): List<ScreenEntry> = buildList {
        add(ScreenEntry("home", "Home", "App", Icons.Outlined.Home, ScreenTarget.Route("home"), listOf("my day", "dashboard", "today")))
        add(ScreenEntry("leads", "Leads", "App", Icons.Outlined.Groups, ScreenTarget.Route("leads"), listOf("customers", "enquiries", "hot")))
        if (!s.viewOnly && s.on("dialer")) add(ScreenEntry("calls", "Calling session", "App", Icons.Outlined.PhoneInTalk, ScreenTarget.Route("calls"), listOf("dialer", "call", "next lead")))
        if (!s.viewOnly) add(ScreenEntry("followups", "Follow-ups", "App", Icons.Outlined.AlarmOn, ScreenTarget.Route("followups"), listOf("tasks", "reminders", "overdue", "call back")))
        add(ScreenEntry("notifications", "Notifications", "App", Icons.Outlined.Notifications, ScreenTarget.Route("notifications"), listOf("alerts", "bell")))
        add(ScreenEntry("permissions", "App permissions", "Settings on this phone", Icons.Outlined.Security, ScreenTarget.Route("permissions"), listOf("allow", "microphone", "location", "battery")))
        add(ScreenEntry("display", "Display & text size", "Settings on this phone", Icons.Outlined.TextFields, ScreenTarget.Route("display"), listOf("large text", "font", "bigger", "tour")))
        add(ScreenEntry("update", "Check for updates", "Settings on this phone", Icons.Outlined.SystemUpdate, ScreenTarget.Route("update"), listOf("new version", "download", "install")))
        CrmSections.forSession(s).forEach { sec ->
            add(ScreenEntry("web:${sec.path}", sec.label, sec.group, sectionIcon(sec.icon), ScreenTarget.Path(sec.path), listOf(sec.path.trim('/').replace('-', ' '))))
        }
    }.distinctBy { it.title }

    /**
     * Screens whose title starts with the words typed rank first, then any word of the title, then keywords.
     * Case and punctuation are ignored; nothing for an empty query.
     */
    fun match(entries: List<ScreenEntry>, raw: String): List<ScreenEntry> {
        val q = clean(raw)
        if (q.isEmpty()) return emptyList()
        return entries.mapNotNull { e ->
            val title = clean(e.title)
            val score = when {
                title.startsWith(q) -> 0
                title.split(' ').any { it.startsWith(q) } -> 1
                title.contains(q) -> 2
                e.keywords.any { clean(it).startsWith(q) || clean(it).split(' ').any { w -> w.startsWith(q) } } -> 3
                clean(e.group).startsWith(q) -> 4
                else -> null
            }
            score?.let { it to e }
        }.sortedBy { it.first }.map { it.second }.take(8)
    }

    private fun clean(s: String) = s.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
}
