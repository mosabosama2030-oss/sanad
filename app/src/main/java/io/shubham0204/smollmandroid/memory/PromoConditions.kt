package io.shubham0204.smollmandroid.memory

/**
 * The conditions of a promo, in his words first and our reading second.
 *
 * What the app can evaluate it evaluates: a time window, a minimum price, a platform, a minimum
 * distance. What it cannot read stays stored word for word and is asked about, because a promo that
 * counts a trip it should not have counted is worse than one that asks.
 */
object PromoConditions {

    data class Parsed(val structured: List<String>, val unparsed: String)

    private val WINDOW = Regex("(?:من|بين)\\s+(\\d{1,2})\\s*(?:لـ|ل|الي|إلى|و)\\s*(\\d{1,2})\\s*(الصبح|المغرب|بالليل|بالعصر|الظهر)?")
    private val MIN_PRICE = Regex("(?:اقل من|أقل من|تحت)\\s+(\\d+)\\s*(?:جنيه|جنية)")
    private val MIN_KM = Regex("(?:اكتر من|أكتر من|اكثر من|فوق)\\s+(\\d+)\\s*(?:كيلو|كم|كيلومتر)")
    private val MARKER = Regex("(?:بشرط|شرط|لو)\\s+")

    private val FILLERS =
        listOf(
            "بشرط", "شرط", "يكون", "تكون", "المشوار", "الرحله", "رحله", "رحلات", "مشوار", "عرض", "جنيه",
            "جنية", "بس", "و", "ان", "إن", "على", "علي", "في", "من", "لو", "كمان", "برضو", "ده", "دي",
        )

    fun parse(text: String): Parsed {
        val norm = Text.normalise(text)
        val out = ArrayList<String>()

        if (Regex("(اوبر|uber)").containsMatchIn(norm)) out.add("platform:Uber")
        if (Regex("(ديدي|didi)").containsMatchIn(norm)) out.add("platform:DiDi")

        // The conditions are what he says after «بشرط» / «شرط» / «لو»; before it is the offer itself.
        val marker = MARKER.find(norm)
        val condPart = if (marker != null) norm.substring(marker.range.last + 1) else ""
        var left = condPart

        WINDOW.find(condPart)?.let { m ->
            val from = hourOf(m.groupValues[1].toIntOrNull() ?: 0, m.groupValues[3])
            val to = hourOf(m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3])
            out.add(String.format("window:%02d:00-%02d:00", from, to))
            left = left.replace(m.value, " ")
        }
        MIN_PRICE.find(condPart)?.let { m ->
            out.add("min_price:" + m.groupValues[1])
            left = left.replace(m.value, " ")
        }
        MIN_KM.find(condPart)?.let { m ->
            out.add("min_km:" + m.groupValues[1])
            left = left.replace(m.value, " ")
        }

        for (w in FILLERS) left = left.replace(Regex("(^|\\s)" + Regex.escape(w) + "(\\s|$)"), " ")
        left = left.replace(Regex("[\\d٠-٩]+"), " ").replace(Regex("\\s+"), " ").trim()
        val unparsed = if (left.length > 2 && left.any { Text.isArabicLetter(it) }) left else ""
        return Parsed(out, unparsed)
    }

    private fun hourOf(h: Int, part: String): Int =
        when {
            part == "المغرب" || part == "بالليل" -> if (h in 1..11) h + 12 else h
            part == "بالعصر" || part == "العصر" -> if (h in 1..7) h + 12 else h
            else -> h
        }

    /** One line for the screen: his sentence, then our reading, then the part we cannot judge. */
    fun describe(b: Bonus): String {
        if (b.conditionsText.isEmpty() && b.conditions.isEmpty() && b.unparsed.isEmpty()) return ""
        val sb = StringBuilder()
        if (b.conditionsText.isNotEmpty()) sb.append("شرطه: «").append(b.conditionsText).append("»\n")
        if (b.conditions.isNotEmpty()) sb.append("فهمت منه: ").append(b.conditions.joinToString("، ")).append('\n')
        if (b.unparsed.isNotEmpty()) sb.append("فيه جزء مش قادر أحسبه لوحده: «").append(b.unparsed).append("» — أطبقه إزاي؟")
        return sb.toString().trimEnd()
    }
}
