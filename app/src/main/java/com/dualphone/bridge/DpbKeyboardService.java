package com.dualphone.bridge;

import android.content.ClipboardManager;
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

    private ClipboardManager.OnPrimaryClipChangedListener clipListener;

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        // Keyboard aktif boleh membaca clipboard di latar belakang (Android 10+): sinkron HP ini -> lawan.
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            clipListener = new ClipboardManager.OnPrimaryClipChangedListener() {
                @Override
                public void onPrimaryClipChanged() {
                    BridgeService.syncClipboardToPeer(DpbKeyboardService.this);
                }
            };
            cm.addPrimaryClipChangedListener(clipListener);
        }
    }

    @Override
    public void onDestroy() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && clipListener != null) {
            cm.removePrimaryClipChangedListener(clipListener);
        }
        sInstance = null;
        hasActiveInput = false;
        super.onDestroy();
    }

    /** Layar bersih: keyboard ini tidak menampilkan bar apa pun. */
    @Override
    public boolean onEvaluateInputViewShown() {
        super.onEvaluateInputViewShown();
        return false;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        hasActiveInput = attribute != null;   // TYPE_NULL (editor web/terminal) tetap diterima
    }

    @Override
    public void onFinishInput() {
        hasActiveInput = false;
        super.onFinishInput();
    }

    private static InputConnection activeConnection() {
        DpbKeyboardService s = sInstance;
        return s == null ? null : s.getCurrentInputConnection();
    }

    /** true bila teks disisipkan ke kolom yang sedang fokus. */
    static boolean commitText(String text) {
        DpbKeyboardService s = sInstance;
        InputConnection ic = activeConnection();
        if (s == null || ic == null) {
            return false;
        }
        EditorInfo info = s.getCurrentInputEditorInfo();
        if (info != null && info.inputType == InputType.TYPE_NULL) {
            for (int i = 0; i < text.length(); i++) {
                s.sendKeyChar(text.charAt(i));
            }
            return true;
        }
        return ic.commitText(text, 1);
    }

    /**
     * Tombol fisik dari HP lawan. Enter = aksi kolom (Cari/Kirim/Selesai) bila ada; Shift+Enter = baris baru;
     * Ctrl+A/C/X/V/Z/Y dan kombinasi lain dikirim sebagai tombol asli sehingga aplikasi menanganinya sendiri.
     */
    static boolean key(int keyCode, int metaState) {
        DpbKeyboardService s = sInstance;
        InputConnection ic = activeConnection();
        if (s == null || ic == null) {
            return false;
        }
        boolean enter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (enter && (metaState & KeyEvent.META_CTRL_ON) == 0) {
            if ((metaState & KeyEvent.META_SHIFT_ON) != 0) {
                return ic.commitText("\n", 1);
            }
            if (s.sendDefaultEditorAction(true)) {
                return true;
            }
        }
        long now = SystemClock.uptimeMillis();
        boolean down = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState));
        boolean up = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState));
        return down && up;
    }

    /** Menekan lalu melepas satu tombol pada kolom yang sedang fokus. */
    static boolean sendKeyEvent(int keyCode) {
        return key(keyCode, 0);
    }

    /** Menjalankan aksi menu konteks: android.R.id.copy / paste / cut / selectAll. */
    static boolean contextAction(int id) {
        InputConnection ic = activeConnection();
        return ic != null && ic.performContextMenuAction(id);
    }
}
