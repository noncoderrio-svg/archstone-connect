package com.archstone.connect;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * App 1.6: "Allow Archstone to work fully" (ported from the native app's onboarding PermissionsScreen). Shown once
 * after sign-in (and once after updating to 1.6), and any time from the CRM's My Account page.
 *
 * The list is explained before any system prompt. "Allow all" then runs Android's own prompts and system pages one
 * after another; an app cannot grant itself anything. Refusing never blocks the app: the summary says what is off,
 * and each line opens the place to switch it on. The microphone line says plainly when it is used.
 */
public class PermissionsActivity extends AppCompatActivity {
    /** Shown right after sign-in: an introduction, "Allow all" and "Not now". Otherwise the summary straight away. */
    static final String EXTRA_ONBOARDING = "onboarding";
    /** Ask just this one line (the Account page's "Fix" button), then close. */
    static final String EXTRA_FIX = "fix";

    private enum Phase { INTRO, ASKING, SUMMARY }

    private Phase phase = Phase.SUMMARY;
    private boolean onboarding;
    private String fixOnly;
    private List<PermissionList.Item> items;
    private final Deque<PermissionList.Item> queue = new ArrayDeque<>();
    private Ui.Screen screen;

    private final ActivityResultLauncher<String[]> runtime =
        registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> askNext());
    private final ActivityResultLauncher<Intent> page =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> askNext());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The CRM's screenshot rule applies here too.
        SessionInfo s = AppSession.get(this);
        if (s == null || s.screenBlock) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        onboarding = getIntent().getBooleanExtra(EXTRA_ONBOARDING, false);
        fixOnly = getIntent().getStringExtra(EXTRA_FIX);
        items = Permissions.items(this);
        screen = new Ui.Screen(this);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { done(); }
        });
        if (fixOnly != null) {
            fix(fixOnly);
            return;
        }
        phase = onboarding ? Phase.INTRO : Phase.SUMMARY;
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from Settings: show what changed.
        if (fixOnly == null && phase == Phase.SUMMARY) {
            items = Permissions.items(this);
            render();
        }
    }

    // ---------- Asking ----------

    private void allowAll() {
        queue.clear();
        for (PermissionList.Item i : items) if (!Permissions.isGranted(this, i)) queue.add(i);
        phase = Phase.ASKING;
        render();
        askNext();
    }

    private void askNext() {
        if (isFinishing()) return;
        PermissionList.Item next = queue.poll();
        if (next == null) {
            if (fixOnly != null) { finish(); return; }
            phase = Phase.SUMMARY;
            items = Permissions.items(this);
            render();
            return;
        }
        if (Permissions.isGranted(this, next)) { askNext(); return; }
        switch (next.kind) {
            case RUNTIME: {
                String[] ask = Permissions.toAsk(this, next);
                if (ask.length == 0) {
                    // Nothing for Android's prompt to ask, yet it is off (notifications switched off for the app or an
                    // alert channel, or Android 7 to 12 where notifications have no prompt): its settings page instead.
                    if (!openSettingsPage(next)) {
                        if (fixOnly != null) { Permissions.openSettings(this, next); finish(); return; }
                        askNext();
                    }
                    return;
                }
                if (fixOnly != null && Permissions.blocked(this, ask)) {
                    // Android will not show its prompt again: only the settings page can switch it on.
                    Permissions.openSettings(this, next);
                    finish();
                    return;
                }
                Permissions.markAsked(this, ask);
                runtime.launch(ask);
                return;
            }
            case SCREEN: {
                Intent intent = Permissions.requestScreen(this, next);
                if (intent == null) { askNext(); return; }
                try {
                    page.launch(intent);
                } catch (RuntimeException e) {
                    // This phone has no such page (ActivityNotFoundException) or refused it: go on with the next line.
                    askNext();
                }
                return;
            }
            default:
                // Guidance lines are never pushed in "Allow all"; the Fix button opens their page.
                if (fixOnly != null) {
                    Permissions.openSettings(this, next);
                    finish();
                    return;
                }
                askNext();
        }
    }

    /** Opens the first settings page this phone has for the line, coming back to askNext. False when none opened. */
    private boolean openSettingsPage(PermissionList.Item item) {
        for (Intent intent : Permissions.settingsPages(this, item)) {
            try {
                page.launch(intent);
                return true;
            } catch (RuntimeException e) {
                // ActivityNotFoundException or SecurityException: try the next page.
            }
        }
        return false;
    }

    private void fix(String id) {
        PermissionList.Item item = PermissionList.find(items, id);
        if (item == null || Permissions.isGranted(this, item)) { finish(); return; }
        // A plain, see-through screen while Android asks.
        screen.content.addView(Ui.title(this, item.title));
        screen.content.addView(Ui.lead(this, item.why));
        queue.clear();
        queue.add(item);
        askNext();
    }

    // ---------- Drawing ----------

    private void render() {
        LinearLayout c = screen.content;
        c.removeAllViews();
        screen.bottom.removeAllViews();
        boolean allOn = true;
        for (PermissionList.Item i : items) if (!i.optional && !Permissions.isGranted(this, i)) allOn = false;

        if (onboarding) {
            c.addView(Ui.title(this, "Allow Archstone to work fully"));
            String lead;
            if (phase == Phase.SUMMARY) {
                lead = allOn ? "All set. Everything is allowed."
                    : "You can switch these on any time in the CRM: My Account, Phone permissions.";
            } else {
                lead = "Android will ask you about each of these next. Here is why the app needs them. Nothing is switched on without your OK.";
            }
            c.addView(Ui.lead(this, lead));
        } else {
            c.addView(Ui.topBar(this, "App permissions"));
            c.addView(Ui.lead(this, "What Archstone may use on this phone. Tap one that isn't allowed to switch it on."));
        }

        for (PermissionList.Item item : items) c.addView(row(item));

        SessionInfo s = AppSession.get(this);
        if (phase == Phase.SUMMARY && s != null && s.callSyncVisible() && Build.VERSION.SDK_INT >= 26) {
            c.addView(callSyncCard());
            c.addView(recordingsCard(s));
        }

        switch (phase) {
            case INTRO:
                screen.bottom.addView(Ui.button(this, "Allow all", Ui.Style.PRIMARY, v -> allowAll()));
                screen.bottom.addView(Ui.button(this, "Not now", Ui.Style.GHOST, v -> { phase = Phase.SUMMARY; render(); }));
                break;
            case ASKING:
                Button wait = Ui.button(this, "Asking…", Ui.Style.PRIMARY, null);
                Ui.enable(wait, false);
                screen.bottom.addView(wait);
                break;
            default:
                if (!allOn) {
                    screen.bottom.addView(Ui.button(this, "Ask again for the ones not allowed", Ui.Style.SECONDARY, v -> allowAll()));
                }
                screen.bottom.addView(Ui.button(this, onboarding ? "Continue" : "Done", Ui.Style.PRIMARY, v -> done()));
        }
    }

    private LinearLayout row(PermissionList.Item item) {
        boolean showStatus = phase == Phase.SUMMARY;
        boolean ok = Permissions.isGranted(this, item);
        boolean refused = showStatus && !ok && !item.optional;
        LinearLayout card = Ui.card(this, refused ? Ui.CARD_WARN : Ui.CARD);
        card.addView(Ui.text(this, item.title, 17, Ui.INK, true));
        TextView why = Ui.text(this, item.why, 14, Ui.MUTED, false);
        why.setPadding(0, Ui.dp(this, 2), 0, 0);
        card.addView(why);
        if (showStatus) {
            if (ok) card.addView(Ui.pill(this, "✓ Allowed", Ui.OK));
            else if (item.optional) card.addView(Ui.pill(this, "Optional — tap to switch on", Ui.MUTED));
            else card.addView(Ui.pill(this, "Not allowed — tap to switch on", Ui.WARN));
            if (!ok) {
                card.setClickable(true);
                card.setFocusable(true);
                card.setContentDescription(item.title + ". Not allowed. Double tap to switch on.");
                card.setOnClickListener(v -> askOne(item));
            }
        }
        return card;
    }

    /** One refused line: Android's prompt if it will still show, else the settings page. */
    private void askOne(PermissionList.Item item) {
        if (item.kind == PermissionList.Kind.RUNTIME) {
            String[] ask = Permissions.toAsk(this, item);
            if (ask.length > 0 && !Permissions.blocked(this, ask)) {
                Permissions.markAsked(this, ask);
                queue.clear();
                phase = Phase.ASKING;
                render();
                runtime.launch(ask);
                return;
            }
        }
        if (!Permissions.openSettings(this, item)) {
            android.widget.Toast.makeText(this, "Could not open the settings page on this phone.", android.widget.Toast.LENGTH_LONG).show();
        }
    }

    /** Call sync needs to be connected once with the CRM (its own screens, unchanged from app 1.5). */
    private LinearLayout callSyncCard() {
        LinearLayout card = Ui.card(this, Ui.CARD);
        boolean signedIn = false;
        try {
            com.archstone.callsync.Store store = new com.archstone.callsync.Store(this);
            signedIn = store.getSignedIn() && store.getToken() != null;
        } catch (RuntimeException ignored) { }
        card.addView(Ui.text(this, signedIn ? "Call sync is on" : "Turn on call sync", 17, Ui.INK, true));
        card.addView(Ui.text(this, signedIn
            ? "Your calls are saved to the right lead after each call."
            : "Connect this phone once so your calls are saved to the right lead. Recordings from your phone's own recorder are uploaded too; the app itself never records.",
            14, Ui.BODY, false));
        final boolean on = signedIn;
        card.addView(Ui.small(this, on ? "Open call sync" : "Connect call sync", Ui.Style.SECONDARY, v -> {
            if (on) {
                startActivity(new Intent(this, com.archstone.callsync.MainActivity.class));
            } else {
                // Connecting needs a one-time code the CRM issues to the signed-in page (My Account, Call sync).
                openInCrm("/account#call-sync");
            }
        }));
        return card;
    }

    private LinearLayout recordingsCard(SessionInfo s) {
        LinearLayout card = Ui.card(this, Ui.CARD);
        card.addView(Ui.text(this, "Call recordings", 17, Ui.INK, true));
        card.addView(Ui.text(this, s.recordingsOn()
            ? "Check that your phone's own recorder is on and that the app found its folder."
            : "Recording upload is off. " + s.recordingsOffLine(), 14, Ui.BODY, false));
        card.addView(Ui.small(this, "Set up call recordings", Ui.Style.SECONDARY,
            v -> startActivity(new Intent(this, RecordingsActivity.class))));
        return card;
    }

    private void openInCrm(String link) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(ArchstoneMessagingService.EXTRA_LINK, link);
        startActivity(open);
        finish();
    }

    private void done() {
        SessionInfo s = AppSession.get(this);
        if (s != null) Permissions.setOnboarded(this, s.userId);
        // Employees go on to the call recordings set-up once, right after the permissions (native onboarding order).
        if (onboarding && s != null && s.callSyncVisible() && Build.VERSION.SDK_INT >= 26
            && !Permissions.prefs(this).getBoolean("recordings_onboarded_" + s.userId, false)) {
            Permissions.prefs(this).edit().putBoolean("recordings_onboarded_" + s.userId, true).apply();
            startActivity(new Intent(this, RecordingsActivity.class).putExtra(RecordingsActivity.EXTRA_ONBOARDING, true));
        }
        finish();
    }
}
