@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.account

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.PasswordChange
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.ConfirmDialog
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmSwitch
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.Hairline
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.Ring
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path

// server/routes/account.ts, admin.ts (POST /auth/password), insights.ts (GET /account/logins), mcp/admin.ts (Claude connector)
interface AccountApi {
    @GET("account") suspend fun account(): AccountInfo
    @GET("account/logins") suspend fun logins(): Logins
    @POST("account/2fa/start") suspend fun start2fa(@Body body: Map<String, String> = emptyMap()): TwoFactorStart
    @POST("account/2fa/enable") suspend fun enable2fa(@Body body: CodeBody): RecoveryCodes
    @POST("account/2fa/disable") suspend fun disable2fa(@Body body: PasswordBody): Ok
    @PUT("account/alerts") suspend fun saveAlerts(@Body body: AlertChoices): Ok
    @POST("account/alerts/test") suspend fun testAlert(@Body body: Map<String, String> = emptyMap()): AlertTest
    @POST("auth/password") suspend fun changePassword(@Body body: PasswordChange): Ok
    @POST("google/disconnect") suspend fun googleDisconnect(@Body body: Map<String, String> = emptyMap()): Ok
    /** The Google sign-in address (server account.ts); its single-use state ties the answer to this person. */
    @GET("google/connect") suspend fun googleConnect(): GoogleConnect
    @GET("claude-connector") suspend fun claude(): ClaudeState
    @POST("claude-connector/grants/{id}/revoke") suspend fun revoke(@Path("id") id: Long, @Body body: Map<String, String> = emptyMap()): Ok
}

@Serializable data class GoogleConnect(val url: String = "")
@Serializable data class Ok(val ok: Boolean = false)
@Serializable data class CodeBody(val code: String)
@Serializable data class PasswordBody(val password: String)
@Serializable data class TwoFactorStart(val secret: String = "", val qr: String = "")
@Serializable data class RecoveryCodes(@SerialName("recovery_codes") val recoveryCodes: List<String> = emptyList())

/** Alert choices per kind; `spoken` is left out so the server keeps what was saved (Release E rule). */
@Serializable data class AlertChoices(val push: Map<String, Boolean> = emptyMap(), val whatsapp: Map<String, Boolean> = emptyMap())

@Serializable data class Quiet(val now: Boolean = false, val start: Int = 21, val end: Int = 8)

@Serializable
data class AccountInfo(
    @SerialName("two_factor") val twoFactor: Boolean = false,
    @SerialName("admin_rule_blocks") val adminRuleBlocks: Boolean = false,
    @SerialName("recovery_left") val recoveryLeft: Int = 0,
    @SerialName("google_available") val googleAvailable: Boolean = false,
    @SerialName("google_connected") val googleConnected: Boolean = false,
    @SerialName("google_email") val googleEmail: String? = null,
    @SerialName("alert_prefs") val alertPrefs: AlertChoices = AlertChoices(),
    @SerialName("has_phone") val hasPhone: Boolean = false,
    @SerialName("app_push_ready") val appPushReady: Boolean = false,
    @SerialName("app_devices") val appDevices: Int = 0,
    val quiet: Quiet = Quiet(),
)

@Serializable data class Login(@SerialName("created_at") val createdAt: String = "", val ip: String? = null)
@Serializable data class Logins(val logins: List<Login> = emptyList(), val sessions: Int = 0)

@Serializable data class PhoneSend(val devices: Int = 0, val sent: Int = 0, val error: String? = null)
@Serializable data class AlertTest(val phone: PhoneSend = PhoneSend(), @SerialName("firebase_ready") val firebaseReady: Boolean = false)

@Serializable
data class Grant(
    val id: Long = 0, @SerialName("client_name") val clientName: String? = null,
    @SerialName("connected_at") val connectedAt: String? = null, @SerialName("last_used_at") val lastUsedAt: String? = null,
)

@Serializable data class ClaudeState(val enabled: Boolean = false, val address: String = "", val allowed: Boolean = false, val mine: List<Grant> = emptyList())

/** Rules of the web My Account page. */
object AccountRules {
    val ALERT_KINDS = listOf("new_lead" to "New leads", "followup" to "Follow-up reminders", "overdue" to "Overdue follow-ups", "team" to "Team escalations")
    val CLAUDE_STEPS = listOf(
        "In Claude: Customize → Connectors → Add custom connector.",
        "Paste this address, then tap Connect.",
        "Sign in with your CRM account and tap Allow.",
    )

    /** Setup steps the header ring counts: two-factor, phone notifications, and Google when it is offered. */
    fun steps(a: AccountInfo): List<Pair<String, Boolean>> = buildList {
        add("Two-factor login" to a.twoFactor)
        add("Phone notifications" to (a.appPushReady && a.appDevices > 0))
        if (a.googleAvailable || a.googleConnected) add("Google account" to a.googleConnected)
    }

    /** A choice not saved yet counts as on (web `!== false`); team escalations never go to WhatsApp. */
    fun on(map: Map<String, Boolean>, key: String) = map[key] != false
    fun whatsappOn(map: Map<String, Boolean>, key: String) = key != "team" && map[key] != false

    fun testMessage(r: AlertTest): Pair<String, Boolean> = when {
        r.firebaseReady && r.phone.sent > 0 -> "Sent to ${r.phone.sent} of your devices. It should appear in a few seconds." to false
        r.firebaseReady && r.phone.devices > 0 -> "The phone alert failed. ${r.phone.error.orEmpty()}".trim() to true
        else -> "Test is in the bell, but notifications are not on for this phone. Use \"Connect this phone\" under Phone notifications." to true
    }

    fun hour(h: Int) = "${if (h % 12 == 0) 12 else h % 12}:00 ${if (h % 24 < 12) "AM" else "PM"}"

    /** A 6-digit code, as the server checks it. */
    fun validCode(code: String) = Regex("^\\d{6}$").matches(code)

    /** Change password: 10..128 characters, the same twice, different from the current one. */
    fun passwordProblem(current: String, next: String, confirm: String): String? = when {
        current.isEmpty() -> "Enter your current password."
        next.length < 10 -> "Use at least 10 characters."
        next.length > 128 -> "Use at most 128 characters."
        next != confirm -> "The two new passwords are not the same."
        next == current -> "Choose a different password."
        else -> null
    }

    /** "data:image/png;base64,...." → bytes, or null. */
    fun dataUrlBytes(url: String): ByteArray? = url.substringAfter("base64,", "").takeIf { it.isNotEmpty() }?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
}

data class AccountUi(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val info: AccountInfo? = null,
    val logins: Logins? = null,
    val claude: ClaudeState? = null,
    val alerts: AlertChoices = AlertChoices(),
    val setup: TwoFactorStart? = null,
    val recovery: List<String> = emptyList(),
    val busy: Boolean = false,
    val name: String = "",
    val role: String = "",
    val email: String = "",
)

class AccountViewModel(private val graph: AppGraph, session: Session) : ViewModel() {
    private val api: AccountApi = graph.manageService()
    private val _ui = MutableStateFlow(AccountUi(name = session.user.name, role = session.user.role, email = session.user.email))
    val ui: StateFlow<AccountUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init { load() }

    fun refresh() { _ui.update { it.copy(refreshing = true) }; load(quiet = true) }

    fun load(quiet: Boolean = false) {
        if (!quiet) _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            call { api.account() }
                .onSuccess { a -> _ui.update { it.copy(info = a, alerts = a.alertPrefs, loading = false, refreshing = false, error = null) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, refreshing = false, error = e.message) }
                }
            call { api.logins() }.onSuccess { l -> _ui.update { it.copy(logins = l) } }
            call { api.claude() }.onSuccess { c -> _ui.update { it.copy(claude = c) } }
        }
    }

    private fun <T> act(done: String?, block: suspend () -> T, after: suspend (T) -> Unit = {}) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { r -> done?.let { _messages.tryEmit(it) }; after(r) }
                .onFailure { e -> _messages.tryEmit(e.message ?: "Something went wrong. Please try again.") }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun start2fa() = act(null, { api.start2fa() }) { s -> _ui.update { it.copy(setup = s) } }
    fun enable2fa(code: String) = act(null, { api.enable2fa(CodeBody(code)) }) { r -> _ui.update { it.copy(recovery = r.recoveryCodes, setup = null) } }
    fun finish2fa() { _ui.update { it.copy(recovery = emptyList(), setup = null) }; load(quiet = true); viewModelScope.launch { graph.auth.refresh() } }
    fun cancel2fa() = _ui.update { it.copy(setup = null) }
    fun disable2fa(password: String, onDone: () -> Unit) = act("Two-factor login is off", { api.disable2fa(PasswordBody(password)) }) { onDone(); load(quiet = true); graph.auth.refresh() }

    fun setAlert(channel: String, key: String, on: Boolean) = _ui.update {
        it.copy(alerts = if (channel == "push") it.alerts.copy(push = it.alerts.push + (key to on)) else it.alerts.copy(whatsapp = it.alerts.whatsapp + (key to on)))
    }
    fun saveAlerts() = act("Alert choices saved", { api.saveAlerts(_ui.value.alerts) })
    fun testAlert() = act(null, { api.testAlert() }) { r -> _messages.tryEmit(AccountRules.testMessage(r).first) }

    /** Registers this phone for alerts (the app's own Firebase path), then reads the account again. */
    fun connectPhone() {
        graph.registerForPush()
        viewModelScope.launch { delay(4000); load(quiet = true) }
        _messages.tryEmit("Connecting this phone…")
    }

    /** A new session cookie comes back with the answer; the sign-in is read again so nothing else changes. */
    fun changePassword(current: String, next: String, onDone: () -> Unit) =
        act("Password changed", { api.changePassword(PasswordChange(current, next)) }) { onDone(); graph.auth.refresh() }

    fun googleDisconnect() = act("Google disconnected", { api.googleDisconnect() }) { load(quiet = true) }

    /**
     * Connect Google natively (web Account "Connect Google"): GET /google/connect gives Google's sign-in address,
     * which opens in the phone's browser (Google refuses sign-in inside an app's WebView). Google sends the answer to
     * the CRM's own callback, which finishes the connection by its single-use state, so no cookie leaves the app.
     * When the person comes back to the app, the status is read again ([checkGoogle]).
     */
    private var googlePending = false
    fun googleConnect(open: (String) -> Boolean) = act(null, { api.googleConnect() }) { r ->
        if (r.url.isNotBlank() && open(r.url)) { googlePending = true; _messages.tryEmit("Finish signing in to Google, then come back to the app.") }
        else _messages.tryEmit("No browser on this phone can open the Google sign-in.")
    }
    /** On returning to the app after the Google sign-in: read the account again and say so once it is connected. */
    fun checkGoogle() {
        if (!googlePending) return
        viewModelScope.launch {
            call { api.account() }.onSuccess { a ->
                _ui.update { it.copy(info = a) }
                if (a.googleConnected) { googlePending = false; _messages.tryEmit("Google is connected") }
            }
        }
    }
    fun revoke(g: Grant) = act("Disconnected", { api.revoke(g.id) }) { load(quiet = true) }
}

/** My Account (web /account): profile, two-factor login, alerts, password, sign-in history and my Claude connection. */
@Composable
fun AccountScreen(graph: AppGraph, session: Session, nav: ManageNav) {
    val vm: AccountViewModel = viewModel(key = "account-${session.user.id}") { AccountViewModel(graph, session) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    AccountContent(ui, nav, AccountActions(
        refresh = vm::refresh, retry = { vm.load() }, start2fa = vm::start2fa, enable2fa = vm::enable2fa, finish2fa = vm::finish2fa, cancel2fa = vm::cancel2fa,
        disable2fa = vm::disable2fa, setAlert = vm::setAlert, saveAlerts = vm::saveAlerts, testAlert = vm::testAlert, connectPhone = vm::connectPhone,
        changePassword = vm::changePassword, googleDisconnect = vm::googleDisconnect, revoke = vm::revoke,
        googleConnect = { open -> vm.googleConnect(open) },
    ))
    // Back from the Google sign-in in the browser: read the status again.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) vm.checkGoogle() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

data class AccountActions(
    val refresh: () -> Unit = {},
    val retry: () -> Unit = {},
    val start2fa: () -> Unit = {},
    val enable2fa: (String) -> Unit = {},
    val finish2fa: () -> Unit = {},
    val cancel2fa: () -> Unit = {},
    val disable2fa: (String, () -> Unit) -> Unit = { _, _ -> },
    val setAlert: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val saveAlerts: () -> Unit = {},
    val testAlert: () -> Unit = {},
    val connectPhone: () -> Unit = {},
    val changePassword: (String, String, () -> Unit) -> Unit = { _, _, _ -> },
    val googleDisconnect: () -> Unit = {},
    val revoke: (Grant) -> Unit = {},
    /** Gets Google's sign-in address and opens it with the given opener (true when a browser took it). */
    val googleConnect: ((String) -> Boolean) -> Unit = {},
)

@Composable
private fun Section(title: String, hint: String, icon: androidx.compose.ui.graphics.vector.ImageVector, t: Tone, status: (@Composable () -> Unit)? = null, content: @Composable () -> Unit = {}) {
    CrmCard(tone = t) {
        Row(verticalAlignment = Alignment.Top) {
            IconChip(icon, t = t)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = CrmText.cardTitle, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                    status?.invoke()
                }
                Text(hint, style = CrmText.hint, color = Crm.colors.muted)
                content()
            }
        }
    }
}

@Composable
fun AccountContent(ui: AccountUi, nav: ManageNav, act: AccountActions) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(said) { said?.let { snackbar.showSnackbar(it); said = null } }
    var disabling by remember { mutableStateOf(false) }
    var revoking by remember { mutableStateOf<Grant?>(null) }
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            CrmTopBar(androidx.compose.ui.res.stringResource(com.archstone.connect.R.string.manage_account), subtitle = listOf(ui.name, Roles.label(ui.role), ui.email).filter { it.isNotBlank() }.joinToString(" · "), onBack = nav.back)
            PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = act.refresh, modifier = Modifier.fillMaxSize()) {
                val a = ui.info
                when {
                    ui.loading && a == null -> SkeletonCards(4)
                    ui.error != null && a == null -> ErrorState(ui.error, act.retry)
                    a != null -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            val steps = AccountRules.steps(a)
                            val done = steps.count { it.second }
                            CrmCard(tone = if (done == steps.size) Tone.Ok else Tone.Brand) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Ring(done.toFloat() / steps.size, size = 64.dp, t = if (done == steps.size) Tone.Ok else Tone.Brand) {
                                        Text("$done/${steps.size}", style = CrmText.label, color = Crm.colors.ink)
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(if (done == steps.size) "Your account is fully set up" else "Finish setting up your account", style = CrmText.cardTitle, color = Crm.colors.ink)
                                        steps.forEach { (label, ok) ->
                                            Text((if (ok) "✓ " else "• ") + label, style = CrmText.hint, color = if (ok) Crm.colors.okInk else Crm.colors.muted)
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Section("Two-factor login", "A code from your phone keeps your account safe if your password leaks.", CrmIcons.ShieldCheck,
                                if (a.twoFactor) Tone.Ok else Tone.Warn, status = { Pill(if (a.twoFactor) "On" else "Off", if (a.twoFactor) Tone.Ok else Tone.Warn) }) {
                                when {
                                    ui.recovery.isNotEmpty() -> {
                                        Notice("Save these recovery codes somewhere private. Each works once if you lose your phone. They will not be shown again.")
                                        Column(Modifier.fillMaxWidth().clip(CrmShape.field).background(Crm.colors.surface2).padding(12.dp)) {
                                            ui.recovery.chunked(2).forEach { pair -> Row { pair.forEach { Text(it, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f)) } } }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            CrmButton("Copy", { said = if (copySecret(context, "Recovery codes", ui.recovery.joinToString("\n"))) "Copied" else "Could not copy." }, Modifier.weight(1f), icon = CrmIcons.Copy)
                                            CrmButton("I have saved them", act.finish2fa, Modifier.weight(1f), variant = ButtonVariant.Primary)
                                        }
                                    }
                                    ui.setup != null -> {
                                        Text("Scan this with Google Authenticator or a similar app, then enter the 6-digit code it shows.", style = CrmText.body, color = Crm.colors.body)
                                        val qr = remember(ui.setup.qr) { AccountRules.dataUrlBytes(ui.setup.qr)?.let { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull() } }
                                        if (qr != null) QrImage(qr)
                                        Text("Or enter this key: ${ui.setup.secret}", style = CrmText.hint, color = Crm.colors.muted)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            CrmTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.weight(1f), label = "6-digit code", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                                            IconAction(CrmIcons.Copy, "Copy the key", { said = if (copySecret(context, "Key", ui.setup.secret)) "Key copied" else "Could not copy." })
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            CrmButton("Cancel", act.cancel2fa, Modifier.weight(1f))
                                            CrmButton("Turn on", { act.enable2fa(code) }, Modifier.weight(1f), variant = ButtonVariant.Primary, enabled = AccountRules.validCode(code), loading = ui.busy)
                                        }
                                    }
                                    a.twoFactor -> Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("${a.recoveryLeft} recovery codes left", style = CrmText.hint, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                                        CrmButton("Turn off", { disabling = true }, size = ButtonSize.Sm)
                                    }
                                    else -> CrmButton("Set up", act.start2fa, variant = ButtonVariant.Primary, loading = ui.busy)
                                }
                            }
                        }
                        item {
                            Section("My alerts", "Choose how you hear about new leads and follow-ups. Your administrator sets quiet hours and reminder timing.", CrmIcons.BellRing, Tone.Accent) {
                                Row {
                                    Text("Alert", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.weight(1f))
                                    Text("Phone", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.width(64.dp))
                                    Text("WhatsApp", style = CrmText.label, color = Crm.colors.muted, modifier = Modifier.width(72.dp))
                                }
                                AccountRules.ALERT_KINDS.forEachIndexed { i, (key, label) ->
                                    if (i > 0) Hairline()
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(label, style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                        androidx.compose.foundation.layout.Box(Modifier.width(64.dp)) { CrmSwitch(AccountRules.on(ui.alerts.push, key), { act.setAlert("push", key, it) }, "$label on phone") }
                                        androidx.compose.foundation.layout.Box(Modifier.width(72.dp)) {
                                            CrmSwitch(AccountRules.whatsappOn(ui.alerts.whatsapp, key), { act.setAlert("whatsapp", key, it) }, "$label on WhatsApp", enabled = key != "team")
                                        }
                                    }
                                }
                                if (!a.hasPhone) Text("Ask your administrator to add your mobile number to get WhatsApp alerts.", style = CrmText.hint, color = Crm.colors.muted)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CrmButton("Save", act.saveAlerts, Modifier.weight(1f), variant = ButtonVariant.Primary, loading = ui.busy)
                                    CrmButton("Send test alert", act.testAlert, Modifier.weight(1f), enabled = !ui.busy)
                                }
                            }
                        }
                        item {
                            val on = a.appPushReady && a.appDevices > 0
                            Section("Phone notifications", "Get alerts for new leads and approvals, even when the app is closed. No customer details are shown on the lock screen.",
                                CrmIcons.Bell, Tone.Violet, status = { Pill(if (on) "On" else "Off", if (on) Tone.Ok else Tone.Slate) }) {
                                Text(
                                    when {
                                        !a.appPushReady -> "Your administrator has not finished setting up app notifications."
                                        on -> "This phone is registered. If a test alert does not appear, allow notifications for Archstone Connect in your phone settings and turn off battery saving for the app."
                                        else -> "This phone is not registered yet."
                                    },
                                    style = CrmText.hint, color = Crm.colors.body,
                                )
                                if (a.appPushReady && !on) CrmButton("Connect this phone", act.connectPhone)
                            }
                        }
                        if (a.quiet.now) item { Notice("Quiet hours are on until ${AccountRules.hour(a.quiet.end)}. Alerts until then stay in the bell and do not reach your phone. The test button still works.") }
                        item {
                            Section("Google account", "Adds your site visits to Calendar, and lets you save contacts and copy documents to Drive.", CrmIcons.CalendarDays, Tone.Accent,
                                status = { Pill(if (a.googleConnected) "Connected" else "Not connected", if (a.googleConnected) Tone.Ok else Tone.Slate) }) {
                                when {
                                    a.googleConnected -> Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(a.googleEmail.orEmpty(), style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                        CrmButton("Disconnect", act.googleDisconnect, size = ButtonSize.Sm, enabled = !ui.busy)
                                    }
                                    a.googleAvailable -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        CrmButton("Connect Google", { act.googleConnect { url -> openUri(context, url) } }, variant = ButtonVariant.Primary, icon = CrmIcons.CalendarDays, loading = ui.busy)
                                        Text("Google's sign-in opens in your browser. When it says done, come back here.", style = CrmText.hint, color = Crm.colors.muted)
                                    }
                                    else -> Text("Your administrator needs to add Google keys in Settings first.", style = CrmText.hint, color = Crm.colors.muted)
                                }
                            }
                        }
                        ui.claude?.takeIf { it.allowed || it.mine.isNotEmpty() }?.let { cl ->
                            item {
                                Section("Claude connection", "Ask Claude about your CRM work. It reads only what you can see and cannot change anything.", CrmIcons.Sparkles, Tone.Violet) {
                                    if (cl.enabled && cl.allowed) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(cl.address, style = CrmText.hint, color = Crm.colors.body, modifier = Modifier.weight(1f).clip(CrmShape.field).background(Crm.colors.surface2).padding(10.dp))
                                            IconAction(CrmIcons.Copy, "Copy address", { said = if (copyText(context, "Address", cl.address)) "Address copied" else "Could not copy." })
                                        }
                                        AccountRules.CLAUDE_STEPS.forEachIndexed { i, s -> Text("${i + 1}. $s", style = CrmText.body, color = Crm.colors.body) }
                                    }
                                    if (!cl.enabled) Text("An admin has not switched the Claude connector on yet.", style = CrmText.hint, color = Crm.colors.muted)
                                    if (cl.mine.isEmpty()) Text("Claude is not connected to your account.", style = CrmText.hint, color = Crm.colors.muted)
                                    cl.mine.forEach { g ->
                                        Hairline()
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(g.clientName?.takeIf { it.isNotBlank() } ?: "Claude", style = CrmText.rowTitle, color = Crm.colors.ink)
                                                Text("Connected ${Fmt.dateTime(g.connectedAt)} · " + (g.lastUsedAt?.let { "last used ${Fmt.dateTime(it)}" } ?: "not used yet"), style = CrmText.hint, color = Crm.colors.muted)
                                            }
                                            CrmButton("Disconnect", { revoking = g }, size = ButtonSize.Sm, variant = ButtonVariant.Danger, enabled = !ui.busy)
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            val problem = AccountRules.passwordProblem(current, next, confirm)
                            Section("Change password", "At least 10 characters.", CrmIcons.KeyRound, Tone.Gold) {
                                PasswordField(current, { current = it }, "Current password")
                                PasswordField(next, { next = it.take(128) }, "New password")
                                PasswordField(confirm, { confirm = it.take(128) }, "New password again")
                                if (next.isNotEmpty() && problem != null) Text(problem, style = CrmText.hint, color = Crm.colors.warnInk)
                                CrmButton("Change password", { act.changePassword(current, next) { current = ""; next = ""; confirm = "" } }, enabled = problem == null, loading = ui.busy)
                            }
                        }
                        item {
                            val l = ui.logins
                            Section("Sign-in history", "${l?.sessions ?: 0} active session${if (l?.sessions == 1) "" else "s"}. Report anything you do not recognise.", CrmIcons.History, Tone.Slate) {
                                l?.logins?.forEachIndexed { i, x ->
                                    if (i > 0) Hairline()
                                    Row(Modifier.padding(vertical = 4.dp)) {
                                        Text(Fmt.dateTime(x.createdAt), style = CrmText.body, color = Crm.colors.ink, modifier = Modifier.weight(1f))
                                        Text(x.ip.orEmpty(), style = CrmText.hint, color = Crm.colors.muted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (disabling) DisableSheet(ui.info?.adminRuleBlocks == true, ui.busy, onDismiss = { disabling = false }) { pw -> act.disable2fa(pw) { disabling = false } }
    revoking?.let { g ->
        ConfirmDialog("Disconnect Claude?", "Claude will stop reading CRM data at once. Connecting again needs a new sign-in.", "Disconnect",
            onConfirm = { revoking = null; act.revoke(g) }, onDismiss = { revoking = null }, danger = true)
    }
}

@Composable
private fun QrImage(qr: ImageBitmap) {
    Image(qr, "Two-factor QR code", Modifier.size(180.dp).clip(CrmShape.field).background(Color.White).padding(6.dp))
}

@Composable
private fun DisableSheet(adminBlocks: Boolean, busy: Boolean, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss = onDismiss, title = "Turn off two-factor login", icon = CrmIcons.ShieldOff, iconTone = Tone.Danger) {
        if (adminBlocks) Notice("Right now every admin must use two-factor login. If you turn it off, you will be asked to set it up again before you can work. To stop that, first turn off the rule in Settings, Data and security, Security.")
        PasswordField(password, { password = it }, "Confirm your password")
        SheetActions("Turn off", { onConfirm(password) }, secondary = "Cancel", onSecondary = onDismiss, enabled = password.isNotEmpty(), loading = busy)
    }
}
