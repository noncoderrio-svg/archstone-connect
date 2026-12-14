@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.callsdash

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.InlineLoader
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.archstone.connect.ui.admin.calls.objs
import com.archstone.connect.ui.admin.calls.str
import androidx.compose.foundation.layout.padding

/**
 * Plays one call recording through the signed-in, permission-checked address (`play_url`, the same one the web's
 * player uses): the session cookie goes in the request header, nothing is saved on the phone, and the server logs
 * every listen. This is playback of a file already on the CRM; the app never records anything.
 */
class RecordingAudio(private val context: Context, private val url: String, private val cookie: String?) {
    private var player: MediaPlayer? = null
    var onState: (prepared: Boolean, playing: Boolean, failed: Boolean) -> Unit = { _, _, _ -> }
    private var prepared = false

    fun start() {
        if (player != null) return
        val p = MediaPlayer()
        player = p
        runCatching {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setDataSource(context, Uri.parse(url), cookie?.let { mapOf("Cookie" to it) } ?: emptyMap())
            p.setOnPreparedListener { prepared = true; it.start(); onState(true, true, false) }
            p.setOnCompletionListener { onState(true, false, false) }
            p.setOnErrorListener { _, _, _ -> onState(prepared, false, true); true }
            p.prepareAsync()
        }.onFailure { onState(false, false, true) }
    }

    fun toggle() {
        val p = player ?: return
        if (!prepared) return
        if (p.isPlaying) { p.pause(); onState(true, false, false) } else { p.start(); onState(true, true, false) }
    }

    fun seekBy(seconds: Int) = seekTo(position() + seconds)

    fun seekTo(seconds: Int) {
        val p = player ?: return
        if (!prepared) return
        p.seekTo((seconds.coerceIn(0, duration()) * 1000))
    }

    fun position(): Int = if (prepared) (player?.currentPosition ?: 0) / 1000 else 0
    fun duration(): Int = if (prepared) ((player?.duration ?: 0) / 1000).coerceAtLeast(0) else 0

    fun speed(rate: Float) {
        val p = player ?: return
        if (!prepared) return
        runCatching { val wasPlaying = p.isPlaying; p.playbackParams = p.playbackParams.setSpeed(rate); if (!wasPlaying) p.pause() }
    }

    fun release() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        prepared = false
    }
}

private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

/**
 * The player sheet (web StickyPlayer): play / pause, 10 seconds back and forward, a seek bar, speed, open the lead,
 * and flag the call for a manager (reason 3..300 characters). [absoluteUrl] and [cookie] come from the app graph.
 */
@Composable
fun RecordingPlayerSheet(
    r: RecordingRow,
    absoluteUrl: String,
    cookie: String?,
    canManage: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onLead: (Long) -> Unit,
    onFlag: (String) -> Unit,
    onUnflag: () -> Unit,
    whenText: String,
    /** The signed-in app and person: with them the sheet adds the AI panel, Download, Delete and "Who opened". */
    graph: com.archstone.connect.AppGraph? = null,
    session: com.archstone.connect.data.Session? = null,
    onChanged: () -> Unit = {},
    /** False on the lead's own page, where "Open lead" would open the same lead. */
    showOpenLead: Boolean = true,
) {
    val context = LocalContext.current
    val api = remember(graph) { graph?.let { com.archstone.connect.ui.admin.calls.CallsAdminApi(it.client) } }
    val snackbar = com.archstone.connect.ui.design.LocalSnackbar.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val del = api?.let { com.archstone.connect.ui.admin.calls.rememberDeleteFlow(it, snackbar) { onChanged(); onDismiss() } }
    var panel by remember { mutableStateOf(false) }
    var access by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    val manageRec = session?.can("recording.manage") == true
    val canDelete = session?.can("calls.delete") == true
    val canDownload = session?.can("recording.download") == true
    val audio = remember(absoluteUrl) { RecordingAudio(context.applicationContext, absoluteUrl, cookie) }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var position by remember { mutableStateOf(0) }
    var length by remember { mutableStateOf(r.durationSeconds ?: 0) }
    var speed by remember { mutableStateOf(1f) }
    var flagging by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    DisposableEffect(audio) {
        audio.onState = { p, pl, f -> prepared = p; playing = pl; failed = f; if (p) length = audio.duration().takeIf { it > 0 } ?: length }
        audio.start()
        onDispose { audio.release() }
    }
    LaunchedEffect(playing) {
        while (playing) { position = audio.position(); delay(250) }
        position = audio.position()
    }
    CrmBottomSheet(onDismiss = onDismiss, title = CallRules.title(r), subtitle = CallRules.subtitle(r, whenText), icon = CrmIcons.AudioLines, iconTone = Tone.Accent) {
        when {
            failed -> ErrorNote("This recording could not be played here. The file may be missing from the server, this phone may not support its format, or you may not be allowed to listen to it.")
            !prepared -> InlineLoader("Loading the recording")
        }
        Slider(
            value = if (length > 0) position.toFloat() / length else 0f,
            onValueChange = { v -> position = (v * length).toInt(); audio.seekTo(position) },
            enabled = prepared && length > 0,
            colors = SliderDefaults.colors(thumbColor = Crm.colors.brand, activeTrackColor = Crm.colors.brand, inactiveTrackColor = Crm.colors.line),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(CallRules.clock(position), style = CrmText.label, color = Crm.colors.body)
            Text(" / ${CallRules.clock(length)}", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.weight(1f))
            CrmButton("${com.archstone.connect.ui.account.Fmt.trimNum(speed)}×", {
                speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]; audio.speed(speed)
            }, size = ButtonSize.Sm, enabled = prepared)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconAction(CrmIcons.RotateCcw, "Back 10 seconds", { audio.seekBy(-10); position = audio.position() }, enabled = prepared)
            IconAction(if (playing) CrmIcons.Pause else CrmIcons.Play, if (playing) "Pause" else "Play", { audio.toggle() }, t = Tone.Brand, enabled = prepared)
            IconAction(CrmIcons.RotateCw, "Forward 10 seconds", { audio.seekBy(10); position = audio.position() }, enabled = prepared)
        }
        if (r.flagged) Notice("Flagged" + (r.flaggedByName?.takeIf { it.isNotBlank() }?.let { " by $it" } ?: "") + (r.flagReason?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""))
        r.ai?.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = CrmText.body, color = Crm.colors.body) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showOpenLead) r.lead?.let { l -> CrmButton("Open lead", { onLead(l.id) }, Modifier.weight(1f), icon = CrmIcons.UserRound) }
            if (!r.parked && !r.flagged) CrmButton("Flag", { flagging = true }, Modifier.weight(1f), icon = CrmIcons.Flag)
            if (r.flagged && canManage) CrmButton("Remove flag", onUnflag, Modifier.weight(1f), enabled = !busy)
        }
        if (flagging) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmTextField(reason, { reason = it.take(300) }, label = "Why should a manager review this call?", singleLine = false, minLines = 2)
            CrmButton("Flag recording", { onFlag(reason.trim()); flagging = false }, Modifier.fillMaxWidth(), variant = ButtonVariant.Primary, enabled = reason.trim().length >= 3 && !busy)
        }
        if (api != null) {
            // web StickyPlayer: the AI panel (not for a recording that is not on a lead yet), then the file actions.
            if (r.parked) Text("Transcript and AI summary work once this is linked to a lead.", style = CrmText.hint, color = Crm.colors.muted)
            else if (r.lead != null) CrmButton(if (panel) "Hide AI summary and transcript" else "AI summary and transcript", { panel = !panel },
                Modifier.fillMaxWidth(), variant = if (panel) ButtonVariant.Soft else ButtonVariant.Secondary, icon = CrmIcons.Sparkles)
            if (panel && !r.parked && r.lead != null) CallAiPanel(api, session, r.id, del,
                onSeek = { s -> audio.seekTo(s); position = audio.position(); if (!playing) audio.toggle() }, onChanged = onChanged)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (manageRec && !r.parked) CrmButton("Who opened this recording", { access = true }, size = ButtonSize.Sm, icon = CrmIcons.History)
                if (canDownload) CrmButton("Download", {
                    if (!downloading) scope.launch {
                        downloading = true
                        val msg = graph?.let { g -> RecordingFiles.download(context, g, absoluteUrl, r) } ?: "Could not start the download."
                        downloading = false
                        snackbar.showSnackbar(msg)
                    }
                }, size = ButtonSize.Sm, icon = CrmIcons.Download, loading = downloading)
                if (canDelete || manageRec) CrmButton("Delete this recording", {
                    if (canDelete && del != null) del.recordings(listOf(r.ref), CallRules.title(r)) else confirmDelete = true
                }, variant = ButtonVariant.Danger, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
                if (canDelete && !r.parked && r.lead != null && del != null) CrmButton("Delete AI results", {
                    del.simple("call-delete/ai/${r.id}", "Delete the AI summary and transcript?",
                        "The AI summary, the transcript and any suggested follow-ups of this call go to the Trash for 30 days. The recording itself stays.", "AI results deleted.")
                }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.Trash2)
            }
        }
        Text("Every listen is written to the CRM's activity log.", style = CrmText.hint, color = Crm.colors.muted)
    }
    del?.let { com.archstone.connect.ui.admin.calls.DeleteFlowHost(it) }
    if (access && api != null) RecordingAccessSheet(api, r.id) { access = false }
    if (confirmDelete && api != null) com.archstone.connect.ui.design.ConfirmDialog(
        "Delete this recording?",
        "The recording of ${CallRules.title(r)} will be moved to the Trash for 30 days, with its transcript and AI summary. An admin can bring it back from there. The copy on the phone is not touched.",
        "Delete recording", danger = true, dismiss = "Keep it",
        onConfirm = {
            confirmDelete = false
            scope.launch {
                try {
                    api.delete(if (r.parked) "call-recordings/parked/${r.id}" else "call-recordings/${r.id}")
                    snackbar.showSnackbar("Recording deleted."); onChanged(); onDismiss()
                } catch (e: Exception) { snackbar.showSnackbar((e as? com.archstone.connect.data.ApiError)?.message ?: "Something went wrong. Please try again.") }
            }
        },
        onDismiss = { confirmDelete = false },
    )
}

private val ACCESS_WORDS = mapOf(
    "recording.listen" to "Listened", "recording.download" to "Downloaded", "recording.transcript_read" to "Read the transcript",
    "call_ai.analyse" to "Sent it to AI for a summary", "call_ai.transcribe" to "Sent it to AI for a transcript",
)

/** "Who opened this recording" (web AccessModal): GET /call-recordings/:id/access, for recording.manage. */
@Composable
fun RecordingAccessSheet(api: com.archstone.connect.ui.admin.calls.CallsAdminApi, id: Long, onDismiss: () -> Unit) {
    var rows by remember(id) { mutableStateOf<List<kotlinx.serialization.json.JsonObject>?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        try { rows = api.get("call-recordings/$id/access").objs("rows") }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = (e as? com.archstone.connect.data.ApiError)?.message ?: "Could not load who opened it." }
    }
    CrmBottomSheet(onDismiss = onDismiss, title = "Who opened this recording", icon = CrmIcons.History) {
        val list = rows
        when {
            error != null -> ErrorNote(error!!)
            list == null -> InlineLoader()
            list.isEmpty() -> Text("Nobody has opened it yet", style = CrmText.body, color = Crm.colors.muted)
            else -> list.forEach { a ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("${a.str("actor")} · ${ACCESS_WORDS[a.str("action")] ?: a.str("action")}", style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                    Text(com.archstone.connect.ui.account.Fmt.dateTime(a.str("created_at")), style = CrmText.caption, color = Crm.colors.muted)
                }
            }
        }
    }
}

/** Download (recording.download): fetched with the app's own signed-in client into the private cache, then offered read-only. */
object RecordingFiles {
    fun fileName(r: RecordingRow): String {
        val ext = when {
            r.mime?.contains("mpeg") == true -> "mp3"; r.mime?.contains("amr") == true -> "amr"; r.mime?.contains("wav") == true -> "wav"
            r.mime?.contains("ogg") == true -> "ogg"; else -> "m4a"
        }
        return "recording-${r.id}.$ext"
    }

    suspend fun download(context: Context, graph: com.archstone.connect.AppGraph, playUrl: String, r: RecordingRow): String {
        val url = playUrl + (if ('?' in playUrl) "&" else "?") + "download=1"
        val app = context.applicationContext
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                graph.client.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { res ->
                    if (res.code == 403) error("You don't have permission to download recordings.")
                    if (!res.isSuccessful) error("The download failed (HTTP ${res.code}).")
                    val dir = java.io.File(app.cacheDir, "attachments").apply { mkdirs() }
                    val file = java.io.File(dir, fileName(r))
                    res.body?.byteStream()?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: error("The download was empty.")
                    file to (res.body?.contentType()?.let { "${it.type}/${it.subtype}" } ?: (r.mime ?: "audio/*"))
                }
            }
        }
        return result.fold({ (file, mime) ->
            runCatching {
                val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime).putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(android.content.Intent.createChooser(send, "Save or share the recording").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                "Downloaded. Choose where to save or share it."
            }.getOrElse { "Downloaded, but no app on this phone can open it." }
        }, { it.message ?: "The download failed." })
    }
}

