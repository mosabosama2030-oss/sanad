/*
 * One file he can move to a new phone, and one file a restore can refuse.
 *
 * The app keeps two SQLite files: "app-database" (chats, messages, folders, tasks, models) and
 * "sanad-memory-database" (the memory tables). Exporting them separately means they can be copied at
 * two different moments, so a restore can put a memory row in front of a message that is gone. This
 * container carries both, plus the logical memory snapshot, plus a manifest that says what each part
 * is, in one zip written in one call.
 *
 * The two parts are not duplicates:
 *   databases/<name>     the SQLite files byte for byte - an exact restore
 *   logical/memory.json  Backup.export's snapshot - something that survives a schema change
 *
 * The format is written down in docs/backup-container.md. This file is the only implementation of
 * it, and it has no Android imports on purpose: the checks that decide whether a restore is allowed
 * to touch his data are proven on a JVM, not on a phone.
 *
 * Do not add an Android type to this file. SQLite counting lives in SqliteCounts.kt and is injected.
 */
package io.shubham0204.smollmandroid.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@Serializable
data class FilePart(val bytes: Long = 0, val sha256: String = "")

@Serializable
data class DbPart(
    val name: String = "",
    /** The Room version of the file when it was copied. A restore refuses anything newer than this build opens. */
    val schemaVersion: Int = 0,
    val bytes: Long = 0,
    val sha256: String = "",
    val wal: FilePart = FilePart(),
    val shm: FilePart = FilePart(),
    /** Row count per table, read from sqlite_master at backup time so the manifest describes the real file. */
    val tables: Map<String, Int> = emptyMap(),
)

@Serializable
data class LogicalPart(
    val schema: Int = 1,
    val bytes: Long = 0,
    val segments: Int = 0,
    val facts: Int = 0,
    val versions: Int = 0,
)

@Serializable
data class Manifest(
    val format: Int = BackupContainer.FORMAT,
    val createdAt: Long = 0,
    val versionCode: Int = 0,
    val versionName: String = "",
    val databases: List<DbPart> = emptyList(),
    val logical: LogicalPart = LogicalPart(),
)

object BackupContainer {

    const val FORMAT = 1
    const val APP_DB = "app-database"
    const val MEMORY_DB = "sanad-memory-database"
    const val MANIFEST = "manifest.json"
    const val LOGICAL = "logical/memory.json"

    val REQUIRED = listOf(APP_DB, MEMORY_DB)

    fun dbEntry(name: String): String = "databases/$name"

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    /**
     * What a restore did, or why it did nothing.
     *
     * Refused carries the sentence shown to him. Every refusal means the device was not touched: the
     * checks all run before the first file is moved, and the move itself is undone on failure.
     */
    sealed class Result {
        data class Ok(val manifest: Manifest, val restored: List<String>) : Result()
        data class Refused(
            val message: String,
            val missing: String? = null,
            val detail: String = "",
        ) : Result()
    }

    const val NOT_A_BACKUP = "الملف مش نسخة احتياطية. مغيرتش حاجة."
    const val MISSING_APP_DB = "النسخة ناقصة قاعدة بيانات المحادثات. مغيرتش حاجة."
    const val MISSING_MEMORY_DB = "النسخة ناقصة قاعدة بيانات الذاكرة. مغيرتش حاجة."
    const val NEWER_SCHEMA = "النسخة دي من إصدار أحدث من التطبيق. حدّث التطبيق الأول."
    const val CHANGED_IN_TRANSIT = "الملف اتغيّر وهو بيتنقل. مغيرتش حاجة."
    const val COUNTS_DIFFER = "عدد السجلات مش زي اللي في النسخة. مغيرتش حاجة."
    const val SWAP_FAILED = "مقدرتش أستبدل قواعد البيانات. رجّعت اللي كان. مغيرتش حاجة."
    const val OLDER_SCHEMA = "النسخة دي من إصدار أقدم والتطبيق مش قادر يرقّيها. مغيرتش حاجة."
    const val ROLLBACK_FAILED = "وقف نص الطريق ومقدرتش أرجّع كل الملفات. الملفات دي ممكن تكون ناقصة:"

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** The manifest entry for one database file as it exists on disk, right now. */
    fun describe(name: String, schemaVersion: Int, db: File, tables: Map<String, Int>): DbPart {
        val wal = File(db.path + "-wal")
        val shm = File(db.path + "-shm")
        return DbPart(
            name = name,
            schemaVersion = schemaVersion,
            bytes = db.length(),
            sha256 = sha256(db),
            wal = if (wal.exists() && wal.length() > 0) FilePart(wal.length(), sha256(wal)) else FilePart(),
            shm = if (shm.exists() && shm.length() > 0) FilePart(shm.length(), sha256(shm)) else FilePart(),
            tables = tables,
        )
    }

    /**
     * Write the container. The manifest goes in first: a zip that fails halfway then has no manifest
     * and reads as "not a backup", rather than as a backup with tables missing.
     */
    fun write(
        out: File,
        manifest: Manifest,
        parts: Map<String, File>,
        logical: ByteArray,
    ) {
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".part")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.encodeToString(Manifest.serializer(), manifest).toByteArray())
            zip.closeEntry()
            for ((entryName, file) in parts) {
                zip.putNextEntry(ZipEntry(entryName))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry(LOGICAL))
            zip.write(logical)
            zip.closeEntry()
        }
        if (!tmp.renameTo(out)) {
            out.delete()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun readManifest(zip: File): Manifest? = try {
        ZipFile(zip).use { z ->
            val entry = z.getEntry(MANIFEST) ?: return null
            z.getInputStream(entry).use { input ->
                json.decodeFromString(Manifest.serializer(), input.readBytes().decodeToString())
            }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Restore, in the only order that cannot leave him with half a backup.
     *
     * Every check runs against extracted copies in a temp directory inside the databases folder (same
     * volume, so the final move is a rename). Nothing in databases/ is touched until all of them pass.
     *
     * @param supported the schema versions this build can open, by database name.
     * @param tableCounts reads a database file and returns row counts per table; injected so this
     *        class stays free of Android and can be tested.
     * @param onClose closes both Room instances. Called after verification, before the swap; the
     *        caller reopens them afterwards.
     */
    fun restore(
        zip: File,
        databasesDir: File,
        supported: Map<String, Int>,
        tableCounts: (File) -> Map<String, Int>,
        /**
         * Databases whose older files this build can bring forward when Room opens them. Anything
         * not listed has to match this build's version exactly: an older file with no migration
         * would be accepted here and then fail to open on the phone.
         */
        upgradable: Set<String> = setOf(APP_DB),
        onClose: () -> Unit = {},
    ): Result {
        val manifest = readManifest(zip) ?: return Result.Refused(NOT_A_BACKUP)
        checkManifest(manifest, supported, upgradable)?.let { return it }

        databasesDir.mkdirs()
        val temp = File(databasesDir, "restore-tmp-${System.currentTimeMillis()}")
        if (!temp.mkdirs()) return Result.Refused(SWAP_FAILED, detail = "temp dir")

        try {
            extractAndCheck(zip, manifest, temp, tableCounts)?.let { return it }

            onClose()

            val moved = ArrayList<Pair<File, File>>()
            val placed = ArrayList<File>()
            try {
                for (name in manifest.databases.map { it.name }) {
                    for (suffix in listOf("", "-wal", "-shm")) {
                        val current = File(databasesDir, name + suffix)
                        if (current.exists()) {
                            val aside = File(databasesDir, name + suffix + ".previous")
                            aside.delete()
                            if (!current.renameTo(aside)) throw IOException("aside $current")
                            moved.add(current to aside)
                        }
                    }
                }
                for (name in manifest.databases.map { it.name }) {
                    for (suffix in listOf("", "-wal", "-shm")) {
                        val src = File(temp, name + suffix)
                        if (!src.exists()) continue
                        val dst = File(databasesDir, name + suffix)
                        if (!src.renameTo(dst)) throw IOException("place $dst")
                        placed.add(dst)
                    }
                }
            } catch (e: Exception) {
                for (f in placed) f.delete()
                // Putting the old files back can fail too, and then the device is half restored.
                // Saying "nothing changed" at that point would be the one lie this file must never
                // tell, so the renames are checked and the names are reported.
                val stuck = ArrayList<String>()
                for ((current, aside) in moved) {
                    if (aside.exists() && !aside.renameTo(current)) stuck.add(current.name)
                }
                return Result.Refused(
                    if (stuck.isEmpty()) SWAP_FAILED else ROLLBACK_FAILED,
                    detail = if (stuck.isEmpty()) (e.message ?: "") else stuck.joinToString(", "),
                )
            }
            for ((_, aside) in moved) aside.delete()

            return Result.Ok(manifest, manifest.databases.map { it.name })
        } finally {
            temp.deleteRecursively()
        }
    }

    /**
     * The checks that need only the manifest: format, the two required databases, and a schema
     * version this build can open. Newer is always refused; older only for a database that has
     * migrations to bring it forward.
     */
    fun checkManifest(
        manifest: Manifest,
        supported: Map<String, Int>,
        upgradable: Set<String> = setOf(APP_DB),
    ): Result.Refused? {
        if (manifest.format > FORMAT) return Result.Refused(NEWER_SCHEMA, detail = "format ${manifest.format}")
        for (name in REQUIRED) {
            if (manifest.databases.none { it.name == name }) {
                return Result.Refused(
                    if (name == APP_DB) MISSING_APP_DB else MISSING_MEMORY_DB,
                    missing = name,
                )
            }
        }
        for (part in manifest.databases) {
            val openable = supported[part.name] ?: return Result.Refused(NOT_A_BACKUP, missing = part.name)
            if (part.schemaVersion > openable) {
                return Result.Refused(NEWER_SCHEMA, detail = "${part.name} v${part.schemaVersion} > v$openable")
            }
            if (part.schemaVersion < openable && part.name !in upgradable) {
                return Result.Refused(OLDER_SCHEMA, detail = "${part.name} v${part.schemaVersion} < v$openable")
            }
        }
        return null
    }

    /**
     * Extract every part into [temp] and check the bytes and the row counts against the manifest.
     * Nothing outside [temp] is touched, which is what lets the writer run the same checks before
     * it calls a file saved.
     */
    private fun extractAndCheck(
        zip: File,
        manifest: Manifest,
        temp: File,
        tableCounts: (File) -> Map<String, Int>,
    ): Result? {
            ZipFile(zip).use { z ->
                for (part in manifest.databases) {
                    for (suffix in listOf("", "-wal", "-shm")) {
                        val entryName = dbEntry(part.name) + suffix
                        val entry = z.getEntry(entryName) ?: continue
                        val target = File(temp, part.name + suffix)
                        z.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
                    }
                    // A required database whose bytes are not in the zip is a broken backup, not a
                    // restore with defaults.
                    val copied = File(temp, part.name)
                    if (!copied.exists()) {
                        return Result.Refused(
                            if (part.name == APP_DB) MISSING_APP_DB else MISSING_MEMORY_DB,
                            missing = part.name,
                        )
                    }
                    if (copied.length() != part.bytes || sha256(copied) != part.sha256) {
                        return Result.Refused(CHANGED_IN_TRANSIT, detail = part.name)
                    }
                    val counts = tableCounts(copied)
                    val mismatch = part.tables.entries.firstOrNull { (table, rows) -> (counts[table] ?: 0) != rows }
                    if (mismatch != null) {
                        return Result.Refused(
                            COUNTS_DIFFER,
                            detail = "${part.name}.${mismatch.key}: ${counts[mismatch.key] ?: 0} != ${mismatch.value}",
                        )
                    }
                }

                // The logical part has to be there and has to be the bytes the manifest names. Its
                // content rules (empty over a non-empty store) belong to Backup.restore.
                val logicalEntry = z.getEntry(LOGICAL) ?: return Result.Refused(NOT_A_BACKUP, missing = LOGICAL)
                val logicalBytes = z.getInputStream(logicalEntry).use { it.readBytes() }
                if (logicalBytes.size.toLong() != manifest.logical.bytes) {
                    return Result.Refused(CHANGED_IN_TRANSIT, detail = LOGICAL)
                }
            }
        return null
    }

    /**
     * Read a written container back and say what is wrong with it, or null when it is exactly what
     * its manifest says. Used after writing a backup, so "saved" is never said about a file this
     * same build's restore would refuse.
     */
    fun verify(
        zip: File,
        supported: Map<String, Int>,
        tableCounts: (File) -> Map<String, Int>,
        upgradable: Set<String> = setOf(APP_DB),
    ): String? {
        val manifest = readManifest(zip) ?: return NOT_A_BACKUP
        checkManifest(manifest, supported, upgradable)?.let { return it.message }
        val temp = File(System.getProperty("java.io.tmpdir") ?: ".", "sanad-verify-${System.nanoTime()}")
        if (!temp.mkdirs()) return SWAP_FAILED
        return try {
            extractAndCheck(zip, manifest, temp, tableCounts)?.let { (it as Result.Refused).message }
        } finally {
            temp.deleteRecursively()
        }
    }

}
