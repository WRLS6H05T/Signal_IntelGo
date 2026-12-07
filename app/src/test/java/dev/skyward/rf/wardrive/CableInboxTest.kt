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
 * Three rules are worth pinning: a file is dealt with once, a drive that is already here is not
 * replaced, and a file that cannot be taken is left where it is. The second is what keeps a
 * handset's own drive - which the desk pushes back to every phone it holds drives for - from
 * coming home labelled as the cable's. The third is what keeps the card honest: a file renamed
 * away without being read is a drive nothing will ever look at again, and a pass over the mirror
 * alone must never be reported as the delivery folder's drives already being here.
 */
class CableInboxTest {

    /**
     * A phone: its own store, and the cable tree a host writes, kept in separate folders.
     *
     * They are separate on a handset too - the store is app-internal, the tree is shared storage -
     * and putting both under one temp folder would leave the engine's sessions sitting in the
     * mirror, which is a pass reading its own store as a drive.
     */
    private fun engine(): Pair<WardriveEngine, File> {
        val home = Files.createTempDirectory("cable-inbox").toFile()
        val engine = WardriveEngine(
            store = FileStore(File(home, "wardrives").apply { mkdirs() }),
            logged = LoggedRegistry(FileStore(File(home, "logged").apply { mkdirs() })),
        )
        return engine to File(home, CableInbox.TREE)
    }

    private fun drive(id: String): String = appJson.encodeToString(
        WardriveSession.serializer(),
        WardriveSession(id = id, name = "drive $id", startedAt = 1L, endedAt = 2L),
    )

    @Test
    fun `a drive left in the folder is taken and the file renamed`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        File(dir, "other_phone.json").writeText(drive("abc"))

        val result = CableInbox(engine).import(root)

        assertTrue(result.folder)
        assertEquals(1, result.waiting)
        assertEquals(1, result.taken)
        assertEquals(0, result.failed)
        assertEquals(1, engine.sessions.value.size)
        assertEquals(CableInbox.FROM, engine.sessions.value.first().from)
        assertFalse("dealt with once", File(dir, "other_phone.json").exists())
        assertTrue("the file is kept, under a name no pass reads", File(dir, "other_phone.imported").isFile)
    }

    @Test
    fun `a second pass takes nothing, and a missing tree is an answer`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        File(dir, "a.json").writeText(drive("abc"))
        val inbox = CableInbox(engine)
        inbox.import(root)

        val again = inbox.import(root)

        assertEquals("nothing left to read", 0, again.waiting)
        assertEquals(0, again.taken)
        assertEquals(0, again.failed)
        assertEquals(1, engine.sessions.value.size)
        assertFalse("no shared storage is said, not thrown", inbox.import(null).folder)
    }

    @Test
    fun `a folder that does not exist yet is made, not called unreachable`() {
        val (engine, root) = engine()
        val inbox = CableInbox(engine)
        val dir = CableInbox.inboxIn(root)
        assertFalse("nothing has written the inbox yet", dir.exists())

        val first = inbox.import(root)

        assertTrue(
            "storage that no host has written to yet is still a folder a cable reaches",
            first.folder,
        )
        assertEquals(0, first.waiting)
        assertTrue("and it is left there for the host to find", dir.isDirectory)
        // A path that cannot be made at all - a file sits where the tree would go - is the
        // handset that really has nowhere for a cable to put a drive.
        File(root, "blocked").writeText("")
        val nowhere = inbox.import(File(root, "blocked"))
        assertFalse(nowhere.folder)
        assertFalse(
            "and the folder it could not open is named, not counted as empty",
            nowhere.looked.single().listed,
        )
    }

    @Test
    fun `a drive copied in beside the exported ones is a delivery, not this phone's own`() {
        val (engine, root) = engine()
        val mirror = CableInbox.drivesIn(root).apply { mkdirs() }
        File(mirror, "session_other_phone.json").writeText(drive("other"))

        // The inbox is what a host writes; `wardrives` is where a person copying a drive across
        // actually puts it, because it is the folder the app names and the desk pulls. A file there
        // this phone did not write is a delivery - it used to be counted as this phone's own
        // export, which is how a folder full of another device's drives read as "nothing waiting".
        val result = CableInbox(engine).import(root)

        assertEquals(1, result.taken)
        assertEquals("not this phone's export, so not counted as one", 0, result.mirrored)
        assertEquals(1, result.waiting)
        assertEquals(CableInbox.FROM, engine.sessions.value.first().from)
        assertFalse(
            "dealt with, so it is not read again",
            File(mirror, "session_other_phone.json").exists(),
        )
    }

    @Test
    fun `a file beside the exported drives that cannot be taken is reported, not owned`() {
        val (engine, root) = engine()
        val mirror = CableInbox.drivesIn(root).apply { mkdirs() }
        File(mirror, "not_a_drive.json").writeText("{\"type\":\"FeatureCollection\"}")

        val result = CableInbox(engine).import(root)

        assertEquals("the folder does not make a strange file this phone's own", 0, result.mirrored)
        assertEquals(WardriveEngine.Import.NOT_A_DRIVE, result.notTaken.single().reason)
        assertEquals(1, result.failed)
        assertTrue(File(mirror, "not_a_drive.json").isFile)
    }

    @Test
    fun `a drive in a folder inside the tree is found`() {
        val (engine, root) = engine()
        // Pasted into `incoming` as a folder rather than loose: the shape a copy off another
        // handset takes when the operator drags a drive folder across, and the shape the reader
        // used to step straight past.
        val nested = File(CableInbox.inboxIn(root), "from the other phone").apply { mkdirs() }
        File(nested, "session_peer.json").writeText(drive("peer"))

        val result = CableInbox(engine).import(root)

        assertEquals(1, result.taken)
        assertEquals("counted against the folder that was searched", 1, result.looked.single().files)
        assertEquals(1, engine.sessions.value.size)
        assertFalse(File(nested, "session_peer.json").exists())
    }

    @Test
    fun `the mirror is read again without taking the phone's own drive twice`() {
        val (engine, root) = engine()
        val own = drive("own")
        assertEquals(WardriveEngine.Import.TAKEN, engine.importSession(own, from = ""))
        val mirror = CableInbox.drivesIn(root).apply { mkdirs() }
        File(mirror, "session_own.json").writeText(own)

        val again = CableInbox(engine).import(root)

        assertEquals("already here, so nothing new", 0, again.taken)
        assertEquals("but the mirror was read, so the card knows what it was looking at", 1, again.mirrored)
        assertEquals("and it is not counted as something the cable delivered", 0, again.waiting)
        assertEquals(1, engine.sessions.value.size)
        assertTrue(File(mirror, "session_own.json").isFile)
    }

    @Test
    fun `a drive already here keeps its own name`() {
        val (engine, root) = engine()
        val own = drive("own")
        assertEquals(WardriveEngine.Import.TAKEN, engine.importSession(own, from = ""))
        assertTrue("recorded here, so nobody else's", engine.sessions.value.first().from.isBlank())

        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        File(dir, "back_from_the_desk.json").writeText(own)
        val result = CableInbox(engine).import(root)

        assertEquals(0, result.taken)
        assertEquals("a file dealt with because the drive is here", 1, result.kept)
        assertEquals(1, engine.sessions.value.size)
        assertTrue(
            "a handset's own drive does not come back labelled as the cable's",
            engine.sessions.value.first().from.isBlank(),
        )
    }

    @Test
    fun `a file that cannot be taken is left in the folder and counted`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        File(dir, "truncated.json").writeText("{\"id\":\"abc\",\"name\":")

        val first = CableInbox(engine).import(root)

        assertEquals(1, first.waiting)
        assertEquals(0, first.taken)
        assertEquals("said out loud, not swallowed", 1, first.failed)
        assertTrue("the drive is still there to read on another pass", File(dir, "truncated.json").isFile)
        assertFalse(File(dir, "truncated.imported").exists())

        // Left there, so a later pass - or a build that can read it - still finds it.
        val again = CableInbox(engine).import(root)
        assertEquals(1, again.waiting)
        assertEquals(1, again.failed)
    }

    @Test
    fun `an empty folder is not reported as drives already here`() {
        val (engine, root) = engine()
        // The ordinary handset: it has recorded a drive, so its own mirror is not empty. An inbox
        // nothing has written yet has to read as nothing waiting, which is the answer that used to
        // come back as "no new drives" - the card telling the operator the cable had delivered
        // everything it was going to.
        val own = drive("own")
        assertEquals(WardriveEngine.Import.TAKEN, engine.importSession(own, from = ""))
        val mirror = CableInbox.drivesIn(root).apply { mkdirs() }
        File(mirror, "session_own.json").writeText(own)

        val result = CableInbox(engine).import(root)

        assertEquals("the delivery folder held nothing", 0, result.waiting)
        assertEquals(0, result.taken)
        assertEquals(0, result.kept)
        assertEquals(0, result.failed)
        assertEquals("and what was read is named as the phone's own", 1, result.mirrored)
    }

    @Test
    fun `a drive left in the other cable tree is taken`() {
        val (engine, root) = engine()
        // A handset writes its own folder until the grant is given and the public one after it. A
        // drive that arrived before the switch is still sitting in the folder it was left in, and a
        // pass over the tree of the moment reads only that one.
        val public = File(root.parentFile, "Documents/SignalIntelGo").apply { mkdirs() }
        val inbox = CableInbox.inboxIn(public).apply { mkdirs() }
        File(inbox, "desk_other_phone.json").writeText(drive("abc"))

        val result = CableInbox(engine).import(listOf(root, public))

        assertEquals(1, result.taken)
        assertEquals(1, engine.sessions.value.size)
        assertEquals(CableInbox.FROM, engine.sessions.value.first().from)
        assertEquals("the file there was one delivery", 1, result.waiting)
        assertFalse(File(inbox, "desk_other_phone.json").exists())
        assertTrue(File(inbox, "desk_other_phone.imported").isFile)
    }

    @Test
    fun `a drive dropped on the tree root, or carried in with a whole tree, is taken`() {
        val (engine, root) = engine()
        root.mkdirs()
        // Onto the folder the card names rather than into a folder inside it...
        File(root, "dropped.json").writeText(drive("onroot"))
        // ...and the other handset's whole tree pasted in where the card sent the operator, which
        // nests one SignalIntelGo inside this one.
        val copied = CableInbox.drivesIn(File(root, CableInbox.TREE)).apply { mkdirs() }
        File(copied, "session_peer.json").writeText(drive("peer"))

        val result = CableInbox(engine).import(root)

        assertEquals("the root and the copied tree both", 2, result.taken)
        assertEquals("neither is this phone's own export", 2, result.waiting)
        assertEquals(2, engine.sessions.value.size)
        assertFalse(
            "the copy is dealt with too, so it is not read on every pass",
            File(copied, "session_peer.json").exists(),
        )
        assertFalse("the dropped file is dealt with once", File(root, "dropped.json").exists())
    }

    @Test
    fun `one file named by two roots is read once, and no root at all is said`() {
        val (engine, root) = engine()
        File(CableInbox.inboxIn(root).apply { mkdirs() }, "a.json").writeText(drive("abc"))
        val inbox = CableInbox(engine)

        val result = inbox.import(listOf(root, File(root.path)))

        assertEquals("the same folder twice is still one drive", 1, result.taken)
        assertEquals(1, engine.sessions.value.size)
        assertFalse("no tree to read is answered, not thrown", inbox.import(emptyList<File>()).folder)
    }

    @Test
    fun `a file that is not a drive is named as that`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        // A GeoJSON export copied into the folder by hand: readable JSON, no session in it.
        File(dir, "exported.json").writeText("{\"type\":\"FeatureCollection\",\"features\":[]}")

        val result = CableInbox(engine).import(root)

        assertEquals(1, result.failed)
        assertEquals(WardriveEngine.Import.NOT_A_DRIVE, result.notTaken.single().reason)
        assertEquals("left there, so nothing was thrown away", 1, result.waiting)
        assertTrue(File(dir, "exported.json").isFile)
    }

    @Test
    fun `a drive from a newer build is refused whole and named`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        // A drive that decodes fine as far as this build knows, but says it is a later format: its
        // unknown fields would be dropped, so it is refused rather than stored looking complete.
        File(dir, "future.json").writeText(
            "{\"schema\":" + (WardriveSession.SCHEMA + 1) +
                ",\"id\":\"future\",\"name\":\"from later\",\"startedAt\":1}",
        )

        val result = CableInbox(engine).import(root)

        assertEquals(WardriveEngine.Import.NEWER_SCHEMA, result.notTaken.single().reason)
        assertEquals("nothing half-read", 0, engine.sessions.value.size)
        assertTrue(File(dir, "future.json").isFile)
    }

    @Test
    fun `a store that refuses the write is named, and the file is kept`() {
        val home = Files.createTempDirectory("cable-store").toFile()
        val store = FileStore(File(home, "wardrives").apply { mkdirs() })
        val engine = WardriveEngine(
            store = store,
            logged = LoggedRegistry(FileStore(File(home, "logged").apply { mkdirs() })),
        )
        // The store's own file for this id is a folder that will not go away, so the write cannot
        // land - the case a full or broken phone storage produces.
        val blocked = store.file("session_abc.json").apply { mkdirs() }
        File(blocked, "blocker").writeText("")
        val root = File(home, CableInbox.TREE)
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        File(dir, "offered.json").writeText(drive("abc"))

        val result = CableInbox(engine).import(root)

        assertEquals(WardriveEngine.Import.STORE_REFUSED, result.notTaken.single().reason)
        assertEquals(0, result.taken)
        assertTrue("kept, so a later pass can try again", File(dir, "offered.json").isFile)
    }

    @Test
    fun `a file whose bytes cannot be read is named as unreadable`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        File(dir, "locked.json").writeText(drive("abc"))
        // The shape of a file that is locked, gone or otherwise unreadable: the reader cannot open
        // it, which is not the same answer as a file whose contents are not a drive.
        val inbox = CableInbox(engine) { file ->
            if (file.name == "locked.json") null else file.readText()
        }

        val result = inbox.import(root)

        assertEquals(1, result.failed)
        assertEquals(WardriveEngine.Import.UNREADABLE, result.notTaken.single().reason)
        assertTrue("left where it is", File(dir, "locked.json").isFile)
    }

    @Test
    fun `a file moved aside is not reported again`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        val bad = File(dir, "exported.json").apply { writeText("{\"type\":\"FeatureCollection\"}") }
        val inbox = CableInbox(engine)
        assertEquals(1, inbox.import(root).failed)

        assertTrue("moved out of the reader's sight", inbox.aside(bad))

        val again = inbox.import(root)
        assertEquals("the folder stops reporting a file that failed once", 0, again.failed)
        assertEquals(0, again.waiting)
        assertFalse(File(dir, "exported.json").exists())
        assertTrue("kept, under a name that says what happened", File(dir, "exported.aside").isFile)
        assertFalse("already aside, so there is nothing to move", inbox.aside(bad))
    }

    @Test
    fun `a tree is read even when its inbox cannot be made`() {
        val (engine, root) = engine()
        root.mkdirs()
        // A tree pasted off another handset can arrive with nothing but `wardrives` in it, and a
        // volume mounted read-only cannot be given an `incoming` at all. The folder was required
        // before the tree was walked, so a drive left beside it was never looked at.
        File(CableInbox.inboxIn(root).path).writeText("")
        val mirror = CableInbox.drivesIn(root).apply { mkdirs() }
        File(mirror, "session_peer.json").writeText(drive("peer"))

        val result = CableInbox(engine).import(root)

        assertTrue("the tree is still a folder a cable reaches", result.folder)
        assertEquals(1, result.taken)
        assertEquals(1, result.waiting)
        assertFalse(
            "dealt with, so the tree is not read again",
            File(mirror, "session_peer.json").exists(),
        )
        assertFalse(
            "and the inbox that could not be made is not called empty",
            result.looked.single().listed,
        )
    }

    @Test
    fun `a drive whose extension the copy upper-cased is still read`() {
        val (engine, root) = engine()
        val dir = CableInbox.inboxIn(root).apply { mkdirs() }
        // A copy through Windows or a file manager can arrive as `SESSION_PEER.JSON`; the drive
        // inside is the same drive.
        File(dir, "SESSION_PEER.JSON").writeText(drive("peer"))

        val result = CableInbox(engine).import(root)

        assertEquals(1, result.taken)
        assertEquals(1, engine.sessions.value.size)
    }

    @Test
    fun `a drive outside the app's trees is taken and its file left where it was`() {
        val (engine, root) = engine()
        // Where a pull, a share or a drag onto the phone actually leaves a file: not in a tree the
        // app owns, which is why the button answered with this phone's own drives while the other
        // device's drive was sitting on the phone.
        val downloads = File(root.parentFile, "Download").apply { mkdirs() }
        val file = File(downloads, "session_peer.json").apply { writeText(drive("peer")) }
        val inbox = CableInbox(engine)

        val result = inbox.import(listOf(root), listOf(downloads))

        assertEquals(1, result.taken)
        assertEquals(1, engine.sessions.value.size)
        assertEquals(CableInbox.FROM, engine.sessions.value.first().from)
        assertEquals("the tree itself held nothing", 0, result.waiting)
        assertEquals(1, result.swept)
        assertTrue("not this app's folder to rename things in", file.isFile)
        assertFalse(File(downloads, "session_peer.imported").exists())

        // Read again on the next pass and nothing new: the file is still there, so the drive is
        // held rather than taken twice.
        val again = inbox.import(listOf(root), listOf(downloads))
        assertEquals(0, again.taken)
        assertEquals(1, engine.sessions.value.size)
    }

    @Test
    fun `a SignalIntelGo tree inside a place is read`() {
        val (engine, root) = engine()
        // The other handset's folder dragged into `Download`: its `incoming` sits one folder deeper
        // than the shallow look reaches, and the tree is read its own way for it.
        val downloads = File(root.parentFile, "Download").apply { mkdirs() }
        val inbox = CableInbox.inboxIn(File(downloads, CableInbox.TREE)).apply { mkdirs() }
        File(inbox, "session_peer.json").writeText(drive("peer"))

        val result = CableInbox(engine).import(listOf(root), listOf(downloads))

        assertEquals(1, result.taken)
        assertEquals(1, engine.sessions.value.size)
        assertTrue("left in the folder the cable put it in", File(inbox, "session_peer.json").isFile)
    }

    @Test
    fun `a json that is not a drive is left alone by the sweep`() {
        val (engine, root) = engine()
        val downloads = File(root.parentFile, "Download").apply { mkdirs() }
        // The sweep covers the whole phone, so every JSON on it passes through the reader. One that
        // is not a drive is not a refusal: it is somebody else's file and the card stays quiet.
        File(downloads, "exported.json").writeText("{\"type\":\"FeatureCollection\"}")

        val result = CableInbox(engine).import(listOf(root), listOf(downloads))

        assertEquals(0, result.taken)
        assertEquals(0, result.failed)
        assertEquals(0, result.notTaken.size)
        assertEquals(1, result.swept)
        assertTrue("nothing moved", File(downloads, "exported.json").isFile)
    }
}
