package com.archstone.connect

import androidx.core.view.WindowCompat
import androidx.compose.runtime.DisposableEffect
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.archstone.connect.data.AuthState
import com.archstone.connect.data.ScreenCapture
import com.archstone.connect.data.ThemeChoice
import com.archstone.connect.data.call
import com.archstone.connect.push.ArchstoneMessagingService
import com.archstone.connect.push.Links
import com.archstone.connect.alerts.AlertActivity
import com.archstone.connect.alerts.PendingCallNow
import com.archstone.connect.ui.AppRoot
import com.archstone.connect.ui.shell.LargeTextScope
import com.archstone.connect.ui.theme.ArchstoneTheme
import com.archstone.connect.ui.theme.isDark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The one activity. Same name as in app 1.5 (home-screen icons and notification taps keep working). */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as ArchstoneApplication).graph
    private val pendingLink = MutableStateFlow<String?>(null)
    @Volatile private var currentRoute = "home"
    private var captureCallback: Any? = null
    private var recordingCallback: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        // Screen protection on from the first frame; the CRM's setting may switch it off after sign-in.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        splash.setKeepOnScreenCondition { graph.auth.state.value == AuthState.Loading }

        graph.adoptLegacySession()
        takeLink(intent)
        lifecycleScope.launch { graph.auth.refresh() }
        lifecycleScope.launch {
            graph.auth.state.collectLatest { s ->
                val block = (s as? AuthState.SignedIn)?.session?.me?.screen?.block ?: true
                if (block) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        setContent {
            val theme by graph.prefs.themeChoice.collectAsStateWithLifecycle(initialValue = ThemeChoice.Dark)
            val dark = isDark(theme)
            // The clock and battery icons follow the app's own theme, which can differ from the phone's.
            DisposableEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
                onDispose {}
            }
            ArchstoneTheme(dark = dark) {
                // Large text (Display & text size) covers sign-in and onboarding too, not only the app's screens.
                LargeTextScope {
                    AppRoot(graph, theme, pendingLink, consumeLink = { pendingLink.value = null }, onRoute = { currentRoute = it })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeLink(intent)
    }

    /**
     * A tapped notification carries the CRM link it is about (only the CRM's own paths). "Call now" on a new-lead
     * alert hands the lead id over in-process ([PendingCallNow], set only by the non-exported AlertActivity): the
     * lead opens and its call check starts ("Call anyway?" when someone else is on it).
     *
     * This activity is exported (the launcher), so its extras can come from any app: they may only navigate. A
     * call-now extra is ignored and an `open=` action (call / follow-up / visit) is stripped from the link.
     */
    private fun takeLink(intent: Intent?) {
        intent?.removeExtra(AlertActivity.EXTRA_CALL_NOW)
        val callNow = PendingCallNow.take()
        if (callNow > 0) {
            intent?.removeExtra(ArchstoneMessagingService.EXTRA_LINK)
            pendingLink.value = "/leads/$callNow?open=call"
            return
        }
        val link = Links.withoutActions(Links.safe(intent?.getStringExtra(ArchstoneMessagingService.EXTRA_LINK))) ?: return
        intent?.removeExtra(ArchstoneMessagingService.EXTRA_LINK)
        pendingLink.value = link
    }

    override fun onResume() {
        super.onResume()
        AppVisibility.visible = true
        if (graph.auth.state.value is AuthState.SignedIn) {
            graph.registerForPush()
            lifecycleScope.launch { graph.auth.refresh() }
        }
    }

    override fun onPause() {
        AppVisibility.visible = false
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        watchCapture()
    }

    override fun onStop() {
        unwatchCapture()
        super.onStop()
    }

    private fun report(kind: String) {
        if (graph.auth.state.value !is AuthState.SignedIn) return
        val screen = currentRoute.take(200)
        graph.scope.launch { call { graph.client.api.screenCapture(ScreenCapture(kind, screen)) } }
    }

    /** Android 14+: a screenshot was taken; Android 15+: the screen is being recorded. Reported to the CRM. */
    private fun watchCapture() {
        if (Build.VERSION.SDK_INT >= 34) runCatching {
            val cb = android.app.Activity.ScreenCaptureCallback { report("screenshot") }
            registerScreenCaptureCallback(mainExecutor, cb)
            captureCallback = cb
        }
        if (Build.VERSION.SDK_INT >= 35) runCatching {
            val cb = java.util.function.Consumer<Int> { state -> if (state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) report("recording") }
            val initial = windowManager.addScreenRecordingCallback(mainExecutor, cb)
            recordingCallback = cb
            if (initial == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) report("recording")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun unwatchCapture() {
        if (Build.VERSION.SDK_INT >= 34) runCatching {
            (captureCallback as? android.app.Activity.ScreenCaptureCallback)?.let { unregisterScreenCaptureCallback(it) }
        }
        if (Build.VERSION.SDK_INT >= 35) runCatching {
            (recordingCallback as? java.util.function.Consumer<Int>)?.let { windowManager.removeScreenRecordingCallback(it) }
        }
        captureCallback = null
        recordingCallback = null
    }
}

