package com.dualphone.bridge;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Komponen UI bersama: warna terang/gelap, kartu kaca halus, tombol, dan sakelar. */
final class Ui {
    final Context c;
    final boolean night;
    final int title;
    final int muted;
    final int ok;
    final int warn;
    final int accent = Color.parseColor("#2F6BD8");

    Ui(Context c) {
        this.c = c;
        night = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        title = Color.parseColor(night ? "#E8ECF4" : "#1C2333");
        muted = Color.parseColor(night ? "#9AA5BB" : "#5C677D");
        ok = Color.parseColor(night ? "#6FCF97" : "#2A6F4E");
        warn = Color.parseColor(night ? "#FF8A80" : "#B00020");
    }

    /** Menerapkan pilihan tema aplikasi (dipanggil dari attachBaseContext). */
    static Context themed(Context base) {
        String mode = Prefs.theme(base);
        if ("system".equals(mode)) {
            return base;
        }
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | ("dark".equals(mode) ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return base.createConfigurationContext(cfg);
    }

    int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** Halaman gulir berlatar gradasi lembut; isinya mengikuti inset sistem. */
    LinearLayout page(ScrollView scroll) {
        scroll.setFillViewport(true);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, night
                ? new int[] {0xFF0B0E13, 0xFF121826} : new int[] {0xFFF6F7FA, 0xFFE9EEF7}));
        scroll.setFitsSystemWindows(true);
        LinearLayout content = column();
        content.setPadding(dp(14), dp(12), dp(14), dp(16));
        scroll.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return content;
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout l = column();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(night ? 0x99202838 : 0xCCFFFFFF);
        bg.setCornerRadius(dp(17));
        bg.setStroke(Math.max(1, dp(1)), night ? 0x33FFFFFF : 0x1F1C2333);
        l.setBackground(bg);
        l.setPadding(dp(14), dp(10), dp(14), dp(10));
        add(parent, l, 8);
        return l;
    }

    void add(LinearLayout parent, View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        parent.addView(v, lp);
    }

    /** Menambah anak ke baris dengan lebar terbagi rata. */
    void weight(LinearLayout row, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginEnd(dp(4));
        row.addView(v, lp);
    }

    TextView text(String s, float sp, boolean bold, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    Button button(String s, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    Switch toggle(String s, boolean checked) {
        Switch w = new Switch(c);
        w.setText(s);
        w.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        w.setTextColor(title);
        w.setChecked(checked);
        w.setMinHeight(dp(40));
        return w;
    }
}
