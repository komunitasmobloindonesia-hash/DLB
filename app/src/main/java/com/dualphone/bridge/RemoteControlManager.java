package com.dualphone.bridge;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * HP 1: pemicu "pindah kendali saat mouse menyentuh tepi layar" lewat jendela overlay.
 *
 * Membutuhkan izin pengguna "Tampil di atas aplikasi lain". Strip biru tipis (5 dp) selalu terlihat di
 * tepi layar selama pemicu menyala dan HP 2 terhubung. Strip menyerap sentuhan jari di 5 dp tepi itu.
 * EKSPERIMENTAL: perilaku hover mouse di jendela overlay pada XOS belum diuji di perangkat nyata.
 * Jalur cadangan yang tidak butuh izin khusus: RemoteControlActivity (tombol di aplikasi).
 */
final class RemoteControlManager {

    private static final long COOLDOWN_MS = 800L;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View strip;
    private RemoteSurface surface;
    private long cooldownUntil;

    RemoteControlManager(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    boolean isActive() {
        return surface != null;
    }

    /** Dipanggil thread mana pun. */
    void onConnected() {
        main.post(new Runnable() {
            @Override
            public void run() {
                refreshEdgeTrigger();
            }
        });
    }

    /** Dipanggil thread mana pun. Mengembalikan kendali ke HP 1 dan melepas strip. */
    void onDisconnected() {
        main.post(new Runnable() {
            @Override
            public void run() {
                exitOverlay("Koneksi terputus");
                removeStrip();
            }
        });
    }

    /** Dipanggil thread mana pun: terapkan ulang pengaturan pemicu tepi. */
    void refresh() {
        main.post(new Runnable() {
            @Override
            public void run() {
                refreshEdgeTrigger();
            }
        });
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics()));
    }

    private WindowManager windowManager() {
        if (wm == null) {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        }
        return wm;
    }

    // ------------------------------------------------------------------ strip pemicu (thread utama)

    private void refreshEdgeTrigger() {
        removeStrip();
        if (surface != null || !Prefs.edgeTrigger(ctx) || !BridgeService.isMasterConnected()) {
            return;
        }
        if (!Settings.canDrawOverlays(ctx)) {
            BridgeService.logLine("Pemicu tepi layar nonaktif: izin \"Tampil di atas aplikasi lain\" belum diberikan");
            return;
        }
        addStrip();
    }

    private void addStrip() {
        try {
            final boolean right = "right".equals(Prefs.edgeSide(ctx));
            View v = new View(ctx);
            v.setBackgroundColor(0x661565C0);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    dp(5), WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = (right ? Gravity.END : Gravity.START) | Gravity.TOP;
            v.setOnHoverListener(new View.OnHoverListener() {
                @Override
                public boolean onHover(View view, MotionEvent e) {
                    if (e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) {
                        return false;
                    }
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_HOVER_ENTER || a == MotionEvent.ACTION_HOVER_MOVE) {
                        if (SystemClock.uptimeMillis() >= cooldownUntil) {
                            float h = Math.max(1f, view.getHeight());
                            float ny = Math.max(0f, Math.min(1f, e.getY() / h));
                            enterOverlay(right ? 0f : 1f, ny, right);
                        }
                        return true;
                    }
                    return false;
                }
            });
            windowManager().addView(v, lp);
            strip = v;
        } catch (RuntimeException e) {
            strip = null;
            BridgeService.logLine("Gagal memasang strip tepi layar: " + e.getMessage());
        }
    }

    private void removeStrip() {
        View v = strip;
        strip = null;
        if (v != null) {
            try {
                windowManager().removeView(v);
            } catch (RuntimeException ignored) {
                // Sudah dilepas sistem.
            }
        }
    }

    // ------------------------------------------------------------------ permukaan kendali

    private void enterOverlay(float startNx, float startNy, boolean stripOnRight) {
        if (surface != null || !BridgeService.isMasterConnected()) {
            return;
        }
        if (!BridgeService.peerAllowsRemote()) {
            cooldownUntil = SystemClock.uptimeMillis() + 3000L;
            BridgeService.logLine("Pindah kendali dibatalkan: HP 2 belum mengizinkan (sakelar/Aksesibilitas)");
            return;
        }
        removeStrip();
        try {
            RemoteSurface s = new RemoteSurface(ctx, BridgeService.sender(), new RemoteSurface.Host() {
                @Override
                public void onExitRequested(final String why) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            exitOverlay(why);
                        }
                    });
                }
            }, stripOnRight ? "left" : "right", startNx, startNy);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            windowManager().addView(s, lp);
            surface = s;
            BridgeService.setRemoteActive(true);
            BridgeService.logLine("Kendali HP 2 aktif (pemicu tepi layar)");
        } catch (RuntimeException e) {
            surface = null;
            BridgeService.logLine("Gagal membuka permukaan kendali: " + e.getMessage());
            refreshEdgeTrigger();
        }
    }

    /** Thread utama. */
    void exitOverlay(String why) {
        RemoteSurface s = surface;
        if (s == null) {
            return;
        }
        surface = null;
        try {
            windowManager().removeView(s);
        } catch (RuntimeException ignored) {
            // Sudah dilepas.
        }
        cooldownUntil = SystemClock.uptimeMillis() + COOLDOWN_MS;
        BridgeService.setRemoteActive(false);
        BridgeService.logLine("Kendali kembali ke HP 1: " + why);
        refreshEdgeTrigger();
    }

    /** Dipanggil dari notifikasi (tombol "Kembali ke HP 1"). */
    void requestExit(final String why) {
        main.post(new Runnable() {
            @Override
            public void run() {
                exitOverlay(why);
            }
        });
    }
}
