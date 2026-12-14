package com.archstone.connect;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * The ring screen, like an incoming call (ported from the native app's alerts/AlertActivity.kt and
 * ui/alerts/FullScreenAlert.kt, in plain Views): shown over the lock screen for a new lead or a due follow-up, with
 * Call now, Snooze 10 min, Open and Stop ringing. It closes itself after 60 s and the alert stays as a normal
 * notification. Also the hop for the notification's "Call now" and "Open" buttons (Android 12+ doesn't let a receiver
 * open a screen): those ask to unlock first, then open the lead in the app. Not exported.
 */
public class AlertActivity extends Activity {
    public static final String ACTION_RING = "com.archstone.connect.alerts.RING";
    public static final String ACTION_CALL = "com.archstone.connect.alerts.CALL";
    public static final String ACTION_OPEN = "com.archstone.connect.alerts.OPEN";

    private static final ExecutorService NET = Executors.newSingleThreadExecutor();
    private static final int INK = 0xFFF8FAFC;

    private final Handler main = new Handler(Looper.getMainLooper());
    private AlertInfo shown;
    private String phone;
    private int secondsLeft;
    private boolean leaving;
    private ValueAnimator pulse;
    private TextView nameView, detailView, dueView, stopButton, initialsView;
    private View hotView;
    private boolean withName;

    public static Intent ringIntent(Context context, AlertInfo alert) {
        return alert.putInto(new Intent(context, AlertActivity.class).setAction(ACTION_RING));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The admin's screenshot protection covers the ring screen too (it shows the lead's name and project). Lifted
        // only when the signed-in person's CRM setting says screenshots are allowed (kept from /api/auth/me).
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (!AlertSettings.screenBlocked(this)) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        AlertInfo alert = AlertInfo.from(getIntent());
        if (alert == null) { finish(); return; }
        // Signed out: an earlier person's alert never shows (no ring screen, no lead opened).
        if (!alert.test && !AlertHttp.signedIn(this)) { AlertNotifier.cancel(this, alert); finish(); return; }
        shown = alert;
        String action = getIntent().getAction();
        if (ACTION_CALL.equals(action)) { AlertNotifier.cancel(this, alert); openApp(true); return; }
        if (ACTION_OPEN.equals(action)) { AlertNotifier.cancel(this, alert); openApp(false); return; }
        showOverLockScreen();
        KeyguardManager km = getSystemService(KeyguardManager.class);
        boolean locked = km != null && km.isKeyguardLocked();
        withName = !locked || AlertSettings.load(this).nameOnLockScreen;
        setContentView(buildScreen());
        render();
        secondsLeft = (int) (AlertNotifier.RING_MS / 1000);
        main.postDelayed(tick, 1000);
        // The lead's name, source and project for the screen (never the phone number).
        if (alert.kind == AlertInfo.Kind.NEW_LEAD && alert.leadId > 0 && !alert.test) loadLead(null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String action = intent.getAction();
        // A newer alert while this one is showing: show the newer one.
        if (ACTION_RING.equals(action)) { setIntent(intent); recreate(); return; }
        // A tap on a notification, its "Open" or "Call now", or the alarm-clock icon while this screen is on top: Android
        // brings it here instead of onCreate, so it is handled the same way.
        if (ACTION_CALL.equals(action) || ACTION_OPEN.equals(action)) {
            AlertInfo alert = AlertInfo.from(intent);
            if (alert == null) return;
            setIntent(intent);
            AlertNotifier.cancel(this, alert);
            if (!alert.test && !AlertHttp.signedIn(this)) { finish(); return; }
            if (shown == null || shown.leadId != alert.leadId) phone = null; // the number belongs to the lead shown before
            shown = alert;
            openApp(ACTION_CALL.equals(action));
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (pulse != null) pulse.cancel();
        super.onDestroy();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (leaving) return;
            secondsLeft--;
            if (secondsLeft <= 0) {
                AlertNotifier.settle(AlertActivity.this, shown);
                finish();
                return;
            }
            renderStop();
            main.postDelayed(this, 1000);
        }
    };

    private void showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ---- The screen, built in code (no layout files) ----

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(fg);
        b.setBackground(round(bg, dp(28)));
        b.setMinHeight(dp(56));
        b.setStateListAnimator(null);
        return b;
    }

    private View buildScreen() {
        boolean lead = shown.kind == AlertInfo.Kind.NEW_LEAD;
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            lead ? new int[] { 0xFF1E3A8A, 0xFF0F172A } : new int[] { 0xFF92400E, 0xFF1C1917 });
        getWindow().setBackgroundDrawable(bg);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(lead ? 0xFF0F172A : 0xFF1C1917);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setFitsSystemWindows(true);
        col.setPadding(dp(24), dp(20), dp(24), dp(20));

        TextView pill = text(13, INK, true);
        pill.setText(shown.kind == AlertInfo.Kind.NEW_LEAD ? R.string.alerts_pill_lead
            : shown.kind == AlertInfo.Kind.FOLLOW_UP ? R.string.alerts_pill_follow_up : R.string.alerts_pill_soon);
        pill.setLetterSpacing(0.08f);
        pill.setBackground(round(0x29F8FAFC, dp(16)));
        pill.setPadding(dp(14), dp(6), dp(14), dp(6));
        col.addView(pill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        col.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 0.6f));

        FrameLayout ring = new FrameLayout(this);
        View glow = new View(this);
        GradientDrawable glowShape = new GradientDrawable();
        glowShape.setShape(GradientDrawable.OVAL);
        glowShape.setColor(INK);
        glow.setBackground(glowShape);
        glow.setAlpha(0.3f);
        ring.addView(glow, new FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER));
        initialsView = text(40, INK, true);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(0x2EF8FAFC);
        disc.setStroke(dp(2), 0x80F8FAFC);
        initialsView.setBackground(disc);
        ring.addView(initialsView, new FrameLayout.LayoutParams(dp(112), dp(112), Gravity.CENTER));
        col.addView(ring, new LinearLayout.LayoutParams(dp(160), dp(160)));
        pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(900);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            glow.setScaleX(1f + 0.18f * f);
            glow.setScaleY(1f + 0.18f * f);
            glow.setAlpha(0.35f - 0.27f * f);
        });
        pulse.start();

        nameView = text(30, INK, true);
        nameView.setMaxLines(2);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 28) nameView.setAccessibilityHeading(true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(24);
        col.addView(nameView, np);
        detailView = text(16, 0xE6F8FAFC, false);
        LinearLayout.LayoutParams dp8 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dp8.topMargin = dp(8);
        col.addView(detailView, dp8);
        dueView = text(14, 0xCCF8FAFC, false);
        col.addView(dueView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView hot = text(13, Color.WHITE, true);
        hot.setText(R.string.alerts_hot);
        hot.setBackground(round(0xFFDC2626, dp(14)));
        hot.setPadding(dp(12), dp(4), dp(12), dp(4));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(10);
        col.addView(hot, hp);
        hotView = hot;
        if (shown.test) {
            TextView t = text(14, 0xD9F8FAFC, false);
            t.setText(R.string.alerts_test_note);
            col.addView(t, dp8);
        }

        col.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        Button call = button(getString(R.string.alerts_call_now), 0xFF16A34A, Color.WHITE);
        call.setEnabled(shown.leadId > 0);
        call.setAlpha(shown.leadId > 0 ? 1f : 0.5f);
        call.setOnClickListener(v -> { AlertNotifier.cancel(this, shown); openApp(true); });
        col.addView(call, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button snooze = button(getString(R.string.alerts_snooze, AlertNotifier.SNOOZE_MINUTES), 0x33F8FAFC, INK);
        snooze.setOnClickListener(v -> {
            leaving = true;
            AlertActions.snooze(this, shown, null);
            finish();
        });
        Button open = button(getString(R.string.alerts_open), 0x33F8FAFC, INK);
        open.setOnClickListener(v -> { AlertNotifier.cancel(this, shown); openApp(false); });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(56), 1f);
        row.addView(snooze, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(56), 1f);
        half2.leftMargin = dp(12);
        row.addView(open, half2);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(12);
        col.addView(row, rp);

        Button stop = button("", 0x8C000000, INK);
        stop.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        stop.setOnClickListener(v -> {
            leaving = true;
            AlertNotifier.settle(this, shown);
            finish();
        });
        stopButton = stop;
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        sp.topMargin = dp(10);
        stop.setMinWidth(dp(220));
        stop.setPadding(dp(20), 0, dp(20), 0);
        col.addView(stop, sp);
        return col;
    }

    private void render() {
        boolean lead = shown.kind == AlertInfo.Kind.NEW_LEAD;
        String name = withName && !AlertInfo.blank(shown.leadName) ? shown.leadName.trim() : null;
        nameView.setText(name != null ? name : getString(lead ? R.string.alerts_new_lead : R.string.alerts_follow_up_due));
        initialsView.setText(name != null ? initials(name) : (lead ? "+" : "!"));
        StringBuilder detail = new StringBuilder(lead ? "" : shown.typeLabel());
        if (!shown.line().isEmpty()) {
            if (detail.length() > 0) detail.append(" · ");
            detail.append(shown.line());
        }
        detailView.setText(detail);
        detailView.setVisibility(detail.length() > 0 ? View.VISIBLE : View.GONE);
        boolean due = !lead && AlertTime.parse(shown.dueAt) >= 0;
        dueView.setText(due ? getString(R.string.alerts_due, AlertTime.friendly(shown.dueAt, TimeZone.getDefault())) : "");
        dueView.setVisibility(due ? View.VISIBLE : View.GONE);
        hotView.setVisibility(shown.hot() ? View.VISIBLE : View.GONE);
        renderStop();
    }

    private void renderStop() {
        if (stopButton == null) return;
        stopButton.setText(secondsLeft > 0 ? getString(R.string.alerts_stop_seconds, secondsLeft) : getString(R.string.alerts_stop));
    }

    static String initials(String name) {
        StringBuilder b = new StringBuilder();
        for (String part : name.trim().split("\\s+")) {
            if (part.isEmpty()) continue;
            b.append(Character.toUpperCase(part.charAt(0)));
            if (b.length() == 2) break;
        }
        return b.toString();
    }

    // ---- The lead's details, with the person's own sign-in ----

    /** Loads the lead off the main thread; then runs after (on the main thread) whether or not it worked. */
    private void loadLead(Runnable after) {
        final long id = shown.leadId;
        try {
            NET.execute(() -> {
                String name = null, source = null, project = null, temp = null, number = null;
                try {
                    AlertHttp.Reply r = AlertHttp.get("/api/leads/" + id);
                    if (r.ok()) {
                        JSONObject o = new JSONObject(r.body);
                        JSONObject l = o.optJSONObject("lead");
                        JSONObject p = o.optJSONObject("project");
                        if (l != null) {
                            name = FollowUpAlarms.str(l, "name");
                            source = FollowUpAlarms.str(l, "source");
                            temp = FollowUpAlarms.str(l, "temperature");
                            number = dialable(FollowUpAlarms.str(l, "phone"));
                        }
                        if (p != null) project = FollowUpAlarms.str(p, "name");
                    }
                } catch (Exception ignored) {
                    // Offline: the screen keeps what the alert carried.
                }
                final String n = name, s = source, pr = project, t = temp, num = number;
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) { if (after != null) after.run(); return; }
                    if (num != null) phone = num;
                    if (shown.leadId == id) {
                        shown = shown.withLead(n, s, pr, t);
                        if (nameView != null) render();
                    }
                    if (after != null) after.run();
                });
            });
        } catch (RuntimeException e) {
            if (after != null) after.run();
        }
    }

    /** A number the phone's dialer can take; null for a masked number ("98XXXXXX10") or anything odd. */
    static String dialable(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (!t.matches("\\+?[0-9 ()\\-]{6,24}")) return null;
        int digits = 0;
        for (int i = 0; i < t.length(); i++) if (Character.isDigit(t.charAt(i))) digits++;
        return digits >= 6 ? t : null;
    }

    // ---- Leaving: the lead in the app, after the person unlocks (the lead's details are private) ----

    private void openApp(boolean callNow) {
        leaving = true;
        main.removeCallbacks(tick);
        Runnable go = () -> {
            Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(ArchstoneMessagingService.EXTRA_LINK, shown.link());
            try { startActivity(i); } catch (RuntimeException ignored) { }
            // "Call now": the phone's own dialer with the lead's number; the person presses call. Never started from
            // an intent another app could send (this Activity is not exported), and never for a masked number.
            if (callNow && phone != null) {
                try {
                    startActivity(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException ignored) {
                    // No dialer: the lead page is open and has its own call button.
                }
            }
            finish();
        };
        Runnable unlockThenGo = () -> {
            KeyguardManager km = getSystemService(KeyguardManager.class);
            if (km != null && km.isKeyguardLocked() && Build.VERSION.SDK_INT >= 26) {
                km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override public void onDismissSucceeded() { go.run(); }
                    @Override public void onDismissCancelled() { finish(); }
                    @Override public void onDismissError() { go.run(); }
                });
            } else {
                go.run();
            }
        };
        if (callNow && phone == null && shown.leadId > 0 && !shown.test) {
            // The number is fetched now (at most a few seconds); without it the lead page opens on its own.
            final boolean[] done = { false };
            Runnable once = () -> { if (!done[0]) { done[0] = true; unlockThenGo.run(); } };
            main.postDelayed(once, 5000);
            loadLead(once);
        } else {
            unlockThenGo.run();
        }
    }
}
