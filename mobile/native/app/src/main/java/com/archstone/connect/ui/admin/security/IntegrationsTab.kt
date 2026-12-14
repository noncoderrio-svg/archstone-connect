@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.InfoNote
import com.archstone.connect.ui.design.LocalClock
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SegmentOption
import com.archstone.connect.ui.design.Segmented
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch

/** Everything the Integrations tab loads, together, so one pull refreshes it all. */
class IntegrationsData(val settings: SettingsPayload, val ai: AiProvider?, val claude: ClaudeState?)

suspend fun loadIntegrations(repo: SecurityRepo): IntegrationsData {
    val s = repo.settings()
    val ai = runCatching { repo.aiProvider() }.getOrNull()
    val claude = runCatching { repo.claude() }.getOrNull()
    return IntegrationsData(s, ai, claude)
}

/** Settings, Integrations (web Settings.tsx Integrations + ClaudeConnectorCard + FirebaseCard + BackupCard). */
fun LazyListScope.integrationsItems(d: IntegrationsData, repo: SecurityRepo, session: Session, actions: Actions, reload: () -> Unit) {
    val canEdit = d.settings.integrations.any { it.fields != null }
    d.ai?.let { ai -> item("ai") { AiCard(ai, canEdit, repo, actions, reload) } }
    item("connections") { ConnectionsCard(d.settings.integrations, canEdit, repo, actions, reload) }
    d.claude?.takeIf { it.canManage }?.let { cl -> item("claude") { ClaudeCard(cl, repo, actions, reload) } }
    item("firebase") { FirebaseCard(d.settings.firebase, repo, actions, reload) }
    if (d.settings.isAdmin) item("backup") { BackupCard(d.settings.backupDownloadLast, repo, actions, reload) }
    item("footer") {
        val s = d.settings
        val text = (if (s.backupLast.isNotBlank()) "Last automatic backup: ${s.backupLast}." else "The first automatic backup runs shortly after start-up.") +
            (s.waQuality?.event?.let { " WhatsApp quality update: $it." } ?: "")
        Text(text, style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun AiCard(ai: AiProvider, canEdit: Boolean, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val c = Crm.colors
    SectionCard("Which AI to use", icon = CrmIcons.Sparkles, iconTone = Tone.Violet, tone = Tone.Violet,
        hint = "For the AI assistant, lead summaries, WhatsApp drafts, the morning brief, the AI marketing team and call summaries.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (canEdit) {
                Segmented(listOf(SegmentOption("auto", "Automatic"), SegmentOption("claude", "Claude"), SegmentOption("gemini", "Gemini")), ai.choice, { v ->
                    if (v != ai.choice) actions.run("AI choice saved", reload) { repo.setAiProvider(v) }
                })
            } else Text(SecurityLogic.aiWord(ai.choice), style = CrmText.rowTitle, color = c.ink)
            val now = when {
                actions.busy -> "Saving…"
                ai.using != null -> "Now using ${SecurityLogic.aiWord(ai.using)}."
                else -> "No AI key is set yet, so AI is off."
            }
            Text(now + if (ai.choice == "auto") " Automatic uses Claude when its key is set, otherwise Gemini." else "", style = CrmText.hint, color = c.muted)
            val missing = (ai.choice == "claude" && !ai.claude) || (ai.choice == "gemini" && !ai.gemini)
            if (missing) Notice("${SecurityLogic.aiWord(ai.choice)} has no key yet, so the CRM uses ${SecurityLogic.aiWord(ai.using)} for now. Add the key below.")
            Text("Turning call recordings into text always needs Gemini, because Claude cannot listen to audio.", style = CrmText.hint, color = c.muted)
        }
    }
}

@Composable
private fun ConnectionsCard(items: List<Integration>, canEdit: Boolean, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    var editing by remember { mutableStateOf<Integration?>(null) }
    val c = Crm.colors
    SectionCard("Connections", icon = CrmIcons.Workflow, count = items.count { it.connected },
        hint = if (canEdit) "Add or change each connection here. No restart is needed." else "Only an administrator can change these.") {
        items.forEachIndexed { i, it ->
            if (i > 0) Hairline(inset = 16.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (it.connected) CrmIcons.CircleCheck else CrmIcons.Circle, null, Modifier.size(22.dp), tint = if (it.connected) c.ok else c.muted)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(it.name, style = CrmText.rowTitle, color = c.ink)
                    if (!it.detail.isNullOrBlank()) Text(it.detail, style = CrmText.hint, color = c.muted, maxLines = 2)
                    Spacer(Modifier.height(4.dp))
                    Pill(if (it.connected) "Connected" else "Not connected", if (it.connected) Tone.Ok else Tone.Slate, dot = true)
                }
                if (it.fields != null) {
                    Spacer(Modifier.width(8.dp))
                    CrmButton(if (it.connected) "Edit" else "Set up", { editing = it }, size = ButtonSize.Sm, variant = if (it.connected) ButtonVariant.Secondary else ButtonVariant.Soft)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
    editing?.let { item -> ConnectionSheet(item, repo, actions, onClose = { editing = null }, onSaved = { editing = null; reload() }) }
}

/** The edit form for one connection. Secrets are never shown back: blank keeps the saved one. */
@Composable
private fun ConnectionSheet(item: Integration, repo: SecurityRepo, actions: Actions, onClose: () -> Unit, onSaved: () -> Unit) {
    val fields = item.fields.orEmpty()
    val values = remember { mutableStateMapOf<String, String>().apply { fields.filter { !it.secret }.forEach { put(it.key, it.value ?: "") } } }
    val clear = remember { mutableStateListOf<String>() }
    val generated = remember { mutableStateListOf<String>() }
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    CrmBottomSheet(onDismiss = onClose, title = item.name, subtitle = if (item.connected) "Connected" else "Not connected", icon = CrmIcons.Workflow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!item.address.isNullOrBlank()) {
                Text(item.addressLabel ?: "Address", style = CrmText.label, color = Crm.colors.ink)
                CopyAddress(item.address, "Copied") { scope.launch { snackbar.showSnackbar(it) } }
            }
            fields.forEach { f ->
                val removing = f.key in clear
                val isGen = f.key in generated
                val hint = when {
                    isGen -> "Copy this now. It is hidden once saved."
                    f.onServer -> "Set on the server. Typing here replaces it." + (f.hint?.let { " $it" } ?: "")
                    else -> f.hint
                }
                CrmTextField(
                    value = values[f.key] ?: "",
                    onValueChange = { v -> values[f.key] = v; generated.remove(f.key) },
                    label = f.label,
                    placeholder = if (f.secret) (if (removing) "Removed when you save" else if (f.isSet) "Saved. Leave blank to keep it." else null) else f.placeholder,
                    supporting = hint,
                    enabled = !removing,
                    visualTransformation = if (f.secret && !isGen) PasswordVisualTransformation() else VisualTransformation.None,
                )
                if (f.secret && (f.generate || f.removable)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (f.generate && !removing) CrmButton("Generate a key", { values[f.key] = SecurityLogic.randomKey(); if (f.key !in generated) generated.add(f.key) },
                            variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = CrmIcons.KeyRound)
                        if (f.removable) CrmButton(if (removing) "Keep it" else "Remove", {
                            if (removing) clear.remove(f.key) else clear.add(f.key)
                            values[f.key] = ""
                        }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm, icon = if (removing) CrmIcons.Undo2 else CrmIcons.Trash2)
                    }
                }
            }
            Text("Keys are encrypted when saved and are not shown again. Changes work straight away.", style = CrmText.hint, color = Crm.colors.muted)
        }
        SheetActions("Save", {
            // Secrets left blank are not sent (blank keeps them); ordinary fields are always sent.
            val send = values.filter { (k, v) -> val f = fields.first { it.key == k }; !f.secret || v.isNotBlank() }
            actions.run("Connection saved", onSaved) { repo.saveConnection(item.key, send, clear.toList()) }
        }, secondary = "Cancel", onSecondary = onClose, loading = actions.busy)
    }
}

@Composable
private fun ClaudeCard(s: ClaudeState, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val c = Crm.colors
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var revoking by remember { mutableStateOf<ClaudeConnection?>(null) }
    SectionCard("Claude (MCP connector)", icon = CrmIcons.Sparkles, iconTone = Tone.Violet, tone = Tone.Violet,
        hint = "Lets people ask Claude about CRM results, read-only, as themselves.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Pill(if (s.enabled) "On" else "Off", if (s.enabled) Tone.Ok else Tone.Slate, dot = true)
                    Spacer(Modifier.height(4.dp))
                    Text(if (s.enabled) "People with the permission \"Use Archstone in Claude\" can connect." else "Off: Claude cannot sign in or read anything.",
                        style = CrmText.hint, color = c.muted)
                }
                CrmSwitch(s.enabled, { v -> actions.run(if (v) "Claude connector switched on" else "Claude connector switched off", reload) { repo.setClaude(v) } },
                    "Claude connector", enabled = !actions.busy)
            }
            Text("Address to paste in Claude", style = CrmText.label, color = c.ink)
            CopyAddress(s.address) { scope.launch { snackbar.showSnackbar(it) } }
            listOf(
                "In Claude: Customize → Connectors → Add custom connector.",
                "Paste this address, then tap Connect.",
                "Sign in with your CRM account and tap Allow.",
            ).forEachIndexed { i, t -> Text("${i + 1}. $t", style = CrmText.body, color = c.body) }
            Notice("Turn on your Meta Ads connector in Claude too, so it can compare ad figures with CRM results.")
            Text("Claude sees only what each person can see in the CRM, never phone numbers or emails, and cannot change anything. Give the permission on the Permissions page.",
                style = CrmText.hint, color = c.muted)
            Text("Connected people", style = CrmText.label, color = c.ink)
            val list = s.connections.orEmpty()
            if (list.isEmpty()) Text("Nobody has connected Claude yet.", style = CrmText.hint, color = c.muted)
            list.forEach { g ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(g.userName, style = CrmText.rowTitle, color = c.ink)
                        Text("Connected ${SecurityLogic.dateTime(g.connectedAt)} · " + (g.lastUsedAt?.let { "last used ${SecurityLogic.dateTime(it)}" } ?: "not used yet"),
                            style = CrmText.hint, color = c.muted)
                    }
                    CrmButton("Revoke", { revoking = g }, variant = ButtonVariant.Danger, size = ButtonSize.Sm)
                }
            }
        }
    }
    revoking?.let { g ->
        ConfirmDialog("Disconnect Claude for ${g.userName}?", "Claude will stop reading CRM data at once. Connecting again needs a new sign-in.", "Disconnect",
            onConfirm = { revoking = null; actions.run("Disconnected", reload) { repo.revokeClaude(g.id) } }, onDismiss = { revoking = null }, danger = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FirebaseCard(f: FirebaseInfo, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val c = Crm.colors
    val context = LocalContext.current
    var pickingApp by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Boolean?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val app = pickingApp
        actions.run(if (app) "Android app settings saved" else "Firebase server key saved", reload) {
            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("unreadable")
            // Only a JSON file is sent; the server checks what is inside.
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) }.getOrElse {
                throw com.archstone.connect.data.ApiError(400, if (app) "That is not a google-services.json file." else "That is not a Firebase service account file.")
            }
            repo.uploadFirebase(app, text)
        }
    }
    SectionCard("Android app notifications", icon = CrmIcons.Bell, iconTone = Tone.Teal, tone = Tone.Teal,
        hint = "Both files come from the same Firebase project. You can replace them here at any time, with no app update.") {
        FirebaseRow(
            "1. Server key (service account)",
            if (f.connected) "Connected to project ${f.project}. Stored encrypted." else "Firebase → Project settings → Service accounts → Generate new private key.",
            f.connected, if (f.connected) "Replace key" else "Upload key", actions.busy,
            onUpload = { pickingApp = false; pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            onRemove = { removing = false },
        )
        Hairline(inset = 16.dp)
        FirebaseRow(
            "2. App settings (google-services.json)",
            if (f.appConnected) "Connected to project ${f.appProject}. Phones pick this up the next time the app opens."
            else "Firebase → Project settings → Your apps → Android app com.archstone.connect → download google-services.json.",
            f.appConnected, if (f.appConnected) "Replace file" else "Upload file", actions.busy,
            onUpload = { pickingApp = true; pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            onRemove = { removing = true },
        )
        if (f.mismatch) Notice("These two files are from different Firebase projects (${f.project} and ${f.appProject}). Notifications will fail until both come from the same project.",
            Modifier.padding(16.dp))
        if (f.connected) {
            Hairline(inset = 16.dp)
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Send test to my phone", { actions.run("Test sent to your devices") { repo.testPush() } }, icon = CrmIcons.Send,
                    loading = actions.busy, modifier = Modifier.fillMaxWidth())
                if (f.quiet.now) Notice("Quiet hours are on now, so alerts stay in the bell and do not reach phones. Change this in the Alerts tab.")
                Text("Who gets notifications", style = CrmText.label, color = c.ink)
                f.phones.forEach { p ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, style = CrmText.body, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                            if (p.phones > 0) Pill("${p.phones} Android ${if (p.phones == 1) "app" else "apps"}", Tone.Ok)
                            if (p.webApps > 0) Pill("${p.webApps} installed ${if (p.webApps == 1) "app / browser" else "apps / browsers"}", Tone.Ok)
                            if (p.phones == 0 && p.webApps == 0) Pill("Not set up", Tone.Slate)
                        }
                    }
                }
                Text("Installed app (from the website) or browser: each person opens My Account → Phone notifications → Turn on for this device and allows notifications. " +
                    "Android APK: registers when they sign in to it. A device counts for the last person who turned it on.", style = CrmText.hint, color = c.muted)
                f.last?.let { l ->
                    Text("Last alert sent ${SecurityLogic.dateTime(l.at)}: ${l.sent} delivered to Firebase, ${l.failed} failed." + (l.error?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""),
                        style = CrmText.hint, color = if (l.failed > 0) c.dangerInk else c.muted)
                }
            }
        }
    }
    removing?.let { app ->
        ConfirmDialog(if (app) "Remove the app settings?" else "Remove the server key?",
            if (app) "Phones stop getting the Firebase settings from the CRM. Notifications stop until a new google-services.json is uploaded."
            else "The CRM can no longer send notifications to phones until a new service account key is uploaded.",
            "Remove", danger = true, onDismiss = { removing = null },
            onConfirm = { removing = null; actions.run(if (app) "Android app settings removed" else "Firebase server key removed", reload) { repo.removeFirebase(app) } })
    }
}

@Composable
private fun FirebaseRow(title: String, line: String, connected: Boolean, upload: String, busy: Boolean, onUpload: () -> Unit, onRemove: () -> Unit) {
    val c = Crm.colors
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (connected) CrmIcons.CircleCheck else CrmIcons.Circle, null, Modifier.size(20.dp), tint = if (connected) c.ok else c.muted)
            Spacer(Modifier.width(8.dp))
            Text(title, style = CrmText.rowTitle, color = c.ink)
        }
        Text(line, style = CrmText.hint, color = c.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CrmButton(upload, onUpload, size = ButtonSize.Sm, icon = CrmIcons.Upload, enabled = !busy)
            if (connected) CrmButton("Remove", onRemove, size = ButtonSize.Sm, variant = ButtonVariant.Ghost, icon = CrmIcons.Trash2, enabled = !busy)
        }
    }
}

@Composable
private fun BackupCard(last: String, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val c = Crm.colors
    val context = LocalContext.current
    val clock = LocalClock.current
    var password by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val problem = SecurityLogic.backupProblem(password, passphrase, repeat)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        actions.run("Backup saved. Keep the file away from this phone, for example on a drive.", after = {
            password = ""; passphrase = ""; repeat = ""; reload()
        }, onError = {
            // A failed download leaves an empty file behind: take it away again.
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        }) {
            val out = context.contentResolver.openOutputStream(uri, "w") ?: error("The file could not be written.")
            out.use { repo.downloadBackup(password, passphrase, it) }
        }
    }
    SectionCard("Offsite backup", icon = CrmIcons.ShieldCheck, iconTone = Tone.Ok, tone = Tone.Ok,
        hint = if (last.isNotBlank()) "Last downloaded ${SecurityLogic.dateTime(last)}." else "You have not downloaded a backup yet.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Downloads one encrypted file with your database, uploads and encryption key. Keep it away from this system, for example on a drive or in your own cloud storage. " +
                "You choose where the phone saves it.", style = CrmText.hint, color = c.muted)
            Notice("Write your passphrase down somewhere safe. It is never stored, so without it this backup cannot be opened by anyone.")
            PasswordField(password, { password = it }, "Your login password")
            PasswordField(passphrase, { passphrase = it }, "Backup passphrase (12 or more characters)")
            PasswordField(repeat, { repeat = it }, "Repeat passphrase")
            if (problem != null) InfoNote(problem, CrmIcons.Info)
            CrmButton("Download encrypted backup", { save.launch(SecurityLogic.backupFileName(clock.instant())) }, variant = ButtonVariant.Primary,
                icon = CrmIcons.Download, enabled = problem == null, loading = actions.busy, haptic = true, modifier = Modifier.fillMaxWidth())
        }
    }
}
