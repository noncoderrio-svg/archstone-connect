package com.archstone.connect.ui.signin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.archstone.connect.data.AuthRepository
import com.archstone.connect.data.LoginResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SignInStep { Credentials, Code }

data class SignInUi(
    val email: String = "",
    val password: String = "",
    val remember: Boolean = true,
    val code: String = "",
    val step: SignInStep = SignInStep.Credentials,
    val busy: Boolean = false,
    val error: String? = null,
)

/**
 * Sign in with email or mobile + password, then the two-factor code when the server asks for it. "Remember me" is
 * always on in the app (owner's choice: people stay signed in on their own phone; sign out is in More). The password
 * stays in memory only for this screen and is never saved by the app; after a successful sign-in the screen may hand
 * it to Android's password manager ([onSignedIn]), which asks the person before keeping it.
 */
class SignInViewModel(private val auth: AuthRepository) : ViewModel() {
    private val _ui = MutableStateFlow(SignInUi())
    val ui: StateFlow<SignInUi> = _ui.asStateFlow()

    fun email(v: String) { fromManager = false; _ui.update { it.copy(email = v, error = null) } }
    fun password(v: String) { fromManager = false; _ui.update { it.copy(password = v, error = null) } }
    /** Kept for older callers: the app always asks the server to remember this phone. */
    @Suppress("UNUSED_PARAMETER")
    fun remember(v: Boolean) = _ui.update { it.copy(remember = true) }

    /**
     * Set by the sign-in screen while it is on screen: called once with the login that just worked, so it can offer
     * "Save password?" through Android's password manager. Cleared when the screen leaves.
     */
    var onSignedIn: ((String, String) -> Unit)? = null

    /** A login from the phone's password manager: typed into the form, then signed in at once. */
    fun fill(id: String, password: String, submitNow: Boolean = true) {
        if (_ui.value.busy || _ui.value.step != SignInStep.Credentials) return
        _ui.update { it.copy(email = id, password = password, error = null) }
        fromManager = true
        if (submitNow) submit()
    }
    fun code(v: String) = _ui.update { it.copy(code = v.filter { c -> c.isLetterOrDigit() || c == '-' }.take(20), error = null) }
    fun back() = _ui.update { it.copy(step = SignInStep.Credentials, code = "", error = null) }

    /**
     * The password just used, kept only until the "set a new password" step takes it (so it needn't be asked
     * again). Memory only; [takePassword] and [forgetPassword] drop it.
     */
    private var handoff: String = ""

    fun takePassword(): String = handoff.also { handoff = "" }
    fun forgetPassword() { handoff = "" }

    /** Nothing typed stays behind for the next person on a shared phone. */
    fun reset() { handoff = ""; fromManager = false; _ui.value = SignInUi() }

    /** The form holds a login the password manager gave (no need to offer saving it again). */
    private var fromManager = false

    fun submit() {
        val s = _ui.value
        if (s.busy) return
        if (s.email.isBlank() || s.password.isEmpty()) {
            _ui.update { it.copy(error = "Enter your email or mobile number and your password.") }
            return
        }
        if (s.step == SignInStep.Code && s.code.isBlank()) {
            _ui.update { it.copy(error = "Enter the code from your authenticator app.") }
            return
        }
        _ui.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val r = auth.login(s.email, s.password, true, if (s.step == SignInStep.Code) s.code else null)
            if (r == LoginResult.Done) {
                // Offer to save it unless it just came from the password manager (it is saved there already).
                if (!fromManager) onSignedIn?.invoke(s.email.trim(), s.password)
                // Signed in: clear the form at once; only the change-password step may still need the password.
                handoff = s.password
                _ui.value = SignInUi()
                return@launch
            }
            _ui.update {
                when (r) {
                    LoginResult.Done -> it
                    LoginResult.NeedsCode -> it.copy(busy = false, step = SignInStep.Code, code = "")
                    is LoginResult.Failed -> it.copy(busy = false, error = r.message)
                }
            }
        }
    }
}

data class PasswordUi(
    val current: String = "",
    val next: String = "",
    val confirm: String = "",
    val busy: Boolean = false,
    val error: String? = null,
)

class ChangePasswordViewModel(private val auth: AuthRepository, knownCurrent: String) : ViewModel() {
    private val _ui = MutableStateFlow(PasswordUi(current = knownCurrent))
    val ui: StateFlow<PasswordUi> = _ui.asStateFlow()
    val askCurrent = knownCurrent.isEmpty()

    fun current(v: String) = _ui.update { it.copy(current = v, error = null) }
    fun next(v: String) = _ui.update { it.copy(next = v, error = null) }
    fun confirm(v: String) = _ui.update { it.copy(confirm = v, error = null) }

    fun submit() {
        val s = _ui.value
        if (s.busy) return
        val problem = passwordProblem(s.current, s.next, s.confirm)
        if (problem != null) { _ui.update { it.copy(error = problem) }; return }
        _ui.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val r = auth.changePassword(s.current, s.next)
            // Done: no password stays in memory; failed: keep what was typed so it can be corrected.
            _ui.update { if (r.isSuccess) PasswordUi() else it.copy(busy = false, error = r.exceptionOrNull()?.message) }
        }
    }

    fun signOut() = viewModelScope.launch { auth.logout(null) }
}

/** Same checks as the web's Change password form before it is sent (the server checks again). */
fun passwordProblem(current: String, next: String, confirm: String): String? = when {
    current.isEmpty() -> "Enter your current password."
    next.length < 10 -> "Use at least 10 characters."
    next.length > 128 -> "Use at most 128 characters."
    next != confirm -> "The two new passwords don't match."
    next == current -> "Choose a different password."
    else -> null
}
