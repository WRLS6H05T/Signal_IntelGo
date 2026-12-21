package dev.skyward.rf.core

import dev.skyward.rf.meshcore.MeshCore

import kotlinx.serialization.Serializable

/**
 * Shared value types for the app.
 *
 * Persisted types are @Serializable; live "view" types are plain data classes that are
 * recomputed on every refresh tick.
 */

@Serializable
data class LatLon(val lat: Double, val lon: Double)

/**
 * Which radio the observation came from.
 *
 * SUBGHZ is a CC1101 on a wired GhostESP or Marauder rather than a phone radio: it hears
 * keyfobs, sensors and gate remotes, which have no address to sweep for, so its identity is the
 * frequency the carrier appeared on.
 */
@Serializable
enum class RfKind { WIFI, BLE, SUBGHZ }

/** One Wi-Fi BSSID or BLE advertiser heard at a moment in time. */
@Serializable
data class RfObservation(
    val kind: RfKind,
    val id: String,
    val name: String,
    /** dBm, typically -30 (right next to it) .. -100 (edge of range). */
    val rssi: Int,
    val channel: Int = 0,
    val security: String = "",
    val freqMhz: Int = 0,
    val seenAt: Long = 0L,
    /** "local", "peer" or "board": which radio heard it, so each can be placed at its own fix. */
    val source: String = "local",
    /**
     * The maker's SIG company id from the advertisement's 0xFF block, or 0 when it carried none.
     *
     * This is what identifies an advertiser that hides behind a randomised address: the address is
     * made up, but the manufacturer data still names the company that wrote it.
     */
    val companyId: Int = 0,
    /** Service UUIDs the advertisement listed, long or short form; empty for Wi-Fi. */
    val serviceUuids: List<String> = emptyList(),
)

/**
 * Airspace layers that can be "logged" during a drive.
 *
 * CAMERA and KIWI are the two layers this app never writes: a mapped camera and a public
 * KiwiSDR are positions read from somebody else's list, not a radio catch, so they are fetched
 * and listed rather than caught.
 *
 * WRECK and MEDIC are the same kind of thing: live dispatch calls read from a public CAD feed,
 * not radio catches. A crash that has been cleared is not this phone's intel, so neither layer
 * is ever written to the registry.
 *
 * TRAFFIC is the third kind: what a provider says about the road itself - a jam, a lane or road
 * closure, roadworks, a broken-down vehicle, weather on a carriageway. It is drawn as a road
 * report and never as a crash, because the two are not the same thing to see ahead of you.
 */
@Serializable
enum class Layer {
    SATELLITE, AIRCRAFT, DRONE, MESH, CELL, ESP32, WATCH, CAMERA, KIWI, WRECK, MEDIC, TRAFFIC, CYBER,
}

/**
 * One live cyber attack reported by Check Point's public threat map feed.
 *
 * Each event is two places - where the attack came from and where it landed - so the map can
 * shoot an arc between them. Coordinates are the feed's own, not rows this app heard.
 */
data class CyberAttackView(
    val id: String,
    /** When this app received the event, for the arc's short animation. */
    val at: Long,
    /** `exploit`, `malware`, `phishing` or whatever type the feed names. */
    val kind: String,
    val name: String,
    val srcCountry: String,
    val dstCountry: String,
    val srcLat: Double,
    val srcLon: Double,
    val dstLat: Double,
    val dstLon: Double,
    val count: Int = 1,
)

/**
 * The two kinds of camera a street carries: a plate reader and a surveillance camera.
 *
 * FLOCK covers every ALPR unit the map holds, because that is what the mapping records and the
 * vendors build the same thing; [CameraView.manufacturer] is what names the actual one.
 */
enum class CameraKind { FLOCK, CCTV }

/**
 * A camera read from a map rather than heard from a radio.
 *
 * The position is the camera's own, recorded by a volunteer who stood in front of it - the one
 * thing a radio hit can never give. The telemetry is what the map says about the installation,
 * and [liveFeed] is the camera's own picture when it publishes one.
 */
data class CameraView(
    /** `node/123` or `way/456`: the OpenStreetMap element this camera is. */
    val id: String,
    val kind: CameraKind,
    val lat: Double,
    val lon: Double,
    val name: String,
    val operator: String = "",
    val manufacturer: String = "",
    /** `fixed`, `dome`, `panning`: how the housing is built. */
    val cameraType: String = "",
    /** Degrees the camera faces, when the mapping records it. */
    val directionDeg: Double? = null,
    val mount: String = "",
    /** What it watches: `traffic`, `public`, `station` and so on. */
    val zone: String = "",
    /** `public`, `outdoor`, `indoor`: the mapping's own view of the installation. */
    val install: String = "",
    val ref: String = "",
    val distanceKm: Double = 0.0,
    /** The camera's own stream or page, empty when the map carries none. */
    val liveFeed: String = "",
    /** How [liveFeed] can be opened: "HLS stream", "MJPEG stream", "video file", "web page". */
    val feedKind: String = "",
)

/**
 * A public KiwiSDR: an HF receiver its owner put on the internet and listed.
 *
 * Nothing here is heard by this phone. The receiver stands somewhere else entirely, and [url] is
 * the operator's own page - which is also where the audio comes out, because a Kiwi streams its
 * spectrum and sound over a browser connection rather than over a link this app could play.
 *
 * [loHz] and [hiHz] are the coverage the receiver advertises, so the card only offers a band it
 * can actually hear.
 */
data class KiwiSdrView(
    val id: String,
    val name: String,
    /** The operator's own address, e.g. `http://host:8073`. */
    val url: String,
    val lat: Double,
    val lon: Double,
    val loHz: Long = 0L,
    val hiHz: Long = 30_000_000L,
    val users: Int = 0,
    val usersMax: Int = 0,
    /** HF signal-to-noise as the receiver reports it, in dB. */
    val snr: Int = 0,
    val antenna: String = "",
    /** What the operator runs: "KiwiSDR 1 v1.832" and so on. */
    val hardware: String = "",
    val grid: String = "",
    val distanceKm: Double = 0.0,
) {
    /** True when every channel is taken, so a listener would be queued or refused. */
    val full: Boolean get() = usersMax > 0 && users >= usersMax

    /** Advertised coverage as a band label: `0-30 MHz`, `0.5-1.7 MHz`. */
    val coverage: String
        get() {
            fun mhz(hz: Long): String {
                val m = hz / 1_000_000.0
                return if (m >= 10.0) {
                    String.format(java.util.Locale.US, "%.0f", m)
                } else {
                    String.format(java.util.Locale.US, "%.1f", m).trimEnd('0').trimEnd('.')
                }
            }
            return mhz(loHz) + "\u2013" + mhz(hiHz) + " MHz"
        }
}
/**
 * The three kinds of live call this app plots: a wreck, a medical call and a road condition.
 *
 * WRECK is a collision or a hit-and-run; MEDIC is the response an ambulance was requested for.
 * The two overlap, because an injury collision is both - [IncidentView.medical] is what says so.
 *
 * TRAFFIC is the road rather than an emergency on it: a jam, a closure, roadworks, a
 * broken-down vehicle. It is never medical, and a jam must never be drawn as a wreck - that is
 * the whole reason it has a layer of its own instead of being folded into WRECK.
 */
enum class IncidentKind { WRECK, MEDIC, TRAFFIC }

/**
 * What a road report is about, so a jam, a closure and roadworks do not share one glyph.
 *
 * SLOWDOWN is slow or queuing traffic (a jam, a lane reduced, a broken-down vehicle).
 * ROAD_CLOSED is a closed road or lane, drawn as a barricade. CONSTRUCTION is roadworks,
 * drawn as cones. Other road conditions the provider publishes (weather, flooding) stay on
 * the slowdown road so every traffic marker still has one of the three shapes.
 */
enum class TrafficKind { SLOWDOWN, ROAD_CLOSED, CONSTRUCTION }

/**
 * A live call from a public dispatch feed: a car wreck or a medical emergency.
 *
 * Nothing here was heard by this phone. These are the positions a dispatch centre published for
 * the calls it is running right now, so they belong on the street they are on and they go away
 * when the centre clears them - which is the opposite of an entity, and why nothing is logged.
 *
 * [type] is the centre's own wording and is deliberately not rewritten: "1183-Trfc
 * Collision-Unkn Inj" is what the dispatcher typed, and paraphrasing it would be this app
 * saying something the feed did not.
 */
data class IncidentView(
    val id: String,
    val kind: IncidentKind,
    val lat: Double,
    val lon: Double,
    /** The call type as the centre logged it, code and phrase included. */
    val type: String,
    /** For [IncidentKind.TRAFFIC]: which road glyph this report draws. */
    val trafficKind: TrafficKind = TrafficKind.SLOWDOWN,
    /** Where it is, in the centre's words: "NB 110 TORRANCE #1 LN". */
    val place: String = "",
    /** The centre or agency that logged the call. */
    val agency: String = "",
    /** When the call was opened. */
    val at: Long = 0L,
    /** The latest line added to the log, when there is one. */
    val detail: String = "",
    /** Units assigned, as the log counts them. */
    val units: Int = 0,
    /** An ambulance was requested: the one fact a wreck card is read for. */
    val medical: Boolean = false,
    /** Which feed this came from, so the card never leaves the source to be guessed. */
    val source: String = "",
    val distanceKm: Double = 0.0,
    /**
     * What the provider says it is costing the road, when it says anything at all.
     *
     * A dispatch centre's log has none of this - it has units and an ambulance - so these are
     * zero or blank on every row that did not come from a traffic provider, and the card prints
     * only the ones that were published. See [IncidentFacts] for the wording.
     */
    val delayS: Int = 0,
    val lengthM: Int = 0,
    /** The provider's own severity bucket: 0 unknown, 1 minor, 2 moderate, 3 major, 4 undefined. */
    val severity: Int = 0,
    /** How many separate reports the provider merged into this one. */
    val reports: Int = 0,
    /** When the provider expects it to clear, or 0 when it gives no time. */
    val clearsAt: Long = 0L,
    /** The road numbers the provider names, comma-joined; blank when it names none. */
    val roads: String = "",
)

/**
 * ECEF position and velocity at the moment an element set was propagated.
 *
 * The map carries the satellite forward from this point between ticks, so it moves every
 * frame instead of stepping once per propagation. Position is in kilometres, velocity in
 * kilometres per second, both in the rotating Earth frame.
 */
data class SatFix(
    val xKm: Double,
    val yKm: Double,
    val zKm: Double,
    val vxKms: Double,
    val vyKms: Double,
    val vzKms: Double,
    val atMs: Long,
)

data class SatView(
    val noradId: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val altKm: Double,
    val elevation: Double,
    val azimuth: Double,
    val rangeKm: Double,
    /** 0..100 estimated signal quality (elevation driven), used for the logged readout. */
    val score: Int,
    val logged: Boolean = false,
    /** Position and velocity at the tick, for the map's dead reckoning between ticks. */
    val fix: SatFix? = null,
)

data class AircraftView(
    val hex: String,
    val callSign: String,
    val reg: String,
    val type: String,
    val lat: Double,
    val lon: Double,
    val altFt: Int?,
    val groundSpeedKt: Double,
    val trackDeg: Double,
    val verticalRateFpm: Int,
    val squawk: String,
    val category: String,
    val distanceKm: Double,
    /** 0..100 rough link budget from distance (1090 MHz free-space path loss). */
    val score: Int,
    val logged: Boolean = false,
    /** Wall-clock time of the reported fix, so the map can carry it forward between polls. */
    val seenAtMs: Long = 0L,
)

data class DroneView(
    val mac: String,
    val uasId: String,
    val operatorId: String,
    val lat: Double?,
    val lon: Double?,
    val altM: Double?,
    val heightM: Double?,
    val speedMs: Double?,
    val headingDeg: Double?,
    val rssi: Int,
    val lastSeen: Long,
    val distanceKm: Double?,
    /** 0..100 from BLE RSSI. */
    val score: Int,
    val logged: Boolean = false,
)

data class MeshNode(
    val id: String,
    val name: String,
    val lat: Double?,
    val lon: Double?,
    val altitudeM: Int = 0,
    /** LoRa SNR in dB, -20..+12. */
    val snr: Double = 0.0,
    val hops: Int = 0,
    val batteryPct: Int = -1,
    val lastSeen: Long = 0L,
    val source: String = "mqtt",
    val rssi: Int? = null,
    /** MeshCore role when the node advertised one; Meshtastic nodes stay UNKNOWN. */
    val role: MeshCore.Role = MeshCore.Role.UNKNOWN,
    /** Hex public key for a MeshCore node: its identity, and the first byte is its hash. */
    val pubkey: String = "",
    val distanceKm: Double? = null,
    /** 0..100 from LoRa SNR (or BLE RSSI when the node is only heard locally). */
    val score: Int = 0,
    val logged: Boolean = false,
)

/**
 * An ESP32 sensor board, heard over BLE or publishing over MQTT.
 *
 * A board without a GPS module has no position of its own and is placed at the observer,
 * so [sats] is what tells you whether [lat]/[lon] are the board's own fix or a stand-in.
 */
data class Esp32Node(
    val id: String,
    val name: String,
    val lat: Double?,
    val lon: Double?,
    val altM: Int? = null,
    val sats: Int = 0,
    val hdop: Double? = null,
    val batteryPct: Int = -1,
    val wifiCount: Int = 0,
    val bleCount: Int = 0,
    /** True when the board reports a CC1101: the sub-GHz radio is fitted, not just supported. */
    val subGhz: Boolean = false,
    /** Sub-GHz carriers the board's last sweep caught, not how many it has ever seen. */
    val subGhzHits: Int = 0,
    val moving: Boolean = false,
    val firmware: String = "",
    /** Firmware family when the board identified itself, e.g. GhostESP or ESP32 Marauder. */
    val board: String = "",
    /** USB product string or bridge chip, when the board is plugged in. */
    val chip: String = "",
    /**
     * The radio silicon, when the console named it: "ESP32-C5", "ESP32-S3" and so on.
     *
     * Kept apart from [chip] because those are different strings on a dev board: the USB
     * product name is the bridge or the USB-Serial/JTAG unit ("USB JTAG/serial debug unit"),
     * while the chip only appears in the boot banner the console prints. Reading the wrong one
     * is why a dual-band C5 was offered 2.4 GHz and BLE only.
     */
    val silicon: String = "",
    val uptimeS: Long = 0L,
    val rssi: Int? = null,
    /** "ble" when heard directly, "mqtt" when it published over Wi-Fi, "usb" when wired. */
    val source: String = "ble",
    val lastSeen: Long = 0L,
    val distanceKm: Double? = null,
    /** 0..100 from GNSS quality, or from RSSI when the board has no fix. */
    val score: Int = 0,
    val logged: Boolean = false,
) {
    /**
     * True when the board identifies a dual-band radio. Classic ESP32 and S3 are 2.4 GHz only;
     * the C5 is the one that hears 5 GHz, and a board that says so is offered the choice.
     */
    val dualBand: Boolean
        get() = listOf(silicon, chip, board, firmware).any {
            it.contains("C5", ignoreCase = true) ||
                it.contains("dual", ignoreCase = true) ||
                it.contains("5GHz", ignoreCase = true) ||
                it.contains("5 GHz", ignoreCase = true)
        }

    /** A GPS module that has actually reported something. */
    val hasGps: Boolean get() = sats > 0 || hdop != null

    /** BLE sweeping is only offered when the firmware has shown it sweeps BLE at all. */
    val hasBle: Boolean get() = bleCount > 0 || board.isNotBlank() || firmware.isNotBlank() ||
        silicon.isNotBlank()
}

data class CellView(
    val key: String,
    val radio: String,
    val operator: String,
    val mcc: String,
    val mnc: String,
    val area: Int,
    val cellId: Long,
    val dbm: Int,
    /** Where the tower was first heard: Android exposes no mast coordinates. */
    val lat: Double,
    val lon: Double,
    val lastSeen: Long,
    val registered: Boolean,
    val score: Int,
    val logged: Boolean = false,
)

/**
 * A matched piece of surveillance hardware.
 *
 * A handset radio reports no bearing, so [lat]/[lon] are the observer's fix - the place the
 * device was heard from - nudged a few metres so several hits do not draw as one dot. That is
 * the honest answer: "here, and somewhere within radio range", not a triangulated position.
 */
data class WatchView(
    val kind: WatchKind,
    val id: String,
    val name: String,
    val radio: RfKind,
    val rssi: Int,
    val source: String,
    val lat: Double,
    val lon: Double,
    val score: Int,
    val logged: Boolean = false,
    val lastSeen: Long = 0L,
    /** How the match was made, e.g. "name + manufacturer id". */
    val confidence: String = "",
)

/** Health of a network feed, surfaced in the HUD so silent failures are visible. */
data class FeedStatus(
    val ok: Boolean? = null,
    val detail: String = "",
    val at: Long = 0L,
    val count: Int = 0,
)

/** An entity captured while a wardrive session was running. */
@Serializable
data class LoggedEntity(
    val key: String,
    val layer: Layer,
    val name: String,
    val lat: Double,
    val lon: Double,
    val firstSeen: Long,
    val lastSeen: Long,
    val sightings: Int = 1,
    /**
     * What the layer knows beyond a name, when it knows more: an aircraft's type designator, the
     * silicon a board reported. Empty for a layer with nothing extra to say, and empty in files
     * written before this existed, which is why it carries a default.
     */
    val detail: String = "",
)

fun LatLon.pretty(): String = String.format("%.5f, %.5f", lat, lon)
