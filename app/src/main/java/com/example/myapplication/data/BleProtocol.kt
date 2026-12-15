package com.example.myapplication.data

import java.util.UUID

/** UUID dan format paket BLE (little-endian). Harus sama dengan firmware/esp32_dummy_ble (lihat firmware/README.md). */
object BleProtocol {
    val SERVICE: UUID = UUID.fromString("7e3a0001-3c4d-4e5f-8a6b-1c2d3e4f5a6b")
    val ECG: UUID = UUID.fromString("7e3a0002-3c4d-4e5f-8a6b-1c2d3e4f5a6b")
    val PPG: UUID = UUID.fromString("7e3a0003-3c4d-4e5f-8a6b-1c2d3e4f5a6b")
    val STATUS: UUID = UUID.fromString("7e3a0004-3c4d-4e5f-8a6b-1c2d3e4f5a6b")
    val CONTROL: UUID = UUID.fromString("7e3a0005-3c4d-4e5f-8a6b-1c2d3e4f5a6b")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val ECG_PER_PKT = 25
    const val PPG_PER_PKT = 10
    const val ECG_LEN = 8 + ECG_PER_PKT * 2     // 58
    const val PPG_LEN = 8 + PPG_PER_PKT * 6     // 68
    const val STATUS_LEN = 8
    /** MTU yang diminta: muatan terbesar 68 B + 3 B ATT = 71 minimal. */
    const val MTU_REQUEST = 185

    const val CMD_STOP: Byte = 0
    const val CMD_START: Byte = 1

    class EcgPacket(val seq: Long, val tUs: Long, val adc: IntArray)
    class PpgPacket(val seq: Long, val tUs: Long, val ir: IntArray, val red: IntArray)
    class Status(val leadOff: Boolean, val finger: Boolean, val streaming: Boolean, val fwMajor: Int, val fwMinor: Int, val battery: Int?, val uptimeS: Long)

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u24(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)
    private fun u32(b: ByteArray, i: Int): Long = (u24(b, i).toLong()) or (u8(b, i + 3).toLong() shl 24)

    /** @return null bila panjang paket tidak sesuai. */
    fun parseEcg(b: ByteArray): EcgPacket? {
        if (b.size != ECG_LEN) return null
        return EcgPacket(u32(b, 0), u32(b, 4), IntArray(ECG_PER_PKT) { u16(b, 8 + it * 2) and 0x0FFF })
    }

    fun parsePpg(b: ByteArray): PpgPacket? {
        if (b.size != PPG_LEN) return null
        return PpgPacket(
            u32(b, 0), u32(b, 4),
            IntArray(PPG_PER_PKT) { u24(b, 8 + it * 6) and 0x3FFFF },
            IntArray(PPG_PER_PKT) { u24(b, 11 + it * 6) and 0x3FFFF },
        )
    }

    fun parseStatus(b: ByteArray): Status? {
        if (b.size < STATUS_LEN) return null
        val f = u8(b, 0)
        val batt = u8(b, 3)
        return Status(f and 1 != 0, f and 2 != 0, f and 4 != 0, u8(b, 1), u8(b, 2), if (batt == 0xFF) null else batt, u32(b, 4))
    }
}
