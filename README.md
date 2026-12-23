# Lensora — Translate Layar Real Time: Game, Manga, Web, Aplikasi Apa Pun

Lensora adalah aplikasi Android penerjemah layar mengambang (floating overlay): translate layar buat game, manga/komik, web, dan aplikasi apa pun. Teks asing di layar dibaca dengan OCR dan diterjemahkan (default ke Bahasa Indonesia, bisa pilih bahasa tujuan lain) langsung menimpa posisi teks aslinya.

![Preview desain Lensora](docs/lensora-desain.png)

*Preview desain (layar utama + contoh overlay di game + ikon), bukan screenshot HP asli.*

## Fitur

- Tombol mengambang yang bisa digeser di atas aplikasi/game lain
- Dua mode, pilihan tersimpan di layar utama:
  - **Real time**: layar diterjemahkan terus; ketuk tombol untuk jeda/lanjut
  - **Klik**: overlay diam; ketuk tombol sekali untuk tangkap + translate, ketuk lagi untuk refresh
  - Tekan lama tombol untuk berhenti (kedua mode)
- Tangkap layar terus-menerus dengan MediaProjection, proses maks ±2x/detik
- OCR on-device ML Kit Text Recognition unbundled (Latin, Jepang, Korea, China) — model diunduh Play services sekali saat pertama dipakai, tidak nempel di APK
- Pilihan mesin translate (tersimpan): ML Kit offline, Google Translate online, MyMemory online, LibreTranslate online. Mesin online butuh internet, bisa kena limit, dan tidak mengunduh model ML Kit sama sekali (model hanya diunduh bila memilih ML Kit); LibreTranslate publik kadang wajib API key
- Pilihan bahasa sumber: Otomatis, Inggris, Jepang, Korea, China
- Pilihan bahasa tujuan (tersimpan, model diunduh sekali): Indonesia (default), Inggris, Jepang, Korea, China, Melayu, Arab, Spanyol, Prancis, Jerman, Rusia, Thailand, Vietnam, Hindi
- Tombol mengambang kecil ikon lensa 48dp, nempel tepi layar, transparan sebagian saat diam, ikon pause saat jeda
- Hasil terjemahan tampil bersih tanpa kotak gelap: latarnya menyatu dengan warna latar asli di sekitar teks, ukuran dan posisi sama seperti teks asli, warna teks kontras otomatis. Nama aplikasi/brand (TikTok, Instagram, WhatsApp, dll) dibiarkan asli. Overlay disembunyikan sesaat tiap tangkap frame supaya OCR tidak membaca terjemahannya sendiri
- Cache terjemahan, frame yang sama diabaikan, resolusi tangkap diperkecil agar ringan
- Model OCR + bahasa diunduh sekali saat pertama dipakai, sesudah itu bisa offline
- APK kecil: ±18 MB (arm64, HP 64-bit) / ±13 MB (armeabi-v7a, HP 32-bit lama), R8 minify + shrink resources
- Ikon adaptive Lensora (lensa ungu #6879ef)

## Cara install

1. Unduh `lensora.apk` dari halaman Release repo ini (HP lama 32-bit pakai `lensora-armeabi-v7a.apk`).
2. Install APK (izinkan install dari sumber ini bila diminta Android).
3. Buka Lensora, tekan **1. Izinkan tampil di atas aplikasi lain**, aktifkan izinnya.
4. Pilih bahasa sumber, mode (bawaan Klik; Real time pilihan lain), dan bahasa tujuan, tekan **Mulai**. Mode Klik: aktifkan Lensora di Aksesibilitas (Android 11+, tanpa rekam layar, tanpa notifikasi persisten). Mode Real time: izinkan tampil di atas aplikasi lain + rekam layar.
5. Buka game/manga/web/aplikasi apa pun. Tombol lensa kecil muncul mengambang di tepi layar; terjemahan tampil menimpa teks asli.
6. Mode Real time: ketuk tombol untuk jeda/lanjut. Mode Klik: ketuk sekali untuk translate, ketuk lagi untuk refresh. Tekan lama untuk berhenti.

Izin: mode Klik butuh Aksesibilitas (tombol mengambang + screenshot sekali ketuk). Mode Real time butuh overlay + rekam layar (MediaProjection). Internet untuk mesin online, atau unduh model bila memilih ML Kit/OCR pertama kali.

Mode Klik tidak memakai foreground service, jadi tidak ada notifikasi persisten. Mode Real time notifikasinya silent/minimal, bisa digeser, dengan tombol **Berhenti**. Berhenti juga bisa tombol OFF atau tekan lama tombol lensa.

## Batas jujur

- APK ini dibangun dan diverifikasi strukturnya (package, permission) di mesin build, **belum diuji di HP fisik**. Bila ada kendala di HP kamu, laporkan lewat Issues.
- Kualitas OCR bergantung pada ukuran dan kejelasan teks; teks sangat kecil/dekoratif bisa meleset.
- Translate real time memakai baterai lebih banyak; jeda sekitar 0,5–1 detik.
- Beberapa game memblokir tangkap layar (layar hitam), Lensora tidak bisa menerjemahkan layar seperti itu.

## Build sendiri

Butuh JDK 17 dan Android SDK (platform 34, build-tools 34). Lalu:

```bash
./gradlew assembleRelease
```

APK hasil build ada di `app/build/outputs/apk/release/` (terpisah per arsitektur).

## Teknologi

Kotlin, Material 3, ML Kit Text Recognition, ML Kit Translate, AccessibilityService (mode Klik), MediaProjection (mode Real time).
