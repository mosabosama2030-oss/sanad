package io.shubham0204.smollmandroid.memory

/** A store that lives in lists, for running the core on a JVM. Same contract as the Room store. */
class InMemoryStore : MemoryStore {

    private val segments = LinkedHashMap<Long, Segment>()
    private val segmentTags = ArrayList<SegmentTag>()
    private val facts = LinkedHashMap<String, Fact>()
    private val versions = ArrayList<FactVersion>()
    private val bonuses = LinkedHashMap<String, Bonus>()
    private val promoTrips = ArrayList<PromoTrip>()
    private val incomes = ArrayList<IncomeEntry>()
    private val entities = LinkedHashMap<String, MemoryEntity>()
    private val mentions = ArrayList<Mention>()
    private val relations = ArrayList<Relation>()
    private val summaries = LinkedHashMap<String, Summary>()
    private val chunks = ArrayList<Chunk>()
    private val chunkSummaries = ArrayList<ChunkSummary>()
    private val contradictions = ArrayList<Contradiction>()
    private val quality = ArrayList<QualityEvent>()
    private val packs = HashMap<String, Boolean>()
    private val tombstones = ArrayList<Tombstone>()
    private var seq = 0L

    private fun next(): Long = ++seq

    /**
     * Snapshot, run, and put everything back if the block throws. Every row is an immutable data
     * class, so copying the containers is a real snapshot of the state.
     */
    override fun <T> transaction(block: () -> T): T {
        val seg = LinkedHashMap(segments)
        val st = ArrayList(segmentTags)
        val fa = LinkedHashMap(facts)
        val ve = ArrayList(versions)
        val en = LinkedHashMap(entities)
        val bo = LinkedHashMap(bonuses)
        val pt = ArrayList(promoTrips)
        val inc = ArrayList(incomes)
        val me = ArrayList(mentions)
        val re = ArrayList(relations)
        val su = LinkedHashMap(summaries)
        val ch = ArrayList(chunks)
        val cs = ArrayList(chunkSummaries)
        val co = ArrayList(contradictions)
        val qu = ArrayList(quality)
        val to = ArrayList(tombstones)
        val sq = seq
        try {
            return block()
        } catch (e: Throwable) {
            segments.clear(); segments.putAll(seg)
            segmentTags.clear(); segmentTags.addAll(st)
            facts.clear(); facts.putAll(fa)
            versions.clear(); versions.addAll(ve)
            entities.clear(); entities.putAll(en)
            bonuses.clear(); bonuses.putAll(bo)
            promoTrips.clear(); promoTrips.addAll(pt)
            incomes.clear(); incomes.addAll(inc)
            mentions.clear(); mentions.addAll(me)
            relations.clear(); relations.addAll(re)
            summaries.clear(); summaries.putAll(su)
            chunks.clear(); chunks.addAll(ch)
            chunkSummaries.clear(); chunkSummaries.addAll(cs)
            contradictions.clear(); contradictions.addAll(co)
            quality.clear(); quality.addAll(qu)
            tombstones.clear(); tombstones.addAll(to)
            seq = sq
            throw e
        }
    }

    override fun insertSegment(s: Segment, tags: List<String>): Long {
        val id = next()
        segments[id] = s.copy(id = id)
        for (t in tags.distinct()) segmentTags.add(SegmentTag(id, t))
        return id
    }

    override fun updateSegment(s: Segment) {
        segments[s.id] = s
    }

    override fun segment(id: Long): Segment? = segments[id]

    override fun segmentsByIds(ids: List<Long>): List<Segment> = ids.mapNotNull { segments[it] }

    override fun segmentsBetween(fromTs: Long, toTs: Long, limit: Int, chatId: Long): List<Segment> =
        segments.values.filter { it.ts >= fromTs && it.ts < toTs && (chatId < 0 || it.chatId == chatId) }
            .sortedBy { it.ts }.take(limit)

    override fun segmentsOfDay(day: String, limit: Int): List<Segment> =
        segments.values.filter { it.day == day }.sortedBy { it.ts }.take(limit)

    override fun recentSegments(limit: Int, chatId: Long): List<Segment> =
        segments.values.filter { chatId < 0 || it.chatId == chatId }.sortedByDescending { it.ts }.take(limit)

    override fun segmentsWithTag(tag: String, limit: Int): List<Segment> {
        val ids = segmentTags.filter { it.tag == tag }.map { it.segmentId }.toSet()
        return segments.values.filter { it.id in ids }.sortedByDescending { it.ts }.take(limit)
    }

    override fun tagsOf(segmentId: Long): List<String> = segmentTags.filter { it.segmentId == segmentId }.map { it.tag }

    override fun segmentsOfMessage(messageUid: String): List<Segment> =
        segments.values.filter { it.messageUid == messageUid }.sortedBy { it.ordinal }

    override fun segmentsOfChat(chatId: Long, limit: Int): List<Segment> =
        segments.values.filter { it.chatId == chatId }.sortedBy { it.ts }.take(limit)

    override fun segmentCount(): Int = segments.size

    override fun deleteSegments(ids: List<Long>) {
        val set = ids.toSet()
        for (id in set) {
            segments.remove(id)
            segmentTags.removeAll { it.segmentId == id }
        }
    }

    override fun insertFact(f: Fact): Long {
        val id = if (f.id > 0) f.id else next()
        facts[f.key] = f.copy(id = id)
        return id
    }

    override fun updateFact(f: Fact) {
        facts[f.key] = f
    }

    override fun fact(key: String): Fact? = facts[key]

    override fun factsLive(): List<Fact> = facts.values.filter { it.liveVersionId != null }

    override fun factsAll(): List<Fact> = facts.values.toList()

    override fun deleteFact(key: String) {
        facts.remove(key)
        versions.removeAll { it.factKey == key }
    }

    override fun insertVersion(v: FactVersion): Long {
        val id = if (v.id > 0) v.id else next()
        versions.add(v.copy(id = id))
        return id
    }

    override fun version(id: Long): FactVersion? = versions.firstOrNull { it.id == id }

    override fun liveVersion(factKey: String): FactVersion? = versions.firstOrNull { it.factKey == factKey && it.dateTo == null }

    override fun versions(factKey: String): List<FactVersion> = versions.filter { it.factKey == factKey }

    override fun closeVersion(factKey: String, dateTo: String) {
        val idx = versions.indexOfFirst { it.factKey == factKey && it.dateTo == null }
        if (idx >= 0) versions[idx] = versions[idx].copy(dateTo = dateTo)
    }

    override fun insertBonus(b: Bonus): Long {
        val id = if (b.id > 0) b.id else next()
        bonuses[b.key] = b.copy(id = id)
        return id
    }

    override fun updateBonus(b: Bonus) {
        bonuses[b.key] = b
    }

    override fun bonuses(): List<Bonus> = bonuses.values.toList()

    override fun insertPromoTrip(t: PromoTrip): Long {
        val id = if (t.id > 0) t.id else next()
        promoTrips.add(t.copy(id = id))
        return id
    }

    override fun promoTrips(bonusKey: String): List<PromoTrip> = promoTrips.filter { it.bonusKey == bonusKey }

    override fun insertIncome(e: IncomeEntry): Long {
        val id = if (e.id > 0) e.id else next()
        incomes.add(e.copy(id = id))
        return id
    }

    override fun incomesOfDay(day: String): List<IncomeEntry> = incomes.filter { it.day == day }

    override fun allIncomes(limit: Int): List<IncomeEntry> = incomes.take(limit)

    override fun bonus(key: String): Bonus? = bonuses[key]

    override fun insertEntity(e: MemoryEntity): Long {
        val id = if (e.id > 0) e.id else next()
        entities[e.key] = e.copy(id = id)
        return id
    }

    override fun updateEntity(e: MemoryEntity) {
        entities[e.key] = e
    }

    override fun entity(key: String): MemoryEntity? = entities[key]

    override fun entities(): List<MemoryEntity> = entities.values.toList()

    override fun entitiesOfType(type: String): List<MemoryEntity> = entities.values.filter { it.type == type }

    override fun insertMention(m: Mention): Long {
        val id = next()
        mentions.add(m.copy(id = id))
        return id
    }

    override fun mentionsOf(entityKey: String): List<Mention> = mentions.filter { it.entityKey == entityKey }

    override fun mentionsInSegment(segmentId: Long): List<Mention> = mentions.filter { it.segmentId == segmentId }

    override fun deleteMentionsOf(entityKey: String) {
        mentions.removeAll { it.entityKey == entityKey }
    }

    override fun deleteMention(id: Long) {
        mentions.removeAll { it.id == id }
    }

    override fun deleteEntity(key: String) {
        entities.remove(key)
    }

    override fun insertRelation(r: Relation): Long {
        val id = if (r.id > 0) r.id else next()
        relations.add(r.copy(id = id))
        return id
    }

    override fun updateRelation(r: Relation) {
        val idx = relations.indexOfFirst { it.id == r.id }
        if (idx >= 0) relations[idx] = r
    }

    override fun relations(): List<Relation> = relations.toList()

    override fun relationsOf(entityKey: String): List<Relation> =
        relations.filter { it.aKey == entityKey || it.bKey == entityKey }

    override fun deleteRelationsOf(entityKey: String) {
        relations.removeAll { it.aKey == entityKey || it.bKey == entityKey }
    }

    override fun deleteRelation(id: Long) {
        relations.removeAll { it.id == id }
    }

    override fun upsertSummary(s: Summary) {
        summaries[s.level + "|" + s.period] = s
    }

    override fun summary(level: String, period: String): Summary? = summaries[level + "|" + period]

    override fun summaries(level: String, limit: Int): List<Summary> =
        summaries.values.filter { it.level == level }.sortedByDescending { it.period }.take(limit)

    override fun deleteSummary(level: String, period: String) {
        summaries.remove(level + "|" + period)
    }

    override fun deleteSummariesContaining(segmentId: Long): Int {
        val hit = summaries.filterValues { it.sources().contains(segmentId) }.keys.toList()
        for (k in hit) summaries.remove(k)
        return hit.size
    }

    override fun insertChunk(c: Chunk): Long {
        val id = if (c.id > 0) c.id else next()
        chunks.add(c.copy(id = id))
        return id
    }

    override fun chunksOf(docId: String): List<Chunk> = chunks.filter { it.docId == docId }.sortedBy { it.ordinal }

    override fun deleteChunksOf(docId: String) {
        chunks.removeAll { it.docId == docId }
    }

    override fun chunksContaining(segmentId: Long): List<Chunk> = chunks.filter { it.ids().contains(segmentId) }

    override fun deleteChunk(id: Long) {
        chunks.removeAll { it.id == id }
    }

    override fun insertChunkSummary(s: ChunkSummary): Long {
        val id = if (s.id > 0) s.id else next()
        chunkSummaries.add(s.copy(id = id))
        return id
    }

    override fun chunkSummaries(docId: String): List<ChunkSummary> =
        chunkSummaries.filter { it.docId == docId }.sortedWith(compareBy({ it.level }, { it.ordinal }))

    override fun deleteChunkSummaries(docId: String) {
        chunkSummaries.removeAll { it.docId == docId }
    }

    override fun insertContradiction(c: Contradiction): Long {
        val id = if (c.id > 0) c.id else next()
        contradictions.add(c.copy(id = id))
        return id
    }

    override fun updateContradiction(c: Contradiction) {
        val idx = contradictions.indexOfFirst { it.id == c.id }
        if (idx >= 0) contradictions[idx] = c
    }

    override fun openContradictions(chatId: Long): List<Contradiction> =
        contradictions.filter { it.isOpen && (chatId < 0 || it.chatId == chatId) }

    override fun insertQuality(q: QualityEvent): Long {
        val id = next()
        quality.add(q.copy(id = id))
        return id
    }

    override fun qualityEvents(limit: Int): List<QualityEvent> = quality.sortedByDescending { it.at }.take(limit)

    override fun markFollowedUp(intentId: String) {
        val idx = quality.indexOfLast { it.intentId == intentId }
        if (idx >= 0) quality[idx] = quality[idx].copy(followedUp = true)
    }

    override fun setPackEnabled(pack: String, enabled: Boolean) {
        packs[pack] = enabled
    }

    override fun packEnabled(pack: String): Boolean? = packs[pack]

    override fun packStates(): Map<String, Boolean> = packs.toMap()

    override fun insertTombstone(t: Tombstone) {
        tombstones.add(t)
    }

    override fun tombstones(): List<Tombstone> = tombstones.toList()

    override fun clearAll(): Map<String, Int> {
        val before = counts()
        segments.clear(); segmentTags.clear(); facts.clear(); versions.clear(); entities.clear(); bonuses.clear(); promoTrips.clear(); incomes.clear()
        mentions.clear(); relations.clear(); summaries.clear(); chunks.clear(); chunkSummaries.clear()
        contradictions.clear(); quality.clear(); tombstones.clear()
        return before
    }

    override fun counts(): Map<String, Int> =
        mapOf(
            "segments" to segments.size,
            "facts" to facts.size,
            "versions" to versions.size,
            "entities" to entities.size,
            "bonuses" to bonuses.size,
            "promo_trips" to promoTrips.size,
            "income" to incomes.size,
            "mentions" to mentions.size,
            "relations" to relations.size,
            "summaries" to summaries.size,
            "chunks" to chunks.size,
            "contradictions" to contradictions.size,
        )
}
