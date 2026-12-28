package dev.skyward.rf.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class EspSdrTest {

    @Test
    fun `espsoup firmware is recognised by its fork-only caps tokens`() {
        val soupCaps = EspSdr.parseCaps(
            "CAPS SPEC SPECN SPECCAPS UARTBAUD RXLIMITS BIGCAP FREQK TUNEM GFSKPKT STREAM8 PARLIO",
        )
        assertTrue(EspSdr.isEspSoupCaps(soupCaps))
        assertTrue("FREQK" in EspSdr.espSoupCaps(soupCaps))
        assertTrue("BIGCAP" in EspSdr.espSoupCaps(soupCaps))

        val attakyCaps = EspSdr.parseCaps("CAPS UARTBAUD RXLIMITS TUNEEXT RX16 IQ8")
        assertTrue(!EspSdr.isEspSoupCaps(attakyCaps))
        assertTrue(EspSdr.espSoupCaps(attakyCaps).isEmpty())
        assertTrue(EspSdr.parseCaps("NOPE").isEmpty())
    }

    @Test
    fun `espsoup temperature and fwopt replies are parsed safely`() {
        assertEquals(31.25f, EspSdr.parseTemp("TEMP 31.25")!!, 0.001f)
        assertNull(EspSdr.parseTemp("ERR TEMP?"))
        assertEquals("2.1.0", EspSdr.parseFwOpt("FWOPT 2.1.0"))
        assertNull(EspSdr.parseFwOpt("OK"))
        assertEquals(2437000, EspSdr.parseFreqK("FREQK 2437000"))
        assertNull(EspSdr.parseFreqK("FREQ 2437"))
    }

    @Test
    fun `espsoup specdb block decodes 0_01 db bins after a valid crc`() {
        val nfft = 64
        val payload = ByteArray(nfft * 2)
        for (i in 0 until nfft) {
            val valDb = -(i * 10)
            val raw = (valDb * 100)
            payload[i * 2] = (raw and 0xFF).toByte()
            payload[i * 2 + 1] = ((raw ushr 8) and 0xFF).toByte()
        }
        val crc = EspSdr.crc32(payload)
        val header = "SPEC $nfft %08x 1000 0\n".format(crc)
        val block = header.toByteArray(Charsets.US_ASCII) + payload
        val decoded = EspSdr.decodeSpecDb(block)
        assertNotNull(decoded)
        assertEquals(nfft, decoded!!.size)
        assertEquals(0f, decoded[0], 0.001f)
        assertEquals(-10f, decoded[1], 0.001f)
        assertNull(EspSdr.decodeSpecDb(block.copyOf(block.size - 1)))
        val bad = block.copyOf()
        bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0x01).toByte()
        assertNull(EspSdr.decodeSpecDb(bad))
    }

    @Test
    fun `the attaky esp-sdr banner names the chip and capture length`() {
        val id = EspSdr.parseInfo("S3SDR 6 burst 16380")
        assertNotNull(id)
        assertEquals("S3", id!!.code)
        assertEquals("ESP32-S3", id.deviceName)
        assertEquals(6, id.protocol)
        assertEquals("burst", id.mode)
        assertEquals(16380, id.maxSamples)
        assertNull(EspSdr.parseInfo("Signal IntelGo sensor field v1.3.0"))
    }

    @Test
    fun `limits and spectrum capabilities are read from the firmware json`() {
        val limits = EspSdr.parseLimits(
            """LIMITS {"gain":[0,72,1],"bandwidth":null,"rates":[16000000,40000000,80000000],"bits":[8,10]}""",
            "S3",
        )
        assertNotNull(limits)
        assertEquals(listOf(16_000_000, 40_000_000, 80_000_000), limits!!.rates)
        assertEquals(16_000_000, EspSdr.chooseBurstRate(limits))
        assertEquals(6, EspSdr.rateCode(16_000_000))

        val spec = EspSdr.parseSpecInfo(
            """SPECINFO {"continuous":true,"transports":["USB"],"profiles":[[16000000,6,256,2,1],[40000000,1,512,5,5]]}""",
        )
        assertNotNull(spec)
        val profile = EspSdr.pickProfile(spec!!, "USB")
        assertNotNull(profile)
        assertEquals(256, profile!!.fftBins)
        assertEquals("SPEC 0 2 1 0 6 256", EspSdr.specCommand(profile, hasSpecN = true))
        assertNull(EspSdr.pickProfile(spec, "UART"))
    }

    @Test
    fun `an RTL preset moves an ESP-SDR board into the 2_4 GHz band`() {
        assertEquals(2437, EspSdr.nearestFrequency("S3", 433.92, extended = true, range = 100..6000))
        assertEquals(2412, EspSdr.nearestFrequency("S3", 2412.0, extended = true, range = 100..6000))
        assertEquals(2437, EspSdr.nearestFrequency("S3", 433.92, extended = false, range = null))
        assertEquals(5180, EspSdr.nearestFrequency("C5", 5180.0, extended = true, range = 100..6000))
    }

    @Test
    fun `burst samples are turned into centred unsigned iq`() {
        val decoded = EspSdr.decodeBurst(byteArrayOf(0, 0, (-128).toByte(), 127))
        assertEquals(128, decoded[0].toInt() and 0xFF)
        assertEquals(128, decoded[1].toInt() and 0xFF)
        assertEquals(0, decoded[2].toInt() and 0xFF)
        assertEquals(1, decoded[3].toInt() and 0xFF)
    }

    @Test
    fun `the crc32 matches the zlib reference vector`() {
        assertEquals(0xCBF43926L, EspSdr.crc32("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `an spc1 frame is parsed only with a valid crc`() {
        val bins = 256
        val frame = spc1Frame(bins, sequence = 7, step = 2)
        val decoder = EspSdr.SpectrumDecoder(bins)
        val first = decoder.feed(frame.copyOfRange(0, 100))
        assertTrue(first.isEmpty())
        val events = decoder.feed(frame.copyOfRange(100, frame.size))
        assertEquals(1, events.size)
        val got = events.first() as EspSdr.Event.Frame
        assertEquals(7L, got.sequence)
        assertEquals(2, got.step)
        assertEquals(bins, got.codes.size)
        assertEquals(0, decoder.crcErrors)

        val bad = frame.copyOf()
        bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0xFF).toByte()
        val damaged = EspSdr.SpectrumDecoder(bins)
        val none = damaged.feed(bad)
        assertTrue(none.none { it is EspSdr.Event.Frame })
        assertTrue(damaged.crcErrors > 0)
    }

    @Test
    fun `power codes are shifted to low-to-high frequency order`() {
        val codes = IntArray(256)
        codes[128] = 255
        codes[64] = 100
        val db = EspSdr.codesToDbfs(codes, 2)
        assertEquals(256, db.size)
        assertEquals(0f, db[0], 0.001f)
        assertEquals(-34.3f, db[64], 0.05f)
        assertEquals(-84.3f, db[128], 0.05f)
    }

    @Test
    fun `a spectrum end report is parsed`() {
        val decoder = EspSdr.SpectrumDecoder(256)
        val events = decoder.feed("SPECEND 0 0 0 0 0 0 0 0 0 0 0 0\n".toByteArray(Charsets.US_ASCII))
        assertEquals(1, events.size)
        assertEquals(0, (events.first() as EspSdr.Event.End).status)
    }

    @Test
    fun `a complex tone lands to the right of centre in a centred burst`() {
        val n = 512
        val toneBin = 64
        val iq = ByteArray(n * 2)
        for (i in 0 until n) {
            val phase = 2.0 * PI * toneBin * i / n
            iq[i * 2] = (128 + 90 * cos(phase)).toInt().coerceIn(0, 255).toByte()
            iq[i * 2 + 1] = (128 + 90 * sin(phase)).toInt().coerceIn(0, 255).toByte()
        }
        val bins = Spectrum.analyseCentred(iq, Spectrum.BINS)
        val expected = Spectrum.BINS / 2 + toneBin * Spectrum.BINS / n
        assertTrue(abs(Spectrum.peakBin(bins) - expected) <= 1)
    }

    private fun spc1Frame(bins: Int, sequence: Int, step: Int): ByteArray {
        val length = 32 + bins
        val b = ByteArray(length)
        "SPC1".toByteArray(Charsets.US_ASCII).copyInto(b, 0)
        put32(b, 4, sequence)
        put32(b, 16, bins * 3)
        put16(b, 20, 4)
        b[22] = 0
        b[23] = 40
        put16(b, 24, 0)
        var log2 = 0
        var v = bins
        while (v > 1) {
            v = v shr 1
            log2++
        }
        b[26] = log2.toByte()
        b[27] = step.toByte()
        for (i in 0 until bins) b[28 + i] = (i and 0xFF).toByte()
        val crc = EspSdr.crc32(b, 0, length - 4)
        put32(b, length - 4, crc.toInt())
        return b
    }

    private fun put16(b: ByteArray, at: Int, value: Int) {
        b[at] = (value and 0xFF).toByte()
        b[at + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun put32(b: ByteArray, at: Int, value: Int) {
        b[at] = (value and 0xFF).toByte()
        b[at + 1] = ((value ushr 8) and 0xFF).toByte()
        b[at + 2] = ((value ushr 16) and 0xFF).toByte()
        b[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
