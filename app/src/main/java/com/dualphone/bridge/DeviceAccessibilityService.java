package com.dualphone.bridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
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
        BridgeService.logLine("Layanan Aksesibilitas NEXLANE aktif");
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
        BridgeService.logLine("Layanan Aksesibilitas NEXLANE dimatikan");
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

    private volatile float cursorX;
    private volatile float cursorY;
    private final java.util.concurrent.atomic.AtomicBoolean cursorPosted = new java.util.concurrent.atomic.AtomicBoolean();

    static void showCursor(float x, float y) {
        final DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return;
        }
        s.cursorX = x;
        s.cursorY = y;
        if (s.cursorPosted.compareAndSet(false, true)) {
            s.main.post(new Runnable() {
                @Override
                public void run() {
                    s.cursorPosted.set(false);
                    s.showCursorNow(s.cursorX, s.cursorY);
                }
            });
        }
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
            float d = getResources().getDisplayMetrics().density;
            int hot = Math.round(2f * d);
            if (cursorView == null) {
                View v = new ArrowView(this, d);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        Math.round(18f * d), Math.round(24f * d),
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.windowAnimations = 0;
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                lp.x = Math.round(x) - hot;
                lp.y = Math.round(y) - hot;
                wm.addView(v, lp);
                cursorView = v;
                cursorLp = lp;
            } else {
                cursorLp.x = Math.round(x) - hot;
                cursorLp.y = Math.round(y) - hot;
                wm.updateViewLayout(cursorView, cursorLp);
            }
            main.removeCallbacks(hideCursorTask);
            main.postDelayed(hideCursorTask, CURSOR_HIDE_MS);
        } catch (RuntimeException e) {
            cursorView = null;
        }
    }

    /** Pointer mouse standar: hitam bergaris tepi putih; titik klik di ujung panah. */
    private static final class ArrowView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();

        ArrowView(Context c, float d) {
            super(c);
            fill.setColor(0xFF000000);
            line.setColor(0xFFFFFFFF);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(1.6f * d);
            float[] pts = {2f, 2f, 2f, 19f, 6.2f, 15.2f, 9f, 21.6f, 12.2f, 20.2f, 9.4f, 14f, 15f, 14f};
            shape.moveTo(pts[0] * d, pts[1] * d);
            for (int i = 2; i < pts.length; i += 2) {
                shape.lineTo(pts[i] * d, pts[i + 1] * d);
            }
            shape.close();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawPath(shape, fill);
            canvas.drawPath(shape, line);
        }
    }

    // ------------------------------------------------------------------ seret berkelanjutan

    private GestureDescription.StrokeDescription stroke;
    private float lastX;
    private float lastY;
    private float toX;
    private float toY;
    private boolean dragActive;
    private boolean inFlight;
    private boolean ending;

    /** phase: 0 tekan, 1 gerak, 2 lepas, 3 batalkan. Aman dipanggil dari thread mana pun. */
    static void drag(final int phase, final float x, final float y) {
        final DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return;
        }
        final int[] size = screenPx();
        s.main.post(new Runnable() {
            @Override
            public void run() {
                if (size != null) {
                    s.onDrag(phase, clamp(x, 0f, size[0] - 1f), clamp(y, 0f, size[1] - 1f));
                }
            }
        });
    }

    private void onDrag(int phase, float x, float y) {
        if (phase == 0) {
            Path p = new Path();
            p.moveTo(x, y);
            stroke = new GestureDescription.StrokeDescription(p, 0, 1, true);
            lastX = x;
            lastY = y;
            toX = x;
            toY = y;
            dragActive = true;
            ending = false;
            inFlight = false;
            sendStroke();
            return;
        }
        if (!dragActive) {
            return;
        }
        if (phase == 3) {
            x = lastX;
            y = lastY;
        }
        toX = x;
        toY = y;
        ending = ending || phase >= 2;
        pump();
    }

    private void pump() {
        if (!dragActive || inFlight || (!ending && toX == lastX && toY == lastY)) {
            return;
        }
        Path p = new Path();
        p.moveTo(lastX, lastY);
        p.lineTo(toX, toY);
        stroke = stroke.continueStroke(p, 0, ending ? 1 : 16, !ending);
        lastX = toX;
        lastY = toY;
        if (ending) {
            dragActive = false;
        }
        sendStroke();
    }

    private void sendStroke() {
        try {
            inFlight = true;
            boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(),
                    new GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription g) {
                            inFlight = false;
                            pump();
                        }

                        @Override
                        public void onCancelled(GestureDescription g) {
                            inFlight = false;
                            dragActive = false;
                        }
                    }, main);
            if (!ok) {
                inFlight = false;
                dragActive = false;
            }
        } catch (RuntimeException e) {
            inFlight = false;
            dragActive = false;
            BridgeService.logLine("Sentuhan gagal: " + e.getMessage());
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
