#!/usr/bin/env python3
"""Latih pengklasifikasi bentuk denyut PPG (Random Forest: denyut baik vs artefak) pada BIDMC, alur sama dengan aplikasi.
Label denyut baik: puncak PPG jatuh 80-550 ms setelah puncak R ECG (rekaman bersamaan di BIDMC) dan hanya satu puncak per detak.
Label buruk: puncak yang tidak memenuhi itu, ditambah artefak sintetis (derau, gigi gergaji, gerakan).
Latih rekaman 1-36, uji rekaman 37-53 (per rekaman). Juga mengukur kesalahan BPM PPG terhadap BPM dari ECG dan kesesuaian fusi ECG+PPG.
  python train_ppg.py --bidmc ~/ecg_logs/bidmc --out ~/ecg_logs/hasil/model
"""
import argparse, json, os, sys, time
import numpy as np
from scipy import signal
sys.path.insert(0, os.path.dirname(__file__))
import ml_common as mc


def load(db, n):
    import wfdb
    r = wfdb.rdrecord(os.path.join(db, f"bidmc{n:02d}"))
    names = [s.strip(",") for s in r.sig_name]
    ppg = r.p_signal[:, names.index("PLETH")]; ecg = r.p_signal[:, names.index("II")]
    ppg = signal.resample_poly(ppg, 4, 5)                       # 125 -> 100 Hz
    ecg = signal.resample_poly(ecg, 2, 1)                       # 125 -> 250 Hz
    return ppg, ecg


def label_peaks(ppk, rpk):
    """ppk dalam sampel 100 Hz, rpk dalam sampel 250 Hz. 1 = denyut baik."""
    t = ppk / mc.PPG_FS; r = rpk / mc.ECG_FS; lab = np.zeros(len(ppk), int); used = set()
    for i, ti in enumerate(t):
        j = np.searchsorted(r, ti) - 1
        if j < 0: continue
        d = ti - r[j]
        if 0.08 <= d <= 0.55 and j not in used:
            lab[i] = 1; used.add(j)
    return lab


def synth(rng, kind, n=6000):
    t = np.arange(n) / mc.PPG_FS
    if kind == "derau": x = rng.normal(0, 1, n)
    elif kind == "jalan_acak": x = np.cumsum(rng.normal(0, 1, n))
    elif kind == "gigi_gergaji":                                  # osilasi relaksasi: naik eksponensial lalu jatuh (seperti artefak ECG alat)
        f = rng.uniform(1.5, 8.0); ph = (t * f) % 1.0; x = 1 - np.exp(-4 * ph) + rng.normal(0, 0.05, n)
    elif kind == "kotak": x = np.sign(np.sin(2 * np.pi * rng.uniform(0.5, 6) * t)) + rng.normal(0, 0.1, n)
    else: x = rng.normal(0, 1, n)
    return x * rng.uniform(0.5, 50)


def features_for(x):
    xn = mc.ppg_prepare(x); pk = mc.ppg_detect(xn); bi, F = mc.ppg_beat_features(xn, pk)
    return xn, pk, bi, F


def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--bidmc", required=True); ap.add_argument("--device-ppg", default=None, help="CSV PPG alat (seq,ir,red) untuk adaptasi sensor MAX30102"); ap.add_argument("--out", required=True)
    ap.add_argument("--trees", type=int, default=60); ap.add_argument("--leaves", type=int, default=300)
    a = ap.parse_args(); db = os.path.expanduser(a.bidmc); out = os.path.expanduser(a.out); os.makedirs(out, exist_ok=True)
    from sklearn.ensemble import RandomForestClassifier
    from sklearn.metrics import classification_report, confusion_matrix
    rng = np.random.default_rng(0)
    recs = [n for n in range(1, 54) if os.path.exists(os.path.join(db, f"bidmc{n:02d}.dat"))]
    print("rekaman tersedia:", len(recs))
    tr = [n for n in recs if n <= 36]; te = [n for n in recs if n > 36]
    Xs = {"tr": [], "te": []}; Ys = {"tr": [], "te": []}; hr_rows = []; good_pulses = []
    for n in recs:
        split = "tr" if n in tr else "te"
        ppg, ecg = load(db, n)
        # bagi jadi potongan 60 dtk agar normalisasi sama dengan pemakaian
        for s in range(0, len(ppg) - 6000 + 1, 6000):
            x = ppg[s:s + 6000]; e = ecg[s * 5 // 2:s * 5 // 2 + 15000]
            xn, pk, bi, F = features_for(x)
            en = mc.ecg_prepare(e); rpk = mc.ecg_detect_r(e, en)
            lab = label_peaks(pk, rpk)
            Xs[split].append(F); Ys[split].append(lab[bi])
            if split == "te": hr_rows.append((n, s, pk, bi, lab, rpk))
            if split == "tr": good_pulses.append(F[lab[bi] == 1][:, :50])
    # artefak sintetis
    for split, k in (("tr", 40), ("te", 12)):
        for kind in ("derau", "jalan_acak", "gigi_gergaji", "kotak"):
            for _ in range(k):
                xn, pk, bi, F = features_for(synth(rng, kind))
                if len(F): Xs[split].append(F); Ys[split].append(np.zeros(len(F), int))
    dev_metrics = None; dev_test = None; tpl_dev = None
    if a.device_ppg:
        ir = np.array([float(l.split(",")[1]) for l in open(os.path.expanduser(a.device_ppg)) if l[0] not in "#s" and l.count(",") >= 2])
        cut = int(len(ir) * 0.6) // 6000 * 6000; tr_ir, te_ir = -ir[:cut], -ir[cut:]            # polaritas dibalik (MAX30102: reflektansi turun saat darah naik)
        def dev_feats(sig, tag):
            Fa, La = [], []
            for s in range(0, len(sig) - 6000 + 1, 6000):
                xn_, pk_, bi_, F_ = features_for(sig[s:s + 6000]); Fa.append(F_); La.append(np.ones(len(F_), int))
            return np.vstack(Fa), np.concatenate(La)
        def corrupt(sig, rg):                                         # rusak: derau, gerakan besar, atau gigi gergaji; semua puncak = artefak
            Fa = []
            for s in range(0, len(sig) - 6000 + 1, 6000):
                x_ = sig[s:s + 6000].copy(); sd_ = x_.std(); tt = np.arange(6000) / 100; k = rg.integers(0, 3)
                if k == 0: x_ = x_ + rg.normal(0, 3 * sd_, 6000)
                elif k == 1: x_ = x_ + 8 * sd_ * np.sin(2 * np.pi * rg.uniform(0.2, 2.5) * tt + rg.uniform(0, 6)) * (rg.random(6000) > 0.2)
                else: x_ = x_ * 0 + sd_ * (1 - np.exp(-4 * ((tt * rg.uniform(2, 8)) % 1.0)))
                Fb = features_for(x_)[3]
                if len(Fb): Fa.append(Fb)
            return np.vstack(Fa)
        rg = np.random.default_rng(1)
        Fp, Lp = dev_feats(tr_ir, "tr"); Fn = np.vstack([corrupt(tr_ir, rg) for _ in range(3)])
        Fpt, Lpt = dev_feats(te_ir, "te"); Fnt = np.vstack([corrupt(te_ir, rg) for _ in range(2)])
        Xs["tr"] += [Fp, Fn]; Ys["tr"] += [Lp, np.zeros(len(Fn), int)]
        Xs["te"] += [Fpt, Fnt]; Ys["te"] += [Lpt, np.zeros(len(Fnt), int)]
        dev_test = (len(Fpt), len(Fnt)); print("alat: latih positif", len(Fp), "negatif", len(Fn), "| uji positif", len(Fpt), "negatif", len(Fnt))
        tpl_dev = np.median(Fp[:, :50], axis=0)
    Xtr = np.vstack(Xs["tr"]); ytr = np.concatenate(Ys["tr"]); Xte = np.vstack(Xs["te"]); yte = np.concatenate(Ys["te"])
    print("denyut latih", len(ytr), "baik", int(ytr.sum()), "| uji", len(yte), "baik", int(yte.sum()))
    rf = RandomForestClassifier(a.trees, max_leaf_nodes=a.leaves, min_samples_leaf=3, class_weight="balanced_subsample", n_jobs=-1, random_state=0)
    rf.fit(Xtr, ytr); p = rf.predict(Xte)
    if dev_test:                                                   # metrik khusus bagian alat (uji = 40% terakhir rekaman, tidak dilatih)
        nb = len(yte) - dev_test[0] - dev_test[1]; sl = slice(nb, len(yte)); yd, pd_ = yte[sl], p[sl]
        dev_metrics = {"denyut_uji_positif": int(dev_test[0]), "recall_baik": float(((pd_ == 1) & (yd == 1)).sum() / max((yd == 1).sum(), 1)),
                       "negatif_ditolak": float(((pd_ == 0) & (yd == 0)).sum() / max((yd == 0).sum(), 1)),
                       "catatan": "satu sesi, satu orang; uji = menit terakhir rekaman yang sama (tidak ikut dilatih)"}
        print("alat (uji):", dev_metrics)
    rep = classification_report(yte, p, target_names=["artefak", "baik"], output_dict=True, zero_division=0)
    cm = confusion_matrix(yte, p, labels=[0, 1])
    print("akurasi %.3f  baik: P %.3f R %.3f | artefak: P %.3f R %.3f" % ((p == yte).mean(), rep["baik"]["precision"], rep["baik"]["recall"], rep["artefak"]["precision"], rep["artefak"]["recall"]))

    # BPM PPG (dari denyut yang diklasifikasi baik) vs BPM ECG, jendela 10 dtk, rekaman uji
    err = []; agree = 0; tot = 0
    for n, s, pk, bi, lab, rpk in hr_rows:
        cls = rf.predict(features_for_cached := None) if False else None
    ppg_hr, ecg_hr = [], []
    for n in te:
        ppg, ecg = load(db, n)
        for s in range(0, len(ppg) - 6000 + 1, 6000):
            x = ppg[s:s + 6000]; e = ecg[s * 5 // 2:s * 5 // 2 + 15000]
            xn, pk, bi, F = features_for(x); good = rf.predict(F) == 1 if len(F) else np.array([], bool)
            rpk = mc.ecg_detect_r(e, mc.ecg_prepare(e)); cl = good.astype(int)
            for w in range(0, 6000 - 1000 + 1, 1000):
                rr = mc.ppg_good_intervals(pk, bi, cl, w, 1000); r = rpk[(rpk >= w * 5 // 2) & (rpk < (w + 1000) * 5 // 2)]
                if len(rr) >= 3 and len(r) >= 4:
                    hp = 60 / np.median(rr); he = 60 / (np.median(np.diff(r)) / mc.ECG_FS)
                    ppg_hr.append(hp); ecg_hr.append(he)
    ppg_hr = np.array(ppg_hr); ecg_hr = np.array(ecg_hr); d = ppg_hr - ecg_hr
    fusi = {"jendela": int(len(d)), "MAE_bpm": float(np.mean(np.abs(d))), "median_selisih_bpm": float(np.median(d)),
            "sesuai_dalam_5_bpm": float(np.mean(np.abs(d) <= 5)), "korelasi": float(np.corrcoef(ppg_hr, ecg_hr)[0, 1])}
    print("BPM PPG vs ECG (rekaman uji): MAE %.2f bpm, dalam 5 bpm %.0f%%, r=%.3f (n=%d)" % (fusi["MAE_bpm"], fusi["sesuai_dalam_5_bpm"] * 100, fusi["korelasi"], fusi["jendela"]))

    tpl = np.median(np.vstack(good_pulses), axis=0)
    forest = mc.export_forest(rf)
    for t in forest["trees"]: t["v"] = [row if l == -1 else [] for row, l in zip(t["v"], t["l"])]
    json.dump({"fitur": 54, "kelas": ["artefak", "baik"], "hutan": forest, "templat_denyut": [round(float(v), 4) for v in tpl], "templat_alat": None if tpl_dev is None else [round(float(v), 4) for v in tpl_dev]}, open(os.path.join(out, "ppg_forest.json"), "w"), separators=(",", ":"))
    metrics = {"data": "BIDMC PPG and Respiration Dataset, PLETH+II, 125 Hz -> 100 Hz", "protokol": "latih rekaman 1-36 + artefak sintetis, uji rekaman 37-53 per rekaman",
               "pohon": a.trees, "akurasi": float((p == yte).mean()), "per_kelas": {k: {m: float(rep[k][m]) for m in ("precision", "recall", "f1-score", "support")} for k in ("artefak", "baik")},
               "confusion": cm.tolist(), "fusi_bpm_ppg_vs_ecg": fusi, "alat_max30102": dev_metrics,
               "catatan_label": "denyut baik = puncak PPG 80-550 ms setelah R ECG; artefak = puncak tak cocok + sintetis (derau, jalan acak, gigi gergaji, kotak)"}
    json.dump(metrics, open(os.path.join(out, "ppg_metrics.json"), "w"), indent=1)
    gi = rng.choice(len(Xte), 40, replace=False)
    json.dump({"X": [[float(v) for v in r] for r in Xte[gi]], "proba": [[float(v) for v in r] for r in rf.predict_proba(Xte[gi])]}, open(os.path.join(out, "ppg_golden.json"), "w"))
    ppg, ecg = load(db, te[0]); seg = ppg[6000:9000]; xn, pk, bi, F = features_for(seg); cls = rf.predict(F)
    json.dump({"fs": 100, "x": [round(float(v), 5) for v in seg], "puncak": [int(v) for v in pk], "indeks_denyut": [int(v) for v in bi], "kelas": [int(v) for v in cls]},
              open(os.path.join(out, "ppg_pipeline_golden.json"), "w"), separators=(",", ":"))
    print("ukuran ppg_forest.json: %.2f MB" % (os.path.getsize(os.path.join(out, "ppg_forest.json")) / 1e6)); print("selesai ->", out)


if __name__ == "__main__":
    main()
