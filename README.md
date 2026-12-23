# Lensora — Translate Game Real Time ke Bahasa Indonesia

Lensora adalah aplikasi Android penerjemah layar mengambang (floating overlay) untuk main game. Teks asing di layar dibaca dengan OCR dan diterjemahkan ke Bahasa Indonesia secara real time, langsung menimpa posisi teks aslinya.

![Preview desain Lensora](docs/lensora-desain.png)

*Preview desain (layar utama + contoh overlay di game + ikon), bukan screenshot HP asli.*

## Fitur

- Tombol mengambang yang bisa digeser di atas aplikasi/game lain
- Ketuk tombol untuk jeda/lanjut, tekan lama untuk berhenti
- Tangkap layar terus-menerus dengan MediaProjection, proses maks ±2x/detik
- OCR on-device ML Kit Text Recognition unbundled (Latin, Jepang, Korea, China) — model diunduh Play services sekali saat pertama dipakai, tidak nempel di APK
- Translate on-device ML Kit Translate ke Bahasa Indonesia
- Pilihan bahasa game: Otomatis, Inggris, Jepang, Korea, China
- Hasil terjemahan menimpa teks asli dengan kotak semi-transparan
- Cache terjemahan, frame yang sama diabaikan, resolusi tangkap diperkecil agar ringan
- Model OCR + bahasa diunduh sekali saat pertama dipakai, sesudah itu bisa offline
- APK kecil: ±18 MB (arm64, HP 64-bit) / ±13 MB (armeabi-v7a, HP 32-bit lama), R8 minify + shrink resources
- Ikon adaptive Lensora (lensa ungu #6879ef)

## Cara install

1. Unduh `lensora.apk` dari halaman Release repo ini (HP lama 32-bit pakai `lensora-armeabi-v7a.apk`).
2. Install APK (izinkan install dari sumber ini bila diminta Android).
3. Buka Lensora, tekan **1. Izinkan tampil di atas aplikasi lain**, aktifkan izinnya.
4. Pilih bahasa game, tekan **2. Mulai translate**, lalu izinkan rekam layar.
5. Buka game-nya. Tombol ungu "ID" muncul mengambang; terjemahan tampil menimpa teks asli.
6. Ketuk tombol ungu untuk jeda/lanjut, tekan lama untuk berhenti.

Izin yang dibutuhkan: tampil di atas aplikasi lain (overlay), rekam layar (MediaProjection), dan notifikasi. Internet hanya untuk unduh model bahasa pertama kali.

## Batas jujur

- APK ini dibangun dan diverifikasi strukturnya (package, permission) di mesin build, **belum diuji di HP fisik**. Bila ada kendala di HP kamu, laporkan lewat Issues.
- Kualitas OCR bergantung pada ukuran dan kejelasan teks game; teks sangat kecil/dekoratif bisa meleset.
- Translate real time memakai baterai lebih banyak; jeda sekitar 0,5–1 detik.
- Beberapa game memblokir tangkap layar (layar hitam), Lensora tidak bisa menerjemahkan layar seperti itu.

## Build sendiri

Butuh JDK 17 dan Android SDK (platform 34, build-tools 34). Lalu:

```bash
./gradlew assembleRelease
```

APK hasil build ada di `app/build/outputs/apk/release/` (terpisah per arsitektur).

## Teknologi

Kotlin, Material 3, ML Kit Text Recognition, ML Kit Translate, MediaProjection, foreground service.
