package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerFileReceiverTest {

    private fun info(total: Int = 2) = PeerProtocol.FileInfo(
        id = "file-ab12",
        name = "report.csv",
        size = 100,
        sha256 = "0".repeat(64),
        total = total,
    )

    @Test
    fun `header and parts assemble into one complete file with its link`() {
        val receiver = PeerFileReceiver()
        assertTrue(receiver.header(info(), "AA:BB", now = 1_000L) is PeerFileReceiver.Update.Started)
        assertTrue(receiver.hasPending("AA:BB"))
        assertFalse(receiver.hasPending("CC:DD"))

        val first = receiver.part(PeerProtocol.FilePart("file-ab12", 0, "AAAA"), now = 1_001L)
        assertTrue(first is PeerFileReceiver.Update.Progress)
        assertEquals(1, (first as PeerFileReceiver.Update.Progress).filled)
        // A repeated part is not counted twice.
        assertTrue(receiver.part(PeerProtocol.FilePart("file-ab12", 0, "AAAA"), now = 1_002L) is PeerFileReceiver.Update.Progress)

        val last = receiver.part(PeerProtocol.FilePart("file-ab12", 1, "BBBB"), now = 1_003L)
        assertTrue(last is PeerFileReceiver.Update.Complete)
        last as PeerFileReceiver.Update.Complete
        assertEquals("AA:BB", last.link)
        assertEquals(listOf("AAAA", "BBBB"), last.parts)
        assertFalse(receiver.hasPending("AA:BB"))
    }

    @Test
    fun `a bad header is refused and an unknown part is dropped`() {
        val receiver = PeerFileReceiver()
        assertTrue(receiver.header(info(total = 0), "AA:BB") is PeerFileReceiver.Update.Refused)
        assertTrue(receiver.header(info().copy(id = " "), "AA:BB") is PeerFileReceiver.Update.Refused)
        assertNull(receiver.part(PeerProtocol.FilePart("missing", 0, "AAAA")))
        receiver.header(info(), "AA:BB")
        assertNull(receiver.part(PeerProtocol.FilePart("file-ab12", 0, "X".repeat(PeerFiles.PART_CHARS + 1))))
    }

    @Test
    fun `a quiet partial file is pruned after the timeout and only its own link is pending`() {
        val receiver = PeerFileReceiver(timeoutMs = 60_000L)
        receiver.header(info(), "AA:BB", now = 1_000L)
        assertTrue(receiver.hasPending("AA:BB"))
        receiver.prune(now = 60_999L)
        assertTrue(receiver.hasPending("AA:BB"))
        receiver.prune(now = 61_001L)
        assertFalse(receiver.hasPending("AA:BB"))
        assertNull(receiver.part(PeerProtocol.FilePart("file-ab12", 0, "AAAA"), now = 61_002L))
    }
}
