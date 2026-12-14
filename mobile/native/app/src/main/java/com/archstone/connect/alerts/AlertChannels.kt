package com.archstone.connect.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.archstone.connect.R

/** Which alert a channel is for. */
enum class ChannelKind { Lead, FollowUp, Quiet }

/**
 * One notification channel, as plain data so the rules can be unit-tested. Android never lets an app change a
 * channel's sound, vibration or Do Not Disturb setting once made, so those are part of the id: a new choice makes a
 * new channel and the old one is deleted.
 */
data class ChannelSpec(
    val id: String,
    val kind: ChannelKind,
    val name: String,
    val description: String,
    val importance: Int,
    /** The built-in sound key (res/raw/crm_<key>.wav), or null for a silent channel. */
    val sound: String?,
    /** Played on the ALARM audio stream (rings with the alarm volume, also when the ringer is on vibrate). */
    val alarmUsage: Boolean,
    val vibration: LongArray?,
    val bypassDnd: Boolean,
    val lockScreen: Int,
) {
    override fun equals(other: Any?) = other is ChannelSpec && other.id == id
    override fun hashCode() = id.hashCode()
}

object AlertChannels {
    const val LEAD_PREFIX = "lead_urgent_v3_"
    const val FOLLOW_UP_PREFIX = "followup_due_v3_"
    const val QUIET = "alerts_quiet_v3"

    /** Long, strong buzzes like an incoming call. */
    val STRONG_VIBRATION = longArrayOf(0, 900, 400, 900, 400, 900, 1200)

    fun leadSpec(s: AlertSettings, dndGranted: Boolean) = spec(ChannelKind.Lead, s.leadSound, s.vibrate, dndGranted)
    fun followUpSpec(s: AlertSettings, dndGranted: Boolean) = spec(ChannelKind.FollowUp, s.followUpSound, s.vibrate, dndGranted)

    val quietSpec = ChannelSpec(
        id = QUIET, kind = ChannelKind.Quiet, name = "Alerts during quiet hours",
        description = "New leads and follow-ups that arrive during your quiet hours, without sound.",
        importance = NotificationManager.IMPORTANCE_DEFAULT, sound = null, alarmUsage = false, vibration = null,
        bypassDnd = false, lockScreen = NotificationCompat.VISIBILITY_PRIVATE,
    )

    private fun spec(kind: ChannelKind, sound: String, vibrate: Boolean, dnd: Boolean): ChannelSpec {
        val key = AlertSounds.valid(sound, if (kind == ChannelKind.Lead) AlertSounds.DEFAULT_LEAD else AlertSounds.DEFAULT_FOLLOW_UP)
        val prefix = if (kind == ChannelKind.Lead) LEAD_PREFIX else FOLLOW_UP_PREFIX
        return ChannelSpec(
            id = prefix + key + (if (vibrate) "_v" else "_n") + (if (dnd) "_d" else "_n"),
            kind = kind,
            name = if (kind == ChannelKind.Lead) "New lead — urgent" else "Follow-up due",
            description = if (kind == ChannelKind.Lead) "Rings like an incoming call when a new lead is given to you."
            else "Rings before and when a follow-up is due.",
            importance = NotificationManager.IMPORTANCE_HIGH,
            sound = key,
            alarmUsage = true,
            vibration = if (vibrate) STRONG_VIBRATION else null,
            // Only asked for when the person allowed "Do Not Disturb" access; Android ignores it otherwise.
            bypassDnd = dnd,
            // The lock screen shows the public version (no customer details); see AlertNotifier.
            lockScreen = NotificationCompat.VISIBILITY_PRIVATE,
        )
    }

    /** The channels to have for these settings. */
    fun specs(s: AlertSettings, dndGranted: Boolean) = listOf(leadSpec(s, dndGranted), followUpSpec(s, dndGranted), quietSpec)

    /** Channel ids of ours that are no longer wanted (an older sound or setting). */
    fun stale(existing: List<String>, wanted: List<ChannelSpec>): List<String> {
        val keep = wanted.map { it.id }.toSet()
        return existing.filter { (it.startsWith(LEAD_PREFIX) || it.startsWith(FOLLOW_UP_PREFIX)) && it !in keep }
    }

    fun soundUri(context: Context, key: String): Uri =
        Uri.parse("android.resource://${context.packageName}/${rawSound(key)}")

    fun rawSound(key: String): Int = when (key) {
        "chime" -> R.raw.crm_chime
        "bell" -> R.raw.crm_bell
        "pop" -> R.raw.crm_pop
        "visit" -> R.raw.crm_visit
        "knock" -> R.raw.crm_knock
        "success" -> R.raw.crm_success
        "glow" -> R.raw.crm_glow
        else -> R.raw.crm_ping
    }

    private fun nameRes(kind: ChannelKind) = when (kind) {
        ChannelKind.Lead -> R.string.alerts_channel_lead
        ChannelKind.FollowUp -> R.string.alerts_channel_follow_up
        ChannelKind.Quiet -> R.string.alerts_channel_quiet
    }

    fun dndGranted(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

    /** Makes sure the channels for the current settings exist; returns the lead and follow-up channel ids. */
    fun ensure(context: Context, s: AlertSettings = AlertSettingsStore(context).load()): Pair<String, String> {
        val dnd = dndGranted(context)
        val wanted = specs(s, dnd)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return wanted[0].id to wanted[1].id
        runCatching {
            wanted.forEach { nm.createNotificationChannel(build(context, it)) }
            stale(nm.notificationChannels.map { it.id }, wanted).forEach { nm.deleteNotificationChannel(it) }
        }
        return wanted[0].id to wanted[1].id
    }

    private fun build(context: Context, spec: ChannelSpec) = NotificationChannel(spec.id, context.getString(nameRes(spec.kind)), spec.importance).apply {
        description = spec.description
        lockscreenVisibility = spec.lockScreen
        if (spec.sound != null) {
            setSound(
                soundUri(context, spec.sound),
                AudioAttributes.Builder()
                    .setUsage(if (spec.alarmUsage) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
        } else setSound(null, null)
        if (spec.vibration != null) { enableVibration(true); vibrationPattern = spec.vibration } else enableVibration(false)
        enableLights(spec.kind != ChannelKind.Quiet)
        if (spec.kind != ChannelKind.Quiet) lightColor = if (spec.kind == ChannelKind.Lead) Color.RED else Color.YELLOW
        if (spec.bypassDnd) setBypassDnd(true)
    }
}
