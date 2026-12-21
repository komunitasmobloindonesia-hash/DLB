package com.dualphone.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Satu koneksi TCP yang sudah lolos handshake.
 *
 * - Semua penulisan lewat satu thread penulis (tidak ada I/O jaringan di thread pemanggil,
 *   jadi aman dipanggil dari main thread).
 * - Satu thread pembaca, satu thread watchdog (ping tiap 5 dtk, timeout bila senyap).
 * - close() idempoten dan memanggil Listener.onClosed tepat satu kali.
 *
 * Murni Java (tanpa dependensi Android).
 */
final class DeviceConnection {

    interface Listener {
        void onText(DeviceConnection c, String text);

        void onImage(DeviceConnection c, String name, byte[] data);

        /** normX/normY dalam [0,1], relatif layar PENGIRIM saat event terjadi. */
        void onPointerDown(DeviceConnection c, float normX, float normY);

        void onPointerMove(DeviceConnection c, float normX, float normY);

        void onPointerUp(DeviceConnection c, float normX, float normY);

        /** deltaNotches positif = scroll ke bawah/konten turun, negatif = ke atas. */
        void onScroll(DeviceConnection c, float normX, float normY, float deltaNotches);

        void onKeyText(DeviceConnection c, String text);

        /** code adalah salah satu konstanta Protocol.KEY_*. */
        void onKeySpecial(DeviceConnection c, byte code);

        /** Dipanggil tepat satu kali. byPeer = true bila lawan mengirim BYE. */
        void onClosed(DeviceConnection c, String reason, boolean byPeer);
    }

    final String peerName;

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final Listener listener;

    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong pendingBytes = new AtomicLong(0);
    private final ReentrantLock writeLock = new ReentrantLock();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dpb-writer");
        t.setDaemon(true);
        return t;
    });

    private volatile long lastRxNanos = System.nanoTime();
    private volatile Thread watchdog;

    DeviceConnection(Socket socket, DataInputStream in, DataOutputStream out, String peerName, Listener listener) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.peerName = peerName;
        this.listener = listener;
    }

    boolean isOpen() {
        return !closed.get();
    }

    void start() {
        Thread reader = new Thread(this::readLoop, "dpb-reader");
        reader.setDaemon(true);
        Thread wd = new Thread(this::watchLoop, "dpb-watch");
        wd.setDaemon(true);
        watchdog = wd;
        reader.start();
        wd.start();
    }

    // ------------------------------------------------------------------ kirim

    boolean sendText(String text) {
        if (text == null) {
            return false;
        }
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        if (b.length == 0 || b.length > Protocol.MAX_TEXT_BYTES) {
            return false;
        }
        return enqueue(Protocol.T_TEXT, b);
    }

    boolean sendImage(String name, byte[] data) {
        if (name == null || data == null || data.length == 0 || data.length > Protocol.MAX_IMAGE_BYTES) {
            return false;
        }
        if (Protocol.sniffMime(data) == null) {
            return false;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 256);
            DataOutputStream d = new DataOutputStream(bos);
            d.writeUTF(Protocol.sanitizeName(name));
            d.write(data);
            d.flush();
            return enqueue(Protocol.T_IMAGE, bos.toByteArray());
        } catch (IOException e) {
            return false;
        }
    }

    // --------------------------------------------------------- kirim: remote input

    boolean sendPointerDown(float normX, float normY) {
        return sendPointer(Protocol.T_POINTER_DOWN, normX, normY);
    }

    boolean sendPointerMove(float normX, float normY) {
        return sendPointer(Protocol.T_POINTER_MOVE, normX, normY);
    }

    boolean sendPointerUp(float normX, float normY) {
        return sendPointer(Protocol.T_POINTER_UP, normX, normY);
    }

    private boolean sendPointer(byte type, float normX, float normY) {
        if (!Protocol.validUnit(normX) || !Protocol.validUnit(normY)) {
            return false;
        }
        return enqueue(type, Protocol.encodeFloats(normX, normY));
    }

    boolean sendScroll(float normX, float normY, float deltaNotches) {
        if (!Protocol.validUnit(normX) || !Protocol.validUnit(normY)
                || Float.isNaN(deltaNotches) || Float.isInfinite(deltaNotches)) {
            return false;
        }
        return enqueue(Protocol.T_SCROLL, Protocol.encodeFloats(normX, normY, deltaNotches));
    }

    boolean sendKeyText(String text) {
        if (text == null) {
            return false;
        }
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        if (b.length == 0 || b.length > Protocol.MAX_KEY_TEXT_BYTES) {
            return false;
        }
        return enqueue(Protocol.T_KEY_TEXT, b);
    }

    boolean sendKeySpecial(byte code) {
        return enqueue(Protocol.T_KEY_SPECIAL, new byte[] {code});
    }

    private boolean enqueue(final byte type, final byte[] body) {
        if (closed.get()) {
            return false;
        }
        final long size = body.length;
        if (pendingBytes.addAndGet(size) > Protocol.MAX_PENDING_BYTES) {
            pendingBytes.addAndGet(-size);
            return false;
        }
        try {
            writer.execute(() -> {
                try {
                    if (!closed.get()) {
                        writeLock.lock();
                        try {
                            Protocol.writeFrame(out, type, body);
                        } finally {
                            writeLock.unlock();
                        }
                    }
                } catch (IOException e) {
                    closeInternal("Gagal mengirim: " + e.getMessage(), false, false);
                } finally {
                    pendingBytes.addAndGet(-size);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            pendingBytes.addAndGet(-size);
            return false;
        }
    }

    // ------------------------------------------------------------------ terima

    private void readLoop() {
        String reason = "Koneksi ditutup";
        boolean byPeer = false;
        try {
            loop:
            while (!closed.get()) {
                Protocol.Frame f = Protocol.readFrame(in, Protocol.MAX_FRAME);
                lastRxNanos = System.nanoTime();
                switch (f.type) {
                    case Protocol.T_PING:
                        enqueue(Protocol.T_PONG, Protocol.EMPTY);
                        break;
                    case Protocol.T_PONG:
                        break;
                    case Protocol.T_TEXT:
                        if (f.body.length > Protocol.MAX_TEXT_BYTES) {
                            throw new Protocol.ProtoException("Teks terlalu panjang");
                        }
                        listener.onText(this, Protocol.sanitizeText(new String(f.body, StandardCharsets.UTF_8)));
                        break;
                    case Protocol.T_IMAGE: {
                        DataInputStream d = new DataInputStream(new ByteArrayInputStream(f.body));
                        String name = Protocol.sanitizeName(d.readUTF());
                        byte[] data = new byte[d.available()];
                        d.readFully(data);
                        if (data.length == 0 || data.length > Protocol.MAX_IMAGE_BYTES) {
                            throw new Protocol.ProtoException("Ukuran gambar tidak valid");
                        }
                        listener.onImage(this, name, data);
                        break;
                    }
                    case Protocol.T_POINTER_DOWN:
                    case Protocol.T_POINTER_MOVE:
                    case Protocol.T_POINTER_UP: {
                        float[] p = Protocol.decodeFloats(f.body, 2);
                        if (!Protocol.validUnit(p[0]) || !Protocol.validUnit(p[1])) {
                            throw new Protocol.ProtoException("Koordinat pointer di luar jangkauan");
                        }
                        if (f.type == Protocol.T_POINTER_DOWN) {
                            listener.onPointerDown(this, p[0], p[1]);
                        } else if (f.type == Protocol.T_POINTER_MOVE) {
                            listener.onPointerMove(this, p[0], p[1]);
                        } else {
                            listener.onPointerUp(this, p[0], p[1]);
                        }
                        break;
                    }
                    case Protocol.T_SCROLL: {
                        float[] s = Protocol.decodeFloats(f.body, 3);
                        if (!Protocol.validUnit(s[0]) || !Protocol.validUnit(s[1])) {
                            throw new Protocol.ProtoException("Koordinat scroll di luar jangkauan");
                        }
                        listener.onScroll(this, s[0], s[1], s[2]);
                        break;
                    }
                    case Protocol.T_KEY_TEXT:
                        if (f.body.length > Protocol.MAX_KEY_TEXT_BYTES) {
                            throw new Protocol.ProtoException("Teks tombol terlalu panjang");
                        }
                        listener.onKeyText(this, Protocol.sanitizeText(new String(f.body, StandardCharsets.UTF_8)));
                        break;
                    case Protocol.T_KEY_SPECIAL:
                        if (f.body.length != 1) {
                            throw new Protocol.ProtoException("Body T_KEY_SPECIAL harus 1 byte");
                        }
                        listener.onKeySpecial(this, f.body[0]);
                        break;
                    case Protocol.T_BYE:
                        reason = "Perangkat lain memutus koneksi";
                        byPeer = true;
                        break loop;
                    default:
                        throw new Protocol.ProtoException("Tipe frame tidak dikenal: " + f.type);
                }
            }
        } catch (java.io.EOFException e) {
            reason = "Perangkat lain menutup koneksi";
        } catch (IOException e) {
            reason = e.getMessage() == null ? "Kesalahan jaringan" : e.getMessage();
        } catch (OutOfMemoryError e) {
            reason = "Memori tidak cukup untuk menerima data";
        } catch (RuntimeException e) {
            reason = "Kesalahan internal: " + e;
        } finally {
            closeInternal(reason, false, byPeer);
        }
    }

    private void watchLoop() {
        while (!closed.get()) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                return;
            }
            if (closed.get()) {
                return;
            }
            long idleMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastRxNanos);
            if (idleMs > Protocol.IDLE_TIMEOUT_MS) {
                closeInternal("Tidak ada respons dari perangkat lain", false, false);
                return;
            }
            enqueue(Protocol.T_PING, Protocol.EMPTY);
        }
    }

    // ------------------------------------------------------------------ tutup

    /** Menutup koneksi; bila sendBye, mencoba mengirim BYE sebentar sebelum soket ditutup. */
    void close(String reason, boolean sendBye) {
        closeInternal(reason, sendBye, false);
    }

    private void closeInternal(final String reason, final boolean sendBye, final boolean byPeer) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Thread wd = watchdog;
        if (wd != null) {
            wd.interrupt();
        }
        Thread closer = new Thread(() -> {
            if (sendBye) {
                try {
                    if (writeLock.tryLock(300, TimeUnit.MILLISECONDS)) {
                        try {
                            Protocol.writeFrame(out, Protocol.T_BYE, Protocol.EMPTY);
                        } finally {
                            writeLock.unlock();
                        }
                    }
                } catch (IOException | InterruptedException ignored) {
                    // Gagal mengirim BYE tidak mengubah hasil penutupan.
                }
            }
            try {
                socket.close();
            } catch (IOException ignored) {
                // Tidak ada tindakan lanjutan.
            }
            writer.shutdownNow();
            listener.onClosed(DeviceConnection.this, reason, byPeer);
        }, "dpb-closer");
        closer.setDaemon(true);
        closer.start();
    }
}
