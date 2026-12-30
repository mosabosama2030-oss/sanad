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
    data class Ask(val value: Double, val unit: String, val guess: String, val why: String) : Extraction()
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

    /** normalised subject -> fact key, from the facts already in the store and from the seed. */
    private val knownSubjects: List<Pair<String, String>> =
        known.map { Text.normalise(it.first) to it.second }.distinctBy { it.first + "|" + it.second }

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
            // النهاردة والبنزين» must still find البنزين. Longest suffix that matches a known subject wins.
            var subjectRaw = subjWords.takeLast(4).joinToString(" ")
            var knownKey: String? = null
            for (k in minOf(4, subjWords.size) downTo 1) {
                val candidate = subjWords.takeLast(k).joinToString(" ")
                val hit = matchKnown(candidate)
                if (hit != null) {
                    knownKey = hit
                    subjectRaw = candidate
                    break
                }
            }
            lastNumberEnd = t.end

            // A bare number on a generic word («الرحلة ٣٥») is not a fact about a subject we know:
            // it is a number we cannot place, so it stays a note and he is asked.
            if (knownKey != null && unit.isEmpty() && subjectRaw.isNotEmpty()) {
                val words = Text.contentWords(Text.normalise(subjectRaw)).toSet()
                if (words.isNotEmpty() && words.all { it in GENERIC_SUBJECT_WORDS }) {
                    out.add(Extraction.Ask(value, "", displaySubject(subjectRaw), "موضوع عام مش كفاية"))
                    continue
                }
            }

            val valueText = fmt(value)
            if (knownKey != null) {
                val canonical = knownSubjects.first { it.second == knownKey }.first
                val u = unit.ifEmpty { units[knownKey] ?: "" }
                out.add(Extraction.Typed(knownKey, displaySubject(canonical), value, valueText, u, segment.topic, 0.95))
                continue
            }
            if (subjectRaw.isEmpty()) {
                out.add(Extraction.Ask(value, unit, "", "رقم من غير موضوع"))
                continue
            }
            if (unit.isEmpty()) {
                out.add(Extraction.Ask(value, "", displaySubject(subjectRaw), "رقم من غير وحدة"))
                continue
            }
            // Nothing matched. A short run can become a new subject; a clause cannot — truncating
            // it would invent a subject with the identifying word dropped, so it is asked instead.
            if (subjWords.size > 2) {
                out.add(Extraction.Ask(value, unit, subjWords.joinToString(" "), "موضوع طويل ومش معروف"))
                continue
            }
            subjectRaw = subjWords.joinToString(" ")
            val key = segment.topic + "." + Text.slug(subjectRaw)
            out.add(Extraction.Typed(key, displaySubject(subjectRaw), value, valueText, unit, segment.topic, 0.8))
        }
        return out
    }

    /**
     * Match what he said against the subjects already known.
     *
     * Every contiguous window of one to four words is tried, so a known subject at the front of a
     * phrase is found as readily as one at the end. Two matched words are enough. A single word is
     * only enough when it is the HEAD of the known subject — its first content word — and not a
     * generic word: «المشوار» must not bind to «سعر المشوار في Uber», because binding to the wrong
     * known subject silently supersedes a real value, which is worse than asking.
     */
    private fun matchKnown(run: String): String? {
        if (run.isEmpty()) return null
        val windows = ArrayList<String>()
        val words = run.split(' ').filter { it.isNotEmpty() }
        for (size in minOf(4, words.size) downTo 1) {
            for (startIdx in 0..(words.size - size)) {
                windows.add(words.subList(startIdx, startIdx + size).joinToString(" "))
            }
        }
        val n = Text.normalise(run)
        knownSubjects.firstOrNull { it.first == n }?.let { return it.second }
        val runWords = Text.contentWords(n).size

        var best: Triple<String, Int, Int>? = null // key, overlap, subject size
        for (window in windows) {
            val a = Text.contentWords(Text.normalise(window)).toSet()
            if (a.isEmpty()) continue
            for ((subj, key) in knownSubjects) {
                val bWords = Text.contentWords(Text.normalise(subj))
                val b = bWords.toSet()
                if (b.isEmpty()) continue
                val overlap = a.intersect(b).size
                if (overlap == 0) continue
                // One shared word only counts when the run IS that word («البنزين»). A phrase that
                // merely starts with the head («إيجار الشقة الجديدة») is a different subject, and
                // binding it would overwrite the rent he actually pays.
                val allowed = overlap >= 2 ||
                    (overlap == 1 && a.size == 1 && a.all { it == bWords.firstOrNull() && it !in GENERIC_SUBJECT_WORDS })
                if (!allowed) continue
                val better = best == null || overlap > best!!.second || (overlap == best!!.second && b.size < best!!.third)
                if (better) best = Triple(key, overlap, b.size)
            }
        }
        return best?.first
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
