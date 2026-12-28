/*
  ESP32 ECG Logger: AD8232 -> ADS1115 (I2C) -> BLE + Serial, dengan OLED 1,3" dan 3 tombol.

  1) Saat menyala: pindai bus I2C dan tampilkan alamat yang ditemukan (Serial + OLED).
  2) Lanjut mengambil ECG 250 Hz tanpa batas waktu (target tampilan 120 menit) dan mengirimnya lewat BLE
     dengan format paket yang sama seperti firmware dummy, sehingga aplikasi Android merekamnya ke CSV.
  Serial juga dapat mencetak setiap sampel (CSV) sebagai cadangan di komputer: kirim 'C' (matikan dengan 'c').
  Bukan alat medis.

  Papan : ESP32 DevKit V1 ("ESP32 Dev Module"), Arduino-ESP32 core 3.x. Pustaka: U8g2 (olikraus).
  Serial: 115200 baud. Perintah: h bantuan | 0-5 pilih layar OLED | s pindai I2C | C/c CSV nyala/mati | m tanda | p jeda | r lanjut
  Tombol: NEXT layar berikut | PREV layar sebelumnya | SELECT sentuh = tanda (marker), tahan 1,5 dtk = jeda/lanjut kirim
          (modul sentuh TTP223 di GPIO 14/27/26; GPIO 26 tidak punya touch bawaan, jadi bukan pad kosong)
*/
#include <Wire.h>
#include <U8g2lib.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include "../esp32_dummy_ble/packet.h"

// ---- Pengaturan (sesuaikan dengan rangkaian) ---------------------------------------------------------
#define I2C_SCAN_ONLY 0          // 1 = hanya pemindai I2C (diulang tiap 3 detik), tidak mengambil data
#define PIN_SDA 21
#define PIN_SCL 22
#define I2C_SCAN_HZ 100000
#define I2C_RUN_HZ 400000        // turunkan ke 100000 bila ada galat I2C
#define ADS_MUX 0x4000           // 0x4000 = AIN0, 0x5000 = AIN1, 0x6000 = AIN2, 0x7000 = AIN3 (terhadap GND)
#define OLED_SH1106 1            // 1 = SH1106 (umumnya 1,3"), 0 = SSD1306
#define ECG_SOURCE 1             // 0 = ADS1115 (I2C), 1 = ADC bawaan ESP32 (OUTPUT AD8232 ke GPIO 34)
#define PIN_ECG_ADC 34           // dipakai bila ECG_SOURCE 1 (ADC1, hanya input)
#define PIN_SDN 17               // SDN AD8232: diberi HIGH agar modul menyala (-1 bila tidak disambung)
#define PIN_LO_PLUS 5            // LO+ AD8232 (tidak tersambung = dianggap aman)
#define PIN_LO_MINUS 18          // LO- AD8232
#define BTN_NEXT 14              // ganti layar
#define BTN_PREV 27              // tanda (marker)
#define BTN_SELECT 26            // tahan 1,5 dtk = jeda/lanjut kirim
#define BTN_ACTIVE_HIGH 0        // 0 = tombol tekan ke GND (INPUT_PULLUP, LOW saat ditekan); 1 = modul sentuh TTP223 (HIGH saat disentuh)
#define PPG_ENABLE 1             // 1 = baca MAX30102 (0x57) dan kirim PPG IR/Red 100 Hz
#define PPG_LED_PA 0x24          // arus LED Red/IR (0x24 = ~7 mA; naikkan s.d. 0x7F bila sinyal lemah)
#define PPG_FINGER_IR 30000      // IR di atas nilai ini = jari menempel
#define TARGET_MINUTES 120
#define DEVICE_NAME "ESP32_ECG_01"
#define FW_MAJOR 0
#define FW_MINOR 3
// -----------------------------------------------------------------------------------------------------

// Konfigurasi ADS1115: kontinu, +-4,096 V (1 LSB = 0,125 mV), 475 SPS, komparator mati.
#define ADS_CONFIG (0x8000 | ADS_MUX | 0x0200 | 0x00C0 | 0x0003)
#if ECG_SOURCE == 0
#define V_PER_COUNT 0.000125f                // ADS1115 +-4,096 V
#else
#define V_PER_COUNT (3.3f / 4095.0f)         // ADC bawaan, 11 dB (kasar: tidak linear di tepi rentang)
#endif
#define ECG_PERIOD_MS 4                      // 250 Hz
#define RING_N 4096                          // penyangga ~16 detik
#define RING_MASK (RING_N - 1)
#define PPG_RING_N 1024                      // penyangga PPG ~10 detik
#define PPG_RING_MASK (PPG_RING_N - 1)
#define MAX_ADDR 0x57

#define SVC_UUID    "7e3a0001-3c4d-4e5f-8a6b-1c2d3e4f5a6b"
#define ECG_UUID    "7e3a0002-3c4d-4e5f-8a6b-1c2d3e4f5a6b"
#define PPG_UUID    "7e3a0003-3c4d-4e5f-8a6b-1c2d3e4f5a6b"
#define STATUS_UUID "7e3a0004-3c4d-4e5f-8a6b-1c2d3e4f5a6b"
#define CTRL_UUID   "7e3a0005-3c4d-4e5f-8a6b-1c2d3e4f5a6b"

#if OLED_SH1106
U8G2_SH1106_128X64_NONAME_1_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE);
#else
U8G2_SSD1306_128X64_NONAME_1_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE);
#endif

SemaphoreHandle_t wireMx;
uint8_t adsAddr = 0, oledAddr = 0;
uint8_t foundAddr[24]; uint8_t foundN = 0;

// ---- penyangga sampel (ditulis task akuisisi, dibaca loop) ----
int16_t ringRaw[RING_N];
uint8_t ringLo[RING_N];
volatile uint32_t acqHead = 0;               // jumlah sampel sejak boot
volatile uint32_t errCount = 0, missCount = 0, recoverCount = 0;
volatile int16_t lastRaw = 0;
volatile bool lastLo = false;

// ---- penyangga PPG MAX30102 (ditulis ppgTask, dibaca loop) ----
uint32_t ppgIr[PPG_RING_N], ppgRed[PPG_RING_N];
volatile uint32_t ppgHead = 0;               // jumlah sampel PPG sejak boot
volatile uint32_t ppgErr = 0, ppgLastIr = 0, ppgLastRed = 0;
volatile uint32_t ppgRate = 0;
volatile bool ppgOk = false;                 // sensor ditemukan dan dikonfigurasi
uint32_t ppgSendSeq = 0, ppgPktBase = 0, ppgPktSent = 0;

// ---- BLE ----
BLEServer *server;
BLECharacteristic *chEcg, *chPpg, *chStatus, *chCtrl;
volatile bool connected = false;
volatile uint16_t connId = 0;
volatile bool streaming = true;              // perintah aplikasi (0x00/0x01)
volatile bool resetRequested = false;
bool outputPaused = false;                   // jeda manual (tombol/serial): tidak kirim, tidak cetak
uint32_t sendSeq = 0, pktBase = 0;           // sampel global berikutnya yang dikirim; awal nomor urut paket
uint32_t pktSent = 0, overruns = 0, lastMtuWarnMs = 0;
bool csvOn = false;
bool autoRot = true;                         // putar layar otomatis sampai tombol pertama ditekan
uint8_t screenNo = 0;
#define SCREEN_N 6                           // 0 status, 1 ECG, 2 PPG, 3 ECG+PPG, 4 BLE/tombol, 5 I2C
uint32_t markCount = 0, markFlashUntil = 0;

static const char *nameOf(uint8_t a) {
  if (a == 0x3C || a == 0x3D) return "OLED";
  if (a >= 0x48 && a <= 0x4B) return "ADS1115";
  if (a == 0x57) return "MAX30102";
  if (a == 0x68 || a == 0x69) return "RTC/IMU";
  return "?";
}

static void i2cScan() {
  foundN = 0; adsAddr = 0; oledAddr = 0;
  for (uint8_t a = 1; a < 127; a++) {
    Wire.beginTransmission(a);
    if (Wire.endTransmission() == 0 && foundN < sizeof(foundAddr)) {
      foundAddr[foundN++] = a;
      if (!adsAddr && a >= 0x48 && a <= 0x4B) adsAddr = a;
      if (!oledAddr && (a == 0x3C || a == 0x3D)) oledAddr = a;
    }
  }
}

static void printScan() {
  Serial.printf("[I2C] SDA=%d SCL=%d, %u perangkat:\n", PIN_SDA, PIN_SCL, foundN);
  for (uint8_t i = 0; i < foundN; i++) Serial.printf("  0x%02X  %s\n", foundAddr[i], nameOf(foundAddr[i]));
  if (!foundN) Serial.println(F("  (kosong) cek kabel SDA/SCL, GND, VCC, dan pull-up"));
  Serial.printf("[I2C] ADS1115: %s | OLED: %s | MAX30102: %s\n", adsAddr ? "ADA" : "TIDAK ADA", oledAddr ? "ADA" : "TIDAK ADA",
                [] { for (uint8_t i = 0; i < foundN; i++) if (foundAddr[i] == 0x57) return "ADA"; return "tidak ada"; }());
}

// ---- ADS1115 ----
static bool adsWriteCfg() {
  Wire.beginTransmission(adsAddr); Wire.write((uint8_t)1);
  Wire.write((uint8_t)(ADS_CONFIG >> 8)); Wire.write((uint8_t)(ADS_CONFIG & 0xFF));
  return Wire.endTransmission() == 0;
}
static bool adsRead(uint8_t reg, uint16_t &v) {
  Wire.beginTransmission(adsAddr); Wire.write(reg);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom((uint8_t)adsAddr, (uint8_t)2) != 2) return false;
  uint8_t h = Wire.read(), l = Wire.read(); v = ((uint16_t)h << 8) | l; return true;
}
// Nilai 12-bit untuk paket BLE: 1 hitungan = 1 mV (0..4,095 V), keluaran AD8232 ~0,3..3,0 V.
#if ECG_SOURCE == 0
static inline uint16_t to12(int16_t raw) { int32_t v = raw >> 3; return v < 0 ? 0 : v > 4095 ? 4095 : v; }
#else
static inline uint16_t to12(int16_t raw) { return raw < 0 ? 0 : raw > 4095 ? 4095 : raw; }   // hitungan ADC 12-bit apa adanya
#endif

static void acqTask(void *) {
  TickType_t last = xTaskGetTickCount();
  int16_t good = 0; uint8_t consec = 0;
  for (;;) {
    vTaskDelayUntil(&last, pdMS_TO_TICKS(ECG_PERIOD_MS));
    bool ok = false; uint16_t r = 0;
#if ECG_SOURCE == 0
    if (xSemaphoreTake(wireMx, pdMS_TO_TICKS(8)) == pdTRUE) {
      ok = adsRead(0, r);
      xSemaphoreGive(wireMx);
    } else missCount++;
#else
    // Diagnosa ('d') menunjukkan nol BUKAN kegagalan ADC: tegangan di pin benar-benar jatuh ke 0 V lalu naik
    // eksponensial (osilasi ~120 Hz di keluaran AD8232), jadi nilai apa adanya dicatat, tidak disaring.
    uint32_t acc = 0; for (int i = 0; i < 4; i++) acc += analogRead(PIN_ECG_ADC);   // rata-rata 4x menekan derau
    r = acc / 4; ok = true;
#endif
    if (ok) { good = (int16_t)r; consec = 0; }
    else { errCount++; if (++consec >= 25 && ECG_SOURCE == 0) {      // bus macet: mulai ulang I2C dan ADS1115
      if (xSemaphoreTake(wireMx, pdMS_TO_TICKS(200)) == pdTRUE) {
        Wire.end(); delay(5); Wire.begin(PIN_SDA, PIN_SCL); Wire.setClock(I2C_RUN_HZ); Wire.setTimeOut(10);
        adsWriteCfg(); xSemaphoreGive(wireMx); recoverCount++;
      }
      consec = 0;
    } }
    bool lo = digitalRead(PIN_LO_PLUS) || digitalRead(PIN_LO_MINUS);
    uint32_t h = acqHead;
    ringRaw[h & RING_MASK] = good; ringLo[h & RING_MASK] = lo;
    lastRaw = good; lastLo = lo;
    acqHead = h + 1;
  }
}

// ---- MAX30102 ----
static bool maxWrite(uint8_t reg, uint8_t v) { Wire.beginTransmission(MAX_ADDR); Wire.write(reg); Wire.write(v); return Wire.endTransmission() == 0; }
static bool maxReadReg(uint8_t reg, uint8_t &v) {
  Wire.beginTransmission(MAX_ADDR); Wire.write(reg);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom((uint8_t)MAX_ADDR, (uint8_t)1) != 1) return false;
  v = Wire.read(); return true;
}
static bool maxInit() {
  uint8_t id = 0;
  if (!maxReadReg(0xFF, id) || id != 0x15) { Serial.printf("[PPG] MAX30102 tidak merespons (id=0x%02X, harap 0x15)\n", id); return false; }
  bool ok = maxWrite(0x09, 0x40); delay(50);                       // reset
  ok &= maxWrite(0x02, 0x00) & maxWrite(0x03, 0x00);               // tanpa interupsi
  ok &= maxWrite(0x04, 0x00) & maxWrite(0x05, 0x00) & maxWrite(0x06, 0x00);   // bersihkan penunjuk FIFO
  ok &= maxWrite(0x08, 0x10);                                      // rata-rata 1, rollover aktif
  ok &= maxWrite(0x09, 0x03);                                      // mode SpO2: Red + IR
  ok &= maxWrite(0x0A, 0x27);                                      // ADC 4096 nA (01), 100 sps (001), pulsa 411 us (11) = 18 bit
  ok &= maxWrite(0x0C, PPG_LED_PA) & maxWrite(0x0D, PPG_LED_PA);   // arus LED Red, IR
  Serial.printf("[PPG] MAX30102 %s (arus LED 0x%02X, 100 sps, 18 bit)\n", ok ? "siap" : "GAGAL dikonfigurasi", PPG_LED_PA);
  return ok;
}
static void ppgTask(void *) {
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(25));
    if (xSemaphoreTake(wireMx, pdMS_TO_TICKS(20)) != pdTRUE) continue;
    uint8_t wr = 0, rd = 0; bool ok = maxReadReg(0x04, wr) && maxReadReg(0x06, rd);
    int n = ok ? ((wr - rd) & 0x1F) : 0;
    while (n > 0) {
      int chunk = n > 5 ? 5 : n;
      Wire.beginTransmission(MAX_ADDR); Wire.write(0x07);
      if (Wire.endTransmission(false) != 0 || Wire.requestFrom((uint8_t)MAX_ADDR, (uint8_t)(chunk * 6)) != chunk * 6) { ok = false; break; }
      for (int i = 0; i < chunk; i++) {
        uint32_t red = 0, ir = 0;
        for (int b = 0; b < 3; b++) red = (red << 8) | Wire.read();
        for (int b = 0; b < 3; b++) ir = (ir << 8) | Wire.read();
        red &= 0x3FFFF; ir &= 0x3FFFF;
        uint32_t h = ppgHead; ppgRed[h & PPG_RING_MASK] = red; ppgIr[h & PPG_RING_MASK] = ir; ppgLastRed = red; ppgLastIr = ir; ppgHead = h + 1;
      }
      n -= chunk;
    }
    if (!ok) ppgErr++;
    xSemaphoreGive(wireMx);
  }
}

// ---- BLE ----
class ServerCb : public BLEServerCallbacks {
  void onConnect(BLEServer *s, esp_ble_gatts_cb_param_t *p) override {
    connected = true; connId = p->connect.conn_id; resetRequested = true;
    Serial.printf("[BLE] terhubung (conn %u)\n", connId);
  }
  void onDisconnect(BLEServer *s) override {
    connected = false; Serial.println("[BLE] terputus, iklan dimulai ulang"); BLEDevice::startAdvertising();
  }
  void onMtuChanged(BLEServer *s, esp_ble_gatts_cb_param_t *p) override {
    Serial.printf("[BLE] MTU %u (butuh >= %u)\n", p->mtu.mtu, PPG_PKT_LEN + 3);
  }
};
class CtrlCb : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    auto v = c->getValue(); if (v.length() < 1) return;
    if (v[0] == 1) streaming = true; else if (v[0] == 0) streaming = false; else if (v[0] == 2) resetRequested = true;
  }
};
static uint16_t peerMtu() { return connected ? server->getPeerMTU(connId) : 23; }
static void sendStatus(bool notify) {
  uint8_t b[STATUS_LEN];
  packStatus(b, lastLo, ppgOk && ppgLastIr > PPG_FINGER_IR, streaming && !outputPaused, FW_MAJOR, FW_MINOR, 0xFF, millis() / 1000);
  chStatus->setValue(b, STATUS_LEN);
  if (notify && connected) chStatus->notify();
}

// ---- OLED ----
static bool nextPageLocked() { xSemaphoreTake(wireMx, portMAX_DELAY); bool r = u8g2.nextPage(); xSemaphoreGive(wireMx); return r; }
int16_t waveMin[128], waveMax[128];
uint32_t ppgCol[128][2];
static void snapshotWave() {                 // ~4 detik terakhir -> 128 kolom (min/maks tiap kolom)
  uint32_t head = acqHead, n = 1024; int16_t lo = 32767, hi = -32768;
  for (int c = 0; c < 128; c++) {
    int32_t sum = 0;
    for (int k = 0; k < 8; k++) sum += ringRaw[(head - n + c * 8 + k) & RING_MASK];   // rata-rata 8 sampel (32 ms): meredam derau cepat, QRS tetap terlihat
    int16_t mn = sum / 8, mx = mn;
    waveMin[c] = mn; waveMax[c] = mx; if (mn < lo) lo = mn; if (mx > hi) hi = mx;
  }
  int16_t span = hi - lo; if (span < 80) { span = 80; lo = (lo + hi) / 2 - 40; }
  for (int c = 0; c < 128; c++) {
    waveMin[c] = 63 - (int32_t)(waveMin[c] - lo) * 46 / span; waveMax[c] = 63 - (int32_t)(waveMax[c] - lo) * 46 / span;
  }
}
static void snapshotPpg() {                  // ~5 detik terakhir IR -> 128 kolom
  uint32_t head = ppgHead; if (head < 512) { for (int c = 0; c < 128; c++) waveMin[c] = waveMax[c] = 40; return; }
  uint32_t lo = 0xFFFFFFFF, hi = 0;
  for (int c = 0; c < 128; c++) {
    uint32_t mn = 0xFFFFFFFF, mx = 0;
    for (int k = 0; k < 4; k++) { uint32_t v = ppgIr[(head - 512 + c * 4 + k) & PPG_RING_MASK]; if (v < mn) mn = v; if (v > mx) mx = v; }
    ppgCol[c][0] = mn; ppgCol[c][1] = mx; if (mn < lo) lo = mn; if (mx > hi) hi = mx;
  }
  uint32_t span = hi - lo; if (span < 200) span = 200;
  for (int c = 0; c < 128; c++) {
    waveMin[c] = 63 - (int32_t)((uint64_t)(ppgCol[c][0] - lo) * 36 / span); waveMax[c] = 63 - (int32_t)((uint64_t)(ppgCol[c][1] - lo) * 36 / span);
  }
}
int16_t eMin[128], eMax[128], pMin[128], pMax[128];
static void snapshotBoth() {                 // ECG (baris 14..37) dan PPG IR (baris 41..63), ~4 detik
  uint32_t head = acqHead; int16_t lo = 32767, hi = -32768; static int16_t cm[128], cx[128];
  for (int c = 0; c < 128; c++) {
    int32_t sum = 0;
    for (int k = 0; k < 8; k++) sum += ringRaw[(head - 1024 + c * 8 + k) & RING_MASK];
    int16_t mn = sum / 8, mx = mn;
    cm[c] = mn; cx[c] = mx; if (mn < lo) lo = mn; if (mx > hi) hi = mx;
  }
  int16_t span = hi - lo; if (span < 80) { span = 80; lo = (lo + hi) / 2 - 40; }
  for (int c = 0; c < 128; c++) { eMin[c] = 37 - (int32_t)(cm[c] - lo) * 23 / span; eMax[c] = 37 - (int32_t)(cx[c] - lo) * 23 / span; }
  uint32_t ph = ppgHead, plo = 0xFFFFFFFF, phi = 0;
  if (ph < 400) { for (int c = 0; c < 128; c++) pMin[c] = pMax[c] = 52; return; }
  for (int c = 0; c < 128; c++) {
    uint32_t mn = 0xFFFFFFFF, mx = 0;
    for (int k = 0; k < 3; k++) { uint32_t v = ppgIr[(ph - 384 + c * 3 + k) & PPG_RING_MASK]; if (v < mn) mn = v; if (v > mx) mx = v; }
    ppgCol[c][0] = mn; ppgCol[c][1] = mx; if (mn < plo) plo = mn; if (mx > phi) phi = mx;
  }
  uint32_t ps = phi - plo; if (ps < 200) ps = 200;
  for (int c = 0; c < 128; c++) { pMin[c] = 63 - (int32_t)((uint64_t)(ppgCol[c][0] - plo) * 22 / ps); pMax[c] = 63 - (int32_t)((uint64_t)(ppgCol[c][1] - plo) * 22 / ps); }
}
static void drawScreen() {
  char b[32]; uint32_t s = acqHead / 250; float volts = lastRaw * V_PER_COUNT;
  u8g2.setFont(u8g2_font_6x10_tf);
  if (millis() < markFlashUntil) { snprintf(b, sizeof b, "TANDA #%lu", (unsigned long)markCount); u8g2.drawStr(0, 10, b); return; }
  if (screenNo == 0) {
    snprintf(b, sizeof b, "BLE %s%s", connected ? "tersambung" : "menunggu", outputPaused ? " JEDA" : ""); u8g2.drawStr(0, 10, b);
    snprintf(b, sizeof b, "%02lu:%02lu:%02lu", (unsigned long)(s / 3600), (unsigned long)(s / 60 % 60), (unsigned long)(s % 60)); u8g2.drawStr(0, 24, b);
    snprintf(b, sizeof b, "Target %dm: %lu%%", TARGET_MINUTES, (unsigned long)min<uint32_t>(100, s * 100 / (TARGET_MINUTES * 60UL))); u8g2.drawStr(0, 36, b);
    snprintf(b, sizeof b, "Vout %.3fV LO:%s", volts, lastLo ? "LEPAS" : "OK"); u8g2.drawStr(0, 48, b);
    snprintf(b, sizeof b, "err%lu ovr%lu PPG%s", (unsigned long)errCount, (unsigned long)overruns, !ppgOk ? "-" : (ppgLastIr > PPG_FINGER_IR ? "+" : "o")); u8g2.drawStr(0, 60, b);
  } else if (screenNo == 1) {
    snprintf(b, sizeof b, "ECG %.3fV LO:%s", volts, lastLo ? "LEPAS" : "OK"); u8g2.drawStr(0, 10, b);
    for (int c = 1; c < 128; c++) u8g2.drawLine(c - 1, waveMin[c - 1], c, waveMin[c]);
  } else if (screenNo == 2) {
    bool fg = ppgOk && ppgLastIr > PPG_FINGER_IR;
    snprintf(b, sizeof b, "PPG %s IR%lu", !ppgOk ? "OFF" : fg ? "jari" : "----", (unsigned long)ppgLastIr); u8g2.drawStr(0, 10, b);
    snprintf(b, sizeof b, "R%lu", (unsigned long)ppgLastRed); u8g2.drawStr(0, 22, b);
    for (int c = 0; c < 128; c++) u8g2.drawVLine(c, waveMax[c] < waveMin[c] ? waveMax[c] : waveMin[c], abs(waveMax[c] - waveMin[c]) + 1);
  } else if (screenNo == 3) {
    bool fg = ppgOk && ppgLastIr > PPG_FINGER_IR;
    snprintf(b, sizeof b, "ECG %s PPG %s", lastLo ? "lepas" : "ok", !ppgOk ? "off" : fg ? "jari" : "---"); u8g2.drawStr(0, 10, b);
    for (int c = 0; c < 128; c++) {
      if (c) u8g2.drawLine(c - 1, eMin[c - 1], c, eMin[c]);
      u8g2.drawVLine(c, pMax[c] < pMin[c] ? pMax[c] : pMin[c], abs(pMax[c] - pMin[c]) + 1);
    }
    u8g2.drawHLine(0, 39, 128);
  } else if (screenNo == 4) {
    u8g2.drawStr(0, 10, connected ? "BLE: TERHUBUNG" : "BLE: menunggu");
    snprintf(b, sizeof b, "MTU %u  kirim E%lu P%lu", peerMtu(), (unsigned long)pktSent, (unsigned long)ppgPktSent); u8g2.drawStr(0, 22, b);
    snprintf(b, sizeof b, "Tombol: %d %d %d", digitalRead(BTN_NEXT), digitalRead(BTN_PREV), digitalRead(BTN_SELECT)); u8g2.drawStr(0, 34, b);
    snprintf(b, sizeof b, "Tanda: %lu %s", (unsigned long)markCount, outputPaused ? "JEDA" : ""); u8g2.drawStr(0, 46, b);
    u8g2.drawStr(0, 60, DEVICE_NAME);
  } else {
    u8g2.drawStr(0, 10, "I2C scan:");
    for (uint8_t i = 0; i < foundN && i < 5; i++) { snprintf(b, sizeof b, "0x%02X %s", foundAddr[i], nameOf(foundAddr[i])); u8g2.drawStr(0, 22 + i * 10, b); }
    if (!foundN) u8g2.drawStr(0, 22, "kosong: cek kabel");
  }
}
static void drawBleDot() {                    // lingkaran penuh = BLE tersambung, kosong = belum
  if (connected) u8g2.drawDisc(123, 5, 3); else u8g2.drawCircle(123, 5, 3);
}
static void oledShow() {                      // dipanggil setiap ~250 ms (layar 1) atau ~1 dtk
  if (!oledAddr) return;
  if (screenNo == 1) snapshotWave(); else if (screenNo == 2) snapshotPpg(); else if (screenNo == 3) snapshotBoth();
  u8g2.firstPage();
  do { drawScreen(); if (screenNo >= 1 && screenNo <= 3) drawBleDot(); } while (nextPageLocked());
}
static void oledMessage(const char *l1, const char *l2 = "", const char *l3 = "") {
  if (!oledAddr) return;
  u8g2.firstPage();
  do { u8g2.setFont(u8g2_font_6x10_tf); u8g2.drawStr(0, 12, l1); u8g2.drawStr(0, 26, l2); u8g2.drawStr(0, 40, l3); } while (u8g2.nextPage());
}

static void printHelp() {
  Serial.println(F("Perintah: h bantuan | 0-5 pilih layar OLED | s pindai I2C | C/c CSV nyala/mati | m tanda | p jeda | r lanjut"));
}
static void doMark() {
  markCount++; markFlashUntil = millis() + 1200;
  Serial.printf("#M,%lu,%lu\n", (unsigned long)markCount, (unsigned long)acqHead);
}
static void doScan() {
  xSemaphoreTake(wireMx, portMAX_DELAY); i2cScan(); xSemaphoreGive(wireMx); printScan();
}
static void handleSerial() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == 'h') printHelp();
    else if (c == 's') { Serial.println(F("[I2C] pindai ulang (beberapa sampel hilang sesaat)")); doScan(); }
    else if (c == 'C') { csvOn = true; Serial.println(F("#CSV,seq,raw  | PPG: P,seq,ir,red @100 Hz  (seq = nomor sampel sejak boot, 250 Hz; raw = hitungan ADC (ADS1115: 0,125 mV; ADC bawaan: 12-bit 0..4095 = 0..3,3 V); kolom ke-3 L = elektroda lepas)")); }
    else if (c == 'c') { csvOn = false; Serial.println(F("#CSV off")); }
    else if (c >= '0' && c < '0' + SCREEN_N) { screenNo = c - '0'; autoRot = false; Serial.printf("[LAYAR] %u\n", screenNo); oledShow(); }
    else if (c == 'm') doMark();
    else if (c == 'b') {                       // diagnosa tombol: baca tiap pin dengan pull-down lalu pull-up
      const uint8_t pins[3] = {BTN_NEXT, BTN_PREV, BTN_SELECT}; const char *nm[3] = {"NEXT", "PREV", "SELECT"};
      for (int i = 0; i < 3; i++) {
        pinMode(pins[i], INPUT_PULLDOWN); delay(20); int d = digitalRead(pins[i]);
        pinMode(pins[i], INPUT_PULLUP); delay(20); int u = digitalRead(pins[i]);
        Serial.printf("#BTN %s GPIO%u pulldown=%d pullup=%d -> %s\n", nm[i], pins[i], d, u,
                      d == u ? (d ? "DITARIK HIGH oleh modul (aktif)" : "DITARIK LOW oleh modul/GND (aktif)") : "MENGAMBANG: tidak ada modul/kabel yang menggerakkan pin");
        pinMode(pins[i], BTN_ACTIVE_HIGH ? INPUT_PULLDOWN : INPUT_PULLUP);
      }
    }
#if ECG_SOURCE == 1
    else if (c == 'd') {                       // diagnosa ADC: 60 bacaan beruntun tiap 500 us (jalankan tanpa CSV)
      static uint16_t d[60]; for (int i = 0; i < 60; i++) { d[i] = analogRead(PIN_ECG_ADC); delayMicroseconds(500); }
      Serial.print(F("#DIAG ")); for (int i = 0; i < 60; i++) Serial.printf("%u ", d[i]); Serial.println();
    }
#endif
    else if (c == 'p') { outputPaused = true; Serial.println(F("[SERIAL] jeda kirim")); }
    else if (c == 'r') { outputPaused = false; Serial.println(F("[SERIAL] lanjut kirim")); }
  }
}
static void handleButtons() {
  static bool pn = false, pp = false, ps = false; static uint32_t tn = 0, tp = 0, ts = 0, tsDown = 0; static bool sDone = false;
  uint32_t now = millis();
  const bool act = BTN_ACTIVE_HIGH;
  bool n = digitalRead(BTN_NEXT) == act, p = digitalRead(BTN_PREV) == act, sel = digitalRead(BTN_SELECT) == act;
  if ((n && !pn) || (p && !pp) || (sel && !ps)) autoRot = false;
  if (n && !pn && now - tn > 60) { tn = now; screenNo = (screenNo + 1) % SCREEN_N; Serial.printf("[TOMBOL] NEXT -> layar %u\n", screenNo); oledShow(); }
  if (p && !pp && now - tp > 60) { tp = now; screenNo = (screenNo + SCREEN_N - 1) % SCREEN_N; Serial.printf("[TOMBOL] PREV -> layar %u\n", screenNo); oledShow(); }
  if (sel && !ps) { tsDown = now; sDone = false; }
  if (sel && !sDone && now - tsDown >= 1500) { sDone = true; outputPaused = !outputPaused; Serial.printf("[TOMBOL] SELECT tahan: kirim data %s\n", outputPaused ? "JEDA" : "LANJUT"); }
  if (!sel && ps && !sDone && now - ts > 60 && now - tsDown < 1500) { ts = now; Serial.println(F("[TOMBOL] SELECT: tanda")); doMark(); }   // lepas sebelum 1,5 dtk = tanda
  pn = n; pp = p; ps = sel;
}

void setup() {
  Serial.setTxBufferSize(4096);
  Serial.begin(115200);
  delay(400);
  Serial.println(); Serial.println(F("=== ESP32 ECG+PPG Logger (AD8232 + MAX30102) ==="));
  printHelp();
  const int bm = BTN_ACTIVE_HIGH ? INPUT_PULLDOWN : INPUT_PULLUP;
  pinMode(BTN_NEXT, bm); pinMode(BTN_PREV, bm); pinMode(BTN_SELECT, bm);
  if (PIN_SDN >= 0) { pinMode(PIN_SDN, OUTPUT); digitalWrite(PIN_SDN, HIGH); }   // AD8232 aktif
  pinMode(PIN_LO_PLUS, INPUT_PULLDOWN); pinMode(PIN_LO_MINUS, INPUT_PULLDOWN);
  wireMx = xSemaphoreCreateMutex();
  Wire.begin(PIN_SDA, PIN_SCL); Wire.setClock(I2C_SCAN_HZ); Wire.setTimeOut(10);

  i2cScan(); printScan();
  if (oledAddr) {
    u8g2.setI2CAddress(oledAddr << 1); u8g2.begin();
    Wire.begin(PIN_SDA, PIN_SCL); Wire.setClock(I2C_SCAN_HZ); Wire.setTimeOut(10);   // U8g2 memanggil Wire.begin() bawaan
    u8g2.setBusClock(I2C_SCAN_HZ);
  }
  screenNo = 5; oledShow();                  // layar hasil pindai I2C
#if I2C_SCAN_ONLY
  for (;;) { delay(3000); doScan(); oledShow(); }
#endif
#if ECG_SOURCE == 1
  analogReadResolution(12); analogSetPinAttenuation(PIN_ECG_ADC, ADC_11db);
  Serial.printf("[ECG] sumber: ADC bawaan GPIO %d (ADS1115 tidak dipakai)\n", PIN_ECG_ADC);
  Wire.setClock(I2C_RUN_HZ); if (oledAddr) u8g2.setBusClock(I2C_RUN_HZ);
#else
  while (!adsAddr) {                           // ADS1115 wajib ada
    Serial.println(F("[ERROR] ADS1115 tidak ditemukan (0x48..0x4B). Cek VDD/GND/SDA/SCL dan pin ADDR. Mencoba lagi..."));
    oledMessage("ADS1115 TIDAK ADA", "cek kabel I2C", "(lihat Serial)");
    delay(3000); i2cScan(); printScan();
  }
  delay(1500);
  Wire.setClock(I2C_RUN_HZ);
  if (oledAddr) u8g2.setBusClock(I2C_RUN_HZ);
  bool wr = adsWriteCfg(); delay(10);
  uint16_t cfg = 0, v1 = 0, v2 = 0; bool rd = adsRead(1, cfg); adsRead(0, v1); delay(8); adsRead(0, v2);
  Serial.printf("[ADS1115] alamat 0x%02X tulis:%s baca-konfig:%s cfg=0x%04X (harap 0x%04X) sampel=%d,%d (%.3f V)\n", adsAddr, wr ? "ok" : "GAGAL",
                rd ? "ok" : "GAGAL", cfg, ADS_CONFIG & 0x7FFF | 0x8000, (int16_t)v1, (int16_t)v2, (int16_t)v2 * 0.000125f);
  if (!wr || !rd) Serial.println(F("[PERINGATAN] komunikasi ADS1115 bermasalah; coba I2C_RUN_HZ 100000"));
#endif

#if PPG_ENABLE
  { bool hasMax = false; for (uint8_t i = 0; i < foundN; i++) if (foundAddr[i] == MAX_ADDR) hasMax = true;
    if (hasMax) { xSemaphoreTake(wireMx, portMAX_DELAY); ppgOk = maxInit(); xSemaphoreGive(wireMx); }
    else Serial.println(F("[PPG] MAX30102 (0x57) tidak ditemukan di I2C; PPG dimatikan")); }
#endif
  BLEDevice::init(DEVICE_NAME); BLEDevice::setMTU(185);
  server = BLEDevice::createServer(); server->setCallbacks(new ServerCb());
  BLEService *svc = server->createService(SVC_UUID);
  chEcg = svc->createCharacteristic(ECG_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  chPpg = svc->createCharacteristic(PPG_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  chStatus = svc->createCharacteristic(STATUS_UUID, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
  chCtrl = svc->createCharacteristic(CTRL_UUID, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  chEcg->addDescriptor(new BLE2902()); chPpg->addDescriptor(new BLE2902()); chStatus->addDescriptor(new BLE2902());
  chCtrl->setCallbacks(new CtrlCb());
  sendStatus(false); svc->start();
  BLEAdvertising *adv = BLEDevice::getAdvertising(); adv->addServiceUUID(SVC_UUID); adv->setScanResponse(true);
  BLEDevice::startAdvertising();
  Serial.printf("[BLE] mengiklankan \"%s\"\n", DEVICE_NAME);

  screenNo = 3; sendSeq = pktBase = acqHead;   // layar awal: grafik ECG + PPG
  xTaskCreatePinnedToCore(acqTask, "acq", 4096, nullptr, 5, nullptr, 1);
#if PPG_ENABLE
  if (ppgOk) { ppgSendSeq = ppgPktBase = ppgHead; xTaskCreatePinnedToCore(ppgTask, "ppg", 4096, nullptr, 3, nullptr, 1); }
#endif
  Serial.println(F("[MULAI] akuisisi ECG 250 Hz. Ringkasan tercetak tiap detik."));
}

void loop() {
  handleSerial(); handleButtons();
  uint32_t head = acqHead;
  if (resetRequested) { resetRequested = false; pktBase = sendSeq = head; pktSent = 0; ppgPktBase = ppgSendSeq = ppgHead; ppgPktSent = 0; }
  if (head - sendSeq > RING_N - 4 * ECG_PER_PKT) { overruns++; sendSeq = head - 2 * ECG_PER_PKT; }   // loop tertinggal jauh
  while (head - sendSeq >= ECG_PER_PKT) {
    uint16_t adc[ECG_PER_PKT]; char csv[ECG_PER_PKT * 16]; size_t cl = 0;
    for (int i = 0; i < ECG_PER_PKT; i++) {
      uint32_t k = (sendSeq + i) & RING_MASK; int16_t raw = ringRaw[k]; bool lo = ringLo[k];
      adc[i] = lo ? 4095 : to12(raw);
      if (csvOn && !outputPaused) cl += snprintf(csv + cl, sizeof csv - cl, lo ? "%lu,%d,L\n" : "%lu,%d\n", (unsigned long)(sendSeq + i), raw);
    }
    if (!outputPaused) {
      if (connected && streaming) {
        if (peerMtu() - 3 < PPG_PKT_LEN) {
          if (millis() - lastMtuWarnMs > 2000) { lastMtuWarnMs = millis(); Serial.printf("[PERINGATAN] MTU %u terlalu kecil (butuh >= %u)\n", peerMtu(), PPG_PKT_LEN + 3); }
        } else {
          uint32_t rel = sendSeq - pktBase; uint8_t pe[ECG_PKT_LEN];
          packEcg(pe, rel, (uint32_t)((uint64_t)rel * 4000ULL), adc);
          chEcg->setValue(pe, ECG_PKT_LEN); chEcg->notify(); pktSent++;
        }
      }
      if (cl) Serial.write((const uint8_t *)csv, cl);
    }
    sendSeq += ECG_PER_PKT;
  }
#if PPG_ENABLE
  if (ppgOk) {
    uint32_t ph = ppgHead;
    if (ph - ppgSendSeq > PPG_RING_N - 2 * PPG_PER_PKT) ppgSendSeq = ph - PPG_PER_PKT;           // tertinggal jauh
    while (ph - ppgSendSeq >= PPG_PER_PKT) {
      if (csvOn && !outputPaused) {            // PPG ke Serial: "P,seq,ir,red" (seq = nomor sampel 100 Hz sejak boot)
        char pc[PPG_PER_PKT * 32]; size_t pl = 0;
        for (int i = 0; i < PPG_PER_PKT; i++) { uint32_t k = (ppgSendSeq + i) & PPG_RING_MASK; pl += snprintf(pc + pl, sizeof pc - pl, "P,%lu,%lu,%lu\n", (unsigned long)(ppgSendSeq + i), (unsigned long)ppgIr[k], (unsigned long)ppgRed[k]); }
        Serial.write((const uint8_t *)pc, pl);
      }
      if (!outputPaused && connected && streaming && peerMtu() - 3 >= PPG_PKT_LEN) {
        uint32_t ir[PPG_PER_PKT], red[PPG_PER_PKT];
        for (int i = 0; i < PPG_PER_PKT; i++) { uint32_t k = (ppgSendSeq + i) & PPG_RING_MASK; ir[i] = ppgIr[k]; red[i] = ppgRed[k]; }
        uint32_t rel = ppgSendSeq - ppgPktBase; uint8_t pp[PPG_PKT_LEN];
        packPpg(pp, rel, rel * 10000UL, ir, red);
        chPpg->setValue(pp, PPG_PKT_LEN); chPpg->notify(); ppgPktSent++;
      }
      ppgSendSeq += PPG_PER_PKT;
    }
  }
#endif

  static uint32_t tSum = 0, tStatus = 0, tOled = 0; uint32_t now = millis();
  if (now - tSum >= 1000) {
    tSum = now; uint32_t s = acqHead / 250;
    static uint32_t lastPh = 0; uint32_t ph = ppgHead; ppgRate = ph - lastPh; lastPh = ph;
    if (!csvOn) Serial.printf("[%02lu:%02lu:%02lu] raw=%d (%.3f V) LO=%s BLE=%s kirim=%lu err=%lu rec=%lu miss=%lu ovr=%lu ppg=%luHz IR=%lu perr=%lu btn=%d%d%d%s\n",
        (unsigned long)(s / 3600), (unsigned long)(s / 60 % 60), (unsigned long)(s % 60), (int)lastRaw, lastRaw * V_PER_COUNT, lastLo ? "LEPAS" : "ok",
        connected ? "ya" : "tidak", (unsigned long)pktSent, (unsigned long)errCount, (unsigned long)recoverCount, (unsigned long)missCount,
        (unsigned long)overruns, (unsigned long)ppgRate, (unsigned long)ppgLastIr, (unsigned long)ppgErr, digitalRead(BTN_NEXT), digitalRead(BTN_PREV), digitalRead(BTN_SELECT), outputPaused ? " JEDA" : "");
  }
  if (connected && now - tStatus >= 1000) { tStatus = now; sendStatus(true); }
  static uint32_t tRot = 0;
  if (autoRot && now - tRot >= 6000) {            // urutan: gabungan, ECG, PPG, BLE
    tRot = now; static const uint8_t order[] = {3, 1, 2, 4}; static uint8_t oi = 0; oi = (oi + 1) % 4; screenNo = order[oi]; oledShow();
  }
  if (now - tOled >= ((screenNo >= 1 && screenNo <= 4) ? 250 : 1000)) { tOled = now; oledShow(); }
  delay(2);
}
