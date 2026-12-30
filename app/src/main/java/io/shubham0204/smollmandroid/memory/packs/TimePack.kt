package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Days
import io.shubham0204.smollmandroid.memory.Importance
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.Summary
import java.time.LocalDate
import java.time.ZoneId

/**
 * Everything is addressable by day, week and month, with a short extractive summary per period.
 *
 * The summary picks what he said and orders it. It does not write prose about him, and it never
 * introduces a sentence he did not say.
 */
class TimePack : Pack {

    override val name: String = "time"

    private val ASK_WORDS = listOf("حصل", "ملخص", "لخص", "لخلي", "عملت", "كان فيه", "اخبار", "أخبار", "فيه ايه", "ايه الجديد")

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = question.trim()
        val asked = Days.periodAsked(q, ctx.today) ?: return null
        if (ASK_WORDS.none { q.contains(it) }) return null
        val s = summaryOf(asked.level, asked.period, ctx.store, ctx.today) ?: return null
        return MemoryAnswer(text = s.text, pack = name, sources = s.sources())
    }

    /** Built once per period and kept; invalidated when a segment it quoted is deleted. */
    fun summaryOf(level: String, period: String, store: MemoryStore, today: LocalDate): Summary? =
        store.transaction { summaryOfIn(level, period, store, today) }

    // tx-inherited: summaryOf() opens the transaction and calls this
    private fun summaryOfIn(level: String, period: String, store: MemoryStore, today: LocalDate): Summary? {
        store.summary(level, period)?.let { if (it.text.isNotEmpty()) return it }
        val range = Days.range(level, period) ?: return null
        val zone = ZoneId.systemDefault()
        val fromTs = range.first.atStartOfDay(zone).toInstant().toEpochMilli()
        val toTs = range.second.atStartOfDay(zone).toInstant().toEpochMilli()
        val segments = store.segmentsBetween(fromTs, toTs, limit = 800).filter { it.userMessage && !it.isQuestion }
        if (segments.isEmpty()) {
            val empty = Summary(level = level, period = period, text = "مفيش حاجة متسجلة في ${label(level, period, range.first, range.second)}.", sourceIds = "", createdAt = System.currentTimeMillis())
            store.upsertSummary(empty)
            return empty
        }
        val picked = segments.sortedWith(
            compareByDescending<Segment> { Importance.weight(it, today) }.thenBy { it.ts }.thenBy { it.id },
        ).take(MAX_LINES).sortedWith(compareBy<Segment> { it.ts }.thenBy { it.id })

        val sb = StringBuilder()
        sb.append(label(level, period, range.first, range.second)).append(":\n")
        for (s in picked) {
            sb.append("• ").append(ArabicDates.short(s.day)).append(": ").append(oneLine(s.text)).append('\n')
        }
        val text = sb.toString().trimEnd()
        val out = Summary(
            level = level,
            period = period,
            text = text,
            sourceIds = picked.joinToString(",") { it.id.toString() },
            createdAt = System.currentTimeMillis(),
        )
        store.upsertSummary(out)
        return out
    }

    private fun label(level: String, period: String, from: LocalDate, to: LocalDate): String {
        val last = to.minusDays(1)
        return when (level) {
            "day" -> "يوم ${ArabicDates.full(period)}"
            "week" -> "الأسبوع ${ArabicDates.short(Days.iso(from))} – ${ArabicDates.short(Days.iso(last))}"
            "month" -> "شهر ${ArabicDates.short(Days.iso(from))} – ${ArabicDates.short(Days.iso(last))}"
            else -> period
        }
    }

    private fun oneLine(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        val words = clean.split(' ')
        return if (words.size <= MAX_WORDS_PER_LINE) clean else words.take(MAX_WORDS_PER_LINE).joinToString(" ") + "…"
    }

    companion object {
        const val MAX_LINES = 6
        const val MAX_WORDS_PER_LINE = 16
    }
}
