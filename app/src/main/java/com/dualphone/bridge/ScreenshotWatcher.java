package com.dualphone.bridge;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Memantau MediaStore untuk screenshot baru (nama/folder mengandung "screenshot" atau
 * "tangkapan"), menunggu file selesai ditulis (ukuran stabil), lalu menyerahkan byte-nya.
 * Tidak memakai MediaProjection dan tidak merekam layar: hanya membaca file screenshot
 * yang dibuat sistem atas perintah pengguna.
 */
final class ScreenshotWatcher {

    interface Sink {
        /** Dipanggil di thread latar. */
        void onScreenshot(String name, byte[] data);
    }

    static final class Shot {
        final String name;
        final byte[] data;

        Shot(String name, byte[] data) {
            this.name = name;
            this.data = data;
        }
    }

    private static final int MAX_RETRIES = 12;
    private static final long DEBOUNCE_MS = 700;
    private static final long RECHECK_MS = 500;

    private static final String NAME_FILTER =
            "(" + MediaStore.Images.Media.DISPLAY_NAME + " LIKE '%creenshot%'"
                    + " OR " + MediaStore.Images.Media.RELATIVE_PATH + " LIKE '%creenshot%'"
                    + " OR " + MediaStore.Images.Media.DISPLAY_NAME + " LIKE '%angkapan%'"
                    + " OR " + MediaStore.Images.Media.RELATIVE_PATH + " LIKE '%angkapan%')"
                    + " AND (" + MediaStore.Images.Media.RELATIVE_PATH + " IS NULL OR "
                    + MediaStore.Images.Media.RELATIVE_PATH + " NOT LIKE '%NEXLANE%'"
                    + " AND " + MediaStore.Images.Media.RELATIVE_PATH + " NOT LIKE '%DualPhoneBridge%')";

    private final Context ctx;
    private final Sink sink;
    private HandlerThread thread;
    private Handler handler;
    private ContentObserver observer;
    private long baselineId;
    private final Set<Long> sent = new HashSet<>();
    private final Map<Long, Long> lastSize = new HashMap<>();
    private int retries;
    private volatile boolean running;

    ScreenshotWatcher(Context ctx, Sink sink) {
        this.ctx = ctx.getApplicationContext();
        this.sink = sink;
    }

    static String mediaPermission() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    static boolean hasPermission(Context c) {
        return c.checkSelfPermission(mediaPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    boolean start() {
        if (running || !hasPermission(ctx)) {
            return false;
        }
        try {
            baselineId = queryMaxId();
        } catch (RuntimeException e) {
            return false;
        }
        thread = new HandlerThread("dpb-shot");
        thread.start();
        handler = new Handler(thread.getLooper());
        observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                schedule(DEBOUNCE_MS);
            }
        };
        ctx.getContentResolver().registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer);
        running = true;
        return true;
    }

    void stop() {
        running = false;
        if (observer != null) {
            ctx.getContentResolver().unregisterContentObserver(observer);
            observer = null;
        }
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
    }

    private void schedule(long delayMs) {
        Handler h = handler;
        if (h == null || !running) {
            return;
        }
        h.removeCallbacks(checkTask);
        h.postDelayed(checkTask, delayMs);
    }

    private final Runnable checkTask = new Runnable() {
        @Override
        public void run() {
            if (running) {
                check();
            }
        }
    };

    private void check() {
        boolean needRetry = false;
        ContentResolver cr = ctx.getContentResolver();
        String sel = NAME_FILTER + " AND " + MediaStore.Images.Media._ID + " > " + baselineId;
        String[] proj = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE
        };
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, null,
                MediaStore.Images.Media._ID + " ASC")) {
            if (c == null) {
                return;
            }
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                long size = c.getLong(2);
                if (sent.contains(id)) {
                    continue;
                }
                Long prev = lastSize.get(id);
                if (size > 0 && prev != null && prev == size) {
                    sent.add(id);
                    lastSize.remove(id);
                    try {
                        byte[] data = readBytes(cr, ContentUris.withAppendedId(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id));
                        sink.onScreenshot(name == null ? "Screenshot.png" : name, data);
                    } catch (IOException | RuntimeException e) {
                        // Berkas tak terbaca/terlalu besar: dilewati, tidak diulang.
                    }
                } else {
                    lastSize.put(id, size);
                    needRetry = true;
                }
            }
        } catch (RuntimeException e) {
            return;
        }
        if (sent.size() > 500) {
            sent.clear();
        }
        if (needRetry && retries < MAX_RETRIES) {
            retries++;
            schedule(RECHECK_MS);
        } else {
            retries = 0;
        }
    }

    private long queryMaxId() {
        try (Cursor c = ctx.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[] {MediaStore.Images.Media._ID}, null, null,
                MediaStore.Images.Media._ID + " DESC")) {
            if (c != null && c.moveToFirst()) {
                return c.getLong(0);
            }
        }
        return 0L;
    }

    /** Screenshot terbaru yang ada di galeri (untuk tombol uji kirim manual). Panggil dari thread latar. */
    static Shot queryLatest(Context context) {
        if (!hasPermission(context)) {
            return null;
        }
        ContentResolver cr = context.getContentResolver();
        String[] proj = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME};
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, NAME_FILTER, null,
                MediaStore.Images.Media._ID + " DESC")) {
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                byte[] data = readBytes(cr, ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id));
                return new Shot(name == null ? "Screenshot.png" : name, data);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    private static byte[] readBytes(ContentResolver cr, Uri uri) throws IOException {
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) {
                throw new IOException("Tidak bisa membuka berkas");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(256 * 1024);
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > Protocol.MAX_IMAGE_BYTES) {
                    throw new IOException("Berkas melebihi batas ukuran");
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
