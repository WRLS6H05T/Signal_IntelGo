package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The size a snapshot is allowed to be, and the size of the frames it is cut into.
 *
 * A message is one write per tick, so its size is also its duration: at the default 23-byte MTU
 * the old 4 800-byte cap was ten seconds of the pipe for one snapshot.
 *
 * The frame arithmetic is the sharper edge. A GATT write carries an ATT PDU of at most MTU bytes,
 * and the PDU spends three of them on its operation and attribute handle before the value, so a
 * frame - header included - must not exceed MTU-3. This used to be computed as MTU-4, which made
 * every frame three bytes too long on any link below an MTU of 247: both stacks accept the write
 * and the far end truncates it, so the link reassembled nothing and read as a dead radio.
 */
class PeerBudgetTest {

    @Test
    fun `a frame header included fits one write at the default MTU`() {
        assertEquals(16, PeerBudget.payload(23))
        val frames = PeerFrames.split(ByteArray(200), PeerBudget.payload(23), 3)
        assertTrue("200 bytes still split", frames.isNotEmpty())
        assertTrue(
            "worst frame ${frames.maxOf { it.size }} bytes, a write carries ${23 - 3}",
            frames.all { it.size <= 23 - 3 },
        )
    }

    @Test
    fun `every frame of every MTU fits the write budget it was cut for`() {
        for (mtu in 23..517) {
            val frames = PeerFrames.split(ByteArray(600), PeerBudget.payload(mtu), 7)
            assertTrue("mtu $mtu produced no frames", frames.isNotEmpty())
            val oversized = frames.filter { it.size > mtu - 3 }
            assertTrue(
                "mtu $mtu: ${oversized.size} frames over ${mtu - 3} bytes, worst ${oversized.maxOfOrNull { it.size }}",
                oversized.isEmpty(),
            )
        }
    }

    @Test
    fun `the default MTU gives a snapshot that fits two seconds`() {
        assertEquals(800, PeerBudget.cap(23))
        assertEquals(PeerBudget.payload(23) * PeerBudget.FRAMES, PeerBudget.cap(23))
    }

    @Test
    fun `a negotiated MTU gets the whole cap`() {
        assertEquals(240, PeerBudget.payload(517))
        assertEquals(PeerBudget.CAP, PeerBudget.cap(517))
        assertEquals(PeerBudget.CAP, PeerBudget.cap(247))
    }

    @Test
    fun `a tiny MTU still leaves a message worth sending`() {
        assertEquals(16, PeerBudget.payload(10))
        assertEquals(800, PeerBudget.cap(16))
    }
}
