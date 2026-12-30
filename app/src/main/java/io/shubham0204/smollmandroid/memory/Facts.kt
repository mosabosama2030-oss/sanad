package io.shubham0204.smollmandroid.memory

import java.time.LocalDate

/**
 * Turning a sentence into a typed fact, and only when it cannot be read two ways.
 *
 * The rule the user set: a number with no clear subject stays a note, and he is asked whether to
 * use it. A wrong fact is worse than a missing one, because it puts a number in his mouth.
 */
sealed class Extraction {
    data class Typed(
        val key: String,
        val subject: String,
        val value: Double,
        val valueText: String,
        val unit: String,
        val topic: String,
        val confidence: Double,
    ) : Extraction()

    /** A number we will not type: we keep the note and ask what it belongs to. */
    data class Ask(
        val value: Double,
        val unit: String,
        val guess: String,
        val why: String,
        /** For an ambiguous subject: the subjects it could be, named so the question can offer them. */
        val options: List<String> = emptyList(),
    ) : Extraction() {
        companion object {
            const val WHY_GENERIC = "موضوع عام مش كفاية"
            const val WHY_NO_SUBJECT = "رقم من غير موضوع"
            const val WHY_NO_UNIT = "رقم من غير وحدة"
            const val WHY_LONG = "موضوع طويل ومش معروف"
            const val WHY_AMBIGUOUS = "أكتر من موضوع"
        }
    }
}

class FactExtractor(known: List<Pair<String, String>>, private val units: Map<String, String>) {

    /** Words too general to carry a quantity on their own. */
    private val GENERIC_SUBJECT_WORDS =
        setOf(
            "رحله", "رحلة", "مشوار", "حاجه", "حاجة", "وقت", "يوم", "شهر", "مره", "مرة", "حساب", "موضوع", "شي", "رقم",
            // words that name a category of money rather than a thing: «إيجار» in «إيجار الشقة الجديدة»
            // is not the car rent, and binding it would overwrite what he actually pays
            "ايجار", "سعر", "مصاريف", "تكلفه", "عموله", "بونص", "قيمه", "مبلغ", "عدد", "اجمالي", "صافي",
        )

    /** One known subject: the fact key it points at, and the content words that name it. */
    private class KnownSubject(val key: String, val words: List<String>) {
        val wordSet: Set<String> = words.toSet()
    }

    /**
     * The subjects already on file, from the store and from the seed.
     *
     * A candidate is matched on the words in front of the number, and when two subjects both fit,
     * the word that tells them apart decides. A shared word decides nothing: «إيجار العربية» fits
     * both the shift rent and the day rent, so with neither الشيفت nor اليوم in the sentence the
     * honest answer is to ask, not to pick the shorter subject.
     */
    /**
     * An archived value («... القيمة القديمة», key ending in .old) is history, not a subject he can
     * state a new value for. Leaving it in the candidate list made every sentence about the live
     * subject ambiguous with its own past, which is how «البنزين بقى ٣٢٠» stopped being a correction.
     */
    private val usable: List<Pair<String, String>> = known.filterNot { it.second.endsWith(".old") }

    private val knownSubjects: List<KnownSubject> =
        usable
            .map { KnownSubject(it.second, Text.contentWords(Text.normalise(it.first))) }
            .filter { it.words.isNotEmpty() }
            .distinctBy { it.key + "|" + it.words.joinToString(" ") }

    /** The whole subject phrase as it is written on file, for the exact-match path. */
    private val knownByPhrase: Map<String, String> =
        usable.map { Text.normalise(it.first) to it.second }.distinctBy { it.first }.toMap()

    /** How a matched subject is shown: the phrase the seed or the store already uses. */
    private val phraseOfKey: Map<String, String> =
        usable.map { it.second to Text.normalise(it.first) }.distinctBy { it.first }.toMap()

    fun extract(segment: Segment): List<Extraction> {
        if (segment.isQuestion) return emptyList()
        val raw = segment.text
        val toks = Text.tokens(raw)
        val out = ArrayList<Extraction>()
        var lastNumberEnd = -1

        for (i in toks.indices) {
            val t = toks[i]
            val value = Text.parseNumber(t.norm) ?: Text.numberWord(t.norm) ?: continue
            if (t.norm.length > 1 && t.norm.all { Text.isDigit(it) } && t.norm.length > 9) continue
            if (value < 0 || value > 10_000_000) continue

            // ٨:٣٠ or ١٢/٣ is a time or a date, never a quantity
            if (t.start > 0 && (raw[t.start - 1] == ':' || raw[t.start - 1] == '/' || raw[t.start - 1] == '\u066b')) continue
            if (t.end < raw.length && (raw[t.end] == ':' || raw[t.end] == '/')) continue

            // unit right after, then right before
            var unit = ""
            val after = toks.getOrNull(i + 1)?.let { Text.unitOf(it.norm) }
            val before = toks.getOrNull(i - 1)?.let { Text.unitOf(it.norm) }
            if (after != null) unit = after else if (before != null) unit = before

            // subject: the words in front of the number, since the previous number
            val from = toks.indexOfFirst { it.start > lastNumberEnd }.coerceAtLeast(0)
            val subjWords = ArrayList<String>()
            for (j in from until i) {
                val w = toks[j].norm
                if (Text.isNumberToken(w)) continue
                if (Text.unitOf(w) != null) continue
                if (w in Text.STOP || w in Text.VERB_GLUE || w in Text.LEAD_FILLERS) continue
                subjWords.add(w)
            }
            // The subject is the nearest words, not every word since the last number: «أنا في المعادي
            // النهاردة والبنزين» must still find البنزين. The clause is what the match is judged on,
            // because the word that tells two subjects apart often comes after the number:
            // «إيجار العربية ٣٠٠ جنيه في اليوم» is the day rent, not the shift rent.
            val clauseStart = if (from < toks.size) toks[from].start else 0
            val clauseEnd =
                toks.firstOrNull { it.start > t.end && (Text.parseNumber(it.norm) != null || Text.numberWord(it.norm) != null) }
                    ?.start ?: raw.length
            val clauseWords = Text.contentWords(Text.normalise(raw.substring(clauseStart, clauseEnd))).toSet()
            val subjectRaw = subjWords.takeLast(4).joinToString(" ")
            val match = matchKnown(subjectRaw, clauseWords)
            lastNumberEnd = t.end
            if (match is Match.Ambiguous) {
                // Two subjects fit and the sentence does not say which: asking is the only honest
                // answer. Falling through to "a short run becomes a new subject" here would put a
                // second current value next to the real one, which is the defect this replaces.
                out.add(Extraction.Ask(value, unit, "", Extraction.Ask.WHY_AMBIGUOUS, match.options))
                continue
            }
            val knownKey = (match as? Match.One)?.key

            // A bare number on a generic word («الرحلة ٣٥») is not a fact about a subject we know:
            // it is a number we cannot place, so it stays a note and he is asked.
            if (knownKey != null && unit.isEmpty() && subjectRaw.isNotEmpty()) {
                val words = Text.contentWords(Text.normalise(subjectRaw)).toSet()
                if (words.isNotEmpty() && words.all { it in GENERIC_SUBJECT_WORDS }) {
                    out.add(Extraction.Ask(value, "", displaySubject(subjectRaw), Extraction.Ask.WHY_GENERIC))
                    continue
                }
            }

            val valueText = fmt(value)
            if (knownKey != null) {
                val canonical = phraseOfKey[knownKey] ?: subjectRaw
                val u = unit.ifEmpty { units[knownKey] ?: "" }
                out.add(Extraction.Typed(knownKey, displaySubject(canonical), value, valueText, u, segment.topic, 0.95))
                continue
            }
            if (subjectRaw.isEmpty()) {
                out.add(Extraction.Ask(value, unit, "", Extraction.Ask.WHY_NO_SUBJECT))
                continue
            }
            // A category word is never a subject of its own: «الإيجار ٣٢٠ جنيه» must not create a fact
            // called إيجار. Such a fact sits next to the real rent, answers the next question about
            // rent at full confidence, and quietly gives him a second current value for the same money.
            val candidateWords = Text.contentWords(Text.normalise(subjectRaw)).toSet()
            if (candidateWords.isNotEmpty() && candidateWords.all { it in GENERIC_SUBJECT_WORDS }) {
                out.add(Extraction.Ask(value, unit, displaySubject(subjectRaw), Extraction.Ask.WHY_GENERIC))
                continue
            }
            if (unit.isEmpty()) {
                out.add(Extraction.Ask(value, "", displaySubject(subjectRaw), Extraction.Ask.WHY_NO_UNIT))
                continue
            }
            // Nothing matched. A short run can become a new subject; a clause cannot — truncating
            // it would invent a subject with the identifying word dropped, so it is asked instead.
            if (subjWords.size > 2) {
                // The guess is the word nearest the number, because that is the word «أيوه» will bind
                // and the word the question has to name. A whole clause in a question is unanswerable.
                out.add(Extraction.Ask(value, unit, subjWords.last(), Extraction.Ask.WHY_LONG))
                continue
            }
            val fresh = subjWords.joinToString(" ")
            val key = segment.topic + "." + Text.slug(fresh)
            out.add(Extraction.Typed(key, displaySubject(fresh), value, valueText, unit, segment.topic, 0.8))
        }
        return out
    }

    /**
     * Match what he said against the subjects already known.
     *
     * Every contiguous window of one to four words is tried, so a known subject at the front of a
     * phrase is found as readily as one at the end. Two matched words are enough. A single word is
     * only enough when it is the HEAD of the known subject, its first content word, and not a
     * generic word: «المشوار» must not bind to «سعر المشوار في Uber», because binding to the wrong
     * known subject silently supersedes a real value, which is worse than asking.
     *
     * When two subjects fit equally well, the word that tells them apart decides between them, and a
     * shared word decides nothing. «إيجار العربية» alone fits both rents, so it returns null and he
     * is asked which one he means; «إيجار العربية في الشيفت» carries the distinguishing word and binds.
     */
    private sealed class Match {
        class One(val key: String) : Match()

        object None : Match()

        class Ambiguous(val options: List<String>) : Match()
    }

    private fun matchKnown(run: String, clauseWords: Set<String>): Match {
        if (run.isEmpty()) return Match.None
        knownByPhrase[Text.normalise(run)]?.let { return Match.One(it) }

        val words = run.split(' ').filter { it.isNotEmpty() }
        val windows = ArrayList<String>()
        for (size in minOf(4, words.size) downTo 1) {
            for (startIdx in 0..(words.size - size)) {
                windows.add(words.subList(startIdx, startIdx + size).joinToString(" "))
            }
        }

        // key -> the best evidence for it: how many words matched, and how much of its name the sentence says
        class Cand(val key: String, val overlap: Int, val coverage: Int)
        val byKey = LinkedHashMap<String, Cand>()
        for (window in windows) {
            val a = Text.contentWords(Text.normalise(window)).toSet()
            if (a.isEmpty()) continue
            for (k in knownSubjects) {
                val overlap = a.count { it in k.wordSet }
                if (overlap == 0) continue
                val allowed =
                    overlap >= 2 ||
                        (overlap == 1 && a.size == 1 && a.single() == k.words.first() && a.single() !in GENERIC_SUBJECT_WORDS)
                if (!allowed) continue
                val coverage = k.wordSet.count { it in clauseWords }
                val c = Cand(k.key, overlap, coverage)
                val prev = byKey[k.key]
                if (prev == null || c.overlap > prev.overlap || (c.overlap == prev.overlap && c.coverage > prev.coverage)) {
                    byKey[k.key] = c
                }
            }
        }
        if (byKey.isEmpty()) return Match.None

        val all = byKey.values.toList()
        val bestOverlap = all.maxOf { it.overlap }
        val top = all.filter { it.overlap == bestOverlap }
        if (top.size == 1) return Match.One(top[0].key)

        // A word the candidates share decides nothing. The sentence decides only if it says a word
        // that belongs to one of them and to none of the others.
        val wordsOf = knownSubjects.groupBy({ it.key }, { it.wordSet }).mapValues { (_, sets) -> sets.flatten().toSet() }
        val explained =
            top.filter { c ->
                val mine = wordsOf[c.key] ?: emptySet()
                val theirs = top.filter { it.key != c.key }.flatMap { wordsOf[it.key] ?: emptySet() }.toSet()
                (mine - theirs).any { it in clauseWords }
            }
        if (explained.size == 1) return Match.One(explained[0].key)
        return Match.Ambiguous(top.map { phraseOfKey[it.key] ?: it.key })
    }

    /**
     * The same sentence, read the way a person reads it, used only after he answers «أيوه» to a
     * question that named the subject. It takes the word nearest the number and nothing else, and it
     * still refuses a category word: «أيوه» confirms what was named, not what it might have meant.
     */
    fun lenient(segment: Segment): Extraction.Typed? {
        if (segment.isQuestion) return null
        val toks = Text.tokens(segment.text)
        for (i in toks.indices) {
            val value = Text.parseNumber(toks[i].norm) ?: Text.numberWord(toks[i].norm) ?: continue
            if (value < 0 || value > 10_000_000) continue
            val unit =
                toks.getOrNull(i + 1)?.let { Text.unitOf(it.norm) }
                    ?: toks.getOrNull(i - 1)?.let { Text.unitOf(it.norm) }
                    ?: ""
            var subject = ""
            for (j in i - 1 downTo 0) {
                val w = toks[j].norm
                if (Text.isNumberToken(w) || Text.unitOf(w) != null) continue
                if (w in Text.STOP || w in Text.VERB_GLUE || w in Text.LEAD_FILLERS) continue
                subject = w
                break
            }
            if (subject.isEmpty()) continue
            val words = Text.contentWords(Text.normalise(subject)).toSet()
            if (words.isNotEmpty() && words.all { it in GENERIC_SUBJECT_WORDS }) return null
            return Extraction.Typed(
                segment.topic + "." + Text.slug(subject),
                displaySubject(subject),
                value,
                fmt(value),
                unit,
                segment.topic,
                0.6,
            )
        }
        return null
    }

    private fun displaySubject(norm: String): String = norm

    private fun fmt(v: Double): String =
        if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
}

/**
 * The four calls the brains agent codes against: fact, history, assumption, and is_stale, which is
 * decided here so no caller has to remember the rule.
 */
class FactService(private val store: MemoryStore, private val today: java.time.LocalDate) {

    data class View(
        val key: String,
        val subject: String,
        val value: String,
        val unit: String,
        val valueType: String,
        val numeric: Boolean,
        val kind: String,
        val dateVerified: String,
        val reviewDays: Int,
        val isStale: Boolean,
        val ageDays: Long,
    )

    data class HistoryRow(val value: String, val unit: String, val dateFrom: String, val dateTo: String?, val note: String)

    /** Live facts only: a superseded version is unreachable from here by construction. */
    fun fact(subject: String): View? {
        val f = find(subject) ?: return null
        val v = store.liveVersion(f.key) ?: return null
        val verified = Days.parse(f.dateVerified) ?: today
        val age = java.time.temporal.ChronoUnit.DAYS.between(verified, today)
        return View(
            key = f.key,
            subject = f.subject,
            value = if (v.unit.isEmpty()) v.valueText else "${v.valueText} ${v.unit}",
            unit = v.unit,
            valueType = v.valueType,
            numeric = v.valueNum != null,
            kind = f.kind,
            dateVerified = f.dateVerified,
            reviewDays = f.reviewDays,
            isStale = age > f.reviewDays,
            ageDays = age,
        )
    }

    /** Every version, oldest first, each with the date it was said and the date it was replaced. */
    fun history(subject: String): List<HistoryRow> {
        val f = find(subject) ?: return emptyList()
        val rows = store.versions(f.key)
        if (rows.isEmpty()) {
            val v = store.liveVersion(f.key) ?: return emptyList()
            return listOf(HistoryRow(v.valueText, v.unit, v.dateFrom, null, v.note))
        }
        return rows.sortedBy { it.dateFrom }.map { HistoryRow(it.valueText, it.unit, it.dateFrom, it.dateTo, it.note) }
    }

    /** The question to ask instead of asserting, when the only record is an assumption. */
    fun assumption(subject: String): String? {
        val f = find(subject) ?: return null
        if (f.kind != Fact.KIND_ASSUMPTION) return null
        val v = store.liveVersion(f.key) ?: return null
        return "ده لسه مش متأكد منه: ${f.subject} = ${v.valueText} ${v.unit}. أأكده ولا أعدّله؟"
    }

    fun find(subject: String): Fact? {
        store.fact(subject)?.let { return it }
        val q = Text.normalise(subject)
        val live = store.factsLive()
        live.firstOrNull { Text.normalise(it.subject) == q }?.let { return it }
        val a = Text.contentWords(q).toSet()
        if (a.isEmpty()) return null
        var best: Pair<Fact, Double>? = null
        for (f in live) {
            val b = Text.contentWords(Text.normalise(f.subject)).toSet()
            if (b.isEmpty()) continue
            val overlap = a.intersect(b).size
            if (overlap == 0) continue
            val score = overlap.toDouble() / minOf(a.size, b.size).toDouble()
            if (score >= 0.99 && (best == null || score > best!!.second)) best = f to score
        }
        return best?.first
    }
}
