package dev.skyward.rf.desktop.wardrive

import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.Settings
import dev.skyward.rf.core.appJson
import dev.skyward.rf.wardrive.LoggedRegistry
import dev.skyward.rf.wardrive.SignalLog
import kotlinx.serialization.decodeFromString
import java.io.File

/**
 * The phone's own data tree, as last pulled over the cable.
 *
 * A phone keeps more than its drives: the signal log says where every network was heard, the
 * logged registry holds the sky it caught, and its settings say what it was set to run. Those sit
 * beside the sessions in `Android/data/<package>/files/data`, so the same cable that carries the
 * drives can carry them.
 *
 * The desk does not invent readers for them. `SignalLog` and `LoggedRegistry` come from `:shared` -
 * the very classes the phone writes with - so the desk reads the phone's table with the phone's own
 * code and cannot drift the first time a field is added.
 *
 * What arrives is kept in one folder and replaced whole on every pull: a network the phone has
 * dropped must not linger on the desk because an older copy was never removed.
 *
 * `SettingsStore` is deliberately not used to read the phone's settings. Its first load rewrites
 * the file with the quiet-start switches applied, which on this copy would erase the record of how
 * the handset was actually set up.
 */
class PhoneData(home: File) {

    /** Where the pulled copy lives, laid out the way the phone laid it out. */
    val dir: File = File(home, "phone/data")

    /** What the last pull brought, and what could be read out of it. */
    data class Summary(
        val signals: Int = 0,
        val entities: Int = 0,
        val settings: Boolean = false,
        val at: Long = 0L,
    ) {
        val any: Boolean get() = signals > 0 || entities > 0 || settings
    }

    /** One row per signal the phone logged, in the desk's own row type. */
    @Volatile
    var signals: List<DeskDrives.SignalRow> = emptyList()
        private set

    /** The phone's settings as they were last pulled, or null when it never sent any. */
    @Volatile
    var settings: Settings? = null
        private set

    @Volatile
    var summary: Summary = Summary()
        private set

    init {
        load()
    }

    /**
     * Replaces the copy with [pulled] and re-reads it; null when that is not a data tree.
     *
     * Only [ITEMS] are copied. The pulled folder also holds the phone's sessions, which the drive
     * list already imports from their own folder: copying them here as well put a second copy of
     * every drive on the desk and made each pull rewrite the lot.
     */
    fun adopt(pulled: File): Summary? {
        if (!pulled.isDirectory) return null
        dir.deleteRecursively()
        dir.mkdirs()
        var any = false
        for (item in ITEMS) {
            val from = File(pulled, item)
            if (!from.exists()) continue
            if (runCatching { from.copyRecursively(File(dir, item), overwrite = true) }.getOrDefault(false)) {
                any = true
            }
        }
        if (!any) return null
        return load()
    }

    /** Reads whatever is in [dir] now; an empty or missing folder reads as nothing. */
    fun load(): Summary {
        val rows = runCatching { SignalLog(FileStore(File(dir, "signals"))).snapshot() }
            .getOrDefault(emptyList())
            .map { s ->
                DeskDrives.SignalRow(
                    kind = s.kind.name,
                    address = s.id,
                    name = s.name,
                    rssi = s.rssi,
                    channel = s.channel,
                    security = s.security,
                    from = PHONE,
                    companyId = s.companyId,
                    serviceUuids = s.serviceUuids,
                )
            }
        val entities = runCatching { LoggedRegistry(FileStore(File(dir, "logged"))).all().size }
            .getOrDefault(0)
        val cfg = runCatching {
            val file = File(dir, SETTINGS)
            if (file.isFile) appJson.decodeFromString<Settings>(file.readText()) else null
        }.getOrNull()
        signals = rows
        settings = cfg
        summary = Summary(
            signals = rows.size,
            entities = entities,
            settings = cfg != null,
            at = System.currentTimeMillis(),
        )
        return summary
    }

    companion object {
        /** How a row from the phone is labelled wherever a drive's sender name would go. */
        const val PHONE = "phone"

        /** The phone's settings file, as `SettingsStore` names it. */
        const val SETTINGS = "settings_v1.json"

        /** What the desk takes from the phone's tree: its signal log, its intel, its settings. */
        val ITEMS = listOf("signals", "logged", SETTINGS)
    }
}

/**
 * One row per signal across every source, keeping the strongest hearing.
 *
 * A network logged on the phone and also heard during a drive is one network. Listing it twice
 * would double the table and say the same thing in two halves; the stronger hearing is the one
 * that says whether it was beside you or across the road.
 */
fun mergeSignals(vararg lists: List<DeskDrives.SignalRow>): List<DeskDrives.SignalRow> {
    val best = LinkedHashMap<String, DeskDrives.SignalRow>()
    for (list in lists) {
        for (row in list) {
            val key = row.kind + "|" + row.address
            val seen = best[key]
            if (seen == null || row.rssi > seen.rssi) best[key] = row
        }
    }
    return best.values.sortedByDescending { it.rssi }
}
