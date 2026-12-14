@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.inbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import com.archstone.connect.AppGraph
import com.archstone.connect.R
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmChip
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.crmDark
import com.archstone.connect.ui.design.nowInstant
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.queue.ChoiceSheet
import com.archstone.connect.ui.theme.Crm
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ThreadActions(
    val back: () -> Unit,
    val openLead: (Long) -> Unit,
    val setText: (String) -> Unit = {},
    val send: () -> Unit = {},
    val setNote: (String) -> Unit = {},
    val addNote: () -> Unit = {},
    val setSimulate: (String) -> Unit = {},
    val sendSimulated: () -> Unit = {},
    val setLanguage: (String) -> Unit = {},
    val draft: () -> Unit = {},
    val loadTemplates: () -> Unit = {},
    val sendTemplate: (Long, () -> Unit) -> Unit = { _, _ -> },
    val loadMedia: () -> Unit = {},
    val sendMedia: (Long, () -> Unit) -> Unit = { _, _ -> },
    val saveLabels: (List<String>, () -> Unit) -> Unit = { _, _ -> },
    val assign: (Long, String?) -> Unit = { _, _ -> },
    val dismissAssign: () -> Unit = {},
    val retry: () -> Unit = {},
    /** Opens a photo or file from a message. */
    val openAttachment: (WaMessage) -> Unit = {},
)

@Composable
fun InboxThreadScreen(vm: InboxThreadViewModel, graph: AppGraph, back: () -> Unit, openLead: (Long) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm) { vm.messages.collect { if (it.isNotBlank()) snackbar.showSnackbar(it) } }
    // Photos come through the CRM's own connection, so a signed-in link works the same as on the web.
    val loader = remember(graph) { ImageLoader.Builder(context.applicationContext).okHttpClient(graph.client.http).build() }
    InboxThreadContent(
        ui, vm.rights,
        ThreadActions(
            back = back, openLead = openLead,
            setText = vm::setText, send = vm::send, setNote = vm::setNote, addNote = vm::addNote,
            setSimulate = vm::setSimulate, sendSimulated = vm::sendSimulated, setLanguage = vm::setLanguage, draft = vm::draft,
            loadTemplates = vm::loadTemplates, sendTemplate = vm::sendTemplate, loadMedia = vm::loadMedia, sendMedia = vm::sendMedia,
            saveLabels = vm::saveLabels, assign = vm::assign, dismissAssign = vm::dismissAssign, retry = vm::reload,
            openAttachment = { m -> openAttachment(context, graph, m) { msg -> scope.launch { snackbar.showSnackbar(msg) } } },
        ),
        imageLoader = loader,
        absolute = { graph.client.absolute(it) },
    )
}

/**
 * A photo or file in a chat. Links on the CRM itself need the sign-in: they are fetched with the app's own HTTP client
 * (the session cookie never leaves the app's encrypted jar; no DownloadManager, which would keep the cookie in its
 * database) into the app's private cache, then opened read-only in a viewer through the FileProvider. Customer
 * documents never land in the shared Downloads folder. Public links open in the phone's viewer.
 */
fun openAttachment(context: Context, graph: AppGraph, m: WaMessage, onError: (String) -> Unit) {
    val raw = m.mediaUrl ?: return
    val url = if (raw.startsWith("/")) graph.client.absolute(raw) ?: return else raw
    val onCrm = graph.isCrmAddress(url) && !Uri.parse(url).path.orEmpty().startsWith("/public/")
    if (!onCrm) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { onError("This file can't be opened on this phone.") }
        return
    }
    val app = context.applicationContext
    graph.scope.launch {
        val result = runCatching {
            val dir = java.io.File(app.cacheDir, "attachments").apply { mkdirs() }
            // Yesterday's copies go: the cache only holds what was opened recently.
            dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
            graph.client.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
                val body = res.body ?: error("empty")
                if (body.contentLength() > MAX_ATTACHMENT_BYTES) error("too big")
                val mime = body.contentType()?.let { "${it.type}/${it.subtype}" } ?: Attachments.mimeFor(m.mediaType)
                val file = java.io.File(dir, Attachments.fileName(m.id, m.mediaType, mime))
                body.byteStream().use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_ATTACHMENT_BYTES) error("too big")
                            out.write(buf, 0, n)
                        }
                    }
                }
                file to mime
            }
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            result.onSuccess { (file, mime) ->
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }.onFailure { onError("No app on this phone can open this file.") }
            }.onFailure { onError("This file couldn't be downloaded. Check the internet and try again.") }
        }
    }
}

private const val MAX_ATTACHMENT_BYTES = 50L * 1024 * 1024

/** Names and types for chat attachments kept in the private cache (pure, tested). */
object Attachments {
    fun mimeFor(mediaType: String?): String = when (mediaType) {
        "document" -> "application/pdf"; "image" -> "image/jpeg"; "video" -> "video/mp4"; "audio" -> "audio/mpeg"; else -> "application/octet-stream"
    }

    /** "Photo-12.jpg": from the message id and type only (never a name from the chat). */
    fun fileName(id: Long, mediaType: String?, mime: String): String {
        val ext = when {
            mime == "application/pdf" -> "pdf"; mime == "image/png" -> "png"; mime.startsWith("image/") -> "jpg"
            mime.startsWith("video/") -> "mp4"; mime == "audio/ogg" -> "ogg"; mime.startsWith("audio/") -> "mp3"; else -> "bin"
        }
        val base = when (mediaType) { "image" -> "Photo"; "video" -> "Video"; "audio" -> "Audio"; else -> "Attachment" }
        return "$base-$id.$ext"
    }
}

@Composable
fun InboxThreadContent(
    ui: ThreadUi,
    rights: InboxRights,
    act: ThreadActions,
    imageLoader: ImageLoader? = null,
    absolute: (String) -> String? = { it },
    now: Instant = nowInstant(),
) {
    var sheet by remember { mutableStateOf<String?>(null) }
    var showNote by remember { mutableStateOf(false) }
    val t = ui.thread
    val c = Crm.colors

    Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        CrmTopBar(
            t?.lead?.name?.ifBlank { null } ?: stringResource(R.string.inbox_chat),
            subtitle = t?.lead?.let { l -> listOfNotNull(l.phone?.takeIf { it.isNotBlank() }?.let(com.archstone.connect.data.Domain::prettyPhone), l.stage).joinToString(" · ") },
            onBack = act.back,
        ) {
            if (t != null) {
                IconAction(CrmIcons.UserRound, stringResource(R.string.inbox_open_lead), { act.openLead(t.lead.id) })
                if (!rights.readOnly) IconAction(CrmIcons.Tag, stringResource(R.string.inbox_labels), { sheet = "labels" })
                if (rights.canAssign) IconAction(CrmIcons.UserCheck, stringResource(R.string.inbox_assign), { sheet = "assign" })
            }
        }
        when {
            t == null && ui.error != null -> ErrorState(ui.error, act.retry)
            t == null -> SkeletonCards(4)
            else -> {
                ThreadStrip(t, ui.catalog.labels)
                Messages(t, Modifier.weight(1f), imageLoader, absolute, act.openAttachment, now)
                if (!rights.readOnly) Composer(ui, t, rights, act, showNote, onToggleNote = { showNote = !showNote }, onTemplates = { act.loadTemplates(); sheet = "templates" }, onFiles = { act.loadMedia(); sheet = "files" })
            }
        }
    }

    when (sheet) {
        "templates" -> TemplateSheet(ui, act) { sheet = null }
        "files" -> MediaSheet(ui, act, imageLoader, absolute) { sheet = null }
        "labels" -> t?.let { LabelsSheet(it.lead.labels, ui.catalog.labels, ui.sending, act) { sheet = null } }
        "assign" -> t?.let { th ->
            ChoiceSheet(
                stringResource(R.string.inbox_assign_title),
                ui.catalog.owners,
                th.lead.ownerId?.toString().orEmpty(),
                { v -> v.toLongOrNull()?.let { act.assign(it, null) } },
            ) { sheet = null }
        }
    }
    ui.assignAsk?.let { ask -> ReasonDialog(ask, onSend = { r -> act.assign(ask.ownerId, r) }, onDismiss = act.dismissAssign) }
}

/** Window open / closed, the customer's mood and the lead's labels under the top bar. */
@Composable
private fun ThreadStrip(t: InboxThread, labelColors: Map<String, String>) {
    ChipRow(Modifier.fillMaxWidth().background(Crm.colors.surface).padding(vertical = 8.dp)) {
        Pill(
            stringResource(if (t.windowOpen) R.string.inbox_window_open else R.string.inbox_window_closed),
            if (t.windowOpen) Tone.Ok else Tone.Slate, dot = true,
        )
        InboxRules.mood(t.lead)?.let { m ->
            Pill(m, when (t.lead.sentiment) { "positive" -> Tone.Ok; "negative" -> Tone.Danger; else -> Tone.Slate })
        }
        t.lead.labels.forEach { Pill(it, Domain.labelTone(labelColors[it]), icon = CrmIcons.Tag) }
    }
    Hairline()
}

private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

/** "Today", "Yesterday" or "Sat 14 Dec" for the day separators. */
internal fun dayLabel(at: Instant?, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    at ?: return ""
    val d = at.atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    return when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> DAY.format(d) }
}

private fun timeOnly(at: Instant?): String = at?.let { Domain.clock(it.atZone(ZoneId.systemDefault())) }.orEmpty()

@Composable
private fun Messages(
    t: InboxThread,
    modifier: Modifier,
    imageLoader: ImageLoader?,
    absolute: (String) -> String?,
    onAttachment: (WaMessage) -> Unit,
    now: Instant,
) {
    // Day separators ("Today", "Yesterday", "Sat 14 Dec") between the messages, like WhatsApp.
    val rows = remember(t, now) {
        var lastDay = ""
        buildList<Any> {
            InboxRules.timeline(t).forEach { entry ->
                val day = dayLabel(CrmTime.parse(entry.createdAt), now)
                if (day.isNotEmpty() && day != lastDay) { lastDay = day; add(day) }
                add(entry)
            }
        }
    }
    val state = rememberLazyListState()
    // Newest at the bottom: jump there when the chat opens and whenever a message arrives.
    LaunchedEffect(rows.size) { if (rows.isNotEmpty()) state.scrollToItem(rows.lastIndex) }
    if (t.messages.isEmpty() && t.notes.isEmpty()) {
        Box(modifier.fillMaxWidth()) {
            EmptyState(CrmIcons.MessageCircle, stringResource(R.string.inbox_no_messages), stringResource(R.string.inbox_no_messages_line), t = Tone.Wa)
        }
        return
    }
    LazyColumn(
        modifier.fillMaxWidth(), state = state,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(rows, key = { r -> if (r is ChatItem) r.key else "day-$r" }) { r ->
            when (r) {
                is ChatItem.Note -> NoteBubble(r.n)
                is ChatItem.Message -> Bubble(r.m, imageLoader, absolute, onAttachment)
                is String -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) { Pill(r, Tone.Slate) }
            }
        }
    }
}

/** An internal note, centred in amber (web): never sent to the customer. */
@Composable
private fun NoteBubble(n: ThreadNote) {
    val p = tone(Tone.Warn)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(0.9f).clip(CrmShape.field).background(p.bg).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(CrmIcons.StickyNote, null, Modifier.size(12.dp), tint = p.fg.copy(alpha = 0.75f))
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(R.string.inbox_note_line, n.sender ?: "", timeOnly(CrmTime.parse(n.createdAt))),
                    style = CrmText.caption, color = p.fg.copy(alpha = 0.75f),
                )
            }
            Text(n.body, style = CrmText.hint, color = p.fg)
        }
    }
}

/** A WhatsApp bubble: ours on the right in WhatsApp green, theirs on the left; ticks show delivery. */
@Composable
private fun Bubble(m: WaMessage, imageLoader: ImageLoader?, absolute: (String) -> String?, onAttachment: (WaMessage) -> Unit) {
    val c = Crm.colors
    val mine = m.direction == "out"
    // Web: #dcf3e5 light / #17452f dark for ours; the card surface for theirs.
    val bg = if (mine) (if (crmDark()) Color(0xFF17452F) else Color(0xFFDCF3E5)) else c.surface
    val ink = if (mine) (if (crmDark()) Color(0xFFF1F5F9) else Color(0xFF0F172A)) else c.ink
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 320.dp)
                .clip(CrmShape.field).background(bg)
                .then(if (mine) Modifier else Modifier.border(1.dp, c.line, CrmShape.field))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Attachment(m, ink, imageLoader, absolute, onAttachment)
            m.body?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = ink) }
            InboxRules.buttons(m).forEach { b ->
                Text(
                    b, style = CrmText.hint.copy(fontWeight = FontWeight.Medium), color = ink, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).border(1.dp, ink.copy(alpha = 0.15f), CrmShape.chip).padding(vertical = 3.dp),
                )
            }
            Row(Modifier.align(Alignment.End).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                val meta = buildList {
                    if (m.simulated) add("simulated")
                    if (mine) add(InboxRules.senderLine(m))
                    add(timeOnly(CrmTime.parse(m.createdAt)))
                }.joinToString(" · ")
                Text(meta, style = CrmText.caption, color = ink.copy(alpha = 0.7f))
                if (mine) { Spacer(Modifier.width(4.dp)); Tick(m.status, ink) }
            }
            if (m.status == "failed" && !m.error.isNullOrBlank()) Text(m.error, style = CrmText.caption, color = c.dangerInk)
        }
    }
}

@Composable
private fun Tick(status: String?, ink: Color) {
    val (icon, label, tint) = when (status) {
        "queued" -> Triple(CrmIcons.Clock, "Queued", ink.copy(alpha = 0.7f))
        "sent" -> Triple(CrmIcons.Check, "Sent", ink.copy(alpha = 0.7f))
        "delivered" -> Triple(CrmIcons.CheckCheck, "Delivered", ink.copy(alpha = 0.7f))
        "read" -> Triple(CrmIcons.CheckCheck, "Read", Color(0xFF0284C7))
        "failed" -> Triple(CrmIcons.TriangleAlert, "Failed", Crm.colors.danger)
        else -> return
    }
    Icon(icon, label, Modifier.size(14.dp), tint = tint)
}

@Composable
private fun Attachment(m: WaMessage, ink: Color, imageLoader: ImageLoader?, absolute: (String) -> String?, onOpen: (WaMessage) -> Unit) {
    val url = m.mediaUrl?.takeIf { it.isNotBlank() } ?: return
    if (m.mediaType == "image" && imageLoader != null) {
        AsyncImage(
            model = if (url.startsWith("/")) absolute(url) else url, imageLoader = imageLoader,
            contentDescription = stringResource(R.string.inbox_open_photo), contentScale = ContentScale.Crop,
            modifier = Modifier.padding(bottom = 4.dp).heightIn(max = 208.dp).fillMaxWidth().clip(CrmShape.chip).clickable { onOpen(m) },
        )
        return
    }
    Row(
        Modifier.padding(bottom = 4.dp).heightIn(min = 40.dp).clip(CrmShape.chip).background(ink.copy(alpha = 0.06f))
            .clickable { onOpen(m) }.padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (m.mediaType == "video") CrmIcons.Film else if (m.mediaType == "image") CrmIcons.FileImage else CrmIcons.FileText, null, Modifier.size(16.dp), tint = ink)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.inbox_open_attachment), style = CrmText.hint, color = ink)
    }
}

/** The reply area (web): blockers, the 24-hour rule with "Send template", the reply box with its tools, notes. */
@Composable
private fun Composer(
    ui: ThreadUi,
    t: InboxThread,
    rights: InboxRights,
    act: ThreadActions,
    showNote: Boolean,
    onToggleNote: () -> Unit,
    onTemplates: () -> Unit,
    onFiles: () -> Unit,
) {
    val c = Crm.colors
    val blocked = t.blockers.isNotEmpty()
    Column(
        Modifier.fillMaxWidth().background(c.surface).navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Hairline()
        when {
            blocked -> Notice(t.blockers.first())
            !t.windowOpen -> {
                Text(stringResource(R.string.inbox_window_rule), style = CrmText.hint, color = c.muted)
                CrmButton(stringResource(R.string.inbox_send_template), onTemplates, Modifier.fillMaxWidth(), variant = ButtonVariant.WhatsApp, icon = CrmIcons.Send, haptic = true)
            }
            else -> {
                Row(verticalAlignment = Alignment.Bottom) {
                    CrmTextField(
                        ui.text, act.setText, Modifier.weight(1f), placeholder = stringResource(R.string.inbox_type_reply),
                        singleLine = false, maxLines = 5,
                    )
                    Spacer(Modifier.width(8.dp))
                    CrmButton(
                        onClick = act.send, variant = ButtonVariant.WhatsApp, enabled = ui.text.isNotBlank() && !ui.sending,
                        loading = ui.sending, haptic = true, modifier = Modifier.semantics { contentDescription = "Send" },
                    ) { Icon(CrmIcons.Send, null, Modifier.size(20.dp)) }
                }
                ChipRow(contentPadding = PaddingValues(0.dp)) {
                    if (rights.canDraft) {
                        CrmChip(ui.language, false, onClick = {
                            val all = InboxRules.DRAFT_LANGUAGES
                            act.setLanguage(all[(all.indexOf(ui.language) + 1) % all.size])
                        }, icon = CrmIcons.Languages)
                        CrmChip(
                            if (ui.drafting) stringResource(R.string.inbox_drafting) else stringResource(R.string.inbox_draft_reply),
                            false, onClick = { if (!ui.drafting) act.draft() }, icon = CrmIcons.Sparkles,
                        )
                    }
                    CrmChip(stringResource(R.string.inbox_template), false, onClick = onTemplates, icon = CrmIcons.MessageSquareText)
                    if (rights.canSendFiles) CrmChip(stringResource(R.string.inbox_file), false, onClick = onFiles, icon = CrmIcons.Paperclip)
                    CrmChip(stringResource(R.string.inbox_note), showNote, onClick = onToggleNote, icon = CrmIcons.StickyNote)
                }
            }
        }
        // Notes fold away while a reply can be typed, so the messages keep the screen (web phone layout).
        if (showNote || blocked || !t.windowOpen) InlineSend(
            ui.note, act.setNote, stringResource(R.string.inbox_note_hint), stringResource(R.string.inbox_add), act.addNote, CrmIcons.StickyNote,
        )
        if (rights.demo) InlineSend(
            ui.simulate, act.setSimulate, stringResource(R.string.inbox_simulate_hint), stringResource(R.string.inbox_simulate), act.sendSimulated, CrmIcons.FlaskConical,
        )
    }
}

@Composable
private fun InlineSend(value: String, onChange: (String) -> Unit, hint: String, button: String, onSend: () -> Unit, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CrmTextField(value, onChange, Modifier.weight(1f), placeholder = hint, leadingIcon = icon)
        Spacer(Modifier.width(8.dp))
        CrmButton(button, onSend, enabled = value.isNotBlank(), size = ButtonSize.Md)
    }
}

/** Web TemplatePicker: approved templates only, the chosen one's text shown before sending. */
@Composable
private fun TemplateSheet(ui: ThreadUi, act: ThreadActions, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf<WaTemplate?>(null) }
    CrmBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.inbox_send_template), icon = CrmIcons.MessageSquareText, iconTone = Tone.Wa) {
        val list = ui.templates
        when {
            list == null -> InlineLoader()
            list.isEmpty() -> Text(stringResource(R.string.inbox_no_templates), style = CrmText.body, color = Crm.colors.muted, modifier = Modifier.padding(20.dp))
            else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(list, key = { it.id }) { tpl ->
                    val on = chosen?.id == tpl.id
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (on) Crm.colors.brandSoft else Color.Transparent)
                            .clickable { chosen = tpl }.padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tpl.name, style = CrmText.body, color = if (on) Crm.colors.brandInk else Crm.colors.ink, modifier = Modifier.weight(1f))
                        if (on) Icon(CrmIcons.Check, null, tint = Crm.colors.brand)
                    }
                    Hairline(inset = 20.dp)
                }
            }
        }
        chosen?.let {
            Text(
                it.body, style = CrmText.hint, color = Crm.colors.body,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(CrmShape.field).background(Crm.colors.surface2).padding(12.dp),
            )
        }
        SheetActions(
            stringResource(R.string.inbox_send), { chosen?.let { tpl -> act.sendTemplate(tpl.id, onDismiss) } }, Modifier.padding(16.dp),
            secondary = stringResource(R.string.inbox_cancel), onSecondary = onDismiss, enabled = chosen != null, loading = ui.sending,
        )
    }
}

/** Web MediaPicker: the media library (photos, PDFs, videos), searchable; tap one to send it. */
@Composable
private fun MediaSheet(ui: ThreadUi, act: ThreadActions, imageLoader: ImageLoader?, absolute: (String) -> String?, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf("") }
    var words by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.inbox_send_file), icon = CrmIcons.Paperclip) {
        CrmTextField(words, { words = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), placeholder = stringResource(R.string.inbox_search_files), leadingIcon = CrmIcons.Search)
        ChipRow(Modifier.padding(vertical = 8.dp)) {
            listOf("image" to R.string.inbox_kind_photos, "document" to R.string.inbox_kind_pdfs, "video" to R.string.inbox_kind_videos).forEach { (k, label) ->
                CrmChip(stringResource(label), kind == k, onClick = { kind = if (kind == k) "" else k })
            }
        }
        val all = ui.media
        val shown = all.orEmpty().filter { m ->
            (kind.isEmpty() || m.kind == kind) &&
                (words.isBlank() || listOfNotNull(m.title, m.projectName).joinToString(" ").lowercase().contains(words.trim().lowercase()))
        }
        when {
            all == null -> InlineLoader()
            shown.isEmpty() -> Text(stringResource(R.string.inbox_no_files), style = CrmText.body, color = Crm.colors.muted, modifier = Modifier.padding(20.dp))
            else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                items(shown, key = { it.id }) { m ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = !ui.sending) { act.sendMedia(m.id, onDismiss) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (m.kind == "image" && imageLoader != null && m.preview != null) {
                            AsyncImage(absolute(m.preview), null, imageLoader, Modifier.size(48.dp).clip(CrmShape.chip), contentScale = ContentScale.Crop)
                        } else {
                            com.archstone.connect.ui.design.IconChip(if (m.kind == "video") CrmIcons.Film else if (m.kind == "image") CrmIcons.FileImage else CrmIcons.FileText, t = Tone.Brand)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.title.ifBlank { m.filename ?: "File" }, style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            m.projectName?.let { Text(it, style = CrmText.caption, color = Crm.colors.muted, maxLines = 1) }
                        }
                    }
                    Hairline(inset = 76.dp)
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

/** Web LabelButton: tick labels from the catalogue (at most 12) and save. */
@Composable
private fun LabelsSheet(current: List<String>, catalog: Map<String, String>, saving: Boolean, act: ThreadActions, onDismiss: () -> Unit) {
    val picked = remember { mutableStateListOf<String>().apply { addAll(current) } }
    CrmBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.inbox_labels), icon = CrmIcons.Tag) {
        val names = (catalog.keys + current).distinct()
        if (names.isEmpty()) InfoNote(stringResource(R.string.inbox_no_labels), CrmIcons.Tag, Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(names, key = { it }) { n ->
                CheckRow(n, n in picked, { on ->
                    if (on && picked.size < InboxRules.MAX_LABELS) picked.add(n) else if (!on) picked.remove(n)
                })
            }
        }
        SheetActions(
            stringResource(R.string.inbox_save), { act.saveLabels(picked.toList(), onDismiss) }, Modifier.padding(16.dp),
            secondary = stringResource(R.string.inbox_cancel), onSecondary = onDismiss, loading = saving,
        )
    }
}

/** Protected leads (hot, follow-up, visit, negotiation, booked) move only with a reason of 5+ characters. */
@Composable
private fun ReasonDialog(ask: AssignAsk, onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss = onDismiss, title = stringResource(R.string.inbox_protected_title), icon = CrmIcons.ShieldAlert, iconTone = Tone.Warn) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(ask.message, style = CrmText.body, color = Crm.colors.body)
            CrmTextField(reason, { if (it.length <= 300) reason = it }, Modifier.fillMaxWidth(), label = stringResource(R.string.inbox_reason), singleLine = false, maxLines = 4)
        }
        SheetActions(
            stringResource(R.string.inbox_move_with_reason), { onSend(reason.trim()) }, Modifier.padding(16.dp),
            secondary = stringResource(R.string.inbox_cancel), onSecondary = onDismiss, enabled = reason.trim().length >= 5,
        )
    }
}
