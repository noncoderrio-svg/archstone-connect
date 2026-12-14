package com.archstone.connect.ui.lead

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmAdd
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.DuplicateLead
import com.archstone.connect.data.LeadFlags
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonHint
import com.archstone.connect.ui.design.FollowUpTimes
import com.archstone.connect.ui.design.StageChip
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.theme.Crm
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    CrmBottomSheet(onDismiss = onDismiss, title = title) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            content()
        }
    }
}

@Composable
fun NoteSheet(busy: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    Sheet("Add a note", onDismiss) {
        CrmTextField(
            value = text, onValueChange = { if (it.length <= 2000) text = it },
            label = "What happened? What's next?",
            supporting = "${text.length} / 2000",
            singleLine = false, minLines = 4, maxLines = 10,
        )
        BigButton("Save note", { onSave(text) }, enabled = text.isNotBlank(), loading = busy, icon = Icons.Outlined.Save)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StageSheet(current: String, stages: List<String>, session: Session, busy: Boolean, onDismiss: () -> Unit, onSave: (String, String?) -> Unit) {
    var pickLost by remember { mutableStateOf(false) }
    // A booked lead may only be moved by admin/site head; "Booked" itself comes from a booking request.
    val locked = current == "Booked" && !session.hasRole("admin", "site_head")
    Sheet(if (pickLost) "Why was it lost?" else "Move to stage", onDismiss) {
        if (locked) Text("This lead is booked. Only an admin or site head can change its stage.", color = Crm.colors.muted)
        else if (pickLost) {
            Domain.LOST_REASONS.forEach { r ->
                ListItem(
                    headlineContent = { Text(r) },
                    modifier = Modifier.heightIn(min = 52.dp).fillMaxWidth().then(Modifier),
                    colors = ListItemDefaults.colors(containerColor = Crm.colors.surface),
                    trailingContent = { GhostButton("Choose", { onSave("Lost", r) }, enabled = !busy) },
                )
                HorizontalDivider(color = Crm.colors.line)
            }
            GhostButton("Back to stages", { pickLost = false })
        } else {
            stages.forEach { s ->
                val isCurrent = s == current
                val disabled = s == "Booked" || isCurrent || busy
                ListItem(
                    headlineContent = { StageChip(s) },
                    supportingContent = when {
                        s == "Booked" -> { { Text("Book through a booking request in the CRM.", color = Crm.colors.muted) } }
                        isCurrent -> { { Text("Current stage", color = Crm.colors.muted) } }
                        else -> null
                    },
                    trailingContent = {
                        if (isCurrent) Icon(Icons.Outlined.Check, null, tint = Crm.colors.ok)
                        else CrmButton("Move", { if (s == "Lost") pickLost = true else onSave(s, null) }, variant = ButtonVariant.Soft, size = ButtonSize.Sm, enabled = !disabled)
                    },
                    colors = ListItemDefaults.colors(containerColor = Crm.colors.surface),
                    modifier = Modifier.heightIn(min = 56.dp),
                )
            }
        }
    }
}

@Composable
fun TemperatureSheet(current: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    Sheet("How warm is this lead?", onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Domain.TEMPERATURES.forEach { t ->
                CrmChip(t, t == current, onClick = { onSave(t) }, modifier = Modifier.weight(1f))
            }
        }
        if (current != null) GhostButton("Clear temperature", { onSave(null) }, color = Crm.colors.body)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowUpSheet(busy: Boolean, onDismiss: () -> Unit, onSave: (type: String, at: Instant, notes: String) -> Unit) {
    var type by rememberSaveable { mutableStateOf(Domain.TASK_TYPES.first()) }
    var at by remember { mutableStateOf<Instant?>(null) }
    var notes by rememberSaveable { mutableStateOf("") }
    Sheet("Add a follow-up", onDismiss) {
        Text("What", style = CrmText.rowTitle)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Domain.TASK_TYPES.forEach { t -> CrmChip(t, t == type, onClick = { type = t }) }
        }
        Text("When", style = CrmText.rowTitle)
        FollowUpTimes(at, { at = it })
        CrmTextField(value = notes, onValueChange = { if (it.length <= 500) notes = it }, label = "Notes (optional)",
            singleLine = false, minLines = 2, maxLines = 4)
        BigButton("Save follow-up", { at?.let { onSave(type, it, notes) } }, enabled = at != null, loading = busy, icon = Icons.Outlined.AlarmAdd)
        ButtonHint(if (at == null) "Pick when" else null)
    }
}

@Composable
fun TeamDialog(flags: LeadFlags, onClose: () -> Unit) {
    val now = com.archstone.connect.ui.design.nowInstant()
    AlertDialog(
        containerColor = Crm.colors.surface,
        shape = CrmShape.band,
        onDismissRequest = onClose,
        title = { Text("Who worked this lead this week") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Everyone who called or wrote a comment in the last 7 days.", color = Crm.colors.muted, style = CrmText.hint)
                flags.callers.forEach { p ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(if (p.role.isNotBlank()) "${p.name} (${p.role})" else p.name, style = CrmText.rowTitle, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            p.calledAt?.let { Text("Called · " + Domain.ago(CrmTime.parse(it), now), style = CrmText.caption, color = Crm.colors.muted) }
                            p.commentedAt?.let { Text("Commented · " + Domain.ago(CrmTime.parse(it), now), style = CrmText.caption, color = Crm.colors.muted) }
                        }
                    }
                }
            }
        },
        confirmButton = { GhostButton("Close", onClose) },
    )
}

@Composable
fun DuplicatesDialog(leads: List<DuplicateLead>, onOpen: (Long) -> Unit, onAll: (() -> Unit)?, onClose: () -> Unit) {
    AlertDialog(
        containerColor = Crm.colors.surface,
        shape = CrmShape.band,
        onDismissRequest = onClose,
        title = { Text("Possible duplicate") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("These leads have the same email, a very similar name or the same number history. They may be the same customer.",
                    color = Crm.colors.muted, style = CrmText.hint)
                leads.forEach { l ->
                    ListItem(
                        headlineContent = { Text(l.name, color = Crm.colors.brandInk) },
                        supportingContent = { Text(listOfNotNull(l.phone, l.stage, l.ownerName ?: "Unassigned").joinToString(" · ")) },
                        modifier = Modifier.heightIn(min = 56.dp),
                        trailingContent = { GhostButton("Open", { onOpen(l.id) }) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    )
                }
            }
        },
        // The native Duplicates page (merge, not the same person) when the shell offers it; otherwise just Close.
        confirmButton = { if (onAll != null) CrmButton("Open Duplicates", onAll, variant = ButtonVariant.Primary) else GhostButton("Close", onClose) },
        dismissButton = { if (onAll != null) GhostButton("Close", onClose, color = Crm.colors.body) },
    )
}

/** Web LabelButton: tap labels from the CRM's list on or off, then Save (POST /leads/:id/labels). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabelsSheet(current: List<String>, catalog: Map<String, String>, busy: Boolean, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    // The CRM's labels, plus any already on this lead that the list no longer has (so saving never drops them silently).
    val names = (catalog.keys + current).distinct()
    var picked by remember { mutableStateOf(current.toSet()) }
    Sheet("Labels", onDismiss) {
        if (names.isEmpty()) Text("No labels are set up yet. An admin adds them in Settings.", style = CrmText.hint, color = Crm.colors.muted)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEach { n -> CrmChip(n, n in picked, onClick = { picked = if (n in picked) picked - n else picked + n }) }
        }
        BigButton("Save labels", { onSave(names.filter { it in picked }) }, enabled = picked != current.toSet() && picked.size <= 12, loading = busy)
        ButtonHint(when { picked.size > 12 -> "Pick 12 labels at most"; picked == current.toSet() -> "Tap a label to add or remove it"; else -> null })
    }
}
