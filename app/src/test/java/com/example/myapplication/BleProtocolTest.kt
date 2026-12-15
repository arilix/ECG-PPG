package com.example.myapplication

import com.example.myapplication.data.BleProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Format paket harus sama dengan firmware/esp32_dummy_ble/packet.h (diuji di sisi C++ oleh firmware/test/test_packet.cpp). */
class BleProtocolTest {
    private fun le(v: Long, n: Int) = ByteArray(n) { ((v shr (8 * it)) and 0xFF).toByte() }

    @Test fun ecgPacketParsed() {
        val b = ByteArray(BleProtocol.ECG_LEN)
        le(0x01020304, 4).copyInto(b, 0); le(0x0A0B0C0D, 4).copyInto(b, 4)
        for (i in 0 until 25) le((1000 + i).toLong(), 2).copyInto(b, 8 + i * 2)
        le(0xFFFF, 2).copyInto(b, 10)                       // nilai di atas 12 bit dipotong
        val p = BleProtocol.parseEcg(b)!!
        assertEquals(0x01020304L, p.seq); assertEquals(0x0A0B0C0DL, p.tUs)
        assertEquals(1000, p.adc[0]); assertEquals(0x0FFF, p.adc[1]); assertEquals(1024, p.adc[24])
    }

    @Test fun ppgPacketParsed() {
        val b = ByteArray(BleProtocol.PPG_LEN)
        le(7, 4).copyInto(b, 0); le(70000, 4).copyInto(b, 4)
        for (i in 0 until 10) { le((70000 + i).toLong(), 3).copyInto(b, 8 + i * 6); le((50000 + i).toLong(), 3).copyInto(b, 11 + i * 6) }
        val p = BleProtocol.parsePpg(b)!!
        assertEquals(7L, p.seq)
        assertEquals(70000, p.ir[0]); assertEquals(70009, p.ir[9])
        assertEquals(50000, p.red[0]); assertEquals(50009, p.red[9])
    }

    @Test fun wrongLengthRejected() {
        assertNull(BleProtocol.parseEcg(ByteArray(57)))
        assertNull(BleProtocol.parsePpg(ByteArray(58)))
        assertNull(BleProtocol.parseStatus(ByteArray(3)))
    }

    @Test fun statusParsed() {
        val b = byteArrayOf(0x05, 0, 1, 0xFF.toByte(), 0x10, 0x0E, 0, 0)     // lead-off + streaming, uptime 3600
        val s = BleProtocol.parseStatus(b)!!
        assertTrue(s.leadOff); assertFalse(s.finger); assertTrue(s.streaming)
        assertEquals(1, s.fwMinor); assertNull(s.battery); assertEquals(3600L, s.uptimeS)
    }
}
