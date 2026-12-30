package io.shubham0204.smollmandroid.memory

import io.shubham0204.smollmandroid.memory.packs.Pack
import java.time.LocalDate

/**
 * What happens when he says something: split it, file it, name what it mentions, and type a fact
 * only if the sentence cannot be read two ways.
 *
 * A contradiction is never resolved here on its own. The new value is held, the old one stays live,
 * and he is asked which one he means.
 */
class Capture(
    private val store: MemoryStore,
    private val today: () -> LocalDate,
    private val hooks: () -> List<Pack> = { emptyList() },
) {

    data class Result(
        val segments: List<Segment>,
        val facts: List<Fact>,
        val asked: List<String>,
        val contradiction: Contradiction?,
        /** Things worth telling him plainly: a promo recorded, a counter moved. */
        val said: List<String> = emptyList(),
    ) {
        val stored: Boolean get() = segments.isNotEmpty()
    }

    /**
     * Idempotent per message uid. The app re-inserts a message when it is edited, with a new row id,
     * so the uid is the only handle that survives: the same message never becomes two notes, and a
     * changed one replaces what it said before instead of piling on top of it.
     */
    fun onUserMessage(chatId: Long, messageId: Long, messageUid: String, text: String, ts: Long): Result =
        store.transaction {
            val existing = store.segmentsOfMessage(messageUid)
            if (existing.isNotEmpty()) {
                val spans = Segmenter.split(text)
                val same = existing.sortedBy { it.ordinal }.map { it.text } == spans.map { it.text }
                if (same) return@transaction Result(existing, emptyList(), emptyList(), null)
                Deletion.removeSegments(store, existing.map { it.id })
            }
            capture(chatId, messageId, messageUid, text, ts, userMessage = true)
        }

    /**
     * A deleted chat takes every note that came from it: the segments, their tags, their mentions,
     * the relations that used them as evidence, the chunks that grouped them and any summary that
     * quoted them. Deleting the conversation and keeping the words would make the settings screen lie.
     */
    fun onChatDeleted(chatId: Long, pageStep: Int = Deletion.PAGE_STEP): Int = store.transaction {
        val ids = Deletion.allIdsOfChat(store, chatId, pageStep)
        if (ids.isEmpty()) return@transaction 0
        Deletion.removeSegments(store, ids)
        ids.size
    }

    /** A deleted or emptied message takes its notes with it. */
    fun onMessageDeleted(messageUid: String): Int = store.transaction {
        val existing = store.segmentsOfMessage(messageUid)
        if (existing.isEmpty()) return@transaction 0
        Deletion.removeSegments(store, existing.map { it.id })
        existing.size
    }

    fun onAssistantReply(chatId: Long, messageId: Long, messageUid: String, text: String, ts: Long): Result =
        capture(chatId, messageId, messageUid, text, ts, userMessage = false)

    private fun capture(
        chatId: Long,
        messageId: Long,
        messageUid: String,
        text: String,
        ts: Long,
        userMessage: Boolean,
    ): Result = store.transaction { captureIn(chatId, messageId, messageUid, text, ts, userMessage) }

    // tx-inherited: capture() opens the transaction and calls this
    private fun captureIn(
        chatId: Long,
        messageId: Long,
        messageUid: String,
        text: String,
        ts: Long,
        userMessage: Boolean,
    ): Result {
        if (text.isBlank()) return Result(emptyList(), emptyList(), emptyList(), null)
        val day = Days.todayKey(ts)
        val now = today()
        val spans = Segmenter.split(text)
        val segments = ArrayList<Segment>(spans.size)
        val facts = ArrayList<Fact>()
        val asked = ArrayList<String>()
        val said = ArrayList<String>()
        var contradiction: Contradiction? = null
        val resolver = EntityResolver(store)
        val extractor = buildExtractor()

        spans.forEachIndexed { i, span ->
            val topic = Classifier.topic(span.text)
            val question = isQuestion(span.text)
            var seg =
                Segment(
                    chatId = chatId,
                    messageId = messageId,
                    messageUid = messageUid,
                    userMessage = userMessage,
                    ordinal = i,
                    startChar = span.start,
                    endChar = span.end,
                    text = span.text,
                    day = day,
                    ts = ts,
                    topic = topic,
                    isQuestion = question,
                )
            seg = seg.copy(importance = Importance.score(seg, store))

            val tags = if (userMessage) Classifier.tags(span.text, now) else emptyList()
            val id = store.insertSegment(seg, tags)
            seg = seg.copy(id = id)

            val entityKeys = ArrayList<String>()
            if (userMessage) {
                for (f in resolver.found(span.text, now)) {
                    val e = resolver.resolve(f.surface, f.type, day, ts)
                    store.insertMention(Mention(entityKey = e.key, segmentId = id, surface = f.surface, day = day, ts = ts))
                    entityKeys.add(e.key)
                }
            }

            if (userMessage) {
                promo(span.text, ts, now, said, asked)
                if (isConfirmation(span.text)) {
                    // He answered «أيوه» to a question that named a subject: bind that note. Reading
                    // the word as a sentence of its own would throw the number away with the question.
                    val bound = bindPendingNote(seg, day, said, asked)
                    if (bound != null) facts.add(bound)
                } else {
                    for (x in extractor.extract(seg)) {
                        when (x) {
                            is Extraction.Typed -> {
                                val (fact, conflict) = applyTyped(x, seg, day)
                                if (fact != null) facts.add(fact)
                                if (conflict != null && contradiction == null) contradiction = conflict
                                if (conflict != null) asked.add(Contradictions.question(conflict))
                            }
                            is Extraction.Ask -> asked.add(askText(x))
                        }
                    }
                }
                if (facts.isNotEmpty()) {
                    val bump = Importance.score(seg.copy(pinned = false), store, carriesFact = true)
                    if (bump > seg.importance) {
                        seg = seg.copy(importance = bump)
                        store.updateSegment(seg)
                    }
                }
            }
            segments.add(seg)

            for (p in hooks()) if (p.enabled(store)) p.onSegmentCaptured(seg, entityKeys, store)
        }
        return Result(segments, facts, asked, contradiction, said)
    }

    /**
     * A promo he states, or a counter he moves. Two open promos and no platform named is ambiguous,
     * so it asks instead of picking the one it saw last.
     */
    // tx-inherited: captureIn opens the transaction and calls this
    private fun promo(text: String, ts: Long, today: LocalDate, said: MutableList<String>, asked: MutableList<String>) {
        when (val intent = PromoCapture.parse(text, ts, today)) {
            is PromoCapture.Intent.New -> {
                val key = PromoCapture.keyFor(intent.platform, intent.target, intent.valueNum)
                val cond = PromoConditions.parse(text)
                val bonus =
                    Bonus(
                        key = key,
                        platform = intent.platform,
                        title = if (intent.platform.isEmpty()) "عرض" else "عرض ${intent.platform}",
                        targetCount = intent.target,
                        unitLabel = intent.unitLabel,
                        valueNum = intent.valueNum,
                        valueMin = intent.valueMin,
                        valueMax = intent.valueMax,
                        valueText = intent.valueNum?.toString() ?: "",
                        expiresOn = intent.expiresOn,
                        expiresAt = intent.expiresAt,
                        conditionsText = text.trim(),
                        conditions = cond.structured,
                        unparsed = cond.unparsed,
                        updatedAt = ts,
                    )
                store.insertBonus(bonus)
                said.add("سجلت العرض: ${Promos.line(bonus, today, ts)}")
                if (intent.platform.isEmpty()) {
                    asked.add("العرض ده على أنهي حساب؟ لازم أعرف عشان العداد ما يختلطش بحساب تاني.")
                }
                val desc = PromoConditions.describe(bonus)
                if (desc.isNotEmpty()) said.add(desc)
            }
            is PromoCapture.Intent.Progress -> {
                val open = store.bonuses().filter { Promos.standing(it, today, ts).status == Bonus.STATUS_IN_PROGRESS }
                val pool = if (intent.platform.isNotEmpty()) open.filter { it.platform.equals(intent.platform, ignoreCase = true) } else open
                when {
                    pool.isEmpty() -> asked.add("مفيش عرض مفتوح أزود عليه. قولي العرض الأول.")
                    pool.size == 1 -> {
                        val updated = pool[0].copy(progressCount = pool[0].progressCount + intent.count, updatedAt = ts)
                        store.updateBonus(updated)
                        said.add(Promos.line(updated, today, ts))
                    }
                    else -> asked.add(
                        "عندك أكتر من عرض مفتوح (" + pool.joinToString("، ") { it.platform.ifEmpty { "عرض" } } +
                            ") — أنهي واحد خلصت فيه؟",
                    )
                }
            }
            null -> Unit
        }
    }

    /** New value, or a contradiction. There is no third path. */
    // tx-inherited: captureIn opens the transaction and calls this
    private fun applyTyped(x: Extraction.Typed, seg: Segment, day: String): Pair<Fact?, Contradiction?> {
        val existing = store.fact(x.key)
        if (existing == null || existing.liveVersionId == null) {
            val fact =
                if (existing == null) {
                    Fact(
                        key = x.key,
                        subject = x.subject,
                        kind = Fact.KIND_STATED,
                        topic = x.topic,
                        dateVerified = day,
                        reviewDays = defaultReview(x.topic),
                    )
                } else {
                    existing.copy(dateVerified = day)
                }
            val factId = if (existing == null) store.insertFact(fact) else existing.id
            val v = FactVersion(factKey = x.key, valueText = x.valueText, valueNum = x.value, unit = x.unit, dateFrom = day, dateTo = null, sourceSegmentId = seg.id, note = "قالها")
            val vid = store.insertVersion(v)
            val live = fact.copy(id = factId, liveVersionId = vid)
            if (existing == null) store.updateFact(live) else store.updateFact(live)
            return live to null
        }

        val live = store.liveVersion(x.key)
        if (live == null) return null to null
        val sameValue = live.valueNum != null && x.value != null && Math.abs(live.valueNum - x.value) < 0.0001
        val sameUnit = live.unit == x.unit || live.unit.isEmpty() || x.unit.isEmpty()
        if (sameValue && sameUnit) {
            // He said the same thing again: that is a fresh confirmation, not a new version.
            store.updateFact(existing.copy(dateVerified = day))
            return existing to null
        }
        val c =
            Contradiction(
                chatId = seg.chatId,
                factKey = x.key,
                subject = existing.subject,
                oldValue = live.valueText,
                oldUnit = live.unit,
                newValue = x.valueText,
                newValueNum = x.value,
                newUnit = if (x.unit.isEmpty()) live.unit else x.unit,
                newSegmentId = seg.id,
                askedAt = seg.ts,
            )
        val cid = store.insertContradiction(c)
        return existing to c.copy(id = cid)
    }

    /** His answer to «أنهي فيهم؟». takeNew = the later value wins. */
    fun resolveContradiction(c: Contradiction, takeNew: Boolean, day: String = Days.iso(today())): Fact? =
        store.transaction { resolveContradictionIn(c, takeNew, day) }

    // tx-inherited: resolveContradiction opens the transaction and calls this
    private fun resolveContradictionIn(c: Contradiction, takeNew: Boolean, day: String): Fact? {
        val fact = store.fact(c.factKey) ?: return null
        if (takeNew) {
            store.closeVersion(c.factKey, day)
            val vid =
                store.insertVersion(
                    FactVersion(
                        factKey = c.factKey,
                        valueText = c.newValue,
                        valueNum = c.newValueNum,
                        unit = c.newUnit,
                        dateFrom = day,
                        dateTo = null,
                        sourceSegmentId = c.newSegmentId,
                        note = "اتأكد إن الجديد هو الصح",
                    ),
                )
            store.updateFact(fact.copy(liveVersionId = vid, dateVerified = day))
        } else {
            store.updateFact(fact.copy(dateVerified = day))
        }
        store.updateContradiction(c.copy(resolvedAt = System.currentTimeMillis(), resolution = if (takeNew) "new" else "old"))
        return store.fact(c.factKey)
    }

    private fun buildExtractor(): FactExtractor {
        val known = ArrayList<Pair<String, String>>()
        val units = HashMap<String, String>()
        for (f in store.factsAll()) {
            known.add(f.subject to f.key)
            store.liveVersion(f.key)?.let { if (it.unit.isNotEmpty()) units[f.key] = it.unit }
        }
        // The seed only fills gaps: once a subject is in the store, the store is what we match on.
        val have = known.map { Text.normalise(it.first) }.toSet()
        for (s in SeedFacts.subjects()) if (Text.normalise(s.first) !in have) known.add(s.first to s.second)
        for ((k, u) in SeedFacts.units()) units.putIfAbsent(k, u)
        return FactExtractor(known, units)
    }

    /**
     * The question a number gets when it cannot be typed.
     *
     * It names the subject it saw, because that is the difference between a question he can answer in
     * one word and an interrogation. When the word it saw is only a category («الإيجار»), there is
     * nothing to confirm, so it asks which thing he means instead of offering «أيوه».
     */
    private fun askText(x: Extraction.Ask): String {
        val amount = "«${Text.arabic(fmtNum(x.value))}» ${x.unit}".trim()
        val guess = x.guess.trim()
        return when {
            x.why == Extraction.Ask.WHY_AMBIGUOUS && x.options.isNotEmpty() ->
                "$amount، أنهي واحد؟ " + x.options.joinToString(" ولا ") + "؟ قولي أنهي واحد وأنا أسجله."
            x.why == Extraction.Ask.WHY_GENERIC && guess.isNotEmpty() ->
                "$amount على «$guess»: $guess إيه بالظبط؟ قولي الرقم ده بيخص إيه وأنا أسجله."
            guess.isNotEmpty() ->
                "$amount، تقصد «$guess»؟ قول «أيوه» وأنا أسجلها، أو قولي الرقم ده بيخص إيه."
            else ->
                "$amount — بتاعة إيه؟ مش هحسبها قبل ما تقولي الرقم ده بيخص إيه."
        }
    }

    private fun isConfirmation(text: String): Boolean {
        val words = Text.words(text)
        return words.isNotEmpty() && words.size <= 3 && words.all { it in CONFIRM_WORDS }
    }

    /**
     * «أيوه» binds the note the app just asked about, and only that one: the message immediately
     * before it in the same chat, still carrying a number that never became a fact. If he said
     * anything else in between, the question is off the table and nothing is written.
     */
    // tx-inherited: captureIn opens the transaction and calls this
    private fun bindPendingNote(
        confirmation: Segment,
        day: String,
        said: MutableList<String>,
        asked: MutableList<String>,
    ): Fact? {
        val others =
            store.recentSegments(20, confirmation.chatId)
                .filter { it.messageUid != confirmation.messageUid && it.userMessage }
        val lastUid = others.firstOrNull()?.messageUid ?: return null
        val extractor = buildExtractor()
        val note = others.filter { it.messageUid == lastUid }.firstOrNull { extractor.lenient(it) != null } ?: return null
        // A note is only pending if reading it the normal way typed nothing. Otherwise it already
        // became a fact when he said it, and «أيوه» would write the same sentence a second time
        // under a second key, which is how one sentence became two facts the first time I tried this.
        if (extractor.extract(note).any { it is Extraction.Typed }) return null
        val x = extractor.lenient(note) ?: return null
        if (store.versions(x.key).any { it.sourceSegmentId == note.id }) return null
        val (fact, conflict) = applyTyped(x, note, day)
        if (conflict != null) asked.add(Contradictions.question(conflict))
        if (fact != null) said.add("سجلتها: ${x.subject} ${Text.arabic(x.valueText)} ${x.unit}".trim())
        return fact
    }

    private fun fmtNum(v: Double): String =
        if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()

    private fun defaultReview(topic: String): Int =
        when (topic) {
            TOPIC_MONEY -> 60
            TOPIC_WORK -> 90
            TOPIC_HEALTH -> 30
            else -> 180
        }

    private fun isQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.endsWith("?") || t.endsWith("\u061f")) return true
        val first = Text.words(t).firstOrNull() ?: return false
        return first in QUESTION_WORDS
    }

    companion object {
        /** Words that answer a yes or no question and nothing else. */
        private val CONFIRM_WORDS: Set<String> =
            setOf(
                "ايوه", "ايوة", "ايوا", "أيوه", "أيوة", "أيوا", "صح", "تمام", "مظبوط", "ظبط", "بالظبط",
                "اكيد", "أكيد", "كده", "ايوه صح", "ماشي",
            )

        private val QUESTION_WORDS =
            setOf("ايه", "إيه", "كام", "امتي", "امتى", "فين", "مين", "ليه", "ازاي", "إزاي", "هل", "هو", "هي",
                "عايز", "ينفع", "ممكن", "قد", "أنهي", "انهي", "كام؟")
    }
}

object Contradictions {
    fun question(c: Contradiction): String {
        val u = if (c.newUnit.isEmpty()) "" else " " + c.newUnit
        val old = Text.arabic(c.oldValue) + if (c.oldUnit.isEmpty()) "" else " " + c.oldUnit
        val new = Text.arabic(c.newValue) + u
        return "إنت قلت قبل كده $old، دلوقتي $new — أنهي فيهم؟"
    }
}
