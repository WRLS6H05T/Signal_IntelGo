package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What one device's drive list may put on the link.
 *
 * OFFER MINE did nothing at all on a link that had not negotiated a larger MTU. The list was built
 * at full size and handed to `PeerLink.offer`, which refuses an over-budget message whole, and
 * nothing said it had been refused: twelve drives are about 1.9 kB against an 800-byte budget. The
 * list is now measured and trimmed, and these tests pin both halves of that - as many drives as
 * fit, newest first, and an empty library still offered as an answer.
 */
class PeerLogListTest {

    private fun drive(id: String, at: Long, name: String = "Drive $id") = PeerProtocol.LogInfo(
        id = id,
        name = name,
        at = at,
        points = 412,
        km = 12.345678,
        wifi = 812,
        ble = 233,
        best = 88,
    )

    private fun library(count: Int): List<PeerProtocol.LogInfo> =
        (1..count).map { drive("17596600000$it", 1_759_660_000_000L + it * 86_400_000L) }

    private fun size(message: PeerProtocol.Message): Int =
        PeerProtocol.encode(message).toByteArray(Charsets.UTF_8).size

    @Test
    fun `a list is trimmed to the link's budget, newest first`() {
        val logs = library(12)
        val message = PeerLogList.fit(
            cap = 800,
            id = "abcdef",
            name = "Pixel 8 Pro",
            share = PeerProtocol.SHARE_OWN,
            logs = logs,
            at = 1_759_660_000_000L,
        )
        assertTrue("a list that will not fit must still carry what does", message != null)
        val kept = message!!.logs
        assertTrue("kept ${kept.size} of 12", kept.isNotEmpty() && kept.size < 12)
        assertTrue("a trimmed list is still the list", message.offers)
        assertTrue("sent ${size(message)} bytes against a cap of 800", size(message) <= 800)
        assertEquals("the newest drive is the one most likely wanted", logs.last().id, kept.first().id)
        assertEquals("nothing is reordered behind the newest", kept.map { it.id }, logs.reversed().take(kept.size).map { it.id })
    }

    @Test
    fun `a negotiated link carries the whole list`() {
        val logs = library(12)
        val message = PeerLogList.fit(4_800, "abcdef", "Pixel 8 Pro", PeerProtocol.SHARE_OWN, logs, 1_759_660_000_000L)
        assertEquals(12, message?.logs?.size)
        assertTrue("sent ${message?.let { size(it) }} bytes against a cap of 4 800", size(message!!) <= 4_800)
    }

    @Test
    fun `a library with nothing in it is still an answer`() {
        val message = PeerLogList.fit(800, "abcdef", "Pixel 8 Pro", PeerProtocol.SHARE_OWN, emptyList(), 1_759_660_000_000L)
        assertTrue("an empty offer tells the other phone there is nothing to fetch", message != null)
        assertTrue(message!!.logs.isEmpty())
        assertTrue("the empty list is marked as the list it is", message.offers)
    }

    /**
     * An empty answer has to survive the wire as an answer.
     *
     * The receiving card could not tell a phone with no drives from a phone that had never said
     * anything: both read "Nothing offered yet", and the drives it used to offer were never
     * forgotten. The flag is additive, so a build that does not set it is still read for whatever
     * drives it carries.
     */
    @Test
    fun `an empty answer keeps its flag over the wire`() {
        val message = PeerLogList.fit(800, "abcdef", "Pixel 8 Pro", PeerProtocol.SHARE_OWN, emptyList(), 1_759_660_000_000L)
        val back = PeerProtocol.decode(PeerProtocol.encode(message!!))
        assertEquals("an empty answer survives as an answer", true, back?.offers)
        assertTrue(back!!.logs.isEmpty())
    }

    @Test
    fun `a link that cannot carry one drive is said so, not sent empty`() {
        assertNull(
            "an empty list would tell the other phone this device has no drives",
            PeerLogList.fit(300, "abcdef", "Pixel 8 Pro", PeerProtocol.SHARE_OWN, library(3), 1_759_660_000_000L),
        )
    }

    @Test
    fun `the list names at most twelve drives`() {
        val message = PeerLogList.fit(4_800, "abcdef", "Pixel 8 Pro", PeerProtocol.SHARE_OWN, library(40), 1_759_660_000_000L)
        assertEquals(PeerLogList.MAX_LIST, message?.logs?.size)
    }
}
