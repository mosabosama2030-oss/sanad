package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.FactService
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.Text

/**
 * «البنزين كان كام قبل كده» — answered from the versions, with both dates, and never merged into
 * the current value.
 */
class HistoryPack : Pack {

    override val name: String = "history"

    private val TRIGGERS = listOf(
        "قبل كده", "قبل كدا", "قبل كذا", "قبلها", "قبله", "قبلي", "زمان", "القديم", "القديمه",
        "كان كام", "كانت كام", "كان ايه", "كانت ايه", "اتغير", "اتغيرت", "بقى كام قبل",
    )

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = Text.normalise(question)
        if (TRIGGERS.none { q.contains(it) }) return null
        val facts = FactService(ctx.store, ctx.today)
        val subject = subjectOf(question)
        val fact = facts.find(subject) ?: facts.find(question) ?: return null
        val rows = facts.history(fact.key)
        if (rows.isEmpty()) return null

        val sb = StringBuilder()
        sb.append(fact.subject).append(":\n")
        var changed = false
        for (r in rows) {
            val value = io.shubham0204.smollmandroid.memory.Text.arabic(r.value) + if (r.unit.isEmpty()) "" else " ${r.unit}"
            val from = ArabicDates.full(r.dateFrom)
            val to = r.dateTo?.let { ArabicDates.full(it) } ?: "دلوقتي"
            val note = if (r.dateTo == null) " — لسه ده اللي معايا" else ""
            sb.append("• ").append(value).append(" — من ").append(from).append(" لحد ").append(to).append(note).append('\n')
            if (r.dateTo != null) changed = true
        }
        if (!changed) {
            sb.append("مالوش قيمة قديمة متسجلة عندي — ده أول رقم قاله.")
        }
        val sources = ctx.store.versions(fact.key).map { it.sourceSegmentId }.filter { it > 0 }
        return MemoryAnswer(sb.toString().trimEnd(), name, sources)
    }

    /** The subject is what is left after the question words are taken out. */
    private fun subjectOf(question: String): String {
        var s = Text.normalise(question)
        for (t in TRIGGERS) s = s.replace(t, " ")
        for (w in listOf("كام", "ايه", "كان", "كانت", "بقى", "بقت", "قبل", "ده", "دي", "يا", "ترى", "هو", "هي", "في", "من", "على", "عن")) {
            s = s.replace(Regex("(^|\\s)$w(\\s|$)"), " ")
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }
}
