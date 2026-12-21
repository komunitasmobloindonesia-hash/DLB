package com.dualphone.bridge;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.inputmethodservice.InputMethodService;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * IME (keyboard) minimal. Tidak menampilkan tombol huruf -- keyboard sungguhan ada di HP 1,
 * jasa IME ini hanya menyediakan saluran InputConnection resmi Android supaya teks dan tombol
 * (Enter/Backspace/panah) dari HP 1 bisa disisipkan ke kolom yang sedang fokus di HP 2.
 *
 * Diaktifkan manual lewat Pengaturan Android (pilih sebagai keyboard aktif), bukan otomatis,
 * dan selalu terlihat sebagai baris kecil saat tampil -- tidak disembunyikan dari pengguna.
 */
public class DpbKeyboardService extends InputMethodService {

    private static volatile DpbKeyboardService sInstance;
    private volatile boolean hasActiveInput;

    static boolean isActive() {
        DpbKeyboardService s = sInstance;
        return s != null && s.hasActiveInput;
    }

    static boolean isSelectedAsDefaultIme(Context ctx) {
        String def = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        if (def == null) {
            return false;
        }
        ComponentName mine = new ComponentName(ctx, DpbKeyboardService.class);
        return def.equals(mine.flattenToShortString());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        super.onDestroy();
    }

    @Override
    public View onCreateInputView() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.parseColor("#1565C0"));
        int pad = dp(12);
        bar.setPadding(pad, pad, pad, pad);
        TextView t = new TextView(this);
        t.setText("DualPhone Bridge aktif — mengetik dikendalikan dari HP 1");
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bar.addView(t);
        return bar;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        hasActiveInput = true;
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        hasActiveInput = false;
        super.onFinishInputView(finishingInput);
    }

    /** true bila berhasil disisipkan (ada field yang sedang fokus). */
    static boolean commitText(String text) {
        DpbKeyboardService s = sInstance;
        if (s == null || !s.hasActiveInput) {
            return false;
        }
        InputConnection ic = s.getCurrentInputConnection();
        if (ic == null) {
            return false;
        }
        return ic.commitText(text, 1);
    }

    /** Mengirim satu key event (tekan lalu lepas) ke kolom yang sedang fokus. */
    static boolean sendKeyEvent(int keyCode) {
        DpbKeyboardService s = sInstance;
        if (s == null || !s.hasActiveInput) {
            return false;
        }
        InputConnection ic = s.getCurrentInputConnection();
        if (ic == null) {
            return false;
        }
        long now = android.os.SystemClock.uptimeMillis();
        boolean a = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        boolean b = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        return a && b;
    }
}
