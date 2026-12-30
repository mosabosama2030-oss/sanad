package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Deletion
import io.shubham0204.smollmandroid.memory.MemoryEntity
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

    /** One note as the screen sees it: the id it deletes by, and the line it shows. */
    data class Note(val segmentId: Long, val day: String, val text: String, val isUser: Boolean) {
        val line: String get() = "$day — $text"
    }

    /**
     * What is stored, with the id of every row.
     *
     * The screen that shows a note is the same screen that deletes it, and a list of strings with no
     * id is a list you cannot act on: it has to be fetched twice, and the second fetch can be a
     * different list. This is the row the screen renders and the id it hands back to [deleteNote].
     */
    fun notes(store: MemoryStore, limit: Int = 200): List<Note> =
        store.recentSegments(limit).map { Note(it.id, it.day, it.text, it.userMessage) }

    /**
     * What is stored, in his words, for the screen that lets him see and delete.
     *
     * It is [notes] with the id dropped, not a second query with its own idea of a line, because two
     * expressions of the same list drift and then the screen shows one thing and deletes another.
     */
    fun inventory(store: MemoryStore, limit: Int = 200): List<String> = notes(store, limit).map { it.line }

    /**
     * The people something is stored about, most mentioned first.
     *
     * People only: places and days are entities too, and «امسح كل حاجة عنه» under a place's name
     * would delete by accident what he meant to keep. A limit belongs here because this is a list
     * for display, never a list that feeds a delete of its own.
     */
    fun people(store: MemoryStore, limit: Int = 200): List<MemoryEntity> =
        store.entitiesOfType("person")
            .sortedWith(compareByDescending<MemoryEntity> { it.mentions }.thenBy { it.name })
            .take(limit)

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
