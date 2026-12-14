package com.archstone.connect.ui.signin

import android.app.Activity
import android.os.Build
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import kotlinx.coroutines.CancellationException

/** A login the phone's password manager gave back. Held only until it is typed into the form. */
data class StoredLogin(val id: String, val password: String)

/**
 * Saved logins through Android's Credential Manager (Google Password Manager, or the person's own password manager
 * on Android 14+). The APP NEVER STORES THE PASSWORD: Android's password manager keeps it, asks the person before
 * saving, and asks again before handing it back. Every failure (no password manager, cancelled, nothing saved) is
 * quiet: the form simply stays as it is.
 */
object SavedLogin {
    /** Robolectric (screenshot tests) has no Credential Manager service; real phones do. */
    val available: Boolean get() = Build.FINGERPRINT != "robolectric"

    /** Shows the password manager's own sheet "Sign in with a saved password?". */
    suspend fun fetch(activity: Activity): StoredLogin? {
        if (!available) return null
        return try {
            val res = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest(listOf(GetPasswordOption())))
            (res.credential as? PasswordCredential)?.let { StoredLogin(it.id, it.password) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Offers to save the login that just worked ("Save password for Archstone Connect?"). */
    suspend fun offerSave(activity: Activity, id: String, password: String) {
        if (!available || id.isBlank() || password.isEmpty()) return
        try {
            CredentialManager.create(activity).createCredential(activity, CreatePasswordRequest(id.trim(), password))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Refused, no password manager, or the phone can't: nothing to do.
        }
    }
}
