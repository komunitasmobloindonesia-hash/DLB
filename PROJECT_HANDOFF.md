# NEXLANE — PROJECT_HANDOFF

## STATUS 3.0.0 (25 Des 2026) — bagian ini menggantikan isi di bawah bila bertentangan
Basis: `main` e61aa95 (ubahan manual pengguna: strings NEXLANE, nexlane.png). Keduanya tidak diubah.

Selesai di kode (diverifikasi javac + aapt2 compile/link + 58 uji JVM; BELUM diuji di HP):
- Ikon adaptif dari nexlane.png (aset turunan di drawable-nodpi), header berlogo, nama NEXLANE, versionName 3.0.0.
- Halaman utama satu layar (sakelar pairing, peran, izin inti, berbagi), halaman Pengaturan, tema sistem/terang/gelap.
- Daftar perangkat tersimpan (maks 8), pilih, lupakan, auto-reconnect; periksa update (buka halaman rilis, tidak memasang).
- Kursor panah, seret berkelanjutan (continueStroke), jendela 1 px + pointer capture, keluar dari sisi mana pun,
  pemicu tepi transparan kiri/kanan.
- Keyboard: Enter = Cari/Kirim, Shift+Enter baris baru, Ctrl+A/C/X/V/Z/Y sebagai tombol asli, bar IME disembunyikan.
- Clipboard teks dua arah (HP Pengendali: dikirim saat aplikasi/kendali fokus; HP Penerima: lewat IME), screenshot dua arah
  senyap ke clipboard, IP hanya jaringan lokal.

BELUM dikerjakan (jangan dianggap ada):
- Ikon kursor dinamis (I-beam/tangan): butuh canRetrieveWindowContent, bertentangan dengan a11y_description; perlu izin pemilik.
- Koneksi lewat internet dan enkripsi end-to-end (perlu server relay dan PAKE/TLS).
- Pemicu dari tepi atas/bawah: jendela overlay tidak bisa menutupi status bar/navigasi.
- Kendali hanya satu arah per sesi (Pengendali -> Penerima); peran ditukar lewat halaman utama.
- Liquid glass tanpa blur nyata (kartu semi-transparan saja).

Belum terbukti di perangkat: pointer capture pada jendela 1 px di XOS, continueStroke, aksi Enter di tiap aplikasi,
listener clipboard IME, pemicu tepi. Protokol kini versi 2: KEDUA HP harus memakai APK 3.0.0.
Rilis: push hanya menghasilkan artifact. Release terbit hanya lewat Run workflow manual bila 4 Secrets ada.

---

# DualPhone Bridge — PROJECT_HANDOFF (sumber kebenaran lintas sesi)

Terakhir diperbarui: 23 Des 2026. Cabang kerja: `dev/part2` (basis: `dd06b29` = main di GitHub).
Aturan baca: bila dokumen ini berbeda dengan kode atau riwayat git, KODE DAN GIT yang benar. Perbarui berkas ini
di akhir setiap tahap kerja.

## 1. Identitas dan tujuan
- Repo: `komunitasmobloindonesia-hash/DLB` (publik). Paket/applicationId: `com.dualphone.bridge` (JANGAN diubah).
- Native Android, Java 17, compileSdk/targetSdk 35, minSdk 29, AGP 8.9.2, tanpa dependensi pihak ketiga.
- Tujuan pengguna: HP 1 (Infinix Note 40S, keyboard+mouse terpasang, untuk ngoding) mengendalikan HP 2
  (Infinix Smart 20, untuk searching) seperti dual monitor, dan screenshot HP 1 otomatis muncul di HP 2.
- Perangkat (hasil pencarian spesifikasi): Note 40S = Android 14/XOS 14, 8 GB, 1080x2436. Smart 20 (model X6840)
  = Android 16/XOS 16, 4 GB, 720x1576.
- Editor pengguna: Acode + Termux. Build APK: GitHub Actions. Aplikasi pribadi dulu, rencana dibagikan nanti.

## 2. Posisi pengerjaan (per commit)
| Commit | Isi |
|---|---|
| `dd06b29` | main GitHub: Part 1 + langkah Publish Release (basis) |
| `61be414` | WIP: draf Part 2 dibawa dari folder kerja (belum kompilasi) |
| `918717f` | fondasi rilis: workflow baru, build.gradle signing via environment, KEYSTORE_SETUP.md |
| `aa84a12` | implementasi: stabilitas koneksi + kendali mouse/keyboard (HP 1 -> HP 2) |
| (commit berikut) | uji protokol 51 butir, dokumen ini, README, trigger dev/** |

Asal draf: ada draf Part 2 setengah jadi di folder kerja bertanggal 20 Des 20:16-20:19 dari sesi lain (bukan dari
percakapan ini; tidak ada di GitHub). Dipakai sebagai dasar atas persetujuan pengguna. `debug.keystore` dari draf
SENGAJA TIDAK dibawa (aturan pengguna: tanpa keystore di repo).

## 3. Status fitur (jujur: kode / kompilasi / uji otomatis / uji perangkat)
Legenda uji perangkat: "dilaporkan pengguna" = diucapkan pengguna, tidak saya verifikasi.

| Fitur | Kode | Kompilasi* | Uji otomatis** | Uji perangkat |
|---|---|---|---|---|
| Pairing kode 6 digit, sambung ulang tanpa kode, pesan | ada | ya | ya (JVM) | dilaporkan pengguna (Part 1) |
| Screenshot HP 1 -> galeri HP 2 + notifikasi + bagikan/salin | ada | ya | sebagian (transfer gambar) | dilaporkan pengguna (Part 1) |
| Penjaga koneksi (WakeLock+WifiLock) | ada | ya | tidak ada | BELUM |
| BYE beralasan (pengguna vs layanan mati) | ada | ya | ya (16a-c) | BELUM |
| Diagnosis galat soket (ECONNREFUSED dst) di catatan | ada | ya | tidak ada | BELUM |
| Catatan aktivitas persisten + salin/hapus | ada | ya | tidak ada | BELUM |
| HP 2: Aksesibilitas (tap/drag/scroll/back/home/recents) + kursor overlay | ada | ya | tidak ada | BELUM |
| HP 2: keyboard DualPhone (IME) + Ctrl+C/V/X/A | ada | ya | tidak ada | BELUM |
| HP 2: gerbang izin (sakelar default mati, reset tiap pairing kode baru) | ada | ya | tidak ada | BELUM |
| Frame kendali (pointer/scroll/teks/tombol/status) + validasi | ada | ya | ya (14, 15, 17) | BELUM |
| HP 1: layar kendali penuh (mode relatif + cadangan absolut) | ada | ya | tidak ada | BELUM |
| HP 1: pemicu tepi layar (overlay, EKSPERIMENTAL) | ada | ya | tidak ada | BELUM |
| Signing via GitHub Secrets + versionCode dari CI + rilis manual | konfigurasi ada | n/a | YAML valid | BELUM dijalankan |
| Screenshot HP 2 -> HP 1, tombol "Kirim Screenshot Terakhir" di CLIENT | TIDAK ADA | - | - | - |
| Clipboard dua arah | TIDAK ADA | - | - | - |
| Multi-device pairing manager | TIDAK ADA | - | - | - |
| Penemuan otomatis HP 2 saat IP berubah | TIDAK ADA | - | - | - |
| Auto-update dalam aplikasi via GitHub Releases | TIDAK ADA | - | - | - |

\* Kompilasi = `javac --release 17` terhadap android.jar API 34 (16 berkas Java), bersih. BUKAN build Gradle.
  Manifest merging, aapt2 (resource linking), D8, dan APK BELUM pernah dibangun untuk cabang ini.
\** Uji otomatis = `tools/host-test` (JVM, TCP loopback): 51 butir, 51 lulus, termasuk uji watchdog 25 dtk.

## 4. Analisis stabilitas koneksi (HIPOTESIS, belum terbukti di perangkat)
Gejala dilaporkan pengguna: putus, kembali ke "Menghubungkan", error ECONNREFUSED dan Connection reset.
Catatan: teks "Dead timed out" dari prompt TIDAK ada di kode ini.

| Hipotesis | Mekanisme | Perbaikan yang sudah ada | Bukti |
|---|---|---|---|
| H1 CPU tidur saat layar mati | ping tidak terkirim -> watchdog lawan menutup koneksi -> reset | WakeLock + WifiLock | belum |
| H2 BYE salah arti | layanan dibunuh sistem mengirim BYE yang sama dengan "pengguna menghentikan", HP 1 berhenti menyambung | BYE_USER vs BYE_LEAVING | uji JVM lulus |
| H3 IP berubah (DHCP) | IP lama dipakai perangkat lain/HP 2 mati -> ECONNREFUSED | HANYA diagnosis di catatan; penemuan otomatis BELUM | belum |
| H4 penghemat baterai XOS | proses/layanan dibunuh di latar belakang | kartu status baterai + tombol pengaturan; tidak bisa dipaksa dari kode | belum |
Langkah berikut yang paling berguna: minta pengguna menyalin "Catatan aktivitas" (tombol baru di aplikasi) dari
kedua HP setelah gangguan terjadi; pesan galat kini dijelaskan di catatan.

## 5. Penandatanganan dan rilis
- Bukti: APK v1.0.2 ditandatangani `CN=Android Debug` (SHA-256 1E8E1739...F71C) yang dibuat acak oleh runner CI
  saat build (notBefore = waktu build). Kunci itu TIDAK bisa dipulihkan. Keystore draf lama (SHA-256 75:71:72...) tidak
  cocok. Maka: APK bertanda tangan baru TIDAK bisa menimpa v1.0.2; uninstall SEKALI di tiap HP.
- Keystore baru BELUM dibuat (sesuai aturan: dibuat sekali lewat Termux oleh pengguna, tidak di sandbox).
  Panduan: `KEYSTORE_SETUP.md`. Secrets: DPB_KEYSTORE_B64, DPB_KEYSTORE_PASSWORD, DPB_KEY_ALIAS, DPB_KEY_PASSWORD.
- Workflow: push (main, master, dev/**) hanya membangun artifact; tanpa Secrets APK bertanda tangan debug acak.
  Release hanya lewat Run workflow manual DAN bila Secrets ada. Tag `v<versionName>-b<run>`, aset
  `DualPhoneBridge-<versionName>-<run>.apk`. Langkah `apksigner verify --print-certs` mencetak sidik jari tiap build.
- Saran urutan agar uninstall hanya sekali: buat keystore + Secrets DULU, baru pasang APK baru pertama.
- Jangan ganti kunci setelah ditetapkan. Jangan ubah applicationId.

## 6. Risiko dan hal yang belum diverifikasi (jangan dianggap benar sebelum diuji di HP)
1. Build Gradle/GitHub Actions untuk cabang ini belum pernah dijalankan. Atribut XML (accessibility config tanpa
   eventTypes, method.xml, foregroundServiceType) belum divalidasi aapt2.
2. Android 13+: layanan Aksesibilitas aplikasi non-Play Store terkunci sampai pengguna memilih "Izinkan setelan terbatas"
   di Info aplikasi (ada petunjuk di UI HP 2).
3. Pointer capture (mode relatif) di XOS belum diuji; bila ditolak, otomatis mode absolut (posisi mouse dipetakan
   proporsional, kursor HP 1 tetap terlihat).
4. Pemicu tepi layar memakai strip overlay 5 dp; perilaku hover mouse pada jendela overlay di XOS belum diketahui.
5. Drag dijalankan di HP 2 SETELAH tombol dilepas (dispatchGesture butuh jalur utuh), bukan seret langsung.
6. Hanya Ctrl+C/V/X/A (lewat performContextMenuAction) dan tombol dasar yang diteruskan; kombinasi lain tidak bisa.
7. Memilih keyboard DualPhone mengganti keyboard layar HP 2 dengan bar kecil.
8. WakeLock membuat baterai lebih boros (dapat dimatikan di UI).
9. TIDAK ADA ENKRIPSI. Hanya autentikasi (HMAC kode 6 digit). Kode dapat ditebak offline oleh penyadap pasif di jaringan
   yang sama; kunci resume dikirim tanpa enkripsi saat pairing. Karena kendali jarak jauh berdampak besar: sakelar izin
   default mati, direset tiap pairing kode baru. Perbaikan nyata butuh PAKE/TLS (belum dikerjakan).
10. Clipboard latar belakang dibatasi Android 10+; fitur clipboard dua arah belum dirancang.

## 7. Perbedaan antara prompt/dokumen dan kondisi nyata (dicatat, bukan dianggap benar)
- Prompt "Super Ultimate v2" menyebut fitur teruji (riwayat tersimpan, daftar perangkat, Redmi Note 7). Itu tidak ada di
  kode Part 1 yang ada di GitHub saat audit. "Infinix X6840" = Smart 20 (satu perangkat).
- Hasil uji Part 1 di HP fisik diketahui hanya dari pernyataan pengguna (berhasil pairing, pesan, screenshot; tidak stabil).
- Ringkasan pekerjaan yang diberikan pengguna di tengah proses menyebut beberapa tahap sudah selesai padahal belum;
  koreksi sudah dilaporkan dan kini dikerjakan sesuai bukti git.

## 8. Arsitektur singkat (untuk melanjutkan)
- Peran: HP 1 = MASTER (menyambung keluar, sumber input), HP 2 = SECOND (server TCP :45821, tampilkan IP+kode).
- Protokol (`Protocol`, `Handshake`, `DeviceConnection`; murni Java, diuji di JVM): frame `[int32 len][byte type][body]`.
  Handshake HMAC-SHA256 dua arah (kode 3 menit, 5 salah -> kode diganti; kunci resume 32 byte). Tipe baru: pointer
  (koordinat 0..1 relatif layar pengirim), scroll, teks, tombol khusus, `T_REMOTE_STATE` (bitmask kesiapan HP 2), BYE beralasan.
- `BridgeService`: foreground service (connectedDevice), pemilik koneksi, reconnect HP 1 (backoff <= 30 dtk, sambung ulang
  tanpa kode), penjaga CPU/Wi-Fi, notifikasi, log. `ActivityLog`: berkas privat bergulir.
- HP 2: `DeviceAccessibilityService` (gesture + kursor TYPE_ACCESSIBILITY_OVERLAY), `DpbKeyboardService` (IME),
  `RemoteInputController` (gerbang izin + pemetaan 0..1 ke piksel saat itu, tahan rotasi/beda resolusi).
- HP 1: `RemoteSurface` (view penangkap mouse/keyboard), `RemoteControlActivity` (layar penuh, jalur utama yang andal),
  `RemoteControlManager` (strip tepi + overlay, eksperimental), `RemoteSender` (antarmuka kirim).
- Pemetaan tombol: klik kanan -> Back; Esc/Enter/Backspace/Delete/Tab/panah diteruskan; Back sistem di HP 1 = keluar.

## 9. Langkah berikut (urut)
1. (Pengguna) buat keystore + 4 Secrets (`KEYSTORE_SETUP.md`), dorong cabang `dev/part2`, ambil artifact APK dari Actions.
   Bila build merah: kirim potongan error; perbaiki; perbarui berkas ini.
2. (Pengguna) uninstall v1.0.2, pasang APK baru di kedua HP, jalankan checklist uji di bawah, kirim "Catatan aktivitas".
3. Perbaiki sesuai temuan uji perangkat (stabilitas dulu, lalu kendali). Jangan tandai fitur "teruji" tanpa bukti.
4. Fitur yang belum ada (urutan prioritas pengguna): screenshot HP 2 -> HP 1 + tombol kirim terakhir, clipboard dua arah,
   multi-device manager + penemuan otomatis, auto-update via Releases, enkripsi (PAKE/TLS).
5. Rilis resmi hanya setelah build, signing, dan pemeriksaan fitur selesai.

## 10. Checklist uji perangkat (Part 2)
Stabilitas: (a) pairing; (b) matikan layar HP 2 selama 5 menit lalu kirim pesan; (c) matikan Wi-Fi HP 1 10 dtk lalu nyalakan:
harus tersambung ulang tanpa kode; (d) hentikan aplikasi di HP 2 lalu mulai lagi: HP 1 harus menyambung sendiri;
(e) tekan Putuskan di HP 2: HP 1 tidak boleh menyambung ulang.
Kendali: (f) HP 2: aktifkan Aksesibilitas + keyboard + sakelar; "Uji klik" dan "Uji ketik"; (g) HP 1: "Mulai kendali" lalu
gerak, klik, seret, scroll, ketik, Enter, Backspace, Ctrl+C/V; (h) keluar lewat tepi kiri, Back, tombol Keluar;
(i) matikan sakelar di HP 2 saat kendali aktif: input harus berhenti; (j) rotasi HP 2 saat kendali.
Pemicu tepi (eksperimental): aktifkan izin overlay + kotak centang, dorong mouse ke tepi kanan.

## 11. Cara melanjutkan di sesi baru
Baca berkas ini, `git log --oneline -10`, `git status`, kompilasi cepat:
`javac --release 17 -cp android.jar -d out app/src/main/java/com/dualphone/bridge/*.java` (butuh stub R untuk ic_stat),
uji: `javac -d out Protocol/Handshake/DeviceConnection + tools/host-test/.../ProtoTest.java && java -cp out com.dualphone.bridge.ProtoTest`.
