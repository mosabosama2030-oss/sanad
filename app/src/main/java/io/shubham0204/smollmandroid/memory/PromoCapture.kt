package io.shubham0204.smollmandroid.memory

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Promos by talking, not by a form.
 *
 * «فيه عرض ١٢ رحلة بـ٩٥ جنيه» records a promo with his numbers, whatever they are. «خلصت ٧»
 * advances a counter. «لحد ٦ المغرب» is an expiry in his words. A promo that is vague stays a note,
 * exactly like a number with no subject.
 */
object PromoCapture {

    sealed class Intent {
        data class New(
            val target: Int,
            val valueNum: Double?,
            val valueMin: Double?,
            val valueMax: Double?,
            val unitLabel: String,
            val platform: String,
            val expiresAt: Long,
            val expiresOn: String,
        ) : Intent()

        data class Progress(val count: Int, val platform: String) : Intent()
    }

    private val UNIT_WORDS = setOf("رحله", "رحلة", "رحلات", "مشوار", "مشاوير", "مشوارين", "ساعه", "ساعة", "ساعات", "يوم", "ايام")
    private val PLATFORMS = mapOf(
        "اوبر" to "Uber", "أوبر" to "Uber", "uber" to "Uber",
        "ديدي" to "DiDi", "didi" to "DiDi",
    )
    private val PROGRESS_VERBS = setOf("خلصت", "خلصتهم", "عملت", "وصلت", "كملت", "انجزت", "أنجزت", "تممت")

    fun parse(text: String, now: Long, today: LocalDate): Intent? {
        val norm = Text.normalise(text)
        val words = Text.words(norm)
        if (words.isEmpty()) return null
        val platform = PLATFORMS.entries.firstOrNull { (k, _) -> words.any { it == Text.normalise(k) } }?.value ?: ""

        val numbers = ArrayList<Pair<Int, Double>>() // index in words -> value
        words.forEachIndexed { i, w ->
            numberOf(w)?.let { numbers.add(i to it) }
        }

        // A promo being stated: «عرض» plus a count plus a value.
        val hasOffer = words.any { it == "عرض" || it == "عروض" || it == "بونص" }
        if (hasOffer && numbers.isNotEmpty()) {
            var target = 0
            var unitLabel = ""
            var valueNum: Double? = null
            var valueMin: Double? = null
            var valueMax: Double? = null
            for ((i, v) in numbers) {
                val next = words.getOrNull(i + 1) ?: ""
                val prev = words.getOrNull(i - 1) ?: ""
                if (target == 0 && (next in UNIT_WORDS || Text.stem(next) in UNIT_WORDS.map { Text.stem(it) }.toSet())) {
                    target = v.toInt()
                    unitLabel = next
                    continue
                }
                if (next in setOf("جنيه", "جنية", "جنيها") || prev in setOf("بـ", "ب", "علي", "على", "بقيمه", "بقيمة")) {
                    valueNum = v
                    continue
                }
                if (target == 0) target = v.toInt()
                else if (valueNum == null) valueNum = v
            }
            // «بين ٨ و ١٦» is a range, not a single value
            val range = Regex("بين\\s+(\\d+)\\s+و\\s*(\\d+)").find(norm)
            if (range != null) {
                valueMin = range.groupValues[1].toDoubleOrNull()
                valueMax = range.groupValues[2].toDoubleOrNull()
                valueNum = null
            }
            if (target > 0) {
                val (expAt, expOn) = expiry(norm, now, today)
                return Intent.New(target, valueNum, valueMin, valueMax, unitLabel, platform, expAt, expOn)
            }
        }

        // Progress on a promo: «خلصت ٧»، «عملت ٧ في أوبر».
        if (words.any { it in PROGRESS_VERBS } && numbers.isNotEmpty()) {
            val count = numbers.last().second.toInt()
            if (count > 0) return Intent.Progress(count, platform)
        }
        return null
    }

    /** «بـ٩٥» و«على ٩٥»: the preposition is stuck to the number and hides it. */
    private fun numberOf(w: String): Double? {
        Text.parseNumber(w)?.let { return it }
        Text.numberWord(w)?.let { return it }
        for (p in listOf("ب", "ل", "و", "ف", "علي", "على", "بقيمه", "بقيمة")) {
            if (w.length > p.length && w.startsWith(p)) Text.parseNumber(w.substring(p.length))?.let { return it }
        }
        return null
    }

    /** «لحد ٦ المغرب» -> today at 18:00. «لحد بكرة» -> tomorrow evening. */
    fun expiry(norm: String, now: Long, today: LocalDate): Pair<Long, String> {
        val zone = ZoneId.systemDefault()
        val m = Regex("لحد\\s+(\\d{1,2})(?:\\s+(الصبح|المغرب|بالليل|بالعصر|الظهر|العصر))?").find(norm) ?: return 0L to ""
        val hour = m.groupValues[1].toIntOrNull() ?: return 0L to ""
        val part = m.groupValues[2]
        val h = when {
            part == "المغرب" || part == "بالليل" -> if (hour in 1..11) hour + 12 else hour
            part == "بالعصر" || part == "العصر" -> if (hour in 1..7) hour + 12 else hour
            part == "الظهر" -> hour
            part == "الصبح" -> hour
            else -> hour
        }
        val date = if (norm.contains("بكره") || norm.contains("بكرة") || norm.contains("غدا")) today.plusDays(1) else today
        val at = LocalDateTime.of(date, LocalTime.of(h.coerceIn(0, 23), 0)).atZone(zone).toInstant().toEpochMilli()
        return at to Days.iso(date)
    }

    fun keyFor(platform: String, target: Int, valueNum: Double?): String {
        val p = Text.slug(platform.ifEmpty { "عام" })
        val v = valueNum?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() } ?: "range"
        return "promo.$p.$target" + "_" + v
    }
}
