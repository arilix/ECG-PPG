# Data dummy

Sumber: `~/AndroidStudioProjects/Dummy-Data/` (di luar proyek).
- `mitdb-1.0.0.zip` — MIT-BIH Arrhythmia Database (ECG 360 Hz, format 212).
- `bidmc-ppg-and-respiration-dataset-1.0.0.zip` — BIDMC PPG and Respiration Dataset (PPG 125 Hz).
- `physionet.org/files/pulse-transit-time-ppg/1.1.0/` — Pulse Transit Time PPG Dataset (ECG + 2 kanal PPG nyata, 500 Hz; folder `csv/`).

## Membuat ulang aset
```bash
python3 tools/make_dummy_assets.py \
  ../Dummy-Data/mitdb-1.0.0.zip \
  ../Dummy-Data/bidmc-ppg-and-respiration-dataset-1.0.0.zip \
  app/src/main/assets/dummy
```
Perlu Python 3 dan numpy. Daftar record ada di konstanta `ECG_RECORDS` / `PPG_RECORDS` pada skrip (90 detik per record).

### Aset PTT (dua kanal PPG nyata)
```bash
python3 -I tools/make_dummy_assets_ptt.py \
  ../Dummy-Data/physionet.org/files/pulse-transit-time-ppg/1.1.0/csv \
  app/src/main/assets/dummy 1        # argumen terakhir = nomor subjek
```
Menghasilkan `ecg_ptt_s1_{sit,walk,run}.txt` dan `ppg_ptt_s1_{sit,walk,run}.txt` (90 detik, mulai detik ke-20; subjek 1: duduk, jalan di tempat, lari). Perlu numpy dan scipy. Dipilih di Pengaturan seperti data dummy lain; ECG dan PPG dipilih terpisah, pasangkan yang aktivitasnya sama.

| | Sumber | Hasil |
|---|---|---|
| ECG | `ecg` 500 Hz (AD8232) | High-pass 0,5 Hz, decimate ke 250 Hz; skala agar tinggi R median ≈ +500 di atas 2000 |
| PPG IR | `pleth_2` (MAX30101, 880 nm, jari distal) | Buang baseline (0,3 Hz), decimate ke 100 Hz; `60000 + x/(P90−P10) × 15000` |
| PPG Red | `pleth_1` (MAX30101, 660 nm, jari distal) | Sama; `45000 + x/(P90−P10) × 9000` |

Penetapan Red/IR: README dataset saling bertentangan (bagian perangkat keras menyebut pleth_1 = IR, bagian "Data Description" pleth_1 = Red). Dipilih pleth_1 = Red karena rasio AC/DC pleth_1 : pleth_2 konsisten ≈ 0,4–0,55 pada semua rekaman yang dicek, sesuai pola nyata (Red lebih kecil dari IR pada SpO₂ sehat). Amplitudo dinormalkan per kanal, jadi rasio Red:IR tidak dipertahankan dan data ini tetap **tidak untuk menghitung SpO₂**.

Pengujian di aplikasi (emulator): BPM ECG = BPM PPG = 72 / 96 / 77 untuk duduk / jalan / lari, dekat HR dari anotasi R-peak dataset (≈ 75 / 96 / 80).

## Pemetaan (MIT-BIH dan BIDMC)
| | Sumber | Hasil |
|---|---|---|
| ECG | MIT-BIH kanal 0 (MLII), 360 Hz | Resample ke 250 Hz; `adc = 2000 + mV × 500`, dibatasi 0–4095 (meniru ADC ESP32) |
| PPG IR | BIDMC `PLETH` 125 Hz (ternormalisasi 0–1) | Resample ke 100 Hz; `ir = 60000 + pleth × 30000` |
| PPG Red | — | **Sintetis**: `45000 + pleth × 18000` (BIDMC hanya punya satu kanal PPG) |

## Batasan
- Bentuk ECG MIT-BIH berbeda dari AD8232 asli (derau, baseline, polaritas).
- Pada data BIDMC, Red sintetis sehingga SpO₂ tidak dapat dihitung. Data PTT punya Red nyata, tetapi dinormalkan (lihat di atas) dan belum dipakai untuk SpO₂.
- Data diputar berulang; ada loncatan kecil pada titik pengulangan (90 detik).
- Sumber data: PhysioNet; perhatikan lisensi masing-masing dataset bila aplikasi didistribusikan. Dataset PTT berlisensi Open Data Commons Open Database License (ODbL) v1.0 (atribusi dan share-alike untuk basis data turunan).
