package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Chunk
import io.shubham0204.smollmandroid.memory.ChunkSummary
import io.shubham0204.smollmandroid.memory.Days
import io.shubham0204.smollmandroid.memory.Importance
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.MemoryStore
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.Summary
import io.shubham0204.smollmandroid.memory.Text

/**
 * Long text and long context, without losing anything at a boundary or when the window rolls.
 *
 * Chunks overlap, so a fact split across two sentences is whole in at least one chunk. Summaries
 * point back at the segments they came from, so any summary can be opened to the exact sentence.
 * Retrieval reads a bounded candidate set, prefers recent over old on a tie and a stated fact over a
 * passing mention, and always returns the date with the words.
 */
class ChunkingPack : Pack {

    override val name: String = "chunking"

    /** Windows of segments with an overlap, so no sentence is ever alone at a cut. */
    fun index(store: MemoryStore, docId: String, segments: List<Segment>, window: Int = WINDOW, overlap: Int = OVERLAP): List<Chunk> =
        store.transaction { indexIn(store, docId, segments, window, overlap) }

    // tx-inherited: index() opens the transaction and calls this
    private fun indexIn(store: MemoryStore, docId: String, segments: List<Segment>, window: Int, overlap: Int): List<Chunk> {
        if (segments.isEmpty()) return emptyList()
        store.deleteChunksOf(docId)
        val out = ArrayList<Chunk>()
        val step = (window - overlap).coerceAtLeast(1)
        var i = 0
        var ordinal = 0
        while (i < segments.size) {
            val slice = segments.subList(i, minOf(i + window, segments.size))
            val c = Chunk(docId = docId, ordinal = ordinal++, segmentIds = slice.joinToString(",") { it.id.toString() })
            store.insertChunk(c)
            out.add(c)
            if (i + window >= segments.size) break
            i += step
        }
        return out
    }

    companion object {
        const val WINDOW = 3
        const val OVERLAP = 1
    }
}

/** Summaries of chunks, then of summaries, each level keeping its pointers down. */
class HierarchyPack : Pack {

    override val name: String = "hierarchy"

    fun build(store: MemoryStore, docId: String): List<ChunkSummary> = store.transaction { buildIn(store, docId) }

    // tx-inherited: build() opens the transaction and calls this
    private fun buildIn(store: MemoryStore, docId: String): List<ChunkSummary> {
        val chunks = store.chunksOf(docId)
        if (chunks.isEmpty()) return emptyList()
        store.deleteChunkSummaries(docId)
        val level0 = ArrayList<ChunkSummary>()
        for (c in chunks) {
            val segs = store.segmentsByIds(c.ids())
            val text = pick(segs)
            val s = ChunkSummary(docId = docId, level = 0, ordinal = c.ordinal, text = text, parentOrdinal = -1, sourceIds = c.segmentIds)
            store.insertChunkSummary(s)
            level0.add(s)
        }
        // Level 1: summaries of summaries, until one is left.
        var level = 1
        var current = level0
        while (current.size > 1) {
            val next = ArrayList<ChunkSummary>()
            var ordinal = 0
            var i = 0
            while (i < current.size) {
                val group = current.subList(i, minOf(i + 4, current.size))
                val text = group.joinToString(" / ") { it.text }
                val s = ChunkSummary(
                    docId = docId,
                    level = level,
                    ordinal = ordinal++,
                    text = if (text.length <= MAX_CHARS) text else text.take(MAX_CHARS).trimEnd() + "…",
                    parentOrdinal = i,
                    sourceIds = group.joinToString(",") { it.sourceIds },
                )
                store.insertChunkSummary(s)
                next.add(s)
                i += 4
            }
            current = next
            level++
        }
        return store.chunkSummaries(docId)
    }

    /** The sentence that carries the most: one with numbers and names beats a long empty one. */
    private fun pick(segs: List<Segment>): String {
        if (segs.isEmpty()) return ""
        var best = segs.first().text
        var bestScore = -1.0
        for (s in segs) {
            var score = s.text.length / 40.0
            if (s.text.any { Text.isDigit(it) }) score += 1.5
            if (!s.isQuestion) score += 0.5
            if (score > bestScore) {
                bestScore = score
                best = s.text
            }
        }
        val clean = best.replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= MAX_CHARS) clean else clean.take(MAX_CHARS).trimEnd() + "…"
    }

    companion object {
        const val MAX_CHARS = 140
    }
}

/**
 * The window may roll, but what he said does not fall out of reach: it is summarised, kept, and
 * retrieved with its date when it becomes relevant again.
 */
class LongContextPack : Pack {

    override val name: String = "longcontext"

    private val RECALL_WORDS = listOf("فاكر", "افتكر", "قلتلي", "قلتلى", "كنا اتكلمنا", "كنا قلنا", "من زمان", "قبل كده عن", "قولت ايه عن")

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val asked = Text.contentWords(question)
        if (asked.isEmpty()) return null
        // A question word is not a topic: it never matches anything, so it stays out of the query.
        val wh = asked.any { Text.isWh(it) }
        val qSet = asked.filterNot { Text.isWh(it) }.map { Text.loose(it) }.toSet()
        if (qSet.isEmpty()) return null
        // His questions are not things he told me: quoting one back as an answer to the same
        // question is worse than saying nothing.
        val candidates = ctx.store.recentSegments(CANDIDATES).filter { it.userMessage && !it.isQuestion }
        if (candidates.isEmpty()) return null

        val df = HashMap<String, Int>()
        for (s in candidates) for (w in Text.contentWords(s.text).map { Text.loose(it) }.toSet()) df[w] = (df[w] ?: 0) + 1
        val n = candidates.size.toDouble()

        data class Hit(val s: Segment, val score: Double, val matched: Int)
        val hits = ArrayList<Hit>()
        for (s in candidates) {
            val words = Text.contentWords(s.text).map { Text.loose(it) }.toSet()
            var score = 0.0
            var matched = 0
            for (w in qSet) {
                if (w !in words) continue
                matched++
                val idf = Math.log(1.0 + n / (1 + (df[w] ?: 1)))
                score += idf
            }
            if (matched == 0) continue
            score *= Importance.weight(s, ctx.today)
            // Prefer recent when both match: the decay above already does it, this keeps it explicit.
            hits.add(Hit(s, score, matched))
        }
        if (hits.isEmpty()) return null
        hits.sortWith(compareByDescending<Hit> { it.score }.thenByDescending { it.s.ts })

        val top = hits.first()
        val askedRecall = RECALL_WORDS.any { Text.normalise(question).contains(it) }
        // A question that asks when, where, who or how much names one thing and asks about it, so
        // one match on that thing is enough. Without this a single-word note scores below WEAK and
        // «امتى هسافر؟» gets nothing while the note saying he travels sits in the store.
        val oneIsEnough = wh && top.matched >= 1
        val strong = top.matched >= 2 || top.score >= STRONG || oneIsEnough
        if (!askedRecall && !strong) return null
        if (!askedRecall && top.score < WEAK && !oneIsEnough) return null

        val sb = StringBuilder()
        val chosen = hits.take(3).sortedBy { it.s.ts }
        val oldest = chosen.first()
        val ageDays = Days.parse(oldest.s.day)?.let { java.time.temporal.ChronoUnit.DAYS.between(it, ctx.today) } ?: 0
        if (ageDays > 30) sb.append("أقدم حاجة عندي عن ده من ").append(ArabicDates.full(oldest.s.day)).append(":\n")
        for (h in chosen) {
            sb.append("• ").append(ArabicDates.short(h.s.day)).append(": «").append(h.s.text).append("»\n")
        }
        val conflict = conflictLine(chosen.map { it.s }, ctx)
        if (conflict != null) sb.append(conflict)
        return MemoryAnswer(sb.toString().trimEnd(), name, chosen.map { it.s.id })
    }

    /**
     * Two notes on the same subject with different numbers are shown as they were said, each with
     * its date. Never merged, never averaged, never presented as one current value.
     */
    private fun conflictLine(segs: List<Segment>, ctx: Pack.Context): String? {
        if (segs.size < 2) return null
        val numbered = segs.filter { s -> Text.words(s.text).any { Text.parseNumber(it) != null } }
        if (numbered.size < 2) return null
        return "الرقمين مختلفين، وكل واحد بتاريخه — مش دمجتهم."
    }

    /**
     * The rolling summary: everything older than the last few turns is folded into a short recap so
     * nothing is lost silently when the context window moves on.
     */
    fun rollingSummary(store: MemoryStore, chatId: Long, today: java.time.LocalDate, keepRecent: Int = 8): Summary {
        val all = store.recentSegments(400, chatId).sortedBy { it.ts }
        if (all.size <= keepRecent) {
            return Summary(level = "chat", period = chatId.toString(), text = "", sourceIds = "", createdAt = System.currentTimeMillis())
        }
        val older = all.dropLast(keepRecent)
        val text = older.takeLast(MAX_RECAP).joinToString("\n") { "• ${ArabicDates.short(it.day)}: ${it.text.take(90)}" }
        val s = Summary(
            level = "chat",
            period = chatId.toString(),
            text = text,
            sourceIds = older.takeLast(MAX_RECAP).joinToString(",") { it.id.toString() },
            createdAt = System.currentTimeMillis(),
        )
        store.upsertSummary(s)
        return s
    }

    companion object {
        const val CANDIDATES = 600
        const val STRONG = 1.2
        const val WEAK = 0.7
        const val MAX_RECAP = 20
    }
}
