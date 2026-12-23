package com.archstone.connect.ui.more

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Domain
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Handshake
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmSection
import com.archstone.connect.data.CrmSections
import com.archstone.connect.data.Session
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.SectionHeader
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmShape
import androidx.compose.ui.text.style.TextOverflow

fun sectionIcon(key: String): ImageVector = when (key) {
    "ai" -> Icons.Outlined.AutoAwesome
    "queue" -> Icons.Outlined.TaskAlt
    "flame" -> Icons.Outlined.LocalFireDepartment
    "list" -> Icons.AutoMirrored.Outlined.ListAlt
    "chat" -> Icons.AutoMirrored.Outlined.Message
    "award" -> Icons.Outlined.EmojiEvents
    "visit" -> Icons.Outlined.EventAvailable
    "calendar" -> Icons.Outlined.CalendarMonth
    "building" -> Icons.Outlined.Domain
    "folder" -> Icons.Outlined.Folder
    "approval" -> Icons.Outlined.FactCheck
    "booking" -> Icons.Outlined.ReceiptLong
    "wallet" -> Icons.Outlined.AccountBalanceWallet
    "duplicate" -> Icons.Outlined.ContentCopy
    "route" -> Icons.Outlined.Route
    "megaphone" -> Icons.Outlined.Campaign
    "handshake" -> Icons.Outlined.Handshake
    "landmark" -> Icons.Outlined.AccountBalance
    "chart" -> Icons.Outlined.Insights
    "activity" -> Icons.AutoMirrored.Outlined.ShowChart
    "phone" -> Icons.Outlined.Phone
    "team" -> Icons.Outlined.Groups
    "clock" -> Icons.Outlined.Schedule
    "brain" -> Icons.Outlined.Psychology
    "audit" -> Icons.Outlined.Security
    "shield" -> Icons.Outlined.Shield
    "settings" -> Icons.Outlined.Settings
    else -> Icons.Outlined.AccountCircle
}

data class UpdateUi(val checking: Boolean = false, val newVersion: String? = null, val message: String? = null)

@Composable
fun MoreScreen(
    session: Session,
    version: String,
    theme: ThemeChoice,
    update: UpdateUi,
    callSyncOn: Boolean?,
    onTheme: (ThemeChoice) -> Unit,
    /** Opens a CRM section's native screen. */
    onOpenSection: (CrmSection) -> Unit,
    onPermissions: () -> Unit,
    onNotifications: () -> Unit,
    onCallSync: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onSignOut: () -> Unit,
    /** Strong alerts: new-lead ring, follow-up alarms, quiet hours (everyone). Null = not shown. */
    onAlerts: (() -> Unit)? = null,
    /** Call recordings set-up and test (employees only; never admins). Null = not shown. */
    onRecordings: (() -> Unit)? = null,
    /** Display & text size (large text, replay the tour). */
    onDisplay: (() -> Unit)? = null,
) {
    var confirmSignOut by remember { mutableStateOf(false) }
    val sections = remember(session) { CrmSections.forSession(session).groupBy { it.group } }
    val c = Crm.colors

    PageBackground {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                Text("Me", style = CrmText.pageTitle, color = c.ink, modifier = Modifier.padding(start = 4.dp))
                Spacer(Modifier.height(12.dp))
                CrmCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(session.user.name.ifBlank { "?" }, Tone.Brand, 52.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(session.user.name, style = CrmText.cardTitle, color = c.ink)
                            Text(roleLabel(session.user.role), style = CrmText.hint, color = c.muted)
                            if (session.user.email.isNotEmpty()) Text(session.user.email, style = CrmText.hint, color = c.muted)
                        }
                    }
                }
            }
        }
        item { Header("This phone") }
        item {
            Group {
                Row2(Icons.Outlined.Notifications, "Notifications", "Your latest alerts", onNotifications)
                Hairline(inset = 68.dp)
                Row2(Icons.Outlined.AdminPanelSettings, "App permissions", "Notifications, calls, microphone, location, battery", onPermissions)
                if (onAlerts != null) {
                    Hairline(inset = 68.dp)
                    Row2(Icons.Outlined.NotificationsActive, "Alerts", "New-lead ring, follow-up alarms, quiet hours", onAlerts)
                }
                if (callSyncOn != null) {
                    Hairline(inset = 68.dp)
                    Row2(Icons.Outlined.PhoneInTalk, "Call sync", if (callSyncOn) "On: calls are saved to the right lead" else "Off: connect this phone", onCallSync, t = if (callSyncOn) Tone.Slate else Tone.Warn)
                }
                if (onRecordings != null) {
                    Hairline(inset = 68.dp)
                    Row2(Icons.Outlined.GraphicEq, "Call recordings", "Your phone's recorder, folder and a test", onRecordings)
                }
                if (onDisplay != null) {
                    Hairline(inset = 68.dp)
                    Row2(Icons.Outlined.TextFields, "Display & text size", "Larger text, replay the tour", onDisplay)
                }
            }
        }
        sections.forEach { (group, list) ->
            item(key = "h-$group") { Header(group) }
            item(key = "g-$group") {
                Group {
                    // Two to a row: half the scrolling. Large text gets one per row, so no name breaks inside a word.
                    val perRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) 1 else 2
                    Column(Modifier.padding(6.dp)) {
                        list.chunked(perRow).forEach { row ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                row.forEach { s -> SectionTile(sectionIcon(s.icon), s.label, Modifier.weight(1f)) { onOpenSection(s) } }
                                if (row.size < perRow) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        item(key = "h-caller") { Header("Caller card and theme") }
        item(key = "g-caller") {
            Group {
                com.archstone.connect.callerid.CallerCardSettings()
                Hairline(inset = 68.dp)
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconChip(Icons.Outlined.Palette, t = Tone.Slate)
                        Spacer(Modifier.width(12.dp))
                        Text("Theme", style = CrmText.rowTitle, color = c.ink)
                    }
                    Spacer(Modifier.height(10.dp))
                    Segmented(
                        options = listOf(SegmentOption(ThemeChoice.System, "Phone"), SegmentOption(ThemeChoice.Light, "Light"), SegmentOption(ThemeChoice.Dark, "Dark")),
                        value = theme,
                        onChange = onTheme,
                    )
                }
            }
        }
        item { Header("App") }
        item {
            Group {
                Row2(
                    Icons.Outlined.SystemUpdate,
                    when {
                        update.newVersion != null -> "Update to version ${update.newVersion}"
                        update.checking -> "Checking for updates…"
                        else -> "Check for updates"
                    },
                    update.message ?: "Archstone Connect $version",
                    if (update.newVersion != null) onDownloadUpdate else onCheckUpdate,
                    // Quiet until there is something to install.
                    t = if (update.newVersion != null) Tone.Brand else Tone.Slate,
                )
                Hairline(inset = 68.dp)
                Row2(Icons.AutoMirrored.Outlined.ExitToApp, "Sign out", null, { confirmSignOut = true }, danger = true)
            }
        }
    }
    }

    if (confirmSignOut) {
        ConfirmDialog(
            title = "Sign out?",
            text = "Alerts stop coming to this phone until you sign in again.",
            confirm = "Sign out",
            onConfirm = { confirmSignOut = false; onSignOut() },
            onDismiss = { confirmSignOut = false },
            danger = true,
        )
    }
}

fun roleLabel(role: String) = when (role) {
    "admin" -> "Admin"
    "site_head" -> "Site head"
    "sourcing_manager" -> "Sourcing manager"
    "closing_manager" -> "Closing manager"
    "payment_followup" -> "Payment follow-up"
    "telecaller" -> "Telecaller"
    else -> role.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun Header(text: String) = SectionHeader(text, Modifier.padding(top = 8.dp))

/** A group of rows in one card, like the web's settings lists. */
@Composable
private fun Group(content: @Composable () -> Unit) {
    CrmCard(Modifier.padding(horizontal = 16.dp), padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Column { content() }
    }
}

/** One CRM screen: a neutral icon and its name, a full touch target. */
@Composable
private fun SectionTile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 56.dp).clip(CrmShape.button).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconChip(icon, t = Tone.Slate, size = ChipSize.Sm)
        Spacer(Modifier.width(10.dp))
        Text(label, style = CrmText.label, color = Crm.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Row2(icon: ImageVector, title: String, subtitle: String?, onClick: () -> Unit, danger: Boolean = false, t: Tone = Tone.Slate) =
    ListRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        iconTone = if (danger) Tone.Danger else t,
        chevron = !danger,
        titleColor = if (danger) Crm.colors.danger else null,
        onClick = onClick,
    )
