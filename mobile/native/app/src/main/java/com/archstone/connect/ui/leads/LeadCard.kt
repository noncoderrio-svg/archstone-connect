package com.archstone.connect.ui.leads

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CopyAll
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.LiveViewer
import com.archstone.connect.ui.design.Avatar
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LiveDot
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.TemperatureChip
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.lead.SharedRules
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

/**
 * One lead in a list, read top to bottom in the order a caller needs it: name and heat, stage and next step, what was
 * said last, then the quiet rest (tags, owner, source, last activity). Only heat, a late next step and unread WhatsApp
 * carry a filled colour.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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
            padding = PaddingValues(14.dp),
            tone = if (selected == true) Domain.Tone.Brand else null,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    if (selected == null) Avatar(lead.name, Domain.Tone.Slate, 40.dp)
                    else IconChip(if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, t = Domain.Tone.Brand, size = ChipSize.Md, solid = selected)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Text(lead.name.ifBlank { "No name" }, style = CrmText.rowTitle.copy(fontWeight = FontWeight.Bold), color = c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (lead.doNotContact) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Outlined.Block, "Do not contact", Modifier.size(16.dp), tint = c.danger)
                                }
                            }
                            if (!lead.temperature.isNullOrEmpty()) { Spacer(Modifier.width(8.dp)); TemperatureChip(lead.temperature, score = lead.score) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                lead.phone?.takeIf { it.isNotBlank() }?.let {
                                    Text(Domain.prettyPhone(it), style = CrmText.hint.copy(fontFeatureSettings = "tnum"), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                                Pill(
                                    lead.unreadCount.toString(), Domain.Tone.Wa, icon = Icons.Outlined.ChatBubbleOutline,
                                    modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = unread },
                                )
                            }
                        }
                    }
                }
                // Stage on the left, the next step on the right; with large text the next step drops to its own line.
                FlowRow(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(tone(Domain.stageTone(lead.stage)).dot))
                        Spacer(Modifier.width(7.dp))
                        Text(lead.stage, style = CrmText.label.copy(fontWeight = FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    CrmTime.parse(lead.nextTaskAt)?.let { next ->
                        val due = Domain.dueLabel(next, now)
                        if (next.isBefore(now)) Pill(due, Domain.Tone.Danger, icon = Icons.Outlined.Schedule)
                        else Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Schedule, null, Modifier.size(15.dp), tint = c.muted)
                            Spacer(Modifier.width(4.dp))
                            Text(due, style = CrmText.label, color = c.body, maxLines = 1)
                        }
                    }
                }
                LastSaid(lead)
                if (live.isNotEmpty()) LiveDot(live)
                QuietTags(lead, labelColors)
                val footer = listOfNotNull(lead.ownerName ?: "Unassigned", lead.source).joinToString(" · ")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(footer, style = CrmText.caption, color = c.muted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    CrmTime.parse(lead.lastActivityAt)?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(Domain.ago(it, now), style = CrmText.caption, color = c.muted, maxLines = 1)
                    }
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

/** The last call result and the last comment in one line of reading: "Interested · Asha: wants the corner flat". */
@Composable
private fun LastSaid(lead: LeadSummary) {
    val result = lead.lastDisposition?.takeIf { it.isNotBlank() }
    val comment = lead.lastComment?.takeIf { it.isNotBlank() }?.let { (lead.lastActor?.let { a -> "$a: " } ?: "") + it }
    if (result == null && comment == null) return
    val ink = result?.let { tone(Domain.dispositionTone(it)).fg } ?: Crm.colors.body
    Text(
        buildAnnotatedString {
            if (result != null) withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold)) { append(result) }
            if (result != null && comment != null) append(" · ")
            if (comment != null) append(comment)
        },
        style = CrmText.hint, color = Crm.colors.body, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

/** Labels (a small dot in their CRM colour) and the warning tags (an icon), as plain small text instead of filled chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuietTags(lead: LeadSummary, labelColors: Map<String, String>) {
    // Only an admin's list carries this (SharedRules.listFor).
    val shared = SharedRules.sharedChip(lead)
    // On a shared lead several callers are the plan, so the admin does not get the red warning about them as well.
    val flags = Domain.flagTags(lead.flags).filter { shared == null || it.kind != "team" }
    if (lead.labels.isEmpty() && flags.isEmpty() && shared == null) return
    val c = Crm.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (shared != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Groups, null, Modifier.size(14.dp), tint = c.brandInk)
            Spacer(Modifier.width(4.dp))
            Text(shared, style = CrmText.caption, color = c.brandInk, maxLines = 1)
        }
        lead.labels.forEach { label ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(tone(Domain.labelTone(labelColors[label])).dot))
                Spacer(Modifier.width(5.dp))
                Text(label, style = CrmText.caption, color = c.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        flags.forEach { tag ->
            val p = tone(tag.tone)
            val icon = when (tag.kind) { "repeat" -> Icons.Outlined.Repeat; "duplicate" -> Icons.Outlined.CopyAll; else -> Icons.Outlined.Groups }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(14.dp), tint = p.fg)
                Spacer(Modifier.width(4.dp))
                Text(tag.text, style = CrmText.caption, color = p.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
