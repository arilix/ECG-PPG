// Format paket BLE (little-endian), sesuai Tabel 3.9 proposal. Tanpa dependensi Arduino agar bisa diuji di PC.
#pragma once
#include <stdint.h>
#include <stddef.h>

#define ECG_PER_PKT 25                       // 25 sampel x 4 ms = 100 ms @ 250 Hz
#define PPG_PER_PKT 10                       // 10 pasang x 10 ms = 100 ms @ 100 Hz
#define PKT_HEADER 8                         // seq uint32 + t_us uint32
#define ECG_PKT_LEN (PKT_HEADER + ECG_PER_PKT * 2)   // 58 B
#define PPG_PKT_LEN (PKT_HEADER + PPG_PER_PKT * 6)   // 68 B
#define STATUS_LEN 8

static inline void put16(uint8_t *p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
static inline void put24(uint8_t *p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; }
static inline void put32(uint8_t *p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }

// seq = nomor urut sampel ECG pertama; t_us = penanda waktu sampel pertama (mikrodetik sejak stream mulai)
static inline size_t packEcg(uint8_t *out, uint32_t seq, uint32_t t_us, const uint16_t *adc) {
  put32(out, seq); put32(out + 4, t_us);
  for (int i = 0; i < ECG_PER_PKT; i++) put16(out + PKT_HEADER + i * 2, adc[i] & 0x0FFF);
  return ECG_PKT_LEN;
}

// IR dan Red masing-masing 24-bit (data 18-bit)
static inline size_t packPpg(uint8_t *out, uint32_t seq, uint32_t t_us, const uint32_t *ir, const uint32_t *red) {
  put32(out, seq); put32(out + 4, t_us);
  for (int i = 0; i < PPG_PER_PKT; i++) {
    put24(out + PKT_HEADER + i * 6, ir[i] & 0x3FFFF);
    put24(out + PKT_HEADER + i * 6 + 3, red[i] & 0x3FFFF);
  }
  return PPG_PKT_LEN;
}

// Status: [0] flags (bit0 lead-off, bit1 jari terdeteksi, bit2 streaming), [1] fw major, [2] fw minor,
//         [3] baterai % (0xFF = tidak diketahui), [4..7] uptime detik (uint32)
static inline size_t packStatus(uint8_t *out, bool leadOff, bool finger, bool streaming, uint8_t major, uint8_t minor,
                                uint8_t battery, uint32_t uptimeS) {
  out[0] = (leadOff ? 1 : 0) | (finger ? 2 : 0) | (streaming ? 4 : 0);
  out[1] = major; out[2] = minor; out[3] = battery; put32(out + 4, uptimeS);
  return STATUS_LEN;
}
