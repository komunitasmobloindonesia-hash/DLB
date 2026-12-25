package com.dualphone.bridge;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * HP 1: layar kendali penuh (jalur cadangan yang tidak butuh izin khusus). Mouse dan keyboard fisik
 * yang tersambung ke HP 1 dikirim ke HP 2 selama layar ini terbuka. Keluar dengan: mendorong mouse
 * melewati tepi kiri, tombol Kembali, atau mengetuk "Keluar" dengan jari. Layar tertutup otomatis
 * bila koneksi terputus.
 */
public class RemoteControlActivity extends Activity implements BridgeService.UiListener {

    private boolean finishing;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!BridgeService.isMasterConnected()) {
            Toast.makeText(this, "Belum terhubung ke Penerima", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!BridgeService.peerAllowsRemote()) {
            Toast.makeText(this, "Penerima belum mengizinkan kendali: nyalakan sakelar dan Aksesibilitas di Penerima",
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        RemoteSurface surface = new RemoteSurface(this, BridgeService.sender(), new RemoteSurface.Host() {
            @Override
            public void onExitRequested(String why) {
                BridgeService.logLine("Kendali kembali ke Pengendali: " + why);
                finish();
            }
        }, "left", 0.5f, 0.5f, false);
        setContentView(surface);
        surface.requestFocus();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        BridgeService.addUiListener(this);
        BridgeService.setRemoteActive(true);
    }

    @Override
    protected void onStop() {
        BridgeService.removeUiListener(this);
        BridgeService.setRemoteActive(false);
        super.onStop();
    }

    @Override
    public void onBridgeChanged() {
        if (finishing) {
            return;
        }
        if (!BridgeService.isMasterConnected()) {
            finishing = true;
            BridgeService.logLine("Kendali kembali ke Pengendali: koneksi terputus");
            finish();
        } else if (!BridgeService.isRemoteActive()) {
            // Diminta berhenti dari notifikasi "Kembali ke Pengendali".
            finishing = true;
            BridgeService.logLine("Kendali kembali ke Pengendali: dari notifikasi");
            finish();
        }
    }
}
