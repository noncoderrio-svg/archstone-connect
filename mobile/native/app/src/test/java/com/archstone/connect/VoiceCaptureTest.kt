package com.archstone.connect

import android.Manifest
import com.archstone.connect.screens.ScreenshotApp
import com.archstone.connect.voice.AudioCapture
import com.archstone.connect.voice.CallCheck
import com.archstone.connect.voice.ChangeIntent
import com.archstone.connect.voice.GateEvent
import com.archstone.connect.voice.Levels
import com.archstone.connect.voice.SpeechGate
import com.archstone.connect.voice.SpokenNumbers
import com.archstone.connect.voice.SttChoice
import com.archstone.connect.voice.SttPlan
import com.archstone.connect.voice.SttSetting
import com.archstone.connect.voice.VoiceExtras
import com.archstone.connect.voice.VoiceLang
import com.archstone.connect.voice.VoiceLanguages
import com.archstone.connect.voice.Wav
import com.archstone.connect.voice.effectiveSilenceSeconds
import com.archstone.connect.data.CrmJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Section E: the assistant's voice capture rules (engine choice, silence, languages, clip, numbers, call refusal). */
class VoiceCaptureTest {
    private val en = VoiceLang.En
    private val hi = VoiceLang.Hi
    private val mr = VoiceLang.Mr

    // ---------- Engine choice ----------

    private fun plan(setting: SttSetting, lang: VoiceLang = en, recognizer: Boolean = true, share: Boolean = true, gemini: Boolean = true, online: Boolean = true) =
        SttChoice.plan(setting, lang, recognizer, share, gemini, online)

    @Test fun autoUsesThePhoneWithAServerCheckForEnglishAndHindi() {
        assertEquals(SttPlan(live = true, record = true, serverFirst = false), plan(SttSetting.Auto, en))
        assertEquals(SttPlan(live = true, record = true, serverFirst = false), plan(SttSetting.Auto, hi))
        // Marathi goes to the server first (the phone's Marathi is often poor), with live words still on screen.
        assertEquals(SttPlan(live = true, record = true, serverFirst = true), plan(SttSetting.Auto, mr))
    }

    @Test fun geminiSettingAlwaysAsksTheServer() {
        assertEquals(SttPlan(live = true, record = true, serverFirst = true), plan(SttSetting.Gemini))
        // Older phones (no shared audio): the server only.
        assertEquals(SttPlan(live = false, record = true, serverFirst = true), plan(SttSetting.Gemini, share = false))
    }

    @Test fun browserSettingKeepsThePhoneFirst() {
        assertEquals(SttPlan(live = true, record = true, serverFirst = false), plan(SttSetting.Browser))
        assertEquals(SttPlan(live = true, record = false, serverFirst = false), plan(SttSetting.Browser, share = false))
    }

    @Test fun offlineOrNoKeyUsesThePhoneAlone() {
        assertEquals(SttPlan(live = true, record = false, serverFirst = false), plan(SttSetting.Gemini, online = false))
        assertEquals(SttPlan(live = true, record = false, serverFirst = false), plan(SttSetting.Auto, mr, gemini = false))
        assertEquals(SttPlan.NONE, plan(SttSetting.Auto, recognizer = false, online = false))
        assertFalse(plan(SttSetting.Auto, recognizer = false, gemini = false).usable)
    }

    @Test fun noRecogniserRecordsForTheServer() {
        assertEquals(SttPlan(live = false, record = true, serverFirst = true), plan(SttSetting.Browser, recognizer = false))
    }

    @Test fun weakPhoneResultsGoToTheServer() {
        assertTrue(SttChoice.weak(SttChoice.Heard(""), en))
        assertTrue(SttChoice.weak(SttChoice.Heard("is"), en))
        assertTrue(SttChoice.weak(SttChoice.Heard("show my hot leads", 0.3f), en))
        assertTrue("mixed scripts", SttChoice.weak(SttChoice.Heard("मेरे hot leads दिखाओ"), hi))
        assertTrue("Hindi picked, Latin came back", SttChoice.weak(SttChoice.Heard("mere hot leads dikhao"), hi))
        assertTrue("Hinglish in English", SttChoice.weak(SttChoice.Heard("aaj kitne leads aaye"), en))
        assertTrue("numbers", SttChoice.weak(SttChoice.Heard("call 98220 11223"), en))
        assertTrue("spoken digits", SttChoice.weak(SttChoice.Heard("lead nine eight two"), en))
        assertFalse(SttChoice.weak(SttChoice.Heard("show my hot leads", 0.92f), en))
        assertFalse(SttChoice.weak(SttChoice.Heard("मेरे आज के फॉलो-अप दिखाओ"), hi))
        assertFalse("no confidence given", SttChoice.weak(SttChoice.Heard("which leads are overdue"), en))
    }

    @Test fun pickPrefersTheRightWords() {
        val auto = plan(SttSetting.Auto)
        val strong = SttChoice.Heard("show my hot leads", 0.9f)
        assertEquals("show my hot leads", SttChoice.pick(auto, strong, "show my hot leads please", en))
        assertFalse(SttChoice.askServer(auto, strong, en))
        val weak = SttChoice.Heard("aaj kitne leads", 0.9f)
        assertTrue(SttChoice.askServer(auto, weak, en))
        assertEquals("आज कितने लीड्स आए", SttChoice.pick(auto, weak, "आज कितने लीड्स आए", en))
        // The server had nothing: the phone's (weak) words are still better than nothing; nothing at all is null.
        assertEquals("aaj kitne leads", SttChoice.pick(auto, weak, "", en))
        assertNull(SttChoice.pick(auto, null, null, en))
        val gemini = plan(SttSetting.Gemini)
        assertEquals("server words", SttChoice.pick(gemini, strong, "server words", en))
        assertTrue(SttChoice.askServer(gemini, strong, en))
        // No clip (phone only): never asks the server.
        assertFalse(SttChoice.askServer(plan(SttSetting.Browser, share = false), null, en))
    }

    @Test fun settingsParse() {
        assertEquals(SttSetting.Gemini, SttSetting.of("gemini"))
        assertEquals(SttSetting.Browser, SttSetting.of("BROWSER"))
        assertEquals(SttSetting.Auto, SttSetting.of(null))
        assertEquals(SttSetting.Auto, SttSetting.of("something new"))
        val x = CrmJson.decodeFromString(VoiceExtras.serializer(), """{"enabled":true,"stt_engine":"gemini","max_clip_seconds":90,"gemini_ready":true,"languages":["en"]}""")
        assertEquals(SttSetting.Gemini, x.setting)
        assertEquals(60, x.maxClip)
        assertTrue(x.geminiReady)
        assertEquals(VoiceExtras(), CrmJson.decodeFromString(VoiceExtras.serializer(), "{}"))
    }

    // ---------- Silence timer ----------

    @Test fun silenceSettingIsClamped() {
        assertEquals(2.5, effectiveSilenceSeconds(null), 0.0)
        assertEquals(2.0, effectiveSilenceSeconds(1.5), 0.0)
        assertEquals(5.0, effectiveSilenceSeconds(9.0), 0.0)
        assertEquals(3.0, effectiveSilenceSeconds(3.0), 0.0)
        assertEquals(2.5, effectiveSilenceSeconds(Double.NaN), 0.0)
    }

    /** Feeds [ms] of 20 ms frames at [level]; returns the events. */
    private fun feed(g: SpeechGate, from: Long, ms: Long, level: Double): Pair<Long, List<GateEvent>> {
        val out = mutableListOf<GateEvent>()
        var t = from
        while (t < from + ms) { out += g.push(level, t); t += 20 }
        return t to out
    }

    @Test fun endsOnlyAfterTheAdminsSilenceAfterSpeech() {
        val g = SpeechGate(silenceSeconds = 2.5)
        var (t, ev) = feed(g, 0, 400, 0.004)
        assertTrue(ev.first() == GateEvent.Calibrating)
        assertTrue(ev.last() == GateEvent.Waiting)
        feed(g, t, 1200, 0.12).also { t = it.first; ev = it.second }
        assertTrue(GateEvent.SpeechStart in ev)
        assertTrue(g.heard)
        // A short pause between words never ends it.
        feed(g, t, 800, 0.004).also { t = it.first; ev = it.second }
        assertFalse(GateEvent.End in ev)
        val left = g.remainingMs(t)!!
        assertTrue("countdown runs during a pause: $left", left in 1500L..1800L)
        feed(g, t, 400, 0.12).also { t = it.first }
        assertNull("speaking again resets the countdown", g.remainingMs(t))
        // Then 2.5 s of quiet ends it, and not before.
        feed(g, t, 2400, 0.004).also { t = it.first; ev = it.second }
        assertFalse(GateEvent.End in ev)
        assertTrue(g.remainingMs(t)!! <= 120)
        feed(g, t, 200, 0.004).also { ev = it.second }
        assertTrue(GateEvent.End in ev)
        assertTrue(g.done)
    }

    @Test fun nothingSaidEndsAsNoSpeechAndSaysWhenTooNoisy() {
        val quiet = SpeechGate(silenceSeconds = 2.5, noSpeechSeconds = 3.0)
        val (_, ev) = feed(quiet, 0, 3200, 0.004)
        assertEquals(GateEvent.NoSpeech, ev.last())
        assertFalse(quiet.tooNoisy)
        // A loud, steady room: the threshold follows it, nothing counts as speech, and it is "too noisy".
        val noisy = SpeechGate(silenceSeconds = 2.5, noSpeechSeconds = 3.0)
        val (_, ev2) = feed(noisy, 0, 3200, 0.09)
        assertEquals(GateEvent.NoSpeech, ev2.last())
        assertTrue(noisy.tooNoisy)
    }

    @Test fun levelMeter() {
        assertEquals(0f, Levels.meter(0.0), 0f)
        assertEquals(1f, Levels.meter(1.0), 0.001f)
        assertEquals(0f, Levels.meter(0.001), 0.001f) // -60 dB is the floor
        assertEquals(0.5f, Levels.meter(0.0316), 0.01f) // -30 dB is half way
        assertTrue(Levels.meter(0.1) > Levels.meter(0.01))
        assertEquals(0.0, Levels.rms(ShortArray(10)), 0.0)
        assertEquals(0.5, Levels.rms(ShortArray(10) { 16384 }), 0.0001)
        assertEquals(0f, Levels.meterFromRecognizerDb(-5f), 0f)
        assertEquals(1f, Levels.meterFromRecognizerDb(12f), 0f)
    }

    // ---------- Languages ----------

    @Test fun languagesMapToRecogniserTagsAndServerCodes() {
        assertEquals("en-IN", VoiceLanguages.recognizerTag(en))
        assertEquals("hi-IN", VoiceLanguages.recognizerTag(hi))
        assertEquals("mr-IN", VoiceLanguages.recognizerTag(mr))
        assertEquals(listOf("en", "hi", "mr"), VoiceLang.entries.map { VoiceLanguages.serverCode(it) })
        assertEquals(listOf(hi, en, mr), VoiceLanguages.tryOrder(hi, "en", listOf("en", "hi", "mr")))
        // A pick the admin switched off is skipped; the default comes first.
        assertEquals(listOf(en, hi), VoiceLanguages.tryOrder(mr, "en", listOf("en", "hi")))
        assertEquals(listOf(en), VoiceLanguages.tryOrder(null, "xx", emptyList()))
    }

    @Test fun languageFromScript() {
        assertEquals(en, VoiceLanguages.detect("show my hot leads", hi))
        assertEquals(hi, VoiceLanguages.detect("मेरे आज के फॉलो-अप दिखाओ", en))
        assertEquals(mr, VoiceLanguages.detect("माझे आजचे फॉलो-अप दाखवा", en))
        assertEquals(mr, VoiceLanguages.detect("आज किती लीड आले आहेत", hi))
        assertEquals(hi, VoiceLanguages.detect("123", hi))
    }

    // ---------- The clip ----------

    @Test fun wavHeaderIsWhatTheServerSniffs() {
        val pcm = ShortArray(16_000) { (it % 100).toShort() }
        val wav = Wav.encode(pcm)
        assertEquals(44 + 32_000, wav.size)
        fun str(at: Int) = String(wav, at, 4, Charsets.US_ASCII)
        fun u32(at: Int) = (wav[at].toInt() and 0xff) or ((wav[at + 1].toInt() and 0xff) shl 8) or ((wav[at + 2].toInt() and 0xff) shl 16) or ((wav[at + 3].toInt() and 0xff) shl 24)
        fun u16(at: Int) = (wav[at].toInt() and 0xff) or ((wav[at + 1].toInt() and 0xff) shl 8)
        // server/services/recordings.ts audioType: "RIFF" at 0 and "WAVE" at 8.
        assertEquals("RIFF", str(0)); assertEquals("WAVE", str(8)); assertEquals("fmt ", str(12)); assertEquals("data", str(36))
        assertEquals(36 + 32_000, u32(4))
        assertEquals(16, u32(16)); assertEquals(1, u16(20)) // PCM
        assertEquals(1, u16(22)) // mono
        assertEquals(16_000, u32(24)); assertEquals(32_000, u32(28)); assertEquals(2, u16(32)); assertEquals(16, u16(34))
        assertEquals(32_000, u32(40))
        // Little-endian samples.
        assertEquals(99, u16(44 + 99 * 2))
        // A full-length clip always fits the server's limit.
        for (s in listOf(5, 30, 60)) assertTrue(Wav.encode(ShortArray(Wav.maxSamples(s))).size <= Wav.serverLimitBytes(s))
        assertEquals("audio/wav", Wav.MIME)
    }

    // ---------- Numbers (search only) ----------

    @Test fun spokenDigitsBecomeDigitsOnlyForSearch() {
        assertEquals(listOf("982"), SpokenNumbers.digitRuns("nau aath do"))
        assertEquals(listOf("9822011223"), SpokenNumbers.digitRuns("nine eight two two zero one one two two three"))
        assertEquals(listOf("982"), SpokenNumbers.digitRuns("नौ आठ दो"))
        assertEquals(listOf("9820"), SpokenNumbers.digitRuns("98 two zero"))
        // Ordinary words are never numbers: "do" / "no" alone, or fewer than three digits.
        assertEquals(emptyList<String>(), SpokenNumbers.digitRuns("do it now"))
        assertEquals(emptyList<String>(), SpokenNumbers.digitRuns("no no no"))
        assertEquals(emptyList<String>(), SpokenNumbers.digitRuns("call one two"))
        assertEquals("search 982 number", SpokenNumbers.forSearch("search nau aath do number"))
        assertNull(SpokenNumbers.forSearch("show my hot leads"))
        // Only a search question is rewritten; anything else goes as said.
        assertEquals("find lead 9822", SpokenNumbers.forQuestion("find lead nine eight two two"))
        assertEquals("नंबर 982 वाला लीड", SpokenNumbers.forQuestion("नंबर नौ आठ दो वाला लीड"))
        assertEquals("remind me at five six seven", SpokenNumbers.forQuestion("remind me at five six seven"))
    }

    // ---------- Changes are shown for editing ----------

    @Test fun changeQuestionsAreReviewedFirst() {
        for (s in listOf(
            "assign the new leads to Neha", "move Imran to site visit booked", "remind me to call Rohan at 6",
            "send a WhatsApp to Aditya", "mark this follow-up done", "इमरान को नेहा को असाइन करो", "rohan ko message bhejo",
            "please update the stage of Sneha to negotiation",
        )) assertTrue(s, ChangeIntent.looksLikeChange(s))
        for (s in listOf(
            "how many leads were assigned today", "show my hot leads", "which follow-ups are overdue", "आज कितने लीड आए",
            "what should I do first today", "",
        )) assertFalse(s, ChangeIntent.looksLikeChange(s))
    }

    // ---------- Never during calls ----------

    @Test fun callsBlockTheMic() {
        assertFalse(CallCheck.inCall(CallCheck.MODE_NORMAL, CallCheck.CALL_STATE_IDLE))
        assertFalse(CallCheck.inCall(CallCheck.MODE_NORMAL, null))
        assertTrue(CallCheck.inCall(CallCheck.MODE_IN_CALL, null))
        assertTrue("WhatsApp / video call", CallCheck.inCall(CallCheck.MODE_IN_COMMUNICATION, null))
        assertTrue("ringing", CallCheck.inCall(CallCheck.MODE_RINGTONE, null))
        assertTrue("off hook", CallCheck.inCall(CallCheck.MODE_NORMAL, 2))
        assertTrue("ringing state", CallCheck.inCall(CallCheck.MODE_NORMAL, 1))
    }

    // ---------- Static checks: AudioRecord only in the assistant's capture file ----------

    private val token = Regex("""\bAudioRecord\b""")
    private val mediaRecorder = Regex("""\bMediaRecorder\b""")

    /** Kotlin/Java source without comments, so a comment that says "no AudioRecord" is not counted. */
    private fun code(f: File): String = f.readText()
        .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
        .lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && !line.substring(0, i).contains('"')) line.substring(0, i) else line
        }

    private fun sources(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()

    private val appSources: File get() = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    /** The shared call sync source (callsync/ at the top of the repository), when it can be found from here. */
    private val callSyncSources: File? get() = listOf(
        File("../../../callsync/app/src/main/java"), File("../../callsync/app/src/main/java"),
        File("D:/Projects/archstone connect/callsync/app/src/main/java"),
    ).firstOrNull { it.isDirectory }

    @Test fun audioRecordIsOnlyInTheAssistantCapture() {
        val files = sources(appSources)
        assertTrue("app sources found", files.size > 20)
        val users = files.filter { token.containsMatchIn(code(it)) }.map { it.invariantSeparatorsPath.substringAfter("java/") }
        assertEquals(listOf("com/archstone/connect/voice/AudioCapture.kt"), users)
        // Only the assistant's voice package, and only the screen's own view model starts it (through VoiceHub).
        val starters = files.filter { Regex("""\blistener\.start\(""").containsMatchIn(code(it)) }.map { it.name }
        assertEquals(listOf("AssistantViewModel.kt"), starters)
    }

    @Test fun noMediaRecorderAnywhereAndCallSyncNeverCaptures() {
        val app = sources(appSources).filter { mediaRecorder.containsMatchIn(code(it)) }
        assertEquals(emptyList<File>(), app)
        callSyncSources?.let { dir ->
            val bad = sources(dir).filter { token.containsMatchIn(code(it)) || mediaRecorder.containsMatchIn(code(it)) }
            assertEquals(emptyList<File>(), bad)
        }
    }

    @Test fun captureChecksForACallBeforeOpeningTheMic() {
        val src = code(File(appSources, "com/archstone/connect/voice/AudioCapture.kt"))
        val start = src.indexOf("fun start(")
        val guard = src.indexOf("guard.inCall()", start)
        val open = src.indexOf("AudioRecord(", start)
        assertTrue(start > 0 && guard > start && open > guard)
        // Never kept as a file, never started from a service or receiver.
        assertFalse(Regex("""FileOutputStream\(\s*File|openFileOutput|cacheDir|filesDir""").containsMatchIn(src))
        val services = sources(appSources).filter { f ->
            val c = code(f)
            (c.contains(": Service()") || c.contains(": BroadcastReceiver()") || c.contains("FirebaseMessagingService")) &&
                (c.contains("HybridListener") || c.contains("AudioCapture"))
        }
        assertEquals(emptyList<File>(), services)
    }
}

/** The capture refuses to open the microphone during a call or without the permission (Robolectric: real Android classes). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScreenshotApp::class)
class AudioCaptureRefusalTest {
    private val frames = object : AudioCapture.Frames {
        override fun onFrame(rms: Double, nowMs: Long) {}
        override fun onFull() {}
    }

    @Test fun refusesDuringACall() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val capture = AudioCapture(app) { true }
        assertEquals(AudioCapture.Start.InCall, capture.start(10, null, false, null, frames))
        assertFalse(capture.active)
        assertEquals(0, capture.stop().size)
    }

    @Test fun refusesWithoutTheMicPermission() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val capture = AudioCapture(app) { false }
        assertEquals(AudioCapture.Start.Denied, capture.start(10, null, false, null, frames))
        assertFalse(capture.active)
    }

    @Test fun phoneGuardReadsTheAudioMode() {
        val app = RuntimeEnvironment.getApplication()
        val audio = app.getSystemService(android.media.AudioManager::class.java)
        val guard = com.archstone.connect.voice.PhoneCallGuard(app)
        audio.mode = android.media.AudioManager.MODE_NORMAL
        assertFalse(guard.inCall())
        audio.mode = android.media.AudioManager.MODE_IN_CALL
        assertTrue(guard.inCall())
        audio.mode = android.media.AudioManager.MODE_NORMAL
        assertNotNull(guard)
    }
}
