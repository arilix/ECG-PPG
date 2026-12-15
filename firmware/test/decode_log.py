#!/usr/bin/env python3
"""Periksa log Serial Monitor (SERIAL_PRINT_HEX 1): decode paket ECG/PPG, cek nomor urut dan timestamp.

Pemakaian: python3 firmware/test/decode_log.py log_serial.txt
Baris yang dibaca:  "ECG 04 03 ..." dan "PPG 00 00 ..." (hex per byte). Paket hilang = nomor urut melompat.
"""
import sys, struct

def dec_ecg(b):
    seq, t = struct.unpack_from("<II", b); return seq, t, list(struct.unpack_from("<25H", b, 8))
def dec_ppg(b):
    seq, t = struct.unpack_from("<II", b)
    s = [int.from_bytes(b[8 + i * 3: 11 + i * 3], "little") for i in range(20)]
    return seq, t, s[0::2], s[1::2]

last = {"ECG": None, "PPG": None}; step = {"ECG": 25, "PPG": 10}; us = {"ECG": 4000, "PPG": 10000}
n = {"ECG": 0, "PPG": 0}; gaps = {"ECG": 0, "PPG": 0}; bad = 0
for line in open(sys.argv[1]):
    p = line.split()
    if len(p) < 3 or p[0] not in ("ECG", "PPG"): continue
    try: b = bytes(int(x, 16) for x in p[1:])
    except ValueError: bad += 1; continue
    k = p[0]
    if len(b) != (58 if k == "ECG" else 68): bad += 1; continue
    seq, t = struct.unpack_from("<II", b)
    if t != seq * us[k]: print(f"{k}: timestamp {t} != seq*{us[k]} (seq {seq})")
    if last[k] is not None and seq != last[k] + step[k]:
        gaps[k] += 1; print(f"{k}: celah, seq {last[k]} -> {seq} ({(seq - last[k]) // step[k] - 1} paket hilang)")
    last[k] = seq; n[k] += 1
print(f"ECG {n['ECG']} paket, celah {gaps['ECG']}; PPG {n['PPG']} paket, celah {gaps['PPG']}; baris rusak {bad}")
