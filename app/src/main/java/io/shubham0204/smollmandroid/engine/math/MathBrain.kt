package io.shubham0204.smollmandroid.engine.math

import io.shubham0204.smollmandroid.engine.ArabicText

/**
 * The maths brain. Everything is computed here in Kotlin with no dependency and no network, and
 * every answer shows the working: a bare number is what a calculator does, and he asked for
 * something that analyses.
 */
data class MathAnswer(val text: String, val kind: String)

object MathBrain {

    private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?")

    /** Words that only introduce an expression. Anything else in the sentence means it is a question. */
    private val EXPRESSION_FILLER =
        setOf(
            "احسب", "احسبلي", "احسبها", "كام", "يساوي", "يساوى", "الناتج", "بس", "من", "فضلك",
            "لي", "بقي", "هو", "ايه", "قد", "طلع", "وكام", "يساوي؟",
            // operator words: normaliseOperators consumes them, so they are part of the expression
            "أس", "اس", "زائد", "زايد", "موجب", "ناقص", "سالب", "طرح", "ضرب", "في", "على", "علي",
            "مقسوم", "قسمة", "مضروب", "أس؟",
        )

    /** Rate and pay words: these belong to the domain brains, never to arithmetic. */
    private val RATE_WORDS = listOf("سعر", "بسعر", "مضاعف", "عمولة", "راتب", "أجرة", "اجرة")

    fun solve(raw: String): MathAnswer? {
        val text = MathText.toAsciiDigits(raw).trim()
        if (text.isEmpty()) return null

        // Two equations in one sentence must not be poured into one parser: each is solved on its
        // own, and when one of them cannot be solved the answer is a question, not a parse error.
        if (text.count { it == '=' } > 1) {
            val parts =
                text.split(Regex("\\s+و\\s+|\\s*[،,]\\s*"))
                    .map { it.trim() }
                    .filter { it.contains('=') }
            if (parts.size > 1) {
                val answers = parts.map { solveSingle(it) }
                return if (answers.all { it != null }) {
                    MathAnswer(answers.joinToString("\n\n") { it!!.text }, "equation")
                } else {
                    MathAnswer(
                        "السؤال فيه ${parts.size} معادلات. أحسب أنهي واحدة: ${parts.joinToString(" ولا ")}؟",
                        "ask",
                    )
                }
            }
        }
        return solveSingle(text)
    }

    private fun solveSingle(text: String): MathAnswer? {
        solveEquation(text)?.let { return it }
        solvePercentOf(text)?.let { return it }
        solveWhatPercent(text)?.let { return it }
        solveStats(text)?.let { return it }
        solveConversion(text)?.let { return it }
        solveWordProblem(text)?.let { return it }
        solveExpression(text)?.let { return it }
        return null
    }

    // ------------------------------------------------------------- expressions

    private fun solveExpression(text: String): MathAnswer? {
        val expr = MathText.extractExpression(text) ?: return null
        // Arithmetic runs only when the utterance IS arithmetic. «سعر الساعة كام لو خدت 3000 على
        // 120 ساعة» carries two numbers and one operator, and answering it as a subtraction is worse
        // than not answering: he would act on a confident wrong number. Whatever is left of the
        // sentence after the expression and the words that just introduce it must be nothing.
        val leftover =
            ArabicText.tokens(ArabicText.normalise(text))
                .filter { it !in EXPRESSION_FILLER }
                .filter { tok -> tok.none { it.isDigit() } && tok !in setOf("+", "-", "*", "/", "^", "%") }
                .filter { tok -> tok.any { c -> c in '\u0621'..'\u064a' } }
                .filter { tok -> tok !in ArabicText.normalise(expr) }
        if (leftover.isNotEmpty()) return null
        // A lone number is not a calculation. «اضبط منبه الساعة 6» carries a 6 and must not come
        // back as «6 = 6»: the promise is that a question without a sum is never answered with one.
        if (!expr.any { it in "+-*/^%" }) return null
        return try {
            val value = ExpressionParser(expr).parse()
            val working = buildString {
                append(expr.trim())
                append(" = ")
                append(Rational.format(value))
                if (!value.isInteger()) {
                    // The exact fraction is the answer; the decimal is a convenience. Money maths
                    // that shows only 0.3 hides that it was three tenths, so both are printed.
                    append(" = ")
                    append(value.num)
                    append("/")
                    append(value.den)
                    append("  (")
                    append(Units.round(value.toDouble(), 4))
                    append(")")
                }
            }
            MathAnswer(working, "expression")
        } catch (e: IllegalArgumentException) {
            val why =
                when (e.message) {
                    "division by zero" -> "مينفعش أقسم على صفر"
                    "unbalanced parentheses" -> "الأقواس مش متوازنة"
                    "expected a number" -> "محتاج رقم في المكان ده"
                    "non-integer exponent" -> "الأس لازم يكون عدد صحيح"
                    else -> e.message ?: "صيغة غير مفهومة"
                }
            MathAnswer("مش قادر أحسب «$expr»: $why.", "error")
        }
    }

    // -------------------------------------------------------------- percentages

    /** «١٠٪ من ٥٠٠» and «10 في المية من 500». */
    private fun solvePercentOf(text: String): MathAnswer? {
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:%|٪|في المية|في المئه|بالمية)\\s*(?:من)?\\s*(\\d+(?:\\.\\d+)?)")
            .find(MathText.toAsciiDigits(text)) ?: return null
        val pct = Rational.of(decimalToLong(m.groupValues[1]), scaleOf(m.groupValues[1]))
        val base = Rational.of(decimalToLong(m.groupValues[2]), scaleOf(m.groupValues[2]))
        val result = base * pct / Rational.of(100)
        return MathAnswer(
            "النسبة ${m.groupValues[1]}٪ من ${m.groupValues[2]}\n= ${m.groupValues[2]} × ${m.groupValues[1]} ÷ 100\n= ${Rational.format(result)}",
            "percent_of",
        )
    }

    /** «٤٥ من ١٢٠ كام في المية» -> 37.5%. */
    private fun solveWhatPercent(text: String): MathAnswer? {
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*من\\s*(\\d+(?:\\.\\d+)?)\\s*(?:كام|كم)\\s*(?:في المية|في المئه|٪|%)")
            .find(MathText.toAsciiDigits(text)) ?: return null
        val part = Rational.of(decimalToLong(m.groupValues[1]), scaleOf(m.groupValues[1]))
        val whole = Rational.of(decimalToLong(m.groupValues[2]), scaleOf(m.groupValues[2]))
        if (whole == Rational.ZERO) return MathAnswer("مينفعش أقسم على صفر.", "error")
        val result = part / whole * Rational.of(100)
        return MathAnswer(
            "${m.groupValues[1]} من ${m.groupValues[2]}\n= ${m.groupValues[1]} ÷ ${m.groupValues[2]} × 100\n= ${Rational.format(result)}٪",
            "what_percent",
        )
    }

    // ------------------------------------------------------------------ equations

    /** Linear (ax + b = c) and quadratic (ax² + bx + c = 0), with the working written out. */
    private fun solveEquation(text: String): MathAnswer? {
        val t = MathText.normaliseOperators(text).replace("س", "x").replace("²", "^2")
        if (!t.contains('=')) return null
        val sides = t.split('=').map { it.trim() }
        if (sides.size != 2) return null
        val left = coefficients(sides[0]) ?: return null
        val right = coefficients(sides[1]) ?: return null

        val a = left[0] - right[0]
        val b = left[1] - right[1]
        val c = left[2] - right[2]

        if (a == 0.0 && b == 0.0) {
            return if (c == 0.0) MathAnswer("المعادلة صحيحة لأي قيمة لـ x.", "equation")
            else MathAnswer("المعادلة ملهاش حل: الأطراف مش متساوية.", "equation")
        }
        if (a == 0.0) {
            val x = -c / b
            return MathAnswer(
                "معادلة من الدرجة الأولى\n${fmt(b)}x ${sign(c)} = 0\nx = ${fmt(-c)} ÷ ${fmt(b)}\nx = ${fmt(x)}",
                "equation",
            )
        }
        val disc = b * b - 4 * a * c
        val header = "معادلة من الدرجة التانية: a=${fmt(a)}، b=${fmt(b)}، c=${fmt(c)}"
        if (disc < 0) {
            return MathAnswer("$header\nالمميز = b² − 4ac = ${fmt(disc)}\nالمميز سالب، فمفيش حلول حقيقية.", "equation")
        }
        val sq = sqrtOf(disc)
        val x1 = (-b + sq) / (2 * a)
        val x2 = (-b - sq) / (2 * a)
        val steps = buildString {
            append(header)
            append("\nالمميز = ${fmt(b)}² − 4×${fmt(a)}×${fmt(c)} = ${fmt(disc)}")
            append("\nالجذر التربيعي للمميز = ${fmt(sq)}")
            append("\nx₁ = (${fmt(-b)} + ${fmt(sq)}) ÷ ${fmt(2 * a)} = ${fmt(x1)}")
            append("\nx₂ = (${fmt(-b)} − ${fmt(sq)}) ÷ ${fmt(2 * a)} = ${fmt(x2)}")
        }
        return MathAnswer(steps, "equation")
    }

    /** [a, b, c] for a·x² + b·x + c, or null when the side is not a polynomial in x. */
    private fun coefficients(side: String): DoubleArray? {
        val cleaned = side.replace(" ", "")
        if (cleaned.isEmpty()) return null
        val result = doubleArrayOf(0.0, 0.0, 0.0)
        val terms = Regex("([+-]?[^+-]+)").findAll(cleaned).map { it.value }.toList()
        if (terms.isEmpty()) return null
        for (term in terms) {
            when {
                term.contains("x^2") || term.contains("x2") -> {
                    val k = term.replace("x^2", "").replace("x2", "").replace("*", "")
                    result[0] += if (k.isEmpty() || k == "+") 1.0 else if (k == "-") -1.0 else k.toDoubleOrNull() ?: return null
                }
                term.contains("x") -> {
                    val k = term.replace("x", "").replace("*", "")
                    result[1] += if (k.isEmpty() || k == "+") 1.0 else if (k == "-") -1.0 else k.toDoubleOrNull() ?: return null
                }
                else -> result[2] += term.toDoubleOrNull() ?: return null
            }
        }
        return result
    }

    private fun sqrtOf(v: Double): Double {
        val x = v
        var guess = v / 2
        var i = 0
        while (i < 60 && kotlin.math.abs(guess * guess - x) > 1e-9) {
            guess = (guess + x / guess) / 2
            i++
        }
        return guess
    }

    // -------------------------------------------------------------------- stats

    private fun solveStats(text: String): MathAnswer? {
        val t = MathText.toAsciiDigits(text)
        val numbers = NUMBER.findAll(t.replace(Regex("\\d+\\s*(?:%|٪)"), " ")).mapNotNull { it.value.toDoubleOrNull() }.toList()
        if (numbers.size < 2) return null
        val wants =
            when {
                t.contains("متوسط") || t.contains("معدل") -> "mean"
                t.contains("وسيط") -> "median"
                t.contains("شيوع") || t.contains("الأكثر") -> "mode"
                t.contains("انحراف") -> "std"
                t.contains("مدي") || t.contains("مدى") -> "range"
                t.contains("ارتباط") -> "corr"
                t.contains("مئين") || t.contains("percentile") -> "percentile"
                else -> return null
            }
        val list = numbers.joinToString(", ") { Units.round(it) }
        return when (wants) {
            "mean" -> MathAnswer("المتوسط\n(${numbers.joinToString(" + ") { Units.round(it) }}) ÷ ${numbers.size}\n= ${Units.round(Stats.mean(numbers), 4)}", "stats")
            "median" -> MathAnswer("الوسيط لـ [$list]\nبعد الترتيب: ${numbers.sorted().joinToString(", ") { Units.round(it) }}\n= ${Units.round(Stats.median(numbers), 4)}", "stats")
            "mode" -> MathAnswer("القيمة الأكثر تكرارًا في [$list]\n= ${Stats.mode(numbers).joinToString(", ") { Units.round(it) }}", "stats")
            "std" -> MathAnswer("الانحراف المعياري لـ [$list]\nالتباين = ${Units.round(Stats.variance(numbers), 4)}\nالانحراف = ${Units.round(Stats.stdDev(numbers), 4)}", "stats")
            "range" -> MathAnswer("المدى لـ [$list]\nأكبر − أصغر = ${Units.round(Stats.range(numbers), 4)}", "stats")
            "percentile" -> MathAnswer("المئين ٩٠ لـ [$list] = ${Units.round(Stats.percentile(numbers, 90.0), 4)}", "stats")
            "corr" -> MathAnswer(
                "الارتباط محتاج قائمتين بنفس الطول، اكتبهم كده: ارتباط 1,2,3 مع 2,4,6",
                "ask",
            )
            else -> null
        }
    }

    // -------------------------------------------------------------------- units

    private fun solveConversion(text: String): MathAnswer? {
        val t = MathText.toAsciiDigits(text)
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*([\\u0600-\\u06ff]+)\\s*(?:بكام|لكام|الى|إلى|في)\\s*([\\u0600-\\u06ff]+)").find(t) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val from = m.groupValues[2].trim()
        val to = m.groupValues[3].trim()
        val converted = Units.convert(value, from, to) ?: return null
        return MathAnswer("${Units.round(value)} $from = ${Units.round(converted, 4)} $to", "units")
    }

    // ------------------------------------------------------------ word problems

    /** The common shapes, with the working shown. Anything else asks instead of guessing. */
    private fun solveWordProblem(text: String): MathAnswer? {
        val t = MathText.toAsciiDigits(text)
        val nums = NUMBER.findAll(t).mapNotNull { it.value.toDoubleOrNull() }.toList()
        if (nums.size < 2) return null

        // A question about a rate belongs to the domain brain, not to the word-problem layer: it is
        // asking what something costs per hour or per trip, not asking for a subtraction.
        if (RATE_WORDS.any { t.contains(it) }) return null

        val subtracty = listOf("صرفت", "فاضل", "باقي", "خصم", "مشيت", "اتأخرت", "خدت")
        val dividey = listOf("للتر", "لكل", "على كل", "لكل واحد", "في اللتر")
        val money = listOf("جنيه", "جنية", "ج.م", "EGP")

        // «١٠٠ على ٤» is how a per-trip rate is said, so a number on both sides of «على» is a
        // division and nothing else. A number only after «على» («مشيت على ٤») is not.
        val onDivision =
            Regex("(\\d+(?:\\.\\d+)?)\\s*على\\s*(\\d+(?:\\.\\d+)?)").find(t)
        if (onDivision != null) {
            val a = onDivision.groupValues[1].toDoubleOrNull()
            val b = onDivision.groupValues[2].toDoubleOrNull()
            if (a != null && b != null) {
                if (b == 0.0) return MathAnswer("مينفعش أقسم على صفر.", "error")
                return MathAnswer("${Units.round(a)} ÷ ${Units.round(b)} = ${Units.round(a / b, 4)}", "word_problem")
            }
        }

        if (dividey.any { t.contains(it) }) {
            val a = nums[0]
            val b = nums[1]
            if (b == 0.0) return MathAnswer("مينفعش أقسم على صفر.", "error")
            return MathAnswer("${Units.round(a)} ÷ ${Units.round(b)} = ${Units.round(a / b, 4)}", "word_problem")
        }
        if (subtracty.any { t.contains(it) }) {
            val a = nums[0]
            val b = nums[1]
            val isMoney = money.any { t.contains(it) }
            val unit = if (isMoney) " جنيه" else ""
            return MathAnswer("${Units.round(a)} − ${Units.round(b)} = ${Units.round(a - b, 4)}$unit", "word_problem")
        }
        return null
    }

    // ------------------------------------------------------------------ helpers

    private fun decimalToLong(text: String): Long {
        val cleaned = text.replace(",", "")
        return if (cleaned.contains('.')) {
            val parts = cleaned.split('.')
            (parts[0].ifEmpty { "0" }.toLong() * scaleOf(cleaned) + parts[1].ifEmpty { "0" }.toLong())
        } else cleaned.toLong()
    }

    private fun scaleOf(text: String): Long {
        val cleaned = text.replace(",", "")
        var s = 1L
        if (cleaned.contains('.')) repeat(cleaned.substringAfter('.').length) { s *= 10 }
        return s
    }

    private fun fmt(v: Double): String = Units.round(v, 4)

    private fun sign(v: Double): String = if (v < 0) "− ${fmt(-v)}" else "+ ${fmt(v)}"
}
