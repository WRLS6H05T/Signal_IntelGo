package dev.skyward.rf.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skyward.rf.scan.BleWatchHud
import dev.skyward.rf.ui.theme.Sky

/**
 * Small watch status chip for the map status stack. The Watch is a HUD, not a peer card:
 * the chip shows its link state and the reason a connection attempt failed. A tap starts
 * the link and retries, or asks for Bluetooth permission when it is missing.
 */
@Composable
fun WatchHudIcon(
    state: BleWatchHud.State,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent: Color = when (state.phase) {
        BleWatchHud.Phase.OFF -> Sky.textDim
        BleWatchHud.Phase.NO_PERMISSION -> Sky.danger
        BleWatchHud.Phase.SEARCHING, BleWatchHud.Phase.CONNECTING -> Sky.warn
        BleWatchHud.Phase.CONNECTED -> Sky.cyan
        BleWatchHud.Phase.FAILED -> Sky.danger
    }
    val title = when (state.phase) {
        BleWatchHud.Phase.OFF -> "WATCH OFF"
        BleWatchHud.Phase.NO_PERMISSION -> "NO BLUETOOTH PERMISSION"
        BleWatchHud.Phase.SEARCHING -> "WATCH SEARCHING"
        BleWatchHud.Phase.CONNECTING -> "WATCH CONNECTING"
        BleWatchHud.Phase.CONNECTED -> "WATCH CONNECTED"
        BleWatchHud.Phase.FAILED -> "WATCH LINK FAILED"
    }
    val detail = when (state.phase) {
        BleWatchHud.Phase.OFF ->
            state.detail.ifBlank { "Tap the watch icon to start the HUD link" }
        BleWatchHud.Phase.NO_PERMISSION ->
            state.detail.ifBlank { "Bluetooth permission missing. Tap to allow." }
        BleWatchHud.Phase.CONNECTED ->
            "Wi-Fi ${state.wifi} · BLE ${state.ble} · Cell ${state.cell}"
        BleWatchHud.Phase.FAILED ->
            state.detail.ifBlank { "Connection failed. Tap to retry." }
        else -> state.lastError?.let { "Last error: $it" }
            ?: state.detail.ifBlank { "Looking for IntelGo-Watch" }
    }
    val detailColor = when (state.phase) {
        BleWatchHud.Phase.NO_PERMISSION, BleWatchHud.Phase.FAILED -> Sky.danger
        BleWatchHud.Phase.CONNECTED -> Sky.textDim
        else -> Sky.textDim
    }

    Column(
        modifier = modifier
            .widthIn(max = 238.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Sky.surface.copy(alpha = 0.94f))
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(22.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(20.dp)) {
                    val w = size.width
                    val h = size.height
                    val strap = w * 0.16f
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(w * 0.32f, h * 0.03f),
                        size = Size(w * 0.36f, h * 0.22f),
                        cornerRadius = CornerRadius(strap * 0.4f),
                    )
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(w * 0.32f, h * 0.75f),
                        size = Size(w * 0.36f, h * 0.22f),
                        cornerRadius = CornerRadius(strap * 0.4f),
                    )
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(w * 0.14f, h * 0.25f),
                        size = Size(w * 0.72f, h * 0.50f),
                        cornerRadius = CornerRadius(w * 0.14f),
                        style = Stroke(width = w * 0.10f),
                    )
                    drawLine(
                        color = accent,
                        start = Offset(w * 0.50f, h * 0.50f),
                        end = Offset(w * 0.50f, h * 0.35f),
                        strokeWidth = w * 0.10f,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                title,
                color = accent,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            detail,
            color = detailColor,
            fontSize = 9.sp,
            lineHeight = 12.sp,
            maxLines = 3,
        )
    }
}
