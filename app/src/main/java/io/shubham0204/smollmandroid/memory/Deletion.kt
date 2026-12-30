package io.shubham0204.smollmandroid.memory

/**
 * Deleting something means deleting it everywhere it reached: the segments, the tags, the mentions,
 * the relations that used a segment as evidence, the chunks that grouped it and any summary that
 * quoted it. A delete that leaves the text alive inside a summary is a lie.
 */
object Deletion {

    fun removeSegments(store: MemoryStore, ids: List<Long>): Int = store.transaction {
        if (ids.isEmpty()) return@transaction 0
        for (id in ids) {
            for (m in store.mentionsInSegment(id)) store.deleteMention(m.id)
            for (r in store.relations().filter { it.evidenceSegmentId == id }) store.deleteRelation(r.id)
            for (c in store.chunksContaining(id)) store.deleteChunk(c.id)
            store.deleteSummariesContaining(id)
        }
        store.deleteSegments(ids)
        ids.size
    }

    /** Everything said about one entity or one topic, gone from the store and from what quotes it. */
    fun removeEntity(store: MemoryStore, entityKey: String): Int = store.transaction {
        val ids = store.mentionsOf(entityKey).map { it.segmentId }.distinct()
        store.deleteMentionsOf(entityKey)
        store.deleteRelationsOf(entityKey)
        store.deleteEntity(entityKey)
        removeSegments(store, ids)
    }

    fun removeTopic(store: MemoryStore, topic: String, limit: Int = 5000): Int = store.transaction {
        val ids = store.segmentsBetween(0, Long.MAX_VALUE, limit).filter { it.topic == topic }.map { it.id }
        removeSegments(store, ids)
    }

    fun removeFact(store: MemoryStore, key: String): Boolean = store.transaction {
        val f = store.fact(key) ?: return@transaction false
        val ids = store.versions(key).map { it.sourceSegmentId }.filter { it > 0 }
        store.deleteFact(key)
        removeSegments(store, ids)
        f.key.isNotEmpty()
    }
}
