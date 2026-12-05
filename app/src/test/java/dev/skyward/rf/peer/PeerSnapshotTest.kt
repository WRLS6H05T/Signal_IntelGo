package dev.skyward.rf.peer

import dev.skyward.rf.core.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * What one device sends the other on a busy street.
 *
 * Twenty networks, twenty advertisers, a board's slice and the shared intel come to more than the
 * fixed cap this used to be assembled against, and a message over the cap was dropped whole - so
 * the other end saw no fix, no sweep and no intel at all and the link looked dead. These pin the
 * trim: the fix and the intel are the last things given up, and the totals never shrink.
 */
class PeerSnapshotTest {

    private fun aps(n: Int) = (1..n).map {
        PeerProtocol.Ap(
            id = String.format(Locale.US, "aa:bb:cc:dd:%02x:%02x", it, (it * 3) % 255),
            name = "Network name number $it",
            rssi = -40 - it,
            ch = it % 11 + 1,
        )
    }

    private fun devices(n: Int) = (1..n).map {
        PeerProtocol.Device(
            id = String.format(Locale.US, "de:ad:be:ef:%02x:%02x", it, it),
            name = "Gadget $it",
            rssi = -60 - it,
        )
    }

    private fun intel(n: Int = 8) = (1..n).map {
        PeerProtocol.Entity(
            layer = "SATELLITE",
            id = "2554$it",
            name = "STARLINK-$it",
            lat = 51.5 + it / 100.0,
            lon = -0.12,
        )
    }

    private fun build(cap: Int) = PeerSnapshot.build(
        cap = cap,
        id = "a1b2c3",
        name = "Pixel 8 Pro",
        at = 1_700_000_000_000L,
        fix = LatLon(51.5, -0.12),
        sats = 9,
        wifi = aps(20),
        ble = devices(20),
        wifiTotal = 300,
        bleTotal = 200,
        gpsUsed = true,
        cellUsed = true,
        boardWifi = aps(10),
        boardBle = devices(10),
        boardWifiTotal = 120,
        boardBleTotal = 90,
        recording = true,
        recordName = "evening loop",
        entities = intel(),
        entityTotal = 1_400,
    )

    private fun size(message: PeerProtocol.Message) =
        PeerProtocol.encode(message).toByteArray(Charsets.UTF_8).size

    @Test
    fun `a busy snapshot is bigger than the fixed cap used to allow`() {
        val untrimmed = build(cap = Int.MAX_VALUE)!!
        assertTrue(
            "a full snapshot measures ${size(untrimmed)} bytes, cap is ${PeerBudget.CAP}",
            size(untrimmed) > PeerBudget.CAP,
        )
        assertEquals(20, untrimmed.wifi.size)
        assertEquals(8, untrimmed.entities.size)
    }

    @Test
    fun `it is trimmed to the cap instead of being dropped`() {
        val message = build(PeerBudget.CAP)!!
        assertTrue("${size(message)} must fit ${PeerBudget.CAP}", size(message) <= PeerBudget.CAP)
        assertEquals(51.5, message.lat!!, 0.0001)
        // The totals are the table, not the sample: trimming must not shrink them.
        assertEquals(300, message.wifiTotal)
        assertEquals(200, message.bleTotal)
        assertEquals(1_400, message.entityTotal)
        // Intel is the last list given up, so all of it still travels.
        assertEquals(8, message.entities.size)
    }

    @Test
    fun `a slow link keeps the fix and the intel and gives up the sample`() {
        val cap = PeerBudget.cap(23)
        val message = build(cap)!!
        assertTrue("${size(message)} must fit $cap", size(message) <= cap)
        assertEquals(51.5, message.lat!!, 0.0001)
        assertTrue("the intel must survive the trim", message.entities.isNotEmpty())
        assertEquals(1_400, message.entityTotal)
    }

    @Test
    fun `a cap nothing can fit returns nothing rather than an oversized message`() {
        assertNull(build(120))
    }
}
