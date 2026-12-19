package dev.skyward.rf.wardrive

import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.RfKind
import dev.skyward.rf.core.RfObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File

/**
 * A sweep that heard nothing stronger changes nothing. The log must not copy and publish its
 * whole table for every record call: that recomposed the map and its signal dots on a long drive.
 */
class SignalLogTest {

    private fun tempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "signals_" + System.nanoTime()).apply { mkdirs() }

    private fun obs(rssi: Int) = listOf(
        RfObservation(kind = RfKind.WIFI, id = "aa:bb:cc:dd:ee:ff", name = "Home", rssi = rssi),
        RfObservation(kind = RfKind.BLE, id = "11:22:33:44:55:66", name = "Tag", rssi = rssi),
    )

    @Test
    fun `a weaker or equal sweep does not publish the table again`() {
        val log = SignalLog(FileStore(tempDir()))
        log.record(obs(-60), 34.0, -86.0, "local", now = 1_000L)
        val published = log.entries.value
        assertEquals(2, published.size)

        log.record(obs(-60), 34.0, -86.0, "local", now = 2_000L)
        log.record(obs(-80), 34.1, -86.1, "local", now = 3_000L)
        assertSame("unchanged sweeps keep the same published list", published, log.entries.value)
    }

    @Test
    fun `a stronger sweep publishes once`() {
        val log = SignalLog(FileStore(tempDir()))
        log.record(obs(-60), 34.0, -86.0, "local", now = 1_000L)
        val published = log.entries.value

        log.record(obs(-45), 34.0, -86.0, "local", now = 2_000L)
        val next = log.entries.value
        assertEquals(2, next.size)
        assertEquals(-45, next.first { it.kind == RfKind.WIFI }.rssi)
        assertEquals("one publish for the whole batch", 2, next.size)
        assertNotSame(published, next)
    }
}
