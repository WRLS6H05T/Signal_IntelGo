package dev.skyward.rf.desktop.wardrive

import dev.skyward.rf.desktop.wardrive.DeskDrives
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Drives pulled off a phone that is plugged in.
 *
 * The phone keeps its sessions in internal storage, which a cable cannot see, so it mirrors them to
 * a folder a cable can read: its public `Documents/SignalIntelGo/wardrives` once file access has
 * been allowed on the handset, and its own `Android/data/<package>/files/SignalIntelGo/wardrives`
 * before that. Both are pulled, because which one holds the drives depends on that grant.
 *
 * On Windows neither folder is a drive letter (MTP is a shell namespace, not a filesystem), so the
 * pull goes through `adb`, which is the one USB path a JVM can read. When the SDK is not installed
 * the same folders are still looked for on any mounted drive, which covers a phone left in USB
 * storage mode and any card that was copied off one.
 *
 * The same cable carries the rest of what the phone keeps. Its signal log, the intel it has logged
 * and its settings sit beside the sessions in `.../files/data`, so a pull takes those too and the
 * desk can list the networks the handset heard, not only the drives it recorded. See [PhoneData].
 *
 * Importing is idempotent: each session is written under its own id, so pulling twice leaves one
 * file per drive rather than duplicates.
 *
 * What the phone says is repeated back rather than smoothed over. A handset whose USB debugging
 * prompt was never accepted reports `unauthorized`, and adb's own line is what names a permission
 * problem, so the card can say "accept the prompt on the handset" instead of "no phone attached" -
 * which is what sent the operator looking at the cable.
 */
class UsbImport(
    private val drives: DeskDrives,
    home: File,
    /** The phone's signal log, logged intel and settings, kept beside its drives. */
    val phone: PhoneData = PhoneData(home),
) {

    /** Where a pull is staged: a phone that vanishes mid-copy must not leave part-files behind. */
    private val scratch = File(home, "usb-pull")

    /** What the phone's files looked like last time, so an unchanged tree is not copied again. */
    private var lastPhonePrint = ""

    /** Drives already handed to a serial's folder, so a poll pushes only new ones. */
    private val pushed = HashMap<String, MutableSet<String>>()

    /** What the Setup pane shows: whether a cable path exists, and what it last did. */
    data class State(
        val adb: String = "",
        val devices: Int = 0,
        val imported: Int = 0,
        /** How many drives this pass handed to the phone's cable folders. */
        val pushed: Int = 0,
        val note: String = "no phone attached",
        val at: Long = 0L,
        /** What the phone's own tree held, as of this pull. */
        val phone: PhoneData.Summary = PhoneData.Summary(),
    )

    /** One line of `adb devices`: the serial, and the state adb reports for it. */
    data class Device(val serial: String, val state: String)

    private companion object {
        const val PACKAGE = "dev.skyward.rf"

        /** The phone's external folder: `data/` is its own tree, `SignalIntelGo/` its mirror. */
        const val REMOTE = "/sdcard/Android/data/$PACKAGE/files"

        /**
         * The public tree the phone writes to once file access is allowed. Android 11 hides
         * [REMOTE] from MTP and refuses a push into it on many handsets, so this is the folder a
         * cable can always reach, and the one the phone reads back.
         */
        const val PUBLIC = "/sdcard/Documents/SignalIntelGo"

        const val TIMEOUT_S = 25L

        /**
         * What a pull asks for, as remote path to the path it lands under in [scratch].
         *
         * Asked for one item at a time rather than pulling `files/` whole: the same tree holds
         * sub-GHz captures, KML exports and the SDR library, which are megabytes and belong to the
         * phone, not to a poll that runs every fifteen seconds while it is plugged in.
         */
        val WANTED = listOf(
            "$REMOTE/data/wardrives" to "data/wardrives",
            "$REMOTE/data/signals" to "data/signals",
            "$REMOTE/data/logged" to "data/logged",
            "$REMOTE/data/settings_v1.json" to "data/settings_v1.json",
            "$REMOTE/SignalIntelGo/wardrives" to "SignalIntelGo/wardrives",
            "$PUBLIC/wardrives" to "Documents/SignalIntelGo/wardrives",
        )

        /** The states `adb devices` prints after the serial; anything else is a notice line. */
        val STATES = setOf(
            "device", "unauthorized", "offline", "recovery", "bootloader", "sideload", "rescue", "no",
        )
    }

    /** The adb binary: the SDK's copy first, then whatever PATH offers. */
    fun adb(): File? {
        // The SDK ships a Windows exe and a bare binary everywhere else, and a desk packaged for
        // a Mac or a Linux box was told "no adb on this machine" with adb sitting on PATH.
        val exe = if (System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) {
            "adb.exe"
        } else {
            "adb"
        }
        val home = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        val candidates = buildList {
            if (!home.isNullOrBlank()) {
                add(File(home, "platform-tools/$exe"))
                add(File(home, "$exe"))
            }
            val local = System.getenv("LOCALAPPDATA")
            if (!local.isNullOrBlank()) add(File(local, "Android/Sdk/platform-tools/$exe"))
        }
        candidates.firstOrNull { it.isFile }?.let { return it }
        val onPath = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .filter { it.isNotBlank() }
            .map { File(it, exe) }
            .firstOrNull { it.isFile }
        return onPath
    }

    /**
     * Copies one folder of session files in, wherever it came from.
     *
     * Looks in `wardrives/` first and then the folder itself, because a phone's export and a
     * hand-copied directory do not lay the files out the same way.
     */
    fun importFolder(folder: File, from: String = "phone via USB"): Int {
        if (!folder.isDirectory) return 0
        val files = buildList {
            val inner = File(folder, "wardrives")
            addAll((if (inner.isDirectory) inner else folder).listFiles { f -> f.isFile && f.name.endsWith(".json") }?.toList().orEmpty())
        }
        var imported = 0
        for (file in files) {
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            if (drives.save(text, from) != null) imported++
        }
        return imported
    }

    /**
     * Parses `adb devices`.
     *
     * The state is kept rather than filtered away on the spot: a phone that is plugged in but has
     * never had its debugging prompt accepted says `unauthorized`, and calling that "no phone
     * attached" is a lie the operator cannot act on.
     */
    fun parseDevices(out: String): List<Device> = out.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
        .mapNotNull { line ->
            val parts = line.split(Regex("\\s+"))
            val state = parts.firstOrNull { it in STATES } ?: return@mapNotNull null
            Device(parts.first(), state)
        }
        .toList()

    /** Every device adb admits to, whatever state it is in. */
    fun deviceStates(adb: File): List<Device> = parseDevices(run(adb, "devices").orEmpty())

    /** `adb devices -l`, counting only devices that are actually ready. */
    fun devices(adb: File): List<String> =
        deviceStates(adb).filter { it.state == "device" }.map { it.serial }

    /** One pass: find a device, pull its export folder into a scrape directory, import it. */
    fun pull(adb: File): State {
        val seen = deviceStates(adb)
        val serials = seen.filter { it.state == "device" }.map { it.serial }
        if (serials.isEmpty()) {
            return State(adb = adb.path, devices = 0, note = whyNoDevice(seen))
        }
        val before = drives.list().map { it.id }.toSet()
        var complaint = ""
        var arrived = 0
        var pushedToPhone = 0
        var pulledPhone: PhoneData.Summary? = null
        for (serial in serials) {
            // Every pull starts from an empty scrape folder. A file left by the last attempt
            // would otherwise be imported again and counted as if it had just been pulled, which
            // is what made "imported 12 drive(s)" appear every fifteen seconds for ever.
            scratch.deleteRecursively()
            scratch.mkdirs()
            // Each item lands under the same relative path it has on the phone, so the pulled
            // folder is a small `data` tree the shared readers can open as-is.
            for ((remote, local) in WANTED) {
                val into = File(scratch, local.substringBeforeLast('/')).apply { mkdirs() }
                val out = run(adb, "-s", serial, "pull", remote, into.path)
                when {
                    File(scratch, local).exists() -> arrived++
                    out == null -> if (complaint.isBlank()) complaint = "adb did not answer · replug the phone"
                    // A folder the phone has not written yet is normal; adb's words are kept in
                    // case nothing at all arrives, which is the case that needs explaining.
                    complaint.isBlank() -> complaint = complaintOf(out)
                }
            }
            // The sessions: the public tree the phone writes once file access is allowed, then its
            // own tree, then the mirror an older build wrote, so every layout imports.
            importFolder(File(scratch, "Documents/SignalIntelGo/wardrives"))
            importFolder(File(scratch, "data/wardrives"))
            importFolder(File(scratch, "SignalIntelGo/wardrives"))
            pushedToPhone += pushDrives(adb, serial)
            // Everything else it keeps: its signal log, its logged intel and its settings.
            // Only when it has actually changed - this poll runs every fifteen seconds, and
            // deleting and re-copying the whole tree each pass is disk churn for nothing.
            val pulled = File(scratch, "data")
            val print = fingerprint(pulled)
            if (print != lastPhonePrint) {
                phone.adopt(pulled)?.let {
                    pulledPhone = it
                    lastPhonePrint = print
                }
            }
        }
        val after = drives.list()
        val added = after.count { it.id !in before }
        val phones = pulledPhone ?: phone.summary
        val phoneNote = if (phones.any) {
            " · phone: ${phones.signals} signals, ${phones.entities} logged" +
                if (phones.settings) ", settings" else ""
        } else {
            ""
        }
        val pushedNote = if (pushedToPhone > 0) " · pushed $pushedToPhone drive(s) to the phone" else ""
        return State(
            adb = adb.path,
            devices = serials.size,
            imported = added,
            pushed = pushedToPhone,
            phone = phones,
            note = when {
                arrived == 0 && complaint.isNotBlank() -> complaint
                added > 0 -> "imported $added new drive(s) · ${after.size} on the desk$phoneNote$pushedNote"
                phones.any -> "${after.size} drive(s) · phone data up to date$phoneNote$pushedNote"
                else -> "${after.size} drive(s) on the desk · nothing new$pushedNote"
            },
            at = System.currentTimeMillis(),
        )
    }

    /**
     * Puts every drive this desk holds into [serial]'s cable folders.
     *
     * This is the other direction of the same cable, and the whole of file sharing between two
     * handset: there is no link a phone can hold to another phone, but both can be plugged into
     * a host, and the host is this desk. A drive that arrived from one handset is therefore
     * pushed into the next one's inbox, where that handset imports it on its next launch or on
     * TAKE FROM CABLE.
     *
     * Two folders are filled, and the count of what went in is returned so the pane can say it:
     * the public `Documents/SignalIntelGo/incoming` below the phone's documents, which adb can
     * always write and the phone reads once file access is allowed, and the app's own inbox, which
     * is the fallback for a handset that has not been granted it.
     *
     * Only drives a folder has not already been given are pushed: the poll runs every fifteen
     * seconds, and re-sending the whole library each pass is a file rewritten on the phone for
     * nothing. A handset keeps the drives it already has, so a phone's own drive coming back to it
     * costs a copy. It is renamed there and never imported twice.
     */
    private fun pushDrives(adb: File, serial: String): Int {
        var sent = 0
        for (folder in listOf("$PUBLIC/incoming", "$REMOTE/SignalIntelGo/incoming")) {
            val done = pushed.getOrPut("$serial|$folder") { HashSet() }
            val fresh = drives.list().filter { it.id !in done }
            if (fresh.isEmpty()) continue
            // adb prints a refused mkdir as a line of its own and still exits zero, so the words
            // are what says the folder is really there rather than the process succeeding.
            val made = run(adb, "-s", serial, "shell", "mkdir", "-p", folder)
            if (made == null || made.contains("denied", ignoreCase = true) ||
                made.contains("error", ignoreCase = true)
            ) {
                continue
            }
            for (row in fresh) {
                val file = drives.pathOf(row.id) ?: continue
                val out = run(adb, "-s", serial, "push", file.path, "$folder/desk_${row.id}.json")
                // adb answers a failed push with its reason on stdout, so the words are what
                // decides: marking a refusal as done would leave the drive never sent.
                if (out != null && !out.contains("error", ignoreCase = true)) {
                    done.add(row.id)
                    if (folder.startsWith(PUBLIC)) sent++
                }
            }
        }
        return sent
    }

    /**
     * A cheap fingerprint of what [PhoneData] would adopt: names and sizes, no parsing.
     *
     * Enough to tell "the phone has logged nothing since the last pass" from "there is more here",
     * which is the only question the poll needs answered before it copies the table again. The
     * sessions are not part of it: they are imported on every pass from their own folder.
     */
    private fun fingerprint(root: File): String = PhoneData.ITEMS.joinToString(";") { item ->
        val file = File(root, item)
        when {
            file.isFile -> "$item:${file.length()}"
            file.isDirectory -> file.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.path }
                .joinToString(",") { "${it.name}:${it.length()}" }
            else -> "$item:-"
        }
    }

    /** Why a plugged-in phone is not usable, in the words the operator can act on. */
    private fun whyNoDevice(seen: List<Device>): String = when {
        seen.isEmpty() -> "no phone attached"
        seen.any { it.state == "unauthorized" } ->
            "phone attached · accept the USB debugging prompt on the handset"
        seen.any { it.state == "offline" } -> "phone attached but offline · replug the cable"
        seen.any { it.state == "no" } -> "phone attached but not permitted · add it to udev/plugdev"
        else -> "phone attached as " + seen.joinToString(", ") { "${it.serial} ${it.state}" }
    }

    /** adb's last line, which is its reason. */
    internal fun complaintOf(out: String): String =
        out.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            ?.removePrefix("adb: ")
            ?.take(140)
            ?: "adb gave no reason"

    /**
     * Runs adb and returns what it printed.
     *
     * The output is drained on its own thread: reading the stream to the end blocks until the
     * process exits, so the timeout waiting behind it could never fire. A device that went away
     * mid-pull, or adb waiting on a handset that never answers, held the pull coroutine for ever
     * and the USB card simply stopped updating.
     */
    private fun run(adb: File, vararg args: String): String? {
        val process = runCatching {
            ProcessBuilder(adb.path, *args).redirectErrorStream(true).start()
        }.getOrNull() ?: return null
        val text = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(text) { text.append(line).append('\n') }
                }
            }
        }.apply {
            isDaemon = true
            name = "adb-reader"
        }
        runCatching { reader.start() }
        val finished = runCatching { process.waitFor(TIMEOUT_S, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            runCatching { reader.interrupt() }
            return null
        }
        runCatching { reader.join(2_000) }
        return synchronized(text) { text.toString() }
    }
}
