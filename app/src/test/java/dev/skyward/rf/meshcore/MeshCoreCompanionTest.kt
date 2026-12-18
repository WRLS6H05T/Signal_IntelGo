package dev.skyward.rf.meshcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The direct WADAMESH companion link: the `<` / `>` framing on TCP 5000, the contact record,
 * and a full exchange against a stand-in radio on loopback.
 */
class MeshCoreCompanionTest {

    private fun u16le(n: Int) = byteArrayOf('<'.code.toByte(), (n and 0xFF).toByte(), ((n shr 8) and 0xFF).toByte())

    private fun put32(buf: ByteArray, at: Int, value: Int) {
        buf[at] = (value and 0xFF).toByte()
        buf[at + 1] = ((value shr 8) and 0xFF).toByte()
        buf[at + 2] = ((value shr 16) and 0xFF).toByte()
        buf[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun contactFrame(
        pubkey: ByteArray,
        type: Int = 2,
        name: String = "Roof Repeater",
        lat: Double = 51.5,
        lon: Double = -0.12,
    ): ByteArray {
        val f = ByteArray(MeshCoreFrames.CONTACT_FRAME)
        f[0] = MeshCoreFrames.RESP_CONTACT.toByte()
        System.arraycopy(pubkey, 0, f, 1, 32)
        f[33] = type.toByte()
        f[34] = 0
        f[35] = 0xFF.toByte()
        val n = name.toByteArray(Charsets.UTF_8)
        System.arraycopy(n, 0, f, 100, n.size)
        put32(f, 132, 1_760_000_000)
        put32(f, 136, (lat * 1_000_000).toInt())
        put32(f, 140, (lon * 1_000_000).toInt())
        return f
    }

    private fun selfInfoFrame(pubkey: ByteArray, name: String = "My Radio"): ByteArray {
        val body = ByteArray(58 + name.length)
        body[0] = MeshCoreFrames.RESP_SELF_INFO.toByte()
        System.arraycopy(pubkey, 0, body, 4, 32)
        put32(body, 36, (34.05 * 1_000_000).toInt())
        put32(body, 40, (-118.25 * 1_000_000).toInt())
        System.arraycopy(name.toByteArray(), 0, body, 58, name.length)
        return body
    }

    @Test
    fun `commands use the angle bracket frame with a little-endian length`() {
        val frame = MeshCoreFrames.encodeCommand(byteArrayOf(0x04))
        assertEquals(4, frame.size)
        assertEquals('<'.code.toByte(), frame[0])
        assertEquals(1, frame[1].toInt() and 0xFF)
        assertEquals(0, frame[2].toInt() and 0xFF)
        assertEquals(0x04.toByte(), frame[3])
    }

    @Test
    fun `app start carries the app name at offset eight`() {
        val cmd = MeshCoreFrames.commandAppStart("Signal_IntelGo")
        assertEquals(MeshCoreFrames.CMD_APP_START, cmd[0].toInt())
        assertTrue(String(cmd, 8, cmd.size - 8, Charsets.UTF_8).startsWith("Signal"))
        assertEquals(0x00, cmd[1].toInt())
    }

    @Test
    fun `a contact record becomes a positioned repeater advert`() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val advert = MeshCoreFrames.parseContact(contactFrame(key, type = 2, name = "Roof Repeater"))
        assertNotNull(advert)
        advert!!
        assertEquals(MeshCore.Role.REPEATER, advert.role)
        assertEquals("Roof Repeater", advert.name)
        assertEquals(51.5, advert.lat!!, 1e-6)
        assertEquals(-0.12, advert.lon!!, 1e-6)
        assertEquals(1_760_000_000_000L, advert.at)
        // A flood-mode contact (path length 0xFF) has no direct path yet.
        assertEquals(0, advert.hops)
    }

    @Test
    fun `a contact with zero coordinates is listed without a position`() {
        val key = ByteArray(32) { 7 }
        val advert = MeshCoreFrames.parseContact(contactFrame(key, type = 3, lat = 0.0, lon = 0.0))
        assertNotNull(advert)
        assertNull(advert!!.lat)
        assertNull(advert.lon)
        assertEquals(MeshCore.Role.ROOM, advert.role)
    }

    @Test
    fun `self info gives the radio own node and name`() {
        val key = ByteArray(32) { (it + 10).toByte() }
        val advert = MeshCoreFrames.parseSelfInfo(selfInfoFrame(key))
        assertNotNull(advert)
        advert!!
        assertEquals("My Radio", advert.name)
        assertEquals(34.05, advert.lat!!, 1e-6)
        assertEquals(-118.25, advert.lon!!, 1e-6)
    }

    @Test
    fun `an address defaults to companion port 5000`() {
        assertEquals("192.168.1.42" to 5000, MeshCoreFrames.parseAddress("192.168.1.42"))
        assertEquals("192.168.1.42" to 5000, MeshCoreFrames.parseAddress(" http://192.168.1.42/ "))
        assertEquals("mesh.local" to 6000, MeshCoreFrames.parseAddress("mesh.local:6000"))
        assertNull(MeshCoreFrames.parseAddress(""))
    }

    @Test
    fun `the link connects sends app start and reads contacts from a stand-in radio`() {
        val server = ServerSocket(0)
        val seenCommands = AtomicReference("")
        val key = ByteArray(32) { (it + 3).toByte() }
        val radio = thread(isDaemon = true) {
            server.accept().use { s ->
                s.soTimeout = 5_000
                val input = BufferedInputStream(s.getInputStream())
                val output = BufferedOutputStream(s.getOutputStream())
                val cmd = ByteArray(200)
                val n = input.read(cmd)
                if (n > 0) seenCommands.set(String(cmd, 0, n, Charsets.ISO_8859_1))
                fun reply(payload: ByteArray) {
                    output.write('>'.code)
                    output.write(payload.size and 0xFF)
                    output.write((payload.size shr 8) and 0xFF)
                    output.write(payload)
                    output.flush()
                }
                reply(selfInfoFrame(key))
                reply(byteArrayOf(MeshCoreFrames.RESP_CONTACTS_START.toByte(), 1, 0, 0, 0))
                reply(contactFrame(key, type = 2, name = "Linked Repeater"))
                reply(byteArrayOf(MeshCoreFrames.RESP_END_OF_CONTACTS.toByte(), 0, 0, 0, 0))
                Thread.sleep(500)
            }
        }
        val got = AtomicReference<MeshCore.Advert?>(null)
        val connected = CountDownLatch(1)
        val link = MeshCoreCompanion(
            onAdvert = { advert -> if (advert.name == "Linked Repeater") got.set(advert) },
            onStatus = { phase, _ -> if (phase == MeshCoreCompanion.Phase.CONNECTED) connected.countDown() },
        )
        try {
            link.start("127.0.0.1:${server.localPort}")
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            // Allow the contact frames right behind END to be ingested.
            val deadline = System.currentTimeMillis() + 2_000
            while (got.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertNotNull(got.get())
            assertEquals("Linked Repeater", got.get()!!.name)
            // The first bytes on the wire are the APP_START frame for a 14-byte app name.
            assertTrue(seenCommands.get().startsWith("<"))
            assertEquals('<'.code.toChar(), seenCommands.get()[0])
        } finally {
            link.stop()
            server.close()
            radio.join(2_000)
        }
    }
}
