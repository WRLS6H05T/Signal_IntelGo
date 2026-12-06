package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the asking phone is told when the device with the drive will not send it.
 *
 * The refusing phone said nothing at all: a friend's library and a file that had gone both
 * returned from the send path in silence, so the asking phone waited out its twenty seconds and
 * reported the other device's silence - the same line it shows for a request lost on the way.
 * These tests pin the two things that separate a refusal from a lost request: the words differ by
 * cause, and the wait ends the moment the refusal arrives.
 */
class PeerRefusalTest {

    @Test
    fun `a friend's library says so, rather than blaming the link`() {
        val why = PeerRefusal.libraryWhy(PeerProtocol.SHARE_FRIEND)
        assertTrue("said \"$why\"", why.contains("friend"))
        assertNotEquals(
            "a friend and a missing file must not read the same",
            why,
            PeerRefusal.libraryWhy(PeerProtocol.SHARE_OWN),
        )
    }

    @Test
    fun `an own-devices library that came up empty is the file, not the setting`() {
        val why = PeerRefusal.libraryWhy(PeerProtocol.SHARE_OWN)
        assertFalse("said \"$why\"", why.contains("friend"))
        assertTrue("said \"$why\"", why.contains("no longer"))
    }

    @Test
    fun `the refusal for the drive that was asked for ends the wait`() {
        assertTrue(PeerRefusal.answers("1700000000000", "1700000000000"))
    }

    @Test
    fun `a refusal for another drive leaves this fetch waiting`() {
        assertFalse(PeerRefusal.answers("1700000000000", "1700000000001"))
    }

    @Test
    fun `nothing was asked for, so no refusal answers it`() {
        assertFalse(PeerRefusal.answers("", "1700000000000"))
        assertFalse(PeerRefusal.answers("", ""))
    }

    @Test
    fun `a refusal travels with the reason the other card shows`() {
        val back = PeerProtocol.decode(
            PeerProtocol.encode(
                PeerProtocol.Message(
                    kind = PeerProtocol.KIND_LOGS,
                    share = PeerProtocol.SHARE_FRIEND,
                    refuse = "1700000000000",
                    refuseWhy = PeerRefusal.libraryWhy(PeerProtocol.SHARE_FRIEND),
                ),
            ),
        )
        assertEquals("1700000000000", back?.refuse)
        assertEquals(PeerRefusal.libraryWhy(PeerProtocol.SHARE_FRIEND), back?.refuseWhy)
        // Data about the refusing phone, not a request: nothing on the wire asks for anything.
        assertEquals(false, back?.wantList)
        assertEquals("", back?.want)
    }
}
