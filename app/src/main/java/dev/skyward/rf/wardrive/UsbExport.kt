package dev.skyward.rf.wardrive

import android.content.Context
import java.io.File

/**
 * The drives, where a cable can reach them.
 *
 * A session lives in the app's internal storage, which neither MTP nor `adb pull` can read, so every
 * drive is mirrored into a folder a cable can see the moment it is closed. That folder is the
 * phone's public `Documents/SignalIntelGo/wardrives` once file access is allowed, and the app's own
 * `Android/data/<package>/files/SignalIntelGo/wardrives` before that - see [CableStorage] for why
 * the public one is the only one a person can copy from. Nothing else is copied and nothing is
 * deleted: the file is the same JSON the peer link sends, so the desk imports it with the same
 * reader it uses for a drive that arrived over Bluetooth.
 *
 * The mirror is refreshed whenever a drive ends and once when the app starts, which is what makes a
 * cable pull work without the user having to press anything on the phone first.
 */
class UsbExport(private val context: Context, private val wardrive: WardriveEngine) {

    /** The folder a cable sees, shown in the app so the path is never a guess. */
    fun folder(): String =
        CableStorage.drives(context)?.path ?: "external storage unavailable"

    /**
     * Every folder a drive for this phone can be left in, as the card names them.
     *
     * More than one, because a drive can be in either cable tree. The grant decides which tree this
     * phone writes, but the other device fills both - the desk pushes into each - and a drive that
     * arrived in the one this phone is not writing used to sit in a folder the card never named.
     */
    fun inboxes(): List<String> =
        CableStorage.inboxes(context).map { it.path }
            .ifEmpty { listOf("external storage unavailable") }

    /**
     * Drops a drive's mirrored file.
     *
     * The mirror is read back as a drop folder, so a drive deleted from the list here must not be
     * taken off the cable again on the next pass.
     */
    fun forget(id: String) {
        // Every tree, not only the one being written: each is read back, so a copy left in the
        // other one would bring the deleted drive straight back on the next pass.
        for (root in CableStorage.roots(context)) {
            runCatching { File(CableInbox.drivesIn(root), "session_$id.json").delete() }
        }
    }

    /** Writes every drive out; returns how many files were written. */
    fun export(): Int {
        val out = CableStorage.drives(context)?.apply { mkdirs() } ?: return 0
        // The inbox is made here too: a host pushes into a folder it creates, but an operator
        // copying a drive by hand has to be able to see where it goes, and only an existing
        // folder shows up on the cable.
        runCatching { CableStorage.inbox(context)?.mkdirs() }
        var written = 0
        for (session in wardrive.sessions.value) {
            val json = wardrive.sessionJson(session.id) ?: continue
            if (runCatching { File(out, "session_${session.id}.json").writeText(json) }.isSuccess) written++
        }
        runCatching {
            File(out, "readme.txt").writeText(
                "Signal IntelGo drives, for a desk or another phone over the cable.\n" +
                    "Plug the phone in and use the desk's Setup > PULL NOW, or run:\n" +
                    "  adb pull /sdcard/Documents/SignalIntelGo\n" +
                    "Files here are the sessions as recorded; the app rewrites them after every \n" +
                    "drive. A drive for this phone goes in incoming/, or beside these, and is \n" +
                    "taken on the next launch, or with TAKE FROM CABLE on the log screen.\n",
            )
        }
        return written
    }
}
