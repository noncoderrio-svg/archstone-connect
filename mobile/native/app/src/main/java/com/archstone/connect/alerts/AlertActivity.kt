package com.archstone.connect.alerts

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.archstone.connect.ArchstoneApplication
import com.archstone.connect.MainActivity
import com.archstone.connect.data.AuthState
import com.archstone.connect.data.call
import com.archstone.connect.push.ArchstoneMessagingService
import com.archstone.connect.ui.alerts.FullScreenAlert
import com.archstone.connect.ui.theme.ArchstoneTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The ring screen, like an incoming call: shown over the lock screen for a new lead or a due follow-up, with
 * Call now · Snooze 10 min · Open. It closes itself after 60 s and the alert stays as a normal notification.
 * Also the hop for the notification's "Call now" and "Open" buttons (Android 12+ doesn't let a receiver open a
 * screen): those ask to unlock first, then open the lead in the app.
 */
class AlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The admin's screenshot protection covers the ring screen too (it shows the lead's name and project). It is
        // lifted only when the signed-in person's CRM setting says so, the same rule as MainActivity.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val graph = (application as? ArchstoneApplication)?.graph
        val session = (graph?.auth?.state?.value as? AuthState.SignedIn)?.session
        if (session != null && !session.me.screen.block) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val alert = AlertInfo.from(intent)
        if (alert == null) { finish(); return }
        // Signed out: an earlier person's alert never shows (no ring screen, no lead opened).
        if (!AlertActions.signedIn(this)) { AlertNotifier.cancel(this, alert); finish(); return }
        when (intent.action) {
            ACTION_CALL -> { AlertNotifier.cancel(this, alert); openApp(alert, callNow = true); return }
            ACTION_OPEN -> { AlertNotifier.cancel(this, alert); openApp(alert, callNow = false); return }
        }
        showOverLockScreen()
        enableEdgeToEdge()
        val settings = AlertSettingsStore(this).load()
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        setContent {
            var shown by remember { mutableStateOf(alert) }
            var left by remember { mutableIntStateOf((AlertNotifier.RING_MS / 1000).toInt()) }
            LaunchedEffect(Unit) {
                // The lead's name, source and project for the screen (never the phone number).
                if (shown.leadId > 0 && !shown.test && shown.kind == AlertKind.NewLead) {
                    val graph = (application as? ArchstoneApplication)?.graph
                    graph?.let { g -> call { g.client.api.lead(shown.leadId) }.getOrNull() }?.let { d ->
                        shown = shown.copy(
                            leadName = d.lead.name.ifBlank { null } ?: shown.leadName,
                            source = d.lead.source ?: shown.source,
                            project = d.project?.name ?: shown.project,
                            temperature = d.lead.temperature ?: shown.temperature,
                        )
                    }
                }
            }
            LaunchedEffect(Unit) {
                while (left > 0) { delay(1000); left-- }
                AlertNotifier.settle(this@AlertActivity, shown)
                finish()
            }
            ArchstoneTheme(dark = true) {
                FullScreenAlert(
                    alert = shown,
                    withName = !locked || settings.nameOnLockScreen,
                    secondsLeft = left,
                    onCall = { AlertNotifier.cancel(this, shown); openApp(shown, callNow = true) },
                    onSnooze = {
                        sendBroadcast(shown.putInto(Intent(this, AlertActions::class.java).setAction(AlertActions.SNOOZE)))
                        finish()
                    },
                    onOpen = { AlertNotifier.cancel(this, shown); openApp(shown, callNow = false) },
                    onSilence = { AlertNotifier.settle(this, shown); finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A newer alert while this one is showing: show the newer one.
        if (intent.action == ACTION_RING) { setIntent(intent); recreate() }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Opens the lead in the app; on a locked phone, after the person unlocks (the lead's details are private). */
    private fun openApp(alert: AlertInfo, callNow: Boolean) {
        val go = {
            val i = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(ArchstoneMessagingService.EXTRA_LINK, alert.link)
            // In-process hand-off, never an intent extra: MainActivity is exported and ignores call-now extras.
            if (callNow && alert.leadId > 0) PendingCallNow.set(alert.leadId)
            runCatching { startActivity(i) }
            finish()
        }
        val km = getSystemService(KeyguardManager::class.java)
        if (km != null && km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { go() }
                override fun onDismissCancelled() { finish() }
                override fun onDismissError() { go() }
            })
        } else go()
    }

    companion object {
        const val ACTION_RING = "com.archstone.connect.alerts.RING"
        const val ACTION_CALL = "com.archstone.connect.alerts.CALL"
        const val ACTION_OPEN = "com.archstone.connect.alerts.OPEN"

        /**
         * The old extra name for "Call now". No longer sent (see [PendingCallNow]); MainActivity strips it from any
         * incoming intent and never acts on it.
         */
        const val EXTRA_CALL_NOW = "archstone_call_now"

        fun ringIntent(context: Context, alert: AlertInfo): Intent =
            alert.putInto(Intent(context, AlertActivity::class.java).setAction(ACTION_RING))
    }
}
