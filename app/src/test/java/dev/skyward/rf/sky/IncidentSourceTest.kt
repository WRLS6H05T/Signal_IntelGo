package dev.skyward.rf.sky

import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.TrafficKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The live dispatch feeds: what public CAD documents turn into.
 *
 * The four documents this reads look nothing alike. The highway patrol's is XML with every value
 * quoted inside its element and the coordinate written as microdegrees in a magnitude; Austin's
 * is JSON with the coordinate as a decimal string; San Francisco nests it in a GeoJSON point and
 * writes call types as prose. All of them have to come out as the same kind of call, or the map
 * draws one centre's road and not the others'.
 */
class IncidentSourceTest {

    private val la = LatLon(34.035938, -118.275479)
    private val seattle = LatLon(47.6062, -122.3321)
    private val sf = LatLon(37.7749, -122.4194)
    private val austin = LatLon(30.2672, -97.7431)
    private val source = IncidentSource(okhttp3.OkHttpClient())

    private fun feed(name: String) = IncidentSource.CITY_FEEDS.first { it.name == name }

    private fun at(text: String): Long =
        SimpleDateFormat("MMM d yyyy h:mma", Locale.US).parse(text)?.time ?: 0L

    private fun chpLog(
        id: String,
        type: String,
        latLon: String = "34035938:118275479",
        time: String = "Dec  4 2026  8:31AM",
        detail: String = "[8] RP IN A RENTAL VEH",
        detailTime: String = "Dec  4 2026  8:32AM",
        units: Int = 2,
    ): String = buildString {
        appendLine("\t\t<Log ID = \"$id\">")
        appendLine("\t\t\t<LogTime>\"$time\"</LogTime>")
        appendLine("\t\t\t<LogType>\"$type\"</LogType>")
        appendLine("\t\t\t<Location>\"Us50 E / Jwo Sunrise Blvd\"</Location>")
        appendLine("\t\t\t<LocationDesc>\"EB 50 JWO SUNRISE\"</LocationDesc>")
        appendLine("\t\t\t<Area>\"Central Los Angeles CHP\"</Area>")
        appendLine("\t\t\t<ThomasBrothers>\"\"</ThomasBrothers>")
        appendLine("\t\t\t<LATLON>\"$latLon\"</LATLON>")
        appendLine("\t\t\t<LogDetails>")
        appendLine("\t\t<details>")
        appendLine("\t\t\t<DetailTime>\"$detailTime\"</DetailTime>")
        appendLine("\t\t\t<IncidentDetail>\"$detail\"</IncidentDetail>")
        appendLine("\t\t</details>")
        repeat(units) {
            appendLine("\t\t<units><UnitTime>\"$detailTime\"</UnitTime><UnitDetail>\"Unit Assigned\"</UnitDetail></units>")
        }
        appendLine("\t\t</LogDetails></Log>")
    }

    private fun chpDocument(vararg logs: String): String =
        "<?xml version=\"1.0\" ?>\n<State><Center ID = \"SAHB\">\n<Dispatch ID = \"SACC\">\n" +
            logs.joinToString("\n") + "\n</Dispatch></Center></State>"

    @Test
    fun `a collision is read as a wreck with its own street and centre`() {
        val body = chpDocument(chpLog("261204LA0869", "1183-Trfc Collision-Unkn Inj"))

        val rows = source.parseChp(body, la, now = at("Dec 4 2026 8:40AM"))

        assertEquals(1, rows.size)
        val row = rows[0]
        assertEquals(IncidentKind.WRECK, row.kind)
        assertEquals("1183-Trfc Collision-Unkn Inj", row.type)
        assertEquals("EB 50 JWO SUNRISE", row.place)
        assertEquals("Central Los Angeles CHP", row.agency)
        assertEquals(2, row.units)
        assertEquals("[8] RP IN A RENTAL VEH", row.detail)
        assertEquals("CHP", row.source)
        assertTrue(row.lat in 34.03..34.04)
        assertTrue(row.lon in -118.28..-118.27)
    }

    @Test
    fun `an ambulance request is marked as the medical half of a wreck`() {
        val body = chpDocument(chpLog("261204LA0870", "1179-Trfc Collision-1141 Enrt"))

        val rows = source.parseChp(body, la, now = at("Dec 4 2026 8:40AM"))

        assertEquals(1, rows.size)
        assertEquals(IncidentKind.WRECK, rows[0].kind)
        assertTrue(rows[0].medical)
    }

    @Test
    fun `a hazard on the same log is not a wreck and not a call`() {
        val body = chpDocument(
            chpLog("a", "1125-Traffic Hazard"),
            chpLog("b", "FLOOD-Roadway Flooding"),
            chpLog("c", "1013-Road/Weather Conditions"),
        )

        assertTrue(source.parseChp(body, la, now = at("Dec 4 2026 8:40AM")).isEmpty())
    }

    @Test
    fun `a call from the other end of the country is not on this map`() {
        val body = chpDocument(chpLog("261204LA0869", "1183-Trfc Collision-Unkn Inj"))

        val rows = source.parseChp(body, LatLon(41.0, -100.0), now = at("Dec 4 2026 8:40AM"))

        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a log nobody has touched in hours is history, not a live call`() {
        val body = chpDocument(chpLog("261204LA0869", "1182-Trfc Collision-No Inj"))
        val stale = at("Dec 4 2026 8:40AM") + IncidentSource.MAX_AGE_MS

        assertTrue(source.parseChp(body, la, now = stale).isEmpty())
    }

    @Test
    fun `the coordinate is microdegrees with the west written as a magnitude`() {
        val cords = source.latLon("34035938:118275479")

        assertNotNull(cords)
        assertEquals(34.035938, cords!!.first, 0.000001)
        assertEquals(-118.275479, cords.second, 0.000001)
        assertNull(source.latLon(""))
        assertNull(source.latLon("34035938"))
    }

    @Test
    fun `a city's medical calls are read, and its fire alarms are not`() {
        val body = """
            [
             {"address":"8th Ave / James St","type":"Aid Response","datetime":"2026-12-04T08:09:00.000","latitude":"47.60509","longitude":"-122.32586","incident_number":"F1"},
             {"address":"12th Ave Ne / Ne 65th St","type":"Medic Response- Overdose","datetime":"2026-12-04T07:15:00.000","latitude":"47.675815","longitude":"-122.315658","incident_number":"F2"},
             {"address":"4612 Stone Way N","type":"Auto Fire Alarm","datetime":"2026-12-04T08:09:00.000","latitude":"47.662192","longitude":"-122.342025","incident_number":"F3"},
             {"address":"nowhere","type":"Aid Response","datetime":"2026-12-04T08:09:00.000","latitude":"40.0","longitude":"-100.0","incident_number":"F4"}
            ]
        """.trimIndent()

        val rows = source.parseCity(body, feed("Seattle Fire"), seattle)

        assertEquals(2, rows.size)
        assertTrue(rows.all { it.kind == IncidentKind.MEDIC })
        assertTrue(rows.all { it.medical })
        assertEquals(listOf("F1", "F2"), rows.map { it.id }.sorted())
        assertEquals("Seattle Fire", rows[0].source)
    }

    @Test
    fun `an injury collision in a fire dispatch set is a wreck that carries a cardiac call`() {
        val body = """
            [
             {"traffic_report_id":"A1","published_date":"2026-12-04T17:01:34.000Z","issue_reported":"Traffic Injury Pri 1 w/Cardiac","latitude":"30.30938","longitude":"-97.759344","address":"2203 W 35th St"},
             {"traffic_report_id":"A2","published_date":"2026-12-04T17:01:34.000Z","issue_reported":"ALARM - Fire Alarm","latitude":"30.30938","longitude":"-97.759344","address":"2203 W 35th St"}
            ]
        """.trimIndent()

        val rows = source.parseCity(body, feed("Austin Fire"), austin)

        assertEquals(1, rows.size)
        assertEquals(IncidentKind.WRECK, rows[0].kind)
        assertTrue(rows[0].medical)
        assertEquals("A1", rows[0].id)
        assertEquals("Austin Fire", rows[0].agency)
    }

    @Test
    fun `a police call set carries the medical aids and the vehicle accidents`() {
        val body = """
            [
             {"id":"1","received_datetime":"2026-12-04T08:44:26.000","call_type_original_desc":"MEDICAL AID","intersection_name":"14TH ST \\ MISSION ST","intersection_point":{"type":"Point","coordinates":[-122.419981512,37.768273653]}},
             {"id":"2","received_datetime":"2026-12-04T08:44:26.000","call_type_original_desc":"TRAFFIC STOP","intersection_name":"MISSION ST \\ 20TH ST","intersection_point":{"type":"Point","coordinates":[-122.4199,37.7682]}},
             {"id":"3","received_datetime":"2026-12-04T08:44:26.000","call_type_original_desc":"MVA-ROLLOVER","intersection_name":"GEARY BLVD \\ MASONIC","intersection_point":{"type":"Point","coordinates":[-122.4469,37.7821]}}
            ]
        """.trimIndent()

        val rows = source.parseCity(body, feed("SFPD"), sf)

        assertEquals(2, rows.size)
        assertEquals(listOf("1", "3"), rows.map { it.id }.sorted())
        assertEquals(IncidentKind.MEDIC, rows.first { it.id == "1" }.kind)
        assertEquals(IncidentKind.WRECK, rows.first { it.id == "3" }.kind)
        // GeoJSON order is longitude first, so a point read backwards would sit in China.
        val aid = rows.first { it.id == "1" }
        assertEquals(37.768273653, aid.lat, 0.000001)
        assertEquals(-122.419981512, aid.lon, 0.000001)
    }

    @Test
    fun `a set whose newest call is months old is stale, not live`() {
        val body = """
            [
             {"traffic_report_id":"C1","published_date":"2026-04-16T11:15:23.000","issue_reported":"Traffic Injury Pri 2","latitude":"39.203067","longitude":"-84.459098","address":"PELHAM PL"}
            ]
        """.trimIndent()

        val rows = source.parseCity(body, feed("Austin Fire"), LatLon(39.1031, -84.5120))
        val now = at("Dec 4 2026 8:40AM")

        assertEquals(1, rows.size)
        assertTrue(source.isStale(rows, now))
        // The same row read on the day it happened is a live call, not a stale one.
        assertFalse(source.isStale(rows, SimpleDateFormat("yyyy-MM-dd", Locale.US).parse("2026-04-16")!!.time + 3_600_000L))
    }

    @Test
    fun `only the feed near the fix is asked, and the state document only inside its state`() {
        assertEquals(listOf("Seattle Fire"), source.feedsNear(seattle).map { it.name })
        assertEquals(listOf("SFPD"), source.feedsNear(sf).map { it.name })
        assertEquals(listOf("Austin Fire"), source.feedsNear(austin).map { it.name })
        assertTrue(source.feedsNear(LatLon(41.5, -93.6)).isEmpty())

        assertTrue(source.inCalifornia(la))
        assertFalse(source.inCalifornia(seattle))
        assertFalse(source.inCalifornia(austin))
    }

    @Test
    fun `the national provider's crashes are wrecks and its road conditions are traffic`() {
        val body = """
            {"incidents":[
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"tt1","iconCategory":1,
                             "events":[{"description":"Accident"}],
                             "from":"I-235 N","to":"University Ave","roadNumbers":["I-235"],
                             "startTime":"2026-12-04T17:01:00Z"}},
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.62,41.59]},
               "properties":{"id":"tt2","iconCategory":6,
                             "events":[{"description":"Jam"}],"startTime":"2026-12-04T17:01:00Z"}},
              {"type":"Feature",
               "geometry":{"type":"LineString","coordinates":[[-93.63,41.60],[-93.64,41.61]]},
               "properties":{"id":"tt3","iconCategory":1,
                             "events":[{"description":"Accident"},{"description":"One lane closed"}],
                             "startTime":"2026-12-04T16:40:00Z"}},
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-74.006,40.7128]},
               "properties":{"id":"tt4","iconCategory":1,
                             "events":[{"description":"Accident"}],"startTime":"2026-12-04T17:01:00Z"}}
            ]}
        """.trimIndent()

        // Des Moines: no keyless feed covers it, so this answer is the whole layer there.
        val rows = source.parseNational(body, LatLon(41.5868, -93.6091))

        // The crash is a wreck; the jam on the same street is traffic, not a wreck with a
        // quieter colour. The New York accident is out of range and is not here at all.
        assertEquals(listOf("tt1", "tt2", "tt3"), rows.map { it.id }.sorted())
        assertEquals(IncidentKind.WRECK, rows.first { it.id == "tt1" }.kind)
        assertEquals(IncidentKind.TRAFFIC, rows.first { it.id == "tt2" }.kind)
        assertEquals(IncidentKind.WRECK, rows.first { it.id == "tt3" }.kind)
        assertTrue(rows.none { it.medical })
        assertEquals("TomTom", rows[0].source)
        assertEquals("Accident", rows.first { it.id == "tt1" }.type)
        assertEquals("Jam", rows.first { it.id == "tt2" }.type)
        assertTrue(rows.first { it.id == "tt1" }.place.contains("I-235 N"))
        // A line geometry is placed at its first point, and GeoJSON is lon-first.
        val line = rows.first { it.id == "tt3" }
        assertEquals(41.60, line.lat, 0.0001)
        assertEquals(-93.63, line.lon, 0.0001)
        assertTrue(line.detail.contains("One lane closed"))
    }

    @Test
    fun `road reports are split into slowdowns, closures and roadworks`() {
        val body = """
            {"incidents":[
              {"geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"jam","iconCategory":6,"events":[{"description":"Jam"}]}},
              {"geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"lane","iconCategory":7,"events":[{"description":"Lane closed"}]}},
              {"geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"road","iconCategory":8,"events":[{"description":"Road closed"}]}},
              {"geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"works","iconCategory":9,"events":[{"description":"Roadworks"}]}}
            ]}
        """.trimIndent()

        val rows = source.parseNational(body, LatLon(41.5868, -93.6091)).associateBy { it.id }

        assertEquals(IncidentKind.TRAFFIC, rows.getValue("jam").kind)
        assertEquals(TrafficKind.SLOWDOWN, rows.getValue("jam").trafficKind)
        assertEquals(TrafficKind.ROAD_CLOSED, rows.getValue("lane").trafficKind)
        assertEquals(TrafficKind.ROAD_CLOSED, rows.getValue("road").trafficKind)
        assertEquals(TrafficKind.CONSTRUCTION, rows.getValue("works").trafficKind)
    }

    /**
     * The cost of the incident, not only its place.
     *
     * A key buys a national picture of the road, and the answer says what each report is doing to
     * it: the delay in seconds, the road it covers, the provider's own severity, the reports it
     * merged and when it expects the road open again. Those were asked for in `fields` and then
     * dropped by the reader, so the card showed a crash and nothing about the drive it was
     * costing.
     */
    @Test
    fun `the provider's cost of an incident is read, not dropped`() {
        val body = """
            {"incidents":[
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"tt1","iconCategory":1,
                             "events":[{"description":"Accident"}],
                             "from":"I-235 N","to":"University Ave",
                             "roadNumbers":["I-235","US-6"],
                             "startTime":"2026-12-04T17:01:00Z",
                             "endTime":"2026-12-04T19:30:00Z",
                             "delay":840,"length":1250,
                             "magnitudeOfDelay":3,"numberOfReports":4}}
            ]}
        """.trimIndent()

        val row = source.parseNational(body, LatLon(41.5868, -93.6091)).single()

        assertEquals(840, row.delayS)
        assertEquals(1_250, row.lengthM)
        assertEquals(3, row.severity)
        assertEquals(4, row.reports)
        assertEquals("I-235, US-6", row.roads)
        // The instant is UTC, as the provider writes it.
        val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        assertEquals(utc.parse("2026-12-04T19:30:00Z")!!.time, row.clearsAt)
        assertTrue("a live report keeps its opening time too", row.at > 0L)
    }

    @Test
    fun `a fractional length and a quoted report count are read, not dropped`() {
        // TomTom writes length as metres with a fraction on it and can write numberOfReports as
        // the string "null". A reader that demanded an Int kept neither, so nearly every jam it
        // published lost the one field that says how much road it covers.
        val body = """
            {"incidents":[
              {"geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"tt1","iconCategory":6,"events":[{"description":"Jam"}],
                             "startTime":"2026-12-04T17:01:00Z",
                             "length":238.553,"delay":480,"magnitudeOfDelay":3,
                             "numberOfReports":"null"}}
            ]}
        """.trimIndent()

        val row = source.parseNational(body, LatLon(41.5868, -93.6091)).single()

        assertEquals(239, row.lengthM)
        assertEquals(480, row.delayS)
        assertEquals(3, row.severity)
        assertEquals(0, row.reports)
    }

    @Test
    fun `an answer that publishes no cost leaves the card with no rows to print`() {
        val body = """
            {"incidents":[
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"tt1","iconCategory":6,
                             "events":[{"description":"Jam"}],
                             "startTime":"2026-12-04T17:01:00Z"}}
            ]}
        """.trimIndent()

        val row = source.parseNational(body, LatLon(41.5868, -93.6091)).single()

        assertEquals(0, row.delayS)
        assertEquals(0, row.lengthM)
        assertEquals(0, row.severity)
        assertEquals(0, row.reports)
        assertEquals(0L, row.clearsAt)
        assertEquals("", row.roads)
    }

    @Test
    fun `a national answer with no incidents is empty, not an error`() {
        assertTrue(source.parseNational("{}", austin).isEmpty())
        assertTrue(source.parseNational("", austin).isEmpty())
        assertTrue(source.parseNational("{\"incidents\":[]}", austin).isEmpty())
    }

    @Test
    fun `a national answer is counted, so an empty layer can say why it is empty`() {
        val body = """
            {"incidents":[
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.6091,41.5868]},
               "properties":{"id":"tt1","iconCategory":1,"events":[{"description":"Accident"}]}},
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.62,41.59]},
               "properties":{"id":"tt2","iconCategory":6,"events":[{"description":"Jam"}]}},
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.63,41.60]},
               "properties":{"id":"tt3","iconCategory":1,"events":[{"description":"Accident"}]}},
              {"type":"Feature",
               "geometry":{"type":"Point","coordinates":[-93.64,41.61]},
               "properties":{"id":"tt5","iconCategory":9,"events":[{"description":"Roadworks"}]}}
            ]}
        """.trimIndent()

        val answer = source.parseNationalAnswer(body, LatLon(41.5868, -93.6091))

        assertTrue(answer.shapeOk)
        assertEquals(4, answer.seen)
        assertEquals(2, answer.accidents)
        assertEquals(2, answer.conditions)
        assertEquals(listOf("tt1", "tt2", "tt3", "tt5"), answer.rows.map { it.id }.sorted())
        assertEquals("4 live, 2 accidents, 2 road reports", answer.tally)
    }

    @Test
    fun `an answer of nothing but road conditions fills the traffic layer, not the wreck one`() {
        val body = """
            {"incidents":[
              {"geometry":{"type":"Point","coordinates":[-93.62,41.59]},
               "properties":{"id":"a","iconCategory":6,"events":[{"description":"Jam"}]}},
              {"geometry":{"type":"Point","coordinates":[-93.63,41.60]},
               "properties":{"id":"b","iconCategory":8,"events":[{"description":"Road closed"}]}}
            ]}
        """.trimIndent()

        val answer = source.parseNationalAnswer(body, LatLon(41.5868, -93.6091))

        assertEquals(2, answer.rows.size)
        assertTrue(answer.rows.all { it.kind == IncidentKind.TRAFFIC })
        assertTrue(answer.rows.none { it.medical })
        assertEquals("2 live, no accidents, 2 road reports", answer.tally)
    }

    @Test
    fun `a category this app cannot name is dropped rather than guessed at`() {
        val body = """
            {"incidents":[
              {"geometry":{"type":"Point","coordinates":[-93.62,41.59]},
               "properties":{"id":"u","iconCategory":0,"events":[{"description":"Unknown"}]}}
            ]}
        """.trimIndent()

        assertTrue(source.parseNational(body, LatLon(41.5868, -93.6091)).isEmpty())

        // The provider's own numbers, mapped once, so a new layer cannot quietly renumber them.
        assertEquals(IncidentKind.WRECK, source.nationalKind(1))
        assertEquals(IncidentKind.TRAFFIC, source.nationalKind(6))
        assertEquals(IncidentKind.TRAFFIC, source.nationalKind(9))
        assertEquals(IncidentKind.TRAFFIC, source.nationalKind(14))
        assertNull(source.nationalKind(0))
        assertNull(source.nationalKind(null))
        assertNull(source.nationalKind(99))
    }

    @Test
    fun `an answer in a shape this cannot read is a fault, not an empty road`() {
        assertFalse(source.parseNationalAnswer("", austin).shapeOk)
        assertFalse(source.parseNationalAnswer("{\"error\":\"nope\"}", austin).shapeOk)
        assertFalse(source.parseNationalAnswer("[]", austin).shapeOk)
        assertTrue(source.parseNationalAnswer("{\"incidents\":[]}", austin).shapeOk)
    }
}
