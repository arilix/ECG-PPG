#!/usr/bin/env python3
"""Buat firmware/esp32_dummy_ble/dummy_data.h dari aset dummy aplikasi (PTT subjek 1).

Pemakaian: python3 tools/make_esp32_dummy_header.py [detik=30]
Tiap set (0=duduk, 1=jalan, 2=lari) berisi ECG 250 Hz (uint16, 0-4095) dan PPG 100 Hz (IR, Red; uint32 18-bit).
"""
import sys, numpy as np
SEC = int(sys.argv[1]) if len(sys.argv) > 1 else 30
SRC = "app/src/main/assets/dummy"
OUT = "firmware/esp32_dummy_ble/dummy_data.h"
sets = [("sit", "duduk (rileks)"), ("walk", "jalan di tempat (ada derau gerak)"), ("run", "lari (derau gerak berat)")]

def arr(name, ctype, vals, per=16):
    body = ",\n  ".join(", ".join(str(int(v)) for v in vals[i:i + per]) for i in range(0, len(vals), per))
    return f"static const {ctype} {name}[] PROGMEM = {{\n  {body}\n}};\n"

o = ["// DIBUAT OTOMATIS oleh tools/make_esp32_dummy_header.py - jangan diubah manual.",
     "// Sumber: dataset PhysioNet 'Pulse Transit Time PPG' v1.1.0 (ODbL 1.0), subjek 1; sudah diturunkan",
     "// ke ECG 250 Hz dan PPG 100 Hz. Bukan data dari sensor Anda; hanya untuk uji alur data.",
     "#pragma once", "#include <Arduino.h>", "",
     f"#define DUMMY_SECONDS {SEC}", f"#define DUMMY_ECG_N ({SEC} * 250)", f"#define DUMMY_PPG_N ({SEC} * 100)", ""]
for i, (act, desc) in enumerate(sets):
    e = np.loadtxt(f"{SRC}/ecg_ptt_s1_{act}.txt", dtype=int)[:SEC * 250]
    p = np.loadtxt(f"{SRC}/ppg_ptt_s1_{act}.txt", dtype=int, delimiter=",")[:SEC * 100]
    assert len(e) == SEC * 250 and len(p) == SEC * 100 and e.min() >= 0 and e.max() <= 4095
    assert p.min() >= 0 and p.max() < (1 << 18)
    o += [f"#if DUMMY_SET == {i}   // {desc}", f'#define DUMMY_NAME "PTT s1 {act}"',
          arr("DUMMY_ECG", "uint16_t", e), arr("DUMMY_IR", "uint32_t", p[:, 0]), arr("DUMMY_RED", "uint32_t", p[:, 1]), "#endif", ""]
open(OUT, "w").write("\n".join(o))
print("ok", OUT, SEC, "detik x 3 set")
