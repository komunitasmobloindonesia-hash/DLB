package com.dualphone.bridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Path;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;

import java.util.List;

/**
 * Menerima perintah gesture dari BridgeService dan menjalankannya lewat
 * {@link AccessibilityService#dispatchGesture}. Tidak membaca konten layar (tidak butuh
 * canRetrieveWindowContent) -- hanya menyintesis sentuhan, persis seperti jari pengguna.
 *
 * Diaktifkan manual oleh pengguna lewat Pengaturan Android (Aksesibilitas), bukan otomatis.
 * Tidak berjalan diam-diam: ikon layanan aksesibilitas selalu terlihat oleh Android di
 * halaman pengaturan, dan status aktif/tidaknya ditampilkan di UI aplikasi ini.
 */
public class DeviceAccessibilityService extends AccessibilityService {

    private static volatile DeviceAccessibilityService sInstance;

    static boolean isConnected() {
        return sInstance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Tidak membaca/menginspeksi konten layar; layanan ini hanya mengirim gesture.
    }

    @Override
    public void onInterrupt() {
        // Tidak ada status internal yang perlu dibatalkan.
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        sInstance = null;
        return super.onUnbind(intent);
    }

    /** Lebar x tinggi piksel layar SAAT INI (mengikuti orientasi yang sedang aktif). */
    static int[] currentScreenPx(Context ctx) {
        DisplayMetrics m = ctx.getResources().getDisplayMetrics();
        return new int[] {m.widthPixels, m.heightPixels};
    }

    /** Ketukan tunggal pada satu titik (dipakai bila turun+naik terjadi tanpa pergerakan berarti). */
    static boolean dispatchTap(float x, float y) {
        DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return false;
        }
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, 40);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return s.dispatchGesture(gesture, null, null);
    }

    /**
     * Menjalankan satu guratan utuh dari daftar titik (turun -> gerak* -> naik), dipakai untuk
     * drag/swipe. durationMs dibagi rata ke seluruh segmen; minimal 1 segmen (klik).
     */
    static boolean dispatchStroke(List<float[]> points, long durationMs) {
        DeviceAccessibilityService s = sInstance;
        if (s == null || points == null || points.isEmpty()) {
            return false;
        }
        Path path = new Path();
        float[] first = points.get(0);
        path.moveTo(first[0], first[1]);
        for (int i = 1; i < points.size(); i++) {
            float[] pt = points.get(i);
            path.lineTo(pt[0], pt[1]);
        }
        long dur = Math.max(durationMs, 1);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, dur);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return s.dispatchGesture(gesture, null, null);
    }

    /**
     * Menyintesis scroll sebagai swipe vertical pendek di titik (x,y). deltaNotches positif =
     * konten bergeser ke bawah (swipe ke atas), negatif = ke atas (swipe ke bawah).
     */
    static boolean dispatchScroll(float x, float y, float deltaNotches, int screenHeightPx) {
        DeviceAccessibilityService s = sInstance;
        if (s == null) {
            return false;
        }
        float pxPerNotch = Math.max(screenHeightPx * 0.06f, 40f);
        float travel = Math.min(Math.abs(deltaNotches) * pxPerNotch, screenHeightPx * 0.7f);
        if (travel < 4f) {
            return true;
        }
        float dir = deltaNotches > 0 ? -1f : 1f;
        float startY = clamp(y - (dir * travel / 2f), 4f, screenHeightPx - 4f);
        float endY = clamp(y + (dir * travel / 2f), 4f, screenHeightPx - 4f);
        Path path = new Path();
        path.moveTo(x, startY);
        path.lineTo(x, endY);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 120);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return s.dispatchGesture(gesture, null, null);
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
