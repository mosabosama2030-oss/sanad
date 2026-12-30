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

    /** The schema versions this build can open. A backup carrying a newer one is refused. */
    fun supported(): Map<String, Int> = mapOf(
        BackupContainer.APP_DB to 4,
        BackupContainer.MEMORY_DB to 1,
    )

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
    fun backup(context: Context, out: File, logicalJson: String, now: Long = System.currentTimeMillis()): Manifest {
        val parts = ArrayList<File>()
        val described = ArrayList<DbPart>()
        for (name in BackupContainer.REQUIRED) {
            val db = file(context, name)
            checkpoint(db)
            val part = BackupContainer.describe(
                name = name,
                schemaVersion = supported()[name] ?: 0,
                db = db,
                tables = tableCounts(db),
            )
            described.add(part)
            parts.add(db)
            for (suffix in listOf("-wal", "-shm")) {
                val side = File(db.path + suffix)
                if (side.exists() && side.length() > 0) parts.add(side)
            }
        }
        val logicalBytes = logicalJson.toByteArray()
        val manifest = Manifest(
            createdAt = now,
            versionCode = 0,
            versionName = "",
            databases = described,
            logical = LogicalPart(
                bytes = logicalBytes.size.toLong(),
                segments = described.firstOrNull { it.name == BackupContainer.MEMORY_DB }?.tables?.get("segment") ?: 0,
            ),
        )
        val entries = LinkedHashMap<String, File>()
        for (part in described) {
            entries[BackupContainer.dbEntry(part.name)] = file(context, part.name)
            for (suffix in listOf("-wal", "-shm")) {
                val side = file(context, part.name + suffix)
                if (side.exists() && side.length() > 0) entries[BackupContainer.dbEntry(part.name) + suffix] = side
            }
        }
        BackupContainer.write(out, manifest, entries, logicalBytes)
        return manifest
    }

    /**
     * Restore both files, or neither. The caller closes Room through onClose and reopens after Ok.
     */
    fun restore(context: Context, zip: File, onClose: () -> Unit = {}): BackupContainer.Result =
        BackupContainer.restore(
            zip = zip,
            databasesDir = databasesDir(context),
            supported = supported(),
            tableCounts = { tableCounts(it) },
            onClose = onClose,
        )
}
