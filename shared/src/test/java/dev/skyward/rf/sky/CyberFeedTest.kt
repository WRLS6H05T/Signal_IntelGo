package dev.skyward.rf.sky

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The live cyber attack layer reads Check Point's public threat map stream. The sample below is
 * the documented shape of one `attack` event: a source and destination with coordinates.
 */
class CyberFeedTest {

    private val event = """
        {"a_c":2,"a_n":"NULL Encoding detected within a HTTP request","a_t":"exploit",
         "d_co":"BR","d_la":-15.597,"d_lo":-56.0958,"d_s":"MT",
         "s_co":"US","s_lo":-97.822,"s_la":37.751,"s_s":null,"t":null}
    """.trimIndent()

    @Test
    fun `one attack event becomes a source to target arc`() {
        val a = CyberThreatSource.parseAttack(event, id = "e1", at = 1234L)
        assertTrue(a != null)
        a!!
        assertEquals("e1", a.id)
        assertEquals(1234L, a.at)
        assertEquals("exploit", a.kind)
        assertEquals("NULL Encoding detected within a HTTP request", a.name)
        assertEquals("US", a.srcCountry)
        assertEquals("BR", a.dstCountry)
        assertEquals(37.751, a.srcLat, 0.0001)
        assertEquals(-97.822, a.srcLon, 0.0001)
        assertEquals(-15.597, a.dstLat, 0.0001)
        assertEquals(-56.0958, a.dstLon, 0.0001)
        assertEquals(2, a.count)
    }

    @Test
    fun `an event with no usable points is dropped`() {
        assertNull(CyberThreatSource.parseAttack("""{"a_t":"malware","s_la":null,"s_lo":null}"""))
        assertNull(CyberThreatSource.parseAttack("not json"))
        assertNull(CyberThreatSource.parseAttack("""{"s_la":95.0,"s_lo":0,"d_la":0,"d_lo":0}"""))
    }

    @Test
    fun `a great circle point starts at the source and ends at the target`() {
        val start = greatCirclePoint(37.751, -97.822, -15.597, -56.0958, 0.0)
        val end = greatCirclePoint(37.751, -97.822, -15.597, -56.0958, 1.0)
        assertEquals(37.751, start.first, 0.0001)
        assertEquals(-97.822, start.second, 0.0001)
        assertEquals(-15.597, end.first, 0.0001)
        assertEquals(-56.0958, end.second, 0.0001)

        // A quarter turn east along the equator passes through 45 degrees east.
        val mid = greatCirclePoint(0.0, 0.0, 0.0, 90.0, 0.5)
        assertTrue(abs(mid.first) < 1e-6)
        assertEquals(45.0, mid.second, 1e-4)
    }
}
