package dev.skyward.rf.wardrive

import java.io.File

/**
 * Drives a cable left for this phone.
 *
 * The peer link carries live sweeps and logged intel. A recorded drive is a file, and the only USB
 * path a handset has is a folder a host can reach, so a drive moves the way the desk already moves
 * one: [UsbExport] writes this phone's into `SignalIntelGo/wardrives` for the desk to pull, and this
 * reads a drive for this phone out of every folder a cable can fill:
 *
 * - `SignalIntelGo/incoming`, where the desk pushes one it holds;
 * - `SignalIntelGo/wardrives`, the mirror beside it, which is where a person copying a drive off the
 *   other handset puts it - it is the folder the app names and the one the desk pulls, so a copy
 *   lands beside the drives already there;
 * - the tree's own root, where a drive dropped straight onto `SignalIntelGo` lands;
 * - `SignalIntelGo/SignalIntelGo/...`, which is what the other handset's whole tree becomes when it
 *   is pasted into the folder this card names.
 *
 * Those names are the only place the layout is written down.
 *
 * A file in a delivery folder is dealt with once: the drive is imported and the file renamed, so a
 * later pass does not read it again. The mirror is read without renaming anything - the app rewrites
 * its own files there on every export - and a drive this phone already holds is skipped, which is
 * also what keeps a handset's own drive from coming back up the cable wearing someone else's name.
 * A file that is not dealt with is named for what stopped it ([WardriveEngine.Import.text]) and left
 * where it is, so [aside] can move it out of the way once the operator has seen why.
 *
 * The two folders are counted apart, and that is the point of [Result]: the mirror is full of this
 * phone's own drives on any handset that has recorded one, so a single "seen" total made an empty
 * `incoming` report as "no new drives" - the card saying the other device's drives were already
 * here when not one of them had arrived. And a file that cannot be taken is left where it is rather
 * than renamed away: a pass that cannot read a drive must not be the reason it is never read. The
 * same file fails on every pass, though, so the reason is kept ([Result.notTaken]) and the card can
 * move it aside in one press instead of reporting it for ever.
 *
 * More than one tree is read, and that is the other half of the same report. Which tree is written
 * depends on the All-files grant - `Documents/SignalIntelGo` once it is given, the app's own folder
 * before - so a pass over the tree of the moment left a drive in the other one where nothing would
 * ever look at it again: the desk filled the public folder while the handset had no grant, the grant
 * was then given, and the app went on reading only the public folder it had never filled. [import]
 * therefore takes every root the caller offers, and reads each one it can actually reach.
 *
 * Free of Android types on purpose: a JVM test drives it with a temp folder.
 */
class CableInbox(
    private val wardrive: WardriveEngine,
    /**
     * How a file becomes text, and null when its bytes cannot be read.
     *
     * A seam rather than a bare `readText`: "could not be read" is one of the answers the card has
     * to give, and a temp folder cannot produce an unreadable file on every platform a test runs on.
     */
    private val read: (File) -> String? = { runCatching { it.readText() }.getOrNull() },
) {

    /**
     * What one pass found, counted per folder because the two mean different things.
     *
     * [folder] is false when no tree at all could be reached. [waiting] is what the delivery folders
     * held, [taken] the drives out of them this pass, [kept] the files there for a drive this phone
     * already holds, and [failed] the files that were not taken and are still sitting there - an
     * unreadable file, a file that is not a drive, one from a newer build, or a write the store
     * refused - each named with its reason in [notTaken]. [mirrored] is the drive files read out of
     * the mirrors, which are this phone's own export and which no caller may mistake for something
     * the cable delivered.
     */
    data class Result(
        val folder: Boolean,
        val waiting: Int = 0,
        val taken: Int = 0,
        val kept: Int = 0,
        val failed: Int = 0,
        val mirrored: Int = 0,
        /** The files [failed] counts, each with the reason the card prints. */
        val notTaken: List<NotTaken> = emptyList(),
    )

    /** A delivery file that was left in the folder, and what stopped it being taken. */
    data class NotTaken(val file: File, val reason: WardriveEngine.Import)

    /**
     * Takes whatever the tree at [root] holds.
     *
     * Kept for the caller that has one tree in hand; the app itself hands over every tree it can
     * reach, because the folder a drive was left in is not always the one being written.
     */
    fun import(root: File?): Result = import(if (root == null) emptyList() else listOf(root))

    /**
     * Takes whatever each tree in [roots] holds, skipping the ones this handset cannot reach.
     *
     * A missing folder is made, not reported as out of reach: `incoming` is written by a host, so on
     * a handset that has never been given a drive it does not exist yet, and reading that as "no
     * folder a cable can reach" sent the operator to check a cable that was plugged in and working.
     * A tree that cannot be made at all - the public one before the grant, a path blocked by a file
     * - is passed over and the next one tried. Only when none of them answers is the handset
     * reported as having nowhere for a cable to put a drive.
     */
    fun import(roots: List<File?>): Result {
        val trees = roots.filterNotNull().distinctBy { it.absolutePath }
        if (trees.isEmpty()) return Result(folder = false)
        var reachable = 0
        var waiting = 0
        var taken = 0
        var kept = 0
        var failed = 0
        var mirrored = 0
        val notTaken = ArrayList<NotTaken>()
        // One file, one read: two roots can name the same folder - the public tree under two
        // spellings, or a root inside another - and a drive counted twice is the card lying again.
        val seen = HashSet<String>()
        for (root in trees) {
            val dir = inboxIn(root)
            if (!dir.isDirectory) {
                runCatching { dir.mkdirs() }
                if (!dir.isDirectory) continue
            }
            reachable++
            // Delivery: the folder a host fills, the tree's own root where a person drops a drive
            // onto the folder the card names, and a whole tree copied in from the other handset,
            // which lands one level inside this one.
            val delivered = jsonFiles(dir) + jsonFiles(root) + jsonFiles(inboxIn(File(root, TREE)))
            for (file in delivered) {
                if (!seen.add(key(file))) continue
                waiting++
                when (val answer = handle(file)) {
                    // Dealt with: renamed so a later pass does not read it again. A drive already
                    // held counts - it is here, and a file still named as a drive would be read
                    // for ever.
                    WardriveEngine.Import.TAKEN -> {
                        taken++
                        dealt(file)
                    }
                    WardriveEngine.Import.HELD -> {
                        kept++
                        dealt(file)
                    }
                    // Left exactly where it is, with the reason kept: renaming it on the way past
                    // left nothing to show and nothing left to take, and a bare count could not
                    // tell an unreadable file from a drive this build is too old to read.
                    else -> {
                        failed++
                        notTaken += NotTaken(file, answer)
                    }
                }
            }
            // The mirrors are read in place: they are this phone's own export, rewritten every time
            // a drive closes, so nothing here is renamed or deleted. A drive already held costs one
            // parse - and a drive copied in beside the exported ones is taken, so its result counts
            // like any other.
            val beside = jsonFiles(drivesIn(root)) + jsonFiles(drivesIn(File(root, TREE)))
            for (file in beside) {
                if (!seen.add(key(file))) continue
                mirrored++
                if (handle(file) == WardriveEngine.Import.TAKEN) taken++
            }
        }
        return Result(
            folder = reachable > 0,
            waiting = waiting,
            taken = taken,
            kept = kept,
            failed = failed,
            mirrored = mirrored,
            notTaken = notTaken,
        )
    }

    /** One file through the store, with an unreadable file answered rather than skipped. */
    private fun handle(file: File): WardriveEngine.Import {
        val text = read(file) ?: return WardriveEngine.Import.UNREADABLE
        return wardrive.importSession(text, from = FROM)
    }

    /** Marks a delivery file as handled, under a name no pass reads. */
    private fun dealt(file: File) {
        runCatching { file.renameTo(File(file.parentFile, file.nameWithoutExtension + ".imported")) }
    }

    /**
     * Moves a file that could not be taken out of the way, so it stops being reported.
     *
     * `<name>.aside` is a name no pass reads, and nothing is deleted: a drive from a newer build, or
     * one the operator wants to look at, is still on the phone, in the folder, under a name that says
     * what became of it. Answers whether the file is now out of the reader's sight.
     */
    fun aside(file: File): Boolean =
        runCatching { file.renameTo(File(file.parentFile, file.nameWithoutExtension + ASIDE)) }
            .getOrDefault(false)

    /** What one file is on disk, so the same drive seen through two roots is counted once. */
    private fun key(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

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

        /** What a file that could not be taken is renamed to, so no pass reads it again. */
        const val ASIDE = ".aside"

        /** The delivery folder inside the tree at [root]. */
        fun inboxIn(root: File): File = File(root, INBOX)

        /** The mirror inside the tree at [root], which sits beside [inboxIn]. */
        fun drivesIn(root: File): File = File(root, DRIVES)
    }
}
