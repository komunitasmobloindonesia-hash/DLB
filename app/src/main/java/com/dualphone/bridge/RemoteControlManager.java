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
    private final java.util.ArrayList<View> strips = new java.util.ArrayList<>();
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
        String side = Prefs.edgeSide(ctx);
        if (!"left".equals(side)) {
            strips.add(addStrip(true));
        }
        if (!"right".equals(side)) {
            strips.add(addStrip(false));
        }
    }

    private View addStrip(final boolean right) {
        try {
            View v = new View(ctx);   // transparan: tidak ada garis yang terlihat
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    dp(2), WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = (right ? Gravity.END : Gravity.START) | Gravity.TOP;
            final long added = SystemClock.uptimeMillis();
            v.setOnHoverListener(new View.OnHoverListener() {
                private boolean blocked;   // kursor sudah di tepi saat strip dipasang: tunggu menjauh dulu

                @Override
                public boolean onHover(View view, MotionEvent e) {
                    if (e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) {
                        return false;
                    }
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_HOVER_EXIT) {
                        blocked = false;
                    } else if (a == MotionEvent.ACTION_HOVER_ENTER && SystemClock.uptimeMillis() - added < 400L) {
                        blocked = true;
                    } else if (!blocked && SystemClock.uptimeMillis() >= cooldownUntil) {
                        float ny = Math.max(0f, Math.min(1f, e.getY() / Math.max(1f, view.getHeight())));
                        // Keluar lewat kanan HP 1 = masuk dari kiri HP lawan, dan sebaliknya.
                        enterOverlay(right ? 0f : 1f, ny);
                    }
                    return true;
                }
            });
            windowManager().addView(v, lp);
            return v;
        } catch (RuntimeException e) {
            BridgeService.logLine("Gagal memasang pemicu tepi layar: " + e.getMessage());
            return null;
        }
    }

    private void removeStrip() {
        for (View v : strips) {
            if (v != null) {
                try {
                    windowManager().removeView(v);
                } catch (RuntimeException ignored) {
                    // Sudah dilepas sistem.
                }
            }
        }
        strips.clear();
    }

    // ------------------------------------------------------------------ penangkap mouse/keyboard

    /** Dipanggil thread mana pun: mulai kendali dari tombol di aplikasi. */
    void enterManual() {
        main.post(new Runnable() {
            @Override
            public void run() {
                enterOverlay(0.5f, 0.5f);
            }
        });
    }

    /**
     * Jendela 1 px yang fokus + pointer capture: mouse dan keyboard mengalir ke HP lawan, sedangkan layar
     * HP 1 tetap tampil normal dan masih bisa disentuh. Bila sistem menolak capture, jendela diperbesar
     * (transparan) sebagai cadangan; dalam mode cadangan layar HP 1 tidak bisa disentuh.
     */
    private void enterOverlay(float startNx, float startNy) {
        if (surface != null || !BridgeService.isMasterConnected()) {
            return;
        }
        if (!BridgeService.peerAllowsRemote()) {
            cooldownUntil = SystemClock.uptimeMillis() + 3000L;
            BridgeService.logLine("Pindah kendali dibatalkan: HP lawan belum mengizinkan (sakelar/Aksesibilitas)");
            return;
        }
        removeStrip();
        try {
            final RemoteSurface s = new RemoteSurface(ctx, BridgeService.sender(), new RemoteSurface.Host() {
                @Override
                public void onExitRequested(final String why) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            exitOverlay(why);
                        }
                    });
                }
            }, "left", startNx, startNy, true);
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            windowManager().addView(s, lp);
            surface = s;
            BridgeService.setRemoteActive(true);
            BridgeService.logLine("Kendali HP lawan aktif");
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (surface == s && !s.hasPointerCapture()) {
                        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
                        try {
                            windowManager().updateViewLayout(s, lp);
                            BridgeService.logLine("Pointer capture ditolak sistem: memakai mode absolut");
                        } catch (RuntimeException e) {
                            exitOverlay("Gagal menyiapkan mode cadangan");
                        }
                    }
                }
            }, 700L);
        } catch (RuntimeException e) {
            surface = null;
            BridgeService.logLine("Gagal mulai kendali: " + e.getMessage());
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
        BridgeService.logLine("Kendali kembali ke HP ini: " + why);
        refreshEdgeTrigger();
    }

    /** Dipanggil dari notifikasi (tombol "Kembali ke Pengendali"). */
    void requestExit(final String why) {
        main.post(new Runnable() {
            @Override
            public void run() {
                exitOverlay(why);
            }
        });
    }
}
