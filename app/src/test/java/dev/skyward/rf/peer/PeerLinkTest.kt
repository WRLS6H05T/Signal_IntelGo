package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * One send side per link.
 *
 * A tablet that serves a phone and a desk has two centrals on one radio, and everything here used
 * to be per phone: a second central's subscription overwrote the first's, one MTU was shared by
 * both, and one outbox meant one link was written to per tick. These pin the split, because none
 * of it is visible without three devices on a desk.
 */
class PeerLinkTest {

    private fun sweep(items: Int = 5) = PeerProtocol.Message(
        kind = PeerProtocol.KIND_SKY,
        id = "abc123",
        name = "Pixel",
        at = 1_700_000_000_000L,
        wifi = (1..items).map {
            PeerProtocol.Ap(
                id = String.format(Locale.US, "aa:bb:cc:dd:ee:%02d", it),
                name = "Network name number $it",
                rssi = -40 - it,
                ch = 1,
            )
        },
    )

    private fun drain(link: PeerLink): List<ByteArray> = buildList {
        while (true) add(link.take() ?: break)
    }

    @Test
    fun `a message is framed for the link it is going down`() {
        val narrow = PeerLink("aa", central = false).apply { mtu = 23 }
        val wide = PeerLink("bb", central = true).apply { mtu = 517 }
        val message = sweep()

        assertTrue(narrow.offer(message))
        assertTrue(wide.offer(message))

        val narrowFrames = drain(narrow)
        val wideFrames = drain(wide)
        // A frame, header included, is one ATT write: the value budget is the MTU less three.
        assertTrue("every frame fits one write on the narrow link", narrowFrames.all { it.size <= 23 - 3 })
        assertTrue("every frame fits one write on the wide link", wideFrames.all { it.size <= 517 - 3 })
        // The same message costs the slow link many more ticks; that is what the pacing is for.
        assertTrue(narrowFrames.size > wideFrames.size)
    }

    @Test
    fun `the cap follows the link, so a busy sweep fits one and not the other`() {
        val narrow = PeerLink("aa", central = false).apply { mtu = 23 }   // cap 800
        val wide = PeerLink("bb", central = true).apply { mtu = 517 }     // cap 4 800
        val busy = sweep(items = 14)                                     // about 1.3 kB

        assertTrue(wide.cap > narrow.cap)
        assertTrue(wide.offer(busy))
        assertFalse("a sweep over the slow link's cap is refused", narrow.offer(busy))
        // Refused means nothing is queued: no half a message waiting to be sent as the whole.
        assertTrue(narrow.isEmpty())
    }

    @Test
    fun `a wedged link drops its own sweep and leaves the neighbour's alone`() {
        val phone = PeerLink("phone", central = true)
        val desk = PeerLink("desk", central = false)
        phone.offerSweep(sweep())
        desk.offerSweep(sweep())

        var gaveUp = false
        repeat(50) { gaveUp = phone.refused(limit = 50) }

        assertTrue(gaveUp)
        assertTrue(phone.isEmpty())
        assertFalse("the desk's queue is not the phone's to clear", desk.isEmpty())
    }

    @Test
    fun `a sweep replaces a sweep but never a message already queued`() {
        val link = PeerLink("phone", central = true)
        assertTrue(link.offerSweep(sweep()))
        assertFalse("a second sweep waits its turn", link.offerSweep(sweep()))

        val empty = PeerLink("other", central = true)
        val answer = PeerProtocol.Message(kind = PeerProtocol.KIND_SKY, id = "abc123", name = "Desk", at = 1L, sats = 7)
        assertTrue(empty.offer(answer))
        assertFalse(empty.offerSweep(sweep()))
        // What comes off the queue is the message that was there and nothing else: decode it back
        // to be sure the refused sweep did not sneak a frame in ahead of it.
        val asm = PeerFrames.Assembler()
        val back = drain(empty).mapNotNull { asm.add(it) }.firstOrNull()
            ?: throw AssertionError("the queued message never reassembled")
        val decoded = PeerProtocol.decode(String(back, Charsets.UTF_8))
        assertEquals("the queued message is still the one that was there", 7, decoded?.sats)
        assertTrue("and it carries no sweep", decoded?.wifi.isNullOrEmpty())
    }

    private fun named(name: String) = PeerProtocol.Message(
        kind = PeerProtocol.KIND_SKY,
        id = "abc123",
        name = name,
        at = 1_700_000_000_000L,
        wifi = (1..4).map {
            PeerProtocol.Ap(
                id = String.format(Locale.US, "aa:bb:cc:dd:ee:%02d", it),
                name = "Net $it",
                rssi = -50 - it,
                ch = 6,
            )
        },
    )

    /**
     * What one assembler did with two links sending at once.
     *
     * Every link numbers its first message 1, so both streams landed on the same id in the one
     * assembler a phone used to have. Each sequence slot went to whichever frame arrived first and
     * the other message was lost whole - while both links reported a live connection, which is
     * exactly a peer that is linked and has nothing to say.
     */
    @Test
    fun `one assembler loses a message two links are sending at once`() {
        val phone = PeerLink("phone", central = true).apply { mtu = 23 }
        val desk = PeerLink("desk", central = false).apply { mtu = 23 }
        // Equal-length names, so both messages cut into the same number of frames.
        assertTrue(phone.offer(named("Pixel1")))
        assertTrue(desk.offer(named("Desk11")))
        val a = drain(phone)
        val b = drain(desk)
        assertEquals("both messages cost the same frames", a.size, b.size)
        assertTrue("the messages span more than one frame", a.size > 1)

        val shared = PeerFrames.Assembler()
        var finished = 0
        for (i in a.indices) {
            if (shared.add(a[i]) != null) finished++
            if (shared.add(b[i]) != null) finished++
        }
        assertEquals("one of the two messages is lost", 1, finished)
    }

    @Test
    fun `each link reassembles its own message`() {
        val phone = PeerLink("phone", central = true).apply { mtu = 23 }
        val desk = PeerLink("desk", central = false).apply { mtu = 23 }
        assertTrue(phone.offer(named("Pixel1")))
        assertTrue(desk.offer(named("Desk11")))
        val a = drain(phone)
        val b = drain(desk)

        val names = HashMap<String, String>()
        for (i in 0 until maxOf(a.size, b.size)) {
            a.getOrNull(i)?.let { frame ->
                phone.assembler.add(frame)?.let {
                    names["phone"] = PeerProtocol.decode(String(it, Charsets.UTF_8))?.name.orEmpty()
                }
            }
            b.getOrNull(i)?.let { frame ->
                desk.assembler.add(frame)?.let {
                    names["desk"] = PeerProtocol.decode(String(it, Charsets.UTF_8))?.name.orEmpty()
                }
            }
        }
        assertEquals("Pixel1", names["phone"])
        assertEquals("Desk11", names["desk"])
    }

    /**
     * What a link that cannot carry says about itself.
     *
     * A queued message used to be indistinguishable from a sent one: the queue could wait for a
     * subscription that never came, and nothing on the card moved. The queue's age is what the
     * card's warning is measured from, and a link that has heard something is not one-way.
     */
    @Test
    fun `a queued message dates the link, and hearing one clears the warning`() {
        val link = PeerLink("desk", central = false)
        assertEquals("nothing queued yet", 0L, link.queuedAt)
        assertTrue(link.offer(sweep()))
        assertTrue("queuing is what the warning is measured from", link.queuedAt > 0L)
        assertEquals("nothing has arrived from the far end", 0, link.heard)

        link.toldStuck = true
        link.noteHeard()
        assertEquals(1, link.heard)
        assertFalse("a link that answers is not stuck", link.toldStuck)
    }

    @Test
    fun `a refused write during a file is cleared by the timeout while frames stay queued`() {
        val link = PeerLink("phone", central = true).apply { mtu = 23 }
        val info = PeerProtocol.FileInfo(
            id = "file-ab12",
            name = "report.csv",
            size = 100,
            sha256 = "0".repeat(64),
            total = 2,
        )
        val parts = listOf(
            PeerProtocol.FilePart("file-ab12", 0, "A".repeat(20)),
            PeerProtocol.FilePart("file-ab12", 1, "B".repeat(20)),
        )
        assertTrue(link.startTransfer(info, parts))
        assertEquals(info, link.nextHeader())
        assertNull("the header is sent once", link.nextHeader())
        val header = PeerProtocol.Message(
            kind = PeerProtocol.KIND_FILE,
            id = "abc123",
            name = "Pixel",
            at = 1L,
            fileInfo = info,
        )
        assertTrue(link.offer(header))
        link.notePartQueued(1_000L)

        // A refused write puts its chunk back, so the link is not idle; refused() must not clear
        // the queue during a transfer, so the transfer timeout is what has to rescue it.
        val chunk = link.take() ?: throw AssertionError("nothing was framed")
        link.putBack(chunk)
        assertFalse(link.idle())
        repeat(50) { assertFalse(link.refused(limit = 50)) }
        assertTrue(link.hasTransfer())
        assertFalse(link.isEmpty())

        // Before the timeout, nothing is cleared.
        assertNull(link.expireTransfer(now = 30_999L, gapMs = 30_000L))
        assertTrue(link.hasTransfer())
        assertFalse(link.isEmpty())

        // At the timeout the transfer and its stuck queue both clear, even though it was never idle.
        assertEquals("report.csv", link.expireTransfer(now = 31_000L, gapMs = 30_000L)?.name)
        assertFalse(link.hasTransfer())
        assertTrue(link.isEmpty())

        // The link can carry a new message after that.
        assertTrue(link.offer(PeerProtocol.Message(kind = PeerProtocol.KIND_SKY, id = "abc123", name = "Pixel", at = 2L)))
    }

    @Test
    fun `the two ends of a chain negotiate different MTUs`() {
        val phone = PeerLink("phone", central = true)
        val desk = PeerLink("desk", central = false)
        phone.mtu = 517
        desk.mtu = 23
        assertNotEquals(phone.payload, desk.payload)
        assertEquals(240, phone.payload)
        assertEquals(16, desk.payload)
    }
}
