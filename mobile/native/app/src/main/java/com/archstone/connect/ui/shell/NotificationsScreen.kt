package com.archstone.connect.ui.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.archstone.connect.ui.design.CrmTabs
import com.archstone.connect.ui.design.TabItem
import com.archstone.connect.ui.design.nowInstant
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Approval
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone as T
import com.archstone.connect.data.Notification
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.Skeleton
import com.archstone.connect.ui.theme.Crm

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NotificationsScreen(ui: NotificationsUi, onBack: () -> Unit, onRefresh: () -> Unit, onReadAll: () -> Unit, onOpen: (Notification) -> Unit) {
    Column(Modifier.fillMaxSize().background(Crm.colors.bg)) {
        CrmTopBar("Notifications", onBack = onBack) {
            if (ui.items.any { it.readAt == null }) GhostButton("Mark all read", onReadAll)
        }
        // Web panel tabs: All / Leads / Follow-ups / Messages, each with its unread count.
        var tab by rememberSaveable { mutableStateOf(NotifTab.All) }
        val now = nowInstant()
        val shown = remember(ui.items, tab) { ui.items.filter { tab == NotifTab.All || notificationTab(it) == tab } }
        if (ui.items.isNotEmpty()) CrmTabs(
            NotifTab.entries.map { t ->
                TabItem(t.label, ui.items.count { it.readAt == null && (t == NotifTab.All || notificationTab(it) == t) }.takeIf { it > 0 })
            },
            selected = tab.ordinal, onSelect = { tab = NotifTab.entries[it] },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        PullToRefreshBox(isRefreshing = ui.loading && ui.items.isNotEmpty(), onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            when {
                ui.loading && ui.items.isEmpty() -> SkeletonCards(6)
                ui.items.isEmpty() -> EmptyState(Icons.Outlined.NotificationsNone, "All quiet", ui.error ?: "New leads, reminders and messages will show here.")
                shown.isEmpty() -> EmptyState(Icons.Outlined.NotificationsNone, "Nothing here", "No ${tab.label.lowercase()} notifications yet.")
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    val (today, earlier) = shown.partition { isToday(it.createdAt, now) }
                    listOf("Today" to today, "Earlier" to earlier).filter { it.second.isNotEmpty() }.forEach { (head, group) ->
                    stickyHeader(key = "h$head") {
                        Text(head, style = CrmText.overline, color = Crm.colors.muted,
                            modifier = Modifier.fillMaxWidth().background(Crm.colors.bg).padding(horizontal = 20.dp, vertical = 8.dp))
                    }
                    items(group, key = { it.id }) { n ->
                        val unread = n.readAt == null
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                                .background(if (unread) Crm.colors.brandSoft.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable { onOpen(n) }.padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            val (icon, t) = notificationLook(n)
                            Box {
                                IconChip(icon, t = t)
                                if (n.readAt == null) Box(Modifier.align(Alignment.TopEnd).size(10.dp).clip(CircleShape).background(Crm.colors.brand))
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    n.title, style = CrmText.rowTitle,
                                    fontWeight = if (unread) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                                    color = if (unread) Crm.colors.ink else Crm.colors.body,
                                )
                                if (!n.body.isNullOrBlank()) Text(n.body, style = CrmText.hint, color = Crm.colors.muted)
                                Text(com.archstone.connect.data.CrmTime.friendly(n.createdAt), style = CrmText.caption, color = Crm.colors.muted)
                            }
                        }
                        Hairline(inset = 74.dp)
                    }
                    }
                }
            }
        }
    }
}

/** The web panel's tabs (Layout.tsx KIND_TABS). */
enum class NotifTab(val label: String) { All("All"), Leads("Leads"), FollowUps("Follow-ups"), Messages("Messages") }

/** Which tab a notification belongs to ([NotifTab.All] = none of the others, so it shows only under All). */
internal fun notificationTab(n: Notification): NotifTab {
    if (n.kind?.trim()?.lowercase() == "team") return NotifTab.FollowUps
    return when (notificationKind(n.sound, n.kind, n.link, n.title)) {
        "new_lead" -> NotifTab.Leads
        "reminder" -> NotifTab.FollowUps
        "message" -> NotifTab.Messages
        else -> NotifTab.All
    }
}

/** "Today" group: created on today's date in India time (the CRM's day). */
internal fun isToday(createdAt: String?, now: java.time.Instant, zone: java.time.ZoneId = com.archstone.connect.data.Domain.IST): Boolean {
    val at = com.archstone.connect.data.CrmTime.parse(createdAt) ?: return false
    return at.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()
}

/**
 * An icon and colour per alert. The server's sound key or kind when it sends one (new_lead, message, reminder,
 * approval, visit, success, and lead / task / whatsapp); most notify() calls send no kind, so then the link and
 * title decide.
 */
internal fun notificationLook(n: Notification): Pair<androidx.compose.ui.graphics.vector.ImageVector, T> {
    val I = Icons.Outlined
    val k = notificationKind(n.sound, n.kind, n.link, n.title)
    return when (k) {
        "new_lead" -> I.PersonAdd to T.Brand
        "message" -> I.ChatBubbleOutline to T.Wa
        "reminder" -> I.AlarmOn to T.Warn
        "approval" -> I.Approval to T.Violet
        "visit" -> I.Place to T.Ok
        "success" -> I.CheckCircle to T.Ok
        else -> I.NotificationsNone to T.Slate
    }
}

/** The look a notification gets, as one of the keys [notificationLook] knows ("" when nothing fits). */
internal fun notificationKind(sound: String?, kind: String?, link: String?, title: String): String {
    fun norm(v: String?) = when (v?.trim()?.lowercase()) {
        "new_lead", "lead" -> "new_lead"
        "message", "whatsapp", "chat" -> "message"
        "reminder", "followup", "overdue", "task" -> "reminder"
        "approval" -> "approval"
        "visit" -> "visit"
        "success" -> "success"
        else -> null
    }
    norm(sound)?.let { return it }
    norm(kind)?.let { return it }
    val l = link.orEmpty()
    val t = title.lowercase()
    return when {
        "whatsapp" in t || l.startsWith("/inbox") -> "message"
        l.startsWith("/followups") || "overdue" in t || "follow-up" in t || "reminder" in t -> "reminder"
        l.startsWith("/approvals") || "approval" in t -> "approval"
        l.startsWith("/visits") || "site visit" in t -> "visit"
        l.startsWith("/leads/") || l == "/leads" || "lead" in t -> "new_lead"
        else -> ""
    }
}
