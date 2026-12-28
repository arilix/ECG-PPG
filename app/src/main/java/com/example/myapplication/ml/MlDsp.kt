package com.example.myapplication.ml

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pemrosesan sinyal yang identik dengan tools/analisis/ml_common.py (dijaga oleh uji paritas).
 * Koefisien SOS dihasilkan oleh scipy.signal.butter; tiap fungsi di sini punya padanan bernama sama di Python.
 */
object MlDsp {
    const val ECG_FS = 250
    const val PPG_FS = 100
    const val BEAT_PRE = 90; const val BEAT_POST = 110; const val BEAT_STEP = 4
    const val PPG_PRE = 25; const val PPG_POST = 45

    val ECG_BP = arrayOf(
        doubleArrayOf(0.05616238477425669, 0.11232476954851338, 0.05616238477425669, 1.0, -0.7636672072533567, 0.41479668326587965),
        doubleArrayOf(1.0, 0.0, -1.0, 1.0, -1.2884210053998302, 0.29735293003841085),
        doubleArrayOf(1.0, -2.0, 1.0, 1.0, -1.9875003645929594, 0.9876590534942287)
    )
    val ECG_QRS = arrayOf(
        doubleArrayOf(0.013359200027856493, 0.026718400055712986, 0.013359200027856493, 1.0, -1.6813538569552235, 0.779892143960428),
        doubleArrayOf(1.0, -2.0, 1.0, 1.0, -1.8795935958755112, 0.8987098877918257)
    )
    val PPG_BP = arrayOf(
        doubleArrayOf(0.0021706908418476036, 0.004341381683695207, 0.0021706908418476036, 1.0, -1.6953850017940453, 0.7762447421208276),
        doubleArrayOf(1.0, 0.0, -1.0, 1.0, -1.7421304193880467, 0.7508212380387647),
        doubleArrayOf(1.0, -2.0, 1.0, 1.0, -1.9717924413694023, 0.9728408821929433)
    )

    /** Filter SOS bentuk transposed direct II dengan keadaan awal nol (sama dengan scipy.signal.sosfilt). */
    fun sosFilt(x: DoubleArray, sos: Array<DoubleArray>): DoubleArray {
        var y = x
        for (s in sos) {
            val o = DoubleArray(y.size); var z0 = 0.0; var z1 = 0.0
            val b0 = s[0]; val b1 = s[1]; val b2 = s[2]; val a1 = s[4]; val a2 = s[5]
            for (i in y.indices) { val xi = y[i]; val yi = b0 * xi + z0; z0 = b1 * xi - a1 * yi + z1; z1 = b2 * xi - a2 * yi; o[i] = yi }
            y = o
        }
        return y
    }

    /** Filter dua arah tanpa pergeseran fase (perpanjangan ganjil di kedua ujung). */
    fun zpFilter(x: DoubleArray, sos: Array<DoubleArray>, padlen0: Int): DoubleArray {
        val n = x.size; val pad = min(padlen0, n - 1)
        val ext = DoubleArray(n + 2 * pad)
        for (k in 0 until pad) ext[k] = 2 * x[0] - x[pad - k]
        System.arraycopy(x, 0, ext, pad, n)
        for (k in 0 until pad) ext[pad + n + k] = 2 * x[n - 1] - x[n - 2 - k]
        var y = sosFilt(ext, sos); y.reverse(); y = sosFilt(y, sos); y.reverse()
        return y.copyOfRange(pad, pad + n)
    }

    /** Persentil interpolasi linier dari larik terurut. */
    fun pct(sorted: DoubleArray, q: Double): Double {
        val idx = (sorted.size - 1) * q / 100.0; val lo = floor(idx).toInt(); val hi = min(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo)
    }
    fun percentile(x: DoubleArray, q: Double): Double = pct(x.sortedArray(), q)
    fun median(x: DoubleArray): Double = percentile(x, 50.0)
    fun stdPop(x: DoubleArray): Double { val m = x.average(); var s = 0.0; for (v in x) s += (v - m) * (v - m); return sqrt(s / x.size) }

    fun gradient(y: DoubleArray): DoubleArray {
        val n = y.size; val g = DoubleArray(n)
        if (n < 2) return g
        g[0] = y[1] - y[0]; g[n - 1] = y[n - 1] - y[n - 2]
        for (i in 1 until n - 1) g[i] = (y[i + 1] - y[i - 1]) / 2.0
        return g
    }

    /** Rata-rata bergerak berpusat (jendela ganjil w), batas diisi nol, dibagi w. */
    fun movingMean(x: DoubleArray, w: Int): DoubleArray {
        val n = x.size; val h = (w - 1) / 2; val c = DoubleArray(n + 1)
        for (i in 0 until n) c[i + 1] = c[i] + x[i]
        return DoubleArray(n) { i -> (c[min(n, i + h + 1)] - c[max(0, i - h)]) / w }
    }

    /** Maksimum lokal (x[i-1] < x[i] >= x[i+1], x[i] >= height) lalu penindasan non-maksimum dari yang tertinggi. */
    fun findPeaksNms(x: DoubleArray, height: Double, distance: Int): IntArray {
        val n = x.size; if (n < 3) return IntArray(0)
        val cand = ArrayList<Int>()
        for (i in 1 until n - 1) if (x[i] > x[i - 1] && x[i] >= x[i + 1] && x[i] >= height) cand.add(i)
        cand.sortWith { a, b -> val c = x[b].compareTo(x[a]); if (c != 0) c else a.compareTo(b) }
        val blocked = BooleanArray(n); val out = ArrayList<Int>()
        for (p in cand) {
            if (blocked[p]) continue
            out.add(p)
            for (j in max(0, p - distance + 1) until min(n, p + distance)) blocked[j] = true
        }
        out.sort(); return out.toIntArray()
    }

    fun pearson(a: DoubleArray, b: DoubleArray): Double {
        val ma = a.average(); val mb = b.average(); var sab = 0.0; var saa = 0.0; var sbb = 0.0
        for (i in a.indices) { val da = a[i] - ma; val db = b[i] - mb; sab += da * db; saa += da * da; sbb += db * db }
        val d = sqrt(saa * sbb)
        return if (d > 1e-12) sab / d else 0.0
    }

    // ---------------- ECG ----------------
    fun ecgPrepare(x: DoubleArray): DoubleArray {
        val xf = zpFilter(x, ECG_BP, 3 * ECG_FS); val s = xf.sortedArray()
        val med = pct(s, 50.0); val sc = pct(s, 95.0) - pct(s, 5.0) + 1e-9
        return DoubleArray(xf.size) { (xf[it] - med) / sc }
    }

    fun ecgDetectR(x: DoubleArray, xn: DoubleArray): IntArray {
        val y = zpFilter(x, ECG_QRS, 3 * ECG_FS); val d = gradient(y)
        val m = movingMean(DoubleArray(d.size) { d[it] * d[it] }, 37)
        val pk = findPeaksNms(m, 0.35 * percentile(m, 99.0), 62)
        val n = xn.size; val out = java.util.TreeSet<Int>()
        for (p in pk) {
            val a = max(0, p - 20); val b = min(n, p + 20); var best = a
            for (i in a until b) if (abs(xn[i]) > abs(xn[best])) best = i
            out.add(best)
        }
        return out.toIntArray()
    }

    /** Fitur detak ECG: indeks detak pada pk dan matriks 54 fitur (50 bentuk + pre, post, rata-rata lokal, rasio). */
    class Beats(val idx: IntArray, val f: Array<FloatArray>)

    fun ecgBeatFeatures(xn: DoubleArray, pk: IntArray): Beats {
        val n = xn.size; val idx = ArrayList<Int>(); val rows = ArrayList<FloatArray>()
        val rr = DoubleArray(max(0, pk.size - 1)) { (pk[it + 1] - pk[it]).toDouble() / ECG_FS }
        for (i in 1 until pk.size - 1) {
            val p = pk[i]
            if (p - BEAT_PRE < 0 || p + BEAT_POST > n) continue
            val pre = rr[i - 1]; val post = rr[i]
            var s = 0.0; var c = 0; for (j in max(0, i - 10) until i) { s += rr[j]; c++ }
            val loc = s / c
            val f = FloatArray(54)
            for (k in 0 until 50) f[k] = xn[p - BEAT_PRE + k * BEAT_STEP].toFloat()
            f[50] = pre.toFloat(); f[51] = post.toFloat(); f[52] = loc.toFloat(); f[53] = (pre / (loc + 1e-9)).toFloat()
            idx.add(i); rows.add(f)
        }
        return Beats(idx.toIntArray(), rows.toTypedArray())
    }

    // ---------------- PPG ----------------
    fun ppgPrepare(x: DoubleArray): DoubleArray {
        val xf = zpFilter(x, PPG_BP, 3 * PPG_FS); val sd = stdPop(xf) + 1e-9
        return DoubleArray(xf.size) { xf[it] / sd }
    }

    fun ppgDetect(xn: DoubleArray): IntArray = findPeaksNms(xn, 0.25, 33)

    private fun ppgResample(xn: DoubleArray, p: Int): DoubleArray {
        val step = (PPG_PRE + PPG_POST - 1) / 49.0
        return DoubleArray(50) { k ->
            val pos = (p - PPG_PRE) + k * step; val i0 = floor(pos).toInt(); val fr = pos - i0; val i1 = min(i0 + 1, xn.size - 1)
            xn[i0] + (xn[i1] - xn[i0]) * fr
        }
    }

    fun ppgBeatFeatures(xn: DoubleArray, pk: IntArray): Beats {
        val n = xn.size; val idx = ArrayList<Int>(); val rows = ArrayList<FloatArray>()
        val rr = DoubleArray(max(0, pk.size - 1)) { (pk[it + 1] - pk[it]).toDouble() / PPG_FS }
        val amp = DoubleArray(pk.size) { k -> var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE; for (j in max(0, pk[k] - 30)..pk[k]) { lo = min(lo, xn[j]); hi = max(hi, xn[j]) }; hi - lo }
        val medamp = if (amp.isEmpty()) 1e-9 else median(amp) + 1e-9
        for (i in 1 until pk.size - 1) {
            val p = pk[i]
            if (p - PPG_PRE < 0 || p + PPG_POST > n) continue
            val w = ppgResample(xn, p); val lo = w.min(); val hi = w.max()
            val pre = rr[i - 1]; val post = rr[i]
            var s = 0.0; var c = 0; for (j in max(0, i - 10) until i) { s += rr[j]; c++ }
            val loc = s / c
            val f = FloatArray(54)
            for (k in 0 until 50) f[k] = ((w[k] - lo) / (hi - lo + 1e-9)).toFloat()
            f[50] = pre.toFloat(); f[51] = post.toFloat(); f[52] = (pre / (loc + 1e-9)).toFloat(); f[53] = (amp[i] / medamp).toFloat()
            idx.add(i); rows.add(f)
        }
        return Beats(idx.toIntArray(), rows.toTypedArray())
    }
}
