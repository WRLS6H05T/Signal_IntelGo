package dev.skyward.rf.core

/**
 * One palette for the phone and the desk.
 *
 * Both maps read these ARGB values, so a layer has the same colour on either screen. The values
 * are the phone's original palette; the desk used to carry its own near-matches, which made the
 * same satellite, ISS or road report look like a different thing on each device.
 */
object MapColors {
    val BG: Int = 0xFF05070C.toInt()
    val SURFACE: Int = 0xFF0B111B.toInt()
    val SURFACE_HIGH: Int = 0xFF121A27.toInt()
    val OUTLINE: Int = 0xFF243044.toInt()
    val TEXT: Int = 0xFFE8EEF7.toInt()
    val TEXT_DIM: Int = 0xFF8FA3BF.toInt()

    val CYAN: Int = 0xFF22D3EE.toInt()
    val SATELLITE: Int = 0xFF38BDF8.toInt()
    val AIRCRAFT: Int = 0xFFF8FAFC.toInt()
    val DRONE: Int = 0xFFF472B6.toInt()
    val MESH: Int = 0xFF34D399.toInt()
    val ESP32: Int = 0xFF5BE49B.toInt()
    val LOGGED: Int = 0xFFC084FC.toInt()
    val WARN: Int = 0xFFFB923C.toInt()
    val DANGER: Int = 0xFFF87171.toInt()
    val CYBER: Int = 0xFFF43F5E.toInt()

    val WATCH_FLOCK: Int = 0xFFFB7185.toInt()
    val WATCH_AXON: Int = 0xFF60A5FA.toInt()
    val WATCH_TASER: Int = 0xFFFBBF24.toInt()
    val WATCH_TRACKER: Int = 0xFFA78BFA.toInt()
    val WATCH_ROUTER: Int = 0xFF2DD4BF.toInt()
    val WATCH_RADIO: Int = 0xFFE879F9.toInt()

    val CCTV: Int = 0xFF94A3B8.toInt()
    val KIWI: Int = 0xFF818CF8.toInt()
    val WRECK: Int = 0xFFFF6B35.toInt()
    val MEDIC: Int = 0xFF7DD3FC.toInt()
    val TRAFFIC: Int = 0xFFF4C95D.toInt()
    val SUB_GHZ: Int = 0xFFFDE047.toInt()
    val SDR: Int = 0xFF67E8F9.toInt()
    val MESH_CORE: Int = 0xFFA3E635.toInt()

    /** The station is always gold, logged or not: the one object everyone looks for. */
    val ISS_GOLD: Int = 0xFFFFC53D.toInt()
    /** BIRDS-3 takes a warmer gold when caught: three first satellites, not the station. */
    val BIRDS_GOLD: Int = 0xFFFFD166.toInt()
}
