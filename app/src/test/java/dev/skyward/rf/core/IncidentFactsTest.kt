package dev.skyward.rf.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * What the traffic provider's own numbers read as on the card.
 *
 * A delay of 840 seconds and a severity of 3 are not facts a person reads at a windscreen mount,
 * and the day is missing entirely from a clear time that lands after midnight. These are the
 * three conversions, pinned, because they are the difference between the key buying a picture of
 * the road and buying a number nobody can use.
 */
class IncidentFactsTest {

    /** Local noon, [daysAhead] days out: any hour put beside it is on the same day. */
    private fun noon(daysAhead: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 12)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, daysAhead)
    }.timeInMillis

    private fun clock(at: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(at))

    @Test
    fun `a delay reads as time, and no delay reads as nothing`() {
        assertEquals("", IncidentFacts.delay(0))
        assertEquals("", IncidentFacts.delay(-5))
        assertEquals("under a minute", IncidentFacts.delay(30))
        assertEquals("1 min", IncidentFacts.delay(90))
        assertEquals("59 min", IncidentFacts.delay(3_599))
        assertEquals("1 h", IncidentFacts.delay(3_600))
        assertEquals("1 h 30 min", IncidentFacts.delay(5_400))
        assertEquals("2 h", IncidentFacts.delay(7_200))
    }

    @Test
    fun `severity is the provider's own bucket, and undefined is not a word`() {
        assertEquals("", IncidentFacts.severity(0))
        assertEquals("minor", IncidentFacts.severity(1))
        assertEquals("moderate", IncidentFacts.severity(2))
        assertEquals("major", IncidentFacts.severity(3))
        assertEquals("", IncidentFacts.severity(4))
    }

    @Test
    fun `a clear time says the day when it is not today`() {
        val now = noon()
        assertEquals("", IncidentFacts.clears(0, now))
        assertEquals("a clock time is enough today", clock(now + 2 * 3_600_000L), IncidentFacts.clears(now + 2 * 3_600_000L, now))
        assertEquals(
            "tomorrow's clock alone would read as this morning",
            clock(now + 36 * 3_600_000L) + " +2d",
            IncidentFacts.clears(now + 36 * 3_600_000L, now),
        )
        assertEquals(
            "a week out is still a time and a day count",
            clock(now + 7 * 86_400_000L) + " +7d",
            IncidentFacts.clears(now + 7 * 86_400_000L, now),
        )
    }

    @Test
    fun `a clear time already behind us is not a day ahead`() {
        val now = noon()
        assertEquals(
            "a provider keeps a closure whose end time has passed, and +0d read as today",
            clock(now - 3 * 86_400_000L) + " (passed)",
            IncidentFacts.clears(now - 3 * 86_400_000L, now),
        )
    }
}
