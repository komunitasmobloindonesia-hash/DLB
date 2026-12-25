package com.dualphone.bridge;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Pengaturan: perangkat tersimpan, pairing manual, kendali, baterai, uji coba, catatan, dan pembaruan. */
public class SettingsActivity extends Activity implements BridgeService.UiListener {

    private static final int REQ_PERM = 72;

    private Ui ui;
    private Runnable afterPermission;
    private LinearLayout devicesBox;
    private EditText etHost;
    private EditText etCode;
    private EditText etMessage;
    private Button btnSide;
    private Button btnRelease;
    private TextView tvSetup;
    private TextView tvBattery;
    private TextView tvLog;
    private TextView tvUpdate;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Ui.themed(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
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
    }

    @Override
    protected void onStop() {
        BridgeService.removeUiListener(this);
        super.onStop();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            render();
        }
    }

    @Override
    public void onBridgeChanged() {
        render();
    }

    private LinearLayout section(LinearLayout content, String title) {
        LinearLayout card = ui.card(content);
        card.addView(ui.text(title, 15, true, ui.title));
        return card;
    }

    private void action(LinearLayout parent, String label, View.OnClickListener l) {
        ui.add(parent, ui.button(label, l), 2);
    }

    private void command(String action) {
        BridgeService.command(this, action, null, null, null);
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "Tidak bisa membuka halaman tersebut", Toast.LENGTH_LONG).show();
        }
    }

    private Intent appPage(String action) {
        return new Intent(action, Uri.parse("package:" + getPackageName()));
    }

    private void build(LinearLayout content) {
        LinearLayout header = ui.row();
        header.addView(ui.button("Kembali", v -> finish()));
        TextView title = ui.text("Pengaturan", 20, true, ui.title);
        title.setPadding(ui.dp(12), 0, 0, 0);
        header.addView(title);
        content.addView(header);

        LinearLayout saved = section(content, "Perangkat tersimpan");
        devicesBox = ui.column();
        saved.addView(devicesBox);
        Switch auto = ui.toggle("Auto-reconnect", Prefs.autoReconnect(this));
        auto.setOnCheckedChangeListener((b, on) -> Prefs.setAutoReconnect(this, on));
        saved.addView(auto);
        action(saved, "Lupakan semua perangkat", v -> {
            command(BridgeService.ACTION_FORGET);
            devicesBox.postDelayed(this::render, 300);
        });

        LinearLayout pair = section(content, "Pairing manual (HP ini sebagai Pengendali)");
        etHost = new EditText(this);
        etHost.setHint("IP Penerima, contoh 192.168.1.5");
        etHost.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etHost.setSingleLine(true);
        ui.add(pair, etHost, 2);
        etCode = new EditText(this);
        etCode.setHint("Kode 6 digit");
        etCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCode.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        ui.add(pair, etCode, 0);
        action(pair, "Sambungkan", v -> connect());

        LinearLayout control = section(content, "Kendali dari HP ini (Pengendali)");
        Switch edge = ui.toggle("Pindah saat mouse menyentuh tepi layar", Prefs.edgeTrigger(this));
        edge.setOnCheckedChangeListener((b, on) -> {
            Prefs.setEdgeTrigger(this, on);
            if (on && !Settings.canDrawOverlays(this)) {
                open(appPage(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            }
            command(BridgeService.ACTION_REFRESH);
        });
        control.addView(edge);
        btnSide = ui.button("", v -> {
            String cur = Prefs.edgeSide(this);
            Prefs.setEdgeSide(this, "both".equals(cur) ? "right" : ("right".equals(cur) ? "left" : "both"));
            command(BridgeService.ACTION_REFRESH);
            render();
        });
        ui.add(control, btnSide, 0);
        action(control, "Layar kendali penuh (cadangan)", v -> {
            if (BridgeService.isMasterConnected()) {
                startActivity(new Intent(this, RemoteControlActivity.class));
            } else {
                Toast.makeText(this, "Belum terhubung", Toast.LENGTH_SHORT).show();
            }
        });

        LinearLayout receiver = section(content, "Agar HP ini bisa dikendalikan (Penerima)");
        tvSetup = ui.text("", 13, false, ui.title);
        receiver.addView(tvSetup);
        ui.add(receiver, ui.text("Bila Aksesibilitas ditolak (\"Setelan terbatas\"): coba nyalakan sekali, lalu buka Info "
                + "aplikasi, titik tiga, \"Izinkan setelan terbatas\", dan nyalakan lagi.", 12, false, ui.muted), 2);
        action(receiver, "Pengaturan Aksesibilitas", v -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        action(receiver, "Info aplikasi", v -> open(appPage(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)));
        action(receiver, "Aktifkan NEXLANE Input", v -> open(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        action(receiver, "Pilih keyboard aktif", v -> getSystemService(InputMethodManager.class).showInputMethodPicker());

        LinearLayout background = section(content, "Latar belakang dan baterai");
        Switch keep = ui.toggle("Jaga koneksi saat layar mati", Prefs.keepAwake(this));
        keep.setOnCheckedChangeListener((b, on) -> Prefs.setKeepAwake(this, on));
        background.addView(keep);
        tvBattery = ui.text("", 12, false, ui.muted);
        background.addView(tvBattery);
        action(background, "Pengaturan penghemat baterai",
                v -> open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));

        LinearLayout test = section(content, "Uji coba manual");
        action(test, "Kirim screenshot uji", v -> command(BridgeService.ACTION_SEND_LATEST));
        etMessage = new EditText(this);
        etMessage.setHint("Pesan uji");
        etMessage.setSingleLine(true);
        ui.add(test, etMessage, 0);
        action(test, "Kirim pesan uji", v -> {
            BridgeService.command(this, BridgeService.ACTION_SEND_TEXT, null, null, etMessage.getText().toString());
            etMessage.setText("");
        });
        action(test, "Uji klik di HP ini", v -> command(BridgeService.ACTION_TEST_CLICK));
        action(test, "Uji ketik di HP ini (5 detik)", v -> command(BridgeService.ACTION_TEST_TYPE));

        LinearLayout log = section(content, "Catatan aktivitas");
        action(log, "Tampilkan / sembunyikan", v ->
                tvLog.setVisibility(tvLog.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        LinearLayout tools = ui.row();
        ui.weight(tools, ui.button("Salin log", v -> copyLog()));
        ui.weight(tools, ui.button("Hapus log", v -> BridgeService.clearHistory()));
        log.addView(tools);
        tvLog = ui.text("", 11, false, ui.muted);
        tvLog.setTextIsSelectable(true);
        tvLog.setVisibility(View.GONE);
        log.addView(tvLog);

        LinearLayout info = section(content, "Info dan pembaruan");
        info.addView(ui.text("NEXLANE versi " + versionName() + " (build " + versionCode() + ")", 13, false, ui.title));
        action(info, "Periksa update", v -> {
            tvUpdate.setText("Memeriksa…");
            btnRelease.setVisibility(View.GONE);
            UpdateChecker.check(versionCode(), (message, url) -> {
                tvUpdate.setText(message);
                if (url != null) {
                    btnRelease.setVisibility(View.VISIBLE);
                    btnRelease.setOnClickListener(x -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
                }
            });
        });
        tvUpdate = ui.text("", 12, false, ui.muted);
        info.addView(tvUpdate);
        btnRelease = ui.button("Buka halaman unduhan", null);
        btnRelease.setVisibility(View.GONE);
        info.addView(btnRelease);
    }

    private void connect() {
        final String host = etHost.getText().toString().trim();
        final String code = etCode.getText().toString().trim();
        if (BridgeService.snapshot().role != BridgeService.Role.NONE) {
            Toast.makeText(this, "Matikan dulu sakelar di halaman utama", Toast.LENGTH_LONG).show();
            return;
        }
        if (!Protocol.isLanIpv4(host) || !code.matches("\\d{6}")) {
            Toast.makeText(this, "Isi IP jaringan lokal (192.168.x.x) dan kode 6 digit dari Penerima",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Runnable go = () -> {
            Prefs.setPreferController(this, true);
            BridgeService.command(this, BridgeService.ACTION_START_MASTER, host, code, null);
            finish();
        };
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!ScreenshotWatcher.hasPermission(this)) {
            need.add(ScreenshotWatcher.mediaPermission());
        }
        if (need.isEmpty()) {
            go.run();
        } else {
            afterPermission = go;
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        }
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

    private long versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    private String versionName() {
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
            return p.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private void copyLog() {
        StringBuilder sb = new StringBuilder("NEXLANE " + versionName() + " (" + versionCode() + "), "
                + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n");
        for (String line : ActivityLog.readTail(400)) {
            sb.append(line).append('\n');
        }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Log NEXLANE", sb.toString()));
        Toast.makeText(this, "Log disalin", Toast.LENGTH_SHORT).show();
    }

    private void deviceRow(BridgeService.Role role, Prefs.Device d, boolean selected) {
        LinearLayout row = ui.row();
        String text = d.name + (d.host.isEmpty() ? "" : "\n" + d.host) + (selected ? "  (dipilih)" : "");
        row.addView(ui.text(text, 13, selected, ui.title),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (role == BridgeService.Role.MASTER) {
            row.addView(ui.button("Pilih", v -> {
                Prefs.select(this, d.name);
                render();
            }));
        }
        row.addView(ui.button("Lupakan", v -> {
            Prefs.forget(this, role, d.name);
            render();
        }));
        devicesBox.addView(row);
    }

    private void render() {
        devicesBox.removeAllViews();
        Prefs.Device chosen = Prefs.selected(this);
        List<Prefs.Device> receivers = Prefs.devices(this, BridgeService.Role.MASTER);
        List<Prefs.Device> controllers = Prefs.devices(this, BridgeService.Role.SECOND);
        for (Prefs.Device d : receivers) {
            deviceRow(BridgeService.Role.MASTER, d, chosen != null && chosen.name.equals(d.name));
        }
        if (!controllers.isEmpty()) {
            devicesBox.addView(ui.text("Pengendali yang boleh menyambung ke HP ini:", 12, false, ui.muted));
            for (Prefs.Device d : controllers) {
                deviceRow(BridgeService.Role.SECOND, d, false);
            }
        }
        if (receivers.isEmpty() && controllers.isEmpty()) {
            devicesBox.addView(ui.text("Belum ada.", 12, false, ui.muted));
        }

        String side = Prefs.edgeSide(this);
        btnSide.setText("Tepi pemicu: " + ("both".equals(side) ? "kiri dan kanan" : ("right".equals(side) ? "kanan" : "kiri")));
        tvSetup.setText("Aksesibilitas: " + (DeviceAccessibilityService.isConnected() ? "aktif" : "belum")
                + "   |   NEXLANE Input: " + (DpbKeyboardService.isSelectedAsDefaultIme(this) ? "dipilih" : "belum"));
        PowerManager pm = getSystemService(PowerManager.class);
        boolean free = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        tvBattery.setText(free ? "Aplikasi dikecualikan dari penghemat baterai."
                : "Penghemat baterai aktif: XOS bisa menghentikan koneksi. Pilih \"Tanpa batasan\".");

        List<String> lines = BridgeService.snapshot().log;
        StringBuilder sb = new StringBuilder();
        for (int i = lines.size() - 1; i >= 0; i--) {
            sb.append(lines.get(i)).append('\n');
        }
        tvLog.setText(sb.toString().trim());
    }
}
