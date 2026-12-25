package com.dualphone.bridge;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Memeriksa rilis terbaru di GitHub. Perbandingan memakai nomor build (versionCode) pada tag
 * "v&lt;versi&gt;-b&lt;build&gt;", karena penomoran versionName aplikasi ini berputar (9.0.0 lalu 1.1.0).
 * Tidak mengunduh atau memasang otomatis: hanya membuka halaman rilis.
 */
final class UpdateChecker {
    private UpdateChecker() { }

    private static final String LATEST = "https://api.github.com/repos/komunitasmobloindonesia-hash/DLB/releases/latest";

    interface Callback {
        /** url null bila tidak ada pembaruan atau gagal. Dipanggil di thread utama. */
        void onResult(String message, String url);
    }

    static void check(final long currentBuild, final Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String msg;
            String url = null;
            HttpURLConnection h = null;
            try {
                h = (HttpURLConnection) new URL(LATEST).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                h.setRequestProperty("Accept", "application/vnd.github+json");
                h.setRequestProperty("User-Agent", "NEXLANE");
                int code = h.getResponseCode();
                if (code != 200) {
                    msg = code == 404 ? "Belum ada rilis di GitHub" : "GitHub menolak permintaan (HTTP " + code + ")";
                } else {
                    try (InputStream in = h.getInputStream()) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = in.read(buf)) != -1 && bos.size() < 512 * 1024) {
                            bos.write(buf, 0, n);
                        }
                        JSONObject o = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                        String tag = o.optString("tag_name", "");
                        int i = tag.lastIndexOf("-b");
                        long build = i < 0 ? -1 : Long.parseLong(tag.substring(i + 2));
                        if (build > currentBuild) {
                            msg = "Tersedia " + tag + " (build " + build + ")";
                            url = o.optString("html_url", null);
                        } else {
                            msg = "Sudah versi terbaru (rilis terakhir: " + tag + ")";
                        }
                    }
                }
            } catch (Exception e) {
                msg = "Gagal memeriksa: " + e.getMessage();
            } finally {
                if (h != null) {
                    h.disconnect();
                }
            }
            final String m = msg;
            final String u = url;
            main.post(() -> cb.onResult(m, u));
        }, "nxl-update").start();
    }
}
