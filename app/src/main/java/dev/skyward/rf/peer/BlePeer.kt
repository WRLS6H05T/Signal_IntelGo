package dev.skyward.rf.peer

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import dev.skyward.rf.core.LatLon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The devices this one is linked to over Bluetooth Low Energy.
 *
 * Every device advertises the same service and scans for it, so either one finds the other first.
 * To keep one link instead of two crossed ones, only the device with the smaller id dials; the
 * other stays connectable and accepts. One GATT connection then carries both directions: the
 * central writes to [DOWN] and the peripheral notifies on [UP].
 *
 * A device can be both at once, and in a chain of three it is: a tablet linked to a phone and
 * serving a desk has two centrals on one radio. Android's GATT server takes several centrals, so
 * the server keeps advertising while it is linked and every subscriber is notified. Each link has
 * its own send side ([PeerLink]) - its own queue, its own negotiated MTU, its own file transfer -
 * because the two ends of a chain do not negotiate the same MTU and one link's stalls used to
 * cancel the other's transfer.
 *
 * While linked, each side keeps scanning Wi-Fi and BLE with the app's normal scanners and sends
 * what it holds every few seconds. So the link is a second radio, not a replacement: a device
 * paired with another still wardrives on its own, and each side ends up with both sets of
 * observations.
 *
 * What crosses the link is data and only data: observations, fixes, board intel, logged entities
 * and files a person chose to send, plus the bare facts a card needs to describe the other device.
 * No command travels, so neither side can start, stop, reconfigure or speak for the other, and no
 * role is handed out - each screen shows what its own user chose.
 *
 * BLE is a narrow pipe - twenty bytes per write until the MTU is negotiated - so messages are
 * chunked ([PeerFrames]) and trimmed to the link's budget ([PeerSnapshot]).
 */
class BlePeer(private val context: Context) {

    companion object {
        val SERVICE: UUID = UUID.fromString("7a1f5e10-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        /** Peripheral to central: notifications carrying this device's sweeps. */
        val UP: UUID = UUID.fromString("7a1f5e11-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        /** Central to peripheral: writes carrying the other device's sweeps. */
        val DOWN: UUID = UUID.fromString("7a1f5e12-3c6b-4a2e-9f1d-5b8c2d4e6f70")

        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val SEND_MS = 5_000L
        private const val TICK_MS = 40L

        /**
         * Items per radio in one snapshot.
         *
         * A cap on what is offered, not on what is sent: the message is then trimmed to the link
         * by [PeerSnapshot], and the totals carry the full size of each table.
         */
        private const val MAX_ITEMS = 20

        /** Ticks a refused write is retried for - about two seconds - before the queue is cleared. */
        private const val FAIL_STREAK_LIMIT = 50

        /** How often the far end's service table is re-read before the link is called one-way. */
        private const val DISCOVER_TRIES = 3

        /** Board intel is the smaller half of a snapshot: the cable holds one board, not a city. */
        private const val BOARD_ITEMS = 10

        /** Logged entities per snapshot: a sample of the table, newest first. */
        private const val ENTITY_ITEMS = 8

        /** Gap between file parts, so the far end can keep up with the sweep paused for it. */
        private const val PART_GAP_MS = 150L

        /** How long a file may make no progress before its send is given up. */
        private const val FILE_STALL_MS = 30_000L

        /** How long the sender waits for the receiver's confirmation after the last part. */
        private const val ACK_TIMEOUT_MS = 15_000L

        /** How long a partial incoming file is kept before it is dropped. */
        private const val INCOMING_TIMEOUT_MS = 60_000L

        /** How many received files the card remembers. */
        private const val RECEIVED_KEEP = 10
    }

    /** What this device offers the others. */
    data class Snapshot(
        val fix: LatLon?,
        val sats: Int,
        val wifi: List<PeerProtocol.Ap>,
        val ble: List<PeerProtocol.Device>,
        /** Full table sizes; [wifi] and [ble] are only what one message can carry. */
        val wifiTotal: Int = 0,
        val bleTotal: Int = 0,
        /** Whether this phone is using a GPS fix, and whether it is hearing cell towers. */
        val gpsUsed: Boolean = false,
        val cellUsed: Boolean = false,
        /** What this phone's own ESP32 boards swept: the intel that travels with the sweep. */
        val boardWifi: List<PeerProtocol.Ap> = emptyList(),
        val boardBle: List<PeerProtocol.Device> = emptyList(),
        val boardWifiTotal: Int = 0,
        val boardBleTotal: Int = 0,
    )

    /** One file transfer as the card prints it. */
    data class FileStatus(
        val name: String = "",
        val sending: Boolean = false,
        val done: Boolean = false,
        val failed: Boolean = false,
        val progress: Int = 0,
        val parts: Int = 0,
        val size: Long = 0L,
        val path: String = "",
        val detail: String = "",
    )

    /** One file saved from the other device. */
    data class ReceivedFile(
        val name: String,
        val path: String,
        val size: Int,
        val mime: String,
        val from: String,
        val at: Long,
    )

    data class State(
        val running: Boolean = false,
        val advertises: Boolean = false,
        val scanning: Boolean = false,
        val connected: Boolean = false,
        val peerName: String = "",
        /** How many entities the other device has logged, and how many arrived last time. */
        val peerEntities: Int = 0,
        val peerEntityTotal: Int = 0,
        val peerWifiTotal: Int = 0,
        val peerBleTotal: Int = 0,
        /** The other device's own answer to whether it is using GPS and cellular. */
        val peerGps: Boolean = false,
        val peerCell: Boolean = false,
        /** Whose device the other end says it is; blank for a device with no choice to announce. */
        val peerShare: String = "",
        val detail: String = "off",
        val sent: Int = 0,
        val received: Int = 0,
        val peerWifi: Int = 0,
        val peerBle: Int = 0,
        /** The other device's ESP32 intel, and whether it is recording a drive right now. */
        val peerBoardWifi: Int = 0,
        val peerBoardBle: Int = 0,
        val peerRecording: Boolean = false,
        /** How many links are open: three devices make a chain, not a pair. */
        val links: Int = 0,
        /**
         * What each link has done, one entry per link: sent, heard, subscription and MTU.
         *
         * Per link rather than per phone, because a tablet in a chain has two and the question
         * "which direction is dead" has a different answer on each.
         */
        val diag: List<PeerDiag.Link> = emptyList(),
        /** The file moving now, or the last one this phone sent or received. */
        val file: FileStatus? = null,
        /** Files that arrived over the link and were saved; newest first. */
        val receivedFiles: List<ReceivedFile> = emptyList(),
    )

    private val id: String = UUID.randomUUID().toString().replace("-", "").take(6)

    private val deviceName: String = runCatching { android.os.Build.MODEL }.getOrDefault("Android")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val _peerFix = MutableStateFlow<LatLon?>(null)
    val peerFix: StateFlow<LatLon?> = _peerFix

    @Volatile
    var onRemote: ((List<PeerProtocol.Ap>, List<PeerProtocol.Device>, LatLon?) -> Unit)? = null

    @Volatile
    var snapshotProvider: (() -> Snapshot)? = null

    /** The other device's board intel, so a cable on one phone is a radio on both. */
    @Volatile
    var onPeerBoard: ((List<PeerProtocol.Ap>, List<PeerProtocol.Device>) -> Unit)? = null

    /** Whether this phone is recording, and the name of the drive it is recording. */
    @Volatile
    var recordingProvider: (() -> Pair<Boolean, String>)? = null

    /** The entities this phone has logged, newest first: the intel half of the link. */
    @Volatile
    var entityProvider: (() -> List<PeerProtocol.Entity>)? = null

    /** The other device's logged entities, as they arrive. */
    @Volatile
    var onPeerEntities: ((List<PeerProtocol.Entity>) -> Unit)? = null

    /**
     * This phone's sharing choice: [PeerProtocol.SHARE_OWN] or [PeerProtocol.SHARE_FRIEND].
     *
     * Sent with every message this phone puts on a link, so each end can compare it with its own
     * before offering its logged entities. See [PeerShare].
     */
    @Volatile
    var shareProvider: (() -> String)? = null

    @Volatile
    private var running = false

    @Volatile
    private var sent = 0

    @Volatile
    private var received = 0

    private val frameId = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Every open link, one send side each.
     *
     * One outbox, one MTU and one subscriber slot used to serve the whole phone. That is right for
     * exactly two devices and comes apart at three: the second central's notification descriptor
     * replaced the first's, so the phone stopped being notified the moment the desk subscribed,
     * and both ends still reported a live link.
     */
    private val links = CopyOnWriteArrayList<PeerLink>()

    /** The server's device per link address, so a notification can name one subscriber. */
    private val peripherals = ConcurrentHashMap<String, BluetoothDevice>()

    /**
     * Reassembly for a frame whose link is not known - a write from an address that has already
     * gone. Every open link keeps its own ([PeerLink.assembler]); one for the whole phone mixed
     * two links' frame ids, which are the same numbers on both.
     */
    private val orphanFrames = PeerFrames.Assembler()

    /** Files arriving in parts, keyed by the sender's file id. */
    private class IncomingFile(val info: PeerProtocol.FileInfo) {
        val parts = arrayOfNulls<String>(info.total.coerceAtLeast(1))
        var filled = 0
        var touchedAt = System.currentTimeMillis()
    }

    private val incomingLock = Any()
    private val incoming = HashMap<String, IncomingFile>()

    /** Names of outgoing files by id, so a confirmation can name what was sent. */
    private val outgoingNames = ConcurrentHashMap<String, String>()

    /** When each fully sent file started waiting for the receiver's confirmation. */
    private val awaitingAck = ConcurrentHashMap<String, Long>()

    /** Saves received files away from the BLE callback thread. */
    private val fileIo = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ble-peer-files").apply { isDaemon = true }
    }

    private fun sharedFilesDir(): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "shared")

    @Volatile
    private var ticker: ScheduledExecutorService? = null

    private var server: BluetoothGattServer? = null

    @Volatile
    private var gatt: BluetoothGatt? = null

    /** Service-table reads per link address, so a table read too early is read again. */
    private val discoverTries = ConcurrentHashMap<String, Int>()

    @Volatile
    private var peerAddress: String? = null

    private var advertiserStarted = false
    private var scanningStarted = false

    fun isRunning(): Boolean = running

    // ---------------- lifecycle ----------------

    private fun adapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun canScan(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED

    private fun canConnect(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private fun canAdvertise(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) ==
            PackageManager.PERMISSION_GRANTED

    fun start() {
        if (running) return
        val ad = adapter()
        if (ad == null) {
            _state.value = State(detail = "no Bluetooth adapter")
            return
        }
        if (!ad.isEnabled) {
            _state.value = State(detail = "Bluetooth is off")
            return
        }
        if (!canScan() || !canConnect() || !canAdvertise()) {
            _state.value = State(detail = "Bluetooth permission missing")
            return
        }
        running = true
        _state.value = State(running = true, detail = "starting")
        startServer()
        startAdvertising(ad)
        startScanning(ad)
        ticker = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "ble-peer").apply { isDaemon = true }
        }
        ticker?.scheduleWithFixedDelay(
            {
                // Every link's frames are drained from this one task, so a throw here ended the
                // schedule for good: both cards still said "linked", nothing was written in
                // either direction. Caught, the next tick carries on and the card says the loop
                // tripped.
                runCatching { tick() }.onFailure { failure ->
                    _state.value = _state.value.copy(
                        detail = "the link loop tripped: " +
                            (failure.message ?: failure::class.simpleName),
                    )
                }
            },
            TICK_MS,
            TICK_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    fun stop() {
        running = false
        runCatching { ticker?.shutdownNow() }
        ticker = null
        stopAdvertising()
        stopScanning()
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        runCatching { server?.clearServices() }
        runCatching { server?.close() }
        server = null
        peerAddress = null
        links.forEach {
            it.clear()
            it.assembler.reset()
        }
        links.clear()
        peripherals.clear()
        orphanFrames.reset()
        synchronized(incomingLock) { incoming.clear() }
        outgoingNames.clear()
        awaitingAck.clear()
        _peerFix.value = null
        _state.value = State(detail = "off")
    }

    fun restart() {
        stop()
        start()
    }

    // ---------------- GATT server (peripheral side) ----------------

    private fun startServer() {
        // A GATT server is opened from the BluetoothManager; the adapter only owns the link.
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val s = runCatching { manager?.openGattServer(context, serverCallback) }.getOrNull() ?: return
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val up = BluetoothGattCharacteristic(
            UP,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        up.addDescriptor(
            BluetoothGattDescriptor(
                CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        val down = BluetoothGattCharacteristic(
            DOWN,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        service.addCharacteristic(up)
        service.addCharacteristic(down)
        // addService only starts the registration; onServiceAdded is what says it landed. A
        // central that connects in between reads a table without the service, writes this device
        // off as "not one of ours" and does not look again, which from the outside is a device
        // that advertises the link and refuses every attempt to use it.
        val started = runCatching { s.addService(service) }.getOrDefault(false)
        if (!started) {
            _state.value = _state.value.copy(detail = "cannot publish the link service")
        }
        server = s
    }

    private fun startAdvertising(ad: BluetoothAdapter) {
        if (advertiserStarted) return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            // Service data alone carries both the service UUID and this device's id: a 128-bit
            // UUID plus a separate UUID field would overrun the 31-byte advertisement and the
            // stack rejects the whole thing instead of trimming it.
            .addServiceData(ParcelUuid(SERVICE), id.toByteArray())
            .setIncludeDeviceName(false)
            .build()
        runCatching {
            ad.bluetoothLeAdvertiser?.startAdvertising(settings, data, advertiseCallback)
            advertiserStarted = true
            _state.value = _state.value.copy(advertises = true)
        }
    }

    private fun stopAdvertising() {
        if (!advertiserStarted) return
        advertiserStarted = false
        runCatching { adapter()?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        _state.value = _state.value.copy(advertises = false)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            advertiserStarted = false
            _state.value = _state.value.copy(advertises = false, detail = "cannot advertise ($errorCode)")
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            if (status != BluetoothGatt.GATT_SUCCESS || service?.uuid != SERVICE) {
                // Silent until now: the app advertised a link it could not serve, and every
                // central that connected wrote it off as a stranger.
                _state.value = _state.value.copy(detail = "link service not registered ($status)")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            val address = runCatching { device?.address }.getOrNull() ?: return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (linkFor(address) == null) {
                    val link = PeerLink(address, central = false)
                    link.name = runCatching { device?.name }.getOrNull().orEmpty()
                    links.add(link)
                }
                if (device != null) peripherals[address] = device
                // Advertising is left running. A second central - a desk - has to be able to find
                // this device while it is serving the first, which is exactly what a chain needs;
                // stopping it here is what made a linked tablet invisible to the desk.
                _state.value = _state.value.copy(
                    connected = true,
                    links = links.size,
                    peerName = linkName(),
                    detail = "linked",
                )
            } else {
                val link = linkFor(address)
                if (link != null && !link.central) {
                    links.remove(link)
                    peripherals.remove(address)
                }
                // Only this link's queue. Clearing every queue here threw away a message the
                // other link still owed the device on it.
                val closedFile = link?.transferName()
                link?.clear()
                if (links.isEmpty()) forgetPeer() else _state.value = _state.value.copy(links = links.size, peerName = linkName())
                if (closedFile != null) {
                    _state.value = _state.value.copy(
                        file = FileStatus(
                            name = closedFile,
                            sending = true,
                            done = true,
                            failed = true,
                            detail = "The file send stopped when the link closed.",
                        ),
                    )
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            descriptor: BluetoothGattDescriptor?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val address = runCatching { device?.address }.getOrNull()
            val mode = value?.firstOrNull()?.toInt() ?: 0
            if (descriptor?.uuid == CCCD && address != null) {
                // Per link. One slot meant the desk's subscription silenced the phone that had
                // subscribed first, while both apps still reported a live link.
                val link = linkFor(address) ?: PeerLink(address, central = false).also { links.add(it) }
                link.subscribed = mode != 0
            }
            if (responseNeeded) {
                runCatching { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value) }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (characteristic?.uuid == DOWN && value != null) {
                // The link the write came from, so a request is answered on the link that asked.
                ingest(value, runCatching { device?.address }.getOrNull()?.let { linkFor(it) })
            }
            if (responseNeeded) {
                runCatching { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value) }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice?, mtu: Int) {
            runCatching { device?.address }.getOrNull()?.let { linkFor(it)?.mtu = mtu.coerceIn(23, 517) }
        }
    }

    // ---------------- scanning and connecting (central side) ----------------

    private fun startScanning(ad: BluetoothAdapter) {
        if (scanningStarted) return
        val scanner = runCatching { ad.bluetoothLeScanner }.getOrNull() ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching {
            // No filter: the UUID lives inside service data, and filtering on it is not reliable
            // across Bluetooth stacks. The callback rejects anything without our service data.
            scanner.startScan(null, settings, scanCallback)
            scanningStarted = true
            _state.value = _state.value.copy(scanning = true)
        }
    }

    private fun stopScanning() {
        if (!scanningStarted) return
        scanningStarted = false
        runCatching { adapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
        _state.value = _state.value.copy(scanning = false)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (gatt != null || links.isNotEmpty()) return
            val peerId = runCatching {
                result.scanRecord?.getServiceData(ParcelUuid(SERVICE))?.toString(Charsets.UTF_8)
            }.getOrNull().orEmpty()
            if (peerId.isBlank() || peerId == id) return
            // Both ends advertise and scan, so only the smaller id dials and the other accepts.
            if (id > peerId) return
            val device = result.device ?: return
            peerAddress = runCatching { device.address }.getOrNull()
            runCatching { device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE) }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt?, status: Int, newState: Int) {
            val address = runCatching { g?.device?.address }.getOrNull()
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                gatt = g
                stopScanning()
                val link = (address?.let { linkFor(it) }) ?: PeerLink(address.orEmpty(), central = true).also {
                    it.name = runCatching { g?.device?.name }.getOrNull().orEmpty()
                    links.add(it)
                }
                g?.device?.let { device -> if (address != null) peripherals[address] = device }
                link.subscribed = true
                runCatching { g?.requestMtu(517) }
                runCatching { g?.discoverServices() }
                _state.value = _state.value.copy(
                    connected = true,
                    links = links.size,
                    peerName = linkName(),
                    detail = "linked",
                )
                // Nothing is queued from here. A central has not read the service table yet, so
                // every frame it offers would be a write this phone cannot even issue, and the
                // refusal streak would empty the queue a second later. The first sweep goes out
                // from the tick, which only drains a link the far end has subscribed to.
            } else {
                runCatching { g?.close() }
                gatt = null
                val link = address?.let { linkFor(it) }?.takeIf { it.central }
                val closedFile = link?.transferName()
                if (link != null) {
                    links.remove(link)
                    link.clear()
                }
                if (links.isEmpty()) forgetPeer() else _state.value = _state.value.copy(links = links.size, peerName = linkName())
                if (closedFile != null) {
                    _state.value = _state.value.copy(
                        file = FileStatus(
                            name = closedFile,
                            sending = true,
                            done = true,
                            failed = true,
                            detail = "The file send stopped when the link closed.",
                        ),
                    )
                }
                adapter()?.let { startScanning(it) }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt?, status: Int) {
            val address = runCatching { g?.device?.address }.getOrNull()
            val characteristic = g?.getService(SERVICE)?.getCharacteristic(UP)
            if (characteristic == null) {
                // The table was read before the other device had published the link service, so
                // there is no UP to subscribe to. Returning here left the link one-way for the
                // life of the connection - this side's writes crossed and the other side's
                // messages never did - while both cards said "linked".
                val tries = address?.let { discoverTries[it] } ?: 0
                if (g != null && tries < DISCOVER_TRIES) {
                    address?.let { discoverTries[it] = tries + 1 }
                    ticker?.schedule(
                        { runCatching { g.discoverServices() } },
                        1_500,
                        TimeUnit.MILLISECONDS,
                    )
                } else {
                    _state.value = _state.value.copy(
                        detail = "the other device has not published the link service",
                    )
                }
                return
            }
            address?.let { discoverTries.remove(it) }
            subscribe(g)
        }

        /**
         * Asks the far end for its notifications: the half of the link this phone cannot open for
         * itself.
         *
         * A subscription the far end refuses leaves this phone deaf - every message it is sent is
         * a notification it never hears - while the link still reports "linked" and this phone's
         * own writes keep crossing.
         */
        private fun subscribe(g: BluetoothGatt?) {
            val link = g ?: return
            val characteristic = link.getService(SERVICE)?.getCharacteristic(UP) ?: return
            runCatching { link.setCharacteristicNotification(characteristic, true) }
            val descriptor = characteristic.getDescriptor(CCCD) ?: return
            if (Build.VERSION.SDK_INT >= 33) {
                runCatching {
                    link.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                }
            } else {
                @Suppress("DEPRECATION")
                runCatching {
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    link.writeDescriptor(descriptor)
                }
            }
        }

        /**
         * Whether the far end took the subscription.
         *
         * This callback did not exist here, so a refused descriptor write was completely silent:
         * the link went on saying "linked" while the phone could not hear a single message on it.
         * Retried a few times, then said, because a deaf link is not a working one.
         */
        override fun onDescriptorWrite(
            g: BluetoothGatt?,
            descriptor: BluetoothGattDescriptor?,
            status: Int,
        ) {
            val address = runCatching { g?.device?.address }.getOrNull()
            if (address != null && status == BluetoothGatt.GATT_SUCCESS) {
                discoverTries.remove(address)
                return
            }
            val tries = address?.let { discoverTries[it] } ?: 0
            if (address != null && tries < DISCOVER_TRIES) {
                discoverTries[address] = tries + 1
                ticker?.schedule({ runCatching { subscribe(g) } }, 1_500, TimeUnit.MILLISECONDS)
            } else {
                _state.value = _state.value.copy(
                    detail = "the other device refused the notification subscription",
                )
            }
        }

        override fun onMtuChanged(g: BluetoothGatt?, mtu: Int, status: Int) {
            runCatching { g?.device?.address }.getOrNull()?.let { linkFor(it)?.mtu = mtu.coerceIn(23, 517) }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            ingest(value, runCatching { g.device.address }.getOrNull()?.let { linkFor(it) })
        }

        @Deprecated("Required below Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt?, characteristic: BluetoothGattCharacteristic?) {
            characteristic?.value?.let { ingest(it, runCatching { g?.device?.address }.getOrNull()?.let { a -> linkFor(a) }) }
        }
    }

    // ---------------- links ----------------

    /** The link that came up for [address], if it is still open. */
    private fun linkFor(address: String?): PeerLink? =
        if (address == null) null else links.firstOrNull { it.address == address }

    /**
     * The link the cards are about.
     *
     * The UI still describes one other device; with two links it describes the one this phone
     * dialled, or the first that connected.
     */
    private fun primary(): PeerLink? = links.firstOrNull { it.central } ?: links.firstOrNull()

    private fun linkName(): String = (primary()?.name ?: "").ifBlank {
        links.firstOrNull { it.name.isNotBlank() }?.name.orEmpty()
    }

    /** Clears the peer-facing state once the last link has gone. No link's queue is touched. */
    private fun forgetPeer() {
        _state.value = _state.value.copy(
            connected = false,
            links = 0,
            peerName = "",
            peerWifi = 0,
            peerBle = 0,
            peerWifiTotal = 0,
            peerBleTotal = 0,
            peerGps = false,
            peerCell = false,
            peerShare = "",
            peerBoardWifi = 0,
            peerBoardBle = 0,
            peerRecording = false,
            detail = if (running) "waiting for the other device" else "off",
        )
    }

    // ---------------- data ----------------

    private fun ingest(bytes: ByteArray, link: PeerLink?) {
        // This link's assembler. One for the whole phone spliced the frames of two centrals: every
        // link numbers its first message 1, so the second message to finish was lost outright.
        val message = (link?.assembler ?: orphanFrames).add(bytes) ?: return
        val decoded = PeerProtocol.decode(String(message, Charsets.UTF_8)) ?: return
        received++
        // A whole message from the far end, so this link carries both ways. A link that has never
        // seen one while it has been writing is the one-way link the card now names.
        link?.noteHeard()
        if (decoded.kind == PeerProtocol.KIND_FILE) {
            _state.value = _state.value.copy(received = received)
            takeFile(decoded, link)
            return
        }
        if (decoded.kind != PeerProtocol.KIND_SKY) return
        // Local copies: the message type is compiled in :shared now, and a smart cast does not
        // cross a module boundary, so the null check has to be on the same values it guards.
        val fixLat = decoded.lat
        val fixLon = decoded.lon
        val fix = if (fixLat != null && fixLon != null) LatLon(fixLat, fixLon) else null
        if (fix != null) _peerFix.value = fix
        _state.value = _state.value.copy(
            // A request carries no name - the desk only listens, and does not speak for itself -
            // and taking its blank one cleared the name on the card for every other link too.
            peerName = decoded.name.ifBlank { decoded.id }.ifBlank { _state.value.peerName },
            received = received,
            peerEntities = decoded.entities.size,
            peerEntityTotal = if (decoded.entityTotal > 0) decoded.entityTotal else decoded.entities.size,
            peerWifi = decoded.wifi.size,
            peerBle = decoded.ble.size,
            // The totals are what the other device actually holds, not just what got sent.
            peerWifiTotal = if (decoded.wifiTotal > 0) decoded.wifiTotal else decoded.wifi.size,
            peerBleTotal = if (decoded.bleTotal > 0) decoded.bleTotal else decoded.ble.size,
            peerGps = decoded.gpsUsed,
            peerCell = decoded.cellUsed,
            // Blank is a device with no choice to announce; the one already known stands.
            peerShare = decoded.share.ifBlank { _state.value.peerShare },
            peerBoardWifi = if (decoded.boardWifiTotal > 0) decoded.boardWifiTotal else decoded.boardWifi.size,
            peerBoardBle = if (decoded.boardBleTotal > 0) decoded.boardBleTotal else decoded.boardBle.size,
            peerRecording = decoded.recording,
        )
        // Per link, so a phone on two of them compares each one's choice on its own.
        if (decoded.share.isNotBlank()) link?.share = decoded.share
        if (decoded.boardWifi.isNotEmpty() || decoded.boardBle.isNotEmpty()) {
            onPeerBoard?.invoke(decoded.boardWifi, decoded.boardBle)
        }
        if (decoded.entities.isNotEmpty()) onPeerEntities?.invoke(decoded.entities)
        if (decoded.wifi.isNotEmpty() || decoded.ble.isNotEmpty() || fix != null) {
            onRemote?.invoke(decoded.wifi, decoded.ble, fix)
        }
    }

    /**
     * One chunk per link per tick. BLE cannot take a whole message at once, and a characteristic
     * write that is still in flight will fail if another is issued behind it, so each link's
     * queue is paced separately rather than one queue being paced for all of them.
     */
    private fun tick() {
        if (!running) return
        val now = System.currentTimeMillis()
        synchronized(incomingLock) {
            val cutoff = now - INCOMING_TIMEOUT_MS
            incoming.entries.removeAll { it.value.touchedAt < cutoff }
        }
        val receiving = synchronized(incomingLock) { incoming.isNotEmpty() }
        val expiredAcks = awaitingAck.entries
            .filter { now - it.value >= ACK_TIMEOUT_MS }
            .map { it.key }
        for (fileId in expiredAcks) {
            awaitingAck.remove(fileId)
            failFile(outgoingNames.remove(fileId) ?: "file", "the other device did not confirm")
        }
        for (link in links) {
            if (!link.subscribed) {
                // Nothing drains here: the far end never asked for notifications, so every
                // message put on this link sits in a queue no tick reads. Both cards said
                // "linked" while the link only went one way: this end's writes crossed and the
                // other end's never did.
                if (!link.isEmpty() && PeerPace.stalled(now, link.queuedAt, PeerPace.STUCK_MS)) {
                    warnOnce(link, "the other device is not taking the link's messages")
                }
                continue
            }
            if (link.idle()) {
                if (link.hasTransfer()) {
                    if (link.lastPartAt > 0L && now - link.lastPartAt >= FILE_STALL_MS) {
                        val stalledName = link.transferName().orEmpty()
                        link.clear()
                        failFile(stalledName.ifBlank { "the file" }, "the transfer timed out")
                    } else {
                        queueFile(link, now)
                    }
                } else if (!receiving && now - link.lastQueuedAt >= SEND_MS) {
                    link.lastQueuedAt = now
                    queueSnapshot(link)
                }
            }
            drain(link)
            // The other half of the same fault: a link that has never carried anything back
            // while this phone has been writing into it, and no card said so.
            if (link.heard == 0 && PeerPace.stalled(now, link.queuedAt, PeerPace.ONE_WAY_MS)) {
                warnOnce(link, "the other device has not sent anything back")
            }
        }
        publishDiagnostics()
    }

    /**
     * Puts each link's own numbers on the card, and only when they change.
     *
     * Read straight off the links rather than counted again: a phone-wide total mixed two links
     * together, and the subscription and MTU were only visible inside [PeerLink]. The list is
     * compared before publishing, so a tick that changed nothing costs an equality check.
     */
    private fun publishDiagnostics() {
        val now = links.map { PeerDiag.of(it) }
        if (now == _state.value.diag) return
        _state.value = _state.value.copy(diag = now)
    }

    /** Says a link's fault once, rather than on every tick. */
    private fun warnOnce(link: PeerLink, detail: String) {
        if (link.toldStuck) return
        link.toldStuck = true
        _state.value = _state.value.copy(detail = detail)
    }

    private fun drain(link: PeerLink) {
        if (link.busy) return
        val chunk = link.take() ?: return
        link.busy = true
        val ok = try {
            if (link.central) writeCentral(chunk) else notify(link, chunk)
        } finally {
            link.busy = false
        }
        if (!ok) {
            // Not ready for this chunk: put it back and try again on the next tick.
            link.putBack(chunk)
            if (link.refused(FAIL_STREAK_LIMIT)) {
                // A link that never accepts a write used to be retried for ever, which wedged the
                // queue: no sweep, no request, nothing. Two seconds of refusals now drops the
                // stale sweep and lets the next one go.
                _state.value = _state.value.copy(detail = "the other device is not reading")
            }
            return
        }
        link.accepted()
        if (link.isEmpty()) {
            // A message counts as sent when its last chunk leaves.
            sent++
            _state.value = _state.value.copy(sent = sent)
        }
    }

    /** This phone's sharing choice, as every message it sends carries it. */
    private fun myShare(): String = shareProvider?.invoke().orEmpty()

    private fun queueSnapshot(link: PeerLink) {
        val snapshot = snapshotProvider?.invoke() ?: return
        val drive = recordingProvider?.invoke()
        val mine = myShare()
        // The table goes only to a device that made the same choice. A phone set to a friend and
        // one set to your own devices used to exchange their whole tables the moment they linked,
        // whatever either card said, because nothing compared the two settings.
        val intel = if (PeerShare.matches(mine, link.share)) {
            entityProvider?.invoke().orEmpty()
        } else {
            emptyList()
        }
        // Trimmed to what this link can carry rather than assembled at full size and dropped
        // whole when it does not fit: a busy street is about five and a half kilobytes against
        // a 4 800-byte cap, so the fix, the sweep and the intel all went missing together.
        val message = PeerSnapshot.build(
            cap = PeerBudget.cap(link.mtu),
            id = id,
            name = deviceName,
            at = System.currentTimeMillis(),
            fix = snapshot.fix,
            sats = snapshot.sats,
            wifi = snapshot.wifi.take(MAX_ITEMS),
            ble = snapshot.ble.take(MAX_ITEMS),
            wifiTotal = snapshot.wifiTotal,
            bleTotal = snapshot.bleTotal,
            gpsUsed = snapshot.gpsUsed,
            cellUsed = snapshot.cellUsed,
            boardWifi = snapshot.boardWifi.take(BOARD_ITEMS),
            boardBle = snapshot.boardBle.take(BOARD_ITEMS),
            boardWifiTotal = snapshot.boardWifiTotal,
            boardBleTotal = snapshot.boardBleTotal,
            recording = drive?.first ?: false,
            recordName = drive?.second.orEmpty(),
            entities = intel.take(ENTITY_ITEMS),
            entityTotal = intel.size,
            share = mine,
        ) ?: return
        link.offerSweep(message)
    }

    // ---------------- files ----------------

    /**
     * Queues the next piece of the file on [link]: its header once, then one part at a time.
     * Snapshots wait while a transfer is in flight.
     */
    private fun queueFile(link: PeerLink, now: Long) {
        val header = link.nextHeader()
        if (header != null) {
            val message = PeerProtocol.Message(
                kind = PeerProtocol.KIND_FILE,
                id = id,
                name = shortName(),
                at = now,
                share = myShare(),
                fileInfo = header,
            )
            if (link.offer(message)) {
                link.lastPartAt = now
            } else {
                outgoingNames.remove(header.id)
                link.giveUpTransfer()
                failFile(header.name, "the link is too narrow to carry this file")
            }
            return
        }
        if (now - link.lastPartAt < PART_GAP_MS) return
        val part = link.peekPart() ?: return
        val before = link.progress()
        val fileName = before?.name.orEmpty()
        val message = PeerProtocol.Message(
            kind = PeerProtocol.KIND_FILE,
            id = id,
            name = shortName(),
            at = now,
            share = myShare(),
            filePart = part,
        )
        if (!link.offer(message)) {
            outgoingNames.remove(part.id)
            link.giveUpTransfer()
            failFile(fileName.ifBlank { "the file" }, "the link refused a file part")
            return
        }
        link.dropPart()
        link.lastPartAt = now
        val progress = link.progress()
        if (running) {
            if (progress == null) {
                awaitingAck[part.id] = now
                _state.value = _state.value.copy(
                    file = FileStatus(
                        name = fileName,
                        sending = true,
                        progress = before?.total ?: 0,
                        parts = before?.total ?: 0,
                        size = before?.size ?: 0L,
                        detail = "Sending $fileName · waiting for the other phone to confirm",
                    ),
                )
            } else {
                val pct = if (progress.total > 0) progress.done * 100 / progress.total else 100
                _state.value = _state.value.copy(
                    file = FileStatus(
                        name = progress.name,
                        sending = true,
                        progress = progress.done,
                        parts = progress.total,
                        size = progress.size,
                        detail = "Sending ${progress.name} · $pct%",
                    ),
                )
            }
        }
    }

    private fun failFile(name: String, why: String) {
        if (!running) return
        _state.value = _state.value.copy(
            file = FileStatus(
                name = name,
                sending = true,
                done = true,
                failed = true,
                detail = "Could not send $name · $why",
            ),
        )
    }

    /**
     * Sends [bytes] as [name] to every linked device that is taking messages.
     *
     * Returns false only when no link took the file; the card says why in [State.file].
     * The caller reads the file and passes bytes, so this method never touches the file system.
     */
    fun shareFile(name: String, mime: String, bytes: ByteArray): Boolean {
        val targets = links.filter { it.subscribed }
        val safeName = PeerFiles.safeName(name)
        if (targets.isEmpty()) {
            _state.value = _state.value.copy(
                file = FileStatus(
                    name = safeName,
                    done = true,
                    failed = true,
                    detail = "No linked device to send the file to.",
                ),
            )
            return false
        }
        var started = 0
        var totalParts = 0
        var why = ""
        for (link in targets) {
            if (link.hasTransfer()) {
                why = "a file is still sending on this link"
                continue
            }
            when (val plan = PeerFiles.plan(safeName, mime, bytes, link.cap)) {
                is PeerFiles.Plan.Ready -> {
                    if (link.startTransfer(plan.info, plan.parts)) {
                        outgoingNames[plan.info.id] = plan.info.name
                        started++
                        totalParts = maxOf(totalParts, plan.parts.size)
                    } else {
                        why = "a file is still sending on this link"
                    }
                }
                is PeerFiles.Plan.Refused -> why = plan.why
            }
        }
        if (started == 0) {
            _state.value = _state.value.copy(
                file = FileStatus(
                    name = safeName,
                    done = true,
                    failed = true,
                    detail = "Could not send $safeName · ${why.ifBlank { "the link refused the file" }}",
                ),
            )
            return false
        }
        _state.value = _state.value.copy(
            file = FileStatus(
                name = safeName,
                sending = true,
                progress = 0,
                parts = totalParts,
                size = bytes.size.toLong(),
                detail = "Sending $safeName · 0%",
            ),
        )
        return true
    }

    private fun shortName(): String = deviceName.take(24)

    /** Handles a file header, a part, or the receiver's answer. */
    private fun takeFile(message: PeerProtocol.Message, link: PeerLink?) {
        val sender = message.name.ifBlank { message.id }.ifBlank { _state.value.peerName }
        if (sender.isNotBlank()) _state.value = _state.value.copy(peerName = sender)
        message.fileAck?.let { ack ->
            awaitingAck.remove(ack.id)
            val name = outgoingNames.remove(ack.id) ?: "file"
            _state.value = _state.value.copy(
                file = if (ack.ok) {
                    FileStatus(
                        name = name,
                        sending = true,
                        done = true,
                        detail = "Sent $name",
                    )
                } else {
                    FileStatus(
                        name = name,
                        sending = true,
                        done = true,
                        failed = true,
                        detail = "The other phone refused $name · ${ack.why.ifBlank { "transfer failed" }}",
                    )
                },
            )
            return
        }
        val fileInfo = message.fileInfo
        if (fileInfo != null) {
            if (fileInfo.id.isBlank() || fileInfo.total <= 0 || fileInfo.total > PeerFiles.MAX_PARTS ||
                fileInfo.size < 0 || fileInfo.size > PeerFiles.MAX_BYTES
            ) {
                sendFileAck(link, fileInfo.id, false, "the file header was not valid")
                return
            }
            synchronized(incomingLock) {
                incoming[fileInfo.id] = IncomingFile(fileInfo)
            }
            if (running) {
                _state.value = _state.value.copy(
                    file = FileStatus(
                        name = fileInfo.name,
                        sending = false,
                        progress = 0,
                        parts = fileInfo.total,
                        size = fileInfo.size.toLong(),
                        detail = "Receiving ${fileInfo.name} · 0%",
                    ),
                )
            }
            return
        }
        val part = message.filePart ?: return
        var header: PeerProtocol.FileInfo? = null
        var parts: List<String?> = emptyList()
        synchronized(incomingLock) {
            val entry = incoming[part.id] ?: return
            if (part.idx !in 0 until entry.info.total) return
            if (part.data.length > PeerFiles.PART_CHARS) return
            entry.touchedAt = System.currentTimeMillis()
            if (entry.parts[part.idx] == null) {
                entry.parts[part.idx] = part.data
                entry.filled++
            }
            if (entry.filled < entry.info.total) {
                if (running) {
                    val pct = entry.filled * 100 / entry.info.total
                    _state.value = _state.value.copy(
                        file = FileStatus(
                            name = entry.info.name,
                            sending = false,
                            progress = entry.filled,
                            parts = entry.info.total,
                            size = entry.info.size.toLong(),
                            detail = "Receiving ${entry.info.name} · $pct%",
                        ),
                    )
                }
                return
            }
            incoming.remove(part.id)
            header = entry.info
            parts = entry.parts.toList()
        }
        val info = header ?: return
        val receivingLink = link
        val receivingParts = parts
        fileIo.execute {
            when (val unpacked = PeerFiles.unpack(info, receivingParts)) {
                is PeerFiles.Unpack.Ok -> {
                    val saved = saveReceived(info.name, unpacked.bytes)
                    if (saved == null) {
                        if (running) {
                            _state.value = _state.value.copy(
                                file = FileStatus(
                                    name = info.name,
                                    sending = false,
                                    done = true,
                                    failed = true,
                                    detail = "Could not save ${info.name} on this phone.",
                                ),
                            )
                        }
                        sendFileAck(receivingLink, info.id, false, "the receiver could not save the file")
                    } else {
                        val received = ReceivedFile(
                            name = saved.name,
                            path = saved.absolutePath,
                            size = unpacked.bytes.size,
                            mime = info.mime.take(80),
                            from = sender,
                            at = System.currentTimeMillis(),
                        )
                        if (running) {
                            _state.value = _state.value.copy(
                                file = FileStatus(
                                    name = saved.name,
                                    sending = false,
                                    done = true,
                                    progress = info.total,
                                    parts = info.total,
                                    size = unpacked.bytes.size.toLong(),
                                    path = saved.absolutePath,
                                    detail = "Saved ${saved.name} · ${saved.absolutePath}",
                                ),
                                receivedFiles = (listOf(received) + _state.value.receivedFiles)
                                    .take(RECEIVED_KEEP),
                            )
                        }
                        sendFileAck(receivingLink, info.id, true, "")
                    }
                }
                is PeerFiles.Unpack.Refused -> {
                    if (running) {
                        _state.value = _state.value.copy(
                            file = FileStatus(
                                name = info.name,
                                sending = false,
                                done = true,
                                failed = true,
                                detail = "File ${info.name} failed · ${unpacked.why}",
                            ),
                        )
                    }
                    sendFileAck(receivingLink, info.id, false, unpacked.why)
                }
            }
        }
    }

    private fun saveReceived(rawName: String, bytes: ByteArray): File? = runCatching {
        val dir = sharedFilesDir()
        if (!dir.exists()) dir.mkdirs()
        val file = PeerFiles.uniqueFile(dir, rawName)
        val tmp = File(dir, file.name + ".part")
        tmp.writeBytes(bytes)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
        file
    }.getOrNull()

    private fun sendFileAck(link: PeerLink?, fileId: String, ok: Boolean, why: String) {
        val target = link?.takeIf { links.contains(it) } ?: return
        target.offer(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_FILE,
                id = id,
                name = shortName(),
                at = System.currentTimeMillis(),
                share = myShare(),
                fileAck = PeerProtocol.FileAck(fileId, ok, why.take(80)),
            ),
        )
    }

    private fun writeCentral(chunk: ByteArray): Boolean {
        val g = gatt ?: return false
        val characteristic = g.getService(SERVICE)?.getCharacteristic(DOWN) ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(
                    characteristic,
                    chunk,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(characteristic)
            }
        }.getOrDefault(false)
    }

    private fun notify(link: PeerLink, chunk: ByteArray): Boolean {
        val device = peripherals[link.address] ?: return false
        val s = server ?: return false
        val characteristic = s.getService(SERVICE)?.getCharacteristic(UP) ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                s.notifyCharacteristicChanged(device, characteristic, false, chunk) ==
                    BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = chunk
                @Suppress("DEPRECATION")
                s.notifyCharacteristicChanged(device, characteristic, false)
            }
        }.getOrDefault(false)
    }
}
