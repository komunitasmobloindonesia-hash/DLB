package com.dualphone.bridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.util.List;

/**
 * HP 2: menjalankan sentuhan yang dikirim HP 1 lewat {@link #dispatchGesture} dan menampilkan
 * kursor virtual (jendela TYPE_ACCESSIBILITY_OVERLAY, tidak butuh izin "tampil di atas aplikasi lain").
 *
 * Tidak membaca isi layar (konfigurasi tidak meminta canRetrieveWindowContent) dan tidak memantau
 * event. Hanya aktif bila pengguna mengaktifkannya manual di Pengaturan Aksesibilitas, dan input
 * hanya dijalankan bila sakelar "Izinkan kendali" di aplikasi juga menyala (lihat RemoteInputController).
 */
public class DeviceAccessibilityService extends AccessibilityService {

    private static final long CURSOR_HIDE_MS = 4000L;
    private static final long CANCEL_LOG_INTERVAL_MS = 5000L;

    private static volatile DeviceAccessibilityService sInstance;
    private static volatile long sLastCancelLog = 0L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View cursorView;
    private WindowManager.LayoutParams cursorLp;
    private int cursorSize;

    private final Runnable hideCursorTask = new Runnable() {
        @Override
        public void run() {
            removeCursorNow();
        }
    };

    static boolean isConnected() {
        return sInstance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        BridgeService.logLine("Layanan Aksesibilitas DualPhone aktif");
        BridgeService.refreshRemoteState();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Sengaja kosong: layanan ini tidak membaca atau memantau isi layar.
    }

    @Override
    public void onInterrupt() {
        // Tidak ada status internal yang perlu dibatalkan.
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sInstance = null;
        removeCursorNow();
        BridgeService.logLine("Layanan Aksesibilitas DualPhone dimatikan");
        BridgeService.refreshRemoteState();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        removeCursorNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ layar

    /** Lebar x tinggi piksel layar fisik SAAT INI (mengikuti rotasi). Null bila layanan tidak aktif. */
    @SuppressWarnings("deprecation")
    static int[] screenPx() {
        DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return null;
        }
        DisplayManager dm = (DisplayManager) s.getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        DisplayMetrics m = new DisplayMetrics();
        if (d != null) {
            d.getRealMetrics(m);
        } else {
            m = s.getResources().getDisplayMetrics();
        }
        return new int[] {m.widthPixels, m.heightPixels};
    }

    // ------------------------------------------------------------------ kursor

    static void showCursor(final float x, final float y) {
        final DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return;
        }
        s.main.post(new Runnable() {
            @Override
            public void run() {
                s.showCursorNow(x, y);
            }
        });
    }

    static void hideCursor() {
        final DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return;
        }
        s.main.post(s.hideCursorTask);
    }

    private void showCursorNow(float x, float y) {
        try {
            if (wm == null) {
                wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            }
            if (wm == null) {
                return;
            }
            if (cursorView == null) {
                cursorSize = Math.round(22f * getResources().getDisplayMetrics().density);
                View v = new View(this);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(0xCCFFFFFF);
                g.setStroke(Math.max(2, cursorSize / 8), 0xFF1565C0);
                v.setBackground(g);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        cursorSize, cursorSize,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.x = Math.round(x) - cursorSize / 2;
                lp.y = Math.round(y) - cursorSize / 2;
                wm.addView(v, lp);
                cursorView = v;
                cursorLp = lp;
            } else {
                cursorLp.x = Math.round(x) - cursorSize / 2;
                cursorLp.y = Math.round(y) - cursorSize / 2;
                wm.updateViewLayout(cursorView, cursorLp);
            }
            main.removeCallbacks(hideCursorTask);
            main.postDelayed(hideCursorTask, CURSOR_HIDE_MS);
        } catch (RuntimeException e) {
            // Gagal menggambar kursor tidak boleh menghentikan kendali.
            cursorView = null;
        }
    }

    private void removeCursorNow() {
        main.removeCallbacks(hideCursorTask);
        View v = cursorView;
        cursorView = null;
        if (v != null && wm != null) {
            try {
                wm.removeView(v);
            } catch (RuntimeException ignored) {
                // Jendela sudah dilepas sistem.
            }
        }
    }

    // ------------------------------------------------------------------ gesture

    private final GestureResultCallback gestureCallback = new GestureResultCallback() {
        @Override
        public void onCancelled(GestureDescription gestureDescription) {
            long now = SystemClock.elapsedRealtime();
            if (now - sLastCancelLog >= CANCEL_LOG_INTERVAL_MS) {
                sLastCancelLog = now;
                BridgeService.logLine("Sentuhan dibatalkan sistem (mungkin bertabrakan dengan gesture lain)");
            }
        }
    };

    private void runGesture(GestureDescription g) {
        if (sInstance != this) {
            return;
        }
        try {
            if (!dispatchGesture(g, gestureCallback, main)) {
                BridgeService.logLine("Android menolak menjalankan sentuhan");
            }
        } catch (RuntimeException e) {
            BridgeService.logLine("Sentuhan gagal: " + e.getMessage());
        }
    }

    /**
     * Satu guratan utuh dari daftar titik piksel (turun, gerak*, naik). Satu titik = ketuk atau tekan lama
     * (sesuai durationMs). Titik dipotong ke dalam layar; durasi dibatasi ke batas Android.
     */
    static boolean dispatchStroke(List<float[]> pointsPx, long durationMs) {
        final DeviceAccessibilityService s = sInstance;
        int[] size = screenPx();
        if (s == null || size == null || pointsPx == null || pointsPx.isEmpty()) {
            return false;
        }
        final Path path = new Path();
        float[] first = pointsPx.get(0);
        path.moveTo(clamp(first[0], 0f, size[0] - 1f), clamp(first[1], 0f, size[1] - 1f));
        for (int i = 1; i < pointsPx.size(); i++) {
            float[] p = pointsPx.get(i);
            path.lineTo(clamp(p[0], 0f, size[0] - 1f), clamp(p[1], 0f, size[1] - 1f));
        }
        final long dur = Math.max(1L, Math.min(durationMs, GestureDescription.getMaxGestureDuration()));
        s.main.post(new Runnable() {
            @Override
            public void run() {
                try {
                    GestureDescription g = new GestureDescription.Builder()
                            .addStroke(new GestureDescription.StrokeDescription(path, 0, dur)).build();
                    s.runGesture(g);
                } catch (RuntimeException e) {
                    BridgeService.logLine("Sentuhan tidak valid: " + e.getMessage());
                }
            }
        });
        return true;
    }

    /**
     * Scroll sebagai swipe vertikal pendek di titik (x, y). deltaNotches positif = scroll ke bawah
     * (jari bergerak ke atas), negatif = scroll ke atas.
     */
    static boolean dispatchScroll(float x, float y, float deltaNotches, int screenHeightPx) {
        float pxPerNotch = Math.max(screenHeightPx * 0.06f, 40f);
        float travel = Math.min(Math.abs(deltaNotches) * pxPerNotch, screenHeightPx * 0.7f);
        if (travel < 4f) {
            return true;
        }
        float dir = deltaNotches > 0 ? -1f : 1f;
        float startY = clamp(y - (dir * travel / 2f), 4f, screenHeightPx - 4f);
        float endY = clamp(y + (dir * travel / 2f), 4f, screenHeightPx - 4f);
        java.util.ArrayList<float[]> pts = new java.util.ArrayList<>();
        pts.add(new float[] {x, startY});
        pts.add(new float[] {x, endY});
        return dispatchStroke(pts, 120L);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static boolean performBack() {
        DeviceAccessibilityService s = sInstance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_BACK);
    }

    static boolean performHome() {
        DeviceAccessibilityService s = sInstance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_HOME);
    }

    static boolean performRecents() {
        DeviceAccessibilityService s = sInstance;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_RECENTS);
    }
}
