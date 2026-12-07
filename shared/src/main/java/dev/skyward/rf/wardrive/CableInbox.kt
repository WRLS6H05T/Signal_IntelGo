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
 * The two folders are counted apart, and that is the point of [Result]: the mirror is full of this
 * phone's own drives on any handset that has recorded one, so a single "seen" total made an empty
 * `incoming` report as "no new drives" - the card saying the other device's drives were already
 * here when not one of them had arrived. And a file that cannot be taken is left where it is rather
 * than renamed away: a pass that cannot read a drive must not be the reason it is never read.
 *
 * Free of Android types on purpose: a JVM test drives it with a temp folder.
 */
class CableInbox(private val wardrive: WardriveEngine) {

    /**
     * What one pass found, counted per folder because the two mean different things.
     *
     * [folder] is false when the phone has no shared storage at all. [waiting] is what the delivery
     * folder held, [taken] the drives out of it this pass, [kept] the files there for a drive this
     * phone already holds, and [failed] the files that were not taken and are still sitting there -
     * an unreadable file, or a write the store refused. [mirrored] is the drive files read out of
     * the mirror beside it, which is this phone's own export and which no caller may mistake for
     * something the cable delivered.
     */
    data class Result(
        val folder: Boolean,
        val waiting: Int = 0,
        val taken: Int = 0,
        val kept: Int = 0,
        val failed: Int = 0,
        val mirrored: Int = 0,
    )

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
        var taken = 0
        var kept = 0
        var failed = 0
        val delivered = jsonFiles(dir)
        for (file in delivered) {
            when (handle(file)) {
                // Dealt with: renamed so a later pass does not read it again. A drive already held
                // counts - it is here, and a file still named as a drive would be read for ever.
                WardriveEngine.Import.TAKEN -> {
                    taken++
                    dealt(file)
                }
                WardriveEngine.Import.HELD -> {
                    kept++
                    dealt(file)
                }
                // Left exactly where it is. This is the file the card has to talk about: renaming
                // it on the way past left nothing to show and nothing left to take.
                WardriveEngine.Import.FAILED -> failed++
            }
        }
        // The mirror is read in place: it is this phone's own export, rewritten every time a drive
        // closes, so nothing here is renamed or deleted. A drive already held costs one parse - and
        // a drive copied in beside the exported ones is taken, so its result counts like any other.
        val mirrored = jsonFiles(drivesIn(root))
        for (file in mirrored) {
            if (handle(file) == WardriveEngine.Import.TAKEN) taken++
        }
        return Result(
            folder = true,
            waiting = delivered.size,
            taken = taken,
            kept = kept,
            failed = failed,
            mirrored = mirrored.size,
        )
    }

    /** One file through the store, with an unreadable file answered rather than skipped. */
    private fun handle(file: File): WardriveEngine.Import {
        val text = runCatching { file.readText() }.getOrNull() ?: return WardriveEngine.Import.FAILED
        return wardrive.importSession(text, from = FROM)
    }

    /** Marks a delivery file as handled, under a name no pass reads. */
    private fun dealt(file: File) {
        runCatching { file.renameTo(File(file.parentFile, file.nameWithoutExtension + ".imported")) }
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
