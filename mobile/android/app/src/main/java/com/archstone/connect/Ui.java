package com.archstone.connect;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * App 1.6: the app's own screens (permissions, call recordings) built in code, in the CRM's dark colours, so they
 * need no layout files. Big touch targets (48 dp and up), plain words.
 */
final class Ui {
    private Ui() {}

    static final int BG = 0xFF15181E;
    static final int CARD = 0xFF1F242D;
    static final int CARD_WARN = 0xFF3A2E14;
    static final int LINE = 0xFF2C323D;
    static final int INK = 0xFFF3F4F6;
    static final int BODY = 0xFFD1D5DB;
    static final int MUTED = 0xFF9AA3AF;
    static final int BRAND = 0xFF3B82F6;
    static final int OK = 0xFF22C55E;
    static final int WARN = 0xFFF59E0B;
    static final int BAD = 0xFFEF4444;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** The screen: a scrolling column, and a fixed bar of buttons at the bottom. Kept clear of the system bars. */
    static final class Screen {
        final LinearLayout content;
        final LinearLayout bottom;
        final ScrollView scroll;

        Screen(Activity a) {
            LinearLayout root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(BG);
            scroll = new ScrollView(a);
            scroll.setFillViewport(true);
            content = new LinearLayout(a);
            content.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(a, 20);
            content.setPadding(pad, dp(a, 16), pad, dp(a, 16));
            scroll.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            bottom = new LinearLayout(a);
            bottom.setOrientation(LinearLayout.VERTICAL);
            bottom.setPadding(pad, dp(a, 8), pad, dp(a, 16));
            root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            a.setContentView(root);
            a.getWindow().setStatusBarColor(BG);
            a.getWindow().setNavigationBarColor(BG);
            WindowInsetsControllerCompat bars = new WindowInsetsControllerCompat(a.getWindow(), a.getWindow().getDecorView());
            bars.setAppearanceLightStatusBars(false);
            bars.setAppearanceLightNavigationBars(false);
            ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
                Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            ViewCompat.requestApplyInsets(root);
        }
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static TextView title(Context c, String s) {
        TextView t = text(c, s, 24, INK, true);
        t.setPadding(0, dp(c, 8), 0, dp(c, 6));
        return t;
    }

    static TextView lead(Context c, String s) {
        TextView t = text(c, s, 15, MUTED, false);
        t.setPadding(0, 0, 0, dp(c, 12));
        return t;
    }

    static TextView section(Context c, String s) {
        TextView t = text(c, s, 13, MUTED, true);
        t.setAllCaps(true);
        t.setPadding(0, dp(c, 16), 0, dp(c, 6));
        return t;
    }

    static GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    /** A rounded card; add children to it. */
    static LinearLayout card(Context c, int color) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(color, dp(c, 14)));
        int p = dp(c, 14);
        card.setPadding(p, p, p, p);
        card.setMinimumHeight(dp(c, 56));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 10);
        card.setLayoutParams(lp);
        return card;
    }

    static TextView pill(Context c, String s, int color) {
        TextView t = text(c, s, 12, color, true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(40, Color.red(color), Color.green(color), Color.blue(color)));
        g.setCornerRadius(dp(c, 99));
        t.setBackground(g);
        t.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 8);
        t.setLayoutParams(lp);
        return t;
    }

    enum Style { PRIMARY, SECONDARY, GHOST, DANGER }

    static Button button(Context c, String label, Style style, View.OnClickListener onClick) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setMinHeight(dp(c, 52));
        b.setMinimumHeight(dp(c, 52));
        b.setStateListAnimator(null);
        int bg;
        int fg;
        switch (style) {
            case PRIMARY: bg = BRAND; fg = Color.WHITE; break;
            case SECONDARY: bg = LINE; fg = INK; break;
            case DANGER: bg = LINE; fg = BAD; break;
            default: bg = Color.TRANSPARENT; fg = BODY; break;
        }
        b.setBackground(round(bg, dp(c, 12)));
        b.setTextColor(fg);
        b.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 8);
        b.setLayoutParams(lp);
        return b;
    }

    /** A small button that sits inside a card. */
    static Button small(Context c, String label, Style style, View.OnClickListener onClick) {
        Button b = button(c, label, style, onClick);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setMinHeight(dp(c, 48));
        b.setMinimumHeight(dp(c, 48));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 10);
        b.setLayoutParams(lp);
        b.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        return b;
    }

    static void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.5f);
    }

    /** A top row with a back arrow and the screen's name, for screens opened from the CRM. */
    static LinearLayout topBar(Activity a, String name) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text(a, "←", 22, INK, false);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("Back");
        back.setMinWidth(dp(a, 48));
        back.setMinHeight(dp(a, 48));
        back.setOnClickListener(v -> a.finish());
        row.addView(back);
        TextView t = text(a, name, 20, INK, true);
        t.setPadding(dp(a, 4), 0, 0, 0);
        row.addView(t);
        return row;
    }

    /** "5 min ago", "3 h ago", "2 days ago". */
    static String ago(long ms) {
        long d = Math.max(0, System.currentTimeMillis() - ms);
        long min = d / 60000;
        if (min < 1) return "just now";
        if (min < 60) return min + " min ago";
        long h = min / 60;
        if (h < 24) return h + " h ago";
        long days = h / 24;
        return days == 1 ? "1 day ago" : days + " days ago";
    }
}
