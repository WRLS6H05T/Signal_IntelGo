package dev.skyward.rf.desktop.wardrive

import dev.skyward.rf.core.LatLon
import dev.skyward.rf.core.appJson
import dev.skyward.rf.wardrive.WardriveImport
import dev.skyward.rf.wardrive.WardrivePoint
import dev.skyward.rf.wardrive.WardriveSession
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * Drives that arrived from the handset, kept where the desk keeps everything else.
 *
 * A drive arrives over the cable, as the same JSON the phone recorded, pulled out of the phone's
 * own export folder; this is where it lands. One file per drive, named after its id, so a second
 * pull of the same drive overwrites rather than duplicating - the phone re-writes a session that
 * is still recording.
 *
 * The stored text is what the phone wrote, with [WardriveSession.from] stamped with the sender's
 * name when the phone did not write one: a drive on this desk has to say which device recorded it.
 */
class DeskDrives(home: File) {

    /** One saved drive, as the Setup pane lists it. */
    data class Row(
        val id: String,
        val name: String,
        val startedAt: Long,
        val points: Int,
        val km: Double,
        val wifi: Int,
        val ble: Int,
        val from: String,
    )

    /** One signal heard during any saved drive, strongest hearing kept. */
    data class SignalRow(
        val kind: String,
        val address: String,
        val name: String,
        val rssi: Int,
        val channel: Int,
        val security: String,
        val from: String,
        /** BLE only: the advertisement's SIG company id, or 0; and the service UUIDs it listed. */
        val companyId: Int = 0,
        val serviceUuids: List<String> = emptyList(),
    )

    private val dir = File(home, "wardrive").apply { mkdirs() }

    /**
     * Writes [payload] if it reads as a drive; null when it does not.
     *
     * Validation and encoding go through the phone's own reader and JSON settings, so the desk
     * refuses a newer build's file and writes the schema field exactly as the phone does.
     */
    fun save(payload: String, from: String): Row? {
        val session = (WardriveImport.read(payload) as? WardriveImport.Result.Parsed)?.session
            ?: return null
        val stamped = if (session.from.isBlank()) session.copy(from = from.take(32)) else session
        val file = File(dir, "peer_${stamped.id}.json")
        runCatching { file.writeText(appJson.encodeToString(WardriveSession.serializer(), stamped)) }
            .onFailure { return null }
        return row(stamped)
    }

    /** The file one saved drive is stored in, for the copy that goes back out over the cable. */
    fun pathOf(id: String): File? = File(dir, "peer_$id.json").takeIf { it.isFile }

    /**
     * The fixes of one saved drive.
     *
     * The map needs more than the line: the phone paints a drive as one dot per fix on its
     * red-to-green scale, so the scores and the radios heard at each fix have to come through.
     */
    fun points(id: String): List<WardrivePoint> = runCatching {
                    appJson.decodeFromString(WardriveSession.serializer(), File(dir, "peer_$id.json").readText())
    }.getOrNull()?.points.orEmpty()

    /**
     * Every signal the saved drives heard, one row per signal.
     *
     * A drive records the radios at each fix it heard them, so one network appears at hundreds
     * of fixes. The strongest hearing is kept: it is the one that says whether the network was
     * beside you or across the road, and it is the hearing whose security was read cleanly.
     */
    fun signals(): List<SignalRow> {
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") } ?: return emptyList()
        val best = LinkedHashMap<String, SignalRow>()
        for (file in files) {
            val session = runCatching {
                appJson.decodeFromString(WardriveSession.serializer(), file.readText())
            }.getOrNull() ?: continue
            val sender = session.from.ifBlank { session.name }
            for (fix in session.points) {
                for (heard in fix.networks) {
                    val row = SignalRow(
                        kind = heard.kind.name,
                        address = heard.id,
                        name = heard.name,
                        rssi = heard.rssi,
                        channel = heard.channel,
                        security = heard.security,
                        from = sender,
                        companyId = heard.companyId,
                        serviceUuids = heard.serviceUuids,
                    )
                    val key = row.kind + "|" + row.address
                    val seen = best[key]
                    if (seen == null || row.rssi > seen.rssi) best[key] = row
                }
            }
        }
        return best.values.sortedByDescending { it.rssi }
    }

    /** Every saved drive, newest first. Unreadable files are skipped rather than listed empty. */
    fun list(): List<Row> {
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching { appJson.decodeFromString(WardriveSession.serializer(), file.readText()) }.getOrNull()
        }.map { row(it) }.sortedByDescending { it.startedAt }
    }

    /** The drive's fixes in order: what the map draws as its track. */
    fun track(id: String): List<LatLon> {
        val file = File(dir, "peer_$id.json")
        if (!file.isFile) return emptyList()
        val session = runCatching {
            appJson.decodeFromString(WardriveSession.serializer(), file.readText())
        }.getOrNull() ?: return emptyList()
        return session.points.map { LatLon(it.lat, it.lon) }
    }

    private fun row(session: WardriveSession) = Row(
        id = session.id,
        name = session.name,
        startedAt = session.startedAt,
        points = session.points.size,
        km = session.km,
        wifi = session.wifiAps,
        ble = session.bleDevices,
        from = session.from,
    )
}
