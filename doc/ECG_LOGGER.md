# Logger ECG (AD8232 + ADS1115) untuk rekaman berjam-jam

Firmware: `firmware/esp32_ecg_logger/esp32_ecg_logger.ino`. Saat menyala ia memindai bus I2C, lalu mengambil ECG 250 Hz tanpa batas waktu. Data keluar dua jalur: **BLE** (format paket yang sama dengan firmware dummy, direkam aplikasi ke CSV) dan **Serial** (cadangan di komputer). Hanya ECG; PPG menyusul. Bukan alat medis.

## Asumsi rangkaian (cocokkan, atau ubah di bagian "Pengaturan" sketch)
| Bagian | Asumsi |
|---|---|
| I2C | SDA = GPIO 21, SCL = GPIO 22 (satu bus untuk semua) |
| Sumber ECG | `ECG_SOURCE 1` (bawaan): OUTPUT AD8232 ke **GPIO 34**, ADC bawaan ESP32 (12-bit, 250 Hz, rata-rata 4x). `ECG_SOURCE 0` = lewat ADS1115 (lebih linear dan presisi) |
| ADS1115 (hanya bila `ECG_SOURCE 0`) | alamat 0x48..0x4B terdeteksi otomatis; keluaran AD8232 ke **A0** (`ADS_MUX`) |
| OLED | SH1106 1,3" di 0x3C/0x3D (`OLED_SH1106 0` bila SSD1306) |
| AD8232 | SDN = GPIO 17 (diberi HIGH oleh firmware), LO+ = GPIO 5, LO- = GPIO 18 (opsional); OUTPUT ke A0 ADS1115 |
| Tombol sentuh | modul sentuh digital (TTP223, HIGH saat disentuh): NEXT = GPIO 14, PREV = GPIO 27, SELECT = GPIO 26. `BTN_ACTIVE_HIGH 0` bila memakai tombol biasa ke GND |

## Cara pakai
1. **Cek I2C dulu:** set `I2C_SCAN_ONLY 1`, upload, buka Serial Monitor 115200. Harus muncul ADS1115 (0x48), OLED (0x3C), dan MAX30102 (0x57) bila terpasang. Lalu kembalikan ke `0`.
2. **Upload:** PlatformIO dari `firmware/logger/`: `pio run -t upload`. Arduino IDE: buka `esp32_ecg_logger.ino`, pasang pustaka **U8g2**, board *ESP32 Dev Module*.
3. **Pasang elektrode** ([ELEKTRODE.md](ELEKTRODE.md)). OLED layar 1 menunjukkan Vout dan status LO; layar 2 gelombang ~4 detik.
4. **Rekam lewat aplikasi:** Perangkat → sambungkan `ESP32_ECG_01` → Live → Mulai Rekam.
5. **Cadangan di komputer (disarankan):** `pip install pyserial`, lalu `python3 tools/log_serial.py /dev/ttyUSB0 -o sesi.csv`. Skrip menyambung ulang sendiri bila kabel tercabut.

## Tombol dan perintah Serial
- NEXT: ganti layar (status / gelombang / hasil I2C). PREV: beri **tanda** (marker, tercatat di Serial sebagai `#M,nomor,seq`). SELECT **tahan 1,5 dtk**: jeda/lanjut kirim (sengaja ditahan agar tidak tersenggol).
- Serial: `h` bantuan, `s` pindai I2C, `C`/`c` CSV nyala/mati, `m` tanda, `p`/`r` jeda/lanjut.

## Untuk 2 jam tanpa putus
- **Ponsel:** aplikasi belum memakai *foreground service* dan belum menahan layar menyala. Biarkan layar menyala dengan aplikasi di depan, matikan hemat baterai untuk aplikasi, dan colok charger. Kalau tidak, Android bisa menghentikan BLE saat layar mati.
- **ESP32:** pakai power bank/charger USB yang stabil. OLED menyala terus; bila perlu ganti layar sesekali.
- Pantau OLED layar 1: `err` (galat baca I2C), `rec` (I2C dipulihkan otomatis), `ovr` (data tertinggal). Idealnya ketiganya 0 atau nyaris 0.
- Ukuran: 2 jam = 1,8 juta sampel, sekitar 15-25 MB CSV.
- Waktu paket (`t_us`) 32-bit akan melampaui batas ~71 menit; aplikasi sudah memperluasnya (`BleSignalSource`), tetapi ini belum diuji pada rekaman >71 menit.

## Format CSV Serial
`seq,raw[,L]`: `seq` nomor sampel sejak boot (250 Hz), `raw` hitungan ADS1115 (ADS1115: 0,125 mV/hitungan; ADC bawaan: 0..4095 = 0..3,3 V), `L` = elektroda lepas. Baris `#T` = waktu komputer, `#M` = tanda, `#GAP` = kabel terputus.

## Catatan ADS1115 rusak / bus I2C mati
Modul ADS1115 yang rusak bisa menahan SDA/SCL sehingga **seluruh bus I2C tampak kosong** (OLED dan MAX30102 ikut tidak terbaca). Cabut ADS1115 dari bus dan pindai ulang. ADC bawaan ESP32 lebih berisik dan tidak linear di tepi rentang (sekitar 0,1 V dari 0 dan 3,3 V); untuk ECG satu kanal dari AD8232 (keluaran ~1,5 V di tengah) cukup, tetapi kurang bersih dibanding ADS1115.

## Belum teruji
Firmware dan skrip komputer baru diuji kompilasi dan simulasi port; **belum diuji pada papan dan sensor sungguhan**. Nilai 12-bit di BLE = tegangan dalam mV (0..4095), jadi puncak R di aplikasi mengikuti keluaran AD8232.
