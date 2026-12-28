#!/usr/bin/env python3
"""Catat ECG dari Serial ESP32 ke berkas CSV (cadangan di komputer) selama berjam-jam.

  python3 tools/log_serial.py /dev/ttyUSB0                 # tanpa batas waktu, Ctrl+C untuk berhenti
  python3 tools/log_serial.py /dev/ttyUSB0 --hours 2.5 -o sesi.csv

Mengirim 'C' ke ESP32 agar mencetak setiap sampel "seq,raw[,L]" (250 Hz, seq = nomor sampel sejak boot).
Tiap 10 detik disisipkan baris "#T,<waktu-komputer ISO>,<seq terakhir>" untuk menyelaraskan waktu.
Bila kabel USB terlepas, skrip menyambung ulang sendiri. Butuh: pip install pyserial
"""
import argparse, datetime, sys, time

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
    print(f"Menulis ke {a.out}. Ctrl+C untuk berhenti.")
    with open(a.out, "a", buffering=1) as f:
        f.write(f"#START,{datetime.datetime.now().isoformat(timespec='seconds')},fs=250,adc=ADS1115 0.125mV/count\n")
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
                        f.write(t + "\n"); lines += 1
                        if t[0].isdigit():
                            last_seq = t.split(",")[0]
                        if time.time() - last_t >= 10:
                            last_t = time.time()
                            f.write(f"#T,{datetime.datetime.now().isoformat(timespec='seconds')},{last_seq}\n")
                            print(f"\r{lines} baris, sampel terakhir {last_seq}   ", end="", flush=True)
            except serial.SerialException as e:
                print(f"\nPort bermasalah ({e}); mencoba lagi 3 detik...")
                f.write(f"#GAP,{datetime.datetime.now().isoformat(timespec='seconds')}\n")
                time.sleep(3)
            except KeyboardInterrupt:
                break
    print(f"\nSelesai: {lines} baris di {a.out}")


if __name__ == "__main__":
    main()
