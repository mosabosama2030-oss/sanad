package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Segment
import java.time.LocalDate

/**
 * A pack is a module over the shared store with its own switch. Turning one off must not change
 * what another one can answer, and none of them keeps a second copy of anything.
 */
interface Pack {
    val name: String

    fun enabled(store: MemoryStore): Boolean = store.packEnabled(name) ?: true

    /** Non-null when this pack can answer; null hands the question to the next pack. */
    fun answer(question: String, ctx: Context): MemoryAnswer? = null

    /** A write-time hook, for packs that build structure as notes arrive. */
    fun onSegmentCaptured(segment: Segment, entities: List<String>, store: MemoryStore) {}

    data class Context(
        val today: LocalDate,
        val chatId: Long,
        val store: MemoryStore,
    )
}

/** Month names, so a date he reads looks like a date and not a database key. */
object ArabicDates {
    private val MONTHS =
        listOf("يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر")

    fun short(iso: String): String {
        val d = io.shubham0204.smollmandroid.memory.Days.parse(iso) ?: return iso
        return "${d.dayOfMonth} ${MONTHS[d.monthValue - 1]}"
    }

    fun full(iso: String): String {
        val d = io.shubham0204.smollmandroid.memory.Days.parse(iso) ?: return iso
        return "${d.dayOfMonth} ${MONTHS[d.monthValue - 1]} ${d.year}"
    }
}
