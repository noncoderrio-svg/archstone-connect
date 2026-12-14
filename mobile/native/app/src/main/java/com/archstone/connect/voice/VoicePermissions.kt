package com.archstone.connect.voice

/**
 * What the assistant's voice capture (section E) needs from Android, for the integrator to wire into the permission
 * onboarding and the manifest. Only the microphone is asked at run time, and it is already the onboarding's
 * "Microphone" line (its wording is the owner's and stays as it is). The others are install-time permissions.
 */
object VoicePermissions {
    data class Need(
        val permission: String,
        /** Asked on screen (true) or granted at install (false). */
        val runtime: Boolean,
        /** The highest Android version that needs it, or null for all. */
        val maxSdk: Int? = null,
        val why: String,
    )

    const val RECORD_AUDIO = "android.permission.RECORD_AUDIO"
    const val MODIFY_AUDIO_SETTINGS = "android.permission.MODIFY_AUDIO_SETTINGS"
    const val BLUETOOTH = "android.permission.BLUETOOTH"

    /** The onboarding line (already present in PermissionCatalog as PermKey.Microphone). */
    val onboarding: List<Need> = listOf(
        Need(
            RECORD_AUDIO, runtime = true,
            why = "Ask the AI assistant by voice and say 'Hey CRM'. Only used when you tap the mic or turn on Hey CRM.",
        ),
    )

    /** Manifest-only permissions. */
    val manifest: List<Need> = listOf(
        Need(RECORD_AUDIO, runtime = true, why = "The assistant's microphone (already declared)."),
        Need(MODIFY_AUDIO_SETTINGS, runtime = false, why = "Use a Bluetooth headset's mic (setCommunicationDevice / SCO) (already declared)."),
        Need(BLUETOOTH, runtime = false, maxSdk = 30, why = "startBluetoothSco on Android 8 to 11 (install-time, no prompt)."),
    )
}
