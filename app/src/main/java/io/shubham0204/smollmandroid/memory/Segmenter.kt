package io.shubham0204.smollmandroid.memory

/**
 * Sentence units, with their exact offsets in the original message.
 *
 * Splits on punctuation, on a connector that starts a new thought, and on a hard length cap for
 * messages that never use punctuation at all. It never splits a decimal (١٢٫٥), a time (٨:٣٠), a
 * fraction (١٢/٣) or a date (2026-12-30), because a number cut in half is a wrong number.
 */
object Segmenter {

    data class Span(val start: Int, val end: Int, val text: String)

    private const val DEFAULT_MAX_WORDS = 30
    private const val CONNECTOR_MIN_WORDS = 4
    private const val COMMA_MIN_WORDS = 5

    private val STRONG = charArrayOf('.', '!', '?', '\u061f', '\u061b', ';', '\u2026', '\n')
    private val DECIMAL_SEP = charArrayOf('.', '\u066b', ',')
    private val RATIO_SEP = charArrayOf(':', '/', '\u066a', '-')

    /** Words that open a new thought. Checked at a word start, only once a sentence is long enough. */
    private val CONNECTORS =
        setOf(
            "وبعدين", "بعدين", "وكمان", "كمان", "بس", "لكن", "لاكين", "طيب", "يعني", "المهم",
            "بالمناسبه", "خلاص", "تمام", "برضو", "بردو", "غير", "واما", "اما", "وبعد", "وبعدها",
            "بعدها", "تاني", "تاني حاجه", "خلاص كده",
        )

    fun split(text: String, maxWords: Int = DEFAULT_MAX_WORDS): List<Span> {
        if (text.isBlank()) return emptyList()
        val spans = ArrayList<Span>()
        var segStart = -1
        var words = 0
        var i = 0
        val n = text.length

        fun flush(cut: Int) {
            if (segStart >= 0) {
                val raw = text.substring(segStart, cut)
                val lead = raw.indexOfFirst { !it.isWhitespace() }
                val trail = raw.indexOfLast { !it.isWhitespace() }
                if (lead >= 0 && trail >= lead) {
                    val s = segStart + lead
                    val e = segStart + trail + 1
                    val body = text.substring(s, e)
                    if (body.any { Text.isArabicLetter(it) || Text.isDigit(it) }) {
                        spans.add(Span(s, e, body))
                    }
                }
            }
            segStart = -1
            words = 0
        }

        while (i < n) {
            val c = text[i]
            val isWordStart = Text.isWordChar(c) && (i == 0 || !Text.isWordChar(text[i - 1]))
            if (isWordStart) {
                if (segStart < 0) segStart = i
                val we = wordEnd(text, i)
                val word = Text.normalise(text.substring(i, we))
                if (segStart == i) {
                    // first word of the segment
                } else if (words >= CONNECTOR_MIN_WORDS && isConnector(text, i, we, word)) {
                    val cut = trimBack(text, i)
                    if (cut > segStart) {
                        flush(cut)
                        segStart = i
                        words = 1
                        i = we
                        continue
                    }
                }
                words++
                if (words >= maxWords) {
                    // No punctuation in sight: cut here so one message cannot become one giant unit.
                    flush(we)
                    i = we
                    continue
                }
                i = we
                continue
            }

            if (segStart >= 0) {
                if (c == '\u060c') { // Arabic comma: a clause break, but not inside a short list
                    if (words >= COMMA_MIN_WORDS) {
                        flush(i)
                        i++
                        continue
                    }
                } else if (c in STRONG) {
                    if (c == '.' && betweenDigits(text, i)) {
                        // 12.5 is a number, not a full stop
                    } else {
                        flush(i + 1)
                        i++
                        continue
                    }
                } else if (c == ':' && !betweenRatio(text, i)) {
                    if (words >= COMMA_MIN_WORDS) {
                        flush(i)
                        i++
                        continue
                    }
                } else if (c == '\u066b' || c == ',') {
                    if (!betweenDigits(text, i) && words >= COMMA_MIN_WORDS) {
                        flush(i)
                        i++
                        continue
                    }
                }
            }
            i++
        }
        if (segStart >= 0) flush(n)
        return mergeDangling(spans, text)
    }

    private fun wordEnd(text: String, from: Int): Int {
        var i = from
        while (i < text.length && Text.isWordChar(text[i])) i++
        return i
    }

    private fun isConnector(text: String, start: Int, end: Int, word: String): Boolean {
        if (word in CONNECTORS) return true
        if (word == "علي" || word == "على") {
            var i = end
            while (i < text.length && text[i].isWhitespace()) i++
            val next = wordEnd(text, i)
            val w2 = if (next > i) Text.normalise(text.substring(i, next)) else ""
            return w2 == "فكره" || w2 == "فكرة"
        }
        return false
    }

    private fun trimBack(text: String, at: Int): Int {
        var i = at
        while (i > 0 && text[i - 1].isWhitespace()) i--
        return i
    }

    private fun betweenDigits(text: String, i: Int): Boolean {
        val p = prevNonSpace(text, i)
        val nx = nextNonSpace(text, i)
        return p != null && nx != null && Text.isDigit(p) && Text.isDigit(nx)
    }

    private fun betweenRatio(text: String, i: Int): Boolean = betweenDigits(text, i)

    private fun prevNonSpace(text: String, i: Int): Char? {
        var j = i - 1
        while (j >= 0 && (text[j] == ' ' || text[j] == '\t')) j--
        return if (j >= 0) text[j] else null
    }

    private fun nextNonSpace(text: String, i: Int): Char? {
        var j = i + 1
        while (j < text.length && (text[j] == ' ' || text[j] == '\t')) j++
        return if (j < text.length) text[j] else null
    }

    /** A segment that is one or two words is usually the tail of the previous one. */
    private fun mergeDangling(spans: List<Span>, text: String): List<Span> {
        if (spans.size < 2) return spans
        val out = ArrayList<Span>(spans.size)
        for (s in spans) {
            val w = Text.words(s.text).size
            if (out.isNotEmpty() && w <= 2) {
                val prev = out.removeAt(out.size - 1)
                val merged = Span(prev.start, s.end, text.substring(prev.start, s.end))
                out.add(merged)
            } else {
                out.add(s)
            }
        }
        return out
    }
}
