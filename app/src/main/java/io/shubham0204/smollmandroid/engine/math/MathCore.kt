package io.shubham0204.smollmandroid.engine.math

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Exact arithmetic on rationals. Nothing here uses Double for a value the user will read: a
 * calculator that prints 0.30000000000000004 is the thing this avoids.
 */
class Rational private constructor(val num: Long, val den: Long) : Comparable<Rational> {

    operator fun plus(other: Rational) =
        of(num * other.den + other.num * den, den * other.den)

    operator fun minus(other: Rational) = of(num * other.den - other.num * den, den * other.den)

    operator fun times(other: Rational) = of(num * other.num, den * other.den)

    operator fun div(other: Rational): Rational {
        require(other.num != 0L) { "division by zero" }
        return of(num * other.den, den * other.num)
    }

    fun pow(exp: Int): Rational {
        require(exp >= 0) { "negative exponent" }
        var result = ONE
        repeat(exp) { result *= this }
        return result
    }

    fun isInteger(): Boolean = den == 1L

    fun toDouble(): Double = num.toDouble() / den.toDouble()

    override fun compareTo(other: Rational): Int =
        (num * other.den).compareTo(other.num * den)

    override fun equals(other: Any?): Boolean = other is Rational && num == other.num && den == other.den

    override fun hashCode(): Int = 31 * num.hashCode() + den.hashCode()

    /** «3» for whole numbers, «3/4» for exact fractions, otherwise a trimmed decimal. */
    override fun toString(): String = format(this, maxDecimals = 6)

    companion object {
        val ZERO = Rational(0, 1)
        val ONE = Rational(1, 1)

        fun of(numerator: Long, denominator: Long = 1L): Rational {
            require(denominator != 0L) { "division by zero" }
            var n = numerator
            var d = denominator
            if (d < 0) {
                n = -n
                d = -d
            }
            val g = gcd(abs(n), d)
            return if (g == 0L) ZERO else Rational(n / g, d / g)
        }

        fun of(value: Long): Rational = of(value, 1L)

        private fun gcd(a: Long, b: Long): Long {
            var x = a
            var y = b
            while (y != 0L) {
                val t = x % y
                x = y
                y = t
            }
            return x
        }

        fun format(r: Rational, maxDecimals: Int = 6): String {
            if (r.den == 1L) return r.num.toString()
            // a clean decimal if the denominator only has factors 2 and 5
            var d = r.den
            while (d % 2 == 0L) d /= 2
            while (d % 5 == 0L) d /= 5
            if (d == 1L) {
                val text = String.format("%.${maxDecimals}f", r.toDouble())
                return text.trimEnd('0').trimEnd('.')
            }
            return "${r.num}/${r.den}"
        }
    }
}

/** A tiny recursive-descent parser: precedence, parentheses, unary minus, exponent, percent. */
class ExpressionParser(private val source: String) {

    private var pos = 0

    fun parse(): Rational {
        val v = parseExpression()
        skipSpace()
        require(pos >= source.length) { "unexpected input" }
        return v
    }

    private fun skipSpace() {
        while (pos < source.length && source[pos].isWhitespace()) pos++
    }

    private fun peek(): Char? {
        skipSpace()
        return if (pos < source.length) source[pos] else null
    }

    private fun parseExpression(): Rational {
        var left = parseTerm()
        while (true) {
            when (peek()) {
                '+' -> {
                    pos++
                    left += parseTerm()
                }
                '-' -> {
                    pos++
                    left -= parseTerm()
                }
                else -> return left
            }
        }
    }

    private fun parseTerm(): Rational {
        var left = parseUnary()
        while (true) {
            when (peek()) {
                '*' -> {
                    pos++
                    left *= parseUnary()
                }
                '/' -> {
                    pos++
                    left /= parseUnary()
                }
                else -> return left
            }
        }
    }

    private fun parseUnary(): Rational {
        return when (peek()) {
            '-' -> {
                pos++
                -parseUnary()
            }
            '+' -> {
                pos++
                parseUnary()
            }
            else -> parsePower()
        }
    }

    private fun parsePower(): Rational {
        val base = parseAtom()
        if (peek() == '^') {
            pos++
            val exp = parseUnary()
            require(exp.isInteger()) { "non-integer exponent" }
            return base.pow(exp.num.toInt())
        }
        return base
    }

    private fun parseAtom(): Rational {
        when (peek()) {
            '(' -> {
                pos++
                val v = parseExpression()
                require(peek() == ')') { "unbalanced parentheses" }
                pos++
                return parsePercentSuffix(v)
            }
        }
        val start = pos
        while (pos < source.length && (source[pos].isDigit() || source[pos] == '.')) pos++
        require(pos > start) { "expected a number" }
        val text = source.substring(start, pos)
        val value =
            if (text.contains('.')) {
                val parts = text.split('.')
                val scale = 1L.let { var s = 1L; repeat(parts[1].length) { s *= 10 }; s }
                Rational.of((parts[0].ifEmpty { "0" }).toLong() * scale + (parts[1].ifEmpty { "0" }).toLong(), scale)
            } else {
                Rational.of(text.toLong())
            }
        return parsePercentSuffix(value)
    }

    /** «10%» and «10٪» mean ten hundredths, which is what makes percentages compose. */
    private fun parsePercentSuffix(value: Rational): Rational {
        if (pos < source.length && (source[pos] == '%' || source[pos] == '٪')) {
            pos++
            return value / Rational.of(100)
        }
        return value
    }

    private operator fun Rational.unaryMinus(): Rational = Rational.of(-num, den)
}

object MathText {
    private val ARABIC_INDIC = "٠١٢٣٤٥٦٧٨٩"

    fun toAsciiDigits(text: String): String =
        buildString {
            for (ch in text) append(if (ch in ARABIC_INDIC) ('0' + ARABIC_INDIC.indexOf(ch)) else ch)
        }

    /** Arabic operator words to symbols, so «٨ في ٣» and «8*3» are the same expression. */
    fun normaliseOperators(text: String): String {
        var s = toAsciiDigits(text)
        s = s.replace("×", "*").replace("÷", "/").replace("−", "-")
        s = s.replace("٪", "%")
        // \b is ASCII-only in Java regex, so it never matches between a space and an Arabic
        // letter: «٣ أس ٢» stayed unparsed. The lookarounds say "not inside an Arabic word".
        s = s.replace(Regex("(?<![\\u0600-\\u06ff])أس(?![\\u0600-\\u06ff])"), "^")
        s = s.replace(Regex("(?<![\\u0600-\\u06ff])اس(?![\\u0600-\\u06ff])"), "^")
        s = s.replace("زائد", "+").replace("زايد", "+").replace("موجب", "+")
        s = s.replace("ناقص", "-").replace("سالب", "-").replace("طرح", "-")
        s = s.replace("مضروب في", "*").replace("ضرب", "*")
        s = s.replace(Regex("(?<![\\u0600-\\u06ff])في(?![\\u0600-\\u06ff])"), "*")
        s = s.replace("مقسوم علي", "/").replace("مقسوم على", "/").replace("قسمة", "/")
        s = s.replace(Regex("(?<![\\u0600-\\u06ff])علي(?![\\u0600-\\u06ff])"), "/")
        return s
    }

    /** Pull the arithmetic out of a sentence, keeping operators and parentheses. */
    fun extractExpression(text: String): String? {
        val s = normaliseOperators(text).replace(Regex("[^0-9+\\-*/^().%\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        if (s.none { it.isDigit() }) return null
        if (s.none { it in "+-*/^" }) return null
        return s
    }
}

object ArabicNumberWords {
    private val UNITS =
        mapOf(
            "صفر" to 0L, "واحد" to 1L, "واحدة" to 1L, "واحده" to 1L, "اتنين" to 2L, "اثنين" to 2L,
            "تلاتة" to 3L, "تلاته" to 3L, "تلات" to 3L, "ثلاثة" to 3L, "ثلاثه" to 3L, "اربعة" to 4L, "اربعه" to 4L,
            "خمسة" to 5L, "خمسه" to 5L, "ستة" to 6L, "سته" to 6L, "سبعة" to 7L, "سبعه" to 7L,
            "تمانية" to 8L, "تمانيه" to 8L, "ثمانية" to 8L, "تسعة" to 9L, "تسعه" to 9L,
            "عشرة" to 10L, "عشره" to 10L, "احداشر" to 11L, "حداشر" to 11L, "اتناشر" to 12L,
            "عشرين" to 20L, "تلاتين" to 30L, "ثلاثين" to 30L, "اربعين" to 40L, "خمسين" to 50L,
            "ستين" to 60L, "سبعين" to 70L, "تمانين" to 80L, "تسعين" to 90L,
        )
    private val HUNDREDS = mapOf("مية" to 100L, "ميه" to 100L, "مائة" to 100L, "مئه" to 100L)
    private val THOUSANDS =
        mapOf(
            "الف" to 1000L, "ألف" to 1000L, "الاف" to 1000L, "آلاف" to 1000L,
            "تلاف" to 1000L, "تالاف" to 1000L,
        )

    /** «مية وخمسين» -> 150, «تلات تلاف» -> 3000. Returns null when no word is a number. */
    fun parse(text: String): Long? {
        val words = MathText.toAsciiDigits(text).split(Regex("[\\s،,]+")).filter { it.isNotEmpty() }
        var total = 0L
        var current = 0L
        var seen = false
        for (w in words) {
            val word = w.removePrefix("و")
            when {
                UNITS.containsKey(word) -> {
                    current += UNITS.getValue(word)
                    seen = true
                }
                HUNDREDS.containsKey(word) -> {
                    current = (if (current == 0L) 1 else current) * HUNDREDS.getValue(word)
                    seen = true
                }
                THOUSANDS.containsKey(word) -> {
                    total += (if (current == 0L) 1 else current) * THOUSANDS.getValue(word)
                    current = 0L
                    seen = true
                }
            }
        }
        return if (seen) total + current else null
    }
}

/** Analysis shapes: the same ones the daughter app's analytics uses. */
object Stats {
    fun mean(values: List<Double>): Double = values.average()

    fun median(values: List<Double>): Double {
        val s = values.sorted()
        if (s.isEmpty()) return Double.NaN
        val mid = s.size / 2
        return if (s.size % 2 == 0) (s[mid - 1] + s[mid]) / 2.0 else s[mid]
    }

    fun mode(values: List<Double>): List<Double> {
        val counts = values.groupingBy { it }.eachCount()
        val max = counts.values.maxOrNull() ?: return emptyList()
        return counts.filterValues { it == max }.keys.sorted()
    }

    fun range(values: List<Double>): Double = (values.maxOrNull() ?: Double.NaN) - (values.minOrNull() ?: Double.NaN)

    fun variance(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = mean(values)
        return values.sumOf { (it - m) * (it - m) } / (values.size - 1)
    }

    fun stdDev(values: List<Double>): Double = sqrt(variance(values))

    /** Nearest-rank percentile, p in 0..100. */
    fun percentile(values: List<Double>, p: Double): Double {
        if (values.isEmpty()) return Double.NaN
        val s = values.sorted()
        val rank = ((p / 100.0) * (s.size - 1)).toInt().coerceIn(0, s.size - 1)
        return s[rank]
    }

    fun correlation(xs: List<Double>, ys: List<Double>): Double {
        require(xs.size == ys.size && xs.size > 1) { "two lists of the same length" }
        val mx = mean(xs)
        val my = mean(ys)
        var num = 0.0
        var dx = 0.0
        var dy = 0.0
        for (i in xs.indices) {
            val a = xs[i] - mx
            val b = ys[i] - my
            num += a * b
            dx += a * a
            dy += b * b
        }
        if (dx == 0.0 || dy == 0.0) return 0.0
        return num / sqrt(dx * dy)
    }
}

/** Units his work is actually priced in: distance, volume, weight, time. */
object Units {
    private val KM = mapOf("كم" to 1.0, "كيلو" to 1.0, "كيلومتر" to 1.0, "م" to 0.001, "متر" to 0.001)
    private val LITRE = mapOf("لتر" to 1.0, "لترات" to 1.0, "مليلتر" to 0.001, "مل" to 0.001)
    private val KG = mapOf("كجم" to 1.0, "كيلو" to 1.0, "كيلوجرام" to 1.0, "جرام" to 0.001, "جم" to 0.001)
    private val MINUTE = mapOf("دقيقة" to 1.0, "دقايق" to 1.0, "دقيقه" to 1.0, "ساعة" to 60.0, "ساعه" to 60.0)

    fun convert(value: Double, from: String, to: String): Double? {
        val table =
            when {
                from in KM && to in KM -> KM
                from in LITRE && to in LITRE -> LITRE
                from in KG && to in KG -> KG
                from in MINUTE && to in MINUTE -> MINUTE
                else -> return null
            }
        return value * table.getValue(from) / table.getValue(to)
    }

    fun round(value: Double, decimals: Int = 2): String {
        val f = String.format("%.${decimals}f", value)
        return f.trimEnd('0').trimEnd('.')
    }
}
