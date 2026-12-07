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
 * Those names are where a drive usually is, and not the whole of it: a folder dragged across from
 * the other handset arrives one level in, and a person who opens `incoming` to paste its drives into
 * adds another, so [import] walks the tree [DEPTH] folders down instead of reading three names. A
 * drive is recognised as this phone's own by its id and not by the folder it sits in - `wardrives`
 * is exactly where a person puts a copy - so a file there this phone did not write is a delivery.
 *
 * A file in a delivery folder is dealt with once: the drive is imported and the file renamed, so a
 * later pass does not read it again. The app's own export is read without renaming anything - the app
 * rewrites its own files there on every export - and a drive this phone already holds is skipped,
 * which is also what keeps a handset's own drive from coming back up the cable wearing someone
 * else's name.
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
        /**
         * Files read outside the app's own trees.
         *
         * The trees are where a drive is meant to be left; these are everywhere else a copy lands,
         * and the ones that are drives are taken while the rest are ignored, so a JSON export is not
         * a complaint. Nothing there is renamed: a folder this app does not own is read, not tidied.
         */
        val swept: Int = 0,
        /** The files [failed] counts, each with the reason the card prints. */
        val notTaken: List<NotTaken> = emptyList(),
        /** Each tree's delivery folder, with what this pass actually found in it. */
        val looked: List<Looked> = emptyList(),
    )

    /** A delivery file that was left in the folder, and what stopped it being taken. */
    data class NotTaken(val file: File, val reason: WardriveEngine.Import)

    /**
     * One folder the pass read, and what was in it.
     *
     * The card names the folders it means to read; this is what a pass saw, so a folder holding
     * files that were not used says so instead of reading as empty. [files] is the drive files found
     * in that tree, and [listed] is false when the folder could not be opened at all.
     */
    data class Looked(val inbox: File, val files: Int, val listed: Boolean)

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
     *
     * [places] are every other spot a copy lands - a volume's top, its `Download`, a `SignalIntelGo`
     * tree inside one. They are read for drives and never written to.
     */
    fun import(roots: List<File?>, places: List<File?> = emptyList()): Result {
        val trees = roots.filterNotNull().distinctBy { it.absolutePath }
        if (trees.isEmpty()) return Result(folder = false)
        var reachable = 0
        var waiting = 0
        var taken = 0
        var kept = 0
        var failed = 0
        var mirrored = 0
        val notTaken = ArrayList<NotTaken>()
        val looked = ArrayList<Looked>()
        // One file, one read: two roots can name the same folder - the public tree under two
        // spellings, or a root inside another - and a drive counted twice is the card lying again.
        val seen = HashSet<String>()
        // The ids this phone holds, and so the only files in `wardrives` it may leave where they
        // are. Kept live: a drive taken during this pass is written back out by the export as soon
        // as it lands, and that file is this phone's own from the moment it exists.
        val ours = wardrive.sessions.value.mapTo(HashSet()) { it.id }
        for (root in trees) {
            // The tree is walked whether or not it has an inbox. A tree copied off another handset
            // can arrive with nothing but `wardrives` in it, and a volume mounted read-only cannot
            // be given an `incoming` at all - insisting on the folder first meant a tree the cable
            // had already filled was passed over because it lacked the one folder the app names.
            val dir = inboxIn(root)
            if (!dir.isDirectory) runCatching { dir.mkdirs() }
            if (!root.isDirectory) {
                looked += Looked(dir, files = 0, listed = false)
                continue
            }
            reachable++
            val unlisted = ArrayList<File>()
            val reachableFiles = walk(root, DEPTH, unlisted)
            // The tree is there and cannot be opened at all, which is not "nothing waiting".
            if (unlisted.any { it.absolutePath == root.absolutePath }) {
                looked += Looked(dir, files = 0, listed = false)
                continue
            }
            var found = 0
            for (file in reachableFiles) {
                if (!seen.add(key(file))) continue
                val text = read(file)
                if (text == null) {
                    // Opened and could not be read: counted against the folder rather than skipped,
                    // so a locked or half-copied file is not a silent nothing.
                    found++
                    failed++
                    notTaken += NotTaken(file, WardriveEngine.Import.UNREADABLE)
                    continue
                }
                val id = wardrive.sessionIdIn(text)
                // `wardrives` is this phone's own export, so a drive of ours there is read where it
                // is rather than renamed: the app rewrites those files itself, and one it renamed
                // would come straight back on the next export. Everything else is a delivery -
                // including a drive put beside the exported ones, which is where a person copying
                // one off another handset actually puts it.
                if (id != null && id in ours && file.parentFile?.name == DRIVES) {
                    mirrored++
                    if (wardrive.importSession(text, from = FROM) == WardriveEngine.Import.TAKEN) {
                        taken++
                    }
                    continue
                }
                found++
                when (val answer = wardrive.importSession(text, from = FROM)) {
                    // Dealt with: renamed so a later pass does not read it again. A drive already
                    // held counts - it is here, and a file still named as a drive would be read
                    // for ever.
                    WardriveEngine.Import.TAKEN -> {
                        taken++
                        if (id != null) ours += id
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
            waiting += found
            looked += Looked(
                dir,
                found,
                listed = dir.isDirectory && unlisted.none { it.absolutePath == dir.absolutePath },
            )
        }
        // Everything a cable left outside the app's own trees. Those trees are where a drive is
        // meant to go; a copy dragged onto the phone, pulled into `Download` or carried on a stick
        // is not, and a reader that named only those folders answered "nothing waiting" - with the
        // other device's drive one folder away. Nothing here is renamed or written: a folder this
        // app does not own is read for a drive and left as it was found, and a file that is not a
        // drive is not a refusal either, because this reaches every JSON the phone kept.
        var swept = 0
        for (place in places.filterNotNull().distinctBy { it.absolutePath }) {
            for (file in landed(place)) {
                if (!seen.add(key(file))) continue
                swept++
                val text = read(file) ?: continue
                if (wardrive.importSession(text, from = FROM) == WardriveEngine.Import.TAKEN) {
                    taken++
                }
            }
        }
        return Result(
            folder = reachable > 0,
            waiting = waiting,
            taken = taken,
            kept = kept,
            failed = failed,
            mirrored = mirrored,
            swept = swept,
            notTaken = notTaken,
            looked = looked,
        )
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

    /**
     * Every drive file [place] holds: the folder shallowly, and a `SignalIntelGo` tree in it.
     *
     * A copy lands loose or in the tree's own shape, and the second sits one folder deeper than a
     * shallow walk reaches - `Documents/SignalIntelGo/incoming/...` is four levels below the volume
     * - so a place that holds a tree is walked the tree's own way.
     */
    private fun landed(place: File): List<File> {
        if (!place.isDirectory) return emptyList()
        val unlisted = ArrayList<File>()
        return walk(place, SWEEP, unlisted) + walk(File(place, TREE), DEPTH, unlisted)
    }

    /** What one file is on disk, so the same drive seen through two roots is counted once. */
    private fun key(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    /**
     * Every drive file under [dir], [depth] folders down, in a stable order.
     *
     * Walked rather than read off a fixed list of three names, because a copy does not always land
     * where the card says: a folder dragged across arrives one level in, and a person who opens
     * `incoming` to paste the other handset's drives into it adds another. A folder that cannot be
     * listed at all is collected in [unlisted], so "empty" and "could not look" stay different
     * answers - the card has been giving the operator the first when it meant the second.
     */
    private fun walk(dir: File, depth: Int, unlisted: MutableList<File>): List<File> {
        if (!dir.isDirectory || depth < 1) return emptyList()
        val children = dir.listFiles()
        if (children == null) {
            unlisted += dir
            return emptyList()
        }
        val out = ArrayList<File>()
        for (child in children.sortedBy { it.name }) {
            when {
                child.isDirectory -> out += walk(child, depth - 1, unlisted)
                // Any spelling of the extension: a copy through Windows or a file manager can
                // arrive upper-cased, and the drive inside is the same drive.
                child.isFile && child.name.endsWith(".json", ignoreCase = true) -> out += child
            }
        }
        return out
    }

    companion object {
        /** How deep the tree is walked for a drive file: the card's folders, plus two copies in. */
        const val DEPTH = 3

        /** What a drive that carries no sender of its own is labelled with. */
        const val FROM = "cable"

        /** How deep the sweep looks away from a tree: a volume, `Download`, a folder inside one. */
        const val SWEEP = 2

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
