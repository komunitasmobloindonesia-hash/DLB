package com.dualphone.bridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Halaman utama ringkas: sakelar pairing, peran, izin inti, dan berbagi. Lainnya ada di Pengaturan. */
public class MainActivity extends Activity implements BridgeService.UiListener {

    private static final int REQ_PERM = 71;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Ui ui;
    private Runnable afterPermission;
    private boolean binding;
    private Uri shownImage;

    private Switch swPair;
    private Switch swClip;
    private Switch swShot;
    private TextView tvStatus;
    private TextView tvSub;
    private TextView tvIps;
    private TextView tvCode;
    private TextView tvDevice;
    private LinearLayout boxController;
    private LinearLayout boxReceiver;
    private Button btnController;
    private Button btnReceiver;
    private Button btnControl;
    private Button btnA11y;
    private Button btnInput;
    private Button btnOverlay;
    private Button btnShare;
    private CheckBox cbAllow;
    private ImageView ivLast;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            renderCode(BridgeService.snapshot());
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Ui.themed(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        BridgeService.loadHistory(this);
        ui = new Ui(this);
        ScrollView scroll = new ScrollView(this);
        build(ui.page(scroll));
        setContentView(scroll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        BridgeService.addUiListener(this);
        render();
        handler.post(ticker);
        if (BridgeService.snapshot().role != BridgeService.Role.NONE) {
            BridgeService.command(this, BridgeService.ACTION_REFRESH, null, null, null);
        }
    }

    @Override
    protected void onStop() {
        BridgeService.removeUiListener(this);
        handler.removeCallbacks(ticker);
        super.onStop();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            BridgeService.syncClipboardToPeer(this);
            render();
        }
    }

    @Override
    public void onBridgeChanged() {
        render();
    }

    // ------------------------------------------------------------------ susunan

    private ImageButton icon(int res, String description, View.OnClickListener l) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setContentDescription(description);
        b.setOnClickListener(l);
        return b;
    }

    private void build(LinearLayout content) {
        LinearLayout header = ui.row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.nexlane_header);
        header.addView(logo, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));
        TextView brand = ui.text("NEXLANE", 21, true, ui.title);
        brand.setPadding(ui.dp(10), 0, 0, 0);
        header.addView(brand, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(icon(R.drawable.ic_theme, "Ganti tema", v -> cycleTheme()), ui.dp(40), ui.dp(40));
        header.addView(icon(R.drawable.ic_gear, "Pengaturan",
                v -> startActivity(new Intent(this, SettingsActivity.class))), ui.dp(40), ui.dp(40));
        swPair = new Switch(this);
        swPair.setContentDescription("Sakelar pairing");
        swPair.setOnCheckedChangeListener((b, on) -> {
            if (binding) {
                return;
            }
            if (on) {
                start();
            } else {
                BridgeService.command(this, BridgeService.ACTION_STOP, null, null, null);
            }
        });
        header.addView(swPair);
        content.addView(header);

        LinearLayout status = ui.card(content);
        tvStatus = ui.text("", 15, true, ui.title);
        tvSub = ui.text("", 12, false, ui.muted);
        status.addView(tvStatus);
        status.addView(tvSub);

        LinearLayout role = ui.card(content);
        LinearLayout segment = ui.row();
        btnController = ui.button("Pengendali", v -> setRole(true));
        btnReceiver = ui.button("Penerima", v -> setRole(false));
        ui.weight(segment, btnController);
        ui.weight(segment, btnReceiver);
        role.addView(segment);

        boxController = ui.column();
        tvDevice = ui.text("", 13, false, ui.title);
        ui.add(boxController, tvDevice, 2);
        LinearLayout actions = ui.row();
        ui.weight(actions, ui.button("Pilih perangkat", v -> pickDevice()));
        btnControl = ui.button("Mulai kendali", v -> startControl());
        ui.weight(actions, btnControl);
        boxController.addView(actions);
        role.addView(boxController);

        boxReceiver = ui.column();
        tvIps = ui.text("", 14, true, ui.title);
        tvIps.setGravity(Gravity.CENTER);
        tvIps.setTextIsSelectable(true);
        ui.add(boxReceiver, tvIps, 2);
        tvCode = ui.text("", 28, true, ui.accent);
        tvCode.setGravity(Gravity.CENTER);
        ui.add(boxReceiver, tvCode, 0);
        ui.add(boxReceiver, ui.button("Kode baru",
                v -> BridgeService.command(this, BridgeService.ACTION_NEW_CODE, null, null, null)), 0);
        role.addView(boxReceiver);

        LinearLayout perm = ui.card(content);
        perm.addView(ui.text("Izin inti", 13, true, ui.title));
        LinearLayout chips = ui.row();
        btnA11y = ui.button("", v -> openSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        btnInput = ui.button("", v -> onInputClicked());
        btnOverlay = ui.button("", v -> openSettings(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()))));
        for (Button b : new Button[] {btnA11y, btnInput, btnOverlay}) {
            b.setTextSize(11);
            ui.weight(chips, b);
        }
        perm.addView(chips);
        cbAllow = new CheckBox(this);
        cbAllow.setText("Izinkan HP ini dikendalikan");
        cbAllow.setTextColor(ui.title);
        cbAllow.setOnCheckedChangeListener((b, on) -> {
            if (binding) {
                return;
            }
            if (on) {
                confirmAllow();
            } else {
                BridgeService.setRemoteInput(this, false);
            }
        });
        perm.addView(cbAllow);

        LinearLayout share = ui.card(content);
        swClip = ui.toggle("Sinkronisasi papan klip", Prefs.clipboardSync(this));
        swClip.setOnCheckedChangeListener((b, on) -> Prefs.setClipboardSync(this, on));
        swShot = ui.toggle("Screenshot senyap ke papan klip", Prefs.autoCopy(this));
        swShot.setOnCheckedChangeListener((b, on) -> Prefs.setAutoCopy(this, on));
        share.addView(swClip);
        share.addView(swShot);
        LinearLayout last = ui.row();
        ivLast = new ImageView(this);
        ivLast.setScaleType(ImageView.ScaleType.CENTER_CROP);
        last.addView(ivLast, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(56)));
        btnShare = ui.button("Bagikan screenshot terakhir", v -> shareLast());
        ui.weight(last, btnShare);
        share.addView(last);
    }

    // ------------------------------------------------------------------ aksi

    private void start() {
        if (Prefs.preferController(this)) {
            if (Prefs.hasMasterPairing(this)) {
                withPermissions(() -> BridgeService.command(this, BridgeService.ACTION_RESUME_MASTER, null, null, null));
            } else {
                Toast.makeText(this, "Belum ada perangkat: lakukan pairing manual dulu", Toast.LENGTH_LONG).show();
                startActivity(new Intent(this, SettingsActivity.class));
                render();
            }
        } else {
            withPermissions(() -> BridgeService.command(this, BridgeService.ACTION_START_SECOND, null, null, null));
        }
    }

    private void setRole(boolean controller) {
        if (BridgeService.snapshot().role != BridgeService.Role.NONE) {
            Toast.makeText(this, "Matikan sakelar di kanan atas untuk ganti peran", Toast.LENGTH_SHORT).show();
            return;
        }
        Prefs.setPreferController(this, controller);
        render();
    }

    private void pickDevice() {
        final List<Prefs.Device> list = Prefs.devices(this, BridgeService.Role.MASTER);
        if (list.isEmpty()) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = list.get(i).name + "  (" + list.get(i).host + ")";
        }
        new AlertDialog.Builder(this).setTitle("Perangkat tersimpan").setItems(names, (d, which) -> {
            Prefs.select(this, list.get(which).name);
            if (BridgeService.snapshot().role == BridgeService.Role.MASTER) {
                Toast.makeText(this, "Matikan lalu nyalakan sakelar untuk berpindah perangkat", Toast.LENGTH_LONG).show();
            }
            render();
        }).show();
    }

    private void startControl() {
        if (!BridgeService.isMasterConnected()) {
            Toast.makeText(this, "Belum terhubung", Toast.LENGTH_SHORT).show();
        } else if (!BridgeService.peerAllowsRemote()) {
            Toast.makeText(this, "Penerima belum siap: nyalakan izin dan Aksesibilitas di sana", Toast.LENGTH_LONG).show();
        } else if (Settings.canDrawOverlays(this)) {
            BridgeService.command(this, BridgeService.ACTION_ENTER_REMOTE, null, null, null);
        } else {
            startActivity(new Intent(this, RemoteControlActivity.class));
        }
    }

    private boolean isController() {
        BridgeService.Role r = BridgeService.snapshot().role;
        return r == BridgeService.Role.NONE ? Prefs.preferController(this) : r == BridgeService.Role.MASTER;
    }

    private void onInputClicked() {
        if (isController()) {
            Toast.makeText(this, "NEXLANE Input hanya dipakai di HP Penerima. Jangan dipilih di HP Pengendali.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        boolean enabled = false;
        for (InputMethodInfo i : imm.getEnabledInputMethodList()) {
            enabled |= getPackageName().equals(i.getPackageName());
        }
        if (enabled) {
            imm.showInputMethodPicker();
        } else {
            openSettings(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        }
    }

    private void confirmAllow() {
        binding = true;
        cbAllow.setChecked(false);
        binding = false;
        new AlertDialog.Builder(this)
                .setTitle("Izinkan HP ini dikendalikan?")
                .setMessage("Pengendali yang sudah dipasangkan akan bisa mengetuk, menggeser, dan mengetik di HP ini. "
                        + "Koneksi belum terenkripsi: gunakan hanya di jaringan tepercaya.")
                .setPositiveButton("Izinkan", (d, w) -> {
                    BridgeService.setRemoteInput(this, true);
                    binding = true;
                    cbAllow.setChecked(true);
                    binding = false;
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void cycleTheme() {
        String t = Prefs.theme(this);
        String next = "system".equals(t) ? "light" : ("light".equals(t) ? "dark" : "system");
        Prefs.setTheme(this, next);
        Toast.makeText(this, "Tema: " + ("system".equals(next) ? "ikut sistem" : ("light".equals(next) ? "terang" : "gelap")),
                Toast.LENGTH_SHORT).show();
        recreate();
    }

    private void shareLast() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        if (s.lastImage != null && s.lastMime != null) {
            openSettings(ImageStore.buildShareChooser(s.lastImage, s.lastMime));
        }
    }

    private void openSettings(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "Tidak bisa membuka halaman tersebut", Toast.LENGTH_LONG).show();
        }
    }

    private void withPermissions(Runnable action) {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!ScreenshotWatcher.hasPermission(this)) {
            need.add(ScreenshotWatcher.mediaPermission());
        }
        if (need.isEmpty()) {
            action.run();
            return;
        }
        afterPermission = action;
        requestPermissions(need.toArray(new String[0]), REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQ_PERM && afterPermission != null) {
            Runnable r = afterPermission;
            afterPermission = null;
            r.run();
        }
    }

    // ------------------------------------------------------------------ tampilan

    private void chip(Button b, String name, boolean on) {
        b.setText(name + (on ? "\naktif" : "\nbelum"));
        b.setTextColor(on ? ui.ok : ui.warn);
    }

    private void render() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        boolean controller = isController();
        binding = true;
        swPair.setChecked(s.role != BridgeService.Role.NONE);
        cbAllow.setChecked(Prefs.remoteInputEnabled(this));
        binding = false;

        tvStatus.setText(s.status);
        tvSub.setText((s.peer.isEmpty() ? "" : "Perangkat: " + s.peer + "  |  ")
                + "Terautentikasi, belum terenkripsi");
        btnController.setAlpha(controller ? 1f : 0.45f);
        btnReceiver.setAlpha(controller ? 0.45f : 1f);
        boxController.setVisibility(controller ? View.VISIBLE : View.GONE);
        boxReceiver.setVisibility(s.role == BridgeService.Role.SECOND ? View.VISIBLE : View.GONE);
        cbAllow.setVisibility(controller ? View.GONE : View.VISIBLE);

        Prefs.Device d = Prefs.selected(this);
        tvDevice.setText(d == null ? "Belum ada perangkat tersimpan (pairing di Pengaturan)" : d.name + "  |  " + d.host);
        btnControl.setEnabled(s.role == BridgeService.Role.MASTER && s.phase == BridgeService.Phase.CONNECTED);

        chip(btnA11y, "Aksesibilitas", DeviceAccessibilityService.isConnected());
        chip(btnInput, "NEXLANE Input", DpbKeyboardService.isSelectedAsDefaultIme(this));
        chip(btnOverlay, "Overlay", Settings.canDrawOverlays(this));

        btnShare.setEnabled(s.lastImage != null);
        if (s.lastImage != null && !s.lastImage.equals(shownImage)) {
            Bitmap bm = ImageStore.loadThumb(this, s.lastImage, 200);
            ivLast.setImageBitmap(bm);
            shownImage = s.lastImage;
        }
        ivLast.setVisibility(s.lastImage == null ? View.GONE : View.VISIBLE);
        renderCode(s);
    }

    private void renderCode(BridgeService.Snapshot s) {
        if (s.role != BridgeService.Role.SECOND) {
            return;
        }
        tvIps.setText(s.ips.isEmpty() ? "Nyalakan Wi-Fi atau hotspot" : s.ips);
        if (s.code == null) {
            tvCode.setText(s.phase == BridgeService.Phase.CONNECTED ? "Terhubung" : "");
            return;
        }
        long sec = s.codeRemainingMs / 1000L;
        tvCode.setText(sec <= 0 ? "Kedaluwarsa" : s.code.substring(0, 3) + " " + s.code.substring(3)
                + String.format(Locale.US, "  (%d:%02d)", sec / 60, sec % 60));
    }
}
