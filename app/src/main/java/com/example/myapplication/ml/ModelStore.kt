package com.example.myapplication.ml

import android.content.Context

/** Memuat model dari assets sekali saja: ecg_forest.json, ppg_forest.json, analisis_info.json. */
class ModelStore private constructor(
    val ecg: Forest, val ppg: Forest, val ecgTemplat: DoubleArray, val ppgTemplat: DoubleArray, val ppgTemplatAlat: DoubleArray?, val infoJson: String,
) {
    companion object {
        @Volatile private var cached: ModelStore? = null

        @Suppress("UNCHECKED_CAST")
        fun get(ctx: Context): ModelStore = cached ?: synchronized(this) {
            cached ?: build { name -> ctx.assets.open(name).bufferedReader().use { it.readText() } }.also { cached = it }
        }

        /** Dipakai juga oleh uji JVM dengan pembaca berkas sendiri. */
        @Suppress("UNCHECKED_CAST")
        fun build(read: (String) -> String): ModelStore {
            val (fe, re) = Forest.fromJson(read("ecg_forest.json")); val (fp, rp) = Forest.fromJson(read("ppg_forest.json"))
            fun arr(l: Any?): DoubleArray? = (l as? List<Any?>)?.let { x -> DoubleArray(x.size) { (x[it] as Double) } }
            return ModelStore(fe, fp, arr(re["templat_normal"])!!, arr(rp["templat_denyut"])!!, arr(rp["templat_alat"]), runCatching { read("analisis_info.json") }.getOrDefault("{}"))
        }
    }
}
