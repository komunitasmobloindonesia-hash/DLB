package com.dualphone.bridge;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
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

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable afterPermission;
    private Uri shownImage;

    private ScrollView scroll;
    private LinearLayout content;
    private TextView tvStatus;
    private TextView tvPeer;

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

    private TextView tvLog;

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
        buildUi();
        setContentView(scroll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        BridgeService.setUiListener(this);
        render();
        ui.post(ticker);
    }

    @Override
    protected void onStop() {
        BridgeService.setUiListener(null);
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
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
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

        add(content, label("DualPhone Bridge", 24, true, Color.parseColor("#14213D")), 0);
        add(content, label("Satu keyboard & mouse untuk dua HP, plus screenshot otomatis. "
                + "Koneksi hanya diautentikasi, TIDAK dienkripsi: pakai di jaringan tepercaya.",
                12, false, Color.parseColor("#5C677D")), 4);

        LinearLayout status = card();
        tvStatus = label("Belum aktif", 16, true, Color.parseColor("#14213D"));
        tvPeer = label("", 13, false, Color.parseColor("#2A6F4E"));
        status.addView(tvStatus, new LinearLayout.LayoutParams(MATCH, WRAP));
        add(status, tvPeer, 4);
        add(content, status, 14);

        buildIdleGroup();
        buildSecondGroup();
        buildMasterGroup();

        add(content, label("Catatan aktivitas", 13, true, Color.parseColor("#14213D")), 18);
        tvLog = label("", 11, false, Color.parseColor("#33415C"));
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextIsSelectable(true);
        add(content, tvLog, 4);
    }

    private void buildIdleGroup() {
        gIdle = card();
        add(gIdle, label("Pilih peran HP ini", 15, true, Color.parseColor("#14213D")), 0);

        add(gIdle, label("HP 2 (layar kedua): menampilkan kode dan menerima screenshot.",
                12, false, Color.parseColor("#5C677D")), 6);
        add(gIdle, button("Jadikan HP ini HP 2 (layar kedua)", v ->
                withPermissions(false, () -> BridgeService.command(this,
                        BridgeService.ACTION_START_SECOND, null, null, null))), 4);

        add(gIdle, label("HP 1 (master): tempat keyboard & mouse terpasang. Sambungkan ke HP 2:",
                12, false, Color.parseColor("#5C677D")), 18);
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
        add(gSecond, label("HP 2 aktif", 15, true, Color.parseColor("#14213D")), 0);
        add(gSecond, label("Masukkan IP dan kode ini di HP 1:", 12, false, Color.parseColor("#5C677D")), 6);
        tvIps = label("", 15, true, Color.parseColor("#1D3557"));
        tvIps.setTextIsSelectable(true);
        add(gSecond, tvIps, 4);
        tvCode = label("— — —", 34, true, Color.parseColor("#1565C0"));
        tvCode.setGravity(Gravity.CENTER);
        tvCode.setTextIsSelectable(true);
        add(gSecond, tvCode, 10);
        tvCodeInfo = label("", 12, false, Color.parseColor("#5C677D"));
        tvCodeInfo.setGravity(Gravity.CENTER);
        add(gSecond, tvCodeInfo, 0);
        add(gSecond, button("Kode baru", v ->
                BridgeService.command(this, BridgeService.ACTION_NEW_CODE, null, null, null)), 6);

        add(gSecond, label("Screenshot terakhir dari HP 1", 13, true, Color.parseColor("#14213D")), 16);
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
        cbAuto = new CheckBox(this);
        cbAuto.setText("Salin otomatis tiap screenshot masuk (menimpa isi clipboard)");
        cbAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cbAuto.setChecked(Prefs.autoCopy(this));
        cbAuto.setOnCheckedChangeListener((b, on) -> Prefs.setAutoCopy(this, on));
        add(gSecond, cbAuto, 6);

        add(gSecond, button("Berhenti", v ->
                BridgeService.command(this, BridgeService.ACTION_STOP, null, null, null)), 14);
        add(content, gSecond, 14);
    }

    private void buildMasterGroup() {
        gMaster = card();
        add(gMaster, label("HP 1 aktif", 15, true, Color.parseColor("#14213D")), 0);
        add(gMaster, label("Screenshot yang Anda ambil di HP ini dikirim otomatis ke HP 2.",
                12, false, Color.parseColor("#5C677D")), 6);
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

    // ------------------------------------------------------------------ render

    private void render() {
        BridgeService.Snapshot s = BridgeService.snapshot();
        tvStatus.setText(s.status);
        tvPeer.setText(s.peer.isEmpty() ? "" : "Perangkat lain: " + s.peer);
        tvPeer.setVisibility(s.peer.isEmpty() ? View.GONE : View.VISIBLE);

        boolean idle = s.role == BridgeService.Role.NONE;
        gIdle.setVisibility(idle ? View.VISIBLE : View.GONE);
        gSecond.setVisibility(s.role == BridgeService.Role.SECOND ? View.VISIBLE : View.GONE);
        gMaster.setVisibility(s.role == BridgeService.Role.MASTER ? View.VISIBLE : View.GONE);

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
        StringBuilder sb = new StringBuilder();
        for (int i = s.log.size() - 1; i >= 0; i--) {
            sb.append(s.log.get(i)).append('\n');
        }
        tvLog.setText(sb.toString().trim());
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
