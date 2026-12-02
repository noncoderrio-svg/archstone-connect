package com.archstone.callsync

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import java.util.function.Consumer

/**
 * Android's own signals that someone took a screenshot of this app (Android 14 and later) or is recording
 * the screen while it shows (Android 15 and later). Each one is reported to the CRM, which tells the admins
 * who, on which phone and screen. Older Android versions give no such signal, so nothing is reported there.
 * Nothing is watched while the app is not on screen.
 */
object CaptureWatch : Application.ActivityLifecycleCallbacks {
    private val shots = HashMap<Activity, Any>()
    private val recordings = HashMap<Activity, Consumer<Int>>()

    private fun screenName(a: Activity) = when (a) {
        is MainActivity -> "Dashboard"
        is LoginActivity -> "Sign in"
        is PermissionsActivity -> "Permissions"
        is SetupWizardActivity -> "Set-up test"
        is DiagnosticsActivity -> "Diagnostics"
        else -> a.javaClass.simpleName
    }

    override fun onActivityStarted(a: Activity) {
        // Only call sync's own screens. Inside the CRM app, the CRM's screens report their own screenshots.
        if (!a.javaClass.name.startsWith("com.archstone.callsync.")) return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val cb = Activity.ScreenCaptureCallback { report(a, "screenshot") }
                a.registerScreenCaptureCallback(a.mainExecutor, cb)
                shots[a] = cb
            }
            if (Build.VERSION.SDK_INT >= 35) {
                val cb = Consumer<Int> { state -> if (state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) report(a, "recording") }
                val now = a.windowManager.addScreenRecordingCallback(a.mainExecutor, cb)
                recordings[a] = cb
                if (now == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) report(a, "recording")
            }
        } catch (e: RuntimeException) {
            // This phone refused the watch. Screenshots are still blocked; only the alert is missing.
        }
    }

    override fun onActivityStopped(a: Activity) {
        try {
            if (Build.VERSION.SDK_INT >= 34) shots.remove(a)?.let { a.unregisterScreenCaptureCallback(it as Activity.ScreenCaptureCallback) }
            if (Build.VERSION.SDK_INT >= 35) recordings.remove(a)?.let { a.windowManager.removeScreenRecordingCallback(it) }
        } catch (e: RuntimeException) { }
    }

    /** Sent in the background; a phone that is offline or signed out simply does not report. */
    private fun report(a: Activity, kind: String) {
        val context = a.applicationContext
        val screen = screenName(a)
        Thread {
            try {
                val store = Store(context)
                val token = store.token ?: return@Thread
                Api(store.server, token).screenCapture(kind, screen)
            } catch (e: Exception) { }
        }.start()
    }

    override fun onActivityCreated(a: Activity, b: Bundle?) {}
    override fun onActivityResumed(a: Activity) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {}
}
