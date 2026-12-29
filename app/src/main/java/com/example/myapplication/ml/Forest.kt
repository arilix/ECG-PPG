package com.example.myapplication.ml

/** Hutan acak (Random Forest) hasil ekspor `ml_common.export_forest`: simpul dibandingkan dengan `x[f] <= t` (Float). */
class Forest private constructor(val classes: List<String>, private val trees: List<Tree>) {
    private class Tree(val f: IntArray, val t: FloatArray, val l: IntArray, val r: IntArray, val v: Array<FloatArray?>)

    val nClasses get() = classes.size

    /** Rata-rata peluang kelas dari semua pohon ke [out]. */
    fun proba(x: FloatArray, out: DoubleArray) {
        out.fill(0.0)
        for (tr in trees) {
            var i = 0
            while (tr.l[i] != -1) i = if (x[tr.f[i]] <= tr.t[i]) tr.l[i] else tr.r[i]
            val v = tr.v[i]!!
            for (c in v.indices) out[c] += v[c].toDouble()
        }
        for (c in out.indices) out[c] /= trees.size
    }

    fun predict(x: FloatArray): Int {
        val p = DoubleArray(nClasses); proba(x, p)
        var b = 0; for (c in 1 until p.size) if (p[c] > p[b]) b = c
        return b
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(text: String): Pair<Forest, Map<String, Any?>> {
            val root = MiniJson.parse(text) as Map<String, Any?>
            val classes = (root["kelas"] as List<Any?>).map { it.toString() }
            val trees = ((root["hutan"] as Map<String, Any?>)["trees"] as List<Any?>).map { tj ->
                val m = tj as Map<String, Any?>
                fun ints(k: String) = (m[k] as List<Any?>).let { l -> IntArray(l.size) { (l[it] as Double).toInt() } }
                val tl = m["t"] as List<Any?>
                val vl = m["v"] as List<Any?>
                Tree(ints("f"), FloatArray(tl.size) { (tl[it] as Double).toFloat() }, ints("l"), ints("r"),
                    Array(vl.size) { k -> (vl[k] as List<Any?>).let { r -> if (r.isEmpty()) null else FloatArray(r.size) { (r[it] as Double).toFloat() } } })
            }
            return Forest(classes, trees) to root
        }
    }
}
