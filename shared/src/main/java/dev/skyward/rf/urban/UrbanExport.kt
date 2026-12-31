package dev.skyward.rf.urban

import dev.skyward.rf.core.LatLon
import java.util.Locale

/**
 * Exports for the urban scanner: GeoJSON footprints, an OBJ mesh and an ASCII DXF floor plan.
 *
 * Everything is written with plain string builders, so the APK needs no CAD or GIS library
 * and the output opens in QGIS, Blender, AutoCAD and LibreCAD.
 */
object UrbanExport {

    fun geoJson(buildings: List<Building>, plan: FloorPlan? = null, building: Building? = null): String {
        val sb = StringBuilder()
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true
        for (b in buildings) {
            if (!first) sb.append(',')
            first = false
            sb.append("{\"type\":\"Feature\",\"id\":\"").append(escape(b.id)).append("\",")
            sb.append("\"properties\":{")
            sb.append("\"id\":\"").append(escape(b.id)).append("\",")
            sb.append("\"name\":\"").append(escape(b.name)).append("\",")
            sb.append("\"building\":\"").append(escape(b.kind)).append("\",")
            sb.append("\"levels\":").append(b.levels ?: 0).append(",")
            sb.append("\"height_m\":").append(fmt(b.heightM)).append(",")
            sb.append("\"height_source\":\"").append(escape(b.heightSource)).append("\",")
            sb.append("\"roof_shape\":\"").append(escape(b.roofShape)).append("\",")
            sb.append("\"area_m2\":").append(fmt(b.areaM2)).append(",")
            sb.append("\"base_elevation_m\":")
            if (b.baseElevM != null) sb.append(fmt(b.baseElevM)) else sb.append("null")
            sb.append("},")
            sb.append("\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[")
            val ring = closeRing(b.footprint)
            for ((i, p) in ring.withIndex()) {
                if (i > 0) sb.append(',')
                sb.append('[').append(fmt(p.lon, 7)).append(',').append(fmt(p.lat, 7)).append(']')
            }
            sb.append("]]}}")
        }
        if (plan != null && building != null) {
            val frame = LocalFrame(building.centre.lat, building.centre.lon)
            fun addPolyFeature(kind: String, poly: List<Vec2>, extra: String = "") {
                if (poly.size < 3) return
                if (!first) sb.append(',')
                first = false
                sb.append("{\"type\":\"Feature\",\"properties\":{\"building_id\":\"")
                    .append(escape(building.id)).append("\",\"part\":\"").append(kind).append("\"")
                    .append(extra).append("},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[")
                for ((i, p) in poly.withIndex()) {
                    if (i > 0) sb.append(',')
                    val ll = frame.toLatLon(p)
                    sb.append('[').append(fmt(ll.lon, 7)).append(',').append(fmt(ll.lat, 7)).append(']')
                }
                val close = frame.toLatLon(poly.first())
                sb.append(",[").append(fmt(close.lon, 7)).append(',').append(fmt(close.lat, 7)).append("]]]}}")
            }
            addPolyFeature("corridor", plan.corridor)
            for (r in plan.rooms) {
                addPolyFeature("room", r.poly, ",\"room\":\"${r.label}\",\"area_m2\":${fmt(r.areaM2.toDouble())}")
            }
        }
        sb.append("]}")
        return sb.toString()
    }

    /** Wavefront OBJ mesh with Y up, in metres relative to the building's own frame. */
    fun obj(building: Building, mesh: BuildingMesh): String {
        val frame = LocalFrame(building.centre.lat, building.centre.lon)
        val sb = StringBuilder()
        sb.append("# Signal_IntelGo 3D urban scanner\n")
        sb.append("# building ").append(building.id).append(' ')
            .append(building.name.replace('\n', ' ')).append('\n')
        sb.append("# height ").append(fmt(building.heightM)).append(" m, roof ")
            .append(building.roofShape).append(", kind ").append(building.kind).append('\n')
        sb.append("o ").append(safeName(building.id)).append('\n')
        for (v in mesh.vertices) {
            // OBJ is Y-up; our frame is x east, y north, z up.
            sb.append("v ").append(fmt(v.x.toDouble(), 3)).append(' ')
                .append(fmt(v.z.toDouble(), 3)).append(' ')
                .append(fmt(-v.y.toDouble(), 3)).append('\n')
        }
        sb.append("g walls_roof\n")
        for (t in mesh.triangles) {
            sb.append("f ").append(t.a + 1).append(' ').append(t.b + 1).append(' ').append(t.c + 1).append('\n')
        }
        // Reference to the frame so an importer can georeference the mesh.
        val o = frame.toLatLon(Vec2(0f, 0f))
        sb.append("# origin lat ").append(fmt(o.lat, 7)).append(" lon ").append(fmt(o.lon, 7)).append('\n')
        return sb.toString()
    }

    /** ASCII DXF (R12) with LINE entities on layers ROOM, CORRIDOR, DOOR, EXIT and WALL. */
    fun dxf(plan: FloorPlan, buildingName: String = ""): String {
        val sb = StringBuilder()
        fun line(layer: String, a: Vec2, b: Vec2) {
            sb.append("0\nLINE\n8\n").append(layer).append('\n')
            sb.append("10\n").append(fmt(a.x.toDouble(), 3)).append('\n')
            sb.append("20\n").append(fmt(a.y.toDouble(), 3)).append('\n')
            sb.append("11\n").append(fmt(b.x.toDouble(), 3)).append('\n')
            sb.append("21\n").append(fmt(b.y.toDouble(), 3)).append('\n')
        }
        fun poly(layer: String, p: List<Vec2>) {
            for ((a, b) in FloorPlanBuilder.edgesOf(p)) line(layer, a, b)
        }
        sb.append("0\nSECTION\n2\nHEADER\n")
        sb.append("9\n\$ACADVER\n1\nAC1009\n")
        sb.append("0\nENDSEC\n")
        sb.append("0\nSECTION\n2\nENTITIES\n")
        if (buildingName.isNotBlank()) {
            sb.append("999\n").append(buildingName.replace('\n', ' ')).append('\n')
        }
        poly("WALL", plan.footprint)
        poly("CORRIDOR", plan.corridor)
        for (r in plan.rooms) poly("ROOM", r.poly)
        for (d in plan.doors) {
            val half = d.width / 2f
            line("DOOR", Vec2(d.at.x - half, d.at.y), Vec2(d.at.x + half, d.at.y))
        }
        for (e in plan.exits) {
            line("EXIT", Vec2(e.x - 0.5f, e.y), Vec2(e.x + 0.5f, e.y + 0.5f))
            line("EXIT", Vec2(e.x - 0.5f, e.y - 0.5f), Vec2(e.x + 0.5f, e.y))
        }
        sb.append("0\nENDSEC\n0\nEOF\n")
        return sb.toString()
    }

    private fun closeRing(poly: List<LatLon>): List<LatLon> {
        if (poly.size > 1 && poly.first() == poly.last()) return poly
        return poly + poly.first()
    }

    private fun escape(s: String): String = buildString {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 32) append(' ') else append(ch)
            }
        }
    }

    private fun safeName(s: String): String = s.map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '_' }
        .joinToString("")

    private fun fmt(v: Double, digits: Int = 2): String =
        String.format(Locale.US, "%.${digits}f", v)
}
