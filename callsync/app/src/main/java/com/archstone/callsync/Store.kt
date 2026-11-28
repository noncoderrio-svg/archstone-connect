package com.archstone.callsync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Everything the app remembers. The sign-in token is encrypted with a key that lives in the
 * phone's secure hardware (Android Keystore) and never leaves it. The CRM password is never stored.
 */
class Store(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("callsync", Context.MODE_PRIVATE)

    var server: String
        get() = prefs.getString("server", null) ?: BuildConfig.DEFAULT_SERVER
        set(v) = prefs.edit().putString("server", v.trimEnd('/')).apply()

    var userName: String
        get() = prefs.getString("user_name", "") ?: ""
        set(v) = prefs.edit().putString("user_name", v).apply()

    var userId: Long
        get() = prefs.getLong("user_id", 0)
        set(v) = prefs.edit().putLong("user_id", v).apply()

    /** A random id for this installation, so the CRM can tell one phone from another. */
    val deviceKey: String
        get() = prefs.getString("device_key", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_key", it).apply() }

    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", false)
        set(v) = prefs.edit().putBoolean("wifi_only", v).apply()

    /** A folder the employee chose, for phones whose recordings the app cannot find by itself. */
    var folderUri: String?
        get() = prefs.getString("folder_uri", null)
        set(v) = prefs.edit().putString("folder_uri", v).apply()

    var lastCallSync: Long
        get() = prefs.getLong("last_call_sync", 0)
        set(v) = prefs.edit().putLong("last_call_sync", v).apply()

    var lastSyncAt: Long
        get() = prefs.getLong("last_sync_at", 0)
        set(v) = prefs.edit().putLong("last_sync_at", v).apply()

    var lastError: String
        get() = prefs.getString("last_error", "") ?: ""
        set(v) = prefs.edit().putString("last_error", v).apply()

    var waiting: Int
        get() = prefs.getInt("waiting", 0)
        set(v) = prefs.edit().putInt("waiting", v).apply()

    var uploaded: Int
        get() = prefs.getInt("uploaded", 0)
        set(v) = prefs.edit().putInt("uploaded", v).apply()

    /** What the last run saw, shown on the Diagnostics card. */
    var diagnostics: String
        get() = prefs.getString("diagnostics", "") ?: ""
        set(v) = prefs.edit().putString("diagnostics", v).apply()

    // ---------- Files already handled, so nothing is uploaded or checked twice ----------
    fun isDone(key: String) = prefs.getStringSet("done", emptySet())!!.contains(key)

    fun markDone(key: String) {
        val done = prefs.getStringSet("done", emptySet())!!.toMutableList()
        done.add(key)
        // Only recent files are ever looked at, so the oldest entries can go.
        prefs.edit().putStringSet("done", done.takeLast(3000).toSet()).apply()
        clearFailure(key)
    }

    // ---------- Failed uploads ----------
    fun failures(): JSONObject = JSONObject(prefs.getString("failures", "{}") ?: "{}")

    fun recordFailure(key: String, name: String, error: String): Int {
        val all = failures()
        val attempts = (all.optJSONObject(key)?.optInt("attempts") ?: 0) + 1
        all.put(key, JSONObject().put("name", name).put("error", error).put("attempts", attempts))
        prefs.edit().putString("failures", all.toString()).apply()
        return attempts
    }

    fun clearFailure(key: String) {
        val all = failures()
        if (all.has(key)) { all.remove(key); prefs.edit().putString("failures", all.toString()).apply() }
    }

    fun clearFailures() = prefs.edit().putString("failures", "{}").apply()

    /** The CRM refused this file for good (for example, not audio). Stop trying, but keep showing why. */
    fun markDoneKeepFailure(key: String) {
        val done = prefs.getStringSet("done", emptySet())!!.toMutableList()
        done.add(key)
        prefs.edit().putStringSet("done", done.takeLast(3000).toSet()).apply()
    }

    // ---------- The sign-in token, encrypted ----------
    var token: String?
        get() {
            val stored = prefs.getString("token", null) ?: return null
            return try {
                val bytes = Base64.decode(stored, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
                String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
            } catch (e: Exception) {
                null // The key was reset, for example after a restore. The employee signs in again.
            }
        }
        set(value) {
            if (value == null) { prefs.edit().remove("token").apply(); return }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit().putString("token", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
        }

    fun signOut() {
        prefs.edit().remove("token").remove("user_name").remove("user_id").remove("failures").putInt("waiting", 0).apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ALIAS = "callsync_token"
    }
}
