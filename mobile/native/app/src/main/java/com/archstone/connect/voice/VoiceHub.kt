package com.archstone.connect.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.archstone.connect.ArchstoneApplication
import com.archstone.connect.data.AiRepository
import com.archstone.connect.data.AppPrefs
import com.archstone.connect.data.LiveEvents
import com.archstone.connect.data.VoiceConfig
import com.archstone.connect.data.about
import com.archstone.connect.data.call
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The app's voice parts, shared by the floating mic, the assistant screen and "Hey CRM": the phone's speech engine
 * ([speaker]), one-shot listening ([input]), the opt-in wake word, and the admin's voice settings
 * (GET /api/ai/voice/config, read again on the `ai_voice` change and every minute while on screen).
 *
 * "Hey CRM" listens only when ALL hold: the person switched it on for this phone (off by default), the admin allows it
 * (voice on and wake word not off), the person may use the AI, the microphone is allowed, and the app is on screen.
 * It pauses while the assistant itself listens or speaks. Main thread only.
 */
class VoiceHub(
    context: Context,
    private val ai: AiRepository,
    private val prefs: AppPrefs,
    private val live: LiveEvents,
    /** can('ai.use') and the AI switched on. */
    private val aiUsable: Boolean,
    /** Speech to text and the full voice settings; by default the app's own API client. */
    server: VoiceServer? = defaultServer(context),
) {
    enum class WakeUi { Off, NotAllowed, Listening, Paused, Blocked, Unsupported }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    val speaker = Speaker(context)
    val input = VoiceInput(context)
    private val voiceServer = server
    /** The assistant's hybrid listening (phone recogniser + the CRM's speech to text). */
    val listener = HybridListener(context, server)
    private val appContext = context.applicationContext

    private val _extras = MutableStateFlow(VoiceExtras())
    /** The admin's engine, clip length and whether the server can write clips down. */
    val extras: StateFlow<VoiceExtras> = _extras.asStateFlow()

    /** A voice message in the phone's language (strings_voice.xml). */
    fun text(id: Int, vararg args: Any): String = appContext.getString(id, *args)

    private val _config = MutableStateFlow<VoiceConfig?>(null)
    val config: StateFlow<VoiceConfig?> = _config.asStateFlow()

    private val _wake = MutableStateFlow(WakeUi.Off)
    val wakeUi: StateFlow<WakeUi> = _wake.asStateFlow()

    private val _wakeOn = MutableStateFlow(false)
    /** The person's "Hey CRM" switch on this phone. */
    val wakeOn: StateFlow<Boolean> = _wakeOn.asStateFlow()

    /** What was said after "Hey CRM" ("" = only the phrase), waiting for the assistant to take it. */
    private val _woke = MutableStateFlow<String?>(null)
    val woke: StateFlow<String?> = _woke.asStateFlow()

    /** The language the person picked for voice (chips on the assistant screen). */
    var lang: VoiceLang = VoiceLang.En
        set(value) { field = value; evaluate() }

    private var savedLang: String? = null
    private var visible = false
    private var busy = false
    /** A refused mic is remembered until the switch is tapped again, so it is not retried (and the notice not repeated). */
    private var stuck = false
    private var unsupported = false

    private val decider = WakeDecider { rest -> heard(rest) }
    private val tick = Runnable { decider.tick(SystemClock.elapsedRealtime()) }

    private val wake = WakeListener(context, object : WakeListener.Events {
        override fun onState(state: WakeListener.State) {
            when (state) {
                WakeListener.State.Denied -> { stuck = true; decider.cancel() }
                WakeListener.State.Unsupported -> unsupported = true
                else -> Unit
            }
            refreshUi(state)
        }

        override fun onHeard(text: String, final: Boolean) {
            handler.removeCallbacks(tick)
            val wait = decider.heard(text, final, SystemClock.elapsedRealtime())
            if (wait != null) handler.postDelayed(tick, wait)
        }

        override fun onTurnEnd() {
            handler.removeCallbacks(tick)
            decider.flush(SystemClock.elapsedRealtime())
        }
    })

    init {
        scope.launch { prefs.wakeOn.collect { _wakeOn.value = it; evaluate() } }
        scope.launch { prefs.voiceLanguage.collect { savedLang = it } }
        scope.launch { live.topics.about("ai_voice").collect { loadConfig() } }
        scope.launch {
            while (true) {
                if (visible) loadConfig()
                delay(60_000)
            }
        }
        scope.launch { speaker.speaking.collect { evaluate() } }
    }

    suspend fun loadConfig() {
        if (!aiUsable) return
        val both = voiceServer?.let { srv -> call { srv.config() }.getOrNull() }
        val c = both?.first ?: call { ai.voiceConfig() }.getOrNull() ?: return
        if (both != null) _extras.value = both.second
        val first = _config.value == null
        _config.value = c
        // The caller card may say a caller's name only when the admin allows names aloud.
        com.archstone.connect.callerid.CallerPrefs.rememberSpeakNames(appContext, c.speakNames)
        // The person's own pick when the admin still allows it, else the admin's default language.
        if (first || lang.code !in c.languages) {
            lang = listOf(savedLang, c.defaultLanguage, c.languages.firstOrNull())
                .firstNotNullOfOrNull { code -> VoiceLang.of(code)?.takeIf { it.code in c.languages } } ?: VoiceLang.En
        }
        evaluate()
    }

    /** The language chips: remembered on this phone. */
    fun pickLang(l: VoiceLang) {
        savedLang = l.code
        lang = l
        scope.launch { prefs.setVoiceLanguage(l.code) }
    }

    /** The admin allows "Hey CRM", the person may use the AI, and the phone has a speech recogniser. */
    val wakeAllowed: Boolean
        get() = aiUsable && WakeWord.allowedByConfig(_config.value?.enabled, _config.value?.wakeWord) && wake.canListen

    /** Voice questions are on (admin's voice switch) and the phone can listen. */
    val voiceAllowed: Boolean get() = aiUsable && (_config.value?.enabled == true) && listener.canListen(_extras.value.geminiReady)

    /** Told first when the app leaves the screen, so a spoken turn ends before speech and listening stop. */
    var onHidden: (() -> Unit)? = null

    /** The app is on screen now. */
    val onScreen: Boolean get() = visible

    fun setVisible(on: Boolean) {
        if (visible == on) return
        visible = on
        if (!on) onHidden?.invoke()
        speaker.visible = on
        if (!on) { input.cancel(); listener.cancel() }
        wake.setVisible(on)
        if (on) scope.launch { loadConfig() }
        evaluate()
    }

    /** The assistant is listening or working through a spoken turn: "Hey CRM" lets go of the mic meanwhile. */
    fun setBusy(on: Boolean) {
        if (busy == on) return
        busy = on
        evaluate()
    }

    /** The switch was tapped (after the mic prompt when needed). */
    fun setWakeSwitch(on: Boolean) {
        stuck = false
        unsupported = false
        _wakeOn.value = on
        scope.launch { prefs.setWake(on) }
        evaluate()
    }

    fun takeWoke(): String? = _woke.value.also { _woke.value = null }

    private fun heard(rest: String) {
        // Stop for good: the assistant takes the mic now; listening starts again when its turn is done.
        busy = true
        wake.stop()
        _woke.value = rest
        evaluate()
    }

    private fun evaluate() {
        val want = _wakeOn.value && wakeAllowed && !busy && !stuck && !unsupported && !speaker.speaking.value
        if (want) wake.start(lang.tag) else if (wake.running) wake.stop()
        refreshUi(null)
    }

    private fun refreshUi(state: WakeListener.State?) {
        _wake.value = when {
            !_wakeOn.value -> WakeUi.Off
            !wakeAllowed -> if (!wake.canListen) WakeUi.Unsupported else WakeUi.NotAllowed
            stuck -> WakeUi.Blocked
            unsupported -> WakeUi.Unsupported
            state == WakeListener.State.Listening -> WakeUi.Listening
            wake.running && visible && !busy -> if (state == WakeListener.State.Stopped) WakeUi.Paused else WakeUi.Listening
            else -> WakeUi.Paused
        }
    }

    fun dispose() {
        handler.removeCallbacks(tick)
        wake.stop()
        input.cancel()
        listener.dispose()
        speaker.shutdown()
        scope.cancel()
    }
}

/** The app's API client, when the app is running (absent in some tests). */
private fun defaultServer(context: Context): VoiceServer? =
    runCatching { (context.applicationContext as? ArchstoneApplication)?.graph?.client }.getOrNull()?.let { VoiceServer(it) }
