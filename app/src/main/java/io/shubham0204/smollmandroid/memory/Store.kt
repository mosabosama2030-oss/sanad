package io.shubham0204.smollmandroid.memory

/**
 * The one store every pack reads. Packs never keep their own copy of a segment or a fact; they keep
 * keys and ids that point back here.
 *
 * Two implementations: MemoryRoomStore on the phone (SQLite, indexed) and InMemoryStore for JVM
 * tests. Every query that could grow with years of notes takes a bound.
 */
interface MemoryStore {

    /**
     * One write path, one transaction. Capture writes a segment, its tags, its mentions and its
     * relations; a delete writes across a dozen tables. If any of them stops halfway, the store must
     * be exactly as it was, or the privacy screen is promising something it cannot keep.
     *
     * The in-memory store snapshots and restores; Room uses withTransaction. Nested calls are the
     * caller's business only in that both implementations must tolerate them.
     */
    fun <T> transaction(block: () -> T): T

    // segments -------------------------------------------------------------------------------
    fun insertSegment(s: Segment, tags: List<String> = emptyList()): Long
    fun updateSegment(s: Segment)
    fun segment(id: Long): Segment?
    fun segmentsByIds(ids: List<Long>): List<Segment>
    fun segmentsBetween(fromTs: Long, toTs: Long, limit: Int = 2000, chatId: Long = -1): List<Segment>
    fun segmentsOfDay(day: String, limit: Int = 500): List<Segment>
    fun recentSegments(limit: Int, chatId: Long = -1): List<Segment>
    fun segmentsWithTag(tag: String, limit: Int = 200): List<Segment>
    fun tagsOf(segmentId: Long): List<String>
    fun segmentsOfMessage(messageUid: String): List<Segment>
    /**
     * Every segment that came from one chat, so deleting the chat can delete what it said.
     * No limit: a cap here would be a silent partial delete, and the rows past it would stay with
     * nothing left to find them. Paging, where needed, happens in Deletion over a timestamp cursor.
     */
    fun segmentsOfChat(chatId: Long): List<Segment>
    fun segmentCount(): Int
    fun deleteSegments(ids: List<Long>)

    // facts: the value lives in fact_version only ----------------------------------------------
    fun insertFact(f: Fact): Long
    fun updateFact(f: Fact)
    fun fact(key: String): Fact?
    fun factsLive(): List<Fact>
    fun factsAll(): List<Fact>
    fun deleteFact(key: String)
    fun insertVersion(v: FactVersion): Long
    fun version(id: Long): FactVersion?
    fun liveVersion(factKey: String): FactVersion?
    fun versions(factKey: String): List<FactVersion>
    fun closeVersion(factKey: String, dateTo: String)

    // promos ---------------------------------------------------------------------------------
    fun insertBonus(b: Bonus): Long
    fun updateBonus(b: Bonus)
    fun bonuses(): List<Bonus>
    fun bonus(key: String): Bonus?
    fun insertPromoTrip(t: PromoTrip): Long
    fun promoTrips(bonusKey: String): List<PromoTrip>
    fun insertIncome(e: IncomeEntry): Long
    fun incomesOfDay(day: String): List<IncomeEntry>
    /** Every income row: a backup that stops at a cap is a backup that loses money. */
    fun allIncomes(): List<IncomeEntry>

    // entities -------------------------------------------------------------------------------
    fun insertEntity(e: MemoryEntity): Long
    fun updateEntity(e: MemoryEntity)
    fun entity(key: String): MemoryEntity?
    fun entities(): List<MemoryEntity>
    fun entitiesOfType(type: String): List<MemoryEntity>
    fun insertMention(m: Mention): Long
    fun mentionsOf(entityKey: String): List<Mention>
    fun mentionsInSegment(segmentId: Long): List<Mention>
    fun deleteMentionsOf(entityKey: String)
    fun deleteEntity(key: String)
    fun deleteMention(id: Long)

    // relations ------------------------------------------------------------------------------
    fun insertRelation(r: Relation): Long
    fun updateRelation(r: Relation)
    fun relations(): List<Relation>
    fun relationsOf(entityKey: String): List<Relation>
    fun deleteRelationsOf(entityKey: String)
    fun deleteRelation(id: Long)

    // summaries ------------------------------------------------------------------------------
    fun upsertSummary(s: Summary)
    fun summary(level: String, period: String): Summary?
    fun summaries(level: String, limit: Int = 200): List<Summary>
    fun deleteSummary(level: String, period: String)
    fun deleteSummariesContaining(segmentId: Long): Int

    // long text ------------------------------------------------------------------------------
    fun insertChunk(c: Chunk): Long
    fun chunksOf(docId: String): List<Chunk>
    fun deleteChunksOf(docId: String)
    fun chunksContaining(segmentId: Long): List<Chunk>
    fun deleteChunk(id: Long)
    fun insertChunkSummary(s: ChunkSummary): Long
    fun chunkSummaries(docId: String): List<ChunkSummary>
    fun deleteChunkSummaries(docId: String)

    // contradictions -------------------------------------------------------------------------
    fun insertContradiction(c: Contradiction): Long
    fun updateContradiction(c: Contradiction)
    fun openContradictions(chatId: Long): List<Contradiction>

    // quality --------------------------------------------------------------------------------
    fun insertQuality(q: QualityEvent): Long
    fun qualityEvents(limit: Int = 500): List<QualityEvent>
    fun markFollowedUp(intentId: String)

    // packs ----------------------------------------------------------------------------------
    fun setPackEnabled(pack: String, enabled: Boolean)
    fun packEnabled(pack: String): Boolean?
    fun packStates(): Map<String, Boolean>

    // deletion bookkeeping -------------------------------------------------------------------
    fun insertTombstone(t: Tombstone)
    fun tombstones(): List<Tombstone>
    fun counts(): Map<String, Int>
    /** One operation, everything gone: segments, tags, mentions, facts, versions, summaries, chunks,
     *  relations, entities, contradictions, quality rows and pack switches. */
    fun clearAll(): Map<String, Int>
}
