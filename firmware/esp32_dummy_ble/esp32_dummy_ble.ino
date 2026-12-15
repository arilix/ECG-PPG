/*
  ESP32 Health Monitor - firmware DATA DUMMY lewat BLE (tanpa sensor)

  Mengirim ECG (250 Hz) dan PPG IR/Red (100 Hz) dari data dummy di flash (dummy_data.h) melalui BLE GATT
  dengan format paket yang sama seperti rancangan proposal (Tabel 3.9), sambil mencetak ke Serial Monitor.
  Bukan alat medis. Data berasal dari dataset publik PhysioNet, bukan dari sensor.

  Papan : ESP32 DevKit V1 (board "ESP32 Dev Module"), Arduino-ESP32 core 3.x (2.x juga bisa)
  Serial: 115200 baud, line ending "Newline" atau "Both NL & CR"
  Perintah Serial: h bantuan | p jeda | r lanjut | l lead-off simulasi | d paket hilang simulasi | 0/1/2 (lihat DUMMY_SET)
*/
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

// ---- Pengaturan (ubah sesuai kebutuhan) -------------------------------------------------------------
#define DUMMY_SET 0              // 0 = PTT duduk, 1 = jalan di tempat, 2 = lari (hanya satu set yang dikompilasi)
#define DEVICE_NAME "ESP32_HEALTH_01"
#define FW_MAJOR 0
#define FW_MINOR 1
#define SERIAL_PRINT_EVERY_MS 500   // 0 = matikan cetak JSON periodik
#define SERIAL_PRINT_HEX 0          // 1 = cetak setiap paket dalam hex (banyak output!)
#define SIM_DROP_EVERY_MS 15000     // saat simulasi paket hilang: tahan 2 paket (200 ms) tiap sekian ms
// -----------------------------------------------------------------------------------------------------

#include "dummy_data.h"
#include "packet.h"

// UUID (ditetapkan di sini; samakan di aplikasi saat BleSignalSource dibuat)
#define SVC_UUID    "7e3a0001-3c4d-4e5f-8a6b-1c2d3e4f5a6b"
#define ECG_UUID    "7e3a0002-3c4d-4e5f-8a6b-1c2d3e4f5a6b"   // Notify
#define PPG_UUID    "7e3a0003-3c4d-4e5f-8a6b-1c2d3e4f5a6b"   // Notify
#define STATUS_UUID "7e3a0004-3c4d-4e5f-8a6b-1c2d3e4f5a6b"   // Read + Notify
#define CTRL_UUID   "7e3a0005-3c4d-4e5f-8a6b-1c2d3e4f5a6b"   // Write: 0x01 mulai, 0x00 henti, 0x02 reset nomor urut

#define BATCH_US 100000UL        // 100 ms per paket

BLEServer *server;
BLECharacteristic *chEcg, *chPpg, *chStatus, *chCtrl;
volatile bool connected = false;
volatile uint16_t connId = 0;
volatile bool streaming = true;
volatile bool pausedBySerial = false;
volatile bool resetRequested = false;
bool simLeadOff = false, simDrops = false;

uint32_t ecgSeq = 0, ppgSeq = 0;         // nomor urut sampel pertama paket berikutnya
uint32_t nextTickUs = 0, startUs = 0;
uint32_t pktSent = 0, pktDropped = 0, notifyFail = 0;
uint32_t lastPrintMs = 0, lastStatusMs = 0, lastDropMs = 0, lastMtuWarnMs = 0;
uint8_t dropLeft = 0;

class ServerCb : public BLEServerCallbacks {
  void onConnect(BLEServer *s, esp_ble_gatts_cb_param_t *p) override {
    connected = true; connId = p->connect.conn_id;
    resetRequested = true;
    Serial.printf("[BLE] terhubung (conn %u). Menunggu MTU >= 71 dari ponsel...\n", connId);
  }
  void onDisconnect(BLEServer *s) override {
    connected = false;
    Serial.println("[BLE] terputus, iklan dimulai ulang");
    BLEDevice::startAdvertising();
  }
  void onMtuChanged(BLEServer *s, esp_ble_gatts_cb_param_t *p) override {
    Serial.printf("[BLE] MTU dinegosiasikan: %u (muatan notifikasi %u B, butuh >= %u)\n", p->mtu.mtu, p->mtu.mtu - 3, PPG_PKT_LEN);
  }
};

class CtrlCb : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    auto v = c->getValue();
    if (v.length() < 1) return;
    uint8_t cmd = v[0];
    if (cmd == 1) { streaming = true; Serial.println("[CTRL] mulai"); }
    else if (cmd == 0) { streaming = false; Serial.println("[CTRL] henti"); }
    else if (cmd == 2) { resetRequested = true; Serial.println("[CTRL] reset nomor urut"); }
  }
};

static uint16_t peerMtu() { return connected ? server->getPeerMTU(connId) : 23; }

static void sendStatus(bool notify) {
  uint8_t b[STATUS_LEN];
  packStatus(b, simLeadOff, !simLeadOff, streaming && !pausedBySerial, FW_MAJOR, FW_MINOR, 0xFF, millis() / 1000);
  chStatus->setValue(b, STATUS_LEN);
  if (notify && connected) chStatus->notify();
}

static void printHelp() {
  Serial.println(F("Perintah: h=bantuan p=jeda r=lanjut l=lead-off on/off d=paket hilang on/off"));
  Serial.printf("Set data: %s (DUMMY_SET=%d), %d detik, diulang. Nama BLE: %s\n", DUMMY_NAME, DUMMY_SET, DUMMY_SECONDS, DEVICE_NAME);
}

void setup() {
  Serial.begin(115200);
  delay(300);
  Serial.println();
  Serial.println(F("=== ESP32 Health Monitor - data dummy via BLE ==="));
  printHelp();

  BLEDevice::init(DEVICE_NAME);
  BLEDevice::setMTU(185);
  server = BLEDevice::createServer();
  server->setCallbacks(new ServerCb());
  BLEService *svc = server->createService(SVC_UUID);

  chEcg = svc->createCharacteristic(ECG_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  chPpg = svc->createCharacteristic(PPG_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  chStatus = svc->createCharacteristic(STATUS_UUID, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
  chCtrl = svc->createCharacteristic(CTRL_UUID, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  chEcg->addDescriptor(new BLE2902());
  chPpg->addDescriptor(new BLE2902());
  chStatus->addDescriptor(new BLE2902());
  chCtrl->setCallbacks(new CtrlCb());
  sendStatus(false);
  svc->start();

  BLEAdvertising *adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SVC_UUID);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();
  Serial.printf("[BLE] mengiklankan \"%s\"\n", DEVICE_NAME);
  startUs = micros();
  nextTickUs = startUs;
}

static void handleSerial() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == 'h') printHelp();
    else if (c == 'p') { pausedBySerial = true; Serial.println("[SERIAL] jeda"); }
    else if (c == 'r') { pausedBySerial = false; Serial.println("[SERIAL] lanjut"); }
    else if (c == 'l') { simLeadOff = !simLeadOff; Serial.printf("[SERIAL] lead-off simulasi: %s\n", simLeadOff ? "ON" : "OFF"); sendStatus(true); }
    else if (c == 'd') { simDrops = !simDrops; Serial.printf("[SERIAL] paket hilang simulasi: %s\n", simDrops ? "ON" : "OFF"); }
  }
}

__attribute__((unused)) static void printHex(const char *tag, const uint8_t *b, size_t n) {
  Serial.print(tag);
  for (size_t i = 0; i < n; i++) Serial.printf(" %02X", b[i]);
  Serial.println();
}

void loop() {
  handleSerial();

  uint32_t now = micros();
  if ((int32_t)(now - nextTickUs) < 0) {         // belum waktunya paket berikutnya
    delay(1);
    return;
  }
  nextTickUs += BATCH_US;

  if (resetRequested) { resetRequested = false; ecgSeq = ppgSeq = 0; startUs = nextTickUs - BATCH_US; pktSent = pktDropped = notifyFail = 0; }

  bool run = streaming && !pausedBySerial;
  uint32_t t_ms = millis();
  if (simDrops && run && t_ms - lastDropMs >= SIM_DROP_EVERY_MS) { lastDropMs = t_ms; dropLeft = 2; }

  if (run) {
    // ---- ambil sampel dari data dummy (diulang) ----
    uint16_t ecg[ECG_PER_PKT];
    uint32_t ir[PPG_PER_PKT], red[PPG_PER_PKT];
    for (int i = 0; i < ECG_PER_PKT; i++) {
      uint16_t v = pgm_read_word(&DUMMY_ECG[(ecgSeq + i) % DUMMY_ECG_N]);
      ecg[i] = simLeadOff ? 4095 : v;           // AD8232 lepas elektroda: keluaran menempel di rel
    }
    for (int i = 0; i < PPG_PER_PKT; i++) {
      uint32_t k = (ppgSeq + i) % DUMMY_PPG_N;
      ir[i] = pgm_read_dword(&DUMMY_IR[k]);
      red[i] = pgm_read_dword(&DUMMY_RED[k]);
    }
    uint32_t tEcg = (uint32_t)((uint64_t)ecgSeq * 4000ULL);     // 250 Hz -> 4000 us per sampel
    uint32_t tPpg = (uint32_t)((uint64_t)ppgSeq * 10000ULL);    // 100 Hz -> 10000 us per sampel
    uint8_t pe[ECG_PKT_LEN], pp[PPG_PKT_LEN];
    packEcg(pe, ecgSeq, tEcg, ecg);
    packPpg(pp, ppgSeq, tPpg, ir, red);

    bool drop = dropLeft > 0;
    if (drop) { dropLeft--; pktDropped++; }
    else if (connected) {
      if (peerMtu() - 3 < PPG_PKT_LEN) {
        if (t_ms - lastMtuWarnMs > 2000) {
          lastMtuWarnMs = t_ms;
          Serial.printf("[PERINGATAN] MTU %u terlalu kecil (butuh >= %u): paket tidak dikirim. Minta MTU 185 di ponsel.\n", peerMtu(), PPG_PKT_LEN + 3);
        }
      } else {
        chEcg->setValue(pe, ECG_PKT_LEN); chEcg->notify();
        chPpg->setValue(pp, PPG_PKT_LEN); chPpg->notify();
        pktSent++;
      }
    }
#if SERIAL_PRINT_HEX
    printHex("ECG", pe, ECG_PKT_LEN); printHex("PPG", pp, PPG_PKT_LEN);
#endif
#if SERIAL_PRINT_EVERY_MS > 0
    if (t_ms - lastPrintMs >= SERIAL_PRINT_EVERY_MS) {
      lastPrintMs = t_ms;
      // format JSON seperti contoh di spesifikasi (hanya untuk debug di Serial Monitor)
      Serial.printf("{\"device_id\":\"%s\",\"timestamp_ms\":%lu,\"ecg\":{\"adc\":%u,\"lead_off\":%s,\"seq\":%lu},\"ppg\":{\"ir\":%lu,\"red\":%lu,\"seq\":%lu},\"mode\":\"%s\",\"ble\":%s,\"sent\":%lu,\"dropped\":%lu}\n",
                    DEVICE_NAME, (unsigned long)(tEcg / 1000), ecg[ECG_PER_PKT - 1], simLeadOff ? "true" : "false", (unsigned long)(ecgSeq + ECG_PER_PKT - 1),
                    (unsigned long)ir[PPG_PER_PKT - 1], (unsigned long)red[PPG_PER_PKT - 1], (unsigned long)(ppgSeq + PPG_PER_PKT - 1),
                    DUMMY_NAME, connected ? "true" : "false", (unsigned long)pktSent, (unsigned long)pktDropped);
    }
#endif
    ecgSeq += ECG_PER_PKT;                       // nomor urut tetap maju walau paket "hilang" -> aplikasi mendeteksi celah
    ppgSeq += PPG_PER_PKT;
  }

  if (connected && t_ms - lastStatusMs >= 1000) { lastStatusMs = t_ms; sendStatus(true); }
}
