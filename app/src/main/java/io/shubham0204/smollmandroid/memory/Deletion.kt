package io.shubham0204.smollmandroid.memory

import io.shubham0204.smollmandroid.memory.Segment

/**
 * Deleting something means deleting it everywhere it reached: the segments, the tags, the mentions,
 * the relations that used a segment as evidence, the chunks that grouped it and any summary that
 * quoted it. A delete that leaves the text alive inside a summary is a lie.
 */
object Deletion {

    /** Rows fetched per round while walking a destructive path. A step, never a cap. */
    const val PAGE_STEP = 5000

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
    /**
     * The key behind what the screen showed him.
     *
     * A key carries its type prefix and is taken as it is. A bare name is what the people list
     * shows, so it is resolved against the people by name, key or alias: the row he tapped is the
     * row that goes, and a name that matches nothing deletes nothing instead of guessing.
     */
    fun entityKeyFor(store: MemoryStore, ref: String): String? {
        val trimmed = ref.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains(':')) return trimmed.takeIf { store.entity(it) != null }
        val slug = Text.slug(trimmed)
        val people = store.entitiesOfType("person")
        people.firstOrNull { it.key == "person:$slug" }?.let { return it.key }
        return people.firstOrNull { it.name == trimmed || it.aliasList().any { a -> Text.slug(a) == slug } }?.key
    }

    fun removeEntity(store: MemoryStore, entityKeyOrName: String): Int = store.transaction {
        val entityKey = entityKeyFor(store, entityKeyOrName) ?: return@transaction 0
        val ids = store.mentionsOf(entityKey).map { it.segmentId }.distinct()
        store.deleteMentionsOf(entityKey)
        store.deleteRelationsOf(entityKey)
        store.deleteEntity(entityKey)
        removeSegments(store, ids)
    }

    fun removeTopic(store: MemoryStore, topic: String, pageStep: Int = PAGE_STEP): Int = store.transaction {
        removeSegments(store, allIds(store, pageStep, chatId = -1) { it.topic == topic })
    }

    /**
     * Every id a destructive path has to cover, paged until the pages run out.
     *
     * A limit belongs on a read for display. A limit on a read that feeds a delete is a silent
     * partial delete waiting for a table to get big enough: the caller reports success, the rows
     * past the limit are still there, and nothing says so. The cursor is the timestamp, and ids are
     * deduplicated, so a run of segments sharing one timestamp cannot loop forever.
     */
    fun allIdsOfChat(store: MemoryStore, chatId: Long, pageStep: Int = PAGE_STEP): List<Long> =
        allIds(store, pageStep, chatId) { true }

    /**
     * pageStep is how many rows are fetched per round, not a cap on what is deleted: the loop runs
     * until a round brings nothing new. The parameter exists so a test can use a small step and
     * exercise the paging rather than trust it.
     */
    private fun allIds(store: MemoryStore, pageStep: Int, chatId: Long, keep: (Segment) -> Boolean): List<Long> {
        val ids = ArrayList<Long>()
        val seen = HashSet<Long>()
        var from = 0L
        while (true) {
            val page = store.segmentsBetween(from, Long.MAX_VALUE, pageStep, chatId)
            if (page.isEmpty()) break
            var fresh = 0
            for (s in page) {
                if (s.id in seen) continue
                seen.add(s.id)
                fresh++
                if (keep(s)) ids.add(s.id)
            }
            if (fresh == 0) break
            from = page.last().ts
            if (page.size < pageStep) break
        }
        return ids
    }

    fun removeFact(store: MemoryStore, key: String): Boolean = store.transaction {
        val f = store.fact(key) ?: return@transaction false
        val ids = store.versions(key).map { it.sourceSegmentId }.filter { it > 0 }
        store.deleteFact(key)
        removeSegments(store, ids)
        f.key.isNotEmpty()
    }
}
