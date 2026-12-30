/*
 * The Android side of the backup container: the file paths, the schema versions this build opens,
 * the row counts read from a database file, and the two calls the UI makes.
 *
 * Kept apart from BackupContainer.kt so the format checks stay JVM-testable. Nothing here decides
 * whether a restore is allowed; it only supplies what that decision needs.
 */
package io.shubham0204.smollmandroid.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

object BackupFiles {

    /**
     * The schema versions this build can open, read from the @Database annotations instead of being
     * written out a second time here. A version bumped in one of those files and not in this one
     * would make the app refuse its own backups as "from a newer build".
     */
    fun supported(): Map<String, Int> = mapOf(
        BackupContainer.APP_DB to roomVersion(AppRoomDatabase::class.java),
        BackupContainer.MEMORY_DB to roomVersion(MemoryDb::class.java),
    )

    private fun roomVersion(database: Class<*>): Int =
        database.getAnnotation(androidx.room.Database::class.java)?.version ?: 0

    fun databasesDir(context: Context): File =
        context.getDatabasePath(BackupContainer.APP_DB).parentFile
            ?: throw IllegalStateException("no databases directory")

    fun file(context: Context, name: String): File = context.getDatabasePath(name)

    /**
     * Row count per table, read from the file itself rather than from a hardcoded list, so a table
     * added by a later migration is described by the manifest instead of silently ignored.
     */
    fun tableCounts(db: File): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        val database = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val tables = ArrayList<String>()
            database.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' " +
                    "AND name NOT LIKE 'sqlite_%' AND name != 'room_master_table'",
                null,
            ).use { c ->
                while (c.moveToNext()) tables.add(c.getString(0))
            }
            for (table in tables) {
                database.rawQuery("SELECT COUNT(*) FROM \"$table\"", null).use { c ->
                    counts[table] = if (c.moveToFirst()) c.getInt(0) else 0
                }
            }
        } finally {
            database.close()
        }
        return counts
    }

    /**
     * Checkpoint first. Without it the .db file alone is missing the newest rows - exactly the data a
     * backup exists to keep - because they are still in the -wal file.
     */
    fun checkpoint(db: File) {
        if (!db.exists()) return
        try {
            val database = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            } finally {
                database.close()
            }
        } catch (e: Exception) {
            // A checkpoint that cannot run must not silently produce a stale copy; the caller sees
            // the failure in the -wal entry the manifest then carries.
        }
    }

    /**
     * Write one container holding both databases and the logical snapshot.
     *
     * @param logicalJson Backup.export's snapshot for the memory store.
     */
    fun backup(
        context: Context,
        out: File,
        logicalJson: String,
        now: Long = System.currentTimeMillis(),
        versionCode: Int = 0,
        versionName: String = "",
    ): Manifest {
        val scratch = File(out.parentFile ?: context.cacheDir, "backup-src-${System.nanoTime()}")
        if (!scratch.mkdirs()) throw IllegalStateException("no scratch directory for the backup")
        try {
            val described = ArrayList<DbPart>()
            val entries = LinkedHashMap<String, File>()
            for (name in BackupContainer.REQUIRED) {
                val live = file(context, name)
                // The newest rows are still in the -wal file; the checkpoint moves them into the
                // .db so the copy carries them.
                checkpoint(live)
                // Copy first, then describe the copy. Describing the live file and zipping it
                // afterwards is how a backup came out with a manifest that no longer matched its
                // own bytes: the checkpoint in between rewrote the file, and the restore refused
                // the container as changed in transit.
                val copy = File(scratch, name)
                live.copyTo(copy, overwrite = true)
                for (suffix in listOf("-wal", "-shm")) {
                    val side = File(live.path + suffix)
                    if (side.exists() && side.length() > 0) {
                        side.copyTo(File(scratch, name + suffix), overwrite = true)
                    }
                }
                val part =
                    BackupContainer.describe(
                        name = name,
                        schemaVersion = supported()[name] ?: 0,
                        db = copy,
                        tables = tableCounts(copy),
                    )
                described.add(part)
                entries[BackupContainer.dbEntry(name)] = copy
                for (suffix in listOf("-wal", "-shm")) {
                    val side = File(scratch, name + suffix)
                    if (side.exists() && side.length() > 0) {
                        entries[BackupContainer.dbEntry(name) + suffix] = side
                    }
                }
            }
            val logicalBytes = logicalJson.toByteArray()
            val manifest =
                Manifest(
                    createdAt = now,
                    versionCode = versionCode,
                    versionName = versionName,
                    databases = described,
                    logical =
                        LogicalPart(
                            bytes = logicalBytes.size.toLong(),
                            segments =
                                described.firstOrNull { it.name == BackupContainer.MEMORY_DB }
                                    ?.tables?.get("segment") ?: 0,
                        ),
                )
            BackupContainer.write(out, manifest, entries, logicalBytes)
            // Read the written file back before saying it was saved. A container this build's own
            // restore would refuse is a failure here, not a success with a problem on the next phone.
            val problem = BackupContainer.verify(out, supported(), { tableCounts(it) })
            if (problem != null) {
                out.delete()
                throw IllegalStateException(problem)
            }
            return manifest
        } finally {
            scratch.deleteRecursively()
        }
    }

    /**
     * Restore both files, or neither. The caller closes Room through onClose and reopens after Ok.
     */
    fun restore(context: Context, zip: File, onClose: () -> Unit): BackupContainer.Result =
        BackupContainer.restore(
            zip = zip,
            databasesDir = databasesDir(context),
            supported = supported(),
            tableCounts = { tableCounts(it) },
            onClose = onClose,
            // Only the chat database has migrations to bring an older file forward. The memory
            // database has none, so an older memory file must be refused here rather than accepted
            // and then refused by Room on the next launch.
            upgradable = setOf(BackupContainer.APP_DB),
        )
}
