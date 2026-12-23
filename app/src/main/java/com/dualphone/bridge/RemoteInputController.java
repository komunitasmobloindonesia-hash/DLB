package com.dualphone.bridge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * HP 2: menerjemahkan event dari HP 1 menjadi sentuhan (Aksesibilitas) dan ketikan (keyboard DualPhone).
 *
 * Setiap event melewati gerbang: sakelar "Izinkan kendali" harus menyala DAN layanan yang dibutuhkan
 * harus aktif. Bila ditolak, alasannya dicatat (dibatasi 1x/5 dtk) dan status dikirim ke HP 1.
 * Koordinat masuk dalam 0..1 dan dipetakan ke ukuran layar HP 2 SAAT event dijalankan, sehingga tahan
 * beda resolusi, DPI, dan rotasi.
 */
final class RemoteInputController {

    interface Hooks {
        void log(String line);

        /** Kirim bitmask T_REMOTE_STATE ke HP 1. */
        void sendState();
    }

    private static final int MAX_POINTS = 400;
    private static final long LONG_PRESS_MS = 500L;
    private static final long TAP_MS = 40L;
    private static final long DENY_LOG_INTERVAL_MS = 5000L;
    private static final long SCROLL_FLUSH_MS = 80L;

    private final Context ctx;
    private final Hooks hooks;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private boolean strokeActive;
    private long strokeStartMs;
    private final ArrayList<float[]> stroke = new ArrayList<>();
    private float pendingScroll;
    private float scrollNx;
    private float scrollNy;
    private boolean scrollScheduled;
    private long lastDenyMs;

    RemoteInputController(Context ctx, Hooks hooks) {
        this.ctx = ctx.getApplicationContext();
        this.hooks = hooks;
    }

    /** Bitmask Protocol.RS_* kondisi HP 2 saat ini. */
    byte stateBits() {
        int b = 0;
        if (Prefs.remoteInputEnabled(ctx)) {
            b |= Protocol.RS_ENABLED;
        }
        if (DeviceAccessibilityService.isConnected()) {
            b |= Protocol.RS_ACCESSIBILITY;
        }
        if (DpbKeyboardService.isActive()) {
            b |= Protocol.RS_KEYBOARD;
        }
        return (byte) b;
    }

    private boolean allowed(boolean needAccessibility, boolean needKeyboard) {
        String why = null;
        if (!Prefs.remoteInputEnabled(ctx)) {
            why = "sakelar \"Izinkan kendali\" di HP 2 masih mati";
        } else if (needAccessibility && !DeviceAccessibilityService.isConnected()) {
            why = "layanan Aksesibilitas belum aktif di HP 2";
        } else if (needKeyboard && !DpbKeyboardService.isActive()) {
            why = "tidak ada kolom teks yang fokus dengan keyboard DualPhone aktif di HP 2";
        }
        if (why == null) {
            return true;
        }
        long now = SystemClock.elapsedRealtime();
        boolean doLog;
        synchronized (lock) {
            doLog = now - lastDenyMs >= DENY_LOG_INTERVAL_MS;
            if (doLog) {
                lastDenyMs = now;
            }
        }
        if (doLog) {
            hooks.log("Input dari HP 1 ditolak: " + why);
            hooks.sendState();
        }
        return false;
    }

    // ------------------------------------------------------------------ pointer

    void onPointerDown(float nx, float ny) {
        if (!allowed(true, false)) {
            return;
        }
        int[] s = DeviceAccessibilityService.screenPx();
        if (s == null) {
            return;
        }
        DeviceAccessibilityService.showCursor(nx * (s[0] - 1), ny * (s[1] - 1));
        synchronized (lock) {
            strokeActive = true;
            strokeStartMs = SystemClock.elapsedRealtime();
            stroke.clear();
            stroke.add(new float[] {nx, ny});
        }
    }

    void onPointerMove(float nx, float ny) {
        if (!allowed(true, false)) {
            return;
        }
        int[] s = DeviceAccessibilityService.screenPx();
        if (s == null) {
            return;
        }
        DeviceAccessibilityService.showCursor(nx * (s[0] - 1), ny * (s[1] - 1));
        synchronized (lock) {
            if (strokeActive && stroke.size() < MAX_POINTS) {
                float[] last = stroke.get(stroke.size() - 1);
                float dx = (nx - last[0]) * s[0];
                float dy = (ny - last[1]) * s[1];
                if (dx * dx + dy * dy >= 9f) {
                    stroke.add(new float[] {nx, ny});
                }
            }
        }
    }

    void onPointerUp(float nx, float ny) {
        final List<float[]> pts;
        final long durMs;
        synchronized (lock) {
            if (!strokeActive) {
                return;
            }
            stroke.add(new float[] {nx, ny});
            pts = new ArrayList<>(stroke);
            durMs = Math.max(1L, SystemClock.elapsedRealtime() - strokeStartMs);
            strokeActive = false;
            stroke.clear();
        }
        if (!allowed(true, false)) {
            return;
        }
        int[] s = DeviceAccessibilityService.screenPx();
        if (s == null) {
            return;
        }
        DeviceAccessibilityService.showCursor(nx * (s[0] - 1), ny * (s[1] - 1));

        ArrayList<float[]> px = new ArrayList<>();
        for (float[] p : pts) {
            px.add(new float[] {p[0] * (s[0] - 1), p[1] * (s[1] - 1)});
        }
        float[] first = px.get(0);
        float maxMove = 0f;
        for (float[] p : px) {
            maxMove = Math.max(maxMove, (float) Math.hypot(p[0] - first[0], p[1] - first[1]));
        }
        float slop = 10f * ctx.getResources().getDisplayMetrics().density;
        boolean ok;
        if (maxMove <= slop) {
            ArrayList<float[]> one = new ArrayList<>();
            one.add(first);
            long hold = durMs >= LONG_PRESS_MS ? Math.min(durMs, 1500L) : TAP_MS;
            ok = DeviceAccessibilityService.dispatchStroke(one, hold);
        } else {
            ok = DeviceAccessibilityService.dispatchStroke(px, Math.max(60L, Math.min(durMs, 4000L)));
        }
        if (!ok) {
            hooks.log("Gagal menjalankan sentuhan di HP 2");
        }
    }

    void onScroll(float nx, float ny, float delta) {
        if (!allowed(true, false)) {
            return;
        }
        int[] s = DeviceAccessibilityService.screenPx();
        if (s == null) {
            return;
        }
        DeviceAccessibilityService.showCursor(nx * (s[0] - 1), ny * (s[1] - 1));
        synchronized (lock) {
            pendingScroll = Math.max(-Protocol.MAX_SCROLL_DELTA, Math.min(Protocol.MAX_SCROLL_DELTA, pendingScroll + delta));
            scrollNx = nx;
            scrollNy = ny;
            if (!scrollScheduled) {
                scrollScheduled = true;
                main.postDelayed(flushScroll, SCROLL_FLUSH_MS);
            }
        }
    }

    private final Runnable flushScroll = new Runnable() {
        @Override
        public void run() {
            float sum;
            float nx;
            float ny;
            synchronized (lock) {
                sum = pendingScroll;
                nx = scrollNx;
                ny = scrollNy;
                pendingScroll = 0f;
                scrollScheduled = false;
            }
            if (Math.abs(sum) < 0.01f || !allowed(true, false)) {
                return;
            }
            int[] s = DeviceAccessibilityService.screenPx();
            if (s == null) {
                return;
            }
            DeviceAccessibilityService.dispatchScroll(nx * (s[0] - 1), ny * (s[1] - 1), sum, s[1]);
        }
    };

    // ------------------------------------------------------------------ keyboard

    /** Operasi keyboard/global action dijalankan di thread utama (antrean tunggal menjaga urutan ketikan). */
    void onKeyText(final String text) {
        if (!allowed(false, true)) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!DpbKeyboardService.commitText(text)) {
                    hooks.log("Ketikan tidak masuk: tidak ada kolom teks yang fokus di HP 2");
                }
            }
        });
    }

    void onKeySpecial(final byte code) {
        boolean global = code == Protocol.KEY_BACK || code == Protocol.KEY_HOME || code == Protocol.KEY_RECENTS;
        if (!allowed(global, !global)) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                runSpecial(code);
            }
        });
    }

    private void runSpecial(byte code) {
        boolean ok;
        switch (code) {
            case Protocol.KEY_BACK:
                ok = DeviceAccessibilityService.performBack();
                break;
            case Protocol.KEY_HOME:
                ok = DeviceAccessibilityService.performHome();
                break;
            case Protocol.KEY_RECENTS:
                ok = DeviceAccessibilityService.performRecents();
                break;
            case Protocol.KEY_ENTER:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_ENTER);
                break;
            case Protocol.KEY_BACKSPACE:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_DEL);
                break;
            case Protocol.KEY_DEL_FORWARD:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_FORWARD_DEL);
                break;
            case Protocol.KEY_ARROW_UP:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_DPAD_UP);
                break;
            case Protocol.KEY_ARROW_DOWN:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN);
                break;
            case Protocol.KEY_ARROW_LEFT:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT);
                break;
            case Protocol.KEY_ARROW_RIGHT:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT);
                break;
            case Protocol.KEY_TAB:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_TAB);
                break;
            case Protocol.KEY_ESCAPE:
                ok = DpbKeyboardService.sendKeyEvent(KeyEvent.KEYCODE_ESCAPE);
                break;
            case Protocol.KEY_COPY:
                ok = DpbKeyboardService.contextAction(android.R.id.copy);
                break;
            case Protocol.KEY_PASTE:
                ok = DpbKeyboardService.contextAction(android.R.id.paste);
                break;
            case Protocol.KEY_CUT:
                ok = DpbKeyboardService.contextAction(android.R.id.cut);
                break;
            case Protocol.KEY_SELECT_ALL:
                ok = DpbKeyboardService.contextAction(android.R.id.selectAll);
                break;
            default:
                hooks.log("Kode tombol tidak dikenal dari HP 1: " + code);
                return;
        }
        if (!ok) {
            hooks.log("Tombol tidak dijalankan di HP 2 (kode " + code + ")");
        }
    }

    // ------------------------------------------------------------------ kontrol

    /** Membatalkan guratan/scroll yang menggantung dan menyembunyikan kursor (koneksi putus, layanan berhenti). */
    void reset() {
        synchronized (lock) {
            strokeActive = false;
            stroke.clear();
            pendingScroll = 0f;
            scrollScheduled = false;
        }
        main.removeCallbacks(flushScroll);
        DeviceAccessibilityService.hideCursor();
    }

    /** Uji mandiri di HP 2 (tanpa HP 1): ketuk tepat di tengah layar. */
    void selfTestClick() {
        int[] s = DeviceAccessibilityService.screenPx();
        if (s == null) {
            hooks.log("Uji klik gagal: layanan Aksesibilitas belum aktif");
            return;
        }
        float cx = (s[0] - 1) / 2f;
        float cy = (s[1] - 1) / 2f;
        DeviceAccessibilityService.showCursor(cx, cy);
        ArrayList<float[]> one = new ArrayList<>();
        one.add(new float[] {cx, cy});
        boolean ok = DeviceAccessibilityService.dispatchStroke(one, TAP_MS);
        hooks.log(ok ? "Uji klik dikirim ke tengah layar HP 2" : "Uji klik gagal");
    }

    /** Uji mandiri: 5 detik kemudian menyisipkan teks ke kolom yang fokus (butuh keyboard DualPhone dipilih). */
    void selfTestType() {
        hooks.log("Uji ketik: fokuskan kolom teks di aplikasi lain dalam 5 detik");
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                boolean ok = DpbKeyboardService.commitText("halo dari DualPhone Bridge");
                hooks.log(ok ? "Uji ketik berhasil"
                        : "Uji ketik gagal: tidak ada kolom teks fokus dengan keyboard DualPhone aktif");
            }
        }, 5000L);
    }
}
