# DualPhone Bridge — Part 1: cara membangun APK dari HP (Acode + Termux + GitHub Actions)

APK Android native TIDAK bisa dibangun di dalam Acode. Acode dipakai untuk membuka/mengedit
file; pembangunan APK dilakukan gratis oleh GitHub Actions (cloud), lalu APK diunduh ke HP.

## 1. Ekstrak proyek (Termux)
```
termux-setup-storage
cd ~/storage/downloads
pkg install -y unzip git
unzip DualPhoneBridge-part1.zip
cd DualPhoneBridge
```
Di Acode: Open Folder, pilih folder `DualPhoneBridge` hasil ekstrak.

## 2. Dorong ke GitHub (sekali)
Buat repo kosong bernama `DualPhoneBridge` di github.com (boleh private), lalu:
```
git init -b main
git add .
git commit -m "Part 1"
git remote add origin https://github.com/USERNAME/DualPhoneBridge.git
git push -u origin main
```
Saat diminta password, pakai Personal Access Token (Settings > Developer settings > Tokens, izin `repo` dan `workflow`).

## 3. Ambil APK
GitHub > repo > tab Actions > run "Build APK" terbaru > bagian Artifacts > unduh
`DualPhoneBridge-debug-apk` (ZIP berisi `app-debug.apk`) > ekstrak > pasang di kedua HP
(izinkan "pasang dari sumber tidak dikenal").

Job `protocol-test` di workflow yang sama menjalankan uji protokol otomatis.
Jika job `build` merah, buka lognya dan kirim potongan error ke Claude.

## 4. Pembaruan berikutnya
```
git add . && git commit -m "pesan" && git push
```
