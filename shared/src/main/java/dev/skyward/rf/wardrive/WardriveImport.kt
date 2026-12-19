package dev.skyward.rf.wardrive

import dev.skyward.rf.core.appJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The one reader for a drive file, wherever the file came from.
 *
 * A drive arrives over the USB cable on the phone and on the desk, and the desk pushes it back
 * out again. If the two ends validate it differently, one stores a drive the other refuses:
 * a newer build's file decodes with its extra fields silently dropped, or a blank id lands as a
 * file nobody can list. Both sides therefore read through this object, so the accept and refuse
 * rules cannot drift apart.
 */
object WardriveImport {

    /** A drive read from JSON, or the reason it was refused. */
    sealed interface Result {
        data class Parsed(val session: WardriveSession) : Result
        data class Refused(val reason: WardriveEngine.Import) : Result
    }

    /**
     * Reads [json] as a drive.
     *
     * The schema is checked before decoding because drives are read with unknown keys ignored:
     * without that check a file from a newer build would import looking complete and arrive
     * missing whatever that build had added. An unreadable file, one with no session in it and
     * one with a blank id are all "not a drive".
     */
    fun read(json: String): Result {
        val root = runCatching { appJson.parseToJsonElement(json) }.getOrNull() as? JsonObject
            ?: return Result.Refused(WardriveEngine.Import.NOT_A_DRIVE)
        val schema = runCatching { root["schema"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 0
        if (schema > WardriveSession.SCHEMA) return Result.Refused(WardriveEngine.Import.NEWER_SCHEMA)
        val session = runCatching { appJson.decodeFromString<WardriveSession>(json) }.getOrNull()
            ?: return Result.Refused(WardriveEngine.Import.NOT_A_DRIVE)
        if (session.id.isBlank()) return Result.Refused(WardriveEngine.Import.NOT_A_DRIVE)
        return Result.Parsed(session)
    }
}
