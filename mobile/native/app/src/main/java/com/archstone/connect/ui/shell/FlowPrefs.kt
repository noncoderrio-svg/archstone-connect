package com.archstone.connect.ui.shell

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.flowStore by preferencesDataStore(name = "archstone-flow")

/**
 * This phone's choices for the app's flow (no secrets): the first-run tour and the large-text option.
 * One instance per process: DataStore allows a single active instance per file.
 */
class FlowPrefs private constructor(private val context: Context) {
    private val tour = booleanPreferencesKey("tour_seen")
    private val large = booleanPreferencesKey("large_text")

    val tourSeen: Flow<Boolean> = context.flowStore.data.map { it[tour] ?: false }
    suspend fun markTourSeen() = context.flowStore.edit { it[tour] = true }

    /** Bigger text everywhere in the app, on top of the phone's own font size. */
    val largeText: Flow<Boolean> = context.flowStore.data.map { it[large] ?: false }
    suspend fun setLargeText(on: Boolean) = context.flowStore.edit { it[large] = on }

    companion object {
        /** How much bigger "Large text" makes everything that is text (layout stays the same). */
        const val LARGE_TEXT_SCALE = 1.18f

        @Volatile private var instance: FlowPrefs? = null
        fun get(context: Context): FlowPrefs = instance ?: synchronized(this) {
            instance ?: FlowPrefs(context.applicationContext).also { instance = it }
        }
    }
}

/** Whether "Large text" is on for the content below (read by screens that want to loosen tight layouts). */
val LocalLargeText = staticCompositionLocalOf { false }

/** The font scale to use: the phone's own, times [FlowPrefs.LARGE_TEXT_SCALE] when large text is on. */
fun scaledFont(systemScale: Float, large: Boolean): Float = if (large) systemScale * FlowPrefs.LARGE_TEXT_SCALE else systemScale

/**
 * Applies the large-text option to [content]. Wrap the whole app in this (MainActivity, around AppRoot) so sign-in
 * and every screen follow it; the Shell also wraps itself, which is harmless when nested (the flag is read once).
 */
@Composable
fun LargeTextScope(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { FlowPrefs.get(context) }
    val large by prefs.largeText.collectAsStateWithLifecycle(initialValue = false)
    if (LocalLargeText.current == large) return content()
    val d = LocalDensity.current
    val base = if (LocalLargeText.current) d.fontScale / FlowPrefs.LARGE_TEXT_SCALE else d.fontScale
    CompositionLocalProvider(LocalDensity provides Density(d.density, scaledFont(base, large)), LocalLargeText provides large) { content() }
}
