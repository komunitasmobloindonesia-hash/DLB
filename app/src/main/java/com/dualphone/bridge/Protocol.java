package com.dualphone.bridge;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Protokol kabel DualPhone Bridge v1.
 *
 * Murni Java (tanpa dependensi Android) supaya bisa diuji di JVM biasa.
 *
 * Format frame (big-endian):
 *   [int32 len][byte type][body...]   dengan len = 1 + body.length
 *
 * CATATAN KEAMANAN: protokol ini hanya MENGAUTENTIKASI (HMAC-SHA256 berbasis kode),
 * data TIDAK dienkripsi. Kode 6 digit yang disadap secara pasif dapat ditebak offline.
 * Pakai hanya di jaringan tepercaya.
 */
final class Protocol {
    private Protocol() { }

    static final int PORT = 45821;
    static final int VERSION = 2;

    // Tipe frame
    static final byte T_HELLO = 1;
    static final byte T_CHALLENGE = 2;
    static final byte T_AUTH = 3;
    static final byte T_AUTH_OK = 4;
    static final byte T_AUTH_FAIL = 5;
    static final byte T_PING = 16;
    static final byte T_PONG = 17;
    static final byte T_TEXT = 32;
    static final byte T_IMAGE = 48;

    // Remote input (mouse/keyboard handoff). Dikirim HP1 (MASTER) -> HP2 (SECOND).
    // Koordinat dikirim 0f..1f relatif layar PENGIRIM saat itu; penerima memetakan ke
    // dimensi layarnya SENDIRI saat diterima, sehingga tahan beda resolusi/orientasi.
    static final byte T_POINTER_DOWN = 64;
    static final byte T_POINTER_MOVE = 65;
    static final byte T_POINTER_UP = 66;
    static final byte T_SCROLL = 68;
    static final byte T_KEY_TEXT = 80;
    static final byte T_KEY_SPECIAL = 81;

    // HP 2 -> HP 1: kesiapan kendali (bitmask RS_*), agar HP 1 tahu mengapa input tidak diterima.
    static final byte T_REMOTE_STATE = 96;

    static final byte T_KEY_EVENT = 36;   // int keyCode, int metaState
    static final byte T_CLIPBOARD = 37;   // teks UTF-8
    static final int MAX_CLIP_BYTES = 64 * 1024;

    static final byte T_BYE = 127;

    // Kode tombol khusus untuk T_KEY_SPECIAL (1 byte).
    static final byte KEY_ENTER = 1;
    static final byte KEY_BACKSPACE = 2;
    static final byte KEY_DEL_FORWARD = 3;
    static final byte KEY_ARROW_UP = 4;
    static final byte KEY_ARROW_DOWN = 5;
    static final byte KEY_ARROW_LEFT = 6;
    static final byte KEY_ARROW_RIGHT = 7;
    static final byte KEY_TAB = 8;
    static final byte KEY_ESCAPE = 9;
    static final byte KEY_BACK = 20;
    static final byte KEY_HOME = 21;
    static final byte KEY_RECENTS = 22;
    // Pintasan edit (dijalankan lewat InputConnection.performContextMenuAction di HP 2).
    static final byte KEY_COPY = 30;
    static final byte KEY_PASTE = 31;
    static final byte KEY_CUT = 32;
    static final byte KEY_SELECT_ALL = 33;

    // Alasan BYE (body 1 byte; body kosong dianggap BYE_USER).
    // BYE_USER: pengguna sengaja memutus -> lawan TIDAK menyambung ulang.
    // BYE_LEAVING: layanan berhenti karena sebab lain (dibunuh sistem, galat) -> lawan MENYAMBUNG ULANG.
    static final byte BYE_USER = 0;
    static final byte BYE_LEAVING = 1;

    // Bitmask T_REMOTE_STATE.
    static final byte RS_ENABLED = 1;        // sakelar "Izinkan kendali" di HP 2 menyala
    static final byte RS_ACCESSIBILITY = 2;  // layanan Aksesibilitas aktif
    static final byte RS_KEYBOARD = 4;       // keyboard DualPhone aktif dan ada kolom teks fokus

    // Mode autentikasi
    static final byte MODE_CODE = 0;
    static final byte MODE_RESUME = 1;

    // Alasan gagal (dikirim dalam frame AUTH_FAIL)
    static final int FAIL_BAD_CODE = 1;
    static final int FAIL_NO_SECRET = 2;
    static final int FAIL_VERSION = 3;
    static final int FAIL_BUSY = 4;
    static final int FAIL_SERVER_PROOF = 5;

    static final int NONCE_LEN = 16;
    static final int MAC_LEN = 32;
    static final int KEY_LEN = 32;

    static final int MAX_HANDSHAKE_FRAME = 1024;
    static final int MAX_TEXT_BYTES = 16 * 1024;
    static final int MAX_KEY_TEXT_BYTES = 8 * 1024;
    static final int POINTER_BODY_LEN = 8;   // float normX, float normY
    static final int SCROLL_BODY_LEN = 12;   // float normX, float normY, float deltaNotches
    static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;
    static final int MAX_FRAME = MAX_IMAGE_BYTES + 4096;
    static final long MAX_PENDING_BYTES = 28L * 1024L * 1024L;
    static final long IDLE_TIMEOUT_MS = 25000L;

    static final float MAX_SCROLL_DELTA = 50f;

    static final byte[] EMPTY = new byte[0];

    private static final SecureRandom RNG = new SecureRandom();

    /** Pelanggaran protokol (frame rusak, tipe tak dikenal, ukuran tidak sah). */
    static final class ProtoException extends IOException {
        private static final long serialVersionUID = 1L;

        ProtoException(String message) {
            super(message);
        }
    }

    static final class Frame {
        final byte type;
        final byte[] body;

        Frame(byte type, byte[] body) {
            this.type = type;
            this.body = body;
        }
    }

    static Frame readFrame(DataInputStream in, int maxLen) throws IOException {
        int len = in.readInt();
        if (len < 1 || len > maxLen) {
            throw new ProtoException("Panjang frame tidak valid: " + len);
        }
        byte type = in.readByte();
        byte[] body = new byte[len - 1];
        in.readFully(body);
        return new Frame(type, body);
    }

    static void writeFrame(DataOutputStream out, byte type, byte[] body) throws IOException {
        if (body.length + 1 > MAX_FRAME) {
            throw new ProtoException("Frame terlalu besar");
        }
        out.writeInt(body.length + 1);
        out.writeByte(type);
        out.write(body);
        out.flush();
    }

    static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    static byte[] hmac(byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] p : parts) {
                mac.update(p);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /** Mengenali format gambar dari magic bytes. Mengembalikan null bila bukan PNG/JPEG/WEBP. */
    static String sniffMime(byte[] d) {
        if (d == null) {
            return null;
        }
        if (d.length > 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') {
            return "image/png";
        }
        if (d.length > 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (d.length > 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    static String sanitizeName(String s) {
        if (s == null) {
            return "Perangkat";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 40; i++) {
            char ch = s.charAt(i);
            if (!Character.isISOControl(ch)) {
                sb.append(ch);
            }
        }
        String r = sb.toString().trim();
        return r.isEmpty() ? "Perangkat" : r;
    }

    static String sanitizeText(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 2000; i++) {
            char ch = s.charAt(i);
            if (ch == '\n' || !Character.isISOControl(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** Mengemas sepasang float (mis. normX, normY) besar-endian ke body frame. */
    static byte[] encodeFloats(float... values) {
        byte[] body = new byte[values.length * 4];
        int bits;
        for (int i = 0; i < values.length; i++) {
            bits = Float.floatToIntBits(values[i]);
            body[i * 4] = (byte) (bits >>> 24);
            body[i * 4 + 1] = (byte) (bits >>> 16);
            body[i * 4 + 2] = (byte) (bits >>> 8);
            body[i * 4 + 3] = (byte) bits;
        }
        return body;
    }

    /** Lawan dari {@link #encodeFloats}. expectedCount dipakai untuk memvalidasi panjang body. */
    static float[] decodeFloats(byte[] body, int expectedCount) throws ProtoException {
        if (body.length != expectedCount * 4) {
            throw new ProtoException("Panjang body float tidak valid: " + body.length);
        }
        float[] out = new float[expectedCount];
        for (int i = 0; i < expectedCount; i++) {
            int bits = ((body[i * 4] & 0xFF) << 24)
                    | ((body[i * 4 + 1] & 0xFF) << 16)
                    | ((body[i * 4 + 2] & 0xFF) << 8)
                    | (body[i * 4 + 3] & 0xFF);
            out[i] = Float.intBitsToFloat(bits);
        }
        return out;
    }

    /** true bila nilai berada pada rentang koordinat relatif [0, 1] yang sah. */
    /** Delta scroll (jumlah "klik" roda): terhingga dan wajar. */
    static boolean validScrollDelta(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v) && Math.abs(v) <= MAX_SCROLL_DELTA;
    }

    static boolean validUnit(float v) {
        return v >= 0f && v <= 1f && !Float.isNaN(v);
    }

    /** Hanya alamat IPv4 jaringan lokal yang boleh dituju (mencegah salah ketik mengarah ke internet). */
    static boolean isLanIpv4(String s) {
        if (s == null || !s.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return false;
        }
        String[] p = s.split("\\.");
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            o[i] = Integer.parseInt(p[i]);
            if (o[i] > 255) {
                return false;
            }
        }
        return o[0] == 10 || (o[0] == 172 && o[1] >= 16 && o[1] <= 31) || (o[0] == 192 && o[1] == 168)
                || (o[0] == 169 && o[1] == 254) || (o[0] == 100 && o[1] >= 64 && o[1] <= 127);
    }

    static String failText(int reason) {
        switch (reason) {
            case FAIL_BAD_CODE:
                return "Kode salah";
            case FAIL_NO_SECRET:
                return "Kode kedaluwarsa, atau Penerima tidak punya data pairing tersimpan";
            case FAIL_VERSION:
                return "Versi aplikasi di kedua HP tidak cocok";
            case FAIL_BUSY:
                return "Penerima sedang terhubung ke perangkat lain";
            case FAIL_SERVER_PROOF:
                return "Penerima gagal membuktikan identitasnya";
            default:
                return "Ditolak (kode " + reason + ")";
        }
    }
}
