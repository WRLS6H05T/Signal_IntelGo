package dev.skyward.rf.ui.theme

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
    val bg = Color(0xFF05070C)
    val surface = Color(0xFF0B111B)
    val surfaceHigh = Color(0xFF121A27)
    val outline = Color(0xFF243044)
    val text = Color(0xFFE8EEF7)
    val textDim = Color(0xFF8FA3BF)
    val cyan = Color(0xFF22D3EE)
    val satellite = Color(0xFF38BDF8)
    val aircraft = Color(0xFFF8FAFC)
    val drone = Color(0xFFF472B6)
    val mesh = Color(0xFF34D399)
    val esp32 = Color(0xFF5BE49B)
    val logged = Color(0xFFC084FC)
    val warn = Color(0xFFFB923C)
    val danger = Color(0xFFF87171)

    /** Surveillance watch: one colour per family, so a hit names itself before it is tapped. */
    val watchFlock = Color(0xFFFB7185)
    val watchAxon = Color(0xFF60A5FA)
    val watchTaser = Color(0xFFFBBF24)
    val watchTracker = Color(0xFFA78BFA)
    val watchRouter = Color(0xFF2DD4BF)
    val watchRadio = Color(0xFFE879F9)

    /**
     * A mapped CCTV camera: neutral grey, because it is street furniture rather than a radio
     * catch. The Flock plate reader keeps the rose the watch layer already gives it.
     */
    val cctv = Color(0xFF94A3B8)

    /**
     * A public KiwiSDR: indigo, the one hue nothing else on the map uses. It has to read as
     * "a receiver somewhere else" at a glance, not as another dish or another tower.
     */
    val kiwi = Color(0xFF818CF8)

    /**
     * A live wreck: cone orange, the colour a road works in. It has to sit beside the watch
     * layer's rose without reading as a surveillance hit, because a crash is not one.
     */
    val wreck = Color(0xFFFF6B35)

    /**
     * A live medical call: the pale blue of the Star of Life. The glyph is a cross, so the
     * colour only has to say "not a crash", not carry the whole meaning on its own.
     */
    val medic = Color(0xFF7DD3FC)

    /**
     * A road condition: the sand of a cone's sleeve. It has to sit beside the crash orange
     * without being mistaken for it - a jam on the WRECK layer is the confusion the traffic
     * layer exists to end - and it is lighter than the sub-GHz yellow so the two never merge.
     */
    val traffic = Color(0xFFF4C95D)

    /** A CC1101 carrier: yellow, because it is a different band and a different kind of thing. */
    val subGhz = Color(0xFFFDE047)

    /** Saved SDR captures and the spectrum they carry. */
    val sdr = Color(0xFF67E8F9)

    /** A MeshCore repeater: infrastructure, so it must not read as another dish on a desk. */
    val meshCore = Color(0xFFA3E635)

    /**
     * The unit badges on the map: blue, white and red for police, EMS and fire.
     *
     * The three have to tell each other apart at a glance over a dark basemap, and none of them
     * borrows a colour a live layer already uses - the white is the one flat aircraft and
     * satellite tint, so it is drawn with a dark rim rather than left to shoulder them.
     */
    val teamPolice = Color(0xFF4F8EF7)
    val teamEms = Color(0xFFE2E8F0)
    val teamFire = Color(0xFFEF4444)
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
