package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.EntityResolver
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Relation
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.Text

/**
 * MemoryEntity to entity, built from co-occurrence in the same segment.
 *
 * A chance mention does not make a relation: it is recorded with weight 1 and only reported once
 * it has happened twice. Every reported relation carries the segment that created it, so the
 * answer is «ده اللي قلته» and not a claim about him.
 */
class RelationsPack : Pack {

    override val name: String = "relations"

    // tx-inherited: capture opens the transaction around its hooks
    override fun onSegmentCaptured(segment: Segment, entities: List<String>, store: MemoryStore) {
        if (entities.size < 2) return
        val keys = entities.distinct().sorted()
        for (i in keys.indices) {
            for (j in i + 1 until keys.size) {
                val a = keys[i]
                val b = keys[j]
                val existing = store.relations().firstOrNull {
                    (it.aKey == a && it.bKey == b) || (it.aKey == b && it.bKey == a)
                }
                if (existing == null) {
                    store.insertRelation(Relation(aKey = a, bKey = b, weight = 1, evidenceSegmentId = segment.id, day = segment.day))
                } else {
                    store.updateRelation(
                        existing.copy(weight = existing.weight + 1, evidenceSegmentId = segment.id, day = segment.day),
                    )
                }
            }
        }
    }

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val named = namesIn(question, ctx.store)
        if (named.size < 2) return null
        val a = named[0]
        val b = named[1]
        val rel = ctx.store.relations().firstOrNull {
            (it.aKey == a.key && it.bKey == b.key) || (it.aKey == b.key && it.bKey == a.key)
        } ?: return null
        val evidence = ctx.store.segment(rel.evidenceSegmentId)
        val evidenceLine = if (evidence == null) "" else "\nآخر مرة اتكلمت عنهم مع بعض (${ArabicDates.full(evidence.day)}): «${evidence.text}»"
        val strength = if (rel.weight >= STRONG) "العلاقة ثابتة" else "العلاقة اتكررت ${Text.arabic(rel.weight.toString())} مرات"
        return MemoryAnswer(
            "${a.name} و${b.name}: $strength.$evidenceLine",
            name,
            listOfNotNull(rel.evidenceSegmentId.takeIf { it > 0 }),
        )
    }

    data class Named(val key: String, val name: String)

    private fun namesIn(question: String, store: MemoryStore): List<Named> {
        val tokens = Text.words(question).toSet()
        val bare = tokens.map { Text.stripPrefix(it) }.toSet()
        val out = ArrayList<Named>()
        for (e in store.entities()) {
            val forms = listOf(e.name) + e.aliasList()
            for (f in forms) {
                val fn = Text.normalise(f)
                if (fn.length < 3) continue
                val hit = fn.split(' ').all { it in tokens || it in bare }
                if (hit) {
                    out.add(Named(e.key, e.name))
                    break
                }
            }
        }
        return out
    }

    companion object {
        const val STRONG = 2
    }
}

/**
 * Not everything ages the same way. A pinned item never decays; a passing remark fades out of
 * retrieval without being deleted from the store.
 */
class ImportancePack : Pack {

    override val name: String = "importance"

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = Text.normalise(question)
        if (!PIN_WORDS.any { q.contains(it) }) return null
        val last = ctx.store.recentSegments(1, ctx.chatId).firstOrNull() ?: return null
        ctx.store.updateSegment(last.copy(pinned = true, importance = 1.0))
        return MemoryAnswer("تمام، ثبت «${last.text}» — مش هيتنسي ولا هيقدِم.", name, listOf(last.id))
    }

    fun unpin(store: MemoryStore, segmentId: Long) {
        val s = store.segment(segmentId) ?: return
        store.updateSegment(s.copy(pinned = false))
    }

    companion object {
        private val PIN_WORDS = listOf("ثبت", "خلي بالك", "متنساش", "متنسهاش", "ده مهم", "اعتبره مهم", "افتكرها")
    }
}

/**
 * A short daily and a short weekly, built from the notes: the weekly is made of the day summaries,
 * so nothing new is invented at the higher level.
 */
class SummaryPack : Pack {

    override val name: String = "summary"

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = Text.normalise(question)
        if (SUMMARY_WORDS.none { q.contains(it) }) return null
        val time = TimePack()
        val wanted = io.shubham0204.smollmandroid.memory.Days.periodAsked(question, ctx.today)
        if (wanted != null) {
            val s = time.summaryOf(wanted.level, wanted.period, ctx.store, ctx.today) ?: return null
            return MemoryAnswer(s.text, name, s.sources())
        }
        // No period named: a week of day summaries, folded once.
        val week = io.shubham0204.smollmandroid.memory.Days.weekKey(ctx.today)
        val range = io.shubham0204.smollmandroid.memory.Days.range("week", week) ?: return null
        val sb = StringBuilder("خلاصة الأسبوع ده:\n")
        var days = 0
        var d = range.first
        while (d.isBefore(range.second)) {
            val key = io.shubham0204.smollmandroid.memory.Days.iso(d)
            val day = ctx.store.summary("day", key)
            if (day != null && !day.text.contains("مفيش حاجة")) {
                val lines = day.text.lines().drop(1).take(2)
                sb.append("• ").append(ArabicDates.short(key)).append(": ").append(lines.joinToString(" ") { it.removePrefix("• ").trim() }).append('\n')
                days++
            }
            d = d.plusDays(1)
        }
        if (days == 0) return MemoryAnswer("مفيش حاجة متسجلة الأسبوع ده.", name)
        return MemoryAnswer(sb.toString().trimEnd(), name)
    }

    companion object {
        private val SUMMARY_WORDS = listOf("لخص", "ملخص", "خلاصه", "خلاصة", "summary")
    }
}
