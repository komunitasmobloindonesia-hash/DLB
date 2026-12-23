> Catatan teknis awal (Part 1). Status terkini dan cara melanjutkan: `PROJECT_HANDOFF.md`.

# DualPhone Bridge — Catatan Proyek (sumber kebenaran lintas sesi)

Berkas ini ada supaya konteks tidak hilang saat percakapan berganti. Perbarui setiap selesai satu Part.

## Tujuan (kata pengguna)
- HP 1 = Infinix Note 40S: keyboard + mouse terpasang, dipakai ngoding.
- HP 2 = Infinix Smart 20: dipakai searching (Chrome/Google).
- Seperti "dual monitor": kursor/keyboard HP 1 bisa pindah mengendalikan HP 2 tanpa keyboard di HP 2.
- Screenshot yang diambil di HP 1 otomatis muncul di HP 2, tinggal dikirim ke Google tanpa langkah lain.
- Berjalan di latar belakang, koneksi simpel (kode pairing), tidak mengutak-atik sistem Android,
  tidak memakai Wi-Fi Direct. Jangka panjang: dibagikan ke publik, tidak terikat resolusi/DPI.

## Keputusan arsitektur
- Native Android, Java 17, SDK 35, AGP 8.9.2, minSdk 29, tanpa dependensi pihak ketiga (tanpa AndroidX).
- Peran logis: HP 1 = MASTER (sumber input), HP 2 = SECOND (layar kedua).
- Peran jaringan: HP 2 membuka server TCP port 45821 dan menampilkan IP + kode (karena HP 2 yang
  menampilkan kode); HP 1 yang menyambung. Setelah handshake, protokol simetris.
- Tidak memakai MediaProjection (tidak ada mirror layar). Screenshot dideteksi dari MediaStore
  (ContentObserver) setelah pengguna sendiri mengambil screenshot.
- Wi-Fi biasa/hotspot salah satu HP (soket TCP biasa). BUKAN Wi-Fi Direct.
- Resolusi/DPI: koordinat kursor nanti dinormalisasi 0..1 lalu dipetakan ke piksel penerima (Part 2).

## Protokol v1 (lihat Protocol.java, Handshake.java)
Frame: [int32 len][byte type][body], len = 1 + panjang body.
Handshake: HELLO -> CHALLENGE -> AUTH (HMAC-SHA256) -> AUTH_OK (bukti server + kunci resume pada mode kode).
Mode kode: kode 6 digit, berlaku 3 menit, 5 kesalahan -> kode diganti. Mode resume: kunci 32 byte
tersimpan di kedua HP, dipakai sambung ulang otomatis tanpa kode.
Batas: teks 16 KB, gambar 12 MB, antrean kirim 28 MB, timeout senyap 25 dtk, handshake 8 dtk.
Gambar divalidasi magic bytes (PNG/JPEG/WEBP) dan dimensi sebelum disimpan.

## BATASAN KEAMANAN (jujur)
- Data TIDAK dienkripsi. Hanya autentikasi. Penyadap pasif di jaringan yang sama bisa menebak
  kode 6 digit secara offline dari pertukaran handshake, lalu membaca/menyuntik data.
- Kunci resume disimpan di SharedPreferences privat tanpa enkripsi tambahan.
- Server HP 2 menangani handshake satu per satu (timeout 8 dtk): perangkat lain di jaringan bisa menunda
  pairing dengan menahan koneksi. Tidak ada pembatasan per-IP. Cukup untuk jaringan pribadi.
- Pakai hanya di jaringan tepercaya (Wi-Fi rumah, hotspot sendiri). Peningkatan: TLS dengan
  kunci terikat pairing, atau PAKE (mis. SPAKE2).

## Status Part 1
Terverifikasi otomatis (31 uji loopback TCP, lulus): handshake kode/resume, kode salah/kedaluwarsa,
sibuk, versi salah, bukti server palsu, frame berbahaya, teks, gambar, BYE, putus mendadak,
batas antrean, timeout watchdog.
Terverifikasi kompilasi: seluruh Java dikompilasi terhadap android.jar API 34 tanpa error.
BELUM teruji (butuh dua HP fisik): UI, foreground service, izin runtime, deteksi screenshot di XOS,
notifikasi gambar, share/salin, sambung ulang saat Wi-Fi putus, ketahanan terhadap penghemat baterai XOS.
BELUM dibangun: build Gradle sungguhan (dilakukan GitHub Actions), pengendalian kursor/keyboard.

## Rencana Part berikutnya
- Part 2: HP 2 menerima input: kursor virtual (overlay, izin "tampil di atas aplikasi lain"),
  klik/scroll via AccessibilityService.dispatchGesture, mengetik teks (set text / keyboard kecil).
  Dikerjakan hanya setelah Part 1 terbukti jalan di dua HP.
- Part 3: HP 1 menangkap mouse/keyboard: strip overlay di tepi layar untuk deteksi kursor mencapai tepi,
  mode "remote" dengan pointer capture, kembali lewat tepi seberang. RISIKO TERBESAR: perilaku overlay
  dan pointer capture di XOS belum diketahui; wajib prototipe kecil.
- Part 4: penemuan otomatis HP 2 (tanpa mengetik IP), penguatan keamanan, penghematan baterai.
- Keterbatasan Android yang diketahui: HP 2 tidak bisa menerima kombinasi tombol sungguhan
  (Ctrl+C dsb.) lewat Accessibility; iOS tidak mengizinkan aplikasi menyuntik input ke aplikasi lain.

## Checklist uji manual dua HP (Part 1)
1. Pasang APK di kedua HP. HP 2: tombol "Jadikan HP ini HP 2" > catat IP dan kode.
2. HP 1: isi IP + kode > "Sambungkan". Harapan: kedua sisi "Terhubung".
3. HP 1: kirim pesan uji. Harapan: muncul di catatan HP 2.
4. HP 1: ambil screenshot. Harapan: dalam beberapa detik muncul notifikasi + pratinjau di HP 2.
5. HP 2: ketuk Bagikan > pilih Google/Chrome. Harapan: gambar terlampir.
6. Matikan Wi-Fi HP 1 10 detik lalu nyalakan. Harapan: status "menyambung ulang" lalu terhubung kembali tanpa kode.
7. Kode salah 5 kali. Harapan: kode di HP 2 berganti.
8. Tombol "Putuskan" di HP 1 dan di HP 2. Harapan: kedua sisi berhenti bersih, notifikasi hilang.
9. Tutup paksa aplikasi HP 2 saat terhubung. Harapan: HP 1 mencoba sambung ulang tanpa crash.

## Riwayat keputusan pengguna
- Mulai dari nol (bukan audit proyek GPT lama).
- Build lewat GitHub Actions; editor Acode + Termux.
- Kode 6 digit untuk pairing, lewat Wi-Fi; Bluetooth boleh sebagai opsi nanti.
