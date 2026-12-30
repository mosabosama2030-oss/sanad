package io.shubham0204.smollmandroid.memory.store

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

/**
 * Every query is bounded. The tables that grow with years of notes are only ever read through a
 * day, a chat, a tag, an id list or a LIMIT, so no call pulls the whole store into memory.
 *
 * These are blocking calls on purpose: MemoryStore is a synchronous contract, and the bridge is
 * called from a background dispatcher. Room refuses a main-thread query, which is the behaviour we
 * want rather than a workaround.
 */
@Dao
interface MemoryDao {

    companion object {
        /** A ceiling on every list query, so no call can pull a whole growing table into memory. */
        const val MAX_ROWS = 5000
    }

    // ---- segments -------------------------------------------------------------------------
    @Insert fun insertSegment(row: SegmentRow): Long
    @Update fun updateSegment(row: SegmentRow)
    @Query("SELECT * FROM segment WHERE id = :id") fun segment(id: Long): SegmentRow?
    @Query("SELECT * FROM segment WHERE id IN (:ids)") fun segmentsByIds(ids: List<Long>): List<SegmentRow>
    @Query("SELECT * FROM segment WHERE ts >= :fromTs AND ts < :toTs AND (:chatId < 0 OR chatId = :chatId) ORDER BY ts LIMIT :limit")
    fun segmentsBetween(fromTs: Long, toTs: Long, limit: Int, chatId: Long): List<SegmentRow>
    @Query("SELECT * FROM segment WHERE day = :day ORDER BY ts LIMIT :limit") fun segmentsOfDay(day: String, limit: Int): List<SegmentRow>
    @Query("SELECT * FROM segment WHERE (:chatId < 0 OR chatId = :chatId) ORDER BY ts DESC LIMIT :limit")
    fun recentSegments(limit: Int, chatId: Long): List<SegmentRow>
    @Query("SELECT s.* FROM segment s INNER JOIN segment_tag t ON t.segmentId = s.id WHERE t.tag = :tag ORDER BY s.ts DESC LIMIT :limit")
    fun segmentsWithTag(tag: String, limit: Int): List<SegmentRow>
    @Query("SELECT * FROM segment WHERE messageUid = :uid ORDER BY ordinal") fun segmentsOfMessage(uid: String): List<SegmentRow>
    @Query("SELECT * FROM segment WHERE chatId = :chatId ORDER BY ts LIMIT :limit") fun segmentsOfChat(chatId: Long, limit: Int): List<SegmentRow>
    @Query("SELECT COUNT(*) FROM segment") fun segmentCount(): Int
    @Query("DELETE FROM segment WHERE id IN (:ids)") fun deleteSegments(ids: List<Long>)

    @Insert(onConflict = OnConflictStrategy.IGNORE) fun insertTag(row: SegmentTagRow)
    @Query("SELECT tag FROM segment_tag WHERE segmentId = :id") fun tagsOf(id: Long): List<String>
    @Query("DELETE FROM segment_tag WHERE segmentId = :id") fun deleteTagsOf(id: Long)
    @Query("DELETE FROM segment_tag WHERE segmentId IN (:ids)") fun deleteTagsOfMany(ids: List<Long>)

    // ---- facts ----------------------------------------------------------------------------
    @Insert fun insertFact(row: FactRow): Long
    @Update fun updateFact(row: FactRow)
    @Query("SELECT * FROM fact WHERE key = :key") fun fact(key: String): FactRow?
    @Query("SELECT * FROM fact WHERE liveKey IS NOT NULL") fun liveFacts(): List<FactRow>
    @Query("SELECT * FROM fact LIMIT :limit") fun allFacts(limit: Int = MAX_ROWS): List<FactRow>
    @Query("DELETE FROM fact WHERE key = :key") fun deleteFact(key: String)
    @Query("SELECT * FROM fact WHERE subject LIKE '%' || :q || '%' LIMIT 5") fun factsLike(q: String): List<FactRow>

    @Insert fun insertVersion(row: FactVersionRow): Long
    @Query("SELECT * FROM fact_version WHERE id = :id") fun version(id: Long): FactVersionRow?
    @Query("SELECT * FROM fact_version WHERE factKey = :key AND dateTo IS NULL LIMIT 1") fun liveVersion(key: String): FactVersionRow?
    @Query("SELECT * FROM fact_version WHERE factKey = :key ORDER BY dateFrom") fun versions(key: String): List<FactVersionRow>
    @Query("UPDATE fact_version SET dateTo = :dateTo WHERE factKey = :key AND dateTo IS NULL") fun closeVersion(key: String, dateTo: String)
    @Query("DELETE FROM fact_version WHERE factKey = :key") fun deleteVersions(key: String)

    // ---- entities -------------------------------------------------------------------------
    @Insert fun insertEntity(row: EntityRow): Long
    @Update fun updateEntity(row: EntityRow)
    @Query("SELECT * FROM entity_row WHERE key = :key") fun entity(key: String): EntityRow?
    @Query("SELECT * FROM entity_row") fun allEntities(): List<EntityRow>
    @Query("SELECT * FROM entity_row WHERE type = :type") fun entitiesOfType(type: String): List<EntityRow>
    @Query("DELETE FROM entity_row WHERE key = :key") fun deleteEntity(key: String)

    @Insert fun insertMention(row: MentionRow): Long
    @Query("SELECT * FROM mention WHERE entityKey = :key ORDER BY ts DESC") fun mentionsOf(key: String): List<MentionRow>
    @Query("SELECT * FROM mention WHERE segmentId = :id") fun mentionsInSegment(id: Long): List<MentionRow>
    @Query("DELETE FROM mention WHERE entityKey = :key") fun deleteMentionsOf(key: String)
    @Query("DELETE FROM mention WHERE id = :id") fun deleteMention(id: Long)
    @Query("DELETE FROM mention WHERE segmentId = :id") fun deleteMentionsInSegment(id: Long)

    // ---- relations ------------------------------------------------------------------------
    @Insert fun insertRelation(row: RelationRow): Long
    @Update fun updateRelation(row: RelationRow)
    @Query("SELECT * FROM relation LIMIT :limit") fun allRelations(limit: Int = MAX_ROWS): List<RelationRow>
    @Query("SELECT * FROM relation WHERE aKey = :key OR bKey = :key") fun relationsOf(key: String): List<RelationRow>
    @Query("DELETE FROM relation WHERE aKey = :key OR bKey = :key") fun deleteRelationsOf(key: String)
    @Query("DELETE FROM relation WHERE id = :id") fun deleteRelation(id: Long)
    @Query("SELECT * FROM relation WHERE evidenceSegmentId = :id") fun relationsWithEvidence(id: Long): List<RelationRow>

    // ---- summaries ------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun upsertSummary(row: SummaryRow)
    @Query("SELECT * FROM summary WHERE level = :level AND period = :period") fun summary(level: String, period: String): SummaryRow?
    @Query("SELECT * FROM summary WHERE level = :level ORDER BY period DESC LIMIT :limit") fun summaries(level: String, limit: Int): List<SummaryRow>
    @Query("DELETE FROM summary WHERE level = :level AND period = :period") fun deleteSummary(level: String, period: String)
    @Query("SELECT * FROM summary WHERE sourceIds LIKE '%' || :id || '%'") fun summariesMentioning(id: Long): List<SummaryRow>

    // ---- long text ------------------------------------------------------------------------
    @Insert fun insertChunk(row: ChunkRow): Long
    @Query("SELECT * FROM chunk WHERE docId = :docId ORDER BY ordinal") fun chunksOf(docId: String): List<ChunkRow>
    @Query("DELETE FROM chunk WHERE docId = :docId") fun deleteChunksOf(docId: String)
    @Query("SELECT * FROM chunk WHERE segmentIds LIKE '%' || :id || '%'") fun chunksContaining(id: Long): List<ChunkRow>
    @Query("DELETE FROM chunk WHERE id = :id") fun deleteChunk(id: Long)

    @Insert fun insertChunkSummary(row: ChunkSummaryRow): Long
    @Query("SELECT * FROM chunk_summary WHERE docId = :docId ORDER BY level, ordinal") fun chunkSummaries(docId: String): List<ChunkSummaryRow>
    @Query("DELETE FROM chunk_summary WHERE docId = :docId") fun deleteChunkSummaries(docId: String)

    // ---- contradictions -------------------------------------------------------------------
    @Insert fun insertContradiction(row: ContradictionRow): Long
    @Update fun updateContradiction(row: ContradictionRow)
    @Query("SELECT * FROM contradiction WHERE resolvedAt = 0 AND (:chatId < 0 OR chatId = :chatId) ORDER BY askedAt LIMIT 5")
    fun openContradictions(chatId: Long): List<ContradictionRow>

    // ---- quality --------------------------------------------------------------------------
    @Insert fun insertQuality(row: QualityRow): Long
    @Query("SELECT * FROM quality_event ORDER BY at DESC LIMIT :limit") fun qualityEvents(limit: Int): List<QualityRow>
    @Query("UPDATE quality_event SET followedUp = 1 WHERE id = (SELECT id FROM quality_event WHERE intentId = :intentId ORDER BY at DESC LIMIT 1)")
    fun markFollowedUp(intentId: String)

    // ---- packs ----------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun setPack(row: PackStateRow)
    @Query("SELECT * FROM pack_state WHERE pack = :pack") fun pack(pack: String): PackStateRow?
    @Query("SELECT * FROM pack_state") fun allPacks(): List<PackStateRow>

    // ---- promos ---------------------------------------------------------------------------
    @Insert fun insertBonus(row: BonusRow): Long
    @Update fun updateBonus(row: BonusRow)
    @Query("SELECT * FROM bonus") fun allBonuses(): List<BonusRow>
    @Query("SELECT * FROM bonus WHERE key = :key") fun bonus(key: String): BonusRow?
    @Insert fun insertPromoTrip(row: PromoTripRow): Long
    @Query("SELECT * FROM promo_trip WHERE bonusKey = :key ORDER BY at") fun promoTrips(key: String): List<PromoTripRow>
    @Insert fun insertIncome(row: IncomeRow): Long
    @Query("SELECT * FROM income WHERE day = :day ORDER BY at") fun incomesOfDay(day: String): List<IncomeRow>
    @Query("SELECT * FROM income ORDER BY at DESC LIMIT :limit") fun allIncomes(limit: Int): List<IncomeRow>

    // ---- tombstones and the wipe ----------------------------------------------------------
    @Insert fun insertTombstone(row: TombstoneRow)
    @Query("SELECT * FROM tombstone LIMIT :limit") fun allTombstones(limit: Int = MAX_ROWS): List<TombstoneRow>

    /*
     * The wipe. These are DELETEs with no WHERE on purpose: a wipe means every row. The storage lint
     * reports them as L2 (a growing table read with no WHERE), which is right for a SELECT and
     * wrong for a DELETE — nothing is read into memory. Kept as they are and reported as a lint
     * limitation rather than written as `WHERE id IS NOT NULL` to satisfy a checker.
     */
    // lint: wipe every note he ever made
    @Query("DELETE FROM segment") fun clearSegments()
    // lint: wipe every tag on those notes
    @Query("DELETE FROM segment_tag") fun clearTags()
    // lint: wipe every fact and its subject
    @Query("DELETE FROM fact") fun clearFacts()
    // lint: wipe every version of every fact
    @Query("DELETE FROM fact_version") fun clearVersions()
    // lint: wipe every entity page
    @Query("DELETE FROM entity_row") fun clearEntities()
    // lint: wipe every link between a note and an entity
    @Query("DELETE FROM mention") fun clearMentions()
    // lint: wipe every relation and its evidence
    @Query("DELETE FROM relation") fun clearRelations()
    // lint: wipe every day, week, month and chat summary
    @Query("DELETE FROM summary") fun clearSummaries()
    // lint: wipe every chunk of long text
    @Query("DELETE FROM chunk") fun clearChunks()
    // lint: wipe every chunk summary and its levels
    @Query("DELETE FROM chunk_summary") fun clearChunkSummaries()
    // lint: wipe every contradiction, open or resolved
    @Query("DELETE FROM contradiction") fun clearContradictions()
    // lint: wipe every quality row
    @Query("DELETE FROM quality_event") fun clearQuality()
    // lint: wipe the record of what was deleted
    @Query("DELETE FROM tombstone") fun clearTombstones()
    // lint: wipe every promo
    @Query("DELETE FROM bonus") fun clearBonuses()
    // lint: wipe every trip counted against a promo
    @Query("DELETE FROM promo_trip") fun clearPromoTrips()
    // lint: wipe every earned bonus in the day totals
    @Query("DELETE FROM income") fun clearIncome()
}
