package com.archstone.connect.ui.admin.settings

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.CrmTime
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CenteredLoading
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.ProgressBar
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder

/** A file picked with the system picker: its name and size, read from the content provider. */
internal data class PickedFile(val uri: Uri, val name: String, val size: Long)

internal fun pickedFile(context: Context, uri: Uri): PickedFile {
    var name = uri.lastPathSegment.orEmpty()
    var size = -1L
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
    }
    return PickedFile(uri, name, size)
}

internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/** Settings, Mobile app (admin only): the Android app file, the download page with its QR code, and the iPhone link. */
@Composable
internal fun MobileAppTab(api: SettingsApi, onBack: () -> Unit) {
    val context = LocalContext.current
    val load = rememberLoad(Unit) { api.get("/mobile-app") }
    val qr = rememberLoad(Unit) { QrSvg.parse(api.bytes("/app/qr.svg", public = true).decodeToString()) }
    val run = rememberRunner()
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<PickedFile?>(null) }
    var percent by remember { mutableStateOf<Int?>(null) }
    var ios by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) file = pickedFile(context, uri) }

    SettingsPage("Mobile app", onBack, subtitle = "Android and iPhone apps for staff") {
        val data = load.data
        when {
            data == null && load.loading -> CenteredLoading()
            data == null -> ErrorState(load.error ?: "Could not load the app settings.", load.reload)
            else -> {
                val apk = data["apk"] as? JsonObject
                val max = data.long("max_size") ?: Long.MAX_VALUE
                val page = data.str("download_page").ifBlank { api.absolute("/app") }
                SectionCard("Android app", icon = Icons.Outlined.PhoneAndroid, iconTone = Tone.Ok, tone = Tone.Ok,
                    hint = "Staff download it from the link below or by scanning the QR code. Uploading a new version replaces the old one; no redeploy is needed.") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (apk != null) {
                            Column(Modifier.fillMaxWidth().clip(CrmShape.card).background(Crm.colors.surface2).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Version ${apk.str("version")} · ${SettingsFormat.mb(apk.long("size") ?: 0)}", style = CrmText.rowTitle, color = Crm.colors.ink)
                                Muted("Uploaded ${CrmTime.friendly(apk.str("uploaded_at"))} by ${apk.str("uploaded_by")}${apk.str("notes").takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""}")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CrmButton("Download", { download(context, api.absolute("/app/download"), "Archstone-Connect-${apk.str("version")}.apk"); run.toast("Downloading. See your notifications.") }, size = ButtonSize.Sm, icon = Icons.Outlined.Download)
                                    CrmButton("Remove", { removing = true }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = Icons.Outlined.DeleteOutline)
                                }
                            }
                        } else Notice("No Android app uploaded yet. The download page says it is coming soon, and the sign-in page shows no button.")
                        CrmTextField(version, { version = it.take(20) }, label = "Version", placeholder = "e.g. 1.2.0", supporting = "Required. Letters, numbers and dots.")
                        CrmTextField(notes, { notes = it.take(300) }, label = "What's new (optional)", placeholder = "e.g. Faster calling screen", singleLine = false, minLines = 2)
                        CrmButton(file?.let { "${it.name} · ${if (it.size >= 0) SettingsFormat.mb(it.size) else "size unknown"}" } ?: "Choose the .apk file", { picker.launch("application/vnd.android.package-archive") }, icon = Icons.Outlined.UploadFile)
                        val problem = file?.let {
                            when {
                                !it.name.lowercase().endsWith(".apk") -> "Choose the .apk file."
                                it.size > max -> "The file is ${SettingsFormat.mb(it.size)}. The limit is ${SettingsFormat.mb(max)}."
                                else -> null
                            }
                        }
                        if (problem != null) Text(problem, style = CrmText.label, color = Crm.colors.dangerInk)
                        percent?.let { p ->
                            Column(Modifier.semantics { contentDescription = "Upload progress $p percent" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ProgressBar(p / 100f)
                                Muted(if (p < 100) "Uploading… $p%" else "Checking the file…")
                            }
                        }
                        CrmButton(
                            if (apk != null) "Upload new version" else "Upload app",
                            {
                                val f = file ?: return@CrmButton
                                percent = 0
                                run.run("App uploaded", onDone = { file = null; version = ""; notes = ""; load.reload() }) {
                                    try {
                                        api.upload("/mobile-app/apk?version=${enc(version.trim())}&notes=${enc(notes.trim())}", f.size,
                                            { context.contentResolver.openInputStream(f.uri) ?: throw java.io.IOException("The file could not be read.") },
                                            { p -> scope.launch { percent = p } })
                                    } finally { percent = null }
                                }
                            },
                            Modifier.fillMaxWidth(), variant = ButtonVariant.Primary, enabled = file != null && problem == null && version.isNotBlank(), loading = run.busy, haptic = true,
                        )
                    }
                }

                SectionCard("Download page", icon = Icons.Outlined.CloudQueue, iconTone = Tone.Accent, tone = Tone.Accent, hint = "Share this link on WhatsApp, or show the QR code at the office.") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        qr.data?.let { m -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrImage(m) } }
                            ?: if (qr.loading) Muted("Loading the QR code…") else Muted("The QR code could not be loaded. The link works the same.")
                        Text(page, style = CrmText.body, color = Crm.colors.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CrmButton("Copy link", {
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Download page", page))
                                run.toast("Link copied")
                            }, size = ButtonSize.Sm, icon = Icons.Outlined.ContentCopy)
                            CrmButton("Share", {
                                runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, page), "Share the app link")) }
                            }, size = ButtonSize.Sm, icon = Icons.Outlined.Share)
                            CrmButton("Open page", { open(context, page) }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = Icons.Outlined.OpenInNew)
                        }
                    }
                }

                SectionCard("iPhone app", icon = Icons.Outlined.PhoneIphone, iconTone = Tone.Violet, tone = Tone.Violet,
                    hint = "When the iPhone app is ready on TestFlight or the App Store, paste its link here. Until then, iPhone users are shown how to add the CRM to their home screen.") {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val savedIos = data.obj("links").str("ios_url")
                        val value = ios ?: savedIos
                        CrmTextField(value, { ios = it }, label = "iPhone app link", placeholder = "https://testflight.apple.com/join/…")
                        CrmButton("Save", {
                            run.run("Saved", onDone = { ios = null; load.reload() }) { api.put("/mobile-app/links", JsonObject(mapOf("ios_url" to JsonPrimitive(value.trim())))) }
                        }, enabled = value.trim() != savedIos, loading = run.busy)
                    }
                }
            }
        }
    }
    if (removing) ConfirmDialog(
        "Remove the Android app?", "Staff will no longer be able to download it. Phones that already have it keep working.",
        confirm = "Remove", danger = true, onDismiss = { removing = false },
        onConfirm = { run.run("App removed", onDone = { removing = false; load.reload() }) { api.delete("/mobile-app/apk") } },
    )
}

/** The download page QR code, drawn from the server's own QR (so it always matches the link). */
@Composable
internal fun QrImage(m: QrSvg.Matrix) {
    Box(Modifier.size(168.dp).clip(CrmShape.card).background(Color.White).border(1.dp, Crm.colors.line, CrmShape.card).padding(8.dp)
        .semantics { contentDescription = "QR code for the download page" }) {
        Canvas(Modifier.size(152.dp)) {
            val cell = size.width / m.size
            for (y in 0 until m.size) for (x in 0 until m.size) if (m[x, y]) drawRect(Color(0xFF1B1F27), Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

internal fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Downloads through the system DownloadManager (contract C.4), with its own notification. */
internal fun download(context: Context, url: String, fileName: String) {
    runCatching {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.enqueue(
            DownloadManager.Request(Uri.parse(url)).setTitle(fileName)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName),
        )
    }.onFailure { open(context, url) }
}
