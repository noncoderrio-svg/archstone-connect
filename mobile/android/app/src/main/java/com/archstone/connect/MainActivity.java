package com.archstone.connect;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {
    private static final int BAR_COLOR = 0xFF15181E;
    private volatile String pendingLink = "";

    /** The web app reads the phone's notification token and any tapped alert through this. */
    private final class ArchstoneApp {
        @JavascriptInterface
        public String pushToken() {
            return ArchstoneMessagingService.savedToken(MainActivity.this);
        }

        @JavascriptInterface
        public void configureFirebase(String json) {
            ArchstoneFirebase.configure(MainActivity.this, json);
        }

        @JavascriptInterface
        public String takeLink() {
            String link = pendingLink;
            pendingLink = "";
            return link;
        }

        /** Whether the built-in call sync is signed in on this phone, and as whom. Read by the CRM's Account page only. */
        @JavascriptInterface
        public String callSyncStatus() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return "{\"available\":false,\"reason\":\"android\"}";
            // Built-in call sync works with the company CRM only. Another address (set on the app's start screen) is told so.
            if (!onCrmPage()) return "{\"available\":false,\"reason\":\"address\"}";
            try {
                com.archstone.callsync.Store store = new com.archstone.callsync.Store(MainActivity.this);
                boolean on = store.getSignedIn() && store.getToken() != null;
                return new JSONObject()
                    .put("available", true)
                    .put("signed_in", on)
                    .put("waiting_for_notice", on && store.getNoticeGate())
                    .put("name", on ? store.getUserName() : "")
                    .put("separate_app", separateAppInstalled())
                    .toString();
            } catch (Exception e) {
                return "{\"available\":true,\"signed_in\":false}";
            }
        }

        /**
         * Opens the built-in call sync. Not signed in yet: it signs in with the one-time code the CRM just issued,
         * then shows the monitoring notice and the set-up steps. Signed in: its dashboard.
         */
        @JavascriptInterface
        public void openCallSync(String code, String server) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return; // call sync needs Android 8 or later
            runOnUiThread(() -> {
                // Only the CRM's own pages may do this, never another site opened inside the app.
                if (!isCrm(getBridge().getWebView().getUrl())) return;
                String crm = com.archstone.callsync.BuildConfig.DEFAULT_SERVER; // never an address the page supplies
                com.archstone.callsync.Store store = new com.archstone.callsync.Store(MainActivity.this);
                boolean signedIn = store.getSignedIn() && store.getToken() != null;
                Intent intent;
                if (!signedIn && code != null && !code.isEmpty()) {
                    intent = new Intent(MainActivity.this, com.archstone.callsync.LoginActivity.class);
                    intent.putExtra(com.archstone.callsync.LoginActivity.EXTRA_PAIR_CODE, code);
                    intent.putExtra(com.archstone.callsync.LoginActivity.EXTRA_SERVER, crm);
                } else {
                    intent = new Intent(MainActivity.this, com.archstone.callsync.MainActivity.class);
                }
                startActivity(intent);
            });
        }

        /** The admin's screenshot switch (Settings, Security), sent by the web app after sign-in. */
        @JavascriptInterface
        public void setScreenProtection(boolean on) {
            runOnUiThread(() -> applyScreenProtection(on));
        }

        /**
         * This app version lets the AI assistant use the microphone (only while the mic button is used).
         * Older apps do not have this, so the CRM tells their users to update instead of showing a mic that fails.
         * Only on the company CRM: any other site's mic request is always denied, so voice is shown as unavailable there.
         */
        @JavascriptInterface
        public boolean micVoice() {
            return onCrmPage();
        }

        /**
         * App 1.5: reads one AI answer aloud with the phone's own text-to-speech, because the WebView's browser speech
         * has no voices on most phones. The CRM page only; it reports back through window.archstoneTts(id, event).
         * Speaking only plays sound: nothing is recorded and the microphone is not used.
         */
        @JavascriptInterface
        public void ttsSpeak(String id, String text, String lang, float rate) {
            if (!onCrmPage() || id == null || text == null) return;
            // Never read aloud while the app is in the background; the answer simply ends.
            if (!visible) { reportTts(id.replaceAll("[^A-Za-z0-9_-]", ""), "end"); return; }
            String safeId = id.replaceAll("[^A-Za-z0-9_-]", "");
            String said = text.length() > 4000 ? text.substring(0, 4000) : text;
            runOnUiThread(() -> speakAloud(safeId, said, lang, rate));
        }

        @JavascriptInterface
        public void ttsStop() {
            runOnUiThread(MainActivity.this::stopSpeaking);
        }

        /** App 1.5: this phone can listen for "Hey CRM" (the CRM page only). */
        @JavascriptInterface
        public boolean wakeAvailable() {
            return onCrmPage() && wakeCanListen;
        }

        /**
         * App 1.5: listen for "Hey CRM" while the CRM is on screen. Only called after the person switches "Hey CRM" on.
         * The phone's speech service hears it; no sound is recorded or sent to the CRM. Events go to window.archstoneWake.
         * ask is true only right after the person's tap on the switch: only then may Android's mic prompt show.
         */
        @JavascriptInterface
        public void wakeStart(String lang, boolean ask) {
            if (!onCrmPage()) return;
            String safe = lang == null ? "" : lang.replaceAll("[^A-Za-z0-9-]", "");
            if (safe.length() > 20) safe = safe.substring(0, 20);
            String chosen = safe.isEmpty() ? "en-IN" : safe;
            runOnUiThread(() -> startWake(chosen, ask));
        }

        @JavascriptInterface
        public void wakeStop() {
            runOnUiThread(() -> stopWake(true));
        }
    }

    // ---------- "Hey CRM" wake word (app 1.5) ----------
    // Only while the CRM is on screen and the person switched it on. Never in the background, never in a service,
    // never at app start. The phone's own speech service listens; this app records nothing.

    private static final int WAKE_MIC_REQUEST = 2;
    /** Worked out once at start: the bridge runs off the main thread. */
    private volatile boolean wakeCanListen = false;
    /** The page wants wake listening on. Kept while the app is briefly hidden (e.g. the mic prompt), so it comes back. */
    private boolean wakeWanted = false;
    private boolean wakeAsking = false;
    private String wakeLang = "en-IN";
    private SpeechRecognizer wakeRecognizer;
    /** Try the on-device listener first (private, often no beep); drop to the normal one if it lacks the language. */
    private boolean wakeOnDevice = true;
    /** Quiet turns in a row (nothing heard), and real errors in a row, to slow down retries. */
    private int wakeQuiet = 0;
    private int wakeFails = 0;
    private final Handler wakeHandler = new Handler(Looper.getMainLooper());
    private final Runnable wakeRestart = this::listenForWake;
    private final Runnable wakeStoppedReport = () -> reportWake("stopped", "");

    private void startWake(String lang, boolean ask) {
        wakeHandler.removeCallbacks(wakeStoppedReport);
        if (!onCrmPage()) return;
        if (!wakeCanListen) { reportWake("error", "unavailable"); return; }
        boolean newLang = !lang.equals(wakeLang);
        wakeLang = lang;
        wakeWanted = true;
        wakeQuiet = 0;
        wakeFails = 0;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // No prompt without a tap (app start, back on screen): the page shows the plain "blocked" line instead.
            if (!ask) {
                wakeWanted = false;
                reportWake("denied", "");
                return;
            }
            // Right after the person's tap on "Hey CRM", so Android's own prompt is expected here.
            if (!wakeAsking) {
                wakeAsking = true;
                ActivityCompat.requestPermissions(this, new String[] { Manifest.permission.RECORD_AUDIO }, WAKE_MIC_REQUEST);
            }
            return;
        }
        if (!visible) return; // starts in onResume
        if (newLang) destroyWakeRecognizer();
        if (wakeRecognizer == null) listenForWake();
    }

    /** Turns wake listening off. The mic is let go a moment before "stopped" is told, so the assistant can use it. */
    private void stopWake(boolean report) {
        wakeWanted = false;
        wakeHandler.removeCallbacks(wakeRestart);
        destroyWakeRecognizer();
        if (report) {
            wakeHandler.removeCallbacks(wakeStoppedReport);
            wakeHandler.postDelayed(wakeStoppedReport, 150);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != WAKE_MIC_REQUEST) return;
        wakeAsking = false;
        if (grantResults.length == 0) {
            // Cancelled (or overlapped another prompt): not a refusal. Nothing listens; the next tap can ask again.
            wakeWanted = false;
            reportWake("stopped", "");
            return;
        }
        boolean granted = grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            wakeWanted = false;
            reportWake("denied", "");
            return;
        }
        if (wakeWanted && visible) listenForWake();
    }

    private void listenForWake() {
        wakeHandler.removeCallbacks(wakeRestart);
        if (!wakeWanted || !visible || !onCrmPage()) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            wakeWanted = false;
            destroyWakeRecognizer();
            reportWake("denied", "");
            return;
        }
        try {
            if (wakeRecognizer == null) wakeRecognizer = createWakeRecognizer();
            wakeRecognizer.startListening(wakeIntent());
        } catch (RuntimeException e) {
            destroyWakeRecognizer();
            wakeFails++;
            wakeAgain(failDelay());
        }
    }

    private SpeechRecognizer createWakeRecognizer() {
        final SpeechRecognizer r;
        // The same check picks the recogniser and later tells which one failed.
        final boolean onDevice = wakeOnDevice && Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
        if (onDevice) {
            r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        } else {
            r = SpeechRecognizer.createSpeechRecognizer(this);
        }
        r.setRecognitionListener(new RecognitionListener() {
            // Every event checks it is still the live listener: an old one may report late after being stopped.
            private boolean live() { return r == wakeRecognizer && wakeWanted; }

            @Override public void onReadyForSpeech(Bundle params) { if (live()) reportWake("listening", ""); }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onEvent(int eventType, Bundle params) { }

            @Override public void onPartialResults(Bundle results) {
                if (!live()) return;
                String top = topResult(results);
                if (!top.isEmpty()) reportWake("partial", top);
            }

            @Override public void onResults(Bundle results) {
                if (!live()) return;
                String top = topResult(results);
                wakeFails = 0;
                if (top.isEmpty()) wakeQuiet++;
                else { wakeQuiet = 0; reportWake("final", top); }
                wakeAgain(quietDelay());
            }

            @Override public void onError(int code) {
                if (!live()) return;
                reportWake("error", wakeErrorName(code));
                switch (code) {
                    case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                        wakeWanted = false;
                        destroyWakeRecognizer();
                        reportWake("denied", "");
                        return;
                    case SpeechRecognizer.ERROR_NO_MATCH:
                    case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                        // Normal silence: listen again, slower after a run of quiet turns.
                        wakeQuiet++;
                        wakeAgain(quietDelay());
                        return;
                    case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                        destroyWakeRecognizer();
                        wakeAgain(1000);
                        return;
                    case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
                    case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                        destroyWakeRecognizer();
                        if (onDevice) {
                            // The on-device listener lacks this language: use the normal one instead.
                            wakeOnDevice = false;
                            wakeAgain(250);
                        } else {
                            // The phone cannot listen in this language: say so, so the page can tell the person.
                            reportWake("unsupported", "");
                            stopWake(true);
                        }
                        return;
                    default:
                        destroyWakeRecognizer();
                        wakeFails++;
                        wakeAgain(failDelay());
                }
            }
        });
        return r;
    }

    private Intent wakeIntent() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, wakeLang);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
        return intent;
    }

    private void wakeAgain(long delayMs) {
        wakeHandler.removeCallbacks(wakeRestart);
        if (wakeWanted && visible) wakeHandler.postDelayed(wakeRestart, delayMs);
    }

    private long quietDelay() {
        return wakeQuiet >= 3 ? 2000 : 250;
    }

    private long failDelay() {
        long[] steps = { 1000, 2000, 5000, 10000 };
        return steps[Math.max(0, Math.min(wakeFails - 1, steps.length - 1))];
    }

    private void destroyWakeRecognizer() {
        SpeechRecognizer r = wakeRecognizer;
        wakeRecognizer = null;
        if (r == null) return;
        try { r.cancel(); } catch (RuntimeException ignored) { }
        try { r.destroy(); } catch (RuntimeException ignored) { }
    }

    private static String topResult(Bundle results) {
        if (results == null) return "";
        java.util.ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null || list.isEmpty() || list.get(0) == null) return "";
        String top = list.get(0).trim();
        return top.length() > 500 ? top.substring(0, 500) : top;
    }

    private static String wakeErrorName(int code) {
        switch (code) {
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "network-timeout";
            case SpeechRecognizer.ERROR_NETWORK: return "network";
            case SpeechRecognizer.ERROR_AUDIO: return "audio";
            case SpeechRecognizer.ERROR_SERVER: return "server";
            case SpeechRecognizer.ERROR_CLIENT: return "client";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "speech-timeout";
            case SpeechRecognizer.ERROR_NO_MATCH: return "no-match";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "busy";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "not-allowed";
            case SpeechRecognizer.ERROR_TOO_MANY_REQUESTS: return "too-many-requests";
            case SpeechRecognizer.ERROR_SERVER_DISCONNECTED: return "server-disconnected";
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED: return "language-not-supported";
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE: return "language-unavailable";
            default: return String.valueOf(code);
        }
    }

    private void reportWake(String event, String text) {
        String script = "window.archstoneWake && window.archstoneWake(" + JSONObject.quote(event) + "," + JSONObject.quote(text == null ? "" : text) + ")";
        WebView view = getBridge() == null ? null : getBridge().getWebView();
        if (view != null) view.post(() -> view.evaluateJavascript(script, null));
    }

    // ---------- Reading answers aloud (app 1.5) ----------

    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean ttsFailed = false;
    /** One answer waiting while the phone's speech engine starts: id, text, language, speed. */
    private String[] waiting;
    private float waitingRate = 1f;

    private void speakAloud(String id, String text, String lang, float rate) {
        if (!visible) { reportTts(id, "end"); return; }
        // An engine that failed to start (none enabled, or updating) is tried again: the person may have fixed it in Settings.
        if (ttsFailed) { ttsFailed = false; tts = null; ttsReady = false; }
        if (tts == null || !ttsReady) {
            waiting = new String[] { id, text, lang };
            waitingRate = rate;
            if (tts == null) startSpeechEngine();
            return;
        }
        if (!chooseLanguage(lang)) { reportTts(id, "no-voice"); return; }
        tts.setSpeechRate(Math.max(0.5f, Math.min(2f, rate)));
        Bundle params = new Bundle();
        params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC);
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id) != TextToSpeech.SUCCESS) {
            // The engine went away (updated or killed): start it fresh next time.
            tts.shutdown();
            tts = null;
            ttsReady = false;
            reportTts(id, "error");
        }
    }

    private void startSpeechEngine() {
        tts = new TextToSpeech(this, status -> runOnUiThread(() -> {
            if (status != TextToSpeech.SUCCESS) {
                ttsFailed = true;
                if (tts != null) { tts.shutdown(); tts = null; }
                if (waiting != null) { reportTts(waiting[0], "no-voice"); waiting = null; }
                return;
            }
            ttsReady = true;
            if (waiting != null) {
                String[] w = waiting;
                waiting = null;
                speakAloud(w[0], w[1], w[2], waitingRate);
            }
        }));
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { reportTts(id, "start"); }
            @Override public void onDone(String id) { reportTts(id, "end"); }
            @Override public void onStop(String id, boolean interrupted) { reportTts(id, "end"); }
            @Override @Deprecated public void onError(String id) { reportTts(id, "error"); }
            @Override public void onError(String id, int code) {
                boolean noVoice = code == TextToSpeech.ERROR_NOT_INSTALLED_YET;
                reportTts(id, noVoice ? "no-voice" : "error");
            }
        });
    }

    /** The answer's language, else (Marathi) Hindi, else no voice. English falls back to any English voice the phone has. */
    private boolean chooseLanguage(String tag) {
        java.util.Locale wanted = java.util.Locale.forLanguageTag(tag == null || tag.isEmpty() ? "en-IN" : tag);
        if (usable(tts.setLanguage(wanted))) return true;
        String language = wanted.getLanguage();
        if ("mr".equals(language) && usable(tts.setLanguage(new java.util.Locale("hi", "IN")))) return true;
        if ("en".equals(language)) {
            if (usable(tts.setLanguage(java.util.Locale.UK))) return true;
            if (usable(tts.setLanguage(java.util.Locale.US))) return true;
        }
        return false;
    }

    private static boolean usable(int result) {
        return result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED;
    }

    private void stopSpeaking() {
        // An answer still waiting for the engine ends quietly, like one stopped while playing.
        if (waiting != null) reportTts(waiting[0], "end");
        waiting = null;
        if (tts != null && ttsReady) tts.stop();
    }

    private void reportTts(String id, String event) {
        if (id == null) return;
        String script = "window.archstoneTts && window.archstoneTts(" + JSONObject.quote(id) + "," + JSONObject.quote(event) + ")";
        WebView view = getBridge() == null ? null : getBridge().getWebView();
        if (view != null) view.post(() -> view.evaluateJavascript(script, null));
    }

    /**
     * Capacitor's own WebView helper (file uploads, alerts, location, full screen video all stay the same), with one
     * extra rule for the microphone: only the company CRM may ask, and only for sound. Camera requests and any other
     * site are refused. Android's own "Allow microphone?" prompt appears on the first mic tap, never at app start.
     * Call sync never uses this or the microphone.
     */
    private static final class VoiceChromeClient extends BridgeWebChromeClient {
        VoiceChromeClient(Bridge bridge) {
            super(bridge);
        }

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            String origin = request.getOrigin() == null ? null : request.getOrigin().toString();
            if (!isCrmOrigin(origin) || !onlyAudio(request.getResources())) {
                request.deny();
                return;
            }
            super.onPermissionRequest(request);
        }

        private static boolean onlyAudio(String[] resources) {
            if (resources == null || resources.length == 0) return false;
            for (String resource : resources) {
                if (!PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) return false;
            }
            return true;
        }
    }

    /** The page showing now, kept for the bridge, which runs off the main thread and cannot ask the WebView itself. */
    private volatile String currentPage = "";

    /** The CRM is on screen now: its page plays alert sounds itself, so a phone alert does not play a second one. */
    static volatile boolean visible = false;

    @Override
    public void onResume() {
        super.onResume();
        visible = true;
        // "Hey CRM" was on before the app was hidden (or before the mic prompt): listen again.
        if (wakeWanted && !wakeAsking) wakeAgain(500);
    }

    @Override
    public void onPause() {
        visible = false;
        // No reading aloud in the background: leaving the app stops the answer.
        stopSpeaking();
        // No wake listening in the background either. The page's wish is kept so it comes back on screen.
        if (wakeWanted || wakeRecognizer != null) {
            wakeHandler.removeCallbacks(wakeRestart);
            destroyWakeRecognizer();
            reportWake("stopped", "");
        }
        super.onPause();
    }

    @Override
    public void onDestroy() {
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        stopWake(false);
        wakeHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /** The company CRM's own address: the only place the app sends the person's sign-in (for uploaded alert sounds). */
    static boolean isCrmAddress(String url) {
        return isCrm(url);
    }

    /**
     * The one check for who may use the microphone: the company CRM (https, the same address the app opens by default,
     * mobile/www/index.html DEFAULT_SERVER and call sync's DEFAULT_SERVER). Another address typed on the start screen
     * gets no microphone.
     */
    static boolean isCrmOrigin(String origin) {
        return isCrm(origin);
    }

    private static boolean isCrm(String url) {
        if (url == null) return false;
        android.net.Uri page = android.net.Uri.parse(url);
        android.net.Uri crm = android.net.Uri.parse(com.archstone.callsync.BuildConfig.DEFAULT_SERVER);
        return "https".equalsIgnoreCase(page.getScheme()) && crm.getHost() != null && crm.getHost().equalsIgnoreCase(page.getHost());
    }

    private boolean onCrmPage() {
        return isCrm(currentPage);
    }

    /** The separate CRM Call Sync app is still on this phone (it should be uninstalled once the built-in sync is on). */
    private boolean separateAppInstalled() {
        try {
            getPackageManager().getPackageInfo("com.archstone.callsync", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /**
     * Android's own screenshot block: screenshots and screen recordings of this app come out black,
     * and the app's preview in the recent-apps view is hidden.
     */
    private void applyScreenProtection(boolean on) {
        if (on) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private Object captureCallback;
    private java.util.function.Consumer<Integer> recordingCallback;

    @Override
    public void onStart() {
        super.onStart();
        watchCaptures(true);
    }

    @Override
    public void onStop() {
        watchCaptures(false);
        super.onStop();
    }

    /**
     * Android's own signals: a screenshot of this app (Android 14 and later) and a screen recording that shows it
     * (Android 15 and later). Each is handed to the CRM page, which reports who, where and on which screen.
     */
    private void watchCaptures(boolean on) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                if (on) {
                    if (captureCallback == null) captureCallback = (Activity.ScreenCaptureCallback) () -> reportCapture("screenshot");
                    registerScreenCaptureCallback(getMainExecutor(), (Activity.ScreenCaptureCallback) captureCallback);
                } else if (captureCallback != null) {
                    unregisterScreenCaptureCallback((Activity.ScreenCaptureCallback) captureCallback);
                }
            }
            if (Build.VERSION.SDK_INT >= 35) {
                if (on) {
                    if (recordingCallback == null) recordingCallback = state -> { if (state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) reportCapture("recording"); };
                    int state = getWindowManager().addScreenRecordingCallback(getMainExecutor(), recordingCallback);
                    if (state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) reportCapture("recording");
                } else if (recordingCallback != null) {
                    getWindowManager().removeScreenRecordingCallback(recordingCallback);
                }
            }
        } catch (RuntimeException e) {
            // This phone's Android refused the watch. Blocking still works; only the alert is missing.
        }
    }

    private void reportCapture(String kind) {
        String script = "window.archstoneCapture && window.archstoneCapture(" + JSONObject.quote(kind) + ")";
        getBridge().getWebView().evaluateJavascript(script, null);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        // Blocked from the first frame, before the CRM has even loaded. The CRM can switch it off if an admin chose so.
        applyScreenProtection(true);
        super.onCreate(savedInstanceState);
        pendingLink = linkFrom(getIntent());
        // Only checks whether the phone has a speech service; nothing listens and no permission is asked here.
        wakeCanListen = SpeechRecognizer.isRecognitionAvailable(this);
        getBridge().getWebView().addJavascriptInterface(new ArchstoneApp(), "ArchstoneApp");
        // Same as Capacitor's, plus the microphone rule above. Nothing is asked here: the prompt waits for a mic tap.
        getBridge().getWebView().setWebChromeClient(new VoiceChromeClient(getBridge()));
        // Which page is showing, so the call sync bridge answers the CRM only.
        getBridge().addWebViewListener(new com.getcapacitor.WebViewListener() {
            @Override
            public void onPageLoaded(WebView webView) { currentPage = String.valueOf(webView.getUrl()); }
            @Override
            public void onPageStarted(WebView webView) {
                currentPage = String.valueOf(webView.getUrl());
                // A new page (reload, sign-out, another address) has no "Hey CRM" switch or pill yet, so nothing may
                // listen. The new page starts it again itself if the person still has it on.
                if (wakeWanted || wakeRecognizer != null) stopWake(false);
            }
        });
        keepContentClearOfSystemBars();
        handleBackButton();
        ArchstoneMessagingService.createChannel(this);
        askForNotifications();
        ArchstoneFirebase.start(this);
        ArchstoneFirebase.refreshToken(this);
    }

    /**
     * Android 15 and later draw apps behind the status and navigation bars, which hid
     * the header. This keeps the page inside the safe area, and above the keyboard.
     */
    private void keepContentClearOfSystemBars() {
        View root = findViewById(android.R.id.content);
        root.setBackgroundColor(BAR_COLOR);
        WindowInsetsControllerCompat bars = new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            int types = WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime();
            Insets safe = insets.getInsets(types);
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
    }

    /** The phone's back button goes to the previous screen, not out of the app. */
    private void handleBackButton() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView page = getBridge().getWebView();
                if (page.canGoBack()) page.goBack();
                else finish();
            }
        });
    }

    /** The app is already open, so the running page moves to the alert's screen. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String link = linkFrom(intent);
        if (link.isEmpty()) return;
        String script = "window.archstoneOpen && window.archstoneOpen(" + JSONObject.quote(link) + ")";
        getBridge().getWebView().evaluateJavascript(script, null);
    }

    private static String linkFrom(Intent intent) {
        String link = intent == null ? null : intent.getStringExtra(ArchstoneMessagingService.EXTRA_LINK);
        return link == null ? "" : link;
    }

    private void askForNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        String permission = Manifest.permission.POST_NOTIFICATIONS;
        if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[] { permission }, 1);
        }
    }
}
