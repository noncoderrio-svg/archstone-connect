package com.archstone.connect.ui.signin

import com.archstone.connect.ui.design.crmDark
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.archstone.connect.R
import com.archstone.connect.ui.design.AuroraBackground
import com.archstone.connect.ui.design.BigButton
import com.archstone.connect.ui.design.BrandWordmark
import com.archstone.connect.ui.design.CheckRow
import com.archstone.connect.ui.design.CrmText
import com.archstone.connect.ui.design.CrmTextField
import com.archstone.connect.ui.design.ErrorNote
import com.archstone.connect.ui.design.GhostButton
import com.archstone.connect.ui.design.GlassCard
import com.archstone.connect.ui.design.Motion
import com.archstone.connect.ui.design.PasswordField
import com.archstone.connect.ui.design.Skyline
import com.archstone.connect.ui.design.enterMotion
import com.archstone.connect.ui.theme.Crm
import kotlinx.coroutines.launch

@Composable
private fun AuthFrame(title: String, subtitle: String, content: @Composable () -> Unit) {
    // The dark aurora, with the city standing on the card that holds the mark, the title and the form.
    LightBarIcons()
    // The backdrop runs behind the phone's bars; only the content keeps clear of them and of the keyboard.
    AuroraBackground { Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Column(
            Modifier.align(Alignment.Center).widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Decoration only, in its own space above the card: nothing ever sits on top of it.
            Skyline(Modifier.fillMaxWidth(0.68f).aspectRatio(2.4f), light = true)
            GlassCard(Modifier.enterMotion(), padding = PaddingValues(horizontal = 20.dp, vertical = 24.dp)) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    BrandWordmark(height = 44.dp)
                    Spacer(Modifier.height(20.dp))
                    Text(title, style = CrmText.display, color = Crm.colors.ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(4.dp))
                    Text(subtitle, style = CrmText.body, color = Crm.colors.muted, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { content() }
                Spacer(Modifier.height(18.dp))
                Text("Accounts are created by your administrator.", style = CrmText.caption, color = Crm.colors.muted,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    } }
}

/** White clock and battery icons while the dark backdrop is up, also in light mode; the app's own choice comes back after. */
@Composable
private fun LightBarIcons() {
    val view = LocalView.current
    val activity = LocalActivity.current
    val dark = crmDark()
    DisposableEffect(view, activity, dark) {
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = !dark
            bars?.isAppearanceLightNavigationBars = !dark
        }
    }
}

@Composable
fun ErrorLine(text: String?) {
    if (text == null) return
    ErrorNote(text)
}

@Composable
fun SignInScreen(vm: SignInViewModel, demoMode: Boolean, offerSavedLogin: Boolean = true) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val autofill = LocalAutofillManager.current
    val scope = rememberCoroutineScope()

    // After a sign-in that worked: offer "Save password?" through Android's password manager. It runs on the
    // activity's scope because this screen leaves as soon as the person is in. The app itself keeps nothing.
    DisposableEffect(vm, activity) {
        val host = activity as? ComponentActivity
        vm.onSignedIn = if (host == null) null else { id, password ->
            autofill?.cancel() // one save question, not two (Credential Manager asks)
            host.lifecycleScope.launch { SavedLogin.offerSave(host, id, password) }
        }
        onDispose { vm.onSignedIn = null }
    }
    val useSaved: () -> Unit = {
        val a = activity
        if (a != null) scope.launch { SavedLogin.fetch(a)?.let { vm.fill(it.id, it.password) } }
    }
    // Once per visit to the empty form: the password manager's own "Sign in as ...?" sheet.
    var offered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (offerSavedLogin && !offered && SavedLogin.available && ui.email.isEmpty() && ui.password.isEmpty()) { offered = true; useSaved() }
    }

    AnimatedContent(
        targetState = ui.step,
        transitionSpec = {
            val dir = if (targetState == SignInStep.Code) 1 else -1
            (slideInHorizontally(tween(Motion.slow, easing = Motion.out)) { it * dir / 8 } + fadeIn(tween(Motion.base))) togetherWith fadeOut(tween(Motion.fast))
        },
        label = "signin",
    ) { step ->
        when (step) {
            SignInStep.Credentials -> AuthFrame("Welcome back", if (demoMode) "Demo installation." else "Sign in to Archstone Connect") {
                CrmTextField(
                    value = ui.email,
                    onValueChange = vm::email,
                    label = "Email or mobile number",
                    leadingIcon = Icons.Outlined.Person,
                    modifier = Modifier.semantics { contentType = ContentType.Username + ContentType.EmailAddress + ContentType.PhoneNumber },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                )
                LoginPasswordField(ui.password, vm::password, "Password", ImeAction.Go, vm::submit)
                Text(stringResource(R.string.flow_signin_stay), style = CrmText.hint, color = Crm.colors.muted)
                ErrorLine(ui.error)
                BigButton("Sign in", vm::submit, loading = ui.busy)
                if (SavedLogin.available && activity != null) {
                    GhostButton(stringResource(R.string.flow_signin_saved), useSaved, Modifier.fillMaxWidth(), color = Crm.colors.body, icon = Icons.Outlined.Key)
                }
            }
            SignInStep.Code -> AuthFrame("Two-step check", "Enter the 6-digit code from your authenticator app, or one of your recovery codes.") {
                CrmTextField(
                    value = ui.code,
                    onValueChange = vm::code,
                    label = "Code",
                    leadingIcon = Icons.Outlined.Pin,
                    modifier = Modifier.semantics { contentType = ContentType.SmsOtpCode },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { vm.submit() }),
                )
                ErrorLine(ui.error)
                BigButton("Verify and sign in", vm::submit, loading = ui.busy)
                GhostButton("Use a different account", vm::back, Modifier.fillMaxWidth(), color = Crm.colors.body, icon = Icons.AutoMirrored.Outlined.ArrowBack)
            }
        }
    }
}

/**
 * The design's password box, plus the autofill hint so the phone's password manager can fill it ([newPassword] for
 * the set-a-new-password step, so it offers a strong one). Show/hide eye. Never pre-filled by the app, never saved by it.
 */
@Composable
fun LoginPasswordField(value: String, onChange: (String) -> Unit, label: String, imeAction: ImeAction = ImeAction.Done, onDone: () -> Unit = {}, newPassword: Boolean = false) {
    var show by rememberSaveable { mutableStateOf(false) }
    CrmTextField(
        value = value,
        onValueChange = onChange,
        label = label,
        leadingIcon = Icons.Outlined.Lock,
        modifier = Modifier.semantics { contentType = if (newPassword) ContentType.NewPassword else ContentType.Password },
        trailing = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "Hide password" else "Show password")
            }
        },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }),
    )
}

@Composable
fun ChangePasswordScreen(vm: ChangePasswordViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    AuthFrame("Set a new password", "Your administrator asked you to choose a new password before you continue.") {
        if (vm.askCurrent) LoginPasswordField(ui.current, vm::current, "Current password", ImeAction.Next)
        LoginPasswordField(ui.next, vm::next, "New password (at least 10 characters)", ImeAction.Next, newPassword = true)
        LoginPasswordField(ui.confirm, vm::confirm, "New password again", ImeAction.Done, vm::submit, newPassword = true)
        ErrorLine(ui.error)
        BigButton("Save new password", vm::submit, loading = ui.busy)
        GhostButton("Sign out", { vm.signOut() }, Modifier.fillMaxWidth(), color = Crm.colors.body)
    }
}
