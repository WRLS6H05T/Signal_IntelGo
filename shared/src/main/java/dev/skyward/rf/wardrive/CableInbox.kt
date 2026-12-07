package dev.skyward.rf.wardrive

import java.io.File

/**
 * Drives a cable left for this phone.
 *
 * The peer link carries live sweeps and logged intel. A recorded drive is a file, and the only USB
 * path a handset has is a folder a host can reach, so a drive moves the way the desk already moves
 * one: [UsbExport] writes this phone's into `SignalIntelGo/wardrives` for the desk to pull, and this
 * reads a drive for this phone out of either folder a cable can fill:
 *
 * - `SignalIntelGo/incoming`, where the desk pushes one it holds;
 * - `SignalIntelGo/wardrives`, the mirror beside it, which is where a person copying a drive off the
 *   other handset puts it - it is the folder the app names and the one the desk pulls, so a copy
 *   lands beside the drives already there.
 *
 * Both hang off one tree root, so [import] takes the root and not the inbox: which tree is in use
 * is decided once, by the caller, and both folders are read from whatever it picked. The two
 * names below are the only place their layout is written down.
 *
 * A file in the delivery folder is dealt with once: the drive is imported and the file renamed, so a
 * later pass does not read it again. The mirror is read without renaming anything - the app rewrites
 * its own files there on every export - and a drive this phone already holds is skipped, which is
 * also what keeps a handset's own drive from coming back up the cable wearing someone else's name.
 *
 * Free of Android types on purpose: a JVM test drives it with a temp folder.
 */
class CableInbox(private val wardrive: WardriveEngine) {

    /**
     * What one pass found. [folder] is false when the phone has no shared storage at all, [seen]
     * is every drive file the pass read in either folder - so a pass over drives already here is
     * "nothing new", not "nothing there" - and [imported] is the ones that were new.
     */
    data class Result(val folder: Boolean, val seen: Int = 0, val imported: Int = 0)

    /**
     * Takes whatever the tree at [root], and the mirror beside its inbox, hold.
     *
     * A missing folder is made, not reported as out of reach: `incoming` is written by a host, so
     * on a handset that has never been given a drive it does not exist yet, and reading that as
     * "no folder a cable can reach" sent the operator to check a cable that was plugged in and
     * working. Only no shared storage at all - a null root, or a path that cannot be created -
     * is an unreachable handset.
     */
    fun import(root: File?): Result {
        if (root == null) return Result(folder = false)
        val dir = inboxIn(root)
        if (!dir.isDirectory) {
            runCatching { dir.mkdirs() }
            if (!dir.isDirectory) return Result(folder = false)
        }
        var imported = 0
        val delivered = jsonFiles(dir)
        for (file in delivered) {
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            if (wardrive.importSession(text, from = FROM)) imported++
            // Renamed whatever happened: a drive already held has been dealt with, and a file
            // still named as a drive would be read again on every pass for ever.
            runCatching { file.renameTo(File(file.parentFile, file.nameWithoutExtension + ".imported")) }
        }
        // The mirror is read in place: it is this phone's own export, rewritten every time a drive
        // closes, so nothing here is renamed or deleted. A drive already held costs one parse.
        val mirrored = jsonFiles(drivesIn(root))
        for (file in mirrored) {
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            if (wardrive.importSession(text, from = FROM)) imported++
        }
        return Result(folder = true, seen = delivered.size + mirrored.size, imported = imported)
    }

    /** The drive files in a folder, in a stable order; a folder that is not there holds none. */
    private fun jsonFiles(dir: File): List<File> =
        dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            .orEmpty()

    companion object {
        /** What a drive that carries no sender of its own is labelled with. */
        const val FROM = "cable"

        /** The tree the folders live in, under the phone's documents or the app's own folder. */
        const val TREE = "SignalIntelGo"

        /** The folder inside [TREE] a drive for this phone is left in. */
        const val INBOX = "incoming"

        /** The folder inside [TREE] this phone's drives are mirrored into, beside [INBOX]. */
        const val DRIVES = "wardrives"

        /** The delivery folder inside the tree at [root]. */
        fun inboxIn(root: File): File = File(root, INBOX)

        /** The mirror inside the tree at [root], which sits beside [inboxIn]. */
        fun drivesIn(root: File): File = File(root, DRIVES)
    }
}
