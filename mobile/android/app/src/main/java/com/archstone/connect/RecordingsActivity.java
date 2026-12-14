package com.archstone.connect;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import com.archstone.callsync.CallSyncAudience;
import com.archstone.callsync.CheckResult;
import com.archstone.callsync.CheckState;
import com.archstone.callsync.CheckStep;
import com.archstone.callsync.Detection;
import com.archstone.callsync.FolderCandidate;
import com.archstone.callsync.FolderInUse;
import com.archstone.callsync.FolderInfo;
import com.archstone.callsync.FolderState;
import com.archstone.callsync.RecorderGuide;
import com.archstone.callsync.RecordingSetup;
import com.archstone.callsync.SelfCheck;
import com.archstone.callsync.SetupStatus;
import com.archstone.callsync.Store;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * App 1.6: Call recordings, for employees only (ported from the native RecordingsScreen and RecordingCheckScreen).
 *
 * Set-up: finds the folder the phone's own call recorder saves to, or lets the employee choose it in Android's folder
 * picker (a read-only permission that lasts), and shows what it holds. "Test call recording" checks each step from
 * the call list to the upload and can send the result to the admin.
 *
 * Over call sync's own engine (com.archstone.callsync RecordingSetup and SelfCheck). This app never records audio and
 * never uses the microphone here, and never asks for "All files access". Every slow call runs off the main thread.
 */
public class RecordingsActivity extends AppCompatActivity {
    static final String EXTRA_CHECK = "check";
    static final String EXTRA_ONBOARDING = "onboarding";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui.Screen screen;
    private boolean checkMode;
    private boolean allowed;
    private SessionInfo session;
    private RecordingSetup setup;

    // Set-up state
    private SetupStatus status;
    private FolderInfo autoInfo;
    private final Map<String, FolderInfo> manualInfo = new HashMap<>();
    private String busy = "";
    private volatile boolean firstOpen = true;

    // Check state
    private volatile SelfCheck check;
    private final LinkedHashMap<CheckStep, CheckResult> results = new LinkedHashMap<>();
    private final List<CheckStep> shown = new ArrayList<>();
    private CheckStep runningStep;
    private boolean includeUpload = true;
    private boolean running;
    private boolean sending;
    private String reportLine = "";
    /** A fix opened a settings page or the call sync screens: run that step again when the employee is back. */
    private CheckStep rerunOnResume;
    /** The fix that opened the folder picker, run again after a folder is chosen. */
    private CheckStep pickerFor;

    private final ActivityResultLauncher<Uri> picker =
        registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), this::onFolderPicked);
    private final ActivityResultLauncher<String[]> permission =
        registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), r -> afterPermission());
    private CheckStep permissionFor;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = AppSession.get(this);
        if (session == null || session.screenBlock) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        checkMode = getIntent().getBooleanExtra(EXTRA_CHECK, false);
        screen = new Ui.Screen(this);
        // Employees only: admins are never tracked. The server's callSync flag decides; the role rule always holds.
        allowed = Build.VERSION.SDK_INT >= 26 && session != null && session.callSyncVisible()
            && CallSyncAudience.INSTANCE.appliesTo(session.role);
        if (!allowed) {
            renderNotAllowed();
            return;
        }
        setup = new RecordingSetup(this);
        if (checkMode) startCheck(); else refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!allowed) return;
        if (checkMode) {
            if (rerunOnResume != null && !running) {
                CheckStep s = rerunOnResume;
                rerunOnResume = null;
                rerun(s);
            }
        } else if (!firstOpen && busy.isEmpty()) {
            refresh();
        }
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void ui(Runnable r) {
        main.post(() -> { if (!isFinishing() && !isDestroyed()) r.run(); });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void renderNotAllowed() {
        LinearLayout c = screen.content;
        c.removeAllViews();
        c.addView(Ui.topBar(this, checkMode ? "Test call recording" : "Call recordings"));
        String why;
        if (Build.VERSION.SDK_INT < 26) why = "Call sync needs Android 8 or later. This phone is older.";
        else if (session == null) why = "Sign in to the CRM in this app first.";
        else if (!session.isEmployee()) why = CallSyncAudience.NOT_FOR_ADMINS;
        else if (!session.on("calls")) why = "Calls are switched off for the company (Settings, Features).";
        else why = session.callSyncReason.isEmpty() ? "Call sync is not used for you." : session.callSyncReason;
        LinearLayout card = Ui.card(this, Ui.CARD);
        card.addView(Ui.text(this, "Not for you", 17, Ui.INK, true));
        card.addView(Ui.text(this, why, 14, Ui.BODY, false));
        c.addView(card);
        screen.bottom.removeAllViews();
        screen.bottom.addView(Ui.button(this, "Close", Ui.Style.SECONDARY, v -> finish()));
    }

    // =====================================================================================================
    // Set-up
    // =====================================================================================================

    private void refresh() {
        worker.execute(() -> {
            SetupStatus s = setup.status();
            ui(() -> { status = s; renderSetup(); });
            // First set-up: search once by itself when nothing was ever searched and no folder is set.
            boolean search = firstOpen && "none".equals(s.getMode()) && s.getLastDetection() == null && s.getCanReadAudio();
            firstOpen = false;
            if (search) {
                ui(this::find);
                return;
            }
            readFolders();
        });
    }

    /** What each folder in use holds (file count, newest file, calls matched). Slow: reads the folders. Worker thread. */
    private void readFolders() {
        SetupStatus s = setup.status();
        FolderInfo auto = null;
        Map<String, FolderInfo> manual = new HashMap<>();
        try {
            if ("auto".equals(s.getMode())) auto = setup.autoFolderInfo();
            if ("manual".equals(s.getMode())) {
                for (FolderInUse f : s.getFolders()) {
                    if (f.getUri() == null) continue;
                    try { manual.put(f.getUri(), setup.folderInfo(f.getUri())); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        final FolderInfo a = auto;
        ui(() -> {
            status = s;
            autoInfo = a;
            manualInfo.clear();
            manualInfo.putAll(manual);
            renderSetup();
        });
    }

    private void slow(String kind, Runnable work) {
        busy = kind;
        renderSetup();
        worker.execute(() -> {
            try { work.run(); } catch (Exception ignored) { }
            ui(() -> busy = "");
            readFolders();
        });
    }

    private void find() {
        slow("finding", () -> setup.detect(true));
    }

    private void openPicker(CheckStep forStep) {
        pickerFor = forStep;
        Uri start = null;
        try { start = setup.initialPickerUri(); } catch (Exception ignored) { }
        try {
            picker.launch(start);
        } catch (RuntimeException e) {
            toast("This phone has no folder picker.");
        }
    }

    private void onFolderPicked(Uri uri) {
        CheckStep step = pickerFor;
        pickerFor = null;
        if (uri == null) return;
        if (checkMode) {
            worker.execute(() -> {
                FolderInfo info = setup.addManualFolder(uri);
                ui(() -> {
                    if (info == null) toast("Android did not let the app read that folder. Pick another folder.");
                    else if (step != null) rerun(step);
                });
            });
            return;
        }
        busy = "adding";
        renderSetup();
        worker.execute(() -> {
            FolderInfo info = null;
            try { info = setup.addManualFolder(uri); } catch (Exception ignored) { }
            final FolderInfo picked = info;
            ui(() -> {
                busy = "";
                if (picked == null) toast("Android did not let the app read that folder. Pick another folder.");
                else toast(describe(picked));
            });
            readFolders();
        });
    }

    private String describe(FolderInfo f) {
        if (!f.getReadable()) return f.getLabel() + ": can't be read now.";
        StringBuilder b = new StringBuilder();
        b.append(f.getFiles()).append(f.getFiles() == 1 ? " recording" : " recordings").append(" in the last 30 days");
        if (f.getNewestMs() != null) b.append(", newest ").append(Ui.ago(f.getNewestMs()));
        b.append(". ").append(f.getMatchedCalls()).append(f.getMatchedCalls() == 1 ? " matches" : " match").append(" your calls.");
        return b.toString();
    }

    private void renderSetup() {
        LinearLayout c = screen.content;
        c.removeAllViews();
        screen.bottom.removeAllViews();
        c.addView(Ui.topBar(this, "Call recordings"));
        c.addView(Ui.lead(this, "Your phone's own call recorder saves each call. The app finds those files and uploads them to the right lead. The app itself never records."));

        c.addView(statusCard());
        if (status == null) {
            c.addView(Ui.text(this, "Reading this phone…", 14, Ui.MUTED, false));
            return;
        }

        // 1. The phone's recorder
        RecorderGuide guide = status.getGuide();
        c.addView(Ui.section(this, "1. Your phone's call recorder"));
        LinearLayout rec = Ui.card(this, Ui.CARD);
        rec.addView(Ui.text(this, guide.getHowToRecord(), 14, Ui.BODY, false));
        if (guide.getPrivateNote() != null) {
            TextView note = Ui.text(this, guide.getPrivateNote(), 14, Ui.WARN, false);
            note.setPadding(0, Ui.dp(this, 6), 0, 0);
            rec.addView(note);
        }
        rec.addView(Ui.small(this, "Open call recording settings", Ui.Style.SECONDARY, v -> {
            if (!setup.openRecorderSettings(this)) toast("Could not open the Phone app's settings.");
        }));
        c.addView(rec);

        // 2. The folder
        c.addView(Ui.section(this, "2. Recordings folder"));
        c.addView(folderCard());

        // 3. Keep it running
        if (!SelfCheck.Companion.autostartIntents(setup.getBrand()).isEmpty()) {
            c.addView(Ui.section(this, "3. Keep it running"));
            LinearLayout auto = Ui.card(this, Ui.CARD);
            auto.addView(Ui.text(this, "This phone stops apps in the background unless Autostart is on for Archstone Connect.", 14, Ui.BODY, false));
            auto.addView(Ui.small(this, "Open Autostart", Ui.Style.SECONDARY, v -> {
                if (!SelfCheck.Companion.openAutostart(this, setup.getBrand())) toast("Could not open the Autostart page.");
            }));
            c.addView(auto);
        }

        screen.bottom.addView(Ui.button(this, "Test call recording", Ui.Style.PRIMARY,
            v -> startActivity(new Intent(this, RecordingsActivity.class).putExtra(EXTRA_CHECK, true))));
        if (getIntent().getBooleanExtra(EXTRA_ONBOARDING, false)) {
            screen.bottom.addView(Ui.button(this, "Done", Ui.Style.GHOST, v -> finish()));
        }
    }

    private LinearLayout statusCard() {
        LinearLayout card = Ui.card(this, session.recordingsOn() ? Ui.CARD : Ui.CARD_WARN);
        Store store = new Store(this);
        boolean connected = store.getSignedIn() && store.getToken() != null;
        card.addView(Ui.text(this, connected ? "Call sync is connected" : "Call sync is not connected yet", 17, Ui.INK, true));
        if (!session.recordingsOn()) {
            card.addView(Ui.text(this, "Recording upload is off. " + session.recordingsOffLine() + " Your calls are still saved to leads.", 14, Ui.WARN, false));
        } else {
            long last = store.getLastGoodSyncAt() > 0 ? store.getLastGoodSyncAt() : store.getLastSyncAt();
            card.addView(Ui.text(this, last > 0 ? "Last sync " + Ui.ago(last) + "." : "No sync yet.", 14, Ui.BODY, false));
        }
        String notice = !session.notice.isEmpty() ? session.notice : store.getNotice();
        if (notice != null && !notice.isEmpty()) {
            TextView n = Ui.text(this, notice, 13, Ui.MUTED, false);
            n.setPadding(0, Ui.dp(this, 6), 0, 0);
            card.addView(n);
        }
        if (!connected) {
            card.addView(Ui.small(this, "Connect call sync", Ui.Style.SECONDARY, v -> openInCrm("/account#call-sync")));
        }
        return card;
    }

    private LinearLayout folderCard() {
        Detection detection = status.getLastDetection();
        RecordingLogic.FolderCard kind = RecordingLogic.card(status.getMode(), detection != null && detection.getFound());
        LinearLayout card = Ui.card(this, Ui.CARD);
        boolean idle = busy.isEmpty();

        if ("finding".equals(busy)) card.addView(Ui.text(this, "Looking for your recordings…", 14, Ui.MUTED, false));
        else if ("adding".equals(busy)) card.addView(Ui.text(this, "Reading the folder…", 14, Ui.MUTED, false));
        else if ("resetting".equals(busy)) card.addView(Ui.text(this, "Going back to automatic…", 14, Ui.MUTED, false));

        switch (kind) {
            case MANUAL:
                card.addView(Ui.text(this, "Folders you chose", 16, Ui.INK, true));
                for (FolderInUse f : status.getFolders()) {
                    TextView label = Ui.text(this, f.getLabel(), 15, Ui.INK, false);
                    label.setPadding(0, Ui.dp(this, 10), 0, 0);
                    card.addView(label);
                    FolderInfo info = f.getUri() == null ? null : manualInfo.get(f.getUri());
                    card.addView(Ui.text(this, info == null ? "Reading…" : describe(info), 13, Ui.MUTED, false));
                    if (f.getUri() != null) {
                        String uri = f.getUri();
                        Button remove = Ui.small(this, "Remove", Ui.Style.DANGER, v -> slow("removing", () -> setup.removeManualFolder(uri)));
                        Ui.enable(remove, idle);
                        card.addView(remove);
                    }
                }
                addButtons(card, idle, "Add another folder", true);
                Button reset = Ui.small(this, "Reset to automatic", Ui.Style.GHOST, v -> slow("resetting", () -> setup.resetToAutomatic()));
                Ui.enable(reset, idle);
                card.addView(reset);
                break;
            case AUTO:
                String label = status.getFolders().isEmpty() ? "Found folder" : status.getFolders().get(0).getLabel();
                card.addView(Ui.text(this, "Found: " + label, 16, Ui.INK, true));
                card.addView(Ui.text(this, autoInfo == null ? "Reading…" : describe(autoInfo), 13, Ui.MUTED, false));
                addButtons(card, idle, "Choose folder", false);
                break;
            case CANDIDATES:
                card.addView(Ui.text(this, "Which folder has your call recordings?", 16, Ui.INK, true));
                List<FolderCandidate> list = detection.getCandidates();
                for (int i = 0; i < Math.min(3, list.size()); i++) {
                    FolderCandidate cand = list.get(i);
                    TextView t = Ui.text(this, cand.getFolder(), 15, Ui.INK, false);
                    t.setPadding(0, Ui.dp(this, 10), 0, 0);
                    card.addView(t);
                    card.addView(Ui.text(this, cand.getFiles() + " files, " + cand.getMatchedCalls() + " match your calls, newest "
                        + Ui.ago(cand.getNewestMs()), 13, Ui.MUTED, false));
                    Button use = Ui.small(this, "Use this folder", Ui.Style.SECONDARY, v -> slow("adding", () -> setup.useCandidate(cand)));
                    Ui.enable(use, idle);
                    card.addView(use);
                }
                addButtons(card, idle, "Choose folder", false);
                break;
            default:
                card.addView(Ui.text(this, "No recordings folder found yet", 16, Ui.INK, true));
                card.addView(Ui.text(this, "Make one test call with the recorder on, then tap Find again. Usually: "
                    + status.getGuide().getUsualFolder(), 13, Ui.MUTED, false));
                addButtons(card, idle, "Choose folder", false);
        }

        // The audio permission is only needed to search; chosen folders are read through the picker's own permission.
        if (!status.getCanReadAudio() && kind != RecordingLogic.FolderCard.MANUAL) {
            TextView ask = Ui.text(this, "Allow access to audio files so the app can find the recordings.", 14, Ui.WARN, false);
            ask.setPadding(0, Ui.dp(this, 10), 0, 0);
            card.addView(ask);
            card.addView(Ui.small(this, "Allow audio files", Ui.Style.PRIMARY, v -> {
                permissionFor = null;
                askPermission(PermissionList.recordingsPermission(Build.VERSION.SDK_INT));
            }));
        }
        FolderState state = status.getHealth().getState();
        if (state == FolderState.STALE || state == FolderState.MISSING) {
            TextView warn = Ui.text(this, status.getHealth().getMessage(), 14, Ui.WARN, false);
            warn.setPadding(0, Ui.dp(this, 10), 0, 0);
            card.addView(warn);
        }
        return card;
    }

    private void addButtons(LinearLayout card, boolean idle, String chooseLabel, boolean manual) {
        if (!manual) {
            Button again = Ui.small(this, "Find again", Ui.Style.SECONDARY, v -> find());
            Ui.enable(again, idle);
            card.addView(again);
        }
        Button choose = Ui.small(this, chooseLabel, Ui.Style.SECONDARY, v -> openPicker(null));
        Ui.enable(choose, idle);
        card.addView(choose);
    }

    private void askPermission(String p) {
        String[] ask = { p };
        if (Permissions.blocked(this, ask)) {
            // Android will not ask again: the app's settings page.
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException e) {
                toast("Could not open the app's settings.");
            }
            if (permissionFor != null) rerunOnResume = permissionFor;
            return;
        }
        Permissions.markAsked(this, ask);
        permission.launch(ask);
    }

    private void afterPermission() {
        if (checkMode) {
            CheckStep s = permissionFor;
            permissionFor = null;
            if (s != null) rerun(s);
        } else {
            refresh();
        }
    }

    private void openInCrm(String link) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(ArchstoneMessagingService.EXTRA_LINK, link);
        startActivity(open);
        finish();
    }

    // =====================================================================================================
    // Test call recording
    // =====================================================================================================

    private void startCheck() {
        worker.execute(() -> {
            SelfCheck engine = new SelfCheck(this);
            List<CheckStep> steps = engine.steps();
            ui(() -> {
                check = engine;
                shown.clear();
                for (CheckStep s : steps) if (includeUpload || s != CheckStep.TEST_UPLOAD) shown.add(s);
                renderCheck();
            });
        });
    }

    private void setIncludeUpload(boolean on) {
        if (running) return;
        includeUpload = on;
        worker.execute(() -> {
            List<CheckStep> steps = (check == null ? new SelfCheck(this) : check).steps();
            ui(() -> {
                shown.clear();
                for (CheckStep s : steps) if (includeUpload || s != CheckStep.TEST_UPLOAD) shown.add(s);
                if (!on) results.remove(CheckStep.TEST_UPLOAD);
                renderCheck();
            });
        });
    }

    /** Runs every step from the top, with a fresh check (the latest call and its match are looked up again). */
    private void runAll() {
        if (running) return;
        results.clear();
        reportLine = "";
        check = null;
        runSteps(new ArrayList<>(shown), true);
    }

    /** Runs one step again (after its fix), then the later steps that build on it. */
    private void rerun(CheckStep step) {
        if (running) return;
        List<String> names = new ArrayList<>();
        for (CheckStep s : shown) names.add(s.name());
        List<CheckStep> todo = new ArrayList<>();
        for (String n : RecordingLogic.rerunFrom(step.name(), names)) todo.add(CheckStep.valueOf(n));
        for (CheckStep s : todo) results.remove(s);
        reportLine = "";
        runSteps(todo, false);
    }

    private void runSteps(List<CheckStep> steps, boolean fresh) {
        running = true;
        renderCheck();
        worker.execute(() -> {
            if (fresh || check == null) check = new SelfCheck(this);
            for (CheckStep s : steps) {
                if (Thread.currentThread().isInterrupted()) return;
                ui(() -> { runningStep = s; renderCheck(); });
                CheckResult r;
                try {
                    r = check.run(s);
                } catch (Exception e) {
                    r = new CheckResult(s, CheckState.FAIL, "Could not check: " + e.getMessage(),
                        com.archstone.callsync.FixAction.RETRY, "Try again", null);
                }
                final CheckResult result = r;
                ui(() -> { results.put(s, result); renderCheck(); });
            }
            ui(() -> { running = false; runningStep = null; renderCheck(); });
        });
    }

    private void renderCheck() {
        LinearLayout c = screen.content;
        c.removeAllViews();
        screen.bottom.removeAllViews();
        c.addView(Ui.topBar(this, "Test call recording"));
        List<String> states = new ArrayList<>();
        for (CheckStep s : shown) {
            CheckResult r = results.get(s);
            states.add(r == null ? null : r.getState().name());
        }
        c.addView(Ui.lead(this, RecordingLogic.summary(states, running)));
        if (!session.recordingsOn()) {
            LinearLayout off = Ui.card(this, Ui.CARD_WARN);
            off.addView(Ui.text(this, "Recording upload is off. " + session.recordingsOffLine(), 14, Ui.WARN, false));
            c.addView(off);
        }

        CheckBox upload = new CheckBox(this);
        upload.setText("Upload the latest call's recording as a test");
        upload.setTextColor(Ui.BODY);
        upload.setChecked(includeUpload);
        upload.setEnabled(!running);
        upload.setMinHeight(Ui.dp(this, 48));
        upload.setOnCheckedChangeListener((b, on) -> setIncludeUpload(on));
        c.addView(upload);

        for (CheckStep s : shown) c.addView(checkRow(s));

        if (!reportLine.isEmpty()) {
            LinearLayout r = Ui.card(this, Ui.CARD);
            r.addView(Ui.text(this, reportLine, 14, Ui.BODY, false));
            c.addView(r);
        }

        Button run = Ui.button(this, running ? "Checking…" : results.isEmpty() ? "Start the test" : "Run again", Ui.Style.PRIMARY, v -> runAll());
        Ui.enable(run, !running && check != null);
        screen.bottom.addView(run);
        if (!results.isEmpty() && !running) {
            Button send = Ui.button(this, sending ? "Sending…" : "Send report to admin", Ui.Style.SECONDARY, v -> sendReport());
            Ui.enable(send, !sending);
            screen.bottom.addView(send);
        }
    }

    private LinearLayout checkRow(CheckStep step) {
        CheckResult r = results.get(step);
        boolean failed = r != null && r.getState() == CheckState.FAIL;
        LinearLayout card = Ui.card(this, failed ? Ui.CARD_WARN : Ui.CARD);
        card.addView(Ui.text(this, step.getTitle(), 16, Ui.INK, true));
        if (r == null) {
            card.addView(Ui.pill(this, step == runningStep ? "Checking…" : "Waiting", Ui.MUTED));
            return card;
        }
        switch (r.getState()) {
            case OK: card.addView(Ui.pill(this, "✓ OK", Ui.OK)); break;
            case FAIL: card.addView(Ui.pill(this, "Needs a fix", Ui.BAD)); break;
            case WARN: card.addView(Ui.pill(this, "Check this", Ui.WARN)); break;
            case INFO: card.addView(Ui.pill(this, "Info", Ui.BRAND)); break;
            default: card.addView(Ui.pill(this, "Skipped", Ui.MUTED));
        }
        TextView detail = Ui.text(this, r.getDetail(), 14, Ui.BODY, false);
        detail.setPadding(0, Ui.dp(this, 6), 0, 0);
        card.addView(detail);
        RecordingLogic.Fix fix = RecordingLogic.fix(r.getFix().name(), r.getPermission() != null);
        if (!r.getOk() && fix != RecordingLogic.Fix.NONE && !running) {
            String label = r.getFixLabel() != null ? r.getFixLabel() : "Fix";
            card.addView(Ui.small(this, label, Ui.Style.PRIMARY, v -> doFix(r, fix)));
        }
        return card;
    }

    private void doFix(CheckResult r, RecordingLogic.Fix fix) {
        CheckStep step = r.getStep();
        switch (fix) {
            case PERMISSION:
                permissionFor = step;
                askPermission(r.getPermission());
                break;
            case FOLDER_PICKER:
                openPicker(step);
                break;
            case OPEN_SETUP:
                rerunOnResume = step;
                startActivity(new Intent(this, RecordingsActivity.class));
                break;
            case SETTINGS_PAGE:
                rerunOnResume = step;
                if (!openSettingsFor(r.getFix().name())) { rerunOnResume = null; toast("Could not open that settings page on this phone."); }
                break;
            case CONNECT:
                rerunOnResume = step;
                Store store = new Store(this);
                if (store.getSignedIn() && store.getToken() != null) {
                    startActivity(new Intent(this, com.archstone.callsync.MainActivity.class));
                } else {
                    openInCrm("/account#call-sync");
                }
                break;
            case RETRY:
                rerun(step);
                break;
            default:
                break;
        }
    }

    private boolean openSettingsFor(String fixAction) {
        switch (fixAction) {
            case "OPEN_NOTIFICATION_SETTINGS": return SelfCheck.Companion.openNotificationSettings(this);
            case "OPEN_BATTERY_SETTINGS": return SelfCheck.Companion.openBatterySettings(this);
            case "OPEN_AUTOSTART_SETTINGS": return SelfCheck.Companion.openAutostart(this, setup.getBrand());
            case "OPEN_RECORDER_SETTINGS": return setup.openRecorderSettings(this);
            default:
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
        }
    }

    /** "Send report to admin": the results as this phone's device report. Says "Sent" only after the CRM answered. */
    private void sendReport() {
        if (sending || results.isEmpty() || check == null) return;
        sending = true;
        reportLine = "";
        renderCheck();
        List<CheckResult> list = new ArrayList<>(results.values());
        SelfCheck engine = check;
        worker.execute(() -> {
            String line;
            try {
                JSONObject answer = engine.sendReport(list);
                StringBuilder b = new StringBuilder(RecordingLogic.verdict(answer.optString("status")));
                JSONArray reasons = answer.optJSONArray("reasons");
                if (reasons != null) {
                    for (int i = 0; i < reasons.length(); i++) {
                        String reason = reasons.optString(i);
                        if (!reason.trim().isEmpty()) b.append("\n• ").append(reason.trim());
                    }
                }
                line = b.toString();
            } catch (Exception e) {
                String m = e.getMessage();
                line = "Not sent. " + (m == null || m.isEmpty() ? "Check the internet and try again." : m);
            }
            final String shownLine = line;
            ui(() -> { sending = false; reportLine = shownLine; renderCheck(); });
        });
    }
}
