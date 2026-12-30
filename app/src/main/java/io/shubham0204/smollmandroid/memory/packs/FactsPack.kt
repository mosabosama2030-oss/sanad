package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Days
import io.shubham0204.smollmandroid.memory.Fact
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Text
import java.time.temporal.ChronoUnit

/**
 * «إيجار العربية كام؟» — the current value of a fact he stated, with the day he said it.
 *
 * The gap this fills: HistoryPack answers «كان كام» and nothing answered «كام», so a fact could sit
 * in the store and a plain question about it got nothing. A wrong value here is worse than no value,
 * so two rules hold: a fact is only used when the question names it clearly, and when two facts fit
 * equally well both are shown, each with its own name and date, never one of them picked.
 */
class FactsPack : Pack {

    override val name: String = "facts"

    /** The ways he asks for a value. */
    private val ASKS = listOf("كام", "قد ايه", "قد إيه", "بكام", "كام يعني", "كام يساوي")

    /** Questions about a past value belong to HistoryPack, which runs before this one. */
    private val PAST = listOf("كان", "كانت", "قبل كده", "قبل كدا", "قبلها", "قبله", "زمان", "القديم", "اتغير")

    /** Words that ask rather than name: they are not part of the subject. */
    private val ASK_WORDS =
        setOf("كام", "قد", "ايه", "إيه", "بكام", "يساوي", "يعني", "ده", "دي", "دلوقتي", "حاليا", "بقى", "بقت")

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = Text.normalise(question)
        if (ASKS.none { q.contains(it) }) return null
        if (PAST.any { q.contains(it) }) return null

        val subject = subjectOf(question)
        if (subject.isEmpty()) return null
        val found = matches(ctx.store, subject)
        if (found.isEmpty()) return null

        if (found.size == 1) {
            val line = line(found[0], ctx)
            return MemoryAnswer(line, name, emptyList())
        }
        // Two facts fit the question equally well. Naming both is the only answer that cannot be
        // wrong: picking one would put a number in his mouth about the other.
        val sb = StringBuilder("فيه أكتر من واحد، وكل واحد باسمه:\n")
        for (f in found.sortedBy { it.key }) sb.append("• ").append(line(f, ctx)).append('\n')
        return MemoryAnswer(sb.toString().trimEnd(), name, emptyList())
    }

    private fun line(fact: Fact, ctx: Pack.Context): String {
        val live = ctx.store.liveVersion(fact.key) ?: return fact.subject
        val value = Text.arabic(live.valueText) + if (live.unit.isEmpty()) "" else " ${live.unit}"
        val sb = StringBuilder(fact.subject).append(": ").append(value)
        Days.parse(fact.dateVerified)?.let { said ->
            sb.append(" — من ").append(ArabicDates.full(fact.dateVerified))
            val age = ChronoUnit.DAYS.between(said, ctx.today)
            if (age > fact.reviewDays) sb.append("، وعدّى عليه ").append(Text.arabic(age.toString())).append(" يوم")
        }
        return sb.toString()
    }

    /**
     * The facts the question names.
     *
     * Two matched words is enough. One matched word counts only when it is the HEAD of the fact's
     * name, its first content word: «البنزين كام» fits «البنزين في الشيفت», while «الشيفت كام ساعة»
     * must not drag in the fuel price just because both mention the shift. A tail word is how a
     * value gets attributed to the wrong subject, which is the one thing worse than no answer.
     */
    private fun matches(store: MemoryStore, subject: String): List<Fact> {
        val asked = Text.contentWords(Text.normalise(subject)).toSet()
        if (asked.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, Fact>()
        for (f in store.factsLive()) {
            val words = Text.contentWords(Text.normalise(f.subject))
            if (words.isEmpty()) continue
            val overlap = asked.intersect(words.toSet()).size
            if (overlap == 0) continue
            val head = words.first()
            if (overlap >= 2 || (overlap == 1 && head in asked)) out[f.key] = f
        }
        return out.values.toList()
    }

    private fun subjectOf(question: String): String =
        Text.words(question)
            .filter { it !in ASK_WORDS && !Text.isWh(it) && !Text.isStop(it) && !Text.isNumberToken(it) }
            .joinToString(" ")
}
