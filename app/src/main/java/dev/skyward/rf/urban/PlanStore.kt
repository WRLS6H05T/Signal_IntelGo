package dev.skyward.rf.urban

import java.io.File
import java.util.Locale

/**
 * Saves and loads hand-drawn plan sketches on disk, one small text file per building.
 * A saved plan loads again at the next start and shows in the 3D viewer.
 */
class PlanStore(private val dir: File) {
    init {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun safeName(id: String): String =
        id.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")

    private fun fileFor(id: String): File = File(dir, safeName(id) + ".plan")

    /** Writes [sketch] for [id]. An empty sketch removes the saved file. */
    fun save(id: String, sketch: PlanSketch): Boolean = runCatching {
        val f = fileFor(id)
        if (sketch.isEmpty) {
            if (f.exists()) f.delete()
            true
        } else {
            val sb = StringBuilder()
            sb.append("id=").append(id.replace('\n', ' ')).append('\n')
            sb.append(String.format(Locale.US, "floor=%.3f\n", sketch.floorZ))
            sb.append("wall=").append(sketch.wallType).append('\n')
            sb.append("stories=").append(sketch.stories).append('\n')
            sb.append(String.format(Locale.US, "pitch=%.2f\n", sketch.roofPitchDeg))
            for (ln in sketch.lines) {
                sb.append(
                    String.format(
                        Locale.US, "L %s %.3f %.3f %.3f %.3f\n",
                        ln.kind, ln.a.x, ln.a.y, ln.b.x, ln.b.y,
                    ),
                )
            }
            for (m in sketch.marks) {
                sb.append(
                    String.format(
                        Locale.US, "M %s %.3f %.3f %.1f\n",
                        m.kind, m.at.x, m.at.y, m.rotDeg,
                    ),
                )
            }
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(sb.toString())
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        }
    }.getOrDefault(false)

    fun load(id: String): PlanSketch? = runCatching {
        val f = fileFor(id)
        if (f.exists()) parse(f.readText()) else null
    }.getOrNull()

    fun loadAll(): Map<String, PlanSketch> = runCatching {
        dir.listFiles()?.filter { it.name.endsWith(".plan") }?.mapNotNull { f ->
            val text = runCatching { f.readText() }.getOrNull() ?: return@mapNotNull null
            val id = text.lineSequence()
                .firstOrNull { it.startsWith("id=") }
                ?.removePrefix("id=")?.trim()
            if (id.isNullOrEmpty()) return@mapNotNull null
            val sk = parse(text)
            if (sk.isEmpty) null else id to sk
        }?.toMap().orEmpty()
    }.getOrDefault(emptyMap())

    private fun parse(text: String): PlanSketch {
        var floorZ = 0f
        var wallType = PLAN_WALL_WOOD
        var stories = 1
        var pitch = 0f
        val lines = ArrayList<PlanLine>()
        val marks = ArrayList<PlanMark>()
        for (raw in text.lineSequence()) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            val p = s.split(" ")
            when (p[0]) {
                "floor" -> p.getOrNull(1)?.toFloatOrNull()
                    ?.let { floorZ = it.coerceIn(0f, PLAN_FLOOR_MAX_M) }
                "wall" -> p.getOrNull(1)
                    ?.takeIf { it == PLAN_WALL_WOOD || it == PLAN_WALL_BRICK || it == PLAN_WALL_TRAILER }
                    ?.let { wallType = it }
                "stories" -> p.getOrNull(1)?.toIntOrNull()?.let { stories = it.coerceIn(1, 2) }
                "pitch" -> p.getOrNull(1)?.toFloatOrNull()
                    ?.let { pitch = it.coerceIn(0f, PLAN_ROOF_MAX_DEG) }
                "L" -> if (p.size >= 6) {
                    val kind = p[1]
                    val ax = p[2].toFloatOrNull()
                    val ay = p[3].toFloatOrNull()
                    val bx = p[4].toFloatOrNull()
                    val by = p[5].toFloatOrNull()
                    if (ax != null && ay != null && bx != null && by != null) {
                        lines.add(PlanLine(Vec2(ax, ay), Vec2(bx, by), kind))
                    }
                }
                "M" -> if (p.size >= 4) {
                    val kind = p[1]
                    val x = p[2].toFloatOrNull()
                    val y = p[3].toFloatOrNull()
                    val rot = p.getOrNull(4)?.toFloatOrNull() ?: 0f
                    if (x != null && y != null) marks.add(PlanMark(Vec2(x, y), kind, rot))
                }
            }
        }
        return PlanSketch(
            lines = lines,
            marks = marks,
            floorZ = floorZ,
            wallType = wallType,
            stories = stories,
            roofPitchDeg = pitch,
        )
    }
}
