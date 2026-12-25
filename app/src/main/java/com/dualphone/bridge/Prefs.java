package com.dualphone.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Penyimpanan lokal privat (SharedPreferences mode privat).
 * Kunci resume disimpan tanpa enkripsi tambahan; cukup untuk prototipe di perangkat sendiri.
 */
final class Prefs {
    private Prefs() { }

    private static SharedPreferences sp(Context c) {
        Context app = c.getApplicationContext();
        return (app != null ? app : c).getSharedPreferences("dpb_prefs", Context.MODE_PRIVATE);
    }

    private static String pfx(BridgeService.Role role) {
        return role == BridgeService.Role.MASTER ? "m_" : "s_";
    }

    /** Perangkat tersimpan. Pengendali menyimpan Penerima (host terisi); Penerima menyimpan Pengendali. */
    static final class Device {
        final String name;
        final String host;
        final byte[] key;

        Device(String name, String host, byte[] key) {
            this.name = name;
            this.host = host;
            this.key = key;
        }
    }

    private static final int MAX_DEVICES = 8;

    private static byte[] decode(String s) {
        try {
            byte[] k = Base64.decode(s, Base64.NO_WRAP);
            return k.length == Protocol.KEY_LEN ? k : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static synchronized List<Device> devices(Context c, BridgeService.Role role) {
        ArrayList<Device> out = new ArrayList<>();
        String json = sp(c).getString(pfx(role) + "devices", null);
        if (json == null) {   // migrasi format lama (satu perangkat)
            String k = sp(c).getString(pfx(role) + "key", null);
            byte[] key = k == null ? null : decode(k);
            if (key != null) {
                out.add(new Device(sp(c).getString(pfx(role) + "peer", "Perangkat"),
                        sp(c).getString(pfx(role) + "host", ""), key));
            }
            return out;
        }
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                byte[] key = decode(o.getString("key"));
                if (key != null) {
                    out.add(new Device(o.getString("name"), o.optString("host", ""), key));
                }
            }
        } catch (JSONException ignored) {
            // Data rusak diabaikan; pairing ulang akan menulis ulang daftar.
        }
        return out;
    }

    private static void store(Context c, BridgeService.Role role, List<Device> list) {
        JSONArray a = new JSONArray();
        for (Device d : list) {
            try {
                a.put(new JSONObject().put("name", d.name).put("host", d.host)
                        .put("key", Base64.encodeToString(d.key, Base64.NO_WRAP)));
            } catch (JSONException ignored) {
                // Nilai string tidak pernah memicu galat ini.
            }
        }
        sp(c).edit().putString(pfx(role) + "devices", a.toString())
                .remove(pfx(role) + "key").remove(pfx(role) + "host").remove(pfx(role) + "peer").apply();
    }

    static synchronized void saveResume(Context c, BridgeService.Role role, byte[] key, String host, String peer) {
        List<Device> list = devices(c, role);
        String name = peer == null ? "Perangkat" : peer;
        String h = host == null ? "" : host;
        for (int i = list.size() - 1; i >= 0; i--) {
            Device d = list.get(i);
            if (d.name.equals(name) || (!h.isEmpty() && d.host.equals(h))) {
                list.remove(i);
            }
        }
        list.add(0, new Device(name, h, key));
        while (list.size() > MAX_DEVICES) {
            list.remove(list.size() - 1);
        }
        store(c, role, list);
        if (role == BridgeService.Role.MASTER) {
            select(c, name);
        }
    }

    static synchronized Device selected(Context c) {
        List<Device> list = devices(c, BridgeService.Role.MASTER);
        String sel = sp(c).getString("m_selected", null);
        for (Device d : list) {
            if (d.name.equals(sel)) {
                return d;
            }
        }
        return list.isEmpty() ? null : list.get(0);
    }

    static void select(Context c, String name) {
        sp(c).edit().putString("m_selected", name).apply();
    }

    static synchronized void forget(Context c, BridgeService.Role role, String name) {
        List<Device> list = devices(c, role);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).name.equals(name)) {
                list.remove(i);
            }
        }
        store(c, role, list);
    }

    static byte[] resumeKey(Context c, BridgeService.Role role) {
        if (role == BridgeService.Role.MASTER) {
            Device d = selected(c);
            return d == null ? null : d.key;
        }
        List<Device> list = devices(c, role);
        return list.isEmpty() ? null : list.get(0).key;
    }

    static List<byte[]> allKeys(Context c, BridgeService.Role role) {
        ArrayList<byte[]> keys = new ArrayList<>();
        for (Device d : devices(c, role)) {
            keys.add(d.key);
        }
        return keys;
    }

    static String lastHost(Context c) {
        Device d = selected(c);
        return d == null || d.host.isEmpty() ? null : d.host;
    }

    static String lastPeer(Context c) {
        Device d = selected(c);
        return d == null ? null : d.name;
    }

    static boolean hasMasterPairing(Context c) {
        return lastHost(c) != null;
    }

    static synchronized void clearAll(Context c) {
        SharedPreferences.Editor e = sp(c).edit();
        for (String p : new String[] {"m_", "s_"}) {
            e.remove(p + "devices").remove(p + "key").remove(p + "host").remove(p + "peer");
        }
        e.remove("m_selected").apply();
    }

    static boolean autoCopy(Context c) {
        return sp(c).getBoolean("auto_copy", true);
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
        return sp(c).getString("edge_side", "both");
    }

    static void setEdgeSide(Context c, String side) {
        sp(c).edit().putString("edge_side", side).apply();
    }

    static boolean clipboardSync(Context c) {
        return sp(c).getBoolean("clipboard_sync", true);
    }

    static void setClipboardSync(Context c, boolean on) {
        sp(c).edit().putBoolean("clipboard_sync", on).apply();
    }

    /** "system", "light", atau "dark". */
    static String theme(Context c) {
        return sp(c).getString("theme", "system");
    }

    static void setTheme(Context c, String t) {
        sp(c).edit().putString("theme", t).apply();
    }

    static boolean autoReconnect(Context c) {
        return sp(c).getBoolean("auto_reconnect", true);
    }

    static void setAutoReconnect(Context c, boolean on) {
        sp(c).edit().putBoolean("auto_reconnect", on).apply();
    }

    /** Peran pilihan pengguna di halaman utama: true = Pengendali, false = Penerima. */
    static boolean preferController(Context c) {
        return sp(c).getBoolean("prefer_controller", true);
    }

    static void setPreferController(Context c, boolean on) {
        sp(c).edit().putBoolean("prefer_controller", on).apply();
    }

    static String deviceName(Context c) {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String d = Build.MODEL == null ? "" : Build.MODEL;
        String name = d.toLowerCase().startsWith(m.toLowerCase()) ? d : (m + " " + d);
        return Protocol.sanitizeName(name);
    }
}
