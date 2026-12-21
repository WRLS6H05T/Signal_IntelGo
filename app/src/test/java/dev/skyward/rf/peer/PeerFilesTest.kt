package dev.skyward.rf.peer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PeerFilesTest {

    private fun messageSize(message: PeerProtocol.Message): Int =
        PeerProtocol.encode(message).toByteArray(Charsets.UTF_8).size

    private fun roundTrip(bytes: ByteArray, cap: Int): PeerFiles.Plan.Ready {
        val plan = PeerFiles.plan("drive export.csv", "text/csv", bytes, cap)
        assertTrue("plan was refused: $plan", plan is PeerFiles.Plan.Ready)
        return plan as PeerFiles.Plan.Ready
    }

    @Test
    fun `a text file survives the narrowest link and every part fits its cap`() {
        val original = ("id,lat,lon,rssi\n" + "aa:bb:cc:dd:ee:01,34.360000,-86.290000,-61\n".repeat(80))
            .toByteArray(Charsets.UTF_8)
        val cap = PeerBudget.cap(23)
        val plan = roundTrip(original, cap)
        assertTrue(plan.info.gzip)
        assertTrue(plan.parts.isNotEmpty())
        assertTrue(plan.parts.size <= PeerFiles.MAX_PARTS)
        for (part in plan.parts) {
            val message = PeerProtocol.Message(
                kind = PeerProtocol.KIND_FILE,
                id = "abc123",
                name = "Pixel 8 Pro",
                at = Long.MAX_VALUE,
                share = PeerProtocol.SHARE_OWN,
                filePart = part,
            )
            assertTrue(
                "part message ${messageSize(message)} over cap $cap",
                messageSize(message) <= cap,
            )
        }
        val header = PeerProtocol.Message(
            kind = PeerProtocol.KIND_FILE,
            id = "abc123",
            name = "X".repeat(24),
            at = Long.MAX_VALUE,
            share = PeerProtocol.SHARE_OWN,
            fileInfo = plan.info,
        )
        assertTrue("header ${messageSize(header)} over cap $cap", messageSize(header) <= cap)
        val unpacked = PeerFiles.unpack(plan.info, plan.parts.map { it.data })
        assertTrue(unpacked is PeerFiles.Unpack.Ok)
        assertArrayEquals(original, (unpacked as PeerFiles.Unpack.Ok).bytes)
    }

    @Test
    fun `a binary file round trips without gzip and keeps its bytes`() {
        val original = ByteArray(4_096).also { java.util.Random(7).nextBytes(it) }
        val plan = roundTrip(original, PeerBudget.cap(517))
        assertFalse(plan.info.gzip)
        val unpacked = PeerFiles.unpack(plan.info, plan.parts.map { it.data })
        assertTrue(unpacked is PeerFiles.Unpack.Ok)
        assertArrayEquals(original, (unpacked as PeerFiles.Unpack.Ok).bytes)
    }

    @Test
    fun `a file confirmation fits the narrowest link`() {
        val ack = PeerProtocol.Message(
            kind = PeerProtocol.KIND_FILE,
            id = "abc123",
            name = "X".repeat(24),
            at = Long.MAX_VALUE,
            share = PeerProtocol.SHARE_OWN,
            fileAck = PeerProtocol.FileAck(
                id = "X".repeat(24),
                ok = false,
                why = "the receiver could not save the file",
            ),
        )
        assertTrue(messageSize(ack) <= PeerBudget.cap(23))
    }

    @Test
    fun `an empty file still travels as one part`() {
        val plan = roundTrip(ByteArray(0), PeerBudget.cap(517))
        assertEquals(1, plan.parts.size)
        val unpacked = PeerFiles.unpack(plan.info, plan.parts.map { it.data })
        assertTrue(unpacked is PeerFiles.Unpack.Ok)
        assertArrayEquals(ByteArray(0), (unpacked as PeerFiles.Unpack.Ok).bytes)
    }

    @Test
    fun `a damaged part is refused instead of saved`() {
        val original = ("line of text\n".repeat(120)).toByteArray(Charsets.UTF_8)
        val plan = roundTrip(original, PeerBudget.cap(23))
        val parts = plan.parts.map { it.data }.toMutableList()
        val first = parts[0]
        if (first.isNotEmpty()) {
            parts[0] = first.dropLast(1) + if (first.last() == 'A') 'B' else 'A'
        }
        assertTrue(PeerFiles.unpack(plan.info, parts) is PeerFiles.Unpack.Refused)
    }

    @Test
    fun `a file over the limit is refused with a reason`() {
        val plan = PeerFiles.plan(
            name = "big.bin",
            mime = "application/octet-stream",
            bytes = ByteArray(PeerFiles.MAX_BYTES + 1),
            cap = PeerBudget.cap(517),
        )
        assertTrue(plan is PeerFiles.Plan.Refused)
        assertTrue((plan as PeerFiles.Plan.Refused).why.contains("larger than"))
    }

    @Test
    fun `unsafe names are reduced to one safe file name and duplicates get a number`() {
        assertEquals("secret.txt", PeerFiles.safeName("../../secret.txt"))
        assertEquals("shared-file.bin", PeerFiles.safeName("..."))
        assertEquals("_CON", PeerFiles.safeName("CON"))
        assertEquals("_nul.txt", PeerFiles.safeName("nul.txt"))
        assertEquals("console.txt", PeerFiles.safeName("console.txt"))
        val dir = Files.createTempDirectory("peer-files-test").toFile()
        try {
            val first = File(dir, "report.csv").apply { writeText("one") }
            val second = PeerFiles.uniqueFile(dir, "../report.csv")
            assertEquals("report-2.csv", second.name)
            assertFalse(second.exists())
            assertTrue(first.exists())
            first.delete()
        } finally {
            dir.deleteRecursively()
        }
    }
}
