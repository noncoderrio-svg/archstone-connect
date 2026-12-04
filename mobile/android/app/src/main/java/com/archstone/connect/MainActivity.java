package com.archstone.connect;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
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
    }

    @Override
    public void onPause() {
        visible = false;
        super.onPause();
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
        getBridge().getWebView().addJavascriptInterface(new ArchstoneApp(), "ArchstoneApp");
        // Same as Capacitor's, plus the microphone rule above. Nothing is asked here: the prompt waits for a mic tap.
        getBridge().getWebView().setWebChromeClient(new VoiceChromeClient(getBridge()));
        // Which page is showing, so the call sync bridge answers the CRM only.
        getBridge().addWebViewListener(new com.getcapacitor.WebViewListener() {
            @Override
            public void onPageLoaded(WebView webView) { currentPage = String.valueOf(webView.getUrl()); }
            @Override
            public void onPageStarted(WebView webView) { currentPage = String.valueOf(webView.getUrl()); }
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
