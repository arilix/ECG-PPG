package com.example.myapplication

import com.example.myapplication.ml.Analyzers
import com.example.myapplication.ml.MiniJson
import com.example.myapplication.ml.MlDsp
import com.example.myapplication.ml.ModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Uji paritas: hasil Kotlin harus sama dengan Python (tools/analisis/ml_common.py) pada data nyata
 * (MIT-BIH 100, BIDMC, serta rekaman ECG dan PPG dari alat). Berkas acuan dibuat oleh pipeline Python.
 */
@Suppress("UNCHECKED_CAST")
class MlParityTest {
    private fun res(name: String) = MiniJson.parse(javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()) as Map<String, Any?>
    private fun nums(l: Any?) = (l as List<Any?>).let { x -> DoubleArray(x.size) { (x[it] as Double?) ?: Double.NaN } }
    private val store by lazy { ModelStore.build { File("src/main/assets/$it").readText() } }
    private fun floats(d: DoubleArray) = FloatArray(d.size) { d[it].toFloat() }

    @Test fun ecgForestMatchesSklearn() {
        val g = res("ecg_golden.json"); val X = g["X"] as List<List<Double>>; val P = g["proba"] as List<List<Double>>
        val out = DoubleArray(4); var maxd = 0.0
        for (i in X.indices) { store.ecg.proba(FloatArray(54) { X[i][it].toFloat() }, out); for (c in 0 until 4) maxd = maxOf(maxd, abs(out[c] - P[i][c])) }
        assertTrue("selisih peluang maks $maxd", maxd < 0.03)
    }

    @Test fun ppgForestMatchesSklearn() {
        val g = res("ppg_golden.json"); val X = g["X"] as List<List<Double>>; val P = g["proba"] as List<List<Double>>
        val out = DoubleArray(2); var maxd = 0.0
        for (i in X.indices) { store.ppg.proba(FloatArray(54) { X[i][it].toFloat() }, out); for (c in 0 until 2) maxd = maxOf(maxd, abs(out[c] - P[i][c])) }
        assertTrue("selisih peluang maks $maxd", maxd < 0.03)
    }

    @Test fun ecgPipelineMatchesPython() {
        val g = res("ecg_pipeline_golden.json"); val x = nums(g["x"]); val pkExp = nums(g["puncak"]).map { it.toInt() }; val clsExp = nums(g["kelas"]).map { it.toInt() }
        val xn = MlDsp.ecgPrepare(x); val pk = MlDsp.ecgDetectR(x, xn)
        assertEquals("jumlah puncak R", pkExp.size, pk.size); assertEquals(pkExp, pk.toList())
        val b = MlDsp.ecgBeatFeatures(xn, pk); val cls = b.f.map { store.ecg.predict(it) }
        assertEquals(clsExp.size, cls.size)
        val agree = cls.indices.count { cls[it] == clsExp[it] }.toDouble() / cls.size
        assertTrue("kesesuaian kelas $agree", agree >= 0.95)
    }

    @Test fun ppgPipelineMatchesPython() {
        val g = res("ppg_pipeline_golden.json"); val x = nums(g["x"]); val pkExp = nums(g["puncak"]).map { it.toInt() }; val clsExp = nums(g["kelas"]).map { it.toInt() }
        val xn = MlDsp.ppgPrepare(x); val pk = MlDsp.ppgDetect(xn)
        assertEquals(pkExp, pk.toList())
        val b = MlDsp.ppgBeatFeatures(xn, pk); val cls = b.f.map { store.ppg.predict(it) }
        assertEquals(clsExp.size, cls.size)
        assertTrue("kesesuaian kelas", cls.indices.count { cls[it] == clsExp[it] }.toDouble() / cls.size >= 0.95)
    }

    @Test fun ecgMitbihRecordingIsAnalysed() {
        val f = res("ecg_mitbih_fixture.json"); val x = floats(nums(f["x"])); val e = f["ekspektasi"] as Map<String, Any?>
        val r = Analyzers.analyzeEcg(x, x.size, store.ecg, store.ecgTemplat)
        assertEquals((e["jendela"] as Double).toInt(), r.jendela); assertEquals((e["valid"] as Double).toInt(), r.valid)
        assertEquals((e["kelas"] as List<Double>).map { it.toInt() }, r.kelas.toList())
        assertEquals(e["bpm"] as Double, r.bpm!!, 0.5)
    }

    /** ECG dari alat (osilasi ~120 Hz di keluaran AD8232) tidak boleh dinilai valid. */
    @Test fun deviceEcgIsRejected() {
        val f = res("ecg_alat_fixture.json"); val x = floats(nums(f["x"])); val e = f["ekspektasi"] as Map<String, Any?>
        val r = Analyzers.analyzeEcg(x, x.size, store.ecg, store.ecgTemplat)
        assertEquals((e["jendela"] as Double).toInt(), r.jendela); assertEquals(0, r.valid); assertEquals(0, r.kelas.sum())
    }

    @Test fun devicePpgIsAnalysed() {
        val f = res("ppg_alat_fixture.json"); val x = floats(nums(f["x"])); val e = f["ekspektasi"] as Map<String, Any?>
        val r = Analyzers.analyzePpg(x, x.size, store.ppg, store.ppgTemplat)
        assertEquals((e["jendela"] as Double).toInt(), r.jendela); assertEquals((e["valid"] as Double).toInt(), r.valid)
        assertEquals((e["denyut"] as Double).toInt().toDouble(), r.denyut.toDouble(), 2.0)
        assertEquals(e["bpm"] as Double, r.bpm!!, 0.5)
    }

    @Test fun artefactPpgIsRejected() {
        val rng = java.util.Random(1)
        val noise = FloatArray(30000) { (130000 + rng.nextGaussian() * 50).toFloat() }
        val saw = FloatArray(30000) { (130000 + ((it / 100.0 * 5) % 1.0) * 3000).toFloat() }
        val flat = FloatArray(30000) { (130000 + rng.nextGaussian() * 2).toFloat() }
        for (s in listOf(noise, saw, flat)) assertEquals(0, Analyzers.analyzePpg(s, s.size, store.ppg, store.ppgTemplat).valid)
    }

    @Test fun nanGapsSplitSegments() {
        val f = res("ecg_mitbih_fixture.json"); val x0 = floats(nums(f["x"]))
        val x = FloatArray(x0.size * 2 + 10) { Float.NaN }; System.arraycopy(x0, 0, x, 0, x0.size); System.arraycopy(x0, 0, x, x0.size + 10, x0.size)
        val r = Analyzers.analyzeEcg(x, x.size, store.ecg, store.ecgTemplat)
        assertEquals(12, r.jendela)
    }
}
