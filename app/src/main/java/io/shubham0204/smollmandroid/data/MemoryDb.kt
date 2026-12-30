/*
 * The memory tables in their own file.
 *
 * They were briefly folded into AppDB, which put a migration on the database that already holds his
 * chats: a device on version 3 would open, run 3->4, find no 4->5 and throw inside AppDB's init,
 * before the chat screen existed. A separate file has nothing to migrate - it is created on first
 * open - so the upgrade cannot fail, and the two stores stay independently exportable.
 *
 * Do not merge this into AppDB. Two databases look untidy and consolidating them is what put a
 * migration on the file that holds his chats, which is the crash this split removes.
 */
package io.shubham0204.smollmandroid.data

import androidx.room.Database
import androidx.room.RoomDatabase
import io.shubham0204.smollmandroid.memory.store.MemoryDao
import io.shubham0204.smollmandroid.memory.store.SegmentRow
import io.shubham0204.smollmandroid.memory.store.SegmentTagRow
import io.shubham0204.smollmandroid.memory.store.FactRow
import io.shubham0204.smollmandroid.memory.store.FactVersionRow
import io.shubham0204.smollmandroid.memory.store.EntityRow
import io.shubham0204.smollmandroid.memory.store.MentionRow
import io.shubham0204.smollmandroid.memory.store.RelationRow
import io.shubham0204.smollmandroid.memory.store.SummaryRow
import io.shubham0204.smollmandroid.memory.store.ChunkRow
import io.shubham0204.smollmandroid.memory.store.ChunkSummaryRow
import io.shubham0204.smollmandroid.memory.store.ContradictionRow
import io.shubham0204.smollmandroid.memory.store.QualityRow
import io.shubham0204.smollmandroid.memory.store.PackStateRow
import io.shubham0204.smollmandroid.memory.store.TombstoneRow
import io.shubham0204.smollmandroid.memory.store.BonusRow
import io.shubham0204.smollmandroid.memory.store.PromoTripRow
import io.shubham0204.smollmandroid.memory.store.IncomeRow

@Database(
    entities = [
        SegmentRow::class, SegmentTagRow::class, FactRow::class, FactVersionRow::class,
        EntityRow::class, MentionRow::class, RelationRow::class, SummaryRow::class,
        ChunkRow::class, ChunkSummaryRow::class, ContradictionRow::class, QualityRow::class,
        PackStateRow::class, TombstoneRow::class, BonusRow::class, PromoTripRow::class,
        IncomeRow::class,
    ],
    version = 1,
)
abstract class MemoryDb : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
}
