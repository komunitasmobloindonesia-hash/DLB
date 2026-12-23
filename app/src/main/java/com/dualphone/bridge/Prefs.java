package com.dualphone.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;

/**
 * Penyimpanan lokal privat (SharedPreferences mode privat).
 * Kunci resume disimpan tanpa enkripsi tambahan; cukup untuk prototipe di perangkat sendiri.
 */
final class Prefs {
    private Prefs() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("dpb_prefs", Context.MODE_PRIVATE);
    }

    private static String pfx(BridgeService.Role role) {
        return role == BridgeService.Role.MASTER ? "m_" : "s_";
    }

    static void saveResume(Context c, BridgeService.Role role, byte[] key, String host, String peer) {
        SharedPreferences.Editor e = sp(c).edit();
        e.putString(pfx(role) + "key", Base64.encodeToString(key, Base64.NO_WRAP));
        if (host != null) {
            e.putString(pfx(role) + "host", host);
        }
        if (peer != null) {
            e.putString(pfx(role) + "peer", peer);
        }
        e.apply();
    }

    static byte[] resumeKey(Context c, BridgeService.Role role) {
        String s = sp(c).getString(pfx(role) + "key", null);
        if (s == null) {
            return null;
        }
        try {
            byte[] k = Base64.decode(s, Base64.NO_WRAP);
            return k.length == Protocol.KEY_LEN ? k : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String lastHost(Context c) {
        return sp(c).getString("m_host", null);
    }

    static String lastPeer(Context c) {
        return sp(c).getString("m_peer", null);
    }

    static boolean hasMasterPairing(Context c) {
        return resumeKey(c, BridgeService.Role.MASTER) != null && lastHost(c) != null;
    }

    static void clearAll(Context c) {
        sp(c).edit()
                .remove("m_key").remove("m_host").remove("m_peer")
                .remove("s_key").remove("s_host").remove("s_peer")
                .apply();
    }

    static boolean autoCopy(Context c) {
        return sp(c).getBoolean("auto_copy", false);
    }

    static void setAutoCopy(Context c, boolean on) {
        sp(c).edit().putBoolean("auto_copy", on).apply();
    }

    /**
     * Gerbang persetujuan kedua (selain layanan Aksesibilitas/IME harus diaktifkan manual di
     * Pengaturan Android): pengguna HP 2 juga harus menyalakan sakelar ini di dalam aplikasi
     * sebelum BridgeService mau meneruskan satu pun event pointer/tombol dari HP 1. Default mati.
     */
    static boolean remoteInputEnabled(Context c) {
        return sp(c).getBoolean("remote_input_enabled", false);
    }

    static void setRemoteInputEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("remote_input_enabled", on).apply();
    }

    /** Menahan CPU/Wi-Fi tetap aktif selama layanan berjalan agar koneksi tidak putus saat layar mati. */
    static boolean keepAwake(Context c) {
        return sp(c).getBoolean("keep_awake", true);
    }

    static void setKeepAwake(Context c, boolean on) {
        sp(c).edit().putBoolean("keep_awake", on).apply();
    }

    /** HP 1: pasang strip tipis di tepi layar; mouse menyentuhnya = pindah kendali ke HP 2 (eksperimental). */
    static boolean edgeTrigger(Context c) {
        return sp(c).getBoolean("edge_trigger", false);
    }

    static void setEdgeTrigger(Context c, boolean on) {
        sp(c).edit().putBoolean("edge_trigger", on).apply();
    }

    /** "right" (default) atau "left". */
    static String edgeSide(Context c) {
        return "left".equals(sp(c).getString("edge_side", "right")) ? "left" : "right";
    }

    static void setEdgeSide(Context c, String side) {
        sp(c).edit().putString("edge_side", "left".equals(side) ? "left" : "right").apply();
    }

    static String deviceName(Context c) {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String d = Build.MODEL == null ? "" : Build.MODEL;
        String name = d.toLowerCase().startsWith(m.toLowerCase()) ? d : (m + " " + d);
        return Protocol.sanitizeName(name);
    }
}
