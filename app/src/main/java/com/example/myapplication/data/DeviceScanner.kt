package com.example.myapplication.data

/** Perangkat BLE hasil pemindaian. [compatible] = mengiklankan layanan ECG/PPG yang dikenali aplikasi. */
data class ScannedDevice(
    val name: String?,
    val address: String,
    val rssi: Int,
    val compatible: Boolean,
) {
    val displayName: String get() = name ?: "Perangkat tanpa nama"

    /** 1..4 untuk indikator kekuatan sinyal. */
    val signalLevel: Int get() = when {
        rssi >= -55 -> 4
        rssi >= -65 -> 3
        rssi >= -75 -> 2
        else -> 1
    }
}

/**
 * Pemindai perangkat. Satu-satunya implementasi: [BleDeviceScanner] (BluetoothLeScanner).
 */
interface DeviceScanner {
    interface Callback {
        /** Dipanggil (main thread) saat perangkat baru ditemukan atau RSSI-nya berubah. */
        fun onDevice(device: ScannedDevice)
        fun onFinished()
    }

    fun start()
    fun stop()
}
