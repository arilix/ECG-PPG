package com.example.myapplication.ml

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Hasil analisis ECG satu sesi. Semua jendela berdurasi 10 detik. */
class EcgResult(
    val menit: Double, val jendela: Int, val valid: Int,
    /** Jumlah detak per kelas [N, S, V, F] pada jendela valid. */
    val kelas: IntArray,
    val bpm: Double?, val sdnn: Double?, val rmssd: Double?,
    val templat: DoubleArray?, val korelasiTemplat: Double?,
    val wStart: DoubleArray, val wBpm: DoubleArray,
)

class PpgResult(
    val jendela: Int, val valid: Int, val denyut: Int, val denyutBaik: Int,
    val bpm: Double?, val sdnn: Double?, val rmssd: Double?,
    val templat: DoubleArray?, val korelasiTemplat: Double?,
    val wStart: DoubleArray, val wBpm: DoubleArray,
)

class FusiResult(val jendelaCocok: Int, val maeBpm: Double?, val dalam5Bpm: Double?)

/** Analisis bentuk sinyal pada rekaman yang sudah tersimpan (batch, bukan realtime). Padanan `analyze_ecg/analyze_ppg/fuse` di ml_common.py. */
object Analyzers {
    private const val ECG_W = 10 * MlDsp.ECG_FS
    private const val PPG_W = 10 * MlDsp.PPG_FS
    private const val PPG_CHUNK = 60 * MlDsp.PPG_FS
    private const val ECG_CHUNK = 300 * MlDsp.ECG_FS

    /** Potongan beruntun tanpa NaN dengan panjang >= minLen: pasangan [awal, akhir). */
    fun runs(y: FloatArray, size: Int, minLen: Int): List<IntArray> {
        val out = ArrayList<IntArray>(); var i = 0
        while (i < size) {
            if (!y[i].isNaN()) { var j = i; while (j < size && !y[j].isNaN()) j++; if (j - i >= minLen) out.add(intArrayOf(i, j)); i = j } else i++
        }
        return out
    }

    private fun rrStats(rr: List<Double>): Pair<Double?, Double?> {
        if (rr.size < 2) return null to null
        val arr = rr.toDoubleArray(); val sdnn = MlDsp.stdPop(arr) * 1000
        var rmssd: Double? = null
        if (rr.size > 2) { var s = 0.0; for (i in 1 until rr.size) { val d = rr[i] - rr[i - 1]; s += d * d }; rmssd = sqrt(s / (rr.size - 1)) * 1000 }
        return sdnn to rmssd
    }

    private fun medianOf(cols: List<FloatArray>, n: Int): DoubleArray =
        DoubleArray(n) { c -> MlDsp.median(DoubleArray(cols.size) { cols[it][c].toDouble() }) }

    fun analyzeEcg(y: FloatArray, size: Int, forest: Forest, tplRef: DoubleArray?, t0: Double = 0.0, xs: DoubleArray? = null): EcgResult {
        val kelas = IntArray(4); var nwin = 0; var nval = 0; val rrAll = ArrayList<Double>(); val ntpl = ArrayList<FloatArray>()
        val wStart = ArrayList<Double>(); val wBpm = ArrayList<Double>()
        val segs = ArrayList<IntArray>()
        for (r in runs(y, size, ECG_W)) { var c0 = r[0]; while (c0 < r[1]) { val c1 = min(r[1], c0 + ECG_CHUNK); if (c1 - c0 >= ECG_W) segs.add(intArrayOf(c0, c1)); c0 += ECG_CHUNK } }
        for ((a, b) in segs.map { it[0] to it[1] }) {
            val x = DoubleArray(b - a) { y[a + it].toDouble() }
            val xn = MlDsp.ecgPrepare(x); val pk = MlDsp.ecgDetectR(x, xn); val beats = MlDsp.ecgBeatFeatures(xn, pk)
            val cls = IntArray(beats.f.size) { forest.predict(beats.f[it]) }
            var w0 = 0
            while (w0 + ECG_W <= x.size) {
                nwin++
                val pin = pk.filter { it >= w0 && it < w0 + ECG_W }
                var ok = false; var bpm = Double.NaN
                if (pin.size >= 5) {
                    var zeros = 0; for (i in w0 until w0 + ECG_W) if (x[i] == 0.0) zeros++
                    if (zeros.toDouble() / ECG_W < 0.05) {
                        val rr = DoubleArray(pin.size - 1) { (pin[it + 1] - pin[it]).toDouble() / MlDsp.ECG_FS }
                        val med = MlDsp.median(rr)
                        val sel = beats.idx.indices.filter { val p = pk[beats.idx[it]]; p >= w0 && p < w0 + ECG_W }
                        if (med > 0.35 && med < 1.5 && MlDsp.stdPop(rr) / med < 0.35 && sel.size >= 4) {
                            val tp = medianOf(sel.map { beats.f[it] }, 50)
                            val corr = DoubleArray(sel.size) { k -> MlDsp.pearson(DoubleArray(50) { beats.f[sel[k]][it].toDouble() }, tp) }
                            if (MlDsp.median(corr) >= 0.8) {
                                ok = true; bpm = 60.0 / med; rr.forEach { rrAll.add(it) }
                                for (k in sel) { kelas[cls[k]]++; if (cls[k] == 0) ntpl.add(beats.f[k]) }
                            }
                        }
                    }
                }
                if (ok) nval++
                wStart.add(if (xs != null) xs[a + w0] else t0 + (a + w0).toDouble() / MlDsp.ECG_FS); wBpm.add(bpm)
                w0 += ECG_W
            }
        }
        var total = 0; for (r in runs(y, size, 1)) total += r[1] - r[0]
        val (sdnn, rmssd) = rrStats(rrAll)
        val tpl = if (ntpl.isEmpty()) null else medianOf(ntpl, 50)
        val good = wBpm.filter { !it.isNaN() }
        return EcgResult(total.toDouble() / MlDsp.ECG_FS / 60, nwin, nval, kelas, if (nval > 0) MlDsp.median(good.toDoubleArray()) else null, sdnn, rmssd,
            tpl, if (tpl != null && tplRef != null) MlDsp.pearson(tpl, tplRef) else null, wStart.toDoubleArray(), wBpm.toDoubleArray())
    }

    /** Selang antar dua puncak berurutan yang keduanya dinilai baik, dengan puncak awal di jendela [w0, w0+w). */
    private fun goodIntervals(pk: IntArray, bi: IntArray, cls: IntArray, w0: Int, w: Int): DoubleArray {
        val out = ArrayList<Double>()
        for (k in 0 until bi.size - 1)
            if (cls[k] == 1 && cls[k + 1] == 1 && bi[k + 1] == bi[k] + 1 && pk[bi[k]] >= w0 && pk[bi[k]] < w0 + w)
                out.add((pk[bi[k + 1]] - pk[bi[k]]).toDouble() / MlDsp.PPG_FS)
        return out.toDoubleArray()
    }

    fun analyzePpg(y: FloatArray, size: Int, forest: Forest, tplRef: DoubleArray?, t0: Double = 0.0, xs: DoubleArray? = null): PpgResult {
        var nwin = 0; var nval = 0; var npulse = 0; var ngood = 0; val rrAll = ArrayList<Double>(); val tpl = ArrayList<FloatArray>()
        val wStart = ArrayList<Double>(); val wBpm = ArrayList<Double>()
        for (run in runs(y, size, 1000)) {
            var c0 = run[0]
            while (c0 < run[1]) {
                val c1 = min(run[1], c0 + PPG_CHUNK)
                if (c1 - c0 >= 1000) {
                    val x = DoubleArray(c1 - c0) { y[c0 + it].toDouble() }
                    var bestG = -1; var bPk = IntArray(0); var bBi = IntArray(0); var bF: Array<FloatArray> = emptyArray(); var bCls = IntArray(0)
                    for (sgn in doubleArrayOf(1.0, -1.0)) {                  // polaritas otomatis: pilih yang menghasilkan lebih banyak denyut baik
                        val xn = MlDsp.ppgPrepare(DoubleArray(x.size) { sgn * x[it] }); val pk = MlDsp.ppgDetect(xn); val bt = MlDsp.ppgBeatFeatures(xn, pk)
                        val cl = IntArray(bt.f.size) { forest.predict(bt.f[it]) }; val g = cl.count { it == 1 }
                        if (g > bestG) { bestG = g; bPk = pk; bBi = bt.idx; bF = bt.f; bCls = cl }
                    }
                    npulse += bBi.size; ngood += bestG
                    val gIdx = bBi.indices.filter { bCls[it] == 1 }
                    val gp = IntArray(gIdx.size) { bPk[bBi[gIdx[it]]] }
                    var w0 = 0
                    while (w0 + PPG_W <= x.size) {
                        nwin++
                        var ok = false; var bpm = Double.NaN
                        val sel = gp.indices.filter { gp[it] >= w0 && gp[it] < w0 + PPG_W }
                        val rr = goodIntervals(bPk, bBi, bCls, w0, PPG_W)
                        if (sel.size >= 4 && rr.size >= 3) {
                            val med = MlDsp.median(rr)
                            if (med > 0.35 && med < 1.5 && MlDsp.stdPop(rr) / med < 0.25) { ok = true; bpm = 60.0 / med; rr.forEach { rrAll.add(it) }; for (k in sel) tpl.add(bF[gIdx[k]]) }
                        }
                        if (ok) nval++
                        wStart.add(if (xs != null) xs[c0 + w0] else t0 + (c0 + w0).toDouble() / MlDsp.PPG_FS); wBpm.add(bpm)
                        w0 += PPG_W
                    }
                }
                c0 += PPG_CHUNK
            }
        }
        val (sdnn, rmssd) = rrStats(rrAll)
        val tp = if (tpl.isEmpty()) null else medianOf(tpl, 50)
        val good = wBpm.filter { !it.isNaN() }
        return PpgResult(nwin, nval, npulse, ngood, if (nval > 0) MlDsp.median(good.toDoubleArray()) else null, sdnn, rmssd,
            tp, if (tp != null && tplRef != null) MlDsp.pearson(tp, tplRef) else null, wStart.toDoubleArray(), wBpm.toDoubleArray())
    }

    /** Cocokkan jendela ECG dan PPG yang berdekatan waktu (< tol detik) dan hitung selisih BPM. */
    fun fuse(e: EcgResult, p: PpgResult, tol: Double = 5.0): FusiResult {
        val d = ArrayList<Double>()
        for (i in e.wStart.indices) {
            if (e.wBpm[i].isNaN()) continue
            for (j in p.wStart.indices) if (!p.wBpm[j].isNaN() && abs(p.wStart[j] - e.wStart[i]) < tol) { d.add(p.wBpm[j] - e.wBpm[i]); break }
        }
        if (d.isEmpty()) return FusiResult(0, null, null)
        return FusiResult(d.size, d.sumOf { abs(it) } / d.size, d.count { abs(it) <= 5.0 }.toDouble() / d.size)
    }

}
