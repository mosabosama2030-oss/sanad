package io.shubham0204.smollmandroid.memory.store

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import io.shubham0204.smollmandroid.memory.Bonus
import io.shubham0204.smollmandroid.memory.Chunk
import io.shubham0204.smollmandroid.memory.ChunkSummary
import io.shubham0204.smollmandroid.memory.Contradiction
import io.shubham0204.smollmandroid.memory.MemoryEntity
import io.shubham0204.smollmandroid.memory.Fact
import io.shubham0204.smollmandroid.memory.FactVersion
import io.shubham0204.smollmandroid.memory.IncomeEntry
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Mention
import io.shubham0204.smollmandroid.memory.PromoTrip
import io.shubham0204.smollmandroid.memory.QualityEvent
import io.shubham0204.smollmandroid.memory.Relation
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.SegmentTag
import io.shubham0204.smollmandroid.memory.Summary
import io.shubham0204.smollmandroid.memory.Tombstone
import kotlinx.coroutines.runBlocking

/**
 * MemoryStore on SQLite, in the app's own database.
 *
 * It takes the database and its DAO, so there is one file on the phone and the memory tables sit
 * beside chats, folders and tasks. Nothing here opens a second database: two files could be
 * exported at different moments and disagree, which is the failure the backup pack exists to avoid.
 *
 * transaction() is Room's withTransaction, and nesting is handled explicitly: an inner call joins
 * the outer transaction instead of opening a second one. Room's own reentrancy only holds inside one
 * coroutine context, and the interface is synchronous, so the guard is a thread-local depth rather
 * than trust in the name.
 *
 * Every method blocks. Call the bridge from a background dispatcher; Room refuses a main-thread
 * query, and that refusal is the behaviour we want.
 */
class MemoryRoomStore(
    private val db: RoomDatabase,
    private val dao: MemoryDao,
) : MemoryStore {

    private val depth = ThreadLocal.withInitial { 0 }

    override fun <T> transaction(block: () -> T): T {
        if (depth.get() > 0) return block()
        return runBlocking {
            db.withTransaction {
                depth.set(depth.get() + 1)
                try {
                    block()
                } finally {
                    depth.set(depth.get() - 1)
                }
            }
        }
    }

    // ---- segments ---------------------------------------------------------------------------
    override fun insertSegment(s: Segment, tags: List<String>): Long = transaction {
        val id = dao.insertSegment(s.toRow())
        for (t in tags.distinct()) dao.insertTag(SegmentTagRow(id, t))
        id
    }

    override fun updateSegment(s: Segment) = dao.updateSegment(s.toRow())
    override fun segment(id: Long): Segment? = dao.segment(id)?.toModel()
    override fun segmentsByIds(ids: List<Long>): List<Segment> = if (ids.isEmpty()) emptyList() else dao.segmentsByIds(ids).map { it.toModel() }
    override fun segmentsBetween(fromTs: Long, toTs: Long, limit: Int, chatId: Long): List<Segment> =
        dao.segmentsBetween(fromTs, toTs, limit, chatId).map { it.toModel() }
    override fun segmentsOfDay(day: String, limit: Int): List<Segment> = dao.segmentsOfDay(day, limit).map { it.toModel() }
    override fun recentSegments(limit: Int, chatId: Long): List<Segment> = dao.recentSegments(limit, chatId).map { it.toModel() }
    override fun segmentsWithTag(tag: String, limit: Int): List<Segment> = dao.segmentsWithTag(tag, limit).map { it.toModel() }
    override fun tagsOf(segmentId: Long): List<String> = dao.tagsOf(segmentId)
    override fun segmentsOfMessage(messageUid: String): List<Segment> = dao.segmentsOfMessage(messageUid).map { it.toModel() }
    override fun segmentsOfChat(chatId: Long, limit: Int): List<Segment> = dao.segmentsOfChat(chatId, limit).map { it.toModel() }
    override fun segmentCount(): Int = dao.segmentCount()

    override fun deleteSegments(ids: List<Long>) = transaction {
        if (ids.isEmpty()) return@transaction
        for (id in ids) {
            dao.deleteMentionsInSegment(id)
            dao.deleteTagsOf(id)
        }
        dao.deleteSegments(ids)
    }

    // ---- facts ------------------------------------------------------------------------------
    override fun insertFact(f: Fact): Long = dao.insertFact(f.toRow())
    override fun updateFact(f: Fact) = dao.updateFact(f.toRow())
    override fun fact(key: String): Fact? = dao.fact(key)?.toModel()
    override fun factsLive(): List<Fact> = dao.liveFacts().map { it.toModel() }
    override fun factsAll(): List<Fact> = dao.allFacts(MemoryDao.MAX_ROWS).map { it.toModel() }

    override fun deleteFact(key: String) = transaction {
        dao.deleteVersions(key)
        dao.deleteFact(key)
    }

    override fun insertVersion(v: FactVersion): Long = dao.insertVersion(v.toRow())
    override fun version(id: Long): FactVersion? = dao.version(id)?.toModel()
    override fun liveVersion(factKey: String): FactVersion? = dao.liveVersion(factKey)?.toModel()
    override fun versions(factKey: String): List<FactVersion> = dao.versions(factKey).map { it.toModel() }
    override fun closeVersion(factKey: String, dateTo: String) = dao.closeVersion(factKey, dateTo)

    // ---- entities ---------------------------------------------------------------------------
    override fun insertEntity(e: MemoryEntity): Long = dao.insertEntity(e.toRow())
    override fun updateEntity(e: MemoryEntity) = dao.updateEntity(e.toRow())
    override fun entity(key: String): MemoryEntity? = dao.entity(key)?.toModel()
    override fun entities(): List<MemoryEntity> = dao.allEntities().map { it.toModel() }
    override fun entitiesOfType(type: String): List<MemoryEntity> = dao.entitiesOfType(type).map { it.toModel() }
    override fun deleteEntity(key: String) = dao.deleteEntity(key)

    override fun insertMention(m: Mention): Long = dao.insertMention(m.toRow())
    override fun mentionsOf(entityKey: String): List<Mention> = dao.mentionsOf(entityKey).map { it.toModel() }
    override fun mentionsInSegment(segmentId: Long): List<Mention> = dao.mentionsInSegment(segmentId).map { it.toModel() }
    override fun deleteMentionsOf(entityKey: String) = dao.deleteMentionsOf(entityKey)
    override fun deleteMention(id: Long) = dao.deleteMention(id)

    // ---- relations --------------------------------------------------------------------------
    override fun insertRelation(r: Relation): Long = dao.insertRelation(r.toRow())
    override fun updateRelation(r: Relation) = dao.updateRelation(r.toRow())
    override fun relations(): List<Relation> = dao.allRelations(MemoryDao.MAX_ROWS).map { it.toModel() }
    override fun relationsOf(entityKey: String): List<Relation> = dao.relationsOf(entityKey).map { it.toModel() }
    override fun deleteRelationsOf(entityKey: String) = dao.deleteRelationsOf(entityKey)
    override fun deleteRelation(id: Long) = dao.deleteRelation(id)

    // ---- summaries --------------------------------------------------------------------------
    override fun upsertSummary(s: Summary) = dao.upsertSummary(s.toRow())
    override fun summary(level: String, period: String): Summary? = dao.summary(level, period)?.toModel()
    override fun summaries(level: String, limit: Int): List<Summary> = dao.summaries(level, limit).map { it.toModel() }
    override fun deleteSummary(level: String, period: String) = dao.deleteSummary(level, period)

    override fun deleteSummariesContaining(segmentId: Long): Int = transaction {
        val hits = dao.summariesMentioning(segmentId)
        for (s in hits) dao.deleteSummary(s.level, s.period)
        hits.size
    }

    // ---- long text --------------------------------------------------------------------------
    override fun insertChunk(c: Chunk): Long = dao.insertChunk(c.toRow())
    override fun chunksOf(docId: String): List<Chunk> = dao.chunksOf(docId).map { it.toModel() }
    override fun deleteChunksOf(docId: String) = dao.deleteChunksOf(docId)
    override fun chunksContaining(segmentId: Long): List<Chunk> = dao.chunksContaining(segmentId).map { it.toModel() }
    override fun deleteChunk(id: Long) = dao.deleteChunk(id)

    override fun insertChunkSummary(s: ChunkSummary): Long = dao.insertChunkSummary(s.toRow())
    override fun chunkSummaries(docId: String): List<ChunkSummary> = dao.chunkSummaries(docId).map { it.toModel() }
    override fun deleteChunkSummaries(docId: String) = dao.deleteChunkSummaries(docId)

    // ---- contradictions ---------------------------------------------------------------------
    override fun insertContradiction(c: Contradiction): Long = dao.insertContradiction(c.toRow())
    override fun updateContradiction(c: Contradiction) = dao.updateContradiction(c.toRow())
    override fun openContradictions(chatId: Long): List<Contradiction> = dao.openContradictions(chatId).map { it.toModel() }

    // ---- quality ----------------------------------------------------------------------------
    override fun insertQuality(q: QualityEvent): Long = dao.insertQuality(q.toRow())
    override fun qualityEvents(limit: Int): List<QualityEvent> = dao.qualityEvents(limit).map { it.toModel() }
    override fun markFollowedUp(intentId: String) = dao.markFollowedUp(intentId)

    // ---- packs ------------------------------------------------------------------------------
    override fun setPackEnabled(pack: String, enabled: Boolean) = dao.setPack(PackStateRow(pack, enabled))
    override fun packEnabled(pack: String): Boolean? = dao.pack(pack)?.enabled
    override fun packStates(): Map<String, Boolean> = dao.allPacks().associate { it.pack to it.enabled }

    // ---- promos -----------------------------------------------------------------------------
    override fun insertBonus(b: Bonus): Long = dao.insertBonus(b.toRow())
    override fun updateBonus(b: Bonus) = dao.updateBonus(b.toRow())
    override fun bonuses(): List<Bonus> = dao.allBonuses().map { it.toModel() }
    override fun bonus(key: String): Bonus? = dao.bonus(key)?.toModel()
    override fun insertPromoTrip(t: PromoTrip): Long = dao.insertPromoTrip(t.toRow())
    override fun promoTrips(bonusKey: String): List<PromoTrip> = dao.promoTrips(bonusKey).map { it.toModel() }
    override fun insertIncome(e: IncomeEntry): Long = dao.insertIncome(e.toRow())
    override fun incomesOfDay(day: String): List<IncomeEntry> = dao.incomesOfDay(day).map { it.toModel() }
    override fun allIncomes(limit: Int): List<IncomeEntry> = dao.allIncomes(limit).map { it.toModel() }

    // ---- tombstones and the wipe ------------------------------------------------------------
    override fun insertTombstone(t: Tombstone) = dao.insertTombstone(t.toRow())
    override fun tombstones(): List<Tombstone> = dao.allTombstones(MemoryDao.MAX_ROWS).map { it.toModel() }

    override fun counts(): Map<String, Int> =
        mapOf(
            "segments" to dao.segmentCount(),
            "facts" to dao.allFacts(MemoryDao.MAX_ROWS).size,
            "versions" to dao.allFacts(MemoryDao.MAX_ROWS).sumOf { dao.versions(it.key).size },
            "entities" to dao.allEntities().size,
            "relations" to dao.allRelations(MemoryDao.MAX_ROWS).size,
            "bonuses" to dao.allBonuses().size,
        )

    override fun clearAll(): Map<String, Int> = transaction {
        val before = counts()
        dao.clearSegments(); dao.clearTags(); dao.clearVersions(); dao.clearFacts()
        dao.clearMentions(); dao.clearRelations(); dao.clearSummaries()
        dao.clearChunks(); dao.clearChunkSummaries(); dao.clearContradictions()
        dao.clearQuality(); dao.clearTombstones(); dao.clearBonuses(); dao.clearPromoTrips(); dao.clearIncome()
        dao.clearEntities()
        before
    }
}
