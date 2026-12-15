package com.example.myapplication.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid

/** Pemindai BLE nyata. [ScannedDevice.compatible] = iklan memuat UUID layanan [BleProtocol.SERVICE]. */
@SuppressLint("MissingPermission")
class BleDeviceScanner(
    private val ctx: Context,
    private val callback: DeviceScanner.Callback,
    private val durationMs: Long = 10_000,
    private val onError: (String) -> Unit,
) : DeviceScanner {
    private val main = Handler(Looper.getMainLooper())
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var running = false

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            if (!running) return
            val rec = r.scanRecord
            val compat = rec?.serviceUuids?.contains(ParcelUuid(BleProtocol.SERVICE)) == true
            callback.onDevice(ScannedDevice(rec?.deviceName, r.device.address, r.rssi, compat))
        }
        override fun onScanFailed(errorCode: Int) {
            if (running) { running = false; onError("Pemindaian BLE gagal (kode $errorCode)."); callback.onFinished() }
        }
    }

    private val timeout = Runnable { stop(); callback.onFinished() }

    override fun start() {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) { onError("Bluetooth mati. Nyalakan Bluetooth lalu cari lagi."); callback.onFinished(); return }
        scanner = adapter.bluetoothLeScanner
        if (scanner == null) { onError("Pemindai BLE tidak tersedia."); callback.onFinished(); return }
        running = true
        val s = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try { scanner?.startScan(null, s, scanCb) } catch (e: SecurityException) {
            running = false; onError("Izin Bluetooth belum diberikan."); callback.onFinished(); return
        }
        main.postDelayed(timeout, durationMs)
    }

    override fun stop() {
        main.removeCallbacks(timeout)
        if (running) { running = false; try { scanner?.stopScan(scanCb) } catch (_: Exception) {} }
    }
}

/** Izin runtime untuk BLE sesuai versi Android. */
object BlePermissions {
    fun required(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)   // Android 6-11: pemindaian BLE butuh lokasi

    fun granted(ctx: Context) = required().all {
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}
