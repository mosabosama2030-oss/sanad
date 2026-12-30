package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Classifier
import io.shubham0204.smollmandroid.memory.Days
import io.shubham0204.smollmandroid.memory.Importance
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.Text

/**
 * «إيه اللي فاكره عن …» — the entity first, then the topic, and the answer says which one it used.
 *
 * The page is honest: what is stored, what it came from, and the date. If the entity is unknown and
 * the topic is general, it says it has nothing rather than padding an answer.
 */
class EntityPack : Pack {

    override val name: String = "entity"

    private val TRIGGERS = listOf("فاكره عن", "فاكرة عن", "عرف عن", "عارف عن", "متسجل عن", "قلت عن", "حكايتي مع", "ايه اللي فاكره", "كل حاجه عن", "كل حاجة عن")

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = Text.normalise(question)
        if (TRIGGERS.none { q.contains(it) }) return null
        val subject = subjectOf(question)
        if (subject.isEmpty()) return null

        val entity = findEntity(subject, ctx.store)
        if (entity != null) {
            val mentions = ctx.store.mentionsOf(entity.key).sortedByDescending { it.ts }
            val segments = ctx.store.segmentsByIds(mentions.map { it.segmentId }).filter { !it.isQuestion }
            if (segments.isNotEmpty()) {
                return MemoryAnswer(page(entity.name, entity.type, segments, ctx), name, segments.map { it.id })
            }
        }
        // No page for that name: answer from the topic the question leans to, and say so. A single
        // strong word (البنزين) is enough here, because the alternative is answering nothing.
        val topic = Classifier.topicScores(question).firstOrNull()?.first ?: io.shubham0204.smollmandroid.memory.TOPIC_GENERAL
        if (topic == io.shubham0204.smollmandroid.memory.TOPIC_GENERAL) return null
        val range = Days.range("month", Days.monthKey(ctx.today)) ?: return null
        val zone = java.time.ZoneId.systemDefault()
        val from = range.first.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = range.second.atStartOfDay(zone).toInstant().toEpochMilli()
        val segments = ctx.store.segmentsBetween(from, to, limit = 400).filter { it.topic == topic && !it.isQuestion }
        if (segments.isEmpty()) return null
        val top = segments.sortedByDescending { Importance.weight(it, ctx.today) }.take(4).sortedBy { it.ts }
        val sb = StringBuilder("مفيش صفحة لـ«$subject» عندي، فجاوبتك من موضوع ${topicName(topic)}:\n")
        for (s in top) sb.append("• ").append(ArabicDates.short(s.day)).append(": ").append(oneLine(s.text)).append('\n')
        return MemoryAnswer(sb.toString().trimEnd(), name, top.map { it.id })
    }

    private fun page(name: String, type: String, segments: List<Segment>, ctx: Pack.Context): String {
        val sb = StringBuilder("اللي فاكره عن $name (${typeName(type)}):\n")
        val top = segments.sortedByDescending { it.ts }.take(MAX_LINES).sortedBy { it.ts }
        for (s in top) {
            sb.append("• ").append(ArabicDates.short(s.day)).append(": ").append(oneLine(s.text)).append('\n')
        }
        val rels = ctx.store.relationsOf(entityKeyOf(name, type)).filter { it.weight >= RelationsPack.STRONG }
        for (r in rels.take(3)) {
            val other = if (r.aKey == entityKeyOf(name, type)) r.bKey else r.aKey
            val otherName = ctx.store.entity(other)?.name ?: other
            sb.append("• مرتبط بـ").append(otherName).append(" — اتكرر ").append(Text.arabic(r.weight.toString())).append(" مرات\n")
        }
        return sb.toString().trimEnd()
    }

    private fun entityKeyOf(name: String, type: String) = if (type == "day") "day:$name" else "$type:" + Text.slug(name)

    private fun findEntity(subject: String, store: MemoryStore) = run {
        val s = Text.normalise(subject)
        val tokens = Text.words(s).toSet()
        val bare = tokens.map { Text.stripPrefix(it) }.toSet()
        var best: io.shubham0204.smollmandroid.memory.MemoryEntity? = null
        for (e in store.entities()) {
            val forms = listOf(e.name) + e.aliasList()
            for (f in forms) {
                val fn = Text.normalise(f)
                if (fn.length < 3) continue
                if (s == fn || fn.split(' ').all { it in tokens || it in bare }) return@run e
            }
        }
        best
    }

    private fun subjectOf(question: String): String {
        var s = Text.normalise(question)
        for (t in TRIGGERS) s = s.replace(t, " ")
        for (w in listOf("ايه", "إيه", "اللي", "عن", "فاكره", "فاكرة", "قولي", "قوللى", "كل", "حاجه", "حاجة", "عندك", "من", "في", "يا", "هو", "هي")) {
            s = s.replace(Regex("(^|\\s)$w(\\s|$)"), " ")
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun topicName(topic: String): String =
        when (topic) {
            io.shubham0204.smollmandroid.memory.TOPIC_WORK -> "الشغل"
            io.shubham0204.smollmandroid.memory.TOPIC_MONEY -> "الفلوس"
            io.shubham0204.smollmandroid.memory.TOPIC_TIME -> "الوقت"
            io.shubham0204.smollmandroid.memory.TOPIC_HOME -> "البيت"
            io.shubham0204.smollmandroid.memory.TOPIC_FAMILY -> "الأسرة"
            io.shubham0204.smollmandroid.memory.TOPIC_HEALTH -> "الصحة"
            io.shubham0204.smollmandroid.memory.TOPIC_PROJECTS -> "أفكار ومشاريع"
            io.shubham0204.smollmandroid.memory.TOPIC_EDUCATION -> "تعليم"
            else -> "أسئلة عامة"
        }

    private fun typeName(type: String): String =
        when (type) {
            "place" -> "مكان"
            "person" -> "شخص"
            "project" -> "مشروع"
            "day" -> "يوم"
            else -> "حاجة"
        }

    private fun oneLine(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        val words = clean.split(' ')
        return if (words.size <= 18) clean else words.take(18).joinToString(" ") + "…"
    }

    companion object {
        const val MAX_LINES = 5
    }
}
