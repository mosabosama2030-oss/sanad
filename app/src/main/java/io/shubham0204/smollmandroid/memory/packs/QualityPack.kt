package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.QualityEvent
import io.shubham0204.smollmandroid.memory.Text

/**
 * What it got wrong, measured instead of guessed.
 *
 * Every answer is recorded with the pack that gave it. When the next question repeats the same
 * words, the previous answer is marked as a follow-up, because that is what he does when the answer
 * did not land. The report is a ranked list of what to fix, not a score.
 */
class QualityPack : Pack {

    override val name: String = "quality"

    data class Row(val pack: String, val asked: Int, val followedUp: Int, val fallback: Int) {
        val followUpRate: Double get() = if (asked == 0) 0.0 else followedUp.toDouble() / asked
    }

    fun record(store: MemoryStore, pack: String, kind: String, topic: String = "", at: Long = System.currentTimeMillis()): QualityEvent {
        val e = QualityEvent(intentId = pack, kind = kind, topic = topic, at = at)
        val id = store.insertQuality(e)
        return e.copy(id = id)
    }

    /**
     * A repeat of the same words within a few minutes means the first answer did not land. That is
     * the cheapest honest signal we have without asking him.
     */
    fun noteQuestion(store: MemoryStore, question: String, at: Long = System.currentTimeMillis()) {
        val last = store.qualityEvents(1).firstOrNull() ?: return
        val a = Text.contentWords(question).toSet()
        if (a.isEmpty()) return
        val recent = store.qualityEvents(20).firstOrNull { it.kind == "question" } ?: return
        val b = Text.contentWords(recent.topic).toSet()
        if (b.isEmpty()) return
        val overlap = a.intersect(b).size.toDouble() / maxOf(a.size, b.size)
        if (overlap >= 0.6 && at - recent.at < REPEAT_WINDOW_MS) store.markFollowedUp(recent.intentId)
        store.insertQuality(QualityEvent(intentId = "question", kind = "question", topic = question, at = at))
    }

    fun report(store: MemoryStore): List<Row> {
        val events = store.qualityEvents(2000).filter { it.kind != "question" }
        return events.groupBy { it.intentId }.map { (pack, rows) ->
            Row(
                pack = pack,
                asked = rows.size,
                followedUp = rows.count { it.followedUp },
                fallback = rows.count { it.kind == "fallback" },
            )
        }.sortedWith(compareByDescending<Row> { it.followUpRate }.thenByDescending { it.fallback }.thenBy { it.pack })
    }

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? = null

    companion object {
        const val REPEAT_WINDOW_MS = 5 * 60 * 1000L
    }
}
