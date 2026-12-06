package dev.skyward.rf.wardrive

import java.io.File

/**
 * Drives a cable left for this phone.
 *
 * The peer link carries live sweeps and logged intel. A recorded drive is a file, and the only USB
 * path a handset has is a folder a host can reach, so a drive moves the way the desk already moves
 * one: [UsbExport] writes this phone's into `SignalIntelGo/wardrives` for the desk to pull, and this
 * reads `SignalIntelGo/incoming`, where a drive for this phone is put - by the desk pushing one it
 * holds, or by a person copying a file off the other handset.
 *
 * A file is dealt with once: the drive is imported and the file renamed, so a later pass does not
 * read it again. A drive that is already here is not replaced - its id is its recording - which is
 * also what keeps a handset's own drive from coming back up the cable wearing someone else's name.
 *
 * Free of Android types on purpose: a JVM test drives it with a temp folder.
 */
class CableInbox(private val wardrive: WardriveEngine) {

    /** What one pass found. [folder] is false when the phone has no shared storage at all. */
    data class Result(val folder: Boolean, val seen: Int = 0, val imported: Int = 0)

    /**
     * Takes whatever [dir] holds.
     *
     * A missing folder is made, not reported as out of reach: `incoming` is written by a host, so
     * on a handset that has never been given a drive it does not exist yet, and reading that as
     * "no folder a cable can reach" sent the operator to check a cable that was plugged in and
     * working. Only no shared storage at all - a null folder, or a path that cannot be created -
     * is an unreachable handset.
     */
    fun import(dir: File?): Result {
        if (dir == null) return Result(folder = false)
        if (!dir.isDirectory) {
            runCatching { dir.mkdirs() }
            if (!dir.isDirectory) return Result(folder = false)
        }
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            .orEmpty()
        var imported = 0
        for (file in files) {
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            if (wardrive.importSession(text, from = FROM)) imported++
            // Renamed whatever happened: a drive already held has been dealt with, and a file
            // still named as a drive would be read again on every pass for ever.
            runCatching { file.renameTo(File(file.parentFile, file.nameWithoutExtension + ".imported")) }
        }
        return Result(folder = true, seen = files.size, imported = imported)
    }

    companion object {
        /** What a drive that carries no sender of its own is labelled with. */
        const val FROM = "cable"

        /** Where a drive for this phone is left, relative to the app's external files folder. */
        const val FOLDER = "SignalIntelGo/incoming"
    }
}
