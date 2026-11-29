package com.archstone.callsync

import android.content.Context
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton

/** Small helpers for building the screens. */
object Ui {
    fun dp(context: Context, value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    /**
     * The admin's screenshot switch: when on, screenshots and screen recordings of this app come out black
     * and the recent-apps preview is hidden (Android's own FLAG_SECURE). On until the CRM says otherwise.
     */
    fun protect(activity: android.app.Activity) {
        val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (Store(activity).policy.screenBlock) activity.window.setFlags(flag, flag) else activity.window.clearFlags(flag)
        // One watcher for every screen of the app, set up once.
        if (!watching) { watching = true; activity.application.registerActivityLifecycleCallbacks(CaptureWatch) }
    }
    private var watching = false

    /** Keeps the screen clear of the status bar, the navigation bar and the keyboard. */
    fun fitSystemBars(root: View) {
        val left = root.paddingLeft; val top = root.paddingTop; val right = root.paddingRight; val bottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.updatePadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    fun text(context: Context, value: CharSequence, style: Int = R.style.Body, topDp: Int = 0): TextView = TextView(context).apply {
        setTextAppearance(style)
        text = value
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, topDp) }
    }

    fun coloured(context: Context, value: CharSequence, colour: Int, topDp: Int = 0): TextView =
        text(context, value, R.style.Body, topDp).apply { setTextColor(ContextCompat.getColor(context, colour)) }

    fun button(context: Context, label: String, outlined: Boolean = false, topDp: Int = 8, onClick: () -> Unit): MaterialButton {
        val style = if (outlined) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle
        return MaterialButton(context, null, style).apply {
            text = label
            isAllCaps = false
            minHeight = dp(context, 48)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, topDp) }
            setOnClickListener { onClick() }
        }
    }

    /** "5 minutes ago", or the given words when it never happened. */
    fun ago(ms: Long, never: String = "never"): String =
        if (ms <= 0) never else DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
}
