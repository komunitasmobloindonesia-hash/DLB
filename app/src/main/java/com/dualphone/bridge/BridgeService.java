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
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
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
    static final String ACTION_TEST_KEY = "com.dualphone.bridge.action.TEST_KEY";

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

        Snapshot(Role role, Phase phase, String status, String peer, String ips, String code,
                 long codeRemainingMs, Uri lastImage, String lastMime, List<String> log) {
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
                    new ArrayList<>(sLog));
        }
    }

    static void setUiListener(UiListener l) {
        synchronized (LOCK) {
            sListener = l;
        }
    }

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
    private static UiListener sListener;

    private static void publish() {
        final UiListener l;
        synchronized (LOCK) {
            l = sListener;
        }
        if (l != null) {
            MAIN.post(l::onBridgeChanged);
        }
    }

    private static void log(String line) {
        synchronized (LOCK) {
            sLog.add(LocalTime.now().format(CLOCK) + "  " + line);
            while (sLog.size() > MAX_LOG) {
                sLog.remove(0);
            }
        }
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

        @Override
        public void onPointerDown(DeviceConnection c, float normX, float normY) {
            beginStroke(normX, normY);
        }

        @Override
        public void onPointerMove(DeviceConnection c, float normX, float normY) {
            continueStroke(normX, normY);
        }

        @Override
        public void onPointerUp(DeviceConnection c, float normX, float normY) {
            endStroke(normX, normY);
        }

        @Override
        public void onScroll(DeviceConnection c, float normX, float normY, float deltaNotches) {
            handleScroll(normX, normY, deltaNotches);
        }

        @Override
        public void onKeyText(DeviceConnection c, String text) {
            handleKeyText(text);
        }

        @Override
        public void onKeySpecial(DeviceConnection c, byte code) {
            handleKeySpecial(code);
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
        nm = getSystemService(NotificationManager.class);
        deviceName = Prefs.deviceName(this);
        createChannels();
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
            shutdownAsync(Phase.IDLE, "Berhenti");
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
        shutdownAsync(Phase.IDLE, "Berhenti");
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
        state(Phase.LISTENING, "Menunggu HP 1 menyambung…");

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
        if (shuttingDown) {
            c.close("Layanan berhenti", true);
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
            if (host == null || !host.matches("[A-Za-z0-9.\\-]{1,253}")) {
                failAndStop("IP HP 2 tidak valid");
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
                    shutdownAsync(Phase.IDLE, "HP 2 memutus koneksi.");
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
                    failAndStop("Ditolak HP 2: " + e.getMessage()
                            + (mode == Protocol.MODE_RESUME ? ". Lakukan pairing ulang dengan kode." : ""));
                    return;
                }
                if (!rejected && first && mode == Protocol.MODE_CODE) {
                    failAndStop("Gagal menyambung ke " + host + ": " + e.getMessage());
                    return;
                }
                first = false;
                log((transientBusy ? "HP 2 masih menutup koneksi lama" : "Gagal menyambung (" + e.getMessage() + ")")
                        + ", coba lagi dalam " + (backoffMs / 1000) + " dtk");
                state(Phase.RECONNECTING, "Menunggu HP 2 muncul lagi…");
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
        if (shuttingDown) {
            return;
        }
        log("Koneksi berakhir: " + reason);
        Role role = currentRole();
        if (role == Role.SECOND) {
            synchronized (LOCK) {
                sPeer = "";
            }
            regenerateCode();
            state(Phase.LISTENING, "Terputus. Menunggu HP 1 menyambung lagi…");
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
        shutdownAsync(Phase.ERROR, message);
    }

    /** Menghentikan semuanya di thread latar (tanpa I/O jaringan di thread pemanggil). */
    private void shutdownAsync(final Phase endPhase, final String endStatus) {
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
                c.close("Layanan dihentikan", true);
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
            synchronized (LOCK) {
                sRole = Role.NONE;
                sPeer = "";
                sCode = null;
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
        if (currentRole() != Role.SECOND) {
            log("Gambar diabaikan (perangkat ini bukan HP 2)");
            return;
        }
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
            notifyImage(saved);
        } catch (IOException | RuntimeException e) {
            log("Gambar ditolak: " + e.getMessage());
        }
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

    private void notifyImage(ImageStore.Saved s) {
        if (nm == null) {
            return;
        }
        Intent chooser = ImageStore.buildShareChooser(s.uri, s.mime);
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int rc = (int) (System.currentTimeMillis() & 0x7fffffffL);
        PendingIntent share = PendingIntent.getActivity(this, rc, chooser,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent copy = PendingIntent.getService(this, 2,
                new Intent(this, BridgeService.class).setAction(ACTION_COPY_LAST),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = new Notification.Builder(this, CH_IMAGE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Screenshot dari " + (snapshot().peer.isEmpty() ? "HP 1" : snapshot().peer))
                .setContentText("Ketuk untuk membagikan")
                .setAutoCancel(true)
                .setContentIntent(share)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "Bagikan", share).build())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "Salin", copy).build());
        if (s.thumb != null) {
            b.setStyle(new Notification.BigPictureStyle().bigPicture(s.thumb));
        }
        try {
            nm.notify(NOTIF_IMAGE, b.build());
        } catch (RuntimeException e) {
            log("Notifikasi gambar gagal: " + e.getMessage());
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
        String title = s.role == Role.SECOND ? "DualPhone Bridge: HP 2 (layar kedua)"
                : (s.role == Role.MASTER ? "DualPhone Bridge: HP 1 (master)" : "DualPhone Bridge");
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stopPi = PendingIntent.getService(this, 1,
                new Intent(this, BridgeService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(s.status)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "Putuskan", stopPi).build())
                .build();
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
