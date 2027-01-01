package dev.skyward.rf.urban

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class GbaParquetTest {
    private class LocalSource(private val file: File) : RangeSource {
        override val size: Long = file.length()
        override fun read(start: Long, length: Int): ByteArray {
            RandomAccessFile(file, "r").use { raf ->
                val out = ByteArray(length)
                raf.seek(start)
                raf.readFully(out)
                return out
            }
        }
    }

    @Test
    fun `builds the 5 degree tile name`() {
        assertEquals("e000_n10_e005_n05.parquet", gbaTileName(7.5, 0.5))
        assertEquals("w090_n40_w085_n35.parquet", gbaTileName(37.5, -87.5))
        assertEquals("e045_n65_e050_n60.parquet", gbaTileName(62.0, 46.0))
    }

    @Test
    fun `reads GBA buildings over HTTP range from Source Cooperative`() {
        assumeTrue("Set GBA_NET=1 for the network check", System.getenv("GBA_NET") == "1")
        val at = dev.skyward.rf.core.LatLon(34.2299, -86.1472)
        val tile = gbaTileName(at.lat, at.lon)
        assertEquals("w090_n35_w085_n30.parquet", tile)
        val source = HttpRangeSource(
            okhttp3.OkHttpClient(),
            "https://data.source.coop/tge-labs/globalbuildingatlas-lod1/$tile",
            "Signal_IntelGo/1.0 test",
        )
        val file = ParquetFile(source)
        println("HTTP tile $tile size=${source.size} rgs=${file.rowGroups.size}")
        val buildings = BuildingSource(okhttp3.OkHttpClient()).parseGbaFile(
            file, tile, at, 400, emptyList(),
        )
        println("HTTP GBA buildings=${buildings.size} names=${buildings.take(2).map { it.id + " h=" + it.heightM }}")
        assertTrue("buildings near Huntsville", buildings.isNotEmpty())
        assertTrue("nearby", buildings.all { it.distanceM <= 550 })
    }

    @Test
    fun `reads parquet footer and nearby buildings from the local tile`() {
        val path = System.getProperty("gba.parquet") ?: System.getenv("GBA_PARQUET") ?: ""
        val file = File(path)
        assumeTrue("No local GBA tile supplied", path.isNotEmpty() && file.exists())
        val parquet = ParquetFile(LocalSource(file))
        assertTrue("row groups", parquet.rowGroups.isNotEmpty())
        val firstRg = parquet.rowGroups.first()
        assertTrue("has bbox", firstRg.columns.containsKey("bbox.xmin"))
        assertTrue("has geometry", firstRg.columns.containsKey("geometry"))
        // The test tile covers lon 0..5, lat 15..20 (Chad/Sudan).
        val cols = firstRg.columns
        println("RG rows=${firstRg.numRows} cols=${cols.keys} xmin=${cols["bbox.xmin"]?.minDouble}..${cols["bbox.xmax"]?.maxDouble}")
        val xmin = parquet.readPlainBytes(cols["bbox.xmin"]!!)
        val nonNull = xmin.count { it != null }
        println("xmin nonNull=$nonNull of ${xmin.size}, values=${xmin.filterNotNull().take(3).map { doubleLE(it) }}")
        assertTrue("non-null xmin", nonNull > 1000)
        val heights = parquet.readPlainBytes(cols["height"]!!)
        val hs = heights.filterNotNull().map { doubleLE(it) }
        val sorted = hs.sorted()
        println("heights n=${hs.size} min=${sorted.firstOrNull()} med=${sorted.getOrNull(sorted.size / 2)} max=${sorted.lastOrNull()} over2_5=${hs.count { it > 2.5 }}")
        println("height sample=${hs.take(10)}")
        val vars = parquet.readPlainBytes(cols["var"]!!).filterNotNull().take(5).map { doubleLE(it) }
        println("var sample=$vars")
        val geoms = parquet.readPlainBytes(cols["geometry"]!!)
        val wkb = geoms.filterNotNull().firstOrNull()
        assertTrue("wkb present", wkb != null)
        val rings = wkbRings(wkb!!)
        println("rings=${rings.size} points=${rings.firstOrNull()?.size} first=${rings.firstOrNull()?.firstOrNull()}")
        assertTrue("wkb ring decoded", rings.isNotEmpty() && rings[0].size >= 3)
        val r0 = rings[0]
        assertTrue("lon in tile", r0.all { it.lon in 0.0..5.0 })
        assertTrue("lat in tile", r0.all { it.lat in 15.0..20.0 })

        // End to end: buildings near a point inside the first row group.
        val at = dev.skyward.rf.core.LatLon(r0[0].lat, r0[0].lon)
        val buildings = BuildingSource(okhttp3.OkHttpClient()).parseGbaFile(
            parquet, "e000_n20_e005_n15.parquet", at, 500, emptyList(),
        )
        println("GBA buildings=${buildings.size} first=${buildings.firstOrNull()?.id} h=${buildings.firstOrNull()?.heightM} ring=${buildings.firstOrNull()?.footprint?.size}")
        assertTrue("GBA buildings found", buildings.isNotEmpty())
        assertTrue("GBA height sane", buildings.all { it.heightM in 3.0..400.0 })
        assertTrue("GBA footprint", buildings.all { it.footprint.size >= 3 })
    }
}
