package com.archstone.connect.ui.lead

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContactPhone
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Handshake
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.LeadDetail
import com.archstone.connect.data.Session
import com.archstone.connect.data.profileFields
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoRow
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.theme.Crm

/** Web "AI assistant" card: a short summary from this lead's own history, plus "What should I say" in the assistant. */
@Composable
fun AiCard(session: Session, summary: String?, busy: Boolean, onSummarize: () -> Unit, onAsk: (() -> Unit)?) {
    val c = Crm.colors
    val enabled = session.aiEnabled && session.can("ai.use")
    SectionCard("AI assistant", icon = Icons.Outlined.AutoAwesome, iconTone = Tone.Slate, hint = "A short summary from this lead's own history") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                busy -> InlineLoader("Reading this lead's history")
                summary != null -> Text(summary, style = CrmText.body, color = c.ink)
                enabled -> Text("Get a quick overview and the next best action.", style = CrmText.hint, color = c.muted)
                else -> Text("AI is off until a Claude or Gemini key is added in Settings, Integrations.", style = CrmText.hint, color = c.muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Summarise", onSummarize, Modifier.weight(1f).heightIn(min = 48.dp), ButtonVariant.Soft, ButtonSize.Sm, icon = Icons.Outlined.AutoAwesome, enabled = enabled && !busy)
                if (onAsk != null) CrmButton("What should I say?", onAsk, Modifier.weight(1.3f).heightIn(min = 48.dp), ButtonVariant.Secondary, ButtonSize.Sm, enabled = session.aiEnabled)
            }
        }
    }
}

/** Web "Requirement" card with Edit, "Assigned to" (Change for lead.reassign) and the lead origin. */
@Composable
fun RequirementCard(d: LeadDetail, x: LeadExtras, canEdit: Boolean, canAssign: Boolean, onEdit: () -> Unit, onAssign: () -> Unit) {
    val l = d.lead
    val c = Crm.colors
    val buyer = profileFields(l.profile)
    SectionCard("Requirement", icon = Icons.Outlined.Groups, iconTone = Tone.Slate, action = if (canEdit) "Edit" else null, onAction = if (canEdit) onEdit else null) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            InfoRow("Project", d.project?.name ?: "—")
            InfoRow("Configuration", l.configuration?.takeIf { it.isNotBlank() } ?: "—")
            InfoRow("Budget", Domain.lakhs(l.budgetLakhs) ?: "—")
            InfoRow("Location", l.preferredLocation)
            InfoRow("Timeline", l.timeline?.takeIf { it.isNotBlank() } ?: "—")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { InfoRow("Assigned to", l.ownerName ?: "Unassigned") }
                if (canAssign) GhostButton("Change", onAssign)
            }
            InfoRow("Pre-sales", l.presalesName ?: "—")
            LeadRules.BUYER_FIELDS.forEach { b -> InfoRow(b.label, buyer[b.key]) }
            if (!l.utmCampaign.isNullOrBlank() || !l.adset.isNullOrBlank() || !l.ad.isNullOrBlank() || !l.formName.isNullOrBlank()) {
                Spacer(Modifier.size(6.dp))
                Text("Lead origin", style = CrmText.label, color = c.muted)
                InfoRow("Campaign", l.utmCampaign)
                InfoRow("Ad set", l.adset)
                InfoRow("Ad", l.ad)
                InfoRow("Form", l.formName)
            }
            if (x.project != null && x.project.reraNumber.isNullOrBlank()) {
                Spacer(Modifier.size(6.dp))
                Notice("This project's MahaRERA number is missing.")
            }
        }
    }
}

/** Web "Site visits" card (newest first) with "Add to calendar" for upcoming ones. */
@Composable
fun VisitsCard(leadName: String, visits: List<VisitRow>, onCalendar: (String) -> Unit) {
    val c = Crm.colors
    SectionCard("Site visits", icon = Icons.Outlined.EventAvailable, iconTone = Tone.Slate, count = visits.size) {
        visits.forEachIndexed { i, v ->
            if (i > 0) Hairline()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(v.projectName, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                    Pill(v.status, LeadRules.visitTone(v.status))
                }
                Text(listOfNotNull(CrmTime.friendly(v.scheduledAt).ifBlank { null }, if (v.pickup) "Pickup" else null, v.rating?.let { "Rated $it/5" }).joinToString(" · "),
                    style = CrmText.hint, color = c.muted)
                v.feedback?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.hint, color = c.body) }
                val at = CrmTime.parse(v.scheduledAt)
                if (LeadRules.visitUpcoming(v.status) && at != null) {
                    GhostButton("Add to calendar", { onCalendar(LeadRules.googleCalendarLink("Site visit: $leadName", v.projectName, at)) })
                }
            }
        }
    }
}

/** Web "Requests": booking and discount approvals for this lead. */
@Composable
fun RequestsCard(approvals: List<LeadApproval>) {
    SectionCard("Requests", icon = Icons.Outlined.CurrencyRupee, iconTone = Tone.Slate, count = approvals.size) {
        approvals.forEachIndexed { i, a ->
            if (i > 0) Hairline()
            ListRow(LeadRules.approvalLine(a), subtitle = CrmTime.friendly(a.createdAt).ifBlank { null }, trailing = { Pill(a.status, LeadRules.approvalTone(a.status)) })
        }
    }
}

/** Web "Matching homes": up to 6 available homes that fit this requirement. */
@Composable
fun MatchingHomesCard(m: MatchesResponse, onOpenProject: ((Long) -> Unit)?) {
    SectionCard("Matching homes", icon = Icons.Outlined.Place, iconTone = Tone.Slate, hint = LeadRules.matchesHint(m.total)) {
        m.homes.forEachIndexed { i, h ->
            if (i > 0) Hairline()
            ListRow(
                h.projectName,
                subtitle = listOfNotNull(h.configuration, h.tower?.let { "Tower $it" }, Domain.lakhs(h.priceLakhs)).joinToString(" · ") +
                    (if (h.reasons.isNotEmpty()) "\n" + h.reasons.joinToString(" · ") else ""),
                trailing = { Pill("${h.score}% match", LeadRules.matchTone(h.score)) },
                chevron = onOpenProject != null,
                onClick = onOpenProject?.let { f -> { f(h.projectId) } },
            )
        }
    }
}

/** Web Documents card: PAN and Aadhaar (KYC number checks) and the KYC files (KYC documents). */
@Composable
fun DocumentsCard(
    s: Session,
    documents: List<LeadDocument>,
    kyc: KycNumbers?,
    busy: Boolean,
    uploading: Boolean,
    onUpload: () -> Unit,
    onEditKyc: () -> Unit,
    onRemoveKyc: (String) -> Unit,
    onOpen: (LeadDocument) -> Unit,
    onReview: (LeadDocument, String) -> Unit,
    onDrive: (LeadDocument) -> Unit,
    onDelete: (LeadDocument) -> Unit,
    onOpenLead: (Long) -> Unit,
) {
    val c = Crm.colors
    val files = LeadRules.showFiles(s)
    val numbers = LeadRules.showKycNumbers(s)
    if (!files && !numbers) return
    SectionCard(
        if (files) "KYC and documents" else "KYC numbers", icon = Icons.Outlined.FolderOpen, iconTone = Tone.Slate,
        hint = if (files) "Stored encrypted. PDF, JPG or PNG, up to 10 MB." else null,
    ) {
        if (numbers) Column(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 10.dp)) {
            if (kyc == null) InlineLoader()
            else {
                listOf("PAN" to "pan", "Aadhaar" to "aadhaar").forEach { (label, field) ->
                    val value = if (field == "pan") kyc.pan else kyc.aadhaar
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                            Text(label, style = CrmText.caption, color = c.muted)
                            Text(value.ifBlank { "—" }, style = CrmText.body.copy(fontFamily = FontFamily.Monospace), color = c.ink)
                        }
                        if (value.isNotBlank()) GhostButton("Remove", { onRemoveKyc(field) }, enabled = !busy, color = c.body)
                    }
                }
                if (kyc.aadhaarAlsoOn.isNotEmpty()) {
                    Text("The same Aadhaar is on another lead:", style = CrmText.hint, color = c.warnInk)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        kyc.aadhaarAlsoOn.forEach { id -> GhostButton("Lead $id", { onOpenLead(id) }, color = c.warnInk) }
                    }
                }
                CrmButton("Add or change", onEditKyc, variant = ButtonVariant.Secondary, size = ButtonSize.Md)
            }
        }
        if (files) {
            if (numbers) Hairline()
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                CrmButton(if (uploading) "Uploading…" else "Upload", onUpload, Modifier.fillMaxWidth(), ButtonVariant.Soft, icon = Icons.Outlined.UploadFile, loading = uploading)
            }
            if (documents.isEmpty()) Text("No documents yet.", style = CrmText.hint, color = c.muted, modifier = Modifier.padding(start = 16.dp, bottom = 14.dp))
            documents.forEach { d -> Hairline(); DocumentRow(s, d, busy, onOpen, onReview, onDrive, onDelete) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DocumentRow(
    s: Session,
    d: LeadDocument,
    busy: Boolean,
    onOpen: (LeadDocument) -> Unit,
    onReview: (LeadDocument, String) -> Unit,
    onDrive: (LeadDocument) -> Unit,
    onDelete: (LeadDocument) -> Unit,
) {
    val c = Crm.colors
    val canOpen = LeadRules.canOpenDocument(s)
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        ListRow(
            d.type,
            subtitle = LeadRules.documentLine(d).ifBlank { null },
            leading = { Icon(if (canOpen) Icons.Outlined.Description else Icons.Outlined.Lock, if (canOpen) null else "You do not have permission to open KYC documents", tint = c.muted) },
            trailing = { Pill(d.status, LeadRules.documentTone(d.status)) },
            onClick = if (canOpen) ({ onOpen(d) }) else null,
        )
        if (!canOpen) Text("You do not have permission to open KYC documents.", style = CrmText.caption, color = c.muted, modifier = Modifier.padding(start = 16.dp))
        FlowRow(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (LeadRules.canReviewDocument(s, d)) {
                CrmButton("Verify", { onReview(d, "verified") }, variant = ButtonVariant.Soft, size = ButtonSize.Md, enabled = !busy)
                CrmButton("Reject", { onReview(d, "rejected") }, variant = ButtonVariant.Secondary, size = ButtonSize.Md, enabled = !busy)
            }
            if (!d.inDrive) GhostButton("Drive", { onDrive(d) }, enabled = !busy, icon = Icons.Outlined.CloudUpload)
            if (LeadRules.canDeleteDocument(s)) GhostButton("Delete file", { onDelete(d) }, enabled = !busy, color = c.dangerInk, icon = Icons.Outlined.Delete)
        }
    }
}

/** Web "Channel partner" card. */
@Composable
fun PartnerCard(s: Session, partnerId: Long?, partnerName: String?, partners: List<PartnerRow>?, busy: Boolean, onPick: (Long?) -> Unit) {
    if (!LeadRules.showPartner(s, partnerName)) return
    SectionCard("Channel partner", icon = Icons.Outlined.Handshake, iconTone = Tone.Slate) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
            if (LeadRules.canChangePartner(s, partnerId) && !busy) {
                val current = partners?.firstOrNull { it.id == partnerId } ?: partnerId?.let { PartnerRow(it, partnerName ?: "Partner $it") }
                SelectField("Channel partner", current, partners.orEmpty(), { it.name }, { p -> if (p?.id != partnerId) onPick(p?.id) }, noneLabel = "None", loading = partners == null)
            } else Text(partnerName ?: "None", style = CrmText.body, color = Crm.colors.ink)
            if (partnerId != null && s.can("partner.manage") && s.user.role != "admin")
                Text("Only an admin can change an existing partner.", style = CrmText.caption, color = Crm.colors.muted)
        }
    }
}

/** Web "Consent": WhatsApp consent, do not contact, save the contact. */
@Composable
fun ConsentCard(
    readOnly: Boolean, dnc: Boolean, masked: Boolean, more: LeadMore, busy: Boolean, onDnc: () -> Unit, onSaveContact: () -> Unit, onGoogle: () -> Unit,
    dncLabel: String = if (dnc) "Remove do not contact" else "Mark do not contact",
) {
    val c = Crm.colors
    SectionCard("Consent", icon = Icons.Outlined.Shield, iconTone = Tone.Slate) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(LeadRules.consentLine(more), style = CrmText.body, color = if (more.waOptIn) c.ink else c.muted)
            if (!readOnly) {
                CrmButton(dncLabel, onDnc, size = ButtonSize.Md, enabled = !busy)
                if (!masked) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton("Save contact", onSaveContact, size = ButtonSize.Md, icon = Icons.Outlined.ContactPhone)
                    GhostButton("To Google", onGoogle, enabled = !busy)
                }
            }
        }
    }
}

/** Web "Danger zone" (lead.delete). */
@Composable
fun DangerCard(onErase: () -> Unit) {
    SectionCard("Danger zone", icon = Icons.Outlined.WarningAmber, iconTone = Tone.Danger, tone = Tone.Danger) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
            Text("Erasing removes this person's personal data for good.", style = CrmText.hint, color = Crm.colors.muted)
            GhostButton("Erase data", onErase, color = Crm.colors.dangerInk)
        }
    }
}

/** Web Activity card's "also here" warning before writing a note. */
@Composable
fun AlsoHereNote(names: List<String>) {
    if (names.isEmpty()) return
    Notice("${names.joinToString(", ")} ${if (names.size == 1) "is" else "are"} also here. Check new comments before writing.")
}

/** Score reason, sentiment, intent and language chips (web header meta). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsightChips(d: LeadDetail, more: LeadMore) {
    val chips = listOfNotNull(
        more.sentiment?.takeIf { it.isNotBlank() }?.let { it to LeadRules.sentimentTone(it) },
        more.intent?.takeIf { it.isNotBlank() && it != "general" }?.let { "Asked about $it" to Tone.Slate },
        when (d.lead.language) { "en" -> "English"; "hi" -> "Hindi"; "mr" -> "Marathi"; else -> null }?.let { it to Tone.Slate },
    )
    if (chips.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { (t, tone) -> Pill(t, tone) }
    }
    Spacer(Modifier.width(1.dp))
}
