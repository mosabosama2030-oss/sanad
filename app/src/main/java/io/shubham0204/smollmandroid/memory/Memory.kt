package io.shubham0204.smollmandroid.memory

import io.shubham0204.smollmandroid.memory.packs.ChunkingPack
import io.shubham0204.smollmandroid.memory.packs.EntityPack
import io.shubham0204.smollmandroid.memory.packs.FactsPack
import io.shubham0204.smollmandroid.memory.packs.HierarchyPack
import io.shubham0204.smollmandroid.memory.packs.LongContextPack
import io.shubham0204.smollmandroid.memory.packs.PromosPack
import io.shubham0204.smollmandroid.memory.packs.QualityPack
import io.shubham0204.smollmandroid.memory.packs.HistoryPack
import io.shubham0204.smollmandroid.memory.packs.ImportancePack
import io.shubham0204.smollmandroid.memory.packs.RelationsPack
import io.shubham0204.smollmandroid.memory.packs.SummaryPack
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.packs.Pack
import io.shubham0204.smollmandroid.memory.packs.TimePack
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The memory as one object: capture goes in, answers come out, and each pack is a switch.
 *
 * The app calls three things: onUserMessage when he sends, onAssistantReply when Sanad answers,
 * and handle when a question should be tried against what he already said before the model is asked.
 */
class Memory(
    val store: MemoryStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()).toLocalDate()

    val timePack = TimePack()
    val historyPack = HistoryPack()
    val factsPack = FactsPack()
    val relationsPack = RelationsPack()
    val importancePack = ImportancePack()
    val summaryPack = SummaryPack()
    val entityPack = EntityPack()
    val chunkingPack = ChunkingPack()
    val hierarchyPack = HierarchyPack()
    val longContextPack = LongContextPack()
    val qualityPack = QualityPack()
    val promosPack = PromosPack()

    /**
     * Order matters: an explicit command first, then the most specific lookup, and a null hands the
     * question to the next pack. Nothing here guesses: a pack that is not sure returns null.
     */
    val packs: List<Pack> = listOf(
        importancePack,
        promosPack,
        relationsPack,
        entityPack,
        timePack,
        summaryPack,
        historyPack,
        factsPack,
        longContextPack,
    )

    private val capture = Capture(store, { today() }, { packs })

    fun facts(): FactService = FactService(store, today())

    fun onUserMessage(chatId: Long, messageId: Long, messageUid: String, text: String, ts: Long = clock()): Capture.Result =
        capture.onUserMessage(chatId, messageId, messageUid, text, ts)

    fun onAssistantReply(chatId: Long, messageId: Long, messageUid: String, text: String, ts: Long = clock()): Capture.Result =
        capture.onAssistantReply(chatId, messageId, messageUid, text, ts)

    fun onMessageDeleted(messageUid: String): Int = capture.onMessageDeleted(messageUid)

    /** The whole conversation is gone, so everything said in it goes too. */
    fun onChatDeleted(chatId: Long, pageStep: Int = Deletion.PAGE_STEP): Int = capture.onChatDeleted(chatId, pageStep)

    /** Null means: nothing in memory answers this, let the model or the engine answer. */
    fun handle(chatId: Long, question: String): MemoryAnswer? {
        val ctx = Pack.Context(today = today(), chatId = chatId, store = store)
        qualityPack.noteQuestion(store, question)
        for (p in packs) {
            if (!p.enabled(store)) continue
            val a = p.answer(question, ctx)
            if (a != null) {
                qualityPack.record(store, p.name, "answer")
                return a
            }
        }
        qualityPack.record(store, "engine", "fallback")
        return null
    }

    /** Long input: chunked with overlap, summarised up the levels, all pointing at the segments. */
    fun indexLongText(chatId: Long, docId: String, segments: List<Segment>): Pair<Int, Int> {
        val chunks = chunkingPack.index(store, docId, segments)
        val summaries = hierarchyPack.build(store, docId)
        return chunks.size to summaries.count { it.level == 0 }
    }

    /** What to fix next, from his own follow-ups. */
    fun qualityReport(): List<QualityPack.Row> = qualityPack.report(store)

    /** A question the store needs answered before it can be trusted on this subject. */
    fun pendingQuestion(chatId: Long): String? =
        store.openContradictions(chatId).firstOrNull()?.let { Contradictions.question(it) }

    /**
     * His reply to a contradiction. Only a clear answer resolves it; anything else keeps the
     * question open rather than picking a value for him.
     */
    fun applyAnswer(chatId: Long, text: String): String? {
        val open = store.openContradictions(chatId).firstOrNull() ?: return null
        val n = Text.normalise(text)
        val numbers = Text.words(n).mapNotNull { Text.parseNumber(it) ?: Text.numberWord(it) }
        val takeNew =
            when {
                n.contains("الجديد") || n.contains("التاني") || n.contains("دلوقتي") || n.contains("اخر كلام") ||
                    n.contains("آخر كلام") -> true
                n.contains("القديم") || n.contains("الاول") || n.contains("الأول") || n.contains("اللي قبل") -> false
                numbers.any { open.newValueNum != null && Math.abs(it - open.newValueNum!!) < 0.0001 } -> true
                numbers.isNotEmpty() && numbers.any { it.toString() == open.oldValue } -> false
                else -> return null
            }
        val fact = capture.resolveContradiction(open, takeNew, Days.iso(today())) ?: return null
        val v = store.liveVersion(fact.key)
        val value = if (v == null) "" else Text.arabic(v.valueText) + if (v.unit.isEmpty()) "" else " ${v.unit}"
        return if (takeNew) {
            "تمام، خدت بالجديد: ${fact.subject} = $value."
        } else {
            "تمام، سيبت القديم زي ما هو: ${fact.subject} = $value."
        }
    }

    fun setPack(name: String, enabled: Boolean) = store.setPackEnabled(name, enabled)

    fun packStates(): Map<String, Boolean> =
        packs.associate { it.name to (store.packEnabled(it.name) ?: true) }
}
