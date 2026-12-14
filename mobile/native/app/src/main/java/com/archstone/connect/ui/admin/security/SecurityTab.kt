@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.archstone.connect.ui.admin.security

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.ChipRow
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SectionCard
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.design.SwitchRow
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.theme.Crm

class SecurityData(val twoFactor: AdminTwoFactor, val screen: ScreenProtection, val captures: List<CaptureRow>)

suspend fun loadSecurity(repo: SecurityRepo) = SecurityData(repo.adminTwoFactor(), repo.screen(), repo.captures().rows)

val LOGIN_KINDS = listOf(Option("open", "Opened the CRM"), Option("success", "Signed in"), Option("failed", "Failed"), Option("signout", "Signed out"))

/** Settings, Security (web SecuritySettings): admin 2FA rule, screenshot protection, screenshot attempts, login history. */
fun LazyListScope.securityItems(
    d: SecurityData, session: Session, repo: SecurityRepo, actions: Actions, reload: () -> Unit,
    logins: Loader<Logins>, person: String, onPerson: (String) -> Unit, kind: String, onKind: (String) -> Unit,
) {
    item("2fa") { TwoFactorCard(d.twoFactor, session, repo, actions, reload) }
    item("screen") { ScreenCard(d.screen, repo, actions, reload) }
    item("captures") { CapturesCard(d.captures) }
    item("logins-people") { LoginPeopleCard(logins, onPerson) }
    item("logins-filters") {
        val people = logins.data?.people.orEmpty()
        ChipRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            PickerChip("Person", people.map { Option(it.id.toString(), it.name) }, person, onPerson, "Everyone")
            PickerChip("Result", LOGIN_KINDS, kind, onKind, "All results")
        }
    }
    val rows = logins.data?.rows.orEmpty()
    item("logins-head") {
        Text(if (logins.data == null) "Loading sign-ins…" else if (rows.size >= 500) "Newest 500 shown" else "${rows.size} shown",
            style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
    when {
        logins.data == null && logins.error != null -> item("logins-error") { ErrorNote(logins.error!!, onRetry = logins::reload) }
        logins.data == null -> item("logins-loading") { SkeletonCards(3) }
        rows.isEmpty() -> item("logins-empty") { CrmCard { EmptyState(CrmIcons.LogIn, "No sign-ins match", "Try another person or result.") } }
        else -> items(rows.size, key = { "login-${rows[it].id}" }) { i -> LoginRowCard(rows[i]) }
    }
}

@Composable
private fun TwoFactorCard(d: AdminTwoFactor, session: Session, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val c = Crm.colors
    var want by remember(d) { mutableStateOf<Boolean?>(null) }
    var password by remember(d) { mutableStateOf("") }
    var code by remember(d) { mutableStateOf("") }
    var alsoMine by remember(d) { mutableStateOf(true) }
    val mine2fa = session.user.twoFactor
    val on = want ?: d.required
    val t = if (d.required) Tone.Ok else Tone.Warn
    SectionCard("Two-factor login for admins", icon = CrmIcons.ShieldCheck, iconTone = t, tone = t,
        hint = if (d.required) "On: every admin must use a code from their phone to sign in." else "Off: each admin chooses on their own Account page.") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Require two-factor login for admins", style = CrmText.rowTitle.copy(fontWeight = FontWeight.Medium), color = c.ink, modifier = Modifier.weight(1f))
                CrmSwitch(on, { next -> want = if (next == d.required) null else next }, "Require two-factor login for admins")
            }
            if (d.demo) Text("This is the demo copy, where the rule is never enforced. It applies on the live site.", style = CrmText.hint, color = c.muted)
            if (want != null) {
                val turningOff = want == false
                if (turningOff) Notice("Admin accounts will be protected by a password only. If an admin's password leaks, someone could take over the whole CRM. Turn this off only if you must.")
                else Text("Admins without two-factor login will be asked to set it up before they can work.", style = CrmText.hint, color = c.muted)
                PasswordField(password, { password = it }, "Your login password")
                if (mine2fa) CrmTextField(code, { v -> code = v.filter { it.isLetterOrDigit() || it == '-' }.take(20) }, label = "Code from your authenticator app",
                    leadingIcon = CrmIcons.KeyRound, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (turningOff && mine2fa) CheckRow("Also turn off two-factor login on my own account", alsoMine, { alsoMine = it },
                    line = "So I'm not asked for a code when I sign in.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrmButton(if (turningOff) "Yes, make it optional" else "Turn the rule back on", {
                        val also = !want!! && mine2fa && alsoMine
                        val msg = if (want == true) "Admins must use two-factor login again" else if (also) "Two-factor login is optional, and off for your account" else "Two-factor login is now optional for admins"
                        actions.run(msg, reload) { repo.setAdminTwoFactor(want!!, password, code, if (also) true else null) }
                    }, variant = if (turningOff) ButtonVariant.Danger else ButtonVariant.Primary, loading = actions.busy,
                        enabled = password.isNotEmpty() && (!mine2fa || code.isNotBlank()), modifier = Modifier.weight(1f))
                    CrmButton("Cancel", { want = null; password = ""; code = "" }, variant = ButtonVariant.Ghost)
                }
            }
            Text("Every change is recorded in the Audit log.", style = CrmText.hint, color = c.muted)
        }
    }
}

@Composable
private fun ScreenCard(s: ScreenProtection, repo: SecurityRepo, actions: Actions, reload: () -> Unit) {
    val t = if (s.block && s.watermark) Tone.Ok else Tone.Warn
    fun save(next: ScreenProtection, msg: String) = actions.run(msg, reload) { repo.setScreen(next) }
    SectionCard("Screenshot protection", icon = CrmIcons.ShieldCheck, iconTone = t, tone = t, hint = "Stops customer details leaving the CRM as screenshots.") {
        SwitchRow("Block screenshots in the Android apps", s.block, { save(s.copy(block = it), if (it) "Screenshots are blocked in the apps" else "Screenshots are allowed in the apps") },
            line = "The CRM app and the Call Sync app: screenshots and screen recordings come out black, and the app is hidden in the recent-apps view.", enabled = !actions.busy)
        Hairline(inset = 16.dp)
        SwitchRow("Watermark on the website", s.watermark, { save(s.copy(watermark = it), if (it) "Watermark is on" else "Watermark is off") },
            line = "A faint line with the person's name, phone and the time across every page. A browser cannot stop screenshots, but any leaked one shows who took it.", enabled = !actions.busy)
        Hairline(inset = 16.dp)
        SwitchRow("Alert admins about screenshot attempts", s.alerts, { save(s.copy(alerts = it), if (it) "Screenshot alerts are on" else "Screenshot alerts are off") },
            line = "The Android apps report who took a screenshot (Android 14 and newer) or started a screen recording (Android 15 and newer), on which phone and screen. Every admin gets a notification. Older phones and browsers cannot report this.",
            enabled = !actions.busy)
        Text("Nothing can stop someone photographing a screen with another phone. Every change here is recorded in the Audit log.",
            style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.padding(16.dp))
    }
}

@Composable
private fun CapturesCard(rows: List<CaptureRow>) {
    val c = Crm.colors
    SectionCard("Screenshot attempts", icon = CrmIcons.Camera, count = rows.size.takeIf { it > 0 },
        hint = "Reported by the Android apps on Android 14 and newer (screenshots) and Android 15 and newer (screen recordings).") {
        if (rows.isEmpty()) EmptyState(CrmIcons.Camera, "No screenshot attempts reported", "Reports from the Android apps appear here.", t = Tone.Ok)
        rows.forEachIndexed { i, r ->
            if (i > 0) Hairline(inset = 16.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                IconChip(if (r.kind == "screenshot") CrmIcons.Camera else CrmIcons.Film, t = Tone.Danger, size = ChipSize.Sm)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(r.name.ifBlank { "Unknown" }, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f))
                        Text(SecurityLogic.dateTime(r.at), style = CrmText.caption, color = c.muted)
                    }
                    Text(if (r.kind == "screenshot") "Screenshot" else "Screen recording", style = CrmText.label, color = c.dangerInk)
                    Text(listOf(r.where, r.device.ifBlank { "—" }, r.screen.ifBlank { "—" }).filter { it.isNotBlank() }.joinToString(" · "),
                        style = CrmText.hint, color = c.muted)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun LoginPeopleCard(logins: Loader<Logins>, onPerson: (String) -> Unit) {
    val c = Crm.colors
    var all by remember { mutableStateOf(false) }
    val people = logins.data?.people.orEmpty()
    SectionCard("Login history", icon = CrmIcons.History,
        hint = "Every sign-in to the CRM, the Android app and the Call Sync app. Passwords are never stored or shown. Tap a person to see only their sign-ins.") {
        if (logins.data == null) SkeletonCards(2, Modifier.padding(16.dp))
        val shown = if (all) people else people.take(8)
        shown.forEachIndexed { i, p ->
            if (i > 0) Hairline(inset = 16.dp)
            Row(Modifier.fillMaxWidth().clickable { onPerson(p.id.toString()) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name + if (p.status != "active") " (inactive)" else "", style = CrmText.rowTitle, color = if (p.status == "active") c.ink else c.muted)
                    Text("Last active ${p.lastActive?.let { SecurityLogic.dateTime(it) } ?: "never"} · last sign-in ${p.lastLogin?.let { SecurityLogic.dateTime(it) } ?: "never"}",
                        style = CrmText.hint, color = c.muted)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${p.logins30d} sign-ins", style = CrmText.caption, color = c.body)
                    if (p.failed30d > 0) Text("${p.failed30d} failed" + if (p.failed30d >= 5) " — check this" else "", style = CrmText.caption.copy(fontWeight = if (p.failed30d >= 5) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (p.failed30d >= 5) c.dangerInk else c.muted)
                }
            }
        }
        if (people.size > 8) CrmButton(if (all) "Show fewer" else "Show all ${people.size} people", { all = !all }, variant = ButtonVariant.Ghost, size = ButtonSize.Sm,
            modifier = Modifier.padding(start = 8.dp))
        Text("Counts are for the last 30 days.", style = CrmText.caption, color = c.muted, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp, top = 4.dp))
    }
}

@Composable
private fun LoginRowCard(r: LoginRow) {
    val c = Crm.colors
    val (icon, t) = when (r.kind) {
        "success" -> CrmIcons.LogIn to Tone.Ok
        "open" -> CrmIcons.MonitorSmartphone to Tone.Brand
        "failed" -> CrmIcons.KeyRound to Tone.Danger
        else -> CrmIcons.LogOut to Tone.Slate
    }
    CrmCard(padding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
        Row {
            IconChip(icon, t = t, size = ChipSize.Sm)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.who, style = CrmText.rowTitle, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1)
                    Text(SecurityLogic.dateTime(r.at), style = CrmText.caption, color = c.muted)
                }
                Pill(r.result, t)
                Spacer(Modifier.height(2.dp))
                Text(listOf(r.where, r.device.ifBlank { "—" }, r.ip.ifBlank { "—" }).joinToString(" · "), style = CrmText.hint, color = c.muted)
            }
        }
    }
}

@Composable
internal fun AdminOnlyCard(text: String) {
    CrmCard { Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(CrmIcons.Lock, null, Modifier.size(20.dp), tint = Crm.colors.muted)
        Spacer(Modifier.width(10.dp))
        Text(text, style = CrmText.body, color = Crm.colors.muted)
    } }
}
