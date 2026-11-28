package com.archstone.callsync

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.archstone.callsync.databinding.ActivityLoginBinding

/** Signs in with the employee's own CRM login. The CRM checks it and returns a token for this phone only. */
class LoginActivity : AppCompatActivity() {
    private lateinit var ui: ActivityLoginBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(ui.root)
        val store = Store(this)
        ui.server.setText(store.server)
        ui.signIn.setOnClickListener { signIn(store) }
    }

    private fun signIn(store: Store) {
        val email = ui.email.text?.toString()?.trim().orEmpty()
        val password = ui.password.text?.toString().orEmpty()
        val code = ui.code.text?.toString()?.trim()
        val server = ui.server.text?.toString()?.trim()?.trimEnd('/').orEmpty()
        if (email.isBlank() || password.isBlank()) return showError("Enter your email and password.")
        ui.signIn.isEnabled = false
        ui.error.visibility = View.GONE
        Thread {
            try {
                val result = Api(server).login(email, password, code, store.deviceKey)
                runOnUiThread {
                    if (result.optBoolean("needs_code")) {
                        ui.codeBox.visibility = View.VISIBLE
                        ui.code.requestFocus()
                        showError("Enter the code from your authenticator app.")
                        return@runOnUiThread
                    }
                    val user = result.getJSONObject("user")
                    store.server = server
                    store.token = result.getString("token")
                    store.userName = user.optString("name")
                    store.userId = user.optLong("id")
                    SyncWorker.schedule(this)
                    SyncWorker.runNow(this)
                    startActivity(Intent(this, MainActivity::class.java))
                    finish()
                }
            } catch (e: ApiError) {
                runOnUiThread { showError(e.message ?: "Sign-in failed.") }
            } catch (e: Exception) {
                runOnUiThread { showError("Sign-in failed: ${e.message}") }
            } finally {
                runOnUiThread { ui.signIn.isEnabled = true }
            }
        }.start()
    }

    private fun showError(text: String) {
        ui.error.text = text
        ui.error.visibility = View.VISIBLE
    }
}
