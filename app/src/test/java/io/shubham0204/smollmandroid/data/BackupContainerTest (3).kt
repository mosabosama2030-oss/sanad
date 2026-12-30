package io.shubham0204.smollmandroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The backup container's rules, on a plain JVM: no Android, no SQLite, no phone.
 *
 * The decision that matters is whether a restore is allowed to touch his data. That decision is
 * made here, so it is tested here. The databases in this test are text files standing in for SQLite
 * files - the container never parses them, it checks sizes, hashes and the counts it is handed - and
 * the row counts come from a lambda that reads "table=count" lines, standing in for SqliteCounts.
 */
class BackupContainerTest {

    private fun tempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "backup-container-test-${System.nanoTime()}").apply { mkdirs() }

    /** A stand-in database file: "table=count" lines. */
    private fun fakeDb(dir: File, name: String, vararg tables: Pair<String, Int>): File {
        val f = File(dir, name)
        f.writeText(tables.joinToString("\n") { "${it.first}=${it.second}" } + "\n")
        return f
    }

    private val counts: (File) -> Map<String, Int> = { f ->
        f.readLines().filter { it.contains("=") }.associate {
            it.substringBefore("=") to it.substringAfter("=").trim().toInt()
        }
    }

    private fun zipOf(entries: Map<String, ByteArray>): File {
        val out = File(System.getProperty("java.io.tmpdir"), "container-${System.nanoTime()}.zip")
        ZipOutputStream(out.outputStream()).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out
    }

    /** A real container, built by the code under test, plus the source files it was built from. */
    private class Built(val zip: File, val manifest: Manifest, val src: File)

    private fun build(manifest: Manifest? = null, includeMemory: Boolean = true): Built {
        val src = tempDir()
        val app = fakeDb(src, BackupContainer.APP_DB, "Chat" to 2, "ChatMessage" to 9)
        val mem = fakeDb(src, BackupContainer.MEMORY_DB, "segment" to 4, "fact" to 1)
        val logical = """{"version":1,"segments":[]}""".toByteArray()
        val described = ArrayList<DbPart>()
        described.add(BackupContainer.describe(BackupContainer.APP_DB, 4, app, counts(app)))
        described.add(BackupContainer.describe(BackupContainer.MEMORY_DB, 1, mem, counts(mem)))
        val m = manifest ?: Manifest(
            createdAt = 1,
            databases = described,
            logical = LogicalPart(bytes = logical.size.toLong()),
        )
        val entries = LinkedHashMap<String, File>()
        entries[BackupContainer.dbEntry(BackupContainer.APP_DB)] = app
        if (includeMemory) entries[BackupContainer.dbEntry(BackupContainer.MEMORY_DB)] = mem
        val zip = File(src, "backup.zip")
        BackupContainer.write(zip, m, entries, logical)
        return Built(zip, m, src)
    }

    private fun supported() = mapOf(BackupContainer.APP_DB to 4, BackupContainer.MEMORY_DB to 1)

    @Test
    fun anOlderMemoryDatabaseIsRefusedBecauseNothingCanUpgradeIt() {
        // The chat database has migrations, the memory database has none. Accepting an older memory
        // file here would put a database on the phone that Room refuses to open on the next launch.
        val src = tempDir()
        val app = fakeDb(src, BackupContainer.APP_DB, "Chat" to 1)
        val mem = fakeDb(src, BackupContainer.MEMORY_DB, "segment" to 1)
        val described = ArrayList<DbPart>()
        described.add(BackupContainer.describe(BackupContainer.APP_DB, 4, app, counts(app)))
        described.add(BackupContainer.describe(BackupContainer.MEMORY_DB, 0, mem, counts(mem)))
        val logical = "{}".toByteArray()
        val manifest = Manifest(createdAt = 1, databases = described, logical = LogicalPart(bytes = logical.size.toLong()))
        val entries = linkedMapOf(
            BackupContainer.dbEntry(BackupContainer.APP_DB) to app,
            BackupContainer.dbEntry(BackupContainer.MEMORY_DB) to mem,
        )
        val zip = File(src, "older-memory.zip")
        BackupContainer.write(zip, manifest, entries, logical)
        val r = BackupContainer.restore(zip, tempDir(), supported(), counts, upgradable = setOf(BackupContainer.APP_DB))
        assertTrue(r is BackupContainer.Result.Refused)
        assertEquals(BackupContainer.OLDER_SCHEMA, (r as BackupContainer.Result.Refused).message)
    }

    @Test
    fun anOlderChatDatabaseIsAcceptedBecauseItCanBeUpgraded() {
        val src = tempDir()
        val app = fakeDb(src, BackupContainer.APP_DB, "Chat" to 1)
        val mem = fakeDb(src, BackupContainer.MEMORY_DB, "segment" to 1)
        val described = ArrayList<DbPart>()
        described.add(BackupContainer.describe(BackupContainer.APP_DB, 3, app, counts(app)))
        described.add(BackupContainer.describe(BackupContainer.MEMORY_DB, 1, mem, counts(mem)))
        val logical = "{}".toByteArray()
        val manifest = Manifest(createdAt = 1, databases = described, logical = LogicalPart(bytes = logical.size.toLong()))
        val entries = linkedMapOf(
            BackupContainer.dbEntry(BackupContainer.APP_DB) to app,
            BackupContainer.dbEntry(BackupContainer.MEMORY_DB) to mem,
        )
        val zip = File(src, "older-chat.zip")
        BackupContainer.write(zip, manifest, entries, logical)
        val r = BackupContainer.restore(zip, tempDir(), supported(), counts)
        assertTrue(r is BackupContainer.Result.Ok)
    }

    @Test
    fun verifyAcceptsTheContainerTheWriterJustWrote() {
        val built = build()
        assertEquals(null, BackupContainer.verify(built.zip, supported(), counts))
    }

    @Test
    fun verifyRejectsAContainerWhoseBytesNoLongerMatchItsManifest() {
        // The export reports success only after this check, so this is the case that used to be
        // called "saved" and then refused by the restore as changed in transit.
        val built = build()
        val tampered = File(built.src, "tampered.zip")
        ZipFile(built.zip).use { z ->
            ZipOutputStream(tampered.outputStream()).use { out ->
                for (entry in z.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    val bytes = z.getInputStream(entry).use { it.readBytes() }
                    if (entry.name == BackupContainer.dbEntry(BackupContainer.APP_DB)) {
                        out.write(bytes + "extra".toByteArray())
                    } else {
                        out.write(bytes)
                    }
                    out.closeEntry()
                }
            }
        }
        assertEquals(BackupContainer.CHANGED_IN_TRANSIT, BackupContainer.verify(tampered, supported(), counts))
    }

    @Test
    fun manifestDescribesTheFileThatExists() {
        val src = tempDir()
        val app = fakeDb(src, BackupContainer.APP_DB, "Chat" to 3, "ChatMessage" to 12)
        val part = BackupContainer.describe(BackupContainer.APP_DB, 4, app, counts(app))
        assertEquals(app.length(), part.bytes)
        assertEquals(BackupContainer.sha256(app), part.sha256)
        assertEquals(3, part.tables["Chat"])
        assertEquals(12, part.tables["ChatMessage"])
        assertEquals(4, part.schemaVersion)
        // A wal that holds nothing is not carried as an empty part.
        assertEquals(0L, part.wal.bytes)
    }

    @Test
    fun manifestSurvivesTheRoundTripThroughTheZip() {
        val built = build()
        val read = BackupContainer.readManifest(built.zip)
        assertNotNull(read)
        assertEquals(2, read!!.databases.size)
        assertEquals(4, read.databases.first { it.name == BackupContainer.APP_DB }.schemaVersion)
        assertEquals(1, read.databases.first { it.name == BackupContainer.MEMORY_DB }.schemaVersion)
    }

    @Test
    fun restoreRefusesAZipThatIsNotABackup() {
        val target = tempDir()
        fakeDb(target, BackupContainer.APP_DB, "Chat" to 1)
        val notABackup = zipOf(mapOf("hello.txt" to "x".toByteArray()))
        val r = BackupContainer.restore(notABackup, target, supported(), counts)
        assertTrue(r is BackupContainer.Result.Refused)
        assertEquals(BackupContainer.NOT_A_BACKUP, (r as BackupContainer.Result.Refused).message)
    }

    @Test
    fun restoreRefusesAMissingMemoryDatabaseAndNamesIt() {
        val target = tempDir()
        val app = fakeDb(target, BackupContainer.APP_DB, "Chat" to 1)
        val before = app.readText()
        val built = build(includeMemory = false)
        val r = BackupContainer.restore(built.zip, target, supported(), counts)
        assertTrue(r is BackupContainer.Result.Refused)
        val refused = r as BackupContainer.Result.Refused
        assertEquals(BackupContainer.MISSING_MEMORY_DB, refused.message)
        assertEquals(BackupContainer.MEMORY_DB, refused.missing)
        // The check ran before anything moved.
        assertEquals(before, app.readText())
    }

    @Test
    fun restoreRefusesASchemaNewerThanThisBuild() {
        val target = tempDir()
        fakeDb(target, BackupContainer.APP_DB, "Chat" to 1)
        val built = build()
        val newer = built.manifest.copy(
            databases = built.manifest.databases.map {
                if (it.name == BackupContainer.MEMORY_DB) it.copy(schemaVersion = 2) else it
            },
        )
        val src = tempDir()
        val app = fakeDb(src, BackupContainer.APP_DB, "Chat" to 2, "ChatMessage" to 9)
        val mem = fakeDb(src, BackupContainer.MEMORY_DB, "segment" to 4, "fact" to 1)
        val zip = File(src, "newer.zip")
        BackupContainer.write(
            zip,
            newer,
            mapOf(
                BackupContainer.dbEntry(BackupContainer.APP_DB) to app,
                BackupContainer.dbEntry(BackupContainer.MEMORY_DB) to mem,
            ),
            """{"version":1}""".toByteArray(),
        )
        val r = BackupContainer.restore(zip, target, supported(), counts)
        assertTrue(r is BackupContainer.Result.Refused)
        assertEquals(BackupContainer.NEWER_SCHEMA, (r as BackupContainer.Result.Refused).message)
    }

    @Test
    fun restoreRefusesBytesThatDoNotMatchTheManifest() {
        val target = tempDir()
        val app = fakeDb(target, BackupContainer.APP_DB, "Chat" to 1)
        val before = app.readText()
        val built = build()
        val wrongSize = built.manifest.copy(
            databases = built.manifest.databases.map {
                if (it.name == BackupContainer.APP_DB) it.copy(bytes = it.bytes + 1) else it
            },
        )
        val src = tempDir()
        val appSrc = fakeDb(src, BackupContainer.APP_DB, "Chat" to 2, "ChatMessage" to 9)
        val memSrc = fakeDb(src, BackupContainer.MEMORY_DB, "segment" to 4, "fact" to 1)
        val zip = File(src, "wrong-size.zip")
        BackupContainer.write(
            zip,
            wrongSize,
            mapOf(
                BackupContainer.dbEntry(BackupContainer.APP_DB) to appSrc,
                BackupContainer.dbEntry(BackupContainer.MEMORY_DB) to memSrc,
            ),
            """{"version":1}""".toByteArray(),
        )
        val r = BackupContainer.restore(zip, target, supported(), counts)
        assertTrue(r is BackupContainer.Result.Refused)
        assertEquals(BackupContainer.CHANGED_IN_TRANSIT, (r as BackupContainer.Result.Refused).message)
        assertEquals(before, app.readText())
    }

    @Test
    fun restoreRefusesRowCountsThatDoNotMatchTheManifest() {
        val target = tempDir()
        fakeDb(target, BackupContainer.APP_DB, "Chat" to 1)
        val built = build()
        val wrongCounts = built.manifest.copy(
            databases = built.manifest.databases.map {
                if (it.name == BackupContainer.APP_DB) it.copy(tables = mapOf("Chat" to 99, "ChatMessage" to 9)) else it
            },
        )
        val src = tempDir()
        val appSrc = fakeDb(src, BackupContainer.APP_DB, "Chat" to 2, "ChatMessage" to 9)
        val memSrc = fakeDb(src, BackupContainer.MEMORY_DB, "segment" to 4, "fact" to 1)
        val zip = File(src, "wrong-counts.zip")
        BackupContainer.write(
            zip,
            wrongCounts,
            mapOf(
                BackupContainer.dbEntry(BackupContainer.APP_DB) to appSrc,
                BackupContainer.dbEntry(BackupContainer.MEMORY_DB) to memSrc,
            ),
            """{"version":1}""".toByteArray(),
        )
        val r = BackupContainer.restore(zip, target, supported(), counts)
        assertTrue(r is BackupContainer.Result.Refused)
        val refused = r as BackupContainer.Result.Refused
        assertEquals(BackupContainer.COUNTS_DIFFER, refused.message)
        assertTrue(refused.detail.contains("Chat"))
    }

    @Test
    fun restoreSwapsBothFilesAndLeavesNothingBehind() {
        val target = tempDir()
        val oldApp = fakeDb(target, BackupContainer.APP_DB, "Chat" to 1)
        val oldMem = fakeDb(target, BackupContainer.MEMORY_DB, "segment" to 0)
        File(target, BackupContainer.APP_DB + "-wal").writeText("stale wal")
        val built = build()

        var closed = false
        val r = BackupContainer.restore(built.zip, target, supported(), counts) { closed = true }

        assertTrue(r is BackupContainer.Result.Ok)
        assertEquals(listOf(BackupContainer.APP_DB, BackupContainer.MEMORY_DB), (r as BackupContainer.Result.Ok).restored)
        assertTrue("the databases must be closed before the swap", closed)
        assertEquals(counts(File(built.src, BackupContainer.APP_DB)), counts(oldApp))
        assertEquals(counts(File(built.src, BackupContainer.MEMORY_DB)), counts(oldMem))
        // No leftover: no .previous, no restore temp directory, no stale wal from the old file.
        assertFalse(File(target, BackupContainer.APP_DB + ".previous").exists())
        assertFalse(File(target, BackupContainer.MEMORY_DB + ".previous").exists())
        assertFalse(File(target, BackupContainer.APP_DB + "-wal").exists())
        assertTrue(target.listFiles()!!.none { it.name.startsWith("restore-tmp-") })
    }
}
