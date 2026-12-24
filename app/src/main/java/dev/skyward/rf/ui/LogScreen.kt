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
import dev.skyward.rf.ui.theme.Sky
import dev.skyward.rf.wardrive.LoggedCategories
import dev.skyward.rf.wardrive.SessionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.skyward.rf.wardrive.CableInbox
import dev.skyward.rf.wardrive.CableStorage

@Composable
fun LogScreen(c: Container, modifier: Modifier = Modifier, onShowOnMap: () -> Unit) {
    val sessions by c.wardrive.sessions.collectAsState()
    val logged by c.logged.state.collectAsState()
    // Wi-Fi and Bluetooth are entities too: each one is a row in this table and a dot the map
    // can be asked about, so they are counted alongside the sky and the hardware.
    val signals by c.signalLog.entries.collectAsState()
    val context = LocalContext.current
    val df = remember { SimpleDateFormat("MMM d · HH:mm", Locale.US) }
    val scope = rememberCoroutineScope()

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
                        scope.launch(Dispatchers.IO) {
                            c.logged.clear()
                            c.wardrive.refreshSessions()
                        }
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
                    SmallAction("CLEAR", color = Sky.danger) {
                        scope.launch(Dispatchers.IO) { c.signalLog.clear() }
                    }
                }
            }
        }

        item { WigleCard(c) }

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
                    // A drive file can hold thousands of fixes: read it off the main thread.
                    scope.launch {
                        withContext(Dispatchers.IO) { c.wardrive.showSession(s.id) }
                        onShowOnMap()
                    }
                },
                onExportGeo = {
                    scope.launch {
                        val json = withContext(Dispatchers.IO) {
                            c.wardrive.loadSession(s.id)?.let { c.wardrive.exportGeoJson(it) }
                        }
                        if (json != null) {
                            shareExport(
                                context,
                                "signal_intelgo_${s.id}.geojson",
                                "application/geo+json",
                                json,
                            )
                        }
                    }
                },
                onExportCsv = {
                    scope.launch {
                        val csv = withContext(Dispatchers.IO) {
                            c.wardrive.loadSession(s.id)?.let { c.wardrive.exportCsv(it) }
                        }
                        if (csv != null) {
                            shareExport(context, "signal_intelgo_${s.id}.csv", "text/csv", csv)
                        }
                    }
                },
                onDelete = {
                    scope.launch(Dispatchers.IO) {
                        c.wardrive.deleteSession(s.id)
                        // The exported copy goes with it: the mirror is read back as a drop folder,
                        // so a drive deleted here must not come back off its own file on the next pass.
                        c.usbExport.forget(s.id)
                    }
                },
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

/**
 * The cable side of sharing, on the phone.
 *
 * A drive is a file, and a file is the one thing a cable carries without a link. The folder
 * below the buttons is written for the desk to pull; the one beside it is where a drive for
 * this handset is left - by the desk pushing one it holds, or by hand off the other phone. It
 * is read when the app starts and again here, so a phone that has been plugged in has the
 * other device's drives without anyone having to press anything first.
 */
@Composable
private fun UsbShareCard(c: Container) {
    val sessions by c.wardrive.sessions.collectAsState()
    val settings by c.settingsStore.state.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    // The files the last take could not use, kept so the card can offer to move them aside: the
    // same file fails on every pass, and being told again at every launch is not an answer.
    var notTaken by remember { mutableStateOf<List<CableInbox.NotTaken>>(emptyList()) }
    // What the last take actually found in each folder, so the folder lines stop being a promise
    // and start being a report: a folder holding files that read as "nothing waiting" is exactly
    // the answer this card keeps having to explain away.
    var looked by remember { mutableStateOf<List<CableInbox.Looked>>(emptyList()) }
    val context = LocalContext.current
    // The grant is given in Android's own settings, so the card re-reads it when the app comes
    // back instead of keeping the answer it took when it was first drawn.
    var allowed by remember { mutableStateOf(CableStorage.allowed(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = CableStorage.allowed(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val legacy = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> allowed = granted }
    SectionCard(
        title = "USB share",
        trailing = if (settings.usbShareEnabled) "${sessions.size} drives" else "off",
    ) {
        Text(
            "Drives travel by cable, not by the radio link: each one is written to the folder " +
                    "below as it closes, and a drive another device left - in those folders, or " +
                    "anywhere on this phone - is taken into this phone's list.",
            color = Sky.textDim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(8.dp))
        Text("out · " + c.usbExport.folder(), color = Sky.textDim, fontSize = 9.sp)
        // One line per folder the import reads, not only the tree this phone writes: the grant
        // switches which tree is in use, and a drive left in the other one sat in a folder the card
        // never named.
        if (looked.isEmpty()) {
            c.usbExport.inboxes().forEach {
                Text("in  · $it", color = Sky.textDim, fontSize = 9.sp)
            }
        } else {
            looked.forEach { folder ->
                Text(
                    "in  · ${folder.inbox.path} · " + when {
                        !folder.listed -> "could not be listed"
                        folder.files == 1 -> "1 file"
                        else -> "${folder.files} files"
                    },
                    color = Sky.textDim,
                    fontSize = 9.sp,
                )
            }
        }
        if (!allowed) {
            Spacer(Modifier.height(8.dp))
            // Said plainly, because this is the whole failure: the drives are written where the
            // other device cannot see them, so its cable folder reads empty however carefully
            // the copy is made.
            Text(
                "Android hides that folder from a cable and from every file manager until this " +
                    "app may read shared storage. Allow it, write the drives again, then copy them " +
                    "into the other device's incoming folder.",
                color = Sky.watchFlock,
                fontSize = 10.sp,
            )
            Spacer(Modifier.height(6.dp))
            SmallAction("ALLOW FILE ACCESS", Sky.cyan) {
                val permission = CableStorage.legacyPermission()
                if (permission != null) {
                    legacy.launch(permission)
                } else if (CableStorage.grant(context)) {
                    result = "Turn on All files access for Signal IntelGo, then come back."
                } else {
                    result = "Open Settings > Apps > Signal IntelGo and allow all files."
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // One switch in Setup covers both directions, so the buttons are only offered while it is
        // on. The card stays drawn either way: a card that vanished would leave no line saying
        // the feature exists and where to turn it on.
        if (settings.usbShareEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallAction("WRITE FILES NOW", Sky.cyan) {
                    notTaken = emptyList()
                    looked = emptyList()
                    val n = c.usbExport.export()
                    result = if (n == 0) "No drives recorded yet." else "$n drive file(s) ready to copy"
                }
                SmallAction("TAKE FROM CABLE", Sky.mesh) {
                    val taken = c.takeCable()
                    // Each folder is read for what it is. The mirror beside the inbox is this
                    // phone's own export, so counting it as "drives already here" made an empty
                    // incoming read as "no new drives" - the card claiming the other device's
                    // drives were all taken when none of them had arrived. Every tree is read
                    // now, so the folder the desk filled is looked at whatever the grant says.
                    val hint = if (allowed) "" else
                        " · All files access is off, so drives left in Documents/SignalIntelGo are not seen"
                    // Files the search read outside those folders, so "nothing waiting" is a
                    // report about the whole phone and not only about the paths above.
                    val sweptHint =
                        if (taken.swept > 0) " · swept ${taken.swept} file(s) elsewhere" else ""
                    // A file that was not taken is named for what stopped it, not just counted:
                    // an unreadable file, one that is not a drive, one from a newer build and a
                    // write the store refused need four different things from the operator.
                    notTaken = taken.notTaken
                    looked = taken.looked
                    result = when {
                        !taken.folder -> "This handset has no folder a cable can reach."
                        taken.taken > 0 && taken.failed > 0 ->
                            "${taken.taken} drive(s) taken · ${taken.failed} file(s) not taken · " +
                                whyNotTaken(taken.notTaken) + hint
                        taken.taken > 0 -> "${taken.taken} drive(s) taken from the cable$hint"
                        taken.failed > 0 ->
                            "${taken.failed} file(s) in the cable folder were not taken · left there · " +
                                whyNotTaken(taken.notTaken) + hint
                        taken.waiting > 0 ->
                            "The ${taken.waiting} file(s) in the cable folder are already on this phone$hint"
                        taken.mirrored > 0 ->
                            "Nothing waiting in the cable folder · the ${taken.mirrored} drive file(s) beside it " +
                                "are this phone's own$hint$sweptHint"
                        else -> "Nothing waiting in the cable folder$hint$sweptHint"
                    }
                }
            }
        } else {
            Text(
                "Off. Turn on Recorded drives over the USB cable in Setup, under Two devices, to " +
                    "write drives here and take the ones a host leaves.",
                color = Sky.textDim,
                fontSize = 10.sp,
            )
        }
        result?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Sky.cyan, fontSize = 10.sp)
        }
        // Only while there is something to move: a reason with no way to act on it is a nag, and
        // a file left in the folder is reported on every launch until it is out of the way.
        if (notTaken.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            SmallAction("MOVE ASIDE", Sky.watchFlock) {
                val moved = notTaken.count { c.cableInbox.aside(it.file) }
                result = when {
                    moved == notTaken.size ->
                        "$moved file(s) moved aside · renamed .aside, so they are not read again"
                    else ->
                        "$moved of ${notTaken.size} file(s) moved aside · the rest are still there"
                }
                notTaken = emptyList()
            }
        }
    }
}

/**
 * Why the files in the cable folder were not taken, in the words that say what to do about it.
 *
 * One file is named outright, because a name is what the operator has to go looking for; several
 * are counted by reason, because a list of names does not fit on the card and the reason is what
 * decides whether anything can be done about it.
 */
private fun whyNotTaken(notTaken: List<CableInbox.NotTaken>): String =
    if (notTaken.size == 1) {
        "${notTaken.first().file.name} · ${notTaken.first().reason.text}"
    } else {
        notTaken.groupBy { it.reason }
            .entries.sortedBy { it.key.ordinal }
            .joinToString(", ") { "${it.value.size} ${it.key.text}" }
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
