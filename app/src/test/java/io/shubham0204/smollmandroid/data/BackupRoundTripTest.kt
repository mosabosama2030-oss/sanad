package io.shubham0204.smollmandroid.data

import io.shubham0204.smollmandroid.memory.Backup
import io.shubham0204.smollmandroid.memory.InMemoryStore
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.TOPIC_WORK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * The test the backup exists for, end to end on a JVM: back up, wipe, restore, then read a memory
 * segment out of the restored store and resolve it to the message it came from.
 *
 * The message table is a map here. That is the point of the check: a segment carries a messageUid,
 * not a row id, so the id survives a restore into a different database file. If the uid were missing
 * or empty, the segment would come back as words with no message behind them - a memory that reads
 * correctly and points at nothing.
 */
class BackupRoundTripTest {

    private val uid = "01J8-message-uid-4f2a"
    private val text = "غدًا عندي شغل الساعة ٩"

    private fun store(): Pair<InMemoryStore, MutableMap<String, String>> {
        val store = InMemoryStore()
        val messages = LinkedHashMap<String, String>()
        messages[uid] = text
        store.insertSegment(
            Segment(
                id = 1,
                chatId = 7,
                messageId = 1,
                messageUid = uid,
                userMessage = true,
                text = text,
                day = "2026-12-30",
                ts = 1_767_000_000_000,
                topic = TOPIC_WORK,
            ),
        )
        return store to messages
    }

    @Test
    fun backupWipeRestoreResolvesASegmentToItsMessage() {
        val (store, messages) = store()
        val dir = File(System.getProperty("java.io.tmpdir"), "round-trip-${System.nanoTime()}").apply { mkdirs() }

        // Back up: the logical part is what a schema change can survive, so it travels in the container.
        val logical = Backup.export(store, appSnapshot = """{"chats":1}""")
        val memoryDb = File(dir, BackupContainer.MEMORY_DB).apply { writeText(logical) }
        val manifest = Manifest(
            createdAt = 1,
            databases = listOf(
                BackupContainer.describe(BackupContainer.MEMORY_DB, 1, memoryDb, mapOf("segment" to 1)),
            ),
            logical = LogicalPart(bytes = logical.toByteArray().size.toLong(), segments = 1),
        )
        val zip = File(dir, "backup.zip")
        BackupContainer.write(
            zip,
            manifest,
            mapOf(BackupContainer.dbEntry(BackupContainer.MEMORY_DB) to memoryDb),
            logical.toByteArray(),
        )

        // The container carries the logical part; read it back out of the zip as the app would.
        val carried = ZipFile(zip).use { z ->
            z.getInputStream(z.getEntry(BackupContainer.LOGICAL)).use { it.readBytes().decodeToString() }
        }
        assertEquals(logical, carried)

        // Wipe.
        store.clearAll()
        assertEquals(0, store.segmentCount())

        // Restore.
        val report = Backup.restore(store, carried)
        assertFalse("a restore of a real backup must not be refused", report.refused)

        // Read a memory segment and resolve it to its message.
        val segments = store.recentSegments(10)
        assertEquals(1, segments.size)
        val seg = segments.first()
        assertEquals(text, seg.text)
        assertEquals(uid, seg.messageUid)
        val message = messages[seg.messageUid]
        assertNotNull("the segment must resolve to the message it came from", message)
        assertEquals(text, message)
    }

    @Test
    fun anEmptyFileOverARealStoreIsRefused() {
        val (store, _) = store()
        val report = Backup.restore(store, """{"version":1}""")
        assertTrue(report.refused)
        assertNotNull(report.question)
        // Refused means nothing was cleared.
        assertEquals(1, store.segmentCount())
    }
}
