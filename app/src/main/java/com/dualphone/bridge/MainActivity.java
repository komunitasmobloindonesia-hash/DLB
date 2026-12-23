package com.dualphone.bridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Antarmuka tunggal. Aktivitas ini hanya menampilkan state dari BridgeService dan mengirim
 * perintah; seluruh koneksi hidup di service sehingga tetap berjalan saat aplikasi ditutup.
 */
public class MainActivity extends Activity implements BridgeService.UiListener {

    private static final int REQ_PERM = 71;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int COLOR_TITLE = Color.parseColor("#14213D");
    private static final int COLOR_MUTED = Color.parseColor("#5C677D");

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable afterPermission;
    private Uri shownImage;

    private ScrollView scroll;
    private LinearLayout content;
    private TextView tvStatus;
    private TextView tvPeer;

    // peran
    private LinearLayout gIdle;
    private EditText etHost;
    private EditText etCode;
    private Button btnResume;
    private Button btnForget;

    private LinearLayout gSecond;
    private TextView tvIps;
    private TextView tvCode;
    private TextView tvCodeInfo;
    private ImageView ivLast;
    private Button btnShare;
    private Button btnCopy;
    private CheckBox cbAuto;

    private LinearLayout gMaster;
    private EditText etMsg;

    // kendali: HP 2 (persiapan) dan HP 1 (pemicu)
    private LinearLayout gRemote2;
    private TextView tvA11y;
    private TextView tvIme;
    private CheckBox cbRemote;

    private LinearLayout gRemote1;
    private TextView tvRemote1;
    private CheckBox cbEdge;
    private Button btnSide;
    private TextView tvOverlay;
    private Button btnOverlay;

    // umum
    private CheckBox cbKeep;
    private TextView tvBattery;
    private TextView tvVersion;
    private TextView tvLog;

    private boolean binding;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            renderTimer();
            ui.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------ siklus hidup

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BridgeService.loadHistory(this);
        buildUi();
        setContentView(scroll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        BridgeService.addUiListener(this);
        render();
        ui.post(ticker);
        BridgeService.Snapshot s = BridgeService.snapshot();
        if (s.role != BridgeService.Role.NONE) {
            // Kembali dari pengaturan: kirim ulang status kesiapan kendali ke HP 1.
            BridgeService.command(this, BridgeService.ACTION_REFRESH, null, null, null);
        }
    }

    @Override
    protected void onStop() {
        BridgeService.removeUiListener(this);
        ui.removeCallbacks(ticker);
        super.onStop();
    }

    @Override
    public void onBridgeChanged() {
        render();
    }

    // ------------------------------------------------------------------ izin

    private void withPermissions(boolean needMedia, Runnable action) {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (needMedia && !ScreenshotWatcher.hasPermission(this)) {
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
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            Runnable r = afterPermission;
            afterPermission = null;
            if (r != null) {
                r.run();
            }
        }
    }

    private void openSettings(Intent i, String failMessage) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, failMessage, Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ membangun UI

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView label(String s, float sp, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setSingleLine(true);
        return e;
    }

    private CheckBox check(String text) {
        CheckBox c = new CheckBox(this);
        c.setText(text);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        return c;
    }

    private LinearLayout card() {
        LinearLayout c = column();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#E0E4EA"));
        c.setBackground(bg);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        return c;
    }

    private void add(LinearLayout parent, View v, int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(topMarginDp);
        parent.addView(v, lp);
    }

    private void buildUi() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.parseColor("#F3F5F9"));
        content = column();
        content.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int l;
            int t;
            int r;
            int b;
            if (Build.VERSION.SDK_INT >= 30) {
                int mask = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
                if (Build.VERSION.SDK_INT >= 35) {
                    mask |= WindowInsets.Type.ime();
                }
                Insets i = insets.getInsets(mask);
                l = i.left;
                t = i.top;
                r = i.right;
                b = i.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft();
                t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight();
                b = insets.getSystemWindowInsetBottom();
            }
            content.setPadding(l + dp(16), t + dp(16), r + dp(16), b + dp(24));
            return insets;
        });

        add(content, label("DualPhone Bridge", 24, true, COLOR_TITLE), 0);
        add(content, label("Satu keyboard & mouse untuk dua HP, plus screenshot otomatis. "
                + "Koneksi hanya diautentikasi, TIDAK dienkripsi: pakai di jaringan tepercaya.",
                12, false, COLOR_MUTED), 4);

        LinearLayout status = card();
        tvStatus = label("Belum aktif", 16, true, COLOR_TITLE);
        tvPeer = label("", 13, false, Color.parseColor("#2A6F4E"));
        status.addView(tvStatus, new LinearLayout.LayoutParams(MATCH, WRAP));
        add(status, tvPeer, 4);
        add(content, status, 14);

        buildIdleGroup();
        buildSecondGroup();
        buildMasterGroup();
        buildRemote2Group();
        buildRemote1Group();
        buildCommonGroup();

        add(content, label("Catatan aktivitas (tersimpan, urut terbaru di atas)", 13, true, COLOR_TITLE), 18);
        tvLog = label("", 11, false, Color.parseColor("#33415C"));
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextIsSelectable(true);
        add(content, tvLog, 4);
        tvVersion = label("", 11, false, COLOR_MUTED);
        add(content, tvVersion, 10);
    }

    private void buildIdleGroup() {
        gIdle = card();
        add(gIdle, label("Pilih peran HP ini", 15, true, COLOR_TITLE), 0);

        add(gIdle, label("HP 2 (layar kedua): menampilkan kode, menerima screenshot, dan bisa dikendalikan HP 1.",
                12, false, COLOR_MUTED), 6);
        add(gIdle, button("Jadikan HP ini HP 2 (layar kedua)", v ->
                withPermissions(false, () -> BridgeService.command(this,
                        BridgeService.ACTION_START_SECOND, null, null, null))), 4);

        add(gIdle, label("HP 1 (master): tempat keyboard & mouse terpasang. Sambungkan ke HP 2:",
                12, false, COLOR_MUTED), 18);
        etHost = field("IP HP 2, contoh 192.168.1.23",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        add(gIdle, etHost, 4);
        etCode = field("Kode 6 digit dari HP 2", InputType.TYPE_CLASS_NUMBER);
        etCode.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        add(gIdle, etCode, 0);
        add(gIdle, button("Sambungkan sebagai HP 1", v -> onConnectClicked()), 6);

        btnResume = button("Sambungkan ulang", v ->
                withPermissions(true, () -> BridgeService.command(this,
                        BridgeService.ACTION_RESUME_MASTER, null, null, null)));
        add(gIdle, btnResume, 4);
        btnForget = button("Lupakan pairing tersimpan", v -> {
            BridgeService.command(this, BridgeService.ACTION_FORGET, null, null, null);
            ui.postDelayed(this::render, 300);
        });
        add(gIdle, btnForget, 0);
        add(content, gIdle, 14);
    }

    private void buildSecondGroup() {
        gSecond = card();
        add(gSecond, label("HP 2 aktif", 15, true, COLOR_TITLE), 0);
        add(gSecond, label("Masukkan IP dan kode ini di HP 1:", 12, false, COLOR_MUTED), 6);
        tvIps = label("", 15, true, Color.parseColor("#1D3557"));
        tvIps.setTextIsSelectable(true);
        add(gSecond, tvIps, 4);
        tvCode = label("— — —", 34, true, Color.parseColor("#1565C0"));
        tvCode.setGravity(Gravity.CENTER);
        tvCode.setTextIsSelectable(true);
        add(gSecond, tvCode, 10);
        tvCodeInfo = label("", 12, false, COLOR_MUTED);
        tvCodeInfo.setGravity(Gravity.CENTER);
        add(gSecond, tvCodeInfo, 0);
        add(gSecond, button("Kode baru", v ->
                BridgeService.command(this, BridgeService.ACTION_NEW_CODE, null, null, null)), 6);

        add(gSecond, label("Screenshot terakhir dari HP 1", 13, true, COLOR_TITLE), 16);
        ivLast = new ImageView(this);
        ivLast.setAdjustViewBounds(true);
        ivLast.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivLast.setMaxHeight(dp(320));
        ivLast.setVisibility(View.GONE);
        add(gSecond, ivLast, 6);
        btnShare = button("Bagikan…", v -> onShareClicked());
        add(gSecond, btnShare, 4);
        btnCopy = button("Salin ke clipboard", v -> onCopyClicked());
        add(gSecond, btnCopy, 0);
        cbAuto = check("Salin otomatis tiap screenshot masuk (menimpa isi clipboard)");
        cbAuto.setChecked(Prefs.autoCopy(this));
        cbAuto.setOnCheckedChangeListener((b, on) -> Prefs.setAutoCopy(this, on));
        add(gSecond, cbAuto, 6);

        add(gSecond, button("Berhenti", v ->
                BridgeService.command(this, BridgeService.ACTION_STOP, null, null, null)), 14);
        add(content, gSecond, 14);
    }

    private void buildMasterGroup() {
        gMaster = card();
        add(gMaster, label("HP 1 aktif", 15, true, COLOR_TITLE), 0);
        add(gMaster, label("Screenshot yang Anda ambil di HP ini dikirim otomatis ke HP 2.",
                12, false, COLOR_MUTED), 6);
        add(gMaster, button("Kirim screenshot terbaru sekarang (uji)", v ->
                BridgeService.command(this, BridgeService.ACTION_SEND_LATEST, null, null, null)), 8);
        etMsg = field("Pesan uji ke HP 2", InputType.TYPE_CLASS_TEXT);
        add(gMaster, etMsg, 8);
        add(gMaster, button("Kirim pesan uji", v -> {
            String t = etMsg.getText().toString();
            BridgeService.command(this, BridgeService.ACTION_SEND_TEXT, null, null, t);
            etMsg.setText("");
        }), 0);
        add(gMaster, button("Putuskan", v ->
                BridgeService.command(this, BridgeService.ACTION_STOP, null, null, null)), 14);
        add(content, gMaster, 14);
    }

    /** HP 2: persiapan agar bisa dikendalikan. Semuanya manual dan dapat dimatikan kapan saja. */
    private void buildRemote2Group() {
        gRemote2 = card();
        add(gRemote2, label("Dikendalikan dari HP 1 (HP 2)", 15, true, COLOR_TITLE), 0);
        add(gRemote2, label("Agar mouse dan keyboard HP 1 bisa dipakai di HP ini, aktifkan dua layanan di bawah "
                + "dan nyalakan sakelar izin. Aksesibilitas hanya dipakai untuk menjalankan ketukan, seretan, dan "
                + "scroll yang Anda kirim; tidak membaca isi layar. Keyboard DualPhone hanya menyisipkan ketikan "
                + "dari HP 1 (keyboard layar HP ini diganti bar kecil selama dipilih).",
                12, false, COLOR_MUTED), 6);

        tvA11y = label("", 13, true, COLOR_TITLE);
        add(gRemote2, tvA11y, 12);
        add(gRemote2, button("Buka pengaturan Aksesibilitas", v -> openSettings(
                new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "Tidak bisa membuka pengaturan")), 4);
        add(gRemote2, label("Bila opsi DualPhone abu-abu (Android 13+ untuk aplikasi di luar Play Store): buka Info "
                + "aplikasi, ketuk titik tiga di kanan atas, pilih \"Izinkan setelan terbatas\", lalu ulangi.",
                11, false, COLOR_MUTED), 4);
        add(gRemote2, button("Buka Info aplikasi", v -> openSettings(
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())), "Tidak bisa membuka Info aplikasi")), 4);

        tvIme = label("", 13, true, COLOR_TITLE);
        add(gRemote2, tvIme, 14);
        add(gRemote2, button("Pengaturan keyboard (aktifkan DualPhone)", v -> openSettings(
                new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS), "Tidak bisa membuka pengaturan")), 4);
        add(gRemote2, button("Pilih keyboard aktif", v -> {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        }), 0);

        cbRemote = check("Izinkan HP 1 mengendalikan HP ini (sentuhan dan ketikan)");
        cbRemote.setChecked(Prefs.remoteInputEnabled(this));
        cbRemote.setOnCheckedChangeListener((b, on) -> {
            if (binding) {
                return;
            }
            if (on) {
                b.setChecked(false);
                confirmEnableRemote();
            } else {
                BridgeService.setRemoteInput(this, false);
            }
        });
        add(gRemote2, cbRemote, 14);

        add(gRemote2, label("Uji mandiri (tanpa HP 1):", 12, false, COLOR_MUTED), 8);
        add(gRemote2, button("Uji klik di tengah layar", v ->
                BridgeService.command(this, BridgeService.ACTION_TEST_CLICK, null, null, null)), 2);
        add(gRemote2, button("Uji ketik (fokuskan kolom teks dalam 5 detik)", v -> {
            BridgeService.command(this, BridgeService.ACTION_TEST_TYPE, null, null, null);
            Toast.makeText(this, "Pindah ke aplikasi lain dan ketuk kolom teks sekarang", Toast.LENGTH_LONG).show();
        }), 0);
        add(content, gRemote2, 14);
    }

    private void confirmEnableRemote() {
        new AlertDialog.Builder(this)
                .setTitle("Izinkan HP 1 mengendalikan HP ini?")
                .setMessage("HP 1 yang sudah dipasangkan akan bisa mengetuk, menyeret, men-scroll, dan mengetik "
                        + "di HP ini. Koneksi TIDAK dienkripsi, jadi nyalakan hanya di jaringan tepercaya. "
                        + "Anda bisa mematikannya kapan saja dengan sakelar ini atau tombol Putuskan.")
                .setPositiveButton("Izinkan", (d, w) -> {
                    BridgeService.setRemoteInput(this, true);
                    binding = true;
                    cbRemote.setChecked(true);
                    binding = false;
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    /** HP 1: memulai kendali ke HP 2. */
    private void buildRemote1Group() {
        gRemote1 = card();
        add(gRemote1, label("Mengendalikan HP 2 (HP 1)", 15, true, COLOR_TITLE), 0);
        tvRemote1 = label("", 12, false, COLOR_MUTED);
        add(gRemote1, tvRemote1, 6);
        add(gRemote1, button("Mulai kendali HP 2 (layar penuh)", v -> onStartRemote()), 8);
        add(gRemote1, label("Mouse dan keyboard yang tersambung ke HP ini akan dikirim ke HP 2. Keluar: dorong "
                + "mouse melewati tepi kiri, tombol Kembali, atau ketuk Keluar dengan jari.",
                11, false, COLOR_MUTED), 4);

        cbEdge = check("Pindah otomatis saat mouse menyentuh tepi layar (eksperimental)");
        cbEdge.setChecked(Prefs.edgeTrigger(this));
        cbEdge.setOnCheckedChangeListener((b, on) -> {
            if (binding) {
                return;
            }
            Prefs.setEdgeTrigger(this, on);
            if (on && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Beri izin \"Tampil di atas aplikasi lain\" dulu", Toast.LENGTH_LONG).show();
                onOverlayClicked();
            }
            BridgeService.command(this, BridgeService.ACTION_REFRESH, null, null, null);
        });
        add(gRemote1, cbEdge, 14);
        btnSide = button("", v -> {
            Prefs.setEdgeSide(this, "right".equals(Prefs.edgeSide(this)) ? "left" : "right");
            render();
            BridgeService.command(this, BridgeService.ACTION_REFRESH, null, null, null);
        });
        add(gRemote1, btnSide, 0);
        tvOverlay = label("", 12, false, COLOR_MUTED);
        add(gRemote1, tvOverlay, 6);
        btnOverlay = button("Beri izin \"Tampil di atas aplikasi lain\"", v -> onOverlayClicked());
        add(gRemote1, btnOverlay, 2);
        add(content, gRemote1, 14);
    }

    private void buildCommonGroup() {
        LinearLayout g = card();
        add(g, label("Latar belakang dan catatan", 15, true, COLOR_TITLE), 0);
        cbKeep = check("Jaga koneksi saat layar mati (CPU dan Wi-Fi tetap menyala, lebih boros baterai)");
        cbKeep.setChecked(Prefs.keepAwake(this));
        cbKeep.setOnCheckedChangeListener((b, on) -> {
            Prefs.setKeepAwake(this, on);
            Toast.makeText(this, "Berlaku pada sambungan berikutnya", Toast.LENGTH_SHORT).show();
        });
        add(g, cbKeep, 8);
        tvBattery = label("", 12, false, COLOR_MUTED);
        add(g, tvBattery, 6);
        add(g, button("Pengaturan penghemat baterai", v -> openSettings(
                new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                "Tidak bisa membuka pengaturan baterai")), 4);
        add(g, button("Salin catatan aktivitas", v -> copyLog()), 8);
        add(g, button("Hapus catatan aktivitas", v -> BridgeService.clearHistory()), 0);
        add(content, g, 14);
    }

    // ------------------------------------------------------------------ aksi

    private void onConnectClicked() {
        final String host = etHost.getText().toString().trim();
        final String code = etCode.getText().toString().trim();
        if (!host.matches("[A-Za-z0-9.\\-]{1,253}")) {
            Toast.makeText(this, "IP HP 2 belum valid", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!code.matches("\\d{6}")) {
            Toast.makeText(this, "Kode harus 6 digit", Toast.LENGTH_SHORT).show();
            return;
        }
        withPermissions(true, () -> BridgeService.command(this,
                BridgeService.ACTION_START_MASTER, host, code, null));
    }

    private void onStartRemote() {
        if (!BridgeService.isMasterConnected()) {
            Toast.makeText(this, "Hubungkan ke HP 2 dulu", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!BridgeService.peerAllowsRemote()) {
            Toast.makeText(this, "HP 2 belum siap: nyalakan sakelar izin dan layanan Aksesibilitas di HP 2",
                    Toast.LENGTH_LONG).show();
            return;
        }
        startActivity(new Intent(this, RemoteControlActivity.class));
    }

    private void onOverlayClicked() {
        openSettings(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName())), "Tidak bisa membuka pengaturan izin");
    }

    private void onShareClicked() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        if (s.lastImage == null || s.lastMime == null) {
            return;
        }
        try {
            startActivity(ImageStore.buildShareChooser(s.lastImage, s.lastMime));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Tidak ada aplikasi untuk membagikan", Toast.LENGTH_SHORT).show();
        }
    }

    private void onCopyClicked() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        if (s.lastImage == null) {
            return;
        }
        try {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newUri(getContentResolver(), "Screenshot", s.lastImage));
            Toast.makeText(this, "Screenshot disalin", Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            Toast.makeText(this, "Gagal menyalin: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void copyLog() {
        List<String> lines = ActivityLog.readTail(400);
        StringBuilder sb = new StringBuilder();
        sb.append("DualPhone Bridge ").append(versionText()).append('\n');
        sb.append("Perangkat: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(", Android ").append(Build.VERSION.RELEASE).append(" (API ")
                .append(Build.VERSION.SDK_INT).append(")\n\n");
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        try {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("Catatan DualPhone Bridge", sb.toString()));
            Toast.makeText(this, "Catatan disalin (" + lines.size() + " baris)", Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            Toast.makeText(this, "Gagal menyalin: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private String versionText() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName + " (build " + pi.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    // ------------------------------------------------------------------ render

    private boolean imeEnabledInSystem() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm == null) {
            return false;
        }
        for (InputMethodInfo i : imm.getEnabledInputMethodList()) {
            if (getPackageName().equals(i.getPackageName())) {
                return true;
            }
        }
        return false;
    }

    private void render() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        tvStatus.setText(s.status);
        tvPeer.setText(s.peer.isEmpty() ? "" : "Perangkat lain: " + s.peer);
        tvPeer.setVisibility(s.peer.isEmpty() ? View.GONE : View.VISIBLE);

        boolean idle = s.role == BridgeService.Role.NONE;
        gIdle.setVisibility(idle ? View.VISIBLE : View.GONE);
        gSecond.setVisibility(s.role == BridgeService.Role.SECOND ? View.VISIBLE : View.GONE);
        gMaster.setVisibility(s.role == BridgeService.Role.MASTER ? View.VISIBLE : View.GONE);
        gRemote2.setVisibility(s.role == BridgeService.Role.MASTER ? View.GONE : View.VISIBLE);
        gRemote1.setVisibility(s.role == BridgeService.Role.MASTER ? View.VISIBLE : View.GONE);

        if (idle) {
            boolean has = Prefs.hasMasterPairing(this);
            btnResume.setVisibility(has ? View.VISIBLE : View.GONE);
            btnForget.setVisibility(has ? View.VISIBLE : View.GONE);
            if (has) {
                String peer = Prefs.lastPeer(this);
                btnResume.setText("Sambungkan ulang ke " + (peer == null ? Prefs.lastHost(this) : peer));
            }
        }
        if (s.role == BridgeService.Role.SECOND) {
            tvIps.setText(s.ips.isEmpty()
                    ? "Tidak ada IP Wi-Fi terdeteksi. Nyalakan Wi-Fi atau hotspot."
                    : s.ips);
            renderTimer();
            renderImage(s);
        }
        if (s.role != BridgeService.Role.MASTER) {
            renderRemote2();
        } else {
            renderRemote1(s);
        }
        renderCommon();

        StringBuilder sb = new StringBuilder();
        for (int i = s.log.size() - 1; i >= 0; i--) {
            sb.append(s.log.get(i)).append('\n');
        }
        tvLog.setText(sb.toString().trim());
    }

    private void renderRemote2() {
        boolean a11y = DeviceAccessibilityService.isConnected();
        tvA11y.setText("Aksesibilitas: " + (a11y ? "AKTIF" : "belum aktif"));
        tvA11y.setTextColor(a11y ? Color.parseColor("#2A6F4E") : Color.parseColor("#B00020"));
        boolean enabled = imeEnabledInSystem();
        boolean selected = DpbKeyboardService.isSelectedAsDefaultIme(this);
        tvIme.setText("Keyboard DualPhone: " + (selected ? "DIPILIH"
                : (enabled ? "aktif di sistem, belum dipilih" : "belum diaktifkan")));
        tvIme.setTextColor(selected ? Color.parseColor("#2A6F4E") : Color.parseColor("#B00020"));
        binding = true;
        cbRemote.setChecked(Prefs.remoteInputEnabled(this));
        binding = false;
    }

    private void renderRemote1(BridgeService.Snapshot s) {
        String text;
        if (s.phase != BridgeService.Phase.CONNECTED) {
            text = "Belum terhubung ke HP 2.";
        } else if (s.peerRemoteState < 0) {
            text = "Status kendali HP 2 belum diketahui (HP 2 memakai versi lama atau belum melapor).";
        } else {
            int v = s.peerRemoteState;
            text = "HP 2: kendali " + ((v & Protocol.RS_ENABLED) != 0 ? "diizinkan" : "BELUM diizinkan")
                    + ", Aksesibilitas " + ((v & Protocol.RS_ACCESSIBILITY) != 0 ? "aktif" : "belum aktif")
                    + ", keyboard " + ((v & Protocol.RS_KEYBOARD) != 0 ? "siap" : "belum siap (fokuskan kolom teks di HP 2)");
        }
        if (s.remoteActive) {
            text += "\nKendali sedang aktif.";
        }
        tvRemote1.setText(text);
        binding = true;
        cbEdge.setChecked(Prefs.edgeTrigger(this));
        binding = false;
        btnSide.setText("Strip pemicu di tepi " + ("right".equals(Prefs.edgeSide(this)) ? "KANAN (HP 2 di sebelah kanan)"
                : "KIRI (HP 2 di sebelah kiri)") + ": ketuk untuk ganti");
        boolean overlayOk = Settings.canDrawOverlays(this);
        tvOverlay.setText("Izin \"Tampil di atas aplikasi lain\": " + (overlayOk ? "diberikan" : "belum diberikan"));
        btnOverlay.setVisibility(overlayOk ? View.GONE : View.VISIBLE);
    }

    private void renderCommon() {
        PowerManager pm = getSystemService(PowerManager.class);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        tvBattery.setText("Penghemat baterai untuk aplikasi ini: "
                + (ignoring ? "dikecualikan (baik untuk koneksi latar belakang)"
                : "AKTIF. Android/XOS bisa menghentikan koneksi di latar belakang. Buka pengaturan di bawah, "
                + "cari DualPhone Bridge, lalu pilih \"Tanpa batasan\" atau \"Jangan dioptimalkan\"."));
        tvVersion.setText("Versi " + versionText());
    }

    private void renderTimer() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        if (s.role != BridgeService.Role.SECOND) {
            return;
        }
        if (s.code == null) {
            tvCode.setText("— — —");
            tvCodeInfo.setText(s.phase == BridgeService.Phase.CONNECTED
                    ? "Kode sudah dipakai" : "Belum ada kode aktif");
            return;
        }
        tvCode.setText(s.code.substring(0, 3) + " " + s.code.substring(3));
        long sec = s.codeRemainingMs / 1000L;
        if (sec <= 0) {
            tvCodeInfo.setText("Kedaluwarsa. Ketuk \"Kode baru\".");
        } else {
            tvCodeInfo.setText(String.format(Locale.US, "Berlaku %d:%02d", sec / 60, sec % 60));
        }
    }

    private void renderImage(BridgeService.Snapshot s) {
        boolean has = s.lastImage != null;
        btnShare.setEnabled(has);
        btnCopy.setEnabled(has);
        if (!has) {
            ivLast.setVisibility(View.GONE);
            shownImage = null;
            return;
        }
        if (!s.lastImage.equals(shownImage)) {
            Bitmap bm = ImageStore.loadThumb(this, s.lastImage, 900);
            if (bm != null) {
                ivLast.setImageBitmap(bm);
                ivLast.setVisibility(View.VISIBLE);
            } else {
                ivLast.setVisibility(View.GONE);
            }
            shownImage = s.lastImage;
        }
    }
}
