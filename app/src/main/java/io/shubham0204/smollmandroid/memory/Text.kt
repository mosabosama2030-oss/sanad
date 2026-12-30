package io.shubham0204.smollmandroid.memory

/**
 * Arabic text, handled without losing where anything was.
 *
 * The segmenter has to point back to the exact characters of the original message, so normalising
 * here keeps a map from every output character to its place in the input. The engine's ArabicText
 * does the same job for matching but throws the positions away, which is why this exists beside it.
 */
object Text {

    private val TASHKEEL = charArrayOf(
        '\u0610', '\u0611', '\u0612', '\u0613', '\u0614', '\u0615', '\u0616', '\u0617', '\u0618', '\u0619', '\u061a',
        '\u064b', '\u064c', '\u064d', '\u064e', '\u064f', '\u0650', '\u0651', '\u0652', '\u0653', '\u0654', '\u0655',
        '\u0656', '\u0657', '\u0658', '\u0670', '\u06d6', '\u06d7', '\u06d8', '\u06d9', '\u06da', '\u06db', '\u06dc',
        '\u06df', '\u06e0', '\u06e1', '\u06e2', '\u06e3', '\u06e4', '\u06e7', '\u06e8', '\u06ea', '\u06eb', '\u06ec',
        '\u06ed',
    )

    private val TASHKEEL_SET = TASHKEEL.toHashSet()

    const val AR_INDIC = "٠١٢٣٤٥٦٧٨٩"
    const val AR_EXT = "۰۱۲۳۴۵۶۷۸۹"

    fun isArabicLetter(c: Char): Boolean = c in '\u0621'..'\u064a' || c in '\u0660'..'\u0669' || c in '\u06f0'..'\u06f9'

    fun isDigit(c: Char): Boolean = (c in '0'..'9') || AR_INDIC.indexOf(c) >= 0 || AR_EXT.indexOf(c) >= 0

    fun digitValue(c: Char): Int =
        when {
            c in '0'..'9' -> c - '0'
            AR_INDIC.indexOf(c) >= 0 -> AR_INDIC.indexOf(c)
            else -> AR_EXT.indexOf(c)
        }

    /** Output text plus, for each output char, the index it came from in the input. */
    class Norm(val text: String, val map: IntArray) {
        fun originalIndex(i: Int): Int = if (i in map.indices) map[i] else -1
    }

    /**
     * Strip diacritics and tatweel, unify the alef and ya forms, turn Arabic-Indic digits into
     * ASCII, and collapse whitespace to single spaces. Length changes, so the map is returned.
     */
    fun normaliseWithMap(raw: String): Norm {
        val out = StringBuilder(raw.length)
        val map = IntArray(raw.length)
        var lastSpace = false
        for (i in raw.indices) {
            var c = raw[i]
            if (c in TASHKEEL_SET || c == '\u0640') continue
            if (c == '\u0623' || c == '\u0625' || c == '\u0622' || c == '\u0671') c = '\u0627'
            if (c == '\u0649') c = '\u064a'
            if (c == '\u0629') c = '\u0647'
            if (AR_INDIC.indexOf(c) >= 0) c = ('0' + AR_INDIC.indexOf(c))
            if (AR_EXT.indexOf(c) >= 0) c = ('0' + AR_EXT.indexOf(c))
            val space = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u00a0'
            if (space) {
                if (lastSpace) continue
                out.append(' ')
                map[out.length - 1] = i
                lastSpace = true
                continue
            }
            lastSpace = false
            out.append(c)
            map[out.length - 1] = i
        }
        var end = out.length
        while (end > 0 && out[end - 1] == ' ') end--
        return Norm(out.substring(0, end), map.copyOf(end))
    }

    fun normalise(raw: String): String = normaliseWithMap(raw).text

    data class Token(val norm: String, val start: Int, val end: Int)

    /** Words with their offsets in the original string. Punctuation is dropped. */
    fun tokens(raw: String): List<Token> {
        val n = normaliseWithMap(raw)
        val out = ArrayList<Token>(16)
        var i = 0
        while (i < n.text.length) {
            while (i < n.text.length && !isWordChar(n.text[i])) i++
            if (i >= n.text.length) break
            val start = i
            while (i < n.text.length && isWordChar(n.text[i])) i++
            val word = n.text.substring(start, i)
            out.add(Token(word, n.originalIndex(start), n.originalIndex(i - 1) + 1))
        }
        return out
    }

    fun isWordChar(c: Char): Boolean =
        c == '_' || c in '0'..'9' || c in '\u0621'..'\u064a' || c in '\u0660'..'\u0669'

    fun words(raw: String): List<String> = tokens(raw).map { it.norm }

    /** A light stem: enough to make بنزين and البنزين the same key, not a morphological analyser. */
    fun stem(w: String): String {
        var s = w
        for (p in listOf("وال", "بال", "كال", "فال", "لل", "ال")) {
            if (s.length > p.length + 2 && s.startsWith(p)) {
                s = s.substring(p.length)
                break
            }
        }
        if (s.length > 4 && (s.endsWith("ها") || s.endsWith("هم") || s.endsWith("نا"))) s = s.dropLast(2)
        if (s.length > 4 && (s.endsWith("ات") || s.endsWith("ين") || s.endsWith("ون"))) s = s.dropLast(2)
        if (s.length > 4 && s.endsWith("ه")) s = s.dropLast(1)
        return s
    }

    /** The stop list is written the way a person writes it, so it is normalised once before use. */
    private val STOP_N: Set<String> by lazy { STOP.map { normalise(it) }.toSet() }
    private val LEAD_N: Set<String> by lazy { LEAD_FILLERS.map { normalise(it) }.toSet() }
    private val VERB_N: Set<String> by lazy { VERB_GLUE.map { normalise(it) }.toSet() }

    fun isStop(word: String): Boolean = word in STOP_N
    fun isLead(word: String): Boolean = word in LEAD_N
    fun isVerbGlue(word: String): Boolean = word in VERB_N

    fun contentWords(raw: String, stop: Set<String> = STOP): List<String> =
        words(raw).filter { it.length > 1 && !isStop(it) && !isNumberToken(it) }.map { stem(it) }

    /**
     * A loose key for retrieval: two forms of one Arabic word have to meet.
     *
     * The failure it exists for: a note says «مسافر» and the question says «هسافر» or «السفر», and
     * exact tokens share nothing, so a note that is there is unreachable through the word a person
     * would actually use. The key strips one verb or participle prefix, drops the weak letters, and
     * strips a plural or feminine ending, keeping the result only when it stays three letters.
     *
     * Measured on the seed's subject words and twelve test sentences, 65 words: هسافر، مسافر، السفر،
     * سفر and مسافرة collapse to one key, and the only collision is طول with طويل, two forms of one
     * word. It is a retrieval key, never a key for a stored fact.
     */
    fun loose(raw: String): String {
        var s = stem(normalise(raw))
        for (p in LOOSE_PREFIXES) {
            if (s.length > p.length + 2 && s.startsWith(p)) {
                s = s.substring(p.length)
                break
            }
        }
        val bare = s.filter { it != 'ا' && it != 'و' && it != 'ي' && it != 'ى' }
        if (bare.length >= 3) s = bare
        for (t in LOOSE_SUFFIXES) {
            if (s.length > t.length + 2 && s.endsWith(t)) {
                s = s.dropLast(t.length)
                break
            }
        }
        return s
    }

    private val LOOSE_PREFIXES = listOf("است", "مست", "ي", "ت", "ن", "ا", "م", "ه")
    private val LOOSE_SUFFIXES = listOf("ين", "ون", "ات", "ه")

    /**
     * Question words. A question word is not a topic: it is kept out of the words a question is
     * matched on, so a question cannot match a note just because the note contains the same
     * question word. The note side keeps its words as they are; the asymmetry is the rule.
     */
    val WH_WORDS: Set<String> =
        setOf("امتي", "امتى", "إمتى", "متى", "فين", "مين", "كام", "ازاي", "إزاي", "ليه", "أنهي", "انهي", "أنهو")

    private val WH_N: Set<String> by lazy { WH_WORDS.map { normalise(it) }.toSet() }

    fun isWh(word: String): Boolean = word in WH_N

    fun isNumberToken(w: String): Boolean {
        if (w.isEmpty()) return false
        var digits = 0
        for (c in w) {
            if (isDigit(c)) digits++ else if (c != '.' && c != ',' && c != '/') return false
        }
        return digits > 0
    }

    /** ١٢٫٥ / 12.5 / 12,5 -> 12.5 . A bare number word (مية، تلاتين) is handled separately. */
    fun parseNumber(w: String): Double? {
        if (!isNumberToken(w)) return null
        val sb = StringBuilder()
        for (c in w) {
            when {
                isDigit(c) -> sb.append(('0' + digitValue(c)))
                c == '.' || c == ',' -> sb.append('.')
                else -> return null
            }
        }
        return sb.toString().trimEnd('.').toDoubleOrNull()
    }

    /** Spoken numbers, the ones that actually turn up in his messages. */
    private val NUMBER_WORDS: Map<String, Double> =
        mapOf(
            "صفر" to 0.0, "واحد" to 1.0, "واحده" to 1.0, "اتنين" to 2.0, "تنين" to 2.0, "تلاته" to 3.0,
            "ثلاثه" to 3.0, "اربعه" to 4.0, "خمسه" to 5.0, "سته" to 6.0, "سبعه" to 7.0, "تمانيه" to 8.0,
            "تسعه" to 9.0, "عشره" to 10.0, "عشرين" to 20.0, "تلاتين" to 30.0, "ثلاثين" to 30.0,
            "اربعين" to 40.0, "خمسين" to 50.0, "ستين" to 60.0, "سبعين" to 70.0, "تمانين" to 80.0,
            "تسعين" to 90.0, "ميه" to 100.0, "ميهه" to 100.0, "ميتين" to 200.0, "متين" to 200.0,
            "تلتميه" to 300.0, "تلاتميه" to 300.0, "ربعميه" to 400.0, "خمسميه" to 500.0,
            "ستسميه" to 600.0, "سبعميه" to 700.0, "تمنسميه" to 800.0, "تسعميه" to 900.0,
            "الف" to 1000.0, "ألف" to 1000.0, "الاف" to 1000.0, "مليون" to 1000000.0,
        )

    fun numberWord(w: String): Double? = NUMBER_WORDS[w]

    /** ٣٠٠ جنية -> 300 EGP. The unit word is matched by stem so جنيه/جنية/جنيهات all land. */
    private val UNITS: List<Pair<List<String>, String>> =
        listOf(
            listOf("جنيه", "جنية", "جنيهات", "جني", "ج.م", "جم", "pound") to "EGP",
            listOf("قرش", "قروش") to "EGP/100",
            listOf("دولار", "دولارات") to "USD",
            listOf("يورو") to "EUR",
            listOf("ريال", "ريالات") to "SAR",
            listOf("درهم") to "AED",
            listOf("كيلو", "كيلومتر", "كيلومترات", "كم", "km") to "km",
            listOf("متر", "امتار") to "m",
            listOf("ساعه", "ساعات", "hour") to "hour",
            listOf("دقيقه", "دقايق", "دقائق") to "minute",
            listOf("يوم", "ايام") to "day",
            listOf("اسبوع", "اسابيع") to "week",
            listOf("شهر", "شهور") to "month",
            listOf("سنه", "سنين") to "year",
            listOf("لتر") to "L",
            listOf("كيلووات") to "kWh",
            listOf("بالميه", "بالمئة", "في الميه", "%") to "%",
        )

    fun unitOf(word: String): String? {
        val s = stem(word)
        for ((words, unit) in UNITS) {
            for (w in words) if (s == w || stem(w) == s) return unit
        }
        return null
    }

    /** Words that carry no subject: kept out of keys and retrieval scores. */
    val STOP: Set<String> =
        setOf(
            "في", "من", "على", "عن", "الي", "إلى", "انا", "انت", "هو", "هي", "احنا", "هما", "كان", "كانت",
            "بقى", "بقت", "هو", "ده", "دي", "دلوقتي", "كده", "يعني", "بس", "و", "او", "أو", "لو", "ان",
            "إن", "أن", "اللي", "التي", "عشان", "علشان", "مش", "ما", "لا", "بعد", "قبل", "مع", "كل", "شي",
            "حاجه", "حاجة", "برضو", "كمان", "طب", "طيب", "تمام", "ماشي", "اوك", "أوك", "عندي", "عند",
            "فيه", "فيها", "منه", "منها", "له", "لها", "عليه", "عليها", "بيه", "بها", "زي", "قد",
        )

    /** Verbs and fillers that can sit in front of a subject without being part of it. */
    val LEAD_FILLERS: Set<String> =
        setOf("هو", "هي", "يعني", "و", "بس", "طيب", "تمام", "بصراحه", "بصراحة", "انا", "احنا", "دلوقتي",
            "بقى", "بقت", "بقي", "صار", "اصبح", "أصبح", "خليت", "خليها", "خلي", "حولت", "دفعت", "دفعت")

    val VERB_GLUE: Set<String> =
        setOf("بقى", "بقت", "بقي", "صار", "اصبح", "أصبح", "هو", "هي", "دلوقتي", "حاليا", "حالياً", "كده",
            "يعني", "تقريبا", "تقريباً", "حوالي", "بس", "بقي", "طلع", "بقت", "وصل", "دفعت", "حولت", "خليت",
            // Speech verbs: «الورشة قالت الصيانة ٤٥٠ جنيه» is about the maintenance, and قالت is who
            // told him, not part of the subject. Without these the subject run grows to three words
            // and a perfectly clear number is refused as a long clause.
            "قال", "قالت", "قلت", "قالو", "قالوا", "بيقول", "بتقول", "يقول", "تقول", "حكالي", "حكتلي",
            "خبرني", "خبرتني", "اكد", "أكد", "اكدت", "أكدت", "ذكر", "ذكرت", "صرح", "عرفت", "سمعت")

    /** «بمراتي» -> «مراتي»: the attached preposition hides a name from a token match. */
    fun stripPrefix(word: String): String {
        for (p in listOf("بال", "كال", "فال", "وال", "ب", "ل", "ك", "و", "ف")) {
            if (word.length > p.length + 2 && word.startsWith(p)) return word.substring(p.length)
        }
        return word
    }

    /** Latin digits to Arabic-Indic, so a number in a reply looks like the numbers he types. */
    fun arabic(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in '0'..'9') AR_INDIC[c - '0'] else c)
        return sb.toString()
    }

    fun slug(raw: String): String {
        val n = normalise(raw)
        val sb = StringBuilder()
        for (c in n) {
            when {
                isDigit(c) || c in 'a'..'z' -> sb.append(c)
                c in '\u0621'..'\u064a' -> sb.append(c)
                c == ' ' || c == '_' -> if (sb.isNotEmpty() && sb.last() != '_') sb.append('_')
            }
        }
        return sb.toString().trim('_')
    }
}
