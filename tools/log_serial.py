#!/usr/bin/env python3
"""Catat ECG dan PPG dari Serial ESP32 ke berkas CSV (cadangan di komputer) selama berjam-jam.

  python3 tools/log_serial.py /dev/ttyUSB0                 # tanpa batas waktu, Ctrl+C untuk berhenti
  python3 tools/log_serial.py /dev/ttyUSB0 --hours 2.5 -o sesi.csv

Mengirim 'C' ke ESP32 agar mencetak setiap sampel ECG "seq,raw[,L]" (250 Hz, seq = nomor sampel sejak boot)
dan sampel PPG "P,seq,ir,red" (100 Hz). ECG disimpan di berkas -o, PPG di berkas sejenis berakhiran _ppg.csv.
Tiap 10 detik disisipkan baris "#T,<waktu-komputer ISO>,<seq terakhir>" untuk menyelaraskan waktu.
Bila kabel USB terlepas, skrip menyambung ulang sendiri. Butuh: pip install pyserial
"""
import argparse, datetime, os, sys, time

try:
    import serial
except ImportError:
    sys.exit("Pasang dulu: pip install pyserial")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("port")
    ap.add_argument("-b", "--baud", type=int, default=115200)
    ap.add_argument("-o", "--out", default=datetime.datetime.now().strftime("ecg_%Y%m%d_%H%M%S.csv"))
    ap.add_argument("--hours", type=float, default=0, help="0 = tanpa batas")
    a = ap.parse_args()
    end = time.time() + a.hours * 3600 if a.hours else None
    last_seq, lines, last_t, last_flush = "", 0, 0.0, time.time()
    ppg_path = os.path.splitext(a.out)[0] + "_ppg.csv"
    print(f"Menulis ECG ke {a.out} dan PPG ke {ppg_path}. Ctrl+C untuk berhenti.")
    ppg_lines = 0
    with open(a.out, "a", buffering=1) as f, open(ppg_path, "a", buffering=1) as fp:
        now0 = datetime.datetime.now().isoformat(timespec="seconds")
        f.write(f"#START,{now0},fs=250,adc=ADC bawaan ESP32 12 bit (0..4095 = 0..3,3 V)\n")
        fp.write(f"#START,{now0},fs=100,MAX30102 IR/Red 18 bit\nseq,ir,red\n")
        while end is None or time.time() < end:
            try:
                with serial.Serial(a.port, a.baud, timeout=1) as s:
                    time.sleep(3)              # ESP32 reset saat port dibuka (DTR)
                    s.reset_input_buffer()
                    s.write(b"C")
                    while end is None or time.time() < end:
                        raw = s.readline()
                        if not raw:
                            continue
                        t = raw.decode("ascii", "ignore").strip()
                        if not t or t.startswith("[") or t.startswith("#CSV"):
                            continue           # abaikan teks status
                        if t.startswith("P,"):
                            fp.write(t[2:] + "\n"); ppg_lines += 1
                            continue
                        f.write(t + "\n"); lines += 1
                        if t[0].isdigit():
                            last_seq = t.split(",")[0]
                        if time.time() - last_t >= 10:
                            last_t = time.time()
                            ts = datetime.datetime.now().isoformat(timespec="seconds")
                            f.write(f"#T,{ts},{last_seq}\n"); fp.write(f"#T,{ts}\n")
                            print(f"\rECG {lines} baris (terakhir {last_seq}), PPG {ppg_lines} baris   ", end="", flush=True)
            except serial.SerialException as e:
                print(f"\nPort bermasalah ({e}); mencoba lagi 3 detik...")
                g = datetime.datetime.now().isoformat(timespec="seconds"); f.write(f"#GAP,{g}\n"); fp.write(f"#GAP,{g}\n")
                time.sleep(3)
            except KeyboardInterrupt:
                break
    print(f"\nSelesai: ECG {lines} baris di {a.out}, PPG {ppg_lines} baris di {ppg_path}")


if __name__ == "__main__":
    main()
