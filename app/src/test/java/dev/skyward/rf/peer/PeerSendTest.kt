package dev.skyward.rf.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What happens to a drive that was asked for.
 *
 * The phone holding the drive used to stop in four different ways and describe none of them: the
 * library is kept on your own devices, the file has gone, the drive is too large, or an exception
 * on the way out. The asking phone saw the same twenty seconds of silence for all four, and read
 * it as the other device refusing to answer. These tests pin the rule that every ending has words,
 * and that a slice of a real drive fits the link it is going over.
 */
class PeerSendTest {

    private fun session(points: Int): String {
        val sb = StringBuilder("""{"id":"1700000000000","name":"Drive","startedAt":1700000000000,"points":[""")
        repeat(points) { i ->
            if (i > 0) sb.append(',')
            sb.append(
                """{"lat":51.5001,"lon":-0.1201,"t":${1700000000000 + i * 3000},"score":72,""" +
                    """"lastWifi":"BT-Home-2G","bestWifiRssi":-61,"networks":[{"id":"aa:bb:cc:dd:ee:${i % 40}",""" +
                    """"name":"BT-Home-2G","rssi":-61}]}""",
            )
        }
        sb.append("]}")
        return sb.toString()
    }

    /** The message a slice actually travels in, as the link measures it. */
    private fun size(part: PeerProtocol.LogPart): Int =
        PeerProtocol.encode(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_LOGS,
                id = "abcdef",
                name = "Pixel 8 Pro",
                at = System.currentTimeMillis(),
                share = PeerProtocol.SHARE_OWN,
                part = part,
            ),
        ).toByteArray(Charsets.UTF_8).size

    @Test
    fun `a drive that is not there says which library it is not in`() {
        val own = PeerSend.plan(null, cap = 4_800, shareMode = PeerProtocol.SHARE_OWN, id = "1")
        val friend = PeerSend.plan(null, cap = 4_800, shareMode = PeerProtocol.SHARE_FRIEND, id = "1")
        assertTrue(own is PeerSend.Plan.Refused)
        assertTrue(friend is PeerSend.Plan.Refused)
        val why = (own as PeerSend.Plan.Refused).why
        val theirs = (friend as PeerSend.Plan.Refused).why
        assertEquals(PeerRefusal.libraryWhy(PeerProtocol.SHARE_OWN), why)
        assertNotEquals("a friend's phone and a missing file must not read the same", why, theirs)
        assertTrue("said \"$theirs\"", theirs.contains("friend"))
    }

    @Test
    fun `a link too narrow to frame a slice is not called an empty drive`() {
        val plan = PeerSend.plan(session(10), cap = 100, shareMode = PeerProtocol.SHARE_OWN, id = "1")
        assertTrue(plan is PeerSend.Plan.Refused)
        val why = (plan as PeerSend.Plan.Refused).why
        assertTrue("said \"$why\"", why.contains("narrow"))
        assertNotEquals("the file was there, so it is not empty", "the drive it offered is empty", why)
    }

    @Test
    fun `a drive is cut into slices that each fit the link they go over`() {
        val json = session(200)
        for (cap in listOf(800, 4_800)) {
            val plan = PeerSend.plan(json, cap, PeerProtocol.SHARE_OWN, "1700000000000")
            assertTrue("cap $cap: ${plan::class.simpleName}", plan is PeerSend.Plan.Slices)
            val parts = (plan as PeerSend.Plan.Slices).parts
            assertTrue("cap $cap: expected slices", parts.isNotEmpty())
            assertTrue(
                "cap $cap: a slice of ${parts.first().data.length} chars must fit the budget",
                parts.all { size(it) <= cap },
            )
            assertEquals("every slice agrees on the count", parts.size, parts.first().total)
            assertEquals("slices are numbered in order", parts.indices.toList(), parts.map { it.idx })
            assertEquals("the slices rebuild the file", json, PeerLogs.unpack(parts.map { it.data }))
        }
    }

    @Test
    fun `a narrower link makes more, smaller slices`() {
        val json = session(200)
        val narrow = PeerSend.plan(json, 800, PeerProtocol.SHARE_OWN, "1") as PeerSend.Plan.Slices
        val wide = PeerSend.plan(json, 4_800, PeerProtocol.SHARE_OWN, "1") as PeerSend.Plan.Slices
        assertTrue(
            "800-byte slices (${narrow.parts.size}) must outnumber 4 800-byte ones (${wide.parts.size})",
            narrow.parts.size > wide.parts.size,
        )
    }

    @Test
    fun `a drive too large for one transfer is refused rather than cut short`() {
        // Printable but patternless, so gzip cannot fold it and the transfer really is oversized.
        val random = java.util.Random(7)
        val json = buildString {
            repeat(250_000) { append((32 + random.nextInt(95)).toChar()) }
        }
        val plan = PeerSend.plan(json, 800, PeerProtocol.SHARE_OWN, "1")
        assertTrue("${plan::class.simpleName}", plan is PeerSend.Plan.Refused)
        assertTrue(
            "said \"${(plan as PeerSend.Plan.Refused).why}\"",
            plan.why.contains("too large"),
        )
    }
}
