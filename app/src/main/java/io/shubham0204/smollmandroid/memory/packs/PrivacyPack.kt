package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Deletion
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.Tombstone

/**
 * Everything stays on the device, and a delete is a real delete.
 *
 * The screen shows what is stored about him and removes it. A wipe is one operation that empties
 * every table, and it returns what it removed, so the screen can say «اتمسح كذا» instead of
 * claiming it. The test reads the store back empty, because that is the promise he will check.
 */
object Privacy {

    /** What is stored, in his words, for the screen that lets him see and delete. */
    fun inventory(store: MemoryStore, limit: Int = 200): List<String> {
        val out = ArrayList<String>()
        for (s in store.recentSegments(limit)) {
            out.add("${s.day} — ${s.text}")
        }
        return out
    }

    fun deleteNote(store: MemoryStore, segmentId: Long): Boolean = store.transaction {
        if (store.segment(segmentId) == null) return@transaction false
        Deletion.removeSegments(store, listOf(segmentId))
        store.insertTombstone(Tombstone(kind = "segment", ref = segmentId.toString(), at = System.currentTimeMillis()))
        true
    }

    fun deleteEverythingAbout(store: MemoryStore, entityKey: String): Int = Deletion.removeEntity(store, entityKey)

    fun deleteTopic(store: MemoryStore, topic: String): Int = Deletion.removeTopic(store, topic)

    fun deleteFact(store: MemoryStore, key: String): Boolean = Deletion.removeFact(store, key)

    /** The wipe. Returns what was removed so the screen can be specific rather than reassuring. */
    fun wipe(store: MemoryStore): Map<String, Int> = store.transaction {
        val removed = store.clearAll()
        val left = store.counts().values.sum()
        check(left == 0) { "wipe left $left rows behind: ${store.counts()}" }
        removed
    }

    /** Used by the test and the screen: is there anything left at all? */
    fun isEmpty(store: MemoryStore): Boolean = store.counts().values.all { it == 0 } && store.recentSegments(1).isEmpty()
}
