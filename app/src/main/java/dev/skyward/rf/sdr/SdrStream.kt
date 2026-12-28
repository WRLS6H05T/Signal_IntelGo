package dev.skyward.rf.sdr

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.skyward.rf.core.CrashLog
import dev.skyward.rf.core.LatLon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The SDR on the phone's USB port: an RTL-SDR dongle, or an ESP32/Attaky board running ESP-SDR.
 *
 * An RTL2832U (0bda:2832, or 0bda:2838 with an R820T/R828D tuner in front of it) is a raw I/Q
 * receiver with no console. Its tuner driver is still not implemented, so the panel says it is
 * waiting for I/Q instead of drawing a trace it cannot justify.
 *
 * An ESP-SDR board (Attaky Core: ESP32-S3 behind a CH340X bridge, or any ESP32 on its native USB
 * port) speaks a line-based protocol at 2 Mbaud. On native USB an ESP32-S3 streams on-chip
 * spectra as SPC1 frames; over the Attaky UART bridge it sends CAP16 burst I/Q, which is turned
 * into a trace on the phone with [Spectrum.analyseCentred]. Both paths feed the same panel,
 * recorder and saved pins as the dongle.
 */
class SdrStream(private val context: Context, private val library: SdrLibrary) {

    companion object {
        private const val ACTION_PERMISSION = "dev.skyward.rf.SDR_PERMISSION"

        /** Realtek. 0x2832 is the bare receiver; 0x2838 is the R820T/R828D bundle. */
        private const val VID_REALTEK = 0x0BDA
        private val PIDS = setOf(0x2832, 0x2838)

        /** Espressif native USB: USB Serial/JTAG and the S2 ROM CDC. */
        private const val VID_ESPRESSIF = 0x303A
        private val NATIVE_PIDS = setOf(0x1001, 0x0002)

        /** USB-UART bridges used by ESP32 boards and the Attaky Core. */
        private const val VID_WCH = 0x1A86
        private const val VID_SILABS = 0x10C4
        private const val VID_FTDI = 0x0403
        private val BRIDGE_PIDS = setOf(
            0x7523, 0x55D3, 0x55D4, // CH340 / CH343
            0xEA60, 0xEA70,         // CP210x
            0x6001,                 // FT232
        )

        /** Set while the SDR switch is on, so [UsbBoards] can yield a candidate to an ESP-SDR probe. */
        @Volatile
        private var enabled = false
        private val claimedIds = ConcurrentHashMap.newKeySet<Int>()
        private val ruledOutIds = ConcurrentHashMap.newKeySet<Int>()

        /** True when these descriptors are an RTL-SDR rather than a board with a serial console. */
        fun isDongle(vendorId: Int, productId: Int): Boolean =
            vendorId == VID_REALTEK && productId in PIDS

        private fun hasCdc(device: UsbDevice): Boolean {
            for (i in 0 until device.interfaceCount) {
                val iface = runCatching { device.getInterface(i) }.getOrNull() ?: continue
                val cls = iface.interfaceClass
                if (cls == UsbConstants.USB_CLASS_COMM || cls == UsbConstants.USB_CLASS_CDC_DATA) return true
            }
            return false
        }

        /** A serial device that might be running ESP-SDR: native USB or a USB-UART bridge. */
        fun isEspCandidate(device: UsbDevice): Boolean {
            if (isDongle(device.vendorId, device.productId)) return false
            val vendor = device.vendorId
            val product = device.productId
            if (vendor == VID_ESPRESSIF && product in NATIVE_PIDS) return true
            if ((vendor == VID_WCH || vendor == VID_SILABS || vendor == VID_FTDI) && product in BRIDGE_PIDS) return true
            return hasCdc(device)
        }

        /**
         * True when the board watcher must leave this cable alone: an RTL-SDR always, and any
         * possible ESP-SDR while the SDR switch is on and the probe has not ruled it out.
         */
        fun wants(device: UsbDevice): Boolean {
            if (isDongle(device.vendorId, device.productId)) return true
            return enabled && isEspCandidate(device) && device.deviceId !in ruledOutIds
        }

        fun isClaimed(deviceId: Int): Boolean = deviceId in claimedIds

        private const val READ_TIMEOUT_MS = 200
        /** Four frames a second: fast enough to watch a carrier, slow enough to read it. */
        private const val FRAME_MS = 250L
        /** Samples kept for one transform; 2048 frames of 8-bit I/Q is 4 kB. */
        private const val WINDOW = 64 * 1024
        private const val PACKET = 16 * 1024
        private const val MAX_WATERFALL = 40
        /** Two seconds of silence is a dongle that is not delivering, not a quiet band. */
        private const val SILENCE_MS = 2_000L
        /** Longer silence on ESP-SDR means the firmware or cable stopped answering. */
        private const val ESP_SILENCE_MS = 6_000L
    }

    /** What the panel draws: attached, streaming, and what the last frame peaked at. */
    data class Status(
        val attached: Boolean = false,
        val name: String = "",
        val detail: String = "not attached",
        val streaming: Boolean = false,
        val recording: Boolean = false,
        val frames: Long = 0L,
        val centerMhz: Double = 433.92,
        val sampleRate: Int = 2_400_000,
        val peakDb: Float = Spectrum.FLOOR,
        val since: Long = 0L,
        /** True when an ESP32/Attaky board running ESP-SDR is on the cable. */
        val esp: Boolean = false,
        /** ESP-SDR chip code: S3, C5, C6, ESP32... */
        val family: String = "",
        /** True when the CAPS reply names the ESPsoup firmware fork. */
        val espSoup: Boolean = false,
        /** CAPS tokens the board advertised, kept for the SDR tab readout. */
        val caps: List<String> = emptyList(),
        /** True when this ESPsoup board can run the GFSK packet catcher and decode finds. */
        val soupScanAvailable: Boolean = false,
        /** True while the ESPsoup finds scan runs instead of the spectrum stream. */
        val soupScanning: Boolean = false,
    )

    private val _state = MutableStateFlow(Status())
    val state: StateFlow<Status> = _state

    private val _spectrum = MutableStateFlow(FloatArray(Spectrum.BINS) { Spectrum.FLOOR })
    val spectrum: StateFlow<FloatArray> = _spectrum

    /** Decoded ESPsoup finds, newest first. Empty on a board without the packet catcher. */
    private val _finds = MutableStateFlow<List<EspSoup.Find>>(emptyList())
    val finds: StateFlow<List<EspSoup.Find>> = _finds

    private val findLock = Any()
    private val findMap = LinkedHashMap<String, EspSoup.Find>()

    /** On by default for an ESPsoup board: the SDR tab can still switch back to the spectrum. */
    @Volatile
    private var soupScan = true

    /** Where the pin goes: the phone's own fix, read at the moment recording starts. */
    @Volatile
    var fixProvider: (() -> LatLon?)? = null

    @Volatile
    private var requestedMhz: Double = 433.92

    @Volatile
    private var currentDeviceId: Int = -1

    private val manager: UsbManager? by lazy {
        context.getSystemService(Context.USB_SERVICE) as? UsbManager
    }

    private val registered = AtomicBoolean(false)
    private val active = AtomicBoolean(false)

    @Volatile
    private var worker: Thread? = null

    // Recording accumulators. Only touched from the stream thread and the UI calls below, both
    // under [recLock], because a frame can arrive while the stop button is being pressed.
    private val recLock = Any()
    @Volatile
    private var recording = false
    private var recFrames = 0
    private var recPeak = Spectrum.FLOOR
    private var recSum = FloatArray(0)
    private var recRows = ArrayList<List<Float>>()
    private var recStarted = 0L
    private var recLat = 0.0
    private var recLon = 0.0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val d = intent.sdrDevice() ?: return
                    if (isDongle(d.vendorId, d.productId)) {
                        attachRtl(d)
                    } else if (enabled && isEspCandidate(d)) {
                        attachEsp(d)
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val d = intent.sdrDevice() ?: return
                    if (d.deviceId == currentDeviceId || isDongle(d.vendorId, d.productId)) detach(d.deviceId)
                    ruledOutIds.remove(d.deviceId)
                }

                ACTION_PERMISSION -> {
                    val d = intent.sdrDevice() ?: return
                    if (!isDongle(d.vendorId, d.productId) && !isEspCandidate(d)) return
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        if (isDongle(d.vendorId, d.productId)) attachRtl(d) else attachEsp(d)
                    } else {
                        _state.value = _state.value.copy(attached = false, detail = "permission denied")
                    }
                }
            }
        }
    }

    fun isRunning(): Boolean = registered.get()

    fun status(): Status = _state.value

    fun start() {
        if (!registered.compareAndSet(false, true)) return
        enabled = true
        val mgr = manager ?: run {
            registered.set(false)
            enabled = false
            _state.value = _state.value.copy(detail = "no USB host on this phone")
            return
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_PERMISSION)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure {
            CrashLog.recordQuiet(context, "sdr-receiver", it)
            registered.set(false)
            enabled = false
            return
        }
        // A dongle or ESP-SDR board that was already plugged in when the switch was thrown.
        runCatching {
            mgr.deviceList.values.forEach { d ->
                if (isDongle(d.vendorId, d.productId)) attachRtl(d)
                else if (isEspCandidate(d)) attachEsp(d)
            }
        }
    }

    fun stop() {
        if (!registered.getAndSet(false)) return
        enabled = false
        runCatching { context.unregisterReceiver(receiver) }
        detach(currentDeviceId)
        claimedIds.clear()
        ruledOutIds.clear()
        _state.value = Status(detail = "off")
        _spectrum.value = FloatArray(Spectrum.BINS) { Spectrum.FLOOR }
        synchronized(findLock) {
            findMap.clear()
            _finds.value = emptyList()
        }
    }

    /** Turns the ESPsoup GFSK finds scan on or off (spectrum stays available). */
    fun setEspSoupScan(on: Boolean) {
        soupScan = on
        _state.value = _state.value.copy(soupScanning = on && _state.value.soupScanAvailable && active.get())
    }

    /** Empties the findings list. */
    fun clearEspSoupFinds() {
        synchronized(findLock) {
            findMap.clear()
            _finds.value = emptyList()
        }
    }

    /** Tuned centre, in MHz. Applied the next time the dongle is opened, or live for ESP-SDR. */
    fun setCentre(mhz: Double) {
        val clamped = mhz.coerceIn(24.0, 6000.0)
        requestedMhz = clamped
        _state.value = _state.value.copy(centerMhz = clamped)
    }

    /**
     * Starts a recording. Refused without a fix: a capture that cannot be pinned is a file with
     * no place attached to it, which is the one thing the map cannot show.
     */
    fun beginRecording(): Boolean {
        val fix = fixProvider?.invoke()
        if (fix == null) {
            _state.value = _state.value.copy(detail = "no GPS fix for the pin")
            return false
        }
        synchronized(recLock) {
            recFrames = 0
            recPeak = Spectrum.FLOOR
            recSum = FloatArray(0)
            recRows = ArrayList()
            recStarted = System.currentTimeMillis()
            recLat = fix.lat
            recLon = fix.lon
            recording = true
        }
        _state.value = _state.value.copy(recording = true, since = recStarted, detail = "recording")
        return true
    }

    /** Stops the recording, saves what was on screen and returns it so it can be pinned. */
    fun endRecording(): SdrCapture? {
        val wasRecording: Boolean
        val frames: Int
        val peak: Float
        val sum: FloatArray
        val rows: List<List<Float>>
        val started: Long
        val lat: Double
        val lon: Double
        synchronized(recLock) {
            wasRecording = recording
            if (!wasRecording) return null
            recording = false
            frames = recFrames
            peak = recPeak
            sum = recSum
            rows = recRows.toList()
            started = recStarted
            lat = recLat
            lon = recLon
        }
        val now = System.currentTimeMillis()
        val state = _state.value
        val avg = if (sum.isEmpty()) {
            FloatArray(Spectrum.BINS) { Spectrum.FLOOR }
        } else {
            FloatArray(sum.size) { if (frames > 0) sum[it] / frames else Spectrum.FLOOR }
        }
        val capture = SdrCapture(
            id = "sdr-$now",
            name = if (state.esp) {
                String.format(Locale.US, "ESP-SDR %.0f MHz", state.centerMhz)
            } else {
                String.format(Locale.US, "SDR %.3f MHz", state.centerMhz)
            },
            at = started,
            endedAt = now,
            centerMhz = state.centerMhz,
            spanMhz = state.sampleRate / 1_000_000.0,
            sampleRate = state.sampleRate,
            frames = frames,
            peakDb = peak,
            lat = lat,
            lon = lon,
            spectrum = avg.toList(),
            waterfall = rows,
        )
        library.add(capture)
        _state.value = state.copy(recording = false, detail = "saved")
        return capture
    }

    // ---------------- attach / detach ----------------

    private fun attachRtl(device: UsbDevice) {
        val mgr = manager ?: return
        if (currentDeviceId != -1 && currentDeviceId != device.deviceId) return
        currentDeviceId = device.deviceId
        val label = runCatching { device.productName }.getOrNull().orEmpty().ifBlank { "RTL-SDR" }
        _state.value = _state.value.copy(attached = true, name = label, detail = "attached", esp = false)
        if (!mgr.hasPermission(device)) {
            requestPermission(device, mgr)
            return
        }
        begin(device)
    }

    private fun attachEsp(device: UsbDevice) {
        val mgr = manager ?: return
        if (active.get() && currentDeviceId != -1 && currentDeviceId != device.deviceId) return
        if (!mgr.hasPermission(device)) {
            requestPermission(device, mgr)
            return
        }
        begin(device)
    }

    private fun requestPermission(device: UsbDevice, mgr: UsbManager) {
        runCatching {
            val intent = Intent(ACTION_PERMISSION).setPackage(context.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            mgr.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, flags))
        }.onFailure { CrashLog.recordQuiet(context, "sdr-permission", it) }
    }

    private fun begin(device: UsbDevice) {
        if (!active.compareAndSet(false, true)) return
        currentDeviceId = device.deviceId
        val rtl = isDongle(device.vendorId, device.productId)
        worker = Thread({ if (rtl) openRtl(device) else openEsp(device) }, "sdr-stream").apply { isDaemon = true }
        worker?.start()
    }

    private fun detach(deviceId: Int = currentDeviceId) {
        if (deviceId != -1 && currentDeviceId != -1 && deviceId != currentDeviceId) return
        active.set(false)
        worker = null
        if (currentDeviceId != -1) {
            claimedIds.remove(currentDeviceId)
        }
        currentDeviceId = -1
        if (recording) {
            // The cable came out mid-recording: what was on screen is still worth keeping.
            runCatching { endRecording() }
        }
        _state.value = _state.value.copy(
            attached = false,
            streaming = false,
            detail = "detached",
            peakDb = Spectrum.FLOOR,
        )
        _spectrum.value = FloatArray(Spectrum.BINS) { Spectrum.FLOOR }
    }

    // ---------------- RTL-SDR streaming ----------------

    private fun openRtl(device: UsbDevice) {
        val mgr = manager ?: return
        val conn = runCatching { mgr.openDevice(device) }.getOrNull()
        if (conn == null) {
            _state.value = _state.value.copy(streaming = false, detail = "could not open the dongle")
            active.set(false)
            return
        }
        var iface: UsbInterface? = null
        try {
            val port = findPort(device) ?: run {
                _state.value = _state.value.copy(streaming = false, detail = "no bulk endpoint")
                return
            }
            iface = port.first
            if (!conn.claimInterface(iface, true)) {
                _state.value = _state.value.copy(streaming = false, detail = "interface busy")
                return
            }
            _state.value = _state.value.copy(
                streaming = true,
                detail = "waiting for I/Q",
                centerMhz = _state.value.centerMhz,
                esp = false,
            )
            val buf = ByteArray(PACKET)
            val window = ByteArray(WINDOW)
            var filled = 0
            var frames = 0L
            var lastFrame = 0L
            var lastData = SystemClock.elapsedRealtime()
            while (active.get()) {
                val n = runCatching {
                    conn.bulkTransfer(port.second, buf, buf.size, READ_TIMEOUT_MS)
                }.getOrDefault(-1)
                val now = SystemClock.elapsedRealtime()
                if (n > 0) {
                    lastData = now
                    if (filled + n > window.size) {
                        val keep = window.size - n
                        if (keep > 0) System.arraycopy(window, filled - keep, window, 0, keep)
                        filled = keep.coerceAtLeast(0)
                    }
                    if (filled + n <= window.size) {
                        System.arraycopy(buf, 0, window, filled, n)
                        filled += n
                    }
                    if (now - lastFrame >= FRAME_MS && filled > 512) {
                        lastFrame = now
                        publishFrame(Spectrum.analyse(window.copyOf(filled)), ++frames, detail = "streaming")
                    }
                } else if (now - lastData > SILENCE_MS && _state.value.streaming) {
                    // Opened, claimed and reading, but nothing is coming out: the tuner has not
                    // been programmed, which is a different fault from a quiet band.
                    _state.value = _state.value.copy(streaming = false, detail = "no I/Q from the tuner")
                }
            }
        } catch (t: Throwable) {
            CrashLog.recordQuiet(context, "sdr-stream", t)
        } finally {
            iface?.let { i -> runCatching { conn.releaseInterface(i) } }
            runCatching { conn.close() }
            if (active.get()) _state.value = _state.value.copy(streaming = false, detail = "closed")
            active.set(false)
        }
    }

    // ---------------- ESP-SDR ----------------

    private fun openEsp(device: UsbDevice) {
        val mgr = manager ?: return
        val portInfo = findSerialPort(device)
        if (portInfo == null) {
            ruledOutIds.add(device.deviceId)
            active.set(false)
            return
        }
        val (iface, inEp, outEp) = portInfo
        val controlId = controlInterfaceId(device, iface)
        val bridge = bridgeKind(device)

        var conn: UsbDeviceConnection? = null
        var claimed = false
        try {
            // UsbBoards may still be closing its poll on the same cable after the switch went on.
            for (attempt in 0 until 60) {
                if (!active.get()) return
                val opened = runCatching { mgr.openDevice(device) }.getOrNull()
                if (opened != null && runCatching { opened.claimInterface(iface, true) }.getOrDefault(false)) {
                    conn = opened
                    claimed = true
                    break
                }
                runCatching { opened?.close() }
                Thread.sleep(250)
            }
            if (conn == null || !claimed) {
                ruledOutIds.add(device.deviceId)
                _state.value = _state.value.copy(attached = false, streaming = false, detail = "cable busy")
                active.set(false)
                return
            }
            val connection = conn

            var session: EspPort? = null
            var identity: EspSdr.Identity? = null
            val attempts = if (bridge == "ch34x") listOf(false, true) else listOf(false)
            for (altBaud in attempts) {
                if (!active.get()) return
                configureEsp(connection, bridge, controlId, altBaud)
                val candidate = EspPort(connection, inEp, outEp)
                candidate.discardInput()
                if (candidate.synchronize(1500) && candidate.writeLine("INFO")) {
                    val reply = candidate.readLine(2500)
                    val id = reply?.let { EspSdr.parseInfo(it) }
                    if (id != null) {
                        session = candidate
                        identity = id
                        break
                    }
                }
                candidate.discardInput()
            }

            val port = session
            val chip = identity
            if (port == null || chip == null) {
                ruledOutIds.add(device.deviceId)
                active.set(false)
                return
            }

            claimedIds.add(device.deviceId)
            ruledOutIds.remove(device.deviceId)
            val caps = runCatching {
                port.writeLine("CAPS")
                port.readLine(2000)
            }.getOrNull()?.let { EspSdr.parseCaps(it) }.orEmpty()
            val espSoup = EspSdr.isEspSoupCaps(caps)
            val boardLabel = if (espSoup) "ESPsoup" else "ESP-SDR"
            val soupGfsk = espSoup && "GFSKPKT" in caps
            _state.value = Status(
                attached = true,
                name = "${chip.deviceName} $boardLabel",
                detail = "$boardLabel · ${chip.mode}",
                centerMhz = _state.value.centerMhz,
                esp = true,
                family = chip.code,
                espSoup = espSoup,
                caps = caps.sorted(),
                soupScanAvailable = soupGfsk,
            )

            val defaultTransport = if (device.vendorId == VID_ESPRESSIF) "USB" else "UART"
            val transport = if ("UARTBAUD" in caps) {
                port.writeLine("TRANSPORT?")
                port.readLine(2000)?.let { EspSdr.parseTransport(it) } ?: defaultTransport
            } else {
                defaultTransport
            }

            var extended = false
            var range: IntRange? = null
            if ("TUNEEXT" in caps) {
                port.writeLine("RANGE?")
                val line = port.readLine(2000)
                val parsed = line?.let { EspSdr.parseRange(it) }
                if (parsed != null) {
                    extended = true
                    range = parsed
                }
            }

            var limits = EspSdr.Limits(EspSdr.fallbackRates(chip.code), listOf(8, 10))
            if ("RXLIMITS" in caps) {
                port.writeLine("LIMITS?")
                val line = port.readLine(2000) ?: ""
                EspSdr.parseLimits(line, chip.code)?.let { limits = it }
            }

            var specProfile: EspSdr.SpecProfile? = null
            if ("SPEC" in caps) {
                var specInfo: EspSdr.SpecInfo? = null
                if ("SPECCAPS" in caps) {
                    port.writeLine("SPECINFO?")
                    val line = port.readLine(3000)
                    specInfo = line?.let { EspSdr.parseSpecInfo(it) }
                } else if (chip.code == "S3") {
                    // Older ESP32-S3 firmware advertised SPECN without SPECCAPS.
                    specInfo = EspSdr.legacyS3SpecInfo("SPECN" in caps)
                }
                specProfile = specInfo?.let { EspSdr.pickProfile(it, transport) }
            }

            val burstRate = EspSdr.chooseBurstRate(limits)
            val burstCode = burstRate?.let { EspSdr.rateCode(it) }
            if (specProfile == null && (burstRate == null || burstCode == null)) {
                _state.value = _state.value.copy(
                    streaming = false,
                    detail = "ESP-SDR has no supported capture rate",
                )
                return
            }
            val baseRate = specProfile?.rateHz ?: burstRate ?: 16_000_000
            _state.value = _state.value.copy(
                sampleRate = baseRate,
                detail = "$boardLabel · ${chip.deviceName}",
                espSoup = espSoup,
                caps = caps.sorted(),
                soupScanAvailable = soupGfsk,
            )

            val hasSpecN = "SPECN" in caps
            val hasFreqK = espSoup && "FREQK" in caps
            var tunedFreq = -1
            while (active.get()) {
                // ESPsoup finds: the on-chip GFSK packet catcher scans the three BLE channels
                // and decodes the packets into the findings list. The spectrum returns as soon
                // as the operator switches the scan off.
                if (soupGfsk && soupScan) {
                    val ok = streamSoupScan(port, hasFreqK)
                    tunedFreq = -1
                    if (!ok) break
                    continue
                }
                val want = EspSdr.nearestFrequency(chip.code, requestedMhz, extended, range)
                if (want != tunedFreq) {
                    // ESPsoup adds 1 kHz steps (FREQK). Upstream ESP-SDR stays on 1 MHz FREQ.
                    if (espSoup && "FREQK" in caps) port.writeLine("FREQK ${want * 1000}")
                    else port.writeLine("FREQ $want")
                    val reply = port.readLine(2500)
                    if (reply == null || reply.startsWith("ERR")) {
                        _state.value = _state.value.copy(
                            streaming = false,
                            detail = "tune failed${if (reply != null) ": $reply" else ""}",
                        )
                        break
                    }
                    tunedFreq = want
                    _state.value = _state.value.copy(centerMhz = want.toDouble())
                }
                val changed: Boolean
                if (specProfile != null) {
                    changed = streamSpec(port, specProfile, chip, tunedFreq, hasSpecN, extended, range)
                } else {
                    changed = streamBurst(port, burstRate!!, burstCode!!, chip, tunedFreq, extended, range)
                }
                if (!changed) break
            }
        } catch (t: Throwable) {
            CrashLog.recordQuiet(context, "sdr-esp", t)
            if (active.get()) {
                _state.value = _state.value.copy(streaming = false, detail = "ESP-SDR error: ${t.message ?: "stream failed"}")
            }
        } finally {
            if (claimed) runCatching { conn?.releaseInterface(iface) }
            runCatching { conn?.close() }
            claimedIds.remove(device.deviceId)
            ruledOutIds.remove(device.deviceId)
            active.set(false)
            if (currentDeviceId == device.deviceId) currentDeviceId = -1
        }
    }

    private fun publishFind(f: EspSoup.Find) {
        synchronized(findLock) {
            val sorted = EspSoup.merge(findMap, f, limit = 100)
            findMap.clear()
            for (item in sorted) findMap[item.key] = item
            _finds.value = sorted
        }
    }

    /**
     * ESPsoup finds scan: walks the three BLE advertising channels (37/38/39), runs the on-chip
     * GFSK BLE packet catcher and decodes each packet into the findings list. Stops the current
     * GFSK run and restores the gain when the scan is switched off.
     */
    private fun streamSoupScan(
        port: EspPort,
        hasFreqK: Boolean,
    ): Boolean {
        val channels = listOf(2402 to 37, 2426 to 38, 2480 to 39)
        _state.value = _state.value.copy(streaming = true, soupScanning = true)
        // Fixed gain: the hardware AGC changes gain inside a BLE packet and breaks GFSK.
        port.writeLine("GAIN MANUAL 60")
        port.readLine(600)
        var count = 0
        while (active.get() && soupScan) {
            val (mhz, chan) = channels[count % channels.size]
            count++
            val tuneCmd = if (hasFreqK) "FREQK ${mhz * 1000}" else "FREQ $mhz"
            port.writeLine(tuneCmd)
            val tuneReply = port.readLine(2000)
            if (tuneReply == null || tuneReply.startsWith("ERR")) {
                _state.value = _state.value.copy(
                    streaming = false,
                    soupScanning = false,
                    detail = "ESPsoup tune failed${if (tuneReply != null) ": $tuneReply" else ""}",
                )
                // Fall back to the normal spectrum path, which reports tune errors in one place.
                soupScan = false
                return active.get()
            }
            // 8 MS/s, decimate by 2, 1 Mbit BLE, mode 0 (BLE PDU + CRC-24), channel fixed.
            port.writeLine("GFSK 4 2 1000 0 255 8E89BED6 32 1 $chan 1")
            var start = port.readLine(3000)
            if (start == null || start.startsWith("ERR")) {
                // Stricter builds may reject the optional tail; defaults are BLE 1 Mbit.
                port.discardInput()
                port.writeLine("GFSK 4 2 1000 0")
                start = port.readLine(3000)
            }
            if (start == null || !start.startsWith("OK GFSK")) {
                _state.value = _state.value.copy(
                    streaming = false,
                    soupScanning = false,
                    detail = "ESPsoup packet catcher refused${if (start != null) ": $start" else ""}",
                )
                soupScan = false
                port.writeLine("GAIN HARDWARE")
                port.readLine(600)
                return active.get()
            }
            _state.value = _state.value.copy(
                streaming = true,
                soupScanning = true,
                centerMhz = mhz.toDouble(),
                detail = "ESPsoup finds · BLE ch $chan · $mhz MHz",
            )
            val parser = EspSoup.GfskParser()
            val deadline = SystemClock.elapsedRealtime() + 2500
            var packets = _state.value.frames
            while (active.get() && soupScan && SystemClock.elapsedRealtime() < deadline && !parser.ended) {
                val chunk = port.readAvailable(120)
                if (chunk != null) {
                    for (pkt in parser.feed(chunk)) {
                        packets++
                        if ((pkt.flags and EspSoup.FLAG_BLE_PDU) != 0) {
                            EspSoup.decodeBle(pkt, mhz)?.let { find -> publishFind(find) }
                        }
                    }
                    _state.value = _state.value.copy(frames = packets)
                }
            }
            // Stop the continuous GFSK run and wait for its END line.
            port.writeLine("STOP")
            val stopDeadline = SystemClock.elapsedRealtime() + 1500
            while (active.get() && SystemClock.elapsedRealtime() < stopDeadline && !parser.ended) {
                val chunk = port.readAvailable(120)
                if (chunk != null) parser.feed(chunk)
            }
            port.discardInput()
        }
        port.writeLine("GAIN HARDWARE")
        port.readLine(600)
        _state.value = _state.value.copy(soupScanning = false)
        return active.get()
    }

    private fun streamSpec(
        port: EspPort,
        profile: EspSdr.SpecProfile,
        chip: EspSdr.Identity,
        tunedFreq: Int,
        hasSpecN: Boolean,
        extended: Boolean,
        range: IntRange?,
    ): Boolean {
        port.writeLine(EspSdr.specCommand(profile, hasSpecN))
        val startLine = port.readLine(4000)
        val start = startLine?.let { EspSdr.parseSpecStart(it) }
        if (start == null) {
            _state.value = _state.value.copy(
                streaming = false,
                detail = "spectrum start failed${if (startLine != null) ": $startLine" else ""}",
            )
            return false
        }
        val decoder = EspSdr.SpectrumDecoder(start.bins)
        var frames = _state.value.frames
        var errorsSeen = 0
        var lastData = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(
            streaming = true,
            sampleRate = start.sampleRateHz,
            centerMhz = start.centerMhz.toDouble(),
            detail = if (_state.value.espSoup) "ESPsoup spectrum" else "ESP-SDR spectrum",
        )
        while (active.get()) {
            val want = EspSdr.nearestFrequency(chip.code, requestedMhz, extended, range)
            if (want != tunedFreq) return stopSpec(port, start.bins)
            val chunk = port.readAvailable(200)
            val now = SystemClock.elapsedRealtime()
            if (chunk == null) {
                if (now - lastData > ESP_SILENCE_MS) {
                    _state.value = _state.value.copy(streaming = false, detail = "no data from ESP-SDR")
                    return false
                }
                continue
            }
            lastData = now
            val events = decoder.feed(chunk)
            if (decoder.crcErrors != errorsSeen) {
                errorsSeen = decoder.crcErrors
            }
            for (event in events) {
                when (event) {
                    is EspSdr.Event.Frame -> {
                        val frame = EspSdr.codesToDbfs(event.codes, event.step)
                        publishFrame(
                            frame = frame,
                            frames = ++frames,
                            sampleRate = start.sampleRateHz,
                            centerMhz = start.centerMhz.toDouble(),
                            detail = if (_state.value.espSoup) "ESPsoup spectrum" else "ESP-SDR spectrum",
                        )
                        lastData = SystemClock.elapsedRealtime()
                    }

                    is EspSdr.Event.End -> {
                        if (event.status != 0) {
                            _state.value = _state.value.copy(
                                streaming = false,
                                detail = "ESP-SDR spectrum stopped",
                            )
                            return false
                        }
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun stopSpec(port: EspPort, bins: Int): Boolean {
        port.write("\n".toByteArray())
        val decoder = EspSdr.SpectrumDecoder(bins)
        var ended = false
        val deadline = SystemClock.elapsedRealtime() + 1500
        while (SystemClock.elapsedRealtime() < deadline && active.get()) {
            val chunk = port.readAvailable(100) ?: continue
            for (event in decoder.feed(chunk)) if (event is EspSdr.Event.End) ended = true
            if (ended) break
        }
        // SYNC drains any tail and puts the next command on a clean line boundary.
        port.synchronize(1200)
        return active.get()
    }

    private fun streamBurst(
        port: EspPort,
        rateHz: Int,
        rateCode: Int,
        chip: EspSdr.Identity,
        tunedFreq: Int,
        extended: Boolean,
        range: IntRange?,
    ): Boolean {
        val samples = minOf(4096, chip.maxSamples)
        val expected = samples * 2
        var frames = _state.value.frames
        var misses = 0
        val span = rateHz / 1_000_000.0
        while (active.get()) {
            if (EspSdr.nearestFrequency(chip.code, requestedMhz, extended, range) != tunedFreq) return true
            port.writeLine("CAP16 $samples $rateCode")
            val headerLine = port.readLine(3000)
            val header = headerLine?.let { EspSdr.parseDataHeader(it) }
            if (header == null || header.samples != samples) {
                misses++
                if (headerLine != null && headerLine.startsWith("ERR")) {
                    _state.value = _state.value.copy(
                        streaming = false,
                        detail = "capture rejected: $headerLine",
                    )
                    return false
                }
                if (misses >= 5) {
                    _state.value = _state.value.copy(streaming = false, detail = "no clean capture from ESP-SDR")
                    return false
                }
                port.synchronize(1200)
                continue
            }
            val bytes = port.readExact(expected, 2500)
            if (bytes == null || EspSdr.crc32(bytes) != header.crc) {
                misses++
                if (misses >= 5) {
                    _state.value = _state.value.copy(streaming = false, detail = "capture CRC errors")
                    return false
                }
                port.synchronize(1200)
                continue
            }
            misses = 0
            val iq = EspSdr.decodeBurst(bytes)
            val frame = Spectrum.analyseCentred(iq, Spectrum.BINS)
            publishFrame(
                frame = frame,
                frames = ++frames,
                sampleRate = rateHz,
                centerMhz = tunedFreq.toDouble(),
                detail = (if (_state.value.espSoup) "ESPsoup" else "ESP-SDR") +
                    " burst I/Q · %.1f MHz".format(Locale.US, span),
            )
            if (!active.get()) return false
        }
        return false
    }

    // ---------------- shared frame publish ----------------

    private fun publishFrame(
        frame: FloatArray,
        frames: Long,
        sampleRate: Int = _state.value.sampleRate,
        centerMhz: Double = _state.value.centerMhz,
        detail: String = "streaming",
    ) {
        _spectrum.value = frame
        val peak = frame.maxOrNull() ?: Spectrum.FLOOR
        synchronized(recLock) {
            if (recording) {
                if (recSum.size != frame.size) {
                    recSum = FloatArray(frame.size)
                    recFrames = 0
                    recRows = ArrayList()
                    recPeak = Spectrum.FLOOR
                }
                recFrames++
                if (peak > recPeak) recPeak = peak
                for (i in frame.indices) recSum[i] += frame[i]
                // Every fourth frame is a waterfall row: forty rows is a minute at four a second.
                if (recFrames % 4 == 1 && recRows.size < MAX_WATERFALL) recRows.add(frame.toList())
            }
        }
        _state.value = _state.value.copy(
            frames = frames,
            peakDb = peak,
            streaming = true,
            sampleRate = sampleRate,
            centerMhz = centerMhz,
            detail = detail,
        )
    }

    // ---------------- descriptors and serial setup ----------------

    /** The widest bulk IN endpoint: an RTL2832U streams on interface 0, alternate setting 1. */
    private fun findPort(device: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        var best: Pair<UsbInterface, UsbEndpoint>? = null
        for (i in 0 until device.interfaceCount) {
            val iface = runCatching { device.getInterface(i) }.getOrNull() ?: continue
            for (e in 0 until iface.endpointCount) {
                val ep = runCatching { iface.getEndpoint(e) }.getOrNull() ?: continue
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction != UsbConstants.USB_DIR_IN) continue
                if (best == null || ep.maxPacketSize > best.second.maxPacketSize) {
                    best = iface to ep
                }
            }
        }
        return best
    }

    /** A serial interface with a bulk IN and OUT pair, used by native CDC and USB-UART bridges. */
    private fun findSerialPort(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
        var fallback: Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? = null
        for (i in 0 until device.interfaceCount) {
            val iface = runCatching { device.getInterface(i) }.getOrNull() ?: continue
            var input: UsbEndpoint? = null
            var output: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = runCatching { iface.getEndpoint(e) }.getOrNull() ?: continue
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) {
                    if (input == null) input = ep
                } else if (output == null) {
                    output = ep
                }
            }
            val inEp = input ?: continue
            val outEp = output ?: continue
            val triple = Triple(iface, inEp, outEp)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) return triple
            if (fallback == null) fallback = triple
        }
        return fallback
    }

    private fun controlInterfaceId(device: UsbDevice, data: UsbInterface): Int {
        if (data.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) {
            for (i in 0 until device.interfaceCount) {
                val iface = runCatching { device.getInterface(i) }.getOrNull() ?: continue
                if (iface.interfaceClass == UsbConstants.USB_CLASS_COMM) return iface.id
            }
        }
        return data.id
    }

    private fun bridgeKind(device: UsbDevice): String = when (device.vendorId) {
        VID_WCH -> "ch34x"
        VID_SILABS -> "cp210x"
        VID_FTDI -> "ftdi"
        else -> "cdc"
    }

    private fun configureEsp(conn: UsbDeviceConnection, bridge: String, ifaceId: Int, altBaud: Boolean) {
        val rate = EspSdr.BAUD
        runCatching {
            when (bridge) {
                "cdc" -> {
                    val line = byteArrayOf(
                        (rate and 0xFF).toByte(),
                        ((rate ushr 8) and 0xFF).toByte(),
                        ((rate ushr 16) and 0xFF).toByte(),
                        ((rate ushr 24) and 0xFF).toByte(),
                        0x00,
                        0x00,
                        0x08,
                    )
                    conn.controlTransfer(0x21, 0x20, 0, ifaceId, line, line.size, 200)
                    // DTR on, RTS off: the native CDC firmware is awake and not held in reset.
                    conn.controlTransfer(0x21, 0x22, 0x0001, ifaceId, null, 0, 200)
                }

                "cp210x" -> {
                    conn.controlTransfer(0x41, 0x00, 0x0001, ifaceId, null, 0, 200)
                    conn.controlTransfer(0x41, 0x03, 0x0800, ifaceId, null, 0, 200)
                    conn.controlTransfer(0x41, 0x1E, rate and 0xFFFF, rate ushr 16, null, 0, 200)
                }

                "ch34x" -> {
                    conn.controlTransfer(0x40, 0xA1, 0x0000, ifaceId, null, 0, 200)
                    val clock = if (altBaud) 12_000_000 else 6_000_000
                    val divisor = (clock / rate) and 0xFFFF
                    conn.controlTransfer(0x40, 0x9A, divisor, ifaceId, null, 0, 200)
                    conn.controlTransfer(0x40, 0xA4, 0x00FF, ifaceId, null, 0, 200)
                }

                "ftdi" -> {
                    conn.controlTransfer(0x40, 0x00, 0x0000, 0, null, 0, 200)
                    val divisor = (3_000_000 / rate).coerceAtLeast(1)
                    conn.controlTransfer(0x40, 0x03, divisor, ifaceId, null, 0, 200)
                    conn.controlTransfer(0x40, 0x04, 0x0008, ifaceId, null, 0, 200)
                }

                else -> Unit
            }
        }
    }

    /** Buffered bulk endpoint reader/writer for the line-based ESP-SDR protocol. */
    private class EspPort(
        private val conn: UsbDeviceConnection,
        private val inEp: UsbEndpoint,
        private val outEp: UsbEndpoint,
    ) {
        private var buf = ByteArray(0)
        private var off = 0
        private val chunk = ByteArray(16 * 1024)

        fun writeLine(line: String): Boolean = write((line + "\n").toByteArray())

        fun write(bytes: ByteArray): Boolean =
            runCatching { conn.bulkTransfer(outEp, bytes, bytes.size, 500) >= 0 }.getOrDefault(false)

        fun discardInput() {
            off = 0
            buf = ByteArray(0)
            var guard = 0
            while (guard++ < 32) {
                val n = runCatching { conn.bulkTransfer(inEp, chunk, chunk.size, 20) }.getOrDefault(-1)
                if (n <= 0) break
            }
        }

        private fun fill(timeoutMs: Int): Boolean {
            if (off < buf.size) return true
            val n = runCatching { conn.bulkTransfer(inEp, chunk, chunk.size, timeoutMs) }.getOrDefault(-1)
            if (n > 0) {
                buf = chunk.copyOf(n)
                off = 0
                return true
            }
            return false
        }

        fun readLine(timeoutMs: Long, skipBlank: Boolean = true): String? {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            val sb = StringBuilder()
            while (SystemClock.elapsedRealtime() < deadline) {
                if (off >= buf.size) {
                    val remain = (deadline - SystemClock.elapsedRealtime()).coerceIn(1L, 250L).toInt()
                    fill(remain)
                    continue
                }
                val c = buf[off++].toInt() and 0xFF
                if (c == 10) {
                    val s = sb.toString().trim()
                    sb.setLength(0)
                    if (s.isEmpty() && skipBlank) continue
                    return s
                }
                if (c == 13 || c == 0) continue
                if (c in 32..126) sb.append(c.toChar())
                if (sb.length > 8192) return null
            }
            return null
        }

        fun readExact(count: Int, timeoutMs: Long): ByteArray? {
            val out = ByteArray(count)
            var got = 0
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (got < count && SystemClock.elapsedRealtime() < deadline) {
                if (off >= buf.size) {
                    val remain = (deadline - SystemClock.elapsedRealtime()).coerceIn(1L, 250L).toInt()
                    fill(remain)
                    continue
                }
                val take = minOf(count - got, buf.size - off)
                System.arraycopy(buf, off, out, got, take)
                off += take
                got += take
            }
            return if (got == count) out else null
        }

        /** Returns everything currently buffered, or waits for one bulk chunk. */
        fun readAvailable(timeoutMs: Int): ByteArray? {
            if (off >= buf.size && !fill(timeoutMs)) return null
            if (off >= buf.size) return null
            val out = buf.copyOfRange(off, buf.size)
            off = buf.size
            return out
        }

        fun synchronize(timeoutMs: Long = 1600): Boolean {
            val marker = "SYNC ${SystemClock.elapsedRealtime()}"
            if (!writeLine("\n$marker")) return false
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                val remain = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                val line = readLine(remain) ?: return false
                if (line == marker) return true
            }
            return false
        }
    }
}

private fun Intent.sdrDevice(): UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
} else {
    @Suppress("DEPRECATION")
    getParcelableExtra(UsbManager.EXTRA_DEVICE)
}
