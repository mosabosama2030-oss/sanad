package io.shubham0204.smollmandroid.engine

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The context layer: what a short message means given what was said before it.
 *
 * It is data, not prose. `app/src/main/assets/context/rules.json` holds 38 ordered rules, each a
 * set of predicate tests and one action; the first rule whose tests all pass wins. The markers,
 * the shapes of a verbless message and the pronouns come from their own files beside it. Nothing
 * here invents a fact: an action either continues the last intent, fills a slot it was asked for,
 * or asks.
 *
 * The rules are evaluated in file order and `r29_default` (always true) must stay last; it is the
 * PASS that keeps a real question going down the ordinary matching path.
 */
enum class CtxAction {
    RESOLVE_LAST,
    FILL_AND_RESOLVE,
    REASK_SLOT,
    REPAIR_SLOT,
    REPEAT_LAST,
    EXPLAIN_COMPUTE,
    EXPAND_DETAIL,
    SIMPLIFY_LAST,
    CONFIRM_LAST,
    CLEAR_AND_ROUTE,
    POP_TOPIC,
    ASK,
    PASS,
    APPEND_BURST,
    SET_TOPIC_AND_ASK,
    FILL_FROM_TOPIC,
    ASK_IF_NO_INTENT,
    ASK_AFTER_GRACE,
    ANSWER_NEW_THEN_REASK,
    ;

    companion object {
        fun of(name: String): CtxAction? = entries.firstOrNull { it.name == name }
    }
}

/**
 * The conversation state the rules read. It is filled by the engine as a conversation moves and is
 * never guessed from the current message alone.
 */
data class CtxState(
    var turn: Int = 0,
    var lastIntentTurn: Int = 0,
    var lastIntentId: String? = null,
    var lastQuestionKind: String = "none",
    var pendingSlot: String? = null,
    var pendingSlotAsk: String? = null,
    val entities: MutableList<CtxEntity> = mutableListOf(),
    var lastAnswerSubject: String? = null,
    val topicStack: MutableList<String> = mutableListOf(),
    var lastReplyKind: String = "none",
    val lastRender: MutableMap<String, String> = mutableMapOf(),
    var prevWasFragment: Boolean = false,
    var prevWasQuestion: Boolean = false,
    var lastMessageAtMs: Long = 0L,
    /** The previous message as it was typed, so the next turn can tell whether it was a fragment. */
    var lastText: String? = null,
    /**
     * Facts the engine already established elsewhere (how many slots match, whether a compute is
     * in the last render). They win over what this class can see from the text alone.
     */
    val given: MutableMap<String, Any?> = mutableMapOf(),
)

/** A thing he named, with the gender the corpus gave it. */
data class CtxEntity(val name: String, val gender: String? = null)

data class CtxDecision(
    val action: CtxAction,
    val ruleId: String,
    val ask: String? = null,
)

class ContextRules private constructor(
    private val markers: List<Marker>,
    private val rules: List<Rule>,
    private val pronouns: Map<String, String?>,
    private val fragmentLexicon: Set<String>,
    private val burstWindowSeconds: Long,
) {
    data class Marker(val id: String, val cls: String, val surfaces: List<String>)

    /** Every single-word marker surface, so a waw-prefixed marker is never read as a new object. */
    private val markerWords: Set<String> by lazy {
        markers.flatMap { m -> m.surfaces.map { ArabicText.normalise(it) } }.filter { !it.contains(' ') }.toSet()
    }
    data class Rule(val id: String, val test: JsonObject, val action: CtxAction)

    /** First rule whose every test passes. `r29_default` guarantees a decision. */
    fun decide(text: String, state: CtxState, nowMs: Long = System.currentTimeMillis()): CtxDecision {
        val facts = facts(text, state, nowMs)
        for (rule in rules) {
            if (matches(rule.test, facts)) {
                return CtxDecision(rule.action, rule.id, askFor(rule.action, facts))
            }
        }
        return CtxDecision(CtxAction.PASS, "no_rule", null)
    }

    /** The raw test of one rule, for measuring a vector that disagrees. */
    fun ruleTest(id: String): String = rules.firstOrNull { it.id == id }?.test?.toString() ?: "none"

    /** Rule ids in file order, for measuring which rule a vector lands on. */
    fun ruleIds(): List<String> = rules.map { it.id }

    /** True when the message is a piece of one idea rather than a complete question. */
    fun looksFragment(text: String): Boolean {
        val norm = ArabicText.normalise(text)
        return shapeOf(norm, ArabicText.tokens(norm), CtxState()) in FRAGMENT_SHAPES
    }

    /** True when the message asks something, whatever else it carries. */
    fun looksQuestion(text: String): Boolean {
        val norm = ArabicText.normalise(text)
        return hasQuestionWord(ArabicText.tokens(norm), norm)
    }

    /** The shape this class reads for a message, for measuring a vector that disagrees. */
    fun debugShape(text: String, st: CtxState = CtxState()): String? {
        val norm = ArabicText.normalise(text)
        return shapeOf(norm, ArabicText.tokens(norm), st)
    }

    /** The class of the longest marker surface found in the message, or null. */
    fun markerClass(text: String): String? {
        val norm = ArabicText.normalise(text)
        var best: Marker? = null
        var bestLen = 0
        for (m in markers) {
            for (s in m.surfaces) {
                val n = ArabicText.normalise(s)
                if (n.isEmpty()) continue
                if (!containsPhrase(norm, n)) continue
                // «طلعلي رسالة التطبيق لا يتوافق مع هاتفك» is not a correction: a reply that opens a
                // turn («لأ، مش كده»، «تمام»، «سيبك من ده») is a marker; the same word inside a
                // sentence is just a word.
                if (m.cls in TURN_INITIAL && !norm.startsWith(n)) continue
                // A follow-up word only carries the turn when there is almost nothing else in it:
                // «امتى؟» continues the last answer, «الشيفت بتاعي هيخلص امتى؟» is a question of its
                // own that happens to contain the same word. Corrections and demonstratives are
                // exempt: «لأ أنا بدأت 3» is a correction precisely because it carries the new value.
                if (m.cls in MARKER_ONLY_WHEN_BARE && contentBeyond(norm, n) > 1) continue
                if (n.length > bestLen) {
                    best = m
                    bestLen = n.length
                }
            }
        }
        return best?.cls
    }

    /** How many tokens are left once the marker itself, the fillers and the question words are gone. */
    private fun contentBeyond(norm: String, marker: String): Int =
        ArabicText.tokens(norm).count { t ->
            t !in marker && t !in ArabicText.QUESTION &&
                t !in FILLER_WORDS && t !in ArabicText.STOP && t.dropWhile { it == 'و' } !in ArabicText.QUESTION &&
                t.dropWhile { it == 'و' } !in fragmentLexicon && t.dropWhile { it == 'و' } !in markerWords
        }

    private fun containsPhrase(hay: String, needle: String): Boolean {
        val padded = " $hay "
        return padded.contains(" $needle ") || padded.contains(" $needle") && needle.endsWith(" ")
    }

    private fun askFor(action: CtxAction, facts: Map<String, Any?>): String? = when (action) {
        CtxAction.ASK, CtxAction.REASK_SLOT, CtxAction.ASK_AFTER_GRACE -> facts["ask"] as? String
        else -> null
    }

    // ---------------------------------------------------------------- predicates

    private fun facts(text: String, st: CtxState, nowMs: Long): Map<String, Any?> {
        val norm = ArabicText.normalise(text)
        val toks = ArabicText.tokens(norm)
        val shape = shapeOf(norm, toks, st)
        val value = valueIn(norm, toks)
        val mc = markerClass(text)
        val gap = if (st.lastIntentId == null) 0 else st.turn - st.lastIntentTurn
        val within = st.lastMessageAtMs > 0L && (nowMs - st.lastMessageAtMs) <= burstWindowSeconds * 1000L
        val asks = mutableMapOf<String, Any?>()

        asks["always"] = true
        asks["marker_class"] = mc
        asks["shape"] = shape
        asks["has_last_intent"] = st.lastIntentId != null
        asks["has_pending_slot"] = st.pendingSlot != null
        asks["gap_turns"] = gap
        asks["last_question_kind"] = st.lastQuestionKind
        asks["last_reply_kind"] = st.lastReplyKind
        asks["value_fits_pending_slot"] = value != null && st.pendingSlot != null &&
            fits(value, st.pendingSlot!!)
        asks["has_value_in_message"] = value != null
        asks["candidate_count"] = candidateCount(norm, toks, st)
        asks["has_compute"] = st.lastRender.isNotEmpty()
        asks["topic_stack_not_empty"] = st.topicStack.isNotEmpty()
        asks["entities_not_empty"] = st.entities.isNotEmpty()
        asks["prev_was_fragment"] = st.prevWasFragment
        asks["within_burst"] = within
        asks["prev_was_question"] = st.prevWasQuestion
        asks["slot_candidates"] = slotCandidates(st, value)
        asks["topic_slot_matches"] = if (value == null) "0" else slotCandidates(st, value)
        asks["is_fragment"] = shape in FRAGMENT_SHAPES
        asks["demonstrative_standalone"] = demonstrativeStandalone(norm, toks)
        asks["grace_pending"] = false
        asks["short_message"] = toks.size <= 3
        asks["has_question_word"] = toks.any { it in ArabicText.QUESTION } || norm.contains("?")
        asks["ask"] = null
        for ((k, v) in st.given) asks[k] = v
        return asks
    }

    private fun matches(test: JsonObject, facts: Map<String, Any?>): Boolean {
        for ((key, want) in test) {
            val got = facts[key] ?: if (key in facts) null else return false
            if (!oneMatches(got, want)) return false
        }
        return true
    }

    private fun oneMatches(got: Any?, want: JsonElement): Boolean = when (want) {
        is JsonArray -> want.any { oneMatches(got, it) }
        is JsonPrimitive -> {
            val s = want.contentOrNull
            when {
                s != null && (s.startsWith(">") || s.startsWith("<")) ->
                    if (s.startsWith(">")) (got as? Int ?: 0) > (s.drop(1).trim().toIntOrNull() ?: 0)
                    else (got as? Int ?: 0) < (s.drop(1).trim().toIntOrNull() ?: 0)
                s != null && got?.toString() == s -> true
                got is Boolean -> got == want.booleanOrNull
                got is Int -> got == want.intOrNull
                want.booleanOrNull != null -> got as? Boolean == want.booleanOrNull
                want.intOrNull != null -> (got as? Int) == want.intOrNull
                s != null && s.startsWith(">") -> (got as? Int ?: 0) > (s.drop(1).trim().toIntOrNull() ?: 0)
                s != null && s.startsWith("<") -> (got as? Int ?: 0) < (s.drop(1).trim().toIntOrNull() ?: 0)
                else -> got?.toString() == s
            }
        }
        else -> false
    }

    // ---------------------------------------------------------------- shape of a message

    private fun shapeOf(norm: String, toks: List<String>, st: CtxState): String? {
        if (toks.isEmpty()) return null
        if (toks.size == 1 && ArabicText.isNumberToken(toks[0])) return "bare_number"
        if (toks.size == 1 && toks[0] in DAY_WORDS) return "bare_day"
        if (toks.size == 1 && toks[0] == "تاني") return "bare_repeat"
        if (isDuration(toks)) return "bare_duration"
        if (isDistance(toks)) return "bare_distance"
        if (isMoney(toks)) return "bare_money"
        if (isPronoun(norm, toks)) return "pronoun"
        if (toks.size <= 2 && toks.any { it in COST_ITEMS }) return "bare_cost_item"
        if (toks.size <= 2 && toks.first().startsWith("و") && toks.first().drop(1) in COST_ITEMS) return "bare_cost_item"
        // «والردود؟»: a waw on a bare noun opens a new object, unless what follows the waw is
        // itself a follow-up marker («وكمان» continues the last answer, it does not change topic).
        if (toks.firstOrNull()?.startsWith("و") == true && toks.size <= 3) {
            val rest = toks.first().drop(1)
            if (rest.length >= 3 && rest !in markerWords && !hasQuestionWord(toks, norm)) {
                return "bare_object_with_waw"
            }
        }
        if (toks.size == 1 && toks[0] in fragmentLexicon) return "fragment_noun"
        if (hasQuestionWord(toks, norm)) return "question"
        if (valueIn(norm, toks) != null) return "value"
        if (toks.size <= 2 && toks.last() in fragmentLexicon) return "fragment_value"
        return null
    }

    private fun hasQuestionWord(toks: List<String>, norm: String): Boolean =
        toks.any { it in ArabicText.QUESTION } || norm.contains("?")

    private fun isDuration(toks: List<String>): Boolean {
        if (toks.any { it in DURATION_UNITS }) return toks.any { ArabicText.isNumberToken(it) || it in NUM_WORDS }
        return false
    }

    private fun isDistance(toks: List<String>): Boolean =
        toks.any { it == "كم" || it == "كيلو" || it == "كيلومتر" } && toks.any { ArabicText.isNumberToken(it) }

    private fun isMoney(toks: List<String>): Boolean =
        toks.any { it == "جنيه" || it == "جنية" || it == "ج" } && toks.any { ArabicText.isNumberToken(it) }

    private fun isPronoun(norm: String, toks: List<String>): Boolean {
        val hit = toks.any { it in pronouns.keys }
        if (!hit) return false
        val content = toks.filter { it !in pronouns && it !in ArabicText.QUESTION && it !in FILLER_WORDS }
        return content.isEmpty()
    }

    private fun demonstrativeStandalone(norm: String, toks: List<String>): Boolean {
        val idx = toks.indexOfFirst { it in DEMONSTRATIVES }
        if (idx < 0) return false
        // «ده كام» is standalone; «الشيفت ده» is a noun phrase and the demonstrative is not the subject.
        return idx == 0 || toks.subList(0, idx).all { it in ArabicText.QUESTION || it in FILLER_WORDS }
    }

    // ---------------------------------------------------------------- values and slots

    /** The kind of value the message carries, or null. */
    private fun valueIn(norm: String, toks: List<String>): String? {
        if (toks.any { ArabicText.isNumberToken(it) } || toks.any { it in NUM_WORDS }) {
            if (toks.any { it in CLOCK_WORDS }) return "time"
            if (toks.any { it in DURATION_UNITS }) return "hours"
            if (toks.any { it == "جنيه" || it == "جنية" }) return "money"
            return "number"
        }
        if (toks.any { it in CLOCK_WORDS }) return "time"
        if (toks.any { it in DAY_WORDS }) return "day"
        return null
    }

    /**
     * A bare number is a number of whatever the slot is counting, so it fits any numeric slot;
     * a duration, a money amount, a clock time and a day only fit their own kind. That is what
     * lets «8» answer «الشيفت كام ساعة؟» and still makes «بدأت الساعة 8 الصبح» a wrong value for
     * a slot that asked for a number of hours.
     */
    private fun fits(value: String, slot: String): Boolean {
        val s = slot.lowercase()
        val kind = when {
            s.contains("hour") || s.contains("duration") || s.contains("shift") -> "hours"
            s.contains("money") || s.contains("price") || s.contains("cost") || s.contains("bonus") ||
                s.contains("pay") -> "money"
            s.contains("start") || s.contains("clock") || s.contains("end") || s.contains("time") -> "time"
            s.contains("day") || s.contains("date") -> "day"
            else -> "number"
        }
        return when (kind) {
            "hours" -> value == "hours" || value == "number"
            "money" -> value == "money" || value == "number"
            "time" -> value == "time" || value == "hours" || value == "number"
            "day" -> value == "day"
            else -> value == "number"
        }
    }

    private fun slotCandidates(st: CtxState, value: String?): String {
        if (value == null) return "0"
        if (st.pendingSlot != null && fits(value, st.pendingSlot!!)) return "1"
        val known = st.lastRender.keys.filter { fits(value, it) }
        return when {
            known.isEmpty() -> "0"
            known.size == 1 -> "1"
            else -> "many"
        }
    }

    /**
     * How many things «هو/هي/ده» could point at.
     *
     * Gender is a tiebreaker, not proof: Egyptian colloquial does not reliably agree the pronoun
     * with its noun, so a filter that leaves one candidate decides, and a filter that leaves more
     * than one means the reference really is ambiguous and we ask. When the filter leaves nothing,
     * the last intent is the fallback, because a pronoun after an answer almost always means
     * "that thing we were just talking about".
     */
    private fun candidateCount(norm: String, toks: List<String>, st: CtxState): String {
        val gender = toks.firstNotNullOfOrNull { pronouns[it] }
        val byGender = if (gender == null || gender == "any") st.entities else st.entities.filter { it.gender == gender }
        val n = when {
            gender == null || gender == "any" -> st.entities.size + (if (st.lastAnswerSubject != null) 1 else 0)
            else -> byGender.size
        }
        return when {
            n == 1 -> "1"
            n == 0 && st.lastIntentId != null -> "1"
            n == 0 -> "0"
            else -> "many"
        }
    }

    companion object {
        private val FRAGMENT_SHAPES = setOf(
            "fragment_noun", "fragment_value", "bare_number", "bare_duration",
            "bare_money", "bare_day", "bare_distance", "bare_cost_item", "value",
        )
        private val MARKER_ONLY_WHEN_BARE = setOf(
            "additive", "time", "reason", "detail", "same_again", "return",
            "topic_change", "clarify", "filler", "ack", "confirm", "softener", "question_tag",
        )
        private val TURN_INITIAL = setOf("correct", "confirm", "clarify", "topic_change", "return", "ack", "softener")
        private val DEMONSTRATIVES = setOf("ده", "دي", "دة", "دا", "ديه", "دول")
        private val COST_ITEMS = setOf("بنزين", "البنزين", "غدا", "الغدا", "صيانة", "الصيانة", "مواصلات", "ديزل", "عداد")
        private val DURATION_UNITS = setOf("ساعة", "ساعات", "ساعتين", "يوم", "أيام", "ايام", "اسبوع", "أسبوع", "شهر", "نص")
        private val DAY_WORDS = setOf(
            "النهاردة", "النهارده", "بكرة", "بكره", "امبارح", "أمس", "الجمعة", "السبت", "الاحد", "الأحد",
            "الاتنين", "الثلاثاء", "الاربع", "الأربع", "الخميس",
        )
        private val CLOCK_WORDS = setOf("الصبح", "العصر", "الظهر", "بالليل", "المغرب", "الفجر", "الصباح", "بليل")
        private val NUM_WORDS = setOf(
            "واحد", "اتنين", "تلات", "تلاتة", "اربعة", "أربعة", "خمسة", "ستة", "سبعة", "تمانية", "تسعة", "عشرة",
            "نص", "ساعتين", "يومين",
        )
        private val FILLER_WORDS = setOf("طيب", "طب", "ماشي", "خلاص", "يا", "بس", "و")

        fun loadFromDir(dir: File): ContextRules = parse(
            markersJson = File(dir, "markers.json").readText(),
            rulesJson = File(dir, "rules.json").readText(),
            referencesJson = File(dir, "references.json").readText(),
            ellipsisJson = File(dir, "ellipsis.json").readText(),
        )

        fun parse(
            markersJson: String,
            rulesJson: String,
            referencesJson: String,
            ellipsisJson: String,
        ): ContextRules {
            val json = Json { ignoreUnknownKeys = true; isLenient = true }

            val markers = json.parseToJsonElement(markersJson).jsonObject["markers"]!!.jsonArray.map { el ->
                val o = el.jsonObject
                Marker(
                    id = o["id"]?.jsonPrimitive?.contentOrNull ?: "",
                    cls = o["class"]?.jsonPrimitive?.contentOrNull ?: "",
                    surfaces = o["surface"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
                )
            }

            val rules = json.parseToJsonElement(rulesJson).jsonObject["rules"]!!.jsonArray.mapNotNull { el ->
                val o = el.jsonObject
                val action = o["then"]?.jsonObject?.get("action")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val act = CtxAction.of(action) ?: return@mapNotNull null
                Rule(
                    id = o["id"]?.jsonPrimitive?.contentOrNull ?: "",
                    test = o["when"]?.jsonObject ?: JsonObject(emptyMap()),
                    action = act,
                )
            }

            val pronouns = LinkedHashMap<String, String?>()
            for (el in json.parseToJsonElement(referencesJson).jsonObject["pronouns"]!!.jsonArray) {
                val o = el.jsonObject
                val gender = o["gender"]?.jsonPrimitive?.contentOrNull
                for (surface in o["surface"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()) {
                    pronouns[ArabicText.normalise(surface)] = gender
                }
            }

            val ell = json.parseToJsonElement(ellipsisJson).jsonObject
            val lexicon = ell["fragment_lexicon"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet() ?: emptySet()
            val window = ell["burst"]?.jsonObject?.get("window_seconds")?.jsonPrimitive?.intOrNull?.toLong() ?: 90L

            return ContextRules(markers, rules, pronouns, lexicon, window)
        }
    }
}
