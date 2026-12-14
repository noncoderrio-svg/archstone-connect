package com.archstone.connect.ui.admin.settings

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.archstone.connect.R
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** The built-in sounds (shared/sounds.ts BUILTIN_SOUNDS), rendered into res/raw by scripts/render-sounds.ts. */
internal val BUILTIN_SOUNDS = listOf(
    "chime" to "New lead chime", "pop" to "Message pop", "bell" to "Reminder bell", "visit" to "Visit tone",
    "knock" to "Approval knock", "success" to "Success celebration", "ping" to "Soft ping", "glow" to "Gentle glow",
)

private fun builtinRes(key: String): Int? = when (key) {
    "chime" -> R.raw.crm_chime; "pop" -> R.raw.crm_pop; "bell" -> R.raw.crm_bell; "visit" -> R.raw.crm_visit
    "knock" -> R.raw.crm_knock; "success" -> R.raw.crm_success; "ping" -> R.raw.crm_ping; "glow" -> R.raw.crm_glow
    else -> null
}

/** The choice list of a sound picker: built-in, then uploaded, then No sound (web Choices). */
internal fun soundChoices(uploads: List<JsonObject>, withDefault: String? = null): List<Pair<String, String>> =
    listOfNotNull(withDefault?.let { "" to it }) +
        BUILTIN_SOUNDS.map { "builtin:${it.first}" to it.second } +
        uploads.map { "upload:${it.long("id")}" to "${it.str("name")} (uploaded)" } +
        listOf("none" to "No sound")

internal fun soundLabel(choice: String?, uploads: List<JsonObject>): String = when {
    choice == null || choice.isEmpty() -> "Company sound"
    choice == "none" -> "No sound"
    choice.startsWith("upload:") -> uploads.firstOrNull { "upload:${it.long("id")}" == choice }?.str("name") ?: "Company sound"
    else -> BUILTIN_SOUNDS.firstOrNull { "builtin:${it.first}" == choice }?.second ?: "Company sound"
}

/** Plays one sound choice at a volume, like the web preview. Uploaded files are fetched with the person's sign-in. */
internal class SoundPreview(private val context: Context, private val api: SettingsApi) {
    private var player: MediaPlayer? = null

    fun stop() { runCatching { player?.release() }; player = null }

    /** Returns a plain message when nothing could play, else null. */
    suspend fun play(choice: String, volume: Int): String? {
        stop()
        if (choice == "none") return "That alert is set to No sound."
        val p = MediaPlayer()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        return try {
            if (choice.startsWith("upload:")) {
                val id = choice.removePrefix("upload:")
                val f = File(context.cacheDir, "sound-$id")
                if (!f.exists() || f.length() == 0L) f.writeBytes(api.bytes("/sounds/files/$id"))
                p.setDataSource(f.absolutePath)
            } else {
                val res = builtinRes(choice.removePrefix("builtin:")) ?: return "That sound is not on this phone."
                context.resources.openRawResourceFd(res).use { p.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            }
            val v = (volume.coerceIn(0, 100)) / 100f
            p.setVolume(v, v)
            p.prepare()
            p.setOnCompletionListener { it.release(); if (player === it) player = null }
            p.start()
            player = p
            null
        } catch (e: Throwable) {
            runCatching { p.release() }
            e.message?.takeIf { it.isNotBlank() && e is com.archstone.connect.data.ApiError } ?: "The sound could not be played."
        }
    }
}

@Composable
internal fun rememberPreview(api: SettingsApi): SoundPreview {
    val context = LocalContext.current
    val p = remember(api) { SoundPreview(context.applicationContext, api) }
    DisposableEffect(p) { onDispose { p.stop() } }
    return p
}

@Composable
internal fun VolumeSlider(label: String, value: Int, onChange: (Int) -> Unit, enabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Outlined.VolumeUp, null, tint = Crm.colors.muted, modifier = Modifier.size(20.dp))
        Slider(
            value.toFloat(), { onChange((it / 5).toInt() * 5) }, Modifier.weight(1f).padding(horizontal = 8.dp), enabled = enabled, valueRange = 0f..100f, steps = 19,
            colors = SliderDefaults.colors(thumbColor = Crm.colors.brand, activeTrackColor = Crm.colors.brand, inactiveTrackColor = Crm.colors.line),
        )
        Text("$value%", style = CrmText.label, color = Crm.colors.ink, modifier = Modifier.width(44.dp))
    }
    Muted(label)
}

/** Settings, Sounds: company sound per alert, volume, quiet hours and staff choice, uploaded sounds, and the person's own. */
@Composable
internal fun SoundsTab(api: SettingsApi, onBack: () -> Unit) {
    val load = rememberLoad(Unit) { api.get("/sounds") }
    val run = rememberRunner()
    val preview = rememberPreview(api)
    val scope = rememberCoroutineScope()
    val cfg = load.data
    val company = cfg?.obj("company") ?: JsonObject(emptyMap())
    var choices by remember(cfg) { mutableStateOf(company.obj("choices")) }
    var volume by remember(cfg) { mutableStateOf(company.int("volume", 80)) }
    var quiet by remember(cfg) { mutableStateOf(company.flag("respect_quiet")) }
    var lock by remember(cfg) { mutableStateOf(company.flag("staff_can_change")) }
    val manage = cfg?.flag("can_manage") == true
    val dirty = cfg != null && (choices != company.obj("choices") || volume != company.int("volume", 80) || quiet != company.flag("respect_quiet") || lock != company.flag("staff_can_change"))
    fun play(choice: String, v: Int) = scope.launch { preview.play(choice, v)?.let(run::toast) }
    SettingsPage(
        "Sounds", onBack, subtitle = "What plays when an alert arrives",
        bottom = if (cfg != null && manage) ({
            SaveBar(dirty, run.busy, saveLabel = "Save sound settings", onUndo = { choices = company.obj("choices"); volume = company.int("volume", 80); quiet = company.flag("respect_quiet"); lock = company.flag("staff_can_change") },
                onSave = {
                    run.run("Sound settings saved", onDone = { load.reload() }) {
                        api.put("/sounds/company", JsonObject(mapOf("choices" to choices, "volume" to JsonPrimitive(volume), "respect_quiet" to JsonPrimitive(quiet), "staff_can_change" to JsonPrimitive(lock))))
                    }
                })
        }) else null,
    ) {
        when {
            cfg == null && load.loading -> CenteredLoading()
            cfg == null -> ErrorState(load.error ?: "Could not load the sounds.", load.reload)
            else -> {
                val types = cfg.objects("types")
                val uploads = cfg.objects("uploads")
                if (!manage) Notice("Only an administrator can change the company sounds. You can listen to them here.")
                SectionCard("Sound for each alert", icon = Icons.Outlined.MusicNote, iconTone = Tone.Violet,
                    hint = "Pick what plays when each kind of alert arrives. Sound never replaces the pop-up and the bell, it only adds to them.") {
                    types.forEachIndexed { i, t ->
                        if (i > 0) Hairline()
                        val key = t.str("key")
                        val current = choices.str(key).ifBlank { "builtin:${t.str("builtin")}" }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceField(t.str("label"), current, soundChoices(uploads), { choices = choices.with(key, it) }, Modifier.weight(1f), enabled = manage)
                            CrmButton("Play", { play(current, volume) }, size = ButtonSize.Sm, icon = Icons.Outlined.PlayArrow)
                        }
                    }
                }
                SectionCard("Volume, quiet hours and staff choice", icon = Icons.Outlined.Tune, iconTone = Tone.Brand) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VolumeSlider("Company volume", volume, { volume = it }, enabled = manage)
                        val q = cfg.obj("quiet")
                        val qLine = (if (q.int("start") == q.int("end")) "Quiet hours are not set." else "Uses the quiet hours in the Alerts tab: ${SettingsFormat.hour(q.int("start"))} to ${SettingsFormat.hour(q.int("end"))}.") +
                            (if (company.flag("respect_quiet") && !q.flag("active")) " Quiet hours are switched off there, so sounds can play at any time." else "")
                        SwitchRow("No sounds during quiet hours", quiet, { quiet = it }, line = qLine, enabled = manage)
                        SwitchRow("Staff may change their own sounds", lock, { lock = it }, enabled = manage,
                            line = "When this is off, everyone hears the company sounds. People can still turn sound off or change the volume.")
                    }
                }
                UploadsCard(api, cfg, manage, onUse = { type, id -> choices = choices.with(type, "upload:$id") }, play = { play("upload:$it", volume) }, reload = load.reload, choices = choices)
                MySoundsCard(api)
            }
        }
    }
}

@Composable
private fun UploadsCard(api: SettingsApi, cfg: JsonObject, manage: Boolean, onUse: (String, Long) -> Unit, play: (Long) -> Unit, reload: () -> Unit, choices: JsonObject) {
    val context = LocalContext.current
    val run = rememberRunner()
    val scope = rememberCoroutineScope()
    val limits = cfg.obj("limits")
    val maxBytes = limits.long("bytes") ?: 1_048_576
    val maxSeconds = limits.int("seconds", 5)
    var file by remember { mutableStateOf<PickedFile?>(null) }
    var name by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        problem = ""; file = null
        if (uri == null) return@rememberLauncherForActivityResult
        val f = pickedFile(context, uri)
        if (f.size > maxBytes) { problem = "That file is over 1 MB. Use a shorter or smaller sound."; return@rememberLauncherForActivityResult }
        // Checked on the phone first, so a wrong file is turned away before it is sent (the server checks again).
        val seconds = runCatching {
            MediaMetadataRetriever().run { try { setDataSource(context, uri); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000.0) } finally { release() } }
        }.getOrNull()
        if (seconds != null && seconds > maxSeconds + 0.25) { problem = "That sound is ${String.format(java.util.Locale.US, "%.1f", seconds)} seconds long. Sounds can be at most $maxSeconds seconds."; return@rememberLauncherForActivityResult }
        file = f
        if (name.isBlank()) name = f.name.substringBeforeLast('.').take(60)
    }
    val uploads = cfg.objects("uploads")
    val types = cfg.objects("types")
    SectionCard("Your own sounds", icon = Icons.Outlined.LibraryMusic, iconTone = Tone.Gold,
        hint = "MP3, WAV, OGG or M4A, up to 1 MB and $maxSeconds seconds. Files are checked, kept privately and only played to signed-in staff.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (manage) Boxed {
                CrmButton(file?.let { "${it.name} · ${SettingsFormat.kb(it.size)}" } ?: "Choose a sound file", { picker.launch("audio/*") }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Upload)
                if (file != null) CrmTextField(name, { name = it.take(60) }, label = "Name")
                if (problem.isNotEmpty()) Text(problem, style = CrmText.label, color = Crm.colors.dangerInk)
                progress?.let { ProgressBar(it / 100f) }
                if (file != null) CrmButton(progress?.let { "Uploading $it%" } ?: "Upload sound", {
                    val f = file ?: return@CrmButton
                    progress = 0
                    run.run("Sound uploaded", onDone = { file = null; name = ""; reload() }) {
                        try {
                            api.upload("/sounds/upload?name=${enc(name.trim())}", f.size, { context.contentResolver.openInputStream(f.uri) ?: throw java.io.IOException("The file could not be read.") }, { p -> scope.launch { progress = p } })
                        } finally { progress = null }
                    }
                }, Modifier.fillMaxWidth(), variant = ButtonVariant.Primary, enabled = name.isNotBlank() && progress == null, loading = run.busy)
            }
        }
        if (uploads.isEmpty()) EmptyState(Icons.Outlined.LibraryMusic, "No uploaded sounds yet", "The built-in sounds are in use. Upload your own to use it for any alert.", t = Tone.Gold)
        uploads.forEach { u ->
            Hairline()
            val id = u.long("id") ?: 0
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(u.str("name"), style = CrmText.rowTitle, color = Crm.colors.ink)
                Muted((u.long("duration_ms")?.let { String.format(java.util.Locale.US, "%.1f s · ", it / 1000.0) } ?: "") + SettingsFormat.kb(u.long("size") ?: 0))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CrmButton("Play", { play(id) }, size = ButtonSize.Sm, icon = Icons.Outlined.PlayArrow)
                    if (manage) {
                        ChoiceField("Use for…", "", listOf("" to "Choose an alert") + types.map { it.str("key") to it.str("label") }, { if (it.isNotEmpty()) onUse(it, id) }, Modifier.weight(1f))
                        CrmButton("Delete", { deleting = u }, variant = ButtonVariant.Danger, size = ButtonSize.Sm, icon = Icons.Outlined.DeleteOutline)
                    }
                }
            }
        }
        if (manage && uploads.isNotEmpty()) Muted("\"Use for…\" fills in the choice above. Press Save sound settings to keep it.", Modifier.padding(16.dp))
    }
    deleting?.let { u ->
        val used = types.count { choices.str(it.str("key")) == "upload:${u.long("id")}" }
        ConfirmDialog("Delete \"${u.str("name")}\"?", if (used > 0) "$used alert${if (used > 1) "s use" else " uses"} it. They will go back to their default sound." else "This cannot be undone.",
            confirm = "Delete sound", danger = true, onDismiss = { deleting = null },
            onConfirm = { deleting = null; run.run("Sound deleted", onDone = { reload() }) { api.delete("/sounds/files/${u.long("id")}") } })
    }
}

/**
 * The person's own alert sounds (web MySounds): sound on/off, own volume or the company's, own sound per alert when the
 * admin allows it, Test all sounds, Use company default. Public so the Account screen can show it to everyone.
 */
@Composable
fun MySoundsCard(api: SettingsApi) {
    val load = rememberLoad(Unit) { api.get("/sounds") }
    val run = rememberRunner()
    val preview = rememberPreview(api)
    val scope = rememberCoroutineScope()
    val cfg = load.data ?: return
    val mine = cfg.obj("mine")
    val company = cfg.obj("company")
    val uploads = cfg.objects("uploads")
    val types = cfg.objects("types")
    val can = company.flag("staff_can_change")
    var on by remember(cfg) { mutableStateOf(mine.flag("enabled")) }
    var custom by remember(cfg) { mutableStateOf(mine.long("volume") != null) }
    var volume by remember(cfg) { mutableStateOf(mine.long("volume")?.toInt() ?: company.int("volume", 80)) }
    var choices by remember(cfg) { mutableStateOf(mine.obj("choices")) }
    var testing by remember { mutableStateOf<String?>(null) }
    fun shown(key: String, builtin: String) = choices.str(key).ifBlank { company.obj("choices").str(key) }.ifBlank { "builtin:$builtin" }
    val v = if (custom) volume else company.int("volume", 80)
    SectionCard("Alert sounds on this phone", icon = Icons.AutoMirrored.Outlined.VolumeUp, iconTone = Tone.Accent, tone = Tone.Accent,
        hint = "A short sound plays when a new alert arrives. The pop-up and the bell always show too.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SwitchRow("Play alert sounds", on, { on = it })
            val q = cfg.obj("quiet")
            if (q.flag("active")) Muted("No sounds during quiet hours (${SettingsFormat.hour(q.int("start"))} to ${SettingsFormat.hour(q.int("end"))}).")
            CheckRow("Use the company volume (${company.int("volume", 80)}%)", !custom, { useCompany -> custom = !useCompany; if (useCompany) volume = company.int("volume", 80) })
            if (custom) VolumeSlider("My volume", volume, { volume = it })
            if (!can) Muted("Your administrator has set the sound for each alert. You can still turn sound on or off and change the volume.")
            types.forEach { t ->
                val key = t.str("key")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (can) ChoiceField(t.str("label") + if (testing == key) " · Playing…" else "", choices.str(key),
                        soundChoices(uploads, "Company default: ${soundLabel(company.obj("choices").str(key).ifBlank { "builtin:${t.str("builtin")}" }, uploads)}"),
                        { choices = if (it.isEmpty()) choices.without(key) else choices.with(key, it) }, Modifier.weight(1f))
                    else Column(Modifier.weight(1f)) {
                        Text(t.str("label") + if (testing == key) " · Playing…" else "", style = CrmText.body, color = Crm.colors.ink)
                        Muted(soundLabel(company.obj("choices").str(key).ifBlank { "builtin:${t.str("builtin")}" }, uploads))
                    }
                    CrmButton("Play", { scope.launch { preview.play(shown(key, t.str("builtin")), v)?.let(run::toast) } }, size = ButtonSize.Sm, icon = Icons.Outlined.PlayArrow)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Save", {
                    val body = buildMap {
                        put("enabled", JsonPrimitive(on))
                        put("volume", if (custom) JsonPrimitive(volume) else kotlinx.serialization.json.JsonNull)
                        if (can) put("choices", choices)
                    }
                    run.run("Sound choices saved", onDone = { load.reload() }) { api.put("/sounds/mine", JsonObject(body)) }
                }, variant = ButtonVariant.Primary, loading = run.busy, haptic = true)
                CrmButton("Test all", {
                    scope.launch {
                        for (t in types) {
                            testing = t.str("key")
                            preview.play(shown(t.str("key"), t.str("builtin")), v)
                            delay(1600)
                        }
                        testing = null
                    }
                }, enabled = testing == null, icon = Icons.Outlined.PlayArrow)
            }
            if (can) CrmButton("Use company default", { run.run("Back to the company sounds", onDone = { load.reload() }) { api.post("/sounds/mine/reset") } }, variant = ButtonVariant.Ghost)
        }
    }
}
