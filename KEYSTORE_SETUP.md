# Membuat kunci penandatangan APK (sekali saja, lewat Termux)

Tujuan: setiap APK baru memakai tanda tangan yang SAMA, sehingga bisa memperbarui yang lama tanpa uninstall.
Kunci TIDAK PERNAH masuk repo. Ia hidup di HP Anda dan di GitHub Secrets.

## Konsekuensi (baca dulu)
- APK v1.0.2 lama ditandatangani kunci debug acak milik server CI (CN=Android Debug, dibuat saat build) yang
  sudah hilang. Maka APK dengan kunci baru TIDAK bisa menimpa v1.0.2: uninstall v1.0.2 SEKALI di tiap HP
  (data pairing ikut hilang, cukup pairing ulang). Setelah itu semua pembaruan bisa menimpa.
- Jangan ganti atau hilangkan kunci ini setelah dipakai. Kunci hilang = pengguna harus uninstall lagi.
- Jangan ubah `applicationId` (com.dualphone.bridge).

## 1. Buat keystore
```
pkg update -y && pkg install -y openjdk-17
mkdir -p ~/dpb-keys && cd ~/dpb-keys
keytool -genkeypair -v -storetype PKCS12 -keystore dpb-release.jks -alias dpb \
  -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=DualPhone Bridge"
```
Saat diminta password, buat yang kuat (min. 12 karakter) dan catat. Untuk PKCS12, password keystore dan
password key HARUS sama (keytool mengabaikan yang berbeda).

## 2. Cadangkan
Salin `dpb-release.jks` ke Download dan ke penyimpanan awan pribadi. Jangan dikomit ke GitHub.

## 3. Ubah ke Base64 dan salin
```
base64 -w0 dpb-release.jks > dpb-release.jks.b64
cat dpb-release.jks.b64        # tekan lama lalu salin seluruh isinya (satu baris panjang)
```
(Jika memakai aplikasi Termux:API: `termux-clipboard-set < dpb-release.jks.b64`.)
Hapus berkas `.b64` setelah dipakai: `rm dpb-release.jks.b64`.

## 4. Pasang 4 GitHub Secrets
GitHub > repo DLB > Settings > Secrets and variables > Actions > New repository secret:

| Nama | Isi |
|---|---|
| DPB_KEYSTORE_B64 | isi berkas .b64 tadi |
| DPB_KEYSTORE_PASSWORD | password keystore |
| DPB_KEY_ALIAS | dpb |
| DPB_KEY_PASSWORD | sama dengan password keystore |

## 5. Terbitkan rilis
Actions > Build APK > Run workflow (centang "publish"). Langkah "Verifikasi tanda tangan APK" di log mencetak
sidik jari sertifikat: nilainya HARUS sama di setiap rilis. Push biasa hanya membangun APK uji (tidak terbit).

## Cek sidik jari kunci Anda sendiri
```
keytool -list -v -keystore ~/dpb-keys/dpb-release.jks | grep -E "Alias|SHA256"
```
