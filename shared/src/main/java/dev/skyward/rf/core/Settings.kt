package dev.skyward.rf.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** User-tunable behaviour, persisted as JSON. */
@Serializable
data class Settings(
    val satGroups: List<String> = listOf("stations", "visual", "weather"),
    val aircraftEnabled: Boolean = false,
    val aircraftEndpoint: String = "https://api.adsb.lol/v2/point",
    val meshMqttEnabled: Boolean = false,
    val meshBroker: String = "ssl://mqtt.meshtastic.org:8883",
    val meshTopic: String = "msh/US/2/json/#",
    val meshUser: String = "meshdev",
    val meshPass: String = "large4cats",
    /**
     * MeshCore (WADAMESH and the MQTT observer bridges): a second feed on its own broker,
     * because the observers publish hex packets rather than Meshtastic JSON.
     */
    val meshCoreEnabled: Boolean = false,
    val meshCoreBroker: String = "tcp://broker.hivemq.com:1883",
    /** Observer layout: `meshcore/{IATA}/{device}/packets`, where `raw` holds the hex packet. */
    val meshCoreTopic: String = "meshcore/+/+/packets",
    /**
     * The device address typed for WADAMESH direct transfer and the companion link. The session
     * code is deliberately absent: it is minted per session, shown on the device, and worthless
     * afterwards.
     */
    val wadaHost: String = "",
    /**
     * Link directly to a MeshCore companion radio (WADAMESH) on TCP port 5000 and show its
     * contacts on the mesh layer, without any MQTT feed.
     */
    val wadaLinkEnabled: Boolean = false,
    /**
     * "streets" (OpenStreetMap) or "dark" (OSM tiles darkened at draw time). OSM is the default: it is keyless and
     * serves full-detail tiles, and the canvas desaturates them anyway.
     */
    val tileSource: String = "streets",
    /**
     * The basemap palette: "grey" desaturates the tiles so the live layers are the only colour
     * on the map, "colour" recolours each tile into an atlas - green land, blue water, grey
     * roads. The second is a choice, not the default: an icon competes with a coloured street
     * behind it, and the rig is read at night.
     */
    val mapPalette: String = "grey",
    /**
     * Off: the greyscale basemap is drawn in-app. On: the canvas plots only the live layers
     * and street detail is handed to the phone's own map app, with no tile requests at all.
     */
    val useDeviceMap: Boolean = false,
    /**
     * The phone's own GNSS receiver. Off means stopped, not muted: nothing keeps waking the
     * chip for fixes nothing reads. The map keeps the last position it had.
     */
    val gpsEnabled: Boolean = true,
    /**
     * Offline mode: the GPS constellation and nothing else, from the element sets and map tiles
     * already on the phone. No satellite, aircraft, mesh, peer or weather request is made, so a
     * drive out of signal shows a sky and a map instead of an empty screen.
     */
    val offlineMode: Boolean = false,
    val refreshSatMs: Long = 5_000,
    val refreshAircraftMs: Long = 12_000,
    val dropWeakDots: Boolean = false,
    /** Globe auto-spin as a speed step: 0 off, 1 = 1x, 2 = 3x. */
    val globeSpin: Int = 1,
    /**
     * The ring colour a logged entity takes: "purple" by default, or one of the presets in
     * [dev.skyward.rf.ui.EntityColors]. It used to colour satellites only and now covers every
     * layer; the key keeps its old name so a choice already saved survives the change.
     */
    val satEntityColor: String = "purple",
    /**
     * A running clock in the map's top-right corner; tapping it opens the weather at the GPS
     * pin. Off, nothing is drawn and the weather feed is never asked.
     */
    val showLiveTime: Boolean = true,
    /**
     * Seconds under the clock. Off, the hour and minute are drawn larger in the same corner -
     * which is the size that reads at arm's length on a dash mount.
     */
    val clockSeconds: Boolean = true,
    /**
     * How Setup arranges its cards: "merged" (one list, one scroll), "stacked" (app above
     * devices, each scrolling on its own) or "side" (app beside devices). A phone held upright
     * has width for one column of cards; a tablet, or a phone on its side, has height for two.
     */
    val setupSplit: String = "stacked",
    /** "km" or "mi": what every distance on screen is written in. Stored data stays metric. */
    val distanceUnit: String = "km",
    /** "c" or "f": the weather drop-down's temperature. */
    val tempUnit: String = "c",
    /** Hands-free Watcher: listen for the wake word and obey the spoken commands. */
    val voiceEnabled: Boolean = false,
    /** "female" or "male": which machine voice answers. */
    val voiceGender: String = "female",
    /** Speak the replies and the watch alerts out loud. */
    val voiceAudio: Boolean = true,
    /**
     * Minutes between the Watcher's own intel updates: 0 off, otherwise 3, 5, 7, 10 or 30. The
     * update is the entity table read down, plus whatever has been sighted since the last one.
     */
    val intelUpdateMinutes: Int = 0,
    /**
     * What the Watcher reads when it reports: "intel" (the live table), "entities" (what the
     * log has caught) or "both", intel first. The asked-for report and the timed update read
     * the same setting, so the two never describe different tables.
     */
    val watcherReportStyle: String = "both",
    /** ESP32 sensor boards: BLE advertisements always, MQTT when a Wi-Fi board publishes. */
    val esp32Enabled: Boolean = false,
    /** GhostESP, ESP32 Marauder, Biscuit and anything else ESP32 plugged into the USB port. */
    val esp32UsbEnabled: Boolean = false,
    /**
     * Connect ESP32 field boards over BLE while wardriving.
     *
     * On, the phone subscribes to each board's BLE console and its Wi-Fi and BLE sweeps are
     * logged in the drive that is recording. Off, the link is left alone and no BLE sweep
     * joins the drive. Independent of the ESP32 sensors and USB switches.
     */
    val driveBleLinkEnabled: Boolean = false,
    /**
     * Send live Wi-Fi, BLE and cellular counters to the Watch HUD over BLE.
     *
     * The Watch is a display only: it does not scan or act as a field board. Tap the watch
     * icon on the map to turn the link on again and retry the connection.
     */
    val watchHudEnabled: Boolean = true,
    val esp32MqttEnabled: Boolean = false,
    val esp32Broker: String = "tcp://broker.hivemq.com:1883",
    val esp32Topic: String = "skyward/esp32/#",
    /** Let a board's own GPS stand in while the phone has no fix of its own. */
    val esp32GpsFallback: Boolean = true,
    /**
     * Serial speed for the board on the cable. A GhostESP or Marauder flashed at another rate
     * answers a 115200 probe with noise, which reads exactly like a board that will not scan.
     */
    val esp32Baud: Int = 115200,
    /**
     * Sub-GHz sweeps on a wired board whose firmware has a CC1101. Off, no sub-GHz command is
     * sent and no carrier is logged; the board is otherwise polled exactly as before.
     */
    val subGhzEnabled: Boolean = false,
    /**
     * The sub-GHz sweep command, because the verb differs between GhostESP builds and Marauder
     * revisions and there is no way to ask a firmware which one it wants.
     */
    val subGhzCommand: String = "subghz rx",
    /**
     * SDR receiver (RTL-SDR dongle or ESP-SDR board): the spectrum drop-down on the map, its
     * recording and its pins. Off, the receiver is left alone - not opened, not recorded from,
     * and no panel is drawn.
     */
    val sdrEnabled: Boolean = false,
    /**
     * Tuned centre for the receiver, in MHz, kept between 24 and 6000 MHz. An ESP-SDR board
     * moves a value outside its 2.4 GHz band to 2437 MHz when it attaches.
     */
    val sdrCenterMhz: Double = 433.92,
    /** Which GPIO the board's GPS module transmits on, set from the in-app serial terminal. */
    // GPIO8: where the C3 rig's GPS module is wired. A board with the module elsewhere is set
    // with `gpspin` from the ESP terminal, which saves the pin on the board itself.
    val espGpsPin: Int = 8,
    /** The GPS module's own rate, which is not the console's: 9600 is the usual NMEA default. */
    val espGpsBaud: Int = 9600,
    /** Share scans and GPS with a second phone on the same Wi-Fi or hotspot. */
    val peerEnabled: Boolean = false,
    /** Peer address to dial when broadcast discovery is blocked; blank means find it. */
    val peerHost: String = "",
    /**
     * Whose phone is on the other end: "own" for a second device of yours, "friend" for one
     * someone else is holding. Radios, the fix and board intel travel either way; the entity
     * table crosses only between devices that chose the same setting, and a friend setting keeps
     * whether a drive is recording private. Recorded drives go over the USB cable, not the link.
     */
    val peerShareMode: String = "own",
    /** Scan job per board, keyed by the board's id. See ScanPlan: the peer link assigns none. */
    val scanAssign: Map<String, String> = emptyMap(),
    /** WiGLE account API name and token, used only by the CSV upload button. */
    val wigleName: String = "",
    val wigleToken: String = "",
    /**
     * Optional key for the national dispatch provider: TomTom's traffic incident service.
     *
     * Blank means the two dispatch layers are filled only by the keyless feeds - the California
     * highway patrol and the city CAD sets - which between them cover one state and three
     * cities. With a key the same layers cover the whole country for wrecks, and the keyless
     * feeds keep their medical calls and their local detail alongside it.
     *
     * It is the user's own free-tier key, typed into Setup, and it never leaves the phone except
     * to TomTom.
     */
    val tomtomKey: String = "",
    /**
     * Whether recorded drives go over the cable.
     *
     * One switch for both directions: writing every drive into the folder a cable can reach, and
     * taking a drive a host left in the incoming folder into this phone's list. On by default,
     * because it is how a drive gets to the desk or another handset without the radio link. Off
     * stops both - nothing is written and nothing is imported - and the files already there are
     * left alone rather than deleted: a file on the card was put there by the user or the desk.
     */
    val usbShareEnabled: Boolean = true,
    /**
     * Whether the device switches have already been put back to off once for this install.
     *
     * A file written before the quiet start still says `on` for the aircraft feed, the boards and
     * sub-GHz, so the store flips them once and records that it did. After that the switches are
     * the user's again.
     */
    val quietStartApplied: Boolean = false,
)

/**
 * Fixed capture radius for satellites, in kilometres.
 *
 * It was a slider, and a slider invited a number large enough to catch nearly the whole
 * catalogue on every tick - which is not "overhead", it is the map. 150 km is a pass you can
 * actually work, and it is the same number the engine logs out to.
 */
const val LOG_RADIUS_KM: Double = 150.0

class SettingsStore(private val store: FileStore) {
    private val file = "settings_v1.json"
    private val _state = MutableStateFlow(quietFirstLoad())

    /**
     * The stored settings, with every device and feed switched off the first time this build
     * reads them.
     *
     * The app used to open with the aircraft feed, the wired and MQTT boards, sub-GHz and the
     * peer link already running. The start state is quiet now, and a file saved by that build
     * still holds `on` for those switches, so they are flipped once and the fact recorded.
     *
     * The GPS receiver is deliberately left alone: with no fix nothing on this map has a place,
     * so the input that gives every other one a position stays on.
     */
    private fun quietFirstLoad(): Settings {
        val stored = store.read<Settings>(file) ?: Settings()
        if (stored.quietStartApplied) return stored
        val quiet = stored.copy(
            aircraftEnabled = false,
            meshMqttEnabled = false,
            meshCoreEnabled = false,
            esp32Enabled = false,
            esp32UsbEnabled = false,
            driveBleLinkEnabled = false,
            esp32MqttEnabled = false,
            subGhzEnabled = false,
            sdrEnabled = false,
            peerEnabled = false,
            voiceEnabled = false,
            quietStartApplied = true,
        )
        store.write(file, quiet)
        return quiet
    }

    val state: StateFlow<Settings> = _state
    val current: Settings get() = _state.value

    fun update(block: (Settings) -> Settings) {
        val next = block(current)
        _state.value = next
        store.write(file, next)
    }
}

val appJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}
