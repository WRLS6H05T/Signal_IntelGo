package dev.skyward.rf.sky

import dev.skyward.rf.core.IncidentKind
import dev.skyward.rf.core.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The live dispatch feed: what a public CAD document turns into.
 *
 * The two documents this reads look nothing alike. The highway patrol's is XML with every value
 * quoted inside its element and the coordinate written as microdegrees in a magnitude; a city's
 * is JSON with the coordinate as a decimal string. Both have to come out as the same kind of
 * call, or the map draws one centre's road and not the other's.
 */
class IncidentSourceTest {

    private val la = LatLon(34.035938, -118.275479)
    private val source = IncidentSource(okhttp3.OkHttpClient())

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

        val rows = source.parseCity(body, LatLon(47.6062, -122.3321))

        assertEquals(2, rows.size)
        assertTrue(rows.all { it.kind == IncidentKind.MEDIC })
        assertTrue(rows.all { it.medical })
        assertEquals(listOf("F1", "F2"), rows.map { it.id }.sorted())
        assertEquals("Seattle Fire", rows[0].source)
    }
}
