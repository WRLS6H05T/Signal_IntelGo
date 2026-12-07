package dev.skyward.rf.wardrive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Where the cable folders are, and the one place that decides.
 *
 * A drive moves as a file, and a file only moves where the operating system lets one be seen.
 * `Android/data/<package>/files` is the app's own external folder: it needs no permission to write,
 * but Android 11 hides it from MTP and from every file manager, and refuses an `adb push` into it on
 * many handsets. A drive written there is written where nobody can copy it from, which is the report
 * this class answers: one handset writes its drives and the other says the cable folder is empty.
 *
 * So the cable lives in the phone's public documents instead - `Documents/SignalIntelGo` - which a
 * computer shows in the ordinary way, which one handset can browse on the other over MTP, and which
 * `adb push` can always write. Reading it back costs one grant, because the system does not let an
 * app read files another device put in shared storage without it: All files access on Android 11
 * and newer, the plain storage permission below that. Until the grant is given the app keeps using
 * its own folder exactly as before, so a handset that has never shared anything is unaffected.
 *
 * [root] is the one tree this phone writes, and [roots] is every tree it reads. They are not the
 * same list on purpose: the grant picks which tree is written and can be given at any time, and the
 * drives that arrived in the other one before it did are still sitting there. A reader that asked
 * only for [root] therefore stopped looking at the folder the other device had filled - see
 * [CableInbox.import], which takes them all.
 *
 * The card, the export, the import and the startup pass all get their folders from here, or they
 * end up naming a path nothing writes to.
 */
object CableStorage {

    /**
     * The tree in use: the public one once it can be read and written, otherwise the app's own.
     *
     * Null only when the handset has no shared storage at all - the one case worth saying out loud
     * rather than writing drives nowhere.
     */
    fun root(context: Context): File? =
        if (allowed(context)) publicRoot() else privateRoot(context)

    /**
     * Every tree a cable can leave a drive in, the one being written first.
     *
     * The public tree and the app's own both appear, because a drive can be in either: the desk
     * pushes into both, and which one the app reads used to follow the grant alone. Nothing here
     * checks the grant: a tree this handset cannot reach is passed over by the reader, which is
     * what makes the list safe to hand over before the grant has been given.
     */
    fun roots(context: Context): List<File> = buildList {
        root(context)?.let { add(it) }
        addAll(shared(context))
        privateRoot(context)?.let { add(it) }
    }.distinctBy { it.absolutePath }

    /**
     * Every tree a transfer can leave a drive in, over every volume the phone can see.
     *
     * [publicRoot] is the one the app names and the desk pushes into. The rest are where a copy
     * actually lands: a person who drags the other handset's `SignalIntelGo` folder onto the phone
     * drops it at the top of its storage - that is the folder a computer shows, not `Documents` -
     * and a drive copied onto a card or a stick on the USB port is on that volume, not this one.
     * Neither was read by anything, which is what "the cable never takes them" looked like from the
     * card: every path it named was somewhere else.
     *
     * Only folders that are actually there are offered - nothing is made on a volume this phone
     * does not own, and a folder no host has written to holds no drive - so a handset with no card
     * and no stick names exactly the folders it always did.
     */
    private fun shared(context: Context): List<File> = buildList {
        add(publicRoot())
        for (volume in volumes(context)) {
            for (tree in listOf(
                File(volume, CableInbox.TREE),
                File(File(volume, Environment.DIRECTORY_DOCUMENTS), CableInbox.TREE),
                File(File(volume, Environment.DIRECTORY_DOWNLOADS), CableInbox.TREE),
            )) {
                if (tree.isDirectory) add(tree)
            }
        }
    }

    /**
     * The root of every volume this app can reach: internal storage, a card, a stick on the USB port.
     *
     * Read off the app's own folder on each volume rather than from a list of volume ids: those
     * folders exist on exactly the volumes this app may read, which is the question being asked,
     * and `files -> <package> -> data -> Android -> volume` is the path every one of them shares.
     */
    private fun volumes(context: Context): List<File> {
        val out = LinkedHashSet<File>()
        runCatching {
            context.getExternalFilesDirs(null).filterNotNull().forEach { files ->
                var at: File? = files
                repeat(4) { at = at?.parentFile }
                val volume = at ?: return@forEach
                if (volume.isDirectory) out += volume
            }
        }
        return out.toList()
    }

    /** Every delivery folder the app reads, in the order it reads them. */
    fun inboxes(context: Context): List<File> = roots(context).map { CableInbox.inboxIn(it) }

    /**
     * Places to look for a drive that is not in a cable tree.
     *
     * The trees are where a drive is meant to be left. This is everywhere else a copy lands: the
     * top of the phone's storage - the folder a computer shows first, and what a drag-and-drop
     * drops into - `Download`, where a pull or a share puts a file, and `Documents` itself. It is a
     * sweep rather than a list of trees because the operator has no way to know where the phone's
     * file manager put the file, and the drive is the same drive wherever it sits.
     */
    fun sweeps(context: Context): List<File> = buildList {
        for (volume in volumes(context)) {
            add(volume)
            add(File(volume, Environment.DIRECTORY_DOWNLOADS))
            add(File(volume, Environment.DIRECTORY_DOCUMENTS))
        }
    }.filter { it.isDirectory }.distinctBy { it.absolutePath }

    /** Where a drive for this phone is left, inside the tree being written. */
    fun inbox(context: Context): File? = root(context)?.let { CableInbox.inboxIn(it) }

    /** Where this phone's drives are mirrored, inside the tree being written. */
    fun drives(context: Context): File? = root(context)?.let { CableInbox.drivesIn(it) }

    /** Whether the app may read and write the public tree. */
    fun allowed(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        else -> ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Opens the screen where the grant is given, and reports whether one could be opened.
     *
     * The app's own page is asked for first; the list of every app that holds the grant is the
     * fallback, because a handset that will not resolve the first intent is otherwise a dead end
     * that reads as the app having no way to ask.
     */
    fun grant(context: Context): Boolean =
        runCatching { context.startActivity(grantIntent(context)) }.isSuccess ||
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }.isSuccess

    /** The runtime permission the older Androids ask for; null when the grant is a settings toggle. */
    fun legacyPermission(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) null
        else Manifest.permission.WRITE_EXTERNAL_STORAGE

    /** The public tree, under the phone's documents: the folder a cable can actually reach. */
    private fun publicRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        CableInbox.TREE,
    )

    /** The app's own tree, which no cable can reach on a modern Android. */
    private fun privateRoot(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, CableInbox.TREE) }

    /** The screen where the grant is given, on Android 11 and newer. */
    private fun grantIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
        }
}
