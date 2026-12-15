package com.example.myapplication.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Kejadian koneksi (main thread). */
interface LinkEvents {
    /** GATT siap: notifikasi aktif dan stream diminta mulai. */
    fun onLinkUp()
    fun onLinkDown(reason: String)
}

/**
 * Sumber data dari ESP32 lewat BLE (protokol di [BleProtocol]). Memanggil [SignalListener] di main thread,
 * sama seperti [DummySignalSource]. Butuh izin BLUETOOTH_CONNECT (Android 12+) yang diminta sebelum menyambung.
 */
@SuppressLint("MissingPermission")
class BleSignalSource(
    private val ctx: Context,
    private val address: String,
    private val events: LinkEvents,
    override val name: String = "BLE $address",
) : SignalSource {
    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var listener: SignalListener? = null
    @Volatile private var active = false
    @Volatile private var leadOff = false
    private var linkUp = false
    private val pendingCccd = ArrayDeque<BluetoothGattCharacteristic>()
    private var control: BluetoothGattCharacteristic? = null

    // t_us dan seq dari perangkat 32-bit: perluas agar tidak "melompat balik" setelah ~71 menit
    private var tWrapEcg = 0L
    private var tWrapPpg = 0L
    private var lastTEcg = -1L
    private var lastTPpg = -1L

    override fun start(listener: SignalListener) {
        this.listener = listener
        active = true
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
        val dev: BluetoothDevice? = try { adapter?.getRemoteDevice(address) } catch (e: IllegalArgumentException) { null }
        if (dev == null || adapter == null || !adapter.isEnabled) {
            fail("Bluetooth mati atau alamat perangkat tidak valid."); return
        }
        gatt = if (Build.VERSION.SDK_INT >= 23) dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        else dev.connectGatt(ctx, false, cb)
    }

    override fun stop() {
        active = false
        listener = null
        try { control?.let { c -> c.value = byteArrayOf(BleProtocol.CMD_STOP); gatt?.writeCharacteristic(c) } } catch (_: Exception) {}
        main.postDelayed({ closeGatt() }, 150)    // beri waktu perintah henti terkirim
    }

    private fun closeGatt() {
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    private fun fail(reason: String) {
        main.post { if (active) { active = false; events.onLinkDown(reason) } }
        closeGatt()
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (!g.requestMtu(BleProtocol.MTU_REQUEST)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                fail(if (linkUp) "Koneksi BLE terputus." else "Gagal menyambung (status $status).")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (mtu - 3 < BleProtocol.PPG_LEN) { fail("MTU $mtu terlalu kecil (butuh minimal 71)."); return }
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(BleProtocol.SERVICE)
            val ecg = svc?.getCharacteristic(BleProtocol.ECG)
            val ppg = svc?.getCharacteristic(BleProtocol.PPG)
            if (svc == null || ecg == null || ppg == null) { fail("Layanan ECG/PPG tidak ditemukan di perangkat."); return }
            control = svc.getCharacteristic(BleProtocol.CONTROL)
            pendingCccd.clear()
            pendingCccd.add(ecg); pendingCccd.add(ppg)
            svc.getCharacteristic(BleProtocol.STATUS)?.let { pendingCccd.add(it) }
            nextCccd(g)
        }

        private fun nextCccd(g: BluetoothGatt) {
            val c = pendingCccd.removeFirstOrNull()
            if (c == null) { startStream(g); return }
            g.setCharacteristicNotification(c, true)
            val d = c.getDescriptor(BleProtocol.CCCD)
            if (d == null) { nextCccd(g); return }
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            else { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = nextCccd(g)

        private fun startStream(g: BluetoothGatt) {
            val c = control
            if (c != null) {
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, byteArrayOf(BleProtocol.CMD_START), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                else { c.value = byteArrayOf(BleProtocol.CMD_START); g.writeCharacteristic(c) }
            }
            linkUp = true
            main.post { if (active) events.onLinkUp() }
        }

        // Android 13+
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = handle(c.uuid, value)

        @Deprecated("Android < 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) handle(c.uuid, c.value ?: return)
        }
    }

    private fun handle(uuid: java.util.UUID, value: ByteArray) {
        val v = value.copyOf()
        when (uuid) {
            BleProtocol.ECG -> BleProtocol.parseEcg(v)?.let { p ->
                val t = unwrapT(p.tUs, true)
                val lo = leadOff
                main.post { if (active) listener?.onEcg(p.seq, t, p.adc, lo) }
            }
            BleProtocol.PPG -> BleProtocol.parsePpg(v)?.let { p ->
                val t = unwrapT(p.tUs, false)
                main.post { if (active) listener?.onPpg(p.seq, t, p.ir, p.red) }
            }
            BleProtocol.STATUS -> BleProtocol.parseStatus(v)?.let { leadOff = it.leadOff }
        }
    }

    /** Perluas penanda waktu 32-bit (mikrodetik) menjadi 64-bit bila melewati 2^32. */
    private fun unwrapT(t32: Long, ecg: Boolean): Long {
        val last = if (ecg) lastTEcg else lastTPpg
        var wrap = if (ecg) tWrapEcg else tWrapPpg
        if (last >= 0 && t32 + wrap < last - (1L shl 31)) wrap += 1L shl 32
        if (ecg) { tWrapEcg = wrap; lastTEcg = t32 + wrap } else { tWrapPpg = wrap; lastTPpg = t32 + wrap }
        return t32 + wrap
    }
}
