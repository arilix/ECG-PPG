// Uji format paket di PC:  g++ -std=c++11 -I esp32_dummy_ble test/test_packet.cpp -o /tmp/test_packet && /tmp/test_packet
#include <cassert>
#include <cstdio>
#include "packet.h"

int main() {
  static_assert(ECG_PKT_LEN == 58, "ECG paket harus 58 B");
  static_assert(PPG_PKT_LEN == 68, "PPG paket harus 68 B");
  uint16_t ecg[ECG_PER_PKT];
  for (int i = 0; i < ECG_PER_PKT; i++) ecg[i] = 1000 + i;
  ecg[0] = 0x0ABC; ecg[1] = 0xFFFF;                     // nilai > 12 bit dipotong ke 0x0FFF
  uint8_t b[ECG_PKT_LEN];
  assert(packEcg(b, 0x01020304, 0x0A0B0C0D, ecg) == 58);
  assert(b[0] == 0x04 && b[1] == 0x03 && b[2] == 0x02 && b[3] == 0x01);   // seq little-endian
  assert(b[4] == 0x0D && b[5] == 0x0C && b[6] == 0x0B && b[7] == 0x0A);   // t_us little-endian
  assert(b[8] == 0xBC && b[9] == 0x0A);
  assert(b[10] == 0xFF && b[11] == 0x0F);
  assert(b[12] == (1002 & 0xFF) && b[13] == (1002 >> 8));

  uint32_t ir[PPG_PER_PKT], red[PPG_PER_PKT];
  for (int i = 0; i < PPG_PER_PKT; i++) { ir[i] = 70000 + i; red[i] = 50000 + i; }
  ir[0] = 0x3FFFF; red[0] = 0x7FFFF;                    // dipotong ke 18 bit
  uint8_t p[PPG_PKT_LEN];
  assert(packPpg(p, 7, 70000, ir, red) == 68);
  assert(p[8] == 0xFF && p[9] == 0xFF && p[10] == 0x03);  // IR 0x3FFFF (24-bit LE)
  assert(p[11] == 0xFF && p[12] == 0xFF && p[13] == 0x03); // Red dipotong 0x3FFFF
  assert(p[14] == (70001 & 0xFF) && p[15] == ((70001 >> 8) & 0xFF) && p[16] == (70001 >> 16));
  assert(p[67] == (50009 >> 16));

  uint8_t s[STATUS_LEN];
  packStatus(s, true, false, true, 0, 1, 0xFF, 3600);
  assert(s[0] == 0x05 && s[1] == 0 && s[2] == 1 && s[3] == 0xFF);
  assert(s[4] == (3600 & 0xFF) && s[5] == (3600 >> 8));
  puts("OK: format paket sesuai (ECG 58 B, PPG 68 B, status 8 B)");
  return 0;
}
