package com.dualphone.bridge;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Riwayat aktivitas yang bertahan setelah aplikasi ditutup (berkas privat activity.log).
 * Semua I/O di satu thread latar; berkas dirotasi bila melebihi batas ukuran.
 */
final class ActivityLog {
    private ActivityLog() { }

    private static final String FILE_NAME = "activity.log";
    private static final long MAX_BYTES = 96L * 1024L;
    private static final int KEEP_LINES = 400;

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dpb-log-io");
        t.setDaemon(true);
        return t;
    });

    private static volatile File sFile;

    static void init(Context c) {
        if (sFile == null) {
            sFile = new File(c.getApplicationContext().getFilesDir(), FILE_NAME);
        }
    }

    static void append(final String line) {
        final File f = sFile;
        if (f == null) {
            return;
        }
        try {
            IO.execute(() -> {
                try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
                    w.write(line);
                    w.write('\n');
                } catch (IOException ignored) {
                    // Riwayat hanya bantuan diagnosis; kegagalan menulis tidak boleh mengganggu koneksi.
                }
                rotateIfNeeded(f);
            });
        } catch (RuntimeException ignored) {
            // Executor ditutup: abaikan.
        }
    }

    /** Membaca paling banyak max baris terakhir (urutan lama ke baru). */
    static List<String> readTail(final int max) {
        final File f = sFile;
        if (f == null) {
            return new ArrayList<>();
        }
        try {
            return IO.submit((Callable<List<String>>) () -> tail(f, max)).get(2, TimeUnit.SECONDS);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    static void clear() {
        final File f = sFile;
        if (f == null) {
            return;
        }
        try {
            IO.execute(() -> {
                try (FileOutputStream os = new FileOutputStream(f, false)) {
                    os.getFD();
                } catch (IOException ignored) {
                    // Tidak ada tindakan lanjutan.
                }
            });
        } catch (RuntimeException ignored) {
            // Executor ditutup: abaikan.
        }
    }

    private static List<String> tail(File f, int max) {
        ArrayList<String> out = new ArrayList<>();
        if (!f.exists()) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String ln;
            while ((ln = r.readLine()) != null) {
                out.add(ln);
                if (out.size() > max * 2) {
                    out.subList(0, out.size() - max).clear();
                }
            }
        } catch (IOException ignored) {
            // Kembalikan apa yang terbaca.
        }
        if (out.size() > max) {
            out.subList(0, out.size() - max).clear();
        }
        return out;
    }

    private static void rotateIfNeeded(File f) {
        if (f.length() <= MAX_BYTES) {
            return;
        }
        List<String> keep = tail(f, KEEP_LINES);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, false), StandardCharsets.UTF_8)) {
            for (String s : keep) {
                w.write(s);
                w.write('\n');
            }
        } catch (IOException ignored) {
            // Biarkan berkas apa adanya.
        }
    }
}
