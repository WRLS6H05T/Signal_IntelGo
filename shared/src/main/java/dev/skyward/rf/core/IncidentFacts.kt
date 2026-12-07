package dev.skyward.rf.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What a traffic provider says an incident costs, in the words a card can print.
 *
 * TomTom answers with more than a category and a road: seconds of delay, metres of road covered,
 * its own severity bucket, how many reports it merged and when it expects the road open again.
 * Those were thrown away in the reader, so a key that buys a national picture of the road showed
 * an accident and nothing about what it was doing to the drive.
 *
 * Free of Android types on purpose: the wording is the one thing on the card a person acts on, and
 * a JVM test can pin it.
 */
object IncidentFacts {

    /** The provider's magnitude bucket, or blank for a report that does not rate itself. */
    fun severity(magnitude: Int): String = when (magnitude) {
        1 -> "minor"
        2 -> "moderate"
        3 -> "major"
        else -> ""
    }

    /** Seconds of delay in a form worth reading, or blank when the provider says there is none. */
    fun delay(seconds: Int): String = when {
        seconds <= 0 -> ""
        seconds < 60 -> "under a minute"
        seconds < 3_600 -> "${seconds / 60} min"
        else -> {
            val hours = seconds / 3_600
            val minutes = (seconds % 3_600) / 60
            if (minutes == 0) "$hours h" else "$hours h $minutes min"
        }
    }

    /**
     * When the provider expects it to clear, as a clock time.
     *
     * A day is added when that is not today: "07:00" on a closure that ends on Saturday reads as
     * this morning, and a road report is read to decide what the drive ahead looks like.
     */
    fun clears(at: Long, now: Long): String {
        if (at <= 0L) return ""
        val clock = SimpleDateFormat("HH:mm", Locale.US)
        val day = SimpleDateFormat("yyyyMMdd", Locale.US)
        val time = clock.format(Date(at))
        if (day.format(Date(at)) == day.format(Date(now))) return time
        // A clear time that has already gone by is not a day ahead. A provider keeps publishing a
        // closure whose end time is behind us, and "+0d" read as if the road opened today.
        if (at <= now) return "$time (passed)"
        // Whole days ahead, rounded up: six hours into tomorrow is tomorrow, not today.
        val days = ((at - now) + 86_399_999L) / 86_400_000L
        return "$time +${days}d"
    }
}
