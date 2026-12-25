package com.dualphone.bridge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Handshake dua arah berbasis rahasia bersama (kode 6 digit, atau kunci resume).
 *
 *  Klien (HP 1)                         Server (HP 2)
 *  HELLO(ver, mode, nonceC, nama)  -->
 *                                  <--  CHALLENGE(nonceS, nama)   atau AUTH_FAIL
 *  AUTH(HMAC(secret,'C',nonceS,nonceC,mode)) -->
 *                                  <--  AUTH_OK(HMAC(secret,'S',nonceC,nonceS,mode)[+kunci resume])
 *                                       atau AUTH_FAIL
 *
 * Kode tidak pernah dikirim mentah. Kedua sisi saling membuktikan pengetahuan rahasia.
 */
final class Handshake {
    private Handshake() { }

    /** Sumber rahasia di sisi server. */
    interface SecretSource {
        /** True bila sudah ada koneksi aktif sehingga koneksi baru harus ditolak. */
        boolean isBusy();

        /** Rahasia untuk mode tertentu, atau null bila tidak tersedia/kedaluwarsa. */
        byte[] secretFor(byte mode);

        /** Semua kandidat rahasia (Penerima bisa menyimpan beberapa Pengendali). */
        default java.util.List<byte[]> candidates(byte mode) {
            byte[] s = secretFor(mode);
            return s == null ? java.util.Collections.<byte[]>emptyList() : java.util.Collections.singletonList(s);
        }
    }

    static final class Result {
        final DataInputStream in;
        final DataOutputStream out;
        final String peerName;
        final byte mode;
        /** Kunci resume baru (server: dibuat; klien: diterima). Null bila tidak ada. */
        final byte[] resumeKey;

        Result(DataInputStream in, DataOutputStream out, String peerName, byte mode, byte[] resumeKey) {
            this.in = in;
            this.out = out;
            this.peerName = peerName;
            this.mode = mode;
            this.resumeKey = resumeKey;
        }
    }

    static final class AuthException extends IOException {
        private static final long serialVersionUID = 1L;
        final int reason;
        final byte mode;

        AuthException(int reason, byte mode) {
            super(Protocol.failText(reason));
            this.reason = reason;
            this.mode = mode;
        }
    }

    private static DataInputStream inOf(Socket s) throws IOException {
        return new DataInputStream(new BufferedInputStream(s.getInputStream(), 8192));
    }

    private static DataOutputStream outOf(Socket s) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 8192));
    }

    private static void sendFail(DataOutputStream out, int reason) {
        try {
            Protocol.writeFrame(out, Protocol.T_AUTH_FAIL, new byte[] {(byte) reason});
        } catch (IOException ignored) {
            // Peer sudah tidak ada; tidak ada yang perlu dilakukan.
        }
    }

    /** Sisi server (HP 2). */
    static Result server(Socket s, String myName, SecretSource src) throws IOException {
        DataInputStream in = inOf(s);
        DataOutputStream out = outOf(s);

        Protocol.Frame hello = Protocol.readFrame(in, Protocol.MAX_HANDSHAKE_FRAME);
        if (hello.type != Protocol.T_HELLO) {
            throw new Protocol.ProtoException("Frame pertama bukan HELLO");
        }
        DataInputStream h = new DataInputStream(new ByteArrayInputStream(hello.body));
        int version = h.readUnsignedByte();
        byte mode = h.readByte();
        byte[] clientNonce = new byte[Protocol.NONCE_LEN];
        h.readFully(clientNonce);
        String peer = Protocol.sanitizeName(h.readUTF());

        if (version != Protocol.VERSION) {
            sendFail(out, Protocol.FAIL_VERSION);
            throw new AuthException(Protocol.FAIL_VERSION, mode);
        }
        if (mode != Protocol.MODE_CODE && mode != Protocol.MODE_RESUME) {
            throw new Protocol.ProtoException("Mode autentikasi tidak dikenal: " + mode);
        }
        if (src.isBusy()) {
            sendFail(out, Protocol.FAIL_BUSY);
            throw new AuthException(Protocol.FAIL_BUSY, mode);
        }
        java.util.List<byte[]> candidates = src.candidates(mode);
        if (candidates.isEmpty()) {
            sendFail(out, Protocol.FAIL_NO_SECRET);
            throw new AuthException(Protocol.FAIL_NO_SECRET, mode);
        }

        byte[] serverNonce = Protocol.randomBytes(Protocol.NONCE_LEN);
        ByteArrayOutputStream cb = new ByteArrayOutputStream();
        DataOutputStream cd = new DataOutputStream(cb);
        cd.write(serverNonce);
        cd.writeUTF(Protocol.sanitizeName(myName));
        cd.flush();
        Protocol.writeFrame(out, Protocol.T_CHALLENGE, cb.toByteArray());

        Protocol.Frame auth = Protocol.readFrame(in, Protocol.MAX_HANDSHAKE_FRAME);
        if (auth.type != Protocol.T_AUTH || auth.body.length != Protocol.MAC_LEN) {
            throw new Protocol.ProtoException("Frame AUTH tidak valid");
        }
        byte[] secret = null;
        for (byte[] cand : candidates) {
            byte[] expected = Protocol.hmac(cand, new byte[] {'C'}, serverNonce, clientNonce, new byte[] {mode});
            if (MessageDigest.isEqual(expected, auth.body)) {
                secret = cand;
                break;
            }
        }
        if (secret == null) {
            sendFail(out, Protocol.FAIL_BAD_CODE);
            throw new AuthException(Protocol.FAIL_BAD_CODE, mode);
        }

        byte[] serverProof = Protocol.hmac(secret, new byte[] {'S'}, clientNonce, serverNonce, new byte[] {mode});
        byte[] resume = null;
        byte[] okBody = serverProof;
        if (mode == Protocol.MODE_CODE) {
            resume = Protocol.randomBytes(Protocol.KEY_LEN);
            okBody = Protocol.concat(serverProof, resume);
        }
        Protocol.writeFrame(out, Protocol.T_AUTH_OK, okBody);
        return new Result(in, out, peer, mode, resume);
    }

    /** Sisi klien (HP 1). */
    static Result client(Socket s, String myName, byte mode, byte[] secret) throws IOException {
        DataInputStream in = inOf(s);
        DataOutputStream out = outOf(s);

        byte[] clientNonce = Protocol.randomBytes(Protocol.NONCE_LEN);
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        DataOutputStream hd = new DataOutputStream(hb);
        hd.writeByte(Protocol.VERSION);
        hd.writeByte(mode);
        hd.write(clientNonce);
        hd.writeUTF(Protocol.sanitizeName(myName));
        hd.flush();
        Protocol.writeFrame(out, Protocol.T_HELLO, hb.toByteArray());

        Protocol.Frame ch = Protocol.readFrame(in, Protocol.MAX_HANDSHAKE_FRAME);
        if (ch.type == Protocol.T_AUTH_FAIL) {
            throw failFrom(ch, mode);
        }
        if (ch.type != Protocol.T_CHALLENGE) {
            throw new Protocol.ProtoException("Frame CHALLENGE tidak valid");
        }
        DataInputStream cd = new DataInputStream(new ByteArrayInputStream(ch.body));
        byte[] serverNonce = new byte[Protocol.NONCE_LEN];
        cd.readFully(serverNonce);
        String peer = Protocol.sanitizeName(cd.readUTF());

        byte[] proof = Protocol.hmac(secret, new byte[] {'C'}, serverNonce, clientNonce, new byte[] {mode});
        Protocol.writeFrame(out, Protocol.T_AUTH, proof);

        Protocol.Frame ok = Protocol.readFrame(in, Protocol.MAX_HANDSHAKE_FRAME);
        if (ok.type == Protocol.T_AUTH_FAIL) {
            throw failFrom(ok, mode);
        }
        if (ok.type != Protocol.T_AUTH_OK
                || (ok.body.length != Protocol.MAC_LEN && ok.body.length != Protocol.MAC_LEN + Protocol.KEY_LEN)) {
            throw new Protocol.ProtoException("Frame AUTH_OK tidak valid");
        }
        byte[] expected = Protocol.hmac(secret, new byte[] {'S'}, clientNonce, serverNonce, new byte[] {mode});
        byte[] got = Arrays.copyOfRange(ok.body, 0, Protocol.MAC_LEN);
        if (!MessageDigest.isEqual(expected, got)) {
            throw new AuthException(Protocol.FAIL_SERVER_PROOF, mode);
        }
        byte[] resume = null;
        if (ok.body.length == Protocol.MAC_LEN + Protocol.KEY_LEN) {
            resume = Arrays.copyOfRange(ok.body, Protocol.MAC_LEN, ok.body.length);
        }
        return new Result(in, out, peer, mode, resume);
    }

    private static AuthException failFrom(Protocol.Frame f, byte mode) {
        int reason = f.body.length > 0 ? (f.body[0] & 0xFF) : 0;
        return new AuthException(reason, mode);
    }
}
