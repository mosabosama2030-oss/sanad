package io.shubham0204.smollmandroid.engine

import java.text.Normalizer

/**
 * Arabic text handling shared by the corpus index and the matcher.
 *
 * The rules are the same ones the search in the daughter app uses: hamza forms, ى/ي, ة/ه,
 * tashkeel and tatweel removed, Arabic-Indic digits folded to ASCII. «ازاي» «إزاي» «إزاى»
 * all collapse to one key, which is the whole point.
 */
object ArabicText {

    private val TASHKEEL = Regex("[\\u0610-\\u061a\\u064b-\\u065f\\u0670\\u06d6-\\u06ed]")
    // ؟ ، ؛ ۔ ٪ and friends live inside the Arabic block, so they need naming explicitly
    private val ARABIC_PUNCT = Regex("[\\u060c\\u061b\\u061f\\u066a-\\u066d\\u06d4\\u00ab\\u00bb]")
    private val PUNCT = Regex("[^\\w\\s\\u0600-\\u06ff]+")
    private val SPACES = Regex("\\s+")
    private val NUM_TOKEN = Regex("^\\d+(?:[.,]\\d+)?$")
    private val ARABIC_INDIC = "٠١٢٣٤٥٦٧٨٩"

    /** Particles and question words: everywhere, so never evidence. */
    val STOP: Set<String> =
        setOf(
            "كام", "ايه", "إيه", "ازاي", "إزاي", "امتى", "امتي", "ليه", "ليش", "هل",
            "هو", "هي", "ده", "دي", "انا", "أنا", "انت", "إنت", "احنا", "في", "على",
            "من", "الى", "إلى", "عن", "مع", "لو", "بس", "بعد", "قبل", "دلوقتي",
            "عندي", "بتاعي", "اللي", "اللى", "كان", "كانت", "يكون", "هيكون", "شي",
            "حاجة", "حاجه", "ياريت", "عايز", "عاوز", "محتاج",
        )

    /** Words that make a turn a question. A turn carrying one is never an answer to a slot. */
    val QUESTION: Set<String> =
        setOf(
            "كام", "ايه", "إيه", "ازاي", "إزاي", "امتى", "امتي", "ليه", "ليش", "هل",
            "فين", "مين", "قد", "بكام", "لكام", "امال", "هو", "هي",
        )

    /** Politeness and address words, stripped only in the filler stage. */
    val FILLERS: Set<String> =
        setOf(
            "يا", "سند", "من", "فضلك", "لو", "سمحت", "بليز", "please", "ممكن",
            "قولي", "قوللى", "قول", "لي", "بتاع", "بقي", "بقه", "طيب", "طب",
        )

    fun normalise(text: String): String {
        var s = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
        s = s.replace("\u0640", "")
        s = TASHKEEL.replace(s, "")
        s = s.replace(Regex("[\\u0623\\u0625\\u0622\\u0671]"), "\u0627")
        s = s.replace("\u0649", "\u064a")
        s = s.replace("\u0629", "\u0647")
        s = s.replace("\u0624", "\u0648").replace("\u0626", "\u064a")
        s = buildString {
            for (ch in s) append(if (ch in ARABIC_INDIC) ('0' + ARABIC_INDIC.indexOf(ch)) else ch)
        }
        // He writes «تمااام», «ططيب», «سغال». Stretching a letter is how he adds emphasis, so the
        // repeats are folded before anything looks at the text: a run of three or more collapses
        // anywhere, and a doubled letter collapses at the start of a word. A double inside a word
        // («الله») is left alone, because that is spelling, not emphasis.
        s = s.replace(Regex("([\\u0621-\\u064a])\\1{2,}"), "$1")
        s = s.replace(Regex("(^|\\s)([\\u0621-\\u064a])\\2"), "$1$2")
        s = ARABIC_PUNCT.replace(s, " ")
        s = PUNCT.replace(s, " ")
        s = SPACES.replace(s, " ")
        return s.trim().lowercase()
    }

    fun tokens(norm: String): List<String> = norm.split(' ').filter { it.isNotEmpty() }

    /** Drop the definite article so «النسبة» and «نسبة» match. */
    fun stem(token: String): String =
        if (token.length > 3 && token.startsWith("ال")) token.substring(2) else token

    fun contentTokens(norm: String): Set<String> =
        tokens(norm)
            .filter { it !in STOP && !NUM_TOKEN.matches(it) }
            .map { stem(it) }
            .toSet()

    fun isNumberToken(token: String): Boolean = NUM_TOKEN.matches(token)

    fun stripFillers(norm: String): String = tokens(norm).filter { it !in FILLERS }.joinToString(" ")

    /** Optimal string alignment distance, capped so short words stay cheap. */
    fun damerau(a: String, b: String): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > 2) return 3
        var prev2: IntArray? = null
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (prev2 != null && i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    cur[j] = minOf(cur[j], prev2!![j - 2] + 1)
                }
            }
            prev2 = prev
            prev = cur
        }
        return prev[b.length]
    }

    fun fuzzyRatio(a: String, b: String): Double {
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        if (ta.size == 1 && tb.size == 1) {
            val d = damerau(ta[0], tb[0])
            return maxOf(0.0, 1.0 - d.toDouble() / maxOf(ta[0].length, tb[0].length))
        }
        val used = BooleanArray(tb.size)
        var total = 0.0
        for (w in ta) {
            var best = 0.0
            var bi = -1
            for (j in tb.indices) {
                if (used[j]) continue
                val d = damerau(w, tb[j])
                val sim = maxOf(0.0, 1.0 - d.toDouble() / maxOf(w.length, tb[j].length))
                if (sim > best) {
                    best = sim
                    bi = j
                }
            }
            if (bi >= 0 && best >= 0.6) {
                used[bi] = true
                total += best
            }
        }
        return total / maxOf(ta.size, tb.size)
    }
}
