package com.archstone.connect.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the app is in the sign-in gate (web main.tsx `Screens()` order). */
sealed interface AuthState {
    data object Loading : AuthState
    data object SignedOut : AuthState
    /** The server says this person must choose a new password before anything else. */
    data class MustChangePassword(val session: Session) : AuthState
    /** An admin must turn on two-factor login first (done on the CRM's Account page). */
    data class MustSetupTwoFactor(val session: Session) : AuthState
    data class SignedIn(val session: Session) : AuthState
    /** Signed in before, but the CRM can't be reached right now: the app opens with what it knows. */
    data class Offline(val message: String) : AuthState
}

sealed interface LoginResult {
    data object Done : LoginResult
    data object NeedsCode : LoginResult
    data class Failed(val message: String) : LoginResult
}

fun gateFor(me: Me, previous: Session? = null): AuthState {
    // Keep the same Session object while nothing changed, so screens and the voice hub keyed on it survive a refresh.
    val session = if (previous != null && previous.me == me) previous else Session(me)
    return when {
        me.user.mustChangePassword -> AuthState.MustChangePassword(session)
        me.mustSetupTwoFactor -> AuthState.MustSetupTwoFactor(session)
        else -> AuthState.SignedIn(session)
    }
}

class AuthRepository(
    private val client: ApiClient,
    private val onSignedOut: suspend () -> Unit = {},
    /** Runs after every successful sign-in (before the gate opens): the permission screen is shown again. */
    private val onSignedIn: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    val session: Session? get() = when (val s = _state.value) {
        is AuthState.SignedIn -> s.session
        is AuthState.MustChangePassword -> s.session
        is AuthState.MustSetupTwoFactor -> s.session
        else -> null
    }

    /** Splash: is there a valid session? */
    suspend fun refresh(): AuthState {
        if (!client.hasSession) return AuthState.SignedOut.also { _state.value = it }
        val result = call { client.api.me() }
        result.exceptionOrNull()?.let { e ->
            val err = e as ApiError
            if (err.signedOut) { endSession(); return AuthState.SignedOut }
        }
        val next = result.fold(
            onSuccess = { gateFor(it, session) },
            onFailure = { e ->
                if (_state.value is AuthState.SignedIn) _state.value
                else AuthState.Offline((e as ApiError).message)
            },
        )
        if (next != _state.value) _state.value = next
        return next
    }

    /** Every way out of a session ends here: cookies, web cookies, live events and cached people all go. */
    private suspend fun endSession() {
        client.cookies.clear()
        runCatching { onSignedOut() }
        _state.value = AuthState.SignedOut
    }

    /** Email or mobile + password; then, if two-factor is on, the same again with the 6-digit or recovery code. */
    suspend fun login(email: String, password: String, remember: Boolean, code: String? = null): LoginResult {
        val body = LoginRequest(
            email = email.trim().lowercase(),
            password = password,
            code = code?.trim()?.takeIf { it.isNotEmpty() },
            remember = remember,
        )
        return call { client.api.login(body) }.fold(
            onSuccess = { r ->
                when {
                    r.needsCode -> LoginResult.NeedsCode
                    r.ok -> { runCatching { onSignedIn() }; refresh(); LoginResult.Done }
                    else -> LoginResult.Failed("Something went wrong. Please try again.")
                }
            },
            onFailure = { LoginResult.Failed(it.message ?: "Something went wrong. Please try again.") },
        )
    }

    /** The server gives a new session cookie after a password change; the cookie jar keeps it. */
    suspend fun changePassword(current: String, next: String): Result<Unit> =
        call { client.api.changePassword(PasswordChange(current, next)) }.map { refresh(); Unit }

    /** Web order: forget this phone for alerts first (so they don't follow a shared phone), then sign out. */
    suspend fun logout(pushToken: String?) {
        if (!pushToken.isNullOrEmpty()) call { client.api.removeDevice(DeviceToken(pushToken)) }
        call { client.api.logout() }
        endSession()
    }

    /** A 401 from any screen: the same clean-up as signing out. */
    suspend fun signedOutByServer() = endSession()
}
