"""
Alur pemrosesan sinyal yang dipakai BERSAMA oleh pelatihan (Python) dan aplikasi Android (Kotlin).
Setiap fungsi di sini punya padanan persis di app/src/main/java/com/example/myapplication/ml/ (Kotlin);
perubahan di sini harus diikuti di sana, dan uji paritas (ParityTest) harus tetap lolos.
Bukan alat medis.
"""
import numpy as np
from scipy import signal

ECG_FS = 250
PPG_FS = 100
BEAT_PRE, BEAT_POST, BEAT_STEP = 90, 110, 4       # ECG: 0,36 dtk sebelum dan 0,44 dtk sesudah R, tiap 4 sampel -> 50 titik
PPG_PRE, PPG_POST = 25, 45                       # PPG: 0,25 dtk sebelum dan 0,45 dtk sesudah puncak, diinterpolasi linier ke 50 titik
CLASSES = ["N", "S", "V", "F"]


def sos_ecg_bp():  return signal.butter(3, [0.5, 40.0], btype="band", fs=ECG_FS, output="sos")
def sos_ecg_qrs(): return signal.butter(2, [5.0, 15.0], btype="band", fs=ECG_FS, output="sos")
def sos_ppg_bp():  return signal.butter(3, [0.5, 5.0], btype="band", fs=PPG_FS, output="sos")


def zp_filter(x, sos, padlen):
    """Filter dua arah tanpa pergeseran fase: perpanjangan ganjil di kedua ujung, keadaan awal nol."""
    x = np.asarray(x, float)
    padlen = min(padlen, len(x) - 1)
    head = 2 * x[0] - x[padlen:0:-1]
    tail = 2 * x[-1] - x[-2:-padlen - 2:-1]
    ext = np.concatenate([head, x, tail])
    y = signal.sosfilt(sos, ext)
    y = signal.sosfilt(sos, y[::-1])[::-1]
    return y[padlen:len(y) - padlen]


def percentile(x, q):
    """Persentil interpolasi linier (sama dengan numpy default)."""
    return float(np.percentile(x, q))


def moving_mean(x, w):
    """Rata-rata bergerak berpusat jendela w (ganjil), batas diisi nol, dibagi w."""
    h = (w - 1) // 2
    c = np.concatenate([[0.0], np.cumsum(x)])
    n = len(x)
    i = np.arange(n)
    lo = np.clip(i - h, 0, n); hi = np.clip(i + h + 1, 0, n)
    return (c[hi] - c[lo]) / w


def find_peaks_nms(x, height, distance):
    """Maksimum lokal (x[i-1] < x[i] >= x[i+1]) dengan x[i] >= height, lalu penindasan non-maksimum
    berurutan dari yang tertinggi (jarak minimum 'distance' sampel)."""
    x = np.asarray(x, float)
    n = len(x)
    if n < 3: return np.array([], int)
    c = np.where((x[1:-1] > x[:-2]) & (x[1:-1] >= x[2:]) & (x[1:-1] >= height))[0] + 1
    order = c[np.lexsort((c, -x[c]))]
    blocked = np.zeros(n, bool); out = []
    for p in order:
        if blocked[p]: continue
        out.append(p)
        blocked[max(0, p - distance + 1):min(n, p + distance)] = True
    return np.array(sorted(out), int)


# ---------------- ECG ----------------
def ecg_prepare(x):
    """x: ECG mentah (hitungan ADC atau mV), tanpa NaN. Mengembalikan sinyal ter-filter dan ternormalisasi."""
    xf = zp_filter(x, sos_ecg_bp(), 3 * ECG_FS)
    return (xf - np.median(xf)) / (percentile(xf, 95) - percentile(xf, 5) + 1e-9)


def ecg_detect_r(x, xn):
    """Puncak R: pita 5-15 Hz -> turunan -> kuadrat -> rata-rata 37 sampel -> puncak -> geser ke |xn| maks (+-20)."""
    y = zp_filter(x, sos_ecg_qrs(), 3 * ECG_FS)
    d = np.gradient(y)
    m = moving_mean(d * d, 37)
    thr = 0.35 * percentile(m, 99)
    pk = find_peaks_nms(m, thr, 62)
    out = []
    n = len(xn)
    for p in pk:
        a, b = max(0, p - 20), min(n, p + 20)
        out.append(a + int(np.argmax(np.abs(xn[a:b]))))
    return np.unique(np.array(out, int))


def ecg_beat_features(xn, pk):
    """Fitur tiap detak: 50 titik bentuk gelombang + selang RR sebelum/sesudah, rata-rata lokal, rasio.
    Mengembalikan (indeks detak ke-i pada pk, matriks fitur float32)."""
    n = len(xn); idx = []; rows = []
    rr = np.diff(pk) / ECG_FS                     # rr[i-1] = selang sebelum detak i
    for i in range(1, len(pk) - 1):
        p = pk[i]
        if p - BEAT_PRE < 0 or p + BEAT_POST > n: continue
        pre = rr[i - 1]; post = rr[i]
        loc = float(np.mean(rr[max(0, i - 10):i]))
        wf = xn[p - BEAT_PRE:p + BEAT_POST:BEAT_STEP]
        rows.append(np.concatenate([wf, [pre, post, loc, pre / (loc + 1e-9)]]))
        idx.append(i)
    return np.array(idx, int), np.array(rows, np.float32).reshape(len(rows), 54)


# ---------------- PPG ----------------
def ppg_prepare(x):
    xf = zp_filter(x, sos_ppg_bp(), 3 * PPG_FS)
    return xf / (np.std(xf) + 1e-9)


def ppg_detect(xn):
    """Puncak sistolik: maksimum lokal >= 0,25 (satuan simpangan baku), jarak minimum 33 sampel (0,33 dtk)."""
    return find_peaks_nms(xn, 0.25, 33)


def ppg_resample(xn, p):
    """Potongan [p-PPG_PRE, p+PPG_POST] diinterpolasi linier ke 50 titik (posisi p-PRE + k*(PRE+POST-1)/49)."""
    pos = (p - PPG_PRE) + np.arange(50) * ((PPG_PRE + PPG_POST - 1) / 49.0)
    i0 = np.floor(pos).astype(int); fr = pos - i0; i1 = np.minimum(i0 + 1, len(xn) - 1)
    return xn[i0] + (xn[i1] - xn[i0]) * fr


def ppg_beat_features(xn, pk):
    """Fitur tiap denyut: 50 titik bentuk (min-maks 0..1), selang sebelum/sesudah, rasio, amplitudo relatif."""
    n = len(xn); idx = []; rows = []
    rr = np.diff(pk) / PPG_FS
    amp = np.array([xn[max(0, p - 30):p + 1].max() - xn[max(0, p - 30):p + 1].min() for p in pk])
    medamp = float(np.median(amp)) + 1e-9
    for i in range(1, len(pk) - 1):
        p = pk[i]
        if p - PPG_PRE < 0 or p + PPG_POST > n: continue
        w = ppg_resample(xn, p)
        lo, hi = float(w.min()), float(w.max())
        wn = (w - lo) / (hi - lo + 1e-9)
        pre = rr[i - 1]; post = rr[i]
        loc = float(np.mean(rr[max(0, i - 10):i]))
        rows.append(np.concatenate([wn, [pre, post, pre / (loc + 1e-9), amp[i] / medamp]]))
        idx.append(i)
    return np.array(idx, int), np.array(rows, np.float32).reshape(len(rows), 54)


# ---------------- model hutan (ekspor JSON) ----------------
def export_forest(rf, path_or_none=None, ndigits=4):
    trees = []
    for est in rf.estimators_:
        t = est.tree_
        val = t.value[:, 0, :]
        val = val / val.sum(axis=1, keepdims=True)
        trees.append({
            "f": [int(v) for v in t.feature],
            "t": [float(np.float32(v)) for v in t.threshold],
            "l": [int(v) for v in t.children_left],
            "r": [int(v) for v in t.children_right],
            "v": [[round(float(a), ndigits) for a in row] for row in val],
        })
    return {"classes": [int(c) for c in rf.classes_], "trees": trees}


# ---------------- analisis per sesi (padanan Kotlin: EcgAnalyzer / PpgAnalyzer) ----------------
def runs(y, minlen):
    """Potongan beruntun tanpa NaN dengan panjang >= minlen: daftar (awal, akhir)."""
    ok = ~np.isnan(y); out = []; i = 0; n = len(y)
    while i < n:
        if ok[i]:
            j = i
            while j < n and ok[j]: j += 1
            if j - i >= minlen: out.append((i, j))
            i = j
        else: i += 1
    return out


def pearson(a, b):
    a = a - a.mean(); b = b - b.mean(); d = float(np.sqrt((a * a).sum() * (b * b).sum()))
    return float((a * b).sum() / d) if d > 1e-12 else 0.0


def _stats_rr(rr):
    rr = np.asarray(rr, float)
    sdnn = float(rr.std(ddof=0) * 1000) if len(rr) > 1 else None
    rmssd = float(np.sqrt(np.mean(np.diff(rr) ** 2)) * 1000) if len(rr) > 2 else None
    return sdnn, rmssd


def analyze_ecg(raw, predict, tpl_ref=None, t0=0.0):
    """raw: ECG mentah (NaN = gap/lead-off). predict(F)->kelas. Mengembalikan dict hasil."""
    W = 10 * ECG_FS; counts = [0, 0, 0, 0]; nwin = nval = 0; bpms = []; rrall = []; ntpl = []; wstart = []; wbpm = []; nbeat = 0
    CH = 300 * ECG_FS                                  # potongan 5 menit (hemat memori pada sesi panjang)
    segs = []
    for a0, b0 in runs(np.asarray(raw, float), W):
        for c0 in range(a0, b0, CH):
            if min(b0, c0 + CH) - c0 >= W: segs.append((c0, min(b0, c0 + CH)))
    for a, b in segs:
        x = np.asarray(raw[a:b], float); xn = ecg_prepare(x); pk = ecg_detect_r(x, xn); bi, F = ecg_beat_features(xn, pk)
        cls = predict(F) if len(F) else np.array([], int); nbeat += len(bi)
        for w0 in range(0, len(x) - W + 1, W):
            nwin += 1; pin = pk[(pk >= w0) & (pk < w0 + W)]; ok = False; bpm = float("nan")
            if len(pin) >= 5 and float(np.mean(x[w0:w0 + W] == 0)) < 0.05:
                rr = np.diff(pin) / ECG_FS; med = float(np.median(rr))
                sel = [k for k, i in enumerate(bi) if w0 <= pk[i] < w0 + W]
                if 0.35 < med < 1.5 and rr.std(ddof=0) / med < 0.35 and len(sel) >= 4:
                    Bm = F[sel][:, :50].astype(float); tp = np.median(Bm, axis=0)
                    if float(np.median([pearson(r, tp) for r in Bm])) >= 0.8:
                        ok = True; bpm = 60.0 / med; rrall += list(rr)
                        for k in sel:
                            counts[int(cls[k])] += 1
                            if int(cls[k]) == 0: ntpl.append(F[k][:50])
            nval += int(ok); wstart.append(t0 + (a + w0) / ECG_FS); wbpm.append(bpm)
    sdnn, rmssd = _stats_rr(rrall); tpl = np.median(np.array(ntpl, float), axis=0) if ntpl else None
    r = {"menit": float(np.sum([b - a for a, b in runs(np.asarray(raw, float), 1)]) / ECG_FS / 60), "jendela": nwin, "valid": nval, "kelas": counts,
         "bpm": float(np.median([v for v in wbpm if v == v])) if nval else None, "sdnn": sdnn, "rmssd": rmssd, "w_start": wstart, "w_bpm": wbpm}
    r["templat"] = None if tpl is None else [float(v) for v in tpl]
    r["korelasi_templat"] = None if tpl is None or tpl_ref is None else pearson(tpl, np.asarray(tpl_ref, float))
    return r


def ppg_good_intervals(pk, bi, cls, w0, W):
    """Selang (detik) antar dua puncak BERURUTAN yang keduanya dinilai baik dan puncak awalnya berada di jendela [w0, w0+W)."""
    out = []
    for k in range(len(bi) - 1):
        if cls[k] == 1 and cls[k + 1] == 1 and bi[k + 1] == bi[k] + 1 and w0 <= pk[bi[k]] < w0 + W:
            out.append((pk[bi[k + 1]] - pk[bi[k]]) / PPG_FS)
    return np.array(out, float)


def analyze_ppg(raw, predict, tpl_ref=None, t0=0.0):
    C = 6 * 10 * PPG_FS; W = 10 * PPG_FS; nwin = nval = 0; npulse = ngood = 0; rrall = []; tpl = []; wstart = []; wbpm = []
    for a, b in runs(np.asarray(raw, float), 1000):
        for c0 in range(a, b, C):
            c1 = min(b, c0 + C)
            if c1 - c0 < 1000: continue
            x = np.asarray(raw[c0:c1], float); best = None
            for sgn in (1.0, -1.0):                       # polaritas otomatis: pilih yang menghasilkan lebih banyak denyut baik
                xn_ = ppg_prepare(sgn * x); pk_ = ppg_detect(xn_); bi_, F_ = ppg_beat_features(xn_, pk_)
                cl_ = predict(F_) if len(F_) else np.array([], int); g_ = int(np.sum(cl_ == 1))
                if best is None or g_ > best[0]: best = (g_, xn_, pk_, bi_, F_, cl_)
            _, xn, pk, bi, F, cls = best
            npulse += len(bi); ngood += int(np.sum(cls == 1))
            gp = pk[bi][cls == 1] if len(bi) else np.array([], int); gF = F[cls == 1] if len(bi) else F
            for w0 in range(0, len(x) - W + 1, W):
                nwin += 1; ok = False; bpm = float("nan"); sel = np.where((gp >= w0) & (gp < w0 + W))[0]
                rr = ppg_good_intervals(pk, bi, cls, w0, W)
                if len(sel) >= 4 and len(rr) >= 3:
                    med = float(np.median(rr))
                    if 0.35 < med < 1.5 and rr.std(ddof=0) / med < 0.25:
                        ok = True; bpm = 60.0 / med; rrall += list(rr); tpl += [gF[k][:50] for k in sel]
                nval += int(ok); wstart.append(t0 + (c0 + w0) / PPG_FS); wbpm.append(bpm)
    sdnn, rmssd = _stats_rr(rrall); tp = np.median(np.array(tpl, float), axis=0) if tpl else None
    r = {"jendela": nwin, "valid": nval, "denyut": npulse, "denyut_baik": ngood, "bpm": float(np.median([v for v in wbpm if v == v])) if nval else None,
         "sdnn": sdnn, "rmssd": rmssd, "w_start": wstart, "w_bpm": wbpm}
    r["templat"] = None if tp is None else [float(v) for v in tp]
    r["korelasi_templat"] = None if tp is None or tpl_ref is None else pearson(tp, np.asarray(tpl_ref, float))
    return r


def fuse(e, p, tol=5.0):
    """Cocokkan jendela ECG dan PPG yang berdekatan waktu (< tol detik); hitung selisih BPM."""
    d = []
    for ts, be in zip(e["w_start"], e["w_bpm"]):
        if be != be: continue
        for tp, bp in zip(p["w_start"], p["w_bpm"]):
            if bp == bp and abs(tp - ts) < tol: d.append(bp - be); break
    d = np.array(d, float)
    return {"jendela_cocok": int(len(d)), "mae_bpm": float(np.mean(np.abs(d))) if len(d) else None, "dalam_5_bpm": float(np.mean(np.abs(d) <= 5)) if len(d) else None}
