package dev.skyward.rf.desktop.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import dev.skyward.rf.core.MapColors

/**
 * The app's palette, on a desktop-shaped canvas.
 *
 * It is the phone's palette, read from the shared [MapColors]: the same dark surfaces and the
 * same RF colours, so a layer, a logged catch or the station looks the same on either screen.
 */
object Desk {
    val bg = Color(MapColors.BG)
    val panel = Color(MapColors.SURFACE)
    val panelHi = Color(MapColors.SURFACE_HIGH)
    val line = Color(MapColors.OUTLINE)
    val text = Color(MapColors.TEXT)
    val dim = Color(MapColors.TEXT_DIM)
    val accent = Color(MapColors.ESP32)
    val cyan = Color(MapColors.CYAN)
    val satellite = Color(MapColors.SATELLITE)
    val aircraft = Color(MapColors.AIRCRAFT)
    val drone = Color(MapColors.DRONE)
    val mesh = Color(MapColors.MESH)
    val esp32 = Color(MapColors.ESP32)
    val logged = Color(MapColors.LOGGED)
    val violet = Color(MapColors.LOGGED)
    val warn = Color(MapColors.WARN)
    val bad = Color(MapColors.DANGER)
    val danger = Color(MapColors.DANGER)

    /** Live cyber attacks: the phone's red-pink, so the same arcs read the same on both screens. */
    val cyber = Color(MapColors.CYBER)

    val watchFlock = Color(MapColors.WATCH_FLOCK)
    val cctv = Color(MapColors.CCTV)
    val kiwi = Color(MapColors.KIWI)
    val wreck = Color(MapColors.WRECK)
    val medic = Color(MapColors.MEDIC)
    val traffic = Color(MapColors.TRAFFIC)

    val issGold = Color(MapColors.ISS_GOLD)
    val birdsGold = Color(MapColors.BIRDS_GOLD)

    val mono: FontFamily = FontFamily.Monospace
}

@Composable
fun DeskTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Desk.accent,
            onPrimary = Desk.bg,
            background = Desk.bg,
            onBackground = Desk.text,
            surface = Desk.panel,
            onSurface = Desk.text,
            surfaceVariant = Desk.panelHi,
            onSurfaceVariant = Desk.dim,
            outline = Desk.line,
            error = Desk.bad,
        ),
        typography = Typography(),
        content = content,
    )
}
