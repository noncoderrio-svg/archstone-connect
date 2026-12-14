package com.archstone.connect.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Is a phone (or WhatsApp / video) call ringing or going on? The assistant never opens the mic then. */
fun interface CallGuard {
    fun inCall(): Boolean
}

/** The real check: the audio mode (no permission needed) and, when allowed, the phone's call state. */
class PhoneCallGuard(context: Context) : CallGuard {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val phone = app.getSystemService(TelephonyManager::class.java)

    @Suppress("DEPRECATION")
    override fun inCall(): Boolean {
        val mode = runCatching { audio?.mode }.getOrNull() ?: CallCheck.MODE_NORMAL
        // Android 12+ asks for the phone permission to read the call state; without it the audio mode decides.
        val state = runCatching { phone?.callState }.getOrNull()
        return CallCheck.inCall(mode, state)
    }
}

/**
 * Where the assistant's sound goes while it listens: audio focus (music pauses or ducks, and an incoming call takes
 * the focus away, which stops listening), a Bluetooth headset's mic (SCO) or a wired headset, short start/stop tones,
 * and whether the internet is there. Main thread only; everything is let go in [release].
 */
class AudioRoute(context: Context) {
    enum class Headset { None, Wired, Bluetooth }

    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var focus: AudioFocusRequest? = null
    private var scoStarted = false
    private var commDeviceSet = false

    /** Asks for the audio focus for a short spoken question; [onLoss] runs when a call or another app takes it. */
    fun requestFocus(onLoss: () -> Unit): Boolean {
        val am = audio ?: return true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLoss()
            }, main)
            .build()
        focus = req
        return runCatching { am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(true)
    }

    fun headset(): Headset {
        val inputs = runCatching { audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.toList() }.getOrNull().orEmpty()
        return when {
            inputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } -> Headset.Bluetooth
            inputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> Headset.Wired
            else -> Headset.None
        }
    }

    /** The headset mic to ask AudioRecord for (null = the phone's own mic). */
    fun preferredInput(): AudioDeviceInfo? {
        val inputs = runCatching { audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.toList() }.getOrNull().orEmpty()
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
    }

    /**
     * Opens the Bluetooth headset's mic (SCO), waiting up to 2 s for it. False = the phone's mic is used instead.
     * Android 12+: setCommunicationDevice; older phones: startBluetoothSco and wait for "connected".
     */
    @Suppress("DEPRECATION")
    suspend fun connectBluetooth(): Boolean {
        val am = audio ?: return false
        if (Build.VERSION.SDK_INT >= 31) {
            val dev = runCatching { am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } }.getOrNull()
                ?: return false
            commDeviceSet = runCatching { am.setCommunicationDevice(dev) }.getOrDefault(false)
            return commDeviceSet
        }
        if (!runCatching { am.isBluetoothScoAvailableOffCall }.getOrDefault(false)) return false
        val connected = withTimeoutOrNull(2000) {
            suspendCancellableCoroutine { cont ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, i: Intent?) {
                        val st = i?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                        if (st == AudioManager.SCO_AUDIO_STATE_CONNECTED && cont.isActive) {
                            runCatching { app.unregisterReceiver(this) }
                            cont.resume(true)
                        }
                    }
                }
                ContextCompat.registerReceiver(app, receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED), ContextCompat.RECEIVER_NOT_EXPORTED)
                cont.invokeOnCancellation { runCatching { app.unregisterReceiver(receiver) } }
                val ok = runCatching { am.startBluetoothSco(); am.isBluetoothScoOn = true; true }.getOrDefault(false)
                scoStarted = ok
                if (!ok && cont.isActive) { runCatching { app.unregisterReceiver(receiver) }; cont.resume(false) }
            }
        } ?: false
        if (!connected) releaseBluetooth()
        return connected
    }

    @Suppress("DEPRECATION")
    private fun releaseBluetooth() {
        val am = audio ?: return
        if (commDeviceSet && Build.VERSION.SDK_INT >= 31) runCatching { am.clearCommunicationDevice() }
        commDeviceSet = false
        if (scoStarted) runCatching { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
        scoStarted = false
    }

    /** A short soft tone when listening starts or stops (skipped when the phone is on silent). */
    fun earcon(start: Boolean) {
        val am = audio ?: return
        if (runCatching { am.ringerMode != AudioManager.RINGER_MODE_NORMAL }.getOrDefault(true)) return
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_SYSTEM, 35) }.getOrNull() ?: return
        runCatching { tone.startTone(if (start) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK, 120) }
        main.postDelayed({ runCatching { tone.release() } }, 400)
    }

    fun online(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Lets go of the focus and the headset link. Safe to call twice. */
    fun release() {
        val am = audio
        focus?.let { f -> runCatching { am?.abandonAudioFocusRequest(f) } }
        focus = null
        releaseBluetooth()
    }
}
