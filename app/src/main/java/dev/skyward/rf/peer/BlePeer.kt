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
 * its own send side ([PeerLink]) - its own queue, its own negotiated MTU, its own drive transfer -
 * because the two ends of a chain do not negotiate the same MTU and one link's stalls used to
 * cancel the other's transfer.
 *
 * While linked, each side keeps scanning Wi-Fi and BLE with the app's normal scanners and sends
 * what it holds every few seconds. So the link is a second radio, not a replacement: a device
 * paired with another still wardrives on its own, and each side ends up with both sets of
 * observations.
 *
 * What crosses the link is data and only data: observations, fixes, board intel, logged entities
 * and recorded drives, plus the bare facts a card needs to describe the other device. No command
 * travels, so neither side can start, stop, reconfigure or speak for the other, and no role is
 * handed out - each screen shows what its own user chose.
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

        /** How long one drive part may wait before the next is queued, so a sweep gets a turn. */
        private const val PART_GAP_MS = 150L

        /** How often the far end's service table is re-read before the link is called one-way. */
        private const val DISCOVER_TRIES = 3

        /** How often the drive list is offered again, so a lost one heals by itself. */
        private const val LIST_MS = 15_000L

        /** How long a requested drive may stay silent before the fetch is called off. */
        private const val FETCH_GAP_MS = 20_000L

        /** Board intel is the smaller half of a snapshot: the cable holds one board, not a city. */
        private const val BOARD_ITEMS = 10

        /** Logged entities per snapshot: a sample of the table, newest first. */
        private const val ENTITY_ITEMS = 8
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
        /**
         * Whether the other device has said what drives it has, even when that is none of them.
         *
         * A card that cannot tell an empty list from no answer shows "Nothing offered yet" for
         * both, so a peer with nothing to fetch reads as a peer whose button did not work.
         */
        val peerDrivesKnown: Boolean = false,
        /** Whether this phone has asked the other one for its list and is waiting on an answer. */
        val peerListAsked: Boolean = false,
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

    /** The drives this phone can offer, and the JSON behind one id. */
    @Volatile
    var logProvider: (() -> List<PeerProtocol.LogInfo>)? = null

    @Volatile
    var logSource: ((String) -> String?)? = null

    /** The other device's list, and a drive it has finished sending. */
    @Volatile
    var onPeerLogs: ((List<PeerProtocol.LogInfo>) -> Unit)? = null

    /** Called with a whole drive and the device it came from; true when it was kept. */
    @Volatile
    var onPeerLog: ((String, String) -> Boolean)? = null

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

    /** The slices of a drive arriving, keyed by drive id. */
    private val inParts = HashMap<String, HashMap<Int, String>>()

    private val inTotals = HashMap<String, Int>()

    /** Which link offered each recorded drive, so a fetch is asked where the file is. */
    private val offers = PeerOffers()

    /** The drive this phone asked for, and when: a request nothing answers gets said, not hung. */
    @Volatile
    private var awaiting = ""

    /**
     * When this drive last made progress: the request going out, or a slice arriving.
     *
     * The clock a fetch dies on. It used to be the moment the request was made, so a transfer
     * that stopped halfway was the one thing this phone had no sentence for: the first slice
     * ended the wait, the slices after it stopped, and the card said "fetching" for as long as
     * the link held.
     */
    @Volatile
    private var awaitingHeardAt = 0L

    /** When the request for [awaiting] last went out, so a lost one is asked again. */
    @Volatile
    private var awaitingAskedAt = 0L

    /**
     * Reassembly for a frame whose link is not known - a write from an address that has already
     * gone. Every open link keeps its own ([PeerLink.assembler]); one for the whole phone mixed
     * two links' frame ids, which are the same numbers on both.
     */
    private val orphanFrames = PeerFrames.Assembler()

    /** Guards the receive-side maps; each link guards its own queues. */
    private val lock = Any()

    @Volatile
    private var ticker: ScheduledExecutorService? = null

    private var server: BluetoothGattServer? = null

    @Volatile
    private var gatt: BluetoothGatt? = null

    /** Service-table reads per link address, so a table read too early is read again. */
    private val discoverTries = ConcurrentHashMap<String, Int>()

    /** When each link last had this phone's drive list offered on it. */
    private val lastListAt = ConcurrentHashMap<String, Long>()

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
                // either direction, and a drive that was asked for was neither sent nor refused.
                // Caught, the next tick carries on and the card says the loop tripped.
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
        synchronized(lock) {
            inParts.clear()
            inTotals.clear()
        }
        orphanFrames.reset()
        onPeerLogs?.invoke(emptyList())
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
                val link = linkFor(address) ?: PeerLink(address, central = false).also {
                    it.name = runCatching { device?.name }.getOrNull().orEmpty()
                    links.add(it)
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
                sendLogList(link)
            } else {
                val link = linkFor(address)
                if (link != null && !link.central) {
                    links.remove(link)
                    peripherals.remove(address)
                }
                offers.dropped(address)
                discoverTries.remove(address)
                listTries.remove(address)
                // Only this link's queues. Clearing every queue here cancelled a drive transfer
                // that was still running on the other link, which then waited for slices that
                // would never arrive.
                link?.clear()
                if (links.isEmpty()) forgetPeer() else _state.value = _state.value.copy(links = links.size, peerName = linkName())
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
                val link = linkFor(address) ?: PeerLink(address, central = false).also { links.add(it) }
                // Per link. One slot meant the desk's subscription silenced the phone that had
                // subscribed first, while both apps still reported a live link.
                link.subscribed = mode != 0
                if (mode != 0) sendLogList(link)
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
                // The list is not offered from here. A central has not read the service table
                // yet, so every frame of it would be a write this phone cannot even issue: the
                // queue was emptied by the refusal streak a second later, after the card had
                // already said "offering 3 drives to the other device". It goes out when the far
                // end takes the subscription, which is the first moment it can actually leave.
            } else {
                runCatching { g?.close() }
                gatt = null
                val link = address?.let { linkFor(it) }?.takeIf { it.central }
                if (link != null) {
                    links.remove(link)
                    link.clear()
                }
                address?.let { offers.dropped(it) }
                address?.let { discoverTries.remove(it) }
                address?.let { listTries.remove(it) }
                if (links.isEmpty()) forgetPeer() else _state.value = _state.value.copy(links = links.size, peerName = linkName())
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
                // messages never did - while both cards said "linked". A drive asked for on that
                // link was never heard, and OFFER MINE on it never arrived: both read as a peer
                // that would not send. Read the table again, then say the link is one-way.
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
         * own writes keep crossing. That card shows FETCH for the peer's drives while the peer's
         * card offers nothing back: one direction of the link exists and the other never does.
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
                // The far end took the subscription, which it can only do on a service table it
                // has published: the link carries both ways now, so this is where this phone's
                // drive list belongs. Offered before this point it was queued into a link no
                // tick could write to, and dropped before it ever left.
                linkFor(address)?.let { sendLogList(it) }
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
     * The link the cards and the drive list are about.
     *
     * The UI still describes one other device; with two links it describes the one this phone
     * dialled, or the first that connected. A fetch does not ask it: it asks the link that
     * offered the drive ([PeerOffers]), because the two are not always the same device.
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
            peerDrivesKnown = false,
            peerListAsked = false,
            peerBoardWifi = 0,
            peerBoardBle = 0,
            peerRecording = false,
            detail = if (running) "waiting for the other device" else "off",
        )
        onPeerLogs?.invoke(emptyList())
        awaiting = ""
        listTries.clear()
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
        if (decoded.offers || decoded.logs.isNotEmpty()) {
            // Remembered per drive, not per phone: the list on screen is whichever device
            // offered last, and a fetch has to be asked on the link that actually has the file.
            // An empty list is an answer and is handled as one: it clears the drives that device
            // no longer has, and lets the card say the peer has nothing rather than that it has
            // said nothing. Skipping it is why a phone set to share with a friend looked like a
            // peer that would not answer.
            link?.let { offers.offered(it.address, decoded.logs.map { info -> info.id }) }
            _state.value = _state.value.copy(peerDrivesKnown = true)
            onPeerLogs?.invoke(decoded.logs)
        }
        if (decoded.boardWifi.isNotEmpty() || decoded.boardBle.isNotEmpty()) {
            onPeerBoard?.invoke(decoded.boardWifi, decoded.boardBle)
        }
        if (decoded.entities.isNotEmpty()) onPeerEntities?.invoke(decoded.entities)
        // A request is answered on the link it came in on, not broadcast: two centrals each hold
        // their own queue, and a drive the desk asked for must not be written to the phone.
        if (decoded.wantList) link?.let { sendLogList(it) } ?: sendLogList()
        if (decoded.want.isNotBlank()) {
            // Packing a drive reads a whole session off disk and gzips it. Doing that on the
            // GATT callback thread stalls the very link the drive is about to cross.
            val wanted = decoded.want
            val target = link ?: primary()
            val worker = ticker
            val send = {
                if (target != null) {
                    startSending(wanted, target)
                } else {
                    // The request came in on a link that is already gone, so there is nothing to
                    // answer on. Nothing is said to a link that is not there; the next request
                    // comes down the next link, and the asking card asks again on its own clock.
                    Unit
                }
            }
            if (worker != null) {
                worker.execute { send() }
            } else {
                send()
            }
        }
        decoded.part?.let { takePart(it) }
        if (decoded.refuse.isNotBlank()) {
            // Why that drive is not coming, in the words both cards show. Without this the asking
            // phone waited out its twenty seconds and reported silence for an answer it had.
            if (PeerRefusal.answers(awaiting, decoded.refuse)) awaiting = ""
            if (decoded.refuseWhy.isNotBlank()) {
                _state.value = _state.value.copy(detail = decoded.refuseWhy)
            }
        }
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
        reaskIfDue()
        giveUpOnFetchIfSilent()
        val now = System.currentTimeMillis()
        for (link in links) {
            if (!link.subscribed) {
                // Nothing drains here: the far end never asked for notifications, so every
                // message put on this link sits in a queue no tick reads. Both cards said
                // "linked" while the link only went one way - one phone showed FETCH because
                // the other's writes crossed, and OFFER MINE on this one did nothing at all.
                if (!link.isEmpty() && PeerPace.stalled(now, link.queuedAt, PeerPace.STUCK_MS)) {
                    warnOnce(link, "the other device is not taking the link's messages")
                }
                continue
            }
            if (link.idle() && now - link.lastQueuedAt >= SEND_MS) {
                link.lastQueuedAt = now
                queueSnapshot(link)
            }
            offerListIfDue(link, now)
            pushPartIfDue(link)
            drain(link)
            // The other half of the same fault: a link that has never carried anything back
            // while this phone has been writing into it. That is the phone showing FETCH while
            // the peer shows nothing, and no card said so.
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

    /**
     * Offers this phone's drive list again every so often, on an idle wire.
     *
     * The list used to go out once, when the link came up. A list lost with a queue cleared after
     * refused writes - or offered before the far end had subscribed - was gone until one of the
     * phones reconnected, so the other side had no drives to fetch and no button to press. Offered
     * again on the sweeps' own pause, a lost list heals within a few seconds by itself.
     */
    /**
     * How many times this phone has put its list on each link on the fast clock.
     *
     * Bounded, because "until the other device answers" is not something every device does: a
     * desk has no drive list of its own to offer, so it never answers. A repeat that waited for
     * that would spend the idle wire of a narrow link on a list nobody will ever reply to.
     */
    private val listTries = HashMap<String, Int>()

    private fun offerListIfDue(link: PeerLink, now: Long) {
        if (!link.idle()) return
        val last = lastListAt[link.address] ?: 0L
        // Faster until the other device has said what it has. A list is one message in a run of
        // frames and this link has no retransmit: one lost frame in a fifty-frame list leaves the
        // other card empty, and a quarter of a minute of that is a button that looks dead. A few
        // goes on that clock, then the ordinary refresh - see [PeerAsk.OFFER_TRIES].
        val answered = _state.value.peerDrivesKnown
        val tries = listTries[link.address] ?: 0
        val gap = PeerAsk.offerGap(answered = answered, tries = tries, idleMs = LIST_MS)
        if (last > 0L && now - last < gap) return
        if (!answered && tries < PeerAsk.OFFER_TRIES) listTries[link.address] = tries + 1
        sendLogList(link)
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
                // stale sweep - never a drive's slices, which end in the fetch timeout instead.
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

    /**
     * Says so when a drive this phone asked for never arrives.
     *
     * The link has no refusal of its own, so a request the other device cannot answer used to
     * leave this side saying "fetching" for ever - which reads exactly like a dead feature.
     */
    private fun giveUpOnFetchIfSilent() {
        if (awaiting.isEmpty()) return
        if (!PeerPace.fetchQuiet(System.currentTimeMillis(), awaitingHeardAt, FETCH_GAP_MS)) return
        val stopped = awaiting
        awaiting = ""
        // How far it got, so a transfer that stopped halfway is not the same sentence as one that
        // never began: the first is a link that dropped mid-file, the second a request nobody
        // answered. The slices of the half drive are dropped rather than left to be spliced into
        // the next attempt.
        val heard = synchronized(lock) {
            val slices = inParts.remove(stopped)?.size ?: 0
            val total = inTotals.remove(stopped) ?: 0
            slices to total
        }
        val detail = if (heard.first > 0) {
            "the drive stopped after ${heard.first} of ${heard.second} slices"
        } else {
            "the other device did not send that drive"
        }
        _state.value = _state.value.copy(detail = detail)
    }

    /** This phone's sharing choice, as every message it sends carries it. */
    private fun myShare(): String = shareProvider?.invoke().orEmpty()

    private fun queueSnapshot(link: PeerLink) {
        // A drive owns the link until its last slice is out: replacing the queue mid-file would
        // leave the other device holding a transfer that can never complete.
        if (link.partsPending()) return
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

    /**
     * Offers this phone's recorded drives to every linked device. Small: twelve names and counts.
     *
     * Every link, not [primary]: a phone serving a tablet and a desk offered its list to whichever
     * came up first, so the other one had nothing to fetch from.
     */
    fun sendLogList() {
        // The button's own call: the card says what went, so pressing it is never a no-op on the
        // phone it was pressed on - the list may still be refused by the other end, and that has
        // its own sentence.
        val about = primary()
        if (links.isEmpty()) {
            _state.value = _state.value.copy(detail = "no other device is linked")
            return
        }
        links.forEach { sendLogList(it, announce = it === about) }
    }

    private fun sendLogList(link: PeerLink, announce: Boolean = false) {
        if (links.isEmpty()) return
        val logs = runCatching { logProvider?.invoke() }.getOrNull() ?: return
        // Trimmed to this link's budget by the rule in :shared, and the message built there: a
        // twelve-drive list is about 1.9 kB, which the 800-byte budget of a link at the default
        // MTU refuses whole. OFFER MINE then did nothing at all, on either phone, with no line
        // anywhere saying the list had not fitted.
        val message = PeerLogList.fit(
            cap = link.cap,
            id = id,
            name = deviceName,
            share = myShare(),
            logs = logs,
            at = System.currentTimeMillis(),
        )
        lastListAt[link.address] = System.currentTimeMillis()
        if (message == null) {
            _state.value = _state.value.copy(detail = "the drive list will not fit this link")
            return
        }
        if (!link.offer(message)) {
            _state.value = _state.value.copy(detail = "the drive list will not fit this link")
            return
        }
        if (announce) {
            val n = message.logs.size
            _state.value = _state.value.copy(
                detail = if (n == 0) {
                    "this phone has no drives to offer"
                } else {
                    "offering $n drive${if (n == 1) "" else "s"} to the other device"
                },
            )
        }
    }

    /** Asks the other devices to send their lists again. */
    fun requestLogList() {
        if (links.isEmpty()) {
            // The button is on the card whether or not a link holds, so it has to answer for
            // itself instead of being a tap that does nothing at all.
            _state.value = _state.value.copy(detail = "no other device is linked")
            return
        }
        var asked = false
        links.forEach { link ->
            val queued = link.offer(
                PeerProtocol.Message(
                    kind = PeerProtocol.KIND_LOGS,
                    id = id,
                    name = deviceName,
                    at = System.currentTimeMillis(),
                    share = myShare(),
                    wantList = true,
                ),
            )
            asked = asked || queued
        }
        if (links.isNotEmpty() && !asked) {
            _state.value = _state.value.copy(detail = "could not ask for the drive list")
            return
        }
        if (asked) {
            // Said on the card, not in [detail]: an open card asks every few seconds, and the
            // detail line is where a fault or a transfer belongs, not where a repeat belongs.
            _state.value = _state.value.copy(peerListAsked = true)
        }
    }

    /**
     * Asks for one drive by id, on the link that offered it; it arrives as a run of parts.
     *
     * On the offering link, not on [primary]: with three devices the middle one shows the phone's
     * list while its first link is the desk, and the desk offers no drives and answers no request.
     * The fetch was written to a device that never had the file, and twenty seconds later this
     * card reported the other phone's silence.
     */
    fun requestLog(logId: String) {
        if (logId.isBlank()) return
        val link = offers.sourceOf(logId)?.let { linkFor(it) } ?: primary() ?: return
        val asked = link.offer(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_LOGS,
                id = id,
                name = deviceName,
                at = System.currentTimeMillis(),
                share = myShare(),
                want = logId,
            ),
        )
        if (!asked) {
            // The link refused the message, so nothing left. Arming the quiet clock would report
            // the other device's silence for a question it was never asked.
            awaiting = ""
            _state.value = _state.value.copy(detail = "could not ask for that drive")
            return
        }
        awaiting = logId
        awaitingHeardAt = System.currentTimeMillis()
        awaitingAskedAt = awaitingHeardAt
        _state.value = _state.value.copy(detail = "fetching a drive from ${_state.value.peerName}")
    }

    /**
     * Asks again for a drive that has not answered, on the link that offered it.
     *
     * One request is one message, and a message can be lost on this link - a queue cleared after
     * refused writes, a frame that never completed, a holder whose send loop had stopped. Asked
     * once, the fetch had no second chance, and the card blamed the other device for a question
     * it may never have heard. The twenty-second clock is not pushed back by these repeats, so a
     * dead fetch still ends; they only give a lost request another go. See [PeerPace.reaskDue].
     */
    private fun reaskIfDue() {
        val wanted = awaiting
        if (wanted.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!PeerPace.shouldReask(now, awaitingAskedAt, awaitingHeardAt)) return
        awaitingAskedAt = now
        val link = offers.sourceOf(wanted)?.let { linkFor(it) } ?: primary() ?: return
        link.offer(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_LOGS,
                id = id,
                name = deviceName,
                at = now,
                share = myShare(),
                want = wanted,
            ),
        )
    }

    /**
     * Packs the requested drive and queues it a slice at a time, on the link that asked.
     *
     * Every ending is a refusal with words: reading a session off disk can throw, a drive can be
     * too large for one transfer, and the link can be too narrow to frame a slice. None of those
     * used to reach the asking phone - the throw went into a bare `runCatching` - so its card
     * blamed the other device for twenty seconds of silence it had never been offered a reason
     * for. See [PeerSend].
     */
    private fun startSending(logId: String, link: PeerLink) {
        val read = runCatching { logSource?.invoke(logId) }
        if (read.isFailure) {
            refuseDrive(logId, "it could not read that drive to send", link)
            return
        }
        when (val plan = PeerSend.plan(read.getOrNull(), link.cap, myShare(), logId)) {
            is PeerSend.Plan.Refused -> refuseDrive(logId, plan.why, link)
            is PeerSend.Plan.Slices -> {
                link.startTransfer(plan.parts)
                _state.value = _state.value.copy(
                    detail = "sending a drive to ${_state.value.peerName}",
                )
            }
        }
    }

    /**
     * Tells the link that asked why a drive is not coming, and says the same on this card.
     *
     * The refusal is a message like any other, so it costs a few frames rather than a silence the
     * other end has to interpret.
     */
    private fun refuseDrive(logId: String, why: String, link: PeerLink) {
        link.offer(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_LOGS,
                id = id,
                name = deviceName,
                at = System.currentTimeMillis(),
                share = myShare(),
                refuse = logId,
                refuseWhy = why,
            ),
        )
        _state.value = _state.value.copy(detail = why)
    }

    private fun pushPartIfDue(link: PeerLink) {
        val now = System.currentTimeMillis()
        // One slice at a time, or the next is queued before the last has left: at the default
        // MTU a slice is dozens of frames, so a whole drive was queued in a fraction of the
        // time it took to send and the transfer looked like it had hung. See [PeerPace].
        val ready = PeerPace.mayPushPart(
            wireClear = link.isEmpty(),
            slicesLeft = link.partsLeft(),
            sinceLastMs = now - link.lastPartAt,
            gapMs = PART_GAP_MS,
        )
        if (!ready) return
        val next = link.peekPart() ?: return
        val queued = link.offer(
            PeerProtocol.Message(
                kind = PeerProtocol.KIND_LOGS,
                id = id,
                name = deviceName,
                at = now,
                share = myShare(),
                part = next,
            ),
        )
        if (queued) {
            link.dropPart()
        } else {
            // A slice the link will not carry ends the transfer: say so, or the other end keeps
            // waiting for a drive that has already stopped.
            link.giveUpTransfer()
            refuseDrive(next.id, "it could not send the drive over the link", link)
        }
    }

    /** Keeps the slices of a drive until the last one lands, then hands the JSON over. */
    private fun takePart(part: PeerProtocol.LogPart) {
        if (part.id.isBlank() || part.data.isEmpty()) return
        // Slices are arriving, so the request is being answered however long it takes: the clock
        // moves on, and the fetch stays open until the last slice lands. Ending the wait on the
        // first slice is what let a transfer stop halfway with the card still saying "fetching".
        if (PeerRefusal.answers(awaiting, part.id)) awaitingHeardAt = System.currentTimeMillis()
        if (part.total <= 0 || part.total > PeerLogs.MAX_PARTS || part.idx !in 0 until part.total) return
        val complete = synchronized(lock) {
            val total = inTotals[part.id]
            if (total != null && total != part.total) {
                // A newer transfer of the same drive: start over rather than splice two files.
                inParts.remove(part.id)
                inTotals.remove(part.id)
            }
            inTotals[part.id] = part.total
            val slices = inParts.getOrPut(part.id) { HashMap() }
            slices[part.idx] = part.data
            if (slices.size < part.total) return@synchronized null
            val ordered = (0 until part.total).map { slices[it] ?: return@synchronized null }
            inParts.remove(part.id)
            inTotals.remove(part.id)
            ordered
        } ?: return
        // The drive is whole, so this fetch is over whatever can be made of the bytes.
        if (PeerRefusal.answers(awaiting, part.id)) awaiting = ""
        val json = PeerLogs.unpack(complete) ?: run {
            _state.value = _state.value.copy(detail = "a drive arrived damaged")
            return
        }
        val from = _state.value.peerName.ifBlank { "peer" }
        val kept = onPeerLog?.invoke(json, from) ?: false
        _state.value = _state.value.copy(
            detail = if (kept) "received a drive from $from" else "could not read the drive from $from",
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
