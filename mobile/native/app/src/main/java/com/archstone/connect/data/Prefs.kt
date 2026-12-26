package com.archstone.connect.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore(name = "archstone-app")

enum class ThemeChoice { System, Light, Dark }

/** Small app settings (no secrets here: the session lives in the encrypted cookie store). */
class AppPrefs(private val context: Context) {
    private val onboarded = intPreferencesKey("permissions_onboarding_version")
    private val theme = stringPreferencesKey("theme")
    private val wake = booleanPreferencesKey("archstone.wake")
    private val muted = booleanPreferencesKey("ai-voice-muted")
    private val voiceLang = stringPreferencesKey("ai-voice-lang")

    /** Shown right after sign-in, and once after updating to 2.0. Bump [ONBOARDING_VERSION] to show it again. */
    val onboardingDone: Flow<Boolean> = context.store.data.map { (it[onboarded] ?: 0) >= ONBOARDING_VERSION }
    suspend fun markOnboardingDone() = context.store.edit { it[onboarded] = ONBOARDING_VERSION }
    suspend fun resetOnboarding() = context.store.edit { it.remove(onboarded) }

    val themeChoice: Flow<ThemeChoice> = context.store.data.map { p ->
        runCatching { ThemeChoice.valueOf(p[theme] ?: "Dark") }.getOrDefault(ThemeChoice.Dark)
    }
    suspend fun setTheme(choice: ThemeChoice) = context.store.edit { it[theme] = choice.name }

    /** "Hey CRM" switch on this phone. Off by default; only listens while the app is on screen. */
    val wakeOn: Flow<Boolean> = context.store.data.map { it[wake] ?: false }
    suspend fun setWake(on: Boolean) = context.store.edit { it[wake] = on }

    /** Read-aloud muted on this phone; null = follow the admin's "speak replies" (web 'ai-voice-muted'). */
    val voiceMuted: Flow<Boolean?> = context.store.data.map { it[muted] }
    suspend fun setVoiceMuted(on: Boolean) = context.store.edit { it[muted] = on }

    /** The language picked for voice ("en", "hi", "mr"); null = the admin's default. */
    val voiceLanguage: Flow<String?> = context.store.data.map { it[voiceLang] }
    suspend fun setVoiceLanguage(code: String) = context.store.edit { it[voiceLang] = code }

    companion object {
        // 2: phase 2-3 added strong-alert lines and the employee call-recordings step; everyone sees the list once more.
        const val ONBOARDING_VERSION = 2
    }
}
