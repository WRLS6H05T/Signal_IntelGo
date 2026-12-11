package dev.skyward.rf.peer

import dev.skyward.rf.core.LatLon

/**
 * Builds the snapshot one device sends the other, sized to the link.
 *
 * A snapshot was assembled at full size and dropped whole when it did not fit, which is exactly
 * what a busy street produces: twenty networks, twenty advertisers, a board's intel and the shared
 * entities come to about five and a half kilobytes against a cap of 4 800, so the message never
 * left and the other end saw no fix, no sweep and no intel at all. It looked like a dead link.
 *
 * So the message is trimmed to fit instead. The fix, the totals and the shared intel are the last
 * things dropped - a thinner sweep is a smaller sample, not a wrong one, and the totals still say
 * how many were heard.
 *
 * Android-free on purpose: an off-by-one here silently empties the far end's map, which is the kind
 * of fault no build catches.
 */
object PeerSnapshot {

    /** Names are cut where they are sent: a 32-character SSID is not worth a frame on its own. */
    private const val NAME_CHARS = 20

    /** Board intel is the smaller half of a snapshot: the cable holds one board, not a city. */
    private const val BOARD_ITEMS = 10

    /** A unit number longer than this is a typo, not a number. */
    private const val UNIT_CHARS = 6

    /** The tag is drawn beside the badge, so it stays a short call sign. */
    private const val TAG_CHARS = 12

    /**
     * The snapshot, trimmed until it fits [cap]; null when even the bare message will not.
     *
     * The same message is re-encoded after each trim, so the answer is measured rather than
     * predicted: a size guess that drifts from the wire format is how the drop came back.
     */
    fun build(
        cap: Int,
        id: String,
        name: String,
        at: Long,
        fix: LatLon?,
        sats: Int,
        wifi: List<PeerProtocol.Ap>,
        ble: List<PeerProtocol.Device>,
        wifiTotal: Int,
        bleTotal: Int,
        gpsUsed: Boolean,
        cellUsed: Boolean,
        boardWifi: List<PeerProtocol.Ap> = emptyList(),
        boardBle: List<PeerProtocol.Device> = emptyList(),
        boardWifiTotal: Int = 0,
        boardBleTotal: Int = 0,
        recording: Boolean = false,
        recordName: String = "",
        entities: List<PeerProtocol.Entity> = emptyList(),
        entityTotal: Int = 0,
        share: String = "",
        team: String = "",
        unit: String = "",
        tag: String = "",
    ): PeerProtocol.Message? {
        var boards = trimAps(boardWifi.take(BOARD_ITEMS))
        var boardsBle = trimDevices(boardBle.take(BOARD_ITEMS))
        var wifiRows = trimAps(wifi)
        var bleRows = trimDevices(ble)
        var intel = entities.map { it.copy(name = it.name.take(NAME_CHARS)) }

        while (true) {
            val message = PeerProtocol.Message(
                kind = PeerProtocol.KIND_SKY,
                id = id,
                name = name,
                at = at,
                lat = fix?.lat,
                lon = fix?.lon,
                sats = sats,
                wifi = wifiRows,
                ble = bleRows,
                // The totals are what the device holds, not what the message carried: a trimmed
                // sample must still say how much was trimmed off it.
                wifiTotal = if (wifiTotal > 0) wifiTotal else wifiRows.size,
                bleTotal = if (bleTotal > 0) bleTotal else bleRows.size,
                gpsUsed = gpsUsed,
                cellUsed = cellUsed,
                recording = recording,
                recordName = recordName,
                boardWifi = boards,
                boardBle = boardsBle,
                boardWifiTotal = if (boardWifiTotal > 0) boardWifiTotal else boards.size,
                boardBleTotal = if (boardBleTotal > 0) boardBleTotal else boardsBle.size,
                entities = intel,
                entityTotal = if (entityTotal > 0) entityTotal else intel.size,
                // Carried even when this message ends up holding no intel: the other end compares
                // choices before it decides whether to offer its own table.
                share = share,
                // The unit is a label, not an observation: trimmed last, and never dropped,
                // because a badge with no number is still the right badge.
                team = team,
                unit = unit.take(UNIT_CHARS),
                tag = tag.take(TAG_CHARS),
            )
            if (PeerProtocol.encode(message).toByteArray(Charsets.UTF_8).size <= cap) return message
            // Least telling first. The board's slice is already available to the other end over
            // the cable, the sweep is only this second's sample, and the intel is what the whole
            // link exists to carry.
            when {
                boardsBle.isNotEmpty() -> boardsBle = boardsBle.dropLast(1)
                boards.isNotEmpty() -> boards = boards.dropLast(1)
                bleRows.isNotEmpty() -> bleRows = bleRows.dropLast(1)
                wifiRows.isNotEmpty() -> wifiRows = wifiRows.dropLast(1)
                intel.isNotEmpty() -> intel = intel.dropLast(1)
                else -> return null
            }
        }
    }

    private fun trimAps(rows: List<PeerProtocol.Ap>): List<PeerProtocol.Ap> =
        rows.map { it.copy(name = it.name.take(NAME_CHARS)) }

    private fun trimDevices(rows: List<PeerProtocol.Device>): List<PeerProtocol.Device> =
        rows.map { it.copy(name = it.name.take(NAME_CHARS)) }
}
