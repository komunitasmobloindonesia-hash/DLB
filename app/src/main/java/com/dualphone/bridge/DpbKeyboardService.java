package com.dualphone.bridge;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.inputmethodservice.InputMethodService;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * IME (keyboard) minimal untuk HP 2. Tidak punya tombol huruf: keyboard sungguhan ada di HP 1.
 * IME ini hanya menyediakan saluran InputConnection resmi Android agar teks dan tombol dari HP 1
 * bisa disisipkan ke kolom yang sedang fokus di HP 2.
 *
 * Diaktifkan manual lewat Pengaturan Android (dan dipilih sebagai keyboard aktif), tidak otomatis.
 * Saat dipilih, keyboard layar HP 2 diganti bar kecil ini; pindahkan kembali lewat pemilih keyboard
 * bila ingin mengetik langsung di HP 2.
 */
public class DpbKeyboardService extends InputMethodService {

    private static volatile DpbKeyboardService sInstance;
    private volatile boolean hasActiveInput;

    /** true bila ada kolom teks yang sedang aktif dan keyboard ini yang dipilih. */
    static boolean isActive() {
        DpbKeyboardService s = sInstance;
        return s != null && s.hasActiveInput && s.getCurrentInputConnection() != null;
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
        hasActiveInput = false;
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
        t.setText("DualPhone Bridge aktif: mengetik dikendalikan dari HP 1");
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bar.addView(t);
        return bar;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        hasActiveInput = attribute != null && attribute.inputType != InputType.TYPE_NULL;
    }

    @Override
    public void onFinishInput() {
        hasActiveInput = false;
        super.onFinishInput();
    }

    private static InputConnection activeConnection() {
        DpbKeyboardService s = sInstance;
        if (s == null || !s.hasActiveInput) {
            return null;
        }
        return s.getCurrentInputConnection();
    }

    /** true bila teks disisipkan ke kolom yang sedang fokus. */
    static boolean commitText(String text) {
        InputConnection ic = activeConnection();
        return ic != null && ic.commitText(text, 1);
    }

    /** Menekan lalu melepas satu tombol pada kolom yang sedang fokus. */
    static boolean sendKeyEvent(int keyCode) {
        InputConnection ic = activeConnection();
        if (ic == null) {
            return false;
        }
        long now = SystemClock.uptimeMillis();
        boolean down = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        boolean up = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        return down && up;
    }

    /** Menjalankan aksi menu konteks: android.R.id.copy / paste / cut / selectAll. */
    static boolean contextAction(int id) {
        InputConnection ic = activeConnection();
        return ic != null && ic.performContextMenuAction(id);
    }
}
