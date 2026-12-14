@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.archstone.connect.ui.account

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.Domain.Tone
import com.archstone.connect.data.Session
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.BrandWordmark
import com.archstone.connect.ui.design.ButtonSize
import com.archstone.connect.ui.design.ButtonVariant
import com.archstone.connect.ui.design.CrmBottomSheet
import com.archstone.connect.ui.design.CrmButton
import com.archstone.connect.ui.design.CrmCard
import com.archstone.connect.ui.design.CrmIcons
import com.archstone.connect.ui.design.CrmShape
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.CrmTopBar
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.ErrorState
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.IconAction
import com.archstone.connect.ui.design.IconChip
import com.archstone.connect.ui.design.ChipSize
import com.archstone.connect.ui.design.LocalSnackbar
import com.archstone.connect.ui.design.Notice
import com.archstone.connect.ui.design.PageBackground
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Pill
import com.archstone.connect.ui.design.SheetActions
import com.archstone.connect.ui.design.SkeletonCards
import com.archstone.connect.ui.theme.Crm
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
import retrofit2.http.PUT
import java.net.URLEncoder

// ---------- Server shapes (server/routes/account.ts two-factor, admin.ts PUT /security/admin-2fa) ----------

/** PUT /api/security/admin-2fa: admins only; the password (and code, when on) is checked again. */
interface AdminTwoFactorApi {
    @PUT("security/admin-2fa") suspend fun setRule(@Body body: AdminRuleBody): AdminRuleResult
}

@Serializable
data class AdminRuleBody(
    val required: Boolean,
    val password: String,
    val code: String? = null,
    @SerialName("also_mine") val alsoMine: Boolean? = null,
)

@Serializable data class AdminRuleResult(val required: Boolean = true, @SerialName("mine_off") val mineOff: Boolean = false)

/** Rules of the two-factor screen (web Account.tsx TwoFactorSetup, MakeTwoFactorOptional, ForcedTwoFactor). */
object TwoFactorRules {
    /** "otpauth://..." the authenticator app on this phone can take directly (the server's own URI, rebuilt). */
    fun otpauthUri(email: String, secret: String): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "otpauth://totp/${enc("Archstone Connect:$email")}?secret=$secret&issuer=${enc("Archstone Connect")}"
    }

    /** The key in groups of four, easier to type ("ABCD EFGH ..."). */
    fun groupedKey(secret: String) = secret.chunked(4).joinToString(" ")

    /** Codes as typed: digits only, at most 6. */
    fun cleanCode(input: String) = input.filter(Char::isDigit).take(6)

    /** Where the screen is in the set-up. */
    enum class Step { Loading, Off, Scan, Recovery, On }

    fun step(info: AccountInfo?, setup: TwoFactorStart?, recovery: List<String>, loading: Boolean): Step = when {
        recovery.isNotEmpty() -> Step.Recovery
        setup != null -> Step.Scan
        info == null && loading -> Step.Loading
        info?.twoFactor == true -> Step.On
        else -> Step.Off
    }

    const val OPTIONAL_WARNING = "Admin accounts will be protected by a password only. If an admin's password leaks, someone could take over the whole CRM."
    const val ADMIN_BLOCKS = "Right now every admin must use two-factor login. If you turn it off, you will be asked to set it up again before you can work. To stop that, first turn off the rule in Settings, Data and security, Security."
    const val RECOVERY_NOTE = "Save these recovery codes somewhere private. Each works once if you lose your phone. They will not be shown again."
}

data class TwoFactorUi(
    val loading: Boolean = true,
    val error: String? = null,
    val info: AccountInfo? = null,
    val setup: TwoFactorStart? = null,
    val recovery: List<String> = emptyList(),
    val busy: Boolean = false,
    /** An error shown under the step it belongs to (wrong code, wrong password). */
    val stepError: String? = null,
) {
    val step get() = TwoFactorRules.step(info, setup, recovery, loading)
}

class TwoFactorViewModel(private val graph: AppGraph) : ViewModel() {
    private val api = graph.manageService<AccountApi>()
    private val admin = graph.manageService<AdminTwoFactorApi>()
    private val _ui = MutableStateFlow(TwoFactorUi())
    val ui: StateFlow<TwoFactorUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init { load() }

    fun load() {
        _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            call { api.account() }
                .onSuccess { a -> _ui.update { it.copy(loading = false, info = a) } }
                .onFailure { e ->
                    if ((e as? ApiError)?.signedOut == true) graph.auth.signedOutByServer()
                    _ui.update { it.copy(loading = false, error = e.message) }
                }
        }
    }

    private fun <T> act(block: suspend () -> T, onOk: (T) -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, stepError = null) }
        viewModelScope.launch {
            call { block() }
                .onSuccess { r -> _ui.update { it.copy(busy = false) }; onOk(r) }
                .onFailure { e -> _ui.update { it.copy(busy = false, stepError = e.message ?: "Something went wrong. Please try again.") } }
        }
    }

    fun start() = act({ api.start2fa() }) { s -> _ui.update { it.copy(setup = s) } }
    fun cancel() = _ui.update { it.copy(setup = null, stepError = null) }

    /** The server checks the code; recovery codes come back only when it is right. */
    fun enable(code: String) = act({ api.enable2fa(CodeBody(code)) }) { r ->
        _ui.update { it.copy(recovery = r.recoveryCodes, setup = null, info = it.info?.copy(twoFactor = true, recoveryLeft = r.recoveryCodes.size)) }
        _messages.tryEmit("Two-factor login is on")
    }

    /** "I have saved them": the CRM is asked again, which lets a forced admin in. */
    fun finish(onDone: () -> Unit) {
        _ui.update { it.copy(recovery = emptyList()) }
        load()
        onDone()
    }

    fun disable(password: String, onDone: () -> Unit) = act({ api.disable2fa(PasswordBody(password)) }) {
        _messages.tryEmit("Two-factor login is off")
        onDone()
        load()
        viewModelScope.launch { graph.auth.refresh() }
    }

    /** web MakeTwoFactorOptional: an admin makes the rule optional with their password. */
    fun makeOptional(password: String, onDone: () -> Unit) = act({ admin.setRule(AdminRuleBody(required = false, password = password)) }) {
        _messages.tryEmit("Two-factor login is now optional for admins")
        onDone()
    }
}

/** What the screen can do; defaults keep screenshots simple. */
data class TwoFactorActions(
    val retry: () -> Unit = {},
    val start: () -> Unit = {},
    val cancel: () -> Unit = {},
    val enable: (String) -> Unit = {},
    val finish: () -> Unit = {},
    val disable: (String, () -> Unit) -> Unit = { _, _ -> },
    val makeOptional: (String, () -> Unit) -> Unit = { _, _ -> },
    val signOut: () -> Unit = {},
    val back: (() -> Unit)? = null,
)

/**
 * Two-factor login, native (web ForcedTwoFactor + Account TwoFactorSetup / turn off + MakeTwoFactorOptional).
 *
 * [forced] = the CRM asks this admin to set it up before working (AppRoot's Gate.TwoFactor): brand header, "Protect this
 * account", the set-up steps, "Make two-factor optional for admins instead" and Sign out. [onDone] runs after the
 * recovery codes are saved or the rule was made optional (AppRoot: `graph.auth.refresh()`). Otherwise it is the
 * manage screen with a back arrow: status, set up, or turn off with the password.
 */
@Composable
fun TwoFactorScreen(
    graph: AppGraph,
    session: Session,
    forced: Boolean,
    onDone: () -> Unit,
    onSignOut: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val vm: TwoFactorViewModel = viewModel(key = "two-factor-${session.user.id}") { TwoFactorViewModel(graph) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    TwoFactorContent(
        ui = ui, email = session.user.email, forced = forced, isAdmin = session.user.role == "admin",
        actions = TwoFactorActions(
            retry = vm::load, start = vm::start, cancel = vm::cancel, enable = vm::enable,
            finish = { vm.finish(onDone) }, disable = vm::disable,
            makeOptional = { pw, done -> vm.makeOptional(pw) { done(); onDone() } },
            signOut = onSignOut, back = onBack,
        ),
    )
}

@Composable
fun TwoFactorContent(
    ui: TwoFactorUi,
    email: String,
    forced: Boolean,
    isAdmin: Boolean,
    actions: TwoFactorActions,
    initialDisabling: Boolean = false,
    initialOptional: Boolean = false,
) {
    val c = Crm.colors
    var disabling by remember { mutableStateOf(initialDisabling) }
    PageBackground { Column(Modifier.fillMaxSize().imePadding()) {
        if (!forced) CrmTopBar("Two-factor login", subtitle = "A code from your phone keeps your account safe", onBack = actions.back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .then(if (forced) Modifier.statusBarsPadding() else Modifier)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (forced) {
                Spacer(Modifier.height(8.dp))
                BrandWordmark(Modifier.align(Alignment.CenterHorizontally))
                Text("Protect this account", style = CrmText.display, color = c.ink, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                Text("Admin accounts need two-factor login.", style = CrmText.body, color = c.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            when (ui.step) {
                TwoFactorRules.Step.Loading -> SkeletonCards(2)
                TwoFactorRules.Step.Off -> {
                    if (ui.error != null && !forced) ErrorState(ui.error, actions.retry)
                    else StatusCard(on = false, recoveryLeft = 0) {
                        HowItWorks()
                        ui.stepError?.let { ErrorNote(it) }
                        CrmButton(if (forced) "Set up two-factor login" else "Set up", actions.start, Modifier.fillMaxWidth(), ButtonVariant.Primary, ButtonSize.Lg, loading = ui.busy, haptic = true, icon = CrmIcons.ShieldCheck)
                    }
                }
                TwoFactorRules.Step.Scan -> ui.setup?.let { ScanStep(it, email, ui.busy, ui.stepError, actions) }
                TwoFactorRules.Step.Recovery -> RecoveryStep(ui.recovery, actions.finish)
                TwoFactorRules.Step.On -> StatusCard(on = true, recoveryLeft = ui.info?.recoveryLeft ?: 0) {
                    Text("You'll be asked for a 6-digit code from your authenticator app each time you sign in on a new device. A recovery code works once if you lose your phone.",
                        style = CrmText.body, color = c.body)
                    CrmButton("Turn off", { disabling = true }, Modifier.fillMaxWidth(), ButtonVariant.Secondary, icon = CrmIcons.ShieldOff)
                }
            }
            if (forced && isAdmin && ui.step != TwoFactorRules.Step.Recovery) MakeOptional(ui.busy, ui.stepError.takeIf { ui.step == TwoFactorRules.Step.Off }, initialOptional, actions.makeOptional)
        }
        if (forced) Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            GhostButton("Sign out", actions.signOut, color = c.muted, icon = CrmIcons.LogOut)
        }
    } }
    if (disabling) DisableTwoFactorSheet(ui.info?.adminRuleBlocks == true, ui.busy, ui.stepError, onDismiss = { disabling = false }) { pw -> actions.disable(pw) { disabling = false } }
}

@Composable
private fun StatusCard(on: Boolean, recoveryLeft: Int, content: @Composable () -> Unit) {
    val c = Crm.colors
    CrmCard(tone = if (on) Tone.Ok else Tone.Warn) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(CrmIcons.ShieldCheck, t = if (on) Tone.Ok else Tone.Warn)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Two-factor login", style = CrmText.cardTitle, color = c.ink)
                    Text(if (on) "$recoveryLeft recovery codes left" else "A code from your phone keeps your account safe if your password leaks.", style = CrmText.hint, color = c.muted)
                }
                Pill(if (on) "On" else "Off", if (on) Tone.Ok else Tone.Warn)
            }
            content()
        }
    }
}

@Composable
private fun HowItWorks() {
    val c = Crm.colors
    listOf(
        "Install Google Authenticator, Microsoft Authenticator or a similar app.",
        "Add Archstone Connect to it: scan the QR code, or tap \"Add to authenticator app\" on this phone.",
        "Type the 6-digit code it shows. Then save your recovery codes.",
    ).forEachIndexed { i, line ->
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.size(24.dp).clip(CrmShape.chip).background(c.brandSoft), contentAlignment = Alignment.Center) {
                Text("${i + 1}", style = CrmText.label, color = c.brandInk)
            }
            Spacer(Modifier.width(10.dp))
            Text(line, style = CrmText.body, color = c.body, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ScanStep(setup: TwoFactorStart, email: String, busy: Boolean, error: String?, actions: TwoFactorActions) {
    val c = Crm.colors
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    CrmCard(tone = Tone.Brand) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Scan this with Google Authenticator or a similar app, then enter the 6-digit code it shows.", style = CrmText.body, color = c.body)
            val qr = remember(setup.qr) { AccountRules.dataUrlBytes(setup.qr)?.let { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull() } }
            if (qr != null) Image(qr, "Two-factor QR code", Modifier.align(Alignment.CenterHorizontally).size(200.dp).clip(CrmShape.field).background(Color.White).padding(8.dp))
            // On a phone the QR code can't be scanned by the same phone: hand the key straight to the authenticator app.
            CrmButton("Add to authenticator app", {
                val ok = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TwoFactorRules.otpauthUri(email, setup.secret))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (!ok) scope.launch { snackbar.showSnackbar("No authenticator app found. Install one, or type the key into it.") }
            }, Modifier.fillMaxWidth(), ButtonVariant.Soft, icon = CrmIcons.ExternalLink)
            Text("Or enter this key:", style = CrmText.label, color = c.muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(TwoFactorRules.groupedKey(setup.secret), style = CrmText.body.copy(fontFamily = FontFamily.Monospace), color = c.ink, modifier = Modifier.weight(1f))
                IconAction(CrmIcons.Copy, "Copy the key", {
                    val ok = copySecret(context, "Key", setup.secret)
                    scope.launch { snackbar.showSnackbar(if (ok) "Key copied" else "Could not copy.") }
                })
            }
            CrmTextField(
                code, { code = TwoFactorRules.cleanCode(it) }, label = "6-digit code",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                isError = error != null, supporting = error,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Cancel", actions.cancel, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg)
                CrmButton("Turn on", { actions.enable(code) }, Modifier.weight(1.4f), ButtonVariant.Primary, ButtonSize.Lg,
                    enabled = AccountRules.validCode(code), loading = busy, haptic = true)
            }
        }
    }
}

@Composable
private fun RecoveryStep(codes: List<String>, onFinish: () -> Unit) {
    val c = Crm.colors
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    CrmCard(tone = Tone.Ok) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconChip(CrmIcons.KeyRound, t = Tone.Ok, size = ChipSize.Md)
                Spacer(Modifier.width(12.dp))
                Text("Two-factor login is on", style = CrmText.cardTitle, color = c.ink)
            }
            Notice(TwoFactorRules.RECOVERY_NOTE)
            Column(Modifier.fillMaxWidth().clip(CrmShape.field).background(c.surface2).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                codes.chunked(2).forEach { pair ->
                    Row { pair.forEach { Text(it, style = CrmText.body.copy(fontFamily = FontFamily.Monospace), color = c.ink, modifier = Modifier.weight(1f)) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Copy", {
                    val ok = copySecret(context, "Recovery codes", codes.joinToString("\n"))
                    scope.launch { snackbar.showSnackbar(if (ok) "Copied" else "Could not copy.") }
                }, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg, icon = CrmIcons.Copy)
                CrmButton("Share", {
                    runCatching {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "Archstone Connect recovery codes\n" + codes.joinToString("\n")), "Save recovery codes")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }, Modifier.weight(1f), ButtonVariant.Secondary, ButtonSize.Lg, icon = CrmIcons.Share)
            }
            BigButton("I have saved them", onFinish, icon = CrmIcons.Check)
        }
    }
}

/** web MakeTwoFactorOptional: a quiet link that opens a warning, the password and two buttons. */
@Composable
private fun MakeOptional(busy: Boolean, error: String?, initialOpen: Boolean, onSave: (String, () -> Unit) -> Unit) {
    val c = Crm.colors
    var open by remember { mutableStateOf(initialOpen) }
    var password by remember { mutableStateOf("") }
    if (!open) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            GhostButton("Make two-factor optional for admins instead", { open = true }, color = c.brandInk)
        }
        return
    }
    CrmCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Notice(TwoFactorRules.OPTIONAL_WARNING)
            PasswordField(password, { password = it }, "Your login password")
            error?.let { ErrorNote(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrmButton("Cancel", { open = false; password = "" }, Modifier.weight(1f), ButtonVariant.Secondary)
                CrmButton("Yes, make it optional", { onSave(password) { password = "" } }, Modifier.weight(1.6f), ButtonVariant.Primary,
                    enabled = password.isNotEmpty(), loading = busy)
            }
            Text("You can turn the rule back on in Settings, Data and security, Security.", style = CrmText.hint, color = c.muted)
        }
    }
}

@Composable
private fun DisableTwoFactorSheet(adminBlocks: Boolean, busy: Boolean, error: String?, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    CrmBottomSheet(onDismiss = onDismiss, title = "Turn off two-factor login", icon = CrmIcons.ShieldOff, iconTone = Tone.Danger) {
        if (adminBlocks) Notice(TwoFactorRules.ADMIN_BLOCKS)
        PasswordField(password, { password = it }, "Confirm your password")
        error?.let { ErrorNote(it) }
        SheetActions("Turn off", { onConfirm(password) }, secondary = "Cancel", onSecondary = onDismiss, enabled = password.isNotEmpty(), loading = busy)
    }
}
