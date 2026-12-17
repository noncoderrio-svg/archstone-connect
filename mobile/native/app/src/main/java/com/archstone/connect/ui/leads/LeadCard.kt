package com.archstone.connect.ui.leads

import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.nowInstant
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.IconChip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.LiveDot
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.TagRow
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

/** One lead in a list: who, where they are in the pipeline, what's next, and who else is on it right now. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LeadCard(
    lead: LeadSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    live: List<LiveViewer> = lead.live,
    labelColors: Map<String, String> = emptyMap(),
    now: Instant = nowInstant(),
    /** Long press picks the lead (bulk actions); null = no picking for this person. */
    onLongClick: (() -> Unit)? = null,
    /** In pick mode: whether this lead is picked (a tick replaces the avatar). Null = not picking. */
    selected: Boolean? = null,
) {
    val c = Crm.colors
    Box(modifier.semantics(mergeDescendants = false) { if (selected != null) this.selected = selected }) {
    CrmCard(
        Modifier.then(if (selected == true) Modifier.border(2.dp, c.brand, CrmShape.card) else Modifier),
        tone = if (selected == true) Domain.Tone.Brand else null,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selected == null) Avatar(lead.name, Domain.temperatureTone(lead.temperature).takeIf { lead.temperature != null } ?: Domain.Tone.Brand)
                else IconChip(if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, t = Domain.Tone.Brand, size = ChipSize.Lg, solid = selected)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(lead.name.ifBlank { "No name" }, style = CrmText.rowTitle, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (lead.doNotContact) {
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Outlined.Block, "Do not contact", Modifier.size(15.dp), tint = c.danger)
                        }
                    }
                    lead.phone?.takeIf { it.isNotBlank() }?.let {
                        Text(Domain.prettyPhone(it), style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // Configuration and budget first (what a caller checks); only the project name is cut short.
                    val facts = listOfNotNull(lead.configuration?.takeIf { it.isNotBlank() }, Domain.lakhs(lead.budgetLakhs))
                    val project = lead.projectName?.takeIf { it.isNotBlank() }
                    if (facts.isNotEmpty() || project != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (facts.isNotEmpty()) Text(
                            facts.joinToString(" · ") + if (project != null) " · " else "",
                            style = CrmText.hint, color = c.body, maxLines = 1,
                        )
                        if (project != null) Text(project, style = CrmText.hint, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (lead.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    val unread = "${lead.unreadCount} unread WhatsApp message" + if (lead.unreadCount == 1) "" else "s"
                    com.archstone.connect.ui.design.Pill(
                        lead.unreadCount.toString(), Domain.Tone.Wa, icon = Icons.Outlined.ChatBubbleOutline,
                        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = unread },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                StageChip(lead.stage)
                if (!lead.temperature.isNullOrEmpty()) TemperatureChip(lead.temperature, score = lead.score)
                lead.lastDisposition?.let { com.archstone.connect.ui.design.Pill(it, Domain.dispositionTone(it)) }
            }
            TagRow(lead.labels, lead.flags, labelColors)
            if (live.isNotEmpty()) LiveDot(live)
            val next = CrmTime.parse(lead.nextTaskAt)
            val footer = buildList {
                lead.ownerName?.let { add(it) } ?: add("Unassigned")
                lead.source?.let { add(it) }
                CrmTime.parse(lead.lastActivityAt)?.let { add(Domain.ago(it, now)) }
            }.joinToString(" · ")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(footer, style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (next != null) {
                    val overdue = next.isBefore(now)
                    Icon(Icons.Outlined.Schedule, null, Modifier.size(13.dp), tint = if (overdue) c.danger else c.muted)
                    Spacer(Modifier.width(3.dp))
                    Text(Domain.dueLabel(next, now), style = CrmText.caption, color = if (overdue) c.dangerInk else c.muted, maxLines = 1)
                }
            }
            lead.lastComment?.takeIf { it.isNotBlank() }?.let { comment ->
                Text(
                    (lead.lastActor?.let { "$it: " } ?: "") + comment,
                    style = CrmText.hint, color = c.body, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
    // The whole card is one target: tap opens (or picks while picking), long press starts picking.
    Box(
        Modifier.matchParentSize().clip(CrmShape.card).combinedClickable(
            onClickLabel = if (selected != null) "Pick or unpick" else "Open lead",
            onLongClickLabel = if (onLongClick != null) "Pick this lead" else null,
            onLongClick = onLongClick,
            onClick = onClick,
        ),
    )
    }
}
