package com.archstone.connect.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.archstone.connect.AppGraph
import com.archstone.connect.CallSync
import com.archstone.connect.data.AuthState
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.data.call
import com.archstone.connect.ui.design.EmptyState
import com.archstone.connect.ui.onboarding.CallSyncRow
import com.archstone.connect.ui.onboarding.PermissionsScreen
import com.archstone.connect.ui.recordings.RecordingsOnboardingSection
import com.archstone.connect.ui.recordings.RecordingsRoutes
import com.archstone.connect.perm.PermContext
import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.archstone.connect.ui.shell.Shell
import com.archstone.connect.ui.signin.ChangePasswordScreen
import com.archstone.connect.ui.signin.ChangePasswordViewModel
import com.archstone.connect.ui.signin.SignInScreen
import com.archstone.connect.ui.signin.SignInViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private enum class Gate { Loading, SignIn, ChangePassword, TwoFactor, Offline, Onboarding, App }

/**
 * The sign-in gate (web main.tsx order): loading → sign in → set a new password → two-factor setup → permissions
 * (right after sign-in, and once after the update to 2.0) → the app.
 */
@Composable
fun AppRoot(graph: AppGraph, theme: ThemeChoice, pendingLink: StateFlow<String?>, consumeLink: () -> Unit, onRoute: (String) -> Unit) {
    val state by graph.auth.state.collectAsStateWithLifecycle()
    val onboarded by graph.prefs.onboardingDone.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val signIn: SignInViewModel = viewModel { SignInViewModel(graph.auth) }
    // A screen the onboarding asked to open once the app starts (e.g. Call recordings, to pick the folder).
    var openAfterOnboarding by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }

    val gate = when (val s = state) {
        AuthState.Loading -> Gate.Loading
        AuthState.SignedOut -> Gate.SignIn
        is AuthState.MustChangePassword -> Gate.ChangePassword
        is AuthState.MustSetupTwoFactor -> Gate.TwoFactor
        is AuthState.Offline -> Gate.Offline
        is AuthState.SignedIn -> when (onboarded) { null -> Gate.Loading; false -> Gate.Onboarding; true -> Gate.App }
    }

    // The sign-in form is emptied whenever the gate comes back to it (sign-out, a server sign-out), and the
    // password handed to the change-password step is dropped once that step is past.
    LaunchedEffect(gate) {
        when (gate) {
            Gate.SignIn -> signIn.reset()
            Gate.ChangePassword, Gate.Loading -> Unit
            else -> signIn.forgetPassword()
        }
    }

    Box(Modifier.fillMaxSize().background(com.archstone.connect.ui.theme.Crm.colors.bg)) {
        AnimatedContent(gate, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "gate") { g ->
            when (g) {
                Gate.Loading -> Box(Modifier.fillMaxSize())
                Gate.SignIn -> {
                    var demo by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                    LaunchedEffect(Unit) { demo = call { graph.client.api.meta() }.getOrNull()?.demoMode ?: false }
                    SignInScreen(signIn, demo)
                }
                Gate.ChangePassword -> {
                    // One per signed-in session, so a later must-change gate never reuses an old password.
                    val key = "change-password-" + System.identityHashCode((state as? AuthState.MustChangePassword)?.session)
                    val vm: ChangePasswordViewModel = viewModel(key = key) { ChangePasswordViewModel(graph.auth, signIn.takePassword()) }
                    ChangePasswordScreen(vm)
                }
                Gate.TwoFactor -> {
                    // The CRM asks this admin to turn on two-step sign-in first (web ForcedTwoFactor): set-up steps,
                    // "Make two-factor optional for admins", and Sign out. Done checks with the CRM and lets them in.
                    val s2 = (state as? AuthState.MustSetupTwoFactor)?.session
                    val snack = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
                    androidx.compose.runtime.CompositionLocalProvider(com.archstone.connect.ui.design.LocalSnackbar provides snack) {
                        Box(Modifier.fillMaxSize()) {
                            if (s2 != null) com.archstone.connect.ui.account.TwoFactorScreen(
                                graph, s2, forced = true,
                                onDone = { scope.launch { graph.auth.refresh() } },
                                onSignOut = { scope.launch { graph.auth.logout(graph.pushToken()) } },
                            )
                            com.archstone.connect.ui.design.CrmToastHost(snack, Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
                Gate.Offline -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyState(Icons.Outlined.CloudOff, "Can't reach the CRM", (state as? AuthState.Offline)?.message ?: "Check your internet connection.") {
                        com.archstone.connect.ui.design.BigButton("Try again", { scope.launch { graph.auth.refresh() } })
                    }
                }
                Gate.Onboarding -> {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val session = graph.auth.session
                    val permContext = androidx.compose.runtime.remember(session) {
                        session?.let { PermContext.of(it, Build.VERSION.SDK_INT) } ?: PermContext(Build.VERSION.SDK_INT)
                    }
                    // Call sync and recordings are for employees only: admins are never tracked.
                    val callSync = if (session?.on("calls") == true && permContext.isEmployee) CallSync.status(context) else null
                    PermissionsScreen(
                        onboarding = true,
                        onDone = { scope.launch { graph.prefs.markOnboardingDone() } },
                        permContext = permContext,
                        extra = if (session?.on("calls") == true) ({
                            RecordingsOnboardingSection(session.user.role, session.me.callSync, onOpenSetup = {
                                openAfterOnboarding = RecordingsRoutes.SETUP
                                scope.launch { graph.prefs.markOnboardingDone() }
                            })
                        }) else null,
                        callSync = callSync?.let {
                            CallSyncRow(it.signedIn, false) {
                                scope.launch {
                                    val code = call { graph.client.api.callSyncCode() }.getOrNull()?.code
                                    CallSync.open(context, code)
                                }
                            }
                        },
                    )
                }
                Gate.App -> {
                    val session = (state as? AuthState.SignedIn)?.session
                    if (session != null) Shell(graph, session, theme, pendingLink, consumeLink, onRoute,
                        openOnStart = openAfterOnboarding, onStartOpened = { openAfterOnboarding = null })
                }
            }
        }
    }
}
