package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which link a fetched drive is asked on.
 *
 * The request went to "primary" - the link this phone dialled, or the first it had - while the
 * list on screen came from whichever peer offered one last. With three devices those differ: the
 * middle device shows the phone's list and its first link is the desk, which offers no drives and
 * answers no request. The fetch was written to a device that never had the file, and twenty
 * seconds later the card said the other device had not sent it.
 */
class PeerOffersTest {

    @Test
    fun `a drive is asked on the link that offered it, not on the first one up`() {
        val offers = PeerOffers()
        offers.offered("desk", emptyList())
        offers.offered("phone", listOf("1700000000001", "1700000000002"))

        assertEquals("phone", offers.sourceOf("1700000000001"))
        assertEquals("phone", offers.sourceOf("1700000000002"))
        assertNull("the desk never offered a drive", offers.sourceOf("desk"))
    }

    /**
     * An offer with nothing in it is an answer, and it has to clear what the device used to hold.
     *
     * A phone set to share with a friend offers no drives, and its list used to be dropped on
     * arrival rather than recorded: the other card kept names it could no longer fetch and said
     * nothing had been offered at all, which read as a button that did not work.
     */
    @Test
    fun `a device that now offers nothing keeps nothing`() {
        val offers = PeerOffers()
        offers.offered("phone", listOf("a", "b"))
        offers.offered("phone", emptyList())
        assertNull("an empty offer is still an answer", offers.sourceOf("a"))
        assertNull(offers.sourceOf("b"))
    }

    @Test
    fun `a drive the link no longer lists is not asked for there`() {
        val offers = PeerOffers()
        offers.offered("phone", listOf("a", "b"))
        offers.offered("phone", listOf("a"))

        assertEquals("phone", offers.sourceOf("a"))
        assertNull("b was deleted on the phone", offers.sourceOf("b"))
    }

    @Test
    fun `a link that goes takes its offers with it`() {
        val offers = PeerOffers()
        offers.offered("tablet", listOf("a", "b"))
        offers.dropped("tablet")

        assertNull(offers.sourceOf("a"))
        assertNull(offers.sourceOf("b"))
    }

    @Test
    fun `one link's offer does not become another link's`() {
        val offers = PeerOffers()
        offers.offered("phone", listOf("a"))
        offers.offered("tablet", listOf("b"))
        offers.dropped("phone")

        assertNull("the phone's drive went with the phone", offers.sourceOf("a"))
        assertEquals("the tablet's is still there", "tablet", offers.sourceOf("b"))
    }

    @Test
    fun `a list from a link that is already gone attributes nothing`() {
        val offers = PeerOffers()
        offers.offered("", listOf("a"))

        assertNull(offers.sourceOf("a"))
    }
}
