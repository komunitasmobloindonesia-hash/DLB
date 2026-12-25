package com.dualphone.bridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pemilik seluruh siklus hidup koneksi.
 *
 * HP 2 (Role.SECOND): membuka server TCP, menampilkan kode 6 digit (berlaku 3 menit),
 *   menerima gambar dan menyimpannya ke galeri + notifikasi.
 * HP 1 (Role.MASTER): menyambung ke HP 2 dengan IP + kode, lalu memantau screenshot dan
 *   mengirimnya otomatis. Bila koneksi putus tak sengaja, menyambung ulang otomatis
 *   memakai kunci resume (tanpa kode baru).
 *
 * Berjalan sebagai foreground service (tipe connectedDevice) dengan notifikasi permanen
 * yang memiliki tombol "Putuskan".
 */
public class BridgeService extends Service {

    // ------------------------------------------------------------------ API publik

    static final String ACTION_START_SECOND = "com.dualphone.bridge.action.START_SECOND";
    static final String ACTION_START_MASTER = "com.dualphone.bridge.action.START_MASTER";
    static final String ACTION_RESUME_MASTER = "com.dualphone.bridge.action.RESUME_MASTER";
    static final String ACTION_NEW_CODE = "com.dualphone.bridge.action.NEW_CODE";
    static final String ACTION_SEND_TEXT = "com.dualphone.bridge.action.SEND_TEXT";
    static final String ACTION_SEND_LATEST = "com.dualphone.bridge.action.SEND_LATEST";
    static final String ACTION_COPY_LAST = "com.dualphone.bridge.action.COPY_LAST";
    static final String ACTION_FORGET = "com.dualphone.bridge.action.FORGET";
    static final String ACTION_STOP = "com.dualphone.bridge.action.STOP";
    static final String ACTION_SET_REMOTE_INPUT = "com.dualphone.bridge.action.SET_REMOTE_INPUT";
    static final String ACTION_TEST_CLICK = "com.dualphone.bridge.action.TEST_CLICK";
    static final String ACTION_TEST_TYPE = "com.dualphone.bridge.action.TEST_TYPE";
    static final String ACTION_EXIT_REMOTE = "com.dualphone.bridge.action.EXIT_REMOTE";
    static final String ACTION_ENTER_REMOTE = "com.dualphone.bridge.action.ENTER_REMOTE";
    static final String ACTION_REFRESH = "com.dualphone.bridge.action.REFRESH";

    static final String EXTRA_HOST = "host";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_TEXT = "text";
    static final String EXTRA_ON = "on";

    enum Role { NONE, MASTER, SECOND }

    enum Phase { IDLE, LISTENING, CONNECTING, CONNECTED, RECONNECTING, ERROR }

    interface UiListener {
        void onBridgeChanged();
    }

    static final class Snapshot {
        final Role role;
        final Phase phase;
        final String status;
        final String peer;
        final String ips;
        final String code;
        final long codeRemainingMs;
        final Uri lastImage;
        final String lastMime;
        final List<String> log;
        /** Bitmask Protocol.RS_* dari HP 2, atau -1 bila belum diketahui. */
        final int peerRemoteState;
        final boolean remoteActive;

        Snapshot(Role role, Phase phase, String status, String peer, String ips, String code,
                 long codeRemainingMs, Uri lastImage, String lastMime, List<String> log,
                 int peerRemoteState, boolean remoteActive) {
            this.role = role;
            this.phase = phase;
            this.status = status;
            this.peer = peer;
            this.ips = ips;
            this.code = code;
            this.codeRemainingMs = codeRemainingMs;
            this.lastImage = lastImage;
            this.lastMime = lastMime;
            this.log = log;
            this.peerRemoteState = peerRemoteState;
            this.remoteActive = remoteActive;
        }
    }

    static void command(Context c, String action, String host, String code, String text) {
        Intent i = new Intent(c, BridgeService.class).setAction(action);
        if (host != null) {
            i.putExtra(EXTRA_HOST, host);
        }
        if (code != null) {
            i.putExtra(EXTRA_CODE, code);
        }
        if (text != null) {
            i.putExtra(EXTRA_TEXT, text);
        }
        if (ACTION_START_SECOND.equals(action) || ACTION_START_MASTER.equals(action)
                || ACTION_RESUME_MASTER.equals(action)) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }

    static Snapshot snapshot() {
        synchronized (LOCK) {
            long remaining = sCode == null ? 0L : Math.max(0L, sCodeExpiry - SystemClock.elapsedRealtime());
            return new Snapshot(sRole, sPhase, sStatus, sPeer, sIps, sCode, remaining, sLastImage, sLastMime,
                    new ArrayList<>(sLog), sPeerRemoteState, sRemoteActive);
        }
    }

    /** Mengatur sakelar "Izinkan kendali" di HP 2 lewat layanan (juga mengirim status ke HP 1). */
    static void setRemoteInput(Context c, boolean on) {
        Intent i = new Intent(c, BridgeService.class).setAction(ACTION_SET_REMOTE_INPUT).putExtra(EXTRA_ON, on);
        c.startService(i);
    }

    /** Menghapus riwayat aktivitas (memori dan berkas). */
    static void clearHistory() {
        synchronized (LOCK) {
            sLog.clear();
        }
        ActivityLog.clear();
        publish();
    }

    static void addUiListener(UiListener l) {
        if (l != null && !sListeners.contains(l)) {
            sListeners.add(l);
        }
    }

    static void removeUiListener(UiListener l) {
        sListeners.remove(l);
    }

    /** Dipakai layanan lain dalam aplikasi (Aksesibilitas, pengendali) untuk menulis ke riwayat. */
    static void logLine(String line) {
        log(line);
    }

    /** Memuat riwayat tersimpan ke memori bila belum ada (dipanggil saat proses baru dimulai). */
    static void loadHistory(Context c) {
        ActivityLog.init(c);
        synchronized (LOCK) {
            if (!sLog.isEmpty()) {
                return;
            }
        }
        List<String> old = ActivityLog.readTail(MAX_LOG);
        synchronized (LOCK) {
            if (sLog.isEmpty()) {
                sLog.addAll(old);
            }
        }
    }

    /** HP 1: terhubung ke HP 2 dan siap mengirim. */
    static boolean isMasterConnected() {
        BridgeService s = sInstance;
        if (s == null) {
            return false;
        }
        DeviceConnection c = s.connection;
        synchronized (LOCK) {
            return sRole == Role.MASTER && sPhase == Phase.CONNECTED && c != null && c.isOpen();
        }
    }

    /** HP 1: apakah HP 2 siap menerima kendali. Belum diketahui (-1) dianggap boleh dicoba. */
    static boolean peerAllowsRemote() {
        synchronized (LOCK) {
            if (sPeerRemoteState < 0) {
                return true;
            }
            return (sPeerRemoteState & Protocol.RS_ENABLED) != 0 && (sPeerRemoteState & Protocol.RS_ACCESSIBILITY) != 0;
        }
    }

    static boolean isRemoteActive() {
        synchronized (LOCK) {
            return sRemoteActive;
        }
    }

    static void setRemoteActive(boolean on) {
        synchronized (LOCK) {
            if (sRemoteActive == on) {
                return;
            }
            sRemoteActive = on;
        }
        BridgeService s = sInstance;
        if (s != null) {
            s.refreshNotification();
        }
        publish();
    }

    /** HP 2: minta layanan mengirim ulang status kesiapan kendali (dipanggil layanan Aksesibilitas). */
    static void refreshRemoteState() {
        BridgeService s = sInstance;
        if (s != null) {
            s.sendRemoteState();
        }
    }

    /** Saluran kirim input HP 1 -> HP 2 (aman dipanggil dari thread mana pun). */
    static RemoteSender sender() {
        return SENDER;
    }

    private static final RemoteSender SENDER = new RemoteSender() {
        private DeviceConnection conn() {
            BridgeService s = sInstance;
            return s == null ? null : s.connection;
        }

        @Override
        public boolean isReady() {
            DeviceConnection c = conn();
            return c != null && c.isOpen();
        }

        @Override
        public boolean pointerDown(float nx, float ny) {
            DeviceConnection c = conn();
            return c != null && c.sendPointerDown(nx, ny);
        }

        @Override
        public boolean pointerMove(float nx, float ny) {
            DeviceConnection c = conn();
            return c != null && c.sendPointerMove(nx, ny);
        }

        @Override
        public boolean pointerUp(float nx, float ny) {
            DeviceConnection c = conn();
            return c != null && c.sendPointerUp(nx, ny);
        }

        @Override
        public boolean scroll(float nx, float ny, float delta) {
            DeviceConnection c = conn();
            return c != null && c.sendScroll(nx, ny, delta);
        }

        @Override
        public boolean keyText(String text) {
            DeviceConnection c = conn();
            return c != null && c.sendKeyText(text);
        }

        @Override
        public boolean keySpecial(byte code) {
            DeviceConnection c = conn();
            return c != null && c.sendKeySpecial(code);
        }

        @Override
        public boolean keyEvent(int keyCode, int metaState) {
            DeviceConnection c = conn();
            return c != null && c.sendKeyEvent(keyCode, metaState);
        }
    };

    // ------------------------------------------------------------------ state statis (dibaca UI)

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US);
    private static final int MAX_LOG = 80;

    private static Role sRole = Role.NONE;
    private static Phase sPhase = Phase.IDLE;
    private static String sStatus = "Belum aktif";
    private static String sPeer = "";
    private static String sIps = "";
    private static String sCode = null;
    private static long sCodeExpiry = 0L;
    private static Uri sLastImage = null;
    private static String sLastMime = null;
    private static final ArrayList<String> sLog = new ArrayList<>();
    private static final CopyOnWriteArrayList<UiListener> sListeners = new CopyOnWriteArrayList<>();
    private static volatile BridgeService sInstance;
    private static int sPeerRemoteState = -1;
    private static boolean sRemoteActive = false;

    private static void publish() {
        for (final UiListener l : sListeners) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    l.onBridgeChanged();
                }
            });
        }
    }

    private static void log(String line) {
        String stamped = LocalTime.now().format(CLOCK) + "  " + line;
        synchronized (LOCK) {
            sLog.add(stamped);
            while (sLog.size() > MAX_LOG) {
                sLog.remove(0);
            }
        }
        ActivityLog.append(LocalDate.now().toString() + " " + stamped);
        publish();
    }

    private static Role currentRole() {
        synchronized (LOCK) {
            return sRole;
        }
    }

    private static boolean tryClaimRole(Role r) {
        synchronized (LOCK) {
            if (sRole != Role.NONE) {
                return false;
            }
            sRole = r;
            return true;
        }
    }

    // ------------------------------------------------------------------ konstanta

    private static final String CH_STATUS = "dpb_status";
    private static final String CH_IMAGE = "dpb_image";
    private static final int NOTIF_STATUS = 1;
    private static final int NOTIF_IMAGE = 2;

    private static final long CODE_TTL_MS = 3L * 60L * 1000L;
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final int HANDSHAKE_TIMEOUT_MS = 8000;
    private static final int CONNECT_TIMEOUT_MS = 5000;

    // ------------------------------------------------------------------ field instance

    private final Object iLock = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final AtomicInteger failedAttempts = new AtomicInteger(0);
    private final SecureRandom rng = new SecureRandom();

    private volatile boolean shuttingDown = false;
    private volatile DeviceConnection connection;
    private volatile ServerSocket serverSocket;
    private volatile Socket pendingSocket;
    private volatile Thread workerThread;
    private volatile CountDownLatch closedLatch;
    private volatile boolean lastCloseByPeer;
    private ScreenshotWatcher watcher;
    private NotificationManager nm;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private RemoteInputController remote;
    private RemoteControlManager remoteCtl;
    private String deviceName = "Perangkat";

    private final Handshake.SecretSource secrets = new Handshake.SecretSource() {
        @Override
        public boolean isBusy() {
            DeviceConnection c = connection;
            return c != null && c.isOpen();
        }

        @Override
        public byte[] secretFor(byte mode) {
            if (mode == Protocol.MODE_CODE) {
                synchronized (LOCK) {
                    if (sCode == null || SystemClock.elapsedRealtime() > sCodeExpiry) {
                        return null;
                    }
                    return ("code:" + sCode).getBytes(StandardCharsets.US_ASCII);
                }
            }
            return Prefs.resumeKey(BridgeService.this, Role.SECOND);
        }

        @Override
        public List<byte[]> candidates(byte mode) {
            if (mode == Protocol.MODE_RESUME) {
                return Prefs.allKeys(BridgeService.this, Role.SECOND);
            }
            byte[] s = secretFor(mode);
            return s == null ? Collections.<byte[]>emptyList() : Collections.singletonList(s);
        }
    };

    private final DeviceConnection.Listener connListener = new DeviceConnection.Listener() {
        @Override
        public void onText(DeviceConnection c, String text) {
            log(c.peerName + ": " + text);
        }

        @Override
        public void onImage(DeviceConnection c, String name, byte[] data) {
            handleImage(name, data);
        }

        // --- Remote input: hanya HP 2 (SECOND) yang menjalankan ---

        @Override
        public void onPointerDown(DeviceConnection c, float normX, float normY) {
            if (currentRole() == Role.SECOND) {
                remote.onPointerDown(normX, normY);
            }
        }

        @Override
        public void onPointerMove(DeviceConnection c, float normX, float normY) {
            if (currentRole() == Role.SECOND) {
                remote.onPointerMove(normX, normY);
            }
        }

        @Override
        public void onPointerUp(DeviceConnection c, float normX, float normY) {
            if (currentRole() == Role.SECOND) {
                remote.onPointerUp(normX, normY);
            }
        }

        @Override
        public void onScroll(DeviceConnection c, float normX, float normY, float deltaNotches) {
            if (currentRole() == Role.SECOND) {
                remote.onScroll(normX, normY, deltaNotches);
            }
        }

        @Override
        public void onKeyText(DeviceConnection c, String text) {
            if (currentRole() == Role.SECOND) {
                remote.onKeyText(text);
            }
        }

        @Override
        public void onKeySpecial(DeviceConnection c, byte code) {
            if (currentRole() == Role.SECOND) {
                remote.onKeySpecial(code);
            }
        }

        @Override
        public void onKeyEvent(DeviceConnection c, int keyCode, int metaState) {
            if (currentRole() == Role.SECOND) {
                remote.onKeyEvent(keyCode, metaState);
            }
        }

        @Override
        public void onClipboard(DeviceConnection c, String text) {
            applyPeerClipboard(text);
        }

        @Override
        public void onRemoteState(DeviceConnection c, byte state) {
            if (currentRole() != Role.MASTER) {
                return;
            }
            int v = state & 0xFF;
            int old;
            synchronized (LOCK) {
                old = sPeerRemoteState;
                sPeerRemoteState = v;
            }
            if (old != v) {
                log("Status kendali Penerima: "
                        + ((v & Protocol.RS_ENABLED) != 0 ? "diizinkan" : "BELUM diizinkan")
                        + ", Aksesibilitas " + ((v & Protocol.RS_ACCESSIBILITY) != 0 ? "aktif" : "belum aktif")
                        + ", keyboard " + ((v & Protocol.RS_KEYBOARD) != 0 ? "siap" : "belum siap"));
                publish();
            }
        }

        @Override
        public void onClosed(DeviceConnection c, String reason, boolean byPeer) {
            handleClosed(c, reason, byPeer);
        }
    };

    // ------------------------------------------------------------------ siklus hidup

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        ActivityLog.init(this);
        loadHistory(this);
        nm = getSystemService(NotificationManager.class);
        deviceName = Prefs.deviceName(this);
        createChannels();
        remote = new RemoteInputController(this, new RemoteInputController.Hooks() {
            @Override
            public void log(String line) {
                BridgeService.log(line);
            }

            @Override
            public void sendState() {
                sendRemoteState();
            }
        });
        remoteCtl = new RemoteControlManager(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        final String action = intent == null ? null : intent.getAction();
        if (action == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            log("Dihentikan oleh pengguna");
            shutdownAsync(Phase.IDLE, "Berhenti", true);
            return START_NOT_STICKY;
        }

        switch (action) {
            case ACTION_START_SECOND:
                if (!enterForeground()) {
                    return START_NOT_STICKY;
                }
                startSecond();
                break;
            case ACTION_START_MASTER:
                if (!enterForeground()) {
                    return START_NOT_STICKY;
                }
                startMaster(intent.getStringExtra(EXTRA_HOST), intent.getStringExtra(EXTRA_CODE), false);
                break;
            case ACTION_RESUME_MASTER:
                if (!enterForeground()) {
                    return START_NOT_STICKY;
                }
                startMaster(null, null, true);
                break;
            case ACTION_NEW_CODE:
                if (currentRole() == Role.SECOND && !isConnected()) {
                    regenerateCode();
                }
                break;
            case ACTION_SEND_TEXT:
                sendTextCommand(intent.getStringExtra(EXTRA_TEXT));
                break;
            case ACTION_SEND_LATEST:
                sendLatestScreenshotAsync();
                break;
            case ACTION_COPY_LAST:
                copyLastToClipboard();
                break;
            case ACTION_FORGET:
                Prefs.clearAll(this);
                log("Data pairing dihapus");
                break;
            case ACTION_SET_REMOTE_INPUT: {
                boolean on = intent.getBooleanExtra(EXTRA_ON, false);
                Prefs.setRemoteInputEnabled(this, on);
                log(on ? "Kendali dari Pengendali DIIZINKAN di HP ini" : "Kendali dari Pengendali dimatikan di HP ini");
                if (!on) {
                    remote.reset();
                }
                sendRemoteState();
                break;
            }
            case ACTION_REFRESH:
                sendRemoteState();
                remoteCtl.refresh();
                break;
            case ACTION_ENTER_REMOTE:
                remoteCtl.enterManual();
                break;
            case ACTION_TEST_CLICK:
                remote.selfTestClick();
                break;
            case ACTION_TEST_TYPE:
                remote.selfTestType();
                break;
            case ACTION_EXIT_REMOTE:
                remoteCtl.requestExit("Dari notifikasi");
                setRemoteActive(false);
                break;
            default:
                break;
        }
        if (currentRole() == Role.NONE && !stopping.get()) {
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        // Bukan permintaan pengguna (itu lewat ACTION_STOP): lawan sebaiknya menyambung ulang.
        shutdownAsync(Phase.IDLE, "Berhenti", false);
        sInstance = null;
        super.onDestroy();
    }

    private boolean isConnected() {
        DeviceConnection c = connection;
        return c != null && c.isOpen();
    }

    // ------------------------------------------------------------------ HP 2 (SECOND)

    private void startSecond() {
        if (stopping.get()) {
            log("Layanan sedang berhenti, coba lagi sebentar lagi");
            return;
        }
        if (!tryClaimRole(Role.SECOND)) {
            log("Layanan sudah aktif");
            return;
        }
        synchronized (LOCK) {
            sPeer = "";
            sIps = joinIps();
            sCode = null;
        }
        if (nm != null && !nm.areNotificationsEnabled()) {
            log("Notifikasi dimatikan: screenshot hanya tampil di dalam aplikasi");
        }
        acquireLocks();
        state(Phase.CONNECTING, "Memulai…");
        Thread t = new Thread(this::secondMain, "dpb-accept");
        t.setDaemon(true);
        workerThread = t;
        t.start();
    }

    private void secondMain() {
        ServerSocket ss;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(Protocol.PORT));
        } catch (IOException e) {
            failAndStop("Port " + Protocol.PORT + " tidak bisa dibuka: " + e.getMessage());
            return;
        }
        serverSocket = ss;
        if (shuttingDown) {
            closeQuietly(ss);
            return;
        }
        regenerateCode();
        state(Phase.LISTENING, "Menunggu Pengendali menyambung…");

        while (!shuttingDown) {
            Socket s;
            try {
                s = ss.accept();
            } catch (IOException e) {
                if (!shuttingDown) {
                    failAndStop("Listener berhenti: " + e.getMessage());
                }
                return;
            }
            handleIncoming(s);
        }
    }

    private void handleIncoming(Socket s) {
        String remote = String.valueOf(s.getRemoteSocketAddress());
        pendingSocket = s;
        try {
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            Handshake.Result r = Handshake.server(s, deviceName, secrets);
            s.setSoTimeout(0);
            pendingSocket = null;
            onSecondPaired(s, r);
        } catch (Handshake.AuthException e) {
            pendingSocket = null;
            log("Pairing ditolak dari " + remote + ": " + e.getMessage());
            if (e.reason == Protocol.FAIL_BAD_CODE && e.mode == Protocol.MODE_CODE
                    && failedAttempts.incrementAndGet() >= MAX_FAILED_ATTEMPTS) {
                log("Terlalu banyak kode salah; kode diganti");
                regenerateCode();
            }
            closeQuietly(s);
        } catch (IOException | RuntimeException e) {
            pendingSocket = null;
            log("Handshake gagal dari " + remote + ": " + e.getMessage());
            closeQuietly(s);
        }
    }

    private void onSecondPaired(Socket s, Handshake.Result r) {
        if (r.mode == Protocol.MODE_CODE) {
            if (r.resumeKey != null) {
                Prefs.saveResume(this, Role.SECOND, r.resumeKey, null, r.peerName);
            }
            // Perangkat baru = identitas baru: persetujuan kendali harus diberikan ulang secara sadar.
            if (Prefs.remoteInputEnabled(this)) {
                Prefs.setRemoteInputEnabled(this, false);
                log("Izin kendali dari Pengendali direset karena ada pairing kode baru. Nyalakan lagi bila Anda mengizinkan.");
            }
            synchronized (LOCK) {
                sCode = null;
            }
            failedAttempts.set(0);
        }
        DeviceConnection c = new DeviceConnection(s, r.in, r.out, r.peerName, connListener);
        synchronized (iLock) {
            connection = c;
        }
        synchronized (LOCK) {
            sPeer = r.peerName;
        }
        log("Terhubung: " + r.peerName + (r.mode == Protocol.MODE_RESUME ? " (sambung ulang)" : " (kode)"));
        state(Phase.CONNECTED, "Terhubung ke " + r.peerName);
        c.start();
        sendRemoteState();
        startWatcher();
        if (shuttingDown) {
            c.close("Layanan berhenti", true, Protocol.BYE_LEAVING);
        }
    }

    private void regenerateCode() {
        String code = String.format(Locale.US, "%06d", rng.nextInt(1000000));
        synchronized (LOCK) {
            sCode = code;
            sCodeExpiry = SystemClock.elapsedRealtime() + CODE_TTL_MS;
        }
        failedAttempts.set(0);
        log("Kode pairing baru dibuat (berlaku 3 menit)");
    }

    // ------------------------------------------------------------------ HP 1 (MASTER)

    private void startMaster(String host, String code, boolean resume) {
        if (stopping.get()) {
            log("Layanan sedang berhenti, coba lagi sebentar lagi");
            return;
        }
        final byte mode;
        final byte[] secret;
        final String target;
        if (resume) {
            target = Prefs.lastHost(this);
            secret = Prefs.resumeKey(this, Role.MASTER);
            mode = Protocol.MODE_RESUME;
            if (target == null || secret == null) {
                failAndStop("Belum ada pairing tersimpan. Gunakan IP dan kode.");
                return;
            }
        } else {
            if (!Protocol.isLanIpv4(host)) {
                failAndStop("IP harus alamat jaringan lokal (contoh 192.168.1.5), bukan \"" + host + "\"");
                return;
            }
            if (code == null || !code.matches("\\d{6}")) {
                failAndStop("Kode harus 6 digit");
                return;
            }
            target = host;
            mode = Protocol.MODE_CODE;
            secret = ("code:" + code).getBytes(StandardCharsets.US_ASCII);
        }
        if (!tryClaimRole(Role.MASTER)) {
            log("Layanan sudah aktif");
            return;
        }
        synchronized (LOCK) {
            sPeer = "";
            sIps = "";
            sCode = null;
        }
        acquireLocks();
        state(Phase.CONNECTING, "Menyambung ke " + target + "…");
        Thread t = new Thread(() -> masterMain(target, mode, secret), "dpb-master");
        t.setDaemon(true);
        workerThread = t;
        t.start();
    }

    private void masterMain(final String host, final byte firstMode, final byte[] firstSecret) {
        boolean first = true;
        int backoffMs = 1500;
        while (!shuttingDown) {
            final byte mode;
            final byte[] secret;
            if (first) {
                mode = firstMode;
                secret = firstSecret;
            } else {
                mode = Protocol.MODE_RESUME;
                secret = Prefs.resumeKey(this, Role.MASTER);
                if (secret == null) {
                    failAndStop("Data pairing hilang. Pairing ulang dengan kode.");
                    return;
                }
                state(Phase.RECONNECTING, "Menyambung ulang ke " + host + "…");
            }

            Socket s = new Socket();
            pendingSocket = s;
            try {
                s.connect(new InetSocketAddress(host, Protocol.PORT), CONNECT_TIMEOUT_MS);
                s.setTcpNoDelay(true);
                s.setKeepAlive(true);
                s.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
                Handshake.Result r = Handshake.client(s, deviceName, mode, secret);
                s.setSoTimeout(0);
                pendingSocket = null;
                if (shuttingDown) {
                    closeQuietly(s);
                    return;
                }
                if (r.resumeKey != null) {
                    Prefs.saveResume(this, Role.MASTER, r.resumeKey, host, r.peerName);
                }

                CountDownLatch latch = new CountDownLatch(1);
                closedLatch = latch;
                lastCloseByPeer = false;
                DeviceConnection c = new DeviceConnection(s, r.in, r.out, r.peerName, connListener);
                synchronized (iLock) {
                    connection = c;
                }
                synchronized (LOCK) {
                    sPeer = r.peerName;
                }
                log("Terhubung ke " + r.peerName + (mode == Protocol.MODE_RESUME ? " (sambung ulang)" : " (kode)"));
                state(Phase.CONNECTED, "Terhubung ke " + r.peerName);
                startWatcher();
                c.start();
                remoteCtl.onConnected();

                first = false;
                backoffMs = 1500;
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    return;
                }
                if (shuttingDown) {
                    return;
                }
                if (lastCloseByPeer) {
                    shutdownAsync(Phase.IDLE, "Penerima memutus koneksi.", false);
                    return;
                }
                if (!Prefs.autoReconnect(this)) {
                    shutdownAsync(Phase.IDLE, "Terputus (auto-reconnect dimatikan).", false);
                    return;
                }
                state(Phase.RECONNECTING, "Koneksi terputus, mencoba lagi…");
                if (!sleepInterruptibly(1500)) {
                    return;
                }
            } catch (IOException e) {
                pendingSocket = null;
                closeQuietly(s);
                if (shuttingDown) {
                    return;
                }
                final boolean rejected = e instanceof Handshake.AuthException;
                final int reason = rejected ? ((Handshake.AuthException) e).reason : 0;
                // "Sibuk" saat sambung ulang bersifat sementara: HP 2 belum sadar koneksi lama sudah mati
                // (watchdog menutupnya dalam ~25 dtk). Semua penolakan lain bersifat final.
                final boolean transientBusy = rejected && reason == Protocol.FAIL_BUSY && mode == Protocol.MODE_RESUME;
                if (rejected && !transientBusy) {
                    failAndStop("Ditolak Penerima: " + e.getMessage()
                            + (mode == Protocol.MODE_RESUME ? ". Lakukan pairing ulang dengan kode." : ""));
                    return;
                }
                if (!rejected && first && mode == Protocol.MODE_CODE) {
                    failAndStop("Gagal menyambung ke " + host + ": " + describeNetError(e));
                    return;
                }
                first = false;
                log((transientBusy ? "Penerima masih menutup koneksi lama" : "Gagal menyambung: " + describeNetError(e))
                        + ", coba lagi dalam " + (backoffMs / 1000) + " dtk");
                state(Phase.RECONNECTING, "Menunggu Penerima muncul lagi…");
                if (!sleepInterruptibly(backoffMs)) {
                    return;
                }
                backoffMs = Math.min(backoffMs * 2, 30000);
            } catch (RuntimeException e) {
                pendingSocket = null;
                closeQuietly(s);
                failAndStop("Kesalahan internal: " + e);
                return;
            }
        }
    }

    private static boolean sleepInterruptibly(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ pemantau screenshot (HP 1)

    private void startWatcher() {
        synchronized (iLock) {
            stopWatcherLocked();
            if (!ScreenshotWatcher.hasPermission(this)) {
                log("Izin foto belum diberikan: screenshot otomatis nonaktif");
                return;
            }
            ScreenshotWatcher w = new ScreenshotWatcher(this, this::sendScreenshot);
            if (w.start()) {
                watcher = w;
                log("Screenshot otomatis aktif");
            } else {
                log("Gagal mengaktifkan pemantau screenshot");
            }
        }
    }

    private void stopWatcher() {
        synchronized (iLock) {
            stopWatcherLocked();
        }
    }

    private void stopWatcherLocked() {
        ScreenshotWatcher w = watcher;
        watcher = null;
        if (w != null) {
            w.stop();
        }
    }

    private void sendScreenshot(String name, byte[] data) {
        DeviceConnection c = connection;
        if (c == null || !c.isOpen()) {
            log("Screenshot tidak terkirim: tidak terhubung");
            return;
        }
        if (c.sendImage(name, data)) {
            log("Mengirim screenshot (" + (data.length / 1024) + " KB)");
        } else {
            log("Screenshot gagal dikirim (format tidak valid atau antrean penuh)");
        }
    }

    private void sendLatestScreenshotAsync() {
        if (currentRole() != Role.MASTER || !isConnected()) {
            log("Tidak terhubung");
            return;
        }
        Thread t = new Thread(() -> {
            ScreenshotWatcher.Shot shot = ScreenshotWatcher.queryLatest(this);
            if (shot == null) {
                log("Tidak ada screenshot di galeri (atau izin foto belum diberikan)");
            } else {
                sendScreenshot(shot.name, shot.data);
            }
        }, "dpb-latest");
        t.setDaemon(true);
        t.start();
    }

    private void sendTextCommand(String text) {
        DeviceConnection c = connection;
        String t = text == null ? "" : text.trim();
        if (c == null || !c.isOpen()) {
            log("Tidak terhubung");
        } else if (t.isEmpty()) {
            log("Pesan kosong");
        } else if (c.sendText(t)) {
            log("Anda: " + t);
        } else {
            log("Pesan gagal dikirim (terlalu panjang atau koneksi tertutup)");
        }
    }

    // ------------------------------------------------------------------ penutupan koneksi

    private void handleClosed(DeviceConnection c, String reason, boolean byPeer) {
        synchronized (iLock) {
            if (connection != c) {
                return;
            }
            connection = null;
        }
        stopWatcher();
        remote.reset();
        remoteCtl.onDisconnected();
        synchronized (LOCK) {
            sPeerRemoteState = -1;
        }
        if (shuttingDown) {
            return;
        }
        log("Koneksi berakhir: " + describeNetText(reason));
        Role role = currentRole();
        if (role == Role.SECOND) {
            synchronized (LOCK) {
                sPeer = "";
            }
            regenerateCode();
            state(Phase.LISTENING, "Terputus. Menunggu Pengendali menyambung lagi…");
        } else if (role == Role.MASTER) {
            lastCloseByPeer = byPeer;
            CountDownLatch l = closedLatch;
            if (l != null) {
                l.countDown();
            }
        }
    }

    private void failAndStop(String message) {
        log(message);
        shutdownAsync(Phase.ERROR, message, false);
    }

    /**
     * Menghentikan semuanya di thread latar (tanpa I/O jaringan di thread pemanggil).
     * userInitiated = true: lawan diberi tahu agar TIDAK menyambung ulang (BYE_USER);
     * false: lawan akan mencoba menyambung ulang (BYE_LEAVING).
     */
    private void shutdownAsync(final Phase endPhase, final String endStatus, final boolean userInitiated) {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        shuttingDown = true;
        final DeviceConnection c;
        synchronized (iLock) {
            c = connection;
            connection = null;
        }
        final ServerSocket ss = serverSocket;
        serverSocket = null;
        final Socket ps = pendingSocket;
        final Thread worker = workerThread;
        final CountDownLatch latch = closedLatch;

        Thread t = new Thread(() -> {
            if (c != null) {
                c.close("Layanan dihentikan", true, userInitiated ? Protocol.BYE_USER : Protocol.BYE_LEAVING);
            }
            closeQuietly(ss);
            closeQuietly(ps);
            if (latch != null) {
                latch.countDown();
            }
            if (worker != null) {
                worker.interrupt();
            }
            stopWatcher();
            if (remote != null) {
                remote.reset();
            }
            if (remoteCtl != null) {
                remoteCtl.onDisconnected();
            }
            releaseLocks();
            synchronized (LOCK) {
                sRole = Role.NONE;
                sPeer = "";
                sCode = null;
                sPeerRemoteState = -1;
                sPhase = endPhase;
                sStatus = endStatus;
            }
            publish();
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (RuntimeException ignored) {
                // Service mungkin sudah dihancurkan sistem.
            }
            stopSelf();
        }, "dpb-shutdown");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ penjaga koneksi

    /**
     * Menahan CPU (PARTIAL_WAKE_LOCK) dan Wi-Fi (WifiLock) tetap aktif selama layanan berjalan.
     * Tanpa ini, saat layar mati CPU tidur sehingga ping tidak terkirim dan lawan menutup koneksi
     * karena timeout. Lebih boros baterai; dapat dimatikan di pengaturan aplikasi.
     */
    private void acquireLocks() {
        if (!Prefs.keepAwake(this)) {
            log("Penjaga koneksi dimatikan: koneksi bisa putus saat layar mati");
            return;
        }
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    PowerManager.WakeLock w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dpb:connection");
                    w.setReferenceCounted(false);
                    w.acquire();
                    wakeLock = w;
                }
            }
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    WifiManager.WifiLock wl = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "dpb:wifi");
                    wl.setReferenceCounted(false);
                    wl.acquire();
                    wifiLock = wl;
                }
            }
            log("Penjaga koneksi aktif (CPU dan Wi-Fi tetap menyala saat layar mati)");
        } catch (RuntimeException e) {
            log("Gagal mengaktifkan penjaga koneksi: " + e.getMessage());
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (RuntimeException ignored) {
            // Sudah dilepas.
        }
        wakeLock = null;
        wifiLock = null;
    }

    // ------------------------------------------------------------------ status kendali & diagnosis

    /** HP 2: kirim bitmask kesiapan kendali ke HP 1 (non-blocking). */
    private void sendRemoteState() {
        DeviceConnection c = connection;
        if (c != null && c.isOpen() && currentRole() == Role.SECOND && remote != null) {
            c.sendRemoteState(remote.stateBits());
        }
    }

    static String describeNetError(IOException e) {
        String base = describeNetText(String.valueOf(e.getMessage()));
        if (base.equals(String.valueOf(e.getMessage())) && e instanceof java.net.SocketTimeoutException) {
            return "waktu habis: HP tujuan tidak menjawab";
        }
        return base;
    }

    /** Menerjemahkan pesan galat soket (errno) menjadi penjelasan yang bisa ditindaklanjuti. */
    static String describeNetText(String m) {
        if (m == null) {
            return "";
        }
        String low = m.toLowerCase(Locale.US);
        String why = null;
        if (low.contains("econnrefused") || low.contains("connection refused")) {
            why = "ditolak: tidak ada aplikasi yang mendengar di HP tujuan (Penerima belum aktif/berhenti, atau IP sudah dipakai perangkat lain)";
        } else if (low.contains("etimedout") || low.contains("timed out")) {
            why = "waktu habis: HP tujuan tidak menjawab (Wi-Fi putus, beda jaringan, atau client isolation di router)";
        } else if (low.contains("enetunreach") || low.contains("network is unreachable")) {
            why = "jaringan tidak terjangkau (Wi-Fi mati atau beda subnet)";
        } else if (low.contains("ehostunreach") || low.contains("no route to host")) {
            why = "tidak ada rute ke HP tujuan (IP salah, HP tujuan mati, atau client isolation)";
        } else if (low.contains("econnreset") || low.contains("connection reset")) {
            why = "koneksi direset lawan (aplikasi di HP lawan dihentikan sistem atau berpindah jaringan)";
        } else if (low.contains("epipe") || low.contains("broken pipe")) {
            why = "koneksi putus saat mengirim";
        } else if (low.contains("unknownhost") || low.contains("unable to resolve host")) {
            why = "alamat tidak dikenali";
        }
        return why == null ? m : why + " [" + m + "]";
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (IOException ignored) {
            // Tidak ada tindakan lanjutan.
        }
    }

    // ------------------------------------------------------------------ gambar masuk (HP 2)

    private void handleImage(String name, byte[] data) {
        try {
            ImageStore.Saved saved = ImageStore.save(this, data);
            synchronized (LOCK) {
                sLastImage = saved.uri;
                sLastMime = saved.mime;
            }
            log("Gambar diterima: " + saved.name + " (" + (data.length / 1024) + " KB)");
            if (Prefs.autoCopy(this)) {
                copyLastToClipboard();
            }
        } catch (IOException | RuntimeException e) {
            log("Gambar ditolak: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ clipboard teks dua arah

    private static String sLastClip = "";

    /** Membaca clipboard HP ini (hanya berhasil saat aplikasi fokus atau keyboard NEXLANE aktif) lalu mengirimnya. */
    static void syncClipboardToPeer(Context ctx) {
        BridgeService s = sInstance;
        if (s == null || !Prefs.clipboardSync(s)) {
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData d = cm == null ? null : cm.getPrimaryClip();
            if (d == null || d.getItemCount() == 0) {
                return;
            }
            android.os.PersistableBundle extras = d.getDescription().getExtras();
            if (extras != null && extras.getBoolean("android.content.extra.IS_SENSITIVE")) {
                return;   // kata sandi dan data sensitif tidak dikirim
            }
            CharSequence text = d.getItemAt(0).getText();
            DeviceConnection c = s.connection;
            if (text == null || text.length() == 0 || c == null || !c.isOpen()) {
                return;
            }
            String t = text.toString();
            synchronized (LOCK) {
                if (t.equals(sLastClip)) {
                    return;   // sudah sama di kedua HP (juga mencegah pantulan)
                }
            }
            if (c.sendClipboard(t)) {
                synchronized (LOCK) {
                    sLastClip = t;
                }
                log("Clipboard dikirim (" + t.length() + " karakter)");
            }
        } catch (RuntimeException e) {
            log("Clipboard tidak bisa dibaca: " + e.getMessage());
        }
    }

    private void applyPeerClipboard(final String text) {
        if (!Prefs.clipboardSync(this)) {
            return;
        }
        synchronized (LOCK) {
            sLastClip = text;
        }
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = getSystemService(ClipboardManager.class);
                    cm.setPrimaryClip(ClipData.newPlainText("NEXLANE", text));
                    log("Clipboard diterima (" + text.length() + " karakter)");
                } catch (RuntimeException e) {
                    log("Gagal menulis clipboard: " + e.getMessage());
                }
            }
        });
    }

    private void copyLastToClipboard() {
        final Uri u;
        synchronized (LOCK) {
            u = sLastImage;
        }
        if (u == null) {
            log("Belum ada gambar untuk disalin");
            return;
        }
        try {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newUri(getContentResolver(), "Screenshot", u));
            log("Screenshot disalin ke clipboard");
        } catch (RuntimeException e) {
            log("Gagal menyalin ke clipboard: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ notifikasi layanan

    private void createChannels() {
        NotificationChannel status = new NotificationChannel(CH_STATUS, "Status koneksi",
                NotificationManager.IMPORTANCE_LOW);
        NotificationChannel image = new NotificationChannel(CH_IMAGE, "Screenshot masuk",
                NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(status);
        nm.createNotificationChannel(image);
    }

    private Notification buildStatusNotification() {
        Snapshot s = snapshot();
        String title = s.role == Role.SECOND ? "NEXLANE: Penerima"
                : (s.role == Role.MASTER ? "NEXLANE: Pengendali" : "NEXLANE");
        String text = s.remoteActive ? "Mengendalikan Penerima dari HP ini" : s.status;
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stopPi = PendingIntent.getService(this, 1,
                new Intent(this, BridgeService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi);
        if (s.remoteActive) {
            PendingIntent exitPi = PendingIntent.getService(this, 3,
                    new Intent(this, BridgeService.class).setAction(ACTION_EXIT_REMOTE),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat), "Kembali ke Pengendali", exitPi).build());
        }
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stat), "Putuskan", stopPi).build());
        return b.build();
    }

    private boolean enterForeground() {
        try {
            startForeground(NOTIF_STATUS, buildStatusNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            return true;
        } catch (RuntimeException e) {
            failAndStop("Android menolak menjalankan layanan latar: " + e.getMessage());
            return false;
        }
    }

    private void refreshNotification() {
        if (nm == null || stopping.get()) {
            return;
        }
        try {
            nm.notify(NOTIF_STATUS, buildStatusNotification());
        } catch (RuntimeException ignored) {
            // Notifikasi hanya informasi; kegagalan tidak boleh mengganggu koneksi.
        }
    }

    private void state(Phase p, String status) {
        synchronized (LOCK) {
            sPhase = p;
            sStatus = status;
        }
        refreshNotification();
        publish();
    }

    // ------------------------------------------------------------------ alamat IP lokal

    private static String joinIps() {
        List<String> preferred = new ArrayList<>();
        List<String> others = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                String n = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.US);
                boolean lan = n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap")
                        || n.startsWith("eth") || n.startsWith("rndis") || n.startsWith("usb");
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        String line = a.getHostAddress() + "   (" + ni.getName() + ")";
                        if (lan) {
                            preferred.add(line);
                        } else {
                            others.add(line);
                        }
                    }
                }
            }
        } catch (SocketException ignored) {
            // Lanjut dengan daftar yang sudah terkumpul.
        }
        List<String> use = preferred.isEmpty() ? others : preferred;
        Collections.sort(use);
        StringBuilder sb = new StringBuilder();
        for (String s : use) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(s);
        }
        return sb.toString();
    }
}
