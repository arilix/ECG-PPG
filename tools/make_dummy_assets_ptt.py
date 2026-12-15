#!/usr/bin/env python3
"""Buat aset dummy dari dataset PhysioNet "Pulse Transit Time PPG" v1.1.0 (CSV).

Pemakaian:
  python3 tools/make_dummy_assets_ptt.py <folder csv dataset> <folder_output> [subjek=1]

Hasil per aktivitas (sit/walk/run), satu rekaman utuh per berkas:
  ecg_ptt_s<N>_<aktivitas>.txt  : 1 kolom, 250 Hz, skala ADC AD8232 (0-4095)
  ppg_ptt_s<N>_<aktivitas>.txt  : "ir,red", 100 Hz, skala MAX30102
Berbeda dengan BIDMC, kedua kanal PPG ASLI (MAX30101): pleth_2 = IR 880 nm, pleth_1 = Red 660 nm
(ujung jari distal). Penetapan ini mengikuti bagian "Data Description" README dataset dan didukung
data (rasio AC/DC Red:IR ~0,4-0,55, sesuai SpO2 sehat); bagian lain README menyebut sebaliknya.
Skala amplitudo dinormalkan untuk tampilan; rasio Red:IR TIDAK dipertahankan, jadi bukan untuk SpO2.
"""
import sys
import numpy as np
from scipy.signal import butter, filtfilt, decimate

SECONDS, START_S, FS = 90, 20, 500

def hp(x, fc, fs, order=2):
    b, a = butter(order, fc / (fs / 2), "high")
    return filtfilt(b, a, x)

def make(csv_path, out_ecg, out_ppg):
    d = np.genfromtxt(csv_path, delimiter=",", skip_header=1, usecols=range(1, 9))
    n0, n1 = START_S * FS, (START_S + SECONDS) * FS
    d = d[n0:n1]
    ecg, peaks, red, ir = d[:, 0], d[:, 1], d[:, 2], d[:, 3]
    # ECG: high-pass 0.5 Hz (seperti AD8232), skala agar tinggi R median ~ +500 di atas 2000 (seperti MIT-BIH dummy)
    e = hp(ecg - np.median(ecg), 0.5, FS)
    r = np.median(e[peaks > 0])
    e = decimate(e, 2, zero_phase=True)                   # 500 -> 250 Hz
    adc = np.clip(np.round(2000 + e / max(r, 1e-9) * 500), 0, 4095).astype(int)
    np.savetxt(out_ecg, adc, fmt="%d")
    # PPG: buang baseline lambat (0.3 Hz), turunkan 500 -> 100 Hz, skala ke rentang MAX30102
    def ppg(x, base, span):
        h = hp(x - x.mean(), 0.3, FS)
        h = decimate(h, 5, zero_phase=True)
        s = np.percentile(h, 90) - np.percentile(h, 10)
        return np.round(base + h / max(s, 1e-9) * span).astype(int)
    pir, pred = ppg(ir, 60000, 15000), ppg(red, 45000, 9000)
    np.savetxt(out_ppg, np.stack([pir, pred], 1), fmt="%d", delimiter=",")
    return len(adc), len(pir), int(len(peaks[peaks > 0]) / SECONDS * 60)

if __name__ == "__main__":
    src, out = sys.argv[1], sys.argv[2]
    s = sys.argv[3] if len(sys.argv) > 3 else "1"
    for act in ("sit", "walk", "run"):
        ne, npp, hr = make(f"{src}/s{s}_{act}.csv", f"{out}/ecg_ptt_s{s}_{act}.txt", f"{out}/ppg_ptt_s{s}_{act}.txt")
        print(f"s{s}_{act}: ECG {ne} sampel, PPG {npp} sampel, HR anotasi ~{hr} BPM")
