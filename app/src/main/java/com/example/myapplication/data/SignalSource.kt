package com.example.myapplication.data

/** Penerima paket data (dipanggil di main thread). Bentuknya mengikuti paket BLE batch dari ESP32. */
interface SignalListener {
    /** [startTimeUs] = timestamp ESP32 untuk sampel pertama di paket. */
    fun onEcg(startIndex: Long, startTimeUs: Long, adc: IntArray, leadOff: Boolean)
    fun onPpg(startIndex: Long, startTimeUs: Long, ir: IntArray, red: IntArray)
}

/** Sumber data. Satu-satunya implementasi: [BleSignalSource] (ESP32 lewat BLE). */
interface SignalSource {
    val name: String
    fun start(listener: SignalListener)
    fun stop()
}
