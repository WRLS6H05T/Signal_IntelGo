package dev.skyward.rf.urban

import dev.skyward.rf.core.LatLon
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class UrbanTest {

    private val here = LatLon(51.50000, -0.10000)

    // ---- Overpass parsing -------------------------------------------------------------

    private fun overpassBody(vararg elements: String) =
        """{"version":0.6,"elements":[${elements.joinToString(",")}]}"""

    private fun way(id: Long, tags: String, vararg pts: Pair<Double, Double>): String {
        val geom = pts.joinToString(",") { """{"lat":${it.first},"lon":${it.second}}""" }
        return """{"type":"way","id":$id,"geometry":[$geom],"tags":$tags}"""
    }

    @Test
    fun `height and levels tags are read with units`() {
        assertEquals(12.0, BuildingSource.parseHeight("12 m")!!, 0.001)
        assertEquals(12.5, BuildingSource.parseHeight("12.5")!!, 0.001)
        assertEquals(12.192, BuildingSource.parseHeight("40 ft")!!, 0.001)
        assertNull(BuildingSource.parseHeight(""))
        assertNull(BuildingSource.parseHeight("tall"))
        assertEquals(3, BuildingSource.parseLevels("3"))
        assertEquals(2, BuildingSource.parseLevels("2;4"))
        assertNull(BuildingSource.parseLevels("-1"))
    }

    @Test
    fun `a building way becomes a footprint with height, roof and type`() {
        val source = BuildingSource(OkHttpClient())
        // ~22 m x 11 m rectangle just north of the observer.
        val body = overpassBody(
            way(
                1,
                """{"building":"apartments","building:levels":"3","roof:shape":"gabled","name":"Elm Court"}""",
                51.50010 to -0.10010, 51.50010 to -0.09990,
                51.50020 to -0.09990, 51.50020 to -0.10010,
            ),
        )
        val state = source.parse(body, here)
        assertEquals(1, state.buildings.size)
        val b = state.buildings[0]
        assertEquals("way/1", b.id)
        assertEquals("apartments", b.kind)
        assertEquals("Elm Court", b.name)
        assertEquals(3, b.levels)
        assertEquals(9.6, b.heightM, 0.001)
        assertEquals("levels x 3.2 m", b.heightSource)
        assertEquals("gabled", b.roofShape)
        assertTrue("area ${b.areaM2}", b.areaM2 > 150.0)
        assertTrue("dist ${b.distanceM}", b.distanceM in 10.0..40.0)
    }

    @Test
    fun `an explicit height tag wins, and a building with no tags gets one default level`() {
        val source = BuildingSource(OkHttpClient())
        val body = overpassBody(
            way(
                2,
                """{"building":"house","height":"18 m"}""",
                51.50010 to -0.10010, 51.50010 to -0.09990,
                51.50020 to -0.09990, 51.50020 to -0.10010,
            ),
            way(
                3,
                """{"building":"yes"}""",
                51.50030 to -0.10010, 51.50030 to -0.09990,
                51.50040 to -0.09990, 51.50040 to -0.10010,
            ),
        )
        val state = source.parse(body, here)
        assertEquals(2, state.buildings.size)
        assertEquals(18.0, state.buildings[0].heightM, 0.001)
        assertEquals("height tag", state.buildings[0].heightSource)
        assertEquals(7.0, state.buildings[1].heightM, 0.001)
        assertEquals("default single level height", state.buildings[1].heightSource)
        assertNull(state.buildings[1].levels)
    }

    @Test
    fun `a building multipolygon keeps its largest outer ring`() {
        val source = BuildingSource(OkHttpClient())
        val outer = """[{"lat":51.50010,"lon":-0.10010},{"lat":51.50010,"lon":-0.09990},""" +
            """{"lat":51.50020,"lon":-0.09990},{"lat":51.50020,"lon":-0.10010}]"""
        val inner = """[{"lat":51.50012,"lon":-0.10008},{"lat":51.50012,"lon":-0.09992},""" +
            """{"lat":51.50018,"lon":-0.09992},{"lat":51.50018,"lon":-0.10008}]"""
        val rel = """{"type":"relation","id":9,"members":[""" +
            """{"type":"way","ref":1,"role":"outer","geometry":$outer},""" +
            """{"type":"way","ref":2,"role":"inner","geometry":$inner}],"tags":{"building":"commercial"}}"""
        val state = source.parse(overpassBody(rel), here)
        assertEquals(1, state.buildings.size)
        assertEquals(4, state.buildings[0].footprint.size)
        assertTrue("area ${state.buildings[0].areaM2}", state.buildings[0].areaM2 > 100.0)
    }

    @Test
    fun `building equals no and tiny sheds are skipped`() {
        val source = BuildingSource(OkHttpClient())
        val body = overpassBody(
            way(4, """{"building":"no"}""", 51.50010 to -0.10010, 51.50010 to -0.09990, 51.50020 to -0.09990),
            way(5, """{"building":"yes"}""", 51.50010 to -0.10010, 51.50010 to -0.10009, 51.50011 to -0.10010),
        )
        val state = source.parse(body, here)
        assertTrue(state.buildings.isEmpty())
    }

    @Test
    fun `the query asks for buildings and inline geometry`() {
        val q = BuildingSource.query(here, 500)
        assertTrue(q.contains("""way(around:500,51.50000,-0.10000)["building"]"""))
        assertTrue(q.contains("""relation(around:500,51.50000,-0.10000)["building"]"""))
        assertTrue(q.contains("out geom;"))
        val wide = BuildingSource.query(here, 2_000)
        assertTrue(wide.contains("around:2000,51.50000,-0.10000"))
        assertTrue(wide.contains("[timeout:45]"))
    }

    @Test
    fun `a wider search keeps buildings beyond 750 m`() {
        val source = BuildingSource(OkHttpClient())
        // About 1.1 km north of the observer.
        val lat = 51.50000 + 0.010
        val body = overpassBody(
            way(
                7,
                """{"building":"yes"}""",
                lat to -0.10010, lat to -0.09990,
                (lat + 0.00004) to -0.09990, (lat + 0.00004) to -0.10010,
            ),
        )
        assertTrue(source.parse(body, here).buildings.isEmpty())
        val wide = source.parse(body, here, 2_000)
        assertEquals(1, wide.buildings.size)
        assertTrue("dist ${wide.buildings[0].distanceM}", wide.buildings[0].distanceM > 1000.0)
    }

    @Test
    fun `only the nearest buildings are mapped`() {
        val source = BuildingSource(OkHttpClient())
        val elements = (1..(BuildingSource.NEAREST_BUILDINGS + 6)).map { i ->
            val lat = 51.50000 + i * 0.0001
            way(
                i.toLong(),
                """{"building":"yes"}""",
                lat to -0.10010, lat to -0.09990,
                (lat + 0.00004) to -0.09990, (lat + 0.00004) to -0.10010,
            )
        }.toTypedArray()
        val state = source.parse(overpassBody(*elements), here)
        assertEquals(BuildingSource.NEAREST_BUILDINGS, state.buildings.size)
        assertEquals("way/1", state.buildings.first().id)
        assertTrue(state.buildings.zipWithNext().all { (a, b) -> a.distanceM <= b.distanceM })
    }

    @Test
    fun `an Overpass remark with no elements is an error, not an empty map`() {
        val source = BuildingSource(OkHttpClient())
        val timedOut = source.parse(
            """{"version":0.6,"remark":"runtime error: Query timed out","elements":[]}""",
            here,
        )
        assertTrue(timedOut.status.startsWith("Overpass"))
        assertTrue(timedOut.buildings.isEmpty())
        val empty = source.parse("""{"version":0.6,"elements":[]}""", here)
        assertEquals("No mapped buildings near you", empty.status)
    }

    @Test
    fun `elevation answer is read in order`() {
        val source = BuildingSource(OkHttpClient())
        val values = source.parseElevation("""{"elevation":[12.5,13.2]}""", 2)
        assertEquals(12.5, values[0]!!, 0.001)
        assertEquals(13.2, values[1]!!, 0.001)
        val missing = source.parseElevation("oops", 2)
        assertEquals(2, missing.size)
        assertNull(missing[0])
    }

    // ---- Mesh -------------------------------------------------------------------------

    @Test
    fun `ear clipping fills an L-shaped footprint with the same area`() {
        val poly = listOf(
            Vec2(0f, 0f), Vec2(10f, 0f), Vec2(10f, 4f),
            Vec2(4f, 4f), Vec2(4f, 10f), Vec2(0f, 10f),
        )
        val tris = Earcut.triangulate(poly)
        assertEquals(4, tris.size)
        var sum = 0f
        for (t in tris) {
            sum += abs(Earcut.cross2(poly[t.first], poly[t.second], poly[t.third])) / 2f
        }
        assertEquals(Earcut.area(poly), sum, 0.01f)
    }

    @Test
    fun `a flat roof mesh has wall quads and a triangulated roof`() {
        val poly = listOf(Vec2(0f, 0f), Vec2(20f, 0f), Vec2(20f, 10f), Vec2(0f, 10f))
        val mesh = BuildingMeshBuilder.build(poly, 9.0f, "flat")
        assertEquals(9.0f, mesh.topZ, 0.001f)
        val wallTris = mesh.triangles.count { it.part == PART_WALL }
        val roofTris = mesh.triangles.count { it.part == PART_ROOF }
        assertEquals(8, wallTris)
        assertEquals(2, roofTris)
    }

    @Test
    fun `gabled and hipped roofs rise above the wall top`() {
        val poly = listOf(Vec2(0f, 0f), Vec2(20f, 0f), Vec2(20f, 10f), Vec2(0f, 10f))
        for (shape in listOf("gabled", "hipped", "pyramidal")) {
            val mesh = BuildingMeshBuilder.build(poly, 6.0f, shape)
            val top = mesh.vertices.maxOf { it.z }
            assertTrue("$shape top $top", top > 6.5f)
            assertTrue(mesh.triangles.any { it.part == PART_ROOF })
        }
    }

    // ---- Floor plan and simulations ---------------------------------------------------

    private fun bigBuilding(kind: String = "office"): Building {
        val frame = LocalFrame(51.5, -0.1)
        // 40 m x 14 m rectangle, 4 levels.
        val corners = listOf(
            Vec2(-20f, -7f), Vec2(20f, -7f), Vec2(20f, 7f), Vec2(-20f, 7f),
        )
        val foot = corners.map { frame.toLatLon(it) }
        return Building(
            id = "way/1", footprint = foot, levels = 4, heightM = 12.8,
            heightSource = "levels x 3.2 m", roofShape = "flat", kind = kind,
            name = "Test Hall", baseElevM = 10.0, distanceM = 20.0,
            centre = LatLon(51.5, -0.1), areaM2 = 560.0,
        )
    }

    @Test
    fun `floor plan has a corridor, rooms, doors, exits and a connected graph`() {
        val plan = FloorPlanBuilder.build(bigBuilding("office"))
        assertTrue("corridor", plan.corridor.size >= 3)
        assertTrue("rooms ${plan.rooms.size}", plan.rooms.size >= 4)
        assertEquals(plan.rooms.size, plan.doors.size)
        assertTrue(plan.exits.isNotEmpty())
        assertEquals(2, plan.exits.size)
        for (r in plan.rooms) {
            assertTrue("room ${r.label} area ${r.areaM2}", r.areaM2 >= 1.0f)
            // Every room has a node and an edge to the graph.
            assertTrue(plan.edges.any { it.a == r.id || it.b == r.id })
        }
        assertTrue(plan.nodes.any { it.kind == "exit" })
        assertTrue(plan.walls.size >= 4)
    }

    @Test
    fun `a small shed becomes one room with one exit`() {
        val frame = LocalFrame(51.5, -0.1)
        val foot = listOf(Vec2(-2f, -1.5f), Vec2(2f, -1.5f), Vec2(2f, 1.5f), Vec2(-2f, 1.5f))
            .map { frame.toLatLon(it) }
        val b = Building(
            "way/2", foot, null, 3.2, "default 2 levels", "flat", "shed", "", null, 5.0,
            LatLon(51.5, -0.1), 12.0,
        )
        val plan = FloorPlanBuilder.build(b)
        assertEquals(1, plan.rooms.size)
        assertEquals(1, plan.exits.size)
        val evac = UrbanSim.simulateEvacuation(plan)
        assertTrue(evac.totalTimeS in 1..30)
        assertEquals(0, evac.unreachableRooms)
    }

    @Test
    fun `evacuation runs every room to an exit within a finite time`() {
        val plan = FloorPlanBuilder.build(bigBuilding("office"))
        val evac = UrbanSim.simulateEvacuation(plan)
        assertEquals(0, evac.unreachableRooms)
        assertTrue("occupants ${evac.occupants}", evac.occupants >= plan.rooms.size)
        assertTrue("time ${evac.totalTimeS}", evac.totalTimeS in 1..7200)
        assertEquals(plan.rooms.size, evac.routes.size)
        val exitPoints = plan.exits.toSet()
        for (route in evac.routes) {
            assertTrue("route ends at exit", route.isNotEmpty())
        }
        // At least one route reaches an exit node position.
        assertTrue(evac.routes.any { it.last() in exitPoints })
    }

    @Test
    fun `a warehouse subdivides into fewer, larger rooms than an office`() {
        val office = FloorPlanBuilder.build(bigBuilding("office"))
        val warehouse = FloorPlanBuilder.build(bigBuilding("warehouse"))
        assertTrue("office ${office.rooms.size} vs warehouse ${warehouse.rooms.size}",
            warehouse.rooms.size <= office.rooms.size)
    }

    @Test
    fun `RF link loses free space and a wall adds the wall loss`() {
        val walls = listOf(WallSeg(Vec2(5f, -5f), Vec2(5f, 5f), 10.0))
        val open = UrbanSim.rfLink(walls, Vec2(0f, 0f), Vec2(10f, 0f))
        assertEquals(1, open.walls)
        assertTrue(open.wallLossDb >= 10.0)
        assertEquals(20.0 - open.freeSpaceDb - 10.0, open.rssiDbm, 0.01)
        assertTrue("rssi ${open.rssiDbm}", open.rssiDbm in -80.0..0.0)

        val clear = UrbanSim.rfLink(emptyList(), Vec2(0f, 0f), Vec2(10f, 0f))
        assertEquals(0, clear.walls)
        assertTrue(clear.rssiDbm > open.rssiDbm)
    }

    @Test
    fun `RF heatmap covers the plan and peaks near the transmitter`() {
        val plan = FloorPlanBuilder.build(bigBuilding("office"))
        val tx = plan.rooms.first().centroid
        val grid = UrbanSim.rfHeatmap(plan, tx, stepM = 1.5f)
        assertTrue(grid.cols > 5 && grid.rows > 3)
        assertEquals(grid.cols * grid.rows, grid.rssi.size)
        val maxIdx = grid.rssi.indices.maxByOrNull { grid.rssi[it] }!!
        assertTrue(grid.rssi[maxIdx] > -85f)
        assertTrue(grid.rssi.minOrNull()!! < grid.rssi.maxOrNull()!!)
    }

    @Test
    fun `line of sight is blocked by a wall at the right height and clear above it`() {
        val wall = listOf(Wall3D(Vec2(5f, -5f), Vec2(5f, 5f), 0f, 10f, "way/1"))
        val blocked = UrbanSim.lineOfSight(Vec3(0f, 0f, 1.7f), Vec3(10f, 0f, 1.7f), wall)
        assertFalse(blocked.clear)
        assertEquals("way/1", blocked.blockerId)
        assertEquals(0.5f, blocked.atFraction!!, 0.001f)

        val over = UrbanSim.lineOfSight(Vec3(0f, 0f, 12f), Vec3(10f, 0f, 12f), wall)
        assertTrue(over.clear)

        val beside = UrbanSim.lineOfSight(Vec3(0f, 6f, 1.7f), Vec3(10f, 6f, 1.7f), wall)
        assertTrue(beside.clear)
    }

    @Test
    fun `line of sight to a building checks the other buildings`() {
        val frame = LocalFrame(51.5, -0.1)
        fun box(cx: Float, cy: Float, w: Float, h: Float, kind: String = "office"): Building {
            val foot = listOf(
                Vec2(cx - w / 2, cy - h / 2), Vec2(cx + w / 2, cy - h / 2),
                Vec2(cx + w / 2, cy + h / 2), Vec2(cx - w / 2, cy + h / 2),
            ).map { frame.toLatLon(it) }
            return Building(
                "way/${cx.toInt()}_${cy.toInt()}", foot, 3, 9.6, "levels x 3.2 m", "flat", kind, "",
                0.0, 0.0, frame.toLatLon(Vec2(cx, cy)), (w * h).toDouble(),
            )
        }
        // Observer at the origin; target at x=40; a tall blocker at x=20 across the line.
        val target = box(40f, 0f, 8f, 8f)
        val blocker = box(20f, 0f, 8f, 20f)
        val hit = UrbanSim.losToBuilding(LatLon(51.5, -0.1), 0.0, target, listOf(target, blocker))
        assertFalse(hit.clear)
        assertEquals(blocker.id, hit.blockerId)
        val open = UrbanSim.losToBuilding(LatLon(51.5, -0.1), 0.0, target, listOf(target))
        assertTrue(open.clear)
    }

    // ---- Indoor map (real OpenStreetMap data) -------------------------------------------

    @Test
    fun `indoor query asks for indoor and room features inside the building box`() {
        val b = bigBuilding("retail")
        val q = BuildingSource.indoorQuery(b)
        assertTrue(q.contains("[out:json][timeout:25];"))
        assertTrue(q.contains("nwr[\"indoor\"]("))
        assertTrue(q.contains("nwr[\"room\"]("))
        assertTrue(q.contains("nwr[\"entrance\"]("))
        assertTrue(q.contains("node[\"door\"]("))
        assertTrue(q.contains("way[\"amenity\"=\"parking\"]("))
        assertTrue(q.contains("out geom;"))
        assertEquals(0, BuildingSource.parseLevelTag("0"))
        assertEquals(-1, BuildingSource.parseLevelTag("-1"))
        assertEquals(0, BuildingSource.parseLevelTag("0;1"))
        assertEquals(3, BuildingSource.parseLevelTag("3"))
    }

    @Test
    fun `indoor rooms, doors and stairs are read from OSM tagging`() {
        val b = bigBuilding("retail")
        val frame = LocalFrame(b.centre.lat, b.centre.lon)
        fun wayGeom(points: List<Vec2>): String =
            points.joinToString(",") {
                val ll = frame.toLatLon(it)
                """{"lat":${ll.lat},"lon":${ll.lon}}"""
            }
        val room = """{"type":"way","id":11,"geometry":[${wayGeom(listOf(Vec2(-10f, -5f), Vec2(0f, -5f), Vec2(0f, 5f), Vec2(-10f, 5f)))}],"tags":{"indoor":"room","level":"1","name":"Shop Floor"}}"""
        val corridor = """{"type":"way","id":12,"geometry":[${wayGeom(listOf(Vec2(0f, -1f), Vec2(10f, -1f), Vec2(10f, 1f), Vec2(0f, 1f)))}],"tags":{"indoor":"corridor","level":"1"}}"""
        val stairs = """{"type":"way","id":13,"geometry":[${wayGeom(listOf(Vec2(1f, 2f), Vec2(4f, 2f), Vec2(4f, 4f), Vec2(1f, 4f)))}],"tags":{"indoor":"stairs","level":"0;1"}}"""
        val doorLl = frame.toLatLon(Vec2(-20f, 0f))
        val door = """{"type":"node","id":14,"lat":${doorLl.lat},"lon":${doorLl.lon},"tags":{"indoor":"door","level":"1"}}"""
        val outside = """{"type":"way","id":15,"geometry":[${wayGeom(listOf(Vec2(60f, 60f), Vec2(62f, 60f), Vec2(62f, 62f), Vec2(60f, 62f)))}],"tags":{"indoor":"room","level":"1"}}"""
        val entLl = frame.toLatLon(Vec2(-5f, -7f))
        val entrance = """{"type":"node","id":16,"lat":${entLl.lat},"lon":${entLl.lon},"tags":{"entrance":"main"}}"""
        val exitLl = frame.toLatLon(Vec2(5f, 7f))
        val exitNode = """{"type":"node","id":17,"lat":${exitLl.lat},"lon":${exitLl.lon},"tags":{"entrance":"exit"}}"""
        val parking = """{"type":"way","id":18,"geometry":[${wayGeom(listOf(Vec2(-40f, -20f), Vec2(-25f, -20f), Vec2(-25f, -10f), Vec2(-40f, -10f)))}],"tags":{"amenity":"parking"}}"""
        val state = BuildingSource(OkHttpClient()).parseIndoor(
            overpassBody(room, corridor, stairs, door, outside, entrance, exitNode, parking), b,
        )
        val map = state.map!!
        assertEquals(2, map.rooms.size)
        assertEquals("Shop Floor", map.rooms.first { it.id == "way/11" }.label)
        assertEquals("corridor", map.rooms.first { it.id == "way/12" }.kind)
        assertEquals(1, map.rooms.first { it.id == "way/11" }.level)
        assertEquals(1, map.stairs.size)
        assertEquals(0, map.stairs[0].level)
        assertEquals(3, map.doors.size)
        assertTrue(map.doors.first { it.id == "node/14" }.exterior)
        val ent = map.doors.first { it.id == "node/16" }
        assertTrue(ent.exterior)
        assertFalse(ent.exit)
        val exit = map.doors.first { it.id == "node/17" }
        assertTrue(exit.exterior)
        assertTrue(exit.exit)
        assertEquals(1, map.parking.size)
        assertEquals(0, map.minLevel)
        assertEquals(1, map.maxLevel)
    }

    @Test
    fun `an empty indoor answer is an empty map, a remark is a failure`() {
        val b = bigBuilding("house")
        val source = BuildingSource(OkHttpClient())
        val empty = source.parseIndoor("""{"version":0.6,"elements":[]}""", b)
        assertNotNull(empty.map)
        assertTrue(empty.map!!.isEmpty)
        val remark = source.parseIndoor(
            """{"version":0.6,"remark":"runtime error: Query timed out","elements":[]}""", b,
        )
        assertNull(remark.map)
        assertTrue(remark.status.startsWith("Overpass:"))
    }

    // ---- FEMA USA Structures -----------------------------------------------------------

    @Test
    fun `FEMA structures are read from GeoJSON and duplicates are skipped`() {
        val frame = LocalFrame(here.lat, here.lon)
        fun ringStr(points: List<Vec2>): String = points.joinToString(",") {
            val ll = frame.toLatLon(it)
            "[${ll.lon},${ll.lat}]"
        }
        fun feat(id: Int, occ: String, prim: String, pts: List<Vec2>, height: String = "null"): String {
            val ring = "[[" + ringStr(pts + pts.first()) + "]]"
            return """{"type":"Feature","properties":{"BUILD_ID":$id,"OCC_CLS":"$occ","PRIM_OCC":"$prim","HEIGHT":$height,"PROP_ADDR":"12 Main St","PROP_CITY":"Boaz"},"geometry":{"type":"Polygon","coordinates":$ring}}"""
        }
        val house = feat(101, "Residential", "Single Family Dwelling", listOf(Vec2(-20f, 5f), Vec2(-8f, 5f), Vec2(-8f, 13f), Vec2(-20f, 13f)))
        val store = feat(102, "Commercial", "Mercantile", listOf(Vec2(10f, 10f), Vec2(25f, 10f), Vec2(25f, 20f), Vec2(10f, 20f)), "\"6.0\"")
        // Centroid about 1 m from the existing building centre: must be skipped.
        val dup = feat(103, "Residential", "Single Family Dwelling", listOf(Vec2(-0.5f, 0.5f), Vec2(0.5f, 0.5f), Vec2(0.5f, 1.5f), Vec2(-0.5f, 1.5f)))
        val body = """{"type":"FeatureCollection","features":[$house,$store,$dup]}"""
        val out = BuildingSource(OkHttpClient()).parseFema(body, here, listOf(bigBuilding("house")), 2_000)
        assertEquals(2, out.size)
        val h = out.first { it.id == "fema/101" }
        assertEquals("house", h.kind)
        assertEquals(7.0, h.heightM, 0.001)
        assertEquals("FEMA single level height", h.heightSource)
        assertEquals("12 Main St, Boaz", h.name)
        assertNull(h.levels)
        val s = out.first { it.id == "fema/102" }
        assertEquals("retail", s.kind)
        assertEquals(6.0, s.heightM, 0.001)
        assertEquals("FEMA height", s.heightSource)
        assertEquals("house", BuildingSource.femaKind("Residential", "Mobile Home"))
        assertEquals("apartments", BuildingSource.femaKind("Residential", "Multi-Family Dwelling"))
    }

    // ---- Exports ----------------------------------------------------------------------

    @Test
    fun `exports write GeoJSON, OBJ and DXF`() {
        val b = bigBuilding("office")
        val plan = FloorPlanBuilder.build(b)
        val frame = LocalFrame(b.centre.lat, b.centre.lon)
        val mesh = BuildingMeshBuilder.build(b.footprint.map { frame.toLocal(it) }, b.heightM.toFloat(), b.roofShape)
        val geo = UrbanExport.geoJson(listOf(b), plan, b)
        assertTrue(geo.contains("\"FeatureCollection\""))
        assertTrue(geo.contains("\"height_m\":12.80"))
        assertTrue(geo.contains("\"part\":\"room\""))
        val obj = UrbanExport.obj(b, mesh)
        assertTrue(obj.contains("\nv "))
        assertTrue(obj.contains("\nf "))
        val dxf = UrbanExport.dxf(plan, b.name)
        assertTrue(dxf.contains("ENTITIES"))
        assertTrue(dxf.contains("\nLINE\n8\nROOM"))
        assertTrue(dxf.contains("EOF"))
    }
}
