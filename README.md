# ECG-PPG — Monitor EKG & PPG Portabel (Purwarupa Android & iOS)

Purwarupa sistem pemantauan **EKG satu kanal (AD8232)** dan **PPG dua kanal (MAX30102)** berbasis **ESP32**, dengan aplikasi **Android native (Kotlin)** dan **iOS native (SwiftUI)** untuk menampilkan grafik *real-time*, menghitung detak jantung, merekam sesi ke CSV, dan memutar ulang rekaman.

> **Bukan alat medis.** Proyek pembelajaran/penelitian. Tidak ada diagnosis, klaim akurasi klinis, maupun alarm medis. Tidak memakai *machine learning* — semua pengolahan sinyal bersifat klasik (DSP).

## Status

Aplikasi Android kini **hanya menerima data dari ESP32 lewat BLE** (tanpa data dummy). Perangkat keras sensor belum dirakit, sehingga pengujian memakai sketch data dummy di `firmware/`. Riwayat pengembangan awal memakai **data dummy** dari dataset publik (MIT-BIH untuk ECG, BIDMC untuk PPG) melalui antarmuka sumber data yang kelak diganti sumber BLE.

| Bagian | Status |
|---|---|
| Aplikasi Android (live, rekam CSV, riwayat, replay, salin ke folder, tema) | Selesai (data dummy) |
| Aplikasi iOS (fitur sama, SwiftUI, iOS 17+) | Selesai (data dummy), diuji di simulator iPhone 15 iOS 26.5 |
| DSP: R-peak, BPM ECG/PPG, interval RR, RMSSD | Selesai, divalidasi pada dataset |
| Pencarian dan sambungan BLE | Kode selesai (Android hanya menerima data lewat BLE); belum diuji dengan ESP32 sungguhan |
| Login Google / pencadangan Drive | Kode login selesai, perlu OAuth client ([`doc/LOGIN_GOOGLE.md`](doc/LOGIN_GOOGLE.md)); Drive masih rencana |
| SpO₂ | Rencana (butuh data nyata dua kanal + kalibrasi) |
| Firmware ESP32 | Sketch data dummy via BLE di `firmware/` (dikompilasi, belum diuji di papan); firmware sensor nyata dan perakitan masih rencana |

## Fitur aplikasi

- **Live**: grafik ECG, PPG IR, PPG Red; BPM ECG/PPG, RMSSD, status *lead-off* dan jari; tombol rekam.
- **Perangkat**: pencarian perangkat BLE dengan kekuatan sinyal dan lencana kompatibilitas.
- **Riwayat & Detail**: daftar sesi, rekonstruksi grafik dari CSV dengan zoom/geser, celah data tampil sebagai garis putus.
- **Pengaturan** (slide samping): login Google, lokasi penyimpanan rekaman (salinan ke folder pilihan via Storage Access Framework), tema Sistem/Terang/Gelap, durasi grafik live.
- **Rekaman**: satu sesi = satu CSV (format *long/sparse*, timestamp dari perangkat) + metadata JSON; deteksi paket hilang.

## Tangkapan layar

| Perangkat | Live (merekam) | Pengaturan |
|---|---|---|
| ![Perangkat](doc/screenshot/02_perangkat.png) | ![Live](doc/screenshot/05_live_rekam.png) | ![Pengaturan](doc/screenshot/04_pengaturan_atas.png) |

| Riwayat | Detail rekaman | Mode gelap |
|---|---|---|
| ![Riwayat](doc/screenshot/06_riwayat.png) | ![Detail](doc/screenshot/07_detail.png) | ![Gelap](doc/screenshot/08_live_gelap.png) |

### iOS (simulator iPhone 15, iOS 26.5)

| Live (merekam) | Perangkat | Pengaturan |
|---|---|---|
| <img src="doc/screenshot/ios/01_live.png" width="240"> | <img src="doc/screenshot/ios/02_perangkat.png" width="240"> | <img src="doc/screenshot/ios/03_pengaturan.png" width="240"> |

| Riwayat | Detail rekaman | Mode gelap |
|---|---|---|
| <img src="doc/screenshot/ios/04_riwayat.png" width="240"> | <img src="doc/screenshot/ios/05_detail.png" width="240"> | <img src="doc/screenshot/ios/06_live_gelap.png" width="240"> |

## Hasil validasi algoritma

Detektor yang sama dengan di aplikasi, diuji pada dataset publik (skrip dan hasil mentah di [`doc/validasi/`](doc/validasi)):

| Uji | Hasil |
|---|---|
| ECG — 44 rekaman MIT-BIH (100.653 detak, toleransi ±150 ms) | Sensitivitas **98,66%**, prediktivitas positif **99,50%** |
| PPG — 52 rekaman BIDMC (BPM vs HR referensi) | MAE rata-rata **3,28 BPM** (median 2,06); 81,6% titik dalam ±5 BPM |

Hasil pada data dummy **tidak** menjamin akurasi pada sensor AD8232/MAX30102 nyata; validasi pada perangkat keras tetap diperlukan.

## Build dan menjalankan

Prasyarat: Android Studio (JDK 17), Android SDK. Aplikasi memakai SDK minimum 24 dan diuji pada emulator Android 9 (API 28).

```bash
./gradlew assembleDebug          # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # uji unit DSP pada data dummy
```

Atau buka folder ini di Android Studio dan jalankan konfigurasi `app`. Pustaka tambahan hanya Credential Manager dan `googleid` untuk login Google (grafik digambar dengan `Canvas`).

### iOS

Prasyarat: macOS dengan Xcode 16 atau lebih baru (diuji dengan Xcode 27.1). Target minimum iOS 17.

```bash
open ios/ECGPPG.xcodeproj        # pilih skema ECGPPG + simulator iPhone 15, lalu Run (⌘R)

# atau lewat terminal:
xcodebuild -project ios/ECGPPG.xcodeproj -scheme ECGPPG \
  -destination 'platform=iOS Simulator,name=iPhone 15' build
```

**IPA tanpa tanda tangan** tersedia di [`release/ECGPPG-unsigned.ipa`](release). IPA ini tidak bisa langsung dipasang di iPhone; tanda tangani dulu (mis. dengan AltStore/Sideloadly atau `codesign` + provisioning profile milik Anda). Untuk membuat ulang:

```bash
xcodebuild -project ios/ECGPPG.xcodeproj -scheme ECGPPG -configuration Release \
  -sdk iphoneos -destination 'generic/platform=iOS' -derivedDataPath ios/build \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
mkdir -p Payload && cp -R ios/build/Build/Products/Release-iphoneos/ECGPPG.app Payload/
zip -qry release/ECGPPG-unsigned.ipa Payload && rm -rf Payload
```

Rekaman di iOS tersimpan di folder Documents aplikasi, sehingga bisa dibuka di app **Files** (*On My iPhone › ECG PPG Monitor › recordings*).

### Membuat ulang aset data dummy

Aset di `app/src/main/assets/dummy/` adalah kutipan 90 detik dari dataset publik yang sudah dikonversi (ECG 250 Hz, PPG 100 Hz). Untuk membuat ulang dari berkas zip dataset:

```bash
python3 tools/make_dummy_assets.py <mitdb-1.0.0.zip> <bidmc-ppg-and-respiration-dataset-1.0.0.zip> app/src/main/assets/dummy
```

Kanal **Red** pada data BIDMC bersifat **sintetis** (hanya satu kanal PPG), sehingga SpO₂ tidak dapat dihitung dari data itu. Tersedia juga tiga rekaman dari dataset *Pulse Transit Time PPG* (subjek 1: duduk, jalan, lari) dengan **dua kanal PPG nyata** dan gerak; lihat [`doc/DATA_DUMMY.md`](doc/DATA_DUMMY.md). Skrip: `tools/make_dummy_assets_ptt.py`.

## Struktur proyek

```text
app/src/main/java/com/example/myapplication/
├── MainActivity.kt, MonitorEngine.kt, App.kt   # navigasi, pusat data live, rekaman
├── data/    # SignalSource, DeviceScanner, Series, rekaman CSV, StorageExporter, Prefs
├── dsp/     # RPeakDetector, PpgPeakDetector, RateTracker
└── ui/      # WaveformView, Live/Devices/History/Settings, DetailActivity
app/src/main/assets/dummy/   # data dummy (MIT-BIH, BIDMC, Pulse Transit Time PPG)
app/src/test/                # uji unit DSP
ios/ECGPPG.xcodeproj         # proyek Xcode versi iOS
ios/ECGPPG/
├── Core/    # Config+Series, Dsp, SignalSource, DeviceScanner, Recording, Prefs, MonitorEngine
├── Views/   # Live/Devices/History/Detail/Settings, WaveformChart, Theme
└── Resources/dummy/         # salinan data dummy
release/                     # ECGPPG-unsigned.ipa (build iOS tanpa tanda tangan)
tools/                       # skrip pembuat aset dummy
firmware/                    # sketch ESP32 (.ino): data dummy via BLE + Serial Monitor
doc/                         # dokumentasi, proposal, screenshot, skrip validasi
```

## Perangkat keras (rencana)

ESP32 DevKit V1 + AD8232 (ECG, ADC1 GPIO 34, *lead-off* GPIO 32/33) + MAX30102 (PPG, I2C 0x57) + OLED SH1106 (I2C 0x3C) + 3 tombol (GPIO 25/26/27) + LiPo 1S. Sampling ECG 250 Hz, PPG 100 Hz; data dikirim ±10 kbit/s melalui BLE dalam paket batch tiap 100 ms.

> **Catu daya:** jangan menyambungkan baterai/TP4056 langsung ke pin `3V3`. Gunakan LiPo 1S → TP4056C (versi proteksi) → saklar → *boost* 5,0 V → pin `VIN`. Saat elektroda terpasang di tubuh, gunakan **hanya baterai**. Lihat diagram revisi: [`doc/Portable ESP32 Health Monitor Wiring Diagram (Revisi Catu Daya).png`](doc/Portable%20ESP32%20Health%20Monitor%20Wiring%20Diagram%20%28Revisi%20Catu%20Daya%29.png).

## Dokumentasi

- [`doc/Proposal EKG - Revisi.pdf`](doc/Proposal%20EKG%20-%20Revisi.pdf) (dan `.docx`) — proposal tugas akhir: perancangan, perhitungan, ragam bentuk sinyal, validasi.
- [`doc/ARSITEKTUR.md`](doc/ARSITEKTUR.md), [`doc/DATA_DUMMY.md`](doc/DATA_DUMMY.md), [`doc/PENGUJIAN.md`](doc/PENGUJIAN.md), [`doc/CHANGELOG.md`](doc/CHANGELOG.md).
- [`README_ECG_PPG_Flutter_CSV_GoogleDrive_Tanpa_AI.md`](README_ECG_PPG_Flutter_CSV_GoogleDrive_Tanpa_AI.md) — spesifikasi awal (hardware, BLE, CSV, Drive). Catatan: implementasi memakai Android native, bukan Flutter.

## Keterbatasan

Seluruh pengujian memakai data dummy; BLE, Google Drive, dan SpO₂ belum diimplementasikan; perekaman mengharuskan aplikasi tetap aktif; HRV (RMSSD) hanya dari ECG dan belum divalidasi terhadap referensi.

## Lisensi dan kredit data

Kode dilisensikan [MIT](LICENSE). Data dummy diturunkan dari dataset PhysioNet; periksa lisensi dan ketentuan sitasi masing-masing:

- G. B. Moody dan R. G. Mark, *The impact of the MIT-BIH Arrhythmia Database*, IEEE EMB Magazine, 2001.
- M. A. F. Pimentel *et al.*, *Toward a robust estimation of respiratory rate from pulse oximeters*, IEEE TBME, 2017 (BIDMC PPG and Respiration Dataset).
- *Pulse Transit Time PPG Dataset* (v1.1.0), PhysioNet; lisensi Open Data Commons Open Database License (ODbL) v1.0. Periksa nama penulis dan cara sitasi pada halaman dataset.
- A. L. Goldberger *et al.*, *PhysioBank, PhysioToolkit, and PhysioNet*, Circulation, 2000.
