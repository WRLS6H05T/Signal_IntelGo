package dev.skyward.rf.ui.theme

import dev.skyward.rf.core.MapColors


import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Sky {
    val bg = Color(MapColors.BG)
    val surface = Color(MapColors.SURFACE)
    val surfaceHigh = Color(MapColors.SURFACE_HIGH)
    val outline = Color(MapColors.OUTLINE)
    val text = Color(MapColors.TEXT)
    val textDim = Color(MapColors.TEXT_DIM)
    val cyan = Color(MapColors.CYAN)
    val satellite = Color(MapColors.SATELLITE)
    val aircraft = Color(MapColors.AIRCRAFT)
    val drone = Color(MapColors.DRONE)
    val mesh = Color(MapColors.MESH)
    val esp32 = Color(MapColors.ESP32)
    val logged = Color(MapColors.LOGGED)
    val warn = Color(MapColors.WARN)
    val danger = Color(MapColors.DANGER)

    /** Live cyber attacks: hot red-pink so the arcs stand apart from satellites and aircraft. */
    val cyber = Color(MapColors.CYBER)

    /** Surveillance watch: one colour per family, so a hit names itself before it is tapped. */
    val watchFlock = Color(MapColors.WATCH_FLOCK)
    val watchAxon = Color(MapColors.WATCH_AXON)
    val watchTaser = Color(MapColors.WATCH_TASER)
    val watchTracker = Color(MapColors.WATCH_TRACKER)
    val watchRouter = Color(MapColors.WATCH_ROUTER)
    val watchRadio = Color(MapColors.WATCH_RADIO)

    /**
     * A mapped CCTV camera: neutral grey, because it is street furniture rather than a radio
     * catch. The Flock plate reader keeps the rose the watch layer already gives it.
     */
    val cctv = Color(MapColors.CCTV)

    /**
     * A public KiwiSDR: indigo, the one hue nothing else on the map uses. It has to read as
     * "a receiver somewhere else" at a glance, not as another dish or another tower.
     */
    val kiwi = Color(MapColors.KIWI)

    /**
     * A live wreck: cone orange, the colour a road works in. It has to sit beside the watch
     * layer's rose without reading as a surveillance hit, because a crash is not one.
     */
    val wreck = Color(MapColors.WRECK)

    /**
     * A live medical call: the pale blue of the Star of Life. The glyph is a cross, so the
     * colour only has to say "not a crash", not carry the whole meaning on its own.
     */
    val medic = Color(MapColors.MEDIC)

    /**
     * A road condition: the sand of a cone's sleeve. It has to sit beside the crash orange
     * without being mistaken for it - a jam on the WRECK layer is the confusion the traffic
     * layer exists to end - and it is lighter than the sub-GHz yellow so the two never merge.
     */
    val traffic = Color(MapColors.TRAFFIC)

    /** A CC1101 carrier: yellow, because it is a different band and a different kind of thing. */
    val subGhz = Color(MapColors.SUB_GHZ)

    /** Saved SDR captures and the spectrum they carry. */
    val sdr = Color(MapColors.SDR)

    /** A MeshCore repeater: infrastructure, so it must not read as another dish on a desk. */
    val meshCore = Color(MapColors.MESH_CORE)
}

private val scheme = darkColorScheme(
    primary = Sky.cyan,
    onPrimary = Color(0xFF04141A),
    primaryContainer = Color(0xFF0E3A45),
    onPrimaryContainer = Sky.cyan,
    secondary = Sky.mesh,
    onSecondary = Color(0xFF04140D),
    tertiary = Sky.logged,
    background = Sky.bg,
    onBackground = Sky.text,
    surface = Sky.surface,
    onSurface = Sky.text,
    surfaceVariant = Sky.surfaceHigh,
    onSurfaceVariant = Sky.textDim,
    outline = Sky.outline,
    error = Sky.danger,
)

val Mono = FontFamily.Monospace

private val typography = Typography(
    displaySmall = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 30.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 21.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    titleSmall = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 12.sp, letterSpacing = 1.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp),
    labelSmall = TextStyle(fontFamily = Mono, fontSize = 10.sp, letterSpacing = 0.8.sp),
    labelMedium = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.6.sp),
)

@Composable
fun SkywardTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
