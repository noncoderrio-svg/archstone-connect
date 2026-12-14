@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.admin.broadcasts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.archstone.connect.AppGraph
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.admin.marketing.FilterPill
import com.archstone.connect.ui.admin.marketing.field
import com.archstone.connect.ui.admin.marketing.FilterRow
import com.archstone.connect.ui.admin.marketing.Growth
import com.archstone.connect.ui.admin.marketing.OptionField
import com.archstone.connect.ui.admin.marketing.Remote
import com.archstone.connect.ui.admin.marketing.jsonOf
import com.archstone.connect.ui.admin.marketing.list
import com.archstone.connect.ui.admin.marketing.long
import com.archstone.connect.ui.admin.marketing.rememberGrowthApi
import com.archstone.connect.ui.admin.marketing.rememberLaunch
import com.archstone.connect.ui.admin.marketing.rememberRemote
import com.archstone.connect.ui.admin.marketing.rememberRunner
import com.archstone.connect.ui.admin.marketing.str
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.theme.Crm
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.ListRow
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import kotlinx.serialization.json.JsonElement

/** The Templates tab (web Campaigns `Templates`): search, Status / Category / Language filters, cards, submit. */
fun LazyListScope.templatesSection(
    remote: Remote,
    f: Growth.TemplateFilter,
    setF: (Growth.TemplateFilter) -> Unit,
    session: Session,
    manage: Boolean,
    onEdit: (JsonElement) -> Unit,
    onSubmit: (JsonElement) -> Unit,
    onSync: () -> Unit,
    syncing: Boolean,
) {
    val data = remote.data
    if (data == null) {
        item("t-state") { if (remote.error != null) ErrorState(remote.error!!, {}) else SkeletonCards(3) }
        return
    }
    val all = data.list("templates")
    val rows = Growth.filterTemplates(all, f)
    if (manage && session.me.whatsappLive) item("t-sync") {
        CrmButton("Check status with Meta", onSync, Modifier.fillMaxWidth(), icon = CrmIcons.RefreshCw, loading = syncing)
    }
    item("t-filters") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchField(f.q, { setF(f.copy(q = it)) }, "Search templates")
            FilterRow(f.active, { setF(Growth.TemplateFilter()) }) {
                FilterPill("Status", f.status, Growth.options(all, "status").map { it to Growth.templateStatus(it).label }, { setF(f.copy(status = it)) })
                FilterPill("Category", f.category, Growth.options(all, "category").map { it to it.lowercase().replaceFirstChar(Char::uppercase) }, { setF(f.copy(category = it)) })
                FilterPill("Language", f.language, Growth.options(all, "language").map { it to (Growth.LANGUAGES.toMap()[it] ?: it) }, { setF(f.copy(language = it)) })
            }
            Text("${rows.size} of ${all.size} templates", style = CrmText.caption, color = Crm.colors.muted)
        }
    }
    if (remote.error != null) item("t-err") { ErrorNote(remote.error!!) }
    if (all.isEmpty()) item("t-empty") {
        CrmCard {
            EmptyState(CrmIcons.MessageCircle, "No templates yet",
                if (manage) "Write your first message template. Meta must approve it before you can send it." else "Templates are the ready-made messages you send in a broadcast.")
        }
    }
    if (all.isNotEmpty() && rows.isEmpty()) item("t-nomatch") { CrmCard { EmptyState(CrmIcons.Search, "No templates match", "Try clearing a filter.") } }
    rows.forEach { t -> item("t-${t.long("id")}") { TemplateCard(t, manage, { onEdit(t) }, { onSubmit(t) }) } }
}

@Composable
private fun TemplateCard(t: JsonElement, manage: Boolean, onEdit: () -> Unit, onSubmit: () -> Unit) {
    val s = Growth.templateStatus(t.str("status"))
    val buttons = Growth.parseButtons(t.field("buttons"))
    CrmCard(tone = s.tone, onClick = if (manage) onEdit else null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f), maxLines = 1)
                Pill(s.label, s.tone)
            }
            Text("${t.str("category").lowercase().replaceFirstChar(Char::uppercase)} · ${t.str("language")}", style = CrmText.caption, color = Crm.colors.muted)
            if (t.str("header_type").let { it.isNotBlank() && it != "NONE" }) Text("With ${t.str("header_type").lowercase()}", style = CrmText.caption, color = Crm.colors.brandInk)
            Text(t.str("body"), style = CrmText.body, color = Crm.colors.ink)
            if (buttons.isNotEmpty()) Text("Buttons: " + buttons.joinToString(", ") { it.text }, style = CrmText.caption, color = Crm.colors.muted)
            if (t.str("reject_reason").isNotBlank()) Text(t.str("reject_reason"), style = CrmText.hint, color = Crm.colors.dangerInk)
            if (manage) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Edit", onEdit, Modifier.weight(1f), size = ButtonSize.Sm, icon = CrmIcons.Pencil)
                if (Growth.canSubmitTemplate(t.str("status"))) CrmButton("Submit for approval", onSubmit, Modifier.weight(1.6f), ButtonVariant.Primary, ButtonSize.Sm, icon = CrmIcons.Send)
            }
        }
    }
}

/** New / edit template (web TemplateModal): name rule, category, language, AI write, message + variables, media, buttons, preview. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplateEditor(graph: AppGraph, session: Session, template: JsonElement?, variables: List<String>, onClose: () -> Unit) {
    val api = rememberGrowthApi(graph)
    val runner = rememberRunner()
    val ai = rememberRunner()
    val launch = rememberLaunch()
    var d by remember { mutableStateOf(Growth.templateDraft(template)) }
    var goal by rememberSaveable { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val problem = Growth.templateProblem(d)
    fun setButton(i: Int, b: Growth.TemplateButton) { d = d.copy(buttons = d.buttons.mapIndexed { n, x -> if (n == i) b else x }) }
    CrmBottomSheet(onDismiss = onClose, title = if (template != null) "Edit template" else "New template", icon = CrmIcons.MessageSquareText) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CrmTextField(d.name, { d = d.copy(name = it.lowercase().replace(' ', '_')) }, label = "Name", supporting = "Lowercase letters, numbers and underscores.",
                isError = d.name.isNotEmpty() && !Growth.NAME_RULE.matches(d.name))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OptionField("Category", d.category, Growth.CATEGORIES, { d = d.copy(category = it) }, Modifier.weight(1f))
                OptionField("Language", d.language, Growth.LANGUAGES, { d = d.copy(language = it) }, Modifier.weight(1f))
            }
            if (session.aiEnabled) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmTextField(goal, { goal = it }, Modifier.weight(1f), label = "Describe the message", placeholder = "Describe it, and AI will write it")
                CrmButton("Write", {
                    launch {
                        val lang = Growth.LANGUAGES.toMap()[d.language] ?: "English"
                        ai.run { api.post("ai/template", jsonOf("goal" to goal.trim(), "language" to lang)) }?.let { d = d.copy(body = it.str("text")) }
                    }
                }, icon = CrmIcons.Sparkles, enabled = goal.trim().length >= 5, loading = ai.busy)
            }
            CrmTextField(d.body, { d = d.copy(body = it.take(1024)) }, label = "Message", singleLine = false, minLines = 5, supporting = "${d.body.length} / 1024")
            if (variables.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                variables.forEach { v -> CrmChip("{{$v}}", selected = false, onClick = { d = d.copy(body = d.body + "{{$v}}") }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OptionField("Media at top", d.headerType, Growth.HEADERS, { d = d.copy(headerType = it, headerUrl = if (it == "NONE") "" else d.headerUrl) }, Modifier.weight(1f))
                if (d.headerType != "NONE") CrmButton(if (d.headerUrl.isNotBlank()) "Change file" else "Choose file", { picking = true }, icon = CrmIcons.FileImage)
            }
            if (d.headerUrl.isNotBlank()) Text(d.headerUrl, style = CrmText.caption, color = Crm.colors.muted, maxLines = 1)
            Text("Buttons (up to 3)", style = CrmText.label, color = Crm.colors.ink)
            d.buttons.forEachIndexed { i, b ->
                CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(10.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OptionField("Button type", b.type, Growth.BUTTON_TYPES, { setButton(i, b.copy(type = it, value = if (it == "QUICK_REPLY") "" else b.value)) }, Modifier.weight(1f))
                            IconAction(CrmIcons.Trash2, "Remove button", { d = d.copy(buttons = d.buttons.filterIndexed { n, _ -> n != i }) })
                        }
                        CrmTextField(b.text, { setButton(i, b.copy(text = it.take(25))) }, label = "Text", supporting = "${b.text.length} / 25")
                        if (b.type != "QUICK_REPLY") CrmTextField(b.value, { setButton(i, b.copy(value = it)) }, label = if (b.type == "URL") "Link" else "Number",
                            placeholder = if (b.type == "URL") "https://" else "+91...")
                    }
                }
            }
            if (d.buttons.size < 3) CrmButton("Add button", { d = d.copy(buttons = d.buttons + Growth.TemplateButton()) }, size = ButtonSize.Sm, icon = CrmIcons.Plus)
            TemplatePreview(d)
            if (d.category == "MARKETING") Text("Include \"Reply STOP to opt out\" and {{rera}} for project promotions.", style = CrmText.hint, color = Crm.colors.muted)
            if (template?.str("status") == "approved") Notice("Saving a change means this template needs approval again.")
            if (problem != null && (d.name.isNotEmpty() || d.body.isNotEmpty())) Text(problem, style = CrmText.hint, color = Crm.colors.warnInk)
            SheetActions("Save", {
                launch {
                    val body = Growth.templateBody(d)
                    val ok = runner.run("Template saved") { if (template != null) api.put("templates/${template.long("id")}", body) else api.post("templates", body) }
                    if (ok != null) onClose()
                }
            }, secondary = "Cancel", onSecondary = onClose, enabled = problem == null, loading = runner.busy)
        }
    }
    if (picking) MediaPicker(graph, Growth.mediaKind(d.headerType), onPick = { d = d.copy(headerUrl = it); picking = false }, onClose = { picking = false })
}

/** The WhatsApp bubble preview (web template preview). */
@Composable
private fun TemplatePreview(d: Growth.TemplateDraft) {
    val wall = if (com.archstone.connect.ui.design.crmDark()) Color(0xFF1E293B) else Color(0xFFE7DDD3)
    Column(Modifier.fillMaxWidth().clip(CrmShape.card).background(wall).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Preview", style = CrmText.caption, color = if (com.archstone.connect.ui.design.crmDark()) Color(0xFFCBD5E1) else Color(0xFF475569))
        Column(Modifier.widthIn(max = 300.dp).clip(CrmShape.field).background(Color.White).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (d.headerType == "IMAGE" && d.headerUrl.isNotBlank()) AsyncImage(d.headerUrl, "Preview", Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(CrmShape.field))
            if (d.headerType != "NONE" && d.headerType != "IMAGE") Text(if (d.headerType == "VIDEO") "Video attached" else "PDF attached", style = CrmText.caption, color = Color(0xFF0F172A),
                modifier = Modifier.clip(CrmShape.field).background(Color(0xFFF1F5F9)).padding(horizontal = 8.dp, vertical = 4.dp))
            Text(d.body.ifBlank { "Your message" }, style = CrmText.body, color = Color(0xFF0F172A))
            d.buttons.forEach { b ->
                Hairline()
                Text(b.text.ifBlank { "Button" }, style = CrmText.label, color = Color(0xFF0369A1), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** Chooses a file from the media library (web MediaPicker), limited to one kind. */
@Composable
fun MediaPicker(graph: AppGraph, kind: String, onPick: (String) -> Unit, onClose: () -> Unit) {
    val remote = rememberRemote(graph, "media")
    var q by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss = onClose, title = "Choose a file", subtitle = "From the media library", icon = CrmIcons.FolderOpen) {
        SearchField(q, { q = it }, "Search files")
        val data = remote.data
        when {
            data == null && remote.error != null -> ErrorNote(remote.error!!)
            data == null -> InlineLoader()
            else -> {
                val words = q.trim().lowercase()
                val items = data.list("media").filter { (kind.isBlank() || it.str("kind") == kind) && (words.isEmpty() || "${it.str("title")} ${it.str("project_name")}".lowercase().contains(words)) }
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                    if (items.isEmpty()) EmptyState(CrmIcons.FileImage, "No files", "Add photos, PDFs and videos in the media library first.", t = Tone.Slate)
                    items.forEachIndexed { i, m ->
                        if (i > 0) Hairline()
                        ListRow(m.str("title").ifBlank { m.str("filename") }, subtitle = listOf(m.str("kind"), m.str("project_name")).filter { it.isNotBlank() }.joinToString(" · "),
                            icon = if (m.str("kind") == "image") CrmIcons.FileImage else if (m.str("kind") == "video") CrmIcons.Film else CrmIcons.FileText,
                            onClick = { onPick(m.str("url")) })
                    }
                }
            }
        }
    }
}
