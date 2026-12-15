# Firmware ESP32: data dummy via BLE

Sketch Arduino (`esp32_dummy_ble/esp32_dummy_ble.ino`) yang mengirim **ECG 250 Hz** dan **PPG IR/Red 100 Hz** dari data dummy di flash lewat **BLE**, sambil mencetak ke **Serial Monitor**. Tidak butuh sensor apa pun, hanya papan ESP32. Bukan alat medis; data berasal dari dataset publik PhysioNet (PTT subjek 1, lisensi ODbL), bukan dari tubuh Anda.

## Pakai (Arduino IDE)
1. Pasang **esp32 by Espressif Systems** di Boards Manager (diuji dengan core 3.3.x; 2.x seharusnya juga bisa).
2. Buka `firmware/esp32_dummy_ble/esp32_dummy_ble.ino`. Board: **ESP32 Dev Module**. Tidak perlu pustaka tambahan (BLE bawaan core).
3. Upload, lalu buka **Serial Monitor 115200 baud** (line ending *Newline*).

Alternatif PlatformIO: dari folder `firmware/` jalankan `pio run -t upload` dan `pio device monitor`.

## Keluaran Serial Monitor
```
=== ESP32 Health Monitor - data dummy via BLE ===
[BLE] mengiklankan "ESP32_HEALTH_01"
[BLE] terhubung (conn 0). Menunggu MTU >= 71 dari ponsel...
[BLE] MTU dinegosiasikan: 185 (muatan notifikasi 182 B, butuh >= 68)
{"device_id":"ESP32_HEALTH_01","timestamp_ms":1996,"ecg":{"adc":1890,"lead_off":false,"seq":499},"ppg":{"ir":71650,"red":53420,"seq":199},"mode":"PTT s1 sit","ble":true,"sent":20,"dropped":0}
```
Satu baris JSON tiap 500 ms (format seperti contoh di spesifikasi), berisi sampel terakhir, nomor urut, status BLE, serta jumlah paket terkirim/ditahan. Ubah `SERIAL_PRINT_EVERY_MS`, atau set `SERIAL_PRINT_HEX 1` untuk mencetak setiap paket dalam hex.

Perintah lewat Serial: `h` bantuan, `p` jeda, `r` lanjut, `l` simulasi lead-off (ECG menempel di 4095 + bit lead-off di Status), `d` simulasi paket hilang (tahan 2 paket = 200 ms tiap 15 detik; nomor urut tetap maju sehingga aplikasi bisa mendeteksi celah).

## Pengaturan (bagian atas `.ino`)
| Nama | Arti |
|---|---|
| `DUMMY_SET` | 0 = duduk, 1 = jalan di tempat (derau gerak), 2 = lari. Hanya satu set yang dikompilasi. |
| `DEVICE_NAME` | Nama BLE (`ESP32_HEALTH_01`, sama dengan perangkat "KOMPATIBEL" di aplikasi) |
| `SERIAL_PRINT_EVERY_MS`, `SERIAL_PRINT_HEX` | Seberapa banyak yang dicetak ke Serial |

Data (`dummy_data.h`, 30 detik per set, diputar berulang; ada loncatan di titik ulang) dibuat ulang dengan `python3 tools/make_esp32_dummy_header.py [detik]` dari aset aplikasi.

## Protokol BLE
Sesuai Tabel 3.9 proposal; semua bilangan **little-endian**. Paket dikirim tiap 100 ms.

| Karakteristik | UUID | Properti | Isi |
|---|---|---|---|
| Layanan | `7e3a0001-3c4d-4e5f-8a6b-1c2d3e4f5a6b` | | |
| ECG Stream | `7e3a0002-…` | Notify | 58 B: `seq` uint32 (sampel pertama) + `t_us` uint32 + 25 × uint16 (ADC 0–4095) |
| PPG Stream | `7e3a0003-…` | Notify | 68 B: `seq` uint32 + `t_us` uint32 + 10 × (IR 3 B + Red 3 B, 18-bit dalam 24-bit) |
| Device Status | `7e3a0004-…` | Read, Notify (tiap 1 s) | 8 B: flags (bit0 lead-off, bit1 jari, bit2 streaming), fw mayor, fw minor, baterai % (0xFF = tidak ada), uptime detik uint32 |
| Device Control | `7e3a0005-…` | Write | 1 B: `0x01` mulai, `0x00` henti, `0x02` reset nomor urut |

`seq` dihitung per aliran (ECG: tiap 25, PPG: tiap 10); `t_us` = `seq × 4000` untuk ECG dan `seq × 10000` untuk PPG (mikrodetik sejak stream mulai). Muatan terbesar 68 B, jadi **MTU minimal 71** (firmware meminta 185). Bila ponsel tidak menegosiasikan MTU, firmware tidak mengirim dan menulis peringatan di Serial.

UUID ini ditetapkan di firmware; samakan di `BleSignalSource` aplikasi nanti.

## Uji dengan ponsel
1. Pasang **nRF Connect** (Android/iOS), pindai, sambungkan ke `ESP32_HEALTH_01`.
2. Minta MTU 185 (Android: menu ⋮ → *Request MTU*).
3. Buka layanan `7e3a0001…`, aktifkan Notify (ikon panah ganda) pada ECG dan PPG; byte masuk tiap 100 ms.
4. Serial Monitor menampilkan `[BLE] MTU dinegosiasikan: …` dan JSON tiap 500 ms.

## Uji tanpa perangkat
```bash
g++ -std=c++11 -I firmware/esp32_dummy_ble firmware/test/test_packet.cpp -o /tmp/test_packet && /tmp/test_packet
python3 firmware/test/decode_log.py log_serial.txt   # log dengan SERIAL_PRINT_HEX 1: cek seq, timestamp, celah
```

## Status
Sketch **dikompilasi** untuk `esp32dev` (3 set data, flash ≈ 86% dari partisi bawaan) dan format paket diuji di PC. **Belum diuji di papan ESP32 sungguhan atau dengan ponsel.** Aplikasi Android sudah punya `BleSignalSource`: di Pengaturan nyalakan *Pakai BLE nyata (ESP32)*, lalu tab Perangkat → Cari Perangkat → pilih `ESP32_HEALTH_01` (beri izin Bluetooth). Jalur ini belum diuji dengan papan sungguhan.
