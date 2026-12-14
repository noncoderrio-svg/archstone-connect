@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.files

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.data.errorMessage
import com.archstone.connect.ui.account.Choice
import com.archstone.connect.ui.account.CommonApi
import com.archstone.connect.ui.account.Fmt
import com.archstone.connect.ui.account.ManageNav
import com.archstone.connect.ui.account.PickChip
import com.archstone.connect.ui.account.ProjectRef
import com.archstone.connect.ui.account.copyText
import com.archstone.connect.ui.account.manageService
import com.archstone.connect.ui.account.openUri
import com.archstone.connect.ui.account.shareText
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SearchField
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.tone
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.QueryMap
import java.util.concurrent.TimeUnit

// server/routes/control.ts: GET /media, POST /media (raw body), DELETE /media/:id; public links /public/media/<token>/<name>
interface FilesApi {
    @GET("media") suspend fun list(@QueryMap q: Map<String, String>): MediaList
    @DELETE("media/{id}") suspend fun delete(@Path("id") id: Long): Ok
}

@Serializable data class Ok(val ok: Boolean = false)

@Serializable
data class MediaItem(
    val id: Long = 0,
    @SerialName("project_id") val projectId: Long? = null,
    val title: String = "",
    val kind: String = "document",
    val filename: String = "",
    val mime: String = "",
    val size: Long = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("project_name") val projectName: String? = null,
    @SerialName("uploaded_by_name") val uploadedByName: String? = null,
    /** The full public share link (for WhatsApp). */
    val url: String = "",
    /** The same file as a path on the CRM. */
    val preview: String = "",
)

@Serializable data class Storage(val used: Long = 0, val limit: Long = 0, @SerialName("max_file") val maxFile: Long = 100L * 1048576)
@Serializable data class MediaList(val media: List<MediaItem> = emptyList(), val storage: Storage = Storage())

/** Rules of the web Property Files page (pages/Media.tsx). */
object FileRules {
    const val VIDEO_LIMIT = 16L * 1048576
    const val IMAGE_LIMIT = 5L * 1048576
    val ACCEPT = arrayOf("application/pdf", "image/jpeg", "image/png", "image/webp", "video/mp4")

    /** A plain-words warning when WhatsApp may refuse the file, or null. */
    fun sizeWarning(m: MediaItem): String? = when {
        m.kind == "video" && m.size > VIDEO_LIMIT -> "Over 16 MB: WhatsApp will not take this video. Send the link instead."
        m.kind == "image" && m.size > IMAGE_LIMIT -> "Over 5 MB: WhatsApp may refuse this photo. Send the link instead."
        else -> null
    }

    fun kindLabel(kind: String) = when (kind) { "document" -> "PDF"; "image" -> "Image"; "video" -> "Video"; else -> kind }
    fun kindTone(kind: String) = when (kind) { "video" -> Tone.Violet; "document" -> Tone.Gold; else -> Tone.Brand }

    fun filter(list: List<MediaItem>, q: String, kind: String, sort: String): List<MediaItem> {
        val w = q.trim().lowercase()
        val out = list.filter { m -> (kind.isEmpty() || m.kind == kind) && (w.isEmpty() || listOf(m.title, m.projectName.orEmpty()).any { it.lowercase().contains(w) }) }
        return when (sort) {
            "name" -> out.sortedBy { it.title.lowercase() }
            "size" -> out.sortedByDescending { it.size }
            else -> out
        }
    }

    /** Storage share 0..100 and its colour: 90%+ danger, 75%+ warn. */
    fun storageShare(s: Storage): Int = if (s.limit <= 0) 0 else minOf(100, Math.round(s.used * 100.0 / s.limit).toInt())
    fun storageTone(share: Int) = when { share >= 90 -> Tone.Danger; share >= 75 -> Tone.Warn; else -> Tone.Brand }

    /** A title from a file name: "skyline_brochure-v2.pdf" → "skyline brochure v2". */
    fun titleFrom(name: String) = name.substringBeforeLast('.').replace(Regex("[-_]+"), " ").trim()
}

data class FilesUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val data: MediaList? = null,
    val projects: List<ProjectRef> = emptyList(),
    val project: String = "",
    val canManage: Boolean = false,
    /** Upload progress 0..100 while sending; null when idle. */
    val progress: Int? = null,
    val uploadError: String? = null,
)

class FilesViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: FilesApi = graph.manageService()
    private val common: CommonApi = graph.manageService()
    private val _ui = MutableStateFlow(FilesUi(canManage = session.can("media.manage")))
    val ui: StateFlow<FilesUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init {
        load()
        viewModelScope.launch { call { common.projects() }.onSuccess { r -> _ui.update { it.copy(projects = r.projects) } } }
    }

    fun absolute(path: String): String = graph.client.absolute(path) ?: path

    fun setProject(p: String) { _ui.update { it.copy(project = p) }; load() }
    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            call { api.list(if (_ui.value.project.isNotEmpty()) mapOf("project" to _ui.value.project) else emptyMap()) }
                .onSuccess { r -> _ui.update { it.copy(loading = false, refreshing = false, data = r, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
        }
    }

    fun delete(m: MediaItem) {
        viewModelScope.launch {
            call { api.delete(m.id) }
                .onSuccess { _messages.tryEmit("File deleted"); load(quiet = true) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
        }
    }

    /**
     * Streams the chosen file to POST /api/media?title=&name=&project_id= as the raw body (the web's
     * uploadWithProgress), reading it from the content resolver so a 100 MB video never sits in memory.
     */
    fun upload(resolver: ContentResolver, uri: Uri, name: String, size: Long, title: String, projectId: Long?, onDone: () -> Unit) {
        if (_ui.value.progress != null) return
        _ui.update { it.copy(progress = 0, uploadError = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val url = graph.client.serverUrl.resolve("api/media")!!.newBuilder()
                        .addQueryParameter("title", title.ifBlank { name })
                        .addQueryParameter("name", name)
                        .apply { if (projectId != null) addQueryParameter("project_id", projectId.toString()) }
                        .build()
                    val type = (resolver.getType(uri) ?: "application/octet-stream").toMediaType()
                    val body = StreamBody(resolver, uri, size, type) { p -> _ui.update { it.copy(progress = p) } }
                    val client = graph.client.http.newBuilder().writeTimeout(10, TimeUnit.MINUTES).readTimeout(2, TimeUnit.MINUTES).build()
                    client.newCall(Request.Builder().url(url).post(body).build()).execute().use { r ->
                        if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, r.body?.string()))
                    }
                }
            }
            result.onSuccess { _messages.tryEmit("File saved"); _ui.update { it.copy(progress = null) }; onDone(); load(quiet = true) }
                .onFailure { e ->
                    val msg = (e as? ApiError)?.message ?: "The upload stopped. Check your internet and try again."
                    _ui.update { it.copy(progress = null, uploadError = msg) }
                }
        }
    }

    fun clearUploadError() = _ui.update { it.copy(uploadError = null) }
}

/** A request body read straight from a content Uri, reporting progress 0..100. */
private class StreamBody(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val size: Long,
    private val type: MediaType,
    private val onProgress: (Int) -> Unit,
) : RequestBody() {
    override fun contentType() = type
    override fun contentLength() = if (size > 0) size else -1
    override fun writeTo(sink: BufferedSink) {
        val input = resolver.openInputStream(uri) ?: throw java.io.IOException("The file could not be opened.")
        input.source().use { src ->
            var sent = 0L
            var last = -1
            val buffer = okio.Buffer()
            while (true) {
                val n = src.read(buffer, 64 * 1024)
                if (n == -1L) break
                sink.write(buffer, n)
                sent += n
                if (size > 0) { val p = (sent * 100 / size).toInt().coerceIn(0, 100); if (p != last) { last = p; onProgress(p) } }
            }
        }
    }
}

/** Name and size of a picked file. */
data class Picked(val uri: Uri, val name: String, val size: Long)

private fun describe(resolver: ContentResolver, uri: Uri): Picked {
    var name = "file"
    var size = -1L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
    }
    return Picked(uri, name, size)
}

/** Property Files (web /files): brochures, photos, floor plans and videos ready to send on WhatsApp. */
@Composable
fun FilesScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: FilesViewModel = viewModel { FilesViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    FilesContent(
        ui, nav, absolute = vm::absolute, onProject = vm::setProject, onRefresh = vm::refresh, onRetry = { vm.load() }, onDelete = vm::delete,
        onUpload = { p, title, project, done -> vm.upload(context.contentResolver, p.uri, p.name, p.size, title, project, done) },
        describe = { describe(context.contentResolver, it) }, onClearUploadError = vm::clearUploadError,
    )
}

@Composable
fun FilesContent(
    ui: FilesUi,
    nav: ManageNav,
    absolute: (String) -> String,
    onProject: (String) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onDelete: (MediaItem) -> Unit,
    onUpload: (Picked, String, Long?, () -> Unit) -> Unit = { _, _, _, _ -> },
    describe: (Uri) -> Picked = { Picked(it, "file", -1) },
    onClearUploadError: () -> Unit = {},
) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    var q by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("") }
    var viewing by remember { mutableStateOf<MediaItem?>(null) }
    var deleting by remember { mutableStateOf<MediaItem?>(null) }
    var uploading by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(said) { said?.let { snackbar.showSnackbar(it); said = null } }
    val rows = FileRules.filter(ui.data?.media.orEmpty(), q, kind, sort)
    val copy: (MediaItem) -> Unit = { m -> said = if (copyText(context, m.title, m.url)) "Link copied" else "Could not copy. Open the file and copy its address." }
    val open: (MediaItem) -> Unit = { m -> if (m.kind == "image") viewing = m else if (!openUri(context, absolute(m.preview))) said = "No app on this phone can open this file." }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_files), subtitle = androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_files_sub), onBack = nav.back) {
                if (ui.canManage) IconAction(CrmIcons.Upload, "Upload a file", { uploading = true }, t = Tone.Brand)
            }
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    ui.loading && ui.data == null -> SkeletonCards(4)
                    ui.error != null && ui.data == null -> ErrorState(ui.error, onRetry)
                    else -> LazyVerticalGrid(
                        GridCells.Fixed(2),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ui.data?.storage?.takeIf { it.limit > 0 }?.let { s ->
                                    val share = FileRules.storageShare(s)
                                    Column {
                                        Row {
                                            Text("Storage", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                                            Text("${Fmt.size(s.used)} of ${Fmt.size(s.limit)}", style = CrmText.hint, color = Crm.colors.muted)
                                        }
                                        ProgressBar(share / 100f, Modifier.padding(top = 4.dp), t = FileRules.storageTone(share), height = 6.dp)
                                    }
                                }
                                SearchField(q, { q = it }, "Search files")
                                ChipRow(contentPadding = PaddingValues(0.dp)) {
                                    PickChip("Project", ui.project, ui.projects.map { Choice(it.id.toString(), it.name) }, onProject)
                                    PickChip("Type", kind, listOf(Choice("image", "Images"), Choice("document", "PDFs"), Choice("video", "Videos")), { kind = it })
                                    PickChip("Sort", sort, listOf(Choice("", "Newest first"), Choice("name", "Name A to Z"), Choice("size", "Largest first")), { sort = it }, clearable = false)
                                }
                                Text("${rows.size} of ${ui.data?.media?.size ?: 0} files", style = CrmText.hint, color = Crm.colors.muted)
                            }
                        }
                        if (rows.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            val filtered = q.isNotBlank() || kind.isNotEmpty() || ui.project.isNotEmpty()
                            EmptyState(CrmIcons.FolderOpen, if (filtered) "No files match" else "No files yet", if (filtered) "Try clearing a filter." else "Upload your first brochure or photo.", t = Tone.Gold) {
                                if (!filtered && ui.canManage) BigButton("Upload a file", { uploading = true }, icon = CrmIcons.Upload)
                            }
                        }
                        items(rows, key = { it.id }) { m ->
                            MediaCard(m, absolute, ui.canManage, onOpen = { open(m) }, onCopy = { copy(m) }, onShare = { shareText(context, "${m.title}\n${m.url}", "Send ${m.title}") }, onDelete = { deleting = m })
                        }
                    }
                }
            }
        }
    }
    viewing?.let { m ->
        CrmBottomSheet(onDismiss = { viewing = null }, title = m.title, subtitle = "${m.projectName ?: "General"} · ${Fmt.size(m.size)}", icon = CrmIcons.FileImage) {
            AsyncImage(absolute(m.preview), m.title, Modifier.fillMaxWidth().clip(CrmShape.card), contentScale = ContentScale.FillWidth)
            FileRules.sizeWarning(m)?.let { Notice(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CrmButton("Copy link", { copy(m) }, Modifier.weight(1f), icon = CrmIcons.Copy)
                CrmButton("Share", { shareText(context, "${m.title}\n${m.url}", "Send ${m.title}") }, Modifier.weight(1f), variant = ButtonVariant.Primary, icon = CrmIcons.Share)
            }
        }
    }
    deleting?.let { m ->
        ConfirmDialog("Delete this file?", "Links already sent will stop working.", "Delete", onConfirm = { deleting = null; onDelete(m) }, onDismiss = { deleting = null }, danger = true)
    }
    if (uploading) UploadSheet(ui, describe, onDismiss = { if (ui.progress == null) { uploading = false; onClearUploadError() } }) { p, title, project ->
        onUpload(p, title, project) { uploading = false }
    }
}

@Composable
private fun MediaCard(m: MediaItem, absolute: (String) -> String, canManage: Boolean, onOpen: () -> Unit, onCopy: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val p = tone(FileRules.kindTone(m.kind))
    CrmCard(padding = PaddingValues(0.dp), tone = FileRules.kindTone(m.kind)) {
        Column {
            Box(Modifier.fillMaxWidth().height(120.dp).clickable(onClickLabel = "Open ${m.title}", onClick = onOpen).background(p.bg), contentAlignment = Alignment.Center) {
                if (m.kind == "image") AsyncImage(absolute(m.preview), m.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(if (m.kind == "video") CrmIcons.Film else CrmIcons.FileText, null, Modifier.size(36.dp), tint = p.fg)
            }
            Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
                Text(m.title, style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${m.projectName ?: "General"} · ${Fmt.size(m.size)}", style = CrmText.hint, color = Crm.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                FileRules.sizeWarning(m)?.let { Text(it, style = CrmText.hint, color = Crm.colors.warnInk, maxLines = 3) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(FileRules.kindLabel(m.kind), FileRules.kindTone(m.kind))
                    Box(Modifier.weight(1f))
                    IconAction(CrmIcons.Copy, "Copy share link", onCopy)
                    IconAction(CrmIcons.Share, "Share ${m.title}", onShare)
                }
                if (canManage) Row { Box(Modifier.weight(1f)); IconAction(CrmIcons.Trash2, "Delete file", onDelete, tint = Crm.colors.dangerInk) }
            }
        }
    }
}

@Composable
private fun UploadSheet(ui: FilesUi, describe: (Uri) -> Picked, onDismiss: () -> Unit, onUpload: (Picked, String, Long?) -> Unit) {
    var picked by remember { mutableStateOf<Picked?>(null) }
    var title by remember { mutableStateOf("") }
    var project by remember { mutableStateOf("") }
    val maxFile = ui.data?.storage?.maxFile ?: (100L * 1048576)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { val p = describe(uri); picked = p; if (title.isBlank()) title = FileRules.titleFrom(p.name) }
    }
    val tooBig = (picked?.size ?: 0) > maxFile
    CrmBottomSheet(onDismiss = onDismiss, title = "Upload a property file", icon = CrmIcons.Upload) {
        CrmCard(onClick = { pick.launch(FileRules.ACCEPT) }, tone = Tone.Brand) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(CrmIcons.Upload, null, Modifier.size(28.dp), tint = Crm.colors.brandInk)
                Text(picked?.name ?: "Choose a file", style = CrmText.rowTitle, color = Crm.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(picked?.let { (if (it.size > 0) "${Fmt.size(it.size)}. " else "") + "Tap to change." } ?: "PDF, JPG, PNG, WebP or MP4", style = CrmText.hint, color = Crm.colors.muted)
            }
        }
        Text("Brochures, floor plans, photos or walkthrough videos, up to 100 MB. WhatsApp accepts PDFs up to 100 MB, videos up to 16 MB and photos up to 5 MB. For larger files, send the share link.",
            style = CrmText.hint, color = Crm.colors.muted)
        if (tooBig) ErrorNote("This file is ${Fmt.size(picked!!.size)}, which is over the 100 MB limit. Please compress it first.")
        CrmTextField(title, { title = it.take(120) }, label = "Title", placeholder = "e.g. Skyline Residences brochure")
        ChipRow(contentPadding = PaddingValues(0.dp)) {
            PickChip("Project", project, ui.projects.map { Choice(it.id.toString(), it.name) }, { project = it }, all = "General")
        }
        ui.progress?.let { p ->
            ProgressBar(p / 100f, height = 8.dp)
            Text(if (p < 100) "Uploading $p%" else "Saving…", style = CrmText.hint, color = Crm.colors.muted)
        }
        ui.uploadError?.let { ErrorNote(it) }
        SheetActions("Upload", { picked?.let { onUpload(it, title.trim(), project.toLongOrNull()) } }, secondary = "Cancel", onSecondary = onDismiss,
            enabled = picked != null && !tooBig && (title.trim().length >= 2 || (picked?.name?.length ?: 0) >= 2), loading = ui.progress != null)
    }
}
