package com.archstone.callsync

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.archstone.callsync.databinding.ActivityLoginBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Signs in with the employee's own CRM login. The CRM checks it and returns a token for this phone only.
 * Straight after sign-in the employee is shown the CRM's monitoring notice and must tap "I understand"
 * before the app does anything.
 */
class LoginActivity : AppCompatActivity() {
    private lateinit var ui: ActivityLoginBinding
    private lateinit var store: Store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(ui.root)
        Ui.fitSystemBars(ui.root)
        Ui.protect(this)
        store = Store(this)
        ui.server.setText(store.server)
        ui.signIn.setOnClickListener { signIn() }
        ui.understand.setOnClickListener { understood() }
        ui.decline.setOnClickListener { decline() }
        // Opened from the CRM app, which is signed in already: sign in with its one-time code, no password needed.
        val pairCode = intent.getStringExtra(EXTRA_PAIR_CODE).orEmpty()
        val pairServer = intent.getStringExtra(EXTRA_SERVER).orEmpty().trimEnd('/')
        if (pairCode.isNotBlank() && pairServer.startsWith("https://") && !(store.signedIn && store.token != null)) { pair(pairCode, pairServer); return }
        // Signed in already but the notice was never acknowledged (for example the app was closed at that point).
        if (store.signedIn && store.noticeGate && store.token != null) showNotice()
        // Signed out by the CRM (an admin switched this phone off, unlinked it, or the sign-in ran out): say why.
        else if (!store.signedIn && store.lastError.isNotBlank()) showError(store.lastError)
    }

    private fun signIn(otherAddressConfirmed: Boolean = false) {
        val email = ui.email.text?.toString()?.trim().orEmpty()
        val password = ui.password.text?.toString().orEmpty()
        val code = ui.code.text?.toString()?.trim()
        val server = ui.server.text?.toString()?.trim()?.trimEnd('/').orEmpty()
        if (email.isBlank() || password.isBlank()) return showError("Enter your email and password.")
        if (!server.startsWith("https://")) return showError("The CRM address must start with https://")
        // The password goes to whatever address is in that box. If it is not the company's CRM
        // (or the one this phone already uses), the person is asked before anything is sent.
        val known = server.equals(BuildConfig.DEFAULT_SERVER, ignoreCase = true) || (store.signedInBefore && server.equals(store.server, ignoreCase = true))
        if (!known && !otherAddressConfirmed) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Is this the right CRM address?")
                .setMessage("Your email and password will be sent to:\n$server\n\nThe company's CRM is ${BuildConfig.DEFAULT_SERVER}. Carry on only if your admin gave you this other address.")
                .setPositiveButton("Use this address") { _, _ -> signIn(otherAddressConfirmed = true) }
                .setNegativeButton("Use the company's address") { _, _ -> ui.server.setText(BuildConfig.DEFAULT_SERVER) }
                .show()
            return
        }
        ui.signIn.isEnabled = false
        ui.error.visibility = View.GONE
        val info = DeviceInfo(this)
        Thread {
            try {
                val api = Api(server)
                val result = api.login(email, password, code, store.deviceKey, info)
                if (result.optBoolean("needs_code")) {
                    runOnUiThread {
                        ui.codeBox.visibility = View.VISIBLE
                        ui.code.requestFocus()
                        showError("Enter the code from your authenticator app, or one of your recovery codes.")
                    }
                    return@Thread
                }
                signedIn(result, server)
            } catch (e: ApiError) {
                // The CRM's own words: wrong password, phone switched off by an admin, phone assigned to someone else.
                runOnUiThread { showError(e.message ?: "Sign-in failed.") }
            } catch (e: Exception) {
                runOnUiThread { showError("Sign-in failed: ${e.message ?: "something went wrong on this phone."}") }
            } finally {
                runOnUiThread { ui.signIn.isEnabled = true }
            }
        }.start()
    }

    /** Sign-in with the CRM app's one-time code. Only the company CRM's own address is accepted. */
    private fun pair(pairCode: String, server: String) {
        ui.signIn.isEnabled = false
        ui.error.visibility = View.GONE
        val info = DeviceInfo(this)
        Thread {
            try {
                if (!server.equals(BuildConfig.DEFAULT_SERVER, ignoreCase = true) && !(store.signedInBefore && server.equals(store.server, ignoreCase = true))) {
                    throw ApiError(-1, "The CRM app sent an address this phone does not know. Sign in below instead.")
                }
                signedIn(Api(server).pair(pairCode, store.deviceKey, info), server)
            } catch (e: ApiError) {
                runOnUiThread { showError(e.message ?: "Sign-in failed. Sign in below instead.") }
            } catch (e: Exception) {
                runOnUiThread { showError("Sign-in failed: ${e.message ?: "something went wrong on this phone."} Sign in below instead.") }
            } finally {
                runOnUiThread { ui.signIn.isEnabled = true }
            }
        }.start()
    }

    /** Keeps the CRM's sign-in answer and shows the monitoring notice. Runs on a background thread. */
    private fun signedIn(result: org.json.JSONObject, server: String) {
        val user = result.optJSONObject("user")
        val token = result.optString("token")
        // Not the CRM's sign-in answer: most likely the address is not the CRM.
        if (user == null || token.isBlank()) throw ApiError(-1, "That address did not answer like the CRM. Check the CRM address.")
        // The gate goes on before the token is saved, so there is never a moment when the app is signed in without it.
        store.server = server
        store.notice = result.optString("notice").ifBlank { FALLBACK_NOTICE }
        store.noticeAckText = ""
        store.noticeToldText = ""
        store.noticeGate = true
        store.userName = user.optString("name")
        store.userId = user.optLong("id")
        result.optJSONObject("device")?.let { device ->
            store.deviceId = device.optLong("id")
            store.deviceName = device.optString("name")
            store.compatStatus = device.optString("compat_status", "unknown").ifBlank { "unknown" }
        }
        result.optJSONObject("policy")?.let { store.policyJson = it.toString() }
        try {
            store.token = token
        } catch (e: Exception) {
            // The phone's key store could not protect the sign-in. It is not kept unprotected: sign out again, here and in the CRM.
            store.token = null
            store.signOut()
            try { Api(server, token).logout() } catch (_: Exception) { }
            throw ApiError(-1, "This phone could not save the sign-in safely. Restart the phone and try again.")
        }
        store.tokenMisses = 0
        store.lastError = ""
        Notifier.clear(this, Notifier.SIGNED_OUT)
        Notifier.clear(this, Notifier.NOTICE)
        runOnUiThread {
            ui.password.setText("") // the password is not kept, not even on the screen
            ui.code.setText("")
            showNotice()
        }
    }

    private fun showNotice() {
        ui.form.visibility = View.GONE
        ui.noticePanel.visibility = View.VISIBLE
        ui.welcome.text = "Signed in as ${store.userName.ifBlank { "you" }}."
        ui.noticeText.text = store.notice.ifBlank { FALLBACK_NOTICE }
    }

    /** Nothing is synced until this is tapped. The tap is reported to the CRM with the next health report. */
    private fun understood() {
        if (store.notice.isBlank()) store.notice = FALLBACK_NOTICE
        store.acknowledgeNotice()
        store.noticeGate = false
        Notifier.clear(this, Notifier.NOTICE)
        Jobs.start(this)
        Jobs.runNow(this, "manual")
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun decline() {
        val token = store.token
        val server = store.server
        Thread { try { if (token != null) Api(server, token).logout() } catch (_: Exception) { } }.start()
        Jobs.stopAll(this)
        store.token = null
        store.signOut()
        ui.noticePanel.visibility = View.GONE
        ui.form.visibility = View.VISIBLE
        ui.password.setText("")
        showError("You are signed out. Nothing was sent from this phone.")
    }

    private fun showError(text: String) {
        ui.error.text = text
        ui.error.visibility = View.VISIBLE
    }

    companion object {
        /** Used only if a CRM that has not been updated yet sends no notice text. */
        /** Set by the CRM app when it opens call sync: a one-time sign-in code and the CRM's address. */
        const val EXTRA_PAIR_CODE = "com.archstone.callsync.PAIR_CODE"
        const val EXTRA_SERVER = "com.archstone.callsync.SERVER"
        const val FALLBACK_NOTICE = "This is a company phone. Calls made with it, and their recordings when the phone makes them, are sent to the company CRM under company policy."
    }
}
