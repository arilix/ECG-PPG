#!/usr/bin/env python3
"""Latih pengklasifikasi bentuk detak ECG (Random Forest) pada MIT-BIH dengan alur yang SAMA dengan aplikasi.
Latih di DS1, uji di DS2 (antar-pasien). Keluaran: model JSON untuk aplikasi, metrik, templat detak normal, vektor uji paritas.
  python train_ecg.py --mitdb ~/ecg_logs/mitbih --out ~/ecg_logs/hasil/model
"""
import argparse, json, os, sys, time
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
import ml_common as mc
from ecg_pipeline import DS1, DS2, AAMI, load_record      # load_record: MLII, resample 360 -> 250 Hz

TOL = int(0.15 * mc.ECG_FS)


def beats_of_record(db, name):
    x, idx, sym = load_record(db, name)
    xn = mc.ecg_prepare(x)
    pk = mc.ecg_detect_r(x, xn)
    bi, F = mc.ecg_beat_features(xn, pk)
    ann_pos = np.array([p for p, s in zip(idx, sym) if s in AAMI]); ann_lab = np.array([mc.CLASSES.index(AAMI[s]) for s in sym if s in AAMI])
    y = np.full(len(bi), -1)
    if len(ann_pos):
        j = np.searchsorted(ann_pos, pk[bi])
        for k, p in enumerate(pk[bi]):
            c = [t for t in (j[k] - 1, j[k]) if 0 <= t < len(ann_pos) and abs(ann_pos[t] - p) <= TOL]
            if c: y[k] = ann_lab[min(c, key=lambda t: abs(ann_pos[t] - p))]
    # sensitivitas detektor: anotasi yang punya puncak terdeteksi
    hit = sum(1 for a in ann_pos if len(pk) and np.min(np.abs(pk - a)) <= TOL)
    return F, y, xn, pk, bi, (hit, len(ann_pos), len(pk))


def build(db, names):
    X, Y, G = [], [], []; hit = tot = npk = 0
    for n in names:
        F, y, *_ , st = beats_of_record(db, n)
        keep = y >= 0
        X.append(F[keep]); Y.append(y[keep]); G += [n] * int(keep.sum()); hit += st[0]; tot += st[1]; npk += st[2]
        print(f"  {n}: {int(keep.sum())} detak berlabel", flush=True)
    return np.vstack(X), np.concatenate(Y), np.array(G), (hit, tot, npk)


def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--mitdb", required=True); ap.add_argument("--out", required=True)
    ap.add_argument("--trees", type=int, default=60); ap.add_argument("--leaves", type=int, default=300)
    a = ap.parse_args(); out = os.path.expanduser(a.out); os.makedirs(out, exist_ok=True); db = os.path.expanduser(a.mitdb)
    from sklearn.ensemble import RandomForestClassifier
    from sklearn.metrics import classification_report, confusion_matrix, f1_score

    cache = os.path.join(out, "ecg_beats.npz")
    if os.path.exists(cache):
        z = np.load(cache, allow_pickle=True); Xtr, ytr, Xte, yte, det = z["Xtr"], z["ytr"], z["Xte"], z["yte"], z["det"]
    else:
        print("DS1 ..."); Xtr, ytr, _, d1 = build(db, DS1); print("DS2 ..."); Xte, yte, _, d2 = build(db, DS2)
        det = np.array([d1[0] + d2[0], d1[1] + d2[1], d1[2] + d2[2]]); np.savez_compressed(cache, Xtr=Xtr, ytr=ytr, Xte=Xte, yte=yte, det=det)
    print("detak DS1", np.bincount(ytr, minlength=4), "DS2", np.bincount(yte, minlength=4))

    rng = np.random.default_rng(0)
    sel = np.concatenate([rng.choice(np.where(ytr == c)[0], min((ytr == c).sum(), 8000), replace=False) for c in range(4)])
    rf = RandomForestClassifier(a.trees, max_leaf_nodes=a.leaves, min_samples_leaf=3, class_weight="balanced_subsample", n_jobs=-1, random_state=0)
    t0 = time.time(); rf.fit(Xtr[sel], ytr[sel]); p = rf.predict(Xte)
    rep = classification_report(yte, p, labels=range(4), target_names=mc.CLASSES, output_dict=True, zero_division=0)
    cm = confusion_matrix(yte, p, labels=range(4))
    metrics = {"data": "MIT-BIH Arrhythmia Database, MLII, 360->250 Hz", "protokol": "latih DS1 (22 rekaman), uji DS2 (21 rekaman), antar-pasien",
               "pohon": a.trees, "daun_maks": a.leaves, "akurasi": float((p == yte).mean()), "f1_makro": float(f1_score(yte, p, average="macro", zero_division=0)),
               "per_kelas": {c: {k: float(rep[c][k]) for k in ("precision", "recall", "f1-score", "support")} for c in mc.CLASSES},
               "confusion": cm.tolist(), "detektor_R": {"anotasi_terdeteksi": int(det[0]), "anotasi_total": int(det[1]), "sensitivitas": float(det[0] / det[1]), "puncak_total": int(det[2])},
               "detik_latih": round(time.time() - t0, 1)}
    print("akurasi %.3f F1 makro %.3f sens detektor %.3f" % (metrics["akurasi"], metrics["f1_makro"], metrics["detektor_R"]["sensitivitas"]))
    for c in mc.CLASSES: print(" ", c, {k: round(v, 3) for k, v in metrics["per_kelas"][c].items()})

    # templat detak normal (median 50 titik, N di DS2) untuk perbandingan di aplikasi
    tpl = np.median(Xte[yte == 0][:, :50], axis=0)
    forest = mc.export_forest(rf)
    for t in forest["trees"]:                              # hemat ukuran: nilai hanya untuk daun
        t["v"] = [row if l == -1 else [] for row, l in zip(t["v"], t["l"])]
    model = {"fitur": 54, "kelas": mc.CLASSES, "hutan": forest, "templat_normal": [round(float(v), 4) for v in tpl]}
    json.dump(model, open(os.path.join(out, "ecg_forest.json"), "w"), separators=(",", ":"))
    json.dump(metrics, open(os.path.join(out, "ecg_metrics.json"), "w"), indent=1)
    print("ukuran ecg_forest.json: %.2f MB" % (os.path.getsize(os.path.join(out, "ecg_forest.json")) / 1e6))

    # vektor uji paritas: 40 detak acak dari DS2
    gi = rng.choice(len(Xte), 40, replace=False); pr = rf.predict_proba(Xte[gi])
    json.dump({"X": [[float(v) for v in r] for r in Xte[gi]], "proba": [[float(v) for v in r] for r in pr]}, open(os.path.join(out, "ecg_golden.json"), "w"))

    # cuplikan 30 dtk rekaman 100 untuk uji paritas alur penuh (puncak + kelas)
    x, idx, sym = load_record(db, "100"); seg = x[250 * 60:250 * 90]
    xn = mc.ecg_prepare(seg); pk = mc.ecg_detect_r(seg, xn); bi, F = mc.ecg_beat_features(xn, pk); cls = rf.predict(F)
    json.dump({"fs": 250, "x": [round(float(v), 5) for v in seg], "puncak": [int(v) for v in pk], "indeks_detak": [int(v) for v in bi], "kelas": [int(v) for v in cls]},
              open(os.path.join(out, "ecg_pipeline_golden.json"), "w"), separators=(",", ":"))
    print("selesai ->", out)


if __name__ == "__main__":
    main()
