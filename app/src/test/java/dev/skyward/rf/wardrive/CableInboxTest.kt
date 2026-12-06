package dev.skyward.rf.wardrive

import dev.skyward.rf.core.FileStore
import dev.skyward.rf.core.appJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The folder a cable leaves a drive in.
 *
 * Two rules are worth pinning: a file is dealt with once, and a drive that is already here is not
 * replaced. The second is what keeps a handset's own drive - which the desk pushes back to every
 * phone it holds drives for - from coming home labelled as the cable's.
 */
class CableInboxTest {

    private fun engine(): Pair<WardriveEngine, File> {
        val root = Files.createTempDirectory("cable-inbox").toFile()
        val engine = WardriveEngine(
            store = FileStore(File(root, "wardrives").apply { mkdirs() }),
            logged = LoggedRegistry(FileStore(File(root, "logged").apply { mkdirs() })),
        )
        return engine to root
    }

    private fun drive(id: String): String = appJson.encodeToString(
        WardriveSession.serializer(),
        WardriveSession(id = id, name = "drive $id", startedAt = 1L, endedAt = 2L),
    )

    @Test
    fun `a drive left in the folder is taken and the file renamed`() {
        val (engine, root) = engine()
        val dir = File(root, CableInbox.FOLDER).apply { mkdirs() }
        File(dir, "other_phone.json").writeText(drive("abc"))

        val result = CableInbox(engine).import(dir)

        assertTrue(result.folder)
        assertEquals(1, result.seen)
        assertEquals(1, result.imported)
        assertEquals(1, engine.sessions.value.size)
        assertEquals(CableInbox.FROM, engine.sessions.value.first().from)
        assertFalse("dealt with once", File(dir, "other_phone.json").exists())
        assertTrue("the file is kept, under a name no pass reads", File(dir, "other_phone.imported").isFile)
    }

    @Test
    fun `a second pass takes nothing, and a missing folder is an answer`() {
        val (engine, root) = engine()
        val dir = File(root, CableInbox.FOLDER).apply { mkdirs() }
        File(dir, "a.json").writeText(drive("abc"))
        val inbox = CableInbox(engine)
        inbox.import(dir)

        val again = inbox.import(dir)

        assertEquals("nothing left to read", 0, again.seen)
        assertEquals(0, again.imported)
        assertEquals(1, engine.sessions.value.size)
        assertFalse("no shared storage is said, not thrown", inbox.import(null).folder)
    }

    @Test
    fun `a folder that does not exist yet is made, not called unreachable`() {
        val (engine, root) = engine()
        val inbox = CableInbox(engine)
        val dir = File(root, CableInbox.FOLDER)
        assertFalse("nothing has written the inbox yet", dir.exists())

        val first = inbox.import(dir)

        assertTrue(
            "storage that no host has written to yet is still a folder a cable reaches",
            first.folder,
        )
        assertEquals(0, first.seen)
        assertTrue("and it is left there for the host to find", dir.isDirectory)
        // A path that cannot be made at all - a file sits where the folder would go - is the
        // handset that really has nowhere for a cable to put a drive.
        File(root, "blocked").writeText("")
        assertFalse(inbox.import(File(root, "blocked/incoming")).folder)
    }

    @Test
    fun `a drive dropped beside the exported ones is taken, and the file is left there`() {
        val (engine, root) = engine()
        val mirror = File(root, CableInbox.MIRROR).apply { mkdirs() }
        File(mirror, "session_other_phone.json").writeText(drive("other"))

        // The inbox is what a host writes; the mirror is what a person copying a drive across
        // actually fills, because it is the folder the app names and the desk pulls.
        val result = CableInbox(engine).import(File(root, CableInbox.FOLDER))

        assertEquals(1, result.imported)
        assertEquals(CableInbox.FROM, engine.sessions.value.first().from)
        assertTrue(
            "the copy is left where it was put: the app rewrites this folder itself",
            File(mirror, "session_other_phone.json").isFile,
        )
    }

    @Test
    fun `the mirror is read again without taking the phone's own drive twice`() {
        val (engine, root) = engine()
        val own = drive("own")
        assertTrue(engine.importSession(own, from = ""))
        val mirror = File(root, CableInbox.MIRROR).apply { mkdirs() }
        File(mirror, "session_own.json").writeText(own)

        val again = CableInbox(engine).import(File(root, CableInbox.FOLDER))

        assertEquals("already here, so nothing new", 0, again.imported)
        assertEquals("but the file was read, so the card says nothing new, not nothing there", 1, again.seen)
        assertEquals(1, engine.sessions.value.size)
        assertTrue(File(mirror, "session_own.json").isFile)
    }

    @Test
    fun `a drive already here keeps its own name`() {
        val (engine, root) = engine()
        val own = drive("own")
        assertTrue(engine.importSession(own, from = ""))
        assertTrue("recorded here, so nobody else's", engine.sessions.value.first().from.isBlank())

        val dir = File(root, CableInbox.FOLDER).apply { mkdirs() }
        File(dir, "back_from_the_desk.json").writeText(own)
        val result = CableInbox(engine).import(dir)

        assertEquals(0, result.imported)
        assertEquals(1, engine.sessions.value.size)
        assertTrue(
            "a handset's own drive does not come back labelled as the cable's",
            engine.sessions.value.first().from.isBlank(),
        )
    }
}
