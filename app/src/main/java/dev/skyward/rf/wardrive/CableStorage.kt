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
 * Where the cable folders are.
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
 */
object CableStorage {

    /** The public tree, under the phone's documents: the folder a cable can actually reach. */
    fun publicRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        CableInbox.TREE,
    )

    /** The app's own tree, which no cable can reach on a modern Android. */
    private fun privateRoot(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, CableInbox.TREE) }

    /**
     * The tree in use: the public one once it can be read and written, otherwise the app's own.
     *
     * Null only when the handset has no shared storage at all - the one case worth saying out loud
     * rather than writing drives nowhere.
     */
    fun root(context: Context): File? =
        if (allowed(context)) publicRoot() else privateRoot(context)

    /** Where a drive for this phone is left, inside [root]. */
    fun inbox(root: File): File = File(root, CableInbox.INBOX)

    /** Where this phone's drives are mirrored, inside [root]. */
    fun drives(root: File): File = File(root, CableInbox.DRIVES)

    /** Whether the app may read and write the public tree. */
    fun allowed(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        else -> ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** The screen where the grant is given, on Android 11 and newer. */
    fun grantIntent(context: Context): Intent =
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

    /** The runtime permission the older Androids ask for; null when the grant is a settings toggle. */
    fun legacyPermission(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) null
        else Manifest.permission.WRITE_EXTERNAL_STORAGE
}
