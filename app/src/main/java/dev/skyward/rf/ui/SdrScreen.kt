package dev.skyward.rf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skyward.rf.Container
import dev.skyward.rf.sdr.EspSoup
import dev.skyward.rf.sdr.SdrCapture
import dev.skyward.rf.ui.theme.Sky
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The SDR tab: the full ESP-SDR / RTL-SDR controls on their own screen.
 *
 * Unlike the small map drop-down, this screen is reachable without a board attached, so it can
 * explain how to turn the SDR on and show the last status. With a board on USB it draws the same
 * spectrum, presets and record controls as [SdrPanel]. For an ESPsoup board it also shows the
 * BLE advertising findings decoded from the on-chip GFSK packet catcher.
 */
@Composable
fun SdrScreen(c: Container, modifier: Modifier = Modifier, onSaved: (SdrCapture) -> Unit = {}) {
    val settings by c.settingsStore.state.collectAsState()
    val status by c.sdr.state.collectAsState()
    val bins by c.sdr.spectrum.collectAsState()
    val finds by c.sdr.finds.collectAsState()

    Column(
        modifier
            .background(Sky.bg)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Sky.surface)
                .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
                .padding(12.dp),
        ) {
            Text("ESP-SDR", style = SkywardThemeLabel(), color = Sky.text, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            val label = when {
                status.attached && status.espSoup -> "ESPsoup board attached"
                status.attached && status.esp -> "ESP-SDR board attached"
                status.attached -> "SDR attached"
                else -> "No SDR attached"
            }
            Text(label, color = if (status.attached) Sky.sdr else Sky.textDim, fontSize = 11.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                status.detail,
                color = if (status.streaming) Sky.textDim else Sky.warn,
                fontSize = 9.sp,
            )
            if (status.attached) {
                Spacer(Modifier.height(2.dp))
                Text(
                    listOf(
                        status.name,
                        if (status.family.isNotBlank()) "chip ${status.family}" else "",
                        if (status.espSoup) "ESPsoup" else "",
                    ).filter { it.isNotBlank() }.joinToString(" · "),
                    color = Sky.textDim,
                    fontSize = 9.sp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (settings.sdrEnabled) Sky.sdr.copy(alpha = 0.24f)
                        else Sky.outline.copy(alpha = 0.25f),
                    )
                    .clickable {
                        c.settingsStore.update { it.copy(sdrEnabled = !it.sdrEnabled) }
                        if (!settings.sdrEnabled) c.sdr.start() else c.sdr.stop()
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    if (settings.sdrEnabled) "SDR ON · TAP TO STOP" else "SDR OFF · TAP TO START",
                    style = SkywardThemeLabel(),
                    color = if (settings.sdrEnabled) Sky.sdr else Sky.textDim,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        if (!settings.sdrEnabled) {
            SdrHint("SDR is off. Start it above, or from Setup → SDR, then plug an ESP-SDR, ESPsoup or RTL-SDR board into USB.")
        } else if (!status.attached) {
            SdrHint("Waiting for a board on USB. ESP-SDR and ESPsoup boards (Attaky Core over CH340, or native ESP32 USB) and RTL-SDR dongles attach here.")
        } else {
            SdrBody(c, status, bins, onSaved)
            if (status.espSoup) {
                Spacer(Modifier.height(10.dp))
                SoupFindsCard(c, status.soupScanAvailable, finds)
                Spacer(Modifier.height(8.dp))
                SdrHint(
                    if (status.soupScanAvailable) {
                        "ESPsoup finds scans BLE channels 37, 38 and 39 with the on-chip GFSK packet catcher. " +
                            "It decodes advertising names, iBeacon, Eddystone, BTHome v2, RuuviTag and tracker adverts. " +
                            "Switch to SPECTRUM on the panel above to watch the band again."
                    } else {
                        "ESPsoup firmware speaks the ESP-SDR protocol, so its spectrum, presets and recording work here. " +
                            "This firmware does not advertise GFSKPKT, so the BLE finds scan is not available."
                    },
                )
            } else if (status.esp) {
                Spacer(Modifier.height(8.dp))
                SdrHint("ESP-SDR board: 2.4 GHz spectrum, burst I/Q and REC/save are available. RTL-SDR presets are moved into the 2.4 GHz band automatically.")
            }
        }
        Spacer(Modifier.height(80.dp))
    }
}

@Composable
private fun SoupFindsCard(c: Container, scanAvailable: Boolean, finds: List<EspSoup.Find>) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Sky.surface)
            .border(1.dp, Sky.sdr.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("ESPsoup finds", style = SkywardThemeLabel(), color = Sky.text, fontSize = 11.sp)
            Spacer(Modifier.padding(horizontal = 3.dp))
            Text("${finds.size}", color = Sky.sdr, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            if (scanAvailable) {
                SoupModeButton("SCAN", active = true) { c.sdr.setEspSoupScan(true) }
                Spacer(Modifier.padding(horizontal = 2.dp))
                SoupModeButton("CLEAR", active = false) { c.sdr.clearEspSoupFinds() }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (finds.isEmpty()) {
            Text(
                if (scanAvailable) "No finds yet. Scanning BLE channels 37/38/39 for advertising packets."
                else "No finds. This board cannot run the ESPsoup packet catcher.",
                color = Sky.textDim,
                fontSize = 10.sp,
                lineHeight = 14.sp,
            )
            return@Column
        }
        val df = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
        finds.take(40).forEach { f ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (f.tracker) Sky.danger.copy(alpha = 0.12f) else Sky.bg.copy(alpha = 0.55f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (f.tracker) "\u26A0 ${f.title}" else f.title,
                        color = if (f.tracker) Sky.danger else Sky.text,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "%.0f dBFS".format(Locale.US, f.rssiDbfs),
                        color = Sky.sdr,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                if (f.detail.isNotBlank()) {
                    Text(f.detail, color = Sky.textDim, fontSize = 9.sp, lineHeight = 12.sp)
                }
                Spacer(Modifier.height(2.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(f.kind, color = Sky.sdr, fontSize = 8.sp)
                    Text(f.address, color = Sky.textDim, fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${f.channelMhz} MHz · x${f.packets} · ${df.format(Date(f.lastSeenMs))}",
                        color = Sky.textDim,
                        fontSize = 8.sp,
                    )
                }
            }
        }
        if (finds.size > 40) {
            Text("Showing newest 40 of ${finds.size}", color = Sky.textDim, fontSize = 8.sp)
        }
    }
}

@Composable
private fun SdrHint(text: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Sky.surface.copy(alpha = 0.9f))
            .border(1.dp, Sky.outline, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Text(text, color = Sky.textDim, fontSize = 11.sp, lineHeight = 15.sp)
    }
}
