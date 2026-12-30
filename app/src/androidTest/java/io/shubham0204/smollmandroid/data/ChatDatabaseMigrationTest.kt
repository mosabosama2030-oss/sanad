package io.shubham0204.smollmandroid.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The chat database is the one that goes 3 -> 4 on his phone. The memory database is a new file at
 * version 1 and needs no migration, so this is the only upgrade path that can fail, and it has
 * never run on a device.
 *
 * It needs the exported schemas, which ksp writes into app/schemas/<database>/<version>.json on a
 * successful build. Until app/schemas/4.json is in the tree the test skips rather than failing, so
 * the gate stays honest: a skip says "not checked yet", a pass says "checked".
 *
 * It is an instrumented test because MigrationTestHelper needs a device context. Nothing in this
 * environment can run it - there is no emulator - so it is written, not proven.
 */
@RunWith(AndroidJUnit4::class)
class ChatDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppRoomDatabase::class.java,
    )

    private fun schemaExists(version: Int) =
        File("schemas/${AppRoomDatabase::class.java.simpleName}/$version.json").exists()

    @Test
    fun migratesFrom3To4WithHisRowsIntact() {
        assumeTrue("app/schemas/3.json is not in the tree yet", schemaExists(3) && schemaExists(4))
        helper.createDatabase(TEST_DB, 3).use { db ->
            db.execSQL(
                "INSERT INTO Chat (id, title, dateUsed, folderId, isTask, contextSizeConsumed) " +
                    "VALUES (1, 'chat one', 1700000000000, -1, 0, 0)",
            )
            db.execSQL(
                "INSERT INTO ChatMessage (id, chatId, message, isUserMessage) " +
                    "VALUES (1, 1, 'البنزين بقى 320', 1)",
            )
        }
        helper.runMigrationsAndValidate(TEST_DB, 4, true, MIGRATION_3_4).use { db ->
            db.query("SELECT uid, createdAt FROM ChatMessage WHERE id = 1").use { c ->
                check(c.moveToFirst()) { "the message did not survive 3 -> 4" }
                check(c.getString(0).isNotBlank()) { "uid was not backfilled" }
            }
            db.query("SELECT COUNT(*) FROM Chat").use { c ->
                c.moveToFirst()
                check(c.getInt(0) == 1) { "the chat did not survive 3 -> 4" }
            }
        }
    }

    companion object {
        private const val TEST_DB = "migration-test"
    }
}
