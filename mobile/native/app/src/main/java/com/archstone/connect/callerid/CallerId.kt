package com.archstone.connect.callerid

import android.animation.TimeInterpolator
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.Call
import android.telecom.CallScreeningService
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.res.ResourcesCompat
import com.archstone.connect.AppVisibility
import com.archstone.connect.ArchstoneApplication
import com.archstone.connect.MainActivity
import com.archstone.connect.R
import com.archstone.connect.data.Domain
import com.archstone.connect.data.LeadSummary
import com.archstone.connect.data.call
import com.archstone.connect.push.ArchstoneMessagingService
import com.archstone.connect.ui.leads.Leads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale

/*
 * The caller card (3.0): when a CRM lead calls this phone (or is called from it), a card with who it is, their
 * stage, heat and last note drops in over whatever is on screen, like a caller-ID app. Optionally the phone says
 * "Rohan Mehta, hot lead, calling".
 *
 * - Android hands us the number through [CallerIdService], a CallScreeningService. The person makes Archstone the
 *   phone's "caller ID app" once (Me > Caller card); the service never blocks, rejects or silences a call.
 * - Only numbers that are leads in the CRM get a card. Personal calls show nothing and are not stored.
 * - The number is looked up with the signed-in session (GET /api/leads?q=), the same search as the Leads screen,
 *   so a person only ever sees leads they may see. The last answers are kept on the phone for offline calls and
 *   wiped at sign-out.
 * - The card is a floating window when "Display over other apps" is allowed, else a heads-up notification.
 */

/** What the card shows about a caller. */
data class CallerInfo(
    val leadId: Long,
    val name: String,
    val stage: String,
    val temperature: String?,
    val score: Int?,
    val facts: String,
    val note: String?,
) {
    fun toJson(): String = JSONObject().apply {
        put("id", leadId); put("name", name); put("stage", stage); put("temp", temperature ?: ""); put("score", score ?: -1)
        put("facts", facts); put("note", note ?: "")
    }.toString()

    companion object {
        fun fromJson(s: String): CallerInfo? = runCatching {
            val o = JSONObject(s)
            CallerInfo(
                o.getLong("id"), o.getString("name"), o.optString("stage"), o.optString("temp").ifBlank { null },
                o.optInt("score", -1).takeIf { it >= 0 }, o.optString("facts"), o.optString("note").ifBlank { null },
            )
        }.getOrNull()

        fun from(l: LeadSummary): CallerInfo = CallerInfo(
            leadId = l.id,
            name = l.name.ifBlank { "Lead ${l.id}" },
            stage = l.stage,
            temperature = l.temperature?.ifBlank { null },
            score = l.score,
            facts = listOfNotNull(
                l.configuration?.takeIf { it.isNotBlank() }, Domain.lakhs(l.budgetLakhs), l.projectName?.takeIf { it.isNotBlank() },
            ).joinToString(" · "),
            note = l.lastComment?.takeIf { it.isNotBlank() }?.let { c -> (l.lastActor?.let { "$it: " } ?: "") + c },
        )
    }
}

/** The person's caller-card switches, and the small offline cache. Plain SharedPreferences: read from a service. */
object CallerPrefs {
    private const val MAX_CACHE = 300
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("caller-card", Context.MODE_PRIVATE)
    private fun cache(c: Context) = c.applicationContext.getSharedPreferences("caller-card-cache", Context.MODE_PRIVATE)

    fun cardOn(c: Context): Boolean = p(c).getBoolean("card", true)
    fun setCard(c: Context, on: Boolean) = p(c).edit().putBoolean("card", on).apply()
    /** Saying the caller aloud is off until the person turns it on. */
    fun speakOn(c: Context): Boolean = p(c).getBoolean("speak", false)
    fun setSpeak(c: Context, on: Boolean) = p(c).edit().putBoolean("speak", on).apply()
    /** The admin's "Say customer names aloud" (AI settings), remembered when the voice settings load. */
    // Off until the admin's choice has been read, and again after sign-out.
    fun speakNames(c: Context): Boolean = p(c).getBoolean("names", false)
    fun rememberSpeakNames(c: Context, on: Boolean) = p(c).edit().putBoolean("names", on).apply()

    fun cached(c: Context, key: String): CallerInfo? = cache(c).getString(key, null)?.let(CallerInfo::fromJson)
    fun put(c: Context, key: String, info: CallerInfo?) {
        val prefs = cache(c)
        if (info == null) { prefs.edit().remove(key).apply(); return }
        if (prefs.all.size > MAX_CACHE) prefs.edit().clear().apply()
        prefs.edit().putString(key, info.toJson()).apply()
    }
    /** Sign-out: no customer names stay on the phone. */
    /** Bumped at sign-out so a lookup still in flight cannot show or store a customer. */
    @Volatile var epoch = 0
        private set
    fun clearCache(c: Context) {
        epoch++
        cache(c).edit().clear().apply()
        p(c).edit().remove("names").apply()
    }
}

object CallerLookup {
    /** The last ten digits: "+91 98201 45123", "098201 45123" and "9820145123" are the same caller. */
    fun key(number: String?): String? = number?.filter(Char::isDigit)?.takeIf { it.length >= 8 }?.takeLast(10)

    /** The lead with this number, or null (not a lead, or no answer and nothing cached). */
    suspend fun find(context: Context, key: String): CallerInfo? {
        val epoch = CallerPrefs.epoch
        val app = context.applicationContext as? ArchstoneApplication ?: return null
        val page = withTimeoutOrNull(3_000) {
            call { Leads.api(app.graph.client).leads(mapOf("q" to key)) }.getOrNull()
        } ?: return CallerPrefs.cached(context, key)
        val lead = page.leads.firstOrNull { (it.phone ?: "").filter(Char::isDigit).endsWith(key) }
        val info = lead?.let(CallerInfo::from)
        if (epoch == CallerPrefs.epoch) CallerPrefs.put(context, key, info)
        return info
    }
}

/** Says "Rohan Mehta, hot lead, calling" over the ringtone, only when ringing out loud. */
object CallerVoice {
    private var tts: TextToSpeech? = null

    fun words(info: CallerInfo, names: Boolean): String {
        val heat = when (info.temperature) { "Hot" -> "hot lead"; "Warm" -> "warm lead"; "Cold" -> "cold lead"; else -> "lead" }
        return if (names) "${info.name}, $heat, calling" else "A $heat is calling"
    }

    fun say(context: Context, info: CallerInfo) {
        if (!CallerPrefs.speakOn(context)) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm != null && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) return // Do not disturb
        val text = words(info, CallerPrefs.speakNames(context))
        stop()
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            val t = engine ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) { t.shutdown(); return@TextToSpeech }
            t.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            runCatching { t.language = Locale("en", "IN") }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { done(t) }
                override fun onStop(id: String?, interrupted: Boolean) { done(t) }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { done(t) }
            })
            if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "caller-card") != TextToSpeech.SUCCESS) done(t)
        }
        tts = engine
        // No engine on the phone, or it never answers: let it go.
        val e = engine
        Handler(Looper.getMainLooper()).postDelayed({ if (tts === e) stop() }, 8_000)
    }

    fun stop() { tts?.let { runCatching { it.shutdown() } }; tts = null }
    private fun done(t: TextToSpeech) { runCatching { t.shutdown() }; if (tts === t) tts = null }
}

/** Shows and hides the card. Everything here runs on the main thread. */
object CallerCard {
    private const val CHANNEL = "caller_card"
    private const val NOTE_ID = 7301
    private const val SHOW_MS = 20_000L
    /** Past this, the call has likely been answered: the name is not said over it. */
    private const val SPEAK_WITHIN_MS = 2_500L
    private val main = Handler(Looper.getMainLooper())
    private var shown: View? = null
    private val hideLater = Runnable { shownContext?.let { hide(it) } }
    private var shownContext: Context? = null

    /** Whether the phone lets Archstone act as its caller ID app (Android 10+). */
    fun isCallerIdApp(c: Context): Boolean =
        Build.VERSION.SDK_INT >= 29 && c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true

    /** The system's "Set Archstone as your caller ID app?" prompt, or null when it can't be asked. */
    fun callerIdRequest(c: Context): Intent? {
        if (Build.VERSION.SDK_INT < 29) return null
        val rm = c.getSystemService(RoleManager::class.java) ?: return null
        return if (rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING) else null
    }

    fun canFloat(c: Context): Boolean = Settings.canDrawOverlays(c)
    fun floatSettings(c: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** A call started or is ringing: look the number up and show the card if it's a lead. */
    fun onCall(context: Context, number: String?, incoming: Boolean) {
        val app = context.applicationContext as? ArchstoneApplication ?: return
        if (!CallerPrefs.cardOn(app)) return
        // Calls placed from inside the app already show the lead on screen.
        if (!incoming && AppVisibility.visible) return
        val key = CallerLookup.key(number) ?: return
        app.graph.scope.launch {
            val epoch = CallerPrefs.epoch
            val started = android.os.SystemClock.elapsedRealtime()
            val early = CallerPrefs.cached(app, key)
            if (early != null) withContext(Dispatchers.Main) { show(app, early, incoming, animate = true) }
            val info = CallerLookup.find(app, key)
            withContext(Dispatchers.Main) {
                if (epoch != CallerPrefs.epoch) { hide(app); return@withContext }
                when {
                    info != null && info != early -> show(app, info, incoming, animate = early == null)
                    info == null && early != null -> hide(app)
                }
                val said = info ?: early
                if (said != null && incoming && android.os.SystemClock.elapsedRealtime() - started < SPEAK_WITHIN_MS) CallerVoice.say(app, said)
            }
        }
    }

    fun show(c: Context, info: CallerInfo, incoming: Boolean, animate: Boolean) {
        if (!canFloat(c)) { notify(c, info, incoming); return }
        val wm = c.getSystemService(WindowManager::class.java) ?: return
        removeView(wm)
        val view = build(c, info, incoming)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP; y = dp(c, 36) }
        runCatching { wm.addView(view, params) }.onFailure { notify(c, info, incoming); return }
        shown = view; shownContext = c.applicationContext
        if (animate && !animationsOff(c)) {
            view.alpha = 0f; view.translationY = -dp(c, 140).toFloat(); view.scaleX = 0.95f; view.scaleY = 0.95f
            view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(420)
                .setInterpolator(OvershootInterpolator(1.1f) as TimeInterpolator).start()
        }
        main.removeCallbacks(hideLater); main.postDelayed(hideLater, SHOW_MS)
    }

    fun hide(c: Context) {
        CallerVoice.stop()
        main.removeCallbacks(hideLater)
        c.getSystemService(WindowManager::class.java)?.let(::removeView)
        c.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID)
    }

    private fun removeView(wm: WindowManager) {
        shown?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        shown = null
    }

    private fun openLead(c: Context, id: Long): Intent = Intent(c, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(ArchstoneMessagingService.EXTRA_LINK, "/leads/$id")
    }

    /** Without "Display over other apps": a heads-up notification with the same facts. */
    private fun notify(c: Context, info: CallerInfo, incoming: Boolean) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Caller card", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Who a CRM lead is when they call"; setSound(null, null); enableVibration(false)
        })
        val tap = PendingIntent.getActivity(c, NOTE_ID, openLead(c, info.leadId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val heat = heatLine(info)
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle((if (incoming) "Calling: " else "On the phone with ") + info.name)
            .setContentText(listOf(heat, info.stage, info.facts).filter { it.isNotBlank() }.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                listOf(listOf(heat, info.stage).filter { it.isNotBlank() }.joinToString(" · "), info.facts, info.note.orEmpty())
                    .filter { it.isNotBlank() }.joinToString("\n"),
            ))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(SHOW_MS).setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(NOTE_ID, n) }
    }

    private fun heatLine(info: CallerInfo): String = when (info.temperature) {
        "Hot" -> "Hot" + (info.score?.let { " · heat $it" } ?: "")
        null -> ""
        else -> info.temperature
    }

    // ---------- the floating card (plain views: it lives outside the app's window) ----------

    private val INK = 0xFFECEEF1.toInt()
    private val MUTED = 0xFFA3A9B4.toInt()
    private val CORAL = 0xFFF0643C.toInt()

    private fun build(c: Context, info: CallerInfo, incoming: Boolean): View {
        val font = runCatching { ResourcesCompat.getFont(c, R.font.jakarta) }.getOrNull() ?: Typeface.DEFAULT
        val bold = Typeface.create(font, Typeface.BOLD)
        fun text(s: String, sp: Float, color: Int, face: Typeface = font, lines: Int = 1) = TextView(c).apply {
            text = s; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); typeface = face
            maxLines = lines; ellipsize = TextUtils.TruncateAt.END
        }
        fun round(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
            setColor(color); cornerRadius = dp(c, radius).toFloat(); stroke?.let { setStroke(dp(c, 1), it) }
        }
        fun chip(s: String, bg: Int, fg: Int, icon: Int? = null) = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = round(bg, 12); setPadding(dp(c, 9), dp(c, 4), dp(c, 10), dp(c, 4))
            if (icon != null) addView(ImageView(c).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(c, 15), dp(c, 15)).apply { marginEnd = dp(c, 4) })
            if (s.isNotEmpty()) addView(text(s, 12f, fg, bold))
        }

        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = round(0xFF1D2027.toInt(), 26, 0xFF3A3F49.toInt())
            elevation = dp(c, 14).toFloat()
            setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 16))
        }
        // Header: where this comes from, and a close button.
        card.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(text("Archstone Connect · " + if (incoming) "Incoming call" else "Calling", 12f, MUTED), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text("✕", 17f, MUTED).apply {
                contentDescription = "Close"; gravity = Gravity.CENTER; minWidth = dp(c, 44); minHeight = dp(c, 44)
                setOnClickListener { hide(c) }
            })
        })
        // Who: initials, name, stage.
        card.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val initials = info.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }.ifBlank { "?" }
            addView(text(initials, 19f, 0xFFFFFFFF.toInt(), bold).apply {
                gravity = Gravity.CENTER; background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (info.temperature == "Hot") CORAL else 0xFF2A2E36.toInt()) }
            }, LinearLayout.LayoutParams(dp(c, 54), dp(c, 54)).apply { marginEnd = dp(c, 14) })
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(info.name, 21f, INK, bold))
                if (info.stage.isNotBlank()) addView(text(info.stage, 13f, MUTED))
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 2) })
        // Heat and facts.
        val chips = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        when (info.temperature) {
            "Hot" -> chips.addView(chip(info.score?.toString() ?: "", 0x29F0643C, 0xFFFF8A6E.toInt(), R.drawable.ic_fire).apply {
                contentDescription = "Hot lead" + (info.score?.let { ", heat $it" } ?: "")
            })
            null -> Unit
            else -> chips.addView(chip(info.temperature, 0xFF2A2E36.toInt(), INK))
        }
        if (info.facts.isNotBlank()) chips.addView(
            chip(info.facts, 0xFF2A2E36.toInt(), INK),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = if (chips.childCount > 0) dp(c, 6) else 0 },
        )
        if (chips.childCount > 0) card.addView(chips, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 12) })
        // Last note: what was said last time.
        info.note?.let { note ->
            card.addView(text(note, 13.5f, 0xFFD4D5D8.toInt(), lines = 2).apply {
                background = round(0xFF23272F.toInt(), 16); setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 12) })
        }
        // Open the lead in the app.
        card.addView(text("Open lead", 15f, 0xFFFFFFFF.toInt(), bold).apply {
            gravity = Gravity.CENTER; minHeight = dp(c, 48)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFFB5561F.toInt(), 0xFF8E5B4C.toInt())).apply { cornerRadius = dp(c, 18).toFloat() }
            setOnClickListener { hide(c); runCatching { c.startActivity(openLead(c, info.leadId)) } }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 14) })

        return LinearLayout(c).apply {
            setPadding(dp(c, 12), 0, dp(c, 12), 0)
            addView(card, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()
    private fun animationsOff(c: Context): Boolean =
        runCatching { Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
}

/**
 * Android's hook for caller-ID apps. It lets every call through untouched and only reads the number for the card.
 */
@RequiresApi(29)
class CallerIdService : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        // Always allow: never blocks, rejects, silences or hides a call.
        respondToCall(details, CallResponse.Builder().build())
        val incoming = details.callDirection == Call.Details.DIRECTION_INCOMING
        // A failure here must never take the phone app down during a call.
        runCatching { CallerCard.onCall(applicationContext, details.handle?.schemeSpecificPart, incoming) }
    }
}
