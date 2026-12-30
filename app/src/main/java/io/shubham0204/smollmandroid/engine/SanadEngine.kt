package io.shubham0204.smollmandroid.engine

import android.content.Context
import io.shubham0204.smollmandroid.engine.math.MathBrain
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.abs

/**
 * The pipeline: normalise -> route (domain, then topic) -> match -> resolve context -> compose ->
 * verify -> governor.
 *
 * Nothing invents an answer. If the pipeline cannot produce a reply traceable to the corpus, the
 * governor downgrades it to a question.
 */
data class SlotValue(val value: Any, val source: String)

data class DialogueState(
    var lastIntentId: String? = null,
    var lastTopic: String? = null,
    var pendingSlot: String? = null,
    val slots: MutableMap<String, SlotValue> = mutableMapOf(),
    var lastReplyText: String? = null,
    val lastRender: MutableMap<String, String> = mutableMapOf(),
    /**
     * What the last few turns were. It lives here so a conversation is one object: the engine
     * reads it, the context rules read it, and a caller that keeps a DialogueState keeps the
     * thread. It changes nothing unless a ContextRules is passed to the engine.
     */
    val context: CtxState = CtxState(),
)

enum class ReplyKind { ANSWER, CLARIFY, FALLBACK, ASK_SLOT }

data class Reply(
    val text: String,
    val intentId: String?,
    val kind: ReplyKind,
    val score: Double,
    val stage: String,
    val followups: List<String> = emptyList(),
)

data class TraceStep(val name: String, val detail: String)

data class Answer(
    val reply: Reply,
    val domain: String?,
    val topic: String?,
    val trace: List<TraceStep>,
)

private data class Candidate(val intentId: String, val score: Double, val stage: String)

private data class MatchResult(
    val intent: Intent?,
    val score: Double,
    val stage: String,
    val runnerUp: Candidate? = null,
)

/** One thing he said before, with the day he said it. What counts as a hit is memory's call. */
data class MessageHit(val text: String, val date: String)

/**
 * The only place the engine touches his notes. It asks a question and gets dated answers back; how
 * they are stored, indexed or ranked is not its business, which is what lets a second store replace
 * this one later without the engine changing.
 */
interface MessageSearch {
    fun search(query: String, limit: Int = 3): List<MessageHit>
}

class SanadEngine(
    private val domains: List<Domain>,
    private val source: CorpusSource? = null,
    /** Numbers the compute kinds read by id. Empty means the fact-backed kinds ask instead of guess. */
    private val facts: Map<String, Double> = emptyMap(),
    /** His notes. Null means a recall question asks instead of pretending it found nothing. */
    private val search: MessageSearch? = null,
    /**
     * The context layer, off by default. Null means the pipeline is exactly the one that shipped:
     * no rule is evaluated, no state is read, no reply changes. Pass ContextRules to turn it on.
     */
    private val contextRules: ContextRules? = null,
) {

    constructor(context: Context) : this(CorpusLoader.load(context), null, FactsLoader.load(context), null)

    /** The seam the prebuilt index plugs into: two calls, nothing else. */
    constructor(source: CorpusSource) : this(source.domains(), source)

    val domainNames: List<String> get() = domains.map { it.name }
    val intentCount: Int get() = domains.sumOf { it.intents.size }
    val formCount: Int get() = domains.sumOf { d -> d.intents.sumOf { it.forms.size } }
    val topicCount: Int get() = domains.sumOf { it.topics.size }

    /** Intents of one topic, through the source when one is wired, else from the loaded tree. */
    fun intentsFor(topic: String): List<Intent> {
        source?.let { return it.intentsFor(topic) }
        return domains.flatMap { it.topics }.firstOrNull { it.name == topic }?.intents ?: emptyList()
    }

    /** The tree as numbers, so growth is visible rather than claimed. */
    fun tree(): Map<String, Map<String, Int>> =
        domains.associate { d -> d.name to d.topics.associate { it.name to it.intents.size } }

    fun respond(text: String, state: DialogueState = DialogueState(), now: LocalDateTime = LocalDateTime.now()): Answer {
        val trace = ArrayList<TraceStep>()
        // «الشيفت» then «8 ساعات» then «هخلص امتى؟» is one idea sent in three messages. When the
        // burst rule fires, the messages are joined and the sum is what gets classified, so a
        // partial part is never answered on its own.
        var effText = text
        var norm = ArabicText.normalise(effText)
        trace.add(TraceStep("normalise", norm))
        if (norm.isEmpty()) {
            val (reply, _) = fallback(state, trace, "empty")
            return Answer(reply, null, null, trace)
        }

        // ---- the maths brain gets first refusal: it computes, it never guesses
        MathBrain.solve(text)?.let { m ->
            trace.add(TraceStep("math", m.kind))
            val kind =
                when (m.kind) {
                    "error" -> ReplyKind.FALLBACK
                    "ask" -> ReplyKind.CLARIFY
                    else -> ReplyKind.ANSWER
                }
            return Answer(Reply(m.text, "math_brain", kind, 1.0, "math"), "math", null, trace)
        }

        // ---- context layer: what this message means given the one before it
        if (contextRules != null) {
            val cs = state.context
            cs.turn += 1
            // The intent that answered last turn was set during that turn, so its turn number is the
            // one before this. Without this the gap keeps growing and r05_stale_context eventually
            // treats a live conversation as a dead one.
            if (state.lastIntentId != null && state.lastReplyText != null) cs.lastIntentTurn = cs.turn - 1
            cs.lastIntentId = state.lastIntentId
            cs.pendingSlot = state.pendingSlot
            // What the last reply was, inferred from what the state kept: a pending slot means the
            // engine asked for it, a last reply without one means it answered, neither means the
            // fallback asked him to rephrase.
            cs.lastReplyKind = when {
                state.pendingSlot != null && state.lastReplyText != null -> "ASK_SLOT"
                state.lastReplyText != null -> "ANSWER"
                else -> "none"
            }
            cs.lastRender.clear()
            cs.lastRender.putAll(state.lastRender)
            // The previous message, kept before this one replaces it: the burst rule joins it with
            // the current message, and reading it after the assignment joined the message with
            // itself («8 ساعات 8 ساعات»), which is how the burst path corrupted what it assembles.
            val prevText = cs.lastText
            cs.prevWasFragment = prevText?.let { contextRules.looksFragment(it) } ?: false
            cs.prevWasQuestion = prevText?.let { contextRules.looksQuestion(it) } ?: false
            cs.lastText = text
            val nowMs = now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            // The burst window is the gap between his messages, so it is measured against the last
            // one rather than assumed: two messages a minute apart are one idea, ten apart are two.
            cs.given["within_burst"] = cs.lastMessageAtMs > 0L && (nowMs - cs.lastMessageAtMs) <= BURST_WINDOW_MS
            val decision = contextRules.decide(text, cs, nowMs)
            cs.lastMessageAtMs = nowMs
            trace.add(TraceStep("context", "${decision.action.name} ${decision.ruleId}"))

            val askText = decision.ask ?: "وضّحلي أكتر؟"
            when (decision.action) {
                CtxAction.PASS -> Unit
                CtxAction.ASK, CtxAction.REASK_SLOT, CtxAction.ASK_AFTER_GRACE ->
                    return Answer(Reply(askText, state.lastIntentId, ReplyKind.CLARIFY, 1.0, "context"), null, null, trace)
                CtxAction.REPEAT_LAST, CtxAction.CONFIRM_LAST -> {
                    val last = state.lastReplyText
                    if (last != null) return Answer(Reply(last, state.lastIntentId, ReplyKind.ANSWER, 1.0, "context"), null, null, trace)
                }
                // A value that answers the slot we just asked for, and a correction of a value he
                // already gave, are both "answer the last question again with this number in it":
                // the compose path already replaces a slot value the message carries and recomputes,
                // so both land on the same pinned intent instead of inventing a second code path.
                CtxAction.RESOLVE_LAST, CtxAction.FILL_AND_RESOLVE, CtxAction.REPAIR_SLOT,
                CtxAction.EXPLAIN_COMPUTE, CtxAction.EXPAND_DETAIL, CtxAction.SIMPLIFY_LAST -> {
                    val id = state.lastIntentId
                    val pinned = id?.let { i -> domains.firstNotNullOfOrNull { d -> d.intents.firstOrNull { it.id == i }?.let { d to it } } }
                    if (pinned != null) {
                        trace.add(TraceStep("context", "pinned ${pinned.second.id}"))
                        val (reply, _) = within(pinned.first.corpus, pinned.first, MatchResult(pinned.second, 1.0, "context"), effText, state, norm, now, trace)
                        // The governor runs on this path too: a pinned answer is still an answer,
                        // and an unfilled {slot} here is the same defect it is anywhere else.
                        val governed = verifyAndGovern(pinned.first.corpus, reply, text, state, trace)
                        return Answer(governed, pinned.first.name, governed.intentId, trace)
                    }
                }
                CtxAction.APPEND_BURST -> {
                    val joined = ((prevText ?: "") + " " + text).trim()
                    effText = joined
                    norm = ArabicText.normalise(joined)
                    trace.add(TraceStep("burst", "joined: $norm"))
                }
                CtxAction.CLEAR_AND_ROUTE -> {
                    state.pendingSlot = null
                    state.lastIntentId = null
                    trace.add(TraceStep("context", "cleared, routing"))
                }
                else -> trace.add(TraceStep("context", "${decision.action.name} not wired yet, routing normally"))
            }
        }

        // ---- stage 1: which domain
        val domainScores =
            domains.map { d -> Triple(d, match(d.corpus, effText, state), d.name) }
                .sortedWith(compareByDescending<Triple<Domain, MatchResult, String>> { it.second.score }.thenBy { it.third })
        val (domain, domainMatch, _) = domainScores.first()
        val second = if (domainScores.size > 1) domainScores[1].second.score else 0.0
        trace.add(TraceStep("domain", "${domain.name}=${fmt(domainMatch.score)} next=${fmt(second)}"))

        if (second >= CLARIFY_MIN &&
            domainMatch.score >= domain.answerMin &&
            domainMatch.score - second < BRAIN_MARGIN &&
            domainMatch.score < 0.95
        ) {
            val other = domainScores[1].first.label
            trace.add(TraceStep("governor", "blocked: two domains too close"))
            return Answer(
                Reply(
                    "تقصد ${domain.label} ولا $other؟ اكتبها بطريقة توضّح.",
                    null,
                    ReplyKind.CLARIFY,
                    domainMatch.score,
                    "route",
                ),
                null,
                null,
                trace,
            )
        }

        // ---- stage 2: which topic inside the domain, if the topic is big enough to answer alone
        var corpus = domain.corpus
        var chosenMatch = domainMatch
        var topicName: String? = null
        val topicScores =
            domain.topics
                .filter { it.canAnswerAlone }
                .map { t -> Triple(t, match(t.corpus, text, state), t.name) }
                .sortedWith(compareByDescending<Triple<TopicBrain, MatchResult, String>> { it.second.score }.thenBy { it.third })
        val bestTopic = topicScores.firstOrNull()
        // A topic may only narrow the field when it is a confident, unambiguous choice. shift_target
        // matched «الشيفت بتاعي هيخلص الساعة كام» at 0.69 and took the question away from work/shifts,
        // where shift_end lives, so the shift-end question was answered with a clarify about targets.
        // If the topic's own match is ambiguous, or no better than what the whole domain found, the
        // domain keeps the field and every intent in it stays reachable.
        val topicAmbiguous =
            bestTopic?.second?.runnerUp?.let { bestTopic.second.score - it.score < MARGIN } ?: false
        val topicBeatsDomain = bestTopic != null && bestTopic.second.score > domainMatch.score
        if (bestTopic != null && bestTopic.second.score >= bestTopic.first.answerMin && !topicAmbiguous && topicBeatsDomain) {
            corpus = bestTopic.first.corpus
            chosenMatch = bestTopic.second
            topicName = bestTopic.first.name
            trace.add(TraceStep("topic", "${bestTopic.first.name}=${fmt(bestTopic.second.score)}"))
        } else {
            trace.add(TraceStep("topic", "none usable -> domain corpus"))
        }

        val (reply, _) = within(corpus, domain, chosenMatch, text, state, norm, now, trace)
        val governed = verifyAndGovern(corpus, reply, effText, state, trace)
        return Answer(governed, domain.name, topicName, trace)
    }

    // ------------------------------------------------------------------ match

    private fun match(corpus: Corpus, text: String, state: DialogueState): MatchResult {
        val norm = ArabicText.normalise(text)
        if (norm.isEmpty()) return MatchResult(null, 0.0, "empty")

        // A not_form is a promise that this intent must not answer this message. It used to be
        // checked only in the keyword stage, so «الشيفت بتاعي هيخلص الساعة كام» was answered by
        // time_now through the contains stage, where its «الساعة كام» sits inside the sentence, and
        // the shift question came back with the clock. It is now honoured here and in the contains
        // stage, with one condition in that stage: see the note there.
        corpus.exactMatches(norm).filterNot { id ->
            corpus.byId[id]?.def?.not_forms?.any { ArabicText.normalise(it) in norm } == true
        }.takeIf { it.isNotEmpty() }?.let {
            return MatchResult(corpus.byId.getValue(bestOf(it, corpus)), 1.0, "exact")
        }

        val stripped = ArabicText.stripFillers(norm)
        corpus.fillerMatches(stripped).takeIf { it.isNotEmpty() }?.let {
            return MatchResult(corpus.byId.getValue(bestOf(it, corpus)), 0.97, "filler")
        }

        val qTokens = ArabicText.tokens(norm)
        val known = corpus.candidates(norm)
        val contained = ArrayList<Candidate>()
        for (id in known) {
            val intent = corpus.byId.getValue(id)
            for (form in intent.normForms) {
                val ft = ArabicText.tokens(form)
                if (ft.size < 2 || ft.size > qTokens.size) continue
                // A not_form says "this form is not what the message means". It can only say that
                // when it is NOT part of the form itself: hourly_rate's «سعر الساعة كام» contains
                // its own not_form «الساعة كام», and blocking on that made a price question
                // unanswerable. A not_form from outside the form («هيخلص» against time_now's
                // «الساعة كام») still blocks, which is what stops a shift-end question answering
                // with the clock.
                val formTokens = ft.toSet()
                val blockedHere =
                    intent.def.not_forms.any { nf ->
                        val n = ArabicText.normalise(nf)
                        n.isNotEmpty() && n in norm && !formTokens.containsAll(ArabicText.tokens(n))
                    }
                if (blockedHere) continue
                // A form that sits inside a longer sentence as a contiguous run is evidence even
                // when it covers a quarter of it: «انت روبوت ولا انسان» carries «انت روبوت». The
                // adversarial set is the guard against this becoming a matcher that answers
                // anything, so the constant only moves with that set measured.
                if (ft.size.toDouble() / qTokens.size < 0.25) continue
                var hit = false
                for (start in 0..(qTokens.size - ft.size)) {
                    if (qTokens.subList(start, start + ft.size) == ft) {
                        val ratio = ft.size.toDouble() / qTokens.size
                        contained.add(Candidate(id, minOf(0.95, 0.88 + 0.07 * ratio), "contains"))
                        hit = true
                        break
                    }
                }
                if (hit) break
            }
        }
        if (contained.isNotEmpty()) {
            contained.sortWith(compareByDescending<Candidate> { it.score }.thenBy { it.intentId })
            val top = contained[0]
            return MatchResult(corpus.byId.getValue(top.intentId), top.score, top.stage, contained.getOrNull(1))
        }

        contextIntent(state, norm, corpus)?.let { return MatchResult(it, 0.9, "context") }

        // «2 العصر» on its own is how a person answers «بدأت الساعة كام؟», and it is the form the
        // app itself offers as an example. A value for the slot we just asked for continues the
        // intent that asked, whether or not the message carries a follow-up word.
        pendingSlotIntent(text, state, corpus)?.let { return MatchResult(it, 0.9, "pending") }

        val cands = ArrayList<Candidate>()
        for (id in known) {
            val intent = corpus.byId.getValue(id)
            val s = keywordScore(corpus, norm, intent, known)
            if (s <= 0.0) continue
            if (intent.def.not_forms.any { ArabicText.normalise(it) in norm }) continue
            cands.add(Candidate(id, 0.5 + 0.5 * s, "keyword"))
        }
        cands.sortWith(compareByDescending<Candidate> { it.score }.thenBy { it.intentId })
        for (c in cands.take(25)) {
            val intent = corpus.byId.getValue(c.intentId)
            val best = intent.normForms.maxOfOrNull { ArabicText.fuzzyRatio(norm, it) } ?: 0.0
            val fuzzy = 0.4 + 0.4 * best
            if (fuzzy > c.score) {
                val idx = cands.indexOf(c)
                if (idx >= 0) cands[idx] = Candidate(c.intentId, fuzzy, "fuzzy")
            }
        }
        cands.sortWith(
            compareByDescending<Candidate> { it.score }
                .thenByDescending { corpus.byId[it.intentId]?.def?.priority ?: 0 }
                .thenBy { it.intentId },
        )
        if (cands.isEmpty()) return MatchResult(null, 0.0, "none")
        return MatchResult(
            corpus.byId.getValue(cands[0].intentId),
            round4(cands[0].score),
            cands[0].stage,
            cands.getOrNull(1),
        )
    }

    private fun bestOf(ids: List<String>, corpus: Corpus): String =
        ids.sortedWith(compareByDescending<String> { corpus.byId[it]?.def?.priority ?: 0 }.thenBy { it })[0]

    private fun keywordScore(corpus: Corpus, norm: String, intent: Intent, known: Set<String>): Double {
        val qAll = ArabicText.contentTokens(norm)
        if (qAll.isEmpty()) return 0.0
        val q = qAll.filter { it in known }.toSet()
        var best = 0.0
        for (form in intent.contentForms) {
            if (form.isEmpty()) continue
            val overlap = q.intersect(form).size
            if (overlap == 0) continue
            var dice = 2.0 * overlap / (q.size + form.size)
            dice *= q.size.toDouble() / maxOf(1, qAll.size)
            best = maxOf(best, dice)
        }
        var kwHit = 0.0
        for ((k, w) in intent.def.keywords) {
            if (ArabicText.stem(ArabicText.normalise(k)) in qAll) kwHit += w
        }
        return minOf(1.0, best + minOf(0.30, kwHit * 0.10))
    }

    /** The intent whose pending slot this message fills, if that is what it is. */
    private fun pendingSlotIntent(text: String, state: DialogueState, corpus: Corpus): Intent? {
        val pendingId = state.lastIntentId ?: return null
        val pendingName = state.pendingSlot ?: return null
        val intent = corpus.byId[pendingId] ?: return null
        val slot = intent.def.slots.firstOrNull { it.name == pendingName } ?: return null
        val value = extractSlotsFor(intent, text, slot.name)
        return if (value != null) intent else null
    }

    /** What the last message would put in one named slot, or null. */
    private fun extractSlotsFor(intent: Intent, text: String, slotName: String): Any? =
        extractSlots(text, intent)[slotName]

    private val FOLLOW_UPS = setOf("وكمان", "كمان", "بعدين", "امتي", "ليه", "ازاي", "طيب", "تمام", "ماشي", "وكمان")

    private fun contextIntent(state: DialogueState, norm: String, corpus: Corpus): Intent? {
        val toks = ArabicText.tokens(norm)
        // a pending slot only pulls the next turn back when the turn looks like an answer:
        // short, or carrying a value. A full new question must not be hijacked.
        if (state.pendingSlot != null && state.lastIntentId != null) {
            // Length is a proxy that fails on exactly the questions he asks: «الوقت دلوقتي كام؟»
            // is three tokens and is a question, not an answer. A turn with a question word in it
            // is never taken as the answer to a pending slot.
            val asksSomething = toks.any { it in ArabicText.QUESTION }
            val looksLikeAnswer =
                (!asksSomething && toks.size <= 4) ||
                    Values.parseNumber(norm) != null ||
                    Values.parseTime(norm) != null
            if (looksLikeAnswer) return corpus.byId[state.lastIntentId]
        }
        val tokens = ArabicText.tokens(norm)
        if (tokens.size <= 3 && tokens.any { it in FOLLOW_UPS } && state.lastIntentId != null) {
            return corpus.byId[state.lastIntentId]
        }
        return null
    }

    // ------------------------------------------------------------------ answer

    private fun within(
        corpus: Corpus,
        domain: Domain,
        m: MatchResult,
        text: String,
        state: DialogueState,
        norm: String,
        now: LocalDateTime,
        trace: MutableList<TraceStep>,
    ): Pair<Reply, DialogueState> {
        val intent = m.intent
        if (intent != null && intent.id != state.lastIntentId) {
            // slots belong to the question that asked for them; carrying them into a new
            // intent hands him yesterday's hours with today's answer
            state.slots.clear()
            state.pendingSlot = null
        }
        if (intent == null || m.score < CLARIFY_MIN) {
            trace.add(TraceStep("match", "none (${fmt(m.score)})"))
            return fallback(state, trace, "no match")
        }
        if (m.score < domain.answerMin) {
            trace.add(TraceStep("match", "weak (${fmt(m.score)}) -> ask"))
            return fallback(state, trace, "weak match")
        }
        val runner = m.runnerUp
        // A clarify that offers the same answer twice is worse than no question: two intents in one
        // topic share a category label, so «تقصد الهدف ولا الهدف؟» is what the user saw. When the
        // labels do not differ, the choice is not one the user can make, so the top match answers.
        val label = intent.category.ifEmpty { intent.id }
        val otherLabel = runner?.let { corpus.byId[it.intentId] }?.category?.ifEmpty { runner.intentId } ?: runner?.intentId
        val labelsDiffer = otherLabel != null && otherLabel != label
        if (runner != null && m.score - runner.score < MARGIN && m.score < 0.95 && !labelsDiffer) {
            // The two candidates cannot be told apart by the question we would ask, so a weak match
            // among them is not evidence: ask him to rephrase instead of picking one.
            if (m.score < 0.85) return fallback(state, trace, "ambiguous, same label")
        }
        if (runner != null && m.score - runner.score < MARGIN && m.score < 0.95 && labelsDiffer) {
            val other = corpus.byId[runner.intentId]
            trace.add(TraceStep("match", "ambiguous ${intent.id} vs ${runner.intentId}"))
            return Pair(
                Reply(
                    "تقصد ${intent.category.ifEmpty { intent.id }} ولا ${other?.category?.ifEmpty { runner.intentId } ?: runner.intentId}؟",
                    intent.id,
                    ReplyKind.CLARIFY,
                    m.score,
                    m.stage,
                ),
                state,
            )
        }

        trace.add(TraceStep("match", "${intent.id} ${fmt(m.score)} (${m.stage})"))

        // A value the message carries replaces what was there. Keeping the first value meant
        // «لو بدأت ٢ العصر» then «لو بدأت ١٠ الصبح» still computed from 2pm.
        //
        // A bare hour from 1 to 6 is the afternoon, because that is what it means to a driver, and
        // the reply says so in its own words («لو بدأت 3 بعد الظهر») so he can see the reading and
        // correct it with one word. The slot's source records that it was assumed, so the trace and
        // the tests can tell an assumption from a figure he gave.
        val bareHour = ArabicText.tokens(norm).none { it in CLOCK_WORDS }
        for ((name, value) in extractSlots(text, intent)) {
            val isTimeSlot = intent.def.slots.firstOrNull { it.name == name }?.type == "time"
            val mins = (value as? Number)?.toInt()
            if (isTimeSlot && bareHour && mins != null && mins in 60..360) {
                state.slots[name] = SlotValue(mins + 720, "assumed")
                trace.add(TraceStep("assume", "$name=+12h (bare hour read as afternoon)"))
            } else {
                state.slots[name] = SlotValue(value, "input")
            }
        }

        for (slot in intent.def.slots) {
            if (!state.slots.containsKey(slot.name)) {
                state.lastIntentId = intent.id
                state.pendingSlot = slot.name
                trace.add(TraceStep("slots", "missing ${slot.name} -> ask"))
                return Pair(
                    Reply(
                        slot.ask.ifEmpty { "محتاج أعرف ${slot.name}." },
                        intent.id,
                        ReplyKind.ASK_SLOT,
                        m.score,
                        m.stage,
                        intent.def.followups,
                    ),
                    state,
                )
            }
        }

        state.lastIntentId = intent.id
        state.lastTopic = intent.category.ifEmpty { intent.id }
        state.pendingSlot = null
        val vals = renderValues(intent, state, now, norm)
        state.lastRender.clear()
        state.lastRender.putAll(vals)
        val template = pickVariant(intent.def.replies, norm + intent.id)
        val reply = Reply(render(template, vals), intent.id, ReplyKind.ANSWER, m.score, m.stage, intent.def.followups)
        state.lastReplyText = reply.text
        trace.add(TraceStep("compose", "template=${template.take(40)}"))
        return Pair(reply, state)
    }

    private fun fallback(state: DialogueState, trace: MutableList<TraceStep>, why: String): Pair<Reply, DialogueState> {
        trace.add(TraceStep("fallback", why))
        return Pair(Reply(pickVariant(FALLBACKS, why), null, ReplyKind.FALLBACK, 0.0, "fallback"), state)
    }

    // ------------------------------------------------------------ slots + text

    private fun extractSlots(text: String, intent: Intent): Map<String, Any> {
        val norm = ArabicText.normalise(text)
        val toks = ArabicText.tokens(norm)
        val numbers = ArrayList<Pair<Int, Double>>()
        toks.forEachIndexed { i, t ->
            if (ArabicText.isNumberToken(t)) {
                t.replace(",", ".").toDoubleOrNull()?.let { numbers.add(i to it) }
            }
        }
        val used = HashSet<Int>()
        val out = LinkedHashMap<String, Any>()

        // «8 ساعات» is a length, not a clock time. Letting the time parser take the 8 there filled
        // the start slot with 8:00 and left the hours slot empty, so the engine asked for the hours
        // it had just been told. A message that names a duration never fills a time slot.
        // A clock word anywhere means the message does name a time, even when it also names a length
        // («بدأت 2 العصر وشيفت 8 ساعات»); only a message with a length and no clock word is all length.
        val namesStart = toks.indices.any { i ->
            ArabicText.isNumberToken(toks[i]) && toks.getOrNull(i - 1) in START_VERBS
        }
        val hasDuration = toks.any { it in DURATION_WORDS } && toks.none { it in CLOCK_WORDS } && !namesStart
        for (slot in intent.def.slots) {
            if (slot.type == "time" && !out.containsKey(slot.name) && !hasDuration) {
                // The clock word wins over the sentence parser. «لو الشيفت 24 ساعة وبدأت 2 العصر»
                // read the 24 as an hour, produced midnight, handed the 2 to the hours slot, and
                // answered «من 12 بالليل لـ 2 بالليل» — a confident answer to a shift that is
                // twenty-four hours long. The number next to الصبح/العصر/بالليل is the time; the
                // other number is the length, whichever order he says them in.
                val clock = clockInSentence(toks)
                val minutes = clock?.first ?: Values.parseTime(norm)
                if (minutes != null) {
                    out[slot.name] = minutes
                    // Mark the number the clock actually used, not simply the first one: in
                    // «الشيفت 24 ساعة وبدأت 2 العصر» the time is the 2, so the 24 stays available
                    // for the length. Marking the 24 instead left the hours slot reading 2 and the
                    // answer claiming a twenty-four hour shift ends after two hours.
                    val idx = clock?.second ?: numbers.firstOrNull { it.first !in used }?.first
                    if (idx != null) used.add(idx)
                }
            }
        }
        for (slot in intent.def.slots) {
            if (out.containsKey(slot.name)) continue
            when (slot.type) {
                "number" -> numbers.firstOrNull { it.first !in used }?.let {
                    out[slot.name] = it.second
                    used.add(it.first)
                }
                "text" ->
                    if (intent.id == "math_calc") {
                        extractExpression(text)?.let { out[slot.name] = it }
                    } else if (norm.length > 1) {
                        out[slot.name] = text.trim()
                    }
            }
        }
        return out
    }

    private val BURST_WINDOW_MS = 90_000L

    private val START_VERBS = setOf("بدات", "بدأت", "بدأ", "ابتديت", "ابتدت", "started")

    private val CLOCK_WORDS = setOf("الصبح", "العصر", "الظهر", "بالليل", "المغرب", "الفجر", "الصباح", "بليل", "الليل")

    private val DURATION_WORDS = setOf("ساعة", "ساعات", "ساعتين", "يوم", "أيام", "ايام", "اسبوع", "أسبوع", "شهر")

    /**
     * The clock time inside a longer sentence: a number within two words of الصبح/العصر/بالليل.
     * The full-sentence parser reads a bare time on its own but not «لو بدأت 2 العصر وشيفت 8 ساعات»,
     * which is how he actually says it.
     */
    private fun clockInSentence(toks: List<String>): Pair<Int, Int>? {
        for ((i, t) in toks.withIndex()) {
            if (!ArabicText.isNumberToken(t)) continue
            val hour = t.replace(",", ".").toDoubleOrNull()?.toInt() ?: continue
            if (hour > 24) continue
            val near = toks.subList(maxOf(0, i - 2), minOf(toks.size, i + 3))
            val word = near.firstOrNull { it in CLOCK_WORDS }
            if (word == null) {
                // «بدأت 3 وشيفت 8 ساعات» names the start with no clock word at all. The verb is the
                // marker; the hour is read as afternoon later, and the answer says which reading it took.
                val before = toks.getOrNull(i - 1)
                if (before != null && before in START_VERBS) return hour * 60 to i
                continue
            }
            val h = when (word) {
                "الصبح", "الصباح", "الفجر" -> if (hour == 12) 0 else hour
                else -> if (hour < 12) hour + 12 else hour
            }
            return h * 60 to i
        }
        return null
    }

    private fun extractExpression(text: String): String? {
        var s = text.map { if (it in '٠'..'٩') ('0' + (it - '٠')) else it }.joinToString("")
        s = s.replace("×", "*").replace("÷", "/")
        s = s.replace(Regex("[\u0623\u0625\u0622\u0671]"), "\u0627").replace("\u0649", "\u064a")
        for (w in listOf("زائد", "زايد", "زود")) s = s.replace(w, "+")
        for (w in listOf("ناقص", "ناقس", "طرح")) s = s.replace(w, "-")
        for (w in listOf("في", "ضرب")) s = s.replace(Regex("(?<![\\u0600-\\u06ff])$w(?![\\u0600-\\u06ff])"), "*")
        for (w in listOf("علي", "قسمة")) s = s.replace(Regex("(?<![\\u0600-\\u06ff])$w(?![\\u0600-\\u06ff])"), "/")
        s = s.replace(Regex("[^\\d+\\-*/().\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        if (!s.any { it.isDigit() }) return null
        if (!s.any { it in "+-*/" }) return null
        return s
    }

    private fun renderValues(
        intent: Intent,
        state: DialogueState,
        now: LocalDateTime,
        norm: String = "",
    ): Map<String, String> {
        val vals = LinkedHashMap<String, String>()
        for ((k, entry) in state.slots) {
            vals[k] = when (val v = entry.value) {
                // A parsed clock time arrives as a whole number of minutes and a parsed quantity as
                // a Double, so a Double-only check silently dropped every time slot: shift_end had
                // the hours, not the start, and answered with an unfilled {end}.
                is Number -> Values.fmtNum(v.toDouble())
                else -> v.toString()
            }
        }
        if (intent.id == "math_calc") {
            val expr = state.slots["expression"]?.value?.toString()
            if (expr != null) {
                vals["result"] = Values.evaluate(expr)?.let { Values.fmtNum(it) } ?: "مش قادر أحسبها"
            }
        } else if (intent.def.compute != null) {
            val numeric = HashMap<String, Double>()
            for ((k, entry) in state.slots) {
                val v = entry.value
                if (v is Number) numeric[k] = v.toDouble()
            }
            if (intent.def.slots.all { numeric.containsKey(it.name) }) {
                runCatching { Values.compute(intent.def.compute, numeric, now, facts) }.getOrNull()?.let { vals.putAll(it) }
            }
        }
        val replies = intent.def.replies.joinToString(" ")
        // Only fill these when the compute did not already answer them. «بكرة {date}» asked for
        // tomorrow and was given today, because this overwrote what date_tomorrow had just computed
        // — a wrong number that passes the governor because it looks grounded. A declared compute
        // always wins over a default fill.
        if ("{clock}" in replies && !vals.containsKey("clock")) vals["clock"] = Values.fmtTime(now.hour * 60 + now.minute)
        if ("{date}" in replies && !vals.containsKey("date")) vals["date"] = Values.isoDate(now)
        if ("{weekday}" in replies && !vals.containsKey("weekday")) vals["weekday"] = Values.weekdayName(now.toLocalDate())
        if ("{last_reply}" in replies) vals["last_reply"] = state.lastReplyText ?: "مفيش رد قبل كده."
        // The recall intents: the trigger words are the question's own forms, so what is left of the
        // sentence after removing them is what to search for. No search seam means no hit, and the
        // reply says so rather than pretending.
        if (intent.def.retrieval == "messages") {
            val trigger = intent.contentForms.flatten().toSet()
            val query = ArabicText.tokens(norm).filter { it !in trigger && it !in ArabicText.STOP }.joinToString(" ")
            val hits = search?.search(query.ifEmpty { norm }, 3) ?: emptyList()
            vals["query"] = query
            vals["hits"] = hits.size.toString()
            vals["hit_text"] =
                hits.firstOrNull()?.let { "«${it.date}: ${it.text}»" } ?: "مفيش حاجة عندي عن كده"
        }
        return vals
    }

    // -------------------------------------------------------- verify + governor

    private fun verifyAndGovern(
        corpus: Corpus,
        reply: Reply,
        text: String,
        state: DialogueState,
        trace: MutableList<TraceStep>,
    ): Reply {
        if (reply.kind != ReplyKind.ANSWER) {
            trace.add(TraceStep("governor", "allow ${reply.kind.name.lowercase()}"))
            return reply
        }
        if (reply.intentId == "math_brain") {
            // computed by the maths brain, every number shown in the working
            trace.add(TraceStep("governor", "allow math"))
            return reply
        }
        val intent = reply.intentId?.let { corpus.byId[it] }
        if (intent == null) return downgrade(reply, trace, "intent not in corpus")

        for (name in PLACEHOLDER.findAll(reply.text).map { it.groupValues[1] }) {
            if (!state.slots.containsKey(name) && !state.lastRender.containsKey(name)) {
                return downgrade(reply, trace, "slot $name unfilled")
            }
        }
        val used = HashSet<String>()
        intent.def.replies.forEach { t -> PLACEHOLDER.findAll(t).forEach { used.add(it.groupValues[1]) } }
        for (name in used) {
            if (state.lastRender.containsKey(name)) continue
            if (intent.id == "math_calc") continue
            val entry = state.slots[name] ?: return downgrade(reply, trace, "slot $name has no source")
            if (entry.source !in setOf("input", "state", "computed", "assumed")) {
                return downgrade(reply, trace, "slot $name source ${entry.source}")
            }
        }
        // A shift that ends where it began is not an answer, it is arithmetic on a value we never
        // had. Speaking it would be the one failure that costs him the whole assistant, so the
        // governor refuses it and the app asks instead.
        val startShown = state.lastRender["start"]
        val endShown = state.lastRender["end"]
        if (startShown != null && endShown != null && startShown == endShown) {
            return downgrade(reply, trace, "zero-length shift")
        }
        val hoursGiven = (state.slots["hours"]?.value as? Number)?.toDouble()
        if (hoursGiven != null && hoursGiven <= 0.0) return downgrade(reply, trace, "non-positive hours")
        if (!numbersGrounded(reply.text, intent, state, text)) {
            return downgrade(reply, trace, "number not grounded in input")
        }
        trace.add(TraceStep("governor", "allow answer"))
        return reply
    }

    private fun numbersGrounded(reply: String, intent: Intent, state: DialogueState, text: String): Boolean {
        val allowed = HashSet<String>()
        NUM.findAll(text).forEach { allowed.add(it.value) }
        state.slots.values.forEach { e -> NUM.findAll(e.value.toString()).forEach { allowed.add(it.value) } }
        state.lastRender.values.forEach { v -> NUM.findAll(v).forEach { allowed.add(it.value) } }
        intent.def.replies.forEach { t -> NUM.findAll(t).forEach { allowed.add(it.value) } }
        val found = NUM.findAll(reply).map { it.value }.toSet()
        return allowed.containsAll(found)
    }

    private fun downgrade(reply: Reply, trace: MutableList<TraceStep>, why: String): Reply {
        trace.add(TraceStep("governor", "blocked: $why"))
        return Reply(
            "مش متأكد إني أفهم سؤالك صح. تقدر توضحه أكتر؟",
            reply.intentId,
            ReplyKind.CLARIFY,
            reply.score,
            reply.stage,
        )
    }

    companion object {
        private val PLACEHOLDER = Regex("\\{(\\w+)\\}")
        private val NUM = Regex("\\d+(?:\\.\\d+)?")

        val FALLBACKS =
            listOf(
                "السؤال ده مش عندي. تقدر تقوله بطريقة تانية؟",
                "معرفش إجابة السؤال ده من اللي متسجل عندي. وضّحلي أكتر؟",
                "مش لاقي رد مناسب لده. قولي تقصد إيه بالظبط؟",
            )

        fun pickVariant(replies: List<String>, seed: String): String {
            if (replies.isEmpty()) return ""
            val h = seed.hashCode().toLong() and 0xffffffffL
            return replies[(h % replies.size).toInt()]
        }

        fun render(template: String, slots: Map<String, String>): String {
            var out = template
            for ((k, v) in slots) out = out.replace("{$k}", v)
            return out
        }

        private fun round4(v: Double): Double = Math.round(v * 10000.0) / 10000.0

        private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
    }
}
