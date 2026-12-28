package dev.skyward.rf.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class EspSoupTest {

    private fun ad(type: Int, data: ByteArray): ByteArray {
        val out = ByteArray(data.size + 2)
        out[0] = (data.size + 1).toByte()
        out[1] = type.toByte()
        System.arraycopy(data, 0, out, 2, data.size)
        return out
    }

    private fun advPdu(
        pduType: Int,
        advA: ByteArray = byteArrayOf(0x66, 0x55, 0x44, 0x33, 0x22, 0x11),
        adData: ByteArray,
    ): ByteArray {
        val body = advA + adData
        val pdu = ByteArray(2 + body.size + 3)
        pdu[0] = (pduType and 0x0F).toByte()
        pdu[1] = body.size.toByte()
        System.arraycopy(body, 0, pdu, 2, body.size)
        return pdu
    }

    private fun packet(payload: ByteArray, flags: Int = 5, rssi10: Int = -485): EspSoup.GfskPacket {
        val crc = EspSdr.crc32(payload)
        return EspSoup.GfskPacket(
            seq = 1,
            timeUs = 1_700_000_000_000L,
            payload = payload,
            flags = flags,
            rssiDbfs10 = rssi10,
            cfoHz = 0,
            devHz = 250_000,
            errors = 0,
            crcOk = true,
            crcStored = crc,
            crcValid = true,
        )
    }

    @Test
    fun `ble advertising name and address are decoded`() {
        val name = ad(0x09, "TestWatch".toByteArray(Charsets.US_ASCII))
        val pkt = packet(advPdu(0, adData = name))
        val find = EspSoup.decodeBle(pkt, 2426, 1234L)
        assertNotNull(find)
        assertEquals("TestWatch", find!!.name)
        assertEquals("11:22:33:44:55:66", find.address)
        assertEquals(2426, find.channelMhz)
        assertTrue(find.detail.isNotBlank())
        assertFalse(find.tracker)
    }

    @Test
    fun `scan response fills the name for the same device`() {
        val empty = packet(advPdu(0, adData = ad(0x01, byteArrayOf(0x06))))
        val response = packet(advPdu(4, adData = ad(0x09, "Sensor".toByteArray())))
        var map = LinkedHashMap<String, EspSoup.Find>()
        EspSoup.merge(map, EspSoup.decodeBle(empty, 2402, 100L)!!).forEach { map[it.key] = it }
        EspSoup.merge(map, EspSoup.decodeBle(response, 2402, 200L)!!).forEach { map[it.key] = it }
        val merged = map.values.single()
        assertEquals("Sensor", merged.name)
        assertEquals(2, merged.packets)
        assertEquals(200L, merged.lastSeenMs)
    }

    @Test
    fun `ibeacon uuid major and minor are decoded`() {
        val uuid = ByteArray(16) { (it + 1).toByte() }
        val mfr = byteArrayOf(0x4C, 0x00, 0x02, 0x15) +
            uuid +
            byteArrayOf(0x00, 0x01, 0x00, 0x02, 0xC5.toByte())
        val pkt = packet(advPdu(0, adData = ad(0xFE, mfr)))
        val find = EspSoup.decodeBle(pkt, 2426)!!
        assertEquals("iBeacon", find.kind)
        assertEquals("iBeacon", find.name)
        assertTrue(find.detail.contains("major 1 minor 2"))
        assertTrue(find.detail.contains("01020304-0506-0708-090A-0B0C0D0E0F10"))
    }

    @Test
    fun `eddystone url is decoded`() {
        val serviceData = byteArrayOf(0xAA.toByte(), 0xFE.toByte(), 0x10, 0xEE.toByte(), 0x01) +
            "example".toByteArray() + byteArrayOf(0x07)
        val pkt = packet(advPdu(0, adData = ad(0x16, serviceData)))
        val find = EspSoup.decodeBle(pkt, 2426)!!
        assertEquals("Eddystone-URL", find.kind)
        assertTrue(find.detail.contains("https://www.example.com"))
    }

    @Test
    fun `bthome v2 temperature and humidity are decoded`() {
        val temp = 2345
        val hum = 4820
        val payload = byteArrayOf(
            0xD2.toByte(), 0xFC.toByte(), // BTHome service UUID 0xFCD2
            0x40,                         // v2, unencrypted
            0x02, (temp and 0xFF).toByte(), ((temp shr 8) and 0xFF).toByte(),
            0x03, (hum and 0xFF).toByte(), ((hum shr 8) and 0xFF).toByte(),
        )
        val pkt = packet(advPdu(0, adData = ad(0x16, payload)))
        val find = EspSoup.decodeBle(pkt, 2426)!!
        assertEquals("BTHome sensor", find.kind)
        assertTrue(find.detail.contains("temp 23.45 °C"))
        assertTrue(find.detail.contains("humidity 48.20%"))
    }

    @Test
    fun `eddystone uid and tlm are decoded`() {
        val uid = byteArrayOf(0x00, 0xEE.toByte()) + ByteArray(10) { (it + 1).toByte() } + ByteArray(6) { (it + 11).toByte() }
        val uidFind = EspSoup.decodeBle(packet(advPdu(0, adData = ad(0x16, byteArrayOf(0xAA.toByte(), 0xFE.toByte()) + uid))), 2426)!!
        assertEquals("Eddystone-UID", uidFind.kind)
        assertTrue(uidFind.detail.contains("0102030405060708090A / 0B0C0D0E0F10"))

        val tlm = byteArrayOf(
            0x20, 0x00,
            0x0B, 0xB8.toByte(), // 3000 mV
            0x15, 0x80.toByte(), // 21.5 °C at 8.8 fixed point
            0x00, 0x00, 0x04, 0xD2.toByte(), // 1234 adv frames
            0x00, 0x00, 0x00, 0x00,
        )
        val tlmFind = EspSoup.decodeBle(packet(advPdu(0, adData = ad(0x16, byteArrayOf(0xAA.toByte(), 0xFE.toByte()) + tlm))), 2426)!!
        assertEquals("Eddystone-TLM", tlmFind.kind)
        assertTrue(tlmFind.detail.contains("3.000 V"))
        assertTrue(tlmFind.detail.contains("21.50 °C"))
        assertTrue(tlmFind.detail.contains("adv 1234"))
    }

    @Test
    fun `ruuvi rawv2 is decoded big endian`() {
        val mfr = byteArrayOf(
            0x99.toByte(), 0x04, // Ruuvi company 0x0499
            0x05,               // RAWv2
            0x07, 0xD0.toByte(), // temp 2000 -> 10.00 °C
            0x0F, 0xA0.toByte(), // hum 4000 -> 10.0 %
            0xC8.toByte(), 0x7D, // pressure 51325 + 50000 = 1013.25 hPa
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        )
        val find = EspSoup.decodeBle(packet(advPdu(0, adData = ad(0xFE, mfr))), 2426)!!
        assertEquals("RuuviTag", find.name)
        assertEquals("temp 10.00 °C · humidity 10.0% · 1013 hPa", find.detail)
    }

    @Test
    fun `apple find my advert raises the tracker flag`() {
        val mfr = byteArrayOf(0x4C, 0x00, 0x12, 0x19, 0x01, 0x02, 0x03)
        val pkt = packet(advPdu(2, adData = ad(0xFE, mfr)))
        val find = EspSoup.decodeBle(pkt, 2426)!!
        assertTrue(find.tracker)
        assertEquals("Apple Find My", find.name)
        assertTrue(find.kind.startsWith("Tracker"))
    }

    @Test
    fun `gfsk parser keeps binary payload boundaries across chunks`() {
        val p1 = advPdu(0, adData = ad(0x09, "One".toByteArray()))
        val p2 = advPdu(0, adData = ad(0x09, "Two".toByteArray()))
        fun frame(seq: Int, p: ByteArray): ByteArray {
            val crc = String.format(Locale.US, "%08x", EspSdr.crc32(p))
            val head = "GPK $seq 12345 ${p.size} 5 -500 100 250000 0 $crc\n".toByteArray()
            return head + p
        }
        val parser = EspSoup.GfskParser()
        val stream = "OK GFSK 8000000 2 4000000 4 0 8e89bed6 32 1 255 38 8192\n".toByteArray() +
            frame(1, p1) + frame(2, p2) + "END GFSK 2 1 0 0 2 2 2 stopped\n".toByteArray()
        val out = ArrayList<EspSoup.GfskPacket>()
        var split = 0
        while (split < stream.size) {
            val end = minOf(split + 7, stream.size)
            out.addAll(parser.feed(stream.copyOfRange(split, end)))
            split = end
        }
        assertEquals(2, out.size)
        assertEquals(1L, out[0].seq)
        assertEquals(2L, out[1].seq)
        assertTrue(out[0].crcValid)
        assertTrue(out[1].crcValid)
        assertTrue(out[0].payload.contentEquals(p1))
        assertTrue(out[1].payload.contentEquals(p2))
        assertTrue(parser.ended)
    }

    @Test
    fun `corrupt gpk payload fails crc check`() {
        val p = advPdu(0, adData = ad(0x09, "Bad".toByteArray()))
        val parser = EspSoup.GfskParser()
        val head = "GPK 1 1 ${p.size} 5 -500 0 0 0 deadbeef\n".toByteArray() + p
        val out = parser.feed(head)
        assertEquals(1, out.size)
        assertFalse(out[0].crcValid)
    }
}
