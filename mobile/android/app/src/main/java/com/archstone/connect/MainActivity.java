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
import android.webkit.CookieManager;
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
        // Push, Firebase and the tapped alert's link: the company CRM, or the address chosen on the app's start screen
        // (another company's CRM) only. Never a lead's website or any other page opened inside the app.
        @JavascriptInterface
        public String pushToken() {
            if (!onHomePage()) return "";
            return ArchstoneMessagingService.savedToken(MainActivity.this);
        }

        @JavascriptInterface
        public void configureFirebase(String json) {
            if (!onHomePage()) return;
            ArchstoneFirebase.configure(MainActivity.this, json);
        }

        @JavascriptInterface
        public String takeLink() {
            if (!onHomePage()) return "";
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
            if (!onHomePage()) return; // another site may never lift the block
            if (onCrmPage()) AlertsHook.screenRule(MainActivity.this, on);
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

        // ---------- App 1.6 ----------

        /** This app's version ("1.6"), so the CRM can say what a phone has. */
        @JavascriptInterface
        public String appVersion() {
            return BuildConfig.VERSION_NAME;
        }

        /**
         * App 1.6: the CRM page tells the app someone signed in, with the facts its own screens need
         * ({id, role, permissions, callSync, features, screen}). The CRM page only. The app then confirms with the CRM itself.
         */
        @JavascriptInterface
        public void signedIn(String json) {
            if (!onCrmPage()) return;
            if (json != null && json.length() < 200_000) {
                SessionInfo hint = AppSession.parse(json);
                // Kept only when the CRM cannot be asked right now; the CRM's own answer replaces it.
                if (hint != null && AppSession.get(MainActivity.this) == null) AppSession.save(MainActivity.this, json);
            }
            confirmSession(true);
        }

        /**
         * App 1.6: whether this phone rings new-lead and follow-up alerts itself (signed in, push on, notifications
         * and the alert channels allowed). The CRM page then plays no sound of its own for those, so one alert is one sound.
         */
        @JavascriptInterface
        public boolean ringsAlerts() {
            return onCrmPage() && AlertNotifier.ringsAlerts(MainActivity.this);
        }

        /** App 1.6: the person signed out. Nothing of theirs may ring or show for the next person on a shared phone. */
        @JavascriptInterface
        public void signedOut() {
            if (!onCrmPage()) return;
            runOnUiThread(MainActivity.this::onSignedOut);
        }

        /** App 1.6: the phone permissions for the Account page: {signed_in, all_ok, items: [{id, title, why, granted, optional}]}. */
        @JavascriptInterface
        public String permissionsStatus() {
            if (!onCrmPage()) return "{\"items\":[]}";
            return Permissions.statusJson(MainActivity.this);
        }

        /** App 1.6: opens "App permissions". */
        @JavascriptInterface
        public void openPermissions() {
            if (!onCrmPage()) return;
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, PermissionsActivity.class)));
        }

        /** App 1.6: asks one refused permission again (Android's prompt if it will still show, else its settings page). */
        @JavascriptInterface
        public void fixPermission(String id) {
            if (!onCrmPage() || id == null || !id.matches("[a-z._]{1,40}")) return;
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, PermissionsActivity.class).putExtra(PermissionsActivity.EXTRA_FIX, id)));
        }

        /** App 1.6: Call recordings set-up (employees only; the screen itself checks). */
        @JavascriptInterface
        public void openRecordings() {
            if (!onCrmPage() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, RecordingsActivity.class)));
        }

        /** App 1.6: "Test call recording" (employees only; the screen itself checks). */
        @JavascriptInterface
        public void openRecordingCheck() {
            if (!onCrmPage() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, RecordingsActivity.class).putExtra(RecordingsActivity.EXTRA_CHECK, true)));
        }

        /** App 1.6: a phone call is ringing or going on, so the assistant's microphone is not used now. */
        @JavascriptInterface
        public boolean inCall() {
            return CallGuard.inCall(MainActivity.this);
        }

        /**
         * App 1.6: asks the CRM which app version it offers. The answer comes to window.archstoneUpdate(json):
         * {installed, latest, newer} or {installed, error}.
         */
        @JavascriptInterface
        public void checkUpdate() {
            if (!onCrmPage()) return;
            updates.execute(() -> reportUpdate(fetchUpdate()));
        }

        /** App 1.6: opens the CRM's app download in the phone's browser, which installs it with Android's own installer. */
        @JavascriptInterface
        public void openUpdate() {
            if (!onCrmPage()) return;
            runOnUiThread(MainActivity.this::openDownloadPage);
        }

        /** App 1.6: a file the CRM page made (an export, a contact card), handed over as a data: URL to save and open. */
        @JavascriptInterface
        public void saveFile(String dataUrl, String name, String mime) {
            if (!onCrmPage()) return;
            Downloads.savePageFile(MainActivity.this, dataUrl, name, mime);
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
    /** App 1.6: wake listening is paused for a phone call ("in-call" was told once). */
    private boolean wakeInCall = false;
    private static final long IN_CALL_RETRY_MS = 5000;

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
        // App 1.6: never during a phone call. It starts by itself once the call is over (listenForWake checks again).
        if (CallGuard.inCall(this)) {
            destroyWakeRecognizer();
            if (!wakeInCall) { wakeInCall = true; reportWake("error", "in-call"); }
            wakeAgain(IN_CALL_RETRY_MS);
            return;
        }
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
        // App 1.6: a call is ringing or going on. Let go of the microphone and look again in a few seconds.
        if (CallGuard.inCall(this)) {
            destroyWakeRecognizer();
            if (!wakeInCall) { wakeInCall = true; reportWake("error", "in-call"); }
            wakeAgain(IN_CALL_RETRY_MS);
            return;
        }
        wakeInCall = false;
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

    /** App 1.6: why the assistant's microphone was refused ("error", "in-call"), to window.archstoneMic. */
    void reportMic(String event, String detail) {
        String script = "window.archstoneMic && window.archstoneMic(" + JSONObject.quote(event) + "," + JSONObject.quote(detail) + ")";
        WebView view = getBridge() == null ? null : getBridge().getWebView();
        if (view != null) view.post(() -> view.evaluateJavascript(script, null));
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
        private final MainActivity activity;

        VoiceChromeClient(MainActivity activity, Bridge bridge) {
            super(bridge);
            this.activity = activity;
        }

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            String origin = request.getOrigin() == null ? null : request.getOrigin().toString();
            if (!isCrmOrigin(origin) || !onlyAudio(request.getResources())) {
                request.deny();
                return;
            }
            // App 1.6: never during a phone call (or a WhatsApp / video call). The page is told why.
            if (CallGuard.inCall(activity)) {
                request.deny();
                activity.reportMic("error", "in-call");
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
        // App 1.6: the permissions screen once after sign-in, and the daily update check.
        maybeOnboard();
        maybeCheckUpdate();
    }

    @Override
    public void onPause() {
        visible = false;
        // App 1.6: the sign-in cookie is written to disk now, so a swiped-away app stays signed in.
        flushCookies();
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
        background.shutdownNow();
        updates.shutdownNow();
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

    /** The company CRM's address (https, no trailing slash): call sync's DEFAULT_SERVER, never one a page supplies. */
    static String crmBase() {
        String base = com.archstone.callsync.BuildConfig.DEFAULT_SERVER;
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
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

    /**
     * The address the app's own start screen (https://localhost) opened: the first web page after a local page. A lead's
     * website or a link opened from the CRM never follows a local page, so it never becomes this.
     */
    private volatile String homeOrigin = null;
    private volatile boolean expectHome = true;

    private static String originOf(String url) {
        if (url == null) return null;
        android.net.Uri u = android.net.Uri.parse(url);
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!("https".equals(scheme) || "http".equals(scheme)) || u.getHost() == null) return null;
        return scheme + "://" + u.getHost().toLowerCase(java.util.Locale.ROOT) + (u.getPort() >= 0 ? ":" + u.getPort() : "");
    }

    private static boolean isLocalStart(String url) {
        android.net.Uri u = android.net.Uri.parse(url == null ? "" : url);
        return "localhost".equalsIgnoreCase(u.getHost());
    }

    private void notePage(String url) {
        if (isLocalStart(url)) { expectHome = true; return; }
        String origin = originOf(url);
        if (expectHome && origin != null) {
            homeOrigin = origin;
            expectHome = false;
        }
    }

    /** The company CRM, or the company address chosen on the start screen. */
    private boolean onHomePage() {
        if (onCrmPage()) return true;
        String home = homeOrigin;
        return home != null && home.equals(originOf(currentPage));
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
        flushCookies();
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
        // App 1.6: keep the CRM's sign-in cookie (it lasts as long as the CRM says) and write it to disk promptly.
        CookieManager.getInstance().setAcceptCookie(true);
        getBridge().getWebView().addJavascriptInterface(new ArchstoneApp(), "ArchstoneApp");
        // App 1.6: dialer, SMS, mail, WhatsApp and Maps links open those apps instead of a website inside the CRM.
        getBridge().setWebViewClient(new ShellWebViewClient(getBridge()));
        // App 1.6: the CRM's downloads (exports, contact cards, documents) are saved to the phone.
        getBridge().getWebView().setDownloadListener((url, userAgent, disposition, mime, length) ->
            Downloads.start(this, getBridge().getWebView(), url, userAgent, disposition, mime, onCrmPage()));
        // Same as Capacitor's, plus the microphone rule above. Nothing is asked here: the prompt waits for a mic tap.
        getBridge().getWebView().setWebChromeClient(new VoiceChromeClient(this, getBridge()));
        // Which page is showing, so the call sync bridge answers the CRM only.
        getBridge().addWebViewListener(new com.getcapacitor.WebViewListener() {
            @Override
            public void onPageLoaded(WebView webView) {
                currentPage = String.valueOf(webView.getUrl());
                notePage(currentPage);
                pageLoaded(webView);
            }
            @Override
            public void onPageStarted(WebView webView) {
                currentPage = String.valueOf(webView.getUrl());
                notePage(currentPage);
                // Sign-out is told by the page itself (signedOut(), also when the CRM answers 401 to /auth/me): the CRM
                // has no separate sign-in address to watch for.
                // A new page (reload, sign-out, another address) has no "Hey CRM" switch or pill yet, so nothing may
                // listen. The new page starts it again itself if the person still has it on.
                if (wakeWanted || wakeRecognizer != null) stopWake(false);
            }
        });
        keepContentClearOfSystemBars();
        handleBackButton();
        ArchstoneMessagingService.createChannel(this);
        // App 1.6: the alarm-style alert channels, and the follow-up reminders planned on the phone.
        AlertsHook.appStarted(this);
        // App 1.6: on the company CRM the permissions screen after sign-in asks for notifications (with the reason).
        // Another company address set on the start screen is asked as before, once its page has loaded.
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
        // Only paths inside the CRM (the web app checks the same with safeLink).
        return Links.safeLink(link);
    }

    private void askForNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        String permission = Manifest.permission.POST_NOTIFICATIONS;
        if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[] { permission }, 1);
        }
    }

    // ---------- App 1.6: sign-in, permissions, links, cookies, updates ----------

    private final java.util.concurrent.ExecutorService background = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ExecutorService updates = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean sessionChecking = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean sessionRecheck = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Handler shellHandler = new Handler(Looper.getMainLooper());
    private boolean askedNotifications = false;
    private static final long SESSION_FRESH_MS = 10 * 60_000L;
    private static final long UPDATE_EVERY_MS = 24 * 60 * 60_000L;

    private void pageLoaded(WebView webView) {
        String url = currentPage;
        android.net.Uri page = android.net.Uri.parse(url);
        String scheme = page.getScheme() == null ? "" : page.getScheme();
        if (onCrmPage()) {
            webView.evaluateJavascript(Downloads.NAME_WATCH, null);
            // For a CRM page too old to say signedIn(): ask the CRM who is signed in, once the page has settled.
            shellHandler.postDelayed(() -> confirmSession(false), 3000);
        } else if (("https".equals(scheme) || "http".equals(scheme)) && !"localhost".equals(page.getHost()) && !askedNotifications) {
            // Another company address: no permissions screen there, so notifications are asked as in 1.5.
            askedNotifications = true;
            askForNotifications();
        }
    }

    /** Asks the CRM who is signed in (with the WebView's cookie), then follows sign-in or sign-out. */
    private void confirmSession(boolean force) {
        if (!onCrmPage()) return;
        SessionInfo before = AppSession.get(this);
        if (!force && before != null && AppSession.age(this) < SESSION_FRESH_MS) {
            runOnUiThread(this::maybeOnboard);
            return;
        }
        if (!sessionChecking.compareAndSet(false, true)) {
            // A sign-in reported while a check runs is never dropped: one more check follows, and the running one's
            // answer (perhaps from before the sign-in) is not used.
            if (force) sessionRecheck.set(true);
            return;
        }
        final int beforeId = before == null ? 0 : before.userId;
        final int generation = AlertHttp.generation(this);
        try {
            background.execute(() -> {
                AppSession.Fetch result = AppSession.refresh(this);
                runOnUiThread(() -> {
                    sessionChecking.set(false);
                    if (sessionRecheck.getAndSet(false)) { confirmSession(true); return; }
                    if (isFinishing()) return;
                    // Signed out (or in) on the phone while the CRM was asked: that answer is out of date. A sign-out
                    // stands, so a session the check saved meanwhile is dropped again.
                    if (AlertHttp.generation(this) != generation) {
                        if (AlertHttp.signedOutSeen(this)) AppSession.clear(this);
                        return;
                    }
                    SessionInfo now = AppSession.get(this);
                    if (result == AppSession.Fetch.SIGNED_IN && now != null) {
                        // Another person on this phone: the last person's alerts go first.
                        if (beforeId != 0 && beforeId != now.userId) AlertsHook.signedOut(this);
                        AlertsHook.signedIn(this, now);
                        maybeOnboard();
                    } else if (result == AppSession.Fetch.SIGNED_OUT) {
                        if (now != null) onSignedOut();
                    } else if (now != null) {
                        // Offline: what the phone kept (or the page's own word) is used until the CRM can be asked.
                        maybeOnboard();
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            sessionChecking.set(false);
            sessionRecheck.set(false);
        }
    }

    private void onSignedOut() {
        AppSession.clear(this);
        AlertsHook.signedOut(this);
    }

    /** The permissions screen, once per person on this phone, right after sign-in (and once after updating to 1.6). */
    private void maybeOnboard() {
        if (!visible || !onCrmPage()) return;
        SessionInfo s = AppSession.get(this);
        if (s == null || s.userId == 0 || Permissions.onboarded(this, s.userId)) return;
        Permissions.setOnboarded(this, s.userId);
        startActivity(new Intent(this, PermissionsActivity.class).putExtra(PermissionsActivity.EXTRA_ONBOARDING, true));
    }

    private void flushCookies() {
        try {
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) { }
    }

    // ---------- Update check (GET /public/app-info) ----------

    /** {installed, latest, newer} or {installed, error}. Network: worker thread. */
    private String fetchUpdate() {
        String installed = BuildConfig.VERSION_NAME;
        java.net.HttpURLConnection conn = null;
        try {
            JSONObject out = new JSONObject().put("installed", installed);
            conn = (java.net.HttpURLConnection) new java.net.URL(crmBase() + "/public/app-info").openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return out.put("error", "unavailable").toString();
            JSONObject info = new JSONObject(AppSession.read(conn.getInputStream(), 64 * 1024));
            JSONObject android = info.optJSONObject("android");
            String latest = android == null ? "" : android.optString("version", "");
            return out.put("latest", latest).put("newer", UpdateCheck.isNewer(latest, installed))
                .put("notes", android == null ? "" : android.optString("notes", "")).toString();
        } catch (Exception e) {
            return "{\"installed\":" + JSONObject.quote(installed) + ",\"error\":\"offline\"}";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void reportUpdate(String json) {
        String script = "window.archstoneUpdate && window.archstoneUpdate(" + JSONObject.quote(json) + ")";
        WebView view = getBridge() == null ? null : getBridge().getWebView();
        if (view != null) view.post(() -> view.evaluateJavascript(script, null));
    }

    /** At most once a day, while the CRM is on screen: a newer app is offered with a plain dialog. */
    private void maybeCheckUpdate() {
        if (!onCrmPage()) return;
        android.content.SharedPreferences prefs = getSharedPreferences("archstone-update", MODE_PRIVATE);
        long last = prefs.getLong("checked_at", 0);
        if (System.currentTimeMillis() - last < UPDATE_EVERY_MS) return;
        prefs.edit().putLong("checked_at", System.currentTimeMillis()).apply();
        try {
            updates.execute(() -> {
                String json = fetchUpdate();
                try {
                    JSONObject j = new JSONObject(json);
                    if (!j.optBoolean("newer", false)) return;
                    String latest = j.optString("latest");
                    if (latest.equals(prefs.getString("dismissed", ""))) return;
                    runOnUiThread(() -> offerUpdate(latest));
                } catch (Exception ignored) { }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private void offerUpdate(String latest) {
        if (isFinishing() || !visible) return;
        new androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Update available")
            .setMessage("Archstone Connect " + latest + " is ready (you have " + BuildConfig.VERSION_NAME + "). Download it now?")
            .setPositiveButton("Download", (d, w) -> openDownloadPage())
            .setNegativeButton("Later", (d, w) -> getSharedPreferences("archstone-update", MODE_PRIVATE).edit().putString("dismissed", latest).apply())
            .show();
    }

    /** The APK from the company CRM, in the phone's browser; Android's own installer asks before installing. */
    private void openDownloadPage() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(crmBase() + "/app/download")));
        } catch (RuntimeException e) {
            android.widget.Toast.makeText(this, "Open " + crmBase() + "/app in your browser to update.", android.widget.Toast.LENGTH_LONG).show();
        }
    }

    // ---------- Links that leave the app ----------

    /** Capacitor's WebView client (local files, plugins, error page) with app links sent to the phone's own apps. */
    private final class ShellWebViewClient extends com.getcapacitor.BridgeWebViewClient {
        ShellWebViewClient(Bridge bridge) {
            super(bridge);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
            if (request != null && openOutside(request.getUrl())) return true;
            return super.shouldOverrideUrlLoading(view, request);
        }
    }

    /** True when the link was handed to another app (or refused). */
    private boolean openOutside(android.net.Uri url) {
        if (url == null || !Links.opensOutside(url.getScheme(), url.getHost(), url.getPath())) return false;
        try {
            Intent intent;
            if ("intent".equalsIgnoreCase(url.getScheme())) {
                intent = Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME);
                // Only what a browser would do with it: no named component, no hidden selector, no granted files.
                intent.addCategory(Intent.CATEGORY_BROWSABLE);
                intent.setComponent(null);
                intent.setSelector(null);
                intent.setFlags(intent.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
                try {
                    startActivity(intent);
                } catch (android.content.ActivityNotFoundException e) {
                    String fallback = intent.getStringExtra("browser_fallback_url");
                    if (fallback != null && (fallback.startsWith("https://") || fallback.startsWith("http://"))) {
                        startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(fallback)));
                    } else {
                        throw e;
                    }
                }
            } else {
                startActivity(new Intent(Intent.ACTION_VIEW, url));
            }
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, "No app on this phone can open that link.", android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            // A malformed intent: link refused, the CRM page stays.
        }
        return true;
    }
}
