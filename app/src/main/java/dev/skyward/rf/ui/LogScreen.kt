package dev.skyward.rf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.skyward.rf.Container
import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.RfKind
import dev.skyward.rf.core.SignalScale
import dev.skyward.rf.core.Units
import dev.skyward.rf.peer.PeerAsk
import dev.skyward.rf.ui.theme.Sky
import dev.skyward.rf.wardrive.LoggedCategories
import dev.skyward.rf.wardrive.SessionSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogScreen(c: Container, modifier: Modifier = Modifier, onShowOnMap: () -> Unit) {
    val sessions by c.wardrive.sessions.collectAsState()
    val logged by c.logged.state.collectAsState()
    // Wi-Fi and Bluetooth are entities too: each one is a row in this table and a dot the map
    // can be asked about, so they are counted alongside the sky and the hardware.
    val signals by c.signalLog.entries.collectAsState()
    val context = LocalContext.current
    val df = remember { SimpleDateFormat("MMM d · HH:mm", Locale.US) }

    LazyColumn(
        modifier
            .fillMaxSize()
            .background(Sky.bg)
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        // Room for the folded tab button in the corner, which floats over the list.
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 64.dp),
    ) {
        item { Spacer(Modifier.height(6.dp)) }

        item {
            SectionCard(title = "Logged entities", trailing = "${logged.size + signals.size} total") {
                // Each total is followed by how it splits: aircraft by type, satellites by
                // constellation, networks by the security they advertise, Bluetooth by device
                // kind and by the maker its identifier names. The buckets are counted from the
                // same rows as the totals, so they never add up to more than the number above.
                val satellites = remember(logged) { LoggedCategories.satellites(logged.values) }
                val aircraft = remember(logged) { LoggedCategories.aircraft(logged.values) }
                val boards = remember(logged) { LoggedCategories.boards(logged.values) }
                val wifi = remember(signals) { LoggedCategories.wifi(signals) }
                val bleKinds = remember(signals) { LoggedCategories.bleKinds(signals) }
                val bleMakers = remember(signals) { LoggedCategories.bleMakers(signals) }

                KeyValueRow("Satellites", logged.values.count { it.layer == Layer.SATELLITE }.toString(), Sky.logged)
                CategoryLine(LoggedCategories.line(satellites))
                KeyValueRow("Aircraft", logged.values.count { it.layer == Layer.AIRCRAFT }.toString(), Sky.logged)
                CategoryLine(LoggedCategories.line(aircraft))
                KeyValueRow("Drones", logged.values.count { it.layer == Layer.DRONE }.toString(), Sky.logged)
                KeyValueRow("Mesh nodes", logged.values.count { it.layer == Layer.MESH }.toString(), Sky.logged)
                KeyValueRow("Cell towers", logged.values.count { it.layer == Layer.CELL }.toString(), Sky.logged)
                KeyValueRow("ESP32 nodes", logged.values.count { it.layer == Layer.ESP32 }.toString(), Sky.logged)
                CategoryLine(LoggedCategories.line(boards), prefix = "silicon")
                KeyValueRow("Wi-Fi networks", signals.count { it.kind == RfKind.WIFI }.toString(), Sky.logged)
                CategoryLine(LoggedCategories.line(wifi))
                KeyValueRow("Bluetooth devices", signals.count { it.kind == RfKind.BLE }.toString(), Sky.logged)
                CategoryLine(LoggedCategories.line(bleKinds), prefix = "kind")
                CategoryLine(LoggedCategories.line(bleMakers), prefix = "maker")
                KeyValueRow("Sub-GHz hits", signals.count { it.kind == RfKind.SUBGHZ }.toString(), Sky.subGhz)
                KeyValueRow("Watch hits", logged.values.count { it.layer == Layer.WATCH }.toString(), Sky.watchFlock)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallAction("EXPORT CSV") {
                        shareExport(
                            context,
                            "signal_intelgo_logged_${System.currentTimeMillis()}.csv",
                            "text/csv",
                            c.wardrive.exportLoggedCsv(),
                        )
                    }
                    SmallAction("CLEAR", color = Sky.danger) {
                        c.logged.clear()
                        c.wardrive.refreshSessions()
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Anything captured while recording is drawn in violet on the map. Every " +
                        "Wi-Fi network and Bluetooth device is a dot there as well: tap one for " +
                        "its address, signal and where it was heard.",
                    color = Sky.textDim,
                    fontSize = 10.sp,
                )
            }
        }

        item {
            val placed by c.signalLog.count.collectAsState()
            SectionCard(title = "Logged signals", trailing = "$placed placed") {
                Text(
                    "Every Wi-Fi network and BLE device heard with a GPS fix, with the bin colour it earned. Peer and board observations are stored at the fix of the device that heard them.",
                    color = Sky.textDim,
                    fontSize = 11.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallAction("GEOJSON") {
                        shareExport(
                            context,
                            "signal_intelgo_signals_${System.currentTimeMillis()}.geojson",
                            "application/geo+json",
                            c.signalLog.exportGeoJson(),
                        )
                    }
                    SmallAction("CSV") {
                        shareExport(
                            context,
                            "signal_intelgo_signals_${System.currentTimeMillis()}.csv",
                            "text/csv",
                            c.signalLog.exportCsv(),
                        )
                    }
                    SmallAction("CLEAR", color = Sky.danger) { c.signalLog.clear() }
                }
            }
        }

        item { WigleCard(c) }

        item { PeerLogsCard(c, df) }

        item { UsbShareCard(c) }

        item {
            Text(
                "DRIVES",
                style = SkywardThemeLabel(),
                color = Sky.textDim,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
        }

        if (sessions.isEmpty()) {
            item {
                Text(
                    "No drives yet. Start one from the drive tab — the phone logs Wi-Fi and BLE while it moves.",
                    color = Sky.textDim,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }

        items(sessions, key = { it.id }) { s: SessionSummary ->
            SessionRow(
                s = s,
                df = df,
                distanceUnit = c.settings.distanceUnit,
                onShow = {
                    c.wardrive.showSession(s.id)
                    onShowOnMap()
                },
                onExportGeo = {
                    val full = c.wardrive.loadSession(s.id)
                    if (full != null) {
                        shareExport(
                            context,
                            "signal_intelgo_${s.id}.geojson",
                            "application/geo+json",
                            c.wardrive.exportGeoJson(full),
                        )
                    }
                },
                onExportCsv = {
                    val full = c.wardrive.loadSession(s.id)
                    if (full != null) {
                        shareExport(context, "signal_intelgo_${s.id}.csv", "text/csv", c.wardrive.exportCsv(full))
                    }
                },
                onDelete = { c.wardrive.deleteSession(s.id) },
            )
        }

        item { Spacer(Modifier.height(18.dp)) }
    }
}

@Composable
private fun SessionRow(
    s: SessionSummary,
    df: SimpleDateFormat,
    onShow: () -> Unit,
    onExportGeo: () -> Unit,
    onExportCsv: () -> Unit,
    onDelete: () -> Unit,
    /** "km" or "mi": the drive's length as the user reads distances. */
    distanceUnit: String,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Sky.surface)
            .border(1.dp, Sky.outline, RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.name, color = Sky.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "${df.format(Date(s.startedAt))} · ${(s.endedAt - s.startedAt) / 60000} min" +
                        if (s.from.isNotBlank()) " · from ${s.from}" else "",
                    color = if (s.from.isNotBlank()) Sky.mesh else Sky.textDim,
                    fontSize = 10.sp,
                )
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Sky.surfaceHigh)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    "PEAK ${s.bestScore}",
                    style = SkywardThemeLabel(),
                    color = Color(SignalScale.colorOfScore(s.bestScore)),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StatCell("Distance", Units.distance(s.km, distanceUnit, 2), Modifier.weight(1f))
            StatCell("Fixes", s.points.toString(), Modifier.weight(1f))
            StatCell("Wi-Fi", s.wifiAps.toString(), Modifier.weight(1f))
            StatCell("BLE", s.bleDevices.toString(), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallAction("MAP", color = Sky.cyan, onClick = onShow)
            SmallAction("GEOJSON", onClick = onExportGeo)
            SmallAction("CSV", onClick = onExportCsv)
            Spacer(Modifier.weight(1f))
            SmallAction("DEL", color = Sky.danger, onClick = onDelete)
        }
    }
}

@Composable
/**
 * The drives the other phone has recorded.
 *
 * The link carries live sweeps all the time; a recorded drive is a file, so it is fetched on
 * request instead of pushed. Fetching copies it into this phone's list, marked with the name of
 * the phone it came from.
 */
private fun PeerLogsCard(c: Container, df: SimpleDateFormat) {
    val peer by c.peer.state.collectAsState()
    val offered by c.peerLogs.collectAsState()
    val sessions by c.wardrive.sessions.collectAsState()

    // This card is where the peer's drives are shown, so it is where they are asked for. It used
    // to wait to be told: a link up, nothing on the card, and the other phone's list only crossing
    // if someone found REFRESH LIST. Asked again on the ask clock until the other phone answers -
    // an empty answer counts, which is what ends the loop - so neither end sits on an empty list
    // wondering whether its request ever crossed. The effect is tied to the link, so it stops when
    // the card is left or the link drops.
    LaunchedEffect(peer.connected) {
        while (true) {
            val now = c.peer.state.value
            if (!PeerAsk.wanted(now.connected, now.peerDrivesKnown)) break
            c.peer.requestLogList()
            delay(PeerAsk.ASK_MS)
        }
    }

    // Drawn in every state. It used to be hidden unless a link held, and a phone with the link off
    // - which is how a phone sits most of the time - had no drive sharing on it at all: no button
    // to press, and nothing saying the buttons existed anywhere. The link is the one thing this
    // card needs, so it says which part is missing instead of disappearing.
    SectionCard(
        title = "Peer drives",
        trailing = when {
            peer.connected -> peer.peerName.ifBlank { "linked" }
            peer.running -> "no link"
            else -> "link off"
        },
    ) {
        Text(
            "Recorded on the other phone. FETCH copies a drive here, where it joins the list " +
                "below and can be shown on the map or exported.",
            color = Sky.textDim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallAction("REFRESH LIST", Sky.cyan) { c.peer.requestLogList() }
            SmallAction("OFFER MINE", Sky.mesh) { c.peer.sendLogList() }
        }
        if (!peer.connected) {
            Spacer(Modifier.height(8.dp))
            Text(
                (if (peer.running) "No other device linked yet. " else "The link is off. ") +
                    "Turn it on in Setup, under Two devices. This handset has ${sessions.size} " +
                    "drive${if (sessions.size == 1) "" else "s"} to offer.",
                color = Sky.textDim,
                fontSize = 10.sp,
            )
        }
        // What the link is doing, next to the button that asked: fetching, received, or the
        // other phone never sending it. It used to be written on Setup, a tab away from FETCH.
        if (peer.connected && peer.detail.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(peer.detail, color = Sky.cyan, fontSize = 9.sp)
        }
        if (peer.connected && offered.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                // An empty answer and no answer are different things: one means the other phone
                // has nothing to fetch, the other that it has not said. This card showed the
                // same line for both, so a peer with no drives read as a broken button.
                when {
                    peer.peerDrivesKnown -> "The other phone is offering no drives."
                    peer.peerListAsked ->
                        "Asked the other phone for its list - waiting for an answer."
                    else -> "Nothing offered yet - press REFRESH LIST."
                },
                color = Sky.textDim,
                fontSize = 10.sp,
            )
        }
        offered.forEach { info ->
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(info.name, color = Sky.text, fontSize = 12.sp)
                    Text(
                        "${df.format(Date(info.at))} · ${info.points} fixes · " +
                            Units.distance(info.km, c.settings.distanceUnit, 2),
                        color = Sky.textDim,
                        fontSize = 9.sp,
                    )
                }
                SmallAction("FETCH", Sky.cyan) { c.peer.requestLog(info.id) }
            }
        }
    }
}

/**
 * The cable side of sharing, on the phone.
 *
 * The radio link shares a drive while both apps are open; a cable shares everything that is stored
 * and keeps working with the link off. The files are written as each drive closes, so this card is
 * mostly the answer to "where did they go, and did it work".
 */
@Composable
private fun UsbShareCard(c: Container) {
    val sessions by c.wardrive.sessions.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    SectionCard(title = "USB share", trailing = "${sessions.size} drives") {
        Text(
            "Plug the phone into the desk and every drive recorded here copies across without " +
                "Bluetooth. Each session is written to the folder below as it closes, so the desk " +
                "has nothing to wait for on this end.",
            color = Sky.textDim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(8.dp))
        Text(c.usbExport.folder(), color = Sky.textDim, fontSize = 9.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallAction("WRITE FILES NOW", Sky.cyan) {
                val n = c.usbExport.export()
                result = if (n == 0) "No drives recorded yet." else "$n drive file(s) ready to copy"
            }
        }
        result?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Sky.cyan, fontSize = 10.sp)
        }
    }
}

@Composable
fun SmallAction(label: String, color: Color = Sky.textDim, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Sky.surfaceHigh)
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(label, style = SkywardThemeLabel(), color = color, fontSize = 10.sp)
    }
}

/**
 * A category's split, printed under its total: `starlink 412 · navigation 24 · other 60`.
 *
 * One wrapped line rather than a row per bucket: this is a readout, and a row per bucket would
 * push the totals off the screen on a busy street. Muted and indented so it reads as detail.
 */
@Composable
private fun CategoryLine(text: String, prefix: String = "") {
    if (text.isBlank()) return
    Text(
        if (prefix.isBlank()) text else "$prefix: $text",
        color = Sky.textDim,
        fontFamily = FontFamily.Monospace,
        // Read at arm's length on a windscreen mount: the split is the part of the table that
        // says what was actually caught, so it is not the smallest type on the screen.
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 12.dp, bottom = 3.dp),
    )
}

@Composable
fun LogHeaderHint() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(4.dp))
        Text("Sessions are stored on device", color = Sky.textDim, fontSize = 10.sp)
    }
}
