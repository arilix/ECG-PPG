#!/usr/bin/env python3
"""
Pipeline analisis ECG satu sadapan (AD8232 + ESP32) dan perbandingan dengan MIT-BIH.
Bukan alat medis. MIT-BIH direkam 2 sadapan 360 Hz (dipakai MLII); alat ini 1 sadapan 250 Hz dengan ADC 12 bit,
jadi hasilnya dibaca sebagai "mirip", bukan "setara".

Tahap:
  0. Muat MIT-BIH (wfdb), ambil MLII, resample 360 -> 250 Hz, peta label ke kelas AAMI (N, S, V, F).
  1. Validasi detektor puncak R pada MIT-BIH (sensitivitas / PPV, toleransi 150 ms).
  2. Latih pengklasifikasi detak (Random Forest dan MLP) pada DS1, uji pada DS2 (protokol antar-pasien de Chazal).
  3. Nilai kualitas rekaman alat (SQI per jendela 10 dtk), lalu bandingkan fitur sinyal alat vs MIT-BIH.
  4. Jalankan model hanya pada jendela yang lolos SQI.

Pemakaian:
  python ecg_pipeline.py --mitdb ~/ecg_logs/mitbih --rec ~/ecg_logs/sesi_X.csv --out ~/ecg_logs/hasil
"""
import argparse, json, os, sys, time
import numpy as np
from scipy import signal
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

FS = 250.0
DS1 = "101 106 108 109 112 114 115 116 118 119 122 124 201 203 205 207 208 209 215 220 223 230".split()
DS2 = "100 103 105 111 113 117 121 123 200 202 210 212 213 214 219 221 228 231 232 233 234".split()
AAMI = {"N": "N", "L": "N", "R": "N", "e": "N", "j": "N",
        "A": "S", "a": "S", "J": "S", "S": "S",
        "V": "V", "E": "V", "F": "F"}
CLASSES = ["N", "S", "V", "F"]
PRE, POST = 90, 110          # sampel sebelum/sesudah puncak R (0,36 dtk / 0,44 dtk)


# ---------- pra-pemrosesan ----------
def bandpass(x, lo=0.5, hi=40.0, fs=FS, order=3):
    sos = signal.butter(order, [lo, hi], btype="band", fs=fs, output="sos")
    return signal.sosfiltfilt(sos, x)


def notch50(x, fs=FS):
    b, a = signal.iirnotch(50.0, 30.0, fs)
    return signal.filtfilt(b, a, x)


def detect_r(x, fs=FS):
    """Detektor puncak R ala Pan-Tompkins (pita 5-15 Hz, turunan, kuadrat, integrasi 150 ms)."""
    sos = signal.butter(2, [5, 15], btype="band", fs=fs, output="sos")
    y = signal.sosfiltfilt(sos, x)
    d = np.gradient(y) ** 2
    w = int(0.15 * fs)
    m = np.convolve(d, np.ones(w) / w, mode="same")
    thr = 0.35 * np.percentile(m, 99)
    pk, _ = signal.find_peaks(m, height=thr, distance=int(0.25 * fs))
    out = []
    r = int(0.08 * fs)
    for p in pk:                                  # geser ke maksimum |sinyal| lokal
        a, b = max(0, p - r), min(len(x), p + r)
        out.append(a + int(np.argmax(np.abs(y[a:b]))))
    return np.unique(np.array(out, dtype=int))


def match(det, ref, tol):
    ref = np.asarray(ref); det = np.asarray(det)
    used = np.zeros(len(det), bool); tp = 0
    for r in ref:
        i = np.searchsorted(det, r)
        c = [j for j in (i - 1, i) if 0 <= j < len(det) and not used[j] and abs(det[j] - r) <= tol]
        if c:
            j = min(c, key=lambda j: abs(det[j] - r)); used[j] = True; tp += 1
    return tp, len(ref) - tp, len(det) - tp          # TP, FN, FP


# ---------- MIT-BIH ----------
def load_record(db, name):
    import wfdb
    rec = wfdb.rdrecord(os.path.join(db, name))
    ann = wfdb.rdann(os.path.join(db, name), "atr")
    ch = rec.sig_name.index("MLII") if "MLII" in rec.sig_name else 0
    x = rec.p_signal[:, ch].astype(float)
    fs = rec.fs
    x = signal.resample_poly(x, 25, 36)               # 360 -> 250 Hz
    idx = np.round(np.array(ann.sample) * FS / fs).astype(int)
    return x, idx, np.array(ann.symbol)


def beats_from_record(x, idx, sym):
    xf = bandpass(x)
    xf = (xf - np.median(xf)) / (np.percentile(xf, 95) - np.percentile(xf, 5) + 1e-9)
    keep = [i for i, s in enumerate(sym) if s in AAMI]
    pos = idx[keep]; lab = np.array([CLASSES.index(AAMI[sym[i]]) for i in keep])
    ok = (pos > PRE) & (pos < len(xf) - POST)
    pos, lab = pos[ok], lab[ok]
    rr = np.diff(pos) / FS
    pre = np.r_[np.nan, rr]; post = np.r_[rr, np.nan]
    loc = np.array([np.nanmean(rr[max(0, i - 10):i + 1]) if i > 0 else np.nan for i in range(len(pos))])
    keep2 = ~(np.isnan(pre) | np.isnan(post))
    wf = np.stack([xf[p - PRE:p + POST] for p in pos[keep2]])
    wf = wf[:, ::2]                                    # 100 titik
    rrf = np.c_[pre[keep2], post[keep2], loc[keep2], pre[keep2] / (loc[keep2] + 1e-9)]
    return np.c_[wf, rrf], lab[keep2]


def build_set(db, names, cache):
    if os.path.exists(cache):
        z = np.load(cache); return z["X"], z["y"], z["g"]
    X, y, g = [], [], []
    for n in names:
        x, idx, sym = load_record(db, n)
        f, l = beats_from_record(x, idx, sym)
        X.append(f); y.append(l); g += [n] * len(l)
        print(f"  rekaman {n}: {len(l)} detak", flush=True)
    X = np.vstack(X); y = np.concatenate(y); g = np.array(g)
    np.savez_compressed(cache, X=X, y=y, g=g)
    return X, y, g


def validate_detector(db, names, k=12):
    tp = fn = fp = 0
    for n in names[:k]:
        x, idx, sym = load_record(db, n)
        ref = idx[[s in AAMI or s in "/fQ" for s in sym]]
        det = detect_r(bandpass(x))
        a, b, c = match(det, np.sort(ref), int(0.15 * FS)); tp += a; fn += b; fp += c
    return dict(rekaman=names[:k], TP=tp, FN=fn, FP=fp,
                sensitivitas=tp / max(tp + fn, 1), PPV=tp / max(tp + fp, 1))


# ---------- sinyal alat ----------
def load_device(path):
    seq, raw, lo = [], [], []
    for l in open(path):
        if l[0] in "#[":
            continue
        p = l.strip().split(",")
        if len(p) >= 2:
            try:
                seq.append(int(p[0])); raw.append(int(p[1])); lo.append(len(p) > 2)
            except ValueError:
                pass
    return np.array(raw, float), np.array(lo)


def window_features(raw, lo, w=int(10 * FS)):
    """Fitur kualitas per jendela 10 dtk. Satuan: hitungan ADC 12-bit (0..4095 = 0..3,3 V)."""
    fr = np.fft.rfftfreq(w, 1 / FS); rows = []
    for i in range(len(raw) // w):
        s = raw[i * w:(i + 1) * w]; z = s == 0
        if (~z).sum() < 100:
            rows.append(dict(i=i, nol=1.0, lo=float(lo[i * w:(i + 1) * w].mean()), pita_ecg=0, p50=0, p100=0, sd=0, qrs=0, hr=np.nan, valid=False)); continue
        x = np.interp(np.arange(w), np.where(~z)[0], s[~z]); x = x - x.mean()
        P = np.abs(np.fft.rfft(x * np.hanning(w))) ** 2; t = P.sum() + 1e-9
        xf = bandpass(x); r = detect_r(xf)
        rr = np.diff(r) / FS
        hr = 60.0 / np.median(rr) if len(rr) > 3 else np.nan
        rr_ok = len(rr) > 3 and 0.3 < np.median(rr) < 1.5 and np.std(rr) / np.median(rr) < 0.35
        row = dict(i=i, nol=float(z.mean()), lo=float(lo[i * w:(i + 1) * w].mean()),
                   pita_ecg=float(P[(fr > 0.5) & (fr < 40)].sum() / t),
                   p50=float(P[(fr >= 48) & (fr <= 52)].sum() / t), p100=float(P[fr > 100].sum() / t),
                   sd=float(x.std()), qrs=int(len(r)), hr=float(hr))
        row["valid"] = bool(row["nol"] < 0.05 and row["lo"] < 0.2 and row["pita_ecg"] > 0.7 and row["p50"] < 0.1 and rr_ok)
        rows.append(row)
    return rows


def mitbih_reference(db, names, k=8):
    w = int(10 * FS); rows = []
    for n in names[:k]:
        x, _, _ = load_record(db, n)
        x = x[:w * 12]
        # skala ke hitungan ADC alat supaya fitur sebanding (mV -> 0,8 mV per hitungan, tengah 1860)
        raw = np.clip(np.round(x * 1000 / 0.8 + 1860), 0, 4095)
        rows += window_features(raw, np.zeros(len(raw), bool))
    return rows


def summarize(rows, key):
    v = np.array([r[key] for r in rows], float); v = v[~np.isnan(v)]
    return dict(median=float(np.median(v)), p10=float(np.percentile(v, 10)), p90=float(np.percentile(v, 90))) if len(v) else {}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mitdb", required=True); ap.add_argument("--rec", nargs="*", default=[]); ap.add_argument("--out", required=True)
    ap.add_argument("--skip-train", action="store_true")
    a = ap.parse_args()
    out = os.path.expanduser(a.out); os.makedirs(out, exist_ok=True)
    db = os.path.expanduser(a.mitdb); res = {"dibuat": time.strftime("%Y-%m-%d %H:%M")}

    print("[1] validasi detektor R pada MIT-BIH ..."); res["detektor_R"] = validate_detector(db, DS1 + DS2, 12)
    print(" ", {k: v for k, v in res["detektor_R"].items() if k != "rekaman"}, flush=True)

    if not a.skip_train:
        from sklearn.ensemble import RandomForestClassifier
        from sklearn.neural_network import MLPClassifier
        from sklearn.metrics import classification_report, confusion_matrix, f1_score
        from sklearn.preprocessing import StandardScaler
        from sklearn.pipeline import make_pipeline
        print("[2] membangun himpunan detak ...");
        Xtr, ytr, _ = build_set(db, DS1, os.path.join(out, "ds1.npz")); Xte, yte, _ = build_set(db, DS2, os.path.join(out, "ds2.npz"))
        res["jumlah_detak"] = dict(DS1={c: int((ytr == i).sum()) for i, c in enumerate(CLASSES)}, DS2={c: int((yte == i).sum()) for i, c in enumerate(CLASSES)})
        rng = np.random.default_rng(0)
        sel = np.concatenate([rng.choice(np.where(ytr == c)[0], min((ytr == c).sum(), 6000), replace=False) for c in range(4)])
        models = {"RandomForest": RandomForestClassifier(300, class_weight="balanced", n_jobs=-1, random_state=0),
                  "MLP": make_pipeline(StandardScaler(), MLPClassifier((128, 64), max_iter=120, early_stopping=True, random_state=0))}
        res["model"] = {}
        for name, m in models.items():
            t0 = time.time(); m.fit(Xtr[sel], ytr[sel]); p = m.predict(Xte)
            rep = classification_report(yte, p, labels=range(4), target_names=CLASSES, output_dict=True, zero_division=0)
            res["model"][name] = dict(akurasi=float((p == yte).mean()), f1_makro=float(f1_score(yte, p, average="macro", zero_division=0)),
                                      per_kelas={c: {k: float(rep[c][k]) for k in ("precision", "recall", "f1-score", "support")} for c in CLASSES},
                                      confusion=confusion_matrix(yte, p, labels=range(4)).tolist(), detik_latih=round(time.time() - t0, 1))
            print(" ", name, "akurasi %.3f F1 makro %.3f" % (res["model"][name]["akurasi"], res["model"][name]["f1_makro"]), flush=True)
        best = max(res["model"], key=lambda k: res["model"][k]["f1_makro"]); res["model_terbaik"] = best
        import pickle; pickle.dump(models[best], open(os.path.join(out, "model_detak.pkl"), "wb"))

    print("[3] referensi fitur MIT-BIH ..."); ref = mitbih_reference(db, DS2, 8)
    keys = ["nol", "lo", "pita_ecg", "p50", "p100", "sd", "qrs", "hr"]
    res["fitur_mitbih"] = {k: summarize(ref, k) for k in keys}; res["valid_mitbih"] = float(np.mean([r["valid"] for r in ref]))
    res["alat"] = {}
    for path in a.rec:
        path = os.path.expanduser(path); raw, lo = load_device(path); rows = window_features(raw, lo)
        nm = os.path.basename(path)
        res["alat"][nm] = dict(menit=len(raw) / FS / 60, jendela=len(rows), valid=int(sum(r["valid"] for r in rows)),
                               fraksi_valid=float(np.mean([r["valid"] for r in rows])) if rows else 0.0,
                               fitur={k: summarize(rows, k) for k in keys})
        print(" ", nm, "jendela valid:", res["alat"][nm]["valid"], "dari", len(rows), flush=True)
    res["tahap_perbandingan"] = {"1_ECG_vs_MITBIH": "dihitung (lihat 'alat' vs 'fitur_mitbih')",
                                 "2_PPG": "belum ada data PPG (MAX30102 belum direkam)", "3_fusi_ECG_PPG": "menunggu data PPG"}
    json.dump(res, open(os.path.join(out, "hasil.json"), "w"), indent=1, ensure_ascii=False)

    # ---- gambar ----
    if res["alat"]:
        nm = list(res["alat"])[-1]; raw, lo = load_device(os.path.expanduser(a.rec[-1]))
        x, _, _ = load_record(db, "100"); t = np.arange(1500) / FS
        fig, ax = plt.subplots(2, 1, figsize=(10, 5.5))
        ax[0].plot(t, x[5000:6500], lw=.8, color="#2a7f62"); ax[0].set_title("MIT-BIH rekaman 100 (MLII), 6 detik, 250 Hz"); ax[0].set_ylabel("mV")
        ax[1].plot(t, raw[len(raw) // 2:len(raw) // 2 + 1500], lw=.8, color="#c0392b"); ax[1].set_title("Alat ESP32 + AD8232 (mentah), 6 detik"); ax[1].set_ylabel("hitungan ADC"); ax[1].set_xlabel("detik")
        plt.tight_layout(); plt.savefig(os.path.join(out, "bandingan_sinyal.png"), dpi=110); plt.close()
        fig, ax = plt.subplots(1, 3, figsize=(11, 3.6))
        for j, (k, ttl) in enumerate((("nol", "Sampel nol"), ("p50", "Energi 50 Hz"), ("pita_ecg", "Energi pita ECG"))):
            ax[j].bar(["MIT-BIH", "Alat"], [res["fitur_mitbih"][k]["median"], res["alat"][nm]["fitur"][k]["median"]], color=["#2a7f62", "#c0392b"]); ax[j].set_title(ttl)
        plt.tight_layout(); plt.savefig(os.path.join(out, "bandingan_fitur.png"), dpi=110); plt.close()
    if "model" in res:
        cm = np.array(res["model"][res["model_terbaik"]]["confusion"]); cmn = cm / cm.sum(1, keepdims=True).clip(1)
        fig, ax = plt.subplots(figsize=(4.6, 4)); im = ax.imshow(cmn, cmap="Greens", vmin=0, vmax=1)
        ax.set_xticks(range(4)); ax.set_xticklabels(CLASSES); ax.set_yticks(range(4)); ax.set_yticklabels(CLASSES)
        for i in range(4):
            for j in range(4): ax.text(j, i, f"{cmn[i,j]:.2f}", ha="center", va="center", color="black")
        ax.set_xlabel("prediksi"); ax.set_ylabel("sebenarnya"); ax.set_title(f"{res['model_terbaik']} pada DS2 (dinormalisasi)")
        plt.tight_layout(); plt.savefig(os.path.join(out, "confusion.png"), dpi=110); plt.close()
    print("selesai ->", out)


if __name__ == "__main__":
    main()
