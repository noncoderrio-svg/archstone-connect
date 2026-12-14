package com.archstone.connect.alerts

import android.content.Context
import java.time.Instant
import java.time.ZoneId

/** How loud the strong alerts are. Strong = the ring repeats until tapped (up to 60 s); normal = it rings once. */
enum class Loudness(val key: String, val label: String) {
    Normal("normal", "Normal"), Strong("strong", "Strong");

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Strong }
}

/**
 * The person's own alert settings on this phone (Alerts screen). Sound keys are the CRM's built-in sound keys
 * (shared/sounds.ts BUILTIN_SOUNDS); an uploaded CRM sound can't be a channel sound, so the ring then uses the
 * built-in default for that alert.
 */
data class AlertSettings(
    val loudness: Loudness = Loudness.Strong,
    val leadSound: String = AlertSounds.DEFAULT_LEAD,
    val followUpSound: String = AlertSounds.DEFAULT_FOLLOW_UP,
    val vibrate: Boolean = true,
    /** Ring like an incoming call (full screen, also on the lock screen) for new leads and due follow-ups. */
    val fullScreen: Boolean = true,
    /** Minutes before a follow-up is due for the early reminder; 0 = none. */
    val minutesBefore: Int = 5,
    /** An alarm at the due time itself. */
    val atDueTime: Boolean = true,
    val quietEnabled: Boolean = false,
    /** Minutes after local midnight. Quiet hours may run past midnight (21:00 to 08:00). */
    val quietStart: Int = 21 * 60,
    val quietEnd: Int = 8 * 60,
    /** During quiet hours, still ring for leads marked hot. */
    val hotRingsInQuiet: Boolean = true,
    /** Show the customer's name on the lock screen. Off by default; the phone number is never shown there. */
    val nameOnLockScreen: Boolean = false,
) {
    val insistent get() = loudness == Loudness.Strong

    companion object {
        val BEFORE_CHOICES = listOf(0, 5, 10, 15, 30)
    }
}

/** Quiet hours in the phone's own time zone (India time for this CRM; there is no daylight saving there). */
object QuietHours {
    fun minuteOfDay(now: Instant, zone: ZoneId): Int = now.atZone(zone).let { it.hour * 60 + it.minute }

    fun isQuiet(s: AlertSettings, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!s.quietEnabled || s.quietStart == s.quietEnd) return false
        val m = minuteOfDay(now, zone)
        return if (s.quietStart < s.quietEnd) m >= s.quietStart && m < s.quietEnd else m >= s.quietStart || m < s.quietEnd
    }

    /** Whether an alert should ring (sound, full screen) or arrive quietly. */
    fun shouldRing(s: AlertSettings, now: Instant, hot: Boolean, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        !isQuiet(s, now, zone) || (hot && s.hotRingsInQuiet)

    fun label(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        val ap = if (h < 12) "am" else "pm"
        return if (m == 0) "$h12 $ap" else "$h12:${m.toString().padStart(2, '0')} $ap"
    }
}

/** The CRM's built-in sounds that can ring as an alarm (res/raw/crm_*.wav). */
object AlertSounds {
    const val DEFAULT_LEAD = "chime"
    const val DEFAULT_FOLLOW_UP = "bell"
    val BUILTIN = linkedMapOf(
        "chime" to "New lead chime", "bell" to "Reminder bell", "ping" to "Soft ping", "pop" to "Message pop",
        "visit" to "Visit tone", "knock" to "Approval knock", "success" to "Success celebration", "glow" to "Gentle glow",
    )

    fun valid(key: String?, fallback: String) = key?.takeIf { it in BUILTIN } ?: fallback

    /** A CRM choice ("builtin:chime", "upload:3", "none") as the built-in key the alarm channel can ring. */
    fun fromChoice(choice: String?, fallback: String): String =
        if (choice != null && choice.startsWith("builtin:")) valid(choice.removePrefix("builtin:"), fallback) else fallback
}

/** Saves [AlertSettings] in the app's private preferences (read by receivers too, so plain SharedPreferences). */
class AlertSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): AlertSettings = AlertSettings(
        loudness = Loudness.of(prefs.getString("loudness", null)),
        leadSound = AlertSounds.valid(prefs.getString("lead_sound", null), AlertSounds.DEFAULT_LEAD),
        followUpSound = AlertSounds.valid(prefs.getString("follow_up_sound", null), AlertSounds.DEFAULT_FOLLOW_UP),
        vibrate = prefs.getBoolean("vibrate", true),
        fullScreen = prefs.getBoolean("full_screen", true),
        minutesBefore = prefs.getInt("minutes_before", 5).coerceIn(0, 120),
        atDueTime = prefs.getBoolean("at_due", true),
        quietEnabled = prefs.getBoolean("quiet", false),
        quietStart = prefs.getInt("quiet_start", 21 * 60).coerceIn(0, 1439),
        quietEnd = prefs.getInt("quiet_end", 8 * 60).coerceIn(0, 1439),
        hotRingsInQuiet = prefs.getBoolean("hot_in_quiet", true),
        nameOnLockScreen = prefs.getBoolean("name_on_lock", false),
    )

    fun save(s: AlertSettings) {
        prefs.edit()
            .putString("loudness", s.loudness.key)
            .putString("lead_sound", s.leadSound)
            .putString("follow_up_sound", s.followUpSound)
            .putBoolean("vibrate", s.vibrate)
            .putBoolean("full_screen", s.fullScreen)
            .putInt("minutes_before", s.minutesBefore)
            .putBoolean("at_due", s.atDueTime)
            .putBoolean("quiet", s.quietEnabled)
            .putInt("quiet_start", s.quietStart)
            .putInt("quiet_end", s.quietEnd)
            .putBoolean("hot_in_quiet", s.hotRingsInQuiet)
            .putBoolean("name_on_lock", s.nameOnLockScreen)
            .apply()
    }

    /** "I've switched on autostart" for phones where Android can't tell (Xiaomi, Oppo, Vivo, Realme...). */
    var autostartConfirmed: Boolean
        get() = prefs.getBoolean("autostart_ok", false)
        set(v) { prefs.edit().putBoolean("autostart_ok", v).apply() }

    /** When a lead last rang, so a push and a local alarm for the same lead don't ring twice within minutes. */
    fun lastRing(key: String): Long = prefs.getLong("ring_$key", 0L)
    fun markRing(key: String, at: Long) { prefs.edit().putLong("ring_$key", at).apply() }

    companion object { const val PREFS = "archstone-alerts" }
}
