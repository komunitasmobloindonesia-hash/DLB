package com.dualphone.bridge;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class ProtoTest {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS  " + name); }
        else { fail++; System.out.println("FAIL  " + name); }
    }

    static byte[] CODE(String c) { return ("code:" + c).getBytes(StandardCharsets.US_ASCII); }

    static class Src implements Handshake.SecretSource {
        volatile boolean busy; volatile byte[] code; volatile byte[] resume;
        public boolean isBusy() { return busy; }
        public byte[] secretFor(byte mode) { return mode == Protocol.MODE_CODE ? code : resume; }
    }

    /** Jalankan server-handshake di thread lain, kembalikan future. */
    static class Pair {
        ServerSocket ss; Socket cs, sv;
        Pair() throws IOException {
            ss = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            cs = new Socket(InetAddress.getLoopbackAddress(), ss.getLocalPort());
            sv = ss.accept();
            cs.setSoTimeout(5000); sv.setSoTimeout(5000);
        }
        void close() { try { cs.close(); } catch (Exception e) {} try { sv.close(); } catch (Exception e) {} try { ss.close(); } catch (Exception e) {} }
    }

    static ExecutorService ex = Executors.newCachedThreadPool();

    static Object[] runHandshake(Src src, byte mode, byte[] clientSecret) throws Exception {
        Pair p = new Pair();
        Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2-Test", src));
        Handshake.Result cr = null; Throwable ce = null, se = null; Handshake.Result sr = null;
        try { cr = Handshake.client(p.cs, "HP1-Test", mode, clientSecret); } catch (Throwable t) { ce = t; }
        try { sr = sf.get(6, TimeUnit.SECONDS); } catch (ExecutionException t) { se = t.getCause(); }
        p.close();
        return new Object[]{cr, sr, ce, se};
    }

    public static void main(String[] a) throws Exception {
        // 1. Jalur normal dengan kode
        Src s = new Src(); s.code = CODE("123456");
        Object[] r = runHandshake(s, Protocol.MODE_CODE, CODE("123456"));
        Handshake.Result cr = (Handshake.Result) r[0], sr = (Handshake.Result) r[1];
        check("1a kode benar: kedua sisi sukses", cr != null && sr != null && r[2] == null && r[3] == null);
        check("1b nama peer saling terbaca", cr != null && cr.peerName.equals("HP2-Test") && sr != null && sr.peerName.equals("HP1-Test"));
        check("1c kunci resume 32 byte identik di kedua sisi", cr != null && sr != null && cr.resumeKey != null
                && cr.resumeKey.length == 32 && Arrays.equals(cr.resumeKey, sr.resumeKey));

        // 2. Kode salah
        r = runHandshake(s, Protocol.MODE_CODE, CODE("654321"));
        check("2a kode salah: klien AuthException BAD_CODE", r[2] instanceof Handshake.AuthException && ((Handshake.AuthException) r[2]).reason == Protocol.FAIL_BAD_CODE);
        check("2b kode salah: server AuthException BAD_CODE", r[3] instanceof Handshake.AuthException && ((Handshake.AuthException) r[3]).reason == Protocol.FAIL_BAD_CODE);

        // 3. Kode kedaluwarsa / tidak ada
        Src none = new Src();
        r = runHandshake(none, Protocol.MODE_CODE, CODE("123456"));
        check("3 kode kedaluwarsa: NO_SECRET", r[2] instanceof Handshake.AuthException && ((Handshake.AuthException) r[2]).reason == Protocol.FAIL_NO_SECRET);

        // 4. Resume
        byte[] key = cr.resumeKey;
        Src rs = new Src(); rs.resume = key;
        r = runHandshake(rs, Protocol.MODE_RESUME, key);
        check("4a resume kunci benar sukses, tanpa kunci baru", r[0] != null && r[1] != null && ((Handshake.Result) r[0]).resumeKey == null);
        byte[] wrong = key.clone(); wrong[0] ^= 1;
        r = runHandshake(rs, Protocol.MODE_RESUME, wrong);
        check("4b resume kunci salah ditolak", r[2] instanceof Handshake.AuthException && ((Handshake.AuthException) r[2]).reason == Protocol.FAIL_BAD_CODE);
        r = runHandshake(none, Protocol.MODE_RESUME, key);
        check("4c resume tanpa kunci tersimpan di server ditolak", r[2] instanceof Handshake.AuthException && ((Handshake.AuthException) r[2]).reason == Protocol.FAIL_NO_SECRET);

        // 5. Sibuk
        Src busy = new Src(); busy.code = CODE("123456"); busy.busy = true;
        r = runHandshake(busy, Protocol.MODE_CODE, CODE("123456"));
        check("5 server sibuk: klien menerima BUSY", r[2] instanceof Handshake.AuthException && ((Handshake.AuthException) r[2]).reason == Protocol.FAIL_BUSY);

        // 6. Versi tidak cocok (HELLO manual versi 9)
        {
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", s));
            ByteArrayOutputStream bo = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(bo);
            d.writeByte(9); d.writeByte(0); d.write(new byte[16]); d.writeUTF("x");
            DataOutputStream out = new DataOutputStream(p.cs.getOutputStream());
            Protocol.writeFrame(out, Protocol.T_HELLO, bo.toByteArray());
            Protocol.Frame f = Protocol.readFrame(new DataInputStream(p.cs.getInputStream()), 1024);
            boolean ok = f.type == Protocol.T_AUTH_FAIL && f.body[0] == Protocol.FAIL_VERSION;
            Throwable se = null; try { sf.get(5, TimeUnit.SECONDS); } catch (ExecutionException e) { se = e.getCause(); }
            check("6 versi protokol salah ditolak", ok && se instanceof Handshake.AuthException);
            p.close();
        }

        // 7. Server palsu mengirim bukti salah
        {
            Pair p = new Pair();
            Future<?> f = ex.submit(() -> {
                DataInputStream in = new DataInputStream(new BufferedInputStream(p.sv.getInputStream()));
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(p.sv.getOutputStream()));
                Protocol.readFrame(in, 1024);
                ByteArrayOutputStream bo = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(bo);
                d.write(new byte[16]); d.writeUTF("Palsu");
                Protocol.writeFrame(out, Protocol.T_CHALLENGE, bo.toByteArray());
                Protocol.readFrame(in, 1024);
                Protocol.writeFrame(out, Protocol.T_AUTH_OK, new byte[32]);   // bukti ngawur
                return null;
            });
            Throwable ce = null;
            try { Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE("123456")); } catch (Throwable t) { ce = t; }
            check("7 bukti server palsu ditolak klien", ce instanceof Handshake.AuthException && ((Handshake.AuthException) ce).reason == Protocol.FAIL_SERVER_PROOF);
            p.close();
        }

        // 8. Frame handshake kelewat besar & frame pertama bukan HELLO
        {
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", s));
            DataOutputStream out = new DataOutputStream(p.cs.getOutputStream());
            out.writeInt(5_000_000); out.writeByte(1); out.flush();
            Throwable se = null; try { sf.get(5, TimeUnit.SECONDS); } catch (ExecutionException e) { se = e.getCause(); }
            check("8a panjang frame 5 MB saat handshake ditolak", se instanceof Protocol.ProtoException);
            p.close();
            Pair p2 = new Pair();
            Future<Handshake.Result> sf2 = ex.submit(() -> Handshake.server(p2.sv, "HP2", s));
            Protocol.writeFrame(new DataOutputStream(p2.cs.getOutputStream()), Protocol.T_TEXT, "halo".getBytes());
            Throwable se2 = null; try { sf2.get(5, TimeUnit.SECONDS); } catch (ExecutionException e) { se2 = e.getCause(); }
            check("8b frame pertama bukan HELLO ditolak", se2 instanceof Protocol.ProtoException);
            p2.close();
            Pair p3 = new Pair();
            Future<Handshake.Result> sf3 = ex.submit(() -> Handshake.server(p3.sv, "HP2", s));
            DataOutputStream o3 = new DataOutputStream(p3.cs.getOutputStream());
            o3.writeInt(0); o3.flush();
            Throwable se3 = null; try { sf3.get(5, TimeUnit.SECONDS); } catch (ExecutionException e) { se3 = e.getCause(); }
            check("8c panjang frame 0 ditolak", se3 instanceof Protocol.ProtoException);
            p3.close();
        }

        // 9. DeviceConnection: teks, gambar, validasi, BYE
        {
            Src ss = new Src(); ss.code = CODE("111111");
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", ss));
            Handshake.Result c = Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE("111111"));
            Handshake.Result sv = sf.get(5, TimeUnit.SECONDS);
            p.cs.setSoTimeout(0); p.sv.setSoTimeout(0);

            BlockingQueue<String> texts = new LinkedBlockingQueue<>();
            BlockingQueue<byte[]> images = new LinkedBlockingQueue<>();
            BlockingQueue<String> closedA = new LinkedBlockingQueue<>(), closedB = new LinkedBlockingQueue<>();
            DeviceConnection.Listener la = new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onClosed(DeviceConnection x, String r, boolean byPeer) { closedA.add(r + "|" + byPeer); }
            };
            DeviceConnection.Listener lb = new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) { texts.add(t); }
                public void onImage(DeviceConnection x, String n, byte[] d) { images.add(d); texts.add("IMG:" + n); }
                public void onClosed(DeviceConnection x, String r, boolean byPeer) { closedB.add(r + "|" + byPeer); }
            };
            DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, la);
            DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, lb);
            A.start(); B.start();

            check("9a sendText sukses", A.sendText("Halo dari HP 1 ✓\nbaris2"));
            check("9b teks sampai utuh", "Halo dari HP 1 ✓\nbaris2".equals(texts.poll(3, TimeUnit.SECONDS)));
            check("9c teks kosong ditolak", !A.sendText(""));
            check("9d teks > 16 KB ditolak", !A.sendText(new String(new char[20000]).replace('\0', 'a')));

            byte[] png = new byte[2_000_000]; new Random(1).nextBytes(png);
            byte[] hdr = {(byte)0x89,'P','N','G',0x0D,0x0A,0x1A,0x0A}; System.arraycopy(hdr, 0, png, 0, hdr.length);
            check("9e sendImage PNG 2 MB sukses", A.sendImage("Screenshot_1.png", png));
            String n = texts.poll(5, TimeUnit.SECONDS); byte[] got = images.poll(5, TimeUnit.SECONDS);
            check("9f gambar utuh bit-per-bit, nama benar", got != null && Arrays.equals(png, got) && "IMG:Screenshot_1.png".equals(n));
            byte[] bad = new byte[1000];
            check("9g gambar tanpa magic bytes ditolak pengirim", !A.sendImage("x.png", bad));
            check("9h gambar > 12 MB ditolak pengirim", !A.sendImage("x.png", concatBig(hdr, 12 * 1024 * 1024 + 1)));

            A.close("Pengguna memutus", true);
            String cb = closedB.poll(5, TimeUnit.SECONDS), ca = closedA.poll(5, TimeUnit.SECONDS);
            check("9i BYE: sisi lawan tahu diputus oleh peer", cb != null && cb.endsWith("|true"));
            check("9j sisi pemutus mendapat onClosed tepat sekali", ca != null && closedA.poll(500, TimeUnit.MILLISECONDS) == null);
            check("9k sendText setelah close ditolak", !A.sendText("x"));
            p.close();
        }

        // 10. Soket mati mendadak => byPeer=false (agar HP 1 mencoba reconnect)
        {
            Src ss = new Src(); ss.code = CODE("222222");
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", ss));
            Handshake.Result c = Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE("222222"));
            Handshake.Result sv = sf.get(5, TimeUnit.SECONDS);
            p.cs.setSoTimeout(0); p.sv.setSoTimeout(0);
            BlockingQueue<String> closedB = new LinkedBlockingQueue<>();
            DeviceConnection.Listener lb = new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onClosed(DeviceConnection x, String r, boolean byPeer) { closedB.add(r + "|" + byPeer); }
            };
            DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, lb);
            B.start();
            p.cs.close();   // lawan mati tanpa BYE
            String cb = closedB.poll(5, TimeUnit.SECONDS);
            check("10 koneksi putus tanpa BYE => byPeer=false", cb != null && cb.endsWith("|false"));
            p.close();
        }

        // 11. Frame berbahaya setelah handshake
        {
            Src ss = new Src(); ss.code = CODE("333333");
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", ss));
            Handshake.Result c = Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE("333333"));
            Handshake.Result sv = sf.get(5, TimeUnit.SECONDS);
            p.cs.setSoTimeout(0); p.sv.setSoTimeout(0);
            BlockingQueue<String> closedB = new LinkedBlockingQueue<>();
            DeviceConnection.Listener lb = new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onClosed(DeviceConnection x, String r, boolean byPeer) { closedB.add(r + "|" + byPeer); }
            };
            DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, lb);
            B.start();
            Protocol.writeFrame(c.out, (byte) 99, new byte[]{1, 2, 3});
            String cb = closedB.poll(5, TimeUnit.SECONDS);
            check("11a tipe frame tak dikenal menutup koneksi", cb != null && cb.contains("Tipe frame"));
            p.close();

            Pair q = new Pair();
            Future<Handshake.Result> qf = ex.submit(() -> Handshake.server(q.sv, "HP2", ss));
            Handshake.Result qc = Handshake.client(q.cs, "HP1", Protocol.MODE_CODE, CODE("333333"));
            Handshake.Result qs = qf.get(5, TimeUnit.SECONDS);
            q.cs.setSoTimeout(0); q.sv.setSoTimeout(0);
            BlockingQueue<String> cl2 = new LinkedBlockingQueue<>();
            DeviceConnection B2 = new DeviceConnection(q.sv, qs.in, qs.out, qs.peerName, new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onClosed(DeviceConnection x, String r, boolean byPeer) { cl2.add(r); }
            });
            B2.start();
            DataOutputStream raw = qc.out; raw.writeInt(Protocol.MAX_FRAME + 1); raw.flush();
            String r2 = cl2.poll(5, TimeUnit.SECONDS);
            check("11b panjang frame melebihi batas menutup koneksi (tanpa alokasi besar)", r2 != null && r2.contains("Panjang frame"));
            q.close();
        }

        // 12. Batas antrean kirim (peer tidak membaca)
        {
            Src ss = new Src(); ss.code = CODE("444444");
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", ss));
            Handshake.Result c = Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE("444444"));
            sf.get(5, TimeUnit.SECONDS);
            p.cs.setSoTimeout(0);
            DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onClosed(DeviceConnection x, String r, boolean byPeer) {}
            });
            byte[] hdr = {(byte)0x89,'P','N','G',0x0D,0x0A,0x1A,0x0A};
            byte[] big = concatBig(hdr, 10 * 1024 * 1024);
            boolean r1 = A.sendImage("a.png", big), r2 = A.sendImage("b.png", big), r3 = A.sendImage("c.png", big);
            check("12 antrean kirim dibatasi (2 gambar 10 MB diterima, ke-3 ditolak)", r1 && r2 && !r3);
            A.close("selesai", false);
            p.close();
        }

        // 13. Timeout bila lawan senyap (butuh ~30 dtk)
        {
            Src ss = new Src(); ss.code = CODE("555555");
            Pair p = new Pair();
            Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", ss));
            Handshake.Result c = Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE("555555"));
            sf.get(5, TimeUnit.SECONDS);
            p.cs.setSoTimeout(0);
            BlockingQueue<String> cl = new LinkedBlockingQueue<>();
            DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onClosed(DeviceConnection x, String r, boolean byPeer) { cl.add(r + "|" + byPeer); }
            });
            long t0 = System.nanoTime();
            A.start();   // sisi server tidak punya DeviceConnection => tidak ada PONG
            String res = cl.poll(40, TimeUnit.SECONDS);
            long sec = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - t0);
            check("13 watchdog menutup koneksi senyap dalam 25-35 dtk (aktual " + sec + " dtk)", res != null && res.contains("Tidak ada respons") && sec >= 25 && sec <= 36);
            p.close();
        }

        // 14. Frame kendali: pointer, scroll, teks, tombol, status; validasi pengirim
        {
            Object[] hs = pairHs("666666");
            Pair p = (Pair) hs[0]; Handshake.Result c = (Handshake.Result) hs[1], sv = (Handshake.Result) hs[2];
            BlockingQueue<String> ev = new LinkedBlockingQueue<>();
            DeviceConnection.Listener lb = new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onPointerDown(DeviceConnection x, float a, float b) { ev.add("D " + a + " " + b); }
                public void onPointerMove(DeviceConnection x, float a, float b) { ev.add("M " + a + " " + b); }
                public void onPointerUp(DeviceConnection x, float a, float b) { ev.add("U " + a + " " + b); }
                public void onScroll(DeviceConnection x, float a, float b, float d) { ev.add("S " + a + " " + b + " " + d); }
                public void onKeyText(DeviceConnection x, String t) { ev.add("T " + t); }
                public void onKeySpecial(DeviceConnection x, byte k) { ev.add("K " + k); }
                public void onRemoteState(DeviceConnection x, byte st) { ev.add("R " + st); }
                public void onClosed(DeviceConnection x, String r, boolean byPeer) {}
            };
            DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, noopListener());
            DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, lb);
            A.start(); B.start();
            boolean sent = A.sendPointerDown(0.25f, 0.75f) && A.sendPointerMove(0.3f, 0.8f) && A.sendPointerUp(0.35f, 0.85f);
            check("14a pointer down/move/up diterima berurutan dengan nilai tepat", sent
                    && "D 0.25 0.75".equals(ev.poll(3, TimeUnit.SECONDS))
                    && "M 0.3 0.8".equals(ev.poll(3, TimeUnit.SECONDS))
                    && "U 0.35 0.85".equals(ev.poll(3, TimeUnit.SECONDS)));
            check("14b scroll diterima", A.sendScroll(0.5f, 0.5f, -2f) && "S 0.5 0.5 -2.0".equals(ev.poll(3, TimeUnit.SECONDS)));
            check("14c teks Unicode dan tombol khusus diterima",
                    A.sendKeyText("é✓") && A.sendKeySpecial(Protocol.KEY_ENTER) && A.sendKeySpecial(Protocol.KEY_COPY)
                    && "T é✓".equals(ev.poll(3, TimeUnit.SECONDS))
                    && "K 1".equals(ev.poll(3, TimeUnit.SECONDS)) && "K 30".equals(ev.poll(3, TimeUnit.SECONDS)));
            check("14d status kendali (bitmask) diterima", A.sendRemoteState((byte) 7) && "R 7".equals(ev.poll(3, TimeUnit.SECONDS)));
            check("14e pengirim menolak koordinat/delta/teks tidak valid",
                    !A.sendPointerDown(1.5f, 0.5f) && !A.sendPointerDown(Float.NaN, 0.5f) && !A.sendPointerMove(-0.1f, 0.5f)
                    && !A.sendScroll(0.5f, 0.5f, Float.NaN) && !A.sendScroll(0.5f, 0.5f, 1000f)
                    && !A.sendKeyText("") && !A.sendKeyText(new String(new char[Protocol.MAX_KEY_TEXT_BYTES + 1]).replace('\0', 'a')));
            check("14f tidak ada event berlebih dari input yang ditolak", ev.poll(400, TimeUnit.MILLISECONDS) == null);
            A.close("selesai", false); B.close("selesai", false); p.close();
        }

        // 15. Frame kendali berbahaya dari lawan => koneksi ditutup, tanpa memanggil listener
        {
            check("15a koordinat NaN ditolak", malformed(Protocol.T_POINTER_DOWN, Protocol.encodeFloats(Float.NaN, 0.5f), "Koordinat"));
            check("15b koordinat > 1 ditolak", malformed(Protocol.T_POINTER_MOVE, Protocol.encodeFloats(0.5f, 1.01f), "Koordinat"));
            check("15c panjang body pointer salah ditolak", malformed(Protocol.T_POINTER_UP, new byte[5], "Panjang body float"));
            check("15d delta scroll 1e9 ditolak", malformed(Protocol.T_SCROLL, Protocol.encodeFloats(0.5f, 0.5f, 1e9f), "Delta scroll"));
            check("15e delta scroll NaN ditolak", malformed(Protocol.T_SCROLL, Protocol.encodeFloats(0.5f, 0.5f, Float.NaN), "Delta scroll"));
            check("15f T_KEY_SPECIAL 2 byte ditolak", malformed(Protocol.T_KEY_SPECIAL, new byte[2], "T_KEY_SPECIAL"));
            check("15g T_REMOTE_STATE 2 byte ditolak", malformed(Protocol.T_REMOTE_STATE, new byte[2], "T_REMOTE_STATE"));
            check("15h T_BYE 2 byte ditolak", malformed(Protocol.T_BYE, new byte[2], "T_BYE"));
            check("15i teks tombol melebihi batas ditolak", malformed(Protocol.T_KEY_TEXT, new byte[Protocol.MAX_KEY_TEXT_BYTES + 1], "Teks tombol"));
        }

        // 16. BYE beralasan: pengguna (jangan sambung ulang) vs layanan mati (sambung ulang)
        {
            for (int k = 0; k < 3; k++) {
                Object[] hs = pairHs("77777" + k);
                Pair p = (Pair) hs[0]; Handshake.Result c = (Handshake.Result) hs[1], sv = (Handshake.Result) hs[2];
                BlockingQueue<String> closedB = new LinkedBlockingQueue<>();
                DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, noopListener());
                DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, new DeviceConnection.Listener() {
                    public void onText(DeviceConnection x, String t) {}
                    public void onImage(DeviceConnection x, String n, byte[] d) {}
                    public void onClosed(DeviceConnection x, String r, boolean byPeer) { closedB.add(r + "|" + byPeer); }
                });
                A.start(); B.start();
                if (k == 0) A.close("x", true, Protocol.BYE_USER);
                else if (k == 1) A.close("x", true, Protocol.BYE_LEAVING);
                else Protocol.writeFrame(c.out, Protocol.T_BYE, Protocol.EMPTY);   // BYE lama tanpa alasan
                String got = closedB.poll(5, TimeUnit.SECONDS);
                if (k == 0) check("16a BYE_USER => byPeer=true (HP 1 tidak menyambung ulang)", got != null && got.endsWith("|true"));
                if (k == 1) check("16b BYE_LEAVING => byPeer=false (HP 1 menyambung ulang) dengan alasan jelas", got != null && got.endsWith("|false") && got.contains("menyambung ulang"));
                if (k == 2) check("16c BYE tanpa body (kompatibel versi lama) => byPeer=true", got != null && got.endsWith("|true"));
                A.close("selesai", false); p.close();
            }
        }

        // 17. Gerakan mouse dibuang saat antrean menumpuk; DOWN/UP/tombol tidak pernah dibuang
        {
            Object[] hs = pairHs("888888");
            Pair p = (Pair) hs[0]; Handshake.Result c = (Handshake.Result) hs[1];
            DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, noopListener());
            byte[] hdr = {(byte)0x89,'P','N','G',0x0D,0x0A,0x1A,0x0A};
            A.sendImage("a.png", concatBig(hdr, 10 * 1024 * 1024));    // peer tidak membaca => antrean menumpuk
            check("17a MOVE dibuang saat antrean menumpuk", !A.sendPointerMove(0.5f, 0.5f));
            check("17b DOWN, UP, dan tombol khusus tetap diterima antrean", A.sendPointerDown(0.5f, 0.5f) && A.sendPointerUp(0.5f, 0.5f) && A.sendKeySpecial(Protocol.KEY_ENTER));
            A.close("selesai", false); p.close();
        }

        // 18. Beberapa perangkat tersimpan, IP lokal, frame tombol dan clipboard
        {
            byte[] k1 = Protocol.randomBytes(32), k2 = Protocol.randomBytes(32);
            for (int round = 0; round < 2; round++) {
                final boolean has = round == 0;
                Pair p = new Pair();
                Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "Penerima", new Handshake.SecretSource() {
                    public boolean isBusy() { return false; }
                    public byte[] secretFor(byte mode) { return k1; }
                    public java.util.List<byte[]> candidates(byte mode) {
                        return has ? java.util.Arrays.asList(k1, k2) : java.util.Arrays.asList(k1);
                    }
                }));
                Throwable ce = null;
                try { Handshake.client(p.cs, "HP-kedua-tersimpan", Protocol.MODE_RESUME, k2); } catch (Throwable x) { ce = x; }
                try { sf.get(5, TimeUnit.SECONDS); } catch (ExecutionException ignored) {}
                if (has) check("18a perangkat tersimpan kedua bisa menyambung ulang", ce == null);
                else check("18b perangkat yang sudah dilupakan ditolak", ce instanceof Handshake.AuthException);
                p.close();
            }
            check("18c IP lokal diterima", Protocol.isLanIpv4("192.168.1.5") && Protocol.isLanIpv4("10.0.0.2") && Protocol.isLanIpv4("172.20.1.1"));
            check("18d IP publik/salah ketik ditolak", !Protocol.isLanIpv4("195.168.1.2") && !Protocol.isLanIpv4("8.8.8.8")
                    && !Protocol.isLanIpv4("192.168.1.300") && !Protocol.isLanIpv4("contoh.com") && !Protocol.isLanIpv4(null));

            Object[] hs = pairHs("121212");
            Pair p = (Pair) hs[0]; Handshake.Result c = (Handshake.Result) hs[1], sv = (Handshake.Result) hs[2];
            BlockingQueue<String> ev = new LinkedBlockingQueue<>();
            DeviceConnection A = new DeviceConnection(p.cs, c.in, c.out, c.peerName, noopListener());
            DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, new DeviceConnection.Listener() {
                public void onText(DeviceConnection x, String t) {}
                public void onImage(DeviceConnection x, String n, byte[] d) {}
                public void onKeyEvent(DeviceConnection x, int k, int meta) { ev.add("K " + k + " " + meta); }
                public void onClipboard(DeviceConnection x, String t) { ev.add("C " + t); }
                public void onClosed(DeviceConnection x, String r, boolean byPeer) {}
            });
            A.start(); B.start();
            check("18e tombol+meta (Ctrl+Z) diterima utuh", A.sendKeyEvent(54, 0x3000) && "K 54 12288".equals(ev.poll(3, TimeUnit.SECONDS)));
            check("18f clipboard multi-baris Unicode diterima utuh", A.sendClipboard("if (a) {\n  b(); // é✓\n}")
                    && "C if (a) {\n  b(); // é✓\n}".equals(ev.poll(3, TimeUnit.SECONDS)));
            check("18g clipboard kosong / > 64 KB ditolak pengirim", !A.sendClipboard("") && !A.sendClipboard(new String(new char[Protocol.MAX_CLIP_BYTES + 1]).replace('\0', 'a')));
            A.close("selesai", false); B.close("selesai", false); p.close();
        }

        System.out.println("\nHASIL: " + pass + " lulus, " + fail + " gagal");
        ex.shutdownNow();
        System.exit(fail == 0 ? 0 : 1);
    }

    static DeviceConnection.Listener noopListener() {
        return new DeviceConnection.Listener() {
            public void onText(DeviceConnection x, String t) {}
            public void onImage(DeviceConnection x, String n, byte[] d) {}
            public void onClosed(DeviceConnection x, String r, boolean byPeer) {}
        };
    }

    /** Pasangan soket yang sudah lolos handshake kode. Mengembalikan {Pair, hasilKlien, hasilServer}. */
    static Object[] pairHs(String code) throws Exception {
        Src ss = new Src(); ss.code = CODE(code);
        Pair p = new Pair();
        Future<Handshake.Result> sf = ex.submit(() -> Handshake.server(p.sv, "HP2", ss));
        Handshake.Result c = Handshake.client(p.cs, "HP1", Protocol.MODE_CODE, CODE(code));
        Handshake.Result sv = sf.get(5, TimeUnit.SECONDS);
        p.cs.setSoTimeout(0); p.sv.setSoTimeout(0);
        return new Object[]{p, c, sv};
    }

    /** Mengirim satu frame cacat ke sisi terautentikasi; benar bila koneksi ditutup dengan alasan memuat expect dan listener kendali tidak dipanggil. */
    static boolean malformed(byte type, byte[] body, String expect) throws Exception {
        Object[] hs = pairHs("9" + String.format("%05d", (int) (Math.random() * 99999)));
        Pair p = (Pair) hs[0]; Handshake.Result c = (Handshake.Result) hs[1], sv = (Handshake.Result) hs[2];
        BlockingQueue<String> closedB = new LinkedBlockingQueue<>();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        DeviceConnection B = new DeviceConnection(p.sv, sv.in, sv.out, sv.peerName, new DeviceConnection.Listener() {
            public void onText(DeviceConnection x, String t) {}
            public void onImage(DeviceConnection x, String n, byte[] d) {}
            public void onPointerDown(DeviceConnection x, float a, float b) { calls.incrementAndGet(); }
            public void onPointerMove(DeviceConnection x, float a, float b) { calls.incrementAndGet(); }
            public void onPointerUp(DeviceConnection x, float a, float b) { calls.incrementAndGet(); }
            public void onScroll(DeviceConnection x, float a, float b, float d) { calls.incrementAndGet(); }
            public void onKeyText(DeviceConnection x, String t) { calls.incrementAndGet(); }
            public void onKeySpecial(DeviceConnection x, byte k) { calls.incrementAndGet(); }
            public void onRemoteState(DeviceConnection x, byte st) { calls.incrementAndGet(); }
            public void onClosed(DeviceConnection x, String r, boolean byPeer) { closedB.add(r + "|" + byPeer); }
        });
        B.start();
        Protocol.writeFrame(c.out, type, body);
        String got = closedB.poll(5, TimeUnit.SECONDS);
        p.close();
        return got != null && got.contains(expect) && calls.get() == 0;
    }

    static byte[] concatBig(byte[] hdr, int size) {
        byte[] b = new byte[size];
        System.arraycopy(hdr, 0, b, 0, hdr.length);
        return b;
    }
}
